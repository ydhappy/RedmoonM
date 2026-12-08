package m.redmoonm.client.res

import org.json.JSONArray
import org.json.JSONObject

/**
 * 아트 카탈로그(CL-09).
 *
 * `assets/art/atlas.json`(시트별 셀 목록)과 `assets/art/atlas-dir.json`(직업별 8방향)을 읽어
 * "어떤 파일이 어디에 있고, 어떤 SHA-256 이어야 하는지"를 담는다. 파일을 실제로 열어 보는 일은
 * [ArtAudit] 가 한다.
 *
 * 카탈로그 버전은 `assets/art/catalog.json` 의 `version` 이다. 원본 `art/atlas.json` 은 배열 형식이라
 * 필드를 끼워 넣을 수 없어서(원본 수정 금지) 버전·기대 앱 버전을 담는 작은 곁파일을 둔다.
 */
data class ArtEntry(
    val sheet: String,
    val file: String,
    val width: Int,
    val height: Int,
    val fileSha256: String?,
)

data class ArtCatalog(
    val version: Int?,
    val entries: List<ArtEntry>,
    val dirClasses: Map<String, List<ArtEntry>>,
    /** 로드에 실패했으면 그 이유(없으면 null). */
    val error: String?,
) {

    val total: Int get() = entries.size + dirClasses.values.sumOf { it.size }

    val sheets: List<String> get() = entries.map { it.sheet }.distinct()

    companion object {
        const val BASE = "art"
        const val ATLAS = "$BASE/atlas.json"
        const val ATLAS_DIR = "$BASE/atlas-dir.json"
        const val CATALOG = "$BASE/catalog.json"
    }
}

object ArtCatalogLoader {

    /** 카탈로그를 읽는다. 파일이 없으면 [ArtCatalog.error] 에 이유를 담아 돌려준다(예외 던지지 않음). */
    fun load(source: AssetSource): ArtCatalog {
        val catalogMeta = readVersion(source)
        val atlasBytes = source.read(ArtCatalog.ATLAS)
            ?: return ArtCatalog(catalogMeta, emptyList(), emptyMap(), "atlas.json 없음")
        val dirBytes = source.read(ArtCatalog.ATLAS_DIR)

        val entries = try {
            parseAtlas(JSONArray(atlasBytes.decodeToString()))
        } catch (e: Exception) {
            return ArtCatalog(catalogMeta, emptyList(), emptyMap(), "atlas.json 해석 실패: ${e.message}")
        }
        val dir = try {
            dirBytes?.let { parseDir(JSONObject(it.decodeToString())) } ?: emptyMap()
        } catch (e: Exception) {
            emptyMap()
        }
        return ArtCatalog(catalogMeta, entries, dir, null)
    }

    private fun readVersion(source: AssetSource): Int? {
        val bytes = source.read(ArtCatalog.CATALOG) ?: return null
        return try {
            JSONObject(bytes.decodeToString()).optInt("version", -1).takeIf { it > 0 }
        } catch (e: Exception) {
            null
        }
    }

    private fun parseAtlas(array: JSONArray): List<ArtEntry> {
        val out = ArrayList<ArtEntry>()
        for (i in 0 until array.length()) {
            val sheet = array.getJSONObject(i)
            val name = sheet.optString("sheet", "sheet$i")
            val cells = sheet.optJSONArray("cells") ?: continue
            for (c in 0 until cells.length()) {
                val cell = cells.getJSONObject(c)
                val file = cell.optString("file", "")
                if (file.isEmpty()) continue
                out.add(
                    ArtEntry(
                        sheet = name,
                        file = "$ART_PREFIX$file",
                        width = cell.optInt("w", 0),
                        height = cell.optInt("h", 0),
                        fileSha256 = cell.optString("fileSha256", "").takeIf { it.isNotEmpty() },
                    ),
                )
            }
        }
        return out
    }

    private fun parseDir(json: JSONObject): Map<String, List<ArtEntry>> {
        val classes = json.optJSONObject("classes") ?: return emptyMap()
        val out = LinkedHashMap<String, List<ArtEntry>>()
        for (key in classes.keys()) {
            val list = classes.optJSONArray(key) ?: continue
            val entries = ArrayList<ArtEntry>(list.length())
            for (i in 0 until list.length()) {
                val cell = list.getJSONObject(i)
                val file = cell.optString("file", "")
                if (file.isEmpty()) continue
                entries.add(
                    ArtEntry(
                        sheet = "dir/$key",
                        file = "$ART_PREFIX$file",
                        width = cell.optInt("w", 0),
                        height = cell.optInt("h", 0),
                        fileSha256 = cell.optString("fileSha256", "").takeIf { it.isNotEmpty() },
                    ),
                )
            }
            out[key] = entries
        }
        return out
    }

    /** atlas.json 의 file 값은 art/ 기준 상대 경로다("tiles/tiles-00.png"). */
    private const val ART_PREFIX = "art/"
}
