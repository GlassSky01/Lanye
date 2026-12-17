package app.lanye.editor.ui

import app.lanye.editor.R
import app.lanye.editor.core.*
import app.lanye.editor.data.friendly

class OfficePane(s: DocumentScreen) : Pane(s) {
    private var reader: Reader? = null
    override fun start() {
        header(doc.kind.title + "  ·  只读", listOf(
            Action(R.drawable.ic_list, "目录") { reader?.outline() },
            Action(R.drawable.ic_font, "阅读设置") { a.typography { reader?.reading?.let { render(it) } } }
        ))
        put(a.loading("正在提取正文"), fill, 0, 1f)
        val file = doc
        s.work({
            val reading = files.archive(file, Office::read)
            // The parsed book is reused when typography changes, including the highlight switch.
            reading.highlighted(file.kind, file.name.ext())
        }, { failure(it.friendly()) }) { render(it) }
    }

    private fun render(reading: Reading) {
        val pos = reader?.scrollY ?: where.pos
        val point = reader?.point() ?: where.point.takeIf { reader == null }
        resetArea()
        while (childCount > 2) removeViewAt(2)
        val display = Reader(s, reading) { link ->
            a.follow(doc, link) { anchor ->
                if (reader?.jump(anchor) != true) a.toast("未找到目标位置")
            }
        }
        reader = display
        display.showTools(!clearReading)
        if (where.anchor.isEmpty()) display.restore(pos, point)
        put(display, fill, 0, 1f)
        readingArea(display)
        display.post {
            if (where.anchor.isNotEmpty()) {
                display.jump(where.anchor)
                where.anchor = ""
            }
        }
    }

    override fun readingChanged(clear: Boolean) { reader?.showTools(!clear) }
    override fun readingEdges(head: Int, foot: Int) { reader?.edges(head, foot) }
    override fun checkpoint() { reader?.let { where.pos = it.scrollY; where.point = it.point() } }
}
