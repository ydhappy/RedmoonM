package m.eldarn.client.iso

/**
 * **평면 지붕 판**(flat roof panel) 규칙 — 순수 Kotlin.
 *
 * 김유담 님 요청(2026-12-10): 지붕 면을 용마루 정상 조각의 반복이 아니라 **64×64 평면 판 4종**
 * (널판·기와·짚·석판)으로 채운다. 판 하나는 발판 다이아몬드(64×32) 위면 + 16px 두께(처마)이고,
 * 지붕 발자국 한 칸마다 판을 한 장씩 깐다.
 *
 * 규격
 *  · 한 판 안 명도 편차 ±6% 이내 — 판 아트(`work/eldarn-art-tech001-tiles/src/buildings.py`
 *    `flat_roof_panel`)가 지키고, 여기서는 판 사이에만 ±3% 톤 지터를 주어 이웃 판이 픽셀까지
 *    같아 보이지 않게 한다(게이트 G5).
 *  · 마루는 **상단 1줄만** 밝게([RIDGE_GAIN]).
 *  · 처마 밴드는 이전(0.62)보다 **0.04 어둡게**([EAVE_SHADE] 0.52 — 기준색 0.40 에서 0.04).
 *  · 지붕 전체는 벽보다 살짝 어둡게 유지한다(판 평균 명도 0.40, 벽 p50 ~0.45).
 *
 * 앱 렌더러([m.eldarn.client.render.IsoWorldRenderer])와 골든 씬 렌더러
 * (`android-client/tools/golden/GoldenScenes.kt`)가 이 표·좌표식을 **같이** 쓴다.
 */
object RoofPanels {

    /** 널판(plank) — 나무 널을 이어 깐 지붕. */
    const val KIND_PLANK = 0

    /** 기와(tile) — 흙을 구워 만든 기와. */
    const val KIND_TILE = 1

    /** 짚(thatch) — 짚을 눕혀 엮은 지붕. */
    const val KIND_THATCH = 2

    /** 석판(slate) — 얇게 쪼갠 돌판. */
    const val KIND_SLATE = 3

    /** 판 종류 수. */
    const val KINDS = 4

    /** 판 한 장의 픽셀 크기(정사각). */
    const val PANEL_PX = 64

    /** 판 타일 id — [Tech001Tables.TILE_IDS] 순서와 무관하게 이름으로 찾는다. */
    val TILE_IDS = arrayOf(
        "tile.building.roof_flat_plank",
        "tile.building.roof_flat_tile",
        "tile.building.roof_flat_thatch",
        "tile.building.roof_flat_slate",
    )

    /** 판 종류 이름(보고·검사용). */
    val KIND_NAMES = arrayOf("plank", "tile", "thatch", "slate")

    /**
     * 판 종류별 평균색 — 아트(`tile_building_roof_flat_*.png`)의 불투명 픽셀 평균을 그대로 옮겼다.
     * 지붕 바탕(밑칠)과 용마루·처마 선 색을 만드는 데 쓴다(둘 다 같은 표를 본다).
     */
    val BASE_RGB = arrayOf(
        intArrayOf(101, 83, 65),     // plank  #655341
        intArrayOf(101, 87, 78),     // tile   #65574E
        intArrayOf(100, 91, 66),     // thatch #645B42
        intArrayOf(92, 96, 101),     // slate  #5C6065
    )

    /** 용마루 밝기 배율 — 지붕 상단(뒤쪽 두 변) 1px 만 밝게. */
    const val RIDGE_GAIN = 1.12f

    /** 처마 밴드 어둡기 — 이전 처마 테 0.62 에서 0.10 낮춰 화면 명도 0.04 어둡게. */
    const val EAVE_SHADE = 0.52f

    /** 판 사이 톤 지터 폭(±3%) — 이웃 판이 같은 픽셀로 보이지 않게 한다. */
    const val PANEL_JITTER_AMP = 0.030f

    /** 지터 단계 수 — 앱 렌더러가 색 필터를 캐시하는 키. */
    const val PANEL_JITTER_STEPS = 4

    /** 종류 번호 → 판 타일 인덱스(없으면 -1). */
    fun panelTile(kind: Int): Int = Tech001Tables.tileIndex(TILE_IDS[kindIndex(kind)])

    private fun kindIndex(kind: Int): Int = ((kind % KINDS) + KINDS) % KINDS

    /** 종류 번호 정규화(0..3). */
    fun normalize(kind: Int): Int = kindIndex(kind)

    /** 종류 이름. */
    fun kindName(kind: Int): String = KIND_NAMES[kindIndex(kind)]

    /** 이름 → 종류 번호(모르면 -1). */
    fun kindOf(name: String): Int = KIND_NAMES.indexOf(name)

    /**
     * 건물 발자국 → 판 종류. 같은 자리는 언제나 같은 판을 쓴다(결정적).
     * 네 종류가 고르게 나오도록 해시를 4로 접는다.
     */
    fun kindFor(u0: Int, v0: Int): Int =
        (IsoGrid.hash01(u0, v0, 409) * KINDS).toInt().coerceIn(0, KINDS - 1)

    /** 판 하나의 톤 지터 단계(0..[PANEL_JITTER_STEPS]). 앱 렌더러의 필터 캐시 키. */
    fun jitterStep(u: Int, v: Int): Int =
        kotlin.math.round(IsoGrid.hash01(u, v, 419) * PANEL_JITTER_STEPS)
            .toInt().coerceIn(0, PANEL_JITTER_STEPS)

    /** 판 하나의 채널 배율 = 1 ± [PANEL_JITTER_AMP]. */
    fun panelGain(u: Int, v: Int): Float {
        val q = jitterStep(u, v).toFloat() / PANEL_JITTER_STEPS
        return 1f + PANEL_JITTER_AMP * (q * 2f - 1f)
    }

    /** 종류별 바탕색(0..255). */
    fun baseColor(kind: Int): IntArray = BASE_RGB[kindIndex(kind)]

    /** 용마루 선 색 — 바탕색 × [RIDGE_GAIN]. */
    fun ridgeRgb(kind: Int, out: IntArray): IntArray {
        val b = BASE_RGB[kindIndex(kind)]
        out[0] = (b[0] * RIDGE_GAIN).toInt().coerceIn(0, 255)
        out[1] = (b[1] * RIDGE_GAIN).toInt().coerceIn(0, 255)
        out[2] = (b[2] * RIDGE_GAIN).toInt().coerceIn(0, 255)
        return out
    }

    /** 처마 선 색 — 바탕색 × [EAVE_SHADE]. */
    fun eaveRgb(kind: Int, out: IntArray): IntArray {
        val b = BASE_RGB[kindIndex(kind)]
        out[0] = (b[0] * EAVE_SHADE).toInt().coerceIn(0, 255)
        out[1] = (b[1] * EAVE_SHADE).toInt().coerceIn(0, 255)
        out[2] = (b[2] * EAVE_SHADE).toInt().coerceIn(0, 255)
        return out
    }

    // ---------------------------------------------------------------- 좌표

    /**
     * 지붕 판면 다각형 — 발자국 네 모서리를 [WorldDecor.ROOF_LIFT] 만큼 올린 면.
     * 점 순서는 북(u0,v0) → 동 → 남 → 서 이고, 그리는 쪽은 이 순서로 채운다.
     */
    fun deckQuad(
        u0: Int, v0: Int, wide: Int, deep: Int, cam: IsoCamera, out: FloatArray,
        z: Float = WorldDecor.ROOF_LIFT,
    ): FloatArray {
        // 판면은 **타일 중심**을 지나는 다이아몬드다(발자국 wide×deep 칸). 모서리 좌표로 잡으면
        // 반 칸씩 커져 판이 덮지 못한 바탕 띠가 지붕 둘레에 남는다.
        val us = floatArrayOf(u0.toFloat(), (u0 + wide).toFloat(), (u0 + wide).toFloat(), u0.toFloat())
        val vs = floatArrayOf(v0.toFloat(), v0.toFloat(), (v0 + deep).toFloat(), (v0 + deep).toFloat())
        for (k in 0 until 4) {
            out[k * 2] = cam.footX(us[k], vs[k])
            out[k * 2 + 1] = cam.footY(us[k], vs[k]) -
                IsoGrid.HALF_H - z + WorldDecor.ROOF_DY
        }
        return out
    }

    /** 용마루 1줄 — 지붕 **뒤쪽 두 변**(북→동, 북→서)의 끝점 4개(선분 2개). */
    fun ridgeSegments(
        u0: Int, v0: Int, wide: Int, deep: Int, cam: IsoCamera, out: FloatArray,
        z: Float = WorldDecor.ROOF_LIFT,
    ): FloatArray {
        val quad = FloatArray(8)
        deckQuad(u0, v0, wide, deep, cam, quad, z)
        // 0 = 북, 1 = 동, 3 = 서
        out[0] = quad[0]; out[1] = quad[1]
        out[2] = quad[2]; out[3] = quad[3]
        out[4] = quad[0]; out[5] = quad[1]
        out[6] = quad[6]; out[7] = quad[7]
        return out
    }

    /** 처마 1줄 — 지붕 **앞쪽 두 변**(서→남, 남→동). */
    fun eaveSegments(
        u0: Int, v0: Int, wide: Int, deep: Int, cam: IsoCamera, out: FloatArray,
        z: Float = WorldDecor.ROOF_LIFT,
    ): FloatArray {
        val quad = FloatArray(8)
        deckQuad(u0, v0, wide, deep, cam, quad, z)
        // 3 = 서, 2 = 남, 1 = 동
        out[0] = quad[6]; out[1] = quad[7]
        out[2] = quad[4]; out[3] = quad[5]
        out[4] = quad[4]; out[5] = quad[5]
        out[6] = quad[2]; out[7] = quad[3]
        return out
    }
}
