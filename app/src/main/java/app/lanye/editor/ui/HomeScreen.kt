package app.lanye.editor.ui

import android.app.AlertDialog
import android.view.*
import android.widget.*
import app.lanye.editor.MainActivity
import app.lanye.editor.Place
import app.lanye.editor.R
import app.lanye.editor.core.*
import app.lanye.editor.data.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun recentTime(time: Long): String {
    val minutes = (System.currentTimeMillis() - time).coerceAtLeast(0L) / 60_000
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "${minutes} 分钟前"
        minutes < 24 * 60 -> "${minutes / 60} 小时前"
        minutes < 7 * 24 * 60 -> "${minutes / 1440} 天前"
        else -> SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(time))
    }
}

class HomeScreen(a: MainActivity, where: Place) : Screen(a, where) {
    private val head = a.row()
    private val tabs = a.row()
    private val feed = a.column()
    private val content = a.column()
    private val drafts = a.column()
    private var searching = where.query.isNotEmpty()
    private val scroller = a.scroll(content)

    override fun start() {
        put(head, fill, 64)
        renderHead()
        put(scroller, fill, 0, 1f)
        val tools = a.row().apply { pad(18, 10, 18, 16) }
        fun action(icon: Int, title: String, primary: Boolean, weight: Float, click: () -> Unit) {
            val color = if (primary) white else blue
            val r = a.row(Gravity.CENTER).apply {
                tap(if (primary) blue else tint, 14, action = click)
                put(a.glyph(icon, color), 22, 22)
                put(a.label(title, 15, color, true), left = 7)
            }
            tools.put(r, 0, 58, weight, left = if (primary) 0 else 10)
        }
        action(R.drawable.ic_open, "打开文件", true, 1.35f) { a.chooseFile() }
        action(R.drawable.ic_new_file, "新建", false, 1f) { a.newFile() }
        action(R.drawable.ic_folder, "文件夹", false, 1.1f) { a.chooseFolder() }
        content.put(tools, fill)
        content.put(drafts, fill)
        content.put(tabs, fill, 54)
        content.divider(20, 20)
        content.put(feed, fill)
        content.gap(24)
        render()
        loadDrafts()
        if (where.pos > 0) scroller.post { scroller.scrollTo(0, where.pos) }
    }

    private fun renderHead() {
        head.removeAllViews()
        head.pad(18, 0, 8, 0)
        if (searching) {
            val field = a.input("搜索文件或文件夹", where.query)
            field.changed {
                where.query = it
                render()
                scroller.scrollTo(0, 0)
            }
            head.put(field, 0, 48, 1f)
            head.put(a.icon(R.drawable.ic_close, "收起搜索") { exitSearch() }, 48, 48)
            field.showKeyboard()
        } else {
            head.put(a.glyph(R.drawable.brand, clear), 34, 34)
            head.put(a.label("蓝页", 24, ink, true), 0, wrap, 1f, left = 10)
            head.put(a.icon(R.drawable.ic_search, "搜索文件") { searching = true; renderHead() }, 48, 48)
            head.put(a.icon(R.drawable.ic_settings, "设置") {
                a.settings { render(); loadDrafts() }
            }, 48, 48)
        }
    }

    private fun loadDrafts() {
        work({ a.drafts.list() }) { list ->
            drafts.removeAllViews()
            for ((id, doc) in list) {
                val line = a.row().apply {
                    tap(pale, 12, rule) { a.open(doc, draft = id, preview = false) }
                    pad(14, 4, 4, 4)
                    put(a.glyph(R.drawable.ic_history, blue), 22, 22)
                    put(a.label("恢复草稿 · " + doc.name, 14, deep, true), 0, 48, 1f, left = 10)
                    put(a.icon(R.drawable.ic_close, "放弃草稿", secondary) {
                        a.confirm("放弃草稿？", "将删除「" + doc.name + "」的本地草稿。原文件不受影响。", "放弃") {
                            a.drafts.delete(id)
                            drafts.removeView(this)
                        }
                    }, 48, 48)
                }
                drafts.put(line, fill, left = 18, right = 18, bottom = 8)
            }
        }
    }

    private fun exitSearch() {
        where.query = ""
        searching = false
        hideKeyboard()
        renderHead()
        render()
    }

    override fun back(): Boolean {
        if (!searching) return false
        exitSearch()
        return true
    }

    override fun checkpoint() { where.pos = scroller.scrollY }
    override fun stop() { checkpoint(); super.stop() }
    override fun shortcut(key: KeyEvent): Boolean {
        if (key.keyCode != KeyEvent.KEYCODE_F) return false
        searching = true
        renderHead()
        return true
    }

    private fun render() {
        tabs.removeAllViews()
        tabs.pad(10, 0, 8, 0)
        for ((i, title) in listOf("最近", "收藏", "文件夹").withIndex()) {
            val selected = where.tab == i
            val tab = a.column(Gravity.CENTER_HORIZONTAL).apply {
                tap(radius = 8) { where.tab = i; render() }
                isSelected = selected
                pad(11, 0)
                put(a.label(title, if (selected) 18 else 16, if (selected) blue else secondary, selected), h = 49)
                val mark = View(a).apply { background = a.shape(if (selected) blue else clear, 3) }
                put(mark, 24, 3)
            }
            tabs.put(tab, h = 52)
        }
        tabs.put(Space(a), 0, 1, 1f)
        tabs.put(a.icon(R.drawable.ic_sort, "排序与管理", secondary) {
            val options = mutableListOf(
                Action(R.drawable.ic_clock, "按最近打开排序", color = if (!library.sortByName) blue else ink) {
                    library.sortByName = false; render()
                },
                Action(R.drawable.ic_sort, "按文件名排序", color = if (library.sortByName) blue else ink) {
                    library.sortByName = true; render()
                },
                Action(R.drawable.ic_book, if (library.showSamples) "隐藏示例文件" else "显示示例文件") {
                    library.showSamples = !library.showSamples; render()
                }
            )
            if (library.recents.isNotEmpty()) options.add(Action(R.drawable.ic_trash, "清空最近记录", color = red) {
                a.confirm("清空最近记录？", "保留收藏和授权文件夹，不会删除原文件。", "清空") {
                    library.clearHistory()
                    render()
                }
            })
            a.sheet("排序与管理", options)
        }, 48, 48)
        feed.removeAllViews()
        val term = where.query.trim()
        val recent = library.recents.filter { (where.tab == 0 || it.favorite) && it.doc.name.contains(term, true) }
        val entries = if (where.tab == 2) library.folders.filter { it.name.contains(term, true) }
            .map { Recent(it, 0, false) } else recent
        val sorted = if (library.sortByName) entries.sortedBy { it.doc.name.lowercase() } else entries
        if (sorted.isEmpty()) {
            val message = when {
                term.isNotEmpty() -> "没有匹配的文件"
                where.tab == 1 -> "还没有收藏"
                where.tab == 2 -> "还没有添加文件夹"
                !library.remember -> "最近记录已关闭"
                else -> "还没有最近文件"
            }
            val hint = when {
                term.isNotEmpty() -> "试试其他文件名或扩展名"
                where.tab == 1 -> "点文件旁的更多按钮，收藏常用文件"
                where.tab == 2 -> "添加后可浏览目录，跟随文档中的相对链接"
                !library.remember -> "可在设置中开启，或手动收藏常用文件"
                else -> "打开或新建文件后，就能在这里继续编辑"
            }
            val empty = a.column(Gravity.CENTER_HORIZONTAL).apply {
                pad(20, 26, 20, 30)
                if (term.isEmpty() && where.tab == 0) put(a.glyph(R.drawable.empty_files, clear), 154, 104)
                else put(a.glyph(if (where.tab == 1) R.drawable.ic_star else if (term.isEmpty()) R.drawable.ic_folder
                    else R.drawable.ic_search, blue, 16).apply { background = a.shape(tint, 22) }, 70, 70)
                put(a.label(message, 17, ink, true), top = 10)
                put(a.label(hint, 14, muted, lines = 2, align = Gravity.CENTER), fill, top = 7)
                if (where.tab == 2 && term.isEmpty()) put(a.button("添加文件夹") { a.chooseFolder() }, top = 16)
            }
            feed.put(empty, fill)
        } else {
            for ((i, item) in sorted.withIndex()) {
                val doc = item.doc
                val whenText = recentTime(item.time)
                val sub = if (doc.folder) "已授权文件夹" else listOf(doc.kind.title, formatBytes(doc.size), whenText).joinToString("  ·  ")
                val row = a.fileRow(doc, sub, item.favorite, { contextMenu(item) }) { a.open(doc) }
                feed.put(row, fill)
                if (i < sorted.lastIndex) feed.divider(78, 20)
            }
        }
        if (where.tab == 0 && library.showSamples) samples(term)
    }

    private fun samples(term: String) {
        val docs = Document.demos.filter { it.contains(term, true) }
        if (docs.isEmpty()) return
        feed.gap(8)
        val group = a.column().apply { background = a.shape(pale, 18) }
        val section = a.row().apply {
            pad(16, 0, 12, 0)
            put(a.label("示例文件", 16, ink, true), 0, wrap, 1f)
            put(a.label("可编辑并另存", 12, secondary))
        }
        group.put(section, fill, 50)
        val details = listOf("试试预览、目录与链接跳转", "在表格中直接编辑单元格", "校验并格式化数据", "代码高亮与行号")
        val inside = a.column().apply { background = a.shape(white, 13) }
        docs.forEachIndexed { index, name ->
            val doc = Document.demo(name)
            val row = a.fileRow(doc, details[Document.demos.indexOf(name)]) { a.open(doc) }
            row.pad(12, 8)
            row.minimumHeight = a.dp(68)
            inside.put(row, fill)
            if (index < docs.lastIndex) inside.divider(70, 14)
        }
        group.put(inside, fill, left = 6, right = 6, bottom = 6)
        feed.put(group, fill, left = 16, right = 16)
    }

    private fun contextMenu(item: Recent) {
        val doc = item.doc
        val actions = mutableListOf(Action(R.drawable.ic_open, "打开") { a.open(doc) })
        if (doc.folder) {
            actions.add(Action(R.drawable.ic_close, "移除文件夹并释放权限", color = red) {
                a.confirm("移除该文件夹？", "会同时移除此目录的最近记录和收藏。设备上的文件会保留。", "移除") {
                    library.forgetFolder(doc.tree)
                    render()
                }
            })
        } else {
            actions.add(Action(R.drawable.ic_star, if (item.favorite) "取消收藏" else "收藏") {
                library.opened(doc, !item.favorite)
                render()
            })
            actions.add(Action(R.drawable.ic_info, "文件信息") { a.properties(doc) })
            actions.add(Action(R.drawable.ic_close, "从列表移除", "同时取消收藏，保留原文件", red) {
                library.remove(doc)
                render()
            })
        }
        a.sheet(doc.name, actions)
    }
}

class FolderScreen(a: MainActivity, where: Place) : Screen(a, where) {
    private var all = emptyList<Document>()
    private var view = emptyList<Document>()
    private val filesList = ListView(a)
    private val folder = requireNotNull(where.doc)
    private val adapter = object : BaseAdapter() {
        override fun getCount() = view.size
        override fun getItem(position: Int) = view[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup?): View {
            val doc = view[position]
            val detail = if (doc.folder) "文件夹" else doc.kind.title + "  ·  " + formatBytes(doc.size)
            return a.fileRow(doc, detail, library.lookup(doc)?.favorite == true) { a.open(doc) }
        }
    }

    override fun start() {
        val head = navBar(folder.name)
        head.put(a.icon(R.drawable.ic_home, "回到首页") { a.home() }, 48, 48)
        put(head, fill)
        if (folder.parts.isNotEmpty()) {
            val path = library.folders.firstOrNull { it.tree == folder.tree }?.name.orEmpty() + "  /  " + folder.parts.joinToString("  /  ")
            put(a.label(path, 13, secondary).apply { ellipsize = android.text.TextUtils.TruncateAt.START }, fill, left = 20, right = 20, bottom = 12)
        }
        val field = a.input("在此文件夹中查找", where.query)
        put(field, fill, 48, left = 16, right = 16, bottom = 8)
        field.changed { where.query = it; filter() }
        val state = FrameLayout(a)
        put(state, fill, 0, 1f)
        state.addView(a.loading("正在读取文件夹"))
        work({ files.children(folder).sortedWith(compareBy<Document> { !it.folder }.thenBy { it.name.lowercase() }) },
            { e ->
                state.removeAllViews()
                state.addView(a.errorView(e.friendly(), "重新选择文件夹") { a.chooseFolder() })
            }) { docs ->
            state.removeAllViews()
            all = docs
            val empty = a.label("这里没有文件", 16, secondary, align = Gravity.CENTER)
            state.addView(empty, FrameLayout.LayoutParams(fill, fill))
            state.addView(filesList, FrameLayout.LayoutParams(fill, fill))
            filesList.emptyView = empty
            filesList.divider = android.graphics.drawable.ColorDrawable(rule)
            filesList.dividerHeight = 1
            filesList.adapter = adapter
            filter()
            if (where.pos >= 0) filesList.setSelection(where.pos)
        }
    }
    private fun filter() {
        view = if (where.query.isEmpty()) all else all.filter { it.name.contains(where.query, true) }
        adapter.notifyDataSetChanged()
    }
    override fun checkpoint() { where.pos = filesList.firstVisiblePosition }
    override fun stop() { checkpoint(); super.stop() }
}
