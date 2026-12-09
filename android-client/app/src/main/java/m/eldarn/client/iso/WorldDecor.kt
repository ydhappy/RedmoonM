package m.eldarn.client.iso

/**
 * 지형 코드 → 오브젝트 배치 규칙(순수 Kotlin).
 *
 * ③ 타일 팩은 지면·전이·물 외에 나무(줄기+수관 분리), 바위·덤불·풀, 성벽·기둥·아치·다리,
 * 건물 벽·지붕(수관 레이어), 던전 벽·기둥·문·잔해, 화로·횃불 루프를 준다. 이 클래스는
 * 서버 시드의 지형 격자(0~14)만 보고 **결정적으로** 무엇을 어디에 놓을지 정한다.
 *
 * 좌표는 타일 (u,v) + 타일 중심 기준 오프셋(du,dv, 타일 단위) + 위로 띄우기(z px)다.
 * 안드로이드 렌더러와 골든 씬 렌더러가 같은 배치를 쓰기 때문에 화면이 곧 검증 대상이다.
 */
object WorldDecor {

    /** 그리기 레이어. */
    const val DECAL = 0      // 바닥 무늬 — 지면 직후
    const val OBJECT = 1     // 발 기준 y 정렬(액터와 함께)
    const val CANOPY = 2     // 수관·지붕 — 액터 뒤에 한 번에(가림 시 페이드)
    const val GLOW = 3       // 가산 글로우 — 수관 위

    /**
     * 배치 풀 — 프레임마다 객체를 새로 만들지 않는다(렌더 스레드 할당 0).
     * 화면 한 장에 필요한 장식은 수백 개 수준이라 512개면 넉넉하다.
     */
    class SpotPool(private val capacity: Int = 640) {
        private val items = Array(capacity) { Spot() }
        private var next = 0

        fun reset() {
            next = 0
        }

        fun obtain(u: Int, v: Int): Spot {
            val s = if (next < capacity) items[next++] else Spot()
            s.u = u
            s.v = v
            s.tile = -1
            s.layer = OBJECT
            s.loopGroup = -1
            s.glow = false
            s.du = 0f
            s.dv = 0f
            s.z = 0f
            s.scale = 1f
            s.alpha = 1f
            s.variant = -1
            s.tint = 1
            s.sat = 1f
            s.shade = 1f
            s.key = 0L
            s.roofDeck = false
            s.roofKind = RoofPanels.KIND_PLANK
            s.wide = 0
            s.deep = 0
            s.active = true
            return s
        }
    }

    /** 배치 하나. 풀에서 재사용한다. */
    class Spot {
        var u = 0
        var v = 0
        var tile = -1
        var layer = OBJECT
        var loopGroup = -1
        var glow = false
        var du = 0f
        var dv = 0f
        var z = 0f
        var scale = 1f
        var alpha = 1f
        /** 수관 변형 번호([TerrainLight.canopyVariant]) — 크기·색 3단 혼합. -1 이면 해당 없음. */
        var variant = -1
        /** 색 단 0..2 (그늘·기준·볕). 수관 하이라이트. */
        var tint = 1
        /** 색 채도 배율. 1.0 이면 그대로, 작을수록 회색 쪽(우물 물). */
        var sat = 1f
        /**
         * RGB 배율 — **광원(좌상단) 반대편 면**을 살짝 어둡게 하는 음영.
         * 1.0 이면 그대로, [EAST_SHADE] 면 오른쪽(남동) 면이 한 단 어둡다.
         */
        var shade = 1f
        /** 수관 페이드 키(타일 하나가 여러 수관을 가질 수 있어 u,v 로 만든다). */
        var key = 0L
        /** 이 Spot 이 **지붕 판면**이면 true — 판을 격자로 까는 일은 렌더러가 [RoofPanels] 로 한다. */
        var roofDeck = false
        /** 지붕 판 종류([RoofPanels.KIND_*]). */
        var roofKind = 0
        /** 지붕 발자국 크기(판면일 때만). */
        var wide = 0
        var deep = 0
        var active = false
    }

    /** 건물 하나의 발자국 — 방향성 그림자·지붕면을 그릴 때 쓴다. */
    class Shadow(val u0: Int, val v0: Int, val wide: Int, val deep: Int, val roof: Int = -1,
                 val roofKind: Int = RoofPanels.KIND_PLANK, val roofZ: Float = ROOF_LIFT)

    private fun id(name: String): Int = Tech001Tables.tileIndex(name)

    // 자주 쓰는 타일 인덱스(한 번만 찾는다).
    private val OAK_TRUNK = id("tile.decor.tree_oak_trunk")
    private val PINE_TRUNK = id("tile.decor.tree_pine_trunk")
    private val BIRCH_TRUNK = id("tile.decor.tree_birch_trunk")
    private val WIDE_TRUNK = id("tile.decor.tree_wide_trunk")
    private val DEAD_TRUNK = id("tile.decor.tree_dead_trunk")
    private val OAK_CANOPY = id("tile.decor.tree_oak_canopy")
    private val PINE_CANOPY = id("tile.decor.tree_pine_canopy")
    private val BIRCH_CANOPY = id("tile.decor.tree_birch_canopy")
    private val WIDE_CANOPY = id("tile.decor.tree_wide_canopy")
    private val DEAD_CANOPY = id("tile.decor.tree_dead_canopy")
    private val BUSH = intArrayOf(
        id("tile.decor.bush_a"), id("tile.decor.bush_b"), id("tile.decor.bush_c"),
        id("tile.decor.bush_berry"), id("tile.decor.bush_dry"), id("tile.decor.bush_small"),
    )
    private val ROCK = intArrayOf(
        id("tile.decor.rock_00"), id("tile.decor.rock_01"), id("tile.decor.rock_02"),
        id("tile.decor.rock_03"), id("tile.decor.rock_04"), id("tile.decor.rock_05"),
    )
    private val ROCK_BIG = id("tile.decor.rock_big")
    private val TUFT = intArrayOf(
        id("tile.decor.tuft_a"), id("tile.decor.tuft_b"), id("tile.decor.tuft_c"), id("tile.decor.tuft_d"),
    )
    private val FLOWER = intArrayOf(
        id("tile.decor.flower_white"), id("tile.decor.flower_blue"), id("tile.decor.flower_red"),
        id("tile.decor.tuft_flower_white"), id("tile.decor.tuft_flower_yellow"),
    )
    private val BARREL = intArrayOf(id("tile.decor.barrel"), id("tile.decor.barrel_b"))
    private val CRATE = intArrayOf(id("tile.decor.crate"), id("tile.decor.crate_b"))
    private val WELL = id("tile.decor.well")
    private val CART = id("tile.decor.cart")
    private val LAMP_POST = id("tile.decor.lamp_post")
    private val FENCE_H = id("tile.decor.fence_h")
    private val FENCE_V = id("tile.decor.fence_v")
    private val WALL = intArrayOf(
        id("tile.struct.wall_a"), id("tile.struct.wall_b"), id("tile.struct.wall_mossy"),
        id("tile.struct.wall_crenel_a"), id("tile.struct.wall_crenel_b"), id("tile.struct.wall_low"),
    )
    private val WALL_CORNER = id("tile.struct.wall_corner")
    private val PILLAR_BROKEN = id("tile.struct.pillar_broken")
    private val PILLAR_TALL = id("tile.struct.pillar_tall")
    private val POST_WOOD = id("tile.struct.post_wood")
    private val ARCH_L = id("tile.struct.arch_l")
    private val BRIDGE_DECK = id("tile.struct.bridge_deck")
    private val BRIDGE_RAIL = id("tile.struct.bridge_rail_sw")
    private val CLIFF_FACE = id("tile.struct.cliff_face_a")
    private val CLIFF_EDGE = id("tile.struct.cliff_edge_sw")
    private val DUNGEON_WALL = intArrayOf(
        id("tile.dungeon.wall_00"), id("tile.dungeon.wall_01"), id("tile.dungeon.wall_02"),
        id("tile.dungeon.wall_03"), id("tile.dungeon.wall_04"), id("tile.dungeon.wall_05"),
    )
    private val DUNGEON_PILLAR = intArrayOf(
        id("tile.dungeon.pillar_full"), id("tile.dungeon.pillar_broken"), id("tile.dungeon.pillar_base"),
    )
    private val DUNGEON_DOOR = intArrayOf(
        id("tile.dungeon.door_stone"), id("tile.dungeon.door_iron"), id("tile.dungeon.door_portcullis"),
    )
    private val DUNGEON_RUBBLE = intArrayOf(
        id("tile.dungeon.rubble"), id("tile.dungeon.rubble_b"), id("tile.dungeon.bones"), id("tile.dungeon.bones_b"),
        id("tile.dungeon.grate"),
    )
    private val BRAZIER = id("tile.decor.brazier_stand")
    private val WALL_BUILDING = intArrayOf(
        id("tile.building.wall_plaster_a"), id("tile.building.wall_plaster_b"), id("tile.building.wall_plaster_c"),
        id("tile.building.wall_plaster_window"), id("tile.building.wall_stone_a"), id("tile.building.wall_stone_b"),
        id("tile.building.wall_plaster_shutter"), id("tile.building.wall_plank_a"),
    )
    private val ROOF = intArrayOf(
        id("tile.building.roof_hip_a"), id("tile.building.roof_hip_b"), id("tile.building.roof_slate_a"),
        id("tile.building.roof_thatch"), id("tile.building.roof_hip_d"),
    )
    private val CHIMNEY = id("tile.building.chimney")
    private val SIGN = id("tile.building.sign_board")

    /** 루프 그룹 인덱스([Tech001Tables.LOOP_GROUPS] 순서). */
    const val LOOP_WATER = 0
    const val LOOP_TORCH = 1
    const val LOOP_TORCH_GLOW = 2
    const val LOOP_BRAZIER = 3
    const val LOOP_BRAZIER_GLOW = 4

    private fun pick(list: IntArray, h: Float): Int =
        if (list.isEmpty()) -1 else list[pickIndex(list, h)]

    private fun pickIndex(list: IntArray, h: Float): Int =
        if (list.isEmpty()) 0 else ((h * list.size).toInt()).coerceIn(0, list.size - 1)

    /**
     * 외벽 타일별 벽 높이(px, [WALL_BUILDING] 순서).
     * 1층 벽 타일은 prism 높이만큼 서고, 2층은 [STORY_LIFT] 만큼 더 올라간다.
     * 지붕 판면은 **이 꼭대기 바로 위**에 앉아야 벽 꼭대기 띠가 지붕 아래로 비치지 않는다.
     */
    val WALL_H = intArrayOf(28, 28, 26, 28, 28, 30, 28, 26)

    /**
     * 한 칸의 배치를 [out] 에 덧붙인다(뒤→앞). 아무것도 없으면 그대로 둔다.
     * @return 덧붙인 개수
     */
    fun collect(
        terrain: Int,
        u: Int,
        v: Int,
        grid: IntArray,
        w: Int,
        h: Int,
        out: ArrayList<Spot>,
        poolArg: SpotPool? = null,
    ): Int {
        val before = out.size
        if (pool == null) pool = poolArg
        val h1 = IsoGrid.hash01(u, v, 31)
        val h2 = IsoGrid.hash01(u, v, 57)
        val h3 = IsoGrid.hash01(u, v, 83)
        when (terrain) {
            2 -> { // 풀
                if (h1 < 0.055f) addDecal(out, pick(TUFT, h2), u, v, h3, 0xFFFF)
                else if (h1 < 0.075f) addDecal(out, pick(FLOWER, h2), u, v, h3, 0xFFFF)
                else if (h1 < 0.086f) addObj(out, BUSH[5], u, v, h3, 0xFFFF)
            }
            3 -> { // 숲
                when {
                    h1 < 0.46f -> {
                        val i = (h2 * 5).toInt().coerceIn(0, 4)
                        val trunk = intArrayOf(OAK_TRUNK, PINE_TRUNK, BIRCH_TRUNK, WIDE_TRUNK, DEAD_TRUNK)[i]
                        val canopy = intArrayOf(OAK_CANOPY, PINE_CANOPY, BIRCH_CANOPY, WIDE_CANOPY, DEAD_CANOPY)[i]
                        val du = (h3 - 0.5f) * 0.25f
                        val dv = (IsoGrid.hash01(u, v, 91) - 0.5f) * 0.25f
                        addObj(out, trunk, u, v, h3, 0xFFFF, du, dv)
                        addCanopy(out, canopy, u, v, h3, du, dv, shape = i)
                    }
                    h1 < 0.55f -> addObj(out, pick(BUSH, h2), u, v, h3, 0xFFFF)
                    h1 < 0.60f -> addObj(out, pick(ROCK, h2), u, v, h3, 0xFFFF)
                    else -> if (h1 < 0.66f) addDecal(out, pick(TUFT, h2), u, v, h3, 0xFFFF)
                }
            }
            1 -> { // 모래
                if (h1 < 0.035f) addObj(out, pick(ROCK, h2), u, v, h3, 0xFFFF)
                else if (h1 < 0.05f) addDecal(out, pick(TUFT, h2), u, v, h3, 0xFFFF)
            }
            4 -> { // 길
                if (h1 < 0.02f) addObj(out, pick(BARREL, h2), u, v, h3, 0xFFFF) else
                    if (h1 < 0.03f) addObj(out, pick(CRATE, h2), u, v, h3, 0xFFFF)
                if ((u + v) % 23 == 0 && h3 < 0.35f) addObj(out, LAMP_POST, u, v, h2, 0xFFFF)
            }
            14 -> { // 광장
                if (h1 < 0.004f) addObj(out, WELL, u, v, h3, 0xFFFF, sat = TerrainLight.WELL_SATURATION)
                else if (h1 < 0.012f) addObj(out, pick(BARREL, h2), u, v, h3, 0xFFFF)
                else if (h1 < 0.018f) addObj(out, pick(CRATE, h2), u, v, h3, 0xFFFF)
                else if (h1 < 0.022f) addObj(out, CART, u, v, h3, 0xFFFF)
                // 노천 천막(awning)은 광장 잡화에서 뺐다 — 받침 기둥 없이 붉은 줄무늬 판만 떠 보여
                // 오른쪽 집 뒤에서 어색한 붉은 얼룩으로 읽혔다(2026-12-10 요청).
                else if (h1 < 0.028f) addObj(out, SIGN, u, v, h3, 0xFFFF)
            }
            6 -> { // 산
                when {
                    h1 < 0.16f -> addObj(out, pick(ROCK, h2), u, v, h3, 0xFFFF)
                    h1 < 0.26f -> addObj(out, ROCK_BIG, u, v, h3, 0xFFFF)
                    h1 < 0.32f -> addObj(out, pick(BUSH, h2), u, v, h3, 0xFFFF)
                }
            }
            7 -> { // 절벽
                if (neighborIsland(grid, w, h, u, v)) addObj(out, CLIFF_EDGE, u, v, h1, 0xFFFF) else
                    if (h1 < 0.5f) addObj(out, CLIFF_FACE, u, v, h2, 0xFFFF)
            }
            8 -> { // 성벽
                addObj(out, if (neighborIsland(grid, w, h, u, v)) WALL_CORNER else pick(WALL, h1), u, v, h2, 0xFFFF)
                if ((u + v) % 7 == 0) {
                    addLoop(out, LOOP_TORCH, u, v, 0xFFFF)
                    addGlow(out, LOOP_TORCH_GLOW, u, v, 0xFFFF)
                }
            }
            9 -> { // 유적
                when {
                    h1 < 0.13f -> addObj(out, PILLAR_BROKEN, u, v, h2, 0xFFFF)
                    h1 < 0.20f -> addObj(out, PILLAR_TALL, u, v, h2, 0xFFFF)
                    h1 < 0.25f -> addObj(out, POST_WOOD, u, v, h2, 0xFFFF)
                    h1 < 0.30f -> addObj(out, ARCH_L, u, v, h2, 0xFFFF)
                    h1 < 0.36f -> addObj(out, pick(ROCK, h2), u, v, h3, 0xFFFF)
                }
            }
            10 -> { // 다리
                addObj(out, BRIDGE_DECK, u, v, 0f, 0xFFFF, 0f, 0f, 3f)
                if (neighborIsland(grid, w, h, u, v)) addObj(out, BRIDGE_RAIL, u, v, h2, 0xFFFF)
            }
            11 -> { // 던전
                if (neighborIsland(grid, w, h, u, v)) {
                    addObj(out, pick(DUNGEON_WALL, h1), u, v, h2, 0xFFFF)
                } else {
                    when {
                        h1 < 0.05f -> addObj(out, pick(DUNGEON_PILLAR, h2), u, v, h3, 0xFFFF)
                        h1 < 0.065f -> addObj(out, pick(DUNGEON_DOOR, h2), u, v, h3, 0xFFFF)
                        h1 < 0.17f -> addDecal(out, pick(DUNGEON_RUBBLE, h2), u, v, h3, 0xFFFF)
                    }
                    if ((u + v) % 17 == 0 && h3 < 0.5f) {
                        addObj(out, BRAZIER, u, v, h2, 0xFFFF)
                        addLoop(out, LOOP_BRAZIER, u, v, 0xFFFF, 0f, 0f, 10f)
                        addGlow(out, LOOP_BRAZIER_GLOW, u, v, 0xFFFF, 0f, 0f, 12f)
                    }
                }
            }
            12, 13 -> if (h1 < 0.05f) addObj(out, pick(ROCK, h2), u, v, h3, 0xFFFF)
            else -> {}
        }
        return out.size - before
    }

    /**
     * 건물 한 채 — 벽(오브젝트) + 지붕(수관) + 굴뚝 + **방향성 그림자**.
     *
     * 지붕은 벽 높이만큼 띄워 **벽 위에 얹히게** 한다. 낮은 판처럼 보이던 문제(육안 검수 4번)를
     * 고치려 벽 높이를 58px 로 키우고, 발자국을 좌하단으로 14px 밀어 놓은 그림자를 [shadows] 에
     * 기록한다(그리기는 렌더러가 같은 규칙으로 한다).
     */
    fun building(
        u0: Int,
        v0: Int,
        wide: Int,
        deep: Int,
        h: Float,
        out: ArrayList<Spot>,
        shadows: ArrayList<Shadow>? = null,
        roofKind: Int = -1,
    ) {
        val wall = pick(WALL_BUILDING, h)
        val wallH = WALL_H[pickIndex(WALL_BUILDING, h)]
        val roof = pick(ROOF, h)
        val kind = if (roofKind >= 0) RoofPanels.normalize(roofKind) else RoofPanels.kindFor(u0, v0)
        // 판면 높이 = 2층 벽 꼭대기 + 1px — 판 두께 16px 이 처마로 벽을 덮는다.
        // 벽 타일의 꼭대기 면은 앵커에서 (벽 높이 + 16)px 위에 있다(타일 캔버스 32+높이+8).
        val roofZ = STORY_LIFT + wallH + 17f
        shadows?.add(Shadow(u0, v0, wide, deep, roof, kind, roofZ))
        // 1층 외벽(전체 footprint). 오른쪽(남동) 면은 광원 반대편이라 한 단 어둡게 깐다.
        for (j in 0 until deep) {
            for (i in 0 until wide) {
                val front = j == deep - 1
                val tile = if (front && i == wide / 2) WALL_BUILDING[3] else wall
                addObj(out, tile,
                    u0 + i, v0 + j, 0f, 0xFFFF, shade = if (i == wide - 1) EAST_SHADE else 1f)
            }
        }
        // 2층 외벽 — **ㄱ자**로 올린다: 앞(남서) 면 한 줄 + 오른쪽(남동) 면 한 줄이 모서리에서 만난다.
        //  앞면만 올리던 이전 안은 오른쪽 면의 1층 벽 **꼭대기 면**이 지붕 아래 가로 띠로 비쳐
        //  측면이 비어 보였다(2026-12-10 결함). ㄱ자로 두 면을 올리면 그 띠가 벽면으로 채워진다.
        //  벽 p50 0.451±0.02 는 참고치이고, 결함 방지가 우선이라는 김유담 님 측 합의에 따른다.
        for (i in 0 until wide) {
            val tile = if (i == wide / 2) WALL_BUILDING[3] else wall
            addObj(out, tile, u0 + i, v0 + deep - 1, 0f, 0xFFFF, 0f, 0f, STORY_LIFT,
                shade = if (i == wide - 1) EAST_SHADE else 1f)
        }
        for (j in 0 until deep - 1) {
            addObj(out, wall, u0 + wide - 1, v0 + j, 0f, 0xFFFF, 0f, 0f, STORY_LIFT, shade = EAST_SHADE)
        }
        // 지붕면 — **평면 지붕 판 4종**을 발자국 한 칸마다 한 장씩 깐다.
        // (납품 지붕 타일은 평면 판이 아니라 용마루 정상 조각이라 바둑판처럼 깔면 작은 피라미드
        //  장판처럼 보였다 — 육안 검수 4번. 이제 평면 판을 까는 것이 정본이다.)
        val deck = spot(out, u0, v0)
        deck.u = u0
        deck.v = v0
        deck.layer = CANOPY
        deck.tile = -1
        deck.roofDeck = true
        deck.roofKind = kind
        deck.wide = wide
        deck.deep = deep
        deck.z = roofZ
        deck.tint = -1
        deck.scale = 1f
        deck.key = keyOf(u0, v0, 5)
        // 굴뚝은 판면 위에 세운다.
        addObj(out, CHIMNEY, u0 + wide - 1, v0 - 1, 0f, 0xFFFF, 0f, 0f, roofZ + 8f)
    }

    /** 2층 벽 높이 — 1층 벽 위에 한 겹 더 쌓는다(px @1080). */
    const val STORY_LIFT = 30f

    /**
     * 광원(좌상단) 반대편인 **오른쪽(남동) 면**의 음영 배율.
     * 벽 타일 그림은 좌·우 면 밝기가 거의 같아(plaster 0.458/0.456) 그대로 두면 지붕 아래
     * 두 면이 같은 톤으로 붙어 입체감이 없다. 오른쪽 면만 6% 어둡게 해 톤 균형을 잡는다.
     */
    const val EAST_SHADE = 0.94f

    /** 지붕 높이 — 2층 벽 꼭대기 위로 판면이 앉도록 80px(판 두께 16px 이 처마로 벽을 덮는다). */
    const val ROOF_LIFT = 80f

    /** 판면을 타일 중심면에 그대로 앉힌다(발자국 중심 통과). */
    const val ROOF_DY = 0f

    /** 건물 그림자 오프셋 — 좌하단 방향 −10~18px. */
    const val SHADOW_DX = -14f

    /** 건물 그림자 오프셋( 아래로 ). */
    const val SHADOW_DY = 8f

    /**
     * 건물 발자국 다각형 — 화면 좌표(배율 1, 아이소 원점 기준) 4점 × (x,y). 오프셋 없음.
     */
    fun buildingShadowPolygon(u0: Int, v0: Int, wide: Int, deep: Int, out: FloatArray) {
        rectPolygon(u0, v0, u0 + wide, v0 + deep, 0f, SHADOW_DX, SHADOW_DY, out)
    }

    /** 건물 발자국(오프셋 없음) — 그림자와 대조해 그림자 띠 폭을 재는 데 쓴다. */
    fun buildingFootPolygon(u0: Int, v0: Int, wide: Int, deep: Int, out: FloatArray) {
        rectPolygon(u0, v0, u0 + wide, v0 + deep, 0f, 0f, 0f, out)
    }

    /**
     * 지붕 덮개 다각형 — 발자국 전체를 [ROOF_LIFT] 만큼 띄운 면(처마 여유 6px).
     * 납품 지붕 타일은 평면 판이 아니라 용마루 조각이라 바둑판처럼 깔면 피라미드 장판이 된다 —
     * 그래서 지붕은 타일 평균색의 **한 덩어리 면**으로 그리고, 용마루 쪽만 밝게 준다.
     */
    fun buildingRoofPolygon(u0: Int, v0: Int, wide: Int, deep: Int, out: FloatArray) {
        rectPolygon(u0, v0, u0 + wide, v0 + deep, ROOF_LIFT, 0f, ROOF_DY, out)
    }

    /** 지붕 뒷동(용마루 쪽) 면 — 지붕 경사를 읽히게 하는 밝은 부분. */
    fun buildingRoofUpper(u0: Int, v0: Int, wide: Int, deep: Int, out: FloatArray) {
        rectPolygon(u0, v0, u0 + wide, v0 + kotlin.math.max(1, (deep + 1) / 2), ROOF_LIFT, 0f, ROOF_DY, out)
    }

    /** 타일 사각형 (u0,v0)-(u1,v1) 의 네 모서리를 화면 좌표로 — 위 → 오른쪽 → 아래 → 왼쪽. */
    private fun rectPolygon(
        u0: Int, v0: Int, u1: Int, v1: Int, z: Float, dx: Float, dy: Float, out: FloatArray,
    ) {
        val us = intArrayOf(u0, u1, u1, u0)
        val vs = intArrayOf(v0, v0, v1, v1)
        for (k in 0 until 4) {
            out[k * 2] = IsoGrid.footX(us[k].toFloat(), vs[k].toFloat()) + dx
            out[k * 2 + 1] = IsoGrid.footY(us[k].toFloat(), vs[k].toFloat()) - IsoGrid.HALF_H - z + dy
        }
    }

    private fun neighborIsland(grid: IntArray, w: Int, h: Int, u: Int, v: Int): Boolean {
        if (u <= 0 || v <= 0 || u >= w - 1 || v >= h - 1) return true
        val t = grid[v * w + u]
        for (i in 0 until 4) {
            val nu = u + IsoGrid.EDGE_DU[i]
            val nv = v + IsoGrid.EDGE_DV[i]
            if (grid[nv * w + nu] != t) return true
        }
        return false
    }

    /** 이번 수집에 쓰는 풀(렌더 스레드 단일 호출). collect 가 설정한다. */
    private var pool: SpotPool? = null

    private fun spot(out: ArrayList<Spot>, u: Int, v: Int): Spot {
        val s = pool?.obtain(u, v) ?: Spot()
        out.add(s)
        return s
    }

    private fun addObj(
        out: ArrayList<Spot>, tile: Int, u: Int, v: Int, h: Float, alpha: Int,
        du: Float = 0f, dv: Float = 0f, z: Float = 0f, sat: Float = 1f, shade: Float = 1f,
    ) {
        if (tile < 0) return
        val s = spot(out, u, v)
        s.u = u
        s.v = v
        s.tile = tile
        s.layer = OBJECT
        s.du = du
        s.dv = dv
        s.z = z
        s.sat = sat
        s.shade = shade
        s.key = keyOf(u, v, 1)
    }

    /**
     * 수관 하나. [shape] >= 0 이면 나무 종(0..4)으로 보고 **크기·색 3단 변형**을 준다.
     * 지붕처럼 반복이 문제되지 않는 것은 shape = -1 로 두어 기준 배율을 쓴다.
     */
    private fun addCanopy(
        out: ArrayList<Spot>, tile: Int, u: Int, v: Int, h: Float, du: Float, dv: Float,
        z: Float = 0f, shape: Int = -1,
    ) {
        if (tile < 0) return
        val s = spot(out, u, v)
        s.u = u
        s.v = v
        s.tile = tile
        s.layer = CANOPY
        s.du = du
        s.dv = dv
        s.z = z
        if (shape >= 0) {
            val variant = TerrainLight.canopyVariant(u, v, shape)
            s.variant = variant
            s.tint = TerrainLight.canopyTint(variant)
            s.scale = TerrainLight.canopyScale(variant)
        } else {
            // 지붕은 반복 문제가 없고 색 단을 주면 벽과 톤이 뜨므로 원본 색을 쓴다.
            s.tint = -1
        }
        s.key = keyOf(u, v, 2)
    }

    private fun addDecal(out: ArrayList<Spot>, tile: Int, u: Int, v: Int, h: Float, alpha: Int) {
        if (tile < 0) return
        val s = spot(out, u, v)
        s.u = u
        s.v = v
        s.tile = tile
        s.layer = DECAL
        s.key = keyOf(u, v, 0)
    }

    private fun addLoop(
        out: ArrayList<Spot>, group: Int, u: Int, v: Int, alpha: Int,
        du: Float = 0f, dv: Float = 0f, z: Float = 0f,
    ) {
        val s = spot(out, u, v)
        s.u = u
        s.v = v
        s.tile = -1
        s.layer = CANOPY
        s.loopGroup = group
        s.du = du
        s.dv = dv
        s.z = z
        s.key = keyOf(u, v, 3)
    }

    private fun addGlow(
        out: ArrayList<Spot>, group: Int, u: Int, v: Int, alpha: Int,
        du: Float = 0f, dv: Float = 0f, z: Float = 0f,
    ) {
        val s = spot(out, u, v)
        s.u = u
        s.v = v
        s.tile = -1
        s.layer = GLOW
        s.loopGroup = group
        s.glow = true
        s.du = du
        s.dv = dv
        s.z = z
        s.key = keyOf(u, v, 4)
    }

    private fun keyOf(u: Int, v: Int, kind: Int): Long =
        (u.toLong() shl 32) or (v.toLong() and 0xffffffffL) xor (kind.toLong() shl 60)
}
