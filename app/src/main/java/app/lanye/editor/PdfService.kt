package app.lanye.editor

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.system.Os
import app.lanye.editor.core.PdfArea
import app.lanye.editor.core.PdfLinks
import kotlin.math.*

/** Isolated UID with no storage grants. Only the supplied file descriptors cross Binder. */
class PdfService : Service() {
    private var renderer: PdfRenderer? = null
    private var supplemental = emptyMap<Int, List<PdfArea>>()
    private val lock = Any()
    private val binder = object : IPdf.Stub() {
        override fun open(source: ParcelFileDescriptor): Int = synchronized(lock) {
            renderer?.close()
            renderer = null
            supplemental = emptyMap()
            try {
                // PdfRenderer takes ownership. Inspect the descriptor only before handing it off.
                val size = source.statSize
                val copy = if (size in 10L..PdfLinks.MAX_BYTES.toLong()) {
                    runCatching {
                        val data = ByteArray(size.toInt())
                        var n = 0
                        while (n < data.size) {
                            val chunk = Os.pread(source.fileDescriptor, data, n, data.size - n, n.toLong())
                            if (chunk <= 0) break
                            n += chunk
                        }
                        data
                    }.getOrNull()
                } else null
                val current = PdfRenderer(source)
                renderer = current
                if (copy != null) supplemental = PdfLinks.read(copy, current.pageCount)
                current.pageCount
            } catch (_: SecurityException) {
                source.close()
                -1
            } catch (_: Exception) {
                source.close()
                0
            }
        }

        override fun page(index: Int, width: Int, output: ParcelFileDescriptor): Bundle = synchronized(lock) {
            val response = Bundle()
            ParcelFileDescriptor.AutoCloseOutputStream(output).use { stream ->
                val current = renderer ?: return@synchronized response
                current.openPage(index).use { page ->
                    val w = page.width.toDouble()
                    val h = page.height.toDouble()
                    if (w <= 0 || h <= 0) return@synchronized response
                    val ratio = minOf(width.coerceIn(720, 1800) / w, 4096.0 / h, sqrt(4_000_000.0 / w / h))
                    val bitmap = Bitmap.createBitmap(maxOf(1, (w * ratio).roundToInt()), maxOf(1, (h * ratio).roundToInt()), Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                        addLinks(page, response)
                    } finally { bitmap.recycle() }
                }
            }
            response
        }
    }

    private fun addLinks(page: PdfRenderer.Page, bundle: Bundle) {
        val urls = arrayListOf<String>()
        val bounds = arrayListOf<Float>()
        var total = 0
        fun add(link: String, rect: RectF) {
            if (link.length > 4096 || urls.size >= 256 || total + link.length > 48_000) return
            total += link.length
            urls.add(link)
            bounds.add(rect.left / page.width)
            bounds.add(rect.top / page.height)
            bounds.add(rect.right / page.width)
            bounds.add(rect.bottom / page.height)
        }
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching {
                for (link in page.linkContents) for (rect in link.bounds) add(link.uri.toString(), rect)
            }
            runCatching {
                for (link in page.gotoLinks) for (rect in link.bounds) add("#page=" + (link.destination.pageNumber + 1), rect)
            }
        }
        val nativeUrls = urls.toSet()
        for (area in supplemental[page.index].orEmpty()) {
            if (area.target !in nativeUrls) add(area.target, RectF(
                area.left * page.width, area.top * page.height, area.right * page.width, area.bottom * page.height))
        }
        bundle.putStringArrayList("links", urls)
        bundle.putFloatArray("bounds", bounds.toFloatArray())
    }

    override fun onBind(intent: Intent) = binder
    override fun onDestroy() {
        synchronized(lock) { renderer?.close(); renderer = null }
        super.onDestroy()
    }
}
