package m.redmoonm.client.game

/**
 * 직업 표 (9종). 이름·역할은 저장소 `seed/classes.json` 의 자체 작명 명칭을 그대로 쓴다.
 * v1 서버는 class 0~2 만 생성 허용하므로(GameCore.CreateCharacterAsync 의 `request.Class > 2` 가드)
 * 3~8 은 잠금 표시만 하고 선택할 수 없다. 서버가 열리면 unlocked 값만 바꾸면 된다.
 */
data class CharacterClass(
    val id: Int,
    val name: String,
    val role: String,
    val color: Int,
    val unlocked: Boolean,
)

object Classes {

    val ALL: List<CharacterClass> = listOf(
        CharacterClass(0, "창병", "근접 딜탱 · 근력15 기골15", 0xFFD9694A.toInt(), true),
        CharacterClass(1, "검사", "근접 딜러 · 근력15 기골13", 0xFFE0B354.toInt(), true),
        CharacterClass(2, "총잡이", "원거리 딜러 · 근력14 민첩12", 0xFF9AA6B2.toInt(), true),
        CharacterClass(3, "궁수", "원거리 민첩형 · 민첩20", 0xFF6FBF8B.toInt(), false),
        CharacterClass(4, "술사", "정신형 힐러 · 정신20", 0xFF7D8CF0.toInt(), false),
        CharacterClass(5, "주술사", "정신형 디버퍼 · 정신15 민첩13", 0xFFB583D8.toInt(), false),
        CharacterClass(6, "균형형", "균형 딜러 · 4스탯12", 0xFF5FB3C9.toInt(), false),
        CharacterClass(7, "마법 근접", "마법 근접 딜러 · 정신18 기골12", 0xFFD97FB0.toInt(), false),
        CharacterClass(8, "다무기", "다무기 딜러 · 근력14 민첩14", 0xFFC0C86A.toInt(), false),
    )

    fun of(id: Int): CharacterClass? = ALL.firstOrNull { it.id == id }

    fun nameOf(id: Int): String = of(id)?.name ?: "직업 $id"

    fun colorOf(id: Int): Int = of(id)?.color ?: 0xFF8B96AD.toInt()

    /** v1에서 고를 수 있는 직업만. */
    val SELECTABLE: List<CharacterClass> = ALL.filter { it.unlocked }
}
