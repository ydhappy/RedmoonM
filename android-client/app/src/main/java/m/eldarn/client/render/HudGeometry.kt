package m.eldarn.client.render

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** 정수 픽셀 사각형. 안드로이드 의존 없이 JVM 테스트에서도 쓴다. */
data class IntRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom

    fun insideOuter(outer: IntRect): Boolean =
        left >= outer.left && top >= outer.top && right <= outer.right && bottom <= outer.bottom

    fun inset(dx: Int, dy: Int): IntRect = IntRect(left + dx, top + dy, right - dx, bottom - dy)

    companion object {
        fun of(centerX: Int, centerY: Int, radius: Int): IntRect =
            IntRect(centerX - radius, centerY - radius, centerX + radius, centerY + radius)
    }
}

/** 원(중심·반지름). 원형 버튼의 히트박스·그리기 기준. */
data class IntCircle(val cx: Int, val cy: Int, val radius: Int) {
    fun contains(x: Float, y: Float): Boolean {
        val dx = x - cx
        val dy = y - cy
        return dx * dx + dy * dy <= radius * radius
    }
}

/** 가로 기준 앵커. 화면이 16:9보다 넓어질 때 남는 폭을 이 기준으로 나눈다. */
enum class HAnchor { LEFT, RIGHT, CENTER, SPAN }

/** 세로 기준 앵커. 상단 UI는 위에서, 하단 UI는 아래에서 붙여 기기 비율이 달라도 여백을 지킨다. */
enum class VAnchor { TOP, BOTTOM }

/** 1920×1080 설계 좌표계의 사각형. */
data class BaseRect(
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val hAnchor: HAnchor,
    val vAnchor: VAnchor,
)

/**
 * 확정 레이아웃 계약(2026-12-09 개선안 B 반영본).
 *
 *  - 상단 상시 기능 아이콘 행 없음(드롭다운).
 *  - 우측 상단은 **미니맵+임무 통합 패널 1장** — 별도 퀘스트 패널을 없앴다(면적 −2.8%p).
 *  - 채팅 상시는 **1줄 요약 바 456×56**. 탭하면 456×300 오버레이(점유율 계산 제외), 한 번 더 탭하면
 *    네이티브 채팅 시트.
 *  - 퀵슬롯 8칸은 하단 중앙, 칸 120·간격 6(48dp 유지).
 *  - 스킬 4 + AUTO + 공격은 우측 하단 2×2 블록과 코너 버튼. 중앙 60% 상자를 0%로 비운다.
 *
 * 값은 `work/redmoon/preview/layout_contract.py` 의 ELEMENTS 와 1:1 이어야 한다(테스트가 대조).
 */
object LayoutContract {
    const val BASE_W = 1920
    const val BASE_H = 1080

    /** 세이프 인셋 기본값(1920 기준). 상·하 24px. */
    const val SAFE = 24

    /** 최소 터치 120px = 48dp @2.5x. */
    const val TOUCH = HudTokens.TOUCH_MIN

    // --- 상단 좌: 프로필 / 버프(예약)
    val profile = BaseRect(16, SAFE, 360, 112, HAnchor.LEFT, VAnchor.TOP)

    /**
     * 버프 영역은 **예약**이다. 서버 스냅샷에 버프 데이터가 없어 지금은 아무것도 그리지 않는다.
     * (48×48 칸 4개 + 간격 8 = 216×48 로 그린다.)
     */
    val buff = BaseRect(388, SAFE + 4, 176, 48, HAnchor.LEFT, VAnchor.TOP)

    // --- 상단 우: 메뉴 트리거 + 미니맵·임무 통합 패널
    val menuTrigger = BaseRect(1520, SAFE, 120, 120, HAnchor.RIGHT, VAnchor.TOP)

    /** 미니맵 원 + 구분선 + 임무 2줄을 한 패널에 담는다. */
    val minimap = BaseRect(1640, SAFE, 248, 296, HAnchor.RIGHT, VAnchor.TOP)

    // --- 하단 좌: 채팅 1줄 요약 바(펼침은 오버레이)
    val chat = BaseRect(16, 992, 456, 56, HAnchor.LEFT, VAnchor.BOTTOM)

    /** 펼친 채팅 오버레이(탭했을 때만). 점유율 계산에는 넣지 않는다. */
    val chatOverlay = BaseRect(16, 748, 456, 300, HAnchor.LEFT, VAnchor.BOTTOM)

    /** 접힌 채팅 높이(1줄). */
    const val CHAT_COLLAPSED_H = 56

    /** 채팅 1줄 바의 **터치 영역** 높이. 보이는 것은 56px 이지만 위로 120px(48dp)까지 누를 수 있다. */
    const val CHAT_TOUCH_H = 120
    /** 펼친 채팅 오버레이 높이(로그 6줄 + 탭). */
    const val CHAT_OVERLAY_H = 300

    // --- 퀵슬롯 8칸: 칸 120×120, 간격 6
    const val QUICK_COUNT = 8
    const val QUICK_SIZE = 120
    const val QUICK_GAP = 6
    const val QUICK_STRIDE = QUICK_SIZE + QUICK_GAP
    const val QUICK_X = 496
    const val QUICK_Y = 904
    val quickslot = BaseRect(
        QUICK_X, QUICK_Y,
        QUICK_COUNT * QUICK_SIZE + (QUICK_COUNT - 1) * QUICK_GAP, QUICK_SIZE,
        HAnchor.LEFT, VAnchor.BOTTOM,
    )

    /** EXP 바: 퀵슬롯 바로 아래 16px, 같은 폭. */
    val exp = BaseRect(QUICK_X, 880, QUICK_COUNT * QUICK_SIZE + (QUICK_COUNT - 1) * QUICK_GAP, 16, HAnchor.LEFT, VAnchor.BOTTOM)

    // --- 전투 버튼(우하단). 공격 168, 스킬·AUTO 120
    val attack = BaseRect(1720, 880, 168, 168, HAnchor.RIGHT, VAnchor.BOTTOM)

    /** 정본 스킬이 직업당 3종이므로 스킬 버튼은 3칸이다(4번째 칸은 AUTO). */
    val skills = listOf(
        BaseRect(1544, 600, 120, 120, HAnchor.RIGHT, VAnchor.BOTTOM),
        BaseRect(1672, 600, 120, 120, HAnchor.RIGHT, VAnchor.BOTTOM),
        BaseRect(1544, 728, 120, 120, HAnchor.RIGHT, VAnchor.BOTTOM),
    )

    val auto = BaseRect(1672, 728, 120, 120, HAnchor.RIGHT, VAnchor.BOTTOM)

    /**
     * 드롭다운(열림 상태 오버레이): 4열 × 3행, 셀 120×120, 12항목.
     * 퀵슬롯 바로 위(간격 12) 빈 영역이다. 프로필·미니맵·퀘스트·퀵슬롯·전투 버튼·트리거를 가리지 않는다.
     */
    val menuPanel = BaseRect(496, 508, 480, 360, HAnchor.LEFT, VAnchor.BOTTOM)
    const val MENU_COLS = 4
    const val MENU_ROWS = 3
    const val MENU_CELL_W = 120
    const val MENU_CELL_H = 120
    const val MENU_COUNT = 12

    /** EXP 라벨: 바 오른쪽 위 16px 글자, 바를 가리지 않는다. */
    const val EXP_LABEL_W = 240
    const val EXP_LABEL_GAP = 4

    // --- NPC 대화 · 상점(모달) — 퀵슬롯·채팅 오버레이를 가리지 않는 자리에 둔다.
    /** 대화 팝업: 가운데 아래(340~740). 퀵슬롯(904)·채팅 오버레이(748 시작) 위에 떠 있다. */
    val dialog = BaseRect(420, 340, 1080, 400, HAnchor.CENTER, VAnchor.TOP)
    const val DIALOG_OPTION_W = 300
    const val DIALOG_OPTION_GAP = 24

    /** 상점 팝업: 모달. 목록 4줄(줄 120 = 48dp) + 수량/실행 단추. */
    val shop = BaseRect(280, 56, 1340, 944, HAnchor.CENTER, VAnchor.TOP)
    const val SHOP_TAB_W = 220
    const val SHOP_VISIBLE_ROWS = 4
    const val SHOP_ROW_GAP = 4
    /** 행 오른족 스크롤 단추 자리(폭) — 행이 단추 밑으로 들어가지 않게 비운다. */
    const val SHOP_SCROLL_COL = 136

    fun closedRect(name: String): BaseRect = when (name) {
        "profile" -> profile
        "buff" -> buff
        "minimap" -> minimap
        "chat" -> chat
        "quickslot" -> quickslot
        "exp" -> exp
        "attack" -> attack
        "skill1" -> skills[0]
        "skill2" -> skills[1]
        "skill3" -> skills[2]
        "auto" -> auto
        "menuTrigger" -> menuTrigger
        else -> error("unknown element: $name")
    }

    val closedNames = listOf(
        "profile", "buff", "minimap", "chat", "quickslot",
        "exp", "attack", "skill1", "skill2", "skill3", "auto", "menuTrigger",
    )
}

/** UI 히트 대상 종류. */
enum class HudTarget { CHAT, QUICKSLOT, ATTACK, SKILL, AUTO, MINIMAP, MENU_TRIGGER, MENU_ITEM }

data class HudHit(val target: HudTarget, val index: Int = 0)

/** NPC 대화·상점 팝업의 히트 대상. 월드·HUD 보다 먼저 판정한다(모달). */
enum class PopupTarget {
    NONE,
    DIALOG_CLOSE,
    DIALOG_OPTION,
    SHOP_CLOSE,
    SHOP_TAB_BUY,
    SHOP_TAB_SELL,
    SHOP_SCROLL_UP,
    SHOP_SCROLL_DOWN,
    SHOP_ROW,
    SHOP_MINUS,
    SHOP_PLUS,
    SHOP_CONFIRM,
}

data class PopupHit(val target: PopupTarget, val index: Int = 0)

/**
 * HUD 배치 계산(순수 Kotlin). 그리기·터치 판정·JVM 테스트가 모두 이 계산만 쓴다.
 *
 * 변환 규칙
 *  - 배율 `scale = min(가용폭/1920, 가용높이/1080)` — 20:9·18:9에서 세로가 잘리지 않게 높이도 함께 본다.
 *  - 가로: 요소별 앵커(LEFT/RIGHT/CENTER/SPAN)로 남는 폭을 나눈다.
 *  - 세로: TOP은 위에서, BOTTOM은 아래에서 붙여 기기 비율이 달라도 가장자리 여백이 유지된다.
 *  - 모든 좌표는 roundToInt 로 정수화한다(1px 계단·반픽셀 흐림 방지).
 */
class HudGeometry(
    val screenW: Int,
    val screenH: Int,
    val density: Float,
    val insetLeft: Int,
    val insetTop: Int,
    val insetRight: Int,
    val insetBottom: Int,
) {
    val usableW = (screenW - insetLeft - insetRight).coerceAtLeast(1)
    val usableH = (screenH - insetTop - insetBottom).coerceAtLeast(1)

    /** 1920×1080 설계 1px 이 화면에서 몇 px 인가. */
    val scale: Float = min(usableW / LayoutContract.BASE_W.toFloat(), usableH / LayoutContract.BASE_H.toFloat())
        .coerceIn(0.25f, 4f)

    val safeLeft = insetLeft
    val safeTop = insetTop
    val safeRight = screenW - insetRight
    val safeBottom = screenH - insetBottom
    val safeWidth = usableW
    val safeHeight = usableH
    val safeRect = IntRect(safeLeft, safeTop, safeRight, safeBottom)

    val landscape: Boolean get() = screenW >= screenH

    // ---------------------------------------------------------------- 변환

    fun px(baseValue: Int): Int = (baseValue * scale).roundToInt()

    private fun leftOf(b: BaseRect): Float = when (b.hAnchor) {
        HAnchor.LEFT -> safeLeft + b.x * scale
        HAnchor.RIGHT -> safeRight - (LayoutContract.BASE_W - b.x - b.w) * scale - b.w * scale
        HAnchor.CENTER -> (safeLeft + safeRight) / 2f +
            (b.x + b.w / 2f - LayoutContract.BASE_W / 2f) * scale - b.w * scale / 2f
        HAnchor.SPAN -> safeLeft + b.x * scale
    }

    private fun widthOf(b: BaseRect): Float = if (b.hAnchor == HAnchor.SPAN) {
        usableW - (b.x + (LayoutContract.BASE_W - b.x - b.w)) * scale
    } else {
        b.w * scale
    }

    private fun topOf(b: BaseRect): Float = if (b.vAnchor == VAnchor.TOP) {
        safeTop + b.y * scale
    } else {
        screenH - insetBottom - (LayoutContract.BASE_H - b.y - b.h) * scale - b.h * scale
    }

    fun rectOf(b: BaseRect): IntRect {
        val l = leftOf(b)
        val t = topOf(b)
        val w = widthOf(b)
        val h = b.h * scale
        return IntRect(l.roundToInt(), t.roundToInt(), (l + w).roundToInt(), (t + h).roundToInt())
    }

    // ---------------------------------------------------------------- 요소

    val profileRect = rectOf(LayoutContract.profile)
    val buffRect = rectOf(LayoutContract.buff)
    val minimapRect = rectOf(LayoutContract.minimap)
    val menuTriggerRect = rectOf(LayoutContract.menuTrigger)
    val chatOverlayRect = rectOf(LayoutContract.chatOverlay)
    /** 접힌 채팅 바: 오버레이와 아래 기준선을 공유한다(높이 1줄). */
    val chatRect: IntRect = IntRect(
        chatOverlayRect.left,
        chatOverlayRect.bottom - px(LayoutContract.CHAT_COLLAPSED_H),
        chatOverlayRect.right,
        chatOverlayRect.bottom,
    )
    /** 채팅 터치 영역(아래 기준, 보이는 바보다 위로 넓다). */
    val chatHitRect: IntRect = IntRect(chatRect.left, chatRect.bottom - px(LayoutContract.CHAT_TOUCH_H), chatRect.right, chatRect.bottom)
    val quickslotRect = rectOf(LayoutContract.quickslot)
    val expRect = rectOf(LayoutContract.exp)
    val attackRect = rectOf(LayoutContract.attack)
    val skillRects: List<IntRect> = LayoutContract.skills.map { rectOf(it) }
    val autoRect = rectOf(LayoutContract.auto)
    val menuPanelRect = rectOf(LayoutContract.menuPanel)

    val quickRects: List<IntRect> = (0 until LayoutContract.QUICK_COUNT).map { i ->
        val left = quickslotRect.left + px(i * LayoutContract.QUICK_STRIDE)
        IntRect(left, quickslotRect.top, left + px(LayoutContract.QUICK_SIZE), quickslotRect.top + px(LayoutContract.QUICK_SIZE))
    }

    /** 드롭다운 12칸(4열 × 3행). */
    val menuCellRects: List<IntRect> = (0 until LayoutContract.MENU_COUNT).map { i ->
        val col = i % LayoutContract.MENU_COLS
        val row = i / LayoutContract.MENU_COLS
        val left = menuPanelRect.left + px(col * LayoutContract.MENU_CELL_W)
        val top = menuPanelRect.top + px(row * LayoutContract.MENU_CELL_H)
        IntRect(left, top, left + px(LayoutContract.MENU_CELL_W), top + px(LayoutContract.MENU_CELL_H))
    }

    val attackCircle = IntCircle(attackRect.centerX, attackRect.centerY, attackRect.width / 2)
    val skillCircles: List<IntCircle> = skillRects.map { IntCircle(it.centerX, it.centerY, it.width / 2) }
    val autoCircle = IntCircle(autoRect.centerX, autoRect.centerY, autoRect.width / 2)

    /** 월드 타일 한 칸의 화면 픽셀. 1080p에서 64px(캐릭터 120px = 1.9타일). */
    val tilePx: Int = (64 * scale).roundToInt().coerceAtLeast(24)

    /** 카메라가 캐릭터를 두는 세로 위치(화면 위에서 0.56 지점). */
    val cameraAnchorY: Int = (screenH * 0.56f).roundToInt()

    /** 대상 카드(상단 중앙, 세이프 인셋 아래). */
    val targetCardRect: IntRect = run {
        val w = (280 * scale).roundToInt()
        val h = (52 * scale).roundToInt()
        val left = (safeLeft + safeRight) / 2 - w / 2
        val top = safeTop + ((LayoutContract.SAFE + HudTokens.SP_3) * scale).roundToInt()
        IntRect(left, top, left + w, top + h)
    }

    /** EXP 라벨 영역(바 오른쪽 끝에 오른쪽 정렬, 바 위 4px). 바 본체를 가리지 않는다. */
    val expLabelRect: IntRect = IntRect(
        expRect.right - px(LayoutContract.EXP_LABEL_W),
        expRect.top - px(HudTokens.TYPE_CAPTION + LayoutContract.EXP_LABEL_GAP),
        expRect.right,
        expRect.top - px(LayoutContract.EXP_LABEL_GAP),
    )

    /** 사망 팝업(화면 정중앙). 부활 카운트다운·이유를 담고 화면을 어둡게 덮는다. */
    val deathPanelRect: IntRect = run {
        val w = (560 * scale).roundToInt()
        val h = (320 * scale).roundToInt()
        val left = (safeLeft + safeRight) / 2 - w / 2
        val top = (safeTop + safeBottom) / 2 - h / 2
        IntRect(left, top, left + w, top + h)
    }

    /** 사망 팝업의 "지금 일어난다" 버튼(터치 120px=48dp 이상). */
    val deathButtonRect: IntRect = run {
        val w = maxOf(px(300), px(LayoutContract.TOUCH) * 2)
        val h = maxOf(px(96), px(LayoutContract.TOUCH))
        val left = deathPanelRect.centerX - w / 2
        val top = deathPanelRect.bottom - px(40) - h
        IntRect(left, top, left + w, top + h)
    }

    // ---------------------------------------------------------------- NPC 대화 · 상점(모달)

    /** NPC 대화 팝업 — 화면 가운데 아래쪽(퀵슬롯·채팅 오버레이를 가리지 않는 높이). */
    val dialogRect: IntRect = rectOf(LayoutContract.dialog)

    /** 대화 팝업 닫기(오른쪽 위, 120px=48dp). */
    val dialogCloseRect: IntRect = run {
        val size = maxOf(px(LayoutContract.TOUCH), px(96))
        IntRect(dialogRect.right - px(32) - size, dialogRect.top + px(24),
            dialogRect.right - px(32), dialogRect.top + px(24) + size)
    }

    /** 선택지 버튼 [index] — 아래쪽에 왼쪽부터 300×120, 간격 24. */
    fun dialogOptionRect(index: Int, count: Int): IntRect {
        val h = maxOf(px(LayoutContract.TOUCH), px(96))
        val w = px(LayoutContract.DIALOG_OPTION_W)
        val gap = px(LayoutContract.DIALOG_OPTION_GAP)
        val left = dialogRect.left + px(32) + index * (w + gap)
        val top = dialogRect.bottom - px(32) - h
        return IntRect(left, top, left + w, top + h)
    }

    /** 상점 팝업 — 모달(화면을 거의 덮고 배경을 어둡게 깐다). */
    val shopRect: IntRect = rectOf(LayoutContract.shop)

    val shopCloseRect: IntRect = run {
        val size = maxOf(px(LayoutContract.TOUCH), px(96))
        IntRect(shopRect.right - px(32) - size, shopRect.top + px(24),
            shopRect.right - px(32), shopRect.top + px(24) + size)
    }

    val shopBuyTabRect: IntRect = IntRect(
        shopRect.left + px(32), shopRect.top + px(152),
        shopRect.left + px(32) + px(LayoutContract.SHOP_TAB_W), shopRect.top + px(152) + maxOf(px(LayoutContract.TOUCH), px(96)),
    )

    val shopSellTabRect: IntRect = IntRect(
        shopBuyTabRect.right + px(24), shopBuyTabRect.top,
        shopBuyTabRect.right + px(24) + px(LayoutContract.SHOP_TAB_W), shopBuyTabRect.bottom,
    )

    /** 목록 스크롤 단추(오른쪽 위, 120px=48dp). 행이 4개를 넘을 때만 쓴다. */
    val shopScrollUpRect: IntRect = run {
        val size = maxOf(px(LayoutContract.TOUCH), px(96))
        IntRect(shopRect.right - px(32) - size, shopBuyTabRect.top, shopRect.right - px(32), shopBuyTabRect.top + size)
    }

    val shopScrollDownRect: IntRect = IntRect(
        shopScrollUpRect.left, shopScrollUpRect.bottom + px(8), shopScrollUpRect.right, shopScrollUpRect.bottom + px(8) + shopScrollUpRect.height,
    )

    /** 목록 한 줄(보이는 순서 [visibleIndex] 0..3). */
    fun shopRowRect(visibleIndex: Int): IntRect {
        val h = maxOf(px(LayoutContract.TOUCH), px(96))
        val gap = px(LayoutContract.SHOP_ROW_GAP)
        val left = shopRect.left + px(32)
        val right = shopRect.right - px(32) - px(LayoutContract.SHOP_SCROLL_COL)
        val top = shopRect.top + px(286) + visibleIndex * (h + gap)
        return IntRect(left, top, right, top + h)
    }

    /** 수량 − / + 단추(아래 왼쪽). */
    val shopMinusRect: IntRect = run {
        val size = maxOf(px(LayoutContract.TOUCH), px(96))
        val top = shopRect.bottom - px(32) - size
        IntRect(shopRect.left + px(32), top, shopRect.left + px(32) + size, top + size)
    }

    val shopPlusRect: IntRect = IntRect(
        shopMinusRect.right + px(148), shopMinusRect.top, shopMinusRect.right + px(148) + shopMinusRect.width, shopMinusRect.bottom,
    )

    /** 구매/판매 실행 단추(아래 오른쪽). */
    val shopConfirmRect: IntRect = run {
        val h = maxOf(px(LayoutContract.TOUCH), px(96))
        val w = px(320)
        IntRect(shopRect.right - px(32) - w, shopRect.bottom - px(32) - h, shopRect.right - px(32), shopRect.bottom - px(32))
    }

    /** 대화 팝업 판정 — 열려 있지 않으면 null. */
    fun dialogHitTest(x: Float, y: Float, optionCount: Int): PopupHit? {
        if (dialogCloseRect.contains(x, y)) return PopupHit(PopupTarget.DIALOG_CLOSE)
        for (i in 0 until optionCount.coerceIn(0, MAX_DIALOG_OPTIONS)) {
            if (dialogOptionRect(i, optionCount).contains(x, y)) return PopupHit(PopupTarget.DIALOG_OPTION, i)
        }
        // 팝업 안의 다른 곳·바깥은 닫지 않는다(오조작 방지). 닫기는 닫기 단추로만.
        return null
    }

    /** 상점 팝업 판정 — 행은 보이는 순서(0..3)로 돌려준다(호출자가 scroll 로 실제 줄을 계산). */
    fun shopHitTest(x: Float, y: Float): PopupHit? {
        if (shopCloseRect.contains(x, y)) return PopupHit(PopupTarget.SHOP_CLOSE)
        if (shopBuyTabRect.contains(x, y)) return PopupHit(PopupTarget.SHOP_TAB_BUY)
        if (shopSellTabRect.contains(x, y)) return PopupHit(PopupTarget.SHOP_TAB_SELL)
        if (shopScrollUpRect.contains(x, y)) return PopupHit(PopupTarget.SHOP_SCROLL_UP)
        if (shopScrollDownRect.contains(x, y)) return PopupHit(PopupTarget.SHOP_SCROLL_DOWN)
        for (i in 0 until LayoutContract.SHOP_VISIBLE_ROWS) {
            if (shopRowRect(i).contains(x, y)) return PopupHit(PopupTarget.SHOP_ROW, i)
        }
        if (shopMinusRect.contains(x, y)) return PopupHit(PopupTarget.SHOP_MINUS)
        if (shopPlusRect.contains(x, y)) return PopupHit(PopupTarget.SHOP_PLUS)
        if (shopConfirmRect.contains(x, y)) return PopupHit(PopupTarget.SHOP_CONFIRM)
        return null
    }

    /** 팝업이 떠 있는가 — 있으면 월드 탭·HUD 입력을 받지 않는다. */
    fun modalOpen(dialogOpen: Boolean, shopOpen: Boolean): Boolean = dialogOpen || shopOpen

    // ---------------------------------------------------------------- 터치

    /** 채팅 사각형(접힘/펼침). 아래 기준선은 고정이라 펼치면 위로 자란다. */
    fun chatRectOf(expanded: Boolean): IntRect = if (expanded) chatOverlayRect else chatRect

    /** 닫힌 상태 히트 판정. 히트박스는 서로 겹치지 않는다(테스트가 단언한다). */
    fun hitTest(x: Float, y: Float, chatExpanded: Boolean = false): HudHit? {
        if (menuTriggerRect.contains(x, y)) return HudHit(HudTarget.MENU_TRIGGER)
        for (i in quickRects.indices) if (quickRects[i].contains(x, y)) return HudHit(HudTarget.QUICKSLOT, i)
        if (attackCircle.contains(x, y)) return HudHit(HudTarget.ATTACK)
        for (i in skillCircles.indices) if (skillCircles[i].contains(x, y)) return HudHit(HudTarget.SKILL, i)
        if (autoCircle.contains(x, y)) return HudHit(HudTarget.AUTO)
        if (chatRectOf(chatExpanded).contains(x, y) || (!chatExpanded && chatHitRect.contains(x, y))) {
            return HudHit(HudTarget.CHAT)
        }
        if (minimapRect.contains(x, y)) return HudHit(HudTarget.MINIMAP)
        return null
    }

    /** 열린 드롭다운 판정: -1 없음, 0~11 항목, 100 = 트리거. */
    fun menuHitTest(x: Float, y: Float): Int {
        if (menuTriggerRect.contains(x, y)) return MENU_TRIGGER_HIT
        menuCellRects.forEachIndexed { i, r -> if (r.contains(x, y)) return i }
        return -1
    }

    /** 닫힌 상태의 모든 요소 사각형(겹침 검사·테스트용). */
    fun elementRects(): List<Pair<String, IntRect>> = listOf(
        "profile" to profileRect,
        "buff" to buffRect,
        "minimap" to minimapRect,
        "chat" to chatRect,
        "quickslot" to quickslotRect,
        "exp" to expRect,
        "attack" to attackRect,
        "skill1" to skillRects[0],
        "skill2" to skillRects[1],
        "skill3" to skillRects[2],
        "auto" to autoRect,
        "menuTrigger" to menuTriggerRect,
    )

    /** 터치 가능한 모든 사각형(개별 퀵슬롯 포함). */
    fun touchRects(): List<Pair<String, IntRect>> = buildList {
        add("chat" to chatHitRect)
        add("minimap" to minimapRect)
        add("attack" to attackRect)
        add("auto" to autoRect)
        add("menuTrigger" to menuTriggerRect)
        add("skill1" to skillRects[0])
        add("skill2" to skillRects[1])
        add("skill3" to skillRects[2])
        for (i in quickRects.indices) add("quick$i" to quickRects[i])
    }

    companion object {
        const val MENU_TRIGGER_HIT = 100

        /** 선택지 버튼 최대 개수(서버 MVP 는 2개, 방어적 상한). */
        const val MAX_DIALOG_OPTIONS = 4

        /** 두 사각형이 실제로 겹치는 픽셀 수(가로·세로 중 작은 값). 0이면 안 겹침. */
        fun overlapPx(a: IntRect, b: IntRect): Int {
            val w = min(a.right, b.right) - maxOf(a.left, b.left)
            val h = min(a.bottom, b.bottom) - maxOf(a.top, b.top)
            return if (w > 0 && h > 0) min(w, h) else 0
        }

        /** 두 사각형이 겹치는 면적(px²). */
        fun overlapArea(a: IntRect, b: IntRect): Long {
            val w = min(a.right, b.right) - maxOf(a.left, b.left)
            val h = min(a.bottom, b.bottom) - maxOf(a.top, b.top)
            return if (w > 0 && h > 0) w.toLong() * h.toLong() else 0L
        }

        /** 두 원(사각형 근사) 중심 사이 거리. */
        fun distance(a: IntRect, b: IntRect): Int {
            val dx = (a.centerX - b.centerX).toDouble()
            val dy = (a.centerY - b.centerY).toDouble()
            return kotlin.math.sqrt(dx * dx + dy * dy).roundToInt()
        }

        fun gapPx(a: IntRect, b: IntRect): Int = abs(distance(a, b) - (a.width / 2 + b.width / 2))
    }
}
