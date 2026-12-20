package com.example.audiotorrent.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PlaybackStateIsolationTest {

  @Test
  fun withoutTicks_stripsPositionAndBufferedMsSoMetaStateStaysStable() {
    val tick1 = PlaybackUi(
      title = "Chapter 1",
      subtitle = "Dune",
      coverUrl = "https://example.com/cover.jpg",
      infoHash = "abc123",
      fileIndex = 0,
      isPlaying = true,
      hasMedia = true,
      positionMs = 12_350L,
      durationMs = 3_600_000L,
      bufferedMs = 45_000L,
      speed = 1.25f,
      hasNext = true,
      hasPrevious = false,
    )
    val tick2 = tick1.copy(positionMs = 12_700L, bufferedMs = 48_000L)

    assertNotEquals(tick1, tick2)
    assertEquals(tick1.withoutTicks(), tick2.withoutTicks())
    assertEquals(0L, tick1.withoutTicks().positionMs)
    assertEquals(0L, tick1.withoutTicks().bufferedMs)
    assertEquals(3_600_000L, tick1.withoutTicks().durationMs)
  }

  @Test
  fun withoutTicks_detectsMetadataTransitions() {
    val playing = PlaybackUi(
      title = "Chapter 1",
      infoHash = "abc123",
      fileIndex = 0,
      isPlaying = true,
      hasMedia = true,
      positionMs = 10_000L,
      durationMs = 60_000L,
    )
    val paused = playing.copy(isPlaying = false)
    val nextChapter = playing.copy(fileIndex = 1, title = "Chapter 2")
    val faster = playing.copy(speed = 1.5f)

    assertNotEquals(playing.withoutTicks(), paused.withoutTicks())
    assertNotEquals(playing.withoutTicks(), nextChapter.withoutTicks())
    assertNotEquals(playing.withoutTicks(), faster.withoutTicks())
  }

  @Test
  fun playbackProgress_tracksPositionDurationAndBufferedMs() {
    val p1 = PlaybackProgress(positionMs = 1_000L, durationMs = 10_000L, bufferedMs = 3_000L)
    val p2 = PlaybackProgress(positionMs = 1_350L, durationMs = 10_000L, bufferedMs = 3_500L)

    assertNotEquals(p1, p2)
    assertEquals(1_350L, p2.positionMs)
    assertEquals(10_000L, p2.durationMs)
    assertEquals(3_500L, p2.bufferedMs)
  }
}
