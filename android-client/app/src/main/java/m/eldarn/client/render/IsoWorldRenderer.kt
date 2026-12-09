package m.eldarn.client.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import m.eldarn.client.iso.CanopyFade
import m.eldarn.client.iso.IsoCamera
import m.eldarn.client.iso.IsoGrid
import m.eldarn.client.iso.RoofPanels
import m.eldarn.client.iso.Tech001Tables
import m.eldarn.client.iso.TerrainLight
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

    // ------------------------------------------------------------------ 톤 보정

    /** 지면 타일 색 필터 — (보정 인덱스 × 지터 단계) 조합만큼만 만든다. */
    private val gradeFilters = HashMap<Int, ColorMatrixColorFilter>(64)
    private val gradePaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }
    private val gain = FloatArray(3)

    /** 지면 타일 하나의 페인트(동일 규칙: [TerrainLight.groundGain]). */
    private fun gradePaintFor(tone: Int, u: Int, v: Int): Paint {
        val idx = TerrainLight.groundGradeIndex(tone, u, v)
        val step = TerrainLight.jitterStep(u, v)
        val key = idx * 16 + step
        var f = gradeFilters[key]
        if (f == null) {
            TerrainLight.groundGain(tone, u, v, gain)
            val m = ColorMatrix()
            m.set(floatArrayOf(
                gain[0], 0f, 0f, 0f, 0f,
                0f, gain[1], 0f, 0f, 0f,
                0f, 0f, gain[2], 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ))
            f = ColorMatrixColorFilter(m)
            gradeFilters[key] = f
        }
        gradePaint.colorFilter = f
        return gradePaint
    }

    /** 채도 배율 필터(장식 — 우물 물). */
    private val satFilters = HashMap<Float, ColorMatrixColorFilter>(4)

    private fun satPaint(sat: Float): ColorMatrixColorFilter {
        satFilters[sat]?.let { return it }
        val m = ColorMatrix()
        m.setSaturation(sat)
        val f = ColorMatrixColorFilter(m)
        satFilters[sat] = f
        return f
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
                val bmp = chunk(grid, w, h, cx, cy, scale, cam) ?: continue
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
    private fun chunk(grid: IntArray, w: Int, h: Int, cx: Int, cy: Int, scale: Float, cam: IsoCamera): Bitmap? {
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
                val inside = u in 0 until w && v in 0 until h
                val tile = if (inside) {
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
                // 지형 톤 보정 + 타일 지터(좌표 해시) — 골든 씬 렌더러와 같은 식.
                val tone = if (inside) TerrainLight.toneOf(grid[v * w + u]) else TerrainLight.TONE_FOREST
                val p = gradePaintFor(tone, u, v)
                if (TilePalette.mirrorAt(u, v)) {
                    // 다이아몬드는 세로축 대칭이라 반전해도 이음새가 뜨지 않는다(판석 대각선 띠 깨기).
                    // 정수 픽셀에 맞춰 그려야 반전 타일과 이웃 타일 사이에 1px 틈이 생기지 않는다.
                    val xi = dst.left.toInt()
                    val yi = dst.top.toInt()
                    val wi = kotlin.math.round(dst.width()).toInt()
                    val hi = kotlin.math.round(dst.height()).toInt()
                    val cs = c.save()
                    c.translate((xi + wi).toFloat(), yi.toFloat())
                    c.scale(-1f, 1f)
                    c.drawBitmap(b, null, RectF(0f, 0f, wi.toFloat(), hi.toFloat()), p)
                    c.restoreToCount(cs)
                } else {
                    c.drawBitmap(b, null, dst, p)
                }
                drawnTiles++
            }
        }
        // 512px 대면적 얼룩 + 틈새 빛 — 청크에 구워 두므로 프레임 비용이 없다.
        val originX = cam.cornerX(u0.toFloat(), v0.toFloat()) - CHUNK_PAD * IsoGrid.HALF_W * scale
        val originY = cam.cornerY(u0.toFloat(), v0.toFloat())
        drawToneOverlays(c, grid, w, h, u0, v0, scale, originX, originY, cam)
        chunks[key] = bmp
        return bmp
    }

    /**
     * 대면적 얼룩과 틈새 빛을 청크 캔버스에 굽는다.
     * 좌표·세기·반지름은 모두 [TerrainLight] 의 같은 규칙을 쓰고, 청크 원점만큼 이동해 그린다.
     */
    private fun drawToneOverlays(
        c: Canvas,
        grid: IntArray,
        w: Int,
        h: Int,
        u0: Int,
        v0: Int,
        scale: Float,
        originX: Float,
        originY: Float,
        cam: IsoCamera,
    ) {
        val u1 = u0 + CHUNK - 1
        val v1 = v0 + CHUNK - 1
        val blotch = TerrainLight.blotchRange(u0, u1, v0, v1)
        val rad = TerrainLight.BLOTCH_RADIUS_PX * scale
        for (bv in blotch[2]..blotch[3]) {
            for (bu in blotch[0]..blotch[1]) {
                val cu = (bu * TerrainLight.BLOTCH_CELL_U).toFloat()
                val cv = (bv * TerrainLight.BLOTCH_CELL_V).toFloat()
                val b = TerrainLight.blotch(cu, cv)
                if (kotlin.math.abs(b) < 0.12f) continue
                val x = cam.footX(cu, cv) - originX
                val y = cam.footY(cu, cv) - originY
                if (x < -2f * rad || x > CHUNK * 2f * IsoGrid.HALF_W * scale + 2f * rad) continue
                if (y < -2f * rad || y > CHUNK * 2f * IsoGrid.HALF_H * scale + 2f * rad) continue
                val tone = toneAt(grid, w, h, cu.toInt(), cv.toInt())
                val light = when (tone) {
                    TerrainLight.TONE_STONE -> 0xFFFFECC6.toInt()
                    else -> 0xFFD8E4A0.toInt()
                }
                if (b > 0f) softSpot(c, x, y, rad, light, TerrainLight.blotchLightAlpha(tone) * b) else
                    softSpot(c, x, y, rad, 0xFF1A1814.toInt(), TerrainLight.blotchDarkAlpha(tone) * -b)
            }
        }
        val dap = TerrainLight.dappleRange(u0, u1, v0, v1)
        val spots = ArrayList<FloatArray>(64)
        TerrainLight.dappleSpots(dap[0], dap[1], dap[2], dap[3], spots)
        for (sp in spots) {
            if (toneAt(grid, w, h, sp[0].toInt(), sp[1].toInt()) != TerrainLight.TONE_FOREST) continue
            val x = cam.footX(sp[0], sp[1]) - originX
            val y = cam.footY(sp[0], sp[1]) - originY
            softSpot(c, x, y, sp[2] * scale, 0xFFEEFABA.toInt(), 0.200f * sp[3])
        }
    }

    private fun toneAt(grid: IntArray, w: Int, h: Int, u: Int, v: Int): Int {
        if (u < 0 || v < 0 || u >= w || v >= h) return TerrainLight.TONE_FOREST
        return TerrainLight.toneOf(grid[v * w + u])
    }

    /** 부드러운 빛/그림자 한 점 — RadialGradient 한 번. */
    private fun softSpot(c: Canvas, cx: Float, cy: Float, r: Float, color: Int, alpha: Float) {
        if (alpha <= 0.004f || r <= 1f) return
        val a = (alpha * 255f).toInt().coerceIn(0, 255)
        val core = (color and 0x00FFFFFF) or (a shl 24)
        val edge = color and 0x00FFFFFF
        val p = softPaint
        p.shader = RadialGradient(cx, cy, r, core, edge, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p)
        p.shader = null
    }

    private val softPaint = Paint().apply {
        isAntiAlias = true
        isFilterBitmap = true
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
            if (s.roofDeck) {
                // 평면 지붕 판 — 골든 렌더러와 같은 [RoofPanels] 좌표식·같은 판 타일을 쓴다.
                drawRoofDeck(canvas, cam, s)
                continue
            }
            val frames = if (s.loopGroup >= 0) Tech001Tables.LOOP_FILES.getOrNull(s.loopGroup)?.size ?: 1 else 1
            val b = if (s.loopGroup >= 0) {
                val fps = Tech001Tables.LOOP_FPS.getOrNull(s.loopGroup) ?: 6f
                val frame = ((nowMs / 1000f * fps).toInt() % frames + frames) % frames
                bank.loop(s.loopGroup, frame)
            } else {
                tileBmp(s.tile)
            } ?: continue
            val scale = cam.scale * s.scale
            val ax = if (s.tile >= 0) Tech001Tables.TILE_AX[s.tile] else IsoGrid.ANCHOR_X
            val ay = if (s.tile >= 0) Tech001Tables.TILE_AY[s.tile] else IsoGrid.ANCHOR_Y
            val x = cam.footX(s.u.toFloat(), s.v.toFloat()) + s.du * IsoGrid.HALF_W * cam.scale - ax * scale
            val y = cam.footY(s.u.toFloat(), s.v.toFloat()) + s.dv * IsoGrid.HALF_H * cam.scale - ay * scale - s.z * cam.scale
            val left = x
            val top = y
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

    /**
     * 지붕 판면 — [WorldDecor.ROOF_LIFT] 위에 **평면 지붕 판 4종**을 발자국 한 칸씩 깐다.
     * 색·좌표·용마루·처마 규칙은 [RoofPanels] 하나만 본다(골든 씬 렌더러와 같은 표).
     */
    private fun drawRoofDeck(canvas: Canvas, cam: IsoCamera, sp: WorldDecor.Spot) {
        val kind = sp.roofKind
        val quad = RoofPanels.deckQuad(sp.u, sp.v, sp.wide, sp.deep, cam, roofQuad, sp.z)
        val base = RoofPanels.baseColor(kind)
        val cs = canvas.save()
        roofPath.reset()
        roofPath.moveTo(quad[0], quad[1])
        roofPath.lineTo(quad[2], quad[3])
        roofPath.lineTo(quad[4], quad[5])
        roofPath.lineTo(quad[6], quad[7])
        roofPath.close()
        roofPaint.color = Color.rgb(base[0], base[1], base[2])
        canvas.drawPath(roofPath, roofPaint)
        val panelTile = RoofPanels.panelTile(kind)
        val b = tileBmp(panelTile)
        if (b != null) {
            val ax = Tech001Tables.TILE_AX[panelTile]
            val ay = Tech001Tables.TILE_AY[panelTile]
            for (j in 0 until sp.deep) {
                for (i in 0 until sp.wide) {
                    val u = sp.u + i
                    val v = sp.v + j
                    val x = cam.footX(u.toFloat(), v.toFloat()) - ax * cam.scale
                    val y = cam.footY(u.toFloat(), v.toFloat()) - ay * cam.scale -
                        (sp.z + WorldDecor.ROOF_DY) * cam.scale
                    dst.set(x, y, x + b.width * cam.scale, y + b.height * cam.scale)
                    canvas.drawBitmap(b, null, dst, panelPaint(RoofPanels.panelGain(u, v)))
                }
            }
        }
        // 용마루 1px(뒤쪽 두 변) · 처마 1px(앞쪽 두 변)
        val ridge = RoofPanels.ridgeRgb(kind, rgbScratch)
        val rseg = RoofPanels.ridgeSegments(sp.u, sp.v, sp.wide, sp.deep, cam, segScratch, sp.z)
        roofPaint.color = Color.rgb(ridge[0], ridge[1], ridge[2])
        roofPaint.strokeWidth = 1f
        for (k in 0 until 2) {
            canvas.drawLine(rseg[k * 4], rseg[k * 4 + 1], rseg[k * 4 + 2], rseg[k * 4 + 3], roofPaint)
        }
        val eave = RoofPanels.eaveRgb(kind, rgbScratch)
        val eseg = RoofPanels.eaveSegments(sp.u, sp.v, sp.wide, sp.deep, cam, segScratch, sp.z)
        roofPaint.color = Color.rgb(eave[0], eave[1], eave[2])
        for (k in 0 until 2) {
            canvas.drawLine(eseg[k * 4], eseg[k * 4 + 1], eseg[k * 4 + 2], eseg[k * 4 + 3], roofPaint)
        }
        canvas.restoreToCount(cs)
    }

    private val roofQuad = FloatArray(8)
    private val segScratch = FloatArray(8)
    private val rgbScratch = IntArray(3)
    private val roofPath = Path()
    private val roofPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
        style = Paint.Style.FILL
    }

    /** 판 톤 지터 페인트(±3%) — 배율별로 캐시한다. */
    private val panelPaints = HashMap<Int, Paint>(8)

    private fun panelPaint(gain: Float): Paint {
        val key = kotlin.math.round(gain * 1000f).toInt()
        panelPaints[key]?.let { return it }
        val m = ColorMatrix()
        m.set(floatArrayOf(
            gain, 0f, 0f, 0f, 0f,
            0f, gain, 0f, 0f, 0f,
            0f, 0f, gain, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
        val p = Paint().apply {
            isAntiAlias = false
            isFilterBitmap = false
            isDither = false
            colorFilter = ColorMatrixColorFilter(m)
        }
        panelPaints[key] = p
        return p
    }

    private fun drawAnchored(canvas: Canvas, b: Bitmap, s: WorldDecor.Spot, cam: IsoCamera, alpha: Int, p: Paint) {
        val ss = cam.scale * s.scale
        val index = s.tile
        val ax = if (index >= 0) Tech001Tables.TILE_AX[index] else 32
        val ay = if (index >= 0) Tech001Tables.TILE_AY[index] else 16
        val x = cam.footX(s.u.toFloat(), s.v.toFloat()) + s.du * IsoGrid.HALF_W * cam.scale - ax * ss
        val y = cam.footY(s.u.toFloat(), s.v.toFloat()) + s.dv * IsoGrid.HALF_H * cam.scale - ay * ss - s.z * cam.scale
        dst.set(x, y, x + b.width * ss, y + b.height * ss)
        val used = paintFor(s, p)
        val oldAlpha = used.alpha
        used.alpha = alpha
        canvas.drawBitmap(b, null, dst, used)
        used.alpha = oldAlpha
    }

    /** 장식별 페인트 — 수관 색 단(하이라이트)·우물 물 저채도·벽 음영은 같은 규칙([TerrainLight]). */
    private fun paintFor(s: WorldDecor.Spot, p: Paint): Paint {
        if (p !== paint) return p
        if (s.sat < 0.999f) {
            satObj.colorFilter = satFilter(s.sat)
            return satObj
        }
        if (s.shade < 0.999f) return shadePaint(s.shade)
        if (s.variant >= 0 && s.tint in 0..2) return canopyPaint(s.tint)
        return p
    }

    /** 광원 반대편 면의 RGB 배율 페인트([WorldDecor.EAST_SHADE]) — 골든 렌더러의 graded() 와 같은 곱. */
    private val shadePaints = HashMap<Float, Paint>()

    private fun shadePaint(shade: Float): Paint {
        shadePaints[shade]?.let { return it }
        val m = ColorMatrix()
        m.set(floatArrayOf(
            shade, 0f, 0f, 0f, 0f,
            0f, shade, 0f, 0f, 0f,
            0f, 0f, shade, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
        val p = Paint().apply {
            isAntiAlias = false
            isFilterBitmap = false
            isDither = false
            colorFilter = ColorMatrixColorFilter(m)
        }
        shadePaints[shade] = p
        return p
    }

    private val satObj = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }

    private val satFilterCache = HashMap<Float, ColorMatrixColorFilter>(4)

    private fun satFilter(sat: Float): ColorMatrixColorFilter {
        satFilterCache[sat]?.let { return it }
        val m = ColorMatrix()
        m.setSaturation(sat)
        val f = ColorMatrixColorFilter(m)
        satFilterCache[sat] = f
        return f
    }

    private val canopyPaints = arrayOfNulls<Paint>(3)

    private fun canopyPaint(tint: Int): Paint {
        canopyPaints[tint]?.let { return it }
        val g = TerrainLight.CANOPY_GAIN[tint]
        val m = ColorMatrix()
        m.set(floatArrayOf(
            g[0], 0f, 0f, 0f, 0f,
            0f, g[1], 0f, 0f, 0f,
            0f, 0f, g[2], 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
        val p = Paint().apply {
            isAntiAlias = false
            isFilterBitmap = false
            isDither = false
            colorFilter = ColorMatrixColorFilter(m)
        }
        canopyPaints[tint] = p
        return p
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
