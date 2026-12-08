package m.redmoonm.client.render

/**
 * 직업별 스킬 4칸(클라이언트 표시용).
 *
 * 서버 스킬 시스템은 v2라 지금은 **연출 계약**만 고정한다. 각 스킬은
 *  - `vfx`: 팩의 VFX 키(melee_slash·hit_spark·arrow_shot·magic_bolt·area_explosion·heal_aura·buff_aura)
 *  - `sfx`: `audio.json` 의 SFX id (SFX-19~25 매핑, 팩 audio.json `skills[].fx` 와 동일)
 * 를 갖는다. 이름은 자체 작명표(원작 스킬명 사용 안 함).
 */
data class SkillSpec(
    val id: String,
    val name: String,
    val vfx: String,
    val sfx: String,
)

object SkillSet {

    private val knight = listOf(
        SkillSpec("wd-slash", "검격", "melee_slash", "sfx-02-swing"),
        SkillSpec("wd-heavy", "강타", "melee_slash", "sfx-03-hit"),
        SkillSpec("wd-shield", "방패 밀치기", "hit_spark", "sfx-03-hit"),
        SkillSpec("wd-oath", "성전의 맹세", "buff_aura", "sfx-25-aura"),
    )
    private val archer = listOf(
        SkillSpec("ar-aim", "조준 사격", "arrow_shot", "sfx-19-arrow"),
        SkillSpec("ar-rain", "화살 세례", "arrow_shot", "sfx-19-arrow"),
        SkillSpec("ar-dash", "질주", "buff_aura", "sfx-25-aura"),
        SkillSpec("ar-pierce", "관통 사격", "arrow_shot", "sfx-19-arrow"),
    )
    private val mage = listOf(
        SkillSpec("mg-fire", "화염구", "area_explosion", "sfx-21-explosion"),
        SkillSpec("mg-ice", "얼음 파편", "magic_bolt", "sfx-22-ice"),
        SkillSpec("mg-thunder", "번개 창", "magic_bolt", "sfx-23-thunder"),
        SkillSpec("mg-ward", "마력 보호막", "buff_aura", "sfx-25-aura"),
    )
    private val priest = listOf(
        SkillSpec("pr-judge", "심판의 빛", "magic_bolt", "sfx-20-bolt"),
        SkillSpec("pr-heal", "치유", "heal_aura", "sfx-24-heal"),
        SkillSpec("pr-aura", "성스러운 오라", "buff_aura", "sfx-25-aura"),
        SkillSpec("pr-clean", "정화", "heal_aura", "sfx-24-heal"),
    )

    private val table = listOf(knight, archer, mage, priest)

    fun of(classIndex: Int, slot: Int): SkillSpec {
        val list = table[classIndex.coerceIn(0, table.size - 1)]
        return list[slot.coerceIn(0, list.size - 1)]
    }

    /** 기본 공격 연출(직업별). */
    fun attackVfx(classIndex: Int): String = when (classIndex) {
        1 -> "arrow_shot"
        2 -> "magic_bolt"
        else -> "melee_slash"
    }

    fun attackSfx(classIndex: Int): String = when (classIndex) {
        1 -> "sfx-19-arrow"
        2 -> "sfx-20-bolt"
        else -> "sfx-02-swing"
    }
}
