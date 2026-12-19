package io.soundfi

import android.net.Uri
import android.text.TextUtils
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.net.URLEncoder

internal object Website {
    const val DEMO = "https://httpbingo.org/uuid"
    const val PHONECEL = "https://phone.imnowhereinthe.space/"
    const val ERROR = 0
    const val DEMO_DATA = 1
    const val HTML = 2
    const val TEXT = 3
    const val HELLO = 4
    const val SEARCH_RESULTS = 5
    const val PHONECEL_TEXT = 6
    private const val SEARCH_LIMIT = 32 * 1024
    private const val SOURCE_LIMIT = 128 * 1024
    private const val PAGE_BUDGET = Wire.PART_BYTES * 8

    data class Result(val status: Int, val internetBytes: Int, val response: ByteArray)

    fun parseAddress(input: String): HttpUrl? {
        if (input.isEmpty() || input.any(Char::isWhitespace)) return null
        val candidate = if (input.contains("://")) input else "https://$input"
        val url = candidate.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (!input.contains("://") && !url.host.contains('.') && !url.host.contains(':')) return null
        return url.newBuilder().fragment(null).build()
    }

    fun searchQuery(input: String): String {
        val address = Uri.parse(input)
        if (address.scheme?.lowercase() !in listOf("http", "https")) return input
        val searchPath = address.path.orEmpty().trimEnd('/').endsWith("/search")
        val duckDuckGoHome = (address.host == "duckduckgo.com" || address.host == "www.duckduckgo.com") &&
            address.path.orEmpty().trimEnd('/').isEmpty()
        if (!searchPath && !duckDuckGoHome) return input
        return (address.getQueryParameter("q") ?: address.getQueryParameter("p"))
            ?.trim()?.takeIf { it.isNotEmpty() } ?: input
    }

    fun fetch(address: String): Result {
        val url = parseAddress(address) ?: return Result(0, 0, error("Enter a public HTTP or HTTPS address."))
        val accept = if (url.toString() == DEMO) "application/json" else "text/html,application/xhtml+xml,text/plain"
        return download(url, SOURCE_LIMIT, accept) { bytes, truncated, response ->
            if (url.toString() == DEMO) {
                val id = JSONObject(bytes.toString(Charsets.UTF_8)).getString("uuid")
                val date = response.header("Date").orEmpty().take(40)
                return@download Wire.packagePage(DEMO_DATA, "$date\n$id".toByteArray())
            }
            val media = response.body?.contentType()
            val charset = media?.charset()
            val plain = when (media?.let { "${it.type}/${it.subtype}" }) {
                "text/html", "application/xhtml+xml", null ->
                    visibleText(bytes, charset?.name(), response.request.url.toString())
                "text/plain" -> bytes.toString(charset ?: Charsets.UTF_8)
                else -> throw IllegalArgumentException("This address returned a file instead of an HTML or text page.")
            }
            check(plain.isNotBlank()) { "This page has no readable text." }
            packText(if (url.toString() == PHONECEL) PHONECEL_TEXT else TEXT, plain, truncated)
        }
    }

    fun search(query: String): Result {
        if (query.isBlank() || query.toByteArray().size > Wire.MAX_QUERY) {
            return Result(0, 0, error("Enter a search query of up to ${Wire.MAX_QUERY} bytes."))
        }
        val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        val address = "https://www.bing.com/search?q=$encoded&format=rss&setlang=en-US&cc=US"
        return download(checkNotNull(address.toHttpUrlOrNull()), SEARCH_LIMIT, "application/rss+xml,application/xml") { body, truncated, _ ->
            check(!truncated) { "Search results exceeded the download limit." }
            val feed = Jsoup.parse(body.toString(Charsets.UTF_8), "", Parser.xmlParser())
            val channel = checkNotNull(feed.selectFirst("rss > channel")) { "Search provider returned an unsupported response." }
            val results = channel.select("item").asSequence().mapNotNull { item ->
                val title = item.selectFirst("title")?.text()?.take(65).orEmpty()
                val link = item.selectFirst("link")?.text().orEmpty()
                val host = link.toHttpUrlOrNull()?.host?.removePrefix("www.")?.take(38)
                if (title.isEmpty() || host.isNullOrEmpty()) null else "$title\n$host"
            }.distinct().take(2).joinToString("\n\n")
            Wire.packagePage(SEARCH_RESULTS, results.ifEmpty { "No results found." }.toByteArray())
        }
    }

    private fun download(
        address: HttpUrl,
        limit: Int,
        accept: String,
        buildPage: (ByteArray, Boolean, Response) -> ByteArray
    ): Result {
        var status = 0
        var count = 0
        try {
            return PublicWeb.get(address, accept) { response ->
                status = response.code
                if (!response.isSuccessful) {
                    return@get Result(status, 0, error("Website returned HTTP $status."))
                }
                val received = response.peekBody(limit.toLong() + 1).bytes()
                count = received.size
                val truncated = received.size > limit
                val body = if (truncated) received.copyOf(limit) else received
                Result(status, count, buildPage(body, truncated, response))
            }
        } catch (failure: Exception) {
            val detail = failure.message.orEmpty().take(100)
            return Result(status, count, error("Router could not load the page. $detail"))
        }
    }

    private fun visibleText(bytes: ByteArray, charset: String?, base: String): String {
        val document = Jsoup.parse(bytes.inputStream(), charset, base)
        val body = document.body()
        body.select("script, style, template, noscript, [hidden], [aria-hidden=true]").remove()
        val content = body.selectFirst("main, article, [role=main]") ?: body
        val output = StringBuilder()
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                if (node is TextNode) output.append(node.wholeText)
                if (node is Element && node.normalName() == "br") output.append('\n')
            }

            override fun tail(node: Node, depth: Int) {
                if (node is Element && node.tag().isBlock) output.append('\n')
            }
        }, content)
        return output.lines().map { it.trim() }.filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun packText(kind: Int, text: String, sourceTruncated: Boolean): ByteArray {
        val original = text.trim().toByteArray()
        val notice = "\n\n[Page shortened for sound transfer]".toByteArray()
        val complete = Wire.utf8Prefix(original, Wire.MAX_PAGE_TEXT)
        if (!sourceTruncated && complete.size == original.size) {
            val packed = Wire.packagePage(kind, complete)
            if (packed.size <= PAGE_BUDGET) return packed
        }
        var remaining = minOf(original.size, Wire.MAX_PAGE_TEXT - notice.size)
        while (remaining > 0) {
            val packed = Wire.packagePage(kind, Wire.utf8Prefix(original, remaining) + notice)
            if (packed.size <= PAGE_BUDGET) return packed
            remaining -= 128
        }
        return Wire.packagePage(kind, notice)
    }

    fun render(page: Wire.Page): String {
        val content = page.body.toString(Charsets.UTF_8)
        if (page.kind == HTML) return content
        val body = when (page.kind) {
            DEMO_DATA -> {
                val parts = content.split('\n', limit = 2)
                "<h1>Connected through SoundFi</h1>" +
                    "<p>The router fetched this request ID from the internet.</p>" +
                    "<dl><dt>Server time</dt><dd>${escape(parts.first())}</dd>" +
                    "<dt>Request ID</dt><dd>${escape(parts.getOrElse(1) { "" })}</dd></dl>"
            }
            ERROR -> "<h1>Request failed</h1><p>${escape(content)}</p>"
            SEARCH_RESULTS -> "<h1>Web search</h1><pre>${escape(content)}</pre>"
            PHONECEL_TEXT -> {
                val lines = content.lines()
                "<h1>${escape(lines.first())}</h1>" +
                    lines.drop(1).joinToString("") { "<p>${escape(it)}</p>" }
            }
            else -> "<pre>${escape(content)}</pre>"
        }
        val colors = if (page.kind == PHONECEL_TEXT) {
            "background: #101010; color: white; text-align: center;"
        } else {
            "background: #faf9f4; color: #172726;"
        }
        return """
            <!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>
                body { font: 16px sans-serif; $colors padding: 20px; }
                h1 { font-size: 26px; line-height: 1.1; } dt { font-weight: bold; margin-top: 16px; }
                dd { margin: 4px 0 0; overflow-wrap: anywhere; } pre { white-space: pre-wrap; }
            </style>
            $body
        """.trimIndent()
    }

    private fun error(text: String) = Wire.packagePage(ERROR, text.toByteArray())
    private fun escape(text: String) = TextUtils.htmlEncode(text)
}
