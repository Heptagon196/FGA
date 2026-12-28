package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.SupportImageKind
import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.enums.BraveChainEnum
import io.github.fate_grand_automata.scripts.enums.CardAffinityEnum
import io.github.fate_grand_automata.scripts.enums.CardTypeEnum
import io.github.fate_grand_automata.scripts.enums.RefillResourceEnum
import io.github.fate_grand_automata.scripts.enums.ShuffleCardsEnum
import io.github.fate_grand_automata.scripts.enums.SpamEnum
import io.github.fate_grand_automata.scripts.enums.SupportSelectionModeEnum
import io.github.fate_grand_automata.scripts.models.AutoSkillCommand
import io.github.fate_grand_automata.scripts.models.BattleRunPlan
import io.github.fate_grand_automata.scripts.models.CardPriorityPerWave
import io.github.fate_grand_automata.scripts.models.CommandCard
import io.github.fate_grand_automata.scripts.models.FieldSlot
import io.github.fate_grand_automata.scripts.models.NPUsage
import io.github.fate_grand_automata.scripts.models.ParsedCard
import io.github.fate_grand_automata.scripts.models.ServantPriorityPerWave
import io.github.fate_grand_automata.scripts.models.ServantSpamConfig
import io.github.fate_grand_automata.scripts.models.Skill
import io.github.fate_grand_automata.scripts.models.SkillSpamConfig
import io.github.fate_grand_automata.scripts.models.SpamConfigPerTeamSlot
import io.github.fate_grand_automata.scripts.models.TeamSlot
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.modules.AutoChooseTarget
import io.github.fate_grand_automata.scripts.modules.AutoSkill
import io.github.fate_grand_automata.scripts.modules.Battle
import io.github.fate_grand_automata.scripts.modules.BattleRunPlanHolder
import io.github.fate_grand_automata.scripts.modules.BetweenRunsCommitHook
import io.github.fate_grand_automata.scripts.modules.CEDropsTracker
import io.github.fate_grand_automata.scripts.modules.Card
import io.github.fate_grand_automata.scripts.modules.CardParser
import io.github.fate_grand_automata.scripts.modules.Caster
import io.github.fate_grand_automata.scripts.modules.ConnectionRetry
import io.github.fate_grand_automata.scripts.modules.FaceCardPriority
import io.github.fate_grand_automata.scripts.modules.LastFaceCardRecovery
import io.github.fate_grand_automata.scripts.modules.MaterialsTracker
import io.github.fate_grand_automata.scripts.modules.PartySelection
import io.github.fate_grand_automata.scripts.modules.Refill
import io.github.fate_grand_automata.scripts.modules.ScreenshotDrops
import io.github.fate_grand_automata.scripts.modules.ServantTracker
import io.github.fate_grand_automata.scripts.modules.ShuffleChecker
import io.github.fate_grand_automata.scripts.modules.SkillSpam
import io.github.fate_grand_automata.scripts.modules.StageTracker
import io.github.fate_grand_automata.scripts.modules.Support
import io.github.fate_grand_automata.scripts.modules.SupportModeDecider
import io.github.fate_grand_automata.scripts.modules.SupportSelectionLoop
import io.github.fate_grand_automata.scripts.modules.Withdraw
import io.github.fate_grand_automata.scripts.prefs.IBattleConfig
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferences
import io.github.fate_grand_automata.scripts.supportSelection.CESelection
import io.github.fate_grand_automata.scripts.supportSelection.FriendSelection
import io.github.fate_grand_automata.scripts.supportSelection.PreferredSupportSelection
import io.github.fate_grand_automata.scripts.supportSelection.ServantSelection
import io.github.fate_grand_automata.scripts.supportSelection.SupportBounds
import io.github.fate_grand_automata.scripts.supportSelection.SupportBoundsFinder
import io.github.fate_grand_automata.scripts.supportSelection.SupportFriendChecker
import io.github.fate_grand_automata.scripts.supportSelection.SupportSelectionGrandChecker
import io.github.fate_grand_automata.scripts.supportSelection.SupportSelectionResult
import io.github.fate_grand_automata.scripts.supportSelection.SupportSelectionStarChecker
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
import kotlin.time.Duration.Companion.milliseconds

class BetweenRunsCommitHookTest {

    private fun fakeSupportPrefs(
        servants: List<String> = listOf("castoria"),
        ces: List<String> = emptyList(),
        friends: List<String> = emptyList(),
        selectionMode: SupportSelectionModeEnum = SupportSelectionModeEnum.Preferred,
        fallbackTo: SupportSelectionModeEnum = SupportSelectionModeEnum.Manual,
    ): ISupportPreferences = mockk<ISupportPreferences>(relaxed = true).also {
        every { it.preferredServants } returns servants
        every { it.preferredCEs } returns ces
        every { it.friendNames } returns friends
        every { it.selectionMode } returns selectionMode
        every { it.fallbackTo } returns fallbackTo
        every { it.friendsOnly } returns false
        every { it.grandServant } returns false
    }

    private fun fakeBattleConfig(
        skillCmd: String = "a",
        cardPriority: String = "WB, B, WA, A, WQ, Q, RB, RA, RQ",
        servantPriority: String = "1,2,3,4,5,6",
        autoChooseTarget: Boolean = false,
        shuffleCards: ShuffleCardsEnum = ShuffleCardsEnum.None,
        shuffleCardsWave: Int = 3,
        braveChains: List<BraveChainEnum> = emptyList(),
        rearrangeCards: List<Boolean> = emptyList(),
        spam: List<ServantSpamConfig> = List(6) { ServantSpamConfig() },
        supportPrefs: ISupportPreferences = fakeSupportPrefs(),
    ): IBattleConfig = mockk<IBattleConfig>(relaxed = true).also {
        every { it.id } returns "cfg"
        every { it.skillCommand } returns skillCmd
        every { it.cardPriority } returns CardPriorityPerWave.of(cardPriority)
        every { it.servantPriority } returns ServantPriorityPerWave.of(servantPriority)
        every { it.useServantPriority } returns listOf(false)
        every { it.useChainPriority } returns listOf(false)
        every { it.braveChains } returns braveChains
        every { it.rearrangeCards } returns rearrangeCards
        every { it.autoChooseTarget } returns autoChooseTarget
        every { it.shuffleCards } returns shuffleCards
        every { it.shuffleCardsWave } returns shuffleCardsWave
        every { it.addRaidTurnDelay } returns false
        every { it.raidTurnDelaySeconds } returns 3
        every { it.spam } returns spam
        every { it.support } returns supportPrefs
    }

    private fun buildApi(
        timeline: MutableList<String> = mutableListOf(),
        onExists: (Region, Pattern) -> Boolean = { _, _ -> false },
        onGetPattern: (Region, String) -> Pattern = { _, _ -> mockk(relaxed = true) },
        onClick: (Location, Int) -> Unit = { _, _ -> },
    ): IFgoAutomataApi {
        val base = mockk<IFgoAutomataApi>(relaxed = true)
        val imgCache = Images.entries.associateWith { mockk<Pattern>(relaxed = true, name = it.name) }
        every { base.images[any()] } answers { imgCache.getValue(firstArg()) }
        every { base.images[any(), any()] } answers { imgCache.getValue(firstArg()) }
        every { base.locations.menuSelectQuestClick } returns Location(100, 100)
        every { base.locations.continueRegion } returns Region(600, 500, 200, 80)
        every { base.locations.support.screenCheckRegion } returns Region(10, 10, 100, 100)
        every { base.locations.staminaScreenRegion } returns Region(300, 100, 100, 100)
        every { base.locations.staminaOkClick } returns Location(30, 30)
        every { base.locations.staminaOkRegion } returns Region(540, 530, 150, 60)
        every { base.locations.withdrawRegion } returns Region(200, 200, 100, 50)
        every { base.locations.withdrawAcceptClick } returns Location(210, 210)
        every { base.locations.withdrawCloseClick } returns Location(220, 220)
        every { base.locations.ordealCallOutOfPodsRegion } returns Region(400, 300, 100, 60)
        every { base.locations.ordealCallOutOfPodsClick } returns Location(410, 310)
        every { base.locations.ordealCallConfirmPodUseRegion } returns Region(400, 360, 100, 60)
        every { base.locations.inventoryFullRegion } returns Region(500, 400, 200, 80)
        every { base.locations.locate(RefillResourceEnum.Gold) } returns listOf(Location(10, 10), Location(20, 20))
        every { base.locations.locate(RefillResourceEnum.SQ) } returns listOf(Location(10, 150), Location(20, 173))
        every { base.prefs.selectedServerConfigPref.shouldLimitRuns } returns false
        every { base.prefs.selectedServerConfigPref.limitRuns } returns 10
        every { base.prefs.stopAfterThisRun } returns false
        every { base.prefs.withdrawEnabled } returns true
        every { base.messages.notify(any()) } answers {
            val note = firstArg<ScriptNotify>()
            if (note is ScriptNotify.BetweenRuns) {
                timeline += "notify:BetweenRuns(runs=${note.runs})"
            }
        }
        return object : IFgoAutomataApi by base {
            override fun <T> useSameSnapIn(block: () -> T): T = block()
            override fun <T> useColor(block: () -> T): T = block()
            override fun Duration.wait(applyMultiplier: Boolean) {}
            override fun Region.getPattern(tag: String): Pattern = onGetPattern(this, tag)
            override fun Location.click(times: Int) {
                onClick(this, times)
                when (this) {
                    locations.menuSelectQuestClick -> timeline += "click:menuSelectQuest"
                    locations.continueRegion.center -> timeline += "click:repeat"
                }
            }
            override fun Region.click(times: Int) {
                center.click(times)
            }
            override operator fun Region.contains(image: Pattern): Boolean = exists(image)
            override operator fun Region.contains(images: Collection<Pattern>): Boolean = images.any { contains(it) }
            override fun Region.exists(image: Pattern, timeout: Duration, similarity: Double?): Boolean =
                onExists(this, image)
            override fun Region.find(pattern: Pattern, similarity: Double?): Match? =
                if (exists(pattern, similarity = similarity)) Match(this, 1.0) else null
            override fun Region.find(patterns: Collection<Pattern>, similarity: Double?): Match? =
                patterns.firstNotNullOfOrNull { find(it, similarity) }
            override fun Region.findAll(pattern: Pattern, similarity: Double?): List<Match> =
                if (exists(pattern, similarity = similarity)) listOf(Match(this, 1.0)) else emptyList()
        }
    }

    private fun buildAutoBattleWithHolder(
        api: IFgoAutomataApi,
        state: BattleState,
        planHolder: BattleRunPlanHolder,
        withdraw: Withdraw = Withdraw(api),
        refill: Refill = Refill(api),
    ): AutoBattle {
        val battle = Battle(
            api = api,
            servantTracker = mockk(relaxed = true),
            state = state,
            planHolder = planHolder,
            autoSkill = mockk(relaxed = true),
            caster = mockk(relaxed = true),
            card = mockk(relaxed = true),
            skillSpam = mockk(relaxed = true),
            shuffleChecker = ShuffleChecker(),
            stageTracker = mockk(relaxed = true),
            autoChooseTarget = mockk(relaxed = true),
        )
        val support = Support(
            decider = mockk(relaxed = true),
            loop = mockk(relaxed = true),
            planHolder = planHolder,
        )
        return AutoBattle(
            exitManager = ExitManager(),
            api = api,
            state = state,
            battle = battle,
            support = support,
            withdraw = withdraw,
            partySelection = mockk(relaxed = true),
            screenshotDrops = mockk(relaxed = true),
            connectionRetry = mockk(relaxed = true),
            refill = refill,
            matTracker = mockk(relaxed = true),
            ceDropsTracker = mockk(relaxed = true),
            servantTracker = mockk(relaxed = true),
            planHolder = planHolder,
        )
    }

    @Test
    fun `T01 first entry from menu never triggers between-run commit`() {
        val timeline = mutableListOf<String>()
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            timeline = timeline,
            onExists = { region, img ->
                region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen]
            },
        )
        val state = BattleState()
        val holder = BattleRunPlanHolder(BattleRunPlan.fromBattleConfig(fakeBattleConfig("a"), revision = 0))
        val autoBattle = buildAutoBattleWithHolder(api, state, holder)

        var readyCalls = 0
        autoBattle.betweenRunsCommitHook = object : BetweenRunsCommitHook {
            override fun onNextRunReady(boundarySeq: Long, completedRuns: Int, isRepeat: Boolean): BattleRunPlan? {
                readyCalls++
                return BattleRunPlan.fromBattleConfig(fakeBattleConfig("b"), revision = 1)
            }
        }

        // state.stage is -1 on first entry from menu
        autoBattle.menu()

        assertEquals(0, readyCalls, "First entry from menu must not trigger between-run commit")
        assertEquals(0L, holder.current.revision)
        assertEquals(0, state.runs)
        assertEquals(listOf("click:menuSelectQuest"), timeline)
    }

    @Test
    fun `T02 normal repeatQuest and menu commit atomically before clicking repeat or quest and preserve runs`() {
        val timeline = mutableListOf<String>()
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            timeline = timeline,
            onExists = { region, img ->
                (region == api.locations.continueRegion && img === api.images[Images.Repeat]) ||
                    (region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen])
            },
        )
        val state = BattleState()
        val plan0 = BattleRunPlan.fromBattleConfig(fakeBattleConfig("a"), revision = 0)
        val plan1 = BattleRunPlan.fromBattleConfig(fakeBattleConfig("b"), revision = 1)
        val plan2 = BattleRunPlan.fromBattleConfig(fakeBattleConfig("c"), revision = 2)
        val holder = BattleRunPlanHolder(plan0)
        val autoBattle = buildAutoBattleWithHolder(api, state, holder)

        autoBattle.betweenRunsCommitHook = object : BetweenRunsCommitHook {
            override fun onNextRunReady(boundarySeq: Long, completedRuns: Int, isRepeat: Boolean): BattleRunPlan? {
                timeline += "ready:seq=$boundarySeq,runs=$completedRuns,repeat=$isRepeat"
                return if (boundarySeq == 1L) plan1 else plan2
            }

            override fun onNextRunCommitted(boundarySeq: Long, revision: Long) {
                timeline += "committed:seq=$boundarySeq,rev=$revision"
            }
        }

        // Complete run 1 -> repeatQuest()
        state.nextStage()
        autoBattle.repeatQuest()

        assertEquals(1, state.runs, "Task-level completed runs counter must not reset on plan swap")
        assertEquals(1L, holder.current.revision)
        assertEquals(
            listOf(
                "ready:seq=1,runs=1,repeat=true",
                "committed:seq=1,rev=1",
                "click:repeat",
                "notify:BetweenRuns(runs=1)",
            ),
            timeline,
        )

        // Complete run 2 -> menu()
        timeline.clear()
        state.nextStage()
        autoBattle.menu()

        assertEquals(2, state.runs, "Completed runs must keep accumulating across commits")
        assertEquals(2L, holder.current.revision)
        assertEquals(
            listOf(
                "ready:seq=2,runs=2,repeat=false",
                "committed:seq=2,rev=2",
                "notify:BetweenRuns(runs=2)",
                "click:menuSelectQuest",
            ),
            timeline,
        )
    }

    @Test
    fun `T03 atomic BattleRunPlan swap updates all 7 script consumers together and invalid parse leaves old plan intact`() {
        val supportPrefs1 = fakeSupportPrefs(
            servants = listOf("castoria"),
            selectionMode = SupportSelectionModeEnum.First,
        )
        val cfg1 = fakeBattleConfig(
            skillCmd = "a",
            cardPriority = "WB, B, WA, A, WQ, Q, RB, RA, RQ",
            autoChooseTarget = false,
            shuffleCards = ShuffleCardsEnum.None,
            spam = List(6) { ServantSpamConfig() },
            supportPrefs = supportPrefs1,
        )
        val supportPrefs2 = fakeSupportPrefs(
            servants = listOf("oberon"),
            selectionMode = SupportSelectionModeEnum.Preferred,
        )
        val spamSlotA = ServantSpamConfig(
            skills = listOf(
                SkillSpamConfig(spam = SpamEnum.Spam, waves = setOf(1)),
                SkillSpamConfig(),
                SkillSpamConfig(),
            ),
        )
        val cfg2 = fakeBattleConfig(
            skillCmd = "d",
            cardPriority = "WQ, Q, WA, A, WB, B, RQ, RA, RB",
            autoChooseTarget = true,
            shuffleCards = ShuffleCardsEnum.NoEffective,
            shuffleCardsWave = 1,
            spam = listOf(spamSlotA) + List(5) { ServantSpamConfig() },
            supportPrefs = supportPrefs2,
        )

        val holder = BattleRunPlanHolder(BattleRunPlan.fromBattleConfig(cfg1, revision = 1))

        // 1. AutoSkill
        val api = mockk<IFgoAutomataApi>(relaxed = true)
        val caster = mockk<Caster>(relaxed = true)
        val autoSkill = AutoSkill(api, holder, caster)
        autoSkill.execute(0, 0)
        verify(exactly = 1) { caster.castServantSkill(Skill.Servant.A1, emptyList()) }

        // 2. FaceCardPriority
        val faceCardPriority = FaceCardPriority(holder)
        val cards = listOf(
            ParsedCard(CommandCard.Face.A, TeamSlot.A, FieldSlot.A, CardTypeEnum.Buster, CardAffinityEnum.Normal),
            ParsedCard(CommandCard.Face.B, TeamSlot.B, FieldSlot.B, CardTypeEnum.Quick, CardAffinityEnum.Normal),
        )
        assertEquals(CommandCard.Face.A, faceCardPriority.sort(cards, 0, useServantPriority = false).first().card)

        // 3. Support
        val decider = mockk<SupportModeDecider>(relaxed = true)
        val loop = mockk<SupportSelectionLoop>(relaxed = true)
        every { loop.select(any()) } returns true
        val support = Support(decider, loop, holder)
        support.selectSupport()
        verify(exactly = 1) { decider.decide(SupportSelectionModeEnum.First) }

        // 4. PreferredSupportSelection (no constructor-frozen servant list!)
        val servantSel = mockk<ServantSelection>(relaxed = true)
        every { servantSel.check(any(), any()) } returns true
        val ceSel = mockk<CESelection>(relaxed = true)
        every { ceSel.check(any(), any()) } returns true
        val friendSel = mockk<FriendSelection>(relaxed = true)
        val boundsFinder = mockk<SupportBoundsFinder>(relaxed = true)
        every { boundsFinder.all() } returns listOf(SupportBounds(Region(0, 0, 100, 100)))
        val prefApi = mockk<IFgoAutomataApi>(relaxed = true)
        every { prefApi.useSameSnapIn<SupportSelectionResult>(any()) } answers {
            firstArg<() -> SupportSelectionResult>()()
        }
        val preferredSupport = PreferredSupportSelection(
            planHolder = holder,
            api = prefApi,
            boundsFinder = boundsFinder,
            friendChecker = mockk(relaxed = true),
            grandChecker = mockk(relaxed = true),
            servantSelection = servantSel,
            ceSelection = ceSel,
            friendSelection = friendSel,
        )
        preferredSupport.select()
        verify(exactly = 1) { servantSel.check(listOf("castoria"), any()) }

        // 5. SkillSpam + 6. Card + 7. Battle all construct against the same holder
        val battleState = BattleState().apply { nextStage() }
        val tracker = mockk<ServantTracker>(relaxed = true)
        val skillSpam = SkillSpam(api, tracker, battleState, holder, caster)
        val cardParser = mockk<CardParser>(relaxed = true).also {
            every { it.parse() } returns cards
        }
        val card = Card(
            api = api,
            servantTracker = tracker,
            state = battleState,
            planHolder = holder,
            caster = caster,
            parser = cardParser,
            priority = faceCardPriority,
            lastCardRecovery = mockk<LastFaceCardRecovery>(relaxed = true),
        )
        val autoChooseTarget = mockk<AutoChooseTarget>(relaxed = true)
        val battle = Battle(
            api = api,
            servantTracker = tracker,
            state = battleState,
            planHolder = holder,
            autoSkill = autoSkill,
            caster = caster,
            card = card,
            skillSpam = skillSpam,
            shuffleChecker = ShuffleChecker(),
            stageTracker = mockk(relaxed = true),
            autoChooseTarget = autoChooseTarget,
        )

        // Invalid candidate fails BEFORE swap -> old plan stays untouched across every consumer
        val badConfig = fakeBattleConfig(skillCmd = "???INVALID???")
        assertFailsWith<Exception> { BattleRunPlan.fromBattleConfig(badConfig, revision = 99) }
        assertEquals(1L, holder.current.revision)

        // Atomic swap to revision 2
        holder.swapOnScriptThread(BattleRunPlan.fromBattleConfig(cfg2, revision = 2))

        // Verify ALL consumers immediately reflect revision 2 together
        autoSkill.execute(0, 0)
        verify(exactly = 1) { caster.castServantSkill(Skill.Servant.B1, emptyList()) }
        assertEquals(CommandCard.Face.B, faceCardPriority.sort(cards, 0, useServantPriority = false).first().card)
        support.selectSupport()
        verify(exactly = 1) { decider.decide(SupportSelectionModeEnum.Preferred) }
        preferredSupport.select()
        verify(exactly = 1) { servantSel.check(listOf("oberon"), any()) }
        assertEquals(SpamEnum.Spam, holder.current.spamConfig[TeamSlot.A].skills[0].spam)
        assertTrue(holder.current.battleConfig.autoChooseTarget)
        assertEquals(ShuffleCardsEnum.NoEffective, holder.current.battleConfig.shuffleCards)
        // Confirm Battle reads updated autoChooseTarget from holder on next turn
        battleState.nextStage()
        every { api.useSameSnapIn<Any?>(any()) } answers { firstArg<() -> Any?>()() }
        every { api.locations.battle.attackClick } returns Location(1, 1)
        battle.performBattle()
        verify(atLeast = 1) { autoChooseTarget.choose() }
    }

    @Test
    fun `T04 stopAfterThisRun and limitRuns exit before between-run commit hook runs`() {
        // Case A: stopAfterThisRun
        val apiStop = buildApi()
        val stateStop = BattleState()
        val holderStop = BattleRunPlanHolder(BattleRunPlan.fromBattleConfig(fakeBattleConfig("a"), revision = 0))
        val abStop = buildAutoBattleWithHolder(apiStop, stateStop, holderStop)
        every { apiStop.prefs.stopAfterThisRun } returns true
        var readyCalls = 0
        abStop.betweenRunsCommitHook = object : BetweenRunsCommitHook {
            override fun onNextRunReady(boundarySeq: Long, completedRuns: Int, isRepeat: Boolean): BattleRunPlan? {
                readyCalls++
                return BattleRunPlan.fromBattleConfig(fakeBattleConfig("b"), revision = 1)
            }
        }
        stateStop.nextStage()
        val stopExit = assertFailsWith<AutoBattle.BattleExitException> { abStop.repeatQuest() }
        assertEquals(AutoBattle.ExitReason.StopAfterThisRun, stopExit.reason)
        assertEquals(0, readyCalls, "StopAfterThisRun must exit before between-run commit")
        assertEquals(0L, holderStop.current.revision)

        // Case B: limitRuns reached
        val apiLimit = buildApi()
        every { apiLimit.prefs.selectedServerConfigPref.shouldLimitRuns } returns true
        every { apiLimit.prefs.selectedServerConfigPref.limitRuns } returns 1
        val stateLimit = BattleState()
        val holderLimit = BattleRunPlanHolder(BattleRunPlan.fromBattleConfig(fakeBattleConfig("a"), revision = 0))
        val abLimit = buildAutoBattleWithHolder(apiLimit, stateLimit, holderLimit)
        abLimit.betweenRunsCommitHook = object : BetweenRunsCommitHook {
            override fun onNextRunReady(boundarySeq: Long, completedRuns: Int, isRepeat: Boolean): BattleRunPlan? {
                readyCalls++
                return BattleRunPlan.fromBattleConfig(fakeBattleConfig("b"), revision = 1)
            }
        }
        stateLimit.nextStage()
        val limitExit = assertFailsWith<AutoBattle.BattleExitException> { abLimit.menu() }
        assertTrue(limitExit.reason is AutoBattle.ExitReason.LimitRuns)
        assertEquals(0, readyCalls, "LimitRuns must exit before between-run commit")
        assertEquals(0L, holderLimit.current.revision)
    }

    @Test
    fun `T05 withdraw skips between-run commit on return to menu and clears flag for subsequent normal run`() {
        val timeline = mutableListOf<String>()
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            timeline = timeline,
            onExists = { region, img ->
                (region == api.locations.withdrawRegion && img === api.images[Images.Withdraw]) ||
                    (region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen])
            },
        )
        val withdraw = Withdraw(api)
        val state = BattleState()
        val holder = BattleRunPlanHolder(BattleRunPlan.fromBattleConfig(fakeBattleConfig("a"), revision = 0))
        val autoBattle = buildAutoBattleWithHolder(api, state, holder, withdraw = withdraw)

        var readyCalls = 0
        autoBattle.betweenRunsCommitHook = object : BetweenRunsCommitHook {
            override fun onNextRunReady(boundarySeq: Long, completedRuns: Int, isRepeat: Boolean): BattleRunPlan? {
                readyCalls++
                return BattleRunPlan.fromBattleConfig(fakeBattleConfig("b"), revision = readyCalls.toLong())
            }
        }

        // Enter battle, then withdraw, then return to menu
        state.nextStage()
        withdraw.withdraw()
        assertTrue(withdraw.withdrewLastRun)
        autoBattle.menu()

        assertEquals(0, readyCalls, "Returning to menu after withdraw must NOT trigger between-run commit")
        assertFalse(withdraw.withdrewLastRun, "withdrewLastRun flag must clear after skipping commit in menu()")
        assertEquals(0L, holder.current.revision)

        // Next normal completed run commits cleanly
        state.nextStage()
        autoBattle.menu()
        assertEquals(1, readyCalls, "Subsequent normal battle must commit cleanly")
        assertEquals(1L, holder.current.revision)
    }

    @Test
    fun `T06 duplicate repeatQuest recognition commits strictly once per completed run`() {
        lateinit var api: IFgoAutomataApi
        api = buildApi(
            onExists = { region, img ->
                (region == api.locations.continueRegion && img === api.images[Images.Repeat]) ||
                    (region == api.locations.support.screenCheckRegion && img === api.images[Images.SupportScreen])
            },
        )
        val state = BattleState()
        val holder = BattleRunPlanHolder(BattleRunPlan.fromBattleConfig(fakeBattleConfig("a"), revision = 0))
        val autoBattle = buildAutoBattleWithHolder(api, state, holder)

        var readyCalls = 0
        autoBattle.betweenRunsCommitHook = object : BetweenRunsCommitHook {
            override fun onNextRunReady(boundarySeq: Long, completedRuns: Int, isRepeat: Boolean): BattleRunPlan? {
                readyCalls++
                return BattleRunPlan.fromBattleConfig(fakeBattleConfig("b"), revision = boundarySeq)
            }
        }

        state.nextStage()
        autoBattle.repeatQuest()
        // Simulated lingering Repeat screen recognized a second time before battle begins
        autoBattle.repeatQuest()

        assertEquals(1, state.runs, "Duplicate repeatQuest recognition must not double-count runs")
        assertEquals(1, readyCalls, "Duplicate repeatQuest recognition must commit strictly once")
        assertEquals(1L, holder.current.revision)
    }

    @Test
    fun `T08 refillBudgetGuard hard-blocks SQ and budget overflow without clicking`() {
        // Case 1: Single SQ resource blocked by guard
        val sqClicks = mutableListOf<Location>()
        lateinit var sqApi: IFgoAutomataApi
        sqApi = buildApi(
            onExists = { region, img ->
                region == sqApi.locations.staminaScreenRegion && img === sqApi.images[Images.Stamina]
            },
            onClick = { loc, _ -> sqClicks += loc },
        )
        every { sqApi.prefs.selectedServerConfigPref.resources } returns listOf(RefillResourceEnum.SQ)
        every { sqApi.prefs.selectedServerConfigPref.currentAppleCount } returns 5

        val refillSq = Refill(sqApi)
        val autoBattle = buildAutoBattleWithHolder(
            api = sqApi,
            state = BattleState(),
            planHolder = BattleRunPlanHolder(BattleRunPlan.fromBattleConfig(fakeBattleConfig())),
            refill = refillSq,
        )
        autoBattle.refillBudgetGuard = { resource, used -> resource != RefillResourceEnum.SQ && used < 2 }

        val sqExit = assertFailsWith<AutoBattle.BattleExitException> { refillSq.refill() }
        assertEquals(AutoBattle.ExitReason.APRanOut, sqExit.reason)
        assertEquals(0, refillSq.timesRefilled)
        assertTrue(sqClicks.isEmpty(), "Blocked SQ refill must perform zero clicks; clicks=$sqClicks")

        // Case 2: Multi-resource [Gold, SQ] when Gold fails to confirm -> SQ is skipped and exits APRanOut
        val multiClicks = mutableListOf<Location>()
        lateinit var multiApi: IFgoAutomataApi
        multiApi = buildApi(
            onExists = { region, img ->
                region == multiApi.locations.staminaScreenRegion && img === multiApi.images[Images.Stamina]
            },
            onGetPattern = { _, _ ->
                val p = mockk<Pattern>(relaxed = true)
                every { p.width } returns 150
                every { p.height } returns 60
                // Always matches beforeOk -> confirm modal never appears for Gold
                every { p.findBestMatch(any(), any()) } returns Match(Region(0, 0, 150, 60), 0.99)
                p
            },
            onClick = { loc, _ -> multiClicks += loc },
        )
        every { multiApi.prefs.selectedServerConfigPref.resources } returns listOf(
            RefillResourceEnum.Gold,
            RefillResourceEnum.SQ,
        )
        every { multiApi.prefs.selectedServerConfigPref.currentAppleCount } returns 5

        val refillMulti = Refill(multiApi)
        refillMulti.refillBudgetGuard = { resource, used -> resource != RefillResourceEnum.SQ && used < 1 }

        val multiExit = assertFailsWith<AutoBattle.BattleExitException> { refillMulti.refill() }
        assertEquals(AutoBattle.ExitReason.APRanOut, multiExit.reason)
        assertEquals(0, refillMulti.timesRefilled)
        val sqLocs = multiApi.locations.locate(RefillResourceEnum.SQ)
        assertTrue(multiClicks.none { it in sqLocs }, "Blocked SQ must never be clicked in multi-resource fallback")
        assertFalse(multiApi.locations.staminaOkClick in multiClicks, "Unconfirmed blocked refill must not click OK")

        // Case 3: Budget cap reached on Gold apple -> blocked with zero clicks
        val capClicks = mutableListOf<Location>()
        lateinit var capApi: IFgoAutomataApi
        capApi = buildApi(
            onExists = { region, img ->
                region == capApi.locations.staminaScreenRegion && img === capApi.images[Images.Stamina]
            },
            onClick = { loc, _ -> capClicks += loc },
        )
        every { capApi.prefs.selectedServerConfigPref.resources } returns listOf(RefillResourceEnum.Gold)
        every { capApi.prefs.selectedServerConfigPref.currentAppleCount } returns 10
        val refillCap = Refill(capApi)
        refillCap.refillBudgetGuard = { _, used -> used < 0 }

        val capExit = assertFailsWith<AutoBattle.BattleExitException> { refillCap.refill() }
        assertEquals(AutoBattle.ExitReason.APRanOut, capExit.reason)
        assertEquals(0, refillCap.timesRefilled)
        assertTrue(capClicks.isEmpty())
    }

    @Test
    fun `dagger-injected BattleRunPlanHolder rejects off-thread swapOnScriptThread`() {
        val cfg = fakeBattleConfig("a")
        val holder = BattleRunPlanHolder(
            battleConfig = cfg,
            autoSkillCommand = AutoSkillCommand.parse("a"),
            cardPriority = cfg.cardPriority,
            servantPriority = cfg.servantPriority,
            spamConfig = SpamConfigPerTeamSlot(cfg.spam),
            supportPrefs = cfg.support,
        )
        var offThreadError: Throwable? = null
        val thread = Thread {
            try {
                holder.swapOnScriptThread(BattleRunPlan.fromBattleConfig(fakeBattleConfig("b"), revision = 1))
            } catch (t: Throwable) {
                offThreadError = t
            }
        }
        thread.start()
        thread.join()
        assertTrue(offThreadError is IllegalStateException, "Off-thread swap must fail with IllegalStateException")
        assertEquals(0L, holder.current.revision)
    }
}
