package com.example.audiotorrent.readalong

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import com.example.audiotorrent.data.lyrics.AudioWindowDecoder
import com.example.audiotorrent.data.lyrics.ReadAlongTrack
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M4bDecoderFallbackTest {

  private fun mp4Box(type: String, payload: ByteArray): ByteArray {
    val out = ByteBuffer.allocate(8 + payload.size)
    out.putInt(8 + payload.size)
    out.put(type.toByteArray(Charsets.US_ASCII))
    out.put(payload)
    return out.array()
  }

  private fun encodeAacToneFrames(sampleRate: Int = 44_100, channels: Int = 2, durationMs: Int = 2_200): Pair<List<ByteArray>, ByteArray> {
    val mime = MediaFormat.MIMETYPE_AUDIO_AAC
    val format = MediaFormat.createAudioFormat(mime, sampleRate, channels).apply {
      setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
      setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
      setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
    }
    val encoder = MediaCodec.createEncoderByType(mime)
    encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    encoder.start()
    val frames = ArrayList<ByteArray>()
    var csd0: ByteArray? = null
    val totalFrames = (sampleRate * durationMs) / 1000
    var submittedFrames = 0
    var inputEos = false
    var outputEos = false
    val info = MediaCodec.BufferInfo()
    try {
      while (!outputEos) {
        if (!inputEos) {
          val inIdx = encoder.dequeueInputBuffer(5_000)
          if (inIdx >= 0) {
            val buf = encoder.getInputBuffer(inIdx)!!
            buf.clear()
            val maxPcmFrames = buf.remaining() / (channels * 2)
            val chunkFrames = minOf(1024, maxPcmFrames, totalFrames - submittedFrames)
            if (chunkFrames <= 0) {
              encoder.queueInputBuffer(inIdx, 0, 0, submittedFrames * 1_000_000L / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              inputEos = true
            } else {
              buf.order(ByteOrder.LITTLE_ENDIAN)
              for (i in 0 until chunkFrames) {
                val sampleIdx = submittedFrames + i
                val v = (sin(2.0 * PI * 440.0 * sampleIdx / sampleRate) * 18_000.0).toInt().toShort()
                repeat(channels) { buf.putShort(v) }
              }
              val ptsUs = submittedFrames * 1_000_000L / sampleRate
              encoder.queueInputBuffer(inIdx, 0, chunkFrames * channels * 2, ptsUs, 0)
              submittedFrames += chunkFrames
            }
          }
        }
        val outIdx = encoder.dequeueOutputBuffer(info, 5_000)
        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          val outFmt = encoder.outputFormat
          outFmt.getByteBuffer("csd-0")?.let { b ->
            val dup = b.duplicate()
            csd0 = ByteArray(dup.remaining()).also { dup.get(it) }
          }
        } else if (outIdx >= 0) {
          val outBuf = encoder.getOutputBuffer(outIdx)!!
          if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 && info.size > 0) {
            if (csd0 == null) {
              val arr = ByteArray(info.size)
              outBuf.position(info.offset)
              outBuf.get(arr, 0, info.size)
              csd0 = arr
            }
          } else if (info.size > 0) {
            val arr = ByteArray(info.size)
            outBuf.position(info.offset)
            outBuf.get(arr, 0, info.size)
            frames += arr
          }
          if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputEos = true
          encoder.releaseOutputBuffer(outIdx, false)
        }
      }
    } finally {
      runCatching { encoder.stop() }
      runCatching { encoder.release() }
    }
    return frames to (csd0 ?: byteArrayOf(0x12, 0x10))
  }

  private fun buildM4b(frames: List<ByteArray>, ascBytes: ByteArray, sampleRate: Int = 44_100, channels: Int = 2): ByteArray {
    val sampleCount = frames.size
    val durSamples = sampleCount * 1024L
    val durMs = (durSamples * 1000L / sampleRate).toInt()
    val ftyp = mp4Box("ftyp", "isom\u0000\u0000\u0002\u0000isomiso2mp41".toByteArray(Charsets.US_ASCII))

    val mvhdPayload = ByteBuffer.allocate(100).apply {
      putInt(0); putInt(0); putInt(0); putInt(1000); putInt(durMs)
      putInt(0x00010000); putShort(0x0100); position(position() + 10)
      putInt(0x00010000); putInt(0); putInt(0)
      putInt(0); putInt(0x00010000); putInt(0)
      putInt(0); putInt(0); putInt(0x40000000)
      position(position() + 24)
      putInt(2)
    }.array()
    val mvhd = mp4Box("mvhd", mvhdPayload)

    val tkhdPayload = ByteBuffer.allocate(84).apply {
      putInt(3); putInt(0); putInt(0); putInt(1); putInt(0); putInt(durMs)
      position(position() + 8)
      putShort(0); putShort(0); putShort(0x0100); putShort(0)
      putInt(0x00010000); putInt(0); putInt(0)
      putInt(0); putInt(0x00010000); putInt(0)
      putInt(0); putInt(0); putInt(0x40000000)
      putInt(0); putInt(0)
    }.array()
    val tkhd = mp4Box("tkhd", tkhdPayload)

    val mdhdPayload = ByteBuffer.allocate(24).apply {
      putInt(0); putInt(0); putInt(0); putInt(sampleRate); putInt(durSamples.toInt()); putShort(0x55C4.toShort()); putShort(0)
    }.array()
    val mdhd = mp4Box("mdhd", mdhdPayload)

    val hdlrPayload = ByteArrayOutputStream().apply {
      write(ByteBuffer.allocate(24).putInt(0).putInt(0).put("soun".toByteArray(Charsets.US_ASCII)).putInt(0).putInt(0).putInt(0).array())
      write("SoundHandler\u0000".toByteArray(Charsets.US_ASCII))
    }.toByteArray()
    val hdlr = mp4Box("hdlr", hdlrPayload)

    val smhd = mp4Box("smhd", ByteArray(8))
    val url = mp4Box("url ", ByteBuffer.allocate(4).putInt(1).array())
    val dref = mp4Box("dref", ByteBuffer.allocate(8).putInt(0).putInt(1).array() + url)
    val dinf = mp4Box("dinf", dref)

    val ascDesc = byteArrayOf(0x05, ascBytes.size.toByte()) + ascBytes
    val dcBody = ByteBuffer.allocate(13 + ascDesc.size).apply {
      put(0x40); put(0x15); put(0); put(0); put(0); putInt(96_000); putInt(96_000); put(ascDesc)
    }.array()
    val dcDesc = byteArrayOf(0x04, dcBody.size.toByte()) + dcBody
    val slDesc = byteArrayOf(0x06, 0x01, 0x02)
    val esBody = byteArrayOf(0x00, 0x01, 0x00) + dcDesc + slDesc
    val esDesc = byteArrayOf(0x03, esBody.size.toByte()) + esBody
    val esds = mp4Box("esds", ByteArray(4) + esDesc)

    val mp4aPayload = ByteBuffer.allocate(28 + esds.size).apply {
      position(6); putShort(1); position(position() + 8)
      putShort(channels.toShort()); putShort(16); putInt(0); putInt(sampleRate shl 16)
      put(esds)
    }.array()
    val stsd = mp4Box("stsd", ByteBuffer.allocate(8).putInt(0).putInt(1).array() + mp4Box("mp4a", mp4aPayload))

    val stts = mp4Box("stts", ByteBuffer.allocate(16).putInt(0).putInt(1).putInt(sampleCount).putInt(1024).array())
    val stsc = mp4Box("stsc", ByteBuffer.allocate(20).putInt(0).putInt(1).putInt(1).putInt(sampleCount).putInt(1).array())
    val stszBuf = ByteBuffer.allocate(12 + sampleCount * 4).apply {
      putInt(0); putInt(0); putInt(sampleCount)
      frames.forEach { putInt(it.size) }
    }
    val stsz = mp4Box("stsz", stszBuf.array())

    fun assembleMoov(chunkOffset: Int): ByteArray {
      val stco = mp4Box("stco", ByteBuffer.allocate(12).putInt(0).putInt(1).putInt(chunkOffset).array())
      val stbl = mp4Box("stbl", stsd + stts + stsc + stsz + stco)
      val minf = mp4Box("minf", smhd + dinf + stbl)
      val mdia = mp4Box("mdia", mdhd + hdlr + minf)
      val trak = mp4Box("trak", tkhd + mdia)
      return mp4Box("moov", mvhd + trak)
    }

    val moovSize = assembleMoov(0).size
    val dataOffset = ftyp.size + moovSize + 8
    val moov = assembleMoov(dataOffset)
    val mdatPayload = ByteArrayOutputStream().apply { frames.forEach { write(it) } }.toByteArray()
    return ftyp + moov + mp4Box("mdat", mdatPayload)
  }

  private fun cappedDataSource(file: File, maxReadBytes: Int): MediaDataSource {
    val raf = RandomAccessFile(file, "r")
    val len = file.length()
    return object : MediaDataSource() {
      @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= len) return -1
        if (size == 0) return 0
        val count = minOf(size.toLong(), len - position, maxReadBytes.toLong()).toInt()
        raf.seek(position)
        raf.readFully(buffer, offset, count)
        return count
      }
      override fun getSize(): Long = len
      @Synchronized override fun close() = raf.close()
    }
  }

  @Test
  fun media3FallbackDecodesMalformed1212M4bAcrossDirectAndCappedSources() = runBlocking {
    val (frames, _) = encodeAacToneFrames()
    assertTrue("Expected encoded AAC frames", frames.size > 40)
    // Patch AudioSpecificConfig to 0x12 0x12 (dependsOnCoreCoder=1 without coreCoderDelay), matching Celestine.m4b.
    val malformedM4b = buildM4b(frames, byteArrayOf(0x12, 0x12))
    val tempFile = File.createTempFile("celestine-1212-", ".m4b")
    try {
      tempFile.writeBytes(malformedM4b)

      // Confirm Android's platform MediaExtractor genuinely rejects this exact 0x12 0x12 container.
      val platformExtractor = MediaExtractor()
      try {
        platformExtractor.setDataSource(tempFile.absolutePath)
        assertEquals("Expected platform MediaExtractor to reject 0x12 0x12", 0, platformExtractor.trackCount)
      } finally {
        platformExtractor.release()
      }

      // Confirm AudioWindowDecoder succeeds via Media3AudioDemuxer + sanitizeAacCsd0 on full and 64KB-capped sources.
      for (cap in listOf(Int.MAX_VALUE, 64 * 1024)) {
        val decoder = AudioWindowDecoder(idleMillis = 0L) { cappedDataSource(tempFile, cap) }
        try {
          val track = ReadAlongTrack("m4b-fallback-$cap", 0)
          val pcmFirst = decoder.decode(track, startMs = 0L, durationMs = 1_000L)
          assertTrue("cap=$cap first window samples=${pcmFirst.size}", pcmFirst.size >= 14_000)
          val peak = pcmFirst.maxOf { abs(it) }
          assertTrue("cap=$cap expected audible tone PCM, peak=$peak", peak > 0.05f)

          val pcmSecond = decoder.decode(track, startMs = 900L, durationMs = 900L)
          assertTrue("cap=$cap second sequential window samples=${pcmSecond.size}", pcmSecond.size >= 12_000)
          assertTrue("cap=$cap expected audible tone PCM in second window", pcmSecond.maxOf { abs(it) } > 0.05f)
        } finally {
          decoder.releaseAndAwait()
        }
      }
    } finally {
      tempFile.delete()
    }
  }
}
