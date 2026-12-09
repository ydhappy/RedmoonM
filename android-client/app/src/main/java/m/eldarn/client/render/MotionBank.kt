package m.eldarn.client.render

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * 캐릭터 모션 재생 규격(팩 문서 18 §1).
 *
 * | 상태 | 프레임 | fps | 루프 | 비고 |
 * | idle | 4 | 6 | 예 | 호흡 |
 * | walk | 6 | 10 | 예 | 보폭 |
 * | attack | 5 | 12 | 아니오 | hitFrame 3 |
 * | hit | 2 | 10 | 아니오 | 0프레임 흰 섬광 |
 */
object MotionClips {
    const val IDLE = "idle"
    const val WALK = "walk"
    const val ATTACK = "attack"
    const val HIT = "hit"

    fun frames(state: String): Int = when (state) {
        IDLE -> 4
        WALK -> 6
        ATTACK -> 5
        HIT -> 2
        else -> 1
    }

    fun fps(state: String): Float = when (state) {
        IDLE -> 6f
        WALK -> 10f
        ATTACK -> 12f
        HIT -> 10f
        else -> 8f
    }

    fun loop(state: String): Boolean = state == IDLE || state == WALK

    fun hitFrame(state: String): Int = if (state == ATTACK) 3 else 0

    /** 경과 ms → 프레임 인덱스. 루프가 아니면 마지막 프레임에서 멈춘다. */
    fun index(state: String, elapsedMs: Long): Int {
        val n = frames(state)
        if (elapsedMs <= 0L) return 0
        val f = (elapsedMs / 1000f * fps(state)).toInt()
        return if (loop(state)) Math.floorMod(f, n) else f.coerceIn(0, n - 1)
    }
}

/**
 * [Motion] → **이전 4방향 팩**의 모션 파일 상태 이름(폴백 경로).
 * 10모션 납품 팩은 [MotionPlay] 가 방향·프레임을 직접 고르므로 여기서는 쓰지 않는다.
 */
fun motionStateOf(motion: Motion): String = when (motion) {
    Motion.IDLE, Motion.BLOCK, Motion.INTERACT -> MotionClips.IDLE
    Motion.WALK, Motion.RUN, Motion.DODGE -> MotionClips.WALK
    Motion.ATTACK, Motion.CAST -> MotionClips.ATTACK
    Motion.HIT, Motion.DEATH -> MotionClips.HIT
}

/** 8방향 인덱스 → 모션 파일 방향 4종. 대각선은 좌우로 붙인다(팩은 4방향만 납품). */
fun motionDirOf(directionIndex: Int): Int = when (directionIndex) {
    Direction8.LEFT, Direction8.DOWN_LEFT, Direction8.UP_LEFT -> 1
    Direction8.RIGHT, Direction8.DOWN_RIGHT, Direction8.UP_RIGHT -> 3
    Direction8.UP -> 2
    else -> 0
}

/**
 * 272프레임(4직업 × 4방향 × 대기4·이동6·공격5·피격2) 로더.
 * 파일 경로 규격: `art/chars-motion/{직업}/{상태}/{방향}-{프레임}.png` (80×120, 발 기준선 y=117).
 * 파일이 없으면 null 을 돌려주고 호출자는 기존 8방향 스프라이트로 폴백한다.
 */
class MotionBank(private val assets: AssetManager) {

    private val cache = HashMap<String, Bitmap?>()
    private val dirNames = arrayOf("down", "left", "up", "right")
    private val classNames = arrayOf("knight", "archer", "mage", "priest")

    var loaded = 0
        private set
    val missing = ArrayList<String>()

    fun frame(classIndex: Int, state: String, dirIndex: Int, frame: Int): Bitmap? {
        val cls = classNames[classIndex.coerceIn(0, 3)]
        val dir = dirNames[dirIndex.coerceIn(0, 3)]
        val n = frame.coerceIn(0, MotionClips.frames(state) - 1)
        val path = "art/chars-motion/$cls/$state/$dir-$n.png"
        if (cache.containsKey(path)) return cache[path]
        val bmp = try {
            assets.open(path).use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        }
        cache[path] = bmp
        if (bmp != null) loaded++ else missing.add(path)
        return bmp
    }

    /** 자기 직업 + 몬스터 대응(기사 자리) 프레임을 미리 읽어 첫 타격 시 끊김을 막는다. */
    fun preload(classIndex: Int): Pair<Int, Int> {
        var ok = 0
        var expected = 0
        for (state in arrayOf(MotionClips.IDLE, MotionClips.WALK, MotionClips.ATTACK, MotionClips.HIT)) {
            for (dir in 0..3) {
                for (f in 0 until MotionClips.frames(state)) {
                    expected++
                    if (frame(classIndex, state, dir, f) != null) ok++
                }
            }
        }
        return ok to expected
    }
}
