package com.example.audiotorrent

import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.audiobookbay.AudioBookBayClient
import com.example.audiotorrent.data.audiobookbay.AudioBookItem
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.catalog.AudioCatalogPage
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import com.example.audiotorrent.data.catalog.LibriVoxClient
import com.example.audiotorrent.data.lyrics.BookEdition
import com.example.audiotorrent.data.lyrics.CatalogHttpHelpers
import com.example.audiotorrent.data.lyrics.EpubExtractor
import com.example.audiotorrent.data.lyrics.EpubStructureParser
import com.example.audiotorrent.data.lyrics.LibGenClient
import com.example.audiotorrent.data.lyrics.SpeechBatch
import com.example.audiotorrent.data.lyrics.SpeechWord
import com.example.audiotorrent.data.lyrics.WeLibClient
import com.example.audiotorrent.data.lyrics.WhisperEngine
import com.example.audiotorrent.data.lyrics.ZLibraryClient
import com.example.audiotorrent.torrent.TorrentEngine
import com.example.audiotorrent.ui.torrent.pickResumeFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidBugAndSyncHardeningTest {

  @Test
  fun whisperResolveBatchPromptDisablesChainingInPureAcousticNarrationMode() {
    val batch1 = SpeechBatch(startSample = 0, endSample = 160_000)
    val batch2 = SpeechBatch(startSample = 128_000, endSample = 288_000)
    val completed = mapOf(
      batch1 to listOf(
        SpeechWord("before", 6_000L, 6_500L),
        SpeechWord("overlap", 8_200L, 8_800L),
      ),
    )

    assertNull(
      WhisperEngine.resolveBatchPrompt(
        basePrompt = null,
        currentBatch = batch2,
        completed = completed,
        allowChaining = false,
      ),
    )

    val scriptPrompt = WhisperEngine.resolveBatchPrompt(
      basePrompt = "Intro",
      currentBatch = batch2,
      completed = completed,
      allowChaining = true,
    )
    assertEquals("Intro. before", scriptPrompt)
  }

  @Test
  fun pickResumeFileSkipsFinishedChaptersAndResumesActiveOrNextUnplayed() {
    val ch1Done = AudioFile(0, "01.mp3", "Ch 1", 100, 100, true, savedPositionMs = 60_000L, savedDurationMs = 60_000L, isPlayed = true)
    val ch2InProgress = AudioFile(1, "02.mp3", "Ch 2", 100, 100, true, savedPositionMs = 25_000L, savedDurationMs = 60_000L, isPlayed = false)
    val ch3Unplayed = AudioFile(2, "03.mp3", "Ch 3", 100, 100, true, savedPositionMs = 0L, savedDurationMs = 60_000L, isPlayed = false)

    assertEquals(ch2InProgress, pickResumeFile(listOf(ch1Done, ch2InProgress, ch3Unplayed)))
    assertEquals(ch3Unplayed, pickResumeFile(listOf(ch1Done, ch2InProgress.copy(isPlayed = true), ch3Unplayed)))
    assertEquals(ch1Done, pickResumeFile(listOf(ch1Done, ch2InProgress.copy(isPlayed = true), ch3Unplayed.copy(isPlayed = true))))
  }

  @Test
  fun torrentEngineExtractsHexAndBase32MagnetInfoHashes() {
    val hex = "0123456789abcdef0123456789abcdef01234567"
    assertEquals(hex, TorrentEngine.extractMagnetInfoHash("magnet:?xt=urn:btih:${hex.uppercase()}&dn=Test"))
    // Base32 of 20 zero bytes is 32 'A's -> 40 hex '0's
    assertEquals("0".repeat(40), TorrentEngine.extractMagnetInfoHash("magnet:?xt=urn:btih:${"A".repeat(32)}&dn=Zero"))
    assertNull(TorrentEngine.extractMagnetInfoHash("magnet:?dn=MissingHash"))
  }

  @Test
  fun txtChapterSplittingRejectsProseSentencesAndPreservesFrontMatter() {
    val txt = """
      This dedication and author introduction precedes the first chapter and should not be dropped.

      Chapter 1: The Departure
      Part of him wanted to stay home, while the rest of him knew the ship was leaving.
      Book learning alone could not prepare him for the voyage ahead.
      Section of the hull creaked loudly in the midnight wind.

      Chapter 2: At Sea
      The horizon stretched endlessly across the water.
    """.trimIndent()

    val chapters = EpubExtractor.parseTextIntoChapters(txt)
    assertEquals(3, chapters.size)
    assertEquals("Front Matter", chapters[0].title)
    assertTrue(chapters[0].text.contains("dedication"))
    assertTrue(chapters[1].title.startsWith("Chapter 1"))
    assertTrue(chapters[1].text.contains("Part of him wanted to stay home"))
    assertTrue(chapters[1].text.contains("Book learning alone"))
    assertTrue(chapters[2].title.startsWith("Chapter 2"))
  }

  @Test
  fun zipImporterExtractsTxtZipAndWindows1251Fb2() {
    val txtZip = ByteArrayOutputStream().also { out ->
      ZipOutputStream(out).use { zip ->
        zip.putNextEntry(ZipEntry("story.txt"))
        zip.write("Chapter 1\nHello from inside a zipped text book.".toByteArray(Charsets.UTF_8))
        zip.closeEntry()
      }
    }.toByteArray()
    val txtBook = EpubExtractor.extractZipBookFromBytes(txtZip, "story.txt.zip")
    assertEquals("story", txtBook.title)
    assertEquals(1, txtBook.chapters.size)
    assertTrue(txtBook.chapters.single().text.contains("zipped text book"))

    val cp1251 = Charset.forName("windows-1251")
    val fb2Xml = """
      <?xml version="1.0" encoding="windows-1251"?>
      <FictionBook>
        <description><title-info><book-title>Война и мир</book-title><author><first-name>Лев</first-name><last-name>Толстой</last-name></author></title-info></description>
        <body><section><title><p>Глава 1</p></title><p>Привет мир из кодировки windows-1251.</p></section></body>
      </FictionBook>
    """.trimIndent().toByteArray(cp1251)
    val fb2Book = EpubExtractor.parseFb2Bytes(fb2Xml, "war.fb2")
    assertEquals("Война и мир", fb2Book.title)
    assertEquals("Лев Толстой", fb2Book.author)
    assertTrue(fb2Book.chapters.single().text.contains("Привет мир"))
  }

  @Test
  fun epubParserNormalizesDotSlashEntriesAndToleratesExternalNavLinksAndFonts() {
    val epubBytes = ByteArrayOutputStream().also { out ->
      ZipOutputStream(out).use { zip ->
        fun add(name: String, content: ByteArray) {
          zip.putNextEntry(ZipEntry(name))
          zip.write(content)
          zip.closeEntry()
        }
        add(
          "./META-INF/container.xml",
          """<?xml version="1.0"?><container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray(),
        )
        add(
          "./OEBPS/content.opf",
          """
          <package>
            <metadata><dc:title>Test EPUB</dc:title><dc:creator>Author</dc:creator></metadata>
            <manifest>
              <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
              <item id="c1" href="ch 1 [intro].xhtml" media-type="application/xhtml+xml"/>
            </manifest>
            <spine><itemref idref="c1"/></spine>
          </package>
          """.trimIndent().toByteArray(),
        )
        add(
          "./OEBPS/nav.xhtml",
          """
          <html><body><nav>
            <a href="https://example.org/broken [link]">External Site</a>
            <a href="ch 1 [intro].xhtml">Opening</a>
          </nav></body></html>
          """.trimIndent().toByteArray(),
        )
        add(
          "./OEBPS/ch 1 [intro].xhtml",
          """<html><body><p>Hello from an EPUB with brackets and spaces in hrefs.</p></body></html>""".toByteArray(),
        )
        add("./OEBPS/fonts/book.ttf", ByteArray(64 * 1024) { 1 })
      }
    }.toByteArray()

    val book = EpubStructureParser.parse(ByteArrayInputStream(epubBytes))
    assertEquals("Test EPUB", book.title)
    assertEquals(1, book.chapters.size)
    assertEquals("Opening", book.chapters.single().title)
    assertTrue(book.chapters.single().text.contains("brackets and spaces"))
  }

  @Test
  fun libgenFallsBackWhenEditionLinkIsAbsentAndReadOrEmptyAllowsZeroBytes() {
    assertEquals(0, CatalogHttpHelpers.readOrEmpty(ByteArrayInputStream(ByteArray(0)), 1024).size)

    val html = """
      <table id="tablelibgen">
        <thead><tr><th>Title</th><th>Author(s)</th><th>Publisher</th><th>Year</th><th>Language</th><th>Pages</th><th>Size</th><th>Ext.</th><th>Mirrors</th></tr></thead>
        <tbody>
          <tr>
            <td><b>Bold Fallback Title</b></td>
            <td>Test Author</td>
            <td>Press</td>
            <td>2024</td>
            <td>English</td>
            <td>200</td>
            <td><a href="/file.php?id=1">1.2 MB</a></td>
            <td>epub</td>
            <td><a href="/ads.php?md5=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa">1</a></td>
          </tr>
        </tbody>
      </table>
    """.trimIndent()
    val parsed = LibGenClient.parseResults(html, "https://libgen.li/index.php?req=fallback")
    assertEquals(1, parsed.size)
    assertEquals("Bold Fallback Title", parsed.single().title)
  }

  @Test
  fun welibAndZLibraryIgnoreHiddenLoginModalsOnNoResultsPages() {
    val hiddenModalNoResults = """
      <html><body>
        <header><a href="/login">Sign in</a></header>
        <div class="modal fade" id="loginModal"><form action="/login"><input type="password"/></form></div>
        <main><p>Nothing found for your query.</p></main>
      </body></html>
    """.trimIndent()
    assertFalse(WeLibClient.needsAccess(200, hiddenModalNoResults))
    assertFalse(ZLibraryClient.needsAccess(200, hiddenModalNoResults))

    val realLoginWall = """<html><body><form action="/login"><input type="password"/></form></body></html>"""
    assertTrue(WeLibClient.needsAccess(200, realLoginWall))
    assertTrue(ZLibraryClient.needsAccess(200, realLoginWall))
  }

  @Test
  fun audiobookBayFixesMissingPostInfoLabelsLastPagePaginationAndDirectMagnetHash() {
    val client = AudioBookBayClient()
    val lastPageHtml = """
      <div class="post">
        <div class="postTitle"><h2><a href="/abss/sample-book/">Sample Book - Jane Author</a></h2></div>
        <div class="postInfo">Keywords: Mystery SciFi</div>
        <div class="postContent"><p>Format: MP3<br/>File Size: 120 MBs</p></div>
      </div>
      <div class="navigation">
        <a href="/page/1/?s=sample" rel="prev">&laquo; Previous</a>
        <span class="current">2</span>
      </div>
    """.trimIndent()
    val page = client.parseListPage(lastPageHtml)
    assertEquals(1, page.books.size)
    assertEquals("", page.books.single().category)
    assertEquals("English", page.books.single().language)
    assertFalse("Last page with only Previous link must have hasMore=false", page.hasMore)

    val fakeNoiseHash = "ffffffffffffffffffffffffffffffffffffffff"
    val realMagnetHash = "1234567890abcdef1234567890abcdef12345678"
    val detailHtml = """
      <html><body>
        <script>var csrf = "$fakeNoiseHash";</script>
        <a href="magnet:?xt=urn:btih:$realMagnetHash&dn=Sample">Magnet</a>
      </body></html>
    """.trimIndent()
    val detail = client.parseDetailHtml(detailHtml, page.books.single())
    assertEquals(realMagnetHash, detail.infoHash)
  }

  @Test
  fun librivoxArchiveIdentifierRequiresKnownPathMarker() {
    assertEquals("pride_and_prejudice_001", LibriVoxClient.extractArchiveIdentifier("https://archive.org/details/pride_and_prejudice_001".toHttpUrl()))
    assertEquals("book_zip_123", LibriVoxClient.extractArchiveIdentifier("https://archive.org/download/book_zip_123/file.zip".toHttpUrl()))
    assertNull(LibriVoxClient.extractArchiveIdentifier("https://archive.org/about/terms".toHttpUrl()))
  }

  @Test
  fun homeDiscoveryFeedRapidRefreshDoesNotEvictReplacementJob() = runTest {
    val firstGate = CompletableDeferred<Unit>()
    val secondGate = CompletableDeferred<Unit>()
    var call = 0
    val feed = HomeDiscoveryFeed(
      initialSource = AudioBookSource.AUDIOBOOKBAY,
      scope = this,
    ) { source, _, _ ->
      val current = ++call
      if (current == 1) {
        firstGate.await()
        AudioCatalogPage(listOf(AudioBookItem("Stale", "A", "https://example.org/1", source = source)), false)
      } else {
        secondGate.await()
        AudioCatalogPage(listOf(AudioBookItem("Fresh", "B", "https://example.org/2", source = source)), false)
      }
    }

    feed.refresh(AudioBookSource.AUDIOBOOKBAY)
    runCurrent()
    feed.refresh(AudioBookSource.AUDIOBOOKBAY)
    runCurrent()
    // Second load is still active; triggering a third refresh must cancel the second load rather than leak it
    assertTrue(feed.state.value.isActiveLoading)
    secondGate.complete(Unit)
    runCurrent()
    assertFalse(feed.state.value.isActiveLoading)
    assertEquals(listOf("Fresh"), feed.state.value.activeItems.map { it.title })
  }
}
