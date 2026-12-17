package app.lanye.editor.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import app.lanye.editor.core.ScrollTrack
import kotlin.math.abs

/** Native scrolling and accessibility, with a non-fading, draggable track only on overflow. */
class ScrollWindow(
    private val screen: DocumentScreen,
    private val content: View,
    stretch: Boolean = false
) : ViewGroup(screen.a) {
    var columns: TableColumns? = null
    private val viewport = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(content, FrameLayout.LayoutParams(wrap, if (stretch) fill else wrap))
    }
    private val bar = Bar()
    private var previousWidth = 0
    val overflow get() = bar.visibility == VISIBLE
    val offset get() = viewport.scrollX

    init {
        addView(viewport)
        addView(bar)
        viewport.setOnScrollChangeListener { _, _, _, _, _ -> bar.invalidate() }
    }

    fun moveTo(x: Int) = viewport.scrollTo(x, 0)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        columns?.fit(width)
        if (previousWidth != width) {
            previousWidth = width
            content.forceLayout()
        }
        viewport.measure(widthMeasureSpec, heightMeasureSpec)
        val wide = content.measuredWidth > viewport.measuredWidth
        bar.visibility = if (wide) VISIBLE else INVISIBLE
        val barHeight = if (wide) context.dp(28) else 0
        bar.measure(MeasureSpec.makeMeasureSpec(viewport.measuredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(barHeight, MeasureSpec.EXACTLY))
        if (wide && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val remaining = (MeasureSpec.getSize(heightMeasureSpec) - barHeight).coerceAtLeast(0)
            viewport.measure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(remaining, MeasureSpec.getMode(heightMeasureSpec)))
        }
        setMeasuredDimension(viewport.measuredWidth, resolveSize(viewport.measuredHeight + barHeight, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        viewport.layout(0, 0, measuredWidth, viewport.measuredHeight)
        bar.layout(0, viewport.bottom, measuredWidth, measuredHeight)
        bar.track.size(viewport.width, content.width, (bar.width - 2 * bar.inset).coerceAtLeast(0))
        if (!overflow) moveTo(0)
        bar.invalidate()
    }

    /** On tall inline tables the track follows the bottom of the visible part of the page. */
    fun pinBottom(pageBottom: Int) {
        if (!overflow) return
        val visible = (pageBottom - top).coerceIn(minOf(height, bar.height + context.dp(42)), height)
        bar.translationY = (visible - height).toFloat()
    }

    private inner class Bar : View(screen.a) {
        val inset = context.dp(8)
        val track = ScrollTrack(context.dp(42))
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var start = 0f
        private var grip = 0f
        private var dragging = false

        init {
            setBackgroundColor(white)
            // The native viewport already provides scroll actions for accessibility services.
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            val y = height / 2f
            val radius = context.dp(if (isPressed) 4f else 3f)
            paint.color = Paper.line
            canvas.drawRoundRect(inset.toFloat(), y - radius, width - inset.toFloat(), y + radius, radius, radius, paint)
            paint.color = if (isPressed) Paper.title else Paper.muted
            val left = inset + track.left(offset)
            canvas.drawRoundRect(left, y - radius, left + track.thumb, y + radius, radius, radius, paint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x - inset
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    screen.claimTouch()
                    isPressed = true
                    start = x
                    val hit = x - track.left(offset)
                    grip = if (hit in 0f..track.thumb.toFloat()) hit else track.thumb / 2f
                    dragging = false
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && abs(start - x) > slop) {
                        dragging = true
                        parent.requestDisallowInterceptTouchEvent(true)
                        viewport.fling(0)
                    }
                    if (dragging) moveTo(track.offset(x - grip))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        moveTo(track.offset(x - grip))
                        // Stop any native fling at the final offset. Starting a zero-velocity fling
                        // on DOWN can restore the old position on the frame after a fast tap.
                        viewport.fling(0)
                        if (!dragging) performClick()
                    }
                    isPressed = false
                    invalidate()
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }
}
