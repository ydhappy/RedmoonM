package m.redmoonm.client

import m.redmoonm.client.lifecycle.AppLifecyclePolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 백그라운드·복귀 정책 시험(CL-06).
 *
 * 기준: 서버 재개 유예 30초, 재개 토큰 파일 신뢰 20초, 5초 이상이면 생존 확인.
 */
class AppLifecyclePolicyTest {

    private fun policy() = AppLifecyclePolicy(networkGraceMs = 30_000, verifyAfterMs = 5_000, resumeSafeMs = 20_000)

    @Test
    fun briefSwitchKeepsConnectionQuietly() {
        val p = policy()
        p.onPaused(1_000)
        val result = p.onResumed(1_500, inWorld = true, socketAlive = true, hasCredentials = true, resumeTokenFresh = true)
        assertEquals(AppLifecyclePolicy.Decision.NONE, result.decision)
        assertEquals(500L, result.backgroundMs)
    }

    @Test
    fun threeSecondBackgroundWithLiveSocketStaysQuiet() {
        val p = policy()
        p.onPaused(10_000)
        val result = p.onResumed(13_000, inWorld = true, socketAlive = true, hasCredentials = true, resumeTokenFresh = true)
        assertEquals(AppLifecyclePolicy.Decision.NONE, result.decision)
        assertEquals(3_000L, result.backgroundMs)
    }

    @Test
    fun threeSecondBackgroundVerifiesSocketBeforeTrustingIt() {
        val p = policy()
        p.onPaused(10_000)
        val result = p.onResumed(18_000, inWorld = true, socketAlive = true, hasCredentials = true, resumeTokenFresh = true)
        assertEquals(AppLifecyclePolicy.Decision.VERIFY, result.decision)
        assertEquals(8_000L, result.backgroundMs)
    }

    @Test
    fun thirtySecondBackgroundFallsBackToFullLoginEvenWithSocket() {
        val p = policy()
        p.onPaused(100_000)
        val result = p.onResumed(130_000, inWorld = true, socketAlive = true, hasCredentials = true, resumeTokenFresh = true)
        assertEquals(AppLifecyclePolicy.Decision.FULL_LOGIN, result.decision)
        assertEquals(30_000L, result.backgroundMs)
    }

    @Test
    fun deadSocketWithinGraceResumesSession() {
        val p = policy()
        p.onPaused(100_000)
        val result = p.onResumed(112_000, inWorld = true, socketAlive = false, hasCredentials = true, resumeTokenFresh = true)
        assertEquals(AppLifecyclePolicy.Decision.RESUME, result.decision)
    }

    @Test
    fun deadSocketWithoutFreshTokenLogsInAgain() {
        val p = policy()
        p.onPaused(100_000)
        val result = p.onResumed(125_000, inWorld = true, socketAlive = false, hasCredentials = true, resumeTokenFresh = false)
        assertEquals(AppLifecyclePolicy.Decision.FULL_LOGIN, result.decision)
    }

    @Test
    fun deadSocketWithoutCredentialsRequiresLogin() {
        val p = policy()
        p.onPaused(100_000)
        val result = p.onResumed(125_000, inWorld = true, socketAlive = false, hasCredentials = false, resumeTokenFresh = false)
        assertEquals(AppLifecyclePolicy.Decision.REQUIRE_LOGIN, result.decision)
    }

    @Test
    fun outsideWorldDoesNothing() {
        val p = policy()
        p.onPaused(100_000)
        val result = p.onResumed(160_000, inWorld = false, socketAlive = true, hasCredentials = true, resumeTokenFresh = true)
        assertEquals(AppLifecyclePolicy.Decision.NONE, result.decision)
    }

    @Test
    fun decisionIsConsumedOnce() {
        val p = policy()
        p.onPaused(100_000)
        assertEquals(AppLifecyclePolicy.Decision.VERIFY, p.onResumed(109_000, true, true, true, true).decision)
        // 같은 pause 에 대해 두 번 복귀 처리를 하지 않는다(중복 재접속 방지).
        assertEquals(AppLifecyclePolicy.Decision.NONE, p.onResumed(109_100, true, true, true, true).decision)
    }
}
