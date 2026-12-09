package m.eldarn.client.net

import android.os.Handler
import android.os.Looper
import android.util.Log
import m.eldarn.client.game.ApproachStatus
import m.eldarn.client.game.ChatLine
import m.eldarn.client.game.CombatPing
import m.eldarn.client.game.GameState
import m.eldarn.client.game.ItemUseFeedback
import m.eldarn.client.game.ItemUseGuard
import m.eldarn.client.game.ItemNotice
import m.eldarn.client.game.NpcApproach
import m.eldarn.client.game.NpcCatalog
import m.eldarn.client.game.NpcDialogState
import m.eldarn.client.game.RequestId
import m.eldarn.client.game.ShopState
import m.eldarn.client.game.manhattan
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
import m.eldarn.client.protocol.InventoryUpdateMsg
import m.eldarn.client.protocol.LoginResultMsg
import m.eldarn.client.protocol.MailContentMsg
import m.eldarn.client.protocol.MailResultMsg
import m.eldarn.client.protocol.MapChangeResultMsg
import m.eldarn.client.protocol.MvpEffectMsg
import m.eldarn.client.protocol.MvpInventoryResultMsg
import m.eldarn.client.protocol.MvpNpcDialogMsg
import m.eldarn.client.protocol.MvpQuestUpdateMsg
import m.eldarn.client.protocol.MvpShopListMsg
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

        /** NPC 대화(146) — 팝업은 캔버스가 그리고, 여기서는 소리·기록만 한다. */
        fun onNpcDialog(dialog: NpcDialogState) {}

        /** 상점 상태가 열렸거나 바뀌었다(147·148·요청 잠금). null 이면 닫혔다. */
        fun onShopUpdate(shop: ShopState?) {}

        /** 소모품 사용 결과(112) — 회복량을 띄우고 소리를 낸다. */
        fun onItemUsed(feedback: ItemUseFeedback) {}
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

    /** NPC 탭 → 2타일 밖이면 걸어가서 상호작용(서버 MvpInteractRange=2). */
    private val approach = NpcApproach()

    /** 상점 멱등 키(requestId)의 순번 — 같은 밀리초에 두 번 보내도 겹치지 않는다. */
    private var requestSequence = 0

    /** 소모품 연타 방지(화면 전용 0.5초 — 서버에 사용 쿨다운은 없다). */
    private val itemGuard = ItemUseGuard()

    /** 마지막으로 보낸 상점 주문 — 148 이 오면 결과를 사용자 문구로 요약한다. */
    private class PendingOrder(val buy: Boolean, val name: String, val count: Int, val total: Long)

    private var pendingOrder: PendingOrder? = null

    /** 상점 요청을 보낸 시각 — 응답이 오지 않으면 5초 뒤 단추 잠금을 풀어 준다. */
    private var shopPendingAtMs = 0L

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
            // 상점 응답(148·ErrorResult)이 오지 않아도 단추가 잠긴 채 남지 않게 한다.
            if (state.shop?.pending == true && shopPendingAtMs > 0L && now - shopPendingAtMs > SHOP_PENDING_TIMEOUT_MS) {
                pendingOrder = null
                state.failShopPending()
                listener?.onShopUpdate(state.shop)
                listener?.onNotice("상점 응답이 없다 · 다시 시도해 주세요")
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

    // ------------------------------------------------------------ NPC · 상점 · 아이템

    /**
     * 월드에서 NPC 를 탭했다(엔티티 kind 2).
     *  - 2타일 안: `MvpInteract(64)` 를 바로 보낸다.
     *  - 밖: 2타일 앞까지 걸어간다([NpcApproach]) — 스냅샷에서 도착하면 그때 상호작용한다.
     * 이름으로 npcId 를 찾지 못하는 NPC 는 안내만 한다(스냅샷에 npcId 가 없다).
     */
    fun tapNpc(entityId: Int): Boolean {
        if (phase != Phase.IN_WORLD || state.dead) return false
        val entity = state.entity(entityId) ?: return false
        val npc = NpcCatalog.byName(entity.name)
        if (npc == null) {
            listener?.onNotice("${entity.name} 과는 이야기를 나눌 수 없다")
            return false
        }
        if (state.npcDialog?.npcId == npc.id) {
            // 이미 그 NPC 와 이야기 중이면 다시 띄우지 않는다.
            return true
        }
        val me = state.self ?: return false
        val distance = manhattan(me.mover.toX, me.mover.toY, entity.mover.toX, entity.mover.toY)
        if (NpcCatalog.canInteract(distance)) {
            return interactNpc(npc.id)
        }
        val step = approach.begin(
            npcId = npc.id,
            selfX = me.mover.toX.toInt(),
            selfY = me.mover.toY.toInt(),
            npcX = entity.mover.toX.toInt(),
            npcY = entity.mover.toY.toInt(),
            nowMs = System.currentTimeMillis(),
        )
        if (step == null) {
            return interactNpc(npc.id)
        }
        listener?.onNotice("${npc.name} 에게 다가가는 중 · ${distance}타일")
        sendMove(step.x, step.y)
        return true
    }

    /** 접근 중단(다른 곳을 탭했거나 대화가 열렸다). */
    fun cancelApproach() {
        approach.cancel()
    }

    /** 대화·상점 팝업을 닫는다. */
    fun closeDialog() {
        state.closeNpcDialog()
        listener?.onShopUpdate(null)
    }

    /** 촌장 같은 quest NPC 의 "퀘스트 수락" — `MvpQuestAccept(69){questId}` → `MvpQuestUpdate(152)`. */
    fun acceptQuest(questId: Int): Boolean {
        if (phase != Phase.IN_WORLD || questId <= 0) return false
        return sendRaw(ClientMessages.mvpQuestAccept(questId))
    }

    /** `MvpInteract(64)` — 응답은 MvpNpcDialog(146), 상점이면 MvpShopList(147)가 이어진다. */
    fun interactNpc(npcId: Int): Boolean {
        if (phase != Phase.IN_WORLD || npcId <= 0) return false
        approach.cancel()
        return sendRaw(ClientMessages.mvpInteract(npcId))
    }

    /** 상점에서 산다 — `MvpShopBuy(65){itemId, count, requestId}`. 응답은 148(골드·소지품). */
    fun buyItem(itemId: Int, count: Int): Boolean {
        val shop = state.shop ?: return false
        if (shop.pending || itemId <= 0 || count <= 0) return false
        val requestId = RequestId.shopBuy(System.currentTimeMillis(), ++requestSequence)
        if (sendRaw(ClientMessages.mvpShopBuy(itemId, count, requestId))) {
            val row = shop.selectedRow
            pendingOrder = PendingOrder(true, row?.name ?: "물품", count, row?.let { it.price.toLong() * count } ?: 0L)
            state.markShopPending()
            shopPendingAtMs = System.currentTimeMillis()
            listener?.onShopUpdate(state.shop)
            return true
        }
        return false
    }

    /** 상점에 판다 — `MvpShopSell(66){slot, count, requestId}`. slot 은 148 의 1부터 시작하는 번호다. */
    fun sellItem(slot: Int, count: Int): Boolean {
        val shop = state.shop ?: return false
        if (shop.pending || slot <= 0 || count <= 0) return false
        val requestId = RequestId.shopSell(System.currentTimeMillis(), ++requestSequence)
        if (sendRaw(ClientMessages.mvpShopSell(slot, count, requestId))) {
            val row = shop.selectedRow
            pendingOrder = PendingOrder(false, row?.name ?: "물품", count, row?.let { it.price.toLong() * count } ?: 0L)
            state.markShopPending()
            shopPendingAtMs = System.currentTimeMillis()
            listener?.onShopUpdate(state.shop)
            return true
        }
        return false
    }

    /** 소지품 창에서 소모품을 눌렀다 — entryId 는 111·112 의 행 id. */
    fun useInventoryItem(entryId: Long, name: String = ""): Boolean {
        if (phase != Phase.IN_WORLD) return false
        if (state.self == null) return false
        if (state.dead) {
            listener?.onNotice("쓰러진 상태에서는 아이템을 쓸 수 없다")
            return false
        }
        if (!itemGuard.tryAcquire(entryId, System.currentTimeMillis())) {
            listener?.onNotice("아직 마실 수 없다 · 잠시 뒤 다시")
            return false
        }
        if (!sendRaw(ClientMessages.useItem(entryId, 1))) {
            itemGuard.release()
            return false
        }
        // 결과는 112 가 정본이다. 그 전까지는 화면이 바로 반응해도 된다(수량은 응답으로 확정).
        val slot = state.quickSlots.slots.indexOfFirst { it.entryId == entryId }
        if (slot >= 0) state.consumeQuickSlot(slot, 1)
        if (name.isNotBlank()) listener?.onNotice("$name 을(를) 쓴다")
        return true
    }

    /**
     * 하단 퀵슬롯 한 칸을 눌렀다. 소모품만 담기므로 바로 `UseItem(14)` 를 보낸다.
     * 결과는 `InventoryUpdate(112)` — 수량·HP·MP 가 서버 값으로 확정된다.
     */
    fun useQuickSlot(index: Int): Boolean {
        val request = state.quickSlotRequest(index) ?: return false
        return useInventoryItem(request.entryId, request.name)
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
                    driveApproach(now)
                    closeDialogIfFar()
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
                    // 쓰러지면 대화·상점은 닫는다(팝업이 시체 위에 떠 있으면 안 된다).
                    state.closeNpcDialog()
                    approach.cancel()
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

                // ---- 소지품 갱신(112) — UseItem(14) 의 결과이자 퀵슬롯 수량의 정본
                Op.INVENTORY_UPDATE -> {
                    val update = InventoryUpdateMsg.parse(frame.body)
                    if (update.code != ServerError.NONE) {
                        // 실패는 ErrorResult(106) → 112(code≠0, items=[]) 두 프레임이다.
                        // 빈 목록으로 갈아 끼우면 소지품 창이 비어 버리므로 목록은 그대로 둔다.
                        itemGuard.release()
                        val text = update.notice.ifBlank { ServerError.describe(update.code) }
                        listener?.onError(update.code, text, Op.USE_ITEM)
                        return
                    }
                    state.setInventory(update.items, update.gold)
                    state.applyGold(update.gold)
                    val feedback = ItemNotice.parse(update.notice)
                    if (feedback.any) {
                        val selfId = state.self?.entityId ?: -1
                        if (selfId > 0) {
                            state.pushCombat(
                                CombatPing(
                                    attackerId = selfId,
                                    targetId = selfId,
                                    damage = if (feedback.hp > 0) feedback.hp else feedback.mp,
                                    critical = false,
                                    killed = false,
                                    kind = CombatEventMsg.KIND_MAGIC,
                                    skillId = "item",
                                    hpLeft = state.self?.hp ?: 0,
                                    atMs = System.currentTimeMillis(),
                                    heal = true,
                                )
                            )
                        }
                        listener?.onItemUsed(feedback)
                    }
                    if (update.notice.isNotBlank()) state.appendSystem(update.notice)
                }

                // ---- NPC 대화·상점·MVP 소지품 (146·147·148·152)
                Op.MVP_NPC_DIALOG -> {
                    val dialog = MvpNpcDialogMsg.parse(frame.body)
                    approach.cancel()
                    state.openNpcDialog(dialog)
                    listener?.onNpcDialog(NpcDialogState.of(dialog))
                }

                Op.MVP_SHOP_LIST -> {
                    val list = MvpShopListMsg.parse(frame.body)
                    if (list.code != ServerError.NONE) {
                        listener?.onNotice(ServerError.describe(list.code))
                        return
                    }
                    state.openShop(list)
                    listener?.onShopUpdate(state.shop)
                    // 판매 목록·골드는 148 이 정본이다(MvpInventory(67)).
                    sendRaw(ClientMessages.mvpInventory())
                }

                Op.MVP_INVENTORY_RESULT -> {
                    val result = MvpInventoryResultMsg.parse(frame.body)
                    if (result.code != ServerError.NONE) {
                        pendingOrder = null
                        shopPendingAtMs = 0L
                        state.failShopPending()
                        state.appendSystem(ServerError.describe(result.code))
                        listener?.onShopUpdate(state.shop)
                        return
                    }
                    state.applyMvpInventory(result)
                    notifyTradeResult()
                    listener?.onShopUpdate(state.shop)
                    // 148 에는 entryId 가 없다 — 퀵슬롯·소지품 창이 쓰는 111 목록을 함께 새로 받는다.
                    requestInventory()
                }

                Op.MVP_QUEST_UPDATE -> {
                    val quest = MvpQuestUpdateMsg.parse(frame.body)
                    val stateText = when (quest.state) {
                        0 -> "받을 수 있음"
                        1 -> "진행 ${quest.progress}/${quest.goal}"
                        2 -> "완료"
                        3 -> "보상 수령"
                        else -> "진행 ${quest.progress}/${quest.goal}"
                    }
                    val line = "${quest.title} · $stateText"
                    state.appendSystem(line)
                    listener?.onNotice(line)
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

    /**
     * 대화창을 연 NPC 가 보이지 않거나 멀어지면 닫는다(걸어가 버린 대화창이 남지 않게).
     */    private fun closeDialogIfFar() {
        val dialog = state.npcDialog ?: return
        val npc = NpcCatalog.byId(dialog.npcId) ?: return
        val me = state.self ?: return
        val target = state.entities.firstOrNull { it.kind == NpcCatalog.KIND_NPC && it.name == npc.name }
        if (target == null) {
            closeDialog()
            return
        }
        val distance = manhattan(me.mover.toX, me.mover.toY, target.mover.toX, target.mover.toY)
        if (distance > NpcCatalog.INTERACT_RANGE + 2) closeDialog()
    }

    /**
     * 상점 주문 결과 — 148 은 문구가 없으니 보낼 때 기억한 주문으로 한 줄을 만든다.
     * (실제 골드·수량은 화면이 148 값으로 확정한다.)
     */
    private fun notifyTradeResult() {
        val order = pendingOrder ?: return
        pendingOrder = null
        shopPendingAtMs = 0L
        val text = if (order.buy) {
            "${order.name} x${order.count} 구매 · -${order.total} G"
        } else {
            "${order.name} x${order.count} 판매 · +${order.total} G"
        }
        state.appendSystem(text)
        listener?.onNotice(text)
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
        when (code) {            ServerError.SESSION_EXPIRED -> {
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
                // 아이템 사용 거절 — 화면 대기(0.5초)를 플고 다시 누를 수 있게 한다.
                if (relatedOpcode == Op.USE_ITEM) itemGuard.release()
                // 상점 실패 — MVP 상점은 전용 실패 프레임이 없어 ErrorResult 뿐이다(65·66).
                if (relatedOpcode == Op.MVP_SHOP_BUY || relatedOpcode == Op.MVP_SHOP_SELL) {
                    pendingOrder = null
                    shopPendingAtMs = 0L
                    state.failShopPending()
                    listener?.onShopUpdate(state.shop)
                }
                // NPC 상호작용 거절(너무 멸음·NPC 없음) — 걸어가던 중이면 멈춘다.
                if (relatedOpcode == Op.MVP_INTERACT) approach.cancel()
                listener?.onNotice(text)
                state.appendSystem(text)
            }
        }
    }

    /**
     * NPC 접근 진행 — 스냅샷마다 부른다.
     * 2타일 안이 되면 `MvpInteract(64)` 를 보내고, 마감까지 못 닿으면 안내하고 멈춘다.
     */
    private fun driveApproach(nowMs: Long) {
        if (!approach.active) return
        val me = state.self ?: return
        val npcId = approach.pendingNpcId
        val npc = NpcCatalog.byId(npcId) ?: run {
            approach.cancel()
            return
        }
        val target = state.entities.firstOrNull { it.kind == NpcCatalog.KIND_NPC && it.name == npc.name }
        if (target == null) {
            approach.cancel()
            listener?.onNotice("${npc.name} 을(를) 찾지 못했다")
            return
        }
        val selfX = me.mover.toX.toInt()
        val selfY = me.mover.toY.toInt()
        val npcX = target.mover.toX.toInt()
        val npcY = target.mover.toY.toInt()
        when (approach.onSnapshot(selfX, selfY, npcX, npcY, nowMs)) {
            ApproachStatus.IN_RANGE -> interactNpc(npcId)
            ApproachStatus.GAVE_UP -> listener?.onNotice("${npc.name} 에 닿지 못했다 · 가까이서 다시 탭해 주세요")
            ApproachStatus.WALKING -> {
                val step = approach.sendNext(selfX, selfY, npcX, npcY, nowMs) ?: return
                sendMove(step.x, step.y)
            }
            ApproachStatus.NONE -> Unit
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

        /** 상점 요청 응답을 기다리는 상한 — 넘으면 버튼 잠금을 풀어 다시 누를 수 있게 한다. */
        private const val SHOP_PENDING_TIMEOUT_MS = 5_000L

        const val CHAT_MAX_LENGTH = 200
    }
}
