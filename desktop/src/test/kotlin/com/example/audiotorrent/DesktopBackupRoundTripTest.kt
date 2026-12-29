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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

class DesktopBackupRoundTripTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun desktopBackupRoundTripRepeatedImagesHistoryUpsertDateTimeFilenameAndCrossPlatformCompatibility() = runBlocking {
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
      srcDb.saveTorrent(SavedTorrent(hash, "Helsreach Raw", 100L, "magnet:?xt=urn:btih:$hash", byteArrayOf(10, 20), "https://example.com/h.jpg"))
      srcDb.saveTorrent(SavedTorrent(directId, "Dracula", 200L, null, null, null))
      srcDb.saveDirectTracks(directId, listOf(SavedDirectTrack(directId, 0, "Ch 1", "https://example.com/d1.mp3", 9999L, 9999L, true)))
      srcDb.setFilePlayed(hash, 0, played = true, durationMs = 120_000L)
      srcDb.recordPlaybackHistory(hash, 0, "Ch 1", 120_000L, 120_000L)
      srcDb.addBookmark(BookmarkEntry(infoHash = hash, fileIndex = 0, chapterTitle = "Ch 1", positionMs = 5_000L, note = "Hero"))
      srcDb.addToWishlist(WishlistBook("wl_d", "Dune", "Frank Herbert", null, "magnet:?xt=urn:btih:ffffffffffffffffffffffffffffffffffffffff"))
      srcDb.saveRecentSearch("warhammer 40k")
      meta.save(hash, "Helsreach")
      meta.saveFileSortOrder(hash, FileSortOrder.NATURAL_PATH)
      prefs.setSpeechModelTier(SpeechModelTier.HIGH)

      // Repeated image asset in Chapter 0 AND Chapter 1 must survive promotion intact on Desktop!
      val store = ReadAlongStore(srcDb)
      store.attach(
        ReadAlongTrack(hash, 0),
        StoredReadAlongBook(
          id = "ra-h",
          book = EpubBook(
            title = "Helsreach",
            author = "Aaron Dembski-Bowden",
            chapters = listOf(
              EpubChapter(0, "c0", "c0.xhtml", "One", "Grimaldus stood.", 2, listOf(ChapterImagePlacement("img0", 0, "Art 1"))),
              EpubChapter(1, "c1", "c1.xhtml", "Two", "The walls held.", 3, listOf(ChapterImagePlacement("img0", 0, "Art 2"))),
            ),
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
        onReloadTorrents = { _, _, _ -> },
        onReloadDirectBooks = { },
        onReloadReadAlong = { },
        onDataImported = { },
      )

      // Date+time export filename verified on Desktop.
      assertEquals(
        "AudioTorrent-backup-2026-12-29_21-55-09.atbackup",
        srcAccess.defaultExportFileName(LocalDateTime.of(2026, 12, 29, 21, 55, 9)),
      )

      // Lightweight preview verified with clean title and per-book counts.
      val preview = srcAccess.buildExportPreview().getOrThrow()
      assertEquals(2, preview.books.size)
      assertEquals("Helsreach", preview.books.first { it.infoHash == hash }.title)
      assertEquals(1, preview.countsForSelection(setOf(directId))[BackupSection.LIBRARY])
      assertEquals(0, preview.countsForSelection(setOf(directId))[BackupSection.BOOKMARKS])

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

      // Seed existing older history row on dstDb to verify 0 duplicate playback_history rows after PREFER_NEWER!
      dstDb.saveTorrent(SavedTorrent(hash, "Helsreach", 50L, null, null, null))
      dstDb.recordPlaybackHistory(hash, 0, "Old Ch 1", 10_000L, 120_000L)

      var reloadedTorrents: Set<String> = emptySet()
      var reloadedDirect: Set<String> = emptySet()
      val dstAccess = DesktopBackupAccess(
        database = dstDb,
        catalogMetadata = meta,
        readerPreferences = prefs,
        homeDiscovery = discovery,
        homePrefs = homePrefs,
        onReloadTorrents = { hashes, _, _ -> reloadedTorrents = hashes },
        onReloadDirectBooks = { ids -> reloadedDirect = ids },
        onReloadReadAlong = { },
        onDataImported = { },
      )
      val summary = dstAccess.importFromFile(
        archiveFile,
        BackupImportOptions(BackupSection.entries.toSet() - BackupSection.PREFERENCES, BackupConflictStrategy.PREFER_NEWER),
      ).getOrThrow()

      assertEquals(1, summary.booksAdded)
      assertEquals(setOf(hash), reloadedTorrents) // backfilled .torrent blob reloads existing torrent!
      assertEquals(setOf(directId), reloadedDirect)
      assertTrue(dstDb.getAllPlaybackStates(hash)[0]?.completed == true)
      val directTrack = dstDb.getDirectTracks(directId).single()
      assertEquals(0L, directTrack.downloadedBytes)
      assertFalse(directTrack.wanted)
      assertEquals(1, dstDb.getBookmarks(hash).size)
      assertEquals(1, dstDb.getWishlist().size)
      assertEquals(listOf("warhammer 40k"), dstDb.getRecentSearches(5))

      val histRows = dstDb.withDb { conn ->
        conn.prepareStatement("SELECT COUNT(*) FROM playback_history WHERE info_hash = ? AND file_index = 0").use { ps ->
          ps.setString(1, hash)
          ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }
      }
      assertEquals(1, histRows)

      val restoredBook = ReadAlongStore(dstDb).book(ReadAlongTrack(hash, 0))
      val img0 = restoredBook?.book?.chapters?.get(0)?.images?.single()?.filePath.orEmpty()
      val img1 = restoredBook?.book?.chapters?.get(1)?.images?.single()?.filePath.orEmpty()
      assertTrue("Chapter 0 image missing at $img0", File(img0).isFile)
      assertTrue("Chapter 1 image missing at $img1", File(img1).isFile)
    } finally {
      meta.remove(hash)
      meta.remove(directId)
      srcDb.close()
      dstDb.close()
    }
  }

  @Test
  fun desktopSpecificExportImportAndReadAlongTickBoxSplitWorkCleanly() = runBlocking {
    val srcDir = tempFolder.newFolder("src_split")
    val dstDir = tempFolder.newFolder("dst_split")
    val srcDb = TorrentDatabase(File(srcDir, "audiotorrent.db"), File(srcDir, "images"))
    val dstDb = TorrentDatabase(File(dstDir, "audiotorrent.db"), File(dstDir, "images"))
    val meta = BookCatalogMetadata()
    val prefs = ReaderPreferences()
    val homePrefs = PortableJsonPrefs("home_discovery_split_${System.nanoTime()}")
    val discovery = HomeDiscoveryFeed(scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)) { _, _, _ -> error("unused") }
    val booksOnlyFile = tempFolder.newFile("books_only.atbackup")
    val syncOnlyFile = tempFolder.newFile("sync_only.atbackup")
    val oneOfTenFile = tempFolder.newFile("one_of_ten.atbackup")

    val hashes = (1..10).map { it.toString(16).padStart(40, '0') }
    val hEpub = hashes[0]
    val hScript = hashes[1]
    val hMinimal = hashes[4]

    try {
      hashes.forEachIndexed { idx, h ->
        srcDb.saveTorrent(SavedTorrent(h, "Book ${idx + 1}", 1000L * (idx + 1), "magnet:?xt=urn:btih:$h", byteArrayOf((idx + 1).toByte()), null))
      }
      val srcStore = ReadAlongStore(srcDb)
      srcStore.attach(
        ReadAlongTrack(hEpub, 0),
        StoredReadAlongBook("ra-1", EpubBook("Book 1", "Author", listOf(EpubChapter(0, "c0", "c0.xhtml", "Ch 1", "Line one.", 2))), "b1.epub", TextSyncSource.NARRATION),
        setOf(0),
      )
      srcStore.attach(
        ReadAlongTrack(hScript, 0),
        StoredReadAlongBook("script:$hScript:0", EpubBook("Book 2", "Transcribed by Whisper", listOf(EpubChapter(1, "script_1", "script", "Part 1", "", 0))), "generated-script.txt", TextSyncSource.WHISPER_SCRIPT),
        setOf(0),
      )
      srcStore.saveWindow(
        ReadAlongTrack(hScript, 0),
        "script:$hScript:0",
        0L,
        20_000L,
        listOf(TimedLine(77L, 0L, 3000L, "Desktop Whisper script line.")),
        persistText = true,
      )

      val srcAccess = DesktopBackupAccess(
        srcDb, meta, prefs, discovery, homePrefs,
        onReloadTorrents = { _, _, _ -> }, onReloadDirectBooks = {}, onReloadReadAlong = {}, onDataImported = {},
      )

      // 1. Export 1 of 10 minimal book -> manifest has ONLY LIBRARY and 1 book!
      val (minManifest, _) = srcAccess.exportToFile(
        oneOfTenFile,
        BackupExportOptions(
          selectedSections = setOf(BackupSection.LIBRARY, BackupSection.PROGRESS, BackupSection.BOOKMARKS, BackupSection.READ_ALONG_BOOKS, BackupSection.READ_ALONG_SYNC),
          selectedBookHashes = setOf(hMinimal),
        ),
      ).getOrThrow()
      assertEquals(setOf(BackupSection.LIBRARY), minManifest.selectedSections)
      assertEquals(listOf(hMinimal), minManifest.bookSummaries.map { it.infoHash })

      // 2. Export READ_ALONG_BOOKS only + READ_ALONG_SYNC only
      srcAccess.exportToFile(booksOnlyFile, BackupExportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_BOOKS))).getOrThrow()
      srcAccess.exportToFile(syncOnlyFile, BackupExportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_SYNC))).getOrThrow()

      val dstAccess = DesktopBackupAccess(
        dstDb, meta, prefs, discovery, homePrefs,
        onReloadTorrents = { _, _, _ -> }, onReloadDirectBooks = {}, onReloadReadAlong = {}, onDataImported = {},
      )
      val dstStore = ReadAlongStore(dstDb)

      // Import ONLY hEpub from the 10-book booksOnlyFile using specific-book Import!
      val sumEpub = dstAccess.importFromFile(
        booksOnlyFile,
        BackupImportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_BOOKS), selectedBookHashes = setOf(hEpub)),
      ).getOrThrow()
      assertEquals(1, sumEpub.booksAdded)
      assertNotNull(dstStore.book(ReadAlongTrack(hEpub, 0)))
      assertEquals(1, dstDb.getAllTorrents().size)

      // Import ONLY hScript from syncOnlyFile -> Whisper script restores standalone!
      val sumScript = dstAccess.importFromFile(
        syncOnlyFile,
        BackupImportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_SYNC), selectedBookHashes = setOf(hScript)),
      ).getOrThrow()
      assertEquals(1, sumScript.booksAdded)
      val restoredScript = dstStore.book(ReadAlongTrack(hScript, 0))
      assertNotNull(restoredScript)
      assertEquals(TextSyncSource.WHISPER_SCRIPT, restoredScript!!.source)
      assertEquals(listOf("Desktop Whisper script line."), dstStore.timings(ReadAlongTrack(hScript, 0), restoredScript.id).map { it.text })
    } finally {
      srcDb.close()
      dstDb.close()
    }
  }
}
