package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.models.battle.BattleState
import io.github.lib_automata.dagger.ScriptScope
import io.github.lib_automata.isColorMode
import io.github.lib_automata.withRegionPattern
import javax.inject.Inject

@ScriptScope
class StageTracker @Inject constructor(
    private val api: IFgoAutomataApi,
    private val state: BattleState,
) : IFgoAutomataApi by api {
    fun checkCurrentStage() {
        if (didStageChange()) {
            state.nextStage()

            takeStageSnapshot()
        }
    }

    private fun didStageChange(): Boolean {
        // Font of stage count number is different per region
        val snapshot = state.stageCountSnapshot
            ?: return true

        val matched = if (prefs.stageCounterNew) {
            // Take a screenshot of stage counter region on current screen and extract white pixels
            api.withRegionPattern(locations.battle.master.stageCountRegion, "STAGE-COUNTER") { current ->
                current.threshold(stageCounterThreshold).use { currentWithThreshold ->
                    // Matching the images which have background filtered out
                    snapshot.findBestMatch(currentWithThreshold, prefs.platformPrefs.minSimilarity) != null
                }
            }
        } else {
            // Compare last screenshot with current screen to determine if stage changed or not.
            locations.battle.master.stageCountRegion.exists(
                snapshot,
                similarity = prefs.stageCounterSimilarity,
            )
        }

        return !matched
    }

    private val stageCounterThreshold = 0.67

    private fun takeStageSnapshot() {
        val tag = "WAVE:${state.stage}"
        state.stageCountSnapshot = when {
            prefs.stageCounterNew -> api.withRegionPattern(locations.battle.master.stageCountRegion, tag) { snapshot ->
                // Extract white pixels from the image which gets rid of the background.
                snapshot.threshold(stageCounterThreshold)
            }
            // Convert locally to 1-channel grayscale when captured inside a shared color turn-start snap (A4).
            api.isColorMode -> api.withRegionPattern(locations.battle.master.stageCountRegion, tag) { snapshot ->
                snapshot.toGrayscale()
            }
            else -> locations.battle.master.stageCountRegion.getPattern(tag)
        }
    }
}
