package app.lanye.editor.core

import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

data class Illustration(val source: String, val alt: String = "", val target: String = "",
                        val member: String? = null, val width: Int? = null)

data class Mark(val start: Int, val end: Int, val type: String, val link: String = "",
                val image: Illustration? = null)

data class Block(
    val text: String = "",
    val level: Int = 0,
    val style: String = "",
    val marks: List<Mark> = emptyList(),
    val id: String = "",
    val table: List<List<String>> = emptyList(),
    val image: Illustration? = null,
    val language: String = "",
    val tokens: List<Highlight.Span> = emptyList(),
    val tableLinks: Map<Pair<Int, Int>, List<Mark>> = emptyMap()
)

data class Reading(val blocks: List<Block>, val note: String = "") {
    /** Called on the parser thread. All chapters and code fences share a single span budget. */
    fun highlighted(kind: Kind, ext: String): Reading {
        var remaining = Highlight.MAX_SPANS
        var characters = TextCodec.COLOR_CHARS
        return copy(blocks = blocks.map { block ->
            val standalone = block.style == "plain" && (kind == Kind.CODE || kind == Kind.JSON)
            if (remaining <= 0 || block.text.length > characters || !(standalone || block.style == "code")) block
            else {
                val spans = if (standalone) Highlight.scan(block.text, kind, ext, remaining)
                    else Highlight.scan(block.text, Kind.CODE, block.language, remaining)
                remaining -= spans.size
                characters -= block.text.length
                block.copy(tokens = spans)
            }
        })
    }

    fun links() = blocks.flatMap { b ->
        b.marks.filter { it.type == "a" }.map { it.link } +
            b.tableLinks.values.flatMap { cell -> cell.map { it.link } } +
            listOfNotNull(b.image?.target, b.image?.source?.takeIf { b.image.member == null })
    }.filter { it.isNotBlank() && !it.startsWith("data:", true) }
}

/** Pure parser. HTML (including Markdown's raw tags) is only ever read as a tree of inert nodes. */
object Markup {
    private val extensions = listOf(TablesExtension.create(), StrikethroughExtension.create())
    private val parser = Parser.builder().extensions(extensions).maxOpenBlockParsers(64)
        .maxInlineNesting(64).build()
    private val renderer = HtmlRenderer.builder().extensions(extensions)
        .softbreak("<br>\n").build()
    private val ignore = setOf("script", "style", "template", "head", "iframe", "object", "embed",
        "video", "audio", "input", "select", "button", "noscript", "svg", "canvas")
    private val containers = setOf("html", "body", "article", "main", "section", "div", "header",
        "footer", "aside", "nav", "figure", "summary", "details", "dl", "address")
    private val nestedBlocks = setOf("pre", "table", "ul", "ol", "blockquote", "hr", "div", "figure")
    private val whitespace = Regex("[\\t\\n\\r ]+")
    private val headings = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val inlineTags = setOf("a", "b", "strong", "i", "em", "s", "del", "u", "code", "kbd", "mark")

    fun parse(source: String, kind: Kind): Reading {
        if (kind == Kind.TEXT || kind == Kind.CODE || kind == Kind.JSON) return plain(source)
        if (source.length > TextCodec.PREVIEW_CHARS) return plain(source)
        val html = if (kind == Kind.MARKDOWN) renderer.render(parser.parse(source)) else source
        val root = Jsoup.parseBodyFragment(html).body()
        val blocks = mutableListOf<Block>()
        var cells = 0
        var reduced = false
        var runs = 0
        var images = 0

        // Images take their own row. Clip and rebase text spans on both sides of each image.
        fun addInline(block: Block) {
            runs += block.marks.size
            val pictures = block.marks.filter { it.image != null }
            if (pictures.isEmpty()) {
                if (block.text.isNotBlank() || block.id.isNotEmpty()) blocks.add(block)
                return
            }
            images += pictures.size
            if (images > 200 || runs > 12000) { reduced = true; return }
            var id = block.id
            var start = 0
            fun textTo(end: Int) {
                if (start >= end) return
                val part = block.text.substring(start, end)
                if (part.isBlank()) return
                val first = start + part.indexOfFirst { !it.isWhitespace() }
                val last = start + part.indexOfLast { !it.isWhitespace() } + 1
                val spans = block.marks.mapNotNull { mark ->
                    if (mark.image != null || mark.end <= first || mark.start >= last) null
                    else mark.copy(start = maxOf(first, mark.start) - first, end = minOf(last, mark.end) - first)
                }
                blocks.add(block.copy(text = block.text.substring(first, last), marks = spans, id = id))
                id = ""
            }
            for (mark in pictures) {
                textTo(mark.start)
                val outer = block.marks.firstOrNull {
                    it.type == "a" && it.start <= mark.start && it.end >= mark.end
                }
                val picture = requireNotNull(mark.image).copy(target = outer?.link.orEmpty())
                blocks.add(Block(style = "image", id = id, image = picture))
                id = ""
                start = mark.end
            }
            textTo(block.text.length)
        }

        fun visit(node: Element, depth: Int, prefix: String = "") {
            if (depth > 48 || blocks.size >= 1200 || runs > 12000) { reduced = true; return }
            val tag = node.normalName()
            if (tag in ignore || node.hasAttr("hidden")) return
            val id = node.id().ifEmpty { node.attr("name") }.take(256)
            when {
                tag == "hr" -> blocks.add(Block(style = "rule", id = id))
                tag == "pre" -> {
                    val code = node.children().firstOrNull { it.normalName() == "code" }
                    // CommonMark adds one terminating newline, even without a closing fence.
                    val content = node.wholeText().let {
                        if (kind == Kind.MARKDOWN && code != null) it.removeSuffix("\n") else it
                    }
                    blocks.add(Block(content, style = "code", id = id, language = language(code, node)))
                }
                tag == "table" -> {
                    val table = mutableListOf<List<String>>()
                    val links = mutableMapOf<Pair<Int, Int>, List<Mark>>()
                    for (tr in node.select("tr")) {
                        val row = tr.children().filter { it.normalName() == "td" || it.normalName() == "th" }
                        cells += row.size
                        if (cells > 1400 || row.size > 64) { reduced = true; break }
                        if (row.isEmpty()) continue
                        val values = row.mapIndexed { column, cell ->
                            val value = inline(cell.childNodes(), "", "", 0, "", omitImages = true)
                            val ranges = value.marks.filter { it.type == "a" }
                            runs += ranges.size
                            if (ranges.isNotEmpty()) links[table.size to column] = ranges
                            value.text
                        }
                        table.add(values)
                    }
                    if (table.isNotEmpty()) blocks.add(Block(table = table, style = "table", id = id, tableLinks = links))
                    // Keep the text grid compact and show cell illustrations immediately below it.
                    for (pic in node.select("img")) {
                        if (pic.parents().any { it.normalName() in ignore || it.hasAttr("hidden") }) continue
                        if (++images > 200) { reduced = true; break }
                        val target = pic.closest("a[href]")?.attr("href").orEmpty()
                        blocks.add(Block(style = "image", image = picture(pic).copy(target = target)))
                    }
                }
                tag == "ol" || tag == "ul" -> {
                    var n = node.attr("start").toIntOrNull() ?: 1
                    for (child in node.children()) {
                        if (child.normalName() == "li") visit(child, depth + 1, if (tag == "ol") (n++).toString() + ".  " else "•  ")
                    }
                }
                tag in containers || tag == "li" || tag == "blockquote" -> {
                    // A fenced block in a quote or list must keep its whitespace, language and order.
                    val style = when (tag) {
                        "li" -> "list"
                        "blockquote" -> "quote"
                        else -> ""
                    }
                    val buffer = mutableListOf<Node>()
                    val first = blocks.size
                    fun flush() {
                        if (buffer.isEmpty()) return
                        val marker = if (first == blocks.size) prefix else ""
                        val block = inline(buffer, marker, style, 0, "")
                        if (marker.isEmpty() || block.text != marker.trimEnd()) addInline(block)
                        buffer.clear()
                    }
                    for (child in node.childNodes()) {
                        if (blocks.size > 1200 || runs > 12000) { reduced = true; break }
                        if (child is Element && child.isBlock && (style.isEmpty() || child.normalName() in nestedBlocks)) {
                            flush()
                            visit(child, depth + 1)
                        } else buffer.add(child)
                    }
                    flush()
                    if (id.isNotBlank() && blocks.size > first && blocks[first].id.isEmpty()) {
                        blocks[first] = blocks[first].copy(id = id)
                    }
                }
                else -> {
                    addInline(inline(node.childNodes(), prefix, "", if (tag in headings) tag.last().digitToInt() else 0, id))
                }
            }
        }
        visit(root, 0)
        if (reduced || blocks.size > 1200 || runs > 12000)
            return Reading(plain(source).blocks, "文档结构较大，已切换到纯文本视图。")
        return Reading(blocks)
    }

    private val languageId = Regex("[a-z0-9][a-z0-9+#._-]{0,31}")
    private fun language(code: Element?, pre: Element): String {
        for (node in listOfNotNull(code, pre)) {
            val label = node.classNames().firstOrNull {
                it.startsWith("language-", true) || it.startsWith("lang-", true)
            }?.substringAfter('-') ?: node.attr("data-language").ifBlank { node.attr("data-lang") }
            val id = label.lowercase()
            if (languageId.matches(id)) return id
        }
        return ""
    }

    private fun picture(node: Element): Illustration {
        val src = node.attr("src").ifBlank { node.attr("data-src") }.trim()
        val normalized = if (src.startsWith("//")) "https:$src" else src
        return Illustration(normalized, node.attr("alt").ifBlank { node.attr("title") }.take(240),
            width = node.attr("width").removeSuffix("px").toIntOrNull()?.takeIf { it in 1..4096 })
    }

    private fun inline(nodes: List<Node>, prefix: String, style: String, level: Int, id: String,
                       omitImages: Boolean = false): Block {
        val out = StringBuilder(prefix)
        val marks = ArrayList<Mark>()
        var name = id
        fun append(node: Node, depth: Int) {
            if (depth >= 48) return
            if (node is TextNode) {
                val collapsed = node.wholeText.replace(whitespace, " ")
                out.append(if (out.isEmpty() || out.last().isWhitespace()) collapsed.trimStart(' ') else collapsed)
                return
            }
            if (node !is Element) return
            val tag = node.normalName()
            if (tag in ignore || node.hasAttr("hidden")) return
            if (name.isBlank()) name = node.id().ifBlank { node.attr("name") }.take(256)
            if (tag == "br") { out.append('\n'); return }
            if (node.isBlock && out.isNotEmpty() && out.last() != '\n' && !out.endsWith("  ")) out.append('\n')
            val start = out.length
            if (tag == "img") {
                if (omitImages) return
                out.append('\uFFFC')
                marks.add(Mark(start, out.length, "img", image = picture(node)))
            } else {
                node.childNodes().forEach { append(it, depth + 1) }
                if (out.length > start && tag in inlineTags) {
                    marks.add(Mark(start, out.length, tag, if (tag == "a") node.attr("href") else ""))
                }
            }
        }
        for (n in nodes) append(n, 0)
        val text = out.toString().trimEnd()
        // Explicit labels can span multiple words. Don't infer additional links inside those labels.
        if (marks.none { it.type == "a" || it.type == "code" || it.image != null }) {
            Links.find(text, 80).forEach { marks.add(Mark(it.start, it.end, "a", it.href)) }
        }
        return Block(text, level, style, marks, name)
    }

    fun plain(source: String): Reading {
        val links = if (source.length > TextCodec.PREVIEW_CHARS) emptyList() else
            Links.find(source).map { Mark(it.start, it.end, "a", it.href) }
        return Reading(listOf(Block(source, marks = links, style = "plain")))
    }
}
