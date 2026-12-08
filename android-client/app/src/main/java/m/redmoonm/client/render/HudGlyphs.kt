package m.redmoonm.client.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.sin

/**
 * HUD 아이콘 글리프. **글자가 아니라 Canvas 패스**로 그린다(지/임/파 같은 글자 대체 금지).
 *
 * 모든 글리프는 0~1 정규 좌표로 정의하고, 그릴 때 박스 크기로 확대한다.
 * 선 굵기는 화면 픽셀 기준으로 고정되도록 `strokeWidth / boxSize` 로 되돌려 준다.
 */
object HudGlyphs {

    // 상단 기능 아이콘 10종
    const val MAP = 0
    const val QUEST = 1
    const val PARTY = 2
    const val GUILD = 3
    const val MAIL = 4
    const val TRADE = 5
    const val SHOP = 6
    const val BOOK = 7
    const val MEDAL = 8
    const val GEAR = 9

    // 드롭다운 메뉴 6종
    const val CHARACTER = 10
    const val BAG = 11
    const val SKILL = 12
    const val MENU_QUEST = 13
    const val MENU_GUILD = 14
    const val MORE = 15

    // 기타
    const val MENU_LINES = 16
    const val CLOSE = 17
    const val SWORD = 18
    const val AUTO_ARROW = 19
    const val COIN = 20

    private val path = Path()
    private val tmp = RectF()

    /**
     * @param box 글리프를 그릴 정수 사각형
     * @param paint 선 페인트(STROKE). 색·굵기는 호출자가 정한다(굵기는 픽셀 기준).
     */
    fun draw(canvas: Canvas, kind: Int, box: IntRect, paint: Paint) {
        val size = box.width.toFloat().coerceAtLeast(1f)
        val strokePx = paint.strokeWidth.coerceAtLeast(1f)
        canvas.save()
        canvas.translate(box.left.toFloat(), box.top.toFloat())
        canvas.scale(size, size)
        // 24px 격자 규격: 선 2px → 표시 크기의 정수배로 함께 확대된다(120px = 5배 → 10px).
        paint.strokeWidth = (HudTokens.ICON_STROKE * size / HudTokens.ICON_GRID) / size
        paint.style = Paint.Style.STROKE
        when (kind) {
            MAP -> map(canvas, paint)
            QUEST, MENU_QUEST -> scroll(canvas, paint)
            PARTY -> party(canvas, paint)
            GUILD, MENU_GUILD -> shield(canvas, paint)
            MAIL -> mail(canvas, paint)
            TRADE -> trade(canvas, paint)
            SHOP -> shop(canvas, paint)
            BOOK -> book(canvas, paint)
            MEDAL -> medal(canvas, paint)
            GEAR -> gear(canvas, paint)
            CHARACTER -> character(canvas, paint)
            BAG -> bag(canvas, paint)
            SKILL -> sparkle(canvas, paint)
            MORE -> dots(canvas, paint)
            MENU_LINES -> lines(canvas, paint)
            CLOSE -> close(canvas, paint)
            SWORD -> sword(canvas, paint)
            AUTO_ARROW -> autoArrow(canvas, paint)
            COIN -> coin(canvas, paint)
        }
        paint.strokeWidth = strokePx
        canvas.restore()
    }

    // ------------------------------------------------------------------ 상단 10종

    private fun map(canvas: Canvas, p: Paint) {
        path.reset()
        path.moveTo(0.12f, 0.26f)
        path.lineTo(0.37f, 0.16f)
        path.lineTo(0.62f, 0.27f)
        path.lineTo(0.88f, 0.17f)
        path.lineTo(0.88f, 0.74f)
        path.lineTo(0.62f, 0.84f)
        path.lineTo(0.37f, 0.73f)
        path.lineTo(0.12f, 0.83f)
        path.close()
        canvas.drawPath(path, p)
        path.reset()
        path.moveTo(0.37f, 0.16f); path.lineTo(0.37f, 0.73f)
        path.moveTo(0.62f, 0.27f); path.lineTo(0.62f, 0.84f)
        canvas.drawPath(path, p)
        canvas.drawCircle(0.5f, 0.47f, 0.07f, p)
    }

    private fun scroll(canvas: Canvas, p: Paint) {
        tmp.set(0.26f, 0.14f, 0.74f, 0.86f)
        canvas.drawRoundRect(tmp, 0.06f, 0.06f, p)
        path.reset()
        path.moveTo(0.26f, 0.30f); path.lineTo(0.74f, 0.30f)
        path.moveTo(0.34f, 0.46f); path.lineTo(0.66f, 0.46f)
        path.moveTo(0.34f, 0.60f); path.lineTo(0.66f, 0.60f)
        path.moveTo(0.34f, 0.72f); path.lineTo(0.56f, 0.72f)
        canvas.drawPath(path, p)
    }

    private fun party(canvas: Canvas, p: Paint) {
        canvas.drawCircle(0.38f, 0.32f, 0.13f, p)
        path.reset()
        path.moveTo(0.16f, 0.80f)
        path.quadTo(0.18f, 0.50f, 0.38f, 0.50f)
        path.quadTo(0.58f, 0.50f, 0.60f, 0.80f)
        canvas.drawPath(path, p)
        canvas.drawCircle(0.72f, 0.40f, 0.10f, p)
        path.reset()
        path.moveTo(0.62f, 0.80f)
        path.quadTo(0.64f, 0.58f, 0.76f, 0.58f)
        path.quadTo(0.88f, 0.58f, 0.90f, 0.80f)
        canvas.drawPath(path, p)
    }

    private fun shield(canvas: Canvas, p: Paint) {
        path.reset()
        path.moveTo(0.5f, 0.10f)
        path.lineTo(0.84f, 0.24f)
        path.lineTo(0.84f, 0.50f)
        path.quadTo(0.82f, 0.76f, 0.5f, 0.90f)
        path.quadTo(0.18f, 0.76f, 0.16f, 0.50f)
        path.lineTo(0.16f, 0.24f)
        path.close()
        canvas.drawPath(path, p)
        path.reset()
        path.moveTo(0.5f, 0.34f)
        path.lineTo(0.63f, 0.50f)
        path.lineTo(0.5f, 0.66f)
        path.lineTo(0.37f, 0.50f)
        path.close()
        canvas.drawPath(path, p)
    }

    private fun mail(canvas: Canvas, p: Paint) {
        tmp.set(0.12f, 0.24f, 0.88f, 0.76f)
        canvas.drawRoundRect(tmp, 0.05f, 0.05f, p)
        path.reset()
        path.moveTo(0.14f, 0.27f)
        path.lineTo(0.5f, 0.56f)
        path.lineTo(0.86f, 0.27f)
        canvas.drawPath(path, p)
    }

    private fun trade(canvas: Canvas, p: Paint) {
        path.reset()
        path.moveTo(0.20f, 0.36f); path.lineTo(0.82f, 0.36f)
        path.moveTo(0.32f, 0.24f); path.lineTo(0.20f, 0.36f); path.lineTo(0.32f, 0.48f)
        path.moveTo(0.80f, 0.64f); path.lineTo(0.18f, 0.64f)
        path.moveTo(0.68f, 0.52f); path.lineTo(0.80f, 0.64f); path.lineTo(0.68f, 0.76f)
        canvas.drawPath(path, p)
    }

    private fun shop(canvas: Canvas, p: Paint) {
        path.reset()
        path.moveTo(0.10f, 0.36f); path.lineTo(0.90f, 0.36f)
        path.moveTo(0.22f, 0.36f); path.lineTo(0.22f, 0.86f)
        path.moveTo(0.78f, 0.36f); path.lineTo(0.78f, 0.86f)
        path.moveTo(0.22f, 0.86f); path.lineTo(0.78f, 0.86f)
        canvas.drawPath(path, p)
        // 차양 물결
        path.reset()
        path.moveTo(0.12f, 0.36f)
        path.quadTo(0.20f, 0.50f, 0.28f, 0.36f)
        path.quadTo(0.36f, 0.50f, 0.44f, 0.36f)
        path.quadTo(0.52f, 0.50f, 0.60f, 0.36f)
        path.quadTo(0.68f, 0.50f, 0.76f, 0.36f)
        path.quadTo(0.84f, 0.50f, 0.90f, 0.36f)
        canvas.drawPath(path, p)
        // 지붕
        path.reset()
        path.moveTo(0.12f, 0.36f); path.lineTo(0.5f, 0.12f); path.lineTo(0.88f, 0.36f)
        canvas.drawPath(path, p)
    }

    private fun book(canvas: Canvas, p: Paint) {
        path.reset()
        path.moveTo(0.5f, 0.24f)
        path.quadTo(0.32f, 0.14f, 0.12f, 0.22f)
        path.lineTo(0.12f, 0.78f)
        path.quadTo(0.32f, 0.70f, 0.5f, 0.80f)
        path.quadTo(0.68f, 0.70f, 0.88f, 0.78f)
        path.lineTo(0.88f, 0.22f)
        path.quadTo(0.68f, 0.14f, 0.5f, 0.24f)
        path.close()
        canvas.drawPath(path, p)
        path.reset()
        path.moveTo(0.5f, 0.24f); path.lineTo(0.5f, 0.80f)
        canvas.drawPath(path, p)
    }

    private fun medal(canvas: Canvas, p: Paint) {
        canvas.drawCircle(0.5f, 0.36f, 0.20f, p)
        path.reset()
        path.moveTo(0.40f, 0.52f); path.lineTo(0.30f, 0.88f); path.lineTo(0.42f, 0.80f)
        path.moveTo(0.60f, 0.52f); path.lineTo(0.70f, 0.88f); path.lineTo(0.58f, 0.80f)
        canvas.drawPath(path, p)
        canvas.drawCircle(0.5f, 0.36f, 0.08f, p)
    }

    private fun gear(canvas: Canvas, p: Paint) {
        canvas.drawCircle(0.5f, 0.5f, 0.24f, p)
        canvas.drawCircle(0.5f, 0.5f, 0.09f, p)
        path.reset()
        for (i in 0 until 8) {
            val a = Math.PI * 2 * i / 8
            val c = cos(a).toFloat()
            val s = sin(a).toFloat()
            path.moveTo(0.5f + c * 0.28f, 0.5f + s * 0.28f)
            path.lineTo(0.5f + c * 0.40f, 0.5f + s * 0.40f)
        }
        canvas.drawPath(path, p)
    }

    // ------------------------------------------------------------------ 메뉴 6종

    private fun character(canvas: Canvas, p: Paint) {
        canvas.drawCircle(0.5f, 0.30f, 0.15f, p)
        path.reset()
        path.moveTo(0.18f, 0.86f)
        path.quadTo(0.20f, 0.52f, 0.5f, 0.52f)
        path.quadTo(0.80f, 0.52f, 0.82f, 0.86f)
        canvas.drawPath(path, p)
    }

    private fun bag(canvas: Canvas, p: Paint) {
        tmp.set(0.20f, 0.34f, 0.80f, 0.88f)
        canvas.drawRoundRect(tmp, 0.06f, 0.06f, p)
        path.reset()
        path.moveTo(0.36f, 0.36f)
        path.quadTo(0.36f, 0.14f, 0.5f, 0.14f)
        path.quadTo(0.64f, 0.14f, 0.64f, 0.36f)
        canvas.drawPath(path, p)
    }

    private fun sparkle(canvas: Canvas, p: Paint) {
        path.reset()
        path.moveTo(0.5f, 0.10f)
        path.quadTo(0.58f, 0.42f, 0.90f, 0.5f)
        path.quadTo(0.58f, 0.58f, 0.5f, 0.90f)
        path.quadTo(0.42f, 0.58f, 0.10f, 0.5f)
        path.quadTo(0.42f, 0.42f, 0.5f, 0.10f)
        path.close()
        canvas.drawPath(path, p)
        canvas.drawCircle(0.5f, 0.5f, 0.06f, p)
    }

    private fun dots(canvas: Canvas, p: Paint) {
        canvas.drawCircle(0.24f, 0.5f, 0.09f, p)
        canvas.drawCircle(0.50f, 0.5f, 0.09f, p)
        canvas.drawCircle(0.76f, 0.5f, 0.09f, p)
    }

    // ------------------------------------------------------------------ 기타

    private fun lines(canvas: Canvas, p: Paint) {
        path.reset()
        path.moveTo(0.16f, 0.28f); path.lineTo(0.84f, 0.28f)
        path.moveTo(0.16f, 0.50f); path.lineTo(0.84f, 0.50f)
        path.moveTo(0.16f, 0.72f); path.lineTo(0.84f, 0.72f)
        canvas.drawPath(path, p)
    }

    private fun close(canvas: Canvas, p: Paint) {
        path.reset()
        path.moveTo(0.26f, 0.26f); path.lineTo(0.74f, 0.74f)
        path.moveTo(0.74f, 0.26f); path.lineTo(0.26f, 0.74f)
        canvas.drawPath(path, p)
    }

    private fun sword(canvas: Canvas, p: Paint) {
        // 날: 끝이 뾰족한 다각형
        path.reset()
        path.moveTo(0.50f, 0.02f)
        path.lineTo(0.58f, 0.13f)
        path.lineTo(0.58f, 0.60f)
        path.lineTo(0.42f, 0.60f)
        path.lineTo(0.42f, 0.13f)
        path.close()
        canvas.drawPath(path, p)
        // 가드 + 손잡이 + 끝장식
        path.reset()
        path.moveTo(0.14f, 0.66f); path.lineTo(0.86f, 0.66f)
        path.moveTo(0.50f, 0.66f); path.lineTo(0.50f, 0.86f)
        canvas.drawPath(path, p)
        canvas.drawCircle(0.50f, 0.91f, 0.045f, p)
    }

    private fun autoArrow(canvas: Canvas, p: Paint) {
        tmp.set(0.16f, 0.16f, 0.84f, 0.84f)
        canvas.drawArc(tmp, 40f, 280f, false, p)
        path.reset()
        path.moveTo(0.78f, 0.10f); path.lineTo(0.86f, 0.30f); path.lineTo(0.64f, 0.30f)
        path.close()
        canvas.drawPath(path, p)
    }

    private fun coin(canvas: Canvas, p: Paint) {
        canvas.drawCircle(0.5f, 0.5f, 0.36f, p)
        canvas.drawCircle(0.5f, 0.5f, 0.22f, p)
    }
}
