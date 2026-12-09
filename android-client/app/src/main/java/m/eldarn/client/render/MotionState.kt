package m.eldarn.client.render

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sin
import m.eldarn.client.game.MoveSpeed

/**
 * 8방향 스프라이트 인덱스.
 *
 * 인덱스 순서(자산 atlas-dir.json 과 동일):
 * 0 down · 1 down_left · 2 left · 3 up_left · 4 up · 5 up_right · 6 right · 7 down_right
 *
 * 각도 정의: 아래(down)를 0°로 두고 **시계방향**으로 45°씩. 화면 좌표는 y가 아래로 증가하므로
 * `deg = atan2(-dx, dy)` 로 계산한다(down=0°, right=90°, up=180°, left=270°).
 *
 * 히스테리시스: 현재 방향의 섹터 중심에서 22.5°를 넘어야 바뀐다(경계에서 떨림 방지).
 */
object Direction8 {
    const val DOWN = 0
    const val DOWN_LEFT = 1
    const val LEFT = 2
    const val UP_LEFT = 3
    const val UP = 4
    const val UP_RIGHT = 5
    const val RIGHT = 6
    const val DOWN_RIGHT = 7

    const val HYSTERESIS_DEG = 22.5f

    val NAMES = arrayOf("down", "down_left", "left", "up_left", "up", "up_right", "right", "down_right")

    /** 조이스틱 벡터 → 시계방향 각도(0~360). */
    fun angleDeg(dx: Float, dy: Float): Float {
        val deg = atan2(-dx.toDouble(), dy.toDouble()) * 180.0 / PI
        val wrapped = deg % 360.0
        return (if (wrapped < 0) wrapped + 360.0 else wrapped).toFloat()
    }

    /** 각도 → 방향 인덱스(경계는 반올림). */
    fun indexOfAngle(deg: Float): Int {
        val normalized = ((deg % 360f) + 360f) % 360f
        return (((normalized / 45f).roundToInt()) % 8 + 8) % 8
    }

    fun indexOf(dx: Float, dy: Float): Int = indexOfAngle(angleDeg(dx, dy))

    /** 히스테리시스를 적용한 방향 갱신. 입력이 0이면 현재 방향 유지. */
    fun resolve(dx: Float, dy: Float, current: Int): Int {
        if (dx == 0f && dy == 0f) return current
        val target = indexOf(dx, dy)
        if (current !in 0..7) return target
        val deg = angleDeg(dx, dy)
        val currentCenter = current * 45f
        var delta = (deg - currentCenter + 540f) % 360f - 180f
        if (delta < -180f) delta += 360f
        return if (abs(delta) > HYSTERESIS_DEG) target else current
    }
}

/** 캐릭터 애니메이션 상태. 우선순위 DEAD > HIT > ATTACK > RUN/WALK > IDLE. */
enum class Motion { IDLE, WALK, RUN, ATTACK, HIT, DEAD }

/**
 * 방향 스프라이트 1장으로 걷기·공격·피격·사망을 절차적으로 만드는 상태머신.
 * 순수 Kotlin(안드로이드 의존 없음)이라 JVM 단위 테스트로 전이·수치를 검증한다.
 *
 * 수치(김유담 님 지시 그대로)
 *  - 바운스: -|sin(phase)| * 3px, 스텝 9회/초(달리기 ×1.6)
 *  - 스쿼시: 착지 scaleY 0.97 / scaleX 1.03, 공중 반대
 *  - 회전: sin(phase) * 2.5°(상하) · 2.0°(대각) · 1.5°(좌우)
 *  - 그림자: 바운스 반대로 0.9~1.05
 *  - 정지: 바운스 0, 숨쉬기 ±1px 2초 주기
 *  - 공격 420ms(5프레임 12fps = 417ms 를 끝까지 재생 · 돌진 12px·90ms → 복귀), 피격 90ms, 사망 600ms 페이드
 */
class MotionState {

    var motion: Motion = Motion.IDLE
        private set

    /** 현재 모션이 시작된 시각(프레임 재생 시작점). */
    var motionSinceMs: Long = 0L
        private set
    var direction: Int = Direction8.DOWN
        private set

    var phase: Float = 0f
        private set
    var bouncePx: Float = 0f
        private set
    var scaleX: Float = 1f
        private set
    var scaleY: Float = 1f
        private set
    var rotationDeg: Float = 0f
        private set
    var shadowScale: Float = 1f
        private set
    var alpha: Float = 1f
        private set
    var shakePx: Float = 0f
        private set
    var lungePx: Float = 0f
        private set

    /**
     * 발소리 트리거용 스텝 카운터. 위상이 π를 넘을 때(=발이 땅에 닿는 순간)마다 1 증가한다.
     * 걷기 STEP_HZ 9 → 초당 9회. 렌더러는 두 번에 한 번만 재생해 초당 4.5회(보폭 2타일당 1회)로 맞춘다.
     * (원작 발소리 간격은 음악에 뭍혀 계측하지 못해, 걷기 속도에 맞춘 설정값으로 두었다.)
     */
    var stepSeq: Long = 0L
        private set

    private var lastStepIndex = 0

    private var movingSinceMs = 0L
    private var wasMoving = false
    private var attackStartedMs = 0L
    private var attackUntilMs = 0L
    private var hitStartedMs = 0L
    private var hitUntilMs = 0L
    private var deadStartedMs = 0L

    val attacking: Boolean get() = attackUntilMs > attackStartedMs
    val hitActive: Boolean get() = hitUntilMs > hitStartedMs

    fun face(direction: Int) {
        if (direction in 0..7) this.direction = direction
    }

    fun startAttack(nowMs: Long) {
        attackStartedMs = nowMs
        attackUntilMs = nowMs + ATTACK_MS
    }

    fun startHit(nowMs: Long) {
        hitStartedMs = nowMs
        hitUntilMs = nowMs + HIT_MS
    }

    /**
     * 한 프레임 갱신.
     * @param dtMs 프레임 간격(ms)
     * @param moving 이번 프레임에 실제로 이동 중인가(서버 좌표가 움직였는가)
     * @param inputDx 조이스틱 x(-1..1)
     * @param inputDy 조이스틱 y(-1..1)
     * @param speedTiles 초당 이동 타일(정본 [MoveSpeed.TILES_PER_SECOND] = 4.0)
     * @param hp 현재 HP(0이면 사망 상태)
     */
    fun update(
        dtMs: Float,
        moving: Boolean,
        inputDx: Float,
        inputDy: Float,
        speedTiles: Float,
        hp: Int,
        nowMs: Long,
    ) {
        // ---- 방향: 입력이 있으면 히스테리시스로 갱신, 없으면 유지(공격 중에도 유지)
        if (inputDx != 0f || inputDy != 0f) {
            direction = Direction8.resolve(inputDx, inputDy, direction)
        }

        // ---- 이동 지속 시간
        if (moving) {
            if (!wasMoving) movingSinceMs = nowMs
        } else {
            movingSinceMs = 0L
        }
        wasMoving = moving
        val movingFor = if (movingSinceMs == 0L) 0L else nowMs - movingSinceMs

        // ---- 상태 우선순위
        val next = when {
            hp <= 0 -> {
                if (motion != Motion.DEAD) deadStartedMs = nowMs
                Motion.DEAD
            }
            nowMs < hitUntilMs -> Motion.HIT
            nowMs < attackUntilMs -> Motion.ATTACK
            moving && movingFor >= RUN_AFTER_MS -> Motion.RUN
            moving -> Motion.WALK
            else -> Motion.IDLE
        }
        if (next != motion || motionSinceMs == 0L) motionSinceMs = nowMs
        motion = next

        // ---- 위상·자세
        when (motion) {
            Motion.WALK, Motion.RUN -> {
                val speedFactor = (speedTiles / WALK_SPEED_TILES).coerceIn(0.5f, 1.6f)
                val runBoost = if (motion == Motion.RUN) RUN_PHASE_BOOST else 1f
                phase += (dtMs / 1000f) * STEP_HZ * PI.toFloat() * speedFactor * runBoost
                if (phase > 1_000_000f) phase -= 1_000_000f
                val stepIndex = (phase / PI.toFloat()).toInt()
                if (stepIndex != lastStepIndex) {
                    stepSeq += (stepIndex - lastStepIndex).coerceAtLeast(1).toLong()
                    lastStepIndex = stepIndex
                }
                val k = abs(sin(phase))
                bouncePx = -k * BOUNCE_PX
                scaleY = 0.97f + 0.06f * k
                scaleX = 1.03f - 0.06f * k
                rotationDeg = sin(phase) * rotationAmp(direction)
                shadowScale = 1.05f - 0.15f * k
                alpha = 1f
                shakePx = 0f
                lungePx = 0f
            }

            Motion.IDLE -> {
                phase = 0f
                lastStepIndex = 0
                bouncePx = sin(nowMs / 2000f * 2f * PI.toFloat()) * 1f
                scaleX = 1f
                scaleY = 1f
                rotationDeg = 0f
                shadowScale = 1f
                alpha = 1f
                shakePx = 0f
                lungePx = 0f
            }

            Motion.ATTACK -> {
                val elapsed = nowMs - attackStartedMs
                lungePx = if (elapsed <= LUNGE_MS) {
                    LUNGE_PX * (elapsed / LUNGE_MS.toFloat()).coerceIn(0f, 1f)
                } else {
                    val back = ((elapsed - LUNGE_MS) / (ATTACK_MS - LUNGE_MS).toFloat()).coerceIn(0f, 1f)
                    LUNGE_PX * (1f - back)
                }
                bouncePx = 0f
                scaleX = 1f
                scaleY = 1f
                rotationDeg = 0f
                shadowScale = 1f
                alpha = 1f
                shakePx = 0f
            }

            Motion.HIT -> {
                val elapsed = nowMs - hitStartedMs
                shakePx = if ((elapsed / 45) % 2 == 0L) 1f else -1f
                bouncePx = 0f
                scaleX = 1f
                scaleY = 1f
                rotationDeg = 0f
                shadowScale = 1f
                alpha = 1f
                lungePx = 0f
            }

            Motion.DEAD -> {
                val elapsed = nowMs - deadStartedMs
                alpha = (1f - elapsed / DEATH_MS.toFloat()).coerceIn(0f, 1f)
                shadowScale = 0.4f + 0.6f * alpha
                bouncePx = 0f
                rotationDeg = -20f * (1f - alpha)
                scaleX = 1f
                scaleY = 1f
                shakePx = 0f
                lungePx = 0f
            }
        }
    }

    private fun rotationAmp(direction: Int): Float = when (direction) {
        Direction8.UP, Direction8.DOWN -> 2.5f
        Direction8.LEFT, Direction8.RIGHT -> 1.5f
        else -> 2.0f
    }

    companion object {
        const val ATTACK_MS = 420L
        const val LUNGE_MS = 90L
        const val LUNGE_PX = 12f
        const val HIT_MS = 90L
        const val DEATH_MS = 600L
        const val RUN_AFTER_MS = 1_200L
        const val STEP_HZ = 9f
        const val RUN_PHASE_BOOST = 1.6f
        const val WALK_SPEED_TILES = MoveSpeed.TILES_PER_SECOND
        const val BOUNCE_PX = 3f
    }
}
