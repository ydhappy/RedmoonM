package m.eldarn.client.render

/**
 * 전투·스킬 연출 상태(UI 스레드가 쓰고 렌더 스레드가 읽는다).
 * 값은 절대 시각(ms)이라 프레임과 무관하게 같은 애니메이션이 재생된다.
 */
class FxState {
    /** 공격 시작 시각(0이면 없음). */
    @Volatile
    var attackAtMs: Long = 0L

    /** 공격 방향(시계방향 각도: down=0, right=90). */
    @Volatile
    var attackAngleDeg: Float = 90f

    /** 스킬 캐스팅 시작 시각. */
    @Volatile
    var skillAtMs: Long = 0L

    /** 이번에 누른 스킬 칸(0~3). VFX·SFX 선택에 쓴다. */
    @Volatile
    var skillIndex: Int = 0

    /** 스킬 효과가 터지는 월드 좌표(대상 스킬이면 대상 발밑, 자기 스킬이면 내 발밑). */
    @Volatile
    var skillTargetX: Float = Float.NaN

    @Volatile
    var skillTargetY: Float = Float.NaN

    /** 화면 플래시 시작 시각(스킬 발동 0.15초). */
    @Volatile
    var flashAtMs: Long = 0L

    /** 내가 맞은 시각(붉은 플래시 90ms). */
    @Volatile
    var selfHitAtMs: Long = 0L

    fun attack(nowMs: Long, angleDeg: Float) {
        attackAtMs = nowMs
        attackAngleDeg = angleDeg
    }

    fun skill(nowMs: Long, index: Int = 0, targetX: Float = Float.NaN, targetY: Float = Float.NaN) {
        skillAtMs = nowMs
        flashAtMs = nowMs
        skillIndex = index
        skillTargetX = targetX
        skillTargetY = targetY
    }

    fun selfHit(nowMs: Long) {
        selfHitAtMs = nowMs
    }
}
