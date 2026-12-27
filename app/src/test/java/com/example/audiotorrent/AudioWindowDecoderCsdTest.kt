package com.example.audiotorrent

import com.example.audiotorrent.data.lyrics.AudioWindowDecoder
import com.example.audiotorrent.ui.torrent.filePlayedFilterLabel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioWindowDecoderCsdTest {

  @Test
  fun sanitizeAacCsd0RepairsTwoByteDependsOnCoreCoderFlag() {
    val broken = byteArrayOf(0x12, 0x12)
    val fixed = AudioWindowDecoder.sanitizeAacCsd0("audio/mp4a-latm", broken)
    assertArrayEquals(byteArrayOf(0x12, 0x10), fixed)

    // Standard AAC-LC 44.1 kHz stereo config stays untouched
    val standard = byteArrayOf(0x12, 0x10)
    assertArrayEquals(standard, AudioWindowDecoder.sanitizeAacCsd0("audio/mp4a-latm", standard))

    // Non-AAC codec config stays untouched
    assertArrayEquals(broken, AudioWindowDecoder.sanitizeAacCsd0("audio/opus", broken))

    // 3+ byte configs (room for 14-bit coreCoderDelay) stay untouched
    val longConfig = byteArrayOf(0x12, 0x12, 0x00, 0x00)
    assertArrayEquals(longConfig, AudioWindowDecoder.sanitizeAacCsd0("audio/mp4a-latm", longConfig))

    // channelConfig == 0 (program_config_element) stays untouched
    val chZero = byteArrayOf(0x12, 0x02)
    assertArrayEquals(chZero, AudioWindowDecoder.sanitizeAacCsd0("audio/mp4a-latm", chZero))

    // samplingFreqIndex == 0x0F (explicit 24-bit frequency) stays untouched
    val explicitRate = byteArrayOf(0x17, 0x92.toByte())
    assertArrayEquals(explicitRate, AudioWindowDecoder.sanitizeAacCsd0("audio/mp4a-latm", explicitRate))
  }

  @Test
  fun filePlayedFilterLabelDistinguishesStartedActiveAndPlayed() {
    assertEquals("Played (1)", filePlayedFilterLabel(playedCount = 1, touchedCount = 1))
    assertEquals("Played (3)", filePlayedFilterLabel(playedCount = 3, touchedCount = 3))
    assertEquals("Started (1)", filePlayedFilterLabel(playedCount = 0, touchedCount = 1))
    assertEquals("Started (2)", filePlayedFilterLabel(playedCount = 0, touchedCount = 2))
    assertEquals("Active (3)", filePlayedFilterLabel(playedCount = 1, touchedCount = 3))
  }
}
