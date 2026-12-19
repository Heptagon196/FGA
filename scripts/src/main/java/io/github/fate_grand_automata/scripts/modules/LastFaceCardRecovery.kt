package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.enums.GameServer
import io.github.fate_grand_automata.scripts.models.CommandCard
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

class CardSelectionNotAcknowledgedException : Exception()

/** Retry only the last planned card, after confirming the first two in order. */
internal fun recoverLastFaceCard(pending: () -> Boolean, retry: () -> Unit, settle: () -> Unit) {
    settle()
    repeat(2) {
        if (!pending()) return
        retry()
        settle()
    }
    if (pending()) throw CardSelectionNotAcknowledgedException()
}

@ScriptScope
class LastFaceCardRecovery @Inject constructor(api: IFgoAutomataApi) : IFgoAutomataApi by api {
    fun recover(cards: List<CommandCard.Face>) {
        // These templates have been measured against CN captures. Do not fall back
        // to unrelated English templates for other servers.
        if (prefs.gameServer != GameServer.Cn || cards.size != 3 || cards.distinct().size != 3) return
        recoverLastFaceCard(
            pending = {
                useSameSnapIn {
                    locations.attack.selectionBackRegion.exists(images[Images.CardSelectionBack]) &&
                        locations.attack.selectedCardRegion(cards[0]).exists(images[Images.CardSelectedFirst]) &&
                        locations.attack.selectedCardRegion(cards[1]).exists(images[Images.CardSelectedSecond]) &&
                        !locations.attack.selectedCardRegion(cards[2]).exists(images[Images.CardSelected])
                }
            },
            retry = { locations.attack.clickLocation(cards[2]).click() },
            settle = { 1.seconds.wait() }
        )
    }
}
