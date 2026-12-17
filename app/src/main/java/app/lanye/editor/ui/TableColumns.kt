package app.lanye.editor.ui

import android.text.Layout
import android.widget.LinearLayout
import android.widget.TextView
import app.lanye.editor.core.TableWidths
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Inspect the actual font, padding and bold header. Width changes reuse the same cells and listeners. */
class TableColumns(private val body: LinearLayout, columns: Int, private val numbered: Boolean = false) {
    private val context = body.context
    private val preferred = IntArray(columns) { context.dp(48) }
    private val minimum = preferred.copyOf()
    private val gap = context.dp(1)
    private val first = if (numbered) 1 else 0
    private var rowNumberWidth = if (numbered) context.dp(42) else 0
    private var previous = -1

    init {
        for (r in 0 until body.childCount) {
            val row = body.getChildAt(r) as LinearLayout
            for (j in 0 until row.childCount) {
                val cell = row.getChildAt(j) as? TextView ?: continue
                val width = Layout.getDesiredWidth(cell.text.take(512), cell.paint)
                val padding = cell.paddingLeft + cell.paddingRight + context.dp(2)
                val natural = ceil(width).toInt() + padding
                if (j < first) {
                    rowNumberWidth = maxOf(rowNumberWidth, natural)
                    continue
                }
                val col = j - first
                preferred[col] = maxOf(preferred[col], natural)
                // Roughly 4½ CJK characters or 8 Latin letters before wrapping a long value.
                val readable = padding + (cell.textSize * 4.5f).roundToInt()
                minimum[col] = maxOf(minimum[col], minOf(natural, readable))
            }
        }
    }

    fun fit(width: Int) {
        if (width <= 0 || width == previous) return
        previous = width
        val fixed = body.paddingLeft + body.paddingRight + rowNumberWidth + gap * (preferred.size + first - 1)
        val widths = TableWidths.allocate(width - fixed, minimum, preferred, context.dp(256))
        for (r in 0 until body.childCount) {
            val row = body.getChildAt(r) as LinearLayout
            for (j in 0 until row.childCount) {
                val cell = row.getChildAt(j)
                if (cell !is TextView) continue
                cell.layoutParams.width = if (j < first) rowNumberWidth else widths[j - first]
            }
        }
        // HorizontalScrollView measures its child with an unspecified width even after rotation.
        // Invalidate the rows' cached measurements when only the viewport width has changed.
        for (r in 0 until body.childCount) body.getChildAt(r).forceLayout()
        body.forceLayout()
    }
}
