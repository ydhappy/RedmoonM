package m.eldarn.client

import m.eldarn.client.iso.CanopyFade
import m.eldarn.client.iso.DrawOrder
import m.eldarn.client.iso.FootprintFx
import m.eldarn.client.iso.IsoCamera
import m.eldarn.client.iso.IsoGrid
import m.eldarn.client.iso.Tech001Tables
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
        assertEquals(284, Tech001Tables.TILE_COUNT)
        assertEquals(284, Tech001Tables.TILE_IDS.size)
        assertEquals(284, Tech001Tables.TILE_FILES.size)
        assertEquals(284, Tech001Tables.TILE_W.size)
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
}
