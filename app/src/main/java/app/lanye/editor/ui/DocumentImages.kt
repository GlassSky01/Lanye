package app.lanye.editor.ui

import android.app.Dialog
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.util.LruCache
import android.view.*
import android.widget.*
import app.lanye.editor.R
import app.lanye.editor.core.*
import app.lanye.editor.data.Document
import app.lanye.editor.data.friendly
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.util.concurrent.Future
import javax.net.ssl.SSLException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Bounded raster preview. Animated formats use their first frame inside a document. */
object PreviewBitmap {
    fun decode(bytes: ByteArray, pixels: Int): Bitmap {
        if (bytes.isEmpty()) throw UserError("图片为空")
        if (Build.VERSION.SDK_INT >= 28) {
            return try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    val factor = minOf(1.0, 2400.0 / max(w, h), sqrt(pixels.toDouble() / w / h))
                    if (factor < 1) decoder.setTargetSize(max(1, (w * factor).toInt()), max(1, (h * factor).toInt()))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                }
            } catch (_: IOException) { throw UserError("无法解码这张图片") }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) throw UserError("无法解码这张图片")
        var sample = 1
        while (max(w, h) / sample > 2400 || w.toLong() / sample * h / sample > pixels) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw UserError("无法解码这张图片")
    }
}

/** Scope all callbacks, requests and cached pixels to this reader, including mode switches. */
class DocumentImages(
    private val screen: DocumentScreen, private val reader: ScrollView,
    private val follow: (String) -> Unit, private val download: () -> PictureDownload
) {
    private val a = screen.a
    private val figures = mutableListOf<Figure>()
    private val active = mutableMapOf<String, Job>()
    private val quota = ImageQuota()
    private val budget = minOf(24 * 1024 * 1024L, Runtime.getRuntime().maxMemory() / 7).toInt()
    private val pixels = minOf(1_800_000, budget / 12)
    private val cache = object : LruCache<String, Bitmap>(budget) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private var dialog: Dialog? = null
    private var scheduled = false
    private val refresh = Runnable { scheduled = false; update() }

    fun add(picture: Illustration): View = Figure(picture).also { figures.add(it) }

    fun reserve(view: View, height: Int) {
        if (view is Figure) view.minimumHeight =
            height.coerceAtMost(maxOf(reader.resources.displayMetrics.widthPixels * 2, a.dp(560)))
    }

    fun schedule() {
        if (scheduled || figures.isEmpty() || !reader.isAttachedToWindow) return
        scheduled = true
        reader.postOnAnimation(refresh)
    }

    fun release() {
        reader.removeCallbacks(refresh)
        scheduled = false
        active.values.forEach { it.cancel() }
        active.clear()
        dialog?.dismiss()
        dialog = null
        cache.evictAll()
        figures.forEach { it.unload() }
    }

    private fun update() {
        if (!reader.isAttachedToWindow || reader.height == 0 || !screen.active) return
        val start = reader.scrollY
        val end = start + reader.height
        val buffer = reader.height / 3
        val near = figures.filter {
            if (it.bottom < start - buffer || it.top > end + buffer) {
                it.unload()
                false
            } else true
        }
        // Reuse in-flight work for repeated references to the same picture.
        val needed = near.mapTo(hashSetOf()) { it.key }
        for (key in active.keys.toList()) if (key !in needed) active.remove(key)?.cancel()
        for (figure in near.sortedBy { if (it.bottom < start || it.top > end) 1 else 0 }) {
            if (figure.loaded || figure.waiting || figure.key in active) continue
            val cached = cache.get(figure.key)
            if (cached != null) figure.show(cached)
            else if (active.size < 2) start(figure)
        }
    }

    private fun start(figure: Figure) {
        val file = screen.doc
        val auto = a.library.remoteImages
        val manual = figure.manual
        figure.manual = false
        val job = Job()
        active[figure.key] = job
        fun finish(draw: (Figure) -> Unit) {
            if (active[figure.key] !== job) return
            active.remove(figure.key)
            figures.filter { it.key == figure.key && !it.loaded }.forEach(draw)
            schedule()
        }
        job.future = screen.work({
            val source = PictureSource.parse(figure.picture)
            when {
                source is PictureSource.Remote && !auto && !manual -> throw Manual()
                source is PictureSource.Local && file.tree.isEmpty() && !file.sample &&
                    file.member.isEmpty() && !file.fresh -> throw Folder()
            }
            val bytes = job.read(source, file, manual)
            PreviewBitmap.decode(bytes, pixels)
        }, { error ->
            finish { it.error(error) }
        }) { bitmap ->
            if (active[figure.key] === job) cache.put(figure.key, bitmap)
            finish { other ->
                other.waiting = false
                if (other.bottom >= reader.scrollY - reader.height / 3 &&
                    other.top <= reader.scrollY + reader.height * 4 / 3) other.show(bitmap)
            }
        }
    }

    private class Manual : Exception()
    private class Folder : Exception()

    private inner class Job {
        @Volatile private var request: PictureDownload? = null
        var future: Future<*>? = null
        fun cancel() {
            future?.cancel(true)
            request?.cancel()
        }

        fun read(source: PictureSource, file: Document, manual: Boolean): ByteArray = when (source) {
            is PictureSource.Embedded -> source.bytes()
            is PictureSource.Remote -> download().also { request = it }.fetch(source, if (manual) null else quota)
            is PictureSource.Member -> a.files.archive(file) { it.bytes(source.path, PictureSource.MAX_BYTES) }
            is PictureSource.Local -> {
                if (file.fresh) throw UserError("先保存文档，再关联图片文件夹")
                val linked = a.files.link(file, source.path)
                if (linked.folder || linked.id == file.id) throw UserError("图片路径无效")
                a.files.input(linked).use { it.bounded(PictureSource.MAX_BYTES) }
            }
        }
    }

    private fun associate() {
        a.chooseFolder(refreshImages = {
            if (reader.isAttachedToWindow) {
                figures.filter { it.needsFolder }.forEach { it.reset() }
                schedule()
            }
        })
    }

    private inner class Figure(val picture: Illustration) : FrameLayout(a) {
        val key = picture.member?.let { "member:$it" } ?: "src:" + picture.source
        private val label = picture.alt.ifBlank { "图片" }
        private val caption = a.label("", 14, Paper.muted, lines = 3, align = Gravity.CENTER)
        private val image = ImageView(a).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        var waiting = false
        var manual = false
        var needsFolder = false
        val loaded get() = image.drawable != null
        private var artWidth = 0
        private var artHeight = 0

        init {
            addView(image, LayoutParams(fill, fill, Gravity.CENTER))
            caption.pad(10, 12)
            caption.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(caption, LayoutParams(fill, wrap, Gravity.CENTER))
            reset()
            isFocusable = true
            setOnClickListener {
                val bitmap = (image.drawable as? BitmapDrawable)?.bitmap
                when {
                    bitmap != null -> inspect(bitmap, picture)
                    needsFolder -> associate()
                    waiting -> { reset(); manual = true; schedule() }
                }
            }
            val link = picture.target.ifBlank { picture.source }
            if (!link.startsWith("data:", true) && picture.member == null && link.isNotBlank())
                setOnLongClickListener { follow(link); true }
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) screen.claimTouch()
            return super.dispatchTouchEvent(event)
        }

        fun reset() {
            waiting = false
            needsFolder = false
            caption.visibility = VISIBLE
            caption.text = a.getString(R.string.pair, label, "正在加载")
            contentDescription = caption.text
            background = a.shape(Paper.shade, 5)
            minimumHeight = if (artHeight > 0) artHeight else a.dp(68)
        }

        fun error(error: Throwable) {
            waiting = true
            needsFolder = error is Folder
            val reason = when (error) {
                is Folder -> "点按关联文档所在文件夹"
                is Manual -> "点按加载网络图片"
                is UnknownHostException -> "无法连接图片站点，点按重试"
                is SocketTimeoutException -> "网络超时，点按重试"
                is SSLException -> "无法建立安全连接，点按重试"
                is UserError -> error.message.orEmpty().trimEnd('。') + if (error.message?.startsWith("仅加载") == true) "" else "，点按重试"
                is java.io.FileNotFoundException -> "未找到本地图片，点按重试"
                is IOException -> "读取失败，点按重试"
                else -> error.friendly()
            }
            caption.text = a.getString(R.string.pair, label, reason)
            contentDescription = caption.text
            caption.visibility = VISIBLE
            minimumHeight = a.dp(68)
            background = a.shape(Paper.shade, 5)
        }

        fun show(bitmap: Bitmap) {
            caption.visibility = GONE
            background = null
            image.setImageBitmap(bitmap)
            contentDescription = "$label，点按放大"
            updateSize(width)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w != oldw && loaded) post { updateSize(w) }
        }

        private fun updateSize(available: Int) {
            val bitmap = (image.drawable as? BitmapDrawable)?.bitmap ?: return
            if (available <= 0) return
            artWidth = min(available, a.dp(picture.width ?: bitmap.width))
            artHeight = (artWidth.toDouble() * bitmap.height / bitmap.width).roundToInt()
                .coerceIn(1, max(available * 2, a.dp(560)))
            image.layoutParams = LayoutParams(artWidth, artHeight, Gravity.CENTER)
            minimumHeight = artHeight
        }

        fun unload() {
            if (!loaded) return
            image.setImageDrawable(null)
            // Preserve measured height to keep distant content and saved anchors in place.
            reset()
        }
    }

    private fun inspect(bitmap: Bitmap, picture: Illustration) {
        if (dialog != null) return
        val box = Dialog(a, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen)
        dialog = box
        val body = a.column().apply { setBackgroundColor(white) }
        if (Build.VERSION.SDK_INT >= 30) {
            @Suppress("DEPRECATION")
            box.window?.setDecorFitsSystemWindows(false)
            body.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        val zoom = ZoomImage(a).apply {
            display(BitmapDrawable(resources, bitmap))
            contentDescription = picture.alt.ifBlank { "图片" } + "，双击或双指缩放"
            tapped = { _, _ -> box.dismiss() }
        }
        body.put(zoom, fill, 0, 1f)
        val controls = a.row().apply { pad(10, 6) }
        controls.put(a.label(picture.alt.ifBlank { "图片" }, 14, Paper.text), 0, 48, 1f, left = 6)
        if (picture.target.isNotBlank()) controls.put(a.button("打开链接") {
            box.dismiss()
            follow(picture.target)
        }, right = 8)
        controls.put(a.icon(R.drawable.ic_close, "关闭图片") { box.dismiss() }, 48, 48)
        body.put(controls, fill)
        box.setContentView(body)
        box.setOnDismissListener { zoom.setImageDrawable(null); dialog = null }
        box.show()
    }
}
