package com.example.audiotorrent.data.lyrics

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

class ZLibraryClient(
  private val cookies: (String) -> String? = CatalogHttpHelpers.androidCookieReader(),
  private val saveCookies: (String, List<String>) -> Unit = CatalogHttpHelpers.androidCookieWriter(),
) : BookCatalog {
  @Volatile private var preferredBase: String = BASE

  private val client by lazy {
    CatalogHttpHelpers.sharedClient(
      cookies = cookies,
      saveCookies = saveCookies,
      connectTimeoutSec = 8L,
      readTimeoutSec = 15L,
    )
  }

  override fun search(query: String): List<BookEdition> {
    require(query.isNotBlank()) { "Enter a book title." }
    val encoded = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
    val candidates = (listOf(preferredBase) + MIRRORS).distinct()
    var lastError: Exception? = null
    for (base in candidates) {
      val searchUrl = "$base/s/$encoded"
      try {
        val (html, resolvedUrl) = page(searchUrl, referer = "$base/")
        val resolvedHttp = resolvedUrl.toHttpUrl()
        if (isAllowedHost(resolvedHttp.host)) preferredBase = "${resolvedHttp.scheme}://${resolvedHttp.host}"
        return BookSearch.rank(parseResults(html, resolvedUrl), query)
      } catch (access: SiteAccessRequired) {
        // The live host responded with a browser check or login wall; surface it immediately instead of stalling on mirrors.
        throw access
      } catch (error: Exception) {
        if (error is java.util.concurrent.CancellationException) throw error
        lastError = error
      }
    }
    throw lastError ?: IOException("Z-Library is unavailable. Retry or try LibGen / WeLib.")
  }

  override fun download(edition: BookEdition, renderedHtml: String?): Triple<ByteArray, String, String> {
    CatalogDownloadBridge.parse(renderedHtml)?.let { capture ->
      return CatalogHttpHelpers.downloadBinaryFile(
        client = client,
        url = capture.url,
        edition = edition,
        referer = capture.referer ?: edition.url,
        userAgent = capture.userAgent ?: USER_AGENT,
        siteName = "Z-Library",
        isAccessRequired = ::needsAccess,
        accessFallbackUrl = edition.url,
      )
    }

    val html = if (renderedHtml != null) {
      if (needsAccess(200, renderedHtml)) throw SiteAccessRequired(edition.url)
      renderedHtml
    } else null

    fun extractDownloadUrl(pageHtml: String): String? {
      val doc = Jsoup.parse(pageHtml, edition.url)
      val link = doc.select("a[href]").firstOrNull { element ->
        val href = element.attr("href")
        (href.contains("/dl/", true) || href.contains("/download/", true) || element.hasClass("dlButton") ||
          element.attr("download").let { dl ->
            dl.endsWith(".epub", true) || dl.endsWith(".pdf", true) || dl.endsWith(".txt", true) || dl.endsWith(".fb2", true)
          }) &&
          !element.text().contains("send to", true)
      }
      return link?.absUrl("href")?.takeIf { it.isNotBlank() }
    }

    val url = if (html != null) {
      extractDownloadUrl(html) ?: edition.downloadUrl ?: run {
        if (needsAccess(200, html)) throw SiteAccessRequired(edition.url)
        throw SiteAccessRequired(edition.url, "Open Z-Library in the in-app browser to verify or sign in to download.")
      }
    } else {
      edition.downloadUrl ?: run {
        val pageHtml = page(edition.url).first
        extractDownloadUrl(pageHtml) ?: run {
          if (needsAccess(200, pageHtml)) throw SiteAccessRequired(edition.url)
          throw SiteAccessRequired(edition.url, "Open Z-Library in the in-app browser to verify or sign in to download.")
        }
      }
    }
    return CatalogHttpHelpers.downloadBinaryFile(
      client = client,
      url = url,
      edition = edition,
      referer = edition.url,
      userAgent = USER_AGENT,
      siteName = "Z-Library",
      isAccessRequired = ::needsAccess,
      accessFallbackUrl = edition.url,
    )
  }

  private fun page(url: String, referer: String? = null): Pair<String, String> {
    validateUrl(url)
    client.newCall(CatalogHttpHelpers.browserRequest(url, referer, USER_AGENT)).execute().use { response ->
      val body = response.body ?: throw IOException("Z-Library returned an empty response.")
      val html = body.byteStream().use { CatalogHttpHelpers.readOrEmpty(it, 4 * 1024 * 1024) }.toString(Charsets.UTF_8)
      val finalUrl = response.request.url.toString()
      if (needsAccess(response.code, html)) {
        throw SiteAccessRequired(finalUrl, "Z-Library needs a browser check or sign-in in the in-app browser.")
      }
      check(response.isSuccessful) { "Z-Library is unavailable (${response.code}). Retry or import a local ebook." }
      return html to finalUrl
    }
  }

  companion object {
    const val BASE = "https://z-lib.gd"
    val MIRRORS = listOf(
      "https://z-lib.gd",
      "https://1lib.sk",
      "https://z-lib.sk",
      "https://z-library.im",
      "https://z-library.sk",
    )
    private val ALLOWED_HOSTS = setOf(
      "z-lib.gd",
      "1lib.sk",
      "z-lib.sk",
      "z-library.im",
      "z-library.sk",
      "z-lib.fm",
      "zlib.li",
      "singlelogin.co",
      "singlelogin.re",
    )
    const val USER_AGENT = CatalogHttpHelpers.DEFAULT_USER_AGENT

    fun isAllowedHost(host: String): Boolean = CatalogHttpHelpers.hostMatches(host, ALLOWED_HOSTS)

    fun validateUrl(url: String) {
      CatalogHttpHelpers.validateHttpsUrl(url)
    }

    fun needsAccess(code: Int, html: String): Boolean {
      val doc = Jsoup.parse(html)
      val hasContentCards = doc.selectFirst("z-bookcard, .resItemBox, .bookRow, a[href*=/dl/], a[href*=/download/]") != null
      if (code == 200 && hasContentCards) return false
      if (CatalogHttpHelpers.isChallengeHtml(code, html)) return true
      val bodyText = doc.body().text().lowercase(Locale.ROOT)
      val hasVisiblePassword = CatalogHttpHelpers.hasVisiblePasswordInput(doc)
      val hasExplicitNoResults = bodyText.contains("nothing found") ||
        bodyText.contains("no books found") ||
        bodyText.contains("no matches found") ||
        bodyText.contains("no results found")
      if (code == 200 && hasExplicitNoResults && !hasVisiblePassword && !bodyText.contains("daily limit")) {
        return false
      }
      val loginWall = hasVisiblePassword ||
        (doc.selectFirst("a[href*=/login], form[action*=/login]") != null &&
          (bodyText.contains("sign in") || bodyText.contains("log in") || bodyText.contains("daily limit")))
      return loginWall
    }

    fun parseResults(html: String, baseUrl: String): List<BookEdition> {
      val doc = Jsoup.parse(html, baseUrl)
      val baseHost = runCatching { baseUrl.toHttpUrl().host }.getOrNull()
      val result = LinkedHashMap<String, BookEdition>()
      val cards = doc.select("z-bookcard, .resItemBox, .bookRow, [data-book-id]")
      val roots: List<Element> = if (cards.isNotEmpty()) cards else doc.select("a[href*=/book/]").map { it.parent() ?: it }
      var skippedHost = 0
      var skippedFormat = 0
      var skippedSize = 0
      roots.forEach { card ->
        if (card.attr("deleted") == "1" || (card.parents() + card).any { it.hasAttr("hidden") || it.attr("aria-hidden") == "true" }) return@forEach
        val link = card.selectFirst("a[href*=/book/]")
        val url = link?.absUrl("href")?.ifBlank { null }
          ?: card.attr("href").takeIf { it.isNotBlank() }?.let { baseUrl.toHttpUrl().resolve(it)?.toString() }
          ?: return@forEach
        val parsedUrl = runCatching { validateUrl(url); url.toHttpUrl() }.getOrNull() ?: return@forEach
        val host = parsedUrl.host
        val hostTrusted = isAllowedHost(host) || (baseHost != null && host.equals(baseHost, ignoreCase = true))
        if (!hostTrusted) {
          skippedHost++
          return@forEach
        }
        val title = card.attr("title").ifBlank { card.selectFirst("[slot=title], h3, h2, .bookTitle")?.text() ?: link?.text().orEmpty() }
        if (title.isBlank()) return@forEach
        val author = card.attr("author").ifBlank { card.select("[slot=author], .authors, a[href*=/author/]").text() }
        val language = card.attr("language").ifBlank { card.selectFirst(".bookProperty_language .property_value, [slot=language]")?.text().orEmpty() }
        val rawFormat = card.attr("extension").ifBlank { card.selectFirst(".bookProperty_type .property_value, [slot=extension]")?.text().orEmpty() }
        val format = if (rawFormat.isBlank()) {
          "EPUB"
        } else {
          BookImport.normalizeSupportedFormat(rawFormat) ?: run { skippedFormat++; return@forEach }
        }
        val sizeText = card.attr("filesize").ifBlank { card.selectFirst(".bookProperty_size .property_value, [slot=filesize]")?.text().orEmpty() }
        val sizeBytes = BookImport.parseSizeBytes(sizeText)
        if (sizeBytes != null && sizeBytes > BookImport.MAX_BYTES) {
          skippedSize++
          return@forEach
        }
        val isbn = IsbnValidator.extractFirstValidIsbn(card.attr("isbn").ifBlank { card.text() })
        val download = card.attr("download").takeIf { it.isNotBlank() }?.let { baseUrl.toHttpUrl().resolve(it)?.toString() }
        val image = card.selectFirst("img")
        val cover = CatalogHttpHelpers.resolveCoverUrl(
          baseUrl,
          sequenceOf(image?.attr("data-src"), image?.attr("data-original"), image?.attr("src"), card.attr("cover")),
        )
        result[url] = BookEdition(
          title = title,
          author = author,
          language = language,
          format = format,
          isbn = isbn,
          url = url,
          downloadUrl = download,
          coverUrl = cover,
          provider = TextProvider.ZLIBRARY,
          sizeBytes = sizeBytes?.takeIf { it > 0L },
        )
      }
      if (skippedHost > 0 || skippedFormat > 0 || skippedSize > 0) {
        runCatching {
          android.util.Log.d(
            "ZLibraryClient",
            "parseResults: roots=${roots.size}, kept=${result.size}, skippedHost=$skippedHost, skippedFormat=$skippedFormat, skippedSize=$skippedSize",
          )
        }
      }
      return result.values.toList()
    }
  }
}
