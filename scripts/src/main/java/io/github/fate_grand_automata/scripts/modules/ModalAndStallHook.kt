package io.github.fate_grand_automata.scripts.modules

/**
 * Enumerated host-driven recovery directives returned by [ModalAndStallHook.onPollTick].
 * Never carries raw pixel coordinates; all screen interactions remain semantic FGA primitives
 * or host-verified modal button indices.
 */
enum class ModalStallAction {
    Continue,
    PauseForArbitration,
    RetrySupport,
    WithdrawBattle,
}

/**
 * Result of a lightweight host-side screen/modal probe during party confirmation, battle-load
 * transitions, or unrecognized-screen recovery (Issues #8, #9, #11, #25).
 */
enum class BattleFlowProbeResult {
    /** Frame not recognized as party confirmation or a known auto-dismissible modal (or OCR unavailable). */
    None,

    /** Clear Party Confirmation screen (normal or restricted 「受限」), ready for party/start-quest. */
    PartyConfirmClear,

    /** Blocking notice modal on Party Confirmation (e.g. 「编制限制」) was detected and auto-dismissed. */
    DismissedPartyModal,

    /** Blocking notice modal on Party Confirmation was detected, but could not be clicked automatically. */
    PartyModalStillBlocking,

    /** Missing-support server error modal (e.g. 「该支援角色不存在。」) was detected and auto-dismissed (「退出」). */
    DismissedMissingSupportModal,

    /** Post-battle settlement / bond result screen detected via OCR fallback (RC-09). */
    ResultScreenDetected,
}

/**
 * Passive watchdog & enum-recovery hook invoked by [io.github.fate_grand_automata.scripts.entrypoints.AutoBattle].
 *
 * - Zero extra screenshots or clicks during normal forward progress.
 * - Tracks last confirmed progress and consecutive idle / repeated-support polls.
 * - Optionally provides multilingual OCR probing for restricted Party Confirmation screens and
 *   known safe single-button blocking/error modals.
 */
interface ModalAndStallHook {
    /** Called whenever `AutoBattle` recognizes a screen and makes forward progress. */
    fun onScreenProgress(screenName: String) {}

    /**
     * Called once per `AutoBattle.pollScreensOnce()` tick after screen matching.
     *
     * @param matchedScreen matched screen identifier, or `null` on an idle/unrecognized frame
     * @param consecutiveIdlePolls consecutive unmatched polls since last matched screen
     * @param millisSinceLastProgress elapsed milliseconds since last confirmed forward progress
     */
    fun onPollTick(
        matchedScreen: String?,
        consecutiveIdlePolls: Int,
        millisSinceLastProgress: Long,
    ): ModalStallAction = ModalStallAction.Continue

    /**
     * Inspects the current frame during Party Confirmation or battle-load transitions.
     *
     * @param dismissKnownModals when true, auto-clicks known safe single-button modals
     *   (e.g. 「编制限制」 -> 「关闭」, 「该支援角色不存在。」 -> 「退出」).
     */
    fun probePartyConfirmOrModal(dismissKnownModals: Boolean = true): BattleFlowProbeResult =
        BattleFlowProbeResult.None

    /**
     * Lightweight proactive probe invoked on unrecognized frames in `AutoBattle.pollScreensOnce()`
     * before reaching the long stall-arbitration threshold (e.g. cold-start on restricted
     * 「队伍确认（受限）」, or 「该支援角色不存在。」 / 「编制限制」 modals).
     *
     * Implementations should self-throttle on non-cold-start idle frames so normal short
     * animations incur zero extra OCR overhead.
     */
    fun probeUnrecognizedScreen(
        isColdStart: Boolean,
        consecutiveIdlePolls: Int,
        millisSinceLastProgress: Long,
    ): BattleFlowProbeResult = BattleFlowProbeResult.None

    /**
     * Deferred settlement-only OCR fallback invoked while `isInBattle == true` after normal NP
     * and enemy-death animations have elapsed (RC-09).
     *
     * Implementations should self-throttle and restrict OCR to settlement text ROIs rather than
     * scanning full frames, returning [BattleFlowProbeResult.ResultScreenDetected] or
     * [BattleFlowProbeResult.None].
     */
    fun probeInBattleSettlement(
        consecutiveIdlePolls: Int,
        millisSinceLastProgress: Long,
    ): BattleFlowProbeResult = probeUnrecognizedScreen(
        isColdStart = false,
        consecutiveIdlePolls = consecutiveIdlePolls,
        millisSinceLastProgress = millisSinceLastProgress,
    )

    /**
     * Deferred quest-entry loading probe invoked while `!isInBattle && awaitingBattleEntry`
     * (after selecting Support / starting quest and waiting for Battle Attack to appear).
     *
     * Implementations should defer OCR past normal quest loading and skip dark/pure-black
     * transition frames so normal runs incur zero OCR overhead during loading.
     */
    fun probeBattleEntryLoading(
        consecutiveIdlePolls: Int,
        millisSinceLastProgress: Long,
    ): BattleFlowProbeResult = probeUnrecognizedScreen(
        isColdStart = false,
        consecutiveIdlePolls = consecutiveIdlePolls,
        millisSinceLastProgress = millisSinceLastProgress,
    )

    /**
     * Called when `Withdraw.needsToWithdraw()` triggers while `prefs.withdrawEnabled == false`.
     *
     * Returning `null` preserves legacy immediate `WithdrawDisabled` exit; returning a
     * [ModalStallAction] allows externally managed hosts to arbitrate (`withdraw_battle` or
     * `continue_without_click` / auto-recovery after manual intervention) without exiting.
     */
    fun onWithdrawDisabledPrompt(): ModalStallAction? = null

    /**
     * Returns `true` (and clears the flag) when the preceding [onPollTick] or
     * [onWithdrawDisabledPrompt] exited modal arbitration so `AutoBattle` resets its stall
     * progress clock and idle poll counters.
     */
    fun consumeArbitrationResolved(): Boolean = false

    /**
     * Returns `true` (and clears the flag) when the immediately preceding proactive probe
     * (`probeInBattleSettlement` / `probeBattleEntryLoading` / `probeUnrecognizedScreen`)
     * short-circuited on a dark/pure-black transition frame without invoking OCR, so
     * `AutoBattle` does not consume its repeat-probe cooldown.
     */
    fun consumeLastProbeSkippedDarkFrame(): Boolean = false
}
