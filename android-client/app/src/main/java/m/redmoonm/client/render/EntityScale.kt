package m.redmoonm.client.render

import kotlin.math.roundToInt

/**
 * 화면 표시 크기 정규화(2026-12-09 v2).
 *
 * 원화 캔버스 크기가 제각각이라(몬스터 120×120, 캐릭터 80×120) 그대로 2배로 그리면
 * 슬라임이 기사보다 커지는 현상이 생긴다. 그래서 **등급/종류별 표시 높이 상한**을 정해
 * 그 높이에 맞춰 그리고, 가로는 원본 비율을 지킨다. 값은 1920×1080 기준 px.
 *
 *  - 캐릭터: 80×120 캔버스를 1.4배 → 112×168 (이전 2배 = 160×240 은 지형 대비 과대)
 *  - 몬스터: art/monsters-00..04 순서대로 48 · 96 · 110 · 130 · 190
 *  - NPC: 140
 *  - 실제로 그리는 크기는 이 값 × 화면 배율(scale)이고, 발 기준선은 원본 캔버스 좌표를 따른다.
 */
object EntityScale {

    /**
     * 캐릭터 캔버스(80×120) 배율. 1.25 → 100×150 = 1080 화면의 13.9%.
     * (리니지1 실측 8~12% · 우리 이전 22% → 지시로 12~15% 고정. 2026-12-09 아트방향 v2)
     */
    const val CHAR_SCALE = 1.25f

    /** 캐릭터 캔버스 높이(px). */
    const val CHAR_CANVAS_H = 120f

    /** 캐릭터 발 기준선(캔버스 좌표). */
    const val CHAR_FEET = 117f

    /**
     * 몬스터 표시 높이 상한(px @1920). 인덱스는 `art/monsters/monsters-00..04` 순서다.
     * 0 늑대 96 · 1 해골 110 · 2 슬라임 48 · 3 오크 130 · 4 골렘 190
     */
    val MONSTER_HEIGHT = intArrayOf(96, 110, 48, 130, 190)

    /** NPC 표시 높이(px @1920). */
    const val NPC_HEIGHT = 140

    /** 캐릭터 표시 높이(px @1920) = 168. */
    val charHeight: Int = (CHAR_CANVAS_H * CHAR_SCALE).roundToInt()

    fun monsterHeight(spriteIndex: Int): Int = MONSTER_HEIGHT[((spriteIndex % 5) + 5) % 5]

    /** 종류별 목표 표시 높이(px @1920). kind: 0 플레이어 · 1 몬스터 · 2 이상 NPC. */
    fun heightFor(kind: Int, spriteIndex: Int): Int = when (kind) {
        1 -> monsterHeight(spriteIndex)
        2 -> NPC_HEIGHT
        else -> charHeight
    }
}
