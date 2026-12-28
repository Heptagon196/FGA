package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.models.AutoSkillCommand
import io.github.fate_grand_automata.scripts.models.BattleRunPlan
import io.github.fate_grand_automata.scripts.models.CardPriorityPerWave
import io.github.fate_grand_automata.scripts.models.ServantPriorityPerWave
import io.github.fate_grand_automata.scripts.models.SpamConfigPerTeamSlot
import io.github.fate_grand_automata.scripts.prefs.IBattleConfig
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferences
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject

/**
 * `@ScriptScope` holder for the active immutable [BattleRunPlan].
 *
 * Script-scoped config consumers (`Battle`, `AutoSkill`, `SkillSpam`, `Card`,
 * `FaceCardPriority`, `Support`, `PreferredSupportSelection`) read from [current]
 * so a single atomic [swapOnScriptThread] at a confirmed between-run boundary updates
 * every consumer together with zero partial/half-updated state.
 */
@ScriptScope
class BattleRunPlanHolder private constructor(
    initialPlan: BattleRunPlan,
    private val enforceOwnerThread: Boolean,
) {
    private val ownerThread: Thread = Thread.currentThread()

    @Volatile
    var current: BattleRunPlan = initialPlan
        private set

    @Inject
    constructor(
        battleConfig: IBattleConfig,
        autoSkillCommand: AutoSkillCommand,
        cardPriority: CardPriorityPerWave,
        servantPriority: ServantPriorityPerWave,
        spamConfig: SpamConfigPerTeamSlot,
        supportPrefs: ISupportPreferences,
    ) : this(
        initialPlan = BattleRunPlan(
            revision = 0L,
            battleConfig = battleConfig,
            autoSkillCommand = autoSkillCommand,
            cardPriority = cardPriority,
            servantPriority = servantPriority,
            spamConfig = spamConfig,
            supportPrefs = supportPrefs,
        ),
        enforceOwnerThread = true,
    )

    constructor(initialPlan: BattleRunPlan) : this(
        initialPlan = initialPlan,
        enforceOwnerThread = false,
    )

    /**
     * Atomically replaces [current] on the script thread during `NEXT_RUN_COMMITTED`.
     */
    fun swapOnScriptThread(next: BattleRunPlan) {
        if (enforceOwnerThread) {
            check(Thread.currentThread() === ownerThread) {
                "BattleRunPlanHolder.swapOnScriptThread must be called on the script thread"
            }
        }
        current = next
    }
}
