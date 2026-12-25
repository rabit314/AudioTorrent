package com.example.audiotorrent

import com.example.audiotorrent.data.lyrics.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioPreparationTest {
  @Test fun requiredSampleAccessMatchesLegacyDownsamplingAndSkipsPreSeekAudio() {
    val buffer = ByteBuffer.allocate(44_100 * 4).order(ByteOrder.LITTLE_ENDIAN)
    repeat(44_100) { i -> buffer.putShort((i % 5000).toShort()); buffer.putShort((-i % 4000).toShort()) }
    val resampler = Pcm16kResampler(250, 500)
    resampler.append(buffer, 0, buffer.capacity(), 0, 44_100, 2, false)
    assertEquals(8_000, resampler.size)
    var nextUs = 250_000.0
    var at = 0
    repeat(44_100) { frame ->
      if (frame * 1_000_000.0 / 44_100 >= nextUs && at < 8_000) {
        val expected = (buffer.getShort(frame * 4) / 32768f + buffer.getShort(frame * 4 + 2) / 32768f) / 2
        assertEquals(expected, resampler.samples[at++], 0f)
        nextUs += 62.5
      }
    }
    assertEquals(8_000, at)
  }

  @Test fun lowRateStereoAndFloatInputRetainDurationAndPitch() {
    val buffer = ByteBuffer.allocate(8_000 * 4).order(ByteOrder.LITTLE_ENDIAN)
    repeat(8_000) { i -> buffer.putShort((i % 1000).toShort()); buffer.putShort((i % 1000).toShort()) }
    val pcm = Pcm16kResampler(0, 1000)
    pcm.append(buffer, 0, buffer.capacity(), 0, 8_000, 2, false)
    assertEquals(16_000, pcm.size)
    assertEquals(0.5f / 32768f, pcm.samples[1], 1e-8f)
    val floats = ByteBuffer.allocate(16_000 * 4).order(ByteOrder.LITTLE_ENDIAN)
    repeat(16_000) { floats.putFloat(0.25f) }
    val direct = Pcm16kResampler(0, 1000)
    direct.append(floats, 0, floats.capacity(), 0, 16_000, 1, true)
    assertEquals(16_000, direct.size); assertEquals(0.25f, direct.samples.last(), 0f)
  }

  @Test fun overlappingBatchesCoverTheWindowAndPrioritizeThePlayhead() {
    val batches = SpeechBatches.plan(30 * 16_000, 25_000)
    assertEquals(18_000, batches.first().startMs)
    assertEquals(listOf(0L, 9_000L, 18_000L), batches.map { it.startMs }.sorted())
    assertEquals(1, SpeechBatches.plan(11 * 16_000, 5_000).size)
    val a = batches.first { it.startMs == 0L }; val b = batches.first { it.startMs == 9_000L }
    val merged = SpeechBatches.merge(mapOf(a to listOf(SpeechWord("before", 8000, 8500), SpeechWord("overlap", 10_000, 10_400)),
      b to listOf(SpeechWord("overlap", 10_000, 10_400), SpeechWord("after", 11_000, 11_500))))
    assertEquals(listOf("before", "overlap", "after"), merged.map { it.text })

    val balanced = SpeechBatches.planBalanced(24 * 16_000)
    assertEquals(2, balanced.size)
    assertEquals(0L, balanced[0].startMs)
    assertEquals(13_000L, balanced[0].endMs)
    assertEquals(11_000L, balanced[1].startMs)
    assertEquals(24_000L, balanced[1].endMs)
    val seamMerged = SpeechBatches.merge(mapOf(
      balanced[0] to listOf(SpeechWord("hello", 11_800, 12_150)),
      balanced[1] to listOf(SpeechWord("Hello", 11_900, 12_250), SpeechWord("world", 12_300, 12_700)),
    ))
    assertEquals(listOf("hello", "world"), seamMerged.map { it.text })
  }

  @Test fun timestampRoundingAcrossCodecBuffersDoesNotDropSamples() {
    val rate = 44_100
    val buffer = ByteBuffer.allocate(rate * 2).order(ByteOrder.LITTLE_ENDIAN)
    repeat(rate) { buffer.putShort(8192) }
    val pcm = Pcm16kResampler(0, 1000)
    var frame = 0
    while (frame < rate) {
      val count = minOf(1024, rate - frame)
      pcm.append(buffer, frame * 2, count * 2, kotlin.math.round(frame * 1_000_000.0 / rate).toLong(), rate, 1, false)
      frame += count
    }
    assertEquals(16_000, pcm.size)
    assertTrue(pcm.samples.all { it == 0.25f })
  }

  @Test fun focusBalancedOrdersClosestHalfFirstAndSequentialResamplerStitchesCleanly() {
    val samples = 23 * 16_000
    val tailFirst = SpeechBatches.planFocusBalanced(samples, focusMs = 19_000L)
    assertEquals(2, tailFirst.size)
    assertEquals(10_500L, tailFirst[0].startMs)
    assertEquals(23_000L, tailFirst[0].endMs)
    assertEquals(0L, tailFirst[1].startMs)
    assertEquals(12_500L, tailFirst[1].endMs)

    val headFirst = SpeechBatches.planFocusBalanced(samples, focusMs = 2_000L)
    assertEquals(0L, headFirst[0].startMs)
    assertEquals(10_500L, headFirst[1].startMs)

    // Verify Pcm16kResampler + trailing cache stitching maintains seamless 16kHz continuity.
    val first = Pcm16kResampler(maxSamples = 200, initialNextUs = 0.0)
    val pcmA = ByteBuffer.allocate(400 * 2).order(ByteOrder.LITTLE_ENDIAN)
    repeat(400) { idx -> pcmA.putShort((idx * 10).toShort()) }
    first.append(pcmA, 0, pcmA.capacity(), 0L, 16_000, 1, false)
    assertEquals(200, first.size)

    val tail = AudioWindowDecoder.stitchTrailingSamples(null, first.samples, first.size, maxTailSamples = 80)
    assertEquals(80, tail.size)
    assertEquals(first.samples[120], tail[0], 0f)

    val next = Pcm16kResampler(maxSamples = 120, initialNextUs = first.nextUs)
    next.append(pcmA, 0, pcmA.capacity(), 0L, 16_000, 1, false)
    assertEquals(120, next.size)
    assertEquals(first.samples[199] + 10f / 32768f, next.samples[0], 1e-6f)
  }

  @Test fun overlapAnchoredBatchMergeRecoversShiftedSeamWordsAndDeduplicatesMultiWordOverlap() {
    val batches = SpeechBatches.planBalanced(23 * 16_000)
    assertEquals(2, batches.size)
    // "drifted" straddles the 11.5s midpoint with slight timestamp disagreement between halves:
    // Batch 0 places midpoint at 11_550 (> 11_500) and Batch 1 places midpoint at 11_425 (< 11_500).
    // Hard midpoint cuts drop "drifted"; overlap-anchored splicing preserves it cleanly.
    val shiftedSeam = SpeechBatches.merge(mapOf(
      batches[0] to listOf(
        SpeechWord("the", 10_800, 11_100),
        SpeechWord("ship", 11_150, 11_400),
        SpeechWord("drifted", 11_400, 11_700),
      ),
      batches[1] to listOf(
        SpeechWord("drifted", 11_250, 11_600),
        SpeechWord("silently", 11_650, 12_000),
      ),
    ))
    assertEquals(listOf("the", "ship", "drifted", "silently"), shiftedSeam.map { it.text })

    // Two-word seam repeat across the overlap must deduplicate completely.
    val bigramOverlap = SpeechBatches.merge(mapOf(
      batches[0] to listOf(
        SpeechWord("in", 11_000, 11_200),
        SpeechWord("the", 11_220, 11_400),
        SpeechWord("dark", 11_410, 11_490),
      ),
      batches[1] to listOf(
        SpeechWord("the", 11_520, 11_650),
        SpeechWord("dark", 11_680, 11_850),
        SpeechWord("room", 11_900, 12_200),
      ),
    ))
    assertEquals(listOf("in", "the", "dark", "room"), bigramOverlap.map { it.text })

    // When no token matches inside the overlap, midpoint fallback still works cleanly.
    val noAnchor = SpeechBatches.merge(mapOf(
      batches[0] to listOf(SpeechWord("alpha", 11_000, 11_300)),
      batches[1] to listOf(SpeechWord("omega", 11_700, 12_000)),
    ))
    assertEquals(listOf("alpha", "omega"), noAnchor.map { it.text })
  }
}
