package app.lanye.editor.ui

import android.graphics.Canvas
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.*
import android.view.*
import android.widget.*
import app.lanye.editor.R
import app.lanye.editor.core.*
import app.lanye.editor.data.ReadingPoint
import kotlin.math.min

internal class DocumentLink(private val screen: DocumentScreen, private val href: String,
                            private val follow: (String) -> Unit) : ClickableSpan() {
    override fun updateDrawState(ds: TextPaint) {
        ds.color = Paper.link
        ds.isUnderlineText = true
    }

    override fun onClick(widget: View) {
        screen.claimTouch()
        follow(href)
    }
}

class Reader(
    private val screen: DocumentScreen, val reading: Reading,
    download: () -> PictureDownload = { PictureDownload() },
    private val follow: (String) -> Unit
) : ScrollView(screen.a) {
    private val a get() = screen.a
    private val body = a.column()
    private val syntax = a.library.syntax
    private val tables = mutableListOf<ScrollWindow>()
    private val copyButtons = mutableListOf<View>()
    private val pictures = DocumentImages(screen, this, follow, download)
    private val illustrated = reading.blocks.any { it.image != null }
    private var initialPoint: ReadingPoint? = null
    private var initialY = 0
    private var plainText: TextView? = null
    private var pendingLine: Int? = null
    private val lineMarker = BackgroundColorSpan(Paper.line)
    private val anchors = mutableMapOf<String, View>()
    private val titles = mutableListOf<Pair<String, View>>()
    private val size get() = a.library.fontSize
    private val space get() = a.library.spacing
    private var header = 0
    private var footer = 0
    private var tools = true
    private val selection = DocumentSelection(this, screen)
    internal val visibleTop get() = if (tools) header.coerceAtMost(height) else 0
    internal val visibleBottom get() = if (tools) (height - footer).coerceAtLeast(visibleTop) else height

    init {
        isFillViewport = true
        clipToPadding = false
        body.pad(22, READING_GAP_DP)
        addView(body, LayoutParams(fill, wrap))
        if (reading.note.isNotBlank()) {
            body.put(a.label(reading.note, 14, Paper.muted, lines = 0).apply {
                background = a.shape(Paper.shade, 5); pad(12, 10)
            }, fill, top = 8, bottom = 8)
        }
        if (reading.blocks.isEmpty()) body.put(a.label("暂无可显示的内容", 16, Paper.muted), top = 24)
        reading.blocks.forEachIndexed { index, b ->
            val item = when (b.style) {
                "rule" -> View(a).apply { setBackgroundColor(Paper.line) }
                "image" -> pictures.add(requireNotNull(b.image))
                "table" -> table(b)
                "code" -> code(b)
                else -> paragraph(b)
            }
            body.put(item, fill, if (b.style == "rule") 1 else wrap, top = when {
                index == 0 -> 0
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

    fun edges(head: Int, foot: Int) {
        if (header == head && footer == foot) return
        header = head
        footer = foot
        body.pagePadding(head, foot)
    }

    fun showTools(show: Boolean) {
        tools = show
        copyButtons.forEach { it.visibility = if (show) VISIBLE else INVISIBLE }
        pinTracks()
    }

    private fun pinTracks() {
        val edge = scrollY + height - body.top - if (tools) footer else 0
        tables.forEach { it.pinBottom(edge) }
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
        val line = pendingLine
        val source = plainText
        when {
            line != null && source?.layout != null -> {
                val layout = source.layout
                val y = source.top + layout.getLineTop(layout.getLineForOffset(line))
                scrollTo(0, maxOf(0, y - a.dp(16) - if (tools) header else 0))
                pendingLine = null
            }
            point != null -> {
                val view = body.getChildAt(point.index)
                scrollTo(0, (view.top + point.offset.coerceAtMost(view.height)).coerceAtLeast(0))
            }
            initialY > 0 -> scrollTo(0, initialY)
            first != null && top != first.top -> scrollTo(0, offset + first.top - top)
        }
        initialY = 0
        initialPoint = null
        selection.layoutChanged()
        pinTracks()
        pictures.schedule()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        selection.handleTouch(ev) || super.dispatchTouchEvent(ev)

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val handled = super.onInterceptTouchEvent(ev)
        if (handled && ev.actionMasked == MotionEvent.ACTION_DOWN) screen.claimTouch()
        return handled
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        selection.draw(canvas)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        pinTracks()
        pictures.schedule()
    }

    override fun onDetachedFromWindow() {
        selection.clear()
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
        if (raw.isEmpty() || raw.equals("top", true)) {
            smoothScrollTo(0, 0)
            return true
        }
        val view = anchors[raw] ?: anchors[Links.slug(raw)] ?: return false
        go(view)
        return true
    }

    /** A source-line link must use the raw text's offsets, including after soft wrapping. */
    fun revealLine(source: CharSequence, offset: Int): Boolean {
        val text = plainText?.text as? Spannable ?: return false
        if (!TextUtils.equals(source, text)) return false
        val end = TextUtils.indexOf(text, '\n', offset).let { if (it < 0) text.length else it }
        text.removeSpan(lineMarker)
        if (end > offset) text.setSpan(lineMarker, offset, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        pendingLine = offset
        requestLayout()
        return true
    }

    private fun go(view: View) { post {
        val y = if (view === body.getChildAt(0)) 0 else view.top - a.dp(16) - if (tools) header else 0
        smoothScrollTo(0, maxOf(0, y))
    } }

    private fun paragraph(block: Block): View {
        val heading = block.level > 0
        val fontSize = size + when (block.level) { 1 -> 12; 2 -> 6; 3 -> 3; else -> 0 }
        val text = SpannableStringBuilder(block.text).apply { if (syntax) applySyntax(block.tokens) }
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
            }
        }
        // Links win over nested inline code and syntax colors.
        addLinks(text, block.marks)
        val color = when {
            heading -> Paper.title
            block.style == "quote" -> Paper.muted
            else -> Paper.text
        }
        val value = a.label("", fontSize, color, heading, 0)
        if (block.style == "plain") plainText = value
        if (block.style == "plain" && (screen.doc.kind == Kind.CODE || screen.doc.kind == Kind.JSON)) {
            value.typeface = Typeface.MONOSPACE
            value.textSize = maxOf(12, size - 1).toFloat()
        }
        value.simpleWrapping()
        value.setTextIsSelectable(true)
        value.text = text
        value.setLineSpacing(a.dp((if (heading) 4 else space).toFloat()), 1f)
        value.setLinkTextColor(Paper.link)
        value.highlightColor = Paper.selection
        if (block.marks.any { it.type == "a" }) value.movementMethod = LinkMovementMethod.getInstance()
        selection.add(value)
        if (block.style == "quote") {
            return a.row().apply {
                put(View(a).apply { setBackgroundColor(Paper.quote) }, 4, fill)
                put(value, 0, wrap, 1f, left = 14, top = 3, bottom = 3)
            }
        }
        return value
    }

    private fun code(block: Block): View {
        val header = a.row().apply {
            put(a.label(block.language.ifEmpty { "代码" }, 13, Paper.muted).apply {
                typeface = Typeface.MONOSPACE
            }, 0, wrap, 1f, left = 14)
            val copy = a.icon(R.drawable.ic_copy, "复制代码", Paper.muted) { a.copyText(block.text) }
            copy.reserveTap(screen)
            copy.pad(14)
            copyButtons.add(copy)
            put(copy, 48, 48)
        }
        val value = a.label("", maxOf(12, size - 2), Paper.text, lines = 0).apply {
            typeface = Typeface.MONOSPACE
            textDirection = TEXT_DIRECTION_LTR
            simpleWrapping()
            setHorizontallyScrolling(false)
            isHorizontalScrollBarEnabled = false
            isVerticalScrollBarEnabled = false
            setTextIsSelectable(true)
            highlightColor = Paper.selection
            setLineSpacing(a.dp(space.coerceIn(3, 8).toFloat()), 1f)
            val display = SpannableStringBuilder(block.text)
            if (syntax) display.applySyntax(block.tokens)
            // Indent only visual continuation lines. Copy and selection keep the original characters.
            val column = paint.measureText(" ")
            var start = 0
            var margins = 0
            while (start < block.text.length && margins < 1000) {
                val newline = block.text.indexOf('\n', start)
                val end = if (newline == -1) block.text.length else newline + 1
                if (end - start > 10) {
                    var indent = 2
                    var pos = start
                    while (pos < end && indent < 6 && block.text[pos] in " \t") {
                        indent += if (block.text[pos++] == '\t') 4 else 1
                    }
                    val inset = minOf((indent * column).toInt(), a.dp(52))
                    display.setSpan(LeadingMarginSpan.Standard(0, inset), start, end, Spanned.SPAN_PARAGRAPH)
                    margins++
                }
                start = end
            }
            text = display
            pad(14, 0, 14, 15)
        }
        selection.add(value)
        return a.column().apply {
            background = a.shape(Paper.shade, 7, Paper.line)
            put(header, fill)
            put(value, fill, wrap)
        }
    }

    private fun addLinks(text: Spannable, marks: List<Mark>) {
        for (m in marks) {
            val end = minOf(m.end, text.length)
            if (m.type == "a" && m.start < end) {
                text.setSpan(DocumentLink(screen, m.link, follow), m.start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun table(block: Block): View {
        val rows = block.table
        val columns = rows.maxOfOrNull { it.size }?.coerceAtMost(80) ?: 0
        if (columns == 0) return View(a)
        val lines = a.column().apply { setBackgroundColor(Paper.line); pad(1) }
        rows.forEachIndexed { i, row ->
            val line = a.row()
            val color = if (i == 0) Paper.shade else if (i % 2 == 1) white else Paper.subtle
            for (j in 0 until minOf(row.size, columns)) {
                val text = row[j]
                val v = a.label(text, (size - 2).coerceAtLeast(12), if (i == 0) Paper.title else Paper.text,
                    i == 0, lines = 0)
                v.simpleWrapping()
                v.setBackgroundColor(color)
                v.pad(10, 10)
                if (text.isNotBlank()) {
                    v.reserveTap(screen)
                    val links = block.tableLinks[i to j]
                    fun details() = a.alert("单元格 " + Delimited.columnName(j) + (i + 1), text)
                    if (links.isNullOrEmpty()) v.setOnClickListener { details() }
                    else {
                        v.text = SpannableStringBuilder(text).apply { addLinks(this, links) }
                        v.setLinkTextColor(Paper.link)
                        v.movementMethod = LinkMovementMethod.getInstance()
                        v.setOnLongClickListener { details(); true }
                    }
                }
                selection.add(v, cell = true, separator = if (j == 0) '\n' else '\t')
                line.put(v, wrap, fill, right = if (j < columns - 1) 1 else 0)
            }
            // Do not inflate a rectangular matrix of empty TextViews for sparse HTML tables.
            if (row.size < columns) line.put(View(a).apply { setBackgroundColor(color) }, 0, fill, 1f)
            lines.put(line, fill, bottom = if (i == rows.lastIndex) 0 else 1)
        }
        val sizing = TableColumns(lines, columns)
        return ScrollWindow(screen, lines).also { it.columns = sizing; tables.add(it) }
    }
}
