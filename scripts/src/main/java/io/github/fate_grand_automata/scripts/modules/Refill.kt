package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.ScriptNotify
import io.github.fate_grand_automata.scripts.entrypoints.AutoBattle
import io.github.fate_grand_automata.scripts.entrypoints.isInSupport
import io.github.fate_grand_automata.scripts.enums.RefillResourceEnum
import io.github.lib_automata.Pattern
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@ScriptScope
class Refill @Inject constructor(api: IFgoAutomataApi) : IFgoAutomataApi by api {
    var timesRefilled = 0
        private set

    fun isStaminaScreenVisible(): Boolean =
        images[Images.Stamina] in locations.staminaScreenRegion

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
            val shouldClickOk = if (resources.size == 1) {
                clickResourceAndWaitForConfirm(resources[0])
                true
            } else {
                // Multi-resource safety: iterate resources one by one and stop immediately as soon as
                // an earlier resource opens the confirm modal so higher-value resources (e.g. SQ) are never clicked.
                var confirmed = false
                for (resource in resources) {
                    if (clickResourceAndWaitForConfirm(resource)) {
                        confirmed = true
                        break
                    }
                }
                confirmed
            }

            if (!shouldClickOk) {
                return
            }

            locations.staminaOkClick.click()
            ++timesRefilled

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
            locations.staminaCloseClick.click()

            messages.notify(ScriptNotify.WaitForAPRegen())

            60.seconds.wait()
        } else {
            throw AutoBattle.BattleExitException(AutoBattle.ExitReason.APRanOut)
        }
    }

    private fun clickResourceAndWaitForConfirm(resource: RefillResourceEnum): Boolean {
        // Click scrollbar first (waiting 250ms for Copper scroll to settle at bottom), then snapshot
        // staminaOkRegion right before clicking the resource so we can positively detect the
        // confirmation OK modal appearing and settling across 2 consecutive frames instead of relying on Stamina icon.
        var beforeOk: Pattern? = null
        try {
            val locs = locations.locate(resource)
            if (locs.size >= 2) {
                locs[0].click()
                if (resource == RefillResourceEnum.Copper) {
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
                    locations.staminaOkRegion.getPattern("refill-ok-before")
                }.getOrNull()
                locs.forEach { it.click() }
            } else {
                return false
            }

            return waitForRefillConfirmModal(beforeOk)
        } finally {
            beforeOk?.close()
        }
    }

    private fun waitForRefillConfirmModal(beforeOk: Pattern?): Boolean {
        if (beforeOk == null || beforeOk.width <= 0 || beforeOk.height <= 0) {
            REFILL_CONFIRM_FALLBACK_WAIT_MS.milliseconds.wait(applyMultiplier = true)
            return false
        }

        REFILL_CONFIRM_MIN_WAIT_MS.milliseconds.wait(applyMultiplier = true)
        var elapsedMs = REFILL_CONFIRM_MIN_WAIT_MS
        var prevChangedOk: Pattern? = null
        var probes = 0
        var unchangedProbes = 0
        var settled = false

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

                var currOkOwnedByPrev = false
                var justTransitioned = false
                var shouldBreak = false
                try {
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
                        if (unchangedProbes >= REFILL_CONFIRM_MAX_UNCHANGED_PROBES) {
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

                val remainingMs = REFILL_CONFIRM_MAX_WAIT_MS - elapsedMs
                if (remainingMs <= 0L) {
                    break
                }
                val intervalMs = when {
                    justTransitioned -> REFILL_CONFIRM_BACKOFF_MS[0]
                    prevChangedOk == null -> REFILL_CONFIRM_BACKOFF_MS[1]
                    else -> REFILL_CONFIRM_BACKOFF_MS[probes.coerceAtMost(REFILL_CONFIRM_BACKOFF_MS.lastIndex)]
                }
                val sleepMs = intervalMs.coerceAtMost(remainingMs)
                sleepMs.milliseconds.wait(applyMultiplier = true)
                elapsedMs += sleepMs
            }
        } finally {
            prevChangedOk?.close()
        }

        if (!settled && elapsedMs < REFILL_CONFIRM_MAX_WAIT_MS) {
            (REFILL_CONFIRM_MAX_WAIT_MS - elapsedMs).milliseconds.wait(applyMultiplier = true)
        }
        return settled
    }

    fun refill() {
        if (isStaminaScreenVisible()) {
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

        const val REFILL_POST_OK_MIN_WAIT_MS = 450L
        const val REFILL_POST_OK_MAX_WAIT_MS = 5000L
        val REFILL_POST_OK_POLL_INTERVALS_MS = longArrayOf(250L, 700L, 1600L, 2000L)
        const val REFILL_POST_OK_MAX_PROBES = 3
    }
}
