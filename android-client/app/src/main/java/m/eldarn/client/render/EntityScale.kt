package m.eldarn.client.render

import kotlin.math.roundToInt
import m.eldarn.client.iso.Tech001Tables

/**
 * 화면 표시 배율 정본(2026-12-09 확정 · 김유담 님 지시).
 *
 * **납품 캔버스는 그대로 두고, 화면에 그리는 높이만 등급별로 정한다.** 배율(%)은 1920×1080
 * 설계 좌표계의 **화면 높이(1080px)** 에 대한 비율이다(아트방향 v2 의 "1080p 화면 높이 12% ≈ 130px"
 * 표기와 같은 기준). 실제 픽셀은 이 값 × [HudGeometry.scale] 로 기기 화면에 맞춰진다.
 *
 * | 대상 | 표시 배율 | 1080 기준 높이 |
 * | --- | --- | --- |
 * | 캐릭터 4직업(무쇠성 기사·숲 궁수·유적 술사·호수 사제) | 12.5% | 135px |
 * | 풀슬라임 `monsters-02` | 4.5% | 49px |
 * | 들늑대 `monsters-00` | 6.0% | 65px |
 * | 해골 병사 `monsters-01` | 9.0% | 97px |
 * | 오크 투사 `monsters-03` | 12.0% | 130px |
 * | 돌 골렘 `monsters-04` | 18.0% | 194px |
 * | NPC(이번 지시 범위 밖 — 기존값 유지) | ≈13.0% | 140px |
 *
 * 캐릭터 캔버스는 80×120(1단계 납품)과 96×144(아트방향 v2 납품)가 가로:세로 2:3 으로 같다.
 * 그래서 렌더러는 캔버스 높이로 나눠 그리기만 하고([GameRenderer.drawEntity]), 캔버스가 바뀌어도
 * 표시 높이는 135px 로 유지된다.
 */
object EntityScale {

    /** 설계 좌표계 화면 높이(px). 표시 배율(%)의 기준. */
    const val BASE_H = 1080f

    /** 캐릭터 4직업 표시 높이 비율 — 12.5% 고정. */
    const val CHAR_HEIGHT_RATIO = 0.125f

    /** 캐릭터 캔버스 가로:세로 = 2:3 (80×120 · 96×144 동일). 스프라이트가 없을 때의 대체 비율. */
    const val CHAR_ASPECT = 2f / 3f

    /** 발 기준선의 캔버스 높이 대비 비율(80×120 납품 기준 y=117). 캔버스가 커져도 비례해 따라간다. */
    const val CHAR_FEET_RATIO = 117f / 120f

    /** 캐릭터 표시 높이(px @1080) = 135. */
    val charHeight: Int = (BASE_H * CHAR_HEIGHT_RATIO).roundToInt()

    /**
     * 몬스터 5종 표시 높이 비율. 인덱스는 `art/monsters/monsters-00..04` 순서다.
     * 0 들늑대 6.0% · 1 해골 병사 9.0% · 2 풀슬라임 4.5% · 3 오크 투사 12.0% · 4 돌 골렘 18.0%
     */
    val MONSTER_RATIO = floatArrayOf(0.06f, 0.09f, 0.045f, 0.12f, 0.18f)

    /** 몬스터 표시 높이(px @1080) = 65 · 97 · 49 · 130 · 194. */
    val MONSTER_HEIGHT: IntArray = IntArray(MONSTER_RATIO.size) { (BASE_H * MONSTER_RATIO[it]).roundToInt() }

    /** NPC 표시 높이(px @1080). 이번 지시(캐릭터·몬스터) 범위 밖이라 기존값을 유지한다. */
    const val NPC_HEIGHT = 140

    fun monsterHeight(spriteIndex: Int): Int = MONSTER_HEIGHT[((spriteIndex % 5) + 5) % 5]

    /** 종류별 목표 표시 높이(px @1080). kind: 0 플레이어 · 1 몬스터 · 2 이상 NPC. */
    fun heightFor(kind: Int, spriteIndex: Int): Int = when (kind) {
        1 -> monsterHeight(spriteIndex)
        2 -> NPC_HEIGHT
        else -> charHeight
    }

    // ---------------------------------------------------------------- ART-TECH-001 자산
    // ① 캐릭터는 128×128 캔버스에 가시 신체 76~87px 로 납품됐다. 표시 높이 12.5%(135px)는
    //    **캔버스가 아니라 가시 신체** 기준이므로, 캔버스는 135/신체높이 배로 그린다.
    //    ③ 몬스터는 캔버스·피벗·신체높이를 종류별로 주고, 배율표(4.5~18%)는 신체 높이에 건다.

    /** ① 캐릭터 배율(캔버스 px → 화면 px @1080). 135 / 신체높이. */
    fun charScale(classIndex: Int): Float =
        charHeight / Tech001Tables.CHAR_BODY_H[classIndex.coerceIn(0, 3)]

    /** ① 캐릭터 캔버스가 화면에서 차지하는 높이(px @1080). 128 × 배율 ≈ 219px. */
    fun charDrawHeight(classIndex: Int): Float = Tech001Tables.CHAR_CANVAS_H * charScale(classIndex)

    fun charDrawWidth(classIndex: Int): Float = Tech001Tables.CHAR_CANVAS_W * charScale(classIndex)

    /** ③ 몬스터 배율(캔버스 px → 화면 px @1080) = 표시 신체높이 / 납품 신체높이. */
    fun monsterScale(techIndex: Int, displayHeightPx: Float): Float =
        displayHeightPx / Tech001Tables.MON_BODY_H[techIndex.coerceIn(0, 4)]

    /** 몬스터 캔버스가 화면에서 차지하는 높이(px @1080). */
    fun monsterDrawHeight(techIndex: Int, displayHeightPx: Float): Float =
        Tech001Tables.MON_CANVAS_H[techIndex.coerceIn(0, 4)] * monsterScale(techIndex, displayHeightPx)

    fun monsterDrawWidth(techIndex: Int, displayHeightPx: Float): Float =
        Tech001Tables.MON_CANVAS_W[techIndex.coerceIn(0, 4)] * monsterScale(techIndex, displayHeightPx)
}
