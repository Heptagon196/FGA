package io.github.fate_grand_automata.scripts.models

import io.github.fate_grand_automata.scripts.prefs.IBattleConfig
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferences

/**
 * Immutable per-run battle execution plan constructed atomically at a confirmed between-run
 * boundary. Bundling all script-scoped battle & support configuration objects ensures that
 * swapping a plan never exposes a half-updated configuration across modules.
 */
data class BattleRunPlan(
    val revision: Long,
    val battleConfig: IBattleConfig,
    val autoSkillCommand: AutoSkillCommand,
    val cardPriority: CardPriorityPerWave,
    val servantPriority: ServantPriorityPerWave,
    val spamConfig: SpamConfigPerTeamSlot,
    val supportPrefs: ISupportPreferences,
) {
    companion object {
        /**
         * Atomically parses and snapshots all derived run-scoped structures from [battleConfig].
         * Throws immediately on any parse/validation error before any runtime state is mutated.
         */
        fun fromBattleConfig(battleConfig: IBattleConfig, revision: Long = 0L): BattleRunPlan =
            BattleRunPlan(
                revision = revision,
                battleConfig = battleConfig,
                autoSkillCommand = AutoSkillCommand.parse(battleConfig.skillCommand),
                cardPriority = battleConfig.cardPriority,
                servantPriority = battleConfig.servantPriority,
                spamConfig = SpamConfigPerTeamSlot(battleConfig.spam),
                supportPrefs = battleConfig.support,
            )
    }
}
