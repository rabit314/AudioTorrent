package com.example.audiotorrent.torrent

import android.util.Log
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.SavedTorrent
import com.example.audiotorrent.data.TorrentDatabase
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

  private val handles = ConcurrentHashMap<String, TorrentHandle>()
  private val fileMetaCache = ConcurrentHashMap<String, List<CachedFileMeta>>()
  private val removedHashes = ConcurrentHashMap.newKeySet<String>()
  private val errors = ConcurrentHashMap<String, String>()
  private val ready = AtomicBoolean(false)
  private val refreshSignals = Channel<Unit>(Channel.CONFLATED)
  private val addLock = Mutex()
  private val streamLock = Mutex()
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
        delay(1200)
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
    val hash = extractInfoHash(magnetUri) ?: error("Invalid magnet link (missing 40-char info hash).")
    removedHashes.remove(hash)
    val existing = handles[hash]
    if (existing != null && existing.isValid) {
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
    check(wrapped != null && wrapped.isValid) { "Could not register magnet torrent handle." }
    handles[hash] = wrapped
    if (saveToDb) {
      val name = extractDisplayName(magnetUri) ?: "Fetching metadata…"
      database.saveTorrent(SavedTorrent(hash, name, System.currentTimeMillis(), magnetUri, null, coverUrl))
    }
    wrapped.resume()
    wrapped.forceReannounce()
    wrapped.forceDHTAnnounce()
    hash
  }

  suspend fun addTorrentBytes(bytes: ByteArray, coverUrl: String? = null, catalogBook: com.example.audiotorrent.data.CatalogBook? = null): Result<String> =
    withContext(Dispatchers.IO) {
      runCatching {
        awaitReady()
        val hash = addTorrentBytesInternal(bytes, coverUrl, saveToDb = true)
        catalogBook?.let {
          catalogMetadata.saveBook(hash, it)
          attachPublicWebseeds(hash, it)
        }
        requestRefresh()
        hash
      }
    }

  private suspend fun addTorrentBytesInternal(bytes: ByteArray, coverUrl: String?, saveToDb: Boolean): String = addLock.withLock {
    val ti = TorrentInfo.bdecode(bytes)
    val hash = ti.infoHash().toHex().lowercase()
    removedHashes.remove(hash)
    val existing = handles[hash]
    if (existing != null && existing.isValid) {
      if (!coverUrl.isNullOrBlank()) database.updateTorrentCover(hash, coverUrl)
      return@withLock hash
    }
    val wantedMap = database.getFilePriorities(hash)
    val priorities = Array(ti.numFiles()) { i ->
      if (wantedMap[i] == true) Priority.DEFAULT else Priority.IGNORE
    }
    session.download(ti, saveDir, null, priorities, null, org.libtorrent4j.swig.torrent_flags_t())
    val handle = findHandle(hash) ?: error("Could not register torrent handle.")
    handles[hash] = handle
    val book = catalogMetadata.book(hash)
    if (book != null && book.webSeeds.isNotEmpty()) {
      attachPublicWebseeds(hash, book)
    }
    if (saveToDb) {
      database.saveTorrent(SavedTorrent(hash, ti.name(), System.currentTimeMillis(), null, bytes, coverUrl))
    }
    handle.resume()
    hash
  }

  private fun attachPublicWebseeds(hash: String, book: com.example.audiotorrent.data.CatalogBook) {
    if (book.webSeeds.isEmpty()) return
    val handle = handles[hash] ?: return
    val meta = synchronized(metadataLock) {
      if (stopping || !handle.isValid) return@synchronized null
      val ti = handle.torrentFile() ?: return@synchronized null
      val files = ti.files()
      (0 until ti.numFiles()).associate { i -> files.filePath(i).replace('\\', '/') to files.fileSize(i) }
    } ?: return
    runCatching {
      val bridgeUrl = publicWebseeds.register(hash, book.webSeeds, meta)
      handle.addUrlSeed(bridgeUrl)
    }.onFailure { Log.w(TAG, "Public webseed registration failed for $hash: ${it.message}") }
  }

  private fun findHandle(hash: String): TorrentHandle? {
    handles[hash]?.takeIf { it.isValid }?.let { return it }
    return runCatching {
      val found = session.find(Sha1Hash.parseHex(hash))
      if (found != null && found.isValid) {
        handles[hash] = found
        found
      } else null
    }.getOrNull()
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
        val h = ta.handle()
        val hash = runCatching { h.infoHash().toHex().lowercase() }.getOrNull() ?: return
        if (hash in removedHashes) return
        handles[hash] = h
        synchronized(metadataLock) {
          val ti = runCatching { h.torrentFile() }.getOrNull() ?: return@synchronized
          val wanted = database.getFilePriorities(hash)
          for (i in 0 until ti.numFiles()) {
            h.filePriority(i, if (wanted[i] == true) Priority.DEFAULT else Priority.IGNORE)
          }
          database.updateTorrentName(hash, ti.name())
          fileMetaCache.remove(hash)
          catalogMetadata.book(hash)?.let { attachPublicWebseeds(hash, it) }
        }
        requestRefresh()
      }
      AlertType.TORRENT_ERROR -> {
        val ta = alert as? TorrentAlert<*> ?: return
        val hash = runCatching { ta.handle().infoHash().toHex().lowercase() }.getOrNull() ?: return
        errors[hash] = ta.message()
        requestRefresh()
      }
      else -> requestRefresh()
    }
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

  fun setFileWanted(infoHash: String, fileIndex: Int, wanted: Boolean) {
    database.saveFileWanted(infoHash, fileIndex, wanted)
    val handle = findHandle(infoHash) ?: return
    val isActiveStreamFile = activeStream?.let { !it.isClosed && it.infoHash == infoHash && it.fileIndex == fileIndex } == true
    val priority = when {
      isActiveStreamFile -> Priority.TOP_PRIORITY
      wanted -> Priority.DEFAULT
      else -> Priority.IGNORE
    }
    runCatching {
      handle.filePriority(fileIndex, priority)
      if (wanted) handle.resume()
    }
    requestRefresh()
  }

  fun setAllFilesWanted(infoHash: String, wanted: Boolean) {
    val handle = findHandle(infoHash) ?: return
    val audioIndices = synchronized(metadataLock) {
      val ti = handle.torrentFile() ?: return@synchronized emptyList<Int>()
      (0 until ti.numFiles()).filter { isAudioFile(ti.files().fileName(it)) }
    }
    audioIndices.forEach { setFileWanted(infoHash, it, wanted) }
  }

  suspend fun deleteLocalFiles(infoHash: String, fileIndices: Set<Int>) = withContext(Dispatchers.IO) {
    if (fileIndices.isEmpty()) return@withContext
    closeActiveStreamFor(infoHash, fileIndices)
    val handle = findHandle(infoHash) ?: return@withContext
    val targets = synchronized(metadataLock) {
      val ti = handle.torrentFile() ?: return@synchronized emptyList<File>()
      val files = ti.files()
      val canonicalRoot = saveDir.canonicalFile
      fileIndices.mapNotNull { idx ->
        database.saveFileWanted(infoHash, idx, false)
        runCatching { handle.filePriority(idx, Priority.IGNORE) }
        if (idx !in 0 until ti.numFiles()) null else {
          val candidate = File(saveDir, files.filePath(idx).replace('/', File.separatorChar)).canonicalFile
          if (candidate.path.startsWith(canonicalRoot.path + File.separator)) candidate else null
        }
      }
    }
    runCatching { handle.pause() }
    delay(250)
    targets.forEach { file ->
      runCatching { if (file.isFile) file.delete() }
    }
    runCatching {
      handle.forceRecheck()
      handle.resume()
    }
    requestRefresh()
  }

  suspend fun deleteTorrent(infoHash: String, deleteFiles: Boolean) = withContext(Dispatchers.IO) {
    removedHashes.add(infoHash)
    closeActiveStreamFor(infoHash)
    publicWebseeds.remove(infoHash)
    val pathsToDelete = synchronized(metadataLock) {
      val h = handles.remove(infoHash)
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

  fun refresh() {
    if (stopping) return
    val savedMap = database.getAllTorrents()
      .filterNot { it.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) }
      .associateBy { it.infoHash }
    val result = ArrayList<TorrentUi>(savedMap.size)
    for ((hash, saved) in savedMap) {
      val handle = findHandle(hash)
      if (handle == null || !handle.isValid) {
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
      val status = runCatching { handle.status() }.getOrNull() ?: continue
      val wanted = database.getFilePriorities(hash)
      val positions = database.getAllPlaybackPositions(hash)
      val catalogBook = catalogMetadata.book(hash)
      val chapterTitles = catalogBook?.chapters?.associate { it.fileIndex to it.title }.orEmpty()
      val cachedMeta = fileMetaCache[hash] ?: synchronized(metadataLock) {
        if (!handle.isValid) null
        else handle.torrentFile()?.let { ti ->
          val files = ti.files()
          (0 until ti.numFiles()).map { i ->
            val name = files.fileName(i)
            val path = files.filePath(i).replace('\\', '/')
            CachedFileMeta(i, path, name, files.fileSize(i), isAudioFile(name))
          }.also { fileMetaCache[hash] = it }
        }
      }
      val progressArr = runCatching { handle.fileProgress() }.getOrNull()
      val audioFiles = cachedMeta.orEmpty().map { meta ->
        val done = progressArr?.getOrNull(meta.index) ?: 0L
        AudioFile(
          index = meta.index,
          path = meta.path,
          name = meta.name,
          size = meta.size,
          downloadedBytes = done.coerceIn(0L, meta.size),
          isAudio = meta.isAudio,
          isWanted = wanted[meta.index] == true,
          savedPositionMs = positions[meta.index] ?: 0L,
          chapterTitle = chapterTitles[meta.index],
        )
      }
      val totalBytes = status.totalWanted().takeIf { it > 0L } ?: audioFiles.filter { it.isAudio }.sumOf { it.size }
      val doneBytes = status.totalWantedDone().takeIf { it > 0L } ?: audioFiles.filter { it.isAudio }.sumOf { it.downloadedBytes }
      val stateLabel = when {
        errors.containsKey(hash) -> "Error"
        !status.hasMetadata() -> "Fetching metadata…"
        status.isSeeding || status.progress() >= 0.9999f -> "Downloaded"
        status.downloadRate() > 0 -> "Downloading"
        else -> "Streaming ready"
      }
      result += TorrentUi(
        infoHash = hash,
        name = catalogMetadata.title(hash) ?: status.name().takeIf { it.isNotBlank() } ?: saved.name,
        state = stateLabel,
        progress = status.progress().coerceIn(0f, 1f),
        downloadRate = status.downloadRate().toLong(),
        uploadRate = status.uploadRate().toLong(),
        peers = status.numPeers(),
        seeds = status.numSeeds(),
        totalBytes = totalBytes,
        doneBytes = doneBytes,
        hasMetadata = status.hasMetadata(),
        files = audioFiles,
        error = errors[hash],
        coverUrl = saved.coverUrl,
        catalogTitle = catalogMetadata.title(hash),
        catalogBook = catalogBook,
      )
    }
    _torrents.value = result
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
    private val HASH_REGEX = Regex("urn:btih:([a-fA-F0-9]{40})", RegexOption.IGNORE_CASE)

    fun extractInfoHash(magnet: String): String? =
      HASH_REGEX.find(magnet)?.groupValues?.get(1)?.lowercase()

    fun extractDisplayName(magnet: String): String? {
      val m = Regex("[?&]dn=([^&]+)").find(magnet) ?: return null
      return runCatching { java.net.URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrNull()
    }
  }
}
