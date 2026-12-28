package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.models.FieldSlot
import io.github.fate_grand_automata.scripts.models.ServantTarget
import io.github.fate_grand_automata.scripts.models.Skill
import io.github.fate_grand_automata.scripts.models.SkillSpamConfig
import io.github.fate_grand_automata.scripts.models.SkillSpamTarget
import io.github.fate_grand_automata.scripts.models.SpamConfigPerTeamSlot
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.fate_grand_automata.scripts.models.skills
import io.github.lib_automata.Pattern
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

@ScriptScope
class SkillSpam private constructor(
    api: IFgoAutomataApi,
    private val servantTracker: ServantTracker,
    private val state: BattleState,
    private val planHolder: BattleRunPlanHolder?,
    private val fallbackSpamConfig: SpamConfigPerTeamSlot?,
    private val caster: Caster,
) : IFgoAutomataApi by api {
    @Inject
    constructor(
        api: IFgoAutomataApi,
        servantTracker: ServantTracker,
        state: BattleState,
        planHolder: BattleRunPlanHolder,
        caster: Caster,
    ) : this(
        api = api,
        servantTracker = servantTracker,
        state = state,
        planHolder = planHolder,
        fallbackSpamConfig = null,
        caster = caster,
    )

    constructor(
        api: IFgoAutomataApi,
        servantTracker: ServantTracker,
        state: BattleState,
        spamConfig: SpamConfigPerTeamSlot,
        caster: Caster,
    ) : this(
        api = api,
        servantTracker = servantTracker,
        state = state,
        planHolder = null,
        fallbackSpamConfig = spamConfig,
        caster = caster,
    )

    private val spamConfig: SpamConfigPerTeamSlot
        get() = planHolder?.current?.spamConfig ?: fallbackSpamConfig!!

    companion object {
        val skillSpamDelay = 0.25.seconds
    }

    private data class CandidateSkill(
        val servantSlot: FieldSlot,
        val skill: Skill.Servant,
        val skillImage: Pattern,
        val config: SkillSpamConfig,
    )

    fun spamSkills() {
        val candidates = buildList {
            for (servantSlot in FieldSlot.list) {
                val skills = servantSlot.skills()
                val teamSlot = servantTracker.deployed[servantSlot] ?: continue
                val servantSpamConfig = spamConfig[teamSlot]

                servantSpamConfig.skills.forEachIndexed { skillIndex, skillSpamConfig ->
                    if (caster.canSpam(skillSpamConfig.spam) && (state.stage + 1) in skillSpamConfig.waves) {
                        val skillImage = servantTracker
                            .checkImages[teamSlot]
                            ?.skills
                            ?.getOrNull(skillIndex)

                        if (skillImage != null) {
                            add(
                                CandidateSkill(
                                    servantSlot = servantSlot,
                                    skill = skills[skillIndex],
                                    skillImage = skillImage,
                                    config = skillSpamConfig,
                                ),
                            )
                        }
                    }
                }
            }
        }

        if (candidates.isEmpty()) return

        var index = 0
        while (index < candidates.size) {
            // Wait once for skill icons to settle before scanning consecutive on-CD skills,
            // then re-wait and re-snapshot after any skill is actually cast (preserving cooldown reduction).
            skillSpamDelay.wait()

            var readyIndex = -1
            val remaining = candidates.size - index
            if (remaining == 1) {
                val candidate = candidates[index]
                if (candidate.skillImage in locations.battle.imageRegion(candidate.skill)) {
                    readyIndex = index
                }
                index++
            } else {
                useSameSnapIn {
                    while (index < candidates.size) {
                        val candidate = candidates[index]
                        if (candidate.skillImage in locations.battle.imageRegion(candidate.skill)) {
                            readyIndex = index
                            index++
                            break
                        }
                        index++
                    }
                }
            }

            if (readyIndex >= 0) {
                val ready = candidates[readyIndex]
                val target = ready.config.determineTarget(ready.servantSlot)
                caster.castServantSkill(ready.skill, target)
            }
        }
    }

    private fun SkillSpamConfig.determineTarget(fieldSlot: FieldSlot) = when (target) {
        SkillSpamTarget.None -> null

        SkillSpamTarget.Self -> when (fieldSlot) {
            FieldSlot.A -> ServantTarget.A
            FieldSlot.B -> ServantTarget.B
            FieldSlot.C -> ServantTarget.C
        }

        SkillSpamTarget.Slot1 -> ServantTarget.A

        SkillSpamTarget.Slot2 -> ServantTarget.B

        SkillSpamTarget.Slot3 -> ServantTarget.C

        SkillSpamTarget.Left -> ServantTarget.Left

        SkillSpamTarget.Right -> ServantTarget.Right
    }
}
