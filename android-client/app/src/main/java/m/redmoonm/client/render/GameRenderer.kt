package m.redmoonm.client.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import m.redmoonm.client.game.ChatLine
import m.redmoonm.client.game.GameState
import m.redmoonm.client.game.RenderEntity
import m.redmoonm.client.game.chebyshev
import m.redmoonm.client.protocol.ChatBroadcastMsg
import m.redmoonm.client.protocol.ProtocolConstants
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 인게임 Canvas 렌더러.
 *
 * 원칙
 *  - 좌표는 전부 [HudGeometry] 의 정수 픽셀에서 온다. 그리기 직전 roundToInt 로 정수화해
 *    1px 계단·반픽셀 흐림을 막는다(텍스트는 isSubpixelText 사용).
 *  - 비트맵은 [SpriteBank] 가 1회 디코드해 캐시한다. onDraw 에서 디코드하지 않는다.
 *  - 매 프레임 새 객체를 만들지 않는다(사각형·패스·페인트·정렬 리스트 재사용).
 *  - 스프라이트는 8방향 1장 + [MotionState] 절차 애니메이션으로 걷기·공격·피격·사망을 만든다.
 */
class GameRenderer(
    private val density: Float,
    private val sprites: SpriteBank,
) {

    private var geo = HudGeometry(1, 1, density, 0, 0, 0, 0)

    /** 이 화면에서 그릴 내 캐릭터의 아트 클래스(knight/archer/mage/priest 인덱스). */
    @Volatile
    var selfClassIndex: Int = 0

    // ------------------------------------------------------------------ 페인트

    private val fill = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
    }
    private val stroke = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    /** 픽셀아트 스프라이트: 보간·안티앨리어스 금지(정수 배율 NEAREST). */
    private val spritePaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }
    /** 그림자·블러처럼 부드러워야 하는 것만 보간한다. */
    private val softPaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
        isDither = true
    }
    /** 배경 원화는 사진이므로 보간한다(픽셀아트 아님). */
    private val bgPaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
        isDither = true
    }
    private val flashPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        colorFilter = PorterDuffColorFilter(0x59FF3B30, PorterDuff.Mode.SRC_ATOP)
    }
    private val textPaint = Paint().apply {
        isAntiAlias = true
        isSubpixelText = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val bodyPaint = Paint().apply {
        isAntiAlias = true
        isSubpixelText = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    private val serifPaint = Paint().apply {
        isAntiAlias = true
        isSubpixelText = true
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    }

    private val rect = RectF()
    private val path = Path()
    private val shaders = HashMap<String, Shader>()
    private val measureBuf = StringBuilder(64)

    // ------------------------------------------------------------------ 상태(재사용)

    private class Rec {
        var x = Float.NaN
        var y = Float.NaN
        var vx = 0f
        var vy = 0f
        var lastTargetX = Float.NaN
        var lastTargetY = Float.NaN
        var lastHp = 0
        val motion = MotionState()
    }

    private val recs = HashMap<Int, Rec>()
    private val drawList = ArrayList<RenderEntity>(32)
    private val entityOrder = Comparator<RenderEntity> { a, b -> a.mover.toY.compareTo(b.mover.toY) }

    private var camX = Float.NaN
    private var camY = Float.NaN
    private var bgLagX = Float.NaN
    private var bgLagY = Float.NaN
    private var lastFrameMs = 0L
    private var lastSelfHp = -1

    private var frost: Bitmap? = null
    private var menuWasOpen = false

    private val shadowBitmap: Bitmap = createShadowBitmap()
    private val shadowRect = RectF()

    // ------------------------------------------------------------------ 뷰포트

    fun updateViewport(width: Int, height: Int, insetTop: Int, insetBottom: Int, insetLeft: Int, insetRight: Int) {
        val next = HudGeometry(width, height, density, insetLeft, insetTop, insetRight, insetBottom)
        if (next.screenW != geo.screenW || next.screenH != geo.screenH || next.insetTop != geo.insetTop ||
            next.insetBottom != geo.insetBottom || next.scale != geo.scale
        ) {
            shaders.clear()
            frost = null
        }
        geo = next
    }

    fun currentGeometry(): HudGeometry = geo

    fun cameraX(): Float = if (camX.isNaN()) 0f else camX

    fun cameraY(): Float = if (camY.isNaN()) 0f else camY

    private fun tp(v: Float): Float = max(1f, v * geo.scale)

    // ------------------------------------------------------------------ 프레임

    fun draw(canvas: Canvas, state: GameState, input: InputState, fx: FxState, nowMs: Long, fps: Int, dropped: Int) {
        val dtMs = if (lastFrameMs == 0L) 16f else (nowMs - lastFrameMs).toFloat().coerceIn(1f, 120f)
        lastFrameMs = nowMs
        canvas.drawColor(HudTokens.INK)

        val self = state.self
        if (self == null) {
            drawBackground(canvas, 0f, 0f)
            drawIdleHint(canvas)
            return
        }

        // ---- 카메라: 캐릭터를 0.55 지점에 두고 lerp 0.12 로 따라온다.
        val targetX = self.mover.x(nowMs)
        val targetY = self.mover.y(nowMs)
        val f = (dtMs / 16.67f).coerceIn(0.2f, 3f)
        if (camX.isNaN()) {
            camX = targetX; camY = targetY; bgLagX = targetX; bgLagY = targetY
        } else {
            camX += (targetX - camX) * 0.12f * f
            camY += (targetY - camY) * 0.12f * f
        }
        bgLagX += (camX - bgLagX) * 0.08f * f
        bgLagY += (camY - bgLagY) * 0.08f * f

        val bgOffX = ((bgLagX - camX) * geo.tilePx).coerceIn(-24f * geo.scale, 24f * geo.scale)
        val bgOffY = ((bgLagY - camY) * geo.tilePx).coerceIn(-24f * geo.scale, 24f * geo.scale)
        drawBackground(canvas, bgOffX, bgOffY)
        drawWorldEntities(canvas, state, input, fx, nowMs, dtMs, advance = true)
        if (input.menuOpen) {
            if (!menuWasOpen) {
                frost = null
                buildFrost(state, fx, nowMs, dtMs)
            }
            menuWasOpen = true
        } else if (menuWasOpen) {
            menuWasOpen = false
            frost = null
        }
        drawJoystick(canvas, input)
        drawHud(canvas, state, input, fx, nowMs, fps, dropped)
    }

    // ------------------------------------------------------------------ 배경

    /** 배경 원화를 cover 로 깐다. 픽셀 경계는 floor/ceil 로 맞춰 1px 흰 줄을 막는다. */
    private fun drawBackground(canvas: Canvas, offsetX: Float, offsetY: Float) {
        val bg = sprites.background()
        if (bg == null) {
            fill.shader = null
            fill.color = HudTokens.INK_SOFT
            canvas.drawRect(0f, 0f, geo.screenW.toFloat(), geo.screenH.toFloat(), fill)
            return
        }
        val over = 1.06f // 패럴랙스 여유(가장자리 비는 것 방지)
        val scale = max(geo.screenW / bg.width.toFloat(), geo.screenH / bg.height.toFloat()) * over
        val w = bg.width * scale
        val h = bg.height * scale
        val left = (geo.screenW - w) / 2f + offsetX
        val top = (geo.screenH - h) / 2f + offsetY
        bgPaint.alpha = 255
        canvas.drawBitmap(
            bg,
            null,
            RectF(floor(left), floor(top), ceil(left + w), ceil(top + h)),
            bgPaint,
        )
        // 어두운 비네트(가장자리 가독성)
        if (vignette == null) vignette = RadialGradient(
            geo.screenW / 2f, geo.screenH / 2f, max(geo.screenW, geo.screenH) * 0.72f,
            intArrayOf(0x00000000, 0x00000000, 0x4D000000),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
        fill.shader = vignette
        canvas.drawRect(0f, 0f, geo.screenW.toFloat(), geo.screenH.toFloat(), fill)
        fill.shader = null
    }

    private var vignette: Shader? = null

    // ------------------------------------------------------------------ 엔티티

    private fun drawWorldEntities(
        canvas: Canvas,
        state: GameState,
        input: InputState,
        fx: FxState,
        nowMs: Long,
        dtMs: Float,
        advance: Boolean,
    ) {
        val selfInfo = state.self ?: return
        if (advance && lastSelfHp >= 0 && selfInfo.hp < lastSelfHp) fx.selfHit(nowMs)
        if (advance) lastSelfHp = selfInfo.hp

        drawList.clear()
        drawList.addAll(state.entities)
        drawList.sortWith(entityOrder)

        val selfId = selfInfo.entityId
        var selfScreenX = geo.screenW / 2
        var selfScreenY = geo.cameraAnchorY

        for (entity in drawList) {
            val rec = recFor(entity.id)
            val targetX = entity.mover.x(nowMs)
            val targetY = entity.mover.y(nowMs)
            val dtSec = dtMs / 1000f
            val isSelf = entity.id == selfId

            var speedTiles = 0f
            var vdx = 0f
            var vdy = 0f
            if (!rec.lastTargetX.isNaN()) {
                vdx = targetX - rec.lastTargetX
                vdy = targetY - rec.lastTargetY
                speedTiles = hypot(vdx, vdy) / dtSec
            }
            rec.lastTargetX = targetX
            rec.lastTargetY = targetY

            if (rec.x.isNaN()) {
                rec.x = targetX
                rec.y = targetY
            }
            if (advance) {
                // 서버 권위 좌표를 향해 가속 0.18 / 마찰 0.22 로 따라간다(즉시 튀지 않게).
                val f = (dtMs / 16.67f).coerceIn(0.2f, 3f)
                rec.vx = (rec.vx + (targetX - rec.x) * 0.18f * f) * (1f - 0.22f * f).coerceIn(0f, 0.9f)
                rec.vy = (rec.vy + (targetY - rec.y) * 0.18f * f) * (1f - 0.22f * f).coerceIn(0f, 0.9f)
                rec.x += rec.vx
                rec.y += rec.vy
                if (abs(targetX - rec.x) > 3f || abs(targetY - rec.y) > 3f) {
                    rec.x = targetX; rec.y = targetY; rec.vx = 0f; rec.vy = 0f
                }
            }

            val sx = geo.screenW / 2f + (rec.x - camX) * geo.tilePx
            val sy = geo.cameraAnchorY + (rec.y - camY) * geo.tilePx

            val moving = if (isSelf && advance) {
                input.joystickActive && input.magnitude > InputState.DEAD_ZONE
            } else {
                speedTiles > 0.4f
            }
            if (advance) {
                if (isSelf) {
                    rec.motion.update(
                        dtMs, moving, input.joyX, input.joyY,
                        max(speedTiles, if (moving) 5f else 0f), entity.hp, nowMs,
                    )
                } else {
                    rec.motion.update(dtMs, moving, vdx * 100f, vdy * 100f, speedTiles, entity.hp, nowMs)
                }
            }
            if (isSelf) {
                selfScreenX = sx.roundToInt()
                selfScreenY = sy.roundToInt()
            }

            if (sx < -geo.tilePx * 3 || sy < -geo.tilePx * 4 ||
                sx > geo.screenW + geo.tilePx * 3 || sy > geo.screenH + geo.tilePx * 3
            ) {
                continue
            }

            drawEntity(canvas, entity, rec.motion, sx, sy, isSelf, state.targetId == entity.id)
        }

        if (advance && recs.size > 256) {
            val alive = HashSet<Int>(drawList.size * 2)
            for (entity in drawList) alive.add(entity.id)
            recs.keys.retainAll(alive)
        }

        // ---- 내 캐릭터 공격 이펙트
        val attackElapsed = nowMs - fx.attackAtMs
        if (fx.attackAtMs > 0 && attackElapsed in 0..420) {
            drawSwing(canvas, selfScreenX, selfScreenY, fx.attackAngleDeg, attackElapsed)
        }
        drawSelfEffects(canvas, selfScreenX, selfScreenY, fx, nowMs)
    }

    private fun recFor(id: Int): Rec = recs.getOrPut(id) { Rec() }

    /** 그림자 타원 높이(스프라이트 키에 비례, 최소 6px). */
    private fun shadowHeight(spriteHeight: Int): Float = max(tp(6f), spriteHeight * 0.16f)

    /** 발 기준선 보정값(그림자가 발 선에 놓이도록 스프라이트 밑면보다 살짝 아래). */
    private fun shHHalf(spriteHeight: Int): Float = shadowHeight(spriteHeight) * 0.5f

    private fun drawEntity(
        canvas: Canvas,
        entity: RenderEntity,
        motion: MotionState,
        sx: Float,
        sy: Float,
        isSelf: Boolean,
        isTarget: Boolean,
    ) {
        val tile = geo.tilePx
        val bitmap = bitmapFor(entity, motion, isSelf)

        // 픽셀아트: 정수 배율만. (목표 높이 / 원본 높이)를 반올림해 1x·2x·3x… 로 그린다.
        val targetH = when {
            entity.kind == 1 -> tile * 2.2f
            entity.kind >= 2 -> tile * 2.9f
            else -> tile * 2.8f
        }
        val naturalH = bitmap?.height ?: 48
        val naturalW = bitmap?.width ?: 32
        val scale = if (bitmap == null) 1 else ((targetH / naturalH).roundToInt()).coerceIn(1, 8)
        val h = naturalH * scale
        val w = naturalW * scale

        // 변위는 정수 픽셀로 스냅한다(0.5px 어긋나면 픽셀 계단이 깨진다).
        val bounce = (motion.bouncePx * geo.scale).roundToInt()
        val shake = (motion.shakePx * geo.scale).roundToInt()
        val lunge = motion.lungePx * geo.scale
        val dirRad = Math.toRadians((90.0 - motion.direction * 45.0))
        val lungeX = (cos(dirRad) * lunge).roundToInt()
        val lungeY = (-sin(dirRad) * lunge).roundToInt()

        // 발 기준선: 캐릭터·몬스터·NPC 모두 이 y 에 발이 닿는다(그림자도 같은 선).
        val feetX = (sx + shake + lungeX).roundToInt()
        val feetY = (sy - shHHalf(h) + bounce + lungeY).roundToInt()
        val left = feetX - w / 2
        val top = feetY - h

        // ---- 그림자: 발 기준선에 맞춘다
        val shW = w * 1.25f * motion.shadowScale
        val shH = shadowHeight(h) * motion.shadowScale
        shadowRect.set(feetX - shW / 2f, feetY - shH / 2f, feetX + shW / 2f, feetY + shH / 2f)
        softPaint.alpha = (170 * motion.alpha).toInt().coerceIn(0, 255)
        canvas.drawBitmap(shadowBitmap, null, shadowRect, softPaint)
        softPaint.alpha = 255

        if (isTarget) {
            stroke.color = HudTokens.DANGER
            stroke.strokeWidth = tp(2.5f)
            rect.set(feetX - w * 0.45f, feetY - shH, feetX + w * 0.45f, feetY + shH)
            canvas.drawOval(rect, stroke)
        }

        if (bitmap != null) {
            rect.set(left.toFloat(), top.toFloat(), (left + w).toFloat(), feetY.toFloat())
            spritePaint.alpha = (255 * motion.alpha).toInt().coerceIn(0, 255)
            val hitFlash = isSelf && motion.motion == Motion.HIT
            canvas.drawBitmap(bitmap, null, rect, if (hitFlash) flashPaint else spritePaint)
            spritePaint.alpha = 255
        } else {
            fill.shader = null
            fill.color = if (entity.kind == 1) HudTokens.DANGER else HudTokens.MP
            canvas.drawCircle(feetX.toFloat(), feetY - h / 2f, h / 3f, fill)
        }

        val spriteTop = top
        val shiftX = (shake + lungeX).toFloat()

        // ---- 이름표: 캐릭터 파랑 · NPC 노랑 · 몬스터 붉음
        val nameColor = when {
            isSelf -> HudTokens.PAPER
            entity.kind == 1 -> HudTokens.DANGER
            entity.kind >= 2 -> HudTokens.GOLD_LIGHT
            else -> HudTokens.MP
        }
        val title = if (entity.kind == 1 || entity.kind >= 2) entity.name else "Lv.${entity.level} ${entity.name}"
        textPaint.textSize = tp(16f)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = nameColor
        textPaint.setShadowLayer(tp(3f), 0f, tp(1f), 0xCC000000.toInt())
        val maxNameW = tile * 5f
        canvas.drawText(
            TextClip.ellipsize(title, maxNameW) { textPaint.measureText(it) },
            (sx + shiftX).roundToInt().toFloat(),
            (spriteTop - tp(8f)).roundToInt().toFloat(),
            textPaint,
        )
        textPaint.clearShadowLayer()

        // 몬스터 HP 바
        if (entity.kind == 1 && entity.maxHp > 0 && entity.hp < entity.maxHp) {
            val barW = w * 0.8f
            val barH = tp(4f)
            val left = (sx + shiftX - barW / 2f).roundToInt().toFloat()
            val top = (spriteTop - tp(22f)).roundToInt().toFloat()
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.INK, 0.66f)
            rect.set(left, top, left + barW, top + barH)
            canvas.drawRoundRect(rect, barH / 2, barH / 2, fill)
            fill.color = HudTokens.HP
            rect.set(left, top, left + barW * (entity.hp.toFloat() / entity.maxHp).coerceIn(0f, 1f), top + barH)
            canvas.drawRoundRect(rect, barH / 2, barH / 2, fill)
        }
    }

    private fun bitmapFor(entity: RenderEntity, motion: MotionState, isSelf: Boolean): Bitmap? = when {
        entity.kind == 1 -> sprites.monsterSprite(entity.id % 5)
        entity.kind >= 2 -> sprites.npcSprite(entity.id % 3)
        isSelf -> sprites.directionSprite(selfClassIndex, motion.direction)
        else -> sprites.directionSprite(SpriteBank.classIndexOfJob(entity.id % 4), motion.direction)
    }

    /** 공격 휘두름 호(320ms 중 420ms까지 여운). */
    private fun drawSwing(canvas: Canvas, sx: Int, sy: Int, angleDeg: Float, elapsed: Long) {
        val canvasAngle = 90f - angleDeg
        val t = (elapsed / 420f).coerceIn(0f, 1f)
        val alpha = ((1f - t) * 255).toInt().coerceIn(0, 255)
        val r = geo.tilePx * 1.15f
        stroke.color = HudTokens.withAlpha(HudTokens.GOLD_LIGHT, alpha / 255f)
        stroke.strokeWidth = tp(7f)
        rect.set(sx - r, sy - r * 1.4f, sx + r, sy + r * 0.6f)
        canvas.drawArc(rect, canvasAngle - 55f + 90f * t, 90f, false, stroke)
        stroke.color = HudTokens.withAlpha(HudTokens.WHITE, alpha / 510f)
        stroke.strokeWidth = tp(3f)
        canvas.drawArc(rect, canvasAngle - 55f + 90f * t, 90f, false, stroke)
    }

    /** 스킬 마법진(0.4초 회전) + 피격 붉은 플래시 + 스킬 발동 화면 플래시. */
    private fun drawSelfEffects(canvas: Canvas, sx: Int, sy: Int, fx: FxState, nowMs: Long) {
        val skillElapsed = nowMs - fx.skillAtMs
        if (fx.skillAtMs > 0 && skillElapsed in 0..400) {
            val r = geo.tilePx * 1.1f
            val rot = skillElapsed * 0.9f
            canvas.save()
            canvas.rotate(rot, sx.toFloat(), sy.toFloat())
            stroke.color = 0xCC8FD4FF.toInt()
            stroke.strokeWidth = tp(3f)
            rect.set(sx - r, sy - r * 0.45f, sx + r, sy + r * 0.45f)
            canvas.drawOval(rect, stroke)
            stroke.color = 0x9990E0FF.toInt()
            stroke.strokeWidth = tp(2f)
            rect.set(sx - r * 0.66f, sy - r * 0.3f, sx + r * 0.66f, sy + r * 0.3f)
            canvas.drawOval(rect, stroke)
            path.reset()
            for (i in 0 until 6) {
                val a = Math.PI * 2 * i / 6
                path.moveTo(sx + (cos(a) * r * 0.35f).toFloat(), sy + (sin(a) * r * 0.16f).toFloat())
                path.lineTo(sx + (cos(a) * r).toFloat(), sy + (sin(a) * r * 0.45f).toFloat())
            }
            canvas.drawPath(path, stroke)
            canvas.restore()
        }
        val flashElapsed = nowMs - fx.flashAtMs
        if (fx.flashAtMs > 0 && flashElapsed in 0..150) {
            val a = ((1f - flashElapsed / 150f) * 0.45f * 255).toInt().coerceIn(0, 255)
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.WHITE, a / 255f * 0.85f)
            canvas.drawRect(0f, 0f, geo.screenW.toFloat(), geo.screenH.toFloat(), fill)
        }
        val hitElapsed = nowMs - fx.selfHitAtMs
        if (fx.selfHitAtMs > 0 && hitElapsed in 0..90) {
            val a = ((1f - hitElapsed / 90f) * 0.35f * 255).toInt().coerceIn(0, 255)
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.DANGER, a / 255f)
            rect.set(sx - geo.tilePx * 0.9f, sy - geo.tilePx * 2.4f, sx + geo.tilePx * 0.9f, sy.toFloat())
            canvas.drawOval(rect, fill)
        }
    }

    // ------------------------------------------------------------------ 플로팅 조이스틱

    /** 손가락을 댄 자리에 나타나는 조이스틱(고정 자리 없음 → 게임 화면을 가리지 않는다). */
    private fun drawJoystick(canvas: Canvas, input: InputState) {
        if (!input.joystickActive || input.joyRadius <= 0f) return
        val cx = input.joyOriginX
        val cy = input.joyOriginY
        val r = input.joyRadius
        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.INK, 0.35f)
        canvas.drawCircle(cx, cy, r, fill)
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.85f)
        stroke.strokeWidth = tp(2f)
        canvas.drawCircle(cx, cy, r, stroke)
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.35f)
        stroke.strokeWidth = tp(1.5f)
        canvas.drawCircle(cx, cy, r * InputState.DEAD_ZONE, stroke)
        val knob = r * 0.34f
        val maxOffset = r - knob
        val kx = cx + input.joyX * maxOffset
        val ky = cy + input.joyY * maxOffset
        fill.color = HudTokens.withAlpha(if (input.running) HudTokens.GOLD_LIGHT else HudTokens.PAPER, 0.6f)
        canvas.drawCircle(kx, ky, knob, fill)
        stroke.color = HudTokens.GOLD_LIGHT
        stroke.strokeWidth = tp(2f)
        canvas.drawCircle(kx, ky, knob, stroke)
    }

    // ------------------------------------------------------------------ HUD

    private fun drawHud(canvas: Canvas, state: GameState, input: InputState, fx: FxState, nowMs: Long, fps: Int, dropped: Int) {
        val me = state.self ?: return
        drawProfile(canvas, state)
        drawBuffs(canvas)
        drawTopIcons(canvas, input)
        drawMinimap(canvas, state)
        drawQuest(canvas, state)
        drawChat(canvas, state)
        drawQuickSlots(canvas, input)
        drawExpBar(canvas, state, me)
        drawActionButtons(canvas, input)
        drawTargetCard(canvas, state)
        drawMenuTrigger(canvas, input)
        if (input.menuOpen) drawDropdown(canvas, input)
        drawNotice(canvas, state, nowMs)
        drawStatusLine(canvas, state, fps, dropped)
    }

    // ---- 공통: 패널·글자·게이지·버튼 상태

    /** 패널 = 바탕(panel 72%) + 바깥 2px panelEdge + 안쪽 1px goldLight. 모서리 반경 0. */
    private fun panel(canvas: Canvas, r: IntRect, alphaScale: Float = 1f) {
        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.PANEL, HudTokens.ALPHA_PANEL * alphaScale)
        canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
        stroke.color = HudTokens.PANEL_EDGE
        stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
        canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), stroke)
        val inset = tp((HudTokens.BORDER_OUTER + HudTokens.BORDER_INNER).toFloat())
        stroke.color = HudTokens.GOLD_LIGHT
        stroke.strokeWidth = tp(HudTokens.BORDER_INNER.toFloat())
        canvas.drawRect(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset, stroke)
    }

    /** 글자 크기는 토큰 5단계(16/20/24/32/48)만 쓴다. 수치는 오른쪽, 라벨·버튼은 중앙. */
    private fun text(
        canvas: Canvas,
        value: String,
        x: Float,
        y: Float,
        size: Int,
        color: Int,
        align: Paint.Align = Paint.Align.LEFT,
        serif: Boolean = false,
        shadow: Boolean = false,
    ) {
        val paint = when {
            serif -> serifPaint
            align == Paint.Align.LEFT -> bodyPaint
            else -> textPaint
        }
        paint.textSize = tp(size.toFloat())
        paint.textAlign = align
        paint.color = color
        if (shadow) paint.setShadowLayer(tp(2f), 0f, tp(1f), HudTokens.withAlpha(HudTokens.INK, 0.85f))
        canvas.drawText(value, x.roundToInt().toFloat(), y.roundToInt().toFloat(), paint)
        if (shadow) paint.clearShadowLayer()
    }

    private fun clipped(value: String, maxWidth: Float, size: Int, serif: Boolean = false, bold: Boolean = true): String {
        val paint = if (serif) serifPaint else if (bold) textPaint else bodyPaint
        paint.textSize = tp(size.toFloat())
        return TextClip.ellipsize(value, maxWidth) { paint.measureText(it) }
    }

    /** 게이지: 높이 22, 안쪽 인셋 2, 빈 칸 inkSoft, 테두리 1px goldLight. */
    private fun gauge(canvas: Canvas, r: IntRect, ratio: Float, color: Int) {
        fill.shader = null
        fill.color = HudTokens.INK_SOFT
        canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
        val inset = tp(HudTokens.BAR_INSET.toFloat())
        val w = (r.width - inset * 2) * ratio.coerceIn(0f, 1f)
        if (w > 0f) {
            fill.color = color
            canvas.drawRect(r.left + inset, r.top + inset, r.left + inset + w, r.bottom - inset, fill)
        }
        stroke.color = HudTokens.GOLD_LIGHT
        stroke.strokeWidth = tp(HudTokens.BORDER_INNER.toFloat())
        canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), stroke)
    }

    private fun pressed(input: InputState, target: HudTarget, index: Int = 0): Boolean =
        input.pressedTarget == target && input.pressedIndex == index

    /**
     * 버튼 상태 4종: 기본(ink) / 눌림(inkSoft) / 비활성(알파 0.45 + 글자 muted) / 강조(테두리 goldLight).
     */
    private fun buttonFill(pressed: Boolean, disabled: Boolean, highlighted: Boolean): Int = when {
        disabled -> HudTokens.withAlpha(HudTokens.INK, HudTokens.ALPHA_DISABLED)
        highlighted -> HudTokens.GOLD_LIGHT
        pressed -> HudTokens.INK_SOFT
        else -> HudTokens.INK
    }

    private fun buttonEdge(pressed: Boolean, disabled: Boolean, highlighted: Boolean): Int = when {
        disabled -> HudTokens.withAlpha(HudTokens.MUTED, HudTokens.ALPHA_DISABLED)
        pressed || highlighted -> HudTokens.GOLD_LIGHT
        else -> HudTokens.PANEL_EDGE
    }

    /** 글자색: 비활성 muted·알파 0.45, 강조(금색 바탕)는 ink, 그 외 paper. */
    private fun buttonText(disabled: Boolean, highlighted: Boolean = false): Int = when {
        disabled -> HudTokens.withAlpha(HudTokens.MUTED, HudTokens.ALPHA_DISABLED)
        highlighted -> HudTokens.INK
        else -> HudTokens.PAPER
    }

    /** 픽셀아트 아이콘은 정수 배율로만 그린다. */
    private fun iconScale(bmp: Bitmap, box: IntRect): Int =
        min((box.width * 0.9f / bmp.width).toInt(), (box.height * 0.9f / bmp.height).toInt()).coerceAtLeast(1)

    private fun drawIconIn(canvas: Canvas, bmp: Bitmap, box: IntRect, alpha: Int = 255) {
        val scale = iconScale(bmp, box)
        val w = bmp.width * scale
        val h = bmp.height * scale
        val left = box.centerX - w / 2
        val top = box.centerY - h / 2
        spritePaint.alpha = alpha
        canvas.drawBitmap(bmp, null, RectF(left.toFloat(), top.toFloat(), (left + w).toFloat(), (top + h).toFloat()), spritePaint)
        spritePaint.alpha = 255
    }

    // ---- 프로필(레벨·HP·MP)

    private fun drawProfile(canvas: Canvas, state: GameState) {
        val me = state.self ?: return
        val r = geo.profileRect
        panel(canvas, r)
        val s = geo.scale
        val pad = (HudTokens.PANEL_PADDING * s).roundToInt()

        val badge = IntRect(r.left + pad, r.top + pad, r.left + pad + (80 * s).roundToInt(), r.top + pad + (80 * s).roundToInt())
        fill.color = HudTokens.INK
        canvas.drawRect(badge.left.toFloat(), badge.top.toFloat(), badge.right.toFloat(), badge.bottom.toFloat(), fill)
        stroke.color = HudTokens.PANEL_EDGE
        stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
        canvas.drawRect(badge.left.toFloat(), badge.top.toFloat(), badge.right.toFloat(), badge.bottom.toFloat(), stroke)
        text(canvas, me.level.toString(), badge.centerX.toFloat(), badge.centerY + tp(11f), HudTokens.TYPE_TITLE, HudTokens.GOLD_LIGHT, Paint.Align.CENTER, serif = true)
        text(canvas, "LV", badge.centerX.toFloat(), badge.bottom - tp(10f), HudTokens.TYPE_CAPTION, HudTokens.MUTED, Paint.Align.CENTER)

        val contentLeft = badge.right + (HudTokens.SP_3 * s).roundToInt()
        val contentRight = r.right - pad
        text(canvas, clipped(me.name.ifBlank { "모험가" }, (contentRight - contentLeft - (90 * s)), HudTokens.TYPE_SUBTITLE, serif = true),
            contentLeft.toFloat(), r.top + pad + (22 * s), HudTokens.TYPE_SUBTITLE, HudTokens.PAPER, serif = true, shadow = true)
        text(canvas, "${formatNumber(me.gold)} G", contentRight.toFloat(), r.top + pad + (22 * s), HudTokens.TYPE_BODY, HudTokens.GOLD_LIGHT, Paint.Align.RIGHT, shadow = true)

        val barW = contentRight - contentLeft
        val barH = (HudTokens.BAR_HEIGHT * s).roundToInt()
        val hpTop = r.top + pad + (34 * s).roundToInt()
        val hpBar = IntRect(contentLeft, hpTop, contentLeft + barW, hpTop + barH)
        gauge(canvas, hpBar, me.hp.toFloat() / me.maxHp.coerceAtLeast(1), HudTokens.HP)
        text(canvas, "${formatNumber(me.hp.toLong())} / ${formatNumber(me.maxHp.toLong())}",
            hpBar.centerX.toFloat(), hpBar.centerY + tp(6f), HudTokens.TYPE_CAPTION, HudTokens.WHITE, Paint.Align.CENTER, shadow = true)

        val mpTop = hpBar.bottom + (HudTokens.SP_2 * s).roundToInt()
        val mpBar = IntRect(contentLeft, mpTop, contentLeft + barW, mpTop + barH)
        gauge(canvas, mpBar, me.mp.toFloat() / me.maxMp.coerceAtLeast(1), HudTokens.MP)
        text(canvas, "MP ${formatNumber(me.mp.toLong())} / ${formatNumber(me.maxMp.toLong())}",
            mpBar.centerX.toFloat(), mpBar.centerY + tp(6f), HudTokens.TYPE_CAPTION, HudTokens.WHITE, Paint.Align.CENTER, shadow = true)

        val info = "CH${me.channel} · ${me.onlineInChannel}명 · (${me.mover.toX.toInt()}, ${me.mover.toY.toInt()})"
        text(canvas, clipped(info, barW.toFloat(), HudTokens.TYPE_CAPTION, bold = false),
            contentLeft.toFloat(), (r.bottom - pad).toFloat(), HudTokens.TYPE_CAPTION, HudTokens.MUTED)
    }

    // ---- 버프 4칸

    private fun drawBuffs(canvas: Canvas) {
        val r = geo.buffRect
        val s = geo.scale
        val gap = (HudTokens.SP_2 * s).roundToInt()
        val slot = ((r.width - gap * 3) / 4).coerceAtLeast(8)
        for (i in 0 until 4) {
            val left = r.left + i * (slot + gap)
            val cell = IntRect(left, r.top, left + slot, r.top + slot)
            fill.color = HudTokens.withAlpha(HudTokens.INK, 0.85f)
            canvas.drawRect(cell.left.toFloat(), cell.top.toFloat(), cell.right.toFloat(), cell.bottom.toFloat(), fill)
            stroke.color = HudTokens.PANEL_EDGE
            stroke.strokeWidth = tp(1f)
            canvas.drawRect(cell.left.toFloat(), cell.top.toFloat(), cell.right.toFloat(), cell.bottom.toFloat(), stroke)
            sprites.skillSprite(8 + i)?.let { drawIconIn(canvas, it, cell.inset(tp(4f).roundToInt(), tp(4f).roundToInt()), 235) }
        }
    }

    // ---- 상단 기능 아이콘 10종(24px 격자 벡터 글리프)

    private fun drawTopIcons(canvas: Canvas, input: InputState) {
        for (i in 0 until LayoutContract.ICON_COUNT) {
            val cell = geo.iconRects[i]
            val box = geo.iconVisualRect(i)
            val isPressed = pressed(input, HudTarget.ICON, i)
            fill.color = buttonFill(isPressed, disabled = false, highlighted = false)
            canvas.drawRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), fill)
            stroke.color = buttonEdge(isPressed, false, false)
            stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
            canvas.drawRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), stroke)
            // 24px 격자 아이콘을 4배(96px)로 그린다.
            val glyphSize = (HudTokens.ICON_GRID * 4 * geo.scale).roundToInt()
            val glyph = IntRect(
                box.centerX - glyphSize / 2,
                box.centerY - glyphSize / 2,
                box.centerX - glyphSize / 2 + glyphSize,
                box.centerY - glyphSize / 2 + glyphSize,
            )
            stroke.color = if (isPressed) HudTokens.WHITE else HudTokens.PAPER
            HudGlyphs.draw(canvas, i, glyph, stroke)
            if (isPressed) {
                stroke.color = HudTokens.GOLD_LIGHT
                stroke.strokeWidth = tp(HudTokens.BORDER_INNER.toFloat())
                canvas.drawRect(cell.left + tp(1f), cell.top + tp(1f), cell.right - tp(1f), cell.bottom - tp(1f), stroke)
            }
        }
    }

    // ---- 미니맵

    private fun drawMinimap(canvas: Canvas, state: GameState) {
        val r = geo.minimapRect
        panel(canvas, r)
        val s = geo.scale
        text(canvas, mapName(state.self?.mapId ?: 0), r.centerX.toFloat(), r.top + (34 * s), HudTokens.TYPE_BODY, HudTokens.PAPER, Paint.Align.CENTER, serif = true, shadow = true)

        val cx = r.centerX
        val cy = r.top + (170 * s).roundToInt()
        val radius = (96 * s).roundToInt()
        fill.shader = null
        fill.color = HudTokens.INK_SOFT
        canvas.drawCircle(cx.toFloat(), cy.toFloat(), radius.toFloat(), fill)
        stroke.color = HudTokens.PANEL_EDGE
        stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
        canvas.drawCircle(cx.toFloat(), cy.toFloat(), radius.toFloat(), stroke)
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.45f)
        stroke.strokeWidth = tp(1f)
        canvas.drawCircle(cx.toFloat(), cy.toFloat(), radius * 0.66f, stroke)
        canvas.drawCircle(cx.toFloat(), cy.toFloat(), radius * 0.33f, stroke)
        path.reset()
        path.moveTo(cx - radius.toFloat(), cy.toFloat()); path.lineTo(cx + radius.toFloat(), cy.toFloat())
        path.moveTo(cx.toFloat(), cy - radius.toFloat()); path.lineTo(cx.toFloat(), cy + radius.toFloat())
        canvas.drawPath(path, stroke)

        val me = state.self
        if (me != null) {
            val now = System.currentTimeMillis()
            val originX = me.mover.x(now)
            val originY = me.mover.y(now)
            for (entity in state.entities) {
                if (entity.id == me.entityId) continue
                val dx = (entity.mover.toX - originX) * (radius / 8f)
                val dy = (entity.mover.toY - originY) * (radius / 8f)
                if (hypot(dx, dy) > radius * 0.92f) continue
                fill.color = if (entity.kind == 1) HudTokens.DANGER else HudTokens.MP
                canvas.drawCircle(cx + dx, cy + dy, tp(4f), fill)
            }
            path.reset()
            path.moveTo(cx.toFloat(), cy - tp(8f))
            path.lineTo(cx + tp(7f), cy + tp(7f))
            path.lineTo(cx - tp(7f), cy + tp(7f))
            path.close()
            fill.color = HudTokens.GOLD_LIGHT
            canvas.drawPath(path, fill)
        }
        text(canvas, "안전 지역", r.centerX.toFloat(), r.bottom - (14 * s), HudTokens.TYPE_CAPTION, HudTokens.MUTED, Paint.Align.CENTER)
    }

    private fun mapName(mapId: Int): String = when (mapId) {
        1 -> "새벽 광장"
        2 -> "안개 숲"
        3 -> "폐광 입구"
        else -> "지역 $mapId"
    }

    // ---- 퀘스트 3줄

    private fun drawQuest(canvas: Canvas, state: GameState) {
        val r = geo.questRect
        panel(canvas, r)
        val s = geo.scale
        text(canvas, "진행 중인 임무", r.left + (HudTokens.PANEL_PADDING * s), r.top + (34 * s), HudTokens.TYPE_BODY, HudTokens.PAPER, serif = true, shadow = true)
        val lineH = (HudTokens.TYPE_CAPTION * HudTokens.LINE_HEIGHT + HudTokens.SP_1) * s
        var y = r.top + (76 * s)
        for (line in TextClip.head(questLines(state), 3)) {
            text(canvas, "·", r.left + (HudTokens.PANEL_PADDING * s), y, HudTokens.TYPE_CAPTION, HudTokens.GOLD_LIGHT)
            text(canvas, clipped(line, r.width - (48 * s), HudTokens.TYPE_CAPTION, bold = false),
                r.left + (32 * s), y, HudTokens.TYPE_CAPTION, HudTokens.PAPER)
            y += lineH
        }
    }

    private fun questLines(state: GameState): List<String> {
        val monsters = state.entities.count { it.kind == 1 }
        return listOf(
            "주변 몬스터 ${monsters}마리 확인",
            "사냥 기록은 서버 v2에서 열립니다",
            "마을 상인과 대화 (준비 중)",
        )
    }

    // ---- 채팅 4줄 + 탭

    private fun drawChat(canvas: Canvas, state: GameState) {
        val r = geo.chatRect
        val s = geo.scale
        panel(canvas, r)
        val tabH = (32 * s).roundToInt()
        val tabW = r.width / 4
        val tabs = arrayOf("전체", "월드", "채널", "시스템")
        for (i in 0 until 4) {
            val left = r.left + i * tabW
            fill.color = if (i == chatTab) HudTokens.INK_SOFT else HudTokens.INK
            canvas.drawRect(left.toFloat(), r.top.toFloat(), (left + tabW).toFloat(), (r.top + tabH).toFloat(), fill)
            stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.65f)
            stroke.strokeWidth = tp(1f)
            canvas.drawRect(left.toFloat(), r.top.toFloat(), (left + tabW).toFloat(), (r.top + tabH).toFloat(), stroke)
            text(canvas, tabs[i], left + tabW / 2f, r.top + tabH * 0.72f, HudTokens.TYPE_CAPTION,
                if (i == chatTab) HudTokens.GOLD_LIGHT else HudTokens.MUTED, Paint.Align.CENTER)
        }
        val lineH = (HudTokens.TYPE_CAPTION * HudTokens.LINE_HEIGHT).toInt()
        var y = r.top + tabH + (lineH * s)
        for (line in TextClip.tail(formattedChat(state), 4)) {
            text(canvas, clipped(line, r.width - (HudTokens.SP_3 * s), HudTokens.TYPE_CAPTION, bold = false),
                r.left + (HudTokens.SP_3 * s), y, HudTokens.TYPE_CAPTION, HudTokens.PAPER)
            y += (lineH * s)
        }
        val hintTop = r.bottom - (32 * s)
        fill.color = HudTokens.INK
        canvas.drawRect(r.left.toFloat(), hintTop, r.right.toFloat(), r.bottom - tp(1f), fill)
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.45f)
        stroke.strokeWidth = tp(1f)
        canvas.drawLine(r.left.toFloat(), hintTop, r.right.toFloat(), hintTop, stroke)
        text(canvas, "채팅을 열려면 여기를 누르세요", r.left + (HudTokens.SP_3 * s), hintTop + (22 * s), HudTokens.TYPE_CAPTION, HudTokens.MUTED)
    }

    private var chatTab = 0

    // 매 프레임 리스트를 새로 만들지 않는다: 원본 목록 참조나 탭이 바뀔 때만 다시 계산한다.
    private var chatSource: List<ChatLine>? = null
    private var chatCacheTab = -1
    private var chatCache: List<String> = emptyList()

    private fun formattedChat(state: GameState): List<String> {
        if (chatSource === state.chat && chatCacheTab == chatTab) return chatCache
        val filtered = when (chatTab) {
            1 -> state.chat.filter { it.scope == ChatBroadcastMsg.SCOPE_LOCAL }
            2 -> state.chat.filter { it.scope == ChatBroadcastMsg.SCOPE_CHANNEL }
            3 -> state.chat.filter { it.scope == ChatBroadcastMsg.SCOPE_SYSTEM }
            else -> state.chat
        }
        chatCache = filtered.map { formatChat(it) }
        chatSource = state.chat
        chatCacheTab = chatTab
        return chatCache
    }

    private fun formatChat(line: ChatLine): String {
        val tag = when (line.scope) {
            ChatBroadcastMsg.SCOPE_CHANNEL -> "[채널]"
            ChatBroadcastMsg.SCOPE_SYSTEM -> "[시스템]"
            else -> "[월드]"
        }
        return if (line.from.isNotEmpty()) "$tag ${line.from}: ${line.text}" else "$tag ${line.text}"
    }

    fun selectChatTab(index: Int) {
        chatTab = index.coerceIn(0, 3)
    }

    // ---- 퀵슬롯 8칸(슬롯 125, 레어도 테두리)

    private fun drawQuickSlots(canvas: Canvas, input: InputState) {
        for (i in 0 until LayoutContract.QUICK_COUNT) {
            val r = geo.quickRects[i]
            val isPressed = pressed(input, HudTarget.QUICKSLOT, i)
            fill.color = buttonFill(isPressed, disabled = false, highlighted = false)
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
            stroke.color = HudTokens.RARITY[i % HudTokens.RARITY.size]
            stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), stroke)
            val icon = when (i) {
                0 -> sprites.itemSprite(0)
                1 -> sprites.itemSprite(1)
                2 -> sprites.itemSprite(2)
                3 -> sprites.itemSprite(3)
                else -> sprites.skillSprite(i - 4)
            }
            icon?.let { drawIconIn(canvas, it, r.inset(tp(6f).roundToInt(), tp(6f).roundToInt())) }
            text(canvas, "${i + 1}", r.left + (6 * geo.scale), r.top + (18 * geo.scale), HudTokens.TYPE_CAPTION, HudTokens.GOLD_LIGHT)
            val count = if (i == 2) "28" else if (i == 3) "18" else null
            if (count != null) {
                text(canvas, count, r.right - (6 * geo.scale), r.bottom - (6 * geo.scale), HudTokens.TYPE_CAPTION, HudTokens.WHITE, Paint.Align.RIGHT)
            }
        }
    }

    // ---- 경험치 바

    private fun drawExpBar(canvas: Canvas, state: GameState, me: m.redmoonm.client.game.SelfInfo) {
        val r = geo.expRect
        val s = geo.scale
        val ratio = ((me.exp % 1000) / 1000f).coerceIn(0f, 1f)
        gauge(canvas, r, ratio, HudTokens.EXP)
        text(canvas, "EXP ${formatNumber(me.exp.toLong())}", r.left + (HudTokens.SP_2 * s), r.bottom - (5 * s), HudTokens.TYPE_CAPTION, HudTokens.PAPER, shadow = true)
        text(canvas, "${(ratio * 100).toInt()}%", r.right - (HudTokens.SP_2 * s), r.bottom - (5 * s), HudTokens.TYPE_CAPTION, HudTokens.PAPER, Paint.Align.RIGHT, shadow = true)
    }

    // ---- 전투 버튼(원형 · 상태 4종)

    private fun drawActionButtons(canvas: Canvas, input: InputState) {
        val s = geo.scale
        val disabled = input.menuOpen
        for (i in 0 until 4) {
            val c = geo.skillCircles[i]
            val isPressed = pressed(input, HudTarget.SKILL, i)
            fill.color = buttonFill(isPressed, disabled, false)
            canvas.drawCircle(c.cx.toFloat(), c.cy.toFloat(), c.radius.toFloat(), fill)
            stroke.color = buttonEdge(isPressed, disabled, false)
            stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
            canvas.drawCircle(c.cx.toFloat(), c.cy.toFloat(), c.radius.toFloat(), stroke)
            val pad = tp(12f).roundToInt()
            sprites.skillSprite(i)?.let {
                drawIconIn(canvas, it, IntRect(c.cx - c.radius + pad, c.cy - c.radius + pad, c.cx + c.radius - pad, c.cy + c.radius - pad),
                    if (disabled) (255 * HudTokens.ALPHA_DISABLED).toInt() else 255)
            }
        }
        val a = geo.autoCircle
        val autoPressed = pressed(input, HudTarget.AUTO)
        fill.color = buttonFill(autoPressed, disabled, false)
        canvas.drawCircle(a.cx.toFloat(), a.cy.toFloat(), a.radius.toFloat(), fill)
        stroke.color = buttonEdge(autoPressed, disabled, false)
        stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
        canvas.drawCircle(a.cx.toFloat(), a.cy.toFloat(), a.radius.toFloat(), stroke)
        stroke.color = buttonText(disabled)
        val autoGlyph = (HudTokens.ICON_GRID * 2 * s).roundToInt()
        HudGlyphs.draw(canvas, HudGlyphs.AUTO_ARROW,
            IntRect(a.cx - autoGlyph / 2, a.cy - a.radius + tp(14f).roundToInt(),
                a.cx + autoGlyph / 2, a.cy - a.radius + tp(14f).roundToInt() + autoGlyph), stroke)
        text(canvas, "AUTO", a.cx.toFloat(), a.cy + a.radius * 0.60f, HudTokens.TYPE_BODY, buttonText(disabled), Paint.Align.CENTER, shadow = true)

        val at = geo.attackCircle
        val attackPressed = pressed(input, HudTarget.ATTACK) || input.attackPressed
        fill.color = buttonFill(attackPressed, disabled, false)
        canvas.drawCircle(at.cx.toFloat(), at.cy.toFloat(), at.radius.toFloat(), fill)
        stroke.color = buttonEdge(attackPressed, disabled, false)
        stroke.strokeWidth = tp(HudTokens.BORDER_OUTER * 2f)
        canvas.drawCircle(at.cx.toFloat(), at.cy.toFloat(), at.radius.toFloat(), stroke)
        stroke.color = buttonText(disabled)
        val glyph = (HudTokens.ICON_GRID * 4 * s).roundToInt()
        HudGlyphs.draw(canvas, HudGlyphs.SWORD,
            IntRect(at.cx - glyph / 2, at.cy - at.radius + tp(24f).roundToInt(),
                at.cx + glyph / 2, at.cy - at.radius + tp(24f).roundToInt() + glyph), stroke)
        text(canvas, "공격", at.cx.toFloat(), at.cy + at.radius * 0.72f, HudTokens.TYPE_BODY, buttonText(disabled), Paint.Align.CENTER, shadow = true)
    }

    // ---- 대상 카드

    private fun drawTargetCard(canvas: Canvas, state: GameState) {
        val targetId = state.targetId ?: return
        val entity = state.entity(targetId) ?: return
        val me = state.self ?: return
        val s = geo.scale
        val card = geo.targetCardRect
        panel(canvas, card)
        val distance = chebyshev(me.mover.toX, me.mover.toY, entity.mover.toX, entity.mover.toY)
        text(canvas, clipped("${entity.name} Lv.${entity.level}", card.width - (24 * s), HudTokens.TYPE_CAPTION),
            card.left + (HudTokens.SP_3 * s), card.top + (20 * s), HudTokens.TYPE_CAPTION, HudTokens.PAPER, shadow = true)
        text(canvas, "HP ${entity.hp}/${entity.maxHp} · ${distance}타일", card.right - (HudTokens.SP_3 * s), card.top + (20 * s), HudTokens.TYPE_CAPTION,
            if (distance <= ProtocolConstants.ATTACK_RANGE) HudTokens.DANGER else HudTokens.MUTED, Paint.Align.RIGHT)
        val barH = (12 * s).roundToInt()
        val barTop = card.bottom - (18 * s).roundToInt()
        val bar = IntRect(card.left + (HudTokens.SP_3 * s).roundToInt(), barTop, card.right - (HudTokens.SP_3 * s).roundToInt(), barTop + barH)
        gauge(canvas, bar, if (entity.maxHp > 0) entity.hp.toFloat() / entity.maxHp else 0f, HudTokens.HP)
    }

    // ---- 메뉴 트리거

    private fun drawMenuTrigger(canvas: Canvas, input: InputState) {
        val r = geo.menuTriggerRect
        val isPressed = pressed(input, HudTarget.MENU_TRIGGER)
        fill.color = buttonFill(isPressed, false, input.menuOpen)
        canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
        stroke.color = buttonEdge(isPressed, false, input.menuOpen)
        stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
        canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), stroke)
        stroke.color = buttonText(false, input.menuOpen)
        val glyph = (HudTokens.ICON_GRID * 2.5f * geo.scale).roundToInt()
        HudGlyphs.draw(canvas, if (input.menuOpen) HudGlyphs.CLOSE else HudGlyphs.MENU_LINES,
            IntRect(r.centerX - glyph / 2, r.centerY - glyph / 2, r.centerX + glyph / 2, r.centerY + glyph / 2), stroke)
    }

    // ---- 드롭다운(2열 × 3행)

    private val menuLabels = arrayOf("캐릭터", "가방", "스킬", "퀘스트", "길드", "더보기")
    private val menuGlyphs = intArrayOf(
        HudGlyphs.CHARACTER, HudGlyphs.BAG, HudGlyphs.SKILL,
        HudGlyphs.MENU_QUEST, HudGlyphs.MENU_GUILD, HudGlyphs.MORE,
    )

    private fun drawDropdown(canvas: Canvas, input: InputState) {
        val panelRect = geo.menuPanelRect
        val s = geo.scale
        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.INK, HudTokens.ALPHA_SHADOW)
        canvas.drawRect(panelRect.left + tp(6f), panelRect.top + tp(6f), panelRect.right + tp(6f), panelRect.bottom + tp(6f), fill)
        frost?.let { bmp ->
            canvas.save()
            canvas.clipRect(panelRect.left.toFloat(), panelRect.top.toFloat(), panelRect.right.toFloat(), panelRect.bottom.toFloat())
            softPaint.alpha = 235
            canvas.drawBitmap(bmp, null, RectF(panelRect.left.toFloat(), panelRect.top.toFloat(), panelRect.right.toFloat(), panelRect.bottom.toFloat()), softPaint)
            softPaint.alpha = 255
            canvas.restore()
        }
        panel(canvas, panelRect)

        for (i in 0 until LayoutContract.MENU_COUNT) {
            val cell = geo.menuCellRects[i]
            val isPressed = pressed(input, HudTarget.MENU_ITEM, i)
            if (isPressed) {
                fill.color = HudTokens.INK_SOFT
                canvas.drawRect(cell.left.toFloat(), cell.top.toFloat(), cell.right.toFloat(), cell.bottom.toFloat(), fill)
            }
            stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.5f)
            stroke.strokeWidth = tp(1f)
            if (i % LayoutContract.MENU_COLS != 0) {
                canvas.drawLine(cell.left.toFloat(), cell.top + tp(8f), cell.left.toFloat(), cell.bottom - tp(8f), stroke)
            }
            if (i >= LayoutContract.MENU_COLS) {
                canvas.drawLine(cell.left + tp(8f), cell.top.toFloat(), cell.right - tp(8f), cell.top.toFloat(), stroke)
            }
            stroke.color = if (isPressed) HudTokens.WHITE else HudTokens.PAPER
            val glyph = (HudTokens.ICON_GRID * 2 * s).roundToInt()
            HudGlyphs.draw(canvas, menuGlyphs[i],
                IntRect(cell.centerX - glyph / 2, cell.top + (HudTokens.SP_3 * s).roundToInt(),
                    cell.centerX + glyph / 2, cell.top + (HudTokens.SP_3 * s).roundToInt() + glyph), stroke)
            text(canvas, menuLabels[i], cell.centerX.toFloat(), cell.bottom - (HudTokens.SP_3 * s), HudTokens.TYPE_CAPTION, HudTokens.PAPER, Paint.Align.CENTER)
        }
    }

    // ---- 알림·상태줄

    private fun drawNotice(canvas: Canvas, state: GameState, nowMs: Long) {
        val notice = state.notice ?: return
        val age = nowMs - state.noticeAtMs
        if (age > 3000) return
        val alpha = if (age > 2200) ((3000 - age) / 800f * 255).toInt().coerceIn(0, 255) else 255
        val s = geo.scale
        val maxW = geo.safeWidth - (240 * s)
        textPaint.textSize = tp(HudTokens.TYPE_BODY.toFloat())
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = HudTokens.GOLD_LIGHT
        textPaint.alpha = alpha
        textPaint.setShadowLayer(tp(3f), 0f, tp(1f), HudTokens.INK)
        val value = clipped(notice, maxW, HudTokens.TYPE_BODY)
        val cx = geo.screenW / 2
        val cy = (geo.screenH * 0.30f).roundToInt()
        val w = textPaint.measureText(value) + tp(32f)
        fill.color = HudTokens.withAlpha(HudTokens.INK, 0.85f * alpha / 255f)
        canvas.drawRect(cx - w / 2f, cy - tp(28f), cx + w / 2f, cy + tp(8f), fill)
        canvas.drawText(value, cx.toFloat(), cy.toFloat(), textPaint)
        textPaint.clearShadowLayer()
        textPaint.alpha = 255
    }

    private var statusCache = ""
    private var statusCacheKey = Int.MIN_VALUE

    private fun drawStatusLine(canvas: Canvas, state: GameState, fps: Int, dropped: Int) {
        val s = geo.scale
        val me = state.self ?: return
        val key = fps * 1000 + dropped * 7 + me.mover.toX.toInt() + me.mover.toY.toInt() + state.pingMs.toInt()
        if (statusCacheKey != key) {
            statusCacheKey = key
            statusCache = buildString {
                append(fps).append("fps")
                if (dropped > 0) append(" · drop ").append(dropped)
                append(" · (").append(me.mover.toX.toInt()).append(", ").append(me.mover.toY.toInt()).append(")")
                if (state.pingMs >= 0) append(" · RTT ").append(state.pingMs).append("ms")
            }
        }
        text(canvas, clipped(statusCache, 420 * s, HudTokens.TYPE_CAPTION, bold = false),
            geo.safeLeft + (HudTokens.SP_2 * s), geo.screenH - insetShift() - (6 * s), HudTokens.TYPE_CAPTION, HudTokens.MUTED)
    }

    private fun insetShift(): Int = geo.screenH - geo.safeBottom

    private fun drawIdleHint(canvas: Canvas) {
        textPaint.textSize = tp(HudTokens.TYPE_BODY.toFloat())
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = HudTokens.PAPER
        textPaint.setShadowLayer(tp(3f), 0f, tp(1f), HudTokens.INK)
        canvas.drawText("RedmoonM · 접속 대기", geo.screenW / 2f, geo.screenH / 2f, textPaint)
        textPaint.clearShadowLayer()
    }

    // ------------------------------------------------------------------ 좌표 변환·선택

    /** 화면 좌표 → 월드 타일(빈 땅 탭 이동용). */
    fun screenToWorld(x: Float, y: Float, camX: Float, camY: Float): android.graphics.PointF {
        val wx = camX + (x - geo.screenW / 2f) / geo.tilePx
        val wy = camY + (y - geo.cameraAnchorY) / geo.tilePx
        return android.graphics.PointF(wx, wy)
    }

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

    private fun formatNumber(value: Long): String {
        val negative = value < 0
        val digits = abs(value).toString()
        val sb = StringBuilder(digits.length + digits.length / 3 + 1)
        if (negative) sb.append('-')
        for ((index, ch) in digits.withIndex()) {
            if (index > 0 && (digits.length - index) % 3 == 0) sb.append(',')
            sb.append(ch)
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ 드롭다운 뒤 배경 블러

    private fun buildFrost(state: GameState, fx: FxState, nowMs: Long, dtMs: Float) {
        val panelRect = geo.menuPanelRect
        val w = (panelRect.width / 4).coerceAtLeast(8)
        val h = (panelRect.height / 4).coerceAtLeast(8)
        val current = frost
        val bmp = if (current == null || current.width != w || current.height != h) {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { frost = it }
        } else {
            current
        }
        val offscreen = Canvas(bmp)
        offscreen.drawColor(HudTokens.INK)
        offscreen.save()
        offscreen.scale(w / panelRect.width.toFloat(), h / panelRect.height.toFloat())
        offscreen.translate(-panelRect.left.toFloat(), -panelRect.top.toFloat())
        // 월드만 다시 그린다(HUD 제외). 모션 상태는 진행하지 않는다.
        drawBackground(offscreen, 0f, 0f)
        drawWorldEntities(offscreen, state, InputState(), fx, nowMs, dtMs, advance = false)
        offscreen.restore()
        blur(bmp, 2, 2)
    }

    /** 작은 비트맵용 박스 블러(열 때 1회). */
    private fun blur(bmp: Bitmap, radius: Int, passes: Int) {
        val w = bmp.width
        val h = bmp.height
        val src = IntArray(w * h)
        bmp.getPixels(src, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(passes) {
            boxBlurH(src, tmp, w, h, radius)
            boxBlurV(tmp, src, w, h, radius)
        }
        bmp.setPixels(src, 0, w, 0, 0, w, h)
    }

    private fun boxBlurH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (y in 0 until h) {
            var sumA = 0; var sumR = 0; var sumG = 0; var sumB = 0
            val row = y * w
            for (i in -r..r) {
                val c = src[row + i.coerceIn(0, w - 1)]
                sumA += (c ushr 24) and 0xFF
                sumR += (c ushr 16) and 0xFF
                sumG += (c ushr 8) and 0xFF
                sumB += c and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((sumA / div) shl 24) or ((sumR / div) shl 16) or ((sumG / div) shl 8) or (sumB / div)
                val out = src[row + (x - r).coerceIn(0, w - 1)]
                val inn = src[row + (x + r + 1).coerceIn(0, w - 1)]
                sumA += ((inn ushr 24) and 0xFF) - ((out ushr 24) and 0xFF)
                sumR += ((inn ushr 16) and 0xFF) - ((out ushr 16) and 0xFF)
                sumG += ((inn ushr 8) and 0xFF) - ((out ushr 8) and 0xFF)
                sumB += (inn and 0xFF) - (out and 0xFF)
            }
        }
    }

    private fun boxBlurV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (x in 0 until w) {
            var sumA = 0; var sumR = 0; var sumG = 0; var sumB = 0
            for (i in -r..r) {
                val c = src[i.coerceIn(0, h - 1) * w + x]
                sumA += (c ushr 24) and 0xFF
                sumR += (c ushr 16) and 0xFF
                sumG += (c ushr 8) and 0xFF
                sumB += c and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((sumA / div) shl 24) or ((sumR / div) shl 16) or ((sumG / div) shl 8) or (sumB / div)
                val out = src[(y - r).coerceIn(0, h - 1) * w + x]
                val inn = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                sumA += ((inn ushr 24) and 0xFF) - ((out ushr 24) and 0xFF)
                sumR += ((inn ushr 16) and 0xFF) - ((out ushr 16) and 0xFF)
                sumG += ((inn ushr 8) and 0xFF) - ((out ushr 8) and 0xFF)
                sumB += (inn and 0xFF) - (out and 0xFF)
            }
        }
    }

    private fun createShadowBitmap(): Bitmap {
        val w = 128
        val h = 64
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint().apply {
            isAntiAlias = true
            shader = RadialGradient(
                w / 2f, h / 2f, w / 2f,
                intArrayOf(0x66000000, 0x33000000, 0x00000000),
                floatArrayOf(0f, 0.6f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawOval(RectF(0f, 0f, w.toFloat(), h.toFloat()), paint)
        return bmp
    }
}
