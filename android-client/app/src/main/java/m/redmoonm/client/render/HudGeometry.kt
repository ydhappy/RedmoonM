package m.redmoonm.client.render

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
 * 확정 레이아웃 계약(2026-12-08 갱신본: 1dp=2.5px, 최소 터치 120px, 메뉴는 드롭다운).
 * `work/redmoon/preview/layout_contract.py` 의 ELEMENTS 와 값이 같아야 한다(테스트가 대조한다).
 *
 * 화면 하단을 상시 점유하는 메뉴바는 없다. 메뉴는 우하단 트리거(120×120)로 열고,
 * 닫힌 상태에서는 화면 아래가 완전히 게임 화면이다.
 */
object LayoutContract {
    const val BASE_W = 1920
    const val BASE_H = 1080
    const val SAFE = 32

    /** 최소 터치 125px = 48dp @2.5x. */
    const val TOUCH = HudTokens.TOUCH_MIN

    // --- 상단 좌: 프로필 / 버프
    val profile = BaseRect(16, SAFE, 436, 150, HAnchor.LEFT, VAnchor.TOP)

    /**
     * 버프 영역은 **예약**이다. 서버 스냅샷에 버프 데이터가 없어 지금은 아무것도 그리지 않는다.
     * (기존 41px 사각형 4개는 24px 격자·간격 8을 어겨 지웠다. 버프 시스템이 들어오면
     *  48×48 칸 4개 + 간격 8 = 216×48 로 그린다.)
     */
    val buff = BaseRect(476, SAFE + 4, 216, 48, HAnchor.LEFT, VAnchor.TOP)

    /**
     * 상단 상시 기능 아이콘 행은 없다(2026-12-08 제거). 지도·파티·혈맹·우편·거래·상점·도감·설정은
     * 드롭다운 메뉴 항목으로 옮겼다. 화면 가운데 상단은 월드가 그대로 보인다.
     */

    // --- 상단 우: 미니맵 / 퀘스트
    val minimap = BaseRect(BASE_W - 320, SAFE, 300, 300, HAnchor.RIGHT, VAnchor.TOP)
    /** 퀘스트 3줄: 제목 34 + 줄 3×25.6 + 아래 여백 → 160이면 충분하다(계약 196은 여유 과다). */
    val quest = BaseRect(BASE_W - 320, SAFE + 316, 300, 160, HAnchor.RIGHT, VAnchor.TOP)

    // --- 하단 좌: 채팅(탭 32 + 로그 4줄 240 / 접힘 2줄 120)
    val chat = BaseRect(16, 640, 504, 240, HAnchor.LEFT, VAnchor.BOTTOM)

    /** 접힌 채팅 높이(탭 32 + 2줄 56 + 안내 28). 아래 기준선은 그대로. */
    const val CHAT_COLLAPSED_H = 120

    // --- 퀵슬롯 8칸: 칸 120×120, 간격 8
    const val QUICK_COUNT = 8
    const val QUICK_SIZE = 125
    const val QUICK_GAP = 8
    const val QUICK_STRIDE = QUICK_SIZE + QUICK_GAP
    const val QUICK_X = 520
    const val QUICK_Y = 780
    val quickslot = BaseRect(QUICK_X, QUICK_Y, QUICK_COUNT * QUICK_SIZE + (QUICK_COUNT - 1) * QUICK_GAP, QUICK_SIZE, HAnchor.CENTER, VAnchor.BOTTOM)

    val exp = BaseRect(150, 912, BASE_W - 300, 22, HAnchor.SPAN, VAnchor.BOTTOM)

    // --- 전투 버튼
    val attack = BaseRect(1604, 704, 192, 192, HAnchor.RIGHT, VAnchor.BOTTOM)

    val skills = listOf(
        BaseRect(1458, 638, 125, 125, HAnchor.RIGHT, VAnchor.BOTTOM),
        BaseRect(1323, 638, 125, 125, HAnchor.RIGHT, VAnchor.BOTTOM),
        BaseRect(1323, 503, 125, 125, HAnchor.RIGHT, VAnchor.BOTTOM),
        BaseRect(1183, 638, 125, 125, HAnchor.RIGHT, VAnchor.BOTTOM),
    )

    val auto = BaseRect(1638, 563, 125, 125, HAnchor.RIGHT, VAnchor.BOTTOM)

    // --- 메뉴 트리거(우하단). 닫힌 상태에서 메뉴는 이 120×120 하나뿐이다.
    val menuTrigger = BaseRect(1790, 925, 125, 125, HAnchor.RIGHT, VAnchor.BOTTOM)

    /**
     * 드롭다운(열림 상태 오버레이): 4열 × 3행, 셀 152×125, 12항목.
     *
     * 자리는 퀵슬롯 바로 위 빈 영역이다. 퀵슬롯 왼쪽 기준선(x 520)에 맞추고 위로 12px 띄운다
     * (패널 아래 y 768, 퀵슬롯 위 y 780). 이 자리에서 패널은 프로필·미니맵·퀘스트·퀵슬롯·
     * 전투 버튼·AUTO·트리거를 하나도 가리지 않고 월드만 덮는다.
     */
    val menuPanel = BaseRect(520, 393, 608, 375, HAnchor.LEFT, VAnchor.BOTTOM)
    const val MENU_COLS = 4
    const val MENU_ROWS = 3
    const val MENU_CELL_W = 152
    const val MENU_CELL_H = 125
    const val MENU_COUNT = 12

    /** EXP 라벨: 바 위 6px, 16px 글자, 왼쪽 정렬(x 150부터). 바 본체를 가리지 않는다. */
    const val EXP_LABEL_W = 240
    const val EXP_LABEL_GAP = 6

    fun closedRect(name: String): BaseRect = when (name) {
        "profile" -> profile
        "buff" -> buff
        "minimap" -> minimap
        "quest" -> quest
        "chat" -> chat
        "quickslot" -> quickslot
        "exp" -> exp
        "attack" -> attack
        "skill1" -> skills[0]
        "skill2" -> skills[1]
        "skill3" -> skills[2]
        "skill4" -> skills[3]
        "auto" -> auto
        "menuTrigger" -> menuTrigger
        else -> error("unknown element: $name")
    }

    val closedNames = listOf(
        "profile", "buff", "minimap", "quest", "chat", "quickslot",
        "exp", "attack", "skill1", "skill2", "skill3", "skill4", "auto", "menuTrigger",
    )
}

/** UI 히트 대상 종류. */
enum class HudTarget { CHAT, QUICKSLOT, ATTACK, SKILL, AUTO, MINIMAP, MENU_TRIGGER, MENU_ITEM }

data class HudHit(val target: HudTarget, val index: Int = 0)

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
    val questRect = rectOf(LayoutContract.quest)
    val chatRect = rectOf(LayoutContract.chat)
    val quickslotRect = rectOf(LayoutContract.quickslot)
    val expRect = rectOf(LayoutContract.exp)
    val attackRect = rectOf(LayoutContract.attack)
    val skillRects: List<IntRect> = LayoutContract.skills.map { rectOf(it) }
    val autoRect = rectOf(LayoutContract.auto)
    val menuTriggerRect = rectOf(LayoutContract.menuTrigger)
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

    /** 월드 타일 한 칸의 화면 픽셀. 정수 배율(짧은 변/12). */
    val tilePx: Int = (min(usableW, usableH) / 12f).toInt().coerceAtLeast(8)

    /** 카메라가 캐릭터를 두는 세로 위치(화면 위에서 0.55 지점). */
    val cameraAnchorY: Int = (screenH * 0.55f).roundToInt()

    /** 대상 카드(상단 중앙, 세이프 인셋 아래). 상단 아이콘 행을 없애 그만큼 위로 올렸다. */
    val targetCardRect: IntRect = run {
        val w = (300 * scale).roundToInt()
        val h = (54 * scale).roundToInt()
        val left = (safeLeft + safeRight) / 2 - w / 2
        val top = safeTop + ((LayoutContract.SAFE + HudTokens.SP_3) * scale).roundToInt()
        IntRect(left, top, left + w, top + h)
    }

    /** EXP 라벨 영역(바 위 6px, 16px 글자, 왼쪽 정렬). 바 본체를 가리지 않는다. */
    val expLabelRect: IntRect = IntRect(
        expRect.left,
        expRect.top - px(HudTokens.TYPE_CAPTION + LayoutContract.EXP_LABEL_GAP),
        expRect.left + px(LayoutContract.EXP_LABEL_W),
        expRect.top - px(LayoutContract.EXP_LABEL_GAP),
    )

    // ---------------------------------------------------------------- 터치

    /** 닫힌 상태 히트 판정. 히트박스는 서로 겹치지 않는다(테스트가 단언한다). */
    /** 채팅 사각형(접힘/펼침). 아래 기준선은 고정이라 펼치면 위로 자란다. */
    fun chatRectOf(expanded: Boolean): IntRect {
        val full = rectOf(LayoutContract.chat)
        if (expanded) return full
        val h = px(LayoutContract.CHAT_COLLAPSED_H)
        return IntRect(full.left, full.bottom - h, full.right, full.bottom)
    }

    fun hitTest(x: Float, y: Float, chatExpanded: Boolean = false): HudHit? {
        if (menuTriggerRect.contains(x, y)) return HudHit(HudTarget.MENU_TRIGGER)
        for (i in quickRects.indices) if (quickRects[i].contains(x, y)) return HudHit(HudTarget.QUICKSLOT, i)
        if (attackCircle.contains(x, y)) return HudHit(HudTarget.ATTACK)
        for (i in skillCircles.indices) if (skillCircles[i].contains(x, y)) return HudHit(HudTarget.SKILL, i)
        if (autoCircle.contains(x, y)) return HudHit(HudTarget.AUTO)
        if (chatRectOf(chatExpanded).contains(x, y)) return HudHit(HudTarget.CHAT)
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
        "quest" to questRect,
        "chat" to chatRect,
        "quickslot" to quickslotRect,
        "exp" to expRect,
        "attack" to attackRect,
        "skill1" to skillRects[0],
        "skill2" to skillRects[1],
        "skill3" to skillRects[2],
        "skill4" to skillRects[3],
        "auto" to autoRect,
        "menuTrigger" to menuTriggerRect,
    )

    /** 터치 가능한 모든 사각형(아이콘 10칸·퀵슬롯 8칸 개별 포함). */
    fun touchRects(): List<Pair<String, IntRect>> = buildList {
        add("chat" to chatRect)
        add("minimap" to minimapRect)
        add("attack" to attackRect)
        add("auto" to autoRect)
        add("menuTrigger" to menuTriggerRect)
        add("skill1" to skillRects[0])
        add("skill2" to skillRects[1])
        add("skill3" to skillRects[2])
        add("skill4" to skillRects[3])
        for (i in quickRects.indices) add("quick$i" to quickRects[i])
    }

    companion object {
        const val MENU_TRIGGER_HIT = 100

        /** 두 사각형이 실제로 겹치는 픽셀 수(가로·세로 중 작은 값). 0이면 안 겹침. */
        fun overlapPx(a: IntRect, b: IntRect): Int {
            val w = min(a.right, b.right) - maxOf(a.left, b.left)
            val h = min(a.bottom, b.bottom) - maxOf(a.top, b.top)
            return if (w > 0 && h > 0) min(w, h) else 0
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
