package m.redmoonm.client.ui

import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import m.redmoonm.client.BuildConfig
import m.redmoonm.client.R
import m.redmoonm.client.audio.GameAudio
import m.redmoonm.client.audio.VolumeStore
import m.redmoonm.client.res.ArtResources
import m.redmoonm.client.update.UpdateChecker
import m.redmoonm.client.util.Prefs

/** 서버 주소 설정과 업데이트 확인(설계서 07 §2.3). */
class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var serverInput: EditText
    private lateinit var versionText: TextView
    private lateinit var updateStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefs = Prefs(this)
        serverInput = findViewById(R.id.server_input)
        versionText = findViewById(R.id.version_text)
        updateStatus = findViewById(R.id.update_status)

        serverInput.setText(prefs.serverUrl)
        versionText.text = "앱 버전 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n프로토콜 v1 · 패키지 ${packageName}"
        updateStatus.text = ""

        findViewById<Button>(R.id.preset_prod).setOnClickListener {
            serverInput.setText("wss://game-production-fce22038.up.railway.app/ws")
        }
        findViewById<Button>(R.id.preset_local).setOnClickListener {
            serverInput.setText("ws://10.0.2.2:5556/ws")
        }
        findViewById<Button>(R.id.save_button).setOnClickListener { save() }
        findViewById<Button>(R.id.reset_button).setOnClickListener {
            prefs.resetServerUrl()
            serverInput.setText(prefs.serverUrl)
            Toast.makeText(this, "기본 서버 주소로 되돌렸습니다", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.update_button).setOnClickListener { checkUpdate() }

        wireAudioSettings()
        refreshDiagnostics()
    }

    // ------------------------------------------------------------ 소리 · 진단

    private fun wireAudioSettings() {
        val volumes = VolumeStore(this)
        val master = findViewById<SeekBar>(R.id.volume_master)
        val bgm = findViewById<SeekBar>(R.id.volume_bgm)
        val sfx = findViewById<SeekBar>(R.id.volume_sfx)
        val mute = findViewById<CheckBox>(R.id.volume_mute)

        master.progress = (volumes.master * 100).toInt()
        bgm.progress = (volumes.bgm * 100).toInt()
        sfx.progress = (volumes.sfx * 100).toInt()
        mute.isChecked = volumes.muted
        updateVolumeLabels(volumes)

        master.setOnSeekBarChangeListener(simpleSeek { volumes.master = it / 100f; updateVolumeLabels(volumes) })
        bgm.setOnSeekBarChangeListener(simpleSeek { volumes.bgm = it / 100f; updateVolumeLabels(volumes) })
        sfx.setOnSeekBarChangeListener(simpleSeek { volumes.sfx = it / 100f; updateVolumeLabels(volumes) })
        mute.setOnCheckedChangeListener { _, checked ->
            volumes.muted = checked
            updateVolumeLabels(volumes)
        }
    }

    private fun updateVolumeLabels(volumes: VolumeStore) {
        findViewById<TextView>(R.id.volume_master_label).text =
            "전체 ${(volumes.master * 100).toInt()}%" + if (volumes.muted) " · 음소거" else ""
        findViewById<TextView>(R.id.volume_bgm_label).text = "배경음 ${(volumes.bgm * 100).toInt()}%"
        findViewById<TextView>(R.id.volume_sfx_label).text = "효과음 ${(volumes.sfx * 100).toInt()}%"
    }

    private fun simpleSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }

    private fun refreshDiagnostics() {
        findViewById<TextView>(R.id.diag_art).text = "아트: ${ArtResources.summary()}"
        // 카탈로그는 파일 존재만 확인한다(재생 장치를 만들지 않아 화면 이동이 가볍다).
        val catalog = try {
            GameAudio.loadCatalog(this)
        } catch (e: Exception) {
            null
        }
        val audioText = if (catalog == null) "오디오: 읽기 실패" else "오디오: ${catalog.summary()}"
        findViewById<TextView>(R.id.diag_audio).text = audioText
        val tokenAge = prefs.resumeTokenAgeMs()
        val session = buildString {
            append("세션: 마지막 캐릭터 ${prefs.lastCharacterName.ifEmpty { "없음" }}")
            if (prefs.lastCharacterId > 0L) append("(${prefs.lastCharacterId})")
            append(" · 재개 토큰 ")
            append(if (tokenAge < 0 || prefs.resumeToken.isEmpty()) "없음" else "${tokenAge / 1000}초 전 저장")
            append("\n서버: ${prefs.serverUrl}")
        }
        findViewById<TextView>(R.id.diag_session).text = session
    }

    private fun save() {
        val raw = serverInput.text.toString().trim()
        if (raw.isEmpty()) {
            serverInput.error = "주소를 입력해 주세요"
            return
        }
        val normalized = Prefs.normalizeUrl(raw)
        if (!normalized.startsWith("ws://") && !normalized.startsWith("wss://")) {
            serverInput.error = "ws:// 또는 wss:// 주소만 쓸 수 있습니다"
            return
        }
        prefs.serverUrl = normalized
        serverInput.setText(normalized)
        Toast.makeText(this, "저장했습니다. 앱을 다시 시작하면 적용됩니다", Toast.LENGTH_SHORT).show()
    }

    private fun checkUpdate() {
        updateStatus.text = "확인 중…"
        UpdateChecker(this).check { result ->
            when (result) {
                is UpdateChecker.Result.Available -> {
                    updateStatus.text = "새 버전 ${result.manifest.versionName} (${result.manifest.versionCode})"
                    AlertDialog.Builder(this)
                        .setTitle("새 버전이 있습니다")
                        .setMessage(
                            "버전 ${result.manifest.versionName} (${result.manifest.versionCode})\n" +
                                (result.manifest.notes.ifBlank { "변경 요약이 없습니다" })
                        )
                        .setPositiveButton("지금 설치") { _, _ ->
                            UpdateChecker(this).downloadAndInstall(result.manifest) { status ->
                                updateStatus.text = status
                            }
                        }
                        .setNegativeButton("나중에", null)
                        .show()
                }

                UpdateChecker.Result.UpToDate -> updateStatus.text = getString(R.string.msg_update_none)
                is UpdateChecker.Result.Failed -> updateStatus.text = "${getString(R.string.msg_update_failed)} (${result.message})"
            }
        }
    }
}
