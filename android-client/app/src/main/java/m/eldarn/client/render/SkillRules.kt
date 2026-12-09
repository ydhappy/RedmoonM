package m.eldarn.client.render

import m.eldarn.client.game.RenderEntity
import m.eldarn.client.game.SelfInfo
import m.eldarn.client.game.manhattan

/**
 * 스킬을 지금 쓸 수 있는가 — 순수 판정(화면·시험 공용).
 *
 * 거리는 **맨해튼(|dx|+|dy|)** 이다 — 서버 `Entity.DistanceTo` 와 같은 값이라야
 * 화면이 "사거리 안"이라고 보여 준 대상을 서버가 거절하지 않는다.
 *
 * 서버가 최종 판정자다(`MvpUseSkill` 68). 여기서는 **보내기 전에 걸러 내는** 용도로만 쓰고,
 * 서버가 거절하면 그 문구(`ErrorResult`)를 화면에 그대로 띄운다.
 */
enum class CastBlock {
    NONE,

    /** 아직 월드에 들어오지 않았다. */
    NOT_IN_WORLD,

    /** 쓰러진 상태 — 부활 전에는 아무 스킬도 나가지 않는다. */
    DEAD,

    /** 아직 재사용 대기 중. */
    COOLDOWN,

    /** MP 가 모자란다. */
    NOT_ENOUGH_MP,

    /** 대상이 없거나 이미 죽었다. */
    NO_TARGET,

    /** 사거리 밖. */
    OUT_OF_RANGE,
}

/** 판정 결과 — 막힌 이유와, 그 이유를 화면에 보여 줄 문장. */
data class CastCheck(val block: CastBlock, val distance: Int = 0) {
    val allowed: Boolean get() = block == CastBlock.NONE
}

object SkillRules {

    /**
     * @param cooldownReadyAtMs 그 스킬이 다시 준비되는 절대 시각(ms). 0 이면 준비됨.
     */
    fun check(
        spec: SkillSpec,
        self: SelfInfo?,
        target: RenderEntity?,
        nowMs: Long,
        cooldownReadyAtMs: Long,
        inWorld: Boolean,
        dead: Boolean,
    ): CastCheck {
        if (!inWorld || self == null) return CastCheck(CastBlock.NOT_IN_WORLD)
        if (dead || self.hp <= 0) return CastCheck(CastBlock.DEAD)
        if (spec.mpCost > 0 && self.mp < spec.mpCost) return CastCheck(CastBlock.NOT_ENOUGH_MP)
        if (cooldownReadyAtMs > nowMs) return CastCheck(CastBlock.COOLDOWN)

        if (spec.needsTarget) {
            if (target == null || target.hp <= 0) return CastCheck(CastBlock.NO_TARGET)
            val distance = manhattan(self.mover.toX, self.mover.toY, target.mover.toX, target.mover.toY)
            if (distance > spec.rangeTiles) return CastCheck(CastBlock.OUT_OF_RANGE, distance)
            return CastCheck(CastBlock.NONE, distance)
        }
        return CastCheck(CastBlock.NONE)
    }

    /**
     * 대상 없는 스킬의 targetId(0 = 자기 자신). 범위기는 서버가 시전자 좌표로 대상을 찾으므로 0을 보낸다.
     */
    fun targetIdOf(spec: SkillSpec, target: RenderEntity?): Int = when {
        spec.onSelf || spec.isAoe -> 0
        else -> target?.id ?: 0
    }

    /** 화면에 띄울 한국어 한 줄. 막히지 않았으면 null. */
    fun message(check: CastCheck, spec: SkillSpec, target: RenderEntity?): String? = when (check.block) {
        CastBlock.NONE -> null
        CastBlock.NOT_IN_WORLD -> "아직 월드에 들어오지 않았다"
        CastBlock.DEAD -> "쓰러진 상태에서는 스킬을 쓸 수 없다"
        CastBlock.COOLDOWN -> "${spec.name} · 아직 숨을 고르는 중이다"
        CastBlock.NOT_ENOUGH_MP -> "${spec.name} · 마나가 모자란다 (필요 ${spec.mpCost})"
        CastBlock.NO_TARGET -> "${spec.name} · 먼저 대상을 고른다"
        CastBlock.OUT_OF_RANGE -> "${spec.name} · ${check.distance}타일 · 사거리 ${spec.rangeTiles}타일 밖이다"
    }
}
