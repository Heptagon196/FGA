package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.enums.SupportSelectionModeEnum
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferences
import io.github.fate_grand_automata.scripts.supportSelection.ManualSupportSelection
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject

/**
 * Result of an optional external support-selection hook (e.g. FGAA ExtendedSupportSelector).
 * Returning [Fallthrough] preserves upstream FGA support selection unchanged.
 * Returning [StopManual] triggers [ManualSupportSelection.select] without relaxing hard criteria.
 */
sealed interface ExtendedSupportHookResult {
    data object Fallthrough : ExtendedSupportHookResult
    data object Selected : ExtendedSupportHookResult
    data object StopManual : ExtendedSupportHookResult
}

interface ExtendedSupportHook {
    fun trySelectSupport(selectionMode: SupportSelectionModeEnum): ExtendedSupportHookResult =
        ExtendedSupportHookResult.Fallthrough
}

@ScriptScope
class Support @Inject constructor(
    private val decider: SupportModeDecider,
    private val loop: SupportSelectionLoop,
    private val supportPrefs: ISupportPreferences,
) {
    companion object {
        const val SUPPORT_REGION_TOOL_SIMILARITY = 0.75
    }

    var extendedSupportHook: ExtendedSupportHook? = null

    fun selectSupport(selectionMode: SupportSelectionModeEnum = supportPrefs.selectionMode) {
        when (extendedSupportHook?.trySelectSupport(selectionMode)) {
            ExtendedSupportHookResult.Selected -> return
            ExtendedSupportHookResult.StopManual -> ManualSupportSelection.select()
            ExtendedSupportHookResult.Fallthrough, null -> Unit
        }

        val provider = decider.decide(selectionMode)

        if (!loop.select(provider)) {
            val fallback = decider.decide(supportPrefs.fallbackTo)

            if (!loop.select(fallback)) {
                // give up
                ManualSupportSelection.select()
            }
        }
    }
}
