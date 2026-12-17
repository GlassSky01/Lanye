package app.lanye.editor.ui

import android.view.*
import android.widget.*
import app.lanye.editor.R
import app.lanye.editor.core.*
import app.lanye.editor.data.Document
import app.lanye.editor.data.friendly

class ArchivePane(s: DocumentScreen) : Pane(s) {
    private var all = emptyList<EntryInfo>()
    private var items = emptyList<EntryInfo>()
    private val list = ListView(a)
    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup?): View {
            val entry = items[position]
            val file = Document(doc.uri, entry.path.substringAfterLast('/'), size = entry.size,
                tree = doc.tree, parts = doc.parts, member = entry.path)
            val directory = entry.path.substringBeforeLast('/', "")
            val sub = formatBytes(file.size) + if (directory.isNotEmpty()) "  ·  $directory/" else ""
            return a.fileRow(file, sub) {
                when {
                    entry.size > 16L * 1024 * 1024 -> a.alert("无法预览", "压缩包内单个文件的预览上限是 16 MB。")
                    file.kind in setOf(Kind.OFFICE, Kind.ARCHIVE, Kind.BOOK) -> a.alert("无法预览", "请先在文件管理器中解压此文件。")
                    else -> a.open(file)
                }
            }
        }
    }

    override fun start() {
        header("压缩包 · 只读")
        val loading = a.loading("正在读取目录")
        put(loading, fill, 0, 1f)
        val file = doc
        s.work({ files.archive(file) { it.list().sortedBy { e -> e.path.lowercase() } } },
            { failure(it.friendly()) }) { entries ->
            removeView(loading)
            all = entries
            detail.text = a.getString(R.string.archive_size, entries.size, formatBytes(file.size))
            val field = a.input("查找压缩包内的文件", where.query)
            field.changed { where.query = it; filter() }
            put(field, fill, left = 16, right = 16, top = 12, bottom = 8)
            val empty = a.label("没有可显示的文件", 15, secondary, align = Gravity.CENTER)
            put(empty, fill, 0, 1f)
            list.emptyView = empty
            list.adapter = adapter
            list.dividerHeight = 1
            put(list, fill, 0, 1f)
            filter()
            list.setSelection(where.pos.coerceAtLeast(0))
        }
    }

    private fun filter() {
        items = all.filter { it.path.contains(where.query, true) }
        adapter.notifyDataSetChanged()
    }
    override fun checkpoint() { where.pos = list.firstVisiblePosition }
}
