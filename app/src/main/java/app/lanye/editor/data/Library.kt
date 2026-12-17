package app.lanye.editor.data

import android.content.Context
import android.util.AtomicFile
import app.lanye.editor.core.Eol
import app.lanye.editor.core.TextCodec
import app.lanye.editor.core.TextFormat
import app.lanye.editor.core.bounded
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class Recent(val doc: Document, val time: Long, val favorite: Boolean, val position: Int = 0,
                  val preview: Boolean? = null, val point: ReadingPoint? = null)

class Library(context: Context, private val files: Files) {
    private val store = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    var remoteImages: Boolean
        get() = store.getBoolean("remoteImages", true)
        set(value) { store.edit().putBoolean("remoteImages", value).apply() }
    var remember: Boolean
        get() = store.getBoolean("remember", true)
        set(value) {
            store.edit().putBoolean("remember", value).apply()
            if (!value) clearHistory()
        }
    var fontSize: Int
        get() = store.getInt("size", 17)
        set(value) { store.edit().putInt("size", value.coerceIn(12, 28)).apply() }
    var spacing: Int
        get() = store.getInt("space", 6)
        set(value) { store.edit().putInt("space", value.coerceIn(0, 16)).apply() }
    var wrap: Boolean
        get() = store.getBoolean("wrap", true)
        set(value) { store.edit().putBoolean("wrap", value).apply() }
    var numbers: Boolean
        get() = store.getBoolean("numbers", true)
        set(value) { store.edit().putBoolean("numbers", value).apply() }
    var syntax: Boolean
        get() = store.getBoolean("syntax", true)
        set(value) { store.edit().putBoolean("syntax", value).apply() }
    var drafts: Boolean
        get() = store.getBoolean("drafts", true)
        set(value) { store.edit().putBoolean("drafts", value).apply() }
    var sortByName: Boolean
        get() = store.getBoolean("sort", false)
        set(value) { store.edit().putBoolean("sort", value).apply() }
    var showSamples: Boolean
        get() = store.getBoolean("samples", true)
        set(value) { store.edit().putBoolean("samples", value).apply() }

    private val items = ArrayList<Recent>()
    private val dirs = ArrayList<Document>()
    val recents: List<Recent> get() = items.toList()
    val folders: List<Document> get() = dirs.toList()

    init {
        runCatching {
            val history = JSONArray(store.getString("recent", "[]"))
            for (i in 0 until history.length()) {
                val o = history.getJSONObject(i)
                items.add(Recent(Document.parse(o), o.optLong("time"), o.optBoolean("favorite"), o.optInt("position"),
                    if (o.has("preview")) o.getBoolean("preview") else null,
                    ReadingPoint.parse(o.optJSONArray("point"))))
            }
            val trees = JSONArray(store.getString("trees", "[]"))
            for (i in 0 until trees.length()) dirs.add(Document.parse(trees.getJSONObject(i)))
        }
    }

    private fun save() {
        val history = JSONArray()
        for (item in items) history.put(item.doc.json().put("time", item.time)
            .put("favorite", item.favorite).put("position", item.position).put("preview", item.preview)
            .put("point", item.point?.json()))
        val trees = JSONArray()
        dirs.forEach { trees.put(it.json()) }
        store.edit().putString("recent", history.toString()).putString("trees", trees.toString()).apply()
    }

    private fun releaseUnused(doc: Document) {
        if (items.none { it.doc.grant == doc.grant } && dirs.none { it.grant == doc.grant }) files.release(doc.grant)
    }

    fun folder(doc: Document) {
        dirs.removeAll { it.tree == doc.tree }
        dirs.add(0, doc)
        save()
    }

    fun forgetFolder(tree: String) {
        val standalone = items.filter { it.doc.tree == tree && it.doc.grant != tree }
        items.removeAll { it.doc.tree == tree }
        dirs.removeAll { it.tree == tree }
        standalone.forEach { releaseUnused(it.doc) }
        files.release(tree)
        save()
    }

    fun lookup(doc: Document) = items.firstOrNull { it.doc.id == doc.id }

    fun opened(doc: Document, favorite: Boolean? = null) {
        if (doc.fresh || doc.sample || doc.folder || doc.member.isNotEmpty()) return
        val old = lookup(doc)
        val star = favorite ?: old?.favorite ?: false
        items.removeAll { it.doc.id == doc.id }
        if (remember || star) items.add(0, Recent(doc, System.currentTimeMillis(), star,
            old?.position ?: 0, old?.preview, old?.point))
        while (items.count { !it.favorite } > 40) {
            val last = items.removeAt(items.indexOfLast { !it.favorite })
            releaseUnused(last.doc)
        }
        save()
    }

    fun position(doc: Document, offset: Int, preview: Boolean?, point: ReadingPoint?) {
        if (!remember) return
        val index = items.indexOfFirst { it.doc.id == doc.id }
        if (index >= 0) { items[index] = items[index].copy(position = offset, preview = preview, point = point); save() }
    }

    fun remove(doc: Document) {
        items.removeAll { it.doc.id == doc.id }
        releaseUnused(doc)
        save()
    }

    fun clearHistory() {
        val removed = items.filterNot { it.favorite }
        items.removeAll { !it.favorite }
        items.replaceAll { it.copy(position = 0, preview = null, point = null) }
        removed.forEach { releaseUnused(it.doc) }
        save()
    }
}

data class Draft(val id: String, val doc: Document, val text: String, val format: TextFormat,
                 val originalHash: String?, val position: Int)

/** Per-document autosave is independent of saving through a provider. Never log names or bytes. */
class Drafts(context: Context) {
    private val root = File(context.noBackupFilesDir, "drafts").apply { mkdirs() }
    private val queue = Executors.newSingleThreadExecutor()
    private fun file(id: String): AtomicFile {
        require(id.matches(Regex("[a-f0-9]{64}")))
        return AtomicFile(File(root, id))
    }

    fun update(draft: Draft, failed: () -> Unit) {
        queue.execute {
            val f = file(draft.id)
            runCatching {
                val stream = f.startWrite()
                try {
                    val fmt = draft.format
                    val json = draft.doc.json().put("charset", fmt.charset).put("bom", fmt.bom)
                        .put("eol", fmt.eol.name).put("hash", draft.originalHash ?: "")
                        .put("cursor", draft.position)
                    val out = DataOutputStream(stream)
                    val header = json.toString().toByteArray()
                    out.writeInt(header.size)
                    out.write(header)
                    val mixed = fmt.mixed.orEmpty().toByteArray()
                    out.writeInt(mixed.size)
                    out.write(mixed)
                    out.write(draft.text.toByteArray())
                    out.flush()
                    f.finishWrite(stream)
                } catch (e: Throwable) { f.failWrite(stream); throw e }
            }.onFailure { failed() }
        }
    }

    fun delete(id: String) { queue.execute { file(id).delete() } }
    fun clear() { queue.execute { root.listFiles()?.forEach { it.delete() } } }

    private fun DataInputStream.header(): JSONObject {
        val bytes = ByteArray(readInt().also { require(it in 1..262144) })
        readFully(bytes)
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }

    // Called from a screen worker. Reads must observe earlier writes and removals, including
    // AtomicFile's temporary rename, so all disk access goes through the same executor.
    private fun <T> orderedRead(block: () -> T): T = queue.submit(Callable(block)).get()

    fun list() = orderedRead {
        root.listFiles().orEmpty().filter { it.name.matches(Regex("[a-f0-9]{64}")) }
            .sortedByDescending { it.lastModified() }.mapNotNull { f ->
                runCatching {
                    file(f.name).openRead().use { f.name to Document.parse(DataInputStream(it).header()) }
                }.getOrNull()
            }
    }

    fun read(id: String): Draft = orderedRead { readFile(id) }

    private fun readFile(id: String): Draft = DataInputStream(file(id).openRead()).use { input ->
        val h = input.header()
        val mixed = ByteArray(input.readInt().also { require(it in 0..TextCodec.EDIT_BYTES) })
        input.readFully(mixed)
        val format = TextFormat(h.getString("charset"), h.getBoolean("bom"), Eol.valueOf(h.getString("eol")),
            mixed.takeIf { it.isNotEmpty() }?.toString(Charsets.UTF_8))
        Draft(id, Document.parse(h), input.bounded(16 * 1024 * 1024).toString(Charsets.UTF_8), format,
            h.optString("hash").ifEmpty { null }, h.optInt("cursor"))
    }
}
