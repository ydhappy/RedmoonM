package m.eldarn.client.net

import android.os.Handler
import android.os.Looper
import android.util.Log
import m.eldarn.client.game.ChatLine
import m.eldarn.client.game.CombatPing
import m.eldarn.client.game.GameState
import m.eldarn.client.lifecycle.AppLifecyclePolicy
import m.eldarn.client.protocol.CharacterListMsg
import m.eldarn.client.protocol.CharacterSummary
import m.eldarn.client.protocol.ChatBroadcastMsg
import m.eldarn.client.protocol.ClientMessages
import m.eldarn.client.protocol.CombatEventMsg
import m.eldarn.client.protocol.DeathNoticeMsg
import m.eldarn.client.protocol.EnterWorldMsg
import m.eldarn.client.protocol.EntityEnterMsg
import m.eldarn.client.protocol.EntityLeaveMsg
import m.eldarn.client.protocol.ErrorResultMsg
import m.eldarn.client.protocol.Frame
import m.eldarn.client.protocol.FrameCodec
import m.eldarn.client.protocol.InventoryListMsg
import m.eldarn.client.protocol.LoginResultMsg
import m.eldarn.client.protocol.MailContentMsg
import m.eldarn.client.protocol.MailResultMsg
import m.eldarn.client.protocol.MapChangeResultMsg
import m.eldarn.client.protocol.MvpEffectMsg
import m.eldarn.client.protocol.Op
import m.eldarn.client.protocol.PongMsg
import m.eldarn.client.protocol.ProtocolException
import m.eldarn.client.protocol.ServerError
import m.eldarn.client.protocol.SkillCastResultMsg
import m.eldarn.client.protocol.StatUpdateMsg
import m.eldarn.client.protocol.WorldSnapshotMsg
import m.eldarn.client.render.SkillCatalog
import m.eldarn.client.render.SkillSpec
import m.eldarn.client.util.Prefs
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit

/**
 * 게임 서버 연결과 프로토콜 처리.
 *
 * - 전송은 OkHttp WebSocket(바이너리 메시지 1개 = 프레임 1개)만 쓰고,
 *   프레임 코덱·패킷 해석·상태 반영은 이 앱의 Kotlin 코드가 한다.
 * - 상태 갱신과 리스너 호출은 모두 메인 스레드에서 한다(렌더 스레드는 GameState만 읽는다).
 * - 연결이 끊기면 45초 유예 안에서 resumeToken으로 세션을 이어 붙인다(설계서 07 §6.3).
 *   실패하면 저장하지 않은 비밀번호 대신, 화면에서 다시 로그인하도록 CLOSED로 넘긴다.
 */
class GameClient(private val prefs: Prefs) {

    enum class Phase {
        IDLE,
        CONNECTING,
        CONNECTED,
        LOGGING_IN,
        CHARACTER_SELECT,
        ENTERING_WORLD,
        IN_WORLD,
        RECONNECTING,
        MANUAL_WAIT,
        LOGIN_REQUIRED,
        CLOSED,
    }

    interface Listener {
        fun onPhase(phase: Phase, message: String)
        fun onLoginResult(result: LoginResultMsg)
        fun onCharacterList(list: CharacterListMsg)
        fun onWorldEntered(result: EnterWorldMsg)
        fun onChat(line: ChatLine)
        fun onInventory(list: InventoryListMsg)
        fun onConnectionLost(reason: String, willReconnect: Boolean)
        fun onNotice(text: String)
        fun onPing(roundTripMs: Long)
        fun onError(code: Int, text: String, relatedOpcode: Int)

        /** 재접속이 첫 스냅샷까지 확인되어 성공했다. */
        fun onReconnected()

        /**
         * 같은 계정으로 다른 곳에서 접속해 이 세션이 서버에서 끊겼다(ErrorCode 61).
         * 자동 재접속하지 않고 화면에 이유를 보여 줘야 한다.
         */
        fun onDuplicateLogin(text: String) {}

        /**
         * Wi-Fi ↔ 모바일 데이터 전환 등 링크가 바뀌었다. [text] 는 화면에 그대로 보여 줄 한국어 문장이다.
         */
        fun onLinkChanged(from: NetworkMonitor.LinkKind, to: NetworkMonitor.LinkKind, text: String) {}

        /** 우편 결과(128). 읽음 응답에 본문(155)이 이어 오고, 그때 [onMailContent] 가 온다. */
        fun onMailResult(result: MailResultMsg) {}

        /** 우편 본문(155) — 정본 개정 85bf8d1. 2단계 우편 화면이 쓴다. */
        fun onMailContent(content: MailContentMsg) {}

        /**
         * 전투 확정 결과 1건(140 또는 149의 대상 1건). 화면은 이 값으로 데미지·치명타·회복 수치를 낸다.
         * 상태(GameState)에도 같은 것이 쌓이므로 화면이 필요 없으면 무시해도 된다.
         */
        fun onCombat(ping: CombatPing) {}

        /** 내가 쓰러졌다(141). 부활 카운트다운·화면을 띄워야 한다. */
        fun onDeath(notice: DeathNoticeMsg) {}

        /** 부활·능력치 갱신(142)으로 사망 상태가 풀렸다. */
        fun onRespawned() {}
    }

    val state = GameState()

    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private var socket: WebSocket? = null

    /** 우리가 닫은 소켓. 그 소켓의 onClosed/onFailure 콜백은 무시한다. */
    private var closingSocket: WebSocket? = null
    private var decoder = FrameCodec.Decoder()

    private var account: String = ""
    private var password: String = ""
    private var sessionToken: String = ""
    private var characterId: Long = 0L
    private var characterName: String = ""
    private var sequence = 0

    private var listener: Listener? = null
    private var closedByUser = false
    private val reconnect = ReconnectPolicy(jitter = Jitter.ratio(0.2))
    private val lifecycle = AppLifecyclePolicy()
    private var pingSentAtMs = 0L
    private val chatTimes = ArrayDeque<Long>()

    /** 복귀 후 생존 확인 마감(ms). 이 시각까지 첫 스냅샷이 없으면 재접속한다. */
    private var resumeVerifyDeadlineMs = 0L

    /** 생존 확인을 시작할 때의 마지막 스냅샷 시각(이후 새 스냅샷이 와야 살아 있다). */
    private var resumeVerifyBaselineMs = 0L

    /** 다른 곳에서 접속해 끊겼는지. 이 경우 자동 재접속하지 않는다. */
    private var kickedByDuplicate = false

    /** 프로세스 재시작 뒤 재개 토큰으로 이어 붙이는 첫 연결인지. */
    private var coldResumeAttempt = false

    /** 마지막으로 보낸 스킬 id — 거절(ErrorResult)을 받으면 그 스킬의 낙관적 쿨다운을 푼다. */
    private var pendingSkillId = 0

    /** EnterWorld 요청 뒤 EnterWorldResult를 아직 받지 않았는지(스냅샷 선도착 판별). */
    private var enterWorldResultSeen = true

    /** EnterWorldResult보다 먼저 스냅샷이 왔는지. 실패 응답이면 이미 반영한 상태를 되돌린다. */
    private var snapshotBeforeEnterResult = false

    @Volatile
    var phase: Phase = Phase.IDLE
        private set

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    // ------------------------------------------------------------ 앱 생명주기·네트워크 전환 (CL-06, CL-08)

    /**
     * 홈·화면 끔 등으로 백그라운드에 들어갔다. 소켓은 끊지 않는다(설계서 20 §4).
     * 안드로이드는 백그라운드에서 소켓을 정리해 주지 않으므로, 복귀 때 생존을 확인한다.
     */
    fun onAppPaused(nowMs: Long = System.currentTimeMillis()) {
        if (phase == Phase.IDLE) return
        lifecycle.onPaused(nowMs)
        Log.i(
            TAG,
            "LIFECYCLE pause phase=$phase inWorld=${characterId > 0L && state.self != null} " +
                "socket=${socket != null}",
        )
    }

    /**
     * 백그라운드에서 돌아왔다. [AppLifecyclePolicy] 가 정한 대로 소켓 생존 확인·세션 재개·재로그인 중
     * 하나를 수행한다. 어떤 경우에도 조용히 넘기지 않는다(로그 1줄 + 화면 안내).
     */
    fun onAppResumed(nowMs: Long = System.currentTimeMillis()) {
        if (closedByUser || kickedByDuplicate) {
            Log.i(TAG, "LIFECYCLE resume 무시(사용자 종료 또는 중복 세션) phase=$phase")
            return
        }
        if (phase == Phase.IDLE) {
            Log.i(TAG, "LIFECYCLE resume phase=IDLE · 할 일 없음")
            return
        }
        val decision = lifecycle.onResumed(
            nowMs = nowMs,
            inWorld = characterId > 0L && state.self != null,
            socketAlive = socket != null,
            hasCredentials = password.isNotEmpty(),
            resumeTokenFresh = resumeTokenAvailable(),
        )
        Log.i(
            TAG,
            "LIFECYCLE resume background=${decision.backgroundMs}ms decision=${decision.decision} " +
                "· ${decision.reason}",
        )
        when (decision.decision) {
            AppLifecyclePolicy.Decision.NONE -> Unit
            AppLifecyclePolicy.Decision.VERIFY -> verifyAliveAfterResume(decision.reason, nowMs)
            AppLifecyclePolicy.Decision.RESUME -> forceReconnect(resume = true, reason = decision.reason)
            AppLifecyclePolicy.Decision.FULL_LOGIN -> forceReconnect(resume = false, reason = decision.reason)
            AppLifecyclePolicy.Decision.REQUIRE_LOGIN -> {
                listener?.onConnectionLost(decision.reason, false)
                setPhase(Phase.LOGIN_REQUIRED, decision.reason)
                listener?.onNotice(decision.reason)
            }
        }
    }

    /**
     * Wi-Fi ↔ 모바일 데이터 전환(CL-08). 전환이 감지되면 화면에 알리고, 월드에 있으면
     * 소켓을 새로 열어 지수 백오프로 다시 붙인 뒤 첫 스냅샷으로 재동기화한다.
     * 이전 소켓은 half-open 이라 살려 두면 "연결된 줄 아는" 상태가 된다.
     */
    fun onLinkChanged(from: NetworkMonitor.LinkKind, to: NetworkMonitor.LinkKind) {
        val text = when {
            to == NetworkMonitor.LinkKind.NONE -> "네트워크 연결이 끊겼습니다 · 다시 연결을 시도합니다"
            from == NetworkMonitor.LinkKind.NONE -> "${to.label} 연결됨 · 서버에 다시 연결합니다"
            else -> "${from.label} → ${to.label} 전환 · 연결을 다시 확인합니다"
        }
        Log.i(TAG, "NETWORK ${from.label} → ${to.label} phase=$phase inWorld=${characterId > 0L && state.self != null}")
        listener?.onLinkChanged(from, to, text)
        if (closedByUser || kickedByDuplicate) return
        if (characterId <= 0L || state.self == null) {
            // 로그인·캐릭터 화면: 화면 안내만 하고 기존 대기 상태를 어지럽히지 않는다.
            listener?.onNotice(text)
            return
        }
        if (to == NetworkMonitor.LinkKind.NONE) {
            // 끊긴 상태에서는 재시도해도 의미가 없다. 복귀(네트워크 재연결)를 기다린다.
            state.snapNextSnapshot = true
            closeSocket("link lost")
            setPhase(Phase.RECONNECTING, text)
            listener?.onConnectionLost(text, true)
            return
        }
        state.snapNextSnapshot = true
        closeSocket("link changed")
        reconnect.setCredentialsAvailable(password.isNotEmpty())
        applyAction(reconnect.onSocketLost(System.currentTimeMillis()), text)
    }

    /**
     * 프로세스가 죽었다 다시 살아났을 때 마지막 캐릭터로 복귀한다.
     *
     * - 저장한 재개 토큰이 살아 있으면(저장 후 [Prefs.RESUME_TOKEN_TTL_MS] 이내) 서버 유예 안이라
     *   로그인 화면 없이 그 캐릭터로 이어 붙는다. 성공하면 도착했던 위치는 첫 스냅샷으로 맞춘다.
     * - 토큰이 없거나 만료됐으면 false 를 주고, 화면은 저장한 아이디로 로그인을 받은 뒤
     *   캐릭터 목록에서 마지막 캐릭터로 들어간다([GameActivity] 가 한다).
     */
    fun restoreLastSession(): Boolean {
        val token = prefs.resumeToken
        val id = prefs.lastCharacterId
        val name = prefs.lastCharacterName
        if (token.isEmpty() || id <= 0L) {
            Log.i(TAG, "COLD 복귀 없음 · 토큰=${token.isNotEmpty()} 캐릭터=$id")
            return false
        }
        account = prefs.lastAccount
        sessionToken = token
        characterId = id
        characterName = name
        password = ""
        closedByUser = false
        kickedByDuplicate = false
        reconnect.markConnected()
        coldResumeAttempt = true
        state.snapNextSnapshot = true
        Log.i(TAG, "COLD 재개 시도 캐릭터=$name 토큰저장후=${prefs.resumeTokenAgeMs()}ms")
        openSocket()
        return true
    }

    /** 마지막 캐릭터로 돌아갈 수 있는 정보가 있는지(화면 안내용). */
    fun lastCharacterName(): String = prefs.lastCharacterName

    fun lastCharacterId(): Long = prefs.lastCharacterId

    /** 복귀 후 소켓 생존 확인: ping 을 보내고 마감까지 새 스냅샷이 오는지 본다. */
    private fun verifyAliveAfterResume(reason: String, nowMs: Long) {
        if (socket == null) {
            forceReconnect(resume = true, reason = reason)
            return
        }
        pingSentAtMs = nowMs
        sendRaw(ClientMessages.ping(nowMs))
        resumeVerifyBaselineMs = state.lastSnapshotAtMs
        resumeVerifyDeadlineMs = nowMs + RESUME_VERIFY_MS
        Log.i(TAG, "RESUME 생존 확인 · ${RESUME_VERIFY_MS}ms 안에 스냅샷 없으면 재접속")
        listener?.onNotice(reason)
    }

    /**
     * 소켓을 버리고 다시 연다. [resume] 가 true 면 resumeToken 재개, false 면 비밀번호 로그인.
     * 유예가 지난 경우엔 재개가 의미 없으므로 호출자가 false 를 준다.
     */
    private fun forceReconnect(resume: Boolean, reason: String) {
        if (characterId <= 0L) {
            setPhase(Phase.LOGIN_REQUIRED, reason)
            listener?.onNotice(reason)
            return
        }
        state.snapNextSnapshot = true
        cancelVerify()
        closeSocket(reason)
        reconnect.setCredentialsAvailable(password.isNotEmpty())
        resumeAttempt = resume
        pendingLogin = !resume
        if (!resume) sessionToken = ""
        setPhase(Phase.RECONNECTING, reason)
        listener?.onConnectionLost(reason, true)
        Log.i(TAG, "FORCE 재접속 resume=$resume · $reason")
        main.postDelayed({ if (!closedByUser && !kickedByDuplicate) openSocket() }, FORCE_RECONNECT_DELAY_MS)
    }

    private fun cancelVerify() {
        resumeVerifyDeadlineMs = 0L
        resumeVerifyBaselineMs = 0L
    }

    private fun resumeTokenAvailable(): Boolean =
        sessionToken.isNotEmpty() || prefs.resumeToken.isNotEmpty()

    // ------------------------------------------------------------ 연결

    fun connect() {
        closedByUser = false
        openSocket()
    }

    private fun openSocket() {
        if (socket != null) return
        val url = prefs.serverUrl
        setPhase(Phase.CONNECTING, "서버의 문을 두드리는 중…")
        decoder = FrameCodec.Decoder()
        val request = try {
            Request.Builder().url(url).header("User-Agent", "Eldarn-Android/${buildVersion()}").build()
        } catch (e: IllegalArgumentException) {
            setPhase(Phase.CLOSED, "서버 주소가 온전하지 않다")
            listener?.onNotice("서버 주소가 온전하지 않다: $url")
            return
        }
        socket = http.newWebSocket(request, SocketListener())
    }

    private fun buildVersion(): String = try {
        m.eldarn.client.BuildConfig.VERSION_NAME
    } catch (_: Throwable) {
        "dev"
    }

    private inner class SocketListener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            main.post {
                startPing()
                when {
                    coldResumeAttempt -> {
                        coldResumeAttempt = false
                        resumeAttempt = true
                        setPhase(Phase.RECONNECTING, "끊긴 자리를 잇는 중…")
                        sendLoginFrame(resume = true)
                    }

                    resumeAttempt -> {
                        setPhase(Phase.RECONNECTING, reconnect.statusLabel())
                        sendLoginFrame(resume = true)
                    }

                    reconnect.resumePending -> {
                        setPhase(Phase.RECONNECTING, reconnect.statusLabel())
                        sendLoginFrame(resume = true)
                    }

                    reconnect.fullLoginPending -> {
                        setPhase(Phase.RECONNECTING, reconnect.statusLabel())
                        sendLoginFrame(resume = false)
                    }

                    pendingLogin -> sendLoginFrame(resume = false)
                    else -> setPhase(Phase.CONNECTED, "서버와 닿았다")
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val frames = try {
                decoder.feed(bytes.toByteArray())
                val list = ArrayList<Frame>()
                while (true) {
                    val frame = decoder.next() ?: break
                    list.add(frame)
                }
                list
            } catch (e: ProtocolException) {
                Log.w(TAG, "프레임 해석 실패: ${e.message}")
                main.post {
                    listener?.onNotice("통신이 어긋나 연결을 닫는다")
                    closeSocket("protocol")
                    closedByUser = true // 같은 상태로 재접속하면 반복되므로 자동 재시도 금지
                    setPhase(Phase.CLOSED, "통신이 어긋났다")
                }
                return
            }
            if (frames.isEmpty()) return
            main.post { frames.forEach { handleFrame(it) } }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            main.post { handleSocketGone(reason.ifBlank { "연결이 닫혔다" }, webSocket) }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            main.post { handleSocketGone(t.message ?: "연결이 닿지 않았다", webSocket) }
        }
    }

    private var resumeAttempt: Boolean = false
    private var pendingLogin: Boolean = false

    private fun handleSocketGone(reason: String, from: WebSocket? = null) {
        // 우리가 정책상 닫은 소켓의 콜백이면 무시한다. 이걸 처리하면 재접속 시도가 두 번 겹치고
        // (1·2·4초 백오프 예산 소모) 화면에 "연결이 닿지 않았다"가 잘못 뜬다.
        if (from != null && from === closingSocket) {
            closingSocket = null
            socket = null
            stopPing()
            resumeVerifyDeadlineMs = 0L
            Log.i(TAG, "예정된 소켓 종료 콜백 무시 · $reason")
            return
        }
        socket = null
        stopPing()
        resumeVerifyDeadlineMs = 0L
        if (kickedByDuplicate) {
            // 이미 ErrorCode 61 처리에서 화면·상태를 정리했다. CLOSED 로 덮어 다시 로그인 화면을 깜빡이게 하지 않는다.
            Log.i(TAG, "DUPLICATE 소켓 종료 · 재접속 안 함")
            return
        }
        if (closedByUser) {
            setPhase(Phase.CLOSED, reason)
            return
        }
        if (characterId <= 0L) {
            setPhase(Phase.CLOSED, reason)
            listener?.onConnectionLost(reason, false)
            return
        }
        // 재접속 뒤 첫 스냅샷 좌표로 바로 맞춘다(로컬 위치로 먼저 그리지 않는다).
        state.snapNextSnapshot = true
        reconnect.setCredentialsAvailable(password.isNotEmpty())
        applyAction(reconnect.onSocketLost(System.currentTimeMillis()), reason)
    }

    /** 재접속 상태 머신의 결정을 실제 동작으로 옮긴다. */
    private fun applyAction(action: ReconnectPolicy.Action, reason: String = "") {
        when (action) {
            is ReconnectPolicy.Action.ConnectResume -> {
                resumeAttempt = true
                pendingLogin = false
                setPhase(Phase.RECONNECTING, reconnect.statusLabel())
                listener?.onConnectionLost(reason, true)
                main.postDelayed({ if (!closedByUser) openSocket() }, action.delayMs)
            }

            is ReconnectPolicy.Action.FullLogin -> {
                resumeAttempt = false
                setPhase(Phase.RECONNECTING, reconnect.statusLabel())
                listener?.onConnectionLost(reason, true)
                main.postDelayed({ if (!closedByUser) openSocket() }, 1_000L)
            }

            ReconnectPolicy.Action.WaitManual -> {
                resumeAttempt = false
                setPhase(Phase.MANUAL_WAIT, reconnect.statusLabel())
                listener?.onConnectionLost(reason.ifBlank { "연결이 끊겼다" }, false)
            }

            ReconnectPolicy.Action.RequireLogin -> {
                resumeAttempt = false
                characterId = 0L
                state.resetWorld()
                setPhase(Phase.LOGIN_REQUIRED, reconnect.statusLabel())
                listener?.onConnectionLost(reason.ifBlank { "다시 이름을 밝혀야 한다" }, false)
            }

            ReconnectPolicy.Action.None -> Unit
        }
    }

    private fun setPhase(next: Phase, message: String) {
        phase = next
        listener?.onPhase(next, message)
    }

    private fun startPing() {
        stopPing()
        main.postDelayed(pingTick, PING_INTERVAL_MS)
        main.postDelayed(watchdog, WATCHDOG_INTERVAL_MS)
    }

    private val pingTick = object : Runnable {
        override fun run() {
            if (socket == null) return
            pingSentAtMs = System.currentTimeMillis()
            sendRaw(ClientMessages.ping(pingSentAtMs))
            main.postDelayed(this, PING_INTERVAL_MS)
        }
    }

    /** 스냅샷 4초 무응답 감지 + 재접속 후 1초 내 첫 스냅샷 확인(설계서 07 §6.3). */
    private val watchdog = object : Runnable {
        override fun run() {
            if (socket == null) return
            val state = this@GameClient.state
            val now = System.currentTimeMillis()
            if (resumeVerifyDeadlineMs > 0L) {
                // 백그라운드 복귀 후 생존 확인: 마감 전에 새 스냅샷이 오면 살아 있는 소켓이다.
                if (now >= resumeVerifyDeadlineMs) {
                    val baseline = resumeVerifyBaselineMs
                    resumeVerifyDeadlineMs = 0L
                    if (state.lastSnapshotAtMs > baseline) {
                        Log.i(TAG, "RESUME 확인 OK · 스냅샷 수신(마지막 ${now - state.lastSnapshotAtMs}ms 전)")
                    } else {
                        Log.w(TAG, "RESUME 확인 실패 · 마감까지 스냅샷 없음 → 재접속")
                        state.snapNextSnapshot = true
                        closeSocket("resume verify timeout")
                        handleSocketGone("복귀 뒤 월드가 답하지 않는다")
                    }
                }
            } else if (reconnect.awaitingSnapshot) {
                val action = reconnect.checkSnapshotTimeout(now)
                if (action != null) {
                    Log.w(TAG, "재접속 후 1초 내 스냅샷 없음 → 재시도")
                    closeSocket("snapshot confirm timeout")
                    applyAction(action, "월드가 답하지 않는다")
                }
            } else if (phase == Phase.IN_WORLD && state.lastSnapshotAtMs > 0 &&
                now - state.lastSnapshotAtMs > SNAPSHOT_TIMEOUT_MS
            ) {
                Log.w(TAG, "스냅샷 4초 무응답 → 재접속")
                closeSocket("snapshot timeout")
                handleSocketGone("월드가 답하지 않는다")
            }
            main.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    private fun stopPing() {
        main.removeCallbacks(pingTick)
        main.removeCallbacks(watchdog)
    }

    // ------------------------------------------------------------ 송신

    private fun sendRaw(frame: ByteArray): Boolean {
        val ws = socket ?: return false
        return ws.send(ByteString.of(*frame))
    }

    fun login(accountName: String, passwordValue: String) {
        account = accountName.trim()
        password = passwordValue
        characterId = 0L
        sessionToken = ""
        resumeAttempt = false
        coldResumeAttempt = false
        kickedByDuplicate = false
        prefs.clearResumeToken()
        reconnect.markConnected()
        pendingLogin = true
        if (socket == null) {
            openSocket()
        } else {
            sendLoginFrame(resume = false)
        }
    }

    /** 메뉴 화면에 보여 줄 토큰 앞 8자. */
    fun sessionTokenPreview(): String = sessionToken.take(8)

    private fun sendLoginFrame(resume: Boolean) {
        pendingLogin = false
        setPhase(Phase.LOGGING_IN, if (resume) "끊긴 자리를 잇는 중…" else "이름을 확인하는 중…")
        val token = if (resume) sessionToken else ""
        val pass = if (resume) "" else password
        sendRaw(ClientMessages.login(account, pass, token))
    }

    fun requestCharacterList() {
        setPhase(Phase.CHARACTER_SELECT, "이름의 목록을 부르는 중…")
        sendRaw(ClientMessages.characterList())
    }

    fun createCharacter(name: String, characterClass: Int) {
        sendRaw(ClientMessages.createCharacter(name, characterClass))
    }

    fun enterWorld(id: Long, name: String) {
        characterId = id
        characterName = name
        enterWorldResultSeen = false
        snapshotBeforeEnterResult = false
        // 진입 첫 스냅샷은 보간하지 않고 그 좌표로 즉시 선다(0,0에서 미끄러지는 그림 금지).
        state.snapNextSnapshot = true
        setPhase(Phase.ENTERING_WORLD, "이름을 부르는 중…")
        sendRaw(ClientMessages.enterWorld(id, 0))
    }

    fun sendMove(x: Int, y: Int) {
        if (phase != Phase.IN_WORLD) return
        sequence = (sequence + 1) and 0xFFFF
        sendRaw(ClientMessages.move(x, y, sequence))
    }

    fun sendAttack(targetEntityId: Int) {
        if (phase != Phase.IN_WORLD) return
        sequence = (sequence + 1) and 0xFFFF
        sendRaw(ClientMessages.attack(targetEntityId, sequence))
    }

    /**
     * 스킬 사용 — MVP 프로필의 주 경로 `MvpUseSkill(68)`.
     * 쿨다운은 누르는 순간 낙관적으로 걸고, 서버 `MvpEffect(149)` 의 `cooldownMs`·`mpLeft` 로 확정한다.
     * 거절되면 `handleErrorCode` 가 그 스킬의 쿨다운을 푼다.
     */
    fun useSkill(skillId: Int, targetId: Int, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (phase != Phase.IN_WORLD) return false
        if (state.dead) return false
        val spec: SkillSpec = SkillCatalog.of(skillId) ?: return false
        pendingSkillId = skillId
        state.setCooldown(skillId, nowMs + spec.cooldownMs)
        val sent = sendRaw(ClientMessages.mvpUseSkill(skillId, targetId))
        if (!sent) state.clearCooldown(skillId)
        return sent
    }

    /** 부활 요청(60). 서버가 자동 부활시키기 전에 먼저 일어선다. */
    fun requestRespawn(): Boolean {
        if (characterId <= 0L) return false
        return sendRaw(ClientMessages.respawn())
    }

    /** 채팅은 초당 3회까지만 보낸다(설계서 07 §3.5). */
    fun sendChat(text: String, scope: Int = ChatBroadcastMsg.SCOPE_LOCAL): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.length > CHAT_MAX_LENGTH) {
            listener?.onNotice("채팅은 ${CHAT_MAX_LENGTH}자까지 보낼 수 있습니다")
            return false
        }
        val now = System.currentTimeMillis()
        while (chatTimes.isNotEmpty() && now - chatTimes.first() > 1000) chatTimes.removeFirst()
        if (chatTimes.size >= 3) {
            listener?.onNotice("채팅은 초당 3회까지 보낼 수 있습니다")
            return false
        }
        chatTimes.addLast(now)
        return sendRaw(ClientMessages.chat(trimmed, scope))
    }

    fun requestInventory() {
        if (characterId <= 0L) return
        sendRaw(ClientMessages.inventoryList(characterId))
    }

    /** 우편 읽음 — MailResult(128) 뒤에 MailContent(155)가 따로 온다(2단계 화면용). */
    fun requestMailRead(mailId: Long) {
        if (characterId <= 0L || mailId <= 0L) return
        sendRaw(ClientMessages.mailRead(mailId))
    }

    /** 상점 목록 — 바디는 shopId 4바이트(빈 바디면 서버가 1로 본다). */
    fun requestShopList(shopId: Int = 1) {
        if (characterId <= 0L) return
        sendRaw(ClientMessages.shopList(shopId))
    }

    /** 파티 룻 규칙·공유 반경 — 파티장만 성공한다(2단계 파티 화면용). */
    fun changePartySettings(lootRule: String, shareRadius: Int): Boolean {
        if (characterId <= 0L) return false
        return sendRaw(ClientMessages.partySettings(lootRule, shareRadius))
    }

    fun disconnect() {
        closedByUser = true
        kickedByDuplicate = false
        characterId = 0L
        sessionToken = ""
        resumeAttempt = false
        coldResumeAttempt = false
        cancelVerify()
        prefs.clearResumeToken()
        stopPing()
        closeSocket("사용자가 나갔습니다")
        reconnect.markConnected()
        state.resetWorld()
        setPhase(Phase.IDLE, "연결을 닫았다.")
    }

    /**
     * 액티비티가 정상 종료(finish)될 때. 프로세스 강제 종료와 달리 이 길로 오면
     * 재개 토큰을 지운다(앱을 닫았다 다시 열었을 때 몰래 재접속하지 않는다).
     */
    fun shutdown() {
        closedByUser = true
        cancelVerify()
        stopPing()
        closeSocket("activity destroyed")
        prefs.clearResumeToken()
        Log.i(TAG, "SHUTDOWN · 소켓 종료 · 재개 토큰 삭제")
    }

    /** 수동 재연결(재접속 배너 버튼). 수동 대기 상태에서도 1회는 시도한다. */
    fun reconnectNow() {
        if (closedByUser) return
        reconnect.setCredentialsAvailable(password.isNotEmpty())
        state.snapNextSnapshot = true
        applyAction(reconnect.onManualReconnect(System.currentTimeMillis()))
    }

    fun setCharacterForResume(id: Long, name: String) {
        if (id > 0L) {
            characterId = id
            characterName = name
            prefs.rememberCharacter(id, name)
        }
    }

    private fun closeSocket(reason: String) {
        val ws = socket
        socket = null
        stopPing()
        // 이미 소켓이 없는 상태에서 또 닫아도 직전에 닫은 소켓 참조를 지우지 않는다
        // (그 콜백이 진짜 소켓 끊김으로 둔갑해 재시도가 두 번 도는 것을 막는다).
        if (ws != null) closingSocket = ws
        try {
            ws?.close(1000, reason)
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------ 수신

    private fun handleFrame(frame: Frame) {
        if (!Op.isDispatchable(frame.opcode)) {
            // opcode 0(None)과 미지 오퍼코드는 프레임만 버리고 연결은 유지한다.
            Log.w(TAG, "알 수 없는 오퍼코드 ${frame.opcode} · ${frame.body.size}B 폐기")
            return
        }
        try {
            when (frame.opcode) {
                Op.LOGIN_RESULT -> handleLoginResult(LoginResultMsg.parse(frame.body))
                Op.CHARACTER_LIST -> {
                    val list = CharacterListMsg.parse(frame.body)
                    if (list.code != ServerError.NONE) {
                        // 월드 안에서 늦게 온 목록 오류(중복 이름 등)가 화면을 캐릭터 선택으로
                        // 되돌려 플레이를 끊지 않게 한다. 알림만 남긴다.
                        if (characterId > 0L && state.self != null) {
                            Log.w(TAG, "월드 중 캐릭터 목록 오류 code=${list.code} · ${list.notice}")
                            listener?.onError(list.code, list.notice, Op.CHARACTER_LIST)
                            state.appendSystem(list.notice)
                            return
                        }
                        setPhase(Phase.CHARACTER_SELECT, list.notice)
                        listener?.onError(list.code, list.notice, Op.CREATE_CHARACTER)
                    } else {
                        setPhase(Phase.CHARACTER_SELECT, list.notice.ifBlank { "이름을 고른다" })
                    }
                    listener?.onCharacterList(list)
                }

                Op.ENTER_WORLD_RESULT -> handleEnterWorld(EnterWorldMsg.parse(frame.body))
                Op.WORLD_SNAPSHOT -> {
                    val now = System.currentTimeMillis()
                    // 정본 프로토콜 §7.3: EnterWorld 직후 스냅샷이 EnterWorldResult보다 **먼저** 온다.
                    // 스냅샷을 버리거나 EnterWorldResult를 기다리지 않고 그 자리에서 반영한다(첫 프레임 유실 금지).
                    if (phase == Phase.ENTERING_WORLD && !enterWorldResultSeen) {
                        snapshotBeforeEnterResult = true
                        Log.i(TAG, "ENTER 첫 스냅샷이 EnterWorldResult보다 먼저 도착 · 선반영")
                    }
                    state.applySnapshot(WorldSnapshotMsg.parse(frame.body), now)
                    if (reconnect.awaitingSnapshot && reconnect.onSnapshotReceived()) {
                        // 첫 스냅샷까지 확인됐으니 이제 재접속 성공으로 본다.
                        setPhase(Phase.IN_WORLD, "끊긴 자리로 돌아왔다")
                        listener?.onReconnected()
                    }
                }

                // 델타·부가 통보 — 스냅샷이 정본이므로 있으면 반영하고 없으면 넘긴다.
                Op.ENTITY_ENTER -> state.mergeEntities(EntityEnterMsg.parse(frame.body).entities, System.currentTimeMillis())
                Op.ENTITY_LEAVE -> state.removeEntities(EntityLeaveMsg.parse(frame.body).ids)
                Op.MAP_CHANGE_RESULT -> {
                    val change = MapChangeResultMsg.parse(frame.body)
                    if (change.success) {
                        state.applyMapChange(change.mapId, change.mapName, change.x, change.y, System.currentTimeMillis())
                        listener?.onNotice("${change.mapName}으로 옮겨 섰다")
                    } else if (change.message.isNotBlank()) {
                        listener?.onNotice(change.message)
                    }
                }
                Op.EFFECTS_UPDATE -> Unit

                // ---- 전투·스킬·사망 (정본 140 · 149 · 119 · 141 · 142)
                Op.COMBAT_EVENT -> {
                    val event = CombatEventMsg.parse(frame.body)
                    val now = System.currentTimeMillis()
                    val miss = event.damage == 0 && !event.critical && !event.killed
                    val ping = CombatPing(
                        attackerId = event.attackerEntityId,
                        targetId = event.targetEntityId,
                        damage = event.damage,
                        critical = event.critical,
                        killed = event.killed,
                        kind = event.damageKind,
                        skillId = event.skillId,
                        hpLeft = event.targetHpLeft,
                        atMs = now,
                        heal = false,
                        miss = miss,
                    )
                    state.pushCombat(ping)
                    if (state.self?.entityId == event.targetEntityId) state.applyHp(event.targetHpLeft)
                    listener?.onCombat(ping)
                }

                Op.MVP_EFFECT -> {
                    val effect = MvpEffectMsg.parse(frame.body)
                    val now = System.currentTimeMillis()
                    val spec = SkillCatalog.of(effect.skillId)
                    val selfId = state.self?.entityId ?: -1
                    state.applyMp(effect.mpLeft)
                    state.setCooldown(effect.skillId, if (effect.cooldownMs > 0) now + effect.cooldownMs else 0L)
                    for (target in effect.targets) {
                        val heal = spec?.onSelf == true && target.entityId == selfId && target.damage > 0
                        val ping = CombatPing(
                            attackerId = selfId,
                            targetId = target.entityId,
                            damage = target.damage,
                            critical = target.critical,
                            killed = target.killed,
                            kind = CombatEventMsg.KIND_MAGIC,
                            skillId = effect.skillId.toString(),
                            hpLeft = target.hpLeft,
                            atMs = now,
                            heal = heal,
                        )
                        state.pushCombat(ping)
                        if (target.entityId == selfId) state.applyHp(target.hpLeft)
                        listener?.onCombat(ping)
                    }
                }

                Op.SKILL_CAST_RESULT -> {
                    val result = SkillCastResultMsg.parse(frame.body)
                    val now = System.currentTimeMillis()
                    val spec = SkillCatalog.resolve(result.skillId)
                    state.applyMp(result.mpLeft)
                    if (spec != null) {
                        state.setCooldown(
                            spec.id,
                            if (result.success && result.cooldownMs > 0) now + result.cooldownMs else 0L,
                        )
                    }
                    if (!result.success) {
                        listener?.onError(result.code, result.message, Op.SKILL_CAST)
                    } else if (result.message.isNotBlank()) {
                        state.appendSystem(result.message, now)
                    }
                }

                Op.DEATH_NOTICE -> {
                    val notice = DeathNoticeMsg.parse(frame.body)
                    val now = System.currentTimeMillis()
                    state.markDead(notice.killerName, notice.penaltyExp, notice.respawnSeconds, now)
                    if (notice.message.isNotBlank()) state.appendSystem(notice.message, now)
                    listener?.onDeath(notice)
                }

                Op.STAT_UPDATE -> {
                    val stats = StatUpdateMsg.parse(frame.body)
                    val wasDead = state.dead
                    state.applyStats(stats.hp, stats.maxHp, stats.mp, stats.maxMp)
                    if (wasDead && !state.dead) listener?.onRespawned()
                }

                Op.MAIL_RESULT -> listener?.onMailResult(MailResultMsg.parse(frame.body))
                Op.MAIL_CONTENT -> listener?.onMailContent(MailContentMsg.parse(frame.body))
                Op.CHAT_BROADCAST -> {
                    val message = ChatBroadcastMsg.parse(frame.body)
                    val now = System.currentTimeMillis()
                    state.appendChat(message, now)
                    listener?.onChat(ChatLine(message.scope, message.from, message.text, now))
                }

                Op.INVENTORY_LIST_RESULT -> {
                    val list = InventoryListMsg.parse(frame.body)
                    state.setInventory(list.items, list.gold)
                    listener?.onInventory(list)
                }

                Op.ERROR_RESULT -> {
                    val error = ErrorResultMsg.parse(frame.body)
                    val text = error.message.ifBlank { ServerError.describe(error.code) }
                    handleErrorCode(error.code, text, error.relatedOpcode)
                }

                Op.PONG -> {
                    val pong = PongMsg.parse(frame.body)
                    val rtt = if (pong.clientTimeMs > 0) System.currentTimeMillis() - pong.clientTimeMs else -1
                    if (rtt in 0..60_000) {
                        state.setPing(rtt)
                        listener?.onPing(rtt)
                    }
                }
            }
        } catch (e: ProtocolException) {
            Log.w(TAG, "패킷 해석 실패 opcode=${frame.opcode}: ${e.message}")
        }
    }

    private fun handleLoginResult(result: LoginResultMsg) {
        listener?.onLoginResult(result)
        if (!result.success) {
            if (resumeAttempt) {
                // resumeToken 만료 → 자격증명이 있으면 전체 로그인 폴백, 없으면 로그인 화면
                resumeAttempt = false
                sessionToken = ""
                prefs.clearResumeToken()
                applyAction(reconnect.onResumeRejected(System.currentTimeMillis()), result.message)
                return
            }
            if (reconnect.fullLoginPending) {
                applyAction(reconnect.onFullLoginRejected(), result.message)
                return
            }
            setPhase(Phase.CONNECTED, result.message.ifBlank { ServerError.describe(result.code) })
            listener?.onError(result.code, result.message, Op.LOGIN)
            return
        }

        sessionToken = result.sessionToken
        if (sessionToken.isNotEmpty()) prefs.resumeToken = sessionToken
        if (characterId > 0L) {
            // 재접속: 곧바로 캐릭터로 입장(이미 월드에 있으면 AlreadyInWorld 로 응답)
            enterWorld(characterId, characterName)
        } else {
            requestCharacterList()
        }
    }

    private fun handleEnterWorld(result: EnterWorldMsg) {
        enterWorldResultSeen = true
        if (!result.success) {
            // 이미 월드에 있는 세션(재접속) — 선도착 스냅샷이 정본이므로 되돌리지 않는다.
            if (result.code == ServerError.ALREADY_IN_WORLD && characterId > 0L) {
                state.primeSelf(characterId, characterName, state.self?.entityId ?: 0)
                snapshotBeforeEnterResult = false
                if (reconnect.status == ReconnectPolicy.Status.RECONNECTING) {
                    reconnect.onResumeAccepted(System.currentTimeMillis())
                    setPhase(Phase.RECONNECTING, "끊긴 자리를 확인하는 중…")
                } else {
                    setPhase(Phase.IN_WORLD, "월드에 있다.")
                }
                return
            }
            // 선도착 스냅샷으로 이미 상태를 채웠다면 되돌린다(반쯤 들어간 화면을 남기지 않는다).
            if (snapshotBeforeEnterResult) {
                Log.w(TAG, "ENTER 거절 · 선반영 스냅샷 되돌림 code=${result.code}")
                state.resetWorld()
                snapshotBeforeEnterResult = false
            }
            setPhase(Phase.CHARACTER_SELECT, result.message.ifBlank { ServerError.describe(result.code) })
            listener?.onError(result.code, result.message, Op.ENTER_WORLD)
            return
        }
        characterId = result.characterId
        characterName = result.name
        resumeAttempt = false
        if (snapshotBeforeEnterResult) {
            // 스냅샷이 이미 self 를 채웠다. 여기서는 이름·캐릭터 id만 확정한다(좌표·HP 유지).
            Log.i(TAG, "ENTER 스냅샷 선반영 유지 · 캐릭터=${result.name}(${result.characterId})")
            snapshotBeforeEnterResult = false
        }
        prefs.rememberCharacter(result.characterId, result.name)
        if (sessionToken.isNotEmpty()) prefs.resumeToken = sessionToken
        // 스냅샷이 먼저 왔다면 그 selfEntityId 가 실제 id 다(결과의 id 와 같아야 한다).
        val resolvedEntityId = if (state.self != null && state.self!!.entityId > 0) {
            state.self!!.entityId
        } else {
            result.entityId
        }
        state.primeSelf(result.characterId, result.name, resolvedEntityId)
        if (reconnect.status == ReconnectPolicy.Status.RECONNECTING) {
            // success 만으로 끝내지 않는다: 1초 내 첫 스냅샷까지 확인해야 성공이다.
            reconnect.onResumeAccepted(System.currentTimeMillis())
            setPhase(Phase.RECONNECTING, "끊긴 자리를 확인하는 중…")
        } else {
            reconnect.markConnected()
            setPhase(Phase.IN_WORLD, "월드에 들어왔다.")
        }
        listener?.onWorldEntered(result)
        requestInventory()
    }

    private fun handleErrorCode(code: Int, text: String, relatedOpcode: Int) {
        listener?.onError(code, text, relatedOpcode)
        when (code) {
            ServerError.SESSION_EXPIRED -> {
                listener?.onNotice("세션이 끊겼다. 다시 이름을 밝혀야 한다.")
                reconnect.onLoginRequired()
                closedByUser = true
                closeSocket("session expired")
                prefs.clearResumeToken()
                state.resetWorld()
                setPhase(Phase.LOGIN_REQUIRED, "세션이 끊겼다")
            }

            ServerError.DUPLICATE_LOGIN -> {
                // 서버 정책: 새 접속이 이긴다. 이 클라이언트는 자동 재접속하지 않고 이유를 보여 준다.
                val message = text.ifBlank { ServerError.describe(code) }
                Log.i(TAG, "DUPLICATE 다른 곳에서 접속 · 이 세션 종료")
                kickedByDuplicate = true
                closedByUser = true
                characterId = 0L
                sessionToken = ""
                resumeAttempt = false
                coldResumeAttempt = false
                cancelVerify()
                prefs.clearResumeToken()
                stopPing()
                closeSocket("duplicate login")
                reconnect.onLoginRequired()
                state.resetWorld()
                setPhase(Phase.LOGIN_REQUIRED, message)
                listener?.onDuplicateLogin(message)
            }

            ServerError.NOT_IN_WORLD -> {
                if (characterId > 0L) enterWorld(characterId, characterName)
            }

            else -> {
                if (code == ServerError.RATE_LIMITED) {
                    state.markRateLimited(System.currentTimeMillis())
                }
                // 스킬이 거절되면 누를 때 걸어 둔 낙관적 쿨다운을 푼다(다시 바로 누를 수 있게).
                if (relatedOpcode == Op.MVP_USE_SKILL || relatedOpcode == Op.SKILL_CAST) {
                    if (pendingSkillId > 0) state.clearCooldown(pendingSkillId)
                }
                listener?.onNotice(text)
                state.appendSystem(text)
            }
        }
    }

    companion object {
        private const val TAG = "GameClient"
        private const val PING_INTERVAL_MS = 2_000L
        private const val WATCHDOG_INTERVAL_MS = 1_000L
        private const val SNAPSHOT_TIMEOUT_MS = 4_000L

        /** 복귀 후 소켓 생존 확인 상한. 서버 스냅샷은 10Hz 라 1.5초면 충분하다. */
        private const val RESUME_VERIFY_MS = 1_500L

        /** 강제 재접속 직전 대기(소켓 close 콜백이 정리될 시간). */
        private const val FORCE_RECONNECT_DELAY_MS = 250L
        const val CHAT_MAX_LENGTH = 200
    }
}
