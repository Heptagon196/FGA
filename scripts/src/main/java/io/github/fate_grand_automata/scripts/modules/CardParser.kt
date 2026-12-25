package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.ScriptNotify
import io.github.fate_grand_automata.scripts.enums.CardAffinityEnum
import io.github.fate_grand_automata.scripts.enums.CardTypeEnum
import io.github.fate_grand_automata.scripts.models.CommandCard
import io.github.fate_grand_automata.scripts.models.FieldSlot
import io.github.fate_grand_automata.scripts.models.ParsedCard
import io.github.fate_grand_automata.scripts.models.TeamSlot
import io.github.lib_automata.dagger.ScriptScope
import javax.inject.Inject

@ScriptScope
class CardParser @Inject constructor(api: IFgoAutomataApi, private val servantTracker: ServantTracker) :
    IFgoAutomataApi by api {

    var visionHook: BattleVisionHook? = null

    private fun CommandCard.Face.affinity(): CardAffinityEnum {
        val region = locations.attack.affinityRegion(this)

        if (images[Images.Weak] in region) {
            return CardAffinityEnum.Weak
        }

        if (images[Images.Resist] in region) {
            return CardAffinityEnum.Resist
        }

        return CardAffinityEnum.Normal
    }

    private fun CommandCard.Face.isStunned(): Boolean {
        val stunRegion = locations.attack.typeRegion(this).copy(
            y = 930,
            width = 248,
            height = 188,
        )

        return listOf(
            images[Images.Stun],
            images[Images.Immobilized],
            images[Images.StunBuster],
            images[Images.StunArts],
            images[Images.StunQuick],
        ) in stunRegion
    }

    private fun CommandCard.Face.type(): CardTypeEnum {
        val region = locations.attack.typeRegion(this)

        if (images[Images.Buster] in region) {
            return CardTypeEnum.Buster
        }

        if (images[Images.Arts] in region) {
            return CardTypeEnum.Arts
        }

        if (images[Images.Quick] in region) {
            return CardTypeEnum.Quick
        }

        return CardTypeEnum.Unknown
    }

    fun parse(): List<ParsedCard> {
        val activeVisionHook = visionHook ?: servantTracker.visionHook
        val frontlineLocks = if (activeVisionHook != null && !prefs.skipServantFaceCardCheck) {
            servantTracker.frontlineVisionLocks
        } else {
            emptyMap()
        }

        val cards: List<ParsedCard> = if (activeVisionHook != null && frontlineLocks.isNotEmpty()) {
            // Stage 2A: keep CardParser's own color, Weak/Resist affinity, and isStunned() detection
            // on the current snapshot, then resolve command-card ownership via frontline 3-way vision.
            val basicCardAttributes = CommandCard.Face.list.map { face ->
                val stunned = face.isStunned()
                val type = if (stunned) {
                    CardTypeEnum.Unknown
                } else {
                    face.type()
                }
                val affinity = if (type == CardTypeEnum.Unknown) {
                    CardAffinityEnum.Normal // Couldn't detect card type, so don't care about affinity
                } else {
                    face.affinity()
                }
                Triple(face, stunned, type to affinity)
            }

            val supportFieldSlot = servantTracker.supportFieldSlot
            val supportBadgeFaces: Set<CommandCard.Face> = if (supportFieldSlot != null) {
                CommandCard.Face.list.filterTo(linkedSetOf()) { face ->
                    images[Images.Support] in locations.attack.supportCheckRegion(face)
                }
            } else {
                emptySet()
            }

            // Per-card Support-badge disambiguation (docs/avatar-vision-integration.md §9.1):
            // 1. Any card carrying a detected `+助战`/`SUPPORT` badge is directly locked to `supportFieldSlot`.
            // 2. For all other cards, ALWAYS keep `supportFieldSlot` in `frontlineLocks` (never prune Support
            //    from other cards just because another card had a visible badge — a second Support card in the
            //    same hand might have its badge covered by stun/chains/seals!).
            // 3. Distinguish explicit `AmbiguousDuplicate` (must stay `TeamSlot.Unknown`, never force-split by
            //    legacy template fallback) from `Unresolved` / vision-unavailable.
            val expectedActiveSlots = servantTracker.deployed.size.takeIf { it > 0 }
            val visionOutcomes: Map<CommandCard.Face, VisionCardOwnerOutcome>? =
                if (supportBadgeFaces.size == CommandCard.Face.list.size && supportFieldSlot != null) {
                    CommandCard.Face.list.associateWith { VisionCardOwnerOutcome.Resolved(supportFieldSlot) }
                } else {
                    val detected = try {
                        useColor {
                            useSameSnapIn {
                                locations.scriptArea.getPattern("battle-vision-command-cards").use { screenshot ->
                                    activeVisionHook.detectCommandCardOutcomes(
                                        screenshot = screenshot,
                                        frontline = frontlineLocks,
                                        expectedActiveSlots = expectedActiveSlots,
                                        supportFieldSlot = supportFieldSlot,
                                    )
                                }
                            }
                        }
                    } catch (_: Exception) {
                        null
                    }
                    if (detected == null && supportBadgeFaces.isEmpty()) {
                        null
                    } else {
                        CommandCard.Face.list.associateWith { face ->
                            if (face in supportBadgeFaces && supportFieldSlot != null) {
                                VisionCardOwnerOutcome.Resolved(supportFieldSlot)
                            } else {
                                detected?.get(face) ?: VisionCardOwnerOutcome.Unresolved
                            }
                        }
                    }
                }

            val needsFallback = visionOutcomes == null ||
                CommandCard.Face.list.any { visionOutcomes[it] is VisionCardOwnerOutcome.Unresolved }
            val fallbackGrouped = if (needsFallback) {
                servantTracker.faceCardsGroupedByServant()
            } else {
                emptyMap()
            }

            basicCardAttributes.map { (face, stunned, typeAndAffinity) ->
                val (type, affinity) = typeAndAffinity
                val outcome = visionOutcomes?.get(face)
                val (servant, fieldSlot) = when (outcome) {
                    is VisionCardOwnerOutcome.Resolved -> {
                        val teamSlot = servantTracker.deployed[outcome.fieldSlot] ?: TeamSlot.Unknown
                        teamSlot to outcome.fieldSlot
                    }
                    is VisionCardOwnerOutcome.AmbiguousDuplicate -> {
                        // Explicit duplicate frontline ambiguity: preserve Unknown, NEVER let legacy templates force-split!
                        TeamSlot.Unknown to null
                    }
                    null, VisionCardOwnerOutcome.Unresolved -> {
                        val fallbackServant = fallbackGrouped
                            .filterValues { cards -> face in cards }
                            .keys
                            .firstOrNull()
                            ?: TeamSlot.Unknown
                        val fallbackFieldSlot = servantTracker.deployed
                            .entries
                            .firstOrNull { (_, teamSlot) -> teamSlot == fallbackServant }
                            ?.key
                        fallbackServant to fallbackFieldSlot
                    }
                }

                ParsedCard(
                    card = face,
                    isStunned = stunned,
                    type = type,
                    affinity = affinity,
                    servant = servant,
                    fieldSlot = fieldSlot,
                )
            }
        } else {
            val cardsGroupedByServant = servantTracker.faceCardsGroupedByServant()

            CommandCard.Face.list
                .map {
                    val stunned = it.isStunned()
                    val type = if (stunned) {
                        CardTypeEnum.Unknown
                    } else {
                        it.type()
                    }
                    val affinity = if (type == CardTypeEnum.Unknown) {
                        CardAffinityEnum.Normal // Couldn't detect card type, so don't care about affinity
                    } else {
                        it.affinity()
                    }

                    val servant = cardsGroupedByServant
                        .filterValues { cards -> it in cards }
                        .keys
                        .firstOrNull()
                        ?: TeamSlot.Unknown

                    val fieldSlot = servantTracker.deployed
                        .entries
                        .firstOrNull { (_, teamSlot) -> teamSlot == servant }
                        ?.key

                    ParsedCard(
                        card = it,
                        isStunned = stunned,
                        type = type,
                        affinity = affinity,
                        servant = servant,
                        fieldSlot = fieldSlot,
                    )
                }
        }

        var unknownCardTypes = false
        var unknownServants = false
        val failedToDetermine = cards
            .filter {
                when {
                    it.isStunned -> false

                    it.type == CardTypeEnum.Unknown -> {
                        unknownCardTypes = true
                        true
                    }

                    it.servant is TeamSlot.Unknown && !prefs.skipServantFaceCardCheck -> {
                        unknownServants = true
                        true
                    }

                    else -> false
                }
            }
            .map { it.card }

        if (failedToDetermine.isNotEmpty()) {
            messages.notify(
                ScriptNotify.FailedToDetermineCards(failedToDetermine, unknownCardTypes, unknownServants),
            )
        }

        return cards
    }
}
