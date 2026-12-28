package io.github.lib_automata

/**
 * Interface for classes which can take screenshots.
 */
interface ScreenshotService : AutoCloseable {
    /**
     * Takes a screenshot.
     *
     * @return an [Pattern] with the image data
     */
    fun takeScreenshot(): Pattern

    /**
     * Starts recording
     *
     * @return [AutoCloseable] which can be closed to stop recording, or null if recording is not supported
     */
    fun startRecording(): AutoCloseable?

    /**
     * Frees capture resources that would otherwise keep running between script runs. The next
     * [takeScreenshot] sets them up again. Does nothing unless the capture can be restarted cheaply.
     */
    fun releaseBetweenRuns() {}

    /**
     * Releases the borrowed screenshot returned by the most recent [takeScreenshot] call once a
     * wrapper (e.g. [ResizedScreenshotProvider]) has finished scaling it into its own buffer.
     * Implementations that hold a full-resolution native image can free it immediately here.
     */
    fun releaseLastScreenshot() {}
}
