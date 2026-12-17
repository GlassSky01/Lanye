package app.lanye.editor.ui

import android.text.InputFilter
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import app.lanye.editor.MainActivity
import app.lanye.editor.R
import app.lanye.editor.core.TextCodec

class SearchBar(private val a: MainActivity, private val edit: SourceEdit, private val close: () -> Unit) : LinearLayout(a) {
    private val query = a.input("查找")
    private val target = a.input("替换为")
    private val count = a.label("", 12, secondary, align = Gravity.CENTER)
    private val toggle = a.label("Aa", 15, secondary, true, align = Gravity.CENTER)
    private val replace = a.row()
    private var sensitive = false
    private var current = -1
    private val positions = ArrayList<Int>()
    private var truncated = false
    private val refresh = Runnable { update() }
    private val highlight = BackgroundColorSpan(0xFFFFD77C.toInt())
    private val secondaryHits = ArrayList<BackgroundColorSpan>()
    private var activePosition = -1

    init {
        orientation = VERTICAL
        pad(6, 4)
        setBackgroundColor(pale)
        val search = a.row()
        query.apply {
            filters = arrayOf(InputFilter.LengthFilter(512))
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            changed { removeCallbacks(refresh); postDelayed(refresh, 160) }
            setOnEditorActionListener { _, _, _ -> step(1); true }
            background = a.shape(white, 10, rule)
        }
        search.put(query, 0, 48, 1f)
        search.put(count, 56, 44)
        search.put(a.icon(R.drawable.ic_up, "上一处", blue) { step(-1) }, 42, 46)
        search.put(a.icon(R.drawable.ic_down, "下一处", blue) { step(1) }, 42, 46)
        search.put(a.icon(R.drawable.ic_search_replace, "展开或收起替换", blue) {
            replace.visibility = if (replace.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }, 42, 46)
        search.put(a.icon(R.drawable.ic_close, "关闭查找") { close() }, 42, 46)
        put(search, fill)
        toggle.contentDescription = "区分大小写"
        toggle.tap {
            sensitive = !sensitive
            toggle.setTextColor(if (sensitive) blue else secondary)
            toggle.background = a.shape(if (sensitive) tint else clear, 10)
            toggle.isSelected = sensitive
            update()
        }
        target.background = a.shape(white, 10, rule)
        target.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        replace.put(target, 0, 48, 1f)
        replace.put(toggle, 46, 46)
        replace.put(a.button("替换") { replaceOne() }.apply { pad(6, 8) }, 60, 46, left = 2)
        replace.put(a.button("全部", true) { replaceAll() }.apply { pad(6, 8) }, 60, 46, left = 6, right = 4)
        put(replace, fill, top = 6)
        replace.visibility = GONE
    }

    fun begin(withReplace: Boolean = false) {
        visibility = VISIBLE
        replace.visibility = if (withReplace) VISIBLE else GONE
        val start = minOf(edit.selectionStart, edit.selectionEnd)
        val end = maxOf(edit.selectionStart, edit.selectionEnd)
        if (start >= 0 && end - start in 1..128) query.setText(edit.text.subSequence(start, end).toString())
        query.selectAll()
        update()
        query.showKeyboard()
    }

    fun sourceChanged() {
        if (visibility == VISIBLE) {
            removeCallbacks(refresh)
            postDelayed(refresh, 90)
        }
    }

    fun dismiss() {
        removeCallbacks(refresh)
        clearHighlights()
        visibility = GONE
    }

    private fun clearHighlights() {
        edit.text.removeSpan(highlight)
        for (span in secondaryHits) edit.text.removeSpan(span)
        secondaryHits.clear()
        activePosition = -1
    }

    private fun update(from: Int = 0) {
        clearHighlights()
        if (visibility != VISIBLE) return
        positions.clear()
        truncated = false
        val term = query.text.toString()
        current = -1
        if (term.isNotEmpty()) {
            val data = edit.text.toString()
            var position = 0
            while (position <= data.length - term.length) {
                val hit = data.indexOf(term, position, !sensitive)
                if (hit == -1) break
                if (positions.size == 10000) { truncated = true; break }
                positions.add(hit)
                position = hit + term.length
            }
            if (positions.isNotEmpty()) current = positions.indexOfFirst { it >= from }.coerceAtLeast(0)
            for (start in positions.take(250)) {
                val span = BackgroundColorSpan(0xFFFFF1BC.toInt())
                secondaryHits.add(span)
                edit.text.setSpan(span, start, start + term.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        reveal()
    }

    private fun step(amount: Int) {
        if (positions.isEmpty()) return
        current = (current + amount + positions.size) % positions.size
        reveal()
    }

    private fun reveal() {
        count.text = when {
            query.text.isEmpty() -> ""
            current < 0 -> "未找到"
            truncated -> (current + 1).toString() + "/1万+"
            else -> (current + 1).toString() + "/" + positions.size
        }
        val start = positions.getOrNull(current) ?: return
        val end = start + query.length()
        if (end > edit.length() || query.length() == 0) { removeCallbacks(refresh); post(refresh); return }
        if (activePosition != start) {
            edit.text.removeSpan(highlight)
            edit.text.setSpan(highlight, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            activePosition = start
        }
        edit.reveal(start, end)
    }

    private fun replaceOne() {
        val start = positions.getOrNull(current) ?: return
        val old = query.text.toString()
        val replacement = target.text.toString()
        if (!edit.text.toString().regionMatches(start, old, 0, old.length, !sensitive)) {
            update()
            return
        }
        edit.text.replace(start, start + old.length, replacement)
        removeCallbacks(refresh)
        update(start + replacement.length)
    }

    private fun replaceAll() {
        update()
        val size = positions.size
        if (size == 0) return
        if (truncated) { a.toast("匹配超过一万处，请缩小查找范围。"); return }
        val old = query.text.toString()
        val value = target.text.toString()
        if (edit.length().toLong() + (value.length - old.length).toLong() * size > TextCodec.EDIT_BYTES) {
            a.toast("替换后文件过大。"); return
        }
        a.confirm("替换全部？", "将修改 $size 处匹配内容，完成后可撤销。", "替换") {
            val changed = edit.text.toString().replace(old, value, ignoreCase = !sensitive)
            edit.text.replace(0, edit.length(), changed)
            removeCallbacks(refresh)
            update()
            a.toast("已替换 $size 处")
        }
    }
}
