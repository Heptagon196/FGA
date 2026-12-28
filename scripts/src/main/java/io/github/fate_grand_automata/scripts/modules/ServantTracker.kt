package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.IFgoAutomataApi
import io.github.fate_grand_automata.scripts.Images
import io.github.fate_grand_automata.scripts.ScriptLog
import io.github.fate_grand_automata.scripts.enums.CardTypeEnum
import io.github.fate_grand_automata.scripts.models.CommandCard
import io.github.fate_grand_automata.scripts.models.FieldSlot
import io.github.fate_grand_automata.scripts.models.OrderChangeMember
import io.github.fate_grand_automata.scripts.models.ServantTarget
import io.github.fate_grand_automata.scripts.models.TeamSlot
import io.github.fate_grand_automata.scripts.models.skills
import io.github.fate_grand_automata.scripts.models.toFieldSlot
import io.github.fate_grand_automata.scripts.prefs.IBattleConfig
import io.github.lib_automata.Pattern
import io.github.lib_automata.Region
import io.github.lib_automata.dagger.ScriptScope
import io.github.lib_automata.invalidateScreenshot
import io.github.lib_automata.isColorMode
import io.github.lib_automata.useUninvalidatedSnap
import io.github.lib_automata.withRegionPattern
import javax.inject.Inject
import kotlin.collections.mapValues
import kotlin.time.Duration.Companion.milliseconds

/** Deterministic NP card-color change rule for one servant skill slot (`1..3`) from Chaldea data. */
data class NpSkillChangeRule(
    val skillNum: Int,
    /** Remaining turns (`> 0`), or `<= 0` for permanent/indefinite until replaced. */
    val turns: Int,
    /** Left-to-right choice dialog card colors matching FGO's dialog button order. */
    val choices: List<CardTypeEnum>,
)

/** Vision-locked frontline servant identity for one [FieldSlot] (Stage 1). */
data class FrontlineVisionLock(
    val baseIconId: String,
    val servantId: Int? = null,
    val entityId: String? = null,
    val gameplayFormId: String? = null,
    val score: Float = 0f,
    val margin: Float = 0f,
    val appearanceMargin: Float? = null,
    val npCardType: CardTypeEnum? = null,
    /**
     * Chaldea skill NP-card-color change rules:
     * - `null`: unavailable (legacy index/vanilla hook) -> fall back to legacy dialog check
     * - `emptyList()`: verified none -> never open details dialog for choice skills
     * - non-empty: resolve directly from the clicked [ServantTarget] + turn countdown (0 dialogs)
     */
    val npSkillChanges: List<NpSkillChangeRule>? = null,
)

/** Outcome of Stage 2A vision command-card ownership detection for one face card. */
sealed interface VisionCardOwnerOutcome {
    /** Unique, reliable frontline slot ownership. */
    data class Resolved(val fieldSlot: FieldSlot) : VisionCardOwnerOutcome

    /**
     * Explicit same-form duplicate frontline ambiguity (e.g. dual Castoria without distinguishing badge/appearance).
     * Callers MUST preserve `TeamSlot.Unknown` rather than letting legacy template fallback fabricate a split.
     */
    data class AmbiguousDuplicate(val candidateSlots: List<FieldSlot>) : VisionCardOwnerOutcome

    /** Low confidence, incomplete frontline, or unreadable crop. */
    data object Unresolved : VisionCardOwnerOutcome
}

/** Combined Stage 2A Attack-screen vision result (5 face cards + optional usable NPs from one batch). */
data class AttackVisionResult(
    val cardOutcomes: Map<CommandCard.Face, VisionCardOwnerOutcome>,
    val usableNpCards: Set<CommandCard.NP>? = null,
)

/** Stage-0 Party Confirmation screen observation for runtime party-prior extraction. */
data class PartyConfirmVisionObservation(
    val resolvedEntityIds: Set<String>,
    val resolvedSlots: Int,
    val nonBlankSlots: Int,
    val slotEntityIds: Map<Int, String> = emptyMap(),
)

/**
 * Optional external vision hook for zero-dialog frontline identification (Stage 1) and
 * frontline 3-way command-card / NP ownership recognition (Stage 2A).
 * Defaults to `null` so vanilla FGA behavior is 100% unchanged when not attached.
 */
interface BattleVisionHook {
    /**
     * When true, the vision hook resolves `+助战` / SUPPORT badges internally (e.g. spatial aux head)
     * so [CardParser] can skip redundant 5x template-matching passes on settled hands, falling back
     * to template matching only on explicit [VisionCardOwnerOutcome.AmbiguousDuplicate] cards.
     */
    val handlesSupportBadgeInternally: Boolean get() = false

    /**
     * True when ONNX frontline / command-card / NP recognition is enabled for this battle session.
     * When `false`, pure-OpenCV hooks (`areBigCardsVisuallySettled`, `onTraceEvent`, and `Caster`
     * target-modal early-exit) remain active, while [Battle], [ServantTracker], [CardParser], and
     * [AutoBattle] skip vision color captures and treat servant face-card tracking as bypassed.
     */
    val isOnnxRecognitionEnabled: Boolean get() = true

    /**
     * Lightweight (<1ms pixel) check verifying that big command cards have finished flipping in
     * before invoking full card parsing / ONNX inference during early-exit polling.
     */
    fun areBigCardsVisuallySettled(screenshot: Pattern): Boolean = true

    /**
     * Stage 1: identifies frontline servants from the battle-screen bottom status portraits
     * (batch-3, zero details-dialog clicks). Returning null or empty falls back to legacy FGA tracking.
     */
    fun detectFrontline(screenshot: Pattern): Map<FieldSlot, FrontlineVisionLock>? = null

    /**
     * Stage 2A: matches the 5 big command cards on the attack screen against the locked [frontline]
     * (3-way matching). Returning null falls back to legacy FGA face-card template matching.
     * Visually indistinguishable duplicate frontline icons must return null rather than a fabricated split.
     */
    fun detectCommandCardOwners(
        screenshot: Pattern,
        frontline: Map<FieldSlot, FrontlineVisionLock>,
    ): Map<CommandCard.Face, FieldSlot?>? = null

    /**
     * Detailed Stage 2A card ownership hook distinguishing unique [VisionCardOwnerOutcome.Resolved],
     * explicit [VisionCardOwnerOutcome.AmbiguousDuplicate] (must NOT fall back to legacy templates),
     * and [VisionCardOwnerOutcome.Unresolved]. Defaults to wrapping [detectCommandCardOwners].
     */
    fun detectCommandCardOutcomes(
        screenshot: Pattern,
        frontline: Map<FieldSlot, FrontlineVisionLock>,
        expectedActiveSlots: Int? = null,
        supportFieldSlot: FieldSlot? = null,
    ): Map<CommandCard.Face, VisionCardOwnerOutcome>? {
        val legacy = detectCommandCardOwners(screenshot, frontline) ?: return null
        return CommandCard.Face.list.associateWith { face ->
            legacy[face]?.let { VisionCardOwnerOutcome.Resolved(it) } ?: VisionCardOwnerOutcome.Unresolved
        }
    }

    /**
     * Combined Stage 2A Attack-screen hook that matches the 5 big command cards and (optionally)
     * the 3 NP slots in a single forward pass to eliminate redundant ONNX invocations.
     * Defaults to wrapping [detectCommandCardOutcomes] with `usableNpCards = null`.
     */
    fun detectCommandCardsAndUsableNps(
        screenshot: Pattern,
        frontline: Map<FieldSlot, FrontlineVisionLock>,
        expectedActiveSlots: Int? = null,
        supportFieldSlot: FieldSlot? = null,
        includeUsableNps: Boolean = true,
    ): AttackVisionResult? {
        val outcomes = detectCommandCardOutcomes(
            screenshot = screenshot,
            frontline = frontline,
            expectedActiveSlots = expectedActiveSlots,
            supportFieldSlot = supportFieldSlot,
        ) ?: return null
        return AttackVisionResult(cardOutcomes = outcomes, usableNpCards = null)
    }

    /**
     * Optional Stage 2A NP-card presence detector used when zero-dialog mode skipped capturing
     * details-dialog face-card templates. Returning null falls back to legacy face-card template matching.
     */
    fun detectUsableNpCards(
        screenshot: Pattern,
        frontline: Map<FieldSlot, FrontlineVisionLock>,
    ): Set<CommandCard.NP>? = null

    /**
     * Stage-0 Party Confirmation screen 6-slot portrait scan used to populate an automatic
     * fallback-only party prior before entering battle.
     */
    fun detectPartyConfirmServants(screenshot: Pattern): PartyConfirmVisionObservation? = null

    /** Updates the runtime fallback-only party entity prior observed on Party Confirmation. */
    fun updateObservedPartyEntityIds(entityIds: Set<String>) {}

    /**
     * Optional structured trace callback invoked on early-exit completions and severe timeouts.
     * [screenshot] is provided only when [isSevere] is true and a frame is available.
     */
    fun onTraceEvent(
        category: String,
        action: String,
        detail: String = "",
        elapsedMs: Long? = null,
        isSevere: Boolean = false,
        screenshot: Pattern? = null,
    ) {}
}

@ScriptScope
class ServantTracker @Inject constructor(
    private val api: IFgoAutomataApi,
    private val battleConfig: IBattleConfig,
) :
    IFgoAutomataApi by api,
    AutoCloseable {

    var visionHook: BattleVisionHook? = null

    /**
     * When `true` (e.g. conditional battle runtime), forces [shouldDetectUsableNpsWithVision] to
     * include the 3 NP crops in the Attack-screen batch even when legacy chain priority / NP spam
     * are disabled.
     */
    var forceDetectUsableNpsWithVision: Boolean = false

    /**
     * True when servant face-card identification is explicitly bypassed for this run: either via
     * [IPreferences.skipServantFaceCardCheck], or when a [BattleVisionHook] is explicitly configured
     * with [BattleVisionHook.isOnnxRecognitionEnabled] set to `false`.
     */
    val isServantFaceCardCheckSkipped: Boolean
        get() = prefs.skipServantFaceCardCheck || (visionHook?.isOnnxRecognitionEnabled == false)

    /**
     * True if the most recent [orderChanged] call opened a Servant details dialog
     * (via [initFaceCard] or [refreshNpCardType]). Used by [Caster] to avoid stale A4 reuse.
     */
    var lastOrderChangedOpenedDialog: Boolean = false
        private set

    private var detailsDialogOpenCount: Int = 0

    private val _frontlineVisionLocks = mutableMapOf<FieldSlot, FrontlineVisionLock>()
    val frontlineVisionLocks: Map<FieldSlot, FrontlineVisionLock> get() = _frontlineVisionLocks.toMap()
    private val visionBaseIconsByTeamSlot = mutableMapOf<TeamSlot, MutableSet<String>>()
    private val visionEntityIdsByTeamSlot = mutableMapOf<TeamSlot, MutableSet<String>>()
    private var cachedAttackUsableNpCards: Set<CommandCard.NP>? = null

    internal fun resolveLockEntityId(lock: FrontlineVisionLock): String? =
        lock.entityId?.trim()?.takeIf { it.isNotEmpty() }
            ?: lock.baseIconId.trim().takeIf { it.isNotEmpty() }
                ?.substringBefore("_asc")
                ?.substringBefore("_cos")
                ?.takeIf { it.isNotEmpty() }

    /** Returns the currently locked vision `entityId` for [slot], or `null` when unlocked. */
    fun resolveFrontlineEntityId(slot: FieldSlot): String? =
        _frontlineVisionLocks[slot]?.let(::resolveLockEntityId)

    /** Replaces [_frontlineVisionLocks] with an already-captured Stage-1 vision result (e.g. from Order-Change polling). */
    fun updateFrontlineVisionLocks(detected: Map<FieldSlot, FrontlineVisionLock>) {
        _frontlineVisionLocks.clear()
        _frontlineVisionLocks.putAll(detected)
    }

    /** Merges newly detected frontline locks without wiping unaffected slots (e.g. during Order Change). */
    fun mergeFrontlineVisionLocks(detected: Map<FieldSlot, FrontlineVisionLock>) {
        _frontlineVisionLocks.putAll(detected)
    }

    /**
     * True when Stage-2A vision should also detect usable NPs in the same Attack-screen forward pass.
     * Avoids running 3 wasted NP crops (`batch-8` vs `batch-5`) when neither conditional battle nor
     * chain-priority NP spam needs usable NP detection.
     */
    val shouldDetectUsableNpsWithVision: Boolean
        get() = !isServantFaceCardCheckSkipped &&
            visionHook?.isOnnxRecognitionEnabled == true &&
            _frontlineVisionLocks.isNotEmpty() &&
            faceCardImages.none { it.key in deployed.values } &&
            (
                forceDetectUsableNpsWithVision ||
                    (
                        battleConfig.useChainPriority.any { it } &&
                            battleConfig.spam.orEmpty().any { it.np.spam != io.github.fate_grand_automata.scripts.enums.SpamEnum.None }
                        )
                )

    /** Returns cached Attack-screen usable NP cards without triggering a screenshot, or `null` on cache miss. */
    fun cachedAttackUsableNpCardsOrNull(): Set<CommandCard.NP>? = cachedAttackUsableNpCards

    /** Caches usable NP cards detected during [CardParser.parse] so [npCardsDetectedUsingServantFaces] avoids a second pass. */
    fun cacheAttackUsableNpCards(usableNps: Set<CommandCard.NP>?) {
        cachedAttackUsableNpCards = usableNps
    }

    /** Clears cached Attack-screen usable NP cards before entering a new Attack screen or turn. */
    fun clearAttackCardCache() {
        cachedAttackUsableNpCards = null
    }

    /** Clears the runtime fallback-only party entity prior on [visionHook]. */
    fun clearObservedPartyPrior() {
        visionHook?.updateObservedPartyEntityIds(emptySet())
    }

    /** Forwards Party Confirmation observed entity IDs to [visionHook] as a fallback-only Stage-1 prior. */
    fun observePartyConfirmPrior(entityIds: Set<String>) {
        if (entityIds.isNotEmpty()) {
            visionHook?.updateObservedPartyEntityIds(entityIds)
        }
    }

    private val servantQueue = mutableListOf<TeamSlot>()
    private val _deployed = mutableMapOf<FieldSlot, TeamSlot>()
    val deployed: Map<FieldSlot, TeamSlot> = _deployed

    /**
     * Servants like Mélusine and Ptolemaios change their NP type when they transform with their skill,
     * so the NP type is tracked per form: [npCardTypes] for the form the Servant entered the field in,
     * [transformedNpCardTypes] for the other form, and [transformedServants] for who is currently in the other form.
     */
    private val npCardTypes = mutableMapOf<TeamSlot, CardTypeEnum>()
    private val transformedNpCardTypes = mutableMapOf<TeamSlot, CardTypeEnum>()
    private val transformedServants = mutableSetOf<TeamSlot>()

    /**
     * NP types changed by a skill for a limited time (e.g. Emiya's or BB Dubai's skill with a choice).
     * They take precedence over the type of the form until a read confirms the form's type again.
     */
    private val changedNpCardTypes = mutableMapOf<TeamSlot, CardTypeEnum>()
    /** Remaining active turns for Chaldea-derived [changedNpCardTypes]; ticks down only while on field. */
    private val changedNpCardTurnsRemaining = mutableMapOf<TeamSlot, Int>()

    /**
     * Tracks when to reopen each Servant's details. A readable counter delays the next check
     * until the banner should expire. While waiting, planning continues to use the last known type.
     */
    private val npCardTypesToReadAgain = NpCardTypeRechecks()

    fun nextRun() {
        servantQueue.clear()
        servantQueue.addAll(
            listOf(TeamSlot.D, TeamSlot.E, TeamSlot.F),
        )

        _deployed.clear()
        _deployed.putAll(
            mapOf(
                FieldSlot.A to TeamSlot.A,
                FieldSlot.B to TeamSlot.B,
                FieldSlot.C to TeamSlot.C,
            ),
        )

        // Every run starts with all Servants in the form they entered the field in
        transformedServants.clear()
        changedNpCardTypes.clear()
        changedNpCardTurnsRemaining.clear()
        npCardTypesToReadAgain.clear()
        _frontlineVisionLocks.clear()
        visionBaseIconsByTeamSlot.clear()
        visionEntityIdsByTeamSlot.clear()
        cachedAttackUsableNpCards = null
        lastOrderChangedOpenedDialog = false
        clearObservedPartyPrior()
        visionHook?.onTraceEvent("run", "next_run", "reset")
    }

    init {
        nextRun()
    }

    data class TeamSlotData(val checkImage: MutableList<Pattern>, val skills: List<Pattern>) : AutoCloseable {
        override fun close() {
            checkImage.forEach { it.close() }
            skills.forEach { it.close() }
        }
    }

    val checkImages = mutableMapOf<TeamSlot, TeamSlotData>()
    private var supportSlot: TeamSlot? = null

    /** Active frontline [FieldSlot] currently holding the Support Servant, or `null` if absent / treated as own. */
    val supportFieldSlot: FieldSlot?
        get() = supportSlot?.toFieldSlot()

    private val faceCardImages = mutableMapOf<TeamSlot, MutableList<Pattern>>()

    private val npSplashImages = mapOf(
        CardTypeEnum.Buster to images[Images.NpBuster],
        CardTypeEnum.Arts to images[Images.NpArts],
        CardTypeEnum.Quick to images[Images.NpQuick],
    )

    fun getNpCardType(teamSlot: TeamSlot): CardTypeEnum =
        changedNpCardTypes[teamSlot] ?: formNpCardType(teamSlot) ?: CardTypeEnum.Unknown

    private fun formNpCardType(teamSlot: TeamSlot): CardTypeEnum? = formNpCardTypes(teamSlot)[teamSlot]

    private fun formNpCardTypes(teamSlot: TeamSlot) =
        if (teamSlot in transformedServants) transformedNpCardTypes else npCardTypes

    override fun close() {
        checkImages.values.forEach { it.close() }
        faceCardImages.values.flatten().forEach { it.close() }
        checkImages.clear()
        faceCardImages.clear()
    }

    private fun captureGrayPattern(region: Region, tag: String, convertToGrayscale: Boolean): Pattern =
        if (convertToGrayscale) {
            api.withRegionPattern(region, tag) { it.toGrayscale() }
        } else {
            region.getPattern(tag)
        }

    private fun initStaticInCurrentSnap(
        teamSlot: TeamSlot,
        slot: FieldSlot,
        knownIsSupport: Boolean? = null,
        convertNewPatternsToGrayscale: Boolean = false,
    ) {
        messages.log(
            ScriptLog.ServantEnteredSlot(
                servant = teamSlot,
                slot = slot,
            ),
        )

        val isSupport = knownIsSupport ?: isSupport(slot)

        if (teamSlot !in checkImages || isSupport) {
            checkImages[teamSlot]?.close()
            checkImages[teamSlot] = TeamSlotData(
                checkImage = mutableListOf(
                    captureGrayPattern(
                        region = locations.battle.servantChangeCheckRegion(slot),
                        tag = "Servant $teamSlot",
                        convertToGrayscale = convertNewPatternsToGrayscale,
                    ),
                ),
                skills = slot.skills().mapIndexed { index, it ->
                    captureGrayPattern(
                        region = locations.battle.imageRegion(it),
                        tag = "Servant $teamSlot S${index + 1}",
                        convertToGrayscale = convertNewPatternsToGrayscale,
                    )
                },
            )
        }

        if (supportSlot == null && isSupport) {
            supportSlot = teamSlot
        }

        _frontlineVisionLocks[slot]?.let { lock ->
            visionBaseIconsByTeamSlot.getOrPut(teamSlot) { mutableSetOf() }.add(lock.baseIconId)
            resolveLockEntityId(lock)?.let { ent ->
                visionEntityIdsByTeamSlot.getOrPut(teamSlot) { mutableSetOf() }.add(ent)
            }
            lock.npCardType?.takeUnless { it == CardTypeEnum.Unknown }?.let { knownNp ->
                if (teamSlot !in npCardTypes) {
                    npCardTypes[teamSlot] = knownNp
                }
            }
        }
    }

    private fun init(teamSlot: TeamSlot, slot: FieldSlot) {
        // use same screenshot for support + face detection
        useSameSnapIn {
            initStaticInCurrentSnap(teamSlot, slot)
        }

        // Supports also get a face card, so that their NP type is known
        // Don't useSameSnapIn here, since we open a dialog
        initFaceCard(teamSlot, slot)?.let { npCardTypes[teamSlot] = it }
    }

    /**
     * Compares the NP area of the Servant details dialog with the Buster/Arts/Quick splash images.
     * Logs a warning with all scores if no type matches.
     *
     * @return The best matching type, or null if none matches.
     */
    private fun detectNpCardType(teamSlot: TeamSlot, npImage: Pattern): CardTypeEnum? {
        // Similarity 0 returns the best score even when it is too low, so the warning can show it
        val scores = npSplashImages
            .mapValues { (_, splashImage) -> npImage.find(splashImage, 0.0)?.score ?: 0.0 }

        val npCardType = scores
            .filterValues { it >= prefs.npCardTypeSimilarity }
            .maxByOrNull { it.value }
            ?.key

        if (npCardType == null) {
            messages.log(ScriptLog.NpCardTypeNotDetected(teamSlot, scores, prefs.npCardTypeSimilarity))
        }

        return npCardType
    }

    /**
     * Drops the cached face card and NP types of [teamSlot], so that the next [initFaceCard] captures them again.
     */
    private fun forgetFaceCard(teamSlot: TeamSlot) {
        faceCardImages.remove(teamSlot)?.forEach { it.close() }
        npCardTypes.remove(teamSlot)
        transformedNpCardTypes.remove(teamSlot)
        transformedServants.remove(teamSlot)
        changedNpCardTypes.remove(teamSlot)
        changedNpCardTurnsRemaining.remove(teamSlot)
        npCardTypesToReadAgain.remove(teamSlot)
        visionBaseIconsByTeamSlot.remove(teamSlot)
        visionEntityIdsByTeamSlot.remove(teamSlot)
    }

    /**
     * Stage 1 zero-dialog frontline identification: runs one color battle-screen capture and
     * updates [_frontlineVisionLocks] via [visionHook]. No-op when [visionHook] is null.
     *
     * When [preserveExistingOnPartial] is true (e.g. during [orderChanged] fallback), a partial
     * detection merges into [_frontlineVisionLocks] (removing only [invalidatedSlot] if missing)
     * instead of wiping temporarily occluded B/C locks.
     */
    private fun refreshVisionFrontline(
        preserveExistingOnPartial: Boolean = false,
        invalidatedSlot: FieldSlot? = null,
    ) {
        val hook = visionHook?.takeIf { it.isOnnxRecognitionEnabled } ?: return
        val detected = try {
            useColor {
                useSameSnapIn {
                    api.withRegionPattern(locations.scriptArea, "battle-vision-frontline") { screenshot ->
                        hook.detectFrontline(screenshot)
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
        if (preserveExistingOnPartial) {
            if (detected.isNullOrEmpty()) {
                _frontlineVisionLocks.clear()
            } else if (detected.keys.containsAll(_deployed.keys)) {
                updateFrontlineVisionLocks(detected)
            } else {
                invalidatedSlot?.let { _frontlineVisionLocks.remove(it) }
                mergeFrontlineVisionLocks(detected)
            }
        } else {
            _frontlineVisionLocks.clear()
            if (!detected.isNullOrEmpty()) {
                _frontlineVisionLocks.putAll(detected)
            }
        }
    }

    private fun canSkipFaceCardDialog(teamSlot: TeamSlot, slot: FieldSlot, addAnotherImage: Boolean): Boolean {
        if (visionHook == null || slot !in _frontlineVisionLocks) return false
        val needsNpType = battleConfig.useChainPriority.any { it }
        if (!needsNpType) return true
        return if (addAnotherImage) {
            transformedNpCardTypes[teamSlot] != null
        } else {
            formNpCardType(teamSlot) != null
        }
    }

    /**
     * Captures the face card of the Servant in [slot] from their details dialog.
     *
     * @param addAnotherImage Capture even if [teamSlot] already has a face card, for a second form.
     * @return The NP type shown in the details dialog, or null if nothing was captured or no type matched.
     */
    private fun initFaceCard(teamSlot: TeamSlot, slot: FieldSlot, addAnotherImage: Boolean = false): CardTypeEnum? {
        if (isServantFaceCardCheckSkipped || (!addAnotherImage && teamSlot in faceCardImages)) {
            return null
        }
        if (canSkipFaceCardDialog(teamSlot, slot, addAnotherImage)) {
            return null
        }

        val (image, npImage) = readDetailsDialog(slot) {
            locations.battle.servantDetailsFaceCardRegion.getPattern("Face $teamSlot") to
                locations.battle.servantNpCardTypeRegion.getPattern("NP type $teamSlot")
        }

        faceCardImages.getOrPut(teamSlot) { mutableListOf() }
            .add(image)

        val npCardType = npImage.use { detectNpCardType(teamSlot, it) }

        // Give the battle screen time to settle after the dialog closes.
        250.milliseconds.wait()

        return npCardType
    }

    /**
     * Opens the details dialog of the Servant in [slot] on its INFO tab, runs [read] and closes the dialog again.
     * Waits for the INFO tab to render before [read] captures the screen.
     */
    private fun <T> readDetailsDialog(slot: FieldSlot, read: () -> T): T {
        detailsDialogOpenCount++
        locations.battle.servantOpenDetailsClick(slot).click()
        locations.battle.servantDetailsInfoClick.click()

        prefs.servantDetailsWait.wait()

        val result = read()

        locations.battle.extraInfoWindowCloseClick.click()

        return result
    }

    /**
     * Reads the NP type of the Servant in [fieldSlot] again from their details dialog, after a skill that lets
     * the player choose an option, such as Emiya's or BB Dubai's, which can change the NP type without changing the portrait.
     *
     * A type that differs from the form's is kept in [changedNpCardTypes] and checked next turn.
     * If the banner hides the type, its turn counter schedules the next read. An unreadable
     * counter means retry next turn. Checks end when a read confirms or establishes the form's type.
     */
    fun refreshNpCardType(fieldSlot: FieldSlot) {
        // Only Chain Priority plans around the NP type. Any wave may use it, so the type has to stay current.
        if (isServantFaceCardCheckSkipped || battleConfig.useChainPriority.none { it }) return
        // An unrecognized Servant has no NP type to plan around
        val teamSlot = _deployed[fieldSlot]?.takeUnless { it is TeamSlot.Unknown } ?: return

        val (npCardType, remainingTurns) = readDetailsDialog(fieldSlot) {
            useSameSnapIn {
                val type = locations.battle.servantNpCardTypeRegion.getPattern("NP type $teamSlot")
                    .use { detectNpCardType(teamSlot, it) }
                // Read the small banner digit on the same frame only if the splash was unreadable.
                val turns = if (type == null) {
                    parseNpChangeTurns(
                        locations.battle.servantNpChangeTurnsRegion.detectText(upscale = true),
                    )
                } else {
                    null
                }
                type to turns
            }
        }

        // Give the battle screen time to settle after the dialog closes.
        250.milliseconds.wait()

        val formTypes = formNpCardTypes(teamSlot)
        val formType = formTypes[teamSlot]
        // The change banner covers the NP read region during the effect, so a readable type
        // can fill in a missing baseline for the current form.
        val confirmedType = confirmedFormNpCardType(npCardType, formType)
        if (confirmedType != null) {
            if (formType == null) formTypes[teamSlot] = confirmedType
            changedNpCardTypes.remove(teamSlot)
            npCardTypesToReadAgain.remove(teamSlot)
        } else {
            if (npCardType != null) changedNpCardTypes[teamSlot] = npCardType
            npCardTypesToReadAgain.schedule(teamSlot, remainingTurns ?: 1)
        }
    }

    /**
     * Marks the NP type of the Servant in [fieldSlot] to be read again (see [npCardTypesToReadAgain]),
     * when it may have changed but couldn't be read now. The last known type is used until then.
     */
    fun npCardTypeMayHaveChanged(fieldSlot: FieldSlot) {
        if (isServantFaceCardCheckSkipped || battleConfig.useChainPriority.none { it }) return
        val teamSlot = _deployed[fieldSlot]?.takeUnless { it is TeamSlot.Unknown } ?: return

        // No dialog was available after the skill. Read at the next opportunity, including Order Change.
        npCardTypesToReadAgain.schedule(teamSlot, 0)
    }

    private fun needsNpCardTypeRead(fieldSlot: FieldSlot): Boolean {
        val teamSlot = _deployed[fieldSlot] ?: return false
        return npCardTypesToReadAgain.isDue(teamSlot)
    }

    private fun checkInCurrentSnap(
        slot: FieldSlot,
        pendingFaceCardInits: MutableList<Pair<TeamSlot, FieldSlot>>,
        knownPresent: Boolean? = null,
        knownIsSupport: Boolean? = null,
        convertNewPatternsToGrayscale: Boolean = false,
    ) {
        val present = knownPresent ?: locations.battle.servantPresentRegion(slot)
            .exists(images[Images.ServantExist], similarity = 0.70)
        // If a servant is not present, that means none are left in the backline
        if (!present) {
            _deployed.remove(slot)
            _frontlineVisionLocks.remove(slot)
            servantQueue.clear()
            return
        }

        val teamSlot = deployed[slot] ?: return
        if (teamSlot is TeamSlot.Unknown) return

        val checkImage = checkImages[teamSlot]?.checkImage

        if (checkImage == null) {
            initStaticInCurrentSnap(
                teamSlot = teamSlot,
                slot = slot,
                knownIsSupport = knownIsSupport,
                convertNewPatternsToGrayscale = convertNewPatternsToGrayscale,
            )
            pendingFaceCardInits += teamSlot to slot
            return
        }

        val visionLock = _frontlineVisionLocks[slot]
        val visionEntityId = visionLock?.let { resolveLockEntityId(it) }
        val knownEntityIds = visionEntityIdsByTeamSlot[teamSlot]
        // Compare servant `entityId` (NOT `baseIconId` or `gameplayFormId`) so same-form ascension flicker
        // or in-place skill transformations (Mélusine/Ptolemaios) update appearance hints without falsely
        // dequeueing a reserve member from `servantQueue` (docs/avatar-vision-integration.md §9.1).
        val isDifferentServant = if (visionEntityId != null && !knownEntityIds.isNullOrEmpty()) {
            visionEntityId !in knownEntityIds
        } else {
            checkImage.none { it in locations.battle.servantChangeCheckRegion(slot) }
        }
        val isSupport = knownIsSupport ?: isSupport(slot)
        val wasSupport = supportSlot == teamSlot

        // New run with different support
        if (wasSupport && isSupport && isDifferentServant) {
            forgetFaceCard(teamSlot)
            initStaticInCurrentSnap(
                teamSlot = teamSlot,
                slot = slot,
                knownIsSupport = isSupport,
                convertNewPatternsToGrayscale = convertNewPatternsToGrayscale,
            )
            pendingFaceCardInits += teamSlot to slot
        } else if (isDifferentServant || (wasSupport != isSupport)) {
            val newTeamSlot = servantQueue.removeFirstOrNull()

            if (newTeamSlot != null) {
                _deployed[slot] = newTeamSlot
                initStaticInCurrentSnap(
                    teamSlot = newTeamSlot,
                    slot = slot,
                    knownIsSupport = isSupport,
                    convertNewPatternsToGrayscale = convertNewPatternsToGrayscale,
                )
                pendingFaceCardInits += newTeamSlot to slot
            } else {
                // Something has gone wrong with matching servants, a servant is present but we don't know which one
                _deployed[slot] = TeamSlot.Unknown

                messages.log(
                    ScriptLog.ServantEnteredSlot(
                        servant = TeamSlot.Unknown,
                        slot = slot,
                    ),
                )
            }
        } else if (visionLock != null) {
            visionBaseIconsByTeamSlot.getOrPut(teamSlot) { mutableSetOf() }.add(visionLock.baseIconId)
            if (visionEntityId != null) {
                visionEntityIdsByTeamSlot.getOrPut(teamSlot) { mutableSetOf() }.add(visionEntityId)
            }
        }
    }

    private fun check(slot: FieldSlot) {
        val pendingFaceCardInits = mutableListOf<Pair<TeamSlot, FieldSlot>>()

        // Reuse an un-invalidated post-order-change snapshot (or share one snapshot) across
        // ServantExist, checkImage, isSupport, and initStaticInCurrentSnap (A5c).
        var present = false
        var needsS2Recheck = false
        api.useUninvalidatedSnap {
            present = locations.battle.servantPresentRegion(slot)
                .exists(images[Images.ServantExist], similarity = 0.70)
            if (!present) {
                val lock = _frontlineVisionLocks[slot]
                needsS2Recheck = lock != null && lock.score >= SERVANT_EXIST_RECHECK_MIN_LOCK_SCORE
            }
            if (present) {
                checkInCurrentSnap(
                    slot = slot,
                    pendingFaceCardInits = pendingFaceCardInits,
                    knownPresent = true,
                    convertNewPatternsToGrayscale = api.isColorMode,
                )
            }
        }

        // S2 safety: if this slot was reliably vision-locked (score >= 0.65f), perform one
        // EXPLICITLY invalidated/fresh re-check of ServantExist before destructively removing the slot.
        if (!present && needsS2Recheck) {
            api.invalidateScreenshot()
            useSameSnapIn {
                present = locations.battle.servantPresentRegion(slot)
                    .exists(images[Images.ServantExist], similarity = 0.70)
                if (present) {
                    checkInCurrentSnap(
                        slot = slot,
                        pendingFaceCardInits = pendingFaceCardInits,
                        knownPresent = true,
                        convertNewPatternsToGrayscale = false,
                    )
                }
            }
        }

        if (!present) {
            _deployed.remove(slot)
            _frontlineVisionLocks.remove(slot)
            servantQueue.clear()
            return
        }

        // Details-dialog clicks stay strictly OUTSIDE useSameSnapIn / useUninvalidatedSnap.
        pendingFaceCardInits.forEach { (teamSlot, fieldSlot) ->
            initFaceCard(teamSlot, fieldSlot)?.let { npCardTypes[teamSlot] = it }
        }
    }

    /**
     * Handles post-skill NP card-color updates for [fieldSlot] after casting [skillNum] (`1..3`) with [targets].
     *
     * When Chaldea-derived [FrontlineVisionLock.npSkillChanges] metadata is present:
     * - Skills without an NP-color-change rule (e.g. Kukulkan, BB Dubai, UDK-Barghest, Soujuurou) do nothing (0 dialogs).
     * - Skills with a rule (e.g. Emiya S3, Space Ishtar S2) update [changedNpCardTypes] and [changedNpCardTurnsRemaining]
     *   directly from the clicked choice target (0 dialogs on both cast and expiration!).
     * Falls back to legacy [refreshNpCardType] / [npCardTypeMayHaveChanged] only when metadata is absent or choice is unmapped.
     *
     * @return `true` if a details-dialog re-read ([refreshNpCardType]) was opened, `false` otherwise.
     */
    fun onServantSkillCast(
        fieldSlot: FieldSlot,
        skillNum: Int,
        targets: List<ServantTarget>,
        isBattleScreenBack: Boolean,
    ): Boolean {
        if (isServantFaceCardCheckSkipped || battleConfig.useChainPriority.none { it }) return false
        val teamSlot = _deployed[fieldSlot]?.takeUnless { it is TeamSlot.Unknown } ?: return false

        val skillRules = _frontlineVisionLocks[fieldSlot]?.npSkillChanges
        if (skillRules != null) {
            val rule = skillRules.firstOrNull { it.skillNum == skillNum } ?: return false
            val chosenCard = resolveSkillChoiceNpCard(rule, targets)
            if (chosenCard != null && chosenCard != CardTypeEnum.Unknown) {
                npCardTypesToReadAgain.remove(teamSlot)
                if (chosenCard == formNpCardType(teamSlot)) {
                    changedNpCardTypes.remove(teamSlot)
                    changedNpCardTurnsRemaining.remove(teamSlot)
                } else {
                    changedNpCardTypes[teamSlot] = chosenCard
                    if (rule.turns > 0) {
                        changedNpCardTurnsRemaining[teamSlot] = rule.turns
                    } else {
                        changedNpCardTurnsRemaining.remove(teamSlot)
                    }
                }
                return false
            }
        }

        val hasChoice = targets.any { target ->
            when (target) {
                ServantTarget.A, ServantTarget.B, ServantTarget.C, ServantTarget.Transform -> false
                else -> true
            }
        }
        if (hasChoice) {
            if (isBattleScreenBack) {
                refreshNpCardType(fieldSlot)
                return true
            } else {
                npCardTypeMayHaveChanged(fieldSlot)
            }
        }
        return false
    }

    private fun resolveSkillChoiceNpCard(rule: NpSkillChangeRule, targets: List<ServantTarget>): CardTypeEnum? {
        val choices = rule.choices
        if (choices.isEmpty()) return null
        if (choices.size == 1) return choices[0]

        val idx: Int? = when (choices.size) {
            2 -> targets.firstNotNullOfOrNull { target ->
                when (target) {
                    ServantTarget.Left,
                    ServantTarget.Option1,
                    ServantTarget.SpecialTarget.Choice2OptionA,
                    -> 0
                    ServantTarget.Right,
                    ServantTarget.Option2,
                    ServantTarget.SpecialTarget.Choice2OptionB,
                    -> 1
                    else -> null
                }
            }
            3 -> targets.firstNotNullOfOrNull { target ->
                when (target) {
                    ServantTarget.SpecialTarget.Choice3OptionA -> 0
                    ServantTarget.SpecialTarget.Choice3OptionB -> 1
                    ServantTarget.SpecialTarget.Choice3OptionC -> 2
                    else -> null
                }
            } ?: targets.firstNotNullOfOrNull { target ->
                when (target) {
                    ServantTarget.A -> 0
                    ServantTarget.B -> 1
                    ServantTarget.C -> 2
                    else -> null
                }
            }
            else -> null
        }
        return idx?.let { choices.getOrNull(it) }
    }

    fun beginTurn() {
        npCardTypesToReadAgain.beginTurn()
        // Tick down Chaldea-tracked temporary NP card changes for servants currently on the field
        // (benched servants freeze their buff duration in FGO).
        val onFieldTeamSlots = _deployed.values.toSet()
        val expiredSlots = mutableListOf<TeamSlot>()
        changedNpCardTurnsRemaining.forEach { (slot, remaining) ->
            if (slot in onFieldTeamSlots) {
                val next = remaining - 1
                if (next <= 0) {
                    expiredSlots += slot
                } else {
                    changedNpCardTurnsRemaining[slot] = next
                }
            }
        }
        expiredSlots.forEach { slot ->
            changedNpCardTurnsRemaining.remove(slot)
            changedNpCardTypes.remove(slot)
        }

        cachedAttackUsableNpCards = null
        val pendingFaceCardInits = mutableListOf<Pair<TeamSlot, FieldSlot>>()
        val hook = visionHook?.takeIf { it.isOnnxRecognitionEnabled }
        if (hook != null) {
            val presentBySlot = mutableMapOf<FieldSlot, Boolean>()
            val supportBySlot = mutableMapOf<FieldSlot, Boolean>()
            var recheck: List<FieldSlot> = emptyList()

            // Reuse the un-invalidated turn-start color snapshot (A4) or take ONE shared color snapshot
            // for frontline vision + ServantExist + ServantCheckSupport + local BGR->GRAY checkImages.
            useColor {
                api.useUninvalidatedSnap {
                    val detected = try {
                        api.withRegionPattern(locations.scriptArea, "battle-vision-frontline") { screenshot ->
                            hook.detectFrontline(screenshot)
                        }
                    } catch (_: Exception) {
                        null
                    }
                    _frontlineVisionLocks.clear()
                    if (!detected.isNullOrEmpty()) {
                        _frontlineVisionLocks.putAll(detected)
                    }

                    FieldSlot.list.forEach { slot ->
                        val present = locations.battle.servantPresentRegion(slot)
                            .exists(images[Images.ServantExist], similarity = 0.70)
                        presentBySlot[slot] = present
                        if (present) {
                            val teamSlot = deployed[slot]
                            if (teamSlot != null && teamSlot !is TeamSlot.Unknown) {
                                supportBySlot[slot] = isSupport(slot)
                            }
                        }
                    }

                    // S2 safety: if ServantExist missed on the shared color snapshot for a slot that was
                    // reliably vision-locked on that exact frame (score >= 0.65f), defer to an explicit
                    // fresh grayscale re-check outside the shared color snapshot.
                    recheck = FieldSlot.list.filter { slot ->
                        val lock = _frontlineVisionLocks[slot]
                        presentBySlot[slot] != true && lock != null && lock.score >= SERVANT_EXIST_RECHECK_MIN_LOCK_SCORE
                    }

                    if (recheck.isEmpty()) {
                        FieldSlot.list.forEach { slot ->
                            checkInCurrentSnap(
                                slot = slot,
                                pendingFaceCardInits = pendingFaceCardInits,
                                knownPresent = presentBySlot[slot],
                                knownIsSupport = supportBySlot[slot],
                                convertNewPatternsToGrayscale = true,
                            )
                        }
                    }
                }
            }

            if (recheck.isNotEmpty()) {
                useSameSnapIn {
                    recheck.forEach { slot ->
                        val recheckedPresent = locations.battle.servantPresentRegion(slot)
                            .exists(images[Images.ServantExist], similarity = 0.70)
                        if (recheckedPresent) {
                            presentBySlot[slot] = true
                            val teamSlot = deployed[slot]
                            if (teamSlot != null && teamSlot !is TeamSlot.Unknown) {
                                supportBySlot[slot] = isSupport(slot)
                            }
                        }
                    }
                    FieldSlot.list.forEach { slot ->
                        checkInCurrentSnap(
                            slot = slot,
                            pendingFaceCardInits = pendingFaceCardInits,
                            knownPresent = presentBySlot[slot],
                            knownIsSupport = supportBySlot[slot],
                            convertNewPatternsToGrayscale = false,
                        )
                    }
                }
            }
        } else {
            // Vanilla FGA: reuse the un-invalidated turn-start grayscale snapshot or take ONE shared snapshot.
            api.useUninvalidatedSnap {
                FieldSlot.list.forEach { slot ->
                    checkInCurrentSnap(slot, pendingFaceCardInits, convertNewPatternsToGrayscale = false)
                }
            }
        }

        // Details-dialog clicks stay strictly OUTSIDE useSameSnapIn.
        pendingFaceCardInits.forEach { (teamSlot, slot) ->
            initFaceCard(teamSlot, slot)?.let { npCardTypes[teamSlot] = it }
        }

        // An NP type changed by a skill reverts when the skill's effect ends
        FieldSlot.list
            .filter { needsNpCardTypeRead(it) }
            .forEach { refreshNpCardType(it) }
    }

    fun orderChanged(
        starting: OrderChangeMember.Starting,
        sub: OrderChangeMember.Sub,
        skipVisionRefresh: Boolean = false,
    ) {
        lastOrderChangedOpenedDialog = false
        val dialogCountBefore = detailsDialogOpenCount
        val startingSlot = when (starting) {
            OrderChangeMember.Starting.A -> FieldSlot.A
            OrderChangeMember.Starting.B -> FieldSlot.B
            OrderChangeMember.Starting.C -> FieldSlot.C
        }
        val subIndex = sub.autoSkillCode - OrderChangeMember.Sub.A.autoSkillCode

        try {
            if (subIndex in servantQueue.indices) {
                deployed[startingSlot]?.let { swapOut ->
                    _deployed[startingSlot] = servantQueue[subIndex]
                    servantQueue[subIndex] = swapOut

                    cachedAttackUsableNpCards = null
                    if (!skipVisionRefresh) {
                        refreshVisionFrontline(
                            preserveExistingOnPartial = true,
                            invalidatedSlot = startingSlot,
                        )
                    }
                    check(startingSlot)

                    // beginTurn() only runs NP type re-checks for the Servants on the field at that time,
                    // so a Servant brought in here with a changed type or a due re-check is read now
                    if (needsNpCardTypeRead(startingSlot)) {
                        refreshNpCardType(startingSlot)
                    }
                }
            }
        } finally {
            lastOrderChangedOpenedDialog = detailsDialogOpenCount > dialogCountBefore
        }
    }

    fun faceCardsGroupedByServant(): Map<TeamSlot, Collection<CommandCard.Face>> {
        if (isServantFaceCardCheckSkipped) {
            return emptyMap()
        }

        val cardsRemaining = CommandCard.Face.list.toMutableSet()
        val result = mutableMapOf<TeamSlot, Set<CommandCard.Face>>()

        supportSlot?.let { supportSlot ->
            if (supportSlot in deployed.values) {
                val matched = cardsRemaining.filter { card ->
                    images[Images.Support] in locations.attack.supportCheckRegion(card)
                }.toSet()

                cardsRemaining -= matched
                result[supportSlot] = matched
            }
        }

        // If no card has the support label (e.g. hidden by too many buffs), match the support by its face instead
        val isSupportFound = result[supportSlot].orEmpty().isNotEmpty()

        val ownedServants = faceCardImages
            .filterKeys { (!isSupportFound || it != supportSlot) && it in deployed.values }
        cardsRemaining
            .groupBy { card ->
                // find the best matching Servant which isn't the support
                ownedServants
                    .mapValues { (_, images) ->
                        images.maxOf { image ->
                            locations.attack.servantMatchRegion(card)
                                .find(image, 0.5)?.score ?: 0.0
                        }
                    }
                    .filterValues { it > 0.0 }
                    .maxByOrNull { it.value }
                    ?.key
            }
            .filterKeys { it != null }
            .entries
            .associateTo(result) { (key, value) -> key!! to value.toSet() }

        result.forEach { (servant, cards) ->
            messages.log(
                ScriptLog.CardsBelongToServant(
                    cards,
                    servant,
                    isSupport = servant == supportSlot,
                ),
            )
        }

        return result
    }

    fun npCardsDetectedUsingServantFaces(): Set<CommandCard.NP> {
        if (isServantFaceCardCheckSkipped) {
            return emptySet()
        }

        cachedAttackUsableNpCards?.let { return it }

        val deployedServants = faceCardImages
            .filterKeys { it in deployed.values }

        val hook = visionHook?.takeIf { it.isOnnxRecognitionEnabled }
        if (deployedServants.isEmpty() && hook != null && _frontlineVisionLocks.isNotEmpty()) {
            val visionDetected = try {
                useColor {
                    api.useUninvalidatedSnap {
                        api.withRegionPattern(locations.scriptArea, "battle-vision-np-cards") { screenshot ->
                            hook.detectUsableNpCards(screenshot, frontlineVisionLocks)
                        }
                    }
                }
            } catch (_: Exception) {
                null
            }
            if (visionDetected != null) {
                cachedAttackUsableNpCards = visionDetected
                return visionDetected
            }
        }

        val npCards = CommandCard.NP.list.toSet()

        val result = api.useUninvalidatedSnap {
            val scores = npCards
                .map { npCard ->
                    npCard to deployedServants
                        .filterKeys { it.toFieldSlot() == npCard.toFieldSlot() }
                        .mapValues { (_, images) ->
                            images.maxOf { image ->
                                // Searching at the configured similarity makes every value of the setting take effect
                                locations.attack.servantNPMatchRegion(npCard)
                                    .find(image, prefs.npCardDetectionSimilarity)?.score ?: 0.0
                            }
                        }
                        .values
                }
            scores
                .filter { (_, values) ->
                    values.filter { it >= prefs.npCardDetectionSimilarity }.maxByOrNull { it } != null
                }
                .map { it.first }
                .toSet()
        }

        cachedAttackUsableNpCards = result
        return result
    }

    /**
     * Updates the form of the Servant in [fieldSlot] after a skill like Mélusine's or Ptolemaios's 3rd skill.
     * The form is read from the portrait, so a skill that was rejected (e.g. on cooldown) changes nothing.
     *
     * The first time the portrait changes, the other form's image is added to the existing one so both are
     * detected as the same Servant, and that form's face card and NP type are captured.
     */
    fun servantTransformed(fieldSlot: FieldSlot) {
        val teamSlot = _deployed[fieldSlot] ?: return
        val checkImage = checkImages[teamSlot]?.checkImage ?: return
        val portraitRegion = locations.battle.servantChangeCheckRegion(fieldSlot)

        if (visionHook?.isOnnxRecognitionEnabled == true) {
            val previousLock = _frontlineVisionLocks[fieldSlot]
            refreshVisionFrontline()
            val updatedLock = _frontlineVisionLocks[fieldSlot]
            if (updatedLock != null && previousLock != null) {
                val knownIcons = visionBaseIconsByTeamSlot.getOrPut(teamSlot) { mutableSetOf(previousLock.baseIconId) }
                if (updatedLock.baseIconId !in knownIcons) {
                    knownIcons.add(updatedLock.baseIconId)
                    transformedServants += teamSlot
                    updatedLock.npCardType?.takeUnless { it == CardTypeEnum.Unknown }?.let { knownNp ->
                        transformedNpCardTypes[teamSlot] = knownNp
                    }
                    initFaceCard(teamSlot, fieldSlot, addAnotherImage = true)
                        ?.let { transformedNpCardTypes[teamSlot] = it }
                    return
                } else if (knownIcons.size >= 2) {
                    if (updatedLock.baseIconId == knownIcons.first()) {
                        transformedServants -= teamSlot
                    } else {
                        transformedServants += teamSlot
                    }
                    return
                }
            }
        }

        // checkImage[0] is the form the Servant entered the field in, checkImage[1] the other form once known
        val originalForm = checkImage.first()
        val otherForm = checkImage.getOrNull(1)

        if (otherForm == null) {
            if (originalForm in portraitRegion) return

            checkImage.add(portraitRegion.getPattern("Servant $teamSlot transformed"))
            transformedServants += teamSlot

            initFaceCard(teamSlot, fieldSlot, addAnotherImage = true)
                ?.let { transformedNpCardTypes[teamSlot] = it }
            return
        }

        useSameSnapIn {
            when {
                otherForm in portraitRegion -> transformedServants += teamSlot
                originalForm in portraitRegion -> transformedServants -= teamSlot
            }
        }
    }

    /**
     * Checks if the given [slot] is a Support Servant. Will always return `false` if "Treat Support like own Servant" is enabled.
     */
    private fun isSupport(slot: FieldSlot) = !prefs.treatSupportLikeOwnServant &&
        images[Images.ServantCheckSupport] in locations.battle.servantChangeSupportCheckRegion(slot)

    fun TeamSlot.toFieldSlot(): FieldSlot? = deployed
        .entries
        .firstOrNull { (_, teamSlot) -> teamSlot == this }
        ?.key

    companion object {
        const val SERVANT_EXIST_RECHECK_MIN_LOCK_SCORE = 0.65f
    }
}
