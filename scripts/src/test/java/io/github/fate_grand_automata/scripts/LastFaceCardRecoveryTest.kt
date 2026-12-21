package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.modules.CardSelectionNotAcknowledgedException
import io.github.fate_grand_automata.scripts.modules.recoverLastFaceCard
import io.github.fate_grand_automata.scripts.modules.LastFaceCardRecovery
import io.github.fate_grand_automata.scripts.enums.GameServer
import io.github.fate_grand_automata.scripts.models.CommandCard
import io.github.lib_automata.Location
import io.github.lib_automata.Pattern
import io.github.lib_automata.Region
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LastFaceCardRecoveryTest {
    @Test fun screenConfirmationRetriesOnlyTheMissingThirdCard() {
        val api = mockk<IFgoAutomataApi>(relaxed = true)
        val back = Region(2290, 1315, 220, 100)
        val regions = CommandCard.Face.list.associateWith { Region((it.index - 1) * 512, 900, 512, 280) }
        val patterns = listOf(Images.CardSelectionBack, Images.CardSelectedFirst,
            Images.CardSelectedSecond, Images.CardSelected).associateWith { mockk<Pattern>() }
        val lastLocation = Location(1300, 1000)
        var picking = true
        val clicks = mutableListOf<Location>()
        every { api.prefs.gameServer } returns GameServer.Cn
        every { api.locations.attack.selectionBackRegion } returns back
        every { api.locations.attack.selectedCardRegion(any()) } answers { regions.getValue(firstArg()) }
        every { api.locations.attack.clickLocation(CommandCard.Face.C) } returns lastLocation
        every { api.images.hasServerImage(any(), GameServer.Cn) } returns true
        every { api.images[any(), any()] } answers { patterns.getValue(firstArg()) }
        every { api.useSameSnapIn<Boolean>(any()) } answers { firstArg<() -> Boolean>()() }
        with(api) {
            every { any<Region>().exists(any(), any(), any()) } answers {
                val region = firstArg<Region>()
                val pattern = secondArg<Pattern>()
                picking && when (pattern) {
                    patterns[Images.CardSelectionBack] -> region == back
                    patterns[Images.CardSelectedFirst] -> region == regions[CommandCard.Face.A]
                    patterns[Images.CardSelectedSecond] -> region == regions[CommandCard.Face.E]
                    else -> false
                }
            }
            every { any<Location>().click(any()) } answers {
                clicks.add(firstArg()); picking = false
            }
        }
        LastFaceCardRecovery(api).recover(listOf(CommandCard.Face.A, CommandCard.Face.E, CommandCard.Face.C))
        assertEquals(listOf(lastLocation), clicks)
    }

    @Test fun nonCnServerRecoversWhenServerTemplatesExist() {
        val api = mockk<IFgoAutomataApi>(relaxed = true)
        val back = Region(2290, 1315, 220, 100)
        val regions = CommandCard.Face.list.associateWith { Region((it.index - 1) * 512, 900, 512, 280) }
        val patterns = listOf(Images.CardSelectionBack, Images.CardSelectedFirst,
            Images.CardSelectedSecond, Images.CardSelected).associateWith { mockk<Pattern>() }
        val lastLocation = Location(1300, 1000)
        var picking = true
        val clicks = mutableListOf<Location>()
        every { api.prefs.gameServer } returns GameServer.Jp.Original
        every { api.locations.attack.selectionBackRegion } returns back
        every { api.locations.attack.selectedCardRegion(any()) } answers { regions.getValue(firstArg()) }
        every { api.locations.attack.clickLocation(CommandCard.Face.C) } returns lastLocation
        every { api.images.hasServerImage(any(), GameServer.Jp.Original) } returns true
        every { api.images[any(), any()] } answers { patterns.getValue(firstArg()) }
        every { api.useSameSnapIn<Boolean>(any()) } answers { firstArg<() -> Boolean>()() }
        with(api) {
            every { any<Region>().exists(any(), any(), any()) } answers {
                val region = firstArg<Region>()
                val pattern = secondArg<Pattern>()
                picking && when (pattern) {
                    patterns[Images.CardSelectionBack] -> region == back
                    patterns[Images.CardSelectedFirst] -> region == regions[CommandCard.Face.A]
                    patterns[Images.CardSelectedSecond] -> region == regions[CommandCard.Face.E]
                    else -> false
                }
            }
            every { any<Location>().click(any()) } answers {
                clicks.add(firstArg()); picking = false
            }
        }
        LastFaceCardRecovery(api).recover(listOf(CommandCard.Face.A, CommandCard.Face.E, CommandCard.Face.C))
        assertEquals(listOf(lastLocation), clicks)
    }

    @Test fun skipsRecoveryWhenServerTemplatesAreMissing() {
        val api = mockk<IFgoAutomataApi>(relaxed = true)
        val clicks = mutableListOf<Location>()
        every { api.prefs.gameServer } returns GameServer.Jp.Original
        every { api.images.hasServerImage(any(), any()) } returns false
        with(api) {
            every { any<Location>().click(any()) } answers { clicks.add(firstArg()) }
        }
        LastFaceCardRecovery(api).recover(listOf(CommandCard.Face.A, CommandCard.Face.E, CommandCard.Face.C))
        assertEquals(emptyList(), clicks)
    }

    @Test fun acknowledgedSelectionDoesNotClickAgain() {
        var clicks = 0
        recoverLastFaceCard({ false }, { clicks++ }, {})
        assertEquals(0, clicks)
    }

    @Test fun droppedFinalClickIsRetriedWithoutReplayingTheSequence() {
        val clicks = mutableListOf(1, 5, 3)
        var pending = true
        recoverLastFaceCard({ pending }, { clicks.add(3); pending = false }, {})
        assertEquals(listOf(1, 5, 3, 3), clicks)
    }

    @Test fun persistentMissingAcknowledgmentIsBounded() {
        var clicks = 0
        assertFailsWith<CardSelectionNotAcknowledgedException> {
            recoverLastFaceCard({ true }, { clicks++ }, {})
        }
        assertEquals(2, clicks)
    }
}
