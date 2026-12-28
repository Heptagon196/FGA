package io.github.lib_automata

class ResizedScreenshotProvider(
    private val original: ScreenshotService,
    private val scale: Double,
    platformImpl: PlatformImpl,
) : ScreenshotService {
    private val resizeTarget = platformImpl.getResizableBlankPattern()

    override fun takeScreenshot(): Pattern {
        val shot = original.takeScreenshot()
        try {
            shot.resize(resizeTarget, shot.size * scale)
        } finally {
            original.releaseLastScreenshot()
        }
        return resizeTarget
    }

    override fun startRecording() = original.startRecording()

    override fun releaseBetweenRuns() = original.releaseBetweenRuns()

    override fun close() {
        original.close()
        resizeTarget.close()
    }
}
