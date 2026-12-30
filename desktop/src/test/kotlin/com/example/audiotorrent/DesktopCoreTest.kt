package com.example.audiotorrent

import android.webkit.CookieManager
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.BookmarkEntry
import com.example.audiotorrent.data.PreviewFile
import com.example.audiotorrent.data.SavedDirectTrack
import com.example.audiotorrent.data.SavedTorrent
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentFileKind
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.WishlistBook
import com.example.audiotorrent.data.lyrics.*
import com.example.audiotorrent.data.resolveReadAlongAttachScope
import androidx.compose.ui.graphics.Color
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.desktop.DesktopPaths
import com.example.audiotorrent.desktop.DesktopPdfSession
import com.example.audiotorrent.desktop.DesktopTorrentFileActions
import com.example.audiotorrent.desktop.DesktopWindowChrome
import com.example.audiotorrent.desktop.desktopPlayedFilterLabel
import java.awt.image.BufferedImage
import com.example.audiotorrent.torrent.TorrentEngine
import kotlinx.coroutines.runBlocking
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
import java.sql.DriverManager
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DesktopCoreTest {
  @get:Rule val temp = TemporaryFolder()

  @Test
  fun databaseSupportsV11CrudCompletionHistoryAndCascadeDelete() {
    val dbFile = File(temp.root, "test.db")
    val imgDir = File(temp.root, "images")
    TorrentDatabase(dbFile, imgDir).use { db ->
      db.saveTorrent(SavedTorrent("abc123", "Dune", 1000L, "magnet:?xt=urn:btih:0000000000000000000000000000000000000000", null, "https://example.com/c.jpg"))
      db.saveTorrent(SavedTorrent("def456", "Foundation", 1500L, "magnet:?xt=urn:btih:1111111111111111111111111111111111111111", null, null))
      assertEquals("Dune", db.getTorrent("abc123")?.name)

      db.savePlaybackPosition("abc123", 0, 12_000L, 60_000L)
      assertEquals(12_000L, db.getPlaybackPosition("abc123", 0))
      assertFalse(db.getAllPlaybackStates("abc123")[0]!!.completed)

      // 95%+ auto-completion
      db.savePlaybackPosition("abc123", 1, 58_000L, 60_000L)
      assertTrue(db.getAllPlaybackStates("abc123")[1]!!.completed)

      // Manual mark played with preserveOrder=true must NOT hijack Continue Listening
      db.setFilePlayed("def456", 0, played = true, durationMs = 100_000L, preserveOrder = true)
      assertTrue(db.getAllPlaybackStates("def456")[0]!!.completed)
      val history = db.getListeningHistory(10)
      assertEquals(1, history.size)
      assertEquals("abc123", history.first().infoHash)

      // Manual mark unplayed clears playback_state row
      db.setFilePlayed("def456", 0, played = false)
      assertNull(db.getAllPlaybackStates("def456")[0])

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

      // Prune corrupted timings without disturbing valid timings
      store.saveWindow(
        track, "book_1", 0L, 20_000L,
        listOf(TimedLine(101L, 0L, 100L, ""), TimedLine(102L, 2_000L, 5_000L, "")),
        complete = true,
      )
      store.pruneCorruptedTimings(track, "book_1", listOf(101L), listOf(0L))
      val remaining = store.timings(track, "book_1")
      assertEquals(listOf(102L), remaining.map { it.id })
      assertTrue(store.windows(track, "book_1").isEmpty())

      db.deleteTorrent("abc123")
      assertNull(db.getTorrent("abc123"))
      assertNull(store.book(track))
      assertTrue(db.getBookmarks("abc123").isEmpty())
    }
  }

  @Test
  fun databaseMigratesLegacyV10SchemaToV11() {
    val dbFile = File(temp.root, "legacy_v10.db")
    Class.forName("org.sqlite.JDBC")
    DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
      conn.createStatement().use { st ->
        st.execute(
          "CREATE TABLE playback_state (info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, " +
            "position_ms INTEGER NOT NULL, duration_ms INTEGER NOT NULL, updated_at INTEGER NOT NULL, PRIMARY KEY (info_hash, file_index))"
        )
        st.execute("INSERT INTO playback_state VALUES ('h1', 0, 5000, 60000, 123456)")
        st.execute("PRAGMA user_version = 10")
      }
    }
    TorrentDatabase(dbFile, File(temp.root, "imgs")).use { db ->
      val states = db.getAllPlaybackStates("h1")
      assertEquals(5_000L, states[0]?.positionMs)
      assertFalse(states[0]!!.completed)
      db.setFilePlayed("h1", 0, played = true, durationMs = 60_000L, preserveOrder = true)
      assertTrue(db.getAllPlaybackStates("h1")[0]!!.completed)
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
  fun desktopPdfExtractorAndPageRendererWork() {
    val pdfFile = File(temp.root, "sample.pdf")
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
      doc.save(pdfFile)
    }
    val book = BookImport.book(pdfFile.readBytes(), "sample.pdf")
    assertTrue(book.chapters.isNotEmpty())
    assertTrue(book.chapters.first().text.contains("AudioTorrent Desktop"))

    DesktopPdfSession(pdfFile).use { session ->
      assertEquals(1, session.pageCount)
      val bmp = session.renderPage(0, maxSidePx = 600)
      assertNotNull(bmp)
      assertTrue(bmp!!.width > 100 && bmp.height > 100)
    }
  }

  @Test
  fun desktopTorrentFileActionsHandlesEncodingsSafetyAndCopy() = runBlocking {
    val nfoFile = File(temp.root, "release.nfo")
    // CP437 box drawing byte 0xC4 + ASCII text (invalid UTF-8 triggers CP437 fallback)
    nfoFile.writeBytes(byteArrayOf(0xC4.toByte(), 0xC4.toByte(), ' '.code.toByte(), 'O'.code.toByte(), 'K'.code.toByte()))
    val nfoPreview = DesktopTorrentFileActions.readTextPreview(nfoFile)
    assertEquals("CP437", nfoPreview.encodingLabel)
    assertTrue(nfoPreview.lines.first().endsWith(" OK"))

    val utf16File = File(temp.root, "notes.txt")
    val utf16Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Hello\nWorld".toByteArray(Charsets.UTF_16LE)
    utf16File.writeBytes(utf16Bytes)
    val utf16Preview = DesktopTorrentFileActions.readTextPreview(utf16File)
    assertEquals("UTF-16LE", utf16Preview.encodingLabel)
    assertEquals(listOf("Hello", "World"), utf16Preview.lines)

    val bigFile = File(temp.root, "big.log")
    bigFile.writeText("A".repeat(2048))
    val trunc = DesktopTorrentFileActions.readTextPreview(bigFile, maxBytes = 256)
    assertTrue(trunc.truncated)
    assertEquals(256, trunc.previewBytes)
    assertEquals(2048L, trunc.totalBytes)

    // Executable safety guard
    assertTrue(DesktopTorrentFileActions.isBlockedExternalOpen("setup.exe"))
    assertTrue(DesktopTorrentFileActions.isBlockedExternalOpen("script.ps1"))
    assertTrue(DesktopTorrentFileActions.isBlockedExternalOpen("app.apk"))
    assertFalse(DesktopTorrentFileActions.isBlockedExternalOpen("booklet.pdf"))
    assertFalse(DesktopTorrentFileActions.isBlockedExternalOpen("map.png"))

    val copyDest = File(temp.root, "exported/copied.log")
    val copied = DesktopTorrentFileActions.saveCopyToFile(bigFile, copyDest).getOrThrow()
    assertEquals(2048L, copied)
    assertEquals(bigFile.readText(), copyDest.readText())
  }

  @Test
  fun nonAudioPreviewScopeAndMagnetBase32Work() {
    // Base32 btih ("A" * 32 -> 20 zero bytes -> 40 '0' hex chars)
    assertEquals("0".repeat(40), TorrentEngine.extractInfoHash("magnet:?xt=urn:btih:${"A".repeat(32)}"))
    assertEquals("abcdef0123456789abcdef0123456789abcdef01", TorrentEngine.extractInfoHash("magnet:?xt=urn:btih:ABCDEF0123456789ABCDEF0123456789ABCDEF01&dn=Test"))

    // Non-audio-only torrent preview summary
    val preview = TorrentPreview(
      title = "Companion Maps",
      sourceLabel = "Torrent file",
      totalBytes = 10_000L,
      files = listOf(
        PreviewFile(0, "Maps/world.pdf", "world.pdf", 6_000L, isAudio = false),
        PreviewFile(1, "Maps/glossary.epub", "glossary.epub", 4_000L, isAudio = false),
      ),
    )
    assertEquals(0, preview.audioFiles.size)
    assertEquals(2, preview.nonAudioCount)
    assertTrue(preview.formatSummary.contains("PDF"))
    assertTrue(preview.formatSummary.contains("EPUB"))

    // Multi-folder Read-Along attach scope
    val audio = listOf(
      AudioFile(0, "Root/Book1/01.mp3", "01.mp3", 100L, 100L, isAudio = true),
      AudioFile(1, "Root/Book2/01.mp3", "01.mp3", 100L, 100L, isAudio = true),
    )
    val companion = AudioFile(2, "Root/Book1/book1.fb2.zip", "book1.fb2.zip", 50L, 50L, isAudio = false)
    assertEquals(TorrentFileKind.EBOOK, companion.fileKind)
    assertTrue(companion.canAttachToReadAlong)
    assertTrue(companion.canViewInApp)
    val scope = resolveReadAlongAttachScope(audio, companion)
    assertTrue(scope.hasDistinctFolderSubset)
    assertEquals(setOf(0), scope.matchingFolderIndices)
    assertEquals(setOf(0, 1), scope.allAudioIndices)

    // TXT.ZIP BookImport support
    val zipOut = ByteArrayOutputStream()
    ZipOutputStream(zipOut).use { zos ->
      zos.putNextEntry(ZipEntry("story.txt"))
      zos.write("Chapter 1\n\nThis is a zipped text book for AudioTorrent Desktop testing.".toByteArray(Charsets.UTF_8))
      zos.closeEntry()
    }
    val imported = BookImport.book(zipOut.toByteArray(), "story.txt.zip")
    assertTrue(imported.chapters.isNotEmpty())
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

  @Test
  fun v080DesktopParityCoversLastPlayedSortPersistentSortReSyncAndRandombook() {
    val dbFile = File(temp.root, "parity_v080.db")
    val imgDir = File(temp.root, "parity_imgs")
    TorrentDatabase(dbFile, imgDir).use { db ->
      db.saveTorrent(SavedTorrent("h1", "Alpha", 1000L, null, null, null))
      db.saveTorrent(SavedTorrent("h2", "Beta", 2000L, null, null, null))
      db.saveTorrent(SavedTorrent("h3", "Gamma", 1500L, null, null, null))
      db.savePlaybackPosition("h1", 0, 10_000L, 60_000L)
      // Manual preserveOrder mark must not hijack lastPlayedAt
      db.setFilePlayed("h3", 0, played = true, durationMs = 60_000L, preserveOrder = true)

      val ts = db.getBookSortTimestamps()
      assertTrue((ts["h1"]?.lastPlayedAt ?: 0L) > 0L)
      assertEquals(0L, ts["h3"]?.lastPlayedAt ?: -1L)
      val books = listOf(
        com.example.audiotorrent.data.TorrentUi("h2", "Beta", "Ready", 0f, 0L, 0L, 0, 0, 0L, 0L, true, emptyList()),
        com.example.audiotorrent.data.TorrentUi("h3", "Gamma", "Ready", 0f, 0L, 0L, 0, 0, 0L, 0L, true, emptyList()),
        com.example.audiotorrent.data.TorrentUi("h1", "Alpha", "Ready", 0f, 0L, 0L, 0, 0, 0L, 0L, true, emptyList()),
      )
      val ordered = com.example.audiotorrent.data.sortLibraryBooks(books, ts, activeInfoHash = null)
      assertEquals(listOf("h1", "h2", "h3"), ordered.map { it.infoHash })

      // ReadAlongStore retryWindowsRange + replaceWindowTimings
      val store = ReadAlongStore(db)
      val track = ReadAlongTrack("h1", 0)
      val stored = StoredReadAlongBook(
        "b1",
        EpubBook("Test", "Author", listOf(EpubChapter(1, "c1", "c1.xhtml", "Ch 1", "One. Two.", 2))),
        "test.epub",
      )
      store.attach(track, stored, setOf(0))
      store.saveWindow(track, "b1", 0L, 20_000L, listOf(TimedLine(1L, 1_000L, 3_000L, "")), complete = true)
      store.saveWindow(track, "b1", 20_000L, 40_000L, listOf(TimedLine(2L, 21_000L, 24_000L, "")), complete = true)
      store.retryWindowsRange(track, "b1", 0L, 40_000L, clearTimingsInRange = false)
      assertTrue(store.windows(track, "b1").isEmpty())
      assertEquals(2, store.timings(track, "b1").size)
      store.replaceWindowTimings(track, "b1", 0L, 20_000L, listOf(TimedLine(10L, 2_000L, 5_000L, "")), complete = true)
      assertEquals(listOf(10L, 2L), store.timings(track, "b1").map { it.id })
    }

    // Randombook JSON parser works cleanly on Desktop JVM
    val rbJson = """{"result":{"books":[{"id":"42","title":"Dune","description":"","author":["Frank Herbert"],"year":1965,"language":"eng","fileExtension":"epub","fileSize":1500000}],"total":1},"isError":false}"""
    val rbResults = RandombookClient.parseSearchJson(rbJson)
    assertEquals(1, rbResults.size)
    assertEquals(TextProvider.RANDOMBOOK, rbResults.single().provider)
    assertEquals("English", rbResults.single().language)
    assertEquals("0.9.1", DesktopPaths.APP_VERSION)
    assertEquals(21, DesktopPaths.APP_BUILD)
  }

  @Test
  fun desktopStudioChromePreferencesAndReadAlongHelpersWork() {
    DesktopPaths.initPortableEnvironment()

    // Win32 COLORREF is 0x00BBGGRR
    val colorRef = DesktopWindowChrome.toWin32ColorRef(Color(red = 0x12 / 255f, green = 0x34 / 255f, blue = 0x56 / 255f))
    assertEquals(0x00563412, colorRef)

    // Progressive bicubic downscaling respects target dimensions cleanly
    val largeImg = BufferedImage(2400, 1200, BufferedImage.TYPE_INT_ARGB)
    val scaled = DesktopWindowChrome.downscaleHighQuality(largeImg, targetWidth = 600, targetHeight = 300)
    assertEquals(600, scaled.width)
    assertEquals(300, scaled.height)

    // Window bounds clamping enforces minimum size and valid dimensions
    val clamped = DesktopWindowChrome.clampBounds(
      widthDp = 400,
      heightDp = 300,
      xDp = -500,
      yDp = -200,
      screenWidthDp = 1536,
      screenHeightDp = 824,
    )
    assertEquals(DesktopWindowChrome.MIN_WIDTH_DP, clamped.widthDp)
    assertEquals(DesktopWindowChrome.MIN_HEIGHT_DP, clamped.heightDp)
    assertTrue((clamped.xDp ?: -999) >= -40)
    assertTrue((clamped.yDp ?: -999) >= 0)

    // Reader preferences default to Full width and persist playerMode & columnWidth
    assertEquals(ReaderColumnWidth.FULL, ReaderColumnWidth.fromPersisted(null))
    assertNull(ReaderColumnWidth.FULL.maxWidthDp)
    val prefs = ReaderPreferences()
    val prevMode = prefs.playerMode.value
    val prevWidth = prefs.columnWidth.value
    try {
      prefs.setPlayerMode(DesktopPlayerMode.FOCUS_READER)
      prefs.setColumnWidth(ReaderColumnWidth.NARROW)
      val reloaded = ReaderPreferences()
      assertEquals(DesktopPlayerMode.FOCUS_READER, reloaded.playerMode.value)
      assertEquals(ReaderColumnWidth.NARROW, reloaded.columnWidth.value)
    } finally {
      prefs.setPlayerMode(prevMode)
      prefs.setColumnWidth(prevWidth)
    }

    // Truthful played filter labels (matching Android TorrentScreen.filePlayedFilterLabel)
    assertEquals("Started (3)", desktopPlayedFilterLabel(playedCount = 0, touchedCount = 3))
    assertEquals("Active (5)", desktopPlayedFilterLabel(playedCount = 2, touchedCount = 5))
    assertEquals("Played (5)", desktopPlayedFilterLabel(playedCount = 5, touchedCount = 5))
  }

  @Test
  fun readAlongRepositorySearchChapterLookupAndCorrectionWorkflowWork() = runBlocking {
    DesktopPaths.initPortableEnvironment()
    val dbFile = File(temp.root, "ra_studio.db")
    val imgDir = File(temp.root, "ra_imgs")
    TorrentDatabase(dbFile, imgDir).use { db ->
      db.saveTorrent(SavedTorrent("h_ra", "Helsreach", 1000L, null, null, null))
      val store = ReadAlongStore(db)
      val prefs = ReaderPreferences()
      val repo = DesktopReadAlongRepository(db, BookCatalogMetadata(), prefs)
      val track = ReadAlongTrack("h_ra", 0)
      val book = EpubBook(
        title = "Helsreach",
        author = "Aaron Dembski-Bowden",
        chapters = listOf(
          EpubChapter(1, "c1", "c1.xhtml", "Chapter I", "I will die on this world. The hive burns around us.", 11),
          EpubChapter(2, "c2", "c2.xhtml", "Chapter II", "Grimaldus raised his crozius. The Templars stood firm.", 9),
        ),
      )
      val stored = StoredReadAlongBook("h_ra:test1", book, "helsreach.epub")
      store.attach(track, stored, setOf(0))

      repo.onTrackChanged(
        DesktopTrackSnapshot(
          infoHash = "h_ra",
          fileIndex = 0,
          title = "Helsreach",
          audioSourceUrlOrPath = "",
          positionMs = 45_000L,
          durationMs = 120_000L,
          isPlaying = false,
          speed = 1f,
          files = listOf(AudioFile(0, "Helsreach.m4b", "Helsreach.m4b", 1000L, 1000L, isAudio = true)),
        )
      )
      // Wait briefly for async loadTrack coroutine to populate lines & paragraphs
      var attempts = 0
      while (repo.state.value.paragraphs.isEmpty() && attempts < 40) {
        kotlinx.coroutines.delay(25)
        attempts++
      }
      val state = repo.state.value
      assertTrue("Expected paragraphs loaded, phase=${state.phase}", state.paragraphs.isNotEmpty())
      val initialParagraphs = state.paragraphs
      val hits = repo.searchInBook("Grimaldus")
      assertEquals(1, hits.size)
      assertEquals(2, hits.first().chapterIndex)

      val ch2First = repo.firstSentenceIdForChapter(2)
      assertNotNull(ch2First)

      // Begin correction -> select target sentence -> cancel cleans up state
      repo.beginCorrection()
      assertTrue(repo.state.value.correction.isEditing)
      repo.selectCorrectionSentence(ch2First!!)
      assertEquals(ch2First, repo.state.value.correction.target?.sentenceId)
      repo.cancelCorrection()
      assertFalse(repo.state.value.correction.isEditing)
      // Cached paragraphs remain identical reference across state updates
      assertSame(initialParagraphs, repo.state.value.paragraphs)

      repo.close()
    }
  }
}
