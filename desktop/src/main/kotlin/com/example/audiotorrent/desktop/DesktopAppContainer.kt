package com.example.audiotorrent.desktop

import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.BookSortTimestamps
import com.example.audiotorrent.data.PreviewFile
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.WishlistBook
import com.example.audiotorrent.data.audiobookbay.AudioBookBayClient
import com.example.audiotorrent.data.audiobookbay.AudioBookDetail
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.backup.DesktopBackupAccess
import com.example.audiotorrent.data.catalog.AudioCatalogSearch
import com.example.audiotorrent.data.catalog.AudiobookCatalog
import com.example.audiotorrent.data.catalog.HdAudiobooksClient
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import com.example.audiotorrent.data.catalog.LibriVoxClient
import com.example.audiotorrent.data.lyrics.DesktopReadAlongRepository
import com.example.audiotorrent.data.lyrics.ReaderPreferences
import com.example.audiotorrent.data.lyrics.SpeechModelManager
import com.example.audiotorrent.data.sortLibraryBooks
import com.example.audiotorrent.direct.DirectAudioEngine
import com.example.audiotorrent.playback.DesktopPlaybackController
import com.example.audiotorrent.stream.StreamServer
import com.example.audiotorrent.torrent.TorrentEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

class DesktopAppContainer : AutoCloseable {
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  val database = TorrentDatabase()
  val catalogMetadata = BookCatalogMetadata()
  val preferences = ReaderPreferences()
  val models = SpeechModelManager()
  private val homePrefs = PortableJsonPrefs("home_discovery")

  val torrentEngine = TorrentEngine(database, catalogMetadata)
  val directEngine = DirectAudioEngine(database, catalogMetadata)
  val streamServer = StreamServer(torrentEngine)
  val audiobookbay = AudioBookBayClient()
  val librivox = LibriVoxClient()
  val hdaudiobooks = HdAudiobooksClient()
  val catalog = AudiobookCatalog(audiobookbay, librivox, hdaudiobooks)

  /** Shared concurrent multi-source search engine (matches Android's AudiobookSearchScreen). */
  val catalogSearch = AudioCatalogSearch(
    scope = scope,
    loader = { source, query, page -> catalog.page(source, query, page) },
  )

  private val bookSortTimestamps = MutableStateFlow<Map<String, BookSortTimestamps>>(emptyMap())
  private val _wishlist = MutableStateFlow<List<WishlistBook>>(emptyList())
  val wishlist: StateFlow<List<WishlistBook>> = _wishlist.asStateFlow()

  val readAlong = DesktopReadAlongRepository(
    database = database,
    catalogMetadata = catalogMetadata,
    preferences = preferences,
    models = models,
    localFileResolver = { hash, idx ->
      if (hash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) null
      else torrentEngine.localFileIfComplete(hash, idx)
    },
  )

  val playback = DesktopPlaybackController(
    database = database,
    catalogMetadata = catalogMetadata,
    torrentEngine = torrentEngine,
    directEngine = directEngine,
    streamServer = streamServer,
    readAlong = readAlong,
    libraryProvider = { library.value },
  )

  private val activePlaybackHash = playback.state
    .map { if (it.hasMedia) it.infoHash else null }
    .distinctUntilChanged()

  val library: StateFlow<List<TorrentUi>> =
    combine(torrentEngine.torrents, directEngine.books, bookSortTimestamps, activePlaybackHash) { torrents, direct, timestamps, activeHash ->
      sortLibraryBooks(torrents + direct, timestamps, activeHash)
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

  fun refreshBookSortTimestamps() {
    scope.launch {
      bookSortTimestamps.value = database.getBookSortTimestamps()
    }
  }

  fun refreshWishlist() {
    scope.launch {
      _wishlist.value = database.getWishlist()
    }
  }

  fun addToWishlist(book: WishlistBook) {
    scope.launch {
      database.addToWishlist(book)
      _wishlist.value = database.getWishlist()
    }
  }

  fun removeFromWishlist(infoHash: String) {
    scope.launch {
      database.removeFromWishlist(infoHash)
      _wishlist.value = database.getWishlist()
    }
  }

  val homeDiscovery = HomeDiscoveryFeed(
    initialSource = AudioBookSource.entries.firstOrNull { it.name == homePrefs.getString("source", null) }
      ?: AudioBookSource.AUDIOBOOKBAY,
    onSourceSelected = { src -> homePrefs.edit { putString("source", src.name) } },
    scope = scope,
    loader = { source, query, page -> catalog.page(source, query, page) },
  )

  val backupRevision = MutableStateFlow(0L)

  val backupAccess = DesktopBackupAccess(
    database = database,
    catalogMetadata = catalogMetadata,
    readerPreferences = preferences,
    homeDiscovery = homeDiscovery,
    homePrefs = homePrefs,
    onReloadTorrents = { reloadHashes, updatedCovers, updatedCatalog ->
      torrentEngine.reloadImportedTorrents(reloadHashes, updatedCovers, updatedCatalog)
    },
    onReloadDirectBooks = { newBookIds -> directEngine.reloadImportedBooks(newBookIds) },
    onReloadReadAlong = { affected -> readAlong.reloadCurrentTrackIfAffected(affected) },
    onPlaybackImported = { updatedBm, updatedCat -> playback.onBackupImported(updatedBm, updatedCat) },
    onDataImported = { notifyBackupImported() },
  )

  fun notifyBackupImported() {
    backupRevision.value += 1L
    torrentEngine.notifyPlaybackStateChanged()
    directEngine.notifyPlaybackStateChanged()
    refreshBookSortTimestamps()
    refreshWishlist()
    playback.notifyHistoryChanged()
  }

  init {
    refreshBookSortTimestamps()
    refreshWishlist()
    playback.onPlaybackProgressPersisted = { infoHash ->
      if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
        directEngine.notifyPlaybackStateChanged()
      } else {
        torrentEngine.notifyPlaybackStateChanged()
      }
      refreshBookSortTimestamps()
    }
    streamServer.start()
    homeDiscovery.ensureLoaded()
  }

  suspend fun inspectAudiobook(detail: AudioBookDetail): Result<TorrentPreview> = try {
    when (detail.source) {
      AudioBookSource.HDAUDIOBOOKS -> {
        val files = detail.directTracks.map { t ->
          PreviewFile(
            index = t.index,
            path = "${detail.title}/${t.title}.mp3",
            name = t.title,
            sizeBytes = t.sizeBytes,
            isAudio = true,
          )
        }
        Result.success(
          TorrentPreview(
            title = detail.title,
            infoHash = detail.infoHash,
            sourceLabel = detail.source.label,
            coverUrl = detail.coverUrl,
            totalBytes = files.sumOf { it.sizeBytes },
            files = files,
            audioBookDetail = detail,
          )
        )
      }
      AudioBookSource.LIBRIVOX -> {
        val chapters = detail.catalogBook?.chapters.orEmpty()
        if (chapters.isNotEmpty()) {
          val files = chapters.mapIndexed { idx, ch ->
            PreviewFile(
              index = idx,
              path = "${detail.title}/${ch.title}.mp3",
              name = ch.title,
              sizeBytes = 0L,
              isAudio = true,
            )
          }
          Result.success(
            TorrentPreview(
              title = detail.title,
              infoHash = detail.infoHash.ifBlank { null },
              sourceLabel = detail.source.label,
              coverUrl = detail.coverUrl,
              totalBytes = 0L,
              files = files,
              audioBookDetail = detail,
            )
          )
        } else {
          val bytes = librivox.torrent(detail)
          torrentEngine.inspectTorrentBytes(
            bytes = bytes,
            sourceLabel = detail.source.label,
            coverUrl = detail.coverUrl,
            titleHint = detail.title,
          ).map { it.copy(audioBookDetail = detail) }
        }
      }
      AudioBookSource.AUDIOBOOKBAY -> {
        torrentEngine.inspectMagnet(
          uri = detail.magnetUri,
          coverUrl = detail.coverUrl,
          titleHint = detail.title,
          sourceLabel = detail.source.label,
        ).map { it.copy(audioBookDetail = detail) }
      }
    }
  } catch (ce: CancellationException) {
    throw ce
  } catch (t: Throwable) {
    Result.failure(t)
  }

  suspend fun addPreview(preview: TorrentPreview): Result<String> = try {
    val bytes = preview.torrentBytes
    val detail = preview.audioBookDetail
    when {
      bytes != null -> torrentEngine.addPreparedTorrent(
        bytes = bytes,
        magnetUri = preview.magnetUri,
        coverUrl = preview.coverUrl,
        catalogTitle = preview.title,
        catalogBook = detail?.catalogBook,
      ).also { if (it.isSuccess) refreshBookSortTimestamps() }
      detail != null -> addAudiobook(detail)
      !preview.magnetUri.isNullOrBlank() -> torrentEngine.addMagnet(preview.magnetUri, preview.coverUrl, detail?.catalogBook)
        .also { if (it.isSuccess) refreshBookSortTimestamps() }
      else -> Result.failure(IllegalStateException("Nothing to add from this preview."))
    }
  } catch (ce: CancellationException) {
    throw ce
  } catch (t: Throwable) {
    Result.failure(t)
  }

  suspend fun addAudiobook(detail: AudioBookDetail): Result<String> = try {
    when {
      detail.source == AudioBookSource.HDAUDIOBOOKS ||
        detail.directTracks.isNotEmpty() ||
        detail.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX) -> directEngine.addBook(detail)
      detail.source == AudioBookSource.LIBRIVOX -> {
        val bytes = librivox.torrent(detail)
        torrentEngine.addPreparedTorrent(
          bytes = bytes,
          coverUrl = detail.coverUrl,
          catalogTitle = detail.title,
          catalogBook = detail.catalogBook,
        )
      }
      else -> torrentEngine.addMagnet(detail.magnetUri, detail.coverUrl, detail.catalogBook)
    }.also { if (it.isSuccess) refreshBookSortTimestamps() }
  } catch (ce: CancellationException) {
    throw ce
  } catch (t: Throwable) {
    Result.failure(t)
  }

  fun setFilePlayed(infoHash: String, fileIndex: Int, played: Boolean, durationMs: Long = 0L) {
    if (!played) {
      playback.onFileMarkedUnplayed(infoHash, fileIndex)
    }
    scope.launch {
      database.setFilePlayed(infoHash, fileIndex, played, durationMs, preserveOrder = true)
      if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
        directEngine.notifyPlaybackStateChanged()
      } else {
        torrentEngine.notifyPlaybackStateChanged()
      }
      playback.notifyHistoryChanged()
    }
  }

  fun setFileWanted(infoHash: String, fileIndex: Int, wanted: Boolean) {
    if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) directEngine.setFileWanted(infoHash, fileIndex, wanted)
    else torrentEngine.setFileWanted(infoHash, fileIndex, wanted)
  }

  fun setFilesWanted(infoHash: String, fileIndices: Set<Int>, wanted: Boolean) {
    if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
      fileIndices.forEach { directEngine.setFileWanted(infoHash, it, wanted) }
    } else {
      torrentEngine.setFilesWanted(infoHash, fileIndices, wanted)
    }
  }

  fun setAllFilesWanted(infoHash: String, wanted: Boolean) {
    if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) directEngine.setAllFilesWanted(infoHash, wanted)
    else torrentEngine.setAllFilesWanted(infoHash, wanted)
  }

  fun resolveLocalTorrentFile(infoHash: String, fileIndex: Int): Result<File> =
    if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
      Result.failure(UnsupportedOperationException("Direct-HTTP books only contain audio chapters."))
    } else {
      torrentEngine.resolveLocalFile(infoHash, fileIndex)
    }

  suspend fun attachTorrentFileToReadAlong(
    infoHash: String,
    targetTrackIndices: Set<Int>,
    fileIndex: Int,
    displayName: String,
  ): Result<String> {
    val resolved = resolveLocalTorrentFile(infoHash, fileIndex)
      .getOrElse { return Result.failure(it) }
    return readAlong.attachLocalFileToTorrent(
      infoHash = infoHash,
      targetTrackIndices = targetTrackIndices,
      file = resolved,
      displayName = displayName,
    )
  }

  fun deleteLocalFiles(infoHash: String, fileIndices: Set<Int>) {
    playback.stopIfMatching(infoHash, fileIndices)
    scope.launch {
      if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) directEngine.deleteLocalFiles(infoHash, fileIndices)
      else torrentEngine.deleteLocalFiles(infoHash, fileIndices)
    }
  }

  fun deleteBook(infoHash: String, deleteFiles: Boolean) {
    playback.stopIfMatching(infoHash, null)
    scope.launch {
      if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) directEngine.deleteBook(infoHash, deleteFiles)
      else torrentEngine.deleteTorrent(infoHash, deleteFiles)
      refreshBookSortTimestamps()
      playback.notifyHistoryChanged()
    }
  }

  override fun close() {
    runCatching { playback.close() }
    runCatching { readAlong.close() }
    runCatching { streamServer.stop() }
    runCatching { torrentEngine.stop() }
    runCatching { directEngine.stop() }
    runCatching { database.close() }
    scope.cancel()
  }
}
