package com.example.audiotorrent.data.lyrics

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

class WeLibClient(
  private val cookies: (String) -> String? = CatalogHttpHelpers.androidCookieReader(),
  private val saveCookies: (String, List<String>) -> Unit = CatalogHttpHelpers.androidCookieWriter(),
) : BookCatalog, VerifiedHostAware {
  @Volatile private var preferredBase: String = BASE

  override fun noteVerifiedUrl(url: String) {
    val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return
    if (isAllowedHost(parsed.host)) {
      preferredBase = "${parsed.scheme}://${parsed.host}"
    }
  }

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
    val encoded = URLEncoder.encode(query.trim(), "UTF-8")
    val candidates = (listOf(preferredBase) + MIRRORS).distinct()
    var lastError: Exception? = null
    for (base in candidates) {
      val searchUrl = "$base/search?q=$encoded"
      try {
        val (html, resolvedUrl) = page(searchUrl, referer = "$base/")
        val resolvedHttp = resolvedUrl.toHttpUrl()
        if (isAllowedHost(resolvedHttp.host)) preferredBase = "${resolvedHttp.scheme}://${resolvedHttp.host}"
        return BookSearch.rank(parseResults(html, resolvedUrl), query)
      } catch (access: SiteAccessRequired) {
        // The live host responded with a verification gate; surface it immediately instead of stalling on mirrors.
        throw access
      } catch (error: Exception) {
        if (error is java.util.concurrent.CancellationException) throw error
        lastError = error
      }
    }
    throw lastError ?: IOException("WeLib is unavailable. Open site access or try another source.")
  }

  override fun download(edition: BookEdition, renderedHtml: String?): Triple<ByteArray, String, String> {
    CatalogDownloadBridge.parse(renderedHtml)?.let { capture ->
      return CatalogHttpHelpers.downloadBinaryFile(
        client = client,
        url = capture.url,
        edition = edition,
        referer = capture.referer ?: edition.url,
        userAgent = capture.userAgent ?: CatalogHttpHelpers.DEFAULT_USER_AGENT,
        siteName = "WeLib",
        isAccessRequired = ::needsAccess,
        accessFallbackUrl = edition.url,
      )
    }

    val html = if (renderedHtml != null) {
      if (needsAccess(200, renderedHtml)) throw SiteAccessRequired(edition.url)
      renderedHtml
    } else null

    // Prefer fast_preview / Foliate viewer CDN URLs when available.
    if (html != null) {
      extractPreviewFileUrl(html, edition.url)?.let { directPreview ->
        runCatching {
          return CatalogHttpHelpers.downloadBinaryFile(
            client = client,
            url = directPreview,
            edition = edition,
            referer = edition.url,
            siteName = "WeLib",
            isAccessRequired = ::needsAccess,
            accessFallbackUrl = edition.url,
          )
        }.onFailure { if (it is java.util.concurrent.CancellationException) throw it }
      }
    }

    val md5 = LibGenClient.extractMd5(edition.providerId) ?: LibGenClient.extractMd5(edition.url)
    val previewEndpoint = html?.let { extractFastPreviewUrl(it, edition.url) }
      ?: md5?.let { hash ->
        val origin = runCatching {
          edition.url.toHttpUrl().let { u -> "${u.scheme}://${u.host}" }
        }.getOrDefault(preferredBase)
        buildFastPreviewUrl(origin, hash)
      }
    if (previewEndpoint != null) {
      runCatching {
        val (previewHtml, previewResolvedUrl) = page(previewEndpoint, referer = edition.url)
        extractPreviewFileUrl(previewHtml, previewResolvedUrl)?.let { directFileUrl ->
          return CatalogHttpHelpers.downloadBinaryFile(
            client = client,
            url = directFileUrl,
            edition = edition,
            referer = previewResolvedUrl,
            siteName = "WeLib",
            isAccessRequired = ::needsAccess,
            accessFallbackUrl = edition.url,
          )
        }
      }.onFailure { if (it is java.util.concurrent.CancellationException) throw it }
    }

    val downloadTarget = if (html != null) {
      extractDownloadLink(html, edition.url)
        ?: throw SiteAccessRequired(edition.url, "Tap Read or Slow download in the WeLib browser to download.")
    } else {
      val (detailHtml, resolvedUrl) = page(edition.url)
      extractDownloadLink(detailHtml, resolvedUrl)
        ?: edition.downloadUrl
        ?: throw SiteAccessRequired(resolvedUrl, "Complete WeLib verification to download this edition.")
    }

    if (downloadTarget.contains("/slow_download/", ignoreCase = true) ||
      downloadTarget.contains("/fast_download/", ignoreCase = true) ||
      downloadTarget.contains("/auto_download/", ignoreCase = true)
    ) {
      return downloadInterstitialOrBinary(downloadTarget, edition)
    }

    return CatalogHttpHelpers.downloadBinaryFile(
      client = client,
      url = downloadTarget,
      edition = edition,
      referer = edition.url,
      siteName = "WeLib",
      isAccessRequired = ::needsAccess,
      accessFallbackUrl = edition.url,
    )
  }

  private fun downloadInterstitialOrBinary(targetUrl: String, edition: BookEdition): Triple<ByteArray, String, String> {
    validateUrl(targetUrl)
    client.newCall(CatalogHttpHelpers.browserRequest(targetUrl, referer = edition.url)).execute().use { response ->
      val contentType = response.header("Content-Type").orEmpty()
      val contentDisposition = response.header("Content-Disposition").orEmpty()
      val finalUrl = response.request.url.toString()
      val body = response.body ?: throw IOException("WeLib returned an empty download.")
      if (contentType.contains("html", true)) {
        val pageHtml = body.byteStream().use { CatalogHttpHelpers.readOrEmpty(it, 2 * 1024 * 1024) }.toString(Charsets.UTF_8)
        extractDirectFileLink(pageHtml, finalUrl)?.let { directUrl ->
          return CatalogHttpHelpers.downloadBinaryFile(
            client = client,
            url = directUrl,
            edition = edition,
            referer = finalUrl,
            siteName = "WeLib",
            isAccessRequired = ::needsAccess,
            accessFallbackUrl = edition.url,
          )
        }
        throw SiteAccessRequired(edition.url, "Tap Read or Slow download in the WeLib browser to download.")
      }
      if (response.code in setOf(401, 403, 513)) throw SiteAccessRequired(edition.url)
      if (!response.isSuccessful) {
        throw IOException("Ebook download failed (${response.code}) from WeLib ($finalUrl).")
      }
      val bytes = body.byteStream().use { BookImport.read(it) }
      return CatalogHttpHelpers.detectDownloadedBook(
        bytes = bytes,
        title = edition.title,
        claimedFormat = edition.format,
        contentType = contentType,
        contentDisposition = contentDisposition,
        siteName = "WeLib",
        accessFallbackUrl = edition.url,
      )
    }
  }

  private fun page(url: String, referer: String? = null): Pair<String, String> {
    validateUrl(url)
    client.newCall(CatalogHttpHelpers.browserRequest(url, referer)).execute().use { response ->
      val body = response.body ?: throw IOException("WeLib returned an empty response.")
      val html = body.byteStream().use { CatalogHttpHelpers.readOrEmpty(it, 4 * 1024 * 1024) }.toString(Charsets.UTF_8)
      val finalUrl = response.request.url.toString()
      if (needsAccess(response.code, html)) {
        // Keep the requested search/edition URL when redirected to /verify_captcha so WebView gets a fresh redirect cookie.
        val accessTarget = if (finalUrl.contains("/verify_captcha", ignoreCase = true)) url else finalUrl
        throw SiteAccessRequired(accessTarget, "WeLib needs human verification in the in-app browser.")
      }
      check(response.isSuccessful) { "WeLib is unavailable (${response.code})." }
      return html to finalUrl
    }
  }

  companion object {
    const val BASE = "https://welib.gl"
    val MIRRORS = listOf("https://welib.gl", "https://welib.org")
    private val ALLOWED_HOSTS = setOf("welib.gl", "welib.org")
    private val KNOWN_UNSUPPORTED_EXTS = setOf("MOBI", "AZW3", "AZW", "DJVU", "CBR", "CBZ", "DOC", "DOCX", "RTF", "CHM")
    private val FORMAT_PRIORITY = listOf("EPUB", "TXT", "FB2", "PDF")
    private val YEAR_REGEX = Regex("^\\d{4}$")

    fun isAllowedHost(host: String): Boolean = CatalogHttpHelpers.hostMatches(host, ALLOWED_HOSTS)
    fun validateUrl(url: String) {
      CatalogHttpHelpers.validateHttpsUrl(url)
    }

    fun needsAccess(code: Int, html: String): Boolean {
      val doc = Jsoup.parse(html)
      val hasCards = doc.selectFirst("#aarecord-list .book-card, .book-list .book-card, #md5-panel-downloads a[href*=_download/]") != null
      if (code == 200 && hasCards) return false
      if (CatalogHttpHelpers.isChallengeHtml(code, html)) return true
      val bodyText = doc.body().text().lowercase(Locale.ROOT)
      return !hasCards && (bodyText.contains("waitlist") || bodyText.contains("checking your browser") ||
        bodyText.contains("verify you are human") || bodyText.contains("security verification") ||
        CatalogHttpHelpers.hasVisiblePasswordInput(doc) ||
        doc.selectFirst("#captcha-form, .h-captcha") != null)
    }

    fun buildFastPreviewUrl(origin: String, md5: String): String =
      "${origin.trimEnd('/')}/fast_preview/$md5/0/0?viewer=1"

    fun extractFastPreviewUrl(html: String, baseUrl: String): String? {
      val doc = Jsoup.parse(html, baseUrl)
      val el = doc.selectFirst("span.preview[data-book-url], [data-book-url*=/fast_preview/], a[href*=/fast_preview/]")
        ?: return null
      val raw = el.attr("data-book-url").ifBlank { el.attr("href") }.trim()
      if (raw.isBlank() || raw.contains("/convert/", ignoreCase = true)) return null
      val resolved = runCatching { baseUrl.toHttpUrl().resolve(raw)?.toString() }.getOrNull() ?: return null
      return resolved.takeIf { runCatching { validateUrl(it) }.isSuccess }
    }

    fun extractPreviewFileUrl(html: String, baseUrl: String): String? {
      val doc = Jsoup.parse(html, baseUrl)
      val candidates = sequenceOf(
        doc.selectFirst("iframe#foliate-iframe[src]")?.absUrl("src"),
        doc.selectFirst("a[href*=/fast_view]")?.absUrl("href"),
        doc.selectFirst("iframe#bookIframe[src]")?.absUrl("src"),
      ).filterNotNull().map { it.trim() }.filter { it.isNotBlank() }
      for (candidate in candidates) {
        val extracted = extractFileUrlFromViewerSrc(candidate)
        if (extracted != null) return extracted
      }
      return null
    }

    fun extractFileUrlFromViewerSrc(viewerSrc: String): String? {
      val parsed = runCatching { viewerSrc.trim().toHttpUrl() }.getOrNull() ?: return null
      val target = parsed.queryParameter("url")?.trim()?.takeIf { it.isNotBlank() } ?: return null
      val targetHttp = runCatching { CatalogHttpHelpers.validateHttpsUrl(target) }.getOrNull() ?: return null
      val lowerPath = targetHttp.encodedPath.lowercase(Locale.ROOT)
      if (lowerPath.contains("/covers/") || lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg") ||
        lowerPath.endsWith(".png") || lowerPath.endsWith(".webp") || lowerPath.endsWith(".gif")
      ) {
        return null
      }
      return targetHttp.toString()
    }

    fun extractDownloadLink(html: String, baseUrl: String): String? {
      val doc = Jsoup.parse(html, baseUrl)
      val slow = doc.select("#md5-panel-downloads a[href*=/slow_download/]").firstOrNull {
        !it.attr("href").contains("/convert/", ignoreCase = true)
      }
      val auto = doc.selectFirst("a[href*=/auto_download/]")
      val fast = doc.select("#md5-panel-downloads a[href*=/fast_download/]").firstOrNull {
        !it.attr("href").contains("/convert/", ignoreCase = true)
      }
      val chosen = slow ?: auto ?: fast ?: return null
      val resolved = chosen.absUrl("href")
      return resolved.takeIf { runCatching { validateUrl(it) }.isSuccess }
    }

    fun extractDirectFileLink(html: String, baseUrl: String): String? {
      val doc = Jsoup.parse(html, baseUrl)
      val links = doc.select("a[href]")
      for (el in links) {
        val resolved = el.absUrl("href").trim()
        if (resolved.isBlank()) continue
        val parsed = runCatching { CatalogHttpHelpers.validateHttpsUrl(resolved) }.getOrNull() ?: continue
        val path = parsed.encodedPath.lowercase(Locale.ROOT)
        if (path.contains("/convert/") || path.contains("/slow_download/") || path.contains("/fast_download/") ||
          path.contains("/auto_download/") || path.contains("/md5/") || path.contains("/verify_captcha")
        ) continue
        val text = el.text().trim().lowercase(Locale.ROOT)
        val hasFileExt = path.endsWith(".epub") || path.endsWith(".pdf") || path.endsWith(".fb2") ||
          path.endsWith(".fb2.zip") || path.endsWith(".txt")
        val isDownloadNow = el.hasAttr("download") ||
          (text.contains("download now") && !isAllowedHost(parsed.host))
        if (hasFileExt || isDownloadNow) return resolved
      }
      return null
    }

    fun parseResults(html: String, baseUrl: String): List<BookEdition> {
      val doc = Jsoup.parse(html, baseUrl)
      val baseHttp = runCatching { baseUrl.toHttpUrl() }.getOrNull() ?: return emptyList()
      val origin = "${baseHttp.scheme}://${baseHttp.host}"
      val cards = doc.select("#aarecord-list .book-card, .book-list .book-card")
      val result = LinkedHashMap<String, BookEdition>()
      var skippedFormat = 0
      var skippedSize = 0

      for (card in cards) {
        val md5Link = card.selectFirst("a[href*=/md5/]") ?: continue
        val href = md5Link.absUrl("href").ifBlank { continue }
        val host = runCatching { href.toHttpUrl().host }.getOrNull() ?: continue
        if (!isAllowedHost(host) && !host.equals(baseHttp.host, ignoreCase = true)) continue
        val md5 = LibGenClient.extractMd5(href) ?: continue

        val coverImg = card.selectFirst(".book-cover img, img")
        val title = card.selectFirst("h2, h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
          ?: coverImg?.attr("data-title")?.trim()?.takeIf { it.isNotBlank() }
          ?: md5Link.text().trim()
        if (title.isBlank()) continue

        val author = card.selectFirst("a[href*=/search?q=]")?.text()?.trim()?.takeIf { it.isNotBlank() }
          ?: coverImg?.attr("data-author")?.trim().orEmpty()

        val metaDiv = card.selectFirst("div.mb-1")
          ?: card.select("div").firstOrNull { it.selectFirst("span.uppercase") != null }
        val metaText = metaDiv?.text()?.takeIf { it.isNotBlank() } ?: card.text()
        val sizeBytes = BookImport.parseSizeBytes(metaText)
        if (sizeBytes != null && sizeBytes > BookImport.MAX_BYTES) {
          skippedSize++
          continue
        }

        val formatBadgeText = metaDiv?.selectFirst("span.uppercase")?.text()
          ?: card.selectFirst("span.uppercase")?.text().orEmpty()
        val rawTokens = formatBadgeText
          .split('·', ',', '/', ';', '|')
          .map { it.trim().uppercase(Locale.ROOT) }
          .filter { it.isNotBlank() }
        val normalizedSupported = rawTokens.mapNotNull { BookImport.normalizeSupportedFormat(it) }
        val chosenFormat = FORMAT_PRIORITY.firstOrNull { it in normalizedSupported } ?: run {
          if (rawTokens.isNotEmpty()) {
            skippedFormat++
            continue
          }
          val fallbackTokens = metaText
            .split('·', ',', '/', ';', '|', ' ')
            .map { it.trim().uppercase(Locale.ROOT) }
            .filter { it.isNotBlank() }
          val fallbackSupported = fallbackTokens.mapNotNull { BookImport.normalizeSupportedFormat(it) }
          FORMAT_PRIORITY.firstOrNull { it in fallbackSupported } ?: run {
            if (fallbackTokens.any { it in KNOWN_UNSUPPORTED_EXTS }) {
              skippedFormat++
              continue
            }
            "EPUB"
          }
        }

        val language = metaDiv?.select("span")
          ?.map { it.text().removePrefix("·").trim() }
          ?.firstOrNull { token ->
            token.isNotBlank() &&
              !YEAR_REGEX.matches(token) &&
              BookImport.parseSizeBytes(token) == null &&
              token.uppercase(Locale.ROOT) !in BookImport.SUPPORTED_FORMATS &&
              !token.contains("·") &&
              token.any { it.isLetter() }
          }
          .orEmpty()

        val cover = CatalogHttpHelpers.resolveCoverUrl(
          baseUrl,
          sequenceOf(coverImg?.attr("data-src"), coverImg?.attr("src")),
        )
        val autoDownload = card.selectFirst("a[href*=/auto_download/]")?.absUrl("href")
          ?.takeIf { runCatching { validateUrl(it) }.isSuccess }

        result.putIfAbsent(
          md5,
          BookEdition(
            title = title,
            author = author,
            language = language,
            format = chosenFormat,
            isbn = IsbnValidator.extractFirstValidIsbn(card.text()),
            url = "$origin/md5/$md5",
            downloadUrl = autoDownload,
            coverUrl = cover,
            provider = TextProvider.WELIB,
            providerId = md5,
            sizeBytes = sizeBytes?.takeIf { it > 0L },
          ),
        )
      }
      if (skippedFormat > 0 || skippedSize > 0) {
        runCatching {
          android.util.Log.d(
            "WeLibClient",
            "parseResults: cards=${cards.size}, kept=${result.size}, skippedFormat=$skippedFormat, skippedSize=$skippedSize",
          )
        }
      }
      return result.values.toList()
    }
  }
}
