package m.redmoonm.client.render

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import org.json.JSONObject

/**
 * HUD 아트 킷(`assets/ui/hud`) 로더.
 *
 * 예링 님 납품 `redmoonm-hud-art-kit-v1`(38자산)의 `hud-kit.json` 을 그대로 읽어
 * 9-slice 경계·버튼 4상태 경로를 코드에 하드코딩하지 않는다(메타가 정본).
 * 픽셀아트이므로 모든 그리기는 `isFilterBitmap = false` + 정수 좌표.
 */
class UiArt(private val assets: AssetManager) {

    private val cache = HashMap<String, Bitmap?>()

    /** 경로 → nineSlice(l,t,r,b). hud-kit.json 에서 읽는다. */
    private val slice = HashMap<String, IntArray>()
    private var kitLoaded = false

    fun bitmap(path: String): Bitmap? {
        if (cache.containsKey(path)) return cache[path]
        val bmp = try {
            assets.open(path).use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        }
        cache[path] = bmp
        return bmp
    }

    private fun loadKit() {
        if (kitLoaded) return
        kitLoaded = true
        val text = try {
            assets.open(KIT).use { it.readBytes().decodeToString() }
        } catch (_: Exception) {
            return
        }
        try {
            val root = JSONObject(text)
            root.optJSONArray("panels")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    register("ui/hud/" + o.optString("path"), o.optJSONObject("nineSlice"))
                }
            }
            root.optJSONArray("buttons")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val states = arr.getJSONObject(i).optJSONObject("states") ?: continue
                    for (key in states.keys()) {
                        val st = states.optJSONObject(key) ?: continue
                        register("ui/hud/" + st.optString("path"), st.optJSONObject("nineSlice"))
                    }
                }
            }
            root.optJSONArray("bars")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    register("ui/hud/" + o.optString("frame"), o.optJSONObject("nineSlice"))
                }
            }
        } catch (_: Exception) {
            // 메타가 깨져도 그림은 그린다(9-slice 기본값 사용).
        }
    }

    private fun register(path: String, ns: JSONObject?) {
        if (ns == null) return
        slice[path] = intArrayOf(
            ns.optInt("left", 32), ns.optInt("top", 32),
            ns.optInt("right", 32), ns.optInt("bottom", 32),
        )
    }

    fun nineSlice(path: String): IntArray {
        loadKit()
        return slice[path] ?: intArrayOf(32, 32, 32, 32)
    }

    fun panel(id: String): Bitmap? = bitmap("ui/hud/panels/$id.png")

    fun buttonFile(kind: String, state: String): String = "ui/hud/buttons/btn_${kind}_$state.png"

    fun button(kind: String, state: String): Bitmap? = bitmap(buttonFile(kind, state))

    fun slot(variant: String): Bitmap? = bitmap("ui/hud/widgets/slots/slot-$variant.png")

    fun barFrame(kind: String): Bitmap? = bitmap("ui/hud/widgets/bars/frame-$kind.png")

    fun barFill(kind: String): Bitmap? = bitmap("ui/hud/widgets/bars/fill-$kind.png")

    /**
     * 스킬 아이콘(정규화본 64×64). 알파 0 픽셀의 RGB 를 0 으로 **방어적으로 정규화**한다.
     * (원본에 마젠타 RGB(250,2,250)가 남아 있으면 축소 시 분홍 테두리가 생긴다 — 2026-12-09 감사.)
     */
    fun skillIcon(path: String): Bitmap? {
        val key = "norm:$path"
        if (cache.containsKey(key)) return cache[key]
        val raw = bitmap(path)
        val fixed = raw?.let { normalizeTransparent(it) }
        cache[key] = fixed
        return fixed
    }

    /** 알파 0 인 픽셀의 RGB 를 0 으로 만든다(가산·축소 합성에서 색 번짐 방지). */
    private fun normalizeTransparent(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        var changed = false
        for (i in px.indices) {
            val v = px[i]
            if ((v ushr 24) == 0 && (v and 0x00FFFFFF) != 0) {
                px[i] = 0
                changed = true
            }
        }
        if (!changed) return src
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    fun icon(name: String, size: Int = 48): Bitmap? =
        bitmap("ui/hud/widgets/icons/icon-$name${if (size == 24) "" else "-$size"}.png")

    companion object {
        const val KIT = "ui/hud/hud-kit.json"
    }
}

/** 9-slice 그리기(코너·테두리 고정, 가운데만 늘림). */
object NineSlice {

    private val src = Rect()
    private val dst = RectF()
    private val paint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }

    /**
     * @param sl/st/sr/sb 원본 코너 크기(px). dst 가 코너보다 작으면 비율로 줄인다.
     */
    fun draw(canvas: Canvas, bmp: Bitmap, dstRect: RectF, sl: Int, st: Int, sr: Int, sb: Int, alpha: Int = 255) {
        val w = bmp.width
        val h = bmp.height
        val dw = dstRect.width()
        val dh = dstRect.height()
        if (dw <= 0f || dh <= 0f) return
        // 코너가 대상의 절반을 넘으면 줄인다(작은 배지 등).
        val kx = if (dw < (sl + sr)) dw / (sl + sr) else 1f
        val ky = if (dh < (st + sb)) dh / (st + sb) else 1f
        val l = sl * kx
        val r = sr * kx
        val t = st * ky
        val b = sb * ky
        val xs = floatArrayOf(0f, sl.toFloat(), (w - sr).toFloat(), w.toFloat())
        val xd = floatArrayOf(dstRect.left, dstRect.left + l, dstRect.right - r, dstRect.right)
        val ys = floatArrayOf(0f, st.toFloat(), (h - sb).toFloat(), h.toFloat())
        val yd = floatArrayOf(dstRect.top, dstRect.top + t, dstRect.bottom - b, dstRect.bottom)
        paint.alpha = alpha
        for (j in 0 until 3) {
            for (i in 0 until 3) {
                val sw = xs[i + 1] - xs[i]
                val sh = ys[j + 1] - ys[j]
                if (sw <= 0f || sh <= 0f) continue
                src.set(xs[i].toInt(), ys[j].toInt(), xs[i + 1].toInt(), ys[j + 1].toInt())
                dst.set(xd[i], yd[j], xd[i + 1], yd[j + 1])
                // 가운데·가장자리는 늘리므로 픽셀아트에서도 이음새가 보이지 않는다(킷 검증: 축방향 편차 0).
                canvas.drawBitmap(bmp, src, dst, paint)
            }
        }
        paint.alpha = 255
    }
}
