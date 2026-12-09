package m.eldarn.client

import m.eldarn.client.render.EntityScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 표시 배율 계약(2026-12-09 확정 · 김유담 님 지시).
 *
 * 배율은 **1080 설계 화면 높이에 대한 비율**이다 — 아트방향 v2 의 "1080p 화면 높이 12% ≈ 130px"
 * 표기와 같은 기준. 캐릭터 4직업 12.5%, 몬스터는 등급별로 슬라임 4.5 / 늑대 6 / 해골 9 / 오크 12 / 골렘 18%.
 * 이 시험이 그 표를 잠근다 — 렌더러는 캔버스 크기가 아니라 이 값으로 그린다.
 */
class EntityScaleTest {

    @Test
    fun characterIsTwelveAndAHalfPercentOfScreenHeight() {
        assertEquals(0.125f, EntityScale.CHAR_HEIGHT_RATIO, 0.0001f)
        assertEquals(135, EntityScale.charHeight)              // 1080 × 12.5%
        assertEquals(0.125f, EntityScale.charHeight / 1080f, 0.0001f)
        // 납품 캔버스 80×120 · 96×144 모두 가로:세로 2:3 이다.
        assertEquals(2f / 3f, EntityScale.CHAR_ASPECT, 0.0001f)
        // 발 기준선은 캔버스 높이 대비 117/120 — 캔버스가 커져도 같은 비율을 쓴다.
        assertEquals(117f / 120f, EntityScale.CHAR_FEET_RATIO, 0.0001f)
        assertEquals(117f, 120f * EntityScale.CHAR_FEET_RATIO, 0.0001f)
        assertEquals(140.4f, 144f * EntityScale.CHAR_FEET_RATIO, 0.001f)
    }

    @Test
    fun monsterRatiosFollowTheGradeTable() {
        // art/monsters-00..04 = 늑대·해골·슬라임·오크·골렘
        assertEquals(0.06f, EntityScale.MONSTER_RATIO[0], 0.0001f)
        assertEquals(0.09f, EntityScale.MONSTER_RATIO[1], 0.0001f)
        assertEquals(0.045f, EntityScale.MONSTER_RATIO[2], 0.0001f)
        assertEquals(0.12f, EntityScale.MONSTER_RATIO[3], 0.0001f)
        assertEquals(0.18f, EntityScale.MONSTER_RATIO[4], 0.0001f)

        assertEquals(65, EntityScale.monsterHeight(0))    // 들늑대 6.0% → 64.8
        assertEquals(97, EntityScale.monsterHeight(1))    // 해골 병사 9.0% → 97.2
        assertEquals(49, EntityScale.monsterHeight(2))    // 풀슬라임 4.5% → 48.6
        assertEquals(130, EntityScale.monsterHeight(3))   // 오크 투사 12.0% → 129.6
        assertEquals(194, EntityScale.monsterHeight(4))   // 돌 골렘 18.0% → 194.4
        // 슬라임은 캐릭터의 절반 미만, 골렘만 캐릭터보다 크다.
        assertTrue(EntityScale.monsterHeight(2) < EntityScale.charHeight / 2)
        assertTrue(EntityScale.monsterHeight(0) < EntityScale.charHeight)
        assertTrue(EntityScale.monsterHeight(4) > EntityScale.charHeight)
        assertEquals(setOf(49, 65, 97, 130, 194), EntityScale.MONSTER_HEIGHT.toSet())
        // 인덱스는 5종을 순환한다.
        assertEquals(65, EntityScale.monsterHeight(5))
        assertEquals(49, EntityScale.monsterHeight(7))
        assertEquals(194, EntityScale.monsterHeight(9))
    }

    @Test
    fun heightByKind() {
        assertEquals(135, EntityScale.heightFor(0, 0))
        assertEquals(65, EntityScale.heightFor(1, 0))    // 들늑대
        assertEquals(49, EntityScale.heightFor(1, 2))    // 풀슬라임
        assertEquals(194, EntityScale.heightFor(1, 4))   // 돌 골렘
        assertEquals(140, EntityScale.heightFor(2, 0))   // NPC(이번 범위 밖 — 유지)
    }
}
