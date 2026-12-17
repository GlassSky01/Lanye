package app.lanye.editor.ui

import android.text.Spannable
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import app.lanye.editor.core.Highlight
import app.lanye.editor.core.Highlight.Tone

/** Draw-only styling keeps measuring, selection, undo and saved text independent of the lexer. */
class SyntaxToken(val tone: Tone) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(paint: TextPaint) {
        paint.color = when (tone) {
            Tone.KEYWORD -> 0xFF7938A0.toInt()
            Tone.TYPE -> 0xFF006675.toInt()
            Tone.NAME -> 0xFF8A442B.toInt()
            Tone.FUNCTION -> 0xFF814D05.toInt()
            Tone.STRING -> 0xFF176A40.toInt()
            Tone.NUMBER -> 0xFFA43612.toInt()
            Tone.COMMENT -> Paper.muted
            Tone.MARKUP -> 0xFF525259.toInt()
            Tone.TAG, Tone.LITERAL -> 0xFFA12654.toInt()
        }
        when (tone) {
            Tone.KEYWORD, Tone.FUNCTION, Tone.TAG, Tone.LITERAL -> paint.isFakeBoldText = true
            Tone.COMMENT -> paint.textSkewX = -.18f
            else -> Unit
        }
    }
}

fun Spannable.applySyntax(tokens: List<Highlight.Span>) {
    for (token in tokens) {
        if (token.to <= length) setSpan(SyntaxToken(token.tone), token.from, token.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}
