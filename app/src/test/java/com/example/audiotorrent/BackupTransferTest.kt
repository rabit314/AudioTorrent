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
import java.util.zip.ZipOutputStream

class BackupTransferTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  private val hashA = "1111111111111111111111111111111111111111"
  private val hashB = "2222222222222222222222222222222222222222"
  private val directId = "http:3333333333333333333333333333333333333333"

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
  fun fullRoundTripPreservesV081FieldsAndPortableImages() {
    val imgFile = tempFolder.newFile("cover.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)) }
    val staging = tempFolder.newFolder("staging")
    val snapshot = sampleSnapshot(imgFile)

    val payload = BackupMergeEngine.buildExportPayload(
      snapshot = snapshot,
      options = BackupExportOptions(selectedSections = BackupSection.entries.toSet()),
      appVersion = "0.9.0",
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
  fun specificBookExportFiltersOutUnselectedBooks() {
    val imgFile = tempFolder.newFile("img.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
    val snapshot = sampleSnapshot(imgFile)

    val payload = BackupMergeEngine.buildExportPayload(
      snapshot = snapshot,
      options = BackupExportOptions(
        selectedSections = setOf(BackupSection.LIBRARY, BackupSection.PROGRESS, BackupSection.BOOKMARKS, BackupSection.READ_ALONG_BOOKS, BackupSection.READ_ALONG_SYNC),
        selectedBookHashes = setOf(directId),
      ),
      appVersion = "0.9.0",
      platform = BackupPlatform.ANDROID,
    )

    assertEquals(listOf(directId), payload.torrents.map { it.infoHash })
    assertEquals(listOf(directId), payload.directTracks.map { it.bookId })
    assertEquals(listOf(directId), payload.playbackStates.map { it.infoHash })
    assertTrue(payload.bookmarks.isEmpty())
    assertTrue(payload.readAlongBooks.isEmpty())
    assertTrue(payload.readAlongImages.isEmpty())
    assertTrue(payload.readAlongTimings.isEmpty())
    assertNull(payload.preferences)
  }

  @Test
  fun mergeStrategiesHandleOverlapAndNormalizeCrossPlatformPreferences() {
    val imgFile = tempFolder.newFile("c.png").apply { writeBytes(byteArrayOf(9, 8, 7)) }
    val targetImages = tempFolder.newFolder("target_images")
    val incomingSnapshot = sampleSnapshot(imgFile)
    val incomingPayload = BackupMergeEngine.buildExportPayload(
      snapshot = incomingSnapshot,
      options = BackupExportOptions(BackupSection.entries.toSet()),
      appVersion = "0.9.0",
      platform = BackupPlatform.DESKTOP,
    )

    val local = BackupSnapshot(
      torrents = listOf(BackupTorrentRecord(hashA, "Dune (Local)", 900L, null, null, null)),
      catalogMeta = listOf(BackupCatalogMetaRecord(hashA, "Dune Local", null, 1.0f, false, "TORRENT_ORDER")),
      playbackStates = listOf(BackupPlaybackStateRecord(hashA, 0, 10_000L, 100_000L, 1000L, completed = false)),
      bookmarks = listOf(BackupBookmarkRecord(hashA, 0, "01 - Dune", 30_000L, "Great quote", 4000L)),
    )

    // 1. KEEP_MINE keeps local progress/sortOrder, fills missing magnet/torrent/cover, adds directId side-by-side, keeps prefs OFF
    val keepMine = BackupMergeEngine.planMerge(
      local = local,
      incoming = incomingPayload,
      options = BackupImportOptions(
        selectedSections = BackupSection.entries.toSet() - BackupSection.PREFERENCES,
        conflictStrategy = BackupConflictStrategy.KEEP_MINE,
      ),
      targetPlatform = BackupPlatform.ANDROID,
      targetImagesDir = targetImages,
    )
    assertTrue(keepMine.playbackStatesToUpsert.none { it.infoHash == hashA })
    assertTrue(keepMine.playbackStatesToUpsert.any { it.infoHash == directId })
    assertEquals(setOf(directId), keepMine.newDirectBookIds)
    assertTrue(keepMine.bookmarksToInsert.isEmpty()) // exact duplicate filtered out
    assertEquals("https://example.com/dune.jpg", keepMine.updatedCoverUrls[hashA])
    assertNull(keepMine.preferencesToApply)
    // Local metadata was already complete with TORRENT_ORDER, so KEEP_MINE leaves it untouched.
    assertTrue(keepMine.catalogMetaToApply.none { it.infoHash == hashA })

    // 2. PREFER_NEWER takes incoming newer progress (completed=true) and newer sortOrder/speed, normalizes HIGH -> ACCURATE
    val preferNewer = BackupMergeEngine.planMerge(
      local = local,
      incoming = incomingPayload,
      options = BackupImportOptions(
        selectedSections = BackupSection.entries.toSet(),
        conflictStrategy = BackupConflictStrategy.PREFER_NEWER,
      ),
      targetPlatform = BackupPlatform.ANDROID,
      targetImagesDir = targetImages,
    )
    val mergedDuneProgress = preferNewer.playbackStatesToUpsert.first { it.infoHash == hashA }
    assertEquals(42_000L, mergedDuneProgress.positionMs)
    assertTrue(mergedDuneProgress.completed)
    assertEquals("NATURAL_PATH", preferNewer.catalogMetaToApply.first { it.infoHash == hashA }.sortOrder)
    assertEquals("ACCURATE", preferNewer.preferencesToApply?.speechModelTier)
    assertEquals(true, preferNewer.preferencesToApply?.keepScreenOn)

    // 3. SKIP_OVERLAPPING skips hashA completely while still importing directId & wishlist
    val skipOverlap = BackupMergeEngine.planMerge(
      local = local,
      incoming = incomingPayload,
      options = BackupImportOptions(
        selectedSections = setOf(BackupSection.LIBRARY, BackupSection.PROGRESS, BackupSection.WISHLIST, BackupSection.PREFERENCES),
        conflictStrategy = BackupConflictStrategy.SKIP_OVERLAPPING,
      ),
      targetPlatform = BackupPlatform.DESKTOP,
      targetImagesDir = targetImages,
    )
    assertTrue(skipOverlap.torrentsToUpsert.none { it.infoHash == hashA })
    assertTrue(skipOverlap.torrentsToUpsert.any { it.infoHash == directId })
    assertEquals(1, skipOverlap.wishlistToInsert.size)
    assertEquals("HIGH", skipOverlap.preferencesToApply?.speechModelTier)
    assertNull(skipOverlap.preferencesToApply?.keepScreenOn)
  }

  @Test
  fun rejectsZipSlipAndUnsupportedFormatVersion() {
    val slipOut = ByteArrayOutputStream()
    ZipOutputStream(slipOut).use { zip ->
      zip.putNextEntry(ZipEntry("../evil.txt"))
      zip.write("bad".toByteArray())
      zip.closeEntry()
    }
    assertTrue(BackupArchive.inspectArchive(ByteArrayInputStream(slipOut.toByteArray())).isFailure)

    val badVersionOut = ByteArrayOutputStream()
    ZipOutputStream(badVersionOut).use { zip ->
      zip.putNextEntry(ZipEntry("manifest.json"))
      zip.write("""{"format":"audiotorrent-backup","formatVersion":99,"platform":"android","createdAt":1}""".toByteArray())
      zip.closeEntry()
    }
    assertTrue(BackupArchive.inspectArchive(ByteArrayInputStream(badVersionOut.toByteArray())).isFailure)
    assertFalse(BackupArchive.isBackupArchive(ByteArrayInputStream(badVersionOut.toByteArray())))
    assertFalse(BackupSection.PREFERENCES.defaultImport)
  }
}
