package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.enums.SupportClass
import io.github.lib_automata.Swiper
import io.github.lib_automata.dagger.ScriptScope
import io.github.lib_automata.useUninvalidatedSnap
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

interface SupportScreen {
    fun <T> observe(block: () -> T): T = block()
    fun <T> observeUninvalidated(block: () -> T): T = observe(block)
    fun scrollDown()
    fun scrollToTop()
    fun click(supportClass: SupportClass)
    fun delay(duration: Duration)
    fun refresh()
    fun refreshAvailable(): Boolean
    fun isAnyDialogOpen(): Boolean
    fun noSupportsPresent(): Boolean
    fun someSupportsPresent(): Boolean
    fun isListLoaded(): Boolean
}

@ScriptScope
class RealSupportScreen @Inject constructor(
    private val api: IFgoAutomataApi,
    private val swipe: Swiper,
) :
    IFgoAutomataApi by api,
    SupportScreen {
    override fun <T> observe(block: () -> T) = useSameSnapIn(block)

    override fun <T> observeUninvalidated(block: () -> T) = api.useUninvalidatedSnap(block)

    override fun scrollDown() {
        swipe(
            locations.support.listSwipeStart,
            locations.support.listSwipeEnd,
        )
    }

    override fun scrollToTop() {
        locations.support.listTopClick.click()
    }

    override fun click(supportClass: SupportClass) = locations.support.locate(supportClass).click()

    override fun delay(duration: Duration) = duration.wait(false)

    override fun refresh() {
        locations.support.updateClick.click()
        1.seconds.wait()

        locations.support.updateYesClick.click()
    }
    override fun refreshAvailable() = images[Images.SupportRefresh] in locations.support.refreshRegion

    override fun isAnyDialogOpen() = images[Images.SupportExtra] !in locations.support.extraRegion

    override fun noSupportsPresent() = findImage(locations.support.notFoundRegion, Images.SupportNotFound)

    override fun someSupportsPresent() = locations.support.confirmSetupButtonRegion.exists(
        images[Images.SupportConfirmSetupButton],
        similarity = Support.SUPPORT_REGION_TOOL_SIMILARITY,
    ) || images[Images.Guest] in locations.support.friendRegion

    override fun isListLoaded() = useSameSnapIn { noSupportsPresent() || someSupportsPresent() }
}
