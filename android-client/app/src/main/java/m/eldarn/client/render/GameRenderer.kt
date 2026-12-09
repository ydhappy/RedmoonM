package m.eldarn.client.render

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
import m.eldarn.client.BuildConfig
import m.eldarn.client.game.ChatLine
import m.eldarn.client.game.CombatPing
import m.eldarn.client.game.GainPing
import m.eldarn.client.game.GameState
import m.eldarn.client.game.ItemIcons
import m.eldarn.client.game.MoveSpeed
import m.eldarn.client.game.NpcCatalog
import m.eldarn.client.game.RenderEntity
import m.eldarn.client.game.chebyshev
import m.eldarn.client.iso.DrawOrder
import m.eldarn.client.iso.FootprintFx
import m.eldarn.client.iso.IsoCamera
import m.eldarn.client.iso.IsoGrid
import m.eldarn.client.iso.Tech001Tables
import m.eldarn.client.iso.WorldDecor
import m.eldarn.client.protocol.ChatBroadcastMsg
import m.eldarn.client.protocol.ProtocolConstants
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
    private val tech: Tech001Bank,
    private val iso: IsoWorldRenderer,
) {

    /** 아이소 카메라(64×32 다이아몬드). 매 프레임 [camX]/[camY] 로 갱신한다. */
    private val isoCam = IsoCamera()

    /** ①③ 자산이 있으면 아이소 경로, 없으면 이전 32px 정사각 경로로 그린다. */
    private val techReady: Boolean = tech.hasTiles()

    /** 이동 잔효과(발자국·먼지·잔상). */
    private val prints = FootprintFx()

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
        isFilterBitmap = true
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }
    /** 그림자·블러처럼 부드러워야 하는 것만 보간한다. */
    private val softPaint = Paint().apply {
        isFilterBitmap = true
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
    private val hudLayerRect = RectF()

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
        var contactSeq = 0L
        var dodgeFxAt = 0L
    }

    private val recs = HashMap<Int, Rec>()
    private val drawList = ArrayList<RenderEntity>(32)
    private val decorList = ArrayList<TileSet.DecorItem>()
    private val decorRect = RectF()
    /** 아이소 깊이(u+v) 정렬. 같은 깊이면 x 로 안정 정렬한다. */
    private val entityOrder = Comparator<RenderEntity> { a, b ->
        val da = a.mover.toX + a.mover.toY
        val db = b.mover.toX + b.mover.toY
        if (da != db) da.compareTo(db) else a.mover.toX.compareTo(b.mover.toX)
    }
    private val fxPool = Array(32) { ActiveFx() }
    private var lastAttackAtMs = 0L
    private var lastSkillAtMs = 0L
    private var lastSelfHitAtMs = 0L

    /** 서버 전투 결과(140·149)를 꺼내 담는 재사용 버퍼. */
    private val combatIn = ArrayList<CombatPing>(32)
    private val gainsIn = ArrayList<GainPing>(8)

    /** 마지막으로 전투 결과를 받은 시각 — 이 값이 최근이면 HP 차이 추정을 쉰다(중복 수치 방지). */
    private var lastCombatAtMs = 0L

    /** 레벨업 배너·연출 1회 트리거. */
    private var lastLevelUpSeen = 0L
    private var levelUpBannerUntil = 0L

    private var camX = Float.NaN
    private var camY = Float.NaN
    private var lastFrameMs = 0L

    /** 카메라 추적(데드존 0.22타일 · 시간상수 90ms · 최대 지연 2.2타일). */
    private val cam = CameraFollow()

    /** 소리 재생 요청(화면 쪽에서 SoundManager 로 연결). 두 번째 인자는 게인 배율. */
    var onSfx: ((String, Float) -> Unit)? = null

    private var frost: Bitmap? = null
    private var menuWasOpen = false

    companion object {
        /** 미니맵 지형 색(0 바다 · 1 모래 · 2 풀 · 3 숲 · 4 길 · 5 강 · 6 산 · 7 절벽 · 8 성벽 · 9 유적 · 10 다리). */
        val MINIMAP_COLOR = intArrayOf(
            0xFF1E4E7A.toInt(), 0xFFC8B487.toInt(), 0xFF4E7A3A.toInt(), 0xFF2F5A2C.toInt(),
            0xFF8B7355.toInt(), 0xFF2F6FA8.toInt(), 0xFF6B6560.toInt(), 0xFF4A4642.toInt(),
            0xFF9A948C.toInt(), 0xFF7A7154.toInt(), 0xFFA08050.toInt(),
        )

        /** 정본 아트 1픽셀 = 화면 2픽셀(1080p 기준). 720p 이하에서는 1배. */
        const val SPRITE_SCALE = 2

        /** 캐릭터 정본 캔버스(80×120)의 발 기준선. */
        const val FEET_LINE = 117f

        /** 채팅: 접힘 1줄 / 펼침 6줄(오버레이 300px 안). */
        const val CHAT_LINES_COLLAPSED = 1
        const val CHAT_LINES_EXPANDED = 6
        const val CHAT_HINT_EXPAND = "탭하여 대화 펼치기"

        /** 피격 스프라이트 명멸 지속(ms). 원작은 화면 플래시 없이 대상만 밝아진다. */
        const val HIT_FLASH_MS = 80L

        /** 내가 맞았을 때 화면 둘레에 붉은 비네트를 두르는 시간(ms). */
        const val HURT_VIGNETTE_MS = 200L

        /** 떠오르는 데미지 수치 수명(ms). */
        const val NUMBER_MS = 720f

        /** 전투 판정 유지 시간(마지막 공격 후 ms). */
        const val COMBAT_HOLD_MS = 4_000L

        /** 전투 판정 거리(타일). */
        const val COMBAT_RANGE_TILES = 6f

        /** 전투 중 프로필·채팅 바 투명도(면적은 그대로, 시야 가림만 줄인다). */
        const val COMBAT_HUD_ALPHA = 0.45f
    }

    // ---- 배경 레이어(로그인 화면용 월드 프리뷰)
    private var idleCamX = 24f
    private var idleCamY = 18f

    /** 아이콘 변환용 재사용 사각형. */
    private val iconRect = RectF()

    private val quickIcons = arrayOfNulls<Bitmap>(10)
    private val skillIcons = arrayOfNulls<Bitmap>(3)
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

    fun onClassChanged() {
        iconsReady = false
        portraitReady = false
        preload()
    }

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

    private var portraitBmp: Bitmap? = null
    private var portraitReady = false

    /** 임시 초상화: 내 캐릭터 대기 프레임에서 머리 부분만 잘라 56×56 배지에 넣는다. */
    private fun portrait(): Bitmap? {
        if (portraitReady) return portraitBmp
        portraitReady = true
        val frame = motion.frame(selfClassIndex, MotionClips.IDLE, 0, 0) ?: return null
        val b = alphaBounds(frame)
        val visible = (b[1] - b[0]).coerceAtLeast(8)
        val headH = (visible * 0.44f).roundToInt().coerceAtLeast(8)
        val w = headH.coerceAtMost(frame.width)
        val left = ((frame.width - w) / 2).coerceIn(0, frame.width - w)
        val top = b[0].coerceIn(0, frame.height - headH)
        portraitBmp = try {
            Bitmap.createBitmap(frame, left, top, w, headH)
        } catch (_: Exception) {
            null
        }
        return portraitBmp
    }

    /** HUD 아이콘을 미리 읽는다(첫 프레임 끊김 방지). */
    fun preload() {
        if (iconsReady) return
        iconsReady = true
        // 퀵슬롯·소지품·상점이 쓰는 art/items 10종과 직업 스킬 3종을 미리 읽어 둔다.
        for (i in 0 until ItemIcons.COUNT) {
            quickIcons[i] = sprites.itemSprite(i)
        }
        val classSkills = SkillCatalog.forClass(selfClassIndex)
        for (i in 0 until 3) {
            skillIcons[i] = classSkills.getOrNull(i)?.let { ui.skillIcon(it.iconFile) }
        }
    }

    /** 아이템 아이콘(캐시). 없으면 null — 화면은 빈 칸으로 둔다. */
    private fun itemIcon(index: Int): Bitmap? {
        val safe = ItemIcons.clamp(index)
        quickIcons[safe]?.let { return it }
        val bmp = sprites.itemSprite(safe)
        quickIcons[safe] = bmp
        return bmp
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
        // 구버전 서버(16×9) 좌표가 오면 한 번만 경고하고 좌표는 그대로 그린다(방어).
        WorldData.warnOutOfRange(self.mover.toX, self.mover.toY)
        val targetX = self.mover.x(nowMs)
        val targetY = self.mover.y(nowMs)
        if (camX.isNaN()) {
            cam.snap(targetX, targetY)
            camX = targetX; camY = targetY
        } else {
            cam.update(targetX, targetY, dtMs, nowMs)
            camX = cam.x; camY = cam.y
        }
        updateIsoCamera()

        // 서버가 확정한 전투·보상 결과를 수치·피격·소리로 옮긴다(그리기 전에).
        consumeCombat(state, fx, nowMs)
        consumeGains(state, nowMs)
        checkLevelUp(state, nowMs)

        // 화면 흔들림은 **월드 레이어에만** 건다(HUD·조이스틱은 고정).
        val shakeX = cam.shakeX * geo.scale
        val shakeY = cam.shakeY * geo.scale
        val shaking = abs(shakeX) > 0.01f || abs(shakeY) > 0.01f
        if (shaking) {
            canvas.save()
            canvas.translate(shakeX, shakeY)
        }
        if (techReady) {
            iso.drawGround(canvas, tiles.ground(self.mapId), tiles.worldWidth, tiles.worldHeight,
                isoCam, nowMs, geo.screenW, geo.screenH)
            iso.drawDecals(canvas, isoCam)
        } else {
            tiles.drawTerrain(canvas, self.mapId, camX, camY, tile, geo.screenW, geo.cameraAnchorY, geo.screenH)
        }
        drawWorldEntities(canvas, state, input, fx, nowMs, dtMs, advance = true)
        drawAmbience(canvas, nowMs, self.mapId)
        if (shaking) canvas.restore()
        drawFloatingNumbers(canvas, nowMs)
        drawHurtVignette(canvas, fx, nowMs)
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
        drawPopups(canvas, state, nowMs)
        drawDeathOverlay(canvas, state, nowMs)
    }

    // ------------------------------------------------------------------ NPC 대화 · 상점(모달)

    /**
     * NPC 대화(146)·상점(147) 팝업. 터치 판정은 [HudGeometry.dialogHitTest]·[HudGeometry.shopHitTest]
     * 가 하고, 여기서는 그 사각형에 그리기만 한다(글자·색은 토큰에서만).
     */
    private fun drawPopups(canvas: Canvas, state: GameState, nowMs: Long) {
        val dialog = state.npcDialog ?: return
        val shop = state.shop
        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.INK, if (shop != null) 0.74f else 0.48f)
        canvas.drawRect(0f, 0f, geo.screenW.toFloat(), geo.screenH.toFloat(), fill)
        if (shop != null) drawShop(canvas, dialog, shop, nowMs) else drawDialog(canvas, dialog)
    }

    /** 9-slice 단추 하나. [active] 면 금색(주 단추), [enabled] 가 false 면 흐리게. */
    private fun popupButton(canvas: Canvas, r: IntRect, label: String, active: Boolean, enabled: Boolean) {
        val kind = if (active) "primary" else "secondary"
        val state = if (!enabled) "disabled" else "normal"
        val bmp = ui.button(kind, state)
        if (bmp != null) {
            val sl = ui.nineSlice(ui.buttonFile(kind, state))
            rect.set(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
            NineSlice.draw(canvas, bmp, rect, sl[0], sl[1], sl[2], sl[3])
        } else {
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.INK_SOFT, if (enabled) 0.95f else 0.6f)
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
            stroke.color = if (active) HudTokens.GOLD_LIGHT else HudTokens.PANEL_EDGE
            stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), stroke)
        }
        val color = when {
            !enabled -> HudTokens.MUTED
            active -> HudTokens.GOLD_LIGHT
            else -> HudTokens.PAPER
        }
        val labelSize = if (r.height >= px(104)) HudTokens.TYPE_SUBTITLE else HudTokens.TYPE_BODY
        text(canvas, clipped(label, r.width - tp(16f), labelSize), r.centerX.toFloat(),
            r.centerY + tp(labelSize * 0.36f), labelSize, color, Paint.Align.CENTER,
            serif = active, shadow = true)
    }

    /** 닫기 아이콘 단추(킷 아이콘 → 없으면 ✕ 글자). */
    private fun popupClose(canvas: Canvas, r: IntRect) {
        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.INK, 0.55f)
        canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.9f)
        stroke.strokeWidth = tp(HudTokens.BORDER_INNER.toFloat())
        canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), stroke)
        val icon = ui.bitmap("ui/hud/widgets/icons/icon-close-120.png")
        if (icon != null) {
            drawIconIn(canvas, icon, r.inset(px(20), px(20)))
        } else {
            text(canvas, "✕", r.centerX.toFloat(), r.centerY + tp(10f), HudTokens.TYPE_SUBTITLE, HudTokens.PAPER, Paint.Align.CENTER)
        }
    }

    /** 글자 폭에 맞춘 줄나눔(띄어쓰기 우선, 한 단어가 길면 글자 단위). */
    private fun wrapText(value: String, maxWidth: Float, size: Int, maxLines: Int): List<String> {
        val paint = bodyPaint
        paint.textSize = tp(size.toFloat())
        val lines = ArrayList<String>(maxLines)
        val paragraphs = value.split('\n')
        for (paragraph in paragraphs) {
            var line = StringBuilder()
            for (word in paragraph.split(' ')) {
                val candidate = if (line.isEmpty()) word else "$line $word"
                if (paint.measureText(candidate) <= maxWidth) {
                    line = StringBuilder(candidate)
                    continue
                }
                if (line.isNotEmpty()) {
                    lines.add(line.toString())
                    if (lines.size >= maxLines) return lines
                    line = StringBuilder()
                }
                // 한 단어가 폭을 넘으면 글자로 쪼갠다.
                for (ch in word) {
                    val next = "$line$ch"
                    if (paint.measureText(next) > maxWidth && line.isNotEmpty()) {
                        lines.add(line.toString())
                        if (lines.size >= maxLines) return lines
                        line = StringBuilder()
                    }
                    line.append(ch)
                }
            }
            lines.add(line.toString())
            if (lines.size >= maxLines) return lines
        }
        return lines
    }

    private fun drawDialog(canvas: Canvas, dialog: m.eldarn.client.game.NpcDialogState) {
        val r = geo.dialogRect
        panel(canvas, r, "panel-tooltip-inventory")
        stroke.color = HudTokens.GOLD_LIGHT
        stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
        canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), stroke)

        popupClose(canvas, geo.dialogCloseRect)
        val s = geo.scale
        text(canvas, clipped(dialog.name, r.width - (360 * s), HudTokens.TYPE_TITLE), r.left + (32 * s), r.top + (72 * s),
            HudTokens.TYPE_TITLE, HudTokens.GOLD_LIGHT, serif = true, shadow = true)
        text(canvas, dialog.kindLabel, geo.dialogCloseRect.left - (16 * s), r.top + (64 * s), HudTokens.TYPE_CAPTION,
            HudTokens.MUTED, Paint.Align.RIGHT, shadow = true)

        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.7f)
        canvas.drawRect(r.left + (32 * s), r.top + (96 * s), r.right - (32 * s), r.top + (98 * s), fill)

        val bodyTop = r.top + (140 * s)
        val lineH = tp(HudTokens.TYPE_BODY * HudTokens.LINE_HEIGHT)
        val lines = wrapText(dialog.text, r.width - (96 * s), HudTokens.TYPE_BODY, 3)
        for ((index, line) in lines.withIndex()) {
            text(canvas, line, r.left + (32 * s), bodyTop + index * lineH, HudTokens.TYPE_BODY, HudTokens.PAPER, shadow = true)
        }

        for ((index, option) in dialog.options.withIndex()) {
            if (index >= HudGeometry.MAX_DIALOG_OPTIONS) break
            val action = dialog.actionAt(index)
            val box = geo.dialogOptionRect(index, dialog.options.size)
            val usable = action != m.eldarn.client.game.NpcDialogAction.NONE
            popupButton(canvas, box, option, active = usable, enabled = usable)
        }
    }

    private fun drawShop(
        canvas: Canvas,
        dialog: m.eldarn.client.game.NpcDialogState,
        shop: m.eldarn.client.game.ShopState,
        nowMs: Long,
    ) {
        val r = geo.shopRect
        val s = geo.scale
        panel(canvas, r, "panel-tooltip-inventory")
        stroke.color = HudTokens.GOLD_LIGHT
        stroke.strokeWidth = tp(HudTokens.BORDER_OUTER.toFloat())
        canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), stroke)

        popupClose(canvas, geo.shopCloseRect)
        text(canvas, clipped(dialog.name, r.width - (700 * s), HudTokens.TYPE_TITLE), r.left + (32 * s), r.top + (72 * s),
            HudTokens.TYPE_TITLE, HudTokens.GOLD_LIGHT, serif = true, shadow = true)
        text(canvas, clipped(if (shop.title == dialog.name) "상점" else shop.title, r.width - (760 * s), HudTokens.TYPE_CAPTION),
            r.left + (32 * s), r.top + (104 * s), HudTokens.TYPE_CAPTION, HudTokens.MUTED, shadow = true)
        text(canvas, "보유 ${formatNumber(shop.gold)} G", geo.shopCloseRect.left - (16 * s), r.top + (72 * s),
            HudTokens.TYPE_SUBTITLE, HudTokens.GOLD_LIGHT, Paint.Align.RIGHT, shadow = true)

        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.7f)
        canvas.drawRect(r.left + (32 * s), r.top + (124 * s), r.right - (32 * s), r.top + (126 * s), fill)

        // 탭(구매·판매)
        val buyActive = shop.tab == m.eldarn.client.game.ShopTab.BUY
        popupButton(canvas, geo.shopBuyTabRect, "구매 ${shop.buyRows.size}", active = buyActive, enabled = true)
        popupButton(canvas, geo.shopSellTabRect, "판매 ${shop.sellRows.size}", active = !buyActive, enabled = true)

        // 스크롤(행이 화면보다 많을 때만)
        val canScroll = shop.rowCount > m.eldarn.client.game.ShopState.VISIBLE_ROWS
        val atTop = shop.scroll <= 0
        val atBottom = shop.scroll >= shop.rowCount - m.eldarn.client.game.ShopState.VISIBLE_ROWS
        drawScrollButton(canvas, geo.shopScrollUpRect, up = true, enabled = canScroll && !atTop)
        drawScrollButton(canvas, geo.shopScrollDownRect, up = false, enabled = canScroll && !atBottom)

        // 목록
        val visible = shop.visibleIndices()
        val rows = shop.rows
        for (slot in 0 until m.eldarn.client.game.ShopState.VISIBLE_ROWS) {
            val box = geo.shopRowRect(slot)
            val row = visible.getOrNull(slot)?.let { rows.getOrNull(it) }
            if (row == null) {
                fill.shader = null
                fill.color = HudTokens.withAlpha(HudTokens.INK, 0.35f)
                canvas.drawRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), fill)
                drawDashedRect(canvas, box.inset(px(6), px(6)))
                continue
            }
            val rowIndex = visible[slot]
            val selected = rowIndex == shop.selected
            fill.shader = null
            fill.color = HudTokens.withAlpha(if (selected) HudTokens.INK_SOFT else HudTokens.INK, if (selected) 0.92f else 0.55f)
            canvas.drawRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), fill)
            stroke.color = if (selected) HudTokens.GOLD_LIGHT else HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.55f)
            stroke.strokeWidth = tp(if (selected) 2f else 1f)
            canvas.drawRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), stroke)

            val iconBox = IntRect(box.left + px(12), box.top + px(12), box.left + px(12) + px(96), box.bottom - px(12))
            itemIcon(ItemIcons.indexFor(row.code, -1))?.let { bmp ->
                if (selected) {
                    drawIconIn(canvas, bmp, iconBox)
                } else {
                    drawIconIn(canvas, bmp, iconBox, 210)
                }
            }
            val nameColor = if (selected) HudTokens.GOLD_LIGHT else HudTokens.PAPER
            text(canvas, clipped(row.name, box.width - (360 * s), HudTokens.TYPE_BODY), (box.left + px(124)).toFloat(),
                box.centerY + tp(6f), HudTokens.TYPE_BODY, nameColor, shadow = true)

            // 오른쪽: 개당 가격 · (판매면) 보유 수량
            val priceText = when (shop.tab) {
                m.eldarn.client.game.ShopTab.BUY -> "${formatNumber(row.price.toLong())} G"
                m.eldarn.client.game.ShopTab.SELL -> "${formatNumber(row.price.toLong())} G · ${row.owned}개"
            }
            text(canvas, priceText, (box.right - px(16)).toFloat(), box.centerY + tp(6f), HudTokens.TYPE_BODY,
                if (selected) HudTokens.GOLD_LIGHT else HudTokens.MUTED, Paint.Align.RIGHT, shadow = true)
        }

        // 수량 · 합계 · 실행
        val row = shop.selectedRow
        if (row != null) {
            popupButton(canvas, geo.shopMinusRect, "−", active = false, enabled = shop.count > 1 && !shop.pending)
            text(canvas, "${shop.count}", (geo.shopMinusRect.right + geo.shopPlusRect.left) / 2f,
                geo.shopMinusRect.centerY + tp(8f), HudTokens.TYPE_TITLE, HudTokens.WHITE, Paint.Align.CENTER, shadow = true)
            popupButton(canvas, geo.shopPlusRect, "+", active = false, enabled = shop.count < shop.maxCount() && !shop.pending)

            val totalLabel = when (shop.tab) {
                m.eldarn.client.game.ShopTab.BUY -> "합계 ${formatNumber(shop.total())} G"
                m.eldarn.client.game.ShopTab.SELL -> "받을 골드 ${formatNumber(shop.total())} G"
            }
            text(canvas, totalLabel, geo.shopConfirmRect.left - tp(24f), geo.shopMinusRect.centerY + tp(8f),
                HudTokens.TYPE_SUBTITLE, if (shop.canConfirm()) HudTokens.GOLD_LIGHT else HudTokens.MUTED,
                Paint.Align.RIGHT, shadow = true)

            val confirmLabel = when {
                shop.pending -> "처리 중…"
                shop.tab == m.eldarn.client.game.ShopTab.BUY -> "구매"
                else -> "판매"
            }
            popupButton(canvas, geo.shopConfirmRect, confirmLabel, active = true, enabled = shop.canConfirm())
            if (shop.tab == m.eldarn.client.game.ShopTab.BUY && shop.gold < shop.total()) {
                text(canvas, "골드 부족", geo.shopConfirmRect.left - tp(24f), geo.shopMinusRect.centerY + tp(36f),
                    HudTokens.TYPE_CAPTION, HudTokens.DANGER, Paint.Align.RIGHT, shadow = true)
            }
        } else {
            text(canvas, if (shop.tab == m.eldarn.client.game.ShopTab.SELL) "팔 물건이 없다" else "진열된 물품이 없다",
                r.centerX.toFloat(), geo.shopConfirmRect.centerY.toFloat(), HudTokens.TYPE_BODY, HudTokens.MUTED, Paint.Align.CENTER, shadow = true)
        }
    }

    private fun drawScrollButton(canvas: Canvas, box: IntRect, up: Boolean, enabled: Boolean) {
        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.INK, if (enabled) 0.8f else 0.4f)
        canvas.drawRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), fill)
        stroke.color = HudTokens.withAlpha(if (enabled) HudTokens.GOLD_LIGHT else HudTokens.MUTED, 0.85f)
        stroke.strokeWidth = tp(HudTokens.BORDER_INNER.toFloat())
        canvas.drawRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), stroke)
        val icon = ui.bitmap(if (up) "ui/hud/widgets/icons/icon-chevron-up-120.png" else "ui/hud/widgets/icons/icon-chevron-down-120.png")
        if (icon != null) {
            drawIconIn(canvas, icon, box.inset(px(24), px(24)), if (enabled) 255 else 110)
        } else {
            text(canvas, if (up) "▲" else "▼", box.centerX.toFloat(), box.centerY + tp(8f), HudTokens.TYPE_BODY,
                if (enabled) HudTokens.GOLD_LIGHT else HudTokens.MUTED, Paint.Align.CENTER)
        }
    }

    private fun drawTerrainOnly(canvas: Canvas) {
        updateIsoCamera()
        if (techReady) {
            iso.drawGround(canvas, tiles.ground(1), tiles.worldWidth, tiles.worldHeight,
                isoCam, System.nanoTime() / 1_000_000L, geo.screenW, geo.screenH)
        } else {
            tiles.drawTerrain(canvas, 1, idleCamX, idleCamY, geo.tilePx, geo.screenW, geo.cameraAnchorY, geo.screenH)
        }
        // 살짝 어둡게 해 로그인 패널이 읽히게 한다.
        fill.shader = null
        fill.color = 0x66000000
        canvas.drawRect(0f, 0f, geo.screenW.toFloat(), geo.screenH.toFloat(), fill)
    }

    // ------------------------------------------------------------------ 엔티티

    /** 아이소 카메라를 현재 뷰포트·카메라 위치로 맞춘다. 배율 1 = 1080p 설계(타일 64×32). */
    private fun updateIsoCamera() {
        isoCam.screenCenterX = geo.screenW / 2f
        isoCam.anchorY = geo.cameraAnchorY.toFloat()
        isoCam.scale = geo.tilePx / IsoGrid.TILE_W.toFloat()
        val cx = if (camX.isNaN()) idleCamX else camX
        val cy = if (camY.isNaN()) idleCamY else camY
        isoCam.camU = cx
        isoCam.camV = cy
    }

    /** 월드 타일 좌표 → 화면 x(아이소 접지 앵커). */
    private fun worldToScreenX(wx: Float, wy: Float): Float =
        if (techReady) isoCam.footX(wx, wy) else geo.screenW / 2f + (wx - camX) * geo.tilePx

    /** 월드 타일 좌표 → 화면 y(아이소 접지 앵커). */
    private fun worldToScreenY(wx: Float, wy: Float): Float =
        if (techReady) isoCam.footY(wx, wy) else geo.cameraAnchorY + (wy - camY) * geo.tilePx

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
        // 예전에는 스냅샷 HP 감소를 보고 수치를 추정했다. 이제 서버 CombatEvent(140)가 정본이므로
        // 최근 전투 결과를 받은 직후에는 추정하지 않는다(같은 피해에 수치가 두 개 뜨는 것을 막는다).
        val inferFromHp = nowMs - lastCombatAtMs > 450L
        if (advance && inferFromHp && lastSelfHp >= 0 && selfInfo.hp < lastSelfHp) {
            val damage = lastSelfHp - selfInfo.hp
            fx.selfHit(nowMs)
            spawnNumber(nowMs, selfInfo.mover.x(nowMs), selfInfo.mover.y(nowMs), damage, toSelf = true)
            onSfx?.invoke("sfx-07-hurt", 1f)
            cam.impulse(2.4f, 80L, nowMs)
        }
        if (advance) lastSelfHp = selfInfo.hp

        drawList.clear()
        drawList.addAll(state.entities)
        drawList.sortWith(entityOrder)

        // 오브젝트(나무·바위·건물·성벽…)는 액터와 같은 깊이(u+v)로 정렬한다(뒤→앞).
        var objectPtr = 0
        if (techReady) {
            iso.collect(tiles.ground(selfInfo.mapId), tiles.worldWidth, tiles.worldHeight,
                isoCam, geo.screenW, geo.screenH)
        } else {
            tiles.collectDecor(selfInfo.mapId, cameraX(), cameraY(), geo.tilePx, geo.screenW, geo.cameraAnchorY, geo.screenH, decorList)
        }

        val selfId = selfInfo.entityId
        var selfScreenX = geo.screenW / 2
        var selfScreenY = geo.cameraAnchorY

        if (techReady) drawFootprints(canvas, nowMs)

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

            val sx = worldToScreenX(rec.x, rec.y)
            val sy = worldToScreenY(rec.x, rec.y)

            // 이 액터보다 뒤에 있는 오브젝트를 먼저 그린다(아이소 깊이 u+v, 같으면 u).
            if (techReady) {
                val depth = rec.x + rec.y
                while (objectPtr < iso.objects.size) {
                    val o = iso.objects[objectPtr]
                    val od = (o.u + o.v).toFloat()
                    if (od > depth || (od == depth && o.u.toFloat() > rec.x)) break
                    iso.drawSpot(canvas, isoCam, o, 1f, nowMs)
                    objectPtr++
                }
            } else {
                while (objectPtr < decorList.size && decorList[objectPtr].feetY <= sy) {
                    val d = decorList[objectPtr++]
                    decorRect.set(d.feetX - d.w / 2f, d.feetY - d.h, d.feetX + d.w / 2f, d.feetY)
                    canvas.drawBitmap(d.bmp, null, decorRect, spritePaint)
                }
            }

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
                    // 스킬 시전 모션 — 누른 시각부터 CAST 재생 창(720ms) 동안.
                    if (fx.skillAtMs > 0 && nowMs - fx.skillAtMs < MotionPlay.fitMs(Motion.CAST)) {
                        rec.motion.startCast(fx.skillAtMs)
                    }
                    rec.motion.update(dtMs, moving, input.joyX, input.joyY, max(speedTiles, if (moving) MoveSpeed.TILES_PER_SECOND else 0f), entity.hp, nowMs)
                } else {
                    rec.motion.update(dtMs, moving, vdx * 100f, vdy * 100f, speedTiles, entity.hp, nowMs)
                }
                // 피격 감지(HP 감소) — 서버 이벤트가 최근이면 이 추정은 쉔다.
                if (inferFromHp && rec.lastHp >= 0 && entity.hp < rec.lastHp && !isSelf) {
                    val damage = rec.lastHp - entity.hp
                    rec.motion.startHit(nowMs)
                    rec.hitFlashUntil = nowMs + HIT_FLASH_MS
                    spawnFx("hit_spark", nowMs, rec.x, rec.y, 90f, 1f)
                    spawnNumber(nowMs, rec.x, rec.y, damage, toSelf = false)
                    onSfx?.invoke(if (entity.kind == 1) "sfx-26-monster-hurt" else "sfx-03-hit", 0.9f)
                    if (entity.hp <= 0) {
                        onSfx?.invoke("sfx-27-monster-death", 0.9f)
                        cam.impulse(1.6f, 70L, nowMs)
                    }
                }
                rec.lastHp = entity.hp
                // 발소리: 걷기·달리기 중 스텝 두 번에 한 번(초당 4.5회 ≈ 보폭 2타일당 1회).
                // 원작 영상은 BGM이 지배적이어서 발소리 간격을 분리 계측하지 못했다 — 계측값이 아니라 설정값이다.
                if (isSelf && (rec.motion.motion == Motion.WALK || rec.motion.motion == Motion.RUN)) {
                    val seq = rec.motion.stepSeq
                    if (seq != lastStepSeq) {
                        lastStepSeq = seq
                        if (seq % 2L == 0L) {
                            val gain = if (rec.motion.motion == Motion.RUN) 0.85f else 0.6f
                            onSfx?.invoke("sfx-01-step", gain)
                        }
                    }
                }
                // 이동 잔효과: 발 접지마다 발자국, 달리기는 먼지·잔상, 회피는 먼지 두 줌.
                val contact = rec.motion.contactSeq
                if (contact != rec.contactSeq) {
                    rec.contactSeq = contact
                    val running = rec.motion.motion == Motion.RUN
                    val dir = rec.motion.direction
                    prints.onStep(rec.x, rec.y, dir, nowMs, running)
                    if (isSelf && running) prints.onLand(rec.x, rec.y, nowMs)
                }
                if (rec.motion.motion == Motion.DODGE && rec.motion.frameIndex(nowMs) == 1 && rec.contactSeq >= 0) {
                    if (nowMs - rec.dodgeFxAt > 120) {
                        rec.dodgeFxAt = nowMs
                        prints.onDodge(rec.x, rec.y, rec.motion.direction, nowMs, Motion.DODGE.ordinal,
                            rec.motion.frameIndex(nowMs))
                    }
                }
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

        if (techReady) {
            // 수관·지붕: 플레이어를 가리면 페이드. 액터·오브젝트를 모두 덮은 뒤에 그린다.
            prints.update(nowMs)
            val selfRec = recs[selfId]
            if (selfRec != null) {
                val feetX = selfScreenX.toFloat()
                val feetY = selfScreenY.toFloat()
                val halfW = EntityScale.charDrawWidth(selfClassIndex) * geo.scale * 0.5f
                val drawH = EntityScale.charDrawHeight(selfClassIndex) * geo.scale
                iso.drawCanopy(canvas, isoCam, nowMs, feetX - halfW, feetY - drawH, feetX + halfW, feetY)
            } else {
                iso.drawCanopy(canvas, isoCam, nowMs, -1e5f, -1e5f, -1e5f, -1e5f)
            }
        }
        drawVfx(canvas, fx, nowMs, selfScreenX.toFloat(), selfScreenY.toFloat())
    }

    /**
     * 이동 잔효과 그리기 — 발자국(지면) → 먼지(지면) → 잔상(액터 앞).
     * 잔상은 같은 10모션 아틀라스 프레임을 알파만 낮춰 그린다.
     */
    private fun drawFootprints(canvas: Canvas, nowMs: Long) {
        val scale = isoCam.scale
        // 발자국: 진행 방향으로 찍힌 작은 타원(바닥에 붙는다).
        for (p in prints.prints) {
            if (!p.active) continue
            val x = isoCam.footX(p.u, p.v) + p.side * FootprintFx.SIDE_OFFSET * IsoGrid.HALF_W * scale
            val y = isoCam.footY(p.u, p.v)
            if (x < -80 || y < -80 || x > geo.screenW + 80 || y > geo.screenH + 80) continue
            val a = prints.printAlpha(p, nowMs)
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.INK, a * 0.55f)
            val w = 9f * scale
            val h = 4.5f * scale
            rect.set(x - w, y - h * 0.5f, x + w, y + h * 0.5f)
            canvas.drawOval(rect, fill)
        }
        // 먼지: 위로 떠오르며 커진다.
        for (p in prints.puffs) {
            if (!p.active) continue
            val t = prints.puffProgress(p, nowMs)
            val x = isoCam.footX(p.u + p.driftU * t, p.v + p.driftV * t)
            val y = isoCam.footY(p.u, p.v) - (6f + 16f * t) * scale
            val a = prints.puffAlpha(p, nowMs)
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.WHITE, a * 0.5f)
            val r = (4f + 10f * t) * scale * p.size
            canvas.drawCircle(x, y, r, fill)
        }
        // 잔상: 같은 프레임을 낮은 알파로.
        for (g in prints.ghosts) {
            if (!g.active) continue
            val a = prints.ghostAlpha(g, nowMs)
            if (a <= 0.01f) continue
            val cls = if (selfClassIndex in 0..3) selfClassIndex else 0
            val mid = g.motion.coerceIn(0, MotionPlay.COUNT - 1)
            val rects = Tech001Tables.charFrame(cls, mid, g.dir.coerceIn(0, 7), g.frame.coerceAtLeast(0))
            val pg = tech.charPage(cls, rects[0]) ?: continue
            val k = EntityScale.charScale(cls) * scale
            val w = Tech001Tables.CHAR_CANVAS_W * k
            val h = Tech001Tables.CHAR_CANVAS_H * k
            val x = isoCam.footX(g.u, g.v)
            val y = isoCam.footY(g.u, g.v)
            srcRect2.set(rects[1], rects[2], rects[1] + Tech001Tables.CHAR_CANVAS_W, rects[2] + Tech001Tables.CHAR_CANVAS_H)
            rect.set(x - w / 2f, y - Tech001Tables.CHAR_PIVOT_Y * k, x + w / 2f, y - Tech001Tables.CHAR_PIVOT_Y * k + h)
            charPaint.alpha = (255 * a).toInt().coerceIn(0, 255)
            canvas.drawBitmap(pg, srcRect2, rect, charPaint)
            charPaint.alpha = 255
        }
    }

    private fun recFor(id: Int): Rec = recs.getOrPut(id) { Rec() }

    private fun shadowHeight(spriteHeight: Int): Float = max(tp(6f), spriteHeight * 0.16f)

    /** 몬스터·NPC 스프라이트의 세로 알파 범위(위·아래). 종류별 1회만 계산한다. */
    private val boundsCache = HashMap<Int, IntArray>()

    private fun spriteBounds(entity: RenderEntity): IntArray {
        val key = when {
            entity.kind == 1 -> 1000 + entity.id % 5
            entity.kind >= 2 -> 2000 + entity.id % 3
            else -> 0
        }
        boundsCache[key]?.let { return it }
        val bmp = when {
            entity.kind == 1 -> sprites.monsterSprite(entity.id % 5)
            entity.kind >= 2 -> sprites.npcSprite(npcSpriteIndex(entity))
            else -> null
        }
        val out = if (bmp == null) intArrayOf(0, 120) else alphaBounds(bmp)
        boundsCache[key] = out
        return out
    }

    private fun alphaBounds(bmp: Bitmap): IntArray {
        val w = bmp.width
        var topRow = 0
        var bottomRow = bmp.height
        val row = IntArray(w)
        for (y in 0 until bmp.height) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            var any = false
            for (v in row) if ((v ushr 24) != 0) { any = true; break }
            if (any) { topRow = y; break }
        }
        for (y in bmp.height - 1 downTo 0) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            var any = false
            for (v in row) if ((v ushr 24) != 0) { any = true; break }
            if (any) { bottomRow = y + 1; break }
        }
        return intArrayOf(topRow, bottomRow)
    }

    /**
     * 엔티티 하나. ①②③ 자산이 준비됐으면 **10모션 × 8방향 스프라이트 + 분리 그림자** 경로로,
     * 아니면 이전 8방향/4방향 경로로 그린다.
     */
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
        val techClass = if (isSelf) selfClassIndex else SpriteBank.classIndexOfJob(entity.id % 4)
        if (techReady && entity.kind == 0 && tech.charPage(techClass, 0) != null) {
            drawTechCharacter(canvas, entity, rec, sx, sy, isSelf, isTarget, nowMs, techClass)
            return
        }
        if (techReady && entity.kind == 1) {
            val mi = Tech001Monsters.techIndexOf(entity.id % 5)
            if (mi >= 0 && tech.monsterFrame(mi, rec.motion.direction, 0, 0) != null) {
                drawTechMonster(canvas, entity, rec, sx, sy, isTarget, nowMs, mi)
                return
            }
        }
        drawLegacyEntity(canvas, entity, rec, sx, sy, isSelf, isTarget, nowMs)
    }

    /**
     * NPC 그림 고르기 — 스냅샷에 npcId 가 없으므로 이름으로 시드(7001·7002·7003) 순서를 찾는다.
     * 같은 NPC 는 세션·재접속과 무관하게 늘 같은 그림이어야 한다(엔티티 id 는 매번 달라진다).
     */
    private fun npcSpriteIndex(entity: RenderEntity): Int {
        val npc = NpcCatalog.byName(entity.name) ?: return entity.id % 3
        return (npc.id - 7001).coerceIn(0, 2)
    }

    // ---------------------------------------------------------------- ART-TECH-001 스프라이트

    /** 3D 프리렌더 자산은 픽셀아트가 아니므로 축소 시 선형 보간이 맞다(§7). */
    private val charPaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
        isDither = true
    }
    private val srcRect2 = android.graphics.Rect()
    private val trailPaint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    /** 몬스터 모션(5) 매핑 — 팩 모션은 idle/move/attack/hit/death 다. */
    private fun monsterPoseIndex(motion: Motion): Int = when (motion) {
        Motion.IDLE, Motion.BLOCK, Motion.INTERACT -> 0
        Motion.WALK, Motion.RUN, Motion.DODGE -> 1
        Motion.ATTACK, Motion.CAST -> 2
        Motion.HIT -> 3
        Motion.DEATH -> 4
    }

    private fun monsterFrameOf(pose: Int, elapsedMs: Long): Int {
        val n = Tech001Tables.MON_POSE_FRAMES[pose]
        val fps = Tech001Tables.MON_POSE_FPS[pose]
        val f = (elapsedMs.coerceAtLeast(0L) / 1000f * fps).toInt()
        return if (pose <= 1) ((f % n) + n) % n else f.coerceIn(0, n - 1)
    }

    /** ① 캐릭터 10모션 × 8방향 + 분리 접지 그림자. */
    private fun drawTechCharacter(
        canvas: Canvas,
        entity: RenderEntity,
        rec: Rec,
        sx: Float,
        sy: Float,
        isSelf: Boolean,
        isTarget: Boolean,
        nowMs: Long,
        classIndex: Int,
    ) {
        val m = rec.motion
        val dir = m.direction.coerceIn(0, 7)
        val motionIndex = m.motion.ordinal
        val frame = m.frameIndex(nowMs)
        val rects = Tech001Tables.charFrame(classIndex, motionIndex, dir, frame)
        val page = tech.charPage(classIndex, rects[0])

        val k = EntityScale.charScale(classIndex) * geo.scale
        val drawW = Tech001Tables.CHAR_CANVAS_W * k
        val drawH = Tech001Tables.CHAR_CANVAS_H * k
        val feetOffset = Tech001Tables.CHAR_PIVOT_Y * k

        val rad = dir * 45f * (Math.PI.toFloat() / 180f)
        val lunge = m.lungePx * geo.scale
        val feetX = (sx + m.shakePx * geo.scale + sin(rad) * lunge).roundToInt()
        val feetY = (sy + m.bouncePx * geo.scale + cos(rad) * lunge).roundToInt()

        // ---- 접지 그림자(별도 레이어, 발밑)
        val shadowPage = tech.charShadowPage(classIndex)
        if (shadowPage != null) {
            val s = Tech001Tables.charShadow(motionIndex, dir, frame)
            srcRect2.set(s[0], s[1], s[0] + Tech001Tables.CHAR_SHADOW_W, s[1] + Tech001Tables.CHAR_SHADOW_H)
            rect.set(
                feetX - Tech001Tables.CHAR_SHADOW_PIVOT_X * k,
                feetY - Tech001Tables.CHAR_SHADOW_PIVOT_Y * k,
                feetX + Tech001Tables.CHAR_SHADOW_W * k - Tech001Tables.CHAR_SHADOW_PIVOT_X * k,
                feetY + (Tech001Tables.CHAR_SHADOW_H - Tech001Tables.CHAR_SHADOW_PIVOT_Y) * k,
            )
            charPaint.alpha = (150 * m.alpha).toInt().coerceIn(0, 255)
            canvas.drawBitmap(shadowPage, srcRect2, rect, charPaint)
            charPaint.alpha = 255
        }

        if (isTarget) {
            stroke.color = HudTokens.withAlpha(HudTokens.DANGER, 0.9f)
            stroke.strokeWidth = tp(2f)
            rect.set(feetX - drawW * 0.22f, feetY - tp(7f), feetX + drawW * 0.22f, feetY + tp(7f))
            canvas.drawOval(rect, stroke)
        }

        // ---- draw-order: 무기가 몸 뒤인 방향이면 궤적을 스프라이트 **앞(먼저)** 에 그린다.
        val weaponFront = DrawOrder.weaponInFront(classIndex, m.motion, dir)
        if (m.motion == Motion.ATTACK && !weaponFront) {
            drawWeaponTrail(canvas, m, nowMs, feetX.toFloat(), feetY.toFloat(), drawH, rad)
        }

        if (page != null) {
            srcRect2.set(rects[1], rects[2], rects[1] + Tech001Tables.CHAR_CANVAS_W, rects[2] + Tech001Tables.CHAR_CANVAS_H)
            rect.set(
                feetX - drawW / 2f,
                feetY - feetOffset,
                feetX + drawW / 2f,
                feetY - feetOffset + drawH,
            )
            charPaint.alpha = (255 * m.alpha).toInt().coerceIn(0, 255)
            val flashing = nowMs < rec.hitFlashUntil
            if (flashing) {
                charPaint.colorFilter = PorterDuffColorFilter(
                    HudTokens.withAlpha(HudTokens.WHITE, 0.75f),
                    PorterDuff.Mode.SRC_ATOP,
                )
            }
            canvas.drawBitmap(page, srcRect2, rect, charPaint)
            if (flashing) charPaint.colorFilter = null
            charPaint.alpha = 255
        }

        if (m.motion == Motion.ATTACK && weaponFront) {
            drawWeaponTrail(canvas, m, nowMs, feetX.toFloat(), feetY.toFloat(), drawH, rad)
        }

        val nameY = feetY - feetOffset - tp(4f)
        drawNameplate(canvas, entity, rec, feetX.toFloat(), nameY, isSelf, isTarget)
    }

    /** 공격 궤적 — `DrawOrder` 가 정한 레이어 순서에 따라 몸 앞/뒤에 그린다. */
    private fun drawWeaponTrail(
        canvas: Canvas,
        m: MotionState,
        nowMs: Long,
        feetX: Float,
        feetY: Float,
        drawH: Float,
        rad: Float,
    ) {
        val t = (m.elapsed(nowMs).toFloat() / MotionState.ATTACK_MS).coerceIn(0f, 1f)
        if (t <= 0.18f || t >= 0.92f) return
        val fade = if (t < 0.5f) (t - 0.18f) / 0.32f else (0.92f - t) / 0.42f
        val cx = feetX + sin(rad) * drawH * 0.20f
        val cy = feetY - drawH * 0.52f + cos(rad) * drawH * 0.10f
        val r = drawH * 0.30f
        val deg = Math.toDegrees(rad.toDouble()).toFloat()
        trailPaint.color = HudTokens.withAlpha(HudTokens.GOLD_LIGHT, 0.55f * fade.coerceIn(0f, 1f))
        trailPaint.strokeWidth = tp(3f) * (0.7f + 0.3f * fade)
        path.reset()
        path.addArc(cx - r, cy - r, cx + r, cy + r, deg - 105f, 165f)
        canvas.drawPath(path, trailPaint)
    }

    private fun sinRad(dir: Int): Float = sin(dir * 45f * Math.PI.toFloat() / 180f)

    private fun cosRad(dir: Int): Float = cos(dir * 45f * Math.PI.toFloat() / 180f)

    /** ② 몬스터 5종 × 8방향 × 5모션 + 분리 접지 그림자. */
    private fun drawTechMonster(
        canvas: Canvas,
        entity: RenderEntity,
        rec: Rec,
        sx: Float,
        sy: Float,
        isTarget: Boolean,
        nowMs: Long,
        techIndex: Int,
    ) {
        val m = rec.motion
        val dir = m.direction.coerceIn(0, 7)
        val pose = monsterPoseIndex(m.motion)
        val frame = monsterFrameOf(pose, m.elapsed(nowMs))
        val targetH = EntityScale.monsterHeight(entity.id % 5) * geo.scale
        val k = EntityScale.monsterScale(techIndex, targetH)
        val drawW = Tech001Tables.MON_CANVAS_W[techIndex] * k
        val drawH = Tech001Tables.MON_CANVAS_H[techIndex] * k
        val feetOffset = Tech001Tables.MON_PIVOT_Y[techIndex] * k

        val feetX = (sx + m.shakePx * geo.scale).roundToInt()
        val feetY = (sy + m.bouncePx * geo.scale).roundToInt()

        // ---- 접지 그림자(별도 레이어)
        val shadow = tech.monsterShadow(techIndex, dir, pose, frame)
        if (shadow != null) {
            val shW = shadow.width * k
            val shH = shadow.height * k
            rect.set(feetX - shW / 2f, feetY - 2f * k, feetX + shW / 2f, feetY - 2f * k + shH)
            charPaint.alpha = (150 * m.alpha).toInt().coerceIn(0, 255)
            canvas.drawBitmap(shadow, null, rect, charPaint)
            charPaint.alpha = 255
        }

        if (isTarget) {
            stroke.color = HudTokens.withAlpha(HudTokens.DANGER, 0.9f)
            stroke.strokeWidth = tp(2f)
            rect.set(feetX - drawW * 0.24f, feetY - tp(7f), feetX + drawW * 0.24f, feetY + tp(7f))
            canvas.drawOval(rect, stroke)
        }

        val bmp = tech.monsterFrame(techIndex, dir, pose, frame)
        if (bmp != null) {
            rect.set(feetX - drawW / 2f, feetY - feetOffset, feetX + drawW / 2f, feetY - feetOffset + drawH)
            charPaint.alpha = (255 * m.alpha).toInt().coerceIn(0, 255)
            val flashing = nowMs < rec.hitFlashUntil
            if (flashing) {
                charPaint.colorFilter = PorterDuffColorFilter(
                    HudTokens.withAlpha(HudTokens.WHITE, 0.75f),
                    PorterDuff.Mode.SRC_ATOP,
                )
            }
            canvas.drawBitmap(bmp, null, rect, charPaint)
            if (flashing) charPaint.colorFilter = null
            charPaint.alpha = 255
        }

        val nameY = feetY - feetOffset - tp(4f)
        drawNameplate(canvas, entity, rec, feetX.toFloat(), nameY, false, isTarget)
    }

    private fun drawLegacyEntity(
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

        val bmp = frameBitmap(entity, m, stateName, elapsed, isSelf)

        // 표시 크기 정규화: 캔버스 크기가 아니라 **목표 높이**에 맞춰 그린다(EntityScale).
        val targetH = EntityScale.heightFor(entity.kind, entity.id % 5) * geo.scale
        val drawH: Float
        val drawW: Float
        val feetOffset: Float
        if (bmp != null) {
            val isChar = entity.kind == 0
            val canvasH = bmp.height.toFloat().coerceAtLeast(1f)
            val k = if (isChar) {
                // 캐릭터는 **납품 캔버스 높이**에 대한 비율(12.5%)로 그린다 — 80×120 이든 96×144 던
                // 화면 높이는 항상 같고, 캔버스만 바뀌면 이 계산이 그대로 따라간다.
                targetH / canvasH
            } else {
                val bounds = spriteBounds(entity)
                val visible = (bounds[1] - bounds[0]).coerceAtLeast(1)
                targetH / visible
            }
            drawH = bmp.height * k
            drawW = bmp.width * k
            feetOffset = if (isChar) canvasH * EntityScale.CHAR_FEET_RATIO * k else spriteBounds(entity)[1] * k
        } else {
            drawH = targetH
            drawW = targetH * EntityScale.CHAR_ASPECT
            feetOffset = drawH
        }

        val bounce = (m.bouncePx * geo.scale).roundToInt()
        val shake = (m.shakePx * geo.scale).roundToInt()
        val feetX = (sx + shake).roundToInt()
        val feetY = (sy + bounce).roundToInt()

        // ---- 그림자(발밑 타원)
        // 부드러운 타원 그림자(알파 그라디언트) — 하드 엣지 없음.
        val shW = drawW * 1.05f * m.shadowScale
        val shH = (drawH * 0.30f).coerceAtLeast(tp(10f)) * m.shadowScale
        // 2026-12-09 리니지1 판독: 접지 그림자는 발밑 정중심이 아니라 **좌하단으로 기운 타원**
        // (원작 오프셋 좌 -8~-18px · 강도 0.03~0.06, 우리 이전 0.026 → 0.055).
        val shOffX = -drawW * 0.16f
        val shOffY = drawH * 0.03f
        shadowRect.set(
            feetX - shW / 2f + shOffX,
            feetY - shH * 0.42f + shOffY,
            feetX + shW / 2f + shOffX,
            feetY + shH * 0.58f + shOffY,
        )
        softPaint.alpha = (168 * m.alpha).toInt().coerceIn(0, 255)
        canvas.drawBitmap(shadowBitmap, null, shadowRect, softPaint)
        softPaint.alpha = 255

        if (isTarget) {
            stroke.color = HudTokens.withAlpha(HudTokens.DANGER, 0.9f)
            stroke.strokeWidth = tp(2f)
            rect.set(feetX - drawW * 0.38f, feetY - shH * 0.5f, feetX + drawW * 0.38f, feetY + shH * 0.5f)
            canvas.drawOval(rect, stroke)
        }

        if (bmp != null) {
            val left = feetX - drawW / 2f
            val top = feetY - feetOffset
            rect.set(left, top, left + drawW, top + drawH)
            spritePaint.alpha = (255 * m.alpha).toInt().coerceIn(0, 255)
            // 피격 명멸: 대상이 맞은 80ms 동안만 획색으로 달아오른다(전면 플래시 없음).
            val flashing = nowMs < rec.hitFlashUntil
            if (flashing) {
                spritePaint.colorFilter = PorterDuffColorFilter(
                    HudTokens.withAlpha(HudTokens.WHITE, 0.75f),
                    PorterDuff.Mode.SRC_ATOP,
                )
            }
            canvas.drawBitmap(bmp, null, rect, spritePaint)
            if (flashing) spritePaint.colorFilter = null
            spritePaint.alpha = 255
        } else {
            // 폴백: 기존 8방향 스프라이트(모션 프레임이 없을 때만)
            drawFallbackSprite(canvas, entity, m, feetX, feetY, isSelf)
        }

        // ---- 이름표
        val nameY = feetY - drawH - tp(4f)
        drawNameplate(canvas, entity, rec, feetX.toFloat(), nameY, isSelf, isTarget)

        // 몬스터 머리 위 HP 바는 **없앴다**(상단 대상 카드와 중복). 선택된 대상만 이름표가
        // 금색으로 강조되고, 수치는 대상 카드가 보여 준다.
    }

    private fun drawNameplate(
        canvas: Canvas,
        entity: RenderEntity,
        rec: Rec,
        x: Float,
        y: Float,
        isSelf: Boolean,
        isTarget: Boolean,
    ) {
        val nameColor = when {
            isTarget -> HudTokens.GOLD_LIGHT
            isSelf -> HudTokens.GOLD_LIGHT
            entity.kind == 1 -> HudTokens.DANGER
            entity.kind >= 2 -> HudTokens.GOLD_LIGHT
            else -> HudTokens.WHITE
        }
        val base = if (entity.kind == 1 || entity.kind >= 2) entity.name else "Lv.${entity.level} ${entity.name}"
        val title = if (isTarget) "▶ $base" else base
        textPaint.textSize = tp(13f)
        textPaint.textAlign = Paint.Align.CENTER
        val maxNameW = geo.tilePx * 3f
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
            entity.kind >= 2 -> sprites.npcSprite(npcSpriteIndex(entity))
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
        // 그리는 크기(tp(13f))와 같은 크기로 재서 잘라야 잘린 글자가 그대로 보인다.
        textPaint.textSize = tp(13f)
        rec.nameText = TextClip.ellipsize(title, maxW) { textPaint.measureText(it) }
        return rec.nameText
    }

    private var lastSelfHp = -1
    private var lastStepSeq = 0L

    // ------------------------------------------------------------------ 데미지·회복 수치

    /** 떠오르는 수치 1개(재사용 풀). 값이 아니라 **글자**를 들고 있어 MISS·EXP·골드도 같은 길로 난다. */
    private class FloatNum {
        var active = false
        var wx = 0f
        var wy = 0f
        var startMs = 0L
        var text = ""
        var kind = 0
        var rise = 1f
    }

    private val floatNums = Array(32) { FloatNum() }

    /** 수치 종류 — 색과 크기가 다르다. */
    private val KIND_DAMAGE = 0
    private val KIND_CRIT = 1
    private val KIND_HEAL = 2
    private val KIND_MISS = 3
    private val KIND_GAIN = 4
    private val KIND_SELF_HIT = 5

    private fun spawnFloat(nowMs: Long, wx: Float, wy: Float, text: String, kind: Int, rise: Float = 1f) {
        var slot: FloatNum? = null
        for (n in floatNums) {
            if (!n.active) {
                slot = n
                break
            }
        }
        val n = slot ?: floatNums.minByOrNull { it.startMs } ?: return
        n.active = true
        n.wx = wx
        n.wy = wy
        n.startMs = nowMs
        n.text = text
        n.kind = kind
        n.rise = rise
    }

    private fun spawnNumber(nowMs: Long, wx: Float, wy: Float, value: Int, toSelf: Boolean, critical: Boolean = false) {
        if (value <= 0) return
        spawnFloat(
            nowMs, wx, wy, value.toString(),
            when {
                critical -> KIND_CRIT
                toSelf -> KIND_SELF_HIT
                else -> KIND_DAMAGE
            },
            rise = if (critical) 1.25f else 1f,
        )
    }

    private fun drawFloatingNumbers(canvas: Canvas, nowMs: Long) {
        for (n in floatNums) {
            if (!n.active) continue
            val e = (nowMs - n.startMs) / NUMBER_MS
            if (e >= 1f) {
                n.active = false
                continue
            }
            val sx = worldToScreenX(n.wx, n.wy)
            val sy = worldToScreenY(n.wx, n.wy) - tp(28f) - e * tp(34f) * n.rise
            val alpha = if (e < 0.55f) 1f else (1f - (e - 0.55f) / 0.45f).coerceIn(0f, 1f)
            textPaint.textAlign = Paint.Align.CENTER
            val size = when (n.kind) {
                KIND_CRIT -> 22
                KIND_GAIN -> 12
                else -> if (n.text.length >= 3) 17 else 15
            }
            textPaint.textSize = tp(size.toFloat())
            val color = when (n.kind) {
                KIND_CRIT -> HudTokens.GOLD_LIGHT
                KIND_HEAL -> HudTokens.EXP
                KIND_MISS -> HudTokens.MUTED
                KIND_GAIN -> HudTokens.GOLD_LIGHT
                KIND_SELF_HIT -> HudTokens.DANGER
                else -> HudTokens.PAPER
            }
            textPaint.color = HudTokens.withAlpha(HudTokens.INK, 0.85f * alpha)
            canvas.drawText(n.text, sx + 1.5f, sy + 1.5f, textPaint)
            textPaint.color = HudTokens.withAlpha(color, alpha)
            canvas.drawText(n.text, sx, sy, textPaint)
        }
    }

    // ------------------------------------------------------------------ 서버 전투 결과 소비

    /**
     * 140 `CombatEvent` / 149 `MvpEffect` 의 대상 1건을 화면 사건으로 바꿔다.
     * 수치·피격 모션·스파크·소리를 **한 곳에서** 내므로 같은 피해에 두 번 그리는 일이 없다.
     */
    private fun consumeCombat(state: GameState, fx: FxState, nowMs: Long) {
        combatIn.clear()
        if (state.drainCombat(combatIn) == 0) return
        val selfId = state.self?.entityId ?: -1
        lastCombatAtMs = nowMs
        for (p in combatIn) {
            val entity = state.entity(p.targetId)
            val rec = recs[p.targetId]
            val wx = entity?.mover?.x(nowMs) ?: rec?.x?.takeIf { !it.isNaN() } ?: camX
            val wy = entity?.mover?.y(nowMs) ?: rec?.y?.takeIf { !it.isNaN() } ?: camY

            if (p.heal) {
                if (p.damage > 0) spawnFloat(nowMs, wx, wy, "+${p.damage}", KIND_HEAL)
                if (rec != null) rec.lastHp = p.hpLeft
                if (p.targetId == selfId && p.damage > 0) onSfx?.invoke("sfx-24-heal", 1f)
                continue
            }
            if (p.miss) {
                spawnFloat(nowMs, wx, wy, "MISS", KIND_MISS)
                continue
            }
            val toSelf = p.targetId == selfId
            spawnNumber(nowMs, wx, wy, p.damage, toSelf, p.critical)
            if (rec != null) {
                rec.lastHp = p.hpLeft
                rec.hitFlashUntil = nowMs + HIT_FLASH_MS
                if (p.hpLeft > 0) rec.motion.startHit(nowMs) else rec.motion.startDeath(nowMs)
            }
            if (p.damage > 0 && !toSelf) {
                // 내 피격 스파크는 drawVfx 의 fx.selfHit 경로가 한 번만 낸다(중복 금지).
                spawnFx("hit_spark", nowMs, wx, wy, 90f, 1f)
                onSfx?.invoke(
                    when {
                        toSelf -> "sfx-07-hurt"
                        entity?.kind == 1 -> "sfx-26-monster-hurt"
                        else -> "sfx-03-hit"
                    },
                    0.9f,
                )
            }
            if (toSelf) {
                fx.selfHit(nowMs)
                cam.impulse(2.4f, 80L, nowMs)
            }
            if (p.killed) {
                onSfx?.invoke("sfx-27-monster-death", 0.9f)
                cam.impulse(1.6f, 70L, nowMs)
            }
        }
    }

    /** 경험치·골드가 늘었을 때 내 발 위에 짧게 알린다("＋12 EXP · ＋3 G"). */
    private fun consumeGains(state: GameState, nowMs: Long) {
        gainsIn.clear()
        if (state.drainGains(gainsIn) == 0) return
        val me = state.self ?: return
        val wx = me.mover.x(nowMs)
        val wy = me.mover.y(nowMs)
        var goldPlayed = false
        for (gain in gainsIn) {
            val text = buildString {
                if (gain.exp > 0) append("+").append(gain.exp).append(" EXP")
                if (gain.gold > 0L) {
                    if (isNotEmpty()) append(" · ")
                    append("+").append(gain.gold).append(" G")
                }
            }
            if (text.isEmpty()) continue
            spawnFloat(nowMs, wx, wy, text, KIND_GAIN, rise = 1.7f)
            if (gain.gold > 0L && !goldPlayed) {
                goldPlayed = true
                onSfx?.invoke("sfx-11-gold", 0.6f)
            }
        }
    }

    /** 레벨업 — 한 번만 빛기둥·종소리·배너를 낸다. */
    private fun checkLevelUp(state: GameState, nowMs: Long) {
        val at = state.levelUpAtMs
        if (at <= 0L || at == lastLevelUpSeen) return
        lastLevelUpSeen = at
        levelUpBannerUntil = nowMs + 2_600L
        val me = state.self ?: return
        spawnFx("levelup_pillar", nowMs, me.mover.x(nowMs), me.mover.y(nowMs), 90f, 1f)
        onSfx?.invoke("sfx-06-levelup", 1f)
        cam.impulse(1.2f, 120L, nowMs)
    }

    /** 레벨업 배너 — 화면 위 1/4 지점에 금색 한 줄. */
    private fun drawLevelUpBanner(canvas: Canvas, state: GameState, nowMs: Long) {
        if (nowMs >= levelUpBannerUntil) return
        val left = levelUpBannerUntil - nowMs
        val alpha = (left / 600f).coerceIn(0f, 1f)
        val level = if (state.levelUpLevel > 0) state.levelUpLevel else state.self?.level ?: 0
        val label = "레벨 업!  Lv $level"
        textPaint.textSize = tp(HudTokens.TYPE_SUBTITLE.toFloat())
        textPaint.textAlign = Paint.Align.CENTER
        val cy = (geo.screenH * 0.24f).roundToInt()
        val w = textPaint.measureText(label) + tp(72f)
        val r = IntRect((geo.screenW / 2 - w / 2).roundToInt(), cy - tp(34f).toInt(),
            (geo.screenW / 2 + w / 2).roundToInt(), cy + tp(12f).toInt())
        panel(canvas, r, "panel-alert-combat", (alpha * 255).toInt().coerceIn(0, 255))
        text(canvas, label, geo.screenW / 2f, cy.toFloat(), HudTokens.TYPE_SUBTITLE,
            HudTokens.withAlpha(HudTokens.GOLD_LIGHT, alpha), Paint.Align.CENTER, serif = true, shadow = true)
    }

    /**
     * 사망 오버레이 — 화면을 어둡게 덮고 이유·패밌티·남은 시간·부활 버튼을 보여 준다.
     * 입력은 [GameSurfaceView] 가 `deathButtonRect` 안의 터치만 받는다.
     */
    private fun drawDeathOverlay(canvas: Canvas, state: GameState, nowMs: Long) {
        if (!state.dead) return
        val s = geo.scale
        fill.shader = null
        fill.color = HudTokens.withAlpha(HudTokens.INK, 0.62f)
        canvas.drawRect(0f, 0f, geo.screenW.toFloat(), geo.screenH.toFloat(), fill)

        val card = geo.deathPanelRect
        panel(canvas, card, "panel-alert-combat")
        stroke.color = HudTokens.withAlpha(HudTokens.DANGER, 0.85f)
        stroke.strokeWidth = tp(2f)
        canvas.drawRect(card.left.toFloat(), card.top.toFloat(), card.right.toFloat(), card.bottom.toFloat(), stroke)

        text(canvas, "쓰러섰다", card.centerX.toFloat(), card.top + (64 * s), HudTokens.TYPE_TITLE,
            HudTokens.DANGER, Paint.Align.CENTER, serif = true, shadow = true)
        val killer = state.deathKiller.ifBlank { "알 수 없는 손" }
        text(canvas, clipped("$killer 에게 쓰러섰다", card.width - (72 * s), HudTokens.TYPE_BODY),
            card.centerX.toFloat(), card.top + (104 * s), HudTokens.TYPE_BODY, HudTokens.PAPER, Paint.Align.CENTER, shadow = true)
        if (state.deathPenaltyExp > 0) {
            text(canvas, "경험치 -${formatNumber(state.deathPenaltyExp.toLong())}",
                card.centerX.toFloat(), card.top + (132 * s), HudTokens.TYPE_CAPTION, HudTokens.MUTED, Paint.Align.CENTER, shadow = true)
        }
        val left = state.respawnInSeconds(nowMs)
        text(canvas,
            if (left > 0) "${left}초 뒤 저절로 일어난다" else "곧 일어난다",
            card.centerX.toFloat(), card.top + (160 * s), HudTokens.TYPE_CAPTION, HudTokens.GOLD_LIGHT,
            Paint.Align.CENTER, shadow = true)

        val button = geo.deathButtonRect
        panel(canvas, button, "panel-tooltip-inventory")
        stroke.color = HudTokens.GOLD_LIGHT
        stroke.strokeWidth = tp(2f)
        canvas.drawRect(button.left.toFloat(), button.top.toFloat(), button.right.toFloat(), button.bottom.toFloat(), stroke)
        text(canvas, "지금 일어난다", button.centerX.toFloat(), button.centerY + tp(6f), HudTokens.TYPE_BODY,
            HudTokens.GOLD_LIGHT, Paint.Align.CENTER, serif = true, shadow = true)
    }

    private var vignetteShader: Shader? = null
    private var vignetteW = 0
    private var vignetteH = 0

    private fun hurtVignetteShader(): Shader? {
        if (vignetteShader != null && vignetteW == geo.screenW && vignetteH == geo.screenH) return vignetteShader
        if (geo.screenW <= 0 || geo.screenH <= 0) return null
        vignetteW = geo.screenW
        vignetteH = geo.screenH
        val w = geo.screenW.toFloat()
        val h = geo.screenH.toFloat()
        vignetteShader = RadialGradient(
            w / 2f, h / 2f, max(w, h) * 0.72f,
            intArrayOf(0x00000000, 0x00000000, HudTokens.withAlpha(HudTokens.DANGER, 0.55f)),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )
        return vignetteShader
    }

    /** 내가 맞았을 때 화면 둘레만 붉게 물든다(원작은 전면 플래시를 쓰지 않는다). */
    private fun drawHurtVignette(canvas: Canvas, fx: FxState, nowMs: Long) {
        val at = fx.selfHitAtMs
        if (at <= 0L) return
        val elapsed = nowMs - at
        if (elapsed < 0L || elapsed > HURT_VIGNETTE_MS) return
        val shader = hurtVignetteShader() ?: return
        fill.shader = shader
        fill.alpha = ((1f - elapsed / HURT_VIGNETTE_MS.toFloat()) * 255).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, geo.screenW.toFloat(), geo.screenH.toFloat(), fill)
        fill.shader = null
        fill.alpha = 255
    }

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
            spawnFx(SkillCatalog.attackVfx(selfClassIndex), nowMs, self?.x ?: camX, self?.y ?: camY, fx.attackAngleDeg, 1f)
        }
        if (fx.skillAtMs != lastSkillAtMs) {
            lastSkillAtMs = fx.skillAtMs
            val spec = SkillCatalog.forClass(selfClassIndex).getOrNull(fx.skillIndex)
            val self = recs[selfEntityId]
            // 대상 스킬은 대상 발밑에서, 자기·범위 스킬은 내 발밑에서 터진다(FxState 가 좌표를 정한다).
            val x = if (!fx.skillTargetX.isNaN()) fx.skillTargetX else (self?.x ?: camX)
            val y = if (!fx.skillTargetY.isNaN()) fx.skillTargetY else (self?.y ?: camY)
            if (spec != null) spawnFx(spec.vfx, nowMs, x, y, fx.attackAngleDeg, 1f)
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
            var sx = worldToScreenX(slot.x, slot.y)
            val sy = worldToScreenY(slot.x, slot.y)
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
        // 스킬 발동 섬광: 원작은 화면을 하얗게 밝히지 않는다(발광은 스킬 이펙트에만 붙는다).
        // 이전 0.32·120ms 전면 백색 → 0.16·80ms 금빛으로 줄였다.
        if (fx.flashAtMs > 0 && flashElapsed in 0..80) {
            val a = ((1f - flashElapsed / 80f) * 0.16f * 255).toInt().coerceIn(0, 255)
            fill.shader = null
            fill.color = HudTokens.withAlpha(HudTokens.GOLD_LIGHT, a / 255f)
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

    /**
     * 전투 중인가 — 최근 4초 안에 공격했거나 6타일 안에 몬스터가 있다.
     * 프로필 흐림과 BGM 덕킹의 공통 조건이다.
     */
    private fun combatActive(state: GameState, nowMs: Long): Boolean {
        if (lastAttackAtMs > 0L && nowMs - lastAttackAtMs < COMBAT_HOLD_MS) return true
        if (lastSkillAtMs > 0L && nowMs - lastSkillAtMs < COMBAT_HOLD_MS) return true
        val me = state.self ?: return false
        for (e in state.entities) {
            if (e.kind != 1) continue
            if (chebyshev(me.mover.toX, me.mover.toY, e.mover.toX, e.mover.toY) <= COMBAT_RANGE_TILES) return true
        }
        return false
    }

    private fun drawHud(canvas: Canvas, state: GameState, input: InputState, fx: FxState, nowMs: Long, fps: Int, dropped: Int) {
        val me = state.self ?: return
        selfEntityId = me.entityId
        // 전투 중에는 시야를 가리는 상단 프로필·하단 채팅 바를 45%로 흐린다.
        // (레이아웃 계약 면적은 그대로 — 체감 점유감만 낮춘다. 2026-12-09 리니지1 판독)
        // 각 패널 크기만큼만 오프스크린 레이어를 쓴다(전체 화면 layer 는 프레임 비용이 크다).
        val fighting = combatActive(state, nowMs)
        if (fighting) {
            val alpha = (255 * COMBAT_HUD_ALPHA).toInt()
            hudLayerRect.set(
                geo.profileRect.left.toFloat(), geo.profileRect.top.toFloat(),
                geo.profileRect.right.toFloat(), geo.profileRect.bottom.toFloat(),
            )
            var layer = canvas.saveLayerAlpha(hudLayerRect, alpha)
            drawProfile(canvas, state)
            canvas.restoreToCount(layer)
            hudLayerRect.set(
                geo.chatRect.left.toFloat(), geo.chatRect.top.toFloat(),
                geo.chatRect.right.toFloat(), geo.chatRect.bottom.toFloat(),
            )
            layer = canvas.saveLayerAlpha(hudLayerRect, alpha)
            drawChat(canvas, state, input.chatExpanded)
            canvas.restoreToCount(layer)
        } else {
            drawProfile(canvas, state)
            drawChat(canvas, state, input.chatExpanded)
        }
        drawMinimap(canvas, state)
        drawQuickSlots(canvas, state, input)
        drawExpBar(canvas, state, me)
        drawActionButtons(canvas, state, input, nowMs)
        drawTargetCard(canvas, state)
        drawMenuTrigger(canvas, input)
        if (input.menuOpen) drawDropdown(canvas, input)
        drawLevelUpBanner(canvas, state, nowMs)
        drawNotice(canvas, state, nowMs)
        // 계측 줄은 디버그 빌드에서만(릴리스 화면에 진단 텍스트를 남기지 않는다).
        if (BuildConfig.DEBUG) drawStatusLine(canvas, state, fps, dropped)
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
        // 초상화(2차 납품 전 임시): 내 캐릭터 모션 프레임의 머리 부분을 잘라 넣는다.
        val face = portrait()
        if (face != null) {
            iconRect.set(badge.left + 2f, badge.top + 2f, badge.right - 2f, badge.bottom - 2f)
            canvas.save()
            canvas.clipRect(iconRect)
            spritePaint.alpha = 255
            canvas.drawBitmap(face, null, iconRect, spritePaint)
            canvas.restore()
        }
        stroke.color = HudTokens.PANEL_EDGE
        stroke.strokeWidth = tp(2f)
        canvas.drawRect(badge.left.toFloat(), badge.top.toFloat(), badge.right.toFloat(), badge.bottom.toFloat(), stroke)
        stroke.color = HudTokens.GOLD_LIGHT
        stroke.strokeWidth = tp(1f)
        canvas.drawRect(badge.left + 3f, badge.top + 3f, badge.right - 3f, badge.bottom - 3f, stroke)
        // 레벨은 초상화 오른쪽 아래 작은 금색 배지로.
        val lb = IntRect(badge.right - (26 * s).roundToInt(), badge.bottom - (20 * s).roundToInt(), badge.right, badge.bottom)
        fill.color = HudTokens.withAlpha(HudTokens.INK, 0.85f)
        canvas.drawRect(lb.left.toFloat(), lb.top.toFloat(), lb.right.toFloat(), lb.bottom.toFloat(), fill)
        stroke.color = HudTokens.GOLD_LIGHT
        stroke.strokeWidth = tp(1f)
        canvas.drawRect(lb.left.toFloat(), lb.top.toFloat(), lb.right.toFloat(), lb.bottom.toFloat(), stroke)
        text(canvas, me.level.toString(), lb.centerX.toFloat(), lb.bottom - tp(3f), HudTokens.TYPE_CAPTION, HudTokens.GOLD_LIGHT, Paint.Align.CENTER, shadow = true)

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

    // ---- 앰비언트 레이어(따뜻한 갈색 틴트 + 안개 + 비네트)

    private val tintPaint = Paint()
    private val fogPaint = Paint().apply { isFilterBitmap = true }
    private var vignetteBitmap: Bitmap? = null
    private var vignetteKey = 0

    /** 비네트(가장자리 어둡게) — 뷰포트가 바뀔 때만 다시 만든다. */
    private fun vignette(w: Int, h: Int): Bitmap? {
        if (w <= 0 || h <= 0) return null
        val key = w * 100000 + h
        vignetteBitmap?.let { if (vignetteKey == key) return it }
        val bmp = Bitmap.createBitmap(w.coerceAtMost(640), h.coerceAtMost(360), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint().apply {
            shader = RadialGradient(
                bmp.width / 2f, bmp.height / 2f, kotlin.math.hypot(bmp.width / 2f, bmp.height / 2f) * 0.95f,
                intArrayOf(0x00000000, 0x00000000, 0x40000000, 0x70000000),
                floatArrayOf(0f, 0.55f, 0.85f, 1f), Shader.TileMode.CLAMP,
            )
        }
        c.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), p)
        vignetteBitmap = bmp
        vignetteKey = key
        return bmp
    }

    /**
     * 리니지1 톤(따뜻한 갈색회색·높은 명도)에 맞추는 전면 레이어.
     * 단, **검수는 이 레이어를 끈 상태에서도 기준을 만족해야 한다** — 틴트로 수치를 맞추는 것은 금지.
     */
    private fun drawAmbience(canvas: Canvas, nowMs: Long, mapId: Int) {
        val w = geo.screenW.toFloat()
        val h = geo.screenH.toFloat()
        // 1) 따뜻한 갈색 틴트(아주 낮은 알파)
        tintPaint.shader = null
        tintPaint.color = if (mapId == 3) 0x14201810 else 0x123A2A18
        canvas.drawRect(0f, 0f, w, h, tintPaint)
        // 2) 안개: 아래에서 위로 옅어지는 두 겹(천천히 흐른다)
        val t = (nowMs % 12000L) / 12000f
        for (i in 0 until 2) {
            val y = h * (0.55f + 0.12f * i) + (h * 0.03f) * kotlin.math.sin((t + i * 0.5f) * 6.2832f)
            tintPaint.shader = LinearGradient(
                0f, y - h * 0.18f, 0f, y + h * 0.22f,
                intArrayOf(0x00000000, if (i == 0) 0x14C8B49A else 0x0FC8B49A, 0x00000000),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, y - h * 0.18f, w, y + h * 0.22f, tintPaint)
        }
        tintPaint.shader = null
        // 3) 비네트
        vignette(w.toInt(), h.toInt())?.let { canvas.drawBitmap(it, null, RectF(0f, 0f, w, h), softPaint) }
    }

    // ---- 미니맵(대륙 256×192) + 임무 통합 패널

    private var miniBase: Bitmap? = null
    private var miniBaseWorld: WorldData? = null

    /** 대륙 지형 1px=1타일 비트맵(1회 생성, 패널에 확대해 그린다). */
    private fun minimapBase(w: WorldData): Bitmap? {
        if (miniBase != null && miniBaseWorld === w) return miniBase
        val bmp = Bitmap.createBitmap(w.width, w.height, Bitmap.Config.ARGB_8888)
        val px = IntArray(w.width * w.height)
        for (i in px.indices) px[i] = MINIMAP_COLOR.getOrElse(w.grid[i]) { 0xFF202020.toInt() } or 0xFF000000.toInt()
        bmp.setPixels(px, 0, w.width, 0, 0, w.width, w.height)
        miniBase = bmp
        miniBaseWorld = w
        return bmp
    }

    private fun drawMinimap(canvas: Canvas, state: GameState) {
        val r = geo.minimapRect
        panel(canvas, r, "panel-minimap-stat")
        val s = geo.scale
        val me = state.self
        val world = WorldData.current

        val tx = me?.mover?.toX?.toInt() ?: world?.spawnX ?: 128
        val ty = me?.mover?.toY?.toInt() ?: world?.spawnY ?: 140
        val regionName = world?.regionNameAt(tx, ty) ?: WorldMap.name(me?.mapId ?: 1)
        text(canvas, regionName, r.centerX.toFloat(), r.top + (26 * s), HudTokens.TYPE_BODY, HudTokens.PAPER, Paint.Align.CENTER, serif = true, shadow = true)

        // 대륙 지도(가로 172, 세로 129 = 4:3, 시드 비율 256:192 와 동일)
        val mapW = (172 * s).roundToInt()
        val mapH = (mapW * 3 / 4)
        val mapLeft = r.centerX - mapW / 2
        val mapTop = r.top + (46 * s).roundToInt()
        val base = world?.let { minimapBase(it) }
        if (base != null) {
            iconRect.set(mapLeft.toFloat(), mapTop.toFloat(), (mapLeft + mapW).toFloat(), (mapTop + mapH).toFloat())
            canvas.save()
            canvas.clipRect(iconRect)
            spritePaint.alpha = 255
            canvas.drawBitmap(base, null, iconRect, spritePaint)
            // 지역 경계
            stroke.strokeWidth = max(1f, tp(1f))
            stroke.color = HudTokens.withAlpha(HudTokens.GOLD_LIGHT, 0.35f)
            for (rg in world.regions) {
                val l = mapLeft + rg.x * mapW / world.width
                val t = mapTop + rg.y * mapH / world.height
                val rr = mapLeft + (rg.x + rg.w) * mapW / world.width
                val bb = mapTop + (rg.y + rg.h) * mapH / world.height
                canvas.drawRect(l.toFloat(), t.toFloat(), rr.toFloat(), bb.toFloat(), stroke)
            }
            // 포털
            fill.shader = null
            for (pt in world.portals) {
                val px = mapLeft + pt.fromX * mapW / world.width
                val py = mapTop + pt.fromY * mapH / world.height
                fill.color = HudTokens.GOLD_LIGHT
                canvas.drawCircle(px.toFloat(), py.toFloat(), max(1.5f, tp(1.5f)), fill)
            }
            // 내 위치
            val sx = mapLeft + tx * mapW / world.width
            val sy = mapTop + ty * mapH / world.height
            fill.color = HudTokens.WHITE
            canvas.drawCircle(sx.toFloat(), sy.toFloat(), max(2f, tp(2.5f)), fill)
            stroke.color = HudTokens.DANGER
            stroke.strokeWidth = max(1f, tp(1.2f))
            canvas.drawCircle(sx.toFloat(), sy.toFloat(), max(3f, tp(4.5f)), stroke)
            canvas.restore()
            stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.6f)
            stroke.strokeWidth = max(1f, tp(1f))
            canvas.drawRect(iconRect, stroke)
        }

        // 구분선 + 지역/임무 2줄
        val divY = r.top + (232 * s).roundToInt()
        stroke.color = HudTokens.withAlpha(HudTokens.PANEL_EDGE, 0.55f)
        stroke.strokeWidth = tp(1f)
        canvas.drawLine((r.left + 12 * s).toFloat(), divY.toFloat(), (r.right - 12 * s).toFloat(), divY.toFloat(), stroke)
        val region = world?.regionAt(tx, ty)
        text(canvas, if (region != null) "${world?.name ?: ""} · ${WorldData.kindLabel(region.kind)}" else (world?.name ?: ""),
            r.left + (12 * s), r.top + (252 * s), HudTokens.TYPE_CAPTION, HudTokens.MUTED)
        val portal = world?.portalNear(tx, ty, 3)
        val monsters = state.entities.count { it.kind == 1 }
        val line = when {
            portal != null -> "포털 ${portal.label} · ${portal.toRegion}"
            monsters > 0 -> "주변 몬스터 ${monsters}마리"
            else -> "주변 몬스터 없음"
        }
        text(canvas, line, r.left + (12 * s), r.top + (272 * s), HudTokens.TYPE_CAPTION,
            if (portal != null) HudTokens.GOLD_LIGHT else if (monsters > 0) HudTokens.PAPER else HudTokens.MUTED)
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

    // ---- 퀵슬롯 8칸: 소지품(111·112)의 소모품으로 채워진다. 빈 칸은 점선.

    private fun actionIcon(index: Int): Bitmap? {
        skillIcons.getOrNull(index)?.let { return it }
        val spec = SkillCatalog.forClass(selfClassIndex).getOrNull(index) ?: return null
        val bmp = ui.skillIcon(spec.iconFile)
        if (index in skillIcons.indices) skillIcons[index] = bmp
        return bmp
    }

    private fun drawQuickSlots(canvas: Canvas, state: GameState, input: InputState) {
        val bar = state.quickSlots
        val dimmed = state.dead || state.npcDialog != null
        for (i in 0 until LayoutContract.QUICK_COUNT) {
            val r = geo.quickRects[i]
            val isPressed = pressed(input, HudTarget.QUICKSLOT, i)
            val item = bar.slot(i)
            val filled = item?.filled == true
            val slot = ui.slot(
                when {
                    isPressed -> "selected"
                    filled -> "equipped"
                    else -> "empty"
                },
            )
            if (slot != null) {
                rect.set(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
                canvas.drawBitmap(slot, null, rect, spritePaint)
            } else {
                fill.color = HudTokens.INK
                canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), fill)
            }
            if (filled) {
                itemIcon(item!!.iconIndex)?.let { bmp ->
                    drawIconIn(canvas, bmp, r.inset(px(10), px(10)), if (dimmed) 140 else 255)
                }
            } else {
                drawDashedRect(canvas, r.inset(px(14), px(14)))
            }
            text(canvas, "${i + 1}", r.left + (6 * geo.scale), r.top + (16 * geo.scale), HudTokens.TYPE_CAPTION,
                if (filled) HudTokens.GOLD_LIGHT else HudTokens.MUTED, shadow = true)
            if (filled) {
                // 수량은 서버가 준 값 그대로(111·112). 1개뿐이어도 보여 준다.
                text(canvas, "${item!!.quantity}", r.right - (6 * geo.scale), r.bottom - (5 * geo.scale),
                    HudTokens.TYPE_CAPTION, HudTokens.WHITE, Paint.Align.RIGHT, shadow = true)
            }
        }
    }

    /** 빈 슬롯 표시: 점선 사각형(빈 칸임을 한눈에). */
    private fun drawDashedRect(canvas: Canvas, r: IntRect) {
        stroke.color = HudTokens.withAlpha(HudTokens.MUTED, 0.55f)
        stroke.strokeWidth = max(1f, tp(1.5f))
        val dash = max(3f, tp(5f))
        val gap = max(2f, tp(4f))
        var x = r.left.toFloat()
        while (x < r.right) {
            val x2 = min(x + dash, r.right.toFloat())
            canvas.drawLine(x, r.top.toFloat(), x2, r.top.toFloat(), stroke)
            canvas.drawLine(x, r.bottom.toFloat(), x2, r.bottom.toFloat(), stroke)
            x += dash + gap
        }
        var y = r.top.toFloat()
        while (y < r.bottom) {
            val y2 = min(y + dash, r.bottom.toFloat())
            canvas.drawLine(r.left.toFloat(), y, r.left.toFloat(), y2, stroke)
            canvas.drawLine(r.right.toFloat(), y, r.right.toFloat(), y2, stroke)
            y += dash + gap
        }
    }

    private fun px(v: Int): Int = (v * geo.scale).roundToInt()

    private fun pressed(input: InputState, target: HudTarget, index: Int = 0): Boolean =
        input.pressedTarget == target && input.pressedIndex == index

    // ---- 경험치 바

    private fun drawExpBar(canvas: Canvas, state: GameState, me: m.eldarn.client.game.SelfInfo) {
        val r = geo.expRect
        // 서버 곡선(expToNext = round(60 × L^1.55)) 그대로 — 바와 숫자가 같은 기준을 쓴다.
        val need = m.eldarn.client.game.ExpCurve.expToNext(me.level)
        val ratio = m.eldarn.client.game.ExpCurve.ratio(me.exp, me.level)
        bar(canvas, r, ratio, "exp")
        val label = geo.expLabelRect
        val textValue = if (need > 0) {
            "EXP ${formatNumber(me.exp.toLong())} / ${formatNumber(need.toLong())}"
        } else {
            "EXP 최고 레벨"
        }
        text(canvas, textValue, label.right.toFloat(), label.bottom.toFloat(), HudTokens.TYPE_CAPTION,
            HudTokens.PAPER, Paint.Align.RIGHT, shadow = true)
    }

    // ---- 전투 버튼(원형)

    /**
     * 전투 버튼(스킬 3칸 + AUTO + 공격).
     * 스킬 칸은 **재사용 대기 부채꼴 + 남은 초 + MP 비용**을 함께 보여 준다.
     * MP 가 모자란 칸은 MP색 테두리로 표시하고 아이콘을 흐리게 한다(누르면 안내 문구가 뜨다).
     */
    private fun drawActionButtons(canvas: Canvas, state: GameState, input: InputState, nowMs: Long) {
        val disabled = input.menuOpen
        val specs = SkillCatalog.forClass(selfClassIndex)
        val me = state.self
        val dead = state.dead
        for (i in 0 until geo.skillCircles.size) {
            val c = geo.skillCircles[i]
            val spec = specs.getOrNull(i)
            val isPressed = pressed(input, HudTarget.SKILL, i)
            val leftMs = if (spec != null) state.cooldownLeftMs(spec.id, nowMs) else 0L
            val cooling = leftMs > 0L
            val noMp = spec != null && me != null && spec.mpCost > 0 && me.mp < spec.mpCost
            val edge = if (noMp) HudTokens.MP else HudTokens.PANEL_EDGE
            drawRoundButton(canvas, c, isPressed, disabled || cooling || dead, edge)

            val inset = px(12)
            val box = IntRect(c.cx - c.radius + inset, c.cy - c.radius + inset, c.cx + c.radius - inset, c.cy + c.radius - inset)
            val iconAlpha = when {
                disabled || dead -> (255 * HudTokens.ALPHA_DISABLED).toInt()
                cooling || noMp -> 150
                else -> 255
            }
            actionIcon(i)?.let { drawIconIn(canvas, it, box, iconAlpha) }

            // 재사용 대기 — 시계방향으로 남은 비율을 어둡게 덮고 가운데에 남은 초를 쓴다.
            if (cooling && spec != null) {
                val ratio = state.cooldownRatio(spec.id, spec.cooldownMs, nowMs)
                fill.shader = null
                fill.color = HudTokens.withAlpha(HudTokens.INK, 0.66f)
                rect.set(c.cx - c.radius.toFloat(), c.cy - c.radius.toFloat(), c.cx + c.radius.toFloat(), c.cy + c.radius.toFloat())
                canvas.drawArc(rect, -90f, 360f * ratio, true, fill)
                text(canvas, "${(leftMs + 999L) / 1000L}", c.cx.toFloat(), c.cy + tp(6f),
                    HudTokens.TYPE_BODY, HudTokens.WHITE, Paint.Align.CENTER, shadow = true)
            } else if (spec != null) {
                // MP 비용 — 모자라면 붉게.
                text(canvas, "${spec.mpCost}", c.cx.toFloat(), c.cy + tp(6f), HudTokens.TYPE_CAPTION,
                    HudTokens.withAlpha(if (noMp) HudTokens.DANGER else HudTokens.MP, 0.95f), Paint.Align.CENTER, shadow = true)
            }
            text(canvas, "${i + 1}", (c.cx - c.radius * 0.72f), (c.cy - c.radius * 0.52f), HudTokens.TYPE_CAPTION,
                HudTokens.GOLD_LIGHT, Paint.Align.CENTER, shadow = true)
        }
        val a = geo.autoCircle
        drawRoundButton(canvas, a, pressed(input, HudTarget.AUTO), disabled, HudTokens.MUTED)
        text(canvas, "AUTO", a.cx.toFloat(), a.cy + a.radius * 0.30f, HudTokens.TYPE_CAPTION, HudTokens.PAPER, Paint.Align.CENTER, shadow = true)
        glyphPaint.strokeWidth = tp(3f)
        glyphPaint.color = HudTokens.GOLD_LIGHT
        drawRefreshGlyph(canvas, a.cx.toFloat(), a.cy - a.radius * 0.28f, a.radius * 0.28f)

        val at = geo.attackCircle
        val attackPressed = pressed(input, HudTarget.ATTACK) || input.attackPressed
        drawRoundButton(canvas, at, attackPressed, disabled || dead, HudTokens.DANGER)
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
        // 서버 전투 거리(맨해튼)로 보여 준다 — 카드에 적힌 숫자가 곧 사거리 판정이다.
        val distance = m.eldarn.client.game.manhattan(me.mover.toX, me.mover.toY, entity.mover.toX, entity.mover.toY)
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
        canvas.drawText("Eldarn · 접속 대기", geo.screenW / 2f, geo.screenH / 2f, textPaint)
        textPaint.clearShadowLayer()
    }

    // ------------------------------------------------------------------ 좌표 변환·선택

    /** 화면 좌표 → 월드 타일(빈 땅 탭 이동용). */
    fun screenToWorld(x: Float, y: Float, camX: Float, camY: Float): android.graphics.PointF {
        if (techReady) {
            // 아이소 역투영: 화면 → (u,v). 카메라는 현재 프레임 값과 같다.
            val w = isoCam.unproject(x, y)
            return android.graphics.PointF(w[0], w[1])
        }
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
            if (techReady) {
                iso.drawGround(offscreen, tiles.ground(me.mapId), tiles.worldWidth, tiles.worldHeight,
                    isoCam, nowMs, geo.screenW, geo.screenH)
                iso.drawDecals(offscreen, isoCam)
            } else {
                tiles.drawTerrain(offscreen, me.mapId, camX, camY, geo.tilePx, geo.screenW, geo.cameraAnchorY, geo.screenH)
            }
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
