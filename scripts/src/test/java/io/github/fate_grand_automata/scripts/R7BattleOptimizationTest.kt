package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.enums.CardTypeEnum
import io.github.fate_grand_automata.scripts.enums.GameServer
import io.github.fate_grand_automata.scripts.enums.SpamEnum
import io.github.fate_grand_automata.scripts.enums.SupportSelectionModeEnum
import io.github.fate_grand_automata.scripts.locations.AttackScreenLocations
import io.github.fate_grand_automata.scripts.locations.BattleScreenLocations
import io.github.fate_grand_automata.scripts.locations.FPLocations
import io.github.fate_grand_automata.scripts.locations.Locations
import io.github.fate_grand_automata.scripts.locations.LotteryLocations
import io.github.fate_grand_automata.scripts.locations.MasterLocations
import io.github.fate_grand_automata.scripts.locations.ScriptAreaTransforms
import io.github.fate_grand_automata.scripts.locations.ServantLevelLocations
import io.github.fate_grand_automata.scripts.locations.SkillLocations
import io.github.fate_grand_automata.scripts.locations.SupportScreenLocations
import io.github.fate_grand_automata.scripts.models.AutoSkillAction
import io.github.fate_grand_automata.scripts.models.CommandCard
import io.github.fate_grand_automata.scripts.models.FieldSlot
import io.github.fate_grand_automata.scripts.models.NpSpamConfig
import io.github.fate_grand_automata.scripts.models.OrderChangeMember
import io.github.fate_grand_automata.scripts.models.ServantSpamConfig
import io.github.fate_grand_automata.scripts.models.TeamSlot
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.modules.AutoChooseTarget
import io.github.fate_grand_automata.scripts.modules.AutoSkill
import io.github.fate_grand_automata.scripts.modules.Battle
import io.github.fate_grand_automata.scripts.modules.BattleFlowProbeResult
import io.github.fate_grand_automata.scripts.modules.BattleVisionHook
import io.github.fate_grand_automata.scripts.modules.CEDropsTracker
import io.github.fate_grand_automata.scripts.modules.Card
import io.github.fate_grand_automata.scripts.modules.CardParser
import io.github.fate_grand_automata.scripts.modules.Caster
import io.github.fate_grand_automata.scripts.modules.ConnectionRetry
import io.github.fate_grand_automata.scripts.modules.ExtendedSupportHook
import io.github.fate_grand_automata.scripts.modules.ExtendedSupportHookResult
import io.github.fate_grand_automata.scripts.modules.FrontlineVisionLock
import io.github.fate_grand_automata.scripts.modules.MaterialsTracker
import io.github.fate_grand_automata.scripts.modules.ModalAndStallHook
import io.github.fate_grand_automata.scripts.modules.PartySelection
import io.github.fate_grand_automata.scripts.modules.Refill
import io.github.fate_grand_automata.scripts.modules.ScreenshotDrops
import io.github.fate_grand_automata.scripts.modules.ServantTracker
import io.github.fate_grand_automata.scripts.modules.ShuffleChecker
import io.github.fate_grand_automata.scripts.modules.SkillSpam
import io.github.fate_grand_automata.scripts.modules.StageTracker
import io.github.fate_grand_automata.scripts.modules.Support
import io.github.fate_grand_automata.scripts.modules.Withdraw
import io.github.fate_grand_automata.scripts.prefs.IBattleConfig
import io.github.fate_grand_automata.scripts.prefs.IPreferences
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferences
import io.github.lib_automata.ColorManager
import io.github.lib_automata.ExitManager
import io.github.lib_automata.GestureService
import io.github.lib_automata.HighlightColor
import io.github.lib_automata.Highlighter
import io.github.lib_automata.Location
import io.github.lib_automata.Match
import io.github.lib_automata.OcrService
import io.github.lib_automata.Pattern
import io.github.lib_automata.PlatformImpl
import io.github.lib_automata.PlatformPrefs
import io.github.lib_automata.RealClicker
import io.github.lib_automata.RealImageMatcher
import io.github.lib_automata.RealScale
import io.github.lib_automata.RealSwiper
import io.github.lib_automata.RealTransformer
import io.github.lib_automata.Region
import io.github.lib_automata.ScreenshotManager
import io.github.lib_automata.ScreenshotService
import io.github.lib_automata.Size
import io.github.lib_automata.StandardAutomataApi
import io.github.lib_automata.Waiter
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Unit tests for `r7` FGA scripts optimizations:
 * - P0-4: `ServantTracker.shouldDetectUsableNpsWithVision` gating, grayscale turn-start & zero
 *   details-dialog opens when `BattleVisionHook.isOnnxRecognitionEnabled == false`, no false
 *   `FailedToDetermineCards`, and fast `Caster.orderChange` without 10s vision spin.
 * - P0-2: Clean `SelectedParty` first-run start skips redundant full-frame pre-battle OCR probes.
 * - P1-5: Safe `AutoBattle` `inBattleLoopScreens` short-circuiting, safe `between_waves` hoisting,
 *   and periodic safety fallback to non-battle screens.
 */
class R7BattleOptimizationTest {

    private class FakePattern(
        override val width: Int = 1280,
        override val height: Int = 720,
        override var tag: String = "",
        private val cropRegion: Region = Region(0, 0, width, height),
        private val onFind: (Region, Pattern) -> Boolean = { _, _ -> false },
        private val onIsBlack: (Region) -> Boolean = { false },
    ) : Pattern {
        override fun resize(size: Size): Pattern = FakePattern(size.width, size.height, tag, cropRegion, onFind, onIsBlack)
        override fun resize(target: Pattern, size: Size) { target.tag = tag }
        override fun findMatches(template: Pattern, similarity: Double): Sequence<Match> =
            if (onFind(cropRegion, template)) sequenceOf(Match(Region(0, 0, 10, 10), 0.99)) else emptySequence()
        override fun crop(region: Region): Pattern = FakePattern(region.width, region.height, tag, region, onFind, onIsBlack)
        override fun save(stream: OutputStream) = Unit
        override fun copy(): Pattern = FakePattern(width, height, tag, cropRegion, onFind, onIsBlack)
        override fun toGrayscale(): Pattern = copy()
        override fun threshold(value: Double): Pattern = copy()
        override fun isWhite(): Boolean = false
        override fun isBlack(): Boolean = onIsBlack(cropRegion)
        override fun floodFill(x: Double, y: Double, maxDiff: Double, newValue: Double): Pattern = this
        override fun fillText(): Pattern = copy()
        override fun close() = Unit
    }

    private class Harness(
        val onMatch: (Region, Pattern) -> Boolean = { _, _ -> false },
        val onIsBlack: (Region) -> Boolean = { false },
    ) : AutoCloseable {
        val colors = ColorManager()
        val exitManager = ExitManager()
        val platform = object : PlatformImpl {
            override val windowRegion = Region(0, 0, 1280, 720)
            override val canLongSwipe = true
            override val prefs = object : PlatformPrefs {
                override val debugMode = false
                override val minSimilarity = 0.8
                override val waitMultiplier = 1.0
                override val swipeMultiplier = 1.0
            }
            override fun getResizableBlankPattern(): Pattern = FakePattern()
            override fun highlight(region: Region, duration: Duration, color: HighlightColor) = Unit
        }
        val prefs = mockk<IPreferences>(relaxed = true).also { p ->
            every { p.gameServer } returns GameServer.Cn
            every { p.platformPrefs } returns platform.prefs
            every { p.waitBeforeTurn } returns Duration.ZERO
            every { p.waitBeforeCards } returns 2000.milliseconds
            every { p.waitAfterOrderChange } returns 1000.milliseconds
            every { p.skillDelay } returns 500.milliseconds
            every { p.servantDetailsWait } returns Duration.ZERO
            every { p.skipServantFaceCardCheck } returns false
            every { p.treatSupportLikeOwnServant } returns false
            every { p.stageCounterNew } returns false
            every { p.stageCounterSimilarity } returns 0.85
            every { p.npCardDetectionSimilarity } returns 0.7
            every { p.withdrawEnabled } returns true
        }
        val area = FgoGameAreaManager(Size(1280, 720)) { Location(0, 0) }
        val scale = RealScale(area)
        val transform = RealTransformer(area, scale)
        val transforms = ScriptAreaTransforms(prefs, scale, area, platform)
        val imgCache = Images.entries.associateWith { FakePattern(16, 16, tag = it.name) }
        val images = mockk<IImageLoader>(relaxed = true).also { loader ->
            every { loader[any()] } answers { imgCache.getValue(firstArg()) }
            every { loader[any(), any()] } answers { imgCache.getValue(firstArg()) }
            every { loader.hasServerImage(any(), any()) } returns true
        }
        val messages = mockk<IScriptMessages>(relaxed = true)
        val capturedColorFlags = mutableListOf<Boolean>()
        val clicks = mutableListOf<Location>()
        val waitsMs = mutableListOf<Long>()
        val matchedImages = mutableListOf<String>()

        val screenshotService = object : ScreenshotService {
            override fun takeScreenshot(): Pattern {
                capturedColorFlags += colors.isColor
                return FakePattern(
                    width = 1280,
                    height = 720,
                    onFind = { region, tpl ->
                        matchedImages += tpl.tag
                        onMatch(region, tpl)
                    },
                    onIsBlack = onIsBlack,
                )
            }
            override fun startRecording(): AutoCloseable? = null
            override fun close() = Unit
        }
        val gestures = object : GestureService {
            override fun click(location: Location, times: Int) { repeat(times) { clicks += location } }
            override fun swipe(start: Location, end: Location) = Unit
            override fun close() = Unit
        }
        val waiter = object : Waiter {
            override fun invoke(duration: Duration, applyMultiplier: Boolean) {
                waitsMs += duration.inWholeMilliseconds
            }
        }
        val highlight = object : Highlighter {
            override fun invoke(region: Region, color: HighlightColor, duration: Duration) = Unit
        }
        val ocr = object : OcrService {
            override fun detectText(pattern: Pattern): String = ""
            override fun close() = Unit
        }
        val manager = ScreenshotManager(area, screenshotService, scale, colors)
        val matcher = RealImageMatcher(exitManager, manager, platform, waiter, highlight, transform)
        val clicker = RealClicker(gestures, exitManager, transform)
        val swiper = RealSwiper(gestures, platform, transform, manager)
        val stdApi = StandardAutomataApi(manager, highlight, clicker, matcher, transform, colors, waiter, ocr)
        val locations = Locations(
            scriptAreaTransforms = transforms,
            fp = FPLocations(transforms),
            lottery = LotteryLocations(transforms),
            support = SupportScreenLocations(transforms),
            attack = AttackScreenLocations(transforms),
            battle = BattleScreenLocations(transforms, MasterLocations(transforms, images, stdApi, messages)),
            servant = ServantLevelLocations(transforms),
            skill = SkillLocations(transforms),
        )
        val api = FgoAutomataApi(stdApi, prefs, images, locations, messages)

        fun isRegion(imgRegion: Region, target: Region): Boolean = imgRegion == transform.toImage(target)

        override fun close() {
            manager.close()
        }
    }

    // =========================================================================
    // P0-4: shouldDetectUsableNpsWithVision
    // =========================================================================

    @Test
    fun `P0-4 shouldDetectUsableNpsWithVision requires chain priority + NP spam or force override`() {
        Harness().use { h ->
            val config = mockk<IBattleConfig>(relaxed = true)
            every { config.useChainPriority } returns listOf(false)
            every { config.spam } returns List(6) { ServantSpamConfig() }

            val tracker = ServantTracker(h.api, config)
            tracker.visionHook = object : BattleVisionHook {}
            tracker.updateFrontlineVisionLocks(
                mapOf(FieldSlot.A to FrontlineVisionLock("svt_a", entityId = "svt_a", score = 0.9f)),
            )

            // Default: chain priority off, NP spam off -> false
            assertFalse(tracker.shouldDetectUsableNpsWithVision)

            // Chain priority on, NP spam still off -> false
            every { config.useChainPriority } returns listOf(true)
            assertFalse(tracker.shouldDetectUsableNpsWithVision)

            // NP spam on, chain priority off -> false
            every { config.useChainPriority } returns listOf(false)
            every { config.spam } returns listOf(ServantSpamConfig(np = NpSpamConfig(spam = SpamEnum.Spam, waves = setOf(1))))
            assertFalse(tracker.shouldDetectUsableNpsWithVision)

            // Both chain priority AND NP spam on -> true
            every { config.useChainPriority } returns listOf(true)
            assertTrue(tracker.shouldDetectUsableNpsWithVision)

            // Conditional battle force override enables it even when chain priority + NP spam are off
            every { config.useChainPriority } returns listOf(false)
            every { config.spam } returns List(6) { ServantSpamConfig() }
            tracker.forceDetectUsableNpsWithVision = true
            assertTrue(tracker.shouldDetectUsableNpsWithVision)

            // Disabled ONNX hook overrides everything to false
            tracker.visionHook = object : BattleVisionHook {
                override val isOnnxRecognitionEnabled: Boolean = false
            }
            assertFalse(tracker.shouldDetectUsableNpsWithVision)
            tracker.close()
        }
    }

    @Test
    fun `P0-4 ONNX-disabled hook keeps turn-start grayscale, skips details dialogs and CardParser warnings, and avoids 10s order-change spin`() {
        var battleScreenChecksAfterOrderChange = 0
        var inOrderChange = false
        lateinit var h: Harness
        h = Harness(
            onMatch = { region, tpl ->
                when {
                    tpl === h.imgCache[Images.ServantExist] &&
                        FieldSlot.list.any { h.isRegion(region, h.locations.battle.servantPresentRegion(it)) } -> true
                    tpl === h.imgCache[Images.Buster] -> true
                    tpl === h.imgCache[Images.SkillUse] -> true
                    tpl === h.imgCache[Images.BattleScreen] -> {
                        if (!inOrderChange) {
                            true
                        } else {
                            // Vanish on first check (order-change animation started), then reappear!
                            battleScreenChecksAfterOrderChange++ >= 1
                        }
                    }
                    tpl.tag == "master-skill-probe" -> true
                    else -> false
                }
            },
        )
        h.use {
            val state = BattleState()
            val config = mockk<IBattleConfig>(relaxed = true)
            every { config.addRaidTurnDelay } returns false
            every { config.autoChooseTarget } returns false
            every { config.useChainPriority } returns listOf(false)

            val tracker = ServantTracker(h.api, config)
            var frontlineCalls = 0
            tracker.visionHook = object : BattleVisionHook {
                override val isOnnxRecognitionEnabled: Boolean = false
                override fun detectFrontline(screenshot: Pattern): Map<FieldSlot, FrontlineVisionLock>? {
                    frontlineCalls++
                    return null
                }
            }

            val parser = CardParser(h.api, tracker)
            val caster = Caster(h.api, state, tracker)
            val battle = Battle(
                api = h.api,
                servantTracker = tracker,
                state = state,
                battleConfig = config,
                autoSkill = mockk(relaxed = true),
                caster = caster,
                card = mockk(relaxed = true),
                skillSpam = mockk(relaxed = true),
                shuffleChecker = ShuffleChecker(),
                stageTracker = StageTracker(h.api, state),
                autoChooseTarget = AutoChooseTarget(h.api, state),
            )

            // 1. Turn start + beginTurn stay 100% grayscale with 0 detectFrontline calls & 0 details-dialog clicks!
            val onTurnStarted = Battle::class.java.getDeclaredMethod("onTurnStarted").apply { isAccessible = true }
            onTurnStarted.invoke(battle)
            tracker.beginTurn()
            assertEquals(0, frontlineCalls)
            assertTrue(h.capturedColorFlags.isNotEmpty())
            assertTrue(h.capturedColorFlags.all { !it }, "Fixed run with ONNX disabled must NOT switch turn-start to color")
            assertTrue(h.clicks.isEmpty(), "Fixed run with ONNX disabled must NOT open Servant details dialogs!")

            // 2. CardParser does not require color frame and does not emit FailedToDetermineCards for Unknown servants
            assertFalse(parser.requiresColorFrame)
            val cards = parser.parse()
            assertEquals(5, cards.size)
            assertTrue(cards.all { it.type == CardTypeEnum.Buster && it.servant == TeamSlot.Unknown })
            verify(exactly = 0) { h.messages.notify(any<ScriptNotify.FailedToDetermineCards>()) }

            // 3. Caster.orderChange takes the fast non-ONNX waitAfterOrderChange branch (0 color captures,
            //    0 detectFrontline calls, and does NOT spin up to ORDER_CHANGE_SAFETY_CEILING_MS = 10_000ms)!
            h.waitsMs.clear()
            h.capturedColorFlags.clear()
            inOrderChange = true
            caster.orderChange(AutoSkillAction.OrderChange(OrderChangeMember.Starting.A, OrderChangeMember.Sub.A))
            assertEquals(0, frontlineCalls, "Order change with ONNX disabled must invoke 0 detectFrontline calls")
            assertTrue(
                h.waitsMs.sum() < Caster.ORDER_CHANGE_SAFETY_CEILING_MS,
                "Order change with ONNX disabled must not spin to 10s safety ceiling; waited=${h.waitsMs.sum()}ms",
            )
            assertTrue(h.capturedColorFlags.all { !it }, "Order change with ONNX disabled must not switch to color")
            tracker.close()
        }
    }

    // =========================================================================
    // P0-2: Clean SelectedParty skips redundant pre-battle OCR probes
    // =========================================================================

    @Test
    fun `P0-2 clean normal SelectedParty run skips redundant upfront and post-click OCR probes`() {
        var inPartyConfirm = true
        var battleIdle = false
        var ocrProbeCalls = 0

        lateinit var h: Harness
        h = Harness(
            onMatch = { region, tpl ->
                when {
                    inPartyConfirm && tpl === h.imgCache[Images.SelectedParty] &&
                        h.isRegion(region, h.locations.selectedPartyRegion) -> true
                    battleIdle && tpl === h.imgCache[Images.BattleScreen] &&
                        h.isRegion(region, h.locations.battle.screenCheckRegion) -> true
                    else -> false
                }
            },
        )
        h.use {
            val state = BattleState()
            val battle = mockk<Battle>(relaxed = true)
            every { battle.isIdle() } answers { battleIdle }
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
            val tracker = mockk<ServantTracker>(relaxed = true).also {
                every { it.visionHook } returns object : BattleVisionHook {
                    override val isOnnxRecognitionEnabled: Boolean = false
                }
            }
            val startQuestScreenLoc = h.transform.toScreen(h.locations.menuStartQuestClick)
            val customGestures = object : GestureService {
                override fun click(location: Location, times: Int) {
                    h.clicks += location
                    if (location == startQuestScreenLoc) {
                        // Normal FGO behavior: Party Confirm disappears right after clicking Start Quest,
                        // and battle takes ~4s to finish loading!
                        inPartyConfirm = false
                    }
                }
                override fun swipe(start: Location, end: Location) = Unit
                override fun close() = Unit
            }
            val clicker = RealClicker(customGestures, h.exitManager, h.transform)
            val stdApi = StandardAutomataApi(h.manager, h.highlight, clicker, h.matcher, h.transform, h.colors, h.waiter, h.ocr)
            val api = FgoAutomataApi(stdApi, h.prefs, h.images, h.locations, h.messages)
            // Make battle become idle once 4s of battle load have elapsed (normal loading screen < 8s probe threshold)
            var totalWaited = 0L
            val trackingWaiter = object : Waiter {
                override fun invoke(duration: Duration, applyMultiplier: Boolean) {
                    totalWaited += duration.inWholeMilliseconds
                    if (!inPartyConfirm && totalWaited >= 5_000L) {
                        battleIdle = true
                    }
                }
            }
            val apiWithClock = FgoAutomataApi(
                StandardAutomataApi(h.manager, h.highlight, clicker, h.matcher, h.transform, h.colors, trackingWaiter, h.ocr),
                h.prefs,
                h.images,
                h.locations,
                h.messages,
            )

            val autoBattle = AutoBattle(
                exitManager = h.exitManager,
                api = apiWithClock,
                state = state,
                battle = battle,
                support = support,
                withdraw = mockk(relaxed = true),
                partySelection = mockk(relaxed = true),
                screenshotDrops = mockk(relaxed = true),
                connectionRetry = mockk(relaxed = true),
                refill = mockk(relaxed = true),
                matTracker = mockk(relaxed = true),
                ceDropsTracker = mockk(relaxed = true),
                servantTracker = tracker,
            )
            autoBattle.modalAndStallHook = object : ModalAndStallHook {
                override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult {
                    ocrProbeCalls++
                    return BattleFlowProbeResult.None
                }
            }

            autoBattle.isContinuing = false
            autoBattle.support()

            assertEquals(0, ocrProbeCalls, "Normal Run 1 with clean SelectedParty + 4s battle load must invoke ZERO full-frame OCR probes")
            assertTrue(battleIdle)
            assertEquals(1, h.clicks.count { it == startQuestScreenLoc })
        }
    }

    @Test
    fun `r8 support transition throttles repeat None OCR probes during non-black fade and skips duplicate startQuest probe after PartyConfirmClear`() {
        // Case A: Non-black "正在通信" fade lasts 1200ms after tapping Support, then clean SelectedParty appears at poll 3 (1200ms).
        // Poll 1 (500ms) runs 1 OCR probe -> None -> throttled for 1800ms, so polls 2 (700ms) and 3 (1200ms) run
        // zero-cost template checks ONLY and match SelectedParty cleanly with 1 total OCR call (down from 3!).
        run {
            var totalWaited = 0L
            var inPartyConfirm = false
            var battleIdle = false
            var ocrProbeCalls = 0

            lateinit var h: Harness
            h = Harness(
                onMatch = { region, tpl ->
                    when {
                        inPartyConfirm && tpl === h.imgCache[Images.SelectedParty] &&
                            h.isRegion(region, h.locations.selectedPartyRegion) -> true
                        battleIdle && tpl === h.imgCache[Images.BattleScreen] &&
                            h.isRegion(region, h.locations.battle.screenCheckRegion) -> true
                        else -> false
                    }
                },
            )
            h.use {
                val state = BattleState()
                val battle = mockk<Battle>(relaxed = true)
                every { battle.isIdle() } answers { battleIdle }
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
                val tracker = mockk<ServantTracker>(relaxed = true).also {
                    every { it.visionHook } returns object : BattleVisionHook {
                        override val isOnnxRecognitionEnabled: Boolean = false
                    }
                }
                val startQuestScreenLoc = h.transform.toScreen(h.locations.menuStartQuestClick)
                val customGestures = object : GestureService {
                    override fun click(location: Location, times: Int) {
                        h.clicks += location
                        if (location == startQuestScreenLoc) {
                            inPartyConfirm = false
                        }
                    }
                    override fun swipe(start: Location, end: Location) = Unit
                    override fun close() = Unit
                }
                val clicker = RealClicker(customGestures, h.exitManager, h.transform)
                var startClicked = false
                val trackingWaiter = object : Waiter {
                    override fun invoke(duration: Duration, applyMultiplier: Boolean) {
                        totalWaited += duration.inWholeMilliseconds
                        if (!startClicked && totalWaited >= 1_200L) {
                            inPartyConfirm = true
                        }
                        if (startClicked && totalWaited >= 9_000L) {
                            battleIdle = true
                        }
                    }
                }
                val gesturesTracked = object : GestureService {
                    override fun click(location: Location, times: Int) {
                        if (location == startQuestScreenLoc) startClicked = true
                        customGestures.click(location, times)
                    }
                    override fun swipe(start: Location, end: Location) = Unit
                    override fun close() = Unit
                }
                val apiWithClock = FgoAutomataApi(
                    StandardAutomataApi(
                        h.manager,
                        h.highlight,
                        RealClicker(gesturesTracked, h.exitManager, h.transform),
                        h.matcher,
                        h.transform,
                        h.colors,
                        trackingWaiter,
                        h.ocr,
                    ),
                    h.prefs,
                    h.images,
                    h.locations,
                    h.messages,
                )
                val autoBattle = AutoBattle(
                    exitManager = h.exitManager,
                    api = apiWithClock,
                    state = state,
                    battle = battle,
                    support = support,
                    withdraw = mockk(relaxed = true),
                    partySelection = mockk(relaxed = true),
                    screenshotDrops = mockk(relaxed = true),
                    connectionRetry = mockk(relaxed = true),
                    refill = mockk(relaxed = true),
                    matTracker = mockk(relaxed = true),
                    ceDropsTracker = mockk(relaxed = true),
                    servantTracker = tracker,
                )
                autoBattle.modalAndStallHook = object : ModalAndStallHook {
                    override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult {
                        ocrProbeCalls++
                        return BattleFlowProbeResult.None
                    }
                }

                autoBattle.isContinuing = false
                autoBattle.support()

                assertEquals(
                    1,
                    ocrProbeCalls,
                    "1200ms non-black fade + clean SelectedParty + <10s battle load must run at most 1 OCR probe (throttled after poll 1)",
                )
                assertTrue(battleIdle)
            }
        }

        // Case B: Restricted quest exits support() via PartyConfirmClear (sawHookPartyConfirm == true) on poll 1.
        // startQuest() MUST skip the immediate duplicate dismissPartyConfirmModals() probe (1 OCR probe total before clicking Start Quest!).
        run {
            var battleIdle = false
            var ocrProbeCallsBeforeStart = 0
            var startClicked = false

            lateinit var h: Harness
            h = Harness(onMatch = { _, _ -> false })
            h.use {
                val state = BattleState()
                val battle = mockk<Battle>(relaxed = true)
                every { battle.isIdle() } answers { battleIdle }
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
                val tracker = mockk<ServantTracker>(relaxed = true).also {
                    every { it.visionHook } returns object : BattleVisionHook {
                        override val isOnnxRecognitionEnabled: Boolean = false
                    }
                }
                val startQuestScreenLoc = h.transform.toScreen(h.locations.menuStartQuestClick)
                val customGestures = object : GestureService {
                    override fun click(location: Location, times: Int) {
                        h.clicks += location
                        if (location == startQuestScreenLoc) {
                            startClicked = true
                            battleIdle = true
                        }
                    }
                    override fun swipe(start: Location, end: Location) = Unit
                    override fun close() = Unit
                }
                val api = FgoAutomataApi(
                    StandardAutomataApi(
                        h.manager,
                        h.highlight,
                        RealClicker(customGestures, h.exitManager, h.transform),
                        h.matcher,
                        h.transform,
                        h.colors,
                        h.waiter,
                        h.ocr,
                    ),
                    h.prefs,
                    h.images,
                    h.locations,
                    h.messages,
                )
                val autoBattle = AutoBattle(
                    exitManager = h.exitManager,
                    api = api,
                    state = state,
                    battle = battle,
                    support = support,
                    withdraw = mockk(relaxed = true),
                    partySelection = mockk(relaxed = true),
                    screenshotDrops = mockk(relaxed = true),
                    connectionRetry = mockk(relaxed = true),
                    refill = mockk(relaxed = true),
                    matTracker = mockk(relaxed = true),
                    ceDropsTracker = mockk(relaxed = true),
                    servantTracker = tracker,
                )
                autoBattle.modalAndStallHook = object : ModalAndStallHook {
                    override fun probePartyConfirmOrModal(dismissKnownModals: Boolean): BattleFlowProbeResult {
                        if (!startClicked) ocrProbeCallsBeforeStart++
                        return if (!startClicked) BattleFlowProbeResult.PartyConfirmClear else BattleFlowProbeResult.None
                    }
                }

                autoBattle.isContinuing = false
                autoBattle.support()

                assertTrue(startClicked)
                assertEquals(
                    1,
                    ocrProbeCallsBeforeStart,
                    "sawHookPartyConfirm == true must skip duplicate upfront dismissPartyConfirmModals() OCR probe in startQuest()",
                )
            }
        }
    }

    // =========================================================================
    // P1-5: Safe AutoBattle inBattleLoopScreens short-circuiting + between_waves hoist
    // =========================================================================

    @Test
    fun `P1-5 inBattleLoopScreens skips impossible non-battle screens, hoists between_waves safely, keeps settlement screens, and recovers on periodic fallback`() {
        var battleVisible = true
        var scriptAreaBlack = false
        var npRegionBlack = false
        var bondVisible = false
        var menuVisible = false

        lateinit var h: Harness
        h = Harness(
            onMatch = { region, tpl ->
                when {
                    battleVisible && tpl === h.imgCache[Images.BattleScreen] &&
                        h.isRegion(region, h.locations.battle.screenCheckRegion) -> true
                    bondVisible && tpl === h.imgCache[Images.Bond] &&
                        h.isRegion(region, h.locations.resultBondRegion) -> true
                    menuVisible && tpl === h.imgCache[Images.Menu] &&
                        h.isRegion(region, h.locations.menuScreenRegion) -> true
                    else -> false
                }
            },
            onIsBlack = { region ->
                when {
                    h.isRegion(region, h.locations.scriptArea) -> scriptAreaBlack
                    h.isRegion(region, h.locations.npStartedRegion) -> npRegionBlack
                    else -> false
                }
            },
        )
        h.use {
            val state = BattleState()
            val battle = mockk<Battle>(relaxed = true)
            every { battle.isIdle() } answers {
                with(h.api) { h.images[Images.BattleScreen] in h.locations.battle.screenCheckRegion }
            }
            val autoBattle = AutoBattle(
                exitManager = h.exitManager,
                api = h.api,
                state = state,
                battle = battle,
                support = mockk(relaxed = true),
                withdraw = mockk(relaxed = true),
                partySelection = mockk(relaxed = true),
                screenshotDrops = mockk(relaxed = true),
                connectionRetry = mockk(relaxed = true),
                refill = mockk(relaxed = true),
                matTracker = mockk(relaxed = true),
                ceDropsTracker = mockk(relaxed = true),
                servantTracker = mockk<ServantTracker>(relaxed = true).also {
                    every { it.visionHook } returns null
                },
            )

            // 1. Enter battle -> isInBattle becomes true.
            assertTrue(autoBattle.pollScreensOnce())

            // 2. Normal in-battle idle poll: impossible non-battle templates MUST NOT be matched!
            battleVisible = false
            h.matchedImages.clear()
            assertFalse(autoBattle.pollScreensOnce())
            val forbiddenInBattle = setOf(
                Images.Menu.name,
                Images.SupportScreen.name,
                Images.Repeat.name,
                Images.Close.name,
                Images.SupportExtra.name,
                Images.Bond10Reward.name,
                Images.CEDetails.name,
                Images.RankUp.name,
            )
            assertTrue(
                h.matchedImages.none { it in forbiddenInBattle },
                "In-battle poll must skip non-battle templates; matched=${h.matchedImages}",
            )
            // Settlement & withdraw & death checks ARE still checked!
            assertTrue(Images.Bond.name in h.matchedImages)
            assertTrue(Images.Result.name in h.matchedImages)
            assertTrue(Images.MatRewards.name in h.matchedImages)
            assertTrue(Images.QuestReward.name in h.matchedImages)
            assertTrue(Images.ServantExist.name in h.matchedImages)

            // 3. Full-black wave transition short-circuits BEFORE settlement & ServantExist!
            h.matchedImages.clear()
            h.clicks.clear()
            scriptAreaBlack = true
            assertTrue(autoBattle.pollScreensOnce(), "Full-black wave transition must match between_waves")
            assertEquals(1, h.clicks.size)
            assertFalse(Images.Bond.name in h.matchedImages, "Full-black between_waves must skip Bond matchTemplate")
            assertFalse(Images.Result.name in h.matchedImages, "Full-black between_waves must skip Result matchTemplate")
            assertFalse(Images.ServantExist.name in h.matchedImages, "Full-black between_waves must skip 3x ServantExist")
            scriptAreaBlack = false

            // 4. Center npStartedRegion black (non-black scriptArea) skips 3x ServantExist death_animation,
            //    while still allowing Bond settlement to win when Bond is visible!
            h.matchedImages.clear()
            npRegionBlack = true
            assertTrue(autoBattle.pollScreensOnce(), "npStartedRegion.isBlack() must match between_waves")
            assertFalse(Images.ServantExist.name in h.matchedImages, "Hoisted between_waves must run BEFORE 3x ServantExist")

            bondVisible = true
            h.matchedImages.clear()
            assertTrue(autoBattle.pollScreensOnce(), "Bond screen must still beat npStartedRegion.isBlack()")
            assertTrue(Images.Bond.name in h.matchedImages)
            bondVisible = false
            npRegionBlack = false

            // 5. Re-enter battle, simulate user manually exiting to Menu -> periodic fallback poll (10th idle poll) recovers!
            battleVisible = true
            assertTrue(autoBattle.pollScreensOnce())
            battleVisible = false
            menuVisible = true
            var recoveredOnPoll = -1
            for (poll in 1..AutoBattle.NON_BATTLE_IN_BATTLE_FALLBACK_POLLS + 1) {
                if (autoBattle.pollScreensOnce()) {
                    recoveredOnPoll = poll
                    break
                }
            }
            assertEquals(
                AutoBattle.NON_BATTLE_IN_BATTLE_FALLBACK_POLLS + 1,
                recoveredOnPoll,
                "Manual battle exit to Menu must still recover on the periodic fallback poll",
            )
        }
    }
}
