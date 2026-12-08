package m.redmoonm.client.audio

import android.util.Log

/**
 * 상황에 따라 BGM 을 바꾼다(설계서 20 §2·§3).
 *
 * 전투 진입 판정은 **서버 상태**(반경 8타일 안의 적대 엔티티)를 기준으로 한다. 클라이언트 추측으로
 * 음악을 바꾸면 스냅샷과 어긋난다. 그래서 [Scene] 을 정하는 일은 화면(GameActivity)이 하고,
 * 여기서는 같은 Scene 이 반복될 때 재생을 다시 걸지 않는 것과 크로스페이드 시간만 책임진다.
 */
class MusicDirector(private val sounds: SoundManager) {

    enum class Scene(val bgmId: String, val crossfadeMs: Int) {
        TITLE("bgm-01-title", 800),
        VILLAGE("bgm-02-village", 1_500),
        FIELD("bgm-03-field", 1_500),
        DUNGEON("bgm-04-dungeon", 2_000),
        COMBAT("bgm-05-boss", 1_500),
        BOSS("bgm-05-boss", 1_500),
    }

    @Volatile
    var scene: Scene? = null
        private set

    /** 같은 장면이면 아무 것도 하지 않는다(매 프레임 호출해도 안전). */
    fun setScene(next: Scene) {
        if (scene == next && sounds.currentBgm == next.bgmId) return
        val previous = scene
        scene = next
        val started = sounds.playBgm(next.bgmId, next.crossfadeMs)
        if (started) {
            Log.i(TAG, "BGM ${previous?.name ?: "없음"} → ${next.name} (${next.bgmId}, ${next.crossfadeMs}ms)")
        } else {
            Log.i(TAG, "BGM ${next.name} 재생 못 함 · ${sounds.lastSkipReason ?: "이유 없음"} (무음 유지)")
        }
    }

    fun clear() {
        scene = null
        sounds.stopBgm(300)
    }

    fun currentLabel(): String = scene?.name ?: "없음"

    companion object {
        private const val TAG = "MusicDirector"
    }
}
