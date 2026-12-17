package app.lanye.editor.core

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset

data class TextPage(val start: Long, val next: Long?, val content: Decoded)

/** Read-only paging. Offsets are byte offsets in the original encoding, never UTF-16 indices. */
object TextPages {
    const val BYTES = 128 * 1024
    fun read(input: InputStream, offset: Long, charset: String?, pageBytes: Int = BYTES): TextPage {
        var skip = offset
        while (skip > 0) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            val n = input.skip(skip)
            if (n > 0) skip -= n
            else if (input.read() < 0) throw UserError("文件内容已变更，请重新打开。")
            else skip--
        }
        return decode(input.bounded(pageBytes + 1, truncate = true), offset, charset, pageBytes)
    }

    fun decode(data: ByteArray, offset: Long = 0, charset: String? = null, pageBytes: Int = BYTES): TextPage {
        val more = data.size > pageBytes
        val guess = charset ?: TextCodec.decode(data.copyOf(minOf(data.size, pageBytes)), partial = more).format.charset
        val decoder = Charset.forName(guess).newDecoder()
        val raw = ByteBuffer.wrap(data, 0, minOf(data.size, pageBytes))
        val chars = CharBuffer.allocate(pageBytes * 2)
        val result = decoder.decode(raw, chars, !more)
        if (result.isError || result.isOverflow) throw UserError("这段内容无法按 $guess 解码，请换一种编码。")
        var consumed = raw.position()
        if (more && chars.position() > 0) {
            // All offered non-UTF-16 encodings represent CR and LF with a single byte.
            // Prefer a complete line, but still advance if the file is a single very long line.
            val step = if (guess.startsWith("UTF-16")) 2 else 1
            if (chars[chars.position() - 1] == '\r') consumed -= step
            var end = consumed
            while (end >= step && end > consumed * 3 / 4) {
                val value = when (guess) {
                    "UTF-16BE" -> if (data[end - 2].toInt() == 0) data[end - 1].toInt() else -1
                    "UTF-16LE" -> if (data[end - 1].toInt() == 0) data[end - 2].toInt() else -1
                    else -> data[end - 1].toInt()
                }
                if (value == 10 || value == 13) { consumed = end; break }
                end -= step
            }
        }
        if (consumed <= 0 && more) throw UserError("无法继续读取此文档。")
        val decoded = TextCodec.decode(data.copyOf(consumed), forced = guess, atStart = offset == 0L)
        return TextPage(offset, if (more) offset + consumed else null, decoded)
    }
}
