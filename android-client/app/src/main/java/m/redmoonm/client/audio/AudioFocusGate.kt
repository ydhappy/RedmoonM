package m.redmoonm.client.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioManager.OnAudioFocusChangeListener
import android.os.Build
import android.util.Log

/**
 * 오디오 포커스 게이트(설계서 20 §2·§4).
 *
 * 전화·내비 안내·다른 앱의 음악이 들어오면 BGM 만 0.3 으로 낮추고(duck), 포커스를 잃으면 BGM 을 멈춘다.
 * 발소리·UI 음(SFX)은 유지한다 — 짧은 효과음은 다른 앱을 방해하지 않는다.
 */
class AudioFocusGate(
    context: Context,
    private val listener: Listener,
) {

    interface Listener {
        /** [hasFocus] 가 false 면 BGM 일시정지, true 면 duck 해제 후 재생 재개 대상. */
        fun onFocusChanged(hasFocus: Boolean, duck: Boolean)
    }

    private val audioManager = context.applicationContext
        .getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val focusListener = OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                Log.i(TAG, "오디오 포커스 획득")
                listener.onFocusChanged(true, false)
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                Log.i(TAG, "오디오 포커스 duck(0.3)")
                listener.onFocusChanged(true, true)
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS -> {
                Log.i(TAG, "오디오 포커스 상실 · BGM 일시정지")
                listener.onFocusChanged(false, false)
            }
        }
    }

    private var request: AudioFocusRequest? = null
    private var focused = false

    /** 포커스를 요청한다. 실패해도 예외 없이 false 만 돌려준다(무음으로 계속). */
    fun request(): Boolean {
        val manager = audioManager ?: return false
        return try {
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
                request = req
                manager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                manager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
            focused = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!focused) Log.i(TAG, "오디오 포커스 거절 result=$result · SFX 만 재생")
            focused
        } catch (e: Exception) {
            Log.w(TAG, "오디오 포커스 요청 실패: ${e.javaClass.simpleName} ${e.message}")
            false
        }
    }

    fun abandon() {
        val manager = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                request?.let { manager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(focusListener)
            }
        } catch (e: Exception) {
            Log.w(TAG, "오디오 포커스 반납 실패: ${e.javaClass.simpleName} ${e.message}")
        }
        request = null
        focused = false
    }

    fun hasFocus(): Boolean = focused

    companion object {
        private const val TAG = "AudioFocusGate"
    }
}
