package m.eldarn.client.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import m.eldarn.client.iso.CanopyFade
import m.eldarn.client.iso.IsoCamera
import m.eldarn.client.iso.IsoGrid
import m.eldarn.client.iso.Tech001Tables
import m.eldarn.client.iso.TilePalette
import m.eldarn.client.iso.WorldDecor

/**
 * ③ 아이소메트릭 타일 세계 렌더러(64×32 다이아몬드).
 *
 * 지면은 8×8 타일 **청크 비트맵**으로 한 번 구워 캐시한다(화면당 청크 draw 16~24회).
 * 물은 정적 타일 위에 8프레임 루프를 덧그려 흐르게 한다.
 * 오브젝트는 [WorldDecor] 규칙으로 배치하고, 액터와 같은 발 y 로 정렬할 수 있게 목록으로 넘긴다.
 * 수관·지붕은 액터 뒤에 그리되 플레이어를 가리면 [CanopyFade] 로 알파를 낮춘다.
 */
class IsoWorldRenderer(private val bank: Tech001Bank) {

    private val paint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }
    private val glowPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    private val fade = CanopyFade()
    private val src = Rect()
    private val dst = RectF()

    /** 화면 안 장식(지면 무늬·오브젝트·수관). 프레임마다 재사용한다. */
    val decals = ArrayList<WorldDecor.Spot>(64)
    val objects = ArrayList<WorldDecor.Spot>(256)
    val canopy = ArrayList<WorldDecor.Spot>(96)
    val glows = ArrayList<WorldDecor.Spot>(32)

    private val scratch = ArrayList<WorldDecor.Spot>(8)

    /** 프레임당 장식 객체 재사용(할당 0). */
    private val spotPool = WorldDecor.SpotPool(2048)
    private var gridHash = 0
    private var gridRef: IntArray? = null

    private val chunks = object : LinkedHashMap<Long, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Bitmap>?): Boolean = size > CHUNK_CACHE
    }
    private var chunkScaleKey = -1

    var drawnTiles = 0
        private set
    var drawnSpots = 0
        private set
    var fadedCanopies = 0
        private set
    var missingTiles = 0
        private set

    /** 마지막 프레임의 수관 페이드 알파(검증·QA 용). */
    var lastCanopyAlpha = 1f
        private set

    private fun tileBmp(index: Int): Bitmap? {
        val b = bank.tile(index)
        if (b == null) missingTiles++
        return b
    }

    // ------------------------------------------------------------------ 지면

    fun drawGround(
        canvas: Canvas,
        grid: IntArray,
        w: Int,
        h: Int,
        cam: IsoCamera,
        nowMs: Long,
        screenW: Int,
        screenH: Int,
    ) {
        val scale = cam.scale
        val key = (scale * 100f).toInt()
        if (key != chunkScaleKey) {
            chunks.clear()
            chunkScaleKey = key
        }
        val r = cam.visibleRange(screenW, screenH)
        val u0 = r[0]
        val u1 = r[1]
        val v0 = r[2]
        val v1 = r[3]
        // 청크 범위
        val cx0 = Math.floorDiv(u0, CHUNK)
        val cx1 = Math.floorDiv(u1, CHUNK)
        val cy0 = Math.floorDiv(v0, CHUNK)
        val cy1 = Math.floorDiv(v1, CHUNK)
        drawnTiles = 0
        for (cy in cy0..cy1) {
            for (cx in cx0..cx1) {
                val bmp = chunk(grid, w, h, cx, cy, scale) ?: continue
                val cornerX = cam.cornerX((cx * CHUNK).toFloat(), (cy * CHUNK).toFloat())
                val cornerY = cam.cornerY((cx * CHUNK).toFloat(), (cy * CHUNK).toFloat())
                dst.set(cornerX - CHUNK_PAD * IsoGrid.HALF_W * scale, cornerY,
                    cornerX - CHUNK_PAD * IsoGrid.HALF_W * scale + bmp.width, cornerY + bmp.height)
                canvas.drawBitmap(bmp, null, dst, paint)
            }
        }
        // 물: 8프레임 루프를 덧그린다(물가 호안은 정적).
        val frame = TilePalette.waterFrame(nowMs)
        val water = bank.loop(WorldDecor.LOOP_WATER, frame)
        if (water != null) {
            for (v in v0..v1) {
                for (u in u0..u1) {
                    if (u < 0 || v < 0 || u >= w || v >= h) continue
                    if (!TilePalette.isWater(grid[v * w + u])) continue
                    val tile = TilePalette.tileIndexAt(u, v, grid, w, h)
                    if (TilePalette.isShore(tile)) continue
                    val x = cam.cornerX(u.toFloat(), v.toFloat())
                    val y = cam.cornerY(u.toFloat(), v.toFloat())
                    if (x > screenW || y > screenH || x + IsoGrid.TILE_W * scale < 0 || y + IsoGrid.TILE_H * scale < 0) continue
                    dst.set(x, y, x + IsoGrid.TILE_W * scale, y + IsoGrid.TILE_H * scale)
                    canvas.drawBitmap(water, null, dst, paint)
                    drawnTiles++
                }
            }
        }
    }

    /** 8×8 타일 청크를 굽는다(지면만). 물은 정적 기본 타일로 깔고 위에 루프를 덧그린다. */
    private fun chunk(grid: IntArray, w: Int, h: Int, cx: Int, cy: Int, scale: Float): Bitmap? {
        if (gridRef !== grid) {
            gridRef = grid
            gridHash = grid.contentHashCode()
        }
        val key = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL) or
            (gridHash.toLong() shl 8)
        chunks[key]?.let { return it }
        val width = CHUNK * 2 * IsoGrid.HALF_W
        val height = CHUNK * 2 * IsoGrid.HALF_H
        val bmp = Bitmap.createBitmap(
            (width * scale).toInt().coerceAtLeast(1),
            (height * scale).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        val c = Canvas(bmp)
        val u0 = cx * CHUNK
        val v0 = cy * CHUNK
        // 청크 좌상단(비트맵 원점)은 타일 (u0,v0) 다이아몬드의 왼쪽 끝이다.
        for (j in 0 until CHUNK) {
            for (i in 0 until CHUNK) {
                val u = u0 + i
                val v = v0 + j
                val tile = if (u in 0 until w && v in 0 until h) {
                    TilePalette.tileIndexAt(u, v, grid, w, h)
                } else {
                    Tech001Tables.MAT_GRASS[0]
                }
                val b = tileBmp(tile) ?: continue
                // 청크 내 좌표: x = (i-j+CHUNK-1)*32, y = (i+j)*16
                val px = (i - j + CHUNK - 1) * IsoGrid.HALF_W * scale
                val py = (i + j) * IsoGrid.HALF_H * scale
                val bmpScale = b.width / IsoGrid.TILE_W.toFloat()
                dst.set(px, py, px + IsoGrid.TILE_W * bmpScale * scale, py + IsoGrid.TILE_H * bmpScale * scale)
                c.drawBitmap(b, null, dst, paint)
                drawnTiles++
            }
        }
        chunks[key] = bmp
        return bmp
    }

    // ------------------------------------------------------------------ 오브젝트·수관 수집

    /**
     * 보이는 칸의 장식을 모아 세 목록(지면 무늬·오브젝트·수관)으로 나눈다.
     * 오브젝트·수관은 발 y 오름차순(뒤→앞)으로 정렬한다.
     */
    fun collect(
        grid: IntArray,
        w: Int,
        h: Int,
        cam: IsoCamera,
        screenW: Int,
        screenH: Int,
    ) {
        decals.clear()
        objects.clear()
        canopy.clear()
        glows.clear()
        spotPool.reset()
        val r = cam.visibleRange(screenW, screenH)
        for (v in r[2]..r[3]) {
            for (u in r[0]..r[1]) {
                if (u < 0 || v < 0 || u >= w || v >= h) continue
                scratch.clear()
                if (WorldDecor.collect(grid[v * w + u], u, v, grid, w, h, scratch, spotPool) == 0) continue
                for (s in scratch) {
                    when (s.layer) {
                        WorldDecor.DECAL -> decals.add(s)
                        WorldDecor.OBJECT -> objects.add(s)
                        WorldDecor.CANOPY -> {
                            if (s.loopGroup >= 0 && !s.glow) canopy.add(s) else if (s.glow) glows.add(s) else canopy.add(s)
                        }
                        WorldDecor.GLOW -> glows.add(s)
                    }
                }
            }
        }
        objects.sortBy { it.v * 1000f + it.u }
        canopy.sortBy { it.v * 1000f + it.u }
    }

    /** 지면 무늬(풀·꽃·잔해). 지면 직후, 액터 앞에 그린다. */
    fun drawDecals(canvas: Canvas, cam: IsoCamera) {
        for (s in decals) {
            val b = tileBmp(s.tile) ?: continue
            drawAnchored(canvas, b, s, cam, 255.0f.toInt(), paint)
        }
    }

    /** 오브젝트 하나. GameRenderer 가 액터와 발 y 로 정렬해 부른다. */
    fun drawSpot(canvas: Canvas, cam: IsoCamera, s: WorldDecor.Spot, alpha: Float = 1f, nowMs: Long = 0L) {
        if (s.loopGroup >= 0) {
            val frames = Tech001Tables.LOOP_FILES.getOrNull(s.loopGroup)?.size ?: return
            val fps = Tech001Tables.LOOP_FPS.getOrNull(s.loopGroup) ?: 6f
            val frame = ((nowMs / 1000f * fps).toInt() % frames + frames) % frames
            val b = bank.loop(s.loopGroup, frame) ?: return
            drawAnchored(canvas, b, s, cam, (255 * alpha).toInt().coerceIn(0, 255),
                if (s.glow) glowPaint else paint)
        } else {
            val b = tileBmp(s.tile) ?: return
            drawAnchored(canvas, b, s, cam, (255 * alpha).toInt().coerceIn(0, 255), paint)
        }
        drawnSpots++
    }

    /**
     * 수관·지붕 레이어. 플레이어 사각형을 넘겨받아 가리면 페이드한다.
     * @param player 화면 좌표 (left, top, right, feetY) — 없으면 null
     */
    fun drawCanopy(
        canvas: Canvas,
        cam: IsoCamera,
        nowMs: Long,
        playerLeft: Float,
        playerTop: Float,
        playerRight: Float,
        playerFeetY: Float,
    ) {
        fadedCanopies = 0
        lastCanopyAlpha = 1f
        for (s in canopy) {
            val frames = if (s.loopGroup >= 0) Tech001Tables.LOOP_FILES.getOrNull(s.loopGroup)?.size ?: 1 else 1
            val b = if (s.loopGroup >= 0) {
                val fps = Tech001Tables.LOOP_FPS.getOrNull(s.loopGroup) ?: 6f
                val frame = ((nowMs / 1000f * fps).toInt() % frames + frames) % frames
                bank.loop(s.loopGroup, frame)
            } else {
                tileBmp(s.tile)
            } ?: continue
            val scale = cam.scale
            val x = cam.footX(s.u.toFloat(), s.v.toFloat()) + s.du * IsoGrid.HALF_W * scale
            val y = cam.footY(s.u.toFloat(), s.v.toFloat()) + s.dv * IsoGrid.HALF_H * scale - s.z * scale
            val left = x - IsoGrid.ANCHOR_X * scale
            val top = y - IsoGrid.ANCHOR_Y * scale
            val right = left + b.width * scale
            val bottom = top + b.height * scale
            val occluding = CanopyFade.occludes(left, top, right, bottom, playerLeft, playerTop, playerRight, playerFeetY)
            val alpha = fade.update(s.key, occluding, 16f)
            if (alpha < 0.999f) fadedCanopies++
            lastCanopyAlpha = minOf(lastCanopyAlpha, alpha)
            drawAnchored(canvas, b, s, cam, (255 * alpha).toInt().coerceIn(0, 255), paint)
        }
        // 글로우는 수관 위에 가산 합성.
        for (s in glows) {
            drawSpot(canvas, cam, s, 1f, nowMs)
        }
    }

    private fun drawAnchored(canvas: Canvas, b: Bitmap, s: WorldDecor.Spot, cam: IsoCamera, alpha: Int, p: Paint) {
        val scale = cam.scale
        val index = s.tile
        val ax = if (index >= 0) Tech001Tables.TILE_AX[index] else 32
        val ay = if (index >= 0) Tech001Tables.TILE_AY[index] else 16
        val x = cam.footX(s.u.toFloat(), s.v.toFloat()) + s.du * IsoGrid.HALF_W * scale - ax * scale
        val y = cam.footY(s.u.toFloat(), s.v.toFloat()) + s.dv * IsoGrid.HALF_H * scale - ay * scale - s.z * scale
        dst.set(x, y, x + b.width * scale, y + b.height * scale)
        p.alpha = alpha
        canvas.drawBitmap(b, null, dst, p)
        p.alpha = 255
    }

    fun resetFade() = fade.clear()

    companion object {
        /** 청크 한 변의 타일 수. */
        const val CHUNK = 8

        /** 청크 비트맵 캐시 상한(장). 512×256 ARGB ≈ 0.5MB → 최대 8MB. */
        const val CHUNK_CACHE = 16

        /** 청크 비트맵 원점이 타일 다이아몬드 왼쪽으로 벗어난 정도(타일 반폭 단위). */
        const val CHUNK_PAD = CHUNK - 1
    }
}
