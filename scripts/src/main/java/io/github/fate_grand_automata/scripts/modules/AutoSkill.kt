package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.models.AutoSkillAction
import io.github.fate_grand_automata.scripts.models.AutoSkillCommand
import io.github.fate_grand_automata.scripts.models.NPUsage
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject

@ScriptScope
class AutoSkill private constructor(
    api: IFgoAutomataApi,
    private val planHolder: BattleRunPlanHolder?,
    private val fallbackSkillCommand: AutoSkillCommand?,
    private val caster: Caster,
) : IFgoAutomataApi by api {
    @Inject
    constructor(
        api: IFgoAutomataApi,
        planHolder: BattleRunPlanHolder,
        caster: Caster,
    ) : this(
        api = api,
        planHolder = planHolder,
        fallbackSkillCommand = null,
        caster = caster,
    )

    constructor(
        api: IFgoAutomataApi,
        skillCommand: AutoSkillCommand,
        caster: Caster,
    ) : this(
        api = api,
        planHolder = null,
        fallbackSkillCommand = skillCommand,
        caster = caster,
    )

    private val skillCommand: AutoSkillCommand
        get() = planHolder?.current?.autoSkillCommand ?: fallbackSkillCommand!!

    private fun act(action: AutoSkillAction) = when (action) {
        is AutoSkillAction.Atk -> {}
        is AutoSkillAction.ServantSkill -> caster.castServantSkill(action.skill, action.targets)
        is AutoSkillAction.MasterSkill -> caster.castMasterSkill(action.skill, action.target)
        is AutoSkillAction.CommandSpell -> caster.castCommandSpell(action.skill, action.target)
        is AutoSkillAction.TargetEnemy -> caster.selectEnemyTarget(action.enemy)
        is AutoSkillAction.OrderChange -> caster.orderChange(action)
    }

    fun execute(stage: Int, turn: Int): NPUsage {
        val commandList = skillCommand[stage, turn]
        var npUsage = NPUsage.none

        if (commandList.isNotEmpty()) {
            for (action in commandList) {
                if (action is AutoSkillAction.Atk) {
                    npUsage = action.toNPUsage()
                }

                act(action)
            }
        }

        return npUsage
    }
}
