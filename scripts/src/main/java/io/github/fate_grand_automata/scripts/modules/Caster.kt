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
import io.github.lib_automata.existsAfterDelay
import io.github.lib_automata.useUninvalidatedSnap
import io.github.lib_automata.withRegionPattern
import io.github.lib_automata.withUninvalidatedSnap
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@ScriptScope
class Caster @Inject constructor(
    private val api: IFgoAutomataApi,
    private val state: BattleState,
    private val servantTracker: ServantTracker,
) : IFgoAutomataApi by api {
    private var skillConfirmation: Boolean? = null

    // Both scripted and conditional attacks use the same caster. Only the first three
    // picks count, since scripted attacks may tap additional fallback face cards.
    internal var attackOrder = ""

    var telemetryHook: BattleTelemetryHook? = null

    /**
     * True when the most recent [castServantSkill], [castMasterSkill], [castCommandSpell], or [orderChange]
     * both saw [Images.BattleScreen] vanish (confirming the action actually triggered) and positively
     * confirmed its return with no subsequent details-dialog interaction.
     */
    var lastCastConfirmedBattleScreen: Boolean = false
        private set

    private data class AnimationWaitResult(
        val battleScreenVanished: Boolean,
        val battleScreenReturned: Boolean,
    )

    // TODO: Shouldn't be here ideally.
    //  Once we add more spam modes, Skill spam and NP spam can have their own variants.
    fun canSpam(spam: SpamEnum): Boolean {
        val weCanSpam = spam == SpamEnum.Spam
        val weAreInDanger = spam == SpamEnum.Danger &&
            state.chosenTarget != null

        return weCanSpam || weAreInDanger
    }

    /**
     * Waits for an action animation to start ([Images.BattleScreen] vanishes) and finish
     * ([Images.BattleScreen] returns within [timeout]), distinguishing whether the screen was
     * observed to vanish vs remaining continuously present.
     */
    private fun waitForAnimationToFinish(timeout: Duration = 5.seconds): AnimationWaitResult {
        val img = images[Images.BattleScreen]
        // slow devices need this. do not remove.
        val vanished = locations.battle.screenCheckRegion.waitVanish(img, 2.seconds)
        // A5a: when BattleScreen visibly vanished, skip the guaranteed-miss t=0ms poll.
        val initialDelay = if (vanished) ANIMATION_RETURN_INITIAL_DELAY_MS.milliseconds else Duration.ZERO
        val returned = api.existsAfterDelay(
            region = locations.battle.screenCheckRegion,
            image = img,
            timeout = timeout,
            initialDelay = initialDelay,
        )
        return AnimationWaitResult(
            battleScreenVanished = vanished,
            battleScreenReturned = returned,
        )
    }

    private fun confirmCommandSpell(): Boolean = locations.battle.master.cancelCommandSpellRegion.exists(
        images[Images.Cancel],
        timeout = 2.seconds,
    )

    private fun confirmSkillUse(captureBeforeOk: Boolean = false): Pattern? {
        if (skillConfirmation == null) {
            skillConfirmation = locations.battle.skillUseRegion.exists(images[Images.SkillUse], 0.5.seconds)
        }
        if (skillConfirmation == true) {
            val beforeOkModal = if (captureBeforeOk) {
                runCatching {
                    api.withUninvalidatedSnap {
                        locations.battle.skillTargetModalRegion.getPattern("skill-modal-before")
                    }
                }.getOrNull()
            } else {
                null
            }
            try {
                locations.battle.skillOkClick.click()
            } catch (e: Throwable) {
                beforeOkModal?.close()
                throw e
            }
            return beforeOkModal
        }
        return null
    }

    private fun castSkill(skill: Skill, target: ServantTarget?) = castSkill(skill, listOfNotNull(target))

    private fun castSkill(skill: Skill, targets: List<ServantTarget>) {
        lastCastConfirmedBattleScreen = false
        val modalEarlyExitEligible = servantTracker.visionHook != null &&
            skill !is Skill.CommandSpell &&
            prefs.skillDelay.inWholeMilliseconds > TARGET_DIALOG_MIN_WAIT_MS

        var beforeModal: Pattern? = null
        try {
            if (
                modalEarlyExitEligible &&
                skillConfirmation != true &&
                targets.firstOrNull()?.let { it != ServantTarget.Transform } == true
            ) {
                beforeModal = runCatching {
                    api.withUninvalidatedSnap {
                        locations.battle.skillTargetModalRegion.getPattern("skill-modal-before")
                    }
                }.getOrNull()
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
                val captureBeforeConfirmOk = modalEarlyExitEligible &&
                    targets.firstOrNull()?.let { it != ServantTarget.Transform } == true
                val confirmBeforeModal = confirmSkillUse(captureBeforeOk = captureBeforeConfirmOk)
                if (skillConfirmation == true) {
                    beforeModal?.close()
                    beforeModal = confirmBeforeModal
                } else {
                    confirmBeforeModal?.close()
                }
            }

            targets.forEachIndexed { index, target ->
                waitBeforeSkillTarget(
                    skill = skill,
                    target = target,
                    targetIndex = index,
                    beforeModal = beforeModal,
                )
                beforeModal?.close()
                beforeModal = null

                val nextTarget = targets.getOrNull(index + 1)
                if (modalEarlyExitEligible && nextTarget != null && nextTarget != ServantTarget.Transform) {
                    beforeModal = runCatching {
                        api.withUninvalidatedSnap {
                            locations.battle.skillTargetModalRegion.getPattern("skill-modal-before")
                        }
                    }.getOrNull()
                }

                selectSkillTarget(target)
            }
        } finally {
            beforeModal?.close()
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
            lastCastConfirmedBattleScreen = false
        } else {
            val animResult = waitForAnimationToFinish()
            val isBattleScreenBack = animResult.battleScreenReturned
            var detailsDialogOpened = false

            // A skill can change the NP card type (e.g. Emiya S3, Space Ishtar S2).
            // Delegate to ServantTracker so Chaldea-backed vision locks resolve it with 0 dialogs,
            // while vanilla FGA / legacy indices preserve details-dialog re-reads.
            if (skill is Skill.Servant) {
                detailsDialogOpened = servantTracker.onServantSkillCast(
                    fieldSlot = skill.fieldSlot(),
                    skillNum = skill.skillNum(),
                    targets = targets,
                    isBattleScreenBack = isBattleScreenBack,
                )
            }
            lastCastConfirmedBattleScreen = animResult.battleScreenVanished &&
                isBattleScreenBack &&
                !detailsDialogOpened
        }
        telemetryHook?.onSkillCast(skill, targets)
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
     * Universal center-modal transition + 2-frame settle early-exit wait for skill target dialogs
     * (`prefs.skillDelay`, with a 2x safety ceiling of [TARGET_DIALOG_SAFETY_CEILING_MS]).
     *
     * Works across standard servant targets (`A/B/C`), multi-dialog choice skills (`index >= 1`),
     * `SpecialTarget`, and `skillConfirmation == true`. Falls back cleanly to exact vanilla
     * `prefs.skillDelay.wait()` when [ServantTracker.visionHook] is null, for Command Spells,
     * for [ServantTarget.Transform], or when [beforeModal] could not be captured.
     */
    private fun waitBeforeSkillTarget(
        skill: Skill,
        target: ServantTarget,
        targetIndex: Int,
        beforeModal: Pattern?,
    ) {
        val hook = servantTracker.visionHook
        val configuredWaitMs = prefs.skillDelay.inWholeMilliseconds
        if (
            hook == null ||
            beforeModal == null ||
            beforeModal.width <= 0 ||
            beforeModal.height <= 0 ||
            skill is Skill.CommandSpell ||
            target == ServantTarget.Transform ||
            configuredWaitMs <= TARGET_DIALOG_MIN_WAIT_MS
        ) {
            prefs.skillDelay.wait()
            return
        }

        val maxWaitMs = maxOf(configuredWaitMs, TARGET_DIALOG_SAFETY_CEILING_MS)
        val modalRegion = locations.battle.skillTargetModalRegion
        var prevChangedModal: Pattern? = null
        var elapsedMs = TARGET_DIALOG_MIN_WAIT_MS
        var iterations = 0
        try {
            TARGET_DIALOG_MIN_WAIT_MS.milliseconds.wait()

            val maxIterations = maxOf(
                TARGET_DIALOG_MAX_ITERATIONS,
                (maxWaitMs / TARGET_DIALOG_POLL_INTERVAL_MS).toInt() + 2,
            )
            while (iterations < maxIterations) {
                iterations++
                var currModal: Pattern? = runCatching { modalRegion.getPattern("skill-modal-probe") }.getOrNull()
                try {
                    if (currModal != null && currModal.width > 0 && currModal.height > 0) {
                        val stillMatchesBefore =
                            currModal.findBestMatch(beforeModal, TARGET_DIALOG_CHANGED_SIMILARITY) != null
                        if (!stillMatchesBefore) {
                            val previous = prevChangedModal
                            if (
                                previous != null &&
                                currModal.findBestMatch(previous, TARGET_DIALOG_SETTLED_SIMILARITY) != null
                            ) {
                                hook.onTraceEvent(
                                    category = "skill_target_modal",
                                    action = "early_exit",
                                    detail = "target=$target,index=$targetIndex,iterations=$iterations",
                                    elapsedMs = elapsedMs,
                                    isSevere = false,
                                )
                                return
                            }
                            previous?.close()
                            prevChangedModal = currModal
                            currModal = null
                        } else {
                            prevChangedModal?.close()
                            prevChangedModal = null
                        }
                    } else {
                        prevChangedModal?.close()
                        prevChangedModal = null
                    }
                } finally {
                    currModal?.close()
                }

                val remainingMs = maxWaitMs - elapsedMs
                if (remainingMs <= 0L) {
                    break
                }
                val sleepMs = TARGET_DIALOG_POLL_INTERVAL_MS.coerceAtMost(remainingMs)
                sleepMs.milliseconds.wait()
                elapsedMs += sleepMs
            }

            val finalRemainingMs = maxWaitMs - elapsedMs
            if (finalRemainingMs > 0L) {
                finalRemainingMs.milliseconds.wait()
                elapsedMs += finalRemainingMs
            }

            runCatching {
                useColor {
                    api.withRegionPattern(locations.scriptArea, "battle-vision-skill-modal-timeout") { timeoutSnap ->
                        hook.onTraceEvent(
                            category = "skill_target_modal",
                            action = "timeout",
                            detail = "target=$target,index=$targetIndex,maxWaitMs=$maxWaitMs,iterations=$iterations",
                            elapsedMs = elapsedMs,
                            isSevere = true,
                            screenshot = timeoutSnap,
                        )
                    }
                }
            }.onFailure {
                hook.onTraceEvent(
                    category = "skill_target_modal",
                    action = "timeout",
                    detail = "target=$target,index=$targetIndex,maxWaitMs=$maxWaitMs,iterations=$iterations",
                    elapsedMs = elapsedMs,
                    isSevere = true,
                )
            }
        } finally {
            prevChangedModal?.close()
        }
    }

    private fun openMasterSkillMenu() {
        val stripRegion = locations.battle.master.masterSkillStripRegion
        val beforeStrip = runCatching {
            api.withUninvalidatedSnap {
                stripRegion.getPattern("master-skill-before")
            }
        }.getOrNull()

        locations.battle.master.masterSkillOpenClick.click()

        if (beforeStrip == null || beforeStrip.width <= 0 || beforeStrip.height <= 0) {
            beforeStrip?.close()
            MASTER_MENU_MAX_WAIT_MS.milliseconds.wait()
            return
        }

        // Low-burden drawer settle detection (<1ms template check, zero ONNX):
        // 1. Skip unavoidable slide-in animation (200ms).
        // 2. Poll serially up to the 2x safety ceiling (3.0s) with logical waitMultiplier budget.
        // 3. Exit early only once the A..C strip BOTH differs from pre-click background (<0.78)
        //    AND matches the previous opened probe (>=0.94), proving the drawer finished sliding.
        var prevOpenedStrip: Pattern? = null
        try {
            MASTER_MENU_MIN_WAIT_MS.milliseconds.wait()
            var elapsedMs = MASTER_MENU_MIN_WAIT_MS

            val maxIterations = maxOf(
                MASTER_MENU_MAX_ITERATIONS,
                (MASTER_MENU_MAX_WAIT_MS / MASTER_MENU_POLL_INTERVAL_MS).toInt() + 2,
            )
            var iterations = 0
            while (iterations < maxIterations) {
                iterations++
                var currentStrip: Pattern? = runCatching { stripRegion.getPattern("master-skill-probe") }.getOrNull()
                try {
                    if (currentStrip != null && currentStrip.width > 0 && currentStrip.height > 0) {
                        val stillMatchesBackground =
                            currentStrip.findBestMatch(beforeStrip, MASTER_MENU_CHANGED_SIMILARITY) != null
                        if (!stillMatchesBackground) {
                            val previous = prevOpenedStrip
                            if (
                                previous != null &&
                                currentStrip.findBestMatch(previous, MASTER_MENU_SETTLED_SIMILARITY) != null
                            ) {
                                servantTracker.visionHook?.onTraceEvent(
                                    category = "master_skill_menu",
                                    action = "early_exit",
                                    detail = "iterations=$iterations",
                                    elapsedMs = elapsedMs,
                                    isSevere = false,
                                )
                                return
                            }
                            previous?.close()
                            prevOpenedStrip = currentStrip
                            currentStrip = null
                        } else {
                            prevOpenedStrip?.close()
                            prevOpenedStrip = null
                        }
                    } else {
                        prevOpenedStrip?.close()
                        prevOpenedStrip = null
                    }
                } finally {
                    currentStrip?.close()
                }

                val remainingMs = MASTER_MENU_MAX_WAIT_MS - elapsedMs
                if (remainingMs <= 0L) {
                    break
                }
                val sleepMs = MASTER_MENU_POLL_INTERVAL_MS.coerceAtMost(remainingMs)
                sleepMs.milliseconds.wait()
                elapsedMs += sleepMs
            }

            val finalRemainingMs = MASTER_MENU_MAX_WAIT_MS - elapsedMs
            if (finalRemainingMs > 0L) {
                finalRemainingMs.milliseconds.wait()
                elapsedMs += finalRemainingMs
            }

            servantTracker.visionHook?.let { hook ->
                runCatching {
                    useColor {
                        api.withRegionPattern(locations.scriptArea, "battle-vision-master-menu-timeout") { timeoutSnap ->
                            hook.onTraceEvent(
                                category = "master_skill_menu",
                                action = "timeout",
                                detail = "maxWaitMs=$MASTER_MENU_MAX_WAIT_MS,iterations=$iterations",
                                elapsedMs = elapsedMs,
                                isSevere = true,
                                screenshot = timeoutSnap,
                            )
                        }
                    }
                }.onFailure {
                    hook.onTraceEvent(
                        category = "master_skill_menu",
                        action = "timeout",
                        detail = "maxWaitMs=$MASTER_MENU_MAX_WAIT_MS,iterations=$iterations",
                        elapsedMs = elapsedMs,
                        isSevere = true,
                    )
                }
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
        lastCastConfirmedBattleScreen = false
        val startingSlot = when (action.starting) {
            OrderChangeMember.Starting.A -> FieldSlot.A
            OrderChangeMember.Starting.B -> FieldSlot.B
            OrderChangeMember.Starting.C -> FieldSlot.C
        }
        val hook = servantTracker.visionHook
        val configuredWaitMs = prefs.waitAfterOrderChange.inWholeMilliseconds
        val willPollEarlyExit = hook != null && hook.isOnnxRecognitionEnabled && configuredWaitMs > ORDER_CHANGE_EARLY_EXIT_MIN_WAIT_MS

        val prevEntityId = servantTracker.resolveFrontlineEntityId(startingSlot)
        var prevIsSupport = false
        var beforePortrait: Pattern? = null

        try {
            if (willPollEarlyExit) {
                // Compare both portraits in the same color mode as the vision probe.
                // A5b: reuse the un-invalidated color frame when zero input/wait occurred since previous capture.
                useColor {
                    api.useUninvalidatedSnap {
                        prevIsSupport = images[Images.ServantCheckSupport] in
                            locations.battle.servantChangeSupportCheckRegion(startingSlot)
                        beforePortrait = runCatching {
                            locations.battle.servantChangeCheckRegion(startingSlot)
                                .getPattern("order-change-before")
                        }.getOrNull()
                    }
                }
            }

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

            val battleImg = images[Images.BattleScreen]
            val vanished = locations.battle.screenCheckRegion.waitVanish(battleImg, 2.seconds)
            // A5a: order-change animation lasts 3.5-5s; conservative initial wait skips guaranteed-miss polls.
            val initialDelay = if (vanished) ORDER_CHANGE_RETURN_INITIAL_DELAY_MS.milliseconds else Duration.ZERO
            val returned = api.existsAfterDelay(
                region = locations.battle.screenCheckRegion,
                image = battleImg,
                timeout = 15.seconds,
                initialDelay = initialDelay,
            )
            val animPlayed = vanished && returned

            if (hook == null || !hook.isOnnxRecognitionEnabled || configuredWaitMs <= ORDER_CHANGE_EARLY_EXIT_MIN_WAIT_MS) {
                // Extra wait for the lag introduced by Order change
                prefs.waitAfterOrderChange.wait()
                servantTracker.orderChanged(action.starting, action.sub)
                lastCastConfirmedBattleScreen = false
                telemetryHook?.onOrderChange(
                    starting = action.starting,
                    sub = action.sub,
                    frontlineLocks = servantTracker.frontlineVisionLocks,
                    supportFieldSlot = servantTracker.supportFieldSlot,
                )
                return
            }

            val maxWaitMs = maxOf(configuredWaitMs, ORDER_CHANGE_SAFETY_CEILING_MS)

            // Low-burden early-exit polling with 2x safety ceiling (10s):
            // Confirms swap on:
            // (a) servantExists && entityId change,
            // (b) servantExists && 2 consecutive grayscale polls confirming Support badge flip (Own <-> Support), or
            // (c) prevEntityId != null && animPlayed && servantExists && swappedLock.score >= 0.65 &&
            //     portrait changed from beforePortrait (< 0.85) && portrait settled across 2 consecutive frames (>= 0.94).
            ORDER_CHANGE_EARLY_EXIT_MIN_WAIT_MS.milliseconds.wait()
            var elapsedMs = ORDER_CHANGE_EARLY_EXIT_MIN_WAIT_MS

            val maxIterations = maxOf(
                ORDER_CHANGE_EARLY_EXIT_MAX_ITERATIONS,
                (maxWaitMs / ORDER_CHANGE_EARLY_EXIT_POLL_INTERVAL_MS).toInt() + 2,
            )
            var prevPortrait: Pattern? = null
            var consecutiveSupportFlipCount = 0
            var iterations = 0
            try {
                while (iterations < maxIterations) {
                    iterations++
                    var battleVisible = false
                    var currIsSupport = prevIsSupport
                    var servantExists = false
                    var currPortrait: Pattern? = null
                    var detected: Map<FieldSlot, FrontlineVisionLock>? = null

                    try {
                        val probeOk = runCatching {
                            useColor {
                                useSameSnapIn {
                                    battleVisible = images[Images.BattleScreen] in locations.battle.screenCheckRegion
                                    if (battleVisible) {
                                        currIsSupport = images[Images.ServantCheckSupport] in
                                            locations.battle.servantChangeSupportCheckRegion(startingSlot)
                                        servantExists = locations.battle.servantPresentRegion(startingSlot)
                                            .exists(images[Images.ServantExist], similarity = 0.70)
                                        currPortrait = runCatching {
                                            locations.battle.servantChangeCheckRegion(startingSlot)
                                                .getPattern("order-change-portrait")
                                        }.getOrNull()
                                        api.withRegionPattern(locations.scriptArea, "battle-vision-order-change") { screenshot ->
                                            detected = hook.detectFrontline(screenshot)
                                        }
                                    }
                                }
                            }
                            true
                        }.getOrDefault(false)

                        if (probeOk && battleVisible) {
                            val swappedLock = detected?.get(startingSlot)
                            val swappedEntityId = swappedLock?.let { servantTracker.resolveLockEntityId(it) }
                            val entityChanged = servantExists &&
                                prevEntityId != null &&
                                swappedEntityId != null &&
                                swappedEntityId != prevEntityId

                            if (servantExists && currIsSupport != prevIsSupport) {
                                consecutiveSupportFlipCount++
                            } else {
                                consecutiveSupportFlipCount = 0
                            }
                            val consecutiveSupportFlipped = servantExists &&
                                consecutiveSupportFlipCount >= ORDER_CHANGE_SUPPORT_FLIP_CONSECUTIVE_POLLS

                            var portraitChangedFromBefore = false
                            var portraitSettledAcross2Frames = false
                            if (!entityChanged && !consecutiveSupportFlipped) {
                                val currentPortrait = currPortrait
                                val preSwapPortrait = beforePortrait
                                if (
                                    currentPortrait != null &&
                                    currentPortrait.width > 0 &&
                                    currentPortrait.height > 0 &&
                                    preSwapPortrait != null &&
                                    preSwapPortrait.width > 0 &&
                                    preSwapPortrait.height > 0
                                ) {
                                    val stillMatchesBefore = currentPortrait.findBestMatch(
                                        preSwapPortrait,
                                        ORDER_CHANGE_PORTRAIT_CHANGED_SIMILARITY,
                                    ) != null
                                    if (!stillMatchesBefore) {
                                        portraitChangedFromBefore = true
                                        val previous = prevPortrait
                                        portraitSettledAcross2Frames = previous != null &&
                                            currentPortrait.findBestMatch(
                                                previous,
                                                ORDER_CHANGE_PORTRAIT_SETTLED_SIMILARITY,
                                            ) != null
                                        previous?.close()
                                        prevPortrait = currentPortrait
                                        currPortrait = null
                                    } else {
                                        prevPortrait?.close()
                                        prevPortrait = null
                                    }
                                } else {
                                    prevPortrait?.close()
                                    prevPortrait = null
                                }
                            }

                            val fallbackSettled = prevEntityId != null &&
                                animPlayed &&
                                servantExists &&
                                swappedLock != null &&
                                swappedLock.score >= ORDER_CHANGE_FALLBACK_MIN_SCORE &&
                                portraitChangedFromBefore &&
                                portraitSettledAcross2Frames

                            val confirmReason = when {
                                entityChanged -> "entity_changed"
                                consecutiveSupportFlipped -> "support_flipped"
                                fallbackSettled -> "portrait_settled"
                                else -> null
                            }

                            if (confirmReason != null) {
                                val locks = detected
                                if (!locks.isNullOrEmpty()) {
                                    servantTracker.mergeFrontlineVisionLocks(locks)
                                }
                                servantTracker.orderChanged(
                                    action.starting,
                                    action.sub,
                                    skipVisionRefresh = locks != null && startingSlot in locks,
                                )
                                lastCastConfirmedBattleScreen = !servantTracker.lastOrderChangedOpenedDialog
                                hook.onTraceEvent(
                                    category = "order_change",
                                    action = "early_exit",
                                    detail = "slot=$startingSlot,reason=$confirmReason,iterations=$iterations",
                                    elapsedMs = elapsedMs,
                                    isSevere = false,
                                )
                                telemetryHook?.onOrderChange(
                                    starting = action.starting,
                                    sub = action.sub,
                                    frontlineLocks = servantTracker.frontlineVisionLocks,
                                    supportFieldSlot = servantTracker.supportFieldSlot,
                                )
                                return
                            }
                        } else {
                            consecutiveSupportFlipCount = 0
                            prevPortrait?.close()
                            prevPortrait = null
                        }
                    } finally {
                        currPortrait?.close()
                    }

                    val remainingMs = maxWaitMs - elapsedMs
                    if (remainingMs <= 0L) {
                        break
                    }
                    val sleepMs = ORDER_CHANGE_EARLY_EXIT_POLL_INTERVAL_MS.coerceAtMost(remainingMs)
                    sleepMs.milliseconds.wait()
                    elapsedMs += sleepMs
                }

                val finalRemainingMs = maxWaitMs - elapsedMs
                if (finalRemainingMs > 0L) {
                    finalRemainingMs.milliseconds.wait()
                    elapsedMs += finalRemainingMs
                }
            } finally {
                prevPortrait?.close()
            }

            runCatching {
                useColor {
                    api.withRegionPattern(locations.scriptArea, "battle-vision-order-change-timeout") { timeoutSnap ->
                        hook.onTraceEvent(
                            category = "order_change",
                            action = "timeout",
                            detail = "slot=$startingSlot,maxWaitMs=$maxWaitMs,iterations=$iterations",
                            elapsedMs = elapsedMs,
                            isSevere = true,
                            screenshot = timeoutSnap,
                        )
                    }
                }
            }.onFailure {
                hook.onTraceEvent(
                    category = "order_change",
                    action = "timeout",
                    detail = "slot=$startingSlot,maxWaitMs=$maxWaitMs,iterations=$iterations",
                    elapsedMs = elapsedMs,
                    isSevere = true,
                )
            }

            servantTracker.orderChanged(action.starting, action.sub)
            lastCastConfirmedBattleScreen = false
            telemetryHook?.onOrderChange(
                starting = action.starting,
                sub = action.sub,
                frontlineLocks = servantTracker.frontlineVisionLocks,
                supportFieldSlot = servantTracker.supportFieldSlot,
            )
        } finally {
            beforePortrait?.close()
        }
    }

    fun selectEnemyTarget(enemy: EnemyTarget) {
        locations.battle.locate(enemy).click()

        0.5.seconds.wait()

        // Exit any extra menu
        locations.battle.extraInfoWindowCloseClick.click()
    }

    fun use(np: CommandCard.NP) {
        locations.attack.clickLocation(np).click()
        if (attackOrder.length < 3) attackOrder += np.autoSkillCode

        // click in top right to exit any cooldown/stun warning
        (locations.battle.extraInfoWindowCloseClick - Location(0, 400)).click()
    }

    fun use(card: CommandCard.Face) {
        locations.attack.clickLocation(card).click()
        if (attackOrder.length < 3) attackOrder += '-'
    }

    companion object {
        const val MASTER_MENU_MIN_WAIT_MS = 200L
        const val MASTER_MENU_MAX_WAIT_MS = 3000L
        const val MASTER_MENU_POLL_INTERVAL_MS = 100L
        const val MASTER_MENU_MAX_ITERATIONS = 40
        const val MASTER_MENU_CHANGED_SIMILARITY = 0.78
        const val MASTER_MENU_SETTLED_SIMILARITY = 0.94

        const val TARGET_DIALOG_MIN_WAIT_MS = 150L
        const val TARGET_DIALOG_POLL_INTERVAL_MS = 80L
        const val TARGET_DIALOG_MAX_ITERATIONS = 25
        const val TARGET_DIALOG_SAFETY_CEILING_MS = 1000L
        const val TARGET_DIALOG_CHANGED_SIMILARITY = 0.85
        const val TARGET_DIALOG_SETTLED_SIMILARITY = 0.94

        const val ORDER_CHANGE_EARLY_EXIT_MIN_WAIT_MS = 400L
        const val ORDER_CHANGE_EARLY_EXIT_POLL_INTERVAL_MS = 150L
        const val ORDER_CHANGE_EARLY_EXIT_MAX_ITERATIONS = 80
        const val ORDER_CHANGE_SAFETY_CEILING_MS = 10_000L
        const val ORDER_CHANGE_FALLBACK_MIN_SCORE = 0.65f
        const val ORDER_CHANGE_PORTRAIT_CHANGED_SIMILARITY = 0.85
        const val ORDER_CHANGE_PORTRAIT_SETTLED_SIMILARITY = 0.94
        const val ORDER_CHANGE_SUPPORT_FLIP_CONSECUTIVE_POLLS = 2

        const val ANIMATION_RETURN_INITIAL_DELAY_MS = 330L
        const val ORDER_CHANGE_RETURN_INITIAL_DELAY_MS = 1800L
    }
}
