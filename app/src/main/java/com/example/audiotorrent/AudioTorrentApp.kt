package com.example.audiotorrent

import android.app.Application
import android.content.Context
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import java.io.File
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.BookSortTimestamps
import com.example.audiotorrent.data.FileSortOrder
import com.example.audiotorrent.data.PreviewFile
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.backup.AndroidBackupAccess
import com.example.audiotorrent.data.backup.BackupExportOptions
import com.example.audiotorrent.data.sortLibraryBooks
import com.example.audiotorrent.data.sortedByOrder
import com.example.audiotorrent.data.audiobookbay.AudioBookBayClient
import com.example.audiotorrent.data.audiobookbay.AudioBookDetail
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.catalog.AudioCatalogSearch
import com.example.audiotorrent.data.catalog.AudiobookCatalog
import com.example.audiotorrent.data.catalog.HdAudiobooksClient
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import com.example.audiotorrent.data.catalog.LibriVoxClient
import com.example.audiotorrent.direct.DirectAudioEngine
import com.example.audiotorrent.playback.PlaybackController
import com.example.audiotorrent.playback.PreparedPlayback
import com.example.audiotorrent.playback.QueueTrack
import com.example.audiotorrent.stream.StreamServer
import com.example.audiotorrent.torrent.TorrentEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class AppContainer(context: Context) {
  private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  val database = TorrentDatabase(context)
  val catalogMetadata = BookCatalogMetadata(context)
  val engine = TorrentEngine(context, database)
  val directEngine = DirectAudioEngine(context, database)
  val streamServer = StreamServer(engine)
  val playback = PlaybackController(context, database)
  val audiobookbay = AudioBookBayClient()
  val librivox = LibriVoxClient()
  val hdaudiobooks = HdAudiobooksClient()
  val catalog = AudiobookCatalog(audiobookbay, librivox, hdaudiobooks)
  val catalogSearch = AudioCatalogSearch(loader = catalog::page)
  private val discoveryPrefs = context.applicationContext.getSharedPreferences("home_discovery", Context.MODE_PRIVATE)
  val homeDiscovery = HomeDiscoveryFeed(
    initialSource = HomeDiscoveryFeed.fromPersisted(discoveryPrefs.getString("selected_source", null)),
    onSourceSelected = { source -> discoveryPrefs.edit().putString("selected_source", source.name).apply() },
    loader = catalog::page,
  )

  private val bookSortTimestamps = MutableStateFlow<Map<String, BookSortTimestamps>>(emptyMap())

  private val activeBookHash: Flow<String?> =
    playback.metaState
      .map { state -> state.infoHash?.takeIf { state.hasMedia } }
      .distinctUntilChanged()

  /** Unified library combining BitTorrent and direct-HTTP books, sorted with last played on top. */
  val library: StateFlow<List<TorrentUi>> = combine(
    engine.torrents,
    directEngine.books,
    bookSortTimestamps,
    activeBookHash,
  ) { torrents, direct, timestamps, activeHash ->
    sortLibraryBooks(torrents + direct, timestamps, activeHash)
  }.stateIn(appScope, SharingStarted.Eagerly, emptyList())

  fun buildAudioQueue(
    book: TorrentUi,
    sortOrder: FileSortOrder = catalogMetadata.fileSortOrder(book.infoHash),
  ): List<QueueTrack> =
    book.audioFiles.sortedByOrder(sortOrder).map {
      val titleText = it.chapterTitle ?: if (it.directory.isNotBlank()) "${it.directory} - ${it.name}" else it.name
      QueueTrack(
        infoHash = book.infoHash,
        fileIndex = it.index,
        title = titleText,
        subtitle = book.name,
        coverUrl = book.coverUrl,
      )
    }

  fun findBook(infoHash: String?): TorrentUi? =
    if (infoHash == null) null else library.value.firstOrNull { it.infoHash == infoHash }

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
          engine.inspectTorrentBytes(
            bytes = bytes,
            sourceLabel = detail.source.label,
            coverUrl = detail.coverUrl,
            titleHint = detail.title,
          ).map { it.copy(audioBookDetail = detail) }
        }
      }
      AudioBookSource.AUDIOBOOKBAY -> {
        engine.inspectMagnet(
          uri = detail.magnetUri,
          coverUrl = detail.coverUrl,
          titleHint = detail.title,
          sourceLabel = detail.source.label,
        ).map { it.copy(audioBookDetail = detail) }
      }
    }
  } catch (error: kotlinx.coroutines.CancellationException) {
    throw error
  } catch (error: Exception) {
    Result.failure(error)
  }

  suspend fun addPreview(preview: TorrentPreview): Result<String> = try {
    val bytes = preview.torrentBytes
    val detail = preview.audioBookDetail
    when {
      bytes != null -> engine.addPreparedTorrent(
        bytes = bytes,
        magnetUri = preview.magnetUri,
        coverUrl = preview.coverUrl,
        catalogTitle = preview.title,
        catalogBook = detail?.catalogBook,
      )
      detail != null -> addAudiobook(detail)
      !preview.magnetUri.isNullOrBlank() -> engine.addMagnet(preview.magnetUri, preview.coverUrl, preview.title)
      else -> Result.failure(IllegalStateException("Nothing to add from this preview."))
    }
  } catch (error: kotlinx.coroutines.CancellationException) {
    throw error
  } catch (error: Exception) {
    Result.failure(error)
  }

  fun setFilePlayed(infoHash: String, fileIndex: Int, played: Boolean, durationMs: Long = 0L) {
    if (!played) {
      playback.onFileMarkedUnplayed(infoHash, fileIndex)
    }
    appScope.launch(Dispatchers.IO) {
      database.setFilePlayed(infoHash, fileIndex, played, durationMs, preserveOrder = true)
      if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
        directEngine.notifyPlaybackStateChanged()
      } else {
        engine.notifyPlaybackStateChanged()
      }
      playback.notifyHistoryChanged()
    }
  }

  suspend fun addAudiobook(detail: AudioBookDetail): Result<String> = try {
    when (detail.source) {
      AudioBookSource.AUDIOBOOKBAY -> engine.addMagnet(detail.magnetUri, detail.coverUrl, detail.title)
      AudioBookSource.LIBRIVOX -> engine.addTorrentFile(librivox.torrent(detail), detail.title, detail.coverUrl, detail.catalogBook)
      AudioBookSource.HDAUDIOBOOKS -> directEngine.addBook(detail)
    }
  } catch (error: kotlinx.coroutines.CancellationException) {
    throw error
  } catch (error: Exception) {
    Result.failure(error)
  }

  suspend fun removeBook(id: String, deleteFiles: Boolean) {
    playback.stopIfMatching(id, fileIndices = null)
    if (id.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
      directEngine.removeBook(id, deleteFiles)
    } else {
      engine.removeTorrent(id, deleteFiles)
    }
    playback.notifyHistoryChanged()
  }

  suspend fun deleteLocalFiles(id: String, fileIndices: Set<Int>): Result<Long> {
    if (fileIndices.isEmpty()) return Result.success(0L)
    playback.stopIfMatching(id, fileIndices = fileIndices)
    return if (id.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
      directEngine.deleteLocalFiles(id, fileIndices)
    } else {
      engine.deleteLocalFiles(id, fileIndices)
    }
  }

  fun setFileDownloadWanted(id: String, fileIndex: Int, wanted: Boolean) {
    if (id.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
      directEngine.setFileDownloadWanted(id, fileIndex, wanted)
    } else {
      engine.setFileDownloadWanted(id, fileIndex, wanted)
    }
  }

  fun setBookDownloadWanted(id: String, wanted: Boolean) {
    if (id.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
      directEngine.setBookDownloadWanted(id, wanted)
    } else {
      engine.setTorrentDownloadWanted(id, wanted)
    }
  }

  fun setFilesDownloadWanted(id: String, fileIndices: Set<Int>, wanted: Boolean) {
    if (id.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
      fileIndices.forEach { idx -> directEngine.setFileDownloadWanted(id, idx, wanted) }
    } else {
      engine.setFilesDownloadWanted(id, fileIndices, wanted)
    }
  }

  fun resolveLocalTorrentFile(id: String, fileIndex: Int): Result<File> =
    if (id.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
      Result.failure(UnsupportedOperationException("Direct-HTTP books only contain audio chapters."))
    } else {
      engine.resolveLocalFile(id, fileIndex)
    }

  suspend fun attachTorrentFileToReadAlong(
    infoHash: String,
    targetTrackIndices: Set<Int>,
    fileIndex: Int,
    displayName: String,
  ): Result<String> {
    val resolved = resolveLocalTorrentFile(infoHash, fileIndex)
      .getOrElse { return Result.failure(it) }
    return playback.readAlong.attachLocalFileToTorrent(
      infoHash = infoHash,
      targetTrackIndices = targetTrackIndices,
      file = resolved,
      displayName = displayName,
    )
  }

  /** Set when a torrent is added from an external intent; consumed by the library screen. */
  val pendingTorrent = MutableStateFlow<String?>(null)

  /** Set when an external .torrent intent is inspected before adding; consumed by the library screen. */
  val pendingPreview = MutableStateFlow<TorrentPreview?>(null)

  /** Set when an external .atbackup file is opened via ACTION_VIEW; consumed by MainNavigation. */
  val pendingBackupFile = MutableStateFlow<File?>(null)

  /** Set when staging an external .atbackup file fails; consumed by MainNavigation. */
  val pendingBackupError = MutableStateFlow<String?>(null)

  /** Held across Activity recreation / rotation while Android's SAF CreateDocument picker is open. */
  @Volatile
  var pendingExportOptions: BackupExportOptions? = null

  /** Bumped after every backup import so History, Wishlist, Library, TorrentDetail & Recent Searches refresh immediately. */
  val backupRevision = MutableStateFlow(0L)

  val backupAccess: AndroidBackupAccess = AndroidBackupAccess(
    context = context,
    database = database,
    catalogMetadata = catalogMetadata,
    readerPreferences = playback.readAlong.readerPreferences,
    homeDiscovery = homeDiscovery,
    onReloadTorrents = { reloadHashes, updatedCovers, updatedCatalog ->
      engine.reloadImportedTorrents(reloadHashes, updatedCovers, updatedCatalog)
    },
    onReloadDirectBooks = { newBookIds -> directEngine.reloadImportedBooks(newBookIds) },
    onReloadReadAlong = { affected -> playback.readAlong.reloadCurrentTrackIfAffected(affected) },
    onPlaybackImported = { updatedPb, updatedBm, updatedCat ->
      playback.onBackupImported(updatedPb, updatedBm, updatedCat)
    },
    onDataImported = { notifyBackupImported() },
  )

  fun notifyBackupImported() {
    backupRevision.value += 1L
    engine.notifyPlaybackStateChanged()
    directEngine.notifyPlaybackStateChanged()
    playback.notifyHistoryChanged()
  }

  init {
    playback.onPlaybackProgressPersisted = { infoHash ->
      if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
        directEngine.notifyPlaybackStateChanged()
      } else {
        engine.notifyPlaybackStateChanged()
      }
    }
    playback.analysisDataSource = { track ->
      if (track.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
        directEngine.analysisDataSource(track.infoHash, track.fileIndex)
      } else {
        engine.analysisDataSource(track.infoHash, track.fileIndex)
      }
    }
    streamServer.start()
    playback.trackPreparer = { infoHash, fileIndex ->
      if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
        directEngine.preparePlayback(infoHash, fileIndex)
      } else {
        val stream = engine.prepareStream(infoHash, fileIndex)
        // The HTTP reader waits for verified ranges. Open Player/Text while audio buffers.
        PreparedPlayback(streamServer.streamUrl(infoHash, fileIndex)) { engine.abandonPreparation(stream) }
      }
    }
    appScope.launch(Dispatchers.IO) {
      combine(
        engine.torrents.map { list -> list.mapTo(HashSet()) { it.infoHash } }.distinctUntilChanged(),
        directEngine.books.map { list -> list.mapTo(HashSet()) { it.infoHash } }.distinctUntilChanged(),
        playback.historyRevision,
      ) { _, _, _ -> Unit }
        .collect {
          bookSortTimestamps.value = database.getBookSortTimestamps()
        }
    }
    playback.queueProvider = { infoHash ->
      val book = if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
        directEngine.find(infoHash)
      } else {
        engine.torrents.value.firstOrNull { it.infoHash == infoHash }
      }
      book?.let { buildAudioQueue(it) } ?: emptyList()
    }
  }
}

class AudioTorrentApp : Application(), ImageLoaderFactory {
  lateinit var container: AppContainer
    private set

  override fun onCreate() {
    super.onCreate()
    container = AppContainer(this)
  }

  override fun newImageLoader(): ImageLoader =
    ImageLoader.Builder(this)
      .memoryCache {
        MemoryCache.Builder(this)
          .maxSizePercent(0.20)
          .build()
      }
      .diskCache {
        DiskCache.Builder()
          .directory(File(cacheDir, "image_cache"))
          .maxSizeBytes(64L * 1024L * 1024L)
          .build()
      }
      .respectCacheHeaders(false)
      .build()
}
