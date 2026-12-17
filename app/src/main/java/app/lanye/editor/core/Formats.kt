package app.lanye.editor.core

import java.util.Locale

enum class Kind(val title: String) {
    TEXT("文本"), CODE("代码"), MARKDOWN("Markdown"), HTML("HTML"), JSON("JSON"),
    TABLE("表格"), PDF("PDF"), IMAGE("图片"), AUDIO("音频"), VIDEO("视频"),
    OFFICE("办公文档"), BOOK("电子书"), ARCHIVE("压缩包"), BINARY("二进制"), FOLDER("文件夹");

    val editable: Boolean get() = this in setOf(TEXT, CODE, MARKDOWN, HTML, JSON, TABLE)
    val previewFirst: Boolean get() = this in setOf(MARKDOWN, HTML, TABLE)
}

fun String.ext(): String = substringAfterLast('.', "").lowercase(Locale.ROOT)

private fun words(s: String) = s.split(' ').toSet()

object Formats {
    private val text = words("txt text log nfo srt ass vtt sub lrc org rst adoc tex bib rtftext tsvinfo diff patch todo out list readme license csvt")
    private val code = words(
        "kt kts java py pyw js mjs cjs ts tsx jsx vue svelte css scss less sass dart go swift m mm " +
            "xml xsd xsl svg plist iml properties gradle yaml yml toml ini cfg conf config env gitignore gitattributes " +
            "editorconfig sql lua cpp c h hpp cc cxx cs php rb rs r scala groovy sh bash zsh fish bat cmd ps1 " +
            "pl pm dockerfile makefile mk cmake nginx graphql gql proto ktm smali nginxconf asm pas v hd zig jsonl ndjson jsonc json5")
    private val image = words("jpg jpeg png apng webp bmp gif heic heif avif ico dng")
    private val audio = words("mp3 m4a ogg oga opus wav aac flac mid midi amr")
    private val video = words("mp4 m4v webm mkv mov 3gp 3gpp avi mpg mpeg tsvid")
    private val office = words("docx docm xlsx xlsm pptx pptm odt ods odp")
    private val binaries = words("doc xls ppt exe dll bin so rar 7z gz tgz bz2 xz tar class dex db sqlite sqlite3 ttf woff woff2 otf psd dat enc")
    private val exactCode = words("makefile cmakelists.txt dockerfile gemfile procfile gradlew podfile")
    private val mimes = mapOf(
        "md" to "text/markdown", "markdown" to "text/markdown", "csv" to "text/csv",
        "tsv" to "text/tab-separated-values", "json" to "application/json", "html" to "text/html",
        "xml" to "application/xml", "css" to "text/css", "js" to "text/javascript", "txt" to "text/plain"
    )

    fun mimeForNew(name: String) = mimes[name.ext()] ?: "application/octet-stream"

    fun of(name: String, mime: String? = null): Kind {
        val type = mime.orEmpty().substringBefore(';').lowercase(Locale.ROOT)
        if (name.lowercase(Locale.ROOT) in exactCode) return Kind.CODE
        return when (name.ext()) {
            "md", "mdown", "mdx", "markdown", "mkd" -> Kind.MARKDOWN
            "htm", "html", "xhtml" -> Kind.HTML
            "csv", "tsv" -> Kind.TABLE
            "json", "geojson", "ipynb", "webmanifest" -> Kind.JSON
            "pdf" -> Kind.PDF
            "epub" -> Kind.BOOK
            "zip", "jar", "apk", "cbz", "aab" -> Kind.ARCHIVE
            in text -> Kind.TEXT
            in code -> Kind.CODE
            in image -> Kind.IMAGE
            in audio -> Kind.AUDIO
            in video -> Kind.VIDEO
            in office -> Kind.OFFICE
            in binaries -> Kind.BINARY
            else -> when {
                type == "application/pdf" -> Kind.PDF
                type == "application/epub+zip" -> Kind.BOOK
                type == "text/markdown" -> Kind.MARKDOWN
                type == "text/html" -> Kind.HTML
                type == "text/csv" || type == "text/tab-separated-values" -> Kind.TABLE
                type == "application/json" || type.endsWith("+json") -> Kind.JSON
                type.endsWith("xml") || type.endsWith("javascript") -> Kind.CODE
                type.startsWith("image/") -> Kind.IMAGE
                type.startsWith("audio/") -> Kind.AUDIO
                type.startsWith("video/") -> Kind.VIDEO
                type.contains("officedocument.") || type.contains("opendocument.") -> Kind.OFFICE
                type == "application/zip" -> Kind.ARCHIVE
                else -> Kind.TEXT // Unknown extensions undergo a binary check before the editor opens.
            }
        }
    }

    fun signature(data: ByteArray): Kind? {
        fun starts(vararg bytes: Int) = bytes.size <= data.size &&
            bytes.indices.all { (data[it].toInt() and 255) == bytes[it] }
        return when {
            starts(0x25, 0x50, 0x44, 0x46, 0x2d) -> Kind.PDF
            starts(0x50, 0x4b, 3, 4) -> Kind.ARCHIVE
            starts(0x89, 0x50, 0x4e, 0x47) || starts(0xff, 0xd8, 0xff) ||
                starts(0x47, 0x49, 0x46, 0x38) -> Kind.IMAGE
            starts(0x49, 0x44, 0x33) || starts(0x66, 0x4c, 0x61, 0x43) -> Kind.AUDIO
            starts(0x7f, 0x45, 0x4c, 0x46) || starts(0xd0, 0xcf, 0x11, 0xe0) ||
                starts(0x1f, 0x8b) || starts(0x52, 0x61, 0x72, 0x21) -> Kind.BINARY
            else -> null
        }
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes < 0 -> "大小未知"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
    else -> String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0)
}

/** Remove direction controls from names shown in prompts, never from document contents. */
fun displayName(raw: String): String = raw.filterNot {
    it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' ||
        it in "\u200e\u200f\u061c"
}.trim().take(255).ifEmpty { "未命名" }
