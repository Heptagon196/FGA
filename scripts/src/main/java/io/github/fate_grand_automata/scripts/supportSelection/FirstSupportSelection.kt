package io.github.fate_grand_automata.scripts.supportSelection

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.lib_automata.dagger.ScriptScope
import io.github.lib_automata.waitVanishAfterDelay
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@ScriptScope
class FirstSupportSelection @Inject constructor(private val api: IFgoAutomataApi) :
    SupportSelectionProvider,
    IFgoAutomataApi by api {
    override fun select(): SupportSelectionResult {
        0.5.seconds.wait()

        locations.support.firstSupportClick.click()

        // Handle the case of a friend not having set a support servant.
        // Skip the guaranteed-miss t=0ms poll right after clicking the support card (A7).
        val supportPicked = api.waitVanishAfterDelay(
            region = locations.support.screenCheckRegion,
            image = images[Images.SupportScreen],
            similarity = 0.85,
            timeout = 10.seconds,
            initialDelay = 300.milliseconds,
        )

        return if (supportPicked) {
            SupportSelectionResult.Done
        } else {
            SupportSelectionResult.Refresh
        }
    }
}
