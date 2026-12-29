package com.example.audiotorrent.direct

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import android.util.Log
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.SavedDirectTrack
import com.example.audiotorrent.data.SavedTorrent
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.audiobookbay.AudioBookDetail
import com.example.audiotorrent.data.catalog.HdAudiobooksClient
import com.example.audiotorrent.playback.PreparedPlayback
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
import kotlinx.coroutines.isActive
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
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Manages non-torrent direct-HTTP audiobooks (e.g., HDAudiobooks).
 *
 * Persists books in [TorrentDatabase] with a `http:` key prefix so Library, History, Bookmarks,
 * Queue, and Read-Along work uniformly alongside BitTorrent books.
 */
class DirectAudioEngine(
  context: Context,
  private val database: TorrentDatabase = TorrentDatabase(context),
  private val httpClient: OkHttpClient = defaultStreamClient(),
) {
  private val appContext = context.applicationContext
  private val catalogMetadata = BookCatalogMetadata(appContext)
  private val saveDir = File(appContext.filesDir, "direct_audio")
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val stateMutex = Mutex()
  private val refreshLock = Any()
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
          SavedDirectTrack(
            bookId = bookId,
            trackIndex = track.index,
            title = track.title,
            url = track.url,
            sizeBytes = resolvedSize,
            downloadedBytes = resolvedDownloaded,
            wanted = prev?.wanted ?: false,
          )
        }
        database.saveTorrent(
          SavedTorrent(
            infoHash = bookId,
            name = detail.title,
            addedAt = System.currentTimeMillis(),
            magnetUri = null,
            torrentBytes = null,
            coverUrl = detail.coverUrl,
          )
        )
        database.saveDirectTracks(bookId, savedTracks)
        detail.catalogBook?.let { catalogMetadata.saveBook(bookId, it) }
          ?: catalogMetadata.save(bookId, detail.title)
        errors.remove(bookId)
      }

      refresh()
      probeMissingSizesAsync(bookId)
      bookId
    }
  }

  /**
   * Surfaces newly imported direct-HTTP books without starting any background downloads
   * or disrupting existing active downloads.
   */
  suspend fun reloadImportedBooks(newBookIds: Set<String>) = withContext(Dispatchers.IO) {
    refresh()
    newBookIds.forEach { bookId ->
      probeMissingSizesAsync(bookId)
    }
  }

  fun preparePlayback(bookId: String, trackIndex: Int): PreparedPlayback {
    val track = database.getDirectTracks(bookId).firstOrNull { it.trackIndex == trackIndex }
      ?: error("Audio chapter #$trackIndex was not found.")
    val local = trackFile(bookId, trackIndex)
    val url = if (local.isFile && local.length() > 0L && (track.sizeBytes <= 0L || local.length() >= track.sizeBytes)) {
      Uri.fromFile(local).toString()
    } else {
      track.url
    }
    return PreparedPlayback(url = url)
  }

  fun analysisDataSource(bookId: String, trackIndex: Int): MediaDataSource {
    val track = database.getDirectTracks(bookId).firstOrNull { it.trackIndex == trackIndex }
      ?: error("Audio chapter #$trackIndex was not found.")
    val local = trackFile(bookId, trackIndex)
    if (local.isFile && local.length() > 0L && (track.sizeBytes <= 0L || local.length() >= track.sizeBytes)) {
      val fileSize = local.length()
      return object : MediaDataSource() {
        private val input = RandomAccessFile(local, "r")
        private var closed = false

        @Synchronized
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
          if (closed) throw IOException("Audio analysis was cancelled.")
          if (position >= fileSize) return -1
          if (size == 0) return 0
          val count = minOf(size.toLong(), fileSize - position, 64 * 1024L).toInt()
          input.seek(position)
          input.readFully(buffer, offset, count)
          return count
        }

        override fun getSize(): Long = fileSize

        @Synchronized
        override fun close() {
          if (!closed) {
            closed = true
            input.close()
          }
        }
      }
    }
    return HttpRangeMediaDataSource(
      url = track.url,
      knownSize = track.sizeBytes,
      client = httpClient,
      referer = "${HdAudiobooksClient.BASE_URL}/",
    )
  }

  fun setFileDownloadWanted(bookId: String, trackIndex: Int, wanted: Boolean) {
    scope.launch {
      if (wanted && !hasSufficientDiskSpace()) {
        errors[bookId] = "Not enough free storage to download offline audio."
        refresh()
        return@launch
      }
      errors.remove(bookId)
      database.saveDirectTrackWanted(bookId, trackIndex, wanted)
      val key = bookId to trackIndex
      if (wanted) {
        startDownloadIfNeeded(bookId, trackIndex)
      } else {
        downloadJobs.remove(key)?.cancel()
        liveRates.remove(key)
      }
      refresh()
    }
  }

  fun setBookDownloadWanted(bookId: String, wanted: Boolean) {
    scope.launch {
      if (wanted && !hasSufficientDiskSpace()) {
        errors[bookId] = "Not enough free storage to download offline audio."
        refresh()
        return@launch
      }
      errors.remove(bookId)
      val tracks = database.getDirectTracks(bookId)
      for (track in tracks) {
        database.saveDirectTrackWanted(bookId, track.trackIndex, wanted)
        val key = bookId to track.trackIndex
        if (wanted) {
          startDownloadIfNeeded(bookId, track.trackIndex)
        } else {
          downloadJobs.remove(key)?.cancel()
          liveRates.remove(key)
        }
      }
      refresh()
    }
  }

  suspend fun deleteLocalFiles(bookId: String, trackIndices: Set<Int>): Result<Long> = withContext(Dispatchers.IO) {
    runCatching {
      require(trackIndices.isNotEmpty()) { "Select at least one file to delete." }
      var freedBytes = 0L
      stateMutex.withLock {
        val tracksByIndex = database.getDirectTracks(bookId).associateBy { it.trackIndex }
        for (trackIndex in trackIndices) {
          val key = bookId to trackIndex
          downloadJobs.remove(key)?.cancelAndJoin()
          liveRates.remove(key)
          database.saveDirectTrackWanted(bookId, trackIndex, false)
          val local = trackFile(bookId, trackIndex)
          if (local.exists()) {
            val len = local.length().coerceAtLeast(0L)
            if (local.delete()) freedBytes += len
          }
          val part = partFile(bookId, trackIndex)
          if (part.exists()) {
            val len = part.length().coerceAtLeast(0L)
            if (part.delete()) freedBytes += len
          }
          val existingSize = tracksByIndex[trackIndex]?.sizeBytes ?: 0L
          database.updateDirectTrackProgress(bookId, trackIndex, existingSize, 0L)
        }
        val dir = bookDir(bookId)
        if (dir.isDirectory && dir.listFiles()?.isEmpty() == true) {
          runCatching { dir.delete() }
        }
        errors.remove(bookId)
      }
      refresh()
      freedBytes
    }
  }

  suspend fun removeBook(bookId: String, deleteFiles: Boolean) = withContext(Dispatchers.IO) {
    stateMutex.withLock {
      val keys = downloadJobs.keys.filter { it.first == bookId }
      for (key in keys) {
        downloadJobs.remove(key)?.cancelAndJoin()
        liveRates.remove(key)
      }
      database.deleteTorrent(bookId)
      catalogMetadata.remove(bookId)
      errors.remove(bookId)
      if (deleteFiles) {
        runCatching { bookDir(bookId).deleteRecursively() }
      }
    }
    refresh()
  }

  fun find(bookId: String): TorrentUi? = _books.value.firstOrNull { it.infoHash == bookId }

  fun shutdown() {
    scope.cancel()
  }

  private fun hasSufficientDiskSpace(requiredBytes: Long = 50L * 1024 * 1024): Boolean =
    saveDir.freeSpace > requiredBytes + MIN_FREE_DISK_BUFFER_BYTES

  private fun resumeWantedDownloads() {
    val all = database.getAllTorrents().filter { it.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) }
    for (book in all) {
      val tracks = database.getDirectTracks(book.infoHash)
      for (track in tracks) {
        if (track.wanted) {
          val local = trackFile(book.infoHash, track.trackIndex)
          val alreadyComplete = local.isFile && local.length() > 0L && (track.sizeBytes <= 0L || local.length() >= track.sizeBytes)
          if (!alreadyComplete) startDownloadIfNeeded(book.infoHash, track.trackIndex)
        }
      }
    }
  }

  private fun probeMissingSizesAsync(bookId: String) {
    val tracks = database.getDirectTracks(bookId).filter { it.sizeBytes <= 0L }
    if (tracks.isEmpty()) return
    for (track in tracks) {
      scope.launch {
        headSemaphore.withPermit {
          val size = probeContentLength(track.url) ?: return@withPermit
          database.updateDirectTrackSize(bookId, track.trackIndex, size)
          refresh()
        }
      }
    }
  }

  private fun probeContentLength(url: String): Long? = runCatching {
    val req = Request.Builder()
      .url(url)
      .head()
      .header("User-Agent", HdAudiobooksClient.USER_AGENT)
      .header("Referer", "${HdAudiobooksClient.BASE_URL}/")
      .build()
    httpClient.newCall(req).execute().use { res ->
      if (!res.isSuccessful) return@runCatching null
      res.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
    }
  }.getOrNull()

  private fun startDownloadIfNeeded(bookId: String, trackIndex: Int) {
    val key = bookId to trackIndex
    if (downloadJobs[key]?.isActive == true) return
    lateinit var job: Job
    job = scope.launch {
      try {
        downloadSemaphore.withPermit {
          downloadTrack(bookId, trackIndex)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Direct download failed for $bookId/$trackIndex: ${e.message}")
        if (currentCoroutineContext().isActive) {
          errors[bookId] = e.message ?: "Download failed."
          database.saveDirectTrackWanted(bookId, trackIndex, false)
        }
      } finally {
        liveRates.remove(key)
        downloadJobs.remove(key, job)
        refresh()
      }
    }
    downloadJobs[key] = job
  }

  private suspend fun downloadTrack(bookId: String, trackIndex: Int, retriedAfter416: Boolean = false) {
    currentCoroutineContext().ensureActive()
    val track = database.getDirectTracks(bookId).firstOrNull { it.trackIndex == trackIndex } ?: return
    val finalFile = trackFile(bookId, trackIndex)
    if (finalFile.isFile && finalFile.length() > 0L && (track.sizeBytes <= 0L || finalFile.length() >= track.sizeBytes)) {
      database.updateDirectTrackProgress(bookId, trackIndex, finalFile.length(), finalFile.length())
      return
    }
    val dir = bookDir(bookId)
    dir.mkdirs()
    val part = partFile(bookId, trackIndex)
    var resumeFrom = if (part.isFile) part.length() else 0L

    val reqBuilder = Request.Builder()
      .url(track.url)
      .header("User-Agent", HdAudiobooksClient.USER_AGENT)
      .header("Referer", "${HdAudiobooksClient.BASE_URL}/")
    if (resumeFrom > 0L) {
      reqBuilder.header("Range", "bytes=$resumeFrom-")
    }

    val call = httpClient.newCall(reqBuilder.build())
    val cancelHook = currentCoroutineContext().job.invokeOnCompletion { cause ->
      if (cause is CancellationException) call.cancel()
    }
    var shouldRetryFromZero = false
    try {
      call.execute().use { res ->
        if (res.code == 416) {
          // Existing partial file matches or exceeds remote length; restart cleanly from byte 0 once.
          part.delete()
          if (!retriedAfter416) {
            shouldRetryFromZero = true
            return@use
          }
          throw IOException("Range mismatch; please retry download.")
        }
        if (!res.isSuccessful) throw IOException("Audio download returned HTTP ${res.code}.")
        val body = res.body ?: throw IOException("Audio download returned empty body.")
        val appending = res.code == 206 && resumeFrom > 0L
        if (!appending) {
          resumeFrom = 0L
        }
        val contentLength = body.contentLength()
        val totalSize = when {
          appending -> HttpRangeMediaDataSource.parseTotalFromContentRange(res.header("Content-Range"))
            ?: if (contentLength > 0L) resumeFrom + contentLength else track.sizeBytes
          contentLength > 0L -> contentLength
          else -> track.sizeBytes
        }

        var downloaded = resumeFrom
        var lastReportMs = android.os.SystemClock.elapsedRealtime()
        var lastBytes = downloaded
        val buffer = ByteArray(32 * 1024)
        FileOutputStream(part, appending).use { out ->
          body.byteStream().use { input ->
            while (true) {
              currentCoroutineContext().ensureActive()
              val n = input.read(buffer)
              if (n < 0) break
              out.write(buffer, 0, n)
              downloaded += n
              val now = android.os.SystemClock.elapsedRealtime()
              val deltaMs = now - lastReportMs
              if (deltaMs >= 400L) {
                val rate = ((downloaded - lastBytes) * 1000L) / deltaMs.coerceAtLeast(1L)
                liveRates[bookId to trackIndex] = rate
                database.updateDirectTrackProgress(bookId, trackIndex, totalSize, downloaded)
                refresh()
                lastReportMs = now
                lastBytes = downloaded
              }
            }
          }
        }

        currentCoroutineContext().ensureActive()
        if (totalSize > 0L && downloaded < totalSize) {
          database.updateDirectTrackProgress(bookId, trackIndex, totalSize, downloaded)
          throw IOException("Download interrupted before completion ($downloaded / $totalSize bytes).")
        }
        val finalSize = if (totalSize > 0L) maxOf(totalSize, downloaded) else downloaded
        if (finalFile.exists()) finalFile.delete()
        if (!part.renameTo(finalFile)) {
          part.copyTo(finalFile, overwrite = true)
          part.delete()
        }
        database.updateDirectTrackProgress(bookId, trackIndex, finalSize, finalSize)
        errors.remove(bookId)
      }
    } finally {
      cancelHook.dispose()
      if (!call.isCanceled()) call.cancel()
    }
    if (shouldRetryFromZero) {
      downloadTrack(bookId, trackIndex, retriedAfter416 = true)
    }
  }

  fun notifyPlaybackStateChanged() {
    scope.launch { refresh() }
  }

  internal fun refresh() = synchronized(refreshLock) {
    val saved = database.getAllTorrents().filter { it.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) }
    val list = ArrayList<TorrentUi>(saved.size)
    for (st in saved) {
      val tracks = database.getDirectTracks(st.infoHash)
      if (tracks.isEmpty()) continue
      val playbackStates = database.getAllPlaybackStates(st.infoHash)
      val catalogBook = catalogMetadata.book(st.infoHash)
      var bookRate = 0L
      var anyDownloading = false
      val files = tracks.map { t ->
        val local = trackFile(st.infoHash, t.trackIndex)
        val part = partFile(st.infoHash, t.trackIndex)
        val localComplete = local.isFile && local.length() > 0L
        val effectiveSize = when {
          localComplete -> maxOf(t.sizeBytes, local.length())
          t.sizeBytes > 0L -> t.sizeBytes
          else -> 0L
        }
        val effectiveDone = when {
          localComplete -> effectiveSize
          part.isFile -> part.length().coerceAtMost(if (effectiveSize > 0L) effectiveSize else Long.MAX_VALUE)
          else -> 0L
        }
        val isActiveJob = downloadJobs[st.infoHash to t.trackIndex]?.isActive == true
        if (isActiveJob) {
          anyDownloading = true
          bookRate += liveRates[st.infoHash to t.trackIndex] ?: 0L
        }
        val pb = playbackStates[t.trackIndex]
        AudioFile(
          index = t.trackIndex,
          path = "${st.name}/${t.title}.mp3",
          name = t.title,
          size = effectiveSize,
          downloadedBytes = effectiveDone,
          isAudio = true,
          isWanted = t.wanted || isActiveJob,
          savedPositionMs = pb?.positionMs ?: 0L,
          chapterTitle = t.title,
          savedDurationMs = pb?.durationMs ?: 0L,
          isPlayed = pb?.completed == true,
        )
      }
      val totalBytes = files.sumOf { it.size }
      val doneBytes = files.sumOf { it.downloadedBytes }
      val allDownloaded = files.isNotEmpty() && files.all { it.isDownloaded }
      val progress = when {
        allDownloaded -> 1f
        totalBytes > 0L -> (doneBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        else -> 0f
      }
      val stateLabel = when {
        anyDownloading -> "Downloading"
        allDownloaded -> "Downloaded"
        doneBytes > 0L -> "Partially offline"
        else -> "Direct stream"
      }
      list.add(
        TorrentUi(
          infoHash = st.infoHash,
          name = catalogBook?.title?.takeIf { it.isNotBlank() } ?: st.name,
          state = stateLabel,
          progress = progress,
          downloadRate = bookRate,
          uploadRate = 0L,
          peers = 0,
          seeds = 0,
          totalBytes = totalBytes,
          doneBytes = doneBytes,
          hasMetadata = true,
          files = files,
          error = errors[st.infoHash],
          coverUrl = st.coverUrl,
          catalogTitle = catalogMetadata.title(st.infoHash),
          catalogBook = catalogBook,
        )
      )
    }
    _books.value = list.sortedBy { it.name.lowercase() }
  }

  private fun bookDir(bookId: String): File =
    File(saveDir, bookId.removePrefix(TorrentUi.DIRECT_HTTP_PREFIX).replace(Regex("[^a-zA-Z0-9_-]"), "_"))

  private fun trackFile(bookId: String, trackIndex: Int): File =
    File(bookDir(bookId), "${trackIndex.toString().padStart(4, '0')}.mp3")

  private fun partFile(bookId: String, trackIndex: Int): File =
    File(bookDir(bookId), "${trackIndex.toString().padStart(4, '0')}.mp3.part")

  companion object {
    private const val TAG = "DirectAudioEngine"
    private const val MIN_FREE_DISK_BUFFER_BYTES = 100L * 1024 * 1024

    fun defaultStreamClient(): OkHttpClient = OkHttpClient.Builder()
      .connectTimeout(20, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .build()
  }
}
