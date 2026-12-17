package app.lanye.editor.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document as Columns
import android.provider.OpenableColumns
import app.lanye.editor.core.*
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

class ChangedFile : Exception()

class Files(private val context: Context) {
    private val resolver = context.contentResolver
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val projection = arrayOf(Columns.COLUMN_DOCUMENT_ID, Columns.COLUMN_DISPLAY_NAME,
        Columns.COLUMN_MIME_TYPE, Columns.COLUMN_SIZE, Columns.COLUMN_FLAGS, Columns.COLUMN_LAST_MODIFIED)

    private fun checkUri(uri: Uri) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank() ||
            uri.toString().length > 8192 || uri.userInfo != null) {
            throw UserError("请通过系统文件选择器打开文件。")
        }
    }

    private fun permission(uri: Uri, flag: Int) = context.checkUriPermission(
        uri, Process.myPid(), Process.myUid(), flag) == PackageManager.PERMISSION_GRANTED

    fun persist(uri: Uri, flags: Int) {
        checkUri(uri)
        val mode = flags and (read or write)
        if (mode and read != 0) {
            try { resolver.takePersistableUriPermission(uri, mode) }
            catch (_: SecurityException) { /* Some providers only grant this session. */ }
        }
    }

    fun release(grant: String) {
        if (!grant.startsWith("content:")) return
        runCatching {
            resolver.persistedUriPermissions.firstOrNull { it.uri.toString() == grant }?.let {
                resolver.releasePersistableUriPermission(it.uri, read or if (it.isWritePermission) write else 0)
            }
        }
    }

    private fun Cursor.string(name: String): String? =
        getColumnIndex(name).takeIf { it >= 0 && !isNull(it) }?.let { getString(it) }

    private fun Cursor.long(name: String, fallback: Long): Long =
        getColumnIndex(name).takeIf { it >= 0 && !isNull(it) }?.let { getLong(it) } ?: fallback

    private fun Cursor.document(uri: Uri, tree: String, parts: List<String>,
                                mimeHint: String, writeGrant: Boolean): Document {
        val name = displayName(string(OpenableColumns.DISPLAY_NAME) ?: parts.lastOrNull() ?: "未命名")
        val flags = long(Columns.COLUMN_FLAGS, -1L)
        val canWrite = writeGrant && (flags < 0 || flags.toInt() and Columns.FLAG_SUPPORTS_WRITE != 0)
        return Document(uri.toString(), name, string(Columns.COLUMN_MIME_TYPE) ?: mimeHint,
            long(OpenableColumns.SIZE, -1), canWrite, tree, parts, modified = long(Columns.COLUMN_LAST_MODIFIED, 0))
    }

    fun metadata(uri: Uri, tree: String = "", parts: List<String> = emptyList(),
                 mimeHint: String = "", writable: Boolean = false): Document {
        checkUri(uri)
        val type = runCatching { resolver.getType(uri) }.getOrNull() ?: mimeHint
        val allowed = writable || permission(uri, write)
        val cols = if (DocumentsContract.isDocumentUri(context, uri)) projection
            else arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = try { resolver.query(uri, cols, null, null, null) }
        catch (_: IllegalArgumentException) {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
        }
        return cursor?.use {
            if (!it.moveToFirst()) throw FileNotFoundException()
            it.document(uri, tree, parts, type, allowed)
        } ?: Document(uri.toString(), "未命名", type, writable = allowed, tree = tree, parts = parts)
    }

    fun root(tree: String): Document {
        val uri = Uri.parse(tree)
        checkUri(uri)
        val root = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        return metadata(root, tree, writable = permission(uri, write)).copy(mime = Columns.MIME_TYPE_DIR)
    }

    fun children(folder: Document, exact: String? = null): List<Document> {
        require(folder.tree.isNotEmpty() && folder.folder)
        val tree = Uri.parse(folder.tree)
        checkUri(tree)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(folder.content))
        val results = ArrayList<Document>()
        val allowed = permission(tree, write) || permission(folder.content, write)
        resolver.query(uri, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val id = c.string(Columns.COLUMN_DOCUMENT_ID) ?: continue
                val raw = c.string(Columns.COLUMN_DISPLAY_NAME) ?: continue
                if (exact != null && raw != exact) continue
                if (raw == "." || raw == ".." || raw.length > 255 || raw.any { it == '/' || it.isISOControl() }) continue
                val child = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                results.add(c.document(child, folder.tree, folder.parts + raw, "", allowed))
                if (results.size > 20_000) throw UserError("此目录项目过多，请通过系统选择器打开文件。")
            }
        } ?: throw FileNotFoundException()
        return results
    }

    private fun find(tree: String, parts: List<String>): Document {
        var node = root(tree)
        for (part in parts) {
            if (!node.folder) throw FileNotFoundException()
            val matches = children(node, part)
            if (matches.size > 1) throw UserError("存在多个同名文件，请手动选择。")
            node = matches.singleOrNull() ?: throw FileNotFoundException()
        }
        return node
    }

    /** Only a folder explicitly associated by the user may bridge two distinct SAF providers. */
    fun attach(doc: Document, tree: String, selected: Boolean = false): Document? {
        val treeUri = Uri.parse(tree)
        if (doc.content.authority != treeUri.authority || !DocumentsContract.isDocumentUri(context, doc.content)) {
            // Android's Recents can hand us a MediaStore URI while the folder uses ExternalStorage.
            // Compare the original bytes, never the edited draft. Preserve the original write target.
            if (!selected || doc.size > TextCodec.EDIT_BYTES || doc.name.isBlank()) return null
            val sibling = try { find(tree, listOf(doc.name)) } catch (_: FileNotFoundException) { return null }
            if (sibling.folder || sibling.size > TextCodec.EDIT_BYTES ||
                (doc.size >= 0 && sibling.size >= 0 && doc.size != sibling.size)) return null
            val original = prefix(doc, TextCodec.EDIT_BYTES + 1)
            if (original.size > TextCodec.EDIT_BYTES ||
                !original.contentEquals(prefix(sibling, original.size + 1))) return null
            return doc.copy(tree = tree, parts = sibling.parts)
        }
        val id = DocumentsContract.getDocumentId(doc.content)
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val path = if (id.startsWith("$rootId/")) id.removePrefix("$rootId/").split('/') else listOf(doc.name)
        if (path.size > 48) return null
        val fromTree = try { find(tree, path) } catch (_: FileNotFoundException) { return null }
        return fromTree.takeIf { DocumentsContract.getDocumentId(it.content) == id }
    }

    @android.annotation.SuppressLint("SdCardPath") // Recognize legacy link text only. Access still uses a tree URI.
    fun link(doc: Document, path: String): Document {
        if (doc.sample) {
            val name = Links.resolve(emptyList(), path)?.singleOrNull()
            return if (name in Document.demos) Document.demo(checkNotNull(name)) else throw FileNotFoundException()
        }
        if (doc.member.isNotEmpty()) {
            val member = Links.resolve(doc.member.split('/').dropLast(1), path)?.joinToString("/")
                ?: throw UserError("链接超出了压缩包范围。")
            return doc.copy(name = member.substringAfterLast('/'), member = member, size = -1L, mime = "", writable = false)
        }
        if (doc.tree.isEmpty()) throw UserError("请先选择文件所在的文件夹。")
        val rootId = DocumentsContract.getTreeDocumentId(Uri.parse(doc.tree))
        // For primary storage, map a file:///storage/emulated/0/... URL back to its SAF grant.
        val absolute = path.removePrefix("/storage/emulated/0/").removePrefix("/sdcard/")
        val relative = if (absolute != path) {
            val prefix = rootId.removePrefix("primary:").trimEnd('/') + "/"
            if (!rootId.startsWith("primary:") || !absolute.startsWith(prefix)) throw UserError("文件在授权目录之外。")
            "/" + absolute.removePrefix(prefix)
        } else path
        val parts = Links.resolve(doc.parts.dropLast(1), relative)
            ?: throw UserError("链接超出了已授权的文件夹范围。")
        return find(doc.tree, parts)
    }

    fun input(doc: Document): InputStream {
        if (doc.sample && doc.name in Document.demos) return context.assets.open("samples/" + doc.name)
        checkUri(doc.content)
        if (doc.member.isNotEmpty()) {
            val bytes = archive(doc.copy(member = "")) { it.bytes(doc.member, 16 * 1024 * 1024) }
            return ByteArrayInputStream(bytes)
        }
        return resolver.openInputStream(doc.content) ?: throw FileNotFoundException()
    }

    fun prefix(doc: Document, max: Int) = input(doc).use { it.bounded(max, truncate = true) }

    fun scratch(doc: Document, limit: Long): File {
        if (doc.size > limit) throw UserError("文件超过 " + formatBytes(limit) + " 的预览上限。")
        val file = File.createTempFile("read-", ".tmp", context.cacheDir)
        try {
            input(doc).use { source -> file.outputStream().use { source.copyBounded(it, limit) } }
            return file
        } catch (e: Throwable) { file.delete(); throw e }
    }

    fun <T> archive(doc: Document, action: (PackageReader) -> T): T {
        if (doc.member.isNotEmpty()) throw UserError("暂不展开嵌套压缩包。")
        val file = scratch(doc, 128L * 1024 * 1024)
        try { return PackageReader.open(file, action) } finally { file.delete() }
    }

    /**
     * Refuse stale writes. Keep the old bytes until the provider has returned the expected bytes.
     * SAF does not provide atomic replace for arbitrary documents.
     */
    @Synchronized
    fun save(dest: Document, data: ByteArray, expectedHash: String?): Document {
        checkUri(dest.content)
        if (data.size > TextCodec.EDIT_BYTES) throw UserError("文件超过 4 MB 编辑上限，未写入。")
        if (dest.member.isNotEmpty()) throw UserError("请将压缩包内的文件另存为副本。")
        val before = prefix(dest, TextCodec.EDIT_BYTES + 1)
        if (before.size > TextCodec.EDIT_BYTES ||
            (expectedHash != null && TextCodec.hash(before) != expectedHash) ||
            (expectedHash == null && before.isNotEmpty())) throw ChangedFile()
        if (!before.contentEquals(data)) {
            val recovery = if (before.isNotEmpty()) {
                val tmp = File.createTempFile("before-", ".bin", context.noBackupFilesDir)
                tmp.outputStream().use { it.write(before); it.fd.sync() }
                tmp
            } else null
            try {
                write(dest, data)
                if (!prefix(dest, data.size + 1).contentEquals(data)) throw IOException()
                recovery?.delete()
            } catch (e: Exception) {
                val restored = runCatching {
                    val current = prefix(dest, TextCodec.EDIT_BYTES + 1)
                    if (!current.contentEquals(before)) {
                        if (current.size > data.size || !data.copyOf(current.size).contentEquals(current)) return@runCatching false
                        write(dest, before)
                    }
                    prefix(dest, before.size + 1).contentEquals(before)
                }.getOrDefault(false)
                if (restored) recovery?.delete()
                throw UserError(if (restored) "保存失败，已确认原内容仍在。请另存为副本。"
                    else "文件提供方未能确认写入。请先另存为副本，再检查原文件和本地恢复文件。")
            }
        }
        return runCatching { metadata(dest.content, dest.tree, dest.parts, dest.mime, true) }
            .getOrDefault(dest.copy(size = data.size.toLong(), writable = true))
    }

    private fun write(doc: Document, bytes: ByteArray) {
        val stream = resolver.openOutputStream(doc.content, "wt") ?: throw IOException()
        stream.use { it.write(bytes); it.flush() }
    }
}

fun Throwable.friendly(): String = when (this) {
    is UserError -> message.orEmpty()
    is FileNotFoundException -> "文件不存在或已移动，请重新选择。"
    is SecurityException -> "没有访问权限，请重新选择文件或文件夹。"
    is java.util.zip.ZipException -> "压缩包损坏、已加密或不受支持。"
    is OutOfMemoryError -> "内容太大，当前内存不足。请尝试更小的文件。"
    is IOException -> "读写失败，请检查文件是否可用和设备剩余空间。"
    else -> "无法处理此文件，格式可能不受支持。"
}
