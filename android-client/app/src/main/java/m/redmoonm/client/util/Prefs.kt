package m.redmoonm.client.util

import android.content.Context
import m.redmoonm.client.BuildConfig

/**
 * 앱 설정 저장소. 서버 주소·마지막 아이디·마지막 캐릭터, 그리고 아주 짧게 사는 재개 토큰만 남긴다.
 *
 * 비밀번호는 저장하지 않는다. 재개 토큰은 서버가 유예(기본 30초) 안에서만 받아 주는 세션 토큰으로,
 * 프로세스가 죽었다 다시 살아났을 때 "같은 캐릭터로 바로 복귀"를 하기 위한 것이다. 그래서 저장 시각을
 * 함께 남기고 [RESUME_TOKEN_TTL_MS] 가 지나면 쓰지 않고 지운다(만료된 토큰을 계속 들고 있지 않는다).
 */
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

    // ------------------------------------------------------------ 마지막 캐릭터

    var lastCharacterId: Long
        get() = prefs.getLong(KEY_LAST_CHARACTER_ID, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_CHARACTER_ID, value).apply()
        }

    var lastCharacterName: String
        get() = prefs.getString(KEY_LAST_CHARACTER_NAME, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LAST_CHARACTER_NAME, value).apply()
        }

    fun rememberCharacter(id: Long, name: String) {
        if (id <= 0L) return
        prefs.edit()
            .putLong(KEY_LAST_CHARACTER_ID, id)
            .putString(KEY_LAST_CHARACTER_NAME, name)
            .apply()
    }

    fun forgetCharacter() {
        prefs.edit().remove(KEY_LAST_CHARACTER_ID).remove(KEY_LAST_CHARACTER_NAME).apply()
    }

    // ------------------------------------------------------------ 재개 토큰(짧은 수명)

    /** 저장된 재개 토큰. 수명이 지났으면 지우고 빈 문자열을 준다. */
    var resumeToken: String
        get() {
            val token = prefs.getString(KEY_RESUME_TOKEN, "") ?: ""
            if (token.isEmpty()) return ""
            val savedAt = prefs.getLong(KEY_RESUME_TOKEN_AT, 0L)
            if (System.currentTimeMillis() - savedAt > RESUME_TOKEN_TTL_MS) {
                clearResumeToken()
                return ""
            }
            return token
        }
        set(value) {
            prefs.edit()
                .putString(KEY_RESUME_TOKEN, value)
                .putLong(KEY_RESUME_TOKEN_AT, System.currentTimeMillis())
                .apply()
        }

    fun clearResumeToken() {
        prefs.edit().remove(KEY_RESUME_TOKEN).remove(KEY_RESUME_TOKEN_AT).apply()
    }

    /** 설정 화면 진단용. 토큰 원문은 절대 보여 주지 않는다. */
    fun resumeTokenAgeMs(): Long {
        val savedAt = prefs.getLong(KEY_RESUME_TOKEN_AT, 0L)
        return if (savedAt <= 0L) -1L else System.currentTimeMillis() - savedAt
    }

    fun resetServerUrl() {
        prefs.edit().remove(KEY_SERVER_URL).apply()
    }

    companion object {
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_LAST_ACCOUNT = "last_account"
        private const val KEY_LAST_CHARACTER_ID = "last_character_id"
        private const val KEY_LAST_CHARACTER_NAME = "last_character_name"
        private const val KEY_RESUME_TOKEN = "resume_token"
        private const val KEY_RESUME_TOKEN_AT = "resume_token_at"

        /**
         * 서버 재접속 유예는 `Game:ReconnectGraceSeconds`(기본 30초)다. 그보다 짧게 잡아
         * 만료 직전의 토큰으로 재개를 시도했다가 실패하는 일을 줄인다.
         */
        const val RESUME_TOKEN_TTL_MS = 20_000L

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
