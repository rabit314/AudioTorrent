package com.example.audiotorrent.desktop

import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.audiobookbay.AudioBookBayClient
import com.example.audiotorrent.data.audiobookbay.AudioBookDetail
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.catalog.AudiobookCatalog
import com.example.audiotorrent.data.catalog.HdAudiobooksClient
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import com.example.audiotorrent.data.catalog.LibriVoxClient
import com.example.audiotorrent.data.lyrics.DesktopReadAlongRepository
import com.example.audiotorrent.data.lyrics.ReaderPreferences
import com.example.audiotorrent.data.lyrics.SpeechModelManager
import com.example.audiotorrent.direct.DirectAudioEngine
import com.example.audiotorrent.playback.DesktopPlaybackController
import com.example.audiotorrent.stream.StreamServer
import com.example.audiotorrent.torrent.TorrentEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
  val catalog = AudiobookCatalog(AudioBookBayClient(), LibriVoxClient(), HdAudiobooksClient())

  val library: StateFlow<List<TorrentUi>> =
    combine(torrentEngine.torrents, directEngine.books) { torrents, direct ->
      (torrents + direct).sortedByDescending { book ->
        database.getTorrent(book.infoHash)?.addedAt ?: 0L
      }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

  val readAlong = DesktopReadAlongRepository(database, catalogMetadata, preferences, models)
  val playback = DesktopPlaybackController(
    database = database,
    catalogMetadata = catalogMetadata,
    torrentEngine = torrentEngine,
    directEngine = directEngine,
    streamServer = streamServer,
    readAlong = readAlong,
    libraryProvider = { library.value },
  )

  val homeDiscovery = HomeDiscoveryFeed(
    initialSource = AudioBookSource.entries.firstOrNull { it.name == homePrefs.getString("source", null) }
      ?: AudioBookSource.AUDIOBOOKBAY,
    onSourceSelected = { src -> homePrefs.edit { putString("source", src.name) } },
    scope = scope,
    loader = { source, query, page -> catalog.page(source, query, page) },
  )

  init {
    streamServer.start()
    homeDiscovery.ensureLoaded()
  }

  suspend fun addAudiobook(detail: AudioBookDetail): Result<String> =
    if (detail.directTracks.isNotEmpty() || detail.infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
      directEngine.addBook(detail)
    } else {
      torrentEngine.addMagnet(detail.magnetUri, detail.coverUrl, detail.catalogBook)
    }

  fun setFileWanted(infoHash: String, fileIndex: Int, wanted: Boolean) {
    if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) directEngine.setFileWanted(infoHash, fileIndex, wanted)
    else torrentEngine.setFileWanted(infoHash, fileIndex, wanted)
  }

  fun setAllFilesWanted(infoHash: String, wanted: Boolean) {
    if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) directEngine.setAllFilesWanted(infoHash, wanted)
    else torrentEngine.setAllFilesWanted(infoHash, wanted)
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
