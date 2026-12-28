package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.enums.*
import io.github.fate_grand_automata.scripts.models.*
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.modules.*
import io.github.fate_grand_automata.scripts.prefs.IBattleConfig
import io.github.lib_automata.Location
import io.mockk.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds

/** Exercise Battle's orchestration and real ShuffleChecker; screen recognition,
 * skill casting and card parsing are controlled boundaries, not pixel evidence. */
class BattleShuffleTest {
    private val normal = listOf(ParsedCard(CommandCard.Face.A, TeamSlot.A, FieldSlot.A, CardTypeEnum.Buster))
    private val weak = listOf(normal.single().copy(affinity = CardAffinityEnum.Weak))
    private val replacement = listOf(ParsedCard(CommandCard.Face.E, TeamSlot.B, FieldSlot.B, CardTypeEnum.Arts))

    @Test fun configuredTurnRaidAndCardWaitsPrecedeTheirDependentActions() {
        val f = Fixture(ShuffleCardsEnum.None, 1)
        every { f.api.prefs.waitBeforeTurn } returns 111.milliseconds
        every { f.api.prefs.waitBeforeCards } returns 222.milliseconds
        every { f.config.addRaidTurnDelay } returns true
        every { f.config.raidTurnDelaySeconds } returns 3
        every { f.tracker.beginTurn() } answers { f.timeline += "servants" }
        with(f.api) {
            for (millis in listOf(111, 3000, 222, 500)) {
                every { millis.milliseconds.wait(true) } answers { f.timeline += "wait:$millis" }
            }
        }
        f.battle.performBattle()
        assertEquals(listOf("wait:111", "wait:3000", "servants", "attack", "wait:222", "read", "select", "wait:500"), f.timeline)
    }

    @Test fun skillDelayOccursBeforeEveryTargetOfTheOriginalCaster() {
        val api = mockk<IFgoAutomataApi>(relaxed = true)
        val timeline = mutableListOf<String>()
        every { api.prefs.skillDelay } returns 777.milliseconds
        every { api.locations.battle.locate(Skill.Servant.A1) } returns Location(10, 10)
        every { api.locations.battle.locate(ServantTarget.Left) } returns Location(20, 20)
        every { api.locations.battle.locate(ServantTarget.Right) } returns Location(30, 30)
        every { api.locations.battle.extraInfoWindowCloseClick } returns Location(40, 40)
        with(api) {
            every { any<Location>().click(any()) } answers { timeline += "click:${firstArg<Location>().x}" }
            every { 777.milliseconds.wait(true) } answers { timeline += "wait:777" }
        }
        Caster(api, BattleState(), mockk(relaxed = true)).castServantSkill(Skill.Servant.A1,
            listOf(ServantTarget.Left, ServantTarget.Right))
        assertEquals(listOf("click:10", "wait:777", "click:20", "wait:777", "click:30", "click:40"), timeline)
    }

    private inner class Fixture(mode: ShuffleCardsEnum, wave: Int = 2) {
        val api = mockk<IFgoAutomataApi>(relaxed = true)
        val state = BattleState()
        val config = mockk<IBattleConfig>(relaxed = true)
        val tracker = mockk<ServantTracker>(relaxed = true)
        val skills = mockk<AutoSkill>()
        val caster = mockk<Caster>(relaxed = true)
        val cards = mockk<Card>(relaxed = true)
        val timeline = mutableListOf<String>()
        var hand = normal
        var usage = NPUsage.none
        var failCast = false
        val battle: Battle

        init {
            every { config.shuffleCards } returns mode
            every { config.shuffleCardsWave } returns wave
            every { api.prefs.selectedServerConfigPref.shouldLimitRuns } returns false
            every { api.useSameSnapIn<Unit>(any()) } answers { firstArg<() -> Unit>()() }
            every { api.useColor<Unit>(any()) } answers { firstArg<() -> Unit>()() }
            every { tracker.visionHook } returns null
            every { api.locations.battle.attackClick } returns Location(11, 12)
            every { api.locations.attack.backClick } returns Location(21, 22)
            with(api) {
                every { any<Location>().click(any()) } answers {
                    timeline += if (firstArg<Location>() == Location(11, 12)) "attack" else "back"
                }
            }
            every { skills.execute(any(), any()) } answers { usage }
            every { cards.readCommandCards() } answers { timeline += "read"; hand }
            every { caster.castMasterSkill(Skill.Master.C, null) } answers {
                timeline += "shuffle"
                if (failCast) throw IllegalStateException("controlled cast failure")
                hand = replacement
            }
            every { cards.clickCommandCards(any(), any()) } answers { timeline += "select" }
            battle = Battle(api, tracker, state, config, skills, caster, cards,
                mockk(relaxed = true), ShuffleChecker(), mockk(relaxed = true), mockk(relaxed = true))
            state.nextStage()
        }
    }

    @Test fun onlyConfiguredWaveShufflesAndUsesTheNewHand() {
        val f = Fixture(ShuffleCardsEnum.NoEffective)
        f.battle.performBattle()
        assertFalse(f.state.shuffled)
        assertEquals(listOf("attack", "read", "select"), f.timeline)
        f.state.nextStage(); f.timeline.clear()
        f.battle.performBattle()
        assertTrue(f.state.shuffled)
        assertEquals(listOf("attack", "read", "back", "shuffle", "attack", "read", "select"), f.timeline)
        verify(exactly = 1) { f.cards.clickCommandCards(replacement, NPUsage.none) }
    }

    @Test fun shuffleIsLimitedToOncePerRunAndResetsForTheNextRun() {
        val f = Fixture(ShuffleCardsEnum.NoEffective, 1)
        f.battle.performBattle()
        f.hand = normal; f.timeline.clear()
        f.battle.performBattle()
        assertEquals(listOf("attack", "read", "select"), f.timeline)
        f.state.nextStage()
        assertTrue(f.state.shuffled) // Wave transition must not reset this guard.
        f.battle.resetState()
        assertFalse(f.state.shuffled)
        f.state.nextStage(); f.timeline.clear()
        f.battle.performBattle()
        verify(exactly = 2) { f.caster.castMasterSkill(Skill.Master.C, null) }
    }

    @Test fun disabledEffectiveAndNpMatchingConditionsDoNotShuffle() {
        for ((mode, hand, usage) in listOf(
            Triple(ShuffleCardsEnum.None, normal, NPUsage.none),
            Triple(ShuffleCardsEnum.NoEffective, weak, NPUsage.none),
            Triple(ShuffleCardsEnum.NoNPMatching, normal, NPUsage.none),
            Triple(ShuffleCardsEnum.NoNPMatching, normal, NPUsage(linkedSetOf(CommandCard.NP.A), 0)),
        )) {
            val f = Fixture(mode, 1)
            f.hand = hand; f.usage = usage
            f.battle.performBattle()
            assertFalse(f.state.shuffled)
            verify(exactly = 0) { f.caster.castMasterSkill(any(), any()) }
        }
    }

    @Test fun missingNpOwnerShufflesButCastFailureDoesNotSelectStaleCards() {
        for (fails in listOf(false, true)) {
            val f = Fixture(ShuffleCardsEnum.NoNPMatching, 1)
            f.usage = NPUsage(linkedSetOf(CommandCard.NP.B), 0)
            f.failCast = fails
            if (fails) {
                assertFailsWith<IllegalStateException> { f.battle.performBattle() }
                assertFalse(f.state.shuffled)
                assertEquals(listOf("attack", "read", "back", "shuffle"), f.timeline)
                verify(exactly = 0) { f.cards.clickCommandCards(any(), any()) }
            } else {
                f.battle.performBattle()
                assertTrue(f.state.shuffled)
                verify(exactly = 1) { f.cards.clickCommandCards(replacement, f.usage) }
            }
        }
    }

    @Test fun turnHookHandlesPausesFallsThroughAndReceivesBattleResets() {
        val f = Fixture(ShuffleCardsEnum.None, 1)
        val observed = mutableListOf<String>()
        var nextResult: BattleTurnHookResult = BattleTurnHookResult.Handled
        f.battle.turnHook = object : BattleTurnHook {
            override fun onBattleReset(completedRuns: Int) {
                observed += "reset:$completedRuns"
            }

            override fun tryPerformTurn(stage: Int, turn: Int): BattleTurnHookResult {
                observed += "turn:$stage:$turn"
                return nextResult
            }
        }

        // 1. Handled skips legacy AutoSkill + Attack + Card clicks completely (0-based stage=0, turn=0)
        f.battle.performBattle()
        assertEquals(listOf("turn:0:0"), observed)
        verify(exactly = 0) { f.skills.execute(any(), any()) }
        verify(exactly = 0) { f.cards.clickCommandCards(any(), any()) }

        // 2. Fallthrough runs standard upstream AutoSkill + Attack + Card clicks (stage=0, turn=1)
        nextResult = BattleTurnHookResult.Fallthrough
        f.battle.performBattle()
        verify(exactly = 1) { f.skills.execute(0, 1) }
        verify(exactly = 1) { f.cards.clickCommandCards(normal, NPUsage.none) }

        // 3. PauseBattle exits cleanly with ExitReason.Paused
        nextResult = BattleTurnHookResult.PauseBattle
        val exit = assertFailsWith<io.github.fate_grand_automata.scripts.entrypoints.AutoBattle.BattleExitException> {
            f.battle.performBattle()
        }
        assertEquals(io.github.fate_grand_automata.scripts.entrypoints.AutoBattle.ExitReason.Paused, exit.reason)

        // 4. resetState notifies turnHook with updated completed run count
        f.battle.resetState()
        assertTrue("reset:1" in observed)
    }
}
