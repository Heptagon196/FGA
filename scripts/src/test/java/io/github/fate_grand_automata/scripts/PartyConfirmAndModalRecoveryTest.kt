package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.enums.SupportSelectionModeEnum
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.modules.Battle
import io.github.fate_grand_automata.scripts.modules.BattleFlowProbeResult
import io.github.fate_grand_automata.scripts.modules.BattleVisionHook
import io.github.fate_grand_automata.scripts.modules.CEDropsTracker
import io.github.fate_grand_automata.scripts.modules.ConnectionRetry
import io.github.fate_grand_automata.scripts.modules.ExtendedSupportHook
import io.github.fate_grand_automata.scripts.modules.ExtendedSupportHookResult
import io.github.fate_grand_automata.scripts.modules.MaterialsTracker
import io.github.fate_grand_automata.scripts.modules.ModalAndStallHook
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * Unit tests for Issues #8, #9, #11, #25 (plus #16 regression guard):
 * - #8: Cold-starting on restricted Party Confirm (「队伍确认（受限）」) and immediate first-run detection
 * - #11 & #25: Dismissing 「编制限制」 modal BEFORE party slot scan / Start Quest, rejecting peeking edge-only
 *   slots (0 & 5), post-click exit verification & retry, and long Boss intro tolerance (M Spectrum > 8s)
 * - #9: Auto-recovering from FGO server error modal 「该支援角色不存在。」 (single 「退出」 button)
 */
class PartyConfirmAndModalRecoveryTest {

    private data class RecordedTrace(
        val category: String,
        val action: String,
        val detail: String,
        val elapsedMs: Long?,
        val isSevere: Boolean,
    )

    private fun buildApi(
        timeline: MutableList<String> = mutableListOf(),
        waitedMs: MutableList<Long> = mutableListOf(),
        onExists: (Region, Pattern) -> Boolean = { _, _ -> false },
        onFind: ((Region, Pattern) -> Match?)? = null,
        onClick: (Location, Int) -> Unit = { _, _ -> },
    ): IFgoAutomataApi {
        val base = mockk<IFgoAutomataApi>(relaxed = true)
        val imgCache = Images.entries.associateWith { mockk<Pattern>(relaxed = true, name = it.name) }
        every { base.images[any()] } answers { imgCache.getValue(firstArg()) }
        every { base.images[any(), any()] } answers { imgCache.getValue(firstArg()) }
        every { base.locations.scriptArea } returns Region(0, 0, 3200, 1440)
        every { base.locations.menuStartQuestClick } returns Location(2850, 1280)
        every { base.locations.support.screenCheckRegion } returns Region(10, 10, 100, 100)
        every { base.locations.selectedPartyRegion } returns Region(1230, 62, 740, 72)
        every { base.locations.menuScreenRegion } returns Region(2600, 1200, 600, 240)
        every { base.locations.staminaScreenRegion } returns Region(920, 200, 300, 300)
        every { base.locations.inventoryFullRegion } returns Region(1320, 860, 560, 190)
        every { base.locations.ordealCallOutOfPodsRegion } returns Region(1488, 1088, 219, 72)
        every { base.locations.withdrawRegion } returns Region(720, 540, 1800, 333)
        every { base.locations.menuStorySkipRegion } returns Region(2560, 20, 300, 120)
        every { base.locations.retryRegion } returns Region(1620, 1000, 700, 300)
        every { base.locations.continueRegion } returns Region(1720, 1000, 800, 300)
        every { base.locations.resultMatRewardsRegion } returns Region(2400, 1220, 280, 130)
        every { base.locations.resultFriendRequestRegion } returns Region(2200, 150, 100, 94)
        every { base.locations.resultQuestRewardRegion } returns Region(1950, 140, 370, 250)
        every { base.locations.resultScreenRegion } returns Region(420, 300, 700, 200)
        every { base.locations.resultBondRegion } returns Region(2320, 600, 120, 400)
        every { base.locations.resultMasterExpRegion } returns Region(1600, 350, 400, 110)
        every { base.locations.resultMasterLvlUpRegion } returns Region(2310, 160, 250, 270)
        every { base.locations.resultCeRewardRegion } returns Region(1370, 1216, 33, 28)
        every { base.locations.resultCeRewardDetailsRegion } returns Region(193, 512, 135, 115)
        every { base.locations.interludeEndScreenClose } returns Region(1085, 1080, 230, 90)
        every { base.locations.rankUpRegion } returns Region(1870, 730, 220, 340)
        return object : IFgoAutomataApi by base {
            override fun <T> useSameSnapIn(block: () -> T): T = block()
            override fun <T> useColor(block: () -> T): T = block()
            override fun Region.getPattern(tag: String): Pattern = mockk(relaxed = true)
            override fun Duration.wait(applyMultiplier: Boolean) {
                waitedMs += inWholeMilliseconds
            }
            override fun Location.click(times: Int) {
                timeline += "click:${x},${y}"
                onClick(this, times)
            }
            override fun Region.click(times: Int) {
                center.click(times)
            }
            override operator fun Region.contains(image: Pattern): Boolean = exists(image)
            override operator fun Region.contains(images: Collection<Pattern>): Boolean = images.any { contains(it) }
            override fun Region.exists(image: Pattern, timeout: Duration, similarity: Double?): Boolean =
                onExists(this, image)
            override fun Region.find(pattern: Pattern, similarity: Double?): Match? =
                onFind?.invoke(this, pattern)
                    ?: if (exists(pattern, similarity = similarity)) Match(this, 0.99) else null
            override fun Region.find(patterns: Collection<Pattern>, similarity: Double?): Match? =
                patterns.firstNotNullOfOrNull { find(it, similarity) }
            override fun Region.findAll(pattern: Pattern, similarity: Double?): List<Match> =
                find(pattern, similarity)?.let(::listOf) ?: emptyList()
            override fun findImage(region: Region, image: Images): Boolean =
                region.exists(images[image])
        }
    }

    private fun buildAutoBattle(
        api: IFgoAutomataApi,
        battle: Battle = mockk(relaxed = true),
        partySelection: PartySelection = mockk(relaxed = true),
        connectionRetry: ConnectionRetry = mockk(relaxed = true),
        refill: Refill = mockk(relaxed = true),
        withdraw: Withdraw = mockk(relaxed = true),
        servantTracker: ServantTracker = mockk(relaxed = true),
        traces: MutableList<RecordedTrace> = mutableListOf(),
        visionHook: BattleVisionHook? = null,
    ): AutoBattle {
        val support = Support(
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
        }
        every { servantTracker.visionHook } returns object : BattleVisionHook {
            override fun detectPartyConfirmServants(screenshot: Pattern): PartyConfirmVisionObservation? =
                visionHook?.detectPartyConfirmServants(screenshot)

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
        return AutoBattle(
            exitManager = ExitManager(),
            api = api,
            state = BattleState(),
            battle = battle,
            support = support,
            withdraw = withdraw,
            partySelection = partySelection,
            screenshotDrops = mockk<ScreenshotDrops>(relaxed = true),
            connectionRetry = connectionRetry,
            refill = refill,
            matTracker = mockk<MaterialsTracker>(relaxed = true),
            ceDropsTracker = mockk<CEDropsTracker>(relaxed = true),
            servantTracker = servantTracker,
        )
    }

    // =========================================================================
    // Issue #8: Cold-start & first-run detection on restricted 「队伍确认（受限）」
    // =========================================================================

    @Test
    fun `issue 8 cold-start on restricted party confirm starts quest immediately on poll 1 without stalling`() {
        val timeline = mutableListOf<String>()
        val waitedMs = mutableListOf<Long>()
        val traces = mutableListOf<RecordedTrace>()
        var battleIdle = false
        var startQuestClicked = false

        val api = buildApi(
            timeline = timeline,
            waitedMs = waitedMs,
            onClick = { loc, _ ->
                if (loc == Location(2850, 1280)) {
                    startQuestClicked = true
                    battleIdle = true
                }
            },
        )
        val battle = mockk<Battle>(relaxed = true)
        every { battle.isIdle() } answers { battleIdle }
        val partySelection = mockk<PartySelection>(relaxed = true)
        every { partySelection.selectParty() } answers { timeline += "selectParty" }
        val servantTracker = mockk<ServantTracker>(relaxed = true)

        val autoBattle = buildAutoBattle(
            api = api,
            battle = battle,
            partySelection = partySelection,
            servantTracker = servantTracker,
            traces = traces,
            visionHook = object : BattleVisionHook {
                override fun detectPartyConfirmServants(screenshot: Pattern): PartyConfirmVisionObservation {
                    timeline += "visionPartyConfirm"
                    return PartyConfirmVisionObservation(
                        resolvedEntityIds = setOf("svt_504500", "svt_2800100", "svt_704700", "svt_504501", "svt_100100", "svt_100200"),
                        resolvedSlots = 6,
                        nonBlankSlots = 6,
                        slotEntityIds = mapOf(
                            0 to "svt_504500",
                            1 to "svt_2800100",
                            2 to "svt_704700",
                            3 to "svt_504501",
                            4 to "svt_100100",
                            5 to "svt_100200",
                        ),
                    )
                }
            },
        )

        var sawColdStartFlag = false
        autoBattle.modalAndStallHook = object : ModalAndStallHook {
            override fun probeUnrecognizedScreen(
                isColdStart: Boolean,
                consecutiveIdlePolls: Int,
                millisSinceLastProgress: Long,
            ): BattleFlowProbeResult {
                sawColdStartFlag = isColdStart && consecutiveIdlePolls == 1
                return if (!startQuestClicked) BattleFlowProbeResult.PartyConfirmClear else BattleFlowProbeResult.None
            }

            override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult =
                if (!startQuestClicked) BattleFlowProbeResult.PartyConfirmClear else BattleFlowProbeResult.None
        }

        val matched = autoBattle.pollScreensOnce()
        assertTrue(matched, "Cold-start poll 1 must immediately recognize restricted Party Confirm")
        assertTrue(sawColdStartFlag, "First poll must pass isColdStart=true and consecutiveIdlePolls=1")
        assertTrue(startQuestClicked, "Must click menuStartQuestClick on restricted Party Confirm")
        assertEquals(listOf("selectParty", "visionPartyConfirm", "click:2850,1280"), timeline)
        assertTrue(traces.none { it.isSevere }, "Clean cold-start must emit zero severe traces: $traces")
    }

    @Test
    fun `issue 8 and 25 first-run support entering restricted party confirm exits immediately without 6000ms timeout`() {
        val timeline = mutableListOf<String>()
        val waitedMs = mutableListOf<Long>()
        val traces = mutableListOf<RecordedTrace>()
        var battleIdle = false

        val api = buildApi(
            timeline = timeline,
            waitedMs = waitedMs,
            // SelectedParty is NEVER visible on restricted 「受限」 quests!
            onExists = { _, _ -> false },
            onClick = { loc, _ ->
                if (loc == Location(2850, 1280)) battleIdle = true
            },
        )
        val battle = mockk<Battle>(relaxed = true)
        every { battle.isIdle() } answers { battleIdle }
        val autoBattle = buildAutoBattle(api = api, battle = battle, traces = traces)
        autoBattle.modalAndStallHook = object : ModalAndStallHook {
            override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult =
                if (!battleIdle) BattleFlowProbeResult.PartyConfirmClear else BattleFlowProbeResult.None
        }

        autoBattle.isContinuing = false
        autoBattle.support()

        assertTrue(
            traces.none { it.action == "first_run_party_timeout" },
            "Restricted party confirm must NOT fall back to 6000ms first_run_party_timeout",
        )
        assertEquals(
            AutoBattle.FIRST_RUN_PARTY_MIN_WAIT_MS + AutoBattle.START_QUEST_POST_CLICK_WAIT_MS + AutoBattle.FIRST_RUN_BATTLE_LOAD_MIN_WAIT_MS,
            waitedMs.sum(),
            "Restricted party confirm should exit in 500 + 2000 + 400 = 2900ms just like normal party confirm",
        )
        assertEquals(listOf("click:2850,1280"), timeline)
    }

    // =========================================================================
    // Issues #11 & #25: 「编制限制」 modal dismissal BEFORE slot scan & Start Quest
    // =========================================================================

    @Test
    fun `issues 11 and 25 restriction modal is dismissed BEFORE partySelection, vision slot scan, and Start Quest`() {
        val timeline = mutableListOf<String>()
        val traces = mutableListOf<RecordedTrace>()
        var modalOpen = true
        var battleIdle = false

        val api = buildApi(
            timeline = timeline,
            onClick = { loc, _ ->
                if (loc == Location(2850, 1280)) {
                    assertFalse(modalOpen, "menuStartQuestClick MUST NOT be clicked while restriction modal is open!")
                    battleIdle = true
                }
            },
        )
        val battle = mockk<Battle>(relaxed = true)
        every { battle.isIdle() } answers { battleIdle }
        val partySelection = mockk<PartySelection>(relaxed = true)
        every { partySelection.selectParty() } answers {
            assertFalse(modalOpen, "selectParty() MUST NOT run while restriction modal is still open!")
            timeline += "selectParty"
        }

        val autoBattle = buildAutoBattle(
            api = api,
            battle = battle,
            partySelection = partySelection,
            traces = traces,
            visionHook = object : BattleVisionHook {
                override fun detectPartyConfirmServants(screenshot: Pattern): PartyConfirmVisionObservation {
                    assertFalse(modalOpen, "Party Confirm vision scan MUST NOT run before restriction modal is dismissed!")
                    timeline += "visionPartyConfirm"
                    return PartyConfirmVisionObservation(
                        resolvedEntityIds = setOf("s1", "s2", "s3", "s4", "s5", "s6"),
                        resolvedSlots = 6,
                        nonBlankSlots = 6,
                        slotEntityIds = mapOf(0 to "s1", 1 to "s2", 2 to "s3", 3 to "s4", 4 to "s5", 5 to "s6"),
                    )
                }
            },
        )
        autoBattle.modalAndStallHook = object : ModalAndStallHook {
            override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult = when {
                battleIdle -> BattleFlowProbeResult.None
                modalOpen && dismissKnownModals -> {
                    modalOpen = false
                    timeline += "dismissRestrictionModal"
                    BattleFlowProbeResult.DismissedPartyModal
                }
                modalOpen -> BattleFlowProbeResult.PartyModalStillBlocking
                else -> BattleFlowProbeResult.PartyConfirmClear
            }
        }

        autoBattle.isContinuing = false
        autoBattle.support()

        assertEquals(
            listOf("dismissRestrictionModal", "selectParty", "visionPartyConfirm", "click:2850,1280"),
            timeline,
        )
        assertTrue(traces.any { it.action == "party_restriction_modal_dismissed" })
        assertTrue(traces.none { it.isSevere })
    }

    @Test
    fun `issue 25 peeking edge slots 0 and 5 behind center modal are rejected and trigger modal dismissal before Start Quest`() {
        val timeline = mutableListOf<String>()
        val traces = mutableListOf<RecordedTrace>()
        var modalOpen = true
        var battleIdle = false
        var visionCalls = 0

        lateinit var api: IFgoAutomataApi
        api = buildApi(
            timeline = timeline,
            onFind = { region, pattern ->
                if (modalOpen && region == api.locations.scriptArea.let { Region(it.center.x - 220, 1080, 440, 220) } &&
                    pattern === api.images[Images.Close]
                ) {
                    Match(Region(1490, 1164, 218, 72), 0.994)
                } else {
                    null
                }
            },
            onClick = { loc, _ ->
                // Clicking centered Close button dismisses the modal
                if (loc == Location(1599, 1200)) {
                    modalOpen = false
                } else if (loc == Location(2850, 1280)) {
                    assertFalse(modalOpen, "Must NOT click Start Quest while center modal is blocking!")
                    battleIdle = true
                }
            },
        )
        val battle = mockk<Battle>(relaxed = true)
        every { battle.isIdle() } answers { battleIdle }
        val servantTracker = mockk<ServantTracker>(relaxed = true)

        val autoBattle = buildAutoBattle(
            api = api,
            battle = battle,
            servantTracker = servantTracker,
            traces = traces,
            visionHook = object : BattleVisionHook {
                override fun detectPartyConfirmServants(screenshot: Pattern): PartyConfirmVisionObservation {
                    visionCalls++
                    return if (modalOpen) {
                        // Exact reproduction of Issue #25: slots 0 & 5 peek around the 「编制限制」 modal!
                        PartyConfirmVisionObservation(
                            resolvedEntityIds = setOf("svt_504500", "svt_100200"),
                            resolvedSlots = 2,
                            nonBlankSlots = 2,
                            slotEntityIds = mapOf(0 to "svt_504500", 5 to "svt_100200"),
                        )
                    } else {
                        PartyConfirmVisionObservation(
                            resolvedEntityIds = setOf("svt_504500", "svt_2800100", "svt_704700", "svt_504501", "svt_100100", "svt_100200"),
                            resolvedSlots = 6,
                            nonBlankSlots = 6,
                            slotEntityIds = mapOf(
                                0 to "svt_504500",
                                1 to "svt_2800100",
                                2 to "svt_704700",
                                3 to "svt_504501",
                                4 to "svt_100100",
                                5 to "svt_100200",
                            ),
                        )
                    }
                }
            },
        )

        // Start directly inside startQuest() with checkTemplateCloseModal = false to verify defense-in-depth
        // inside observePartyConfirmPrior() itself when edge-only slots 0 & 5 appear!
        val started = autoBattle.startQuest(verifyExit = true, checkTemplateCloseModal = false)

        assertTrue(started)
        assertFalse(modalOpen, "Edge-only peeking observation must trigger template Close dismissal")
        assertEquals(2, visionCalls, "Should re-scan full 6 portraits once modal is dismissed")
        verify(exactly = 0) { servantTracker.observePartyConfirmPrior(setOf("svt_504500", "svt_100200")) }
        verify(exactly = 1) {
            servantTracker.observePartyConfirmPrior(
                setOf("svt_504500", "svt_2800100", "svt_704700", "svt_504501", "svt_100100", "svt_100200"),
            )
        }
        assertEquals(listOf("click:1599,1200", "click:2850,1280"), timeline)
        assertTrue(traces.any { it.action == "party_confirm_edge_slots_occluded" })
    }

    @Test
    fun `issue 25 post-click verification retries Start Quest when still on party confirm or dismisses late modal first`() {
        // Case A: First Start Quest click is swallowed while clear party confirm remains -> retries & succeeds on click #2
        val timelineA = mutableListOf<String>()
        val tracesA = mutableListOf<RecordedTrace>()
        var startClicksA = 0
        var leftPartyA = false

        val apiA = buildApi(
            timeline = timelineA,
            onClick = { loc, _ ->
                if (loc == Location(2850, 1280)) {
                    startClicksA++
                    if (startClicksA >= 2) leftPartyA = true
                }
            },
        )
        val autoBattleA = buildAutoBattle(api = apiA, traces = tracesA)
        autoBattleA.modalAndStallHook = object : ModalAndStallHook {
            override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult =
                if (!leftPartyA) BattleFlowProbeResult.PartyConfirmClear else BattleFlowProbeResult.None
        }

        val startedA = autoBattleA.startQuest(verifyExit = true)
        assertTrue(startedA)
        assertEquals(2, startClicksA, "Must retry menuStartQuestClick when still on clear Party Confirm")
        assertTrue(tracesA.any { it.action == "start_quest_retry_still_on_party_confirm" })

        // Case B: A late modal pops right as Start Quest click #1 lands -> dismisses modal first, then retries click #2!
        val timelineB = mutableListOf<String>()
        var startClicksB = 0
        var lateModalPopped = false
        var leftPartyB = false

        val apiB = buildApi(
            timeline = timelineB,
            onClick = { loc, _ ->
                if (loc == Location(2850, 1280)) {
                    startClicksB++
                    if (startClicksB == 1) {
                        // Modal popped right before/during click #1 and swallowed it!
                        lateModalPopped = true
                    } else {
                        leftPartyB = true
                    }
                }
            },
        )
        val autoBattleB = buildAutoBattle(api = apiB)
        autoBattleB.modalAndStallHook = object : ModalAndStallHook {
            override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult = when {
                leftPartyB -> BattleFlowProbeResult.None
                lateModalPopped && dismissKnownModals -> {
                    lateModalPopped = false
                    timelineB += "dismissLateModal"
                    BattleFlowProbeResult.DismissedPartyModal
                }
                lateModalPopped -> BattleFlowProbeResult.PartyModalStillBlocking
                else -> BattleFlowProbeResult.PartyConfirmClear
            }
        }

        val startedB = autoBattleB.startQuest(verifyExit = true)
        assertTrue(startedB)
        assertEquals(
            listOf("click:2850,1280", "dismissLateModal", "click:2850,1280"),
            timelineB,
            "Must dismiss late modal before retrying Start Quest",
        )
    }

    @Test
    fun `issue 25 long Boss intro banner exceeding 8s (13_5s inside battle load = 16s total) loads cleanly without premature timeout`() {
        val waitedMs = mutableListOf<Long>()
        val traces = mutableListOf<RecordedTrace>()
        var battleLoadStartMs = -1L

        val api = buildApi(
            waitedMs = waitedMs,
            onClick = { loc, _ ->
                if (loc == Location(2850, 1280)) {
                    // Battle load starts after the 2000ms post-click wait following Start Quest.
                    battleLoadStartMs = waitedMs.sum() + AutoBattle.START_QUEST_POST_CLICK_WAIT_MS
                }
            },
        )
        val battle = mockk<Battle>(relaxed = true)
        // Battle idle becomes true ONLY at 13.5s INSIDE waitForFirstRunBattleLoad (16.0s total elapsed)!
        every { battle.isIdle() } answers {
            battleLoadStartMs >= 0L && (waitedMs.sum() - battleLoadStartMs) >= 13_500L
        }
        val autoBattle = buildAutoBattle(api = api, battle = battle, traces = traces)
        autoBattle.modalAndStallHook = object : ModalAndStallHook {
            override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult =
                if (battleLoadStartMs < 0L) BattleFlowProbeResult.PartyConfirmClear else BattleFlowProbeResult.None
        }

        autoBattle.isContinuing = false
        autoBattle.support()

        assertTrue(
            AutoBattle.FIRST_RUN_BATTLE_LOAD_MAX_WAIT_MS >= 15_000L,
            "FIRST_RUN_BATTLE_LOAD_MAX_WAIT_MS must accommodate long Boss intros (> 8s)",
        )
        assertTrue(
            traces.none { it.action == "first_run_battle_load_timeout" },
            "13.5s battle-load Boss intro must be caught at final 15.4s probe without timeout; traces=$traces",
        )
    }

    @Test
    fun `issue 25 empty vision observation from center-modal occlusion triggers template Close fallback and blocks Start Quest if modal persists`() {
        // Case A: AvatarBattleVisionHook returns empty (0, 0, emptyMap()) on center-modal occlusion with modalAndStallHook == null
        // -> must still trigger guarded Images.Close template fallback, re-scan full 6 slots, and succeed!
        val timelineA = mutableListOf<String>()
        var modalOpenA = true
        var visionCallsA = 0
        lateinit var apiA: IFgoAutomataApi
        apiA = buildApi(
            timeline = timelineA,
            onFind = { region, pattern ->
                if (modalOpenA && region == Region(apiA.locations.scriptArea.center.x - 220, 1080, 440, 220) &&
                    pattern === apiA.images[Images.Close]
                ) {
                    Match(Region(1490, 1164, 218, 72), 0.994)
                } else {
                    null
                }
            },
            onClick = { loc, _ ->
                if (loc == Location(1599, 1200)) modalOpenA = false
                if (loc == Location(2850, 1280)) assertFalse(modalOpenA, "Must dismiss modal before Start Quest")
            },
        )
        val servantTrackerA = mockk<ServantTracker>(relaxed = true)
        val autoBattleA = buildAutoBattle(
            api = apiA,
            servantTracker = servantTrackerA,
            visionHook = object : BattleVisionHook {
                override fun detectPartyConfirmServants(screenshot: Pattern): PartyConfirmVisionObservation {
                    visionCallsA++
                    return if (modalOpenA) {
                        PartyConfirmVisionObservation(emptySet(), 0, 0, emptyMap())
                    } else {
                        PartyConfirmVisionObservation(
                            resolvedEntityIds = setOf("s1", "s2", "s3", "s4", "s5", "s6"),
                            resolvedSlots = 6,
                            nonBlankSlots = 6,
                            slotEntityIds = mapOf(0 to "s1", 1 to "s2", 2 to "s3", 3 to "s4", 4 to "s5", 5 to "s6"),
                        )
                    }
                }
            },
        )
        // modalAndStallHook deliberately null!
        assertTrue(autoBattleA.startQuest(verifyExit = false, checkTemplateCloseModal = false))
        assertFalse(modalOpenA)
        assertEquals(2, visionCallsA)
        assertEquals(listOf("click:1599,1200", "click:2850,1280"), timelineA)

        // Case B: Empty vision observation persists AND blocking modal stays open (cannot be dismissed) ->
        // observePartyConfirmPriorChecked MUST return BlockedByModal and abort startQuest WITHOUT clicking Start Quest!
        val timelineB = mutableListOf<String>()
        lateinit var apiB: IFgoAutomataApi
        apiB = buildApi(
            timeline = timelineB,
            onFind = { region, pattern ->
                if (region == Region(apiB.locations.scriptArea.center.x - 220, 1080, 440, 220) &&
                    pattern === apiB.images[Images.Close]
                ) {
                    Match(Region(1490, 1164, 218, 72), 0.994)
                } else {
                    null
                }
            },
        )
        val autoBattleB = buildAutoBattle(
            api = apiB,
            visionHook = object : BattleVisionHook {
                override fun detectPartyConfirmServants(screenshot: Pattern): PartyConfirmVisionObservation =
                    PartyConfirmVisionObservation(emptySet(), 0, 0, emptyMap())
            },
        )
        val startedB = autoBattleB.startQuest(verifyExit = false, checkTemplateCloseModal = false)
        assertFalse(startedB, "Persisting center modal on empty vision observation must abort startQuest")
        assertFalse("click:2850,1280" in timelineB, "Must NEVER click Start Quest when center modal persists!")
    }

    // =========================================================================
    // Issue #9: 「该支援角色不存在。」 single 「退出」 server error modal recovery
    // =========================================================================

    @Test
    fun `issue 9 missing-support modal during first-run transition auto-exits cleanly without clicking Start Quest`() {
        val timeline = mutableListOf<String>()
        val traces = mutableListOf<RecordedTrace>()
        val api = buildApi(timeline = timeline)
        val autoBattle = buildAutoBattle(api = api, traces = traces)

        autoBattle.modalAndStallHook = object : ModalAndStallHook {
            override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult {
                timeline += "clickMissingSupportExit"
                return BattleFlowProbeResult.DismissedMissingSupportModal
            }
        }

        autoBattle.isContinuing = false
        autoBattle.support()

        assertEquals(listOf("clickMissingSupportExit"), timeline)
        assertFalse("click:2850,1280" in timeline, "Must NOT click Start Quest after missing-support modal!")
        assertTrue(traces.any { it.action == "missing_support_modal_dismissed" && !it.isSevere })
    }

    @Test
    fun `issue 9 missing-support modal during repeat-run loading screen recovers via pollScreensOnce back to support`() {
        val timeline = mutableListOf<String>()
        val traces = mutableListOf<RecordedTrace>()
        var modalOpen = true
        var supportVisible = false
        var supportSelected = false

        lateinit var api: IFgoAutomataApi
        api = buildApi(
            timeline = timeline,
            onExists = { region, pattern ->
                region == api.locations.support.screenCheckRegion &&
                    pattern === api.images[Images.SupportScreen] &&
                    supportVisible
            },
        )
        val autoBattle = buildAutoBattle(api = api, traces = traces)
        autoBattle.isContinuing = true
        autoBattle.modalAndStallHook = object : ModalAndStallHook {
            override fun probeUnrecognizedScreen(
                isColdStart: Boolean,
                consecutiveIdlePolls: Int,
                millisSinceLastProgress: Long,
            ): BattleFlowProbeResult {
                if (modalOpen && consecutiveIdlePolls >= 4) {
                    modalOpen = false
                    supportVisible = true
                    timeline += "clickExitMissingSupport"
                    return BattleFlowProbeResult.DismissedMissingSupportModal
                }
                return BattleFlowProbeResult.None
            }
        }

        // First 3 idle polls during loading animation do not trigger OCR recovery yet
        assertFalse(autoBattle.pollScreensOnce())
        assertFalse(autoBattle.pollScreensOnce())
        assertFalse(autoBattle.pollScreensOnce())
        assertTrue(timeline.isEmpty())

        // Poll 4 detects 「该支援角色不存在。」 and clicks 「退出」, returning to Support screen!
        assertTrue(autoBattle.pollScreensOnce())
        assertEquals(listOf("clickExitMissingSupport"), timeline)
        assertTrue(traces.any { it.action == "missing_support_modal_dismissed" })

        // Next poll matches Support screen and continues farming (repeat-run #16 fade wait stays intact)!
        supportSelected = autoBattle.pollScreensOnce()
        assertTrue(supportSelected, "After dismissing missing-support modal, loop must match Support and resume")
    }

    @Test
    fun `issue 25 startQuest aborts without clicking Start Quest if blocking modal persists past max dismiss retries`() {
        val timeline = mutableListOf<String>()
        val traces = mutableListOf<RecordedTrace>()
        val api = buildApi(timeline = timeline)
        val autoBattle = buildAutoBattle(api = api, traces = traces)
        var dismissAttempts = 0

        autoBattle.modalAndStallHook = object : ModalAndStallHook {
            override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult =
                if (dismissKnownModals) {
                    dismissAttempts++
                    BattleFlowProbeResult.DismissedPartyModal
                } else {
                    // Still blocked even after final dismissal attempt!
                    BattleFlowProbeResult.PartyModalStillBlocking
                }
        }

        val started = autoBattle.startQuest(verifyExit = true)
        assertFalse(started, "startQuest must abort cleanly if blocking modal persists")
        assertEquals(AutoBattle.MAX_PARTY_MODAL_DISMISS_ATTEMPTS, dismissAttempts)
        assertFalse("click:2850,1280" in timeline, "Must NEVER click Start Quest while modal persists!")
        assertTrue(traces.any { it.action == "party_confirm_modal_dismiss_failed" && it.isSevere })
    }

    @Test
    fun `issue 9 missing-support modal appearing mid battle-load wait auto-exits without false battle load timeout`() {
        val timeline = mutableListOf<String>()
        val waitedMs = mutableListOf<Long>()
        val traces = mutableListOf<RecordedTrace>()
        var dismissedMissing = false

        val api = buildApi(timeline = timeline, waitedMs = waitedMs)
        val battle = mockk<Battle>(relaxed = true)
        every { battle.isIdle() } returns false
        val autoBattle = buildAutoBattle(api = api, battle = battle, traces = traces)

        var startClicked = false
        autoBattle.modalAndStallHook = object : ModalAndStallHook {
            override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult = when {
                !startClicked -> {
                    BattleFlowProbeResult.PartyConfirmClear
                }
                !dismissedMissing && waitedMs.sum() >= 5_000L -> {
                    dismissedMissing = true
                    timeline += "dismissMissingDuringBattleLoad"
                    BattleFlowProbeResult.DismissedMissingSupportModal
                }
                else -> BattleFlowProbeResult.None
            }
        }
        val apiWithTrack = buildApi(
            timeline = timeline,
            waitedMs = waitedMs,
            onClick = { loc, _ ->
                if (loc == Location(2850, 1280)) startClicked = true
            },
        )
        val autoBattleTracked = buildAutoBattle(api = apiWithTrack, battle = battle, traces = traces)
        autoBattleTracked.modalAndStallHook = autoBattle.modalAndStallHook

        autoBattleTracked.isContinuing = false
        autoBattleTracked.support()

        assertTrue(dismissedMissing, "Late missing-support modal during battle load must be dismissed")
        assertTrue(traces.any { it.action == "missing_support_modal_dismissed" && "battle_load_wait" in it.detail })
        assertTrue(
            traces.none { it.action == "first_run_battle_load_timeout" },
            "Recovered missing-support modal must not emit false battle_load_timeout",
        )
    }

    @Test
    fun `template close fallback never dismisses Ordeal Call out-of-pods, Stamina, InventoryFull, or Withdraw`() {
        lateinit var api: IFgoAutomataApi
        var ordealOutOfPods = false
        var inventoryFull = false
        var closeVisible = true
        api = buildApi(
            onExists = { region, pattern ->
                when {
                    region == api.locations.ordealCallOutOfPodsRegion && pattern === api.images[Images.Close] -> ordealOutOfPods
                    region == api.locations.inventoryFullRegion && pattern === api.images[Images.InventoryFull] -> inventoryFull
                    else -> false
                }
            },
            onFind = { region, pattern ->
                if (closeVisible && pattern === api.images[Images.Close] &&
                    region == Region(api.locations.scriptArea.center.x - 220, 1080, 440, 220)
                ) {
                    Match(Region(1490, 1164, 218, 72), 0.99)
                } else {
                    null
                }
            },
        )
        val refill = mockk<Refill>(relaxed = true)
        val withdraw = mockk<Withdraw>(relaxed = true)
        var staminaVisible = false
        var withdrawVisible = false
        every { refill.isStaminaScreenVisible() } answers { staminaVisible }
        every { withdraw.needsToWithdraw() } answers { withdrawVisible }

        val autoBattle = buildAutoBattle(api = api, refill = refill, withdraw = withdraw)

        assertTrue(autoBattle.isPartyConfirmBlockingCloseTemplateVisible())

        ordealOutOfPods = true
        assertFalse(autoBattle.isPartyConfirmBlockingCloseTemplateVisible(), "Must not steal Ordeal Call Out of Pods")
        ordealOutOfPods = false

        inventoryFull = true
        assertFalse(autoBattle.isPartyConfirmBlockingCloseTemplateVisible(), "Must not steal Inventory Full")
        inventoryFull = false

        staminaVisible = true
        assertFalse(autoBattle.isPartyConfirmBlockingCloseTemplateVisible(), "Must not dismiss AP Stamina screen")
        staminaVisible = false

        withdrawVisible = true
        assertFalse(autoBattle.isPartyConfirmBlockingCloseTemplateVisible(), "Must not dismiss Withdraw screen")
        withdrawVisible = false
    }

    @Test
    fun `repeat-run quest-entry loading defers OCR for 12s, throttles repeats at 6s, and recovers stuck loading modal cleanly`() {
        val timeline = mutableListOf<String>()
        val traces = mutableListOf<RecordedTrace>()
        var fakeClockMs = 5_000L
        var supportVisible = true
        var battleIdle = false

        lateinit var api: IFgoAutomataApi
        api = buildApi(
            timeline = timeline,
            onExists = { region, pattern ->
                if (region == api.locations.support.screenCheckRegion &&
                    pattern === api.images[Images.SupportScreen] &&
                    supportVisible
                ) {
                    // Simulate Support fading out immediately after selection during waitUntilOrTimeout.
                    supportVisible = false
                    true
                } else {
                    false
                }
            },
        )
        val battle = mockk<Battle>(relaxed = true)
        every { battle.isIdle() } answers { battleIdle }
        val trackedBattle = buildAutoBattle(api = api, battle = battle, traces = traces)
        trackedBattle.clockMillis = { fakeClockMs }
        trackedBattle.isContinuing = true

        val loadingProbes = mutableListOf<Pair<Int, Long>>()
        var unrecognizedProbes = 0
        var loadingProbeResult = BattleFlowProbeResult.None
        trackedBattle.modalAndStallHook = object : ModalAndStallHook {
            override fun probeUnrecognizedScreen(
                isColdStart: Boolean,
                consecutiveIdlePolls: Int,
                millisSinceLastProgress: Long,
            ): BattleFlowProbeResult {
                unrecognizedProbes++
                return BattleFlowProbeResult.None
            }

            override fun probeBattleEntryLoading(
                consecutiveIdlePolls: Int,
                millisSinceLastProgress: Long,
            ): BattleFlowProbeResult {
                loadingProbes += consecutiveIdlePolls to millisSinceLastProgress
                if (loadingProbeResult == BattleFlowProbeResult.DismissedMissingSupportModal) {
                    timeline += "dismissLoadingModal"
                }
                return loadingProbeResult
            }
        }

        // 1. Poll matches Support -> support() selects support and waits for fade -> arms awaitingBattleEntry!
        assertTrue(trackedBattle.pollScreensOnce(), "Poll 1 must match Support and select support")
        assertTrue(trackedBattle.awaitingBattleEntry, "Repeat-run support exit must arm awaitingBattleEntry")

        // 2. Normal 2–19.5s (39 polls) low-end/slow-network quest-entry loading -> ZERO OCR probes!
        repeat(39) {
            fakeClockMs += 500L
            assertFalse(trackedBattle.pollScreensOnce())
        }
        assertTrue(loadingProbes.isEmpty(), "Normal 0..19.5s quest-entry loading must incur 0 OCR probes; got $loadingProbes")
        assertEquals(0, unrecognizedProbes)

        // 3. At 20.0s elapsed (poll 40): first loading probe fires (still loading -> None).
        fakeClockMs += 500L
        assertFalse(trackedBattle.pollScreensOnce())
        assertEquals(listOf(40 to AutoBattle.LOADING_OCR_PROBE_START_MS), loadingProbes)

        // 4. Next 7.5s (15 polls, 20.5s..27.5s): throttled -> ZERO additional loading probes!
        repeat(15) {
            fakeClockMs += 500L
            assertFalse(trackedBattle.pollScreensOnce())
        }
        assertEquals(1, loadingProbes.size, "Repeat loading probes must be throttled for 8s; got $loadingProbes")

        // 5. At 28.0s (+8s): second loading probe detects stuck missing-support modal and recovers!
        loadingProbeResult = BattleFlowProbeResult.DismissedMissingSupportModal
        fakeClockMs += 500L
        assertTrue(trackedBattle.pollScreensOnce())
        assertEquals(2, loadingProbes.size)
        assertEquals(28_000L, loadingProbes.last().second)
        assertFalse(trackedBattle.awaitingBattleEntry, "Dismissing loading modal must clear awaitingBattleEntry")
        assertEquals("dismissLoadingModal", timeline.last())
        assertTrue(traces.any { it.action == "missing_support_modal_dismissed" })
        assertEquals(0, unrecognizedProbes)
    }
}
