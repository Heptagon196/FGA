package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.IStorageProvider
import io.github.fate_grand_automata.scripts.modules.ScreenshotDrops
import io.github.lib_automata.*
import io.mockk.*
import kotlin.test.*

class ScreenshotDropsSelectionTest {
    private class Fixture(val rawMode: Boolean, val scrolling: Boolean = false) {
        val api = mockk<IFgoAutomataApi>(relaxed = true)
        val capture = mockk<ScreenshotService>()
        val storage = mockk<IStorageProvider>(relaxed = true)
        val raw = mockk<Pattern>(relaxed = true)
        val savedFirst = mockk<Pattern>(relaxed = true)
        val savedSecond = mockk<Pattern>(relaxed = true)
        val cropFirst = mockk<Pattern>(relaxed = true)
        val cropSecond = mockk<Pattern>(relaxed = true)
        val scrollImage = mockk<Pattern>()
        val area = Region(0, 0, 2560, 1440)
        val scrollbar = Region(2300, 400, 40, 800)
        val scrollEnd = Location(2320, 1200)
        var captures = 0
        var crops = 0
        var sameSnapBlocks = 0
        var failSecondCapture = false
        var hidden = false
        val screenshot: ScreenshotDrops
        init {
            every { api.prefs.screenshotDrops } returns true
            every { api.prefs.screenshotDropsUnmodified } returns rawMode
            every { api.prefs.hidePlayButton = any() } answers { hidden = firstArg() }
            every { api.locations.scriptArea } returns area
            every { api.locations.resultDropScrollbarRegion } returns scrollbar
            every { api.locations.resultDropScrollEndClick } returns scrollEnd
            every { api.images[Images.DropScrollbar] } returns scrollImage
            every { api.useColor<Unit>(any()) } answers { assertTrue(hidden); firstArg<() -> Unit>()() }
            every { api.useSameSnapIn<Unit>(any()) } answers {
                sameSnapBlocks++
                firstArg<() -> Unit>()()
            }
            every { capture.takeScreenshot() } answers {
                captures++
                if (failSecondCapture && captures == 2) error("second capture failed")
                raw
            }
            every { raw.copy() } answers { if (captures == 1) savedFirst else savedSecond }
            with(api) {
                every { scrollbar.contains(scrollImage) } returns scrolling
                every { area.getPattern(any()) } answers { if (++crops == 1) cropFirst else cropSecond }
            }
            screenshot = ScreenshotDrops(api, capture, storage)
        }
    }

    @Test fun rawPagesAreCopiedBeforeTheBorrowedCaptureCanBeReplaced() {
        val f = Fixture(true, true)
        f.screenshot.screenshotDrops()
        verify(exactly = 1) { f.storage.dropScreenshot(listOf(f.savedFirst, f.savedSecond)) }
        verify(exactly = 2) { f.raw.copy() }
        with(f.api) {
            verify(exactly = 1) { f.scrollEnd.click(any()) }
            verify(exactly = 0) { f.area.getPattern(any()) }
        }
        assertFalse(f.hidden)
    }

    @Test fun processedPagesUseScriptAreaCropsInsteadOfRawCapture() {
        val f = Fixture(false, true)
        f.screenshot.screenshotDrops()
        verify(exactly = 1) { f.storage.dropScreenshot(listOf(f.cropFirst, f.cropSecond)) }
        verify(exactly = 0) { f.capture.takeScreenshot() }
        assertEquals(2, f.sameSnapBlocks, "Processed drop pages must share useColor { useSameSnapIn } with DropScrollbar check")
        assertFalse(f.hidden)
    }

    @Test fun absentScrollbarSavesOnlyOnePage() {
        for (raw in listOf(false, true)) {
            val f = Fixture(raw)
            f.screenshot.screenshotDrops()
            verify { f.storage.dropScreenshot(listOf(if (raw) f.savedFirst else f.cropFirst)) }
            with(f.api) { verify(exactly = 0) { f.scrollEnd.click(any()) } }
            assertFalse(f.hidden)
        }
    }

    @Test fun failureBeforeStorageReleasesAlreadyCapturedPageAndRestoresControls() {
        val f = Fixture(true, true)
        f.failSecondCapture = true
        assertFailsWith<IllegalStateException> { f.screenshot.screenshotDrops() }
        verify(exactly = 1) { f.savedFirst.close() }
        verify(exactly = 0) { f.storage.dropScreenshot(any()) }
        assertFalse(f.hidden)
    }
}
