package m.redmoonm.client.net

/**
 * 재접속 상태 머신(설계서 07 §6.3, 2026-12-08 갱신판).
 *
 * 순서
 *  1. 소켓 끊김 → 45초 유예 안에서 `Login(account, "", resumeToken)` 로 1차 재개(최대 5회, 백오프 1·2·4·8·12초)
 *  2. 재개 응답 success → `EnterWorld` 재전송 → **1초 안에 첫 WorldSnapshot(104)을 받아야 성공**
 *     (success 응답만으로 완료 처리하지 않는다 — 서버 재바인딩 누락 버그가 있었다)
 *  3. 실패/만료 → 저장한 자격증명이 있으면 전체 Login(account, password, "") + EnterWorld 로 폴백
 *     없으면 로그인 화면(LOGIN_REQUIRED)
 *  4. 5회를 다 쓰면 수동 대기(MANUAL_WAIT). 무한 자동 재시도 금지
 *
 * 이 클래스는 Android에 의존하지 않는다(순수 Kotlin) — JVM 테스트로 상태 전이를 검증한다.
 */
class ReconnectPolicy(
    private val maxAttempts: Int = 5,
    private val graceMs: Long = 45_000L,
    private val snapshotConfirmMs: Long = 1_000L,
    private val backoffMs: List<Long> = listOf(1_000L, 2_000L, 4_000L, 8_000L, 12_000L),
    /** 1·2·4·8초 백오프에 ±지터를 붙인다(기본 없음 — 단위 테스트는 결정적). */
    private val jitter: Jitter = Jitter.NONE,
) {

    enum class Status {
        CONNECTED,
        RECONNECTING,
        MANUAL_WAIT,
        LOGIN_REQUIRED,
    }

    sealed class Action {
        /** 지금 소켓을 열고 resumeToken으로 로그인해야 한다. [delayMs] 뒤에 시도. */
        data class ConnectResume(val attempt: Int, val delayMs: Long) : Action()

        /** resumeToken이 실패했고 저장된 자격증명으로 전체 로그인을 시도한다. */
        data class FullLogin(val attempt: Int) : Action()

        /** 자동 재시도를 멈추고 배너의 [재연결] 버튼을 기다린다. */
        object WaitManual : Action()

        /** 저장된 자격증명이 없어 로그인 화면으로 보내야 한다. */
        object RequireLogin : Action()

        /** 할 일 없음(성공 상태). */
        object None : Action()
    }

    var status: Status = Status.CONNECTED
        private set

    var attempts: Int = 0
        private set

    /** true 면 다음 연결은 resumeToken 로그인으로 시작한다. */
    var resumePending: Boolean = false
        private set

    /** true 면 다음 연결은 비밀번호 로그인으로 시작한다. */
    var fullLoginPending: Boolean = false
        private set

    /** resume 로그인 뒤 EnterWorld까지 보냈고 첫 스냅샷을 기다리는 중. */
    var awaitingSnapshot: Boolean = false
        private set

    private var lostAtMs: Long = 0L
    private var confirmDeadlineMs: Long = 0L
    private var hasCredentials: Boolean = false

    fun statusLabel(): String = when (status) {
        Status.CONNECTED -> "연결됨"
        Status.RECONNECTING -> "재접속 중 ($attempts/$maxAttempts)"
        Status.MANUAL_WAIT -> "연결 끊김 (수동 대기)"
        Status.LOGIN_REQUIRED -> "로그인 필요"
    }

    /** 로그인 정보가 메모리에 있는지(비밀번호는 저장하지 않는다). */
    fun setCredentialsAvailable(available: Boolean) {
        hasCredentials = available
    }

    fun markConnected() {
        status = Status.CONNECTED
        attempts = 0
        resumePending = false
        fullLoginPending = false
        awaitingSnapshot = false
        lostAtMs = 0L
        confirmDeadlineMs = 0L
    }

    /** 소켓이 끊겼을 때. */
    fun onSocketLost(now: Long): Action {
        if (status == Status.MANUAL_WAIT) return Action.WaitManual
        if (status == Status.LOGIN_REQUIRED) return Action.RequireLogin
        if (lostAtMs == 0L) lostAtMs = now
        awaitingSnapshot = false
        status = Status.RECONNECTING
        return scheduleAttempt(now)
    }

    private fun scheduleAttempt(now: Long): Action {
        if (attempts >= maxAttempts) return switchToManual()
        if (now - lostAtMs > graceMs) {
            // 유예 시간이 지났다: resumeToken은 만료됐으므로 폴백만 가능하다.
            return if (hasCredentials) {
                status = Status.RECONNECTING
                attempts++
                fullLoginPending = true
                resumePending = false
                Action.FullLogin(attempts)
            } else {
                status = Status.LOGIN_REQUIRED
                Action.RequireLogin
            }
        }
        val delay = jitter.apply(backoffMs[attempts.coerceAtMost(backoffMs.size - 1)]).coerceAtLeast(0L)
        attempts++
        resumePending = true
        fullLoginPending = false
        return Action.ConnectResume(attempts, delay)
    }

    /** resumeToken 로그인을 보낸 뒤 응답이 success 일 때. EnterWorld도 보낸 상태로 본다. */
    fun onResumeAccepted(now: Long) {
        awaitingSnapshot = true
        confirmDeadlineMs = now + snapshotConfirmMs
        resumePending = false
    }

    /** 첫 스냅샷을 받았다. 재접속 성공으로 확정한다. */
    fun onSnapshotReceived(): Boolean {
        if (!awaitingSnapshot) return false
        awaitingSnapshot = false
        confirmDeadlineMs = 0L
        status = Status.CONNECTED
        attempts = 0
        resumePending = false
        fullLoginPending = false
        return true
    }

    /** 1초 안에 스냅샷이 오지 않았는지 확인한다. 아직 기다리는 중이면 null. */
    fun checkSnapshotTimeout(now: Long): Action? {
        if (!awaitingSnapshot) return null
        if (now <= confirmDeadlineMs) return null
        awaitingSnapshot = false
        confirmDeadlineMs = 0L
        status = Status.RECONNECTING
        return scheduleAttempt(now)
    }

    /** resumeToken이 거부됐을 때(만료·무효). */
    fun onResumeRejected(now: Long): Action {
        awaitingSnapshot = false
        confirmDeadlineMs = 0L
        resumePending = false
        if (hasCredentials && now - lostAtMs <= graceMs) {
            // 남은 유예 안에서는 전체 로그인으로 한 번 더 시도할 수 있다.
            status = Status.RECONNECTING
            attempts++
            if (attempts > maxAttempts) return switchToManual()
            fullLoginPending = true
            return Action.FullLogin(attempts)
        }
        if (!hasCredentials) {
            status = Status.LOGIN_REQUIRED
            return Action.RequireLogin
        }
        return switchToManual()
    }

    /** 전체 로그인도 실패했을 때. */
    fun onFullLoginRejected(): Action {
        status = Status.LOGIN_REQUIRED
        fullLoginPending = false
        attempts = 0
        return Action.RequireLogin
    }

    /** 배너의 [재연결] 버튼. 수동 대기에서도 1회는 즉시 시도한다. */
    fun onManualReconnect(now: Long): Action {
        lostAtMs = now
        attempts = 0
        status = Status.RECONNECTING
        awaitingSnapshot = false
        return scheduleAttempt(now)
    }

    /** 배너의 [✕] 또는 사용자가 나갔을 때. */
    fun onUserStopped() {
        status = Status.MANUAL_WAIT
        awaitingSnapshot = false
        resumePending = false
        fullLoginPending = false
    }

    /** 세션 만료(ErrorCode 13) 등 다시 로그인해야 하는 상태. */
    fun onLoginRequired() {
        status = Status.LOGIN_REQUIRED
        awaitingSnapshot = false
        resumePending = false
        fullLoginPending = false
        attempts = 0
    }

    private fun switchToManual(): Action {
        status = Status.MANUAL_WAIT
        resumePending = false
        fullLoginPending = false
        awaitingSnapshot = false
        return Action.WaitManual
    }
}
