package com.example.audiotorrent.data.catalog

import com.example.audiotorrent.data.CatalogBook
import com.example.audiotorrent.data.CatalogChapter
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.audiobookbay.AudioBookDetail
import com.example.audiotorrent.data.audiobookbay.AudioBookItem
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.audiobookbay.DirectAudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * General direct-HTTP audiobook catalog client for HDAudiobooks (https://hdaudiobooks.com).
 *
 * Parses WordPress listings (`/` and `/?s=...`) and extracts embedded chapter audio playlists
 * (`perfect-audio-player` `data-playlist` JSON, with `<audio>` and `wp-playlist` fallbacks).
 */
class HdAudiobooksClient(
  private val baseUrl: String = BASE_URL,
  private val client: OkHttpClient = defaultClient(),
) {

  suspend fun page(query: String, page: Int = 1): AudioCatalogPage = withContext(Dispatchers.IO) {
    val cleanQuery = query.trim()
    val url = buildPageUrl(baseUrl, cleanQuery, page)
    val html = fetchHtml(url)
    parseListHtml(html, baseUrl)
  }

  suspend fun detail(item: AudioBookItem): AudioBookDetail = withContext(Dispatchers.IO) {
    require(item.source == AudioBookSource.HDAUDIOBOOKS) { "Unsupported source for HDAudiobooks client." }
    validatePageUrl(item.detailUrl, baseUrl)
    val html = fetchHtml(item.detailUrl)
    parseDetailHtml(html, item)
  }

  private suspend fun fetchHtml(url: String): String {
    val request = Request.Builder()
      .url(url)
      .header("User-Agent", USER_AGENT)
      .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
      .header("Accept-Language", "en-US,en;q=0.9")
      .build()
    val call = client.newCall(request)
    return suspendCancellableCoroutine { cont ->
      cont.invokeOnCancellation { call.cancel() }
      call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
          if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
          response.use { res ->
            if (!res.isSuccessful) {
              if (cont.isActive) {
                cont.resumeWithException(IOException("HDAudiobooks returned HTTP ${res.code}"))
              }
              return
            }
            val body = res.body
            if (body == null) {
              if (cont.isActive) cont.resumeWithException(IOException("HDAudiobooks returned an empty page."))
              return
            }
            val bytes = try {
              readBounded(body.byteStream(), MAX_HTML_BYTES)
            } catch (e: IOException) {
              if (cont.isActive) cont.resumeWithException(e)
              return
            }
            if (cont.isActive) cont.resume(bytes.toString(Charsets.UTF_8))
          }
        }
      })
    }
  }

  companion object {
    const val BASE_URL = "https://hdaudiobooks.com"
    const val USER_AGENT =
      "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    private const val MAX_HTML_BYTES = 4 * 1024 * 1024
    private val AUDIO_EXT_REGEX = Regex("\\.(?:mp3|m4a|m4b|ogg|oga|opus|aac|wav|flac)(?:\\?|$)", RegexOption.IGNORE_CASE)
    private val SPLIT_DASH_REGEX = Regex("\\s+[\\u2013\\u2014-]\\s+")
    private val AUDIOBOOK_SUFFIX_REGEX = Regex("(?i)\\s+(?:free\\s+)?(?:online\\s+)?audiobook\\s*$")
    private val AUDIOBOOK_PREFIX_REGEX = Regex("(?i)^(?:free\\s+)?(?:online\\s+)?audiobook\\s*[:\\-–—]?\\s*")
    private val SERIES_PARENS_REGEX = Regex("\\s*\\([^)]{2,80}\\)\\s*$")
    private val PCT_ENCODED_REGEX = Regex("%[0-9A-Fa-f]{2}")

    fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(20, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()

    fun buildPageUrl(baseUrl: String, query: String, page: Int): String {
      val cleanBase = baseUrl.trimEnd('/')
      val safePage = page.coerceAtLeast(1)
      val cleanQuery = query.trim().trim('"', '\u201C', '\u201D').trim()
      return if (cleanQuery.isBlank()) {
        if (safePage <= 1) "$cleanBase/" else "$cleanBase/page/$safePage/"
      } else {
        val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
        if (safePage <= 1) "$cleanBase/?s=$encoded" else "$cleanBase/page/$safePage/?s=$encoded"
      }
    }

    fun parseListHtml(html: String, baseUrl: String = BASE_URL): AudioCatalogPage {
      val doc = Jsoup.parse(html, baseUrl)
      val main = doc.selectFirst("main#content") ?: doc.body()
      val postElements = main.select("article.post, article.type-post, div.post.anons, div.post.serp")
      val seenUrls = HashSet<String>()
      val books = ArrayList<AudioBookItem>()

      for (post in postElements) {
        val link = post.selectFirst("h2 a[href], h1 a[href], h3 a[href]") ?: continue
        val rawTitle = link.text().replace(Regex("\\s+"), " ").trim()
        if (rawTitle.isBlank()) continue
        val detailUrl = link.absUrl("href").trim().ifBlank { link.attr("href").trim() }
        if (detailUrl.isBlank() || !seenUrls.add(detailUrl)) continue
        if (runCatching { validatePageUrl(detailUrl, baseUrl) }.isFailure) continue

        val img = post.selectFirst("a.anons-thumbnail img, img.wp-post-image, img.thumbnail, figure img")
        val rawCover = img?.let { el ->
          sequenceOf(el.attr("data-src"), el.attr("data-lazy-src"), el.absUrl("src"), el.attr("src"))
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("data:") }
        }
        val coverUrl = rawCover?.let { normalizeHttpsUrl(it, baseUrl) }
        val (cleanTitle, author) = splitTitleAndAuthor(rawTitle)

        val slug = detailUrl.trimEnd('/').substringAfterLast('/').ifBlank { sha1Hex(detailUrl) }
        books.add(
          AudioBookItem(
            title = cleanTitle.ifBlank { rawTitle },
            author = author,
            detailUrl = detailUrl,
            coverUrl = coverUrl,
            category = "Audiobook",
            language = "English",
            format = "MP3 Stream",
            source = AudioBookSource.HDAUDIOBOOKS,
            providerId = slug,
            searchText = rawTitle,
          )
        )
      }

      val hasMore = doc.selectFirst(
        "nav.pagination a.next, a.next.page-numbers, a[rel=next], .nav-previous a[href*=/page/]"
      ) != null
      return AudioCatalogPage(books = books, hasMore = hasMore)
    }

    fun parseDetailHtml(html: String, item: AudioBookItem): AudioBookDetail {
      val doc = Jsoup.parse(html, item.detailUrl)
      val canonicalUrl = doc.selectFirst("link[rel=canonical]")?.absUrl("href")
        ?.takeIf { runCatching { validatePageUrl(it, item.detailUrl) }.isSuccess }
        ?: item.detailUrl

      val headline = doc.selectFirst("article h1, main h1")?.text()?.replace(Regex("\\s+"), " ")?.trim()
      val (parsedTitle, parsedAuthor) = splitTitleAndAuthor(headline ?: item.title)
      val title = parsedTitle.ifBlank { item.title }
      val author = parsedAuthor.ifBlank { item.author }

      val tracks = extractTracks(doc, canonicalUrl)
      require(tracks.isNotEmpty()) { "No playable audio tracks were found on this HDAudiobooks page." }

      val papCover = doc.selectFirst("div.pap-player-container[data-cover]")?.attr("data-cover")?.trim()
      val imgCover = doc.selectFirst("div.entry img.frontImage, div.entry figure img, article img.wp-post-image")
        ?.let { el ->
          sequenceOf(el.attr("data-src"), el.attr("data-lazy-src"), el.absUrl("src"), el.attr("src"))
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("data:") }
        }
      val coverUrl = sequenceOf(papCover, imgCover, item.coverUrl)
        .filterNotNull()
        .mapNotNull { normalizeHttpsUrl(it, canonicalUrl) }
        .firstOrNull()

      val description = doc.select("div.entry p")
        .map { it.text().replace(Regex("\\s+"), " ").trim() }
        .filter { text ->
          text.isNotBlank() &&
            !text.contains("Download Your Free Audiobook Now", ignoreCase = true) &&
            !text.equals(headline.orEmpty(), ignoreCase = true)
        }
        .joinToString("\n\n")
        .ifBlank { "${tracks.size} direct audio chapters ready to stream from HDAudiobooks." }

      val bookId = bookIdForUrl(canonicalUrl)
      val catalogBook = CatalogBook(
        providerId = item.providerId.ifBlank { bookId },
        title = title,
        author = author,
        chapters = tracks.map { track ->
          CatalogChapter(
            path = track.url,
            title = track.title,
            fileIndex = track.index,
          )
        },
        language = item.language.ifBlank { "English" },
      )

      return AudioBookDetail(
        title = title,
        infoHash = bookId,
        magnetUri = "",
        coverUrl = coverUrl,
        description = description,
        trackers = emptyList(),
        source = AudioBookSource.HDAUDIOBOOKS,
        torrentUrl = canonicalUrl,
        catalogBook = catalogBook,
        directTracks = tracks,
      )
    }

    internal fun extractTracks(doc: org.jsoup.nodes.Document, pageUrl: String): List<DirectAudioTrack> {
      val rawEntries = ArrayList<Pair<String, String>>()

      // 1. Primary: perfect-audio-player JSON playlist (`data-playlist='[...]'`).
      for (container in doc.select("div.pap-player-container[data-playlist], [data-playlist]")) {
        val rawJson = container.attr("data-playlist").trim()
        if (!rawJson.startsWith("[")) continue
        rawEntries.addAll(parseJsonTrackObjects(rawJson))
      }

      // 2. Fallback: WordPress wp-playlist JSON (`<script type="application/json" class="wp-playlist-script">`).
      if (rawEntries.isEmpty()) {
        for (script in doc.select("script.wp-playlist-script")) {
          rawEntries.addAll(parseJsonTrackObjects(script.data().trim()))
        }
      }

      // 3. Fallback: standard HTML5 <audio> / <source> elements.
      if (rawEntries.isEmpty()) {
        for (el in doc.select("audio source[src], audio[src]")) {
          val src = el.absUrl("src").ifBlank { el.attr("src") }.trim()
          if (src.isBlank()) continue
          rawEntries.add(src to "")
        }
      }

      val seen = HashSet<String>()
      val result = ArrayList<DirectAudioTrack>()
      for ((rawSrc, rawTitle) in rawEntries) {
        val normalizedUrl = normalizeMediaUrl(rawSrc, pageUrl) ?: continue
        if (!seen.add(normalizedUrl)) continue
        val index = result.size
        val displayTitle = formatTrackTitle(rawTitle, normalizedUrl, index)
        result.add(DirectAudioTrack(index = index, title = displayTitle, url = normalizedUrl))
      }
      return result
    }

    /**
     * Pure-Kotlin JSON extractor for playlist track objects (`{"src":"...","title":"..."}`).
     * Works identically on Android runtime and pure JVM unit tests without `org.json` stubs.
     */
    internal fun parseJsonTrackObjects(json: String): List<Pair<String, String>> {
      val tracks = ArrayList<Pair<String, String>>()
      var i = 0
      val len = json.length

      fun skipWs() {
        while (i < len && json[i].isWhitespace()) i++
      }

      fun readString(): String? {
        skipWs()
        if (i >= len || json[i] != '"') return null
        i++ // opening quote
        val sb = StringBuilder()
        while (i < len) {
          val ch = json[i++]
          if (ch == '"') return sb.toString()
          if (ch == '\\' && i < len) {
            when (val esc = json[i++]) {
              '"' -> sb.append('"')
              '\\' -> sb.append('\\')
              '/' -> sb.append('/')
              'b' -> sb.append('\b')
              'f' -> sb.append('\u000C')
              'n' -> sb.append('\n')
              'r' -> sb.append('\r')
              't' -> sb.append('\t')
              'u' -> if (i + 4 <= len) {
                val hex = json.substring(i, i + 4)
                hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                i += 4
              }
              else -> sb.append(esc)
            }
          } else {
            sb.append(ch)
          }
        }
        return null
      }

      fun skipValue() {
        skipWs()
        if (i >= len) return
        when (json[i]) {
          '"' -> readString()
          '{' -> {
            var depth = 0
            while (i < len) {
              when (json[i]) {
                '"' -> readString()
                '{' -> { depth++; i++ }
                '}' -> { depth--; i++; if (depth == 0) return }
                else -> i++
              }
            }
          }
          '[' -> {
            var depth = 0
            while (i < len) {
              when (json[i]) {
                '"' -> readString()
                '[' -> { depth++; i++ }
                ']' -> { depth--; i++; if (depth == 0) return }
                else -> i++
              }
            }
          }
          else -> {
            while (i < len && json[i] !in charArrayOf(',', '}', ']', '\n', '\r')) i++
          }
        }
      }

      fun parseObject() {
        if (i >= len || json[i] != '{') return
        i++ // '{'
        var src = ""
        var title = ""
        while (i < len) {
          skipWs()
          if (i >= len) break
          if (json[i] == '}') {
            i++
            break
          }
          val key = readString()
          if (key == null) {
            i++
            continue
          }
          skipWs()
          if (i < len && json[i] == ':') i++
          skipWs()
          if (key == "tracks" && i < len && json[i] == '[') {
            i++
            while (i < len) {
              skipWs()
              if (i >= len || json[i] == ']') {
                if (i < len) i++
                break
              }
              if (json[i] == '{') parseObject() else skipValue()
              skipWs()
              if (i < len && json[i] == ',') i++
            }
          } else if ((key == "src" || key == "title") && i < len && json[i] == '"') {
            val value = readString().orEmpty().trim()
            if (key == "src") src = value else title = value
          } else {
            skipValue()
          }
          skipWs()
          if (i < len && json[i] == ',') i++
        }
        if (src.isNotBlank()) tracks.add(src to title)
      }

      skipWs()
      if (i < len && json[i] == '[') {
        i++
        while (i < len) {
          skipWs()
          if (i >= len || json[i] == ']') break
          if (json[i] == '{') parseObject() else skipValue()
          skipWs()
          if (i < len && json[i] == ',') i++
        }
      } else if (i < len && json[i] == '{') {
        parseObject()
      }
      return tracks
    }

    internal fun formatTrackTitle(rawTitle: String, url: String, index: Int): String {
      val cleaned = rawTitle.replace('\\', '/').trim()
      if (cleaned.isNotBlank()) {
        val leaf = cleaned.substringAfterLast('/').trim()
        if (leaf.matches(Regex("^\\d{1,4}$"))) {
          return "Part ${leaf.padStart(2, '0')}"
        }
        return leaf.ifBlank { cleaned }
      }
      val fileName = url.substringBefore('?').substringAfterLast('/')
        .substringBeforeLast('.')
        .replace("%20", " ")
        .trim()
      if (fileName.matches(Regex("^\\d{1,4}$"))) {
        return "Part ${fileName.padStart(2, '0')}"
      }
      return fileName.ifBlank { "Part ${(index + 1).toString().padStart(2, '0')}" }
    }

    fun splitTitleAndAuthor(raw: String): Pair<String, String> {
      val normalized = raw.replace(Regex("\\s+"), " ").trim()
      if (normalized.isBlank()) return "" to ""
      val parts = SPLIT_DASH_REGEX.split(normalized, 2)
      if (parts.size == 2) {
        val left = cleanBookTitle(parts[0])
        val right = SERIES_PARENS_REGEX.replace(cleanBookTitle(parts[1]), "").trim()
        return left to right
      }
      return cleanBookTitle(normalized) to ""
    }

    private fun cleanBookTitle(value: String): String {
      var s = value.trim()
      s = AUDIOBOOK_SUFFIX_REGEX.replace(s, "")
      s = AUDIOBOOK_PREFIX_REGEX.replace(s, "")
      return s.trim()
    }

    /**
     * Normalizes media URLs from HDAudiobooks playlists (which frequently contain unencoded spaces
     * like `.../HHD/Fellowship of the Ring/01.mp3`) while rejecting insecure or private targets.
     */
    fun normalizeMediaUrl(raw: String, pageUrl: String = BASE_URL): String? {
      val candidate = normalizeHttpsUrl(raw, pageUrl) ?: return null
      val parsed = candidate.toHttpUrlOrNull() ?: return null
      if (parsed.scheme != "https" && !isLocalTestHost(parsed.host, pageUrl)) return null
      if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
      if (!isAllowedRemoteHost(parsed.host, pageUrl)) return null
      if (!AUDIO_EXT_REGEX.containsMatchIn(parsed.encodedPath)) return null
      return parsed.toString()
    }

    fun normalizeHttpsUrl(raw: String, baseUrl: String): String? {
      val trimmed = raw.trim().replace("\\/", "/")
      if (trimmed.isBlank()) return null
      val resolved = when {
        trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true) -> trimmed
        trimmed.startsWith("//") -> "https:$trimmed"
        trimmed.startsWith("/") -> {
          val base = baseUrl.toHttpUrlOrNull() ?: return null
          "${base.scheme}://${base.host}${if (base.port != 80 && base.port != 443) ":${base.port}" else ""}$trimmed"
        }
        else -> return null
      }
      val encoded = encodeUnsafeUrlChars(resolved)
      val http = encoded.toHttpUrlOrNull() ?: return null
      if (http.username.isNotEmpty() || http.password.isNotEmpty()) return null
      return http.toString()
    }

    private fun encodeUnsafeUrlChars(url: String): String {
      val schemeEnd = url.indexOf("://")
      if (schemeEnd < 0) return url
      val pathStart = url.indexOf('/', schemeEnd + 3)
      if (pathStart < 0) return url
      val prefix = url.substring(0, pathStart)
      val queryStart = url.indexOf('?', pathStart)
      val rawPath = if (queryStart >= 0) url.substring(pathStart, queryStart) else url.substring(pathStart)
      val suffix = if (queryStart >= 0) url.substring(queryStart) else ""

      val sb = StringBuilder(url.length + 16).append(prefix)
      var i = 0
      while (i < rawPath.length) {
        val ch = rawPath[i]
        if (ch == '%' && i + 2 < rawPath.length && PCT_ENCODED_REGEX.matches(rawPath.substring(i, i + 3))) {
          sb.append(rawPath, i, i + 3)
          i += 3
        } else if (ch == '/' || ch == '-' || ch == '_' || ch == '.' || ch == '~' || ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9') {
          sb.append(ch)
          i++
        } else {
          val bytes = ch.toString().toByteArray(Charsets.UTF_8)
          for (b in bytes) {
            sb.append('%')
            sb.append(String.format(Locale.ROOT, "%02X", b.toInt() and 0xFF))
          }
          i++
        }
      }
      return sb.append(suffix).toString()
    }

    fun validatePageUrl(url: String, configuredBase: String = BASE_URL) {
      val parsed = url.toHttpUrlOrNull() ?: throw IOException("Invalid HDAudiobooks URL.")
      val base = configuredBase.toHttpUrlOrNull()
      val allowedHost = base?.host?.lowercase(Locale.ROOT) ?: "hdaudiobooks.com"
      val host = parsed.host.lowercase(Locale.ROOT)
      require(parsed.username.isEmpty() && parsed.password.isEmpty()) { "Credentials in URL are not allowed." }
      val matchesBase = host == allowedHost || host.endsWith(".$allowedHost")
      require(matchesBase) { "Unexpected host for HDAudiobooks page: $host" }
      if (!isLocalTestHost(host, configuredBase)) {
        require(parsed.scheme == "https") { "HDAudiobooks requires HTTPS." }
      }
    }

    private fun isLocalTestHost(host: String, baseUrl: String): Boolean {
      val baseHost = baseUrl.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return false
      val h = host.lowercase(Locale.ROOT)
      return h == baseHost && (h == "localhost" || h == "127.0.0.1" || h == "::1")
    }

    private fun isAllowedRemoteHost(host: String, baseUrl: String): Boolean {
      if (isLocalTestHost(host, baseUrl)) return true
      val h = host.lowercase(Locale.ROOT)
      if (h == "localhost" || h.endsWith(".local") || h.endsWith(".internal")) return false
      // Block literal IP addresses in private/loopback/link-local ranges without forcing DNS during parse.
      val isIpLiteral = h.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) || ':' in h
      if (isIpLiteral) {
        val addr = runCatching { InetAddress.getByName(h) }.getOrNull() ?: return false
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress || addr.isMulticastAddress) {
          return false
        }
      }
      return h.contains('.')
    }

    fun bookIdForUrl(url: String): String {
      val canonical = runCatching {
        val u = URI(url.trim())
        "${u.scheme?.lowercase(Locale.ROOT)}://${u.host?.lowercase(Locale.ROOT)}${u.path.orEmpty().trimEnd('/')}"
      }.getOrDefault(url.trim().trimEnd('/'))
      return TorrentUi.DIRECT_HTTP_PREFIX + sha1Hex(canonical)
    }

    private fun sha1Hex(input: String): String =
      MessageDigest.getInstance("SHA-1")
        .digest(input.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun readBounded(stream: java.io.InputStream, limit: Int): ByteArray {
      val out = java.io.ByteArrayOutputStream()
      val buf = ByteArray(8192)
      var total = 0
      while (true) {
        val n = stream.read(buf)
        if (n < 0) break
        total += n
        if (total > limit) throw IOException("HDAudiobooks page exceeds size limit.")
        out.write(buf, 0, n)
      }
      return out.toByteArray()
    }
  }
}
