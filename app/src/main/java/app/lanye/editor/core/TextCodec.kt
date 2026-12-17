package app.lanye.editor.core

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.security.MessageDigest

class UserError(message: String) : Exception(message)
class BinaryFile : Exception()

enum class Eol(val seq: String) { LF("\n"), CRLF("\r\n"), CR("\r") }

data class TextFormat(
    val charset: String = "UTF-8",
    val bom: Boolean = false,
    val eol: Eol = Eol.LF,
    // One character per newline, only for files with mixed endings.
    val mixed: String? = null
) {
    val title get() = charset + if (bom) " BOM" else ""
    val linesTitle get() = if (mixed == null) eol.name else "混合"
}

data class Decoded(val text: String, val format: TextFormat)

object TextCodec {
    const val EDIT_BYTES = 4 * 1024 * 1024
    const val PREVIEW_CHARS = 400_000
    const val COLOR_CHARS = 200_000
    val charsets = listOf("UTF-8", "GB18030", "GBK", "Big5", "UTF-16LE", "UTF-16BE",
        "Shift_JIS", "windows-1252", "ISO-8859-1")
    private val bom = linkedMapOf(
        "UTF-8" to byteArrayOf(-17, -69, -65),
        "UTF-16LE" to byteArrayOf(-1, -2),
        "UTF-16BE" to byteArrayOf(-2, -1)
    )

    fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { ((it.toInt() and 255) + 256).toString(16).substring(1) }

    private fun guess16(bytes: ByteArray): String? {
        if (bytes.size < 4 || bytes.size % 2 != 0) return null
        val n = minOf(bytes.size, 512)
        var even = 0
        var odd = 0
        for (i in 0 until n) if (bytes[i].toInt() == 0) {
            if (i % 2 == 0) even++ else odd++
        }
        return when {
            odd > n / 5 && even <= n / 50 -> "UTF-16LE"
            even > n / 5 && odd <= n / 50 -> "UTF-16BE"
            else -> null
        }
    }

    fun decode(bytes: ByteArray, forced: String? = null, partial: Boolean = false, atStart: Boolean = true): Decoded {
        val marker = if (!atStart) null else bom.entries.firstOrNull { (_, seq) ->
            bytes.size >= seq.size && seq.indices.all { seq[it] == bytes[it] }
        }
        val candidates = when {
            forced != null -> listOf(forced)
            marker != null -> listOf(marker.key)
            else -> listOfNotNull(guess16(bytes), "UTF-8", "GB18030")
        }
        var result: String? = null
        var format: TextFormat? = null
        for (charset in candidates) {
            val skip = marker?.takeIf { it.key == charset }?.value?.size ?: 0
            val decoder = Charset.forName(charset).newDecoder()
            for (trim in 0..if (partial) minOf(3, bytes.size - skip) else 0) {
                try {
                    val data = decoder.decode(ByteBuffer.wrap(bytes, skip, bytes.size - skip - trim))
                    result = data.toString()
                    format = TextFormat(charset, skip > 0)
                    break
                } catch (_: CharacterCodingException) {
                    // Never replace an undecodable byte with U+FFFD and silently save it.
                }
            }
            if (result != null) break
        }
        val raw = result ?: if (forced == null) throw BinaryFile() else throw UserError("无法用 $forced 解码，请换一种编码。")
        if (raw.any { it == '\u0000' } ||
            raw.count { it < ' ' && it !in "\r\n\t\u000c" } > raw.length / 100) throw BinaryFile()

        val profile = checkNotNull(format)
        if ('\r' !in raw) return Decoded(raw, profile)
        val text = StringBuilder(raw.length)
        val types = StringBuilder()
        val counts = IntArray(Eol.entries.size)
        var i = 0
        while (i < raw.length) {
            val c = raw[i++]
            if (c != '\r' && c != '\n') { text.append(c); continue }
            val eol = when {
                c == '\n' -> Eol.LF
                raw.getOrNull(i) == '\n' -> { i++; Eol.CRLF }
                else -> Eol.CR
            }
            counts[eol.ordinal]++
            types.append(eol.ordinal.digitToChar())
            text.append('\n')
        }
        val main = Eol.entries.maxBy { counts[it.ordinal] }
        return Decoded(text.toString(), profile.copy(eol = main,
            mixed = if (counts.count { it != 0 } > 1) types.toString() else null))
    }

    fun encode(text: String, format: TextFormat): ByteArray {
        val normalized = when {
            format.mixed != null -> buildString {
                var line = 0
                for (c in text) {
                    if (c != '\n') append(c) else {
                        val kind = format.mixed.getOrNull(line++)?.digitToInt()
                        append((kind?.let { Eol.entries.getOrNull(it) } ?: format.eol).seq)
                    }
                }
            }
            format.eol == Eol.LF -> text
            else -> text.replace("\n", format.eol.seq)
        }
        val body = try {
            Charset.forName(format.charset).newEncoder().encode(CharBuffer.wrap(normalized))
        } catch (_: CharacterCodingException) {
            throw UserError("有字符无法用 " + format.charset + " 保存。请改用 UTF-8，原文件未修改。")
        }
        val prefix = if (format.bom) bom[format.charset] ?: byteArrayOf() else byteArrayOf()
        return ByteArray(prefix.size + body.remaining()).also {
            prefix.copyInto(it)
            body.get(it, prefix.size, body.remaining())
        }
    }
}
