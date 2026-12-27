package com.example.audiotorrent.data.catalog

import com.example.audiotorrent.data.CatalogBook
import com.example.audiotorrent.data.CatalogChapter
import com.example.audiotorrent.data.audiobookbay.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import kotlin.coroutines.coroutineContext

class LibriVoxClient(private val http: PublicCatalogHttp = PublicCatalogHttp(setOf("librivox.org", "archive.org"))) {

  suspend fun search(query: String, page: Int): List<AudioBookItem> = this.page(query, page).books

  suspend fun page(query: String, page: Int): AudioCatalogPage = withContext(Dispatchers.IO) {
    supervisorScope {
      val cleanQuery = query.trim().trim('"', '\u201C', '\u201D').trim()
      suspend fun result(field: String, term: String): Result<AudioCatalogPage> = try { Result.success(feed(term, page, field)) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { Result.failure(error) }
      val title = async { result("title", cleanQuery) }
      val author: Deferred<Result<AudioCatalogPage>>? = if (cleanQuery.isNotBlank()) async { result("author", authorQuery(cleanQuery)) } else null
      val articleStripped = stripLeadingArticle(cleanQuery)
      val altTitle: Deferred<Result<AudioCatalogPage>>? =
        if (articleStripped != null) async { result("title", articleStripped) } else null
      val results = listOfNotNull(title.await(), altTitle?.await(), author?.await())
      coroutineContext.ensureActive()
      val raw = results.flatMap { it.getOrNull()?.books.orEmpty() }
      var books = raw.distinctBy { it.providerId }.filter { matches(it, cleanQuery) }
      var more = results.any { it.getOrNull()?.hasMore == true }
      var fallbackResults: List<Result<AudioCatalogPage>> = emptyList()
      if (books.size < 3 && cleanQuery.contains(' ')) {
        val fallbackTokens = words(cleanQuery)
          .filter { it.length >= 2 && it !in STOPWORDS }
          .sortedByDescending { it.length }
          .take(2)
        if (fallbackTokens.isNotEmpty()) {
          fallbackResults = fallbackTokens.flatMap { token ->
            listOf(
              async { result("title", token) },
              async { result("author", token) },
            )
          }.map { it.await() }
          coroutineContext.ensureActive()
          val broadBooks = (raw + fallbackResults.flatMap { it.getOrNull()?.books.orEmpty() })
          books = broadBooks.distinctBy { it.providerId }.filter { matches(it, cleanQuery) }
          more = more || fallbackResults.any { it.getOrNull()?.hasMore == true }
        }
      }
      if (books.isEmpty()) (results + fallbackResults).firstOrNull { it.isFailure }?.getOrThrow()
      AudioCatalogPage(books, more)
    }
  }

  private suspend fun feed(query: String, page: Int, field: String): AudioCatalogPage {
    val trimmed = query.trim()
    val paramValue = if (field == "title" && trimmed.isNotBlank() && !trimmed.startsWith("^")) {
      "^$trimmed"
    } else {
      trimmed
    }
    val url = "$BASE/audiobooks/".toHttpUrl().newBuilder().addQueryParameter("format", "json")
      .addQueryParameter("coverart", "1").addQueryParameter("limit", PAGE_SIZE.toString())
      .addQueryParameter("offset", ((page - 1).coerceAtLeast(0) * PAGE_SIZE).toString())
      .addQueryParameter("sort_order", "asc").apply { if (paramValue.isNotBlank()) addQueryParameter(field, paramValue) }.build()
    return try { parsePage(http.textAsync(url.toString())) }
    catch (error: CatalogHttpException) { if (error.status == 404) AudioCatalogPage(emptyList(), false) else throw error }
  }

  suspend fun detail(item: AudioBookItem): AudioBookDetail = withContext(Dispatchers.IO) {
    require(item.source == AudioBookSource.LIBRIVOX && item.providerId.matches(Regex("\\d+")))
    val response = JSONObject(http.textAsync("$BASE/audiobooks/?id=${item.providerId}&format=json&extended=1&coverart=1"))
    val book = response.optJSONArray("books")?.optJSONObject(0) ?: throw IOException("This LibriVox recording is unavailable.")
    val archiveLink = book.optString("url_iarchive").ifBlank { book.optString("url_zip_file") }
    if (archiveLink.isBlank()) throw IOException("This LibriVox recording is not available yet. Choose another recording.")
    val archive = http.validate(archiveLink)
    val parsed = archive.toHttpUrl()
    require(parsed.host == "archive.org" || parsed.host == "www.archive.org") { "Unsupported archive item." }
    val id = extractArchiveIdentifier(parsed) ?: throw IOException("No Archive recording was linked.")
    coroutineContext.ensureActive()
    val metadata = JSONObject(http.textAsync("https://archive.org/metadata/$id"))
    val files = metadata.optJSONArray("files") ?: throw IOException("The Archive file list is unavailable.")
    val torrent = (0 until files.length()).mapNotNull { files.optJSONObject(it) }
      .firstOrNull { it.optString("name").endsWith("_archive.torrent") && it.optString("format") == "Archive BitTorrent" }
      ?.optString("name") ?: throw IOException("No torrent is available for this recording. Choose another recording.")
    val torrentUrl = "https://archive.org/download/$id/".toHttpUrl().newBuilder().addPathSegment(torrent).build().toString()
    val catalog = parseCatalogBook(book).copy(webSeeds = archiveWebSeeds(metadata, id).ifEmpty { listOf("https://archive.org/download/") })
    AudioBookDetail(catalog.title, "", "", cover(book), Jsoup.parse(book.optString("description")).text(),
      source = AudioBookSource.LIBRIVOX, torrentUrl = torrentUrl, catalogBook = catalog)
  }

  suspend fun torrent(detail: AudioBookDetail): ByteArray = withContext(Dispatchers.IO) {
    require(detail.source == AudioBookSource.LIBRIVOX)
    http.bytesAsync(detail.torrentUrl ?: throw IOException("No torrent was linked."), 8 * 1024 * 1024)
  }

  companion object {
    const val BASE = "https://librivox.org/api/feed"
    const val PAGE_SIZE = 25
    internal fun extractArchiveIdentifier(parsed: okhttp3.HttpUrl): String? {
      val segments = parsed.pathSegments
      val markerIdx = segments.indexOfFirst { it in setOf("details", "download", "compress") }
      if (markerIdx < 0) return null
      return segments.getOrNull(markerIdx + 1)?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+")) }
    }
    fun archiveWebSeeds(metadata: JSONObject, id: String): List<String> {
      val directory = metadata.optString("dir")
      if (!directory.matches(Regex("/\\d+/items/${Regex.escape(id)}"))) return emptyList()
      val servers = metadata.optJSONArray("workable_servers") ?: JSONArray()
      return (listOf(metadata.optString("d1"), metadata.optString("d2"), metadata.optString("server")) +
        (0 until servers.length()).map { servers.optString(it) }).distinct().filter {
        it.matches(Regex("[A-Za-z0-9.-]+\\.archive\\.org"))
      }.map { "https://$it${directory.substringBeforeLast('/')}/" }
    }
    private val STOPWORDS = setOf("the", "and", "for", "with", "from", "into", "that", "this", "of", "in", "to", "by", "on", "at", "an", "or")
    private val LEADING_ARTICLE_REGEX = Regex("^(?:the|a|an)\\s+", RegexOption.IGNORE_CASE)
    internal fun stripLeadingArticle(query: String): String? {
      val trimmed = query.trim()
      val stripped = LEADING_ARTICLE_REGEX.replaceFirst(trimmed, "").trim()
      return stripped.takeIf { it.length >= 3 && !it.equals(trimmed, ignoreCase = true) }
    }
    private fun rawWords(value: String): List<String> =
      value.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter(String::isNotBlank)
    private fun words(value: String): Set<String> = rawWords(value).toSet()
    private fun expandedWords(value: String): Set<String> {
      val list = rawWords(value)
      val out = HashSet<String>(list.size + 4)
      out.addAll(list)
      var i = 0
      while (i < list.size) {
        if (list[i].length == 1 && list[i][0].isLetter()) {
          val sb = StringBuilder()
          var j = i
          while (j < list.size && list[j].length == 1 && list[j][0].isLetter()) {
            sb.append(list[j])
            j++
          }
          if (sb.length >= 2) out.add(sb.toString())
          i = j
        } else {
          i++
        }
      }
      return out
    }
    fun authorQuery(query: String): String = if (',' in query) query.substringBefore(',').trim() else query.trim().substringAfterLast(' ')
    fun matches(item: AudioBookItem, query: String): Boolean {
      val haystack = expandedWords("${item.title} ${item.author}")
      val queryWords = rawWords(query)
      if (queryWords.isEmpty()) return true
      if (haystack.containsAll(queryWords)) return true
      // Also support initial-run queries like "H. G. Wells" vs "HG Wells"
      val queryMerged = HashSet<String>()
      var i = 0
      while (i < queryWords.size) {
        if (queryWords[i].length == 1 && queryWords[i][0].isLetter()) {
          val sb = StringBuilder()
          var j = i
          while (j < queryWords.size && queryWords[j].length == 1 && queryWords[j][0].isLetter()) {
            sb.append(queryWords[j])
            j++
          }
          queryMerged.add(if (sb.length >= 2) sb.toString() else queryWords[i])
          i = j
        } else {
          queryMerged.add(queryWords[i])
          i++
        }
      }
      return haystack.containsAll(queryMerged)
    }
    private fun authors(book: JSONObject): String {
      val authors = book.optJSONArray("authors") ?: JSONArray()
      return (0 until authors.length()).mapNotNull { authors.optJSONObject(it) }.joinToString(", ") {
        listOf(it.optString("first_name"), it.optString("last_name")).filter(String::isNotBlank).joinToString(" ")
      }
    }
    private fun cover(book: JSONObject) = book.optString("coverart_jpg").ifBlank { book.optString("coverart_thumbnail") }.takeIf(String::isNotBlank)
    fun cleanTitle(title: String) = title.replace(Regex("\\s*\\((?:version|version\\s+|version:?[ ]*)\\d+[^)]*\\)\\s*", RegexOption.IGNORE_CASE), " ").trim()
    fun parsePage(json: String) = AudioCatalogPage(parseBooks(json), (JSONObject(json).optJSONArray("books")?.length() ?: 0) >= PAGE_SIZE)
    fun parseBooks(json: String): List<AudioBookItem> {
      val response = JSONObject(json)
      val books = response.optJSONArray("books") ?: return emptyList()
      return (0 until books.length()).mapNotNull { index ->
        val book = books.optJSONObject(index) ?: return@mapNotNull null
        val id = book.optString("id").takeIf { it.matches(Regex("\\d+")) } ?: return@mapNotNull null
        val title = book.optString("title").takeIf(String::isNotBlank) ?: return@mapNotNull null
        // The public feed also includes unfinished projects with no published audio.
        if (book.optString("url_zip_file").isBlank() && book.optString("url_iarchive").isBlank()) return@mapNotNull null
        AudioBookItem(title, authors(book), book.optString("url_librivox"), cover(book), language = book.optString("language"),
          format = "Audiobook", source = AudioBookSource.LIBRIVOX, providerId = id)
      }.distinctBy { it.providerId }
    }
    fun parseCatalogBook(book: JSONObject): CatalogBook {
      val sections = book.optJSONArray("sections") ?: JSONArray()
      val ordered = (0 until sections.length()).mapNotNull { sections.optJSONObject(it) }.sortedBy { it.optInt("section_number") }
      val chapters = ordered.map {
        val url = it.optString("listen_url")
        require(url.isNotBlank()) { "This recording has an incomplete chapter list." }
        CatalogChapter(CatalogBook.fileName(url), it.optString("title").ifBlank { "Chapter ${it.optInt("section_number")}" })
      }
      require(chapters.isNotEmpty() && chapters.size == book.optInt("num_sections", chapters.size)) { "This recording has an incomplete chapter list." }
      return CatalogBook(book.optString("id"), cleanTitle(book.optString("title")), authors(book),
        book.optString("url_text_source").takeIf(String::isNotBlank), chapters, book.optString("language"))
    }
  }
}
