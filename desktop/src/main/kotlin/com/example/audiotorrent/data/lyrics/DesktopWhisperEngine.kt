package com.example.audiotorrent.data.lyrics

import android.util.Log
import com.example.audiotorrent.desktop.DesktopPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * Desktop Whisper speech engine powered by bundled `whisper-server.exe` + CPU-variant GGML DLLs.
 * Keeps one warm server process per active model and shuts it down cleanly on model switch or exit.
 */
class DesktopWhisperEngine : AutoCloseable {
  private val mutex = Mutex()
  private val http = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(180, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    .build()

  @Volatile private var process: Process? = null
  @Volatile private var loadedModelKey: String? = null
  @Volatile private var serverPort: Int = 0
  @Volatile private var closed = false

  suspend fun transcribe(model: File, pcm: FloatArray, initialPrompt: String? = null, nThreads: Int = defaultThreads()): List<SpeechWord> =
    withContext(Dispatchers.IO) {
      if (pcm.isEmpty() || closed) return@withContext emptyList()
      val port = mutex.withLock {
        check(!closed) { "Speech engine closed." }
        ensureServer(model, nThreads)
      }
      val wav = encodeWav16kMono(pcm)
      val body = MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("file", "audio.wav", wav.toRequestBody("audio/wav".toMediaType()))
        .addFormDataPart("response_format", "verbose_json")
        .addFormDataPart("temperature", "0.0")
        .apply {
          initialPrompt?.trim()?.takeIf { it.isNotEmpty() }?.let { addFormDataPart("prompt", it.take(240)) }
        }
        .build()

      val request = Request.Builder().url("http://127.0.0.1:$port/inference").post(body).build()
      val started = System.nanoTime()
      val jsonText = http.newCall(request).execute().use { resp ->
        if (!resp.isSuccessful) error("whisper-server inference failed (HTTP ${resp.code})")
        resp.body?.string().orEmpty()
      }
      val elapsedMs = (System.nanoTime() - started) / 1_000_000L
      val words = parseVerboseJsonWords(jsonText)
      Log.d(TAG, "whisper-server model=${model.name} samples=${pcm.size} words=${words.size} elapsedMs=$elapsedMs")
      words
    }

  private fun ensureServer(model: File, nThreads: Int): Int {
    val exe = DesktopPaths.whisperServerExe ?: error("Bundled whisper-server.exe was not found in ${DesktopPaths.whisperDir}.")
    check(model.isFile) { "Speech model file missing: ${model.absolutePath}" }
    val threads = nThreads.coerceIn(2, Runtime.getRuntime().availableProcessors().coerceIn(2, 8))
    val key = "${model.canonicalPath}:${model.length()}:$threads"
    val running = process
    if (running != null && running.isAlive && loadedModelKey == key && serverPort > 0) {
      return serverPort
    }
    stopServerLocked()

    val port = ServerSocket(0).use { it.localPort }
    val cmd = listOf(
      exe.absolutePath,
      "--host", "127.0.0.1",
      "--port", port.toString(),
      "-m", model.absolutePath,
      "-t", threads.toString(),
      "-l", "en",
      "-ng",
      "-ml", "0",
      "-sow",
    )
    val pb = ProcessBuilder(cmd)
      .directory(DesktopPaths.whisperDir)
      .redirectErrorStream(true)
    val proc = pb.start()
    process = proc
    loadedModelKey = key
    serverPort = port

    // Drain stdout/stderr asynchronously to prevent pipe deadlocks.
    Thread({
      runCatching {
        proc.inputStream.bufferedReader().forEachLine { line ->
          if (line.contains("error", true) || line.contains("loaded", true) || line.contains("listening", true)) {
            Log.d(TAG, "[whisper-server] $line")
          }
        }
      }
    }, "WhisperServerLog").apply { isDaemon = true; start() }

    waitForReady(proc, port)
    Log.i(TAG, "Started whisper-server on port $port with ${model.name} ($threads threads)")
    return port
  }

  private fun waitForReady(proc: Process, port: Int) {
    val deadline = System.currentTimeMillis() + 30_000L
    val probe = OkHttpClient.Builder().connectTimeout(500, TimeUnit.MILLISECONDS).readTimeout(500, TimeUnit.MILLISECONDS).build()
    while (System.currentTimeMillis() < deadline) {
      if (!proc.isAlive) {
        error("whisper-server exited unexpectedly (code=${proc.exitValue()}).")
      }
      val ready = runCatching {
        probe.newCall(Request.Builder().url("http://127.0.0.1:$port/").get().build()).execute().use { it.code in 200..499 }
      }.getOrDefault(false)
      if (ready) return
      Thread.sleep(150)
    }
    stopServerLocked()
    error("Timed out waiting for whisper-server to load model.")
  }

  private fun stopServerLocked() {
    process?.let { proc ->
      runCatching { proc.destroy() }
      runCatching { if (!proc.waitFor(2, TimeUnit.SECONDS)) proc.destroyForcibly() }
    }
    process = null
    loadedModelKey = null
    serverPort = 0
  }

  override fun close() {
    closed = true
    runCatching {
      process?.let { proc ->
        proc.destroy()
        if (!proc.waitFor(2, TimeUnit.SECONDS)) proc.destroyForcibly()
      }
    }
    process = null
    loadedModelKey = null
    serverPort = 0
  }

  companion object {
    private const val TAG = "DesktopWhisper"

    fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)

    fun encodeWav16kMono(pcm: FloatArray): ByteArray {
      val sampleRate = 16_000
      val dataBytes = pcm.size * 2
      val out = ByteArrayOutputStream(44 + dataBytes)
      val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
      hdr.put("RIFF".toByteArray(Charsets.US_ASCII))
      hdr.putInt(36 + dataBytes)
      hdr.put("WAVE".toByteArray(Charsets.US_ASCII))
      hdr.put("fmt ".toByteArray(Charsets.US_ASCII))
      hdr.putInt(16) // PCM chunk size
      hdr.putShort(1) // PCM format
      hdr.putShort(1) // mono
      hdr.putInt(sampleRate)
      hdr.putInt(sampleRate * 2)
      hdr.putShort(2) // block align
      hdr.putShort(16) // bits per sample
      hdr.put("data".toByteArray(Charsets.US_ASCII))
      hdr.putInt(dataBytes)
      out.write(hdr.array())

      val samples = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
      for (s in pcm) {
        val clamped = (s.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        samples.putShort(clamped)
      }
      out.write(samples.array())
      return out.toByteArray()
    }

    internal fun parseVerboseJsonWords(jsonText: String): List<SpeechWord> {
      if (jsonText.isBlank()) return emptyList()
      val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
      val segments = root.optJSONArray("segments") ?: return emptyList()
      val result = ArrayList<SpeechWord>()
      for (i in 0 until segments.length()) {
        val seg = segments.optJSONObject(i) ?: continue
        val wordsArr = seg.optJSONArray("words")
        if (wordsArr != null && wordsArr.length() > 0) {
          for (j in 0 until wordsArr.length()) {
            val w = wordsArr.optJSONObject(j) ?: continue
            val text = w.optString("word").trim()
            if (text.isEmpty() || (text.startsWith("[") && text.endsWith("]"))) continue
            val startMs = (w.optDouble("start", 0.0) * 1000.0).toLong().coerceAtLeast(0L)
            val endMs = (w.optDouble("end", startMs / 1000.0 + 0.1) * 1000.0).toLong().coerceAtLeast(startMs + 20L)
            result += SpeechWord(text, startMs, endMs)
          }
          continue
        }
        val rawText = seg.optString("text").trim()
        if (rawText.isEmpty() || (rawText.startsWith("[") && rawText.endsWith("]"))) continue
        val segStartMs = (seg.optDouble("start", 0.0) * 1000.0).toLong().coerceAtLeast(0L)
        val segEndMs = (seg.optDouble("end", segStartMs / 1000.0 + 0.2) * 1000.0).toLong().coerceAtLeast(segStartMs + 50L)
        val tokens = rawText.split(Regex("\\s+")).filter { it.isNotBlank() && !(it.startsWith("[") && it.endsWith("]")) }
        if (tokens.isEmpty()) continue
        val span = (segEndMs - segStartMs).coerceAtLeast(tokens.size * 20L)
        val totalChars = tokens.sumOf { it.length.coerceAtLeast(1) }.toFloat()
        var cursor = segStartMs
        tokens.forEachIndexed { idx, tok ->
          val next = if (idx == tokens.lastIndex) segEndMs else {
            val frac = tok.length.coerceAtLeast(1) / totalChars
            (cursor + (span * frac).toLong()).coerceIn(cursor + 20L, segEndMs)
          }
          result += SpeechWord(tok, cursor, next.coerceAtLeast(cursor + 20L))
          cursor = next
        }
      }
      return result
    }
  }
}

/** Uses bundled `ffmpeg.exe` to decode any local/HTTP audio window straight into 16 kHz mono float PCM. */
object FfmpegAudioDecoder {
  fun decodeWindow(sourceUrlOrPath: String, startMs: Long, durationMs: Long): FloatArray {
    val ffmpeg = DesktopPaths.ffmpegExe ?: error("Bundled ffmpeg.exe not found in ${DesktopPaths.binDir}.")
    val startSec = (startMs.coerceAtLeast(0L)) / 1000.0
    val durSec = (durationMs.coerceIn(500L, 45_000L)) / 1000.0
    val cmd = listOf(
      ffmpeg.absolutePath,
      "-hide_banner", "-loglevel", "error",
      "-ss", String.format(java.util.Locale.US, "%.3f", startSec),
      "-t", String.format(java.util.Locale.US, "%.3f", durSec),
      "-i", sourceUrlOrPath,
      "-vn", "-ac", "1", "-ar", "16000", "-f", "f32le", "pipe:1",
    )
    val proc = ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.PIPE).start()
    val pcmBytes = proc.inputStream.use { it.readBytes() }
    val err = proc.errorStream.bufferedReader().readText()
    val exit = proc.waitFor()
    if (exit != 0 || pcmBytes.size < 4) {
      throw IllegalStateException("Audio decode failed (exit=$exit): ${err.take(200)}")
    }
    val sampleCount = pcmBytes.size / 4
    val floats = FloatArray(sampleCount)
    ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(floats)
    return floats
  }
}
