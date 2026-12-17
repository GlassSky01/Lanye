package app.lanye.editor.ui

import android.graphics.Typeface
import android.text.TextUtils
import android.view.*
import android.widget.*
import app.lanye.editor.MainActivity
import app.lanye.editor.Place
import app.lanye.editor.R
import app.lanye.editor.core.*
import app.lanye.editor.data.*

// Android posts button clicks after ACTION_UP. Reserve the gesture on DOWN so the page
// does not switch modes before the button or cell receives its click.
@android.annotation.SuppressLint("ClickableViewAccessibility")
internal fun View.reserveTap(screen: DocumentScreen, interactive: () -> Boolean = { true }) {
    setOnTouchListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_DOWN && interactive()) screen.claimTouch()
        false
    }
}

data class TextSource(
    val decoded: Decoded,
    val hash: String?,
    val draft: Draft? = null
)

class DocumentScreen(a: MainActivity, where: Place) : Screen(a, where) {
    var doc: Document
        get() = requireNotNull(where.doc)
        set(value) { where.doc = value }
    private var pane: Pane? = null
    internal var selection: DocumentSelection? = null
    val overlays get() = pane?.let { it.readingMode != null && it.previewing } == true
    fun updateInsets() { pane?.readingMode?.insets() }

    override fun start() {
        put(navBar(doc.name), fill).visibility = if (where.immersive) GONE else VISIBLE
        put(a.loading("正在打开文件"), fill, 0, 1f)
        val current = doc
        val draftId = where.draft
        work({
            val draft = if (draftId.isNotEmpty()) runCatching { a.drafts.read(draftId) }.getOrNull() else null
            when {
                draft != null -> TextSource(Decoded(draft.text, draft.format), draft.originalHash, draft)
                current.fresh -> TextSource(Decoded("", TextFormat()), null)
                current.kind.editable -> readText(current)
                else -> current.kind
            }
        }, { error(it) }) { source ->
            val last = library.lookup(current)
            if (where.immersive) where.preview = true
            else if (where.pos < 0 && where.anchor.isEmpty() && where.preview == null && draftId.isEmpty()) {
                where.preview = last?.preview
            }
            val kind = (source as? Kind) ?: current.kind
            val page = when {
                source is TextSource -> TextPane(this, source)
                source is TextPage -> LargePane(this, source)
                kind == Kind.ARCHIVE -> ArchivePane(this)
                kind == Kind.OFFICE || kind == Kind.BOOK -> OfficePane(this)
                kind == Kind.IMAGE -> ImagePane(this)
                kind == Kind.VIDEO || kind == Kind.AUDIO -> MediaPane(this, kind)
                kind == Kind.PDF -> PdfPane(this)
                else -> BinaryPane(this)
            }
            if (where.immersive && (page is BinaryPane || page is MediaPane || page is ArchivePane))
                a.readingChanged(false)
            if (where.pos < 0) {
                val saved = last?.takeIf { where.preview == it.preview }
                where.pos = saved?.position ?: 0
                where.point = saved?.point
            }
            if (where.anchor.isNotEmpty()) { where.pos = 0; where.point = null }
            if (source is TextSource && source.draft != null) {
                where.pos = source.draft.position
                where.point = null
            }
            library.opened(current)
            removeAllViews()
            pane = page
            put(page, fill, fill)
            page.start()
        }
    }

    fun replaceText(source: TextSource) {
        pane?.readingMode?.detach()
        pane?.stop()
        removeAllViews()
        val page = TextPane(this, source)
        pane = page
        put(page, fill, fill)
        page.start()
    }

    private fun readText(current: Document): Any {
        val cap = if (current.size > TextCodec.EDIT_BYTES) TextPages.BYTES else TextCodec.EDIT_BYTES
        val bytes = files.prefix(current, cap + 1)
        Formats.signature(bytes)?.let { return it }
        return try {
            if (bytes.size > cap) TextPages.decode(bytes)
            else TextSource(TextCodec.decode(bytes), TextCodec.hash(bytes))
        } catch (_: BinaryFile) { Kind.BINARY }
    }

    private fun error(e: Throwable) {
        if (where.immersive) a.readingChanged(false)
        removeAllViews()
        put(navBar(doc.name), fill)
        put(a.errorView(e.friendly(), "重新选择文件") { a.chooseFile() }, fill, 0, 1f)
    }

    override fun checkpoint() {
        pane?.checkpoint()
        if (where.pos >= 0) library.position(doc, where.pos, where.preview, where.point)
    }
    fun claimTouch() { pane?.readingMode?.claimed() }
    fun captureSelection() { pane?.readingMode?.captureSelection() }
    override fun back() = selection?.clear() == true || pane?.back() == true
    override fun leave(next: () -> Unit) { pane?.leave(next) ?: next() }
    override fun shortcut(key: KeyEvent) = selection?.shortcut(key) == true || pane?.shortcut(key) == true
    override fun pause() { pane?.pause(); checkpoint() }
    override fun stop() {
        checkpoint()
        pane?.readingMode?.detach()
        pane?.stop()
        super.stop()
    }
}

abstract class Pane(val s: DocumentScreen) : LinearLayout(s.a) {
    val a get() = s.a
    val where get() = s.where
    val doc get() = s.doc
    val prefs get() = a.library
    val files get() = a.files
    var readingMode: ReadingMode? = null
        private set
    open val previewing get() = true
    protected val clearReading get() = readingMode?.active == true
    protected val readingAction = Action(R.drawable.ic_fullscreen, "清屏阅读") { enterReading() }
    protected fun readingArea(content: View, toolbar: Boolean = true, toggleOnTap: Boolean = true) {
        if (toolbar && bar.findViewWithTag<View>("reading") == null) {
            bar.addView(a.icon(readingAction.icon, readingAction.title, blue, readingAction.run).apply { tag = "reading" },
                bar.childCount - 1, LayoutParams(a.dp(48), a.dp(48)))
        }
        showHeader()
        val mode = ReadingMode(this, content, toggleOnTap)
        readingMode = mode
        mode.sync()
        if (where.immersive) mode.enter(inherited = true)
    }
    protected fun resetArea() {
        val mode = readingMode ?: return
        mode.detach()
        readingMode = null
        removeAllViews()
        mode.top.removeView(bar)
        put(bar, fill)
        divider()
    }
    protected open fun enterReading() { readingMode?.enter() }
    protected fun toggleReading() { readingMode?.toggle() }
    fun exitReading() = readingMode?.exit() == true
    open fun readingChanged(clear: Boolean) {}
    open fun readingEdges(head: Int, foot: Int) {}

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = readingMode ?: return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        mode.measure(w, h)
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val mode = readingMode ?: return super.onLayout(changed, l, t, r, b)
        mode.layout(r - l, b - t)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        readingMode?.wheel(event)
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent) =
        readingMode?.interceptBack == true || super.onInterceptTouchEvent(event)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        readingMode?.beforeTouch(event)
        val handled = super.dispatchTouchEvent(event)
        readingMode?.afterTouch(event)
        return handled || (readingMode != null && previewing)
    }
    protected val title = a.label(doc.name, 17, ink, true).apply {
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }
    protected val detail = a.label("", 12, muted)
    protected val bar = a.row().apply {
        pad(4, 0)
        put(a.icon(R.drawable.ic_back, "返回") { a.back() }, 48, 48)
        val labels = a.column(Gravity.CENTER_VERTICAL)
        labels.put(title, fill)
        labels.put(detail, fill, top = 3)
        labels.tap { a.properties(doc) }
        put(labels, 0, 58, 1f, left = 3, right = 2)
    }

    init { orientation = VERTICAL }

    protected fun header(description: String, extra: List<Action> = emptyList()) {
        detail.text = description
        for (action in extra) bar.put(a.icon(action.icon, action.title, action.color, action.run), 48, 48)
        bar.put(a.icon(R.drawable.ic_more, "更多操作") { menu() }, 48, 48)
        put(bar, fill)
        divider()
        if (where.immersive) {
            bar.visibility = GONE
            getChildAt(1).visibility = GONE
        }
    }

    private fun showHeader() {
        bar.visibility = VISIBLE
        getChildAt(1)?.visibility = VISIBLE
    }

    protected fun commonActions(info: String = "") = buildList {
        if (readingMode != null && this@Pane !is TextPane) add(readingAction)
        if (!doc.sample && !doc.fresh && doc.member.isEmpty()) {
            val starred = prefs.lookup(doc)?.favorite == true
            add(Action(R.drawable.ic_star, if (starred) "取消收藏" else "收藏文件") {
                prefs.opened(doc, !starred)
                a.toast(if (starred) "已取消收藏" else "已收藏")
            })
            add(Action(R.drawable.ic_external, "用其他应用打开") { a.openWith(doc) })
        }
        add(Action(R.drawable.ic_info, "文件信息") { a.properties(doc, info) })
        add(Action(R.drawable.ic_home, "回到首页") { a.home() })
    }
    protected open fun menu() { a.sheet(doc.name, commonActions()) }

    protected fun failure(reason: String) {
        resetArea()
        a.readingChanged(false)
        showHeader()
        bar.findViewWithTag<View>("reading")?.let { bar.removeView(it) }
        while (childCount > 2) removeViewAt(2)
        put(a.errorView(reason, if (doc.member.isEmpty()) "用其他应用打开" else "返回") {
            if (doc.member.isEmpty()) a.openWith(doc) else a.back()
        }, fill, 0, 1f)
    }

    abstract fun start()
    open fun checkpoint() {}
    open fun pause() {}
    open fun stop() {}
    open fun back() = false
    open fun leave(next: () -> Unit) { next() }
    open fun shortcut(key: KeyEvent) = false
}

class BinaryPane(s: DocumentScreen) : Pane(s) {
    override fun start() {
        header("二进制 · 只读")
        val body = a.column().apply { pad(20) }
        put(a.scroll(body), fill, 0, 1f)
        body.put(a.fileBadge(doc), 52, 52)
        body.put(a.label("此格式没有内置编辑器", 19, ink, true), top = 16)
        body.put(a.label("为避免损坏文件，以下仅显示开头的字节。若这是文本文件，可尝试其他编码。",
            15, secondary, lines = 0), fill, top = 8)
        if (doc.member.isEmpty()) body.put(a.button("用其他应用打开", true) { a.openWith(doc) }, top = 16)
        if (doc.kind.editable) body.put(a.button("选择文本编码") {
            AlertDialogHelper.chooseEncoding(a) { name ->
                s.work({
                    val data = files.input(doc).use { it.bounded(TextCodec.EDIT_BYTES) }
                    TextSource(TextCodec.decode(data, name), TextCodec.hash(data))
                }) { openAsText(it) }
            }
        }, top = 12)
        body.put(a.label("十六进制预览", 14, blue, true), top = 24, bottom = 10)
        s.work({ files.prefix(doc, 512) }, { failure(it.friendly()) }) { bytes ->
            val lines = bytes.asList().chunked(8).mapIndexed { i, chunk ->
                "%04X  ".format(i * 8) + chunk.joinToString(" ") { "%02X".format(it) }
            }.joinToString("\n")
            val text = a.label(lines, 13, secondary, lines = 0).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setHorizontallyScrolling(true)
            }
            val window = body.put(ScrollWindow(s, text), fill)
            val page = body.parent as ScrollView
            page.setOnScrollChangeListener { _, _, y, _, _ -> window.pinBottom(y + page.height - body.top) }
            page.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                window.pinBottom(page.scrollY + page.height - body.top)
            }
        }
    }

    private fun openAsText(source: TextSource) {
        s.replaceText(source)
    }
}

object AlertDialogHelper {
    fun chooseEncoding(a: MainActivity, use: (String) -> Unit) {
        val options = TextCodec.charsets.filter { java.nio.charset.Charset.isSupported(it) }
        android.app.AlertDialog.Builder(a).setTitle("选择文本编码").setItems(options.toTypedArray()) { _, i ->
            use(options[i])
        }.setNegativeButton("取消", null).show()
    }
}
