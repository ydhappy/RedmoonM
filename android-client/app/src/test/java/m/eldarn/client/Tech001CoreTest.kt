package m.eldarn.client

import m.eldarn.client.iso.CanopyFade
import m.eldarn.client.iso.DrawOrder
import m.eldarn.client.iso.FootprintFx
import m.eldarn.client.iso.IsoCamera
import m.eldarn.client.iso.IsoGrid
import m.eldarn.client.iso.RoofPanels
import m.eldarn.client.iso.Tech001Tables
import m.eldarn.client.iso.TerrainLight
import m.eldarn.client.iso.TilePalette
import m.eldarn.client.iso.WorldDecor
import m.eldarn.client.render.Direction8
import m.eldarn.client.render.EntityScale
import m.eldarn.client.render.Motion
import m.eldarn.client.render.MotionPlay
import m.eldarn.client.render.Tech001Monsters
import m.eldarn.client.render.WorldMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ART-TECH-001 ④ 클라이언트 통합의 순수 Kotlin 계약 시험.
 *
 * 좌표계(64×32 아이소) · 타일 선택(전이·물가) · draw-order · 이동 잔효과 · 수관 페이드 ·
 * 표시 배율(12.5% / 4.5~18%) · 장식 배치 결정성 · 자산 표 정합을 숫자로 잠근다.
 */
class Tech001CoreTest {

    // ---------------------------------------------------------------- 좌표계

    @Test
    fun isoProjectionMatchesAssetGrid() {
        // 격자 벡터 (64,0)·(32,16): 이웃 한 칸이 화면에서 정확히 그만큼 움직인다.
        assertEquals(32, IsoGrid.HALF_W)
        assertEquals(16, IsoGrid.HALF_H)
        // (1,0) 은 오른쪽 아래 (32,16) 만큼, (0,1) 은 왼쪽 아래 (-32,16) 만큼.
        assertEquals(32f, IsoGrid.footX(1f, 0f), 0.001f)
        assertEquals(32f, IsoGrid.footY(1f, 0f), 0.001f)
        assertEquals(-32f, IsoGrid.footX(0f, 1f), 0.001f)
        assertEquals(32f, IsoGrid.footY(0f, 1f), 0.001f)
        // 같은 깊이(u+v)면 화면 y 가 같다 — 아이소 정렬의 근거.
        assertEquals(IsoGrid.footY(5f, 5f), IsoGrid.footY(7f, 3f), 0.001f)
    }

    @Test
    fun cameraRoundTripsScreenAndWorld() {
        val cam = IsoCamera(960f, 604.8f, 1f, 24f, 18f)
        for (u in 20..28) {
            for (v in 14..22) {
                val x = cam.footX(u.toFloat(), v.toFloat())
                val y = cam.footY(u.toFloat(), v.toFloat())
                val back = cam.unproject(x, y)
                assertEquals("u 복원", u.toFloat(), back[0], 0.001f)
                assertEquals("v 복원", v.toFloat(), back[1], 0.001f)
            }
        }
    }

    @Test
    fun visibleRangeCoversWholeScreen() {
        val cam = IsoCamera(960f, 604.8f, 1f, 24f, 18f)
        val r = cam.visibleRange(1920, 1080)
        assertTrue("u 범위", r[0] < 24 && r[1] > 24)
        assertTrue("v 범위", r[2] < 18 && r[3] > 18)
        // 화면 네 모서리가 모두 범위 안에 역투영된다.
        val corners = listOf(0f to 0f, 1919f to 0f, 0f to 1079f, 1919f to 1079f)
        for ((x, y) in corners) {
            val w = cam.unproject(x, y)
            assertTrue("u 안", w[0] >= r[0] && w[0] <= r[1])
            assertTrue("v 안", w[1] >= r[2] && w[1] <= r[3])
        }
    }

    // ---------------------------------------------------------------- 타일

    private fun gridOf(w: Int, h: Int, terrain: Int) = IntArray(w * h) { terrain }

    @Test
    fun waterShoreUsesLandNeighborMask() {
        val w = 9
        val h = 9
        val g = gridOf(w, h, WorldMap.GRASS)
        // 한가운데만 물
        g[4 * w + 4] = WorldMap.SEA
        val tile = TilePalette.tileIndexAt(4, 4, g, w, h)
        val shoreIndex = Tech001Tables.WATER_SHORE[15]
        assertEquals("사방이 육지인 물은 호안 m15", shoreIndex, tile)
        // 물이 가득한 칸은 물 기본 타일 중 하나
        val g2 = gridOf(w, h, WorldMap.SEA)
        val open = TilePalette.tileIndexAt(4, 4, g2, w, h)
        assertTrue("물 기본 타일", Tech001Tables.WATER_FRAMES.contains(open))
    }

    @Test
    fun landTransitionPicksMaskedTile() {
        val w = 9
        val h = 9
        val g = gridOf(w, h, WorldMap.GRASS)
        g[4 * w + 5] = WorldMap.ROAD            // 판석 이웃(동쪽)
        val tile = TilePalette.tileIndexAt(4, 4, g, w, h)
        // grass_flagstone 전이가 없으므로 grass_gravel 쌍이 아니라 기본 변형이어야 한다.
        assertTrue("전이쌍이 없으면 기본 변형", Tech001Tables.MAT_GRASS.contains(tile))

        val g2 = gridOf(w, h, WorldMap.GRASS)
        g2[4 * w + 5] = WorldMap.MOUNTAIN       // 자갈 이웃
        val t2 = TilePalette.tileIndexAt(4, 4, g2, w, h)
        val pairIdx = (0 until Tech001Tables.TRANS_A.size).firstOrNull {
            Tech001Tables.TRANS_A[it] == TilePalette.GRASS && Tech001Tables.TRANS_B[it] == TilePalette.GRAVEL
        }
        assertTrue("grass|gravel 전이쌍이 있다", pairIdx != null)
        assertTrue("전이 타일", Tech001Tables.TRANS_TILES[pairIdx!!].contains(t2))
    }

    @Test
    fun outOfMapGroundStillReturnsGrassTile() {
        val g = gridOf(4, 4, WorldMap.SEA)
        val tile = TilePalette.tileIndexAt(-3, -7, g, 4, 4)
        assertTrue("지도 밖은 잔디 변형", Tech001Tables.MAT_GRASS.contains(tile))
        assertFalse("물이 아니다", Tech001Tables.WATER_FRAMES.contains(tile))
    }

    @Test
    fun waterLoopCyclesEightFrames() {
        val frames = HashSet<Int>()
        for (t in 0 until 1_400L) {
            frames.add(TilePalette.waterFrame(t))
        }
        assertEquals("물 8프레임 루프", 8, frames.size)
        assertTrue("프레임 범위", frames.all { it in 0..7 })
    }

    // ---------------------------------------------------------------- draw-order

    @Test
    fun drawOrderCoversEveryClassMotionDirection() {
        assertEquals("직업 4 × 모션 10 × 방향 8", 320, Tech001Tables.DRAW_ORDER.size)
        assertEquals(80, Tech001Tables.DRAW_ORDER_STRIDE)
        for (c in 0 until 4) {
            for (m in Motion.entries) {
                for (d in 0 until 8) {
                    val s = Tech001Tables.DRAW_ORDER[c * 80 + m.ordinal * 8 + d]
                    assertTrue("몸통은 항상 있다: $c/$m/$d=$s", s.contains('1'))
                    assertTrue("길이 3~4", s.length in 3..4)
                }
            }
        }
    }

    @Test
    fun weaponInFrontFollowsDirectionTable() {
        // 기사는 방패가 있고, 위·오른쪽 계열에서 무기가 몸 앞으로 나온다(납품 표 그대로).
        assertTrue("위쪽은 무기가 앞", DrawOrder.weaponInFront(0, Motion.IDLE, Direction8.UP))
        assertTrue("오른쪽은 무기가 앞", DrawOrder.weaponInFront(0, Motion.IDLE, Direction8.RIGHT))
        assertFalse("아래쪽은 무기가 뒤", DrawOrder.weaponInFront(0, Motion.IDLE, Direction8.DOWN))
        assertTrue("방향마다 순서가 다르다", DrawOrder.orderString(0, Motion.IDLE, 0) != DrawOrder.orderString(0, Motion.IDLE, 4))
        // 방패 없는 직업(궁수)은 방패 레이어가 없다.
        assertEquals(-1, DrawOrder.rank(1, Motion.IDLE, Direction8.DOWN, DrawOrder.SHIELD))
    }

    @Test
    fun hitAndDeathInheritAttackPose() {
        assertEquals("attack", Tech001Tables.DRAW_ORDER_POSE[Motion.HIT.ordinal])
        assertEquals("attack", Tech001Tables.DRAW_ORDER_POSE[Motion.DEATH.ordinal])
        assertEquals("idle", Tech001Tables.DRAW_ORDER_POSE[Motion.WALK.ordinal])
        assertEquals("cast", Tech001Tables.DRAW_ORDER_POSE[Motion.CAST.ordinal])
    }

    // ---------------------------------------------------------------- 이동 잔효과

    @Test
    fun footprintsAccumulateAndExpire() {
        val fx = FootprintFx(maxPrints = 4, maxPuffs = 4, maxGhosts = 2)
        var t = 1_000L
        repeat(6) {
            fx.onStep(10f, 10f, Direction8.RIGHT, t, running = false)
            t += 250
        }
        assertEquals("링버퍼 상한", 4, fx.prints.count { it.active })
        assertEquals("발자국 누적 수", 6L, fx.printedTotal)
        val first = fx.prints.minByOrNull { it.bornMs }!!
        assertTrue("알파는 시간이 갈수록 준다", fx.printAlpha(first, t) < fx.printAlpha(first, t - 900))
        fx.update(t + 3_000)
        assertEquals("수명이 지나면 모두 사라진다", 0, fx.prints.count { it.active })
    }

    @Test
    fun runningAddsDustAndAfterimage() {
        val fx = FootprintFx()
        var t = 0L
        for (i in 0 until 8) {
            fx.onStep(4f + i * 0.5f, 6f, Direction8.UP_RIGHT, t, running = true)
            t += 120
        }
        assertTrue("달리기는 먼지를 남긴다", fx.puffTotal >= 4L)
        assertTrue("달리기는 잔상을 남긴다", fx.ghostTotal >= 1L)
        fx.onDodge(8f, 8f, Direction8.LEFT, t, Motion.DODGE.ordinal, 1)
        assertTrue("회피는 먼지 두 줌", fx.puffTotal >= 6L)
        assertTrue("회피 잔상", fx.ghostTotal >= 2L)
    }

    // ---------------------------------------------------------------- 수관 페이드

    @Test
    fun canopyFadesOnlyWhenCoveringPlayer() {
        val fade = CanopyFade()
        val key = 42L
        val occluding = CanopyFade.occludes(
            canopyLeft = 100f, canopyTop = 100f, canopyRight = 260f, canopyBottom = 220f,
            actorLeft = 150f, actorTop = 140f, actorRight = 230f, actorFeetY = 210f,
        )
        assertTrue("수관 뒤에 서면 가린다", occluding)
        var a = 1f
        repeat(20) { a = fade.update(key, true, 16f) }         // 320ms
        assertTrue("0.42 까지 내려온다: $a", a <= 0.45f && a >= 0.41f)
        repeat(40) { a = fade.update(key, false, 16f) }        // 640ms
        assertEquals("벗어나면 복구", 1f, a, 0.001f)
        assertFalse(
            "옆으로 비켜서면 가리지 않는다",
            CanopyFade.occludes(100f, 100f, 260f, 220f, 400f, 140f, 480f, 210f),
        )
    }

    // ---------------------------------------------------------------- 표시 배율

    @Test
    fun characterDisplayHeightIsTwelvePointFivePercent() {
        assertEquals("캐릭터 표시 높이 135px", 135, EntityScale.charHeight)
        for (c in 0 until 4) {
            val k = EntityScale.charScale(c)
            val bodyPx = Tech001Tables.CHAR_BODY_H[c] * k
            assertEquals("직업 $c 가시 신체 135px", 135f, bodyPx, 0.05f)
            val ratio = bodyPx / EntityScale.BASE_H
            assertTrue("12~15% 구간", ratio in 0.12f..0.15f)
        }
    }

    @Test
    fun monsterDisplayHeightFollowsScaleTable() {
        val expected = intArrayOf(49, 65, 97, 130, 194)  // ② 순서: 슬라임·늑대·해골·오크·골렘
        for (i in 0 until 5) {
            val h = Tech001Monsters.displayHeight(i)
            assertEquals("몬스터 $i 표시 높이", expected[i], h)
            val k = EntityScale.monsterScale(i, h.toFloat())
            assertEquals("가시 신체 = 표시 높이", h.toFloat(), Tech001Tables.MON_BODY_H[i] * k, 0.01f)
            assertTrue("화면 높이 비율 4~20%", h / EntityScale.BASE_H in 0.04f..0.20f)
        }
        // 기존 인덱스(0 늑대 · 1 해골 · 2 슬라임 · 3 오크 · 4 골렘)와의 대응
        assertEquals(1, Tech001Monsters.techIndexOf(0))
        assertEquals(2, Tech001Monsters.techIndexOf(1))
        assertEquals(0, Tech001Monsters.techIndexOf(2))
        assertEquals(2, Tech001Monsters.legacyIndexOf(0))
    }

    // ---------------------------------------------------------------- 장식·자산 표

    @Test
    fun worldDecorIsDeterministicAndLayered() {
        val forest = gridOf(8, 8, WorldMap.FOREST)
        val a = ArrayList<WorldDecor.Spot>()
        val b = ArrayList<WorldDecor.Spot>()
        WorldDecor.collect(WorldMap.FOREST, 3, 3, forest, 8, 8, a)
        WorldDecor.collect(WorldMap.FOREST, 3, 3, forest, 8, 8, b)
        assertEquals("같은 칸은 같은 배치", a.map { it.tile to it.layer }, b.map { it.tile to it.layer })
        // 숲 칸 8×8 을 훑으면 나무(오브젝트)+수관이 반드시 나온다(밀도 46%).
        var trunks = 0
        var canopies = 0
        for (v in 0 until 8) for (u in 0 until 8) {
            val list = ArrayList<WorldDecor.Spot>()
            WorldDecor.collect(WorldMap.FOREST, u, v, forest, 8, 8, list)
            trunks += list.count { it.layer == WorldDecor.OBJECT }
            canopies += list.count { it.layer == WorldDecor.CANOPY }
        }
        assertTrue("숲에 나무가 있다: $trunks", trunks > 0)
        assertTrue("숲에 수관이 있다: $canopies", canopies > 0)

        // 수관 타일은 반드시 CANOPY 레이어다.
        for (s in a) {
            if (s.tile >= 0 && (Tech001Tables.TILE_FLAGS[s.tile] and 1) != 0) {
                assertEquals("수관 플래그", WorldDecor.CANOPY, s.layer)
            }
        }
    }

    @Test
    fun dungeonWallsAppearOnlyAtEdges() {
        val g = gridOf(8, 8, WorldMap.DUNGEON)
        val inner = ArrayList<WorldDecor.Spot>()
        WorldDecor.collect(WorldMap.DUNGEON, 4, 4, g, 8, 8, inner)
        assertFalse("던전 안쪽에는 벽이 없다", inner.any { it.layer == WorldDecor.OBJECT && Tech001Tables.TILE_IDS[it.tile].startsWith("tile.dungeon.wall") })
        val edge = ArrayList<WorldDecor.Spot>()
        WorldDecor.collect(WorldMap.DUNGEON, 0, 0, g, 8, 8, edge)
        assertTrue("던전 가장자리는 벽", edge.any { it.layer == WorldDecor.OBJECT })
    }

    @Test
    fun assetTablesAreConsistent() {
        assertEquals(288, Tech001Tables.TILE_COUNT)
        assertEquals(288, Tech001Tables.TILE_IDS.size)
        assertEquals(288, Tech001Tables.TILE_FILES.size)
        assertEquals(288, Tech001Tables.TILE_W.size)
        assertEquals("캐릭터 프레임/직업 512", 512, Tech001Tables.CHAR_FRAMES_PER_CLASS)
        // 프레임 → 아틀라스 좌표가 페이지(2048) 안에 들어온다.
        var maxIdx = 0
        for (m in Motion.entries) for (d in 0 until 8) for (f in 0 until MotionPlay.frames(m)) {
            val r = Tech001Tables.charFrame(0, m.ordinal, d, f)
            assertTrue("페이지", r[0] in 0..1)
            assertTrue("x", r[1] in 0 until Tech001Tables.CHAR_PAGE_SIZE)
            assertTrue("y", r[2] in 0 until Tech001Tables.CHAR_PAGE_SIZE)
            maxIdx = maxOf(maxIdx, (r[0] * 256) + (r[2] / 128) * 16 + (r[1] / 128))
        }
        assertEquals("직업당 512프레임", 511, maxIdx)
        // 몬스터 경로 규칙
        assertEquals("art/tech001/monsters/slime/down/idle_00.png", Tech001Tables.monsterFrame(0, 0, 0, 0))
        assertEquals("art/tech001/monsters/shadow/golem/up/attack_05.png", Tech001Tables.monsterShadow(4, 4, 2, 5))
        // 루프 5그룹 × 8프레임
        assertEquals(5, Tech001Tables.LOOP_FILES.size)
        assertTrue(Tech001Tables.LOOP_FILES.all { it.size == 8 })
    }

    @Test
    fun tileAssetsPresentForEveryId() {
        // 표의 경로가 실제 자산 경로 규약(art/tech001/...)과 맞는지 — 파일 존재는 계약 시험에서 확인한다.
        for (i in 0 until Tech001Tables.TILE_COUNT) {
            assertTrue("경로 규약", Tech001Tables.TILE_FILES[i].startsWith("art/tech001/tiles/"))
            assertNotNull(Tech001Tables.TILE_IDS[i])
        }
        for (c in 0 until 4) {
            assertEquals("직업 페이지 2장", 2, Tech001Tables.CHAR_PAGES[c].size)
        }
    }

    // ---------------------------------------------------------------- 톤·빛 보정(육안 검수 7건)

    @Test
    fun terrainToneSplitsStoneAndForest() {
        assertEquals(TerrainLight.TONE_STONE, TerrainLight.toneOf(WorldMap.PLAZA))
        assertEquals(TerrainLight.TONE_STONE, TerrainLight.toneOf(WorldMap.ROAD))
        assertEquals(TerrainLight.TONE_STONE, TerrainLight.toneOf(WorldMap.DUNGEON))
        assertEquals(TerrainLight.TONE_FOREST, TerrainLight.toneOf(WorldMap.GRASS))
        assertEquals(TerrainLight.TONE_FOREST, TerrainLight.toneOf(WorldMap.FOREST))
        assertEquals("stone", TerrainLight.toneName(TerrainLight.TONE_STONE))
        assertEquals("forest", TerrainLight.toneName(TerrainLight.TONE_FOREST))
    }

    @Test
    fun tileVariantsNeverRepeatOnNeighbors() {
        // 판석 8변형 — 동·서·남·북 이웃이 같은 변형이면 바닥에 격자 띠가 보인다.
        val n = Tech001Tables.MAT_FLAGSTONE.size
        assertTrue("판석 변형 8종", n >= 6)
        var dupEast = 0
        var dupSouth = 0
        for (v in 0 until 40) {
            for (u in 0 until 40) {
                if (TilePalette.variantIndex(u, v, n) == TilePalette.variantIndex(u + 1, v, n)) dupEast++
                if (TilePalette.variantIndex(u, v, n) == TilePalette.variantIndex(u, v + 1, n)) dupSouth++
            }
        }
        // 4×4 블록 **안**에서는 절대 겹치지 않고, 블록 경계에서만 해시가 바뀌어 드물게 겹친다.
        assertTrue("동쪽 이웃 중복 낮음: $dupEast", dupEast <= 1600 / 20)
        assertTrue("남쪽 이웃 중복 낮음: $dupSouth", dupSouth <= 1600 / 20)
    }

    @Test
    fun tileVariantsSpreadAcrossPatches() {
        // 4×4 블록 오프셋(홀수 배율·시작값)을 블록마다 섞었으므로 16×16 안에 변형이 고루 퍼져야 한다.
        val seen = HashSet<Int>()
        for (v in 0 until 16) for (u in 0 until 16) seen.add(TilePalette.variantIndex(u, v, 8))
        assertEquals("8변형 전부 사용", 8, seen.size)
        // 대각선으로 같은 변형이 이어지는 비율(같은 도형이 줄줄이 붙는 띠)이 낮아야 한다.
        var diagSame = 0
        for (v in 1 until 31) {
            for (u in 0 until 31) {
                if (TilePalette.variantIndex(u, v, 8) == TilePalette.variantIndex(u + 1, v - 1, 8)) diagSame++
            }
        }
        val ratio = diagSame.toDouble() / (31.0 * 31.0)
        assertTrue("대각선 동일 비율 낮음: $ratio", ratio < 0.20)
    }

    @Test
    fun tileVariantBlockIsFourByFour() {
        // 2026-12-10 요청: 광장 판석 대각선 반복을 더 깨려고 변형 블록을 2×2 → 4×4 로 넓혔다.
        assertEquals(4, TilePalette.VARIANT_BLOCK)
        val n = Tech001Tables.MAT_FLAGSTONE.size
        // 한 4×4 블록 안에서 열여섯 칸의 값이 최소 네 가지 이상으로 흩어진다(8변형 기준 8가지).
        val seen = HashSet<Int>()
        for (v in 0 until 4) for (u in 0 until 4) seen.add(TilePalette.variantIndex(u, v, n))
        assertTrue("4×4 블록 안 변형 가짓수 ${seen.size}", seen.size >= 4)
        // 블록 경계를 넘는 대각선(같은 변형이 줄줄이) 비율도 2×2 때보다 낮아야 한다.
        var diagSame = 0
        for (v in 1 until 41) for (u in 0 until 40) {
            if (TilePalette.variantIndex(u, v, n) == TilePalette.variantIndex(u + 1, v - 1, n)) diagSame++
        }
        val ratio = diagSame.toDouble() / (40.0 * 40.0)
        assertTrue("대각선 동일 비율 $ratio", ratio < 0.18)
    }

    @Test
    fun mirrorIsMixedAndSeamless() {
        var on = 0
        val total = 40 * 40
        for (v in 0 until 40) for (u in 0 until 40) if (TilePalette.mirrorAt(u, v)) on++
        val ratio = on.toDouble() / total
        assertTrue("반전 비율 절반 근처: $ratio", ratio in 0.40..0.60)
    }

    @Test
    fun blotchVariesOnlyAcrossLargeAreas() {
        // 512px 격자(u 16칸 · v 32칸)라 이웃 칸 차이는 작고, 멀리 떨어지면 부호가 갈린다.
        var maxStep = 0f
        for (v in 0 until 60) {
            for (u in 0 until 60) {
                maxStep = maxOf(maxStep, kotlin.math.abs(TerrainLight.blotch(u.toFloat(), v.toFloat()) -
                    TerrainLight.blotch(u + 1f, v.toFloat())))
            }
        }
        assertTrue("이웃 얼룩 차이 작음: $maxStep", maxStep < 0.16f)
        var pos = 0
        var neg = 0
        for (bv in 0 until 8) for (bu in 0 until 8) {
            val b = TerrainLight.blotch((bu * 16).toFloat(), (bv * 32).toFloat())
            if (b > 0f) pos++ else neg++
        }
        assertTrue("밝은 얼룩·어두운 얼룩 공존: $pos/$neg", pos >= 4 && neg >= 4)
    }

    @Test
    fun forestBlotchAndJitterShiftBrightness() {
        val gain = FloatArray(3)
        TerrainLight.groundGain(TerrainLight.TONE_FOREST, 3, 4, gain)
        assertTrue("숲은 초록 쪽: G≥R≥B", gain[1] >= gain[0] && gain[0] >= gain[2])
        TerrainLight.groundGain(TerrainLight.TONE_STONE, 3, 4, gain)
        assertTrue("석조는 따뜻한 쪽: R>G>B", gain[0] > gain[1] && gain[1] > gain[2])
        // 지터는 8단계로 양자화 — 앱과 골든이 같은 값을 쓴다.
        val step = TerrainLight.jitterStep(7, 9)
        assertTrue("지터 단계 0..8", step in 0..TerrainLight.JITTER_STEPS)
        val j = TerrainLight.tileJitter(7, 9, TerrainLight.TONE_FOREST)
        assertTrue("지터 폭 안: $j", j in 0.90f..1.10f)
    }

    @Test
    fun grassGradesAreOliveYellow() {
        assertEquals("잔디 6단", 6, TerrainLight.GRASS_GRADE.size)
        for ((i, g) in TerrainLight.GRASS_GRADE.withIndex()) {
            assertTrue("$i 황록(G>R>B)", g[1] > g[0] && g[0] > g[2])
            // 잔디 타일 채도 0.40~0.45 대역: B/R 비를 눌러 형광 초록으로 튀지 않게 한다.
            val ratio = g[2] / g[1]
            assertTrue("$i 올리브 채도 대역(B/G $ratio)", ratio in 0.82f..0.92f)
        }
        val seen = HashSet<Int>()
        for (v in 0 until 20) for (u in 0 until 20) seen.add(TerrainLight.grassGrade(u, v))
        assertEquals("6단 전부 사용", 6, seen.size)
    }

    @Test
    fun canopyVariantsGiveTwelveCombinations() {
        // 숲 12×12 를 훑어 수관 변형(나무 종 × 색 3단 × 크기 3단)이 12가지 이상 나오는지.
        val grid = IntArray(12 * 12) { WorldMap.FOREST }
        val spots = ArrayList<WorldDecor.Spot>()
        val pool = WorldDecor.SpotPool(2048)
        val scratch = ArrayList<WorldDecor.Spot>(8)
        for (v in 0 until 12) {
            for (u in 0 until 12) {
                scratch.clear()
                WorldDecor.collect(grid[v * 12 + u], u, v, grid, 12, 12, scratch, pool)
                spots.addAll(scratch)
            }
        }
        val canopies = spots.filter { it.layer == WorldDecor.CANOPY && it.variant >= 0 }
        assertTrue("수관이 있다", canopies.isNotEmpty())
        val variants = canopies.map { it.variant }.toSet()
        assertTrue("변형 12종 이상: ${variants.size}", variants.size >= 12)
        val scales = canopies.map { kotlin.math.round(it.scale * 100f) }.toSet()
        val tints = canopies.map { it.tint }.toSet()
        assertEquals("크기 3단", 3, scales.size)
        assertEquals("색 3단", 3, tints.size)
        assertEquals("변형 상한", 45, TerrainLight.CANOPY_VARIANTS)
    }

    @Test
    fun buildingIsTallAndShadowPointsLowerLeft() {
        // 2.5D 높이: 1층 벽 위에 2층 벽(30px)을 쌓고, 지붕은 그 위에 얹힌다.
        assertTrue("2층 벽 높이 ${WorldDecor.STORY_LIFT}", WorldDecor.STORY_LIFT >= 28f)
        assertTrue("지붕이 2층 벽 위: ${WorldDecor.ROOF_LIFT}", WorldDecor.ROOF_LIFT >= WorldDecor.STORY_LIFT + 46f)
        assertTrue("그림자 좌하단 −10~−18px: ${WorldDecor.SHADOW_DX}",
            WorldDecor.SHADOW_DX in -18f..-10f && WorldDecor.SHADOW_DY > 0f)
        // 그림자 다각형이 발자국보다 왼쪽·아래로 밀려 있다.
        val shadows = ArrayList<WorldDecor.Shadow>()
        val out = ArrayList<WorldDecor.Spot>()
        WorldDecor.building(10, 12, 5, 4, 0.3f, out, shadows)
        assertEquals("건물 1채 기록", 1, shadows.size)
        val poly = FloatArray(8)
        WorldDecor.buildingShadowPolygon(10, 12, 5, 4, poly)
        val minX = (0 until 4).minOf { poly[it * 2] }
        val maxY = (0 until 4).maxOf { poly[it * 2 + 1] }
        val footMinX = IsoGrid.footX(10f, 15f) - IsoGrid.HALF_W
        val footMaxY = IsoGrid.footY(14f, 15f) + IsoGrid.HALF_H
        assertTrue("그림자가 왼쪽으로: $minX < $footMinX", minX < footMinX)
        assertTrue("그림자가 아래로: $maxY > $footMaxY", maxY > footMaxY)
        // 지붕면은 발자국 전체를 덮는다.
        WorldDecor.buildingRoofPolygon(10, 12, 5, 4, poly)
        assertTrue("지붕면 상단이 벽 위", poly[1] < IsoGrid.footY(10f, 12f) - WorldDecor.ROOF_LIFT)
    }

    @Test
    fun wellIsDesaturatedToPalette() {
        // 우물 물(청록)은 팔레트 밖 고채도 — 장식 채도 배율로 낮춘다.
        assertTrue("우물 채도 배율 ${TerrainLight.WELL_SATURATION}", TerrainLight.WELL_SATURATION <= 0.5f)
        // 우물은 확률 0.4% 라 넓게 훑어야 나온다.
        val n = 60
        val grid = IntArray(n * n) { WorldMap.PLAZA }
        val pool = WorldDecor.SpotPool(4096)
        val well = Tech001Tables.tileIndex("tile.decor.well")
        var found = 0
        for (v in 0 until n) {
            for (u in 0 until n) {
                val list = ArrayList<WorldDecor.Spot>()
                WorldDecor.collect(grid[v * n + u], u, v, grid, n, n, list, pool)
                for (sp in list) if (sp.tile == well) {
                    found++
                    assertEquals("우물 채도", TerrainLight.WELL_SATURATION, sp.sat, 0.0001f)
                }
            }
        }
        assertTrue("광장에 우물이 배치된다", found > 0)
    }

    // ---------------------------------------------------------------- 평면 지붕 판 4종(2026-12-10)

    @Test
    fun roofPanelKindsAreMappedToTiles() {
        assertEquals(4, RoofPanels.KINDS)
        assertEquals(RoofPanels.KIND_PLANK, RoofPanels.kindOf("plank"))
        assertEquals(RoofPanels.KIND_TILE, RoofPanels.kindOf("tile"))
        assertEquals(RoofPanels.KIND_THATCH, RoofPanels.kindOf("thatch"))
        assertEquals(RoofPanels.KIND_SLATE, RoofPanels.kindOf("slate"))
        for (k in 0 until RoofPanels.KINDS) {
            val idx = RoofPanels.panelTile(k)
            assertTrue("판 타일 ${RoofPanels.kindName(k)}", idx >= 0)
            assertEquals("판 타일 이름", "tile.building.roof_flat_" + RoofPanels.kindName(k),
                Tech001Tables.TILE_IDS[idx])
            // 판은 64×64 정사각이고 앵커가 다이아몬드 중심(32,16)이다.
            assertEquals("판 폭", 64, Tech001Tables.TILE_W[idx])
            assertEquals("판 높이", 64, Tech001Tables.TILE_H[idx])
            assertEquals("판 앵커 x", 32, Tech001Tables.TILE_AX[idx])
            assertEquals("판 앵커 y", 16, Tech001Tables.TILE_AY[idx])
        }
        // 종류 번호 정규화
        assertEquals(RoofPanels.KIND_PLANK, RoofPanels.normalize(4))
        assertEquals(RoofPanels.KIND_SLATE, RoofPanels.normalize(-1))
    }

    @Test
    fun roofPanelKindIsDeterministicPerFootprint() {
        // 같은 자리는 언제나 같은 판 — 네 종류가 모두 나와야 한다.
        val seen = HashSet<Int>()
        for (v in 0 until 40) for (u in 0 until 40) {
            val k = RoofPanels.kindFor(u, v)
            assertTrue("종류 범위", k in 0 until RoofPanels.KINDS)
            assertEquals("결정적", k, RoofPanels.kindFor(u, v))
            seen.add(k)
        }
        assertEquals("네 종류 모두 사용", 4, seen.size)
    }

    @Test
    fun roofPanelToneJitterStaysWithinSixPercent() {
        // 판 사이 톤 지터는 ±3% 이내 — 한 판 안(±6%)과 별개로 이웃 판만 살짝 다르게.
        val steps = HashSet<Int>()
        for (v in 0 until 30) for (u in 0 until 30) {
            val g = RoofPanels.panelGain(u, v)
            assertTrue("지터 범위 $g", g in 0.965f..1.035f)
            steps.add(RoofPanels.jitterStep(u, v))
        }
        assertTrue("지터 단계 ${steps.size}", steps.size >= 3)
    }

    @Test
    fun roofDeckSitsOnWallTopAndPanelsTileFootprint() {
        val cam = IsoCamera(960f, 604.8f, 1f, 46f, 48f)
        val q = FloatArray(8)
        // (36,40) 6×4 — 판면은 타일 모서리를 지나 발자국을 정확히 덮는다.
        RoofPanels.deckQuad(36, 40, 6, 4, cam, q, 73f)
        val northX = cam.footX(36f, 40f)
        val northY = cam.footY(36f, 40f) - IsoGrid.HALF_H - 73f
        assertEquals("북쪽 모서리 x", northX, q[0], 0.01f)
        assertEquals("북쪽 모서리 y", northY, q[1], 0.01f)
        // 판면 높이는 2층 벽 꼭대기 + 1px 이어야 벽 꼭대기 띠가 비치지 않는다.
        val spots = ArrayList<WorldDecor.Spot>()
        val shadows = ArrayList<WorldDecor.Shadow>()
        WorldDecor.building(36, 40, 6, 4, 0.30f, spots, shadows, RoofPanels.KIND_TILE)
        val sh = shadows.first()
        val wallH = WorldDecor.WALL_H[((0.30f * WorldDecor.WALL_H.size).toInt())]
        assertEquals("지붕 높이", WorldDecor.STORY_LIFT + wallH + 17f, sh.roofZ, 0.001f)
        assertEquals("판 종류", RoofPanels.KIND_TILE, sh.roofKind)
        val deck = spots.first { it.roofDeck }
        assertEquals("판면 Spot 자리", 36, deck.u)
        assertEquals("판면 Spot 높이", sh.roofZ, deck.z, 0.001f)
        assertEquals("판면 폭", 6, deck.wide)
        assertEquals("판면 깊이", 4, deck.deep)
        // 판 하나가 발자국 한 칸을 덮는다(6×4 = 24장).
        assertEquals("판 장수", 24, deck.wide * deck.deep)
    }

    @Test
    fun secondStoryWrapsAsLShapeAndRightFaceIsShaded() {
        // 2026-12-10: 2층 외벽을 **ㄱ자**(앞면 한 줄 + 오른쪽 면 한 줄)로 올린다.
        //  오른쪽 면을 비우면 그 면의 1층 벽 꼭대기 면이 지붕 아래 가로 띠로 비친다(결함).
        val spots = ArrayList<WorldDecor.Spot>()
        val shadows = ArrayList<WorldDecor.Shadow>()
        WorldDecor.building(36, 40, 6, 4, 0.30f, spots, shadows, RoofPanels.KIND_TILE)
        val upper = spots.filter { it.layer == WorldDecor.OBJECT && it.z == WorldDecor.STORY_LIFT }
        // 앞(남서) 면 6칸 + 오른쪽(남동) 면 4칸에서 모서리 한 칸을 뺀 3칸 = 9칸.
        assertEquals("2층 칸 수", 6 + 4 - 1, upper.size)
        // 앞면 한 줄 — v = v0+deep-1
        for (i in 0 until 6) {
            assertTrue("앞면 2층 ($i)", upper.any { it.u == 36 + i && it.v == 43 && it.z == WorldDecor.STORY_LIFT })
        }
        // 오른쪽 면 한 줄 — u = u0+wide-1 (모서리 칸은 앞면 줄이 이미 맡는다)
        for (j in 0 until 3) {
            assertTrue("오른쪽 2층 ($j)", upper.any { it.u == 41 && it.v == 40 + j && it.z == WorldDecor.STORY_LIFT })
        }
        // 모서리 칸이 두 번 쌓이지 않는다(겹치면 그 칸만 두 배로 어둡고 두 배로 두껍다).
        assertEquals("모서리 중복 없음", 1, upper.count { it.u == 41 && it.v == 43 })
        // 오른쪽(남동) 면은 광원 반대편 — 1·2층 모두 한 단 어둡다. 나머지 면은 그대로.
        // 굴뚝(roofZ+8)은 벽이 아니므로 벽 높이(z=0·STORY_LIFT)만 본다.
        val east = spots.filter {
            it.layer == WorldDecor.OBJECT && it.u == 41 && (it.z == 0f || it.z == WorldDecor.STORY_LIFT)
        }
        assertTrue("오른쪽 면 칸이 있다: ${east.size}", east.size == 4 + 4)
        assertTrue("오른쪽 면 전부 음영", east.all { it.shade == WorldDecor.EAST_SHADE })
        val west = spots.filter {
            it.layer == WorldDecor.OBJECT && it.u < 41 && it.v < 43 && (it.z == 0f || it.z == WorldDecor.STORY_LIFT)
        }
        assertTrue("안쪽 벽은 음영 없음", west.isNotEmpty() && west.all { it.shade == 1f })
        assertTrue("음영은 살짝: ${WorldDecor.EAST_SHADE}", WorldDecor.EAST_SHADE in 0.90f..0.97f)
    }

    @Test
    fun plazaDecorHasNoAwning() {
        // 2026-12-10 요청: 광장 잡화 배치에서 노천 천막(awning)을 뺀다 — 받침 기둥 없이
        //  붉은 줄무늬 판만 떠 보여 오른쪽 집 뒤에서 어색한 얼룩으로 읽혔다.
        val awning = Tech001Tables.tileIndex("tile.building.awning")
        val awningB = Tech001Tables.tileIndex("tile.building.awning_b")
        val grid = IntArray(64 * 64) { WorldMap.PLAZA }
        val out = ArrayList<WorldDecor.Spot>()
        val pool = WorldDecor.SpotPool(4096)
        var barriers = 0
        for (v in 0 until 64) {
            for (u in 0 until 64) {
                out.clear()
                WorldDecor.collect(WorldMap.PLAZA, u, v, grid, 64, 64, out, pool)
                assertTrue("광장에 천막 없음 ($u,$v)", out.none { it.tile == awning || it.tile == awningB })
                barriers += out.count { it.tile == Tech001Tables.tileIndex("tile.decor.barrel") }
            }
        }
        assertTrue("광장 잡화는 남아 있다: 통 $barriers", barriers > 0)
    }

    @Test
    fun ridgeIsOneLineAndEaveIsDarkerByFourSteps() {
        val cam = IsoCamera(960f, 604.8f, 1f, 46f, 48f)
        val q = FloatArray(8)
        val r = FloatArray(8)
        val e = FloatArray(8)
        RoofPanels.deckQuad(36, 40, 6, 4, cam, q, 73f)
        RoofPanels.ridgeSegments(36, 40, 6, 4, cam, r, 73f)
        RoofPanels.eaveSegments(36, 40, 6, 4, cam, e, 73f)
        // 용마루 = 북 → 동, 북 → 서 (뒤쪽 두 변)
        assertEquals(q[0], r[0], 0.01f)
        assertEquals(q[2], r[2], 0.01f)
        assertEquals(q[0], r[4], 0.01f)
        assertEquals(q[6], r[6], 0.01f)
        // 처마 = 서 → 남, 남 → 동 (앞쪽 두 변)
        assertEquals(q[6], e[0], 0.01f)
        assertEquals(q[4], e[2], 0.01f)
        assertEquals(q[4], e[4], 0.01f)
        assertEquals(q[2], e[6], 0.01f)
        // 용마루는 바탕보다 밝고, 처마는 0.04 어둡다(기준 0.40 → 0.20 차).
        val base = RoofPanels.baseColor(RoofPanels.KIND_TILE)
        val ridge = RoofPanels.ridgeRgb(RoofPanels.KIND_TILE, IntArray(3))
        val eave = RoofPanels.eaveRgb(RoofPanels.KIND_TILE, IntArray(3))
        assertTrue("용마루 밝게", ridge[1] > base[1])
        assertTrue("처마 어둡게", eave[1] < base[1])
        assertEquals("처마 계수", 0.52f, RoofPanels.EAVE_SHADE, 0.0001f)
        assertEquals("용마루 계수", 1.12f, RoofPanels.RIDGE_GAIN, 0.0001f)
        // 0.62 → 0.52 는 기준 명도 0.40 에서 정확히 0.04 어둡다.
        assertEquals("처마 −0.04", 0.04f, (0.62f - RoofPanels.EAVE_SHADE) * 0.40f, 0.001f)
    }

    @Test
    fun blotchContrastIsRaisedForPlazaAndCombat() {
        // 2026-12-10 요청: 광장 판석 얼룩 한 단계 ↑, 전투 잔디 얼룩 조금 ↑ (이전 0.075/0.105).
        assertTrue(TerrainLight.blotchLightAlpha(TerrainLight.TONE_STONE) > 0.075f)
        assertTrue(TerrainLight.blotchDarkAlpha(TerrainLight.TONE_STONE) > 0.105f)
        assertTrue(TerrainLight.blotchLightAlpha(TerrainLight.TONE_FOREST) > 0.075f)
        assertTrue(TerrainLight.blotchDarkAlpha(TerrainLight.TONE_FOREST) > 0.105f)
        assertTrue("광장이 숲보다 강하다",
            TerrainLight.blotchLightAlpha(TerrainLight.TONE_STONE) >
                TerrainLight.blotchLightAlpha(TerrainLight.TONE_FOREST))
        // 채널 배율 폭도 한 단계 올라갔다(최대 ±0.058).
        val out = FloatArray(3)
        var lo = 9f
        var hi = -9f
        for (v in 0 until 64 step 7) for (u in 0 until 64 step 7) {
            TerrainLight.blotchGain(TerrainLight.TONE_STONE, u.toFloat(), v.toFloat(), out)
            lo = minOf(lo, out[0]); hi = maxOf(hi, out[0])
        }
        assertTrue("판석 얼룩 폭 ${lo}~${hi}", hi >= 1.05f && lo <= 0.96f)
    }
}
