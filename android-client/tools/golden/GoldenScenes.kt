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
import m.eldarn.client.iso.Tech001Tables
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

    private fun newCanvas(): BufferedImage = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB)
        .also { canv ->
            val g = canv.createGraphics()
            g.color = Color(18, 20, 26)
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
            val b = tileImg(index) ?: continue
            val x = cam.cornerX(u2.toFloat(), v2.toFloat())
            val y = cam.cornerY(u2.toFloat(), v2.toFloat())
            blit(g, b, x, y, cam.scale)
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

    // ------------------------------------------------------------------ 장식

    private fun collectSpots(s: Scene, cam: IsoCamera, extra: List<WorldDecor.Spot>): List<WorldDecor.Spot> {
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
        val ax = if (sp.tile >= 0) Tech001Tables.TILE_AX[sp.tile] else IsoGrid.ANCHOR_X
        val ay = if (sp.tile >= 0) Tech001Tables.TILE_AY[sp.tile] else IsoGrid.ANCHOR_Y
        val x = cam.footX(sp.u + sp.du, sp.v + sp.dv) - ax * cam.scale
        val y = cam.footY(sp.u + sp.du, sp.v + sp.dv) - ay * cam.scale - sp.z * cam.scale
        blit(g, src, x, y, cam.scale, alpha)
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

    private fun buildExtra(name: String): ArrayList<WorldDecor.Spot> {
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
                // 광장을 감싸는 집 3채(남향 벽 + 지붕)
                WorldDecor.building(36, 40, 6, 4, 0.30f, extra)
                WorldDecor.building(52, 40, 5, 4, 0.62f, extra)
                WorldDecor.building(38, 54, 5, 3, 0.18f, extra)
                // 중앙 우물 + 시장 노점
                spot(46, 47, "tile.decor.well", WorldDecor.OBJECT)
                spot(43, 50, "tile.building.awning", WorldDecor.OBJECT)
                spot(44, 50, "tile.decor.crate", WorldDecor.OBJECT)
                spot(43, 51, "tile.decor.barrel", WorldDecor.OBJECT)
                spot(49, 51, "tile.building.awning_b", WorldDecor.OBJECT)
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

    private fun render(scene: Scene, actors: List<Actor>, extra: ArrayList<WorldDecor.Spot>): Pair<BufferedImage, Map<String, Any>> {
        val canvas = newCanvas()
        val g = g2(canvas)
        val cam = IsoCamera(W / 2f, H * 0.56f, 1f, scene.camU, scene.camV)
        val report = LinkedHashMap<String, Any>()
        report["scene"] = scene.name
        report["width"] = W
        report["height"] = H
        report["camera"] = listOf(scene.camU, scene.camV)

        drawGround(g, scene, cam, report)
        val spots = collectSpots(scene, cam, extra)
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
        var op = 0
        val sorted = actors.sortedBy { ((it.u + it.v + 2000) * 10000 + (it.u + 2000)).toLong() }
        for (a in sorted) {
            val depth = a.u + a.v
            while (op < objs.size && objs[op].u + objs[op].v <= depth) {
                val sp = objs[op++]
                val b = tileImg(sp.tile) ?: continue
                drawAnchored(g, b, sp, cam)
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
            val b = tileImg(sp.tile) ?: continue
            drawAnchored(g, b, sp, cam)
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
        val cf = CanopyFade()
        for (sp in canopies.sortedBy { spotKey(it) }) {
            val alpha = if (sp.loopGroup >= 0) {
                val b = img(Tech001Tables.LOOP_FILES[sp.loopGroup][0]) ?: continue
                drawAnchored(g, b, sp, cam, 1f)
                1f
            } else {
                val b = tileImg(sp.tile) ?: continue
                val ax = Tech001Tables.TILE_AX[sp.tile]
                val ay = Tech001Tables.TILE_AY[sp.tile]
                val left = cam.footX(sp.u + sp.du, sp.v + sp.dv) - ax * cam.scale
                val top = cam.footY(sp.u + sp.du, sp.v + sp.dv) - ay * cam.scale - sp.z * cam.scale
                val right = left + b.width * cam.scale
                val bottom = top + b.height * cam.scale
                val occludes = CanopyFade.occludes(left, top, right, bottom, playerL, playerT, playerR, playerF)
                var a = 1f
                if (occludes) repeat(30) { a = cf.update(sp.key, true, 16f) }  // 480ms → 정상상태(0.42)
                if (a < 0.999f) faded++
                minAlpha = minOf(minAlpha, a)
                drawAnchored(g, b, sp, cam, a)
                a
            }
            if (alpha < 0.999f) faded++
        }
        for (sp in glows) {
            val b = img(Tech001Tables.LOOP_FILES[sp.loopGroup][0]) ?: continue
            drawAnchored(g, b, sp, cam, 0.9f)
        }
        report["canopyCount"] = canopies.size
        report["canopyFaded"] = faded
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
        val (img1, rep1) = render(plaza, plazaActors, buildExtra(plaza.name))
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
        val (img2, rep2) = render(combat, combatActors, buildExtra(combat.name))
        drawDamage(img2, listOf(
            Triple(1120f, 560f, "-128"), Triple(842f, 616f, "-96"), Triple(1286f, 642f, "-72"),
        ))
        ImageIO.write(img2, "png", File(out, "scene-2-combat.png"))
        reports.add(rep2)

        // 3) 수관 가림 — 숲 수관 아래 플레이어(수관 0.42 알파) + 던전 입구(화로 루프)
        val canopy = canopyScene()
        val canopyActors = listOf(
            Actor(0, 2, Motion.IDLE, Direction8.DOWN, 400, 26f, 22f, "룬술사"),
            Actor(0, 0, Motion.WALK, Direction8.DOWN_LEFT, 520, 22.5f, 19.5f, "검무사"),
            Actor(1, 4, Motion.IDLE, Direction8.DOWN, 100, 31f, 25f, "돌 골렘"),
        )
        val (img3, rep3) = render(canopy, canopyActors, buildExtra(canopy.name))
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

    /** 데미지 수치(간판체 없이 굵은 산세리프). */
    private fun drawDamage(img: BufferedImage, items: List<Triple<Float, Float, String>>) {
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 40)
        for ((x, y, t) in items) {
            g.color = Color(20, 16, 12, 210)
            g.drawString(t, x + 2f, y + 2f)
            g.color = Color(255, 226, 150)
            g.drawString(t, x, y)
        }
        g.dispose()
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
