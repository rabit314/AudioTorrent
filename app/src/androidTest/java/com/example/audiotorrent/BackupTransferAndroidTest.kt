package com.example.audiotorrent

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.BookmarkEntry
import com.example.audiotorrent.data.FileSortOrder
import com.example.audiotorrent.data.SavedDirectTrack
import com.example.audiotorrent.data.SavedTorrent
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.WishlistBook
import com.example.audiotorrent.data.backup.AndroidBackupAccess
import com.example.audiotorrent.data.backup.BackupBookStats
import com.example.audiotorrent.data.backup.BackupBookSummary
import com.example.audiotorrent.data.backup.BackupConflictStrategy
import com.example.audiotorrent.data.backup.BackupExportOptions
import com.example.audiotorrent.data.backup.BackupExportPreview
import com.example.audiotorrent.data.backup.BackupImportOptions
import com.example.audiotorrent.data.backup.BackupInspectResult
import com.example.audiotorrent.data.backup.BackupManifest
import com.example.audiotorrent.data.backup.BackupPlatform
import com.example.audiotorrent.data.backup.BackupSection
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import com.example.audiotorrent.data.lyrics.BookImageAsset
import com.example.audiotorrent.data.lyrics.ChapterImagePlacement
import com.example.audiotorrent.data.lyrics.EpubBook
import com.example.audiotorrent.data.lyrics.EpubChapter
import com.example.audiotorrent.data.lyrics.ReadAlongStore
import com.example.audiotorrent.data.lyrics.ReadAlongTrack
import com.example.audiotorrent.data.lyrics.ReaderPreferences
import com.example.audiotorrent.data.lyrics.StoredReadAlongBook
import com.example.audiotorrent.data.lyrics.TextSyncSource
import com.example.audiotorrent.data.lyrics.TimedLine
import com.example.audiotorrent.ui.backup.BackupExportDialog
import com.example.audiotorrent.ui.backup.BackupImportPreviewDialog
import com.example.audiotorrent.ui.library.LibraryScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BackupTransferAndroidTest {
  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun androidSqliteV11RoundTripIncludesRepeatedImagesHistoryUpsertDateTimeFilenameAndLightweightPreview() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "backup_test_${UUID.randomUUID()}.db"
    val db = TorrentDatabase(context, databaseName = dbName)
    val meta = BookCatalogMetadata(context)
    val prefs = ReaderPreferences(context)
    val discovery = HomeDiscoveryFeed { _, _, _ -> error("Unused") }
    val backupFile = File(context.cacheDir, "test_${UUID.randomUUID()}.atbackup")
    val directId = "http:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    val hash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

    try {
      db.saveTorrent(SavedTorrent(hash, "Raw Torrent Name", 100L, "magnet:?xt=urn:btih:$hash", byteArrayOf(5, 6, 7), "https://example.com/c.jpg"))
      db.saveTorrent(SavedTorrent(directId, "Direct Book", 200L, null, null, null))
      db.saveDirectTracks(directId, listOf(SavedDirectTrack(directId, 0, "Ch 1", "https://example.com/1.mp3", 5000L, 5000L, true)))
      db.setFilePlayed(hash, 0, played = true, durationMs = 60_000L)
      db.recordPlaybackHistory(hash, 0, "Chapter 1", 60_000L, 60_000L)
      db.addBookmark(BookmarkEntry(infoHash = hash, fileIndex = 0, chapterTitle = "Ch 1", positionMs = 12_000L, note = "Note"))
      db.addToWishlist(WishlistBook("wl1", "Wish", "Author", null, "magnet:?xt=urn:btih:cccccccccccccccccccccccccccccccccccccccc"))
      meta.save(hash, "Clean Test Book")
      meta.saveFileSortOrder(hash, FileSortOrder.NATURAL_PATH)

      // Attach EPUB where the SAME image asset is referenced in BOTH Chapter 0 and Chapter 1!
      val store = ReadAlongStore(db)
      val book = StoredReadAlongBook(
        id = "ra-test-1",
        book = EpubBook(
          title = "Clean Test Book",
          author = "Author",
          chapters = listOf(
            EpubChapter(0, "c0", "c0.xhtml", "One", "Hello world.", 2, listOf(ChapterImagePlacement("i1", 0, "Img 1"))),
            EpubChapter(1, "c1", "c1.xhtml", "Two", "Second chapter.", 2, listOf(ChapterImagePlacement("i1", 0, "Img 2"))),
          ),
          imageAssets = mapOf("i1" to BookImageAsset("i1", "image/png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3), 64, 64)),
        ),
        fileName = "test.epub",
        source = TextSyncSource.NARRATION,
      )
      store.attach(ReadAlongTrack(hash, 0), book, setOf(0))
      store.saveWindow(ReadAlongTrack(hash, 0), "ra-test-1", 0L, 20_000L, listOf(TimedLine(1L, 0L, 2000L, "")))

      val access = AndroidBackupAccess(
        context = context,
        database = db,
        catalogMetadata = meta,
        readerPreferences = prefs,
        homeDiscovery = discovery,
        onReloadTorrents = { _, _, _ -> },
        onReloadDirectBooks = { },
        onReloadReadAlong = { },
        onDataImported = { },
      )

      // Verify date + time default export filename format.
      val defaultName = access.defaultExportFileName()
      assertTrue(
        "Expected yyyy-MM-dd_HH-mm-ss filename, got $defaultName",
        Regex("^AudioTorrent-backup-\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}\\.atbackup$").matches(defaultName),
      )

      // Verify lightweight SQLite preview computes exact per-book stats and clean titles.
      val preview = access.buildExportPreview().getOrThrow()
      assertEquals(2, preview.books.size)
      assertEquals("Clean Test Book", preview.books.first { it.infoHash == hash }.title)
      assertEquals(1, preview.countsForSelection(setOf(directId))[BackupSection.LIBRARY])
      assertEquals(0, preview.countsForSelection(setOf(directId))[BackupSection.BOOKMARKS])
      assertEquals(0, preview.countsForSelection(setOf(directId))[BackupSection.READ_ALONG_BOOKS])

      val res = access.exportToUri(android.net.Uri.fromFile(backupFile), BackupExportOptions(BackupSection.entries.toSet()))
      assertTrue(res.isSuccess)

      // Fresh database simulating second phone
      val db2Name = "backup_dst_${UUID.randomUUID()}.db"
      val db2 = TorrentDatabase(context, databaseName = db2Name)
      try {
        // Seed older history row for (hash, 0) so we verify PREFER_NEWER upserts with 0 duplicates!
        db2.saveTorrent(SavedTorrent(hash, "Clean Test Book", 50L, null, null, null))
        db2.recordPlaybackHistory(hash, 0, "Old Chapter 1", 10_000L, 60_000L)

        var reloadedTorrents: Set<String> = emptySet()
        var reloadedDirect: Set<String> = emptySet()
        val access2 = AndroidBackupAccess(
          context = context,
          database = db2,
          catalogMetadata = meta,
          readerPreferences = prefs,
          homeDiscovery = discovery,
          onReloadTorrents = { hashes, _, _ -> reloadedTorrents = hashes },
          onReloadDirectBooks = { ids -> reloadedDirect = ids },
          onReloadReadAlong = { },
          onDataImported = { },
        )
        val inspect = access2.inspectFile(backupFile).getOrThrow()
        assertEquals(1, inspect.newBooks.size)
        assertEquals(1, inspect.overlappingBooks.size)

        val summary = access2.importFromFile(
          backupFile,
          BackupImportOptions(BackupSection.entries.toSet() - BackupSection.PREFERENCES, BackupConflictStrategy.PREFER_NEWER),
        ).getOrThrow()
        assertEquals(1, summary.booksAdded)
        // hash had null torrentBytes locally -> backfilled bytes MUST trigger torrent reload!
        assertEquals(setOf(hash), reloadedTorrents)
        assertEquals(setOf(directId), reloadedDirect)
        assertTrue(db2.getAllPlaybackStates(hash)[0]?.completed == true)
        val importedTrack = db2.getDirectTracks(directId).single()
        assertEquals(0L, importedTrack.downloadedBytes)
        assertFalse(importedTrack.wanted)
        assertEquals(1, db2.getBookmarks(hash).size)
        assertEquals(1, db2.getWishlist().size)
        // Zero duplicate history rows for (hash, 0)!
        val historyCount = db2.readableDatabase.rawQuery(
          "SELECT COUNT(*) FROM playback_history WHERE info_hash = ? AND file_index = 0",
          arrayOf(hash),
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        assertEquals(1, historyCount)
        // Repeated image asset in Chapter 0 AND Chapter 1 must survive promotion intact on disk!
        val restoredBook = ReadAlongStore(db2).book(ReadAlongTrack(hash, 0))
        assertEquals("Clean Test Book", restoredBook?.book?.title)
        val ch0Img = restoredBook?.book?.chapters?.get(0)?.images?.single()?.filePath.orEmpty()
        val ch1Img = restoredBook?.book?.chapters?.get(1)?.images?.single()?.filePath.orEmpty()
        assertTrue("Chapter 0 image missing at $ch0Img", File(ch0Img).isFile)
        assertTrue("Chapter 1 image missing at $ch1Img", File(ch1Img).isFile)
      } finally {
        db2.close()
        context.deleteDatabase(db2Name)
      }
    } finally {
      meta.remove(hash)
      meta.remove(directId)
      backupFile.delete()
      db.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun androidSqliteReadAlongBooksOnlyAndWhisperScriptOnlyRoundTripsWork() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "backup_ra_src_${UUID.randomUUID()}.db"
    val db = TorrentDatabase(context, databaseName = dbName)
    val meta = BookCatalogMetadata(context)
    val prefs = ReaderPreferences(context)
    val discovery = HomeDiscoveryFeed { _, _, _ -> error("Unused") }
    val booksOnlyFile = File(context.cacheDir, "books_only_${UUID.randomUUID()}.atbackup")
    val syncOnlyFile = File(context.cacheDir, "sync_only_${UUID.randomUUID()}.atbackup")
    val hashEpub = "1111111111111111111111111111111111111111"
    val hashScript = "2222222222222222222222222222222222222222"

    try {
      db.saveTorrent(SavedTorrent(hashEpub, "Epub Book", 100L, "magnet:?xt=urn:btih:$hashEpub", byteArrayOf(1, 2), null))
      db.saveTorrent(SavedTorrent(hashScript, "Script Book", 200L, "magnet:?xt=urn:btih:$hashScript", byteArrayOf(3, 4), null))
      val store = ReadAlongStore(db)
      store.attach(
        ReadAlongTrack(hashEpub, 0),
        StoredReadAlongBook(
          id = "ra-epub",
          book = EpubBook("Epub Book", "Author", listOf(EpubChapter(0, "c0", "c0.xhtml", "Ch 1", "Opening sentence.", 2))),
          fileName = "epub.epub",
          source = TextSyncSource.NARRATION,
        ),
        setOf(0),
      )
      store.attach(
        ReadAlongTrack(hashScript, 0),
        StoredReadAlongBook(
          id = "script:$hashScript:0",
          book = EpubBook("Script Book", "Transcribed by Whisper", listOf(EpubChapter(1, "script_1", "script", "Part 1", "", 0))),
          fileName = "generated-script.txt",
          source = TextSyncSource.WHISPER_SCRIPT,
        ),
        setOf(0),
      )
      store.saveWindow(
        ReadAlongTrack(hashScript, 0),
        "script:$hashScript:0",
        0L,
        20_000L,
        listOf(TimedLine(42L, 500L, 3500L, "Generated Whisper line.")),
        persistText = true,
      )

      val srcAccess = AndroidBackupAccess(
        context, db, meta, prefs, discovery,
        onReloadTorrents = { _, _, _ -> }, onReloadDirectBooks = {}, onReloadReadAlong = {}, onDataImported = {},
      )
      srcAccess.exportToUri(
        android.net.Uri.fromFile(booksOnlyFile),
        BackupExportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_BOOKS)),
      ).getOrThrow()
      srcAccess.exportToUri(
        android.net.Uri.fromFile(syncOnlyFile),
        BackupExportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_SYNC)),
      ).getOrThrow()

      val db2Name = "backup_ra_dst_${UUID.randomUUID()}.db"
      val db2 = TorrentDatabase(context, databaseName = db2Name)
      try {
        val dstAccess = AndroidBackupAccess(
          context, db2, meta, prefs, discovery,
          onReloadTorrents = { _, _, _ -> }, onReloadDirectBooks = {}, onReloadReadAlong = {}, onDataImported = {},
        )
        // 1. Import READ_ALONG_BOOKS without READ_ALONG_SYNC -> EPUB must be immediately visible via ReadAlongStore.book()!
        dstAccess.importFromFile(
          booksOnlyFile,
          BackupImportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_BOOKS)),
        ).getOrThrow()
        val dstStore = ReadAlongStore(db2)
        val restoredEpub = dstStore.book(ReadAlongTrack(hashEpub, 0))
        assertNotNull("EPUB must be linked to track 0 even without READ_ALONG_SYNC", restoredEpub)
        assertEquals("Epub Book", restoredEpub!!.book.title)

        // 2. Import READ_ALONG_SYNC without READ_ALONG_BOOKS -> Whisper script must be immediately visible with its text!
        dstAccess.importFromFile(
          syncOnlyFile,
          BackupImportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_SYNC)),
        ).getOrThrow()
        val restoredScript = dstStore.book(ReadAlongTrack(hashScript, 0))
        assertNotNull("Whisper script must restore standalone under READ_ALONG_SYNC", restoredScript)
        assertEquals(TextSyncSource.WHISPER_SCRIPT, restoredScript!!.source)
        val scriptLines = dstStore.timings(ReadAlongTrack(hashScript, 0), restoredScript.id)
        assertEquals(listOf("Generated Whisper line."), scriptLines.map { it.text })
      } finally {
        db2.close()
        context.deleteDatabase(db2Name)
      }
    } finally {
      booksOnlyFile.delete()
      syncOnlyFile.delete()
      db.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun exportDialogSpecificBookUpdatesCountsAndAutoUnchecksWishlist() {
    val hash1 = "1111111111111111111111111111111111111111"
    val hash2 = "2222222222222222222222222222222222222222"
    val stats1 = BackupBookStats(progressCount = 4, bookmarkCount = 2, readAlongBookCount = 1, readAlongSyncCount = 10)
    val stats2 = BackupBookStats(progressCount = 0, bookmarkCount = 0, readAlongBookCount = 0, readAlongSyncCount = 0)
    val preview = BackupExportPreview(
      books = listOf(
        BackupBookSummary(hash1, "Rich Book", isDirectHttp = false, hasReadAlong = true, stats = stats1),
        BackupBookSummary(hash2, "Plain Book", isDirectHttp = false, hasReadAlong = false, stats = stats2),
      ),
      counts = mapOf(
        BackupSection.LIBRARY to 2,
        BackupSection.PROGRESS to 4,
        BackupSection.BOOKMARKS to 2,
        BackupSection.WISHLIST to 3,
        BackupSection.SEARCHES to 1,
        BackupSection.READ_ALONG_BOOKS to 1,
        BackupSection.READ_ALONG_SYNC to 10,
        BackupSection.PREFERENCES to 1,
      ),
      perBookStats = mapOf(hash1 to stats1, hash2 to stats2),
    )

    var confirmed: BackupExportOptions? = null
    composeRule.setContent {
      BackupExportDialog(
        preview = preview,
        busy = false,
        error = null,
        onConfirm = { confirmed = it },
        onDismiss = {},
      )
    }

    // Switch to Choose specific…, clear all, pick only "Plain Book" (0 progress/bookmarks/Read-Along).
    composeRule.onNodeWithText("Choose specific…").performClick()
    composeRule.onNodeWithText("Clear").performClick()
    composeRule.onNodeWithText("Export .atbackup").assertIsNotEnabled()
    composeRule.onNodeWithText("Plain Book").performScrollTo().performClick()
    composeRule.onNodeWithText("Export .atbackup").assertIsEnabled().performClick()

    assertNotNull(confirmed)
    assertEquals(setOf(hash2), confirmed?.selectedBookHashes)
    // Only LIBRARY is non-empty for Plain Book, and Wishlist was automatically unchecked!
    assertEquals(setOf(BackupSection.LIBRARY), confirmed?.selectedSections)
  }

  @Test
  fun importPreviewDialogAllowsSpecificBookSelection() {
    val hash1 = "1111111111111111111111111111111111111111"
    val hash2 = "2222222222222222222222222222222222222222"
    val b1 = BackupBookSummary(hash1, "Alpha Book", isDirectHttp = false, hasReadAlong = false, stats = BackupBookStats(progressCount = 2))
    val b2 = BackupBookSummary(hash2, "Beta Book", isDirectHttp = false, hasReadAlong = false, stats = BackupBookStats(progressCount = 0))
    val manifest = BackupManifest(
      formatVersion = 1,
      appVersion = "0.9.1",
      platform = BackupPlatform.DESKTOP,
      createdAt = 1_700_000_000_000L,
      selectedSections = setOf(BackupSection.LIBRARY, BackupSection.PROGRESS),
      counts = mapOf(BackupSection.LIBRARY to 2, BackupSection.PROGRESS to 2),
      bookSummaries = listOf(b1, b2),
    )
    val inspect = BackupInspectResult(
      manifest = manifest,
      availableSections = setOf(BackupSection.LIBRARY, BackupSection.PROGRESS),
      newBooks = listOf(b1, b2),
      overlappingBooks = emptyList(),
    )

    var confirmed: BackupImportOptions? = null
    composeRule.setContent {
      BackupImportPreviewDialog(
        inspect = inspect,
        busy = false,
        error = null,
        onConfirm = { confirmed = it },
        onDismiss = {},
      )
    }

    composeRule.onNodeWithText("Choose specific…").performClick()
    composeRule.onNodeWithText("Clear").performClick()
    composeRule.onNodeWithText("Beta Book").performScrollTo().performClick()
    composeRule.onNodeWithText("Import & Merge").performClick()

    assertNotNull(confirmed)
    assertEquals(setOf(hash2), confirmed?.selectedBookHashes)
    // Beta Book has 0 progress, so only LIBRARY is passed!
    assertEquals(setOf(BackupSection.LIBRARY), confirmed?.selectedSections)
  }

  @Test
  fun drawerShowsExportImportDirectlyUnderAddMagnetAndInvokesCallback() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val container = (context.applicationContext as AudioTorrentApp).container
    var clicked = false

    composeRule.setContent {
      LibraryScreen(
        container = container,
        onOpenTorrent = {},
        onOpenPlayer = {},
        onOpenBackup = { clicked = true },
      )
    }

    composeRule.onNodeWithContentDescription("Open menu").performClick()
    val addBounds = composeRule.onNodeWithText("Add Magnet / .torrent").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
    val exportNode = composeRule.onNodeWithText("Export / Import").assertIsDisplayed()
    val exportBounds = exportNode.fetchSemanticsNode().boundsInRoot
    assertTrue("Export / Import should appear below Add Magnet / .torrent", exportBounds.top >= addBounds.bottom - 2f)
    exportNode.performClick()
    assertTrue(clicked)
  }
}
