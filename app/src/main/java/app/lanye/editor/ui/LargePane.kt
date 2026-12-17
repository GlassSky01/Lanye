package app.lanye.editor.ui

import android.graphics.Typeface
import android.view.Gravity
import android.widget.*
import app.lanye.editor.R
import app.lanye.editor.core.*
import app.lanye.editor.data.friendly

class LargePane(s: DocumentScreen, private var page: TextPage) : Pane(s) {
    private val stack = arrayListOf<Long>()
    private val reading = a.label("", 16, Paper.text, lines = 0)
    private var pageStart = PageStart(reading)
    private val scroll = a.scroll(reading)
    private val info = a.label("", 13, secondary, align = Gravity.CENTER)
    private val previous = a.icon(R.drawable.ic_prev, "上一段", blue) {
        stack.lastOrNull()?.let { load(it, false) }
    }
    private val next = a.icon(R.drawable.ic_next, "下一段", blue) {
        page.next?.let { load(it, true) }
    }

    override fun start() {
        header("大文件 · 分段只读", listOf(Action(R.drawable.ic_font, "阅读设置") {
            a.typography { style() }
        }))
        reading.setTextIsSelectable(true)
        reading.simpleWrapping()
        reading.highlightColor = Paper.selection
        reading.pad(22, 18, 22, 36)
        if (doc.kind != Kind.TEXT) reading.typeface = Typeface.MONOSPACE
        put(scroll, fill, 0, 1f)
        divider()
        val controls = a.row()
        controls.put(previous, 52, 52)
        controls.put(info, 0, 52, 1f)
        controls.put(next, 52, 52)
        info.tap { a.toast("大文件只读模式，每次最多载入 128 KB。") }
        put(controls, fill)
        readingArea(scroll)
        style()
        drawPage()
    }

    private fun style() {
        reading.textSize = prefs.fontSize.toFloat()
        reading.setLineSpacing(a.dp(prefs.spacing.toFloat()), 1f)
    }

    override fun readingEdges(head: Int, foot: Int) {
        pageStart.place(head)
    }
    override fun readingChanged(clear: Boolean) { if (clear) pageStart.release(animated = true) }

    private fun drawPage() {
        val size = formatBytes(doc.size)
        detail.text = a.getString(R.string.pair, "分段只读", page.content.format.charset)
        val end = page.next?.let(::formatBytes) ?: "文件末尾"
        info.text = a.getString(R.string.page_bytes, formatBytes(page.start), end, size)
        previous.enabled(stack.isNotEmpty())
        next.enabled(page.next != null)
        reading.text = page.content.text
        scroll.post { scroll.scrollTo(0, 0) }
    }

    private fun load(offset: Long, forward: Boolean, charset: String = page.content.format.charset) {
        previous.enabled(false)
        next.enabled(false)
        val file = doc
        s.work({ files.input(file).use { TextPages.read(it, offset, charset) } }, {
            previous.enabled(stack.isNotEmpty())
            next.enabled(page.next != null)
            a.alert("无法读取", it.friendly())
        }) {
            if (offset == 0L) stack.clear()
            else if (forward) stack.add(page.start)
            else if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
            page = it
            pageStart = PageStart(reading)
            drawPage()
        }
    }

    override fun menu() {
        a.sheet(doc.name, listOf(
            Action(R.drawable.ic_text, "更换编码并回到开头") { AlertDialogHelper.chooseEncoding(a) { load(0, false, it) } },
            Action(R.drawable.ic_up, "回到文件开头") { load(0, false) }
        ) + commonActions())
    }
}
