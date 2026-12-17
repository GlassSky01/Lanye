package app.lanye.editor

import app.lanye.editor.core.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.InterruptedIOException
import java.net.InetAddress

class IllustrationTest {
    @Test fun markdownLinkedReferenceAndHtmlImages() {
        val doc = Markup.parse("""[![图][id]](chapter.md)

[id]: https://img.example.org/one.png?x=1&y=2

<img alt="二" src="//img.example.org/two.jpg" width="120">

![三](<相册/本 地.png>)
""", Kind.MARKDOWN)
        val pictures = doc.blocks.mapNotNull { it.image }
        assertEquals(3, pictures.size)
        assertEquals(Illustration("https://img.example.org/one.png?x=1&y=2", "图", "chapter.md"), pictures[0])
        assertEquals("https://img.example.org/two.jpg", pictures[1].source)
        assertEquals(120, pictures[1].width)
        assertEquals(PictureSource.Local("相册/本 地.png"), PictureSource.parse(pictures[2]))
        assertTrue("chapter.md" in doc.links())
    }

    @Test fun textOnBothSidesKeepsMarksAndNoScriptIsRead() {
        val doc = Markup.parse("""<p id="top"><strong>一 <img src="a.png"> 二</strong></p>
            <script>bad()</script><style>unsafe</style><div hidden><img src="secret.png"></div>
            <img hidden src="hide.png"><pre>&lt;img src="sample.png"&gt;</pre>""", Kind.HTML)
        assertEquals(listOf("一", "", "二", "<img src=\"sample.png\">"), doc.blocks.map { it.text })
        assertEquals(listOf(Mark(0, 1, "strong")), doc.blocks[0].marks)
        assertEquals(doc.blocks[0].marks, doc.blocks[2].marks)
        assertEquals(listOf("top", "", "", ""), doc.blocks.map { it.id })
        assertEquals(listOf("a.png"), doc.links())
        assertTrue(Markup.parse("~~~\n<img src='a'>\n~~~\n", Kind.MARKDOWN).blocks.none { it.image != null })
        val inline = Markup.parse("<img src='data:image/png;base64,YWJj'>", Kind.HTML)
        assertTrue(inline.links().isEmpty())
        assertArrayEquals("abc".toByteArray(), (PictureSource.parse(inline.blocks.single().image!!) as PictureSource.Embedded).bytes())
    }

    @Test fun rejectUnsafeAddresses() {
        for (s in listOf("http://example.org/a", "https://u:p@example.org/", "https://localhost/",
                "https://127.0.0.1/a", "https://[::1]/a", "https://printer.local/a", "content://mine/a",
                "intent:bad", "data:text/html;base64,YWJj", "file://other/abc")) {
            assertThrows(s, UserError::class.java) { PictureSource.parse(Illustration(s)) }
        }
        listOf("0.0.0.0", "127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.169.254",
            "100.64.2.1", "255.255.255.255", "224.1.1.1", "::", "::1", "fe80::123", "fc00::123",
            "2001:db8::2", "::ffff:127.0.0.1").forEach {
            assertFalse(it, ImageNetwork.publicAddress(InetAddress.getByName(it)))
        }
        assertTrue(ImageNetwork.publicAddress(InetAddress.getByName("1.1.1.1")))
        assertTrue(ImageNetwork.publicAddress(InetAddress.getByName("2606:4700:4700::1111")))
    }

    private val remote = PictureSource.parse(Illustration("https://img.example.org/one?q=a#frag")) as PictureSource.Remote
    private fun fake(response: (Request, Response.Builder) -> Unit): PictureDownload {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val r = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("pixels".toResponseBody("image/png".toMediaType()))
            response(request, r)
            r.build()
        }.build()
        return PictureDownload(client)
    }

    @Test fun redirectsAreValidatedAndNoDocumentHeadersAreSent() {
        val visits = mutableListOf<String>()
        val bytes = fake { req, reply ->
            assertEquals("GET", req.method)
            assertNull(req.body)
            assertNull(req.header("Referer"))
            assertNull(req.header("Cookie"))
            assertNull(req.header("Authorization"))
            visits.add(req.url.toString())
            if (visits.size == 1) reply.code(302).header("Location", "/two")
        }.fetch(remote)
        assertEquals(listOf("https://img.example.org/one?q=a", "https://img.example.org/two"), visits)
        assertEquals("pixels", String(bytes))
        for (target in listOf("http://example.org/other", "https://127.0.0.1/other", "//user@example.org/",
                "javascript:bad()", "/cycle")) {
            var count = 0
            val fetch = fake { _, reply -> count++; reply.code(301).header("Location", target) }
            assertThrows(UserError::class.java) { fetch.fetch(remote) }
            assertEquals(if (target == "/cycle") 4 else 1, count)
        }
    }

    @Test fun errorsCancellationAndBounds() {
        assertThrows(UserError::class.java) { fake { _, reply -> reply.code(403) }.fetch(remote) }
        assertThrows(UserError::class.java) {
            fake { _, reply -> reply.body("<script>".toResponseBody("text/html".toMediaType())) }.fetch(remote)
        }
        assertThrows(UserError::class.java) { fake { _, _ -> }.fetch(remote, ImageQuota(5)) }
        val quota = ImageQuota(30, 1)
        val loader = fake { _, _ -> }
        loader.fetch(remote, quota)
        assertThrows(UserError::class.java) { loader.fetch(remote, quota) }
        loader.cancel()
        assertThrows(InterruptedIOException::class.java) { loader.fetch(remote) }
    }
}
