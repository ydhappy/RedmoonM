package m.redmoonm.client.render

/**
 * 디자인 토큰 (work/redmoon/art/ui/tokens.json).
 *
 * 화면에 보이는 모든 색·글자 크기·간격·테두리·모서리는 이 값에서만 가져온다.
 * 렌더러에 색상 리터럴을 직접 쓰지 않는다.
 */
object HudTokens {

    // ---------------------------------------------------------------- 색 12색
    const val INK = 0xFF1B1A17.toInt()
    const val INK_SOFT = 0xFF3A362F.toInt()
    const val PAPER = 0xFFF2E9D8.toInt()
    const val PANEL = 0xFF18161A.toInt()
    const val PANEL_EDGE = 0xFF8A6E32.toInt()   // 밝은 금색 → 어두운 청동
    const val GOLD_LIGHT = 0xFFD9B75A.toInt()
    const val HP = 0xFFD8443C.toInt()
    const val MP = 0xFF3B7FD4.toInt()
    const val EXP = 0xFF7BC24A.toInt()
    const val DANGER = 0xFFE0523F.toInt()
    const val MUTED = 0xFF9A9186.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()

    // ---------------------------------------------------------------- 알파
    const val ALPHA_PANEL = 0.72f
    const val ALPHA_DISABLED = 0.45f
    const val ALPHA_SHADOW = 0.35f

    // ---------------------------------------------------------------- 글자 5단계
    const val TYPE_CAPTION = 13
    const val TYPE_BODY = 16
    const val TYPE_SUBTITLE = 19
    const val TYPE_TITLE = 32
    const val TYPE_DISPLAY = 48
    const val LINE_HEIGHT = 1.35f

    // ---------------------------------------------------------------- 간격(8의 배수)
    const val SP_1 = 4
    const val SP_2 = 8
    const val SP_3 = 12
    const val SP_4 = 16
    const val SP_6 = 24
    const val SP_8 = 32
    const val PANEL_PADDING = SP_4
    const val PANEL_GAP = SP_6
    const val SCREEN_EDGE = SP_8

    // ---------------------------------------------------------------- 모양
    const val RADIUS = 0
    const val BORDER_OUTER = 2
    const val BORDER_INNER = 1

    // ---------------------------------------------------------------- 아이콘
    const val ICON_GRID = 24
    const val ICON_STROKE = 2
    const val ICON_DISPLAY = 120

    // ---------------------------------------------------------------- 게이지
    const val BAR_HEIGHT = 20
    const val BAR_INSET = 2

    // ---------------------------------------------------------------- 터치
    const val TOUCH_MIN = 120

    /** 레어도 테두리(낮은 → 높은). */
    val RARITY = intArrayOf(WHITE, EXP, MP, GOLD_LIGHT, DANGER)

    /** 토큰 색에 알파를 곱한다. */
    fun withAlpha(color: Int, alpha: Float): Int {
        val a = ((color ushr 24 and 0xFF) * alpha).toInt().coerceIn(0, 255)
        return (a shl 24) or (color and 0x00FFFFFF)
    }
}
