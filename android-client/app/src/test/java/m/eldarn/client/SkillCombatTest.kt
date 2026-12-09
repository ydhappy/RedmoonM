package m.eldarn.client

import m.eldarn.client.game.CombatPing
import m.eldarn.client.game.GameState
import m.eldarn.client.game.GainPing
import m.eldarn.client.game.Mover
import m.eldarn.client.game.RenderEntity
import m.eldarn.client.game.SelfInfo
import m.eldarn.client.protocol.CombatEventMsg
import m.eldarn.client.protocol.DeathNoticeMsg
import m.eldarn.client.protocol.FrameCodec
import m.eldarn.client.protocol.MvpEffectMsg
import m.eldarn.client.protocol.MvpEffectTargetMsg
import m.eldarn.client.protocol.Op
import m.eldarn.client.protocol.PacketReader
import m.eldarn.client.protocol.SkillCastResultMsg
import m.eldarn.client.protocol.StatUpdateMsg
import m.eldarn.client.protocol.WorldSnapshotMsg
import m.eldarn.client.render.CastBlock
import m.eldarn.client.render.SkillCatalog
import m.eldarn.client.render.SkillRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * 플레이·스킬·전투 연동의 **순수 코어** 시험.
 *
 * 서버(`src/Eldarn.Protocol`, `GameCore.Mvp.cs`)의 와이어 순서와 `seed/mvp/skills.json` 수치를
 * 클라이언트가 그대로 쓰는지 잠근다. 안드로이드 의존이 없어 kotlinc + JUnit 으로 바로 돈다.
 */
class SkillCombatTest {

    // ---------------------------------------------------------------- 카탈로그

    @Test
    fun catalogMatchesMvpSeed() {
        assertEquals(12, SkillCatalog.ALL.size)
        for (classIndex in 0..3) {
            val skills = SkillCatalog.forClass(classIndex)
            assertEquals("직업 $classIndex 스킬 3종", 3, skills.size)
            assertEquals(10001 + classIndex * 10, skills[0].id)
        }
        // seed/mvp/skills.json 의 mp·cd. 하나라도 어긋나면 서버와 화면이 다른 비용을 보여 준다.
        val expected = mapOf(
            10001 to Triple(12, 4_000, 2),
            10002 to Triple(16, 8_000, 2),
            10003 to Triple(24, 12_000, 2),
            10011 to Triple(14, 5_000, 8),
            10012 to Triple(26, 14_000, 7),
            10013 to Triple(10, 20_000, 0),
            10021 to Triple(22, 3_000, 9),
            10022 to Triple(18, 6_000, 8),
            10023 to Triple(34, 15_000, 9),
            10031 to Triple(20, 6_000, 0),
            10032 to Triple(28, 25_000, 0),
            10033 to Triple(24, 7_000, 7),
        )
        for ((id, triple) in expected) {
            val spec = SkillCatalog.of(id)
            assertNotNull("스킬 $id", spec)
            assertEquals("$id MP", triple.first, spec!!.mpCost)
            assertEquals("$id CD", triple.second, spec.cooldownMs)
            assertEquals("$id 사거리", triple.third, spec.rangeTiles)
        }
    }

    @Test
    fun catalogResolvesBothWireForms() {
        assertEquals(10021, SkillCatalog.resolve("fireball")?.id)
        assertEquals(10021, SkillCatalog.resolve("10021")?.id)
        assertNull(SkillCatalog.resolve("no_such_skill"))
    }

    @Test
    fun skillTargetingKinds() {
        assertTrue(SkillCatalog.of(10031)!!.onSelf)        // 치유
        assertTrue(SkillCatalog.of(10013)!!.onSelf)        // 질주(버프)
        assertTrue(SkillCatalog.of(10003)!!.isAoe)         // 회전 베기
        assertTrue(SkillCatalog.of(10021)!!.needsTarget)   // 화염구
        assertFalse(SkillCatalog.of(10032)!!.needsTarget)  // 성스러운 오라
    }

    // ---------------------------------------------------------------- 판정

    private fun self(mp: Int = 200, hp: Int = 300, x: Float = 10f, y: Float = 10f) = SelfInfo(
        entityId = 7, characterId = 1L, name = "시험", level = 5, exp = 100,
        hp = hp, maxHp = 300, mp = mp, maxMp = 200, gold = 0, mapId = 1, channel = 1,
        onlineInChannel = 1, mover = Mover(x, y, x, y, 0L),
    )

    private fun monster(x: Float, y: Float, hp: Int = 50) = RenderEntity(
        id = 42, kind = 1, name = "들늑대", level = 3, hp = hp, maxHp = 50,
        mover = Mover(x, y, x, y, 0L),
    )

    @Test
    fun castBlockedWhenDeadOrOutOfMana() {
        val fireball = SkillCatalog.of(10021)!!
        assertEquals(
            CastBlock.DEAD,
            SkillRules.check(fireball, self(), monster(11f, 10f), 1_000L, 0L, true, true).block,
        )
        assertEquals(
            CastBlock.NOT_ENOUGH_MP,
            SkillRules.check(fireball, self(mp = 3), monster(11f, 10f), 1_000L, 0L, true, false).block,
        )
        assertEquals(
            CastBlock.NOT_IN_WORLD,
            SkillRules.check(fireball, null, monster(11f, 10f), 1_000L, 0L, false, false).block,
        )
    }

    @Test
    fun castCooldownBlocksUntilReady() {
        val slash = SkillCatalog.of(10001)!!
        val cooling = SkillRules.check(slash, self(), monster(10f, 11f), 5_000L, 6_000L, true, false)
        assertEquals(CastBlock.COOLDOWN, cooling.block)
        val ready = SkillRules.check(slash, self(), monster(10f, 11f), 6_500L, 6_000L, true, false)
        assertEquals(CastBlock.NONE, ready.block)
        assertNull(SkillRules.message(ready, slash, monster(10f, 11f)))
    }

    @Test
    fun castRangeUsesManhattanTiles() {
        val fireball = SkillCatalog.of(10021)!!       // 사거리 9타일
        val inside = SkillRules.check(fireball, self(), monster(19f, 10f), 1_000L, 0L, true, false)
        assertEquals(CastBlock.NONE, inside.block)
        assertEquals(9, inside.distance)
        val outside = SkillRules.check(fireball, self(), monster(20f, 10f), 1_000L, 0L, true, false)
        assertEquals(CastBlock.OUT_OF_RANGE, outside.block)
        assertEquals(10, outside.distance)
        assertTrue(SkillRules.message(outside, fireball, monster(20f, 10f))!!.contains("사거리"))
        // 대각선은 체비셰프 5지만 서버 거리(맨해튼)는 10 → 사거리 9 밖이다.
        val diagonal = SkillRules.check(fireball, self(), monster(15f, 15f), 1_000L, 0L, true, false)
        assertEquals(CastBlock.OUT_OF_RANGE, diagonal.block)
        assertEquals(10, diagonal.distance)
    }

    @Test
    fun castNeedsTargetOnlyForTargetedSkills() {
        val fireball = SkillCatalog.of(10021)!!
        assertEquals(
            CastBlock.NO_TARGET,
            SkillRules.check(fireball, self(), null, 1_000L, 0L, true, false).block,
        )
        val deadTarget = monster(11f, 10f, hp = 0)
        assertEquals(
            CastBlock.NO_TARGET,
            SkillRules.check(fireball, self(), deadTarget, 1_000L, 0L, true, false).block,
        )
        // 치유·범위기는 대상이 없어도 나간다(targetId 0).
        assertEquals(CastBlock.NONE, SkillRules.check(SkillCatalog.of(10031)!!, self(), null, 1_000L, 0L, true, false).block)
        assertEquals(CastBlock.NONE, SkillRules.check(SkillCatalog.of(10003)!!, self(), null, 1_000L, 0L, true, false).block)
        assertEquals(0, SkillRules.targetIdOf(SkillCatalog.of(10031)!!, monster(11f, 10f)))
        assertEquals(0, SkillRules.targetIdOf(SkillCatalog.of(10003)!!, monster(11f, 10f)))
        assertEquals(42, SkillRules.targetIdOf(fireball, monster(11f, 10f)))
    }

    // ---------------------------------------------------------------- 패킷

    private fun frameOf(bytes: ByteArray): Pair<Int, ByteArray> {
        val decoder = FrameCodec.Decoder()
        decoder.feed(bytes)
        val frame = decoder.next()!!
        return frame.opcode to frame.body
    }

    @Test
    fun useSkillPacketIsMvpOpcode68() {
        val bytes = m.eldarn.client.protocol.ClientMessages.mvpUseSkill(10021, 42)
        val (opcode, body) = frameOf(bytes)
        assertEquals(Op.MVP_USE_SKILL, opcode)
        assertEquals(68, opcode)
        assertEquals(8, body.size)
        val r = PacketReader(body)
        assertEquals(10021, r.readInt32())
        assertEquals(42, r.readInt32())
    }

    @Test
    fun skillCastPacketFollowsCanonicalWireOrder() {
        val bytes = m.eldarn.client.protocol.ClientMessages.skillCast("slash", 42, 11, 12, 9)
        val (opcode, body) = frameOf(bytes)
        assertEquals(Op.SKILL_CAST, opcode)
        assertEquals(22, opcode)
        val r = PacketReader(body)
        assertEquals("slash", r.readString())
        assertEquals(42, r.readInt32())
        assertEquals(11, r.readInt32())
        assertEquals(12, r.readInt32())
        assertEquals(9, r.readUInt16())
        assertEquals(0, r.remaining)
    }

    @Test
    fun respawnPacketIsOpcode60EmptyBody() {
        val (opcode, body) = frameOf(m.eldarn.client.protocol.ClientMessages.respawn())
        assertEquals(60, opcode)
        assertEquals(0, body.size)
    }

    @Test
    fun combatEventParsesCanonicalOrder() {
        val body = ByteArrayOutputStream().apply {
            writeLe(5, 4)      // attacker
            writeLe(42, 4)     // target
            writeLe(137, 4)    // damage
            write(1)           // critical
            write(0)           // killed
            write(1)           // damageKind = magic
            writeStr("불구")  // skillId
            writeLe(12, 4)     // targetHpLeft
        }.toByteArray()
        val event = CombatEventMsg.parse(body)
        assertEquals(5, event.attackerEntityId)
        assertEquals(42, event.targetEntityId)
        assertEquals(137, event.damage)
        assertTrue(event.critical)
        assertFalse(event.killed)
        assertEquals(CombatEventMsg.KIND_MAGIC, event.damageKind)
        assertEquals("불구", event.skillId)
        assertEquals(12, event.targetHpLeft)
    }

    @Test
    fun mvpEffectParsesTargets() {
        val body = ByteArrayOutputStream().apply {
            writeLe(10003, 4)
            writeStr("")              // code ""
            writeLe(11, 4); writeLe(12, 4)
            writeLe(76, 4)            // mpLeft
            writeLe(12_000, 4)        // cooldownMs
            writeLe(2, 4)             // count
            writeLe(42, 4); writeLe(80, 4); writeLe(0, 4); write(1); write(1)
            writeLe(43, 4); writeLe(40, 4); writeLe(10, 4); write(0); write(0)
        }.toByteArray()
        val effect = MvpEffectMsg.parse(body)
        assertEquals(10003, effect.skillId)
        assertEquals(76, effect.mpLeft)
        assertEquals(12_000, effect.cooldownMs)
        assertEquals(2, effect.targets.size)
        assertEquals(42, effect.targets[0].entityId)
        assertTrue(effect.targets[0].killed)
        assertTrue(effect.targets[0].critical)
        assertFalse(effect.targets[1].killed)
        assertEquals(10, effect.targets[1].hpLeft)
    }

    @Test
    fun deathNoticeAndStatUpdateParse() {
        val death = ByteArrayOutputStream().apply {
            writeStr("들늑대")
            writeStr("쓰러졌습니다")
            writeLe(120, 4); writeLe(8, 4); writeLe(0, 4)
        }.toByteArray()
        val notice = DeathNoticeMsg.parse(death)
        assertEquals("들늑대", notice.killerName)
        assertEquals(120, notice.penaltyExp)
        assertEquals(8, notice.respawnSeconds)

        val stats = ByteArrayOutputStream().apply {
            repeat(11) { writeLe(it + 1, 4) }   // str·spr·dex·pow·points·honor·atk·matk·def·acc·eva
            writeLe(150, 4); writeLe(300, 4)    // hp, maxHp
            writeLe(90, 4); writeLe(200, 4)     // mp, maxMp
        }.toByteArray()
        val update = StatUpdateMsg.parse(stats)
        assertEquals(10, update.accuracy)
        assertEquals(150, update.hp)
        assertEquals(90, update.mp)
        assertEquals(200, update.maxMp)
    }

    @Test
    fun skillCastResultParses() {
        val body = ByteArrayOutputStream().apply {
            write(1); writeLe(0, 2)
            writeStr("")                      // message ""
            writeStr("10021")
            writeLe(240, 4)
            write(1)                          // critical
            writeLe(2, 4)                     // targetsHit
            writeLe(80, 4)                    // mpLeft
            writeLe(3_000, 4)                 // cooldownMs
        }.toByteArray()
        val result = SkillCastResultMsg.parse(body)
        assertTrue(result.success)
        assertEquals("10021", result.skillId)
        assertEquals(240, result.damage)
        assertTrue(result.critical)
        assertEquals(80, result.mpLeft)
    }

    @Test
    fun newOpcodesAreDispatchable() {
        for (opcode in listOf(Op.SKILL_CAST, Op.RESPAWN, Op.MVP_USE_SKILL, Op.SKILL_CAST_RESULT,
            Op.COMBAT_EVENT, Op.DEATH_NOTICE, Op.STAT_UPDATE, Op.MVP_EFFECT)) {
            assertTrue("opcode $opcode", Op.isDispatchable(opcode))
        }
    }

    // ---------------------------------------------------------------- 상태

    private fun snapshot(exp: Int, gold: Long, level: Int = 5, hp: Int = 300, mp: Int = 200) = WorldSnapshotMsg(
        tick = 1, serverTimeMs = 1L, selfEntityId = 7, hp = hp, maxHp = 300, mp = mp, maxMp = 200,
        exp = exp, level = level, gold = gold, x = 10, y = 10, mapId = 1, channel = 1,
        onlineInChannel = 1, entities = emptyList(), events = emptyList(),
    )

    @Test
    fun stateReportsGainAndLevelUp() {
        val state = GameState()
        state.primeSelf(1L, "시험", 7)
        state.applySnapshot(snapshot(exp = 100, gold = 0), 1_000L)
        val gains = ArrayList<GainPing>()
        assertEquals(0, state.drainGains(gains))   // 첫 스냅샷은 기준선 — 획득으로 띄우지 않는다

        state.applySnapshot(snapshot(exp = 140, gold = 25), 2_000L)
        assertEquals(1, state.drainGains(gains))
        assertEquals(40, gains[0].exp)
        assertEquals(25L, gains[0].gold)
        assertEquals(0L, state.levelUpAtMs)

        state.applySnapshot(snapshot(exp = 180, gold = 25, level = 6), 3_000L)
        assertEquals(3_000L, state.levelUpAtMs)
        assertEquals(6, state.levelUpLevel)
    }

    @Test
    fun deathAndRespawnState() {
        val state = GameState()
        state.primeSelf(1L, "시험", 7)
        state.applySnapshot(snapshot(exp = 100, gold = 0), 1_000L)
        state.markDead("들늑대", penaltyExp = 120, respawnSeconds = 8, nowMs = 10_000L)
        assertTrue(state.dead)
        assertEquals(8, state.respawnInSeconds(10_000L))
        assertEquals(5, state.respawnInSeconds(13_000L))
        assertEquals(0, state.respawnInSeconds(30_000L))

        state.applyStats(hp = 150, maxHp = 300, mp = 90, maxMp = 200)
        assertFalse(state.dead)
        assertEquals(150, state.self!!.hp)
        assertEquals(90, state.self!!.mp)
    }

    @Test
    fun cooldownAndManaAreStateful() {
        val state = GameState()
        state.primeSelf(1L, "시험", 7)
        state.applySnapshot(snapshot(exp = 0, gold = 0), 1_000L)
        state.setCooldown(10021, 4_000L)
        assertEquals(3_000L, state.cooldownLeftMs(10021, 1_000L))
        assertEquals(0L, state.cooldownLeftMs(10021, 5_000L))
        assertEquals(0.5f, state.cooldownRatio(10021, 6_000, 1_000L), 0.001f)

        state.applyMp(35)
        assertEquals(35, state.self!!.mp)
        state.setCooldown(10021, 0L)
        assertEquals(0L, state.cooldownReadyAt(10021))
    }

    @Test
    fun combatQueueDrainsInOrder() {
        val state = GameState()
        state.pushCombat(CombatPing(7, 42, 10, false, false, 0, "", 40, 1L))
        state.pushCombat(CombatPing(7, 42, 30, true, true, 0, "", 0, 2L))
        val out = ArrayList<CombatPing>()
        assertEquals(2, state.drainCombat(out))
        assertEquals(10, out[0].damage)
        assertEquals(30, out[1].damage)
        assertTrue(out[1].critical)
        out.clear()
        assertEquals(0, state.drainCombat(out))
    }

    @Test
    fun respawnSnapshotClearsDeadState() {
        val state = GameState()
        state.primeSelf(1L, "시험", 7)
        state.applySnapshot(snapshot(exp = 100, gold = 0), 1_000L)
        state.markDead("들늑대", 0, 8, 2_000L)
        assertTrue(state.dead)
        state.applySnapshot(snapshot(exp = 100, gold = 0, hp = 150), 3_000L)
        assertFalse(state.dead)
        assertEquals(150, state.self!!.hp)
    }

    @Test
    fun expCurveMatchesServerFormula() {
        // 서버 MvpFormulas.ExpToNext = round(60 × L^1.55)
        assertEquals(0, m.eldarn.client.game.ExpCurve.expToNext(0))
        assertEquals(60, m.eldarn.client.game.ExpCurve.expToNext(1))
        assertEquals(2129, m.eldarn.client.game.ExpCurve.expToNext(10))
        assertEquals(0.5f, m.eldarn.client.game.ExpCurve.ratio(30, 1), 0.001f)
        assertEquals(1f, m.eldarn.client.game.ExpCurve.ratio(9_999, 10), 0.001f)
    }

    @Test
    fun deathPanelFitsInsideSafeArea() {
        for ((w, h) in listOf(1920 to 1080, 2400 to 1080, 1280 to 720)) {
            val geo = m.eldarn.client.render.HudGeometry(w, h, 2.5f, 0, 24, 0, 24)
            val panel = geo.deathPanelRect
            assertTrue("$w×$h 패널이 안전 영역 안", panel.insideOuter(geo.safeRect))
            assertTrue("$w×$h 부활 버튼이 패널 안", geo.deathButtonRect.insideOuter(panel))
            assertTrue("$w×$h 부활 버튼 높이", geo.deathButtonRect.height >= geo.px(96))
            assertTrue("$w×$h 부활 버튼 폭", geo.deathButtonRect.width >= geo.px(300))
            // 팝업이 스킬·공격 버튼을 덮어 오조작을 막는다(겹침은 의도된 것 — 터치는 사망 분기가 먼저 받는다).
            assertTrue("$w×$h 스킬 3칸", geo.skillCircles.size == 3)
        }
    }

    // ---------------------------------------------------------------- 도우미

    private fun ByteArrayOutputStream.writeLe(value: Int, bytes: Int) {
        for (i in 0 until bytes) write((value ushr (8 * i)) and 0xFF)
    }

    /** uint16 바이트 길이 + UTF-8 — 정본 문자열 규칙. */
    private fun ByteArrayOutputStream.writeStr(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeLe(bytes.size, 2)
        write(bytes)
    }
}
