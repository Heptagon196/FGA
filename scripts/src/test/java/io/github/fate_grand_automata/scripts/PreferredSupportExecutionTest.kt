package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.SupportImageKind
import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.enums.BondCEEffectEnum
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferences
import io.github.fate_grand_automata.scripts.supportSelection.*
import io.github.lib_automata.*
import io.mockk.*
import kotlin.test.*

/** Real selection/filter composition with controlled recognition results.
 * Synthetic regions identify rows; they are not game coordinate fixtures. */
class PreferredSupportExecutionTest {
    private class Fixture {
        val api = mockk<IFgoAutomataApi>(relaxed = true)
        val prefs = mockk<ISupportPreferences>(relaxed = true)
        val finder = mockk<SupportBoundsFinder>()
        val rows = List(4) { SupportBounds(Region(0, it * 500, 2200, 428)) }
        val full = Region(0, 0, 2400, 2400)
        val patterns = Images.entries.associateWith { mockk<Pattern>(relaxed = true, name = it.name) }
        val servant = mockk<Pattern>(relaxed = true, name = "servant")
        val cropped = mockk<Pattern>(relaxed = true, name = "cropped servant")
        val ce = mockk<Pattern>(relaxed = true, name = "ce")
        val friendName = mockk<Pattern>(relaxed = true, name = "friend name")
        val matches = mutableMapOf<Pattern, MutableList<Region>>()
        val clicks = mutableListOf<Region>()
        val thresholds = mutableListOf<Double?>()

        init {
            every { prefs.preferredServants } returns listOf("servant")
            every { prefs.preferredCEs } returns listOf("ce")
            every { prefs.friendNames } returns listOf("friend")
            every { api.prefs.support.mlbSimilarity } returns 0.91
            every { finder.all() } returns rows
            every { api.locations.support.listRegion } returns full
            every { api.locations.support.grandCeListRegion } returns full
            every { api.locations.support.friendRegion } returns full
            every { api.locations.support.friendsRegion } returns full
            every { api.locations.support.maxAscendedRegion } returns Region(300, 0, 40, 170)
            every { api.locations.support.limitBreakRegion } returns Region(300, 0, 40, 90)
            every { api.locations.support.grandCeLabelRegion } returns Region(400, 0, 60, 60)
            every { api.locations.support.grandCeRegion1 } returns Region(400, 100, 320, 94)
            every { api.locations.support.grandCeRegion3 } returns Region(400, 284, 320, 94)
            every { api.locations.support.bondCeRegion } returns Region(400, 192, 53, 55)
            every { api.locations.support.grandLimitBreakRegion } returns Region(700, 0, 40, 90)
            every { api.locations.support.topScrollbarRegion } returns Region(2300, 0, 50, 50)
            every { api.locations.support.bottomScrollbarRegion } returns Region(2300, 2300, 50, 50)
            every { api.images[any(), any()] } answers { patterns.getValue(firstArg()) }
            every { api.images.loadSupportPattern(SupportImageKind.Servant, "servant") } returns listOf(servant)
            every { api.images.loadSupportPattern(SupportImageKind.CE, "ce") } returns listOf(ce)
            every { api.images.loadSupportPattern(SupportImageKind.Friend, "friend") } returns listOf(friendName)
            every { servant.width } returns 100
            every { servant.height } returns 100
            every { servant.crop(any()) } returns cropped
            every { api.useSameSnapIn<SupportSelectionResult>(any()) } answers { firstArg<() -> SupportSelectionResult>()() }
            with(api) {
                every { any<Region>().findAll(any<Pattern>(), any()) } answers {
                    matches[secondArg<Pattern>()].orEmpty().filter { firstArg<Region>().contains(it) }.map { Match(it, 1.0) }
                }
                every { any<Region>().find(any<Pattern>(), any()) } answers {
                    matches[secondArg<Pattern>()]?.firstOrNull { firstArg<Region>().contains(it) }?.let { Match(it, 1.0) }
                }
                every { any<Region>().contains(any<Pattern>()) } answers { present(firstArg(), secondArg()) }
                every { any<Region>().exists(any(), any(), any()) } answers {
                    thresholds += arg<Double?>(3)
                    present(firstArg(), secondArg())
                }
                every { any<Region>().click(any()) } answers { clicks += firstArg<Region>() }
            }
        }

        private fun present(region: Region, pattern: Pattern) = matches[pattern].orEmpty().any { region.contains(it) }
        fun mark(pattern: Pattern, region: Region) { matches.getOrPut(pattern) { mutableListOf() } += region }
        fun servant(row: Int) = mark(cropped, Region(100, rows[row].region.y + 50, 85, 100))
        fun ce(row: Int) = mark(ce, Region(100, rows[row].region.y + 200, 100, 50))
        fun friend(row: Int, named: Boolean = true) {
            mark(patterns.getValue(Images.Friend), Region(2100, rows[row].region.y + 20, 30, 30))
            if (named) mark(friendName, Region(500, rows[row].region.y + 20, 100, 30))
        }
        fun select(): SupportSelectionResult {
            val stars = SupportSelectionStarChecker(api)
            val grand = SupportSelectionGrandChecker(api)
            return PreferredSupportSelection(prefs, api, finder, SupportFriendChecker(api),
                ServantSelection(api, prefs, stars, grand), CESelection(api, prefs, stars, grand),
                FriendSelection(api)).select()
        }
    }

    @Test fun servantCeAndNamedFriendMustMatchTheSameRow() {
        val f = Fixture()
        every { f.prefs.friendsOnly } returns true
        f.servant(0); f.friend(0)
        f.ce(1); f.friend(1)
        f.servant(2); f.ce(2); f.friend(2, named = false)
        f.servant(3); f.ce(3); f.friend(3)
        assertEquals(SupportSelectionResult.Done, f.select())
        assertEquals(listOf(f.rows[3].region), f.clicks)
    }

    @Test fun disablingFriendsOnlyDoesNotApplyTheStoredNameFilter() {
        val f = Fixture()
        f.servant(0); f.ce(0)
        assertEquals(SupportSelectionResult.Done, f.select())
        assertEquals(listOf(f.rows[0].region), f.clicks)
    }

    @Test fun noFriendsOnScreenRequestsRefreshWithoutSelectingStrangers() {
        val f = Fixture()
        every { f.prefs.friendsOnly } returns true
        f.servant(0); f.ce(0)
        assertEquals(SupportSelectionResult.Refresh, f.select())
        assertTrue(f.clicks.isEmpty())
        verify(exactly = 0) { f.finder.all() }
    }

    @Test fun requiredSkillsAreCheckedOnTheMatchingServantsRow() {
        val f = Fixture()
        every { f.prefs.skill2Max } returns true
        for (row in 0..1) { f.servant(row); f.ce(row) }
        f.mark(f.patterns.getValue(Images.SkillTen), Region(1700, f.rows[1].region.y + 325, 60, 50))
        assertEquals(SupportSelectionResult.Done, f.select())
        assertEquals(listOf(f.rows[1].region), f.clicks)
        assertTrue(0.68 in f.thresholds)
    }

    @Test fun ascensionAndMlbStarsMustBothBePresentAndUseConfiguredThreshold() {
        val f = Fixture()
        every { f.prefs.maxAscended } returns true
        every { f.prefs.mlb } returns true
        for (row in 0..1) {
            f.servant(row); f.ce(row)
            f.mark(f.patterns.getValue(Images.LimitBroken), Region(305, f.rows[row].region.y + 60, 10, 10))
        }
        f.mark(f.patterns.getValue(Images.LimitBroken), Region(305, f.rows[1].region.y + 240, 10, 10))
        assertEquals(SupportSelectionResult.Done, f.select())
        assertEquals(listOf(f.rows[1].region), f.clicks)
        assertTrue(0.91 in f.thresholds)
    }

    @Test fun emptyPreferredCriteriaStopWithTheOriginalReason() {
        val f = Fixture()
        every { f.prefs.preferredServants } returns emptyList()
        every { f.prefs.preferredCEs } returns emptyList()
        assertEquals(AutoBattle.ExitReason.SupportSelectionPreferredNotSet,
            assertFailsWith<AutoBattle.BattleExitException> { f.select() }.reason)
        assertTrue(f.clicks.isEmpty())
    }

    @Test fun grandBothSlotsCanMatchTwoOccurrencesOfTheSameCeImage() {
        val f = Fixture()
        every { f.prefs.grandServant } returns true
        every { f.prefs.requireBothNormalAndRewardMatch } returns true
        every { f.prefs.preferredServants } returns emptyList()
        every { f.prefs.bondCEEffect } returns BondCEEffectEnum.Ignore
        f.mark(f.patterns.getValue(Images.GrandCeLabel), Region(410, 50, 20, 20))
        f.mark(f.ce, Region(410, 110, 100, 50))
        f.mark(f.ce, Region(410, 294, 100, 50))
        assertEquals(SupportSelectionResult.Done, f.select())
        assertEquals(listOf(f.rows[0].region), f.clicks)
    }

    @Test fun grandBothSlotsDoesNotAcceptOneSlotOrTheBondSlot() {
        // Missing, bond-slot, and another support row must all fail the pair.
        for (secondY in listOf<Int?>(null, 200, 794)) {
            val f = Fixture()
            every { f.prefs.grandServant } returns true
            every { f.prefs.requireBothNormalAndRewardMatch } returns true
            every { f.prefs.preferredServants } returns emptyList()
            every { f.prefs.bondCEEffect } returns BondCEEffectEnum.Ignore
            f.mark(f.patterns.getValue(Images.GrandCeLabel), Region(410, 50, 20, 20))
            f.mark(f.ce, Region(410, 110, 100, 50))
            if (secondY != null) f.mark(f.ce, Region(410, secondY, 100, 50))
            assertEquals(SupportSelectionResult.EarlyRefresh, f.select())
            assertTrue(f.clicks.isEmpty())
        }
    }

    @Test fun grandRewardOnlyStillChecksTheRequestedBondEffect() {
        for ((effect, image) in listOf(BondCEEffectEnum.Default to Images.BondCeEffectDefault,
            BondCEEffectEnum.NP to Images.BondCeEffectNP)) {
            val f = Fixture()
            every { f.prefs.grandServant } returns true
            every { f.prefs.preferredServants } returns emptyList()
            every { f.prefs.bondCEEffect } returns effect
            f.mark(f.patterns.getValue(Images.GrandCeLabel), Region(410, 50, 20, 20))
            f.mark(f.ce, Region(410, 294, 100, 50))
            assertEquals(SupportSelectionResult.EarlyRefresh, f.select())
            assertTrue(f.clicks.isEmpty())
            f.mark(f.patterns.getValue(image), Region(410, 202, 20, 20))
            assertEquals(SupportSelectionResult.Done, f.select())
            assertEquals(listOf(f.rows[0].region), f.clicks)
        }
    }

    @Test fun grandBothSlotsRequiresEachMatchedCeToBeMlb() {
        val f = Fixture()
        every { f.prefs.grandServant } returns true
        every { f.prefs.requireBothNormalAndRewardMatch } returns true
        every { f.prefs.mlb } returns true
        every { f.prefs.preferredServants } returns emptyList()
        every { f.prefs.bondCEEffect } returns BondCEEffectEnum.Ignore
        f.mark(f.patterns.getValue(Images.GrandCeLabel), Region(410, 50, 20, 20))
        f.mark(f.ce, Region(410, 110, 100, 50))
        f.mark(f.ce, Region(410, 294, 100, 50))
        f.mark(f.patterns.getValue(Images.LimitBroken), Region(705, 120, 10, 10))
        assertEquals(SupportSelectionResult.EarlyRefresh, f.select())
        assertTrue(f.clicks.isEmpty())
        f.mark(f.patterns.getValue(Images.LimitBroken), Region(705, 304, 10, 10))
        assertEquals(SupportSelectionResult.Done, f.select())
        assertEquals(listOf(f.rows[0].region), f.clicks)
    }
}
