package m.redmoonm.client.render

import java.util.Random

/**
 * 지역 타일 지도(순수 Kotlin, 안드로이드 의존 없음).
 *
 * 48×36 타일. 값은 `tile-map.json` 의 지형(legend) id 다.
 *  - 0 바다 · 1 모래 · 2 풀 · 3 숲 · 4 길 · 5 강 · 6 산 · 7 절벽 · 8 성벽 · 9 유적 · 10 다리
 *  - 11 던전 · 12 용암 · 13 설원 · 14 광장 석판
 *
 * 지도는 시드 고정 생성이라 같은 mapId 는 항상 같은 지형이 나온다(재현·검증 가능).
 * 지형 사이 경계 타일 선택은 `tile-map.json` 규칙([TileRules])이 담당한다.
 */
object WorldMap {
    const val W = 48
    const val H = 36

    fun name(mapId: Int): String = when (mapId) {
        1 -> "새벽 광장"
        2 -> "안개 숲"
        3 -> "폐광 입구"
        else -> "지역 $mapId"
    }

    fun subName(mapId: Int): String = when (mapId) {
        1 -> "아르덴 대륙 · 마을"
        2 -> "아르덴 대륙 · 사냥터"
        3 -> "아르덴 대륙 · 던전"
        else -> "아르덴 대륙"
    }

    fun isVillage(mapId: Int): Boolean = mapId == 1

    fun isDungeon(mapId: Int): Boolean = mapId == 3

    /** 지형 id 격자(행 우선). */
    fun ground(mapId: Int): IntArray = when (mapId) {
        1 -> village()
        2 -> field()
        3 -> dungeon()
        else -> field()
    }

    /** 장식 격자(0 없음, 29 나무, 30 담장, 31 성문). 지면 위에 덧그린다. */
    fun decor(mapId: Int): IntArray = when (mapId) {
        1 -> villageDecor()
        2 -> fieldDecor()
        else -> IntArray(W * H)
    }

    private fun idx(x: Int, y: Int) = y * W + x

    private fun village(): IntArray {
        val g = IntArray(W * H) { GRASS }
        val rnd = Random(1001)
        // 동쪽 강 + 다리
        for (y in 0 until H) for (x in 41 until W) g[idx(x, y)] = RIVER
        for (y in 16..18) for (x in 41 until W) g[idx(x, y)] = BRIDGE
        for (y in 15..15) for (x in 40..W - 1) g[idx(x, y)] = SAND
        for (y in 19..19) for (x in 40..W - 1) g[idx(x, y)] = SAND
        // 북서 숲 + 성벽 뒤 숲(벽 위로 수관이 보여 깊이가 생긴다)
        for (y in 1..9) for (x in 1..13) g[idx(x, y)] = FOREST
        for (y in 0..8) for (x in 14..40) g[idx(x, y)] = FOREST
        // 북동 산
        for (y in 1..6) for (x in 34..38) g[idx(x, y)] = MOUNTAIN
        // 광장 석판(가운데만) — 나머지는 풀·길로 두어 회색 판떼기가 화면을 덮지 않게 한다
        for (y in 14..22) for (x in 19..29) g[idx(x, y)] = PLAZA
        // 길: 성문 안쪽은 곧게, 바깥은 굽이치게(직선 계단 금지)
        for (y in 0 until H) {
            val wobble = if (y in 10..26) 0 else Math.round(2.2 * Math.sin(y * 0.55)).toInt()
            for (x in 23 + wobble..25 + wobble) g[idx(x.coerceIn(0, W - 1), y)] = ROAD
        }
        for (x in 0..40) {
            val wobble = if (x in 17..31) 0 else Math.round(2.0 * Math.sin(x * 0.42)).toInt()
            for (y in 17 + wobble..19 + wobble) g[idx(x, y.coerceIn(0, H - 1))] = ROAD
        }
        // 성벽(북쪽) + 성문 자리
        for (x in 15..33) { g[idx(x, 10)] = WALL; g[idx(x, 11)] = WALL }
        for (x in 23..25) { g[idx(x, 10)] = ROAD; g[idx(x, 11)] = ROAD }
        // 남쪽 유적 조각
        for (y in 28..32) for (x in 5..9) if (rnd.nextInt(4) != 0) g[idx(x, y)] = RUINS
        // 서쪽 호수
        for (y in 23..29) for (x in 0..4) g[idx(x, y)] = RIVER
        return g
    }

    private fun villageDecor(): IntArray {
        val d = IntArray(W * H)
        val g = village()
        for (y in 0 until H) for (x in 0 until W) {
            val t = g[idx(x, y)]
            val hash = hash(x, y, 7)
            if (t == GRASS && x in 16..32 && (y == 11 || y == 25) && hash % 3 != 0) d[idx(x, y)] = FENCE
        }
        d[idx(24, 10)] = GATE
        return d
    }

    private fun field(): IntArray {
        val g = IntArray(W * H) { GRASS }
        val rnd = Random(2002)
        // 서쪽 큰 숲 + 공터
        for (y in 0 until H) for (x in 0 until 17) g[idx(x, y)] = FOREST
        for (y in 20..26) for (x in 5..11) g[idx(x, y)] = GRASS
        for (y in 4..8) for (x in 2..6) g[idx(x, y)] = GRASS
        // 북쪽 절벽
        for (y in 0..1) for (x in 17 until W) g[idx(x, y)] = CLIFF
        for (y in 2..3) for (x in 30..47) g[idx(x, y)] = ROCK
        // 대각 강
        for (y in 0 until H) {
            val cx = 34 - (y * 12 / H)
            for (x in cx - 1..cx + 1) if (x in 0 until W) g[idx(x, y)] = RIVER
        }
        // 길은 굽이치고, 다리는 **강 폭(5칸)만** 놓는다(전폭 판자길 금지).
        for (x in 0..47) {
            val wobble = if (x in 26..30) 0 else Math.round(2.0 * Math.sin(x * 0.33)).toInt()
            val tile = if (x in 26..30) BRIDGE else ROAD
            for (y in 17 + wobble..19 + wobble) g[idx(x, y.coerceIn(0, H - 1))] = tile
        }
        // 유적
        for (y in 23..30) for (x in 36..43) if (rnd.nextInt(5) != 0) g[idx(x, y)] = RUINS
        // 남동 늪(물)
        for (y in 32..35) for (x in 30..38) g[idx(x, y)] = RIVER
        return g
    }

    private fun fieldDecor(): IntArray {
        val d = IntArray(W * H)
        val g = field()
        return d
    }

    private fun dungeon(): IntArray {
        val g = IntArray(W * H) { DUNGEON }
        val rnd = Random(3003)
        // 외곽 암벽
        for (x in 0 until W) { g[idx(x, 0)] = CLIFF; g[idx(x, H - 1)] = CLIFF }
        for (y in 0 until H) { g[idx(0, y)] = CLIFF; g[idx(W - 1, y)] = CLIFF }
        // 기둥·암벽 덩어리
        for (y in 5..12) for (x in 6..12) if (rnd.nextInt(3) != 0) g[idx(x, y)] = CLIFF
        for (y in 22..30) for (x in 32..40) if (rnd.nextInt(3) != 0) g[idx(x, y)] = ROCK
        for (y in 6..10) for (x in 34..38) g[idx(x, y)] = ROCK
        // 용암 웅덩이
        for (y in 14..20) for (x in 18..25) {
            val dx = x - 21.5f
            val dy = y - 17f
            if (dx * dx / 12f + dy * dy / 8f < 1f) g[idx(x, y)] = LAVA
        }
        for (y in 26..30) for (x in 8..14) if (rnd.nextInt(4) != 0) g[idx(x, y)] = LAVA
        // 바닥 변형: 오래된 석판(유적)을 섞어 32px 반복을 깬다.
        for (y in 0 until H) for (x in 0 until W) {
            if (g[idx(x, y)] == DUNGEON && hash(x, y, 31) % 100 < 18) g[idx(x, y)] = RUINS
        }
        // 자갈 통로(굽이치게)
        for (x in 0 until W) {
            val wobble = Math.round(1.8 * Math.sin(x * 0.3)).toInt()
            for (y in 17 + wobble..19 + wobble) if (g[idx(x, y.coerceIn(0, H - 1))] != CLIFF) g[idx(x, y.coerceIn(0, H - 1))] = ROAD
        }
        return g
    }

    /** tile-map.json 규칙과 같은 해시(안정·재현). */
    fun hash(x: Int, y: Int, salt: Int): Int {
        var h = x * 73856093 xor y * 19349663 xor salt * 83492791
        h = h xor (h ushr 13)
        h *= 0x5bd1e995
        h = h xor (h ushr 15)
        return h and 0x7FFFFFFF
    }

    const val SEA = 0
    const val SAND = 1
    const val GRASS = 2
    const val FOREST = 3
    const val ROAD = 4
    const val RIVER = 5
    const val MOUNTAIN = 6
    const val ROCK = 6
    const val CLIFF = 7
    const val WALL = 8
    const val RUINS = 9
    const val BRIDGE = 10
    const val DUNGEON = 11
    const val LAVA = 12
    const val SNOW = 13
    const val PLAZA = 14

    const val TREE = 29
    const val FENCE = 30
    const val GATE = 31
}
