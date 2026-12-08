package m.redmoonm.client.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import m.redmoonm.client.BuildConfig
import m.redmoonm.client.R
import m.redmoonm.client.audio.GameAudio
import m.redmoonm.client.audio.MusicDirector
import m.redmoonm.client.game.ChatLine
import m.redmoonm.client.game.Classes
import m.redmoonm.client.net.GameClient
import m.redmoonm.client.net.NetworkMonitor
import m.redmoonm.client.perf.FrameLogger
import m.redmoonm.client.protocol.CharacterListMsg
import m.redmoonm.client.protocol.ChatBroadcastMsg
import m.redmoonm.client.protocol.EnterWorldMsg
import m.redmoonm.client.protocol.InventoryListMsg
import m.redmoonm.client.protocol.LoginResultMsg
import m.redmoonm.client.protocol.ProtocolConstants
import m.redmoonm.client.protocol.ServerError
import m.redmoonm.client.render.GameSurfaceView
import m.redmoonm.client.res.ArtResources
import m.redmoonm.client.protocol.EntitySnapshotMsg
import m.redmoonm.client.game.chebyshev
import m.redmoonm.client.update.UpdateChecker
import m.redmoonm.client.util.Prefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 앱의 유일한 게임 화면.
 * 월드는 [GameSurfaceView]가 Canvas로 그리고, 로그인·캐릭터·채팅·소지품·메뉴만 네이티브 뷰로 얹는다.
 */
class GameActivity : AppCompatActivity(), GameClient.Listener, GameSurfaceView.Actions {

    private lateinit var prefs: Prefs
    private lateinit var client: GameClient
    private lateinit var surface: GameSurfaceView

    private lateinit var startPanel: ScrollView
    private lateinit var serverLabel: TextView
    private lateinit var noticeBanner: TextView
    private lateinit var loginSection: LinearLayout
    private lateinit var accountInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var rememberCheck: CheckBox
    private lateinit var loginButton: Button
    private lateinit var loginError: TextView
    private lateinit var characterSection: LinearLayout
    private lateinit var characterHeader: TextView
    private lateinit var characterList: LinearLayout
    private lateinit var newCharacterButton: Button
    private lateinit var createSection: LinearLayout
    private lateinit var classGrid: LinearLayout
    private lateinit var newCharacterName: EditText
    private lateinit var nameHint: TextView
    private lateinit var createSubmit: Button
    private lateinit var footerText: TextView

    private lateinit var reconnectBanner: LinearLayout
    private lateinit var reconnectText: TextView

    private lateinit var splashOverlay: LinearLayout
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var loadingMapName: TextView
    private lateinit var loadingText: TextView
    private lateinit var loadingProgress: android.widget.ProgressBar
    private lateinit var loadingRetry: Button

    private lateinit var chatSheet: LinearLayout
    private lateinit var chatList: LinearLayout
    private lateinit var chatInput: EditText
    private lateinit var chatCounter: TextView
    private lateinit var scopeLocal: Button
    private lateinit var scopeChannel: Button

    private lateinit var inventorySheet: LinearLayout
    private lateinit var inventoryList: LinearLayout
    private lateinit var inventoryNotice: TextView

    private lateinit var menuSheet: LinearLayout
    private lateinit var menuCharacterInfo: TextView
    private lateinit var menuServerInfo: TextView

    private val main = Handler(Looper.getMainLooper())
    private var selectedCharacterId: Long = 0L
    private var selectedCharacterName: String = ""
    private var chatScope = ChatBroadcastMsg.SCOPE_LOCAL
    private var updateChecked = false
    private var reconnectVisible = false

    /** 재시작 후 캐릭터 목록이 오면 마지막 캐릭터로 한 번만 자동 입장한다. */
    private var autoEnterLastCharacter = false

    private lateinit var audio: GameAudio
    private lateinit var frames: FrameLogger
    private lateinit var network: NetworkMonitor
    private var sceneTick: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_game)
        prefs = Prefs(this)
        client = GameClient(prefs)
        bindViews()
        wireInsets()
        wireInputs()

        // 계측기·오디오·네트워크 감시를 먼저 만든다. 렌더 스레드는 surface 가 만들어진 직후
        // frameObserver 를 부를 수 있어서, lateinit 이 초기화되기 전에 콜백이 오면 안 된다.
        audio = GameAudio(this)
        frames = FrameLogger(this)
        network = NetworkMonitor(this, object : NetworkMonitor.Listener {
            override fun onLinkChanged(from: NetworkMonitor.LinkKind, to: NetworkMonitor.LinkKind) {
                client.onLinkChanged(from, to)
            }
        })

        surface.client = client
        surface.actions = this
        surface.onSfx = { id -> audio.playSfx(id) }
        surface.frameObserver = { nanos ->
            if (::frames.isInitialized) frames.onRenderFrame(nanos)
        }
        client.setListener(this)

        serverLabel.text = prefs.serverUrl
        accountInput.setText(prefs.lastAccount)
        rememberCheck.isChecked = prefs.lastAccount.isNotEmpty()
        footerText.text = "프로토콜 v${ProtocolConstants.VERSION} · 앱 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        updateLoginButtonState()
        showStartPanel(true)

        restoreAfterProcessDeath(savedInstanceState == null)
        auditArtInBackground()
        main.postDelayed({ checkForUpdates(silent = true) }, 1_200)
        showSplash()
    }

    /** S0 스플래시: 최대 900ms, 준비가 끝나면 바로 사라진다. */
    private fun showSplash() {
        splashOverlay.visibility = View.VISIBLE
        splashOverlay.alpha = 1f
        main.postDelayed({
            splashOverlay.animate().alpha(0f).setDuration(180).withEndAction {
                splashOverlay.visibility = View.GONE
            }.start()
        }, 900)
    }

    /** S5 월드 로딩: 첫 WorldSnapshot 이 올 때까지 유지한다. */
    private var loadingEnteredAt = 0L

    private fun showLoading(show: Boolean) {
        loadingOverlay.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            loadingEnteredAt = System.currentTimeMillis()
            loadingProgress.progress = 40
            loadingText.text = "캐릭터를 불러오는 중…"
            loadingRetry.visibility = View.GONE
            loadingMapName.text = "월드 로딩"
            main.post(snapshotWatcher)
        } else {
            main.removeCallbacks(snapshotWatcher)
        }
    }

    private val snapshotWatcher = object : Runnable {
        override fun run() {
            if (loadingOverlay.visibility != View.VISIBLE) return
            val state = client.state
            if (state.lastSnapshotAtMs >= loadingEnteredAt) {
                loadingProgress.progress = 100
                loadingOverlay.animate().alpha(0f).setDuration(150).withEndAction {
                    loadingOverlay.visibility = View.GONE
                    loadingOverlay.alpha = 1f
                }.start()
                return
            }
            if (System.currentTimeMillis() - loadingEnteredAt > 2_000) {
                loadingText.text = "월드 응답이 느립니다"
                loadingRetry.visibility = View.VISIBLE
            }
            main.postDelayed(this, 100)
        }
    }

    /**
     * 프로세스가 죽었다 다시 켜졌을 때 마지막 캐릭터로 돌아간다(CL-06).
     *
     * 재개 토큰이 살아 있으면 소켓을 열어 그 캐릭터로 바로 이어 붙고, 아니면 로그인 화면을 띄운 뒤
     * 로그인 다음에 오는 캐릭터 목록에서 마지막 캐릭터로 자동 입장한다(한 번만).
     */
    private fun restoreAfterProcessDeath(freshStart: Boolean) {
        if (!freshStart) return
        if (client.restoreLastSession()) {
            autoEnterLastCharacter = true
            showNoticeBanner("마지막 캐릭터(${prefs.lastCharacterName})로 복귀하는 중…")
            return
        }
        if (prefs.lastCharacterId > 0L && prefs.lastCharacterName.isNotEmpty()) {
            autoEnterLastCharacter = true
            showNoticeBanner("로그인하면 마지막 캐릭터(${prefs.lastCharacterName})로 돌아갑니다")
        }
    }

    /** 아트 검증(CL-09)은 해시 82개를 읽으므로 메인에서 하지 않는다. 결과만 화면에 알린다. */
    private fun auditArtInBackground() {
        Thread({
            val report = try {
                ArtResources.load(this)
            } catch (e: Exception) {
                null
            }
            main.post {
                if (report == null) {
                    showNoticeBanner("아트 검증 중 오류 · 그림은 실루엣으로 대체됩니다")
                } else if (!report.ok) {
                    showNoticeBanner(report.summary())
                }
            }
        }, "art-audit").start()
    }

    // ------------------------------------------------------------ 뷰

    private fun bindViews() {
        surface = findViewById(R.id.game_surface)
        startPanel = findViewById(R.id.start_panel)
        serverLabel = findViewById(R.id.server_label)
        noticeBanner = findViewById(R.id.notice_banner)
        loginSection = findViewById(R.id.login_section)
        accountInput = findViewById(R.id.account_input)
        passwordInput = findViewById(R.id.password_input)
        rememberCheck = findViewById(R.id.remember_check)
        loginButton = findViewById(R.id.login_button)
        loginError = findViewById(R.id.login_error)
        characterSection = findViewById(R.id.character_section)
        characterHeader = findViewById(R.id.character_header)
        characterList = findViewById(R.id.character_list)
        newCharacterButton = findViewById(R.id.new_character_button)
        createSection = findViewById(R.id.create_section)
        classGrid = findViewById(R.id.class_grid)
        newCharacterName = findViewById(R.id.new_character_name)
        nameHint = findViewById(R.id.name_hint)
        createSubmit = findViewById(R.id.create_submit)
        footerText = findViewById(R.id.footer_text)
        reconnectBanner = findViewById(R.id.reconnect_banner)
        reconnectText = findViewById(R.id.reconnect_text)
        splashOverlay = findViewById(R.id.splash_overlay)
        loadingOverlay = findViewById(R.id.loading_overlay)
        loadingMapName = findViewById(R.id.loading_map_name)
        loadingText = findViewById(R.id.loading_text)
        loadingProgress = findViewById(R.id.loading_progress)
        loadingRetry = findViewById(R.id.loading_retry)
        chatSheet = findViewById(R.id.chat_sheet)
        chatList = findViewById(R.id.chat_list)
        chatInput = findViewById(R.id.chat_input)
        chatCounter = findViewById(R.id.chat_counter)
        scopeLocal = findViewById(R.id.scope_local)
        scopeChannel = findViewById(R.id.scope_channel)
        inventorySheet = findViewById(R.id.inventory_sheet)
        inventoryList = findViewById(R.id.inventory_list)
        inventoryNotice = findViewById(R.id.inventory_notice)
        menuSheet = findViewById(R.id.menu_sheet)
        menuCharacterInfo = findViewById(R.id.menu_character_info)
        menuServerInfo = findViewById(R.id.menu_server_info)
    }

    private fun wireInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            // SurfaceView 는 패딩 안쪽에 있으므로 인셋은 이미 빠져 있다(이중 적용하면 HUD 가 두 번 밀린다).
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            surface.setSafeInsets(0, 0, 0, 0)
            surface.refreshViewport()
            insets
        }
    }

    private fun wireInputs() {
        findViewById<Button>(R.id.header_settings).setOnClickListener { openSettings() }
        findViewById<Button>(R.id.change_server_button).setOnClickListener { openSettings() }
        findViewById<Button>(R.id.connection_test_button).setOnClickListener { testConnection() }
        loginButton.setOnClickListener { doLogin() }
        passwordInput.setOnEditorActionListener { _, _, _ ->
            doLogin()
            true
        }
        accountInput.addTextChangedListener(simpleWatcher { updateLoginButtonState() })
        passwordInput.addTextChangedListener(simpleWatcher { updateLoginButtonState() })

        findViewById<Button>(R.id.logout_button).setOnClickListener { confirmLogout() }
        findViewById<Button>(R.id.refresh_button).setOnClickListener { client.requestCharacterList() }
        newCharacterButton.setOnClickListener { showCreateSection(true) }
        findViewById<Button>(R.id.create_back_button).setOnClickListener { showCreateSection(false) }
        createSubmit.setOnClickListener { submitCharacter() }
        newCharacterName.addTextChangedListener(simpleWatcher {
            nameHint.text = "${newCharacterName.text.length}/12"
        })

        findViewById<Button>(R.id.chat_close).setOnClickListener { showChatSheet(false) }
        findViewById<Button>(R.id.chat_send).setOnClickListener { sendChat() }
        chatInput.addTextChangedListener(simpleWatcher {
            chatCounter.text = "${chatInput.text.length}/${GameClient.CHAT_MAX_LENGTH}"
        })
        scopeLocal.setOnClickListener { selectScope(ChatBroadcastMsg.SCOPE_LOCAL) }
        scopeChannel.setOnClickListener { selectScope(ChatBroadcastMsg.SCOPE_CHANNEL) }
        findViewById<Button>(R.id.inventory_close).setOnClickListener { inventorySheet.visibility = View.GONE }
        findViewById<Button>(R.id.menu_close).setOnClickListener { menuSheet.visibility = View.GONE }
        findViewById<Button>(R.id.menu_settings).setOnClickListener { menuSheet.visibility = View.GONE; openSettings() }
        findViewById<Button>(R.id.menu_update).setOnClickListener { menuSheet.visibility = View.GONE; checkForUpdates(silent = false) }
        findViewById<Button>(R.id.menu_logout).setOnClickListener { menuSheet.visibility = View.GONE; confirmLogout() }
        findViewById<Button>(R.id.reconnect_button).setOnClickListener { client.reconnectNow() }
        findViewById<Button>(R.id.reconnect_stop_button).setOnClickListener {
            hideReconnectBanner()
            client.disconnect()
            showStartPanel(true)
        }
        loadingRetry.setOnClickListener {
            loadingText.text = "다시 시도하는 중…"
            loadingRetry.visibility = View.GONE
            loadingEnteredAt = System.currentTimeMillis()
            client.reconnectNow()
        }
    }

    private fun simpleWatcher(action: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = action()
        override fun afterTextChanged(s: Editable?) = Unit
    }

    // ------------------------------------------------------------ 로그인

    private fun updateLoginButtonState() {
        val accountOk = accountInput.text.length >= 3
        val passwordOk = passwordInput.text.length >= 4
        loginButton.isEnabled = accountOk && passwordOk
        loginButton.alpha = if (loginButton.isEnabled) 1f else 0.5f
        if (!accountOk || !passwordOk) {
            loginError.visibility = View.GONE
        }
    }

    private fun doLogin() {
        val account = accountInput.text.toString().trim()
        val password = passwordInput.text.toString()
        if (account.length < 3 || password.length < 4) {
            showLoginError("아이디는 3자, 비밀번호는 4자 이상이어야 합니다")
            return
        }
        audio.playSfx("sfx-05-ui-tap")
        if (rememberCheck.isChecked) prefs.lastAccount = account else prefs.lastAccount = ""
        hideKeyboard()
        loginError.visibility = View.GONE
        loginButton.text = "연결 중…"
        loginButton.isEnabled = false
        client.connect()
        // 소켓이 열리면 onPhase(CONNECTED) 뒤에 로그인 프레임을 보낸다.
        client.login(account, password)
    }

    private fun showLoginError(text: String) {
        loginError.text = text
        loginError.visibility = View.VISIBLE
    }

    private fun showStartPanel(show: Boolean) {
        startPanel.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            loginButton.text = "접속하기"
            updateLoginButtonState()
        }
    }

    // ------------------------------------------------------------ 캐릭터

    private fun renderCharacters(list: CharacterListMsg) {
        characterList.removeAllViews()
        characterHeader.text = "${list.characters.size}/3 캐릭터"
        val max = 3
        for (character in list.characters) {
            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.setBackgroundColor(getColor(R.color.bg_panel))
            card.setPadding(dp(12), dp(10), dp(12), dp(10))
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            params.bottomMargin = dp(8)
            card.layoutParams = params

            val title = TextView(this)
            title.text = "${character.name}   Lv.${character.level}   ${Classes.nameOf(character.characterClass)}"
            title.setTextColor(getColor(R.color.text_primary))
            title.textSize = 14f
            card.addView(title)

            val detail = TextView(this)
            detail.text = "맵 ${character.mapId} · ${character.gold} G" +
                (if (character.guild.isNotEmpty()) " · ${character.guild}" else "")
            detail.setTextColor(getColor(R.color.text_secondary))
            detail.textSize = 11f
            card.addView(detail)

            val enter = Button(this)
            enter.text = "입장"
            enter.textSize = 12f
            enter.backgroundTintList = getColorStateList(R.color.button_primary)
            enter.setTextColor(getColor(R.color.text_primary))
            enter.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40),
            ).also { it.topMargin = dp(6) }
            enter.setOnClickListener {
                selectedCharacterId = character.id
                selectedCharacterName = character.name
                // 8방향 아트(기사·궁수·마법사·사제)로 직업을 맞춘다.
                surface.setSelfClassIndex(m.redmoonm.client.render.SpriteBank.classIndexOfJob(character.characterClass))
                client.setCharacterForResume(character.id, character.name)
                client.enterWorld(character.id, character.name)
                showStartPanel(false)
            }
            card.addView(enter)
            characterList.addView(card)
        }
        newCharacterButton.isEnabled = list.characters.size < max
        newCharacterButton.text = if (list.characters.size >= max) "캐릭터 최대 3개" else "+ 새 캐릭터 만들기"
        if (list.notice.isNotBlank()) showNoticeBanner(list.notice)
    }

    private fun showCreateSection(show: Boolean) {
        createSection.visibility = if (show) View.VISIBLE else View.GONE
        characterSection.visibility = if (show) View.GONE else View.VISIBLE
        if (show) {
            buildClassGrid()
            newCharacterName.setText("")
        }
    }

    private var selectedClassId = 0

    private fun buildClassGrid() {
        classGrid.removeAllViews()
        var row: LinearLayout? = null
        for ((index, cls) in Classes.ALL.withIndex()) {
            if (index % 3 == 0) {
                row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                row.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                classGrid.addView(row)
            }
            val cell = LinearLayout(this)
            cell.orientation = LinearLayout.VERTICAL
            cell.setPadding(dp(8), dp(8), dp(8), dp(8))
            val cellParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            cellParams.marginEnd = dp(6)
            cell.layoutParams = cellParams
            cell.background = getDrawable(if (cls.id == selectedClassId) R.drawable.bg_class_selected else R.drawable.bg_class_cell)

            val name = TextView(this)
            name.text = cls.name
            name.setTextColor(if (cls.unlocked) getColor(R.color.text_primary) else getColor(R.color.text_tertiary))
            name.textSize = 13f
            cell.addView(name)

            val role = TextView(this)
            role.text = if (cls.unlocked) cls.role else "다음 업데이트에서 개방"
            role.setTextColor(getColor(R.color.text_tertiary))
            role.textSize = 9f
            cell.addView(role)

            cell.setOnClickListener {
                if (cls.unlocked) {
                    selectedClassId = cls.id
                    buildClassGrid()
                } else {
                    Toast.makeText(this, "다음 업데이트에서 개방됩니다", Toast.LENGTH_SHORT).show()
                }
            }
            row?.addView(cell)
        }
    }

    private fun submitCharacter() {
        val name = newCharacterName.text.toString().trim()
        if (!Regex("^[가-힣a-zA-Z0-9]{2,12}$").matches(name)) {
            newCharacterName.error = "한글·영문·숫자 2~12자만 쓸 수 있습니다"
            return
        }
        hideKeyboard()
        createSubmit.isEnabled = false
        client.createCharacter(name, selectedClassId)
        main.postDelayed({ createSubmit.isEnabled = true }, 1_500)
    }

    // ------------------------------------------------------------ GameClient.Listener

    override fun onPhase(phase: GameClient.Phase, message: String) {
        when (phase) {
            GameClient.Phase.CONNECTING, GameClient.Phase.LOGGING_IN -> {
                if (startPanel.visibility == View.VISIBLE) {
                    loginButton.text = if (phase == GameClient.Phase.CONNECTING) "연결 중…" else "계정 확인 중…"
                }
            }

            GameClient.Phase.CHARACTER_SELECT -> {
                loginButton.text = "접속하기"
                loginSection.visibility = View.GONE
                characterSection.visibility = View.VISIBLE
                createSection.visibility = View.GONE
                showStartPanel(true)
                hideReconnectBanner()
                showLoading(false)
            }

            GameClient.Phase.ENTERING_WORLD -> {
                showStartPanel(false)
                showLoading(true)
            }

            GameClient.Phase.IN_WORLD -> {
                showStartPanel(false)
                hideReconnectBanner()
            }

            GameClient.Phase.CLOSED -> {
                audio.setScene(MusicDirector.Scene.TITLE)
                loginButton.text = "접속하기"
                updateLoginButtonState()
                if (client.state.self == null) {
                    loginSection.visibility = View.VISIBLE
                    showStartPanel(true)
                }
            }

            GameClient.Phase.RECONNECTING -> {
                showReconnectBanner(message.ifBlank { "재접속 중" })
            }

            GameClient.Phase.MANUAL_WAIT -> {
                showReconnectBanner("연결 끊김 · 재연결 버튼을 눌러 다시 시도하세요")
            }

            GameClient.Phase.LOGIN_REQUIRED -> {
                hideReconnectBanner()
                loginSection.visibility = View.VISIBLE
                characterSection.visibility = View.GONE
                showStartPanel(true)
                showNoticeBanner(message.ifBlank { "로그인이 필요합니다" })
            }

            GameClient.Phase.IDLE, GameClient.Phase.CONNECTED -> Unit
        }
    }

    override fun onLoginResult(result: LoginResultMsg) {
        loginButton.text = "접속하기"
        if (!result.success) {
            showLoginError(result.message.ifBlank { ServerError.describe(result.code) })
            updateLoginButtonState()
            return
        }
        selectedCharacterId = 0L
        loginError.visibility = View.GONE
        loginSection.visibility = View.GONE
        characterSection.visibility = View.VISIBLE
        if (result.accountCreated) showNoticeBanner("계정을 만들고 로그인했습니다")
    }

    override fun onCharacterList(list: CharacterListMsg) {
        if (list.code != ServerError.NONE) {
            showNoticeBanner(list.notice.ifBlank { ServerError.describe(list.code) })
            characterSection.visibility = View.VISIBLE
            return
        }
        renderCharacters(list)
        // 생성 직후에는 새 캐릭터가 마지막에 오므로 목록으로 돌아간다.
        if (createSection.visibility == View.VISIBLE) {
            showCreateSection(false)
        }
        maybeAutoEnterLastCharacter(list)
    }

    /** 재시작 복귀: 목록에서 마지막 캐릭터를 찾으면 한 번만 자동 입장한다. */
    private fun maybeAutoEnterLastCharacter(list: CharacterListMsg) {
        if (!autoEnterLastCharacter) return
        autoEnterLastCharacter = false
        val target = list.characters.firstOrNull { it.id == prefs.lastCharacterId }
            ?: list.characters.firstOrNull { it.name == prefs.lastCharacterName }
        if (target == null) {
            showNoticeBanner("마지막 캐릭터를 찾지 못했습니다 · 캐릭터를 선택해 주세요")
            return
        }
        android.util.Log.i("GameActivity", "COLD 자동 입장 캐릭터=${target.name}(${target.id})")
        selectedCharacterId = target.id
        selectedCharacterName = target.name
        // 자동 입장도 수동 입장과 같은 8방향 아트를 쓰도록 직업을 맞춘다.
        surface.setSelfClassIndex(m.redmoonm.client.render.SpriteBank.classIndexOfJob(target.characterClass))
        client.setCharacterForResume(target.id, target.name)
        client.enterWorld(target.id, target.name)
        showStartPanel(false)
        showNoticeBanner("마지막 캐릭터(${target.name})로 복귀했습니다")
    }

    override fun onWorldEntered(result: EnterWorldMsg) {
        selectedCharacterId = result.characterId
        selectedCharacterName = result.name
        client.setCharacterForResume(result.characterId, result.name)
        loadingMapName.text = "맵 ${result.mapId} · 채널 ${result.channel}"
        loadingProgress.progress = 70
        loadingText.text = "캐릭터를 불러오는 중…"
        showStartPanel(false)
        hideReconnectBanner()
        startSceneTicker()
    }

    override fun onChat(line: ChatLine) {
        appendChatRow(line)
    }

    override fun onInventory(list: InventoryListMsg) {
        inventoryList.removeAllViews()
        if (list.items.isEmpty()) {
            inventoryNotice.text = "${list.gold} G · 소지품이 비어 있습니다"
        } else {
            inventoryNotice.text = "${list.gold} G · ${list.items.size}종"
            for (item in list.items) {
                val row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = android.view.Gravity.CENTER_VERTICAL
                row.setPadding(0, dp(4), 0, dp(4))
                // 아이콘: itemCode 접두어로 art/items 10종 중 하나를 고른다(비어 있으면 기본).
                val icon = android.widget.ImageView(this)
                val size = dp(36)
                icon.layoutParams = LinearLayout.LayoutParams(size, size).also { it.marginEnd = dp(8) }
                icon.setImageBitmap(itemIcon(item.itemCode))
                row.addView(icon)

                val label = TextView(this)
                label.text = "${item.name}${if (item.enhanceLevel > 0) " +${item.enhanceLevel}" else ""} ×${item.quantity}" +
                    (if (item.equipped) "  (장착)" else "")
                label.setTextColor(getColor(R.color.text_primary))
                label.textSize = 12f
                row.addView(label)
                inventoryList.addView(row)
            }
        }
    }

    /** 소지품 아이콘 캐시(접두어 → art/items 인덱스). */
    private val itemIcons = HashMap<Int, android.graphics.Bitmap?>()

    private fun itemIcon(code: String): android.graphics.Bitmap? {
        val index = when {
            code.startsWith("wp_") -> 0     // 무기
            code.startsWith("ar_") -> 1     // 방어구
            code.startsWith("ac_") -> 4     // 장신구
            code.startsWith("gn_") -> 7     // 보석·재료
            code.startsWith("po") || code.contains("potion") -> 2
            else -> 2
        }
        itemIcons[index]?.let { return it }
        val bmp = try {
            assets.open("art/items/items-%02d.png".format(index)).use { android.graphics.BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        }
        itemIcons[index] = bmp
        return bmp
    }

    override fun onConnectionLost(reason: String, willReconnect: Boolean) {
        if (willReconnect) {
            showReconnectBanner("연결이 끊겼습니다 · 자동 재접속 중")
        } else {
            hideReconnectBanner()
            showLoading(false)
            main.postDelayed({
                if (client.state.self == null) {
                    showStartPanel(true)
                    loginSection.visibility = View.VISIBLE
                }
                showNoticeBanner("연결이 종료되었습니다: $reason")
            }, 300)
        }
    }

    override fun onNotice(text: String) {
        client.state.showNotice(text)
        showNoticeBanner(text)
    }

    override fun onPing(roundTripMs: Long) = Unit

    override fun onReconnected() {
        hideReconnectBanner()
        showNoticeBanner("재접속했습니다")
    }

    override fun onDuplicateLogin(text: String) {
        hideReconnectBanner()
        showStartPanel(true)
        loginSection.visibility = View.VISIBLE
        characterSection.visibility = View.GONE
        autoEnterLastCharacter = false
        AlertDialog.Builder(this)
            .setTitle("다른 곳에서 접속")
            .setMessage(text.ifBlank { "다른 곳에서 접속하여 이 화면의 연결이 종료되었습니다" })
            .setPositiveButton("확인", null)
            .show()
    }

    override fun onLinkChanged(from: NetworkMonitor.LinkKind, to: NetworkMonitor.LinkKind, text: String) {
        client.state.appendSystem(text)
        showNoticeBanner(text)
    }

    override fun onError(code: Int, text: String, relatedOpcode: Int) {
        val message = text.ifBlank { ServerError.describe(code) }
        when (code) {
            // 2·4 아이디/비밀번호 → 로그인 필드 하단
            ServerError.INVALID_CREDENTIALS, ServerError.ACCOUNT_NOT_FOUND -> {
                loginSection.visibility = View.VISIBLE
                showStartPanel(true)
                showLoginError(message)
                passwordInput.requestFocus()
            }

            // 1 잘못된 요청 → 토스트, 화면 유지(잘못 입력된 필드는 포커스)
            ServerError.BAD_REQUEST -> {
                showNoticeBanner(message)
                if (createSection.visibility == View.VISIBLE) newCharacterName.requestFocus()
            }

            ServerError.ACCOUNT_BANNED -> {
                AlertDialog.Builder(this)
                    .setTitle("이용 제한")
                    .setMessage(message)
                    .setPositiveButton("확인") { _, _ ->
                        client.disconnect()
                        loginSection.visibility = View.VISIBLE
                        showStartPanel(true)
                    }
                    .show()
            }

            ServerError.SESSION_EXPIRED -> {
                AlertDialog.Builder(this)
                    .setTitle("세션 만료")
                    .setMessage(message)
                    .setPositiveButton("확인") { _, _ ->
                        loginSection.visibility = View.VISIBLE
                        showStartPanel(true)
                    }
                    .show()
            }

            // 5 캐릭터 없음 → 목록 재요청
            ServerError.CHARACTER_NOT_FOUND -> {
                showNoticeBanner(message)
                client.requestCharacterList()
            }

            // 6·7 이름 문제 → 생성 화면의 이름 필드
            ServerError.DUPLICATE_CHARACTER_NAME, ServerError.INVALID_CHARACTER_NAME -> {
                newCharacterName.error = message
                showCreateSection(true)
                newCharacterName.requestFocus()
            }

            // 9 요청 과다 → 토스트 + 1초 입력 억제(GameState.rateLimitedUntilMs)
            ServerError.RATE_LIMITED -> showNoticeBanner(message)

            // 10 서버 정원 → 다이얼로그 + 채널 안내
            ServerError.SERVER_FULL -> {
                AlertDialog.Builder(this)
                    .setTitle("서버 정원")
                    .setMessage(message)
                    .setPositiveButton("확인", null)
                    .show()
            }

            // 11 버전 불일치 → 차단 다이얼로그
            ServerError.UNSUPPORTED_VERSION -> {
                AlertDialog.Builder(this)
                    .setTitle("버전 안내")
                    .setMessage(message)
                    .setCancelable(false)
                    .setPositiveButton("업데이트 확인") { _, _ -> checkForUpdates(silent = false) }
                    .setNegativeButton("나중에", null)
                    .show()
            }

            // 12 서버 내부 오류 → 토스트(자동 재시도는 보낼 요청 본문이 없어 수동 안내)
            ServerError.INTERNAL_ERROR -> showNoticeBanner(message)

            // 14 대상 사라짐 → 대상 카드 해제
            ServerError.TARGET_NOT_FOUND -> {
                client.state.targetId = null
                showNoticeBanner(message)
            }

            // 16 캐릭터 한도 → 생성 진입 차단
            ServerError.CHARACTER_LIMIT_REACHED -> {
                showCreateSection(false)
                newCharacterButton.isEnabled = false
                newCharacterButton.text = "캐릭터 최대 3개"
                showNoticeBanner(message)
            }

            // 17 미구현 → 토스트(스킬·인벤토리 버튼은 이미 비활성/안내)
            ServerError.NOT_IMPLEMENTED -> showNoticeBanner(message)

            // 8·15 는 GameClient 가 이어서 처리한다(재입장·스냅샷 대기).
            ServerError.NOT_IN_WORLD, ServerError.ALREADY_IN_WORLD -> showNoticeBanner(message)

            else -> showNoticeBanner(message)
        }
    }

    // ------------------------------------------------------------ GameSurfaceView.Actions

    override fun onWorldTap(worldX: Float, worldY: Float, entityId: Int?) {
        val state = client.state
        val hit = entityId?.let { state.entity(it) }

        if (hit != null) {
            if (state.targetId == hit.id) {
                attackEntity(hit)
            } else {
                state.targetId = hit.id
                val me = state.self
                val distance = if (me == null) 0 else m.redmoonm.client.game.chebyshev(
                    me.mover.toX, me.mover.toY, hit.mover.toX, hit.mover.toY,
                )
                client.state.showNotice("${hit.name} 선택 · 거리 ${distance}타일")
            }
            return
        }

        // 빈 땅: 대상 해제 + 최대 8타일까지 한 번 이동
        state.targetId = null
        val me = state.self ?: return
        val targetX = Math.round(worldX)
        val targetY = Math.round(worldY)
        val distance = m.redmoonm.client.game.chebyshev(
            me.mover.toX, me.mover.toY, targetX.toFloat(), targetY.toFloat(),
        )
        if (distance == 0) return
        if (distance > ProtocolConstants.MAX_MOVE_TILES) {
            client.state.showNotice("한 번에 8타일까지 이동할 수 있습니다")
            return
        }
        client.sendMove(targetX, targetY)
    }

    private fun attackEntity(target: m.redmoonm.client.game.RenderEntity) {
        val state = client.state
        val me = state.self ?: return
        val distance = m.redmoonm.client.game.chebyshev(
            me.mover.toX, me.mover.toY, target.mover.toX, target.mover.toY,
        )
        if (distance > ProtocolConstants.ATTACK_RANGE) {
            client.state.showNotice("${target.name} 까지 ${distance}타일 · 사거리 밖입니다")
            return
        }
        client.sendAttack(target.id)
        audio.playSfx("sfx-02-swing")
    }

    override fun onOpenChat() {
        surface.closeMenu()
        audio.playSfx("sfx-16-npc-talk")
        showChatSheet(chatSheet.visibility != View.VISIBLE)
    }

    override fun onOpenInventory() {
        surface.closeMenu()
        audio.playSfx("sfx-16-npc-talk")
        inventorySheet.visibility = View.VISIBLE
        inventoryNotice.text = "불러오는 중…"
        inventoryList.removeAllViews()
        client.requestInventory()
        main.postDelayed({
            if (inventoryList.childCount == 0 && inventoryNotice.text == "불러오는 중…") {
                inventoryNotice.text = "프로토콜 v1 서버에는 소지품 목록 응답이 없습니다"
            }
        }, 1_800)
    }

    override fun onOpenMenu() {
        surface.closeMenu()
        audio.playSfx("sfx-16-npc-talk")
        val me = client.state.self
        menuCharacterInfo.text = if (me == null) "캐릭터 정보 없음" else buildString {
            append("${me.name}   Lv.${me.level}\n")
            append("EXP ${me.exp} · ${me.gold} G\n")
            append("HP ${me.hp}/${me.maxHp} · MP ${me.mp}/${me.maxMp}")
        }
        val token = client.sessionTokenPreview()
        menuServerInfo.text = buildString {
            append("${prefs.serverUrl}\n")
            append("RTT ${if (client.state.pingMs >= 0) "${client.state.pingMs}ms" else "-"}")
            append(" · 채널 ${me?.channel ?: "-"}")
            if (token.isNotEmpty()) append(" · 토큰 $token…")
        }
        menuSheet.visibility = View.VISIBLE
    }

    override fun onSkillLocked() {
        Toast.makeText(this, "스킬은 v2에서 지원 예정입니다", Toast.LENGTH_SHORT).show()
    }

    override fun onOpenCharacter() {
        val me = client.state.self
        val text = if (me == null) "캐릭터 정보 없음" else buildString {
            append("${me.name}   Lv.${me.level}\n")
            append("HP ${me.hp}/${me.maxHp} · MP ${me.mp}/${me.maxMp}\n")
            append("EXP ${me.exp} · ${me.gold} G\n")
            append("채널 ${me.channel} · 접속 ${me.onlineInChannel}명")
        }
        AlertDialog.Builder(this)
            .setTitle("캐릭터")
            .setMessage(text)
            .setPositiveButton("확인", null)
            .show()
    }

    override fun onOpenSettings() = openSettings()

    override fun onQuest() {
        client.state.showNotice("진행 중인 임무가 없습니다")
        showNoticeBanner("진행 중인 임무가 없습니다 · 퀘스트는 v2에서 열립니다")
    }

    override fun onGuild() {
        client.state.showNotice("혈맹 시스템은 v2입니다")
        showNoticeBanner("혈맹 시스템은 v2에서 열립니다")
    }

    override fun onIconCommand(index: Int) = Unit

    // ------------------------------------------------------------ 채팅

    private fun showChatSheet(show: Boolean) {
        chatSheet.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            chatInput.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(chatInput, InputMethodManager.SHOW_IMPLICIT)
        } else {
            hideKeyboard()
        }
    }

    private fun selectScope(scope: Int) {
        chatScope = scope
        val selected = getColor(R.color.accent_text)
        val normal = getColor(R.color.text_secondary)
        scopeLocal.setTextColor(if (scope == ChatBroadcastMsg.SCOPE_LOCAL) selected else normal)
        scopeChannel.setTextColor(if (scope == ChatBroadcastMsg.SCOPE_CHANNEL) selected else normal)
    }

    private fun sendChat() {
        val text = chatInput.text.toString()
        if (text.isBlank()) return
        if (client.sendChat(text, chatScope)) {
            chatInput.setText("")
        }
    }

    private fun appendChatRow(line: ChatLine) {
        val row = TextView(this)
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(Date(line.atMs))
        val tag = when (line.scope) {
            ChatBroadcastMsg.SCOPE_CHANNEL -> "[채널]"
            ChatBroadcastMsg.SCOPE_SYSTEM -> "[시스템]"
            else -> "[근거리]"
        }
        row.text = "$tag ${if (line.from.isNotEmpty()) "${line.from}  " else ""}${line.text}   $stamp"
        row.setTextColor(
            when (line.scope) {
                ChatBroadcastMsg.SCOPE_SYSTEM -> getColor(R.color.state_gold)
                ChatBroadcastMsg.SCOPE_CHANNEL -> getColor(R.color.text_primary)
                else -> getColor(R.color.text_primary)
            }
        )
        row.textSize = 12f
        row.setPadding(0, dp(3), 0, dp(3))
        chatList.addView(row)
        while (chatList.childCount > 200) chatList.removeViewAt(0)
        if (chatSheet.visibility == View.VISIBLE) {
            (chatList.parent as? ScrollView)?.post { (chatList.parent as ScrollView).fullScroll(View.FOCUS_DOWN) }
        }
    }

    // ------------------------------------------------------------ 배너/기타

    private fun showNoticeBanner(text: String) {
        noticeBanner.text = text
        noticeBanner.visibility = View.VISIBLE
        main.removeCallbacks(hideNotice)
        main.postDelayed(hideNotice, 4_000)
    }

    private val hideNotice = Runnable { noticeBanner.visibility = View.GONE }

    private fun showReconnectBanner(text: String) {
        reconnectText.text = text
        reconnectBanner.visibility = View.VISIBLE
        reconnectVisible = true
    }

    private fun hideReconnectBanner() {
        reconnectBanner.visibility = View.GONE
        reconnectVisible = false
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun testConnection() {
        val dialog = AlertDialog.Builder(this)
            .setTitle("연결 테스트")
            .setMessage("${prefs.serverUrl}\n\n연결하는 중…")
            .setNegativeButton("닫기", null)
            .create()
        dialog.show()
        UpdateChecker(this).testConnection(prefs.serverUrl) { ok, message ->
            dialog.setMessage("${prefs.serverUrl}\n\n$message")
            if (!ok) dialog.setIcon(android.R.drawable.ic_dialog_alert)
        }
    }

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setTitle("월드 나가기")
            .setMessage("연결을 닫고 로그인 화면으로 돌아갑니다.")
            .setPositiveButton("나가기") { _, _ ->
                client.disconnect()
                client.state.clearChat()
                showStartPanel(true)
                loginSection.visibility = View.VISIBLE
                characterSection.visibility = View.GONE
                hideReconnectBanner()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun checkForUpdates(silent: Boolean) {
        if (updateChecked && silent) return
        updateChecked = true
        UpdateChecker(this).check { result ->
            when (result) {
                is UpdateChecker.Result.Available -> showUpdateDialog(result.manifest)
                is UpdateChecker.Result.UpToDate -> if (!silent) Toast.makeText(this, "최신 버전입니다", Toast.LENGTH_SHORT).show()
                is UpdateChecker.Result.Failed -> if (!silent) {
                    Toast.makeText(this, "업데이트 확인 실패: ${result.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showUpdateDialog(manifest: UpdateChecker.Manifest) {
        val notes = manifest.notes.ifBlank { "변경 요약이 없습니다" }
        AlertDialog.Builder(this)
            .setTitle("새 버전 ${manifest.versionName} (${manifest.versionCode})")
            .setMessage(notes)
            .setPositiveButton("지금 설치") { _, _ -> UpdateChecker(this).downloadAndInstall(manifest) { status ->
                if (status.isNotBlank()) Toast.makeText(this, status, Toast.LENGTH_LONG).show()
            } }
            .setNegativeButton("나중에", null)
            .show()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(accountInput.windowToken, 0)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        /** 서버 상태 기준 전투 판정 반경(설계서 20 §3). */
        private const val COMBAT_RADIUS_TILES = 8
        private const val VILLAGE_MAP_ID = 1
        private const val DUNGEON_MAP_ID = 3
    }

    // ------------------------------------------------------------ 생명주기

    override fun onStart() {
        super.onStart()
        audio.start()
        network.start()
        if (client.phase == GameClient.Phase.IDLE || client.phase == GameClient.Phase.CLOSED) {
            client.connect()
        }
    }

    override fun onResume() {
        super.onResume()
        frames.start()
        audio.onResume()
        // 백그라운드에서 돌아왔을 때의 소켓 정책(생존 확인·세션 재개·재로그인).
        client.onAppResumed()
        if (client.phase == GameClient.Phase.IN_WORLD) startSceneTicker()
    }

    override fun onPause() {
        super.onPause()
        client.onAppPaused()
        frames.stop()
        audio.onPause()
        stopSceneTicker()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        surface.refreshViewport()
    }

    override fun onBackPressed() {
        when {
            surface.isMenuOpen() -> surface.closeMenu()
            chatSheet.visibility == View.VISIBLE -> showChatSheet(false)
            inventorySheet.visibility == View.VISIBLE -> inventorySheet.visibility = View.GONE
            menuSheet.visibility == View.VISIBLE -> menuSheet.visibility = View.GONE
            client.phase == GameClient.Phase.IN_WORLD -> onOpenMenu()
            characterSection.visibility == View.VISIBLE || createSection.visibility == View.VISIBLE -> confirmLogout()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            // 정상 종료(finish)에서는 소켓과 재개 토큰을 정리한다. 프로세스 강제 종료는 이 길로 오지 않는다.
            client.shutdown()
        }
        stopSceneTicker()
        network.stop()
        frames.stop()
        audio.release()
        ArtResources.sprites?.let { /* 캐시는 앱 수명 동안 유지한다 */ }
        client.setListener(null)
        main.removeCallbacksAndMessages(null)
    }

    // ------------------------------------------------------------ BGM 장면

    /**
     * 설계서 20 §3: 전투 진입은 서버 상태(반경 8타일 적대 엔티티)로 판단한다.
     * 1초마다 상태만 읽어 장면이 바뀔 때만 음악을 바꾼다(MusicDirector 가 중복을 걸러 준다).
     */
    private fun startSceneTicker() {
        if (sceneTick != null) return
        val tick = object : Runnable {
            override fun run() {
                updateScene()
                main.postDelayed(this, 1_000L)
            }
        }
        sceneTick = tick
        tick.run()
    }

    private fun stopSceneTicker() {
        sceneTick?.let { main.removeCallbacks(it) }
        sceneTick = null
    }

    private fun updateScene() {
        val state = client.state
        val me = state.self ?: run {
            audio.setScene(MusicDirector.Scene.TITLE)
            return
        }
        val monsterNear = state.entities.any {
            it.kind == EntitySnapshotMsg.KIND_MONSTER && it.hp > 0 &&
                chebyshev(me.mover.toX, me.mover.toY, it.mover.toX, it.mover.toY) <= COMBAT_RADIUS_TILES
        }
        val scene = when {
            monsterNear -> MusicDirector.Scene.COMBAT   // 보스/전투 = BGM-05
            me.mapId == VILLAGE_MAP_ID -> MusicDirector.Scene.VILLAGE   // BGM-02
            me.mapId == DUNGEON_MAP_ID -> MusicDirector.Scene.DUNGEON   // BGM-04
            else -> MusicDirector.Scene.FIELD           // BGM-03
        }
        audio.setScene(scene)
    }
}
