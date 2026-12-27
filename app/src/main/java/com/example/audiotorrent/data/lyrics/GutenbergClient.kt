package com.example.audiotorrent.data.lyrics

import com.example.audiotorrent.data.catalog.PublicCatalogHttp
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.IOException

/** The official machine-readable catalog; no HTML search-page crawling. */
interface GutenbergCatalog : BookCatalog { fun byId(id: String): List<BookEdition> }

class GutenbergClient : GutenbergCatalog {
  private val http = PublicCatalogHttp(setOf("gutenberg.org"))
  private val cache = object : LinkedHashMap<String, List<BookEdition>>(24, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<BookEdition>>?) = size > 24
  }
  private fun cached(key: String, load: () -> List<BookEdition>): List<BookEdition> {
    synchronized(cache) { cache[key]?.let { return it } }
    return load().also { synchronized(cache) { cache[key] = it } }
  }
  override fun search(query: String): List<BookEdition> = cached("search:$query") {
    require(query.isNotBlank()) { "Enter a book title." }
    val url = "$BASE/ebooks/search.opds/".toHttpUrl().newBuilder().addQueryParameter("query", query.trim()).build()
    val entries = parseSearch(http.text(url.toString()))
    // Navigation entries omit language/acquisitions. Hydrate only a bounded, relevant shortlist.
    val relevant = BookSearch.rank(entries, query).take(10).map { it.providerId }.toSet()
    entries.flatMap { entry ->
      if (entry.providerId in relevant) runCatching { byId(entry.providerId) }.getOrDefault(listOf(entry)) else listOf(entry)
    }
  }
  override fun byId(id: String): List<BookEdition> {
    require(id.matches(Regex("[1-9]\\d*"))) { "Invalid Gutenberg book ID." }
    return cached("book:$id") { parseDetails(http.text("$BASE/ebooks/$id.opds"), id) }
  }
  override fun download(edition: BookEdition, renderedHtml: String?): Triple<ByteArray, String, String> {
    require(edition.provider == TextProvider.GUTENBERG)
    val resolved = edition.downloadUrl?.let { edition } ?: byId(edition.providerId).firstOrNull()
      ?: throw IOException("No EPUB is available for this Gutenberg edition.")
    val bytes = http.bytes(resolved.downloadUrl ?: throw IOException("No EPUB was linked."), BookImport.MAX_BYTES)
    require(bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte()) { "Gutenberg returned a page instead of an EPUB. Try again later." }
    return Triple(bytes, edition.title.take(120) + ".epub", "application/epub+zip")
  }
  companion object {
    const val BASE = "https://www.gutenberg.org"
    fun bookId(raw: String?): String? {
      val url = runCatching { raw?.toHttpUrl() }.getOrNull() ?: return null
      if (url.host !in setOf("gutenberg.org", "www.gutenberg.org") || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
      return Regex("^/(?:ebooks|etext|files|cache/epub)/([1-9]\\d*)(?:[./]|$)").find(url.encodedPath)?.groupValues?.get(1)
    }
    fun parseSearch(xml: String): List<BookEdition> = Jsoup.parse(xml, BASE, Parser.xmlParser()).select("feed > entry").mapNotNull { entry ->
      val id = bookId(entry.selectFirst("id")?.text()) ?: return@mapNotNull null
      val title = entry.selectFirst("title")?.text().orEmpty()
      if (title.isBlank()) return@mapNotNull null
      BookEdition(title, entry.select("author > name").text().ifBlank { entry.selectFirst("content")?.text().orEmpty() }, "", "EPUB", null,
        "$BASE/ebooks/$id", provider = TextProvider.GUTENBERG, providerId = id)
    }.distinctBy { it.providerId }
    fun parseDetails(xml: String, id: String): List<BookEdition> {
      val entries = Jsoup.parse(xml, "$BASE/ebooks/$id.opds", Parser.xmlParser()).select("feed > entry")
      return entries.mapNotNull { entry ->
        if (!entry.selectFirst("rights")?.text().orEmpty().contains("public domain", true)) return@mapNotNull null
        val link = entry.select("link").firstOrNull { it.attr("rel").startsWith("http://opds-spec.org/acquisition") && it.attr("type") == "application/epub+zip" }
          ?: return@mapNotNull null
        val download = link.absUrl("href")
        val urlId = bookId(download) ?: return@mapNotNull null
        if (urlId != id) return@mapNotNull null
        val cover = entry.select("link").firstOrNull { it.attr("rel") == "http://opds-spec.org/image/thumbnail" }?.absUrl("href")
        val language = entry.getElementsByTag("dcterms:language").firstOrNull()?.text().orEmpty()
        val sizeBytes = link.attr("length").toLongOrNull()?.takeIf { it > 0L }
        BookEdition(entry.selectFirst("title")?.text().orEmpty(), entry.select("author > name").joinToString(", ") { it.text() },
          language, "EPUB", null, "$BASE/ebooks/$id", download, cover, TextProvider.GUTENBERG, id, sizeBytes = sizeBytes)
      }.distinctBy { it.providerId }
    }
  }
}

/**
 * Multi-source coordinator supporting Randombook, Project Gutenberg, LibGen, WeLib, and Z-Library.
 */
class GutenbergFirstCatalog(
  private val gutenberg: BookCatalog = GutenbergClient(),
  private val libgen: BookCatalog = LibGenClient(),
  private val welib: BookCatalog? = null,
  private val zlibrary: BookCatalog? = null,
  private val randombook: BookCatalog? = null,
) : BookCatalog, VerifiedHostAware {

  override fun noteVerifiedUrl(url: String) {
    listOfNotNull(randombook, libgen, welib, zlibrary).forEach { catalog ->
      if (catalog is VerifiedHostAware) catalog.noteVerifiedUrl(url)
    }
  }

  override fun search(query: String): List<BookEdition> = lookup(BookLookupRequest(query)).editions

  override fun lookup(request: BookLookupRequest): BookLookupResult {
    when (request.provider) {
      TextProvider.RANDOMBOOK -> return (randombook ?: throw IOException("Randombook is unavailable.")).lookup(request)
      TextProvider.LIBGEN -> return libgen.lookup(request)
      TextProvider.WELIB -> return (welib ?: throw IOException("WeLib is unavailable.")).lookup(request)
      TextProvider.ZLIBRARY -> return (zlibrary ?: throw IOException("Z-Library is unavailable.")).lookup(request)
      TextProvider.GUTENBERG, TextProvider.ALL -> Unit
    }

    fun suitable(edition: BookEdition): Boolean {
      val author = ReadAlongText.tokens(request.author).toSet()
      return BookSearch.matchesTitle(edition, request.title) &&
        (author.isEmpty() || author == ReadAlongText.tokens(edition.author).toSet()) &&
        edition.language.trim().lowercase() in setOf("", "english", "en", "eng")
    }

    fun fetchGutenberg(): Pair<List<BookEdition>, String?> {
      var publicBooks = emptyList<BookEdition>()
      var warning: String? = null
      val linkedId = GutenbergClient.bookId(request.linkedTextUrl)
      try {
        if (linkedId != null && gutenberg is GutenbergCatalog) {
          publicBooks = try { gutenberg.byId(linkedId).map { it.copy(linkedSource = true) } }
            catch (error: java.util.concurrent.CancellationException) { throw error }
            catch (_: Exception) { emptyList() }
        }
        if (publicBooks.none(::suitable)) {
          publicBooks = gutenberg.search(request.query)
          if (publicBooks.none(::suitable) && request.author.isNotBlank() && request.query != request.title) {
            publicBooks = gutenberg.search(request.title)
          }
        }
      } catch (error: Exception) {
        if (error is java.util.concurrent.CancellationException) throw error
        if (request.provider == TextProvider.GUTENBERG) throw error
        warning = if (error is com.example.audiotorrent.data.catalog.CatalogHttpException && error.status == 503) {
          "Project Gutenberg is temporarily down for maintenance (HTTP 503)."
        } else {
          "Project Gutenberg is unavailable."
        }
      }
      return publicBooks to warning
    }

    val linkedId = GutenbergClient.bookId(request.linkedTextUrl)
    if (request.provider == TextProvider.GUTENBERG) {
      val (publicBooks, _) = fetchGutenberg()
      return BookLookupResult(publicBooks)
    }

    // Fast path when only Gutenberg + LibGen are configured (preserves single-threaded hermetic tests).
    if (randombook == null && welib == null && zlibrary == null) {
      val (publicBooks, warning) = fetchGutenberg()
      if (linkedId != null && publicBooks.any(::suitable)) return BookLookupResult(publicBooks)
      return try {
        val libgenResult = libgen.lookup(request)
        val merged = BookSearch.rank(publicBooks + libgenResult.editions, request.query, request.title, request.author)
        val combinedMessage = if (merged.isEmpty()) {
          listOfNotNull(warning, libgenResult.message).distinct().joinToString(" ").ifBlank { null }
        } else {
          libgenResult.message
        }
        libgenResult.copy(editions = merged, message = combinedMessage)
      } catch (access: SiteAccessRequired) {
        val combinedSoFar = BookSearch.rank(publicBooks, request.query, request.title, request.author)
        val combined = listOfNotNull(warning, access.message).distinct().joinToString(" ").ifBlank { null }
        val prompt = SiteAccessPrompt(TextProvider.LIBGEN, access.url, access.message)
        BookLookupResult(combinedSoFar, combined, access.url, complete = false, accessPrompts = listOf(prompt))
      } catch (error: Exception) {
        if (error is java.util.concurrent.CancellationException) throw error
        val combinedSoFar = BookSearch.rank(publicBooks, request.query, request.title, request.author)
        if (combinedSoFar.isEmpty()) {
          val pgPrefix = warning?.let { "$it " }.orEmpty()
          throw IOException("${pgPrefix}Book lookup failed: ${error.message ?: "unavailable."}", error)
        }
        val statusNote = "LibGen is unavailable. Showing Gutenberg results."
        BookLookupResult(combinedSoFar, listOfNotNull(warning, statusNote).joinToString(" ").ifBlank { null }, complete = false)
      }
    }

    // Preserve fast LibriVox -> Gutenberg linked-book shortcut before fanning out.
    if (linkedId != null && gutenberg is GutenbergCatalog) {
      val linkedBooks = try { gutenberg.byId(linkedId).map { it.copy(linkedSource = true) } }
        catch (error: java.util.concurrent.CancellationException) { throw error }
        catch (_: Exception) { emptyList() }
      if (linkedBooks.any(::suitable)) return BookLookupResult(linkedBooks)
    }

    // Fan out all configured sources concurrently so a stalled mirror never starves fast sources or Z-Library.
    val startedAtMs = System.nanoTime() / 1_000_000L
    val gutenbergFuture = lookupPool.submit<Pair<List<BookEdition>, String?>> { fetchGutenberg() }
    val randombookFuture = randombook?.let { catalog -> lookupPool.submit<ProviderOutcome> { queryProvider(catalog, request) } }
    val libgenFuture = lookupPool.submit<ProviderOutcome> { queryProvider(libgen, request) }
    val welibFuture = welib?.let { catalog -> lookupPool.submit<ProviderOutcome> { queryProvider(catalog, request) } }
    val zlibraryFuture = zlibrary?.let { catalog -> lookupPool.submit<ProviderOutcome> { queryProvider(catalog, request) } }

    var publicBooks: List<BookEdition> = emptyList()
    var warning: String? = null
    val randombookOut: ProviderOutcome?
    val zlibraryOut: ProviderOutcome?
    val welibOut: ProviderOutcome?
    val libgenOut: ProviderOutcome

    fun elapsedMs(): Long = (System.nanoTime() / 1_000_000L) - startedAtMs
    fun remainingMs(budgetMs: Long, minMs: Long): Long = (budgetMs - elapsedMs()).coerceAtLeast(minMs)

    try {
      // Await fast direct sources first (Randombook JSON API + Gutenberg OPDS).
      randombookOut = randombookFuture?.let { awaitOutcome(it, remainingMs(10_000L, 4_000L)) }
      val pgPair = try {
        gutenbergFuture.get(remainingMs(10_000L, 1_500L), java.util.concurrent.TimeUnit.MILLISECONDS)
      } catch (_: java.util.concurrent.TimeoutException) {
        gutenbergFuture.cancel(true)
        emptyList<BookEdition>() to "Project Gutenberg timed out."
      } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        throw java.util.concurrent.CancellationException("Book lookup cancelled.")
      } catch (exec: java.util.concurrent.ExecutionException) {
        val cause = exec.cause
        if (cause is java.util.concurrent.CancellationException) throw cause
        emptyList<BookEdition>() to "Project Gutenberg is unavailable."
      }
      publicBooks = pgPair.first
      warning = pgPair.second

      val hasFastResults = publicBooks.isNotEmpty() || !randombookOut?.result?.editions.isNullOrEmpty()
      // Await Z-Library & WeLib before a potentially stalled LibGen mirror so Z-Library is never starved.
      val secondaryBudgetMs = if (hasFastResults) 10_000L else 15_000L
      zlibraryOut = zlibraryFuture?.let { awaitOutcome(it, remainingMs(secondaryBudgetMs, if (hasFastResults) 1_500L else 5_000L)) }
      welibOut = welibFuture?.let { awaitOutcome(it, remainingMs(secondaryBudgetMs, if (hasFastResults) 1_500L else 3_000L)) }
      val hasAnyBeforeLibGen = hasFastResults ||
        !zlibraryOut?.result?.editions.isNullOrEmpty() ||
        !welibOut?.result?.editions.isNullOrEmpty()
      val libgenBudgetMs = if (hasAnyBeforeLibGen) 10_000L else 14_000L
      libgenOut = awaitOutcome(libgenFuture, remainingMs(libgenBudgetMs, if (hasAnyBeforeLibGen) 1_500L else 4_000L))
    } finally {
      gutenbergFuture.cancel(true)
      randombookFuture?.cancel(true)
      libgenFuture.cancel(true)
      welibFuture?.cancel(true)
      zlibraryFuture?.cancel(true)
    }

    fun outcomePrompt(provider: TextProvider, outcome: ProviderOutcome?): SiteAccessPrompt? {
      if (outcome == null) return null
      outcome.access?.let { return SiteAccessPrompt(provider, it.url, it.message) }
      outcome.result?.accessUrl?.let { url ->
        return SiteAccessPrompt(provider, url, outcome.result.message ?: "${provider.label} needs a browser check or login.")
      }
      return null
    }

    val allEditions = buildList {
      addAll(publicBooks)
      randombookOut?.result?.editions?.let(::addAll)
      libgenOut.result?.editions?.let(::addAll)
      welibOut?.result?.editions?.let(::addAll)
      zlibraryOut?.result?.editions?.let(::addAll)
    }
    val merged = BookSearch.rank(allEditions, request.query, request.title, request.author)

    val zlibraryPrompt = outcomePrompt(TextProvider.ZLIBRARY, zlibraryOut)
    val welibPrompt = outcomePrompt(TextProvider.WELIB, welibOut)
    val libgenPrompt = outcomePrompt(TextProvider.LIBGEN, libgenOut)
    val randombookPrompt = outcomePrompt(TextProvider.RANDOMBOOK, randombookOut)

    // Prioritize Z-Library ahead of WeLib/LibGen so the most reliable browser-access fallback comes first.
    val gatedPrompts = listOfNotNull(zlibraryPrompt, welibPrompt, libgenPrompt, randombookPrompt)

    // Preserve LibGen access recovery when Gutenberg returned partial results and no other direct/extra source returned editions.
    if (libgenPrompt != null &&
      randombookOut?.result?.editions.isNullOrEmpty() &&
      welibOut?.result?.editions.isNullOrEmpty() &&
      zlibraryOut?.result?.editions.isNullOrEmpty() &&
      merged.isNotEmpty()
    ) {
      val combined = listOfNotNull(warning, libgenPrompt.message).distinct().joinToString(" ").ifBlank { null }
      return BookLookupResult(merged, combined, libgenPrompt.url, complete = false, accessPrompts = gatedPrompts)
    }

    if (merged.isNotEmpty()) {
      // Unlocked sources are merged; keep Option B non-blocking while surfacing subtle unlock hints/prompts if gated.
      val libgenFailed = libgenOut.error != null
      val note = if (libgenFailed && libgenOut.result == null && randombookOut?.result?.editions.isNullOrEmpty()) {
        val sources = merged.map { it.provider.label }.distinct().joinToString(" / ")
        "LibGen is unavailable. Showing $sources results."
      } else {
        libgenOut.result?.message
      }
      val nonBlockingPrompts = listOfNotNull(zlibraryPrompt, welibPrompt, randombookPrompt)
      val gatedHint = if (nonBlockingPrompts.isNotEmpty()) {
        "${nonBlockingPrompts.joinToString(" / ") { it.provider.label }} need site verification — open below or select their tab."
      } else null
      return BookLookupResult(
        editions = merged,
        message = listOfNotNull(if (libgenFailed && randombookOut?.result?.editions.isNullOrEmpty()) warning else null, note, gatedHint)
          .distinct().joinToString(" ").ifBlank { null },
        accessUrl = null,
        complete = !(libgenFailed && randombookOut?.result?.editions.isNullOrEmpty()) && (libgenOut.result?.complete != false),
        accessPrompts = nonBlockingPrompts,
      )
    }

    // No editions found anywhere: ALWAYS surface gated sources (with Z-Library first),
    // and guarantee a Z-Library browser-search prompt if Z-Library is configured and did not cleanly return 0 results.
    val emptyPrompts = buildList {
      addAll(gatedPrompts)
      val zLibCleanEmpty = zlibraryOut?.result != null &&
        zlibraryOut.result.complete &&
        zlibraryOut.result.accessUrl == null &&
        zlibraryOut.result.editions.isEmpty()
      if (zlibrary != null && none { it.provider == TextProvider.ZLIBRARY } && !zLibCleanEmpty) {
        add(
          0,
          SiteAccessPrompt(
            provider = TextProvider.ZLIBRARY,
            url = ZLibraryClient.buildSearchUrl(request.query),
            message = "Open Z-Library in the in-app browser to search.",
          ),
        )
      }
    }

    if (emptyPrompts.isNotEmpty()) {
      val primary = emptyPrompts.first()
      val combined = listOfNotNull(
        warning,
        "No results loaded from direct sources. ${primary.message ?: "Open ${primary.provider.label} to search."}",
      ).distinct().joinToString(" ").ifBlank { null }
      return BookLookupResult(
        editions = emptyList(),
        message = combined,
        accessUrl = primary.url,
        complete = false,
        accessPrompts = emptyPrompts,
      )
    }

    val primaryError = randombookOut?.error ?: libgenOut.error ?: welibOut?.error ?: zlibraryOut?.error
    if (primaryError != null) {
      val pgPrefix = warning?.let { "$it " }.orEmpty()
      throw IOException("${pgPrefix}Book lookup failed: ${primaryError.message ?: "unavailable."}", primaryError)
    }

    val combinedMessage = listOfNotNull(warning, libgenOut.result?.message).distinct().joinToString(" ").ifBlank { null }
    return BookLookupResult(emptyList(), combinedMessage, complete = true)
  }

  override fun download(edition: BookEdition, renderedHtml: String?): Triple<ByteArray, String, String> = when (edition.provider) {
    TextProvider.RANDOMBOOK -> (randombook ?: throw IOException("Randombook is unavailable.")).download(edition, renderedHtml)
    TextProvider.GUTENBERG -> gutenberg.download(edition, null)
    TextProvider.LIBGEN -> libgen.download(edition, renderedHtml)
    TextProvider.WELIB -> (welib ?: throw IOException("WeLib is unavailable.")).download(edition, renderedHtml)
    TextProvider.ZLIBRARY -> (zlibrary ?: throw IOException("Z-Library is unavailable.")).download(edition, renderedHtml)
    TextProvider.ALL -> error("Choose a text edition first.")
  }

  private data class ProviderOutcome(
    val result: BookLookupResult? = null,
    val access: SiteAccessRequired? = null,
    val error: Exception? = null,
  )

  private fun queryProvider(catalog: BookCatalog, request: BookLookupRequest): ProviderOutcome = try {
    ProviderOutcome(result = catalog.lookup(request))
  } catch (access: SiteAccessRequired) {
    ProviderOutcome(access = access)
  } catch (error: Exception) {
    if (error is java.util.concurrent.CancellationException) throw error
    ProviderOutcome(error = error)
  }

  private fun awaitOutcome(
    future: java.util.concurrent.Future<ProviderOutcome>,
    timeoutMs: Long,
  ): ProviderOutcome = try {
    future.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
  } catch (_: java.util.concurrent.TimeoutException) {
    future.cancel(true)
    ProviderOutcome(error = IOException("Book catalog lookup timed out."))
  } catch (interrupted: InterruptedException) {
    Thread.currentThread().interrupt()
    throw java.util.concurrent.CancellationException("Book lookup cancelled.")
  } catch (exec: java.util.concurrent.ExecutionException) {
    val cause = exec.cause
    if (cause is java.util.concurrent.CancellationException) throw cause
    if (cause is SiteAccessRequired) ProviderOutcome(access = cause)
    else ProviderOutcome(error = cause as? Exception ?: IOException(cause?.message ?: "Lookup failed.", cause))
  }

  private companion object {
    val lookupPool: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newCachedThreadPool { task ->
      Thread(task, "book-catalog-lookup").apply { isDaemon = true }
    }
  }
}
