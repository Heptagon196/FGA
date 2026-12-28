package io.github.lib_automata

import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class ScreenshotOptimizationTest {
    private class TrackedPattern(
        override val width: Int = 1280,
        override val height: Int = 720,
        val isColor: Boolean = false,
        override var tag: String = "",
        val matchOnFind: Boolean = true,
    ) : Pattern {
        var closed = false
            private set
        var copyCount = 0
            private set
        var toGrayscaleCount = 0
            private set
        var resizeCalls = 0
            private set
        var failResize = false
        val children = mutableListOf<TrackedPattern>()

        override fun resize(size: Size): Pattern = TrackedPattern(size.width, size.height, isColor, tag, matchOnFind)

        override fun resize(target: Pattern, size: Size) {
            resizeCalls++
            if (failResize) error("resize boom")
            target.tag = tag
        }

        override fun findMatches(template: Pattern, similarity: Double): Sequence<Match> =
            if (matchOnFind) sequenceOf(Match(Region(0, 0, 10, 10), 1.0)) else emptySequence()

        override fun crop(region: Region): Pattern =
            TrackedPattern(region.width, region.height, isColor, tag, matchOnFind).also { children += it }

        override fun save(stream: OutputStream) = Unit

        override fun copy(): Pattern {
            copyCount++
            return TrackedPattern(width, height, isColor, tag, matchOnFind).also { children += it }
        }

        override fun toGrayscale(): Pattern {
            toGrayscaleCount++
            return TrackedPattern(width, height, isColor = false, tag = tag, matchOnFind = matchOnFind)
                .also { children += it }
        }

        override fun threshold(value: Double): Pattern = copy()
        override fun isWhite(): Boolean = false
        override fun isBlack(): Boolean = false
        override fun floodFill(x: Double, y: Double, maxDiff: Double, newValue: Double): Pattern = this
        override fun fillText(): Pattern = copy()
        override fun close() {
            closed = true
        }
    }

    private class Harness(var matchOnFind: Boolean = true) {
        val colors = ColorManager()
        val exitManager = ExitManager()
        val area = object : GameAreaManager {
            override val scriptDimension = CompareBy.Height(1440)
            override val compareDimension = CompareBy.Height(720)
            override val gameArea = Region(0, 0, 1280, 720)
        }
        val scale = object : Scale {
            override val screenToImage: Double? = null
            override val scriptToScreen: Double = 1.0
            override val scriptToImage: Double = 1.0
        }
        val transform = object : Transformer {
            override fun toScreen(location: Location) = location
            override fun toScreen(region: Region) = region
            override fun toImage(region: Region) = region
            override fun fromImage(region: Region) = region
        }
        val platform = object : PlatformImpl {
            override val windowRegion = Region(0, 0, 1280, 720)
            override val canLongSwipe = true
            override val prefs = object : PlatformPrefs {
                override val debugMode = false
                override val minSimilarity = 0.8
                override val waitMultiplier = 2.0
                override val swipeMultiplier = 1.0
            }

            override fun getResizableBlankPattern(): Pattern = TrackedPattern(tag = "resize-target")
            override fun highlight(region: Region, duration: Duration, color: HighlightColor) = Unit
        }
        val highlight = object : Highlighter {
            override fun invoke(region: Region, color: HighlightColor, duration: Duration) = Unit
        }
        val gestures = object : GestureService {
            override fun click(location: Location, times: Int) = Unit
            override fun swipe(start: Location, end: Location) = Unit
            override fun close() = Unit
        }
        val waits = mutableListOf<Pair<Duration, Boolean>>()
        val waiter = object : Waiter {
            override fun invoke(duration: Duration, applyMultiplier: Boolean) {
                waits += duration to applyMultiplier
            }
        }
        val ocr = object : OcrService {
            override fun detectText(pattern: Pattern) = ""
            override fun close() = Unit
        }

        var captures = 0
        val createdFrames = mutableListOf<TrackedPattern>()
        var onTakeScreenshot: (() -> Boolean)? = null
        val screenshotService = object : ScreenshotService {
            override fun takeScreenshot(): Pattern {
                captures++
                val match = onTakeScreenshot?.invoke() ?: matchOnFind
                return TrackedPattern(
                    isColor = colors.isColor,
                    tag = "frame-$captures",
                    matchOnFind = match,
                ).also { createdFrames += it }
            }

            override fun startRecording(): AutoCloseable? = null
            override fun close() = Unit
        }

        val manager = ScreenshotManager(area, screenshotService, scale, colors)
        val matcher = RealImageMatcher(exitManager, manager, platform, waiter, highlight, transform)
        val clicker = RealClicker(gestures, exitManager, transform)
        val swiper = RealSwiper(gestures, platform, transform, manager)
        val api = StandardAutomataApi(manager, highlight, clicker, matcher, transform, colors, waiter, ocr)
    }

    @Test
    fun `default getScreenshot never auto-caches globally while useUninvalidatedSnap reuses strictly until invalidated`() {
        val h = Harness()
        var invalidations = 0
        h.manager.onInvalidate = { invalidations++ }

        // Default getScreenshot() ALWAYS captures fresh frames when usePreviousSnap == false.
        val fresh1 = h.manager.getScreenshot()
        val fresh2 = h.manager.getScreenshot()
        assertEquals(2, h.captures)
        assertNotSame(fresh1, fresh2)
        assertTrue(h.manager.hasUninvalidatedSnap)

        // Explicit opt-in useUninvalidatedSnap reuses fresh2 with 0 new captures.
        val reused = h.api.useUninvalidatedSnap { h.manager.getScreenshot() }
        assertEquals(2, h.captures)
        assertSame(fresh2, reused)

        // 0ms wait must NOT invalidate.
        with(h.api) { Duration.ZERO.wait() }
        assertTrue(h.manager.hasUninvalidatedSnap)
        h.api.useUninvalidatedSnap { assertSame(fresh2, h.manager.getScreenshot()) }
        assertEquals(2, h.captures)

        // Positive wait invalidates immediately -> next useUninvalidatedSnap captures fresh!
        with(h.api) { 10.milliseconds.wait() }
        assertFalse(h.manager.hasUninvalidatedSnap)
        assertEquals(1, invalidations)
        val afterWait = h.api.useUninvalidatedSnap { h.manager.getScreenshot() }
        assertEquals(3, h.captures)
        assertNotSame(fresh2, afterWait)

        // Click invalidates immediately -> next useUninvalidatedSnap captures fresh!
        with(h.api) { Location(10, 10).click() }
        assertFalse(h.manager.hasUninvalidatedSnap)
        assertEquals(2, invalidations)
        h.api.useUninvalidatedSnap { h.manager.getScreenshot() }
        assertEquals(4, h.captures)

        // Swipe invalidates immediately -> next useUninvalidatedSnap captures fresh!
        h.swiper(Location(10, 10), Location(50, 50))
        assertFalse(h.manager.hasUninvalidatedSnap)
        assertEquals(3, invalidations)
        h.api.useUninvalidatedSnap { h.manager.getScreenshot() }
        assertEquals(5, h.captures)

        // Explicit invalidateScreenshot() invalidates immediately!
        h.api.invalidateScreenshot()
        assertFalse(h.manager.hasUninvalidatedSnap)
        assertEquals(4, invalidations)
        h.api.useUninvalidatedSnap { h.manager.getScreenshot() }
        assertEquals(6, h.captures)

        h.manager.close()
    }

    @Test
    fun `useUninvalidatedSnap converts color to gray locally and recaptures fresh when upgrading gray to color`() {
        val h = Harness()

        // 1. Capture a color frame, then reuse in grayscale -> 0 new captures + local toGrayscale()!
        val colorFrame = h.api.useColor {
            h.api.useSameSnapIn { h.manager.getScreenshot() as TrackedPattern }
        }
        assertEquals(1, h.captures)
        assertTrue(colorFrame.isColor)

        val grayDerived1 = h.api.useUninvalidatedSnap { h.manager.getScreenshot() as TrackedPattern }
        val grayDerived2 = h.api.useUninvalidatedSnap { h.manager.getScreenshot() as TrackedPattern }
        assertEquals(1, h.captures, "Grayscale reuse of color frame must take 0 new screenshots")
        assertFalse(grayDerived1.isColor, "Grayscale reuse must return 1-ch grayscale pattern")
        assertSame(grayDerived1, grayDerived2, "Cached grayscale derivative must be reused until invalidation")
        assertEquals(1, colorFrame.toGrayscaleCount)

        // Invalidation closes BOTH the color frame and the derived grayscale frame!
        h.api.invalidateScreenshot()
        assertTrue(colorFrame.closed)
        assertTrue(grayDerived1.closed)

        // 2. Capture a grayscale frame, then request color -> MUST recapture fresh color frame!
        val grayOnly = h.api.useSameSnapIn { h.manager.getScreenshot() as TrackedPattern }
        assertEquals(2, h.captures)
        assertFalse(grayOnly.isColor)

        val upgradedColor = h.api.useColor {
            h.api.useUninvalidatedSnap { h.manager.getScreenshot() as TrackedPattern }
        }
        assertEquals(3, h.captures, "Upgrading gray -> color must capture a fresh color screenshot")
        assertTrue(upgradedColor.isColor)

        h.manager.close()
    }

    @Test
    fun `RealImageMatcher initialDelay waits with applyMultiplier false and invalidates before first poll`() {
        val h = Harness()
        val events = mutableListOf<String>()
        val waiter = object : Waiter {
            override fun invoke(duration: Duration, applyMultiplier: Boolean) {
                events += "wait:${duration.inWholeMilliseconds}:mult=$applyMultiplier"
            }
        }
        var pulls = 0
        val service = object : ScreenshotService {
            override fun takeScreenshot(): Pattern {
                pulls++
                events += "capture:$pulls"
                return TrackedPattern(matchOnFind = true)
            }

            override fun startRecording(): AutoCloseable? = null
            override fun close() = Unit
        }
        val manager = ScreenshotManager(h.area, service, h.scale, h.colors)
        manager.onInvalidate = { events += "invalidate" }
        val matcher = RealImageMatcher(h.exitManager, manager, h.platform, waiter, h.highlight, h.transform)
        val template = TrackedPattern()
        val roi = Region(0, 0, 100, 100)

        // 1. Positive initialDelay -> waits BEFORE first capture with applyMultiplier=false and invalidates!
        assertTrue(matcher.exists(roi, template, timeout = 5000.milliseconds, initialDelay = 330.milliseconds))
        assertEquals(listOf("wait:330:mult=false", "invalidate", "capture:1"), events)

        // 2. Zero initialDelay -> polls immediately without initial wait!
        events.clear()
        assertTrue(matcher.exists(roi, template, timeout = 5000.milliseconds, initialDelay = Duration.ZERO))
        assertEquals(listOf("capture:2"), events)

        // 3. waitVanish with positive initialDelay -> waits before first poll!
        events.clear()
        val vanishService = object : ScreenshotService {
            override fun takeScreenshot(): Pattern {
                events += "vanish-capture"
                return TrackedPattern(matchOnFind = false)
            }

            override fun startRecording(): AutoCloseable? = null
            override fun close() = Unit
        }
        val vanishManager = ScreenshotManager(h.area, vanishService, h.scale, h.colors)
        vanishManager.onInvalidate = { events += "invalidate" }
        val vanishMatcher = RealImageMatcher(h.exitManager, vanishManager, h.platform, waiter, h.highlight, h.transform)
        assertTrue(vanishMatcher.waitVanish(roi, template, timeout = 10_000.milliseconds, initialDelay = 300.milliseconds))
        assertEquals(listOf("wait:300:mult=false", "invalidate", "vanish-capture"), events)

        manager.close()
        vanishManager.close()
    }

    @Test
    fun `ResizedScreenshotProvider releases original borrowed screenshot immediately after resize even on failure`() {
        var releaseCalls = 0
        var nextShot = TrackedPattern(2400, 1080, tag = "full-res")
        val original = object : ScreenshotService {
            override fun takeScreenshot(): Pattern = nextShot
            override fun startRecording(): AutoCloseable? = null
            override fun releaseLastScreenshot() {
                releaseCalls++
                nextShot.close()
            }

            override fun close() = Unit
        }
        val resizeTarget = TrackedPattern(1600, 720, tag = "target")
        val platform = object : PlatformImpl {
            override val windowRegion = Region(0, 0, 2400, 1080)
            override val canLongSwipe = true
            override val prefs = object : PlatformPrefs {
                override val debugMode = false
                override val minSimilarity = 0.8
                override val waitMultiplier = 1.0
                override val swipeMultiplier = 1.0
            }

            override fun getResizableBlankPattern(): Pattern = resizeTarget
            override fun highlight(region: Region, duration: Duration, color: HighlightColor) = Unit
        }

        ResizedScreenshotProvider(original, 2.0 / 3.0, platform).use { provider ->
            val out = provider.takeScreenshot()
            assertSame(resizeTarget, out)
            assertEquals(1, releaseCalls)
            assertTrue(nextShot.closed, "Full-res source pattern must be released immediately after resize")
            assertFalse(resizeTarget.closed, "Resized target must remain open for ScreenshotManager")

            // Even if resize throws, releaseLastScreenshot() must still run in finally!
            nextShot = TrackedPattern(2400, 1080, tag = "failing").apply { failResize = true }
            assertFailsWith<IllegalStateException> { provider.takeScreenshot() }
            assertEquals(2, releaseCalls)
            assertTrue(nextShot.closed)
        }
        assertTrue(resizeTarget.closed)
    }

    @Test
    fun `StandardAutomataApi withRegionPattern borrows crop without cloning and closes ROI on exit`() {
        val h = Harness()
        val roi = Region(0, 0, 640, 360)

        var borrowedRef: TrackedPattern? = null
        val tagObserved = h.api.withRegionPattern(roi, "borrow-tag") { pattern ->
            borrowedRef = pattern as TrackedPattern
            assertFalse(pattern.closed)
            pattern.tag
        }

        val borrowed = requireNotNull(borrowedRef)
        assertEquals("borrow-tag", tagObserved)
        assertTrue(borrowed.closed, "Borrowed ROI must be closed immediately after withRegionPattern exits")
        assertEquals(0, borrowed.copyCount, "withRegionPattern must NEVER call Pattern.copy()")

        // Contrast with getPattern(), which intentionally clones the cropped ROI.
        val owned = with(h.api) { roi.getPattern("owned-tag") } as TrackedPattern
        assertFalse(owned.closed)
        owned.close()
        assertTrue(owned.closed)

        h.manager.close()
    }
}
