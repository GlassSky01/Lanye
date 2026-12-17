package app.lanye.editor.core

import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

data class Mark(val start: Int, val end: Int, val type: String, val link: String = "")

data class Block(
    val text: String = "",
    val level: Int = 0,
    val style: String = "",
    val marks: List<Mark> = emptyList(),
    val id: String = "",
    val table: List<List<String>> = emptyList()
)

data class Reading(val blocks: List<Block>, val note: String = "")

/** Parse to a small allowlist of native text styles. No web view, remote resources or scripts. */
object Markup {
    private val extensions = listOf(TablesExtension.create(), StrikethroughExtension.create())
    private val parser = Parser.builder().extensions(extensions).maxOpenBlockParsers(64)
        .maxInlineNesting(64).build()
    private val renderer = HtmlRenderer.builder().extensions(extensions).escapeHtml(true)
        .softbreak("<br>\n").build()
    private val ignore = setOf("script", "style", "template", "head", "iframe", "object", "embed",
        "video", "audio", "input", "select", "button", "noscript", "svg", "canvas")
    private val containers = setOf("html", "body", "article", "main", "section", "div", "header",
        "footer", "aside", "nav", "figure", "summary", "details", "dl", "address")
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

        fun visit(node: Element, depth: Int, prefix: String = "") {
            if (depth > 48 || blocks.size >= 1200 || runs > 12000) { reduced = true; return }
            val tag = node.normalName()
            if (tag in ignore || node.hasAttr("hidden")) return
            val id = node.id().ifEmpty { node.attr("name") }.take(256)
            when {
                tag == "hr" -> blocks.add(Block(style = "rule", id = id))
                tag == "pre" -> blocks.add(Block(node.wholeText().trimEnd('\n'), style = "code", id = id))
                tag == "table" -> {
                    val table = mutableListOf<List<String>>()
                    for (tr in node.select("tr")) {
                        val row = tr.children().filter { it.normalName() in setOf("td", "th") }.map { it.text() }
                        cells += row.size
                        if (cells > 1400 || row.size > 64) { reduced = true; break }
                        if (row.isNotEmpty()) table.add(row)
                    }
                    if (table.isNotEmpty()) blocks.add(Block(table = table, style = "table", id = id))
                }
                tag == "ol" || tag == "ul" -> {
                    var n = node.attr("start").toIntOrNull() ?: 1
                    for (child in node.children()) {
                        if (child.normalName() == "li") visit(child, depth + 1, if (tag == "ol") (n++).toString() + ".  " else "•  ")
                    }
                }
                tag in containers -> {
                    val buffer = mutableListOf<Node>()
                    val first = blocks.size
                    fun flush() {
                        if (buffer.isEmpty()) return
                        val block = inline(buffer, "", "", 0, "")
                        if (block.text.isNotBlank()) {
                            runs += block.marks.size
                            blocks.add(block)
                        }
                        buffer.clear()
                    }
                    for (child in node.childNodes()) {
                        if (blocks.size > 1200 || runs > 12000) { reduced = true; break }
                        if (child is Element && child.isBlock) {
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
                    val style = when (tag) {
                        "blockquote" -> "quote"
                        "li" -> "list"
                        else -> ""
                    }
                    val block = inline(node.childNodes().filterNot { it is Element && it.normalName() in listOf("ol", "ul") },
                        prefix, style, if (tag in headings) tag.last().digitToInt() else 0, id)
                    runs += block.marks.size
                    if (block.text.isNotBlank() || id.isNotEmpty()) blocks.add(block)
                    node.children().filter { it.normalName() in listOf("ol", "ul") }.forEach { visit(it, depth + 1) }
                }
            }
        }
        visit(root, 0)
        if (reduced) return Reading(plain(source).blocks, "文档结构较大，已切换到纯文本视图。")
        return Reading(blocks)
    }

    private fun inline(nodes: List<Node>, prefix: String, style: String, level: Int, id: String): Block {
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
                out.append("〔图片 · ").append(node.attr("alt").ifBlank { "点按查看" }).append("〕")
                marks.add(Mark(start, out.length, "a", node.attr("src")))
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
        if (marks.none { it.type == "a" || it.type == "code" }) {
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
