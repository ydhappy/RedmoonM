package m.eldarn.client.game

import m.eldarn.client.protocol.MvpNpcDialogMsg

/**
 * NPC 대화 팝업이 할 수 있는 일. 서버가 주는 선택지 **문구**로 정해진다
 * (`GameCore.Mvp.cs` 가 kind 별로 넣는 options: \"상점 열기\"·\"닫기\"·\"퀘스트 수락\"·\"완료됨\").
 */
enum class NpcDialogAction { SHOP_OPEN, QUEST_ACCEPT, CLOSE, NONE }

/**
 * `MvpNpcDialog(146)` 하나를 화면이 그릴 수 있는 모양으로 굳힌 값(불변).
 * 팝업은 이 값만 보고 그리고, 누른 선택지는 [actionAt] 이 정한다.
 */
class NpcDialogState(
    val npcId: Int,
    val kind: Int,
    val name: String,
    val text: String,
    val options: List<String>,
) {

    val isShop: Boolean get() = kind == NpcKind.SHOP

    val kindLabel: String get() = NpcKind.nameOf(kind)

    fun actionAt(index: Int): NpcDialogAction {
        val option = options.getOrNull(index) ?: return NpcDialogAction.CLOSE
        return actionOf(option, kind)
    }

    /** 선택지 문구 → 동작. 서버 문구가 바뀌면 [NpcDialogAction.NONE] 으로 떨어져 안내만 한다. */
    fun actionOf(option: String, kind: Int): NpcDialogAction {
        val text = option.trim()
        return when {
            text.startsWith("상점") -> NpcDialogAction.SHOP_OPEN
            text.startsWith("퀘스트") -> NpcDialogAction.QUEST_ACCEPT
            text.startsWith("닫기") -> NpcDialogAction.CLOSE
            text.startsWith("완료") -> NpcDialogAction.NONE
            else -> NpcDialogAction.NONE
        }
    }

    /** 미리보기용: 팝업 본문을 한 줄로. (로그·시험에서 쓴다) */
    fun summary(): String = "[$kindLabel] $name · $text"

    companion object {
        fun of(msg: MvpNpcDialogMsg): NpcDialogState =
            NpcDialogState(msg.npcId, msg.kind, msg.name, msg.text, msg.options)
    }
}
