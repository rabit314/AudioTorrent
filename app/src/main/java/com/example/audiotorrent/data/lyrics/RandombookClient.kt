package com.example.audiotorrent.data.lyrics

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

class RandombookClient(
  private val cookies: (String) -> String? = CatalogHttpHelpers.androidCookieReader(),
  private val saveCookies: (String, List<String>) -> Unit = CatalogHttpHelpers.androidCookieWriter(),
) : BookCatalog, VerifiedHostAware {
  @Volatile private var preferredBase: String = BASE

  private val client by lazy {
    CatalogHttpHelpers.sharedClient(
      cookies = cookies,
      saveCookies = saveCookies,
      connectTimeoutSec = 8L,
      readTimeoutSec = 15L,
    )
  }

  override fun noteVerifiedUrl(url: String) {
    val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return
    if (isAllowedHost(parsed.host)) {
      preferredBase = "${parsed.scheme}://${parsed.host}"
    }
  }

  override fun search(query: String): List<BookEdition> {
    require(query.isNotBlank()) { "Enter a book title." }
    val candidates = (listOf(preferredBase) + MIRRORS).distinct()
    var firstAccess: SiteAccessRequired? = null
    var lastError: Exception? = null
    for (base in candidates) {
      val searchUrl = buildSearchUrl(base, query)
      try {
        val (json, origin) = fetchSearchJson(searchUrl, base, query)
        preferredBase = origin
        return BookSearch.rank(parseSearchJson(json, origin), query)
      } catch (access: SiteAccessRequired) {
        if (firstAccess == null) firstAccess = access
      } catch (error: Exception) {
        if (error is java.util.concurrent.CancellationException) throw error
        lastError = error
      }
    }
    firstAccess?.let { throw it }
    throw lastError ?: IOException("Randombook is unavailable. Retry or try another source.")
  }

  override fun download(edition: BookEdition, renderedHtml: String?): Triple<ByteArray, String, String> {
    CatalogDownloadBridge.parse(renderedHtml)?.let { capture ->
      return CatalogHttpHelpers.downloadBinaryFile(
        client = client,
        url = capture.url,
        edition = edition,
        referer = capture.referer ?: edition.url,
        userAgent = capture.userAgent ?: CatalogHttpHelpers.DEFAULT_USER_AGENT,
        siteName = "Randombook",
        accessFallbackUrl = edition.url,
      )
    }

    val bookId = edition.providerId.trim().takeIf { ID_REGEX.matches(it) }
      ?: extractBookId(edition.url)
      ?: extractBookId(edition.downloadUrl)
    if (bookId == null) {
      val direct = edition.downloadUrl ?: edition.url
      return CatalogHttpHelpers.downloadBinaryFile(
        client = client,
        url = direct,
        edition = edition,
        referer = edition.url,
        siteName = "Randombook",
        accessFallbackUrl = edition.url,
      )
    }

    val origins = buildMirrorOrigins(edition.url)
    var firstAccess: SiteAccessRequired? = null
    var lastError: Exception? = null
    for (origin in origins) {
      val fileUrl = "$origin/api/file/$bookId"
      val downloadPageUrl = "$origin/download/$bookId"
      try {
        val outcome = CatalogHttpHelpers.downloadBinaryFile(
          client = client,
          url = fileUrl,
          edition = edition,
          referer = downloadPageUrl,
          siteName = "Randombook",
          accessFallbackUrl = downloadPageUrl,
        )
        preferredBase = origin
        return outcome
      } catch (status: DownloadHttpStatusException) {
        val finalHost = runCatching { status.finalUrl.toHttpUrl().host.lowercase(Locale.ROOT) }.getOrNull()
        if (status.statusCode == 404 && (finalHost == "libgen.download" || finalHost?.endsWith(".libgen.download") == true)) {
          throw IOException("This Randombook file is no longer available (HTTP 404). Try another edition or source.", status)
        }
        lastError = status
      } catch (access: SiteAccessRequired) {
        if (firstAccess == null) firstAccess = access
      } catch (error: Exception) {
        if (error is java.util.concurrent.CancellationException) throw error
        lastError = error
      }
    }
    firstAccess?.let { throw it }
    throw lastError ?: IOException("Randombook download failed. Try another edition or source.")
  }

  private fun buildMirrorOrigins(editionUrl: String): List<String> {
    val parsedOrigin = runCatching {
      val http = editionUrl.toHttpUrl()
      "${http.scheme}://${http.host}".takeIf { isAllowedHost(http.host) }
    }.getOrNull()
    return (listOfNotNull(preferredBase, parsedOrigin) + MIRRORS).distinct()
  }

  private fun fetchSearchJson(url: String, base: String, query: String): Pair<String, String> {
    CatalogHttpHelpers.validateHttpsUrl(url)
    val request = Request.Builder()
      .url(url)
      .header("User-Agent", CatalogHttpHelpers.DEFAULT_USER_AGENT)
      .header("Accept", "application/json, text/plain, */*")
      .header("Accept-Language", "en-US,en;q=0.9")
      .header("Referer", "${base.trimEnd('/')}/search")
      .build()
    client.newCall(request).execute().use { response ->
      val body = response.body ?: throw IOException("Randombook returned an empty response.")
      val text = body.byteStream().use { CatalogHttpHelpers.readOrEmpty(it, 4 * 1024 * 1024) }.toString(Charsets.UTF_8)
      val finalHttp = response.request.url
      val origin = if (isAllowedHost(finalHttp.host)) "${finalHttp.scheme}://${finalHttp.host}" else base.trimEnd('/')
      val contentType = response.header("Content-Type").orEmpty()
      val looksHtml = contentType.contains("html", ignoreCase = true) || text.trimStart().startsWith("<")
      if (looksHtml && !CatalogHttpHelpers.isBareServerRejection(response.code, text) &&
        CatalogHttpHelpers.isChallengeHtml(response.code, text)
      ) {
        throw SiteAccessRequired(
          buildWebSearchUrl(origin, query),
          "Randombook needs a browser check in the in-app browser.",
        )
      }
      if (!response.isSuccessful) {
        throw IOException("Randombook is unavailable (${response.code}).")
      }
      return text to origin
    }
  }

  companion object {
    const val BASE = "https://randombook.org"
    val MIRRORS = listOf(
      "https://randombook.org",
      "https://libgen.pw",
      "https://libgen.xyz",
    )
    private val ALLOWED_HOSTS = setOf("randombook.org", "libgen.pw", "libgen.xyz")
    private val ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val PATH_ID_REGEX = Regex("/(?:book|download|api/file)/([A-Za-z0-9_-]+)")
    private val LANGUAGE_NAMES = mapOf(
      "eng" to "English",
      "en" to "English",
      "fre" to "French",
      "fra" to "French",
      "fr" to "French",
      "ger" to "German",
      "deu" to "German",
      "de" to "German",
      "spa" to "Spanish",
      "es" to "Spanish",
      "rus" to "Russian",
      "ru" to "Russian",
      "ita" to "Italian",
      "it" to "Italian",
      "por" to "Portuguese",
      "pt" to "Portuguese",
      "jpn" to "Japanese",
      "ja" to "Japanese",
      "chi" to "Chinese",
      "zho" to "Chinese",
      "zh" to "Chinese",
      "ara" to "Arabic",
      "hin" to "Hindi",
      "ben" to "Bengali",
      "pol" to "Polish",
      "dut" to "Dutch",
      "nld" to "Dutch",
      "swe" to "Swedish",
      "kor" to "Korean",
      "tur" to "Turkish",
      "ukr" to "Ukrainian",
    )

    fun isAllowedHost(host: String): Boolean = CatalogHttpHelpers.hostMatches(host, ALLOWED_HOSTS)

    fun buildSearchUrl(base: String, query: String): String {
      val encoded = URLEncoder.encode(query.trim(), "UTF-8")
      return "${base.trimEnd('/')}/api/search/by-params?query=$encoded&collection=all&from=0"
    }

    fun buildWebSearchUrl(base: String, query: String): String {
      val encoded = URLEncoder.encode(query.trim(), "UTF-8")
      return "${base.trimEnd('/')}/search?query=$encoded&collection=libgen"
    }

    fun extractBookId(rawUrl: String?): String? {
      if (rawUrl.isNullOrBlank()) return null
      val parsed = runCatching { rawUrl.toHttpUrl() }.getOrNull()
      val queryId = parsed?.queryParameter("id")?.trim()?.takeIf { ID_REGEX.matches(it) }
      if (queryId != null) return queryId
      val path = parsed?.encodedPath ?: rawUrl
      return PATH_ID_REGEX.find(path)?.groupValues?.get(1)?.takeIf { ID_REGEX.matches(it) }
    }

    internal fun normalizeLanguage(raw: String): String {
      val clean = raw.trim()
      if (clean.isEmpty()) return ""
      return LANGUAGE_NAMES[clean.lowercase(Locale.ROOT)] ?: clean
    }

    fun parseSearchJson(json: String, baseUrl: String = BASE): List<BookEdition> {
      val root = parseJsonValue(json) as? Map<*, *>
        ?: throw IOException("Randombook returned an invalid search response.")
      if (root["isError"] == true) {
        val detail = root["result"]?.toString()?.takeIf { it.isNotBlank() } ?: "search error"
        throw IOException("Randombook search failed ($detail).")
      }
      val resultObj = root["result"] as? Map<*, *> ?: return emptyList()
      val books = resultObj["books"] as? List<*> ?: return emptyList()
      val baseHttp = runCatching { baseUrl.toHttpUrl() }.getOrNull()
      val origin = if (baseHttp != null) "${baseHttp.scheme}://${baseHttp.host}" else BASE

      val editions = LinkedHashMap<String, BookEdition>()
      var skippedFormat = 0
      var skippedSize = 0
      for (entry in books) {
        val obj = entry as? Map<*, *> ?: continue
        val id = when (val rawId = obj["id"]) {
          is String -> rawId.trim()
          is Number -> rawId.toLong().toString()
          else -> ""
        }
        if (id.isEmpty() || !ID_REGEX.matches(id)) continue

        val title = (obj["title"] as? String)?.trim().orEmpty()
        if (title.isBlank()) continue

        val extRaw = (obj["fileExtension"] as? String)?.trim().orEmpty()
        val format = BookImport.normalizeSupportedFormat(extRaw) ?: run {
          skippedFormat++
          continue
        }

        val sizeBytes = when (val rawSize = obj["fileSize"]) {
          is Number -> rawSize.toLong()
          is String -> rawSize.trim().toLongOrNull() ?: BookImport.parseSizeBytes(rawSize)
          else -> null
        }?.takeIf { it > 0L }
        if (sizeBytes != null && sizeBytes > BookImport.MAX_BYTES) {
          skippedSize++
          continue
        }

        val author = when (val rawAuthor = obj["author"]) {
          is List<*> -> rawAuthor
            .mapNotNull { (it as? String)?.trim()?.trimEnd(',')?.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(", ")
          is String -> rawAuthor.trim().trimEnd(',').trim()
          else -> ""
        }

        val language = normalizeLanguage((obj["language"] as? String).orEmpty())
        val description = (obj["description"] as? String).orEmpty()
        val isbn = IsbnValidator.extractFirstValidIsbn(description)

        editions.putIfAbsent(
          id,
          BookEdition(
            title = title,
            author = author,
            language = language,
            format = format,
            isbn = isbn,
            url = "$origin/book/$id",
            downloadUrl = "$origin/api/file/$id",
            coverUrl = null,
            provider = TextProvider.RANDOMBOOK,
            providerId = id,
            sizeBytes = sizeBytes,
          ),
        )
      }
      if (skippedFormat > 0 || skippedSize > 0) {
        runCatching {
          android.util.Log.d(
            "RandombookClient",
            "parseSearchJson: raw=${books.size}, kept=${editions.size}, skippedFormat=$skippedFormat, skippedSize=$skippedSize",
          )
        }
      }
      return editions.values.toList()
    }

    /**
     * Zero-dependency pure-Kotlin JSON parser so unit tests run identically on JVM and Android
     * without relying on Android's stubbed `org.json` classes.
     */
    internal fun parseJsonValue(input: String): Any? {
      var i = 0
      val len = input.length

      fun skipWs() {
        while (i < len && input[i].isWhitespace()) i++
      }

      fun readString(): String {
        if (i >= len || input[i] != '"') throw IOException("Expected JSON string.")
        i++
        val sb = StringBuilder()
        while (i < len) {
          val ch = input[i++]
          if (ch == '"') return sb.toString()
          if (ch == '\\') {
            if (i >= len) throw IOException("Unterminated escape in JSON string.")
            when (val esc = input[i++]) {
              '"' -> sb.append('"')
              '\\' -> sb.append('\\')
              '/' -> sb.append('/')
              'b' -> sb.append('\b')
              'f' -> sb.append('\u000C')
              'n' -> sb.append('\n')
              'r' -> sb.append('\r')
              't' -> sb.append('\t')
              'u' -> {
                if (i + 4 > len) throw IOException("Truncated unicode escape in JSON string.")
                val hex = input.substring(i, i + 4)
                val code = hex.toIntOrNull(16) ?: throw IOException("Invalid unicode escape: \\u$hex")
                sb.append(code.toChar())
                i += 4
              }
              else -> sb.append(esc)
            }
          } else {
            sb.append(ch)
          }
        }
        throw IOException("Unterminated JSON string.")
      }

      fun readNumber(): Number {
        val start = i
        if (i < len && input[i] == '-') i++
        while (i < len && input[i] in '0'..'9') i++
        var isFloat = false
        if (i < len && input[i] == '.') {
          isFloat = true
          i++
          while (i < len && input[i] in '0'..'9') i++
        }
        if (i < len && (input[i] == 'e' || input[i] == 'E')) {
          isFloat = true
          i++
          if (i < len && (input[i] == '+' || input[i] == '-')) i++
          while (i < len && input[i] in '0'..'9') i++
        }
        val raw = input.substring(start, i)
        return if (isFloat) {
          raw.toDoubleOrNull() ?: throw IOException("Invalid JSON number: $raw")
        } else {
          raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: throw IOException("Invalid JSON number: $raw")
        }
      }

      fun readValue(): Any? {
        skipWs()
        if (i >= len) throw IOException("Unexpected end of JSON.")
        return when (input[i]) {
          '{' -> {
            i++
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (i < len && input[i] == '}') {
              i++
              return map
            }
            while (i < len) {
              skipWs()
              val key = readString()
              skipWs()
              if (i >= len || input[i] != ':') throw IOException("Expected ':' in JSON object.")
              i++
              map[key] = readValue()
              skipWs()
              if (i < len && input[i] == ',') {
                i++
                continue
              }
              if (i < len && input[i] == '}') {
                i++
                return map
              }
              throw IOException("Expected ',' or '}' in JSON object.")
            }
            throw IOException("Unterminated JSON object.")
          }
          '[' -> {
            i++
            val list = ArrayList<Any?>()
            skipWs()
            if (i < len && input[i] == ']') {
              i++
              return list
            }
            while (i < len) {
              list.add(readValue())
              skipWs()
              if (i < len && input[i] == ',') {
                i++
                continue
              }
              if (i < len && input[i] == ']') {
                i++
                return list
              }
              throw IOException("Expected ',' or ']' in JSON array.")
            }
            throw IOException("Unterminated JSON array.")
          }
          '"' -> readString()
          't' -> if (input.startsWith("true", i)) { i += 4; true } else throw IOException("Invalid JSON token.")
          'f' -> if (input.startsWith("false", i)) { i += 5; false } else throw IOException("Invalid JSON token.")
          'n' -> if (input.startsWith("null", i)) { i += 4; null } else throw IOException("Invalid JSON token.")
          '-', in '0'..'9' -> readNumber()
          else -> throw IOException("Unexpected JSON character '${input[i]}' at index $i.")
        }
      }

      val parsed = readValue()
      skipWs()
      return parsed
    }
  }
}
