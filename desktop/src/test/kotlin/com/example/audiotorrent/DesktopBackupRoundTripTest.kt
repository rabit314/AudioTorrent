package com.example.audiotorrent

import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.BookmarkEntry
import com.example.audiotorrent.data.FileSortOrder
import com.example.audiotorrent.data.SavedDirectTrack
import com.example.audiotorrent.data.SavedTorrent
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.WishlistBook
import com.example.audiotorrent.data.backup.BackupArchive
import com.example.audiotorrent.data.backup.BackupConflictStrategy
import com.example.audiotorrent.data.backup.BackupExportOptions
import com.example.audiotorrent.data.backup.BackupImportOptions
import com.example.audiotorrent.data.backup.BackupMergeEngine
import com.example.audiotorrent.data.backup.BackupPlatform
import com.example.audiotorrent.data.backup.BackupSection
import com.example.audiotorrent.data.backup.DesktopBackupAccess
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import com.example.audiotorrent.data.lyrics.BookImageAsset
import com.example.audiotorrent.data.lyrics.ChapterImagePlacement
import com.example.audiotorrent.data.lyrics.EpubBook
import com.example.audiotorrent.data.lyrics.EpubChapter
import com.example.audiotorrent.data.lyrics.ReadAlongStore
import com.example.audiotorrent.data.lyrics.ReadAlongTrack
import com.example.audiotorrent.data.lyrics.ReaderPreferences
import com.example.audiotorrent.data.lyrics.SpeechModelTier
import com.example.audiotorrent.data.lyrics.StoredReadAlongBook
import com.example.audiotorrent.data.lyrics.TextSyncSource
import com.example.audiotorrent.data.lyrics.TimedLine
import com.example.audiotorrent.desktop.PortableJsonPrefs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopBackupRoundTripTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun desktopBackupRoundTripAndCrossPlatformAndroidCompatibility() = runBlocking {
    val srcDir = tempFolder.newFolder("src_db")
    val dstDir = tempFolder.newFolder("dst_db")
    val srcDb = TorrentDatabase(File(srcDir, "audiotorrent.db"), File(srcDir, "images"))
    val dstDb = TorrentDatabase(File(dstDir, "audiotorrent.db"), File(dstDir, "images"))
    val meta = BookCatalogMetadata()
    val prefs = ReaderPreferences()
    val homePrefs = PortableJsonPrefs("home_discovery_test_${System.nanoTime()}")
    val discovery = HomeDiscoveryFeed(scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)) { _, _, _ -> error("unused") }
    val archiveFile = tempFolder.newFile("cross_platform.atbackup")

    val hash = "dddddddddddddddddddddddddddddddddddddddd"
    val directId = "http:eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"

    try {
      srcDb.saveTorrent(SavedTorrent(hash, "Helsreach", 100L, "magnet:?xt=urn:btih:$hash", byteArrayOf(10, 20), "https://example.com/h.jpg"))
      srcDb.saveTorrent(SavedTorrent(directId, "Dracula", 200L, null, null, null))
      srcDb.saveDirectTracks(directId, listOf(SavedDirectTrack(directId, 0, "Ch 1", "https://example.com/d1.mp3", 9999L, 9999L, true)))
      srcDb.setFilePlayed(hash, 0, played = true, durationMs = 120_000L)
      srcDb.addBookmark(BookmarkEntry(infoHash = hash, fileIndex = 0, chapterTitle = "Ch 1", positionMs = 5_000L, note = "Hero"))
      srcDb.addToWishlist(WishlistBook("wl_d", "Dune", "Frank Herbert", null, "magnet:?xt=urn:btih:ffffffffffffffffffffffffffffffffffffffff"))
      srcDb.saveRecentSearch("warhammer 40k")
      meta.saveFileSortOrder(hash, FileSortOrder.NATURAL_PATH)
      prefs.setSpeechModelTier(SpeechModelTier.HIGH)

      val store = ReadAlongStore(srcDb)
      store.attach(
        ReadAlongTrack(hash, 0),
        StoredReadAlongBook(
          id = "ra-h",
          book = EpubBook(
            title = "Helsreach",
            author = "Aaron Dembski-Bowden",
            chapters = listOf(EpubChapter(0, "c0", "c0.xhtml", "One", "Grimaldus stood.", 2, listOf(ChapterImagePlacement("img0", 0, "Art")))),
            imageAssets = mapOf("img0" to BookImageAsset("img0", "image/png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 9, 8, 7), 48, 48)),
          ),
          fileName = "helsreach.epub",
          source = TextSyncSource.NARRATION,
        ),
        setOf(0),
      )
      store.saveWindow(ReadAlongTrack(hash, 0), "ra-h", 0L, 20_000L, listOf(TimedLine(1L, 0L, 3000L, "")))

      val srcAccess = DesktopBackupAccess(
        database = srcDb,
        catalogMetadata = meta,
        readerPreferences = prefs,
        homeDiscovery = discovery,
        homePrefs = homePrefs,
        onReloadTorrents = { _, _ -> },
        onReloadDirectBooks = { },
        onReloadReadAlong = { },
        onDataImported = { },
      )
      val (manifest, warnings) = srcAccess.exportToFile(archiveFile, BackupExportOptions(BackupSection.entries.toSet())).getOrThrow()
      assertTrue(warnings.isEmpty())
      assertEquals(BackupPlatform.DESKTOP, manifest.platform)

      // Verify Android-target merge normalizes Desktop HIGH -> Android ACCURATE.
      val staging = tempFolder.newFolder("android_staging")
      val rawPayload = archiveFile.inputStream().use {
        BackupArchive.readArchiveForImport(it, BackupSection.entries.toSet(), staging).getOrThrow()
      }
      val androidPlan = BackupMergeEngine.planMerge(
        local = com.example.audiotorrent.data.backup.BackupSnapshot(),
        incoming = rawPayload,
        options = BackupImportOptions(BackupSection.entries.toSet(), BackupConflictStrategy.KEEP_MINE),
        targetPlatform = BackupPlatform.ANDROID,
        targetImagesDir = tempFolder.newFolder("android_images"),
      )
      assertEquals("ACCURATE", androidPlan.preferencesToApply?.speechModelTier)

      // Import into fresh Desktop DB and verify stream-ready + images + completed + wishlist + searches.
      var reloadedTorrents: Set<String> = emptySet()
      var reloadedDirect: Set<String> = emptySet()
      val dstAccess = DesktopBackupAccess(
        database = dstDb,
        catalogMetadata = meta,
        readerPreferences = prefs,
        homeDiscovery = discovery,
        homePrefs = homePrefs,
        onReloadTorrents = { hashes, _ -> reloadedTorrents = hashes },
        onReloadDirectBooks = { ids -> reloadedDirect = ids },
        onReloadReadAlong = { },
        onDataImported = { },
      )
      val summary = dstAccess.importFromFile(
        archiveFile,
        BackupImportOptions(BackupSection.entries.toSet() - BackupSection.PREFERENCES, BackupConflictStrategy.KEEP_MINE),
      ).getOrThrow()

      assertEquals(2, summary.booksAdded)
      assertEquals(setOf(hash), reloadedTorrents)
      assertEquals(setOf(directId), reloadedDirect)
      assertTrue(dstDb.getAllPlaybackStates(hash)[0]?.completed == true)
      val directTrack = dstDb.getDirectTracks(directId).single()
      assertEquals(0L, directTrack.downloadedBytes)
      assertFalse(directTrack.wanted)
      assertEquals(1, dstDb.getBookmarks(hash).size)
      assertEquals(1, dstDb.getWishlist().size)
      assertEquals(listOf("warhammer 40k"), dstDb.getRecentSearches(5))
      val imgPath = ReadAlongStore(dstDb).book(ReadAlongTrack(hash, 0))?.book?.chapters?.first()?.images?.first()?.filePath.orEmpty()
      assertTrue(File(imgPath).isFile)
    } finally {
      meta.remove(hash)
      meta.remove(directId)
      srcDb.close()
      dstDb.close()
    }
  }
}
