package app.lanye.editor.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*
import app.lanye.editor.R
import app.lanye.editor.core.Kind
import app.lanye.editor.core.ext
import app.lanye.editor.data.Document
import kotlin.math.roundToInt

const val fill = ViewGroup.LayoutParams.MATCH_PARENT
const val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
const val white = Color.WHITE
const val clear = Color.TRANSPARENT
val blue = 0xFF215FEC.toInt()
val deep = 0xFF184AC3.toInt()
val ink = 0xFF13243E.toInt()
val secondary = 0xFF51647F.toInt()
val muted = 0xFF687B95.toInt()
val rule = 0xFFE2EAF5.toInt()
val tint = 0xFFEAF2FF.toInt()
val pale = 0xFFF5F8FD.toInt()
val red = 0xFFBE3544.toInt()
val teal = 0xFF007F79.toInt()
val violet = 0xFF624DBB.toInt()

/** Document ink and paper are independent of the application accent. */
object Paper {
    val title = 0xFF242424.toInt()
    val text = 0xFF333333.toInt()
    val link = 0xFF145BC1.toInt()
    val muted = 0xFF696969.toInt()
    val faint = 0xFF888888.toInt()
    val quote = 0xFFD3D3D3.toInt()
    val line = 0xFFE3E3E3.toInt()
    val shade = 0xFFF6F6F6.toInt()
    val subtle = 0xFFFAFAFA.toInt()
    const val selection = 0x30555555
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
fun Context.dp(value: Float): Float = value * resources.displayMetrics.density

internal const val MAX_COPY_CHARS = 150_000

fun Activity.copyText(value: CharSequence) {
    if (value.length > MAX_COPY_CHARS) {
        alert("内容太长", "请选中需要的片段再复制，或另存为文件。")
        return
    }
    val clip = ClipData.newPlainText("蓝页", value.toString())
    if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    runCatching { getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }
        .onSuccess { if (Build.VERSION.SDK_INT < 33) toast("已复制文本") }
        .onFailure { toast("无法复制，请选中较短的片段。") }
}

fun TextView.simpleWrapping() {
    if (android.os.Build.VERSION.SDK_INT >= 29) {
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
    }
    hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
}

fun View.pad(h: Int, v: Int = h) { pad(h, v, h, v) }
fun View.pad(l: Int, t: Int, r: Int, b: Int) {
    setPadding(context.dp(l), context.dp(t), context.dp(r), context.dp(b))
}

fun Context.shape(color: Int, radius: Int = 0, stroke: Int = clear) =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != clear) setStroke(dp(1), stroke)
    }

fun View.tap(bg: Int = clear, radius: Int = 10, border: Int = clear, action: () -> Unit) {
    background = RippleDrawable(ColorStateList.valueOf(if (bg == blue) 0x42FFFFFF else 0x1C235FE8),
        context.shape(bg, radius, border), context.shape(white, radius))
    isFocusable = true
    setOnClickListener { action() }
}

fun Context.row(gravity: Int = Gravity.CENTER_VERTICAL) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    this.gravity = gravity
    isBaselineAligned = false
}

fun Context.column(gravity: Int = Gravity.NO_GRAVITY) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    this.gravity = gravity
}

fun <T : View> LinearLayout.put(child: T, w: Int = wrap, h: Int = wrap, weight: Float = 0f,
                                left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0): T {
    val p = LinearLayout.LayoutParams(if (w > 0) context.dp(w) else w, if (h > 0) context.dp(h) else h, weight)
    p.setMargins(context.dp(left), context.dp(top), context.dp(right), context.dp(bottom))
    addView(child, p)
    return child
}

fun LinearLayout.gap(size: Int) {
    if (orientation == LinearLayout.HORIZONTAL) put(Space(context), size, 1) else put(Space(context), 1, size)
}
fun LinearLayout.divider(start: Int = 0, end: Int = 0) {
    val p = LinearLayout.LayoutParams(fill, 1).apply { setMargins(context.dp(start), 0, context.dp(end), 0) }
    addView(View(context).apply { setBackgroundColor(rule) }, p)
}
fun Context.scroll(child: View) = ScrollView(this).apply {
    isFillViewport = true
    addView(child, ViewGroup.LayoutParams(fill, wrap))
}
fun Context.label(value: CharSequence, size: Int = 15, color: Int = ink, bold: Boolean = false,
                  lines: Int = 1, align: Int = Gravity.CENTER_VERTICAL): TextView = TextView(this).apply {
    text = value
    textSize = size.toFloat()
    setTextColor(color)
    includeFontPadding = false
    gravity = align
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    if (bold) paint.isFakeBoldText = true
    if (lines > 0) {
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }
    if (lines != 1) setLineSpacing(dp(4f), 1f)
}

fun Context.glyph(res: Int, color: Int = ink, padding: Int = 0) = ImageView(this).apply {
    setImageResource(res)
    if (color != clear) imageTintList = ColorStateList.valueOf(color)
    scaleType = ImageView.ScaleType.FIT_CENTER
    pad(padding)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

fun Context.icon(res: Int, title: String, color: Int = ink, action: () -> Unit) =
    ImageButton(this).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(color)
        contentDescription = title
        tooltipText = title
        scaleType = ImageView.ScaleType.FIT_CENTER
        minimumHeight = dp(48)
        minimumWidth = dp(48)
        tap(radius = 24, action = action)
        pad(12)
    }

fun Context.button(value: String, primary: Boolean = false, action: () -> Unit) =
    label(value, 15, if (primary) white else blue, true, align = Gravity.CENTER).apply {
        tap(if (primary) blue else tint, 12, action = action)
        minHeight = dp(48)
        minWidth = dp(48)
        pad(16, 10)
    }

fun View.enabled(value: Boolean) { isEnabled = value; alpha = if (value) 1f else .35f }

fun Context.input(hintText: String, text: String = "", multi: Boolean = false) = EditText(this).apply {
    hint = hintText
    setText(text)
    setTextColor(ink)
    setHintTextColor(muted)
    textSize = 16f
    setTextIsSelectable(false)
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
        if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
    minHeight = dp(48)
    if (multi) { minLines = 3; maxLines = 9; gravity = Gravity.TOP }
    else setSingleLine()
    background = shape(pale, 10, rule)
    pad(12, 11)
    setSelection(text.length)
}

fun EditText.changed(block: (String) -> Unit) {
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) { block(s.toString()) }
    })
}

fun View.showKeyboard() {
    requestFocus()
    post { if (isAttachedToWindow) context.getSystemService(InputMethodManager::class.java).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT) }
}
fun View.hideKeyboard() {
    context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
}
fun Context.toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
fun Context.alert(title: String, message: String) {
    AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("知道了", null).show()
}
fun Context.confirm(title: String, detail: CharSequence, ok: String, action: () -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setMessage(detail)
        .setNegativeButton("取消", null).setPositiveButton(ok) { _, _ -> action() }.show()
}

fun Activity.prompt(title: String, value: String, hint: String, multi: Boolean = false,
                    numbers: Boolean = false, ok: String = "确定", onValue: (String) -> Unit) {
    val field = input(hint, value, multi)
    if (numbers) field.inputType = InputType.TYPE_CLASS_NUMBER
    val wrapper = column().apply { pad(22, 12, 22, 0); put(field, fill) }
    val dialog = AlertDialog.Builder(this).setTitle(title).setView(wrapper)
        .setNegativeButton("取消", null).setPositiveButton(ok) { _, _ -> onValue(field.text.toString()) }.create()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    dialog.show()
    if (!multi) field.selectAll()
    field.showKeyboard()
}

data class Action(val icon: Int, val title: String, val detail: String = "", val color: Int = ink, val run: () -> Unit)

fun Activity.sheet(title: String, actions: List<Action>) {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val box = column().apply {
        background = shape(white, 22)
        pad(10, 8, 10, 10)
    }
    val head = row().apply {
        put(label(title, 19, bold = true), 0, 56, 1f, left = 12)
        put(icon(R.drawable.ic_close, "关闭", secondary) { dialog.dismiss() }, 48, 48)
    }
    box.put(head, fill)
    val list = column()
    for (item in actions) {
        val r = row().apply {
            tap { dialog.dismiss(); item.run() }
            pad(12, 10)
            minimumHeight = dp(52)
            put(glyph(item.icon, if (item.color == ink) blue else item.color), 22, 22)
            val labels = column()
            labels.put(label(item.title, 16, item.color, lines = 2), fill)
            if (item.detail.isNotEmpty()) labels.put(label(item.detail, 13, secondary, lines = 3), fill, top = 4)
            put(labels, 0, wrap, 1f, left = 16)
        }
        list.put(r, fill)
    }
    val body = scroll(list)
    box.put(body, fill, wrap, 1f)
    dialog.setContentView(box)
    dialog.setCanceledOnTouchOutside(true)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        setDimAmount(.26f)
        attributes = attributes.apply { y = dp(10) }
    }
    dialog.show()
    val width = minOf(resources.displayMetrics.widthPixels - dp(20), dp(540))
    dialog.window?.setLayout(width, wrap)
}

fun Context.fileBadge(doc: Document): View {
    val kind = doc.kind
    val (accent, soft) = when (kind) {
        Kind.TABLE -> teal to 0xFFE3F7F1.toInt()
        Kind.JSON, Kind.CODE -> violet to 0xFFF0EDFF.toInt()
        Kind.IMAGE, Kind.AUDIO, Kind.VIDEO -> 0xFF226CA2.toInt() to 0xFFE2F4FF.toInt()
        Kind.PDF -> red to 0xFFFFEEF0.toInt()
        Kind.ARCHIVE -> 0xFF975615.toInt() to 0xFFFFF3DD.toInt()
        else -> blue to tint
    }
    val icon = when (kind) {
        Kind.FOLDER -> R.drawable.ic_folder
        Kind.IMAGE -> R.drawable.ic_image
        Kind.AUDIO -> R.drawable.ic_music
        Kind.VIDEO -> R.drawable.ic_play
        Kind.ARCHIVE -> R.drawable.ic_archive
        Kind.BOOK -> R.drawable.ic_book
        Kind.CODE -> R.drawable.ic_code
        Kind.JSON -> R.drawable.ic_json
        Kind.TABLE -> R.drawable.ic_table
        else -> 0
    }
    val badge = if (icon != 0) glyph(icon, accent, 10) else {
        val short = doc.name.ext().uppercase().takeIf { it.length in 1..4 } ?: when (kind) {
            Kind.MARKDOWN -> "MD"
            Kind.BINARY -> "BIN"
            else -> "TXT"
        }
        label(short, if (short.length == 4) 11 else 13, accent, true, align = Gravity.CENTER)
    }
    badge.background = shape(soft, 12)
    return badge
}

fun Context.fileRow(doc: Document, detail: String = "", favorite: Boolean = false,
                    more: (() -> Unit)? = null, open: () -> Unit) = row().apply {
    tap(radius = 0, action = open)
    pad(20, 10, if (more == null) 20 else 8, 10)
    minimumHeight = dp(72)
    put(fileBadge(doc), 44, 44)
    val body = column()
    body.put(label(doc.name, 16, ink, bold = true).apply { ellipsize = TextUtils.TruncateAt.MIDDLE }, fill)
    if (detail.isNotBlank()) body.put(label(detail, 13, muted), fill, top = 5)
    put(body, 0, wrap, 1f, left = 14)
    if (favorite) put(glyph(R.drawable.ic_star, blue), 18, 18, left = 6)
    if (more != null) {
        put(icon(R.drawable.ic_overflow, "更多操作 · " + doc.name, secondary, more), 48, 48)
        setOnLongClickListener { more(); true }
    } else put(glyph(R.drawable.ic_next, muted), 17, 17, left = 8)
}

fun Context.errorView(text: String, action: String, retry: () -> Unit) = column(Gravity.CENTER).apply {
    pad(30)
    put(glyph(R.drawable.ic_info, blue), 36, 36)
    put(label(text, 16, secondary, lines = 0, align = Gravity.CENTER), fill, top = 18)
    put(button(action, action = retry), top = 18)
}

fun Context.loading(text: String) = column(Gravity.CENTER).apply {
    put(ProgressBar(context), 32, 32)
    put(label(text, 14, secondary), top = 12)
}
