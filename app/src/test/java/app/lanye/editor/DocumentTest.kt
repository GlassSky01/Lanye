package app.lanye.editor

import app.lanye.editor.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentTest {
    @Test fun logPagesPreferCompleteLinesAndPreserveInlineBom() {
        val source = "2026-12-01 阅读日志\n".repeat(40)
        for (charset in listOf("GB18030", "UTF-8", "UTF-16LE", "UTF-16BE")) {
            for (eol in Eol.entries) {
                val bytes = TextCodec.encode(source, TextFormat(charset, false, eol))
                val first = TextPages.decode(bytes, charset = charset, pageBytes = 163)
                assertTrue(first.content.text.endsWith("\n"))
                val next = TextPages.read(ByteArrayInputStream(bytes), first.next!!, charset, 163)
                assertTrue(next.content.text.startsWith("2026-12-01"))
            }
        }
        val bytes = ("1234567\n\ufeff新段").toByteArray()
        val second = TextPages.read(ByteArrayInputStream(bytes), 8, "UTF-8", 16)
        assertEquals("\ufeff新段", second.content.text)
    }

    @Test fun pageBoundariesPreserveEveryCharacterAndNewline() {
        val source = ("蓝页 / 阅读\n文本内容\nabcdefghij\n").repeat(12)
        for (charset in listOf("GB18030", "UTF-8", "UTF-16LE", "UTF-16BE")) {
            val expected = TextCodec.encode(source, TextFormat(charset, charset.startsWith("UTF"), Eol.CRLF))
            for (limit in 11..25) {
                val joined = StringBuilder()
                var offset = 0L
                do {
                    val page = TextPages.read(ByteArrayInputStream(expected), offset, charset, limit)
                    joined.append(page.content.text)
                    offset = page.next ?: break
                    assertTrue(offset > page.start)
                } while (true)
                assertEquals("$charset / $limit", source, joined.toString())
            }
        }
    }
    @Test fun conventionalPdfLinksHaveCorrectScreenCoordinates() {
        val links = PdfLinks.read(Fixture.testPdf(), 2).getValue(0)
        assertEquals(4, links.size)
        assertEquals("https://example.org/", links[0].target)
        assertEquals(3, links.count { it.target == "#page=2" })
        assertEquals(0.4f, links[1].top, .001f)
        assertEquals(0.8f, links[3].top, .001f)
    }
    private fun <T> withZip(files: Map<String, String>, test: (PackageReader) -> T): T {
        val file = File.createTempFile("package", ".zip")
        try {
            ZipOutputStream(file.outputStream()).use { z ->
                for ((name, text) in files) {
                    z.putNextEntry(ZipEntry(name))
                    z.write(text.toByteArray())
                    z.closeEntry()
                }
            }
            return PackageReader.open(file, test)
        } finally { file.delete() }
    }

    @Test fun archiveBoundsAndTraversal() {
        val items = mapOf("docs/a.md" to "正常", "../skip" to "skip", "folder/../x" to "skip", "/absolute" to "skip")
        withZip(items) { pkg ->
            assertEquals(listOf("docs/a.md"), pkg.names.toList())
            assertEquals("正常", pkg.bytes("docs/a.md").toString(Charsets.UTF_8))
            assertThrows(UserError::class.java) { pkg.bytes("docs/a.md", 2) }
        }
        val source = ByteArray(300_000)
        assertThrows(UserError::class.java) { ByteArrayInputStream(source).bounded(100) }
        assertEquals(100, ByteArrayInputStream(source).bounded(100, true).size)
    }

    @Test fun nativeReadingContainsFormattedLinksAndNoActiveContent() {
        val html = "<h1 id='go'>中文</h1><script>bad()</script><p>下一页 <a href='../a.md'>点击</a></p>" +
            "<style>hidden</style><img alt='示例' src='https://example.org/image.jpg'>"
        val result = Markup.parse(html, Kind.HTML)
        assertEquals("go", result.blocks.first().id)
        assertEquals(listOf("../a.md", "https://example.org/image.jpg"), result.links())
        assertEquals(Illustration("https://example.org/image.jpg", "示例"), result.blocks.last().image)
        assertFalse(result.blocks.any { it.text.contains("bad()") || it.text.contains("hidden") })
        val md = Markup.parse("# 一节\n\n[本地](notes/%E4%BD%A0.md#L2) **粗体**\n\n|列名|列二|\n|---|---|\n|甲|乙|", Kind.MARKDOWN)
        assertEquals(1, md.blocks[0].level)
        assertTrue(md.blocks[1].marks.any { it.type == "strong" })
        assertTrue(md.blocks[1].marks.any { it.link == "notes/%E4%BD%A0.md#L2" })
        assertEquals("乙", md.blocks.last().table[1][1])
    }

    @Test fun bookPicturesStayInsideTheirArchive() {
        val parts = mapOf(
            "META-INF/container.xml" to "<container><rootfile full-path='doc/book.opf'/></container>",
            "doc/book.opf" to "<package><item id='one' href='text/one.xhtml'/><itemref idref='one'/></package>",
            "doc/text/one.xhtml" to "<h1>图册</h1><img src='../images/a.png'><img src='../../../outside.png'>",
            "doc/images/a.png" to "test"
        )
        val images = withZip(parts, Office::read).blocks.mapNotNull { it.image }
        assertEquals(PictureSource.Member("doc/images/a.png"), PictureSource.parse(images.first()))
        assertThrows(UserError::class.java) { PictureSource.parse(images.last()) }
    }

    @Test fun officeRelationshipIsOnlyALink() {
        val word = """<w:document xmlns:w="w" xmlns:r="r">
          <w:p><w:pStyle w:val="Heading1"/><w:r><w:t>标题</w:t></w:r></w:p>
          <w:p><w:hyperlink r:id="L1"><w:r><w:t>网页</w:t></w:r></w:hyperlink></w:p>
          </w:document>"""
        val rels = """<Relationships><Relationship Id="L1" Target="https://example.org/one"/></Relationships>"""
        val blocks = withZip(mapOf("word/document.xml" to word, "word/_rels/document.xml.rels" to rels), Office::read).blocks
        assertEquals(1, blocks.first().level)
        assertEquals("https://example.org/one", blocks[1].marks.single().link)
        val declaration = """<!DOCTYPE doc [<!ENTITY data "example">]><doc><p>&data;</p></doc>"""
        assertThrows(UserError::class.java) { withZip(mapOf("word/document.xml" to declaration), Office::read) }
    }

    @Test fun sheetNamesSparseCellsSharedStringsAndCachedNumbers() {
        val parts = mapOf(
            "xl/workbook.xml" to """<workbook><sheet name="计划" id="s"/></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<rels><Relationship Id="s" Target="/xl/worksheets/sheet7.xml"/></rels>""",
            "xl/sharedStrings.xml" to "<sst><si><t>工作</t></si></sst>",
            "xl/worksheets/sheet7.xml" to """<worksheet><row><c r="A1" t="s"><v>0</v></c><c r="C1"><f>3+1</f><v>4</v></c></row></worksheet>"""
        )
        val blocks = withZip(parts, Office::read).blocks
        assertEquals("计划", blocks[0].text)
        assertEquals(listOf("工作", "", "4"), blocks[1].table.single())
    }

    @Test fun lineNumbersAndHighlightingArePure() {
        val data = "第一行\n\nabc\n"
        val index = LineIndex(data)
        assertEquals(4, index.count)
        assertEquals(4, index.number(data.length))
        assertEquals(3, index.number(data.indexOf('b')))
        assertEquals(data.indexOf('a'), index.offset(3))
        val json = """{"name":"a","ok":true,"count":42}"""
        val tokens = Highlight.scan(json, Kind.JSON, "json")
        assertEquals(3, tokens.count { it.tone == Highlight.Tone.NAME })
        assertTrue(tokens.any { it.tone == Highlight.Tone.NUMBER && json.substring(it.from, it.to) == "42" })
    }

    @Test(timeout = 5000) fun longNonLinksAndDamagedPdfStayBounded() {
        assertTrue(Links.find("x".repeat(200_000)).isEmpty())
        assertTrue(PdfLinks.read("%PDF-1.7\nstartxref\n0\n%%EOF".toByteArray(), 1).isEmpty())
        assertTrue(PdfLinks.read("%PDF-1.4\nxref\n0 9999999\nstartxref\n9".toByteArray(), 1).isEmpty())
    }
}
