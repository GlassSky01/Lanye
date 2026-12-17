package app.lanye.editor.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.*
import android.widget.*
import app.lanye.editor.R
import app.lanye.editor.core.UserError
import app.lanye.editor.core.bounded
import app.lanye.editor.core.formatBytes
import app.lanye.editor.data.friendly
import java.nio.ByteBuffer
import kotlin.math.*

@SuppressLint("AppCompatCustomView")
class ZoomImage(context: Context) : ImageView(context) {
    private var zoom = 1f
    private var dx = 0f
    private var dy = 0f
    private var turns = 0
    private var minScale = 1f
    private var head = 0
    private var foot = 0
    private val usableHeight get() = (height - head - foot).coerceAtLeast(1)
    private val centerY get() = head + usableHeight / 2f
    var tapped: ((Float, Float) -> Unit)? = null
    var swipe: ((Boolean) -> Unit)? = null
    var scaled: ((Int) -> Unit)? = null
    val percent get() = (zoom * 100).roundToInt()

    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            scaleAt(detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zoom > 1.1f) reset() else scaleAt(2.5f, e.x, e.y)
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val image = drawable ?: return false
            val inv = Matrix()
            if (!imageMatrix.invert(inv)) return false
            val point = floatArrayOf(e.x, e.y)
            inv.mapPoints(point)
            tapped?.invoke(point[0] / image.intrinsicWidth, point[1] / image.intrinsicHeight)
            performClick()
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (!scale.isInProgress && zoom > 1f) {
                dx -= distanceX
                dy -= distanceY
                update()
            }
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (e1 == null || zoom > 1.05f || scale.isInProgress) return false
            if (abs(e1.x - e2.x) > context.dp(68) && abs(vx) > abs(vy) && abs(vx) > 300) swipe?.invoke(vx < 0)
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
        isClickable = true
        isFocusable = true
    }

    @SuppressLint("ClickableViewAccessibility") // performClick is dispatched on confirmed single taps.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scale.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }
    override fun performClick() = super.performClick()
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        update()
    }

    fun display(value: Drawable) {
        setImageDrawable(value)
        turns = 0
        reset()
    }
    fun rotate() { turns = (turns + 1) % 4; reset() }
    fun reset() { zoom = 1f; dx = 0f; dy = 0f; update() }
    fun edges(top: Int, bottom: Int) {
        val gap = context.dp(READING_GAP_DP)
        if (head == top + gap && foot == bottom + gap) return
        head = top + gap
        foot = bottom + gap
        update()
    }

    fun scaleAt(factor: Float, x: Float = width / 2f, y: Float = centerY) {
        val before = zoom
        zoom = (zoom * factor).coerceIn(1f, 8f)
        val ratio = zoom / before
        dx = (dx - x + width / 2f) * ratio + x - width / 2f
        dy = (dy - y + centerY) * ratio + y - centerY
        update()
    }

    private fun update() {
        val d = drawable ?: return
        if (width < 1 || height < 1 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return
        val w = (if (turns % 2 == 0) d.intrinsicWidth else d.intrinsicHeight).toFloat()
        val h = (if (turns % 2 == 0) d.intrinsicHeight else d.intrinsicWidth).toFloat()
        minScale = min(width / w, usableHeight / h)
        val scale = zoom * minScale
        val maxX = max(0f, (w * scale - width) / 2f)
        val maxY = max(0f, (h * scale - usableHeight) / 2f)
        dx = dx.coerceIn(-maxX, maxX)
        dy = dy.coerceIn(-maxY, maxY)
        imageMatrix = Matrix().apply {
            postTranslate(-d.intrinsicWidth / 2f, -d.intrinsicHeight / 2f)
            postRotate(turns * 90f)
            postScale(scale, scale)
            postTranslate(width / 2f + dx, centerY + dy)
        }
        scaled?.invoke(percent)
    }
}

class ImagePane(s: DocumentScreen) : Pane(s) {
    private val image = ZoomImage(a)
    private val amount = a.label("100%", 14, blue, true, align = Gravity.CENTER)
    override fun start() {
        header("图片  ·  " + formatBytes(doc.size))
        val state = a.loading("正在读取图片")
        put(state, fill, 0, 1f)
        val file = doc
        s.work({
            var dimensions = ""
            val drawable = if (Build.VERSION.SDK_INT >= 28) {
                val source = if (file.member.isEmpty()) ImageDecoder.createSource(a.contentResolver, file.content)
                    else ImageDecoder.createSource(ByteBuffer.wrap(files.input(file).use { it.bounded(16 * 1024 * 1024) }))
                ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    dimensions = "$w × $h"
                    val maxPixels = if (info.isAnimated) 2_000_000 else 9_000_000
                    val factor = minOf(1.0, 6144.0 / max(w, h), sqrt(maxPixels.toDouble() / w / h))
                    if (factor < 1) decoder.setTargetSize(maxOf(1, (w * factor).toInt()), maxOf(1, (h * factor).toInt()))
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                files.input(file).use { BitmapFactory.decodeStream(it, null, bounds) }
                dimensions = bounds.outWidth.toString() + " × " + bounds.outHeight
                var sample = 1
                while (max(bounds.outWidth, bounds.outHeight) / sample > 3500) sample *= 2
                val bitmap = files.input(file).use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                } ?: throw UserError("此设备无法解码图片。")
                BitmapDrawable(resources, bitmap)
            }
            drawable to dimensions
        }, { failure(it.friendly()) }) { (draw, size) ->
            removeView(state)
            detail.text = a.getString(R.string.pair, size, formatBytes(file.size))
            image.contentDescription = file.name + "，双击或双指缩放"
            image.setBackgroundColor(Paper.shade)
            image.scaled = { amount.text = a.getString(R.string.zoom, it) }
            image.display(draw)
            put(image, fill, 0, 1f)
            image.tapped = { _, _ -> toggleReading() }
            (draw as? Animatable)?.start()
            val actions = a.row(Gravity.CENTER)
            actions.put(a.icon(R.drawable.ic_minus, "缩小") { image.scaleAt(.7f) }, 52, 48)
            amount.tap { image.reset() }
            actions.put(amount, 74, 48)
            actions.put(a.icon(R.drawable.ic_add, "放大") { image.scaleAt(1.4f) }, 52, 48)
            actions.gap(14)
            actions.put(a.icon(R.drawable.ic_rotate, "顺时针旋转") { image.rotate() }, 52, 48)
            put(actions, fill, 60)
            readingArea(image, toggleOnTap = false)
        }
    }
    override fun readingEdges(head: Int, foot: Int) { image.edges(head, foot) }
    override fun stop() { (image.drawable as? Animatable)?.stop(); image.setImageDrawable(null) }
}
