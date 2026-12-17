package app.lanye.editor.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.os.Build
import android.transition.ChangeBounds
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.transition.TransitionValues
import android.transition.Visibility
import android.view.*
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.math.abs

/** The window, unlike a pane, stays alive when following a link. Save its original flags just once. */
@Suppress("DEPRECATION")
class ReadingBars(private val window: Window) {
    private var hidden = false
    private var legacyFlags = 0
    private var barsBehavior = 0

    fun setHidden(hide: Boolean) {
        if (hidden == hide) return
        hidden = hide
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let { controller ->
                if (hide) barsBehavior = controller.systemBarsBehavior
                else {
                    controller.systemBarsBehavior = barsBehavior
                    controller.show(WindowInsets.Type.systemBars())
                }
            }
        } else {
            if (hide) legacyFlags = window.decorView.systemUiVisibility
            else window.decorView.systemUiVisibility = legacyFlags
        }
        if (hide) resume()
    }

    fun resume() {
        if (!hidden) return
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.apply {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsets.Type.systemBars())
            }
        } else {
            window.decorView.systemUiVisibility = legacyFlags or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }
}

/** Animate only a user's toggle. A linked document starts directly in the inherited layout. */
class ReadingMode(private val pane: Pane, private val content: View, private val exitOnTap: Boolean) {
    private val visibility = mutableMapOf<View, Int>()
    private val slop = ViewConfiguration.get(pane.context).scaledTouchSlop
    private var startX = 0f
    private var startY = 0f
    private var tap = false
    private var hinted = false
    private val root get() = pane.s.parent as? ViewGroup ?: pane
    var active = false
        private set

    private fun animate() {
        if (!pane.isLaidOut || !pane.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) return
        TransitionManager.endTransitions(root)
        val chrome = ToolbarTransition()
        val motion = TransitionSet().apply {
            ordering = TransitionSet.ORDERING_TOGETHER
            addTransition(chrome)
            // Include the screen's system-bar insets so the toolbar doesn't jump under the clock.
            addTransition(ChangeBounds().addTarget(pane.s).addTarget(pane).addTarget(content))
            duration = DURATION_MS
            interpolator = AccelerateDecelerateInterpolator()
            // Never capture every syntax span, illustration or table cell for a toolbar transition.
            excludeChildren(content, true)
        }
        for ((view, state) in visibility) {
            if (state == View.VISIBLE) chrome.addTarget(view)
            if (view is ViewGroup) motion.excludeChildren(view, true)
        }
        TransitionManager.beginDelayedTransition(root, motion)
    }

    /** Move each toolbar with its edge of the page, including dividers and system insets. */
    private inner class ToolbarTransition : Visibility() {
        private fun capture(values: TransitionValues) {
            if (values.view.visibility != View.VISIBLE) return
            val edge = if (values.view.top < content.top) -pane.s.top - content.top
                else root.height - pane.s.top - content.bottom
            values.values["lanye:toolbar:offset"] = edge.toFloat()
        }

        override fun captureStartValues(values: TransitionValues) {
            super.captureStartValues(values)
            capture(values)
        }

        override fun captureEndValues(values: TransitionValues) {
            super.captureEndValues(values)
            capture(values)
        }

        override fun onAppear(root: ViewGroup, view: View, start: TransitionValues?, end: TransitionValues?) =
            move(view, end, true)

        override fun onDisappear(root: ViewGroup, view: View, start: TransitionValues?, end: TransitionValues?) =
            move(view, start, false)

        private fun move(view: View, visible: TransitionValues?, appearing: Boolean): Animator {
            val offset = visible?.values?.get("lanye:toolbar:offset") as? Float ?: 0f
            val slide = PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, if (appearing) offset else 0f,
                if (appearing) 0f else offset)
            val fade = PropertyValuesHolder.ofFloat(View.ALPHA, if (appearing) 0f else 1f, if (appearing) 1f else 0f)
            return ObjectAnimator.ofPropertyValuesHolder(view, slide, fade).apply {
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        view.translationY = 0f
                        view.alpha = 1f
                    }
                })
            }
        }
    }

    fun enter(inherited: Boolean = false) {
        if (active || !pane.s.active || content.parent !== pane) return
        pane.hideKeyboard()
        active = true
        for (i in 0 until pane.childCount) {
            val child = pane.getChildAt(i)
            if (child !== content) visibility[child] = child.visibility
        }
        if (!inherited) animate()
        for (view in visibility.keys) view.visibility = View.GONE
        pane.readingChanged(true)
        pane.a.readingChanged(true)
        if (!inherited && !hinted) {
            hinted = true
            pane.a.toast("轻点正文或按返回键退出清屏")
        }
    }

    fun exit(userInitiated: Boolean = true): Boolean {
        if (!active) return false
        active = false
        tap = false
        if (userInitiated) animate() else TransitionManager.endTransitions(root)
        visibility.forEach { (view, state) -> view.visibility = state }
        visibility.clear()
        pane.readingChanged(false)
        pane.a.readingChanged(false, endTrail = userInitiated)
        return true
    }

    fun detach() {
        TransitionManager.endTransitions(root)
        visibility.clear()
        tap = false
        active = false
    }

    fun beforeTouch(event: MotionEvent) {
        if (!active || !exitOnTap) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                tap = true
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP ->
                if (abs(event.x - startX) > slop || abs(event.y - startY) > slop ||
                    event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()) tap = false
            else -> tap = false
        }
    }

    // Clickable links, illustrations and table cells own their gestures.
    fun claimed() { tap = false }

    fun afterTouch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_UP && tap) exit()
    }

    companion object {
        const val DURATION_MS = 100L
    }
}
