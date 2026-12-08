package m.redmoonm.client

import m.redmoonm.client.render.EntityScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 표시 크기 정규화 계약(2026-12-09 v2).
 *
 * 김유담 님 지적: "슬라임이 기사보다 크고 해골·오크가 과대하다". 그래서 등급별 상한을 고정한다.
 * 이 시험이 그 표를 잠근다 — 렌더러는 캔버스 크기가 아니라 이 값으로 그린다.
 */
class EntityScaleTest {

    @Test
    fun characterCanvasIsScaledTo100x150() {
        // 아트방향 v2: 화면 높이의 12~15% → 1080에서 150px
        assertEquals(1.25f, EntityScale.CHAR_SCALE, 0.0001f)
        assertEquals(150, EntityScale.charHeight)
        assertEquals(117f, EntityScale.CHAR_FEET, 0.0001f)
        val w = (80 * EntityScale.CHAR_SCALE).toInt()
        assertEquals(100, w)
        val ratio = EntityScale.charHeight / 1080f
        assertTrue("캐릭터 화면 비율 ${ratio * 100}%", ratio in 0.12f..0.15f)
    }

    @Test
    fun monsterHeightsFollowTheSpriteOrder() {
        // art/monsters-00..04 = 늑대·해골·슬라임·오크·골렘
        assertEquals(96, EntityScale.monsterHeight(0))
        assertEquals(110, EntityScale.monsterHeight(1))
        assertEquals(48, EntityScale.monsterHeight(2))
        assertEquals(130, EntityScale.monsterHeight(3))
        assertEquals(190, EntityScale.monsterHeight(4))
        // 슬라임은 캐릭터보다 한참 작고, 골렘만 캐릭터보다 크다.
        assertTrue(EntityScale.monsterHeight(2) < EntityScale.charHeight / 2)
        assertTrue(EntityScale.monsterHeight(0) < EntityScale.charHeight)
        assertTrue(EntityScale.monsterHeight(4) > EntityScale.charHeight)
        assertEquals(setOf(48, 96, 110, 130, 190), EntityScale.MONSTER_HEIGHT.toSet())
        // 인덱스는 5종을 순환한다.
        assertEquals(96, EntityScale.monsterHeight(5))
        assertEquals(48, EntityScale.monsterHeight(7))
        assertEquals(190, EntityScale.monsterHeight(9))
    }

    @Test
    fun heightByKind() {
        assertEquals(150, EntityScale.heightFor(0, 0))
        assertEquals(96, EntityScale.heightFor(1, 0))   // 늑대
        assertEquals(48, EntityScale.heightFor(1, 2))   // 슬라임
        assertEquals(190, EntityScale.heightFor(1, 4))
        assertEquals(140, EntityScale.heightFor(2, 0))
    }
}
