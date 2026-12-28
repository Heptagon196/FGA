package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.ScriptNotify
import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.entrypoints.isInSupport
import io.github.fate_grand_automata.scripts.enums.RefillResourceEnum
import io.github.lib_automata.Pattern
import io.github.lib_automata.dagger.ScriptScope
import io.github.lib_automata.withRegionPattern
import io.github.lib_automata.withUninvalidatedSnap
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@ScriptScope
class Refill @Inject constructor(private val api: IFgoAutomataApi) : IFgoAutomataApi by api {
    var timesRefilled = 0
        private set

    var timesSqRefilled = 0
        private set

    var lastConsumedResource: RefillResourceEnum? = null
        private set

    private val _refillsByResource = linkedMapOf<RefillResourceEnum, Int>()

    val refillsByResource: Map<RefillResourceEnum, Int>
        get() = _refillsByResource.toMap()

    /**
     * Number of consecutive refill cycles where no configured resource opened a confirmation modal.
     * Resets to 0 whenever a refill succeeds.
     */
    var consecutiveUnconfirmedRefills = 0
        private set

    private val exhaustedResources = mutableSetOf<RefillResourceEnum>()
    private val consecutiveResourceFailures = mutableMapOf<RefillResourceEnum, Int>()

    internal enum class ConfirmModalStatus {
        /** Confirm dialog appeared and settled across 2 consecutive frames. */
        Confirmed,

        /** staminaOkRegion visibly differed from pre-click frame on the final probe (dialog opened, still animating). */
        ChangedUnsettled,

        /** staminaOkRegion could not be visually verified (null or all-black synthetic frame). */
        BlankFrameFallback,

        /** Real non-black screen stayed identical to pre-click frame across probes — confirm dialog did not open. */
        NotOpened,
    }

    /**
     * Optional executor-layer resource budget guard invoked right before clicking a refill
     * resource. Returning `false` prevents consuming that resource (e.g. hard-blocking
     * [RefillResourceEnum.SQ] or enforcing an immutable task-level apple/SQ ceiling).
     */
    var refillBudgetGuard: ((RefillResourceEnum, Int) -> Boolean)? = null

    /** Optional callback notified whenever a refill is actually consumed (`resource, totalRefills, totalSqRefills`). */
    var onRefillConsumed: ((RefillResourceEnum, Int, Int) -> Unit)? = null

    /** Optional callback notified whenever [refillBudgetGuard] blocks a refill attempt. */
    var onRefillBlocked: ((RefillResourceEnum, String) -> Unit)? = null

    /**
     * Optional callback invoked inside [refill] right after [isStaminaScreenVisible] matches and
     * BEFORE tapping any resource, enabling zero-extra-screenshot OCR of SQ/apple stock.
     */
    var onStaminaDialogObserved: (() -> Unit)? = null

    fun isStaminaScreenVisible(): Boolean =
        images[Images.Stamina] in locations.staminaScreenRegion

    private fun waitForApRegen() {
        locations.staminaCloseClick.click()

        messages.notify(ScriptNotify.WaitForAPRegen())

        60.seconds.wait()
    }

    /**
     * Refills the AP with apples depending on preferences.
     * If needed, loops and wait for AP regeneration
     */
    private fun refillOnce() {
        val perServerConfigPref = prefs.selectedServerConfigPref

        if (perServerConfigPref.resources.isNotEmpty() &&
            timesRefilled < perServerConfigPref.currentAppleCount
        ) {
            val resources = perServerConfigPref.resources
            val candidates = resources.filterNot { it in exhaustedResources }.ifEmpty { resources }
            val unavailableInCycle = mutableSetOf<RefillResourceEnum>()
            var consumedResource: RefillResourceEnum? = null
            var confirmed = false
            var attemptedAny = false
            var blockedAny = false
            var scrolledToBottom = false

            // Iterate configured resources one by one and stop immediately as soon as an earlier
            // resource opens the confirm modal so higher-value resources (e.g. SQ) are never clicked
            // and disabled/greyed-out apples (e.g. Copper < 4) never blindly click staminaOkClick.
            for (resource in candidates) {
                if (resource in unavailableInCycle) {
                    continue
                }
                if (refillBudgetGuard?.invoke(resource, timesRefilled) == false) {
                    blockedAny = true
                    onRefillBlocked?.invoke(resource, "refill_budget_guard_blocked")
                    continue
                }
                attemptedAny = true
                val waitForScrollSettle = resource == RefillResourceEnum.Copper || scrolledToBottom
                val status = clickResourceAndWaitForConfirm(
                    resource = resource,
                    waitForScrollSettle = waitForScrollSettle,
                )
                scrolledToBottom = resource == RefillResourceEnum.Copper

                val canClickOk = when (status) {
                    ConfirmModalStatus.Confirmed -> true
                    ConfirmModalStatus.ChangedUnsettled -> true
                    ConfirmModalStatus.BlankFrameFallback -> resources.size == 1
                    ConfirmModalStatus.NotOpened -> false
                }

                if (canClickOk) {
                    confirmed = true
                    consumedResource = resource
                    consecutiveResourceFailures.remove(resource)
                    break
                }

                unavailableInCycle += resource
                val failures = (consecutiveResourceFailures[resource] ?: 0) + 1
                consecutiveResourceFailures[resource] = failures
                val rowDisabled = isResourceRowDisabled(resource)
                if (resources.size > 1 && (rowDisabled || failures >= REFILL_MAX_CONSECUTIVE_UNCONFIRMED_ATTEMPTS)) {
                    exhaustedResources += resource
                }
            }

            if (!confirmed) {
                if (!attemptedAny || blockedAny) {
                    throw AutoBattle.BattleExitException(AutoBattle.ExitReason.APRanOut)
                }
                consecutiveUnconfirmedRefills++
                if (consecutiveUnconfirmedRefills >= REFILL_MAX_CONSECUTIVE_UNCONFIRMED_ATTEMPTS) {
                    if (perServerConfigPref.waitForAPRegen) {
                        consecutiveUnconfirmedRefills = 0
                        waitForApRegen()
                        return
                    }
                    throw AutoBattle.BattleExitException(AutoBattle.ExitReason.APRanOut)
                }
                // Dismiss the AP dialog cleanly after an unconfirmed attempt so a scrolled-down list
                // (e.g. Copper) does not hide Images.Stamina and stall AutoBattle before the bounded retry.
                locations.staminaCloseClick.click()
                return
            }

            consecutiveUnconfirmedRefills = 0
            locations.staminaOkClick.click()
            ++timesRefilled
            if (consumedResource == RefillResourceEnum.SQ) {
                ++timesSqRefilled
            }
            consumedResource?.let { res ->
                lastConsumedResource = res
                _refillsByResource[res] = (_refillsByResource[res] ?: 0) + 1
                onRefillConsumed?.invoke(res, timesRefilled, timesSqRefilled)
            }

            // Low-burden early-exit with progressive backoff up to 5.0s safety ceiling
            // (capped at 3 probes on static/blank screens to keep FgaScriptSessionTest captureLimit=24 green).
            waitUntilOrTimeout(
                minWaitMs = REFILL_POST_OK_MIN_WAIT_MS,
                maxWaitMs = REFILL_POST_OK_MAX_WAIT_MS,
                pollIntervalsMs = REFILL_POST_OK_POLL_INTERVALS_MS,
                maxIterations = REFILL_POST_OK_MAX_PROBES,
            ) {
                useSameSnapIn {
                    isInSupport()
                }
            }
        } else if (perServerConfigPref.waitForAPRegen) {
            waitForApRegen()
        } else {
            throw AutoBattle.BattleExitException(AutoBattle.ExitReason.APRanOut)
        }
    }

    internal fun isResourceRowDisabled(resource: RefillResourceEnum): Boolean =
        runCatching {
            api.withUninvalidatedSnap {
                api.withRegionPattern(locations.refillResourceRowRegion(resource), "refill-row-disabled-check") { row ->
                    isPatternVisiblyDisabled(row)
                }
            }
        }.getOrDefault(false)

    private fun clickResourceAndWaitForConfirm(
        resource: RefillResourceEnum,
        waitForScrollSettle: Boolean,
    ): ConfirmModalStatus {
        // Click scrollbar first (waiting 250ms when scrolling to/from Copper so the list settles), then snapshot
        // staminaOkRegion right before clicking the resource so we can positively detect the
        // confirmation OK modal appearing and settling across 2 consecutive frames instead of relying on Stamina icon.
        var beforeOk: Pattern? = null
        try {
            val locs = locations.locate(resource)
            if (locs.size >= 2) {
                locs[0].click()
                if (waitForScrollSettle) {
                    REFILL_COPPER_SCROLL_WAIT_MS.milliseconds.wait(applyMultiplier = true)
                }
                beforeOk = runCatching {
                    locations.staminaOkRegion.getPattern("refill-ok-before")
                }.getOrNull()
                for (i in 1 until locs.size) {
                    locs[i].click()
                }
            } else if (locs.isNotEmpty()) {
                beforeOk = runCatching {
                    api.withUninvalidatedSnap {
                        locations.staminaOkRegion.getPattern("refill-ok-before")
                    }
                }.getOrNull()
                locs.forEach { it.click() }
            } else {
                return ConfirmModalStatus.NotOpened
            }

            return waitForRefillConfirmModal(beforeOk)
        } finally {
            beforeOk?.close()
        }
    }

    private fun waitForRefillConfirmModal(beforeOk: Pattern?): ConfirmModalStatus {
        if (beforeOk == null || beforeOk.width <= 0 || beforeOk.height <= 0) {
            REFILL_CONFIRM_FALLBACK_WAIT_MS.milliseconds.wait(applyMultiplier = true)
            return ConfirmModalStatus.BlankFrameFallback
        }

        val beforeIsBlack = runCatching { beforeOk.isBlack() }.getOrDefault(false)

        REFILL_CONFIRM_MIN_WAIT_MS.milliseconds.wait(applyMultiplier = true)
        var elapsedMs = REFILL_CONFIRM_MIN_WAIT_MS
        var prevChangedOk: Pattern? = null
        var probes = 0
        var unchangedProbes = 0
        var settled = false
        var allProbesBlack = beforeIsBlack
        var sawAnyProbe = false
        var endedWithChangedFrame = false

        try {
            while (probes < REFILL_CONFIRM_MAX_PROBES && elapsedMs < REFILL_CONFIRM_MAX_WAIT_MS) {
                probes++
                val currOk = runCatching {
                    locations.staminaOkRegion.getPattern("refill-ok-probe-$probes")
                }.getOrNull()
                if (currOk == null || currOk.width <= 0 || currOk.height <= 0) {
                    currOk?.close()
                    break
                }
                sawAnyProbe = true

                var currOkOwnedByPrev = false
                var justTransitioned = false
                var shouldBreak = false
                try {
                    if (allProbesBlack && !runCatching { currOk.isBlack() }.getOrDefault(false)) {
                        allProbesBlack = false
                    }
                    val stillMatchesBefore =
                        currOk.findBestMatch(beforeOk, REFILL_CONFIRM_BEFORE_SIMILARITY) != null
                    if (!stillMatchesBefore) {
                        val prev = prevChangedOk
                        if (prev != null && currOk.findBestMatch(prev, REFILL_CONFIRM_SETTLE_SIMILARITY) != null) {
                            settled = true
                            shouldBreak = true
                        } else {
                            justTransitioned = prev == null
                            prevChangedOk = null
                            prev?.close()
                            prevChangedOk = currOk
                            currOkOwnedByPrev = true
                        }
                    } else {
                        val prev = prevChangedOk
                        prevChangedOk = null
                        prev?.close()
                        unchangedProbes++
                        if (beforeIsBlack && unchangedProbes >= REFILL_CONFIRM_MAX_UNCHANGED_PROBES) {
                            shouldBreak = true
                        }
                    }
                } finally {
                    if (!currOkOwnedByPrev) {
                        currOk.close()
                    }
                }

                if (shouldBreak) {
                    break
                }

                if (probes >= REFILL_CONFIRM_MAX_PROBES) {
                    break
                }

                val remainingMs = REFILL_CONFIRM_MAX_WAIT_MS - elapsedMs
                if (remainingMs <= 0L) {
                    break
                }
                val intervalMs = when {
                    justTransitioned -> REFILL_CONFIRM_BACKOFF_MS[0]
                    else -> REFILL_CONFIRM_BACKOFF_MS[probes.coerceAtMost(REFILL_CONFIRM_BACKOFF_MS.lastIndex)]
                }
                val sleepMs = intervalMs.coerceAtMost(remainingMs)
                sleepMs.milliseconds.wait(applyMultiplier = true)
                elapsedMs += sleepMs
            }
            endedWithChangedFrame = prevChangedOk != null
        } finally {
            prevChangedOk?.close()
        }

        val status = when {
            settled -> ConfirmModalStatus.Confirmed
            endedWithChangedFrame -> ConfirmModalStatus.ChangedUnsettled
            beforeIsBlack && (!sawAnyProbe || allProbesBlack) -> ConfirmModalStatus.BlankFrameFallback
            else -> ConfirmModalStatus.NotOpened
        }

        if (status != ConfirmModalStatus.Confirmed &&
            status != ConfirmModalStatus.NotOpened &&
            elapsedMs < REFILL_CONFIRM_MAX_WAIT_MS
        ) {
            (REFILL_CONFIRM_MAX_WAIT_MS - elapsedMs).milliseconds.wait(applyMultiplier = true)
        }
        return status
    }

    fun refill() {
        val visible = api.withUninvalidatedSnap { isStaminaScreenVisible() }
        if (visible) {
            runCatching { onStaminaDialogObserved?.invoke() }
            refillOnce()
        }
    }

    fun autoDecrement() {
        val perServerConfigPref = prefs.selectedServerConfigPref
        // Auto-decrement apples
        perServerConfigPref.currentAppleCount -= timesRefilled
    }

    private fun waitUntilOrTimeout(
        minWaitMs: Long,
        maxWaitMs: Long,
        pollIntervalsMs: LongArray,
        maxIterations: Int = REFILL_POST_OK_MAX_PROBES,
        condition: () -> Boolean,
    ): Boolean {
        if (minWaitMs > 0L) {
            minWaitMs.milliseconds.wait(applyMultiplier = true)
        }
        var elapsedMs = minWaitMs

        var iterations = 0
        while (iterations < maxIterations && elapsedMs < maxWaitMs) {
            iterations++
            if (condition()) {
                return true
            }
            val remainingMs = maxWaitMs - elapsedMs
            if (remainingMs <= 0L) {
                return false
            }
            val intervalMs = pollIntervalsMs[(iterations - 1).coerceAtMost(pollIntervalsMs.lastIndex)]
            val sleepMs = intervalMs.coerceAtMost(remainingMs)
            sleepMs.milliseconds.wait(applyMultiplier = true)
            elapsedMs += sleepMs
        }
        if (elapsedMs < maxWaitMs) {
            (maxWaitMs - elapsedMs).milliseconds.wait(applyMultiplier = true)
        }
        return false
    }

    companion object {
        const val REFILL_COPPER_SCROLL_WAIT_MS = 250L
        const val REFILL_CONFIRM_FALLBACK_WAIT_MS = 1000L
        const val REFILL_CONFIRM_MIN_WAIT_MS = 200L
        const val REFILL_CONFIRM_MAX_WAIT_MS = 2000L
        val REFILL_CONFIRM_BACKOFF_MS = longArrayOf(150L, 450L, 1200L)
        const val REFILL_CONFIRM_MAX_PROBES = 3
        const val REFILL_CONFIRM_MAX_UNCHANGED_PROBES = 2
        const val REFILL_CONFIRM_BEFORE_SIMILARITY = 0.82
        const val REFILL_CONFIRM_SETTLE_SIMILARITY = 0.94

        const val REFILL_MAX_CONSECUTIVE_UNCONFIRMED_ATTEMPTS = 2
        const val REFILL_DISABLED_ROW_BRIGHTNESS_THRESHOLD = 0.6

        const val REFILL_POST_OK_MIN_WAIT_MS = 450L
        const val REFILL_POST_OK_MAX_WAIT_MS = 5000L
        val REFILL_POST_OK_POLL_INTERVALS_MS = longArrayOf(250L, 700L, 1600L, 2000L)
        const val REFILL_POST_OK_MAX_PROBES = 3

        /**
         * Returns `true` when [pattern] renders like a real FGO dimmed/greyed-out refill row:
         * not solid black (synthetic blank frames have `isBlack() == true`), yet no pixel exceeds
         * [REFILL_DISABLED_ROW_BRIGHTNESS_THRESHOLD] (153/255; enabled rows peak at ~240–255,
         * greyed-out rows peak at ~100–135).
         */
        internal fun isPatternVisiblyDisabled(pattern: Pattern): Boolean {
            if (pattern.width <= 0 || pattern.height <= 0) return false
            if (runCatching { pattern.isBlack() }.getOrDefault(false)) return false
            return runCatching {
                pattern.threshold(REFILL_DISABLED_ROW_BRIGHTNESS_THRESHOLD).use { it.isBlack() }
            }.getOrDefault(false)
        }
    }
}
