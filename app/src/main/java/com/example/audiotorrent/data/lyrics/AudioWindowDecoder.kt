package com.example.audiotorrent.data.lyrics

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

interface BufferAwareMediaDataSource {
  val waitingForBuffer: Boolean
}

class WaitingForAudioBufferException(
  message: String = "Waiting for verified audio data. Playback can continue.",
  cause: Throwable? = null,
) : IOException(message, cause)

fun interface ReadAlongAudioDecoder {
  suspend fun decode(track: ReadAlongTrack, startMs: Long, durationMs: Long): FloatArray
  fun release() {}
  suspend fun releaseAndAwait() { release() }
}

internal interface AudioDemuxer {
  val format: MediaFormat
  val sampleTimeUs: Long
  fun seekTo(timeUs: Long)
  fun readSampleData(target: ByteBuffer): Int
  fun sampleFlags(): Int
  fun advance(): Boolean
  fun release()
}

private class PlatformAudioDemuxer(
  private val extractor: MediaExtractor,
  override val format: MediaFormat,
) : AudioDemuxer {
  override val sampleTimeUs: Long get() = extractor.sampleTime
  override fun seekTo(timeUs: Long) {
    extractor.seekTo(timeUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
  }
  override fun readSampleData(target: ByteBuffer): Int = extractor.readSampleData(target, 0)
  override fun sampleFlags(): Int = extractor.sampleFlags
  override fun advance(): Boolean = extractor.advance()
  override fun release() {
    runCatching { extractor.release() }
  }
}

@OptIn(UnstableApi::class)
private class Media3AudioDemuxer private constructor(
  private val extractor: Extractor,
  private val source: MediaDataSource,
  private val fileSize: Long,
  private val seekMap: SeekMap,
  override val format: MediaFormat,
  private val sampleQueue: ArrayDeque<QueuedSample>,
  private val pendingSampleBytes: ByteArrayOutputStream,
  private val sampleState: SampleCaptureState,
) : AudioDemuxer {
  private data class QueuedSample(val timeUs: Long, val flags: Int, val data: ByteArray)

  private class SampleCaptureState {
    var discardLeading = false
  }

  private val positionHolder = PositionHolder()
  private var inputPosition = 0L
  private var input: DefaultExtractorInput? = null
  private var ended = false
  private var currentSample: QueuedSample? = null

  private val dataReader = DataReader { buffer, offset, length ->
    if (length == 0) return@DataReader 0
    val read = try {
      source.readAt(inputPosition, buffer, offset, length)
    } catch (err: IOException) {
      if ((source as? BufferAwareMediaDataSource)?.waitingForBuffer == true) {
        throw WaitingForAudioBufferException(cause = err)
      }
      throw err
    }
    if (read < 0) {
      C.RESULT_END_OF_INPUT
    } else {
      inputPosition += read
      read
    }
  }

  override val sampleTimeUs: Long get() = currentSample?.timeUs ?: -1L

  override fun seekTo(timeUs: Long) {
    pendingSampleBytes.reset()
    sampleQueue.clear()
    currentSample = null
    ended = false
    sampleState.discardLeading = false
    val clampedUs = timeUs.coerceAtLeast(0L)
    val seekPosition = if (seekMap.isSeekable) {
      seekMap.getSeekPoints(clampedUs).first.position.coerceAtLeast(0L)
    } else {
      0L
    }
    inputPosition = seekPosition
    input = DefaultExtractorInput(dataReader, seekPosition, lengthForExtractor(fileSize))
    extractor.seek(seekPosition, clampedUs)
    pumpNextSample()
  }

  override fun readSampleData(target: ByteBuffer): Int {
    val sample = currentSample ?: return -1
    if (sample.data.size > target.remaining()) {
      throw IOException("Decoded audio sample (${sample.data.size} bytes) exceeded codec input buffer (${target.remaining()} bytes).")
    }
    target.put(sample.data)
    return sample.data.size
  }

  override fun sampleFlags(): Int {
    val media3Flags = currentSample?.flags ?: 0
    var out = 0
    if (media3Flags and C.BUFFER_FLAG_KEY_FRAME != 0) {
      out = out or MediaCodec.BUFFER_FLAG_KEY_FRAME
    }
    return out
  }

  override fun advance(): Boolean {
    currentSample = null
    return pumpNextSample()
  }

  override fun release() {
    pendingSampleBytes.reset()
    sampleQueue.clear()
    currentSample = null
    runCatching { extractor.release() }
  }

  private fun pumpNextSample(): Boolean {
    sampleQueue.pollFirst()?.let {
      currentSample = it
      return true
    }
    if (ended) return false
    var consecutiveSeeks = 0
    var steps = 0
    while (!ended && sampleQueue.isEmpty()) {
      if (++steps > MAX_READ_STEPS_PER_SAMPLE) {
        throw IOException("Audio extractor stalled before reaching the next audio frame.")
      }
      val activeInput = input ?: DefaultExtractorInput(dataReader, inputPosition, lengthForExtractor(fileSize)).also {
        input = it
      }
      positionHolder.position = inputPosition
      val result = extractor.read(activeInput, positionHolder)
      if ((source as? BufferAwareMediaDataSource)?.waitingForBuffer == true) {
        throw WaitingForAudioBufferException()
      }
      when (result) {
        Extractor.RESULT_CONTINUE -> {
          inputPosition = activeInput.position
        }
        Extractor.RESULT_SEEK -> {
          if (++consecutiveSeeks > MAX_CONSECUTIVE_SEEKS) {
            throw IOException("Audio extractor exceeded maximum seek attempts.")
          }
          val target = positionHolder.position.coerceAtLeast(0L)
          inputPosition = target
          input = DefaultExtractorInput(dataReader, target, lengthForExtractor(fileSize))
        }
        Extractor.RESULT_END_OF_INPUT -> {
          ended = true
          break
        }
        else -> throw IOException("Unexpected extractor state: $result")
      }
      if (sampleQueue.isNotEmpty()) consecutiveSeeks = 0
    }
    currentSample = sampleQueue.pollFirst()
    return currentSample != null
  }

  companion object {
    private const val MAX_CONSECUTIVE_SEEKS = 64
    private const val MAX_PREPARE_STEPS = 4_096
    private const val MAX_READ_STEPS_PER_SAMPLE = 2_048

    private fun lengthForExtractor(fileSize: Long): Long =
      if (fileSize > 0L) fileSize else C.LENGTH_UNSET.toLong()

    fun open(source: MediaDataSource): Pair<Media3AudioDemuxer, OpenDiagnostics> {
      val fileSize = runCatching { source.size }.getOrDefault(-1L)
      var readerPos = 0L
      val reader = DataReader { buffer, offset, length ->
        if (length == 0) return@DataReader 0
        val read = try {
          source.readAt(readerPos, buffer, offset, length)
        } catch (err: IOException) {
          if ((source as? BufferAwareMediaDataSource)?.waitingForBuffer == true) {
            throw WaitingForAudioBufferException(cause = err)
          }
          throw err
        }
        if (read < 0) {
          C.RESULT_END_OF_INPUT
        } else {
          readerPos += read
          read
        }
      }

      val candidates = DefaultExtractorsFactory()
        .setDisableArtworkMetadata(true)
        .setSubtitleParserFactory(SubtitleParser.Factory.UNSUPPORTED)
        .createExtractors()

      var selected: Extractor? = null
      val sniffLog = StringBuilder()
      for (candidate in candidates) {
        if ((source as? BufferAwareMediaDataSource)?.waitingForBuffer == true) {
          throw WaitingForAudioBufferException()
        }
        readerPos = 0L
        val sniffInput = DefaultExtractorInput(reader, 0L, lengthForExtractor(fileSize))
        var sniffErr: Throwable? = null
        val matched = try {
          candidate.sniff(sniffInput)
        } catch (eof: EOFException) {
          sniffErr = eof
          false
        } catch (waiting: WaitingForAudioBufferException) {
          candidates.forEach { runCatching { it.release() } }
          throw waiting
        } catch (err: Throwable) {
          sniffErr = err
          if ((source as? BufferAwareMediaDataSource)?.waitingForBuffer == true) {
            candidates.forEach { runCatching { it.release() } }
            throw WaitingForAudioBufferException()
          }
          false
        }
        if (matched) {
          selected = candidate
          break
        } else {
          if (candidate.javaClass.simpleName.contains("Mp4")) {
            val details = runCatching { candidate.sniffFailureDetails }.getOrNull()
            sniffLog.append("${candidate.javaClass.simpleName}(err=${sniffErr?.javaClass?.simpleName}:${sniffErr?.message}, details=$details) ")
          }
          runCatching { candidate.release() }
        }
      }
      if (selected == null) {
        android.util.Log.w("ReadAlongPerf", "media3 sniff failed fileSize=$fileSize $sniffLog")
      }

      val extractor = selected ?: error("This file has no decodable audio track.")
      val sampleQueue = ArrayDeque<QueuedSample>()
      val pendingSampleBytes = ByteArrayOutputStream()
      val sampleState = SampleCaptureState()
      var selectedTrackId: Int? = null
      var selectedFormat: Format? = null
      var tracksEnded = false
      var resolvedSeekMap: SeekMap? = null
      val discardScratch = ByteArray(16 * 1024)
      val sampleScratch = ByteArray(16 * 1024)

      val noOpTrack = object : TrackOutput {
        override fun format(format: Format) {}
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
          val toRead = minOf(length, discardScratch.size)
          val n = input.read(discardScratch, 0, toRead)
          if (n == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return C.RESULT_END_OF_INPUT
            throw EOFException()
          }
          return n
        }
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
          data.skipBytes(length)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {}
      }

      val audioTrackOutput = object : TrackOutput {
        override fun format(format: Format) {
          if (format.sampleMimeType?.startsWith("audio/") == true) {
            selectedFormat = format
          }
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
          val toRead = minOf(length, sampleScratch.size)
          val n = input.read(sampleScratch, 0, toRead)
          if (n == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return C.RESULT_END_OF_INPUT
            throw EOFException()
          }
          if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN && !sampleState.discardLeading && n > 0) {
            pendingSampleBytes.write(sampleScratch, 0, n)
          }
          return n
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
          if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN && !sampleState.discardLeading && length > 0) {
            val chunk = ByteArray(length)
            data.readBytes(chunk, 0, length)
            pendingSampleBytes.write(chunk)
          } else {
            data.skipBytes(length)
          }
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
          if (sampleState.discardLeading) {
            pendingSampleBytes.reset()
            return
          }
          val all = pendingSampleBytes.toByteArray()
          val end = (all.size - offset).coerceIn(0, all.size)
          val start = (end - size).coerceIn(0, end)
          val sampleData = all.copyOfRange(start, end)
          pendingSampleBytes.reset()
          if (offset > 0 && end < all.size) {
            pendingSampleBytes.write(all, end, all.size - end)
          }
          if (sampleData.isNotEmpty()) {
            sampleQueue.addLast(QueuedSample(timeUs = timeUs, flags = flags, data = sampleData))
          }
        }
      }

      val output = object : ExtractorOutput {
        override fun track(id: Int, type: Int): TrackOutput {
          if (type == C.TRACK_TYPE_AUDIO && selectedTrackId == null) {
            selectedTrackId = id
            return audioTrackOutput
          }
          return if (selectedTrackId == id) audioTrackOutput else noOpTrack
        }

        override fun endTracks() {
          tracksEnded = true
        }

        override fun seekMap(seekMap: SeekMap) {
          resolvedSeekMap = seekMap
        }
      }

      try {
        extractor.init(output)
        readerPos = 0L
        var input = DefaultExtractorInput(reader, 0L, lengthForExtractor(fileSize))
        val holder = PositionHolder()
        var steps = 0
        var consecutiveSeeks = 0
        while (!(tracksEnded && selectedFormat != null && resolvedSeekMap != null)) {
          if (++steps > MAX_PREPARE_STEPS) {
            error("This file has no decodable audio track.")
          }
          holder.position = readerPos
          val res = extractor.read(input, holder)
          if ((source as? BufferAwareMediaDataSource)?.waitingForBuffer == true) {
            throw WaitingForAudioBufferException()
          }
          when (res) {
            Extractor.RESULT_CONTINUE -> {
              readerPos = input.position
              consecutiveSeeks = 0
            }
            Extractor.RESULT_SEEK -> {
              if (++consecutiveSeeks > MAX_CONSECUTIVE_SEEKS) {
                error("This file has no decodable audio track.")
              }
              readerPos = holder.position.coerceAtLeast(0L)
              input = DefaultExtractorInput(reader, readerPos, lengthForExtractor(fileSize))
            }
            Extractor.RESULT_END_OF_INPUT -> break
            else -> break
          }
        }

        val media3Format = selectedFormat ?: error("This file has no decodable audio track.")
        val seekMap = resolvedSeekMap ?: SeekMap.Unseekable(C.TIME_UNSET)
        val mime = media3Format.sampleMimeType ?: error("This file has no decodable audio track.")
        check(mime.startsWith("audio/")) { "This file has no decodable audio track." }
        var sanitizedCsd0 = false
        val mediaFormat = MediaFormat().apply {
          setString(MediaFormat.KEY_MIME, mime)
          if (media3Format.sampleRate > 0) setInteger(MediaFormat.KEY_SAMPLE_RATE, media3Format.sampleRate)
          if (media3Format.channelCount > 0) setInteger(MediaFormat.KEY_CHANNEL_COUNT, media3Format.channelCount)
          if (media3Format.maxInputSize > 0) setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, media3Format.maxInputSize)
          if (media3Format.pcmEncoding != Format.NO_VALUE) setInteger(MediaFormat.KEY_PCM_ENCODING, media3Format.pcmEncoding)
          val durationUs = seekMap.durationUs
          if (durationUs > 0L && durationUs != C.TIME_UNSET) setLong(MediaFormat.KEY_DURATION, durationUs)
          media3Format.initializationData.forEachIndexed { idx, bytes ->
            val clean = if (idx == 0) {
              AudioWindowDecoder.sanitizeAacCsd0(mime, bytes).also { if (!it.contentEquals(bytes)) sanitizedCsd0 = true }
            } else {
              bytes
            }
            setByteBuffer("csd-$idx", ByteBuffer.wrap(clean))
          }
        }

        val demuxer = Media3AudioDemuxer(
          extractor = extractor,
          source = source,
          fileSize = fileSize,
          seekMap = seekMap,
          format = mediaFormat,
          sampleQueue = sampleQueue,
          pendingSampleBytes = pendingSampleBytes,
          sampleState = sampleState,
        )
        return demuxer to OpenDiagnostics(
          demuxer = "media3",
          extractorName = extractor.javaClass.simpleName,
          mime = mime,
          sanitizedCsd0 = sanitizedCsd0,
        )
      } catch (error: Throwable) {
        runCatching { extractor.release() }
        throw error
      }
    }
  }
}

private data class OpenDiagnostics(
  val demuxer: String,
  val extractorName: String,
  val mime: String,
  val sanitizedCsd0: Boolean,
)

class AudioWindowDecoder(
  private val idleMillis: Long,
  private val dataSource: suspend (ReadAlongTrack) -> MediaDataSource,
) : ReadAlongAudioDecoder {
  constructor(dataSource: suspend (ReadAlongTrack) -> MediaDataSource) : this(15_000L, dataSource)

  private data class DecoderSession(
    val track: ReadAlongTrack,
    val demuxer: AudioDemuxer,
    val codec: MediaCodec,
    val source: MediaDataSource,
    var rate: Int,
    var channels: Int,
    var encoding: Int,
    var cacheStartSample: Long = -1L,
    var cacheEndSample: Long = -1L,
    var cacheSamples: FloatArray = FloatArray(0),
    var nextUs: Double = 0.0,
    var outputEnded: Boolean = false,
  ) {
    fun resetCursor() {
      cacheStartSample = -1L
      cacheEndSample = -1L
      cacheSamples = FloatArray(0)
      nextUs = 0.0
      outputEnded = false
    }

    fun closeQuietly() {
      runCatching { codec.stop() }
      runCatching { codec.release() }
      runCatching { demuxer.release() }
      runCatching { source.close() }
    }
  }

  private val mutex = Mutex()
  private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val sessionEpoch = AtomicLong(0L)
  private var session: DecoderSession? = null
  private var idleJob: Job? = null

  override suspend fun decode(track: ReadAlongTrack, startMs: Long, durationMs: Long): FloatArray = withContext(Dispatchers.IO) {
    require(durationMs in 1..30_000) { "Audio analysis windows must be bounded." }
    mutex.withLock {
      idleJob?.cancel()
      idleJob = null
      sessionEpoch.incrementAndGet()
      val reusable = session?.takeIf { it.track == track }
      if (reusable != null) {
        try {
          val pcm = decodeWithSession(reusable, startMs, durationMs, reused = true)
          scheduleIdleReleaseLocked()
          return@withLock pcm
        } catch (error: CancellationException) {
          closeSessionLocked()
          throw error
        } catch (waiting: WaitingForAudioBufferException) {
          closeSessionLocked()
          throw waiting
        } catch (_: Throwable) {
          closeSessionLocked()
        }
      } else if (session != null) {
        closeSessionLocked()
      }

      val fresh = openSession(track)
      session = fresh
      try {
        val pcm = decodeWithSession(fresh, startMs, durationMs, reused = false)
        scheduleIdleReleaseLocked()
        pcm
      } catch (error: Throwable) {
        closeSessionLocked()
        throw error
      }
    }
  }

  override fun release() {
    val epoch = sessionEpoch.incrementAndGet()
    idleScope.launch {
      mutex.withLock {
        if (sessionEpoch.get() == epoch) {
          idleJob?.cancel()
          idleJob = null
          closeSessionLocked()
        }
      }
    }
  }

  override suspend fun releaseAndAwait() {
    val epoch = sessionEpoch.incrementAndGet()
    withContext(Dispatchers.IO) {
      mutex.withLock {
        if (sessionEpoch.get() == epoch) {
          idleJob?.cancel()
          idleJob = null
          closeSessionLocked()
        }
      }
    }
  }

  private fun scheduleIdleReleaseLocked() {
    idleJob?.cancel()
    idleJob = null
    if (idleMillis <= 0L) return
    val epoch = sessionEpoch.get()
    idleJob = idleScope.launch {
      delay(idleMillis)
      mutex.withLock {
        if (sessionEpoch.get() == epoch) {
          closeSessionLocked()
        }
      }
    }
  }

  private fun closeSessionLocked() {
    session?.closeQuietly()
    session = null
  }

  private suspend fun openSession(track: ReadAlongTrack): DecoderSession {
    val began = android.os.SystemClock.elapsedRealtime()
    var source = dataSource(track)
    var demuxer: AudioDemuxer? = null
    var codec: MediaCodec? = null
    var platformTracks = -1
    var diagnostics: OpenDiagnostics? = null
    try {
      val platformResult = openPlatformDemuxer(source)
      platformTracks = platformResult.second
      if (platformResult.first != null) {
        val (platformDemuxer, sanitized) = platformResult.first!!
        demuxer = platformDemuxer
        val mime = platformDemuxer.format.getString(MediaFormat.KEY_MIME) ?: error("This file has no decodable audio track.")
        diagnostics = OpenDiagnostics("platform", "MediaExtractor", mime, sanitized)
      } else {
        val waitAfterPlatform = (source as? BufferAwareMediaDataSource)?.waitingForBuffer == true
        // Platform MediaExtractor.release() may close the passed MediaDataSource; acquire a fresh handle for Media3.
        runCatching { source.close() }
        if (waitAfterPlatform) {
          throw WaitingForAudioBufferException()
        }
        source = dataSource(track)
        val (media3Demuxer, media3Diag) = Media3AudioDemuxer.open(source)
        demuxer = media3Demuxer
        diagnostics = media3Diag
      }

      val activeDemuxer = demuxer
      val format = activeDemuxer.format
      val mime = format.getString(MediaFormat.KEY_MIME) ?: error("This file has no decodable audio track.")
      val decoder = MediaCodec.createDecoderByType(mime)
      codec = decoder
      decoder.configure(format, null, null, 0)
      decoder.start()
      val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
      val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
      val setupMs = android.os.SystemClock.elapsedRealtime() - began
      android.util.Log.d(
        "ReadAlongPerf",
        "decodeOpenMs=$setupMs demuxer=${diagnostics.demuxer} extractor=${diagnostics.extractorName} mime=$mime sanitizedCsd0=${diagnostics.sanitizedCsd0} platformTracks=$platformTracks rate=$rate channels=$channels",
      )
      return DecoderSession(track, activeDemuxer, decoder, source, rate, channels, AudioFormat.ENCODING_PCM_16BIT)
    } catch (error: Throwable) {
      val bufferWait = (source as? BufferAwareMediaDataSource)?.waitingForBuffer == true
      codec?.let {
        runCatching { it.stop() }
        runCatching { it.release() }
      }
      demuxer?.release()
      runCatching { source.close() }
      if (error is WaitingForAudioBufferException) throw error
      if (bufferWait) throw WaitingForAudioBufferException(cause = error)
      throw error
    }
  }

  private fun openPlatformDemuxer(source: MediaDataSource): Pair<Pair<PlatformAudioDemuxer, Boolean>?, Int> {
    val extractor = MediaExtractor()
    var trackCount = -1
    try {
      extractor.setDataSource(source)
      trackCount = extractor.trackCount
      val audioIndex = (0 until trackCount).firstOrNull {
        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
      }
      if (audioIndex == null) {
        runCatching { extractor.release() }
        return null to trackCount
      }
      val format = extractor.getTrackFormat(audioIndex)
      val mime = format.getString(MediaFormat.KEY_MIME)
      var sanitizedCsd0 = false
      if (format.containsKey("csd-0")) {
        format.getByteBuffer("csd-0")?.let { buf ->
          val dup = buf.duplicate()
          val bytes = ByteArray(dup.remaining())
          dup.get(bytes)
          val clean = sanitizeAacCsd0(mime, bytes)
          if (!clean.contentEquals(bytes)) {
            format.setByteBuffer("csd-0", ByteBuffer.wrap(clean))
            sanitizedCsd0 = true
          }
        }
      }
      extractor.selectTrack(audioIndex)
      return (PlatformAudioDemuxer(extractor, format) to sanitizedCsd0) to trackCount
    } catch (waiting: WaitingForAudioBufferException) {
      runCatching { extractor.release() }
      throw waiting
    } catch (_: Throwable) {
      runCatching { extractor.release() }
      if ((source as? BufferAwareMediaDataSource)?.waitingForBuffer == true) {
        throw WaitingForAudioBufferException()
      }
      return null to trackCount
    }
  }

  private suspend fun decodeWithSession(
    active: DecoderSession,
    startMs: Long,
    durationMs: Long,
    reused: Boolean,
  ): FloatArray {
    val began = android.os.SystemClock.elapsedRealtime()
    val reqStartSample = startMs * 16L
    val targetSamples = (durationMs * 16L).toInt()
    val slice = if (reused) sliceCachedPrefix(active, reqStartSample) else null

    if (slice != null && (slice.size >= targetSamples || active.outputEnded)) {
      val result = if (slice.size > targetSamples) slice.copyOf(targetSamples) else slice
      check(result.size >= 1600) { "Not enough audio is available for speech matching yet." }
      android.util.Log.d(
        "ReadAlongPerf",
        "decodeSetupMs=${android.os.SystemClock.elapsedRealtime() - began} decodeReused=true decodeSequential=true cacheHit=true codecLoopMs=0 samples=${result.size}",
      )
      return result
    }

    val sequentialContinue = slice != null && !active.outputEnded
    val demuxer = active.demuxer
    val decoder = active.codec
    val prefixCount = slice?.size ?: 0
    val neededFromCodec = (targetSamples - prefixCount).coerceAtLeast(0)
    val startNextUs: Double

    if (sequentialContinue) {
      startNextUs = active.nextUs
    } else {
      active.resetCursor()
      if (reused) decoder.flush()
      demuxer.seekTo(startMs * 1000)
      if ((active.source as? BufferAwareMediaDataSource)?.waitingForBuffer == true) {
        throw WaitingForAudioBufferException()
      }
      startNextUs = startMs * 1000.0
    }

    val seekReady = android.os.SystemClock.elapsedRealtime()
    // Allow 500 ms headroom so the final codec packet completes cleanly and feeds the trailing overlap cache.
    val resampler = Pcm16kResampler(maxSamples = neededFromCodec + TAIL_HEADROOM_SAMPLES, initialNextUs = startNextUs)
    var feedStopUs = (startMs + durationMs) * 1000L + 60_000L
    var inputEnded = false
    var inputPaused = false
    var stallTicks = 0
    val info = MediaCodec.BufferInfo()
    var readNs = 0L
    var resampleNs = 0L
    var outputBuffers = 0
    val deadline = android.os.SystemClock.elapsedRealtime() + 45_000
    while (!active.outputEnded && resampler.size < neededFromCodec) {
      currentCoroutineContext().ensureActive()
      check(android.os.SystemClock.elapsedRealtime() < deadline) { "Audio decoding timed out. Try again after more audio has downloaded." }
      var queued = false
      if (!inputEnded && !inputPaused) {
        // Check demuxer.sampleTimeUs before dequeueInputBuffer so we never hold an unqueued buffer across sequential windows.
        for (slot in 0 until 8) {
          val peekUs = demuxer.sampleTimeUs
          if (peekUs >= feedStopUs) {
            inputPaused = true
            break
          }
          val index = decoder.dequeueInputBuffer(0)
          if (index < 0) break
          val input = decoder.getInputBuffer(index)!!
          val reading = System.nanoTime()
          val size = demuxer.readSampleData(input)
          readNs += System.nanoTime() - reading
          val timeUs = demuxer.sampleTimeUs
          val flags = demuxer.sampleFlags()
          if (size < 0) {
            if ((active.source as? BufferAwareMediaDataSource)?.waitingForBuffer == true) {
              throw WaitingForAudioBufferException()
            }
            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputEnded = true
            break
          } else {
            decoder.queueInputBuffer(index, 0, size, timeUs, flags)
            demuxer.advance()
          }
          queued = true
        }
      }
      var waitUs = if (queued) 0L else 1000L
      var drainedAny = false
      while (!active.outputEnded && resampler.size < neededFromCodec) {
        when (val index = decoder.dequeueOutputBuffer(info, waitUs)) {
          MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
            val output = decoder.outputFormat
            active.rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            active.channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            active.encoding = if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) output.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            check(active.encoding == AudioFormat.ENCODING_PCM_16BIT || active.encoding == AudioFormat.ENCODING_PCM_FLOAT) { "Unsupported decoder PCM format." }
          }
          else -> if (index >= 0) {
            val output = decoder.getOutputBuffer(index)!!
            val sampling = System.nanoTime()
            resampler.append(output, info.offset, info.size, info.presentationTimeUs, active.rate, active.channels, active.encoding == AudioFormat.ENCODING_PCM_FLOAT)
            resampleNs += System.nanoTime() - sampling
            outputBuffers++
            drainedAny = true
            active.outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            decoder.releaseOutputBuffer(index, false)
          } else break
        }
        waitUs = 0
      }
      if (!drainedAny && inputPaused && !inputEnded) {
        stallTicks++
        if (stallTicks >= 5) {
          feedStopUs += 100_000L
          inputPaused = false
          stallTicks = 0
        }
      } else if (drainedAny) {
        stallTicks = 0
      }
    }

    if ((active.source as? BufferAwareMediaDataSource)?.waitingForBuffer == true) {
      throw WaitingForAudioBufferException()
    }
    val decodedCount = resampler.size
    val returnedFromCodec = minOf(decodedCount, neededFromCodec)
    val totalReturned = prefixCount + returnedFromCodec
    check(totalReturned >= 1600) { "Not enough audio is available for speech matching yet." }

    val result = if (prefixCount == 0) {
      resampler.samples.copyOf(returnedFromCodec)
    } else {
      FloatArray(totalReturned).also { combined ->
        slice!!.copyInto(combined, destinationOffset = 0)
        if (returnedFromCodec > 0) {
          resampler.samples.copyInto(combined, destinationOffset = prefixCount, startIndex = 0, endIndex = returnedFromCodec)
        }
      }
    }

    updateTrailingCache(
      active = active,
      reqStartSample = reqStartSample,
      prefix = slice,
      decoded = resampler.samples,
      decodedSize = decodedCount,
      nextUs = resampler.nextUs,
    )

    android.util.Log.d(
      "ReadAlongPerf",
      "decodeSetupMs=${seekReady - began} decodeReused=$reused decodeSequential=$sequentialContinue prefixSamples=$prefixCount codecLoopMs=${android.os.SystemClock.elapsedRealtime() - seekReady} readMs=${readNs / 1_000_000} resampleMs=${resampleNs / 1_000_000} buffers=$outputBuffers rate=${active.rate} channels=${active.channels} samples=${result.size}",
    )
    return result
  }

  private fun sliceCachedPrefix(active: DecoderSession, reqStartSample: Long): FloatArray? {
    if (active.cacheStartSample < 0L || reqStartSample < active.cacheStartSample || reqStartSample > active.cacheEndSample) {
      return null
    }
    val offset = (reqStartSample - active.cacheStartSample).toInt()
    if (offset >= active.cacheSamples.size) return FloatArray(0)
    return active.cacheSamples.copyOfRange(offset, active.cacheSamples.size)
  }

  private fun updateTrailingCache(
    active: DecoderSession,
    reqStartSample: Long,
    prefix: FloatArray?,
    decoded: FloatArray,
    decodedSize: Int,
    nextUs: Double,
  ) {
    val combinedSize = (prefix?.size ?: 0) + decodedSize
    val tailKeep = minOf(combinedSize, MAX_TAIL_CACHE_SAMPLES)
    if (tailKeep <= 0) {
      active.resetCursor()
      return
    }
    val tail = stitchTrailingSamples(prefix, decoded, decodedSize, MAX_TAIL_CACHE_SAMPLES)
    val endSample = reqStartSample + combinedSize
    active.cacheStartSample = endSample - tail.size
    active.cacheEndSample = endSample
    active.cacheSamples = tail
    active.nextUs = nextUs
  }

  companion object {
    private const val MAX_TAIL_CACHE_SAMPLES = 8 * 16_000
    private const val TAIL_HEADROOM_SAMPLES = 8_000
    private val GA_SPECIFIC_CONFIG_OBJECT_TYPES = setOf(1, 2, 3, 4, 6, 7, 17, 19, 20, 21, 22, 23)

    /**
     * Repairs malformed 2-byte AAC `AudioSpecificConfig` descriptors (such as `0x12 0x12` found in
     * some `.m4b` audiobooks) where `dependsOnCoreCoder == 1` promises a 14-bit `coreCoderDelay`
     * that is absent from the 2-byte config, causing Android's platform `MediaExtractor` and strict
     * AAC decoders to reject otherwise valid AAC-LC audio.
     */
    internal fun sanitizeAacCsd0(mimeType: String?, csd0: ByteArray): ByteArray {
      if (!mimeType.equals("audio/mp4a-latm", ignoreCase = true) || csd0.size != 2) return csd0
      val b0 = csd0[0].toInt() and 0xFF
      val b1 = csd0[1].toInt() and 0xFF
      val audioObjectType = (b0 ushr 3) and 0x1F
      val samplingFreqIndex = ((b0 and 0x07) shl 1) or ((b1 ushr 7) and 0x01)
      val channelConfig = (b1 ushr 3) and 0x0F
      val dependsOnCoreCoder = (b1 ushr 1) and 0x01
      if (
        audioObjectType in GA_SPECIFIC_CONFIG_OBJECT_TYPES &&
        samplingFreqIndex != 0x0F &&
        channelConfig != 0 &&
        dependsOnCoreCoder == 1
      ) {
        return byteArrayOf(b0.toByte(), (b1 and 0xFD).toByte())
      }
      return csd0
    }

    internal fun stitchTrailingSamples(
      prefix: FloatArray?,
      decoded: FloatArray,
      decodedSize: Int,
      maxTailSamples: Int = MAX_TAIL_CACHE_SAMPLES,
    ): FloatArray {
      val prefixLen = prefix?.size ?: 0
      val total = prefixLen + decodedSize
      val keep = minOf(total, maxTailSamples)
      if (keep <= 0) return FloatArray(0)
      val out = FloatArray(keep)
      val drop = total - keep
      var dest = 0
      if (prefix != null && drop < prefixLen) {
        val fromPrefix = prefixLen - drop
        prefix.copyInto(out, destinationOffset = 0, startIndex = drop, endIndex = prefixLen)
        dest = fromPrefix
      }
      val decodedStart = (drop - prefixLen).coerceAtLeast(0)
      if (decodedStart < decodedSize) {
        decoded.copyInto(out, destinationOffset = dest, startIndex = decodedStart, endIndex = decodedSize)
      }
      return out
    }
  }
}
