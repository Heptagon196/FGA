package io.github.fate_grand_automata.scripts.modules

/**
 * Session-local, post-attack sampling only. The caller still matches the entire screen list
 * at every probe. A duration is bounded by the last miss and the first positive observation.
 */
class BattlePollTiming(
    private val pauseRevision: () -> Long,
    private val executionPath: () -> List<String>?,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Key(
        val revision: Long,
        val stage: Int,
        val turn: Int,
        val frontline: List<String>,
        val attack: String,
        val path: List<String>,
    )

    private class History(val screen: String) {
        val misses = ArrayDeque<Long>()
        var count = 0

        fun slowUntil(): Long {
            if (misses.size < MIN_SAMPLES || (count + 1) % CALIBRATION_EVERY == 0) return 0
            val sorted = misses.sorted()
            val early = if (sorted.size < FULL_PERCENTILE_SAMPLES) {
                sorted.first()
            } else {
                sorted[(sorted.size - 1) / 5]
            }
            if (sorted.last() - sorted.first() > maxOf(1_500L, early / 4)) return 0
            return (early - 500L).coerceAtLeast(0L)
        }
    }

    private class Window(val key: Key, val start: Long, val slowUntil: Long) {
        var lastMiss: Long = 0
    }

    private val histories = linkedMapOf<Key, History>()
    private var active: Window? = null
    private var revisionAtTurnStart = 0L

    fun beginTurn() {
        active = null
        revisionAtTurnStart = pauseRevision()
    }

    fun afterAttack(revision: Long, stage: Int, turn: Int, frontline: List<String>, attack: String): Long {
        active = null
        // Face-only chains have variable enemy responses. Keep their ordinary cadence.
        if (attack.length != 3 || attack.none { it in '4'..'6' } || pauseRevision() != revisionAtTurnStart) return 0
        val path = executionPath() ?: return 0
        val key = Key(revision, stage, turn, frontline.toList(), attack, path.toList())
        val until = histories[key]?.slowUntil() ?: 0L
        active = Window(key, nowMs(), until)
        return until
    }

    fun cancel() {
        active = null
    }

    fun observe(screen: String?) {
        val window = active ?: return
        val elapsed = nowMs() - window.start
        if (pauseRevision() != revisionAtTurnStart || elapsed !in 0L..60_000L) {
            cancel()
            return
        }
        if (screen == null) {
            window.lastMiss = elapsed
            return
        }
        cancel()
        if (screen !in completionScreens) return
        val old = histories[window.key]
        // A faster transition, including a hit at the first probe, invalidates the old forecast.
        if (old?.screen != screen || elapsed <= window.slowUntil || window.lastMiss == 0L) {
            histories.remove(window.key)
        }
        if (window.lastMiss == 0L) return
        val history = histories.getOrPut(window.key) { History(screen) }
        if (histories.size > 64) histories.remove(histories.keys.first())
        if (history.misses.size == 12) history.misses.removeFirst()
        history.misses.addLast(window.lastMiss)
        history.count++
    }

    /** Keep the first probe and the final approach at normal cadence. */
    fun nextWaitMs(normalMs: Long): Long {
        val window = active ?: return normalMs
        if (window.lastMiss == 0L || pauseRevision() != revisionAtTurnStart) return normalMs
        val remaining = window.slowUntil - (nowMs() - window.start)
        return maxOf(normalMs, minOf(MAX_DEAD_WINDOW_WAIT_MS, remaining))
    }

    companion object {
        const val MIN_SAMPLES = 3
        const val FULL_PERCENTILE_SAMPLES = 5
        const val CALIBRATION_EVERY = 16
        const val MAX_DEAD_WINDOW_WAIT_MS = 2_000L
        private val completionScreens = setOf("battle", "between_waves", "bond", "result", "drops", "quest_reward")
    }
}
