package app.lanye.editor.ui

import android.os.Build
import android.view.*
import kotlin.math.abs

/** Keep the same document views, selection and scroll offsets when hiding the chrome. */
class ReadingMode(private val pane: Pane, private val content: View, private val exitOnTap: Boolean) {
    private val window get() = pane.a.window
    private val visibility = mutableMapOf<View, Int>()
    private val slop = ViewConfiguration.get(pane.context).scaledTouchSlop
    private var legacyFlags = 0
    private var barsBehavior = 0
    private var startX = 0f
    private var startY = 0f
    private var tap = false
    private var hinted = false
    var active = false
        private set

    fun enter() {
        if (active || !pane.s.active || content.parent !== pane) return
        pane.hideKeyboard()
        active = true
        for (i in 0 until pane.childCount) {
            val child = pane.getChildAt(i)
            if (child !== content) {
                visibility[child] = child.visibility
                child.visibility = View.GONE
            }
        }
        pane.readingChanged(true)
        systemBars(false)
        if (!hinted) {
            hinted = true
            pane.a.toast("轻点正文或按返回键退出清屏")
        }
    }

    fun exit(): Boolean {
        if (!active) return false
        active = false
        tap = false
        visibility.forEach { (view, state) -> view.visibility = state }
        visibility.clear()
        pane.readingChanged(false)
        systemBars(true)
        return true
    }

    @Suppress("DEPRECATION")
    private fun systemBars(show: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.apply {
                if (show) {
                    systemBarsBehavior = barsBehavior
                    show(WindowInsets.Type.systemBars())
                } else {
                    barsBehavior = systemBarsBehavior
                    systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsets.Type.systemBars())
                }
            }
        } else {
            val decor = window.decorView
            if (!show) legacyFlags = decor.systemUiVisibility
            decor.systemUiVisibility = if (show) legacyFlags else legacyFlags or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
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
}
