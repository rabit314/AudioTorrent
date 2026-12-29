package com.example.audiotorrent.torrent

import android.util.Log
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.PreviewFile
import com.example.audiotorrent.data.SavedTorrent
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.isAudioFile
import com.example.audiotorrent.desktop.DesktopPaths
import com.example.audiotorrent.stream.StreamSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.TorrentAlert
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class TorrentEngine(
  val database: TorrentDatabase,
  private val catalogMetadata: BookCatalogMetadata,
  private val streamIdleTimeoutMs: Long = 60_000L,
  private val publicWebseeds: PublicWebseedBridge = PublicWebseedBridge(),
) : AlertListener {
  private data class CachedFileMeta(val index: Int, val path: String, val name: String, val size: Long, val isAudio: Boolean)

  private val session = SessionManager(false)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val saveDir = DesktopPaths.torrentsDir
  private val magnetTempDir = DesktopPaths.magnetTempDir

  private val fileMetaCache = ConcurrentHashMap<String, List<CachedFileMeta>>()
  private val removedHashes = ConcurrentHashMap.newKeySet<String>()
  private val inspectingMagnets = ConcurrentHashMap.newKeySet<String>()
  private val errors = ConcurrentHashMap<String, String>()
  private val ready = AtomicBoolean(false)
  private val refreshSignals = Channel<Unit>(Channel.CONFLATED)
  private val addLock = Mutex()
  private val streamLock = Mutex()
  // All libtorrent4j native handle lookups/reads/removals synchronize here to prevent SWIG use-after-free.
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
        while (refreshSignals.tryReceive().isSuccess) Unit
        refresh()
      }
    }
    scope.launch {
      while (isActive && !stopping) {
        val current = _torrents.value
        val active = current.any { !it.hasMetadata || it.downloadRate > 0L || it.state == "Restoring…" }
        delay(if (active) 1200L else 4500L)
        refresh()
      }
    }
  }

  private suspend fun runSession() {
    try {
      val settings = SettingsPack.defaultSettings().apply {
        connectionsLimit(120)
        activeDownloads(4)
        activeSeeds(2)
        setEnableDht(true)
        setEnableLsd(true)
        setMaxMetadataSize(16 * 1024 * 1024)
      }
      session.addListener(this)
      session.start(SessionParams(settings))
      ready.set(true)
      Log.i(TAG, "libtorrent4j session started; saveDir=${saveDir.absolutePath}")
      restoreSavedTorrents()
    } catch (t: Throwable) {
      Log.e(TAG, "Failed to start libtorrent4j session", t)
      errors["engine"] = t.message ?: "Torrent engine failed to start."
    }
  }

  private suspend fun awaitReady() {
    val deadline = System.currentTimeMillis() + 20_000L
    while (!ready.get() && !stopping && System.currentTimeMillis() < deadline) {
      delay(100)
    }
    check(ready.get()) { errors["engine"] ?: "Torrent engine is not ready." }
  }

  private suspend fun restoreSavedTorrents() {
    val saved = database.getAllTorrents().filterNot { it.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) }
    for (item in saved) {
      if (stopping) break
      runCatching {
        if (item.torrentBytes != null && item.torrentBytes.isNotEmpty()) {
          addTorrentBytesInternal(item.torrentBytes, item.coverUrl, saveToDb = false)
        } else if (!item.magnetUri.isNullOrBlank()) {
          addMagnetInternal(item.magnetUri, item.coverUrl, saveToDb = false)
        }
      }.onFailure { Log.w(TAG, "Restore skipped for ${item.infoHash}: ${it.message}") }
    }
    refresh()
  }

  /**
   * Incrementally loads newly imported torrents (and overlapping torrents whose `.torrent` bytes
   * were backfilled) from SQLite with every file set to [Priority.IGNORE] (stream-ready, zero
   * auto-download) while preserving existing wanted flags for overlapping books.
   */
  suspend fun reloadImportedTorrents(
    hashesToReload: Set<String>,
    updatedCoverUrls: Map<String, String>,
    updatedCatalogHashes: Set<String> = emptySet(),
  ) = withContext(Dispatchers.IO) {
    if (hashesToReload.isEmpty() && updatedCatalogHashes.isEmpty()) {
      if (updatedCoverUrls.isNotEmpty()) refresh()
      return@withContext
    }
    runCatching { awaitReady() }.onFailure {
      Log.w(TAG, "Torrent session not ready for imported reload: ${it.message}")
      return@withContext
    }
    for (rawHash in hashesToReload) {
      val hash = rawHash.lowercase()
      if (hash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) || stopping) continue
      removedHashes.remove(hash)
      fileMetaCache.remove(hash)
      errors.remove(hash)
      val item = database.getTorrent(hash) ?: continue
      runCatching {
        if (item.torrentBytes != null && item.torrentBytes.isNotEmpty()) {
          val info = TorrentInfo.bdecode(item.torrentBytes)
          val actualHash = info.infoHash().toHex().lowercase()
          if (actualHash != hash) {
            Log.w(TAG, "Skipped mismatched .torrent blob for $hash (got $actualHash)")
            return@runCatching
          }
          val existing = findHandle(hash)
          if (existing != null) {
            val hasMeta = synchronized(metadataLock) {
              runCatching { existing.isValid && existing.torrentFile() != null }.getOrDefault(false)
            }
            if (hasMeta) {
              catalogMetadata.book(hash)?.let { attachPublicWebseeds(hash, it) }
              return@runCatching
            }
            // Replace stale metadata-less magnet handle with the backfilled .torrent bytes.
            synchronized(metadataLock) {
              runCatching { if (existing.isValid) session.remove(existing) }
            }
          }
          addTorrentBytesInternal(item.torrentBytes, item.coverUrl, saveToDb = false)
        } else if (!item.magnetUri.isNullOrBlank()) {
          if (findHandle(hash) == null) {
            addMagnetInternal(item.magnetUri, item.coverUrl, saveToDb = false)
          }
        }
      }.onFailure { Log.w(TAG, "Imported torrent reload skipped for $hash: ${it.message}") }
    }
    for (rawHash in updatedCatalogHashes) {
      val hash = rawHash.lowercase()
      if (hash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) || hash in hashesToReload || stopping) continue
      if (findHandle(hash) != null) {
        catalogMetadata.book(hash)?.let { attachPublicWebseeds(hash, it) }
      }
    }
    refresh()
  }

  suspend fun inspectTorrentBytes(
    bytes: ByteArray,
    sourceLabel: String = "Torrent file",
    coverUrl: String? = null,
    titleHint: String? = null,
    magnetUri: String? = null,
  ): Result<TorrentPreview> = withContext(Dispatchers.IO) {
    runCatching {
      val info = TorrentInfo.bdecode(bytes)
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
  ): Result<TorrentPreview> = withContext(Dispatchers.IO) {
    runCatching {
      awaitReady()
      val trimmed = uri.trim()
      require(trimmed.startsWith("magnet:", ignoreCase = true)) {
        "That doesn't look like a magnet link."
      }
      val inspectHash = extractInfoHash(trimmed)
      if (inspectHash != null) inspectingMagnets.add(inspectHash)
      try {
        val bytes = session.fetchMagnet(trimmed, MAGNET_TIMEOUT_SECONDS, magnetTempDir)
          ?: error("Couldn't fetch metadata. The swarm may be empty or the link may be dead.")
        val info = TorrentInfo.bdecode(bytes)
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
  ): TorrentPreview {
    val storage = info.files()
    val count = storage.numFiles()
    val files = List(count) { idx ->
      val path = storage.filePath(idx).replace('\\', '/')
      PreviewFile(
        index = idx,
        path = path,
        name = storage.fileName(idx),
        sizeBytes = storage.fileSize(idx),
        isAudio = isAudioFile(path),
      )
    }
    return TorrentPreview(
      title = titleHint?.takeIf { it.isNotBlank() } ?: info.name().ifBlank { info.infoHash().toHex().lowercase() },
      infoHash = info.infoHash().toHex().lowercase(),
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
    runCatching {
      awaitReady()
      val ti = TorrentInfo.bdecode(bytes)
      val hash = ti.infoHash().toHex().lowercase()
      val resolvedName = catalogTitle?.takeIf { it.isNotBlank() } ?: ti.name()
      val resolvedBook = catalogBook?.resolve((0 until ti.numFiles()).map { it to ti.files().filePath(it) })
      val existingCover = database.getTorrent(hash)?.coverUrl
      val effectiveCover = coverUrl?.takeIf { it.isNotBlank() } ?: existingCover
      database.saveTorrent(
        SavedTorrent(
          infoHash = hash,
          name = resolvedName,
          addedAt = System.currentTimeMillis(),
          magnetUri = magnetUri,
          torrentBytes = bytes,
          coverUrl = effectiveCover,
        )
      )
      if (resolvedBook != null) {
        catalogMetadata.saveBook(hash, resolvedBook)
      } else {
        catalogTitle?.takeIf { it.isNotBlank() }?.let { catalogMetadata.save(hash, it) }
      }
      addTorrentBytesInternal(bytes, effectiveCover, saveToDb = false)
      resolvedBook?.let { attachPublicWebseeds(hash, it) }
      requestRefresh()
      hash
    }
  }

  fun notifyPlaybackStateChanged() {
    requestRefresh()
  }

  suspend fun addMagnet(magnetUri: String, coverUrl: String? = null, catalogBook: com.example.audiotorrent.data.CatalogBook? = null): Result<String> =
    withContext(Dispatchers.IO) {
      runCatching {
        awaitReady()
        val hash = addMagnetInternal(magnetUri.trim(), coverUrl, saveToDb = true)
        catalogBook?.let {
          catalogMetadata.saveBook(hash, it)
          attachPublicWebseeds(hash, it)
        }
        requestRefresh()
        hash
      }
    }

  private suspend fun addMagnetInternal(magnetUri: String, coverUrl: String?, saveToDb: Boolean): String = addLock.withLock {
    val hash = extractInfoHash(magnetUri) ?: error("Invalid magnet link (missing valid info hash).")
    removedHashes.remove(hash)
    val existing = findHandle(hash)
    if (existing != null) {
      if (!coverUrl.isNullOrBlank()) database.updateTorrentCover(hash, coverUrl)
      return@withLock hash
    }
    session.download(magnetUri, saveDir, org.libtorrent4j.swig.torrent_flags_t())
    var wrapped = findHandle(hash)
    var tries = 0
    while (wrapped == null && tries++ < 40) {
      delay(100)
      wrapped = findHandle(hash)
    }
    check(wrapped != null) { "Could not register magnet torrent handle." }
    if (saveToDb) {
      val existingCover = database.getTorrent(hash)?.coverUrl
      val name = extractDisplayName(magnetUri) ?: "Fetching metadata…"
      database.saveTorrent(SavedTorrent(hash, name, System.currentTimeMillis(), magnetUri, null, coverUrl?.takeIf { it.isNotBlank() } ?: existingCover))
    }
    synchronized(metadataLock) {
      if (!stopping && hash !in removedHashes) {
        val live = runCatching { session.find(Sha1Hash.parseHex(hash)) }.getOrNull()
        if (live != null && live.isValid) {
          runCatching { live.resume() }
          runCatching { live.forceReannounce() }
          runCatching { live.forceDHTAnnounce() }
        }
      }
    }
    hash
  }

  suspend fun addTorrentBytes(bytes: ByteArray, coverUrl: String? = null, catalogBook: com.example.audiotorrent.data.CatalogBook? = null): Result<String> =
    withContext(Dispatchers.IO) {
      runCatching {
        awaitReady()
        val ti = TorrentInfo.bdecode(bytes)
        val hash = ti.infoHash().toHex().lowercase()
        val resolvedBook = catalogBook?.resolve((0 until ti.numFiles()).map { it to ti.files().filePath(it) })
        resolvedBook?.let { catalogMetadata.saveBook(hash, it) }
        addTorrentBytesInternal(bytes, coverUrl, saveToDb = true)
        resolvedBook?.let { attachPublicWebseeds(hash, it) }
        requestRefresh()
        hash
      }
    }

  private suspend fun addTorrentBytesInternal(bytes: ByteArray, coverUrl: String?, saveToDb: Boolean): String = addLock.withLock {
    val ti = TorrentInfo.bdecode(bytes)
    val hash = ti.infoHash().toHex().lowercase()
    removedHashes.remove(hash)
    if (findHandle(hash) != null) {
      if (!coverUrl.isNullOrBlank()) database.updateTorrentCover(hash, coverUrl)
      return@withLock hash
    }
    val wantedMap = database.getFilePriorities(hash)
    val priorities = Array(ti.numFiles()) { i ->
      if (wantedMap[i] == true) Priority.DEFAULT else Priority.IGNORE
    }
    session.download(ti, saveDir, null, priorities, null, org.libtorrent4j.swig.torrent_flags_t())
    var handle = findHandle(hash)
    var tries = 0
    while (handle == null && tries++ < 40) {
      delay(100)
      handle = findHandle(hash)
    }
    check(handle != null) { "Could not register torrent handle." }
    val book = catalogMetadata.book(hash)
    if (book != null && book.webSeeds.isNotEmpty()) {
      attachPublicWebseeds(hash, book)
    }
    if (saveToDb) {
      database.saveTorrent(SavedTorrent(hash, ti.name(), System.currentTimeMillis(), null, bytes, coverUrl))
    }
    synchronized(metadataLock) {
      if (!stopping && hash !in removedHashes) {
        val live = runCatching { session.find(Sha1Hash.parseHex(hash)) }.getOrNull()
        if (live != null && live.isValid) runCatching { live.resume() }
      }
    }
    hash
  }

  private fun attachPublicWebseeds(hash: String, book: com.example.audiotorrent.data.CatalogBook) {
    if (book.webSeeds.isEmpty()) return
    val meta = synchronized(metadataLock) {
      if (stopping || hash in removedHashes || !ready.get()) return@synchronized null
      val handle = runCatching { session.find(Sha1Hash.parseHex(hash)) }.getOrNull() ?: return@synchronized null
      if (!handle.isValid) return@synchronized null
      val ti = runCatching { handle.torrentFile() }.getOrNull() ?: return@synchronized null
      val files = ti.files()
      (0 until ti.numFiles()).associate { i -> files.filePath(i).replace('\\', '/') to files.fileSize(i) }
    } ?: return
    runCatching {
      val bridgeUrl = publicWebseeds.register(hash, book.webSeeds, meta)
      synchronized(metadataLock) {
        if (!stopping && hash !in removedHashes && ready.get()) {
          val live = runCatching { session.find(Sha1Hash.parseHex(hash)) }.getOrNull()
          if (live != null && live.isValid) live.addUrlSeed(bridgeUrl)
        }
      }
    }.onFailure { Log.w(TAG, "Public webseed registration failed for $hash: ${it.message}") }
  }

  private fun findHandle(hash: String): TorrentHandle? {
    if (stopping || hash in removedHashes || !ready.get()) return null
    return synchronized(metadataLock) {
      if (stopping || hash in removedHashes || !ready.get()) return@synchronized null
      runCatching {
        val found = session.find(Sha1Hash.parseHex(hash))
        if (found != null && found.isValid) found else null
      }.getOrNull()
    }
  }

  override fun types(): IntArray = intArrayOf(
    AlertType.METADATA_RECEIVED.swig(),
    AlertType.TORRENT_FINISHED.swig(),
    AlertType.TORRENT_CHECKED.swig(),
    AlertType.TORRENT_ERROR.swig(),
    AlertType.ADD_TORRENT.swig(),
  )

  override fun alert(alert: Alert<*>) {
    if (stopping) return
    when (alert.type()) {
      AlertType.METADATA_RECEIVED -> {
        val ta = alert as? MetadataReceivedAlert ?: return
        // NEVER cache ta.handle(): it borrows native alert memory freed right after alert() returns.
        val hash = runCatching { ta.handle().infoHash().toHex().lowercase() }.getOrNull() ?: return
        if (hash in removedHashes || hash in inspectingMagnets) return
        scope.launch { onMetadataReceived(hash) }
      }
      AlertType.TORRENT_ERROR -> {
        val ta = alert as? TorrentAlert<*> ?: return
        val hash = runCatching { ta.handle().infoHash().toHex().lowercase() }.getOrNull() ?: return
        if (hash in inspectingMagnets) return
        errors[hash] = runCatching { ta.message() }.getOrDefault("Torrent error")
        requestRefresh()
      }
      else -> requestRefresh()
    }
  }

  private fun onMetadataReceived(hash: String) {
    if (stopping || hash in removedHashes) return
    val resolvedName = synchronized(metadataLock) {
      if (stopping || hash in removedHashes || !ready.get()) return@synchronized null
      val h = runCatching { session.find(Sha1Hash.parseHex(hash)) }.getOrNull() ?: return@synchronized null
      if (!h.isValid) return@synchronized null
      val ti = runCatching { h.torrentFile() }.getOrNull() ?: return@synchronized null
      val wanted = database.getFilePriorities(hash)
      for (i in 0 until ti.numFiles()) {
        runCatching { h.filePriority(i, if (wanted[i] == true) Priority.DEFAULT else Priority.IGNORE) }
      }
      ti.name()
    } ?: return
    database.updateTorrentName(hash, resolvedName)
    fileMetaCache.remove(hash)
    catalogMetadata.book(hash)?.let { attachPublicWebseeds(hash, it) }
    requestRefresh()
  }

  private fun requestRefresh() {
    refreshSignals.trySend(Unit)
  }

  suspend fun acquireStream(infoHash: String, fileIndex: Int): StreamSession = streamLock.withLock {
    awaitReady()
    val current = activeStream
    if (current != null && !current.isClosed && current.infoHash == infoHash && current.fileIndex == fileIndex) {
      streamIdleJob?.cancel()
      current.retain()
      return@withLock current
    }
    if (current != null && !current.isClosed) {
      val restore = if (database.isFileWanted(current.infoHash, current.fileIndex)) Priority.DEFAULT else Priority.IGNORE
      current.close(restore)
    }
    val handle = findHandle(infoHash) ?: error("Torrent not found.")
    val info = synchronized(metadataLock) {
      if (stopping || !handle.isValid) error("Torrent handle unavailable.")
      handle.torrentFile() ?: error("Torrent metadata is still loading. Try again shortly.")
    }
    val files = info.files()
    require(fileIndex in 0 until info.numFiles()) { "Invalid file index." }
    val relPath = files.filePath(fileIndex).replace('/', File.separatorChar)
    val file = File(saveDir, relPath)
    val sessionObj = StreamSession(infoHash, handle, info, fileIndex, file)
    sessionObj.start()
    sessionObj.retain()
    activeStream = sessionObj
    selectedStreamKey = infoHash to fileIndex
    streamIdleJob?.cancel()
    sessionObj
  }

  fun releaseStream(stream: StreamSession) {
    val remaining = stream.release()
    if (remaining <= 0 && activeStream === stream) {
      streamIdleJob?.cancel()
      streamIdleJob = scope.launch {
        delay(streamIdleTimeoutMs)
        streamLock.withLock {
          if (activeStream === stream && stream.referenceCount <= 0) {
            val restore = if (database.isFileWanted(stream.infoHash, stream.fileIndex)) Priority.DEFAULT else Priority.IGNORE
            stream.close(restore)
            activeStream = null
          }
        }
      }
    }
  }

  fun closeActiveStreamFor(infoHash: String, fileIndices: Set<Int>? = null) {
    val cur = activeStream ?: return
    if (cur.infoHash == infoHash && (fileIndices == null || cur.fileIndex in fileIndices)) {
      streamIdleJob?.cancel()
      val restore = if (database.isFileWanted(cur.infoHash, cur.fileIndex)) Priority.DEFAULT else Priority.IGNORE
      cur.close(restore)
      activeStream = null
      selectedStreamKey = null
    }
  }

  fun localFileIfComplete(infoHash: String, fileIndex: Int): File? {
    val handle = findHandle(infoHash) ?: return null
    return synchronized(metadataLock) {
      if (!handle.isValid) return@synchronized null
      val ti = handle.torrentFile() ?: return@synchronized null
      if (fileIndex !in 0 until ti.numFiles()) return@synchronized null
      val progress = runCatching { handle.fileProgress() }.getOrNull() ?: return@synchronized null
      val size = ti.files().fileSize(fileIndex)
      if (size <= 0L || progress.getOrNull(fileIndex) != size) return@synchronized null
      File(saveDir, ti.files().filePath(fileIndex).replace('/', File.separatorChar)).takeIf { it.isFile }
    }
  }

  /**
   * Resolves a verified, fully downloaded local file inside a torrent, enforcing canonical path
   * containment inside the portable `data/torrents` save directory.
   */
  fun resolveLocalFile(infoHash: String, fileIndex: Int): Result<File> = synchronized(metadataLock) {
    runCatching {
      check(!stopping && infoHash !in removedHashes && ready.get()) { "Torrent is no longer available." }
      val handle = runCatching { session.find(Sha1Hash.parseHex(infoHash)) }.getOrNull()
        ?.takeIf { it.isValid } ?: error("Torrent not found.")
      val ti = runCatching { handle.torrentFile() }.getOrNull()
        ?: error("Torrent metadata is not available yet.")
      val files = ti.files()
      require(fileIndex in 0 until files.numFiles()) { "File was not found in this torrent." }

      val size = files.fileSize(fileIndex)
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

      val root = saveDir.canonicalFile
      val rootPrefix = root.path + File.separator
      val target = File(root, files.filePath(fileIndex).replace('/', File.separatorChar)).canonicalFile
      check(target.path.startsWith(rootPrefix)) { "Blocked unsafe file path in torrent metadata." }
      check(target.isFile && target.length() >= size) {
        "Downloaded file is missing from storage. Try downloading it again."
      }
      target
    }
  }

  fun calculateEffectivePriority(infoHash: String, fileIndex: Int): Priority {
    val isActiveStreamFile = activeStream?.let { !it.isClosed && it.infoHash == infoHash && it.fileIndex == fileIndex } == true
    if (isActiveStreamFile) return Priority.TOP_PRIORITY
    return if (database.isFileWanted(infoHash, fileIndex)) Priority.DEFAULT else Priority.IGNORE
  }

  fun setFileWanted(infoHash: String, fileIndex: Int, wanted: Boolean) {
    database.saveFileWanted(infoHash, fileIndex, wanted)
    val priority = calculateEffectivePriority(infoHash, fileIndex)
    synchronized(metadataLock) {
      if (stopping || infoHash in removedHashes || !ready.get()) return@synchronized
      val handle = runCatching { session.find(Sha1Hash.parseHex(infoHash)) }.getOrNull() ?: return@synchronized
      if (!handle.isValid) return@synchronized
      runCatching {
        handle.filePriority(fileIndex, priority)
        if (wanted) handle.resume()
      }
    }
    requestRefresh()
  }

  fun setFilesWanted(infoHash: String, fileIndices: Set<Int>, wanted: Boolean) {
    if (fileIndices.isEmpty()) return
    synchronized(metadataLock) {
      if (stopping || infoHash in removedHashes || !ready.get()) return@synchronized
      val handle = runCatching { session.find(Sha1Hash.parseHex(infoHash)) }.getOrNull() ?: return@synchronized
      if (!handle.isValid) return@synchronized
      val ti = runCatching { handle.torrentFile() }.getOrNull() ?: return@synchronized
      val count = ti.numFiles()
      fileIndices.forEach { idx ->
        if (idx in 0 until count) {
          database.saveFileWanted(infoHash, idx, wanted)
          runCatching { handle.filePriority(idx, calculateEffectivePriority(infoHash, idx)) }
        }
      }
      if (wanted) runCatching { handle.resume() }
    }
    requestRefresh()
  }

  fun setAllFilesWanted(infoHash: String, wanted: Boolean) {
    val targetIndices = synchronized(metadataLock) {
      if (stopping || infoHash in removedHashes || !ready.get()) return@synchronized emptySet<Int>()
      val handle = runCatching { session.find(Sha1Hash.parseHex(infoHash)) }.getOrNull() ?: return@synchronized emptySet<Int>()
      if (!handle.isValid) return@synchronized emptySet<Int>()
      val ti = runCatching { handle.torrentFile() }.getOrNull() ?: return@synchronized emptySet<Int>()
      val count = ti.numFiles()
      val catalogIndices = catalogMetadata.book(infoHash)?.chapters?.map { it.fileIndex }?.toSet()
      val hasAnyAudio = (0 until count).any { isAudioFile(ti.files().filePath(it)) }
      (0 until count).filter { i ->
        if (hasAnyAudio) isAudioFile(ti.files().filePath(i)) && (catalogIndices == null || i in catalogIndices)
        else true
      }.toSet()
    }
    setFilesWanted(infoHash, targetIndices, wanted)
  }

  suspend fun deleteLocalFiles(infoHash: String, fileIndices: Set<Int>) = withContext(Dispatchers.IO) {
    if (fileIndices.isEmpty()) return@withContext
    closeActiveStreamFor(infoHash, fileIndices)
    val targets = synchronized(metadataLock) {
      if (stopping || infoHash in removedHashes || !ready.get()) return@synchronized emptyList<File>()
      val handle = runCatching { session.find(Sha1Hash.parseHex(infoHash)) }.getOrNull() ?: return@synchronized emptyList<File>()
      if (!handle.isValid) return@synchronized emptyList<File>()
      val ti = runCatching { handle.torrentFile() }.getOrNull() ?: return@synchronized emptyList<File>()
      val files = ti.files()
      val canonicalRoot = saveDir.canonicalFile
      val list = fileIndices.mapNotNull { idx ->
        database.saveFileWanted(infoHash, idx, false)
        runCatching { handle.filePriority(idx, Priority.IGNORE) }
        if (idx !in 0 until ti.numFiles()) null else {
          val candidate = File(saveDir, files.filePath(idx).replace('/', File.separatorChar)).canonicalFile
          if (candidate.path.startsWith(canonicalRoot.path + File.separator)) candidate else null
        }
      }
      runCatching { handle.pause() }
      list
    }
    delay(250)
    targets.forEach { file ->
      runCatching { if (file.isFile) file.delete() }
    }
    synchronized(metadataLock) {
      if (!stopping && infoHash !in removedHashes && ready.get()) {
        val handle = runCatching { session.find(Sha1Hash.parseHex(infoHash)) }.getOrNull()
        if (handle != null && handle.isValid) {
          runCatching { handle.forceRecheck() }
          runCatching { handle.resume() }
        }
      }
    }
    requestRefresh()
  }

  suspend fun deleteTorrent(infoHash: String, deleteFiles: Boolean) = withContext(Dispatchers.IO) {
    removedHashes.add(infoHash)
    closeActiveStreamFor(infoHash)
    publicWebseeds.remove(infoHash)
    val pathsToDelete = synchronized(metadataLock) {
      val h = if (ready.get()) runCatching { session.find(Sha1Hash.parseHex(infoHash)) }.getOrNull() else null
      val paths = if (deleteFiles && h != null && h.isValid) {
        val ti = runCatching { h.torrentFile() }.getOrNull()
        if (ti != null) {
          val root = saveDir.canonicalFile
          (0 until ti.numFiles()).mapNotNull { i ->
            val f = File(saveDir, ti.files().filePath(i).replace('/', File.separatorChar)).canonicalFile
            if (f.path.startsWith(root.path + File.separator)) f else null
          }
        } else emptyList()
      } else emptyList()
      if (h != null && h.isValid) {
        runCatching {
          if (deleteFiles) session.remove(h, org.libtorrent4j.swig.session_handle.delete_files)
          else session.remove(h)
        }
      }
      paths
    }
    pathsToDelete.forEach { runCatching { if (it.isFile) it.delete() } }
    fileMetaCache.remove(infoHash)
    errors.remove(infoHash)
    database.deleteTorrent(infoHash)
    catalogMetadata.remove(infoHash)
    requestRefresh()
  }

  private data class HandleSnapshot(
    val name: String,
    val hasMetadata: Boolean,
    val isSeeding: Boolean,
    val progress: Float,
    val downloadRate: Long,
    val uploadRate: Long,
    val peers: Int,
    val seeds: Int,
    val totalWanted: Long,
    val totalWantedDone: Long,
    val meta: List<CachedFileMeta>?,
    val fileProgress: LongArray?,
  )

  fun refresh() {
    if (stopping) return
    val savedMap = database.getAllTorrents()
      .filterNot { it.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) }
      .associateBy { it.infoHash }
    val result = ArrayList<TorrentUi>(savedMap.size)
    for ((hash, saved) in savedMap) {
      val snap = synchronized(metadataLock) {
        if (stopping || hash in removedHashes || !ready.get()) return@synchronized null
        val handle = runCatching { session.find(Sha1Hash.parseHex(hash)) }.getOrNull() ?: return@synchronized null
        if (!handle.isValid) return@synchronized null
        val status = runCatching { handle.status() }.getOrNull() ?: return@synchronized null
        val hasMeta = runCatching { status.hasMetadata() }.getOrDefault(false)
        val meta = if (!hasMeta) null else {
          fileMetaCache[hash] ?: runCatching {
            handle.torrentFile()?.let { ti ->
              val files = ti.files()
              (0 until ti.numFiles()).map { i ->
                val name = files.fileName(i)
                val path = files.filePath(i).replace('\\', '/')
                CachedFileMeta(i, path, name, files.fileSize(i), isAudioFile(name))
              }.also { fileMetaCache[hash] = it }
            }
          }.getOrNull()
        }
        val fp = if (hasMeta) runCatching { handle.fileProgress() }.getOrNull() else null
        HandleSnapshot(
          name = runCatching { status.name() }.getOrDefault(""),
          hasMetadata = hasMeta,
          isSeeding = runCatching { status.isSeeding }.getOrDefault(false),
          progress = runCatching { status.progress() }.getOrDefault(0f),
          downloadRate = runCatching { status.downloadRate().toLong() }.getOrDefault(0L),
          uploadRate = runCatching { status.uploadRate().toLong() }.getOrDefault(0L),
          peers = runCatching { status.numPeers() }.getOrDefault(0),
          seeds = runCatching { status.numSeeds() }.getOrDefault(0),
          totalWanted = runCatching { status.totalWanted() }.getOrDefault(0L),
          totalWantedDone = runCatching { status.totalWantedDone() }.getOrDefault(0L),
          meta = meta,
          fileProgress = fp,
        )
      }
      if (snap == null) {
        result += TorrentUi(
          infoHash = hash,
          name = catalogMetadata.title(hash) ?: saved.name,
          state = if (errors.containsKey(hash)) "Error" else "Restoring…",
          progress = 0f,
          downloadRate = 0L,
          uploadRate = 0L,
          peers = 0,
          seeds = 0,
          totalBytes = 0L,
          doneBytes = 0L,
          hasMetadata = false,
          files = emptyList(),
          error = errors[hash],
          coverUrl = saved.coverUrl,
          catalogTitle = catalogMetadata.title(hash),
          catalogBook = catalogMetadata.book(hash),
        )
        continue
      }
      val wanted = database.getFilePriorities(hash)
      val playbackStates = database.getAllPlaybackStates(hash)
      val catalogBook = catalogMetadata.book(hash)
      val chapterTitles = catalogBook?.chapters?.associate { it.fileIndex to it.title }.orEmpty()
      val audioFiles = snap.meta.orEmpty().map { meta ->
        val done = snap.fileProgress?.getOrNull(meta.index) ?: 0L
        val pb = playbackStates[meta.index]
        AudioFile(
          index = meta.index,
          path = meta.path,
          name = meta.name,
          size = meta.size,
          downloadedBytes = done.coerceIn(0L, meta.size),
          isAudio = meta.isAudio,
          isWanted = wanted[meta.index] == true,
          savedPositionMs = pb?.positionMs ?: 0L,
          chapterTitle = chapterTitles[meta.index],
          savedDurationMs = pb?.durationMs ?: 0L,
          isPlayed = pb?.completed == true,
        )
      }
      val primaryFiles = audioFiles.filter { it.isAudio }.ifEmpty { audioFiles }
      val totalBytes = snap.totalWanted.takeIf { it > 0L } ?: primaryFiles.sumOf { it.size }
      val doneBytes = snap.totalWantedDone.takeIf { it > 0L } ?: primaryFiles.sumOf { it.downloadedBytes }
      val stateLabel = when {
        errors.containsKey(hash) -> "Error"
        !snap.hasMetadata -> "Fetching metadata…"
        snap.isSeeding || snap.progress >= 0.9999f -> "Downloaded"
        snap.downloadRate > 0 -> "Downloading"
        else -> "Streaming ready"
      }
      result += TorrentUi(
        infoHash = hash,
        name = catalogMetadata.title(hash) ?: snap.name.takeIf { it.isNotBlank() } ?: saved.name,
        state = stateLabel,
        progress = snap.progress.coerceIn(0f, 1f),
        downloadRate = snap.downloadRate,
        uploadRate = snap.uploadRate,
        peers = snap.peers,
        seeds = snap.seeds,
        totalBytes = totalBytes,
        doneBytes = doneBytes,
        hasMetadata = snap.hasMetadata,
        files = audioFiles,
        error = errors[hash],
        coverUrl = saved.coverUrl,
        catalogTitle = catalogMetadata.title(hash),
        catalogBook = catalogBook,
      )
    }
    if (result != _torrents.value) {
      _torrents.value = result
    }
  }

  fun stop() {
    if (stopping) return
    stopping = true
    runCatching { closeActiveStreamFor(activeStream?.infoHash.orEmpty()) }
    runCatching { publicWebseeds.close() }
    synchronized(metadataLock) {
      runCatching { session.removeListener(this) }
      runCatching { session.stop() }
    }
    scope.cancel()
  }

  companion object {
    private const val TAG = "TorrentEngineDesktop"
    private const val MAGNET_TIMEOUT_SECONDS = 45
    private val HEX_HASH_REGEX = Regex("urn:btih:([a-fA-F0-9]{40})(?:[^a-fA-F0-9]|$)", RegexOption.IGNORE_CASE)
    private val BASE32_HASH_REGEX = Regex("urn:btih:([A-Z2-7]{32})(?:[^A-Z2-7]|$)", RegexOption.IGNORE_CASE)

    fun extractInfoHash(magnet: String): String? {
      HEX_HASH_REGEX.find(magnet)?.groupValues?.get(1)?.let { return it.lowercase() }
      val b32 = BASE32_HASH_REGEX.find(magnet)?.groupValues?.get(1)?.uppercase() ?: return null
      return decodeBase32ToHex(b32)
    }

    private fun decodeBase32ToHex(base32: String): String? {
      if (base32.length != 32) return null
      val out = ByteArray(20)
      var buffer = 0
      var bitsLeft = 0
      var outIdx = 0
      for (ch in base32) {
        val v = when (ch) {
          in 'A'..'Z' -> ch - 'A'
          in '2'..'7' -> ch - '2' + 26
          else -> return null
        }
        buffer = (buffer shl 5) or v
        bitsLeft += 5
        if (bitsLeft >= 8) {
          bitsLeft -= 8
          if (outIdx >= out.size) return null
          out[outIdx++] = ((buffer ushr bitsLeft) and 0xFF).toByte()
        }
      }
      if (outIdx != 20) return null
      return out.joinToString("") { "%02x".format(it) }
    }

    fun extractDisplayName(magnet: String): String? {
      val m = Regex("[?&]dn=([^&]+)").find(magnet) ?: return null
      return runCatching { java.net.URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrNull()
    }
  }
}
