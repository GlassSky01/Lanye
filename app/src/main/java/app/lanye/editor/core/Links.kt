package app.lanye.editor.core

import java.net.IDN
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

sealed class LinkTarget {
    data class External(val url: String, val host: String) : LinkTarget()
    data class Local(val path: String, val anchor: String) : LinkTarget()
    data class Section(val anchor: String) : LinkTarget()
    data class Blocked(val reason: String) : LinkTarget()
}

/** No content://, intent://, implicit app commands or file-system access from document text. */
object Links {
    private val scheme = Regex("^[a-zA-Z][a-zA-Z0-9+.\\-]*:")
    private val badPercent = Regex("%(?![0-9A-Fa-f]{2})")
    private val unsafe = Regex("[\\x00-\\x1f\\x7f\\u202a-\\u202e\\u2066-\\u2069\\u200e\\u200f\\u061c]")
    private val authorityPort = Regex(":[0-9]{1,5}$")
    private val phone = Regex("(?i)tel:\\+?[0-9 ()-]{3,32}")
    private val mail = Regex("(?i)mailto:[^@?,;\\s]+@[^@?,;\\s]+")
    private val inline = Regex(
        """(?i)(?:https?://|www\.)[^\s<>"'“”‘’，。！？、；（）【】]++|(?<![\w.+-])(?:mailto:)?[\w.+-]{1,128}+@[\w.-]{1,254}\.[a-z]{2,20}|(?:file://|\.\.?/)[^\s<>"'，。！？、；（）【】]++|(?<![\w\u4e00-\u9fff.+/-])(?:[\w\u4e00-\u9fff.+-]{1,255}+/){0,48}+[\w\u4e00-\u9fff.+-]{1,255}\.(?:md|txt|json|csv|tsv|pdf|html?|xml|docx|pptx|xlsx|kt|py|js|java|png|jpg|jpeg|gif|webp|mp[34]|svg|epub|yaml|yml|log|zip)(?:#[^\s，。！？、；（）【】]*)?(?![\w])"""
    )

    private fun decoded(value: String) = URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    private fun invalid() = LinkTarget.Blocked("链接格式无效，已停止跳转。")

    fun classify(raw: String): LinkTarget {
        val s = raw.trim()
        if (s.isEmpty() || s.length > 4096 || unsafe.containsMatchIn(s) ||
            badPercent.containsMatchIn(s) || '\\' in s || s.startsWith("//")) return invalid()
        return try {
            val de = decoded(s)
            if (unsafe.containsMatchIn(de) || '\ufffd' in de) return invalid()
            val key = scheme.find(s)?.value?.lowercase(Locale.ROOT)
            when {
                s.startsWith("#") -> LinkTarget.Section(decoded(s.drop(1)))
                key == "http:" || key == "https:" || s.startsWith("www.", true) -> {
                    val parsed = URI(if (key == null) "https://$s" else s)
                    val auth = parsed.rawAuthority ?: return invalid()
                    if (auth.length > 320 || auth.any { it in "@%\\ " }) return invalid()
                    val port = authorityPort.find(auth)?.value.orEmpty()
                    val host = auth.removeSuffix(port)
                    val ascii = if (host.startsWith("[") && parsed.host != null) host
                        else IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES)
                    if (ascii.isBlank() || ascii == "." || ascii.length > 255 ||
                        (port.isNotEmpty() && port.drop(1).toInt() !in 1..65535)) return invalid()
                    val normalized = parsed.scheme.lowercase(Locale.ROOT) + "://" + ascii + port +
                        parsed.rawPath.orEmpty() + (parsed.rawQuery?.let { "?$it" } ?: "") +
                        (parsed.rawFragment?.let { "#$it" } ?: "")
                    if (URI(normalized).host == null && host.all { it.isDigit() || it == '.' }) return invalid()
                    LinkTarget.External(normalized, ascii + port)
                }
                phone.matches(s) -> LinkTarget.External("tel:" + s.substringAfter(':').replace(" ", ""), "拨号")
                mail.matches(s) && '%' !in s -> LinkTarget.External("mailto:" + s.substringAfter(':'), "电子邮件")
                key != null && key != "file:" -> LinkTarget.Blocked("不支持此链接类型，只允许文档、网页、邮件和拨号链接。")
                else -> {
                    val local = if (key == "file:") {
                        val uri = URI(s)
                        if (!uri.rawAuthority.isNullOrEmpty() || uri.rawPath == null) return invalid()
                        uri.rawPath
                    } else s.substringBefore('#').substringBefore('?')
                    val path = decoded(local)
                    if (path.isBlank() || path.startsWith("//") || '\\' in path || scheme.containsMatchIn(path)) return invalid()
                    LinkTarget.Local(path, decoded(s.substringAfter('#', "")))
                }
            }
        } catch (_: IllegalArgumentException) { invalid() }
          catch (_: java.net.URISyntaxException) { invalid() }
    }

    /** Base is the parent folder inside the user's grant. A path cannot escape that grant. */
    fun resolve(base: List<String>, path: String): List<String>? {
        if (path.isEmpty() || path.length > 4096 || '\\' in path || unsafe.containsMatchIn(path)) return null
        val result = if (path.startsWith('/')) mutableListOf() else base.toMutableList()
        for (part in path.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (result.isEmpty()) return null else result.removeAt(result.lastIndex)
                else -> {
                    if (part.length > 255 || result.size >= 48) return null
                    result.add(part)
                }
            }
        }
        return result
    }

    data class Found(val start: Int, val end: Int, val href: String)
    fun find(text: CharSequence, max: Int = 500): List<Found> {
        val found = mutableListOf<Found>()
        for (match in inline.findAll(text)) {
            val clean = match.value.trimEnd('.', ',', ';', ':', '!', '?', '>', ']', '}').let {
                if (it.endsWith(")") && it.count { c -> c == ')' } > it.count { c -> c == '(' }) it.dropLast(1) else it
            }
            val href = if ('@' in clean && ':' !in clean) "mailto:$clean" else clean
            if (classify(href) !is LinkTarget.Blocked) found.add(Found(match.range.first, match.range.first + clean.length, href))
            if (found.size >= max) break
        }
        return found
    }

    fun slug(raw: String): String = raw.lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), "-")
        .filter { it.isLetterOrDigit() || it == '-' || it == '_' }

    fun lineAnchor(raw: String): Int? {
        val number = Regex("(?i)^L?(\\d+)(?:-L?\\d+)?$").matchEntire(raw)?.groupValues?.get(1)?.toIntOrNull()
        return number?.takeIf { it > 0 }
    }

    fun lineOffset(text: CharSequence, line: Int): Int {
        var wanted = line - 1
        if (wanted <= 0) return 0
        text.forEachIndexed { i, c -> if (c == '\n' && --wanted == 0) return i + 1 }
        return text.length
    }
}
