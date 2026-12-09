package m.eldarn.client.render

/**
 * 서버·기존 자산의 몬스터 인덱스 ↔ ART-TECH-001 ② 납품 순서 대응.
 *
 * 기존 자산(`art/monsters/monsters-00..04`)과 표시 배율표의 순서는
 * 0 들늑대 · 1 해골 병사 · 2 풀슬라임 · 3 오크 투사 · 4 돌 골렘 이고,
 * ② 납품 표([m.eldarn.client.iso.Tech001Tables.MON_KEYS])는
 * 0 풀슬라임 · 1 들늑대 · 2 해골 병사 · 3 오크 투사 · 4 돌 골렘 순서다.
 */
object Tech001Monsters {

    /** 기존 인덱스 → ② 인덱스. */
    private val TO_TECH = intArrayOf(1, 2, 0, 3, 4)

    /** ② 인덱스 → 기존 인덱스(골든 씬·검증 대조용). */
    private val TO_LEGACY = intArrayOf(2, 0, 1, 3, 4)

    fun techIndexOf(legacyIndex: Int): Int =
        TO_TECH[((legacyIndex % 5) + 5) % 5]

    fun legacyIndexOf(techIndex: Int): Int =
        TO_LEGACY[((techIndex % 5) + 5) % 5]

    /** 표시 배율표의 비율(캐릭터 12.5% 는 별도). */
    fun displayRatio(techIndex: Int): Float =
        EntityScale.MONSTER_RATIO[legacyIndexOf(techIndex)]

    /** 1080 기준 표시 신체 높이(px). */
    fun displayHeight(techIndex: Int): Int =
        EntityScale.monsterHeight(legacyIndexOf(techIndex))
}
