package m.eldarn.client.game

/**
 * 네 갈래 직업 — 서버 MVP 프로필(seed/mvp/classes.json)의 4직업과 1:1 이다.
 *
 * | id | 서버 code | 이름        | 무기   |
 * |----|-----------|-------------|--------|
 * | 0  | knight    | 무쇠성 기사 | 검     |
 * | 1  | archer    | 숲 궁수     | 활     |
 * | 2  | mage      | 유적 술사   | 지팡이 |
 * | 3  | priest    | 호수 사제   | 성표   |
 *
 * 서버는 이 네 값만 생성·입장을 받는다(`ClassCatalog` 4종 교체, 그 외 `BadRequest`).
 * 이름은 자체 작명이며, 화면·문서 모두 이 이름을 쓴다.
 */
data class CharacterClass(
    val id: Int,
    val name: String,
    val role: String,
    val motto: String,
    val color: Int,
    val unlocked: Boolean,
)

object Classes {

    val ALL: List<CharacterClass> = listOf(
        CharacterClass(
            0, "무쇠성 기사", "성문을 지키는 자 · 검과 방패",
            "무쇠성의 문은 닫히지 않는다. 지키는 자가 서 있는 한.", 0xFFB8845A.toInt(), true,
        ),
        CharacterClass(
            1, "숲 궁수", "숲의 눈 · 활",
            "숲은 발소리를 기억한다.", 0xFF8EA36A.toInt(), true,
        ),
        CharacterClass(
            2, "유적 술사", "유적의 언어 · 지팡이",
            "유적의 글자는 읽는 자를 바꾼다.", 0xFF7E86B0.toInt(), true,
        ),
        CharacterClass(
            3, "호수 사제", "호수의 기도 · 성표",
            "호수는 죄를 씻지 않는다. 다만 미룬다.", 0xFF9AA79C.toInt(), true,
        ),
    )

    fun of(id: Int): CharacterClass? = ALL.firstOrNull { it.id == id }

    fun nameOf(id: Int): String = of(id)?.name ?: "이름 없는 길 ($id)"

    fun colorOf(id: Int): Int = of(id)?.color ?: 0xFF8B96AD.toInt()

    /** 캐릭터 목록·생성 화면이 쓰는 기본 선택(무쇠성 기사). */
    const val DEFAULT_ID = 0
}
