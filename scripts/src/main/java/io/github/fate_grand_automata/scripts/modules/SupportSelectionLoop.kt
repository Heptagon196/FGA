package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.enums.SupportClass
import io.github.fate_grand_automata.scripts.prefs.ISupportPreferencesCommon
import io.github.fate_grand_automata.scripts.supportSelection.SupportSelectionProvider
import io.github.fate_grand_automata.scripts.supportSelection.SupportSelectionResult
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

class SupportSelectionLoop @Inject constructor(
    private val screen: SupportScreen,
    private val commonSupportPrefs: ISupportPreferencesCommon,
    private val refresher: SupportScreenRefresher,
    private val supportClassPicker: SupportClassPicker,
) {
    fun select(provider: SupportSelectionProvider): Boolean {
        var numberOfSwipes = 0
        var numberOfUpdates = 0
        var onAllList = false
        val alsoCheckAll = supportClassPicker.shouldAlsoCheckAll()
        if (!refresher.waitForSupportScreenToLoad()) {
            return true
        }
        // Delay to prevent early refresh after switching support class;
        // when supportClass == None no tab click occurred and the list is already loaded (A7).
        if (supportClassPicker.isClassSelectionNeeded()) {
            screen.delay(0.5.seconds)
        }

        var result: SupportSelectionResult? = null
        while (true) {
            // the no support found message can only appear on the first search or after each refresh
            result = if (result == null || result == SupportSelectionResult.Refresh) {
                screen.observeUninvalidated {
                    if (screen.noSupportsPresent()) SupportSelectionResult.Refresh else provider.select()
                }
            } else {
                provider.select()
            }

            when {
                result is SupportSelectionResult.Done -> return true

                // Scroll down as long as we don't exceed max swipes
                result is SupportSelectionResult.ScrollDown &&
                    numberOfSwipes < commonSupportPrefs.swipesPerUpdate -> {
                    screen.scrollDown()

                    ++numberOfSwipes
                    screen.delay(0.3.seconds)
                }

                // Switch to All if user asked to
                alsoCheckAll && !onAllList -> {
                    supportClassPicker.selectSupportClass(SupportClass.All)
                    onAllList = true
                    numberOfSwipes = 0
                    result = null
                }
                // A short list skips scrolling, not the configured refresh budget.
                numberOfUpdates < commonSupportPrefs.maxUpdates -> {
                    refresher.refreshSupportList()
                    onAllList = false

                    ++numberOfUpdates
                    numberOfSwipes = 0
                }

                // Not found after retries, use fallback
                else -> {
                    screen.scrollToTop()
                    return false
                }
            }
        }
    }
}
