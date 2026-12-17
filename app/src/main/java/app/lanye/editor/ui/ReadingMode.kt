package app.lanye.editor.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Rect
import android.os.Build
import android.view.*
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.abs

// Android 10 and 11 reserve a strip on each side for gestures. A single side inset can
// instead be a landscape navigation bar, or a display cutout.
@Suppress("DEPRECATION")
private fun View.legacyEdgeWidth(): Int {
    if (Build.VERSION.SDK_INT < 29 || Build.VERSION.SDK_INT > 30) return 0
    val zone = rootWindowInsets?.systemGestureInsets ?: return 0
    return minOf(context.dp(18), zone.left, zone.right)
}

/** The page scrolls under the controls. Stable side insets protect text in landscape. */
@Suppress("DEPRECATION")
class ReadingBars(
    private val window: Window, private val container: FrameLayout, private val changed: () -> Unit
) {
    val safe = Rect()
    private var overlay = false
    private var hidden = false
    private var legacyFlags = 0
    private var behavior = 0

    init {
        if (Build.VERSION.SDK_INT >= 28) {
            val params = window.attributes
            params.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = params
        }
        container.setOnApplyWindowInsetsListener { _, insets ->
            applySpace(insets)
            insets
        }
    }

    private fun applySpace(insets: WindowInsets) {
        val side = maxOf(0, (container.resources.displayMetrics.widthPixels - container.context.dp(900)) / 2)
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            val area = insets.getInsetsIgnoringVisibility(bars)
            safe.set(area.left, area.top, area.right, area.bottom)
            val current = insets.getInsets(bars or WindowInsets.Type.ime())
            if (!overlay) container.setPadding(side + current.left, current.top, side + current.right, current.bottom)
        } else {
            // The older DecorView consumes stable insets before dispatching them to its
            // children. Read them at the root so the floating buttons clear the system bars.
            val root = window.decorView.rootWindowInsets ?: insets
            safe.set(root.stableInsetLeft, root.stableInsetTop, root.stableInsetRight, root.stableInsetBottom)
            if (Build.VERSION.SDK_INT >= 28) root.displayCutout?.let { cutout ->
                safe.set(maxOf(safe.left, cutout.safeInsetLeft), maxOf(safe.top, cutout.safeInsetTop),
                    maxOf(safe.right, cutout.safeInsetRight), maxOf(safe.bottom, cutout.safeInsetBottom))
            }
            // The legacy decor handles the keyboard and insets when editing.
            if (!overlay) container.setPadding(0, 0, 0, 0)
        }
        if (overlay) container.setPadding(side, 0, side, 0)
        changed()
    }

    fun update(reading: Boolean, hide: Boolean) {
        if (overlay == reading && hidden == hide) {
            // A system Back gesture can reveal the status and navigation bars even though
            // the next document inherits the same reading mode.
            if (hide) resume()
            return
        }
        val layoutChanged = overlay != reading
        val visibilityChanged = hidden != hide
        overlay = reading
        hidden = hide
        if (Build.VERSION.SDK_INT >= 30) {
            if (visibilityChanged && !hide) window.insetsController?.run {
                systemBarsBehavior = behavior
                show(WindowInsets.Type.systemBars())
            }
            if (visibilityChanged && hide) behavior = window.insetsController?.systemBarsBehavior ?: 0
        } else if (layoutChanged) {
            // Keep the theme's system bar colors. On Android 8 changing them while hidden
            // can leave the old page visible under the navigation keys after Back.
            if (reading) legacyFlags = window.decorView.systemUiVisibility
            else window.decorView.systemUiVisibility = legacyFlags
        }
        resume()
        if (layoutChanged) {
            container.rootWindowInsets?.let(::applySpace)
            container.requestApplyInsets()
        }
    }

    @android.annotation.SuppressLint("InlinedApi") // BEHAVIOR_DEFAULT is the API 30 swipe behavior renamed in API 31.
    fun resume() {
        if (!overlay) return
        if (Build.VERSION.SDK_INT >= 30) {
            if (hidden) window.insetsController?.run {
                // Keep system Back available from either edge while the navigation bar is hidden.
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_DEFAULT
                hide(WindowInsets.Type.systemBars())
            }
        } else {
            val layout = legacyFlags or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            val immersive = if (window.decorView.legacyEdgeWidth() > 0)
                View.SYSTEM_UI_FLAG_IMMERSIVE else View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            window.decorView.systemUiVisibility = if (!hidden) layout else layout or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or immersive
        }
    }
}

// Reserve the measured tools plus a small gap in the scrollable document, in both modes.
internal const val READING_GAP_DP = 12
internal fun View.pagePadding(head: Int, foot: Int) {
    val gap = context.dp(READING_GAP_DP)
    if (paddingTop != head + gap || paddingBottom != foot + gap)
        setPadding(paddingLeft, head + gap, paddingRight, foot + gap)
}

/** Keep the content attached during a drag. Animate the controls independently of page layout. */
class ReadingMode(private val pane: Pane, val content: View, private val toggleOnTap: Boolean) {
    private fun controls() = pane.a.column().apply {
        setBackgroundColor(white)
        isClickable = true // The gaps between buttons must not activate links underneath.
        isSoundEffectsEnabled = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    val top = controls()
    val bottom = controls()
    private var extra: View? = null
    private val slop = ViewConfiguration.get(pane.context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var tracking = false
    private var tap = false
    private var edge = 0
    var interceptBack = false
        private set
    private var fraction = 0f
    private var motion: ValueAnimator? = null
    var active = false
        private set

    init {
        // Preserve the control order and layout params. Content draws first and remains the same
        // touch target through automatic entry, rotation and the entire 100 ms transition.
        val children = List(pane.childCount) { pane.getChildAt(it) }
        val split = children.indexOf(content)
        require(split >= 0)
        children.forEachIndexed { i, view ->
            if (view !== content) {
                pane.removeView(view)
                (if (i < split) top else bottom).addView(view)
            }
        }
        pane.put(top, fill)
        pane.put(bottom, fill)
    }

    fun extraToolbar(view: View?) {
        if (view === extra) return
        extra?.let(top::removeView)
        extra = view
        if (view != null) top.put(view, fill)
    }

    fun insets() {
        val safe = pane.a.readingInsets
        if (pane.previewing) {
            top.setPadding(safe.left, safe.top, safe.right, 0)
            bottom.setPadding(safe.left, 0, safe.right, safe.bottom)
        } else {
            top.setPadding(0, 0, 0, 0)
            bottom.setPadding(0, 0, 0, 0)
        }
    }

    fun sync() {
        pane.a.updateReadingLayout()
        insets()
        pane.requestLayout()
    }

    fun measure(width: Int, height: Int) {
        val w = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val limit = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST)
        top.measure(w, limit)
        bottom.measure(w, limit)
        val head = top.measuredHeight
        val foot = if (bottom.childCount == 0) bottom.paddingBottom else bottom.measuredHeight
        if (pane.previewing) pane.readingEdges(head, foot)
        val area = if (pane.previewing) height else maxOf(0, height - head - foot)
        // A side navigation bar or camera cutout can obscure the end of every line.
        // Use the same stable side insets as the controls, even while they are hidden.
        val pageWidth = (width - top.paddingLeft - top.paddingRight).coerceAtLeast(0)
        content.measure(View.MeasureSpec.makeMeasureSpec(pageWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(area, View.MeasureSpec.EXACTLY))
    }

    fun layout(width: Int, height: Int) {
        val y = if (pane.previewing) 0 else top.measuredHeight
        val x = top.paddingLeft
        content.layout(x, y, x + content.measuredWidth, y + content.measuredHeight)
        top.layout(0, 0, width, top.measuredHeight)
        bottom.layout(0, height - bottom.measuredHeight, width, height)
        draw(fraction)
    }

    private fun draw(progress: Float) {
        fraction = progress
        top.translationY = -top.height * progress
        bottom.translationY = bottom.height * progress
        top.alpha = 1f - progress
        bottom.alpha = 1f - progress
    }

    private fun animate(animated: Boolean) {
        motion?.cancel()
        val target = if (active) 1f else 0f
        fun finish() {
            draw(target)
            top.visibility = if (active) View.INVISIBLE else View.VISIBLE
            bottom.visibility = top.visibility
        }
        if (!animated || !pane.isLaidOut || !pane.isAttachedToWindow ||
            !ValueAnimator.areAnimatorsEnabled() || fraction == target) { finish(); return }
        top.visibility = View.VISIBLE
        bottom.visibility = View.VISIBLE
        motion = ValueAnimator.ofFloat(fraction, target).apply {
            duration = DURATION_MS
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { draw(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { motion = null }
                override fun onAnimationEnd(animation: Animator) {
                    if (motion === animation) { motion = null; finish() }
                }
            })
        }
        motion?.start()
    }

    fun enter(inherited: Boolean = false) {
        if (!pane.s.active || !pane.previewing) return
        if (active) {
            pane.a.updateReadingLayout()
            return
        }
        active = true
        tap = false
        pane.readingChanged(true)
        pane.a.readingChanged(true)
        animate(!inherited)
    }

    fun exit(): Boolean {
        if (!active || !pane.s.active) return false
        active = false
        tap = false
        pane.readingChanged(false)
        pane.a.readingChanged(false)
        animate(pane.previewing)
        return true
    }

    fun toggle() {
        if (active) exit() else enter()
    }

    fun detach() {
        motion?.cancel()
        tracking = false
        tap = false
    }

    private fun onPage(event: MotionEvent) = pane.previewing && (active ||
        (event.y >= top.bottom + top.translationY && event.y < bottom.top + bottom.translationY))

    // Android 10 and 11 can deliver an entire edge swipe to the app when the navigation bar
    // is hidden. If System UI handles it instead, ACTION_CANCEL prevents a second Back.
    private fun backEdge(event: MotionEvent): Int {
        if (!active) return 0
        val limit = pane.legacyEdgeWidth()
        if (limit == 0) return 0
        val origin = IntArray(2)
        pane.getLocationInWindow(origin)
        val x = event.x + origin[0]
        return when {
            x < limit -> 1
            x >= pane.rootView.width - limit -> -1
            else -> 0
        }
    }

    fun beforeTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                interceptBack = false
                edge = backEdge(event)
                tracking = onPage(event)
                tap = tracking && toggleOnTap
                startX = event.x
                startY = event.y
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (tracking) {
                val dx = event.x - startX
                val dy = abs(event.y - startY)
                val moved = abs(dx) > slop || dy > slop
                if (moved || event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()) {
                    tracking = false
                    tap = false
                    if (moved && event.actionMasked == MotionEvent.ACTION_MOVE &&
                        event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout()) {
                        interceptBack = edge * dx > 2 * dy
                        if (!interceptBack) enter()
                    }
                }
            }
            else -> { tracking = false; tap = false; interceptBack = false }
        }
    }

    fun wheel(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL && onPage(event) &&
            (event.getAxisValue(MotionEvent.AXIS_VSCROLL) != 0f || event.getAxisValue(MotionEvent.AXIS_HSCROLL) != 0f)) enter()
    }

    fun claimed() { tap = false }
    fun captureSelection() {
        tap = false
        tracking = false
        interceptBack = false
    }

    fun afterTouch(event: MotionEvent) {
        if (event.actionMasked != MotionEvent.ACTION_UP) return
        if (interceptBack) {
            interceptBack = false
            val inward = edge * (event.x - startX)
            if (inward >= pane.a.dp(56) && inward > 2 * abs(event.y - startY)) pane.a.back()
            else pane.a.updateReadingLayout()
        } else if (tap) toggle()
    }

    companion object {
        const val DURATION_MS = 100L
    }
}
