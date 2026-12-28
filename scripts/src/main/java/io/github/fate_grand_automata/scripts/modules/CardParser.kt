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
import io.github.lib_automata.withRegionPattern
import javax.inject.Inject

@ScriptScope
class CardParser @Inject constructor(
    private val api: IFgoAutomataApi,
    private val servantTracker: ServantTracker,
) :
    IFgoAutomataApi by api {

    var visionHook: BattleVisionHook? = null

    internal val requiresColorFrame: Boolean
        get() {
            val activeHook = visionHook ?: servantTracker.visionHook
            return activeHook != null &&
                activeHook.isOnnxRecognitionEnabled &&
                !servantTracker.isServantFaceCardCheckSkipped &&
                servantTracker.frontlineVisionLocks.isNotEmpty()
        }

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
        val activeVisionHook = (visionHook ?: servantTracker.visionHook)?.takeIf { it.isOnnxRecognitionEnabled }
        val frontlineLocks = if (activeVisionHook != null && !servantTracker.isServantFaceCardCheckSkipped) {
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
            val frontlineComplete = servantTracker.deployed.isNotEmpty() &&
                frontlineLocks.size >= servantTracker.deployed.size
            val frontlineEntityIds = frontlineLocks.values.mapNotNull { servantTracker.resolveLockEntityId(it) }
            val hasDuplicateFrontlineEntity = frontlineEntityIds.size < frontlineLocks.size ||
                frontlineEntityIds.toSet().size < frontlineEntityIds.size
            val skipUpfrontSupportTemplate = activeVisionHook.handlesSupportBadgeInternally &&
                frontlineComplete &&
                !hasDuplicateFrontlineEntity
            val supportBadgeFaces: Set<CommandCard.Face> = if (supportFieldSlot != null && !skipUpfrontSupportTemplate) {
                CommandCard.Face.list.filterTo(linkedSetOf()) { face ->
                    images[Images.Support] in locations.attack.supportCheckRegion(face)
                }
            } else {
                emptySet()
            }

            // Per-card Support-badge disambiguation (docs/avatar-vision-integration.md §9.1):
            // 1. When the vision hook handles support badges internally (v3.0 spatial aux head), skip all
            //    5 upfront template searches and fall back to template matching ONLY on any card that
            //    remains `AmbiguousDuplicate`.
            // 2. Otherwise, any card carrying a detected `+助战`/`SUPPORT` badge is directly locked to `supportFieldSlot`,
            //    while keeping `supportFieldSlot` in `frontlineLocks` for all other cards.
            // 3. Distinguish explicit `AmbiguousDuplicate` (must stay `TeamSlot.Unknown`, never force-split by
            //    legacy template fallback) from `Unresolved` / vision-unavailable.
            val expectedActiveSlots = servantTracker.deployed.size.takeIf { it > 0 }
            val includeUsableNps = servantTracker.shouldDetectUsableNpsWithVision
            val visionOutcomes: Map<CommandCard.Face, VisionCardOwnerOutcome>? =
                if (supportBadgeFaces.size == CommandCard.Face.list.size && supportFieldSlot != null) {
                    CommandCard.Face.list.associateWith { VisionCardOwnerOutcome.Resolved(supportFieldSlot) }
                } else {
                    val attackResult = try {
                        useColor {
                            useSameSnapIn {
                                api.withRegionPattern(locations.scriptArea, "battle-vision-command-cards") { screenshot ->
                                    activeVisionHook.detectCommandCardsAndUsableNps(
                                        screenshot = screenshot,
                                        frontline = frontlineLocks,
                                        expectedActiveSlots = expectedActiveSlots,
                                        supportFieldSlot = supportFieldSlot,
                                        includeUsableNps = includeUsableNps,
                                    )
                                }
                            }
                        }
                    } catch (_: Exception) {
                        null
                    }
                    if (attackResult?.usableNpCards != null) {
                        servantTracker.cacheAttackUsableNpCards(attackResult.usableNpCards)
                    }
                    val detected = attackResult?.cardOutcomes
                    if (detected == null && supportBadgeFaces.isEmpty()) {
                        null
                    } else {
                        CommandCard.Face.list.associateWith { face ->
                            if (face in supportBadgeFaces && supportFieldSlot != null) {
                                VisionCardOwnerOutcome.Resolved(supportFieldSlot)
                            } else {
                                val rawOutcome = detected?.get(face) ?: VisionCardOwnerOutcome.Unresolved
                                if (
                                    skipUpfrontSupportTemplate &&
                                    supportFieldSlot != null &&
                                    rawOutcome is VisionCardOwnerOutcome.AmbiguousDuplicate &&
                                    supportFieldSlot in rawOutcome.candidateSlots &&
                                    images[Images.Support] in locations.attack.supportCheckRegion(face)
                                ) {
                                    VisionCardOwnerOutcome.Resolved(supportFieldSlot)
                                } else {
                                    rawOutcome
                                }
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
                    isAmbiguousDuplicate = outcome is VisionCardOwnerOutcome.AmbiguousDuplicate,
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

                    it.servant is TeamSlot.Unknown && !servantTracker.isServantFaceCardCheckSkipped -> {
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
