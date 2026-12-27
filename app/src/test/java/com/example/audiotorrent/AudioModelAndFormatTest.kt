package com.example.audiotorrent

import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.BookSortTimestamps
import com.example.audiotorrent.data.FileSortOrder
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.isAudioFile
import com.example.audiotorrent.data.sortLibraryBooks
import com.example.audiotorrent.data.sortedByOrder
import com.example.audiotorrent.playback.QueueTrack
import com.example.audiotorrent.ui.formatBytes
import com.example.audiotorrent.ui.formatDuration
import com.example.audiotorrent.ui.formatRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioModelAndFormatTest {

  @Test
  fun isAudioFile_recognizesSupportedAudioExtensions() {
    assertTrue(isAudioFile("chapter1.mp3"))
    assertTrue(isAudioFile("audiobook.m4b"))
    assertTrue(isAudioFile("track01.FLAC"))
    assertTrue(isAudioFile("podcast.opus"))
    assertTrue(isAudioFile("song.ogg"))
    assertTrue(isAudioFile("recording.wav"))
    assertTrue(isAudioFile("audio.aac"))
    assertTrue(isAudioFile("file.m4a"))
  }

  @Test
  fun isAudioFile_rejectsNonAudioExtensions() {
    assertFalse(isAudioFile("cover.jpg"))
    assertFalse(isAudioFile("book.pdf"))
    assertFalse(isAudioFile("info.nfo"))
    assertFalse(isAudioFile("meta.json"))
    assertFalse(isAudioFile("archive.zip"))
    assertFalse(isAudioFile("video.mp4"))
    assertFalse(isAudioFile("noextension"))
  }

  @Test
  fun formatBytes_formatsProperly() {
    assertEquals("500 B", formatBytes(500L))
    assertEquals("1.0 KB", formatBytes(1024L))
    assertEquals("10.5 MB", formatBytes((10.5 * 1024 * 1024).toLong()))
    assertEquals("1.5 GB", formatBytes((1.5 * 1024 * 1024 * 1024).toLong()))
  }

  @Test
  fun formatRate_includesPerSecond() {
    assertEquals("1.0 MB/s", formatRate(1024 * 1024L))
  }

  @Test
  fun formatDuration_handlesZeroMinutesAndHours() {
    assertEquals("0:00", formatDuration(0L))
    assertEquals("0:45", formatDuration(45_000L))
    assertEquals("5:30", formatDuration(330_000L))
    // Multi-hour audiobook duration (e.g. 2 hours, 15 minutes, 4 seconds)
    assertEquals("2:15:04", formatDuration((2 * 3600 + 15 * 60 + 4) * 1000L))
  }

  @Test
  fun audioFile_calculatesProgressAndDownloaded() {
    val file = AudioFile(
      index = 0,
      path = "book/track1.mp3",
      name = "track1.mp3",
      size = 10_000_000L,
      downloadedBytes = 5_000_000L,
      isAudio = true,
      isWanted = true,
      savedPositionMs = 45_000L,
    )

    assertEquals(0.5f, file.progress, 0.001f)
    assertFalse(file.isDownloaded)

    val completedFile = file.copy(downloadedBytes = 10_000_000L)
    assertEquals(1.0f, completedFile.progress, 0.001f)
    assertTrue(completedFile.isDownloaded)
  }

  @Test
  fun queueTrack_navigationLogic() {
    val tracks = listOf(
      QueueTrack("hash1", 0, "Track 1", "Album"),
      QueueTrack("hash1", 1, "Track 2", "Album"),
      QueueTrack("hash1", 2, "Track 3", "Album"),
    )

    var currentIndex = 0
    fun hasNext() = currentIndex < tracks.size - 1
    fun hasPrevious() = currentIndex > 0

    assertTrue(hasNext())
    assertFalse(hasPrevious())

    currentIndex++
    assertTrue(hasNext())
    assertTrue(hasPrevious())

    currentIndex++
    assertFalse(hasNext())
    assertTrue(hasPrevious())
  }

  private fun libraryBook(hash: String, name: String) = TorrentUi(
    infoHash = hash,
    name = name,
    state = "Finished",
    progress = 1f,
    downloadRate = 0L,
    uploadRate = 0L,
    peers = 0,
    seeds = 0,
    totalBytes = 100L,
    doneBytes = 100L,
    hasMetadata = true,
    files = emptyList(),
  )

  @Test
  fun sortLibraryBooks_placesActiveAndLastPlayedOnTopThenAddedDescThenAlphabetical() {
    val books = listOf(
      libraryBook("ramses", "Christian Jacq - Ramses Series"),
      libraryBook("helsreach", "Helsreach.m4b"),
      libraryBook("horus", "Horus Heresy"),
      libraryBook("money", "Psychology of Money"),
      libraryBook("infinite", "The Infinite and the Divine"),
      libraryBook("alpha", "A New Unplayed Book"),
    )
    val timestamps = mapOf(
      "ramses" to BookSortTimestamps(lastPlayedAt = 0L, addedAt = 1_000L), // manual mark-played (0L) must not hijack
      "helsreach" to BookSortTimestamps(lastPlayedAt = 5_000L, addedAt = 2_000L),
      "horus" to BookSortTimestamps(lastPlayedAt = 9_000L, addedAt = 500L),
      "money" to BookSortTimestamps(lastPlayedAt = 0L, addedAt = 8_000L), // newer unplayed
      "infinite" to BookSortTimestamps(lastPlayedAt = 0L, addedAt = 3_000L), // active before first DB save
      "alpha" to BookSortTimestamps(lastPlayedAt = 0L, addedAt = 1_000L), // same addedAt as ramses -> A-Z tie-breaker
    )

    val sorted = sortLibraryBooks(books, timestamps, activeInfoHash = "infinite")
    assertEquals(
      listOf("infinite", "horus", "helsreach", "money", "alpha", "ramses"),
      sorted.map { it.infoHash },
    )

    // Without an active override, played books still order strictly by lastPlayedAt DESC.
    val idleSorted = sortLibraryBooks(books, timestamps, activeInfoHash = null)
    assertEquals(
      listOf("horus", "helsreach", "money", "infinite", "alpha", "ramses"),
      idleSorted.map { it.infoHash },
    )
  }

  @Test
  fun audioFilesSortedByOrder_alignsOutOfOrderTorrentIndicesIntoNaturalPathOrder() {
    val files = listOf(
      AudioFile(0, "The Infinite and the Divine/The Infinite and the Divine - 28.mp3", "The Infinite and the Divine - 28.mp3", 10L, 0L, true),
      AudioFile(1, "The Infinite and the Divine/The Infinite and the Divine - 13.mp3", "The Infinite and the Divine - 13.mp3", 10L, 0L, true),
      AudioFile(2, "The Infinite and the Divine/The Infinite and the Divine - 01.mp3", "The Infinite and the Divine - 01.mp3", 10L, 0L, true),
      AudioFile(13, "The Infinite and the Divine/The Infinite and the Divine - 02.mp3", "The Infinite and the Divine - 02.mp3", 10L, 0L, true),
      AudioFile(28, "The Infinite and the Divine/The Infinite and the Divine - 03.mp3", "The Infinite and the Divine - 03.mp3", 10L, 0L, true),
    )

    assertEquals(listOf(0, 1, 2, 13, 28), files.sortedByOrder(FileSortOrder.TORRENT_ORDER).map { it.index })
    assertEquals(listOf(2, 13, 28, 1, 0), files.sortedByOrder(FileSortOrder.NATURAL_PATH).map { it.index })
  }
}
