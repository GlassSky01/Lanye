package app.lanye.editor.ui

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.widget.LinearLayout
import app.lanye.editor.MainActivity
import app.lanye.editor.Place
import app.lanye.editor.R
import app.lanye.editor.data.friendly
import java.util.concurrent.Future

abstract class Screen(val a: MainActivity, val where: Place) : LinearLayout(a) {
    protected val main = Handler(Looper.getMainLooper())
    private val work = mutableListOf<Future<*>>()
    protected val library get() = a.library
    protected val files get() = a.files
    val active get() = !a.isDestroyed && a.screen === this && !stopped
    private var stopped = false

    init {
        orientation = VERTICAL
        setBackgroundColor(white)
        isSaveEnabled = false
    }

    abstract fun start()
    open fun checkpoint() {}
    open fun pause() { checkpoint() }
    open fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        work.forEach { it.cancel(true) }
        work.clear()
    }
    open fun leave(next: () -> Unit) { next() }
    open fun back() = false
    open fun shortcut(key: KeyEvent) = false

    fun <T> work(block: () -> T, fail: (Throwable) -> Unit = { a.alert("操作失败", it.friendly()) },
                 ok: (T) -> Unit): Future<*> {
        work.removeAll { it.isDone }
        return a.services.io.submit {
            val result = runCatching(block)
            if (!Thread.currentThread().isInterrupted) main.post {
                if (active) result.fold(ok, fail)
            }
        }.also { work.add(it) }
    }

    protected fun navBar(title: String) = a.row().apply {
        pad(4, 2)
        put(a.icon(R.drawable.ic_back, "返回") { a.back() }, 48, 48)
        put(a.label(title, 19, bold = true), 0, 52, 1f, left = 4)
    }
}
