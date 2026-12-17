package app.lanye.editor.ui

import android.app.AlertDialog
import android.content.Intent
import android.view.Gravity
import android.widget.*
import app.lanye.editor.BuildConfig
import app.lanye.editor.MainActivity
import app.lanye.editor.R
import app.lanye.editor.core.formatBytes
import app.lanye.editor.data.Document
import java.text.DateFormat
import java.util.Date

fun MainActivity.properties(doc: Document, extra: String = "") {
    val lines = buildList {
        add(doc.name)
        add(doc.kind.title + "  ·  " + formatBytes(doc.size))
        if (doc.mime.isNotEmpty()) add(doc.mime)
        if (doc.parts.isNotEmpty()) add("位置  " + doc.parts.joinToString(" / "))
        if (doc.member.isNotEmpty()) add("压缩包内  " + doc.member)
        if (doc.modified > 0) add("修改于  " + DateFormat.getDateTimeInstance().format(Date(doc.modified)))
        if (extra.isNotBlank()) add(extra)
        if (doc.kind.editable) add(if (doc.canOverwrite) "可保存到原文件" else "可另存为副本")
    }
    alert("文件信息", lines.joinToString("\n\n"))
}

fun MainActivity.openWith(doc: Document) {
    if (doc.sample || doc.fresh || doc.member.isNotEmpty()) {
        toast("请先把文件另存到设备。")
        return
    }
    confirm("用其他应用打开？", "所选应用将获得「" + doc.name + "」的一次性读取授权。", "选择应用") {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(doc.content, doc.mime.ifBlank { "*/*" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(intent, "选择应用").putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(componentName))
        try { startActivity(chooser) }
        catch (_: Exception) { toast("没有找到可打开此格式的应用。") }
    }
}

private fun MainActivity.switchRow(body: LinearLayout, title: String, desc: String, initial: Boolean,
                                   set: (Boolean) -> Unit) {
    val toggle = Switch(this).apply {
        isChecked = initial
        contentDescription = title
        setOnCheckedChangeListener { _, value -> set(value) }
    }
    val row = row().apply {
        tap { toggle.toggle() }
        pad(4, 9)
        minimumHeight = dp(54)
        val detail = column()
        detail.put(label(title, 16, ink), fill)
        if (desc.isNotEmpty()) detail.put(label(desc, 13, secondary, lines = 0), fill, top = 4)
        put(detail, 0, wrap, 1f, right = 10)
        put(toggle, h = 48)
    }
    body.put(row, fill)
}

fun MainActivity.settings(refresh: () -> Unit) {
    val body = column().apply { pad(20, 8, 20, 12) }
    fun group(text: String) { body.put(label(text, 14, blue, true), fill, top = 14, bottom = 2) }
    fun link(title: String, action: () -> Unit) {
        val r = row().apply {
            tap(action = action)
            pad(4, 0)
            put(label(title, 16, ink), 0, 52, 1f)
            put(glyph(R.drawable.ic_next, muted), 18, 18)
        }
        body.put(r, fill)
    }
    group("阅读与编辑")
    link("字号、行距与代码显示") { typography {} }
    switchRow(body, "显示示例文件", "", library.showSamples) { library.showSamples = it }
    group("本地与隐私")
    switchRow(body, "自动加载 HTTPS 图片", "阅读时向图片站点请求插图。对方可获知你的 IP 和访问时间。关闭后可逐张点按加载。", library.remoteImages) {
        library.remoteImages = it
    }
    switchRow(body, "保留最近记录", "记录文件位置和阅读进度，关闭时清除未收藏记录。", library.remember) {
        library.remember = it
    }
    switchRow(body, "自动保留编辑草稿", "未保存的修改暂存在此设备上。保存或放弃后移除对应草稿。", library.drafts) {
        library.drafts = it
    }
    link("清理本地数据") {
        sheet("清理本地数据", listOf(
            Action(R.drawable.ic_history, "清空最近记录", "保留收藏和文件夹") {
                library.clearHistory()
                refresh()
                toast("已清空")
            },
            Action(R.drawable.ic_trash, "删除全部草稿", "无法恢复，原文件不受影响", red) {
                confirm("删除全部草稿？", "这些未保存的修改将丢失。", "删除") {
                    drafts.clear()
                    refresh()
                }
            },
            Action(R.drawable.ic_shield, "释放所有文件授权", "同时清除最近记录、收藏和授权文件夹", red) {
                confirm("释放所有授权？", "需要重新选择文件才能访问。原文件和草稿会保留。", "释放") {
                    library.folders.forEach { library.forgetFolder(it.tree) }
                    library.recents.forEach { library.remove(it.doc) }
                    contentResolver.persistedUriPermissions.forEach { files.release(it.uri.toString()) }
                    refresh()
                    toast("已释放")
                }
            }
        ))
    }
    if (noBackupFilesDir.listFiles().orEmpty().any { it.name.startsWith("before-") }) {
        link("查看写入异常的恢复文件") { recoveryFiles() }
    }
    group("关于蓝页  " + BuildConfig.VERSION_NAME)
    body.put(label("文件在设备上处理。应用仅为加载 HTTPS 插图联网，不上传文档，不收集统计数据。云盘文件和外部链接由相应应用处理。",
        14, secondary, lines = 0), fill, top = 6, bottom = 6)
    link("开源组件许可") {
        val value = assets.open("notices.txt").bufferedReader().use { it.readText() }
        alert("开源组件许可", value)
    }
    AlertDialog.Builder(this).setTitle("设置").setView(scroll(body)).setPositiveButton("完成", null)
        .setOnDismissListener { refresh() }.show()
}

private fun MainActivity.recoveryFiles() {
    val backups = noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith("before-") }
    if (backups.isEmpty()) { toast("没有需要恢复的文件"); return }
    sheet("写入前的内容", backups.map { file ->
        Action(R.drawable.ic_history, DateFormat.getDateTimeInstance().format(Date(file.lastModified())), formatBytes(file.length())) {
            sheet("恢复文件", listOf(
                Action(R.drawable.ic_save, "导出原始字节") {
                    create("恢复文件.txt") { destination ->
                        if (destination != null) screen.work({ files.save(destination, file.readBytes(), null) }) {
                            toast("已导出")
                        }
                    }
                },
                Action(R.drawable.ic_trash, "删除此恢复文件", color = red) {
                    confirm("确认删除？", "删除后无法恢复。", "删除") { file.delete() }
                }
            ))
        }
    })
}

fun MainActivity.typography(onApply: () -> Unit) {
    val body = column().apply { pad(20, 12, 20, 0) }
    val preview = label("纸上得来终觉浅，绝知此事要躬行。\nBlue skies, clear pages.", library.fontSize,
        ink, lines = 0).apply {
        background = shape(pale, 12)
        pad(14)
        setLineSpacing(dp(library.spacing.toFloat()), 1f)
    }
    body.put(preview, fill, bottom = 12)
    fun step(title: String, value: Int, range: IntRange, changed: (Int) -> Unit) {
        val r = row()
        var current = value
        val number = label(current.toString(), 16, blue, true, align = Gravity.CENTER)
        fun change(n: Int) {
            current = n.coerceIn(range)
            changed(current)
            number.text = getString(R.string.decimal, current)
        }
        r.put(label(title, 16), 0, wrap, 1f, left = 4)
        r.put(icon(R.drawable.ic_minus, "减小" + title, blue) { change(current - 1) }, 48, 48)
        r.put(number, 36, 48)
        r.put(icon(R.drawable.ic_add, "增大" + title, blue) { change(current + 1) }, 48, 48)
        body.put(r, fill)
    }
    step("字号", library.fontSize, 12..28) { library.fontSize = it; preview.textSize = it.toFloat() }
    step("行距", library.spacing, 0..16) {
        library.spacing = it
        preview.setLineSpacing(dp(it.toFloat()), 1f)
    }
    body.divider()
    switchRow(body, "源码自动换行", "阅读时，代码块始终自动换行。", library.wrap) { library.wrap = it }
    switchRow(body, "显示行号", "", library.numbers) { library.numbers = it }
    switchRow(body, "语法高亮", "同时用于编辑和阅读。长文件会简化高亮。", library.syntax) { library.syntax = it }
    AlertDialog.Builder(this).setTitle("阅读与编辑").setView(scroll(body)).setPositiveButton("完成", null)
        .setOnDismissListener { onApply() }.show()
}
