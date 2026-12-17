package app.lanye.editor.core

/** Linear scanner used off the main thread. Spans are presentation only, never in the saved text. */
object Highlight {
    enum class Tone { KEYWORD, NUMBER, STRING, COMMENT, NAME, MARKUP, TAG }
    data class Span(val from: Int, val to: Int, val tone: Tone)
    private val keywords = (
        "abstract actual annotation as assert async await break by case catch class companion const constructor " +
            "continue data default def delete do else enum expect extends export external false final finally for " +
            "from fun function get if implements import in inline instanceof interface internal is lambda let " +
            "native new null object of open operator override package private protected public raise readonly " +
            "record return sealed set static struct super suspend switch this throw throws true try typealias " +
            "typeof val var void when where while with yield Int String List Map Set Long Char Unit Boolean " +
            "double float int boolean char long short unsigned using namespace fn impl mut pub trait use " +
            "None True False pass and or not except elif self func end then fi local echo done esac select " +
            "SELECT FROM WHERE GROUP ORDER BY INSERT INTO UPDATE DELETE AND OR NOT JOIN ON LIMIT AS NULL CREATE TABLE"
        ).split(' ').toHashSet()

    fun scan(text: String, kind: Kind, ext: String): List<Span> {
        if (text.length > TextCodec.COLOR_CHARS || kind == Kind.TEXT || kind == Kind.TABLE) return emptyList()
        val spans = ArrayList<Span>()
        fun add(from: Int, to: Int, tone: Tone) {
            if (to > from) spans.add(Span(from, to, tone))
        }
        val hashComments = ext in setOf("py", "rb", "sh", "bash", "yml", "yaml", "toml", "properties", "conf", "ini")
        val xml = kind == Kind.HTML || ext == "xml" || ext == "svg"
        var i = 0
        while (i < text.length && spans.size < 6000) {
            if ((i and 1023) == 0 && Thread.currentThread().isInterrupted) break
            val start = i
            val c = text[i++]
            val next = text.getOrNull(i)
            when {
                kind == Kind.MARKDOWN -> {
                    if ((start == 0 || text[start - 1] == '\n') && c in "#>") {
                        while (i < text.length && text[i] != '\n') i++
                        add(start, i, Tone.MARKUP)
                    } else if (c == '\u0060' || c == '*' || c in "[]()") {
                        add(start, i, Tone.KEYWORD)
                    }
                }
                c == '/' && next == '/' || hashComments && c == '#' || ext == "sql" && c == '-' && next == '-' -> {
                    while (i < text.length && text[i] != '\n') i++
                    add(start, i, Tone.COMMENT)
                }
                c == '/' && next == '*' || xml && text.startsWith("<!--", start) -> {
                    val end = if (c == '/') "*/" else "-->"
                    val close = text.indexOf(end, i + 1)
                    i = if (close == -1) text.length else close + end.length
                    add(start, i, Tone.COMMENT)
                }
                c == '"' || c == '\'' || c == '\u0060' -> {
                    while (i < text.length) {
                        val quote = text[i++]
                        if (quote == c || quote == '\n') break
                        if (quote == '\\' && i < text.length) i++
                    }
                    var after = i
                    while (after < text.length && text[after] in " \t") after++
                    add(start, i, if (text.getOrNull(after) == ':') Tone.NAME else Tone.STRING)
                }
                c.isDigit() || (c == '-' && next?.isDigit() == true) -> {
                    while (i < text.length && text[i] in "0123456789.eE_xXABCDFabdcf") i++
                    add(start, i, Tone.NUMBER)
                }
                c.isLetter() || c == '_' -> {
                    while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                    when {
                        text.substring(start, i) in keywords -> add(start, i, Tone.KEYWORD)
                        xml && start > 0 && text[start - 1] in "</" -> add(start, i, Tone.TAG)
                        text.getOrNull(i) == '(' -> add(start, i, Tone.NAME)
                    }
                }
                c in "{}[]()" -> add(start, i, Tone.MARKUP)
            }
        }
        return spans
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
