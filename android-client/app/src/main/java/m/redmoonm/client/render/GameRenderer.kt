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
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 인게임 Canvas 렌더러(2026-12-09 예링 자산 통합본).
 *
 * 레이어
 *  1. 지형: 32종 타일셋을 12×12 청크 비트맵으로 구워 그리고, 화면 밖은 컬링한다([TileSet]).
 *  2. 엔티티: 272프레임 모션(대기/이동/공격/피격, 4방향) + 발 그림자 + 이름표 + HP 바. y-sort.
 *  3. VFX: 6종 8자산을 가산 합성([VfxBank]). 스킬·타격·피격·버프에 붙는다.
 *  4. HUD: 9-slice 금테 패널·4상태 버튼·게이지·슬롯([UiArt]). 점유율 19.2%, 중앙 60% 침범 0%.
 *
 * 원칙
 *  - onDraw 에서 비트맵을 디코드하지 않는다(전부 1회 로드 캐시).
 *  - 매 프레임 객체를 만들지 않는다(사각형·패스·페인트·목록 재사용).
 *  - 스프라이트는 정수 배율 NEAREST, 글자는 정수 좌표.
 */
class GameRenderer(
    private val density: Float,
    private val sprites: SpriteBank,
    private val ui: UiArt,
    private val tiles: TileSet,
    private val motion: MotionBank,
    private val vfx: VfxBank,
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
    private val glyphPaint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.STROKE
        strokeWidth = 3f
        strokeCap = Paint.Cap.BUTT
        strokeJoin = Paint.Join.MITER
    }

    private val rect = RectF()
    private val path = Path()

    // ------------------------------------------------------------------ 상태(재사용)

    private class Rec {
        var x = Float.NaN
        var y = Float.NaN
        var vx = 0f
        var vy = 0f
        var lastTargetX = Float.NaN
        var lastTargetY = Float.NaN
        var lastHp = -1
        var dead = false
        val motion = MotionState()

        var spriteKey = Int.MIN_VALUE
        var sprite: Bitmap? = null
        var nameRaw = ""
        var nameMaxW = -1f
        var nameText = ""
        var hitFlashUntil = 0L
    }

    private val recs = HashMap<Int, Rec>()
    private val drawList = ArrayList<RenderEntity>(32)
    private val entityOrder = Comparator<RenderEntity> { a, b -> a.mover.toY.compareTo(b.mover.toY) }
    private val fxPool = Array(32) { ActiveFx() }
    private var lastAttackAtMs = 0L
    private var lastSkillAtMs = 0L
    private var lastSelfHitAtMs = 0L

    private var camX = Float.NaN
    private var camY = Float.NaN
    private var lastFrameMs = 0L

    private var frost: Bitmap? = null
    private var menuWasOpen = false

    companion object {
        /** 정본 아트 1픽셀 = 화면 2픽셀(1080p 기준). 720p 이하에서는 1배. */
        const val SPRITE_SCALE = 2

        /** 캐릭터 정본 캔버스(80×120)의 발 기준선. */
        const val FEET_LINE = 117f

        /** 채팅: 접힘 1줄 / 펼침 6줄(오버레이 300px 안). */
        const val CHAT_LINES_COLLAPSED = 1
        const val CHAT_LINES_EXPANDED = 6
        const val CHAT_HINT_EXPAND = "탭하여 대화 펼치기"
    }

    // ---- 배경 레이어(로그인 화면용 월드 프리뷰)
    private var idleCamX = 24f
    private var idleCamY = 18f

    /** 아이콘 변환용 재사용 사각형. */
    private val iconRect = RectF()

    private val quickIcons = arrayOfNulls<Bitmap>(LayoutContract.QUICK_COUNT)
    private val skillIcons = arrayOfNulls<Bitmap>(4)
    private var iconsReady = false

    var frameP50Ms = 0f
        private set
    var frameP99Ms = 0f
        private set
    var drawnEntities = 0
        private set

    private val shadowBitmap: Bitmap = createShadowBitmap()
    private val shadowRect = RectF()

    // ------------------------------------------------------------------ 뷰포트

    fun updateViewport(width: Int, height: Int, insetTop: Int, insetBottom: Int, insetLeft: Int, insetRight: Int) {
        val next = HudGeometry(width, height, density, insetLeft, insetTop, insetRight, insetBottom)
        if (next.screenW != geo.screenW || next.screenH != geo.screenH || next.insetTop != geo.insetTop ||
            next.insetBottom != geo.insetBottom || next.scale != geo.scale
        ) {
            frost = null
        }
        geo = next
    }

    fun currentGeometry(): HudGeometry = geo

    fun cameraX(): Float = if (camX.isNaN()) idleCamX else camX

    fun cameraY(): Float = if (camY.isNaN()) idleCamY else camY

    /** HUD 아이콘을 미리 읽는다(첫 프레임 끊김 방지). */
    fun preload() {
        if (iconsReady) return
        iconsReady = true
        for (i in 0 until LayoutContract.QUICK_COUNT) {
            quickIcons[i] = if (i < 4) sprites.itemSprite(i) else sprites.skillSprite(i - 4)
        }
        for (i in 0 until 4) skillIcons[i] = sprites.skillSprite(i)
    }

    private fun tp(v: Float): Float = max(1f, v * geo.scale)

    // ------------------------------------------------------------------ 프레임

    fun draw(
        canvas: Canvas,
        state: GameState,
        input: InputState,
        fx: FxState,
        nowMs: Long,
        fps: Int,
        dropped: Int,
        p50: Float = 0f,
        p99: Float = 0f,
    ) {
        frameP50Ms = p50
        frameP99Ms = p99
        val dtMs = if (lastFrameMs == 0L) 16f else (nowMs - lastFrameMs).toFloat().coerceIn(1f, 120f)
        lastFrameMs = nowMs
        canvas.drawColor(HudTokens.INK)

        val self = state.self
        if (self == null) {
            drawTerrainOnly(canvas)
            drawIdleHint(canvas)
            return
        }
        selfEntityId = self.entityId

        val tile = geo.tilePx
        val targetX = self.mover.x(nowMs)
        val targetY = self.mover.y(nowMs)
        val f = (dtMs / 16.67f).coerceIn(0.2f, 3f)
        if (camX.isNaN()) {
            camX = targetX; camY = targetY
        } else {
            camX += (targetX - camX) * 0.12f * f
            camY += (targetY - camY) * 0.12f * f
        }

        tiles.drawTerrain(canvas, self.mapId, camX, camY, tile, geo.screenW, geo.cameraAnchorY, geo.screenH)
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

    private fun drawTerrainOnly(canvas: Canvas) {
        tiles.drawTerrain(canvas, 1, idleCamX, idleCamY, geo.tilePx, geo.screenW, geo.cameraAnchorY, geo.screenH)
        // 살짝 어둡게 해 로그인 패널이 읽히게 한다.
        fill.shader = null
        fill.color = 0x66000000
        canvas.drawRect(0f, 0f, geo.screenW.toFloat(), geo.screenH.toFloat(), fill)
    }

    // ------------------------------------------------------------------ 엔티티

    private fun worldToScreenX(wx: Float): Float = geo.screenW / 2f + (wx - camX) * geo.tilePx

    private fun worldToScreenY(wy: Float): Float = geo.cameraAnchorY + (wy - camY) * geo.tilePx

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
        if (advance && lastSelfHp >= 0 && selfInfo.hp < lastSelfHp) {
            fx.selfHit(nowMs)
        }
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
                val f = (dtMs / 16.67f).coerceIn(0.2f, 3f)
                rec.vx = (rec.vx + (targetX - rec.x) * 0.18f * f) * (1f - 0.22f * f).coerceIn(0f, 0.9f)
                rec.vy = (rec.vy + (targetY - rec.y) * 0.18f * f) * (1f - 0.22f * f).coerceIn(0f, 0.9f)
                rec.x += rec.vx
                rec.y += rec.vy
                if (abs(targetX - rec.x) > 3f || abs(targetY - rec.y) > 3f) {
                    rec.x = targetX; rec.y = targetY; rec.vx = 0f; rec.vy = 0f
                }
            }

            val sx = worldToScreenX(rec.x)
            val sy = worldToScreenY(rec.y)

            val moving = if (isSelf && advance) {
                input.joystickActive && input.magnitude > InputState.DEAD_ZONE
            } else {
                speedTiles > 0.4f
            }
            if (advance) {
                if (isSelf) {
                    if (fx.attackAtMs > 0 && nowMs - fx.attackAtMs < MotionState.ATTACK_MS) {
                        rec.motion.startAttack(fx.attackAtMs)
                    }
                    rec.motion.update(dtMs, moving, input.joyX, input.joyY, max(speedTiles, if (moving) 5f else 0f), entity.hp, nowMs)
                } else {
                    rec.motion.update(dtMs, moving, vdx * 100f, vdy * 100f, speedTiles, entity.hp, nowMs)
                }
                // 피격 감지(HP 감소) → 피격 모션 + 스파크
                if (rec.lastHp >= 0 && entity.hp < rec.lastHp && !isSelf) {
                    rec.motion.startHit(nowMs)
                    spawnFx("hit_spark", nowMs, rec.x, rec.y, 90f, 1f)
                }
                rec.lastHp = entity.hp
            }
            if (isSelf) {
                selfScreenX = sx.roundToInt()
                selfScreenY = sy.roundToInt()
            }

            if (sx < -geo.tilePx * 3 || sy < -geo.tilePx * 5 ||
                sx > geo.screenW + geo.tilePx * 3 || sy > geo.screenH + geo.tilePx * 3
            ) {
                continue
            }

            drawEntity(canvas, entity, rec, sx, sy, isSelf, state.targetId == entity.id, nowMs)
        }
        drawnEntities = drawList.size

        if (advance && recs.size > 256) {
            val alive = HashSet<Int>(drawList.size * 2)
            for (entity in drawList) alive.add(entity.id)
            recs.keys.retainAll(alive)
        }

        drawVfx(canvas, fx, nowMs, selfScreenX.toFloat(), selfScreenY.toFloat())
    }

    private fun recFor(id: Int): Rec = recs.getOrPut(id) { Rec() }

    private fun shadowHeight(spriteHeight: Int): Float = max(tp(6f), spriteHeight * 0.16f)

    private fun drawEntity(
        canvas: Canvas,
        entity: RenderEntity,
        rec: Rec,
        sx: Float,
        sy: Float,
        isSelf: Boolean,
        isTarget: Boolean,
        nowMs: Long,
    ) {
        val tilePx = geo.tilePx
        val m = rec.motion

        val stateName = motionStateOf(m.motion)
        val elapsed = (nowMs - m.motionSinceMs).coerceAtLeast(0L)

        val sprScale = if (geo.scale >= 0.85f) SPRITE_SCALE else 1
        val bmp = frameBitmap(entity, m, stateName, elapsed, isSelf)

        val naturalH = bmp?.height ?: 120
        val naturalW = bmp?.width ?: 80
        val drawH = if (bmp != null) naturalH * sprScale else (120 * sprScale)
        val drawW = if (bmp != null) naturalW * sprScale else (80 * sprScale)

        val bounce = (m.bouncePx * geo.scale).roundToInt()
        val shake = (m.shakePx * geo.scale).roundToInt()
        val feetX = (sx + shake).roundToInt()
        val feetY = (sy + bounce).roundToInt()

        // ---- 그림자(발밑 타원)
        val shW = drawW * 0.9f * m.shadowScale
        val shH = shadowHeight(drawH) * m.shadowScale
        shadowRect.set(feetX - shW / 2f, feetY - shH * 0.35f, feetX + shW / 2f, feetY + shH * 0.65f)
        softPaint.alpha = (150 * m.alpha).toInt().coerceIn(0, 255)
        canvas.drawBitmap(shadowBitmap, null, shadowRect, softPaint)
        softPaint.alpha = 255

        if (isTarget) {
            stroke.color = HudTokens.withAlpha(HudTokens.DANGER, 0.9f)
            stroke.strokeWidth = tp(2f)
            rect.set(feetX - drawW * 0.38f, feetY - shH * 0.5f, feetX + drawW * 0.38f, feetY + shH * 0.5f)
            canvas.drawOval(rect, stroke)
        }

        if (bmp != null) {
            val left = feetX - drawW / 2
            val top = (feetY - FEET_LINE * sprScale).roundToInt()
            rect.set(left.toFloat(), top.toFloat(), (left + drawW).toFloat(), (top + drawH).toFloat())
            spritePaint.alpha = (255 * m.alpha).toInt().coerceIn(0, 255)
            canvas.drawBitmap(bmp, null, rect, spritePaint)
            spritePaint.alpha = 255
        } else {
            // 폴백: 기존 8방향 스프라이트(모션 프레임이 없을 때만)
            drawFallbackSprite(canvas, entity, m, feetX, feetY, isSelf)
        }

        // ---- 이름표
        val nameY = (feetY - drawH - tp(4f)).roundToInt().toFloat()
        drawNameplate(canvas, entity, rec, feetX.toFloat(), nameY, isSelf)

        // ---- 몬스터 HP 바
        if (entity.kind == 1 && entity.maxHp > 0 && entity.hp < entity.maxHp) {
            val barW = drawW * 0.7f
            val barH = tp(5f)
            val left = (feetX - barW / 2f).roundToInt().toFloat()
            val top = (nameY - tp(9f)).roundToInt().toFloat()
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.INK, 0.72f)
            rect.set(left, top, left + barW, top + barH)
            canvas.drawRect(rect, fill)
            fill.color = HudTokens.HP
            rect.set(left, top, left + barW * (entity.hp.toFloat() / entity.maxHp).coerceIn(0f, 1f), top + barH)
            canvas.drawRect(rect, fill)
            stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.7f)
            stroke.strokeWidth = 1f
            rect.set(left, top, left + barW, top + barH)
            canvas.drawRect(rect, stroke)
        }
    }

    private fun drawNameplate(canvas: Canvas, entity: RenderEntity, rec: Rec, x: Float, y: Float, isSelf: Boolean) {
        val nameColor = when {
            isSelf -> HudTokens.GOLD_LIGHT
            entity.kind == 1 -> HudTokens.DANGER
            entity.kind >= 2 -> HudTokens.GOLD_LIGHT
            else -> HudTokens.WHITE
        }
        val title = if (entity.kind == 1 || entity.kind >= 2) entity.name else "Lv.${entity.level} ${entity.name}"
        textPaint.textSize = tp(15f)
        textPaint.textAlign = Paint.Align.CENTER
        val maxNameW = geo.tilePx * 4f
        val nameText = cachedName(entity, title, maxNameW, rec)
        textPaint.color = HudTokens.withAlpha(HudTokens.INK, 0.9f)
        canvas.drawText(nameText, x + 1f, y + 1f, textPaint)
        textPaint.color = nameColor
        canvas.drawText(nameText, x, y, textPaint)
    }

    /** 모션 프레임이 있으면 그것, 없으면 기존 8방향 스프라이트. */
    private fun frameBitmap(entity: RenderEntity, m: MotionState, stateName: String, elapsed: Long, isSelf: Boolean): Bitmap? {
        val cls = if (isSelf) {
            selfClassIndex
        } else if (entity.kind == 0) {
            SpriteBank.classIndexOfJob(entity.id % 4)
        } else {
            -1
        }
        if (cls >= 0) {
            val dir = motionDirOf(m.direction)
            val idx = MotionClips.index(stateName, elapsed)
            val bmp = motion.frame(cls, stateName, dir, idx)
            if (bmp != null) return bmp
        }
        return null
    }

    private fun drawFallbackSprite(canvas: Canvas, entity: RenderEntity, m: MotionState, feetX: Int, feetY: Int, isSelf: Boolean) {
        val bmp = when {
            entity.kind == 1 -> sprites.monsterSprite(entity.id % 5)
            entity.kind >= 2 -> sprites.npcSprite(entity.id % 3)
            isSelf -> sprites.directionSprite(selfClassIndex, m.direction)
            else -> sprites.directionSprite(SpriteBank.classIndexOfJob(entity.id % 4), m.direction)
        }
        if (bmp == null) {
            fill.shader = null
            fill.color = if (entity.kind == 1) HudTokens.DANGER else HudTokens.MP
            canvas.drawCircle(feetX.toFloat(), feetY - 40f, 26f, fill)
            return
        }
        val sprScale = if (geo.scale >= 0.85f) SPRITE_SCALE else 1
        val w = bmp.width * sprScale
        val h = bmp.height * sprScale
        val left = feetX - w / 2
        val top = feetY - h
        rect.set(left.toFloat(), top.toFloat(), (left + w).toFloat(), (top + h).toFloat())
        spritePaint.alpha = (255 * m.alpha).toInt().coerceIn(0, 255)
        canvas.drawBitmap(bmp, null, rect, spritePaint)
        spritePaint.alpha = 255
    }

    private fun cachedName(entity: RenderEntity, title: String, maxW: Float, rec: Rec): String {
        if (rec.nameRaw == title && rec.nameMaxW == maxW) return rec.nameText
        rec.nameRaw = title
        rec.nameMaxW = maxW
        textPaint.textSize = tp(15f)
        rec.nameText = TextClip.ellipsize(title, maxW) { textPaint.measureText(it) }
        return rec.nameText
    }

    private var lastSelfHp = -1

    // ------------------------------------------------------------------ VFX

    private fun spawnFx(key: String, nowMs: Long, x: Float, y: Float, dirDeg: Float, scale: Float) {
        for (slot in fxPool) {
            if (!slot.active) {
                slot.spawn(key, nowMs, x, y, dirDeg, scale)
                return
            }
        }
        // 자리가 없으면 가장 오래된 것을 덮어쓴다.
        var oldest = fxPool[0]
        for (slot in fxPool) if (slot.startMs < oldest.startMs) oldest = slot
        oldest.spawn(key, nowMs, x, y, dirDeg, scale)
    }

    private fun drawVfx(canvas: Canvas, fx: FxState, nowMs: Long, selfX: Float, selfY: Float) {
        // ---- 새 이벤트 감지 → 스폰
        if (fx.attackAtMs != lastAttackAtMs) {
            lastAttackAtMs = fx.attackAtMs
            val self = recs[selfEntityId]
            spawnFx(SkillSet.attackVfx(selfClassIndex), nowMs, self?.x ?: camX, self?.y ?: camY, fx.attackAngleDeg, 1f)
        }
        if (fx.skillAtMs != lastSkillAtMs) {
            lastSkillAtMs = fx.skillAtMs
            val spec = SkillSet.of(selfClassIndex, fx.skillIndex)
            val self = recs[selfEntityId]
            spawnFx(spec.vfx, nowMs, self?.x ?: camX, self?.y ?: camY, fx.attackAngleDeg, 1f)
        }
        if (fx.selfHitAtMs != lastSelfHitAtMs) {
            lastSelfHitAtMs = fx.selfHitAtMs
            val self = recs[selfEntityId]
            spawnFx("hit_spark", nowMs, self?.x ?: camX, self?.y ?: camY, 90f, 1f)
        }

        // ---- 그리기(월드 좌표 → 화면)
        val pxScale = if (geo.scale >= 0.85f) SPRITE_SCALE.toFloat() else 1f
        for (slot in fxPool) {
            if (!slot.active) continue
            val elapsed = nowMs - slot.startMs
            var sx = worldToScreenX(slot.x)
            val sy = worldToScreenY(slot.y)
            // 근접 베기는 몸 위가 아니라 **공격 방향 옆**에서 터진다(앵커 hand).
            if (slot.key == "melee_slash") {
                val rad = Math.toRadians((90.0 - slot.dirDeg))
                sx += (cos(rad) * geo.tilePx * 0.55).toFloat()
            }
            val alive = vfx.draw(canvas, slot.key, elapsed, sx, sy, slot.dirDeg, pxScale * slot.scale)
            if (!alive) slot.active = false
        }

        // ---- 스킬 발동 화면 플래시(짧게)
        val flashElapsed = nowMs - fx.flashAtMs
        if (fx.flashAtMs > 0 && flashElapsed in 0..120) {
            val a = ((1f - flashElapsed / 120f) * 0.32f * 255).toInt().coerceIn(0, 255)
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.WHITE, a / 255f)
            canvas.drawRect(0f, 0f, geo.screenW.toFloat(), geo.screenH.toFloat(), fill)
        }
    }

    /** 내 엔티티 id(스폰 좌표 계산용). */
    private var selfEntityId = -1

    // ------------------------------------------------------------------ 플로팅 조이스틱

    private fun drawJoystick(canvas: Canvas, input: InputState) {
        if (!input.joystickActive || input.joyRadius <= 0f) return
        val cx = input.joyOriginX
        val cy = input.joyOriginY
        val r = input.joyRadius
        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.INK, 0.30f)
        canvas.drawCircle(cx, cy, r, fill)
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.75f)
        stroke.strokeWidth = tp(2f)
        canvas.drawCircle(cx, cy, r, stroke)
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.30f)
        stroke.strokeWidth = tp(1.5f)
        canvas.drawCircle(cx, cy, r * InputState.DEAD_ZONE, stroke)
        val knob = r * 0.34f
        val maxOffset = r - knob
        val kx = cx + input.joyX * maxOffset
        val ky = cy + input.joyY * maxOffset
        fill.color = HudTokens.withAlpha(if (input.running) HudTokens.GOLD_LIGHT else HudTokens.PAPER, 0.55f)
        canvas.drawCircle(kx, ky, knob, fill)
        stroke.color = HudTokens.GOLD_LIGHT
        stroke.strokeWidth = tp(2f)
        canvas.drawCircle(kx, ky, knob * 0.6f, stroke)
    }

    // ------------------------------------------------------------------ HUD

    private fun drawHud(canvas: Canvas, state: GameState, input: InputState, fx: FxState, nowMs: Long, fps: Int, dropped: Int) {
        val me = state.self ?: return
        selfEntityId = me.entityId
        drawProfile(canvas, state)
        drawMinimap(canvas, state)
        drawChat(canvas, state, input.chatExpanded)
        drawQuickSlots(canvas, input)
        drawExpBar(canvas, state, me)
        drawActionButtons(canvas, input)
        drawTargetCard(canvas, state)
        drawMenuTrigger(canvas, input)
        if (input.menuOpen) drawDropdown(canvas, input)
        drawNotice(canvas, state, nowMs)
        drawStatusLine(canvas, state, fps, dropped)
    }

    // ---- 공통: 패널·글자·게이지·버튼

    private fun panel(canvas: Canvas, r: IntRect, id: String = "panel-tooltip-inventory", alpha: Int = 255) {
        val bmp = ui.panel(id)
        if (bmp == null) {
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.PANEL, HudTokens.ALPHA_PANEL)
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
            stroke.color = HudTokens.PANEL_EDGE
            stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), stroke)
            return
        }
        val path = "ui/hud/panels/$id.png"
        val s = ui.nineSlice(path)
        rect.set(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
        NineSlice.draw(canvas, bmp, rect, s[0], s[1], s[2], s[3], alpha)
    }

    /** 글자 크기는 토큰 5단계만 쓴다. 그림자는 1px 오프셋 2회 그리기. */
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
        val px = x.roundToInt().toFloat()
        val py = y.roundToInt().toFloat()
        if (shadow) {
            paint.color = HudTokens.withAlpha(HudTokens.INK, 0.85f)
            canvas.drawText(value, px + 1f, py + 1f, paint)
        }
        paint.color = color
        canvas.drawText(value, px, py, paint)
    }

    private fun clipped(value: String, maxWidth: Float, size: Int, serif: Boolean = false, bold: Boolean = true): String {
        val paint = if (serif) serifPaint else if (bold) textPaint else bodyPaint
        paint.textSize = tp(size.toFloat())
        return TextClip.ellipsize(value, maxWidth) { paint.measureText(it) }
    }

    /** 게이지: 킷의 frame/fill 을 9-slice 로 그리고 채움은 X축 반복(BitmapShader). */
    private fun bar(canvas: Canvas, r: IntRect, ratio: Float, kind: String) {
        val frame = ui.barFrame(kind)
        val fillBmp = ui.barFill(kind)
        if (frame == null || fillBmp == null) {
            fill.shader = null
            fill.color = HudTokens.INK_SOFT
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
            fill.color = when (kind) {
                "hp" -> HudTokens.HP
                "mp" -> HudTokens.MP
                else -> HudTokens.EXP
            }
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.left + r.width * ratio.coerceIn(0f, 1f), r.bottom.toFloat(), fill)
            return
        }
        val inset = tp(3f)
        val innerTop = r.top + inset
        val innerH = (r.bottom - inset) - innerTop
        val w = (r.width - inset * 2) * ratio.coerceIn(0f, 1f)
        if (w > 0f) {
            val shader = BitmapShaderCache.of(fillBmp, innerH / fillBmp.height)
            fill.shader = shader
            rect.set(r.left + inset, innerTop, r.left + inset + w, innerTop + innerH)
            canvas.drawRect(rect, fill)
            fill.shader = null
        }
        val s = ui.nineSlice("ui/hud/widgets/bars/frame-$kind.png")
        rect.set(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
        NineSlice.draw(canvas, frame, rect, s[0], s[1], s[2], s[3])
    }

    /** 픽셀아트 아이콘은 정수 배율로만 그린다(슬롯 120 → 1배). */
    private fun drawIconIn(canvas: Canvas, bmp: Bitmap, box: IntRect, alpha: Int = 255) {
        val scale = if (box.width >= bmp.width * 2 && box.height >= bmp.height * 2) 2 else 1
        val w = bmp.width * scale
        val h = bmp.height * scale
        val left = box.centerX - w / 2
        val top = box.centerY - h / 2
        iconRect.set(left.toFloat(), top.toFloat(), (left + w).toFloat(), (top + h).toFloat())
        spritePaint.alpha = alpha
        canvas.drawBitmap(bmp, null, iconRect, spritePaint)
        spritePaint.alpha = 255
    }

    // ---- 프로필

    private fun drawProfile(canvas: Canvas, state: GameState) {
        val me = state.self ?: return
        val r = geo.profileRect
        panel(canvas, r, "panel-minimap-stat")
        val s = geo.scale
        val pad = (HudTokens.PANEL_PADDING * s).roundToInt()

        val badge = IntRect(r.left + pad, r.top + pad, r.left + pad + (56 * s).roundToInt(), r.top + pad + (56 * s).roundToInt())
        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.INK, 0.92f)
        canvas.drawRect(badge.left.toFloat(), badge.top.toFloat(), badge.right.toFloat(), badge.bottom.toFloat(), fill)
        stroke.color = HudTokens.PANEL_EDGE
        stroke.strokeWidth = tp(2f)
        canvas.drawRect(badge.left.toFloat(), badge.top.toFloat(), badge.right.toFloat(), badge.bottom.toFloat(), stroke)
        stroke.color = HudTokens.GOLD_LIGHT
        stroke.strokeWidth = tp(1f)
        canvas.drawRect(badge.left + 3f, badge.top + 3f, badge.right - 3f, badge.bottom - 3f, stroke)
        text(canvas, me.level.toString(), badge.centerX.toFloat(), badge.centerY + tp(11f), HudTokens.TYPE_SUBTITLE, HudTokens.GOLD_LIGHT, Paint.Align.CENTER, serif = true, shadow = true)
        text(canvas, "LV", badge.centerX.toFloat(), badge.bottom - tp(4f), HudTokens.TYPE_CAPTION, HudTokens.MUTED, Paint.Align.CENTER)

        val contentLeft = badge.right + (HudTokens.SP_2 * s).roundToInt()
        val contentRight = r.right - pad
        val nameW = contentRight - contentLeft - (70 * s)
        text(
            canvas,
            clipped(me.name.ifBlank { "모험가" }, nameW, HudTokens.TYPE_BODY, serif = true),
            contentLeft.toFloat(), r.top + pad + (18 * s), HudTokens.TYPE_BODY, HudTokens.PAPER, serif = true, shadow = true,
        )
        text(canvas, formatNumber(me.gold) + " G", contentRight.toFloat(), r.top + pad + (18 * s), HudTokens.TYPE_CAPTION, HudTokens.GOLD_LIGHT, Paint.Align.RIGHT, shadow = true)

        val barW = contentRight - contentLeft
        val barH = (16 * s).roundToInt()
        val hpTop = r.top + pad + (24 * s).roundToInt()
        val hpBar = IntRect(contentLeft, hpTop, contentLeft + barW, hpTop + barH)
        bar(canvas, hpBar, me.hp.toFloat() / me.maxHp.coerceAtLeast(1), "hp")
        text(canvas, "${formatNumber(me.hp.toLong())} / ${formatNumber(me.maxHp.toLong())}",
            hpBar.centerX.toFloat(), hpBar.centerY + tp(5f), HudTokens.TYPE_CAPTION, HudTokens.WHITE, Paint.Align.CENTER, shadow = true)

        val mpTop = hpBar.bottom + (4 * s).roundToInt()
        val mpBar = IntRect(contentLeft, mpTop, contentLeft + barW, mpTop + barH)
        bar(canvas, mpBar, me.mp.toFloat() / me.maxMp.coerceAtLeast(1), "mp")
        text(canvas, "MP ${formatNumber(me.mp.toLong())} / ${formatNumber(me.maxMp.toLong())}",
            mpBar.centerX.toFloat(), mpBar.centerY + tp(5f), HudTokens.TYPE_CAPTION, HudTokens.WHITE, Paint.Align.CENTER, shadow = true)

        val info = "CH${me.channel} · ${me.onlineInChannel}명 · (${me.mover.toX.toInt()}, ${me.mover.toY.toInt()})"
        text(canvas, clipped(info, barW.toFloat(), HudTokens.TYPE_CAPTION, bold = false),
            contentLeft.toFloat(), (r.bottom - (4 * s)).toFloat(), HudTokens.TYPE_CAPTION, HudTokens.MUTED)
    }

    // ---- 미니맵 + 임무 통합 패널

    private fun drawMinimap(canvas: Canvas, state: GameState) {
        val r = geo.minimapRect
        panel(canvas, r, "panel-minimap-stat")
        val s = geo.scale
        val me = state.self
        text(canvas, WorldMap.name(me?.mapId ?: 1), r.centerX.toFloat(), r.top + (26 * s), HudTokens.TYPE_BODY, HudTokens.PAPER, Paint.Align.CENTER, serif = true, shadow = true)

        val cx = r.centerX
        val cy = r.top + (132 * s).roundToInt()
        val radius = (86 * s).roundToInt()
        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.INK, 0.45f)
        canvas.drawCircle(cx.toFloat(), cy.toFloat(), radius.toFloat(), fill)
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.85f)
        stroke.strokeWidth = tp(2f)
        canvas.drawCircle(cx.toFloat(), cy.toFloat(), radius.toFloat(), stroke)
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.30f)
        stroke.strokeWidth = tp(1f)
        canvas.drawCircle(cx.toFloat(), cy.toFloat(), radius * 0.66f, stroke)
        canvas.drawCircle(cx.toFloat(), cy.toFloat(), radius * 0.33f, stroke)
        path.reset()
        path.moveTo(cx - radius.toFloat(), cy.toFloat()); path.lineTo(cx + radius.toFloat(), cy.toFloat())
        path.moveTo(cx.toFloat(), cy - radius.toFloat()); path.lineTo(cx.toFloat(), cy + radius.toFloat())
        canvas.drawPath(path, stroke)

        if (me != null) {
            val now = System.currentTimeMillis()
            val originX = me.mover.x(now)
            val originY = me.mover.y(now)
            for (entity in state.entities) {
                if (entity.id == me.entityId) continue
                val dx = (entity.mover.toX - originX) * (radius / 9f)
                val dy = (entity.mover.toY - originY) * (radius / 9f)
                if (hypot(dx, dy) > radius * 0.9f) continue
                fill.color = if (entity.kind == 1) HudTokens.DANGER else HudTokens.MP
                canvas.drawCircle(cx + dx, cy + dy, tp(3.5f), fill)
            }
            path.reset()
            path.moveTo(cx.toFloat(), cy - tp(7f))
            path.lineTo(cx + tp(6f), cy + tp(6f))
            path.lineTo(cx - tp(6f), cy + tp(6f))
            path.close()
            fill.color = HudTokens.GOLD_LIGHT
            canvas.drawPath(path, fill)
        }

        // 구분선 + 임무/지역 2줄(별도 퀘스트 패널을 통합해 면적을 줄였다)
        val divY = r.top + (232 * s).roundToInt()
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.55f)
        stroke.strokeWidth = tp(1f)
        canvas.drawLine((r.left + 12 * s).toFloat(), divY.toFloat(), (r.right - 12 * s).toFloat(), divY.toFloat(), stroke)
        text(canvas, WorldMap.subName(me?.mapId ?: 1), r.left + (12 * s), r.top + (252 * s), HudTokens.TYPE_CAPTION, HudTokens.MUTED)
        val monsters = state.entities.count { it.kind == 1 }
        text(canvas, if (monsters > 0) "주변 몬스터 ${monsters}마리" else "주변 몬스터 없음",
            r.left + (12 * s), r.top + (272 * s), HudTokens.TYPE_CAPTION,
            if (monsters > 0) HudTokens.PAPER else HudTokens.MUTED)
    }

    // ---- 채팅 1줄 요약 바 / 펼침 오버레이

    private var chatTab = 0

    private var chatSource: List<ChatLine>? = null
    private var chatCacheTab = -1
    private var chatCache: List<String> = emptyList()

    private fun drawChat(canvas: Canvas, state: GameState, expanded: Boolean) {
        if (expanded) {
            drawChatOverlay(canvas, state)
            return
        }
        val r = geo.chatRect
        panel(canvas, r, "panel-tooltip-inventory")
        val s = geo.scale
        val line = TextClip.tail(formattedChat(state), 1).firstOrNull() ?: "대화가 없습니다 · 탭하여 열기"
        text(canvas, clipped(line, r.width - (24 * s), HudTokens.TYPE_CAPTION, bold = false),
            r.left + (14 * s), r.centerY + tp(6f), HudTokens.TYPE_CAPTION, HudTokens.PAPER, shadow = true)
        text(canvas, "≡", r.right - (16 * s), r.centerY + tp(6f), HudTokens.TYPE_BODY, HudTokens.GOLD_LIGHT, Paint.Align.RIGHT)
    }

    private fun drawChatOverlay(canvas: Canvas, state: GameState) {
        val r = geo.chatOverlayRect
        panel(canvas, r, "panel-main-chat")
        val s = geo.scale
        val tabH = (36 * s).roundToInt()
        val tabW = r.width / 4
        val tabs = arrayOf("전체", "월드", "채널", "시스템")
        for (i in 0 until 4) {
            val left = r.left + i * tabW
            text(canvas, tabs[i], left + tabW / 2f, r.top + tabH * 0.74f, HudTokens.TYPE_CAPTION,
                if (i == chatTab) HudTokens.GOLD_LIGHT else HudTokens.MUTED, Paint.Align.CENTER)
        }
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.6f)
        stroke.strokeWidth = tp(1f)
        canvas.drawLine(r.left.toFloat(), (r.top + tabH).toFloat(), r.right.toFloat(), (r.top + tabH).toFloat(), stroke)

        val lineH = (20 * s)
        var y = r.top + tabH + (22 * s)
        for (line in TextClip.tail(formattedChat(state), CHAT_LINES_EXPANDED)) {
            text(canvas, clipped(line, r.width - (28 * s), HudTokens.TYPE_CAPTION, bold = false),
                r.left + (14 * s), y, HudTokens.TYPE_CAPTION, HudTokens.PAPER)
            y += lineH
        }
        text(canvas, "한 번 더 탭하면 입력창이 열립니다", r.left + (14 * s), (r.bottom - (8 * s)),
            HudTokens.TYPE_CAPTION, HudTokens.MUTED)
    }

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

    private fun quickIcon(index: Int): Bitmap? {
        quickIcons[index]?.let { return it }
        val bmp = if (index < 4) sprites.itemSprite(index) else sprites.skillSprite(index - 4)
        quickIcons[index] = bmp
        return bmp
    }

    private fun actionIcon(index: Int): Bitmap? {
        skillIcons[index]?.let { return it }
        val bmp = sprites.skillSprite((selfClassIndex * 4 + index) % 12)
        skillIcons[index] = bmp
        return bmp
    }

    // ---- 퀵슬롯 8칸

    private fun drawQuickSlots(canvas: Canvas, input: InputState) {
        for (i in 0 until LayoutContract.QUICK_COUNT) {
            val r = geo.quickRects[i]
            val isPressed = pressed(input, HudTarget.QUICKSLOT, i)
            val slot = ui.slot(if (isPressed) "selected" else if (i < 4) "equipped" else "empty")
            if (slot != null) {
                rect.set(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
                canvas.drawBitmap(slot, null, rect, spritePaint)
            } else {
                fill.color = HudTokens.INK
                canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
            }
            quickIcon(i)?.let { drawIconIn(canvas, it, r.inset(px(8), px(8))) }
            text(canvas, "${i + 1}", r.left + (6 * geo.scale), r.top + (16 * geo.scale), HudTokens.TYPE_CAPTION, HudTokens.GOLD_LIGHT, shadow = true)
            val count = if (i == 2) "28" else if (i == 3) "18" else null
            if (count != null) {
                text(canvas, count, r.right - (6 * geo.scale), r.bottom - (5 * geo.scale), HudTokens.TYPE_CAPTION, HudTokens.WHITE, Paint.Align.RIGHT, shadow = true)
            }
        }
    }

    private fun px(v: Int): Int = (v * geo.scale).roundToInt()

    private fun pressed(input: InputState, target: HudTarget, index: Int = 0): Boolean =
        input.pressedTarget == target && input.pressedIndex == index

    // ---- 경험치 바

    private fun drawExpBar(canvas: Canvas, state: GameState, me: m.redmoonm.client.game.SelfInfo) {
        val r = geo.expRect
        val ratio = ((me.exp % 1000) / 1000f).coerceIn(0f, 1f)
        bar(canvas, r, ratio, "exp")
        val label = geo.expLabelRect
        val pct100 = (ratio * 10000).roundToInt()
        text(canvas, "EXP ${pct100 / 100}.${(pct100 % 100).toString().padStart(2, '0')}%",
            label.right.toFloat(), label.bottom.toFloat(), HudTokens.TYPE_CAPTION, HudTokens.PAPER, Paint.Align.RIGHT, shadow = true)
    }

    // ---- 전투 버튼(원형)

    private fun drawActionButtons(canvas: Canvas, input: InputState) {
        val disabled = input.menuOpen
        for (i in 0 until 4) {
            val c = geo.skillCircles[i]
            val isPressed = pressed(input, HudTarget.SKILL, i)
            drawRoundButton(canvas, c, isPressed, disabled, HudTokens.PANEL_EDGE)
            val inset = px(12)
            val box = IntRect(c.cx - c.radius + inset, c.cy - c.radius + inset, c.cx + c.radius - inset, c.cy + c.radius - inset)
            actionIcon(i)?.let { drawIconIn(canvas, it, box, if (disabled) (255 * HudTokens.ALPHA_DISABLED).toInt() else 255) }
        }
        val a = geo.autoCircle
        drawRoundButton(canvas, a, pressed(input, HudTarget.AUTO), disabled, HudTokens.MUTED)
        text(canvas, "AUTO", a.cx.toFloat(), a.cy + a.radius * 0.30f, HudTokens.TYPE_CAPTION, HudTokens.PAPER, Paint.Align.CENTER, shadow = true)
        glyphPaint.strokeWidth = tp(3f)
        glyphPaint.color = HudTokens.GOLD_LIGHT
        drawRefreshGlyph(canvas, a.cx.toFloat(), a.cy - a.radius * 0.28f, a.radius * 0.28f)

        val at = geo.attackCircle
        val attackPressed = pressed(input, HudTarget.ATTACK) || input.attackPressed
        drawRoundButton(canvas, at, attackPressed, disabled, HudTokens.DANGER)
        val glyph = (HudTokens.ICON_GRID * 3.2f * geo.scale).roundToInt()
        stroke.color = HudTokens.withAlpha(HudTokens.PAPER, 0.95f)
        stroke.strokeWidth = tp(3f)
        HudGlyphs.draw(canvas, HudGlyphs.SWORD,
            IntRect(at.cx - glyph / 2, at.cy - at.radius + px(30), at.cx + glyph / 2, at.cy - at.radius + px(30) + glyph), stroke)
        text(canvas, "공격", at.cx.toFloat(), at.cy + at.radius * 0.48f, HudTokens.TYPE_BODY, HudTokens.PAPER, Paint.Align.CENTER, shadow = true)
    }

    /** 원형 버튼: 안쪽 어두운 바탕 + 3단 금테(외곽 2 + 하이라이트 1) + 눌림/비활성 상태. */
    private fun drawRoundButton(canvas: Canvas, c: IntCircle, pressed: Boolean, disabled: Boolean, edge: Int) {
        fill.shader = null
        val base = when {
            disabled -> HudTokens.withAlpha(HudTokens.INK, 0.55f)
            pressed -> HudTokens.withAlpha(HudTokens.INK_SOFT, 0.95f)
            else -> HudTokens.withAlpha(HudTokens.PANEL, 0.82f)
        }
        fill.color = base
        canvas.drawCircle(c.cx.toFloat(), c.cy.toFloat(), c.radius.toFloat(), fill)
        // 세로 그라디언트(위가 밝고 아래가 어두움) — 금테가 배경과 분리되게 한다.
        fill.shader = LinearGradient(
            c.cx.toFloat(), (c.cy - c.radius).toFloat(), c.cx.toFloat(), (c.cy + c.radius).toFloat(),
            intArrayOf(0x33FFFFFF, 0x00000000, 0x33000000), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(c.cx.toFloat(), c.cy.toFloat(), c.radius.toFloat(), fill)
        fill.shader = null
        stroke.color = if (disabled) HudTokens.withAlpha(HudTokens.MUTED, 0.6f) else edge
        stroke.strokeWidth = tp(3f)
        canvas.drawCircle(c.cx.toFloat(), c.cy.toFloat(), c.radius.toFloat(), stroke)
        stroke.color = HudTokens.withAlpha(HudTokens.GOLD_LIGHT, if (pressed) 1f else 0.85f)
        stroke.strokeWidth = tp(1.5f)
        canvas.drawCircle(c.cx.toFloat(), c.cy.toFloat(), c.radius - tp(4f), stroke)
    }

    private fun drawRefreshGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        rect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(rect, 40f, 280f, false, glyphPaint)
        path.reset()
        path.moveTo(cx + r * 0.75f, cy - r * 0.95f)
        path.lineTo(cx + r * 1.15f, cy - r * 0.35f)
        path.lineTo(cx + r * 0.45f, cy - r * 0.30f)
        path.close()
        glyphPaint.style = Paint.Style.FILL
        canvas.drawPath(path, glyphPaint)
        glyphPaint.style = Paint.Style.STROKE
    }

    // ---- 대상 카드

    private fun drawTargetCard(canvas: Canvas, state: GameState) {
        val targetId = state.targetId ?: return
        val entity = state.entity(targetId) ?: return
        val me = state.self ?: return
        val s = geo.scale
        val card = geo.targetCardRect
        panel(canvas, card, "panel-alert-combat")
        val distance = chebyshev(me.mover.toX, me.mover.toY, entity.mover.toX, entity.mover.toY)
        text(canvas, clipped("${entity.name} Lv.${entity.level}", card.width - (170 * s), HudTokens.TYPE_CAPTION),
            card.left + (14 * s), card.top + (20 * s), HudTokens.TYPE_CAPTION, HudTokens.PAPER, shadow = true)
        text(canvas, "HP ${entity.hp}/${entity.maxHp} · ${distance}타일", card.right - (14 * s), card.top + (20 * s), HudTokens.TYPE_CAPTION,
            if (distance <= ProtocolConstants.ATTACK_RANGE) HudTokens.DANGER else HudTokens.MUTED, Paint.Align.RIGHT, shadow = true)
        val barH = (8 * s).roundToInt()
        val barTop = card.bottom - (16 * s).roundToInt()
        val b = IntRect(card.left + (14 * s).roundToInt(), barTop, card.right - (14 * s).roundToInt(), barTop + barH)
        bar(canvas, b, if (entity.maxHp > 0) entity.hp.toFloat() / entity.maxHp else 0f, "hp")
    }

    // ---- 메뉴 트리거(킷의 secondary 버튼 4상태 사용)

    private fun drawMenuTrigger(canvas: Canvas, input: InputState) {
        val r = geo.menuTriggerRect
        val pressed = pressed(input, HudTarget.MENU_TRIGGER)
        val state = when {
            input.menuOpen -> "highlight"
            pressed -> "pressed"
            else -> "normal"
        }
        val bmp = ui.button("secondary", state)
        if (bmp != null) {
            val s = ui.nineSlice(ui.buttonFile("secondary", state))
            rect.set(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
            NineSlice.draw(canvas, bmp, rect, s[0], s[1], s[2], s[3])
        } else {
            fill.color = HudTokens.INK
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
        }
        val ink = if (state == "highlight") HudTokens.INK else HudTokens.PAPER
        stroke.color = ink
        stroke.strokeWidth = tp(3f)
        val g = (HudTokens.ICON_GRID * 1.6f * geo.scale).roundToInt()
        HudGlyphs.draw(canvas, if (input.menuOpen) HudGlyphs.CLOSE else HudGlyphs.MENU_LINES,
            IntRect(r.centerX - g / 2, r.centerY - g / 2, r.centerX + g / 2, r.centerY + g / 2), stroke)
    }

    // ---- 드롭다운(4열 × 3행, 12항목 · 킷의 primary 버튼 4상태)

    private val menuLabels = arrayOf(
        "캐릭터", "가방", "스킬", "퀘스트",
        "길드", "지도", "파티", "우편",
        "거래", "상점", "도감", "더보기",
    )
    private val menuGlyphs = intArrayOf(
        HudGlyphs.CHARACTER, HudGlyphs.BAG, HudGlyphs.SKILL, HudGlyphs.MENU_QUEST,
        HudGlyphs.MENU_GUILD, HudGlyphs.MAP, HudGlyphs.PARTY, HudGlyphs.MAIL,
        HudGlyphs.TRADE, HudGlyphs.SHOP, HudGlyphs.BOOK, HudGlyphs.MORE,
    )

    private fun drawDropdown(canvas: Canvas, input: InputState) {
        val panelRect = geo.menuPanelRect
        val s = geo.scale
        frost?.let { bmp ->
            canvas.save()
            canvas.clipRect(panelRect.left.toFloat(), panelRect.top.toFloat(), panelRect.right.toFloat(), panelRect.bottom.toFloat())
            softPaint.alpha = 235
            canvas.drawBitmap(bmp, null, RectF(panelRect.left.toFloat(), panelRect.top.toFloat(), panelRect.right.toFloat(), panelRect.bottom.toFloat()), softPaint)
            softPaint.alpha = 255
            canvas.restore()
        }
        panel(canvas, panelRect, "panel-tooltip-inventory", 246)

        for (i in 0 until LayoutContract.MENU_COUNT) {
            val cell = geo.menuCellRects[i]
            val isPressed = pressed(input, HudTarget.MENU_ITEM, i)
            val state = if (isPressed) "pressed" else "normal"
            val bmp = ui.button("primary", state)
            if (bmp != null) {
                val sl = ui.nineSlice(ui.buttonFile("primary", state))
                rect.set(cell.left.toFloat(), cell.top.toFloat(), cell.right.toFloat(), cell.bottom.toFloat())
                NineSlice.draw(canvas, bmp, rect, sl[0], sl[1], sl[2], sl[3], 250)
            }
            stroke.color = if (isPressed) HudTokens.WHITE else HudTokens.PAPER
            val glyph = (HudTokens.ICON_GRID * 1.4f * s).roundToInt()
            HudGlyphs.draw(canvas, menuGlyphs[i],
                IntRect(cell.centerX - glyph / 2, cell.top + (18 * s).roundToInt(),
                    cell.centerX + glyph / 2, cell.top + (18 * s).roundToInt() + glyph), stroke)
            text(canvas, menuLabels[i], cell.centerX.toFloat(), cell.bottom - (18 * s), HudTokens.TYPE_CAPTION, HudTokens.PAPER, Paint.Align.CENTER, shadow = true)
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
        val value = clipped(notice, maxW, HudTokens.TYPE_BODY)
        val w = textPaint.measureText(value) + tp(40f)
        val cx = geo.screenW / 2
        val cy = (geo.screenH * 0.30f).roundToInt()
        drawNoticePanel(canvas, cx, cy, w, alpha)
        textPaint.color = HudTokens.GOLD_LIGHT
        textPaint.alpha = alpha
        canvas.drawText(value, cx.toFloat(), cy.toFloat(), textPaint)
        textPaint.alpha = 255
    }

    private fun drawNoticePanel(canvas: Canvas, cx: Int, cy: Int, w: Float, alpha: Int) {
        val banner = ui.panel("panel-alert-combat")
        val top = cy - tp(28f)
        val bottom = cy + tp(10f)
        if (banner != null) {
            val r = IntRect((cx - w / 2f).roundToInt(), top.roundToInt(), (cx + w / 2f).roundToInt(), bottom.roundToInt())
            panel(canvas, r, "panel-alert-combat", alpha)
        } else {
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.INK, 0.85f * alpha / 255f)
            canvas.drawRect(cx - w / 2f, top, cx + w / 2f, bottom, fill)
        }
    }

    private var statusCache = ""
    private var statusCacheKey = Int.MIN_VALUE

    private fun drawStatusLine(canvas: Canvas, state: GameState, fps: Int, dropped: Int) {
        val s = geo.scale
        val me = state.self ?: return
        val key = fps * 1000 + dropped * 7 + me.mover.toX.toInt() + me.mover.toY.toInt() + state.pingMs.toInt() +
            (frameP50Ms * 10).roundToInt() * 31 + (frameP99Ms * 10).roundToInt() * 1031
        if (statusCacheKey != key) {
            statusCacheKey = key
            statusCache = buildString {
                append(fps).append("fps")
                if (frameP50Ms > 0f) append(" · p50 ").append((frameP50Ms * 10).roundToInt() / 10f).append("ms")
                if (frameP99Ms > 0f) append(" · p99 ").append((frameP99Ms * 10).roundToInt() / 10f).append("ms")
                if (dropped > 0) append(" · drop ").append(dropped)
                append(" · (").append(me.mover.toX.toInt()).append(", ").append(me.mover.toY.toInt()).append(")")
                if (state.pingMs >= 0) append(" · RTT ").append(state.pingMs).append("ms")
            }
        }
        // 상태줄은 퀵슬롯 아래 빈 띠에 둔다(채팅 바·EXP 를 가리지 않는다).
        text(canvas, clipped(statusCache, 420 * s, HudTokens.TYPE_CAPTION, bold = false),
            geo.quickslotRect.left.toFloat(), geo.screenH - insetShift() - (4 * s), HudTokens.TYPE_CAPTION, HudTokens.MUTED)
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
        val me = state.self
        if (me != null) {
            tiles.drawTerrain(offscreen, me.mapId, camX, camY, geo.tilePx, geo.screenW, geo.cameraAnchorY, geo.screenH)
        }
        drawWorldEntities(offscreen, state, InputState(), fx, nowMs, dtMs, advance = false)
        offscreen.restore()
        blur(bmp, 2, 2)
    }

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

/** 채움 비트맵을 화면 높이에 맞춰 X축 반복하는 셰이더 캐시. */
object BitmapShaderCache {
    private var lastBmp: Bitmap? = null
    private var lastScale = -1f
    private var shader: android.graphics.BitmapShader? = null

    fun of(bmp: Bitmap, scale: Float): android.graphics.BitmapShader {
        if (bmp === lastBmp && kotlin.math.abs(scale - lastScale) < 0.01f) return shader!!
        val s = android.graphics.BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.CLAMP)
        val m = android.graphics.Matrix()
        m.setScale(scale.coerceAtLeast(0.5f), scale.coerceAtLeast(0.5f))
        s.setLocalMatrix(m)
        lastBmp = bmp
        lastScale = scale
        shader = s
        return s
    }
}
