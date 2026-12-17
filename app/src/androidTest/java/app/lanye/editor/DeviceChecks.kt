package app.lanye.editor

import android.app.Activity
import android.app.Instrumentation
import android.content.*
import android.os.*
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import app.lanye.editor.core.*
import app.lanye.editor.data.Document
import app.lanye.editor.data.Draft
import app.lanye.editor.ui.Reader
import app.lanye.editor.ui.SourceEdit
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Dependency-free, entirely local emulator checks. Uses only samples and its own scratch PDF. */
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
            if (Build.VERSION.SDK_INT >= 35) {
                val links = meta.getStringArrayList("links").orEmpty()
                val rects = meta.getFloatArray("bounds")
                report.appendLine("Test links: $links, rectangles: " + rects?.joinToString())
                check(links.contains("https://example.org/"))
                check(links.contains("#page=2"))
            }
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
            runOnMainSync { activity.open(Document.demo(Document.demos[0])) }
            onScreen({ list -> list.any { it is Reader } }) { views ->
                check(views.filterIsInstance<TextView>().any { it.text.contains("你好，蓝页") })
                val blocks = views.filterIsInstance<Reader>().first().reading.blocks
                check(blocks.any { it.table.size >= 3 })
                check(blocks.flatMap { it.marks }.any { it.link.endsWith(".csv") })
                report.appendLine("OK  Markdown heading, links and table")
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
                report.appendLine("OK  CSV with multiline value")
            }
            externalLink(activity)
        } finally { runOnMainSync { activity.finish() } }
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
            val automation = uiAutomation
            runOnMainSync { activity.follow(Document.demo(Document.demos[0]), url) { error("Wrong link type") } }
            val deadline = SystemClock.uptimeMillis() + 10000
            var confirmed = false
            while (SystemClock.uptimeMillis() < deadline) {
                val root = automation.rootInActiveWindow
                if (root != null && root.findAccessibilityNodeInfosByText("example.invalid").isNotEmpty()) {
                    val button = root.findAccessibilityNodeInfosByText("继续").firstOrNull()
                    check(received.isEmpty()) { "The browser was launched before confirmation" }
                    if (button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                        confirmed = true
                        break
                    }
                }
                SystemClock.sleep(100)
            }
            check(confirmed) { "Confirmation dialog missing" }
            val intent = checkNotNull(received.poll(5, TimeUnit.SECONDS))
            check(intent.dataString == url && intent.hasCategory(Intent.CATEGORY_BROWSABLE))
            check(intent.clipData == null && intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0)
            report.appendLine("OK  Confirmed external link handed to ACTION_VIEW without file access")
        } finally { removeMonitor(monitor) }
    }
}
