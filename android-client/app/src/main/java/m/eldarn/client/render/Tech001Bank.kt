package m.eldarn.client.render

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import m.eldarn.client.iso.Tech001Tables

/**
 * ART-TECH-001 ①②③ 자산 로더.
 *
 * - 캐릭터: 직업별 아틀라스 2048×2048 2장 + 그림자 1장(페이지를 통째로 디코드해 캐시)
 * - 몬스터: 5종 × 8방향 × 5모션 PNG. 필요한 프레임만 디코드하고 LRU(96장)로 버린다.
 * - 타일: 284장 + 루프 40장. 처음 쓰일 때 디코드하는 지연 캐시.
 *
 * onDraw 에서 디코드하지 않는다. 자산이 없으면 null 을 돌려주고 호출자가 기존 경로로 폴백한다.
 */
class Tech001Bank(private val assets: AssetManager) {

    private val pages = HashMap<String, Bitmap?>()
    private val tiles = HashMap<Int, Bitmap?>()
    private val loops = HashMap<Int, Bitmap?>()
    private val monsterFrames = object : LinkedHashMap<String, Bitmap?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap?>?): Boolean = size > MONSTER_CACHE
    }

    var loadedPages = 0
        private set
    var loadedTiles = 0
        private set
    var loadedMonsterFrames = 0
        private set
    val missing = ArrayList<String>()

    private fun decode(path: String, config: Bitmap.Config = Bitmap.Config.ARGB_8888): Bitmap? = try {
        assets.open(path).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = config }) }
    } catch (_: Exception) {
        null
    }

    private fun page(path: String): Bitmap? {
        if (pages.containsKey(path)) return pages[path]
        val bmp = decode(path)
        pages[path] = bmp
        if (bmp != null) loadedPages++ else missing.add(path)
        return bmp
    }

    fun hasChars(): Boolean = page(Tech001Tables.CHAR_PAGES[0][0]) != null

    fun hasTiles(): Boolean = tile(0) != null

    /** 타일 인덱스 → 비트맵(지연). */
    fun tile(index: Int): Bitmap? {
        if (index !in 0 until Tech001Tables.TILE_COUNT) return null
        if (tiles.containsKey(index)) return tiles[index]
        val bmp = decode(Tech001Tables.TILE_FILES[index])
        tiles[index] = bmp
        if (bmp != null) loadedTiles++ else missing.add(Tech001Tables.TILE_FILES[index])
        return bmp
    }

    /** 루프 그룹·프레임 → 비트맵. group 은 [Tech001Tables.LOOP_GROUPS] 순서. */
    fun loop(group: Int, frame: Int): Bitmap? {
        if (group !in Tech001Tables.LOOP_FILES.indices) return null
        val files = Tech001Tables.LOOP_FILES[group]
        val key = group * 8 + (frame % files.size + files.size) % files.size
        if (loops.containsKey(key)) return loops[key]
        val bmp = decode(files[(frame % files.size + files.size) % files.size])
        loops[key] = bmp
        return bmp
    }

    /** 캐릭터 아틀라스 페이지(직업·페이지). */
    fun charPage(classIndex: Int, pageIndex: Int): Bitmap? {
        val c = classIndex.coerceIn(0, Tech001Tables.CHAR_PAGES.size - 1)
        val list = Tech001Tables.CHAR_PAGES[c]
        val p = pageIndex.coerceIn(0, list.size - 1)
        return page(list[p])
    }

    fun charShadowPage(classIndex: Int): Bitmap? {
        val c = classIndex.coerceIn(0, Tech001Tables.CHAR_SHADOWS.size - 1)
        return page(Tech001Tables.CHAR_SHADOWS[c])
    }

    /** 몬스터 본체 프레임. monster 0~4 · dir 0~7 · pose 0~4 · frame. */
    fun monsterFrame(monster: Int, dir: Int, pose: Int, frame: Int): Bitmap? {
        val path = Tech001Tables.monsterFrame(monster, dir, pose, frame)
        if (monsterFrames.containsKey(path)) return monsterFrames[path]
        val bmp = decode(path)
        monsterFrames[path] = bmp
        if (bmp != null) loadedMonsterFrames++ else missing.add(path)
        return bmp
    }

    /** 몬스터 접지 그림자(별도 레이어). */
    fun monsterShadow(monster: Int, dir: Int, pose: Int, frame: Int): Bitmap? {
        val path = Tech001Tables.monsterShadow(monster, dir, pose, frame)
        if (monsterFrames.containsKey(path)) return monsterFrames[path]
        val bmp = decode(path)
        monsterFrames[path] = bmp
        if (bmp != null) loadedMonsterFrames++ else missing.add(path)
        return bmp
    }

    /**
     * 내 직업의 대기·이동·공격 프레임을 미리 읽는다(첫 타격 시 끊김 방지).
     * 아틀라스 페이지 2장을 디코드하므로 32MB 내외를 쓴다 — 앱이 자기 직업만 들고 있는다.
     */
    fun preload(classIndex: Int): Pair<Int, Int> {
        var ok = 0
        var expected = 0
        for (p in 0 until Tech001Tables.CHAR_PAGES[classIndex.coerceIn(0, 3)].size) {
            expected++
            if (charPage(classIndex, p) != null) ok++
        }
        expected++
        if (charShadowPage(classIndex) != null) ok++
        return ok to expected
    }

    /** 화면에 처음 등장하는 종류의 타일 비트맵을 미리 읽는다(월드 진입 1회). */
    fun preloadTiles(count: Int = 64) {
        for (i in 0 until minOf(count, Tech001Tables.TILE_COUNT)) tile(i)
    }

    companion object {
        /** 몬스터 프레임 LRU 상한(장). 152×128 PNG ≈ 20KB, 디코드 ≈ 78KB → 약 7.5MB. */
        const val MONSTER_CACHE = 96
    }
}
