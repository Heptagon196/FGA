package io.github.fate_grand_automata.scripts.modules

/**
 * Result of an optional external inventory-full handler (e.g. FGAA auto-archive / auto-burn).
 * Returning [Stop] preserves upstream FGA behavior (throws InventoryFull and stops safely).
 */
sealed interface InventoryFullHookResult {
    data object Stop : InventoryFullHookResult
    data object Handled : InventoryFullHookResult
}

interface InventoryFullHook {
    fun tryHandleInventoryFull(): InventoryFullHookResult = InventoryFullHookResult.Stop
}
