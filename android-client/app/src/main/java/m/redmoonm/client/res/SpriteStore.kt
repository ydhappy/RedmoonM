package m.redmoonm.client.res

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log

/**
 * 검증을 통과한 스프라이트를 디코드해 캐시한다. 그림이 없거나 손상됐으면 **실루엣**을 돌려준다.
 *
 * 원칙(표준 v1.1 · tokens.json)
 * - 스프라이트는 정수배 확대 + NEAREST. 여기서는 원본 비트맵만 만들고, 필터는 그리는 쪽 Paint 가 끈다.
 * - 없는 그림을 회색 사각형으로 그리면 "로딩 중"처럼 보인다. 대신 어두운 실루엣 + 금색 테두리로
 *   "지금은 자리만 잡혀 있다"는 것을 분명히 보여 준다.
 * - 디코드는 1회만. onDraw 에서 매 프레임 디코드하지 않는다.
 */
class SpriteStore(
    private val source: AssetSource,
    private val catalog: ArtCatalog,
) {

    private val cache = HashMap<String, Bitmap?>()
    private val silhouettes = HashMap<Long, Bitmap>()

    /** 검증 없이 디코드만 하는 빠른 경로. 실패하면 null(예외 없음). */
    fun bitmap(entry: ArtEntry): Bitmap? = cache.getOrPut(entry.file) { decode(entry.file) }

    fun bitmap(file: String): Bitmap? = cache.getOrPut(file) { decode(file) }

    /** 그림이 없으면 [width]x[height] 실루엣을 돌려준다. 언제나 그릴 수 있는 비트맵이 나온다. */
    fun bitmapOrSilhouette(entry: ArtEntry): Bitmap {
        bitmap(entry)?.let { return it }
        return silhouette(entry.width.coerceAtLeast(32), entry.height.coerceAtLeast(32))
    }

    /** 카탈로그 파일이 실제 내용과 일치하는지까지 확인하고 디코드한다(느린 경로, 진단용). */
    fun verifiedBitmap(entry: ArtEntry): Bitmap? {
        val bytes = source.read(entry.file) ?: return null
        val expected = entry.fileSha256
        if (expected != null && !ArtAudit.sha256(bytes).equals(expected, ignoreCase = true)) {
            Log.w(TAG, "해시 불일치로 실루엣 대체: ${entry.file}")
            return null
        }
        return cache.getOrPut(entry.file) { decode(bytes) }
    }

    fun silhouette(width: Int, height: Int): Bitmap {
        val key = (width.toLong() shl 32) or height.toLong()
        silhouettes[key]?.let { return it }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // 채움은 eraseColor 로 넣는다(캔버스 없이도 색이 남아 시험에서 확인할 수 있다).
        bitmap.eraseColor(SILHOUETTE_FILL)
        val canvas = Canvas(bitmap)
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SILHOUETTE_EDGE
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
        val rect = RectF(0.5f, 0.5f, width - 0.5f, height - 0.5f)
        canvas.drawRoundRect(rect, 3f, 3f, edge)
        silhouettes[key] = bitmap
        return bitmap
    }

    private fun decode(file: String): Bitmap? {
        val bytes = source.read(file) ?: run {
            Log.w(TAG, "그림 없음 · 실루엣 대체: $file")
            return null
        }
        return decode(bytes)
    }

    private fun decode(bytes: ByteArray): Bitmap? = try {
        // inScaled=false + 필터는 그리는 쪽에서 끈다(정수배 NEAREST 원칙).
        val options = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    } catch (e: Exception) {
        Log.w(TAG, "그림 해석 실패: ${e.javaClass.simpleName} ${e.message}")
        null
    }

    /** 진단용: 카탈로그 엔트리 수. */
    fun catalogSize(): Int = catalog.total

    fun release() {
        cache.values.forEach { it?.recycle() }
        cache.clear()
        silhouettes.values.forEach { it.recycle() }
        silhouettes.clear()
    }

    companion object {
        private const val TAG = "SpriteStore"

        /** tokens.json: panel #18161A (alpha 0.72). */
        private val SILHOUETTE_FILL = Color.argb(184, 0x18, 0x16, 0x1A)

        /** tokens.json: panelEdge #C9A227. */
        private val SILHOUETTE_EDGE = Color.argb(160, 0xC9, 0xA2, 0x27)
    }
}
