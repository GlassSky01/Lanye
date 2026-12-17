package app.lanye.editor.core

import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Image references are data, never intents or executable markup. */
sealed class PictureSource {
    data class Remote(val url: HttpUrl) : PictureSource()
    data class Local(val path: String) : PictureSource()
    data class Member(val path: String) : PictureSource()
    data class Embedded(val data: String) : PictureSource() {
        fun bytes(): ByteArray = try {
            Base64.getDecoder().decode(data.filterNot { it.isWhitespace() })
        } catch (_: IllegalArgumentException) { throw UserError("内嵌图片数据无效") }
    }

    companion object {
        const val MAX_BYTES = 10 * 1024 * 1024
        private val inlineType = Regex("(?i)data:image/(png|jpeg|jpg|gif|webp|bmp|avif|heif|x-icon);base64")

        fun parse(image: Illustration): PictureSource {
            image.member?.let {
                if (it.isBlank()) throw UserError("书中未找到这张图片")
                return Member(it)
            }
            val raw = image.source.trim()
            if (raw.startsWith("data:", true)) {
                if (raw.length > 512 * 1024 || !inlineType.matches(raw.substringBefore(',')))
                    throw UserError("不支持这种内嵌图片")
                return Embedded(raw.substringAfter(',', ""))
            }
            val ref = if (raw.startsWith("//")) "https:$raw" else raw
            return when (val link = Links.classify(ref.replace(" ", "%20"))) {
                is LinkTarget.Local -> Local(link.path)
                is LinkTarget.External -> Remote(ImageNetwork.validate(link.url))
                else -> throw UserError("图片地址无效或不受支持")
            }
        }
    }
}

/** Limit automatic requests separately for every open reading view, even for chunked bodies. */
class ImageQuota(private var bytes: Long = 48L * 1024 * 1024, private var requests: Int = 48) {
    @Synchronized fun begin() {
        if (requests <= 0 || bytes <= 0) throw UserError("已达本次自动加载上限")
        requests--
    }

    @Synchronized private fun spend(n: Int) {
        bytes -= n
        if (bytes < 0) throw UserError("已达本次自动加载上限")
    }

    fun metered(input: InputStream): InputStream = object : FilterInputStream(input) {
        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            val n = super.read(buffer, off, len)
            if (n > 0) spend(n)
            return n
        }
        override fun read(): Int = super.read().also { if (it >= 0) spend(1) }
    }
}

object ImageNetwork {
    // Evaluate the addresses actually passed to the HTTP client's socket, without a second DNS lookup.
    fun publicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val b = address.address.map { it.toInt() and 255 }
        if (b.size == 16) {
            if (b[0] !in 0x20..0x3f || (b[0] == 0x20 && b[1] == 2)) return false
            if (b[0] == 0x20 && b[1] == 1 && (b[2] == 0 || (b[2] == 0x0d && b[3] == 0xb8))) return false
            return true
        }
        if (b.size != 4 || b[0] == 0 || b[0] >= 224) return false
        return !(b[0] == 100 && b[1] in 64..127 ||
            b[0] == 192 && b[1] == 0 && b[2] in listOf(0, 2) ||
            b[0] == 192 && b[1] == 88 && b[2] == 99 ||
            b[0] == 198 && (b[1] in 18..19 || b[1] == 51 && b[2] == 100) ||
            b[0] == 203 && b[1] == 0 && b[2] == 113)
    }

    fun validate(raw: String): HttpUrl {
        val external = Links.classify(raw) as? LinkTarget.External
        if (external == null || !external.url.startsWith("https://")) throw UserError("仅加载 HTTPS 网络图片")
        val url = external.url.toHttpUrlOrNull() ?: throw UserError("图片地址无效")
        val host = url.host.trimEnd('.')
        // Literal addresses are sometimes handled by clients without invoking the DNS implementation.
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || host.all { it.isDigit() || it == '.' } ||
            ':' in host || '.' !in host || host.endsWith(".localhost") || host.endsWith(".local") ||
            host.endsWith(".internal") || host.endsWith(".home.arpa")) throw UserError("仅加载公网域名的图片")
        return url.newBuilder().fragment(null).build()
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    Dns.SYSTEM.lookup(hostname).filter(::publicAddress).ifEmpty {
                        throw UnknownHostException("非公网图片地址")
                    }
            })
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(18, TimeUnit.SECONDS)
            .build()
    }
}

/** A per-task cancellation handle. Redirects, including protocol-relative ones, are checked again. */
class PictureDownload(private val client: Call.Factory = ImageNetwork.client) {
    @Volatile private var cancelled = false
    @Volatile private var call: Call? = null

    fun cancel() {
        cancelled = true
        call?.cancel()
    }

    fun fetch(source: PictureSource.Remote, quota: ImageQuota? = null): ByteArray {
        var url = ImageNetwork.validate(source.url.toString())
        repeat(4) { hop ->
            if (cancelled || Thread.currentThread().isInterrupted) throw InterruptedIOException()
            quota?.begin()
            val request = Request.Builder().url(url)
                .header("Accept", "image/webp, image/png, image/jpeg, image/gif, image/*;q=0.8")
                .header("Cache-Control", "no-store")
                .header("User-Agent", "Lanye/1.1 (Android)")
                .get().build()
            val next = client.newCall(request)
            call = next
            if (cancelled || Thread.currentThread().isInterrupted) {
                next.cancel()
                throw InterruptedIOException()
            }
            next.execute().use { response ->
                if (response.isRedirect) {
                    val location = response.header("Location").orEmpty()
                    if (hop == 3 || location.isBlank() || location.length > 4096 || '\\' in location)
                        throw UserError("图片重定向无效")
                    val dest = url.resolve(location) ?: throw UserError("图片重定向无效")
                    url = ImageNetwork.validate(dest.toString())
                } else {
                    if (!response.isSuccessful) throw UserError("图片请求失败（" + response.code + "）")
                    val body = response.body ?: throw UserError("图片为空")
                    val type = body.contentType()
                    if (type != null && type.type != "image" && type.subtype != "octet-stream")
                        throw UserError("返回的内容不是图片")
                    if (body.contentLength() > PictureSource.MAX_BYTES) throw UserError("图片超过 10 MB")
                    val stream = body.byteStream()
                    return (quota?.metered(stream) ?: stream).bounded(PictureSource.MAX_BYTES)
                }
            }
        }
        throw UserError("图片重定向过多")
    }
}
