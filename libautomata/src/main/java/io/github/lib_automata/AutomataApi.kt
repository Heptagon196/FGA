package io.github.lib_automata

import kotlin.time.Duration

interface AutomataApi {
    /**
     * Gets the image content of this Region.
     *
     * @return an [Pattern] object with the image data
     */
    fun Region.getPattern(tag: String = ""): Pattern

    fun <T> useSameSnapIn(block: () -> T): T

    fun <T> useColor(block: () -> T): T

    /**
     * Waits for the specified duration.
     *
     * @param applyMultiplier whether to apply the wait multiplier or not
     */
    fun Duration.wait(applyMultiplier: Boolean = true)

    fun Location.click(times: Int = 1)

    fun Region.click(times: Int = 1) = center.click(times)

    operator fun Region.contains(image: Pattern) = exists(image)

    operator fun Region.contains(images: Collection<Pattern>) =
        images.isNotEmpty() && useSameSnapIn { images.any { contains(it) } }

    fun Region.find(pattern: Pattern, similarity: Double? = null): Match? = findAll(pattern, similarity).firstOrNull()

    fun Region.find(patterns: Collection<Pattern>, similarity: Double? = null): Match? =
        if (patterns.isEmpty()) null else useSameSnapIn { patterns.firstNotNullOfOrNull { find(it, similarity) } }

    fun Pattern.find(pattern: Pattern, similarity: Double? = null): Match? =
        this.findBestMatch(pattern, similarity ?: 0.0)

    fun Region.exists(image: Pattern, timeout: Duration = Duration.ZERO, similarity: Double? = null): Boolean

    fun Region.waitVanish(image: Pattern, timeout: Duration, similarity: Double? = null): Boolean

    fun Region.findAll(pattern: Pattern, similarity: Double? = null): List<Match>

    fun Region.isWhite(): Boolean

    fun Region.isBlack(): Boolean

    /**
     * Reads the text in this region with OCR, after turning it into black text on white.
     *
     * @param outlinedText fills the holes of outlined glyphs before OCR
     * @param upscale enlarges the image 2x before OCR. This fixes misreads of small, bold text,
     * such as CN's skill levels, but can cause new ones elsewhere, so only use it where it was
     * tested to help.
     */
    fun Region.detectText(outlinedText: Boolean = false, upscale: Boolean = false): String

    fun Map<Pattern, Region>.exists(
        timeout: Duration = Duration.ZERO,
        similarity: Double? = null,
        requireAll: Boolean = false,
    ): Boolean
}

/**
 * Optional capability interface implemented by [StandardAutomataApi] (and forwarded by wrappers such
 * as `FgoAutomataApi`) providing opt-in un-invalidated snapshot reuse, zero-copy read-only pattern
 * borrows, initial-delay polling, and color-mode inspection without altering existing `AutomataApi`
 * proxies or test doubles.
 */
interface SnapshotAutomataApi : AutomataApi {
    val isColorMode: Boolean

    fun <T> useUninvalidatedSnap(block: () -> T): T

    fun <T> Region.withPattern(tag: String = "", block: (Pattern) -> T): T

    fun Region.existsAfterDelay(
        image: Pattern,
        timeout: Duration = Duration.ZERO,
        similarity: Double? = null,
        initialDelay: Duration = Duration.ZERO,
    ): Boolean

    fun Region.waitVanishAfterDelay(
        image: Pattern,
        timeout: Duration,
        similarity: Double? = null,
        initialDelay: Duration = Duration.ZERO,
    ): Boolean

    fun invalidateScreenshot()
}

val AutomataApi.isColorMode: Boolean
    get() = (this as? SnapshotAutomataApi)?.isColorMode ?: false

/**
 * Explicit opt-in reuse of the most recently captured un-invalidated screenshot for multi-read
 * blocks. Falls back to [AutomataApi.useSameSnapIn] on non-[SnapshotAutomataApi] implementations.
 */
fun <T> AutomataApi.useUninvalidatedSnap(block: () -> T): T =
    if (this is SnapshotAutomataApi) {
        useUninvalidatedSnap(block)
    } else {
        useSameSnapIn(block)
    }

/**
 * Explicit opt-in reuse of the most recently captured un-invalidated screenshot for single-read
 * blocks that do not require an artificial [AutomataApi.useSameSnapIn] wrapper on legacy mocks.
 */
fun <T> AutomataApi.withUninvalidatedSnap(block: () -> T): T =
    if (this is SnapshotAutomataApi) {
        useUninvalidatedSnap(block)
    } else {
        block()
    }

/**
 * Borrows a read-only [Pattern] view of [region] from the current screenshot for the duration of
 * [block], avoiding the full-frame pixel clone performed by [AutomataApi.getPattern].
 * Callers must NOT mutate, close, or retain the borrowed [Pattern] past [block].
 */
fun <T> AutomataApi.withRegionPattern(
    region: Region,
    tag: String = "",
    block: (Pattern) -> T,
): T = if (this is SnapshotAutomataApi) {
    with(this) { region.withPattern(tag, block) }
} else {
    region.getPattern(tag).use(block)
}

fun AutomataApi.existsAfterDelay(
    region: Region,
    image: Pattern,
    timeout: Duration = Duration.ZERO,
    similarity: Double? = null,
    initialDelay: Duration = Duration.ZERO,
): Boolean = if (this is SnapshotAutomataApi) {
    with(this) { region.existsAfterDelay(image, timeout, similarity, initialDelay) }
} else {
    region.exists(image, timeout, similarity)
}

fun AutomataApi.waitVanishAfterDelay(
    region: Region,
    image: Pattern,
    timeout: Duration,
    similarity: Double? = null,
    initialDelay: Duration = Duration.ZERO,
): Boolean = if (this is SnapshotAutomataApi) {
    with(this) { region.waitVanishAfterDelay(image, timeout, similarity, initialDelay) }
} else {
    region.waitVanish(image, timeout, similarity)
}

fun AutomataApi.invalidateScreenshot() {
    (this as? SnapshotAutomataApi)?.invalidateScreenshot()
}
