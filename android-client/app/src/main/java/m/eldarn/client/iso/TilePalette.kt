package m.eldarn.client.iso

import m.eldarn.client.render.WorldMap

/**
 * 지형 코드 → ③ 아이소 타일 선택.
 *
 * 납품 타일은 ①잔디·흙·자갈·판석·모래·숲바닥·진흙 기본 변형, ②전이 4쌍(grass_dirt ·
 * grass_gravel · gravel_flagstone · flagstone_sand), ③물 8프레임 + 물가 호안 16종으로 이루어진다.
 *
 * 규칙(③ `src/scene.py` 가 검수한 규칙을 일반화)
 *  1. 물: 육지 이웃이 하나라도 있으면 `shore_mXX`(비트 = **육지** 이웃), 없으면 물 기본 프레임.
 *  2. 육지: 전이쌍 (A,B) 에서 이 칸이 A 이고 이웃에 B 가 있으면 `A_B_mXX`,
 *     비트 = **이 칸과 같은 재질** 이웃(그 변은 A 색이 유지되고 나머지 변에서 B 가 스민다).
 *     여러 쌍이 걸리면 표 순서(grass_dirt → grass_gravel → gravel_flagstone → flagstone_sand)가 이긴다.
 *  3. 그 밖에는 재질별 기본 변형을 (u,v) 해시로 고른다.
 *
 * 지형 코드는 서버 시드([WorldMap])의 0~14 를 그대로 받는다.
 */
object TilePalette {
    /** 재질 코드(생성 표 [Tech001Tables.MAT_*] 순서와 같다). */
    const val GRASS = 0
    const val DIRT = 1
    const val GRAVEL = 2
    const val FLAGSTONE = 3
    const val SAND = 4
    const val FOREST = 5
    const val MUD = 6
    const val WATER = 7

    val MAT_NAMES = arrayOf("grass", "dirt", "gravel", "flagstone", "sand", "forest", "mud", "water")

    /** 지형 코드 → 재질. 11 던전은 판석, 12 용암은 진흙, 13 설원은 모래, 14 광장은 판석. */
    fun materialOf(terrain: Int): Int = when (terrain) {
        WorldMap.SEA, WorldMap.RIVER -> WATER
        WorldMap.SAND, WorldMap.SNOW -> SAND
        WorldMap.GRASS -> GRASS
        WorldMap.FOREST -> FOREST
        WorldMap.ROAD, WorldMap.WALL, WorldMap.RUINS, WorldMap.DUNGEON, WorldMap.PLAZA -> FLAGSTONE
        WorldMap.MOUNTAIN, WorldMap.CLIFF, WorldMap.BRIDGE -> GRAVEL
        WorldMap.LAVA -> MUD
        else -> GRASS
    }

    private fun baseVariants(mat: Int): IntArray = when (mat) {
        GRASS -> Tech001Tables.MAT_GRASS
        DIRT -> Tech001Tables.MAT_DIRT
        GRAVEL -> Tech001Tables.MAT_GRAVEL
        FLAGSTONE -> Tech001Tables.MAT_FLAGSTONE
        SAND -> Tech001Tables.MAT_SAND
        FOREST -> Tech001Tables.MAT_FOREST
        MUD -> Tech001Tables.MAT_MUD
        else -> Tech001Tables.MAT_GRASS
    }

    private fun terrainAt(grid: IntArray, w: Int, h: Int, u: Int, v: Int): Int {
        if (u < 0 || v < 0 || u >= w || v >= h) return -1
        return grid[v * w + u]
    }

    /** 물 타일인가(루프 애니메이션 대상). */
    fun isWater(terrain: Int): Boolean = materialOf(terrain) == WATER

    /** (u,v) 칸에 깔 타일 인덱스. 물은 [waterFrame] 로 애니메이션한다. */
    fun tileIndexAt(u: Int, v: Int, grid: IntArray, w: Int, h: Int): Int {
        val terrain = terrainAt(grid, w, h, u, v)
        val hash0 = IsoGrid.hash01(u, v, 17)
        // 지도 밖은 잔디로 이어 깐다(가장자리 검은 여백 0). 변형은 해시로 돌려 반복을 줄인다.
        if (terrain < 0) {
            val list0 = baseVariants(GRASS)
            return list0[variantIndex(u, v, hash0, list0.size)]
        }
        val mat = materialOf(terrain)
        val hash = hash0
        if (mat == WATER) {
            var land = 0
            for (i in 0 until 4) {
                val t = terrainAt(grid, w, h, u + IsoGrid.EDGE_DU[i], v + IsoGrid.EDGE_DV[i])
                if (t >= 0 && materialOf(t) != WATER) land = land or IsoGrid.EDGE_BIT[i]
            }
            if (land != 0) return Tech001Tables.WATER_SHORE[land]
            return Tech001Tables.WATER_FRAMES[(hash * Tech001Tables.WATER_FRAMES.size).toInt()
                .coerceIn(0, Tech001Tables.WATER_FRAMES.size - 1)]
        }
        // 전이쌍 판정
        for (p in Tech001Tables.TRANS_A.indices) {
            val a = Tech001Tables.TRANS_A[p]
            val b = Tech001Tables.TRANS_B[p]
            val other = when (mat) {
                a -> b
                b -> a
                else -> -1
            }
            if (other < 0) continue
            var found = false
            var own = 0
            for (i in 0 until 4) {
                val t = terrainAt(grid, w, h, u + IsoGrid.EDGE_DU[i], v + IsoGrid.EDGE_DV[i])
                val m = if (t < 0) mat else materialOf(t)
                if (m == other) found = true
                if (t < 0 || m == mat) own = own or IsoGrid.EDGE_BIT[i]
            }
            if (found) return Tech001Tables.TRANS_TILES[p][own]
        }
        val list = baseVariants(mat)
        return list[variantIndex(u, v, hash, list.size)]
    }

    /**
     * 기본 변형 선택 — **이웃과 같은 변형이 붙지 않게** 한다.
     *
     * 순수 해시로 고르면 8변형 중 이웃이 같은 경우가 1/8 생겨 바둑판처럼 반복이 보인다.
     * `(3u+5v) % n` 은 어떤 n(5~8)에서도 동/서 이웃과 3·5 만큼 달라 절대 같지 않고,
     * 3타일마다 바뀌는 저주파 지터(0~2)를 더해 규칙성도 깬다.
     */
    fun variantIndex(u: Int, v: Int, hash: Float, count: Int): Int {
        if (count <= 1) return 0
        val coarse = (IsoGrid.hash01(Math.floorDiv(u, 3), Math.floorDiv(v, 3), 5) * 3f).toInt()
        return ((u * 3 + v * 5 + coarse) % count + count) % count
    }

    /** 물 애니메이션 프레임(8프레임 루프). 정적 물 타일 대신 쓴다. */
    fun waterFrame(nowMs: Long): Int {
        val fps = Tech001Tables.LOOP_FPS[0]
        val f = (nowMs / 1000f * fps).toInt()
        return ((f % 8) + 8) % 8
    }

    /** 물가(호안) 타일인가 — 물 애니메이션을 덮어쓸지 결정. */
    fun isShore(tileIndex: Int): Boolean {
        for (i in Tech001Tables.WATER_SHORE.indices) if (Tech001Tables.WATER_SHORE[i] == tileIndex) return true
        return false
    }
}
