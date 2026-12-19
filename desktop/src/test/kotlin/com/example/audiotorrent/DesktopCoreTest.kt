package com.example.audiotorrent

import android.webkit.CookieManager
import com.example.audiotorrent.data.BookmarkEntry
import com.example.audiotorrent.data.SavedDirectTrack
import com.example.audiotorrent.data.SavedTorrent
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.WishlistBook
import com.example.audiotorrent.data.lyrics.*
import com.example.audiotorrent.desktop.DesktopPaths
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DesktopCoreTest {
  @get:Rule val temp = TemporaryFolder()

  @Test
  fun databaseSupportsV10CrudAndCascadeDelete() {
    val dbFile = File(temp.root, "test.db")
    val imgDir = File(temp.root, "images")
    TorrentDatabase(dbFile, imgDir).use { db ->
      db.saveTorrent(SavedTorrent("abc123", "Dune", 1000L, "magnet:?xt=urn:btih:0000000000000000000000000000000000000000", null, "https://example.com/c.jpg"))
      assertEquals("Dune", db.getTorrent("abc123")?.name)

      db.savePlaybackPosition("abc123", 0, 12_000L, 60_000L)
      assertEquals(12_000L, db.getPlaybackPosition("abc123", 0))
      db.recordPlaybackHistory("abc123", 0, "Ch 1.mp3", 12_000L, 60_000L)
      assertTrue(db.getOrganizedHistory().isNotEmpty())

      db.saveRecentSearch("Project Hail Mary")
      assertEquals(listOf("Project Hail Mary"), db.getRecentSearches(5))

      val bmId = db.addBookmark(BookmarkEntry(infoHash = "abc123", fileIndex = 0, chapterTitle = "Ch 1", positionMs = 5_000L, note = "Great quote"))
      assertTrue(bmId > 0L)
      assertEquals(1, db.getBookmarks("abc123").size)

      db.addToWishlist(WishlistBook("wish1", "Foundation", "Asimov", null, "magnet:?xt=urn:btih:1111111111111111111111111111111111111111"))
      assertEquals(1, db.getWishlist().size)

      db.saveTorrent(SavedTorrent("http:book1", "Direct Book", 2000L, null, null, null))
      db.saveDirectTracks("http:book1", listOf(SavedDirectTrack("http:book1", 0, "Part 1", "https://example.com/1.mp3", 1000L, 0L, true)))
      assertEquals(1, db.getDirectTracks("http:book1").size)

      val store = ReadAlongStore(db)
      val stored = StoredReadAlongBook(
        id = "book_1",
        book = EpubBook(
          title = "Dune",
          author = "Frank Herbert",
          chapters = listOf(EpubChapter(1, "c1", "c1.xhtml", "Chapter 1", "A beginning is the time for taking the most delicate care.", 11, images = listOf(ChapterImagePlacement("img1", 0, "Map")))),
          imageAssets = mapOf("img1" to BookImageAsset("img1", "image/png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4), 100, 100)),
        ),
        fileName = "dune.epub",
      )
      val track = ReadAlongTrack("abc123", 0)
      store.attach(track, stored, setOf(0))
      val loaded = store.book(track)
      assertNotNull(loaded)
      assertEquals(1, loaded!!.book.chapters.first().images.size)
      assertTrue(File(loaded.book.chapters.first().images.first().filePath).isFile)

      db.deleteTorrent("abc123")
      assertNull(db.getTorrent("abc123"))
      assertNull(store.book(track))
      assertTrue(db.getBookmarks("abc123").isEmpty())
    }
  }

  @Test
  fun whisperWavEncoderAndJsonParserWork() {
    val pcm = FloatArray(16_000) { i -> kotlin.math.sin(i * 0.05).toFloat() * 0.5f }
    val wav = DesktopWhisperEngine.encodeWav16kMono(pcm)
    assertEquals(44 + pcm.size * 2, wav.size)
    assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
    assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
    val sr = ByteBuffer.wrap(wav, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
    assertEquals(16_000, sr)

    val json = """{"segments":[{"start":0.0,"end":2.0,"text":"Hello world from AudioTorrent."}]}"""
    val words = DesktopWhisperEngine.parseVerboseJsonWords(json)
    assertEquals(4, words.size)
    assertEquals("Hello", words.first().text)
    assertTrue(words.last().endMs >= 1900L)

    val wordLevelJson = """{"segments":[{"start":0.0,"end":1.0,"words":[{"word":" Test","start":0.1,"end":0.4},{"word":" OK","start":0.5,"end":0.9}]}]}"""
    val exactWords = DesktopWhisperEngine.parseVerboseJsonWords(wordLevelJson)
    assertEquals(2, exactWords.size)
    assertEquals(100L, exactWords[0].startMs)
    assertEquals(900L, exactWords[1].endMs)
  }

  @Test
  fun desktopPdfExtractorReadsRealPdfText() {
    val out = ByteArrayOutputStream()
    PDDocument().use { doc ->
      val page = PDPage()
      doc.addPage(page)
      PDPageContentStream(doc, page).use { cs ->
        cs.beginText()
        cs.setFont(PDType1Font.HELVETICA, 12f)
        cs.newLineAtOffset(50f, 700f)
        cs.showText("This is a test PDF document created in memory with enough selectable English words to pass validation cleanly for AudioTorrent Desktop.")
        cs.endText()
      }
      doc.save(out)
    }
    val book = BookImport.book(out.toByteArray(), "sample.pdf")
    assertTrue(book.chapters.isNotEmpty())
    assertTrue(book.chapters.first().text.contains("AudioTorrent Desktop"))
  }

  @Test
  fun cookieManagerStoresAndMatchesDomains() {
    DesktopPaths.initPortableEnvironment()
    val cm = CookieManager.getInstance()
    cm.setCookie("https://welib.gl/search", "cf_test=ok123; Path=/; Secure")
    val header = cm.getCookie("https://welib.gl/md5/abc")
    assertNotNull(header)
    assertTrue(header!!.contains("cf_test=ok123"))
  }

  @Test
  fun allThreeWhisperModelsExistAndMatchExactSizes() {
    val modelsDir = File(System.getProperty("user.dir"), "build-inputs/models").takeIf { it.isDirectory }
      ?: DesktopPaths.bundledModelsDir
    SpeechModelTier.entries.forEach { tier ->
      val file = File(modelsDir, tier.fileName)
      assertTrue("Missing bundled model: ${file.absolutePath}", file.isFile)
      assertEquals("Unexpected size for ${tier.fileName}", tier.exactBytes, file.length())
    }
  }
}
