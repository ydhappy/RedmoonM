package m.eldarn.client.game

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign

/** 한 번에 보낼 수 있는 이동 타일(서버 `GameWorld.TryMove` 의 maxStep 과 화면 상한이 같다). */
private const val MOVE_TILES_PER_STEP = 8

/** 접근 한 걸음: 어디로 몇 타일 옮기는가. */
data class ApproachStep(val x: Int, val y: Int, val distance: Int)

/** 접근 상태. */
enum class ApproachStatus {
    /** 접근 중이 아니다. */
    NONE,

    /** 아직 2타일 밖 — 다음 걸음을 보낼 수 있다. */
    WALKING,

    /** 2타일 안에 들어왔다 — 상호작용을 보낼 때다. */
    IN_RANGE,

    /** 시간 안에 닿지 못했다 — 안내하고 포기한다. */
    GAVE_UP,
}

/**
 * NPC 탭 → (사거리 밖이면) 걸어가서 상호작용.
 *
 * 서버는 맨해튼 **2타일** 안에서만 `MvpInteract` 를 받는다(`GameCore.Mvp.cs` `MvpInteractRange`).
 * 클라이언트는 지형을 모르므로(서버 `HasWalkablePath` 가 최종 판정) **한 번에 8타일 이내의 직선 이동**을
 * 몇 번 보내고, 스냅샷의 실제 좌표가 2타일 안이 되면 [ApproachStatus.IN_RANGE] 를 준다.
 * 도중에 막히면(지형 거절·몬스터) [timeoutMs] 뒤 [ApproachStatus.GAVE_UP] 으로 끝난다.
 */
class NpcApproach(
    private val timeoutMs: Long = TIMEOUT_MS,
    private val stepIntervalMs: Long = STEP_INTERVAL_MS,
) {

    var pendingNpcId: Int = 0
        private set

    var startedAtMs: Long = 0L
        private set

    private var lastStepAtMs: Long = 0L

    /** 이번 접근에서 보낸 걸음 수(로그·시험용). */
    var steps: Int = 0
        private set

    val active: Boolean get() = pendingNpcId > 0

    /**
     * 탭한 순간. 이미 2타일 안이면 null 을 주고 접근을 시작하지 않는다(호출자가 바로 상호작용한다).
     * 밖이면 첫 걸음을 준다.
     */
    fun begin(npcId: Int, selfX: Int, selfY: Int, npcX: Int, npcY: Int, nowMs: Long): ApproachStep? {
        pendingNpcId = npcId
        startedAtMs = nowMs
        lastStepAtMs = nowMs
        steps = 0
        if (inRange(selfX, selfY, npcX, npcY)) {
            pendingNpcId = 0
            return null
        }
        return nextStep(selfX, selfY, npcX, npcY, nowMs)
    }

    /**
     * 스냅샷마다 부른다. 2타일 안이면 IN_RANGE(접근 종료), 마감이 지났으면 GAVE_UP,
     * 아니면 WALKING + [sendNext] 로 다음 걸음을 보낼지 정한다.
     */
    fun onSnapshot(selfX: Int, selfY: Int, npcX: Int, npcY: Int, nowMs: Long): ApproachStatus {
        if (!active) return ApproachStatus.NONE
        if (inRange(selfX, selfY, npcX, npcY)) {
            pendingNpcId = 0
            return ApproachStatus.IN_RANGE
        }
        if (nowMs - startedAtMs > timeoutMs) {
            pendingNpcId = 0
            return ApproachStatus.GAVE_UP
        }
        return ApproachStatus.WALKING
    }

    /** 다음 걸음. 아직 보내면 안 되는 간격이면 null. */
    fun sendNext(selfX: Int, selfY: Int, npcX: Int, npcY: Int, nowMs: Long): ApproachStep? {
        if (!active) return null
        if (nowMs - lastStepAtMs < stepIntervalMs) return null
        return nextStep(selfX, selfY, npcX, npcY, nowMs)
    }

    fun cancel() {
        pendingNpcId = 0
    }

    private fun nextStep(selfX: Int, selfY: Int, npcX: Int, npcY: Int, nowMs: Long): ApproachStep? {
        val target = approachTile(selfX, selfY, npcX, npcY) ?: return null
        val step = clampStep(selfX, selfY, target[0], target[1])
        lastStepAtMs = nowMs
        steps++
        return step
    }

    /** NPC 에서 맨해튼 [NpcCatalog.INTERACT_RANGE] 타일 떨어진, 지금 위치에서 가장 가까운 칸. */
    private fun approachTile(selfX: Int, selfY: Int, npcX: Int, npcY: Int): IntArray? {
        val dx = selfX - npcX
        val dy = selfY - npcY
        if (dx == 0 && dy == 0) return null
        val range = NpcCatalog.INTERACT_RANGE
        return if (abs(dx) >= abs(dy)) {
            val dir = if (dx < 0) -1 else 1
            intArrayOf(npcX + dir * range, npcY)
        } else {
            val dir = if (dy < 0) -1 else 1
            intArrayOf(npcX, npcY + dir * range)
        }
    }

    /** 한 번에 8타일까지만 움직인다(넘으면 긴 축으로 잘라 낸다). */
    private fun clampStep(selfX: Int, selfY: Int, targetX: Int, targetY: Int): ApproachStep {
        val dx = targetX - selfX
        val dy = targetY - selfY
        val cheb = max(abs(dx), abs(dy))
        if (cheb <= MOVE_TILES_PER_STEP) {
            return ApproachStep(selfX + dx, selfY + dy, cheb)
        }
        return if (abs(dx) >= abs(dy)) {
            ApproachStep(selfX + MOVE_TILES_PER_STEP * dx.sign, selfY, MOVE_TILES_PER_STEP)
        } else {
            ApproachStep(selfX, selfY + MOVE_TILES_PER_STEP * dy.sign, MOVE_TILES_PER_STEP)
        }
    }

    private fun inRange(selfX: Int, selfY: Int, npcX: Int, npcY: Int): Boolean =
        NpcCatalog.canInteract(abs(selfX - npcX) + abs(selfY - npcY))

    companion object {
        /** 6초 — 8타일씩 최대 3번이면 광장 어디서든 닿는다. */
        const val TIMEOUT_MS = 6_000L

        /** 걸음 간격 — 서버 이동은 4타일/초이므로 300ms 면 스냅샷 두어 장을 보고 판단한다. */
        const val STEP_INTERVAL_MS = 300L
    }
}
