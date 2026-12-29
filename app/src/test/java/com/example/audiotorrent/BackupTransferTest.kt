package com.example.audiotorrent

import com.example.audiotorrent.data.backup.BackupArchive
import com.example.audiotorrent.data.backup.BackupBookmarkRecord
import com.example.audiotorrent.data.backup.BackupCatalogMetaRecord
import com.example.audiotorrent.data.backup.BackupConflictStrategy
import com.example.audiotorrent.data.backup.BackupDirectTrackRecord
import com.example.audiotorrent.data.backup.BackupExportOptions
import com.example.audiotorrent.data.backup.BackupHistoryRecord
import com.example.audiotorrent.data.backup.BackupImportOptions
import com.example.audiotorrent.data.backup.BackupMergeEngine
import com.example.audiotorrent.data.backup.BackupPlatform
import com.example.audiotorrent.data.backup.BackupPlaybackStateRecord
import com.example.audiotorrent.data.backup.BackupPreferencesRecord
import com.example.audiotorrent.data.backup.BackupReadAlongBookRecord
import com.example.audiotorrent.data.backup.BackupReadAlongChapterRecord
import com.example.audiotorrent.data.backup.BackupReadAlongImageRecord
import com.example.audiotorrent.data.backup.BackupReadAlongTimingRecord
import com.example.audiotorrent.data.backup.BackupReadAlongTrackRecord
import com.example.audiotorrent.data.backup.BackupReadAlongWindowRecord
import com.example.audiotorrent.data.backup.BackupSearchRecord
import com.example.audiotorrent.data.backup.BackupSection
import com.example.audiotorrent.data.backup.BackupSnapshot
import com.example.audiotorrent.data.backup.BackupTorrentRecord
import com.example.audiotorrent.data.backup.BackupWishlistRecord
import com.example.audiotorrent.data.backup.isValidBackupHttpUrl
import com.example.audiotorrent.data.backup.isValidBackupMagnetUri
import com.example.audiotorrent.data.backup.sanitizeCatalogBookJson
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupTransferTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  private val hashA = "1111111111111111111111111111111111111111"
  private val hashB = "2222222222222222222222222222222222222222"
  private val directId = "http:3333333333333333333333333333333333333333"

  private fun hexHash(index: Int): String = index.toString(16).padStart(40, '0')

  private fun listZipEntries(bytes: ByteArray): Set<String> {
    val entries = LinkedHashSet<String>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
      while (true) {
        val e = zip.nextEntry ?: break
        entries += e.name
        zip.closeEntry()
      }
    }
    return entries
  }

  private fun sampleSnapshot(imgFile: File): BackupSnapshot = BackupSnapshot(
    torrents = listOf(
      BackupTorrentRecord(hashA, "Dune", 1000L, "magnet:?xt=urn:btih:$hashA", "https://example.com/dune.jpg", byteArrayOf(1, 2, 3, 4)),
      BackupTorrentRecord(directId, "Frankenstein", 2000L, null, null, null),
    ),
    directTracks = listOf(
      BackupDirectTrackRecord(directId, 0, "Chapter 1", "https://example.com/ch1.mp3", 123456L),
    ),
    catalogMeta = listOf(
      BackupCatalogMetaRecord(hashA, "Dune - Frank Herbert", null, 1.5f, false, "NATURAL_PATH"),
    ),
    playbackStates = listOf(
      BackupPlaybackStateRecord(hashA, 0, 42_000L, 100_000L, 5000L, completed = true),
      BackupPlaybackStateRecord(directId, 0, 12_000L, 90_000L, 6000L, completed = false),
    ),
    history = listOf(
      BackupHistoryRecord(hashA, 0, "01 - Dune", 42_000L, 100_000L, 5000L),
    ),
    bookmarks = listOf(
      BackupBookmarkRecord(hashA, 0, "01 - Dune", 30_000L, "Great quote", 4000L),
    ),
    wishlist = listOf(
      BackupWishlistRecord(hashB, "Hyperion", "Dan Simmons", null, "magnet:?xt=urn:btih:$hashB", 3000L),
    ),
    searches = listOf(
      BackupSearchRecord("warhammer", 4500L),
    ),
    readAlongBooks = listOf(
      BackupReadAlongBookRecord("book-a", hashA, "Dune", "Frank Herbert", "9780441013593", "dune.epub", "NARRATION"),
    ),
    readAlongChapters = listOf(
      BackupReadAlongChapterRecord("book-a", 0, "ch0", "ch0.xhtml", "Book I", "In the week before their departure to Arrakis.", 8),
    ),
    readAlongImages = listOf(
      BackupReadAlongImageRecord("book-a", 0, 0, "cover", 0, "Cover", "", 100, 150, localFilePath = imgFile.absolutePath),
    ),
    readAlongTracks = listOf(
      BackupReadAlongTrackRecord(hashA, 0, "book-a", 250L, 0),
    ),
    readAlongTimings = listOf(
      BackupReadAlongTimingRecord(hashA, 0, "book-a", 1L, 0L, 4000L, ""),
    ),
    readAlongWindows = listOf(
      BackupReadAlongWindowRecord(hashA, 0, "book-a", 0L, 20_000L),
    ),
    preferences = BackupPreferencesRecord(
      textSizeSp = 20,
      themeMode = "DARK",
      lightTheme = "SOFT_SAGE",
      darkTheme = "DARK_FOREST",
      themeAccent = "DEFAULT",
      oledPureBlack = true,
      textContrast = "HIGH",
      fontFamily = "SERIF",
      lineSpacing = "RELAXED",
      keepScreenOn = true,
      syncMode = "EXTENDED",
      speechModelTier = "HIGH",
      homeDiscoverySource = "LIBRIVOX",
    ),
  )

  @Test
  fun fullRoundTripPreservesFieldsPortableImagesAndDateTimeFilename() {
    val imgFile = tempFolder.newFile("cover.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)) }
    val staging = tempFolder.newFolder("staging")
    val snapshot = sampleSnapshot(imgFile)

    assertEquals("AudioTorrent-backup-2026-12-29_21-53-10.atbackup", BackupArchive.defaultFileName("2026-12-29_21-53-10"))
    assertEquals("AudioTorrent-backup-2026-12-29_21-53-10.atbackup", BackupArchive.defaultFileName("2026-12-29 21:53:10"))

    val payload = BackupMergeEngine.buildExportPayload(
      snapshot = snapshot,
      options = BackupExportOptions(selectedSections = BackupSection.entries.toSet()),
      appVersion = "0.9.1",
      platform = BackupPlatform.DESKTOP,
      nowMs = 123456789L,
    )
    val bytesOut = ByteArrayOutputStream()
    val exportWarnings = BackupArchive.writeArchive(payload, bytesOut)
    assertTrue(exportWarnings.isEmpty())
    val archiveBytes = bytesOut.toByteArray()

    assertTrue(BackupArchive.isBackupArchive(ByteArrayInputStream(archiveBytes)))
    val (manifest, sections) = BackupArchive.inspectArchive(ByteArrayInputStream(archiveBytes)).getOrThrow()
    assertEquals(1, manifest.formatVersion)
    assertEquals(BackupPlatform.DESKTOP, manifest.platform)
    assertEquals(BackupSection.entries.toSet(), sections)
    assertEquals(2, manifest.bookSummaries.size)
    assertNotNull(manifest.bookSummaries.first().stats)

    val imported = BackupArchive.readArchiveForImport(
      ByteArrayInputStream(archiveBytes),
      BackupSection.entries.toSet(),
      staging,
    ).getOrThrow()

    assertEquals(2, imported.torrents.size)
    val dune = imported.torrents.first { it.infoHash == hashA }
    assertArrayEquals(byteArrayOf(1, 2, 3, 4), dune.torrentBytes)
    assertEquals("NATURAL_PATH", imported.catalogMeta.first { it.infoHash == hashA }.sortOrder)
    assertTrue(imported.playbackStates.first { it.infoHash == hashA }.completed)
    assertEquals(1, imported.readAlongImages.size)
    assertTrue(imported.readAlongImages.first().archivePath.startsWith("images/"))
    assertNotNull(imported.readAlongImages.first().localFilePath)
    assertTrue(File(imported.readAlongImages.first().localFilePath!!).isFile)
    assertEquals("HIGH", imported.preferences?.speechModelTier)
    assertEquals("LIBRIVOX", imported.preferences?.homeDiscoverySource)
  }

  @Test
  fun tenBookLibrarySpecificBookExportRecalculatesCountsOmitsEmptySectionsAndSupportsSpecificImport() {
    val imgFile = tempFolder.newFile("map.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 7, 8, 9)) }
    val torrents = (1..10).map { i ->
      val h = if (i == 10) "http:${hexHash(i)}" else hexHash(i)
      BackupTorrentRecord(
        infoHash = h,
        name = "Raw_Book_$i",
        addedAt = 1000L * i,
        magnetUri = if (i == 10) null else "magnet:?xt=urn:btih:$h",
        coverUrl = "https://example.com/$i.jpg",
        torrentBytes = if (i == 10) null else byteArrayOf(i.toByte(), 1, 2),
      )
    }
    val book1 = hexHash(1) // rich: progress + bookmarks + EPUB + timings
    val book3 = hexHash(3) // minimal: ONLY torrent, 0 progress, 0 bookmarks, 0 Read-Along
    val book10 = "http:${hexHash(10)}" // direct-HTTP + Whisper script
    val staleOrphanMetaHash = hexHash(99)

    val snapshot = BackupSnapshot(
      torrents = torrents,
      directTracks = listOf(BackupDirectTrackRecord(book10, 0, "Part 1", "https://example.com/10.mp3", 5000L)),
      catalogMeta = listOf(
        BackupCatalogMetaRecord(book1, "Clean Book One", null, 1.4f, false, "NATURAL_PATH"),
        BackupCatalogMetaRecord(staleOrphanMetaHash, "Deleted Book Leftover", null, 2.0f, null, null),
      ),
      playbackStates = listOf(BackupPlaybackStateRecord(book1, 0, 50_000L, 120_000L, 9000L, false)),
      history = listOf(BackupHistoryRecord(book1, 0, "Ch 1", 50_000L, 120_000L, 9000L)),
      bookmarks = listOf(BackupBookmarkRecord(book1, 0, "Ch 1", 12_000L, "Note", 8000L)),
      wishlist = listOf(BackupWishlistRecord(hexHash(50), "Wish Book", "Author", null, "magnet:?xt=urn:btih:${hexHash(50)}", 500L)),
      searches = listOf(BackupSearchRecord("dune", 400L)),
      readAlongBooks = listOf(
        BackupReadAlongBookRecord("ra-1", book1, "Clean Book One", "Author", null, "b1.epub", "NARRATION"),
        BackupReadAlongBookRecord("script:$book10:0", book10, "Book 10", "Transcribed by Whisper", null, "generated-script.txt", "WHISPER_SCRIPT"),
      ),
      readAlongChapters = listOf(
        BackupReadAlongChapterRecord("ra-1", 0, "c0", "c0.xhtml", "Ch 1", "Hello world.", 2),
        BackupReadAlongChapterRecord("script:$book10:0", 1, "script_1", "script", "Part 1", "", 0),
      ),
      readAlongImages = listOf(
        BackupReadAlongImageRecord("ra-1", 0, 0, "img1", 0, "Map", "", 100, 100, localFilePath = imgFile.absolutePath),
      ),
      readAlongTracks = listOf(
        BackupReadAlongTrackRecord(book1, 0, "ra-1", 0L, null),
        BackupReadAlongTrackRecord(book10, 0, "script:$book10:0", 0L, null),
      ),
      readAlongTimings = listOf(
        BackupReadAlongTimingRecord(book1, 0, "ra-1", 1L, 0L, 2000L, ""),
        BackupReadAlongTimingRecord(book10, 0, "script:$book10:0", 10L, 0L, 3000L, "Spoken sentence."),
      ),
      readAlongWindows = listOf(
        BackupReadAlongWindowRecord(book1, 0, "ra-1", 0L, 20_000L),
        BackupReadAlongWindowRecord(book10, 0, "script:$book10:0", 0L, 20_000L),
      ),
      preferences = BackupPreferencesRecord(textSizeSp = 18),
    )

    // Preview must compute exact live counts per selected book and resolve clean catalog title.
    val preview = BackupMergeEngine.buildExportPreview(snapshot)
    assertEquals(10, preview.books.size)
    assertEquals("Clean Book One", preview.books.first { it.infoHash == book1 }.title)
    assertEquals(1, preview.counts[BackupSection.READ_ALONG_BOOKS]) // excludes WHISPER_SCRIPT stub!
    assertEquals(2, preview.counts[BackupSection.READ_ALONG_SYNC]) // 2 timings, NOT un-synced tracks!

    // Live counts when choosing ONLY minimal book3 (1 of 10).
    val book3Counts = preview.countsForSelection(setOf(book3))
    assertEquals(1, book3Counts[BackupSection.LIBRARY])
    assertEquals(0, book3Counts[BackupSection.PROGRESS])
    assertEquals(0, book3Counts[BackupSection.BOOKMARKS])
    assertEquals(0, book3Counts[BackupSection.READ_ALONG_BOOKS])
    assertEquals(0, book3Counts[BackupSection.READ_ALONG_SYNC])

    // Even if all book-scoped sections were requested for book3, empty sections must be pruned from manifest & ZIP!
    val book3Payload = BackupMergeEngine.buildExportPayload(
      snapshot = snapshot,
      options = BackupExportOptions(
        selectedSections = setOf(
          BackupSection.LIBRARY, BackupSection.PROGRESS, BackupSection.BOOKMARKS,
          BackupSection.READ_ALONG_BOOKS, BackupSection.READ_ALONG_SYNC,
        ),
        selectedBookHashes = setOf(book3),
      ),
      appVersion = "0.9.1",
      platform = BackupPlatform.ANDROID,
    )
    val book3Bytes = ByteArrayOutputStream().also { BackupArchive.writeArchive(book3Payload, it) }.toByteArray()
    val zipNames = listZipEntries(book3Bytes)
    assertEquals(setOf("manifest.json", "library.json", "torrents/$book3.torrent"), zipNames)
    assertEquals(setOf(BackupSection.LIBRARY), book3Payload.manifest.selectedSections)
    assertEquals(listOf(book3), book3Payload.manifest.bookSummaries.map { it.infoHash })

    val (inspectedManifest, availableSections) = BackupArchive.inspectArchive(ByteArrayInputStream(book3Bytes)).getOrThrow()
    assertEquals(setOf(BackupSection.LIBRARY), availableSections)
    assertEquals("Exported 1 book across 1 category to a cross-platform .atbackup file.", inspectedManifest.toExportSuccessMessage())

    // Full 10-book export must NOT leak staleOrphanMetaHash, and cherry-picking 2 books on Import imports ONLY those 2.
    val allPayload = BackupMergeEngine.buildExportPayload(
      snapshot = snapshot,
      options = BackupExportOptions(BackupSection.entries.toSet()),
      appVersion = "0.9.1",
      platform = BackupPlatform.ANDROID,
    )
    assertTrue(allPayload.catalogMeta.none { it.infoHash == staleOrphanMetaHash })
    val allBytes = ByteArrayOutputStream().also { BackupArchive.writeArchive(allPayload, it) }.toByteArray()
    val (allManifest, allSections) = BackupArchive.inspectArchive(ByteArrayInputStream(allBytes)).getOrThrow()
    val inspectAll = BackupMergeEngine.inspectForImport(allManifest, allSections, emptyMap())
    val cherryCounts = inspectAll.countsForSelection(setOf(book1, book10))
    assertEquals(2, cherryCounts[BackupSection.LIBRARY])
    assertEquals(2, cherryCounts[BackupSection.PROGRESS])
    assertEquals(1, cherryCounts[BackupSection.BOOKMARKS])
    assertEquals(1, cherryCounts[BackupSection.READ_ALONG_BOOKS])
    assertEquals(2, cherryCounts[BackupSection.READ_ALONG_SYNC])

    val decodedAll = BackupArchive.readArchiveForImport(
      ByteArrayInputStream(allBytes),
      allSections,
      tempFolder.newFolder("cherry_stage"),
    ).getOrThrow()
    val cherryPlan = BackupMergeEngine.planMerge(
      local = BackupSnapshot(),
      incoming = decodedAll,
      options = BackupImportOptions(
        selectedSections = setOf(BackupSection.LIBRARY, BackupSection.PROGRESS, BackupSection.BOOKMARKS, BackupSection.READ_ALONG_BOOKS, BackupSection.READ_ALONG_SYNC),
        conflictStrategy = BackupConflictStrategy.KEEP_MINE,
        selectedBookHashes = setOf(book1, book10),
      ),
      targetPlatform = BackupPlatform.ANDROID,
      targetImagesDir = tempFolder.newFolder("cherry_imgs"),
    )
    assertEquals(setOf(book1, book10), cherryPlan.torrentsToUpsert.map { it.infoHash }.toSet())
    assertEquals(2, cherryPlan.summary.booksAdded)
    assertEquals(1, cherryPlan.bookmarksToInsert.size)
    assertEquals(2, cherryPlan.readAlongBooksToUpsert.size) // EPUB for book1 + WHISPER_SCRIPT for book10
  }

  @Test
  fun readAlongTickBoxCombinationsWorkIndependentlyForBooksAndWhisperScripts() {
    val imgFile = tempFolder.newFile("illus.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)) }
    val snapshot = BackupSnapshot(
      torrents = listOf(
        BackupTorrentRecord(hashA, "Dune", 1000L, "magnet:?xt=urn:btih:$hashA", null, byteArrayOf(1, 2)),
        BackupTorrentRecord(directId, "Interview", 2000L, null, null, null),
      ),
      directTracks = listOf(BackupDirectTrackRecord(directId, 0, "Part 1", "https://example.com/1.mp3", 1000L)),
      readAlongBooks = listOf(
        BackupReadAlongBookRecord("epub-a", hashA, "Dune", "Frank Herbert", null, "dune.epub", "NARRATION"),
        BackupReadAlongBookRecord("script:$directId:0", directId, "Interview", "Transcribed by Whisper", null, "generated-script.txt", "WHISPER_SCRIPT"),
      ),
      readAlongChapters = listOf(
        BackupReadAlongChapterRecord("epub-a", 0, "c0", "c0.xhtml", "Ch 1", "Sandworms roam Arrakis.", 3),
        BackupReadAlongChapterRecord("script:$directId:0", 1, "script_1", "script", "Part 1", "", 0),
      ),
      readAlongImages = listOf(
        BackupReadAlongImageRecord("epub-a", 0, 0, "i0", 0, "Worm", "", 64, 64, localFilePath = imgFile.absolutePath),
        // Same image file reused on chapter 1 -> must NOT produce duplicate file promotion!
        BackupReadAlongImageRecord("epub-a", 1, 0, "i0_dup", 0, "Worm again", "", 64, 64, localFilePath = imgFile.absolutePath),
      ),
      readAlongTracks = listOf(
        BackupReadAlongTrackRecord(hashA, 0, "epub-a", 300L, 1),
        BackupReadAlongTrackRecord(directId, 0, "script:$directId:0", 0L, null),
      ),
      readAlongTimings = listOf(
        BackupReadAlongTimingRecord(hashA, 0, "epub-a", 1L, 0L, 2000L, ""),
        BackupReadAlongTimingRecord(directId, 0, "script:$directId:0", 101L, 0L, 4000L, "Welcome to the show."),
      ),
      readAlongWindows = listOf(
        BackupReadAlongWindowRecord(hashA, 0, "epub-a", 0L, 20_000L),
        BackupReadAlongWindowRecord(directId, 0, "script:$directId:0", 0L, 20_000L),
      ),
    )

    // Combo A: READ_ALONG_BOOKS = ON, READ_ALONG_SYNC = OFF -> exports EPUB + trackLinks (offset 0), excludes script & timings
    val booksOnlyPayload = BackupMergeEngine.buildExportPayload(
      snapshot = snapshot,
      options = BackupExportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_BOOKS)),
      appVersion = "0.9.1",
      platform = BackupPlatform.ANDROID,
    )
    assertEquals(listOf("epub-a"), booksOnlyPayload.readAlongBooks.map { it.id })
    assertEquals(1, booksOnlyPayload.readAlongTrackLinks.size)
    assertEquals(0L, booksOnlyPayload.readAlongTrackLinks.single().offsetMs)
    assertNull(booksOnlyPayload.readAlongTrackLinks.single().chapterHint)
    assertTrue(booksOnlyPayload.readAlongTimings.isEmpty())

    val booksOnlyZip = ByteArrayOutputStream().also { BackupArchive.writeArchive(booksOnlyPayload, it) }.toByteArray()
    val decodedBooksOnly = BackupArchive.readArchiveForImport(
      ByteArrayInputStream(booksOnlyZip),
      setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_BOOKS),
      tempFolder.newFolder("ra_books_stage"),
    ).getOrThrow()
    val planBooksOnly = BackupMergeEngine.planMerge(
      local = BackupSnapshot(),
      incoming = decodedBooksOnly,
      options = BackupImportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_BOOKS), BackupConflictStrategy.KEEP_MINE),
      targetPlatform = BackupPlatform.ANDROID,
      targetImagesDir = tempFolder.newFolder("ra_books_imgs"),
    )
    assertEquals(listOf("epub-a"), planBooksOnly.readAlongBooksToUpsert.map { it.id })
    assertEquals(1, planBooksOnly.readAlongTracksToUpsert.size) // Track attachment restored!
    assertEquals(2, planBooksOnly.readAlongImagesToReplace.size) // Both chapter placements stored in DB
    assertEquals(1, planBooksOnly.imagePromotions.size) // Deduplicated to 1 physical file move!

    // Combo B: READ_ALONG_BOOKS = OFF, READ_ALONG_SYNC = ON -> exports self-contained WHISPER_SCRIPT + warns on missing EPUB
    val syncOnlyPayload = BackupMergeEngine.buildExportPayload(
      snapshot = snapshot,
      options = BackupExportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_SYNC)),
      appVersion = "0.9.1",
      platform = BackupPlatform.ANDROID,
    )
    assertEquals(listOf("script:$directId:0"), syncOnlyPayload.scriptBooks.map { it.id })
    val syncOnlyZip = ByteArrayOutputStream().also { BackupArchive.writeArchive(syncOnlyPayload, it) }.toByteArray()
    val decodedSyncOnly = BackupArchive.readArchiveForImport(
      ByteArrayInputStream(syncOnlyZip),
      setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_SYNC),
      tempFolder.newFolder("ra_sync_stage"),
    ).getOrThrow()
    val planSyncOnly = BackupMergeEngine.planMerge(
      local = BackupSnapshot(),
      incoming = decodedSyncOnly,
      options = BackupImportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_SYNC), BackupConflictStrategy.KEEP_MINE),
      targetPlatform = BackupPlatform.ANDROID,
      targetImagesDir = tempFolder.newFolder("ra_sync_imgs"),
    )
    // Whisper script is fully restored standalone!
    assertEquals(listOf("script:$directId:0"), planSyncOnly.readAlongBooksToUpsert.map { it.id })
    assertEquals(1, planSyncOnly.readAlongTracksToUpsert.size)
    assertEquals(1, planSyncOnly.readAlongTimingsToInsert.size)
    assertEquals("Welcome to the show.", planSyncOnly.readAlongTimingsToInsert.single().text)
    // Narration track whose EPUB wasn't imported produces a clear warning instead of silent drop.
    assertTrue(planSyncOnly.summary.warnings.any { it.contains("Read-Along Text & Images") })
  }

  @Test
  fun orphanGuardSkipOverlappingHistoryUpsertManualCompletedAndScriptWindowUnionWork() {
    val imgFile = tempFolder.newFile("c.png").apply { writeBytes(byteArrayOf(9, 8, 7)) }
    val targetImages = tempFolder.newFolder("target_images")
    val incomingPayload = BackupMergeEngine.buildExportPayload(
      snapshot = sampleSnapshot(imgFile).copy(
        readAlongBooks = listOf(
          BackupReadAlongBookRecord("book-new", hashA, "Dune Alt", null, null, "alt.epub", "NARRATION"),
          BackupReadAlongBookRecord("script:$directId:0", directId, "Frankenstein", null, null, "generated-script.txt", "WHISPER_SCRIPT"),
        ),
        readAlongChapters = listOf(
          BackupReadAlongChapterRecord("book-new", 0, "c0", "c0.xhtml", "Ch 1", "Text", 1),
          BackupReadAlongChapterRecord("script:$directId:0", 1, "script_1", "script", "Ch 1", "", 0),
        ),
        readAlongTracks = listOf(
          BackupReadAlongTrackRecord(hashA, 0, "book-new", 0L, null),
          BackupReadAlongTrackRecord(directId, 0, "script:$directId:0", 0L, null),
        ),
        readAlongTimings = listOf(
          BackupReadAlongTimingRecord(hashA, 0, "book-new", 1L, 0L, 1000L, ""),
          // Window 0..20s overlaps local script window -> must be skipped; 20..40s is disjoint -> must merge!
          BackupReadAlongTimingRecord(directId, 0, "script:$directId:0", 501L, 1_000L, 5_000L, "Duplicate 0..20s line"),
          BackupReadAlongTimingRecord(directId, 0, "script:$directId:0", 502L, 22_000L, 28_000L, "New 20..40s line"),
        ),
        readAlongWindows = listOf(
          BackupReadAlongWindowRecord(hashA, 0, "book-new", 0L, 20_000L),
          BackupReadAlongWindowRecord(directId, 0, "script:$directId:0", 0L, 20_000L),
          BackupReadAlongWindowRecord(directId, 0, "script:$directId:0", 20_000L, 40_000L),
        ),
        playbackStates = listOf(
          BackupPlaybackStateRecord(hashA, 0, 15_000L, 100_000L, 9000L, completed = false), // incoming uncompleted
          BackupPlaybackStateRecord(hashA, 1, 80_000L, 100_000L, 9000L, completed = true),
          BackupPlaybackStateRecord(directId, 0, 12_000L, 90_000L, 6000L, completed = false),
        ),
        history = listOf(
          BackupHistoryRecord(hashA, 0, "01 - Dune", 15_000L, 100_000L, 9000L),
          BackupHistoryRecord(hashA, 0, "01 - Dune", 10_000L, 100_000L, 5000L), // older dup inside backup
        ),
      ),
      options = BackupExportOptions(BackupSection.entries.toSet()),
      appVersion = "0.9.1",
      platform = BackupPlatform.DESKTOP,
    )

    val extraLocalHash1 = hexHash(70)
    val extraLocalHash2 = hexHash(71)
    val local = BackupSnapshot(
      torrents = listOf(
        BackupTorrentRecord(hashA, "Dune (Local)", 900L, null, null, null), // missing torrentBytes -> backfill!
        BackupTorrentRecord(directId, "Frankenstein (Local)", 900L, null, null, null),
        BackupTorrentRecord(extraLocalHash1, "Unrelated Local 1", 900L, "magnet:?xt=urn:btih:$extraLocalHash1", null, null),
        BackupTorrentRecord(extraLocalHash2, "Unrelated Local 2", 900L, "magnet:?xt=urn:btih:$extraLocalHash2", null, null),
      ),
      catalogMeta = listOf(
        // Has title only; missing speed & sortOrder -> must be filled even under KEEP_MINE!
        BackupCatalogMetaRecord(hashA, "Dune Local", null, null, null, null),
      ),
      playbackStates = listOf(
        // Manual "Mark played" (updatedAt=0, completed=true) must NOT be reverted to completed=false!
        BackupPlaybackStateRecord(hashA, 0, 100_000L, 100_000L, 0L, completed = true),
        BackupPlaybackStateRecord(hashA, 1, 10_000L, 100_000L, 1000L, completed = false),
      ),
      history = listOf(
        BackupHistoryRecord(hashA, 0, "01 - Dune", 5_000L, 100_000L, 2000L),
      ),
      readAlongBooks = listOf(
        BackupReadAlongBookRecord("book-local", hashA, "Dune Local", null, null, "local.epub", "NARRATION"),
        BackupReadAlongBookRecord("script:$directId:0", directId, "Frankenstein", null, null, "generated-script.txt", "WHISPER_SCRIPT"),
      ),
      readAlongTracks = listOf(
        BackupReadAlongTrackRecord(hashA, 0, "book-local", 0L, null),
        BackupReadAlongTrackRecord(directId, 0, "script:$directId:0", 0L, null),
      ),
      readAlongTimings = listOf(
        BackupReadAlongTimingRecord(directId, 0, "script:$directId:0", 1L, 1_000L, 4_000L, "Local 0..20s line"),
      ),
      readAlongWindows = listOf(
        BackupReadAlongWindowRecord(directId, 0, "script:$directId:0", 0L, 20_000L),
      ),
    )

    // 1. KEEP_MINE: backfills missing torrentBytes (adds to torrentHashesToReload!), fills null speed/sortOrder,
    //    inserts 0 Read-Along orphans for mismatched book-new, and unions ONLY disjoint 20..40s script window!
    val keepMine = BackupMergeEngine.planMerge(
      local = local,
      incoming = incomingPayload,
      options = BackupImportOptions(BackupSection.entries.toSet() - BackupSection.PREFERENCES, BackupConflictStrategy.KEEP_MINE),
      targetPlatform = BackupPlatform.ANDROID,
      targetImagesDir = targetImages,
    )
    assertTrue(hashA in keepMine.torrentHashesToReload)
    assertEquals(1.5f, keepMine.catalogMetaToApply.first { it.infoHash == hashA }.speed)
    assertEquals("NATURAL_PATH", keepMine.catalogMetaToApply.first { it.infoHash == hashA }.sortOrder)
    assertTrue(keepMine.readAlongBooksToUpsert.none { it.id == "book-new" }) // Zero orphans!
    assertEquals(listOf("New 20..40s line"), keepMine.readAlongTimingsToInsert.map { it.text })
    assertEquals(listOf(20_000L), keepMine.readAlongWindowsToInsert.map { it.startMs })
    assertTrue(keepMine.historyToInsert.isEmpty()) // KEEP_MINE keeps local history for (hashA, 0)

    // 2. PREFER_NEWER: protects manual completed=true (updatedAt=0) on file 0, advances file 1,
    //    produces 1 deduplicated history upsert for (hashA, 0), and sets pruneOrphanedReadAlong=true on track switch!
    val preferNewer = BackupMergeEngine.planMerge(
      local = local,
      incoming = incomingPayload,
      options = BackupImportOptions(BackupSection.entries.toSet(), BackupConflictStrategy.PREFER_NEWER),
      targetPlatform = BackupPlatform.ANDROID,
      targetImagesDir = targetImages,
    )
    assertTrue(preferNewer.playbackStatesToUpsert.none { it.infoHash == hashA && it.fileIndex == 0 })
    assertTrue(preferNewer.playbackStatesToUpsert.any { it.infoHash == hashA && it.fileIndex == 1 && it.completed })
    assertEquals(1, preferNewer.historyToInsert.size)
    assertEquals(9000L, preferNewer.historyToInsert.single().playedAt)
    assertTrue(preferNewer.pruneOrphanedReadAlong)
    assertEquals("ACCURATE", preferNewer.preferencesToApply?.speechModelTier)

    // 3. SKIP_OVERLAPPING with LIBRARY unchecked: MUST NOT count unrelated local books (70, 71) as skipped!
    val skipNoLib = BackupMergeEngine.planMerge(
      local = local,
      incoming = incomingPayload,
      options = BackupImportOptions(setOf(BackupSection.PROGRESS), BackupConflictStrategy.SKIP_OVERLAPPING),
      targetPlatform = BackupPlatform.ANDROID,
      targetImagesDir = targetImages,
    )
    assertEquals(2, skipNoLib.summary.booksSkipped) // ONLY hashA + directId (NOT 4!)
    assertTrue(skipNoLib.summary.toHumanMessage().startsWith("Skipped 2 overlapping books"))

    // 4. Orphan guard when LIBRARY is unchecked on an EMPTY local device: 0 orphan rows written + clear warning!
    val orphanBlocked = BackupMergeEngine.planMerge(
      local = BackupSnapshot(),
      incoming = incomingPayload,
      options = BackupImportOptions(
        selectedSections = setOf(BackupSection.PROGRESS, BackupSection.BOOKMARKS, BackupSection.READ_ALONG_BOOKS, BackupSection.READ_ALONG_SYNC),
        conflictStrategy = BackupConflictStrategy.KEEP_MINE,
      ),
      targetPlatform = BackupPlatform.ANDROID,
      targetImagesDir = targetImages,
    )
    assertTrue(orphanBlocked.playbackStatesToUpsert.isEmpty())
    assertTrue(orphanBlocked.historyToInsert.isEmpty())
    assertTrue(orphanBlocked.bookmarksToInsert.isEmpty())
    assertTrue(orphanBlocked.readAlongBooksToUpsert.isEmpty())
    assertTrue(orphanBlocked.readAlongTimingsToInsert.isEmpty())
    assertTrue(orphanBlocked.summary.warnings.any { it.contains("not in your library") })
  }

  @Test
  fun securityValidationRejectsZipSlipDuplicateEntriesBadUrlsInvalidEnumsAndGhostBooks() {
    // 1. Zip-Slip rejected
    val slipOut = ByteArrayOutputStream()
    ZipOutputStream(slipOut).use { zip ->
      zip.putNextEntry(ZipEntry("../evil.txt"))
      zip.write("bad".toByteArray())
      zip.closeEntry()
    }
    assertTrue(BackupArchive.inspectArchive(ByteArrayInputStream(slipOut.toByteArray())).isFailure)

    // 2. Duplicate manifest.json rejected (patch entry #2 name in raw ZIP bytes so ZipInputStream sees two manifest.json entries)
    val dupOut = ByteArrayOutputStream()
    ZipOutputStream(dupOut).use { zip ->
      val m = """{"format":"audiotorrent-backup","formatVersion":1,"platform":"android","createdAt":1,"selectedSections":[]}"""
      zip.putNextEntry(ZipEntry("manifest.json")); zip.write(m.toByteArray()); zip.closeEntry()
      zip.putNextEntry(ZipEntry("manifes2.json")); zip.write(m.toByteArray()); zip.closeEntry()
    }
    val dupBytes = dupOut.toByteArray()
    val placeholder = "manifes2.json".toByteArray(Charsets.US_ASCII)
    val replacement = "manifest.json".toByteArray(Charsets.US_ASCII)
    for (i in 0..(dupBytes.size - placeholder.size)) {
      if ((0 until placeholder.size).all { dupBytes[i + it] == placeholder[it] }) {
        System.arraycopy(replacement, 0, dupBytes, i, replacement.size)
      }
    }
    assertTrue(BackupArchive.inspectArchive(ByteArrayInputStream(dupBytes)).isFailure)

    // 3. Unsupported formatVersion rejected
    val badVersionOut = ByteArrayOutputStream()
    ZipOutputStream(badVersionOut).use { zip ->
      zip.putNextEntry(ZipEntry("manifest.json"))
      zip.write("""{"format":"audiotorrent-backup","formatVersion":99,"platform":"android","createdAt":1}""".toByteArray())
      zip.closeEntry()
    }
    assertTrue(BackupArchive.inspectArchive(ByteArrayInputStream(badVersionOut.toByteArray())).isFailure)
    assertFalse(BackupArchive.isBackupArchive(ByteArrayInputStream(badVersionOut.toByteArray())))
    assertFalse(BackupSection.PREFERENCES.defaultImport)

    // 4. Legacy v0.9.0 archive with 0-count empty sections drops them from availableSections on inspect
    val legacyEmptyZip = ByteArrayOutputStream()
    ZipOutputStream(legacyEmptyZip).use { zip ->
      zip.putNextEntry(ZipEntry("manifest.json"))
      zip.write(
        """{"format":"audiotorrent-backup","formatVersion":1,"appVersion":"0.9.0","platform":"android","createdAt":10,"selectedSections":["library","bookmarks"],"counts":{"library":1,"bookmarks":0},"bookSummaries":[{"infoHash":"$hashA","title":"Dune","isDirectHttp":false,"hasReadAlong":false}]}""".toByteArray()
      )
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("library.json")); zip.write("""{"torrents":[],"directTracks":[],"catalogMeta":[]}""".toByteArray()); zip.closeEntry()
      zip.putNextEntry(ZipEntry("bookmarks.json")); zip.write("""{"bookmarks":[]}""".toByteArray()); zip.closeEntry()
    }
    val (_, legacySections) = BackupArchive.inspectArchive(ByteArrayInputStream(legacyEmptyZip.toByteArray())).getOrThrow()
    assertEquals(setOf(BackupSection.LIBRARY), legacySections)

    // 5. Crafted backup with file:// audioUrl, file:// coverUrl, invalid magnet, invalid TextSyncSource, ghost torrent & empty direct book
    val craftedZip = ByteArrayOutputStream()
    ZipOutputStream(craftedZip).use { zip ->
      zip.putNextEntry(ZipEntry("manifest.json"))
      zip.write(
        """{"format":"audiotorrent-backup","formatVersion":1,"appVersion":"0.9.1","platform":"android","createdAt":10,"selectedSections":["library","readalong_books"],"counts":{"library":2,"readalong_books":1},"bookSummaries":[]}""".toByteArray()
      )
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("library.json"))
      zip.write(
        """{"torrents":[{"infoHash":"$hashA","name":"Ghost","addedAt":1,"magnetUri":"javascript:alert(1)","coverUrl":"file:///etc/passwd"},{"infoHash":"$directId","name":"EmptyDirect","addedAt":1,"magnetUri":null,"coverUrl":null}],"directTracks":[{"bookId":"$directId","trackIndex":0,"title":"Evil","audioUrl":"file:///data/secret.mp3","sizeBytes":10}],"catalogMeta":[]}""".toByteArray()
      )
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("readalong_books.json"))
      zip.write(
        """{"books":[{"id":"b1","infoHash":"$hashA","title":"Test","fileName":"t.epub","source":"FUTURE_UNKNOWN_SOURCE"}],"chapters":[],"images":[]}""".toByteArray()
      )
      zip.closeEntry()
    }
    val decodedCrafted = BackupArchive.readArchiveForImport(
      ByteArrayInputStream(craftedZip.toByteArray()),
      setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_BOOKS),
      tempFolder.newFolder("crafted_stage"),
    ).getOrThrow()
    assertNull(decodedCrafted.torrents.first { it.infoHash == hashA }.magnetUri)
    assertNull(decodedCrafted.torrents.first { it.infoHash == hashA }.coverUrl)
    assertTrue(decodedCrafted.directTracks.isEmpty()) // file:// rejected!
    assertEquals("NARRATION", decodedCrafted.readAlongBooks.single().source) // safely defaulted instead of crashing!

    val planCrafted = BackupMergeEngine.planMerge(
      local = BackupSnapshot(),
      incoming = decodedCrafted,
      options = BackupImportOptions(setOf(BackupSection.LIBRARY, BackupSection.READ_ALONG_BOOKS)),
      targetPlatform = BackupPlatform.ANDROID,
      targetImagesDir = tempFolder.newFolder("crafted_imgs"),
    )
    assertTrue(planCrafted.torrentsToUpsert.isEmpty()) // Both Ghost & EmptyDirect rejected cleanly!
    assertTrue(planCrafted.summary.warnings.any { it.contains("Ghost") })
    assertTrue(planCrafted.summary.warnings.any { it.contains("EmptyDirect") })

    // 6. URL / CatalogBook JSON sanitization helpers
    assertTrue(isValidBackupHttpUrl("https://example.com/audio.mp3"))
    assertFalse(isValidBackupHttpUrl("file:///data/local/tmp/a.mp3"))
    assertFalse(isValidBackupHttpUrl("content://com.example/1"))
    assertTrue(isValidBackupMagnetUri("magnet:?xt=urn:btih:$hashA"))
    assertFalse(isValidBackupMagnetUri("https://example.com/not-a-magnet"))
    val sanitizedBookJson = sanitizeCatalogBookJson(
      """{"id":"1","title":"Book","author":"A","text":"file:///secret","webSeeds":["https://archive.org/dl","file:///etc/hosts"],"chapters":[{"path":"a.mp3","title":"Ch 1","index":0},{"path":"bad.mp3","title":"Bad","index":-1}]}"""
    )
    assertNotNull(sanitizedBookJson)
    assertFalse(sanitizedBookJson!!.contains("file:///"))
    assertTrue(sanitizedBookJson.contains("https://archive.org/dl"))
    assertFalse(sanitizedBookJson.contains("bad.mp3"))
  }
}
