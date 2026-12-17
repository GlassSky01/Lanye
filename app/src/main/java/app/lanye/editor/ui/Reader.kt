package app.lanye.editor.ui

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.*
import android.view.*
import android.widget.*
import app.lanye.editor.core.*
import app.lanye.editor.data.ReadingPoint
import kotlin.math.min

class Reader(
    private val screen: DocumentScreen, val reading: Reading,
    download: () -> PictureDownload = { PictureDownload() },
    private val follow: (String) -> Unit
) : ScrollView(screen.a) {
    private val a get() = screen.a
    private val body = a.column()
    private var notice: TextView? = null
    private val pictures = DocumentImages(screen, this, follow, download)
    private val illustrated = reading.blocks.any { it.image != null }
    private var initialPoint: ReadingPoint? = null
    private var initialY = 0
    private val anchors = mutableMapOf<String, View>()
    private val titles = mutableListOf<Pair<String, View>>()
    private val size get() = a.library.fontSize
    private val space get() = a.library.spacing

    init {
        isFillViewport = true
        clipToPadding = false
        body.pad(22, 12, 22, 70)
        addView(body, LayoutParams(fill, wrap))
        if (reading.note.isNotBlank()) {
            notice = body.put(a.label(reading.note, 14, Paper.muted, lines = 0).apply {
                background = a.shape(Paper.shade, 5); pad(12, 10)
            }, fill, top = 8, bottom = 8)
        }
        if (reading.blocks.isEmpty()) body.put(a.label("暂无可显示的内容", 16, Paper.muted), top = 24)
        reading.blocks.forEachIndexed { index, b ->
            val item = when (b.style) {
                "rule" -> View(a).apply { setBackgroundColor(Paper.line) }
                "image" -> pictures.add(requireNotNull(b.image))
                "table" -> table(b.table)
                "code" -> code(b.text)
                else -> paragraph(b)
            }
            body.put(item, fill, if (b.style == "rule") 1 else wrap, top = when {
                index == 0 -> 10
                b.level > 0 -> 26
                b.style == "list" -> 10
                else -> 16
            })
            if (b.level in 1..2) body.put(View(a).apply { setBackgroundColor(Paper.line) }, fill, 1, top = 9)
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

    fun showNotice(show: Boolean) {
        notice?.visibility = if (show) VISIBLE else GONE
    }

    fun point(): ReadingPoint? {
        if (!illustrated || scrollY <= 0) return null
        val index = (0 until body.childCount).firstOrNull { body.getChildAt(it).bottom > scrollY } ?: return null
        val view = body.getChildAt(index)
        return ReadingPoint(index, scrollY - view.top, view.height)
    }

    fun restore(y: Int, point: ReadingPoint?) {
        initialY = maxOf(0, y)
        if (point == null || !illustrated || point.index !in 0 until body.childCount) return
        initialPoint = point
        // Reserve space for the visible picture until decoding finishes. Other pictures can
        // stay small without shifting the saved location to a different paragraph.
        pictures.reserve(body.getChildAt(point.index), point.height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // Keep the first visible block still when asynchronous pictures above it change height.
        val offset = scrollY
        val first = if (offset > 0) (0 until body.childCount).firstOrNull { body.getChildAt(it).bottom > offset }
            ?.let { body.getChildAt(it) } else null
        val top = first?.top ?: 0
        super.onLayout(changed, l, t, r, b)
        val point = initialPoint
        when {
            point != null -> {
                val view = body.getChildAt(point.index)
                scrollTo(0, (view.top + point.offset.coerceAtMost(view.height)).coerceAtLeast(0))
            }
            initialY > 0 -> scrollTo(0, initialY)
            first != null && top != first.top -> scrollTo(0, offset + first.top - top)
        }
        initialY = 0
        initialPoint = null
        pictures.schedule()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        pictures.schedule()
    }

    override fun onDetachedFromWindow() {
        pictures.release()
        super.onDetachedFromWindow()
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
        val fontSize = size + when (block.level) { 1 -> 12; 2 -> 6; 3 -> 3; else -> 0 }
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
                    apply(ForegroundColorSpan(Paper.text))
                    apply(BackgroundColorSpan(Paper.shade))
                }
                "a" -> apply(object : ClickableSpan() {
                    override fun updateDrawState(ds: TextPaint) { ds.color = Paper.link; ds.isUnderlineText = true }
                    override fun onClick(widget: View) {
                        screen.claimTouch()
                        follow(m.link)
                    }
                })
            }
        }
        val color = when {
            heading -> Paper.title
            block.style == "quote" -> Paper.muted
            else -> Paper.text
        }
        val value = a.label("", fontSize, color, heading, 0)
        if (block.style == "plain" && (screen.doc.kind == Kind.CODE || screen.doc.kind == Kind.JSON)) {
            value.typeface = Typeface.MONOSPACE
            value.textSize = maxOf(12, size - 1).toFloat()
        }
        value.breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
        value.hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        value.setTextIsSelectable(true)
        value.text = text
        value.setLineSpacing(a.dp((if (heading) 4 else space).toFloat()), 1f)
        value.setLinkTextColor(Paper.link)
        value.highlightColor = Paper.selection
        if (block.marks.any { it.type == "a" }) value.movementMethod = LinkMovementMethod.getInstance()
        if (block.style == "quote") {
            return a.row().apply {
                put(View(a).apply { setBackgroundColor(Paper.quote) }, 4, fill)
                put(value, 0, wrap, 1f, left = 14, top = 3, bottom = 3)
            }
        }
        return value
    }

    private fun code(code: String): View {
        val value = a.label(code, maxOf(12, size - 2), Paper.text, lines = 0).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            highlightColor = Paper.selection
            setLineSpacing(a.dp(4f), 1f)
            setHorizontallyScrolling(true)
            pad(14)
        }
        return HorizontalScrollView(a).apply {
            background = a.shape(Paper.shade, 5, Paper.line)
            addView(value, LayoutParams(wrap, wrap))
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Keep the TextView click listener in control.
    private fun table(rows: List<List<String>>): View {
        val lines = a.column().apply { setBackgroundColor(Paper.line) }
        val columns = rows.maxOfOrNull { it.size }?.coerceAtMost(80) ?: 0
        val paint = TextPaint().apply { textSize = a.resources.displayMetrics.density * (size - 1) }
        val widths = IntArray(columns) { col ->
            val px = rows.maxOf { row -> paint.measureText(row.getOrNull(col).orEmpty().take(80)) }
            (px / a.resources.displayMetrics.density + 32).toInt().coerceIn(72, 248)
        }
        rows.forEachIndexed { i, row ->
            val line = a.row()
            for (j in 0 until columns) {
                val text = row.getOrNull(j).orEmpty()
                val v = a.label(text, (size - 2).coerceAtLeast(12), if (i == 0) Paper.title else Paper.text,
                    i == 0, lines = 4)
                v.setBackgroundColor(if (i == 0) Paper.shade else if (i % 2 == 1) white else Paper.subtle)
                v.pad(12, 10)
                if (text.isNotBlank()) {
                    v.setOnTouchListener { _, _ -> screen.claimTouch(); false }
                    v.setOnClickListener { a.alert("单元格 " + Delimited.columnName(j) + (i + 1), text) }
                }
                line.put(v, widths[j], fill, right = if (j < columns - 1) 1 else 0)
            }
            lines.put(line, fill, bottom = if (i == rows.lastIndex) 0 else 1)
        }
        return HorizontalScrollView(a).apply {
            lines.pad(1)
            addView(lines)
        }
    }
}
