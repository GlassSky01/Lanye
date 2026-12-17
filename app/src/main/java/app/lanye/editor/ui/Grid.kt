package app.lanye.editor.ui

import android.app.AlertDialog
import android.view.Gravity
import android.widget.*
import app.lanye.editor.MainActivity
import app.lanye.editor.R
import app.lanye.editor.core.Delimited

/** Page rows and columns to bound the number of live Android views even for a wide CSV. */
class Grid(
    private val a: MainActivity, val table: Delimited, var firstRow: Int, var firstCol: Int,
    private val changed: (String, Int, Int) -> Unit,
    private val follow: (String) -> Unit
) : LinearLayout(a) {
    private val rowCount = 36
    private val colCount = 12
    private val body = a.column()
    private val scroller = a.scroll(body).apply { isFillViewport = false }
    private val horizontal = HorizontalScrollView(a)
    private val editableCells = mutableListOf<TextView>()
    fun readOnly(clear: Boolean) {
        getChildAt(0).visibility = if (clear) GONE else VISIBLE
        editableCells.forEach { it.isClickable = !clear; it.isFocusable = !clear }
    }
    private val status = a.label("", 13, deep, true)
    private val previous = a.icon(R.drawable.ic_prev, "上一组行", blue) { firstRow -= rowCount; drawTable() }
    private val next = a.icon(R.drawable.ic_next, "下一组行", blue) { firstRow += rowCount; drawTable() }

    init {
        orientation = VERTICAL
        val head = a.row().apply {
            pad(12, 0, 4, 0)
            setBackgroundColor(pale)
            put(status, 0, 48, 1f)
            status.tap { goToCell() }
            put(previous, 44, 48)
            put(next, 44, 48)
            put(a.icon(R.drawable.ic_add, "插入行或列", blue) { add() }, 48, 48)
        }
        put(head, fill)
        horizontal.addView(scroller, FrameLayout.LayoutParams(wrap, fill))
        put(horizontal, fill, 0, 1f)
        drawTable()
    }

    private fun drawTable() {
        editableCells.clear()
        body.removeAllViews()
        firstRow = firstRow.coerceIn(0, table.rows.lastIndex) / rowCount * rowCount
        firstCol = firstCol.coerceIn(0, table.columns - 1) / colCount * colCount
        val last = minOf(firstRow + rowCount, table.rows.size)
        val endCol = minOf(firstCol + colCount, table.columns)
        previous.enabled(firstRow > 0)
        next.enabled(last < table.rows.size)
        status.text = a.getString(R.string.grid_status, firstRow + 1, last, table.rows.size, table.columns)
        status.contentDescription = status.text.toString() + "，跳转到单元格"
        val width = IntArray(endCol - firstCol) { index ->
            val longest = (firstRow until last).maxOfOrNull {
                table.rows[it].getOrNull(firstCol + index)?.text.orEmpty().take(32).sumOf { ch -> if (ch.code > 255) 15L else 9L }
            } ?: 80L
            (longest.toInt() + 30).coerceIn(92, 202)
        }
        fun cell(value: String, header: Boolean = false, first: Boolean = false, align: Int = Gravity.CENTER_VERTICAL): TextView {
            return a.label(value, if (header) 13 else 15, if (header || first) Paper.title else Paper.text, header || first,
                if (header) 1 else 2, align).apply {
                setBackgroundColor(if (header) Paper.shade else if (first) Paper.subtle else white)
                pad(if (header) 4 else 12, 6)
            }
        }
        val top = a.row()
        top.put(cell("#", true, align = Gravity.CENTER), 44, 38, right = 1)
        for (j in firstCol until endCol) top.put(cell(Delimited.columnName(j), true, align = Gravity.CENTER),
            width[j - firstCol], 38, right = 1)
        body.setBackgroundColor(Paper.line)
        body.put(top, fill, bottom = 1)
        for (i in firstRow until last) {
            val row = a.row()
            row.put(cell((i + 1).toString(), true, align = Gravity.CENTER), 44, 56, right = 1)
            for (j in firstCol until endCol) {
                val value = table.rows[i].getOrNull(j)?.text.orEmpty()
                val view = cell(value.take(300), first = i == 0)
                view.contentDescription = Delimited.columnName(j) + (i + 1) + " " + value.take(100)
                view.tap(if (i == 0) Paper.subtle else white, 0) { edit(i, j) }
                editableCells.add(view)
                view.pad(12, 5)
                row.put(view, width[j - firstCol], 56, right = 1)
            }
            body.put(row, fill, bottom = 1)
        }
        scroller.post { scroller.scrollTo(0, 0); horizontal.scrollTo(0, 0) }
    }

    private fun goToCell() {
        a.prompt("跳转到单元格", "", "例如 B12") { value ->
            val match = Regex("([a-zA-Z]{1,3})([1-9][0-9]{0,6})").matchEntire(value.trim())
            if (match == null) { a.toast("请输入列字母和行号"); return@prompt }
            val r = match.groupValues[2].toInt() - 1
            val c = match.groupValues[1].uppercase().fold(0) { n, ch -> n * 26 + ch.code - 64 } - 1
            if (r !in table.rows.indices || c !in 0 until table.columns) { a.toast("单元格不在此表范围内"); return@prompt }
            firstRow = r
            firstCol = c
            drawTable()
            focus(r, c)
            edit(r, c)
        }
    }

    fun focus(r: Int, c: Int) {
        post {
            val row = body.getChildAt(r - firstRow + 1) as? LinearLayout ?: return@post
            val cell = row.getChildAt(c - firstCol + 1) ?: return@post
            horizontal.scrollTo(maxOf(0, cell.left - a.dp(46)), 0)
            scroller.scrollTo(0, maxOf(0, row.top - a.dp(72)))
        }
    }

    private fun edit(i: Int, j: Int) {
        val value = table.rows[i].getOrNull(j)?.text.orEmpty()
        val field = a.input("输入内容", value, true)
        val title = Delimited.columnName(j) + (i + 1)
        val content = a.column().apply {
            pad(20, 10, 20, 4)
            val header = table.rows[0].getOrNull(j)?.text.orEmpty()
            if (i > 0 && header.isNotEmpty()) put(a.label(header, 14, secondary, lines = 2), fill, bottom = 8)
            put(field, fill)
        }
        val dialog = AlertDialog.Builder(a).setTitle("编辑 " + title).setView(content)
            .setNegativeButton("取消", null)
            .setPositiveButton("应用") { _, _ ->
                if (value != field.text.toString()) changed(table.edit(i, j, field.text.toString()), i, j)
            }
        val link = app.lanye.editor.core.Links.find(value.take(4096), 1).firstOrNull()
        if (link != null) dialog.setNeutralButton("打开链接") { _, _ -> follow(link.href) }
        dialog.show()
        field.showKeyboard()
    }

    fun options() {
        a.sheet("表格", listOf(
            Action(R.drawable.ic_table, "跳转到单元格", "输入列字母和行号，例如 C6") { goToCell() },
            Action(R.drawable.ic_add, "添加行或列") { add() },
            Action(R.drawable.ic_prev, "前 12 列") { firstCol -= colCount; drawTable() },
            Action(R.drawable.ic_next, "后 12 列") { firstCol += colCount; drawTable() }
        ))
    }

    private fun add() {
        a.sheet("插入", listOf(
            Action(R.drawable.ic_add, "在末尾添加一行") { changed(table.addRow(), table.rows.size, 0) },
            Action(R.drawable.ic_add, "在右侧添加一列") {
                runCatching { table.addColumn() }.onSuccess { changed(it, 0, table.columns) }
                    .onFailure { a.toast(it.message ?: "无法增加一列") }
            }
        ))
    }
}
