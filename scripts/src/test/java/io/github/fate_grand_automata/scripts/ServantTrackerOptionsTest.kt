package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.models.*
import io.github.fate_grand_automata.scripts.modules.ServantTracker
import io.github.fate_grand_automata.scripts.prefs.IBattleConfig
import io.github.lib_automata.*
import io.mockk.*
import kotlin.test.*

class ServantTrackerOptionsTest {
    private class Fixture(skip: Boolean = false, ownSupport: Boolean = false) {
        val api = mockk<IFgoAutomataApi>(relaxed = true)
        val battleConfig = mockk<IBattleConfig>(relaxed = true)
        val exist = mockk<Pattern>()
        val support = mockk<Pattern>()
        val cardSupport = mockk<Pattern>()
        val crops = mutableListOf<Pair<String, Pattern>>()
        val clicks = mutableListOf<Location>()
        var sameServant = true
        val tracker: ServantTracker
        init {
            every { api.prefs.skipServantFaceCardCheck } returns skip
            every { api.prefs.treatSupportLikeOwnServant } returns ownSupport
            every { api.images[Images.ServantExist] } returns exist
            every { api.images[Images.ServantCheckSupport] } returns support
            every { api.images[Images.Support] } returns cardSupport
            every { api.useSameSnapIn<Unit>(any()) } answers { firstArg<() -> Unit>()() }
            for (slot in FieldSlot.list) {
                every { api.locations.battle.servantPresentRegion(slot) } returns Region(slot.position * 100, 10, 20, 20)
                every { api.locations.battle.servantChangeSupportCheckRegion(slot) } returns Region(slot.position * 100, 30, 20, 20)
                every { api.locations.battle.servantChangeCheckRegion(slot) } returns Region(slot.position * 100, 50, 20, 20)
                every { api.locations.battle.servantOpenDetailsClick(slot) } returns Location(slot.position * 100, 70)
                for ((i, skill) in slot.skills().withIndex()) {
                    every { api.locations.battle.imageRegion(skill) } returns Region(slot.position * 100, 100 + i * 20, 20, 20)
                }
            }
            every { api.locations.battle.servantDetailsInfoClick } returns Location(1, 1)
            every { api.locations.battle.extraInfoWindowCloseClick } returns Location(2, 2)
            every { api.locations.battle.servantDetailsFaceCardRegion } returns Region(10, 200, 20, 20)
            every { api.locations.battle.servantNpCardTypeRegion } returns Region(40, 200, 20, 20)
            for (card in CommandCard.Face.list) {
                every { api.locations.attack.supportCheckRegion(card) } returns Region(card.index * 100, 300, 20, 20)
                every { api.locations.attack.servantMatchRegion(card) } returns Region(card.index * 100, 400, 20, 20)
            }
            with(api) {
                every { any<Region>().exists(any<Pattern>(), any(), any()) } answers {
                    firstArg<Region>() == Region(100, 10, 20, 20)
                }
                every { any<Region>().contains(any<Pattern>()) } answers {
                    val region = firstArg<Region>()
                    when (secondArg<Pattern>()) {
                        support -> region == Region(100, 30, 20, 20)
                        cardSupport -> region == Region(100, 300, 20, 20)
                        else -> sameServant
                    }
                }
                every { any<Region>().getPattern(any()) } answers {
                    mockk<Pattern>(relaxed = true).also { crops += secondArg<String>() to it }
                }
                every { any<Location>().click(any()) } answers { clicks += firstArg<Location>() }
                every { any<Region>().find(any<Pattern>(), any()) } answers { Match(firstArg(), 0.95) }
            }
            tracker = ServantTracker(api, battleConfig)
        }
    }

    @Test fun normalSupportUsesSupportCardMarksForFaceCards() {
        val f = Fixture()
        f.tracker.beginTurn()
        assertEquals(mapOf<FieldSlot, TeamSlot>(FieldSlot.A to TeamSlot.A), f.tracker.deployed)
        assertEquals(listOf(Location(100, 70), Location(1, 1), Location(2, 2)), f.clicks)
        assertEquals(6, f.crops.size)
        assertEquals(mapOf<TeamSlot, Collection<CommandCard.Face>>(TeamSlot.A to setOf(CommandCard.Face.A)), f.tracker.faceCardsGroupedByServant())
        f.tracker.close()
    }

    @Test fun treatingSupportAsOwnedCollectsPortraitAndUsesPortraitMatches() {
        val f = Fixture(ownSupport = true)
        f.tracker.beginTurn()
        assertEquals(listOf(Location(100, 70), Location(1, 1), Location(2, 2)), f.clicks)
        assertEquals(1, f.crops.count { it.first.startsWith("Face ") })
        assertEquals(CommandCard.Face.list.toSet(), f.tracker.faceCardsGroupedByServant().getValue(TeamSlot.A).toSet())
        with(f.api) { verify(exactly = 0) { any<Region>().contains(f.support) } }
        f.tracker.close()
    }

    @Test fun skippingFaceChecksStillTracksDeploymentButDoesNotCaptureOrMatchPortraits() {
        val f = Fixture(skip = true, ownSupport = true)
        f.tracker.beginTurn()
        assertEquals(mapOf<FieldSlot, TeamSlot>(FieldSlot.A to TeamSlot.A), f.tracker.deployed)
        assertTrue(f.clicks.isEmpty())
        assertEquals(4, f.crops.size)
        assertTrue(f.tracker.faceCardsGroupedByServant().isEmpty())
        with(f.api) { verify(exactly = 0) { any<Region>().find(any<Pattern>(), any()) } }
        f.tracker.close()
    }

    @Test fun replacingSupportReleasesItsPreviousCheckAndSkillImages() {
        val f = Fixture()
        f.tracker.beginTurn()
        val previous = f.crops.map { it.second }
        f.tracker.nextRun()
        f.sameServant = false
        f.tracker.beginTurn()
        assertEquals(12, f.crops.size)
        previous.forEach { verify(exactly = 1) { it.close() } }
        f.tracker.close()
        f.crops.forEach { (_, image) -> verify(exactly = 1) { image.close() } }
    }

    @Test fun closingTrackerTwiceReleasesEachPortraitOnlyOnce() {
        val f = Fixture(ownSupport = true)
        f.tracker.beginTurn()
        f.tracker.close()
        f.tracker.close()
        f.crops.forEach { (_, image) -> verify(exactly = 1) { image.close() } }
    }
}
