package io.github.fate_grand_automata.scripts.entrypoints

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.ScriptNotify
import io.github.fate_grand_automata.scripts.enums.GameServer
import io.github.fate_grand_automata.scripts.enums.GameServers
import io.github.fate_grand_automata.scripts.enums.MaterialEnum
import io.github.fate_grand_automata.scripts.enums.RefillResourceEnum
import io.github.fate_grand_automata.scripts.models.BattleRunPlan
import io.github.fate_grand_automata.scripts.models.FieldSlot
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.modules.Battle
import io.github.fate_grand_automata.scripts.modules.BattleFlowProbeResult
import io.github.fate_grand_automata.scripts.modules.BattlePollTiming
import io.github.fate_grand_automata.scripts.modules.BattleRunPlanHolder
import io.github.fate_grand_automata.scripts.modules.BetweenRunsCommitHook
import io.github.fate_grand_automata.scripts.modules.CEDropsTracker
import io.github.fate_grand_automata.scripts.modules.ConnectionRetry
import io.github.fate_grand_automata.scripts.modules.InventoryFullHook
import io.github.fate_grand_automata.scripts.modules.InventoryFullHookResult
import io.github.fate_grand_automata.scripts.modules.MaterialsTracker
import io.github.fate_grand_automata.scripts.modules.ModalAndStallHook
import io.github.fate_grand_automata.scripts.modules.ModalStallAction
import io.github.fate_grand_automata.scripts.modules.PartyConfirmVisionObservation
import io.github.fate_grand_automata.scripts.modules.PartySelection
import io.github.fate_grand_automata.scripts.modules.Refill
import io.github.fate_grand_automata.scripts.modules.ScreenshotDrops
import io.github.fate_grand_automata.scripts.modules.ServantTracker
import io.github.fate_grand_automata.scripts.modules.Support
import io.github.fate_grand_automata.scripts.modules.Withdraw
import io.github.fate_grand_automata.scripts.prefs.IPreferences
import io.github.lib_automata.EntryPoint
import io.github.lib_automata.ExitManager
import io.github.lib_automata.Match
import io.github.lib_automata.Region
import io.github.lib_automata.ScriptAbortException
import io.github.lib_automata.dagger.ScriptScope
import io.github.lib_automata.useUninvalidatedSnap
import io.github.lib_automata.withRegionPattern
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Checks if Support Selection menu is up
 */
fun IFgoAutomataApi.isInSupport(): Boolean =
    locations.support.screenCheckRegion.exists(images[Images.SupportScreen], similarity = 0.85)

fun IFgoAutomataApi.isInventoryFull() = images[Images.InventoryFull] in locations.inventoryFullRegion

/**
 * Script for starting quests, selecting the support and doing battles.
 */
@ScriptScope
class AutoBattle private constructor(
    exitManager: ExitManager,
    private val api: IFgoAutomataApi,
    private val state: BattleState,
    private val battle: Battle,
    private val support: Support,
    private val withdraw: Withdraw,
    private val partySelection: PartySelection,
    private val screenshotDrops: ScreenshotDrops,
    private val connectionRetry: ConnectionRetry,
    private val refill: Refill,
    private val matTracker: MaterialsTracker,
    private val ceDropsTracker: CEDropsTracker,
    private val servantTracker: ServantTracker,
    private val planHolder: BattleRunPlanHolder?,
    @Suppress("UNUSED_PARAMETER") internalCtorMarker: Boolean,
) : EntryPoint(exitManager),
    IFgoAutomataApi by api {
    @Inject
    constructor(
        exitManager: ExitManager,
        api: IFgoAutomataApi,
        state: BattleState,
        battle: Battle,
        support: Support,
        withdraw: Withdraw,
        partySelection: PartySelection,
        screenshotDrops: ScreenshotDrops,
        connectionRetry: ConnectionRetry,
        refill: Refill,
        matTracker: MaterialsTracker,
        ceDropsTracker: CEDropsTracker,
        servantTracker: ServantTracker,
        planHolder: BattleRunPlanHolder,
    ) : this(
        exitManager = exitManager,
        api = api,
        state = state,
        battle = battle,
        support = support,
        withdraw = withdraw,
        partySelection = partySelection,
        screenshotDrops = screenshotDrops,
        connectionRetry = connectionRetry,
        refill = refill,
        matTracker = matTracker,
        ceDropsTracker = ceDropsTracker,
        servantTracker = servantTracker,
        planHolder = planHolder,
        internalCtorMarker = true,
    )

    constructor(
        exitManager: ExitManager,
        api: IFgoAutomataApi,
        state: BattleState,
        battle: Battle,
        support: Support,
        withdraw: Withdraw,
        partySelection: PartySelection,
        screenshotDrops: ScreenshotDrops,
        connectionRetry: ConnectionRetry,
        refill: Refill,
        matTracker: MaterialsTracker,
        ceDropsTracker: CEDropsTracker,
        servantTracker: ServantTracker,
    ) : this(
        exitManager = exitManager,
        api = api,
        state = state,
        battle = battle,
        support = support,
        withdraw = withdraw,
        partySelection = partySelection,
        screenshotDrops = screenshotDrops,
        connectionRetry = connectionRetry,
        refill = refill,
        matTracker = matTracker,
        ceDropsTracker = ceDropsTracker,
        servantTracker = servantTracker,
        planHolder = null,
        internalCtorMarker = false,
    )
    sealed class ExitReason(val cause: Exception? = null) {
        data object Abort : ExitReason()
        class Unexpected(cause: Exception) : ExitReason(cause)
        data object CEGet : ExitReason()
        class LimitCEs(val count: Int) : ExitReason()
        data object FirstClearRewards : ExitReason()
        class LimitMaterials(val count: Int) : ExitReason()
        data object WithdrawDisabled : ExitReason()
        data object APRanOut : ExitReason()
        data object InventoryFull : ExitReason()
        class LimitRuns(val count: Int) : ExitReason()
        data object SupportSelectionManual : ExitReason()
        data object SupportSelectionPreferredNotSet : ExitReason()
        class SkillCommandParseError(cause: Exception) : ExitReason(cause)
        class CardPriorityParseError(val msg: String) : ExitReason()
        data object Paused : ExitReason()
        data object StopAfterThisRun : ExitReason()
        data object OutOfCommandSpells : ExitReason()
    }

    internal class BattleExitException(val reason: ExitReason) : Exception(reason.cause)

    class ExitException(val reason: ExitReason, val state: ExitState) : Exception(reason.cause)

    internal var isContinuing = false

    // for tracking whether the story skip button could be visible in the current screen
    private var storySkipPossible = true

    // for tracking whether to check for servant death and wave transition animations
    private var isInBattle = false

    private var canScreenshotBondCE = false

    private var isQuestClose = false

    // Shortens only the next loop() poll interval (200ms vs 500ms) while chaining post-battle settlement screens.
    private var fastSettlementLoop = false

    // Ensures drop counting and drop screenshots run at most once per quest run even if MatRewards lingers.
    private var dropsProcessedThisRun = false

    // Tracks whether a quest was just selected and neither Support nor Battle has appeared yet,
    // so loop() can recover a late-popping AP refill dialog without falsely triggering elsewhere.
    internal var awaitingPostQuestScreen = false

    // Tracks whether we have positively left Party Confirm (first run) or Support (repeat run)
    // and are waiting for the Battle Attack button (`battle.isIdle()`), enabling low-frequency
    // safe middle-screen taps every 500ms to skip opening cutscenes / Boss intros.
    internal var awaitingBattleEntry = false
    private var battleEntryStartedAtMs: Long = 0L

    var inventoryFullHook: InventoryFullHook? = null

    var betweenRunsCommitHook: BetweenRunsCommitHook? = null
        set(value) {
            field = value
            battle.beforeRunLimitCheckHook = value?.let { hook ->
                { completedRuns, isRepeat -> hook.onBeforeRunLimitCheck(completedRuns, isRepeat) }
            }
        }

    var onMenuScreenObserved: (() -> Unit)? = null

    var modalAndStallHook: ModalAndStallHook? = null

    var pollTiming: BattlePollTiming? = null

    internal var clockMillis: () -> Long = System::currentTimeMillis

    private var lastProgressAtMs: Long = 0L
    private var consecutiveIdlePolls: Int = 0
    private var lastMatchedScreen: String? = null
    private var lastInBattleResultProbeAtMs: Long = Long.MIN_VALUE
    private var lastLoadingOcrProbeAtMs: Long = Long.MIN_VALUE
    private var cachedRepeatButtonRegion: Region? = null

    val currentRunPlan: BattleRunPlan?
        get() = planHolder?.current

    var refillBudgetGuard: ((RefillResourceEnum, Int) -> Boolean)?
        get() = refill.refillBudgetGuard
        set(value) {
            refill.refillBudgetGuard = value
        }

    var onRefillConsumed: ((RefillResourceEnum, Int, Int) -> Unit)?
        get() = refill.onRefillConsumed
        set(value) {
            refill.onRefillConsumed = value
        }

    var onRefillBlocked: ((RefillResourceEnum, String) -> Unit)?
        get() = refill.onRefillBlocked
        set(value) {
            refill.onRefillBlocked = value
        }

    var onStaminaDialogObserved: (() -> Unit)?
        get() = refill.onStaminaDialogObserved
        set(value) {
            refill.onStaminaDialogObserved = value
        }

    private var boundarySeq: Long = 0L

    private fun commitBetweenRuns(isRepeat: Boolean) {
        val hook = betweenRunsCommitHook ?: return
        val seq = ++boundarySeq
        val nextPlan = hook.onNextRunReady(
            boundarySeq = seq,
            completedRuns = state.runs,
            isRepeat = isRepeat,
        ) ?: return
        planHolder?.swapOnScriptThread(nextPlan)
        hook.onNextRunCommitted(boundarySeq = seq, revision = nextPlan.revision)
    }

    override fun script(): Nothing {
        try {
            loop()
        } catch (e: BattleExitException) {
            emitExitTrace(e.reason)
            throw ExitException(e.reason, makeExitState())
        } catch (_: ScriptAbortException) {
            emitExitTrace(ExitReason.Abort)
            throw ExitException(ExitReason.Abort, makeExitState())
        } catch (e: Exception) {
            val reason = ExitReason.Unexpected(e)
            emitExitTrace(reason)
            throw ExitException(reason, makeExitState())
        } finally {
            refill.autoDecrement()
            matTracker.autoDecrement()
            ceDropsTracker.autoDecrement()

            val perServerConfigPref = prefs.selectedServerConfigPref

            // Auto-decrement runs
            if (perServerConfigPref.shouldLimitRuns) {
                perServerConfigPref.limitRuns -= state.runs

                // Turn off run limit when done
                if (perServerConfigPref.limitRuns <= 0) {
                    perServerConfigPref.limitRuns = 1
                    perServerConfigPref.shouldLimitRuns = false
                }
            }

            servantTracker.close()
            state.close()
        }
    }

    override fun pausedStatus() = ExitException(ExitReason.Paused, makeExitState())

    class ExitState(
        val timesRan: Int,
        val runLimit: Int?,
        val timesRefilled: Int,
        val refillLimit: Int,
        val ceDropCount: Int,
        val materials: Map<MaterialEnum, Int>,
        val withdrawCount: Int,
        val totalTime: Duration,
        val averageTimePerRun: Duration,
        val minTurnsPerRun: Int,
        val maxTurnsPerRun: Int,
        val averageTurnsPerRun: Double,
        val timesSqRefilled: Int = 0,
        val refillsByResource: Map<RefillResourceEnum, Int> = emptyMap(),
    )

    private fun makeExitState(): ExitState = ExitState(
        timesRan = state.runs,
        runLimit = if (prefs.selectedServerConfigPref.shouldLimitRuns) {
            prefs.selectedServerConfigPref.limitRuns
        } else {
            null
        },
        timesRefilled = refill.timesRefilled,
        refillLimit = prefs.selectedServerConfigPref.currentAppleCount,
        ceDropCount = ceDropsTracker.count,
        materials = matTracker.farmed,
        withdrawCount = withdraw.count,
        totalTime = state.totalBattleTime,
        averageTimePerRun = state.averageTimePerRun,
        minTurnsPerRun = state.minTurnsPerRun,
        maxTurnsPerRun = state.maxTurnsPerRun,
        averageTurnsPerRun = state.averageTurnsPerRun,
        timesSqRefilled = refill.timesSqRefilled,
        refillsByResource = refill.refillsByResource,
    )

    private val namedLoopScreens: List<Triple<String, () -> Boolean, () -> Unit>> by lazy {
        // Ordered list of (screenName, validator, actor) preserving exact matching priority.
        listOf(
            Triple("connection_retry", { connectionRetry.needsToRetry() }) { connectionRetry.retry() },
            Triple("battle", { battle.isIdle() }) {
                awaitingPostQuestScreen = false
                storySkipPossible = false
                isInBattle = true
                dropsProcessedThisRun = false
                withdraw.withdrewLastRun = false
                pollTiming?.beginTurn()
                battle.performBattle()
                pollTiming?.let { timing ->
                    if (!prefs.gameServer.betterFgo) {
                        val until = timing.afterAttack(
                            revision = currentRunPlan?.revision ?: 0L,
                            stage = state.stage,
                            turn = state.turn,
                            frontline = FieldSlot.list.map { slot ->
                                servantTracker.resolveFrontlineEntityId(slot) ?: "slot:${servantTracker.deployed[slot]?.position}"
                            },
                            attack = battle.attackOrder,
                        )
                        if (until > 0L) emitTrace("farming", "attack_poll_prediction", "slowUntilMs=$until")
                    }
                }
            },
            Triple("menu", { isInMenu() }) { menu() },
            Triple("starting_np", { isStartingNp() }) { skipNp() },
            Triple("bond", { isInBondScreen() }) { handleBondScreen() },
            Triple("result", { isInResult() }) { result() },
            Triple("drops", { isInDropsScreen() }) { dropScreen() },
            Triple("quest_reward", { isInQuestRewardScreen() }) { questReward() },
            Triple("support", { isInSupport() }) { support() },
            Triple("refill", { awaitingPostQuestScreen && refill.isStaminaScreenVisible() }) {
                awaitingPostQuestScreen = false
                refill.refill()
            },
            Triple("repeat", { isRepeatScreen() }) { repeatQuest() },
            Triple("ordeal_out_of_pods", { isInOrdealCallOutOfPodsScreen() }) { ordealCallOutOfPods() },
            Triple("interlude_end", { isInInterludeEndScreen() }) {
                isInBattle = false
                locations.interludeCloseClick.click()
            },
            Triple("withdraw", { withdraw.needsToWithdraw() }) {
                isInBattle = false
                handleWithdrawScreen()
            },
            Triple("story_skip", { needsToStorySkip() }) { skipStory() },
            Triple("friend_request", { isFriendRequestScreen() }) { skipFriendRequestScreen() },
            Triple("bond10_ce", { isBond10CEReward() }) { bond10CEReward() },
            Triple("ce_reward_details", { isCeRewardDetails() }) { ceRewardDetails() },
            Triple("death_animation", { isDeathAnimation() }) { locations.battle.battleSafeMiddleOfScreenClick.click() },
            Triple("rank_up", { isRankUp() }) {
                isInBattle = false
                locations.middleOfScreenClick.click()
            },
            Triple("between_waves", { isBetweenWaves() }) { locations.battle.battleSafeMiddleOfScreenClick.click() },
        )
    }

    /**
     * State-gated screen list used while `isInBattle == true` (P1-5).
     *
     * - Hoists zero-cost full-black `between_waves` (`scriptArea.isBlack()`) ahead of settlement
     *   matches and `npStartedRegion.isBlack()` ahead of `death_animation` (3x `ServantExist`).
     * - Preserves every screen that can appear mid-battle or on battle exit/settlement
     *   (`connection_retry`, `battle`, `starting_np`, `bond`, `result`, `drops`, `quest_reward`,
     *   `withdraw`, `between_waves`, `death_animation`).
     * - Skips impossible pre-battle / post-settlement screens (`menu`, `support`, `repeat`,
     *   `ordeal_out_of_pods`, `interlude_end`, `friend_request`, `bond10_ce`, `ce_reward_details`,
     *   `rank_up`) on regular in-battle polls, while falling back to [namedLoopScreens] every
     *   [NON_BATTLE_IN_BATTLE_FALLBACK_POLLS] consecutive idle polls so manual battle exit still recovers.
     */
    private val inBattleLoopScreens: List<Triple<String, () -> Boolean, () -> Unit>> by lazy {
        val byName = namedLoopScreens.associateBy { it.first }
        val betweenWavesEntry = byName.getValue("between_waves")
        listOf(
            byName.getValue("connection_retry"),
            byName.getValue("battle"),
            byName.getValue("starting_np"),
            Triple("between_waves", { isInBattle && locations.scriptArea.isBlack() }, betweenWavesEntry.third),
            byName.getValue("bond"),
            byName.getValue("result"),
            byName.getValue("drops"),
            byName.getValue("quest_reward"),
            byName.getValue("withdraw"),
            betweenWavesEntry,
            byName.getValue("death_animation"),
        )
    }

    internal fun pollScreensOnce(): Boolean {
        cachedRepeatButtonRegion = null
        val now = clockMillis()
        if (lastProgressAtMs == 0L) {
            lastProgressAtMs = now
        }
        val activeScreens = if (
            isInBattle &&
            (consecutiveIdlePolls == 0 || consecutiveIdlePolls % NON_BATTLE_IN_BATTLE_FALLBACK_POLLS != 0)
        ) {
            inBattleLoopScreens
        } else {
            namedLoopScreens
        }
        var canTapBattleEntry = false
        val matched = useSameSnapIn {
            val found = activeScreens
                .asSequence()
                .firstOrNull { (_, validator, _) -> validator() }
            if (found == null && isBattleEntryTapWindowOpen(now)) {
                canTapBattleEntry = isCurrentSnapSafeForBattleEntryTap()
            }
            found
        }

        pollTiming?.observe(matched?.first)
        if (matched != null) {
            val (screenName, _, actor) = matched
            fastSettlementLoop = false
            consecutiveIdlePolls = 0
            if (screenName == "story_skip" || screenName == "connection_retry") {
                if (awaitingBattleEntry) {
                    battleEntryStartedAtMs = clockMillis()
                }
            } else {
                clearBattleEntryTapWindow()
            }
            // Repeated back-to-back support/connection_retry matches without transitioning
            // to battle or menu do not reset the stall clock so fade loops (Issue #16) are detected.
            val isStuckLoopScreen = (screenName == "support" || screenName == "connection_retry") &&
                lastMatchedScreen == screenName
            if (!isStuckLoopScreen) {
                lastProgressAtMs = clockMillis()
                lastInBattleResultProbeAtMs = Long.MIN_VALUE
                lastLoadingOcrProbeAtMs = Long.MIN_VALUE
                modalAndStallHook?.onScreenProgress(screenName)
            }
            lastMatchedScreen = screenName
            actor.invoke()
            if (!isStuckLoopScreen) {
                // Anchor idle/probe elapsed time to the END of the matched screen's action
                // (e.g. after battle.performBattle() skill casting or support() selection finishes)
                // so normal action duration is never miscounted as post-action idle time.
                lastProgressAtMs = clockMillis()
                lastInBattleResultProbeAtMs = Long.MIN_VALUE
                lastLoadingOcrProbeAtMs = Long.MIN_VALUE
            }
            handleModalStallDirective(screenName)
            return true
        }
        fastSettlementLoop = false
        consecutiveIdlePolls++
        if (tryProactiveUnrecognizedRecovery(now)) {
            pollTiming?.cancel()
            return true
        }
        if (canTapBattleEntry) {
            pollTiming?.cancel()
            locations.battle.battleSafeMiddleOfScreenClick.click()
        }
        handleModalStallDirective(null)
        return false
    }

    /**
     * Read-only single-snapshot probe for normal forward-progress screens used by host
     * modal arbitration auto-recovery (RC-04). Never clicks anything or triggers side effects.
     */
    fun probeNormalScreen(includeSupport: Boolean = true): String? = useSameSnapIn {
        val detected = when {
            battle.isIdle() -> "battle"
            isInMenu() -> "menu"
            isInBondScreen() -> "bond"
            isInResult() -> "result"
            isInDropsScreen() -> "drops"
            isInQuestRewardScreen() -> "quest_reward"
            isRepeatScreen() -> "repeat"
            includeSupport && isInSupport() -> "support"
            isStartingNp() -> "starting_np"
            needsToStorySkip() -> "story_skip"
            isFriendRequestScreen() -> "friend_request"
            isBond10CEReward() -> "bond10_ce"
            isCeRewardDetails() -> "ce_reward_details"
            else -> null
        }
        cachedRepeatButtonRegion = null
        detected
    }

    private fun handleWithdrawScreen() {
        if (prefs.withdrawEnabled) {
            withdraw.withdraw()
            return
        }
        val hook = modalAndStallHook
        val action = hook?.onWithdrawDisabledPrompt()
            ?: throw BattleExitException(ExitReason.WithdrawDisabled)
        applyModalStallAction(hook, action)
    }

    private fun tryProactiveUnrecognizedRecovery(now: Long): Boolean {
        val hook = modalAndStallHook ?: return false
        val elapsedMs = (now - lastProgressAtMs).coerceAtLeast(0L)
        if (isInBattle) {
            // Defer in-battle RC-09 settlement OCR fallback past normal NP + enemy-death animations
            // and throttle repeat probes so normal farming runs incur zero in-battle OCR calls.
            if (consecutiveIdlePolls < RESULT_OCR_PROBE_START_POLLS || elapsedMs < RESULT_OCR_PROBE_START_MS) {
                return false
            }
            if (lastInBattleResultProbeAtMs != Long.MIN_VALUE &&
                now >= lastInBattleResultProbeAtMs &&
                (now - lastInBattleResultProbeAtMs) < RESULT_OCR_PROBE_INTERVAL_MS
            ) {
                return false
            }
            val probe = hook.probeInBattleSettlement(consecutiveIdlePolls, elapsedMs)
            val skippedDarkFrame = hook.consumeLastProbeSkippedDarkFrame()
            // While isInBattle == true, ONLY act on post-battle settlement/result detection (RC-09);
            // ignore PartyConfirmClear and non-settlement probes.
            if (probe != BattleFlowProbeResult.ResultScreenDetected) {
                if (!skippedDarkFrame) {
                    lastInBattleResultProbeAtMs = now
                }
                return false
            }
            val pollsBeforeReset = consecutiveIdlePolls
            clearBattleEntryTapWindow()
            consecutiveIdlePolls = 0
            lastInBattleResultProbeAtMs = Long.MIN_VALUE
            lastLoadingOcrProbeAtMs = Long.MIN_VALUE
            lastProgressAtMs = clockMillis()
            lastMatchedScreen = "result"
            hook.onScreenProgress("result")
            emitTrace(
                category = "farming",
                action = "result_screen_ocr_fallback",
                detail = "source=in_battle_probe,idlePolls=$pollsBeforeReset,elapsedMs=$elapsedMs",
                elapsedMs = elapsedMs,
            )
            result()
            lastProgressAtMs = clockMillis()
            return true
        }

        val isColdStart = lastMatchedScreen == null
        val probe = if (awaitingBattleEntry) {
            // Defer post-Support / post-Party-Confirm loading probes past normal FGO quest loading
            // and throttle repeats while keeping cold-start and non-loading party-confirm fast.
            val loadingElapsedMs = if (battleEntryStartedAtMs > 0L) {
                maxOf(elapsedMs, (now - battleEntryStartedAtMs).coerceAtLeast(0L))
            } else {
                elapsedMs
            }
            if (loadingElapsedMs < LOADING_OCR_PROBE_START_MS) {
                return false
            }
            if (lastLoadingOcrProbeAtMs != Long.MIN_VALUE &&
                now >= lastLoadingOcrProbeAtMs &&
                (now - lastLoadingOcrProbeAtMs) < LOADING_OCR_PROBE_INTERVAL_MS
            ) {
                return false
            }
            val loadingProbe = hook.probeBattleEntryLoading(consecutiveIdlePolls, loadingElapsedMs)
            if (!hook.consumeLastProbeSkippedDarkFrame()) {
                lastLoadingOcrProbeAtMs = now
            }
            loadingProbe
        } else {
            val unrecognizedProbe = hook.probeUnrecognizedScreen(isColdStart, consecutiveIdlePolls, elapsedMs)
            hook.consumeLastProbeSkippedDarkFrame()
            unrecognizedProbe
        }

        return when (probe) {
            BattleFlowProbeResult.None,
            BattleFlowProbeResult.PartyModalStillBlocking,
            -> false
            BattleFlowProbeResult.ResultScreenDetected -> {
                clearBattleEntryTapWindow()
                consecutiveIdlePolls = 0
                lastInBattleResultProbeAtMs = Long.MIN_VALUE
                lastLoadingOcrProbeAtMs = Long.MIN_VALUE
                lastProgressAtMs = clockMillis()
                lastMatchedScreen = "result"
                hook.onScreenProgress("result")
                emitTrace(
                    category = "farming",
                    action = "result_screen_ocr_fallback",
                    detail = "source=loop_probe,isColdStart=$isColdStart",
                )
                result()
                lastProgressAtMs = clockMillis()
                true
            }
            BattleFlowProbeResult.PartyConfirmClear -> {
                clearBattleEntryTapWindow()
                consecutiveIdlePolls = 0
                lastInBattleResultProbeAtMs = Long.MIN_VALUE
                lastLoadingOcrProbeAtMs = Long.MIN_VALUE
                lastProgressAtMs = clockMillis()
                lastMatchedScreen = "party_confirm"
                hook.onScreenProgress("party_confirm")
                emitTrace(
                    category = "farming",
                    action = "party_confirm_detected",
                    detail = "source=loop_probe,isColdStart=$isColdStart",
                )
                enterQuestFromPartyConfirm()
                lastProgressAtMs = clockMillis()
                true
            }
            BattleFlowProbeResult.DismissedPartyModal -> {
                clearBattleEntryTapWindow()
                consecutiveIdlePolls = 0
                lastInBattleResultProbeAtMs = Long.MIN_VALUE
                lastLoadingOcrProbeAtMs = Long.MIN_VALUE
                lastProgressAtMs = clockMillis()
                lastMatchedScreen = "party_confirm_modal"
                hook.onScreenProgress("party_confirm_modal")
                emitTrace(
                    category = "farming",
                    action = "party_restriction_modal_dismissed",
                    detail = "source=loop_probe,isColdStart=$isColdStart",
                )
                MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                when (hook.probePartyConfirmOrModal(dismissKnownModals = true)) {
                    BattleFlowProbeResult.PartyConfirmClear -> enterQuestFromPartyConfirm()
                    BattleFlowProbeResult.DismissedPartyModal -> {
                        MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                        if (hook.probePartyConfirmOrModal(dismissKnownModals = false) == BattleFlowProbeResult.PartyConfirmClear) {
                            enterQuestFromPartyConfirm()
                        }
                    }
                    BattleFlowProbeResult.DismissedMissingSupportModal -> {
                        MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                    }
                    BattleFlowProbeResult.ResultScreenDetected -> result()
                    BattleFlowProbeResult.None,
                    BattleFlowProbeResult.PartyModalStillBlocking,
                    -> Unit
                }
                lastProgressAtMs = clockMillis()
                true
            }
            BattleFlowProbeResult.DismissedMissingSupportModal -> {
                clearBattleEntryTapWindow()
                consecutiveIdlePolls = 0
                lastInBattleResultProbeAtMs = Long.MIN_VALUE
                lastLoadingOcrProbeAtMs = Long.MIN_VALUE
                lastProgressAtMs = clockMillis()
                lastMatchedScreen = "missing_support_modal"
                hook.onScreenProgress("missing_support_modal")
                emitTrace(
                    category = "farming",
                    action = "missing_support_modal_dismissed",
                    detail = "source=loop_probe",
                )
                MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                lastProgressAtMs = clockMillis()
                true
            }
        }
    }

    private fun enterQuestFromPartyConfirm() {
        awaitingPostQuestScreen = false
        canScreenshotBondCE = false
        val started = startQuest(
            verifyExit = true,
            checkTemplateCloseModal = true,
        )
        if (!started) return
        waitForFirstRunBattleLoad()
    }

    private fun handleModalStallDirective(matchedScreen: String?) {
        val hook = modalAndStallHook ?: return
        val elapsedMs = (clockMillis() - lastProgressAtMs).coerceAtLeast(0L)
        val action = hook.onPollTick(matchedScreen, consecutiveIdlePolls, elapsedMs)
        applyModalStallAction(hook, action)
    }

    private fun applyModalStallAction(hook: ModalAndStallHook, action: ModalStallAction) {
        when (action) {
            ModalStallAction.Continue -> {
                if (hook.consumeArbitrationResolved()) {
                    pollTiming?.cancel()
                    lastProgressAtMs = clockMillis()
                    consecutiveIdlePolls = 0
                    lastInBattleResultProbeAtMs = Long.MIN_VALUE
                    lastLoadingOcrProbeAtMs = Long.MIN_VALUE
                    lastMatchedScreen = null
                }
            }
            ModalStallAction.PauseForArbitration -> {
                throw BattleExitException(ExitReason.Paused)
            }
            ModalStallAction.RetrySupport -> {
                hook.consumeArbitrationResolved()
                pollTiming?.cancel()
                lastProgressAtMs = clockMillis()
                consecutiveIdlePolls = 0
                lastInBattleResultProbeAtMs = Long.MIN_VALUE
                lastLoadingOcrProbeAtMs = Long.MIN_VALUE
                lastMatchedScreen = null
                if (isInSupport()) {
                    support()
                }
            }
            ModalStallAction.WithdrawBattle -> {
                hook.consumeArbitrationResolved()
                pollTiming?.cancel()
                lastProgressAtMs = clockMillis()
                consecutiveIdlePolls = 0
                lastInBattleResultProbeAtMs = Long.MIN_VALUE
                lastLoadingOcrProbeAtMs = Long.MIN_VALUE
                lastMatchedScreen = null
                if (withdraw.needsToWithdraw()) {
                    withdraw.withdraw(force = true)
                } else {
                    throw BattleExitException(ExitReason.WithdrawDisabled)
                }
            }
        }
    }

    private fun loop(): Nothing {
        // Loop through SCREENS until a Validator returns true
        while (true) {
            pollScreensOnce()

            val timing = pollTiming
            if (fastSettlementLoop) {
                SETTLEMENT_LOOP_WAIT_MS.milliseconds.wait()
            } else if (timing != null) {
                val normal = (DEFAULT_LOOP_WAIT_MS * prefs.platformPrefs.waitMultiplier).toLong()
                timing.nextWaitMs(normal).milliseconds.wait(applyMultiplier = false)
            } else {
                DEFAULT_LOOP_WAIT_MS.milliseconds.wait()
            }
        }
    }

    /**
     *  Checks if in menu.png is on the screen, indicating that a quest can be chosen.
     */
    private fun isInMenu() = images[Images.Menu] in locations.menuScreenRegion

    /**
     * Resets the battle state, clicks on the quest and refills the AP if needed.
     */
    internal fun menu() {
        // In case the repeat loop breaks and we end up in menu (like withdrawing from quests)
        isInBattle = false
        cachedRepeatButtonRegion = null
        awaitingPostQuestScreen = false
        clearBattleEntryTapWindow()
        isContinuing = false
        dropsProcessedThisRun = false

        if (isQuestClose) {
            // Ordeal Call
            isQuestClose = false
            throw BattleExitException(ExitReason.LimitRuns(state.runs))
        }

        val withdrewBeforeMenu = withdraw.withdrewLastRun
        withdraw.withdrewLastRun = false
        val hadCompletedBattle = state.stage != -1

        battle.resetState(isRepeat = false)

        if (hadCompletedBattle && !withdrewBeforeMenu) {
            commitBetweenRuns(isRepeat = false)
        }

        showRefillsAndRunsMessage()

        runCatching { onMenuScreenObserved?.invoke() }

        // Click uppermost quest
        locations.menuSelectQuestClick.click()

        afterSelectingQuest()
    }

    /**
     * Checks if the Quest Completed screen is up. This can be one of many screens:
     * - Bond point distribution
     * - Bond level up
     * - Master EXP gains
     * - Dropped materials
     * - Master Level or Mystic Codes level ups
     *
     * All screens need to be included in case of getting stuck in one of them because of lags or
     * too few clicks.
     */
    private fun isInResult(): Boolean {
        val cases = sequenceOf(
            images[Images.Result] to locations.resultScreenRegion,
            images[Images.MasterLevelUp] to locations.resultMasterLvlUpRegion,
            images[Images.MasterExp] to locations.resultMasterExpRegion,
        )

        return cases.any { (image, region) -> image in region }
    }

    private fun isInBondScreen() = images[Images.Bond] in locations.resultBondRegion

    private fun handleBondScreen() {
        canScreenshotBondCE = true

        if (prefs.screenshotBond) {
            screenshotDrops.screenshotBond()
            messages.notify(ScriptNotify.BondLevelUp)
            0.5.seconds.wait()
        }

        result()
    }

    private fun isBond10CEReward() =
        locations.resultCeRewardRegion.exists(images[Images.Bond10Reward], similarity = 0.75)

    /**
     * It seems like we need to click on CE (center of screen) to accept them
     */
    private fun bond10CEReward() {
        isInBattle = false
        if (prefs.screenshotBond && canScreenshotBondCE) {
            screenshotDrops.screenshotBond()
            0.5.seconds.wait()
            canScreenshotBondCE = false
        }

        locations.scriptArea.center.click()
        fastSettlementLoop = true
    }

    private fun isCeRewardDetails() = images[Images.CEDetails] in locations.resultCeRewardDetailsRegion

    private fun isDeathAnimation() = isInBattle && FieldSlot.list
        .map { locations.battle.servantPresentRegion(it) }
        .count { it.exists(images[Images.ServantExist], similarity = 0.70) } in 1..2

    private fun ceRewardDetails() {
        isInBattle = false
        if (prefs.stopOnCEGet) {
            // Count the current run
            state.nextRun()

            throw BattleExitException(ExitReason.CEGet)
        } else {
            messages.notify(ScriptNotify.CEGet)
        }

        locations.resultCeRewardCloseClick.click()
    }

    /**
     * Clicks through the reward screens.
     */
    internal fun result() {
        isInBattle = false
        cachedRepeatButtonRegion = null
        clearBattleEntryTapWindow()
        if (prefs.screenshotBond) {
            locations.resultClick.click(times = 5)
        } else {
            // 8 + 7 strategy (same 15-click cap): pay at most one extra clickWaitTime on slow devices
            // while stopping early when Drops/Repeat/Friend already appears after the first 8 clicks.
            locations.resultClick.click(times = RESULT_FIRST_BATCH_CLICKS)
            val nextScreenReady = useSameSnapIn {
                isInDropsScreen() || isRepeatScreen() || isFriendRequestScreen()
            }
            if (!nextScreenReady) {
                locations.resultClick.click(times = RESULT_SECOND_BATCH_CLICKS)
            }
        }
        storySkipPossible = true
        fastSettlementLoop = true
    }

    private fun isInDropsScreen() = images[Images.MatRewards] in locations.resultMatRewardsRegion

    internal fun dropScreen() {
        isInBattle = false
        canScreenshotBondCE = false

        if (!dropsProcessedThisRun) {
            api.useUninvalidatedSnap {
                ceDropsTracker.lookForCEDrops()
                matTracker.parseMaterials()
            }
            screenshotDrops.screenshotDrops()
            dropsProcessedThisRun = true
        }

        locations.resultMatRewardsRegion.click()
        fastSettlementLoop = true
    }

    private fun isInOrdealCallConfirmPodUseScreen(): Boolean =
        findImage(locations.ordealCallConfirmPodUseRegion, Images.StartQuest)

    private fun isInOrdealCallOutOfPodsScreen(): Boolean = findImage(locations.ordealCallOutOfPodsRegion, Images.Close)

    private fun ordealCallOutOfPods() {
        isInBattle = false
        locations.ordealCallOutOfPodsClick.click()

        isQuestClose = true
        // Count the current run
        state.nextRun()
    }

    private fun findRepeatButton(): Match? {
        var match = locations.continueRegion.find(images[Images.Repeat])

        // for TranslateFGO where the Repeat button is in English
        if (match == null && prefs.gameServer is GameServer.Jp) {
            match = locations.continueRegion.find(images[Images.Repeat, GameServers.default])
        }
        cachedRepeatButtonRegion = match?.region
        return match
    }

    private fun isRepeatScreen() = findRepeatButton() != null

    internal fun repeatQuest() {
        // Needed to show we don't need to enter the "StartQuest" function
        isInBattle = false
        awaitingPostQuestScreen = false
        clearBattleEntryTapWindow()
        isContinuing = true
        storySkipPossible = false
        dropsProcessedThisRun = false

        val cachedRegion = cachedRepeatButtonRegion
        cachedRepeatButtonRegion = null

        val withdrewBeforeRepeat = withdraw.withdrewLastRun
        withdraw.withdrewLastRun = false
        val hadCompletedBattle = state.stage != -1

        // Pressing Continue option after completing a quest, resetting the state as would occur in "Menu" function
        battle.resetState(isRepeat = true)

        val continueButtonRegion = cachedRegion
            ?: findRepeatButton()?.region
            ?: return
        cachedRepeatButtonRegion = null

        if (hadCompletedBattle && !withdrewBeforeRepeat) {
            commitBetweenRuns(isRepeat = true)
        }

        continueButtonRegion.click()

        showRefillsAndRunsMessage()

        // If Stamina is empty, follow same protocol as is in "Menu" function Auto refill.
        afterSelectingQuest()
    }

    private fun isFriendRequestScreen() = images[Images.SupportExtra] in locations.resultFriendRequestRegion

    private fun skipFriendRequestScreen() {
        isInBattle = false
        // Friend request dialogue. Appears when non-friend support was selected this battle. Ofc it's defaulted not sending request.
        locations.resultFriendRequestRejectClick.click()
        fastSettlementLoop = true
    }

    private fun isInInterludeEndScreen() = images[Images.Close] in locations.interludeEndScreenClose

    /**
     * Checks if FGO is on the quest reward screen for Mana Prisms, SQ, ...
     */
    private fun isInQuestRewardScreen() = images[Images.QuestReward] in locations.resultQuestRewardRegion

    /**
     * Handles the quest rewards screen.
     */
    private fun questReward() {
        isInBattle = false
        if (prefs.stopOnFirstClearRewards) {
            // Count the current run
            state.nextRun()

            throw BattleExitException(ExitReason.FirstClearRewards)
        }

        locations.resultClick.click()
        fastSettlementLoop = true
    }

    // Selections Support option
    fun support() {
        isInBattle = false
        cachedRepeatButtonRegion = null
        awaitingPostQuestScreen = false
        clearBattleEntryTapWindow()
        canScreenshotBondCE = false

        support.selectSupport()

        if (!isContinuing) {
            // Low-burden early-exit with progressive backoff up to 6.0s safety ceiling
            // (at most 5 captures across 6.0s on blank screens, well under FgaScriptSessionTest captureLimit=16).
            // Normal parties early-exit via SelectedParty; restricted/Grand parties (「受限」) and blocking
            // notice modals (「编制限制」) / missing-support error modals (「该支援角色不存在。」) early-exit
            // via modalAndStallHook / centered Images.Close detection instead of stalling for 6s.
            var partyElapsedMs = 0L
            var stillInSupport = false
            var unexpectedScreen = false
            var missingSupportDismissed = false
            var sawTemplateCloseModal = false
            var sawCleanSelectedParty = false
            var sawHookPartyConfirm = false
            var sawHookModalDismissed = false
            var lastPartyOcrProbeAtElapsedMs = Long.MIN_VALUE
            val partyReady = waitUntilOrTimeout(
                minWaitMs = FIRST_RUN_PARTY_MIN_WAIT_MS,
                maxWaitMs = FIRST_RUN_PARTY_MAX_WAIT_MS,
                pollIntervalsMs = FIRST_RUN_PARTY_POLL_INTERVALS_MS,
                maxIterations = FIRST_RUN_PARTY_MAX_ITERATIONS,
                onElapsed = { partyElapsedMs = it },
            ) {
                var templateMatched = false
                useSameSnapIn {
                    val inSupport = isInSupport()
                    stillInSupport = inSupport
                    if (inSupport) {
                        unexpectedScreen = false
                        sawTemplateCloseModal = false
                        sawCleanSelectedParty = false
                        templateMatched = false
                    } else if (images[Images.SelectedParty] in locations.selectedPartyRegion) {
                        unexpectedScreen = false
                        sawTemplateCloseModal = isPartyConfirmBlockingCloseTemplateVisible()
                        sawCleanSelectedParty = !sawTemplateCloseModal
                        templateMatched = true
                    } else if (isPartyConfirmBlockingCloseTemplateVisible()) {
                        unexpectedScreen = false
                        sawTemplateCloseModal = true
                        sawCleanSelectedParty = false
                        templateMatched = true
                    } else {
                        unexpectedScreen = connectionRetry.needsToRetry() ||
                            battle.isIdle() ||
                            isInMenu() ||
                            needsToStorySkip()
                        sawTemplateCloseModal = false
                        sawCleanSelectedParty = false
                        templateMatched = unexpectedScreen
                    }
                }
                val hook = modalAndStallHook
                val canProbeOcr = hook != null && (
                    lastPartyOcrProbeAtElapsedMs == Long.MIN_VALUE ||
                        (partyElapsedMs - lastPartyOcrProbeAtElapsedMs) >= FIRST_RUN_PARTY_OCR_PROBE_INTERVAL_MS
                    )
                if (templateMatched || stillInSupport || !canProbeOcr) {
                    templateMatched
                } else {
                    when (hook.probePartyConfirmOrModal(dismissKnownModals = true)) {
                        BattleFlowProbeResult.PartyConfirmClear -> {
                            sawHookPartyConfirm = true
                            true
                        }
                        BattleFlowProbeResult.DismissedPartyModal -> {
                            sawHookModalDismissed = true
                            true
                        }
                        BattleFlowProbeResult.PartyModalStillBlocking -> {
                            sawTemplateCloseModal = true
                            true
                        }
                        BattleFlowProbeResult.DismissedMissingSupportModal -> {
                            missingSupportDismissed = true
                            unexpectedScreen = true
                            true
                        }
                        BattleFlowProbeResult.None,
                        BattleFlowProbeResult.ResultScreenDetected,
                        -> {
                            if (!hook.consumeLastProbeSkippedDarkFrame()) {
                                lastPartyOcrProbeAtElapsedMs = partyElapsedMs
                            }
                            false
                        }
                    }
                }
            }
            if (missingSupportDismissed) {
                emitTrace(
                    category = "farming",
                    action = "missing_support_modal_dismissed",
                    detail = "source=first_run_party_wait,elapsedMs=$partyElapsedMs",
                    elapsedMs = partyElapsedMs,
                )
                MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                return
            }
            if (unexpectedScreen || (!partyReady && stillInSupport)) {
                emitTrace(
                    category = "farming",
                    action = "first_run_party_aborted",
                    detail = "elapsedMs=$partyElapsedMs,stillInSupport=$stillInSupport,unexpectedScreen=$unexpectedScreen",
                    elapsedMs = partyElapsedMs,
                    isSevere = true,
                )
                return
            }
            if (!partyReady) {
                emitTrace(
                    category = "farming",
                    action = "first_run_party_timeout",
                    detail = "elapsedMs=$partyElapsedMs",
                    elapsedMs = partyElapsedMs,
                    isSevere = true,
                )
            }
            if (sawHookModalDismissed) {
                emitTrace(
                    category = "farming",
                    action = "party_restriction_modal_dismissed",
                    detail = "source=first_run_party_wait,elapsedMs=$partyElapsedMs",
                    elapsedMs = partyElapsedMs,
                )
                MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
            }

            val startedQuest = startQuest(
                verifyExit = modalAndStallHook != null || sawHookPartyConfirm || sawHookModalDismissed || sawTemplateCloseModal,
                checkTemplateCloseModal = sawTemplateCloseModal,
                skipInitialModalProbe = sawCleanSelectedParty || sawHookPartyConfirm,
                hadSelectedPartyTemplate = sawCleanSelectedParty,
            )
            if (!startedQuest) {
                return
            }

            waitForFirstRunBattleLoad()
        } else {
            // Repeat quests skip Party Selection and transition directly from Support to Battle;
            // exit as soon as the Support screen fades out (progressive backoff up to 3.5s safety ceiling).
            var repeatElapsedMs = 0L
            val supportFaded = waitUntilOrTimeout(
                minWaitMs = REPEAT_SUPPORT_MIN_WAIT_MS,
                maxWaitMs = REPEAT_SUPPORT_MAX_WAIT_MS,
                pollIntervalsMs = REPEAT_SUPPORT_POLL_INTERVALS_MS,
                maxIterations = REPEAT_SUPPORT_MAX_ITERATIONS,
                onElapsed = { repeatElapsedMs = it },
            ) { !isInSupport() }
            if (supportFaded) {
                beginBattleEntryTapWindow()
            } else {
                emitTrace(
                    category = "farming",
                    action = "repeat_support_timeout",
                    detail = "elapsedMs=$repeatElapsedMs",
                    elapsedMs = repeatElapsedMs,
                    isSevere = true,
                )
            }
        }
    }

    /**
     * Checks if the SKIP button exists on the screen.
     */
    private fun needsToStorySkip() = prefs.storySkip && storySkipPossible &&
        locations.menuStorySkipRegion.exists(images[Images.StorySkip], similarity = 0.7)

    private fun skipStory() {
        locations.menuStorySkipClick.click()
        0.5.seconds.wait()
        locations.menuStorySkipYesClick.click()
    }

    /**
     * Checks if BetterFGO is running and an NP is starting.
     */
    private fun isStartingNp() = prefs.gameServer.betterFgo && locations.npStartedRegion.isWhite()

    /**
     * Black screen probably means we're between waves.
     */
    private fun isBetweenWaves() = isInBattle && locations.npStartedRegion.isBlack()

    /**
     * Taps in the center a few times to trigger NP skip in BetterFGO.
     */
    private fun skipNp() {
        0.6.seconds.wait()
        locations.battle.battleSafeMiddleOfScreenClick.click(10)
    }

    private fun isRankUp() = images[Images.RankUp] in locations.rankUpRegion

    private enum class ModalClearStatus {
        Clear,
        AbortedMissingSupport,
        StillBlocked,
    }

    private enum class PostStartQuestState {
        LeftPartyConfirm,
        StillOnClearPartyConfirm,
        DismissedModalNeedsRetry,
        StillBlockedByModal,
        AbortedMissingSupport,
    }

    private enum class PartyPriorOutcome {
        Ok,
        AbortedMissingSupport,
        BlockedByModal,
    }

    internal fun partyConfirmCloseModalRegion(): Region {
        val centerX = locations.scriptArea.center.x
        return Region(centerX - 220, 1080, 440, 220)
    }

    private fun findPartyConfirmBlockingCloseMatch(): Match? =
        partyConfirmCloseModalRegion().find(images[Images.Close], similarity = PARTY_CONFIRM_CLOSE_MODAL_SIMILARITY)

    internal fun isPartyConfirmBlockingCloseTemplateVisible(): Boolean {
        if (isInOrdealCallOutOfPodsScreen() ||
            isInventoryFull() ||
            refill.isStaminaScreenVisible() ||
            withdraw.needsToWithdraw()
        ) {
            return false
        }
        return findPartyConfirmBlockingCloseMatch() != null
    }

    private fun dismissPartyConfirmModals(
        checkTemplateCloseModal: Boolean,
        onAnyDismissed: () -> Unit = {},
    ): ModalClearStatus {
        val hook = modalAndStallHook
        if (hook == null && !checkTemplateCloseModal) {
            return ModalClearStatus.Clear
        }
        for (attempt in 1..MAX_PARTY_MODAL_DISMISS_ATTEMPTS) {
            var dismissedThisAttempt = false
            var blockedThisAttempt = false

            if (hook != null) {
                when (hook.probePartyConfirmOrModal(dismissKnownModals = true)) {
                    BattleFlowProbeResult.DismissedMissingSupportModal -> {
                        emitTrace(
                            category = "farming",
                            action = "missing_support_modal_dismissed",
                            detail = "source=start_quest,attempt=$attempt",
                        )
                        MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                        return ModalClearStatus.AbortedMissingSupport
                    }
                    BattleFlowProbeResult.DismissedPartyModal -> {
                        emitTrace(
                            category = "farming",
                            action = "party_restriction_modal_dismissed",
                            detail = "source=start_quest,attempt=$attempt",
                        )
                        dismissedThisAttempt = true
                        onAnyDismissed()
                        MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                    }
                    BattleFlowProbeResult.PartyModalStillBlocking -> {
                        blockedThisAttempt = true
                        val templateClick = useSameSnapIn {
                            if (isInOrdealCallOutOfPodsScreen() ||
                                isInventoryFull() ||
                                refill.isStaminaScreenVisible() ||
                                withdraw.needsToWithdraw()
                            ) {
                                null
                            } else {
                                findPartyConfirmBlockingCloseMatch()
                            }
                        }
                        if (templateClick != null) {
                            templateClick.region.center.click()
                            emitTrace(
                                category = "farming",
                                action = "party_restriction_modal_dismissed",
                                detail = "source=template_fallback,attempt=$attempt",
                            )
                            dismissedThisAttempt = true
                            blockedThisAttempt = false
                            onAnyDismissed()
                            MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                        }
                    }
                    BattleFlowProbeResult.PartyConfirmClear -> {
                        return ModalClearStatus.Clear
                    }
                    BattleFlowProbeResult.None,
                    BattleFlowProbeResult.ResultScreenDetected,
                    -> Unit
                }
            }

            if (!dismissedThisAttempt && !blockedThisAttempt && checkTemplateCloseModal) {
                val templateMatch = useSameSnapIn {
                    if (isInOrdealCallOutOfPodsScreen() ||
                        isInventoryFull() ||
                        refill.isStaminaScreenVisible() ||
                        withdraw.needsToWithdraw()
                    ) {
                        null
                    } else {
                        findPartyConfirmBlockingCloseMatch()
                    }
                }
                if (templateMatch != null) {
                    templateMatch.region.center.click()
                    emitTrace(
                        category = "farming",
                        action = "party_restriction_modal_dismissed",
                        detail = "source=template_close,attempt=$attempt",
                    )
                    dismissedThisAttempt = true
                    onAnyDismissed()
                    MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                }
            }

            if (!dismissedThisAttempt && !blockedThisAttempt) {
                return ModalClearStatus.Clear
            }
            if (attempt == MAX_PARTY_MODAL_DISMISS_ATTEMPTS) {
                // Re-check once after the final dismissal wait to see if the screen is now clear.
                val stillBlocked = if (hook != null) {
                    when (hook.probePartyConfirmOrModal(dismissKnownModals = false)) {
                        BattleFlowProbeResult.PartyModalStillBlocking,
                        BattleFlowProbeResult.DismissedPartyModal,
                        -> true
                        BattleFlowProbeResult.DismissedMissingSupportModal -> return ModalClearStatus.AbortedMissingSupport
                        else -> false
                    }
                } else {
                    checkTemplateCloseModal && useSameSnapIn { isPartyConfirmBlockingCloseTemplateVisible() }
                }
                if (stillBlocked) {
                    emitTrace(
                        category = "farming",
                        action = "party_confirm_modal_dismiss_failed",
                        detail = "attempts=$attempt",
                        isSevere = true,
                    )
                    return ModalClearStatus.StillBlocked
                }
                return ModalClearStatus.Clear
            }
        }
        return ModalClearStatus.Clear
    }

    private fun checkPostStartQuestState(hadSelectedPartyTemplate: Boolean = false): PostStartQuestState {
        var leftViaTemplate = false
        var blockedViaTemplate = false
        var stillSelectedParty = false
        useSameSnapIn {
            leftViaTemplate = battle.isIdle() ||
                needsToStorySkip() ||
                connectionRetry.needsToRetry() ||
                isInSupport() ||
                isInMenu()
            if (!leftViaTemplate) {
                blockedViaTemplate = isPartyConfirmBlockingCloseTemplateVisible()
                if (!blockedViaTemplate) {
                    stillSelectedParty = images[Images.SelectedParty] in locations.selectedPartyRegion
                }
            }
        }
        if (leftViaTemplate) return PostStartQuestState.LeftPartyConfirm
        // On normal quests where SelectedParty was positively visible before clicking Start Quest,
        // SelectedParty vanishing with no blocking Close modal proves we transitioned into loading
        // without needing an expensive full-frame PaddleOCR scan on the Tips/Loading screen.
        if (hadSelectedPartyTemplate && !stillSelectedParty && !blockedViaTemplate) {
            return PostStartQuestState.LeftPartyConfirm
        }

        val hook = modalAndStallHook
        if (hook != null) {
            return when (hook.probePartyConfirmOrModal(dismissKnownModals = true)) {
                BattleFlowProbeResult.DismissedMissingSupportModal -> {
                    emitTrace(
                        category = "farming",
                        action = "missing_support_modal_dismissed",
                        detail = "source=post_start_quest",
                    )
                    MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                    PostStartQuestState.AbortedMissingSupport
                }
                BattleFlowProbeResult.DismissedPartyModal -> {
                    emitTrace(
                        category = "farming",
                        action = "party_restriction_modal_dismissed",
                        detail = "source=post_start_quest",
                    )
                    MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                    PostStartQuestState.DismissedModalNeedsRetry
                }
                BattleFlowProbeResult.PartyModalStillBlocking -> PostStartQuestState.StillBlockedByModal
                BattleFlowProbeResult.PartyConfirmClear -> PostStartQuestState.StillOnClearPartyConfirm
                BattleFlowProbeResult.None,
                BattleFlowProbeResult.ResultScreenDetected,
                -> when {
                    blockedViaTemplate -> PostStartQuestState.StillBlockedByModal
                    stillSelectedParty -> PostStartQuestState.StillOnClearPartyConfirm
                    else -> PostStartQuestState.LeftPartyConfirm
                }
            }
        }
        return when {
            blockedViaTemplate -> PostStartQuestState.StillBlockedByModal
            stillSelectedParty -> PostStartQuestState.StillOnClearPartyConfirm
            else -> PostStartQuestState.LeftPartyConfirm
        }
    }

    private fun beginBattleEntryTapWindow() {
        awaitingBattleEntry = true
        battleEntryStartedAtMs = clockMillis()
        lastLoadingOcrProbeAtMs = Long.MIN_VALUE
    }

    private fun clearBattleEntryTapWindow() {
        awaitingBattleEntry = false
        battleEntryStartedAtMs = 0L
        lastLoadingOcrProbeAtMs = Long.MIN_VALUE
    }

    private fun isBattleEntryTapWindowOpen(nowMs: Long): Boolean {
        if (!awaitingBattleEntry) return false
        val started = battleEntryStartedAtMs
        if (started == 0L) {
            battleEntryStartedAtMs = nowMs
            return true
        }
        val elapsed = (nowMs - started).coerceAtLeast(0L)
        if (elapsed >= BATTLE_ENTRY_TAP_MAX_WINDOW_MS) {
            clearBattleEntryTapWindow()
            return false
        }
        return true
    }

    /**
     * Guard invoked inside an existing `useSameSnapIn` block before tapping during battle entry.
     * Ensures we never tap on a pitch-black loading fade/blank frame, Party Confirm, or blocking modal.
     */
    private fun isCurrentSnapSafeForBattleEntryTap(): Boolean {
        if (locations.scriptArea.isBlack()) return false
        return isCurrentSnapSafeForBattleEntryTapNoBlackCheck()
    }

    private fun isCurrentSnapSafeForBattleEntryTapNoBlackCheck(): Boolean {
        if (images[Images.SelectedParty] in locations.selectedPartyRegion) return false
        if (isPartyConfirmBlockingCloseTemplateVisible()) return false
        if (refill.isStaminaScreenVisible()) return false
        if (isInventoryFull()) return false
        if (isInOrdealCallOutOfPodsScreen()) return false
        if (withdraw.needsToWithdraw()) return false
        return true
    }

    private fun waitForFirstRunBattleLoad() {
        // Wait timer till battle Attack button (`battle.isIdle()`) appears (up to 16.0s safety ceiling,
        // accommodating long Boss intro banners such as Cosmos Tree M Spectrum > 8s without false timeouts).
        // On non-black rendered loading/cutscene frames where no pre-battle UI/modal is present, taps
        // `battleSafeMiddleOfScreenClick` every 500ms to skip opening cutscenes & intros until Attack appears.
        // Pure pitch-black frames stay on low-capture progressive backoff (max 6 captures, 0 taps).
        beginBattleEntryTapWindow()

        var battleLoadElapsedMs = 0L
        var recoveredViaHook = false
        var matchedBattleOrKnown = false
        var sawNonBlackFrame = false
        var blackPollIndex = 0
        var lastModalProbeAtElapsedMs = -FIRST_RUN_BATTLE_LOAD_MODAL_PROBE_INTERVAL_MS

        if (FIRST_RUN_BATTLE_LOAD_MIN_WAIT_MS > 0L) {
            FIRST_RUN_BATTLE_LOAD_MIN_WAIT_MS.milliseconds.wait(applyMultiplier = true)
            battleLoadElapsedMs = FIRST_RUN_BATTLE_LOAD_MIN_WAIT_MS
        }

        var iterations = 0
        while (iterations < FIRST_RUN_BATTLE_LOAD_MAX_TOTAL_ITERATIONS && battleLoadElapsedMs < FIRST_RUN_BATTLE_LOAD_MAX_WAIT_MS) {
            iterations++
            var battleIdle = false
            var storySkip = false
            var retryNeeded = false
            var returnedToPreBattle = false
            var pitchBlack = false
            var safeToTap = false

            useSameSnapIn {
                battleIdle = battle.isIdle()
                storySkip = needsToStorySkip()
                retryNeeded = connectionRetry.needsToRetry()
                if (!battleIdle && !storySkip && !retryNeeded) {
                    returnedToPreBattle = isInSupport() || isInMenu()
                    if (!returnedToPreBattle) {
                        pitchBlack = locations.scriptArea.isBlack()
                        if (!pitchBlack) {
                            sawNonBlackFrame = true
                            safeToTap = isCurrentSnapSafeForBattleEntryTapNoBlackCheck()
                        }
                    }
                }
            }

            if (battleIdle) {
                clearBattleEntryTapWindow()
                matchedBattleOrKnown = true
                break
            }
            if (storySkip || retryNeeded) {
                matchedBattleOrKnown = true
                break
            }
            if (returnedToPreBattle) {
                clearBattleEntryTapWindow()
                matchedBattleOrKnown = true
                break
            }

            if (modalAndStallHook != null &&
                !pitchBlack &&
                battleLoadElapsedMs >= FIRST_RUN_BATTLE_LOAD_MODAL_PROBE_MIN_MS &&
                battleLoadElapsedMs - lastModalProbeAtElapsedMs >= FIRST_RUN_BATTLE_LOAD_MODAL_PROBE_INTERVAL_MS
            ) {
                lastModalProbeAtElapsedMs = battleLoadElapsedMs
                when (modalAndStallHook?.probePartyConfirmOrModal(dismissKnownModals = true)) {
                    BattleFlowProbeResult.DismissedMissingSupportModal -> {
                        emitTrace(
                            category = "farming",
                            action = "missing_support_modal_dismissed",
                            detail = "source=battle_load_wait,elapsedMs=$battleLoadElapsedMs",
                            elapsedMs = battleLoadElapsedMs,
                        )
                        clearBattleEntryTapWindow()
                        MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                        recoveredViaHook = true
                        break
                    }
                    BattleFlowProbeResult.DismissedPartyModal -> {
                        emitTrace(
                            category = "farming",
                            action = "party_restriction_modal_dismissed",
                            detail = "source=battle_load_wait,elapsedMs=$battleLoadElapsedMs",
                            elapsedMs = battleLoadElapsedMs,
                        )
                        clearBattleEntryTapWindow()
                        MODAL_DISMISS_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                        recoveredViaHook = true
                        break
                    }
                    BattleFlowProbeResult.PartyConfirmClear -> {
                        emitTrace(
                            category = "farming",
                            action = "battle_load_still_on_party_confirm",
                            detail = "elapsedMs=$battleLoadElapsedMs",
                            elapsedMs = battleLoadElapsedMs,
                            isSevere = true,
                        )
                        clearBattleEntryTapWindow()
                        recoveredViaHook = true
                        break
                    }
                    else -> Unit
                }
            }

            val remainingMs = FIRST_RUN_BATTLE_LOAD_MAX_WAIT_MS - battleLoadElapsedMs
            if (remainingMs <= 0L) break

            val stepMs = when {
                safeToTap -> {
                    locations.battle.battleSafeMiddleOfScreenClick.click()
                    BATTLE_ENTRY_TAP_INTERVAL_MS.coerceAtMost(remainingMs)
                }
                sawNonBlackFrame -> BATTLE_ENTRY_TAP_INTERVAL_MS.coerceAtMost(remainingMs)
                else -> {
                    val backoffIdx = blackPollIndex.coerceAtMost(FIRST_RUN_BATTLE_LOAD_POLL_INTERVALS_MS.lastIndex)
                    blackPollIndex++
                    FIRST_RUN_BATTLE_LOAD_POLL_INTERVALS_MS[backoffIdx].coerceAtMost(remainingMs)
                }
            }
            stepMs.milliseconds.wait(applyMultiplier = true)
            battleLoadElapsedMs += stepMs
        }

        if (!matchedBattleOrKnown && !recoveredViaHook && battleLoadElapsedMs < FIRST_RUN_BATTLE_LOAD_MAX_WAIT_MS) {
            val remainingMs = FIRST_RUN_BATTLE_LOAD_MAX_WAIT_MS - battleLoadElapsedMs
            remainingMs.milliseconds.wait(applyMultiplier = true)
            battleLoadElapsedMs += remainingMs
        }

        if (!matchedBattleOrKnown && !recoveredViaHook) {
            emitTrace(
                category = "farming",
                action = "first_run_battle_load_timeout",
                detail = "elapsedMs=$battleLoadElapsedMs",
                elapsedMs = battleLoadElapsedMs,
                isSevere = true,
            )
        }
    }

    /**
     * Starts the quest after the support has already been selected (or on direct Party Confirm cold-start).
     * 1. Dismisses any blocking notice modal (e.g. 「编制限制」) before touching party slots or clicking Start Quest
     * 2. Selects the configured party if set in the selected AutoSkill config
     * 3. Stage-0 vision reads the 6 party portraits (rejecting peeking edge-only slots behind a center modal)
     * 4. Clicks 「开始任务」 and verifies we actually left Party Confirmation (retrying or dismissing modals if needed)
     *
     * @return `true` if quest start succeeded and caller should wait for battle load, `false` if aborted cleanly.
     */
    internal fun startQuest(
        verifyExit: Boolean = false,
        checkTemplateCloseModal: Boolean = false,
        skipInitialModalProbe: Boolean = false,
        hadSelectedPartyTemplate: Boolean = false,
    ): Boolean {
        if (!skipInitialModalProbe) {
            when (dismissPartyConfirmModals(checkTemplateCloseModal = checkTemplateCloseModal)) {
                ModalClearStatus.Clear -> Unit
                ModalClearStatus.AbortedMissingSupport,
                ModalClearStatus.StillBlocked,
                -> {
                    storySkipPossible = true
                    return false
                }
            }
        }

        partySelection.selectParty()

        when (observePartyConfirmPriorChecked()) {
            PartyPriorOutcome.Ok -> Unit
            PartyPriorOutcome.AbortedMissingSupport,
            PartyPriorOutcome.BlockedByModal,
            -> {
                storySkipPossible = true
                return false
            }
        }

        for (startAttempt in 1..MAX_START_QUEST_ATTEMPTS) {
            locations.menuStartQuestClick.click()
            START_QUEST_POST_CLICK_WAIT_MS.milliseconds.wait(applyMultiplier = true)

            if (!verifyExit) {
                break
            }

            when (checkPostStartQuestState(hadSelectedPartyTemplate = hadSelectedPartyTemplate && startAttempt == 1)) {
                PostStartQuestState.LeftPartyConfirm -> break
                PostStartQuestState.AbortedMissingSupport -> {
                    storySkipPossible = true
                    return false
                }
                PostStartQuestState.DismissedModalNeedsRetry -> {
                    if (startAttempt >= MAX_START_QUEST_ATTEMPTS) {
                        storySkipPossible = true
                        return false
                    }
                    when (observePartyConfirmPriorChecked()) {
                        PartyPriorOutcome.Ok -> Unit
                        PartyPriorOutcome.AbortedMissingSupport,
                        PartyPriorOutcome.BlockedByModal,
                        -> {
                            storySkipPossible = true
                            return false
                        }
                    }
                }
                PostStartQuestState.StillBlockedByModal -> {
                    emitTrace(
                        category = "farming",
                        action = "start_quest_blocked_by_modal",
                        detail = "attempt=$startAttempt",
                        isSevere = true,
                    )
                    if (startAttempt >= MAX_START_QUEST_ATTEMPTS) {
                        storySkipPossible = true
                        return false
                    }
                    when (dismissPartyConfirmModals(checkTemplateCloseModal = true)) {
                        ModalClearStatus.Clear -> {
                            when (observePartyConfirmPriorChecked()) {
                                PartyPriorOutcome.Ok -> Unit
                                PartyPriorOutcome.AbortedMissingSupport,
                                PartyPriorOutcome.BlockedByModal,
                                -> {
                                    storySkipPossible = true
                                    return false
                                }
                            }
                        }
                        ModalClearStatus.AbortedMissingSupport,
                        ModalClearStatus.StillBlocked,
                        -> {
                            storySkipPossible = true
                            return false
                        }
                    }
                }
                PostStartQuestState.StillOnClearPartyConfirm -> {
                    emitTrace(
                        category = "farming",
                        action = "start_quest_retry_still_on_party_confirm",
                        detail = "attempt=$startAttempt",
                        isSevere = startAttempt >= MAX_START_QUEST_ATTEMPTS,
                    )
                    if (startAttempt >= MAX_START_QUEST_ATTEMPTS) {
                        storySkipPossible = true
                        return false
                    }
                }
            }
        }

        storySkipPossible = true
        return true
    }

    /**
     * Scans the 6 servant portraits on Party Confirmation before entering battle and forwards the
     * observed entity IDs to [ServantTracker.observePartyConfirmPrior] as a fallback-only Stage-1 prior.
     *
     * Tolerates lazy-loading party portraits via up to 2 bounded 250ms retries (max 500ms total):
     * - Fully loaded 6-servant parties complete on attempt 0 with 0ms wait.
     * - Still-loading or partially populated screens retry once at +250ms, and only take a second
     *   +250ms retry if portraits are still unresolved or newly appeared on retry #1.
     * - Rejects peeking outer edge-only observations (e.g. slots 0 & 5 visible around a center
     *   「编制限制」 modal while middle slots 1..4 are occluded).
     */
    fun observePartyConfirmPrior() {
        observePartyConfirmPriorChecked()
    }

    private fun observePartyConfirmPriorChecked(): PartyPriorOutcome {
        val hook = servantTracker.visionHook ?: return PartyPriorOutcome.Ok
        if (!hook.isOnnxRecognitionEnabled) return PartyPriorOutcome.Ok
        servantTracker.clearObservedPartyPrior()
        val slotMap = linkedMapOf<Int, String>()
        var fallbackEntityIds: Set<String> = emptySet()
        var prevSlotSnapshot: Map<Int, String>? = null
        var dismissedModalDuringScan = false
        var attempt = 0
        while (attempt <= PARTY_CONFIRM_MAX_RETRIES) {
            val obs = runCatching {
                useColor {
                    api.useUninvalidatedSnap {
                        api.withRegionPattern(locations.scriptArea, "party-confirm-vision") { screenshot ->
                            hook.detectPartyConfirmServants(screenshot)
                        }
                    }
                }
            }.getOrNull() ?: return PartyPriorOutcome.Ok

            val edgeOnlyPeeking = isEdgeOnlyPeekingObservation(obs)
            val emptyObservation = obs.resolvedSlots == 0 && obs.nonBlankSlots == 0 && obs.slotEntityIds.isEmpty()
            if (edgeOnlyPeeking || emptyObservation) {
                if (edgeOnlyPeeking) {
                    emitTrace(
                        category = "vision",
                        action = "party_confirm_edge_slots_occluded",
                        detail = "slots=${obs.slotEntityIds.keys.sorted().joinToString(",")},nonBlank=${obs.nonBlankSlots}",
                        isSevere = true,
                    )
                }
                if (!dismissedModalDuringScan && (edgeOnlyPeeking || attempt == 0)) {
                    var dismissedNow = false
                    val status = dismissPartyConfirmModals(
                        checkTemplateCloseModal = true,
                        onAnyDismissed = { dismissedNow = true },
                    )
                    when (status) {
                        ModalClearStatus.AbortedMissingSupport -> return PartyPriorOutcome.AbortedMissingSupport
                        ModalClearStatus.StillBlocked -> return PartyPriorOutcome.BlockedByModal
                        ModalClearStatus.Clear -> {
                            if (dismissedNow) {
                                dismissedModalDuringScan = true
                                slotMap.clear()
                                fallbackEntityIds = emptySet()
                                prevSlotSnapshot = null
                                attempt = 0
                                continue
                            }
                        }
                    }
                }
                if (attempt == PARTY_CONFIRM_MAX_RETRIES) {
                    val stillBlocked = api.useUninvalidatedSnap { isPartyConfirmBlockingCloseTemplateVisible() } ||
                        modalAndStallHook?.probePartyConfirmOrModal(dismissKnownModals = false) ==
                        BattleFlowProbeResult.PartyModalStillBlocking
                    if (stillBlocked) {
                        return PartyPriorOutcome.BlockedByModal
                    }
                    if (edgeOnlyPeeking) {
                        return PartyPriorOutcome.Ok
                    }
                }
                if (edgeOnlyPeeking) {
                    attempt++
                    PARTY_CONFIRM_RETRY_DELAY_MS.milliseconds.wait()
                    continue
                }
            }

            val currentSlotSnapshot = if (obs.slotEntityIds.isNotEmpty()) {
                val overlappingConflict = obs.slotEntityIds.any { (slot, id) ->
                    val existing = slotMap[slot]
                    existing != null && existing != id
                }
                if (overlappingConflict) {
                    slotMap.clear()
                }
                slotMap.putAll(obs.slotEntityIds)
                obs.slotEntityIds.toMap()
            } else {
                fallbackEntityIds = obs.resolvedEntityIds.toCollection(linkedSetOf())
                obs.resolvedEntityIds
                    .sorted()
                    .withIndex()
                    .associate { (idx, id) -> -(idx + 1) to id }
            }

            val allLoaded = obs.resolvedSlots >= 6
            val settledSubset = attempt >= 1 &&
                obs.resolvedSlots >= obs.nonBlankSlots &&
                obs.resolvedSlots >= 3 &&
                currentSlotSnapshot.isNotEmpty() &&
                currentSlotSnapshot == prevSlotSnapshot
            if (settledSubset && obs.slotEntityIds.isNotEmpty()) {
                slotMap.keys.retainAll(currentSlotSnapshot.keys)
            }
            if (allLoaded || settledSubset || attempt == PARTY_CONFIRM_MAX_RETRIES) {
                break
            }
            prevSlotSnapshot = currentSlotSnapshot
            attempt++
            PARTY_CONFIRM_RETRY_DELAY_MS.milliseconds.wait()
        }
        val finalEntityIds = if (slotMap.isNotEmpty()) {
            slotMap.values.toCollection(linkedSetOf())
        } else {
            fallbackEntityIds
        }
        if (finalEntityIds.size >= 2) {
            servantTracker.observePartyConfirmPrior(finalEntityIds)
        }
        return PartyPriorOutcome.Ok
    }

    /**
     * Will show a toast informing the user of number of runs and how many apples have been used so far.
     * Also shows CE drop count (if any have dropped).
     */
    private fun showRefillsAndRunsMessage() {
        if (state.runs < 1) return

        messages.notify(
            ScriptNotify.BetweenRuns(
                refills = refill.timesRefilled,
                runs = state.runs,
                ceDrops = ceDropsTracker.count,
            ),
        )
    }

    fun afterSelectingQuest() {
        // Low-burden early-exit with progressive backoff up to 4.5s safety ceiling:
        // keep 400ms minimum delay, then exit early ONLY when Support / InventoryFull / Ordeal Call screens appear.
        // Never early-exit immediately on Stamina (SQ icon at top of list) because Copper apple scrolling needs
        // the full 2.5s settling delay; once Stamina is seen, wait out the remaining copper-safe delay directly
        // without extra polling captures before invoking refill.refill().
        var closeScreen = false
        var inventoryFull = false
        var confirmPodUsage = false
        var staminaVisible = false
        var supportVisible = false
        var battleVisible = false
        var elapsedMs = 0L

        val matchedEarly = waitUntilOrTimeout(
            minWaitMs = AFTER_QUEST_MIN_WAIT_MS,
            maxWaitMs = AFTER_QUEST_MAX_WAIT_MS,
            pollIntervalsMs = AFTER_QUEST_POLL_INTERVALS_MS,
            maxIterations = AFTER_QUEST_MAX_ITERATIONS,
            onElapsed = { elapsedMs = it },
        ) {
            useSameSnapIn {
                closeScreen = isInOrdealCallOutOfPodsScreen()
                inventoryFull = isInventoryFull()
                confirmPodUsage = isInOrdealCallConfirmPodUseScreen()
                staminaVisible = refill.isStaminaScreenVisible()
                supportVisible = isInSupport()
                battleVisible = battle.isIdle()
            }
            closeScreen || inventoryFull || confirmPodUsage || supportVisible || battleVisible || staminaVisible
        }

        if (staminaVisible && !closeScreen && !inventoryFull && !confirmPodUsage && !supportVisible && !battleVisible) {
            val remainingCopperSafeMs = (AFTER_QUEST_COPPER_SAFE_WAIT_MS - elapsedMs).coerceAtLeast(0L)
            if (remainingCopperSafeMs > 0L) {
                remainingCopperSafeMs.milliseconds.wait(applyMultiplier = true)
            }
        } else if (!matchedEarly) {
            emitTrace(
                category = "farming",
                action = "after_quest_timeout",
                detail = "elapsedMs=$elapsedMs",
                elapsedMs = elapsedMs,
                isSevere = true,
            )
            useSameSnapIn {
                closeScreen = isInOrdealCallOutOfPodsScreen()
                inventoryFull = isInventoryFull()
                confirmPodUsage = isInOrdealCallConfirmPodUseScreen()
                supportVisible = isInSupport()
                battleVisible = battle.isIdle()
            }
        }

        when {
            closeScreen -> {
                awaitingPostQuestScreen = false
                throw BattleExitException(ExitReason.LimitRuns(state.runs))
            }
            inventoryFull -> {
                awaitingPostQuestScreen = false
                when (inventoryFullHook?.tryHandleInventoryFull()) {
                    InventoryFullHookResult.Handled -> return
                    else -> throw BattleExitException(ExitReason.InventoryFull)
                }
            }
            confirmPodUsage -> locations.ordealCallConfirmPodUseRegion.center.click()
            (supportVisible || battleVisible) && !staminaVisible -> {
                awaitingPostQuestScreen = false
                return
            }
        }

        refill.refill()
        awaitingPostQuestScreen = !supportVisible && !battleVisible
    }

    private fun emitExitTrace(reason: ExitReason) {
        val isSevere = when (reason) {
            is ExitReason.LimitRuns,
            ExitReason.StopAfterThisRun,
            is ExitReason.LimitCEs,
            is ExitReason.LimitMaterials,
            ExitReason.CEGet,
            ExitReason.FirstClearRewards,
            ExitReason.Abort,
            -> false
            else -> true
        }
        val detail = buildString {
            append("reason=")
            append(reason::class.simpleName ?: reason.toString())
            reason.cause?.let { cause ->
                append(" cause=")
                append(cause::class.simpleName)
                cause.message?.take(160)?.let { msg ->
                    append(": ")
                    append(msg)
                }
            }
        }
        emitTrace(
            category = "lifecycle",
            action = "exit",
            detail = detail,
            isSevere = isSevere,
        )
    }

    private fun emitTrace(
        category: String,
        action: String,
        detail: String = "",
        elapsedMs: Long? = null,
        isSevere: Boolean = false,
    ) {
        runCatching {
            servantTracker.visionHook?.onTraceEvent(
                category = category,
                action = action,
                detail = detail,
                elapsedMs = elapsedMs,
                isSevere = isSevere,
            )
        }
    }

    private fun waitUntilOrTimeout(
        minWaitMs: Long,
        maxWaitMs: Long,
        pollIntervalsMs: LongArray,
        maxIterations: Int = FARMING_POLL_MAX_ITERATIONS,
        onElapsed: (Long) -> Unit = {},
        condition: () -> Boolean,
    ): Boolean {
        if (minWaitMs > 0L) {
            minWaitMs.milliseconds.wait(applyMultiplier = true)
        }
        var elapsedMs = minWaitMs
        onElapsed(elapsedMs)

        var iterations = 0
        while (iterations < maxIterations && elapsedMs < maxWaitMs) {
            iterations++
            if (condition()) {
                onElapsed(elapsedMs)
                return true
            }
            val remainingMs = maxWaitMs - elapsedMs
            if (remainingMs <= 0L) {
                onElapsed(elapsedMs)
                return false
            }
            val intervalMs = pollIntervalsMs[(iterations - 1).coerceAtMost(pollIntervalsMs.lastIndex)]
            val sleepMs = intervalMs.coerceAtMost(remainingMs)
            sleepMs.milliseconds.wait(applyMultiplier = true)
            elapsedMs += sleepMs
            onElapsed(elapsedMs)
        }
        if (elapsedMs < maxWaitMs) {
            val remainingMs = maxWaitMs - elapsedMs
            remainingMs.milliseconds.wait(applyMultiplier = true)
            elapsedMs += remainingMs
            onElapsed(elapsedMs)
        }
        return false
    }

    companion object {
        const val PARTY_CONFIRM_MAX_RETRIES = 2
        const val PARTY_CONFIRM_RETRY_DELAY_MS = 250L
        const val PARTY_CONFIRM_CLOSE_MODAL_SIMILARITY = 0.85
        const val MAX_PARTY_MODAL_DISMISS_ATTEMPTS = 3
        const val MAX_START_QUEST_ATTEMPTS = 3
        const val MODAL_DISMISS_WAIT_MS = 900L
        const val START_QUEST_POST_CLICK_WAIT_MS = 2000L

        const val DEFAULT_LOOP_WAIT_MS = 500L
        const val SETTLEMENT_LOOP_WAIT_MS = 200L
        const val NON_BATTLE_IN_BATTLE_FALLBACK_POLLS = 10
        const val RESULT_OCR_PROBE_START_POLLS = 8
        const val RESULT_OCR_PROBE_START_MS = 28_000L
        const val RESULT_OCR_PROBE_INTERVAL_MS = 12_000L
        const val LOADING_OCR_PROBE_START_MS = 20_000L
        const val LOADING_OCR_PROBE_INTERVAL_MS = 8_000L

        const val RESULT_FIRST_BATCH_CLICKS = 8
        const val RESULT_SECOND_BATCH_CLICKS = 7

        const val AFTER_QUEST_MIN_WAIT_MS = 400L
        const val AFTER_QUEST_COPPER_SAFE_WAIT_MS = 2500L
        const val AFTER_QUEST_MAX_WAIT_MS = 4500L
        val AFTER_QUEST_POLL_INTERVALS_MS = longArrayOf(150L, 350L, 800L, 1400L, 1400L)
        const val AFTER_QUEST_MAX_ITERATIONS = 8

        const val FIRST_RUN_PARTY_MIN_WAIT_MS = 500L
        const val FIRST_RUN_PARTY_MAX_WAIT_MS = 6000L
        const val FIRST_RUN_PARTY_OCR_PROBE_INTERVAL_MS = 1800L
        val FIRST_RUN_PARTY_POLL_INTERVALS_MS = longArrayOf(200L, 500L, 1200L, 1800L, 1800L)
        const val FIRST_RUN_PARTY_MAX_ITERATIONS = 8

        const val FIRST_RUN_BATTLE_LOAD_MIN_WAIT_MS = 400L
        const val FIRST_RUN_BATTLE_LOAD_MAX_WAIT_MS = 16000L
        const val FIRST_RUN_BATTLE_LOAD_MODAL_PROBE_MIN_MS = 15000L
        const val FIRST_RUN_BATTLE_LOAD_MODAL_PROBE_INTERVAL_MS = 5000L
        // Probes at 400, 1200, 2800, 5600, 9800, 15400ms (6 captures max; final 600ms sleep caps at 16000ms)
        // when the screen remains pitch-black; active non-black battle-entry cutscenes tap every 500ms instead.
        val FIRST_RUN_BATTLE_LOAD_POLL_INTERVALS_MS = longArrayOf(800L, 1600L, 2800L, 4200L, 5600L, 600L)
        const val FIRST_RUN_BATTLE_LOAD_MAX_ITERATIONS = 8
        const val FIRST_RUN_BATTLE_LOAD_MAX_TOTAL_ITERATIONS = 40
        const val BATTLE_ENTRY_TAP_INTERVAL_MS = 500L
        const val BATTLE_ENTRY_TAP_MAX_WINDOW_MS = 30_000L

        const val REPEAT_SUPPORT_MIN_WAIT_MS = 350L
        const val REPEAT_SUPPORT_MAX_WAIT_MS = 3500L
        val REPEAT_SUPPORT_POLL_INTERVALS_MS = longArrayOf(150L, 350L, 800L, 1850L)
        const val REPEAT_SUPPORT_MAX_ITERATIONS = 7

        const val FARMING_POLL_MAX_ITERATIONS = 8

        /**
         * Returns `true` when [obs] only resolved peeking outer edge slots (0 and/or 5) while all four
         * middle slots (1..4) are absent — the signature of a centered modal (e.g. 「编制限制」)
         * occluding the middle of the Party Confirmation screen (Issue #25).
         */
        internal fun isEdgeOnlyPeekingObservation(obs: PartyConfirmVisionObservation): Boolean {
            if (obs.slotEntityIds.isEmpty()) return false
            val hasInnerSlot = obs.slotEntityIds.keys.any { it in 1..4 }
            val hasEdgeSlot = obs.slotEntityIds.keys.any { it == 0 || it == 5 }
            return hasEdgeSlot && !hasInnerSlot && obs.nonBlankSlots <= 2
        }
    }
}
