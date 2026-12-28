package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.enums.GameServer
import io.github.fate_grand_automata.scripts.enums.RefillResourceEnum
import io.github.fate_grand_automata.scripts.locations.AttackScreenLocations
import io.github.fate_grand_automata.scripts.locations.Locations
import io.github.fate_grand_automata.scripts.locations.ScriptAreaTransforms
import io.github.fate_grand_automata.scripts.modules.Refill
import io.github.fate_grand_automata.scripts.prefs.IPreferences
import io.github.lib_automata.Location
import io.github.lib_automata.Match
import io.github.lib_automata.Pattern
import io.github.lib_automata.PlatformImpl
import io.github.lib_automata.RealScale
import io.github.lib_automata.Region
import io.github.lib_automata.Size
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

class RefillInsufficientAppleTest {

    private class Harness(
        val resources: List<RefillResourceEnum>,
        var appleCount: Int = 10,
        var waitForApRegen: Boolean = false,
        val onGetPattern: (Region, String) -> Pattern,
        val onSupportVisible: () -> Boolean = { true },
    ) {
        val clicks = mutableListOf<Location>()
        val waitsMs = mutableListOf<Long>()
        val notifications = mutableListOf<ScriptNotify>()
        val consumedEvents = mutableListOf<Triple<RefillResourceEnum, Int, Int>>()
        var openPatterns = 0

        val scrollTop = Location(750, 300)
        val scrollBottom = Location(750, 1040)
        val copperClick = Location(-530, 980)
        val bronzeClick = Location(-530, 1140)
        val silverClick = Location(-530, 922)
        val goldClick = Location(-530, 634)
        val sqClick = Location(-530, 345)
        val staminaOkClick = Location(370, 1120)
        val staminaCloseClick = Location(0, 1240)
        val staminaOkRegion = Region(220, 1060, 300, 120)
        val staminaScreenRegion = Region(-680, 200, 300, 300)
        val supportCheckRegion = Region(10, 10, 100, 100)

        val api: IFgoAutomataApi
        val refill: Refill

        init {
            val base = mockk<IFgoAutomataApi>(relaxed = true)
            val imgCache = Images.entries.associateWith { mockk<Pattern>(relaxed = true) }
            every { base.images[any()] } answers { imgCache.getValue(firstArg()) }
            every { base.images[any(), any()] } answers { imgCache.getValue(firstArg()) }
            every { base.locations.staminaScreenRegion } returns staminaScreenRegion
            every { base.locations.staminaOkRegion } returns staminaOkRegion
            every { base.locations.staminaOkClick } returns staminaOkClick
            every { base.locations.staminaCloseClick } returns staminaCloseClick
            every { base.locations.support.screenCheckRegion } returns supportCheckRegion
            every { base.locations.locate(RefillResourceEnum.Copper) } returns listOf(scrollBottom, copperClick)
            every { base.locations.locate(RefillResourceEnum.Bronze) } returns listOf(scrollTop, bronzeClick)
            every { base.locations.locate(RefillResourceEnum.Silver) } returns listOf(scrollTop, silverClick)
            every { base.locations.locate(RefillResourceEnum.Gold) } returns listOf(scrollTop, goldClick)
            every { base.locations.locate(RefillResourceEnum.SQ) } returns listOf(scrollTop, sqClick)
            every { base.locations.refillResourceRowRegion(any()) } answers {
                when (firstArg<RefillResourceEnum>()) {
                    RefillResourceEnum.Copper -> Region(-300, 910, 800, 100)
                    RefillResourceEnum.Bronze -> Region(-300, 1110, 800, 60)
                    RefillResourceEnum.Silver -> Region(-300, 852, 800, 100)
                    RefillResourceEnum.Gold -> Region(-300, 564, 800, 100)
                    RefillResourceEnum.SQ -> Region(-300, 275, 800, 100)
                }
            }
            every { base.prefs.selectedServerConfigPref.resources } answers { resources }
            every { base.prefs.selectedServerConfigPref.currentAppleCount } answers { appleCount }
            every { base.prefs.selectedServerConfigPref.currentAppleCount = any() } answers {
                appleCount = firstArg()
            }
            every { base.prefs.selectedServerConfigPref.waitForAPRegen } answers { waitForApRegen }
            every { base.messages.notify(any()) } answers {
                notifications += firstArg<ScriptNotify>()
            }

            api = object : IFgoAutomataApi by base {
                override fun <T> useSameSnapIn(block: () -> T): T = block()

                override fun Region.getPattern(tag: String): Pattern = onGetPattern(this, tag)

                override fun Duration.wait(applyMultiplier: Boolean) {
                    waitsMs += inWholeMilliseconds
                }

                override fun Location.click(times: Int) {
                    repeat(times) { clicks += this }
                }

                override operator fun Region.contains(image: Pattern): Boolean = exists(image)

                override fun Region.exists(image: Pattern, timeout: Duration, similarity: Double?): Boolean =
                    when {
                        this == staminaScreenRegion && image === base.images[Images.Stamina] -> true
                        this == supportCheckRegion && image === base.images[Images.SupportScreen] -> onSupportVisible()
                        else -> false
                    }
            }
            refill = Refill(api).apply {
                onRefillConsumed = { res, total, sq -> consumedEvents += Triple(res, total, sq) }
            }
        }

        fun fakePattern(
            label: String,
            isBlack: Boolean = false,
            thresholdIsBlack: Boolean = false,
        ): Pattern {
            openPatterns++
            val p = mockk<Pattern>(relaxed = true)
            every { p.width } returns 150
            every { p.height } returns 60
            every { p.tag } returns label
            every { p.isBlack() } returns isBlack
            every { p.findBestMatch(any(), any()) } answers {
                val other = firstArg<Pattern>()
                if (other.tag == label) Match(Region(0, 0, 150, 60), 0.99) else null
            }
            every { p.threshold(any()) } answers {
                openPatterns++
                val thr = mockk<Pattern>(relaxed = true)
                every { thr.width } returns 150
                every { thr.height } returns 60
                every { thr.isBlack() } returns thresholdIsBlack
                every { thr.close() } answers { openPatterns-- }
                thr
            }
            every { p.close() } answers { openPatterns-- }
            return p
        }
    }

    @Test
    fun `greyed-out Copper apple with no confirm dialog never clicks OK and exits cleanly with APRanOut on 2nd consecutive failure`() {
        lateinit var h: Harness
        h = Harness(
            resources = listOf(RefillResourceEnum.Copper),
            appleCount = 50,
            onGetPattern = { _, tag ->
                if (tag == "refill-row-disabled-check") {
                    h.fakePattern("copper-row-dimmed", isBlack = false, thresholdIsBlack = true)
                } else {
                    h.fakePattern("ap-list-static-no-confirm", isBlack = false)
                }
            },
        )

        // Attempt 1: confirm dialog never appears -> must NOT click OK, must NOT count refill, closes AP dialog cleanly
        h.refill.refill()
        assertEquals(0, h.refill.timesRefilled, "Must not increment timesRefilled when confirm modal never opened")
        assertEquals(1, h.refill.consecutiveUnconfirmedRefills)
        assertTrue(h.consumedEvents.isEmpty(), "Must not invoke onRefillConsumed without a confirmed refill")
        assertFalse(h.staminaOkClick in h.clicks, "Must NEVER blindly click staminaOkClick on greyed-out apple")
        assertEquals(listOf(h.scrollBottom, h.copperClick, h.staminaCloseClick), h.clicks)
        assertEquals(0, h.openPatterns, "All captured patterns must be closed")

        // Attempt 2: consecutive unconfirmed attempt -> exits immediately with APRanOut instead of looping forever!
        val exit = assertFailsWith<AutoBattle.BattleExitException> {
            h.refill.refill()
        }
        assertEquals(AutoBattle.ExitReason.APRanOut, exit.reason)
        assertEquals(0, h.refill.timesRefilled)
        assertEquals(2, h.refill.consecutiveUnconfirmedRefills)
        assertFalse(h.staminaOkClick in h.clicks, "Must still never click staminaOkClick before APRanOut")
        assertTrue(h.consumedEvents.isEmpty())
        assertEquals(0, h.openPatterns)
    }

    @Test
    fun `Copper succeeds while sufficient then exits cleanly with APRanOut once remaining count drops below 4`() {
        var copperRemaining = 5 // 1 refill consumes 4, leaving 1 (< 4 -> greyed out)
        val okFrames = ArrayDeque(listOf("before-ok", "confirm-modal", "confirm-modal"))
        lateinit var h: Harness
        h = Harness(
            resources = listOf(RefillResourceEnum.Copper),
            appleCount = 20,
            onGetPattern = { _, tag ->
                if (copperRemaining >= 4) {
                    h.fakePattern(okFrames.removeFirst(), isBlack = false)
                } else if (tag == "refill-row-disabled-check") {
                    h.fakePattern("copper-row-dimmed", isBlack = false, thresholdIsBlack = true)
                } else {
                    h.fakePattern("ap-list-static", isBlack = false)
                }
            },
        )

        // Run 1: Copper has 5 >= 4 -> succeeds cleanly!
        h.refill.refill()
        assertEquals(1, h.refill.timesRefilled)
        assertEquals(0, h.refill.consecutiveUnconfirmedRefills)
        assertEquals(listOf(Triple(RefillResourceEnum.Copper, 1, 0)), h.consumedEvents)
        copperRemaining = 1 // Now greyed out!

        // Run 2 (fail 1): closes dialog, does NOT click OK again
        h.refill.refill()
        assertEquals(1, h.refill.timesRefilled)
        assertEquals(1, h.refill.consecutiveUnconfirmedRefills)
        assertEquals(1, h.clicks.count { it == h.staminaOkClick })

        // Run 3 (fail 2): stops cleanly with APRanOut
        val exit = assertFailsWith<AutoBattle.BattleExitException> {
            h.refill.refill()
        }
        assertEquals(AutoBattle.ExitReason.APRanOut, exit.reason)
        assertEquals(1, h.refill.timesRefilled)
        assertEquals(1, h.clicks.count { it == h.staminaOkClick })

        // autoDecrement only subtracts the 1 real refill, not the failed attempts
        h.refill.autoDecrement()
        assertEquals(19, h.appleCount)
        assertEquals(0, h.openPatterns)
    }

    @Test
    fun `multi-resource refill falls back from greyed-out Copper to Gold in same cycle and skips exhausted Copper on next cycle`() {
        var activeResource: RefillResourceEnum? = null
        val goldConfirmFrames = ArrayDeque(
            listOf(
                "before-gold-1", "gold-confirm-1", "gold-confirm-1",
                "before-gold-2", "gold-confirm-2", "gold-confirm-2",
            ),
        )
        lateinit var h: Harness
        h = Harness(
            resources = listOf(RefillResourceEnum.Copper, RefillResourceEnum.Gold),
            appleCount = 5,
            onGetPattern = { _, tag ->
                when {
                    tag == "refill-row-disabled-check" ->
                        h.fakePattern("copper-row-dimmed", isBlack = false, thresholdIsBlack = true)
                    activeResource == RefillResourceEnum.Gold || (tag == "refill-ok-before" && h.clicks.lastOrNull() == h.scrollTop) -> {
                        activeResource = RefillResourceEnum.Gold
                        h.fakePattern(goldConfirmFrames.removeFirst(), isBlack = false)
                    }
                    else -> {
                        activeResource = RefillResourceEnum.Copper
                        h.fakePattern("copper-static-no-confirm", isBlack = false)
                    }
                }
            },
        )

        // Cycle 1: Copper fails (greyed out), falls back immediately to Gold (with scroll settle), clicks OK once for Gold!
        h.refill.refill()
        assertEquals(1, h.refill.timesRefilled)
        assertEquals(0, h.refill.consecutiveUnconfirmedRefills)
        assertEquals(listOf(Triple(RefillResourceEnum.Gold, 1, 0)), h.consumedEvents)
        assertEquals(
            listOf(
                h.scrollBottom,
                h.copperClick,
                h.scrollTop,
                h.goldClick,
                h.staminaOkClick,
            ),
            h.clicks,
        )
        // Verify scroll settle wait (250ms) happened both scrolling DOWN to Copper AND scrolling BACK UP to Gold!
        assertEquals(2, h.waitsMs.count { it == Refill.REFILL_COPPER_SCROLL_WAIT_MS })

        // Cycle 2: Copper was confirmed visibly greyed-out in Cycle 1, so Refill skips directly to Gold!
        h.clicks.clear()
        h.refill.refill()
        assertEquals(2, h.refill.timesRefilled)
        assertEquals(listOf(h.scrollTop, h.goldClick, h.staminaOkClick), h.clicks)
        assertEquals(
            listOf(
                Triple(RefillResourceEnum.Gold, 1, 0),
                Triple(RefillResourceEnum.Gold, 2, 0),
            ),
            h.consumedEvents,
        )
        assertEquals(0, h.openPatterns)
    }

    @Test
    fun `multi-resource refill exits cleanly with APRanOut when all configured resources fail twice`() {
        lateinit var h: Harness
        h = Harness(
            resources = listOf(RefillResourceEnum.Copper, RefillResourceEnum.Bronze),
            appleCount = 5,
            onGetPattern = { _, tag ->
                if (tag == "refill-row-disabled-check") {
                    h.fakePattern("dimmed", isBlack = false, thresholdIsBlack = true)
                } else {
                    h.fakePattern("static-no-modal", isBlack = false)
                }
            },
        )

        // Cycle 1: neither opens confirm -> closes dialog without clicking OK
        h.refill.refill()
        assertEquals(0, h.refill.timesRefilled)
        assertFalse(h.staminaOkClick in h.clicks)
        assertTrue(h.staminaCloseClick in h.clicks)

        // Cycle 2: still neither opens confirm -> stops cleanly with APRanOut
        val exit = assertFailsWith<AutoBattle.BattleExitException> {
            h.refill.refill()
        }
        assertEquals(AutoBattle.ExitReason.APRanOut, exit.reason)
        assertEquals(0, h.refill.timesRefilled)
        assertFalse(h.staminaOkClick in h.clicks)
        assertEquals(0, h.openPatterns)
    }

    @Test
    fun `transient missed tap recovers on retry and resets consecutive failure counter`() {
        var attempt = 0
        val confirmFrames = ArrayDeque(listOf("before-2", "confirm-2", "confirm-2"))
        lateinit var h: Harness
        h = Harness(
            resources = listOf(RefillResourceEnum.Copper),
            appleCount = 5,
            onGetPattern = { _, tag ->
                when {
                    tag == "refill-row-disabled-check" -> h.fakePattern("bright-row", isBlack = false, thresholdIsBlack = false)
                    attempt == 1 -> h.fakePattern(confirmFrames.removeFirst(), isBlack = false)
                    else -> h.fakePattern("static-miss", isBlack = false)
                }
            },
        )

        // Attempt 0: transient miss
        h.refill.refill()
        assertEquals(0, h.refill.timesRefilled)
        assertEquals(1, h.refill.consecutiveUnconfirmedRefills)

        // Attempt 1: succeeds and resets counter
        attempt = 1
        h.refill.refill()
        assertEquals(1, h.refill.timesRefilled)
        assertEquals(0, h.refill.consecutiveUnconfirmedRefills)

        // Attempt 2: another isolated miss must NOT immediately throw APRanOut (counter is 1, not 2)
        attempt = 2
        h.refill.refill()
        assertEquals(1, h.refill.timesRefilled)
        assertEquals(1, h.refill.consecutiveUnconfirmedRefills)
        assertEquals(0, h.openPatterns)
    }

    @Test
    fun `exhausted greyed-out apple falls back to waitForAPRegen when user enabled AP regen wait`() {
        lateinit var h: Harness
        h = Harness(
            resources = listOf(RefillResourceEnum.Copper),
            appleCount = 10,
            waitForApRegen = true,
            onGetPattern = { _, tag ->
                if (tag == "refill-row-disabled-check") {
                    h.fakePattern("copper-dimmed", isBlack = false, thresholdIsBlack = true)
                } else {
                    h.fakePattern("static-no-confirm", isBlack = false)
                }
            },
        )

        // Attempt 1: unconfirmed -> closes dialog
        h.refill.refill()
        assertTrue(h.notifications.isEmpty())

        // Attempt 2: hits threshold with waitForAPRegen=true -> waits 60s and notifies WaitForAPRegen instead of throwing
        h.refill.refill()
        assertEquals(0, h.refill.timesRefilled)
        assertEquals(0, h.refill.consecutiveUnconfirmedRefills)
        assertEquals(1, h.notifications.filterIsInstance<ScriptNotify.WaitForAPRegen>().size)
        assertTrue(60_000L in h.waitsMs)
        assertFalse(h.staminaOkClick in h.clicks)
        assertEquals(0, h.openPatterns)
    }

    @Test
    fun `normal successful Copper, Gold, and SQ refills remain completely unaffected`() {
        for (resource in listOf(RefillResourceEnum.Copper, RefillResourceEnum.Gold, RefillResourceEnum.SQ)) {
            val frames = ArrayDeque(listOf("before", "confirm-modal", "confirm-modal"))
            lateinit var h: Harness
            h = Harness(
                resources = listOf(resource),
                appleCount = 3,
                onGetPattern = { _, _ -> h.fakePattern(frames.removeFirst(), isBlack = false) },
            )

            h.refill.refill()
            assertEquals(1, h.refill.timesRefilled, "resource=$resource")
            assertEquals(if (resource == RefillResourceEnum.SQ) 1 else 0, h.refill.timesSqRefilled)
            assertEquals(0, h.refill.consecutiveUnconfirmedRefills)
            assertEquals(1, h.clicks.count { it == h.staminaOkClick })
            assertEquals(0, h.openPatterns)
        }
    }

    @Test
    fun `isPatternVisiblyDisabled cleanly distinguishes dimmed greyed-out rows from enabled rows and blank black frames`() {
        fun makePattern(w: Int, h: Int, isBlack: Boolean, thrBlack: Boolean): Pattern {
            val p = mockk<Pattern>(relaxed = true)
            every { p.width } returns w
            every { p.height } returns h
            every { p.isBlack() } returns isBlack
            every { p.threshold(any()) } answers {
                mockk<Pattern>(relaxed = true).also { thr ->
                    every { thr.isBlack() } returns thrBlack
                }
            }
            return p
        }

        val enabledRow = makePattern(400, 50, isBlack = false, thrBlack = false)
        val greyedOutRow = makePattern(400, 50, isBlack = false, thrBlack = true)
        val solidBlackSynthetic = makePattern(400, 50, isBlack = true, thrBlack = true)
        val emptyPattern = makePattern(0, 0, isBlack = false, thrBlack = true)

        assertFalse(Refill.isPatternVisiblyDisabled(enabledRow))
        assertTrue(Refill.isPatternVisiblyDisabled(greyedOutRow))
        assertFalse(Refill.isPatternVisiblyDisabled(solidBlackSynthetic))
        assertFalse(Refill.isPatternVisiblyDisabled(emptyPattern))
    }

    @Test
    fun `synthetic solid-black blank frame preserves single-resource fallback while keeping multi-resource SQ-safe`() {
        // Single-resource on solid-black synthetic frame (mirrors FgaScriptSessionTest): clicks OK in <= 3 captures
        var singleCaptures = 0
        lateinit var singleH: Harness
        singleH = Harness(
            resources = listOf(RefillResourceEnum.Gold),
            appleCount = 2,
            onGetPattern = { _, _ ->
                singleCaptures++
                singleH.fakePattern("all-black", isBlack = true, thresholdIsBlack = true)
            },
        )
        singleH.refill.refill()
        assertEquals(1, singleH.refill.timesRefilled)
        assertTrue(singleH.staminaOkClick in singleH.clicks)
        assertTrue(singleCaptures <= 3, "Blank-frame pre-OK must stay <= 3 captures, got $singleCaptures")
        assertEquals(0, singleH.openPatterns)

        // Multi-resource [Gold, SQ] on solid-black synthetic frame: MUST NOT blindly click OK (SQ-safe!)
        lateinit var multiH: Harness
        multiH = Harness(
            resources = listOf(RefillResourceEnum.Gold, RefillResourceEnum.SQ),
            appleCount = 2,
            onGetPattern = { _, _ -> multiH.fakePattern("all-black", isBlack = true, thresholdIsBlack = true) },
        )
        multiH.refill.refill()
        assertEquals(0, multiH.refill.timesRefilled)
        assertFalse(multiH.staminaOkClick in multiH.clicks)
        assertEquals(0, multiH.openPatterns)
    }

    @Test
    fun `refillResourceRowRegion stays inside scriptArea and aligns with locate() across 16x9 and 20x9`() {
        for ((w, h) in listOf(1280 to 720, 2400 to 1080)) {
            val prefs = mockk<IPreferences>(relaxed = true)
            every { prefs.gameServer } returns GameServer.Cn
            val platform = mockk<PlatformImpl>(relaxed = true)
            every { platform.canLongSwipe } returns true
            val gam = FgoGameAreaManager(Size(w, h)) { Location(0, 0) }
            val transforms = ScriptAreaTransforms(prefs, RealScale(gam), gam, platform)
            val locations = Locations(
                scriptAreaTransforms = transforms,
                fp = mockk(relaxed = true),
                lottery = mockk(relaxed = true),
                support = mockk(relaxed = true),
                attack = AttackScreenLocations(transforms),
                battle = mockk(relaxed = true),
                servant = mockk(relaxed = true),
                skill = mockk(relaxed = true),
            )
            for (resource in RefillResourceEnum.entries) {
                val clickLoc = locations.locate(resource).last()
                val rowRegion = locations.refillResourceRowRegion(resource)
                assertTrue(rowRegion.x > clickLoc.x, "$resource rowRegion must be right of icon click")
                assertTrue(clickLoc.y in rowRegion.y..rowRegion.bottom, "$resource click.y=${clickLoc.y} must align with rowRegion=$rowRegion")
                assertTrue(rowRegion.x >= 0 && rowRegion.right <= transforms.scriptArea.right)
                assertTrue(rowRegion.y >= 0 && rowRegion.bottom <= transforms.scriptArea.bottom)
            }
        }
    }
}
