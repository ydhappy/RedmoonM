package m.redmoonm.client.render

import android.content.res.AssetManager
import android.util.Log
import org.json.JSONObject

/**
 * 서버 시드 `world.json`(아르덴 대륙 256×192) 로더 — 2026-12-09 좌표계 변경 대응.
 *
 * 서버(`origin/server-mvp 2ccff70`)가 16×9 격자에서 **256×192 대륙 격자**로 바뀌었고,
 * 클라이언트는 이동·카메라·미니맵·지형을 모두 이 격자 위에서 계산해야 한다. 그래서 크기·지형·통행·
 * 지역·포털·시작 좌표를 **하드코딩하지 않고 시드에서 읽는다**.
 *
 * 방어: 시드가 없거나 형식이 깨졌으면 [current] 가 null 이 되고, 렌더러는 예전에 만든
 * 48×36 지역 지도로 폴백한다(구버전 서버 16×9 접속 시에도 화면이 죽지 않는다). 폴백 사실은
 * [warning] 에 남기고 앱이 한 번 로그로 알린다.
 */
class WorldData(
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    /** 지형 legend id(0 바다·1 모래·2 풀·3 숲·4 길·5 강·6 산·7 절벽·8 성벽·9 유적·10 다리). */
    val grid: IntArray,
    val walkable: BooleanArray,
    val spawnX: Int,
    val spawnY: Int,
    val regions: List<Region>,
    val portals: List<Portal>,
) {

    data class Region(
        val id: String,
        val name: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val kind: String,
    ) {
        fun contains(tx: Int, ty: Int): Boolean = tx >= x && tx < x + w && ty >= y && ty < y + h
    }

    data class Portal(val id: String, val label: String, val fromX: Int, val fromY: Int, val toRegion: String)

    fun terrainAt(tx: Int, ty: Int): Int {
        if (tx < 0 || ty < 0 || tx >= width || ty >= height) return OUT_OF_WORLD
        return grid[ty * width + tx]
    }

    fun isWalkable(tx: Int, ty: Int): Boolean {
        val t = terrainAt(tx, ty)
        return t in 0 until walkable.size && walkable[t]
    }

    fun regionAt(tx: Int, ty: Int): Region? = regions.firstOrNull { it.contains(tx, ty) }

    fun regionNameAt(tx: Int, ty: Int): String = regionAt(tx, ty)?.name ?: name


    fun portalNear(tx: Int, ty: Int, radius: Int = 2): Portal? =
        portals.firstOrNull { kotlin.math.abs(it.fromX - tx) <= radius && kotlin.math.abs(it.fromY - ty) <= radius }

    /** 서버가 보낸 좌표가 이 격자 밖인가(구버전 16×9 서버 감지). */
    fun isOutside(tx: Int, ty: Int): Boolean = tx < 0 || ty < 0 || tx >= width || ty >= height

    companion object {
        /** 지역 종류 → 한국어 표기(시드 kind 는 영문). */
        fun kindLabel(kind: String): String = when (kind) {
            "village" -> "마을"
            "castle" -> "성"
            "forest" -> "숲"
            "ruins" -> "유적"
            "mountain" -> "산맥"
            "river" -> "강"
            "sea" -> "바다"
            "lake" -> "호수"
            "island" -> "섬"
            else -> kind
        }

        const val OUT_OF_WORLD = -1
        private const val TAG = "WorldData"
        const val PATH = "world/world.json"

        @Volatile
        var current: WorldData? = null
            private set

        /** 마지막 로드 실패 이유(진단용). null 이면 정상. */
        @Volatile
        var warning: String? = null
            private set

        /**
         * 시드를 읽는다. 실패해도 예외를 던지지 않는다 — 폴백 지도로 그린다.
         * @return 성공하면 WorldData, 실패하면 이미 로드된 값(없으면 null)
         */
        fun load(assets: AssetManager): WorldData? {
            current?.let { return it }
            val text = try {
                assets.open(PATH).use { it.readBytes().decodeToString() }
            } catch (e: Exception) {
                warning = "월드 시드 없음($PATH) — 이전 지역 지도로 폴백"
                Log.w(TAG, warning!!)
                return null
            }
            val patchText = try {
                assets.open(PATCH).use { it.readBytes().decodeToString() }
            } catch (_: Exception) {
                null
            }
            return try {
                val parsed = parse(JSONObject(text), patchText?.let { JSONObject(it) })
                current = parsed
                warning = null
                Log.i(TAG, "월드 로드: ${parsed.name} ${parsed.width}×${parsed.height} · 지역 ${parsed.regions.size} · 포털 ${parsed.portals.size}")
                parsed
            } catch (e: Exception) {
                warning = "월드 시드 해석 실패: ${e.message}"
                Log.w(TAG, warning!!)
                null
            }
        }

        const val PATCH = "world/map-plaza.json"

        /** 마을 상세 배치(16×9)를 대륙 좌표 위에 얹는 오프셋 — 서버 `MvpWorld.RegionOffset` 과 같다. */
        const val PATCH_X = 120
        const val PATCH_Y = 134

        /** 마을 배치 문자 → 대륙 지형 id. G 풀 · P 길 · C 광장석판 · S 모래 · F 숲 · W 물 · D 흙길 · T/B 성벽 · R 바위 · X 석판. */
        private fun patchTerrain(ch: Char): Int = when (ch) {
            'G' -> 2
            'P' -> 4
            'C' -> 14
            'S' -> 1
            'F' -> 3
            'W' -> 5
            'D' -> 4
            'T' -> 8
            'B' -> 8
            'R' -> 6
            'X' -> 14
            else -> 2
        }

        fun parse(root: JSONObject, patch: JSONObject? = null): WorldData {
            val size = root.getJSONObject("size")
            val w = size.getInt("w")
            val h = size.getInt("h")
            val rows = root.getJSONArray("grid")
            if (rows.length() != h) throw IllegalStateException("grid 행 ${rows.length()} ≠ size.h $h")
            val grid = IntArray(w * h)
            for (y in 0 until h) {
                val row = rows.getJSONArray(y)
                if (row.length() != w) throw IllegalStateException("grid $y 행 ${row.length()} ≠ size.w $w")
                for (x in 0 until w) grid[y * w + x] = row.getInt(x)
            }
            // 마을 상세 배치를 대륙 격자 위에 덧쓴다(서버가 시작 마을을 이렇게 얹는다).
            patch?.optJSONObject("map")?.let { m ->
                val rows = m.optJSONArray("rows") ?: return@let
                val pw = m.optInt("width", 16)
                val ph = m.optInt("height", 9)
                for (py in 0 until minOf(ph, rows.length())) {
                    val row = rows.optString(py, "")
                    for (px in 0 until minOf(pw, row.length)) {
                        val gx = PATCH_X + px
                        val gy = PATCH_Y + py
                        if (gx in 0 until w && gy in 0 until h) {
                            grid[gy * w + gx] = patchTerrain(row[px])
                        }
                    }
                }
            }

            val walkList = root.optJSONArray("walkable")
            val walkable = BooleanArray(32)
            if (walkList != null) {
                for (i in 0 until walkList.length()) walkable[walkList.getInt(i).coerceIn(0, 31)] = true
            } else {
                for (t in intArrayOf(1, 2, 3, 4, 9, 10)) walkable[t] = true
            }
            val regions = ArrayList<Region>()
            root.optJSONArray("regions")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val r = o.getJSONObject("rect")
                    regions.add(
                        Region(
                            id = o.optString("id", "r$i"),
                            name = o.optString("name", "지역"),
                            x = r.getInt("x"), y = r.getInt("y"), w = r.getInt("w"), h = r.getInt("h"),
                            kind = o.optString("kind", ""),
                        ),
                    )
                }
            }
            val portals = ArrayList<Portal>()
            root.optJSONArray("portals")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val from = o.getJSONObject("from")
                    val to = o.getJSONObject("to")
                    portals.add(
                        Portal(
                            id = o.optString("id", "p$i"),
                            label = o.optString("label", ""),
                            fromX = from.getInt("x"), fromY = from.getInt("y"),
                            toRegion = to.optString("map", ""),
                        ),
                    )
                }
            }
            var sx = w / 2
            var sy = h / 2
            root.optJSONArray("spawns")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    if (o.optString("kind") == "village") {
                        sx = o.getInt("x"); sy = o.getInt("y")
                        return@let
                    }
                }
            }
            return WorldData(
                id = root.optString("id", "world"),
                name = root.optString("name", "아르덴 대륙"),
                width = w, height = h, grid = grid, walkable = walkable,
                spawnX = sx, spawnY = sy, regions = regions, portals = portals,
            )
        }

        /**
         * 서버 좌표가 격자 밖일 때(구버전 16×9 서버) 한 번만 경고한다.
         * 좌표는 그대로 두고 화면만 계속 그린다.
         */
        @Volatile
        private var outOfRangeWarned = false

        fun warnOutOfRange(tx: Float, ty: Float) {
            val w = current ?: return
            if (outOfRangeWarned) return
            if (w.isOutside(tx.toInt(), ty.toInt())) {
                outOfRangeWarned = true
                Log.w(TAG, "서버 좌표 (${tx.toInt()}, ${ty.toInt()}) 가 월드 ${w.width}×${w.height} 밖 — 구버전 서버(16×9)일 수 있다. 좌표는 그대로 그린다.")
            }
        }
    }
}
