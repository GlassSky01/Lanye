package app.lanye.editor.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

fun InputStream.copyBounded(out: OutputStream, limit: Long, truncate: Boolean = false): Long {
    val chunk = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val n = read(chunk, 0, minOf(limit - total + 1, chunk.size.toLong()).toInt())
        if (n == -1) break
        if (total + n > limit) {
            if (!truncate) throw UserError("文件超过 " + formatBytes(limit) + " 的处理上限。")
            out.write(chunk, 0, (limit - total).toInt())
            return limit
        }
        out.write(chunk, 0, n)
        total += n
    }
    return total
}

fun InputStream.bounded(limit: Int, truncate: Boolean = false): ByteArray =
    ByteArrayOutputStream().also { copyBounded(it, limit.toLong(), truncate) }.toByteArray()

data class EntryInfo(val path: String, val size: Long)

/** Archive members are read in memory, never unpacked to paths from the archive. */
class PackageReader(private val zip: ZipFile) {
    private val entries = LinkedHashMap<String, ZipEntry>()
    private var remaining = 28 * 1024 * 1024

    init {
        if (zip.size() > 10_000) throw UserError("压缩包项目过多，无法预览。")
        val all = zip.entries()
        while (all.hasMoreElements()) {
            val entry = all.nextElement()
            val path = entry.name
            if (entry.isDirectory || path.length > 1024 || path.startsWith("/") ||
                path.split('/').any { it == ".." || it == "." || it.isEmpty() } ||
                path.any { it == '\\' || it.isISOControl() }) continue
            if (entries.put(path, entry) != null) throw UserError("压缩包存在重名条目，无法安全预览。")
        }
    }

    val names: Set<String> get() = entries.keys
    fun list() = entries.map { EntryInfo(it.key, it.value.size) }

    fun bytes(path: String, limit: Int = 6 * 1024 * 1024): ByteArray {
        val entry = entries[path] ?: throw UserError("未找到文档内容。")
        val cap = minOf(limit, remaining)
        if (entry.size > cap) throw UserError("压缩包内的内容过大，无法预览。")
        return zip.getInputStream(entry).use { it.bounded(cap) }.also { remaining -= it.size }
    }

    companion object {
        fun <T> open(file: File, block: (PackageReader) -> T): T {
            return ZipFile(file).use { block(PackageReader(it)) }
        }
    }
}
