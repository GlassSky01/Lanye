package app.lanye.editor.ui

import android.content.*
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.os.*
import android.view.*
import android.widget.*
import app.lanye.editor.IPdf
import app.lanye.editor.PdfService
import app.lanye.editor.R
import app.lanye.editor.core.UserError
import app.lanye.editor.core.formatBytes
import app.lanye.editor.data.friendly
import java.io.File

class PdfPane(s: DocumentScreen) : Pane(s) {
    private val image = ZoomImage(a)
    private val indicator = a.label("", 15, ink, true, align = Gravity.CENTER)
    private val previous = a.icon(R.drawable.ic_prev, "上一页", blue) { show(index - 1) }
    private val next = a.icon(R.drawable.ic_next, "下一页", blue) { show(index + 1) }
    private val state = a.loading("正在渲染页面")
    private var index = 0
    private var count = 0
    private var bound = false
    private var rendering = false
    private var latest = Bundle()
    private var pdf: IPdf? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (!s.active) return
            val api = IPdf.Stub.asInterface(service)
            pdf = api
            val file = doc
            s.work({
                val temp = files.scratch(file, 192L * 1024 * 1024)
                try {
                    val pages = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { api.open(it) }
                    if (pages < 0) throw UserError("此 PDF 已加密，请使用支持密码的阅读器。")
                    if (pages < 1) throw UserError("没有读取到有效的 PDF 页面。")
                    pages
                } finally { temp.delete() }
            }, { failure(it.friendly()) }) { pages ->
                count = pages
                val initial = where.anchor.removePrefix("page=").toIntOrNull()?.minus(1) ?: where.pos
                where.anchor = ""
                show(initial.coerceIn(0, count - 1))
            }
        }
        override fun onServiceDisconnected(name: ComponentName) {
            pdf = null
            if (s.active) failure("PDF 渲染进程已退出，请重新打开。")
        }
    }

    override fun start() {
        header("PDF  ·  " + formatBytes(doc.size))
        val frame = FrameLayout(a)
        frame.setBackgroundColor(Paper.shade)
        frame.addView(image, FrameLayout.LayoutParams(fill, fill))
        frame.addView(state, FrameLayout.LayoutParams(fill, fill))
        put(frame, fill, 0, 1f)
        image.contentDescription = "PDF 页面，双指缩放，左右滑动翻页"
        image.swipe = { forward -> show(index + if (forward) 1 else -1) }
        image.tapped = ::clicked
        val tools = a.row(Gravity.CENTER)
        tools.put(previous, 48, 48)
        indicator.tap(tint) {
            if (count > 0) a.prompt("跳转到页", (index + 1).toString(), "1–$count", numbers = true, ok = "跳转") {
                val page = it.toIntOrNull() ?: 0
                if (page in 1..count) show(page - 1) else a.toast("页码超出范围")
            }
        }
        tools.put(indicator, 100, 44, left = 5, right = 5)
        tools.put(next, 48, 48)
        tools.gap(14)
        tools.put(a.icon(R.drawable.ic_minus, "缩小") { image.scaleAt(.72f) }, 46, 48)
        tools.put(a.icon(R.drawable.ic_add, "放大") { image.scaleAt(1.4f) }, 46, 48)
        put(tools, fill, 60)
        readingArea(frame, toggleOnTap = false)
        bound = runCatching {
            a.bindService(Intent(a, PdfService::class.java), connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) failure("无法启动 PDF 渲染服务。")
    }

    private fun show(number: Int) {
        val api = pdf ?: return
        if (number !in 0 until count || rendering) return
        val width = (resources.displayMetrics.widthPixels * 1.6f).toInt().coerceIn(1080, 1750)
        rendering = true
        previous.enabled(false)
        next.enabled(false)
        state.visibility = VISIBLE
        indicator.text = a.getString(R.string.pages, number + 1, count)
        s.work({
            val temp = File.createTempFile("read-", ".tmp", a.cacheDir)
            try {
                val meta = ParcelFileDescriptor.open(temp,
                    ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE).use { api.page(number, width, it) }
                val bitmap = BitmapFactory.decodeFile(temp.path) ?: throw UserError("页面渲染失败。")
                BitmapDrawable(resources, bitmap) to meta
            } finally { temp.delete() }
        }, { rendering = false; failure(it.friendly()) }) { (draw, meta) ->
            latest = meta
            image.display(draw)
            index = number
            where.pos = index
            rendering = false
            state.visibility = GONE
            previous.enabled(index > 0)
            next.enabled(index < count - 1)
            val n = latest.getStringArrayList("links")?.size ?: 0
            detail.text = a.getString(if (n > 0) R.string.pdf_links else R.string.pdf_info, formatBytes(doc.size))
        }
    }

    private fun clicked(x: Float, y: Float) {
        if (rendering) return
        val links = latest.getStringArrayList("links").orEmpty()
        val rects = latest.getFloatArray("bounds") ?: floatArrayOf()
        for ((i, link) in links.withIndex()) {
            val j = i * 4
            if (j + 3 >= rects.size) break
            if (x in rects[j]..rects[j + 2] && y in rects[j + 1]..rects[j + 3]) {
                a.follow(doc, link) { raw ->
                    val page = raw.removePrefix("page=").toIntOrNull() ?: 0
                    if (page in 1..count) show(page - 1) else a.toast("没有找到目标页")
                }
                return
            }
        }
        toggleReading()
    }
    override fun readingEdges(head: Int, foot: Int) { image.edges(head, foot) }
    override fun stop() {
        if (bound) { a.unbindService(connection); bound = false }
        image.setImageDrawable(null)
    }
}
