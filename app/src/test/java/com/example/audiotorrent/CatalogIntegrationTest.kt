package com.example.audiotorrent

import com.example.audiotorrent.data.*
import com.example.audiotorrent.data.audiobookbay.*
import com.example.audiotorrent.data.catalog.*
import com.example.audiotorrent.data.lyrics.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogIntegrationTest {
  private fun audio(source: AudioBookSource, id: String = "1", title: String = "Public Book") =
    AudioBookItem(title, "Test Author", "https://example.org/$id", source = source, providerId = id)
  private val identity = BookIdentity("Public Book", "Test Author")
  private fun edition(id: String = "1", provider: TextProvider = TextProvider.GUTENBERG) =
    BookEdition(identity.title, identity.author, "en", "EPUB", null, "https://www.gutenberg.org/ebooks/$id", provider = provider, providerId = id)
  private fun catalog(books: List<BookEdition>, download: String = "data") = object : BookCatalog {
    override fun search(query: String) = books
    override fun download(edition: BookEdition, renderedHtml: String?) = Triple(download.toByteArray(), "test.epub", "application/epub+zip")
  }

  @Test fun librivoxPublishesWithoutWaitingForBayAndSurvivesItsFailure() = runTest {
    val gate = CompletableDeferred<Unit>()
    val search = AudioCatalogSearch(this) { source, _, _ ->
      when (source) {
        AudioBookSource.AUDIOBOOKBAY -> { gate.await(); throw IOException("offline") }
        AudioBookSource.LIBRIVOX -> AudioCatalogPage(listOf(audio(source)), false)
        AudioBookSource.HDAUDIOBOOKS -> AudioCatalogPage(emptyList(), false)
      }
    }
    search.search("Public Book"); runCurrent()
    assertEquals(AudioBookSource.LIBRIVOX, search.state.value.books.single().source)
    assertEquals(setOf(AudioBookSource.AUDIOBOOKBAY), search.state.value.loading)
    gate.complete(Unit); runCurrent()
    assertEquals(1, search.state.value.books.size)
    assertTrue(search.state.value.errors.containsKey(AudioBookSource.AUDIOBOOKBAY))
  }
  @Test fun emptyBayDoesNotPreventLibrivoxAndPaginationIsIndependent() = runTest {
    val calls = mutableListOf<Pair<AudioBookSource, Int>>()
    val search = AudioCatalogSearch(this) { source, _, page ->
      calls += source to page
      when (source) {
        AudioBookSource.LIBRIVOX -> AudioCatalogPage(listOf(audio(source, page.toString())), page == 1)
        else -> AudioCatalogPage(emptyList(), false)
      }
    }
    search.search("Public Book"); runCurrent(); search.more(); runCurrent()
    assertEquals(2, search.state.value.books.size)
    assertEquals(1, calls.count { it.first == AudioBookSource.AUDIOBOOKBAY })
    assertEquals(listOf(1, 2), calls.filter { it.first == AudioBookSource.LIBRIVOX }.map { it.second })
  }
  @Test fun obsoleteSearchCannotReplaceNewQueryEvenWhenLoaderIgnoresCancellation() = runTest {
    val gate = CompletableDeferred<Unit>()
    val search = AudioCatalogSearch(this) { source, query, _ ->
      if (query == "old") withContext(NonCancellable) { gate.await() }
      AudioCatalogPage(listOf(audio(source, query, query)), false)
    }
    search.search("old", AudioBookSource.LIBRIVOX); runCurrent()
    search.search("new", AudioBookSource.LIBRIVOX); runCurrent()
    gate.complete(Unit); runCurrent()
    assertEquals("new", search.state.value.books.single().title)
    assertEquals("new", search.state.value.query)
  }
  @Test fun retryOnlyRepeatsFailedSourcePage() = runTest {
    var calls = 0
    val search = AudioCatalogSearch(this) { source, _, page ->
      if (source == AudioBookSource.LIBRIVOX && ++calls == 1) throw IOException("temporary")
      AudioCatalogPage(listOf(audio(source, page.toString())), false)
    }
    search.search("book"); runCurrent(); search.retry(AudioBookSource.LIBRIVOX); runCurrent()
    assertEquals(2, calls)
    assertEquals(AudioBookSource.entries.size, search.state.value.books.size)
    assertTrue(search.state.value.errors.isEmpty())
  }
  @Test fun providerIdsDoNotCollapseDifferentRecordingsOrSources() {
    assertEquals(3, AudiobookCatalog.rank(listOf(audio(AudioBookSource.LIBRIVOX), audio(AudioBookSource.AUDIOBOOKBAY),
      audio(AudioBookSource.LIBRIVOX, "2"), audio(AudioBookSource.LIBRIVOX)), "Public Book").size)
  }
  @Test fun manifestUsesSectionOrderAndPreservesRealIndicesWhileExcludingOtherEncodings() {
    val manifest = CatalogBook("1", "Book", "Author", chapters = listOf(CatalogChapter("second_64kb.mp3", "Two"), CatalogChapter("first_64kb.mp3", "One")))
      .resolve(listOf(7 to "root/first_64kb.mp3", 3 to "root/first_128kb.mp3", 9 to "root/second_64kb.mp3"))
    val files = listOf(AudioFile(7, "first_64kb.mp3", "first", 10, 10, true), AudioFile(3, "first_128kb.mp3", "duplicate", 20, 0, true),
      AudioFile(9, "second_64kb.mp3", "second", 10, 10, true))
    val torrent = TorrentUi("hash", "root", "ready", 1f, 0, 0, 0, 0, 20, 20, true, files, catalogBook = manifest)
    assertEquals(listOf(9, 7), torrent.audioFiles.map { it.index })
    assertEquals(listOf("Two", "One"), torrent.audioFiles.map { it.displayTitle })
    assertTrue(torrent.isFullyDownloaded)
  }
  @Test fun missingAmbiguousAndDuplicateChaptersAreRejected() {
    val book = CatalogBook("1", "Book", "Author", chapters = listOf(CatalogChapter("one.mp3", "One")))
    for ((candidate, files) in listOf(book to emptyList(), book to listOf(1 to "a/one.mp3", 2 to "b/one.mp3"),
      book.copy(chapters = book.chapters + book.chapters) to listOf(1 to "one.mp3"))) {
      assertThrows(IllegalArgumentException::class.java) { candidate.resolve(files) }
    }
    assertEquals("a+b c.mp3", CatalogBook.fileName("https://archive.org/download/id/a+b%20c.mp3"))
  }
  @Test fun opdsNavigationAndAcquisitionMetadataAreParsedWithoutTreatingFormatsAsEditions() {
    val navigation = """<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>https://www.gutenberg.org/ebooks/1342.opds</id><title>Pride and Prejudice</title><content>Jane Austen</content></entry></feed>"""
    val first = GutenbergClient.parseSearch(navigation).single()
    assertEquals("1342", first.providerId); assertEquals("Jane Austen", first.author); assertNull(first.downloadUrl)
    val entry = """<entry><id>urn:gutenberg:1342:2</id><title>Pride and Prejudice</title><author><name>Austen, Jane</name></author><rights>Public domain in the USA.</rights><dcterms:language>en</dcterms:language><link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/ebooks/1342.epub.noimages" /></entry>"""
    val details = GutenbergClient.parseDetails("""<feed xmlns:dcterms="http://purl.org/dc/terms/">$entry$entry</feed>""", "1342")
    assertEquals(1, details.size); assertEquals("en", details.single().language)
    assertEquals("https://www.gutenberg.org/ebooks/1342.epub.noimages", details.single().downloadUrl)
    assertEquals("1342", GutenbergClient.bookId("http://www.gutenberg.org/etext/1342"))
    assertEquals("1342", GutenbergClient.bookId("https://www.gutenberg.org/cache/epub/1342/pg1342-images.html"))
    assertEquals("1342", GutenbergClient.bookId("https://www.gutenberg.org/files/1342/1342-h/1342-h.htm"))
    assertNull(GutenbergClient.bookId("https://www.gutenberg.org.evil.test/ebooks/1342"))
    assertNull(GutenbergClient.bookId("https://user@www.gutenberg.org/ebooks/1342"))
  }
  @Test fun linkedGutenbergEditionAvoidsLibGenSearchAndDownloadRoutesByProvider() {
    var requested: String? = null
    val pg = object : GutenbergCatalog {
      override fun byId(id: String): List<BookEdition> { requested = id; return listOf(edition(id)) }
      override fun search(query: String): List<BookEdition> = error("Linked edition should be resolved directly")
      override fun download(edition: BookEdition, renderedHtml: String?) = Triple("pg".toByteArray(), "pg.epub", "application/epub+zip")
    }
    val client = GutenbergFirstCatalog(pg, catalog(emptyList(), "libgen"))
    val selected = client.lookup(BookLookupRequest(identity.query, identity.title, identity.author, "https://www.gutenberg.org/ebooks/1342")).editions.single()
    assertEquals("1342", requested); assertTrue(selected.linkedSource)
    assertEquals("pg", client.download(selected).first.toString(Charsets.UTF_8))
    assertEquals("libgen", client.download(edition(provider = TextProvider.LIBGEN)).first.toString(Charsets.UTF_8))
  }
  @Test fun gutenbergFirstLibGenAndAccessRecoveryRetainPublicResults() {
    val unrelated = edition().copy(title = "Another Book")
    val access = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = throw SiteAccessRequired("https://libgen.li/index.php?req=book")
      override fun download(edition: BookEdition, renderedHtml: String?): Triple<ByteArray, String, String> = error("unused")
    }
    val client = GutenbergFirstCatalog(catalog(listOf(unrelated)), access)
    val result = client.lookup(BookLookupRequest(identity.query, identity.title, identity.author))
    assertEquals(listOf(unrelated), result.editions); assertNotNull(result.accessUrl); assertFalse(result.complete)
    val offline = object : BookCatalog by catalog(emptyList()) { override fun search(query: String): List<BookEdition> = throw IOException("offline") }
    assertEquals(TextProvider.LIBGEN, GutenbergFirstCatalog(offline, catalog(listOf(edition(provider = TextProvider.LIBGEN))))
      .lookup(BookLookupRequest(identity.title)).editions.single().provider)
  }
  @Test fun wrongAuthorDoesNotBlockLibGenAndManualProviderFilterIsRespected() {
    val lg = edition("lg", TextProvider.LIBGEN)
    val client = GutenbergFirstCatalog(catalog(listOf(edition().copy(author = "Different Author"))), catalog(listOf(lg)))
    assertEquals(lg, client.lookup(BookLookupRequest(identity.query, identity.title, identity.author)).editions.first())
    assertEquals(TextProvider.GUTENBERG, client.lookup(BookLookupRequest(identity.query, identity.title, identity.author,
      provider = TextProvider.GUTENBERG)).editions.single().provider)
    assertEquals(listOf(lg), client.lookup(BookLookupRequest(identity.query, provider = TextProvider.LIBGEN)).editions)
  }
  @Test fun unavailableLinkedBookStillTriesGutenbergSearchBeforeLibGen() {
    var searched = false
    val pg = object : GutenbergCatalog {
      override fun byId(id: String): List<BookEdition> = throw IOException("Not found")
      override fun search(query: String): List<BookEdition> { searched = true; return listOf(edition()) }
      override fun download(edition: BookEdition, renderedHtml: String?): Triple<ByteArray, String, String> = error("unused")
    }
    val client = GutenbergFirstCatalog(pg, object : BookCatalog by catalog(emptyList()) {
      override fun search(query: String): List<BookEdition> = error("Gutenberg search should succeed first")
    })
    assertEquals(edition(), client.lookup(BookLookupRequest(identity.query, identity.title, identity.author,
      "https://www.gutenberg.org/ebooks/999999")).editions.single())
    assertTrue(searched)
  }
  @Test fun cancellingPublicHttpRequestCancelsTheActualOkHttpCall() = runBlocking {
    val entered = CountDownLatch(1); val cancelled = CountDownLatch(1)
    val transport = OkHttpClient.Builder().addInterceptor { chain ->
      entered.countDown()
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
      while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
      if (chain.call().isCanceled()) cancelled.countDown()
      throw IOException("Cancelled fixture; no network is used")
    }.build()
    try {
      val client = PublicCatalogHttp(setOf("gutenberg.org"), transport)
      val request = launch { client.bytesAsync("https://www.gutenberg.org/fixture") }
      yield()
      assertTrue(withContext(Dispatchers.IO) { entered.await(3, TimeUnit.SECONDS) })
      request.cancelAndJoin()
      assertTrue(withContext(Dispatchers.IO) { cancelled.await(3, TimeUnit.SECONDS) })
    } finally { transport.dispatcher.executorService.shutdownNow(); transport.connectionPool.evictAll() }
  }
  @Test fun librivox404MeansNoResultsRatherThanAnUnavailableSource() = runBlocking {
    val transport = OkHttpClient.Builder().addInterceptor { chain ->
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("Not Found").body("{}".toResponseBody()).build()
    }.build()
    try {
      val client = LibriVoxClient(PublicCatalogHttp(setOf("librivox.org"), transport))
      val page = client.page("Nonexistent Book", 1)
      assertTrue(page.books.isEmpty()); assertFalse(page.hasMore)
    } finally { transport.dispatcher.executorService.shutdownNow(); transport.connectionPool.evictAll() }
  }
  @Test fun authorNamesAndMixedTitleAuthorQueriesUseAllTerms() {
    assertEquals("Austen", LibriVoxClient.authorQuery("Jane Austen"))
    assertEquals("Austen", LibriVoxClient.authorQuery("Austen, Jane"))
    val book = audio(AudioBookSource.LIBRIVOX, title = "Pride and Prejudice").copy(author = "Jane Austen")
    assertTrue(LibriVoxClient.matches(book, "Jane Austen"))
    assertTrue(LibriVoxClient.matches(book, "Pride Prejudice Jane Austen"))
    assertFalse(LibriVoxClient.matches(book, "Pride Dickens"))

    // Initial-run normalization ("HG Wells" <-> "H. G. Wells")
    val wells = audio(AudioBookSource.LIBRIVOX, title = "The War of the Worlds").copy(author = "H. G. Wells")
    assertTrue(LibriVoxClient.matches(wells, "HG Wells"))
    assertTrue(LibriVoxClient.matches(wells, "War of the Worlds HG Wells"))
    assertTrue(LibriVoxClient.matches(wells.copy(author = "HG Wells"), "H. G. Wells"))
  }

  @Test fun librivoxMultiWordAuthorPlusTitleFallbackQueriesBothTitleAndAuthor() = runBlocking {
    val queriedParams = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    val transport = OkHttpClient.Builder().addInterceptor { chain ->
      val url = chain.request().url
      url.queryParameter("author")?.let { queriedParams += "author" to it.lowercase() }
      url.queryParameter("title")?.let { queriedParams += "title" to it.lowercase() }
      Response.Builder()
        .request(chain.request())
        .protocol(Protocol.HTTP_1_1)
        .code(404)
        .message("Not Found")
        .body("{}".toResponseBody())
        .build()
    }.build()
    try {
      val client = LibriVoxClient(PublicCatalogHttp(setOf("librivox.org"), transport))
      client.page("Jane Austen Pride", 1)
      // Primary attempts: title="^jane austen pride", author="pride"
      // Fallback attempts: both ^title & author for top 2 longest words ("austen", "pride")
      assertTrue("Expected fallback author=austen query, got $queriedParams", ("author" to "austen") in queriedParams)
      assertTrue("Expected fallback title=^pride query, got $queriedParams", ("title" to "^pride") in queriedParams)
      val prideBook = audio(AudioBookSource.LIBRIVOX, title = "Pride and Prejudice").copy(author = "Jane Austen")
      assertTrue(LibriVoxClient.matches(prideBook, "Jane Austen Pride"))
    } finally {
      transport.dispatcher.executorService.shutdownNow()
      transport.connectionPool.evictAll()
    }
  }

  @Test fun librivoxPrefixAndLeadingArticleQueriesRecoverSubtitledAndArticleTitles() = runBlocking {
    val queriedTitles = java.util.Collections.synchronizedList(mutableListOf<String>())
    val transport = OkHttpClient.Builder().addInterceptor { chain ->
      val titleParam = chain.request().url.queryParameter("title")
      if (titleParam != null) queriedTitles += titleParam.lowercase()
      Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("Not Found").body("{}".toResponseBody()).build()
    }.build()
    try {
      val client = LibriVoxClient(PublicCatalogHttp(setOf("librivox.org"), transport))
      client.page("\"The Adventures of Sherlock Holmes\"", 1)
      assertTrue("Expected ^the adventures... query, got $queriedTitles", "^the adventures of sherlock holmes" in queriedTitles)
      assertTrue("Expected stripped article ^adventures... query, got $queriedTitles", "^adventures of sherlock holmes" in queriedTitles)
      assertEquals("Adventures of Sherlock Holmes", LibriVoxClient.stripLeadingArticle("The Adventures of Sherlock Holmes"))
      assertNull(LibriVoxClient.stripLeadingArticle("Frankenstein"))
      val sherlock = audio(AudioBookSource.LIBRIVOX, title = "Adventures of Sherlock Holmes").copy(author = "Arthur Conan Doyle")
      assertTrue(LibriVoxClient.matches(sherlock, "Adventures of Sherlock Holmes"))
    } finally {
      transport.dispatcher.executorService.shutdownNow()
      transport.connectionPool.evictAll()
    }
  }

  @Test fun catalogSearchAdvancesFromResolvedPageAndRankingPrioritizesPhraseAndAllWords() = runTest {
    val requestedPages = mutableListOf<Int>()
    val search = AudioCatalogSearch(this) { source, _, page ->
      if (source == AudioBookSource.AUDIOBOOKBAY) {
        requestedPages += page
        when (page) {
          1 -> AudioCatalogPage(listOf(audio(source, "p1", "Ciaphas Cain - Vainglorious")), hasMore = true, resolvedPage = 1)
          2 -> AudioCatalogPage(listOf(audio(source, "p3", "Ciaphas Cain: The Anthology")), hasMore = true, resolvedPage = 3)
          else -> AudioCatalogPage(listOf(audio(source, "p$page", "Other Book")), hasMore = false, resolvedPage = page)
        }
      } else {
        AudioCatalogPage(emptyList(), false)
      }
    }
    search.search("Ciaphas Cain anthology", AudioBookSource.AUDIOBOOKBAY); runCurrent()
    search.more(); runCurrent()
    search.more(); runCurrent()

    assertEquals(listOf(1, 2, 4), requestedPages)
    assertEquals("p3", search.state.value.books.first().providerId)

    val keywordMatch = AudioBookItem(
      title = "The Greater Good",
      author = "Sandy Mitchell",
      detailUrl = "https://audiobookbay.lu/abss/greater-good/",
      source = AudioBookSource.AUDIOBOOKBAY,
      providerId = "/abss/greater-good",
      searchText = "Ciaphas Cain Warhammer 40k",
    )
    val phraseMatch = AudioBookItem(
      title = "Ciaphas Cain: The Anthology - Sandy Mitchell",
      author = "Sandy Mitchell",
      detailUrl = "https://audiobookbay.lu/abss/anthology/",
      source = AudioBookSource.AUDIOBOOKBAY,
      providerId = "/abss/anthology",
      searchText = "Warhammer 40k",
    )
    val ranked = AudiobookCatalog.rank(listOf(keywordMatch, phraseMatch), "Ciaphas Cain anthology")
    assertEquals(phraseMatch.providerId, ranked.first().providerId)
  }

  @Test fun gutenberg503ReportsMaintenanceAndChallengePagesRequestSiteAccess() {
    assertTrue(CatalogHttpHelpers.isChallengeHtml(503, "<html><title>Checking your browser ...</title><script>document.cookie='c_token=abc';</script></html>"))
    assertTrue(CatalogHttpHelpers.isChallengeHtml(513, "<html><title>Verifying your browser</title></html>"))
    assertFalse(CatalogHttpHelpers.isChallengeHtml(200, "<html><title>Search results</title><body>Books</body></html>"))
    assertTrue(CatalogHttpHelpers.isChallengeTitle("Verify you are human by completing the action below."))

    val transport = OkHttpClient.Builder().addInterceptor { chain ->
      Response.Builder()
        .request(chain.request())
        .protocol(Protocol.HTTP_1_1)
        .code(503)
        .message("Service Unavailable")
        .body("<html><title>Temporarily Down for Maintenance</title></html>".toResponseBody())
        .build()
    }.build()
    try {
      val pgHttp = PublicCatalogHttp(setOf("gutenberg.org"), transport)
      val thrown = try {
        pgHttp.text("https://www.gutenberg.org/ebooks/search.opds/?query=test")
        null
      } catch (e: CatalogHttpException) {
        e
      }
      assertNotNull(thrown)
      assertEquals(503, thrown!!.status)
      assertTrue(thrown.message?.contains("maintenance", ignoreCase = true) == true)

      val pg = object : GutenbergCatalog {
        override fun byId(id: String): List<BookEdition> = emptyList()
        override fun search(query: String): List<BookEdition> = throw thrown
        override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
      }
      val libgen = object : BookCatalog {
        override fun search(query: String): List<BookEdition> = throw SiteAccessRequired(LibGenClient.BASE)
        override fun download(edition: BookEdition, renderedHtml: String?): Triple<ByteArray, String, String> = error("unused")
      }
      val outcome = GutenbergFirstCatalog(pg, libgen).lookup(BookLookupRequest(identity.query, identity.title, identity.author))
      assertTrue(outcome.editions.isEmpty())
      assertFalse(outcome.complete)
      assertEquals(LibGenClient.BASE, outcome.accessUrl)
      assertTrue(outcome.message?.contains("Gutenberg", ignoreCase = true) == true)
    } finally {
      transport.dispatcher.executorService.shutdownNow()
      transport.connectionPool.evictAll()
    }
  }
}
