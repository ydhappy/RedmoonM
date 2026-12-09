package m.eldarn.client.render

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.IOException

/**
 * 앱 assets 의 아트 자산을 **한 번만** 디코드해 메모리에 캐시한다.
 * onDraw 에서 디코드하지 않는다(프레임당 할당·GC 금지).
 *
 * 자산 경로는 이 저장소의 `assets/art` 규약을 그대로 따른다.
 *  - art/bg.png                        배경 원화(화면 cover)
 *  - art/dir/{class}-{0..7}-{dir}.png   8방향 × 4클래스 = 32장
 *  - art/chars-0..3 / monsters-0..4 / npc-0..2 / items-0..9 / skills-0..11
 */
class SpriteBank(private val assets: AssetManager) {

    private val cache = HashMap<String, Bitmap?>()

    /** 로드에 성공한 비트맵 수(보고용). */
    var loadedCount = 0
        private set

    /** 로드에 실패한 경로(0건이어야 한다). */
    val missing: MutableList<String> = ArrayList()

    private fun load(path: String): Bitmap? {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return try {
            assets.open(path).use { BitmapFactory.decodeStream(it, null, options) }
        } catch (_: IOException) {
            null
        }
    }

    fun get(path: String): Bitmap? {
        if (cache.containsKey(path)) return cache[path]
        val bitmap = load(path)
        cache[path] = bitmap
        if (bitmap != null) loadedCount++ else missing.add(path)
        return bitmap
    }

    fun background(): Bitmap? = get(BG)

    fun directionSprite(classIndex: Int, directionIndex: Int): Bitmap? {
        val cls = CLASS_NAMES[classIndex.coerceIn(0, CLASS_NAMES.size - 1)]
        val dir = Direction8.NAMES[directionIndex.coerceIn(0, 7)]
        return get("art/dir/$cls-$directionIndex-$dir.png")
    }

    fun charSprite(index: Int): Bitmap? = get("art/chars/chars-%02d.png".format(index.coerceIn(0, 3)))

    fun monsterSprite(index: Int): Bitmap? = get("art/monsters/monsters-%02d.png".format(index.coerceIn(0, 4)))

    fun npcSprite(index: Int): Bitmap? = get("art/npc/npc-%02d.png".format(index.coerceIn(0, 2)))

    fun itemSprite(index: Int): Bitmap? = get("art/items/items-%02d.png".format(index.coerceIn(0, 9)))

    fun skillSprite(index: Int): Bitmap? = get("art/skills/skills-%02d.png".format(index.coerceIn(0, 11)))

    /**
     * 8방향 32장을 전부 미리 읽는다. 화면 진입 시 1회.
     * @return (성공 수, 기대 수)
     */
    fun preloadDirectionSprites(): Pair<Int, Int> {
        var ok = 0
        for (c in CLASS_NAMES.indices) {
            for (d in 0 until 8) {
                if (directionSprite(c, d) != null) ok++
            }
        }
        return ok to CLASS_NAMES.size * 8
    }

    /** HUD 가 쓰는 아이콘(아이템 10·스킬 12·몬스터 5·NPC 3·배경)까지 미리 읽는다. */
    fun preloadAll(): Pair<Int, Int> {
        var ok = 0
        var expected = 0
        val loaders: List<() -> Bitmap?> = buildList {
            add { background() }
            for (c in CLASS_NAMES.indices) for (d in 0 until 8) add { directionSprite(c, d) }
            for (i in 0 until 4) add { charSprite(i) }
            for (i in 0 until 5) add { monsterSprite(i) }
            for (i in 0 until 3) add { npcSprite(i) }
            for (i in 0 until 10) add { itemSprite(i) }
            for (i in 0 until 12) add { skillSprite(i) }
        }
        for (loader in loaders) {
            expected++
            if (loader() != null) ok++
        }
        return ok to expected
    }

    companion object {
        const val BG = "art/bg.png"

        /** 인덱스 → 자산 접두어. 서버 직업 id(0~8)를 4종 아트로 매핑한다. */
        val CLASS_NAMES = arrayOf("knight", "archer", "mage", "priest")

        /**
         * 서버 직업 id → 아트 클래스 인덱스(knight/archer/mage/priest).
         * MVP 4직업은 0 기사 · 1 궁수 · 2 술사 · 3 사제로 그대로 맞는다.
         * 4~8 은 legacy 시드(창병·검사·총잡이·궁수·술사…)를 그대로 그릴 때의 대응이다.
         */
        private val CLASS_BY_JOB = intArrayOf(0, 1, 2, 3, 3, 2, 0, 2, 1)

        fun classIndexOfJob(jobId: Int): Int =
            if (jobId in CLASS_BY_JOB.indices) CLASS_BY_JOB[jobId] else 0
    }
}
