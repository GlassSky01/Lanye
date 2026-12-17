package app.lanye.editor.ui

import android.content.Intent
import android.graphics.*
import android.icu.text.BreakIterator
import android.text.Spanned
import android.view.*
import android.widget.TextView
import kotlin.math.abs

/**
 * The document is a mixture of independently laid-out TextViews, images and tables.
 * Give text a single range of offsets, leaving the original views, links and layout intact.
 * Soft wraps have no character of their own. Only actual block / cell boundaries add text.
 */
internal class DocumentSelection(private val page: Reader, private val screen: DocumentScreen) {
    private val a = screen.a
    private class Part(val view: TextView, val start: Int, val separator: Char) {
        val end = start + view.length()
        val bounds = Rect()
    }

    private val parts = ArrayList<Part>()
    private val slop = ViewConfiguration.get(a).scaledTouchSlop
    private val location = IntArray(2)
    private var from = 0
    private var to = 0
    private var anchorStart = 0
    private var anchorEnd = 0
    private var downX = 0f
    private var downY = 0f
    private var pressed = -1
    private var link: DocumentLink? = null
    private var choosing = false
    private var movingHandle = false
    private var dragged = false
    private var movedStart = false
    private var fingerX = 0f
    private var fingerY = 0f
    private var shiftX = 0f
    private var shiftY = 0f
    private var mode: ActionMode? = null
    private val selected get() = from < to
    private val tint = Paint().apply { color = 0x384F8BDE }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Paper.link }
    private val radius = a.dp(7.5f)
    private val knobOffset = a.dp(READING_GAP_DP) - radius
    private val path = Path()
    private val clip = Rect()

    @android.annotation.SuppressLint("ClickableViewAccessibility") // ClickableSpans keep their accessibility actions.
    fun add(view: TextView, cell: Boolean = false, separator: Char = '\n') {
        val part = Part(view, parts.lastOrNull()?.let { it.end + 1 } ?: 0, separator)
        parts.add(part)
        // Crossing a table includes its contents, but a gesture started in a cell is the
        // table's own detail/link/scroll interaction.
        if (!cell) view.setOnTouchListener { _, event -> textTouch(part, event) }
    }

    private val hold = Runnable {
        if (pressed < 0 || !page.isAttachedToWindow || !screen.active) return@Runnable
        val part = partAt(pressed)
        val text = part.view.text
        val offset = (pressed - part.start).coerceIn(0, text.length - 1)
        // A bounded sample avoids allocating an entire large document for one long press.
        val base = maxOf(0, offset - 128)
        val words = BreakIterator.getWordInstance()
        words.setText(text.subSequence(base, minOf(text.length, offset + 129)).toString())
        val index = offset - base
        anchorStart = part.start + base + words.preceding(index + 1).coerceAtLeast(0)
        anchorEnd = part.start + base + words.following(index).coerceAtLeast(index + 1)
        cancelPress()
        capture()
        choosing = true
        movedStart = false
        shiftX = 0f
        shiftY = 0f
        locate()
        select(anchorStart, anchorEnd)
        page.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun capture() {
        screen.captureSelection()
        page.requestDisallowInterceptTouchEvent(true)
    }

    private fun cancelPress() {
        page.removeCallbacks(hold)
        pressed = -1
        link = null
    }

    private fun textTouch(part: Part, e: MotionEvent): Boolean {
        val view = part.view
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPress()
                downX = e.rawX
                downY = e.rawY
                val layout = view.layout ?: return true
                val x = e.x - view.totalPaddingLeft + view.scrollX
                val y = e.y.toInt() - view.totalPaddingTop + view.scrollY
                if (view.length() == 0 || y !in 0 until layout.height) return true
                val line = layout.getLineForVertical(y)
                if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) return true
                val offset = layout.getOffsetForHorizontal(line, x)
                val text = view.text as? Spanned
                link = text?.getSpans(offset, offset, DocumentLink::class.java)?.firstOrNull()
                if (link != null) screen.claimTouch()
                pressed = part.start + offset
                page.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragged || abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop) {
                    if (choosing) {
                        page.getLocationOnScreen(location)
                        drag(e.rawX - location[0], e.rawY - location[1])
                    } else cancelPress()
                }
            }
            MotionEvent.ACTION_UP -> {
                val clicked = link
                cancelPress()
                if (choosing) settle()
                else if (clicked != null && abs(e.rawX - downX) <= slop && abs(e.rawY - downY) <= slop &&
                    e.eventTime - e.downTime < ViewConfiguration.getLongPressTimeout()) clicked.onClick(view)
            }
            else -> {
                cancelPress()
                if (choosing) settle()
            }
        }
        return true
    }

    // Handle drags can start in the margin, outside any TextView.
    fun handleTouch(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && selected) {
            val left = endpoint(from, true)
            val right = endpoint(to, false)
            val x = e.x
            val y = e.y + page.scrollY
            fun distance(p: End) = (p.cx - x) * (p.cx - x) + (p.cy - y) * (p.cy - y)
            val start = distance(left) < distance(right)
            val point = if (start) left else right
            if (distance(point) > a.dp(23f) * a.dp(23f)) {
                clear()
                screen.claimTouch() // One tap dismisses a selection without changing reading mode.
                return false
            }
            hideMenu()
            capture()
            movingHandle = true
            anchorStart = if (start) to else from
            anchorEnd = anchorStart
            shiftX = point.x - x
            shiftY = (point.top + point.bottom) / 2f - y
            return true
        }
        if (!movingHandle) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> drag(e.x + shiftX, e.y + shiftY)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> settle()
        }
        return true
    }

    private fun settle() {
        choosing = false
        movingHandle = false
        page.removeCallbacks(advance)
        page.requestDisallowInterceptTouchEvent(false)
        // Auto-scroll can stop with the last line under an overlay. Keep the dragged
        // handle reachable, including when the finger ends in a gap between blocks.
        if (selected && dragged) {
            val point = endpoint(if (movedStart) from else to, movedStart)
            val above = point.top - page.scrollY - page.visibleTop
            val below = point.bottom + a.dp(READING_GAP_DP) - page.scrollY - page.visibleBottom
            if (above < 0) page.scrollBy(0, above) else if (below > 0) page.scrollBy(0, below)
        }
        dragged = false
        if (selected && page.isAttachedToWindow && mode == null)
            mode = page.startActionMode(actions, ActionMode.TYPE_FLOATING)
    }

    private fun drag(x: Float, y: Float) {
        dragged = true
        fingerX = x
        fingerY = y
        extend()
        page.removeCallbacks(advance)
        page.postOnAnimation(advance)
    }

    private val advance = object : Runnable {
        override fun run() {
            if (!movingHandle && !choosing) return
            val band = a.dp(34)
            val distance = when {
                fingerY < page.visibleTop + band -> fingerY - page.visibleTop - band
                fingerY > page.visibleBottom - band -> fingerY - page.visibleBottom + band
                else -> return
            }
            val before = page.scrollY
            val limit = a.dp(14)
            page.scrollBy(0, (distance / 4).toInt().coerceIn(-limit, limit))
            if (page.scrollY != before) {
                extend()
                page.postOnAnimation(this)
            }
        }
    }

    // Bounds use document coordinates, so a drag or an automatic scroll never has to
    // measure the page again. Only a real layout (e.g. a decoded picture) can move them.
    private fun locate() {
        for (part in parts) {
            val v = part.view
            part.bounds.set(0, 0, v.width, v.height)
            page.offsetDescendantRectToMyCoords(v, part.bounds)
        }
    }

    fun layoutChanged() {
        if (selected) { locate(); mode?.invalidateContentRect() }
    }

    private fun extend() {
        val x = fingerX.toInt()
        val y = fingerY.toInt() + page.scrollY
        var closest = parts.first()
        var best = Int.MAX_VALUE
        for (part in parts) {
            val rect = part.bounds
            val dy = maxOf(0, rect.top - y, y - rect.bottom)
            if (rect.top > y && dy > best) break
            val distance = dy + maxOf(0, rect.left - x, x - rect.right)
            if (distance < best) { best = distance; closest = part }
            if (distance == 0) break
        }
        val v = closest.view
        val hit = v.getOffsetForPosition(fingerX - closest.bounds.left, (y - closest.bounds.top).toFloat())
        if (hit < 0) return
        val target = closest.start + hit
        movedStart = target < anchorStart
        select(minOf(anchorStart, target), maxOf(anchorEnd, target))
    }

    private fun select(start: Int, end: Int) {
        if (start >= end || (start == from && end == to)) return
        from = start
        to = end
        screen.selection = this
        page.invalidate()
        mode?.invalidateContentRect()
    }

    private fun partAt(offset: Int) = parts.first { it.end >= offset }
    private inner class End(val x: Float, val top: Int, val bottom: Int, direction: Int) {
        val cx = x + direction * radius
        val cy = bottom + knobOffset
    }

    private fun endpoint(offset: Int, start: Boolean): End {
        val part = partAt(offset)
        val v = part.view
        val layout = v.layout
        val index = offset - part.start
        val line = layout.getLineForOffset(index)
        val origin = part.bounds.top + v.totalPaddingTop
        val sign = if (v.length() > 0 && layout.isRtlCharAt(index.coerceAtMost(v.length() - 1))) -1 else 1
        return End(part.bounds.left + v.totalPaddingLeft + layout.getPrimaryHorizontal(index),
            origin + layout.getLineTop(line), origin + layout.getLineBottom(line), if (start) -sign else sign)
    }

    fun draw(canvas: Canvas) {
        if (!selected) return
        for (part in parts) {
            if (part.start >= to || part.bounds.top > page.scrollY + page.height) break
            if (part.end <= from || part.bounds.bottom < page.scrollY) continue
            val v = part.view
            val layout = v.layout ?: continue
            if (!v.getLocalVisibleRect(clip)) continue
            val top = v.totalPaddingTop
            val first = layout.getLineForVertical(clip.top - top)
            val last = layout.getLineForVertical(clip.bottom - top)
            val start = maxOf(from - part.start, layout.getLineStart(first))
            val end = minOf(to - part.start, layout.getLineEnd(last))
            if (start >= end) continue
            canvas.save()
            canvas.translate(part.bounds.left.toFloat(), part.bounds.top.toFloat())
            canvas.clipRect(clip)
            canvas.translate(v.totalPaddingLeft.toFloat(), top.toFloat())
            layout.getSelectionPath(start, end, path)
            canvas.drawPath(path, tint)
            canvas.restore()
        }
        fun drawEnd(p: End) {
            val y = p.bottom.toFloat()
            canvas.drawCircle(p.cx, p.cy, radius, handle)
            canvas.drawRect(minOf(p.cx, p.x), p.cy - radius, maxOf(p.cx, p.x), p.cy, handle)
            canvas.drawRect(p.x - a.dp(.7f), p.top.toFloat(), p.x + a.dp(.7f), y, handle)
        }
        drawEnd(endpoint(from, true))
        drawEnd(endpoint(to, false))
    }

    private fun hideMenu() {
        val previous = mode
        mode = null
        previous?.finish()
    }

    fun clear(): Boolean {
        cancelPress()
        page.removeCallbacks(advance)
        if (!selected) return false
        choosing = false
        movingHandle = false
        dragged = false
        page.requestDisallowInterceptTouchEvent(false)
        from = 0
        to = 0
        if (screen.selection === this) screen.selection = null
        hideMenu()
        page.invalidate()
        return true
    }

    fun selectedText(): String = buildString {
        for (part in parts) {
            if (part.start > to) break
            if (part.end <= from) continue
            if (part.start > from) append(part.separator)
            append(part.view.text, maxOf(0, from - part.start), minOf(part.view.length(), to - part.start))
        }
    }

    private fun action(id: Int) {
        if (id == android.R.id.selectAll) {
            select(0, parts.last().end)
            return
        }
        if (to - from > MAX_COPY_CHARS) {
            a.alert("内容太长", "请选择较短的片段，或另存为文件。")
            return
        }
        val value = selectedText()
        if (id == android.R.id.copy) a.copyText(value)
        else {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value)
            runCatching { a.startActivity(Intent.createChooser(send, "分享选中文字")) }
                .onFailure { a.toast("没有可用的分享应用") }
        }
        clear()
    }

    fun shortcut(key: KeyEvent): Boolean {
        when (key.keyCode) {
            KeyEvent.KEYCODE_A -> action(android.R.id.selectAll)
            KeyEvent.KEYCODE_C -> action(android.R.id.copy)
            else -> return false
        }
        return true
    }

    private val actions = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.add(0, android.R.id.copy, 0, "复制")
            menu.add(0, android.R.id.selectAll, 1, "全选")
            menu.add(0, android.R.id.shareText, 2, "分享")
            return true
        }
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            action(item.itemId)
            return true
        }
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
        override fun onDestroyActionMode(mode: ActionMode) {
            if (this@DocumentSelection.mode === mode) {
                this@DocumentSelection.mode = null
                clear()
            }
        }
        override fun onGetContentRect(mode: ActionMode, view: View, out: Rect) {
            val first = endpoint(from, true)
            val last = endpoint(to, false)
            val y = page.scrollY
            val top = (first.top - y).coerceIn(page.visibleTop, page.visibleBottom)
            val bottom = (last.bottom - y + a.dp(18)).coerceIn(top, page.visibleBottom)
            // A full-height range leaves Android nowhere to place the floating menu.
            // In that case anchor it to the line the reader last moved.
            val room = a.dp(60)
            if (top < page.visibleTop + room && bottom > page.visibleBottom - room) {
                if (movedStart) out.set(0, top, page.width, minOf(bottom, top + first.bottom - first.top + a.dp(14)))
                else out.set(0, maxOf(top, bottom - (last.bottom - last.top) - a.dp(14)), page.width, bottom)
            } else out.set(0, top, page.width, bottom)
        }
    }
}
