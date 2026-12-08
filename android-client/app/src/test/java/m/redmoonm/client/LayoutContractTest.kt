package m.redmoonm.client

import m.redmoonm.client.render.HudGeometry
import m.redmoonm.client.render.IntRect
import m.redmoonm.client.render.LayoutContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * 레이아웃 계약 검증 (JVM, 에뮬레이터 없이).
 *
 * 근거: `work/redmoon/preview/layout_contract.py` 의 ELEMENTS(2026-12-08 갱신: 1dp=2.5px, 최소 터치 125px).
 * 이 테스트의 `contract` 표가 그 값과 같아야 하며, 아래를 단언한다.
 *  1) 1920×1080·인셋 0 에서 HudGeometry 가 설계 좌표를 **그대로** 만든다.
 *  2) 18:9·19.5:9·20:9·16:10·720p 어느 화면에서도 닫힌 상태 요소가 서로 겹치지 않고 화면 안에 있다.
 *  3) 열린 드롭다운(4열×3행, 12항목)이 프로필·미니맵·퀘스트·퀵슬롯·전투 버튼·AUTO·트리거를 **하나도** 가리지 않는다.
 *  4) EXP 라벨이 바 위에 있고 바·퀵슬롯·채팅을 가리지 않는다.
 */
class LayoutContractTest {

    /**
     * layout_contract.py ELEMENTS 와 같은 표(이름 → x,y,w,h).
     * 2026-12-08 변경분은 py 쪽에도 반영해야 한다(보고서에 값 기재):
     *   buff 176→216(24격자 48칸 4개+간격 8, 예약 영역), quest 196→160(3줄에 맞춤).
     */
    private val contract = linkedMapOf(
        "profile" to intArrayOf(16, 32, 436, 150),
        "buff" to intArrayOf(476, 36, 216, 48),
        "minimap" to intArrayOf(1600, 32, 300, 300),
        "quest" to intArrayOf(1600, 348, 300, 160),
        "chat" to intArrayOf(16, 640, 504, 240),
        "quickslot" to intArrayOf(520, 780, 1056, 125),
        "exp" to intArrayOf(150, 912, 1620, 22),
        "attack" to intArrayOf(1604, 704, 192, 192),
        "skill1" to intArrayOf(1458, 638, 125, 125),
        "skill2" to intArrayOf(1323, 638, 125, 125),
        "skill3" to intArrayOf(1323, 503, 125, 125),
        "skill4" to intArrayOf(1183, 638, 125, 125),
        "auto" to intArrayOf(1638, 563, 125, 125),
        "menu_trigger" to intArrayOf(1790, 925, 125, 125),
    )

    /** 새 드롭다운: 4열 × 3행, 셀 152×125, 퀵슬롯 위 12px. */
    private val dropdown = intArrayOf(520, 393, 608, 375)
    private val menuCols = 4
    private val menuCount = 12

    /** 드롭다운이 열려도 절대 가리면 안 되는 것(계약 보호 4종 + 전투 중 쓰는 조작부). */
    private val mustNotCover = listOf(
        "profile", "minimap", "quest", "menu_trigger",
        "quickslot", "attack", "skill1", "skill2", "skill3", "skill4", "auto",
    )

    private fun geo(w: Int, h: Int, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
        HudGeometry(w, h, 2.5f, l, t, r, b)

    private fun screenRect(name: String, g: HudGeometry): IntRect? = when (name) {
        "profile" -> g.profileRect
        "buff" -> g.buffRect
        "minimap" -> g.minimapRect
        "quest" -> g.questRect
        "chat" -> g.chatRect
        "quickslot" -> g.quickslotRect
        "exp" -> g.expRect
        "attack" -> g.attackRect
        "skill1" -> g.skillRects[0]
        "skill2" -> g.skillRects[1]
        "skill3" -> g.skillRects[2]
        "skill4" -> g.skillRects[3]
        "auto" -> g.autoRect
        "menu_trigger" -> g.menuTriggerRect
        else -> null
    }

    private fun screens() = listOf(1920 to 1080, 2160 to 1080, 2340 to 1080, 2400 to 1080, 1280 to 720, 2560 to 1600, 2048 to 1536)

    private fun insets() = listOf(
        intArrayOf(0, 0, 0, 0),
        intArrayOf(90, 0, 0, 0),
        intArrayOf(0, 0, 0, 60),
    )

    @Test
    fun baseRectsMatchLayoutContractExactly() {
        val g = geo(1920, 1080)
        assertEquals("배율은 1이어야 한다", 1f, g.scale, 0.0001f)
        for ((name, v) in contract) {
            val rect = screenRect(name, g)
            assertTrue("$name 요소가 없습니다", rect != null)
            requireNotNull(rect)
            assertEquals(
                "$name: 계약 좌표와 다릅니다 (계약 ${v[0]},${v[1]},${v[2]},${v[3]} / 코드 $rect)",
                IntRect(v[0], v[1], v[0] + v[2], v[1] + v[3]),
                rect,
            )
        }
    }

    @Test
    fun closedStateElementsDoNotOverlapOnAnyDeviceRatio() {
        var cases = 0
        for ((w, h) in screens()) {
            for (inset in insets()) {
                cases++
                val g = geo(w, h, inset[0], inset[1], inset[2], inset[3])
                val rects = g.elementRects()
                for (i in rects.indices) {
                    for (j in i + 1 until rects.size) {
                        val (an, ar) = rects[i]
                        val (bn, br) = rects[j]
                        assertEquals(
                            "${w}×${h}/인셋${inset.toList()}: '$an'($ar) 와 '$bn'($br) 가 겹칩니다",
                            0,
                            HudGeometry.overlapPx(ar, br),
                        )
                    }
                }
                for ((name, r) in rects) {
                    val label = "${w}×${h}/인셋${inset.toList()}"
                    assertTrue(
                        "$label: $name 이 화면 밖 ($r)",
                        r.left >= 0 && r.top >= 0 && r.right <= w && r.bottom <= h,
                    )
                }
                // 접힌 채팅은 펼친 사각형 안에 있고, 아래 기준선이 같다.
                val collapsed = g.chatRectOf(false)
                assertTrue("접힌 채팅이 펼친 사각형 밖", collapsed.insideOuter(g.chatRect))
                assertEquals("채팅 아래 기준선", g.chatRect.bottom, collapsed.bottom)
                assertEquals("접힘 높이", (LayoutContract.CHAT_COLLAPSED_H * g.scale).roundToInt(), collapsed.height)
            }
        }
        assertEquals("모든 화면×인셋 케이스가 돌아야 합니다", screens().size * insets().size, cases)
    }

    @Test
    fun touchTargetsMeetMinimum125px() {
        for ((w, h) in listOf(1920 to 1080, 2400 to 1080, 2560 to 1600, 1280 to 720)) {
            val g = geo(w, h)
            val minTouch = (LayoutContract.TOUCH * g.scale).roundToInt()
            for ((name, r) in g.touchRects()) {
                val shortest = minOf(r.width, r.height)
                assertTrue("${w}×${h}: '$name' 터치 ${shortest}px < 최소 ${minTouch}px ($r)", shortest >= minTouch - 1)
            }
        }
    }

    @Test
    fun touchTargetsDoNotOverlap() {
        val g = geo(1920, 1080)
        val rects = g.touchRects()
        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                val (an, ar) = rects[i]
                val (bn, br) = rects[j]
                assertEquals("'$an'($ar) 와 '$bn'($br) 히트박스가 겹칩니다", 0, HudGeometry.overlapPx(ar, br))
            }
        }
    }

    @Test
    fun dropdownIsFourByThreeWithTwelveCellsOf152x125() {
        val g = geo(1920, 1080)
        assertEquals(
            "드롭다운 패널",
            IntRect(dropdown[0], dropdown[1], dropdown[0] + dropdown[2], dropdown[1] + dropdown[3]),
            g.menuPanelRect,
        )
        assertEquals("드롭다운 항목 수", menuCount, g.menuCellRects.size)
        assertEquals("열 수", menuCols, LayoutContract.MENU_COLS)
        for ((i, cell) in g.menuCellRects.withIndex()) {
            assertEquals("${i}번 칸 폭", 152, cell.width)
            assertEquals("${i}번 칸 높이", 125, cell.height)
        }
        for (i in g.menuCellRects.indices) {
            for (j in i + 1 until g.menuCellRects.size) {
                assertEquals("드롭다운 칸 겹침", 0, HudGeometry.overlapPx(g.menuCellRects[i], g.menuCellRects[j]))
            }
        }
        // 패널 안쪽에만 놓인다.
        for (cell in g.menuCellRects) assertTrue("칸이 패널 밖: $cell", cell.insideOuter(g.menuPanelRect))
    }

    @Test
    fun openDropdownCoversNoHudElementOnAnyScreen() {
        for ((w, h) in screens()) {
            for (inset in insets()) {
                val g = geo(w, h, inset[0], inset[1], inset[2], inset[3])
                for (name in mustNotCover) {
                    val rect = screenRect(name, g)
                    assertTrue("$name 요소가 없습니다", rect != null)
                    requireNotNull(rect)
                    assertEquals(
                        "${w}×${h}: 드롭다운이 '$name'을 가립니다 (패널 ${g.menuPanelRect} / 대상 $rect)",
                        0,
                        HudGeometry.overlapPx(g.menuPanelRect, rect),
                    )
                }
                assertTrue(
                    "${w}×${h}: 드롭다운이 화면 밖 (${g.menuPanelRect})",
                    g.menuPanelRect.left >= 0 && g.menuPanelRect.top >= 0 &&
                        g.menuPanelRect.right <= w && g.menuPanelRect.bottom <= h,
                )
            }
        }
    }

    @Test
    fun dropdownSitsExactly12pxAboveQuickSlots() {
        for ((w, h) in screens()) {
            val g = geo(w, h)
            assertEquals(
                "${w}×${h}: 퀵슬롯 위 여백은 12px",
                g.quickslotRect.top - g.menuPanelRect.bottom,
                (12 * g.scale).roundToInt(),
            )
        }
    }

    @Test
    fun expLabelSitsAboveBarAndCoversNothing() {
        for ((w, h) in screens()) {
            for (inset in insets()) {
                val g = geo(w, h, inset[0], inset[1], inset[2], inset[3])
                val label = g.expLabelRect
                val bar = g.expRect
                assertTrue("${w}×${h}: EXP 라벨이 바 위가 아니다 ($label / bar $bar)", label.bottom <= bar.top)
                assertEquals("${w}×${h}: 라벨은 바 왼쪽 기준선", bar.left, label.left)
                for ((name, r) in g.elementRects()) {
                    assertEquals("${w}×${h}: EXP 라벨이 '$name'을 가립니다", 0, HudGeometry.overlapPx(label, r))
                }
                assertTrue("${w}×${h}: 라벨이 화면 밖", label.left >= 0 && label.bottom <= h)
            }
        }
    }

    @Test
    fun targetCardSitsAtTopCenterBelowSafeInset() {
        for ((w, h) in listOf(1920 to 1080, 2400 to 1080, 1280 to 720)) {
            val g = geo(w, h)
            val card = g.targetCardRect
            assertTrue("${w}×${h}: 대상 카드가 세이프 인셋 위", card.top >= g.safeTop + (32 * g.scale).roundToInt())
            assertEquals("${w}×${h}: 대상 카드는 가운데", g.screenW / 2, card.centerX)
            for ((name, r) in g.elementRects()) {
                assertEquals("${w}×${h}: 대상 카드가 '$name'을 가립니다", 0, HudGeometry.overlapPx(card, r))
            }
        }
    }

    @Test
    fun bottomElementsStayAnchoredToBottomOnTallerScreens() {
        val base = geo(1920, 1080)
        val wide = geo(2400, 1080)
        assertEquals("메뉴 트리거는 항상 우하단", base.screenH - base.menuTriggerRect.bottom, wide.screenH - wide.menuTriggerRect.bottom)
        assertEquals("퀵슬롯도 아래 기준", base.screenH - base.quickslotRect.bottom, wide.screenH - wide.quickslotRect.bottom)
        assertTrue("우측 요소는 오른쪽에 붙는다", wide.menuTriggerRect.right > 2400 - 130 - 1)
        assertTrue("좌측 요소는 왼쪽에 붙는다", wide.profileRect.left <= 20)
    }

    @Test
    fun hitTestFindsEachTargetExactlyOnce() {
        val g = geo(1920, 1080)
        assertEquals(m.redmoonm.client.render.HudHit(m.redmoonm.client.render.HudTarget.ATTACK),
            g.hitTest(g.attackCircle.cx.toFloat(), g.attackCircle.cy.toFloat()))
        for (i in 0 until 4) {
            assertEquals(i, g.hitTest(g.skillCircles[i].cx.toFloat(), g.skillCircles[i].cy.toFloat())?.index)
        }
        assertEquals(m.redmoonm.client.render.HudTarget.AUTO, g.hitTest(g.autoCircle.cx.toFloat(), g.autoCircle.cy.toFloat())?.target)
        assertEquals(m.redmoonm.client.render.HudTarget.MENU_TRIGGER, g.hitTest(g.menuTriggerRect.centerX.toFloat(), g.menuTriggerRect.centerY.toFloat())?.target)
        for (i in 0 until LayoutContract.QUICK_COUNT) {
            val hit = g.hitTest(g.quickRects[i].centerX.toFloat(), g.quickRects[i].centerY.toFloat())
            assertEquals("퀵슬롯 $i", i, hit?.index)
        }
        // 채팅은 접힘/펼침에 따라 히트 영역이 다르다.
        val collapsed = g.chatRectOf(false)
        val aboveCollapsed = collapsed.top - 10f
        assertEquals(
            "접힌 상태에서 펼친 위쪽 여백은 HUD 가 아니다",
            null,
            g.hitTest(collapsed.left + 10f, aboveCollapsed, chatExpanded = false),
        )
        assertEquals(
            "펼친 상태에서는 같은 지점이 채팅이다",
            m.redmoonm.client.render.HudTarget.CHAT,
            g.hitTest(collapsed.left + 10f, aboveCollapsed, chatExpanded = true)?.target,
        )
        assertEquals(
            m.redmoonm.client.render.HudTarget.CHAT,
            g.hitTest(collapsed.centerX.toFloat(), collapsed.centerY.toFloat(), chatExpanded = false)?.target,
        )
        // 화면 한가운데(월드)는 HUD 가 아니다
        assertEquals(null, g.hitTest(960f, 420f))
    }
}
