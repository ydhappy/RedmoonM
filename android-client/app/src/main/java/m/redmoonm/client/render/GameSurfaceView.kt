package m.redmoonm.client.render

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.HapticFeedbackConstants
import m.redmoonm.client.game.chebyshev
import m.redmoonm.client.net.GameClient
import m.redmoonm.client.protocol.ProtocolConstants
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 게임 월드 화면. SurfaceView + 전용 렌더 스레드(60fps 목표)로 Canvas에 그린다.
 * 터치 규칙은 설계서 07 §4: 좌하 고정 조이스틱(데드존 0.20R·8방향 스냅·걷기 1타일/200ms·달리기 4타일/250ms),
 * 우하 공격(디바운스 120ms·홀드 200ms 연사), 대상 탭 선택, 두 손가락 동시 입력.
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
        fun onSkillLocked()
        fun onNotice(text: String)
    }

    private val input = InputState()
    private val renderer = GameRenderer(resources.displayMetrics.density)
    private val main = Handler(Looper.getMainLooper())

    private var renderThread: Thread? = null

    @Volatile
    private var running = false

    private var insetTop = 0
    private var insetBottom = 0
    private var insetLeft = 0
    private var insetRight = 0

    private var joystickPointer = -1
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

    var client: GameClient? = null
    var actions: Actions? = null

    /**
     * 렌더 스레드가 프레임을 마칠 때마다 부른다(성능 계측 CL-10).
     * 렌더 루프는 이 콜백 하나만 추가로 호출한다 — 그리기 동작은 건드리지 않는다.
     */
    var frameObserver: ((Long) -> Unit)? = null

    init {
        holder.addCallback(this)
        isFocusable = true
        isClickable = true
    }

    fun setSafeInsets(top: Int, bottom: Int, left: Int, right: Int) {
        insetTop = top
        insetBottom = bottom
        insetLeft = left
        insetRight = right
    }

    // ------------------------------------------------------------ 렌더 스레드

    override fun surfaceCreated(holder: SurfaceHolder) {
        running = true
        val thread = Thread({ renderLoop() }, "redmoonm-render")
        thread.priority = Thread.NORM_PRIORITY + 1
        renderThread = thread
        thread.start()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        renderer.updateViewport(width, height, insetTop, insetBottom, insetLeft, insetRight)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        running = false
        renderThread?.let {
            try {
                it.join(800)
            } catch (_: InterruptedException) {
            }
        }
        renderThread = null
    }

    /** 화면 회전 등으로 인셋이 바뀌면 다시 계산한다. */
    fun refreshViewport() {
        renderer.updateViewport(width, height, insetTop, insetBottom, insetLeft, insetRight)
    }

    private fun renderLoop() {
        val frameNanos = 1_000_000_000L / 60L
        var frames = 0
        var fpsWindowStart = SystemClock.elapsedRealtime()
        var fps = 60
        while (running) {
            val start = System.nanoTime()
            val canvas = try {
                holder.lockCanvas()
            } catch (_: Exception) {
                null
            }
            if (canvas != null) {
                try {
                    val state = client?.state
                    if (state != null) {
                        renderer.draw(canvas, state, input, System.currentTimeMillis(), fps)
                    }
                } finally {
                    try {
                        holder.unlockCanvasAndPost(canvas)
                    } catch (_: Exception) {
                    }
                }
            }
            frames++
            // 계측 콜백이 예외를 던져도 렌더 스레드가 죽지 않게 감싼다.
            try {
                frameObserver?.invoke(System.nanoTime())
            } catch (_: Throwable) {
            }
            val elapsed = SystemClock.elapsedRealtime() - fpsWindowStart
            if (elapsed >= 1000) {
                fps = ((frames * 1000) / elapsed).toInt().coerceIn(1, 120)
                frames = 0
                fpsWindowStart = SystemClock.elapsedRealtime()
            }
            val spend = System.nanoTime() - start
            val sleep = frameNanos - spend
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep / 1_000_000, (sleep % 1_000_000).toInt())
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    // ------------------------------------------------------------ 터치

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val layout = renderer.currentLayout()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downAt = SystemClock.elapsedRealtime()
                moved = false
                handleDown(event, layout, event.getPointerId(event.actionIndex))
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                handleDown(event, layout, id)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(joystickPointer)
                if (index >= 0) {
                    val dx = event.getX(index) - layout.joystickCenter.x
                    val dy = event.getY(index) - layout.joystickCenter.y
                    val radius = layout.joystickRadius
                    input.joyX = (dx / radius).coerceIn(-1f, 1f)
                    input.joyY = (dy / radius).coerceIn(-1f, 1f)
                    if (hypot(dx, dy) > radius) {
                        val scale = radius / hypot(dx, dy)
                        input.joyX = dx * scale / radius
                        input.joyY = dy * scale / radius
                    }
                    if (abs(event.x - downX) > 10f || abs(event.y - downY) > 10f) moved = true
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                finishPointer(event, event.getPointerId(event.actionIndex), layout)
                joystickPointer = -1
                attackPointer = -1
                input.joystickActive = false
                input.joyX = 0f
                input.joyY = 0f
                input.attackPressed = false
                stopMoveLoop()
                predictedX = null
                predictedY = null
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                finishPointer(event, id, layout)
                if (id == joystickPointer) {
                    joystickPointer = -1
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
                input.joystickActive = false
                input.joyX = 0f
                input.joyY = 0f
                input.attackPressed = false
                stopMoveLoop()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleDown(event: MotionEvent, layout: HudLayout, pointerId: Int) {
        val index = event.findPointerIndex(pointerId)
        if (index < 0) return
        val x = event.getX(index)
        val y = event.getY(index)

        when {
            layout.hitJoystick(x, y) && joystickPointer < 0 -> {
                joystickPointer = pointerId
                input.joystickActive = true
                input.baseX = layout.joystickCenter.x
                input.baseY = layout.joystickCenter.y
                startMoveLoop()
            }

            layout.hitAttack(x, y) && attackPointer < 0 -> {
                attackPointer = pointerId
                input.attackPressed = true
                performAttack()
                main.postDelayed(attackRepeat, ATTACK_HOLD_MS)
            }

            layout.hitSkill1(x, y) || layout.hitSkill2(x, y) -> actions?.onSkillLocked()
            layout.hitBag(x, y) -> actions?.onOpenInventory()
            layout.hitMenu(x, y) -> actions?.onOpenMenu()
            layout.hitChatBar(x, y) -> actions?.onOpenChat()
        }
    }

    private fun finishPointer(event: MotionEvent, pointerId: Int, layout: HudLayout) {
        val index = event.findPointerIndex(pointerId)
        if (index < 0) return
        val x = event.getX(index)
        val y = event.getY(index)
        val quickTap = SystemClock.elapsedRealtime() - downAt < 300
        val isJoystick = pointerId == joystickPointer
        val isAttack = pointerId == attackPointer

        if (isAttack) {
            main.removeCallbacks(attackRepeat)
            input.attackPressed = false
        }

        if (quickTap && !isJoystick && !isAttack && !moved) {
            when {
                layout.hitJoystick(x, y) || layout.hitAttack(x, y) || layout.hitBag(x, y) ||
                    layout.hitMenu(x, y) || layout.hitChatBar(x, y) ||
                    layout.hitSkill1(x, y) || layout.hitSkill2(x, y) -> Unit

                else -> {
                    val state = client?.state ?: return
                    val now = System.currentTimeMillis()
                    val self = state.selfPosition(now) ?: return
                    val world = renderer.screenToWorld(x, y, self[0], self[1])
                    val entity = renderer.entityAt(state, now, world.x, world.y)
                    actions?.onWorldTap(world.x, world.y, entity?.id)
                }
            }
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
            if (state == null || me == null || !state.inWorld || !input.joystickActive) {
                main.postDelayed(this, 120)
                return
            }
            val dirX = input.dirX
            val dirY = input.dirY
            if (dirX == 0 && dirY == 0) {
                // 데드존 안: 이동 요청을 보내지 않는다.
                main.postDelayed(this, 80)
                return
            }

            val serverX = me.mover.toX.toInt()
            val serverY = me.mover.toY.toInt()
            var baseX = predictedX ?: serverX
            var baseY = predictedY ?: serverY
            if (chebyshev(baseX.toFloat(), baseY.toFloat(), serverX.toFloat(), serverY.toFloat()) > 3) {
                // 스냅샷과 3타일 이상 어긋나면 서버 위치로 재동기화
                baseX = serverX
                baseY = serverY
            }
            val steps = if (input.running) 4 else 1
            var targetX = baseX + dirX * steps
            var targetY = baseY + dirY * steps
            // 한 요청 8타일 상한
            val distance = max(abs(targetX - serverX), abs(targetY - serverY))
            if (distance > ProtocolConstants.MAX_MOVE_TILES) {
                val scale = ProtocolConstants.MAX_MOVE_TILES.toFloat() / distance
                targetX = serverX + ((targetX - serverX) * scale).toInt()
                targetY = serverY + ((targetY - serverY) * scale).toInt()
            }

            val interval = if (input.running) RUN_INTERVAL_MS else WALK_INTERVAL_MS
            val now = SystemClock.elapsedRealtime()
            if (now - lastMoveSentAt >= interval) {
                predictedX = targetX
                predictedY = targetY
                lastMoveSentAt = now
                client?.sendMove(targetX, targetY)
            }
            main.postDelayed(this, 40)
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

        val selected = state.targetId?.let { state.entity(it) }
        val target = selected ?: state.nearestMonster(ProtocolConstants.ATTACK_RANGE)
        if (target == null) {
            actions?.onNotice("사거리 ${ProtocolConstants.ATTACK_RANGE}타일 안에 대상이 없습니다")
            return
        }
        val distance = chebyshev(me.mover.toX, me.mover.toY, target.mover.toX, target.mover.toY)
        if (distance > ProtocolConstants.ATTACK_RANGE) {
            // 사거리 밖은 서버에 보내지 않는다(왕복 오류 절약)
            actions?.onNotice("${target.name} 까지 ${distance}타일 · 사거리 밖입니다")
            return
        }
        state.targetId = target.id
        lastAttackAt = now
        client?.sendAttack(target.id)
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    /** 화면 좌표에 있는 엔티티(대상 선택용). */
    fun entityAtScreen(x: Float, y: Float): m.redmoonm.client.game.RenderEntity? {
        val state = client?.state ?: return null
        val now = System.currentTimeMillis()
        val self = state.selfPosition(now) ?: return null
        val world = renderer.screenToWorld(x, y, self[0], self[1])
        return renderer.entityAt(state, now, world.x, world.y)
    }

    /** 화면 좌표 → 월드 타일. */
    fun worldAtScreen(x: Float, y: Float): android.graphics.PointF? {
        val state = client?.state ?: return null
        val self = state.selfPosition(System.currentTimeMillis()) ?: return null
        return renderer.screenToWorld(x, y, self[0], self[1])
    }

    /** 최신 대상 존재 여부·사거리 판단에 쓰는 헬퍼. */
    fun inAttackRange(entity: m.redmoonm.client.game.RenderEntity): Boolean {
        val state = client?.state ?: return false
        return renderer.inAttackRange(state, entity)
    }

    companion object {
        private const val WALK_INTERVAL_MS = 200L
        private const val RUN_INTERVAL_MS = 250L
        private const val ATTACK_DEBOUNCE_MS = 120L
        private const val ATTACK_HOLD_MS = 200L
    }
}
