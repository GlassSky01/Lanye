package app.lanye.editor.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.os.Build
import android.text.*
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import app.lanye.editor.core.*
import app.lanye.editor.data.Library

private class Token(color: Int) : ForegroundColorSpan(color)

/** Platform IME, selection, clipboard and accessibility, plus a pinned logical-line gutter. */
@SuppressLint("AppCompatCustomView")
class SourceEdit(context: Context) : EditText(context) {
    private val gutterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.MONOSPACE
    }
    private var gutter = 0
    private var numbers = false
    private var index: LineIndex? = null
    private var revealVersion = 0
    val lines get() = index ?: LineIndex(text).also { index = it }
    var cursorChanged: (() -> Unit)? = null
    var historyMove: ((Boolean) -> Unit)? = null

    init {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        isSaveEnabled = false
        gravity = Gravity.TOP or Gravity.START
        background = null
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = true
        scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        setTextColor(Paper.text)
        setHintTextColor(Paper.muted)
        highlightColor = Paper.selection
        includeFontPadding = true
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        setLineSpacing(context.dp(5f), 1f)
    }

    fun style(prefs: Library, kind: Kind) {
        val code = kind != Kind.TEXT && kind != Kind.MARKDOWN
        val longText = length() > TextCodec.COLOR_CHARS
        typeface = if (code) Typeface.MONOSPACE else Typeface.DEFAULT
        setTextSize(TypedValue.COMPLEX_UNIT_SP, maxOf(12, prefs.fontSize - if (code) 2 else 0).toFloat())
        setLineSpacing(context.dp((if (code) minOf(5, prefs.spacing) else prefs.spacing).toFloat()), 1f)
        numbers = prefs.numbers && kind != Kind.TEXT && !longText
        gutterPaint.textSize = textSize * .76f
        // Bound line breaking cost for minified sources and long embedded data URLs.
        val wide = length() > 16_384 && containsWideLine(text)
        setHorizontallyScrolling(wide || (!prefs.wrap && kind != Kind.TEXT && !longText))
        gutter = if (numbers) context.dp(20) + gutterPaint.measureText("0".repeat(maxOf(2, lines.count.toString().length))).toInt() else 0
        setPadding(gutter + context.dp(if (numbers) 12 else 20), context.dp(16), context.dp(16), context.dp(20))
        scrollTo(0, scrollY)
        invalidate()
    }

    fun resetLines() { index = null; revealVersion++ }

    private fun containsWideLine(value: CharSequence): Boolean {
        var count = 0
        for (i in value.indices) {
            if (value[i] == '\n') count = 0 else if (++count > 16_384) return true
        }
        return false
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        cursorChanged?.invoke()
    }

    override fun onTextContextMenuItem(id: Int): Boolean {
        if (id == android.R.id.undo || id == android.R.id.redo) {
            historyMove?.invoke(id == android.R.id.redo)
            return true
        }
        return super.onTextContextMenuItem(if (id == android.R.id.paste) android.R.id.pasteAsPlainText else id)
    }

    fun colors(tokens: List<Highlight.Span>) {
        val data = text
        beginBatchEdit()
        try {
            data.getSpans(0, data.length, Token::class.java).forEach { data.removeSpan(it) }
            for (t in tokens) {
                val color = when (t.tone) {
                    Highlight.Tone.KEYWORD -> 0xFF7848BC.toInt()
                    Highlight.Tone.NUMBER -> 0xFFB13E19.toInt()
                    Highlight.Tone.STRING -> 0xFF00745B.toInt()
                    Highlight.Tone.COMMENT -> Paper.muted
                    Highlight.Tone.NAME -> 0xFF8A4D26.toInt()
                    Highlight.Tone.MARKUP -> Paper.title
                    Highlight.Tone.TAG -> 0xFFBA3260.toInt()
                }
                if (t.to <= data.length) data.setSpan(Token(color), t.from, t.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } finally { endBatchEdit() }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!numbers || gutter == 0) return
        val l = layout ?: return
        val first = l.getLineForVertical((scrollY - totalPaddingTop).coerceAtLeast(0))
        val last = l.getLineForVertical((scrollY + height - totalPaddingTop).coerceAtLeast(0))
        val lineNumbers = lines
        val current = lineNumbers.number(selectionStart)
        canvas.save()
        canvas.translate(scrollX.toFloat(), 0f)
        gutterPaint.color = Paper.subtle
        canvas.drawRect(0f, scrollY.toFloat(), gutter.toFloat(), (scrollY + height).toFloat(), gutterPaint)
        for (visual in first..last) {
            val off = l.getLineStart(visual)
            if (off != 0 && text.getOrNull(off - 1) != '\n') continue
            val logical = lineNumbers.number(off)
            gutterPaint.color = if (logical == current) Paper.title else Paper.faint
            val y = (l.getLineBaseline(visual) + totalPaddingTop).toFloat()
            canvas.drawText(logical.toString(), gutter - context.dp(8f), y, gutterPaint)
        }
        canvas.restore()
    }

    fun reveal(start: Int, end: Int = start) {
        val from = start.coerceIn(0, length())
        val to = end.coerceIn(from, length())
        val version = ++revealVersion
        setSelection(from, to)
        post {
            // A pending reveal must never use an offset from a previous text revision.
            if (version != revealVersion || !isAttachedToWindow || !isShown || selectionStart != from ||
                selectionEnd != to || to > length()) return@post
            val l = layout ?: return@post
            if (l.lineCount < 1 || l.getLineEnd(l.lineCount - 1) < to) return@post
            val y = l.getLineTop(l.getLineForOffset(from))
            val max = maxOf(0, l.height + paddingBottom + paddingTop - height)
            val bottom = l.getLineBottom(l.getLineForOffset(to))
            val alreadyVisible = y >= scrollY && bottom <= scrollY + height - paddingTop - paddingBottom
            if (!alreadyVisible || max == 0) scrollTo(scrollX, (y - height / 4).coerceIn(0, max))
            if (!isLayoutRequested) bringPointIntoView(to)
        }
    }
}
