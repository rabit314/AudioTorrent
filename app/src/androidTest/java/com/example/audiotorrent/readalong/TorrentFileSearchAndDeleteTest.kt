package com.example.audiotorrent.readalong

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.FileSortOrder
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.audiobookbay.AudioBookDetail
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.audiobookbay.DirectAudioTrack
import com.example.audiotorrent.data.lyrics.EpubBook
import com.example.audiotorrent.data.lyrics.EpubChapter
import com.example.audiotorrent.data.lyrics.ReadAlongStore
import com.example.audiotorrent.data.lyrics.ReadAlongTrack
import com.example.audiotorrent.data.lyrics.StoredReadAlongBook
import com.example.audiotorrent.data.lyrics.TimedLine
import com.example.audiotorrent.direct.DirectAudioEngine
import com.example.audiotorrent.ui.torrent.TorrentDetailContent
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TorrentFileSearchAndDeleteTest {

  @get:Rule
  val compose = createAndroidComposeRule<ComponentActivity>()

  private fun sampleTorrent(): TorrentUi {
    val files = listOf(
      AudioFile(0, "Book/Disc 1/01 - Prologue.mp3", "01 - Prologue.mp3", 100_000L, 100_000L, true),
      AudioFile(1, "Book/Disc 1/02 - Departure.mp3", "02 - Departure.mp3", 100_000L, 40_000L, true),
      AudioFile(2, "Book/Disc 2/03 - The Siege.mp3", "03 - The Siege.mp3", 100_000L, 0L, true),
      AudioFile(3, "Book/Disc 2/04 - Epilogue.mp3", "04 - Epilogue.mp3", 100_000L, 100_000L, true),
    )
    return TorrentUi(
      infoHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
      name = "Helsreach Collection",
      state = "Downloading",
      progress = 0.6f,
      downloadRate = 0L,
      uploadRate = 0L,
      peers = 2,
      seeds = 1,
      totalBytes = 400_000L,
      doneBytes = 240_000L,
      hasMetadata = true,
      files = files,
    )
  }

  @Test
  fun fileSearchFiltersScopedListAndKeepsFullQueueOnPlay() {
    val torrent = sampleTorrent()
    var playedIndex = -1
    var playedQueueSize = -1

    compose.setContent {
      MaterialTheme {
        TorrentDetailContent(
          infoHash = torrent.infoHash,
          torrent = torrent,
          activePlaybackHash = null,
          activePlaybackFileIndex = -1,
          preparingFileIndex = null,
          deletingFileIndices = emptySet(),
          errorMessage = null,
          onDismissError = {},
          onBack = {},
          onToggleBookDownload = {},
          onToggleFileDownload = { _, _ -> },
          onPlayFile = { file, fullQueue ->
            playedIndex = file.index
            playedQueueSize = fullQueue.size
          },
          onDeleteLocalFiles = {},
          onRemoveBook = {},
        )
      }
    }

    compose.onNodeWithText("Audio files (4)").assertIsDisplayed()
    compose.onNodeWithTag("torrent-file-search").performTextInput("disc 2 siege")
    compose.onNodeWithText("Audio files (1 of 4)").assertIsDisplayed()
    compose.onNodeWithTag("torrent-file-row-2").assertIsDisplayed()
    compose.onNodeWithTag("torrent-file-row-0").assertDoesNotExist()

    // Playing from a filtered list must still pass the full sorted queue for chapter auto-advance.
    compose.onNodeWithContentDescription("Play 03 - The Siege.mp3").performClick()
    assertEquals(2, playedIndex)
    assertEquals(4, playedQueueSize)

    // Clear filter restores all 4 rows.
    compose.onNodeWithTag("torrent-file-search-clear").performClick()
    compose.onNodeWithText("Audio files (4)").assertIsDisplayed()
    compose.onNodeWithTag("torrent-file-row-0").assertIsDisplayed()
  }

  @Test
  fun perFileDeleteDialogIsExplicitAndDistinctFromRemovingTorrent() {
    val torrent = sampleTorrent()
    var deletedIndices: Set<Int>? = null
    var removedWholeBook = false

    compose.setContent {
      MaterialTheme {
        TorrentDetailContent(
          infoHash = torrent.infoHash,
          torrent = torrent,
          activePlaybackHash = torrent.infoHash,
          activePlaybackFileIndex = 0,
          preparingFileIndex = null,
          deletingFileIndices = emptySet(),
          errorMessage = null,
          onDismissError = {},
          onBack = {},
          onToggleBookDownload = {},
          onToggleFileDownload = { _, _ -> },
          onPlayFile = { _, _ -> },
          onDeleteLocalFiles = { deletedIndices = it },
          onRemoveBook = { removedWholeBook = true },
        )
      }
    }

    // Downloaded and partially downloaded files show per-file delete; 0-byte file does not.
    compose.onNodeWithTag("delete-file-0").assertIsDisplayed()
    compose.onNodeWithTag("delete-file-1").assertIsDisplayed()
    compose.onNodeWithTag("delete-file-2").assertDoesNotExist()
    compose.onNodeWithTag("clear-offline-files").assertIsDisplayed()

    compose.onNodeWithTag("delete-file-0").performClick()
    compose.onNodeWithText("Delete local file?").assertIsDisplayed()
    compose.onNodeWithText("This chapter is currently loaded — playback will stop before deleting the local file.")
      .assertIsDisplayed()
    compose.onNodeWithTag("confirm-delete-local-file").performClick()

    assertEquals(setOf(0), deletedIndices)
    assertFalse(removedWholeBook)
  }

  @Test
  fun directAudioPerFileDeleteRemovesOnlyTargetFileAndPreservesBookAndReadAlong() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "test_per_file_delete_${System.currentTimeMillis()}.db"
    val db = TorrentDatabase(context, dbName)
    val engine = DirectAudioEngine(context, db)
    val bookId = "${TorrentUi.DIRECT_HTTP_PREFIX}perfiletest_${System.currentTimeMillis()}"
    val bookDir = File(File(context.filesDir, "direct_audio"), bookId.removePrefix(TorrentUi.DIRECT_HTTP_PREFIX))

    try {
      val detail = AudioBookDetail(
        title = "Helsreach Direct Test",
        infoHash = bookId,
        magnetUri = "",
        source = AudioBookSource.HDAUDIOBOOKS,
        directTracks = listOf(
          DirectAudioTrack(0, "Chapter 1", "https://example.com/ch1.mp3", 16L),
          DirectAudioTrack(1, "Chapter 2", "https://example.com/ch2.mp3", 16L),
        ),
      )
      assertTrue(engine.addBook(detail).isSuccess)

      // Seed local downloaded files for both chapters on disk.
      bookDir.mkdirs()
      val file0 = File(bookDir, "0000.mp3").apply { writeBytes(ByteArray(16) { 1 }) }
      val part0 = File(bookDir, "0000.mp3.part").apply { writeBytes(ByteArray(4) { 2 }) }
      val file1 = File(bookDir, "0001.mp3").apply { writeBytes(ByteArray(16) { 3 }) }
      db.saveDirectTrackWanted(bookId, 0, true)
      db.saveDirectTrackWanted(bookId, 1, true)
      db.updateDirectTrackProgress(bookId, 0, 16L, 16L)
      db.updateDirectTrackProgress(bookId, 1, 16L, 16L)
      db.savePlaybackPosition(bookId, 0, 42_000L, 120_000L)

      // Attach read-along book & synced timing to verify retention across local audio deletion.
      val readAlongStore = ReadAlongStore(db)
      val track0 = ReadAlongTrack(bookId, 0)
      val storedBook = StoredReadAlongBook(
        id = "$bookId:book",
        book = EpubBook("Helsreach", "Aaron Dembski-Bowden", listOf(EpubChapter(1, "c1", "c1.xhtml", "Ch 1", "In the grim darkness.", 4))),
        fileName = "helsreach.epub",
      )
      readAlongStore.attach(track0, storedBook, setOf(0, 1))
      readAlongStore.saveWindow(track0, storedBook.id, 0L, 20_000L, listOf(TimedLine(101L, 1_000L, 3_000L, "")))

      // Delete only chapter 0 locally.
      val deleteResult = engine.deleteLocalFiles(bookId, setOf(0))
      assertTrue(deleteResult.isSuccess)
      assertEquals(20L, deleteResult.getOrThrow())

      // Chapter 0 removed from disk; sibling chapter 1 completely untouched.
      assertFalse(file0.exists())
      assertFalse(part0.exists())
      assertTrue(file1.exists())
      assertEquals(16L, file1.length())

      // Book remains in DB & engine state with chapter 0 reset and chapter 1 still downloaded.
      assertNotNull(db.getTorrent(bookId))
      val uiBook = engine.find(bookId)
      assertNotNull(uiBook)
      val ch0 = uiBook!!.audioFiles.first { it.index == 0 }
      val ch1 = uiBook.audioFiles.first { it.index == 1 }
      assertEquals(0L, ch0.downloadedBytes)
      assertFalse(ch0.isWanted)
      assertEquals(16L, ch0.size)
      assertTrue(ch1.isDownloaded)
      assertTrue(ch1.isWanted)

      // Playback resume position and read-along book/timings are preserved!
      assertEquals(42_000L, db.getPlaybackPosition(bookId, 0))
      assertNotNull(readAlongStore.book(track0))
      assertEquals(1, readAlongStore.timings(track0, storedBook.id).size)
    } finally {
      engine.shutdown()
      bookDir.deleteRecursively()
      db.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun mixedTorrentShowsTypeChipsDefaultsToAudioAndKeepsAudioOnlyPlaybackQueue() {
    val mixedFiles = listOf(
      AudioFile(0, "Book/01 - Opening.mp3", "01 - Opening.mp3", 100_000L, 100_000L, isAudio = true),
      AudioFile(1, "Book/02 - Finale.mp3", "02 - Finale.mp3", 100_000L, 0L, isAudio = true),
      AudioFile(2, "Book/cover.jpg", "cover.jpg", 20_000L, 20_000L, isAudio = false),
      AudioFile(3, "Book/companion.epub", "companion.epub", 50_000L, 0L, isAudio = false),
      AudioFile(4, "Book/release.nfo", "release.nfo", 2_000L, 2_000L, isAudio = false),
    )
    val torrent = sampleTorrent().copy(files = mixedFiles)
    var playedQueueSize = -1
    var openedOtherIndex = -1

    compose.setContent {
      MaterialTheme {
        TorrentDetailContent(
          infoHash = torrent.infoHash,
          torrent = torrent,
          activePlaybackHash = null,
          activePlaybackFileIndex = -1,
          preparingFileIndex = null,
          deletingFileIndices = emptySet(),
          errorMessage = null,
          onDismissError = {},
          onBack = {},
          onToggleBookDownload = {},
          onToggleFileDownload = { _, _ -> },
          onPlayFile = { _, fullQueue -> playedQueueSize = fullQueue.size },
          onDeleteLocalFiles = {},
          onRemoveBook = {},
          onOpenOtherFile = { openedOtherIndex = it.index },
        )
      }
    }

    // Defaults to Audio showing only audio files until user switches to All or Other.
    compose.onNodeWithText("Audio files (2)").assertIsDisplayed()
    compose.onNodeWithTag("file-type-filter-ALL").assertIsDisplayed()
    compose.onNodeWithTag("file-type-filter-AUDIO").assertIsDisplayed()
    compose.onNodeWithTag("file-type-filter-OTHER").assertIsDisplayed()
    compose.onNodeWithTag("torrent-file-row-0").assertIsDisplayed()
    compose.onNodeWithTag("torrent-other-file-row-2").assertDoesNotExist()

    // Switching to All reveals non-audio files alongside audio files.
    compose.onNodeWithTag("file-type-filter-ALL").performClick()
    compose.onNodeWithText("Files (5)").assertIsDisplayed()
    compose.onNodeWithTag("torrent-other-file-row-2").assertIsDisplayed()

    // Playing audio from All still passes strictly audio tracks to ExoPlayer.
    compose.onNodeWithContentDescription("Play 01 - Opening.mp3").performClick()
    assertEquals(2, playedQueueSize)

    // Filter to Other shows only non-audio files and opens downloaded cover.jpg.
    compose.onNodeWithTag("file-type-filter-OTHER").performClick()
    compose.onNodeWithText("Other files (3)").assertIsDisplayed()
    compose.onNodeWithTag("torrent-file-row-0").assertDoesNotExist()
    compose.onNodeWithTag("torrent-other-file-row-2").performClick()
    assertEquals(2, openedOtherIndex)

    // Scoped search finds non-audio files by extension too.
    compose.onNodeWithTag("file-type-filter-ALL").performClick()
    compose.onNodeWithTag("torrent-file-search").performTextInput("epub")
    compose.onNodeWithText("Files (1 of 5)").assertIsDisplayed()
    compose.onNodeWithTag("torrent-other-file-row-3").assertIsDisplayed()
  }

  @Test
  fun torrentDetailRespectsInitialSortOrderAndReportsSortChanges() {
    val files = listOf(
      AudioFile(0, "Book/Book - 28.mp3", "Book - 28.mp3", 100_000L, 0L, isAudio = true),
      AudioFile(1, "Book/Book - 01.mp3", "Book - 01.mp3", 100_000L, 0L, isAudio = true),
    )
    val torrent = sampleTorrent().copy(files = files)
    var savedOrder: FileSortOrder? = null
    var playedQueueIndices: List<Int> = emptyList()

    compose.setContent {
      MaterialTheme {
        TorrentDetailContent(
          infoHash = torrent.infoHash,
          torrent = torrent,
          activePlaybackHash = null,
          activePlaybackFileIndex = -1,
          preparingFileIndex = null,
          deletingFileIndices = emptySet(),
          errorMessage = null,
          onDismissError = {},
          onBack = {},
          onToggleBookDownload = {},
          onToggleFileDownload = { _, _ -> },
          onPlayFile = { _, queue -> playedQueueIndices = queue.map { it.index } },
          onDeleteLocalFiles = {},
          onRemoveBook = {},
          initialSortOrder = FileSortOrder.NATURAL_PATH,
          onSortOrderChanged = { savedOrder = it },
        )
      }
    }

    compose.onNodeWithContentDescription("Play Book - 01.mp3").performClick()
    assertEquals(listOf(1, 0), playedQueueIndices)

    compose.onNodeWithTag("file-sort-TORRENT_ORDER").performClick()
    assertEquals(FileSortOrder.TORRENT_ORDER, savedOrder)
  }

  @Test
  fun nonAudioOnlyTorrentDisplaysFilesAndSupportsDownloadAll() {
    val files = listOf(
      AudioFile(0, "Pack/handbook.pdf", "handbook.pdf", 40_000L, 40_000L, isAudio = false),
      AudioFile(1, "Pack/map.png", "map.png", 10_000L, 0L, isAudio = false),
    )
    val torrent = sampleTorrent().copy(files = files)
    var bulkWanted: Boolean? = null
    var openedIndex = -1

    compose.setContent {
      MaterialTheme {
        TorrentDetailContent(
          infoHash = torrent.infoHash,
          torrent = torrent,
          activePlaybackHash = null,
          activePlaybackFileIndex = -1,
          preparingFileIndex = null,
          deletingFileIndices = emptySet(),
          errorMessage = null,
          onDismissError = {},
          onBack = {},
          onToggleBookDownload = { bulkWanted = it },
          onToggleFileDownload = { _, _ -> },
          onPlayFile = { _, _ -> },
          onDeleteLocalFiles = {},
          onRemoveBook = {},
          onOpenOtherFile = { openedIndex = it.index },
        )
      }
    }

    compose.onNodeWithText("This torrent has no playable audio files.").assertDoesNotExist()
    compose.onNodeWithText("Files (2)").assertIsDisplayed()
    compose.onNodeWithTag("download-all-other-files").performClick()
    assertEquals(true, bulkWanted)

    compose.onNodeWithTag("torrent-other-file-row-0").performClick()
    assertEquals(0, openedIndex)
  }

  @Test
  fun audioRowTapOpensPausedWhilePlayStartsPlaybackAndStartedChipLabelIsAccurate() {
    val startedFile = AudioFile(
      index = 0,
      path = "Celestine The Living Saint - Andy Clark.m4b",
      name = "Celestine The Living Saint - Andy Clark.m4b",
      size = 429_947_430L,
      downloadedBytes = 15_300_000L,
      isAudio = true,
      savedPositionMs = 143_000L,
      savedDurationMs = 27_083_640L,
      isPlayed = false,
    )
    val torrent = sampleTorrent().copy(files = listOf(startedFile))
    var openedIndex = -1
    var playedIndex = -1

    compose.setContent {
      MaterialTheme {
        TorrentDetailContent(
          infoHash = torrent.infoHash,
          torrent = torrent,
          activePlaybackHash = null,
          activePlaybackFileIndex = -1,
          preparingFileIndex = null,
          deletingFileIndices = emptySet(),
          errorMessage = null,
          onDismissError = {},
          onBack = {},
          onToggleBookDownload = {},
          onToggleFileDownload = { _, _ -> },
          onPlayFile = { file, _ -> playedIndex = file.index },
          onOpenFile = { file, _ -> openedIndex = file.index },
          onDeleteLocalFiles = {},
          onRemoveBook = {},
        )
      }
    }

    compose.onNodeWithText("Started (1)").assertIsDisplayed()
    compose.onNodeWithText("Played (1)").assertDoesNotExist()

    compose.onNodeWithTag("torrent-file-row-0").performClick()
    assertEquals(0, openedIndex)
    assertEquals(-1, playedIndex)

    compose.onNodeWithContentDescription("Play Celestine The Living Saint - Andy Clark.m4b").performClick()
    assertEquals(0, playedIndex)
  }
}
