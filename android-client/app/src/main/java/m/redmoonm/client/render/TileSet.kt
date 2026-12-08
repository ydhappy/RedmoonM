package m.redmoonm.client.render

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import org.json.JSONObject

/**
 * `tile-map.json` 의 규칙(지형 id → 기본/변형/경계 타일, 변환 8종)을 그대로 구현한다.
 *
 * 알고리즘은 팩 문서 17 §2 의사코드와 같다.
 *  1) 성벽(8) 타일의 북쪽 이웃이 성벽이 아니면 총안(21)
 *  2) 경계 규칙: 한쪽 이웃만 다른 지형이면 그 방향 경계 타일을 회전해 쓴다
 *  3) 아니면 (x,y) 해시로 변형 타일 + 8가지 변환 중 하나
 */
class TileRules private constructor(
    private val base: IntArray,
    private val variants: Array<IntArray>,
    private val edge: Array<HashMap<Int, Int>>,
    private val wallTop: Int,
) {

    fun tileIdAt(terrain: Int, x: Int, y: Int, grid: IntArray, w: Int, h: Int): Pair<Int, Int> {
        val t = terrain
        val north = at(grid, w, h, x, y - 1, t)
        val south = at(grid, w, h, x, y + 1, t)
        val west = at(grid, w, h, x - 1, y, t)
        val east = at(grid, w, h, x + 1, y, t)
        if (t == WorldMap.WALL && north != WorldMap.WALL) return wallTop to 0
        edge.getOrNull(t)?.let { rules ->
            rules[north]?.let { if (south == t) return it to 0 }
            rules[south]?.let { if (north == t) return it to 2 }
            rules[west]?.let { if (east == t) return it to 1 }
            rules[east]?.let { if (west == t) return it to 3 }
        }
        val list = variants.getOrNull(t)?.takeIf { it.isNotEmpty() } ?: intArrayOf(base.getOrElse(t) { 4 })
        val v = list[WorldMap.hash(x, y, 11) % list.size]
        val transform = WorldMap.hash(x, y, 53) % 8
        return v to transform
    }

    private fun at(grid: IntArray, w: Int, h: Int, x: Int, y: Int, fallback: Int): Int {
        if (x < 0 || y < 0 || x >= w || y >= h) return fallback
        return grid[y * w + x]
    }

    companion object {
        fun parse(json: JSONObject): TileRules {
            val base = IntArray(32)
            val variants = Array(32) { IntArray(0) }
            val edge = Array(32) { HashMap<Int, Int>() }
            val legend = json.optJSONObject("legend")
            if (legend != null) {
                for (key in legend.keys()) {
                    val id = key.toIntOrNull() ?: continue
                    val o = legend.optJSONObject(key) ?: continue
                    base[id] = o.optInt("base", 0)
                    val arr = o.optJSONArray("variants")
                    if (arr != null) {
                        val list = IntArray(arr.length()) { arr.optInt(it, base[id]) }
                        if (list.isNotEmpty()) variants[id] = list
                    }
                    val e = o.optJSONObject("edge")
                    if (e != null) {
                        for (nk in e.keys()) {
                            val nb = nk.toIntOrNull() ?: continue
                            e.optJSONObject(nk)?.let { edge[id][nb] = it.optInt("tile", 0) }
                        }
                    }
                    // 재질 변형(cobble 등)은 기본형으로 흡수한다(클라이언트는 변형 해시로 충분).
                }
            }
            val ext = json.optJSONObject("extension")
            if (ext != null) {
                for (key in ext.keys()) {
                    val id = key.toIntOrNull() ?: continue
                    val o = ext.optJSONObject(key) ?: continue
                    if (base[id] == 0) base[id] = o.optInt("base", 0)
                }
            }
            val wallTop = json.optJSONObject("wallTop")?.optInt("tile", 21) ?: 21
            return TileRules(base, variants, edge, wallTop)
        }
    }
}

/**
 * 지형 렌더러.
 *
 * 타일 32종(32×32)을 8가지 변환(회전 4 × 상하반전 2)으로 미리 만들어 두고,
 * 12×12 타일 묶음(384×384)을 **청크 비트맵**으로 한 번만 구워 캐시한다.
 * 프레임당 그리기는 청크 6~12장 drawBitmap 이다(타일 500장 개별 draw 금지).
 */
class TileSet(private val assets: AssetManager) {

    val tileSize = 32
    private val base = arrayOfNulls<Bitmap>(32)
    private val variants = Array(32) { arrayOfNulls<Bitmap>(8) }
    private var rules: TileRules? = null
    private val paint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }
    private val srcRect = Rect()
    private val dstRect = RectF()

    private val grounds = HashMap<Int, IntArray>()
    private val decors = HashMap<Int, IntArray>()

    private val chunks = object : LinkedHashMap<Long, Bitmap>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Bitmap>?): Boolean = size > 24
    }

    var loadedTiles = 0
        private set
    val missingTiles = ArrayList<String>()

    fun ground(mapId: Int): IntArray = grounds.getOrPut(mapId) { WorldMap.ground(mapId) }

    private fun decor(mapId: Int): IntArray = decors.getOrPut(mapId) { WorldMap.decor(mapId) }

    private fun ensureRules(): TileRules {
        rules?.let { return it }
        val loaded = try {
            val text = assets.open("art/meta/tile-map.json").use { it.readBytes().decodeToString() }
            TileRules.parse(JSONObject(text))
        } catch (_: Exception) {
            TileRules.parse(JSONObject("{}"))
        }
        rules = loaded
        return loaded
    }

    private fun baseTile(id: Int): Bitmap? {
        base[id]?.let { return it }
        val bmp = try {
            assets.open("art/tileset/tiles-%02d.png".format(id)).use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        }
        base[id] = bmp
        if (bmp != null) loadedTiles++ else missingTiles.add("tiles-$id")
        return bmp
    }

    /** 변환 8종(0 rot0, 1 rot90, 2 rot180, 3 rot270, 4 flip, 5 flip+rot90, 6 flip+rot180, 7 flip+rot270). */
    private fun variant(id: Int, transform: Int): Bitmap? {
        variants[id][transform]?.let { return it }
        val bmp = baseTile(id) ?: return null
        val m = Matrix()
        when (transform % 8) {
            0 -> {}
            1 -> m.postRotate(90f)
            2 -> m.postRotate(180f)
            3 -> m.postRotate(270f)
            4 -> m.postScale(1f, -1f)
            5 -> { m.postScale(1f, -1f); m.postRotate(90f) }
            6 -> { m.postScale(1f, -1f); m.postRotate(180f) }
            7 -> { m.postScale(1f, -1f); m.postRotate(270f) }
        }
        val out = try {
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, false)
        } catch (_: Exception) {
            bmp
        }
        variants[id][transform] = out
        return out
    }

    /** 8방향 32장·변환 8종을 미리 만든다(월드 진입 1회). */
    fun preload(): Pair<Int, Int> {
        var ok = 0
        for (id in 0 until 32) {
            if (baseTile(id) == null) continue
            ok++
            for (t in 0 until 8) variant(id, t)
        }
        return ok to 32
    }

    // ------------------------------------------------------------ 청크

    private fun chunk(mapId: Int, cx: Int, cy: Int): Bitmap? {
        val cw = WorldMap.W / CHUNK + if (WorldMap.W % CHUNK != 0) 1 else 0
        val ch = WorldMap.H / CHUNK + if (WorldMap.H % CHUNK != 0) 1 else 0
        val wx = ((cx % cw) + cw) % cw
        val wy = ((cy % ch) + ch) % ch
        val key = (mapId.toLong() shl 40) or (wy.toLong() shl 20) or wx.toLong()
        chunks[key]?.let { return it }

        val size = CHUNK * tileSize
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val g = ground(mapId)
        val d = decor(mapId)
        val rule = ensureRules()
        for (j in 0 until CHUNK) {
            for (i in 0 until CHUNK) {
                val tx = (wx * CHUNK + i) % WorldMap.W
                val ty = (wy * CHUNK + j) % WorldMap.H
                val terrain = g[ty * WorldMap.W + tx]
                val (id, transform) = rule.tileIdAt(terrain, tx, ty, g, WorldMap.W, WorldMap.H)
                val tileBmp = variant(id, transform)
                if (tileBmp != null) canvas.drawBitmap(tileBmp, (i * tileSize).toFloat(), (j * tileSize).toFloat(), paint)
            }
        }
        // 장식(나무·담장·성문)은 지면 위에 덧그린다.
        for (j in 0 until CHUNK) {
            for (i in 0 until CHUNK) {
                val tx = (wx * CHUNK + i) % WorldMap.W
                val ty = (wy * CHUNK + j) % WorldMap.H
                val dec = d[ty * WorldMap.W + tx]
                if (dec == 0) continue
                val decorBmp = baseTile(dec) ?: continue
                canvas.drawBitmap(decorBmp, (i * tileSize).toFloat(), (j * tileSize).toFloat(), paint)
            }
        }
        chunks[key] = bmp
        return bmp
    }

    /**
     * 화면에 보이는 지형만 그린다(컬링). 좌표는 [GameRenderer] 와 같은 식.
     */
    fun drawTerrain(
        canvas: Canvas,
        mapId: Int,
        camX: Float,
        camY: Float,
        tilePx: Int,
        screenW: Int,
        anchorY: Int,
        screenH: Int,
    ) {
        val spanPx = CHUNK * tileSize // 원본 청크 픽셀
        val chunkTiles = CHUNK.toFloat()
        // 화면 좌상단·우하단의 월드 타일 좌표
        val leftTile = camX - (screenW / 2f) / tilePx
        val rightTile = camX + (screenW / 2f) / tilePx
        val topTile = camY - anchorY.toFloat() / tilePx
        val bottomTile = camY + (screenH - anchorY).toFloat() / tilePx
        val cx0 = kotlin.math.floor(leftTile / chunkTiles).toInt() - 1
        val cx1 = kotlin.math.floor(rightTile / chunkTiles).toInt() + 1
        val cy0 = kotlin.math.floor(topTile / chunkTiles).toInt() - 1
        val cy1 = kotlin.math.floor(bottomTile / chunkTiles).toInt() + 1
        for (cy in cy0..cy1) {
            for (cx in cx0..cx1) {
                val bmp = chunk(mapId, cx, cy) ?: continue
                val worldLeft = cx * CHUNK - 0f
                val sx = screenW / 2f + (worldLeft - camX) * tilePx
                val sy = anchorY + (cy * CHUNK - camY) * tilePx
                val w = spanPx * tilePx / tileSize.toFloat()
                dstRect.set(sx, sy, sx + w, sy + w)
                srcRect.set(0, 0, bmp.width, bmp.height)
                canvas.drawBitmap(bmp, srcRect, dstRect, paint)
            }
        }
    }

    companion object {
        const val CHUNK = 12
    }
}
