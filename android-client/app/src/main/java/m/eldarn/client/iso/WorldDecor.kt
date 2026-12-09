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
            s.key = 0L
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
        /** 수관 페이드 키(타일 하나가 여러 수관을 가질 수 있어 u,v 로 만든다). */
        var key = 0L
        var active = false
    }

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
    private val AWNING = intArrayOf(id("tile.building.awning"), id("tile.building.awning_b"))
    private val SIGN = id("tile.building.sign_board")

    /** 루프 그룹 인덱스([Tech001Tables.LOOP_GROUPS] 순서). */
    const val LOOP_WATER = 0
    const val LOOP_TORCH = 1
    const val LOOP_TORCH_GLOW = 2
    const val LOOP_BRAZIER = 3
    const val LOOP_BRAZIER_GLOW = 4

    private fun pick(list: IntArray, h: Float): Int =
        if (list.isEmpty()) -1 else list[((h * list.size).toInt()).coerceIn(0, list.size - 1)]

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
                        addCanopy(out, canopy, u, v, h3, du, dv)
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
                if (h1 < 0.004f) addObj(out, WELL, u, v, h3, 0xFFFF)
                else if (h1 < 0.012f) addObj(out, pick(BARREL, h2), u, v, h3, 0xFFFF)
                else if (h1 < 0.018f) addObj(out, pick(CRATE, h2), u, v, h3, 0xFFFF)
                else if (h1 < 0.022f) addObj(out, CART, u, v, h3, 0xFFFF)
                else if (h1 < 0.030f) addObj(out, pick(AWNING, h2), u, v, h3, 0xFFFF)
                else if (h1 < 0.034f) addObj(out, SIGN, u, v, h3, 0xFFFF)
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
     * 건물 한 채 — 벽(오브젝트) + 지붕(수관) + 굴뚝.
     * 지붕은 벽 높이(≈34px @1080)만큼 띄워 **벽 위에 얹히게** 한다. 지붕은 가림 레이어라
     * 플레이어가 뒤로 들어가면 페이드된다(§7).
     */
    fun building(u0: Int, v0: Int, wide: Int, deep: Int, h: Float, out: ArrayList<Spot>) {
        val wall = pick(WALL_BUILDING, h)
        val roof = pick(ROOF, h)
        for (j in 0 until deep) {
            for (i in 0 until wide) {
                val front = j == deep - 1
                val tile = if (front && i == wide / 2) WALL_BUILDING[3] else wall
                addObj(out, tile, u0 + i, v0 + j, 0f, 0xFFFF)
            }
        }
        // 지붕은 뒤쪽 rows 에만 얹어 앞면 벽(문·창)이 보이게 한다.
        for (j in 0 until deep - 1) {
            for (i in 0 until wide) {
                addCanopy(out, roof, u0 + i, v0 + j, h, 0f, 0f, ROOF_LIFT)
            }
        }
        addObj(out, CHIMNEY, u0 + wide - 1, v0 - 1, 0f, 0xFFFF, 0f, 0f, ROOF_LIFT + 8f)
    }

    /** 벽 높이(px @1080) — 지붕을 이만큼 띄운다. */
    const val ROOF_LIFT = 34f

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
        du: Float = 0f, dv: Float = 0f, z: Float = 0f,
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
        s.key = keyOf(u, v, 1)
    }

    private fun addCanopy(
        out: ArrayList<Spot>, tile: Int, u: Int, v: Int, h: Float, du: Float, dv: Float, z: Float = 0f,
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
