package m.redmoonm.client.util

import android.content.Context
import m.redmoonm.client.BuildConfig

/** 앱 설정 저장소. 서버 주소와 마지막 아이디만 남긴다(비밀번호는 저장하지 않는다). */
class Prefs(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("redmoonm", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, null) ?: BuildConfig.SERVER_URL
        set(value) {
            val normalized = normalizeUrl(value)
            prefs.edit().putString(KEY_SERVER_URL, normalized).apply()
        }

    var lastAccount: String
        get() = prefs.getString(KEY_LAST_ACCOUNT, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LAST_ACCOUNT, value).apply()
        }

    fun resetServerUrl() {
        prefs.edit().remove(KEY_SERVER_URL).apply()
    }

    companion object {
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_LAST_ACCOUNT = "last_account"

        /**
         * 사용자가 넣은 주소를 웹소켓 주소로 다듬는다.
         * - http:// → ws://, https:// → wss://, 스킴이 없으면 wss://
         * - 경로가 비어 있으면 /ws (게임 서버 엔드포인트)
         */
        fun normalizeUrl(raw: String): String {
            var value = raw.trim()
            if (value.isEmpty()) return BuildConfig.SERVER_URL
            value = when {
                value.startsWith("wss://", ignoreCase = true) -> value
                value.startsWith("ws://", ignoreCase = true) -> value
                value.startsWith("https://", ignoreCase = true) -> "wss://" + value.substring(8)
                value.startsWith("http://", ignoreCase = true) -> "ws://" + value.substring(7)
                // 설계서 07 §2.3: 스킴이 없으면 ws:// 로 본다(로컬/내부 주소 위주).
                else -> "ws://$value"
            }
            val schemeEnd = value.indexOf("://") + 3
            val pathStart = value.indexOf('/', schemeEnd)
            if (pathStart < 0 || pathStart == value.length - 1) {
                value = value.trimEnd('/') + "/ws"
            }
            return value
        }
    }
}
