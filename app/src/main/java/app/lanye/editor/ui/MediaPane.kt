package app.lanye.editor.ui

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.ParcelFileDescriptor
import android.view.*
import android.widget.*
import app.lanye.editor.R
import app.lanye.editor.core.Kind
import app.lanye.editor.core.UserError
import app.lanye.editor.core.formatBytes
import java.io.File
import java.util.Locale

class MediaPane(s: DocumentScreen, private val type: Kind) : Pane(s) {
    private val video = type == Kind.VIDEO
    private val player = MediaPlayer()
    private val stage = FrameLayout(a)
    private val controls = a.column().apply { pad(20, 6, 20, 14) }
    private var fullscreen = false
    private val shrink = a.icon(R.drawable.ic_fullscreen, "退出全屏", white) { full(false) }
    private val surface = SurfaceView(a)
    private val scrub = SeekBar(a)
    private val elapsed = a.label("0:00", 13, secondary)
    private val duration = a.label("0:00", 13, secondary)
    private val play = a.icon(R.drawable.ic_play, "播放", white) { toggle() }
    private val audio = a.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(if (video) AudioAttributes.CONTENT_TYPE_MOVIE else AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it < 0 && ready) pause() }.build()
    private var ready = false
    private var seeking = false
    private var ended = false
    private var stopped = false
    private var failureShown = false
    private val tick = object : Runnable {
        override fun run() {
            if (!ready || stopped) return
            if (!seeking) {
                scrub.progress = player.currentPosition
                elapsed.text = time(scrub.progress)
            }
            if (player.isPlaying) postDelayed(this, 300)
        }
    }

    override fun start() {
        header(type.title + "  ·  正在读取", if (video) listOf(
            Action(R.drawable.ic_fullscreen, "全屏") { if (ready) full(true) }
        ) else emptyList())
        stage.setBackgroundColor(if (video) android.graphics.Color.BLACK else pale)
        put(stage, fill, 0, 1f)
        if (video) {
            stage.addView(surface, FrameLayout.LayoutParams(fill, fill, Gravity.CENTER))
            shrink.visibility = GONE
            shrink.tap(0x55000000, 24) { full(false) }
            stage.addView(shrink, FrameLayout.LayoutParams(a.dp(48), a.dp(48), Gravity.END or Gravity.TOP))
            surface.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) { if (!stopped) player.setDisplay(holder) }
                override fun surfaceDestroyed(holder: SurfaceHolder) { if (!stopped) player.setDisplay(null) }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            })
            stage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (ready) adjustVideo() }
            stage.setOnClickListener { toggle() }
        } else {
            val art = a.column(Gravity.CENTER).apply {
                pad(24)
                put(a.glyph(R.drawable.ic_music, blue, 26).apply { background = a.shape(tint, 38) }, 112, 112)
                put(a.label(doc.name.substringBeforeLast('.'), 20, ink, true, 2, Gravity.CENTER), fill, top = 26)
                put(a.label(doc.name.substringAfterLast('.').uppercase() + "  ·  " + formatBytes(doc.size), 14, secondary), top = 10)
            }
            stage.addView(art, FrameLayout.LayoutParams(fill, fill))
        }
        controls.put(scrub, fill, 44)
        val row = a.row()
        row.put(elapsed, 0, wrap, 1f)
        row.put(duration)
        controls.put(row, fill)
        val keys = a.row(Gravity.CENTER)
        keys.put(a.button("−10 秒") { skip(-10000) })
        play.tap(blue, 32) { toggle() }
        play.pad(16)
        keys.put(play, 64, 64, left = 20, right = 20)
        keys.put(a.button("+10 秒") { skip(10000) })
        controls.put(keys, fill, top = 6)
        put(controls, fill)
        scrub.isEnabled = false
        play.enabled(false)
        scrub.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                if (ready) { player.seekTo(bar.progress); ended = false }
                seeking = false
            }
            override fun onProgressChanged(bar: SeekBar, progress: Int, user: Boolean) {
                if (user) elapsed.text = time(progress)
            }
        })
        player.setAudioAttributes(attributes)
        player.setOnErrorListener { _, _, _ -> fail(); true }
        player.setOnVideoSizeChangedListener { _, _, _ -> adjustVideo() }
        player.setOnCompletionListener {
            if (ready && !stopped) {
                ended = true
                pause()
                scrub.progress = scrub.max
                elapsed.text = duration.text
            }
        }
        player.setOnPreparedListener {
            if (stopped) return@setOnPreparedListener
            ready = true
            play.enabled(true)
            scrub.max = maxOf(1, player.duration)
            scrub.isEnabled = player.duration > 0
            val start = where.pos.coerceIn(0, scrub.max)
            if (start > 0 && start < scrub.max - 1000) {
                player.seekTo(start)
                scrub.progress = start
                elapsed.text = time(start)
            }
            duration.text = time(player.duration)
            detail.text = a.getString(R.string.pair, type.title, formatBytes(doc.size))
            if (video) adjustVideo()
        }
        val file = doc
        s.work({
            // Hand the platform a local file descriptor, never an untrusted URL or playlist.
            var temp: File? = null
            try {
                val pfd = if (file.member.isNotEmpty()) {
                    temp = files.scratch(file, 16L * 1024 * 1024)
                    ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
                } else a.contentResolver.openFileDescriptor(file.content, "r")
                pfd?.use {
                    synchronized(player) {
                        if (!stopped) player.setDataSource(it.fileDescriptor)
                    }
                } ?: throw UserError("无法读取媒体文件。")
            } finally { temp?.delete() }
        }, { fail() }) { runCatching { player.prepareAsync() }.onFailure { fail() } }
    }

    private fun adjustVideo() {
        if (stopped || !video || stage.width == 0 || stage.height == 0 || player.videoWidth <= 0 || player.videoHeight <= 0) return
        val ratio = minOf(stage.width.toFloat() / player.videoWidth, stage.height.toFloat() / player.videoHeight)
        val w = (player.videoWidth * ratio).toInt()
        val h = (player.videoHeight * ratio).toInt()
        if (w != surface.layoutParams.width || h != surface.layoutParams.height) {
            surface.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        }
    }

    private fun full(enter: Boolean) {
        fullscreen = enter
        bar.visibility = if (enter) GONE else VISIBLE
        controls.visibility = if (enter) GONE else VISIBLE
        shrink.visibility = if (enter) VISIBLE else GONE
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            a.window.insetsController?.apply {
                if (enter) {
                    systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsets.Type.systemBars())
                } else show(WindowInsets.Type.systemBars())
            }
        }
    }

    override fun back(): Boolean {
        if (!fullscreen) return false
        full(false)
        return true
    }

    private fun toggle() {
        if (!ready) return
        if (player.isPlaying) { pause(); return }
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { a.toast("暂时无法播放音频"); return }
        if (ended) { player.seekTo(0); ended = false }
        player.start()
        play.setImageResource(R.drawable.ic_pause)
        play.contentDescription = "暂停"
        play.tooltipText = "暂停"
        stage.keepScreenOn = video
        removeCallbacks(tick)
        post(tick)
    }

    private fun skip(delta: Int) {
        if (!ready) return
        val pos = (player.currentPosition + delta).coerceIn(0, scrub.max)
        player.seekTo(pos)
        ended = false
        scrub.progress = pos
        elapsed.text = time(pos)
    }

    private fun fail() {
        if (failureShown || stopped) return
        if (fullscreen) full(false)
        failureShown = true
        ready = false
        detail.text = a.getString(R.string.media_error, type.title)
        failure("此设备不支持该媒体编码，或文件已损坏。")
    }

    private fun time(ms: Int): String {
        val seconds = maxOf(0, ms / 1000)
        return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }

    override fun checkpoint() { if (ready) where.pos = if (ended) 0 else player.currentPosition }
    override fun pause() {
        if (ready && player.isPlaying) player.pause()
        stage.keepScreenOn = false
        play.setImageResource(R.drawable.ic_play)
        play.contentDescription = "播放"
        play.tooltipText = "播放"
        audio.abandonAudioFocusRequest(focus)
        removeCallbacks(tick)
    }
    override fun stop() {
        if (stopped) return
        if (fullscreen) full(false)
        pause()
        ready = false
        synchronized(player) { stopped = true; player.release() }
    }
}
