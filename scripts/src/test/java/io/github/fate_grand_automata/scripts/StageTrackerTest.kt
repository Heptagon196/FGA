package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.modules.StageTracker
import io.github.lib_automata.*
import io.mockk.*
import kotlin.test.*

/** Tests original wave detection, threshold routing and owned image lifetime.
 * Recognition outcomes are controlled; these are not game pixel accuracy tests. */
class StageTrackerTest {
    private class Fixture(val modern: Boolean) {
        val api = mockk<IFgoAutomataApi>(relaxed = true)
        val state = BattleState()
        val region = Region(100, 200, 30, 20)
        val raw = mockk<Pattern>(relaxed = true)
        val filtered = mockk<Pattern>(relaxed = true)
        val current = mockk<Pattern>(relaxed = true)
        val currentFiltered = mockk<Pattern>(relaxed = true)
        var matches = true
        val tracker: StageTracker
        init {
            every { api.prefs.stageCounterNew } returns modern
            every { api.prefs.stageCounterSimilarity } returns 0.93
            every { api.prefs.platformPrefs.minSimilarity } returns 0.81
            every { api.locations.battle.master.stageCountRegion } returns region
            with(api) {
                every { region.getPattern(any()) } answers {
                    if (secondArg<String>() == "STAGE-COUNTER") current else raw
                }
                every { region.exists(any(), any(), any()) } answers { matches }
            }
            every { raw.threshold(0.67) } returns filtered
            every { current.threshold(0.67) } returns currentFiltered
            every { filtered.findMatches(currentFiltered, 0.81) } answers {
                if (matches) sequenceOf(Match(region, 1.0)) else emptySequence()
            }
            tracker = StageTracker(api, state)
        }
    }

    @Test fun legacyUnchangedWaveUsesConfiguredThresholdAndKeepsTurn() {
        val f = Fixture(false)
        f.tracker.checkCurrentStage()
        f.state.nextTurn()
        f.tracker.checkCurrentStage()
        assertEquals(0, f.state.stage)
        assertEquals(0, f.state.turn)
        assertSame(f.raw, f.state.stageCountSnapshot)
        with(f.api) { verify(exactly = 1) { f.region.exists(f.raw, any(), 0.93) } }
        verify(exactly = 0) { f.raw.threshold(any()) }
        verify(exactly = 0) { f.raw.close() }
    }

    @Test fun changedWaveReleasesPreviousSnapshotAndResetsTurn() {
        val f = Fixture(false)
        f.tracker.checkCurrentStage()
        f.state.nextTurn()
        val replacement = mockk<Pattern>(relaxed = true)
        with(f.api) { every { f.region.getPattern("WAVE:1") } returns replacement }
        f.matches = false
        f.tracker.checkCurrentStage()
        assertEquals(1, f.state.stage)
        assertEquals(-1, f.state.turn)
        assertSame(replacement, f.state.stageCountSnapshot)
        verify(exactly = 1) { f.raw.close() }
    }

    @Test fun modernWaveFiltersBothImagesUsesGlobalThresholdAndReleasesTemporaries() {
        val f = Fixture(true)
        f.tracker.checkCurrentStage()
        f.tracker.checkCurrentStage()
        assertEquals(0, f.state.stage)
        assertSame(f.filtered, f.state.stageCountSnapshot)
        verify(exactly = 1) { f.filtered.findMatches(f.currentFiltered, 0.81) }
        verify(exactly = 1) { f.raw.close() }
        verify(exactly = 1) { f.current.close() }
        verify(exactly = 1) { f.currentFiltered.close() }
        verify(exactly = 0) { f.filtered.close() }
    }

    @Test fun failedSnapshotThresholdReleasesRawImage() {
        val f = Fixture(true)
        every { f.raw.threshold(any()) } throws IllegalStateException("threshold failed")
        assertFailsWith<IllegalStateException> { f.tracker.checkCurrentStage() }
        verify(exactly = 1) { f.raw.close() }
        assertNull(f.state.stageCountSnapshot)
    }

    @Test fun nextRunReleasesTheLastWaveSnapshot() {
        val f = Fixture(false)
        f.tracker.checkCurrentStage()
        f.state.nextTurn()
        f.state.nextRun()
        assertEquals(1, f.state.runs)
        assertEquals(-1, f.state.stage)
        assertNull(f.state.stageCountSnapshot)
        verify(exactly = 1) { f.raw.close() }
    }

    @Test fun closingBattleReleasesSnapshotOnceWithoutCountingAnotherRun() {
        val f = Fixture(true)
        f.tracker.checkCurrentStage()
        f.state.close()
        f.state.close()
        assertNull(f.state.stageCountSnapshot)
        assertEquals(0, f.state.runs)
        verify(exactly = 1) { f.filtered.close() }
    }
}
