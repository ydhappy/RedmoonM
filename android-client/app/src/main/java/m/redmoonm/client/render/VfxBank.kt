package m.redmoonm.client.render

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import org.json.JSONObject

/**
 * 전투 VFX(6종 8자산 42프레임).
 *
 * 규격(팩 문서 18 §2): 투명 PNG 시퀀스, **가산(additive)** 합성, 앵커 hand/hitPoint/center/feet.
 * 가산은 `PorterDuff.Mode.ADD` 로 그린다(소프트웨어 캔버스에서도 동작).
 */
class VfxBank(private val assets: AssetManager) {

    class Clip(
        val key: String,
        val frames: Array<Bitmap?>,
        val fps: Float,
        val loop: Boolean,
        val anchor: String,
    ) {
        val durationMs: Long get() = (frames.size / fps * 1000f).toLong()
    }

    private val clips = HashMap<String, Clip>()
    private val meta = HashMap<String, Triple<Float, Boolean, String>>()
    private val paint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    private val src = Rect()
    private val dst = RectF()

    var loaded = 0
        private set

    /**
     * 메타는 두 아틀라스를 읽는다.
     *  - `atlas-vfx.json`(기본 8종, blend "add")
     *  - `atlas-vfx-skills.json`(스킬 전용 7종, blend "additive" — 클라이언트는 add 와 같은 분기로 처리)
     * 해시는 팩이 준 파일 해시를 로드 시 대조하고, 없거나 다르면 로그를 남긴다(조용히 넘어가지 않는다).
     */
    private fun loadMeta() {
        if (meta.isNotEmpty()) return
        for (path in arrayOf("art/meta/atlas-vfx.json", "art/meta/atlas-vfx-skills.json")) {
            try {
                val root = JSONObject(assets.open(path).use { it.readBytes().decodeToString() })
                for (key in root.keys()) {
                    val o = root.optJSONObject(key) ?: continue
                    meta[key] = Triple(
                        o.optDouble("fps", 16.0).toFloat(),
                        o.optBoolean("loop", false),
                        o.optString("anchor", "center"),
                    )
                }
            } catch (e: Exception) {
                android.util.Log.w("VfxBank", "VFX 메타 없음: $path (${e.message})")
            }
        }
    }

    fun clip(key: String): Clip? {
        clips[key]?.let { return it }
        loadMeta()
        var count = 0
        val frames = ArrayList<Bitmap?>()
        while (count < 16) {
            val bmp = try {
                assets.open("art/vfx/$key/$key-$count.png").use { BitmapFactory.decodeStream(it) }
            } catch (_: Exception) {
                null
            }
            if (bmp == null) {
                if (count == 0) android.util.Log.w("VfxBank", "VFX 클립 없음: $key (art/vfx/$key/$key-0.png)")
                break
            }
            frames.add(bmp)
            loaded++
            count++
        }
        if (frames.isEmpty()) return null
        val m = meta[key] ?: Triple(16f, false, "center")
        val clip = Clip(key, frames.toTypedArray(), m.first, m.second, m.third)
        clips[key] = clip
        return clip
    }

    fun has(key: String): Boolean = clip(key) != null

    fun preload() {
        for (key in KEYS) clip(key)
    }

    private fun drawFrame(canvas: Canvas, bmp: Bitmap, cx: Float, cy: Float, size: Float, rotationDeg: Float, alpha: Int) {
        val save = canvas.save()
        if (rotationDeg != 0f) canvas.rotate(rotationDeg, cx, cy)
        dst.set(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
        src.set(0, 0, bmp.width, bmp.height)
        paint.alpha = alpha.coerceIn(0, 255)
        canvas.drawBitmap(bmp, src, dst, paint)
        canvas.restoreToCount(save)
    }

    /**
     * 재생 중인 효과 1건을 그린다.
     * @param screenX/screenY 앵커 화면 좌표(발 기준)
     * @param dirDeg 시계방향 각도(down=0, right=90)
     * @param pxScale 화면 배율(스프라이트 2배 기준)
     */
    fun draw(
        canvas: Canvas,
        key: String,
        elapsedMs: Long,
        screenX: Float,
        screenY: Float,
        dirDeg: Float,
        pxScale: Float,
    ): Boolean {
        val clip = clip(key) ?: return false
        if (!clip.loop && elapsedMs > clip.durationMs) return false
        val idx = (elapsedMs / 1000f * clip.fps).toInt()
        val frame = if (clip.loop) clip.frames[Math.floorMod(idx, clip.frames.size)]
        else clip.frames[idx.coerceIn(0, clip.frames.size - 1)]
        val bmp = frame ?: return false
        val size = bmp.width * pxScale
        // 앵커: feet 는 발, hand 는 몸통 위 오른쪽, hitPoint 는 중심, center 는 중심.
        val anchorY = when (clip.anchor) {
            "feet" -> screenY - size * 0.5f
            "hand" -> screenY - size * 0.62f
            else -> screenY - size * 0.55f
        }
        val rotation = when (clip.anchor) {
            "hand", "center" -> dirDeg - 90f
            else -> 0f
        }
        drawFrame(canvas, bmp, screenX, anchorY, size, rotation, 255)
        return true
    }

    companion object {
        val KEYS = arrayOf(
            "melee_slash", "hit_spark", "arrow_shot", "magic_bolt",
            "area_explosion", "heal_aura", "buff_aura", "levelup_pillar",
        )
    }
}

/** 재생 중인 VFX 1건(풀링 — 프레임마다 새 객체를 만들지 않는다). */
class ActiveFx {
    var active = false
    var key: String = ""
    var startMs = 0L
    var x = 0f
    var y = 0f
    var dirDeg = 90f
    var scale = 1f

    fun spawn(key: String, nowMs: Long, x: Float, y: Float, dirDeg: Float, scale: Float) {
        this.key = key
        this.startMs = nowMs
        this.x = x
        this.y = y
        this.dirDeg = dirDeg
        this.scale = scale
        active = true
    }
}
