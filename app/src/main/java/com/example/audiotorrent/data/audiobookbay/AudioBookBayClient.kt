package com.example.audiotorrent.data.audiobookbay

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

class AudioBookBayClient(
  private val baseUrl: String = AudioBookBayConfig.BASE_URL,
) {
  private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

  private val cookieJar = object : CookieJar {
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
      val list = cookieStore.getOrPut(url.host) { mutableListOf() }
      synchronized(list) {
        for (cookie in cookies) {
          list.removeAll { it.name == cookie.name }
          list.add(cookie)
        }
      }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
      val list = cookieStore[url.host] ?: return emptyList()
      synchronized(list) {
        val now = System.currentTimeMillis()
        list.removeAll { it.expiresAt < now }
        return ArrayList(list)
      }
    }
  }

  private val client =
    OkHttpClient.Builder()
      .cookieJar(cookieJar)
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(20, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()

  private val userAgent =
    "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

  private var isLoggedIn = false

  suspend fun login(): Boolean = withContext(Dispatchers.IO) {
    if (AudioBookBayConfig.USERNAME.isBlank()) {
      isLoggedIn = true
      return@withContext true
    }
    runCatching {
      val loginUrl = "$baseUrl/member/login"
      val form = FormBody.Builder()
        .add("log", AudioBookBayConfig.USERNAME)
        .add("pwd", AudioBookBayConfig.PASSWORD)
        .add("rememberme", "forever")
        .add("redirect_to", baseUrl)
        .build()

      val request = Request.Builder()
        .url(loginUrl)
        .header("User-Agent", userAgent)
        .header("Referer", loginUrl)
        .post(form)
        .build()

      client.newCall(request).execute().use { response ->
        isLoggedIn = response.isSuccessful
        Log.d(TAG, "AudioBookBay login attempt: code=${response.code}, success=$isLoggedIn")
        isLoggedIn
      }
    }.getOrDefault(false)
  }

  fun categoryToSlug(category: String): String =
    when (category.lowercase().trim()) {
      "all", "latest", "" -> ""
      "sci-fi", "science fiction", "scifi" -> "sci-fi"
      "fantasy" -> "fantasy"
      "mystery" -> "mystery"
      "thriller" -> "thriller"
      "history" -> "history"
      "fiction", "general fiction", "general-fiction" -> "general-fiction"
      "non-fiction", "nonfiction", "general non-fiction", "general-non-fiction" -> "general-non-fiction"
      "romance" -> "romance"
      "horror" -> "horror"
      "action", "adventure", "action-adventure" -> "action"
      "crime" -> "crime"
      "business" -> "business"
      "biography", "biographies", "autobiography", "autobiographies" -> "autobiography-biographies"
      "teen", "teens", "young adult", "ya", "teen-young-adult" -> "teen-young-adult"
      "children", "kids" -> "children"
      "suspense" -> "suspense"
      "true crime", "true-crime" -> "true-crime"
      "classic", "classics" -> "classic"
      "litrpg" -> "litrpg"
      "postapocalyptic", "post-apocalyptic" -> "postapocalyptic"
      else -> category.lowercase().trim().replace(" ", "-")
    }

  suspend fun getLatest(page: Int = 1): Result<List<AudioBookItem>> =
    getLatestPage(page).map { it.books }

  suspend fun getLatestPage(page: Int = 1): Result<com.example.audiotorrent.data.catalog.AudioCatalogPage> = withContext(Dispatchers.IO) {
    runCatching {
      val url = if (page <= 1) "$baseUrl/" else "$baseUrl/page/$page/"
      fetchAndParsePageWithMeta(url)
    }
  }

  suspend fun getByCategory(category: String, page: Int = 1): Result<List<AudioBookItem>> = withContext(Dispatchers.IO) {
    runCatching {
      val slug = categoryToSlug(category)
      val url = if (slug.isBlank() || slug == "latest" || slug == "all") {
        if (page <= 1) "$baseUrl/" else "$baseUrl/page/$page/"
      } else {
        if (page <= 1) "$baseUrl/audio-books/type/$slug/" else "$baseUrl/audio-books/type/$slug/page/$page/"
      }
      fetchAndParsePage(url)
    }
  }

  suspend fun search(query: String, category: String? = null, page: Int = 1): Result<List<AudioBookItem>> =
    searchPage(query, category, page).map { it.books }

  suspend fun searchPage(
    query: String,
    category: String? = null,
    page: Int = 1,
  ): Result<com.example.audiotorrent.data.catalog.AudioCatalogPage> = withContext(Dispatchers.IO) {
    runCatching {
      val cleanQuery = query.lowercase().trim()
      val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
      val url = if (page <= 1) "$baseUrl/?s=$encoded" else "$baseUrl/page/$page/?s=$encoded"
      val parsed = fetchAndParsePageWithMeta(url)

      val items = if (!category.isNullOrBlank() && category != "All" && category != "Latest") {
        val filtered = parsed.books.filter { item ->
          item.category.contains(category, ignoreCase = true) ||
            category.contains(item.category, ignoreCase = true)
        }
        if (filtered.isNotEmpty()) filtered else parsed.books
      } else {
        parsed.books
      }
      com.example.audiotorrent.data.catalog.AudioCatalogPage(items, parsed.hasMore)
    }
  }

  private fun fetchAndParsePage(url: String): List<AudioBookItem> =
    fetchAndParsePageWithMeta(url).books

  private fun fetchAndParsePageWithMeta(url: String): com.example.audiotorrent.data.catalog.AudioCatalogPage {
    val request = Request.Builder()
      .url(url)
      .header("User-Agent", userAgent)
      .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
      .build()

    client.newCall(request).execute().use { response ->
      if (!response.isSuccessful) {
        throw IllegalStateException("AudiobookBay returned HTTP ${response.code}")
      }
      val html = response.body?.string().orEmpty()
      return parseListPage(html)
    }
  }

  fun parseListHtml(html: String): List<AudioBookItem> = parseListPage(html).books

  fun parseListPage(html: String): com.example.audiotorrent.data.catalog.AudioCatalogPage {
    val doc = Jsoup.parse(html, baseUrl)
    val posts = doc.select("div.post")
    val items = ArrayList<AudioBookItem>()
    var filteredCount = 0

    for (post in posts) {
      val titleElem = post.select("div.postTitle h2 a").first()
        ?: post.select("div.postTitle a").first()
        ?: continue

      val rawTitle = titleElem.text().trim()
      val href = titleElem.attr("href").trim()
      val detailUrl = when {
        href.startsWith("http://") || href.startsWith("https://") -> href
        href.startsWith("/") -> baseUrl.trimEnd('/') + href
        else -> "$baseUrl/$href"
      }

      val imgElem = post.select("div.postContent img").first()
      val coverUrl = imgElem?.absUrl("src")?.takeIf { it.isNotBlank() }
        ?: imgElem?.attr("src")?.takeIf { it.isNotBlank() }

      val contentText = post.select("div.postContent").text()
      val postInfoText = post.select("div.postInfo").text()

      val formatMatch = FORMAT_REGEX.find(contentText)
      val format = formatMatch?.groupValues?.getOrNull(1)?.trim() ?: ""

      val sizeMatch = SIZE_REGEX.find(contentText)
      val fileSize = sizeMatch?.groupValues?.getOrNull(1)?.trim() ?: ""

      val dateMatch = DATE_REGEX.find(contentText)
      val postedDate = dateMatch?.groupValues?.getOrNull(1)?.trim() ?: ""

      val category = postInfoText.substringAfter("Category:", "").substringBefore("Language:").trim()
      val language = postInfoText.substringAfter("Language:", "").substringBefore("Keywords:").trim()

      if (!isLikelyAudioBook(title = rawTitle, format = format, category = category)) {
        filteredCount++
        continue
      }

      items.add(
        AudioBookItem(
          title = cleanTitle(rawTitle),
          author = extractAuthor(rawTitle),
          detailUrl = detailUrl,
          coverUrl = coverUrl,
          category = category,
          language = language.ifBlank { "English" },
          format = format,
          fileSize = fileSize,
          postedDate = postedDate,
        )
      )
    }

    if (filteredCount > 0) {
      runCatching {
        Log.d(TAG, "parseListPage: raw=${posts.size}, kept=${items.size}, filtered=$filteredCount")
      }
    }
    val hasNextLink = doc.selectFirst(
      "div.navigation a[rel=next], a[rel=next], a.next.page-numbers, " +
        "div.navigation a:matchesOwn(»|>>|Next), div.wp-pagenavi a.nextpostslink, " +
        "div.wp-pagenavi span.current + a[href*=/page/], div.navigation span.current + a[href*=/page/]"
    ) != null
    val hasMore = hasNextLink
    return com.example.audiotorrent.data.catalog.AudioCatalogPage(items, hasMore)
  }

  suspend fun getDetailAndMagnet(item: AudioBookItem): Result<AudioBookDetail> = withContext(Dispatchers.IO) {
    runCatching {
      val request = Request.Builder()
        .url(item.detailUrl)
        .header("User-Agent", userAgent)
        .build()

      client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
          throw IllegalStateException("AudiobookBay details failed HTTP ${response.code}")
        }
        val html = response.body?.string().orEmpty()
        parseDetailHtml(html, item)
      }
    }
  }

  fun parseDetailHtml(html: String, item: AudioBookItem): AudioBookDetail {
    val doc = Jsoup.parse(html, item.detailUrl)

    // Check direct magnet link
    val directMagnet = doc.select("a[href^=magnet:]").first()?.attr("href")

    // Extract Info Hash (40 hex chars) — prefer structured Info Hash cell, then direct magnet, then raw HTML
    var infoHash: String? = null
    val hashTd = doc.select("td:contains(Info Hash)").first()
    if (hashTd != null) {
      val nextTd = hashTd.nextElementSibling()
      val text = nextTd?.text().orEmpty().trim()
      val m = HASH_REGEX.find(text)
      if (m != null) infoHash = m.value
    }
    if (infoHash == null && !directMagnet.isNullOrBlank()) {
      infoHash = extractMagnetInfoHash(directMagnet)
    }
    if (infoHash == null) {
      val m = HASH_REGEX.find(html)
      if (m != null) infoHash = m.value
    }

    // Extract trackers
    val trackers = LinkedHashSet<String>()
    val trackerMatches = TRACKER_REGEX.findAll(html)
    for (match in trackerMatches) {
      val tr = match.value.trim()
      if (tr.startsWith("udp://") || tr.startsWith("http://") || tr.startsWith("https://")) {
        trackers.add(tr)
      }
    }
    trackers.addAll(AudioBookBayConfig.DEFAULT_TRACKERS)

    // Description text
    val desc = doc.select("div.desc").first()?.text()
      ?: doc.select("div.postContent p").joinToString("\n\n") { it.text() }

    // Cover image if not already resolved
    val cover = item.coverUrl
      ?: doc.select("div.postContent img").first()?.absUrl("src")

    val finalMagnet = when {
      !directMagnet.isNullOrBlank() -> directMagnet
      !infoHash.isNullOrBlank() -> {
        val dn = URLEncoder.encode(item.title, "UTF-8").replace("+", "%20")
        val trParams = trackers.joinToString("") { "&tr=" + URLEncoder.encode(it, "UTF-8") }
        "magnet:?xt=urn:btih:${infoHash.lowercase()}&dn=$dn$trParams"
      }
      else -> error("Could not find Info Hash or magnet link for ${item.title}")
    }

    return AudioBookDetail(
      title = item.title,
      infoHash = infoHash.orEmpty().lowercase(),
      magnetUri = finalMagnet,
      coverUrl = cover,
      description = desc.trim(),
      trackers = trackers.toList(),
    )
  }

  fun isLikelyAudioBook(
    title: String,
    format: String = "",
    category: String = ""
  ): Boolean {
    val cleanT = title.trim()
    val cleanF = format.trim().lowercase()
    val cleanC = category.trim().lowercase()
    val hasAudioFormat = KNOWN_AUDIO_FORMATS.any { cleanF.contains(it) }

    // 1. Always reject explicit video container/format indicators
    for (videoFmt in VIDEO_FORMATS) {
      if (cleanF.contains(videoFmt)) {
        return false
      }
    }

    // 2. Reject ebook/comic-only formats only when no audio format is present
    //    (preserves bundled audiobooks like "MP3 / PDF" or "M4B + EPUB")
    if (!hasAudioFormat) {
      for (ebookFmt in EBOOK_ONLY_FORMATS) {
        if (cleanF.contains(ebookFmt)) {
          return false
        }
      }
    }

    // 3. Always reject hard TV/video scene release markers (resolution, codec, rip)
    for (pattern in HARD_VIDEO_PATTERNS) {
      if (pattern.containsMatchIn(cleanT)) {
        return false
      }
    }

    // 4. Reject episode/dubbed title markers only when format is not an explicit audio format
    if (!hasAudioFormat) {
      for (pattern in SOFT_EPISODE_PATTERNS) {
        if (pattern.containsMatchIn(cleanT)) {
          return false
        }
      }
    }

    // 5. Always reject standalone video file extensions; reject ebook extensions only without an audio format
    if (VIDEO_EXT_REGEX.containsMatchIn(cleanT)) {
      return false
    }
    if (!hasAudioFormat && EBOOK_EXT_REGEX.containsMatchIn(cleanT)) {
      return false
    }

    // 6. Reject non-audiobook categories only when format isn't an explicit audio format
    if (!hasAudioFormat) {
      for (badCat in NON_AUDIO_CATEGORIES) {
        if (cleanC.contains(badCat) && !cleanC.contains("audiobook") && !cleanC.contains("audio book")) {
          return false
        }
      }
    }

    return true
  }

  private fun cleanTitle(title: String): String {
    // If title is "Book Title - Author Name", keep clean
    return title.replace(Regex("\\s+"), " ").trim()
  }

  private fun extractAuthor(title: String): String {
    if (title.contains(" - ")) {
      return title.substringAfterLast(" - ").trim()
    }
    if (title.contains(" by ", ignoreCase = true)) {
      return title.substringAfterLast(" by ", "").trim()
    }
    return ""
  }

  companion object {
    private const val TAG = "AudioBookBayClient"
    private val FORMAT_REGEX = Regex("(?i)Format:\\s*([^/\\n]+)")
    private val SIZE_REGEX = Regex("(?i)File Size:\\s*([0-9.]+\\s*[KMGTP]?Bs?)")
    private val DATE_REGEX = Regex("(?i)Posted:\\s*([^/\\n]+?)(?:Format:|$)")
    private val HASH_REGEX = Regex("(?i)\\b[a-f0-9]{40}\\b")
    private val MAGNET_BTIH_REGEX = Regex("(?i)xt=urn:btih:([a-f0-9]{40}|[a-z2-7]{32})(?:&|$)")
    private val TRACKER_REGEX = Regex("(?i)(udp|https?):\\/\\/[a-z0-9.\\-_]+(:[0-9]+)?\\/[a-z0-9._\\-/?=&%]+")

    internal fun extractMagnetInfoHash(magnetUri: String): String? {
      val raw = MAGNET_BTIH_REGEX.find(magnetUri)?.groupValues?.get(1) ?: return null
      if (raw.length == 40) return raw.lowercase()
      val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
      var buffer = 0
      var bitsLeft = 0
      val out = StringBuilder(40)
      for (ch in raw.uppercase()) {
        val value = alphabet.indexOf(ch)
        if (value < 0) return null
        buffer = (buffer shl 5) or value
        bitsLeft += 5
        if (bitsLeft >= 8) {
          bitsLeft -= 8
          val b = (buffer shr bitsLeft) and 0xFF
          out.append(((b ushr 4) and 0xF).toString(16))
          out.append((b and 0xF).toString(16))
        }
      }
      return out.toString().takeIf { it.length == 40 }
    }

    private val KNOWN_AUDIO_FORMATS = listOf(
      "mp3", "m4b", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "aiff", "alac"
    )

    private val HARD_VIDEO_PATTERNS = listOf(
      Regex("(?i)\\b(2160p|1080p|1080i|720p|576p|480p|360p)\\b"),
      Regex("(?i)\\b(4k|uhd)\\b"),
      Regex("(?i)\\b(web-?dl|web-?rip|bluray|bd-?rip|br-?rip|dvd-?rip|hdtv|pdtv|dsrip|hdrip)\\b"),
      Regex("(?i)\\b(x264|h\\.?264|avc|x265|h\\.?265|hevc|xvid|divx|av1)\\b"),
      Regex("(?i)\\b(10-?bit|8-?bit)\\b"),
      Regex("(?i)\\b(telesync|hdcam|camrip|remux)\\b"),
      Regex("(?i)\\b(hardsub|softsub|multi-sub|eng-sub)\\b"),
    )

    private val SOFT_EPISODE_PATTERNS = listOf(
      Regex("(?i)\\bS\\d{1,2}\\s*E\\d{1,2}\\b"),
      Regex("(?i)\\bSeason\\s*\\d+\\s*(Episode|Complete)\\b"),
      Regex("(?i)\\b(subbed|dubbed)\\b"),
    )

    private val VIDEO_EXT_REGEX = Regex("(?i)\\.(mkv|avi|wmv|mov|flv|vob|iso)\\b")
    private val EBOOK_EXT_REGEX = Regex("(?i)\\.(pdf|epub|mobi|azw3|cbr|cbz)\\b")

    private val VIDEO_FORMATS = listOf(
      "mkv", "avi", "wmv", "mov", "flv", "vob", "iso", "mp4 video", "video"
    )

    private val EBOOK_ONLY_FORMATS = listOf(
      "pdf", "epub", "mobi", "cbr", "cbz", "azw3"
    )

    private val NON_AUDIO_CATEGORIES = listOf(
      "tv show", "tv-show", "television", "movie", "film", "anime", "video", "ebook", "e-book", "comic", "magazine"
    )
  }
}
