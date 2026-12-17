package app.lanye.editor.ui

import android.app.AlertDialog
import android.os.Build
import android.os.SystemClock
import android.text.*
import android.text.style.ForegroundColorSpan
import android.view.*
import android.widget.*
import app.lanye.editor.R
import app.lanye.editor.core.*
import app.lanye.editor.data.*
import java.util.UUID
import java.util.concurrent.Future

class TextPane(s: DocumentScreen, private val source: TextSource) : Pane(s) {
    private val edit = SourceEdit(a)
    private val search = SearchBar(a, edit) { closeSearch() }
    private val stage = FrameLayout(a)
    private val strip = a.row()
    private val status = a.label("", 12, secondary)
    private val undo = a.icon(R.drawable.ic_undo, "撤销") { move(false) }
    private val redo = a.icon(R.drawable.ic_redo, "重做") { move(true) }
    private val saveButton = a.icon(R.drawable.ic_save, "保存", blue) { save() }
    private val history = History()
    private val quickKeys = QuickKeys(a, edit, history)
    private val draftId = source.draft?.id ?: TextCodec.hash(UUID.randomUUID().toString().toByteArray())
    private var original = if (source.draft == null) source.decoded.text else null
    private var savedFormat: TextFormat? = if (source.draft == null) source.decoded.format else null
    private var format = source.decoded.format
    private var savedHash = source.hash
    private var switching = false
    private var saving = false
    private var discarded = false
    private var dirty = source.draft != null
    private var preview = where.immersive || (where.preview ?: doc.kind.previewFirst)
    override val previewing get() = preview
    private var reader: Reader? = null
    private var grid: Grid? = null
    private var previewTask: Future<*>? = null
    private var highlightTask: Future<*>? = null
    private var serial = 0
    private var rendered = 0
    private var draftSerial = -1
    private var previousTop = 0
    private var previousPoint: ReadingPoint? = null
    private var previousCell = 0 to 0
    private val colorize = Runnable { paintTokens() }
    private val updateDraft = Runnable { queueDraft() }
    private val position = Runnable { updatePosition() }
    private var showSaveTime = false
    private val isTable get() = doc.kind == Kind.TABLE
    private val kind get() = doc.kind

    override fun start() {
        val find = Action(R.drawable.ic_search, "查找和替换") { find() }
        header("", listOf(find))
        bar.addView(saveButton, bar.childCount - 1, LayoutParams(a.dp(48), a.dp(48)))
        put(search, fill)
        search.dismiss()
        put(stage, fill, 0, 1f)
        status.tap(pale, radius = 0) { goLine() }
        status.pad(16, 0)
        put(status, fill, 30)
        put(quickKeys, fill, 44)
        quickKeys.visibility = GONE
        divider()
        put(strip, fill, 56)
        edit.hint = "开始输入…"
        edit.setText(source.decoded.text, TextView.BufferType.EDITABLE)
        edit.cursorChanged = {
            removeCallbacks(position)
            postDelayed(position, 45)
        }
        edit.historyMove = { move(it) }
        edit.addTextChangedListener(watcher)
        val pos = where.pos.coerceAtLeast(0)
        if (preview) {
            edit.setSelection(0)
            if (isTable) previousCell = pos to 0 else previousTop = pos
            previousPoint = where.point
        } else edit.setSelection(pos.coerceAtMost(edit.length()))
        renderMode()
        readingArea(stage, toolbar = isTable)
        if (!preview) {
            if (where.anchor.isNotEmpty()) { val jump = where.anchor; where.anchor = ""; jump(jump) }
            else if (pos > 0) edit.reveal(pos)
            if (doc.fresh && source.draft == null) edit.showKeyboard()
        }
        if (source.draft != null) a.toast("已恢复本地草稿，保存后才会写入文件。")
    }

    private val watcher = object : TextWatcher {
        var before = ""
        override fun beforeTextChanged(t: CharSequence, start: Int, count: Int, after: Int) {
            if (!switching) before = t.subSequence(start, start + count).toString()
        }
        override fun onTextChanged(t: CharSequence, start: Int, beforeCount: Int, count: Int) {
            if (!switching) history.record(start, before, t.subSequence(start, start + count).toString(), SystemClock.uptimeMillis())
            before = ""
        }
        override fun afterTextChanged(t: Editable) {
            edit.resetLines()
            serial++
            dirty = original == null || original?.length != t.length || savedFormat != format ||
                !TextUtils.equals(original, t)
            showSaveTime = false
            if (!preview) search.sourceChanged()
            updated()
        }
    }

    private fun updated() {
        updateBar()
        removeCallbacks(position)
        postDelayed(position, 50)
        removeCallbacks(colorize)
        if (!preview) postDelayed(colorize, 230)
        removeCallbacks(updateDraft)
        if (prefs.drafts) postDelayed(updateDraft, 700)
    }

    private fun updateBar() {
        title.text = doc.name
        val state = when {
            saving -> "正在保存…"
            dirty -> "未保存"
            doc.fresh -> "新文件"
            doc.sample -> "示例 · 可另存"
            doc.member.isNotEmpty() -> "压缩包内 · 可另存"
            !doc.writable -> "只读来源 · 可另存"
            showSaveTime -> "已保存"
            preview -> "阅读"
            else -> format.title
        }
        detail.setTextColor(if (dirty) deep else muted)
        detail.text = a.getString(R.string.pair,
            if (kind == Kind.CODE) doc.name.ext().uppercase().ifBlank { "代码" } else kind.title, state)
        undo.enabled(history.canUndo && !saving)
        redo.enabled(history.canRedo && !saving)
        saveButton.enabled(!saving)
    }

    private fun updatePosition() {
        if (preview || !s.active) return
        val cursor = edit.selectionStart.coerceAtLeast(0)
        val number = edit.lines.number(cursor)
        val column = cursor - edit.lines.offset(number) + 1
        val selection = kotlin.math.abs(edit.selectionEnd - edit.selectionStart)
        val count = if (selection > 0) "已选 $selection" else edit.length().toString() + " 字符"
        status.text = a.getString(R.string.cursor_status, number, column, count, format.title, format.linesTitle)
    }

    private fun paintTokens() {
        highlightTask?.cancel(true)
        if (preview || !s.active) return
        if (!prefs.syntax || edit.length() > TextCodec.COLOR_CHARS || kind == Kind.TEXT || isTable) {
            edit.colors(emptyList())
            return
        }
        val data = edit.text.toString()
        val revision = serial
        val type = kind
        val ext = doc.name.ext()
        highlightTask = s.work({ Highlight.scan(data, type, ext) }, {}) {
            if (!preview && revision == serial) edit.colors(it)
        }
    }

    private fun queueDraft() {
        if (discarded || !prefs.drafts) return
        if (!dirty) {
            if (where.draft.isNotEmpty()) {
                a.drafts.delete(draftId)
                where.draft = ""
                draftSerial = -1
            }
            return
        }
        if (draftSerial == serial) return
        draftSerial = serial
        where.draft = draftId
        a.drafts.update(Draft(draftId, doc, edit.text.toString(), format, savedHash, edit.selectionStart.coerceAtLeast(0))) {
            post { if (s.active) a.toast("无法暂存草稿，请及时保存。") }
        }
    }

    private fun renderMode(sourceOffset: Int? = null, keepReading: Boolean = where.immersive) {
        if (!preview) exitReading()
        where.preview = preview
        readingMode?.extraToolbar(null)
        readingMode?.sync()
        previewTask?.cancel(true)
        rendered++
        val renderId = rendered
        grid?.let { previousCell = it.firstRow to it.firstCol }
        reader?.let { previousTop = it.scrollY; previousPoint = it.point() }
        reader = null
        grid = null
        // An attached but GONE EditText can still run a zero-width layout in onPreDraw.
        // This is very expensive for unbroken text such as an inline Base64 image.
        if (preview) {
            stage.hideKeyboard()
            edit.clearFocus()
            search.dismiss()
        }
        if (preview || edit.parent !== stage) stage.removeAllViews()
        adjustKeyboard()
        renderStrip()
        updateBar()
        if (!preview) {
            edit.style(prefs, kind)
            if (edit.parent == null) stage.addView(edit, FrameLayout.LayoutParams(fill, fill))
            updatePosition()
            paintTokens()
            return
        }
        val data = edit.text.toString()
        val type = kind
        val ext = doc.name.ext()
        val syntax = prefs.syntax
        stage.addView(a.loading("正在排版"), FrameLayout.LayoutParams(fill, fill))
        previewTask = s.work({
            fun styled(reading: Reading) = if (syntax) reading.highlighted(type, ext) else reading
            try {
                when {
                    sourceOffset != null -> styled(Markup.plain(data))
                    type == Kind.TABLE -> Delimited.parse(data, Delimited.detect(data, ext))
                    type == Kind.JSON -> styled(Markup.plain(JsonTools.format(data)))
                    else -> styled(Markup.parse(data, type))
                }
            } catch (error: Exception) {
                if (!keepReading || (error !is JsonTools.Syntax && error !is UserError)) throw error
                // A malformed linked JSON or CSV is still readable without opening an editor.
                styled(Markup.plain(data).copy(note = "已按原文显示。" + error.friendly()))
            }
        }, { failure ->
            if (renderId == rendered) {
                preview = false
                renderMode()
                if (failure is JsonTools.Syntax) syntaxError(failure)
                else a.alert("已切换到源码", failure.friendly())
            }
        }) { result ->
            if (renderId != rendered) return@work
            stage.removeAllViews()
            when (result) {
                is Delimited -> {
                    val cell = previousCell
                    val view = Grid(s, result, cell.first, cell.second, ::cellChanged, ::follow)
                    grid = view
                    readingMode?.extraToolbar(view.controls)
                    view.readingChanged(clearReading)
                    stage.addView(view, FrameLayout.LayoutParams(fill, fill))
                    if (cell.first > 0 || cell.second > 0) view.focus(cell.first, cell.second)
                }
                is Reading -> {
                    val view = Reader(s, result, follow = ::follow)
                    reader = view
                    view.showTools(!clearReading)
                    if (sourceOffset != null) view.revealLine(data, sourceOffset)
                    else if (where.anchor.isEmpty()) view.restore(previousTop, previousPoint)
                    stage.addView(view, FrameLayout.LayoutParams(fill, fill))
                }
            }
            if (where.anchor.isNotEmpty()) {
                val anchor = where.anchor
                where.anchor = ""
                jump(anchor)
            }
        }
    }

    private fun cellChanged(newText: String, row: Int, column: Int) {
        history.separate()
        edit.text.replace(0, edit.length(), newText)
        grid = null
        previousCell = row to column
        renderMode()
    }

    override fun enterReading() {
        if (!preview) {
            preview = true
            renderMode(keepReading = true)
        }
        super.enterReading()
    }

    override fun readingChanged(clear: Boolean) {
        grid?.readingChanged(clear)
        reader?.showTools(!clear)
        if (!clear) adjustKeyboard()
    }

    override fun readingEdges(head: Int, foot: Int) {
        reader?.edges(head, foot)
        grid?.edges(head, foot)
    }

    private fun renderStrip() {
        strip.removeAllViews()
        strip.pad(10, 4)
        val mode = if (preview) {
            if (isTable) "源码" else "编辑"
        } else if (isTable) "表格" else "阅读"
        val modeIcon = if (preview) R.drawable.ic_edit else if (isTable) R.drawable.ic_table else R.drawable.ic_eye
        val switch = a.row(Gravity.CENTER).apply {
            tap(if (preview) blue else tint, 12) {
                preview = !preview
                renderMode()
                if (!preview) edit.requestFocus()
            }
            put(a.glyph(modeIcon, if (preview) white else blue), 20, 20)
            put(a.label(mode, 15, if (preview) white else blue, true), left = 6)
        }
        strip.put(switch, 90, 46)
        if (preview && !isTable) {
            val wide = resources.configuration.screenWidthDp >= 350
            val focus = a.row(Gravity.CENTER).apply {
                contentDescription = readingAction.title
                tooltipText = readingAction.title
                tap(radius = 12, action = readingAction.run)
                put(a.glyph(readingAction.icon, blue), 20, 20)
                if (wide) put(a.label("清屏", 15, blue, true), left = 6)
            }
            strip.put(focus, if (wide) 84 else 46, 46, left = 4)
        }
        strip.put(Space(a), 0, 1, 1f)
        if (!preview || isTable) {
            strip.put(undo, 46, 48)
            strip.put(redo, 46, 48)
        }
        val tools = when {
            isTable && preview -> Action(R.drawable.ic_table, "表格操作") { grid?.options() }
            kind == Kind.JSON -> Action(R.drawable.ic_format, "JSON 工具") { jsonTools() }
            kind == Kind.MARKDOWN || kind == Kind.HTML ->
                Action(R.drawable.ic_list, "文档目录") { if (preview) reader?.outline() else sourceOutline() }
            else -> Action(R.drawable.ic_link, "文中链接") { links() }
        }
        strip.put(a.icon(tools.icon, tools.title, blue, tools.run), 46, 48)
        if (preview && !isTable && tools.icon != R.drawable.ic_link)
            strip.put(a.icon(R.drawable.ic_link, "链接列表", blue) { links() }, 46, 48)
        strip.put(a.icon(R.drawable.ic_font, "阅读与编辑设置") { typography() }, 46, 48)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { if (s.active) adjustKeyboard() }
    }

    private fun adjustKeyboard() {
        if (clearReading) return
        val ime = if (Build.VERSION.SDK_INT >= 30) {
            rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        } else height > 0 && rootView.height - height > a.dp(140)
        val compact = ime && height in 1..a.dp(290)
        val keys = !compact && ime && !preview && search.visibility != VISIBLE && kind != Kind.TEXT
        if (keys) quickKeys.bind(kind)
        quickKeys.visibility = if (keys) VISIBLE else GONE
        status.visibility = if (preview || compact || keys || search.visibility == VISIBLE) GONE else VISIBLE
        strip.visibility = if (compact && !preview) GONE else VISIBLE
    }

    private fun typography() {
        a.typography { if (s.active) renderMode() }
    }

    private fun move(forward: Boolean) {
        val step = (if (forward) history.redo() else history.undo()) ?: return
        switching = true
        try {
            edit.text.replace(step.start, step.start + step.old.length, step.new)
            edit.setSelection((step.start + step.new.length).coerceAtMost(edit.length()))
        } finally { switching = false }
        if (preview) renderMode()
        else edit.reveal(step.start + step.new.length)
        updateBar()
    }

    private fun find(replace: Boolean = false) {
        if (preview) { preview = false; renderMode() }
        search.begin(replace)
        adjustKeyboard()
    }

    private fun closeSearch() {
        search.dismiss()
        search.hideKeyboard()
        edit.requestFocus()
        edit.setSelection(edit.selectionEnd.coerceAtLeast(0))
        adjustKeyboard()
    }

    private fun goLine() {
        val count = edit.lines.count
        a.prompt("跳转到行", "", "请输入 1–$count", numbers = true, ok = "跳转") {
            val n = it.toIntOrNull() ?: 0
            if (n in 1..count) goOffset(edit.lines.offset(n)) else a.toast("行号超出范围")
        }
    }

    private fun goOffset(start: Int) {
        if (preview) { preview = false; renderMode() }
        edit.requestFocus()
        edit.reveal(start)
    }

    private fun sourceHeadings(): List<Pair<String, Int>> {
        val text = edit.text.toString()
        val pattern = if (kind == Kind.HTML) Regex("(?i)<h[1-6][^>]*>([^<]+)") else Regex("(?m)^ {0,3}#{1,6}\\s+(.+)$")
        return pattern.findAll(text).take(500).map { it.groupValues[1].trim() to it.range.first }.toList()
    }

    private fun sourceOutline() {
        val titles = sourceHeadings()
        if (titles.isEmpty()) { a.toast("没有找到标题"); return }
        AlertDialog.Builder(a).setTitle("文档目录").setItems(titles.map { it.first.take(100) }.toTypedArray()) { _, i ->
            goOffset(titles[i].second)
        }.setNegativeButton("取消", null).show()
    }

    private fun follow(raw: String) = a.follow(doc, raw, ::jump)
    private fun jump(raw: String) {
        if (reader?.jump(raw) == true) return
        val line = Links.lineAnchor(raw)
        if (line != null) {
            if (line > edit.lines.count) { a.toast("行号超出范围"); return }
            val offset = edit.lines.offset(line)
            if (!clearReading) goOffset(offset)
            else if (reader?.revealLine(edit.text, offset) != true) renderMode(sourceOffset = offset)
            return
        }
        if (clearReading) { a.toast("未找到文内位置"); return }
        if (raw.isBlank() || raw == "top") { goOffset(0); return }
        val target = sourceHeadings().firstOrNull { Links.slug(it.first) == Links.slug(raw) }
        if (target == null) a.toast("未找到文内位置") else goOffset(target.second)
    }

    private fun links() {
        val fromReader = reader?.reading?.links().orEmpty()
        fun show(all: List<String>) {
            val values = all.distinct().take(300)
            if (values.isEmpty()) { a.toast("当前文档没有识别到链接"); return }
            val labels = values.map { link ->
                SpannableString(link.take(160)).apply {
                    setSpan(ForegroundColorSpan(Paper.link), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            AlertDialog.Builder(a).setTitle("文中链接").setItems(labels.toTypedArray()) { _, i ->
                follow(values[i])
            }.setNegativeButton("取消", null).show()
        }
        if (fromReader.isNotEmpty()) show(fromReader)
        else {
            val data = edit.text.toString()
            val current = kind
            s.work({
                if (current == Kind.MARKDOWN || current == Kind.HTML) {
                    Markup.parse(data, current).links()
                } else Links.find(data.take(TextCodec.PREVIEW_CHARS)).map { it.href }
            }) { show(it) }
        }
    }

    private fun jsonTools() {
        a.sheet("JSON 工具", listOf(
            Action(R.drawable.ic_check, "校验语法", "出错时跳转到相应的行和列") { json(null) },
            Action(R.drawable.ic_format, "格式化", "使用两个空格缩进，保留原始数值") { json(false) },
            Action(R.drawable.ic_code, "压缩为一行") { json(true) }
        ))
    }

    private fun json(compact: Boolean?) {
        val data = edit.text.toString()
        val revision = serial
        s.work({ JsonTools.format(data, compact ?: true) }, { e ->
            if (e is JsonTools.Syntax) syntaxError(e) else a.alert("无法格式化", e.friendly())
        }) { result ->
            if (revision != serial) return@work
            if (compact == null) a.toast("JSON 语法正确")
            else if (data != result) {
                if (preview) { preview = false; renderMode() }
                history.separate()
                edit.text.replace(0, edit.length(), result)
                edit.reveal(0)
                a.toast(if (compact) "已压缩" else "已格式化")
            } else a.toast("内容无需修改")
        }
    }

    private fun syntaxError(error: JsonTools.Syntax) {
        goOffset(error.offset)
        a.alert("JSON 语法错误", error.message.orEmpty())
    }

    override fun menu() {
        val options = buildList {
            add(readingAction)
            add(Action(R.drawable.ic_save, "另存为", "在系统文件选择器中选择名称和位置") { save(true) })
            add(Action(R.drawable.ic_search_replace, "查找与替换") { find(true) })
            add(Action(R.drawable.ic_copy, "复制全部文本", "复制当前源码到系统剪贴板") {
                a.copyText(edit.text)
            })
            if (kind == Kind.JSON) add(Action(R.drawable.ic_format, "JSON 工具") { jsonTools() })
            if (isTable && preview) add(Action(R.drawable.ic_table, "表格操作") { grid?.options() })
            add(Action(R.drawable.ic_list, "跳转到行", edit.lines.count.toString() + " 行") { goLine() })
            add(Action(R.drawable.ic_link, "文中链接") { links() })
            add(Action(R.drawable.ic_text, "编码与换行", format.title + "  ·  " + format.linesTitle) { encoding() })
            addAll(commonActions(edit.length().toString() + " 字符  ·  " + edit.lines.count + " 行\n" + format.title + "  ·  " + format.linesTitle))
        }
        a.sheet(doc.name, options)
    }

    private fun encoding() {
        val options = buildList {
            if (!doc.fresh) add(Action(R.drawable.ic_open, "重新以指定编码读取", "用于修正显示乱码") {
                if (dirty) { a.alert("有未保存的修改", "请先保存或另存，避免重新读取时丢失修改。"); return@Action }
                AlertDialogHelper.chooseEncoding(a) { charset ->
                    val file = doc
                    s.work({
                        val data = files.input(file).use { it.bounded(TextCodec.EDIT_BYTES) }
                        TextSource(TextCodec.decode(data, charset), TextCodec.hash(data))
                    }) { loaded ->
                        if (!dirty) {
                            where.pos = 0
                            s.replaceText(loaded)
                        }
                    }
                }
            })
            add(Action(R.drawable.ic_text, "保存编码", format.title) {
                AlertDialogHelper.chooseEncoding(a) { name ->
                    setFormat(format.copy(charset = name, bom = name.startsWith("UTF-16")))
                }
            })
            if (format.charset.startsWith("UTF")) add(Action(R.drawable.ic_document,
                if (format.bom) "移除 BOM 标记" else "添加 BOM 标记") { setFormat(format.copy(bom = !format.bom)) })
            add(Action(R.drawable.ic_wrap, "换行符", format.linesTitle) {
                AlertDialog.Builder(a).setTitle("统一换行符").setItems(arrayOf("LF · Android / Linux", "CRLF · Windows", "CR")) { _, i ->
                    setFormat(format.copy(eol = Eol.entries[i], mixed = null))
                }.setNegativeButton("取消", null).show()
            })
        }
        a.sheet("编码与换行", options)
    }

    private fun setFormat(value: TextFormat) {
        if (value == format) return
        format = value
        dirty = savedFormat != format || !TextUtils.equals(original, edit.text)
        serial++
        updated()
        a.toast("保存时将使用 " + value.title + "  ·  " + value.linesTitle)
    }

    private fun save(copy: Boolean = false, after: (() -> Unit)? = null) {
        if (saving) return
        if (!copy && !dirty && doc.canOverwrite) {
            a.toast("没有待保存的修改")
            after?.invoke()
            return
        }
        saving = true
        updateBar()
        queueDraft()
        val text = edit.text.toString()
        val snapshot = format
        val old = doc
        val revision = serial
        val create = copy || !doc.canOverwrite
        val hash = if (create) null else savedHash
        fun finish() { saving = false; updateBar() }
        fun write(target: Document, bytes: ByteArray) {
            s.work({
                val saved = files.save(target, bytes, hash)
                saved to TextCodec.hash(bytes)
            }, { error ->
                finish()
                if (error is ChangedFile) {
                    a.confirm("文件已经变化", "原文件和打开时的内容不同。你的修改仍然保留，可以另存为新文件。", "另存为") {
                        save(true, after)
                    }
                } else {
                    a.confirm("未能保存", error.friendly(), "另存为") { save(true, after) }
                }
            }) { (saved, newHash) ->
                s.doc = saved
                original = text
                savedFormat = snapshot
                savedHash = newHash
                history.separate()
                prefs.opened(saved)
                dirty = serial != revision && (format != snapshot || !TextUtils.equals(text, edit.text))
                if (!dirty) {
                    a.drafts.delete(draftId)
                    where.draft = ""
                    draftSerial = -1
                } else {
                    draftSerial = -1
                    queueDraft()
                }
                showSaveTime = true
                finish()
                if (old.kind != saved.kind) renderMode()
                a.toast(if (dirty) "已保存上一版，仍有新的修改" else "已保存 · " + saved.name)
                if (!dirty) after?.invoke()
            }
        }
        s.work({
            val bytes = TextCodec.encode(text, snapshot)
            if (bytes.size > TextCodec.EDIT_BYTES) throw UserError("保存后将超过 4 MB 编辑上限，请分成较小的文件。")
            bytes
        }, { finish(); a.alert("无法保存", it.friendly()) }) { bytes ->
            if (create) {
                a.create(old.name) { dest ->
                    if (dest == null) finish() else if (s.active) write(dest, bytes)
                }
            } else write(old, bytes)
        }
    }

    override fun leave(next: () -> Unit) {
        if (saving) { a.toast("正在保存，请稍候"); return }
        if (!dirty) { next(); return }
        AlertDialog.Builder(a).setTitle("保存修改？")
            .setMessage("「" + doc.name + "」还有未保存的修改。")
            .setPositiveButton(if (doc.canOverwrite) "保存" else "另存为") { _, _ -> save(after = next) }
            .setNegativeButton("放弃修改") { _, _ ->
                discarded = true
                removeCallbacks(updateDraft)
                a.drafts.delete(draftId)
                where.draft = ""
                next()
            }
            .setNeutralButton("取消", null).show()
    }

    override fun back(): Boolean {
        if (search.visibility == VISIBLE) { closeSearch(); return true }
        return false
    }

    override fun checkpoint() {
        where.point = if (preview && !isTable) reader?.point() ?: previousPoint.takeIf { reader == null } else null
        where.pos = when {
            preview && grid != null -> grid?.firstRow ?: 0
            preview -> reader?.scrollY ?: previousTop
            else -> edit.selectionStart.coerceAtLeast(0)
        }
        queueDraft()
    }

    override fun shortcut(key: KeyEvent): Boolean {
        when (key.keyCode) {
            KeyEvent.KEYCODE_S -> save(key.isShiftPressed)
            KeyEvent.KEYCODE_Z -> move(key.isShiftPressed)
            KeyEvent.KEYCODE_Y -> move(true)
            KeyEvent.KEYCODE_F -> find()
            KeyEvent.KEYCODE_H -> find(true)
            KeyEvent.KEYCODE_G -> goLine()
            else -> return false
        }
        return true
    }

    override fun stop() {
        removeCallbacks(colorize)
        removeCallbacks(updateDraft)
        removeCallbacks(position)
        highlightTask?.cancel(true)
        previewTask?.cancel(true)
    }
}
