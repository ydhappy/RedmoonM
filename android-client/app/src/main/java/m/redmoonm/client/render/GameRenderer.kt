package m.redmoonm.client.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import m.redmoonm.client.game.ChatLine
import m.redmoonm.client.game.Classes
import m.redmoonm.client.game.GameState
import m.redmoonm.client.game.RenderEntity
import m.redmoonm.client.game.chebyshev
import m.redmoonm.client.protocol.ProtocolConstants
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** HUD 버튼 종류(터치 판정 결과). */
enum class HudButton { CHAT_BAR, BAG, MENU, ATTACK, SKILL_1, SKILL_2 }

/**
 * HUD 배치(설계서 07 §3.1/§3.2 기준). 그리기와 터치 판정이 같은 값을 쓴다.
 * 가로 우선(891×411dp), 세로(411×891dp)에서는 조이스틱·공격이 조금 작아진다.
 */
class HudLayout(
    val width: Int,
    val height: Int,
    val density: Float,
    val insetTop: Int,
    val insetBottom: Int,
    val insetLeft: Int,
    val insetRight: Int,
) {
    val portrait = height > width

    val margin = 12f * density
    val top = 8f * density + insetTop
    val topBarHeight = 44f * density
    val secondRowHeight = 22f * density

    val chatBarHeight = 36f * density
    private val safeBottom = height - insetBottom

    val joystickRadius = (if (portrait) 60f else 66f) * density
    val joystickCenter = PointF(
        margin + insetLeft + joystickRadius,
        safeBottom - chatBarHeight - 16f * density - joystickRadius,
    )

    val attackRadius = 38f * density
    val attackCenter = PointF(
        width - margin - insetRight - attackRadius,
        safeBottom - chatBarHeight - 16f * density - attackRadius,
    )

    val skillRadius = 28f * density
    val skill2Center = PointF(attackCenter.x - skillRadius - 8f * density, attackCenter.y - attackRadius - skillRadius - 8f * density)
    val skill1Center = PointF(skill2Center.x - skillRadius * 2 - 8f * density, skill2Center.y)

    private val quickSize = 44f * density
    private val quickGap = 8f * density
    val bagRect = RectF(width - margin - insetRight - quickSize, top, width - margin - insetRight, top + quickSize)
    val menuRect = RectF(bagRect.left - quickGap - quickSize, top, bagRect.left - quickGap, top + quickSize)

    val chatBarRect = RectF(0f, safeBottom - chatBarHeight, width.toFloat(), safeBottom.toFloat())

    val targetCardWidth = minOf(220f * density, width.toFloat() - 2f * margin)
    val targetCardRect = RectF(
        width / 2f - targetCardWidth / 2f,
        top + topBarHeight + secondRowHeight + 10f * density,
        width / 2f + targetCardWidth / 2f,
        top + topBarHeight + secondRowHeight + 10f * density + 52f * density,
    )

    fun hitCircle(cx: Float, cy: Float, radius: Float, x: Float, y: Float): Boolean =
        hypot(x - cx, y - cy) <= max(radius * 1.15f, 48f * density / 2f)

    fun hitJoystick(x: Float, y: Float): Boolean =
        hitCircle(joystickCenter.x, joystickCenter.y, joystickRadius, x, y)

    fun hitAttack(x: Float, y: Float): Boolean = hitCircle(attackCenter.x, attackCenter.y, attackRadius, x, y)

    fun hitSkill1(x: Float, y: Float): Boolean = hitCircle(skill1Center.x, skill1Center.y, skillRadius, x, y)

    fun hitSkill2(x: Float, y: Float): Boolean = hitCircle(skill2Center.x, skill2Center.y, skillRadius, x, y)

    fun hitBag(x: Float, y: Float): Boolean = bagRect.contains(x, y)

    fun hitMenu(x: Float, y: Float): Boolean = menuRect.contains(x, y)

    fun hitChatBar(x: Float, y: Float): Boolean = chatBarRect.contains(x, y)
}

/** 조이스틱/버튼 입력 상태. UI 스레드가 쓰고 렌더 스레드가 읽는다. */
class InputState {
    @Volatile
    var joystickActive: Boolean = false

    /** -1..1 (조이스틱 반경 기준 정규화) */
    @Volatile
    var joyX: Float = 0f

    @Volatile
    var joyY: Float = 0f

    @Volatile
    var attackPressed: Boolean = false

    /** 화면 회전/레이아웃이 바뀌어도 노브 위치를 그리기 위한 현재 조이스틱 중심. */
    @Volatile
    var baseX: Float = 0f

    @Volatile
    var baseY: Float = 0f

    /** 8방향 스냅된 방향(0=오른쪽, 시계 방향). 이동 요청에 쓴다. */
    val dirX: Int
        get() = if (hypot(joyX, joyY) < DEAD_ZONE) 0 else (cos(angle()).roundToInt())

    val dirY: Int
        get() = if (hypot(joyX, joyY) < DEAD_ZONE) 0 else (sin(angle()).roundToInt())

    val running: Boolean
        get() = hypot(joyX, joyY) >= 0.8f

    private fun angle(): Double {
        // 8방향 스냅: 45° 단위로 반올림
        val raw = atan2(joyY.toDouble(), joyX.toDouble())
        val step = Math.PI / 4
        return (raw / step).roundToInt() * step
    }

    companion object {
        const val DEAD_ZONE = 0.20f
    }
}

/**
 * Canvas 2D 렌더러(설계서 07 §3).
 * 타일 → 엔티티(보간) → 대상 카드 → HUD → 조이스틱/버튼 → 채팅 접힘 바 순으로 그린다.
 */
class GameRenderer(private val density: Float) {

    private var width = 0
    private var height = 0
    private var insetTop = 0
    private var insetBottom = 0
    private var insetLeft = 0
    private var insetRight = 0
    private var layout = HudLayout(1, 1, density, 0, 0, 0, 0)

    private val tileSizePx = 36f * density
    private val unit = density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        isSubpixelText = true
    }
    private val textLeft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
        isSubpixelText = true
    }
    private val textRight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        textAlign = Paint.Align.RIGHT
        isSubpixelText = true
    }

    private val tileA = Paint().apply { color = 0xFF171C26.toInt() }
    private val tileB = Paint().apply { color = 0xFF141A24.toInt() }
    private val tileLine = Paint().apply { color = 0x1AFFFFFF; style = Paint.Style.STROKE; strokeWidth = 1f }
    private val diamond = Path()

    fun updateViewport(w: Int, h: Int, top: Int, bottom: Int, left: Int, right: Int) {
        width = w
        height = h
        insetTop = top
        insetBottom = bottom
        insetLeft = left
        insetRight = right
        layout = HudLayout(w, h, density, top, bottom, left, right)
    }

    fun currentLayout(): HudLayout = layout

    fun draw(canvas: Canvas, state: GameState, input: InputState, nowMs: Long, fps: Int) {
        canvas.drawColor(0xFF0B0D12.toInt())
        if (width <= 0 || height <= 0) return
        val self = state.selfPosition(nowMs)
        drawTiles(canvas, self)
        if (self == null) {
            drawIdleHint(canvas)
            return
        }
        drawEntities(canvas, state, nowMs, self)
        drawTargetCard(canvas, state, nowMs)
        drawHud(canvas, state, fps)
        drawJoystick(canvas, input)
        drawActionButtons(canvas, input)
        drawQuickButtons(canvas)
        drawChatBar(canvas, state.chat)
        drawNotice(canvas, state, nowMs)
    }

    // ------------------------------------------------------------ 월드

    private fun camX(self: FloatArray?) = self?.get(0) ?: 0f
    private fun camY(self: FloatArray?) = self?.get(1) ?: 0f

    private fun screenX(worldX: Float, cam: Float) = width / 2f + (worldX - cam) * tileSizePx
    private fun screenY(worldY: Float, cam: Float) = height / 2f + (worldY - cam) * tileSizePx

    fun screenToWorld(x: Float, y: Float, camX: Float, camY: Float): PointF =
        PointF(camX + (x - width / 2f) / tileSizePx, camY + (y - height / 2f) / tileSizePx)

    private fun drawTiles(canvas: Canvas, self: FloatArray?) {
        val cx = camX(self)
        val cy = camY(self)
        val halfW = width / 2f / tileSizePx
        val halfH = height / 2f / tileSizePx
        val minX = kotlin.math.floor(cx - halfW).toInt() - 1
        val maxX = kotlin.math.ceil(cx + halfW).toInt() + 1
        val minY = kotlin.math.floor(cy - halfH).toInt() - 1
        val maxY = kotlin.math.ceil(cy + halfH).toInt() + 1
        val rect = RectF()
        for (tx in minX..maxX) {
            for (ty in minY..maxY) {
                val left = screenX(tx - 0.5f, cx)
                val top = screenY(ty - 0.5f, cy)
                rect.set(left, top, left + tileSizePx, top + tileSizePx)
                canvas.drawRect(rect, if ((tx + ty) and 1 == 0) tileA else tileB)
                canvas.drawRect(rect, tileLine)
            }
        }
        // 원점 표시
        stroke.color = 0x40E6474D
        stroke.strokeWidth = 1.5f * unit
        canvas.drawCircle(screenX(0f, cx), screenY(0f, cy), tileSizePx * 0.6f, stroke)
    }

    private fun drawEntities(canvas: Canvas, state: GameState, nowMs: Long, self: FloatArray) {
        val cx = camX(self)
        val cy = camY(self)
        val selfId = state.self?.entityId
        val targetId = state.targetId
        for (entity in state.entities) {
            if (entity.id == selfId) continue
            val x = screenX(entity.mover.x(nowMs), cx)
            val y = screenY(entity.mover.y(nowMs), cy)
            if (x < -tileSizePx || y < -tileSizePx || x > width + tileSizePx || y > height + tileSizePx) continue
            if (entity.id == targetId) {
                stroke.color = 0xFFE6474D.toInt()
                stroke.strokeWidth = 2f * unit
                canvas.drawCircle(x, y, tileSizePx * 0.58f, stroke)
            }
            if (entity.kind == 1) drawMonster(canvas, entity, x, y) else drawPlayer(canvas, entity, x, y)
            drawNameTag(canvas, entity, x, y)
        }

        val me = state.self
        val sx = width / 2f
        val sy = height / 2f
        val r = tileSizePx * 0.42f
        diamond.reset()
        diamond.moveTo(sx, sy - r)
        diamond.lineTo(sx + r, sy)
        diamond.lineTo(sx, sy + r)
        diamond.lineTo(sx - r, sy)
        diamond.close()
        fill.color = 0xFFF0C04A.toInt()
        canvas.drawPath(diamond, fill)
        stroke.color = 0xFF2A1F08.toInt()
        stroke.strokeWidth = 2f * unit
        canvas.drawPath(diamond, stroke)
        if (me != null && me.name.isNotEmpty()) {
            text.textSize = 10f * unit
            text.color = 0xFFF0C04A.toInt()
            text.setShadowLayer(2f, 0f, 1f, Color.BLACK)
            canvas.drawText(me.name, sx, sy - r - 6f * unit, text)
            text.clearShadowLayer()
        }
    }

    private fun drawMonster(canvas: Canvas, entity: RenderEntity, x: Float, y: Float) {
        val r = tileSizePx * 0.34f
        fill.color = 0xFF8E3B3B.toInt()
        canvas.drawCircle(x, y, r, fill)
        stroke.color = 0xFFE24D4D.toInt()
        stroke.strokeWidth = 1.5f * unit
        canvas.drawCircle(x, y, r, stroke)
        if (entity.maxHp > 0) {
            val barW = tileSizePx * 0.8f
            val barH = 3f * unit
            val left = x - barW / 2
            val top = y + r + 3f * unit
            fill.color = 0xAA000000.toInt()
            canvas.drawRect(left, top, left + barW, top + barH, fill)
            fill.color = 0xFFE24D4D.toInt()
            val ratio = (entity.hp.toFloat() / entity.maxHp).coerceIn(0f, 1f)
            canvas.drawRect(left, top, left + barW * ratio, top + barH, fill)
        }
    }

    private fun drawPlayer(canvas: Canvas, entity: RenderEntity, x: Float, y: Float) {
        val r = tileSizePx * 0.32f
        fill.color = Classes.colorOf(0).let { 0xFF3F9FE0.toInt() }
        canvas.drawCircle(x, y, r, fill)
        stroke.color = 0xFFDCE6F5.toInt()
        stroke.strokeWidth = 1.5f * unit
        canvas.drawCircle(x, y, r, stroke)
    }

    private fun drawNameTag(canvas: Canvas, entity: RenderEntity, x: Float, y: Float) {
        text.textSize = 10f * unit
        text.color = if (entity.kind == 1) 0xFFE8B7B7.toInt() else 0xFFC9D8F0.toInt()
        text.setShadowLayer(2f, 0f, 1f, Color.BLACK)
        canvas.drawText(entity.name, x, y - tileSizePx * 0.45f, text)
        text.clearShadowLayer()
    }

    // ------------------------------------------------------------ 대상 카드

    private fun drawTargetCard(canvas: Canvas, state: GameState, nowMs: Long) {
        val targetId = state.targetId ?: return
        val entity = state.entity(targetId) ?: return
        val me = state.self ?: return
        val rect = layout.targetCardRect
        fill.color = 0xE6151A24.toInt()
        canvas.drawRoundRect(rect, 10f * unit, 10f * unit, fill)
        val distance = chebyshev(me.mover.toX, me.mover.toY, entity.mover.toX, entity.mover.toY)
        val inRange = distance <= ProtocolConstants.ATTACK_RANGE
        stroke.color = if (inRange) 0xFFE6474D.toInt() else 0xFF6B7488.toInt()
        stroke.strokeWidth = 1.5f * unit
        canvas.drawRoundRect(rect, 10f * unit, 10f * unit, stroke)

        textLeft.textSize = 12f * unit
        textLeft.color = 0xFFE8ECF6.toInt()
        canvas.drawText("${entity.name}  Lv.${entity.level}", rect.left + 10f * unit, rect.top + 18f * unit, textLeft)
        textLeft.textSize = 11f * unit
        textLeft.color = 0xFF8B96AD.toInt()
        canvas.drawText("HP ${entity.hp}/${entity.maxHp} · 거리 ${distance}타일", rect.left + 10f * unit, rect.top + 34f * unit, textLeft)
        drawBar(
            canvas, rect.left + 10f * unit, rect.top + 40f * unit, rect.width() - 20f * unit, 5f * unit,
            if (entity.maxHp > 0) entity.hp.toFloat() / entity.maxHp else 0f, 0xFFE24D4D.toInt(),
        )
    }

    // ------------------------------------------------------------ HUD

    private fun drawHud(canvas: Canvas, state: GameState, fps: Int) {
        val me = state.self ?: return
        // 상단 스크림 (글자가 캔버스 위에서도 읽히게)
        fill.color = 0xB00B0D12.toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), layout.top + layout.topBarHeight + layout.secondRowHeight, fill)

        val left = layout.margin + layout.insetLeft
        val firstRowY = layout.top + 17f * unit
        textLeft.textSize = 14f * unit
        textLeft.color = 0xFFE8ECF6.toInt()
        val className = if (me.characterId > 0L) "" else ""
        canvas.drawText("Lv.${me.level} ${me.name}${if (className.isEmpty()) "" else " [$className]"}", left, firstRowY, textLeft)

        textRight.textSize = 12f * unit
        textRight.color = 0xFFF0C04A.toInt()
        canvas.drawText("⛁ ${formatNumber(me.gold)}", layout.bagRect.left - 8f * unit, firstRowY, textRight)

        // 상태 점 + RTT
        val statusX = layout.menuRect.left - 8f * unit
        textRight.textSize = 11f * unit
        val pingText = if (state.pingMs >= 0) "${state.pingMs}ms" else "-"
        textRight.color = 0xFF8B96AD.toInt()
        canvas.drawText(pingText, statusX, firstRowY, textRight)

        val barY = layout.top + 26f * unit
        val barHeight = 8f * unit
        val hpWidth = 180f * unit.coerceAtMost(1f) * 1f
        drawLabeledBar(canvas, left, barY, 180f * unit, barHeight, me.hp, me.maxHp, 0xFFE24D4D.toInt(), "HP")
        drawLabeledBar(canvas, left + 190f * unit, barY, 140f * unit, barHeight, me.mp, me.maxMp, 0xFF3F9FE0.toInt(), "MP")
        drawExpBar(canvas, layout.width - layout.margin - layout.insetRight - 160f * unit, barY, 160f * unit, barHeight, me.exp)

        // 좌표·채널
        textLeft.textSize = 10f * unit
        textLeft.color = 0xFF6B7488.toInt()
        canvas.drawText("(${me.mover.toX.toInt()}, ${me.mover.toY.toInt()}) · CH${me.channel} · 접속 ${me.onlineInChannel} · ${fps}fps",
            left, layout.top + layout.topBarHeight + 14f * unit, textLeft)
    }

    private fun drawLabeledBar(
        canvas: Canvas, x: Float, y: Float, w: Float, h: Float,
        value: Int, maxValue: Int, color: Int, label: String,
    ) {
        drawBar(canvas, x, y, w, h, if (maxValue > 0) value.toFloat() / maxValue else 0f, color)
        textLeft.textSize = 10f * unit
        textLeft.color = 0xFFE8ECF6.toInt()
        textLeft.setShadowLayer(2f, 0f, 1f, Color.BLACK)
        canvas.drawText("$label $value/$maxValue", x + 2f * unit, y + h - 1f * unit, textLeft)
        textLeft.clearShadowLayer()
    }

    private fun drawExpBar(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, exp: Int) {
        fill.color = 0xFF2A1C22.toInt()
        canvas.drawRoundRect(RectF(x, y, x + w, y + h), h / 2, h / 2, fill)
        fill.color = 0xFF6DDC8A.toInt()
        canvas.drawRoundRect(RectF(x, y, x + w * 0.62f, y + h), h / 2, h / 2, fill)
        textRight.textSize = 10f * unit
        textRight.color = 0xFFE8ECF6.toInt()
        textRight.setShadowLayer(2f, 0f, 1f, Color.BLACK)
        canvas.drawText("EXP $exp", x + w - 2f * unit, y + h - 1f * unit, textRight)
        textRight.clearShadowLayer()
    }

    private fun drawBar(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, ratio: Float, color: Int) {
        fill.color = 0xFF2A1C22.toInt()
        canvas.drawRoundRect(RectF(x, y, x + w, y + h), h / 2, h / 2, fill)
        val clamped = ratio.coerceIn(0f, 1f)
        if (clamped > 0f) {
            fill.color = color
            canvas.drawRoundRect(RectF(x, y, x + max(w * clamped, h), y + h), h / 2, h / 2, fill)
        }
    }

    private fun drawJoystick(canvas: Canvas, input: InputState) {
        val c = layout.joystickCenter
        fill.color = 0x3319A0FF
        canvas.drawCircle(c.x, c.y, layout.joystickRadius, fill)
        stroke.color = 0x665A9BD6
        stroke.strokeWidth = 2f * unit
        canvas.drawCircle(c.x, c.y, layout.joystickRadius, stroke)
        // 데드존 링
        stroke.color = 0x335A9BD6
        stroke.strokeWidth = 1f * unit
        canvas.drawCircle(c.x, c.y, layout.joystickRadius * InputState.DEAD_ZONE, stroke)

        val knobRadius = 28f * unit
        val maxOffset = layout.joystickRadius - knobRadius
        var kx = c.x + input.joyX * maxOffset
        var ky = c.y + input.joyY * maxOffset
        val dist = hypot(kx - c.x, ky - c.y)
        if (dist > maxOffset) {
            kx = c.x + (kx - c.x) / dist * maxOffset
            ky = c.y + (ky - c.y) / dist * maxOffset
        }
        fill.color = if (input.joystickActive) 0xCC6CC0FF.toInt() else 0x775A9BD6
        canvas.drawCircle(kx, ky, knobRadius, fill)
    }

    private fun drawActionButtons(canvas: Canvas, input: InputState) {
        // 스킬 자리(v2)
        for (center in listOf(layout.skill1Center, layout.skill2Center)) {
            fill.color = 0x661E2635
            canvas.drawCircle(center.x, center.y, layout.skillRadius, fill)
            stroke.color = 0x446B7488
            stroke.strokeWidth = 1.5f * unit
            canvas.drawCircle(center.x, center.y, layout.skillRadius, stroke)
            text.textSize = 10f * unit
            text.color = 0xFF6B7488.toInt()
            canvas.drawText("스킬", center.x, center.y - 1f * unit, text)
            canvas.drawText("v2", center.x, center.y + 11f * unit, text)
        }

        // 공격
        fill.color = if (input.attackPressed) 0xE6B32B35.toInt() else 0xCCB32B35.toInt()
        canvas.drawCircle(layout.attackCenter.x, layout.attackCenter.y, layout.attackRadius, fill)
        stroke.color = 0xCCE8ECF6.toInt()
        stroke.strokeWidth = 2f * unit
        canvas.drawCircle(layout.attackCenter.x, layout.attackCenter.y, layout.attackRadius, stroke)
        text.textSize = 14f * unit
        text.color = 0xFFE8ECF6.toInt()
        canvas.drawText("공격", layout.attackCenter.x, layout.attackCenter.y + 5f * unit, text)
    }

    private fun drawQuickButtons(canvas: Canvas) {
        drawQuickButton(canvas, layout.bagRect, "가방")
        drawQuickButton(canvas, layout.menuRect, "메뉴")
    }

    private fun drawQuickButton(canvas: Canvas, rect: RectF, label: String) {
        fill.color = 0xCC151A24.toInt()
        canvas.drawRoundRect(rect, 10f * unit, 10f * unit, fill)
        stroke.color = 0x446B7488
        stroke.strokeWidth = 1f * unit
        canvas.drawRoundRect(rect, 10f * unit, 10f * unit, stroke)
        text.textSize = 11f * unit
        text.color = 0xFFC9D2E0.toInt()
        canvas.drawText(label, rect.centerX(), rect.centerY() + 4f * unit, text)
    }

    private fun drawChatBar(canvas: Canvas, chat: List<ChatLine>) {
        val rect = layout.chatBarRect
        fill.color = 0xE6151A24.toInt()
        canvas.drawRect(rect, fill)
        stroke.color = 0x336B7488
        stroke.strokeWidth = 1f * unit
        canvas.drawLine(rect.left, rect.top, rect.right, rect.top, stroke)

        val last = chat.lastOrNull()
        textLeft.textSize = 12f * unit
        textLeft.color = 0xFFE8ECF6.toInt()
        val line = when {
            last == null -> "채팅을 열려면 여기를 누르세요"
            last.from.isNotEmpty() -> "${last.from}: ${last.text}"
            else -> last.text
        }
        val maxWidth = rect.width() - 90f * unit
        canvas.drawText(ellipsize(line, textLeft, maxWidth), rect.left + 12f * unit, rect.centerY() + 4f * unit, textLeft)
        textRight.textSize = 10f * unit
        textRight.color = 0xFF6B7488.toInt()
        canvas.drawText("채팅 열기 ▲", rect.right - 12f * unit, rect.centerY() + 4f * unit, textRight)
    }

    private fun drawNotice(canvas: Canvas, state: GameState, nowMs: Long) {
        val notice = state.notice ?: return
        val age = nowMs - state.noticeAtMs
        if (age > 3000) return
        val alpha = if (age > 2200) ((3000 - age) / 800f * 255).toInt().coerceIn(0, 255) else 255
        text.textSize = 12f * unit
        text.color = 0xFFF0B23A.toInt()
        text.alpha = alpha
        text.setShadowLayer(3f, 0f, 1f, Color.BLACK)
        canvas.drawText(notice, width / 2f, layout.joystickCenter.y - layout.joystickRadius - 24f * unit, text)
        text.clearShadowLayer()
        text.alpha = 255
    }

    private fun drawIdleHint(canvas: Canvas) {
        text.textSize = 12f * unit
        text.color = 0x889AA3B2.toInt()
        canvas.drawText("RedmoonM · 접속 대기", width / 2f, height / 2f, text)
    }

    private fun ellipsize(source: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(source) <= maxWidth) return source
        var end = source.length
        val ellipsis = "…"
        while (end > 0 && paint.measureText(source.substring(0, end) + ellipsis) > maxWidth) end--
        return source.substring(0, end) + ellipsis
    }

    private fun formatNumber(value: Long): String {
        val s = value.toString()
        val sb = StringBuilder()
        for ((index, ch) in s.withIndex()) {
            if (index > 0 && (s.length - index) % 3 == 0) sb.append(',')
            sb.append(ch)
        }
        return sb.toString()
    }

    /** 탭 지점에서 가장 가까운 엔티티(대상 선택). */
    fun entityAt(state: GameState, nowMs: Long, worldX: Float, worldY: Float, tolerance: Float = 0.9f): RenderEntity? {
        val selfId = state.self?.entityId
        return state.entities
            .asSequence()
            .filter { it.id != selfId }
            .map { it to hypot(it.mover.x(nowMs) - worldX, it.mover.y(nowMs) - worldY) }
            .filter { it.second <= tolerance }
            .minByOrNull { it.second }
            ?.first
    }

    fun inAttackRange(state: GameState, entity: RenderEntity): Boolean {
        val me = state.self ?: return false
        return chebyshev(me.mover.toX, me.mover.toY, entity.mover.toX, entity.mover.toY) <= ProtocolConstants.ATTACK_RANGE
    }
}
