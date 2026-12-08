package m.redmoonm.client.audio

import m.redmoonm.client.res.AssetSource
import org.json.JSONObject

/**
 * 오디오 카탈로그(설계서 20 §2).
 *
 * `assets/audio/audio.json` 이 어떤 파일을 어떤 id 로 재생할지 정의한다. 예링 님이 로고·SFX·BGM 을
 * 보내면 **파일만 넣고 audio.json 의 항목을 채우면** 코드 수정 없이 소리가 난다.
 * 파일이 없으면 그 id 는 `missing = true` 가 되고 재생 요청은 조용히 무시된다(크래시 금지).
 */
data class AudioEntry(
    val id: String,
    val file: String,
    val channel: String,
    val loop: Boolean,
    val durationMs: Int,
    val missing: Boolean,
)

class AudioCatalog(
    val entries: Map<String, AudioEntry>,
    /** audio.json 자체를 읽었는지. false 면 무음 폴백 모드다. */
    val loaded: Boolean,
    val error: String?,
    val version: Int?,
) {

    val bgm: List<AudioEntry> get() = entries.values.filter { it.channel == CHANNEL_BGM }

    val sfx: List<AudioEntry> get() = entries.values.filter { it.channel == CHANNEL_SFX }

    val missing: List<AudioEntry> get() = entries.values.filter { it.missing }

    fun entry(id: String): AudioEntry? = entries[id]

    /** 재생 가능한 항목만(파일이 있는 것). */
    fun playable(id: String): AudioEntry? = entry(id)?.takeIf { !it.missing }

    fun summary(): String = when {
        !loaded -> "오디오 카탈로그 없음 · 무음 모드 (${error ?: "audio.json 없음"})"
        entries.isEmpty() -> "오디오 카탈로그 비어 있음 · 무음 모드"
        missing.isNotEmpty() -> "오디오 ${entries.size}종 중 ${missing.size}종 파일 없음 · 무음 모드"
        else -> "오디오 ${entries.size}종 준비됨 (BGM ${bgm.size} · SFX ${sfx.size})"
    }

    companion object {
        const val CHANNEL_BGM = "bgm"
        const val CHANNEL_SFX = "sfx"
        const val PATH = "audio/audio.json"
        const val BASE = "audio/"
    }
}

object AudioCatalogLoader {

    /** 절대 예외를 던지지 않는다. 무엇이 잘못됐는지는 [AudioCatalog.error] 에 담는다. */
    fun load(source: AssetSource): AudioCatalog {
        val bytes = source.read(AudioCatalog.PATH)
            ?: return AudioCatalog(emptyMap(), loaded = false, error = "audio.json 없음", version = null)
        return try {
            val root = JSONObject(bytes.decodeToString())
            val version = root.optInt("version", -1).takeIf { it > 0 }
            val entries = LinkedHashMap<String, AudioEntry>()
            readChannel(root, AudioCatalog.CHANNEL_BGM, source, entries)
            readChannel(root, AudioCatalog.CHANNEL_SFX, source, entries)
            AudioCatalog(entries, loaded = true, error = null, version = version)
        } catch (e: Exception) {
            AudioCatalog(emptyMap(), loaded = false, error = "audio.json 해석 실패: ${e.message}", version = null)
        }
    }

    private fun readChannel(
        root: JSONObject,
        channel: String,
        source: AssetSource,
        out: MutableMap<String, AudioEntry>,
    ) {
        val array = root.optJSONArray(channel) ?: return
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id", "")
            val file = item.optString("file", "")
            if (id.isEmpty() || file.isEmpty()) continue
            val path = AudioCatalog.BASE + file
            out[id] = AudioEntry(
                id = id,
                file = path,
                channel = channel,
                loop = item.optBoolean("loop", channel == AudioCatalog.CHANNEL_BGM),
                durationMs = item.optInt("durationMs", 0),
                missing = !source.exists(path),
            )
        }
    }
}
