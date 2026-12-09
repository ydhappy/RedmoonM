package m.eldarn.client.iso

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * ART-TECH-001 §3 좌표계 — **64×32 다이아몬드(2:1) 아이소메트릭**.
 *
 * 격자 벡터는 (64,0)·(32,16) 이다. 타일 (u,v) 의 다이아몬드 좌상단은
 * `(u-v)*32 - 32, (u+v)*16` 이고, 접지 앵커(타일 중심)는 `(u-v)*32, (u+v)*16 + 16` 이다.
 * 이웃은 NE=(u,v-1) SE=(u+1,v) SW=(u,v+1) NW=(u-1,v) 이고 비트 1·2·4·8 이다.
 *
 * 이 파일은 안드로이드 의존이 없다 — 앱 렌더러와 골든 씬 렌더러, JVM 시험이 같은 식을 쓴다.
 */
object IsoGrid {
    const val TILE_W = 64
    const val TILE_H = 32
    const val HALF_W = 32
    const val HALF_H = 16

    /** 타일 중심(접지 앵커) 오프셋 — 월드 원점 기준. */
    const val ANCHOR_X = 32
    const val ANCHOR_Y = 16

    /** NE=1 · SE=2 · SW=4 · NW=8 (본문 §4.1 · ③ 타일 전이 마스크와 같은 순서). */
    val EDGE_DU = intArrayOf(0, 1, 0, -1)
    val EDGE_DV = intArrayOf(-1, 0, 1, 0)
    val EDGE_BIT = intArrayOf(1, 2, 4, 8)

    /** 깊이 키. 큰 값이 화면 아래(가까움)다. */
    fun depth(u: Float, v: Float): Float = u + v

    /** 타일 다이아몬드 좌상단 x (월드 원점 기준, 배율 1). */
    fun cornerX(u: Float, v: Float): Float = (u - v) * HALF_W - HALF_W

    /** 타일 다이아몬드 좌상단 y (월드 원점 기준, 배율 1). */
    fun cornerY(u: Float, v: Float): Float = (u + v) * HALF_H

    /** 접지 앵커 x — 캐릭터·오브젝트의 발 위치. */
    fun footX(u: Float, v: Float): Float = (u - v) * HALF_W

    /** 접지 앵커 y. */
    fun footY(u: Float, v: Float): Float = (u + v) * HALF_H + HALF_H

    /** 화면 좌표 → 월드 (u,v). 배율·카메라를 제거한 뒤 지면 h=0 에서 푼다. */
    fun unproject(x: Float, y: Float, originX: Float, originY: Float, scale: Float): FloatArray {
        val s = if (scale <= 0f) 1f else scale
        val p = (x - originX) / (HALF_W * s)          // u - v
        val q = (y - originY) / (HALF_H * s)          // u + v  (접지 앵커 기준)
        return floatArrayOf((p + q) / 2f, (q - p) / 2f)
    }

    /** 정수 타일 좌표 → 결정적 해시(0..1). 변형 선택·장식 배치에 쓴다. */
    fun hash01(u: Int, v: Int, seed: Int): Float {
        var h = u * 0x27d4eb2d + v * 0x165667b1 + seed * 0x9e3779b1
        h = h xor (h ushr 15)
        h *= 0x85ebca6b.toInt()
        h = h xor (h ushr 13)
        h *= 0xc2b2ae35.toInt()
        h = h xor (h ushr 16)
        return ((h and 0x7fffffff).toFloat() / 0x7fffffff.toFloat())
    }

    /** 이웃 마스크(비트 1·2·4·8). `same` 이 참이면 같은 값을, 거짓이면 다른 값을 가진 이웃만 켠다. */
    inline fun edgeMask(u: Int, v: Int, same: Boolean = true, test: (Int, Int) -> Boolean): Int {
        var bits = 0
        for (i in 0 until 4) {
            val hit = test(u + EDGE_DU[i], v + EDGE_DV[i])
            if (hit == same) bits = bits or EDGE_BIT[i]
        }
        return bits
    }
}

/**
 * 아이소 카메라. 월드 (camU, camV) 를 화면 (screenCenterX, anchorY) 에 놓는다.
 * 배율 1 은 1080p 설계 좌표(타일 64×32)이고, 기기에서는 [HudGeometry.scale] 을 곱한다.
 */
class IsoCamera(
    var screenCenterX: Float = 0f,
    var anchorY: Float = 0f,
    var scale: Float = 1f,
    var camU: Float = 0f,
    var camV: Float = 0f,
) {
    /** 타일 (u,v) 접지 앵커의 화면 x. */
    fun footX(u: Float, v: Float): Float =
        screenCenterX + ((u - v) - (camU - camV)) * IsoGrid.HALF_W * scale

    /** 타일 (u,v) 접지 앵커의 화면 y. */
    fun footY(u: Float, v: Float): Float =
        anchorY + ((u + v) - (camU + camV)) * IsoGrid.HALF_H * scale

    /** 타일 다이아몬드 좌상단(그리기 원점) — anchor 오프셋을 뺀 값. */
    fun cornerX(u: Float, v: Float): Float = footX(u, v) - IsoGrid.ANCHOR_X * scale

    fun cornerY(u: Float, v: Float): Float = footY(u, v) - IsoGrid.ANCHOR_Y * scale

    /** 화면 좌표 → 월드 타일 좌표(연속). */
    fun unproject(x: Float, y: Float): FloatArray {
        val px = x - screenCenterX
        val py = y - anchorY
        val s = if (scale <= 0f) 1f else scale
        val p = px / (IsoGrid.HALF_W * s) + (camU - camV)
        val q = py / (IsoGrid.HALF_H * s) + (camU + camV)
        return floatArrayOf((p + q) / 2f, (q - p) / 2f)
    }

    /**
     * 화면을 덮는 타일 범위. 아이소에서는 화면 사각형의 네 모서리를 역투영해 u·v 최소/최대를 잡는다.
     * 결과는 `[uMin, uMax, vMin, vMax]` (정수, 바깥 1칸 여유).
     */
    fun visibleRange(width: Int, height: Int): IntArray {
        var uMin = Int.MAX_VALUE
        var uMax = Int.MIN_VALUE
        var vMin = Int.MAX_VALUE
        var vMax = Int.MIN_VALUE
        val xs = floatArrayOf(0f, width.toFloat(), 0f, width.toFloat())
        val ys = floatArrayOf(0f, 0f, height.toFloat(), height.toFloat())
        for (i in 0 until 4) {
            val w = unproject(xs[i], ys[i])
            uMin = minOf(uMin, floor(w[0]).toInt())
            uMax = maxOf(uMax, kotlin.math.ceil(w[0]).toInt())
            vMin = minOf(vMin, floor(w[1]).toInt())
            vMax = maxOf(vMax, kotlin.math.ceil(w[1]).toInt())
        }
        // 다이아몬드 폭(64×32)이 타일 1칸보다 넓어 모서리에서 한 칸이 더 필요하다.
        return intArrayOf(uMin - 1, uMax + 1, vMin - 1, vMax + 1)
    }

    /** 화면 x·y 를 정수 픽셀로 맞춘다(픽셀아트 떨림 방지). */
    fun snapX(v: Float): Int = (v + 0.5f).toInt()

    fun snapY(v: Float): Int = (v + 0.5f).toInt()

    fun scaleOf(v: Float): Int = (v * scale).roundToInt()
}
