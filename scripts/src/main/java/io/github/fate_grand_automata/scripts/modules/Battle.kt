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
import io.github.lib_automata.dagger.ScriptScope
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
class Battle @Inject constructor(
    api: IFgoAutomataApi,
    private val servantTracker: ServantTracker,
    private val state: BattleState,
    private val battleConfig: IBattleConfig,
    private val autoSkill: AutoSkill,
    private val caster: Caster,
    private val card: Card,
    private val skillSpam: SkillSpam,
    private val shuffleChecker: ShuffleChecker,
    private val stageTracker: StageTracker,
    private val autoChooseTarget: AutoChooseTarget,
) : IFgoAutomataApi by api {
    var turnHook: BattleTurnHook? = null

    init {
        prefs.stopAfterThisRun = false
        state.markStartTime()

        resetState()
    }

    fun resetState() {
        // Don't increment no. of runs if we're just clicking on quest again and again
        // This can happen due to lags introduced during some events
        if (state.stage != -1) {
            state.nextRun()

            servantTracker.nextRun()

            prefs.updateCompletedRuns(state.runs)

            turnHook?.onBattleReset(state.runs)
        }

        if (prefs.stopAfterThisRun) {
            prefs.stopAfterThisRun = false
            throw AutoBattle.BattleExitException(AutoBattle.ExitReason.StopAfterThisRun)
        }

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
        val maxWaitMs = prefs.waitBeforeCards.inWholeMilliseconds
        if (hook == null || maxWaitMs <= CARD_EARLY_EXIT_MIN_WAIT_MS) {
            prefs.waitBeforeCards.wait()
            return card.readCommandCards()
        }

        // Low-burden early-exit polling: skip unavoidable flip-in animation (400ms), then gate
        // full card parsing behind a <1ms pixel check with adaptive serial intervals capped at waitBeforeCards.
        val minWaitStartNs = System.nanoTime()
        CARD_EARLY_EXIT_MIN_WAIT_MS.milliseconds.wait()
        var elapsedMs = maxOf(
            CARD_EARLY_EXIT_MIN_WAIT_MS,
            (System.nanoTime() - minWaitStartNs) / 1_000_000L,
        )

        val requireResolvedServants = !prefs.skipServantFaceCardCheck &&
            servantTracker.frontlineVisionLocks.isNotEmpty()
        var lastParsed: List<ParsedCard>? = null
        var iterations = 0
        while (iterations < CARD_EARLY_EXIT_MAX_ITERATIONS) {
            iterations++
            val iterStartNs = System.nanoTime()
            val visuallySettled = runCatching {
                useColor {
                    useSameSnapIn {
                        locations.scriptArea.getPattern("battle-vision-cards-settled").use { screenshot ->
                            hook.areBigCardsVisuallySettled(screenshot)
                        }
                    }
                }
            }.getOrDefault(true)

            if (visuallySettled) {
                servantTracker.clearAttackCardCache()
                val parsed = card.readCommandCards()
                lastParsed = parsed
                val allTypesKnown = parsed.size == 5 && parsed.all { it.type != CardTypeEnum.Unknown }
                val allServantsKnown = !requireResolvedServants || parsed.all { it.servant != TeamSlot.Unknown }
                if (allTypesKnown && allServantsKnown) {
                    return parsed
                }
            }

            val workMs = ((System.nanoTime() - iterStartNs) / 1_000_000L).coerceAtLeast(0L)
            elapsedMs += workMs
            val remainingMs = maxWaitMs - elapsedMs
            if (remainingMs <= 0L) {
                break
            }
            val sleepMs = maxOf(CARD_EARLY_EXIT_POLL_INTERVAL_MS, workMs).coerceAtMost(remainingMs)
            val sleepStartNs = System.nanoTime()
            sleepMs.milliseconds.wait()
            elapsedMs += maxOf(sleepMs, (System.nanoTime() - sleepStartNs) / 1_000_000L)
        }

        return lastParsed ?: card.readCommandCards()
    }

    fun performBattle() {
        prefs.waitBeforeTurn.wait()

        onTurnStarted()

        if (battleConfig.addRaidTurnDelay) {
            battleConfig.raidTurnDelaySeconds.seconds.wait()
        }

        servantTracker.beginTurn()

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

    private fun onTurnStarted() = useSameSnapIn {
        stageTracker.checkCurrentStage()

        state.nextTurn()

        if (battleConfig.autoChooseTarget) {
            autoChooseTarget.choose()
        }
    }

    companion object {
        const val CARD_EARLY_EXIT_MIN_WAIT_MS = 400L
        const val CARD_EARLY_EXIT_POLL_INTERVAL_MS = 120L
        const val CARD_EARLY_EXIT_MAX_ITERATIONS = 30
    }
}
