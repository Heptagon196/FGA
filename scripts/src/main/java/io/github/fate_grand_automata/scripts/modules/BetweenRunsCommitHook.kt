package io.github.fate_grand_automata.scripts.modules

import io.github.fate_grand_automata.scripts.models.BattleRunPlan

/**
 * Optional host hook invoked by [io.github.fate_grand_automata.scripts.entrypoints.AutoBattle]
 * strictly at a confirmed between-run boundary (after completing a battle, accounting runs/drops,
 * and passing stop/limit/withdraw checks; before clicking quest/repeat/refill/support).
 */
interface BetweenRunsCommitHook {
    /**
     * Invoked at the between-run boundary strictly BEFORE [Battle.resetState] checks
     * `shouldLimitRuns` / `limitRuns`, allowing live batch quota adjustments (e.g. extending
     * `limitRuns` from 50 -> 150 while run 50 finishes) to take effect before `LimitRuns` throws.
     */
    fun onBeforeRunLimitCheck(completedRuns: Int, isRepeat: Boolean) {}

    /**
     * Signals `NEXT_RUN_READY` for a confirmed next run.
     *
     * @param boundarySeq monotonically increasing 1-based boundary sequence within this task
     * @param completedRuns number of completed runs so far (`>= 1`)
     * @param isRepeat `true` when continuing via `repeatQuest()`, `false` when re-entering via `menu()`
     * @return an immutable [BattleRunPlan] to commit atomically, or `null` to keep the current plan
     */
    fun onNextRunReady(boundarySeq: Long, completedRuns: Int, isRepeat: Boolean): BattleRunPlan?

    /**
     * Signals `NEXT_RUN_COMMITTED` immediately after [BattleRunPlanHolder.swapOnScriptThread]
     * succeeds on the script thread.
     */
    fun onNextRunCommitted(boundarySeq: Long, revision: Long) {}
}
