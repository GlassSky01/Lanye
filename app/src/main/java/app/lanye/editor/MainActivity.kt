package app.lanye.editor

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.*
import android.provider.DocumentsContract
import android.text.InputFilter
import android.view.*
import android.widget.*
import app.lanye.editor.core.*
import app.lanye.editor.data.*
import app.lanye.editor.ui.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class Lanye : Application() {
    val files by lazy { Files(this) }
    val library by lazy { Library(this, files) }
    val drafts by lazy { Drafts(this) }
    val io = Executors.newFixedThreadPool(3)
    override fun onCreate() {
        super.onCreate()
        io.execute {
            // The cache contains only our random, private, short-lived preview files.
            cacheDir.listFiles()?.filter { it.name.startsWith("read-") && it.name.endsWith(".tmp") }
                ?.forEach { it.delete() }
        }
    }
}

data class Place(
    var doc: Document? = null,
    var pos: Int = -1,
    var preview: Boolean? = null,
    var anchor: String = "",
    var draft: String = "",
    var tab: Int = 0,
    var query: String = "",
    var point: ReadingPoint? = null,
    var immersive: Boolean = false
) {
    fun json() = JSONObject().put("doc", doc?.json()).put("pos", pos).put("preview", preview)
        .put("point", point?.json()).put("immersive", immersive)
        .put("anchor", anchor).put("draft", draft).put("tab", tab).put("q", query.take(128))

    companion object {
        fun parse(json: JSONObject) = Place(json.optJSONObject("doc")?.let(Document::parse),
            json.optInt("pos", -1), if (json.has("preview")) json.getBoolean("preview") else null,
            json.optString("anchor"), json.optString("draft"), json.optInt("tab"), json.optString("q"),
            ReadingPoint.parse(json.optJSONArray("point")), json.optBoolean("immersive"))
    }
}

class MainActivity : Activity() {
    val services get() = application as Lanye
    val files get() = services.files
    val library get() = services.library
    val drafts get() = services.drafts
    private val stack = ArrayList<Place>()
    private val readingBars by lazy { ReadingBars(window) }
    private lateinit var container: FrameLayout
    lateinit var screen: Screen
        private set
    private var pendingLink: LinkTarget.Local? = null
    private var pendingImages: Pair<Screen, () -> Unit>? = null
    private var pendingSave: ((Document?) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = FrameLayout(this)
        container.setBackgroundColor(white)
        if (Build.VERSION.SDK_INT >= 30) {
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.TRANSPARENT
            container.setOnApplyWindowInsetsListener { view, insets ->
                val space = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                val side = maxOf(0, (resources.displayMetrics.widthPixels - dp(900)) / 2)
                view.setPadding(space.left + side, space.top, space.right + side, space.bottom)
                insets
            }
        }
        setContentView(container)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        }
        savedInstanceState?.getString("stack")?.let { raw ->
            runCatching {
                val list = JSONArray(raw)
                for (i in 0 until list.length()) stack.add(Place.parse(list.getJSONObject(i)))
            }.onFailure { stack.clear() }
        }
        if (stack.isEmpty()) stack.add(Place())
        show()
        if (savedInstanceState == null) handle(intent)
    }

    private fun handle(source: Intent) {
        if (source.action != Intent.ACTION_VIEW && source.action != Intent.ACTION_EDIT) return
        val uri = source.data ?: return
        if (uri.scheme != "content" || source.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) {
            toast("未收到文件读取授权，请点「打开文件」选择。")
            return
        }
        fromUri(uri, source.flags, source.type.orEmpty(), source.action == Intent.ACTION_EDIT)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        screen.checkpoint()
        val state = JSONArray()
        stack.takeLast(12).forEach { state.put(it.json()) }
        val raw = state.toString()
        if (raw.length < 100_000) outState.putString("stack", raw)
        super.onSaveInstanceState(outState)
    }

    // Android 13+ routes back through the platform OnBackInvokedDispatcher registered
    // in onCreate. Keep the Activity callback exclusively for Android 8 through 12L.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (Build.VERSION.SDK_INT < 33) back() else super.onBackPressed()
    }

    fun back() {
        // Back follows an article trail first. At the first article Back restores the controls.
        val previousInReading = screen.where.immersive && stack.getOrNull(stack.lastIndex - 1)?.immersive == true
        if (!previousInReading && screen.back()) return
        screen.leave {
            if (stack.size <= 1) finish()
            else { stack.removeAt(stack.lastIndex); show() }
        }
    }

    fun home() {
        screen.leave {
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
            if (stack[0].doc != null) stack[0] = Place()
            show()
        }
    }

    fun open(doc: Document, anchor: String = "", preview: Boolean? = null, draft: String = "") {
        screen.leave {
            val inherit = screen.where.immersive && preview != false && draft.isEmpty() &&
                (doc.kind.editable || doc.kind in listOf(Kind.PDF, Kind.IMAGE, Kind.OFFICE, Kind.BOOK))
            if (stack.size >= 32) stack.removeAt(1)
            stack.add(Place(doc = doc, preview = if (inherit) true else preview, anchor = anchor,
                draft = draft, immersive = inherit))
            show()
        }
    }

    /** Keep a single system-bar owner while the old and new document views are exchanged. */
    fun readingChanged(immersive: Boolean, endTrail: Boolean = false) {
        screen.where.immersive = immersive
        if (!immersive && endTrail) {
            for (i in stack.lastIndex - 1 downTo 0) {
                if (!stack[i].immersive) break
                stack[i].immersive = false
            }
        }
        readingBars.setHidden(immersive)
    }

    fun reload() { show() }

    private fun show() {
        if (::screen.isInitialized) {
            screen.hideKeyboard()
            screen.stop()
            container.removeAllViews()
        }
        val where = stack.last()
        screen = when {
            where.doc == null -> HomeScreen(this, where)
            where.doc?.folder == true -> FolderScreen(this, where)
            else -> DocumentScreen(this, where)
        }
        container.addView(screen, FrameLayout.LayoutParams(fill, fill))
        readingBars.setHidden(where.immersive)
        screen.start()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::screen.isInitialized && screen.where.immersive) readingBars.resume()
    }

    override fun onPause() {
        if (::screen.isInitialized) screen.pause()
        super.onPause()
    }
    override fun onDestroy() {
        if (::screen.isInitialized) screen.stop()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_ESCAPE &&
            (screen as? DocumentScreen)?.exitReading() == true) return true
        if (event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_O -> { chooseFile(); return true }
                KeyEvent.KEYCODE_N -> { newFile(); return true }
                else -> if (screen.shortcut(event)) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    fun newFile() {
        val types = listOf("文本" to "txt", "Markdown" to "md", "JSON" to "json", "CSV" to "csv",
            "HTML" to "html", "Python" to "py", "JavaScript" to "js", "Kotlin" to "kt")
        val body = column().apply { pad(22, 12, 22, 0) }
        val field = input("例如 笔记.md", "未命名.txt")
        field.filters = arrayOf(InputFilter.LengthFilter(180))
        body.put(field, fill)
        body.put(label("可直接修改扩展名，或选择常用格式", 13, secondary, lines = 2), fill, top = 12)
        val tags = mutableListOf<TextView>()
        fun select() {
            val ext = field.text.toString().ext()
            tags.forEachIndexed { i, tag ->
                val on = ext == types[i].second
                tag.setTextColor(if (on) white else secondary)
                tag.background = shape(if (on) blue else pale, 9)
            }
        }
        for (group in listOf(types.take(3), types.subList(3, 6), types.drop(6))) {
            val line = row()
            group.forEachIndexed { index, (name, ext) ->
                val tag = label(name, 13, secondary, align = Gravity.CENTER)
                tag.setOnClickListener {
                    val base = field.text.toString().substringBeforeLast('.').ifBlank { "未命名" }
                    field.setText(getString(R.string.file_name, base, ext))
                    field.setSelection(0, base.length)
                }
                tags.add(tag)
                line.put(tag, 0, 44, 1f, left = if (index > 0) 6 else 0)
            }
            body.put(line, fill, top = 6)
        }
        field.changed { select() }
        select()
        val dialog = AlertDialog.Builder(this).setTitle("新建文件").setView(scroll(body))
            .setPositiveButton("创建", null).setNegativeButton("取消", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = field.text.toString().trim()
            when {
                name.isEmpty() || name == "." || name == ".." || name != displayName(name) ||
                    name.any { it in "/\\:*?\"<>|" } -> field.error = "请输入有效的文件名"
                !Formats.of(name).editable -> field.error = "请选择文本类文件的扩展名"
                else -> {
                    dialog.dismiss()
                    open(Document.new(name), preview = false)
                }
            }
        }
        field.setSelection(0, 3)
    }

    private fun launchPicker(intent: Intent, code: Int) {
        try {
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            @Suppress("DEPRECATION")
            startActivityForResult(intent, code)
        } catch (_: android.content.ActivityNotFoundException) {
            toast("未找到系统文件选择器。")
            if (code == SAVE) completeSave(null)
            if (code == TREE) { pendingLink = null; pendingImages = null }
        }
    }

    fun chooseFile() {
        launchPicker(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN)
    }

    fun chooseFolder(link: LinkTarget.Local? = null, refreshImages: (() -> Unit)? = null) {
        pendingLink = link
        pendingImages = refreshImages?.let { screen to it }
        launchPicker(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            if (link != null || refreshImages != null)
                screen.where.doc?.content?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
        }, TREE)
    }

    fun create(name: String, result: (Document?) -> Unit) {
        pendingSave = result
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(Formats.mimeForNew(name)).putExtra(Intent.EXTRA_TITLE, name)
        launchPicker(intent, SAVE)
    }

    private fun completeSave(doc: Document?) {
        val callback = pendingSave
        pendingSave = null
        if (callback == null && doc != null) toast("编辑会话已恢复，请重新保存。")
        callback?.invoke(doc)
    }

    @Deprecated("System picker result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || uri.scheme != "content") {
            if (requestCode == SAVE) completeSave(null)
            pendingLink = null
            pendingImages = null
            return
        }
        val flags = data.flags
        if (library.remember || requestCode == TREE) runCatching { files.persist(uri, flags) }
        when (requestCode) {
            OPEN -> fromUri(uri, flags, data.type.orEmpty())
            SAVE -> screen.work({
                files.metadata(uri, mimeHint = data.type.orEmpty(), writable = true)
            }, { completeSave(null); alert("无法创建文件", it.friendly()) }) { completeSave(it) }
            TREE -> {
                val link = pendingLink
                val images = pendingImages
                pendingLink = null
                pendingImages = null
                if (images != null && images.first !== screen) return
                val current = screen.where.doc
                screen.work({ files.root(uri.toString()) }, { alert("无法访问文件夹", it.friendly()) }) { tree ->
                    library.folder(tree)
                    if (images != null && current != null) screen.work({
                        files.attach(current, tree.tree, selected = true)
                            ?: throw UserError("请直接选择存放当前文档的文件夹，并确认文档未被替换。")
                    }, { alert("无法关联文件夹", it.friendly()) }) { base ->
                        if (screen.where.doc == current) {
                            // Preserve the editor's identity, unsaved changes and original write permission.
                            val attached = current.copy(tree = base.tree, parts = base.parts)
                            screen.where.doc = attached
                            library.opened(attached)
                            images.second()
                        }
                    }
                    else if (link == null || current == null) open(tree)
                    else screen.work({
                        val base = files.attach(current, tree.tree, selected = true)
                            ?: throw UserError("所选目录中未找到当前文件，请选择包含它的文件夹。")
                        base to files.link(base, link.path)
                    }, { linkError(it) }) { (base, target) ->
                        val attached = current.copy(tree = base.tree, parts = base.parts)
                        screen.where.doc = attached
                        library.opened(attached)
                        open(target, link.anchor)
                    }
                }
            }
        }
    }

    private fun fromUri(uri: Uri, flags: Int, mime: String, edit: Boolean = false) {
        val folders = library.folders
        val previous = library.recents.firstOrNull { it.doc.uri == uri.toString() }?.doc?.tree
        screen.work({
            val doc = files.metadata(uri, mimeHint = mime,
                writable = flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
            folders.firstNotNullOfOrNull {
                runCatching { files.attach(doc, it.tree, selected = it.tree == previous) }.getOrNull()
            } ?: doc
        }, { alert("打开失败", it.friendly()) }) { open(it, preview = if (edit) false else null) }
    }

    fun follow(document: Document, raw: String, jump: (String) -> Unit) {
        when (val link = Links.classify(raw)) {
            is LinkTarget.Blocked -> alert("未打开链接", link.reason)
            is LinkTarget.Section -> jump(link.anchor)
            is LinkTarget.External -> {
                val verb = when {
                    link.url.startsWith("mailto:") -> Intent.ACTION_SENDTO
                    link.url.startsWith("tel:") -> Intent.ACTION_DIAL
                    else -> Intent.ACTION_VIEW
                }
                val title = if (verb == Intent.ACTION_VIEW) "打开外部网页？" else "前往" + link.host + "？"
                val message = if (verb == Intent.ACTION_VIEW) "目标站点  " + link.host + "\n\n" + link.url else link.url
                confirm(title, message, "继续") {
                    val intent = Intent(verb, Uri.parse(link.url))
                    if (verb == Intent.ACTION_VIEW) intent.addCategory(Intent.CATEGORY_BROWSABLE)
                    try { startActivity(intent) }
                    catch (_: Exception) { toast("未安装可打开此链接的应用。") }
                }
            }
            is LinkTarget.Local -> {
                if (document.tree.isEmpty() && !document.sample && document.member.isEmpty()) {
                    AlertDialog.Builder(this).setTitle("打开本地链接")
                        .setMessage(link.path + "\n\n当前仅能访问这一个文件。选择它所在的文件夹即可解析相对路径，也可以直接选择目标文件。")
                        .setPositiveButton("关联文件夹") { _, _ -> chooseFolder(link) }
                        .setNeutralButton("选择文件") { _, _ -> chooseFile() }
                        .setNegativeButton("取消", null).show()
                } else screen.work({ files.link(document, link.path) }, { linkError(it) }) {
                    if (it.id == document.id) jump(link.anchor) else open(it, link.anchor)
                }
            }
        }
    }

    private fun linkError(e: Throwable) {
        confirm("无法打开本地链接", e.friendly(), "手动选择") { chooseFile() }
    }

    companion object {
        private const val OPEN = 1
        private const val TREE = 2
        private const val SAVE = 3
    }
}
