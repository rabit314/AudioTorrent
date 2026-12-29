package com.example.audiotorrent.torrent

import android.content.Context
import android.util.Log
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.SavedTorrent
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.isAudioFile
import com.example.audiotorrent.stream.StreamSession
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.libtorrent4j.AlertListener
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.alerts.UrlSeedAlert
import org.libtorrent4j.swig.torrent_flags_t

/**
 * Owns the libtorrent session and exposes torrents as UI state.
 *
 * Torrents and download settings are backed by SQLite so state survives app restarts.
 */
class TorrentEngine(
  context: Context,
  val database: TorrentDatabase = TorrentDatabase(context),
  private val streamIdleTimeoutMs: Long = 60_000L,
  private val publicWebseeds: PublicWebseedBridge = PublicWebseedBridge(),
) : AlertListener {

  private data class CachedFileMeta(val index: Int, val path: String, val name: String, val size: Long, val isAudio: Boolean)

  private val appContext = context.applicationContext
  private val session = SessionManager(false)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val saveDir = File(appContext.filesDir, "torrents")
  private val magnetTempDir = File(appContext.cacheDir, "magnet")
  private val catalogMetadata = BookCatalogMetadata(appContext)

  private val handles = ConcurrentHashMap<String, TorrentHandle>()
  private val fileMetaCache = ConcurrentHashMap<String, List<CachedFileMeta>>()
  private val prevRawDoneByHash = ConcurrentHashMap<String, Long>()
  private val inspectingMagnets = ConcurrentHashMap.newKeySet<String>()
  private val removedHashes = ConcurrentHashMap.newKeySet<String>()
  private val errors = ConcurrentHashMap<String, String>()
  private val coverCache = ConcurrentHashMap<String, String>()
  private val ready = AtomicBoolean(false)
  private val stateDirty = AtomicBoolean(true)
  private val fileListDirty = AtomicBoolean(true)
  private val refreshSignals = Channel<Unit>(Channel.CONFLATED)
  private val addLock = Mutex()
  private val streamLock = Mutex()
  // torrentFile()/files() borrow native storage. Removal and stop must wait for readers.
  private val metadataLock = Any()
  @Volatile private var stopping = false

  @Volatile private var activeStream: StreamSession? = null
  @Volatile private var selectedStreamKey: Pair<String, Int>? = null
  private var streamIdleJob: Job? = null

  private val _torrents = MutableStateFlow<List<TorrentUi>>(emptyList())
  val torrents: StateFlow<List<TorrentUi>> = _torrents.asStateFlow()

  init {
    saveDir.mkdirs()
    magnetTempDir.mkdirs()
    scope.launch { runSession() }
    scope.launch {
      for (signal in refreshSignals) {
        delay(250)
        // Drain extra coalesced notifications emitted during the debounce window.
        while (refreshSignals.tryReceive().isSuccess) Unit
        refresh(logStats = false)
      }
    }
  }

  private suspend fun runSession() {
    try {
      val settings =
        SettingsPack.defaultSettings().apply {
          // Mobile efficiency: 64 connections avoids battery drain and baseband saturation
          connectionsLimit(64)
          activeDownloads(3)
          activeSeeds(2)
          uploadRateLimit(32 * 1024)
          setEnableDht(true)
          setEnableLsd(true)
          setMaxMetadataSize(16 * 1024 * 1024)
        }
      synchronized(metadataLock) {
        if (stopping) return
        session.start(SessionParams(settings))
        session.addListener(this@TorrentEngine)
        ready.set(true)
      }
      Log.i(TAG, "Torrent engine started")

      // Restore saved torrents from database
      restoreSavedTorrents()

      var logCounter = 0
      while (scope.isActive) {
        val hasActivity = handles.values.any {
          runCatching {
            if (!it.isValid) false
            else {
              val st = it.status()
              st.downloadRate() > 0 ||
                st.state() == TorrentStatus.State.DOWNLOADING_METADATA ||
                st.state() == TorrentStatus.State.CHECKING_FILES ||
                st.state() == TorrentStatus.State.CHECKING_RESUME_DATA
            }
          }.getOrDefault(false)
        }
        if (hasActivity || stateDirty.getAndSet(false) || _torrents.value.isEmpty()) {
          refresh(logStats = (++logCounter % 5 == 0))
        }
        // Adaptive polling: 1500ms when active, 10000ms idle backoff when swarm is quiet.
        delay(if (hasActivity) 1500L else 10_000L)
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (t: Throwable) {
      Log.e(TAG, "Torrent session failed", t)
      errors[SESSION_KEY] = t.message ?: "Torrent engine failed to start"
      _torrents.value = emptyList()
    }
  }

  private suspend fun restoreSavedTorrents() {
    val saved = database.getAllTorrents()
    for (st in saved) {
      if (st.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) continue
      st.coverUrl?.let { coverCache[st.infoHash] = it }
      try {
        if (st.torrentBytes != null) {
          val info = TorrentInfo(st.torrentBytes)
          val hash = info.infoHash().toHex()
          val wantedMap = database.getFilePriorities(st.infoHash)
          val priorities = Array(info.numFiles()) { idx ->
            if (wantedMap[idx] == true) Priority.DEFAULT else Priority.IGNORE
          }
          session.download(info, saveDir, null, priorities, null, torrent_flags_t())
          val handle = awaitHandle(info.infoHash())
          if (handle != null && handle.isValid) {
            handles[hash] = handle
            configurePublicWebseed(hash, handle, info)
            Log.i(TAG, "Restored torrent $hash: ${info.name()}")
          }
        } else if (!st.magnetUri.isNullOrBlank()) {
          scope.launch {
            runCatching {
              val bytes = session.fetchMagnet(st.magnetUri, MAGNET_TIMEOUT_SECONDS, magnetTempDir)
              if (bytes != null) {
                val info = TorrentInfo(bytes)
                val hash = info.infoHash().toHex()
                database.saveTorrent(
                  SavedTorrent(
                    infoHash = hash,
                    name = info.name(),
                    addedAt = st.addedAt,
                    magnetUri = st.magnetUri,
                    torrentBytes = bytes,
                    coverUrl = st.coverUrl,
                  )
                )
                addTorrentInfo(info)
              }
            }
          }
        }
      } catch (t: Throwable) {
        Log.w(TAG, "Failed to restore torrent ${st.infoHash}", t)
      }
    }
    refresh(logStats = true)
  }

  /**
   * Incrementally loads newly imported torrents (and overlapping torrents whose `.torrent` bytes
   * were backfilled) from SQLite with every file set to [Priority.IGNORE] (stream-ready, zero
   * auto-download) while preserving any existing wanted flags for overlapping books.
   * Properly clears `removedHashes` so re-importing a previously deleted torrent works immediately.
   */
  suspend fun reloadImportedTorrents(
    hashesToReload: Set<String>,
    updatedCoverUrls: Map<String, String>,
    updatedCatalogHashes: Set<String> = emptySet(),
  ) = withContext(Dispatchers.IO) {
    updatedCoverUrls.forEach { (hash, cover) ->
      if (cover.isNotBlank()) coverCache[hash.lowercase()] = cover
    }
    if (hashesToReload.isEmpty() && updatedCatalogHashes.isEmpty()) {
      if (updatedCoverUrls.isNotEmpty()) {
        stateDirty.set(true)
        refresh(logStats = false)
      }
      return@withContext
    }
    runCatching { ensureReady() }.onFailure {
      Log.w(TAG, "Torrent session not ready for imported reload: ${it.message}")
      return@withContext
    }
    addLock.withLock {
      for (rawHash in hashesToReload) {
        val hash = rawHash.lowercase()
        if (hash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) continue
        removedHashes.remove(hash)
        fileMetaCache.remove(hash)
        prevRawDoneByHash.remove(hash)
        errors.remove(hash)
        fileListDirty.set(true)
        stateDirty.set(true)

        val st = database.getTorrent(hash) ?: continue
        st.coverUrl?.let { coverCache[hash] = it }
        try {
          if (st.torrentBytes != null && st.torrentBytes.isNotEmpty()) {
            val info = TorrentInfo(st.torrentBytes)
            val actualHash = info.infoHash().toHex().lowercase()
            if (actualHash != hash) {
              Log.w(TAG, "Skipped mismatched .torrent blob for $hash (got $actualHash)")
              continue
            }
            val existing = getLiveHandle(hash)
            if (existing != null && existing.isValid) {
              if (existing.torrentFile() != null) {
                configurePublicWebseed(hash, existing, info)
                continue
              }
              // Replace metadata-less handle with the backfilled .torrent metadata.
              synchronized(metadataLock) {
                handles.remove(hash)
                runCatching { session.remove(existing) }
              }
            }
            val wantedMap = database.getFilePriorities(hash)
            val priorities = Array(info.numFiles()) { idx ->
              if (wantedMap[idx] == true) Priority.DEFAULT else Priority.IGNORE
            }
            session.download(info, saveDir, null, priorities, null, torrent_flags_t())
            val handle = awaitHandle(info.infoHash())
            if (handle != null && handle.isValid) {
              handles[hash] = handle
              configurePublicWebseed(hash, handle, info)
              Log.i(TAG, "Loaded imported torrent $hash stream-ready: ${info.name()}")
            }
          } else if (!st.magnetUri.isNullOrBlank()) {
            if (getLiveHandle(hash) != null) continue
            scope.launch {
              runCatching {
                val bytes = session.fetchMagnet(st.magnetUri, MAGNET_TIMEOUT_SECONDS, magnetTempDir)
                if (bytes != null) {
                  val info = TorrentInfo(bytes)
                  val fetchedHash = info.infoHash().toHex().lowercase()
                  if (fetchedHash != hash) {
                    Log.w(TAG, "Imported magnet hash mismatch: expected $hash, got $fetchedHash")
                    return@runCatching
                  }
                  database.saveTorrent(
                    SavedTorrent(
                      infoHash = hash,
                      name = st.name.takeIf { it.isNotBlank() } ?: info.name(),
                      addedAt = st.addedAt,
                      magnetUri = st.magnetUri,
                      torrentBytes = bytes,
                      coverUrl = st.coverUrl,
                    )
                  )
                  addTorrentInfo(info)
                } else {
                  errors[hash] = "Couldn't fetch torrent metadata yet. Check your connection and retry."
                  stateDirty.set(true)
                  refresh(logStats = false)
                }
              }.onFailure { err ->
                Log.w(TAG, "Background magnet fetch failed for imported $hash: ${err.message}")
              }
            }
          }
        } catch (t: Throwable) {
          Log.w(TAG, "Failed to load imported torrent $hash", t)
        }
      }

      // Re-attach public webseeds for existing handles whose CatalogBook metadata was backfilled.
      for (rawHash in updatedCatalogHashes) {
        val hash = rawHash.lowercase()
        if (hash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) || hash in hashesToReload) continue
        synchronized(metadataLock) {
          val handle = getLiveHandle(hash)
          val info = handle?.let { runCatching { it.torrentFile() }.getOrNull() }
          if (handle != null && handle.isValid && info != null) {
            configurePublicWebseed(hash, handle, info)
          }
        }
      }
      fileListDirty.set(true)
      stateDirty.set(true)
      refresh(logStats = true)
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Previewing & Adding torrents
  // ---------------------------------------------------------------------------------------------

  suspend fun inspectTorrentBytes(
    bytes: ByteArray,
    sourceLabel: String = "Torrent file",
    coverUrl: String? = null,
    titleHint: String? = null,
    magnetUri: String? = null,
  ): Result<com.example.audiotorrent.data.TorrentPreview> = withContext(Dispatchers.IO) {
    runCatching {
      val info = TorrentInfo(bytes)
      buildPreviewFromInfo(
        info = info,
        bytes = bytes,
        sourceLabel = sourceLabel,
        coverUrl = coverUrl,
        titleHint = titleHint,
        magnetUri = magnetUri,
      )
    }
  }

  suspend fun inspectMagnet(
    uri: String,
    coverUrl: String? = null,
    titleHint: String? = null,
    sourceLabel: String = "Magnet link",
  ): Result<com.example.audiotorrent.data.TorrentPreview> = withContext(Dispatchers.IO) {
    runCatching {
      ensureReady()
      val trimmed = uri.trim()
      require(trimmed.startsWith("magnet:", ignoreCase = true)) {
        "That doesn't look like a magnet link."
      }
      val inspectHash = extractMagnetInfoHash(trimmed)
      if (inspectHash != null) inspectingMagnets.add(inspectHash)
      try {
        val bytes =
          session.fetchMagnet(trimmed, MAGNET_TIMEOUT_SECONDS, magnetTempDir)
            ?: error("Couldn't fetch metadata. The swarm may be empty or the link may be dead.")
        val info = TorrentInfo(bytes)
        buildPreviewFromInfo(
          info = info,
          bytes = bytes,
          sourceLabel = sourceLabel,
          coverUrl = coverUrl,
          titleHint = titleHint,
          magnetUri = trimmed,
        )
      } finally {
        if (inspectHash != null) inspectingMagnets.remove(inspectHash)
      }
    }
  }

  private fun buildPreviewFromInfo(
    info: TorrentInfo,
    bytes: ByteArray,
    sourceLabel: String,
    coverUrl: String?,
    titleHint: String?,
    magnetUri: String?,
  ): com.example.audiotorrent.data.TorrentPreview {
    val storage = info.files()
    val count = storage.numFiles()
    val files = List(count) { idx ->
      val path = storage.filePath(idx)
      com.example.audiotorrent.data.PreviewFile(
        index = idx,
        path = path,
        name = storage.fileName(idx),
        sizeBytes = storage.fileSize(idx),
        isAudio = isAudioFile(path),
      )
    }
    return com.example.audiotorrent.data.TorrentPreview(
      title = titleHint?.takeIf { it.isNotBlank() } ?: info.name().ifBlank { info.infoHash().toHex() },
      infoHash = info.infoHash().toHex(),
      sourceLabel = sourceLabel,
      coverUrl = coverUrl,
      totalBytes = info.totalSize(),
      files = files,
      torrentBytes = bytes,
      magnetUri = magnetUri,
    )
  }

  suspend fun addPreparedTorrent(
    bytes: ByteArray,
    magnetUri: String? = null,
    coverUrl: String? = null,
    catalogTitle: String? = null,
    catalogBook: com.example.audiotorrent.data.CatalogBook? = null,
  ): Result<String> = withContext(Dispatchers.IO) {
    addLock.withLock {
      runCatching {
        ensureReady()
        val info = TorrentInfo(bytes)
        val hash = info.infoHash().toHex()
        val name = catalogTitle?.takeIf { it.isNotBlank() } ?: info.name()
        val resolved = catalogBook?.resolve((0 until info.numFiles()).map { it to info.files().filePath(it) })
        database.saveTorrent(
          SavedTorrent(
            infoHash = hash,
            name = name,
            addedAt = System.currentTimeMillis(),
            magnetUri = magnetUri,
            torrentBytes = bytes,
            coverUrl = coverUrl,
          )
        )
        if (resolved != null) {
          catalogMetadata.saveBook(hash, resolved)
        } else {
          catalogTitle?.takeIf { it.isNotBlank() }?.let { catalogMetadata.save(hash, it) }
        }
        if (coverUrl != null) {
          coverCache[hash] = coverUrl
          database.updateTorrentCover(hash, coverUrl)
        }
        addTorrentInfo(info)
      }
    }
  }

  fun notifyPlaybackStateChanged() {
    fileListDirty.set(true)
    stateDirty.set(true)
    scope.launch { refresh(logStats = false) }
  }

  suspend fun addMagnet(uri: String, coverUrl: String? = null, catalogTitle: String? = null): Result<String> = withContext(Dispatchers.IO) {
    addLock.withLock {
      runCatching {
        ensureReady()
        val trimmed = uri.trim()
        require(trimmed.startsWith("magnet:", ignoreCase = true)) {
          "That doesn't look like a magnet link."
        }
        val bytes =
          session.fetchMagnet(trimmed, MAGNET_TIMEOUT_SECONDS, magnetTempDir)
            ?: error("Couldn't fetch metadata. The swarm may be empty or the link may be dead.")
        val info = TorrentInfo(bytes)
        val hash = info.infoHash().toHex()
        catalogTitle?.takeIf { it.isNotBlank() }?.let { catalogMetadata.save(hash, it) }
        database.saveTorrent(
          SavedTorrent(
            infoHash = hash,
            name = info.name(),
            addedAt = System.currentTimeMillis(),
            magnetUri = trimmed,
            torrentBytes = bytes,
            coverUrl = coverUrl,
          )
        )
        if (coverUrl != null) {
          coverCache[hash] = coverUrl
          database.updateTorrentCover(hash, coverUrl)
        }
        addTorrentInfo(info)
      }
    }
  }

  suspend fun addTorrentFile(bytes: ByteArray, displayName: String? = null, coverUrl: String? = null,
    catalogBook: com.example.audiotorrent.data.CatalogBook? = null): Result<String> =
    withContext(Dispatchers.IO) {
      addLock.withLock {
        runCatching {
          ensureReady()
          val info = TorrentInfo(bytes)
          val hash = info.infoHash().toHex()
          val name = displayName?.takeIf { it.isNotBlank() } ?: info.name()
          val resolved = catalogBook?.resolve((0 until info.numFiles()).map { it to info.files().filePath(it) })
          database.saveTorrent(
            SavedTorrent(
              infoHash = hash,
              name = name,
              addedAt = System.currentTimeMillis(),
              magnetUri = null,
              torrentBytes = bytes,
              coverUrl = coverUrl,
            )
          )
          if (resolved != null) catalogMetadata.saveBook(hash, resolved)
          if (coverUrl != null) { coverCache[hash] = coverUrl; database.updateTorrentCover(hash, coverUrl) }
          addTorrentInfo(info)
        }
      }
    }

  private suspend fun addTorrentInfo(info: TorrentInfo): String {
    val hash = info.infoHash().toHex()
    removedHashes.remove(hash)
    fileMetaCache.remove(hash)
    prevRawDoneByHash.remove(hash)
    fileListDirty.set(true)
    stateDirty.set(true)
    val existing = getLiveHandle(hash)
    if (existing != null && existing.isValid) {
      configurePublicWebseed(hash, existing, info)
      return hash
    }

    val wantedMap = database.getFilePriorities(hash)
    val priorities = Array(info.numFiles()) { idx ->
      if (wantedMap[idx] == true) Priority.DEFAULT else Priority.IGNORE
    }
    session.download(info, saveDir, null, priorities, null, torrent_flags_t())

    val handle = awaitHandle(info.infoHash()) ?: error("The torrent could not be added.")
    handles[hash] = handle
    configurePublicWebseed(hash, handle, info)
    refresh(logStats = true)
    return hash
  }

  private suspend fun awaitHandle(hash: Sha1Hash): TorrentHandle? {
    repeat(50) {
      val handle = runCatching { session.find(hash) }.getOrNull()
      if (handle != null && handle.isValid) return handle
      delay(100)
    }
    return null
  }

  private fun configurePublicWebseed(hash: String, handle: TorrentHandle, info: TorrentInfo) {
    val origins = catalogMetadata.book(hash)?.webSeeds.orEmpty()
    if (origins.isEmpty()) return
    val files = (0 until info.numFiles()).associate { info.files().filePath(it) to info.files().fileSize(it) }
    val local = publicWebseeds.register(hash, origins, files)
    handle.urlSeeds().forEach(handle::removeUrlSeed)
    handle.addUrlSeed(local)
    Log.d(TAG, "Public webseed configured: ${handle.urlSeeds().size} URLs")
  }

  private fun getLiveHandle(hash: String): TorrentHandle? {
    if (stopping || hash in removedHashes) return null
    val sha1 = runCatching { Sha1Hash.parseHex(hash) }.getOrNull()
    if (sha1 != null) {
      val live = runCatching { session.find(sha1) }.getOrNull()
      if (live != null && live.isValid) {
        handles[hash] = live
        return live
      }
    }
    return handles[hash]?.takeIf { it.isValid }
  }

  private suspend fun ensureReady() {
    check(!stopping) { "Torrent engine has stopped." }
    if (ready.get()) return
    repeat(100) {
      check(!stopping) { "Torrent engine has stopped." }
      if (ready.get()) return
      delay(100)
    }
    error(errors[SESSION_KEY] ?: "Torrent engine is not running.")
  }

  // ---------------------------------------------------------------------------------------------
  // Streaming
  // ---------------------------------------------------------------------------------------------

  /** Creates (or reuses) the lease for a file and starts prioritizing its data. */
  suspend fun prepareStream(hash: String, fileIndex: Int): StreamSession {
    var prepared: StreamSession? = null
    try {
      return withContext(Dispatchers.IO) {
        streamLock.withLock { prepareStreamLocked(hash, fileIndex).also { prepared = it } }
      }
    } catch (cancelled: CancellationException) {
      withContext(NonCancellable) { prepared?.let { abandonPreparation(it) } }
      throw cancelled
    }
  }

  /** Never close another request's stream, nor one already acquired by playback/analysis. */
  suspend fun abandonPreparation(stream: StreamSession) = withContext(Dispatchers.IO) {
    streamLock.withLock {
      if (activeStream === stream && stream.referenceCount == 0) {
        activeStream = null
        selectedStreamKey = null
        stream.close(calculateEffectivePriority(stream.infoHash, stream.fileIndex))
      }
    }
  }

  private fun prepareStreamLocked(hash: String, fileIndex: Int): StreamSession = synchronized(metadataLock) {
    val handle = getLiveHandle(hash) ?: error("Torrent not found.")
    val info = handle.torrentFile() ?: error("Metadata is not available yet.")
    val storage = info.files()
    require(fileIndex in 0 until storage.numFiles()) { "Unknown file." }

    val size = storage.fileSize(fileIndex)
    require(size > 0L) { "This file is empty." }
    val file = File(handle.savePath(), storage.filePath(fileIndex))
    file.parentFile?.mkdirs()
    if (!file.exists() || file.length() < size) {
      RandomAccessFile(file, "rw").use { it.setLength(size) }
    }

    val stream = StreamSession(hash, handle, info, fileIndex, file)
    streamIdleJob?.cancel()
    streamIdleJob = null
    val prevStream = activeStream
    activeStream = null
    if (prevStream != null && !prevStream.isClosed) {
      val restorePriority = calculateEffectivePriority(prevStream.infoHash, prevStream.fileIndex)
      prevStream.close(restorePriority)
    }
    activeStream = stream
    selectedStreamKey = hash to fileIndex
    stream.start()
    Log.d(TAG, "Prepared stream $hash/$fileIndex: ${stream.name}, $size bytes")
    return stream
  }

  /** Used by the HTTP server: reuses the prepared lease when it matches. */
  suspend fun acquireStream(hash: String, fileIndex: Int): StreamSession =
    withContext(Dispatchers.IO) {
      streamLock.withLock {
        streamIdleJob?.cancel()
        streamIdleJob = null
        val current = activeStream
        if (current != null && !current.isClosed && current.infoHash == hash && current.fileIndex == fileIndex) {
          current.retain()
          current
        } else {
          check(selectedStreamKey == (hash to fileIndex)) { "This audio request is no longer active. Start the selected track again." }
          prepareStreamLocked(hash, fileIndex).also { it.retain() }
        }
      }
    }

  fun calculateEffectivePriority(hash: String, fileIndex: Int): Priority {
    val isStreaming = activeStream?.let { it.infoHash == hash && it.fileIndex == fileIndex && !it.isClosed } ?: false
    if (isStreaming) return Priority.TOP_PRIORITY
    val isWanted = database.isFileWanted(hash, fileIndex)
    return if (isWanted) Priority.DEFAULT else Priority.IGNORE
  }

  /**
   * Analysis borrows the matching active stream lease without altering piece deadlines.
   * For fully downloaded offline files, falls back to direct read-only disk access even while paused.
   */
  suspend fun analysisDataSource(hash: String, fileIndex: Int): android.media.MediaDataSource = withContext(Dispatchers.IO) {
    val active = streamLock.withLock {
      val current = activeStream
      if (current != null && !current.isClosed && current.infoHash == hash && current.fileIndex == fileIndex) {
        current.retain()
        current
      } else null
    }
    if (active != null) {
      return@withContext object : android.media.MediaDataSource(), com.example.audiotorrent.data.lyrics.BufferAwareMediaDataSource {
        private val input = RandomAccessFile(active.file, "r")
        private var closed = false
        @Volatile override var waitingForBuffer: Boolean = false
          private set
        @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
          if (closed || active.isClosed) throw java.io.IOException("Audio analysis was cancelled.")
          if (position >= active.fileSize) return -1
          if (size == 0) return 0
          val count = minOf(size.toLong(), active.fileSize - position, 64 * 1024L).toInt()
          try {
            kotlinx.coroutines.runBlocking { active.awaitRange(position, position + count - 1, 2_000) }
            input.seek(position); input.readFully(buffer, offset, count)
            return count
          } catch (error: Exception) {
            if (!closed && !active.isClosed) waitingForBuffer = true
            throw java.io.IOException("Waiting for verified audio data. Playback can continue.", error)
          }
        }
        override fun getSize() = active.fileSize
        @Synchronized override fun close() {
          if (!closed) {
            closed = true
            input.close()
            kotlinx.coroutines.runBlocking { releaseStream(active) }
          }
        }
      }
    }

    val offlineFile = synchronized(metadataLock) {
      if (stopping || hash in removedHashes) null
      else {
        val handle = getLiveHandle(hash)
        val info = handle?.let { runCatching { it.torrentFile() }.getOrNull() }
        val storage = info?.files()
        if (handle != null && info != null && storage != null && fileIndex in 0 until storage.numFiles()) {
          val size = storage.fileSize(fileIndex)
          val progress = runCatching { handle.fileProgress() }.getOrDefault(LongArray(0))
          val candidate = File(handle.savePath(), storage.filePath(fileIndex))
          if (size > 0L && progress.getOrElse(fileIndex) { 0L } >= size && candidate.isFile && candidate.length() >= size) {
            candidate to size
          } else null
        } else null
      }
    }
    if (offlineFile != null) {
      val (file, fileSize) = offlineFile
      return@withContext object : android.media.MediaDataSource() {
        private val input = RandomAccessFile(file, "r")
        private var closed = false
        @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
          if (closed) throw java.io.IOException("Audio analysis was cancelled.")
          if (position >= fileSize) return -1
          if (size == 0) return 0
          val count = minOf(size.toLong(), fileSize - position, 64 * 1024L).toInt()
          input.seek(position)
          input.readFully(buffer, offset, count)
          return count
        }
        override fun getSize() = fileSize
        @Synchronized override fun close() {
          if (!closed) {
            closed = true
            input.close()
          }
        }
      }
    }

    error("Start this audio track before preparing read-along.")
  }

  suspend fun releaseStream(stream: StreamSession) {
    streamLock.withLock {
      if (stream.release() > 0 || activeStream !== stream) return@withLock
      // Stream is idle. Grace period: keep piece priorities for 60s to avoid churning swarm on pause
      streamIdleJob?.cancel()
      streamIdleJob = scope.launch(Dispatchers.IO) {
        delay(streamIdleTimeoutMs)
        streamLock.withLock {
          if (activeStream === stream && !stream.isClosed) {
            activeStream = null
            val restorePriority = calculateEffectivePriority(stream.infoHash, stream.fileIndex)
            stream.close(restorePriority)
            Log.d(TAG, "Idle stream lease closed for ${stream.name} (restored priority: $restorePriority)")
          }
        }
      }
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Offline Downloads & Management
  // ---------------------------------------------------------------------------------------------

  fun hasSufficientDiskSpace(requiredBytes: Long = 50L * 1024 * 1024): Boolean =
    saveDir.freeSpace > requiredBytes + MIN_FREE_DISK_BUFFER_BYTES

  fun setFileDownloadWanted(hash: String, fileIndex: Int, wanted: Boolean): Unit = synchronized(metadataLock) {
    if (wanted && !hasSufficientDiskSpace()) {
      Log.w(TAG, "Cannot start download: low disk space (${saveDir.freeSpace / 1024 / 1024} MB available)")
      return
    }
    val handle = getLiveHandle(hash) ?: return
    database.saveFileWanted(hash, fileIndex, wanted)
    // Preserve TOP_PRIORITY on the currently playing stream so offline toggles never stall or kill playback.
    handle.filePriority(fileIndex, calculateEffectivePriority(hash, fileIndex))
    fileListDirty.set(true)
    stateDirty.set(true)
    refresh(logStats = true)
  }

  fun setFilesDownloadWanted(hash: String, fileIndices: Set<Int>, wanted: Boolean): Unit = synchronized(metadataLock) {
    if (fileIndices.isEmpty()) return
    if (wanted && !hasSufficientDiskSpace()) {
      Log.w(TAG, "Cannot start download: low disk space (${saveDir.freeSpace / 1024 / 1024} MB available)")
      return
    }
    val handle = getLiveHandle(hash) ?: return
    val info = handle.torrentFile() ?: return
    val count = info.numFiles()
    var changed = false
    for (idx in fileIndices) {
      if (idx in 0 until count) {
        database.saveFileWanted(hash, idx, wanted)
        handle.filePriority(idx, calculateEffectivePriority(hash, idx))
        changed = true
      }
    }
    if (changed) {
      fileListDirty.set(true)
      stateDirty.set(true)
      refresh(logStats = true)
    }
  }

  fun setTorrentDownloadWanted(hash: String, wanted: Boolean): Unit = synchronized(metadataLock) {
    if (wanted && !hasSufficientDiskSpace()) {
      Log.w(TAG, "Cannot start torrent download: low disk space (${saveDir.freeSpace / 1024 / 1024} MB available)")
      return
    }
    val handle = getLiveHandle(hash) ?: return
    val info = handle.torrentFile() ?: return
    val count = info.numFiles()
    val catalogIndices = catalogMetadata.book(hash)?.chapters?.map { it.fileIndex }?.toSet()
    val hasAnyAudio = (0 until count).any { isAudioFile(info.files().filePath(it)) }
    for (i in 0 until count) {
      val isAudio = isAudioFile(info.files().filePath(i))
      val include = if (hasAnyAudio) {
        isAudio && (catalogIndices == null || i in catalogIndices)
      } else {
        true
      }
      if (include) {
        database.saveFileWanted(hash, i, wanted)
        handle.filePriority(i, calculateEffectivePriority(hash, i))
      }
    }
    fileListDirty.set(true)
    stateDirty.set(true)
    refresh(logStats = true)
  }

  /**
   * Resolves a verified, fully downloaded local file inside a torrent, enforcing canonical path
   * containment inside the torrent save directory so untrusted metadata cannot escape storage.
   */
  fun resolveLocalFile(hash: String, fileIndex: Int): Result<File> = synchronized(metadataLock) {
    runCatching {
      check(!stopping && hash !in removedHashes) { "Torrent is no longer available." }
      val handle = getLiveHandle(hash) ?: error("Torrent not found.")
      val info = handle.torrentFile() ?: error("Torrent metadata is not available yet.")
      val storage = info.files()
      require(fileIndex in 0 until storage.numFiles()) { "File was not found in this torrent." }

      val size = storage.fileSize(fileIndex)
      require(size > 0L) { "This file is empty." }

      val progress = runCatching { handle.fileProgress() }.getOrDefault(LongArray(0))
      val downloaded = progress.getOrElse(fileIndex) { 0L }
      if (downloaded < size) {
        val pct = ((downloaded.toFloat() / size.toFloat()) * 100f).toInt().coerceIn(0, 99)
        error(
          if (downloaded <= 0L) "Download this file first before opening it."
          else "File is still downloading ($pct%). Wait until it finishes before opening."
        )
      }

      val savePath = runCatching { handle.savePath() }.getOrNull()
        ?: error("Torrent storage path is unavailable.")
      val root = File(savePath).canonicalFile
      val rootPrefix = root.path + File.separator
      val target = File(root, storage.filePath(fileIndex)).canonicalFile
      check(target.path.startsWith(rootPrefix)) { "Blocked unsafe file path in torrent metadata." }
      check(target.isFile && target.length() >= size) {
        "Downloaded file is missing from storage. Try downloading it again."
      }
      target
    }
  }

  fun findCompanionTextFile(hash: String): Pair<Int, String>? = synchronized(metadataLock) {
    val handle = getLiveHandle(hash) ?: return null
    val info = handle.torrentFile() ?: return null
    val count = info.numFiles()
    for (i in 0 until count) {
      val name = info.files().fileName(i).lowercase()
      if (name.endsWith(".lrc") || name.endsWith(".srt") || name.endsWith(".epub") || name.endsWith(".txt")) {
        return i to info.files().fileName(i)
      }
    }
    return null
  }

  /**
   * Deletes local downloaded data for specific files inside a torrent while keeping the torrent
   * entry, metadata, sibling files, resume positions, and read-along sync data intact.
   *
   * Sets target files to [Priority.IGNORE] before flushing, unlinking, and triggering
   * [TorrentHandle.forceRecheck] so libtorrent's piece bitfield and progress stay accurate
   * and any shared boundary pieces for wanted sibling files are stored in `.parts` safely.
   */
  suspend fun deleteLocalFiles(hash: String, fileIndices: Set<Int>): Result<Long> = withContext(Dispatchers.IO) {
    addLock.withLock {
      runCatching {
        require(fileIndices.isNotEmpty()) { "Select at least one file to delete." }
        val (savePath, relPaths) = streamLock.withLock {
          val active = activeStream
          if (active != null && active.infoHash == hash && active.fileIndex in fileIndices) {
            streamIdleJob?.cancel()
            streamIdleJob = null
            activeStream = null
            if (selectedStreamKey?.first == hash && selectedStreamKey?.second in fileIndices) {
              selectedStreamKey = null
            }
            active.close(Priority.IGNORE)
          }
          synchronized(metadataLock) {
            val handle = getLiveHandle(hash) ?: error("Torrent not found.")
            val info = handle.torrentFile() ?: error("Metadata is not available yet.")
            val storage = info.files()
            val numFiles = storage.numFiles()
            val validIndices = fileIndices.filter { it in 0 until numFiles }
            require(validIndices.isNotEmpty()) { "Selected file was not found in this torrent." }
            for (idx in validIndices) {
              handle.filePriority(idx, Priority.IGNORE)
              database.saveFileWanted(hash, idx, false)
            }
            runCatching { handle.pause() }
            runCatching { handle.flushCache() }
            val path = runCatching { handle.savePath() }.getOrNull()
              ?: error("Torrent storage path is unavailable.")
            val targets = validIndices.map { storage.filePath(it) }
            path to targets
          }
        }

        // Allow libtorrent's disk I/O thread to finish flushing and release file descriptors.
        delay(150L)

        var freedBytes = 0L
        val root = File(savePath).canonicalFile
        val rootPrefix = root.path + File.separator
        for (relPath in relPaths) {
          val target = File(root, relPath).canonicalFile
          if (!target.path.startsWith(rootPrefix)) continue
          if (target.isFile) {
            val len = target.length().coerceAtLeast(0L)
            if (target.delete()) {
              freedBytes += len
            } else if (target.exists()) {
              error("Could not delete ${target.name} from storage.")
            }
          }
          var parent = target.parentFile
          while (parent != null && parent != root && parent.path.startsWith(rootPrefix) &&
            parent.isDirectory && (parent.listFiles()?.isEmpty() == true)
          ) {
            if (!parent.delete()) break
            parent = parent.parentFile
          }
        }

        synchronized(metadataLock) {
          val handle = getLiveHandle(hash)
          if (handle != null && handle.isValid) {
            errors.remove(hash)
            runCatching { handle.forceRecheck() }
            runCatching { handle.resume() }
          }
        }
        prevRawDoneByHash.remove(hash)
        fileListDirty.set(true)
        stateDirty.set(true)
        refresh(logStats = true)
        freedBytes
      }
    }
  }

  suspend fun removeTorrent(hash: String, deleteFiles: Boolean) = withContext(Dispatchers.IO) {
    addLock.withLock {
      val (savePath, paths) = streamLock.withLock {
        if (activeStream?.infoHash == hash) {
          activeStream?.close()
          activeStream = null
        }
        synchronized(metadataLock) {
          removedHashes.add(hash)
          fileMetaCache.remove(hash)
          prevRawDoneByHash.remove(hash)
          val handle = handles.remove(hash)
          val info = handle?.let { runCatching { it.torrentFile() }.getOrNull() }
          val savePath = handle?.let { runCatching { it.savePath() }.getOrNull() }
          val paths = if (deleteFiles && info != null) {
            val storage = info.files()
            (0 until storage.numFiles()).map { storage.filePath(it) }
          } else emptyList()
          if (handle != null && handle.isValid) runCatching { session.remove(handle) }
          savePath to paths
        }
      }
      database.deleteTorrent(hash)
      catalogMetadata.remove(hash)
      publicWebseeds.remove(hash)

      if (deleteFiles && savePath != null) {
        val root = File(savePath)
        for (relPath in paths) {
          val file = File(root, relPath)
          runCatching { file.delete() }
          var parent = file.parentFile
          while (parent != null && parent != root && (parent.listFiles()?.isEmpty() == true)) {
            parent.delete()
            parent = parent.parentFile
          }
        }
      }

      errors.remove(hash)
      stateDirty.set(true)
      refresh(logStats = true)
    }
  }

  fun find(hash: String): TorrentUi? = _torrents.value.firstOrNull { it.infoHash == hash }

  fun shutdown() {
    refreshSignals.close()
    scope.cancel()
    synchronized(metadataLock) {
      if (stopping) return
      stopping = true
      activeStream?.close()
      activeStream = null
      handles.clear()
      fileMetaCache.clear()
    }
    publicWebseeds.close()
    // stop() joins the alert thread, which also uses metadataLock.
    runCatching { session.stop() }
  }

  // ---------------------------------------------------------------------------------------------
  // State
  // ---------------------------------------------------------------------------------------------

  private fun refresh(logStats: Boolean = false): Unit = synchronized(metadataLock) {
    if (stopping) return
    val forceFileRefresh = fileListDirty.getAndSet(false)
    val previousByHash = _torrents.value.associateBy { it.infoHash }
    val list = ArrayList<TorrentUi>(handles.size)
    val currentHashes = HashSet(handles.keys)
    var anyChanged = currentHashes.size != previousByHash.size
    for (hash in currentHashes) {
      try {
        val handle = getLiveHandle(hash) ?: continue
        if (!handle.isValid) continue

        val prev = previousByHash[hash]
        val status = handle.status(true)
        val info = handle.torrentFile()
        val rawDone = status.totalDone()
        val state = stateLabel(status.state())
        val catalogBook = catalogMetadata.book(hash)
        val canReusePrevFiles = !forceFileRefresh &&
          prev != null &&
          prev.hasMetadata &&
          info != null &&
          prev.files.isNotEmpty() &&
          prev.state == state &&
          prev.catalogBook == catalogBook &&
          prevRawDoneByHash[hash] == rawDone
        val files = if (canReusePrevFiles) {
          prev.files
        } else {
          val freshFiles = if (info != null) readFiles(hash, handle, info) else emptyList()
          prevRawDoneByHash[hash] = rawDone
          if (prev != null && prev.files == freshFiles) prev.files else freshFiles
        }
        val chapterIndices = catalogBook?.chapters?.map { it.fileIndex }?.toSet()
        val selectedFiles = if (chapterIndices != null) files.filter { it.index in chapterIndices } else emptyList()
        val catalogTotal = selectedFiles.sumOf { it.size }
        val catalogDone = selectedFiles.sumOf { it.downloadedBytes }
        val name = catalogBook?.title?.takeIf { it.isNotBlank() }
          ?: info?.name()?.takeIf { it.isNotBlank() }
            ?: status.name().takeIf { it.isNotBlank() }
            ?: hash

        val peers = status.numPeers()
        val seeds = status.numSeeds()
        val downRate = status.downloadRate().toLong()
        val progress = if (catalogTotal > 0) (catalogDone.toFloat() / catalogTotal).coerceIn(0f, 1f) else status.progress().coerceIn(0f, 1f)
        val totalBytes = if (catalogBook != null) catalogTotal else info?.totalSize() ?: status.total()
        val doneBytes = if (catalogBook != null) catalogDone else rawDone
        val hasMetadata = info != null
        val error = errors[hash]
        val coverUrl = coverCache[hash] ?: database.getTorrent(hash)?.coverUrl?.also { coverCache[hash] = it }
        val catalogTitle = catalogMetadata.title(hash)

        if (logStats) {
          Log.d(TAG, "Torrent '$name': peers=$peers, seeds=$seeds, downRate=${downRate / 1024} KB/s, progress=${(status.progress() * 100).toInt()}%")
        }

        if (
          prev != null &&
          prev.name == name &&
          prev.state == state &&
          prev.progress == progress &&
          prev.downloadRate == downRate &&
          prev.uploadRate == 0L &&
          prev.peers == peers &&
          prev.seeds == seeds &&
          prev.totalBytes == totalBytes &&
          prev.doneBytes == doneBytes &&
          prev.hasMetadata == hasMetadata &&
          prev.files === files &&
          prev.error == error &&
          prev.coverUrl == coverUrl &&
          prev.catalogTitle == catalogTitle &&
          prev.catalogBook == catalogBook
        ) {
          list.add(prev)
        } else {
          anyChanged = true
          list.add(
            TorrentUi(
              infoHash = hash,
              name = name,
              state = state,
              progress = progress,
              downloadRate = downRate,
              uploadRate = 0L,
              peers = peers,
              seeds = seeds,
              totalBytes = totalBytes,
              doneBytes = doneBytes,
              hasMetadata = hasMetadata,
              files = files,
              error = error,
              coverUrl = coverUrl,
              catalogTitle = catalogTitle,
              catalogBook = catalogBook,
            )
          )
        }
      } catch (t: Throwable) {
        Log.w(TAG, "Error refreshing torrent $hash", t)
      }
    }
    if (anyChanged || list.size != _torrents.value.size) {
      _torrents.value = list.sortedBy { it.name.lowercase() }
    }
  }

  private fun readFiles(hash: String, handle: TorrentHandle, info: TorrentInfo): List<AudioFile> {
    val metas = fileMetaCache.getOrPut(hash) {
      val storage = info.files()
      val count = storage.numFiles()
      List(count) { index ->
        val path = storage.filePath(index)
        CachedFileMeta(
          index = index,
          path = path,
          name = storage.fileName(index),
          size = storage.fileSize(index),
          isAudio = isAudioFile(path),
        )
      }
    }
    val progress = runCatching { handle.fileProgress() }.getOrDefault(LongArray(0))
    val wantedMap = database.getFilePriorities(hash)
    val playbackStates = database.getAllPlaybackStates(hash)
    return metas.map { meta ->
      val pb = playbackStates[meta.index]
      AudioFile(
        index = meta.index,
        path = meta.path,
        name = meta.name,
        size = meta.size,
        downloadedBytes = progress.getOrElse(meta.index) { 0L },
        isAudio = meta.isAudio,
        isWanted = wantedMap[meta.index] == true,
        savedPositionMs = pb?.positionMs ?: 0L,
        savedDurationMs = pb?.durationMs ?: 0L,
        isPlayed = pb?.completed == true,
      )
    }
  }

  private fun stateLabel(state: TorrentStatus.State): String =
    when (state) {
      TorrentStatus.State.DOWNLOADING_METADATA -> "Fetching metadata"
      TorrentStatus.State.DOWNLOADING -> "Downloading"
      TorrentStatus.State.FINISHED -> "Finished"
      TorrentStatus.State.SEEDING -> "Seeding"
      TorrentStatus.State.CHECKING_FILES -> "Checking files"
      TorrentStatus.State.CHECKING_RESUME_DATA -> "Checking"
      TorrentStatus.State.UNKNOWN -> "Idle"
    }

  // ---------------------------------------------------------------------------------------------
  // Alerts
  // ---------------------------------------------------------------------------------------------

  override fun types(): IntArray =
    intArrayOf(
      AlertType.ADD_TORRENT.swig(),
      AlertType.METADATA_RECEIVED.swig(),
      AlertType.METADATA_FAILED.swig(),
      AlertType.TORRENT_CHECKED.swig(),
      AlertType.TORRENT_ERROR.swig(),
      AlertType.FILE_ERROR.swig(),
      AlertType.TORRENT_FINISHED.swig(),
      AlertType.URL_SEED.swig(),
    )

  override fun alert(alert: Alert<*>) {
    synchronized(metadataLock) {
      if (stopping) return
      try {
        when (alert.type()) {
          AlertType.URL_SEED -> {
            val seed = alert as? UrlSeedAlert ?: return
            val host = runCatching { java.net.URI(seed.serverUrl()).host }.getOrNull().orEmpty()
            Log.w(TAG, "Webseed $host failed: ${seed.error().message}")
          }
          AlertType.ADD_TORRENT -> {
            val alertHandle = (alert as? TorrentAlert<*>)?.handle() ?: return
            val sha1 = runCatching { alertHandle.infoHash() }.getOrNull() ?: return
            val hash = sha1.toHex().lowercase()
            if (hash in removedHashes) return
            if (hash in inspectingMagnets && !handles.containsKey(hash)) return
            val live = runCatching { session.find(sha1) }.getOrNull()
            if (live != null && live.isValid) {
              handles[hash] = live
              fileListDirty.set(true)
            }
          }
          AlertType.METADATA_RECEIVED -> {
            val handle = (alert as? MetadataReceivedAlert)?.handle()
            if (handle != null && handle.isValid) {
              val hash = handle.infoHash().toHex().lowercase()
              if (hash in removedHashes) return
              if (hash in inspectingMagnets && !handles.containsKey(hash)) return
              fileMetaCache.remove(hash)
              prevRawDoneByHash.remove(hash)
              fileListDirty.set(true)
              val info = handle.torrentFile()
              if (info != null) {
                database.updateTorrentName(hash, info.name())
              }
            }
          }
          AlertType.METADATA_FAILED -> {
            val handle = (alert as? TorrentAlert<*>)?.handle()
            if (handle != null) {
              val hash = handle.infoHash().toHex().lowercase()
              if (hash in inspectingMagnets && !handles.containsKey(hash)) return
              errors[hash] = "Metadata download failed."
            }
          }
          AlertType.TORRENT_CHECKED -> {
            val handle = (alert as? TorrentAlert<*>)?.handle()
            if (handle != null) {
              val hash = handle.infoHash().toHex().lowercase()
              errors.remove(hash)
              prevRawDoneByHash.remove(hash)
              fileListDirty.set(true)
            }
          }
          AlertType.TORRENT_ERROR,
          AlertType.FILE_ERROR -> {
            val handle = (alert as? TorrentAlert<*>)?.handle()
            if (handle != null) {
              val hash = handle.infoHash().toHex().lowercase()
              if (hash in inspectingMagnets && !handles.containsKey(hash)) return
              errors[hash] = alert.message()
            }
          }
          else -> Unit
        }
      } catch (_: Throwable) {
        // Never let alert handling kill libtorrent's alert thread.
      }
      stateDirty.set(true)
      refreshSignals.trySend(Unit)
    }
  }

  internal companion object {
    private const val TAG = "AudioTorrentEngine"
    private const val SESSION_KEY = "__session__"
    private const val MAGNET_TIMEOUT_SECONDS = 45
    private const val MIN_FREE_DISK_BUFFER_BYTES = 500L * 1024 * 1024
    private val BTIH_HEX_REGEX = Regex("(?i)xt=urn:btih:([a-f0-9]{40})(?:&|$)")
    private val BTIH_BASE32_REGEX = Regex("(?i)xt=urn:btih:([a-z2-7]{32})(?:&|$)")

    internal fun extractMagnetInfoHash(uri: String): String? {
      BTIH_HEX_REGEX.find(uri)?.let { return it.groupValues[1].lowercase() }
      val b32 = BTIH_BASE32_REGEX.find(uri)?.groupValues?.get(1)?.uppercase() ?: return null
      val bytes = decodeBase32(b32) ?: return null
      if (bytes.size != 20) return null
      return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun decodeBase32(input: String): ByteArray? {
      val out = java.io.ByteArrayOutputStream(20)
      var buffer = 0
      var bitsLeft = 0
      for (ch in input) {
        val value = when (ch) {
          in 'A'..'Z' -> ch - 'A'
          in '2'..'7' -> ch - '2' + 26
          else -> return null
        }
        buffer = (buffer shl 5) or value
        bitsLeft += 5
        if (bitsLeft >= 8) {
          bitsLeft -= 8
          out.write((buffer ushr bitsLeft) and 0xFF)
        }
      }
      return out.toByteArray()
    }
  }
}
