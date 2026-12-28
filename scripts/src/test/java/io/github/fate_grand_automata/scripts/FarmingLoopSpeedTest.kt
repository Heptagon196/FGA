package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.enums.RefillResourceEnum
import io.github.fate_grand_automata.scripts.enums.SupportSelectionModeEnum
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.modules.Battle
import io.github.fate_grand_automata.scripts.modules.BattleVisionHook
import io.github.fate_grand_automata.scripts.modules.CEDropsTracker
import io.github.fate_grand_automata.scripts.modules.ConnectionRetry
import io.github.fate_grand_automata.scripts.modules.ExtendedSupportHook
import io.github.fate_grand_automata.scripts.modules.ExtendedSupportHookResult
import io.github.fate_grand_automata.scripts.modules.MaterialsTracker
import io.github.fate_grand_automata.scripts.modules.PartyConfirmVisionObservation
import io.github.fate_grand_automata.scripts.modules.PartySelection
import io.github.fate_grand_automata.scripts.modules.Refill
import io.github.fate_grand_automata.scripts.modules.ScreenshotDrops
import io.github.fate_grand_automata.scripts.modules.ServantTracker
import io.github.fate_grand_automata.scripts.modules.Support
import io.github.fate_grand_automata.scripts.modules.Withdraw
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferences
import io.github.lib_automata.ExitManager
import io.github.lib_automata.Location
import io.github.lib_automata.Match
import io.github.lib_automata.Pattern
import io.github.lib_automata.Region
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

class FarmingLoopSpeedTest {

    private class ApiStats {
        val waitedMs = mutableListOf<Long>()
        val applyMultiplierFlags = mutableListOf<Boolean>()
        var snapCount = 0
        var existsCalls = 0
        var getPatternCalls = 0
    }

    private data class RecordedTrace(
        val category: String,
        val action: String,
        val detail: String,
        val elapsedMs: Long?,
        val isSevere: Boolean,
    )

    private fun fakeLabeledPattern(
        label: String,
        isBlack: Boolean = false,
        onClose: () -> Unit = {},
    ): Pattern {
        val pattern = mockk<Pattern>(relaxed = true)
        every { pattern.width } returns 150
        every { pattern.height } returns 60
        every { pattern.tag } returns label
        every { pattern.isBlack() } returns isBlack
        every { pattern.findBestMatch(any(), any()) } answers {
            val other = firstArg<Pattern>()
            if (other.tag == label) Match(Region(0, 0, 150, 60), 0.99) else null
        }
        every { pattern.close() } answers { onClose() }
        return pattern
    }

    private fun buildApi(
        stats: ApiStats = ApiStats(),
        onExists: (Region, Pattern) -> Boolean = { _, _ -> false },
        onIsBlack: (Region) -> Boolean = { false },
        onClick: (Location, Int) -> Unit = { _, _ -> },
        onWait: (Long, Boolean) -> Unit = { _, _ -> },
        onGetPattern: (Region, String) -> Pattern = { _, _ -> mockk(relaxed = true) },
    ): IFgoAutomataApi {
        val base = mockk<IFgoAutomataApi>(relaxed = true)
        val imgCache = Images.entries.associateWith { mockk<Pattern>(relaxed = true) }
        every { base.images[any()] } answers { imgCache.getValue(firstArg()) }
        every { base.images[any(), any()] } answers { imgCache.getValue(firstArg()) }
        every { base.locations.resultClick } returns Location(50, 50)
        every { base.locations.staminaOkClick } returns Location(30, 30)
        every { base.locations.staminaOkRegion } returns Region(540, 530, 150, 60)
        every { base.locations.menuStartQuestClick } returns Location(120, 120)
        every { base.locations.battle.battleSafeMiddleOfScreenClick } returns Location(640, 275)
        every { base.locations.locate(RefillResourceEnum.Gold) } returns listOf(Location(10, 10), Location(20, 20))
        every { base.locations.locate(RefillResourceEnum.Copper) } returns listOf(Location(10, 520), Location(20, 490))
        every { base.locations.locate(RefillResourceEnum.SQ) } returns listOf(Location(10, 150), Location(20, 173))
        every { base.locations.menuScreenRegion } returns Region(1060, 620, 180, 90)
        every { base.locations.staminaScreenRegion } returns Region(300, 100, 100, 100)
        every { base.locations.support.screenCheckRegion } returns Region(10, 10, 100, 100)
        every { base.locations.selectedPartyRegion } returns Region(400, 50, 200, 40)
        every { base.locations.resultMatRewardsRegion } returns Region(100, 100, 200, 80)
        every { base.locations.continueRegion } returns Region(600, 500, 200, 80)
        every { base.locations.resultFriendRequestRegion } returns Region(500, 200, 200, 80)
        every { base.locations.inventoryFullRegion } returns Region(500, 400, 200, 80)
        every { base.locations.ordealCallOutOfPodsRegion } returns Region(400, 300, 100, 60)
        every { base.locations.ordealCallConfirmPodUseRegion } returns Region(400, 360, 100, 60)
        every { base.locations.menuStorySkipRegion } returns Region(1100, 20, 100, 60)
        every { base.locations.scriptArea } returns Region(0, 0, 1280, 720)
        return object : IFgoAutomataApi by base {
            override fun <T> useSameSnapIn(block: () -> T): T {
                stats.snapCount++
                return block()
            }

            override fun <T> useColor(block: () -> T): T = block()

            override fun Region.getPattern(tag: String): Pattern {
                stats.getPatternCalls++
                return onGetPattern(this, tag)
            }

            override fun Duration.wait(applyMultiplier: Boolean) {
                val ms = inWholeMilliseconds
                stats.waitedMs += ms
                stats.applyMultiplierFlags += applyMultiplier
                onWait(ms, applyMultiplier)
            }

            override fun Location.click(times: Int) {
                onClick(this, times)
            }

            override fun Region.click(times: Int) {
                onClick(center, times)
            }

            override operator fun Region.contains(image: Pattern): Boolean =
                exists(image)

            override operator fun Region.contains(images: Collection<Pattern>): Boolean =
                images.any { contains(it) }

            override fun Region.find(pattern: Pattern, similarity: Double?): Match? =
                findAll(pattern, similarity).firstOrNull()

            override fun Region.find(patterns: Collection<Pattern>, similarity: Double?): Match? =
                patterns.firstNotNullOfOrNull { find(it, similarity) }

            override fun Region.exists(image: Pattern, timeout: Duration, similarity: Double?): Boolean {
                stats.existsCalls++
                return onExists(this, image)
            }

            override fun Region.isBlack(): Boolean = onIsBlack(this)

            override fun Region.findAll(pattern: Pattern, similarity: Double?): List<Match> =
                if (exists(pattern, similarity = similarity)) listOf(Match(this, 1.0)) else emptyList()
        }
    }

    private fun buildAutoBattle(
        api: IFgoAutomataApi,
        battle: Battle = mockk(relaxed = true),
        support: Support = Support(
            decider = mockk(relaxed = true),
            loop = mockk(relaxed = true),
            supportPrefs = mockk<ISupportPreferences>(relaxed = true).also {
                every { it.selectionMode } returns SupportSelectionModeEnum.First
            },
        ).also {
            it.extendedSupportHook = object : ExtendedSupportHook {
                override fun trySelectSupport(selectionMode: SupportSelectionModeEnum) =
                    ExtendedSupportHookResult.Selected
            }
        },
        partySelection: PartySelection = mockk(relaxed = true),
        screenshotDrops: ScreenshotDrops = mockk(relaxed = true),
        connectionRetry: ConnectionRetry = mockk(relaxed = true),
        refill: Refill = Refill(api),
        matTracker: MaterialsTracker = mockk(relaxed = true),
        ceDropsTracker: CEDropsTracker = mockk(relaxed = true),
        servantTracker: ServantTracker = mockk(relaxed = true),
    ): AutoBattle {
        every { servantTracker.visionHook } returns null
        return AutoBattle(
            exitManager = ExitManager(),
            api = api,
            state = BattleState(),
            battle = battle,
            support = support,
            withdraw = mockk<Withdraw>(relaxed = true),
            partySelection = partySelection,
            screenshotDrops = screenshotDrops,
            connectionRetry = connectionRetry,
            refill = refill,
            matTracker = matTracker,
            ceDropsTracker = ceDropsTracker,
            servantTracker = servantTracker,
        )
    }

    @Test
    fun `refill waits Copper scroll, positively settles OK modal in 350ms, and caps static frames cleanly`() {
        // Case 1: Copper Apple with positive 2-frame OK-modal settle (scroll 250ms -> confirm 200+150=350ms -> post-OK 450ms)
        val stats = ApiStats()
        val timeline = mutableListOf<String>()
        var staminaChecks = 0
        var openPatterns = 0
        val modalFrames = ArrayDeque(listOf("before-modal", "ok-modal-settled", "ok-modal-settled"))
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            stats = stats,
            onExists = { region, img ->
                when {
                    region == api.locations.staminaScreenRegion && img === api.images[Images.Stamina] -> {
                        staminaChecks++
                        // Stamina SQ icon vanishes after Copper scroll; Refill must ignore it and use OK-modal settle
                        staminaChecks == 1
                    }
                    region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen] -> true
                    else -> false
                }
            },
            onClick = { loc, _ -> timeline += "click:${loc.x},${loc.y}" },
            onWait = { ms, _ -> timeline += "wait:$ms" },
            onGetPattern = { _, tag ->
                timeline += "snap:$tag"
                openPatterns++
                fakeLabeledPattern(modalFrames.removeFirst()) { openPatterns-- }
            },
        )
        every { api.prefs.selectedServerConfigPref.resources } returns listOf(RefillResourceEnum.Copper)
        every { api.prefs.selectedServerConfigPref.currentAppleCount } returns 5

        val refill = Refill(api)
        refill.refill()

        assertEquals(1, refill.timesRefilled)
        assertEquals(1, staminaChecks, "Pre-OK wait must not poll !isStaminaScreenVisible()")
        assertEquals(0, openPatterns, "All captured OK-modal patterns must be closed in finally")
        assertEquals(
            listOf(
                "click:10,520",
                "wait:${Refill.REFILL_COPPER_SCROLL_WAIT_MS}",
                "snap:refill-ok-before",
                "click:20,490",
                "wait:${Refill.REFILL_CONFIRM_MIN_WAIT_MS}",
                "snap:refill-ok-probe-1",
                "wait:${Refill.REFILL_CONFIRM_BACKOFF_MS[0]}",
                "snap:refill-ok-probe-2",
                "click:30,30",
                "wait:${Refill.REFILL_POST_OK_MIN_WAIT_MS}",
            ),
            timeline,
            "Copper refill must wait 250ms after scroll, snapshot beforeOk, settle OK modal in 350ms, then click OK",
        )
        assertEquals(
            Refill.REFILL_COPPER_SCROLL_WAIT_MS + 350L + Refill.REFILL_POST_OK_MIN_WAIT_MS,
            stats.waitedMs.sum(),
        )
        assertTrue(stats.applyMultiplierFlags.all { it }, "All waits must honor waitMultiplier")

        // Case 2: Blank solid-black frame (e.g. headless synthetic test frame; OK modal never changes, Support never appears) ->
        // caps cleanly at 2000ms + 5000ms = 7000ms with <= 3 pre-OK captures (beforeOk + 2 probes) and <= 3 post-OK probes!
        val slowStats = ApiStats()
        var postOkChecks = 0
        var slowOpenPatterns = 0
        lateinit var slowApi: IFgoAutomataApi
        slowApi = buildApi(
            stats = slowStats,
            onExists = { region, img ->
                when {
                    region == slowApi.locations.staminaScreenRegion && img === slowApi.images[Images.Stamina] -> true
                    region == slowApi.locations.support.screenCheckRegion && img === slowApi.images[Images.SupportScreen] -> {
                        postOkChecks++
                        false
                    }
                    else -> false
                }
            },
            onGetPattern = { _, _ ->
                slowOpenPatterns++
                fakeLabeledPattern("static-frame", isBlack = true) { slowOpenPatterns-- }
            },
        )
        every { slowApi.prefs.selectedServerConfigPref.resources } returns listOf(RefillResourceEnum.Gold)
        every { slowApi.prefs.selectedServerConfigPref.currentAppleCount } returns 5

        val slowRefill = Refill(slowApi)
        slowRefill.refill()
        assertEquals(1, slowRefill.timesRefilled)
        assertEquals(0, slowOpenPatterns, "All static-frame patterns must be closed")
        assertEquals(
            Refill.REFILL_CONFIRM_MAX_WAIT_MS + Refill.REFILL_POST_OK_MAX_WAIT_MS,
            slowStats.waitedMs.sum(),
            "Slow static-frame Gold refill must cap cleanly at 2000 + 5000 = 7000ms",
        )
        assertTrue(
            slowStats.getPatternCalls <= 3,
            "Static-frame pre-OK must use <= 3 captures (1 beforeOk + 2 probes), got ${slowStats.getPatternCalls}",
        )
        assertTrue(
            postOkChecks <= Refill.REFILL_POST_OK_MAX_PROBES,
            "Static-frame post-OK must stay <= ${Refill.REFILL_POST_OK_MAX_PROBES} probes, got $postOkChecks",
        )
        assertTrue(slowStats.applyMultiplierFlags.all { it })
    }

    @Test
    fun `afterSelectingQuest early-exits on SupportScreen, waits copper-safe 2500ms on Stamina, and caps blank at 4500ms with trace`() {
        // Case 1: SupportScreen visible right after 400ms -> early-exit without calling refill.refill()
        val supportStats = ApiStats()
        lateinit var supportApi: IFgoAutomataApi
        supportApi = buildApi(
            stats = supportStats,
            onExists = { region, img ->
                region == supportApi.locations.support.screenCheckRegion &&
                    img === supportApi.images[Images.SupportScreen]
            },
        )
        val mockRefill1 = mockk<Refill>(relaxed = true)
        every { mockRefill1.isStaminaScreenVisible() } returns false

        val autoBattle1 = buildAutoBattle(supportApi, refill = mockRefill1)
        autoBattle1.afterSelectingQuest()

        assertEquals(
            AutoBattle.AFTER_QUEST_MIN_WAIT_MS,
            supportStats.waitedMs.sum(),
            "SupportScreen visible right after 400ms minWait should exit immediately",
        )
        assertEquals(1, supportStats.snapCount)
        verify(exactly = 0) { mockRefill1.refill() }

        // Case 2: Stamina visible at 400ms -> MUST NOT early-exit at 400ms; finishes 2500ms copper-safe delay in 1 snap
        val staminaStats = ApiStats()
        lateinit var staminaApi: IFgoAutomataApi
        staminaApi = buildApi(
            stats = staminaStats,
            onExists = { region, img ->
                region == staminaApi.locations.staminaScreenRegion &&
                    img === staminaApi.images[Images.Stamina]
            },
        )
        val mockRefill2 = mockk<Refill>(relaxed = true)
        every { mockRefill2.isStaminaScreenVisible() } returns true

        val autoBattle2 = buildAutoBattle(staminaApi, refill = mockRefill2)
        autoBattle2.afterSelectingQuest()

        assertEquals(
            AutoBattle.AFTER_QUEST_COPPER_SAFE_WAIT_MS,
            staminaStats.waitedMs.sum(),
            "Stamina visible must wait out copper-safe 2500ms delay before calling refill.refill()",
        )
        assertEquals(
            1,
            staminaStats.snapCount,
            "Once Stamina is detected, wait out remaining copper-safe delay without extra polling captures",
        )
        assertTrue(staminaStats.applyMultiplierFlags.all { it })
        verify(exactly = 1) { mockRefill2.refill() }

        // Case 3: Blank/slow screen -> progressive backoff caps cleanly at 4500ms with <= 6 total snapshots + severe trace
        val blankStats = ApiStats()
        val blankApi = buildApi(stats = blankStats)
        val mockRefill3 = mockk<Refill>(relaxed = true)
        every { mockRefill3.isStaminaScreenVisible() } returns false
        val traces = mutableListOf<RecordedTrace>()
        val servantTracker = mockk<ServantTracker>(relaxed = true)
        val autoBattle3 = buildAutoBattle(blankApi, refill = mockRefill3, servantTracker = servantTracker)
        every { servantTracker.visionHook } returns object : BattleVisionHook {
            override fun onTraceEvent(
                category: String,
                action: String,
                detail: String,
                elapsedMs: Long?,
                isSevere: Boolean,
                screenshot: Pattern?,
            ) {
                traces += RecordedTrace(category, action, detail, elapsedMs, isSevere)
            }
        }
        autoBattle3.afterSelectingQuest()

        assertEquals(
            AutoBattle.AFTER_QUEST_MAX_WAIT_MS,
            blankStats.waitedMs.sum(),
            "Blank timeout must cap cleanly at AFTER_QUEST_MAX_WAIT_MS (4500ms)",
        )
        assertTrue(
            blankStats.snapCount <= 6,
            "Progressive backoff blank screen must stay <= 5 poll captures + 1 final check, got ${blankStats.snapCount}",
        )
        assertTrue(
            traces.any { it.category == "farming" && it.action == "after_quest_timeout" && it.isSevere },
            "afterSelectingQuest timeout must emit a severe trace event",
        )
        verify(exactly = 1) { mockRefill3.refill() }
    }

    @Test
    fun `dropScreen is idempotent within a single run, shares one snapshot for CE and materials, and resets on repeatQuest`() {
        val stats = ApiStats()
        var matClicks = 0
        var repeatClicks = 0
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            stats = stats,
            onExists = { region, img ->
                region == api.locations.continueRegion && img === api.images[Images.Repeat] ||
                    region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen]
            },
            onClick = { loc, times ->
                when (loc) {
                    api.locations.resultMatRewardsRegion.center -> matClicks += times
                    api.locations.continueRegion.center -> repeatClicks += times
                }
            },
        )
        val ceDropsTracker = mockk<CEDropsTracker>(relaxed = true)
        val matTracker = mockk<MaterialsTracker>(relaxed = true)
        val screenshotDrops = mockk<ScreenshotDrops>(relaxed = true)
        val refill = mockk<Refill>(relaxed = true)
        every { refill.isStaminaScreenVisible() } returns false

        val autoBattle = buildAutoBattle(
            api = api,
            screenshotDrops = screenshotDrops,
            refill = refill,
            matTracker = matTracker,
            ceDropsTracker = ceDropsTracker,
        )

        // First dropScreen() in run 1: counts CE + materials in 1 shared snapshot, screenshots, clicks advance
        autoBattle.dropScreen()
        assertEquals(1, stats.snapCount, "CE and material parsing must share a single useSameSnapIn snapshot")
        verify(exactly = 1) { ceDropsTracker.lookForCEDrops() }
        verify(exactly = 1) { matTracker.parseMaterials() }
        verify(exactly = 1) { screenshotDrops.screenshotDrops() }
        assertEquals(1, matClicks)

        // Second dropScreen() in same run (e.g. lingering MatRewards at 200ms): MUST NOT double-count, still clicks
        autoBattle.dropScreen()
        assertEquals(1, stats.snapCount, "Second dropScreen() in same run must not re-parse drops")
        verify(exactly = 1) { ceDropsTracker.lookForCEDrops() }
        verify(exactly = 1) { matTracker.parseMaterials() }
        verify(exactly = 1) { screenshotDrops.screenshotDrops() }
        assertEquals(2, matClicks, "Second dropScreen() must still click resultMatRewardsRegion to advance")

        // Next run via repeatQuest() resets dropsProcessedThisRun
        autoBattle.repeatQuest()
        assertEquals(1, repeatClicks)
        autoBattle.dropScreen()
        verify(exactly = 2) { ceDropsTracker.lookForCEDrops() }
        verify(exactly = 2) { matTracker.parseMaterials() }
        verify(exactly = 2) { screenshotDrops.screenshotDrops() }
        assertEquals(3, matClicks)
    }

    @Test
    fun `result uses 8+7 early stop once Drops or Repeat appears while preserving 15-click fallback and 5-click bond mode`() {
        val stats = ApiStats()
        var dropsVisible = true
        var repeatVisible = false
        var clickCount = 0
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            stats = stats,
            onExists = { region, img ->
                when {
                    region == api.locations.resultMatRewardsRegion && img === api.images[Images.MatRewards] -> dropsVisible
                    region == api.locations.continueRegion && img === api.images[Images.Repeat] -> repeatVisible
                    else -> false
                }
            },
            onClick = { _, times -> clickCount += times },
        )
        every { api.prefs.screenshotBond } returns false
        val autoBattle = buildAutoBattle(api)

        // Case 1: Drops appears after first 8 clicks -> stops immediately at 8 clicks with 1 snapshot
        autoBattle.result()
        assertEquals(8, clickCount, "result() must stop after first batch (8 clicks) once Drops appears")
        assertEquals(1, stats.snapCount)

        // Case 2: Repeat appears (tests explicit Region.find override!) -> stops at 8 clicks
        clickCount = 0
        stats.snapCount = 0
        dropsVisible = false
        repeatVisible = true
        autoBattle.result()
        assertEquals(8, clickCount, "result() must stop after first batch (8 clicks) once Repeat appears")
        assertEquals(1, stats.snapCount)

        // Case 3: Neither appears -> completes 8 + 7 = 15 clicks with only 1 intermediate check
        clickCount = 0
        stats.snapCount = 0
        repeatVisible = false
        autoBattle.result()
        assertEquals(15, clickCount, "result() must complete 8 + 7 = 15 clicks when reward screens remain")
        assertEquals(1, stats.snapCount, "8 + 7 strategy must perform only 1 intermediate snapshot check")

        // Case 4: screenshotBond = true -> keeps exact 5 clicks without extra checks
        clickCount = 0
        stats.snapCount = 0
        every { api.prefs.screenshotBond } returns true
        autoBattle.result()
        assertEquals(5, clickCount)
        assertEquals(0, stats.snapCount)
    }

    @Test
    fun `support early-exits cleanly, enforces progressive-backoff 2x ceilings with low capture counts, and emits timeout traces`() {
        val stats = ApiStats()
        var supportVisible = false
        var selectedPartyVisible = true
        var battleIdle = true
        var scriptAreaIsBlack = false
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            stats = stats,
            onExists = { region, img ->
                when {
                    region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen] -> supportVisible
                    region == api.locations.selectedPartyRegion && img === api.images[Images.SelectedParty] -> selectedPartyVisible
                    else -> false
                }
            },
            onIsBlack = { region -> region == api.locations.scriptArea && scriptAreaIsBlack },
        )
        val battle = mockk<Battle>(relaxed = true)
        every { battle.isIdle() } answers { battleIdle }
        val traces = mutableListOf<RecordedTrace>()
        val servantTracker = mockk<ServantTracker>(relaxed = true)
        val autoBattle = buildAutoBattle(api, battle = battle, servantTracker = servantTracker)
        every { servantTracker.visionHook } returns object : BattleVisionHook {
            override fun onTraceEvent(
                category: String,
                action: String,
                detail: String,
                elapsedMs: Long?,
                isSevere: Boolean,
                screenshot: Pattern?,
            ) {
                traces += RecordedTrace(category, action, detail, elapsedMs, isSevere)
            }
        }

        // 1. First run (!isContinuing) fast path: 500 + 2000 + 400 = 2900ms, 0 severe traces
        autoBattle.isContinuing = false
        autoBattle.support()
        assertEquals(
            AutoBattle.FIRST_RUN_PARTY_MIN_WAIT_MS + 2000L + AutoBattle.FIRST_RUN_BATTLE_LOAD_MIN_WAIT_MS,
            stats.waitedMs.sum(),
            "First-run support() should exit in 500 + 2000 + 400 = 2900ms",
        )
        assertTrue(traces.none { it.isSevere })

        // 2. First run (!isContinuing) blank/slow screen: 6000 + 2000 + 16000 = 24000ms, <= 5 + 6 + 1 = 12 snaps
        stats.waitedMs.clear()
        stats.snapCount = 0
        traces.clear()
        selectedPartyVisible = false
        battleIdle = false
        scriptAreaIsBlack = true
        autoBattle.support()
        scriptAreaIsBlack = false
        assertEquals(
            AutoBattle.FIRST_RUN_PARTY_MAX_WAIT_MS + 2000L + AutoBattle.FIRST_RUN_BATTLE_LOAD_MAX_WAIT_MS,
            stats.waitedMs.sum(),
            "Slow first-run support() must cap cleanly at 6000 + 2000 + 8000 = 16000ms",
        )
        assertTrue(
            stats.snapCount <= 12,
            "Progressive-backoff first-run support() must stay <= 5 (party) + 6 (battle) + 1 (partyConfirm) captures, got ${stats.snapCount}",
        )
        assertTrue(traces.any { it.action == "first_run_party_timeout" && it.isSevere })
        assertTrue(traces.any { it.action == "first_run_battle_load_timeout" && it.isSevere })

        // 3. Repeat run (isContinuing == true) fast fade -> exits at 350ms
        stats.waitedMs.clear()
        stats.existsCalls = 0
        traces.clear()
        autoBattle.isContinuing = true
        supportVisible = false
        autoBattle.support()
        assertEquals(
            AutoBattle.REPEAT_SUPPORT_MIN_WAIT_MS,
            stats.waitedMs.sum(),
            "Repeat-run support() should exit at 350ms once SupportScreen vanishes",
        )
        assertEquals(1, stats.existsCalls)
        assertTrue(traces.none { it.isSevere })

        // 4. Repeat run slow fade -> caps cleanly at 3500ms with <= 4 captures + severe trace
        stats.waitedMs.clear()
        stats.existsCalls = 0
        traces.clear()
        supportVisible = true
        autoBattle.support()
        assertEquals(
            AutoBattle.REPEAT_SUPPORT_MAX_WAIT_MS,
            stats.waitedMs.sum(),
            "Slow repeat support fade must cap cleanly at 3500ms",
        )
        assertTrue(
            stats.existsCalls <= 4,
            "Progressive-backoff repeat support fade must stay <= 4 captures, got ${stats.existsCalls}",
        )
        assertTrue(traces.any { it.action == "repeat_support_timeout" && it.isSevere })
    }

    @Test
    fun `observePartyConfirmPrior clears stale prior, overwrites slots cleanly, and requires identical partial snapshot`() {
        val stats = ApiStats()
        val api = buildApi(stats = stats)
        val observations = ArrayDeque(
            listOf(
                PartyConfirmVisionObservation(
                    resolvedEntityIds = setOf("old_a", "b", "c"),
                    resolvedSlots = 3,
                    nonBlankSlots = 3,
                    slotEntityIds = mapOf(0 to "old_a", 1 to "b", 2 to "c"),
                ),
                PartyConfirmVisionObservation(
                    resolvedEntityIds = setOf("new_a", "b", "c"),
                    resolvedSlots = 3,
                    nonBlankSlots = 3,
                    slotEntityIds = mapOf(0 to "new_a", 1 to "b", 2 to "c"),
                ),
                PartyConfirmVisionObservation(
                    resolvedEntityIds = setOf("new_a", "b", "c"),
                    resolvedSlots = 3,
                    nonBlankSlots = 3,
                    slotEntityIds = mapOf(0 to "new_a", 1 to "b", 2 to "c"),
                ),
            ),
        )
        val hook = object : BattleVisionHook {
            override fun detectPartyConfirmServants(screenshot: Pattern): PartyConfirmVisionObservation? =
                observations.removeFirstOrNull()
        }
        val servantTracker = mockk<ServantTracker>(relaxed = true)
        val autoBattle = buildAutoBattle(api, servantTracker = servantTracker)
        every { servantTracker.visionHook } returns hook

        autoBattle.observePartyConfirmPrior()

        verify(exactly = 1) { servantTracker.clearObservedPartyPrior() }
        verify(exactly = 1) { servantTracker.observePartyConfirmPrior(setOf("new_a", "b", "c")) }
        assertEquals(
            2,
            stats.waitedMs.size,
            "Slot change on attempt 1 must prevent premature settledSubset exit and retry attempt 2",
        )
    }

    @Test
    fun `waitForRefillConfirmModal resets prevChangedOk when an intermediate frame reverts to beforeOk and never leaks on match error`() {
        // Case 1: changed -> beforeOk -> changed (non-consecutive!) MUST NOT early-exit as settled
        val stats = ApiStats()
        var openPatterns = 0
        val modalFrames = ArrayDeque(listOf("before-modal", "changed-a", "before-modal", "changed-a"))
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            stats = stats,
            onExists = { region, img ->
                when {
                    region == api.locations.staminaScreenRegion && img === api.images[Images.Stamina] -> true
                    region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen] -> true
                    else -> false
                }
            },
            onGetPattern = { _, _ ->
                openPatterns++
                fakeLabeledPattern(modalFrames.removeFirst()) { openPatterns-- }
            },
        )
        every { api.prefs.selectedServerConfigPref.resources } returns listOf(RefillResourceEnum.Gold)
        every { api.prefs.selectedServerConfigPref.currentAppleCount } returns 5

        val refill = Refill(api)
        refill.refill()

        assertEquals(0, openPatterns, "All patterns including reset prevChangedOk must be closed")
        assertEquals(
            Refill.REFILL_CONFIRM_MAX_WAIT_MS + Refill.REFILL_POST_OK_MIN_WAIT_MS,
            stats.waitedMs.sum(),
            "Non-consecutive changed frames (changed -> beforeOk -> changed) must not early-exit before 2000ms ceiling",
        )
        assertEquals(4, stats.getPatternCalls, "Expected 1 beforeOk + 3 probes when non-consecutive frames never settle")

        // Case 2: Exception thrown inside findBestMatch must close currOk, prevChangedOk, and beforeOk with 0 leaks
        var leakCheckOpenPatterns = 0
        var probeIndex = 0
        lateinit var throwingApi: IFgoAutomataApi
        throwingApi = buildApi(
            onExists = { region, img ->
                region == throwingApi.locations.staminaScreenRegion && img === throwingApi.images[Images.Stamina]
            },
            onGetPattern = { _, _ ->
                leakCheckOpenPatterns++
                val idx = probeIndex++
                if (idx == 2) {
                    val throwing = mockk<Pattern>(relaxed = true)
                    every { throwing.width } returns 150
                    every { throwing.height } returns 60
                    every { throwing.findBestMatch(any(), any()) } throws IllegalStateException("match boom")
                    every { throwing.close() } answers { leakCheckOpenPatterns-- }
                    throwing
                } else {
                    val label = if (idx == 0) "before-modal" else "changed-1"
                    fakeLabeledPattern(label) { leakCheckOpenPatterns-- }
                }
            },
        )
        every { throwingApi.prefs.selectedServerConfigPref.resources } returns listOf(RefillResourceEnum.Gold)
        every { throwingApi.prefs.selectedServerConfigPref.currentAppleCount } returns 5

        val throwingRefill = Refill(throwingApi)
        assertFailsWith<IllegalStateException> {
            throwingRefill.refill()
        }
        assertEquals(0, leakCheckOpenPatterns, "beforeOk, prevChangedOk, and currOk must all be closed when findBestMatch throws")
        assertEquals(0, throwingRefill.timesRefilled, "Failed refill must not increment timesRefilled")
    }

    @Test
    fun `multi-resource refill stops immediately once first resource opens confirm modal and never clicks SQ`() {
        // Case 1: Gold opens confirm modal -> MUST stop immediately and NEVER click SQ!
        val clickedLocations = mutableListOf<Location>()
        var openPatterns = 0
        val modalFrames = ArrayDeque(listOf("before-gold", "gold-confirm-modal", "gold-confirm-modal"))
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            onExists = { region, img ->
                when {
                    region == api.locations.staminaScreenRegion && img === api.images[Images.Stamina] -> true
                    region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen] -> true
                    else -> false
                }
            },
            onClick = { loc, _ -> clickedLocations += loc },
            onGetPattern = { _, _ ->
                openPatterns++
                fakeLabeledPattern(modalFrames.removeFirst()) { openPatterns-- }
            },
        )
        every { api.prefs.selectedServerConfigPref.resources } returns listOf(
            RefillResourceEnum.Gold,
            RefillResourceEnum.SQ,
        )
        every { api.prefs.selectedServerConfigPref.currentAppleCount } returns 5

        val refill = Refill(api)
        refill.refill()

        assertEquals(1, refill.timesRefilled)
        assertEquals(0, openPatterns)
        val sqLocs = api.locations.locate(RefillResourceEnum.SQ)
        assertTrue(
            clickedLocations.none { it in sqLocs },
            "Multi-resource refill must NEVER click SQ once Gold already opened the confirm modal; clicks=$clickedLocations",
        )
        assertEquals(
            api.locations.locate(RefillResourceEnum.Gold) + api.locations.staminaOkClick,
            clickedLocations,
        )

        // Case 2: None of the configured multi-resources open confirm modal -> must NOT click OK or increment timesRefilled
        val noConfirmClicks = mutableListOf<Location>()
        var noConfirmOpenPatterns = 0
        lateinit var noConfirmApi: IFgoAutomataApi
        noConfirmApi = buildApi(
            onExists = { region, img ->
                region == noConfirmApi.locations.staminaScreenRegion && img === noConfirmApi.images[Images.Stamina]
            },
            onClick = { loc, _ -> noConfirmClicks += loc },
            onGetPattern = { _, _ ->
                noConfirmOpenPatterns++
                fakeLabeledPattern("static-stamina") { noConfirmOpenPatterns-- }
            },
        )
        every { noConfirmApi.prefs.selectedServerConfigPref.resources } returns listOf(
            RefillResourceEnum.Gold,
            RefillResourceEnum.SQ,
        )
        every { noConfirmApi.prefs.selectedServerConfigPref.currentAppleCount } returns 5

        val noConfirmRefill = Refill(noConfirmApi)
        noConfirmRefill.refill()

        assertEquals(0, noConfirmRefill.timesRefilled, "Unconfirmed multi-resource refill must not increment timesRefilled")
        assertEquals(0, noConfirmOpenPatterns)
        assertFalse(
            noConfirmApi.locations.staminaOkClick in noConfirmClicks,
            "Unconfirmed multi-resource refill must not click staminaOkClick",
        )
    }

    @Test
    fun `awaitingPostQuestScreen recovers late stamina dialog in loop and clears once handled or leaving post-quest`() {
        var staminaVisible = false
        var supportVisible = false
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            onExists = { region, img ->
                when {
                    region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen] -> supportVisible
                    else -> false
                }
            },
        )
        val mockRefill = mockk<Refill>(relaxed = true)
        every { mockRefill.isStaminaScreenVisible() } answers { staminaVisible }
        val battle = mockk<Battle>(relaxed = true)
        every { battle.isIdle() } returns false

        val autoBattle = buildAutoBattle(api, battle = battle, refill = mockRefill)

        // 1. afterSelectingQuest times out before Support/Battle/Stamina appears -> sets awaitingPostQuestScreen = true
        autoBattle.afterSelectingQuest()
        assertTrue(
            autoBattle.awaitingPostQuestScreen,
            "afterSelectingQuest must set awaitingPostQuestScreen=true when neither Support nor Battle appeared",
        )
        verify(exactly = 1) { mockRefill.refill() }

        // 2. Late AP refill dialog pops up in loop -> pollScreensOnce() recovers it and clears awaitingPostQuestScreen
        staminaVisible = true
        val handledLateStamina = autoBattle.pollScreensOnce()
        assertTrue(handledLateStamina, "loop must handle late-popping Stamina dialog while awaitingPostQuestScreen is true")
        assertFalse(autoBattle.awaitingPostQuestScreen, "awaitingPostQuestScreen must reset to false after recovery")
        verify(exactly = 2) { mockRefill.refill() }

        // 3. With awaitingPostQuestScreen == false, Stamina icon alone must NOT trigger refill in loop
        val handledWhenCleared = autoBattle.pollScreensOnce()
        assertFalse(handledWhenCleared, "Stamina must not trigger refill in loop once awaitingPostQuestScreen is false")
        verify(exactly = 2) { mockRefill.refill() }

        // 4. When Support appears during afterSelectingQuest, awaitingPostQuestScreen stays false
        staminaVisible = false
        supportVisible = true
        autoBattle.afterSelectingQuest()
        assertFalse(autoBattle.awaitingPostQuestScreen)

        // 5. When support() runs, it clears awaitingPostQuestScreen even if previously set
        autoBattle.awaitingPostQuestScreen = true
        autoBattle.isContinuing = true
        supportVisible = false
        autoBattle.support()
        assertFalse(autoBattle.awaitingPostQuestScreen)
    }

    @Test
    fun `first-run support aborts startQuest if still stuck on SupportScreen after timeout`() {
        val clicks = mutableListOf<Location>()
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            onExists = { region, img ->
                region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen]
            },
            onClick = { loc, _ -> clicks += loc },
        )
        val traces = mutableListOf<RecordedTrace>()
        val servantTracker = mockk<ServantTracker>(relaxed = true)
        val autoBattle = buildAutoBattle(api, servantTracker = servantTracker)
        every { servantTracker.visionHook } returns object : BattleVisionHook {
            override fun onTraceEvent(
                category: String,
                action: String,
                detail: String,
                elapsedMs: Long?,
                isSevere: Boolean,
                screenshot: Pattern?,
            ) {
                traces += RecordedTrace(category, action, detail, elapsedMs, isSevere)
            }
        }

        autoBattle.isContinuing = false
        autoBattle.support()

        assertFalse(
            api.locations.menuStartQuestClick in clicks,
            "support() must not blindly click Start Quest when still stuck on SupportScreen after timeout",
        )
        assertTrue(
            traces.any { it.action == "first_run_party_aborted" && it.isSevere },
            "Aborting startQuest when stuck on SupportScreen must emit severe trace",
        )
    }

    @Test
    fun `first-run battle entry taps safe middle every 500ms during opening cutscene until Attack appears and skips pitch-black or party frames`() {
        val stats = ApiStats()
        val clicks = mutableListOf<Location>()
        var selectedPartyVisible = true
        var battleIdle = false
        var scriptAreaIsBlack = false
        var battleLoadSnaps = 0

        lateinit var api: IFgoAutomataApi
        api = buildApi(
            stats = stats,
            onExists = { region, img ->
                when {
                    region == api.locations.selectedPartyRegion && img === api.images[Images.SelectedParty] -> selectedPartyVisible
                    else -> false
                }
            },
            onIsBlack = { region -> region == api.locations.scriptArea && scriptAreaIsBlack },
            onClick = { loc, times ->
                repeat(times) { clicks += loc }
                if (loc == api.locations.menuStartQuestClick) {
                    // Left Party Confirm; opening cutscene begins after Start Quest click.
                    selectedPartyVisible = false
                }
            },
        )
        val battle = mockk<Battle>(relaxed = true)
        every { battle.isIdle() } answers {
            if (!selectedPartyVisible) {
                battleLoadSnaps++
                // Snap 1: pitch-black loading fade (no tap)
                // Snaps 2..4: non-black opening cutscene (3 taps at 500ms interval)
                // Snap 5: Attack button visible -> stop tapping immediately!
                scriptAreaIsBlack = battleLoadSnaps == 1
                battleIdle = battleLoadSnaps >= 5
            }
            battleIdle
        }

        val autoBattle = buildAutoBattle(api, battle = battle)
        autoBattle.isContinuing = false
        autoBattle.support()

        val safeTap = api.locations.battle.battleSafeMiddleOfScreenClick
        val openingTaps = clicks.filter { it == safeTap }
        assertEquals(3, openingTaps.size, "Expected 3 opening-cutscene taps on non-black frames before Attack appeared; clicks=$clicks")
        assertFalse(autoBattle.awaitingBattleEntry, "awaitingBattleEntry must clear once Attack button appears")
        // Verify 500ms tap cadence on the 3 non-black steps inside waitForFirstRunBattleLoad
        val tapStepWaits = stats.waitedMs.takeLast(3)
        assertEquals(listOf(500L, 500L, 500L), tapStepWaits, "Opening cutscene taps must use 500ms interval")

        // Guard: if SelectedParty is still visible during waitForFirstRunBattleLoad, never tap safe middle!
        val partyClicks = mutableListOf<Location>()
        lateinit var guardedApi: IFgoAutomataApi
        guardedApi = buildApi(
            onExists = { region, img ->
                region == guardedApi.locations.selectedPartyRegion && img === guardedApi.images[Images.SelectedParty]
            },
            onIsBlack = { false },
            onClick = { loc, times -> repeat(times) { partyClicks += loc } },
        )
        val guardedBattle = mockk<Battle>(relaxed = true)
        every { guardedBattle.isIdle() } returns false
        val guardedAutoBattle = buildAutoBattle(guardedApi, battle = guardedBattle)
        guardedAutoBattle.isContinuing = false
        guardedAutoBattle.support()
        assertTrue(
            guardedApi.locations.battle.battleSafeMiddleOfScreenClick !in partyClicks,
            "Must never tap safe middle while SelectedParty is still visible; clicks=$partyClicks",
        )
    }

    @Test
    fun `repeat-run battle entry taps safe middle during loop until Attack appears, respects safety cap, and skips stuck support`() {
        val clicks = mutableListOf<Location>()
        var supportVisible = false
        var battleIdle = false
        var scriptAreaIsBlack = false
        var fakeClockMs = 10_000L

        lateinit var api: IFgoAutomataApi
        api = buildApi(
            onExists = { region, img ->
                region == api.locations.support.screenCheckRegion &&
                    img === api.images[Images.SupportScreen] &&
                    supportVisible
            },
            onIsBlack = { region -> region == api.locations.scriptArea && scriptAreaIsBlack },
            onClick = { loc, times -> repeat(times) { clicks += loc } },
        )
        val battle = mockk<Battle>(relaxed = true)
        every { battle.isIdle() } answers { battleIdle }
        val autoBattle = buildAutoBattle(api, battle = battle)
        autoBattle.clockMillis = { fakeClockMs }

        // 1. Repeat run where Support fades -> arms awaitingBattleEntry
        autoBattle.isContinuing = true
        supportVisible = false
        autoBattle.support()
        assertTrue(autoBattle.awaitingBattleEntry, "Repeat-run support fade must arm awaitingBattleEntry")

        // Pitch-black loading poll -> no tap
        scriptAreaIsBlack = true
        assertFalse(autoBattle.pollScreensOnce())
        assertTrue(clicks.isEmpty(), "Pitch-black loading frame must not be tapped")

        // Non-black opening cutscene polls -> taps safe middle on each poll without claiming screen progress
        scriptAreaIsBlack = false
        fakeClockMs += 500L
        assertFalse(autoBattle.pollScreensOnce())
        fakeClockMs += 500L
        assertFalse(autoBattle.pollScreensOnce())
        val safeTap = api.locations.battle.battleSafeMiddleOfScreenClick
        assertEquals(listOf(safeTap, safeTap), clicks)

        // Attack button appears -> performs battle, clears awaitingBattleEntry, and adds zero extra opening tap
        battleIdle = true
        fakeClockMs += 500L
        assertTrue(autoBattle.pollScreensOnce())
        assertFalse(autoBattle.awaitingBattleEntry)
        assertEquals(2, clicks.size)
        verify(exactly = 1) { battle.performBattle() }

        // 2. Safety window expiry (30s) stops tapping automatically on an unknown screen
        clicks.clear()
        battleIdle = false
        supportVisible = false
        autoBattle.support()
        assertTrue(autoBattle.awaitingBattleEntry)
        fakeClockMs += AutoBattle.BATTLE_ENTRY_TAP_MAX_WINDOW_MS + 1L
        assertFalse(autoBattle.pollScreensOnce())
        assertFalse(autoBattle.awaitingBattleEntry, "awaitingBattleEntry must expire after safety window")
        assertTrue(clicks.isEmpty())

        // 3. Repeat run where Support NEVER fades -> must NOT arm awaitingBattleEntry
        supportVisible = true
        autoBattle.support()
        assertFalse(autoBattle.awaitingBattleEntry, "Stuck Support screen must not arm awaitingBattleEntry")
    }
}
