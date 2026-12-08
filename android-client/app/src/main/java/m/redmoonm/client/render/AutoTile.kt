package m.redmoonm.client.render

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import org.json.JSONObject
import kotlin.math.floor

/**
 * 오토타일 엔진 — 예링 님 `redmoonm-tiles-autotile-v1`(2026-12-09).
 *
 * `autotile-rules.json` 규칙을 그대로 구현한다.
 *  1. **전이(transitions)**: 이 타일과 이웃이 다른 지형이고 그 쌍의 규칙이 있으면 N/E/S/W 같은 지형
 *     비트마스크(1/2/4/8)로 전이 타일을 고른다.
 *  2. **변형(variants)**: 전이가 없으면 `floor(hash2(x,y,7) * 변형수)` 로 변형을 고른다(좌표 해시라
 *     같은 칸은 항상 같은 타일 — 프레임이 흔들리지 않는다).
 *  3. 변환(회전/반전)은 쓰지 않는다(규칙 파일 권고: 변형 4종 이상이면 변환이 오히려 눈에 띈다).
 *
 * 지형 판정은 서버 `world.json` 격자(256×192)를 그대로 쓴다. 팩에 없는 지형(산·절벽·성벽·다리)은
 * 이전 32종 타일셋(`TileRules`)으로 그린다.
 * 채널(강·길 굽이 38장)은 이번 범위에서 쓰지 않는다 — 전이 마스크가 모서리를 처리한다.
 */
class AutoTile(private val assets: AssetManager) {

    class Clip(
        val terrain: String,
        val bitmaps: Array<Bitmap?>,
        /** 전이 규칙: 이 지형이 덮는 상대 지형 이름. */
        val over: String? = null,
    )

    /** 팩 지형 이름. 서버 legend id → 이름. */
    private val byTerrain = HashMap<String, Clip>()
    private val transitions = ArrayList<Clip>()

    /** 장식 스프라이트(발밑 기준). */
    class Decor(
        val name: String,
        val bmp: Bitmap,
        val w: Int,
        val h: Int,
        val blocks: Boolean,
    )

    val decor = ArrayList<Decor>()

    var loaded = false
        private set
    var missing = 0
        private set

    /** 팩이 커버하는 지형 이름. 나머지는 이전 타일셋 폴백. */
    fun clipFor(terrainId: Int): Clip? = byTerrain[terrainName(terrainId)]

    fun transitionsFor(terrainId: Int): List<Clip> {
        val name = terrainName(terrainId) ?: return emptyList()
        return transitions.filter { it.terrain == name }
    }

    fun load(): AutoTile {
        if (loaded) return this
        loaded = true
        val root = try {
            JSONObject(assets.open("art/meta/autotile-rules.json").use { it.readBytes().decodeToString() })
        } catch (e: Exception) {
            Log.w(TAG, "오토타일 규칙 없음 — 이전 타일셋으로 그린다: ${e.message}")
            return this
        }
        root.optJSONObject("variants")?.let { vars ->
            for (key in vars.keys()) {
                val o = vars.optJSONObject(key) ?: continue
                val list = o.optJSONArray("tiles") ?: continue
                val arr = arrayOfNulls<Bitmap>(list.length())
                for (i in 0 until list.length()) {
                    val path = list.optJSONObject(i)?.optString("file") ?: continue
                    val bmp = decode(path)
                    if (bmp == null) {
                        missing++
                        Log.w(TAG, "변형 타일 누락: $path")
                    }
                    arr[i] = bmp
                }
                byTerrain[key] = Clip(key, arr)
            }
        }
        root.optJSONObject("transitions")?.let { tr ->
            for (key in tr.keys()) {
                val o = tr.optJSONObject(key) ?: continue
                val masks = o.optJSONObject("masks") ?: continue
                val arr = arrayOfNulls<Bitmap>(16)
                for (m in 0 until 16) {
                    val path = masks.optJSONObject(m.toString())?.optString("file") ?: continue
                    val bmp = decode(path)
                    if (bmp == null) {
                        missing++
                        Log.w(TAG, "전이 타일 누락: $path (mask $m)")
                    }
                    arr[m] = bmp
                }
                transitions.add(Clip(o.optString("terrain"), arr, o.optString("over")))
            }
        }
        root.optJSONObject("decor")?.optJSONArray("sprites")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val path = o.optString("file")
                val bmp = decode(path) ?: run {
                    missing++
                    Log.w(TAG, "장식 누락: $path")
                    null
                } ?: continue
                decor.add(Decor(o.optString("name"), bmp, o.optInt("w", bmp.width), o.optInt("h", bmp.height), o.optBoolean("blocks", true)))
            }
        }
        Log.i(TAG, "오토타일 준비: 지형 ${byTerrain.size} · 전이 ${transitions.size} · 장식 ${decor.size} · 누락 $missing")
        return this
    }

    private fun decode(path: String): Bitmap? = try {
        assets.open(path).use { BitmapFactory.decodeStream(it) }
    } catch (e: Exception) {
        null
    }

    /**
     * 이 칸에 그릴 타일. 규칙 순서: 전이 → 변형.
     * @return null 이면 팩에 없는 지형(호출측이 이전 타일셋으로 그린다)
     */
    fun tileAt(terrainId: Int, x: Int, y: Int, grid: IntArray, w: Int, h: Int): Bitmap? {
        val name = terrainName(terrainId) ?: return null
        val own = byTerrain[name]
        val nb = IntArray(4)
        val cx = intArrayOf(0, 1, 0, -1)
        val cy = intArrayOf(-1, 0, 1, 0)
        var mask = 0
        for (d in 0 until 4) {
            val nx = x + cx[d]
            val ny = y + cy[d]
            val n = if (nx < 0 || ny < 0 || nx >= w || ny >= h) -1 else grid[ny * w + nx]
            nb[d] = n
            if (n == terrainId) mask = mask or (1 shl d)
        }
        // 1) 전이: 이 지형이 덮는 상대(over) 지형이 이웃에 있으면 마스크 타일
        for (t in transitions) {
            if (t.terrain != name) continue
            val other = t.over?.let { nameToId[it] } ?: continue
            if (nb[0] == other || nb[1] == other || nb[2] == other || nb[3] == other) {
                if (mask != 15) return t.bitmaps[mask]
            }
        }
        // 2) 변형
        if (own == null) return null
        val count = own.bitmaps.size
        if (count == 0) return null
        val v = (hash2(x, y, 7) * count).toInt().coerceIn(0, count - 1)
        return own.bitmaps[v] ?: own.bitmaps.firstOrNull { it != null }
    }

    companion object {
        private const val TAG = "AutoTile"

        /** 서버 legend id → 팩 지형 이름. 팩에 없는 지형은 null(이전 타일셋). */
        fun terrainName(id: Int): String? = when (id) {
            0 -> "sea"
            1 -> "sand"
            2 -> "grass"
            3 -> "forest"
            4 -> "dirt"
            5 -> "river"
            9 -> "ruins"
            14 -> "cobble"   // 마을 광장 석판
            else -> null      // 6 산 · 7 절벽 · 8 성벽 · 10 다리 → 이전 타일셋
        }

        private val nameToId: Map<String, Int> = mapOf(
            "sea" to 0, "sand" to 1, "grass" to 2, "forest" to 3,
            "dirt" to 4, "river" to 5, "ruins" to 9, "cobble" to 14,
        )

        /** 규칙 파일의 hash2: h=(x*374761393+y*668265263+7*...) — 0..1 실수. */
        fun hash2(x: Int, y: Int, salt: Int): Float {
            var h = (x.toLong() * 374761393L + y.toLong() * 668265263L + salt.toLong() * 1442695040888963407L) and 0xFFFFFFFFL
            h = ((h xor (h ushr 13)) * 1274126177L) and 0xFFFFFFFFL
            return ((h xor (h ushr 16)) and 0xFFFFL).toFloat() / 65535f
        }
    }
}
