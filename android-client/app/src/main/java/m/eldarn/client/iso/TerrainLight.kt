package m.eldarn.client.iso

import m.eldarn.client.render.WorldMap

/**
 * 지형 **톤·빛 보정 규칙**(순수 Kotlin).
 *
 * 김유담 님 육안 검수(2026-12-10) 7건 중 화면 전체에 걸리는 것들을 여기 모은다.
 *  · 숲은 균일하게 밝히지 않고 **수관 하이라이트 + 틈새 빛(dappled light)** 으로 밝힌다.
 *  · 잔디는 형광 초록 대신 **올리브·황록 6단**으로 눕히고, 512px 대면적 얼룩을 얹는다.
 *  · 판석은 512px 얼룩으로 반복 띠를 깨고, 채도를 소폭 올린다.
 *
 * 앱 렌더러([m.eldarn.client.render.IsoWorldRenderer])와 골든 씬 렌더러
 * (`android-client/tools/golden/GoldenScenes.kt`)가 **같은 표·같은 식**을 쓰므로
 * 화면이 곧 규칙의 결과다.
 *
 * 좌표는 타일 (u,v) 이고, 화면 이동량은 배율 1에서 u 한 칸 = 32px, v 한 칸 = 16px 이다.
 * 따라서 "512px 얼룩"은 u 로 16칸, v 로 32칸이다([BLOTCH_CELL_U]·[BLOTCH_CELL_V]).
 */
object TerrainLight {

    // ---------------------------------------------------------------- 지형 톤

    /** 따뜻한 석조 — R ≥ G > B. */
    const val TONE_STONE = 0

    /** 숲·풀 — G ≥ R ≥ B. */
    const val TONE_FOREST = 1

    /** 모래·용암·물 — 별도 기준 없음. */
    const val TONE_OTHER = 2

    /** 지형 코드 → 톤. 판석으로 깔리는 길·던전·유적·성벽·광장은 모두 석조다. */
    fun toneOf(terrain: Int): Int = when (terrain) {
        WorldMap.GRASS, WorldMap.FOREST -> TONE_FOREST
        WorldMap.PLAZA, WorldMap.ROAD, WorldMap.DUNGEON, WorldMap.RUINS, WorldMap.WALL,
        WorldMap.MOUNTAIN, WorldMap.CLIFF, WorldMap.BRIDGE -> TONE_STONE
        else -> TONE_OTHER
    }

    /** 톤 이름(보고·검사용). */
    fun toneName(tone: Int): String = when (tone) {
        TONE_STONE -> "stone"
        TONE_FOREST -> "forest"
        else -> "other"
    }

    // ---------------------------------------------------------------- 512px 얼룩

    /** 512px 얼룩 한 변(타일 u 칸). u 한 칸 = 32px. */
    const val BLOTCH_CELL_U = 16

    /** 512px 얼룩 한 변(타일 v 칸). v 한 칸 = 16px. */
    const val BLOTCH_CELL_V = 32

    /** 얼룩을 그릴 때 쓰는 반지름(px). 겹쳐 그려 512px 무늬를 만든다. */
    const val BLOTCH_RADIUS_PX = 420f

    private fun smooth(t: Float): Float = t * t * (3f - 2f * t)

    /** 부드러운 값 잡음 — 이웃 얼룩이 이어지도록 쌍선형 보간한다. 결과 −1..1. */
    fun blotch(u: Float, v: Float): Float {
        val x = u / BLOTCH_CELL_U
        val y = v / BLOTCH_CELL_V
        val xi = kotlin.math.floor(x).toInt()
        val yi = kotlin.math.floor(y).toInt()
        val fx = smooth(x - xi)
        val fy = smooth(y - yi)
        val a = IsoGrid.hash01(xi, yi, 71) * 2f - 1f
        val b = IsoGrid.hash01(xi + 1, yi, 71) * 2f - 1f
        val c = IsoGrid.hash01(xi, yi + 1, 71) * 2f - 1f
        val d = IsoGrid.hash01(xi + 1, yi + 1, 71) * 2f - 1f
        val top = a + (b - a) * fx
        val bot = c + (d - c) * fx
        return top + (bot - top) * fy
    }

    /** 512px 얼룩 **밝은 점** 알파 — 판석(광장)은 한 단계 더, 숲은 조금 더 올렸다(2026-12-10 요청). */
    fun blotchLightAlpha(tone: Int): Float = when (tone) {
        TONE_STONE -> 0.095f      // 이전 0.075
        TONE_FOREST -> 0.084f     // 이전 0.075
        else -> 0.075f
    }

    /** 512px 얼룩 **어두운 점** 알파 — 밝은 점과 같은 방향으로 함께 올린다. */
    fun blotchDarkAlpha(tone: Int): Float = when (tone) {
        TONE_STONE -> 0.130f      // 이전 0.105
        TONE_FOREST -> 0.116f     // 이전 0.105
        else -> 0.105f
    }

    /**
     * 512px 얼룩의 채널 배율. 밝은 얼룩은 톤 쪽으로 색이 돌고, 어두운 얼룩은 눌린다.
     * 숲은 초록 쪽(수관 그늘/볕), 석조는 따뜻한 쪽(햇볕 든 판석)으로 기울인다.
     */
    fun blotchGain(tone: Int, u: Float, v: Float, out: FloatArray): FloatArray {
        val b = blotch(u, v)
        when (tone) {
            TONE_FOREST -> {
                // 전투 씬 잔디의 512px 얼룩 대비를 조금 더(2026-12-10 요청).
                out[0] = 1f + 0.085f * b
                out[1] = 1f + 0.130f * b
                out[2] = 1f + 0.062f * b
            }
            TONE_STONE -> {
                // 광장 판석의 대각선 반복을 더 깨도록 512px 얼룩을 한 단계 상향(2026-12-10 요청).
                out[0] = 1f + 0.058f * b
                out[1] = 1f + 0.049f * b
                out[2] = 1f + 0.036f * b
            }
            else -> {
                out[0] = 1f + 0.045f * b
                out[1] = 1f + 0.045f * b
                out[2] = 1f + 0.045f * b
            }
        }
        return out
    }

    /** 얼룩이 그려질 격자점 범위를 화면 [uMin,uMax,vMin,vMax] 에서 잡는다(한 칸 여유). */
    fun blotchRange(uMin: Int, uMax: Int, vMin: Int, vMax: Int): IntArray = intArrayOf(
        Math.floorDiv(uMin, BLOTCH_CELL_U) - 1,
        Math.floorDiv(uMax, BLOTCH_CELL_U) + 1,
        Math.floorDiv(vMin, BLOTCH_CELL_V) - 1,
        Math.floorDiv(vMax, BLOTCH_CELL_V) + 1,
    )

    // ---------------------------------------------------------------- 틈새 빛(숲)

    /** 틈새 빛 격자 — u 로 5칸(160px), v 로 10칸(160px)마다 한 점. */
    const val DAPPLE_CELL_U = 5
    const val DAPPLE_CELL_V = 10

    /** 틈새 빛 한 점의 반지름(px). */
    const val DAPPLE_RADIUS_PX = 78f

    /**
     * 틈새 빛 자리 목록 — [out] 에 (중심 u, 중심 v, 반지름 px, 세기 0..1) 네 값을 넣는다.
     * 수관 틈으로 떨어지는 볕이라 **점마다 세기·자리가 다르고**, 세기가 0.2 미만인 점은 뺀다.
     */
    fun dappleSpots(
        cu0: Int,
        cu1: Int,
        cv0: Int,
        cv1: Int,
        out: ArrayList<FloatArray>,
    ) {
        for (bv in cv0..cv1) {
            for (bu in cu0..cu1) {
                val amp = IsoGrid.hash01(bu, bv, 107)
                if (amp < 0.55f) continue
                val halfU = (amp - 0.55f) / 0.45f          // 0..1
                val ju = bu * DAPPLE_CELL_U + IsoGrid.hash01(bu, bv, 101) * DAPPLE_CELL_U
                val jv = bv * DAPPLE_CELL_V + IsoGrid.hash01(bu, bv, 103) * DAPPLE_CELL_V
                val r = DAPPLE_RADIUS_PX * (0.72f + 0.42f * halfU)
                out.add(floatArrayOf(ju, jv, r, 0.30f + 0.70f * halfU))
            }
        }
    }

    /** 틈새 빛 격자 범위(한 칸 여유). */
    fun dappleRange(uMin: Int, uMax: Int, vMin: Int, vMax: Int): IntArray = intArrayOf(
        Math.floorDiv(uMin, DAPPLE_CELL_U) - 1,
        Math.floorDiv(uMax, DAPPLE_CELL_U) + 1,
        Math.floorDiv(vMin, DAPPLE_CELL_V) - 1,
        Math.floorDiv(vMax, DAPPLE_CELL_V) + 1,
    )

    // ---------------------------------------------------------------- 잔디 6단

    /**
     * 잔디 색 6단 — **올리브·황록**. 채도 0.40~0.45 대역에서 형광 초록으로 튀지 않게
     * G 를 1.1~1.3배로만 올리고 B 를 눌러 "눕힌" 잔디를 만든다.
     */
    val GRASS_GRADE = arrayOf(
        floatArrayOf(1.070f, 1.185f, 1.035f),   // 0 올리브(기준) — 잔디 타일 S ≈ 0.45
        floatArrayOf(1.120f, 1.235f, 1.075f),   // 1 황록(볕)
        floatArrayOf(1.030f, 1.145f, 0.995f),   // 2 청록 기운(그늘)
        floatArrayOf(1.100f, 1.215f, 1.045f),   // 3 연한 황록(마른 볕)
        floatArrayOf(1.060f, 1.175f, 1.055f),   // 4 올리브 그늘
        floatArrayOf(1.145f, 1.250f, 1.065f),   // 5 진한 황록
    )

    /**
     * 잔디 변형 선택 — 좌표 해시. 대각선 띠가 생기지 않도록 2×2 블록 해시에
     * 패리티를 더한다(이웃끼리 절대 같은 값이 나오지 않는다).
     */
    fun grassGrade(u: Int, v: Int): Int = blockIndex(u, v, GRASS_GRADE.size, 131)

    /** 판석 톤 보정 — 소폭 채도 상향(따뜻한 쪽). */
    val STONE_GRADE = floatArrayOf(1.012f, 0.997f, 0.972f)

    /** 모래·흙 등 나머지 지형의 중립 보정. */
    val NEUTRAL_GRADE = floatArrayOf(1.010f, 1.010f, 0.995f)

    /** 타일별 명도 지터 단계 수 — 앱과 골든이 같은 값을 쓰도록 양자화한다. */
    const val JITTER_STEPS = 8

    /**
     * 타일 한 장의 명도 지터(배율). 판석 이음매가 밝기까지 같아 대각선 띠로 보이던 것을 깬다.
     * 숲은 폭을 넓게(±8.5%), 석조는 좁게(±5.5%) 준다.
     */
    fun tileJitter(u: Int, v: Int, tone: Int): Float {
        val amp = if (tone == TONE_FOREST) 0.085f else 0.055f
        val q = jitterStep(u, v).toFloat() / JITTER_STEPS
        return 1f + amp * (q * 2f - 1f)
    }

    /** 지터 단계(0..[JITTER_STEPS]) — 앱 렌더러가 색 필터를 캐시하는 키. */
    fun jitterStep(u: Int, v: Int): Int =
        kotlin.math.round(IsoGrid.hash01(u, v, 307) * JITTER_STEPS).toInt().coerceIn(0, JITTER_STEPS)

    /** 지면 타일 보정 인덱스(0..5 잔디 6단 · 6 석조 · 7 중립) — 앱 렌더러의 필터 캐시 키. */
    fun groundGradeIndex(tone: Int, u: Int, v: Int): Int = when (tone) {
        TONE_FOREST -> grassGrade(u, v)
        TONE_STONE -> 6
        else -> 7
    }

    /** 지면 타일 최종 채널 배율 = 톤 보정 × 타일 지터. [out] 에 채운다. */
    fun groundGain(tone: Int, u: Int, v: Int, out: FloatArray): FloatArray {
        val base = when (tone) {
            TONE_FOREST -> GRASS_GRADE[grassGrade(u, v)]
            TONE_STONE -> STONE_GRADE
            else -> NEUTRAL_GRADE
        }
        val j = tileJitter(u, v, tone)
        out[0] = base[0] * j
        out[1] = base[1] * j
        out[2] = base[2] * j
        return out
    }

    // ---------------------------------------------------------------- 수관 변형

    /**
     * 수관 변형 수 — 나무 5종 × 크기 3단 × 색 3단 = 45조합 중 서로 다른 18가지를 쓴다.
     * (같은 덩어리가 격자로 반복되던 문제 해소 — 검수 6번)
     */
    val CANOPY_VARIANTS = 45

    /** 크기 3단 — 작은 덩어리·기준·큰 덩어리. */
    val CANOPY_SCALE = floatArrayOf(0.88f, 1.00f, 1.12f)

    /** 색 3단 — 그늘·기준·볕(수관 하이라이트). 볕 단이 숲 명도를 끌어올린다. */
    val CANOPY_GAIN = arrayOf(
        floatArrayOf(1.045f, 1.065f, 1.075f),   // 그늘
        floatArrayOf(1.215f, 1.235f, 1.195f),   // 기준(수관 하이라이트)
        floatArrayOf(1.375f, 1.395f, 1.295f),   // 볕(가장 밝은 잎)
    )

    /** 수관 변형 번호 = 나무 종(5) × 색 3단 × 크기 3단 = 45가지. */
    fun canopyVariant(u: Int, v: Int, shape: Int): Int {
        val s = ((shape % 5) + 5) % 5
        val size = blockIndex(u, v, 3, 149)            // 크기 단 0..2
        val tint = blockIndex(u, v, 3, 61)             // 색 단 0..2
        return (s * 3 + tint) * 3 + size
    }

    /** 변형 번호 → 크기 배율. */
    fun canopyScale(variant: Int): Float = CANOPY_SCALE[((variant % 3) + 3) % 3]

    /** 변형 번호 → 색 배율 인덱스(0..2). */
    fun canopyTint(variant: Int): Int = ((variant / 3) % 3 + 3) % 3

    // ---------------------------------------------------------------- 장식 보정

    /**
     * 장식 타일 채도 배율 — 1.0 이면 그대로, 작을수록 회색 쪽으로 당긴다.
     * 우물 물(청록 원판)은 팔레트 밖 고채도라 0.40 으로 낮춰 채도 0.3 이하로 만든다.
     */
    const val WELL_SATURATION = 0.40f

    /** 픽셀 한 점의 채도(V 기준) — 검사·보고용. */
    fun saturationOf(r: Float, g: Float, b: Float): Float {
        val v = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        return if (v <= 0f) 0f else (v - mn) / v
    }

    // ---------------------------------------------------------------- 공통

    /** 2×2 블록 해시 + 패리티 — 이웃 칸과 값이 겹치지 않으면서 대각선 띠도 만들지 않는다. */
    private fun blockIndex(u: Int, v: Int, count: Int, seed: Int): Int {
        if (count <= 1) return 0
        val block = (IsoGrid.hash01(Math.floorDiv(u, 2), Math.floorDiv(v, 2), seed) * count)
            .toInt().coerceIn(0, count - 1)
        val parity = (u and 1) + 2 * (v and 1)
        return (block + parity) % count
    }
}
