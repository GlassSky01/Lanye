package app.lanye.editor.ui

import android.graphics.Typeface
import android.view.Gravity
import android.view.inputmethod.BaseInputConnection
import android.widget.HorizontalScrollView
import app.lanye.editor.MainActivity
import app.lanye.editor.core.History
import app.lanye.editor.core.Kind

/** Touch helpers only act on explicit taps. IME composition is not rewritten as the user types. */
class QuickKeys(
    private val a: MainActivity, private val editor: SourceEdit, private val history: History
) : HorizontalScrollView(a) {
    private val keys = a.row()
    private var mode: Kind? = null
    private val start get() = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
    private val end get() = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(start)

    init {
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(pale)
        addView(keys)
    }

    fun bind(kind: Kind) {
        if (mode == kind) return
        mode = kind
        keys.removeAllViews()
        keys.pad(4, 0)
        fun key(name: String, hint: String = name, press: () -> Unit) {
            val button = a.label(name, 15, deep, true, align = Gravity.CENTER)
            button.contentDescription = hint
            button.tooltipText = hint
            button.tap(radius = 8) {
                history.separate()
                BaseInputConnection.removeComposingSpans(editor.text)
                press()
                history.separate()
            }
            keys.put(button, if (name.length > 2) 60 else 48, 44)
        }
        fun pair(left: String, right: String, title: String = left + right) {
            key(title, "插入 $title") { surround(left, right) }
        }
        fun char(text: String) { key(text, "插入 $text") { surround(text, "", false) } }

        when (kind) {
            Kind.MARKDOWN -> {
                key("标题") { surround("## ", "") }
                key("加粗") { surround("**", "**") }
                key("斜体") { surround("*", "*") }
                key("链接") {
                    val at = start
                    val label = editor.text.subSequence(start, end).toString()
                    editor.text.replace(start, end, "[$label]()")
                    editor.setSelection(if (label.isEmpty()) at + 1 else at + label.length + 3)
                }
                key("列表") { surround("- ", "") }
                key("引用") { surround("> ", "") }
                key("代码") { surround("\u0060", "\u0060") }
                key("代码块") { surround("\u0060\u0060\u0060\n", "\n\u0060\u0060\u0060") }
                char("|")
            }
            Kind.JSON -> {
                key("缩进") { indent(false) }
                pair("\"", "\"")
                char(":")
                char(",")
                pair("{", "}")
                pair("[", "]")
                key("退格", "减少缩进") { indent(true) }
                char("true")
                char("false")
                char("null")
            }
            Kind.TABLE -> {
                char(",")
                pair("\"", "\"")
                key("Tab") { surround("\t", "", false) }
                char(";")
                char("|")
            }
            else -> {
                key("缩进") { indent(false) }
                key("减缩进") { indent(true) }
                if (kind == Kind.HTML) pair("<", ">")
                pair("(", ")")
                pair("{", "}")
                pair("[", "]")
                pair("\"", "\"")
                pair("'", "'")
                for (c in listOf(":", ";", "=", "/", "_", "<", ">", "#", "@", "\\", "|", "&")) char(c)
            }
        }
        scrollTo(0, 0)
    }

    private fun surround(before: String, after: String, keep: Boolean = true) {
        val pos = start
        val text = if (keep) editor.text.subSequence(pos, end).toString() else ""
        editor.text.replace(pos, end, before + text + after)
        editor.setSelection(pos + before.length + text.length)
    }

    private fun indent(remove: Boolean) {
        val value = editor.text
        if (!remove && start == end) { surround("  ", "", false); return }
        val pos = start
        val last = end
        val first = editor.lines.offset(editor.lines.number(pos))
        if (remove && pos == last) {
            val n = when {
                value.getOrNull(first) == '\t' -> 1
                value.getOrNull(first) != ' ' -> 0
                value.getOrNull(first + 1) == ' ' -> 2
                else -> 1
            }
            if (n > 0) {
                value.delete(first, first + n)
                editor.setSelection(maxOf(first, pos - n))
            }
            return
        }
        val until = if (last > first && value.getOrNull(last - 1) == '\n') last - 1 else last
        val part = value.subSequence(first, until).toString()
        val replacement = part.lineSequence().joinToString("\n") {
            if (remove) when {
                it.startsWith("  ") -> it.drop(2)
                it.startsWith(' ') || it.startsWith('\t') -> it.drop(1)
                else -> it
            } else "  $it"
        }
        value.replace(first, until, replacement)
        editor.setSelection(first, first + replacement.length)
    }
}
