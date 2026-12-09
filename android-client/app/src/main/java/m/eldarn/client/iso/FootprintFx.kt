package m.eldarn.client.iso

import kotlin.math.max
import kotlin.math.min

/**
 * 이동 잔효과 — 발자국 · 먼지 · 잔상.
 *
 * 정본 이동속도 [m.eldarn.client.game.MoveSpeed.TILES_PER_SECOND] = 4.0타일/초(1타일 250ms)에서
 * 한 걸음이 2타일이므로, 걷기만 해도 초당 2개의 발자국이 남는다. 달리기·회피는 먼지와 잔상을 더한다.
 *
 * 순수 Kotlin — 좌표는 월드 타일 단위(u,v)이고, 그리는 위치 계산은 렌더러([IsoCamera])가 한다.
 * 모든 입자는 풀에서 재사용한다(프레임당 할당 0).
 */
class FootprintFx(
    private val maxPrints: Int = 40,
    private val maxPuffs: Int = 28,
    private val maxGhosts: Int = 10,
) {

    class Print {
        var active = false
        var u = 0f
        var v = 0f
        var dir = 0
        var bornMs = 0L
        var lifeMs = 2_400L
        /** 왼발/오른발 — 발자국을 살짝 좌우로 어긋나게 찍는다. */
        var side = 1
    }

    class Puff {
        var active = false
        var u = 0f
        var v = 0f
        var bornMs = 0L
        var lifeMs = 620L
        var size = 1f
        var driftU = 0f
        var driftV = 0f
    }

    class Ghost {
        var active = false
        var u = 0f
        var v = 0f
        var dir = 0
        var motion = 2          // Motion.RUN
        var frame = 0
        var bornMs = 0L
        var lifeMs = 240L
        var alpha = 0.34f
    }

    val prints = Array(maxPrints) { Print() }
    val puffs = Array(maxPuffs) { Puff() }
    val ghosts = Array(maxGhosts) { Ghost() }

    private var printCursor = 0
    private var puffCursor = 0
    private var ghostCursor = 0
    private var lastGhostMs = 0L

    var printedTotal = 0L
        private set
    var puffTotal = 0L
        private set
    var ghostTotal = 0L
        private set

    /** 발이 땅에 닿았다. 걷기=발자국, 달리기=발자국+먼지. */
    fun onStep(u: Float, v: Float, dir: Int, nowMs: Long, running: Boolean) {
        val p = prints[printCursor]
        printCursor = (printCursor + 1) % prints.size
        p.active = true
        p.u = u
        p.v = v
        p.dir = dir
        p.bornMs = nowMs
        p.lifeMs = if (running) 1_600L else 2_400L
        p.side = if (p.side == 1) -1 else 1
        printedTotal++
        if (running) {
            puff(u, v, nowMs, 1.15f)
            maybeGhost(u, v, dir, nowMs, 1.05f)
        }
    }

    /** 회피(대시) — 발밑 먼지와 잔상. */
    fun onDodge(u: Float, v: Float, dir: Int, nowMs: Long, motion: Int, frame: Int) {
        puff(u, v, nowMs, 1.5f)
        puff(u, v, nowMs, 1.0f)
        val g = ghosts[ghostCursor]
        ghostCursor = (ghostCursor + 1) % ghosts.size
        g.active = true
        g.u = u
        g.v = v
        g.dir = dir
        g.motion = motion
        g.frame = frame
        g.bornMs = nowMs
        g.lifeMs = 300L
        g.alpha = 0.45f
        ghostTotal++
    }

    /** 착지·정지 — 먼지 한 줌. */
    fun onLand(u: Float, v: Float, nowMs: Long) = puff(u, v, nowMs, 1.2f)

    fun puff(u: Float, v: Float, nowMs: Long, size: Float) {
        val p = puffs[puffCursor]
        puffCursor = (puffCursor + 1) % puffs.size
        p.active = true
        p.u = u
        p.v = v
        p.bornMs = nowMs
        p.lifeMs = 620L
        p.size = size
        p.driftU = (IsoGrid.hash01((u * 10).toInt(), (v * 10).toInt(), 7) - 0.5f) * 0.30f
        p.driftV = (IsoGrid.hash01((u * 10).toInt(), (v * 10).toInt(), 11) - 0.5f) * 0.30f
        puffTotal++
    }

    private fun maybeGhost(u: Float, v: Float, dir: Int, nowMs: Long, alpha: Float) {
        if (nowMs - lastGhostMs < GHOST_MIN_MS) return
        lastGhostMs = nowMs
        val g = ghosts[ghostCursor]
        ghostCursor = (ghostCursor + 1) % ghosts.size
        g.active = true
        g.u = u
        g.v = v
        g.dir = dir
        g.motion = 2
        g.frame = 0
        g.bornMs = nowMs
        g.lifeMs = 240L
        g.alpha = alpha * 0.34f
        ghostTotal++
    }

    /** 만료 처리(프레임 1회). */
    fun update(nowMs: Long) {
        for (p in prints) if (p.active && nowMs - p.bornMs >= p.lifeMs) p.active = false
        for (p in puffs) if (p.active && nowMs - p.bornMs >= p.lifeMs) p.active = false
        for (g in ghosts) if (g.active && nowMs - g.bornMs >= g.lifeMs) g.active = false
    }

    fun printAlpha(p: Print, nowMs: Long): Float {
        val t = (nowMs - p.bornMs).toFloat() / p.lifeMs
        return (1f - t).coerceIn(0f, 1f) * 0.5f
    }

    fun puffAlpha(p: Puff, nowMs: Long): Float {
        val t = (nowMs - p.bornMs).toFloat() / p.lifeMs
        return (1f - t).coerceIn(0f, 1f) * 0.55f
    }

    fun puffProgress(p: Puff, nowMs: Long): Float =
        ((nowMs - p.bornMs).toFloat() / p.lifeMs).coerceIn(0f, 1f)

    fun ghostAlpha(g: Ghost, nowMs: Long): Float {
        val t = (nowMs - g.bornMs).toFloat() / g.lifeMs
        return (1f - t).coerceIn(0f, 1f) * g.alpha
    }

    fun clear() {
        for (p in prints) p.active = false
        for (p in puffs) p.active = false
        for (g in ghosts) g.active = false
    }

    companion object {
        /** 잔상 최소 간격(ms) — 8~9장/초. */
        const val GHOST_MIN_MS = 118L

        /** 발자국 좌우 오프셋(타일) — 폭 0.06타일 ≈ 4px@1080. */
        const val SIDE_OFFSET = 0.06f
    }
}

/**
 * 수관(canopy) 가림 페이드.
 *
 * 플레이어의 스프라이트 사각형이 수관 사각형과 겹치고 **플레이어가 수관 뒤**(발 y 가 수관의
 * 아래 끝보다 위)이면 수관을 [fadeTo] 까지 투명하게 만든다. 벗어나면 원래대로 돌아온다.
 * 충돌·시야 판정은 건드리지 않는다(§7: 가림 레이어만 페이드).
 */
class CanopyFade(
    private val fadeTo: Float = 0.42f,
    private val fadeOutPerSec: Float = 5.2f,
    private val fadeInPerSec: Float = 3.0f,
) {
    private val alphas = HashMap<Long, Float>()

    fun alpha(key: Long): Float = alphas[key] ?: 1f

    /** 한 프레임 갱신 후 새 알파. */
    fun update(key: Long, occluding: Boolean, dtMs: Float): Float {
        val cur = alphas[key] ?: 1f
        val dt = (dtMs / 1000f).coerceIn(0f, 0.1f)
        val target = if (occluding) fadeTo else 1f
        val rate = if (occluding) fadeOutPerSec else fadeInPerSec
        val next = when {
            cur < target -> min(target, cur + rate * dt)
            cur > target -> max(target, cur - rate * dt)
            else -> target
        }
        if (next >= 0.999f) alphas.remove(key) else alphas[key] = next
        return next
    }

    fun prune(active: Set<Long>) {
        if (alphas.size <= active.size) return
        alphas.keys.retainAll(active)
    }

    fun size(): Int = alphas.size

    fun clear() = alphas.clear()

    companion object {
        /** 가림 판정 — 수관 사각형과 캐릭터 사각형이 겹치고 캐릭터가 뒤에 있으면 참. */
        fun occludes(
            canopyLeft: Float,
            canopyTop: Float,
            canopyRight: Float,
            canopyBottom: Float,
            actorLeft: Float,
            actorTop: Float,
            actorRight: Float,
            actorFeetY: Float,
        ): Boolean {
            val overlapX = actorRight > canopyLeft && actorLeft < canopyRight
            if (!overlapX) return false
            // 캐릭터 발이 수관 아래끝보다 위(= 뒤)이고, 머리가 수관 위끝보다 아래일 때만 가린다.
            val behind = actorFeetY <= canopyBottom + 2f && actorFeetY >= canopyTop
            val vertical = actorTop < canopyBottom && actorFeetY > canopyTop
            return behind && vertical
        }
    }
}
