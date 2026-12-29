package com.example.audiotorrent

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.example.audiotorrent.data.backup.BackupConflictStrategy
import com.example.audiotorrent.data.backup.BackupExportOptions
import com.example.audiotorrent.data.backup.BackupImportOptions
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
import com.example.audiotorrent.ui.library.LibraryScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
  fun androidSqliteV11RoundTripIncludesImagesCompletedAndStreamReadyDirectTracks() = runBlocking {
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
      db.saveTorrent(SavedTorrent(hash, "Test Book", 100L, "magnet:?xt=urn:btih:$hash", byteArrayOf(5, 6, 7), "https://example.com/c.jpg"))
      db.saveTorrent(SavedTorrent(directId, "Direct Book", 200L, null, null, null))
      db.saveDirectTracks(directId, listOf(SavedDirectTrack(directId, 0, "Ch 1", "https://example.com/1.mp3", 5000L, 5000L, true)))
      db.setFilePlayed(hash, 0, played = true, durationMs = 60_000L)
      db.addBookmark(BookmarkEntry(infoHash = hash, fileIndex = 0, chapterTitle = "Ch 1", positionMs = 12_000L, note = "Note"))
      db.addToWishlist(WishlistBook("wl1", "Wish", "Author", null, "magnet:?xt=urn:btih:cccccccccccccccccccccccccccccccccccccccc"))
      meta.saveFileSortOrder(hash, FileSortOrder.NATURAL_PATH)

      val store = ReadAlongStore(db)
      val book = StoredReadAlongBook(
        id = "ra-test-1",
        book = EpubBook(
          title = "Test Book",
          author = "Author",
          chapters = listOf(EpubChapter(0, "c0", "c0.xhtml", "One", "Hello world.", 2, listOf(ChapterImagePlacement("i1", 0, "Img")))),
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
        onReloadTorrents = { _, _ -> },
        onReloadDirectBooks = { },
        onReloadReadAlong = { },
        onDataImported = { },
      )
      val res = access.exportToUri(android.net.Uri.fromFile(backupFile), BackupExportOptions(BackupSection.entries.toSet()))
      assertTrue(res.isSuccess)

      // Fresh database simulating second phone
      val db2Name = "backup_dst_${UUID.randomUUID()}.db"
      val db2 = TorrentDatabase(context, databaseName = db2Name)
      try {
        var reloadedTorrents: Set<String> = emptySet()
        var reloadedDirect: Set<String> = emptySet()
        val access2 = AndroidBackupAccess(
          context = context,
          database = db2,
          catalogMetadata = meta,
          readerPreferences = prefs,
          homeDiscovery = discovery,
          onReloadTorrents = { hashes, _ -> reloadedTorrents = hashes },
          onReloadDirectBooks = { ids -> reloadedDirect = ids },
          onReloadReadAlong = { },
          onDataImported = { },
        )
        val inspect = access2.inspectFile(backupFile).getOrThrow()
        assertEquals(2, inspect.newBooks.size)
        assertTrue(inspect.overlappingBooks.isEmpty())

        val summary = access2.importFromFile(
          backupFile,
          BackupImportOptions(BackupSection.entries.toSet() - BackupSection.PREFERENCES, BackupConflictStrategy.KEEP_MINE),
        ).getOrThrow()
        assertEquals(2, summary.booksAdded)
        assertEquals(setOf(hash), reloadedTorrents)
        assertEquals(setOf(directId), reloadedDirect)
        assertTrue(db2.getAllPlaybackStates(hash)[0]?.completed == true)
        val importedTrack = db2.getDirectTracks(directId).single()
        assertEquals(0L, importedTrack.downloadedBytes)
        assertFalse(importedTrack.wanted)
        assertEquals(1, db2.getBookmarks(hash).size)
        assertEquals(1, db2.getWishlist().size)
        val restoredBook = ReadAlongStore(db2).book(ReadAlongTrack(hash, 0))
        assertEquals("Test Book", restoredBook?.book?.title)
        val restoredImgPath = restoredBook?.book?.chapters?.first()?.images?.first()?.filePath.orEmpty()
        assertTrue(File(restoredImgPath).isFile)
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
