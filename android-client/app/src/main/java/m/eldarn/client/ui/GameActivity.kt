package m.eldarn.client.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import m.eldarn.client.BuildConfig
import m.eldarn.client.R
import m.eldarn.client.audio.GameAudio
import m.eldarn.client.audio.MusicDirector
import m.eldarn.client.game.ChatLine
import m.eldarn.client.game.Classes
import m.eldarn.client.game.CombatPing
import m.eldarn.client.game.ItemUseFeedback
import m.eldarn.client.game.NpcCatalog
import m.eldarn.client.game.NpcDialogState
import m.eldarn.client.game.QuickSlotBar
import m.eldarn.client.game.ShopState
import m.eldarn.client.net.GameClient
import m.eldarn.client.net.NetworkMonitor
import m.eldarn.client.perf.FrameLogger
import m.eldarn.client.protocol.CharacterListMsg
import m.eldarn.client.protocol.ChatBroadcastMsg
import m.eldarn.client.protocol.DeathNoticeMsg
import m.eldarn.client.protocol.EnterWorldMsg
import m.eldarn.client.protocol.InventoryListMsg
import m.eldarn.client.protocol.LoginResultMsg
import m.eldarn.client.protocol.ProtocolConstants
import m.eldarn.client.protocol.ServerError
import m.eldarn.client.render.GameSurfaceView
import m.eldarn.client.res.ArtResources
import m.eldarn.client.protocol.EntitySnapshotMsg
import m.eldarn.client.game.chebyshev
import m.eldarn.client.update.UpdateChecker
import m.eldarn.client.util.Prefs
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
    private lateinit var titleOverlay: FrameLayout
    private lateinit var titlePrompt: TextView
    private lateinit var titleVersion: TextView
    private lateinit var connectionStatus: TextView
    private lateinit var connectionDot: View
    private lateinit var characterEmpty: TextView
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

    private lateinit var splashOverlay: FrameLayout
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

    /** S0 타이틀을 지나 시작 화면(S1)으로 들어왔는지. false 면 아직 서버에 접속하지 않는다. */
    private var titleDismissed = false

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
        surface.onSfx = { id, gain -> audio.playSfx(id, gain) }
        surface.onCombat = { active -> audio.setCombat(active) }
        surface.frameObserver = { nanos ->
            if (::frames.isInitialized) frames.onRenderFrame(nanos)
        }
        client.setListener(this)

        serverLabel.text = prefs.serverUrl
        accountInput.setText(prefs.lastAccount)
        rememberCheck.isChecked = prefs.lastAccount.isNotEmpty()
        footerText.text = "프로토콜 v${ProtocolConstants.VERSION} · 앱 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        titleVersion.text = "v${BuildConfig.VERSION_NAME}"
        updateLoginButtonState()
        showStartPanel(false)
        setConnectionStatus(GameClient.Phase.IDLE, "")

        val restoring = restoreAfterProcessDeath(savedInstanceState == null)
        auditArtInBackground()
        main.postDelayed({ checkForUpdates(silent = true) }, 1_200)
        showSplash(restoring)
    }

    /**
     * S0 스플래시 — 700ms 뒤 사라지고 타이틀(또는 복귀 중이면 월드 로딩)로 넘어간다.
     * 타이틀은 「화면을 눌러 여정을 시작한다」를 기다리는 화면이다.
     */
    private fun showSplash(restoring: Boolean) {
        splashOverlay.visibility = View.VISIBLE
        splashOverlay.alpha = 1f
        main.postDelayed({
            splashOverlay.animate().alpha(0f).setDuration(200).withEndAction {
                splashOverlay.visibility = View.GONE
                if (restoring) {
                    titleDismissed = true
                    showLoading(true)
                } else {
                    showTitle()
                }
            }.start()
        }, if (restoring) 500 else 700)
    }

    /** S0 타이틀. 화면 어디를 눌러도 S1 로 넘어간다. */
    private fun showTitle() {
        if (titleDismissed || isFinishing) return
        titleOverlay.visibility = View.VISIBLE
        titleOverlay.alpha = 0f
        titleOverlay.animate().alpha(1f).setDuration(320).start()
        titlePrompt.alpha = 1f
        titlePrompt.animate().alpha(0.45f).setDuration(1_400).setStartDelay(320)
            .withEndAction { pulseTitlePrompt() }.start()
    }

    private fun pulseTitlePrompt() {
        if (titleDismissed || titleOverlay.visibility != View.VISIBLE) return
        titlePrompt.animate().alpha(1f).setDuration(1_400)
            .withEndAction { pulseTitlePrompt() }.start()
    }

    /** 여정 시작 — 타이틀을 닫고 S1 로그인 판에서 서버의 문을 두드린다. */
    private fun startJourney() {
        if (titleDismissed) return
        titleDismissed = true
        audio.playSfx("sfx-05-ui-tap")
        titlePrompt.animate().cancel()
        titleOverlay.animate().alpha(0f).setDuration(220).withEndAction {
            titleOverlay.visibility = View.GONE
            titleOverlay.alpha = 1f
        }.start()
        showStartPanel(true)
        loginSection.visibility = View.VISIBLE
        characterSection.visibility = View.GONE
        createSection.visibility = View.GONE
        updateLoginButtonState()
        resumeHint?.let { showNoticeBanner(it); resumeHint = null }
        client.connect()
    }

    /** S5 월드 로딩: 첫 WorldSnapshot 이 올 때까지 유지한다. */
    private var loadingEnteredAt = 0L

    private fun showLoading(show: Boolean) {
        // 재개가 빨라 스냅샷이 이미 도착한 뒤에 부르는 경우 — 빈 로딩을 띄우지 않는다.
        if (show && client.phase == GameClient.Phase.IN_WORLD && client.state.self != null) {
            loadingOverlay.visibility = View.GONE
            return
        }
        loadingOverlay.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            loadingEnteredAt = System.currentTimeMillis()
            loadingProgress.progress = 40
            loadingText.text = getString(R.string.loading_title)
            loadingRetry.visibility = View.GONE
            loadingMapName.text = getString(R.string.loading_world)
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
                loadingText.text = getString(R.string.loading_slow)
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
    private fun restoreAfterProcessDeath(freshStart: Boolean): Boolean {
        if (!freshStart) return false
        if (client.restoreLastSession()) {
            autoEnterLastCharacter = true
            android.util.Log.i("GameActivity", "COLD 마지막 이름(${prefs.lastCharacterName})으로 복귀")
            return true
        }
        if (prefs.lastCharacterId > 0L && prefs.lastCharacterName.isNotEmpty()) {
            autoEnterLastCharacter = true
            resumeHint = "이름을 밝히면 마지막 이름(${prefs.lastCharacterName})으로 돌아간다"
        }
        return false
    }

    /** 시작 화면이 보인 뒤에 보여 줄 안내(마지막 이름 복귀). */
    private var resumeHint: String? = null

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
                    showNoticeBanner("아트 검증에 실패했다 · 그림은 실루엣으로 대체된다")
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
        titleOverlay = findViewById(R.id.title_overlay)
        titlePrompt = findViewById(R.id.title_prompt)
        titleVersion = findViewById(R.id.title_version)
        connectionStatus = findViewById(R.id.connection_status)
        connectionDot = findViewById(R.id.connection_dot)
        characterEmpty = findViewById(R.id.character_empty)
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
        titleOverlay.setOnClickListener { startJourney() }
        titlePrompt.setOnClickListener { startJourney() }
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
            loadingText.text = "다시 부르는 중…"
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
            showLoginError(getString(R.string.s1_error_short))
            return
        }
        audio.playSfx("sfx-05-ui-tap")
        if (rememberCheck.isChecked) prefs.lastAccount = account else prefs.lastAccount = ""
        hideKeyboard()
        loginError.visibility = View.GONE
        loginButton.text = getString(R.string.s1_action_busy)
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
            if (loginSection.visibility == View.VISIBLE) loginButton.text = getString(R.string.s1_action)
            updateLoginButtonState()
        }
    }

    /** S1 의 연결 상태 한 줄. 단계와 서버 문구로 점 색과 글자를 정한다. */
    private fun setConnectionStatus(phase: GameClient.Phase, message: String) {
        val text: String
        val color: Int
        when (phase) {
            GameClient.Phase.CONNECTING, GameClient.Phase.LOGGING_IN -> {
                text = getString(R.string.s1_status_connecting)
                color = R.color.state_warn
            }
            GameClient.Phase.CONNECTED, GameClient.Phase.CHARACTER_SELECT,
            GameClient.Phase.ENTERING_WORLD, GameClient.Phase.IN_WORLD -> {
                text = getString(R.string.s1_status_connected)
                color = R.color.state_ok
            }
            GameClient.Phase.RECONNECTING -> {
                text = message.ifBlank { getString(R.string.reconnect_default) }
                color = R.color.state_warn
            }
            GameClient.Phase.CLOSED, GameClient.Phase.MANUAL_WAIT, GameClient.Phase.LOGIN_REQUIRED -> {
                text = getString(R.string.s1_status_lost)
                color = R.color.state_danger
            }
            else -> {
                text = getString(R.string.s1_status_idle)
                color = R.color.text_tertiary
            }
        }
        connectionStatus.text = text
        connectionDot.backgroundTintList = ColorStateList.valueOf(getColor(color))
    }

    // ------------------------------------------------------------ 캐릭터

    private fun renderCharacters(list: CharacterListMsg) {
        characterList.removeAllViews()
        val max = 3
        characterHeader.text = getString(R.string.s2_count, list.characters.size)
        characterEmpty.visibility = if (list.characters.isEmpty()) View.VISIBLE else View.GONE
        for (character in list.characters) {
            val card = LinearLayout(this)
            card.orientation = LinearLayout.HORIZONTAL
            card.gravity = android.view.Gravity.CENTER_VERTICAL
            card.background = getDrawable(R.drawable.bg_card)
            card.setPadding(dp(10), dp(8), dp(10), dp(8))
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            params.bottomMargin = dp(8)
            card.layoutParams = params

            val portrait = ImageView(this)
            portrait.layoutParams = LinearLayout.LayoutParams(dp(48), dp(72)).also { it.marginEnd = dp(12) }
            portrait.scaleType = ImageView.ScaleType.FIT_CENTER
            portrait.setImageBitmap(characterPortrait(character.characterClass))
            portrait.contentDescription = Classes.nameOf(character.characterClass)
            card.addView(portrait)

            val info = LinearLayout(this)
            info.orientation = LinearLayout.VERTICAL
            info.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

            val title = TextView(this)
            val last = character.id == prefs.lastCharacterId
            title.text = buildString {
                append(character.name)
                append("   Lv.").append(character.level)
                if (last) append("   · 마지막 이름")
            }
            title.setTextColor(getColor(R.color.text_primary))
            title.textSize = 15f
            title.typeface = android.graphics.Typeface.SERIF
            info.addView(title)

            val job = TextView(this)
            job.text = Classes.nameOf(character.characterClass)
            job.setTextColor(Classes.colorOf(character.characterClass))
            job.textSize = 12f
            info.addView(job)

            val detail = TextView(this)
            detail.text = "맵 ${character.mapId} · ${character.gold} G" +
                (if (character.guild.isNotEmpty()) " · ${character.guild}" else "")
            detail.setTextColor(getColor(R.color.text_tertiary))
            detail.textSize = 11f
            info.addView(detail)
            card.addView(info)

            val enter = Button(this)
            enter.text = getString(R.string.s2_enter)
            enter.textSize = 12f
            enter.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(44),
            )
            enter.setOnClickListener {
                selectedCharacterId = character.id
                selectedCharacterName = character.name
                // 8방향 아트(기사·궁수·술사·사제)로 직업을 맞춘다.
                playClassIndex = m.eldarn.client.render.SpriteBank.classIndexOfJob(character.characterClass)
                surface.setSelfClassIndex(playClassIndex)
                client.setCharacterForResume(character.id, character.name)
                client.enterWorld(character.id, character.name)
                showStartPanel(false)
            }
            card.addView(enter)
            characterList.addView(card)
        }
        newCharacterButton.isEnabled = list.characters.size < max
        newCharacterButton.text = if (list.characters.size >= max) {
            getString(R.string.s2_max)
        } else {
            getString(R.string.s2_new)
        }
        if (list.notice.isNotBlank()) showNoticeBanner(list.notice)
    }

    /** 캐릭터 초상 — assets/art/chars/chars-0X.png (기사·궁수·술사·사제). */
    private val portraitCache = HashMap<Int, Bitmap?>()

    private fun characterPortrait(classId: Int): Bitmap? {
        val index = m.eldarn.client.render.SpriteBank.classIndexOfJob(classId)
        portraitCache[index]?.let { return it }
        val bitmap = try {
            assets.open("art/chars/chars-%02d.png".format(index)).use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        }
        portraitCache[index] = bitmap
        return bitmap
    }

    private fun showCreateSection(show: Boolean) {
        createSection.visibility = if (show) View.VISIBLE else View.GONE
        characterSection.visibility = if (show) View.GONE else View.VISIBLE
        if (show) {
            if (Classes.of(selectedClassId) == null) selectedClassId = Classes.DEFAULT_ID
            buildClassGrid()
            newCharacterName.setText("")
        }
    }

    private var selectedClassId = Classes.DEFAULT_ID

    /** 지금 월드에서 조종 중인 캐릭터의 아트 클래스(0~3) — 스킬 3칸 선택에 쓴다. */
    private var playClassIndex = 0

    /** 네 갈래 직업 — 2열. 고른 길만 금빛 테두리로 남긴다. */
    private fun buildClassGrid() {
        classGrid.removeAllViews()
        var row: LinearLayout? = null
        for ((index, cls) in Classes.ALL.withIndex()) {
            if (index % 2 == 0) {
                row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                row.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                classGrid.addView(row)
            }
            val cell = LinearLayout(this)
            cell.orientation = LinearLayout.HORIZONTAL
            cell.gravity = android.view.Gravity.CENTER_VERTICAL
            cell.setPadding(dp(8), dp(8), dp(8), dp(8))
            val cellParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            cellParams.marginEnd = dp(6)
            cellParams.bottomMargin = dp(6)
            cell.layoutParams = cellParams
            cell.background = getDrawable(
                if (cls.id == selectedClassId) R.drawable.bg_class_selected else R.drawable.bg_class_cell
            )

            val portrait = ImageView(this)
            portrait.layoutParams = LinearLayout.LayoutParams(dp(32), dp(48)).also { it.marginEnd = dp(8) }
            portrait.scaleType = ImageView.ScaleType.FIT_CENTER
            portrait.setImageBitmap(characterPortrait(cls.id))
            portrait.contentDescription = cls.name
            cell.addView(portrait)

            val texts = LinearLayout(this)
            texts.orientation = LinearLayout.VERTICAL
            texts.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

            val name = TextView(this)
            name.text = cls.name
            name.setTextColor(if (cls.id == selectedClassId) getColor(R.color.gold_text) else getColor(R.color.text_primary))
            name.textSize = 13f
            name.typeface = android.graphics.Typeface.SERIF
            texts.addView(name)

            val role = TextView(this)
            role.text = cls.role
            role.setTextColor(getColor(R.color.text_tertiary))
            role.textSize = 10f
            texts.addView(role)
            cell.addView(texts)

            cell.setOnClickListener {
                selectedClassId = cls.id
                audio.playSfx("sfx-05-ui-tap")
                buildClassGrid()
            }
            row?.addView(cell)
        }
    }

    private fun submitCharacter() {
        val name = newCharacterName.text.toString().trim()
        if (!Regex("^[가-힣a-zA-Z0-9]{2,12}$").matches(name)) {
            newCharacterName.error = getString(R.string.s3_name_error)
            return
        }
        hideKeyboard()
        createSubmit.isEnabled = false
        client.createCharacter(name, selectedClassId)
        main.postDelayed({ createSubmit.isEnabled = true }, 1_500)
    }

    // ------------------------------------------------------------ GameClient.Listener

    override fun onPhase(phase: GameClient.Phase, message: String) {
        setConnectionStatus(phase, message)
        when (phase) {
            GameClient.Phase.CONNECTING, GameClient.Phase.LOGGING_IN -> {
                if (loginSection.visibility == View.VISIBLE) {
                    loginButton.text = if (phase == GameClient.Phase.CONNECTING) {
                        getString(R.string.s1_action_busy)
                    } else {
                        getString(R.string.s1_status_logging)
                    }
                }
            }

            GameClient.Phase.CHARACTER_SELECT -> {
                loginButton.text = getString(R.string.s1_action)
                loginSection.visibility = View.GONE
                characterSection.visibility = View.VISIBLE
                createSection.visibility = View.GONE
                titleDismissed = true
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
                loginButton.text = getString(R.string.s1_action)
                updateLoginButtonState()
                if (client.state.self == null) {
                    titleDismissed = true
                    loginSection.visibility = View.VISIBLE
                    characterSection.visibility = View.GONE
                    showStartPanel(true)
                }
            }

            GameClient.Phase.RECONNECTING -> {
                showReconnectBanner(message.ifBlank { getString(R.string.reconnect_default) })
            }

            GameClient.Phase.MANUAL_WAIT -> {
                showReconnectBanner(getString(R.string.reconnect_manual))
            }

            GameClient.Phase.LOGIN_REQUIRED -> {
                hideReconnectBanner()
                titleDismissed = true
                loginSection.visibility = View.VISIBLE
                characterSection.visibility = View.GONE
                createSection.visibility = View.GONE
                showStartPanel(true)
                showNoticeBanner(message.ifBlank { getString(R.string.s1_status_lost) })
            }

            GameClient.Phase.IDLE, GameClient.Phase.CONNECTED -> Unit
        }
    }

    override fun onLoginResult(result: LoginResultMsg) {
        loginButton.text = getString(R.string.s1_action)
        if (!result.success) {
            showLoginError(result.message.ifBlank { ServerError.describe(result.code) })
            updateLoginButtonState()
            return
        }
        selectedCharacterId = 0L
        loginError.visibility = View.GONE
        loginSection.visibility = View.GONE
        characterSection.visibility = View.VISIBLE
        createSection.visibility = View.GONE
        if (result.accountCreated) showNoticeBanner(getString(R.string.s1_created))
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
            showNoticeBanner("마지막 이름을 찾지 못했다 · 이름을 고른다")
            return
        }
        android.util.Log.i("GameActivity", "COLD 자동 입장 캐릭터=${target.name}(${target.id})")
        selectedCharacterId = target.id
        selectedCharacterName = target.name
        // 자동 입장도 수동 입장과 같은 8방향 아트를 쓰도록 직업을 맞춘다.
        playClassIndex = m.eldarn.client.render.SpriteBank.classIndexOfJob(target.characterClass)
        surface.setSelfClassIndex(playClassIndex)
        client.setCharacterForResume(target.id, target.name)
        client.enterWorld(target.id, target.name)
        showStartPanel(false)
        showNoticeBanner("마지막 이름(${target.name})으로 돌아왔다")
    }

    override fun onWorldEntered(result: EnterWorldMsg) {
        selectedCharacterId = result.characterId
        selectedCharacterName = result.name
        client.setCharacterForResume(result.characterId, result.name)
        loadingMapName.text = "맵 ${result.mapId} · 채널 ${result.channel}"
        loadingProgress.progress = 70
        loadingText.text = getString(R.string.loading_title)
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
            inventoryNotice.text = "${list.gold} G · ${getString(R.string.inventory_empty)}"
        } else {
            val usable = list.items.count { QuickSlotBar.isConsumable(it) }
            inventoryNotice.text = "${list.gold} G · ${list.items.size}종" +
                if (usable > 0) " · 쓸 수 있는 것 $usable" else ""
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
                    (if (item.equipped) "  (몸에 걸침)" else "")
                label.setTextColor(getColor(R.color.text_primary))
                label.textSize = 12f
                label.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                row.addView(label)

                // 소모품만 "사용" — UseItem(14){entryId, count}. 결과는 InventoryUpdate(112)가 확정한다.
                if (QuickSlotBar.isConsumable(item)) {
                    val use = TextView(this)
                    use.text = "사용"
                    use.setTextColor(getColor(R.color.accent_text))
                    use.textSize = 12f
                    use.setPadding(dp(12), dp(6), dp(2), dp(6))
                    use.setOnClickListener {
                        if (client.useInventoryItem(item.entryId, item.name)) {
                            audio.playSfx("sfx-09-potion", 0.9f)
                        }
                    }
                    row.addView(use)
                }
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
            showReconnectBanner(getString(R.string.reconnect_default))
        } else {
            hideReconnectBanner()
            showLoading(false)
            main.postDelayed({
                if (client.state.self == null) {
                    showStartPanel(true)
                    loginSection.visibility = View.VISIBLE
                }
                showNoticeBanner("연결이 닫혔다: $reason")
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
        showNoticeBanner("같은 자리로 돌아왔다")
    }

    override fun onDuplicateLogin(text: String) {
        hideReconnectBanner()
        showStartPanel(true)
        loginSection.visibility = View.VISIBLE
        characterSection.visibility = View.GONE
        autoEnterLastCharacter = false
        AlertDialog.Builder(this)
            .setTitle("다른 곳에서 같은 계정")
            .setMessage(text.ifBlank { ServerError.describe(ServerError.DUPLICATE_LOGIN) })
            .setPositiveButton("확인", null)
            .show()
    }

    override fun onLinkChanged(from: NetworkMonitor.LinkKind, to: NetworkMonitor.LinkKind, text: String) {
        client.state.appendSystem(text)
        showNoticeBanner(text)
    }

    /** 전투 결과는 렌더 스레드가 GameState 큐에서 직접 꺼낸다(여기서는 아무 일도 하지 않는다). */
    override fun onCombat(ping: CombatPing) = Unit

    /** 쓰러졌다 — 화면은 캔버스 사망 팝업이 맡고, 여기서는 소리·패널 정리·안내만 한다. */
    override fun onDeath(notice: DeathNoticeMsg) {
        surface.closeMenu()
        showChatSheet(false)
        inventorySheet.visibility = View.GONE
        menuSheet.visibility = View.GONE
        audio.playSfx("sfx-08-death", 1f)
        val killer = notice.killerName.ifBlank { "알 수 없는 손" }
        val penalty = if (notice.penaltyExp > 0) " · 경험치 -${notice.penaltyExp}" else ""
        showNoticeBanner("${killer} 에게 쓰러졌다$penalty")
    }

    /** 부활했다(142 StatUpdate). */
    override fun onRespawned() {
        audio.playSfx("sfx-17-portal", 0.6f)
        showNoticeBanner("일어났다 · 호흡을 고른다")
    }

    /** NPC 대화(146) — 팝업은 캔버스가 그리고, 여기서는 소리와 기록만 한다. */
    override fun onNpcDialog(dialog: NpcDialogState) {
        audio.playSfx("sfx-16-npc-talk", 0.9f)
        client.state.appendSystem("[${dialog.kindLabel}] ${dialog.name}")
    }

    /** 상점(147·148) — 골드가 바뀌었으면 거래가 끝난 것이다(금화 소리). */
    override fun onShopUpdate(shop: ShopState?) {
        if (shop == null) {
            lastShopGold = -1L
            return
        }
        if (lastShopGold >= 0L && shop.gold != lastShopGold) {
            audio.playSfx("sfx-11-gold", 0.9f)
        }
        lastShopGold = shop.gold
    }

    /** 소모품 사용(112) — 회복량을 알린다. 수치는 서버 공지 문구에서 읽은 실제값이다. */
    override fun onItemUsed(feedback: ItemUseFeedback) {
        audio.playSfx(if (feedback.hp > 0) "sfx-24-heal" else "sfx-09-potion", 0.8f)
        val parts = buildList {
            if (feedback.hp > 0) add("HP +${feedback.hp}")
            if (feedback.mp > 0) add("MP +${feedback.mp}")
        }
        if (parts.isNotEmpty()) {
            showNoticeBanner("${feedback.itemName.ifBlank { "아이템" }} · ${parts.joinToString(" · ")}")
        }
    }

    /** 상점 골드 추적 — 147 로 열 때는 소리를 내지 않고, 148 로 골드가 바뀌면 거래 성사음. */
    private var lastShopGold = -1L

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
                    .setTitle("세션이 끊겼다")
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
                    .setTitle("자리가 없다")
                    .setMessage(message)
                    .setPositiveButton("확인", null)
                    .show()
            }

            // 11 버전 불일치 → 차단 다이얼로그
            ServerError.UNSUPPORTED_VERSION -> {
                AlertDialog.Builder(this)
                    .setTitle("판이 다르다")
                    .setMessage(message)
                    .setCancelable(false)
                    .setPositiveButton(getString(R.string.action_update_check)) { _, _ -> checkForUpdates(silent = false) }
                    .setNegativeButton(getString(R.string.action_later), null)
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
                newCharacterButton.text = getString(R.string.s2_max)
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
            // NPC(kind 2) — 탭하면 대화/상점. 2타일 밖이면 걸어가서 붙는다(GameClient.tapNpc).
            if (NpcCatalog.isNpc(hit.kind)) {
                state.targetId = null
                if (client.tapNpc(hit.id)) {
                    audio.playSfx("sfx-16-npc-talk", 0.8f)
                } else {
                    showNoticeBanner("${hit.name} 과(와) 이야기할 수 없다")
                }
                return
            }
            if (state.targetId == hit.id) {
                attackEntity(hit)
            } else {
                client.cancelApproach()
                state.targetId = hit.id
                val me = state.self
                val distance = if (me == null) 0 else m.eldarn.client.game.manhattan(
                    me.mover.toX, me.mover.toY, hit.mover.toX, hit.mover.toY,
                )
                client.state.showNotice("${hit.name} 고름 · 거리 ${distance}타일")
            }
            return
        }

        // 빈 땅: 대상 해제 + 최대 8타일까지 한 번 이동
        client.cancelApproach()
        state.targetId = null
        val me = state.self ?: return
        val targetX = Math.round(worldX)
        val targetY = Math.round(worldY)
        val distance = m.eldarn.client.game.chebyshev(
            me.mover.toX, me.mover.toY, targetX.toFloat(), targetY.toFloat(),
        )
        if (distance == 0) return
        if (distance > ProtocolConstants.MAX_MOVE_TILES) {
            client.state.showNotice("한 번에 8타일까지 이동할 수 있습니다")
            return
        }
        client.sendMove(targetX, targetY)
    }

    private fun attackEntity(target: m.eldarn.client.game.RenderEntity) {
        val state = client.state
        val me = state.self ?: return
        val distance = m.eldarn.client.game.manhattan(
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
        inventoryNotice.text = getString(R.string.inventory_loading)
        inventoryList.removeAllViews()
        client.requestInventory()
        main.postDelayed({
            if (inventoryList.childCount == 0 && inventoryNotice.text == getString(R.string.inventory_loading)) {
                inventoryNotice.text = getString(R.string.inventory_empty)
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
        Toast.makeText(this, "스킬 창은 다음 판에서 열린다", Toast.LENGTH_SHORT).show()
    }

    /** 스킬 한 칸을 눌렀다 — 판정·전송·연출은 [GameSurfaceView] 가 이미 마쳤다. */
    override fun onSkill(index: Int) {
        val spec = m.eldarn.client.render.SkillCatalog.forClass(playClassIndex).getOrNull(index)
        val me = client.state.self
        if (spec != null && me != null) {
            // 연출은 화면이 이미 띄웠다. 여기서는 "무엇을 몇 MP 로 썼는지"만 조용히 남긴다.
            client.state.appendSystem("${spec.name} · MP -${spec.mpCost}")
        }
    }

    /** 사망 팝업의 부활 버튼을 눌렀다(Respawn(60) 은 화면이 이미 보냈다). */
    override fun onRespawn() {
        showNoticeBanner("일어서는 중…")
    }

    /** 스킬 창 — 직업별 3종의 비용·쿨다운·사거리와 지금 남은 쿨다운. */
    override fun onOpenSkillBook() {
        val now = System.currentTimeMillis()
        val me = client.state.self
        val skills = m.eldarn.client.render.SkillCatalog.forClass(playClassIndex)
        val text = buildString {
            for ((index, spec) in skills.withIndex()) {
                val left = client.state.cooldownLeftMs(spec.id, now)
                append("${index + 1}. ").append(spec.name)
                append("  MP ").append(spec.mpCost)
                append(" · 쿨 ").append(spec.cooldownMs / 1000).append("초")
                if (spec.rangeTiles > 0) append(" · 사거리 ").append(spec.rangeTiles).append("타일")
                else append(" · 자기 자신")
                append("\n   ")
                append(
                    when {
                        me == null -> "월드에 들어와야 쓸 수 있다"
                        me.mp < spec.mpCost -> "마나 부족 (지금 ${me.mp})"
                        left > 0 -> "재사용까지 ${(left + 999) / 1000}초"
                        spec.needsTarget && client.state.targetId == null -> "대상을 고른 뒤 쓴다"
                        else -> "지금 쓸 수 있다"
                    }
                )
                append("\n")
            }
            append("\nMP ${me?.mp ?: 0}/${me?.maxMp ?: 0}")
        }
        AlertDialog.Builder(this)
            .setTitle("스킬 · ${Classes.nameOf(playClassIndex)}")
            .setMessage(text)
            .setPositiveButton(getString(R.string.action_close), null)
            .show()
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
            .setTitle("이 이름")
            .setMessage(text)
            .setPositiveButton(getString(R.string.action_close), null)
            .show()
    }

    override fun onOpenSettings() = openSettings()

    override fun onQuest() {
        client.state.showNotice("지금은 맡을 임무가 없다")
        showNoticeBanner("임무는 다음 판에서 열린다")
    }

    override fun onGuild() {
        client.state.showNotice("혈맹은 아직 열리지 않았다")
        showNoticeBanner("혈맹은 다음 판에서 열린다")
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
            .setTitle("서버에 닿는지 살핀다")
            .setMessage("${prefs.serverUrl}\n\n문을 두드리는 중…")
            .setNegativeButton(getString(R.string.action_close), null)
            .create()
        dialog.show()
        UpdateChecker(this).testConnection(prefs.serverUrl) { ok, message ->
            dialog.setMessage("${prefs.serverUrl}\n\n$message")
            if (!ok) dialog.setIcon(android.R.drawable.ic_dialog_alert)
        }
    }

    private fun confirmLogout() {
        AlertDialog.Builder(this)
            .setTitle("월드에서 나간다")
            .setMessage("연결을 닫고 이름을 밝히는 자리로 돌아간다.")
            .setPositiveButton("나간다") { _, _ ->
                client.disconnect()
                client.state.clearChat()
                showStartPanel(true)
                loginSection.visibility = View.VISIBLE
                characterSection.visibility = View.GONE
                hideReconnectBanner()
            }
            .setNegativeButton("그만둔다", null)
            .show()
    }

    private fun checkForUpdates(silent: Boolean) {
        if (updateChecked && silent) return
        updateChecked = true
        UpdateChecker(this).check { result ->
            when (result) {
                is UpdateChecker.Result.Available -> showUpdateDialog(result.manifest)
                is UpdateChecker.Result.UpToDate -> if (!silent) Toast.makeText(this, getString(R.string.msg_update_none), Toast.LENGTH_SHORT).show()
                is UpdateChecker.Result.Failed -> if (!silent) {
                    Toast.makeText(this, "판 확인에 실패했다: ${result.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showUpdateDialog(manifest: UpdateChecker.Manifest) {
        val notes = manifest.notes.ifBlank { "바뀐 점에 대한 기록이 없다" }
        AlertDialog.Builder(this)
            .setTitle("새 판 ${manifest.versionName} (${manifest.versionCode})")
            .setMessage(notes)
            .setPositiveButton(getString(R.string.action_install)) { _, _ -> UpdateChecker(this).downloadAndInstall(manifest) { status ->
                if (status.isNotBlank()) Toast.makeText(this, status, Toast.LENGTH_LONG).show()
            } }
            .setNegativeButton(getString(R.string.action_later), null)
            .show()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val token = currentFocus?.windowToken ?: accountInput.windowToken
        imm.hideSoftInputFromWindow(token, 0)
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
        // 타이틀(S0)을 지나기 전에는 서버에 접속하지 않는다. 문은 사용자가 두드릴 때 열린다.
        if (titleDismissed &&
            (client.phase == GameClient.Phase.IDLE || client.phase == GameClient.Phase.CLOSED)
        ) {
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
            titleOverlay.visibility == View.VISIBLE -> finish()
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
