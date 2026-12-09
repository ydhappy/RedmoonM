package m.eldarn.client.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.util.Log
import m.eldarn.client.res.AssetSource

/**
 * 오디오 한 벌을 묶는 진입점(설계서 20).
 *
 * 예링 님이 로고·SFX·BGM 을 보내면 `assets/audio/` 에 파일을 넣고 `audio.json` 을 채우는 것만으로
 * 소리가 난다. **아직 파일이 없으면 모든 재생이 no-op** 이고 경고는 정확히 한 줄만 남는다.
 * 어떤 경우에도 크래시하지 않는다(앱 심사 기준).
 */
class GameAudio(
    context: Context,
    /** 카탈로그를 읽을 통로. 시험에서는 비어 있는 디렉터리를 넣어 "audio.json 없음"을 재현한다. */
    source: AssetSource = AssetSource.assets(context.applicationContext.assets),
) {

    private val app: Context = context.applicationContext

    val volumes = VolumeStore(app)
    val catalog: AudioCatalog = AudioCatalogLoader.load(source)
    val sounds = SoundManager(app, catalog, volumes)
    val music = MusicDirector(sounds)

    private val focus = AudioFocusGate(app, object : AudioFocusGate.Listener {
        override fun onFocusChanged(hasFocus: Boolean, duck: Boolean) {
            when {
                duck -> sounds.duck()
                hasFocus -> {
                    sounds.unduck()
                    if (pausedByFocus) {
                        pausedByFocus = false
                        sounds.resumeFromBackground()
                        Log.i(TAG, "포커스 회복 · BGM 재개")
                    }
                }

                else -> {
                    pausedByFocus = true
                    sounds.pauseForBackground()
                }
            }
        }
    })

    private var started = false
    private var pausedByFocus = false
    private var receivedNoisy = false
    private var combat = false

    /** 이어폰 분리 시 BGM 즉시 정지(설계서 20 §4). 재개는 사용자가 화면을 다시 열 때. */
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            receivedNoisy = true
            sounds.pauseForBackground()
            Log.i(TAG, "이어폰 분리 · BGM 정지")
        }
    }

    /** 앱이 화면에 나올 때 한 번. */
    fun start() {
        if (started) return
        started = true
        if (!catalog.loaded) {
            Log.w(TAG, "Audio catalog missing · 무음 모드 (${catalog.error ?: "audio.json 없음"})")
        } else if (catalog.missing.isNotEmpty()) {
            Log.w(
                TAG,
                "Audio files missing · ${catalog.missing.size}/${catalog.entries.size}종 없음 · 무음 모드 " +
                    "(${catalog.missing.take(3).joinToString { it.id }})",
            )
        } else {
            Log.i(TAG, catalog.summary())
        }
        // SFX 82파일을 백그라운드로 미리 올린다(첫 타격 소리 누락 방지).
        sounds.preloadSfx()
        try {
            app.registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        } catch (e: Exception) {
            Log.w(TAG, "이어폰 분리 수신자 등록 실패: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    fun onPause() {
        sounds.pauseForBackground()
    }

    fun onResume() {
        if (!focus.hasFocus()) focus.request()
        sounds.refreshVolumes()
        if (!receivedNoisy) sounds.resumeFromBackground()
    }

    fun setScene(scene: MusicDirector.Scene) {
        music.setScene(scene)
    }

    /** 전투 진입·종료에 맞춰 BGM 을 덕킹한다(0.6배). 발소리·타격음이 BGM 에 묻히지 않게. */
    fun setCombat(active: Boolean) {
        if (combat == active) return
        combat = active
        if (active) {
            sounds.duck(COMBAT_DUCK_SCALE)
        } else {
            sounds.unduck()
        }
    }

    fun playSfx(id: String, gainScale: Float = 1f, pitch: Float = 1f) {
        sounds.playSfx(id, gainScale, pitch)
    }

    fun onVolumesChanged() {
        sounds.refreshVolumes()
    }

    fun release() {
        try {
            app.unregisterReceiver(noisyReceiver)
        } catch (_: Exception) {
        }
        focus.abandon()
        music.clear()
        sounds.release()
        started = false
    }

    /** 설정 화면 진단 항목(설계서 20 §6). */
    fun diagnostics(): String = buildString {
        append("카탈로그: ${if (catalog.loaded) "v${catalog.version ?: "-"} · ${catalog.entries.size}종" else "없음(무음 모드)"}\n")
        append("BGM: ${catalog.bgm.size}곡 · SFX: ${catalog.sfx.size}종\n")
        if (catalog.missing.isNotEmpty()) {
            append("파일 없음: ${catalog.missing.take(5).joinToString { it.id }}")
            if (catalog.missing.size > 5) append(" 외 ${catalog.missing.size - 5}")
            append("\n")
        }
        append("현재 BGM: ${music.currentLabel()}${sounds.currentBgm?.let { " ($it)" } ?: ""}\n")
        append("음량: ${volumes.summary()}\n")
        append("오디오 포커스: ${if (focus.hasFocus()) "있음" else "없음"}")
    }

    companion object {
        private const val TAG = "GameAudio"

        /** 전투 덕킹 시 BGM 배율. */
        private const val COMBAT_DUCK_SCALE = 0.6f

        /** 테스트·진단용: 카탈로그만 읽는다(재생 장치를 만들지 않는다). */
        fun loadCatalog(context: Context): AudioCatalog =
            AudioCatalogLoader.load(AssetSource.assets(context.applicationContext.assets))
    }
}
