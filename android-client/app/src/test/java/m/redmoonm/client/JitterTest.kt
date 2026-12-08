package m.redmoonm.client

import m.redmoonm.client.net.Jitter
import m.redmoonm.client.net.ReconnectPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 재시도 지터 시험(CL-08).
 *
 * 백오프 1·2·4·8초에 ±20% 를 흩뿌려, 같은 순간에 끊긴 여러 기기가 동시에 몰리지 않게 한다.
 * 상·하한을 벗어나지 않는지, 지터를 끄면 기존 값 그대로인지 본다.
 */
class JitterTest {

    @Test
    fun zeroRatioKeepsDelayExactly() {
        val jitter = Jitter.ratio(0.0)
        repeat(50) { assertEquals(4_000L, jitter.apply(4_000L)) }
    }

    @Test
    fun ratioStaysWithinBounds() {
        val jitter = Jitter.ratio(0.2, Random(7))
        repeat(1_000) {
            val value = jitter.apply(2_000L)
            assertTrue("값 $value 가 ±20% 를 벗어남", value in 1_600L..2_400L)
        }
    }

    @Test
    fun jitterActuallySpreads() {
        val jitter = Jitter.ratio(0.2, Random(11))
        val values = (1..200).map { jitter.apply(1_000L) }.distinct()
        assertTrue("지터가 한 값으로 고정됨: $values", values.size > 10)
    }

    @Test
    fun reconnectPolicyUsesJitterWithinBounds() {
        val policy = ReconnectPolicy(jitter = Jitter.ratio(0.2, Random(3)))
        policy.setCredentialsAvailable(true)
        val action = policy.onSocketLost(0L) as ReconnectPolicy.Action.ConnectResume
        assertTrue("지연 ${action.delayMs}", action.delayMs in 800L..1_200L)
    }

    @Test
    fun defaultPolicyHasNoJitter() {
        val policy = ReconnectPolicy()
        policy.setCredentialsAvailable(true)
        val action = policy.onSocketLost(0L) as ReconnectPolicy.Action.ConnectResume
        assertEquals(1_000L, action.delayMs)
    }
}
