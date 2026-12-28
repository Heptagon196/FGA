package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.enums.CardTypeEnum
import io.github.fate_grand_automata.scripts.models.NPUsage
import io.github.fate_grand_automata.scripts.models.ParsedCard
import io.github.fate_grand_automata.scripts.models.Skill
import io.github.fate_grand_automata.scripts.models.TeamSlot
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.prefs.IBattleConfig
import io.github.lib_automata.SnapshotAutomataApi
import io.github.lib_automata.dagger.ScriptScope
import io.github.lib_automata.withRegionPattern
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Result of an optional external battle-turn hook (e.g. FGAA conditional battle runtime).
 * Returning [Fallthrough] preserves upstream FGA AutoSkill + SkillSpam + Card execution unchanged.
 */
sealed interface BattleTurnHookResult {
    data object Fallthrough : BattleTurnHookResult
    data object Handled : BattleTurnHookResult
    data object PauseBattle : BattleTurnHookResult
}

interface BattleTurnHook {
    fun onBattleReset(completedRuns: Int) {}
    fun tryPerformTurn(stage: Int, turn: Int): BattleTurnHookResult = BattleTurnHookResult.Fallthrough
}

@ScriptScope
class Battle private constructor(
    private val api: IFgoAutomataApi,
    private val servantTracker: ServantTracker,
    private val state: BattleState,
    private val planHolder: BattleRunPlanHolder?,
    private val fallbackBattleConfig: IBattleConfig?,
    private val autoSkill: AutoSkill,
    private val caster: Caster,
    private val card: Card,
    private val skillSpam: SkillSpam,
    private val shuffleChecker: ShuffleChecker,
    private val stageTracker: StageTracker,
    private val autoChooseTarget: AutoChooseTarget,
) : IFgoAutomataApi by api {
    @Inject
    constructor(
        api: IFgoAutomataApi,
        servantTracker: ServantTracker,
        state: BattleState,
        planHolder: BattleRunPlanHolder,
        autoSkill: AutoSkill,
        caster: Caster,
        card: Card,
        skillSpam: SkillSpam,
        shuffleChecker: ShuffleChecker,
        stageTracker: StageTracker,
        autoChooseTarget: AutoChooseTarget,
    ) : this(
        api = api,
        servantTracker = servantTracker,
        state = state,
        planHolder = planHolder,
        fallbackBattleConfig = null,
        autoSkill = autoSkill,
        caster = caster,
        card = card,
        skillSpam = skillSpam,
        shuffleChecker = shuffleChecker,
        stageTracker = stageTracker,
        autoChooseTarget = autoChooseTarget,
    )

    constructor(
        api: IFgoAutomataApi,
        servantTracker: ServantTracker,
        state: BattleState,
        battleConfig: IBattleConfig,
        autoSkill: AutoSkill,
        caster: Caster,
        card: Card,
        skillSpam: SkillSpam,
        shuffleChecker: ShuffleChecker,
        stageTracker: StageTracker,
        autoChooseTarget: AutoChooseTarget,
    ) : this(
        api = api,
        servantTracker = servantTracker,
        state = state,
        planHolder = null,
        fallbackBattleConfig = battleConfig,
        autoSkill = autoSkill,
        caster = caster,
        card = card,
        skillSpam = skillSpam,
        shuffleChecker = shuffleChecker,
        stageTracker = stageTracker,
        autoChooseTarget = autoChooseTarget,
    )

    private val battleConfig: IBattleConfig
        get() = planHolder?.current?.battleConfig ?: fallbackBattleConfig!!

    var turnHook: BattleTurnHook? = null

    var telemetryHook: BattleTelemetryHook? = null

    var beforeRunLimitCheckHook: ((completedRuns: Int, isRepeat: Boolean) -> Unit)? = null

    internal val attackOrder get() = caster.attackOrder

    init {
        prefs.stopAfterThisRun = false
        state.markStartTime()

        resetState()
    }

    fun resetState(isRepeat: Boolean = false) {
        // Don't increment no. of runs if we're just clicking on quest again and again
        // This can happen due to lags introduced during some events
        if (state.stage != -1) {
            state.nextRun()

            servantTracker.nextRun()

            prefs.updateCompletedRuns(state.runs)

            turnHook?.onBattleReset(state.runs)
            telemetryHook?.onBattleReset(state.runs)
        }

        if (prefs.stopAfterThisRun) {
            prefs.stopAfterThisRun = false
            throw AutoBattle.BattleExitException(AutoBattle.ExitReason.StopAfterThisRun)
        }

        beforeRunLimitCheckHook?.invoke(state.runs, isRepeat)

        if (prefs.selectedServerConfigPref.shouldLimitRuns && state.runs >= prefs.selectedServerConfigPref.limitRuns) {
            throw AutoBattle.BattleExitException(AutoBattle.ExitReason.LimitRuns(state.runs))
        }
    }

    fun isIdle() = images[Images.BattleScreen] in locations.battle.screenCheckRegion

    fun clickAttack(): List<ParsedCard> {
        servantTracker.clearAttackCardCache()
        locations.battle.attackClick.click()

        // Wait for Attack button to disappear
        locations.battle.screenCheckRegion.waitVanish(images[Images.BattleScreen], 5.seconds)

        val hook = servantTracker.visionHook
        val configuredWaitMs = prefs.waitBeforeCards.inWholeMilliseconds
        if (hook == null || configuredWaitMs <= CARD_EARLY_EXIT_MIN_WAIT_MS) {
            prefs.waitBeforeCards.wait()
            return card.readCommandCards()
        }
        val maxWaitMs = maxOf(configuredWaitMs, CARD_EARLY_EXIT_SAFETY_CEILING_MS)
        val waitMultiplier = runCatching { prefs.platformPrefs.waitMultiplier }
            .getOrDefault(1.0)
            .takeIf { it.isFinite() && it > 0.0 }
            ?: 1.0
        val wallBudgetMs = (maxWaitMs * waitMultiplier).toLong().coerceAtLeast(maxWaitMs)
        val wallStartNs = System.nanoTime()

        // Low-burden early-exit polling: skip unavoidable flip-in animation (400ms), then gate
        // full card parsing behind positive CardSelectionBack (when available) + <1ms visual settle
        // check, bounded by BOTH logical elapsed time and real wall-clock budget (scaled by waitMultiplier).
        CARD_EARLY_EXIT_MIN_WAIT_MS.milliseconds.wait()
        var elapsedMs = CARD_EARLY_EXIT_MIN_WAIT_MS

        val checkSelectionBack = images.hasServerImage(Images.CardSelectionBack)
        val requireResolvedServants = !servantTracker.isServantFaceCardCheckSkipped &&
            servantTracker.frontlineVisionLocks.isNotEmpty()
        val maxIterations = maxOf(
            CARD_EARLY_EXIT_MAX_ITERATIONS,
            (maxWaitMs / CARD_EARLY_EXIT_POLL_INTERVAL_MS).toInt() + 2,
        )
        var iterations = 0
        while (iterations < maxIterations) {
            iterations++
            val parsed = useColor {
                useSameSnapIn {
                    val settled = runCatching {
                        val backVisible = !checkSelectionBack ||
                            locations.attack.selectionBackRegion.exists(images[Images.CardSelectionBack])
                        if (!backVisible) {
                            false
                        } else {
                            api.withRegionPattern(locations.scriptArea, "battle-vision-cards-settled") { screenshot ->
                                hook.areBigCardsVisuallySettled(screenshot)
                            }
                        }
                    }.getOrDefault(false)
                    if (settled) {
                        servantTracker.clearAttackCardCache()
                        card.readCommandCards()
                    } else {
                        null
                    }
                }
            }
            if (parsed != null) {
                val allTypesKnown = parsed.size == 5 &&
                    parsed.all { it.isStunned || it.type != CardTypeEnum.Unknown }
                val hasAmbiguousDuplicate = parsed.any { it.isAmbiguousDuplicate }
                val allServantsKnown = !requireResolvedServants ||
                    parsed.all { it.isStunned || it.servant != TeamSlot.Unknown || it.isAmbiguousDuplicate }
                // Allow one extra poll on ambiguous same-form duplicates so any late-fading Support
                // badge has a chance to settle, then exit cleanly instead of timing out the full cap.
                val duplicateBadgeSettled = !hasAmbiguousDuplicate || iterations >= 2
                if (allTypesKnown && allServantsKnown && duplicateBadgeSettled) {
                    val wallElapsedMs = ((System.nanoTime() - wallStartNs) / 1_000_000L).coerceAtLeast(0L)
                    hook.onTraceEvent(
                        category = "attack_cards",
                        action = "early_exit",
                        detail = "iterations=$iterations,wallMs=$wallElapsedMs,ambiguousDup=$hasAmbiguousDuplicate",
                        elapsedMs = elapsedMs,
                        isSevere = false,
                    )
                    return parsed
                }
            }

            val wallElapsedMs = ((System.nanoTime() - wallStartNs) / 1_000_000L).coerceAtLeast(0L)
            val remainingMs = maxWaitMs - elapsedMs
            val wallRemainingMs = wallBudgetMs - wallElapsedMs
            if (remainingMs <= 0L || wallRemainingMs <= 0L) {
                break
            }
            val sleepMs = CARD_EARLY_EXIT_POLL_INTERVAL_MS
                .coerceAtMost(remainingMs)
                .coerceAtMost(wallRemainingMs)
            sleepMs.milliseconds.wait()
            elapsedMs += sleepMs
        }

        val wallElapsedBeforeFinalMs = ((System.nanoTime() - wallStartNs) / 1_000_000L).coerceAtLeast(0L)
        val finalRemainingMs = (maxWaitMs - elapsedMs).coerceAtMost(wallBudgetMs - wallElapsedBeforeFinalMs)
        if (finalRemainingMs > 0L) {
            finalRemainingMs.milliseconds.wait()
            elapsedMs += finalRemainingMs
        }

        // Never return a stale partial frame on timeout: emit severe trace + clear cached NPs
        // and capture the final parse on ONE shared color snapshot (A3, zero double-capture).
        val wallElapsedMs = ((System.nanoTime() - wallStartNs) / 1_000_000L).coerceAtLeast(0L)
        return useColor {
            useSameSnapIn {
                runCatching {
                    api.withRegionPattern(locations.scriptArea, "battle-vision-cards-timeout") { timeoutSnap ->
                        hook.onTraceEvent(
                            category = "attack_cards",
                            action = "timeout",
                            detail = "maxWaitMs=$maxWaitMs,wallBudgetMs=$wallBudgetMs,wallMs=$wallElapsedMs,iterations=$iterations",
                            elapsedMs = elapsedMs,
                            isSevere = true,
                            screenshot = timeoutSnap,
                        )
                    }
                }.onFailure {
                    hook.onTraceEvent(
                        category = "attack_cards",
                        action = "timeout",
                        detail = "maxWaitMs=$maxWaitMs,wallBudgetMs=$wallBudgetMs,wallMs=$wallElapsedMs,iterations=$iterations",
                        elapsedMs = elapsedMs,
                        isSevere = true,
                    )
                }
                servantTracker.clearAttackCardCache()
                card.readCommandCards()
            }
        }
    }

    fun performBattle() {
        caster.attackOrder = ""
        prefs.waitBeforeTurn.wait()

        onTurnStarted()

        if (battleConfig.addRaidTurnDelay) {
            battleConfig.raidTurnDelaySeconds.seconds.wait()
        }

        servantTracker.beginTurn()

        telemetryHook?.onTurnStarted(
            stage = state.stage,
            turn = state.turn,
            frontlineLocks = servantTracker.frontlineVisionLocks,
            supportFieldSlot = servantTracker.supportFieldSlot,
        )

        when (turnHook?.tryPerformTurn(state.stage, state.turn)) {
            BattleTurnHookResult.Handled -> {
                0.5.seconds.wait()
                return
            }
            BattleTurnHookResult.PauseBattle -> {
                throw AutoBattle.BattleExitException(AutoBattle.ExitReason.Paused)
            }
            BattleTurnHookResult.Fallthrough, null -> Unit
        }

        val npUsage = autoSkill.execute(state.stage, state.turn)
        skillSpam.spamSkills()

        val cards = clickAttack()
            .takeUnless { shouldShuffle(it, npUsage) }
            ?: shuffleCards()

        card.clickCommandCards(cards, npUsage)

        0.5.seconds.wait()
    }

    private fun shouldShuffle(cards: List<ParsedCard>, npUsage: NPUsage): Boolean {
        // Not this wave
        if (state.stage != (battleConfig.shuffleCardsWave - 1)) {
            return false
        }

        // Already shuffled
        if (state.shuffled) {
            return false
        }

        return shuffleChecker.shouldShuffle(
            mode = battleConfig.shuffleCards,
            cards = cards,
            npUsage = npUsage,
        )
    }

    private fun shuffleCards(): List<ParsedCard> {
        locations.attack.backClick.click()

        caster.castMasterSkill(Skill.Master.C)
        state.shuffled = true

        return clickAttack()
    }

    private fun onTurnStarted() {
        val runTurnStart = {
            useSameSnapIn {
                stageTracker.checkCurrentStage()

                state.nextTurn()

                if (battleConfig.autoChooseTarget) {
                    autoChooseTarget.choose()
                }
            }
        }
        // When ONNX vision is active and no raid turn delay will immediately invalidate the frame,
        // take the turn-start snapshot in color so ServantTracker.beginTurn() (and any turnHook
        // observation / initial Caster baseline) can reuse it with zero extra captures (A4).
        if (api is SnapshotAutomataApi && servantTracker.visionHook?.isOnnxRecognitionEnabled == true && !battleConfig.addRaidTurnDelay) {
            useColor(runTurnStart)
        } else {
            runTurnStart()
        }
    }

    companion object {
        const val CARD_EARLY_EXIT_MIN_WAIT_MS = 400L
        const val CARD_EARLY_EXIT_POLL_INTERVAL_MS = 120L
        const val CARD_EARLY_EXIT_MAX_ITERATIONS = 30
        const val CARD_EARLY_EXIT_SAFETY_CEILING_MS = 4000L
    }
}
