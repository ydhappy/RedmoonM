package m.redmoonm.client.audio

import android.content.Context
import android.content.SharedPreferences

/**
 * 음량 저장소(설계서 20 §2·§6).
 *
 * Master/BGM/SFX 0.0~1.0 과 음소거를 앱 전용 SharedPreferences 에 남긴다. 변경 즉시 반영되고
 * 앱을 다시 켜도 유지된다. 값은 항상 0~1로 잘라서 돌려준다(잘못된 값이 들어와도 소리가 터지지 않게).
 */
class VolumeStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("redmoonm_audio", Context.MODE_PRIVATE)

    var master: Float
        get() = prefs.getFloat(KEY_MASTER, 1f).coerceIn(0f, 1f)
        set(value) = prefs.edit().putFloat(KEY_MASTER, value.coerceIn(0f, 1f)).apply()

    var bgm: Float
        get() = prefs.getFloat(KEY_BGM, 0.8f).coerceIn(0f, 1f)
        set(value) = prefs.edit().putFloat(KEY_BGM, value.coerceIn(0f, 1f)).apply()

    var sfx: Float
        get() = prefs.getFloat(KEY_SFX, 1f).coerceIn(0f, 1f)
        set(value) = prefs.edit().putFloat(KEY_SFX, value.coerceIn(0f, 1f)).apply()

    var muted: Boolean
        get() = prefs.getBoolean(KEY_MUTED, false)
        set(value) = prefs.edit().putBoolean(KEY_MUTED, value).apply()

    /** 실제 BGM 에 곱할 값. */
    fun bgmGain(): Float = if (muted) 0f else master * bgm

    /** 실제 SFX 에 곱할 값. */
    fun sfxGain(): Float = if (muted) 0f else master * sfx

    fun summary(): String =
        "Master ${percent(master)} · BGM ${percent(bgm)} · SFX ${percent(sfx)}" + if (muted) " · 음소거" else ""

    private fun percent(value: Float): String = "${(value * 100).toInt()}%"

    companion object {
        private const val KEY_MASTER = "master"
        private const val KEY_BGM = "bgm"
        private const val KEY_SFX = "sfx"
        private const val KEY_MUTED = "muted"
    }
}
