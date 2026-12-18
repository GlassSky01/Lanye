package app.lanye.editor

import android.app.Activity
import android.app.Instrumentation
import android.content.*
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.os.*
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import android.widget.ImageView
import app.lanye.editor.core.*
import app.lanye.editor.data.Document
import app.lanye.editor.data.Draft
import app.lanye.editor.data.ReadingPoint
import app.lanye.editor.ui.Reader
import app.lanye.editor.ui.ReadingMode
import app.lanye.editor.ui.ScrollWindow
import app.lanye.editor.ui.SyntaxToken
import app.lanye.editor.ui.Grid
import app.lanye.editor.ui.dp
import app.lanye.editor.ui.SourceEdit
import app.lanye.editor.ui.DocumentScreen
import app.lanye.editor.ui.Paper
import app.lanye.editor.ui.Pane
import app.lanye.editor.ui.TextSource
import app.lanye.editor.ui.ZoomImage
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

    // Let the instrumentation report include a failed UI assertion and its earlier checks.
    private fun onUiThread(block: () -> Unit) {
        var failure: Throwable? = null
        runOnMainSync { failure = runCatching(block).exceptionOrNull() }
        failure?.let { throw it }
    }

    private fun tapCell(activity: MainActivity, cell: View, x: Float = cell.width / 2f) {
        val pos = IntArray(2)
        cell.getLocationInWindow(pos)
        val t = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(t, t + action * 20, action,
                pos[0] + x, pos[1] + cell.height / 2f, 0)
            try { check(activity.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
    }

    /** Move past the platform drag threshold without a fling, or tap the noninteractive page margin. */
    private fun pageGesture(activity: MainActivity, view: View, distance: Int = 0, duration: Long = 100L) {
        val origin = IntArray(2)
        view.getLocationInWindow(origin)
        val x = origin[0] + activity.dp(6).toFloat()
        val y = origin[1] + view.height * .62f
        val down = SystemClock.uptimeMillis()
        fun dispatch(action: Int, elapsed: Long, at: Float) {
            val e = MotionEvent.obtain(down, down + elapsed, action, x, at, 0)
            try { check(activity.dispatchTouchEvent(e)) } finally { e.recycle() }
        }
        dispatch(MotionEvent.ACTION_DOWN, 0, y)
        if (distance == 0) dispatch(MotionEvent.ACTION_UP, duration, y)
        else {
            dispatch(MotionEvent.ACTION_MOVE, 18, y - distance / 3)
            dispatch(MotionEvent.ACTION_MOVE, 52, y - distance)
            dispatch(MotionEvent.ACTION_CANCEL, duration, y - distance)
        }
    }

    /** Feed a horizontal gesture to the page without invoking the host device's navigation. */
    private fun swipePage(activity: MainActivity, left: Int, distance: Int, multi: Boolean = false) {
        val down = SystemClock.uptimeMillis()
        val properties = Array(2) { MotionEvent.PointerProperties().apply {
            id = it
            toolType = MotionEvent.TOOL_TYPE_FINGER
        } }
        val points = Array(2) { index -> MotionEvent.PointerCoords().apply {
            x = activity.dp(left + index * 42).toFloat()
            y = activity.window.decorView.height * .7f
        } }
        fun send(action: Int, elapsed: Long, count: Int = 1) {
            val event = MotionEvent.obtain(down, down + elapsed, action, count, properties, points, 0, 0, 1f, 1f,
                0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { check(activity.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, 0)
        if (multi) send(MotionEvent.ACTION_POINTER_DOWN or second, 15, 2)
        points[0].x += activity.dp(distance).toFloat()
        send(MotionEvent.ACTION_MOVE, 60, if (multi) 2 else 1)
        if (multi) send(MotionEvent.ACTION_POINTER_UP or second, 90, 2)
        send(MotionEvent.ACTION_UP, 120)
    }

    @Suppress("DEPRECATION")
    private fun checkFloatingControls(activity: MainActivity, views: List<View>) {
        val window = activity.window.decorView
        val insets = requireNotNull(window.rootWindowInsets)
        val (head, foot) = if (Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            bars.top to bars.bottom
        } else maxOf(insets.stableInsetTop, insets.systemWindowInsetTop) to
            maxOf(insets.stableInsetBottom, insets.systemWindowInsetBottom)
        val pos = IntArray(2)
        val back = views.first { it.contentDescription == "返回" && it.isShown }
        val clear = views.first { it.contentDescription == "清屏阅读" && it.isShown }
        back.getLocationInWindow(pos)
        check(pos[1] >= head) { "Back button at ${pos[1]} overlaps the top inset of $head" }
        clear.getLocationInWindow(pos)
        check(pos[1] + clear.height <= window.height - foot) {
            "Bottom controls end at ${pos[1] + clear.height}, system navigation starts at ${window.height - foot}"
        }
    }

    private fun imageBounds(activity: MainActivity, mode: ReadingMode) {
        val bitmap = Bitmap.createBitmap(24, 100, Bitmap.Config.ARGB_8888)
        val image = ZoomImage(activity)
        val picture = BitmapDrawable(activity.resources, bitmap)
        val page = RectF(0f, 0f, picture.intrinsicWidth.toFloat(), picture.intrinsicHeight.toFloat())
        val gap = activity.dp(12)
        try {
            image.layout(0, 0, activity.dp(320), activity.dp(640))
            image.display(picture)
            image.edges(mode.top.height, mode.bottom.height)
            image.imageMatrix.mapRect(page)
            check(kotlin.math.abs(page.top - mode.top.height - gap) < 1f)
            check(kotlin.math.abs(image.height - page.bottom - mode.bottom.height - gap) < 1f)
            check(page.left >= 0f && page.right <= image.width)
            report.appendLine("OK  Fit-to-page for images and PDF keeps both edges inside the measured tools")
        } finally {
            image.setImageDrawable(null)
            bitmap.recycle()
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
                onUiThread {
                    val views = list(activity.screen).toList()
                    if (found(views)) { matched = true; next(views) }
                }
                if (matched) return
                SystemClock.sleep(75)
            }
            error("View did not appear")
        }
        try {
            onUiThread { activity.open(Document.demo(Document.demos[0]), preview = true) }
            var originalHeight = 0
            val pagePosition = IntArray(2)
            onScreen({ list -> list.any { it is Reader && it.height > 0 } }) { views ->
                val title = views.filterIsInstance<TextView>().first { it.text.toString() == "你好，蓝页" }
                check(title.currentTextColor == Paper.title)
                val blocks = views.filterIsInstance<Reader>().first().reading.blocks
                check(blocks.any { it.table.size >= 3 })
                check(blocks.flatMap { it.marks }.any { it.link.endsWith(".csv") })
                report.appendLine("OK  Markdown heading, links and table")
                val reader = views.filterIsInstance<Reader>().single()
                originalHeight = reader.height
                check(originalHeight == activity.window.decorView.height)
                check(reader.paddingTop == 0 && reader.paddingBottom == 0)
                reader.getLocationInWindow(pagePosition)
                check(pagePosition[1] == 0)
                checkFloatingControls(activity, views)
                imageBounds(activity, requireNotNull(views.filterIsInstance<Pane>().single().readingMode))
                pageGesture(activity, reader, activity.dp(114))
                check(activity.screen.where.immersive)
            }
            onScreen({ views -> views.any { it is Reader && it.height == originalHeight } &&
                    views.none { it.isShown && it.contentDescription == "清屏阅读" } }) { views ->
                check(views.none { it.isShown && it.contentDescription in listOf("保存", "清屏阅读", "返回") })
                val reader = views.filterIsInstance<Reader>().single()
                check(reader.scrollY > 0)
                reader.scrollTo(0, 84)
                val title = views.filterIsInstance<TextView>().first { it.text.toString() == "你好，蓝页" }
                title.getLocationInWindow(pagePosition)
                pageGesture(activity, reader, duration = ViewConfiguration.getLongPressTimeout() + 40L)
                check(activity.screen.where.immersive)
                pageGesture(activity, reader)
            }
            waitForIdleSync()
            SystemClock.sleep(240)
            onScreen({ views -> views.any { it.isShown && it.contentDescription == "清屏阅读" } &&
                    views.any { it is Reader && it.height == originalHeight } }) { views ->
                check(views.filterIsInstance<Reader>().single().scrollY == 84)
                val pos = IntArray(2)
                views.filterIsInstance<TextView>().first { it.text.toString() == "你好，蓝页" }.getLocationInWindow(pos)
                check(pos.contentEquals(pagePosition))
                checkFloatingControls(activity, views)
                report.appendLine("OK  Only floating controls reserve the system bar area, including after a tap")
                report.appendLine("OK  User drag hides chrome, long press stays immersive, tap overlays controls without shifting text")
            }
            readingLinks(activity, ::onScreen)
            documentSelection(activity, ::onScreen)
            responsiveReading(activity, ::onScreen)
            illustrations(activity, ::onScreen)
            onUiThread { activity.open(Document.new("sample.tsv"), preview = true) }
            onScreen({ views -> views.any { it is Grid && it.isShown } }) {
                (activity.screen as DocumentScreen).replaceText(
                    TextSource(Decoded("书名\t状态\n边城\t已读", TextFormat()), null))
            }
            onScreen({ views -> views.any { it.contentDescription == "B2 已读" && it.width > 0 } }) { views ->
                check(views.filterIsInstance<Grid>().single().table.delimiter == '\t')
                tapCell(activity, views.single { it.contentDescription == "B2 已读" })
                check(!activity.screen.where.immersive)
            }
            dialogClick("编辑 B2", "取消")
            onScreen({ activity.hasWindowFocus() }) {
                check(!activity.screen.where.immersive)
                report.appendLine("OK  Tapping a TSV value still opens its editor and keeps the tools visible")
            }
            onUiThread { activity.open(Document.new("embedded.html"), preview = true) }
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
            onUiThread {
                activity.open(Document.demo(Document.demos[3]), "L4")
            }
            onScreen({ views -> views.any { it is SourceEdit && it.height > 0 } }) { views ->
                val editor = views.filterIsInstance<SourceEdit>().single()
                check(editor.lines.number(editor.selectionStart) == 4)
                pageGesture(activity, editor, activity.dp(48))
                check(!activity.screen.where.immersive && activity.screen.where.preview == false)
                check(views.any { it.contentDescription == "保存" && it.isShown })
                report.appendLine("OK  Dragging inside the source editor keeps its commands visible")
                report.appendLine("OK  Local code line anchor")
                val before = editor.text.toString()
                val firstBreak = before.indexOf('\n')
                editor.setSelection(0, firstBreak + 2)
                check(editor.text.substring(editor.selectionStart, editor.selectionEnd).contains('\n'))
                editor.setSelection(before.length)
                editor.text.append("\n// Test")
                views.first { it.contentDescription == "撤销" }.performClick()
                check(editor.text.toString() == before)
                views.first { it.contentDescription == "重做" }.performClick()
                check(editor.text.endsWith("// Test"))
                views.first { it.contentDescription == "撤销" }.performClick()
                report.appendLine("OK  Android editor undo / redo")
                activity.open(Document.demo(Document.demos[1]))
            }
            onScreen({ views -> views.any { it.contentDescription?.startsWith("C3 ") == true && it.height > 0 } }) { views ->
                check(views.any { it.contentDescription?.startsWith("D5 ") == true && it.contentDescription.contains('\n') })
                val mode = requireNotNull(views.filterIsInstance<Pane>().single().readingMode)
                val cell = views.first { it.contentDescription?.startsWith("A1 ") == true }
                val pos = IntArray(2)
                views.filterIsInstance<TextView>().single { it.text.toString() == "#" }.getLocationInWindow(pos)
                check(pos[1] == mode.top.height + activity.dp(12))
                tapCell(activity, cell, activity.dp(10f))
                check(!activity.screen.where.immersive)
            }
            dialogClick("编辑 A1", "取消")
            onScreen({ views -> activity.hasWindowFocus() && views.any { it.contentDescription == "清屏阅读" && it.isShown } }) { views ->
                check(!activity.screen.where.immersive)
                report.appendLine("OK  CSV header clears both tool rows and tapping A1 edits without toggling")
                views.first { it.contentDescription == "清屏阅读" }.performClick()
                check(!views.first { it.contentDescription?.startsWith("C3 ") == true }.isClickable)
            }
            onScreen({ views -> views.none { it.isShown && it.contentDescription == "插入行或列" } }) { views ->
                pageGesture(activity, views.filterIsInstance<Grid>().single())
                check(!activity.screen.where.immersive)
                check(views.first { it.contentDescription?.startsWith("C3 ") == true }.isClickable)
                report.appendLine("OK  CSV with multiline value")
            }
            externalLink(activity)
            onUiThread { activity.open(Document.demo(Document.demos[3]), preview = false) }
            // A dialog can still receive Back after its click has been accepted. Wait for the
            // editor window to regain input focus, not just for its underlying view to exist.
            fun editorReady(views: List<View>) = activity.hasWindowFocus() && views.any { it is SourceEdit && it.isShown }
            onScreen(::editorReady) { views ->
                views.filterIsInstance<SourceEdit>().single().text.append("\n// Unsaved")
            }
            waitForIdleSync()
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            dialogClick("保存修改", "取消")
            onScreen(::editorReady) { views ->
                check(views.filterIsInstance<SourceEdit>().single().text.endsWith("// Unsaved"))
            }
            waitForIdleSync()
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            dialogClick("保存修改", "放弃修改")
            onScreen({ views -> views.any { it.contentDescription?.startsWith("C3 ") == true } }) {
                report.appendLine("OK  System back prompts for unsaved changes, cancel preserves edits, discard returns")
            }
        } finally { onUiThread { activity.finish() } }
    }

    @Suppress("DEPRECATION")
    private fun readingLinks(activity: MainActivity,
                             waitFor: ((List<View>) -> Boolean, (List<View>) -> Unit) -> Unit) {
        val demos = Document.demos
        fun hidden(views: List<View>) = views.none {
            it.isShown && it.contentDescription in listOf("保存", "清屏阅读", "返回", "复制代码", "插入行或列")
        }
        fun reading(index: Int, next: (List<View>) -> Unit = {}) {
            waitFor({ views -> activity.hasWindowFocus() && activity.screen.where.doc?.name == demos[index] && views.any {
                (it is Reader || it is Grid) && it.isShown && it.height > 0
            } && hidden(views) }) { views ->
                val place = activity.screen.where
                check(place.immersive && place.preview == true && Place.parse(place.json()).immersive)
                check(views.none { it is SourceEdit })
                next(views)
            }
        }
        fun tapLink(views: List<View>, label: String) {
            val view = views.filterIsInstance<TextView>().single { it.text.contains(label) && it.isShown }
            val text = view.text as Spanned
            val start = text.indexOf(label)
            val link = text.getSpans(start, start + label.length, ClickableSpan::class.java).single()
            val paint = TextPaint(view.paint)
            link.updateDrawState(paint)
            check(paint.color == Paper.link && paint.isUnderlineText && Color.blue(paint.color) > Color.red(paint.color))
            val pos = IntArray(2)
            view.getLocationInWindow(pos)
            val line = view.layout.getLineForOffset(start)
            val x = pos[0] + view.totalPaddingLeft + view.layout.getPrimaryHorizontal(start + 1)
            val y = pos[1] + view.totalPaddingTop + (view.layout.getLineTop(line) + view.layout.getLineBottom(line)) / 2f
            val t = SystemClock.uptimeMillis()
            for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(t, t + action * 20, action, x, y, 0)
                try { check(activity.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            check(activity.screen.where.immersive)
        }
        check(ReadingMode.DURATION_MS == 100L)
        waitFor({ views -> views.any { it.isShown && it.contentDescription == "清屏阅读" } }) { views ->
            views.first { it.isShown && it.contentDescription == "清屏阅读" }.performClick()
        }
        waitForIdleSync()
        SystemClock.sleep(240)
        reading(0) {
            check(!activity.screen.shortcut(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C)))
            check(activity.screen.where.immersive)
            tapLink(it, "示例代码")
        }
        reading(3) { views ->
            val source = views.filterIsInstance<TextView>().single { it.text.contains("fun main()") }.text as Spanned
            check(source.getSpans(0, source.length, BackgroundColorSpan::class.java).any {
                source.subSequence(source.getSpanStart(it), source.getSpanEnd(it)).toString().trim() == "fun main() {"
            })
            report.appendLine("OK  Blue text link opens the anchored code line in clear reading")
            val screen = activity.screen
            swipePage(activity, 6, 24)
            swipePage(activity, 48, 92)
            swipePage(activity, 6, 108, multi = true)
            check(activity.screen === screen && screen.where.immersive)
            report.appendLine("OK  Short edge drag, in-page swipe and two-finger movement never navigate or show controls")
        }
        if (Build.VERSION.SDK_INT >= 30) {
            onUiThread {
                val controller = requireNotNull(activity.window.insetsController)
                val expected = if (Build.VERSION.SDK_INT >= 31) WindowInsetsController.BEHAVIOR_DEFAULT
                    else WindowInsetsController.BEHAVIOR_SHOW_BARS_BY_SWIPE
                check(controller.systemBarsBehavior == expected)
                // The platform may reveal system bars while committing a native Back gesture.
                controller.show(WindowInsets.Type.systemBars())
            }
            waitFor({ activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.statusBars()) }) {}
        }
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        if (Build.VERSION.SDK_INT >= 30) {
            waitFor({
                val insets = activity.window.decorView.rootWindowInsets
                activity.screen.where.doc?.name == demos[0] && !insets.isVisible(WindowInsets.Type.statusBars()) &&
                    !insets.isVisible(WindowInsets.Type.navigationBars())
            }) { report.appendLine("OK  System Back remains available and the returning document hides system bars again") }
        }
        reading(0) { views ->
            check(views.filterIsInstance<Reader>().single().scrollY == 84)
            tapLink(views, "阅读清单")
        }
        reading(1) { views ->
            check(!views.first { it.contentDescription?.startsWith("C3 ") == true }.isClickable)
            (activity.screen as DocumentScreen).replaceText(
                TextSource(Decoded("文件\n示例代码.kt#L4", TextFormat()), null))
        }
        waitFor({ views -> views.any { it is TextView && it.text.toString() == "示例代码.kt#L4" &&
            it.movementMethod is LinkMovementMethod && it.width > 0 } }) { tapLink(it, "示例代码.kt#L4") }
        reading(3) { activity.back() }
        reading(1) { activity.back() }
        reading(0) {
            activity.follow(Document.demo(demos[0]), "https://example.invalid/notes") { error("Wrong link type") }
        }
        dialogClick("example.invalid", "取消")
        reading(0) { views ->
            check(views.filterIsInstance<Reader>().single().scrollY == 84)
            report.appendLine("OK  Clear CSV link opens code, two Back actions and external cancellation stay immersive")
            tapLink(views, "配色方案")
        }
        reading(2)
        onUiThread {
            (activity.screen as DocumentScreen).replaceText(TextSource(Decoded("{oops", TextFormat()), null))
        }
        reading(2) { views ->
            check(views.filterIsInstance<Reader>().single().reading.blocks.any { it.text == "{oops" })
            report.appendLine("OK  Malformed linked JSON stays readable as raw text")
        }
        sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
        reading(0) { views ->
            check(views.filterIsInstance<Reader>().single().scrollY == 84)
            report.appendLine("OK  Back and Escape navigate without revealing controls")
        }
        waitForIdleSync()
        SystemClock.sleep(240)
        reading(0) { views ->
            val cell = views.filterIsInstance<TextView>().single { it.text.toString() == "CSV" }
            val y = IntArray(2)
            cell.getLocationInWindow(y)
            val reader = views.filterIsInstance<Reader>().single()
            reader.scrollBy(0, y[1] - reader.height / 2)
        }
        // Exercise real touch dispatch. A whole-cell click listener would consume the tap
        // or open a dialog, and a whole-cell link would navigate on the padding as well.
        val page = activity.screen
        for (label in listOf("Markdown", "CSV")) {
            var scroll = 0
            fun tap(views: List<View>) {
                val cell = views.filterIsInstance<TextView>().single { it.text.toString() == label }
                val x = if (label == "CSV") cell.paddingLeft / 2f else cell.width / 2f
                tapCell(activity, cell, x)
                check(activity.screen === page && views.filterIsInstance<Reader>().single().scrollY == scroll)
            }
            reading(0) { views ->
                scroll = views.filterIsInstance<Reader>().single().scrollY
                tap(views)
                check(!page.where.immersive)
            }
            waitForIdleSync()
            SystemClock.sleep(180)
            waitFor({ views -> activity.hasWindowFocus() && views.any { it.isShown && it.contentDescription == "清屏阅读" } }) { views ->
                tap(views)
                check(page.where.immersive)
            }
        }
        reading(0) { views ->
            report.appendLine("OK  Ordinary cells and link padding toggle both ways without dialogs, navigation or scroll changes")
            tapLink(views, "CSV")
        }
        reading(1) { views ->
            val first = views.first { it.contentDescription?.startsWith("A1 ") == true }
            check(!first.isClickable && first.performLongClick())
        }
        dialogClick("编辑 A1", "取消")
        reading(1) { views ->
            check(activity.screen.where.immersive)
            pageGesture(activity, views.filterIsInstance<Grid>().single())
        }
        waitFor({ views -> views.any { it.contentDescription == "插入行或列" && it.isShown } }) { views ->
            check(!activity.screen.where.immersive)
            views.first { it.contentDescription == "返回" && it.isShown }.performClick()
        }
        reading(0) {
            report.appendLine("OK  First CSV cell is reachable in clear mode, showing CSV controls leaves the parent immersive")
            activity.back()
        }
        waitFor({ views -> activity.screen.where.doc == null && views.any { it.isShown && it is TextView && it.text.toString() == "打开文件" } }) {
            check(!activity.screen.where.immersive)
            report.appendLine("OK  Back from first clear document goes directly home")
            activity.open(Document.demo(demos[0]), preview = true)
        }
        waitFor({ views -> !activity.screen.where.immersive && views.any { it is Reader && it.height > 0 } }) {
            activity.open(Document.demo(demos[2]), preview = true)
        }
        waitFor({ views -> activity.screen.where.doc?.name == demos[2] && views.any { it is Reader && it.height > 0 } }) { views ->
            check(!activity.screen.where.immersive)
            pageGesture(activity, views.filterIsInstance<Reader>().single(), activity.dp(70))
        }
        reading(2) { activity.back() }
        fun verifyEdges(views: List<View>) {
            val reader = views.filterIsInstance<Reader>().single()
            val mode = requireNotNull(views.filterIsInstance<Pane>().single().readingMode)
            val first = views.filterIsInstance<TextView>().single { it.text.toString() == "你好，蓝页" }
            val last = views.filterIsInstance<TextView>().single { it.text.contains("了解 Markdown 语法") }
            val origin = IntArray(2)
            reader.scrollTo(0, 0)
            first.getLocationInWindow(origin)
            check(origin[1] == mode.top.height + activity.dp(12))
            reader.scrollTo(0, first.top)
            first.getLocationInWindow(origin)
            check(origin[1] == 0)
            reader.scrollTo(0, reader.getChildAt(0).height)
            last.getLocationInWindow(origin)
            check(origin[1] + last.height + mode.bottom.height + activity.dp(12) == reader.height)
            reader.scrollTo(0, 0)
        }
        reading(0) { views ->
            check(hidden(views))
            verifyEdges(views)
            pageGesture(activity, views.filterIsInstance<Reader>().single())
            report.appendLine("OK  Back carries current clear mode into an earlier non-immersive document")
        }
        waitForIdleSync()
        SystemClock.sleep(220)
        waitFor({ views -> views.any { it.contentDescription == "清屏阅读" && it.isShown } }) { views ->
            verifyEdges(views)
            pageGesture(activity, views.filterIsInstance<Reader>().single())
            check(activity.screen.where.immersive)
            report.appendLine("OK  Either mode reserves the measured controls plus 12 dp only at the scrollable ends")
        }
        reading(0) { views ->
            check(views.filterIsInstance<Reader>().single().scrollY == 0)
            pageGesture(activity, views.filterIsInstance<Reader>().single())
            check(!activity.screen.where.immersive)
            report.appendLine("OK  Tapping the same empty area hides and restores controls without moving text")
        }
        waitForIdleSync()
        SystemClock.sleep(220)
        waitFor({ views -> views.any { it.contentDescription == "清屏阅读" && it.isShown } }) { views ->
            // Reverse the animation before the first drawn frame.
            val button = views.first { it.contentDescription == "清屏阅读" && it.isShown }
            repeat(2) {
                button.performClick()
                check(activity.screen.where.immersive)
                pageGesture(activity, views.filterIsInstance<Reader>().single())
            }
        }
        waitForIdleSync()
        SystemClock.sleep(260)
        waitFor({ views -> !activity.screen.where.immersive && views.any { it.contentDescription == "清屏阅读" && it.isShown } }) { views ->
            for (label in listOf("返回", "清屏阅读", "保存")) {
                var chrome = views.first { it.contentDescription == label && it.isShown }
                while (chrome !== activity.screen) {
                    check(chrome.alpha == 1f && chrome.translationY == 0f)
                    chrome = chrome.parent as View
                }
            }
            report.appendLine("OK  Rapid toggles restore both toolbars and reset their transforms")
        }
    }

    private fun documentSelection(activity: MainActivity,
                                  waitFor: ((List<View>) -> Boolean, (List<View>) -> Unit) -> Unit) {
        val host = activity.screen as DocumentScreen
        val first = "alpha " + "word ".repeat(12) + "one"
        val source = "val count = 1\n    println(count)"
        val markdown = "$first\n\n[bravo](#top) second\n\n~~~kotlin\n$source\n~~~\n\n" +
            "|名|值|\n|---|---|\n|甲|乙|"
        val expected = "$first\nbravo second\n$source\n名\t值\n甲\t乙"
        var down = 0L
        fun touch(action: Int, point: Pair<Float, Float>) {
            if (action == MotionEvent.ACTION_DOWN) down = SystemClock.uptimeMillis()
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.first, point.second, 0)
            try { check(activity.dispatchTouchEvent(e)) } finally { e.recycle() }
        }
        fun point(view: TextView, index: Int): Pair<Float, Float> {
            val pos = IntArray(2)
            view.getLocationInWindow(pos)
            val layout = view.layout
            val line = layout.getLineForOffset(index)
            return Pair(pos[0] + view.totalPaddingLeft + layout.getPrimaryHorizontal(index),
                pos[1] + view.totalPaddingTop + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f)
        }
        fun dragHandle(label: TextView, index: Int, destination: Int, start: Boolean) {
            val at = point(label, index)
            val next = point(label, destination)
            val line = label.layout.getLineForOffset(index)
            val dx = activity.dp(if (start) -7 else 7)
            val dy = (label.layout.getLineBottom(line) - label.layout.getLineTop(line)) / 2f + activity.dp(5)
            touch(MotionEvent.ACTION_DOWN, Pair(at.first + dx, at.second + dy))
            touch(MotionEvent.ACTION_MOVE, Pair(next.first + dx, next.second + dy))
            touch(MotionEvent.ACTION_UP, Pair(next.first + dx, next.second + dy))
        }
        lateinit var start: TextView
        lateinit var end: TextView
        onUiThread {
            host.where.pos = 0
            host.where.point = null
            host.replaceText(TextSource(Decoded(markdown, TextFormat()), null))
        }
        waitFor({ views -> views.any { it is TextView && it.text.toString() == first && it.width > 0 } }) { views ->
            val labels = views.filterIsInstance<TextView>()
            start = labels.single { it.text.toString() == first }
            end = labels.single { it.text.toString() == "bravo second" }
            touch(MotionEvent.ACTION_DOWN, point(start, 2))
        }
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 180)
        onUiThread {
            val selection = requireNotNull(host.selection)
            check(selection.selectedText() == "alpha")
            val target = point(end, 5)
            touch(MotionEvent.ACTION_MOVE, target)
            touch(MotionEvent.ACTION_UP, target)
            check(selection.selectedText() == "$first\nbravo")
            dragHandle(end, 5, end.length(), start = false)
            check(selection.selectedText() == "$first\nbravo second")
            dragHandle(start, 0, 6, start = true)
            check(selection.selectedText() == first.substring(6) + "\nbravo second")
            check(!host.where.immersive && host === activity.screen)
            report.appendLine("OK  Both handles adjust a selection across lines without following the link or switching modes")
            check(host.shortcut(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
            check(selection.selectedText() == expected) { selection.selectedText() }
            report.appendLine("OK  Long press spans wrapped paragraphs, links, code and table cells without copying UI labels")
        }
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        waitFor({ host.selection == null }) {
            check(host === activity.screen && !host.where.immersive)
            val tapAt = point(start, 2)
            touch(MotionEvent.ACTION_DOWN, tapAt)
            touch(MotionEvent.ACTION_UP, tapAt)
            check(host.where.immersive)
            report.appendLine("OK  Back dismisses the selection, then tapping ordinary text hides the controls")
        }
        waitForIdleSync()
        SystemClock.sleep(250)
        onUiThread { touch(MotionEvent.ACTION_DOWN, point(start, 2)) }
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 180)
        onUiThread {
            val finish = point(end, 5)
            touch(MotionEvent.ACTION_MOVE, finish)
            touch(MotionEvent.ACTION_UP, finish)
            check(requireNotNull(host.selection).selectedText() == "$first\nbravo")
            pageGesture(activity, host)
            check(host.selection == null && host.where.immersive)
            pageGesture(activity, host)
            check(!host.where.immersive)
            report.appendLine("OK  In clear mode one tap dismisses a selection, a second tap restores the controls")
        }
        waitForIdleSync()
        SystemClock.sleep(200)
    }

    private fun responsiveReading(activity: MainActivity,
                                  waitFor: ((List<View>) -> Boolean, (List<View>) -> Unit) -> Unit) {
        val host = activity.screen as DocumentScreen
        val source = "// 简体与 emoji 🪶\nfun read(pages: Int) = 22\n    val name = \"" + "ab09".repeat(4500) + "\""
        val document = "~~~kotlin\n$source\n~~~\n\n|名|说明|\n|---|---|\n|甲|" + "长说明".repeat(40) + "|\n\n" +
            "|书名|作者|记录|进度|日期|说明|标签|版本|\n" + "|---".repeat(8) + "|\n" +
            ("|长文本示例".repeat(8) + "|\n").repeat(28)
        val reading = Markup.parse(document, Kind.MARKDOWN).highlighted(Kind.MARKDOWN, "md")
        val phone = activity.dp(320)
        val large = activity.dp(1440)
        lateinit var activeTable: ScrollWindow
        lateinit var page: Reader
        fun present(view: View) {
            if (host.childCount > 1) host.removeViewAt(1)
            host.getChildAt(0).visibility = View.GONE
            host.addView(view, phone, -1)
        }
        fun resize(view: View, width: Int) {
            view.layoutParams = view.layoutParams.apply { this.width = width }
        }
        fun drag(window: ScrollWindow) {
            check(window.overflow)
            val bar = window.getChildAt(1)
            check(bar.isShown && bar.height > 0)
            val t = SystemClock.uptimeMillis()
            fun touch(action: Int, x: Float, delay: Long) {
                val ev = MotionEvent.obtain(t, t + delay, action, x, bar.y + bar.height / 2f, 0)
                try { check(window.dispatchTouchEvent(ev)) } finally { ev.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, bar.width * .1f, 0)
            touch(MotionEvent.ACTION_MOVE, bar.width * .8f, 60)
            touch(MotionEvent.ACTION_UP, bar.width * .99f, 120)
            check(window.offset > 0 && !window.getChildAt(0).canScrollHorizontally(1))
            touch(MotionEvent.ACTION_DOWN, 1f, 230)
            touch(MotionEvent.ACTION_UP, 1f, 290)
            check(window.offset == 0)
        }
        onUiThread { present(Reader(host, reading) {}) }
        waitFor({ views -> views.any { it.isShown && it is Reader && it.width == phone } }) { views ->
            val code = views.filterIsInstance<TextView>().single { it.text.toString() == source }
            val layout = requireNotNull(code.layout)
            check(layout.lineCount > 8 && layout.getLineEnd(layout.lineCount - 1) == source.length)
            check(layout.getPrimaryHorizontal(layout.getLineStart(layout.lineCount - 1)) > 0)
            check(code.height >= layout.height && !code.canScrollHorizontally(1) && !code.canScrollVertically(1))
            check((0 until layout.lineCount).none { layout.getEllipsisCount(it) > 0 })
            check(code.isTextSelectable && code.parent !is android.widget.HorizontalScrollView)
            val styles = (code.text as Spanned).getSpans(0, source.length, SyntaxToken::class.java)
            val paints = styles.associate { it.tone to TextPaint().apply { it.updateDrawState(this) } }
            check(paints.getValue(Highlight.Tone.KEYWORD).isFakeBoldText)
            check(paints.getValue(Highlight.Tone.COMMENT).textSkewX < 0f)
            check(paints.values.map { it.color }.distinct().size >= 6)
            report.appendLine("OK  Wrapped long code retains all characters, selection and styled syntax")
            val reader = views.filterIsInstance<Reader>().single { it.isShown }
            val (small, wide) = views.filterIsInstance<ScrollWindow>().filter { it.isShown }
            check(!small.overflow && small.getChildAt(1).height == 0 && !small.getChildAt(0).canScrollHorizontally(1))
            val prose = views.filterIsInstance<TextView>().single { it.text.startsWith("长说明") }
            check(prose.lineCount > 4 && prose.height >= prose.layout.height)
            reader.scrollTo(0, wide.top)
            val bar = wide.getChildAt(1)
            check(wide.top - reader.scrollY + bar.y + bar.height <= reader.height + 1)
            drag(wide)
            activeTable = wide
            page = reader
        }
        // Verify the landing point after Android has advanced its native fling animation.
        for (right in listOf(true, false, true)) {
            val frames = CountDownLatch(1)
            onUiThread {
                val bar = activeTable.getChildAt(1)
                val t = SystemClock.uptimeMillis()
                val x = if (right) bar.width - 1f else 1f
                for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val ev = MotionEvent.obtain(t, t, action, x, bar.y + bar.height / 2f, 0)
                    try { check(activeTable.dispatchTouchEvent(ev)) } finally { ev.recycle() }
                }
                bar.postOnAnimation { bar.postOnAnimation { frames.countDown() } }
            }
            check(frames.await(4, TimeUnit.SECONDS))
            onUiThread {
                check(if (right) activeTable.offset > 0 && !activeTable.getChildAt(0).canScrollHorizontally(1)
                    else activeTable.offset == 0)
            }
        }
        onUiThread { resize(page, large) }
        waitFor({ views -> views.any { it.isShown && it is Reader && it.width == large } }) { views ->
            check(views.filterIsInstance<ScrollWindow>().filter { it.isShown }.all {
                !it.overflow && it.offset == 0 && !it.getChildAt(0).canScrollHorizontally(1)
            })
            report.appendLine("OK  Table wrapping, persistent track, thumb drag, tap and wide-screen reflow")
            val cells = ("长行示例内容,".repeat(7) + "末尾\n").repeat(8)
            present(Grid(host, Delimited.parse(cells, ','), 0, 0, { _, _, _ -> }, {}))
        }
        waitFor({ views -> views.any { it.isShown && it is Grid && it.width == phone } }) { views ->
            val window = views.filterIsInstance<ScrollWindow>().single { it.isShown }
            drag(window)
            val grid = views.filterIsInstance<Grid>().single()
            resize(grid, large)
        }
        waitFor({ views -> views.any { it.isShown && it is Grid && it.width == large } }) { views ->
            val window = views.filterIsInstance<ScrollWindow>().single { it.isShown }
            check(!window.overflow && window.offset == 0)
            report.appendLine("OK  Editable CSV uses the same responsive widths and scrollbar")
            host.removeViewAt(1)
            host.getChildAt(0).visibility = View.VISIBLE
        }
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
        fun open(automatic: Boolean, reading: Reading = doc, point: ReadingPoint? = null) = onUiThread {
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
            onUiThread { saved = (host.getChildAt(1) as Reader).point() }
            val point = checkNotNull(saved)
            check(point.index == 2 && point.offset == 38)
            open(true, album, ReadingPoint.parse(point.json()))
            waitFor({ views -> views.any { it.isShown && it.contentDescription == "插图2，点按放大" } }) {}
            waitForIdleSync()
            onUiThread {
                val restored = checkNotNull((host.getChildAt(1) as Reader).point())
                check(restored.index == point.index && restored.offset == point.offset)
            }
            report.appendLine("OK  Illustrated article resumes at the same image and local offset")
        } finally {
            onUiThread {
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
            onUiThread { activity.follow(Document.demo(Document.demos[0]), url) { error("Wrong link type") } }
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
