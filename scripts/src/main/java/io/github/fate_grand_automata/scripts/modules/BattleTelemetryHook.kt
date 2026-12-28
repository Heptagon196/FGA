package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.models.FieldSlot
import io.github.fate_grand_automata.scripts.models.OrderChangeMember
import io.github.fate_grand_automata.scripts.models.ServantTarget
import io.github.fate_grand_automata.scripts.models.Skill

/**
 * Lightweight passive telemetry hook attached to [Battle] and [Caster] so both legacy AutoSkill
 * and conditional battles emit live turn/wave/frontline progress and record skill/order-change steps.
 */
interface BattleTelemetryHook {
    fun onBattleReset(completedRuns: Int) {}

    fun onTurnStarted(
        stage: Int,
        turn: Int,
        frontlineLocks: Map<FieldSlot, FrontlineVisionLock>,
        supportFieldSlot: FieldSlot?,
    ) {}

    fun onSkillCast(
        skill: Skill,
        targets: List<ServantTarget>,
    ) {}

    fun onOrderChange(
        starting: OrderChangeMember.Starting,
        sub: OrderChangeMember.Sub,
        frontlineLocks: Map<FieldSlot, FrontlineVisionLock>,
        supportFieldSlot: FieldSlot?,
    ) {}
}
