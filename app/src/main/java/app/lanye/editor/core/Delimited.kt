package app.lanye.editor.core

/** Offsets keep unrelated fields, whitespace and optional quoting byte-for-byte intact. */
class Delimited private constructor(
    val source: String, val delimiter: Char, val rows: List<List<Cell>>
) {
    data class Cell(val text: String, val start: Int, val end: Int)
    val columns: Int = rows.maxOfOrNull { it.size } ?: 1

    fun edit(row: Int, col: Int, text: String): String {
        require(row in rows.indices && col in 0 until columns)
        val fields = rows[row]
        val old = fields.getOrNull(col)
        if (old?.text == text) return source
        val start = old?.start ?: fields.last().end
        val end = old?.end ?: start
        val pad = delimiter.toString().repeat(maxOf(0, col - fields.size + 1))
        val quote = text.any { it == delimiter || it == '"' || it == '\n' || it == '\r' } ||
            text.trim() != text || (old != null && source.getOrNull(start) == '"') ||
            (text.isEmpty() && fields.size == 1)
        val encoded = if (quote) "\"" + text.replace("\"", "\"\"") + "\"" else text
        return source.replaceRange(start, end, pad + encoded)
    }

    fun addRow(): String {
        val columnSep = if (columns == 1) "\"\"" else delimiter.toString().repeat(columns - 1)
        return if (source.endsWith('\n')) source + columnSep + "\n" else source + "\n" + columnSep
    }

    fun addColumn(): String = buildString {
        rows.forEachIndexed { index, fields ->
            append(source, fields.first().start, fields.last().end)
            repeat(columns - fields.size + 1) { append(delimiter) }
            if (index < rows.lastIndex || source.endsWith('\n')) append('\n')
            if (length > TextCodec.EDIT_BYTES) throw UserError("增加一列后文件过大。")
        }
    }

    companion object {
        fun detect(source: String, extension: String): Char {
            if (extension == "tsv") return '\t'
            val counts = linkedMapOf(',' to 0, ';' to 0, '\t' to 0, '|' to 0)
            var quoted = false
            for (c in source) {
                if (c == '"') quoted = !quoted
                if (!quoted && (c == '\n' || c == '\r')) break
                if (!quoted && c in counts) counts[c] = counts.getValue(c) + 1
            }
            return counts.maxBy { it.value }.key
        }

        fun columnName(index: Int): String {
            var n = index + 1
            val letters = StringBuilder()
            while (n > 0) {
                n--
                letters.append('A' + n % 26)
                n /= 26
            }
            return letters.reverse().toString()
        }

        fun parse(s: String, delimiter: Char): Delimited {
            val rows = mutableListOf<List<Cell>>()
            var row = mutableListOf<Cell>()
            var i = 0
            var fields = 0
            while (true) {
                if (++fields > 120_000 || row.size >= 2_048) throw UserError("表格过大，请用源码模式编辑。")
                val start = i
                val value: String
                if (s.getOrNull(i) == '"') {
                    i++
                    val field = StringBuilder()
                    while (true) {
                        if (i >= s.length) throw UserError("第 " + (rows.size + 1) + " 行缺少结束引号。")
                        val c = s[i++]
                        if (c != '"') field.append(c)
                        else if (s.getOrNull(i) == '"') { i++; field.append('"') }
                        else break
                    }
                    while (s.getOrNull(i) == ' ') i++
                    if (i < s.length && s[i] != delimiter && s[i] !in "\n\r") {
                        throw UserError("第 " + (rows.size + 1) + " 行的引号后有多余内容。")
                    }
                    value = field.toString()
                } else {
                    while (i < s.length && s[i] != delimiter && s[i] != '\n' && s[i] != '\r') i++
                    value = s.substring(start, i)
                }
                row.add(Cell(value, start, i))
                if (i == s.length) { rows.add(row); break }
                val boundary = s[i++]
                if (boundary != delimiter) {
                    if (boundary == '\r' && s.getOrNull(i) == '\n') i++
                    rows.add(row)
                    if (i == s.length) break
                    row = mutableListOf()
                }
            }
            return Delimited(s, delimiter, rows)
        }
    }
}
