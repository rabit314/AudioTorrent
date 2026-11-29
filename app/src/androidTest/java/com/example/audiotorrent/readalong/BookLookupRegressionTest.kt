package com.example.audiotorrent.readalong

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.lyrics.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.Collections

class BookLookupRegressionTest {
  private val context: Context get() = ApplicationProvider.getApplicationContext()
  private val exact = BookEdition(
    "The Golden Spruce",
    "John Vaillant",
    "English",
    "EPUB",
    null,
    "https://libgen.li/ads.php?md5=0123456789abcdef0123456789abcdef",
    provider = TextProvider.LIBGEN,
    providerId = "0123456789abcdef0123456789abcdef",
  )

  @Test fun titleFallbackIsBoundedCachedAndRenderedResultsShareRanking() = runBlocking {
    val name = "lookup-plan-${UUID.randomUUID()}.db"
    val db = TorrentDatabase(context, name)
    val queries = Collections.synchronizedList(mutableListOf<String>())
    var challenge = false
    val catalog = object : BookCatalog {
      override fun search(query: String): List<BookEdition> {
        queries += query
        if (challenge) throw SiteAccessRequired("https://libgen.li/index.php?req=$query")
        return if (query == exact.title) listOf(
          exact.copy(title = "The Golden Spruce Workbook", url = "https://libgen.li/ads.php?md5=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", providerId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),
          exact,
        ) else emptyList()
      }
      override fun download(edition: BookEdition, renderedHtml: String?) = error("Never download from a search test")
    }
    val repo = ReadAlongRepository(context, ReadAlongStore(db), AudioWindowDecoder { error("Unused") }, library = catalog)
    val track = ReadAlongTrack("lookup", 0)
    try {
      withContext(Dispatchers.Main) { repo.activate(track) }
      withTimeout(5000) { repo.state.first { it.phase == ReadAlongPhase.EMPTY } }
      withContext(Dispatchers.Main) { repo.searchBooks("The Golden Spruce John Vaillant", title = exact.title, author = exact.author) }
      withTimeout(5000) { repo.state.first { !it.searching && it.editions.isNotEmpty() } }
      assertEquals(listOf("The Golden Spruce John Vaillant", "The Golden Spruce"), queries.toList())
      assertEquals(exact, repo.state.value.editions.first())
      withContext(Dispatchers.Main) { repo.searchBooks("The Golden Spruce John Vaillant", title = exact.title, author = exact.author) }
      assertEquals(2, queries.size)
      challenge = true
      withContext(Dispatchers.Main) { repo.searchBooks("The Golden Spruce John Vaillant", force = true, title = exact.title, author = exact.author) }
      withTimeout(5000) { repo.state.first { it.accessUrl != null } }
      val html = """
        <table id="tablelibgen"><tbody>
          <tr>
            <td><a href="edition.php?id=2">The Golden Spruce Workbook</a></td>
            <td>Other</td><td></td><td>2020</td><td>English</td><td>100</td><td>1 MB</td><td>epub</td>
            <td><a href="/ads.php?md5=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa">1</a></td>
          </tr>
          <tr>
            <td><a href="edition.php?id=1">The Golden Spruce</a></td>
            <td>John Vaillant</td><td></td><td>2005</td><td>English</td><td>240</td><td>1 MB</td><td>epub</td>
            <td><a href="/ads.php?md5=0123456789abcdef0123456789abcdef">1</a></td>
          </tr>
        </tbody></table>
      """.trimIndent()
      withContext(Dispatchers.Main) { repo.acceptRenderedSearch(html, LibGenClient.BASE, track) }
      assertEquals(exact.title, repo.state.value.editions.first().title)
      withContext(Dispatchers.Main) { repo.activate(track.copy(fileIndex = 2)); repo.acceptRenderedSearch(html, LibGenClient.BASE, track) }
      assertTrue(repo.state.value.editions.isEmpty())
    } finally { withContext(Dispatchers.Main) { repo.close() }; db.close(); context.deleteDatabase(name) }
  }

  @Test fun browserEmptyResultCanResumeTitleOnlyFallbackAndManualQueryDoesNotBroaden() = runBlocking {
    val name = "browser-fallback-${UUID.randomUUID()}.db"; val db = TorrentDatabase(context, name)
    val queries = Collections.synchronizedList(mutableListOf<String>())
    val catalog = object : BookCatalog {
      override fun search(query: String): List<BookEdition> {
        queries += query
        if (query.endsWith("John Vaillant")) throw SiteAccessRequired("https://libgen.li/index.php?req=query")
        return emptyList()
      }
      override fun download(edition: BookEdition, renderedHtml: String?) = error("Unused")
    }
    val repo = ReadAlongRepository(context, ReadAlongStore(db), AudioWindowDecoder { error("Unused") }, library = catalog)
    try {
      withContext(Dispatchers.Main) { repo.activate(ReadAlongTrack("browser", 0)) }
      withTimeout(5000) { repo.state.first { it.phase == ReadAlongPhase.EMPTY } }
      withContext(Dispatchers.Main) { repo.searchBooks("The Golden Spruce John Vaillant", title = exact.title, author = exact.author) }
      withTimeout(5000) { repo.state.first { it.accessUrl != null } }
      withContext(Dispatchers.Main) { repo.acceptRenderedSearch("<html>No matches</html>", LibGenClient.BASE) }
      withTimeout(5000) { repo.state.first { !it.searching && it.accessUrl == null } }
      assertEquals(listOf("The Golden Spruce John Vaillant", exact.title), queries.toList())
      withContext(Dispatchers.Main) { repo.searchBooks("manual phrase") }
      withTimeout(5000) { repo.state.first { !it.searching } }
      assertEquals(listOf("The Golden Spruce John Vaillant", exact.title, "manual phrase"), queries.toList())
    } finally { withContext(Dispatchers.Main) { repo.close() }; db.close(); context.deleteDatabase(name) }
  }

  @Test fun browserRecoveryForNewQueryCannotMergePreviousGutenbergResults() = runBlocking {
    val name = "provider-recovery-${UUID.randomUUID()}.db"; val db = TorrentDatabase(context, name)
    val old = exact.copy(title = "Old public book", provider = TextProvider.GUTENBERG, providerId = "1342", url = "https://www.gutenberg.org/ebooks/1342")
    val catalog = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = if (query == "old") listOf(old) else throw SiteAccessRequired("https://libgen.li/index.php?req=new")
      override fun download(edition: BookEdition, renderedHtml: String?) = error("Unused")
    }
    val repo = ReadAlongRepository(context, ReadAlongStore(db), AudioWindowDecoder { error("Unused") }, library = catalog)
    try {
      withContext(Dispatchers.Main) { repo.activate(ReadAlongTrack("provider-recovery", 0)) }
      withTimeout(5000) { repo.state.first { it.phase == ReadAlongPhase.EMPTY } }
      withContext(Dispatchers.Main) { repo.searchBooks("old") }
      withTimeout(5000) { repo.state.first { !it.searching && it.editions.isNotEmpty() } }
      withContext(Dispatchers.Main) { repo.searchBooks("new", provider = TextProvider.LIBGEN) }
      withTimeout(5000) { repo.state.first { it.accessUrl != null } }
      val newHtml = """
        <table id="tablelibgen"><tbody><tr>
          <td><a href="edition.php?id=99">New book</a></td>
          <td>Author</td><td></td><td>2021</td><td>English</td><td>200</td><td>1 MB</td><td>epub</td>
          <td><a href="/ads.php?md5=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb">1</a></td>
        </tr></tbody></table>
      """.trimIndent()
      withContext(Dispatchers.Main) { repo.acceptRenderedSearch(newHtml, LibGenClient.BASE) }
      assertEquals("New book", repo.state.value.editions.single().title)
      assertEquals(TextProvider.LIBGEN, repo.state.value.editions.single().provider)
    } finally { withContext(Dispatchers.Main) { repo.close() }; db.close(); context.deleteDatabase(name) }
  }

  @Test fun catalogIdentityPersistsWithoutChangingTorrentDatabaseVersion() {
    val hash = "test-${UUID.randomUUID()}"
    val metadata = BookCatalogMetadata(context)
    try {
      metadata.save(hash, "The Golden Spruce - John Vaillant")
      assertEquals("The Golden Spruce - John Vaillant", BookCatalogMetadata(context).title(hash))
    } finally { metadata.remove(hash) }
    assertNull(BookCatalogMetadata(context).title(hash))
  }

  @Test fun manualAccessUrlSurvivesViewSwitchAndIncompleteChallengeStaysInAccessState() = runBlocking {
    val name = "access-persist-${UUID.randomUUID()}.db"; val db = TorrentDatabase(context, name)
    val catalog = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = emptyList()
      override fun lookup(request: BookLookupRequest) = BookLookupResult(
        editions = emptyList(),
        message = "LibGen needs a browser access check.",
        accessUrl = "https://libgen.li/index.php?req=Public",
        complete = false,
      )
      override fun download(edition: BookEdition, renderedHtml: String?) = error("Unused")
    }
    val repo = ReadAlongRepository(context, ReadAlongStore(db), AudioWindowDecoder { error("Unused") }, library = catalog)
    val track = ReadAlongTrack("access-persist", 0)
    try {
      withContext(Dispatchers.Main) { repo.activate(track); repo.setVisible(true) }
      withTimeout(5000) { repo.state.first { it.phase == ReadAlongPhase.EMPTY } }
      withContext(Dispatchers.Main) { repo.searchBooks("Public Book Author Name", title = "Public Book", author = "Author Name") }
      withTimeout(5000) { repo.state.first { it.accessUrl == "https://libgen.li/index.php?req=Public" } }
      withContext(Dispatchers.Main) {
        repo.acceptRenderedSearch("<html><title>Checking your browser...</title></html>", "https://libgen.li/index.php?req=Public", track)
      }
      assertEquals("https://libgen.li/index.php?req=Public", repo.state.value.accessUrl)
      withContext(Dispatchers.Main) {
        repo.setVisible(false)
        repo.setVisible(true)
      }
      assertEquals("https://libgen.li/index.php?req=Public", repo.state.value.accessUrl)
    } finally { withContext(Dispatchers.Main) { repo.close() }; db.close(); context.deleteDatabase(name) }
  }
}
