package app.lanye.editor

import app.lanye.editor.core.*
import app.lanye.editor.core.Highlight.Tone
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class ReadingLayoutTest {
    @Test fun tableLabelsAndPlainLinksKeepTheCorrectTargets() {
        val md = """
            | 文件 | 参考 |
            | --- | --- |
            | 查看 [下一篇](other.md#list) 和 [源码](demo.kt#L4) | https://example.org/page |
            | ![图](images/a.png) | `archive.zip` |
        """.trimIndent()
        val page = Markup.parse(md, Kind.MARKDOWN)
        val table = page.blocks.first()
        assertEquals("查看 下一篇 和 源码", table.table[1][0])
        val links = table.tableLinks.getValue(1 to 0)
        assertEquals(listOf("下一篇", "源码"), links.map { table.table[1][0].substring(it.start, it.end) })
        assertEquals(listOf("other.md#list", "demo.kt#L4", "https://example.org/page", "images/a.png"), page.links())
        assertEquals("", table.table[2][0])
        val html = Markup.parse("<table><tr><td><a href='#id'><b>详情</b></a></td></tr></table>", Kind.HTML)
        assertEquals(listOf("#id"), html.links())
    }

    private fun tokens(code: String, language: String, kind: Kind = Kind.CODE) =
        Highlight.scan(code, kind, language).map { code.substring(it.from, it.to) to it.tone }

    @Test fun languageAndExactTextSurviveMarkdownAndInertHtml() {
        val text = "    val x = 1 < 2 && 3 > 1\n\tprintln(\"🪶\")  \n"
        val md = "~~~Kotlin info\n$text\n~~~\n\n~~~json\n{\"页\": 42}\n~~~"
        val reading = Markup.parse(md, Kind.MARKDOWN).highlighted(Kind.MARKDOWN, "md")
        val (first, second) = reading.blocks
        assertEquals("kotlin", first.language)
        assertEquals(text, first.text)
        assertEquals("json", second.language)
        assertTrue(first.tokens.any { it.tone == Tone.FUNCTION && first.text.substring(it.from, it.to) == "println" })
        assertTrue(second.tokens.any { it.tone == Tone.NAME })
        val html = """<pre id="code" data-language="js"><code class="highlight lang-python"># 备注
print(&quot;&lt;img&gt;&quot;)
</code></pre>"""
        val block = Markup.parse(html, Kind.HTML).highlighted(Kind.HTML, "html").blocks.single()
        assertEquals("code", block.id)
        assertEquals("python", block.language)
        assertEquals("# 备注\nprint(\"<img>\")\n", block.text)
        assertEquals(Tone.COMMENT, block.tokens.first().tone)
        assertNull(block.image)
        assertEquals("js", Markup.parse("<pre data-lang='js'>z()</pre>", Kind.HTML).blocks.single().language)
    }

    @Test fun nestedCodeAndTablesStayInOrderWithoutFlattening() {
        val source = """
            > 看例子
            >
            > ~~~python
            > if ready:
            >     print(42)
            > ~~~
            >
            > 继续阅读

            - 列表中的代码

              ~~~json
              {"name": "a"}
              ~~~

              | 甲 | 乙 |
              | -- | -- |
              | 1 | 2 |
        """.trimIndent()
        val blocks = Markup.parse(source, Kind.MARKDOWN).highlighted(Kind.MARKDOWN, "md").blocks
        assertEquals(listOf("quote", "code", "quote", "list", "code", "table"), blocks.map { it.style })
        assertEquals("if ready:\n    print(42)", blocks[1].text)
        assertEquals("python", blocks[1].language)
        assertEquals("继续阅读", blocks[2].text)
        assertTrue(blocks[3].text.startsWith("•"))
        assertTrue(blocks[4].tokens.any { it.tone == Tone.NAME })
        assertEquals("2", blocks.last().table[1][1])
    }

    @Test fun kotlinAndJsonSeparateRolesIncludingEscapedQuotes() {
        val kt = tokens("fun plan(pages: Int): String { val ok = 0xff; return user.title } // 计划", "kotlin")
        for ((word, tone) in listOf("fun" to Tone.KEYWORD, "plan" to Tone.FUNCTION, "pages" to Tone.NAME,
            "Int" to Tone.TYPE, "String" to Tone.TYPE, "ok" to Tone.NAME, "0xff" to Tone.NUMBER,
            "user" to null, "title" to Tone.NAME, "// 计划" to Tone.COMMENT)) {
            assertEquals(word, tone, kt.firstOrNull { it.first == word }?.second)
        }
        val text = """{"ok":true, "key\"x": "text", "score":-1.2e+04, "items":null}"""
        val json = tokens(text, "json", Kind.JSON)
        assertTrue("\"key\\\"x\"" to Tone.NAME in json)
        assertTrue("\"text\"" to Tone.STRING in json)
        assertTrue("-1.2e+04" to Tone.NUMBER in json)
        assertEquals(listOf("true", "null"), json.filter { it.second == Tone.LITERAL }.map { it.first })
        val plain = Markup.plain(text)
        assertTrue(plain.blocks.single().tokens.isEmpty())
        assertEquals(Highlight.scan(text, Kind.JSON, "json"), plain.highlighted(Kind.JSON, "json").blocks.single().tokens)
    }

    @Test fun languagesAndOperatorsKeepTheirOwnCommentRules() {
        val py = tokens("def view():\n  n = 48 // 2 # floor\n  return '''# text\nlong'''", "python")
        assertTrue("view" to Tone.FUNCTION in py)
        assertTrue("2" to Tone.NUMBER in py)
        assertTrue("# floor" to Tone.COMMENT in py)
        assertTrue("'''# text\nlong'''" to Tone.STRING in py)
        val js = tokens("const link = \"https://example.org\"; item.open(7); /* done */", "JavaScript")
        assertTrue("\"https://example.org\"" to Tone.STRING in js)
        assertTrue("open" to Tone.FUNCTION in js)
        assertTrue("/* done */" to Tone.COMMENT in js)
        val sql = tokens("Select name FROM books where id = 7 -- 限定", "sql")
        assertEquals(3, sql.count { it.second == Tone.KEYWORD })
        assertTrue("-- 限定" to Tone.COMMENT in sql)
        val html = tokens("<!-- x --><my-tag data-id=\"123\">return</my-tag>", "html")
        assertEquals(2, html.count { it == "my-tag" to Tone.TAG })
        assertTrue("data-id" to Tone.NAME in html)
        assertFalse(html.any { it.first == "return" })
        assertTrue(tokens("fun fake()", "plaintext").isEmpty())
        assertTrue("key" to Tone.NAME in tokens("key: value # 注解", "yaml"))
    }

    @Test fun editorFencesRetainDocumentOffsetsAndUnclosedCode() {
        val raw = "# A\n\n  ~~~~py\n  print('hi') # ok\n  ~~~\n  ~~~~\n\n\u0060\u0060\u0060json\n{\"键\": 123}\n"
        val spans = tokens(raw, "md", Kind.MARKDOWN)
        assertTrue("print" to Tone.FUNCTION in spans)
        assertTrue("# ok" to Tone.COMMENT in spans)
        assertTrue("\"键\"" to Tone.NAME in spans)
        assertTrue("123" to Tone.NUMBER in spans)
        assertFalse(spans.any { it.first == "~~~" })
    }

    @Test(timeout = 5000) fun unfinishedStringsAndManyBlocksStayBounded() {
        val malformed = "\"\\end" + "x".repeat(150_000)
        assertEquals(malformed.length, Highlight.scan(malformed, Kind.CODE, "kt").single().to)
        assertTrue(Highlight.scan("{}".repeat(110_000), Kind.CODE, "js").isEmpty())
        val content = Reading(List(100) { Block("val a = 3".repeat(90), style = "code") })
        assertEquals(Highlight.MAX_SPANS, content.highlighted(Kind.MARKDOWN, "md").blocks.sumOf { it.tokens.size })
        val random = Random(6321)
        val letters = "{}[]#01234?/\\@ ,\"'<:>!-_$\n\t漢字"
        repeat(200) {
            val source = buildString { repeat(500) { append(letters.random(random)) } }
            val spans = Highlight.scan(source, Kind.CODE, listOf("py", "kt", "html", "sql").random(random))
            assertTrue(spans.all { it.from >= 0 && it.to in (it.from + 1)..source.length })
            assertTrue(spans.zipWithNext().all { it.first.to <= it.second.from })
        }
    }

    @Test fun compactWrappingAndOverflowRespectEveryPixel() {
        val min = intArrayOf(48, 90, 90)
        val ideal = intArrayOf(48, 100, 402)
        assertArrayEquals(intArrayOf(48, 100, 181), TableWidths.allocate(227, min, ideal, 256))
        assertArrayEquals(min, TableWidths.allocate(228, min, ideal, 256))
        val fitted = TableWidths.allocate(320, min, ideal, 256)
        assertEquals(320, fitted.sum())
        assertEquals(48, fitted[0])
        assertTrue(fitted[2] > fitted[1])
        assertEquals(800, TableWidths.allocate(800, min, ideal, 256).sum())
        assertEquals(72, TableWidths.allocate(72, intArrayOf(90), intArrayOf(600), 256).single())
    }

    @Test fun manyViewportsAndColumnsDoNotCausePhantomScrollbars() {
        val random = Random(73)
        repeat(3000) {
            val count = random.nextInt(2, 65)
            val min = IntArray(count) { random.nextInt(42, 148) }
            val preferred = IntArray(count) { min[it] + random.nextInt(0, 1400) }
            val space = random.nextInt(180, 7200)
            val widths = TableWidths.allocate(space, min, preferred, 360)
            assertTrue(widths.indices.all { widths[it] >= min[it] })
            if (min.sum() <= space) assertEquals(space, widths.sum()) else assertTrue(widths.sum() > space)
        }
    }

    @Test fun scrollTrackReachesBothEndsAndScalesWithContent() {
        val track = ScrollTrack(40)
        track.size(420, 420, 400)
        assertEquals(400, track.thumb)
        track.size(420, 840, 400)
        assertEquals(200, track.thumb)
        assertEquals(0, track.offset(-500f))
        assertEquals(420, track.offset(1000f))
        for (x in 0..420) assertEquals(x, track.offset(track.left(x)))
        track.size(420, 80_000, 400)
        assertEquals(40, track.thumb)
    }
}
