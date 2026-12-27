package com.example.audiotorrent

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.NATURAL_PATH_COMPARATOR
import com.example.audiotorrent.data.PreviewFile
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.filterPreviewFiles
import com.example.audiotorrent.data.filterTorrentFiles
import com.example.audiotorrent.ui.common.createBottomSheetListScrollGuard
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentPreviewAndProgressTest {

  @Test
  fun playbackProgressCoversUnplayedPartialTouchedAndCompletedStates() {
    val unplayed = AudioFile(
      index = 0,
      path = "Book/01.mp3",
      name = "01.mp3",
      size = 1000L,
      downloadedBytes = 0L,
      isAudio = true,
    )
    assertEquals(0f, unplayed.playbackProgress, 0.0001f)
    assertFalse(unplayed.isTouched)

    val partial = unplayed.copy(savedPositionMs = 45_000L, savedDurationMs = 100_000L)
    assertEquals(0.45f, partial.playbackProgress, 0.001f)
    assertTrue(partial.isTouched)

    val tinyStart = unplayed.copy(savedPositionMs = 5_000L, savedDurationMs = 3_600_000L)
    assertTrue(tinyStart.playbackProgress >= 0.04f)
    assertTrue(tinyStart.isTouched)

    val unknownDuration = unplayed.copy(savedPositionMs = 12_000L, savedDurationMs = 0L)
    assertEquals(0.08f, unknownDuration.playbackProgress, 0.001f)
    assertTrue(unknownDuration.isTouched)

    val nearEnd = unplayed.copy(savedPositionMs = 96_000L, savedDurationMs = 100_000L)
    assertEquals(1f, nearEnd.playbackProgress, 0.0001f)

    val manualPlayed = unplayed.copy(savedPositionMs = 0L, savedDurationMs = 0L, isPlayed = true)
    assertEquals(1f, manualPlayed.playbackProgress, 0.0001f)
    assertTrue(manualPlayed.isTouched)
  }

  @Test
  fun torrentPreviewSummarizesFormatsAndCountsNonAudio() {
    val files = listOf(
      PreviewFile(0, "Series/[01] Book One/ch01.mp3", "ch01.mp3", 10_000L, true),
      PreviewFile(1, "Series/[01] Book One/ch02.mp3", "ch02.mp3", 12_000L, true),
      PreviewFile(2, "Series/[02] Book Two/full.m4b", "full.m4b", 50_000L, true),
      PreviewFile(3, "Series/cover.jpg", "cover.jpg", 2_000L, false),
      PreviewFile(4, "Series/book.epub", "book.epub", 5_000L, false),
    )
    val preview = TorrentPreview(
      title = "Series",
      sourceLabel = "Torrent file",
      totalBytes = files.sumOf { it.sizeBytes },
      files = files,
    )

    assertEquals(3, preview.audioFiles.size)
    assertEquals(2, preview.nonAudioCount)
    assertEquals("2 MP3 · 1 M4B", preview.formatSummary)
  }

  @Test
  fun filterPreviewFilesMatchesFolderFilenameAndTrackNumber() {
    val files = listOf(
      PreviewFile(0, "Collection/[01] Soul Hunter/01.mp3", "01.mp3", 100L, true),
      PreviewFile(1, "Collection/[02] Blood Reaver/02.mp3", "02.mp3", 100L, true),
      PreviewFile(2, "Collection/[03] Void Stalker/03.m4b", "03.m4b", 100L, true),
    )

    assertEquals(3, filterPreviewFiles(files, "").size)
    assertEquals(listOf(files[1]), filterPreviewFiles(files, "blood reaver"))
    assertEquals(listOf(files[2]), filterPreviewFiles(files, "#3"))
    assertEquals(listOf(files[2]), filterPreviewFiles(files, "m4b"))
  }

  @Test
  fun stressTestThousandFileCollectionPreviewSortingAndProgress() {
    val previewFiles = ArrayList<PreviewFile>(1050)
    val audioFiles = ArrayList<AudioFile>(1000)
    var idx = 0
    for (book in 1..100) {
      val folder = "MegaCollection/[${book.toString().padStart(3, '0')}] Book $book"
      for (ch in 1..10) {
        val ext = if (book % 4 == 0) "m4b" else "mp3"
        val name = "Chapter_${ch.toString().padStart(2, '0')}.$ext"
        val path = "$folder/$name"
        previewFiles.add(PreviewFile(idx, path, name, 25_000_000L, true))
        val dur = 3_600_000L
        val pos = when (idx % 5) {
          0 -> 0L // unplayed
          1 -> 5_000L // tiny start
          2 -> 1_800_000L // 50%
          3 -> 3_500_000L // >= 95% auto-completed
          else -> 15_000L // unknown duration
        }
        val effectiveDur = if (idx % 5 == 4) 0L else dur
        audioFiles.add(
          AudioFile(
            index = idx,
            path = path,
            name = name,
            size = 25_000_000L,
            downloadedBytes = 0L,
            isAudio = true,
            savedPositionMs = pos,
            savedDurationMs = effectiveDur,
            isPlayed = idx % 10 == 9,
          )
        )
        idx++
      }
      if (book % 2 == 0) {
        previewFiles.add(PreviewFile(idx++, "$folder/companion.epub", "companion.epub", 1_200_000L, false))
      }
    }

    val startNs = System.nanoTime()
    val preview = TorrentPreview(
      title = "MegaCollection",
      sourceLabel = "Torrent file",
      totalBytes = previewFiles.sumOf { it.sizeBytes },
      files = previewFiles,
    )
    assertEquals(1000, preview.audioFiles.size)
    assertEquals(50, preview.nonAudioCount)
    assertEquals("750 MP3 · 250 M4B", preview.formatSummary)

    // Repeated preview filtering across 1,050 entries
    repeat(25) {
      val hits = filterPreviewFiles(preview.audioFiles, "Book 77 Chapter_05")
      assertEquals(1, hits.size)
    }

    // Natural sorting + scoped filtering across 1,000 AudioFiles
    val sorted = audioFiles.sortedWith(NATURAL_PATH_COMPARATOR)
    assertEquals(1000, sorted.size)
    repeat(25) {
      val hits = filterTorrentFiles(sorted, "Book 42")
      assertEquals(10, hits.size)
    }

    // Progress invariants on every single file
    for (file in sorted) {
      assertFalse(file.playbackProgress.isNaN())
      assertFalse(file.playbackProgress.isInfinite())
      assertTrue(file.playbackProgress in 0f..1f)
      if (!file.isTouched) assertEquals(0f, file.playbackProgress, 0.0001f)
      if (file.isTouched) assertTrue(file.playbackProgress > 0f)
    }

    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
    assertTrue("Stress test exceeded 2000ms budget (took ${elapsedMs}ms)", elapsedMs < 2000L)
  }

  @Test
  fun playbackProgressHandlesPathologicalBoundsSafely() {
    val negative = AudioFile.computePlaybackProgress(-100L, -500L, false)
    assertEquals(0f, negative, 0.0001f)

    val overflow = AudioFile.computePlaybackProgress(Long.MAX_VALUE, 1000L, false)
    assertEquals(1f, overflow, 0.0001f)

    val hugeDuration = AudioFile.computePlaybackProgress(1L, Long.MAX_VALUE, false)
    assertTrue(hugeDuration in 0.04f..1f)

    val bytesA = byteArrayOf(1, 2, 3)
    val bytesB = byteArrayOf(1, 2, 3)
    val p1 = TorrentPreview("T", "h", "Torrent file", null, 10L, emptyList(), torrentBytes = bytesA)
    val p2 = TorrentPreview("T", "h", "Torrent file", null, 10L, emptyList(), torrentBytes = bytesB)
    assertEquals(p1, p2)
    assertEquals(p1.hashCode(), p2.hashCode())
  }

  @Test
  fun bottomSheetListScrollGuardBlocksBottomFlingSpilloverWhilePreservingDragStretchAndDismiss() = runTest {
    val guard = createBottomSheetListScrollGuard()

    // UserInput drags pass through untouched so native bottom stretch ("jelly") and top drag-to-dismiss work
    assertEquals(
      Offset.Zero,
      guard.onPostScroll(consumed = Offset.Zero, available = Offset(0f, -120f), source = NestedScrollSource.UserInput),
    )
    assertEquals(
      Offset.Zero,
      guard.onPostScroll(consumed = Offset.Zero, available = Offset(0f, 120f), source = NestedScrollSource.UserInput),
    )

    // Leftover fling (SideEffect) boundary ticks are consumed so they don't jolt the sheet
    assertEquals(
      Offset(0f, -80f),
      guard.onPostScroll(consumed = Offset(0f, -10f), available = Offset(0f, -80f), source = NestedScrollSource.SideEffect),
    )

    // Upward (negative y) leftover fling velocity at rock bottom is always consumed
    assertEquals(
      Velocity(0f, -6500f),
      guard.onPostFling(consumed = Velocity(0f, -1200f), available = Velocity(0f, -6500f)),
    )
    assertEquals(
      Velocity(0f, -4000f),
      guard.onPostFling(consumed = Velocity.Zero, available = Velocity(0f, -4000f)),
    )

    // Downward leftover fling velocity after the list itself scrolled (hitting top item) is consumed
    assertEquals(
      Velocity(0f, 3200f),
      guard.onPostFling(consumed = Velocity(0f, 900f), available = Velocity(0f, 3200f)),
    )

    // Pure top-of-list downward drag-to-dismiss fling (consumed.y == 0) passes through untouched
    assertEquals(
      Velocity.Zero,
      guard.onPostFling(consumed = Velocity.Zero, available = Velocity(0f, 2800f)),
    )
  }
}
