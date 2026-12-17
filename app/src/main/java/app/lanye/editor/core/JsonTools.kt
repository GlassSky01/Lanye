package app.lanye.editor.core

/** A lexical formatter. It never converts numbers to Double or drops duplicate keys. */
object JsonTools {
    class Syntax(val offset: Int, val line: Int, val column: Int, reason: String) :
        IllegalArgumentException("第 $line 行，第 $column 列 · $reason")

    fun format(source: String, compact: Boolean = false): String = Reader(source, compact).run()

    private class Reader(val s: String, val compact: Boolean) {
        var i = 0
        val out = StringBuilder()
        fun run(): String {
            value(0)
            space()
            if (i != s.length) fail("多余的内容")
            return out.toString()
        }

        private fun fail(reason: String): Nothing {
            val offset = i.coerceAtMost(s.length)
            val before = s.substring(0, offset)
            throw Syntax(offset, before.count { it == '\n' } + 1, offset - before.lastIndexOf('\n'), reason)
        }

        fun space() { while (i < s.length && s[i] in " \t\r\n") i++ }
        fun take(c: Char): Boolean {
            if (s.getOrNull(i) != c) return false
            i++
            out.append(c)
            return true
        }

        fun newline(depth: Int) {
            if (compact) return
            out.append('\n')
            repeat(depth) { out.append("  ") }
            if (out.length > TextCodec.EDIT_BYTES) fail("格式化后文档过大")
        }

        fun value(depth: Int) {
            if (depth > 128) fail("嵌套超过 128 层")
            space()
            when (s.getOrNull(i)) {
                '{' -> group(true, depth)
                '[' -> group(false, depth)
                '"' -> string()
                'n' -> word("null")
                't' -> word("true")
                'f' -> word("false")
                '-', in '0'..'9' -> number()
                else -> fail("需要 JSON 值")
            }
        }

        fun group(isObject: Boolean, depth: Int) {
            take(if (isObject) '{' else '[')
            space()
            val end = if (isObject) '}' else ']'
            if (take(end)) return
            do {
                newline(depth + 1)
                space()
                if (isObject) {
                    string()
                    space()
                    if (!take(':')) fail("需要冒号")
                    if (!compact) out.append(' ')
                }
                value(depth + 1)
                space()
            } while (take(','))
            newline(depth)
            if (!take(end)) fail("需要逗号或 $end")
        }

        fun word(word: String) {
            if (!s.startsWith(word, i)) fail("需要 $word")
            i += word.length
            out.append(word)
        }

        fun number() {
            take('-')
            if (!take('0')) digits()
            if (take('.')) digits()
            if (take('E') || take('e')) {
                if (!take('-')) take('+')
                digits()
            }
        }

        fun digits() {
            val start = i
            while (i < s.length && s[i] in '0'..'9') out.append(s[i++])
            if (i == start) fail("需要数字")
        }

        fun string() {
            if (!take('"')) fail("键名需要双引号")
            while (i < s.length) {
                val c = s[i++]
                out.append(c)
                when {
                    c == '"' -> return
                    c < ' ' -> { i--; fail("字符串中有未转义的控制字符") }
                    c == '\\' -> {
                        if (i >= s.length) fail("不完整的转义")
                        when (val escaped = s[i]) {
                            in "\"\\/bfnrt" -> { out.append(escaped); i++ }
                            'u' -> {
                                out.append('u')
                                i++
                                repeat(4) {
                                    if (i >= s.length || s[i] !in "0123456789abcdefABCDEF") fail("无效的 Unicode 转义")
                                    out.append(s[i++])
                                }
                            }
                            else -> fail("无效的转义")
                        }
                    }
                }
            }
            fail("缺少结束引号")
        }
    }
}
