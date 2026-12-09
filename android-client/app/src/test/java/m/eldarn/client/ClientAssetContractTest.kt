package m.eldarn.client

import m.eldarn.client.audio.AudioCatalogLoader
import m.eldarn.client.render.MotionClips
import m.eldarn.client.render.MotionState
import m.eldarn.client.render.SkillCatalog
import m.eldarn.client.render.WorldMap
import m.eldarn.client.res.AssetSource
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 예링 님 자산 통합 계약 시험(2026-12-09).
 *
 * 실제 assets 를 읽어 **파일·메타·코드가 서로 맞는지** 본다.
 *  - 오디오: audio.json 5곡/27종, 참조 파일 전부 존재, 스킬→SFX id 가 카탈로그에 있다.
 *  - 모션: 272프레임 파일이 전부 있고 규격(80×120) 메타와 맞는다.
 *  - VFX: 8자산 42프레임.
 *  - 타일: tile-map.json 이 읽히고 지도 3종이 지형을 만든다.
 */
class ClientAssetContractTest {

    private fun assetsDir(): File {
        val candidates = listOf(File("src/main/assets"), File("app/src/main/assets"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("assets 디렉터리를 찾지 못했습니다: ${File(".").absolutePath}")
    }

    @Test
    fun audioCatalogHasFiveBgmAndTwentySevenSfxWithAllFiles() {
        val dir = assetsDir()
        val catalog = AudioCatalogLoader.load(AssetSource.directory(dir))
        assertTrue("audio.json 로드 실패: ${catalog.error}", catalog.loaded)
        assertEquals("BGM 5곡", 5, catalog.bgm.size)
        assertEquals("SFX 27종", 27, catalog.sfx.size)
        assertEquals("파일 누락 0", 0, catalog.missing.size)
        val variants = catalog.sfx.sumOf { it.playableFiles().size }
        println("AUDIO-CONTRACT BGM ${catalog.bgm.size} · SFX ${catalog.sfx.size} · 변형 $variants")
        assertEquals("SFX 변형 82파일", 82, variants)
        for (entry in catalog.entries.values) {
            for (f in entry.playableFiles()) {
                assertTrue("파일 없음: $f", File(dir, f).isFile)
            }
        }
    }

    @Test
    fun everySceneHasItsBgmFile() {
        val catalog = AudioCatalogLoader.load(AssetSource.directory(assetsDir()))
        for (id in listOf("bgm-01-title", "bgm-02-village", "bgm-03-field", "bgm-04-dungeon", "bgm-05-boss")) {
            assertTrue("장면 BGM 없음: $id", catalog.playable(id) != null)
        }
    }

    @Test
    fun skillTableMapsToDeliveredSfxVfxAndIcons() {
        val dir = assetsDir()
        val catalog = AudioCatalogLoader.load(AssetSource.directory(dir))
        val vfxKeys = setOf(
            "melee_slash", "hit_spark", "arrow_shot", "magic_bolt",
            "area_explosion", "heal_aura", "buff_aura", "levelup_pillar",
            // 스킬 전용 팩(2026-12-09): 7종 47프레임
            "shield_bash", "whirlwind", "arrow_rain", "ice_shard",
            "lightning", "stone_skin", "holy_bolt",
        )
        assertEquals("정본 12종", 12, SkillCatalog.ALL.size)
        assertEquals("스킬 id 중복 없음", 12, SkillCatalog.ALL.map { it.id }.toSet().size)
        for (spec in SkillCatalog.ALL) {
            // 1) 아이콘 파일이 존재하고 비어 있지 않다(없는 것은 임시 대체본으로 매핑돼 있다).
            val icon = File(dir, spec.iconFile)
            assertTrue("스킬 ${spec.id}(${spec.code}) 아이콘 없음: ${spec.iconFile}", icon.isFile)
            assertTrue("스킬 ${spec.id} 아이콘 비어 있음", icon.length() > 500)
            // 2) SFX id 가 카탈로그에 있다.
            assertTrue("스킬 SFX 없음: ${spec.id} → ${spec.sfx}", catalog.playable(spec.sfx) != null)
            // 3) VFX 키가 실제 자산에 있다(전용 자산 미납분은 기존 atlas 키로 대체).
            assertTrue("스킬 VFX 없음: ${spec.id} → ${spec.vfx}", spec.vfx in vfxKeys)
        }
        // 파일 인덱스 07(독 해골)은 정본에 없으므로 어떤 스킬도 참조하지 않는다.
        assertTrue("07 은 쓰지 않는다", SkillCatalog.ALL.none { it.iconFile.endsWith("skills-07.png") })
        // 아이콘 미납 2종은 임시 대체로 표시돼 있다.
        assertEquals(setOf("aimed_shot", "judgement_light"),
            SkillCatalog.ALL.filter { it.iconTemporary }.map { it.code }.toSet())
        assertEquals(SkillCatalog.icon(6), SkillCatalog.of(10011)!!.iconFile)
        assertEquals(SkillCatalog.icon(9), SkillCatalog.of(10033)!!.iconFile)
        // 직업별 3종, 정본 id 순서.
        for (cls in 0 until 4) {
            val list = SkillCatalog.forClass(cls)
            assertEquals("직업 $cls 스킬 3종", 3, list.size)
            assertEquals(listOf(10001, 10002, 10003) .map { it + cls * 10 }, list.map { it.id })
        }
        println("SKILL-ICONS " + SkillCatalog.ALL.joinToString { "${it.id}:${it.iconFile.substringAfterLast('/')}${if (it.iconTemporary) "(임시)" else ""}" })
    }

    @Test
    fun motionPackHasAll272FramesAtSpec() {
        val dir = assetsDir()
        val root = File(dir, "art/chars-motion")
        var count = 0
        for (cls in listOf("knight", "archer", "mage", "priest")) {
            for (state in listOf("idle", "walk", "attack", "hit")) {
                val frames = when (state) {
                    "idle" -> 4
                    "walk" -> 6
                    "attack" -> 5
                    else -> 2
                }
                for (d in listOf("down", "left", "up", "right")) {
                    for (f in 0 until frames) {
                        val file = File(root, "$cls/$state/$d-$f.png")
                        assertTrue("모션 프레임 없음: ${file.path}", file.isFile)
                        count++
                    }
                }
            }
        }
        assertEquals("272프레임", 272, count)
        // 규격: 80×120 (PNG 헤더에서 직접 읽는다 — JVM 기본 imageio 미포함 환경 대비)
        val header = File(root, "knight/idle/down-0.png").readBytes()
        val w = ((header[16].toInt() and 0xFF) shl 24) or ((header[17].toInt() and 0xFF) shl 16) or
            ((header[18].toInt() and 0xFF) shl 8) or (header[19].toInt() and 0xFF)
        val h = ((header[20].toInt() and 0xFF) shl 24) or ((header[21].toInt() and 0xFF) shl 16) or
            ((header[22].toInt() and 0xFF) shl 8) or (header[23].toInt() and 0xFF)
        assertEquals(80, w)
        assertEquals(120, h)
        assertEquals(6f, MotionClips.fps(MotionClips.IDLE), 0.01f)
        assertEquals(10f, MotionClips.fps(MotionClips.WALK), 0.01f)
        assertEquals(12f, MotionClips.fps(MotionClips.ATTACK), 0.01f)
        assertEquals(3, MotionClips.hitFrame(MotionClips.ATTACK))
        assertEquals(0, MotionClips.index(MotionClips.ATTACK, 0))
        assertEquals(2, MotionClips.index(MotionClips.ATTACK, 200))
        assertEquals(4, MotionClips.index(MotionClips.ATTACK, 9999))
        assertEquals(2, MotionClips.index(MotionClips.IDLE, 1000))

        // 공격 모션은 12fps 5프레임 = 416.7ms — ATTACK_MS 420ms 안에서 마지막 프레임까지 재생된다.
        // (2026-12-09 김유담 님 지시: 12fps 유지 · ATTACK_MS 320 → 420ms)
        assertEquals(5, MotionClips.frames(MotionClips.ATTACK))
        val attackPlayMs = MotionClips.frames(MotionClips.ATTACK) / MotionClips.fps(MotionClips.ATTACK) * 1000f
        assertEquals(416.7f, attackPlayMs, 0.1f)
        assertEquals(420L, MotionState.ATTACK_MS)
        assertTrue("5프레임 ${attackPlayMs}ms 는 ATTACK_MS ${MotionState.ATTACK_MS}ms 안에 끝난다",
            attackPlayMs <= MotionState.ATTACK_MS)
        assertEquals(4, MotionClips.index(MotionClips.ATTACK, MotionState.ATTACK_MS - 1))
    }

    @Test
    fun vfxPackHasEightClipsWithFortyTwoFrames() {
        val root = File(assetsDir(), "art/vfx")
        var total = 0
        for (key in listOf(
            "melee_slash", "hit_spark", "arrow_shot", "magic_bolt",
            "area_explosion", "heal_aura", "buff_aura", "levelup_pillar",
        )) {
            var n = 0
            while (File(root, "$key/$key-$n.png").isFile) n++
            assertTrue("$key 프레임 없음", n > 0)
            total += n
        }
        assertEquals("VFX 42프레임", 42, total)
        val meta = JSONObject(File(assetsDir(), "art/meta/atlas-vfx.json").readText())
        assertEquals("가산 합성", "add", meta.getJSONObject("melee_slash").optString("blend"))
        assertEquals(18.0, meta.getJSONObject("melee_slash").optDouble("fps"), 0.01)
    }

    @Test
    fun tilemapMetadataIsValidAndMapsProduceTerrain() {
        val json = JSONObject(File(assetsDir(), "art/meta/tile-map.json").readText())
        assertTrue("legend 11종", json.getJSONObject("legend").length() >= 11)
        assertEquals("성벽 총안", 21, json.getJSONObject("wallTop").optInt("tile"))
        for (id in 0 until 32) {
            assertTrue("타일 없음 tiles-$id", File(assetsDir(), "art/tileset/tiles-%02d.png".format(id)).isFile)
        }
        for (mapId in 1..3) {
            val g = WorldMap.ground(mapId)
            assertEquals(WorldMap.W * WorldMap.H, g.size)
            val distinct = g.toSet()
            assertTrue("지도 $mapId 지형 ${distinct.size}종", distinct.size >= 3)
            val decor = WorldMap.decor(mapId)
            assertEquals(WorldMap.W * WorldMap.H, decor.size)
        }
        assertTrue("마을은 광장 석판", WorldMap.ground(1).toSet().contains(WorldMap.PLAZA))
        assertTrue("던전은 용암", WorldMap.ground(3).toSet().contains(WorldMap.LAVA))
        assertTrue("필드는 숲", WorldMap.ground(2).toSet().contains(WorldMap.FOREST))
    }

    @Test
    fun hudKitIsComplete() {
        val dir = File(assetsDir(), "ui/hud")
        assertEquals(4, File(dir, "panels").listFiles { f -> f.name.endsWith(".png") }!!.size)
        assertEquals(12, File(dir, "buttons").listFiles { f -> f.name.endsWith(".png") }!!.size)
        assertEquals(6, File(dir, "widgets/bars").listFiles { f -> f.name.endsWith(".png") }!!.size)
        assertEquals(4, File(dir, "widgets/slots").listFiles { f -> f.name.endsWith(".png") }!!.size)
        assertTrue(File(dir, "hud-kit.json").isFile)
        val kit = JSONObject(File(dir, "hud-kit.json").readText())
        assertEquals("패널 4종", 4, kit.getJSONArray("panels").length())
        assertEquals("버튼 3종 × 4상태", 3, kit.getJSONArray("buttons").length())
        assertEquals("게이지 3종", 3, kit.getJSONArray("bars").length())
        val first = kit.getJSONArray("panels").getJSONObject(0).getJSONObject("nineSlice")
        assertEquals(32, first.optInt("left"))
    }
}
