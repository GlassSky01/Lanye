package app.lanye.editor.ui

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.*
import android.view.*
import android.widget.*
import app.lanye.editor.MainActivity
import app.lanye.editor.core.*
import kotlin.math.min

class Reader(private val a: MainActivity, val reading: Reading, private val follow: (String) -> Unit) : ScrollView(a) {
    private val body = a.column()
    private val anchors = mutableMapOf<String, View>()
    private val titles = mutableListOf<Pair<String, View>>()
    private val size get() = a.library.fontSize
    private val space get() = a.library.spacing

    init {
        isFillViewport = true
        clipToPadding = false
        body.pad(21, 8, 21, 70)
        addView(body, LayoutParams(fill, wrap))
        if (reading.note.isNotBlank()) {
            body.put(a.label(reading.note, 14, deep, lines = 0).apply {
                background = a.shape(tint, 12); pad(14, 12)
            }, fill, top = 8, bottom = 8)
        }
        if (reading.blocks.isEmpty()) body.put(a.label("暂无可显示的内容", 16, secondary), top = 24)
        reading.blocks.forEachIndexed { index, b ->
            val item = when (b.style) {
                "rule" -> View(a).apply { setBackgroundColor(rule) }
                "table" -> table(b.table)
                "code" -> code(b.text)
                else -> paragraph(b)
            }
            body.put(item, fill, if (b.style == "rule") 1 else wrap, top = when {
                index == 0 -> 10
                b.level > 0 -> 24
                b.style == "list" -> 9
                else -> 14
            })
            if (b.level > 0) {
                val label = "    ".repeat(min(b.level - 1, 3)) + b.text
                titles.add(label to item)
                val key = Links.slug(b.text)
                var unique = key
                var num = 1
                while (unique in anchors) unique = key + "-" + num++
                anchors[unique] = item
            }
            if (b.id.isNotBlank()) anchors[b.id] = item
        }
    }

    fun outline() {
        if (titles.isEmpty()) { a.toast("当前文档没有标题"); return }
        android.app.AlertDialog.Builder(a).setTitle("文档目录")
            .setItems(titles.map { it.first.take(120) }.toTypedArray()) { _, i -> go(titles[i].second) }
            .setNegativeButton("取消", null).show()
    }

    fun jump(raw: String): Boolean {
        if (raw.isEmpty() || raw.equals("top", true)) { smoothScrollTo(0, 0); return true }
        val view = anchors[raw] ?: anchors[Links.slug(raw)] ?: return false
        go(view)
        return true
    }

    private fun go(view: View) { post { smoothScrollTo(0, maxOf(0, view.top - a.dp(16))) } }

    private fun paragraph(block: Block): View {
        val heading = block.level > 0
        val fontSize = size + when (block.level) { 1 -> 10; 2 -> 5; 3 -> 3; else -> 0 }
        val text = SpannableString(block.text)
        for (m in block.marks) {
            val end = m.end.coerceAtMost(text.length)
            if (m.start >= end) continue
            fun apply(span: Any) = text.setSpan(span, m.start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            when (m.type) {
                "b", "strong" -> apply(StyleSpan(Typeface.BOLD))
                "i", "em" -> apply(StyleSpan(Typeface.ITALIC))
                "s", "del" -> apply(StrikethroughSpan())
                "u" -> apply(UnderlineSpan())
                "mark" -> apply(BackgroundColorSpan(0xFFFFECA6.toInt()))
                "code", "kbd" -> {
                    apply(TypefaceSpan("monospace"))
                    apply(ForegroundColorSpan(deep))
                    apply(BackgroundColorSpan(tint))
                }
                "a" -> apply(object : ClickableSpan() {
                    override fun updateDrawState(ds: TextPaint) { ds.color = blue; ds.isUnderlineText = true }
                    override fun onClick(widget: View) = follow(m.link)
                })
            }
        }
        val value = a.label("", fontSize, if (block.style == "quote") deep else ink, heading, 0)
        value.setTextIsSelectable(true)
        value.text = text
        value.setLineSpacing(a.dp((if (heading) 4 else space).toFloat()), 1f)
        value.setLinkTextColor(blue)
        value.highlightColor = 0x483887FF
        if (block.marks.any { it.type == "a" }) value.movementMethod = LinkMovementMethod.getInstance()
        if (block.style == "quote") {
            value.background = a.shape(tint, 12)
            value.pad(14, 13)
        }
        return value
    }

    private fun code(code: String): View {
        val value = a.label(code, maxOf(12, size - 2), ink, lines = 0).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setLineSpacing(a.dp(4f), 1f)
            setHorizontallyScrolling(true)
            pad(14)
        }
        return HorizontalScrollView(a).apply {
            background = a.shape(pale, 12, rule)
            addView(value, LayoutParams(wrap, wrap))
        }
    }

    private fun table(rows: List<List<String>>): View {
        val lines = a.column()
        val columns = rows.maxOfOrNull { it.size }?.coerceAtMost(80) ?: 0
        val paint = TextPaint().apply { textSize = a.resources.displayMetrics.density * (size - 1) }
        val widths = IntArray(columns) { col ->
            val px = rows.maxOf { row -> paint.measureText(row.getOrNull(col).orEmpty().take(80)) }
            (px / a.resources.displayMetrics.density + 32).toInt().coerceIn(72, 248)
        }
        rows.forEachIndexed { i, row ->
            val line = a.row().apply { setBackgroundColor(if (i == 0) tint else if (i % 2 == 1) white else pale) }
            for (j in 0 until columns) {
                val text = row.getOrNull(j).orEmpty()
                val v = a.label(text, (size - 2).coerceAtLeast(12), if (i == 0) deep else ink,
                    i == 0, lines = 4)
                v.pad(12, 10)
                if (text.isNotBlank()) v.setOnClickListener { a.alert("单元格 " + Delimited.columnName(j) + (i + 1), text) }
                line.put(v, widths[j])
            }
            lines.put(line, fill)
        }
        return HorizontalScrollView(a).apply {
            background = a.shape(white, 10, rule)
            pad(1)
            addView(lines)
        }
    }
}
