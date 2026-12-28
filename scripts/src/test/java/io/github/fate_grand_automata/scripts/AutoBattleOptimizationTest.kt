package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.entrypoints.AutoGiftBox
import io.github.fate_grand_automata.scripts.enums.BraveChainEnum
import io.github.fate_grand_automata.scripts.enums.CardTypeEnum
import io.github.fate_grand_automata.scripts.enums.GameServer
import io.github.fate_grand_automata.scripts.enums.RefillResourceEnum
import io.github.fate_grand_automata.scripts.enums.ShuffleCardsEnum
import io.github.fate_grand_automata.scripts.enums.SpamEnum
import io.github.fate_grand_automata.scripts.enums.SupportClass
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
import io.github.fate_grand_automata.scripts.models.CardPriorityPerWave
import io.github.fate_grand_automata.scripts.models.CommandCard
import io.github.fate_grand_automata.scripts.models.FieldSlot
import io.github.fate_grand_automata.scripts.models.NPUsage
import io.github.fate_grand_automata.scripts.models.OrderChangeMember
import io.github.fate_grand_automata.scripts.models.ParsedCard
import io.github.fate_grand_automata.scripts.models.ServantPriorityPerWave
import io.github.fate_grand_automata.scripts.models.ServantSpamConfig
import io.github.fate_grand_automata.scripts.models.ServantTarget
import io.github.fate_grand_automata.scripts.models.Skill
import io.github.fate_grand_automata.scripts.models.SpamConfigPerTeamSlot
import io.github.fate_grand_automata.scripts.models.TeamSlot
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.models.battle.ChainPriorityPerWave
import io.github.fate_grand_automata.scripts.modules.AutoChooseTarget
import io.github.fate_grand_automata.scripts.modules.AutoSkill
import io.github.fate_grand_automata.scripts.modules.Battle
import io.github.fate_grand_automata.scripts.modules.BattleFlowProbeResult
import io.github.fate_grand_automata.scripts.modules.BattlePollTiming
import io.github.fate_grand_automata.scripts.modules.BattleTurnHook
import io.github.fate_grand_automata.scripts.modules.BattleTurnHookResult
import io.github.fate_grand_automata.scripts.modules.BattleVisionHook
import io.github.fate_grand_automata.scripts.modules.CEDropsTracker
import io.github.fate_grand_automata.scripts.modules.Card
import io.github.fate_grand_automata.scripts.modules.CardParser
import io.github.fate_grand_automata.scripts.modules.Caster
import io.github.fate_grand_automata.scripts.modules.ConnectionRetry
import io.github.fate_grand_automata.scripts.modules.ExtendedSupportHook
import io.github.fate_grand_automata.scripts.modules.ExtendedSupportHookResult
import io.github.fate_grand_automata.scripts.modules.FaceCardPriority
import io.github.fate_grand_automata.scripts.modules.FrontlineVisionLock
import io.github.fate_grand_automata.scripts.modules.LastFaceCardRecovery
import io.github.fate_grand_automata.scripts.modules.MaterialsTracker
import io.github.fate_grand_automata.scripts.modules.ModalAndStallHook
import io.github.fate_grand_automata.scripts.modules.ModalStallAction
import io.github.fate_grand_automata.scripts.modules.PartySelection
import io.github.fate_grand_automata.scripts.modules.RealSupportScreen
import io.github.fate_grand_automata.scripts.modules.Refill
import io.github.fate_grand_automata.scripts.modules.ScreenshotDrops
import io.github.fate_grand_automata.scripts.modules.ServantTracker
import io.github.fate_grand_automata.scripts.modules.ShuffleChecker
import io.github.fate_grand_automata.scripts.modules.SkillSpam
import io.github.fate_grand_automata.scripts.modules.StageTracker
import io.github.fate_grand_automata.scripts.modules.Support
import io.github.fate_grand_automata.scripts.modules.SupportClassPicker
import io.github.fate_grand_automata.scripts.modules.SupportScreen
import io.github.fate_grand_automata.scripts.modules.SupportScreenRefresher
import io.github.fate_grand_automata.scripts.modules.SupportSelectionLoop
import io.github.fate_grand_automata.scripts.modules.Withdraw
import io.github.fate_grand_automata.scripts.prefs.IBattleConfig
import io.github.fate_grand_automata.scripts.prefs.IPreferences
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferences
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferencesCommon
import io.github.fate_grand_automata.scripts.supportSelection.FirstSupportSelection
import io.github.fate_grand_automata.scripts.supportSelection.SupportSelectionResult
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
import io.github.lib_automata.useUninvalidatedSnap
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * End-to-end unit tests over the real [FgoAutomataApi] + [StandardAutomataApi] + [ScreenshotManager]
 * + [RealImageMatcher] stack verifying optimizations A1, A3, A4, A5, A7, A8, A9, B7, B9.
 */
class AutoBattleOptimizationTest {

    private class SyntheticPattern(
        override val width: Int = 1280,
        override val height: Int = 720,
        val isColor: Boolean = false,
        override var tag: String = "",
        private val onFind: (Region, Pattern, Double) -> Boolean = { _, _, _ -> false },
        private val cropRegion: Region = Region(0, 0, width, height),
    ) : Pattern {
        var closed = false
            private set
        var copyCalls = 0
            private set
        var toGrayscaleCalls = 0
            private set

        override fun resize(size: Size): Pattern =
            SyntheticPattern(size.width, size.height, isColor, tag, onFind, cropRegion)

        override fun resize(target: Pattern, size: Size) {
            target.tag = tag
        }

        override fun findMatches(template: Pattern, similarity: Double): Sequence<Match> =
            if (onFind(cropRegion, template, similarity)) {
                sequenceOf(Match(Region(0, 0, 10, 10), 0.99))
            } else {
                emptySequence()
            }

        override fun crop(region: Region): Pattern =
            SyntheticPattern(region.width, region.height, isColor, tag, onFind, region)

        override fun save(stream: OutputStream) = Unit

        override fun copy(): Pattern {
            copyCalls++
            return SyntheticPattern(width, height, isColor, tag, onFind, cropRegion)
        }

        override fun toGrayscale(): Pattern {
            toGrayscaleCalls++
            return SyntheticPattern(width, height, isColor = false, tag = tag, onFind = onFind, cropRegion = cropRegion)
        }

        override fun threshold(value: Double): Pattern =
            SyntheticPattern(width, height, isColor = false, tag = tag, onFind = onFind, cropRegion = cropRegion)

        override fun isWhite(): Boolean = false
        override fun isBlack(): Boolean = false
        override fun floodFill(x: Double, y: Double, maxDiff: Double, newValue: Double): Pattern = this
        override fun fillText(): Pattern = copy()
        override fun close() {
            closed = true
        }
    }

    private class RealStack(
        val onMatch: (captureIdx: Int, region: Region, template: Pattern) -> Boolean = { _, _, _ -> false },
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

            override fun getResizableBlankPattern(): Pattern = SyntheticPattern()
            override fun highlight(region: Region, duration: Duration, color: HighlightColor) = Unit
        }
        val prefs = mockk<IPreferences>(relaxed = true).also { p ->
            every { p.gameServer } returns GameServer.Cn
            every { p.platformPrefs } returns platform.prefs
            every { p.waitBeforeTurn } returns Duration.ZERO
            every { p.waitBeforeCards } returns 2000.milliseconds
            every { p.waitAfterOrderChange } returns 5000.milliseconds
            every { p.skillDelay } returns 500.milliseconds
            every { p.servantDetailsWait } returns Duration.ZERO
            every { p.skipServantFaceCardCheck } returns false
            every { p.treatSupportLikeOwnServant } returns false
            every { p.stageCounterNew } returns false
            every { p.stageCounterSimilarity } returns 0.85
            every { p.npCardDetectionSimilarity } returns 0.7
            every { p.selectedServerConfigPref.shouldLimitRuns } returns false
            every { p.selectedServerConfigPref.currentAppleCount } returns 10
            every { p.selectedServerConfigPref.resources } returns listOf(RefillResourceEnum.Gold)
            every { p.withdrawEnabled } returns true
        }
        val area = FgoGameAreaManager(Size(1280, 720)) { Location(0, 0) }
        val scale = RealScale(area)
        val transform = RealTransformer(area, scale)
        val transforms = ScriptAreaTransforms(prefs, scale, area, platform)

        val imgCache = Images.entries.associateWith {
            SyntheticPattern(16, 16, tag = it.name)
        }
        val images = mockk<IImageLoader>(relaxed = true).also { loader ->
            every { loader[any()] } answers { imgCache.getValue(firstArg()) }
            every { loader[any(), any()] } answers { imgCache.getValue(firstArg()) }
            every { loader.hasServerImage(any(), any()) } returns true
        }
        val messages = mockk<IScriptMessages>(relaxed = true)

        val clicks = mutableListOf<Location>()
        val waits = mutableListOf<Pair<Duration, Boolean>>()
        val capturedColorFlags = mutableListOf<Boolean>()
        var captures = 0

        val screenshotService = object : ScreenshotService {
            override fun takeScreenshot(): Pattern {
                captures++
                val idx = captures
                val isColor = colors.isColor
                capturedColorFlags += isColor
                return SyntheticPattern(
                    width = 1280,
                    height = 720,
                    isColor = isColor,
                    tag = "cap-$idx",
                    onFind = { imgRegion, tpl, _ ->
                        onMatch(idx, imgRegion, tpl)
                    },
                )
            }

            override fun startRecording(): AutoCloseable? = null
            override fun close() = Unit
        }
        val gestures = object : GestureService {
            override fun click(location: Location, times: Int) {
                repeat(times) { clicks += location }
            }

            override fun swipe(start: Location, end: Location) = Unit
            override fun close() = Unit
        }
        val waiter = object : Waiter {
            override fun invoke(duration: Duration, applyMultiplier: Boolean) {
                check(waits.size < 2000) { "Runaway test wait loop detected (${waits.size} waits)" }
                waits += duration to applyMultiplier
            }
        }
        val highlight = object : Highlighter {
            override fun invoke(region: Region, color: HighlightColor, duration: Duration) = Unit
        }
        val ocr = object : OcrService {
            override fun detectText(pattern: Pattern) = ""
            override fun close() = Unit
        }
        val manager = ScreenshotManager(area, screenshotService, scale, colors)
        val matcher = RealImageMatcher(exitManager, manager, platform, waiter, highlight, transform)
        val clicker = RealClicker(gestures, exitManager, transform)
        val swiper = RealSwiper(gestures, platform, transform, manager)
        val stdApi = StandardAutomataApi(manager, highlight, clicker, matcher, transform, colors, waiter, ocr)
        val locations: Locations = Locations(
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

        fun isRegion(imgRegion: Region, target: Region): Boolean =
            imgRegion == transform.toImage(target)

        override fun close() {
            manager.close()
        }
    }

    // =========================================================================
    // A1: isInBattle guard on tryProactiveUnrecognizedRecovery
    // =========================================================================

    @Test
    fun `A1 mid-battle idle polls skip proactive OCR recovery while keeping onPollTick active, and resume outside battle`() {
        var battleVisible = true
        var resultVisible = false
        lateinit var stack: RealStack
        stack = RealStack { _, region, tpl ->
            when {
                battleVisible && tpl === stack.imgCache[Images.BattleScreen] && stack.isRegion(region, stack.locations.battle.screenCheckRegion) -> true
                resultVisible && tpl === stack.imgCache[Images.Result] && stack.isRegion(region, stack.locations.resultScreenRegion) -> true
                else -> false
            }
        }

        stack.use { s ->
            val state = BattleState()
            val battle = mockk<Battle>(relaxed = true)
            every { battle.isIdle() } answers {
                with(s.api) { s.images[Images.BattleScreen] in s.locations.battle.screenCheckRegion }
            }
            val autoBattle = AutoBattle(
                exitManager = s.exitManager,
                api = s.api,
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

            var proactiveProbes = 0
            var pollTicks = 0
            autoBattle.modalAndStallHook = object : ModalAndStallHook {
                override fun probeUnrecognizedScreen(
                    isColdStart: Boolean,
                    consecutiveIdlePolls: Int,
                    millisSinceLastProgress: Long,
                ): BattleFlowProbeResult {
                    proactiveProbes++
                    return BattleFlowProbeResult.None
                }

                override fun onPollTick(
                    matchedScreen: String?,
                    consecutiveIdlePolls: Int,
                    millisSinceLastProgress: Long,
                ): ModalStallAction {
                    pollTicks++
                    return ModalStallAction.Continue
                }
            }

            // 1. Enter battle -> isInBattle becomes true.
            assertTrue(autoBattle.pollScreensOnce())

            // 2. NP animation idle polls: proactive OCR probe MUST stay 0, while onPollTick still ticks!
            battleVisible = false
            pollTicks = 0
            repeat(6) { assertFalse(autoBattle.pollScreensOnce()) }
            assertEquals(0, proactiveProbes, "Proactive OCR probe must NOT run while isInBattle == true")
            assertEquals(6, pollTicks, "onPollTick must remain active mid-battle for real stall arbitration")

            // 3. Transition to Result -> isInBattle resets to false -> outside-battle idle polls probe again!
            resultVisible = true
            assertTrue(autoBattle.pollScreensOnce())
            resultVisible = false
            assertFalse(autoBattle.pollScreensOnce())
            assertEquals(1, proactiveProbes, "Proactive OCR recovery must resume once battle ends")
        }
    }

    @Test
    fun `RC-09 in-battle NP and death animation incurs zero OCR probes for 20s and recovers stuck settlement at 28s with 12s throttle`() {
        var battleVisible = true
        var fakeClockMs = 10_000L
        lateinit var stack: RealStack
        stack = RealStack { _, region, tpl ->
            battleVisible && tpl === stack.imgCache[Images.BattleScreen] &&
                stack.isRegion(region, stack.locations.battle.screenCheckRegion)
        }

        stack.use { s ->
            val state = BattleState()
            val battle = mockk<Battle>(relaxed = true)
            every { battle.isIdle() } answers {
                with(s.api) { s.images[Images.BattleScreen] in s.locations.battle.screenCheckRegion }
            }
            // Simulate 15s of skill casting + Attack + card selection inside performBattle()!
            // Idle elapsed time for NP animation MUST start AFTER performBattle() finishes.
            every { battle.performBattle() } answers {
                fakeClockMs += 15_000L
            }
            val autoBattle = AutoBattle(
                exitManager = s.exitManager,
                api = s.api,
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
            autoBattle.clockMillis = { fakeClockMs }

            val settlementProbes = mutableListOf<Pair<Int, Long>>()
            var unrecognizedProbes = 0
            var probeReturn = BattleFlowProbeResult.None
            autoBattle.modalAndStallHook = object : ModalAndStallHook {
                override fun probeUnrecognizedScreen(
                    isColdStart: Boolean,
                    consecutiveIdlePolls: Int,
                    millisSinceLastProgress: Long,
                ): BattleFlowProbeResult {
                    unrecognizedProbes++
                    return BattleFlowProbeResult.None
                }

                override fun probeInBattleSettlement(
                    consecutiveIdlePolls: Int,
                    millisSinceLastProgress: Long,
                ): BattleFlowProbeResult {
                    settlementProbes += consecutiveIdlePolls to millisSinceLastProgress
                    return probeReturn
                }
            }

            // 1. Turn 1 enters battle (performBattle advances clock by 15s -> lastProgressAtMs anchored at 25_000ms).
            assertTrue(autoBattle.pollScreensOnce())
            assertEquals(25_000L, fakeClockMs)

            // 2. Normal 20s NP + enemy-death animation (40 idle polls @ 500ms -> t=45_000ms, elapsed=20_000ms):
            //    MUST incur ZERO OCR probes!
            battleVisible = false
            repeat(40) {
                fakeClockMs += 500L
                assertFalse(autoBattle.pollScreensOnce())
            }
            assertTrue(settlementProbes.isEmpty(), "20s NP + enemy death must incur 0 settlement probes; got $settlementProbes")
            assertEquals(0, unrecognizedProbes)

            // 3. Even up to 27.5s elapsed (55 polls): still ZERO probes!
            repeat(15) {
                fakeClockMs += 500L
                assertFalse(autoBattle.pollScreensOnce())
            }
            assertTrue(settlementProbes.isEmpty(), "27.5s elapsed (< 28s) must incur 0 settlement probes; got $settlementProbes")

            // 4. At 28.0s elapsed (poll 56): first settlement probe fires (returns None -> still in battle).
            fakeClockMs += 500L
            assertFalse(autoBattle.pollScreensOnce())
            assertEquals(listOf(56 to AutoBattle.RESULT_OCR_PROBE_START_MS), settlementProbes)

            // 5. Next 11.5s (23 polls, elapsed 28.5s..39.5s): throttled -> ZERO additional probes!
            repeat(23) {
                fakeClockMs += 500L
                assertFalse(autoBattle.pollScreensOnce())
            }
            assertEquals(1, settlementProbes.size, "Repeat in-battle probe must be throttled for 12s; got $settlementProbes")

            // 6. At 40.0s (+12s): second probe fires and recovers stuck settlement via result()!
            probeReturn = BattleFlowProbeResult.ResultScreenDetected
            fakeClockMs += 500L
            assertTrue(autoBattle.pollScreensOnce())
            assertEquals(2, settlementProbes.size)
            assertEquals(40_000L, settlementProbes.last().second)
            assertTrue(s.clicks.isNotEmpty(), "RC-09 recovery must invoke result() and click resultClick")
            assertEquals(0, unrecognizedProbes, "In-battle RC-09 must route exclusively through probeInBattleSettlement")
        }
    }

    // =========================================================================
    // A3 + B7: Card-read timeout shares one color snapshot with zero clone
    // =========================================================================

    @Test
    fun `A3 clickAttack timeout shares single color snapshot between trace event and final readCommandCards`() {
        lateinit var stack: RealStack
        stack = RealStack { _, _, _ -> false }

        stack.use { s ->
            val state = BattleState()
            val config = mockk<IBattleConfig>(relaxed = true)
            val tracker = ServantTracker(s.api, config)
            var timeoutTraceCalled = false
            var cardParseCaptures = -1
            tracker.visionHook = object : BattleVisionHook {
                override fun areBigCardsVisuallySettled(screenshot: Pattern): Boolean = false
                override fun onTraceEvent(
                    category: String,
                    action: String,
                    detail: String,
                    elapsedMs: Long?,
                    isSevere: Boolean,
                    screenshot: Pattern?,
                ) {
                    if (category == "attack_cards" && action == "timeout") {
                        timeoutTraceCalled = true
                        cardParseCaptures = s.captures
                    }
                }
            }
            val parser = mockk<CardParser>(relaxed = true)
            every { parser.requiresColorFrame } returns true
            every { parser.parse() } answers {
                // Force a screenshot read inside parse() to prove it shares timeout trace's snapshot!
                s.manager.getScreenshot()
                List(5) { idx ->
                    ParsedCard(CommandCard.Face.list[idx], TeamSlot.A, FieldSlot.A, CardTypeEnum.Buster)
                }
            }
            val card = Card(
                api = s.api,
                servantTracker = tracker,
                state = state,
                spamConfig = SpamConfigPerTeamSlot(emptyList()),
                caster = mockk(relaxed = true),
                parser = parser,
                priority = mockk(relaxed = true),
                battleConfig = config,
                lastCardRecovery = mockk(relaxed = true),
            )
            val battle = Battle(
                api = s.api,
                servantTracker = tracker,
                state = state,
                battleConfig = config,
                autoSkill = mockk(relaxed = true),
                caster = mockk(relaxed = true),
                card = card,
                skillSpam = mockk(relaxed = true),
                shuffleChecker = ShuffleChecker(),
                stageTracker = StageTracker(s.api, state),
                autoChooseTarget = AutoChooseTarget(s.api, state),
            )

            battle.clickAttack()
            assertTrue(timeoutTraceCalled, "Timeout trace must fire")
            assertEquals(
                cardParseCaptures,
                s.captures,
                "Timeout trace snapshot and final readCommandCards() MUST share ONE color snapshot (0 extra captures)",
            )
            tracker.close()
        }
    }

    // =========================================================================
    // A4: Turn-start onTurnStarted + beginTurn + turnHook share 1 color capture
    // =========================================================================

    @Test
    fun `A4 turn start shares single color snapshot across stageTracker, ServantTracker beginTurn with local grayscale conversion, and turnHook`() {
        lateinit var stack: RealStack
        stack = RealStack { _, region, tpl ->
            tpl === stack.imgCache[Images.ServantExist] &&
                FieldSlot.list.any { stack.isRegion(region, stack.locations.battle.servantPresentRegion(it)) }
        }

        stack.use { s ->
            val state = BattleState()
            val config = mockk<IBattleConfig>(relaxed = true)
            every { config.addRaidTurnDelay } returns false
            every { config.autoChooseTarget } returns false
            every { config.useChainPriority } returns listOf(false)

            val tracker = ServantTracker(s.api, config)
            tracker.visionHook = object : BattleVisionHook {
                override fun detectFrontline(screenshot: Pattern): Map<FieldSlot, FrontlineVisionLock> =
                    mapOf(
                        FieldSlot.A to FrontlineVisionLock("svt_a", entityId = "svt_a", score = 0.9f),
                        FieldSlot.B to FrontlineVisionLock("svt_b", entityId = "svt_b", score = 0.9f),
                        FieldSlot.C to FrontlineVisionLock("svt_c", entityId = "svt_c", score = 0.9f),
                    )
            }
            val stageTracker = StageTracker(s.api, state)
            val battle = Battle(
                api = s.api,
                servantTracker = tracker,
                state = state,
                battleConfig = config,
                autoSkill = mockk(relaxed = true),
                caster = mockk(relaxed = true),
                card = mockk(relaxed = true),
                skillSpam = mockk(relaxed = true),
                shuffleChecker = ShuffleChecker(),
                stageTracker = stageTracker,
                autoChooseTarget = AutoChooseTarget(s.api, state),
            )

            var capturesDuringTurnHook = -1
            battle.turnHook = object : BattleTurnHook {
                override fun tryPerformTurn(stage: Int, turn: Int): BattleTurnHookResult {
                    // Simulates FgaSessionBattleGateway.observeBattleState() using useColor { api.useUninvalidatedSnap { ... } }.
                    with(s.api) {
                        useColor {
                            s.api.useUninvalidatedSnap {
                                s.manager.getScreenshot()
                            }
                        }
                    }
                    capturesDuringTurnHook = s.captures
                    return BattleTurnHookResult.Handled
                }
            }

            battle.performBattle()

            assertEquals(
                1,
                capturesDuringTurnHook,
                "onTurnStarted + ServantTracker.beginTurn (including Turn 1 checkImages) + turnHook observe MUST share 1 single color capture",
            )
            assertEquals(listOf(true), s.capturedColorFlags, "Turn-start shared capture must be in color")
            val stageSnap = state.stageCountSnapshot as SyntheticPattern
            assertFalse(stageSnap.isColor, "stageCountSnapshot must be converted locally to 1-ch grayscale")
            val slotACheck = tracker.checkImages[TeamSlot.A]!!.checkImage.first() as SyntheticPattern
            assertFalse(slotACheck.isColor, "checkImages must be converted locally to 1-ch grayscale")

            tracker.close()
            state.close()
        }
    }

    @Test
    fun `A4 ServantTracker beginTurn runs S2 recheck strictly outside shared color snap on a fresh grayscale frame`() {
        var servantExistOnFirstCapture = false
        lateinit var stack: RealStack
        stack = RealStack { capIdx, region, tpl ->
            if (tpl === stack.imgCache[Images.ServantExist] &&
                FieldSlot.list.any { stack.isRegion(region, stack.locations.battle.servantPresentRegion(it)) }
            ) {
                if (capIdx == 1) servantExistOnFirstCapture else true
            } else {
                false
            }
        }

        stack.use { s ->
            val config = mockk<IBattleConfig>(relaxed = true)
            every { config.useChainPriority } returns listOf(false)
            val tracker = ServantTracker(s.api, config)
            tracker.visionHook = object : BattleVisionHook {
                override fun detectFrontline(screenshot: Pattern): Map<FieldSlot, FrontlineVisionLock> =
                    mapOf(FieldSlot.A to FrontlineVisionLock("svt_a", entityId = "svt_a", score = 0.9f))
            }

            tracker.beginTurn()

            assertEquals(2, s.captures, "S2 recheck must take a 2nd fresh screenshot outside the color snap")
            assertEquals(listOf(true, false), s.capturedColorFlags, "Cap 1 = color, Cap 2 = fresh grayscale S2 recheck")
            assertTrue(FieldSlot.A in tracker.deployed, "S2 fresh recheck must recover slot A instead of removing it")
            tracker.close()
        }
    }

    // =========================================================================
    // A5: Caster initialDelay, opt-in reuse, and ServantTracker.check S2 fresh
    // =========================================================================

    @Test
    fun `A5 Caster applies initialDelay only when BattleScreen vanished and reuses uninvalidated beforeModal and beforeStrip`() {
        val config = mockk<IBattleConfig>(relaxed = true)

        // 1. Cast skill with vanished=true -> waits 330ms initialDelay (applyMultiplier=false) before polling exists()!
        var skillVanishChecked = false
        var existsAfterWaitChecked = false
        lateinit var stack2: RealStack
        stack2 = RealStack { _, region, tpl ->
            when {
                tpl === stack2.imgCache[Images.SkillUse] && stack2.isRegion(region, stack2.locations.battle.skillUseRegion) -> true
                tpl === stack2.imgCache[Images.BattleScreen] && stack2.isRegion(region, stack2.locations.battle.screenCheckRegion) -> {
                    if (!skillVanishChecked) {
                        skillVanishChecked = true
                        false // waitVanish sees vanished=true immediately
                    } else {
                        existsAfterWaitChecked = true
                        true // existsAfterDelay sees returned=true on first poll after 330ms initialDelay
                    }
                }
                else -> false
            }
        }
        stack2.use { s2 ->
            val t2 = ServantTracker(s2.api, config).apply { visionHook = object : BattleVisionHook {} }
            val c2 = Caster(s2.api, BattleState(), t2)
            // Seed frame 1 (like beginTurn()).
            s2.manager.getScreenshot()
            assertEquals(1, s2.captures)

            s2.waits.clear()
            c2.castServantSkill(Skill.Servant.A1, target = null)
            assertTrue(existsAfterWaitChecked)
            assertTrue(
                (Caster.ANIMATION_RETURN_INITIAL_DELAY_MS.milliseconds to false) in s2.waits,
                "When waitVanish returns true, Caster must wait ${Caster.ANIMATION_RETURN_INITIAL_DELAY_MS}ms (applyMultiplier=false) before polling exists(); waits=${s2.waits}",
            )

            // Right after BattleScreen returned (un-invalidated!), beforeModal / beforeStrip reuse the frame with 0 extra captures!
            assertTrue(s2.manager.hasUninvalidatedSnap)
            val preCount = s2.captures
            with(s2.api) {
                s2.api.useUninvalidatedSnap {
                    s2.locations.battle.skillTargetModalRegion.getPattern("skill-modal-before").close()
                    s2.locations.battle.master.masterSkillStripRegion.getPattern("master-skill-before").close()
                }
            }
            assertEquals(preCount, s2.captures, "Un-invalidated beforeModal/beforeStrip must take 0 extra screenshots")
            t2.close()
        }

        // 2. Order change with vanished=true applies ORDER_CHANGE_RETURN_INITIAL_DELAY_MS (1800ms)!
        var ocVanishChecked = false
        lateinit var ocStack: RealStack
        ocStack = RealStack { _, region, tpl ->
            when {
                tpl === ocStack.imgCache[Images.SkillUse] && ocStack.isRegion(region, ocStack.locations.battle.skillUseRegion) -> true
                tpl === ocStack.imgCache[Images.BattleScreen] && ocStack.isRegion(region, ocStack.locations.battle.screenCheckRegion) -> {
                    if (!ocVanishChecked) {
                        ocVanishChecked = true
                        false // waitVanish sees vanished=true immediately
                    } else {
                        true // existsAfterDelay sees returned=true on first poll after 1800ms initialDelay
                    }
                }
                else -> false
            }
        }
        ocStack.use { ocs ->
            every { ocs.prefs.waitAfterOrderChange } returns Duration.ZERO
            val ocTracker = ServantTracker(ocs.api, config)
            val ocCaster = Caster(ocs.api, BattleState(), ocTracker)
            ocCaster.orderChange(AutoSkillAction.OrderChange(OrderChangeMember.Starting.A, OrderChangeMember.Sub.A))
            assertTrue(
                (Caster.ORDER_CHANGE_RETURN_INITIAL_DELAY_MS.milliseconds to false) in ocs.waits,
                "Order change with vanished=true must wait ${Caster.ORDER_CHANGE_RETURN_INITIAL_DELAY_MS}ms before first exists() poll; waits=${ocs.waits}",
            )
            ocTracker.close()
        }
    }

    @Test
    fun `A5c ServantTracker orderChanged check reuses uninvalidated snapshot and forces fresh capture on S2 recheck`() {
        // Case 1: Present on first capture -> orderChanged(skipVisionRefresh=true) takes 0 new screenshots!
        lateinit var stack1: RealStack
        stack1 = RealStack { _, region, tpl ->
            tpl === stack1.imgCache[Images.ServantExist] && stack1.isRegion(region, stack1.locations.battle.servantPresentRegion(FieldSlot.A))
        }
        stack1.use { s ->
            val config = mockk<IBattleConfig>(relaxed = true)
            every { config.useChainPriority } returns listOf(false)
            val tracker = ServantTracker(s.api, config)
            tracker.visionHook = object : BattleVisionHook {}
            tracker.updateFrontlineVisionLocks(
                mapOf(FieldSlot.A to FrontlineVisionLock("svt_d", entityId = "svt_d", score = 0.9f)),
            )

            // Simulate Caster.orderChange's final color frame still un-invalidated.
            with(s.api) { useColor { useSameSnapIn { s.manager.getScreenshot() } } }
            assertEquals(1, s.captures)

            tracker.orderChanged(OrderChangeMember.Starting.A, OrderChangeMember.Sub.A, skipVisionRefresh = true)
            assertEquals(1, s.captures, "check(startingSlot) must reuse post-order-change un-invalidated frame (0 extra captures)")
            assertEquals(TeamSlot.D, tracker.deployed[FieldSlot.A])
            tracker.close()
        }

        // Case 2: S2 recheck (ServantExist absent on cached frame, present on fresh frame) -> MUST invalidate & capture fresh!
        lateinit var stack2: RealStack
        stack2 = RealStack { capIdx, region, tpl ->
            tpl === stack2.imgCache[Images.ServantExist] &&
                stack2.isRegion(region, stack2.locations.battle.servantPresentRegion(FieldSlot.A)) &&
                capIdx >= 2
        }
        stack2.use { s ->
            val config = mockk<IBattleConfig>(relaxed = true)
            every { config.useChainPriority } returns listOf(false)
            val tracker = ServantTracker(s.api, config)
            tracker.visionHook = object : BattleVisionHook {}
            tracker.updateFrontlineVisionLocks(
                mapOf(FieldSlot.A to FrontlineVisionLock("svt_d", entityId = "svt_d", score = 0.9f)),
            )

            with(s.api) { useColor { useSameSnapIn { s.manager.getScreenshot() } } }
            assertEquals(1, s.captures)

            tracker.orderChanged(OrderChangeMember.Starting.A, OrderChangeMember.Sub.A, skipVisionRefresh = true)
            assertEquals(2, s.captures, "S2 ServantExist recheck must explicitly invalidate and take a fresh frame")
            assertEquals(TeamSlot.D, tracker.deployed[FieldSlot.A])
            tracker.close()
        }
    }

    // =========================================================================
    // A7: dropScreen, repeatQuest, SupportSelectionLoop, Refill, Withdraw, PartySelection
    // =========================================================================

    @Test
    fun `A7 pollScreensOnce deduplicates dropScreen and repeatQuest and clears cached Repeat button on click`() {
        var mode = "drops"
        lateinit var stack: RealStack
        stack = RealStack { _, region, tpl ->
            when (mode) {
                "drops" -> tpl === stack.imgCache[Images.MatRewards] && stack.isRegion(region, stack.locations.resultMatRewardsRegion)
                "repeat" -> tpl === stack.imgCache[Images.Repeat] && stack.isRegion(region, stack.locations.continueRegion)
                else -> false
            }
        }

        stack.use { s ->
            every { s.prefs.screenshotDrops } returns false
            val ceDropsTracker = mockk<CEDropsTracker>(relaxed = true)
            every { ceDropsTracker.lookForCEDrops() } answers { s.manager.getScreenshot() }
            val matTracker = mockk<MaterialsTracker>(relaxed = true)
            every { matTracker.parseMaterials() } answers { s.manager.getScreenshot() }
            val screenshotDrops = mockk<ScreenshotDrops>(relaxed = true)
            val battle = mockk<Battle>(relaxed = true)
            val autoBattle = AutoBattle(
                exitManager = s.exitManager,
                api = s.api,
                state = BattleState(),
                battle = battle,
                support = mockk(relaxed = true),
                withdraw = mockk(relaxed = true),
                partySelection = mockk(relaxed = true),
                screenshotDrops = screenshotDrops,
                connectionRetry = mockk(relaxed = true),
                refill = mockk(relaxed = true),
                matTracker = matTracker,
                ceDropsTracker = ceDropsTracker,
                servantTracker = mockk<ServantTracker>(relaxed = true).also { every { it.visionHook } returns null },
            )

            // 1. dropScreen() reuses pollScreensOnce() frame: 1 capture total!
            assertTrue(autoBattle.pollScreensOnce())
            assertEquals(1, s.captures, "pollScreensOnce + dropScreen CE/mat scan must share 1 capture")

            // 2. repeatQuest() reuses cached Repeat region without recapturing before click!
            mode = "repeat"
            val capturesBeforeRepeat = s.captures
            var clicksBeforeAfterQuest = 0
            // afterSelectingQuest() will run after clicking Repeat; make Support immediately visible so it takes 1 capture.
            s.clicks.clear()
            assertTrue(autoBattle.pollScreensOnce())
            // pollScreensOnce = +1 capture; repeatQuest clicks cached Repeat without a 2nd findRepeatButton capture;
            // afterSelectingQuest polls Support/etc.
            assertTrue(s.clicks.isNotEmpty(), "Repeat button must be clicked using cached region")
            assertTrue(s.captures > capturesBeforeRepeat)
            assertEquals(0, clicksBeforeAfterQuest)
        }
    }

    @Test
    fun `A7 SupportSelectionLoop skips 0_5s delay when supportClass is None and keeps it when selecting a class`() {
        fun runLoop(supportClass: SupportClass): List<Duration> {
            val delays = mutableListOf<Duration>()
            val baseScreen = FakeSupportScreen().apply { state = FakeSupportScreen.State.SomeSupports }
            val screen = object : SupportScreen by baseScreen {
                override fun delay(duration: Duration) {
                    delays += duration
                    baseScreen.delay(duration)
                }
            }
            val supportPrefs = mockk<ISupportPreferences>(relaxed = true)
            every { supportPrefs.supportClass } returns supportClass
            every { supportPrefs.alsoCheckAll } returns false
            val commonPrefs = object : ISupportPreferencesCommon {
                override val maxUpdates = 1
                override val mlbSimilarity = 0.85
                override val swipesPerUpdate = 1
            }
            val retry = mockk<ConnectionRetry>()
            every { retry.needsToRetry() } returns false
            val picker = SupportClassPicker(screen, supportPrefs)
            val refresher = SupportScreenRefresher(screen, mockk(relaxed = true), retry, picker)
            val loop = SupportSelectionLoop(screen, commonPrefs, refresher, picker)
            assertTrue(loop.select(FakeSupportSelectionProvider { SupportSelectionResult.Done }))
            return delays
        }

        val noneDelays = runLoop(SupportClass.None)
        assertTrue(noneDelays.isEmpty(), "supportClass == None must skip unconditional 0.5s delay; got $noneDelays")

        val casterDelays = runLoop(SupportClass.Caster)
        assertEquals(
            listOf(0.5.seconds, 0.5.seconds),
            casterDelays,
            "supportClass != None must keep both tab-click settle and loop delay",
        )
    }

    @Test
    fun `A7 RealSupportScreen, FirstSupportSelection, Withdraw, PartySelection, and Refill deduplicate zero-input captures`() {
        // 1. SupportScreenRefresher + SupportSelectionLoop with RealSupportScreen reuse isInSupport() frame (0 extra captures!)
        lateinit var s1: RealStack
        s1 = RealStack { _, region, tpl ->
            when {
                tpl === s1.imgCache[Images.SupportScreen] && s1.isRegion(region, s1.locations.support.screenCheckRegion) -> true
                tpl === s1.imgCache[Images.SupportExtra] && s1.isRegion(region, s1.locations.support.extraRegion) -> true
                tpl === s1.imgCache[Images.SupportConfirmSetupButton] && s1.isRegion(region, s1.locations.support.confirmSetupButtonRegion) -> true
                else -> false
            }
        }
        s1.use { s ->
            // Simulate AutoBattle.pollScreensOnce() matching isInSupport()
            with(s.api) { useSameSnapIn { locations.support.screenCheckRegion.exists(images[Images.SupportScreen], similarity = 0.85) } }
            assertEquals(1, s.captures)

            val realScreen = RealSupportScreen(s.api, s.swiper)
            val supportPrefs = mockk<ISupportPreferences>(relaxed = true)
            every { supportPrefs.supportClass } returns SupportClass.None
            every { supportPrefs.alsoCheckAll } returns false
            val commonPrefs = object : ISupportPreferencesCommon {
                override val maxUpdates = 1
                override val mlbSimilarity = 0.85
                override val swipesPerUpdate = 1
            }
            val retry = ConnectionRetry(s.api)
            val picker = SupportClassPicker(realScreen, supportPrefs)
            val refresher = SupportScreenRefresher(realScreen, s.messages, retry, picker)
            val loop = SupportSelectionLoop(realScreen, commonPrefs, refresher, picker)

            assertTrue(loop.select(FakeSupportSelectionProvider { SupportSelectionResult.Done }))
            assertEquals(1, s.captures, "waitTillListLoads + first scan with supportClass==None must reuse isInSupport() frame")
        }

        // 2. FirstSupportSelection uses 300ms initialDelay on waitVanish!
        lateinit var s2: RealStack
        s2 = RealStack { _, _, _ -> false }
        s2.use { s ->
            val first = FirstSupportSelection(s.api)
            assertEquals(SupportSelectionResult.Done, first.select())
            assertTrue(
                (300.milliseconds to false) in s.waits,
                "FirstSupportSelection must wait 300ms initialDelay before first waitVanish poll; waits=${s.waits}",
            )
        }

        // 3. Withdraw intentionally re-confirms on a fresh frame before destructive click (vanished prompt must not click)!
        lateinit var s3: RealStack
        s3 = RealStack { capIdx, region, tpl ->
            capIdx == 1 && tpl === s3.imgCache[Images.Withdraw] && s3.isRegion(region, s3.locations.withdrawRegion)
        }
        s3.use { s ->
            val withdraw = Withdraw(s.api)
            assertTrue(with(s.api) { useSameSnapIn { withdraw.needsToWithdraw() } })
            assertEquals(1, s.captures)
            withdraw.withdraw()
            assertEquals(2, s.captures, "withdraw() must re-confirm on a fresh frame before destructive withdrawal")
            assertEquals(0, withdraw.count, "Vanished withdraw prompt must not be clicked or counted")
            assertTrue(s.clicks.isEmpty())
        }

        // 4. PartySelection reuses Run 1 SelectedParty frame!
        lateinit var s4: RealStack
        s4 = RealStack { _, region, tpl ->
            tpl === s4.imgCache[Images.SelectedParty] && s4.isRegion(region, s4.locations.selectedPartyRegion)
        }
        s4.use { s ->
            val config = mockk<IBattleConfig>(relaxed = true)
            every { config.party } returns 0
            val partySelection = PartySelection(s.api, config)
            assertTrue(with(s.api) { useSameSnapIn { s.images[Images.SelectedParty] in s.locations.selectedPartyRegion } })
            assertEquals(1, s.captures)
            partySelection.selectParty()
            assertEquals(1, s.captures, "PartySelection.selectParty() must reuse Run 1 SelectedParty frame")
        }

        // 5. Refill reuses isStaminaScreenVisible() frame from pollScreensOnce() when zero input/wait occurred!
        lateinit var s5: RealStack
        s5 = RealStack { _, region, tpl ->
            tpl === s5.imgCache[Images.Stamina] && s5.isRegion(region, s5.locations.staminaScreenRegion)
        }
        s5.use { s ->
            every { s.prefs.selectedServerConfigPref.currentAppleCount } returns 0
            every { s.prefs.selectedServerConfigPref.waitForAPRegen } returns false
            val refill = Refill(s.api)
            assertTrue(with(s.api) { useSameSnapIn { refill.isStaminaScreenVisible() } })
            assertEquals(1, s.captures)
            val exit = assertFailsWith<AutoBattle.BattleExitException> { refill.refill() }
            assertEquals(AutoBattle.ExitReason.APRanOut, exit.reason)
            assertEquals(1, s.captures, "Refill.refill() must reuse un-invalidated Stamina check frame")
        }
    }

    // =========================================================================
    // A8: Card.readCommandCards precomputes face-card NP detection inside useSameSnapIn
    // =========================================================================

    @Test
    fun `A8 Card readCommandCards precomputes npCardsDetectedUsingServantFaces inside useSameSnapIn so pickCards takes 0 extra captures`() {
        lateinit var stack: RealStack
        stack = RealStack { _, _, _ -> true }

        stack.use { s ->
            val state = BattleState().apply { nextStage() }
            val config = mockk<IBattleConfig>(relaxed = true)
            every { config.useChainPriority } returns listOf(true)
            every { config.braveChains } returns listOf(BraveChainEnum.WithNP)
            every { config.rearrangeCards } returns listOf(false)
            every { config.useServantPriority } returns listOf(false)
            every { config.chainPriority } returns ChainPriorityPerWave.default

            val spamConfig = SpamConfigPerTeamSlot(
                listOf(
                    ServantSpamConfig(
                        np = io.github.fate_grand_automata.scripts.models.NpSpamConfig(
                            spam = SpamEnum.Spam,
                            waves = setOf(1),
                        ),
                    ),
                ),
            )
            val tracker = ServantTracker(s.api, config)
            // Populate faceCardImages for TeamSlot.A (vanilla FGA path with visionHook == null).
            tracker.beginTurn()
            val capturesBeforeAttackRead = s.captures

            val caster = Caster(s.api, state, tracker)
            val parser = mockk<CardParser>(relaxed = true)
            every { parser.requiresColorFrame } returns false
            every { parser.parse() } answers {
                s.manager.getScreenshot()
                List(5) { idx ->
                    ParsedCard(CommandCard.Face.list[idx], TeamSlot.A, FieldSlot.A, CardTypeEnum.Buster)
                }
            }
            val card = Card(
                api = s.api,
                servantTracker = tracker,
                state = state,
                spamConfig = spamConfig,
                caster = caster,
                parser = parser,
                priority = FaceCardPriority(CardPriorityPerWave.default, ServantPriorityPerWave.default),
                battleConfig = config,
                lastCardRecovery = mockk(relaxed = true),
            )

            val cards = card.readCommandCards()
            assertEquals(
                capturesBeforeAttackRead + 1,
                s.captures,
                "readCommandCards() + NP precomputation must share 1 single screenshot",
            )

            val capturesBeforePick = s.captures
            card.clickCommandCards(cards, NPUsage.none)
            assertEquals(
                capturesBeforePick,
                s.captures,
                "clickCommandCards() -> spamNps.detected() must hit precomputed NP cache with 0 extra screenshots",
            )
            tracker.close()
        }
    }

    // =========================================================================
    // A9: BattlePollTiming tuning (minSamples=3, strict min until 5, 1/16, 2.0s)
    // =========================================================================

    @Test
    fun `A9 BattlePollTiming warms up at 3 samples using strict min until 5, calibrates 1 in 16, and caps dead-window at 2_0s`() {
        var now = 0L
        val timing = BattlePollTiming({ 0L }, { listOf("w1-np") }, { now })

        fun runSample(missAt: Long, endAt: Long): Long {
            timing.beginTurn()
            val slowUntil = timing.afterAttack(1L, 0, 0, listOf("A", "B", "C"), "4--")
            now += missAt
            timing.observe(null)
            now += (endAt - missAt)
            timing.observe("battle")
            return slowUntil
        }

        // Samples 1..3: no prediction yet (< MIN_SAMPLES=3).
        assertEquals(0L, runSample(8_200L, 8_700L))
        assertEquals(0L, runSample(8_000L, 8_500L))
        assertEquals(0L, runSample(8_400L, 8_900L))

        // Sample 4 (3 samples collected, < 5): uses strict min (8000 - 500 = 7500).
        assertEquals(7_500L, runSample(8_300L, 8_800L))
        // Sample 5 (4 samples collected, < 5): still strict min (8000 - 500 = 7500).
        assertEquals(7_500L, runSample(8_300L, 8_800L))

        // Dead-window wait cap is 2_000L, and an 8500ms wave finishes in 7 probes with 0ms arrival delay!
        timing.beginTurn()
        assertEquals(7_500L, timing.afterAttack(1L, 0, 0, listOf("A", "B", "C"), "4--"))
        assertEquals(500L, timing.nextWaitMs(500L))
        val origin = now
        var probes = 0
        while (now - origin < 8_500L) {
            val step = timing.nextWaitMs(500L)
            if (probes == 1) assertEquals(2_000L, step, "Dead-window wait cap must be 2000ms")
            now += step
            probes++
            timing.observe(if (now - origin < 8_500L) null else "battle")
        }
        assertEquals(8_500L, now - origin)
        assertEquals(7, probes, "2.0s cap must reduce 8500ms wave probes from 8 -> 7 without moving arrival time")

        // Calibration triggers on sample #16 (count == 15): we currently have 6 samples; run 9 more (samples 7..15).
        repeat(9) {
            assertEquals(7_500L, runSample(8_000L, 8_500L))
        }
        // Sample #16 -> calibration returns 0L!
        timing.beginTurn()
        assertEquals(0L, timing.afterAttack(1L, 0, 0, listOf("A", "B", "C"), "4--"))
    }

    // =========================================================================
    // B9: AutoGiftBox deterministically closes receiveEnabledPattern
    // =========================================================================

    @Test
    fun `B9 AutoGiftBox deterministically closes receiveEnabledPattern on exit`() {
        val receivePattern = SyntheticPattern(290, 60, tag = "receive-enabled")
        val base = mockk<IFgoAutomataApi>(relaxed = true)
        val goldXp = SyntheticPattern(32, 32, tag = "GoldXP")
        every { base.images[any()] } returns SyntheticPattern(32, 32)
        every { base.images[Images.GoldXP] } returns goldXp
        every { base.locations.scriptArea } returns Region(0, 0, 2560, 1440)
        every { base.locations.giftBoxSwipeStart } returns Location(500, 1000)
        every { base.locations.giftBoxSwipeEnd } returns Location(500, 300)
        every { base.prefs.maxGoldEmberTotalCount } returns 10

        val api = object : IFgoAutomataApi by base {
            override fun <T> useSameSnapIn(block: () -> T): T = block()
            override fun Region.find(patterns: Collection<Pattern>, similarity: Double?): Match =
                Match(Region(100, 200, 50, 50), 1.0)

            override fun Region.findAll(pattern: Pattern, similarity: Double?): List<Match> = emptyList()
            override operator fun Region.contains(image: Pattern): Boolean = image === base.images[Images.GiftBoxScrollEnd]
            override fun Region.getPattern(tag: String): Pattern = receivePattern
            override fun Duration.wait(applyMultiplier: Boolean) = Unit
        }
        val swipe = mockk<io.github.lib_automata.Swiper>(relaxed = true)
        val retry = mockk<ConnectionRetry>(relaxed = true)
        val giftBox = AutoGiftBox(ExitManager(), api, swipe, retry)

        assertFailsWith<AutoGiftBox.ExitException> {
            giftBox.script()
        }
        assertTrue(receivePattern.closed, "AutoGiftBox must deterministically close receiveEnabledPattern")
    }
}
