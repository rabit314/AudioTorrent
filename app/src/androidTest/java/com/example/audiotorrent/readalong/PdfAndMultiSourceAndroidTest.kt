package com.example.audiotorrent.readalong

import android.content.Context
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.core.app.ApplicationProvider
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.lyrics.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.UUID

class PdfAndMultiSourceAndroidTest {
  private val context: Context get() = ApplicationProvider.getApplicationContext()

  @Test fun androidPdfBoxExtractsRealPdfIntoReadAlongRepository() = runBlocking {
    val pdfBytes = ByteArrayOutputStream().use { out ->
      val doc = PdfDocument()
      val paint = Paint().apply { textSize = 12f }
      val page1 = doc.startPage(PdfDocument.PageInfo.Builder(400, 600, 1).create())
      page1.canvas.drawText("Chapter 1", 40f, 60f, paint)
      page1.canvas.drawText("Call me Ishmael. Some years ago having little money in my purse.", 40f, 90f, paint)
      doc.finishPage(page1)

      val page2 = doc.startPage(PdfDocument.PageInfo.Builder(400, 600, 2).create())
      page2.canvas.drawText("Chapter 2", 40f, 60f, paint)
      page2.canvas.drawText("I stuffed a shirt or two into my old carpet bag and started for Cape Horn.", 40f, 90f, paint)
      doc.finishPage(page2)

      doc.writeTo(out)
      doc.close()
      out.toByteArray()
    }

    val dbName = "pdf-import-${UUID.randomUUID()}.db"
    val db = TorrentDatabase(context, dbName)
    val repo = ReadAlongRepository(context, ReadAlongStore(db), AudioWindowDecoder { error("No audio needed") })
    val track = ReadAlongTrack("pdf-hash", 0)
    try {
      withContext(Dispatchers.Main) {
        repo.activate(track)
        repo.importBytes(pdfBytes, "Moby Dick.pdf", "application/pdf", setOf(0))
      }
      withTimeout(15_000) { repo.state.first { it.phase == ReadAlongPhase.READY } }
      val state = repo.state.value
      assertEquals("Moby Dick", state.title)
      assertTrue(state.lines.any { it.text.contains("Ishmael", ignoreCase = true) })
      assertTrue(state.lines.any { it.text.contains("carpet", ignoreCase = true) })
    } finally {
      withContext(Dispatchers.Main) { repo.close() }
      db.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test fun renderedLibGenWeLibAndZLibraryPagesPopulateEditionsCleanly() = runBlocking {
    val dbName = "rendered-sources-${UUID.randomUUID()}.db"
    val db = TorrentDatabase(context, dbName)
    val accessCatalog = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = emptyList()
      override fun lookup(request: BookLookupRequest): BookLookupResult = when (request.provider) {
        TextProvider.LIBGEN -> throw SiteAccessRequired("https://libgen.li/index.php?req=${request.query}")
        TextProvider.WELIB -> throw SiteAccessRequired("https://welib.gl/search?q=${request.query}")
        TextProvider.ZLIBRARY -> throw SiteAccessRequired("https://z-lib.gd/s/${request.query}")
        else -> BookLookupResult(emptyList())
      }
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val repo = ReadAlongRepository(context, ReadAlongStore(db), AudioWindowDecoder { error("unused") }, library = accessCatalog)
    val track = ReadAlongTrack("rendered-sources", 0)
    try {
      withContext(Dispatchers.Main) {
        repo.activate(track)
        repo.searchBooks("Moby Dick", provider = TextProvider.LIBGEN)
      }
      withTimeout(5000) { repo.state.first { it.accessUrl?.contains("libgen.li") == true } }
      assertEquals(0L, repo.state.value.interactiveAccessNonce)

      val libGenHtml = """
        <table id="tablelibgen"><tbody><tr>
          <td><a href="edition.php?id=1">Moby-Dick</a></td>
          <td>Herman Melville</td><td></td><td>1851</td><td>English</td><td>500</td><td>1.5 MB</td><td>epub</td>
          <td><a href="/ads.php?md5=024c0b8c27b919a25be0b9303f050405">1</a></td>
        </tr></tbody></table>
      """.trimIndent()
      withContext(Dispatchers.Main) { repo.resumeSiteAccess(libGenHtml, "https://libgen.li/index.php?req=Moby+Dick", track) }
      assertEquals(TextProvider.LIBGEN, repo.state.value.editions.single().provider)
      assertEquals("EPUB", repo.state.value.editions.single().format)
      assertNull(repo.state.value.accessUrl)

      withContext(Dispatchers.Main) { repo.searchBooks("Dune", provider = TextProvider.WELIB) }
      withTimeout(5000) { repo.state.first { it.accessUrl?.contains("welib.gl") == true } }
      assertEquals(1L, repo.state.value.interactiveAccessNonce)

      val welibHtml = """
        <div id="aarecord-list"><div class="book-card">
          <a href="/md5/3ae38c27d442b465abab58796dc4f4fb"><h3>Dune</h3></a>
          <a href="/search?q=Frank+Herbert">Frank Herbert</a>
          <div class="mb-1"><span>English</span><span class="uppercase">EPUB</span><span>2 MB</span></div>
        </div></div>
      """.trimIndent()
      withContext(Dispatchers.Main) { repo.resumeSiteAccess(welibHtml, "https://welib.gl/search?q=Dune", track) }
      assertEquals(TextProvider.WELIB, repo.state.value.editions.single().provider)
      assertEquals("Dune", repo.state.value.editions.single().title)
      assertNull(repo.state.value.accessUrl)

      withContext(Dispatchers.Main) { repo.searchBooks("Dune", provider = TextProvider.ZLIBRARY) }
      withTimeout(5000) { repo.state.first { it.accessUrl?.contains("z-lib.gd") == true } }
      assertEquals(2L, repo.state.value.interactiveAccessNonce)

      val zLibHtml = """
        <z-bookcard href="/book/123/abc/dune.html" title="Dune" author="Frank Herbert" language="English" extension="epub" filesize="1.8 MB"></z-bookcard>
      """.trimIndent()
      withContext(Dispatchers.Main) { repo.resumeSiteAccess(zLibHtml, "https://z-lib.gd/s/Dune", track) }
      assertEquals(TextProvider.ZLIBRARY, repo.state.value.editions.single().provider)
      assertEquals("https://z-lib.gd/book/123/abc/dune.html", repo.state.value.editions.single().url)
      assertNull(repo.state.value.accessUrl)
    } finally {
      withContext(Dispatchers.Main) { repo.close() }
      db.close()
      context.deleteDatabase(dbName)
    }
  }
}
