package m.redmoonm.client

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import m.redmoonm.client.game.ChatLine
import m.redmoonm.client.net.GameClient
import m.redmoonm.client.net.NetworkMonitor
import m.redmoonm.client.protocol.CharacterListMsg
import m.redmoonm.client.protocol.EnterWorldMsg
import m.redmoonm.client.protocol.InventoryListMsg
import m.redmoonm.client.protocol.LoginResultMsg
import m.redmoonm.client.util.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.time.Duration
import java.util.Collections

/**
 * 생명주기·네트워크 전환 5시나리오를 **실제 클라이언트 코드 + 실제 로컬 게임 서버**로 돌린다.
 *
 * 실행 방법(증거 생성):
 *   `work/redmoon/evidence/run-client-scenarios.sh 'm.redmoonm.client.LifecycleScenarioTest' lifecycle`
 * 스크립트가 .NET 서버를 127.0.0.1:5556 에 띄우고 이 시험을 돌린다. 서버가 없으면(CI 단위 테스트)
 * 시험은 건너뛴다 — 실패로 만들지 않는다.
 *
 * 에뮬레이터/실기기가 아니라 **안드로이드 런타임을 JVM 에서 재현하는 Robolectric** 이라는 점은
 * 보고에 그대로 적는다. 여기서 검증되는 것은 앱 코드의 판단·프로토콜·재접속 흐름이지, 기기의
 * 무선 모듈이나 발열이 아니다.
 */
@RunWith(RobolectricTestRunner::class)
class LifecycleScenarioTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun requireLocalServer() {
        // 앱이 남기는 Log 를 그대로 표준 출력에 흘려 증거 로그로 남긴다(GameClient·NetworkMonitor 태그).
        org.robolectric.shadows.ShadowLog.stream = System.out
        assumeTrue("로컬 게임 서버(127.0.0.1:5556)가 없어 건너뜁니다", serverReachable())
    }

    // ------------------------------------------------------------ 하네스

    /** 한 명의 플레이어를 흉내 내는 하네스: 로그인 → 캐릭터 생성/선택 → 월드 진입을 자동으로 한다. */
    private inner class Harness(val tag: String) : GameClient.Listener {

        val events: MutableList<String> = Collections.synchronizedList(ArrayList())
        val account = "e2e" + (System.nanoTime() % 900_000 + 100_000)
        val password = "pass1234"
        val characterName = "테" + (System.nanoTime() % 90_000 + 10_000)
        val prefs = Prefs(context).apply { serverUrl = SERVER }
        val client = GameClient(prefs)
        var duplicateText: String? = null
        var createdOnce = false
        var enteredOnce = false

        init {
            client.setListener(this)
        }

        fun login() {
            client.connect()
            client.login(account, password)
            record("login 요청 account=$account")
        }

        fun enterWorld(timeoutMs: Long = 15_000): Boolean {
            if (!pumpUntil(timeoutMs) { client.phase == GameClient.Phase.CHARACTER_SELECT && !createdOnce }) {
                // 이미 목록이 온 경우도 있다
            }
            return pumpUntil(timeoutMs) { client.phase == GameClient.Phase.IN_WORLD && client.state.self != null }
        }

        fun close() {
            try {
                client.shutdown()
            } catch (_: Exception) {
            }
        }

        private fun record(line: String) {
            events.add(line)
            println("CLIENT-EVIDENCE [$tag] $line")
        }

        override fun onPhase(phase: GameClient.Phase, message: String) =
            record("phase=$phase · $message")

        override fun onLoginResult(result: LoginResultMsg) =
            record("login success=${result.success} msg=${result.message} token=${result.sessionToken.take(6)}…")

        override fun onCharacterList(list: CharacterListMsg) {
            record("characters=${list.characters.map { it.name }} code=${list.code}")
            if (list.code != 0) return
            if (list.characters.isEmpty() && !createdOnce) {
                createdOnce = true
                client.createCharacter(characterName, 1)
                return
            }
            val target = list.characters.firstOrNull { it.name == characterName }
                ?: list.characters.firstOrNull()
                ?: return
            if (!enteredOnce && client.phase != GameClient.Phase.IN_WORLD) {
                enteredOnce = true
                client.setCharacterForResume(target.id, target.name)
                client.enterWorld(target.id, target.name)
            }
        }

        override fun onWorldEntered(result: EnterWorldMsg) {
            record(
                "world success=${result.success} name=${result.name} id=${result.characterId} " +
                    "pos=(${result.x},${result.y}) map=${result.mapId}",
            )
            if (result.success) enteredOnce = true
        }

        override fun onChat(line: ChatLine) = Unit

        override fun onInventory(list: InventoryListMsg) = Unit

        override fun onConnectionLost(reason: String, willReconnect: Boolean) =
            record("lost reason=$reason willReconnect=$willReconnect")

        override fun onNotice(text: String) = record("notice=$text")

        override fun onPing(roundTripMs: Long) = Unit

        override fun onError(code: Int, text: String, relatedOpcode: Int) =
            record("error code=$code text=$text op=$relatedOpcode")

        override fun onReconnected() = record("reconnected · phase=${client.phase}")

        override fun onDuplicateLogin(text: String) {
            duplicateText = text
            record("DUPLICATE text=$text")
        }

        override fun onLinkChanged(from: NetworkMonitor.LinkKind, to: NetworkMonitor.LinkKind, text: String) =
            record("link ${from.label} → ${to.label} · $text")
    }

    private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
            if (condition()) {
                shadowOf(Looper.getMainLooper()).idle()
                return true
            }
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return condition()
    }

    private fun positionOf(client: GameClient): Pair<Float, Float>? =
        client.state.self?.let { it.mover.toX to it.mover.toY }

    // ------------------------------------------------------------ 1. 백그라운드 30초 후 복귀

    @Test
    fun backgroundThirtySecondsThenResume() {
        val h = Harness("bg30")
        h.login()
        assertTrue("월드 진입 실패", h.enterWorld())
        val before = positionOf(h.client)
        val beforeId = h.client.state.self?.characterId

        // 30초를 실제로 기다리지 않는다: 백그라운드 시작 시각을 30초 과거로 준다.
        val now = System.currentTimeMillis()
        h.client.onAppPaused(now - 30_000)
        h.client.onAppResumed(now)
        val back = pumpUntil(20_000) {
            h.client.phase == GameClient.Phase.IN_WORLD && h.client.state.self != null
        }
        val after = positionOf(h.client)
        println("CLIENT-EVIDENCE [bg30] before=$before after=$after id=$beforeId→${h.client.state.self?.characterId}")
        println("CLIENT-EVIDENCE [bg30] events=${h.events.joinToString(" | ")}")
        assertTrue("복귀 후 월드 상태가 아니다(phase=${h.client.phase})", back)
        assertEquals(beforeId, h.client.state.self?.characterId)
        assertEquals("좌표가 복원되지 않았다", before, after)
        h.close()
    }

    // ------------------------------------------------------------ 1-b. 짧은 백그라운드(앱 전환) = 재로그인 없이 유지

    @Test
    fun tenSecondBackgroundVerifiesAliveWithoutRelogin() {
        val h = Harness("bg10")
        h.login()
        assertTrue("월드 진입 실패", h.enterWorld())
        val loginsBefore = h.events.count { it.startsWith("login success") }

        // 실제 시각을 10초 과거로 두고 복귀한다(내부 타이머가 실제 시계와 맞물려 돌게).
        val now = System.currentTimeMillis()
        h.client.onAppPaused(now - 10_000)
        h.client.onAppResumed(now)
        // 생존 확인(1.5초)이 끝날 시간을 준다.
        pumpUntil(4_000) { false }
        val loginsAfter = h.events.count { it.startsWith("login success") }
        println("CLIENT-EVIDENCE [bg10] phase=${h.client.phase} logins=$loginsBefore→$loginsAfter")
        println("CLIENT-EVIDENCE [bg10] events=${h.events.takeLast(4).joinToString(" | ")}")
        assertEquals("짧은 복귀에서 재로그인이 일어났다", loginsBefore, loginsAfter)
        assertEquals(GameClient.Phase.IN_WORLD, h.client.phase)
        h.close()
    }

    // ------------------------------------------------------------ 2. 프로세스 종료 후 재시작

    @Test
    fun processDeathThenRestartReturnsToLastCharacter() {
        val h = Harness("cold")
        h.login()
        assertTrue("월드 진입 실패", h.enterWorld())
        val before = positionOf(h.client)
        val beforeId = h.client.state.self?.characterId
        val tokenSaved = h.prefs.resumeToken.isNotEmpty()
        println("CLIENT-EVIDENCE [cold] 토큰 저장=$tokenSaved age=${h.prefs.resumeTokenAgeMs()}ms 캐릭터=${h.prefs.lastCharacterName}(${h.prefs.lastCharacterId})")
        assertTrue("재개 토큰이 저장되지 않았다", tokenSaved)
        assertEquals(beforeId, h.prefs.lastCharacterId)

        // 프로세스 강제 종료: shutdown() 을 부르지 않는다(그 길로는 오지 않는다). 새 프로세스가 같은 저장소를 읽는다.
        val restarted = Harness("cold2")
        val restored = restarted.client.restoreLastSession()
        println("CLIENT-EVIDENCE [cold] restoreLastSession=$restored")
        assertTrue("저장된 세션으로 복귀하지 못했다", restored)
        val back = pumpUntil(20_000) {
            restarted.client.phase == GameClient.Phase.IN_WORLD && restarted.client.state.self != null
        }
        println("CLIENT-EVIDENCE [cold] before=$before after=${positionOf(restarted.client)}")
        println("CLIENT-EVIDENCE [cold] events=${restarted.events.joinToString(" | ")}")
        assertTrue("재시작 후 월드에 복귀하지 못했다(phase=${restarted.client.phase})", back)
        assertEquals(beforeId, restarted.client.state.self?.characterId)
        assertEquals("좌표가 복원되지 않았다", before, positionOf(restarted.client))
        h.close()
        restarted.close()
    }

    // ------------------------------------------------------------ 3. Wi-Fi → LTE

    @Test
    fun wifiToCellularReconnectsAndResyncs() {
        val h = Harness("wifi2lte")
        h.login()
        assertTrue("월드 진입 실패", h.enterWorld())
        val before = positionOf(h.client)

        h.client.onLinkChanged(NetworkMonitor.LinkKind.WIFI, NetworkMonitor.LinkKind.CELLULAR)
        val back = pumpUntil(25_000) {
            h.client.phase == GameClient.Phase.IN_WORLD && h.client.state.self != null
        }
        println("CLIENT-EVIDENCE [wifi2lte] before=$before after=${positionOf(h.client)}")
        println("CLIENT-EVIDENCE [wifi2lte] events=${h.events.joinToString(" | ")}")
        assertTrue("전환 후 재연결되지 않았다(phase=${h.client.phase})", back)
        assertTrue("전환 안내가 화면에 가지 않았다", h.events.any { it.startsWith("link Wi-Fi → 모바일 데이터") })
        assertEquals(before, positionOf(h.client))
        h.close()
    }

    // ------------------------------------------------------------ 4. LTE → Wi-Fi (끊김 포함)

    @Test
    fun cellularToWifiAndLinkLossRecovery() {
        val h = Harness("lte2wifi")
        h.login()
        assertTrue("월드 진입 실패", h.enterWorld())

        h.client.onLinkChanged(NetworkMonitor.LinkKind.CELLULAR, NetworkMonitor.LinkKind.WIFI)
        assertTrue(
            "LTE→Wi-Fi 후 재연결 실패(phase=${h.client.phase})",
            pumpUntil(25_000) { h.client.phase == GameClient.Phase.IN_WORLD },
        )

        // 네트워크가 완전히 끊졌다가 돌아오는 경우
        h.client.onLinkChanged(NetworkMonitor.LinkKind.WIFI, NetworkMonitor.LinkKind.NONE)
        val lostPhase = h.client.phase
        println("CLIENT-EVIDENCE [lte2wifi] 링크 끊김 phase=$lostPhase events=${h.events.takeLast(3)}")
        assertEquals(GameClient.Phase.RECONNECTING, lostPhase)

        h.client.onLinkChanged(NetworkMonitor.LinkKind.NONE, NetworkMonitor.LinkKind.WIFI)
        val back = pumpUntil(25_000) {
            h.client.phase == GameClient.Phase.IN_WORLD && h.client.state.self != null
        }
        println("CLIENT-EVIDENCE [lte2wifi] 복구=$back events=${h.events.joinToString(" | ")}")
        assertTrue("링크 복구 후 월드에 돌아오지 못했다(phase=${h.client.phase})", back)
        h.close()
    }

    // ------------------------------------------------------------ 5. 중복 세션

    @Test
    fun duplicateSessionKicksPreviousClient() {
        val first = Harness("dup1")
        first.login()
        assertTrue("첫 클라이언트 월드 진입 실패", first.enterWorld())

        val second = Harness("dup2")
        // 같은 계정으로 다른 기기에서 접속
        second.client.connect()
        second.client.login(first.account, first.password)

        val secondIn = pumpUntil(25_000) {
            second.client.phase == GameClient.Phase.IN_WORLD && second.client.state.self != null
        }
        val kicked = pumpUntil(10_000) { first.duplicateText != null }
        println("CLIENT-EVIDENCE [dup] 이전 세션 통지=${first.duplicateText} phase=${first.client.phase}")
        println("CLIENT-EVIDENCE [dup] 첫 클라이언트 events=${first.events.joinToString(" | ")}")
        println("CLIENT-EVIDENCE [dup] 새 클라이언트 phase=${second.client.phase}")
        println("CLIENT-EVIDENCE [dup] server=${serverHealth()}")

        assertTrue("새 접속이 월드에 들어가지 못했다", secondIn)
        assertTrue("이전 세션이 중복 로그인 통지를 받지 못했다", kicked)
        assertEquals(GameClient.Phase.LOGIN_REQUIRED, first.client.phase)
        // 자동 재접속 흔적(다시 RECONNECTING)이 없어야 한다 — 서로 계속 끊는 루프 방지
        val afterKick = first.events.dropWhile { !it.startsWith("DUPLICATE") }
        assertTrue("중복 종료 후 자동 재접속이 일어났다: $afterKick", afterKick.none { it.startsWith("phase=RECONNECTING") })
        first.close()
        second.close()
    }

    companion object {
        private const val SERVER = "ws://127.0.0.1:5556/ws"

        private fun serverReachable(): Boolean = try {
            Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress("127.0.0.1", 5556), 300)
                true
            }
        } catch (e: Exception) {
            false
        }

        /** 서버 측 재접속 카운터(증거용). */
        private fun serverHealth(): String? = try {
            val url = URL("http://127.0.0.1:5556/health")
            (url.openConnection() as HttpURLConnection).run {
                connectTimeout = 500
                readTimeout = 500
                inputStream.bufferedReader().readText().also { disconnect() }
            }
        } catch (e: Exception) {
            null
        }
    }
}
