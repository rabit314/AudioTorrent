package com.example.audiotorrent

import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.NATURAL_PATH_COMPARATOR
import com.example.audiotorrent.data.filterTorrentFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentFileFilterTest {

  private val sampleFiles = listOf(
    AudioFile(
      index = 0,
      path = "Warhammer/Disc 1/01 - Prologue.mp3",
      name = "01 - Prologue.mp3",
      size = 10_000L,
      downloadedBytes = 10_000L,
      isAudio = true,
    ),
    AudioFile(
      index = 1,
      path = "Warhammer/Disc 1/02 - The Dock.mp3",
      name = "02 - The Dock.mp3",
      size = 20_000L,
      downloadedBytes = 5_000L,
      isAudio = true,
    ),
    AudioFile(
      index = 2,
      path = "Warhammer/Disc 2/14 - The Siege of Helsreach.mp3",
      name = "14 - The Siege of Helsreach.mp3",
      size = 30_000L,
      downloadedBytes = 0L,
      isAudio = true,
      chapterTitle = "Chapter XIV: Hive Helsreach",
    ),
    AudioFile(
      index = 3,
      path = "Warhammer/Disc 2/15 - Epilogue.mp3",
      name = "15 - Epilogue.mp3",
      size = 15_000L,
      downloadedBytes = 15_000L,
      isAudio = true,
    ),
  )

  @Test
  fun blankQueryReturnsAllFilesInOriginalOrder() {
    assertEquals(sampleFiles, filterTorrentFiles(sampleFiles, ""))
    assertEquals(sampleFiles, filterTorrentFiles(sampleFiles, "   \t  "))
  }

  @Test
  fun matchesAcrossDirectoryAndFilenameCaseInsensitively() {
    val result = filterTorrentFiles(sampleFiles, "DISC 2 helsreach")
    assertEquals(listOf(2), result.map { it.index })
  }

  @Test
  fun matchesChapterTitleMetadata() {
    val result = filterTorrentFiles(sampleFiles, "hive xiv")
    assertEquals(listOf(2), result.map { it.index })
  }

  @Test
  fun matchesTrackNumberPrefix() {
    val result = filterTorrentFiles(sampleFiles, "#4")
    assertEquals(listOf(3), result.map { it.index })
  }

  @Test
  fun preservesCallerSortOrder() {
    val sorted = sampleFiles.reversed().sortedWith(NATURAL_PATH_COMPARATOR)
    val result = filterTorrentFiles(sorted, "disc 2")
    assertEquals(listOf(2, 3), result.map { it.index })
  }

  @Test
  fun noMatchReturnsEmptyList() {
    assertTrue(filterTorrentFiles(sampleFiles, "nonexistent chapter 999").isEmpty())
  }

  @Test
  fun handlesLargeMultiFileTorrent() {
    val largeList = (0 until 500).map { idx ->
      val disc = (idx / 50) + 1
      AudioFile(
        index = idx,
        path = "Omnibus/Disc $disc/Track ${idx + 1} - Part $idx.mp3",
        name = "Track ${idx + 1} - Part $idx.mp3",
        size = 1_000_000L,
        downloadedBytes = 0L,
        isAudio = true,
      )
    }
    val matches = filterTorrentFiles(largeList, "disc 7 #342")
    assertEquals(listOf(341), matches.map { it.index })
  }
}
