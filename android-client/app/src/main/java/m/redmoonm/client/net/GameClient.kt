package m.redmoonm.client.net

import android.os.Handler
import android.os.Looper
import android.util.Log
import m.redmoonm.client.game.ChatLine
import m.redmoonm.client.game.GameState
import m.redmoonm.client.protocol.CharacterListMsg
import m.redmoonm.client.protocol.ChatBroadcastMsg
import m.redmoonm.client.protocol.ClientMessages
import m.redmoonm.client.protocol.EnterWorldMsg
import m.redmoonm.client.protocol.ErrorResultMsg
import m.redmoonm.client.protocol.Frame
import m.redmoonm.client.protocol.FrameCodec
import m.redmoonm.client.protocol.InventoryListMsg
import m.redmoonm.client.protocol.LoginResultMsg
import m.redmoonm.client.protocol.Op
import m.redmoonm.client.protocol.PongMsg
import m.redmoonm.client.protocol.ProtocolException
import m.redmoonm.client.protocol.ServerError
import m.redmoonm.client.protocol.WorldSnapshotMsg
import m.redmoonm.client.util.Prefs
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
    }

    val state = GameState()

    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private var socket: WebSocket? = null
    private var decoder = FrameCodec.Decoder()

    private var account: String = ""
    private var password: String = ""
    private var sessionToken: String = ""
    private var characterId: Long = 0L
    private var characterName: String = ""
    private var sequence = 0

    private var listener: Listener? = null
    private var closedByUser = false
    private val reconnect = ReconnectPolicy()
    private var pingSentAtMs = 0L
    private val chatTimes = ArrayDeque<Long>()

    @Volatile
    var phase: Phase = Phase.IDLE
        private set

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    // ------------------------------------------------------------ 연결

    fun connect() {
        closedByUser = false
        openSocket()
    }

    private fun openSocket() {
        if (socket != null) return
        val url = prefs.serverUrl
        setPhase(Phase.CONNECTING, "서버에 접속하는 중…")
        decoder = FrameCodec.Decoder()
        val request = try {
            Request.Builder().url(url).header("User-Agent", "RedmoonM-Android/${buildVersion()}").build()
        } catch (e: IllegalArgumentException) {
            setPhase(Phase.CLOSED, "서버 주소가 올바르지 않습니다")
            listener?.onNotice("서버 주소가 올바르지 않습니다: $url")
            return
        }
        socket = http.newWebSocket(request, SocketListener())
    }

    private fun buildVersion(): String = try {
        m.redmoonm.client.BuildConfig.VERSION_NAME
    } catch (_: Throwable) {
        "dev"
    }

    private inner class SocketListener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            main.post {
                startPing()
                when {
                    reconnect.resumePending -> {
                        setPhase(Phase.RECONNECTING, reconnect.statusLabel())
                        sendLoginFrame(resume = true)
                    }

                    reconnect.fullLoginPending -> {
                        setPhase(Phase.RECONNECTING, reconnect.statusLabel())
                        sendLoginFrame(resume = false)
                    }

                    pendingLogin -> sendLoginFrame(resume = false)
                    else -> setPhase(Phase.CONNECTED, "연결되었습니다.")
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
                    listener?.onNotice("통신 오류로 연결이 종료되었습니다.")
                    closeSocket("protocol")
                    closedByUser = true // 같은 상태로 재접속하면 반복되므로 자동 재시도 금지
                    setPhase(Phase.CLOSED, "통신 오류")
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
            main.post { handleSocketGone(reason.ifBlank { "연결이 종료되었습니다" }) }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            main.post { handleSocketGone(t.message ?: "연결 실패") }
        }
    }

    private var resumeAttempt: Boolean = false
    private var pendingLogin: Boolean = false

    private fun handleSocketGone(reason: String) {
        socket = null
        stopPing()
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
                listener?.onConnectionLost(reason.ifBlank { "연결이 끊겼습니다" }, false)
            }

            ReconnectPolicy.Action.RequireLogin -> {
                resumeAttempt = false
                characterId = 0L
                state.resetWorld()
                setPhase(Phase.LOGIN_REQUIRED, reconnect.statusLabel())
                listener?.onConnectionLost(reason.ifBlank { "로그인이 필요합니다" }, false)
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
            if (reconnect.awaitingSnapshot) {
                val action = reconnect.checkSnapshotTimeout(now)
                if (action != null) {
                    Log.w(TAG, "재접속 후 1초 내 스냅샷 없음 → 재시도")
                    closeSocket("snapshot confirm timeout")
                    applyAction(action, "월드 응답이 없습니다")
                }
            } else if (phase == Phase.IN_WORLD && state.lastSnapshotAtMs > 0 &&
                now - state.lastSnapshotAtMs > SNAPSHOT_TIMEOUT_MS
            ) {
                Log.w(TAG, "스냅샷 4초 무응답 → 재접속")
                closeSocket("snapshot timeout")
                handleSocketGone("월드 응답이 없습니다")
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
        setPhase(Phase.LOGGING_IN, if (resume) "세션을 이어 붙이는 중…" else "계정 확인 중…")
        val token = if (resume) sessionToken else ""
        val pass = if (resume) "" else password
        sendRaw(ClientMessages.login(account, pass, token))
    }

    fun requestCharacterList() {
        setPhase(Phase.CHARACTER_SELECT, "캐릭터 목록을 받는 중…")
        sendRaw(ClientMessages.characterList())
    }

    fun createCharacter(name: String, characterClass: Int) {
        sendRaw(ClientMessages.createCharacter(name, characterClass))
    }

    fun enterWorld(id: Long, name: String) {
        characterId = id
        characterName = name
        setPhase(Phase.ENTERING_WORLD, "월드로 들어가는 중…")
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

    fun disconnect() {
        closedByUser = true
        characterId = 0L
        sessionToken = ""
        resumeAttempt = false
        stopPing()
        closeSocket("사용자가 나갔습니다")
        reconnect.markConnected()
        state.resetWorld()
        setPhase(Phase.IDLE, "연결을 닫았습니다.")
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
        }
    }

    private fun closeSocket(reason: String) {
        val ws = socket
        socket = null
        stopPing()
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
                        setPhase(Phase.CHARACTER_SELECT, list.notice)
                        listener?.onError(list.code, list.notice, Op.CREATE_CHARACTER)
                    } else {
                        setPhase(Phase.CHARACTER_SELECT, list.notice.ifBlank { "캐릭터를 선택하세요" })
                    }
                    listener?.onCharacterList(list)
                }

                Op.ENTER_WORLD_RESULT -> handleEnterWorld(EnterWorldMsg.parse(frame.body))
                Op.WORLD_SNAPSHOT -> {
                    val now = System.currentTimeMillis()
                    state.applySnapshot(WorldSnapshotMsg.parse(frame.body), now)
                    if (reconnect.awaitingSnapshot && reconnect.onSnapshotReceived()) {
                        // 첫 스냅샷까지 확인됐으니 이제 재접속 성공으로 본다.
                        setPhase(Phase.IN_WORLD, "재접속 완료")
                        listener?.onReconnected()
                    }
                }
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
        if (characterId > 0L) {
            // 재접속: 곧바로 캐릭터로 입장(이미 월드에 있으면 AlreadyInWorld 로 응답)
            enterWorld(characterId, characterName)
        } else {
            requestCharacterList()
        }
    }

    private fun handleEnterWorld(result: EnterWorldMsg) {
        if (!result.success) {
            if (result.code == ServerError.ALREADY_IN_WORLD && characterId > 0L) {
                state.primeSelf(characterId, characterName, 0)
                if (reconnect.status == ReconnectPolicy.Status.RECONNECTING) {
                    reconnect.onResumeAccepted(System.currentTimeMillis())
                    setPhase(Phase.RECONNECTING, "재접속 확인 중…")
                } else {
                    setPhase(Phase.IN_WORLD, "월드에 있습니다.")
                }
                return
            }
            setPhase(Phase.CHARACTER_SELECT, result.message.ifBlank { ServerError.describe(result.code) })
            listener?.onError(result.code, result.message, Op.ENTER_WORLD)
            return
        }
        characterId = result.characterId
        characterName = result.name
        resumeAttempt = false
        state.primeSelf(result.characterId, result.name, result.entityId)
        if (reconnect.status == ReconnectPolicy.Status.RECONNECTING) {
            // success 만으로 끝내지 않는다: 1초 내 첫 스냅샷까지 확인해야 성공이다.
            reconnect.onResumeAccepted(System.currentTimeMillis())
            setPhase(Phase.RECONNECTING, "재접속 확인 중…")
        } else {
            reconnect.markConnected()
            setPhase(Phase.IN_WORLD, "월드에 들어왔습니다.")
        }
        listener?.onWorldEntered(result)
        requestInventory()
    }

    private fun handleErrorCode(code: Int, text: String, relatedOpcode: Int) {
        listener?.onError(code, text, relatedOpcode)
        when (code) {
            ServerError.SESSION_EXPIRED -> {
                listener?.onNotice("세션이 만료되었습니다. 다시 로그인해 주세요.")
                reconnect.onLoginRequired()
                closedByUser = true
                closeSocket("session expired")
                state.resetWorld()
                setPhase(Phase.LOGIN_REQUIRED, "세션 만료")
            }

            ServerError.NOT_IN_WORLD -> {
                if (characterId > 0L) enterWorld(characterId, characterName)
            }

            else -> {
                if (code == ServerError.RATE_LIMITED) {
                    state.markRateLimited(System.currentTimeMillis())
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
        const val CHAT_MAX_LENGTH = 200
    }
}
