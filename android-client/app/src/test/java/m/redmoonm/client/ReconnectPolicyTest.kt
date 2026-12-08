package m.redmoonm.client

import m.redmoonm.client.net.ReconnectPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 재접속 상태 전이 테스트(설계서 07 §6.3 2026-12-08 갱신판).
 * - resumeToken 재개 → EnterWorld → 1초 내 첫 스냅샷까지 확인해야 성공
 * - 스냅샷 미수신은 실패로 보고 재시도
 * - 5회 후 수동 대기, resume 실패 시 전체 로그인 폴백 또는 로그인 화면
 */
class ReconnectPolicyTest {

    private fun policy(credentials: Boolean = true): ReconnectPolicy =
        ReconnectPolicy(maxAttempts = 5, graceMs = 45_000L, snapshotConfirmMs = 1_000L)
            .also { it.setCredentialsAvailable(credentials) }

    @Test
    fun normalResumeSucceedsOnlyAfterFirstSnapshot() {
        val policy = policy()
        val first = policy.onSocketLost(0L)
        assertTrue(first is ReconnectPolicy.Action.ConnectResume)
        first as ReconnectPolicy.Action.ConnectResume
        assertEquals(1, first.attempt)
        assertEquals(1_000L, first.delayMs)
        assertEquals(ReconnectPolicy.Status.RECONNECTING, policy.status)
        assertTrue(policy.resumePending)

        policy.onResumeAccepted(1_000L)
        assertTrue(policy.awaitingSnapshot)
        // success 응답만으로는 아직 CONNECTED 가 아니다(서버 재바인딩 누락 버그 대비)
        assertEquals(ReconnectPolicy.Status.RECONNECTING, policy.status)
        assertNull(policy.checkSnapshotTimeout(1_500L))

        assertTrue(policy.onSnapshotReceived())
        assertEquals(ReconnectPolicy.Status.CONNECTED, policy.status)
        assertEquals(0, policy.attempts)
        assertFalse(policy.awaitingSnapshot)
    }

    @Test
    fun missingSnapshotWithinOneSecondCountsAsFailure() {
        val policy = policy()
        policy.onSocketLost(0L)
        policy.onResumeAccepted(1_000L)
        val next = policy.checkSnapshotTimeout(2_100L)
        assertTrue(next is ReconnectPolicy.Action.ConnectResume)
        next as ReconnectPolicy.Action.ConnectResume
        assertEquals(2, next.attempt)
        assertEquals(2_000L, next.delayMs)
        assertEquals(ReconnectPolicy.Status.RECONNECTING, policy.status)
        assertFalse(policy.awaitingSnapshot)
    }

    @Test
    fun fiveFailedAttemptsSwitchToManualWait() {
        val policy = policy()
        var now = 0L
        var action: ReconnectPolicy.Action = policy.onSocketLost(now)
        var lastAttempt = 0
        repeat(5) { index ->
            assertTrue("${index + 1}번째 시도가 ConnectResume 이어야 합니다", action is ReconnectPolicy.Action.ConnectResume)
            action as ReconnectPolicy.Action.ConnectResume
            lastAttempt = action.attempt
            assertEquals(index + 1, action.attempt)
            policy.onResumeAccepted(now + 1_000L)
            now += 2_500L
            action = policy.checkSnapshotTimeout(now) ?: error("스냅샷 미수신이면 다음 행동이 있어야 합니다")
        }
        assertEquals(5, lastAttempt)
        assertEquals(ReconnectPolicy.Status.MANUAL_WAIT, policy.status)
        assertTrue(action is ReconnectPolicy.Action.WaitManual)
    }

    @Test
    fun resumeRejectedFallsBackToFullLoginWhenCredentialsExist() {
        val policy = policy(credentials = true)
        policy.onSocketLost(0L)
        val action = policy.onResumeRejected(5_000L)
        assertTrue(action is ReconnectPolicy.Action.FullLogin)
        assertTrue(policy.fullLoginPending)
        assertFalse(policy.resumePending)
    }

    @Test
    fun resumeRejectedWithoutCredentialsRequiresLogin() {
        val policy = policy(credentials = false)
        policy.onSocketLost(0L)
        val action = policy.onResumeRejected(5_000L)
        assertTrue(action is ReconnectPolicy.Action.RequireLogin)
        assertEquals(ReconnectPolicy.Status.LOGIN_REQUIRED, policy.status)
    }

    @Test
    fun expiredGraceSkipsResumeAndUsesFallback() {
        val policy = policy(credentials = true)
        policy.onSocketLost(0L)
        policy.onResumeAccepted(1_000L)
        // 45초 유예를 넘긴 뒤 실패 → resumeToken 은 만료: 전체 로그인 폴백
        val action = policy.checkSnapshotTimeout(46_000L)
        assertTrue(action is ReconnectPolicy.Action.FullLogin)
    }

    @Test
    fun fullLoginFailureSendsUserBackToLoginScreen() {
        val policy = policy(credentials = true)
        policy.onSocketLost(0L)
        assertTrue(policy.onResumeRejected(1_000L) is ReconnectPolicy.Action.FullLogin)
        val action = policy.onFullLoginRejected()
        assertTrue(action is ReconnectPolicy.Action.RequireLogin)
        assertEquals(ReconnectPolicy.Status.LOGIN_REQUIRED, policy.status)
    }

    @Test
    fun manualReconnectFromManualWaitStartsFreshSequence() {
        val policy = policy()
        policy.onUserStopped()
        assertEquals(ReconnectPolicy.Status.MANUAL_WAIT, policy.status)
        val action = policy.onManualReconnect(10_000L)
        assertTrue(action is ReconnectPolicy.Action.ConnectResume)
        (action as ReconnectPolicy.Action.ConnectResume).let {
            assertEquals(1, it.attempt)
            assertEquals(1_000L, it.delayMs)
        }
        assertEquals(ReconnectPolicy.Status.RECONNECTING, policy.status)
    }

    @Test
    fun statusLabelsMatchDesign() {
        val policy = policy()
        assertEquals("연결됨", policy.statusLabel())
        policy.onSocketLost(0L)
        assertEquals("재접속 중 (1/5)", policy.statusLabel())
        policy.onUserStopped()
        assertEquals("연결 끊김 (수동 대기)", policy.statusLabel())
        policy.onLoginRequired()
        assertEquals("로그인 필요", policy.statusLabel())
    }
}
