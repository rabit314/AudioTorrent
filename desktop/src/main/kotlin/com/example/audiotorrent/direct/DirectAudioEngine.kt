package com.example.audiotorrent.direct

import android.util.Log
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.SavedDirectTrack
import com.example.audiotorrent.data.SavedTorrent
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.audiobookbay.AudioBookDetail
import com.example.audiotorrent.data.catalog.HdAudiobooksClient
import com.example.audiotorrent.desktop.DesktopPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class DirectAudioEngine(
  private val database: TorrentDatabase,
  private val catalogMetadata: BookCatalogMetadata,
  private val httpClient: OkHttpClient = defaultStreamClient(),
) {
  private val saveDir = DesktopPaths.directAudioDir
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val stateMutex = Mutex()
  private val refreshMutex = Mutex()
  private val headSemaphore = Semaphore(3)
  private val downloadSemaphore = Semaphore(2)

  private val downloadJobs = ConcurrentHashMap<Pair<String, Int>, Job>()
  private val liveRates = ConcurrentHashMap<Pair<String, Int>, Long>()
  private val errors = ConcurrentHashMap<String, String>()

  private val _books = MutableStateFlow<List<TorrentUi>>(emptyList())
  val books: StateFlow<List<TorrentUi>> = _books.asStateFlow()

  init {
    saveDir.mkdirs()
    scope.launch {
      refresh()
      resumeWantedDownloads()
    }
  }

  suspend fun addBook(detail: AudioBookDetail): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
      val bookId = detail.infoHash.takeIf { it.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) }
        ?: error("Invalid direct-HTTP audiobook identifier.")
      require(detail.directTracks.isNotEmpty()) { "This audiobook has no playable audio chapters." }

      stateMutex.withLock {
        val existingTracks = database.getDirectTracks(bookId).associateBy { it.trackIndex }
        val savedTracks = detail.directTracks.map { track ->
          val prev = existingTracks[track.index]
          val local = trackFile(bookId, track.index)
          val part = partFile(bookId, track.index)
          val resolvedSize = when {
            track.sizeBytes > 0L -> track.sizeBytes
            prev != null && prev.sizeBytes > 0L -> prev.sizeBytes
            local.isFile -> local.length()
            else -> 0L
          }
          val resolvedDownloaded = when {
            local.isFile -> local.length()
            part.isFile -> part.length()
            else -> prev?.downloadedBytes ?: 0L
          }
          SavedDirectTrack(bookId, track.index, track.title, track.url, resolvedSize, resolvedDownloaded, prev?.wanted ?: false)
        }
        database.saveTorrent(
          SavedTorrent(bookId, detail.title, System.currentTimeMillis(), null, null, detail.coverUrl)
        )
        database.saveDirectTracks(bookId, savedTracks)
        detail.catalogBook?.let { catalogMetadata.saveBook(bookId, it) } ?: catalogMetadata.save(bookId, detail.title)
        errors.remove(bookId)
      }
      refresh()
      probeMissingSizes(bookId)
      bookId
    }
  }

  /** Surfaces newly imported direct-HTTP books without starting any background downloads. */
  suspend fun reloadImportedBooks(newBookIds: Set<String>) = withContext(Dispatchers.IO) {
    refresh()
    newBookIds.forEach { bookId ->
      runCatching { probeMissingSizes(bookId) }
    }
  }

  fun playbackSource(bookId: String, trackIndex: Int): String {
    val local = trackFile(bookId, trackIndex)
    if (local.isFile && local.length() > 0L) return local.absolutePath
    val track = database.getDirectTracks(bookId).firstOrNull { it.trackIndex == trackIndex }
      ?: error("Direct audio track not found.")
    return track.url
  }

  fun playbackHeaders(source: String): Map<String, String> =
    if (source.startsWith("http://") || source.startsWith("https://")) {
      mapOf("User-Agent" to USER_AGENT, "Referer" to HdAudiobooksClient.BASE_URL + "/")
    } else emptyMap()

  fun setFileWanted(bookId: String, trackIndex: Int, wanted: Boolean) {
    database.saveDirectTrackWanted(bookId, trackIndex, wanted)
    val key = bookId to trackIndex
    if (wanted) {
      startTrackDownload(bookId, trackIndex)
    } else {
      downloadJobs.remove(key)?.cancel()
      liveRates.remove(key)
    }
    scope.launch { refresh() }
  }

  fun setAllFilesWanted(bookId: String, wanted: Boolean) {
    database.getDirectTracks(bookId).forEach { setFileWanted(bookId, it.trackIndex, wanted) }
  }

  fun notifyPlaybackStateChanged() {
    scope.launch { refresh() }
  }

  suspend fun deleteLocalFiles(bookId: String, trackIndices: Set<Int>) = withContext(Dispatchers.IO) {
    trackIndices.forEach { idx ->
      downloadJobs.remove(bookId to idx)?.cancelAndJoin()
      liveRates.remove(bookId to idx)
      database.saveDirectTrackWanted(bookId, idx, false)
      runCatching { trackFile(bookId, idx).delete() }
      runCatching { partFile(bookId, idx).delete() }
      database.updateDirectTrackProgress(bookId, idx, 0L, 0L)
    }
    refresh()
  }

  suspend fun deleteBook(bookId: String, deleteFiles: Boolean) = withContext(Dispatchers.IO) {
    database.getDirectTracks(bookId).forEach { track ->
      downloadJobs.remove(bookId to track.trackIndex)?.cancelAndJoin()
      liveRates.remove(bookId to track.trackIndex)
    }
    if (deleteFiles) {
      runCatching { bookDir(bookId).deleteRecursively() }
    }
    errors.remove(bookId)
    database.deleteTorrent(bookId)
    catalogMetadata.remove(bookId)
    refresh()
  }

  private fun resumeWantedDownloads() {
    database.getAllTorrents()
      .filter { it.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) }
      .forEach { saved ->
        database.getDirectTracks(saved.infoHash).filter { it.wanted }.forEach { track ->
          if (!trackFile(saved.infoHash, track.trackIndex).isFile) {
            startTrackDownload(saved.infoHash, track.trackIndex)
          }
        }
      }
  }

  private fun probeMissingSizes(bookId: String) {
    scope.launch {
      database.getDirectTracks(bookId).filter { it.sizeBytes <= 0L }.forEach { track ->
        headSemaphore.withPermit {
          runCatching {
            val req = Request.Builder().url(track.url).head().header("User-Agent", USER_AGENT).build()
            httpClient.newCall(req).execute().use { resp ->
              val len = resp.header("Content-Length")?.toLongOrNull() ?: 0L
              if (len > 0L) database.updateDirectTrackSize(bookId, track.trackIndex, len)
            }
          }
        }
      }
      refresh()
    }
  }

  private fun startTrackDownload(bookId: String, trackIndex: Int) {
    val key = bookId to trackIndex
    if (downloadJobs[key]?.isActive == true) return
    val job = scope.launch {
      val selfJob = currentCoroutineContext().job
      try {
        downloadSemaphore.withPermit {
          val track = database.getDirectTracks(bookId).firstOrNull { it.trackIndex == trackIndex } ?: return@withPermit
          val target = trackFile(bookId, trackIndex)
          if (target.isFile && (track.sizeBytes <= 0L || target.length() >= track.sizeBytes)) return@withPermit
          val part = partFile(bookId, trackIndex)
          target.parentFile?.mkdirs()
          var existingBytes = if (part.isFile) part.length() else 0L
          var attempt = 0
          while (attempt < 2) {
            attempt++
            currentCoroutineContext().ensureActive()
            val req = Request.Builder()
              .url(track.url)
              .header("User-Agent", USER_AGENT)
              .header("Referer", HdAudiobooksClient.BASE_URL + "/")
              .apply { if (existingBytes > 0L) header("Range", "bytes=$existingBytes-") }
              .build()
            val call = httpClient.newCall(req)
            val cancelHandle = selfJob.invokeOnCompletion { if (it is CancellationException) call.cancel() }
            try {
              call.execute().use { resp ->
                if (resp.code == 416 && existingBytes > 0L && attempt == 1) {
                  runCatching { part.delete() }
                  existingBytes = 0L
                  return@use
                }
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val append = resp.code == 206 && existingBytes > 0L
                if (!append) existingBytes = 0L
                val contentLen = resp.body?.contentLength()?.takeIf { it > 0L } ?: 0L
                val totalSize = if (append && contentLen > 0L) existingBytes + contentLen else contentLen.takeIf { it > 0L } ?: track.sizeBytes
                val body = resp.body ?: throw IOException("Empty response")
                var downloaded = existingBytes
                var windowStart = System.nanoTime()
                var windowBytes = 0L
                body.byteStream().use { input ->
                  FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                      currentCoroutineContext().ensureActive()
                      val read = input.read(buf)
                      if (read < 0) break
                      out.write(buf, 0, read)
                      downloaded += read
                      windowBytes += read
                      val elapsedNs = System.nanoTime() - windowStart
                      if (elapsedNs >= 500_000_000L) {
                        val rate = (windowBytes * 1_000_000_000L) / elapsedNs
                        liveRates[key] = rate
                        database.updateDirectTrackProgress(bookId, trackIndex, totalSize, downloaded)
                        refresh()
                        windowStart = System.nanoTime()
                        windowBytes = 0L
                      }
                    }
                  }
                }
                if (totalSize > 0L && part.length() < totalSize) {
                  throw IOException("Incomplete download (${part.length()} / $totalSize bytes).")
                }
                if (target.exists()) target.delete()
                check(part.renameTo(target)) { "Could not finalize downloaded track." }
                database.updateDirectTrackProgress(bookId, trackIndex, target.length(), target.length())
                errors.remove(bookId)
                return@withPermit
              }
            } finally {
              cancelHandle.dispose()
            }
          }
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        Log.w(TAG, "Direct download failed for $bookId/$trackIndex: ${t.message}")
        errors[bookId] = t.message ?: "Download failed."
      } finally {
        liveRates.remove(key)
        downloadJobs.remove(key, selfJob)
        refresh()
      }
    }
    downloadJobs[key] = job
  }

  suspend fun refresh() = refreshMutex.withLock {
    val savedDirect = database.getAllTorrents().filter { it.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) }
    val list = savedDirect.map { saved ->
      val tracks = database.getDirectTracks(saved.infoHash)
      val playbackStates = database.getAllPlaybackStates(saved.infoHash)
      val files = tracks.map { t ->
        val local = trackFile(saved.infoHash, t.trackIndex)
        val part = partFile(saved.infoHash, t.trackIndex)
        val downloaded = when {
          local.isFile -> local.length()
          part.isFile -> part.length()
          else -> t.downloadedBytes
        }
        val total = maxOf(t.sizeBytes, downloaded)
        val pb = playbackStates[t.trackIndex]
        AudioFile(
          index = t.trackIndex,
          path = t.title,
          name = t.title,
          size = total,
          downloadedBytes = downloaded,
          isAudio = true,
          isWanted = t.wanted,
          savedPositionMs = pb?.positionMs ?: 0L,
          chapterTitle = t.title,
          savedDurationMs = pb?.durationMs ?: 0L,
          isPlayed = pb?.completed == true,
        )
      }
      val totalSize = files.sumOf { it.size }
      val totalDone = files.sumOf { it.downloadedBytes }
      val rate = tracks.sumOf { liveRates[saved.infoHash to it.trackIndex] ?: 0L }
      val allDone = files.isNotEmpty() && files.all { it.isDownloaded }
      TorrentUi(
        infoHash = saved.infoHash,
        name = catalogMetadata.title(saved.infoHash) ?: saved.name,
        state = when {
          errors.containsKey(saved.infoHash) -> "Error"
          rate > 0L -> "Downloading"
          allDone -> "Downloaded"
          else -> "Direct Stream"
        },
        progress = if (totalSize > 0L) (totalDone.toFloat() / totalSize).coerceIn(0f, 1f) else 0f,
        downloadRate = rate,
        uploadRate = 0L,
        peers = 0,
        seeds = 0,
        totalBytes = totalSize,
        doneBytes = totalDone,
        hasMetadata = true,
        files = files,
        error = errors[saved.infoHash],
        coverUrl = saved.coverUrl,
        catalogTitle = catalogMetadata.title(saved.infoHash),
        catalogBook = catalogMetadata.book(saved.infoHash),
      )
    }
    _books.value = list
  }

  fun stop() {
    scope.cancel()
  }

  private fun bookDir(bookId: String): File = File(saveDir, bookId.removePrefix(TorrentUi.DIRECT_HTTP_PREFIX).replace(Regex("[^a-zA-Z0-9_-]"), "_"))
  private fun trackFile(bookId: String, index: Int): File = File(bookDir(bookId), "track_$index.mp3")
  private fun partFile(bookId: String, index: Int): File = File(bookDir(bookId), "track_$index.part")

  companion object {
    private const val TAG = "DirectAudioEngine"
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    fun defaultStreamClient(): OkHttpClient = OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(45, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }
}
