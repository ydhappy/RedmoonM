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
 * 근거: `work/redmoon/preview/layout_contract.py` 의 ELEMENTS(2026-12-08 갱신: 1dp=2.5px, 최소 터치 120px).
 * 이 테스트의 `CONTRACT` 표가 그 값과 같아야 하며, 아래 두 가지를 단언한다.
 *  1) 1920×1080·인셋 0 에서 HudGeometry 가 설계 좌표를 **그대로** 만든다.
 *  2) 18:9·19.5:9·20:9·16:10·720p 어느 화면에서도 닫힌 상태 요소가 서로 겹치지 않고 화면 안에 있다.
 */
class LayoutContractTest {

    /** layout_contract.py ELEMENTS 와 같은 표(이름 → x,y,w,h). */
    private val contract = linkedMapOf(
        "profile" to intArrayOf(16, 32, 436, 150),
        "buff" to intArrayOf(476, 36, 176, 48),
        "minimap" to intArrayOf(1600, 32, 300, 300),
        "quest" to intArrayOf(1600, 348, 300, 196),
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

    private val dropdown = intArrayOf(1180, 560, 304, 375)
    private val mustNotCover = listOf("profile", "minimap", "quest", "menu_trigger")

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
        data class Screen(val label: String, val w: Int, val h: Int)
        val screens = listOf(
            Screen("16:9 1920×1080", 1920, 1080),
            Screen("18:9 2160×1080", 2160, 1080),
            Screen("19.5:9 2340×1080", 2340, 1080),
            Screen("20:9 2400×1080", 2400, 1080),
            Screen("720p 1280×720", 1280, 720),
            Screen("16:10 2560×1600", 2560, 1600),
            Screen("4:3 2048×1536", 2048, 1536),
        )
        data class Insets(val label: String, val l: Int, val t: Int, val r: Int, val b: Int)
        val insets = listOf(
            Insets("인셋 0", 0, 0, 0, 0),
            Insets("좌측 컷아웃 90", 90, 0, 0, 0),
            Insets("하단 제스처 60", 0, 0, 0, 60),
        )
        var cases = 0
        for (screen in screens) {
            for (inset in insets) {
                cases++
                val g = geo(screen.w, screen.h, inset.l, inset.t, inset.r, inset.b)
                val rects = g.elementRects()
                for (i in rects.indices) {
                    for (j in i + 1 until rects.size) {
                        val (an, ar) = rects[i]
                        val (bn, br) = rects[j]
                        val overlap = HudGeometry.overlapPx(ar, br)
                        assertEquals(
                            "${screen.label}/${inset.label}: '$an'($ar) 와 '$bn'($br) 가 ${overlap}px 겹칩니다",
                            0,
                            overlap,
                        )
                    }
                }
                for ((name, r) in rects) {
                    assertTrue("${screen.label}/${inset.label}: $name 이 화면 밖 ($r)", r.left >= 0 && r.top >= 0 && r.right <= screen.w && r.bottom <= screen.h)
                }
            }
        }
        assertEquals("모든 화면×인셋 케이스가 돌아야 합니다", screens.size * insets.size, cases)
    }

    @Test
    fun touchTargetsMeetMinimum125px() {
        val screens = listOf(1920 to 1080, 2400 to 1080, 2560 to 1600, 1280 to 720)
        for ((w, h) in screens) {
            val g = geo(w, h)
            val minTouch = (LayoutContract.TOUCH * g.scale).roundToInt()
            for ((name, r) in g.touchRects()) {
                val shortest = minOf(r.width, r.height)
                assertTrue("${w}×${h}: '$name' 터치 ${shortest}px < 최소 ${minTouch}px (${r})", shortest >= minTouch - 1)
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
    fun dropdownCellsAreTwoByThreeAndBigEnough() {
        val g = geo(1920, 1080)
        assertEquals("드롭다운 패널", IntRect(dropdown[0], dropdown[1], dropdown[0] + dropdown[2], dropdown[1] + dropdown[3]), g.menuPanelRect)
        assertEquals("항목 6칸", 6, g.menuCellRects.size)
        for ((i, cell) in g.menuCellRects.withIndex()) {
            assertEquals("${i}번 칸 폭", 152, cell.width)
            assertEquals("${i}번 칸 높이", 125, cell.height)
        }
        for (i in g.menuCellRects.indices) {
            for (j in i + 1 until g.menuCellRects.size) {
                assertEquals("드롭다운 칸 겹침", 0, HudGeometry.overlapPx(g.menuCellRects[i], g.menuCellRects[j]))
            }
        }
    }

    @Test
    fun dropdownNeverCoversProfileMinimapQuestOrTrigger() {
        val screens = listOf(1920 to 1080, 2400 to 1080, 2560 to 1600, 1280 to 720)
        for ((w, h) in screens) {
            val g = geo(w, h)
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
        }
    }

    @Test
    fun iconBlockDoesNotOverlapAnything() {
        // 상단 기능 아이콘 10칸(2행×5열)은 계약 스크립트 목록에 없지만 겹치면 안 된다.
        for ((w, h) in listOf(1920 to 1080, 2400 to 1080, 2560 to 1600)) {
            val g = geo(w, h)
            for ((name, r) in g.elementRects()) {
                if (name == "iconRow") continue
                assertEquals("${w}×${h}: 아이콘 블록이 '$name'과 겹칩니다", 0, HudGeometry.overlapPx(g.iconRowRect, r))
            }
            for (i in g.iconRects.indices) {
                for (j in i + 1 until g.iconRects.size) {
                    assertEquals("아이콘 칸 겹침", 0, HudGeometry.overlapPx(g.iconRects[i], g.iconRects[j]))
                }
            }
        }
    }

    @Test
    fun bottomElementsStayAnchoredToBottomOnTallerScreens() {
        val base = geo(1920, 1080)
        val wide = geo(2400, 1080)
        // 20:9 에서도 하단 여백(세이프 32)은 그대로다.
        assertEquals("메뉴 트리거는 항상 우하단", base.screenH - base.menuTriggerRect.bottom, wide.screenH - wide.menuTriggerRect.bottom)
        assertEquals("퀵슬롯도 아래 기준", base.screenH - base.quickslotRect.bottom, wide.screenH - wide.quickslotRect.bottom)
        assertTrue("우측 요소는 오른쪽에 붙는다", wide.menuTriggerRect.right > 2400 - 130 - 1)
        assertTrue("좌측 요소는 왼쪽에 붙는다", wide.profileRect.left <= 20)
    }

    @Test
    fun hitTestFindsEachTargetExactlyOnce() {
        val g = geo(1920, 1080)
        // 각 버튼 중심 → 기대 대상
        assertEquals(m.redmoonm.client.render.HudHit(m.redmoonm.client.render.HudTarget.ATTACK),
            g.hitTest(g.attackCircle.cx.toFloat(), g.attackCircle.cy.toFloat()))
        for (i in 0 until 4) {
            assertEquals(i, g.hitTest(g.skillCircles[i].cx.toFloat(), g.skillCircles[i].cy.toFloat())?.index)
        }
        assertEquals(m.redmoonm.client.render.HudTarget.AUTO, g.hitTest(g.autoCircle.cx.toFloat(), g.autoCircle.cy.toFloat())?.target)
        assertEquals(m.redmoonm.client.render.HudTarget.MENU_TRIGGER, g.hitTest(g.menuTriggerRect.centerX.toFloat(), g.menuTriggerRect.centerY.toFloat())?.target)
        assertEquals(m.redmoonm.client.render.HudTarget.CHAT, g.hitTest(g.chatRect.centerX.toFloat(), g.chatRect.centerY.toFloat())?.target)
        for (i in 0 until LayoutContract.ICON_COUNT) {
            val hit = g.hitTest(g.iconRects[i].centerX.toFloat(), g.iconRects[i].centerY.toFloat())
            assertEquals("아이콘 $i", i, hit?.index)
        }
        for (i in 0 until LayoutContract.QUICK_COUNT) {
            val hit = g.hitTest(g.quickRects[i].centerX.toFloat(), g.quickRects[i].centerY.toFloat())
            assertEquals("퀵슬롯 $i", i, hit?.index)
        }
        // 화면 한가운데(월드)는 HUD 가 아니다
        assertEquals(null, g.hitTest(960f, 420f))
    }
}
