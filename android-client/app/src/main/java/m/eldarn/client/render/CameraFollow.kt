package m.eldarn.client.render

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sign

/**
 * 카메라 추적 — 2026-12-09 리니지1 판독 반영.
 *
 * 원작 계측
 *  - 캐릭터는 화면 중앙에 **고정**되고, 스크롤이 곧 이동이다(프레임 간 배경 변위 = 이동량, 잔여 오프셋 ≤2px).
 *  - 걷기 5타일/초에서도 캐릭터가 중심에서 밀리지 않는다.
 *
 * 이전 구현의 결함
 *  - `cam += (target-cam) * 0.12 * (dt/16.67)` — 프레임률에 따라 추종 시간상수가 달라지고
 *    (30fps 130ms, 60fps 60ms), 걷기 중 캐릭터가 중심에서 ±1.3타일 밀렸다.
 *
 * 지금 방식
 *  - **데드존**: 중심에서 0.22타일 안에서는 카메라를 움직이지 않는다(미세 떨림·서버 10Hz 계단 흡수).
 *  - **프레임률 독립 보간**: `k = 1 - exp(-dt/90ms)` — 30fps든 120fps든 같은 시간상수.
 *  - **최대 지연 상한**: 2.2타일을 넘으면 끌어당겨, 급가속·순간이동에서 화면이 뒤처지지 않는다.
 *  - **충격 흔들림**: 피격·처치 임펄스(px)를 감쇠 사인으로 얹는다(월드 레이어에만, HUD 제외).
 *
 * 순수 Kotlin(안드로이드 의존 없음) — JVM 단위 테스트로 시간상수·데드존·클램프를 검증한다.
 */
class CameraFollow(
    private val deadZoneTiles: Float = 0.22f,
    private val smoothingMs: Float = 90f,
    private val maxLagTiles: Float = 2.2f,
    private val snapTiles: Float = 3.5f,
) {

    /** 카메라 중심(타일 좌표). */
    var x: Float = Float.NaN
        private set
    var y: Float = Float.NaN
        private set

    /** 화면 흔들림 오프셋(px, 화면 배율 반영 전 값). */
    var shakeX: Float = 0f
        private set
    var shakeY: Float = 0f
        private set

    private var shakeStartMs = 0L
    private var shakeUntilMs = 0L
    private var shakeAmpPx = 0f

    val active: Boolean get() = !x.isNaN()

    /** 초기화·맵 전환처럼 화면을 즉시 맞춰야 할 때. */
    fun snap(tx: Float, ty: Float) {
        x = tx
        y = ty
    }

    /**
     * 한 프레임 갱신.
     * @param tx 대상(내 캐릭터) 타일 x
     * @param ty 대상 타일 y
     * @param dtMs 프레임 간격(ms)
     * @param nowMs 절대 시각(ms) — 흔들림 위상 기준
     */
    fun update(tx: Float, ty: Float, dtMs: Float, nowMs: Long) {
        if (x.isNaN() || y.isNaN()) {
            snap(tx, ty)
            updateShake(nowMs)
            return
        }
        val ax = abs(tx - x)
        val ay = abs(ty - y)
        if (ax > deadZoneTiles || ay > deadZoneTiles) {
            // 데드존 경계에 걸친 축만 목표를 잡는다(축별 독립).
            val targetX = if (ax > deadZoneTiles) tx - sign(tx - x) * deadZoneTiles else x
            val targetY = if (ay > deadZoneTiles) ty - sign(ty - y) * deadZoneTiles else y
            val k = (1f - exp(-dtMs.coerceIn(1f, 120f) / smoothingMs)).coerceIn(0f, 1f)
            x += (targetX - x) * k
            y += (targetY - y) * k

            val lagX = tx - x
            val lagY = ty - y
            val lagTiles = hypot(lagX, lagY)
            if (lagTiles > snapTiles) {
                // 맵 전환·텔레포트: 끌지 않고 즉시.
                x = tx
                y = ty
            } else if (lagTiles > maxLagTiles) {
                val s = maxLagTiles / lagTiles
                x = tx - lagX * s
                y = ty - lagY * s
            }
        }
        updateShake(nowMs)
    }

    /** 피격·처치 충격. 진행 중인 흔들림보다 약하면 무시한다(연타에 화면이 과하게 떨리지 않게). */
    fun impulse(ampPx: Float, durationMs: Long, nowMs: Long) {
        if (nowMs < shakeUntilMs && ampPx <= shakeAmpPx) return
        shakeAmpPx = ampPx.coerceAtMost(6f)
        shakeStartMs = nowMs
        shakeUntilMs = nowMs + durationMs.coerceAtLeast(16L)
    }

    private fun updateShake(nowMs: Long) {
        if (shakeAmpPx <= 0f || nowMs >= shakeUntilMs) {
            shakeX = 0f
            shakeY = 0f
            if (nowMs >= shakeUntilMs) shakeAmpPx = 0f
            return
        }
        val span = (shakeUntilMs - shakeStartMs).toFloat().coerceAtLeast(1f)
        val e = ((nowMs - shakeStartMs).toFloat() / span).coerceIn(0f, 1f)
        val decay = (1f - e) * (1f - e)
        val t = (nowMs - shakeStartMs) / 1000f
        shakeX = sin(t * 2f * PI.toFloat() * 30f) * shakeAmpPx * decay
        shakeY = cos(t * 2f * PI.toFloat() * 23f) * shakeAmpPx * decay * 0.7f
    }
}
