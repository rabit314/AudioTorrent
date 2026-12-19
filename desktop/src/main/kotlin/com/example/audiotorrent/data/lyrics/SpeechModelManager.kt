package com.example.audiotorrent.data.lyrics

import com.example.audiotorrent.desktop.DesktopPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Resolves Whisper GGML models from read-only bundled `app/resources/models/` first
 * (so deleting `data/` never removes bundled models), then writable `data/models/`.
 */
class SpeechModelManager {
  private val bundledDir: File get() = DesktopPaths.bundledModelsDir
  private val userDir: File get() = DesktopPaths.userModelsDir
  private val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()

  fun fileForTier(tier: SpeechModelTier): File {
    val bundled = File(bundledDir, tier.fileName)
    if (bundled.isFile && bundled.length() > 1_000_000L) return bundled
    return File(userDir, tier.fileName)
  }

  fun activeFile(preferred: SpeechModelTier = SpeechModelTier.ACCURATE): File {
    val target = fileForTier(preferred)
    if (target.isFile && target.length() > 1_000_000L) return target
    SpeechModelTier.entries.forEach { tier ->
      val candidate = fileForTier(tier)
      if (candidate.isFile && candidate.length() > 1_000_000L) return candidate
    }
    return target
  }

  fun isInstalled(preferred: SpeechModelTier = SpeechModelTier.ACCURATE): Boolean {
    val f = activeFile(preferred)
    return f.isFile && f.length() > 1_000_000L
  }

  fun isDownloaded(tier: SpeechModelTier): Boolean {
    val f = fileForTier(tier)
    return f.isFile && f.length() > 1_000_000L
  }

  fun activeModelTag(preferred: SpeechModelTier = SpeechModelTier.ACCURATE): String {
    val active = activeFile(preferred)
    return SpeechModelTier.entries.firstOrNull { it.fileName == active.name }?.modelTag ?: preferred.modelTag
  }

  suspend fun download(tier: SpeechModelTier, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
    val existing = fileForTier(tier)
    if (existing.isFile && existing.length() == tier.exactBytes) {
      progress(100)
      return@withContext
    }
    userDir.mkdirs()
    val target = File(userDir, tier.fileName)
    val partial = File(userDir, "${tier.fileName}.partial")
    try {
      client.newCall(Request.Builder().url(tier.url).build()).execute().use { response ->
        check(response.isSuccessful) { "Speech model download failed (${response.code}). Try again." }
        val body = response.body ?: error("Speech model download was empty.")
        val digest = MessageDigest.getInstance("SHA-256")
        val total = body.contentLength().takeIf { it > 0 } ?: tier.exactBytes
        val maxAllowed = tier.exactBytes + 5_000_000L
        var downloaded = 0L
        body.byteStream().use { input ->
          partial.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
              currentCoroutineContext().ensureActive()
              val count = input.read(buffer)
              if (count < 0) break
              downloaded += count
              check(downloaded <= maxAllowed) { "Unexpected speech model size." }
              digest.update(buffer, 0, count)
              output.write(buffer, 0, count)
              progress((downloaded * 100 / total).toInt().coerceIn(0, 99))
            }
          }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual == tier.sha256) { "Speech model checksum did not match. Retry the download." }
        if (target.exists()) target.delete()
        check(partial.renameTo(target)) { "Could not save the speech model." }
        progress(100)
      }
    } finally {
      partial.delete()
    }
  }
}
