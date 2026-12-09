package m.eldarn.client.render

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import m.eldarn.client.game.MoveSpeed
import m.eldarn.client.iso.Tech001Tables

/**
 * 8방향 스프라이트 인덱스.
 *
 * 인덱스 순서(자산 atlas ± ③ 규격과 동일):
 * 0 down · 1 down_left · 2 left · 3 up_left · 4 up · 5 up_right · 6 right · 7 down_right
 *
 * 각도 정의: 아래(down)을 0°로 두고 **시계방향**으로 45°씩. 화면 좌표는 y가 아래로 증가하므로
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

/**
 * 캐릭터 애니메이션 상태 — ART-TECH-001 §5.1 **10모션**.
 *
 * 재생 순서(우선순위 높은 쪽이 이김):
 *   DEATH > HIT > ATTACK > CAST > BLOCK > DODGE > INTERACT > RUN > WALK > IDLE
 *
 * 원본 8프레임 공격을 클라이언트 판정 창(420ms)에 맞춰 재생하는 것처럼,
 * 비루프 모션은 [MotionPlay.fitMs] 로 시간을 맞춰 **모든 프레임이 보이게** 한다.
 */
enum class Motion {
    IDLE, WALK, RUN, ATTACK, CAST, HIT, DEATH, BLOCK, DODGE, INTERACT,
}

/** 모션별 재생 규격(표 인덱스 = [Tech001Tables.MOTION_KEYS] 순서와 같다). */
object MotionPlay {
    private val KEYS = arrayOf("idle", "walk", "run", "attack", "cast", "hit", "death", "block", "dodge", "interact")

    /** 클라이언트 재생 창(ms). 원본 fps 는 이 창 안에서 균등 배분된다. */
    private val FIT_MS = longArrayOf(0L, 0L, 0L, 420L, 720L, 260L, 800L, 560L, 380L, 640L)

    val COUNT get() = KEYS.size

    fun index(motion: Motion): Int = motion.ordinal

    fun of(index: Int): Motion = Motion.entries[index.coerceIn(0, Motion.entries.size - 1)]

    fun key(motion: Motion): String = KEYS[motion.ordinal]

    fun frames(motion: Motion): Int = Tech001Tables.MOTION_FRAMES[motion.ordinal]

    fun fps(motion: Motion): Float = Tech001Tables.MOTION_FPS[motion.ordinal]

    fun loop(motion: Motion): Boolean = Tech001Tables.MOTION_LOOP[motion.ordinal]

    fun fitMs(motion: Motion): Long = FIT_MS[motion.ordinal]

    /** 원본 규격만큼의 길이(ms). 루프 모션의 한 바퀴. */
    fun specMs(motion: Motion): Long = (frames(motion) * 1000f / fps(motion)).roundToInt().toLong()

    /** 경과 ms → 프레임 인덱스. 루프는 반복, 비루프는 [fitMs] 창에 맞춰 마지막 프레임에서 멈춘다. */
    fun frameIndex(motion: Motion, elapsedMs: Long): Int {
        val n = frames(motion)
        if (n <= 1) return 0
        val e = elapsedMs.coerceAtLeast(0L)
        if (loop(motion)) {
            val duration = n * 1000f / fps(motion)
            val f = floor(e / duration * n).toInt()
            return ((f % n) + n) % n
        }
        val fit = fitMs(motion).coerceAtLeast(1L)
        val f = (e.toFloat() / fit * n).toInt()
        return f.coerceIn(0, n - 1)
    }

    /** 비루프 모션이 끝났는가(마지막 프레임 도달). */
    fun finished(motion: Motion, elapsedMs: Long): Boolean = !loop(motion) && elapsedMs >= fitMs(motion)

    /** 순수 규격 fps 로 재생했을 때의 프레임(골든 씬·문서 대조용). */
    fun specFrameIndex(motion: Motion, elapsedMs: Long): Int {
        val n = frames(motion)
        val f = (elapsedMs / 1000f * fps(motion)).toInt()
        return if (loop(motion)) ((f % n) + n) % n else f.coerceIn(0, n - 1)
    }
}

/**
 * 캐릭터 애니메이션 상태머신.
 *
 * 순수 Kotlin(안드로이드 의존 없음)이라 JVM 단위 테스트로 전이·수치를 검증한다.
 * 스프라이트 자체는 ①②③ 자산의 10모션 × 8방향을 그대로 쓰고, 이 클래스는
 *  - 어느 모션을 재생할지(우선순위)
 *  - 몇 번째 프레임인지([frameIndex])
 *  - 발소리·먼지 트리거([stepSeq], [contactSeq])
 *  - 자세 보정(피격 흔들림·공격 돌진·사망 알파)
 * 만 정한다.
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
     * 발소리 트리거용 스텝 카운터. 위상이 π를 넘을 때마다(발이 땅에 닿는 순간) 1 증가한다.
     * 걷기 STEP_HZ 9 → 초당 9회. 렌더러는 두 번에 한 번만 재생해 초당 4.5회로 맞춘다.
     */
    var stepSeq: Long = 0L
        private set

    /** 달리기·회피의 발자국/먼지 트리거(초당 12회 상한). [stepSeq] 와 별개다. */
    var contactSeq: Long = 0L
        private set

    private var lastStepIndex = 0
    private var lastContactAtMs = 0L

    private var movingSinceMs = 0L
    private var wasMoving = false
    private var attackStartedMs = 0L
    private var attackUntilMs = 0L
    private var castStartedMs = 0L
    private var castUntilMs = 0L
    private var hitStartedMs = 0L
    private var hitUntilMs = 0L
    private var blockStartedMs = 0L
    private var blockUntilMs = 0L
    private var dodgeStartedMs = 0L
    private var dodgeUntilMs = 0L
    private var interactStartedMs = 0L
    private var interactUntilMs = 0L
    private var deadStartedMs = 0L

    val attacking: Boolean get() = attackUntilMs > attackStartedMs
    val hitActive: Boolean get() = hitUntilMs > hitStartedMs
    val casting: Boolean get() = castUntilMs > castStartedMs
    val dodging: Boolean get() = dodgeUntilMs > dodgeStartedMs
    val blocking: Boolean get() = blockUntilMs > blockStartedMs
    val interacting: Boolean get() = interactUntilMs > interactStartedMs

    /** 현재 모션의 재생 경과(ms). */
    fun elapsed(nowMs: Long): Long = (nowMs - motionSinceMs).coerceAtLeast(0L)

    /** 지금 그릴 프레임 인덱스(0..frames-1). */
    fun frameIndex(nowMs: Long): Int = MotionPlay.frameIndex(motion, elapsed(nowMs))

    /** 원본 규격 fps 기준 프레임(골든 씬·검증용). */
    fun specFrameIndex(nowMs: Long): Int = MotionPlay.specFrameIndex(motion, elapsed(nowMs))

    fun face(direction: Int) {
        if (direction in 0..7) this.direction = direction
    }

    fun startAttack(nowMs: Long) {
        attackStartedMs = nowMs
        attackUntilMs = nowMs + ATTACK_MS
    }

    fun startCast(nowMs: Long) {
        castStartedMs = nowMs
        castUntilMs = nowMs + MotionPlay.fitMs(Motion.CAST)
    }

    fun startHit(nowMs: Long) {
        hitStartedMs = nowMs
        hitUntilMs = nowMs + HIT_MS
    }

    fun startBlock(nowMs: Long) {
        blockStartedMs = nowMs
        blockUntilMs = nowMs + MotionPlay.fitMs(Motion.BLOCK)
    }

    fun startDodge(nowMs: Long) {
        dodgeStartedMs = nowMs
        dodgeUntilMs = nowMs + MotionPlay.fitMs(Motion.DODGE)
    }

    fun startInteract(nowMs: Long) {
        interactStartedMs = nowMs
        interactUntilMs = nowMs + MotionPlay.fitMs(Motion.INTERACT)
    }

    /** 서버 사망 확정. 부활하면 hp 가 0보다 커져 자동으로 IDLE 로 돌아온다. */
    fun startDeath(nowMs: Long) {
        if (motion != Motion.DEATH) deadStartedMs = nowMs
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
                if (motion != Motion.DEATH) deadStartedMs = nowMs
                Motion.DEATH
            }
            nowMs < hitUntilMs -> Motion.HIT
            nowMs < attackUntilMs -> Motion.ATTACK
            nowMs < castUntilMs -> Motion.CAST
            nowMs < blockUntilMs -> Motion.BLOCK
            nowMs < dodgeUntilMs -> Motion.DODGE
            nowMs < interactUntilMs -> Motion.INTERACT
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
                    if (nowMs - lastContactAtMs >= CONTACT_MIN_MS) {
                        contactSeq++
                        lastContactAtMs = nowMs
                    }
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
                bouncePx = sin(nowMs / 2000f * 2f * PI.toFloat()) * 0.6f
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

            Motion.CAST, Motion.INTERACT, Motion.BLOCK -> {
                bouncePx = 0f
                scaleX = 1f
                scaleY = 1f
                rotationDeg = 0f
                shadowScale = 1f
                alpha = 1f
                shakePx = 0f
                lungePx = 0f
            }

            Motion.DODGE -> {
                // 회피: 짧은 잔상이 남도록 알파를 살짝 낮추고 뒤로 젖힌다.
                lungePx = 0f
                bouncePx = 0f
                scaleX = 1f
                scaleY = 1f
                rotationDeg = 0f
                shadowScale = 0.9f
                alpha = 0.92f
                shakePx = 0f
            }

            Motion.HIT -> {
                val elapsed = nowMs - hitStartedMs
                shakePx = if ((elapsed / 45) % 2 == 0L) 1.4f else -1.4f
                bouncePx = 0f
                scaleX = 1f
                scaleY = 1f
                rotationDeg = 0f
                shadowScale = 1f
                alpha = 1f
                lungePx = 0f
            }

            Motion.DEATH -> {
                val elapsed = nowMs - deadStartedMs
                alpha = (1f - elapsed / DEATH_MS.toFloat() * 0.55f).coerceIn(0.45f, 1f)
                shadowScale = 0.4f + 0.6f * alpha
                bouncePx = 0f
                rotationDeg = 0f
                scaleX = 1f
                scaleY = 1f
                shakePx = 0f
                lungePx = 0f
            }
        }
    }

    /** 지금 프레임이 발 접지 프레임인가(먼지·발자국 트리거). */
    fun isContactFrame(nowMs: Long): Boolean = when (motion) {
        Motion.WALK, Motion.RUN -> {
            val n = MotionPlay.frames(motion)
            val f = frameIndex(nowMs)
            f == 0 || f == n / 2
        }
        Motion.DODGE -> frameIndex(nowMs) == 1
        else -> false
    }

    private fun rotationAmp(direction: Int): Float = when (direction) {
        Direction8.UP, Direction8.DOWN -> 2.5f
        Direction8.LEFT, Direction8.RIGHT -> 1.5f
        else -> 2.0f
    }

    companion object {
        /** 공격 판정 창(서버·클라 계약). 8프레임 클립을 이 창에 맞춰 재생한다. */
        const val ATTACK_MS = 420L
        const val LUNGE_MS = 90L
        const val LUNGE_PX = 12f
        const val HIT_MS = 260L
        const val DEATH_MS = 800L
        const val RUN_AFTER_MS = 1_200L
        const val STEP_HZ = 9f
        const val RUN_PHASE_BOOST = 1.6f
        const val WALK_SPEED_TILES = MoveSpeed.TILES_PER_SECOND
        const val BOUNCE_PX = 3f

        /** 발자국·먼지 최소 간격(ms) = 초당 12회 상한. */
        const val CONTACT_MIN_MS = 83L
    }
}
