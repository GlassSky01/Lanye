package app.lanye.editor.core

/** One bounded lexer for the editor and the reader. Offsets always address the original UTF-16 text. */
object Highlight {
    const val MAX_SPANS = 6_000
    enum class Tone { KEYWORD, NUMBER, STRING, COMMENT, NAME, MARKUP, TAG, TYPE, FUNCTION, LITERAL }
    data class Span(val from: Int, val to: Int, val tone: Tone)

    private fun words(value: String) = value.split(' ').toSet()
    private val keywords = words(
        "abstract actual annotation as assert async await break by case catch class companion const constructor " +
            "continue data default def defer delete do else enum expect extends export external final finally for " +
            "from fun function if implements import in inline instanceof interface internal is lambda let " +
            "native new object of open operator override package private protected public raise readonly " +
            "record return sealed static struct super suspend switch this throw throws try type typealias " +
            "typeof val var when where while with yield unsigned using namespace fn impl mut pub trait use " +
            "pass and or not except elif self func end then fi local echo done esac guard fallthrough " +
            "range go chan match ref mod move dyn crate include typedef auto sizeof " +
            "volatile vararg lateinit out inout del global nonlocal source"
    )
    private val sqlKeywords = words(
        "select distinct from where group order by desc asc insert into update set delete and or not " +
            "join left right outer inner cross full on limit offset as create drop alter table database " +
            "primary key foreign references having union all values like with exists case end when then else is in between"
    )
    private val types = words(
        "short int long float double byte boolean char void bool string str list tuple set dict number any unknown never " +
            "u8 u16 u32 u64 i8 i16 i32 i64 f32 f64 usize isize integer text varchar numeric real timestamp"
    )
    private val literals = words("true false null True False None nil undefined NaN Infinity nullptr")
    private val hash = words("py pyw python python3 rb ruby r sh bash zsh shell shellscript fish yaml yml toml properties conf ini env ps1 powershell php")
    private val config = words("yaml yml toml properties conf ini env")
    private val markup = words("html htm xml xhtml svg xsl xsd plist")
    private val python = words("py pyw python python3")
    private val declarations = words("fun def function func fn")
    private val plain = words("txt text plain plaintext nohighlight")
    private const val TICK = '\u0060'

    fun scan(text: String, kind: Kind, ext: String, limit: Int = MAX_SPANS): List<Span> {
        if (text.length > TextCodec.COLOR_CHARS || kind == Kind.TEXT || kind == Kind.TABLE || limit <= 0)
            return emptyList()
        val spans = ArrayList<Span>()
        val max = minOf(limit, MAX_SPANS)
        if (kind == Kind.MARKDOWN) markdown(text, spans, max)
        else code(text, 0, text.length, when (kind) {
            Kind.HTML -> "html"
            Kind.JSON -> "json"
            else -> ext.lowercase()
        }, spans, max)
        return spans
    }

    // Scan fenced regions in place so editor spans and undo positions don't need re-basing.
    private fun markdown(text: String, spans: MutableList<Span>, limit: Int) {
        var i = 0
        var fence = ' '
        var count = 0
        var lang = ""
        var body = 0
        while (i < text.length && spans.size < limit && !Thread.currentThread().isInterrupted) {
            val end = text.indexOf('\n', i).let { if (it < 0) text.length else it }
            var start = i
            while (start < end && start - i < 3 && text[start] == ' ') start++
            val marker = text.getOrNull(start)
            var tail = start
            if (marker == TICK || marker == '~') while (tail < end && text[tail] == marker) tail++
            val n = tail - start
            when {
                count > 0 -> if (marker == fence && n >= count && text.substring(tail, end).isBlank()) {
                    code(text, body, i, lang, spans, limit)
                    if (spans.size < limit) spans.add(Span(start, tail, Tone.MARKUP))
                    count = 0
                }
                n >= 3 -> {
                    fence = text[start]
                    count = n
                    lang = text.substring(tail, end).trim().substringBefore(' ').substringBefore('\t').lowercase()
                    spans.add(Span(start, end, Tone.MARKUP))
                    body = end + 1
                }
                marker == '#' || marker == '>' -> spans.add(Span(start, end, Tone.MARKUP))
                else -> for (k in start until end) {
                    if (spans.size >= limit) break
                    if (text[k] == TICK || text[k] in "*[]()") spans.add(Span(k, k + 1, Tone.KEYWORD))
                }
            }
            i = end + 1
        }
        if (count > 0 && body < text.length) code(text, body, text.length, lang, spans, limit)
    }

    private fun code(text: String, begin: Int, end: Int, lang: String, spans: MutableList<Span>, limit: Int) {
        if (lang in plain) return
        val sql = lang == "sql" || lang.endsWith("sql")
        val xml = lang in markup
        val py = lang in python
        val hashComment = lang in hash
        val slashComment = !xml && !sql && (!hashComment || lang == "php")
        val dashComment = sql || lang == "lua"
        val settings = lang in config
        val json = lang.startsWith("json") || lang == "ndjson"
        var inTag = false
        var previous = ""
        var i = begin
        fun at(p: Int) = if (p in begin until end) text[p] else '\u0000'
        fun afterWord(): Char {
            var p = i
            while (at(p) == ' ' || at(p) == '\t') p++
            return at(p)
        }

        while (i < end && spans.size < limit) {
            if ((i and 1023) == 0 && Thread.currentThread().isInterrupted) break
            val start = i
            val c = text[i++]
            val next = at(i)
            var word = ""
            val tone = when {
                c.isWhitespace() -> continue
                c == '/' && next == '/' && slashComment || c == '#' && (hashComment || lang.isEmpty()) ||
                    dashComment && c == '-' && next == '-' -> {
                    while (i < end && text[i] != '\n') i++
                    Tone.COMMENT
                }
                (c == '/' && next == '*' && (slashComment || sql)) || (xml && text.startsWith("<!--", start)) -> {
                    val close = if (c == '/') "*/" else "-->"
                    i += if (c == '/') 1 else 3
                    while (i < end && !text.startsWith(close, i)) i++
                    i = minOf(i + close.length, end)
                    Tone.COMMENT
                }
                xml && (c == '<' || c == '>') -> {
                    inTag = c == '<'
                    Tone.MARKUP
                }
                xml && !inTag -> null
                c == '"' || c == '\'' || c == TICK -> {
                    val triple = next == c && at(i + 1) == c && (py || c == '"') && !json && !sql
                    if (triple) i += 2
                    while (i < end) {
                        if (text[i] == '\n' && !triple && c != TICK) break
                        val ch = text[i++]
                        if (ch == '\\' && i < end && !triple) i++
                        else if (ch == c) {
                            if (triple) {
                                if (at(i) == c && at(i + 1) == c) { i += 2; break }
                            } else if (sql && at(i) == c) i++ else break
                        }
                    }
                    if (afterWord() == ':' || sql && c != '\'') Tone.NAME else Tone.STRING
                }
                c.isDigit() || ((c == '-' || c == '.') && next.isDigit()) -> {
                    if (c == '-') i++
                    if (at(i - 1) == '0' && at(i) in "xXbBoO") {
                        i++
                        while (at(i) in "0123456789abcdefABCDEF_") i++
                    } else {
                        while (at(i).isDigit() || at(i) == '_') i++
                        if (c != '.' && at(i) == '.' && at(i + 1).isDigit()) {
                            i++
                            while (at(i).isDigit() || at(i) == '_') i++
                        }
                        if (at(i) in "eE") {
                            var p = i + 1
                            if (at(p) in "+-") p++
                            if (at(p).isDigit()) {
                                i = p + 1
                                while (at(i).isDigit()) i++
                            }
                        }
                    }
                    Tone.NUMBER
                }
                c.isLetter() || c == '_' || c == '$' -> {
                    while (i < end && (text[i].isLetterOrDigit() || text[i] in "_$" ||
                            (xml || settings) && text[i] == '-' || xml && text[i] == ':')) i++
                    word = text.substring(start, i)
                    val after = afterWord()
                    val before = at(start - 1)
                    when {
                        xml && before in "</" -> Tone.TAG
                        xml -> Tone.NAME
                        after == ':' && !sql || settings && after == '=' -> Tone.NAME
                        word in literals || (sql && word.lowercase() in literals) -> Tone.LITERAL
                        sql && word.lowercase() in sqlKeywords -> Tone.KEYWORD
                        settings || json -> null
                        !sql && word in keywords && before != '.' -> Tone.KEYWORD
                        after == '(' || previous in declarations -> Tone.FUNCTION
                        before == '.' || previous == "val" || previous == "var" || previous == "const" ||
                            previous == "let" -> Tone.NAME
                        word in types || word.first().isUpperCase() && !sql -> Tone.TYPE
                        else -> null
                    }
                }
                c in "{}[]()" -> Tone.MARKUP
                else -> null
            }
            previous = word
            if (tone != null) spans.add(Span(start, i, tone))
        }
    }
}

class LineIndex(text: CharSequence) {
    private val starts: IntArray
    val count get() = starts.size
    init {
        var next = 1
        var offsets = IntArray(128)
        for (i in text.indices) if (text[i] == '\n') {
            if (next == offsets.size) offsets = offsets.copyOf(offsets.size * 2)
            offsets[next++] = i + 1
        }
        starts = offsets.copyOf(next)
    }
    fun offset(line: Int) = starts[(line - 1).coerceIn(0, starts.lastIndex)]
    fun number(offset: Int): Int {
        val hit = starts.binarySearch(offset.coerceAtLeast(0))
        return if (hit >= 0) hit + 1 else -hit - 1
    }
}
