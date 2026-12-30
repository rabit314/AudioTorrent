package com.example.audiotorrent.playback

import android.util.Log
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.BookmarkEntry
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.lyrics.DesktopReadAlongRepository
import com.example.audiotorrent.data.lyrics.DesktopTrackSnapshot
import com.example.audiotorrent.data.lyrics.ReadAlongTimeline
import com.example.audiotorrent.data.lyrics.SyncTarget
import com.example.audiotorrent.data.lyrics.TimedLine
import com.example.audiotorrent.data.sortedByOrder
import com.example.audiotorrent.desktop.PortableJsonPrefs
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

/** Isolated 350 ms playback progress state so ticking never recomposes full screens. */
data class DesktopPlaybackProgress(
  val positionMs: Long = 0L,
  val durationMs: Long = 0L,
) {
  val fraction: Float
    get() = if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
  val remainingMs: Long
    get() = (durationMs - positionMs).coerceAtLeast(0L)
}

data class PlaybackUi(
  val infoHash: String? = null,
  val fileIndex: Int = -1,
  val bookTitle: String = "",
  val chapterTitle: String = "",
  val coverUrl: String? = null,
  val isPlaying: Boolean = false,
  val isBuffering: Boolean = false,
  val hasMedia: Boolean = false,
  val hasPrevious: Boolean = false,
  val hasNext: Boolean = false,
  val currentQueueIndex: Int = -1,
  val speed: Float = 1.0f,
  val volume: Int = 100,
  val isMuted: Boolean = false,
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
  private val audioPrefs: PortableJsonPrefs = PortableJsonPrefs("desktop_audio"),
) : AutoCloseable {
  private val mpv = MpvAudioPlayer()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private val initialVolume = audioPrefs.getInt("volume", 100).coerceIn(0, 150)
  private val initialMuted = audioPrefs.getBoolean("muted", false)
  private val initialBoost = audioPrefs.getBoolean("voice_boost", false)

  private val mutable = MutableStateFlow(
    PlaybackUi(
      volume = initialVolume,
      isMuted = initialMuted,
      isVoiceBoost = initialBoost,
      error = mpv.errorMessage,
    )
  )
  val state: StateFlow<PlaybackUi> = mutable.asStateFlow()

  private val _progress = MutableStateFlow(DesktopPlaybackProgress())
  val progress: StateFlow<DesktopPlaybackProgress> = _progress.asStateFlow()

  private val _historyRevision = MutableStateFlow(0L)
  val historyRevision: StateFlow<Long> = _historyRevision.asStateFlow()

  var onPlaybackProgressPersisted: ((String) -> Unit)? = null

  private var currentSourceUrlOrPath: String = ""
  private var pausedAtMillis: Long = 0L
  private var lastSaveAtMillis: Long = 0L
  private var autoAdvanceHandled = false
  @Volatile private var pendingResumeTargetMs: Long = 0L

  fun notifyHistoryChanged() {
    _historyRevision.value = _historyRevision.value + 1L
  }

  fun isLoadedInPlayer(infoHash: String, fileIndex: Int): Boolean {
    val cur = mutable.value
    return cur.hasMedia && cur.infoHash == infoHash && cur.fileIndex == fileIndex
  }

  fun onFileMarkedUnplayed(infoHash: String, fileIndex: Int) {
    val cur = mutable.value
    if (cur.infoHash == infoHash && cur.fileIndex == fileIndex) {
      pendingResumeTargetMs = 0L
      if (!cur.isPlaying && mpv.available) {
        runCatching { mpv.seekMs(0L) }
      }
      _progress.update { it.copy(positionMs = 0L) }
    }
  }

  fun updateQueueOrder(infoHash: String, orderedQueue: List<AudioFile>) {
    val cur = mutable.value
    if (cur.infoHash != infoHash || orderedQueue.isEmpty()) return
    val qIdx = orderedQueue.indexOfFirst { it.index == cur.fileIndex }
    mutable.update {
      it.copy(
        queue = orderedQueue,
        currentQueueIndex = qIdx,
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
    if (mpv.available) {
      mpv.setVolume(initialVolume)
      mpv.setMute(initialMuted)
      mpv.setVoiceBoost(initialBoost)
    }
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

      pendingResumeTargetMs = resumeMs
      _progress.value = DesktopPlaybackProgress(positionMs = resumeMs, durationMs = savedDur)
      mutable.update {
        it.copy(
          infoHash = infoHash,
          fileIndex = fileIndex,
          bookTitle = bookTitle,
          chapterTitle = chapterTitle,
          coverUrl = coverUrl,
          isBuffering = true,
          isPlaying = !startPaused,
          hasMedia = true,
          currentQueueIndex = qIdx,
          hasPrevious = qIdx > 0,
          hasNext = qIdx >= 0 && qIdx < queue.lastIndex,
          speed = speed,
          error = null,
          queue = queue,
          bookmarks = bookmarks,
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
        val cur = mutable.value
        mpv.setSpeed(speed)
        mpv.setVolume(cur.volume)
        mpv.setMute(cur.isMuted)
        mpv.setVoiceBoost(cur.isVoiceBoost)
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

  fun jumpToQueueIndex(index: Int) {
    val cur = mutable.value
    val hash = cur.infoHash ?: return
    val target = cur.queue.getOrNull(index) ?: return
    requestPlayback(hash, target.index, queueOverride = cur.queue, startPaused = false)
  }

  fun togglePlayPause() {
    val cur = mutable.value
    if (!cur.hasMedia) return
    val pos = _progress.value.positionMs
    if (cur.isPlaying) {
      mpv.pause()
      pausedAtMillis = System.currentTimeMillis()
      mutable.update { it.copy(isPlaying = false) }
      persistProgress(force = true)
    } else {
      if (pausedAtMillis > 0L && System.currentTimeMillis() - pausedAtMillis > 60_000L && pos > 10_000L) {
        val rewound = (pos - 7_000L).coerceAtLeast(0L)
        mpv.seekMs(rewound)
        _progress.update { it.copy(positionMs = rewound) }
      }
      pausedAtMillis = 0L
      mpv.play()
      mutable.update { it.copy(isPlaying = true) }
    }
  }

  fun seekTo(positionMs: Long) {
    if (!mutable.value.hasMedia) return
    val dur = _progress.value.durationMs
    val clamped = positionMs.coerceIn(0L, dur.coerceAtLeast(positionMs))
    pendingResumeTargetMs = 0L
    mpv.seekMs(clamped)
    _progress.update { it.copy(positionMs = clamped) }
    val cur = mutable.value
    val hash = cur.infoHash
    if (hash != null && currentSourceUrlOrPath.isNotBlank()) {
      readAlong.onTrackChanged(
        DesktopTrackSnapshot(hash, cur.fileIndex, cur.chapterTitle, currentSourceUrlOrPath, clamped, dur, cur.isPlaying, cur.speed, cur.queue)
      )
    }
    persistProgress(force = true)
  }

  fun seekToLine(line: TimedLine) {
    val offsetMs = readAlong.state.value.offsetMs
    seekTo(ReadAlongTimeline.seekPosition(line, offsetMs))
  }

  fun syncReadAlongNow(target: SyncTarget) {
    val cur = mutable.value
    if (!cur.hasMedia || cur.infoHash != target.track.infoHash || cur.fileIndex != target.track.fileIndex) {
      readAlong.correctionUnavailable("Start or prepare the audio before correcting sync.")
      return
    }
    val prog = _progress.value
    readAlong.applySyncNow(target, prog.positionMs, prog.durationMs)
  }

  fun skipBy(deltaMs: Long) {
    seekTo(_progress.value.positionMs + deltaMs)
  }

  fun previous() {
    val cur = mutable.value
    if (!cur.hasMedia) return
    if (_progress.value.positionMs > 3_500L) {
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
    val clamped = ((speed.coerceIn(0.5f, 3.0f) * 20f).toInt() / 20f).coerceIn(0.5f, 3.0f)
    mpv.setSpeed(clamped)
    mutable.value.infoHash?.let { catalogMetadata.saveSpeed(it, clamped) }
    mutable.update { it.copy(speed = clamped) }
  }

  fun setVolume(volumePercent: Int) {
    val clamped = volumePercent.coerceIn(0, 150)
    val unmute = clamped > 0 && mutable.value.isMuted
    mpv.setVolume(clamped)
    if (unmute) mpv.setMute(false)
    audioPrefs.edit {
      putInt("volume", clamped)
      if (unmute) putBoolean("muted", false)
    }
    mutable.update { it.copy(volume = clamped, isMuted = if (unmute) false else it.isMuted) }
  }

  fun adjustVolume(deltaPercent: Int) {
    setVolume(mutable.value.volume + deltaPercent)
  }

  fun toggleMute() {
    val next = !mutable.value.isMuted
    mpv.setMute(next)
    audioPrefs.edit { putBoolean("muted", next) }
    mutable.update { it.copy(isMuted = next) }
  }

  fun toggleVoiceBoost() {
    val next = !mutable.value.isVoiceBoost
    mpv.setVoiceBoost(next)
    audioPrefs.edit { putBoolean("voice_boost", next) }
    mutable.update { it.copy(isVoiceBoost = next) }
  }

  fun addBookmark(note: String?) {
    val cur = mutable.value
    val hash = cur.infoHash ?: return
    val entry = BookmarkEntry(
      infoHash = hash,
      fileIndex = cur.fileIndex,
      chapterTitle = cur.chapterTitle,
      positionMs = _progress.value.positionMs,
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
    if (isLoadedInPlayer(bm.infoHash, bm.fileIndex)) {
      seekTo(bm.positionMs)
    } else {
      requestPlayback(bm.infoHash, bm.fileIndex, startPositionMs = bm.positionMs)
    }
  }

  fun stopIfMatching(infoHash: String, fileIndices: Set<Int>? = null) {
    val cur = mutable.value
    if (cur.infoHash == infoHash && (fileIndices == null || cur.fileIndex in fileIndices)) {
      persistProgress(force = true)
      pendingResumeTargetMs = 0L
      mpv.stop()
      currentSourceUrlOrPath = ""
      _progress.value = DesktopPlaybackProgress()
      mutable.value = PlaybackUi(
        volume = cur.volume,
        isMuted = cur.isMuted,
        isVoiceBoost = cur.isVoiceBoost,
      )
      if (fileIndices == null) readAlong.clearBook(infoHash)
    }
  }

  private fun pollPlayer() {
    val cur = mutable.value
    if (!cur.hasMedia || !mpv.available) return
    val snap = mpv.snapshot()
    if (!snap.hasMedia && !cur.isBuffering) return
    val prevProg = _progress.value
    val dur = if (snap.durationMs > 0L) snap.durationMs else prevProg.durationMs
    val pos = when {
      pendingResumeTargetMs > 0L && snap.positionMs <= 0L -> prevProg.positionMs
      snap.positionMs > 0L -> {
        pendingResumeTargetMs = 0L
        snap.positionMs
      }
      !cur.isBuffering -> snap.positionMs
      else -> prevProg.positionMs
    }

    // Update isolated progress StateFlow only when values actually moved.
    if (pos != prevProg.positionMs || dur != prevProg.durationMs) {
      _progress.value = DesktopPlaybackProgress(positionMs = pos, durationMs = dur)
    }
    // Update metadata StateFlow ONLY when playing/buffering status actually changes.
    if (snap.isPlaying != cur.isPlaying || snap.isBuffering != cur.isBuffering) {
      mutable.update { it.copy(isPlaying = snap.isPlaying, isBuffering = snap.isBuffering) }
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
    val prog = _progress.value
    database.savePlaybackPosition(hash, cur.fileIndex, prog.positionMs, prog.durationMs)
    database.recordPlaybackHistory(hash, cur.fileIndex, cur.chapterTitle, prog.positionMs, prog.durationMs)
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
