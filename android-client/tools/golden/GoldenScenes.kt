package m.eldarn.golden

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import m.eldarn.client.game.MoveSpeed
import m.eldarn.client.iso.CanopyFade
import m.eldarn.client.iso.DrawOrder
import m.eldarn.client.iso.FootprintFx
import m.eldarn.client.iso.IsoCamera
import m.eldarn.client.iso.IsoGrid
import m.eldarn.client.iso.RoofPanels
import m.eldarn.client.iso.Tech001Tables
import m.eldarn.client.iso.TerrainLight
import m.eldarn.client.iso.TilePalette
import m.eldarn.client.iso.WorldDecor
import m.eldarn.client.render.Direction8
import m.eldarn.client.render.EntityScale
import m.eldarn.client.render.Motion
import m.eldarn.client.render.MotionPlay
import m.eldarn.client.render.MotionState

/**
 * ART-TECH-001 ④ 클라이언트 통합 **골든 씬 렌더러**.
 *
 * 앱과 **같은 순수 Kotlin 코어**(IsoCamera · TilePalette · WorldDecor · MotionPlay · MotionState ·
 * FootprintFx · DrawOrder · EntityScale)로 1920×1080 풀프레임 3종을 그린다. 즉 이 그림은
 * 앱이 쓰는 좌표·배율·정렬·재생 규칙의 결과물이고, `art_gate_v2.py` 가 수치로 검수한다.
 *
 * 실행:
 *   java -cp golden.jar:kotlin-stdlib.jar m.eldarn.golden.GoldenScenesKt <assetsRoot> <outDir>
 */
object GoldenScenes {
    const val W = 1920
    const val H = 1080

    /** 지붕 타일 이음매 덮기 배율(1.5px 겹짐). */
    const val ROOF_SEAM_SCALE = 1.04f

    private lateinit var assets: File
    private val cache = HashMap<String, BufferedImage?>()

    class Actor(
        val kind: Int,          // 0 캐릭터 · 1 몬스터
        val index: Int,         // 직업 또는 몬스터(② 순서)
        val motion: Motion,
        val dir: Int,
        val elapsedMs: Long,
        val u: Float,
        val v: Float,
        val name: String,
    )

    class Scene(val name: String, val w: Int, val h: Int, val grid: IntArray, val camU: Float, val camV: Float)

    private fun img(path: String): BufferedImage? {
        if (cache.containsKey(path)) return cache[path]
        val f = File(assets, path)
        val b = if (f.exists()) ImageIO.read(f) else null
        cache[path] = b
        return b
    }

    private fun tileImg(index: Int): BufferedImage? =
        if (index < 0 || index >= Tech001Tables.TILE_COUNT) null else img(Tech001Tables.TILE_FILES[index])

    // ------------------------------------------------------------------ 톤 보정 이미지(캐시)

    /** 채널 배율을 곱한 사본. 잔디 6단·석조 보정이 같은 그림을 여러 번 쓰므로 캐시한다. */
    private fun graded(path: String, gain: FloatArray?): BufferedImage? {
        if (gain == null) return img(path)
        val key = "g|" + path + "|" + gain[0] + "," + gain[1] + "," + gain[2]
        if (cache.containsKey(key)) return cache[key]
        val src = img(path) ?: return null
        val out = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                val p = src.getRGB(x, y)
                val a = (p ushr 24) and 0xff
                if (a == 0) {
                    out.setRGB(x, y, 0)
                    continue
                }
                val r = (((p ushr 16) and 0xff) * gain[0]).toInt().coerceIn(0, 255)
                val gg = (((p ushr 8) and 0xff) * gain[1]).toInt().coerceIn(0, 255)
                val b = ((p and 0xff) * gain[2]).toInt().coerceIn(0, 255)
                out.setRGB(x, y, (a shl 24) or (r shl 16) or (gg shl 8) or b)
            }
        }
        cache[key] = out
        return out
    }

    /** 채도를 [sat] 배로 당긴 사본 — 우물 물(청록 원판)을 팔레트 안으로 넣는다. */
    private fun desaturated(path: String, sat: Float): BufferedImage? {
        if (sat >= 0.999f) return img(path)
        val key = "s|" + path + "|" + sat
        if (cache.containsKey(key)) return cache[key]
        val src = img(path) ?: return null
        val out = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                val p = src.getRGB(x, y)
                val a = (p ushr 24) and 0xff
                if (a == 0) {
                    out.setRGB(x, y, 0)
                    continue
                }
                val r = (p ushr 16) and 0xff
                val gg = (p ushr 8) and 0xff
                val b = p and 0xff
                val lum = 0.30f * r + 0.59f * gg + 0.11f * b
                val nr = (lum + (r - lum) * sat).toInt().coerceIn(0, 255)
                val ng = (lum + (gg - lum) * sat).toInt().coerceIn(0, 255)
                val nb = (lum + (b - lum) * sat).toInt().coerceIn(0, 255)
                out.setRGB(x, y, (a shl 24) or (nr shl 16) or (ng shl 8) or nb)
            }
        }
        cache[key] = out
        return out
    }

    /** 부드러운 빛/그림자 한 점 — 512px 얼룩과 틈새 빛을 이 반지름으로 겹쳐 그린다. */
    private fun softSpot(g: Graphics2D, cx: Float, cy: Float, r: Float, color: Color, alpha: Float) {
        if (alpha <= 0.004f || r <= 1f) return
        val a = (alpha * 255f).toInt().coerceIn(0, 255)
        val core = Color(color.red, color.green, color.blue, a)
        val edge = Color(color.red, color.green, color.blue, 0)
        val paint = java.awt.RadialGradientPaint(
            java.awt.geom.Point2D.Float(cx, cy), r,
            floatArrayOf(0f, 1f), arrayOf(core, edge),
        )
        val old = g.paint
        g.paint = paint
        g.fill(Ellipse2D.Float(cx - r, cy - r, r * 2f, r * 2f))
        g.paint = old
    }

    private fun newCanvas(): BufferedImage = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB)
        .also { canv ->
            val g = canv.createGraphics()
            // 캔버스 바탕은 **순수 마젠타** — 미피복 픽셀이 자산의 어두운 색과 우연히 같아
            // '검정 여백'으로 오탐되던 것을 없앤다(게이트 G2).
            g.color = Color(255, 0, 255)
            g.fillRect(0, 0, W, H)
            g.dispose()
        }

    private fun g2(img: BufferedImage): Graphics2D = img.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)
    }

    private fun smooth(img: BufferedImage): Graphics2D = img.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    }

    private fun blit(g: Graphics2D, src: BufferedImage, x: Float, y: Float, scale: Float, alpha: Float = 1f) {
        if (alpha <= 0.004f) return
        val w = src.width * scale
        val h = src.height * scale
        if (x + w < 0 || y + h < 0 || x > W || y > H) return
        val old = g.composite
        if (alpha < 0.999f) g.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, alpha)
        g.drawImage(src, x.toInt(), y.toInt(), w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1), null)
        g.composite = old
    }

    /** 수평 반전 그리기 — 지면 타일의 대각선 결 반복을 깨는 데만 쓴다. */
    private fun blitMirrored(g: Graphics2D, src: BufferedImage, x: Float, y: Float, scale: Float) {
        val w = (src.width * scale).toInt().coerceAtLeast(1)
        val h = (src.height * scale).toInt().coerceAtLeast(1)
        if (x + w < 0 || y + h < 0 || x > W || y > H) return
        // 픽셀 정수 좌표로 맞춰 그린다 — 소수점을 그대로 쓰면 반전 타일이 1px 밀려 이음매가 벌어진다.
        val xi = x.toInt()
        val yi = y.toInt()
        val old = g.transform
        g.translate(xi.toDouble() + w, yi.toDouble())
        g.scale(-1.0, 1.0)
        g.drawImage(src, 0, 0, w, h, null)
        g.transform = old
    }

    // ------------------------------------------------------------------ 지면

    private fun drawGround(g: Graphics2D, s: Scene, cam: IsoCamera, report: MutableMap<String, Any>) {
        val r = cam.visibleRange(W, H)
        val order = ArrayList<Int>(4096)
        for (v in r[2]..r[3]) for (u in r[0]..r[1]) order.add((u + v + 2000) * 10000 + (u + 2000))
        order.sort()
        var tiles = 0
        for (key in order) {
            val q = key / 10000 - 2000
            val u2 = key % 10000 - 2000
            val v2 = q - u2
            val index = TilePalette.tileIndexAt(u2, v2, s.grid, s.w, s.h)
            // 지형 톤에 따른 타일 색 보정(잔디 6단 · 석조 채도 · 기타 중립) — 앱 렌더러와 같은 표.
            val terrain = if (u2 in 0 until s.w && v2 in 0 until s.h) s.grid[v2 * s.w + u2] else -1
            val tone = if (terrain < 0) TerrainLight.TONE_FOREST else TerrainLight.toneOf(terrain)
            val b = graded(Tech001Tables.TILE_FILES.getOrNull(index) ?: "", groundGain(tone, u2, v2))
                ?: continue
            val x = cam.cornerX(u2.toFloat(), v2.toFloat())
            val y = cam.cornerY(u2.toFloat(), v2.toFloat())
            if (TilePalette.mirrorAt(u2, v2)) blitMirrored(g, b, x, y, cam.scale) else blit(g, b, x, y, cam.scale)
            tiles++
        }
        // 물: 8프레임 루프 첫 프레임을 덧그린다.
        val water = img(Tech001Tables.LOOP_FILES[WorldDecor.LOOP_WATER][0])
        if (water != null) {
            for (v in r[2]..r[3]) {
                for (u in r[0]..r[1]) {
                    if (u < 0 || v < 0 || u >= s.w || v >= s.h) continue
                    if (!TilePalette.isWater(s.grid[v * s.w + u])) continue
                    val t = TilePalette.tileIndexAt(u, v, s.grid, s.w, s.h)
                    if (TilePalette.isShore(t)) continue
                    blit(g, water, cam.cornerX(u.toFloat(), v.toFloat()), cam.cornerY(u.toFloat(), v.toFloat()), cam.scale)
                }
            }
        }
        report["groundTiles"] = tiles
    }

    /** 지형 톤 → 타일 채널 배율. 잔디는 좌표 해시로 6단을 고른다. */
    private val gainScratch = FloatArray(3)

    private fun groundGain(tone: Int, u: Int, v: Int): FloatArray {
        // 톤 보정 × 타일 지터 — 앱 렌더러와 같은 순수 Kotlin 식([TerrainLight.groundGain]).
        return TerrainLight.groundGain(tone, u, v, gainScratch)
    }

    private fun toneAt(s: Scene, u: Int, v: Int): Int {
        if (u < 0 || v < 0 || u >= s.w || v >= s.h) return TerrainLight.TONE_FOREST
        return TerrainLight.toneOf(s.grid[v * s.w + u])
    }

    /**
     * **512px 대면적 명도·색 얼룩** — 판석의 대각선 반복 띠와 평평한 잔디를 깨다.
     * 얼룩 격자는 타일 u 16칸 · v 32칸(= 512px)이고, 톤에 따라 볕 색이 다르다.
     */
    private fun drawBlotch(g: Graphics2D, s: Scene, cam: IsoCamera, report: MutableMap<String, Any>) {
        val r = cam.visibleRange(W, H)
        val range = TerrainLight.blotchRange(r[0], r[1], r[2], r[3])
        val warm = Color(255, 236, 198)
        val leaf = Color(216, 228, 160)
        val rad = TerrainLight.BLOTCH_RADIUS_PX
        var drawn = 0
        for (bv in range[2]..range[3]) {
            for (bu in range[0]..range[1]) {
                val cu = (bu * TerrainLight.BLOTCH_CELL_U).toFloat()
                val cv = (bv * TerrainLight.BLOTCH_CELL_V).toFloat()
                val b = TerrainLight.blotch(cu, cv)
                if (kotlin.math.abs(b) < 0.12f) continue
                val x = cam.footX(cu, cv)
                val y = cam.footY(cu, cv)
                if (x < -2f * rad || x > W + 2f * rad || y < -2f * rad || y > H + 2f * rad) continue
                val tone = toneAt(s, cu.toInt(), cv.toInt())
                if (b > 0f) {
                    val color = if (tone == TerrainLight.TONE_STONE) warm else leaf
                    softSpot(g, x, y, rad, color, TerrainLight.blotchLightAlpha(tone) * b)
                } else {
                    softSpot(g, x, y, rad, Color(26, 24, 20), TerrainLight.blotchDarkAlpha(tone) * -b)
                }
                drawn++
            }
        }
        report["blotches"] = drawn
    }

    /**
     * **틈새 빛(dappled light)** — 수관 틈으로 떨어지는 볕. 숲 장면 명도를 균일하게 올리지 않고
     * 이것으로 올린다(육안 검수 1번). 잔디·숲 칸 위에만 떨어뜨린다.
     */
    private fun drawDapple(g: Graphics2D, s: Scene, cam: IsoCamera, report: MutableMap<String, Any>) {
        val r = cam.visibleRange(W, H)
        val range = TerrainLight.dappleRange(r[0], r[1], r[2], r[3])
        val spots = ArrayList<FloatArray>(128)
        TerrainLight.dappleSpots(range[0], range[1], range[2], range[3], spots)
        val light = Color(238, 250, 186)
        var drawn = 0
        for (sp in spots) {
            val tone = toneAt(s, sp[0].toInt(), sp[1].toInt())
            if (tone != TerrainLight.TONE_FOREST) continue
            softSpot(g, cam.footX(sp[0], sp[1]), cam.footY(sp[0], sp[1]), sp[2], light, 0.200f * sp[3])
            drawn++
        }
        report["dapples"] = drawn
    }

    /** 지붕 타일 평균색(캐시) — 지붕면을 메우는 덩어리 색으로 쓴다. */    private fun averageColor(path: String): Color {
        val key = "avg|" + path
        val hit = cache[key] as BufferedImage?
        if (hit != null) return avgCache[path] ?: Color(52, 41, 33)
        val src = img(path) ?: return Color(52, 41, 33)
        var r = 0L
        var g0 = 0L
        var b = 0L
        var n = 0L
        for (y in 0 until src.height) {
            for (x in 0 until src.width) {
                val p = src.getRGB(x, y)
                if (((p ushr 24) and 0xff) < 200) continue
                r += (p ushr 16) and 0xff
                g0 += (p ushr 8) and 0xff
                b += p and 0xff
                n++
            }
        }
        if (n == 0L) return Color(52, 41, 33)
        val c = Color((r / n).toInt(), (g0 / n).toInt(), (b / n).toInt())
        avgCache[path] = c
        return c
    }

    private val avgCache = HashMap<String, Color>()

    /**
     * 건물 **바닥 그림자** — 발자국을 좌하단(−14px, +8px)으로 밀어 지면에 깐다(육안 검수 4번).
     *
     * 지붕은 여기서 그리지 않는다. 지붕은 [WorldDecor.building] 이 만든 판면 Spot(로프 데크)이고,
     * 벽(오브젝트) 뒤에 오는 수관 패스에서 [drawRoofDeck] 이 **평면 지붕 판 4종**으로 깐다.
     */
    private fun drawBuildingShadows(
        g: Graphics2D,
        shadows: List<WorldDecor.Shadow>,
        extra: List<WorldDecor.Spot>,
        cam: IsoCamera,
        report: MutableMap<String, Any>,
    ) {
        if (shadows.isEmpty()) return
        val poly = FloatArray(8)
        val xs = IntArray(4)
        val ys = IntArray(4)
        val ox = cam.footX(0f, 0f)
        val oy = cam.footY(0f, 0f)
        val old = g.color
        for ((i, sh) in shadows.withIndex()) {
            if (i == 0) {
                WorldDecor.buildingFootPolygon(sh.u0, sh.v0, sh.wide, sh.deep, poly)
                var fx0 = Int.MAX_VALUE
                var fy0 = Int.MAX_VALUE
                var fx1 = Int.MIN_VALUE
                var fy1 = Int.MIN_VALUE
                for (k in 0 until 4) {
                    val px = (ox + poly[k * 2] * cam.scale).toInt()
                    val py = (oy + poly[k * 2 + 1] * cam.scale).toInt()
                    fx0 = minOf(fx0, px); fy0 = minOf(fy0, py)
                    fx1 = maxOf(fx1, px); fy1 = maxOf(fy1, py)
                }
                report["buildingFootRect"] = listOf(fx0, fy0, fx1, fy1)
                report["buildingFootQuad"] = (0 until 4).flatMap {
                    listOf((ox + poly[it * 2] * cam.scale).toInt(), (oy + poly[it * 2 + 1] * cam.scale).toInt())
                }
            }
            WorldDecor.buildingShadowPolygon(sh.u0, sh.v0, sh.wide, sh.deep, poly)
            for (k in 0 until 4) {
                xs[k] = (ox + poly[k * 2] * cam.scale).toInt()
                ys[k] = (oy + poly[k * 2 + 1] * cam.scale).toInt()
            }
            // 부드러운 테: 조금 키운 마름모를 옅게 한 번 더.
            val cx = xs.average().toFloat()
            val cy = ys.average().toFloat()
            val bx = IntArray(4) { (cx + (xs[it] - cx) * 1.07f).toInt() }
            val by = IntArray(4) { (cy + (ys[it] - cy) * 1.07f).toInt() }
            g.color = Color(22, 20, 16, 26)
            g.fillPolygon(bx, by, 4)
            g.color = Color(22, 20, 16, 92)
            g.fillPolygon(xs, ys, 4)
            if (i == 0) {
                var x0 = Int.MAX_VALUE
                var y0 = Int.MAX_VALUE
                var x1 = Int.MIN_VALUE
                var y1 = Int.MIN_VALUE
                for (k in 0 until 4) {
                    x0 = minOf(x0, xs[k])
                    y0 = minOf(y0, ys[k])
                    x1 = maxOf(x1, xs[k])
                    y1 = maxOf(y1, ys[k])
                }
                report["buildingShadowDx"] = WorldDecor.SHADOW_DX.toDouble()
                report["buildingShadowDy"] = WorldDecor.SHADOW_DY.toDouble()
                report["buildingShadowRect"] = listOf(x0, y0, x1, y1)
                report["buildingShadowQuad"] = (0 until 4).flatMap {
                    listOf((ox + poly[it * 2] * cam.scale).toInt(), (oy + poly[it * 2 + 1] * cam.scale).toInt())
                }
            }
        }
        g.color = old
    }

    /**
     * **지붕 판면** — [WorldDecor.ROOF_LIFT] 높이에 평면 지붕 판을 발자국 한 칸씩 깐다.
     *
     * 1) 바탕면(밑칠) — 판 사이 1px 틈으로 아래가 비치지 않게 판 평균색으로 채운다.
     * 2) 판 — 64×64 판 4종(널판·기와·짚·석판)을 (u,v) 격자마다. 판마다 ±5.5% 톤 지터(이웃 판 구분).
     * 3) 용마루 — 뒤쪽 두 변 **1px 만** 밝게([RoofPanels.RIDGE_GAIN]).
     * 4) 처마 — 앞쪽 두 변 1px, 이전(0.62)보다 0.04 어두운 [RoofPanels.EAVE_SHADE].
     */
    private fun drawRoofDeck(g: Graphics2D, cam: IsoCamera, sp: WorldDecor.Spot, report: MutableMap<String, Any>) {
        val kind = sp.roofKind
        val base = RoofPanels.baseColor(kind)
        val quad = RoofPanels.deckQuad(sp.u, sp.v, sp.wide, sp.deep, cam, FloatArray(8), sp.z)
        val xs = IntArray(4)
        val ys = IntArray(4)
        for (k in 0 until 4) {
            xs[k] = quad[k * 2].toInt()
            ys[k] = quad[k * 2 + 1].toInt()
        }
        // 1) 바탕면
        g.color = Color(base[0], base[1], base[2])
        g.fillPolygon(xs, ys, 4)
        // 2) 판 — 뒤(북) → 앞(남), 서 → 동
        val panelTile = RoofPanels.panelTile(kind)
        val path = Tech001Tables.TILE_FILES.getOrNull(panelTile) ?: ""
        val gain = FloatArray(3)
        for (j in 0 until sp.deep) {
            for (i in 0 until sp.wide) {
                val u = sp.u + i
                val v = sp.v + j
                val pg = RoofPanels.panelGain(u, v)
                gain[0] = pg; gain[1] = pg; gain[2] = pg
                val b = graded(path, gain) ?: continue
                val px = cam.footX(u.toFloat(), v.toFloat()) - Tech001Tables.TILE_AX[panelTile] * cam.scale
                val py = cam.footY(u.toFloat(), v.toFloat()) - Tech001Tables.TILE_AY[panelTile] * cam.scale -
                    sp.z * cam.scale + WorldDecor.ROOF_DY * cam.scale
                blit(g, b, px, py, cam.scale)
            }
        }
        // 3) 용마루 1px — 뒤쪽 두 변
        val ridge = RoofPanels.ridgeRgb(kind, IntArray(3))
        val rseg = RoofPanels.ridgeSegments(sp.u, sp.v, sp.wide, sp.deep, cam, FloatArray(8), sp.z)
        g.color = Color(ridge[0], ridge[1], ridge[2])
        g.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER)
        for (k in 0 until 2) {
            g.drawLine(
                rseg[k * 4].toInt(), rseg[k * 4 + 1].toInt(),
                rseg[k * 4 + 2].toInt(), rseg[k * 4 + 3].toInt(),
            )
        }
        // 4) 처마 1px — 앞쪽 두 변
        val eave = RoofPanels.eaveRgb(kind, IntArray(3))
        val eseg = RoofPanels.eaveSegments(sp.u, sp.v, sp.wide, sp.deep, cam, FloatArray(8), sp.z)
        g.color = Color(eave[0], eave[1], eave[2])
        for (k in 0 until 2) {
            g.drawLine(
                eseg[k * 4].toInt(), eseg[k * 4 + 1].toInt(),
                eseg[k * 4 + 2].toInt(), eseg[k * 4 + 3].toInt(),
            )
        }
        if (!report.containsKey("roofQuad")) {
            report["roofQuad"] = (0 until 4).flatMap { listOf(xs[it], ys[it]) }
            report["roofKind"] = RoofPanels.kindName(kind)
            report["roofPanel"] = panelTile
            report["roofPanels"] = sp.wide * sp.deep
            // 오른쪽(남동) 면 음영 배율 — 지붕 아래 측면이 벽으로 채워진 뒤의 톤 균형 근거.
            report["eastShade"] = WorldDecor.EAST_SHADE.toDouble()
            report["ridgeRgb"] = ridge.toList()
            report["eaveRgb"] = eave.toList()
            // 벽면(남서·남동) — 게이트가 벽 p50·p90 을 재는 사각형(지붕 아래 70px)
            report["wallQuads"] = listOf(wallQuad(sp.u, sp.v, sp.wide, sp.deep, cam, sp.z, sw = true),
                wallQuad(sp.u, sp.v, sp.wide, sp.deep, cam, sp.z, sw = false))
        }
    }

    /** 건물 앞면 벽 사각형 — 남서면(u0,v1 선) · 남동면(u1 선). 높이는 지붕 아래까지. */
    private fun wallQuad(
        u0: Int, v0: Int, wide: Int, deep: Int, cam: IsoCamera, roofZ: Float, sw: Boolean,
    ): List<Int> {
        val zTop = roofZ - 1f
        fun pt(u: Float, v: Float, z: Float): List<Int> = listOf(
            cam.footX(u, v).toInt(),
            (cam.footY(u, v) - IsoGrid.HALF_H - z).toInt(),
        )
        return if (sw) {
            val a = pt(u0.toFloat(), (v0 + deep).toFloat(), 0f)
            val b = pt((u0 + wide).toFloat(), (v0 + deep).toFloat(), 0f)
            val c = pt((u0 + wide).toFloat(), (v0 + deep).toFloat(), zTop)
            val d = pt(u0.toFloat(), (v0 + deep).toFloat(), zTop)
            a + b + c + d
        } else {
            val a = pt((u0 + wide).toFloat(), v0.toFloat(), 0f)
            val b = pt((u0 + wide).toFloat(), (v0 + deep).toFloat(), 0f)
            val c = pt((u0 + wide).toFloat(), (v0 + deep).toFloat(), zTop)
            val d = pt((u0 + wide).toFloat(), v0.toFloat(), zTop)
            a + b + c + d
        }
    }

    // ------------------------------------------------------------------ 장식

    private fun collectSpots(
        s: Scene,
        cam: IsoCamera,
        extra: List<WorldDecor.Spot>,
        shadows: List<WorldDecor.Shadow> = emptyList(),
    ): List<WorldDecor.Spot> {
        val r = cam.visibleRange(W, H)
        val out = ArrayList<WorldDecor.Spot>(1024)
        val scratch = ArrayList<WorldDecor.Spot>(8)
        for (v in r[2]..r[3]) {
            for (u in r[0]..r[1]) {
                if (u < 0 || v < 0 || u >= s.w || v >= s.h) continue
                scratch.clear()
                WorldDecor.collect(s.grid[v * s.w + u], u, v, s.grid, s.w, s.h, scratch)
                out.addAll(scratch)
            }
        }
        // 건물 발자국 안의 지면 장식은 지붕·벽에 가려 어중간하게 비친다(뒤에 놓인 천막 끝이
        // 지붕 위로 삐져나오는 등) — 건물이 앉은 칸의 장식은 배치하지 않는다.
        if (shadows.isNotEmpty()) {
            out.removeAll { sp ->
                shadows.any { sh ->
                    sp.u >= sh.u0 && sp.u < sh.u0 + sh.wide && sp.v >= sh.v0 && sp.v < sh.v0 + sh.deep
                }
            }
        }
        out.addAll(extra)
        return out
    }

    private fun drawDecals(g: Graphics2D, spots: List<WorldDecor.Spot>, cam: IsoCamera) {
        for (sp in spots) {
            if (sp.layer != WorldDecor.DECAL) continue
            val b = tileImg(sp.tile) ?: continue
            drawAnchored(g, b, sp, cam)
        }
    }

    private fun drawAnchored(g: Graphics2D, src: BufferedImage, sp: WorldDecor.Spot, cam: IsoCamera, alpha: Float = 1f) {
        val ss = cam.scale * sp.scale
        val ax = if (sp.tile >= 0) Tech001Tables.TILE_AX[sp.tile] else IsoGrid.ANCHOR_X
        val ay = if (sp.tile >= 0) Tech001Tables.TILE_AY[sp.tile] else IsoGrid.ANCHOR_Y
        val x = cam.footX(sp.u + sp.du, sp.v + sp.dv) - ax * ss
        val y = cam.footY(sp.u + sp.du, sp.v + sp.dv) - ay * ss - sp.z * cam.scale
        blit(g, src, x, y, ss, alpha)
    }

    /** 오브젝트 하나 — 채도 보정(우물 물)·광원 반대편 음영([WorldDecor.Spot.shade])을 적용해 그린다. */
    private fun drawObject(g: Graphics2D, sp: WorldDecor.Spot, cam: IsoCamera) {
        val path = Tech001Tables.TILE_FILES.getOrNull(sp.tile) ?: return
        val src = when {
            sp.sat < 0.999f -> desaturated(path, sp.sat)
            sp.shade < 0.999f -> graded(path, floatArrayOf(sp.shade, sp.shade, sp.shade))
            else -> img(path)
        }
        if (src != null) drawAnchored(g, src, sp, cam)
    }

    private fun spotKey(sp: WorldDecor.Spot): Int = (sp.u + sp.v + 2000) * 10000 + (sp.u + 2000)

    // ------------------------------------------------------------------ 액터

    private fun drawChar(
        g: Graphics2D, cam: IsoCamera, a: Actor, report: MutableMap<String, Any>, nameY: Boolean = true,
        trailFront: Boolean? = null,
    ) {
        val cls = a.index.coerceIn(0, 3)
        val motionIndex = a.motion.ordinal
        val frame = MotionPlay.frameIndex(a.motion, a.elapsedMs)
        val r = Tech001Tables.charFrame(cls, motionIndex, a.dir, frame)
        val page = img(Tech001Tables.CHAR_PAGES[cls][r[0]]) ?: return
        val k = EntityScale.charScale(cls) * cam.scale
        val feetX = cam.footX(a.u, a.v)
        val feetY = cam.footY(a.u, a.v)
        val w = Tech001Tables.CHAR_CANVAS_W * k
        val h = Tech001Tables.CHAR_CANVAS_H * k
        val sub = page.getSubimage(r[1], r[2], Tech001Tables.CHAR_CANVAS_W, Tech001Tables.CHAR_CANVAS_H)

        // 접지 그림자(분리 레이어)
        val shadowPage = img(Tech001Tables.CHAR_SHADOWS[cls])
        if (shadowPage != null) {
            val s = Tech001Tables.charShadow(motionIndex, a.dir, frame)
            val sh = shadowPage.getSubimage(s[0], s[1], Tech001Tables.CHAR_SHADOW_W, Tech001Tables.CHAR_SHADOW_H)
            val sx = feetX - Tech001Tables.CHAR_SHADOW_PIVOT_X * k
            val sy = feetY - Tech001Tables.CHAR_SHADOW_PIVOT_Y * k
            blit(g, sh, sx, sy, k, 0.59f)
        }

        val rad = a.dir * 45f * (Math.PI.toFloat() / 180f)
        if (a.motion == Motion.ATTACK && (trailFront ?: DrawOrder.weaponInFront(cls, a.motion, a.dir)) == false) {
            drawTrail(g, feetX, feetY, h, rad, a.elapsedMs, cam)
        }
        blit(g, sub, feetX - w / 2f, feetY - Tech001Tables.CHAR_PIVOT_Y * k, k)
        if (a.motion == Motion.ATTACK && (trailFront ?: DrawOrder.weaponInFront(cls, a.motion, a.dir)) == true) {
            drawTrail(g, feetX, feetY, h, rad, a.elapsedMs, cam)
        }

        val prev = report["charHeightPx"]
        val bodyPx = Tech001Tables.CHAR_BODY_H[cls] * k
        if (prev == null || (prev as Double) < bodyPx) report["charHeightPx"] = bodyPx.toDouble()
        report["charFeetY"] = feetY.toDouble()
    }

    private fun drawTrail(g: Graphics2D, feetX: Float, feetY: Float, drawH: Float, rad: Float, elapsed: Long, cam: IsoCamera) {
        val t = (elapsed.toFloat() / MotionState.ATTACK_MS).coerceIn(0f, 1f)
        if (t <= 0.18f || t >= 0.92f) return
        val fade = if (t < 0.5f) (t - 0.18f) / 0.32f else (0.92f - t) / 0.42f
        val cx = feetX + Math.sin(rad.toDouble()).toFloat() * drawH * 0.20f
        val cy = feetY - drawH * 0.52f + Math.cos(rad.toDouble()).toFloat() * drawH * 0.10f
        val rr = drawH * 0.30f
        val deg = Math.toDegrees(rad.toDouble()).toFloat()
        g.color = Color(255, 236, 170, (140 * fade.coerceIn(0f, 1f)).toInt())
        g.stroke = BasicStroke(3f * cam.scale * (0.7f + 0.3f * fade), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(java.awt.geom.Arc2D.Float(cx - rr, cy - rr, rr * 2, rr * 2, -deg - 105f, 165f, java.awt.geom.Arc2D.OPEN))
    }

    private fun drawMonster(g: Graphics2D, cam: IsoCamera, a: Actor, pose: Int, frame: Int, report: MutableMap<String, Any>) {
        val b = img(Tech001Tables.monsterFrame(a.index, a.dir, pose, frame)) ?: return
        val targetH = Tech001Monsters.displayHeight(a.index).toFloat()
        val k = EntityScale.monsterScale(a.index, targetH) * cam.scale
        val feetX = cam.footX(a.u, a.v)
        val feetY = cam.footY(a.u, a.v)
        val sh = img(Tech001Tables.monsterShadow(a.index, a.dir, pose, frame))
        if (sh != null) {
            val w = sh.width * k
            val h = sh.height * k
            blit(g, sh, feetX - w / 2f, feetY - 2f * k, k, 0.59f)
        }
        val w = b.width * k
        val h = b.height * k
        blit(g, b, feetX - w / 2f, feetY - Tech001Tables.MON_PIVOT_Y[a.index] * k, k)
        val bodyPx = Tech001Tables.MON_BODY_H[a.index] * k
        report["monsterHeightPx_${Tech001Tables.MON_KEYS[a.index]}"] = bodyPx.toDouble()
        report["monsterFeetY"] = feetY.toDouble()
    }

    // ------------------------------------------------------------------ 장면 정의

    private fun sceneGrid(w: Int, h: Int, fill: Int): IntArray = IntArray(w * h) { fill }

    private fun circle(grid: IntArray, w: Int, h: Int, cu: Float, cv: Float, ru: Float, rv: Float, terrain: Int) {
        for (v in 0 until h) for (u in 0 until w) {
            val a = (u - cu) / ru
            val b = (v - cv) / rv
            if (a * a + b * b <= 1f) grid[v * w + u] = terrain
        }
    }

    private fun rect(grid: IntArray, w: Int, h: Int, u0: Int, v0: Int, u1: Int, v1: Int, terrain: Int) {
        for (v in v0.coerceAtLeast(0)..v1.coerceAtMost(h - 1)) {
            for (u in u0.coerceAtLeast(0)..u1.coerceAtMost(w - 1)) grid[v * w + u] = terrain
        }
    }

    private fun band(grid: IntArray, w: Int, h: Int, center: (Int) -> Int, half: Int, terrain: Int) {
        for (v in 0 until h) for (u in 0 until w) if (kotlin.math.abs(v - center(u)) <= half) grid[v * w + u] = terrain
    }

    /**
     * 마을 광장 — 김유담 님 요청(2026-12-10): 화면 평균이 숲·강의 초록/저명도로 치우치지 않고
     * **따뜻한 석조(R ≥ G > B, S 0.28~0.40, V 0.38~0.58)** 가 되도록 판석 광장·큰길이 화면을 지배하고,
     * 숲·물은 화면 모서리에만 둔다.
     */
    private fun village(): Scene {
        val w = 96
        val h = 96
        val g = sceneGrid(w, h, 4)                        // 판석 바탕(따뜻한 석조)
        // 광장 — 화면 중앙에서 왼쪽으로 넓게
        circle(g, w, h, 46f, 48f, 18f, 12.5f, 14)
        // 큰길: 남북 + 동서
        rect(g, w, h, 44, 8, 50, 88, 4)
        rect(g, w, h, 8, 44, 88, 50, 4)
        // 풀은 화면 왼쪽·위 가장자리에만 (평균 톤이 초록으로 치우치지 않게)
        for (v in 0 until h) for (u in 0 until w) {
            if (u < 26 || v < 22) g[v * w + u] = 2
        }
        rect(g, w, h, 44, 8, 50, 88, 4)
        rect(g, w, h, 8, 44, 88, 50, 4)
        // 남쪽 강 + 모래 물가
        for (v in 74 until h) for (u in 0 until w) {
            val d = v - 74
            if (d > 5) g[v * w + u] = 5
            else if (d > 3) g[v * w + u] = 1
        }
        // 북서 숲
        for (v in 0 until h) for (u in 0 until w) {
            if (u < 14 && v < 30) g[v * w + u] = 3
        }
        return Scene("1-plaza", w, h, g, 46f, 48f)
    }

    private fun field(): Scene {
        val w = 64
        val h = 64
        val g = sceneGrid(w, h, 2)
        circle(g, w, h, 28f, 28f, 20f, 14f, 1)   // 흙 벌판(전투터)
        circle(g, w, h, 28f, 28f, 26f, 19f, 2)
        rect(g, w, h, 0, 36, w - 1, 38, 4)       // 자갈 길
        for (v in 0 until h) for (u in 0 until w) {
            val du = minOf(u, w - 1 - u)
            val dv = minOf(v, h - 1 - v)
            if (du + dv < 8) g[v * w + u] = 3    // 숲은 모서리에만
        }
        return Scene("2-combat", w, h, g, 28f, 28f)
    }

    private fun canopyScene(): Scene {
        val w = 56
        val h = 56
        val g = sceneGrid(w, h, 3)
        rect(g, w, h, 12, 8, 40, 20, 11)        // 던전 입구 바닥
        rect(g, w, h, 12, 6, 40, 7, 11)
        for (u in 12..40) g[7 * w + u] = 11
        return Scene("3-canopy", w, h, g, 26f, 22f)
    }

    private fun buildExtra(name: String, shadows: ArrayList<WorldDecor.Shadow>): ArrayList<WorldDecor.Spot> {
        val extra = ArrayList<WorldDecor.Spot>()
        fun spot(u: Int, v: Int, tileId: String, layer: Int, z: Float = 0f, loop: Int = -1): WorldDecor.Spot {
            val s = WorldDecor.Spot()
            s.u = u
            s.v = v
            s.tile = Tech001Tables.tileIndex(tileId)
            s.layer = layer
            s.z = z
            s.loopGroup = loop
            s.key = (u.toLong() shl 32) or v.toLong()
            extra.add(s)
            return s
        }
        when (name) {
            "1-plaza" -> {
                // 광장을 감싸는 집 3채 + 헛간 1채. 지붕은 **평면 지붕 판 4종**을 하나씩 쓴다.
                // (기와 · 널판 · 석판 · 짚 — 네 종류가 모두 화면에 나오는 것이 검수 조건)
                WorldDecor.building(36, 40, 6, 4, 0.30f, extra, shadows, RoofPanels.KIND_TILE)
                WorldDecor.building(52, 40, 5, 4, 0.62f, extra, shadows, RoofPanels.KIND_PLANK)
                WorldDecor.building(38, 54, 5, 3, 0.18f, extra, shadows, RoofPanels.KIND_SLATE)
                WorldDecor.building(33, 50, 3, 2, 0.74f, extra, shadows, RoofPanels.KIND_THATCH)
                // 중앙 우물 + 잡화(궤짝·통). 노천 천막(awning)은 쓰지 않는다 — 받침 기둥이 없어
                // 붉은 줄무늬 판만 공중에 떠 보인다(2026-12-10 요청: 광장 배치에서 제외).
                spot(46, 47, "tile.decor.well", WorldDecor.OBJECT)
                spot(44, 50, "tile.decor.crate", WorldDecor.OBJECT)
                spot(43, 51, "tile.decor.barrel", WorldDecor.OBJECT)
                spot(50, 52, "tile.decor.crate_b", WorldDecor.OBJECT)
                spot(49, 52, "tile.decor.barrel_b", WorldDecor.OBJECT)
                spot(52, 49, "tile.decor.cart", WorldDecor.OBJECT)
                spot(40, 46, "tile.decor.sign_board", WorldDecor.OBJECT)
                spot(48, 45, "tile.decor.lamp_post", WorldDecor.OBJECT)
                spot(42, 53, "tile.decor.lamp_post", WorldDecor.OBJECT)
                // 담장 + 광장 가장자리 나무
                for (u in 34..40) spot(u, 58, "tile.decor.fence_h", WorldDecor.OBJECT)
                spot(60, 46, "tile.decor.tree_oak_trunk", WorldDecor.OBJECT)
                spot(60, 46, "tile.decor.tree_oak_canopy", WorldDecor.CANOPY, 0f)
                spot(33, 44, "tile.decor.tree_pine_trunk", WorldDecor.OBJECT)
                spot(33, 44, "tile.decor.tree_pine_canopy", WorldDecor.CANOPY, 0f)
                spot(62, 54, "tile.decor.tree_birch_trunk", WorldDecor.OBJECT)
                spot(62, 54, "tile.decor.tree_birch_canopy", WorldDecor.CANOPY, 0f)
                spot(46, 74, "tile.struct.bridge_deck", WorldDecor.OBJECT)
            }
            "2-combat" -> {
                spot(20, 24, "tile.decor.bush_a", WorldDecor.OBJECT)
                spot(34, 30, "tile.decor.rock_02", WorldDecor.OBJECT)
            }
            "3-canopy" -> {
                // 수관 가림 시연: 플레이어가 선 칸 위에 큰 참나무 수관을 얹는다(0.42 알파로 페이드).
                spot(26, 22, "tile.decor.tree_oak_trunk", WorldDecor.OBJECT)
                spot(26, 22, "tile.decor.tree_oak_canopy", WorldDecor.CANOPY, 0f)
                spot(28, 23, "tile.decor.tree_wide_trunk", WorldDecor.OBJECT)
                spot(28, 23, "tile.decor.tree_wide_canopy", WorldDecor.CANOPY, 0f)
                spot(24, 18, "tile.dungeon.door_stone", WorldDecor.OBJECT)
                spot(20, 16, "tile.dungeon.pillar_full", WorldDecor.OBJECT)
                spot(32, 16, "tile.dungeon.pillar_full", WorldDecor.OBJECT)
                spot(18, 12, "tile.decor.brazier_stand", WorldDecor.OBJECT)
                spot(18, 12, "", WorldDecor.GLOW, 10f, WorldDecor.LOOP_BRAZIER_GLOW)
                spot(38, 12, "tile.decor.brazier_stand", WorldDecor.OBJECT)
                spot(38, 12, "", WorldDecor.GLOW, 10f, WorldDecor.LOOP_BRAZIER_GLOW)
            }
        }
        return extra
    }

    // ------------------------------------------------------------------ 장면 렌더

    private fun render(
        scene: Scene,
        actors: List<Actor>,
        extra: ArrayList<WorldDecor.Spot>,
        shadows: ArrayList<WorldDecor.Shadow> = ArrayList(),
        tone: Int = TerrainLight.TONE_FOREST,
    ): Pair<BufferedImage, LinkedHashMap<String, Any>> {
        val canvas = newCanvas()
        val g = g2(canvas)
        val cam = IsoCamera(W / 2f, H * 0.56f, 1f, scene.camU, scene.camV)
        val report = LinkedHashMap<String, Any>()
        report["scene"] = scene.name
        report["width"] = W
        report["height"] = H
        report["camera"] = listOf(scene.camU, scene.camV)
        report["tone"] = TerrainLight.toneName(tone)
        report["stepBlotchU"] = TerrainLight.BLOTCH_CELL_U
        report["stepBlotchV"] = TerrainLight.BLOTCH_CELL_V
        report["dappleRadius"] = TerrainLight.DAPPLE_RADIUS_PX.toDouble()
        report["canopyVariantsAvailable"] = TerrainLight.CANOPY_VARIANTS

        drawGround(g, scene, cam, report)
        drawBlotch(g, scene, cam, report)
        if (tone == TerrainLight.TONE_FOREST) drawDapple(g, scene, cam, report)
        drawBuildingShadows(g, shadows, extra, cam, report)
        val spots = collectSpots(scene, cam, extra, shadows)
        drawDecals(g, spots, cam)

        // 발자국·먼지(전투·광장 연출용)
        val fx = FootprintFx()
        if (scene.name != "3-canopy") {
            val nowMs = 20_000L
            var t = nowMs
            var u = scene.camU - 3.2f
            var v = scene.camV + 4.6f
            var side = 1
            while (u < scene.camU - 0.2f) {
                fx.onStep(u, v, Direction8.RIGHT, t, true)
                u += 0.5f
                v -= 0.16f
                t += 250
                side = -side
            }
            for (p in fx.prints) {
                if (!p.active) continue
                val x = cam.footX(p.u, p.v) + p.side * FootprintFx.SIDE_OFFSET * IsoGrid.HALF_W
                val y = cam.footY(p.u, p.v)
                g.color = Color(30, 26, 22, 120)
                g.fill(Ellipse2D.Float(x - 9f, y - 4.5f, 18f, 9f))
            }
            for (p in fx.puffs) {
                val prog = ((t - p.bornMs).toFloat() / p.lifeMs).coerceIn(0f, 1f)
                val x = cam.footX(p.u + p.driftU * prog, p.v + p.driftV * prog)
                val y = cam.footY(p.u, p.v) - (6f + 16f * prog)
                val rr = (4f + 10f * prog) * p.size
                g.color = Color(210, 198, 172, (90 * (1 - prog)).toInt())
                g.fill(Ellipse2D.Float(x - rr, y - rr, rr * 2, rr * 2))
            }
        }

        // 오브젝트(액터와 깊이 정렬)
        val objs = spots.filter { it.layer == WorldDecor.OBJECT }.sortedBy { spotKey(it) }
        val canopies = spots.filter { it.layer == WorldDecor.CANOPY }
        val glows = spots.filter { it.layer == WorldDecor.GLOW }
        val wellIndex = Tech001Tables.tileIndex("tile.decor.well")
        val wellSpot = objs.firstOrNull { it.tile == wellIndex }
        if (wellSpot != null) {
            val b = tileImg(wellIndex)
            if (b != null) {
                val ax = Tech001Tables.TILE_AX[wellIndex] * cam.scale
                val ay = Tech001Tables.TILE_AY[wellIndex] * cam.scale
                val x = cam.footX(wellSpot.u + wellSpot.du, wellSpot.v + wellSpot.dv) - ax
                val y = cam.footY(wellSpot.u + wellSpot.du, wellSpot.v + wellSpot.dv) - ay
                report["wellRect"] = listOf(x.toInt(), y.toInt(), (x + b.width * cam.scale).toInt(),
                    (y + b.height * cam.scale).toInt())
            }
        }
        report["wellSaturation"] = TerrainLight.WELL_SATURATION.toDouble()
        var op = 0
        val sorted = actors.sortedBy { ((it.u + it.v + 2000) * 10000 + (it.u + 2000)).toLong() }
        for (a in sorted) {
            val depth = a.u + a.v
            while (op < objs.size && objs[op].u + objs[op].v <= depth) {
                val sp = objs[op++]
                drawObject(g, sp, cam)
            }
            if (a.kind == 0) {
                drawChar(g, cam, a, report)
            } else {
                val pose = when (a.motion) {
                    Motion.IDLE, Motion.BLOCK, Motion.INTERACT -> 0
                    Motion.WALK, Motion.RUN, Motion.DODGE -> 1
                    Motion.ATTACK, Motion.CAST -> 2
                    Motion.HIT -> 3
                    Motion.DEATH -> 4
                }
                val n = Tech001Tables.MON_POSE_FRAMES[pose]
                val fps = Tech001Tables.MON_POSE_FPS[pose]
                val f0 = (a.elapsedMs / 1000f * fps).toInt()
                val frame = if (pose <= 1) ((f0 % n) + n) % n else f0.coerceIn(0, n - 1)
                drawMonster(g, cam, a, pose, frame, report)
            }
        }
        while (op < objs.size) {
            val sp = objs[op++]
            drawObject(g, sp, cam)
        }

        // 수관 — 플레이어를 가리면 페이드(앱과 같은 판정).
        val player = sorted.firstOrNull { it.kind == 0 }
        var playerL = -1e5f
        var playerT = -1e5f
        var playerR = -1e5f
        var playerF = -1e5f
        if (player != null) {
            val k = EntityScale.charScale(player.index)
            val w = Tech001Tables.CHAR_CANVAS_W * k
            val h = Tech001Tables.CHAR_CANVAS_H * k
            playerL = cam.footX(player.u, player.v) - w / 2f
            playerR = playerL + w
            playerF = cam.footY(player.u, player.v)
            playerT = playerF - Tech001Tables.CHAR_PIVOT_Y * k
            report["playerRect"] = listOf(playerL.toDouble(), playerT.toDouble(), playerR.toDouble(), playerF.toDouble())
        }
        var minAlpha = 1f
        var faded = 0
        val variants = HashSet<Int>()
        val cf = CanopyFade()
        val bx = IntArray(4)
        val byy = IntArray(4)
        for (sp in canopies.sortedBy { spotKey(it) }) {
            if (sp.roofDeck) {
                // 지붕 판면 — 평면 지붕 판 4종. 수관 페이드 대상이 아니다(건물은 비치지 않는다).
                drawRoofDeck(g, cam, sp, report)
                continue
            }
            if (sp.loopGroup >= 0) {
                val b = img(Tech001Tables.LOOP_FILES[sp.loopGroup][0]) ?: continue
                drawAnchored(g, b, sp, cam, 1f)
                continue
            }
            val path = Tech001Tables.TILE_FILES.getOrNull(sp.tile) ?: continue
            val gain = if (sp.tint in 0..2) TerrainLight.CANOPY_GAIN[sp.tint] else null
            val b = graded(path, gain) ?: continue
            if (sp.variant >= 0) variants.add(sp.variant)
            // 지붕 타일은 다이아몬드 사이에 1px 틈이 생겨 바닥이 비친다 — 살짝 키워 이음매를 덮는다.
            val seam = if (sp.tint < 0) ROOF_SEAM_SCALE else 1f
            val ss = cam.scale * sp.scale * seam
            val ax = Tech001Tables.TILE_AX[sp.tile]
            val ay = Tech001Tables.TILE_AY[sp.tile]
            val left = cam.footX(sp.u + sp.du, sp.v + sp.dv) - ax * ss
            val top = cam.footY(sp.u + sp.du, sp.v + sp.dv) - ay * ss - sp.z * cam.scale
            val right = left + b.width * ss
            val bottom = top + b.height * ss
            val occludes = CanopyFade.occludes(left, top, right, bottom, playerL, playerT, playerR, playerF)
            var a = 1f
            if (occludes) repeat(30) { a = cf.update(sp.key, true, 16f) }  // 480ms → 정상상태(0.42)
            if (a < 0.999f) faded++
            minAlpha = minOf(minAlpha, a)
            drawAnchored(g, b, sp, cam, a)
        }
        for (sp in glows) {
            val b = img(Tech001Tables.LOOP_FILES[sp.loopGroup][0]) ?: continue
            drawAnchored(g, b, sp, cam, 0.9f)
        }
        report["canopyCount"] = canopies.size
        report["canopyFaded"] = faded
        report["canopyVariants"] = variants.size
        report["canopyMinAlpha"] = minAlpha.toDouble()

        // 앱의 drawAmbience 와 같은 따뜻한 틴트 + 안개 두 겹(비네트는 화면 장치라 제외).
        drawAmbience(g, if (scene.name == "3-canopy") 3 else 1)
        g.dispose()
        return canvas to report
    }

    /** [GameRenderer.drawAmbience] 와 같은 값: 갈색 틴트 0x123A2A18 + 따뜻한 안개 두 겹. */
    private fun drawAmbience(g: Graphics2D, mapId: Int) {
        val tint = if (mapId == 3) Color(32, 24, 16, 20) else Color(58, 42, 24, 18)
        g.color = tint
        g.fillRect(0, 0, W, H)
        for (i in 0 until 2) {
            val y = (H * (0.55f + 0.12f * i)).toInt()
            val alpha = if (i == 0) 20 else 15
            val gp = java.awt.GradientPaint(
                0f, (y - H * 0.18f).toFloat(), Color(200, 180, 154, 0),
                0f, y.toFloat(), Color(200, 180, 154, alpha),
            )
            g.paint = gp
            g.fillRect(0, (y - H * 0.18f).toInt(), W, (H * 0.18f).toInt())
            val gp2 = java.awt.GradientPaint(
                0f, y.toFloat(), Color(200, 180, 154, alpha),
                0f, (y + H * 0.22f).toFloat(), Color(200, 180, 154, 0),
            )
            g.paint = gp2
            g.fillRect(0, y, W, (H * 0.22f).toInt())
        }
        g.paint = Color.WHITE
    }

    // ------------------------------------------------------------------ main

    @JvmStatic
    fun main(args: Array<String>) {
        assets = File(if (args.isNotEmpty()) args[0] else "android-client/app/src/main/assets")
        val out = File(if (args.size > 1) args[1] else "docs/evidence/tech001-golden")
        out.mkdirs()
        val reports = ArrayList<Map<String, Any>>()

        // 1) 광장 — 대기·이동·수관 없는 마을
        val plaza = village()
        val plazaActors = listOf(
            Actor(0, 0, Motion.IDLE, Direction8.DOWN, 900, 46f, 50f, "검무사"),
            Actor(0, 1, Motion.WALK, Direction8.RIGHT, 420, 43f, 48f, "풍궁사"),
            Actor(0, 3, Motion.IDLE, Direction8.LEFT, 1_600, 49.5f, 49.5f, "영술사"),
            Actor(1, 2, Motion.IDLE, Direction8.DOWN, 1_200, 45.5f, 52f, "해골 병사"),
            Actor(1, 1, Motion.IDLE, Direction8.DOWN_LEFT, 300, 50.5f, 52.4f, "들늑대"),
        )
        val plazaShadows = ArrayList<WorldDecor.Shadow>()
        val (img1, rep1) = render(plaza, plazaActors, buildExtra(plaza.name, plazaShadows), plazaShadows,
            TerrainLight.TONE_STONE)
        ImageIO.write(img1, "png", File(out, "scene-1-plaza.png"))
        reports.add(rep1)

        // 2) 전투 — 공격 8프레임 중 3프레임(≈200ms), 피격·먼지·데미지 수치
        val combat = field()
        val combatActors = listOf(
            Actor(0, 0, Motion.ATTACK, Direction8.DOWN_RIGHT, 200, 26f, 27f, "검무사"),
            Actor(1, 1, Motion.ATTACK, Direction8.UP_LEFT, 220, 28.6f, 25.0f, "들늑대"),
            Actor(1, 2, Motion.HIT, Direction8.LEFT, 90, 23.6f, 28.4f, "해골 병사"),
            Actor(1, 3, Motion.ATTACK, Direction8.LEFT, 180, 30.4f, 29.4f, "오크 투사"),
            Actor(1, 4, Motion.WALK, Direction8.UP, 300, 20.2f, 24.2f, "돌 골렘"),
        )
        val (img2, rep2) = render(combat, combatActors, buildExtra(combat.name, ArrayList()))
        drawDamage(img2, listOf(
            Triple(1120f, 560f, "-128"), Triple(842f, 616f, "-96"), Triple(1286f, 642f, "-72"),
        ), rep2)
        ImageIO.write(img2, "png", File(out, "scene-2-combat.png"))
        reports.add(rep2)

        // 3) 수관 가림 — 숲 수관 아래 플레이어(수관 0.42 알파) + 던전 입구(화로 루프)
        val canopy = canopyScene()
        val canopyActors = listOf(
            Actor(0, 2, Motion.IDLE, Direction8.DOWN, 400, 26f, 22f, "룬술사"),
            Actor(0, 0, Motion.WALK, Direction8.DOWN_LEFT, 520, 22.5f, 19.5f, "검무사"),
            Actor(1, 4, Motion.IDLE, Direction8.DOWN, 100, 31f, 25f, "돌 골렘"),
        )
        val (img3, rep3) = render(canopy, canopyActors, buildExtra(canopy.name, ArrayList()))
        ImageIO.write(img3, "png", File(out, "scene-3-canopy.png"))
        reports.add(rep3)

        val sb = StringBuilder()
        sb.append("{\n  \"scenes\": [\n")
        reports.forEachIndexed { i, r ->
            sb.append("    {")
            sb.append(r.entries.joinToString(", ") { "\"${it.key}\": ${jsonValue(it.value)}" })
            sb.append("}")
            if (i != reports.size - 1) sb.append(",")
            sb.append("\n")
        }
        sb.append("  ]\n}\n")
        File(out, "report.json").writeText(sb.toString())
        println("golden scenes -> ${out.absolutePath}")
        reports.forEach { println("  ${it["scene"]}: tiles=${it["groundTiles"]} canopy=${it["canopyCount"]}/${it["canopyFaded"]} minAlpha=${it["canopyMinAlpha"]}") }
    }

    private fun jsonValue(v: Any): String = when (v) {
        is Double -> if (v == v.toLong().toDouble()) v.toLong().toString() else "%.3f".format(v)
        is Int -> v.toString()
        is Long -> v.toString()
        is List<*> -> v.joinToString(", ", "[", "]") { jsonValue(it ?: 0) }
        else -> "\"" + v.toString().replace("\"", "\\\"") + "\""
    }

    /**
     * 데미지 수치 — **1px 진한 외곽선**을 둘러 가독성을 확보한다(육안 검수 7번).
     * 외곽선은 8방향 1px, 본문은 밝은 모래색. 박스는 검사용으로 report 에 남긴다.
     */
    private fun drawDamage(
        img: BufferedImage,
        items: List<Triple<Float, Float, String>>,
        report: MutableMap<String, Any>,
    ) {
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 40)
        val outline = Color(16, 12, 8, 235)
        val boxes = ArrayList<Any>()
        for ((x, y, t) in items) {
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    g.color = outline
                    g.drawString(t, x + dx, y + dy)
                }
            }
            g.color = Color(255, 236, 158)
            g.drawString(t, x, y)
            val fm = g.fontMetrics
            val w = fm.stringWidth(t)
            boxes.add(listOf((x - 4).toInt(), (y - fm.ascent - 4).toInt(), w + 8, fm.height + 8))
        }
        g.dispose()
        report["damageOutlinePx"] = 1
        report["damageBoxes"] = boxes
    }
}

/** 골든 씬에서 쓰는 몬스터 표시 높이(표시 배율표, ② 순서 → 기존 순서 대응). */
object Tech001Monsters {
    private val TO_LEGACY = intArrayOf(2, 0, 1, 3, 4)

    fun displayHeight(techIndex: Int): Int =
        EntityScale.MONSTER_HEIGHT[TO_LEGACY[techIndex.coerceIn(0, 4)]]
}

/** 골든 씬 진입점(코틀린 파일 이름 규칙). */
fun main(args: Array<String>) = GoldenScenes.main(args)
