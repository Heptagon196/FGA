package io.github.fate_grand_automata.scripts

import assertk.assertThat
import assertk.assertions.isEqualTo
import io.github.fate_grand_automata.scripts.enums.SupportClass
import io.github.fate_grand_automata.scripts.enums.SupportSelectionModeEnum
import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.modules.Support
import io.github.fate_grand_automata.scripts.modules.SupportModeDecider
import io.github.fate_grand_automata.scripts.modules.ConnectionRetry
import io.github.fate_grand_automata.scripts.modules.SupportClassPicker
import io.github.fate_grand_automata.scripts.modules.SupportScreenRefresher
import io.github.fate_grand_automata.scripts.modules.SupportSelectionLoop
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferences
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferencesCommon
import io.github.fate_grand_automata.scripts.supportSelection.SupportSelectionResult
import io.github.fate_grand_automata.scripts.supportSelection.FirstSupportSelection
import io.github.fate_grand_automata.scripts.supportSelection.PreferredSupportSelection
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SupportSelectionTest {
    private val commonPrefs = object : ISupportPreferencesCommon {
        override val maxUpdates = 3
        override val mlbSimilarity = 0.85
        override val swipesPerUpdate = 5
    }

    private val messages = mockk<IScriptMessages>().apply {
        every { notify(any()) } just Runs
    }

    private fun testSupportSelection(
        setup: (FakeSupportScreen) -> Unit,
        verify: (FakeSupportScreen) -> Unit,
        supportProvider: (FakeSupportScreen) -> SupportSelectionResult,
        alsoCheckAll: Boolean = false,
        supportClass: SupportClass = SupportClass.None,
        needToRetry: Boolean = false,
        maxUpdates: Int = commonPrefs.maxUpdates,
    ): Boolean {
        val screen = FakeSupportScreen()
        val supportPrefs = mockk<ISupportPreferences>()
        every { supportPrefs.alsoCheckAll } returns alsoCheckAll
        every { supportPrefs.supportClass } returns supportClass

        val connectionRetry = mockk<ConnectionRetry>()
        every { connectionRetry.needsToRetry() } returns needToRetry

        val classPicker = SupportClassPicker(screen, supportPrefs)

        val loop = SupportSelectionLoop(
            screen,
            object : ISupportPreferencesCommon by commonPrefs {
                override val maxUpdates = maxUpdates
            },
            SupportScreenRefresher(screen, messages, connectionRetry, classPicker),
            classPicker,
        )

        val provider = FakeSupportSelectionProvider {
            supportProvider(screen)
        }

        setup(screen)
        return loop.select(provider).also {
            verify(screen)
        }
    }

    @Test
    fun `support not found after refreshing 3 times`() {
        assertFalse(
            testSupportSelection(
                setup = {
                    it.state = FakeSupportScreen.State.NoSupports
                    it.onRefresh = { s ->
                        s.state = FakeSupportScreen.State.NoSupports
                    }
                },
                verify = {
                    assertThat(it.refreshCount).isEqualTo(3)
                },
                supportProvider = { SupportSelectionResult.Refresh },
            ),
        )
    }

    @Test
    fun `short support lists still respect the refresh limit`() {
        assertFalse(
            testSupportSelection(
                setup = {
                    it.state = FakeSupportScreen.State.SomeSupports
                    it.onRefresh = { screen ->
                        check(screen.refreshCount <= commonPrefs.maxUpdates) {
                            "EarlyRefresh exceeded the configured refresh limit"
                        }
                        screen.state = FakeSupportScreen.State.SomeSupports
                    }
                },
                verify = {
                    assertThat(it.refreshCount).isEqualTo(commonPrefs.maxUpdates)
                    assertThat(it.scrollOffset).isEqualTo(0)
                },
                supportProvider = { SupportSelectionResult.EarlyRefresh }
            )
        )
    }

    @Test
    fun `zero refresh budget does not refresh any exhausted list`() {
        for (result in listOf(SupportSelectionResult.EarlyRefresh, SupportSelectionResult.Refresh,
            SupportSelectionResult.ScrollDown)) {
            assertFalse(testSupportSelection(
                setup = {
                    it.state = FakeSupportScreen.State.SomeSupports
                    it.onRefresh = { error("Zero budget must never refresh") }
                },
                verify = {
                    assertThat(it.refreshCount).isEqualTo(0)
                    assertThat(it.scrollOffset).isEqualTo(0)
                },
                supportProvider = { result },
                maxUpdates = 0,
            ))
        }
    }

    @Test
    fun `short list may succeed on the last allowed refresh`() {
        assertTrue(testSupportSelection(
            setup = {
                it.state = FakeSupportScreen.State.SomeSupports
                it.onRefresh = { screen -> screen.state = FakeSupportScreen.State.SomeSupports }
            },
            verify = { assertThat(it.refreshCount).isEqualTo(commonPrefs.maxUpdates) },
            supportProvider = {
                if (it.refreshCount == commonPrefs.maxUpdates) SupportSelectionResult.Done
                else SupportSelectionResult.EarlyRefresh
            },
        ))
    }

    @Test
    fun `exhausted short list reaches configured first or manual fallback`() {
        for (fallback in listOf(SupportSelectionModeEnum.First, SupportSelectionModeEnum.Manual)) {
            val screen = FakeSupportScreen { it.state = FakeSupportScreen.State.SomeSupports }
            screen.state = FakeSupportScreen.State.SomeSupports
            val prefs = mockk<ISupportPreferences>()
            every { prefs.selectionMode } returns SupportSelectionModeEnum.Preferred
            every { prefs.fallbackTo } returns fallback
            every { prefs.alsoCheckAll } returns false
            every { prefs.supportClass } returns SupportClass.None
            val retry = mockk<ConnectionRetry>()
            every { retry.needsToRetry() } returns false
            val picker = SupportClassPicker(screen, prefs)
            val loop = SupportSelectionLoop(screen, commonPrefs,
                SupportScreenRefresher(screen, messages, retry, picker), picker)
            val attempts = mutableListOf<String>()
            val preferred = mockk<PreferredSupportSelection>()
            every { preferred.select() } answers {
                check(attempts.size <= commonPrefs.maxUpdates) { "Fallback was never reached" }
                attempts += "preferred"
                SupportSelectionResult.EarlyRefresh
            }
            val first = mockk<FirstSupportSelection>()
            every { first.select() } answers { attempts += "first"; SupportSelectionResult.Done }
            val support = Support(SupportModeDecider(first, preferred), loop, prefs)
            if (fallback == SupportSelectionModeEnum.Manual) {
                val exit = assertFailsWith<AutoBattle.BattleExitException> { support.selectSupport() }
                assertEquals(AutoBattle.ExitReason.SupportSelectionManual, exit.reason)
                assertEquals(List(4) { "preferred" }, attempts)
            } else {
                support.selectSupport()
                assertEquals(List(4) { "preferred" } + "first", attempts)
            }
            assertEquals(3, screen.refreshCount)
        }
    }

    @Test
    fun `support found immediately`() {
        assertTrue(
            testSupportSelection(
                setup = { it.state = FakeSupportScreen.State.SomeSupports },
                verify = {
                    assertThat(it.scrollOffset).isEqualTo(0)
                    assertThat(it.refreshCount).isEqualTo(0)
                },
                supportProvider = { SupportSelectionResult.Done },
            ),
        )
    }

    @Test
    fun `extendedSupportHook selects stops manually without relaxing criteria or falls through`() {
        val decider = mockk<SupportModeDecider>()
        val loop = mockk<SupportSelectionLoop>()
        val prefs = mockk<ISupportPreferences>()
        every { prefs.selectionMode } returns SupportSelectionModeEnum.Preferred
        every { prefs.fallbackTo } returns SupportSelectionModeEnum.First

        val support = Support(decider, loop, prefs)

        // 1. Selected short-circuits legacy support selection
        support.extendedSupportHook = object : io.github.fate_grand_automata.scripts.modules.ExtendedSupportHook {
            override fun trySelectSupport(selectionMode: SupportSelectionModeEnum) =
                io.github.fate_grand_automata.scripts.modules.ExtendedSupportHookResult.Selected
        }
        support.selectSupport()

        // 2. StopManual throws SupportSelectionManual and NEVER falls back to First!
        support.extendedSupportHook = object : io.github.fate_grand_automata.scripts.modules.ExtendedSupportHook {
            override fun trySelectSupport(selectionMode: SupportSelectionModeEnum) =
                io.github.fate_grand_automata.scripts.modules.ExtendedSupportHookResult.StopManual
        }
        val exit = assertFailsWith<AutoBattle.BattleExitException> { support.selectSupport() }
        assertEquals(AutoBattle.ExitReason.SupportSelectionManual, exit.reason)
    }
}
