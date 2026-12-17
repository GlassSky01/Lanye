package app.lanye.editor.core

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory

/** Extract visible text and cached cell values only. Relationships are data, never fetched. */
object Office {
    private const val MAX_CHARS = 500_000
    private const val MAX_BLOCKS = 1150
    private const val MAX_CELLS = 2200

    fun read(pkg: PackageReader): Reading {
        val output = Output()
        when {
            "word/document.xml" in pkg.names -> {
                val links = relations(pkg, "word/_rels/document.xml.rels")
                paragraphs(pkg, "word/document.xml", links, output)
            }
            "xl/workbook.xml" in pkg.names -> spreadsheet(pkg, output)
            "ppt/presentation.xml" in pkg.names || "ppt/slides/slide1.xml" in pkg.names -> {
                val slides = pkg.names.mapNotNull { name ->
                    Regex("ppt/slides/slide(\\d+)\\.xml").matchEntire(name)?.let {
                        it.groupValues[1].toIntOrNull()?.let { n -> n to name }
                    }
                }.sortedBy { it.first }
                for ((index, slide) in slides.withIndex()) {
                    if (output.full()) break
                    output.add(Block("第 " + (index + 1) + " 页", level = 2))
                    val rels = "ppt/slides/_rels/" + slide.second.substringAfterLast('/') + ".rels"
                    paragraphs(pkg, slide.second, relations(pkg, rels), output)
                }
            }
            "content.xml" in pkg.names -> openDocument(pkg, output)
            "META-INF/container.xml" in pkg.names -> book(pkg, output)
            else -> throw UserError("无法识别文档结构，可能已加密或不受支持。")
        }
        if (output.blocks.isEmpty()) throw UserError("文档中没有可提取的正文或表格。")
        val note = when {
            output.limited -> "内容较多，仅显示前一部分。完整排版请用原生办公应用查看。"
            "xl/workbook.xml" in pkg.names -> "只读 · 显示原始单元格值和已缓存的公式结果"
            "META-INF/container.xml" in pkg.names -> "只读 · 已按章节提取正文"
            else -> "只读 · 正文预览，未保留图片与复杂排版"
        }
        return Reading(output.blocks, note)
    }

    private class Output {
        val blocks = mutableListOf<Block>()
        var characters = 0
        var cells = 0
        var limited = false
        fun full(): Boolean {
            if (characters >= MAX_CHARS || blocks.size >= MAX_BLOCKS || cells >= MAX_CELLS) limited = true
            return limited
        }
        fun add(b: Block) {
            if (full()) return
            if (b.table.isNotEmpty()) {
                val n = b.table.sumOf { it.size }
                if (cells + n > MAX_CELLS) { limited = true; return }
                cells += n
            }
            val count = b.text.length + b.table.sumOf { r -> r.sumOf { it.length } } +
                (b.image?.let { it.source.length + it.alt.length + it.target.length } ?: 0)
            if (characters + count > MAX_CHARS) { limited = true; return }
            characters += count
            blocks.add(b)
        }
    }

    private fun Attributes.value(name: String): String {
        for (i in 0 until length) {
            if (getLocalName(i) == name || getQName(i).substringAfter(':') == name) return getValue(i).orEmpty()
        }
        return ""
    }

    private fun parse(pkg: PackageReader, path: String,
                      start: (String, Attributes) -> Unit = { _, _ -> },
                      text: (String) -> Unit = {}, end: (String) -> Unit = {}) {
        val bytes = pkg.bytes(path)
        val charset = when {
            bytes.size < 2 -> Charsets.UTF_8
            bytes[0] == (-1).toByte() && bytes[1] == (-2).toByte() -> Charsets.UTF_16LE
            bytes[0] == (-2).toByte() && bytes[1] == (-1).toByte() -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
        val xml = bytes.toString(charset).removePrefix("\ufeff")
        if (xml.contains("<!DOCTYPE", true) || xml.contains("<!ENTITY", true)) throw UserError("文档含有不支持的 XML 声明。")
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        val parser = factory.newSAXParser().xmlReader
        val handler = object : DefaultHandler() {
            var depth = 0
            var elements = 0
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
                throw SAXException("External references are disabled")
            override fun startElement(uri: String, localName: String, qName: String, attrs: Attributes) {
                if (++depth > 128 || ++elements > 400_000) throw UserError("文档层级或内容过多。")
                start(localName.ifBlank { qName.substringAfter(':') }, attrs)
            }
            override fun characters(ch: CharArray, offset: Int, length: Int) { text(String(ch, offset, length)) }
            override fun endElement(uri: String, localName: String, qName: String) {
                end(localName.ifBlank { qName.substringAfter(':') })
                depth--
            }
        }
        parser.contentHandler = handler
        parser.entityResolver = handler
        parser.errorHandler = handler
        parser.parse(InputSource(StringReader(xml)))
    }

    private fun relations(pkg: PackageReader, path: String): Map<String, String> {
        if (path !in pkg.names) return emptyMap()
        val result = mutableMapOf<String, String>()
        parse(pkg, path, start = { tag, attrs ->
            if (tag == "Relationship") {
                val target = attrs.value("Target")
                if (target.length <= 4096 && result.size < 15000) result[attrs.value("Id")] = target
            }
        })
        return result
    }

    private fun paragraphs(pkg: PackageReader, path: String, rel: Map<String, String>, out: Output) {
        val value = StringBuilder()
        val marks = mutableListOf<Mark>()
        var heading = 0
        var accept = false
        var link = ""
        var from = 0
        var id = ""
        parse(pkg, path, start = { tag, attrs ->
            when (tag) {
                "t" -> accept = true
                "tab" -> value.append('\t')
                "br" -> value.append('\n')
                "pStyle" -> {
                    val style = attrs.value("val")
                    heading = when {
                        style.equals("Title", true) -> 1
                        style.startsWith("Heading", true) || style.startsWith("标题") ->
                            style.lastOrNull()?.digitToIntOrNull()?.coerceIn(1, 6) ?: 2
                        else -> 0
                    }
                }
                "bookmarkStart" -> id = attrs.value("name")
                "hyperlink", "hlinkClick" -> {
                    from = value.length
                    link = rel[attrs.value("id")] ?: attrs.value("anchor").takeIf { it.isNotEmpty() }?.let { "#$it" }.orEmpty()
                }
            }
        }, text = { if (accept) value.append(it) }, end = { tag ->
            when (tag) {
                "t" -> accept = false
                "hyperlink", "r" -> if (link.isNotEmpty() && from < value.length) {
                    marks.add(Mark(from, value.length, "a", link))
                    link = ""
                }
                "p" -> {
                    if (value.isNotBlank() && !out.full()) {
                        val str = value.toString()
                        if (marks.isEmpty()) Links.find(str, 50).forEach { marks.add(Mark(it.start, it.end, "a", it.href)) }
                        out.add(Block(str, heading, marks = marks.toList(), id = id))
                    }
                    value.clear()
                    marks.clear()
                    heading = 0
                    id = ""
                    link = ""
                }
            }
        })
    }

    private fun spreadsheet(pkg: PackageReader, out: Output) {
        val shared = mutableListOf<String>()
        val text = StringBuilder()
        var accept = false
        if ("xl/sharedStrings.xml" in pkg.names) parse(pkg, "xl/sharedStrings.xml", start = { tag, _ ->
            if (tag == "t") accept = true
        }, text = { if (accept) text.append(it) }, end = { tag ->
            if (tag == "t") accept = false
            if (tag == "si") { if (shared.size < 100000) shared.add(text.toString()); text.clear() }
        })
        val paths = relations(pkg, "xl/_rels/workbook.xml.rels")
        val sheets = mutableListOf<Pair<String, String>>()
        parse(pkg, "xl/workbook.xml", start = { tag, attrs ->
            if (tag == "sheet") {
                val path = paths[attrs.value("id")] ?: "worksheets/sheet" + (sheets.size + 1) + ".xml"
                val part = Links.resolve(listOf("xl"), path)?.joinToString("/")
                if (part != null && part.startsWith("xl/") && part in pkg.names) sheets.add(attrs.value("name") to part)
            }
        })
        for ((name, sheet) in sheets) {
            if (out.full()) break
            out.add(Block(name, level = 2))
            val rows = mutableListOf<List<String>>()
            var row = mutableListOf<String>()
            var column = 0
            var type = ""
            var width = 0
            var partial = false
            var chars = 0
            parse(pkg, sheet, start = { tag, attrs ->
                when (tag) {
                    "row" -> row = mutableListOf()
                    "c" -> {
                        val letters = attrs.value("r").takeWhile { it in 'A'..'Z' }.take(4)
                        column = if (letters.isEmpty()) row.size else letters.fold(0) { n, c -> n * 26 + c.code - 64 } - 1
                        type = attrs.value("t")
                        text.clear()
                    }
                    "t", "v" -> accept = true
                }
            }, text = { if (accept && text.length < 4096) text.append(it) }, end = { tag ->
                when (tag) {
                    "t", "v" -> accept = false
                    "c" -> if (!partial && column in 0..63) {
                        val value = when (type) {
                            "s" -> shared.getOrNull(text.toString().toIntOrNull() ?: -1).orEmpty()
                            "b" -> if (text.toString() == "1") "TRUE" else "FALSE"
                            else -> text.toString()
                        }
                        while (row.size <= column) row.add("")
                        row[column] = value.take(2048)
                        chars += row[column].length
                    }
                    "row" -> if (!partial && row.isNotEmpty()) {
                        width = maxOf(width, row.size)
                        if ((rows.size + 1) * width + out.cells > MAX_CELLS || chars + out.characters > MAX_CHARS) partial = true
                        else rows.add(row)
                    }
                }
            })
            if (rows.isNotEmpty()) out.add(Block(style = "table", table = rows))
            if (partial) out.limited = true
        }
    }

    private fun openDocument(pkg: PackageReader, out: Output) {
        val value = StringBuilder()
        var accept = false
        var level = 0
        var name = ""
        var span = 0
        var link = ""
        val marks = mutableListOf<Mark>()
        var cell = false
        var row = mutableListOf<String>()
        val rows = mutableListOf<List<String>>()
        parse(pkg, "content.xml", start = { tag, attrs ->
            when (tag) {
                "h", "p" -> {
                    accept = true
                    level = if (tag == "h") (attrs.value("outline-level").toIntOrNull() ?: 2).coerceIn(1, 6) else 0
                }
                "line-break" -> value.append('\n')
                "s" -> value.append(' ')
                "a" -> { link = attrs.value("href"); span = value.length }
                "table" -> { name = attrs.value("name"); rows.clear() }
                "table-row" -> row = mutableListOf()
                "table-cell" -> cell = true
            }
        }, text = { if (accept) value.append(it) }, end = { tag ->
            when (tag) {
                "a" -> if (link.isNotEmpty() && value.length > span) marks.add(Mark(span, value.length, "a", link))
                "p", "h" -> {
                    if (!cell && value.isNotBlank()) out.add(Block(value.toString(), level, marks = marks.toList()))
                    accept = false
                    if (!cell) value.clear()
                    marks.clear()
                }
                "table-cell" -> { cell = false; if (row.size < 64) row.add(value.take(1024).toString()); value.clear() }
                "table-row" -> if (row.isNotEmpty() && rows.size < 150) rows.add(row)
                "table" -> if (rows.isNotEmpty()) {
                    if (name.isNotEmpty()) out.add(Block(name, level = 2))
                    val n = (MAX_CELLS - out.cells) / rows.maxOf { it.size }.coerceAtLeast(1)
                    out.add(Block(style = "table", table = rows.take(n)))
                    if (n < rows.size) out.limited = true
                }
            }
        })
    }

    private fun book(pkg: PackageReader, out: Output) {
        var opf = ""
        parse(pkg, "META-INF/container.xml", start = { tag, attrs ->
            if (tag == "rootfile" && opf.isEmpty()) opf = attrs.value("full-path")
        })
        val manifest = mutableMapOf<String, String>()
        val spine = mutableListOf<String>()
        val base = opf.split('/').dropLast(1)
        parse(pkg, opf, start = { tag, attrs ->
            if (tag == "item") {
                val target = Links.classify(attrs.value("href")) as? LinkTarget.Local
                val entry = target?.let { Links.resolve(base, it.path)?.joinToString("/") }
                if (entry != null && entry in pkg.names) manifest[attrs.value("id")] = entry
            }
            if (tag == "itemref") spine.add(attrs.value("idref"))
        })
        val chapters = spine.mapNotNull { manifest[it] }
        for ((index, path) in chapters.withIndex()) {
            if (out.full()) break
            val html = pkg.bytes(path, 2_000_000).toString(Charsets.UTF_8)
            val content = Markup.parse(html, Kind.HTML)
            val id = "chapter-$index"
            for ((i, b) in content.blocks.withIndex()) {
                fun chapterLink(mark: Mark): Mark {
                    if (mark.type != "a") return mark
                    val target = Links.classify(mark.link) as? LinkTarget.Local ?: return mark
                    val dest = Links.resolve(path.split('/').dropLast(1), target.path)?.joinToString("/")
                    return if (dest != null && dest in chapters) mark.copy(link = "#chapter-" + chapters.indexOf(dest)) else mark
                }
                val picture = b.image?.let { pic ->
                    val local = Links.classify(pic.source) as? LinkTarget.Local
                    if (local == null) pic else {
                        // A relative path in an EPUB can only name a member of that same book.
                        val member = Links.resolve(path.split('/').dropLast(1), local.path)?.joinToString("/")
                        pic.copy(member = member?.takeIf { it in pkg.names }.orEmpty())
                    }
                }
                out.add(b.copy(id = if (i == 0) id else b.id, marks = b.marks.map(::chapterLink),
                    tableLinks = b.tableLinks.mapValues { it.value.map(::chapterLink) }, image = picture))
            }
        }
    }
}
