package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.IStorageProvider
import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.lib_automata.Pattern
import io.github.lib_automata.ScreenshotService
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

@ScriptScope
class ScreenshotDrops @Inject constructor(
    api: IFgoAutomataApi,
    private val screenshotService: ScreenshotService,
    private val storageProvider: IStorageProvider,
) : IFgoAutomataApi by api {
    fun screenshotDrops() {
        if (!prefs.screenshotDrops) {
            return
        }

        try {
            prefs.hidePlayButton = true
            1.seconds.wait()
            captureDrops()
        } finally {
            prefs.hidePlayButton = false
        }
    }

    private fun captureDrops() {
        val drops = mutableListOf<Pattern>()

        try {
            for (i in 0..1) {
                var hasScrollbar = false
                if (prefs.screenshotDropsUnmodified) {
                    useColor {
                        // The capture service lends this frame only until its next capture.
                        drops.add(screenshotService.takeScreenshot().copy())
                    }
                    if (i == 0) {
                        hasScrollbar = images[Images.DropScrollbar] in locations.resultDropScrollbarRegion
                    }
                } else {
                    useColor {
                        useSameSnapIn {
                            drops.add(locations.scriptArea.getPattern())
                            if (i == 0) {
                                hasScrollbar = images[Images.DropScrollbar] in locations.resultDropScrollbarRegion
                            }
                        }
                    }
                }

                // check if we need to scroll to see more drops
                if (i == 0 && hasScrollbar) {
                    // scroll to end
                    locations.resultDropScrollEndClick.click()
                } else {
                    break
                }
            }
        } catch (error: Throwable) {
            // Ownership has not reached storage yet (capture, recognition or input failed).
            drops.forEach { image ->
                runCatching { image.close() }.exceptionOrNull()?.let(error::addSuppressed)
            }
            throw error
        }

        storageProvider.dropScreenshot(drops)
    }

    fun screenshotBond() {
        if (!prefs.screenshotBond) {
            return
        }

        useColor {
            try {
                prefs.hidePlayButton = true
                1.seconds.wait()
                val pattern = screenshotService.takeScreenshot().copy()

                storageProvider.dropBondScreenShot(pattern, server = prefs.gameServer)
            } finally {
                prefs.hidePlayButton = false
            }
        }
    }
}
