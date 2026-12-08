package m.redmoonm.client.render

/**
 * 스킬 정본 12종(v4 시드) + 아이콘 파일 **명시적 매핑**.
 *
 * 왜 표로 박는가: 예링 님 감사(2026-12-09)에서 `art/skills/skills-00~11.png` 12장 중 **10장의 파일
 * 인덱스가 정본 스킬 순서와 다르다**는 것이 확인됐다. 파일 인덱스로 매핑하면 엉뚱한 아이콘이 뜬다.
 * 그래서 "파일 내용 ↔ 스킬" 대응을 아래 표에 고정하고, 코드는 이 표만 본다.
 *
 * 파일(정규화본 `ui/icons/skills/skills-XX.png`, 64×64 RGBA, 알파0 RGB=0):
 *   00 slash · 01 shield_bash · 02 fireball · 03 ice_shard · 04 lightning · 05 heal
 *   06 arrow_rain · 07 (독 해골 — 정본 12종에 없음, **쓰지 않는다**) · 08 whirlwind
 *   09 holy_aura · 10 stone_skin(v4 미사용) · 11 sprint
 *
 * 아이콘 미납 2종(10011 aimed_shot · 10033 judgement_light)은 다음 팩에서 온다. 그때까지
 * 비슷한 계열 아이콘으로 **임시 대체**한다(빈칸 금지). 교체 시 `iconFile`만 바꾸면 된다.
 */
data class SkillSpec(
    val id: Int,
    val code: String,
    val name: String,
    val iconFile: String,
    /** 임시 대체 아이콘인가(정규 아이콘 미납). */
    val iconTemporary: Boolean,
    val vfx: String,
    val sfx: String,
    val loop: Boolean = false,
)

object SkillCatalog {

    /** 스킬 아이콘 디렉터리(정규화본). */
    const val ICON_DIR = "ui/icons/skills"

    fun icon(index: Int): String = "$ICON_DIR/skills-%02d.png".format(index)

    // 파일 인덱스 → 스킬(감사 결과표). 07 은 정본에 없어 쓰지 않는다.
    private const val ICON_SLASH = 0
    private const val ICON_SHIELD_BASH = 1
    private const val ICON_FIREBALL = 2
    private const val ICON_ICE_SHARD = 3
    private const val ICON_LIGHTNING = 4
    private const val ICON_HEAL = 5
    private const val ICON_ARROW_RAIN = 6
    private const val ICON_WHIRLWIND = 8
    private const val ICON_HOLY_AURA = 9
    private const val ICON_SPRINT = 11

    val ALL: List<SkillSpec> = listOf(
        // 기사
        SkillSpec(10001, "slash", "강타", icon(ICON_SLASH), false, "melee_slash", "sfx-02-swing"),
        SkillSpec(10002, "shield_bash", "방패 밀치기", icon(ICON_SHIELD_BASH), false, "shield_bash", "sfx-02-swing"),
        SkillSpec(10003, "whirlwind", "회전 베기", icon(ICON_WHIRLWIND), false, "whirlwind", "sfx-02-swing"),
        // 궁수
        // TODO(skill-icon): aimed_shot 전용 아이콘 미납 → arrow_rain 아이콘 임시 사용. 다음 아이콘 팩에서 교체.
        SkillSpec(10011, "aimed_shot", "조준 사격", icon(ICON_ARROW_RAIN), true, "arrow_shot", "sfx-19-arrow"),
        SkillSpec(10012, "arrow_rain", "화살 세례", icon(ICON_ARROW_RAIN), false, "arrow_rain", "sfx-19-arrow"),
        SkillSpec(10013, "sprint", "질주", icon(ICON_SPRINT), false, "buff_aura", "sfx-25-aura"),
        // 마법사
        SkillSpec(10021, "fireball", "화염구", icon(ICON_FIREBALL), false, "magic_bolt", "sfx-20-bolt"),
        SkillSpec(10022, "ice_shard", "얼음 파편", icon(ICON_ICE_SHARD), false, "ice_shard", "sfx-22-ice"),
        SkillSpec(10023, "lightning", "번개 창", icon(ICON_LIGHTNING), false, "lightning", "sfx-23-thunder"),
        // 사제
        SkillSpec(10031, "heal", "치유", icon(ICON_HEAL), false, "heal_aura", "sfx-24-heal"),
        SkillSpec(10032, "holy_aura", "성스러운 오라", icon(ICON_HOLY_AURA), false, "buff_aura", "sfx-25-aura"),
        // TODO(skill-icon): judgement_light 전용 아이콘 미납 → holy_aura 아이콘 임시 사용. 다음 아이콘 팩에서 교체.
        SkillSpec(10033, "judgement_light", "심판의 빛", icon(ICON_HOLY_AURA), true, "holy_bolt", "sfx-20-bolt"),
    )

    private val byId: Map<Int, SkillSpec> = ALL.associateBy { it.id }

    fun of(id: Int): SkillSpec? = byId[id]

    /** 직업(0 기사·1 궁수·2 마법사·3 사제) → 정본 스킬 3종. */
    fun forClass(classIndex: Int): List<SkillSpec> {
        val base = 10001 + classIndex.coerceIn(0, 3) * 10
        return listOf(base, base + 1, base + 2).mapNotNull { byId[it] }
    }

    /** 기본 공격 연출(VFX). */
    fun attackVfx(classIndex: Int): String = when (classIndex) {
        1 -> "arrow_shot"
        else -> "melee_slash"
    }

    /** 기본 공격 소리. */
    fun attackSfx(classIndex: Int): String = when (classIndex) {
        1 -> "sfx-19-arrow"
        3 -> "sfx-20-bolt"
        else -> "sfx-02-swing"
    }
}
