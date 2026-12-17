package app.lanye.editor.core

import java.util.ArrayDeque

/** Undo deltas are bounded by characters as well as count, and never retain Android Views. */
class History {
    data class Delta(val start: Int, val old: String, val new: String, val time: Long) {
        val cost get() = old.length + new.length
    }
    private val done = ArrayDeque<Delta>()
    private val undone = ArrayDeque<Delta>()
    private var cost = 0
    private var boundary = true
    val canUndo get() = done.isNotEmpty()
    val canRedo get() = undone.isNotEmpty()

    fun separate() { boundary = true }
    fun clear() { done.clear(); undone.clear(); cost = 0; boundary = true }

    fun record(start: Int, old: String, new: String, time: Long) {
        if (old == new) return
        val previous = done.peekLast()
        val merge = previous != null && !boundary && time - previous.time in 0..650 &&
            old.isEmpty() && previous.old.isEmpty() && previous.new.length < 256 &&
            previous.start + previous.new.length == start && '\n' !in previous.new && new.length <= 2 && '\n' !in new
        val delta = if (merge) {
            val last = done.removeLast()
            cost -= last.cost
            Delta(last.start, "", last.new + new, time)
        } else Delta(start, old, new, time)
        boundary = false
        undone.clear()
        cost += delta.cost
        done.addLast(delta)
        while (done.size > 150 || (cost > 2_000_000 && done.size > 1)) cost -= done.removeFirst().cost
    }

    fun undo(): Delta? {
        val d = done.pollLast() ?: return null
        boundary = true
        cost -= d.cost
        undone.addLast(d)
        return Delta(d.start, d.new, d.old, d.time)
    }

    fun redo(): Delta? {
        val d = undone.pollLast() ?: return null
        boundary = true
        cost += d.cost
        done.addLast(d)
        return d
    }
}
