package com.example.audiotorrent

import com.example.audiotorrent.data.lyrics.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MultiSourceAndPdfTest {

  @Test fun libgenParsesCoversAndFiltersOversizeAndUnsupportedFormats() {
    val html = """
      <table id="tablelibgen">
        <thead><tr><th>Title</th><th>Author(s)</th><th>Publisher</th><th>Year</th><th>Language</th><th>Pages</th><th>Size</th><th>Ext.</th><th>Mirrors</th></tr></thead>
        <tbody>
          <tr>
            <td><img src="/covers/123/a5347daf5676bb9344812b5dee5a760b_small.jpg"></td>
            <td><a href="edition.php?id=1">Moby Dick</a><br><i>9780142437247</i></td>
            <td>Herman Melville</td>
            <td>Penguin</td>
            <td>2003</td>
            <td>English</td>
            <td>720</td>
            <td><a href="/file.php?id=1">1.5 MB</a></td>
            <td>epub</td>
            <td><a href="/ads.php?md5=a5347daf5676bb9344812b5dee5a760b">1</a></td>
          </tr>
          <tr>
            <td><img src="/covers/456/00112233445566778899aabbccddeeff_small.jpg"></td>
            <td><a href="edition.php?id=2">Moby Dick PDF</a></td>
            <td>Herman Melville</td>
            <td>Dover</td>
            <td>1999</td>
            <td>English</td>
            <td>500</td>
            <td><a href="/file.php?id=2">3 MB</a></td>
            <td>pdf</td>
            <td><a href="/ads.php?md5=00112233445566778899aabbccddeeff">1</a></td>
          </tr>
          <tr>
            <td></td>
            <td><a href="edition.php?id=3">Oversize PDF</a></td>
            <td>Herman Melville</td>
            <td>Big</td>
            <td>2020</td>
            <td>English</td>
            <td>500</td>
            <td><a href="/file.php?id=3">121 MB</a></td>
            <td>pdf</td>
            <td><a href="/ads.php?md5=11111111111111111111111111111111">1</a></td>
          </tr>
          <tr>
            <td></td>
            <td><a href="edition.php?id=4">Comic CBR</a></td>
            <td>Someone</td>
            <td>Press</td>
            <td>2000</td>
            <td>English</td>
            <td>50</td>
            <td><a href="/file.php?id=4">14 MB</a></td>
            <td>cbr</td>
            <td><a href="/ads.php?md5=22222222222222222222222222222222">1</a></td>
          </tr>
        </tbody>
      </table>
    """.trimIndent()

    val results = LibGenClient.parseResults(html, "https://libgen.li/index.php?req=Moby+Dick")
    assertEquals(2, results.size)
    assertEquals(TextProvider.LIBGEN, results[0].provider)
    assertEquals("Moby Dick", results[0].title)
    assertEquals("Herman Melville", results[0].author)
    assertEquals("English", results[0].language)
    assertEquals("EPUB", results[0].format)
    assertEquals("978-0-14243-724-7", results[0].isbn)
    assertEquals("a5347daf5676bb9344812b5dee5a760b", results[0].providerId)
    assertEquals("https://libgen.li/ads.php?md5=a5347daf5676bb9344812b5dee5a760b", results[0].url)
    assertEquals("https://libgen.li/covers/123/a5347daf5676bb9344812b5dee5a760b_small.jpg", results[0].coverUrl)
    assertEquals(BookImport.parseSizeBytes("1.5 MB"), results[0].sizeBytes)
    assertEquals("PDF", results[1].format)
    assertEquals(BookImport.parseSizeBytes("3 MB"), results[1].sizeBytes)
  }

  @Test fun libgenParsesLiveTenColumnTableWithCoverHeaderCorrectly() {
    val html = """
      <table id="tablelibgen">
        <thead><tr>
          <th scope="col"></th>
          <th scope="col" class="first_col">ID Time add. Title Series</th>
          <th scope="col">Author(s)</th>
          <th scope="col">Publisher</th>
          <th scope="col">Year</th>
          <th scope="col">Language</th>
          <th scope="col">Pages</th>
          <th scope="col">Size</th>
          <th scope="col">Ext.</th>
          <th scope="col">Mirrors</th>
        </tr></thead>
        <tbody>
          <tr>
            <td><a href="edition.php?id=149658933"><img src="/covers/6117000/11e4dbb395b3dfe50af6a199375705c1_small.jpg"></a></td>
            <td><a href="edition.php?id=149658933">The Caves of Steel</a></td>
            <td>Isaac Asimov</td>
            <td></td>
            <td>2010</td>
            <td>English</td>
            <td>224</td>
            <td><a href="/file.php?id=106971511">281 kB</a></td>
            <td>epub</td>
            <td><a href="/ads.php?md5=11e4dbb395b3dfe50af6a199375705c1">1</a></td>
          </tr>
        </tbody>
      </table>
    """.trimIndent()

    val results = LibGenClient.parseResults(html, "https://libgen.li/index.php?req=Caves+of+Steel")
    assertEquals(1, results.size)
    val item = results.single()
    assertEquals("The Caves of Steel", item.title)
    assertEquals("Isaac Asimov", item.author)
    assertEquals("English", item.language)
    assertEquals("EPUB", item.format)
    assertEquals(BookImport.parseSizeBytes("281 kB"), item.sizeBytes)
    assertEquals("11e4dbb395b3dfe50af6a199375705c1", item.providerId)
  }

  @Test fun libgenExtractsGetLinkAndDetectsDbBusy500() {
    val adsHtml = """<table id="main"><tr><td><a href="get.php?md5=a5347daf5676bb9344812b5dee5a760b&key=KEY123"><h2>GET</h2></a></td></tr></table>"""
    assertEquals(
      "https://libgen.la/get.php?md5=a5347daf5676bb9344812b5dee5a760b&key=KEY123",
      LibGenClient.extractGetUrl(adsHtml, "https://libgen.la/ads.php?md5=a5347daf5676bb9344812b5dee5a760b"),
    )
    assertTrue(LibGenClient.isDbBusy(500, """<div class="alert">User 'libgen_get' has exceeded 'max_user_connections'</div>"""))
    assertFalse(LibGenClient.isDbBusy(200, "<html>OK</html>"))
  }

  @Test fun downloadBridgePreservesCaptureMetadataSafely() {
    val encoded = CatalogDownloadBridge.encode(
      downloadUrl = "https://cdn.example.com/dl?a=1&b=2",
      referer = "https://libgen.li/ads.php?md5=a5347daf5676bb9344812b5dee5a760b",
      userAgent = "CustomAgent/1.0",
      filename = "attachment; filename=\"moby.pdf\"",
      mimeType = "application/pdf",
    )
    assertTrue(CatalogDownloadBridge.isDownloadCapture(encoded))
    val parsed = CatalogDownloadBridge.parse(encoded)!!
    assertEquals("https://cdn.example.com/dl?a=1&b=2", parsed.url)
    assertEquals("https://libgen.li/ads.php?md5=a5347daf5676bb9344812b5dee5a760b", parsed.referer)
    assertEquals("CustomAgent/1.0", parsed.userAgent)
    assertEquals("application/pdf", parsed.mimeType)
  }

  @Test fun pdfCleanupDehyphenatesStripsRepeatedHeadersAndRejectsScannedPages() {
    val repeatedHeader = "Moby-Dick · Herman Melville"
    val pages = listOf(
      "$repeatedHeader\n\nChapter 1\nCall me Ishmael. Some years ago—never mind how long pre-\ncisely—having little money.\n\n1",
      "$repeatedHeader\n\nI thought I would sail about a little and see the wa-\ntery part of the world.\n\n2",
      "$repeatedHeader\n\nChapter 2\nThe carpet-bag had plenty of old clothes packed carefully inside.\n\n3",
    )
    val book = PdfTextCleanup.toBook(PdfExtraction("Moby-Dick", "Herman Melville", pages), "moby.pdf")
    assertEquals("Moby-Dick", book.title)
    assertEquals("Herman Melville", book.author)
    assertEquals(2, book.chapters.size)
    assertTrue(book.chapters[0].text.contains("precisely"))
    assertTrue(book.chapters[0].text.contains("watery"))
    assertFalse(book.chapters[0].text.contains(repeatedHeader))

    val scanned = PdfExtraction(null, null, listOf("", "  4  "))
    assertThrows(IllegalStateException::class.java) { PdfTextCleanup.toBook(scanned, "scan.pdf") }
  }

  @Test fun bookImportSupportsFb2XmlFb2ZipAndPluggedPdfExtractor() {
    val fb2 = """
      <?xml version="1.0" encoding="utf-8"?>
      <FictionBook>
        <description><title-info><book-title>Sample FB2</book-title><author><first-name>Jane</first-name><last-name>Doe</last-name></author></title-info></description>
        <body>
          <section><title><p>Opening</p></title><p>First sentence in chapter one.</p></section>
          <section><title><p>Second</p></title><p>Second sentence in chapter two.</p></section>
        </body>
        <body name="notes"><section><p>Footnote ignored</p></section></body>
      </FictionBook>
    """.trimIndent().toByteArray()

    assertEquals(TextSyncSource.NARRATION, BookImport.source(fb2, "sample.fb2", null))
    val fb2Book = BookImport.book(fb2, "sample.fb2")
    assertEquals("Sample FB2", fb2Book.title)
    assertEquals("Jane Doe", fb2Book.author)
    assertEquals(listOf("Opening", "Second"), fb2Book.chapters.map { it.title })

    val fb2Zip = ByteArrayOutputStream().also { out ->
      ZipOutputStream(out).use { zip ->
        zip.putNextEntry(ZipEntry("book.fb2"))
        zip.write(fb2)
        zip.closeEntry()
      }
    }.toByteArray()
    assertEquals(TextSyncSource.NARRATION, BookImport.source(fb2Zip, "sample.fb2.zip", "application/zip"))
    assertEquals("Sample FB2", BookImport.book(fb2Zip, "sample.fb2.zip").title)

    val previous = BookImport.pdfExtractor
    try {
      BookImport.pdfExtractor = PdfPageTextReader {
        PdfExtraction("Test PDF", "Author Name", listOf((1..25).joinToString(" ") { "word$it" }))
      }
      val pdfBytes = "%PDF-1.4\n1 0 obj\n".toByteArray()
      assertEquals(TextSyncSource.NARRATION, BookImport.source(pdfBytes, "book.pdf", "application/pdf"))
      val pdfBook = BookImport.book(pdfBytes, "book.pdf")
      assertEquals("Test PDF", pdfBook.title)
      assertEquals("Page 1", pdfBook.chapters.single().title)
    } finally {
      BookImport.pdfExtractor = previous
    }
  }

  @Test fun gutenbergFirstCatalogReturnsLibGenResultsWhenGutenbergIsUnavailable() {
    val failingPg = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = throw IllegalStateException("Gutenberg down")
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val libgenEdition = BookEdition("Test Book", "Test Author", "English", "PDF", null, "https://libgen.li/ads.php?md5=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", provider = TextProvider.LIBGEN, providerId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    val libgen = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = listOf(libgenEdition)
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val multi = GutenbergFirstCatalog(failingPg, libgen)
    val auto = multi.lookup(BookLookupRequest("Test Book Author", "Test Book", "Test Author"))
    assertEquals(listOf(libgenEdition), auto.editions)
    assertNull(auto.accessUrl)
    assertTrue(auto.complete)
  }

  @Test fun welibParsesCardsPreviewUrlsDownloadLinksAndCaptchaDetection() {
    val html = """
      <div id="aarecord-list">
        <div class="book-card">
          <div class="book-cover">
            <img data-src="/covers/dune.jpg" data-title="Dune" data-author="Frank Herbert">
          </div>
          <a href="/md5/3ae38c27d442b465abab58796dc4f4fb"><h3>Dune</h3></a>
          <a href="/search?q=Frank+Herbert">Frank Herbert</a>
          <div class="mb-1">
            <span>English</span>
            <span>1965</span>
            <span class="uppercase">PDF · EPUB</span>
            <span>2.4 MB</span>
          </div>
          <span>ISBN 9780441013593</span>
        </div>
        <div class="book-card">
          <a href="/md5/e9bfb5559cb2390d797f1cdde9db26cf"><h3>Dune Comic</h3></a>
          <div class="mb-1"><span class="uppercase">CBR</span><span>10 MB</span></div>
        </div>
        <div class="book-card">
          <a href="/md5/745363af2d7c7c226cdb266b05b0c1fb"><h3>Huge Scan</h3></a>
          <div class="mb-1"><span class="uppercase">PDF</span><span>150 MB</span></div>
        </div>
      </div>
    """.trimIndent()

    val results = WeLibClient.parseResults(html, "https://welib.gl/search?q=dune")
    assertEquals(1, results.size)
    val book = results.single()
    assertEquals(TextProvider.WELIB, book.provider)
    assertEquals("Dune", book.title)
    assertEquals("Frank Herbert", book.author)
    assertEquals("English", book.language)
    assertEquals("EPUB", book.format)
    assertEquals("978-0-44101-359-3", book.isbn)
    assertEquals("3ae38c27d442b465abab58796dc4f4fb", book.providerId)
    assertEquals("https://welib.gl/md5/3ae38c27d442b465abab58796dc4f4fb", book.url)
    assertEquals("https://welib.gl/covers/dune.jpg", book.coverUrl)
    assertEquals(BookImport.parseSizeBytes("2.4 MB"), book.sizeBytes)

    val detailHtml = """
      <span class="preview" data-book-url="/fast_preview/3ae38c27d442b465abab58796dc4f4fb/0/0?viewer=1">Read</span>
      <div id="md5-panel-downloads">
        <a href="/slow_download/convert/3ae38c27d442b465abab58796dc4f4fb">Convert</a>
        <a href="/slow_download/3ae38c27d442b465abab58796dc4f4fb/0/0">Slow download</a>
      </div>
    """.trimIndent()
    assertEquals(
      "https://welib.gl/fast_preview/3ae38c27d442b465abab58796dc4f4fb/0/0?viewer=1",
      WeLibClient.extractFastPreviewUrl(detailHtml, "https://welib.gl/md5/3ae38c27d442b465abab58796dc4f4fb"),
    )
    assertEquals(
      "https://welib.gl/slow_download/3ae38c27d442b465abab58796dc4f4fb/0/0",
      WeLibClient.extractDownloadLink(detailHtml, "https://welib.gl/md5/3ae38c27d442b465abab58796dc4f4fb"),
    )

    val viewerHtml = """<iframe id="foliate-iframe" src="/fast_view?url=https%3A%2F%2Fcdn.example.com%2Fbooks%2Fdune.epub"></iframe>"""
    assertEquals(
      "https://cdn.example.com/books/dune.epub",
      WeLibClient.extractPreviewFileUrl(viewerHtml, "https://welib.gl/fast_preview/3ae38c27d442b465abab58796dc4f4fb/0/0?viewer=1"),
    )
    assertNull(WeLibClient.extractFileUrlFromViewerSrc("https://welib.gl/fast_view?url=https%3A%2F%2Fcdn.example.com%2Fcovers%2Fdune.jpg"))
    assertTrue(WeLibClient.needsAccess(200, "<html><title>Verify you are human by completing the action below. - WeLib</title></html>"))
  }

  @Test fun zlibraryParsesZLibGdCardsAndDetectsBrowserCheckAndLoginWall() {
    val html = """
      <div class="search-results">
        <z-bookcard href="/book/12345/abc123/dune.html" title="Dune" author="Frank Herbert" language="english" extension="epub" filesize="1.8 MB" isbn="9780441013593" download="/dl/12345/token">
          <img data-src="https://s3proxy.cdn-zlib.sk/covers/dune.jpg">
        </z-bookcard>
        <z-bookcard deleted="1" href="/book/999/del.html" title="Deleted Book" extension="epub"></z-bookcard>
        <z-bookcard href="/book/222/mobi.html" title="Unsupported Mobi" extension="mobi"></z-bookcard>
        <div class="resItemBox" hidden>
          <a href="/book/333/hidden.html">Hidden Book</a>
        </div>
      </div>
    """.trimIndent()

    val results = ZLibraryClient.parseResults(html, "https://z-lib.gd/s/dune")
    assertEquals(1, results.size)
    val book = results.single()
    assertEquals(TextProvider.ZLIBRARY, book.provider)
    assertEquals("Dune", book.title)
    assertEquals("Frank Herbert", book.author)
    assertEquals("english", book.language)
    assertEquals("EPUB", book.format)
    assertEquals("978-0-44101-359-3", book.isbn)
    assertEquals("https://z-lib.gd/book/12345/abc123/dune.html", book.url)
    assertEquals("https://z-lib.gd/dl/12345/token", book.downloadUrl)
    assertEquals("https://s3proxy.cdn-zlib.sk/covers/dune.jpg", book.coverUrl)
    assertEquals(BookImport.parseSizeBytes("1.8 MB"), book.sizeBytes)

    assertTrue(ZLibraryClient.needsAccess(503, "<html><title>Checking your browser ...</title></html>"))
    assertTrue(ZLibraryClient.needsAccess(200, "<html><form action='/login'><input type='password'/></form></html>"))
    assertFalse(ZLibraryClient.needsAccess(200, html))
  }

  @Test fun optionBAllSourcesMergesUnlockedWeLibAndZLibAndIgnoresGatedWhenResultsExist() {
    val pg = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = emptyList()
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val libgenEd = BookEdition("Dune", "Frank Herbert", "English", "EPUB", null, "https://libgen.li/ads.php?md5=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", provider = TextProvider.LIBGEN, providerId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    val welibEd = BookEdition("Dune Messiah", "Frank Herbert", "English", "EPUB", null, "https://welib.gl/md5/bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", provider = TextProvider.WELIB, providerId = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
    val zlibEd = BookEdition("Children of Dune", "Frank Herbert", "English", "PDF", null, "https://z-lib.gd/book/1/children.html", provider = TextProvider.ZLIBRARY)

    val libgen = object : BookCatalog {
      override fun search(query: String) = listOf(libgenEd)
      override fun download(edition: BookEdition, renderedHtml: String?) = Triple("lg".toByteArray(), "lg.epub", "application/epub+zip")
    }
    val gatedWeLib = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = throw SiteAccessRequired("https://welib.gl/search?q=$query")
      override fun download(edition: BookEdition, renderedHtml: String?) = Triple("wl".toByteArray(), "wl.epub", "application/epub+zip")
    }
    val unlockedZLib = object : BookCatalog {
      override fun search(query: String) = listOf(zlibEd)
      override fun download(edition: BookEdition, renderedHtml: String?) = Triple("zl".toByteArray(), "zl.pdf", "application/pdf")
    }

    // 1. ALL merges LibGen + unlocked Z-Library while quietly ignoring gated WeLib.
    val mixed = GutenbergFirstCatalog(pg, libgen, welib = gatedWeLib, zlibrary = unlockedZLib)
    val allOutcome = mixed.lookup(BookLookupRequest("Dune", "Dune", "Frank Herbert", provider = TextProvider.ALL))
    assertEquals(setOf(TextProvider.LIBGEN, TextProvider.ZLIBRARY), allOutcome.editions.map { it.provider }.toSet())
    assertNull(allOutcome.accessUrl)
    assertTrue(allOutcome.complete)

    // 2. Direct provider routing + download dispatch.
    assertEquals(listOf(zlibEd), mixed.lookup(BookLookupRequest("Dune", provider = TextProvider.ZLIBRARY)).editions)
    assertThrows(SiteAccessRequired::class.java) { mixed.lookup(BookLookupRequest("Dune", provider = TextProvider.WELIB)) }
    assertEquals("wl", mixed.download(welibEd).first.toString(Charsets.UTF_8))
    assertEquals("zl", mixed.download(zlibEd).first.toString(Charsets.UTF_8))

    // 3. When Gutenberg + LibGen return empty and WeLib/Z-Library are gated, ALL surfaces Z-Library first and keeps both prompts.
    val emptyLibgen = object : BookCatalog {
      override fun search(query: String) = emptyList<BookEdition>()
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val gatedZLib = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = throw SiteAccessRequired("https://z-lib.gd/s/$query")
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val allGated = GutenbergFirstCatalog(pg, emptyLibgen, welib = gatedWeLib, zlibrary = gatedZLib)
    val gatedOutcome = allGated.lookup(BookLookupRequest("Obscure Book", provider = TextProvider.ALL))
    assertTrue(gatedOutcome.editions.isEmpty())
    assertEquals("https://z-lib.gd/s/Obscure Book", gatedOutcome.accessUrl)
    assertEquals(listOf(TextProvider.ZLIBRARY, TextProvider.WELIB), gatedOutcome.accessPrompts.map { it.provider })
    assertFalse(gatedOutcome.complete)
  }

  @Test fun htmlDownloadFallbackThrowsSiteAccessRequiredAndWeLibExtractsDirectFileLink() {
    val fallbackUrl = "https://welib.gl/md5/3ae38c27d442b465abab58796dc4f4fb"
    val thrown = assertThrows(SiteAccessRequired::class.java) {
      CatalogHttpHelpers.detectDownloadedBook(
        bytes = "<!doctype html><html><body>Please wait 30 seconds</body></html>".toByteArray(),
        title = "Helsreach",
        claimedFormat = "EPUB",
        contentType = "text/html",
        contentDisposition = "",
        siteName = "WeLib",
        accessFallbackUrl = fallbackUrl,
      )
    }
    assertEquals(fallbackUrl, thrown.url)

    val readyPage = """
      <html><body>
        <a href="/slow_download/3ae38c27d442b465abab58796dc4f4fb/0/1">Other mirror</a>
        <a href="https://cdn.example.net/books/helsreach.epub">Download now</a>
      </body></html>
    """.trimIndent()
    assertEquals(
      "https://cdn.example.net/books/helsreach.epub",
      WeLibClient.extractDirectFileLink(readyPage, "https://welib.gl/slow_download/3ae38c27d442b465abab58796dc4f4fb/0/0"),
    )

    val countdownPage = """
      <html><body>
        <p>Please wait 45 seconds before downloading.</p>
        <a href="/md5/3ae38c27d442b465abab58796dc4f4fb">Back</a>
      </body></html>
    """.trimIndent()
    assertNull(
      WeLibClient.extractDirectFileLink(countdownPage, "https://welib.gl/slow_download/3ae38c27d442b465abab58796dc4f4fb/0/0"),
    )
  }

  @Test fun libgenSearchUrlIncludesSeriesIsbnAndHigherResultLimitAndSupportsFb2Zip() {
    val url = LibGenClient.buildSearchUrl("https://libgen.li", "Horus Heresy")
    assertTrue(url.contains("columns%5B%5D=s"))
    assertTrue(url.contains("columns%5B%5D=i"))
    assertTrue(url.contains("res=100"))

    val html = """
      <table id="tablelibgen">
        <thead><tr><th>Title</th><th>Author(s)</th><th>Publisher</th><th>Year</th><th>Language</th><th>Pages</th><th>Size</th><th>Ext.</th><th>Mirrors</th></tr></thead>
        <tbody>
          <tr>
            <td></td>
            <td><a href="edition.php?id=10">Helsreach</a></td>
            <td>Aaron Dembski-Bowden</td>
            <td>Black Library</td>
            <td>2010</td>
            <td>English</td>
            <td>416</td>
            <td><a href="/file.php?id=10">45 MB</a></td>
            <td>fb2.zip</td>
            <td><a href="/ads.php?md5=33333333333333333333333333333333">1</a></td>
          </tr>
        </tbody>
      </table>
    """.trimIndent()
    val parsed = LibGenClient.parseResults(html, "https://libgen.li/index.php?req=Helsreach")
    assertEquals(1, parsed.size)
    assertEquals("FB2", parsed.single().format)
  }

  @Test fun welibParsesCompoundFormatsAndFallbackCards() {
    val html = """
      <div id="aarecord-list">
        <div class="book-card">
          <a href="/md5/44444444444444444444444444444444"><h3>Helsreach</h3></a>
          <div class="mb-1"><span class="uppercase">FB2.ZIP · 2.1 MB</span></div>
        </div>
        <div class="book-card">
          <a href="/md5/55555555555555555555555555555555"><h3>Helsreach PDF</h3></a>
          <div class="meta"><span class="uppercase">PDF (SCANNED)</span><span>12 MB</span></div>
        </div>
        <div class="book-card">
          <a href="/md5/66666666666666666666666666666666"><h3>Kindle Only</h3></a>
          <div class="mb-1"><span class="uppercase">AZW3 · MOBI</span><span>2 MB</span></div>
        </div>
      </div>
    """.trimIndent()
    val results = WeLibClient.parseResults(html, "https://welib.gl/search?q=helsreach")
    assertEquals(2, results.size)
    assertEquals("FB2", results[0].format)
    assertEquals("PDF", results[1].format)
  }

  @Test fun zlibraryIgnoresHiddenLoginModalWhenCardsPresentAndAcceptsRedirectOrigin() {
    val html = """
      <html><body>
        <div class="login-modal" style="display:none"><form action="/login"><input type="password" /></form></div>
        <z-bookcard href="/book/9876/hash/helsreach.html" title="Helsreach" author="Aaron Dembski-Bowden" language="English" extension="fb2.zip" filesize="4.2 MB"></z-bookcard>
      </body></html>
    """.trimIndent()
    assertFalse("Hidden login modal must not block visible search cards", ZLibraryClient.needsAccess(200, html))
    val results = ZLibraryClient.parseResults(html, "https://z-lib.personal-mirror.example/s/helsreach")
    assertEquals(1, results.size)
    assertEquals("Helsreach", results.single().title)
    assertEquals("FB2", results.single().format)
    assertEquals("https://z-lib.personal-mirror.example/book/9876/hash/helsreach.html", results.single().url)
  }

  @Test fun optionBAllSourcesSurfacesNonBlockingHintWhenGatedProvidersSkipped() {
    val pg = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = emptyList()
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val libgenEd = BookEdition("Helsreach", "Aaron Dembski-Bowden", "English", "EPUB", null, "https://libgen.li/ads.php?md5=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", provider = TextProvider.LIBGEN, providerId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    val libgen = object : BookCatalog {
      override fun search(query: String) = listOf(libgenEd)
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val gatedWeLib = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = throw SiteAccessRequired("https://welib.gl/search?q=$query")
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val outcome = GutenbergFirstCatalog(pg, libgen, welib = gatedWeLib).lookup(
      BookLookupRequest("Helsreach", "Helsreach", "Aaron Dembski-Bowden", provider = TextProvider.ALL)
    )
    assertEquals(listOf(libgenEd), outcome.editions)
    assertNull(outcome.accessUrl)
    assertTrue(outcome.complete)
    assertTrue(outcome.message?.contains("WeLib", ignoreCase = true) == true)
  }

  @Test fun bookSearchOrdersProvidersLibGenThenZLibThenWeLibThenGutenbergAndPreservesRelevanceWithinEach() {
    val pgExact = BookEdition("Dune", "Frank Herbert", "English", "EPUB", null, "https://www.gutenberg.org/ebooks/1", provider = TextProvider.GUTENBERG, providerId = "1")
    val welibExact = BookEdition("Dune", "Frank Herbert", "English", "EPUB", null, "https://welib.gl/md5/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", provider = TextProvider.WELIB, providerId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    val zlibExact = BookEdition("Dune", "Frank Herbert", "English", "EPUB", null, "https://z-lib.gd/book/1/dune.html", provider = TextProvider.ZLIBRARY)
    val libgenSecondary = BookEdition("Dune Companion", "Other", "English", "PDF", null, "https://libgen.li/ads.php?md5=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", provider = TextProvider.LIBGEN, providerId = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
    val libgenExact = BookEdition("Dune", "Frank Herbert", "English", "EPUB", null, "https://libgen.li/ads.php?md5=cccccccccccccccccccccccccccccccc", provider = TextProvider.LIBGEN, providerId = "cccccccccccccccccccccccccccccccc")

    val ranked = BookSearch.rank(
      editions = listOf(pgExact, welibExact, libgenSecondary, zlibExact, libgenExact),
      query = "Dune Frank Herbert",
      title = "Dune",
      author = "Frank Herbert",
    )
    assertEquals(
      listOf(libgenExact, libgenSecondary, zlibExact, welibExact, pgExact),
      ranked,
    )
  }

  @Test fun randombookParsesJsonFiltersUnsupportedAndOversizeAndNormalizesLanguage() {
    val json = """
      {
        "result": {
          "books": [
            {
              "id": "114843567",
              "title": "The Infinite and The Divine",
              "description": "ISBN 9781789998290 Necron rivalry across millennia.",
              "author": ["Robert Rath"],
              "year": 2020,
              "language": "eng",
              "fileExtension": "epub",
              "fileSize": 2414209
            },
            {
              "id": "99921563",
              "title": "Dune Anthology",
              "description": "",
              "author": ["Frank Herbert"],
              "year": null,
              "language": "eng",
              "fileExtension": "mobi",
              "fileSize": 13691101
            },
            {
              "id": "202",
              "title": "Huge Scan",
              "description": "",
              "author": ["Someone"],
              "year": 2022,
              "language": "fre",
              "fileExtension": "pdf",
              "fileSize": 90000000
            },
            {
              "id": "303",
              "title": "Le Messie de Dune",
              "description": "",
              "author": ["Herbert, Frank", "Translator"],
              "year": 1969,
              "language": "fre",
              "fileExtension": "fb2.zip",
              "fileSize": 1805412
            }
          ],
          "total": 4
        },
        "isError": false
      }
    """.trimIndent()

    val results = RandombookClient.parseSearchJson(json, "https://libgen.pw")
    assertEquals(2, results.size)
    val first = results[0]
    assertEquals(TextProvider.RANDOMBOOK, first.provider)
    assertEquals("114843567", first.providerId)
    assertEquals("The Infinite and The Divine", first.title)
    assertEquals("Robert Rath", first.author)
    assertEquals("English", first.language)
    assertEquals("EPUB", first.format)
    assertEquals(2414209L, first.sizeBytes)
    assertEquals("978-1-78999-829-0", first.isbn)
    assertEquals("https://libgen.pw/book/114843567", first.url)
    assertEquals("https://libgen.pw/api/file/114843567", first.downloadUrl)
    assertNull(first.coverUrl)

    val second = results[1]
    assertEquals("French", second.language)
    assertEquals("FB2", second.format)
    assertEquals("Herbert, Frank, Translator", second.author)
    assertEquals("114843567", RandombookClient.extractBookId("https://randombook.org/book/114843567"))
    assertEquals("114843567", RandombookClient.extractBookId("https://libgen.xyz/api/file/114843567"))

    val empty = RandombookClient.parseSearchJson("""{"result":{"books":[],"total":0},"isError":false}""")
    assertTrue(empty.isEmpty())
    assertThrows(java.io.IOException::class.java) {
      RandombookClient.parseSearchJson("""{"result":["collection_type_is_unknown"],"isError":true}""")
    }
  }

  @Test fun allSourcesWiresRandombookFirstAndGuaranteesZLibraryPromptWhenAllDirectSourcesFail() {
    val failingPg = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = throw java.io.IOException("PG down")
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val failingLibgen = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = throw java.io.IOException("LibGen mirror 403")
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val failingWelib = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = throw java.io.IOException("WeLib down")
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val failingZLib = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = throw java.io.IOException("Z-Library timeout")
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }
    val rbEdition = BookEdition(
      "Dune",
      "Frank Herbert",
      "English",
      "EPUB",
      null,
      "https://randombook.org/book/100",
      downloadUrl = "https://randombook.org/api/file/100",
      provider = TextProvider.RANDOMBOOK,
      providerId = "100",
      sizeBytes = 1_500_000L,
    )
    val workingRb = object : BookCatalog {
      override fun search(query: String) = listOf(rbEdition)
      override fun download(edition: BookEdition, renderedHtml: String?) = Triple("rb".toByteArray(), "dune.epub", "application/epub+zip")
    }
    val failingRb = object : BookCatalog {
      override fun search(query: String): List<BookEdition> = emptyList()
      override fun download(edition: BookEdition, renderedHtml: String?) = error("unused")
    }

    // 1. Randombook works directly and inside ALL even when all other providers fail.
    val withRb = GutenbergFirstCatalog(failingPg, failingLibgen, welib = failingWelib, zlibrary = failingZLib, randombook = workingRb)
    assertEquals(listOf(rbEdition), withRb.lookup(BookLookupRequest("Dune", provider = TextProvider.RANDOMBOOK)).editions)
    assertEquals("rb", withRb.download(rbEdition).first.toString(Charsets.UTF_8))
    val allWithRb = withRb.lookup(BookLookupRequest("Dune", provider = TextProvider.ALL))
    assertEquals(listOf(rbEdition), allWithRb.editions)
    assertTrue(allWithRb.complete)

    // 2. When ALL direct sources return empty/fail and Z-Library timed out, ALL still guarantees a Z-Library prompt.
    val allDown = GutenbergFirstCatalog(failingPg, failingLibgen, welib = failingWelib, zlibrary = failingZLib, randombook = failingRb)
    val fallback = allDown.lookup(BookLookupRequest("Rare Book", provider = TextProvider.ALL))
    assertTrue(fallback.editions.isEmpty())
    assertEquals("https://z-lib.gd/s/Rare%20Book", fallback.accessUrl)
    assertEquals(listOf(TextProvider.ZLIBRARY), fallback.accessPrompts.map { it.provider })
    assertFalse(fallback.complete)
  }

  @Test fun bareNginx403IsNotBrowserChallengeAndZLibDetectsDailyLimitWithFooterCards() {
    val bareNginx403 = "<html><head><title>403 Forbidden</title></head><body><center><h1>403 Forbidden</h1></center><hr><center>nginx</center></body></html>"
    assertTrue(CatalogHttpHelpers.isBareServerRejection(403, bareNginx403))
    assertFalse(CatalogHttpHelpers.isChallengeHtml(403, bareNginx403))

    val cloudflare403 = "<html><head><title>Just a moment...</title></head><body><script src='/cdn-cgi/challenge-platform/h/b'></script></body></html>"
    assertFalse(CatalogHttpHelpers.isBareServerRejection(403, cloudflare403))
    assertTrue(CatalogHttpHelpers.isChallengeHtml(403, cloudflare403))

    val zlibDailyLimitWithFooter = """
      <html><body>
        <div class="alert">Daily limit reached. Please sign in to download more books.</div>
        <div class="recommendations">
          <z-bookcard href="/book/99/abc/rec.html" title="Recommended Book" extension="epub"></z-bookcard>
        </div>
      </body></html>
    """.trimIndent()
    assertTrue(ZLibraryClient.isDownloadLimitHtml(zlibDailyLimitWithFooter))
    assertTrue(ZLibraryClient.needsAccess(200, zlibDailyLimitWithFooter))
    assertNotNull(ZLibraryClient.accessMessageForHtml(zlibDailyLimitWithFooter))
  }

  @Test fun siteAccessProbeStaysInteractiveOnZLibraryDetailPagesAndAutoFinishesSearchPages() {
    // Z-Library book detail page with /dl/ link and footer cards must NEVER auto-close (prevents open-and-close loop).
    assertEquals(
      com.example.audiotorrent.ui.player.SiteAccessDecision.STAY_INTERACTIVE,
      com.example.audiotorrent.ui.player.evaluateSiteAccessProbe(
        currentUrl = "https://z-lib.gd/book/12345/abc/dune.html",
        isDownloadAccess = true,
        inChallenge = false,
        hasPassword = false,
        hasContent = true,
        hasNoResults = false,
        isDetailDownloadPage = false,
        cardCount = 4,
      ),
    )
    assertEquals(
      com.example.audiotorrent.ui.player.SiteAccessDecision.STAY_INTERACTIVE,
      com.example.audiotorrent.ui.player.evaluateSiteAccessProbe(
        currentUrl = "https://z-lib.gd/book/12345/abc/dune.html",
        isDownloadAccess = false,
        inChallenge = false,
        hasPassword = false,
        hasContent = true,
        hasNoResults = false,
        isDetailDownloadPage = false,
        cardCount = 4,
      ),
    )
    // Z-Library search results page MUST still auto-finish once stable.
    assertEquals(
      com.example.audiotorrent.ui.player.SiteAccessDecision.AUTO_FINISH_WHEN_STABLE,
      com.example.audiotorrent.ui.player.evaluateSiteAccessProbe(
        currentUrl = "https://z-lib.gd/s/dune",
        isDownloadAccess = false,
        inChallenge = false,
        hasPassword = false,
        hasContent = true,
        hasNoResults = false,
        isDetailDownloadPage = false,
        cardCount = 12,
      ),
    )
    // LibGen ads.php still auto-finishes immediately once get.php is present.
    assertEquals(
      com.example.audiotorrent.ui.player.SiteAccessDecision.AUTO_FINISH_IMMEDIATE,
      com.example.audiotorrent.ui.player.evaluateSiteAccessProbe(
        currentUrl = "https://libgen.li/ads.php?md5=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        isDownloadAccess = true,
        inChallenge = false,
        hasPassword = false,
        hasContent = true,
        hasNoResults = false,
        isDetailDownloadPage = false,
        cardCount = 0,
      ),
    )
  }
}
