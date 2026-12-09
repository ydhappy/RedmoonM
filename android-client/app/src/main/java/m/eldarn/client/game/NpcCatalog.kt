package m.eldarn.client.game

/**
 * MVP 마을 NPC — `seed/mvp/npcs.json` 1:1, `seed/mvp/map-plaza.json` 의 spawns.npcs 좌표와 함께 쓴다.
 *
 * 서버 WorldSnapshot(104)의 `EntitySnapshot` 은 **name 만 주고 npcId 는 주지 않는다**
 * (`EntitySnapshot` 8필드: entityId·kind·name·x·y·hp·maxHp·level). 그래서 상호작용에 필요한
 * `npcId` 는 이 표의 이름으로 되찾는다. 시드의 세 NPC 이름은 서로 다르고 몬스터·플레이어 이름과
 * 겹치지 않는다(중복이 생기면 [byName] 이 null 을 주고 화면은 안내만 한다).
 */
data class NpcDef(
    val id: Int,
    /** 스냅샷 nameplate 와 같은 문자열. */
    val name: String,
    /** seed 의 kind 문자열(shop·quest·talk). */
    val kind: String,
    val dialog: String,
    /** quest NPC 만: seed/mvp/npcs.json 의 npc.quest.id (MvpQuestAccept(69) 에 보낸다). */
    val questId: Int = 0,
)

/** 서버 `MvpNpcKinds`(src/Eldarn.Protocol/Messages/MvpMessages.cs). */
object NpcKind {
    const val SHOP = 0
    const val QUEST = 1
    const val TALK = 2

    fun nameOf(kind: Int): String = when (kind) {
        SHOP -> "상점"
        QUEST -> "임무"
        TALK -> "대화"
        else -> "대화"
    }
}

object NpcCatalog {

    /** `GameCore.Mvp.cs` `MvpInteractRange` — 서버는 맨해튼 2타일 안에서만 상호작용을 받는다. */
    const val INTERACT_RANGE = 2

    val ALL: List<NpcDef> = listOf(
        NpcDef(7001, "상점 상인", "shop", "무엇을 사시겠습니까?"),
        NpcDef(7002, "촌장", "quest", "마을 밖 들늑대가 늘었네. 도와주겠나?", questId = 9001),
        NpcDef(7003, "주민", "talk", "요즘 광장에 사람이 많아졌어요."),
    )

    private val byId: Map<Int, NpcDef> = ALL.associateBy { it.id }

    private val byName: Map<String, NpcDef> = ALL.associateBy { it.name }

    fun byId(id: Int): NpcDef? = byId[id]

    /** 스냅샷 name 으로 NPC 를 찾는다(공백 제거 후 정확히 일치). 없으면 null. */
    fun byName(name: String): NpcDef? = byName[name.trim()]

    /** 스냅샷 엔티티가 NPC 인가 — 서버 `EntityKind.Npc = 2`. */
    fun isNpc(entityKind: Int): Boolean = entityKind == KIND_NPC

    fun isShop(npcId: Int): Boolean = byId(npcId)?.kind == "shop"

    /** 서버 거리 판정과 같은 맨해튼 거리로 대화 가능 여부를 본다. */
    fun canInteract(distanceTiles: Int): Boolean = distanceTiles in 0..INTERACT_RANGE

    /** 서버 `EntityKind.Npc`. 플레이어 0 · 몬스터 1 · NPC 2. */
    const val KIND_NPC = 2
}
