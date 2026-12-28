package io.github.fate_grand_automata.scripts

import io.github.fate_grand_automata.scripts.locations.Locations
import io.github.fate_grand_automata.scripts.prefs.IPreferences
import io.github.lib_automata.AutomataApi
import io.github.lib_automata.Pattern
import io.github.lib_automata.Region
import io.github.lib_automata.SnapshotAutomataApi
import javax.inject.Inject
import kotlin.time.Duration

class FgoAutomataApi @Inject constructor(
    private val automataApi: AutomataApi,
    override val prefs: IPreferences,
    override val images: IImageLoader,
    override val locations: Locations,
    override val messages: IScriptMessages,
) : IFgoAutomataApi,
    SnapshotAutomataApi,
    AutomataApi by automataApi {
    private val snapshotApi: SnapshotAutomataApi?
        get() = automataApi as? SnapshotAutomataApi

    override val isColorMode: Boolean
        get() = snapshotApi?.isColorMode ?: false

    override fun <T> useUninvalidatedSnap(block: () -> T): T =
        snapshotApi?.useUninvalidatedSnap(block) ?: useSameSnapIn(block)

    override fun <T> Region.withPattern(tag: String, block: (Pattern) -> T): T =
        snapshotApi?.let { with(it) { this@withPattern.withPattern(tag, block) } }
            ?: getPattern(tag).use(block)

    override fun Region.existsAfterDelay(
        image: Pattern,
        timeout: Duration,
        similarity: Double?,
        initialDelay: Duration,
    ): Boolean = snapshotApi?.let {
        with(it) { this@existsAfterDelay.existsAfterDelay(image, timeout, similarity, initialDelay) }
    } ?: exists(image, timeout, similarity)

    override fun Region.waitVanishAfterDelay(
        image: Pattern,
        timeout: Duration,
        similarity: Double?,
        initialDelay: Duration,
    ): Boolean = snapshotApi?.let {
        with(it) { this@waitVanishAfterDelay.waitVanishAfterDelay(image, timeout, similarity, initialDelay) }
    } ?: waitVanish(image, timeout, similarity)

    override fun invalidateScreenshot() {
        snapshotApi?.invalidateScreenshot()
    }
}
