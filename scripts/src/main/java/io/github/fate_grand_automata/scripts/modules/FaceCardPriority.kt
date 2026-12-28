package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.enums.CardTypeEnum
import io.github.fate_grand_automata.scripts.models.CardPriorityPerWave
import io.github.fate_grand_automata.scripts.models.CardScore
import io.github.fate_grand_automata.scripts.models.ParsedCard
import io.github.fate_grand_automata.scripts.models.ServantPriorityPerWave
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject

@ScriptScope
class FaceCardPriority private constructor(
    private val planHolder: BattleRunPlanHolder?,
    private val fallbackCardPriority: CardPriorityPerWave?,
    private val fallbackServantPriority: ServantPriorityPerWave?,
) {
    @Inject
    constructor(planHolder: BattleRunPlanHolder) : this(
        planHolder = planHolder,
        fallbackCardPriority = null,
        fallbackServantPriority = null,
    )

    constructor(
        cardPriority: CardPriorityPerWave,
        servantPriority: ServantPriorityPerWave,
    ) : this(
        planHolder = null,
        fallbackCardPriority = cardPriority,
        fallbackServantPriority = servantPriority,
    )

    private val cardPriority: CardPriorityPerWave
        get() = planHolder?.current?.cardPriority ?: fallbackCardPriority!!

    private val servantPriority: ServantPriorityPerWave
        get() = planHolder?.current?.servantPriority ?: fallbackServantPriority!!

    private fun applyCardPriority(cards: List<ParsedCard>, stage: Int): List<ParsedCard> {
        val groupedByScore = cards.groupBy { CardScore(it.type, it.affinity) }

        return cardPriority
            .atWave(stage)
            .mapNotNull { groupedByScore[it] }
            .flatten()
    }

    private fun applyServantPriority(cards: List<ParsedCard>, stage: Int): List<ParsedCard> {
        val groupedByServant = cards.groupBy { it.servant }

        return servantPriority
            .atWave(stage)
            .mapNotNull { groupedByServant[it] }
            .map { servantCards ->
                applyCardPriority(
                    // Stunned cards at the end
                    cards = servantCards.filter { it.type != CardTypeEnum.Unknown },
                    stage = stage,
                )
            }
            .flatten()
            .let { picked ->
                // In case less than 3 cards are picked
                val notPicked = cards - picked

                picked + notPicked
            }
    }

    fun sort(cards: List<ParsedCard>, stage: Int, useServantPriority: Boolean): List<ParsedCard> =
        if (useServantPriority) {
            applyServantPriority(cards, stage)
        } else {
            applyCardPriority(cards, stage)
        }
}
