package io.github.lib_automata

import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject

/**
 * Responsible for taking screenshots via a [ScreenshotService]. The screenshots are
 * scaled and cropped and can be cached for a while using [snapshot].
 */
@ScriptScope
class ScreenshotManager @Inject constructor(
    private val gameAreaManager: GameAreaManager,
    private val screenshotService: ScreenshotService,
    private val scale: Scale,
    private val colorManager: ColorManager,
) : AutoCloseable {
    constructor(
        gameAreaManager: GameAreaManager,
        screenshotService: ScreenshotService,
        scale: Scale,
    ) : this(gameAreaManager, screenshotService, scale, ColorManager())

    var usePreviousSnap = false

    private var previousPattern: Pattern? = null
    private var previousGrayPattern: Pattern? = null
    private var previousPatternIsColor = false
    private var previousPatternValid = false
    private var colorModeProvider: () -> Boolean = { colorManager.isColor }

    /**
     * Optional callback notified whenever a click, swipe, positive wait, or matcher retry
     * invalidates the current screen frame.
     */
    var onInvalidate: (() -> Unit)? = null

    /** True when a screenshot was captured and no click, swipe, wait, or retry has invalidated it since. */
    val hasUninvalidatedSnap: Boolean
        get() = previousPatternValid && previousPattern != null

    internal fun bindColorManager(cm: ColorManager) {
        colorModeProvider = { cm.isColor }
    }

    /**
     * Takes a screenshot, crops it to the game area and then scales it to the image scale so
     * it can be used for image comparisons.
     */
    private fun getScaledScreenshot(): Pattern = screenshotService.takeScreenshot()
        .crop(gameAreaManager.gameArea * (scale.screenToImage ?: 1.0))

    /**
     * Takes a screenshot and sets [usePreviousSnap] to `true`. All following [getScreenshot]
     * calls will use the same screenshot, until [usePreviousSnap] is set to `false` again.
     *
     * The screenshot image can be retrieved using [getScreenshot].
     */
    fun snapshot() {
        keepAsPrevious(getScaledScreenshot(), isColor = colorModeProvider())
        usePreviousSnap = true
    }

    /**
     * [getScaledScreenshot] crops, and a crop is a fresh native image that has to be released.
     * Nothing hands the previous one back out - callers use it within the expression they got
     * it from, and [AutomataApi.getPattern] clones it - so it can be dropped here.
     */
    private fun keepAsPrevious(pattern: Pattern, isColor: Boolean): Pattern {
        previousGrayPattern?.close()
        previousGrayPattern = null
        previousPattern?.close()
        previousPattern = pattern
        previousPatternIsColor = isColor
        previousPatternValid = true

        return pattern
    }

    /**
     * Takes a screenshot, crops it to the game area and then scales it to the image scale so
     * it can be used for image comparisons.
     *
     * If [usePreviousSnap] is set to true, a cached screenshot is returned instead (converting a
     * cached color frame locally to grayscale if grayscale is needed, or capturing a fresh color
     * frame if color is needed while only grayscale is cached). When [usePreviousSnap] is false,
     * this ALWAYS takes a fresh screenshot — never auto-caching globally.
     *
     * @return an [Pattern] with the screenshot image data
     */
    fun getScreenshot(): Pattern {
        if (usePreviousSnap) {
            val cached = previousPattern
            if (cached != null) {
                val needColor = colorModeProvider()
                if (!needColor && previousPatternIsColor) {
                    return previousGrayPattern ?: cached.toGrayscale().also { previousGrayPattern = it }
                }
                if (needColor && !previousPatternIsColor) {
                    return keepAsPrevious(getScaledScreenshot(), isColor = true)
                }
                return cached
            }
        }

        return keepAsPrevious(getScaledScreenshot(), isColor = colorModeProvider())
    }

    /**
     * Takes a screenshot and caches it for the duration of the function invocation. This is
     * useful when you want to reuse the same screenshot for multiple image searches.
     *
     * @param Action a function to invoke which will use the cached screenshot
     */
    fun <T> useSameSnapIn(Action: () -> T): T {
        // A helper nested in a recognition pass must neither refresh nor end its caller's pass.
        if (usePreviousSnap) return Action()
        snapshot()

        try {
            return Action()
        } finally {
            usePreviousSnap = false
        }
    }

    /**
     * Explicit opt-in reuse of the most recently captured screenshot if and only if no input
     * (click/swipe), positive wait, or matcher retry has invalidated it since capture.
     *
     * If the previous frame is absent, invalidated, or grayscale when color mode is active,
     * captures a fresh screenshot instead. If a valid color frame is cached while grayscale mode
     * is active, [getScreenshot] serves a locally converted grayscale view with zero new captures.
     */
    fun <T> useUninvalidatedSnap(action: () -> T): T {
        if (usePreviousSnap) return action()
        val needColor = colorModeProvider()
        val canReuse = previousPatternValid &&
            previousPattern != null &&
            (!needColor || previousPatternIsColor)
        if (!canReuse) {
            snapshot()
        } else {
            usePreviousSnap = true
        }

        try {
            return action()
        } finally {
            usePreviousSnap = false
        }
    }

    /** Keep the enclosing pass active, but make its next read observe the new screen. */
    fun invalidate() {
        previousGrayPattern?.close()
        previousGrayPattern = null
        previousPattern?.close()
        previousPattern = null
        previousPatternIsColor = false
        previousPatternValid = false
        onInvalidate?.invoke()
    }

    override fun close() = invalidate()
}
