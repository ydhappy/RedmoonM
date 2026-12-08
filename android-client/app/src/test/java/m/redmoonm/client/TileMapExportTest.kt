package m.redmoonm.client

import m.redmoonm.client.render.TileRules
import m.redmoonm.client.render.WorldMap
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 지형 렌더 입력을 그대로 내보낸다(프리뷰 합성용).
 *
 * 프리뷰 PNG 는 Kotlin 렌더러와 **같은 타일 선택 결과**를 써야 한다. 그래서 이 시험이
 * `WorldMap` 격자에 `tile-map.json` 규칙을 적용한 결과(타일 id·변환)를 파일로 남기고,
 * `work/redmoon/preview/render_ingame.py` 가 그 파일만 읽어 그린다(좌표 추정 금지).
 */
class TileMapExportTest {

    private fun assetsDir(): File {
        val candidates = listOf(File("src/main/assets"), File("app/src/main/assets"))
        return candidates.firstOrNull { it.isDirectory } ?: error("assets 없음")
    }

    @Test
    fun exportContinentGridFromSeed() {
        val assets = assetsDir()
        val world = m.redmoonm.client.render.WorldData.parse(
            JSONObject(File(assets, "world/world.json").readText()),
            JSONObject(File(assets, "world/map-plaza.json").readText()),
        )
        val rules = TileRules.parse(JSONObject(File(assets, "art/meta/tile-map.json").readText()))
        val outDir = File("build/tilemap-export").apply { mkdirs() }
        val sb = StringBuilder(world.width * world.height * 12)
        sb.append("# mapId=0 w=${world.width} h=${world.height} format=tx,ty,tileId,transform,decor,terrain\n")
        for (ty in 0 until world.height) {
            for (tx in 0 until world.width) {
                val terrain = world.grid[ty * world.width + tx]
                val (id, tr) = rules.tileIdAt(terrain, tx, ty, world.grid, world.width, world.height)
                sb.append(tx).append(',').append(ty).append(',').append(id).append(',').append(tr)
                    .append(",0,").append(terrain).append('\n')
            }
        }
        File(outDir, "map0.csv").writeText(sb.toString())
        println("CONTINENT-EXPORT ${world.width}x${world.height} → ${outDir.absolutePath}/map0.csv")
    }

    @Test
    fun exportTileSelectionForEveryMap() {
        val assets = assetsDir()
        val rules = TileRules.parse(JSONObject(File(assets, "art/meta/tile-map.json").readText()))
        val outDir = File("build/tilemap-export").apply { mkdirs() }
        var totalCells = 0
        for (mapId in 1..3) {
            val ground = WorldMap.ground(mapId)
            val decor = WorldMap.decor(mapId)
            val sb = StringBuilder(ground.size * 12)
            sb.append("# mapId=$mapId w=${WorldMap.W} h=${WorldMap.H} format=tx,ty,tileId,transform,decor,terrain\n")
            for (ty in 0 until WorldMap.H) {
                for (tx in 0 until WorldMap.W) {
                    val (id, tr) = rules.tileIdAt(ground[ty * WorldMap.W + tx], tx, ty, ground, WorldMap.W, WorldMap.H)
                    sb.append(tx).append(',').append(ty).append(',').append(id).append(',').append(tr)
                        .append(',').append(decor[ty * WorldMap.W + tx])
                        .append(',').append(ground[ty * WorldMap.W + tx]).append('\n')
                    totalCells++
                }
            }
            File(outDir, "map$mapId.csv").writeText(sb.toString())
        }
        assertTrue(totalCells == 3 * WorldMap.W * WorldMap.H)
        println("TILEMAP-EXPORT ${outDir.absolutePath} ($totalCells 셀)")
    }
}
