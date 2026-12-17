package app.lanye.editor.data

import android.net.Uri
import android.provider.DocumentsContract
import app.lanye.editor.core.Formats
import app.lanye.editor.core.Kind
import org.json.JSONArray
import org.json.JSONObject

/** Provider identifiers are opaque. parts are names obtained by walking a granted tree. */
data class Document(
    val uri: String,
    val name: String,
    val mime: String = "",
    val size: Long = -1,
    val writable: Boolean = false,
    val tree: String = "",
    val parts: List<String> = emptyList(),
    val member: String = "",
    val modified: Long = 0L
) {
    val content: Uri get() = Uri.parse(uri)
    val sample get() = uri.startsWith("demo:")
    val fresh get() = uri.isEmpty()
    val folder get() = mime == DocumentsContract.Document.MIME_TYPE_DIR
    val kind get() = if (folder) Kind.FOLDER else Formats.of(name, mime)
    val id get() = uri + if (member.isEmpty()) "" else "\n$member"
    val canOverwrite get() = writable && !fresh && !sample && member.isEmpty()
    val grant get() = tree.ifEmpty { uri }

    fun json() = JSONObject().put("uri", uri).put("name", name).put("mime", mime)
        .put("size", size).put("write", writable).put("tree", tree)
        .put("parts", JSONArray(parts)).put("member", member).put("modified", modified)

    companion object {
        val demos = listOf("从这里开始.md", "阅读清单.csv", "配色方案.json", "示例代码.kt")
        fun demo(name: String) = Document("demo:$name", name)
        fun new(name: String) = Document("", name, Formats.mimeForNew(name))
        fun parse(json: JSONObject): Document {
            val array = json.optJSONArray("parts") ?: JSONArray()
            return Document(json.getString("uri"), json.getString("name"), json.optString("mime"),
                json.optLong("size", -1), json.optBoolean("write"), json.optString("tree"),
                List(array.length()) { array.getString(it) }, json.optString("member"), json.optLong("modified"))
        }
    }
}
