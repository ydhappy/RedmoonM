package m.eldarn.client.render

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import m.eldarn.client.game.MoveSpeed
import m.eldarn.client.game.NpcCatalog
import m.eldarn.client.game.NpcDialogAction
import m.eldarn.client.game.ShopState
import m.eldarn.client.game.ShopTab
import m.eldarn.client.game.chebyshev
import m.eldarn.client.game.manhattan
import m.eldarn.client.net.GameClient
import m.eldarn.client.protocol.ProtocolConstants
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * 게임 월드 화면.
 * SurfaceView + **Choreographer** 프레임 콜백(전용 HandlerThread)으로 60fps를 목표로 그린다.
 *
 * 입력 규칙
 *  - HUD 밖을 **끌면** 그 자리에 떠 있는 조이스틱(플로팅)이 생겨 8방향 이동한다.
 *    이동 속도는 정본 **4.0타일/초** 하나다(1타일/250ms). 크게 밀어도 속도는 같고,
 *    1.2초 이상 계속 움직이면 달리기 모션으로 바뀐다([m.eldarn.client.game.MoveSpeed]).
 *  - HUD 밖을 **짧게 탭**하면 기존대로 대상 선택/한 번 이동.
 *  - 메뉴는 우하단 트리거(88×88)로 열고, 바깥을 누르거나 뒤로가기로 닫는다.
 *    열려 있으면 공격·스킬 입력을 막고, 게임 틱·이동 입력은 그대로 돈다.
 */
class GameSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SurfaceView(context, attrs), SurfaceHolder.Callback {

    interface Actions {
        fun onWorldTap(worldX: Float, worldY: Float, entityId: Int?)

        fun onOpenChat()

        fun onOpenInventory()

        fun onOpenMenu()

        fun onOpenCharacter()

        fun onOpenSettings()

        /** 스킬 칸을 눌렀다 — 판정·전송·연출은 화면([GameSurfaceView])이 이미 마쳤다. 알림만 받는다. */
        fun onSkill(index: Int)

        /** 아직 열리지 않은 기능(스킬 창 등). */
        fun onSkillLocked()

        /** 스킬 창 — 지금 직업의 스킬 3종과 비용·쿨다운·사거리를 보여 준다. */
        fun onOpenSkillBook()

        /** 사망 팝업의 "지금 일어난다" — Respawn(60) 은 화면이 보낸 뒤 알린다. */
        fun onRespawn()

        fun onQuest()

        fun onGuild()

        fun onIconCommand(index: Int)

        fun onNotice(text: String)
    }

    private val input = InputState()
    private val fx = FxState()
    private val metrics = resources.displayMetrics
    private val sprites = SpriteBank(context.assets)
    private val uiArt = UiArt(context.assets)
    private val tileSet = TileSet(context.assets)
    private val motionBank = MotionBank(context.assets)
    private val vfxBank = VfxBank(context.assets)
    /** ART-TECH-001 ①②③ 자산 로더 + 아이소 세계 렌더러(2026-12-10 통합). */
    private val techBank = Tech001Bank(context.assets)
    private val isoWorld = IsoWorldRenderer(techBank)
    private val renderer = GameRenderer(metrics.density, sprites, uiArt, tileSet, motionBank, vfxBank, techBank, isoWorld)
    private val main = Handler(Looper.getMainLooper())

    private var renderThread: HandlerThread? = null
    private var renderHandler: Handler? = null
    private var choreographer: Choreographer? = null
    private var frameCallback: Choreographer.FrameCallback? = null

    @Volatile
    private var running = false

    private var insetTop = 0
    private var insetBottom = 0
    private var insetLeft = 0
    private var insetRight = 0

    private var joystickPointer = -1
    private var joystickOriginX = 0f
    private var joystickOriginY = 0f
    private var joystickArmed = false
    private var attackPointer = -1
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var moved = false

    private var lastAttackAt = 0L
    private var predictedX: Int? = null
    private var predictedY: Int? = null
    private var lastMoveSentAt = 0L
    private var movingLoopScheduled = false

    /** 전투 덕킹 해제 예약. */
    private val combatOff = Runnable { onCombat?.invoke(false) }

    private var fps = 60
    private var droppedFrames = 0
    private var framesInWindow = 0
    private var windowStartNanos = 0L
    private var lastFrameNanos = 0L
    private var preloaded = false

    var client: GameClient? = null
    var actions: Actions? = null

    /** 효과음 재생 훅(GameActivity 가 GameAudio 에 연결한다). 두 번째 인자는 게인 배율. */
    var onSfx: ((String, Float) -> Unit)? = null

    /** 전투 상태 변화 훅(BGM 덕킹). GameActivity 가 GameAudio.setCombat 에 연결한다. */
    var onCombat: ((Boolean) -> Unit)? = null

    /** 직업 인덱스(0 기사 · 1 궁수 · 2 마법사 · 3 사제) — 연출 선택에 쓴다. */
    private var classIndex = 0

    /**
     * 렌더 스레드가 프레임을 마칠 때마다 부른다(성능 계측 CL-10).
     * 렌더 루프는 이 콜백 하나만 추가로 호출한다 — 그리기 동작은 건드리지 않는다.
     */
    var frameObserver: ((Long) -> Unit)? = null

    init {
        holder.addCallback(this)
        isFocusable = true
        isClickable = true
        // 렌더러의 발소리·타격음 요청을 그대로 바깥(SoundManager)으로 넘긴다.
        renderer.onSfx = { id, gain -> onSfx?.invoke(id, gain) }
    }

    fun setSafeInsets(top: Int, bottom: Int, left: Int, right: Int) {
        insetTop = top
        insetBottom = bottom
        insetLeft = left
        insetRight = right
    }

    /** 화면 회전/인셋 변경 시 배치 재계산. */
    fun refreshViewport() {
        renderer.updateViewport(width, height, insetTop, insetBottom, insetLeft, insetRight)
    }

    /** 내 캐릭터의 아트 클래스(0 knight · 1 archer · 2 mage · 3 priest). */
    fun setSelfClassIndex(index: Int) {
        classIndex = index.coerceIn(0, 3)
        renderer.selfClassIndex = classIndex
        renderer.onClassChanged()
    }

    fun isMenuOpen(): Boolean = input.menuOpen

    fun openMenu() {
        input.menuOpen = true
        input.clearPress()
        // 열린 동안 공격 연사·스킬 입력만 막는다. 이동(조이스틱·이동 틱)은 그대로 둔다.
        attackPointer = -1
        input.attackPressed = false
        main.removeCallbacks(attackRepeat)
    }

    fun closeMenu() {
        input.menuOpen = false
        input.clearPress()
    }

    // ------------------------------------------------------------ 렌더 루프(Choreographer)

    override fun surfaceCreated(holder: SurfaceHolder) {
        startRendering()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        renderer.updateViewport(width, height, insetTop, insetBottom, insetLeft, insetRight)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopRendering()
    }

    private fun startRendering() {
        if (!running) {
            running = true
            droppedFrames = 0
            lastFrameNanos = 0L
            windowStartNanos = System.nanoTime()
            framesInWindow = 0
            val thread = HandlerThread("eldarn-render").apply { start() }
            renderThread = thread
            val handler = Handler(thread.looper)
            renderHandler = handler
            handler.post {
                preloadSprites()
                val choreographer = Choreographer.getInstance()
                this.choreographer = choreographer
                val callback = object : Choreographer.FrameCallback {
                    override fun doFrame(frameTimeNanos: Long) {
                        if (!running) return
                        drawFrame(frameTimeNanos)
                        choreographer.postFrameCallback(this)
                    }
                }
                frameCallback = callback
                choreographer.postFrameCallback(callback)
            }
        }
    }

    /** 아트 자산은 여기서 1회만 디코드한다(렌더 스레드에서 호출). */
    private fun preloadSprites() {
        if (preloaded) return
        preloaded = true
        val (ok, expected) = sprites.preloadAll()
        Log.i(TAG, "스프라이트 로드: $ok/$expected (누락 ${sprites.missing.size}건)")
        val (dirOk, dirExpected) = sprites.preloadDirectionSprites()
        Log.i(TAG, "8방향 스프라이트: $dirOk/$dirExpected")
        val (tileOk, tileExpected) = tileSet.preload()
        Log.i(TAG, "타일셋 로드: $tileOk/$tileExpected (누락 ${tileSet.missingTiles.size}건)")
        val (motionOk, motionExpected) = motionBank.preload(classIndex)
        Log.i(TAG, "캐릭터 모션 로드: $motionOk/$motionExpected (누락 ${motionBank.missing.size}건)")
        vfxBank.preload()
        Log.i(TAG, "VFX 프레임 로드: ${vfxBank.loaded}장")
        // ART-TECH-001 자산: 내 직업 아틀라스 2장(≈32MB) + 루프·기본 타일을 미리 읽는다.
        val (techOk, techExpected) = techBank.preload(classIndex)
        Log.i(TAG, "10모션 아틀라스: $techOk/$techExpected (누락 ${techBank.missing.size}건)")
        techBank.preloadTiles(96)
        Log.i(TAG, "아이소 타일: ${techBank.loadedTiles}장 · 루프 ${techBank.loadedPages}페이지")
        renderer.preload()
        if (sprites.missing.isNotEmpty()) {
            Log.w(TAG, "누락 자산: ${sprites.missing.joinToString()}")
        }
    }

    private fun stopRendering() {
        running = false
        val handler = renderHandler
        val frameHost = choreographer
        val callback = frameCallback
        if (handler != null && callback != null) {
            handler.post { frameHost?.removeFrameCallback(callback) }
        }
        renderThread?.quitSafely()
        renderThread = null
        renderHandler = null
        choreographer = null
        frameCallback = null
    }

    private fun drawFrame(frameTimeNanos: Long) {
        if (lastFrameNanos != 0L) {
            val deltaMs = (frameTimeNanos - lastFrameNanos) / 1_000_000.0
            if (deltaMs > 21.0) droppedFrames++
        }
        lastFrameNanos = frameTimeNanos
        framesInWindow++
        val window = frameTimeNanos - windowStartNanos
        if (window >= 1_000_000_000L) {
            fps = (framesInWindow * 1_000_000_000L / window).toInt().coerceIn(1, 120)
            framesInWindow = 0
            windowStartNanos = frameTimeNanos
        }

        val state = client?.state ?: return
        if (!holder.surface.isValid) return
        val canvas = try {
            holder.lockCanvas()
        } catch (_: Exception) {
            null
        } ?: return
        val drawStart = System.nanoTime()
        try {
            renderer.draw(canvas, state, input, fx, System.currentTimeMillis(), fps, droppedFrames, statP50, statP99)
        } finally {
            try {
                holder.unlockCanvasAndPost(canvas)
            } catch (_: Exception) {
                // 서피스가 사라진 뒤의 unlock 은 무시한다.
            }
        }
        recordFrame((System.nanoTime() - drawStart) / 1_000_000.0f)
        // 계측 콜백이 예외를 던져도 렌더 스레드가 죽지 않게 감싼다.
        try {
            frameObserver?.invoke(System.nanoTime())
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------ 프레임 계측
    // 그리기 1회에 걸린 시간(lockCanvas 이후~unlock 직후)을 180표본 링에 담고 p50·p99 를 낸다.
    // 60프레임마다 갱신하고 2초에 한 번 logcat(tag=Eldarn/frame)에 남긴다 — 실기기 측정용.

    private val frameSamples = FloatArray(FRAME_SAMPLE_CAP)
    private var frameSampleIdx = 0
    private var lastStatLogAt = 0L

    @Volatile
    private var statP50 = 0f

    @Volatile
    private var statP99 = 0f

    private fun recordFrame(ms: Float) {
        frameSamples[frameSampleIdx % FRAME_SAMPLE_CAP] = ms
        frameSampleIdx++
        if (frameSampleIdx % 60 != 0) return
        val n = minOf(frameSampleIdx, FRAME_SAMPLE_CAP)
        val sorted = frameSamples.copyOf(n).also { it.sort() }
        statP50 = sorted[(n * 0.50f).toInt().coerceAtMost(n - 1)]
        statP99 = sorted[(n * 0.99f).toInt().coerceAtMost(n - 1)]
        val now = SystemClock.elapsedRealtime()
        if (now - lastStatLogAt >= 2000L) {
            lastStatLogAt = now
            Log.i(TAG_FRAME, "fps=$fps draw p50=${"%.1f".format(statP50)}ms p99=${"%.1f".format(statP99)}ms " +
                "max=${"%.1f".format(sorted[n - 1])}ms drop=$droppedFrames entities=${renderer.drawnEntities} " +
                "scale=${"%.2f".format(renderer.currentGeometry().scale)} ${renderer.currentGeometry().screenW}x${renderer.currentGeometry().screenH}")
        }
    }

    // ------------------------------------------------------------ 터치

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val geometry = renderer.currentGeometry()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downAt = SystemClock.elapsedRealtime()
                moved = false
                handleDown(event, geometry, event.getPointerId(event.actionIndex))
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                handleDown(event, geometry, event.getPointerId(event.actionIndex))
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (input.menuOpen) return true
                val index = event.findPointerIndex(joystickPointer)
                if (index < 0) return true
                val dx = event.getX(index) - joystickOriginX
                val dy = event.getY(index) - joystickOriginY
                val radius = joystickRadius()
                val distance = hypot(dx, dy)
                if (!joystickArmed && distance > radius * 0.18f) {
                    joystickArmed = true
                    input.joyOriginX = joystickOriginX
                    input.joyOriginY = joystickOriginY
                    input.joyRadius = radius
                    input.joystickActive = true
                    startMoveLoop()
                }
                if (joystickArmed) {
                    if (distance > radius) {
                        input.joyX = dx / distance
                        input.joyY = dy / distance
                    } else {
                        input.joyX = (dx / radius).coerceIn(-1f, 1f)
                        input.joyY = (dy / radius).coerceIn(-1f, 1f)
                    }
                }
                if (abs(event.x - downX) > 10f || abs(event.y - downY) > 10f) moved = true
                return true
            }

            MotionEvent.ACTION_UP -> {
                finishPointer(event, event.getPointerId(event.actionIndex), geometry)
                joystickPointer = -1
                attackPointer = -1
                joystickArmed = false
                input.joystickActive = false
                input.joyX = 0f
                input.joyY = 0f
                input.attackPressed = false
                input.clearPress()
                stopMoveLoop()
                predictedX = null
                predictedY = null
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(event.actionIndex)
                finishPointer(event, id, geometry)
                if (id == joystickPointer) {
                    joystickPointer = -1
                    joystickArmed = false
                    input.joystickActive = false
                    input.joyX = 0f
                    input.joyY = 0f
                    stopMoveLoop()
                }
                if (id == attackPointer) {
                    attackPointer = -1
                    input.attackPressed = false
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                joystickPointer = -1
                attackPointer = -1
                joystickArmed = false
                input.joystickActive = false
                input.joyX = 0f
                input.joyY = 0f
                input.attackPressed = false
                input.clearPress()
                stopMoveLoop()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun joystickRadius(): Float = (renderer.currentGeometry().tilePx * 1.15f).coerceAtLeast(60f)

    private fun handleDown(event: MotionEvent, geometry: HudGeometry, pointerId: Int) {
        val index = event.findPointerIndex(pointerId)
        if (index < 0) return
        val x = event.getX(index)
        val y = event.getY(index)

        // ---------------- 메뉴 열림: 메뉴 밖 터치는 닫기만 한다(오조작 방지)
        if (input.menuOpen) {
            when (val hit = geometry.menuHitTest(x, y)) {
                HudGeometry.MENU_TRIGGER_HIT -> closeMenu()
                -1 -> closeMenu()
                else -> {
                    input.pressedTarget = HudTarget.MENU_ITEM
                    input.pressedIndex = hit
                    closeMenu()
                    dispatchMenu(hit)
                }
            }
            return
        }

        // ---------------- 사망: 부활 버튼만 받는다(그 밖의 터치는 안내만)
        if (client?.state?.dead == true) {
            if (geometry.deathButtonRect.contains(x, y)) {
                requestRespawn()
            } else {
                actions?.onNotice("쓰러져 있다 · 부활 버튼을 누르거나 잠시 기다린다")
            }
            return
        }

        // ---------------- NPC 대화·상점: 모달(팝업 밖 터치는 무시한다)
        if (client?.state?.npcDialog != null) {
            handlePopupDown(x, y, geometry)
            return
        }

        // ---------------- HUD
        val hit = geometry.hitTest(x, y, input.chatExpanded)
        if (hit != null) {
            when (hit.target) {
                HudTarget.MENU_TRIGGER -> {
                    input.pressedTarget = HudTarget.MENU_TRIGGER
                    openMenu()
                }

                HudTarget.ATTACK -> {
                    input.pressedTarget = HudTarget.ATTACK
                    if (attackPointer < 0) {
                        attackPointer = pointerId
                        input.attackPressed = true
                        performAttack()
                        main.postDelayed(attackRepeat, ATTACK_HOLD_MS)
                    }
                }

                HudTarget.SKILL -> {
                    input.pressedTarget = HudTarget.SKILL
                    input.pressedIndex = hit.index
                    castSkill(hit.index)
                }

                HudTarget.AUTO -> {
                    input.pressedTarget = HudTarget.AUTO
                    actions?.onNotice("자동 사냥은 v2에서 지원 예정입니다")
                }

                HudTarget.QUICKSLOT -> {
                    input.pressedTarget = HudTarget.QUICKSLOT
                    input.pressedIndex = hit.index
                    useQuickSlot(hit.index)
                }

                HudTarget.CHAT -> {
                    // 접힘 → 펼치기, 펼침 → 채팅 창 열기(한 번 더).
                    if (input.chatExpanded) actions?.onOpenChat() else input.chatExpanded = true
                }
                HudTarget.MINIMAP -> actions?.onNotice("지도는 준비 중입니다")

                HudTarget.MENU_ITEM -> Unit
            }
            return
        }

        // ---------------- 월드: 끌면 플로팅 조이스틱, 짧게 탭하면 선택/이동
        if (joystickPointer < 0) {
            joystickPointer = pointerId
            joystickOriginX = x
            joystickOriginY = y
            joystickArmed = false
        }
    }

    /**
     * 하단 퀵슬롯 — 소모품이면 `UseItem(14)` 를 보낸다(수량·HP 는 112 가 확정).
     * 빈 칸은 안내만 한다. 연타는 [GameClient] 의 0.5초 가드가 막는다.
     */
    private fun useQuickSlot(index: Int) {
        val state = client?.state ?: return
        val slot = state.quickSlots.slot(index)
        if (slot == null || !slot.filled) {
            actions?.onNotice("퀵슬롯 ${index + 1} 은(는) 비어 있다")
            return
        }
        if (client?.useQuickSlot(index) == true) {
            onSfx?.invoke("sfx-09-potion", 0.9f)
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }

    /** NPC 대화·상점 팝업 터치. 팝업이 모달이므로 바깥 터치는 아무 것도 하지 않는다. */
    private fun handlePopupDown(x: Float, y: Float, geometry: HudGeometry) {
        val state = client?.state ?: return
        val dialog = state.npcDialog ?: return
        val shop = state.shop
        if (shop != null) {
            val hit = geometry.shopHitTest(x, y) ?: return
            when (hit.target) {
                PopupTarget.SHOP_CLOSE -> {
                    client?.closeDialog()
                    onSfx?.invoke("sfx-05-ui-tap", 0.9f)
                }

                PopupTarget.SHOP_TAB_BUY -> {
                    state.mutateShop { it.withTab(ShopTab.BUY) }
                    onSfx?.invoke("sfx-05-ui-tap", 0.8f)
                }

                PopupTarget.SHOP_TAB_SELL -> {
                    state.mutateShop { it.withTab(ShopTab.SELL) }
                    onSfx?.invoke("sfx-05-ui-tap", 0.8f)
                }

                PopupTarget.SHOP_SCROLL_UP -> {
                    state.mutateShop { it.withScroll(-1) }
                    onSfx?.invoke("sfx-05-ui-tap", 0.7f)
                }

                PopupTarget.SHOP_SCROLL_DOWN -> {
                    state.mutateShop { it.withScroll(1) }
                    onSfx?.invoke("sfx-05-ui-tap", 0.7f)
                }

                PopupTarget.SHOP_ROW -> {
                    val index = shop.scroll + hit.index
                    if (index in 0 until shop.rowCount) {
                        state.mutateShop { it.withSelection(index) }
                        onSfx?.invoke("sfx-05-ui-tap", 0.8f)
                    }
                }

                PopupTarget.SHOP_MINUS -> {
                    state.mutateShop { it.withCount(-1) }
                    onSfx?.invoke("sfx-05-ui-tap", 0.6f)
                }

                PopupTarget.SHOP_PLUS -> {
                    state.mutateShop { it.withCount(1) }
                    onSfx?.invoke("sfx-05-ui-tap", 0.6f)
                }

                PopupTarget.SHOP_CONFIRM -> confirmShop(shop)
                PopupTarget.NONE -> Unit
                else -> Unit
            }
            return
        }

        val hit = geometry.dialogHitTest(x, y, dialog.options.size) ?: return
        when (hit.target) {
            PopupTarget.DIALOG_CLOSE -> {
                client?.closeDialog()
                onSfx?.invoke("sfx-05-ui-tap", 0.9f)
            }

            PopupTarget.DIALOG_OPTION -> when (dialog.actionAt(hit.index)) {
                NpcDialogAction.SHOP_OPEN -> {
                    onSfx?.invoke("sfx-16-npc-talk", 0.8f)
                    if (state.shop == null) {
                        // 서버는 MvpInteract(64) 에 상점 목록(147)을 이어 보낸다 — 아직이면 다시 부른다.
                        actions?.onNotice("상점 진열을 받는 중…")
                        client?.interactNpc(dialog.npcId)
                    }
                }

                NpcDialogAction.QUEST_ACCEPT -> {
                    val questId = NpcCatalog.byId(dialog.npcId)?.questId ?: 0
                    if (questId > 0 && client?.acceptQuest(questId) == true) {
                        onSfx?.invoke("sfx-15-quest", 0.9f)
                    } else {
                        actions?.onNotice("지금은 임무를 받을 수 없다")
                    }
                }

                NpcDialogAction.CLOSE, NpcDialogAction.NONE -> {
                    client?.closeDialog()
                    onSfx?.invoke("sfx-05-ui-tap", 0.9f)
                }
            }

            else -> Unit
        }
    }

    /** 상점 실행 단추 — 구매(65)·판매(66)를 보낸다. 결과는 148 이 정본이다. */
    private fun confirmShop(shop: ShopState) {
        if (shop.pending) return
        if (!shop.canConfirm()) {
            actions?.onNotice(
                when {
                    shop.tab == ShopTab.BUY && shop.gold < shop.total() -> "골드가 모자란다"
                    shop.selectedRow == null -> "물품을 고른다"
                    else -> "지금은 거래할 수 없다"
                },
            )
            return
        }
        val sent = when (shop.tab) {
            ShopTab.BUY -> shop.buyOrder()?.let { client?.buyItem(it.key, it.count) } == true
            ShopTab.SELL -> shop.sellOrder()?.let { client?.sellItem(it.key, it.count) } == true
        }
        if (sent) {
            onSfx?.invoke("sfx-05-ui-tap", 1f)
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        } else {
            actions?.onNotice("지금은 보낼 수 없다")
        }
    }

    /**
     * 스킬 한 칸 — 판정(`SkillRules`) → 전송(`MvpUseSkill` 68) → 시전 모션·VFX·SFX.
     * MP·쿨다운·사거리는 서버가 최종 판정하고, 응답(149)의 값으로 화면이 확정된다.
     */
    private fun castSkill(index: Int) {
        val state = client?.state ?: return
        val spec = SkillCatalog.forClass(classIndex).getOrNull(index) ?: run {
            actions?.onSkillLocked()
            return
        }
        val target = state.targetId?.let { state.entity(it) }
        val now = System.currentTimeMillis()
        val check = SkillRules.check(
            spec = spec,
            self = state.self,
            target = target,
            nowMs = now,
            cooldownReadyAtMs = state.cooldownReadyAt(spec.id),
            inWorld = state.inWorld,
            dead = state.dead,
        )
        SkillRules.message(check, spec, target)?.let {
            actions?.onNotice(it)
            return
        }
        val me = state.self ?: return
        val angle = if (target != null) {
            Direction8.angleDeg(target.mover.toX - me.mover.toX, target.mover.toY - me.mover.toY)
        } else {
            Direction8.angleDeg(0f, -1f) // 대상 없는 스킬은 바라보는 방향(위)으로 터뜨린다
        }
        val targetId = SkillRules.targetIdOf(spec, target)

        // 시전 연출은 누른 즉시(응답을 기다리지 않는다). 거절되면 화면이 서버 문구를 띄운다.
        // 효과는 대상 스킬이면 대상 발밑, 자기·범위 스킬이면 내 발밑에서 터진다.
        val effectX = if (spec.needsTarget && target != null) target.mover.toX else me.mover.toX
        val effectY = if (spec.needsTarget && target != null) target.mover.toY else me.mover.toY
        fx.skill(now, index, effectX, effectY)
        fx.attackAngleDeg = angle
        onSfx?.invoke("sfx-04-cast", 0.7f)
        onSfx?.invoke(spec.sfx, 1f)
        onCombat?.invoke(true)
        main.removeCallbacks(combatOff)
        main.postDelayed(combatOff, COMBAT_DUCK_MS)
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

        if (client?.useSkill(spec.id, targetId, now) != true) {
            actions?.onNotice("${spec.name} · 지금은 보낼 수 없다")
            return
        }
        actions?.onSkill(index)
    }

    /** 부활 버튼 — Respawn(60) 을 보낸다. 서버가 받으면 142 로 HP/MP 가 확정된다. */
    fun requestRespawn() {
        if (client?.requestRespawn() == true) {
            onSfx?.invoke("sfx-05-ui-tap", 1f)
            actions?.onRespawn()
        }
    }

    /** 드롭다운 12항목(4열 × 3행) 동작. 상단 아이콘 행을 없애고 그 기능을 그대로 옮겼다. */
    private fun dispatchMenu(index: Int) {
        when (index) {
            0 -> actions?.onOpenCharacter()
            1 -> actions?.onOpenInventory()
            2 -> actions?.onOpenSkillBook()
            3 -> actions?.onQuest()
            4 -> actions?.onGuild()
            5 -> actions?.onNotice("지도는 준비 중입니다")
            6 -> actions?.onNotice("파티는 v2에서 지원 예정입니다")
            7 -> actions?.onNotice("우편함이 비어 있습니다")
            8 -> actions?.onNotice("거래는 v2에서 지원 예정입니다")
            9 -> actions?.onNotice("상점은 마을 NPC(상점 상인)와 이야기해 연다")
            10 -> actions?.onNotice("도감은 v2에서 지원 예정입니다")
            11 -> actions?.onOpenSettings()
            else -> actions?.onNotice("준비 중입니다")
        }
    }

    private fun finishPointer(event: MotionEvent, pointerId: Int, geometry: HudGeometry) {
        val index = event.findPointerIndex(pointerId)
        if (index < 0) return
        val x = event.getX(index)
        val y = event.getY(index)
        val quickTap = SystemClock.elapsedRealtime() - downAt < 300
        val isJoystick = pointerId == joystickPointer

        // 쓰러진 동안에는 탭으로 이동·대상을 고르지 않는다(부활이 먼저다).
        if (client?.state?.dead == true) return

        // NPC 대화·상점 팝업이 떠 있으면 월드 탭을 받지 않는다(모달).
        if (client?.state?.npcDialog != null) return

        if (pointerId == attackPointer) {
            main.removeCallbacks(attackRepeat)
            input.attackPressed = false
        }

        if (quickTap && !joystickArmed && !moved && !input.menuOpen &&
            geometry.hitTest(x, y, input.chatExpanded) == null && (!isJoystick || joystickPointer >= 0)
        ) {
            val state = client?.state ?: return
            val now = System.currentTimeMillis()
            val self = state.selfPosition(now) ?: return
            val world = renderer.screenToWorld(x, y, renderer.cameraX(), renderer.cameraY())
            val entity = renderer.entityAt(state, now, world.x, world.y)
            actions?.onWorldTap(world.x, world.y, entity?.id)
        }
    }

    // ------------------------------------------------------------ 이동

    private fun startMoveLoop() {
        if (movingLoopScheduled) return
        movingLoopScheduled = true
        main.postDelayed(moveTick, 30)
    }

    private fun stopMoveLoop() {
        movingLoopScheduled = false
        main.removeCallbacks(moveTick)
    }

    private val moveTick = object : Runnable {
        override fun run() {
            if (!movingLoopScheduled) return
            val state = client?.state
            val me = state?.self
            if (state == null || me == null || !state.inWorld || !input.joystickActive || state.dead) {
                main.postDelayed(this, 120)
                return
            }
            val dirX = input.dirX
            val dirY = input.dirY
            if (dirX == 0 && dirY == 0) {
                main.postDelayed(this, 80)
                return
            }

            val serverX = me.mover.toX.toInt()
            val serverY = me.mover.toY.toInt()
            var baseX = predictedX ?: serverX
            var baseY = predictedY ?: serverY
            if (chebyshev(baseX.toFloat(), baseY.toFloat(), serverX.toFloat(), serverY.toFloat()) > 3) {
                baseX = serverX
                baseY = serverY
            }
            // 이동 속도 정본 4.0타일/초 — 1회 1타일, 250ms 간격. 크게 밀어도 같은 속도다.
            var targetX = baseX + dirX
            var targetY = baseY + dirY
            val distance = maxOf(abs(targetX - serverX), abs(targetY - serverY))
            if (distance > ProtocolConstants.MAX_MOVE_TILES) {
                val scale = ProtocolConstants.MAX_MOVE_TILES.toFloat() / distance
                targetX = serverX + ((targetX - serverX) * scale).toInt()
                targetY = serverY + ((targetY - serverY) * scale).toInt()
            }

            val interval = MoveSpeed.STEP_INTERVAL_MS
            val now = SystemClock.elapsedRealtime()
            if (now - lastMoveSentAt >= interval) {
                predictedX = targetX
                predictedY = targetY
                lastMoveSentAt = now
                client?.sendMove(targetX, targetY)
            }
            // 다음 전송 시각에 정확히 맞춘다(고정 40ms 폴링은 250ms 를 260~280ms 로 밀어 4.0 보다 느려진다).
            val wait = interval - (SystemClock.elapsedRealtime() - lastMoveSentAt)
            main.postDelayed(this, if (wait in 1L until 40L) wait else 40L)
        }
    }

    // ------------------------------------------------------------ 공격

    private val attackRepeat = object : Runnable {
        override fun run() {
            if (attackPointer < 0) return
            performAttack()
            main.postDelayed(this, ATTACK_HOLD_MS)
        }
    }

    private fun performAttack() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAttackAt < ATTACK_DEBOUNCE_MS) return
        val state = client?.state ?: return
        val me = state.self ?: return
        if (!state.inWorld) return
        if (state.dead) {
            actions?.onNotice("쓰러진 상태에서는 공격할 수 없다")
            return
        }
        if (System.currentTimeMillis() < state.rateLimitedUntilMs) return

        val selected = state.targetId?.let { state.entity(it) }
        val target = selected ?: state.nearestMonster(ProtocolConstants.ATTACK_RANGE)
        if (target == null) {
            actions?.onNotice("사거리 ${ProtocolConstants.ATTACK_RANGE}타일 안에 대상이 없습니다")
            return
        }
        val distance = manhattan(me.mover.toX, me.mover.toY, target.mover.toX, target.mover.toY)
        if (distance > ProtocolConstants.ATTACK_RANGE) {
            actions?.onNotice("${target.name} 까지 ${distance}타일 · 사거리 밖입니다")
            return
        }
        state.targetId = target.id
        lastAttackAt = now
        val angle = Direction8.angleDeg(target.mover.toX - me.mover.toX, target.mover.toY - me.mover.toY)
        fx.attack(System.currentTimeMillis(), angle)
        client?.sendAttack(target.id)
        onSfx?.invoke(SkillCatalog.attackSfx(classIndex), 1f)
        // 전투 중에는 BGM 을 살짝 줄여 타격음·발소리가 묻히지 않게 한다(4초 뒤 복귀).
        onCombat?.invoke(true)
        main.removeCallbacks(combatOff)
        main.postDelayed(combatOff, COMBAT_DUCK_MS)
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    companion object {
        const val FRAME_SAMPLE_CAP = 180
        const val TAG_FRAME = "Eldarn/frame"
        private const val TAG = "Eldarn"
        private const val ATTACK_DEBOUNCE_MS = 120L
        private const val ATTACK_HOLD_MS = 200L

        /** 전투 진입 후 BGM 덕킹 유지 시간(ms). */
        private const val COMBAT_DUCK_MS = 4_000L
    }
}
