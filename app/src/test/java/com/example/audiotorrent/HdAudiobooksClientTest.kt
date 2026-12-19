package com.example.audiotorrent

import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.audiobookbay.AudioBookItem
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.catalog.HdAudiobooksClient
import com.example.audiotorrent.direct.HttpRangeMediaDataSource
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HdAudiobooksClientTest {

  @Test
  fun parsesSearchResultsWithHighlightSpansAndPagination() {
    val html = """
      <html><body><main id="content">
        <div class="post-1238 post type-post status-publish format-standard has-post-thumbnail category-book anons serp" id="postid-1238">
          <h2><a href="https://hdaudiobooks.com/audiobook-helsreach-aaron-dembski-bowden/" title="Helsreach Audiobook &#8211; Aaron Dembski-Bowden"><span style="color:red;font-weight:bold;">Helsreach</span> Audiobook &#8211; Aaron Dembski-Bowden</a></h2>
          <div class="entry clearfix"><p>Download Your Free Audiobook Now Helsreach Audiobook &#8211; Aaron Dembski-Bowden</p></div>
        </div>
        <nav class="navigation pagination"><div class="nav-links">
          <span aria-current="page" class="page-numbers current">1</span>
          <a class="next page-numbers" href="https://hdaudiobooks.com/page/2/?s=helsreach">Next &raquo;</a>
        </div></nav>
      </main></body></html>
    """.trimIndent()

    val page = HdAudiobooksClient.parseListHtml(html)
    assertTrue(page.hasMore)
    assertEquals(1, page.books.size)
    val book = page.books.single()
    assertEquals("Helsreach", book.title)
    assertEquals("Aaron Dembski-Bowden", book.author)
    assertEquals("https://hdaudiobooks.com/audiobook-helsreach-aaron-dembski-bowden/", book.detailUrl)
    assertEquals(AudioBookSource.HDAUDIOBOOKS, book.source)
    assertEquals("audiobook-helsreach-aaron-dembski-bowden", book.providerId)
  }

  @Test
  fun parsesHomepageCardsWithThumbnailsAndSeriesSuffixStripped() {
    val html = """
      <html><body><main id="content">
        <article class="post-4147 post type-post status-publish format-standard has-post-thumbnail category-book anons">
          <h2><a href="https://hdaudiobooks.com/fellowshi-of-ring/">The Fellowship of the Ring Audiobook &#8211; J.R.R. Tolkien (The Lord of the Rings)</a></h2>
          <div class="entry-box clearfix">
            <a href="https://hdaudiobooks.com/fellowshi-of-ring/" class="anons-thumbnail show">
              <img src="https://hdaudiobooks.com/wp-content/uploads/2018/09/lotr-194x300.jpg" class="thumbnail wp-post-image" />
            </a>
          </div>
        </article>
      </main></body></html>
    """.trimIndent()

    val page = HdAudiobooksClient.parseListHtml(html)
    assertFalse(page.hasMore)
    val book = page.books.single()
    assertEquals("The Fellowship of the Ring", book.title)
    assertEquals("J.R.R. Tolkien", book.author)
    assertEquals("https://hdaudiobooks.com/wp-content/uploads/2018/09/lotr-194x300.jpg", book.coverUrl)
  }

  @Test
  fun parsesDetailPlaylistAndPercentEncodesSpacesInTrackUrls() {
    val html = """
      <html>
      <head><link rel="canonical" href="https://hdaudiobooks.com/fellowshi-of-ring/" /></head>
      <body><main id="content">
        <article class="post">
          <h1 itemprop="headline">The Fellowship of the Ring Audiobook &#8211; J.R.R. Tolkien</h1>
          <div class="entry">
            <p>Download Your Free Audiobook Now</p>
            <p>One Ring to rule them all.</p>
            <div class="pap-player-container pap-type-f"
              data-playlist='[{"src":"https:\/\/ipaudio3.club\/wp-content\/uploads\/HHD\/Fellowship of the Ring\/01.mp3","title":"Fellowship Of The Ring\/01"},{"src":"https:\/\/ipaudio3.club\/wp-content\/uploads\/HHD\/Fellowship of the Ring\/02.mp3","title":"Fellowship Of The Ring\/02"}]'
              data-cover="https://hdaudiobooks.com/wp-content/uploads/2018/09/lotr.jpg">
            </div>
          </div>
        </article>
      </main></body></html>
    """.trimIndent()

    val item = AudioBookItem(
      title = "The Fellowship of the Ring",
      author = "J.R.R. Tolkien",
      detailUrl = "https://hdaudiobooks.com/fellowshi-of-ring/",
      source = AudioBookSource.HDAUDIOBOOKS,
      providerId = "fellowshi-of-ring",
    )

    val detail = HdAudiobooksClient.parseDetailHtml(html, item)
    assertTrue(detail.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX))
    assertEquals("The Fellowship of the Ring", detail.title)
    assertEquals("https://hdaudiobooks.com/wp-content/uploads/2018/09/lotr.jpg", detail.coverUrl)
    assertEquals("One Ring to rule them all.", detail.description)
    assertEquals(2, detail.directTracks.size)
    assertEquals("Part 01", detail.directTracks[0].title)
    assertEquals(
      "https://ipaudio3.club/wp-content/uploads/HHD/Fellowship%20of%20the%20Ring/01.mp3",
      detail.directTracks[0].url,
    )
    assertEquals("Part 02", detail.directTracks[1].title)
    val catalogBook = detail.catalogBook
    assertNotNull(catalogBook)
    assertEquals("J.R.R. Tolkien", catalogBook!!.author)
    assertEquals(listOf(0, 1), catalogBook.chapters.map { it.fileIndex })
  }

  @Test
  fun supportsFallbackHtml5AudioTagExtractionAndBlocksUnsafeMediaUrls() {
    val html = """
      <html><body><main id="content">
        <article class="post">
          <h1>Sample Book Audiobook &#8211; Jane Doe</h1>
          <div class="entry">
            <audio controls>
              <source src="https://cdn.example.org/audio/Chapter 1.mp3" type="audio/mpeg" />
              <source src="http://127.0.0.1/secret.mp3" type="audio/mpeg" />
              <source src="https://192.168.1.10/private.mp3" type="audio/mpeg" />
              <source src="https://cdn.example.org/not-audio.html" />
            </audio>
          </div>
        </article>
      </main></body></html>
    """.trimIndent()

    val item = AudioBookItem(
      title = "Sample Book",
      author = "Jane Doe",
      detailUrl = "https://hdaudiobooks.com/sample-book/",
      source = AudioBookSource.HDAUDIOBOOKS,
      providerId = "sample-book",
    )
    val detail = HdAudiobooksClient.parseDetailHtml(html, item)
    assertEquals(1, detail.directTracks.size)
    assertEquals("https://cdn.example.org/audio/Chapter%201.mp3", detail.directTracks.single().url)
    assertNull(HdAudiobooksClient.normalizeMediaUrl("http://insecure.example.org/01.mp3"))
    assertNull(HdAudiobooksClient.normalizeMediaUrl("https://user:pass@cdn.example.org/01.mp3"))
  }

  @Test
  fun buildsExpectedPageUrls() {
    assertEquals("https://hdaudiobooks.com/", HdAudiobooksClient.buildPageUrl(HdAudiobooksClient.BASE_URL, "", 1))
    assertEquals("https://hdaudiobooks.com/page/3/", HdAudiobooksClient.buildPageUrl(HdAudiobooksClient.BASE_URL, "", 3))
    assertEquals("https://hdaudiobooks.com/?s=helsreach", HdAudiobooksClient.buildPageUrl(HdAudiobooksClient.BASE_URL, "helsreach", 1))
    assertEquals("https://hdaudiobooks.com/page/2/?s=dune+messiah", HdAudiobooksClient.buildPageUrl(HdAudiobooksClient.BASE_URL, "dune messiah", 2))
  }

  @Test
  fun httpRangeMediaDataSourceProbesReadsCachesAndClosesCleanly() {
    val payload = ByteArray(1000) { idx -> (idx % 251).toByte() }
    var getCalls = 0
    val client = OkHttpClient.Builder().addInterceptor { chain ->
      val req = chain.request()
      if (req.method == "HEAD") {
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .header("Content-Length", payload.size.toString())
          .header("Accept-Ranges", "bytes")
          .body(ByteArray(0).toResponseBody())
          .build()
      } else {
        getCalls++
        val range = req.header("Range") ?: error("Expected Range header")
        val match = Regex("bytes=(\\d+)-(\\d+)").matchEntire(range)!!
        val start = match.groupValues[1].toInt()
        val end = match.groupValues[2].toInt().coerceAtMost(payload.lastIndex)
        val slice = payload.copyOfRange(start, end + 1)
        Response.Builder()
          .request(req)
          .protocol(Protocol.HTTP_1_1)
          .code(206)
          .message("Partial Content")
          .header("Content-Range", "bytes $start-$end/${payload.size}")
          .header("Content-Length", slice.size.toString())
          .body(slice.toResponseBody())
          .build()
      }
    }.build()

    val source = HttpRangeMediaDataSource(
      url = "https://cdn.example.org/book/01.mp3",
      knownSize = -1L,
      client = client,
      blockSize = 256,
      maxCachedBlocks = 4,
    )
    try {
      assertEquals(1000L, source.size)
      val out = ByteArray(300)
      // Crosses block 0 (0..255) and block 1 (256..511)
      val read = source.readAt(100L, out, 0, 300)
      assertEquals(300, read)
      for (i in 0 until 300) {
        assertEquals(payload[100 + i], out[i])
      }
      assertEquals(2, getCalls)

      // Reading again within cached blocks should incur 0 extra HTTP requests.
      val cached = ByteArray(50)
      assertEquals(50, source.readAt(150L, cached, 0, 50))
      for (i in 0 until 50) {
        assertEquals(payload[150 + i], cached[i])
      }
      assertEquals(2, getCalls)

      // EOF returns -1.
      assertEquals(-1, source.readAt(1000L, cached, 0, 50))
    } finally {
      source.close()
      client.dispatcher.executorService.shutdownNow()
      client.connectionPool.evictAll()
    }

    var closedThrown = false
    try {
      source.readAt(0L, ByteArray(10), 0, 10)
    } catch (_: IOException) {
      closedThrown = true
    }
    assertTrue(closedThrown)
  }

  @Test
  fun retainsSeriesSearchTextForRankingAndParsesH3AndRelNextPagination() {
    val html = """
      <html><body><main id="content">
        <article class="post type-post">
          <h3><a href="https://hdaudiobooks.com/fellowship/">The Fellowship of the Ring Audiobook &#8211; J.R.R. Tolkien (The Lord of the Rings)</a></h3>
        </article>
        <div class="nav-previous"><a href="https://hdaudiobooks.com/page/2/?s=lord+of+the+rings" rel="next">Older posts</a></div>
      </main></body></html>
    """.trimIndent()

    val page = HdAudiobooksClient.parseListHtml(html)
    assertTrue(page.hasMore)
    val book = page.books.single()
    assertEquals("The Fellowship of the Ring", book.title)
    assertEquals("J.R.R. Tolkien", book.author)
    assertTrue(book.searchText.contains("The Lord of the Rings"))

    val unrelated = AudioBookItem(
      title = "Unrelated Story",
      author = "Other Author",
      detailUrl = "https://example.org/other",
      source = AudioBookSource.LIBRIVOX,
      providerId = "other",
    )
    val ranked = com.example.audiotorrent.data.catalog.AudiobookCatalog.rank(
      listOf(unrelated, book),
      "Lord of the Rings",
    )
    assertEquals(book.providerId, ranked.first().providerId)
  }
}
