package app.lanye.editor

import app.lanye.editor.core.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.Charset

class CoreTest {
    @Test fun encodingsAndEndings() {
        for (charset in listOf("UTF-8", "UTF-16LE", "UTF-16BE", "GB18030")) {
            for (sep in listOf("\n", "\r", "\r\n")) {
                val fmt = TextFormat(charset, charset.startsWith("UTF"), Eol.entries.first { it.seq == sep })
                val bytes = TextCodec.encode("蓝页\n第二行\n", fmt)
                val d = TextCodec.decode(bytes)
                assertEquals("蓝页\n第二行\n", d.text)
                assertEquals(fmt, d.format)
                assertArrayEquals(bytes, TextCodec.encode(d.text, d.format))
            }
        }
        val mixed = "甲\r\n乙\n丙\r".toByteArray()
        val d = TextCodec.decode(mixed)
        assertNotNull(d.format.mixed)
        assertEquals("甲\n乙\n丙\n", d.text)
        assertArrayEquals(mixed, TextCodec.encode(d.text, d.format))
        assertEquals("中文", TextCodec.decode("中文".toByteArray(Charset.forName("GBK"))).text)
    }

    @Test fun binaryAndLossyEncodingAreRejected() {
        assertThrows(BinaryFile::class.java) { TextCodec.decode(byteArrayOf(0, 0, 0, 0, 42)) }
        assertThrows(UserError::class.java) { TextCodec.encode("中", TextFormat("windows-1252")) }
        assertThrows(UserError::class.java) { TextCodec.decode(byteArrayOf(-1), "UTF-8") }
        assertEquals("前缀", TextCodec.decode("前缀啊".toByteArray().copyOf(8), partial = true).text)
    }

    @Test fun jsonDoesNotLoseInformation() {
        val json = """{"n":-1.2345678901234567890e+24,"n":123456789012345678912345,"str":"\u0041\"","a":[true,false,null,{},[]]}"""
        assertEquals(json, JsonTools.format(JsonTools.format(json), compact = true))
        assertEquals("{\n  \"a\": [\n    1\n  ]\n}", JsonTools.format("{\"a\":[1]}"))
        for (bad in listOf("01", "1.", "1e", "[1,]", "true false", "{a:1}", "\"\\uDZZZ\"", "[".repeat(150))) {
            assertThrows(JsonTools.Syntax::class.java) { JsonTools.format(bad) }
        }
        val e = assertThrows(JsonTools.Syntax::class.java) { JsonTools.format("{\n  \"a\": ]\n}") }
        assertEquals(2, e.line)
        assertEquals(8, e.column)
    }

    @Test fun csvPreservesOtherFields() {
        val source = "名称,备注,价钱\n\"蓝页\",\"第一行\n第二行\"\"!\",2.00\n测试,,\n"
        val t = Delimited.parse(source, ',')
        assertEquals(3, t.rows.size)
        assertEquals(3, t.columns)
        assertEquals("第一行\n第二行\"!", t.rows[1][1].text)
        assertEquals(source.replace("2.00", "\"3,20\""), t.edit(1, 2, "3,20"))
        assertEquals("AA", Delimited.columnName(26))
        assertEquals("ZZ", Delimited.columnName(701))
        assertEquals(';', Delimited.detect("\"a,b\";c", "csv"))
        assertEquals('\t', Delimited.detect("a,b", "tsv"))
        assertThrows(UserError::class.java) { Delimited.parse("a,\"b", ',') }
        assertEquals("a,b,c\nd,,x", Delimited.parse("a,b,c\nd", ',').edit(1, 2, "x"))
        assertEquals("a,b,c,\nd,,,", Delimited.parse("a,b,c\nd", ',').addColumn())
        assertEquals("a,b\n,\n", Delimited.parse("a,b\n", ',').addRow())
    }

    @Test fun linksAreScoped() {
        assertEquals(LinkTarget.Local("笔记/a+b.md", "图例"), Links.classify("笔记/a+b.md#%E5%9B%BE%E4%BE%8B"))
        assertEquals(LinkTarget.Section("内链"), Links.classify("#内链"))
        assertEquals(listOf("b.md"), Links.resolve(listOf("docs"), "../b.md"))
        assertNull(Links.resolve(emptyList(), "../secret"))
        val encoded = Links.classify("%2e%2e/%2e%2e/file.txt") as LinkTarget.Local
        assertNull(Links.resolve(listOf("a"), encoded.path))
        assertEquals("example.org", (Links.classify("https://example.org/path?x=1#test") as LinkTarget.External).host)
        assertEquals("https://www.example.com", (Links.classify("www.example.com") as LinkTarget.External).url)
        assertTrue(Links.classify("https://例子.中国/文件") is LinkTarget.External)
        for (s in listOf("content://x/doc", "intent://test", "javascript:alert(1)", "data:text/plain,123",
            "https://a.org@b.org", "https://example.org\\@example.com/", "https://a.org%2Ffake",
            "//example.org/abc", "invalid%xx", "tel:*123#", "file://elsewhere/file", "https:\n//host", "a%00b")) {
            assertTrue(s, Links.classify(s) is LinkTarget.Blocked)
        }
        assertEquals(listOf("https://example.org/a", "../资料/一.md", "mailto:a@b.com"),
            Links.find("请看 https://example.org/a。 ../资料/一.md 和 a@b.com").map { it.href })
        assertEquals(4, Links.lineOffset("a\nb\nc\n", 3))
    }

    @Test fun historyMergesTypingAndDropsRedoBranch() {
        val h = History()
        h.record(0, "", "a", 0)
        h.record(1, "", "b", 50)
        assertEquals("ab", h.undo()?.old)
        assertEquals("ab", h.redo()?.new)
        h.separate()
        h.record(2, "", "c", 100)
        assertEquals("c", h.undo()?.old)
        h.record(2, "", "d", 200)
        assertFalse(h.canRedo)
    }

    @Test fun typesHandleUnreliableMime() {
        assertEquals(Kind.CODE, Formats.of("Main.KT", "text/plain"))
        assertEquals(Kind.JSON, Formats.of("test.JSON", null))
        assertEquals(Kind.TABLE, Formats.of("表格", "text/csv"))
        assertEquals(Kind.IMAGE, Formats.signature(byteArrayOf(-119, 80, 78, 71)))
        assertEquals(Kind.BINARY, Formats.of("app.exe"))
        assertEquals("a.exe", displayName("a\u202e.exe"))
    }
}
