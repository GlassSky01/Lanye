package app.lanye.editor

import android.app.Activity
import android.app.Instrumentation
import android.content.*
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.*
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import android.widget.ImageView
import app.lanye.editor.core.*
import app.lanye.editor.data.Document
import app.lanye.editor.data.Draft
import app.lanye.editor.data.ReadingPoint
import app.lanye.editor.ui.Reader
import app.lanye.editor.ui.SourceEdit
import app.lanye.editor.ui.DocumentScreen
import app.lanye.editor.ui.Paper
import app.lanye.editor.ui.TextSource
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Local emulator checks. Image responses are synthetic and never use the network. */
class DeviceChecks : Instrumentation() {
    private val report = StringBuilder()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = runCatching {
            check(targetContext.packageName.endsWith(".debug"))
            drafts()
            pdf()
            samples()
            report.appendLine("LANYE_CHECKS_PASSED")
        }
        result.exceptionOrNull()?.let { report.appendLine(it.stackTraceToString()) }
        val code = if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED
        finish(code, Bundle().apply { putString("stream", "\n$report") })
    }

    private fun drafts() {
        val drafts = (targetContext.applicationContext as Lanye).drafts
        val id = TextCodec.hash(java.util.UUID.randomUUID().toString().toByteArray())
        val source = Draft(id, Document.new("qa-draft.txt"), "蓝页\n草稿", TextFormat("UTF-8", true, Eol.CRLF), null, 1)
        try {
            drafts.update(source) {}
            check(drafts.read(id) == source)
            drafts.update(source.copy(text = "更新")) {}
            check(drafts.read(id).text == "更新")
        } finally { drafts.delete(id) }
        check(drafts.list().none { it.first == id })
        report.appendLine("OK  Draft save, immediate reopen, replacement and deletion")
    }

    private fun pdf() {
        val ready = CountDownLatch(1)
        var pdf: IPdf? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                pdf = IPdf.Stub.asInterface(binder)
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        val input = File.createTempFile("qa-", ".pdf", targetContext.cacheDir)
        val output = File.createTempFile("qa-", ".png", targetContext.cacheDir)
        input.writeBytes(Fixture.testPdf())
        check(targetContext.bindService(Intent(targetContext, PdfService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            check(ready.await(15, TimeUnit.SECONDS))
            val api = checkNotNull(pdf)
            val count = ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY).use { api.open(it) }
            check(count == 2)
            val meta = ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_WRITE_ONLY).use { api.page(0, 800, it) }
            check(output.length() > 1000)
            report.appendLine("OK  Two-page PDF opened and first page rendered through isolated service")
            val links = meta.getStringArrayList("links").orEmpty()
            val rects = checkNotNull(meta.getFloatArray("bounds"))
            check(links.contains("https://example.org/"))
            check(links.contains("#page=2"))
            check(rects.size == links.size * 4 && rects.all { it in 0f..1f })
            report.appendLine("OK  PDF external and local destinations with page-relative bounds")
        } finally {
            targetContext.unbindService(connection)
            input.delete()
            output.delete()
        }
    }

    private fun samples() {
        val start = Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = startActivitySync(start) as MainActivity
        fun list(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(list(view.getChildAt(i)))
        }
        fun onScreen(found: (List<View>) -> Boolean, next: (List<View>) -> Unit) {
            val deadline = SystemClock.uptimeMillis() + 10000
            while (SystemClock.uptimeMillis() < deadline) {
                var matched = false
                runOnMainSync {
                    val views = list(activity.screen).toList()
                    if (found(views)) { matched = true; next(views) }
                }
                if (matched) return
                SystemClock.sleep(75)
            }
            error("View did not appear")
        }
        try {
            runOnMainSync { activity.open(Document.demo(Document.demos[0]), preview = true) }
            var originalHeight = 0
            onScreen({ list -> list.any { it is Reader && it.height > 0 } }) { views ->
                val title = views.filterIsInstance<TextView>().first { it.text.toString() == "你好，蓝页" }
                check(title.currentTextColor == Paper.title)
                val blocks = views.filterIsInstance<Reader>().first().reading.blocks
                check(blocks.any { it.table.size >= 3 })
                check(blocks.flatMap { it.marks }.any { it.link.endsWith(".csv") })
                report.appendLine("OK  Markdown heading, links and table")
                val reader = views.filterIsInstance<Reader>().single()
                originalHeight = reader.height
                reader.scrollTo(0, 84)
                views.first { it.contentDescription == "清屏阅读" && it.isShown }.performClick()
            }
            onScreen({ views -> views.any { it is Reader && it.height > originalHeight } }) { views ->
                check(views.none { it.isShown && it.contentDescription in listOf("保存", "清屏阅读", "返回") })
                check(views.filterIsInstance<Reader>().single().scrollY == 84)
            }
            waitForIdleSync()
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            onScreen({ views -> views.any { it.isShown && it.contentDescription == "清屏阅读" } }) { views ->
                check(views.filterIsInstance<Reader>().single().scrollY == 84)
                report.appendLine("OK  Neutral heading, clear reading hides chrome, Back restores position")
            }
            illustrations(activity, ::onScreen)
            runOnMainSync { activity.open(Document.new("embedded.html"), preview = true) }
            onScreen({ views -> views.any { it is Reader && it.isShown } }) {
                val raw = "<h1>内嵌</h1><img alt='内嵌位图' src='data:image/png;base64," +
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=" +
                    "' data-description='" + "a".repeat(225_000) + "'>"
                (activity.screen as DocumentScreen).replaceText(TextSource(Decoded(raw, TextFormat()), null))
            }
            onScreen({ views -> views.any { it.isShown && it.contentDescription == "内嵌位图，点按放大" } }) { views ->
                check(views.none { it is SourceEdit })
                views.filterIsInstance<TextView>().first { it.text.toString() == "编辑" }.let { (it.parent as View).performClick() }
            }
            onScreen({ views -> views.any { it is SourceEdit && it.width > 0 } }) { views ->
                val edit = views.filterIsInstance<SourceEdit>().single()
                check(edit.length() > 225_000 && edit.text.endsWith("'>"))
                report.appendLine("OK  Embedded bitmap and long HTML source open without hidden editor layout")
            }
            runOnMainSync {
                activity.open(Document.demo(Document.demos[3]), "L4")
            }
            onScreen({ views -> views.any { it is SourceEdit } }) { views ->
                val editor = views.filterIsInstance<SourceEdit>().single()
                check(editor.lines.number(editor.selectionStart) == 4)
                report.appendLine("OK  Local code line anchor")
                val before = editor.text.toString()
                editor.text.append("\n// Test")
                views.first { it.contentDescription == "撤销" }.performClick()
                check(editor.text.toString() == before)
                views.first { it.contentDescription == "重做" }.performClick()
                check(editor.text.endsWith("// Test"))
                views.first { it.contentDescription == "撤销" }.performClick()
                report.appendLine("OK  Android editor undo / redo")
                activity.open(Document.demo(Document.demos[1]))
            }
            onScreen({ views -> views.any { it.contentDescription?.startsWith("C3 ") == true } }) { views ->
                check(views.any { it.contentDescription?.startsWith("D5 ") == true && it.contentDescription.contains('\n') })
                views.first { it.contentDescription == "清屏阅读" }.performClick()
                check(views.none { it.isShown && it.contentDescription == "插入行或列" })
                check(!views.first { it.contentDescription?.startsWith("C3 ") == true }.isClickable)
                activity.back()
                check(views.first { it.contentDescription?.startsWith("C3 ") == true }.isClickable)
                report.appendLine("OK  CSV with multiline value")
            }
            externalLink(activity)
            runOnMainSync { activity.open(Document.demo(Document.demos[3]), preview = false) }
            onScreen({ views -> views.any { it is SourceEdit } }) { views ->
                views.filterIsInstance<SourceEdit>().single().text.append("\n// Unsaved")
            }
            waitForIdleSync()
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            dialogClick("保存修改", "取消")
            onScreen({ views -> views.any { it is SourceEdit } }) { views ->
                check(views.filterIsInstance<SourceEdit>().single().text.endsWith("// Unsaved"))
            }
            waitForIdleSync()
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            dialogClick("保存修改", "放弃修改")
            onScreen({ views -> views.any { it.contentDescription?.startsWith("C3 ") == true } }) {
                report.appendLine("OK  System back prompts for unsaved changes, cancel preserves edits, discard returns")
            }
        } finally { runOnMainSync { activity.finish() } }
    }

    private fun illustrations(activity: MainActivity,
                              waitFor: ((List<View>) -> Boolean, (List<View>) -> Unit) -> Unit) {
        val host = activity.screen as DocumentScreen
        val original = activity.library.remoteImages
        val count = AtomicInteger()
        val color = 0xFF396C51.toInt()
        val pixel = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        pixel.eraseColor(color)
        val png = ByteArrayOutputStream().also { pixel.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val fake = OkHttpClient.Builder().addInterceptor { chain ->
            count.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("OK").code(200)
                .body(png.toResponseBody("image/png".toMediaType())).build()
        }.build()
        val doc = Markup.parse("![试图](https://img.example.org/qa.png)\n\n![受限](http://example.org/a)", Kind.MARKDOWN)
        fun open(automatic: Boolean, reading: Reading = doc, point: ReadingPoint? = null) = runOnMainSync {
            activity.library.remoteImages = automatic
            if (host.childCount > 1) host.removeViewAt(1)
            host.getChildAt(0).visibility = View.GONE
            val view = Reader(host, reading, { PictureDownload(fake) }) {}
            view.restore(0, point)
            host.addView(view, -1, -1)
        }
        fun loaded() {
            waitFor({ views -> views.any { it.isShown && it.contentDescription == "试图，点按放大" && it.height > 0 } }) { views ->
                val image = views.filterIsInstance<ImageView>().first { it.isShown && it.drawable is BitmapDrawable }
                val draw = image.drawable as BitmapDrawable
                check(draw.bitmap.getPixel(0, 0) == color)
                check(draw.bitmap.width == 120 && draw.bitmap.height == 60)
            }
        }
        try {
            open(true)
            loaded()
            waitFor({ views -> views.any { it.isShown && it.contentDescription?.contains("仅加载 HTTPS") == true } }) {}
            check(count.get() == 1)
            open(false)
            waitFor({ views -> views.any { it.isShown && it.contentDescription?.contains("点按加载网络图片") == true } }) { views ->
                check(count.get() == 1)
                views.first { it.isShown && it.contentDescription?.contains("点按加载网络图片") == true }.performClick()
            }
            loaded()
            check(count.get() == 2)
            report.appendLine("OK  HTTPS image pixels, HTTP blocked, automatic loading disabled and manual retry")
            val album = Reading(List(25) { i -> Block(style = "image",
                image = Illustration("https://img.example.org/qa.png", "插图$i", width = 270)) })
            open(true, album)
            waitFor({ views -> views.any { it.isShown && it.contentDescription == "插图2，点按放大" } }) {
                val reader = host.getChildAt(1) as Reader
                val item = (reader.getChildAt(0) as ViewGroup).getChildAt(2)
                reader.scrollTo(0, item.top + 38)
            }
            waitForIdleSync()
            var saved: ReadingPoint? = null
            runOnMainSync { saved = (host.getChildAt(1) as Reader).point() }
            val point = checkNotNull(saved)
            check(point.index == 2 && point.offset == 38)
            open(true, album, ReadingPoint.parse(point.json()))
            waitFor({ views -> views.any { it.isShown && it.contentDescription == "插图2，点按放大" } }) {}
            waitForIdleSync()
            runOnMainSync {
                val restored = checkNotNull((host.getChildAt(1) as Reader).point())
                check(restored.index == point.index && restored.offset == point.offset)
            }
            report.appendLine("OK  Illustrated article resumes at the same image and local offset")
        } finally {
            runOnMainSync {
                if (host.childCount > 1) host.removeViewAt(1)
                host.getChildAt(0).visibility = View.VISIBLE
                activity.library.remoteImages = original
            }
        }
    }

    private fun dialogClick(message: String, action: String, before: () -> Unit = {}) {
        val automation = uiAutomation
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            val root = automation.rootInActiveWindow
            if (root != null && root.findAccessibilityNodeInfosByText(message).isNotEmpty()) {
                val button = root.findAccessibilityNodeInfosByText(action).firstOrNull()
                before()
                if (button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                    waitForIdleSync()
                    return
                }
            }
            SystemClock.sleep(100)
        }
        error("Dialog button missing: $action")
    }

    /** Intercept the OS handoff so a passing test never opens a real browser. */
    private fun externalLink(activity: MainActivity) {
        val url = "https://example.invalid/notes?q=blue#part"
        val received = java.util.concurrent.LinkedBlockingQueue<Intent>()
        val monitor = object : ActivityMonitor() {
            override fun onStartActivity(intent: Intent): ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                received.add(intent)
                return ActivityResult(Activity.RESULT_OK, null)
            }
        }
        addMonitor(monitor)
        try {
            runOnMainSync { activity.follow(Document.demo(Document.demos[0]), url) { error("Wrong link type") } }
            dialogClick("example.invalid", "继续") {
                check(received.isEmpty()) { "The browser was launched before confirmation" }
            }
            val intent = checkNotNull(received.poll(5, TimeUnit.SECONDS))
            check(intent.dataString == url && intent.hasCategory(Intent.CATEGORY_BROWSABLE))
            check(intent.clipData == null && intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0)
            report.appendLine("OK  Confirmed external link handed to ACTION_VIEW without file access")
        } finally { removeMonitor(monitor) }
    }
}
