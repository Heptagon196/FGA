package io.github.fate_grand_automata.scripts.entrypoints

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.ScriptNotify
import io.github.fate_grand_automata.scripts.enums.GameServer
import io.github.fate_grand_automata.scripts.enums.GameServers
import io.github.fate_grand_automata.scripts.enums.MaterialEnum
import io.github.fate_grand_automata.scripts.models.FieldSlot
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.modules.Battle
import io.github.fate_grand_automata.scripts.modules.CEDropsTracker
import io.github.fate_grand_automata.scripts.modules.ConnectionRetry
import io.github.fate_grand_automata.scripts.modules.InventoryFullHook
import io.github.fate_grand_automata.scripts.modules.InventoryFullHookResult
import io.github.fate_grand_automata.scripts.modules.MaterialsTracker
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
import io.github.lib_automata.ScriptAbortException
import io.github.lib_automata.dagger.ScriptScope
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
class AutoBattle @Inject constructor(
    exitManager: ExitManager,
    api: IFgoAutomataApi,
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
) : EntryPoint(exitManager),
    IFgoAutomataApi by api {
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

    var inventoryFullHook: InventoryFullHook? = null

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
    )

    private val loopScreens: Map<() -> Boolean, () -> Unit> by lazy {
        // a map of validators and associated actions
        // if the validator function evaluates to true, the associated action function is called
        mapOf(
            { connectionRetry.needsToRetry() } to { connectionRetry.retry() },
            { battle.isIdle() } to {
                awaitingPostQuestScreen = false
                storySkipPossible = false
                isInBattle = true
                dropsProcessedThisRun = false
                battle.performBattle()
            },
            { isInMenu() } to { menu() },
            { isStartingNp() } to { skipNp() },
            { isInBondScreen() } to { handleBondScreen() },
            { isInResult() } to { result() },
            { isInDropsScreen() } to { dropScreen() },
            { isInQuestRewardScreen() } to { questReward() },
            { isInSupport() } to { support() },
            { awaitingPostQuestScreen && refill.isStaminaScreenVisible() } to {
                awaitingPostQuestScreen = false
                refill.refill()
            },
            { isRepeatScreen() } to { repeatQuest() },
            { isInOrdealCallOutOfPodsScreen() } to { ordealCallOutOfPods() },
            { isInInterludeEndScreen() } to { locations.interludeCloseClick.click() },
            { withdraw.needsToWithdraw() } to { withdraw.withdraw() },
            { needsToStorySkip() } to { skipStory() },
            { isFriendRequestScreen() } to { skipFriendRequestScreen() },
            { isBond10CEReward() } to { bond10CEReward() },
            { isCeRewardDetails() } to { ceRewardDetails() },
            { isDeathAnimation() } to { locations.battle.battleSafeMiddleOfScreenClick.click() },
            { isRankUp() } to { locations.middleOfScreenClick.click() },
            { isBetweenWaves() } to { locations.battle.battleSafeMiddleOfScreenClick.click() },
        )
    }

    internal fun pollScreensOnce(): Boolean {
        val actor = useSameSnapIn {
            loopScreens
                .asSequence()
                .filter { (validator, _) -> validator() }
                .map { (_, actor) -> actor }
                .firstOrNull()
        }

        if (actor != null) {
            fastSettlementLoop = false
            actor.invoke()
            return true
        }
        fastSettlementLoop = false
        return false
    }

    private fun loop(): Nothing {
        // Loop through SCREENS until a Validator returns true
        while (true) {
            pollScreensOnce()

            val loopWait = if (fastSettlementLoop) {
                SETTLEMENT_LOOP_WAIT_MS.milliseconds
            } else {
                DEFAULT_LOOP_WAIT_MS.milliseconds
            }
            loopWait.wait()
        }
    }

    /**
     *  Checks if in menu.png is on the screen, indicating that a quest can be chosen.
     */
    private fun isInMenu() = images[Images.Menu] in locations.menuScreenRegion

    /**
     * Resets the battle state, clicks on the quest and refills the AP if needed.
     */
    private fun menu() {
        // In case the repeat loop breaks and we end up in menu (like withdrawing from quests)
        awaitingPostQuestScreen = false
        isContinuing = false
        dropsProcessedThisRun = false

        if (isQuestClose) {
            // Ordeal Call
            isQuestClose = false
            throw BattleExitException(ExitReason.LimitRuns(state.runs))
        }

        battle.resetState()

        showRefillsAndRunsMessage()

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
        canScreenshotBondCE = false

        if (!dropsProcessedThisRun) {
            useSameSnapIn {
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
        return match
    }

    private fun isRepeatScreen() = findRepeatButton() != null

    internal fun repeatQuest() {
        // Needed to show we don't need to enter the "StartQuest" function
        awaitingPostQuestScreen = false
        isContinuing = true
        storySkipPossible = false
        dropsProcessedThisRun = false

        // Pressing Continue option after completing a quest, resetting the state as would occur in "Menu" function
        battle.resetState()

        val continueButtonRegion = findRepeatButton()?.region
            ?: return

        continueButtonRegion.click()

        showRefillsAndRunsMessage()

        // If Stamina is empty, follow same protocol as is in "Menu" function Auto refill.
        afterSelectingQuest()
    }

    private fun isFriendRequestScreen() = images[Images.SupportExtra] in locations.resultFriendRequestRegion

    private fun skipFriendRequestScreen() {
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
        awaitingPostQuestScreen = false
        canScreenshotBondCE = false

        support.selectSupport()

        if (!isContinuing) {
            // Low-burden early-exit with progressive backoff up to 6.0s safety ceiling
            // (at most 5 captures across 6.0s on blank screens, well under FgaScriptSessionTest captureLimit=16).
            // Note: Images.StartQuest is the Ordeal Call pod-confirm dialog button (not the Party Confirm button),
            // so normal parties early-exit via SelectedParty while restricted/Grand parties fall back safely
            // after timeout—aborting startQuest() if we are still on Support or another screen appeared.
            var partyElapsedMs = 0L
            var stillInSupport = false
            var unexpectedScreen = false
            val partyReady = waitUntilOrTimeout(
                minWaitMs = FIRST_RUN_PARTY_MIN_WAIT_MS,
                maxWaitMs = FIRST_RUN_PARTY_MAX_WAIT_MS,
                pollIntervalsMs = FIRST_RUN_PARTY_POLL_INTERVALS_MS,
                maxIterations = FIRST_RUN_PARTY_MAX_ITERATIONS,
                onElapsed = { partyElapsedMs = it },
            ) {
                useSameSnapIn {
                    val inSupport = isInSupport()
                    stillInSupport = inSupport
                    if (inSupport) {
                        unexpectedScreen = false
                        false
                    } else if (images[Images.SelectedParty] in locations.selectedPartyRegion) {
                        unexpectedScreen = false
                        true
                    } else {
                        unexpectedScreen = connectionRetry.needsToRetry() ||
                            battle.isIdle() ||
                            isInMenu() ||
                            needsToStorySkip()
                        unexpectedScreen
                    }
                }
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

            startQuest()

            // Wait timer till battle starts (progressive backoff up to 8.0s safety ceiling, at most 6 captures).
            var battleLoadElapsedMs = 0L
            val battleReady = waitUntilOrTimeout(
                minWaitMs = FIRST_RUN_BATTLE_LOAD_MIN_WAIT_MS,
                maxWaitMs = FIRST_RUN_BATTLE_LOAD_MAX_WAIT_MS,
                pollIntervalsMs = FIRST_RUN_BATTLE_LOAD_POLL_INTERVALS_MS,
                maxIterations = FIRST_RUN_BATTLE_LOAD_MAX_ITERATIONS,
                onElapsed = { battleLoadElapsedMs = it },
            ) {
                useSameSnapIn {
                    battle.isIdle() || needsToStorySkip() || connectionRetry.needsToRetry()
                }
            }
            if (!battleReady) {
                emitTrace(
                    category = "farming",
                    action = "first_run_battle_load_timeout",
                    detail = "elapsedMs=$battleLoadElapsedMs",
                    elapsedMs = battleLoadElapsedMs,
                    isSevere = true,
                )
            }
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
            if (!supportFaded) {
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

    /**
     * Starts the quest after the support has already been selected. The following features are done optionally:
     * 1. The configured party is selected if it is set in the selected AutoSkill config
     * 2. Stage-0 vision reads the 6 party portraits (with bounded lazy-load retries) as a fallback-only prior
     * 3. The story is skipped if [IPreferences.storySkip] is activated
     */
    private fun startQuest() {
        partySelection.selectParty()

        observePartyConfirmPrior()

        locations.menuStartQuestClick.click()

        2.seconds.wait()

        storySkipPossible = true
    }

    /**
     * Scans the 6 servant portraits on Party Confirmation before entering battle and forwards the
     * observed entity IDs to [ServantTracker.observePartyConfirmPrior] as a fallback-only Stage-1 prior.
     *
     * Tolerates lazy-loading party portraits via up to 2 bounded 250ms retries (max 500ms total):
     * - Fully loaded 6-servant parties complete on attempt 0 with 0ms wait.
     * - Still-loading or partially populated screens retry once at +250ms, and only take a second
     *   +250ms retry if portraits are still unresolved or newly appeared on retry #1.
     */
    fun observePartyConfirmPrior() {
        val hook = servantTracker.visionHook ?: return
        servantTracker.clearObservedPartyPrior()
        val slotMap = linkedMapOf<Int, String>()
        var fallbackEntityIds: Set<String> = emptySet()
        var prevSlotSnapshot: Map<Int, String>? = null
        for (attempt in 0..PARTY_CONFIRM_MAX_RETRIES) {
            val obs = runCatching {
                useColor {
                    useSameSnapIn {
                        locations.scriptArea.getPattern("party-confirm-vision").use { screenshot ->
                            hook.detectPartyConfirmServants(screenshot)
                        }
                    }
                }
            }.getOrNull() ?: return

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

        const val DEFAULT_LOOP_WAIT_MS = 500L
        const val SETTLEMENT_LOOP_WAIT_MS = 200L

        const val RESULT_FIRST_BATCH_CLICKS = 8
        const val RESULT_SECOND_BATCH_CLICKS = 7

        const val AFTER_QUEST_MIN_WAIT_MS = 400L
        const val AFTER_QUEST_COPPER_SAFE_WAIT_MS = 2500L
        const val AFTER_QUEST_MAX_WAIT_MS = 4500L
        val AFTER_QUEST_POLL_INTERVALS_MS = longArrayOf(150L, 350L, 800L, 1400L, 1400L)
        const val AFTER_QUEST_MAX_ITERATIONS = 8

        const val FIRST_RUN_PARTY_MIN_WAIT_MS = 500L
        const val FIRST_RUN_PARTY_MAX_WAIT_MS = 6000L
        val FIRST_RUN_PARTY_POLL_INTERVALS_MS = longArrayOf(200L, 500L, 1200L, 1800L, 1800L)
        const val FIRST_RUN_PARTY_MAX_ITERATIONS = 8

        const val FIRST_RUN_BATTLE_LOAD_MIN_WAIT_MS = 400L
        const val FIRST_RUN_BATTLE_LOAD_MAX_WAIT_MS = 8000L
        val FIRST_RUN_BATTLE_LOAD_POLL_INTERVALS_MS = longArrayOf(400L, 600L, 1000L, 1500L, 2000L, 2100L)
        const val FIRST_RUN_BATTLE_LOAD_MAX_ITERATIONS = 8

        const val REPEAT_SUPPORT_MIN_WAIT_MS = 350L
        const val REPEAT_SUPPORT_MAX_WAIT_MS = 3500L
        val REPEAT_SUPPORT_POLL_INTERVALS_MS = longArrayOf(150L, 350L, 800L, 1850L)
        const val REPEAT_SUPPORT_MAX_ITERATIONS = 7

        const val FARMING_POLL_MAX_ITERATIONS = 8
    }
}
