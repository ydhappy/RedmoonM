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
        // 변형 타일로만 섞는다. 회전·반전은 타일의 조명 방향까지 뒤집어 **바둑판**으로 보이므로
        // 지면에는 쓰지 않는다(2026-12-09 v2). 방향성 경계 타일만 위에서 회전한다.
        val v = list[WorldMap.hash(x, y, 11) % list.size]
        return v to 0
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

    /** 오토타일 팩(2026-12-09 tiles-autotile-v1). 팩에 없는 지형만 아래 이전 타일셋을 Gonz는다. */
    val auto: AutoTile = AutoTile(assets).load()

    /** 서버 시드(256×192). 없으면 예전 지역 지도(48×36)로 폴백한다. */
    private val world: WorldData? = WorldData.load(assets)

    val worldWidth: Int get() = world?.width ?: WorldMap.W
    val worldHeight: Int get() = world?.height ?: WorldMap.H

    /** 대륙 격자를 쓰는가(구버전 서버 폴백이 아닌가). */
    val usingServerWorld: Boolean get() = world != null

    /** 타일 반복을 깨는 저주파 얼룩(짙은/밝은). 청크를 구울 때 1회 그린다. */
    private val mottleDark: Bitmap by lazy { mottle(0x000000, 30) }
    private val mottleLight: Bitmap by lazy { mottle(0xFFFFFF, 22) }
    private val softPaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
    }

    /** 중심이 alpha, 가장자리가 0 인 타원 얼룩(색은 검정/흰색). */
    private fun mottle(color: Int, alpha: Int): Bitmap {
        val size = 40
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = android.graphics.Color.red(color)
        val g = android.graphics.Color.green(color)
        val b = android.graphics.Color.blue(color)
        val p = Paint().apply {
            isAntiAlias = true
            shader = android.graphics.RadialGradient(
                size / 2f, size / 2f, size / 2f,
                intArrayOf(android.graphics.Color.argb(alpha, r, g, b), android.graphics.Color.argb(0, r, g, b)),
                floatArrayOf(0f, 1f), android.graphics.Shader.TileMode.CLAMP,
            )
        }
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), p)
        return bmp
    }

    private val chunks = object : LinkedHashMap<Long, Bitmap>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Bitmap>?): Boolean = size > 24
    }

    var loadedTiles = 0
        private set
    val missingTiles = ArrayList<String>()

    fun ground(mapId: Int): IntArray =
        grounds.getOrPut(mapId) { world?.grid ?: WorldMap.ground(mapId) }

    private fun decor(mapId: Int): IntArray = decors.getOrPut(mapId) {
        // 대륙 시드에는 장식 격자가 없으므로 지형에서 파생한다(나무·바위는 장식 레이어가 맡는다).
        if (world != null) IntArray(world.width * world.height) else WorldMap.decor(mapId)
    }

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
        val ww = worldWidth
        val wh = worldHeight
        val cw = ww / CHUNK + if (ww % CHUNK != 0) 1 else 0
        val ch = wh / CHUNK + if (wh % CHUNK != 0) 1 else 0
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
                val tx = (wx * CHUNK + i) % ww
                val ty = (wy * CHUNK + j) % wh
                val terrain = g[ty * ww + tx]
                val autoBmp = auto.tileAt(terrain, tx, ty, g, ww, wh)
                if (autoBmp != null) {
                    canvas.drawBitmap(autoBmp, (i * tileSize).toFloat(), (j * tileSize).toFloat(), paint)
                } else {
                    val (id, transform) = rule.tileIdAt(terrain, tx, ty, g, ww, wh)
                    val tileBmp = variant(id, transform)
                    if (tileBmp != null) canvas.drawBitmap(tileBmp, (i * tileSize).toFloat(), (j * tileSize).toFloat(), paint)
                }
                // 저주파 얼룩: 오토타일이 없는 지형(성벽·산 등)에서만 — 오토타일은 변형 4종으로 이미 충분하다.
                val mh = WorldMap.hash(tx, ty, 1201)
                if (autoBmp == null && mh % 100 < 76) {
                    val blob = if ((mh shr 3) and 1 == 0) mottleDark else mottleLight
                    val ox = ((mh ushr 4) % 24 - 12)
                    val oy = ((mh ushr 12) % 24 - 12)
                    val sxp = (i * tileSize + ox).toFloat()
                    val syp = (j * tileSize + oy).toFloat()
                    canvas.drawBitmap(blob, sxp, syp, softPaint)
                }
            }
        }
        // 장식(나무·담장·성문)은 지면 위에 덧그린다.
        for (j in 0 until CHUNK) {
            for (i in 0 until CHUNK) {
                val tx = (wx * CHUNK + i) % ww
                val ty = (wy * CHUNK + j) % wh
                val dec = d[ty * ww + tx]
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

    // ------------------------------------------------------------ 장식 오브젝트(타일 위 별도 레이어)

    /** (타일 id, 원본 crop, 지형별 밀도%). 나무·바위·꽃을 타일 격자와 무관한 위치에 흩뿌린다. */
    private class Decal(val tile: Int, val sx: Int, val sy: Int, val sw: Int, val sh: Int, val big: Boolean)

    private val tree = Decal(29, 0, 0, 32, 32, true)
    private val boulder = Decal(15, 6, 6, 16, 16, false)
    private val flowers = Decal(5, 6, 8, 18, 14, false)

    /**
     * 보이는 타일 범위에 장식을 그린다(프레임당 타일 500칸 해시 + 장식 30~60 draw).
     * 지형: 숲=나무 위주, 풀=꽃·바위, 길=바위, 유적=바위.
     */
    /** 화면 안 장식 배치(y-sort 대상). 프레임마다 재사용하는 리스트에 채운다. */
    fun collectDecor(
        mapId: Int,
        camX: Float,
        camY: Float,
        tilePx: Int,
        screenW: Int,
        anchorY: Int,
        screenH: Int,
        out: ArrayList<DecorItem>,
    ) {
        out.clear()
        if (auto.decor.isEmpty()) return
        val g = ground(mapId)
        val ww = worldWidth
        val wh = worldHeight
        val left = camX - (screenW / 2f) / tilePx - 2
        val right = camX + (screenW / 2f) / tilePx + 2
        val top = camY - anchorY.toFloat() / tilePx - 2
        val bottom = camY + (screenH - anchorY).toFloat() / tilePx + 2
        val tx0 = kotlin.math.floor(left).toInt().coerceAtLeast(0)
        val tx1 = kotlin.math.ceil(right).toInt().coerceAtMost(ww - 1)
        val ty0 = kotlin.math.floor(top).toInt().coerceAtLeast(0)
        val ty1 = kotlin.math.ceil(bottom).toInt().coerceAtMost(wh - 1)
        val scale = tilePx / tileSize.toFloat()
        for (ty in ty0..ty1) {
            for (tx in tx0..tx1) {
                val terrain = g[ty * ww + tx]
                val h = AutoTile.hash2(tx, ty, 21)
                val decor = pickDecor(terrain, h) ?: continue
                // 칸 안에서 살짝 흔들어 격자 정렬을 피한다(장식 발밑 좌표).
                val jx = ((AutoTile.hash2(tx, ty, 33) * 18f) - 9f) * scale
                val jy = ((AutoTile.hash2(tx, ty, 44) * 14f) - 7f) * scale
                val feetX = screenW / 2f + (tx - camX) * tilePx + tilePx / 2f + jx
                val feetY = anchorY + (ty - camY) * tilePx + tilePx / 2f + jy
                out.add(
                    DecorItem(
                        bmp = decor.bmp,
                        w = decor.w * scale,
                        h = decor.h * scale,
                        feetX = feetX,
                        feetY = feetY,
                    ),
                )
            }
        }
        out.sortBy { it.feetY }
    }

    private fun pickDecor(terrain: Int, h: Float): AutoTile.Decor? {
        fun named(vararg names: String): AutoTile.Decor? {
            val pool = auto.decor.filter { it.name in names }
            if (pool.isEmpty()) return null
            return pool[(h * pool.size).toInt().coerceIn(0, pool.size - 1)]
        }
        return when (terrain) {
            3 -> when {
                h < 0.34f -> named("tree_oak", "tree_pine", "tree_dead")
                h < 0.42f -> named("bush")
                h < 0.46f -> named("rock_small", "rock_medium")
                else -> null
            }
            2 -> when {
                h < 0.05f -> named("flower_patch")
                h < 0.08f -> named("bush")
                h < 0.095f -> named("rock_small")
                h < 0.10f -> named("signpost")
                else -> null
            }
            1 -> if (h < 0.04f) named("rock_small") else null
            4, 14 -> if (h < 0.02f) named("rock_small") else null
            9 -> when {
                h < 0.10f -> named("rock_medium", "rock_boulder")
                h < 0.13f -> named("bush")
                else -> null
            }
            else -> null
        }
    }

    /** 장식 하나(발밑 기준). */
    class DecorItem(
        val bmp: Bitmap,
        val w: Float,
        val h: Float,
        val feetX: Float,
        val feetY: Float,
    )

    fun drawDecor(
        canvas: Canvas,
        mapId: Int,
        camX: Float,
        camY: Float,
        tilePx: Int,
        screenW: Int,
        anchorY: Int,
        screenH: Int,
    ) {
        val g = ground(mapId)
        val scale = tilePx / tileSize.toFloat()
        val left = camX - (screenW / 2f) / tilePx - 1
        val right = camX + (screenW / 2f) / tilePx + 1
        val top = camY - anchorY.toFloat() / tilePx - 1
        val bottom = camY + (screenH - anchorY).toFloat() / tilePx + 1
        val ww = worldWidth
        val wh = worldHeight
        val tx0 = kotlin.math.floor(left).toInt().coerceAtLeast(0)
        val tx1 = kotlin.math.ceil(right).toInt().coerceAtMost(ww - 1)
        val ty0 = kotlin.math.floor(top).toInt().coerceAtLeast(0)
        val ty1 = kotlin.math.ceil(bottom).toInt().coerceAtMost(wh - 1)
        for (ty in ty0..ty1) {
            for (tx in tx0..tx1) {
                val terrain = g[ty * ww + tx]
                val h = WorldMap.hash(tx, ty, 911)
                val roll = h % 100
                val decal = when (terrain) {
                    WorldMap.FOREST -> if (roll < 55) tree else if (roll < 66) boulder else null
                    WorldMap.GRASS -> if (roll < 10) flowers else null
                    WorldMap.ROAD, WorldMap.RUINS, WorldMap.DUNGEON -> if (roll < 12) boulder else null
                    WorldMap.MOUNTAIN, WorldMap.CLIFF -> if (roll < 22) boulder else null
                    else -> null
                } ?: continue
                val src = baseTile(decal.tile) ?: continue
                val ox = ((h ushr 5) % 22 - 11) * scale
                val oy = ((h ushr 13) % 20 - 14) * scale
                val sx = screenW / 2f + (tx - camX) * tilePx + ox
                val sy = anchorY + (ty - camY) * tilePx + oy
                val k = if (decal.big) 1.5f else 1f
                if (decal.big) {
                    // 나무 밑동 그림자 — 숲 바닥과 같은 색이라 그림자가 없으면 나무가 묻힌다.
                    softPaint.alpha = 90
                    dstRect.set(sx - 6f * scale, sy + 2f * scale, sx + 34f * scale, sy + 20f * scale)
                    canvas.drawOval(dstRect, softPaint)
                    softPaint.alpha = 255
                    dstRect.set(sx - 8f * scale, sy - 22f * scale, sx + 40f * scale, sy + 26f * scale)
                } else {
                    dstRect.set(sx, sy, sx + decal.sw * scale, sy + decal.sh * scale)
                }
                srcRect.set(decal.sx, decal.sy, decal.sx + decal.sw, decal.sy + decal.sh)
                canvas.drawBitmap(src, srcRect, dstRect, paint)
            }
        }
    }

    companion object {
        const val CHUNK = 12
    }
}
