package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.enums.SpamEnum
import io.github.fate_grand_automata.scripts.models.AutoSkillAction
import io.github.fate_grand_automata.scripts.models.CommandCard
import io.github.fate_grand_automata.scripts.models.EnemyTarget
import io.github.fate_grand_automata.scripts.models.FieldSlot
import io.github.fate_grand_automata.scripts.models.OrderChangeMember
import io.github.fate_grand_automata.scripts.models.ServantTarget
import io.github.fate_grand_automata.scripts.models.Skill
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.lib_automata.Location
import io.github.lib_automata.Pattern
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@ScriptScope
class Caster @Inject constructor(
    api: IFgoAutomataApi,
    private val state: BattleState,
    private val servantTracker: ServantTracker,
) : IFgoAutomataApi by api {
    private var skillConfirmation: Boolean? = null

    // TODO: Shouldn't be here ideally.
    //  Once we add more spam modes, Skill spam and NP spam can have their own variants.
    fun canSpam(spam: SpamEnum): Boolean {
        val weCanSpam = spam == SpamEnum.Spam
        val weAreInDanger = spam == SpamEnum.Danger &&
            state.chosenTarget != null

        return weCanSpam || weAreInDanger
    }

    /**
     * @return true if the battle screen is shown within [timeout].
     * A short animation can end before the screen is seen to vanish, so only the screen's return is checked.
     */
    private fun waitForAnimationToFinish(timeout: Duration = 5.seconds): Boolean {
        val img = images[Images.BattleScreen]
        // slow devices need this. do not remove.
        locations.battle.screenCheckRegion.waitVanish(img, 2.seconds)
        return locations.battle.screenCheckRegion.exists(img, timeout)
    }

    private fun confirmCommandSpell(): Boolean = locations.battle.master.cancelCommandSpellRegion.exists(
        images[Images.Cancel],
        timeout = 2.seconds,
    )

    private fun confirmSkillUse() {
        if (skillConfirmation == null) {
            skillConfirmation = locations.battle.skillUseRegion.exists(images[Images.SkillUse], 0.5.seconds)
        }
        if (skillConfirmation == true) {
            locations.battle.skillOkClick.click()
        }
    }

    private fun castSkill(skill: Skill, target: ServantTarget?) = castSkill(skill, listOfNotNull(target))

    private fun castSkill(skill: Skill, targets: List<ServantTarget>) {
        val canEarlyExitFirstTarget = servantTracker.visionHook != null &&
            skill !is Skill.CommandSpell &&
            skillConfirmation != true &&
            targets.firstOrNull()?.let { it != ServantTarget.Transform } == true &&
            prefs.skillDelay.inWholeMilliseconds > TARGET_DIALOG_MIN_WAIT_MS
        val battleVisibleBeforeSkill = if (canEarlyExitFirstTarget) {
            images[Images.BattleScreen] in locations.battle.screenCheckRegion
        } else {
            false
        }

        when (skill) {
            is Skill.Master -> locations.battle.master.locate(skill)
            is Skill.Servant -> locations.battle.locate(skill)
            is Skill.CommandSpell -> locations.battle.master.locate(skill)
        }.click()

        if (skill is Skill.CommandSpell) {
            // has an extra confirmation window

            0.5.seconds.wait()
            val isCommandSpellExist = confirmCommandSpell()
            if (isCommandSpellExist) {
                locations.battle.skillOkClick.click()
            } else {
                throw AutoBattle.BattleExitException(AutoBattle.ExitReason.OutOfCommandSpells)
            }

            0.5.seconds.wait()
        } else {
            confirmSkillUse()
        }

        targets.forEachIndexed { index, target ->
            waitBeforeSkillTarget(
                skill = skill,
                target = target,
                isFirstTarget = index == 0,
                battleVisibleBeforeSkill = battleVisibleBeforeSkill,
            )

            selectSkillTarget(target)
        }

        // Close the window that opens up if skill is on cool-down
        // Also triggers skill speedup for FGO servers with that feature
        // If we wait for too long here, the vanishing Attack button will not be detected in waitForAnimationToFinish()
        locations.battle.extraInfoWindowCloseClick.click()

        if (targets.contains(ServantTarget.Transform)) {
            // The transformation animation is long
            waitForAnimationToFinish(15.seconds)
            val slot = when (skill) {
                Skill.Servant.B3 -> FieldSlot.B
                Skill.Servant.C3 -> FieldSlot.C
                else -> FieldSlot.A
            }
            servantTracker.servantTransformed(slot)
        } else {
            val isBattleScreenBack = waitForAnimationToFinish()

            // A skill can change the NP card type (e.g. Emiya S3, Space Ishtar S2).
            // Delegate to ServantTracker so Chaldea-backed vision locks resolve it with 0 dialogs,
            // while vanilla FGA / legacy indices preserve details-dialog re-reads.
            if (skill is Skill.Servant) {
                servantTracker.onServantSkillCast(
                    fieldSlot = skill.fieldSlot(),
                    skillNum = skill.skillNum(),
                    targets = targets,
                    isBattleScreenBack = isBattleScreenBack,
                )
            }
        }
    }

    private fun Skill.Servant.fieldSlot() = when (this) {
        in Skill.Servant.list.take(3) -> FieldSlot.A
        in Skill.Servant.list.slice(3..5) -> FieldSlot.B
        else -> FieldSlot.C
    }

    private fun Skill.Servant.skillNum() = when (this) {
        in Skill.Servant.skill1 -> 1
        in Skill.Servant.skill2 -> 2
        else -> 3
    }

    fun castServantSkill(skill: Skill.Servant, target: ServantTarget?) = castSkill(skill, target)

    fun castServantSkill(skill: Skill.Servant, targets: List<ServantTarget>) = castSkill(skill, targets)

    fun selectSkillTarget(target: ServantTarget) {
        val actualTarget = when (target) {
            ServantTarget.A, ServantTarget.B, ServantTarget.C -> {
                val deployed = servantTracker.deployed

                // How many servants on field?
                when (deployed.size) {
                    1 -> ServantTarget.B

                    2 -> {
                        when (target) {
                            ServantTarget.A -> ServantTarget.Left

                            ServantTarget.C -> ServantTarget.Right

                            ServantTarget.B -> {
                                when (null) {
                                    deployed[FieldSlot.A] -> ServantTarget.Left
                                    deployed[FieldSlot.C] -> ServantTarget.Right
                                    else -> ServantTarget.Left // Assume Left when Slot B is empty
                                }
                            }
                        }
                    }

                    else -> target
                }
            }

            else -> target
        }

        locations.battle.locate(actualTarget)?.click()
    }

    private fun openCommandSpellMenu() {
        val commandSpellMatch = locations.battle.master.commandSpellSearchRegion.find(
            images[Images.CommandSpell],
        )
        if (commandSpellMatch != null) {
            Location(commandSpellMatch.region.x, 150).click()
        } else {
            throw AutoBattle.BattleExitException(AutoBattle.ExitReason.OutOfCommandSpells)
        }

        0.5.seconds.wait()
    }

    fun castCommandSpell(skill: Skill.CommandSpell, target: ServantTarget?) {
        openCommandSpellMenu()

        castSkill(skill, target)
    }

    /**
     * Low-burden early-exit wait for the first target-selection dialog (`prefs.skillDelay`).
     *
     * When FGO's in-game skill confirmation is off and the skill is not a Command Spell,
     * the target selection overlay dims the battle screen and hides [Images.BattleScreen] as soon
     * as it finishes popping in (~150-230ms). Multi-dialog follow-up targets (`!isFirstTarget`),
     * Command Spells, and in-game skill confirmation keep the exact original `prefs.skillDelay.wait()`.
     */
    private fun waitBeforeSkillTarget(
        skill: Skill,
        target: ServantTarget,
        isFirstTarget: Boolean,
        battleVisibleBeforeSkill: Boolean,
    ) {
        val maxWaitMs = prefs.skillDelay.inWholeMilliseconds
        if (
            servantTracker.visionHook == null ||
            !battleVisibleBeforeSkill ||
            !isFirstTarget ||
            skill is Skill.CommandSpell ||
            target == ServantTarget.Transform ||
            skillConfirmation == true ||
            maxWaitMs <= TARGET_DIALOG_MIN_WAIT_MS
        ) {
            prefs.skillDelay.wait()
            return
        }

        val minWaitStartNs = System.nanoTime()
        TARGET_DIALOG_MIN_WAIT_MS.milliseconds.wait()
        var elapsedMs = maxOf(
            TARGET_DIALOG_MIN_WAIT_MS,
            (System.nanoTime() - minWaitStartNs) / 1_000_000L,
        )

        var iterations = 0
        while (iterations < TARGET_DIALOG_MAX_ITERATIONS) {
            iterations++
            val iterStartNs = System.nanoTime()
            val battleStillVisible = images[Images.BattleScreen] in locations.battle.screenCheckRegion
            if (!battleStillVisible) {
                return
            }

            val workMs = ((System.nanoTime() - iterStartNs) / 1_000_000L).coerceAtLeast(0L)
            elapsedMs += workMs
            val remainingMs = maxWaitMs - elapsedMs
            if (remainingMs <= 0L) {
                return
            }
            val sleepMs = maxOf(TARGET_DIALOG_POLL_INTERVAL_MS, workMs).coerceAtMost(remainingMs)
            val sleepStartNs = System.nanoTime()
            sleepMs.milliseconds.wait()
            elapsedMs += maxOf(sleepMs, (System.nanoTime() - sleepStartNs) / 1_000_000L)
        }
    }

    private fun openMasterSkillMenu() {
        val stripRegion = locations.battle.master.masterSkillStripRegion
        val beforeStrip = runCatching { stripRegion.getPattern("master-skill-before") }.getOrNull()

        locations.battle.master.masterSkillOpenClick.click()

        if (beforeStrip == null) {
            MASTER_MENU_MAX_WAIT_MS.milliseconds.wait()
            return
        }

        // Low-burden drawer settle detection (<1ms template check, zero ONNX):
        // 1. Skip unavoidable slide-in起步 animation (200ms).
        // 2. Poll serially up to the original 1.5s ceiling with adaptive interval max(100ms, workMs).
        // 3. Exit early only once the A..C strip BOTH differs from pre-click background (<0.78)
        //    AND matches the previous opened probe (>=0.94), proving the drawer finished sliding.
        var prevOpenedStrip: Pattern? = null
        try {
            val minWaitStartNs = System.nanoTime()
            MASTER_MENU_MIN_WAIT_MS.milliseconds.wait()
            var elapsedMs = maxOf(
                MASTER_MENU_MIN_WAIT_MS,
                (System.nanoTime() - minWaitStartNs) / 1_000_000L,
            )

            var iterations = 0
            while (iterations < MASTER_MENU_MAX_ITERATIONS) {
                iterations++
                val iterStartNs = System.nanoTime()
                val currentStrip = runCatching { stripRegion.getPattern("master-skill-probe") }.getOrNull()
                if (currentStrip != null) {
                    val stillMatchesBackground =
                        currentStrip.findBestMatch(beforeStrip, MASTER_MENU_CHANGED_SIMILARITY) != null
                    if (!stillMatchesBackground) {
                        val previous = prevOpenedStrip
                        if (previous != null && currentStrip.findBestMatch(previous, MASTER_MENU_SETTLED_SIMILARITY) != null) {
                            currentStrip.close()
                            return
                        }
                        previous?.close()
                        prevOpenedStrip = currentStrip
                    } else {
                        currentStrip.close()
                        prevOpenedStrip?.close()
                        prevOpenedStrip = null
                    }
                }

                val workMs = ((System.nanoTime() - iterStartNs) / 1_000_000L).coerceAtLeast(0L)
                elapsedMs += workMs
                val remainingMs = MASTER_MENU_MAX_WAIT_MS - elapsedMs
                if (remainingMs <= 0L) {
                    return
                }
                val sleepMs = maxOf(MASTER_MENU_POLL_INTERVAL_MS, workMs).coerceAtMost(remainingMs)
                val sleepStartNs = System.nanoTime()
                sleepMs.milliseconds.wait()
                elapsedMs += maxOf(sleepMs, (System.nanoTime() - sleepStartNs) / 1_000_000L)
            }
        } finally {
            prevOpenedStrip?.close()
            beforeStrip.close()
        }
    }

    fun castMasterSkill(skill: Skill.Master, target: ServantTarget? = null) {
        openMasterSkillMenu()

        castSkill(skill, target)
    }

    fun orderChange(action: AutoSkillAction.OrderChange) {
        val startingSlot = when (action.starting) {
            OrderChangeMember.Starting.A -> FieldSlot.A
            OrderChangeMember.Starting.B -> FieldSlot.B
            OrderChangeMember.Starting.C -> FieldSlot.C
        }
        val prevEntityId = servantTracker.resolveFrontlineEntityId(startingSlot)

        openMasterSkillMenu()

        // Click on order change skill
        locations.battle.master.locate(Skill.Master.C).click()

        confirmSkillUse()

        0.3.seconds.wait()

        locations.battle.locate(action.starting).click()
        locations.battle.locate(action.sub).click()

        0.3.seconds.wait()

        locations.battle.orderChangeOkClick.click()

        // Extra wait to allow order change dialog to close
        0.3.seconds.wait()
        // speed up animation
        locations.battle.extraInfoWindowCloseClick.click()

        waitForAnimationToFinish(15.seconds)

        val hook = servantTracker.visionHook
        val maxWaitMs = prefs.waitAfterOrderChange.inWholeMilliseconds
        if (hook == null || maxWaitMs <= ORDER_CHANGE_EARLY_EXIT_MIN_WAIT_MS) {
            // Extra wait for the lag introduced by Order change
            prefs.waitAfterOrderChange.wait()
            servantTracker.orderChanged(action.starting, action.sub)
            return
        }

        // Low-burden early-exit polling: skip unavoidable swap settle (400ms), gate Stage-1
        // frontline detection behind the <1ms BattleScreen check, and exit as soon as the
        // swapped slot's vision entityId updates (reusing the detected locks).
        val minWaitStartNs = System.nanoTime()
        ORDER_CHANGE_EARLY_EXIT_MIN_WAIT_MS.milliseconds.wait()
        var elapsedMs = maxOf(
            ORDER_CHANGE_EARLY_EXIT_MIN_WAIT_MS,
            (System.nanoTime() - minWaitStartNs) / 1_000_000L,
        )

        var iterations = 0
        while (iterations < ORDER_CHANGE_EARLY_EXIT_MAX_ITERATIONS) {
            iterations++
            val iterStartNs = System.nanoTime()
            val battleVisible = images[Images.BattleScreen] in locations.battle.screenCheckRegion
            if (battleVisible) {
                val detected = runCatching {
                    useColor {
                        useSameSnapIn {
                            locations.scriptArea.getPattern("battle-vision-order-change").use { screenshot ->
                                hook.detectFrontline(screenshot)
                            }
                        }
                    }
                }.getOrNull()
                val swappedLock = detected?.get(startingSlot)
                if (swappedLock != null) {
                    val swappedEntityId = servantTracker.resolveLockEntityId(swappedLock)
                    val swappedConfirmed = if (prevEntityId != null) {
                        swappedEntityId != null && swappedEntityId != prevEntityId
                    } else {
                        swappedLock.score >= ORDER_CHANGE_UNKEYED_MIN_SCORE
                    }
                    if (swappedConfirmed) {
                        servantTracker.updateFrontlineVisionLocks(detected)
                        servantTracker.orderChanged(action.starting, action.sub, skipVisionRefresh = true)
                        return
                    }
                }
            }

            val workMs = ((System.nanoTime() - iterStartNs) / 1_000_000L).coerceAtLeast(0L)
            elapsedMs += workMs
            val remainingMs = maxWaitMs - elapsedMs
            if (remainingMs <= 0L) {
                break
            }
            val sleepMs = maxOf(ORDER_CHANGE_EARLY_EXIT_POLL_INTERVAL_MS, workMs).coerceAtMost(remainingMs)
            val sleepStartNs = System.nanoTime()
            sleepMs.milliseconds.wait()
            elapsedMs += maxOf(sleepMs, (System.nanoTime() - sleepStartNs) / 1_000_000L)
        }

        servantTracker.orderChanged(action.starting, action.sub)
    }

    fun selectEnemyTarget(enemy: EnemyTarget) {
        locations.battle.locate(enemy).click()

        0.5.seconds.wait()

        // Exit any extra menu
        locations.battle.extraInfoWindowCloseClick.click()
    }

    fun use(np: CommandCard.NP) {
        locations.attack.clickLocation(np).click()

        // click in top right to exit any cooldown/stun warning
        (locations.battle.extraInfoWindowCloseClick - Location(0, 400)).click()
    }

    fun use(card: CommandCard.Face) {
        locations.attack.clickLocation(card).click()
    }

    companion object {
        const val MASTER_MENU_MIN_WAIT_MS = 200L
        const val MASTER_MENU_MAX_WAIT_MS = 1500L
        const val MASTER_MENU_POLL_INTERVAL_MS = 100L
        const val MASTER_MENU_MAX_ITERATIONS = 20
        const val MASTER_MENU_CHANGED_SIMILARITY = 0.78
        const val MASTER_MENU_SETTLED_SIMILARITY = 0.94

        const val TARGET_DIALOG_MIN_WAIT_MS = 150L
        const val TARGET_DIALOG_POLL_INTERVAL_MS = 80L
        const val TARGET_DIALOG_MAX_ITERATIONS = 25

        const val ORDER_CHANGE_EARLY_EXIT_MIN_WAIT_MS = 400L
        const val ORDER_CHANGE_EARLY_EXIT_POLL_INTERVAL_MS = 150L
        const val ORDER_CHANGE_EARLY_EXIT_MAX_ITERATIONS = 40
        const val ORDER_CHANGE_UNKEYED_MIN_SCORE = 0.55f
    }
}
