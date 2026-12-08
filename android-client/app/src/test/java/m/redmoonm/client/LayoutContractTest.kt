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
 * 근거: `work/redmoon/preview/layout_contract.py` 의 ELEMENTS(2026-12-09 개선안 B 반영본).
 * 이 테스트의 `contract` 표가 그 값과 같아야 하며, 아래를 단언한다.
 *  1) 1920×1080·인셋 0 에서 HudGeometry 가 설계 좌표를 **그대로** 만든다.
 *  2) 18:9·19.5:9·20:9·16:10·720p 어느 화면에서도 닫힌 상태 요소가 서로 겹치지 않고 화면 안에 있다.
 *  3) 열린 드롭다운(4열×3행, 12항목)이 화면의 **어떤 HUD 요소도** 가리지 않는다.
 *  4) EXP 라벨이 바 위에 있고 바·퀵슬롯을 가리지 않는다.
 *  5) HUD 점유율 ≤22%, 중앙 60% 상자 침범 ≤3.6% (benchmark 개선안 B: 25.6% / 3.6%).
 */
class LayoutContractTest {

    /** layout_contract.py ELEMENTS 와 같은 표(이름 → x,y,w,h). */
    private val contract = linkedMapOf(
        "profile" to intArrayOf(16, 24, 360, 112),
        "buff" to intArrayOf(388, 28, 176, 48),
        "menuTrigger" to intArrayOf(1520, 24, 120, 120),
        "minimap" to intArrayOf(1640, 24, 248, 296),
        "chat" to intArrayOf(16, 992, 456, 56),
        "quickslot" to intArrayOf(496, 904, 1002, 120),
        "exp" to intArrayOf(496, 880, 1002, 16),
        "attack" to intArrayOf(1720, 880, 168, 168),
        "skill1" to intArrayOf(1544, 600, 120, 120),
        "skill2" to intArrayOf(1672, 600, 120, 120),
        "skill3" to intArrayOf(1544, 728, 120, 120),
        "skill4" to intArrayOf(1672, 728, 120, 120),
        "auto" to intArrayOf(1544, 856, 120, 120),
    )

    /** 드롭다운: 4열 × 3행, 셀 120×120, EXP 바 위 12px. */
    private val dropdown = intArrayOf(496, 508, 480, 360)
    private val menuCols = 4
    private val menuCount = 12

    /** 드롭다운이 열려도 절대 가리면 안 되는 것(전부). */
    private val mustNotCover = contract.keys.toList()

    private fun geo(w: Int, h: Int, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
        HudGeometry(w, h, 2.5f, l, t, r, b)

    private fun screenRect(name: String, g: HudGeometry): IntRect? = when (name) {
        "profile" -> g.profileRect
        "buff" -> g.buffRect
        "minimap" -> g.minimapRect
        "chat" -> g.chatRect
        "quickslot" -> g.quickslotRect
        "exp" -> g.expRect
        "attack" -> g.attackRect
        "skill1" -> g.skillRects[0]
        "skill2" -> g.skillRects[1]
        "skill3" -> g.skillRects[2]
        "skill4" -> g.skillRects[3]
        "auto" -> g.autoRect
        "menuTrigger" -> g.menuTriggerRect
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
        assertEquals(IntRect(16, 748, 472, 1048), g.chatOverlayRect)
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
                // 접힌 채팅은 펼친 오버레이 안에 있고, 아래 기준선이 같다.
                val collapsed = g.chatRectOf(false)
                assertTrue("접힌 채팅이 오버레이 밖", collapsed.insideOuter(g.chatOverlayRect))
                assertEquals("채팅 아래 기준선", g.chatOverlayRect.bottom, collapsed.bottom)
                assertEquals("접힘 높이", (LayoutContract.CHAT_COLLAPSED_H * g.scale).roundToInt(), collapsed.height)
            }
        }
        assertEquals("모든 화면×인셋 케이스가 돌아야 합니다", screens().size * insets().size, cases)
    }

    @Test
    fun touchTargetsMeetMinimum120px() {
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
        for ((w, h) in screens()) {
            val g = geo(w, h)
            val rects = g.touchRects()
            for (i in rects.indices) {
                for (j in i + 1 until rects.size) {
                    val (an, ar) = rects[i]
                    val (bn, br) = rects[j]
                    assertEquals("${w}x$h '$an'($ar) 와 '$bn'($br) 히트박스가 겹칩니다", 0, HudGeometry.overlapPx(ar, br))
                }
            }
        }
    }

    @Test
    fun dropdownIsFourByThreeWithTwelveCellsOf120() {
        val g = geo(1920, 1080)
        assertEquals(
            "드롭다운 패널",
            IntRect(dropdown[0], dropdown[1], dropdown[0] + dropdown[2], dropdown[1] + dropdown[3]),
            g.menuPanelRect,
        )
        assertEquals("드롭다운 항목 수", menuCount, g.menuCellRects.size)
        assertEquals("열 수", menuCols, LayoutContract.MENU_COLS)
        for ((i, cell) in g.menuCellRects.withIndex()) {
            assertEquals("${i}번 칸 폭", 120, cell.width)
            assertEquals("${i}번 칸 높이", 120, cell.height)
        }
        for (i in g.menuCellRects.indices) {
            for (j in i + 1 until g.menuCellRects.size) {
                assertEquals("드롭다운 칸 겹침", 0, HudGeometry.overlapPx(g.menuCellRects[i], g.menuCellRects[j]))
            }
        }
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
    fun dropdownSitsExactly12pxAboveExpBar() {
        for ((w, h) in screens()) {
            val g = geo(w, h)
            assertEquals(
                "${w}×${h}: EXP 바 위 여백은 12px",
                g.expRect.top - g.menuPanelRect.bottom,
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
                assertEquals("${w}×${h}: 라벨은 바 오른쪽 끝 정렬", bar.right, label.right)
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
            assertTrue("${w}×${h}: 대상 카드가 세이프 인셋 위", card.top >= g.safeTop + (LayoutContract.SAFE * g.scale).roundToInt())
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
        assertEquals("퀵슬롯은 아래 기준", base.screenH - base.quickslotRect.bottom, wide.screenH - wide.quickslotRect.bottom)
        assertEquals("공격 버튼도 아래 기준", base.screenH - base.attackRect.bottom, wide.screenH - wide.attackRect.bottom)
        assertEquals("메뉴 트리거는 위 기준", base.menuTriggerRect.top, wide.menuTriggerRect.top)
        assertTrue("우측 요소는 오른쪽에 붙는다", wide.attackRect.right > 2400 - 40)
        assertTrue("좌측 요소는 왼쪽에 붙는다", wide.profileRect.left <= 20)
        assertEquals("EXP 바는 퀵슬롯 바로 위", 24, base.quickslotRect.top - base.expRect.top)
    }

    /**
     * benchmark 개선안 B의 합격선: 점유율 ≤25.6%, 중앙 60% 침범 ≤3.6%.
     * 자체 목표(24번 문서)는 점유율 22% 다.
     */
    @Test
    fun hudOccupancyAndCentralCoverageMeetTargets() {
        for ((w, h) in listOf(1920 to 1080, 1280 to 720, 2340 to 1080, 2400 to 1080)) {
            val g = geo(w, h)
            val rects = g.elementRects().map { it.second }
            val total = unionArea(rects, w, h)
            val occ = total.toDouble() / (w.toDouble() * h)
            val central = unionArea(
                clipTo(rects, (w * 0.2f).toInt(), (h * 0.2f).toInt(), (w * 0.8f).toInt(), (h * 0.8f).toInt()),
                w, h,
            ).toDouble() / (w.toDouble() * h)
            println("HUD-LOG ${w}x$h 점유 ${"%.1f".format(occ * 100)}% · 중앙60% ${"%.1f".format(central * 100)}%")
            assertTrue("${w}×${h}: HUD 점유율 ${occ * 100}% > 22%", occ <= 0.22)
            assertTrue("${w}×${h}: 중앙 60% 침범 ${central * 100}% > 3.6%", central <= 0.036)
            val largest = rects.maxOf { it.width.toLong() * it.height } / (w.toDouble() * h)
            assertTrue("${w}×${h}: 최대 단일 요소 ${largest * 100}% > 6%", largest <= 0.06)
        }
    }

    private fun clipTo(rects: List<IntRect>, l: Int, t: Int, r: Int, b: Int): List<IntRect> = rects.mapNotNull {
        val x0 = maxOf(it.left, l)
        val y0 = maxOf(it.top, t)
        val x1 = minOf(it.right, r)
        val y1 = minOf(it.bottom, b)
        if (x1 > x0 && y1 > y0) IntRect(x0, y0, x1, y1) else null
    }

    /** 겹침을 한 번만 세는 합집합 면적(1px 래스터, 정확값). */
    private fun unionArea(rects: List<IntRect>, w: Int, h: Int): Long {
        val mask = BooleanArray(w * h)
        for (r in rects) {
            val x0 = maxOf(0, r.left)
            val x1 = minOf(w, r.right)
            val y0 = maxOf(0, r.top)
            val y1 = minOf(h, r.bottom)
            for (y in y0 until y1) {
                val row = y * w
                for (x in x0 until x1) mask[row + x] = true
            }
        }
        var count = 0L
        for (b in mask) if (b) count++
        return count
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
        // 채팅: 보이는 바는 56px 이지만 터치 영역은 위로 120px(48dp)까지 넓다.
        val bar = g.chatRectOf(false)
        assertEquals(
            "바 위 60px 는 채팅 터치 영역 안",
            m.redmoonm.client.render.HudTarget.CHAT,
            g.hitTest(bar.left + 10f, bar.top - 60f, chatExpanded = false)?.target,
        )
        assertEquals(
            "바 위 140px 는 월드",
            null,
            g.hitTest(bar.left + 10f, bar.top - 140f, chatExpanded = false),
        )
        assertEquals(
            m.redmoonm.client.render.HudTarget.CHAT,
            g.hitTest(bar.centerX.toFloat(), bar.centerY.toFloat(), chatExpanded = false)?.target,
        )
        // 펼친 상태에서는 오버레이 전체가 채팅이다.
        assertEquals(
            m.redmoonm.client.render.HudTarget.CHAT,
            g.hitTest(g.chatOverlayRect.left + 10f, g.chatOverlayRect.top + 10f, chatExpanded = true)?.target,
        )
        // 화면 한가운데(월드)는 HUD 가 아니다 — 중앙 60% 침범 0의 근거.
        assertEquals(null, g.hitTest(960f, 420f))
        assertEquals(null, g.hitTest(960f, 640f))
    }
}
