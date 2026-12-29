package com.example.audiotorrent.playback

import android.util.Log
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.BookmarkEntry
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.sortedByOrder
import com.example.audiotorrent.data.lyrics.DesktopReadAlongRepository
import com.example.audiotorrent.data.lyrics.DesktopTrackSnapshot
import com.example.audiotorrent.direct.DirectAudioEngine
import com.example.audiotorrent.stream.StreamServer
import com.example.audiotorrent.torrent.TorrentEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlaybackUi(
  val infoHash: String? = null,
  val fileIndex: Int = -1,
  val bookTitle: String = "",
  val chapterTitle: String = "",
  val coverUrl: String? = null,
  val positionMs: Long = 0L,
  val durationMs: Long = 0L,
  val isPlaying: Boolean = false,
  val isBuffering: Boolean = false,
  val hasMedia: Boolean = false,
  val hasPrevious: Boolean = false,
  val hasNext: Boolean = false,
  val speed: Float = 1.0f,
  val isVoiceBoost: Boolean = false,
  val error: String? = null,
  val queue: List<AudioFile> = emptyList(),
  val bookmarks: List<BookmarkEntry> = emptyList(),
)

class DesktopPlaybackController(
  private val database: TorrentDatabase,
  private val catalogMetadata: BookCatalogMetadata,
  private val torrentEngine: TorrentEngine,
  private val directEngine: DirectAudioEngine,
  private val streamServer: StreamServer,
  val readAlong: DesktopReadAlongRepository,
  private val libraryProvider: () -> List<TorrentUi>,
) : AutoCloseable {
  private val mpv = MpvAudioPlayer()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val mutable = MutableStateFlow(PlaybackUi(error = mpv.errorMessage))
  val state: StateFlow<PlaybackUi> = mutable.asStateFlow()

  private val _historyRevision = MutableStateFlow(0L)
  val historyRevision: StateFlow<Long> = _historyRevision.asStateFlow()

  var onPlaybackProgressPersisted: ((String) -> Unit)? = null

  private var currentSourceUrlOrPath: String = ""
  private var pausedAtMillis: Long = 0L
  private var lastSaveAtMillis: Long = 0L
  private var autoAdvanceHandled = false

  fun notifyHistoryChanged() {
    _historyRevision.value = _historyRevision.value + 1L
  }

  fun onFileMarkedUnplayed(infoHash: String, fileIndex: Int) {
    val cur = mutable.value
    if (cur.infoHash == infoHash && cur.fileIndex == fileIndex) {
      if (!cur.isPlaying && mpv.available) {
        runCatching { mpv.seekMs(0L) }
      }
      mutable.update { it.copy(positionMs = 0L) }
    }
  }

  fun updateQueueOrder(infoHash: String, orderedQueue: List<AudioFile>) {
    val cur = mutable.value
    if (cur.infoHash != infoHash || orderedQueue.isEmpty()) return
    val qIdx = orderedQueue.indexOfFirst { it.index == cur.fileIndex }
    mutable.update {
      it.copy(
        queue = orderedQueue,
        hasPrevious = qIdx > 0,
        hasNext = qIdx >= 0 && qIdx < orderedQueue.lastIndex,
      )
    }
  }

  /** Refreshes active bookmarks, speed, and queue sort order when a backup import updates the current book. */
  fun onBackupImported(updatedBookmarkHashes: Set<String>, updatedCatalogHashes: Set<String>) {
    val hash = mutable.value.infoHash ?: return
    val norm = hash.lowercase()
    scope.launch {
      if (norm in updatedBookmarkHashes || hash in updatedBookmarkHashes) {
        val list = database.getBookmarks(hash)
        mutable.update { it.copy(bookmarks = list) }
      }
      if (norm in updatedCatalogHashes || hash in updatedCatalogHashes) {
        val savedSpeed = catalogMetadata.speed(hash)
        if (mutable.value.speed != savedSpeed) {
          mpv.setSpeed(savedSpeed)
          mutable.update { it.copy(speed = savedSpeed) }
        }
        val book = libraryProvider().firstOrNull { it.infoHash == hash }
        val ordered = book?.audioFiles?.sortedByOrder(catalogMetadata.fileSortOrder(hash)).orEmpty()
        if (ordered.isNotEmpty()) {
          updateQueueOrder(hash, ordered)
        }
      }
    }
  }

  init {
    scope.launch {
      while (isActive) {
        delay(350)
        pollPlayer()
      }
    }
  }

  fun requestPlayback(
    infoHash: String,
    fileIndex: Int,
    startPositionMs: Long? = null,
    queueOverride: List<AudioFile>? = null,
    startPaused: Boolean = false,
  ) {
    scope.launch {
      val book = libraryProvider().firstOrNull { it.infoHash == infoHash }
      val queue = queueOverride ?: book?.audioFiles?.sortedByOrder(catalogMetadata.fileSortOrder(infoHash)).orEmpty()
      val file = queue.firstOrNull { it.index == fileIndex } ?: book?.files?.firstOrNull { it.index == fileIndex }
      val bookTitle = book?.catalogTitle ?: book?.name ?: catalogMetadata.title(infoHash) ?: "Audiobook"
      val chapterTitle = file?.displayTitle ?: "Track ${fileIndex + 1}"
      val coverUrl = book?.coverUrl
      val savedState = database.getAllPlaybackStates(infoHash)[fileIndex]
      val savedDur = savedState?.durationMs ?: database.getPlaybackDuration(infoHash, fileIndex)
      val resumeMs = startPositionMs ?: when {
        savedState == null -> 0L
        savedState.completed -> 0L
        savedDur > 0L && savedState.positionMs >= (savedDur * AudioFile.PLAYED_COMPLETION_RATIO).toLong() -> 0L
        else -> savedState.positionMs
      }
      val speed = catalogMetadata.speed(infoHash)
      val qIdx = queue.indexOfFirst { it.index == fileIndex }
      val bookmarks = database.getBookmarks(infoHash)

      mutable.update {
        it.copy(
          infoHash = infoHash, fileIndex = fileIndex, bookTitle = bookTitle, chapterTitle = chapterTitle,
          coverUrl = coverUrl, positionMs = resumeMs, durationMs = savedDur, isBuffering = true,
          hasMedia = true, hasPrevious = qIdx > 0, hasNext = qIdx >= 0 && qIdx < queue.lastIndex,
          speed = speed, error = null, queue = queue, bookmarks = bookmarks,
        )
      }

      try {
        val (source, headers) = if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
          val src = directEngine.playbackSource(infoHash, fileIndex)
          src to directEngine.playbackHeaders(src)
        } else {
          val complete = torrentEngine.localFileIfComplete(infoHash, fileIndex)
          if (complete != null) {
            complete.absolutePath to emptyMap()
          } else {
            val port = streamServer.start()
            check(port > 0) { "Local streaming server failed to start." }
            streamServer.streamUrl(infoHash, fileIndex) to emptyMap()
          }
        }
        currentSourceUrlOrPath = source
        autoAdvanceHandled = false
        pausedAtMillis = 0L
        mpv.setSpeed(speed)
        mpv.setVoiceBoost(mutable.value.isVoiceBoost)
        mpv.load(source, startPositionMs = resumeMs, startPaused = startPaused, headers = headers)
        readAlong.onTrackChanged(
          DesktopTrackSnapshot(infoHash, fileIndex, chapterTitle, source, resumeMs, savedDur, !startPaused, speed, queue)
        )
      } catch (t: Throwable) {
        Log.e(TAG, "Playback start failed for $infoHash/$fileIndex", t)
        mutable.update { it.copy(isBuffering = false, isPlaying = false, error = t.message ?: "Failed to start playback.") }
      }
    }
  }

  fun togglePlayPause() {
    val cur = mutable.value
    if (!cur.hasMedia) return
    if (cur.isPlaying) {
      mpv.pause()
      pausedAtMillis = System.currentTimeMillis()
      persistProgress(force = true)
    } else {
      // Smart auto-rewind after long pauses (> 60 s)
      if (pausedAtMillis > 0L && System.currentTimeMillis() - pausedAtMillis > 60_000L && cur.positionMs > 10_000L) {
        val rewound = (cur.positionMs - 7_000L).coerceAtLeast(0L)
        mpv.seekMs(rewound)
      }
      pausedAtMillis = 0L
      mpv.play()
    }
  }

  fun seekTo(positionMs: Long) {
    if (!mutable.value.hasMedia) return
    val clamped = positionMs.coerceIn(0L, mutable.value.durationMs.coerceAtLeast(positionMs))
    mpv.seekMs(clamped)
    mutable.update { it.copy(positionMs = clamped) }
    persistProgress(force = true)
  }

  fun skipBy(deltaMs: Long) {
    seekTo(mutable.value.positionMs + deltaMs)
  }

  fun previous() {
    val cur = mutable.value
    if (!cur.hasMedia) return
    if (cur.positionMs > 3_500L) {
      seekTo(0L)
      return
    }
    val idx = cur.queue.indexOfFirst { it.index == cur.fileIndex }
    val hash = cur.infoHash ?: return
    if (idx > 0) requestPlayback(hash, cur.queue[idx - 1].index, startPositionMs = 0L, queueOverride = cur.queue)
  }

  fun next() {
    val cur = mutable.value
    val hash = cur.infoHash ?: return
    val idx = cur.queue.indexOfFirst { it.index == cur.fileIndex }
    if (idx >= 0 && idx < cur.queue.lastIndex) {
      requestPlayback(hash, cur.queue[idx + 1].index, startPositionMs = 0L, queueOverride = cur.queue)
    }
  }

  fun setSpeed(speed: Float) {
    val clamped = speed.coerceIn(0.5f, 3.0f)
    mpv.setSpeed(clamped)
    mutable.value.infoHash?.let { catalogMetadata.saveSpeed(it, clamped) }
    mutable.update { it.copy(speed = clamped) }
  }

  fun toggleVoiceBoost() {
    val next = !mutable.value.isVoiceBoost
    mpv.setVoiceBoost(next)
    mutable.update { it.copy(isVoiceBoost = next) }
  }

  fun addBookmark(note: String?) {
    val cur = mutable.value
    val hash = cur.infoHash ?: return
    val entry = BookmarkEntry(
      infoHash = hash,
      fileIndex = cur.fileIndex,
      chapterTitle = cur.chapterTitle,
      positionMs = cur.positionMs,
      note = note?.trim()?.takeIf { it.isNotEmpty() },
    )
    scope.launch {
      database.addBookmark(entry)
      mutable.update { it.copy(bookmarks = database.getBookmarks(hash)) }
    }
  }

  fun deleteBookmark(id: Long) {
    val hash = mutable.value.infoHash ?: return
    scope.launch {
      database.deleteBookmark(id)
      mutable.update { it.copy(bookmarks = database.getBookmarks(hash)) }
    }
  }

  fun jumpToBookmark(bm: BookmarkEntry) {
    requestPlayback(bm.infoHash, bm.fileIndex, startPositionMs = bm.positionMs)
  }

  fun stopIfMatching(infoHash: String, fileIndices: Set<Int>? = null) {
    val cur = mutable.value
    if (cur.infoHash == infoHash && (fileIndices == null || cur.fileIndex in fileIndices)) {
      persistProgress(force = true)
      mpv.stop()
      currentSourceUrlOrPath = ""
      mutable.value = PlaybackUi(isVoiceBoost = cur.isVoiceBoost)
      if (fileIndices == null) readAlong.clearBook(infoHash)
    }
  }

  private fun pollPlayer() {
    val cur = mutable.value
    if (!cur.hasMedia || !mpv.available) return
    val snap = mpv.snapshot()
    if (!snap.hasMedia && !cur.isBuffering) return
    val dur = if (snap.durationMs > 0L) snap.durationMs else cur.durationMs
    val pos = if (snap.positionMs > 0L || !cur.isBuffering) snap.positionMs else cur.positionMs
    mutable.update {
      it.copy(
        positionMs = pos,
        durationMs = dur,
        isPlaying = snap.isPlaying,
        isBuffering = snap.isBuffering,
      )
    }
    val hash = cur.infoHash
    if (hash != null && currentSourceUrlOrPath.isNotBlank()) {
      readAlong.onTrackChanged(
        DesktopTrackSnapshot(hash, cur.fileIndex, cur.chapterTitle, currentSourceUrlOrPath, pos, dur, snap.isPlaying, cur.speed, cur.queue)
      )
    }
    if (snap.isPlaying) {
      persistProgress(force = false)
    }
    if (snap.isEnded && !autoAdvanceHandled) {
      autoAdvanceHandled = true
      val endedHash = cur.infoHash
      if (endedHash != null && cur.fileIndex >= 0) {
        database.setFilePlayed(endedHash, cur.fileIndex, played = true, durationMs = dur, preserveOrder = false)
        database.recordPlaybackHistory(endedHash, cur.fileIndex, cur.chapterTitle, dur, dur)
        onPlaybackProgressPersisted?.invoke(endedHash)
        notifyHistoryChanged()
      }
      if (cur.hasNext) next()
    }
  }

  private fun persistProgress(force: Boolean) {
    val cur = mutable.value
    val hash = cur.infoHash ?: return
    if (cur.fileIndex < 0) return
    val now = System.currentTimeMillis()
    if (!force && now - lastSaveAtMillis < 8_000L) return
    lastSaveAtMillis = now
    database.savePlaybackPosition(hash, cur.fileIndex, cur.positionMs, cur.durationMs)
    database.recordPlaybackHistory(hash, cur.fileIndex, cur.chapterTitle, cur.positionMs, cur.durationMs)
    onPlaybackProgressPersisted?.invoke(hash)
    notifyHistoryChanged()
  }

  override fun close() {
    runCatching { persistProgress(force = true) }
    scope.cancel()
    mpv.close()
  }

  companion object {
    private const val TAG = "DesktopPlayback"
  }
}
