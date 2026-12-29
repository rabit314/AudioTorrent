package com.example.audiotorrent.data.lyrics

import android.util.Log
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.ui.player.ReaderParagraph
import com.example.audiotorrent.ui.player.readerParagraphs
import com.example.audiotorrent.ui.player.readerParagraphsWithImages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class DesktopTrackSnapshot(
  val infoHash: String,
  val fileIndex: Int,
  val title: String,
  val audioSourceUrlOrPath: String,
  val positionMs: Long,
  val durationMs: Long,
  val isPlaying: Boolean,
  val speed: Float,
  val files: List<AudioFile>,
)

/**
 * Full v0.8.0 Read-Along & Whisper Script repository for Windows Desktop.
 * Supports explicit lookup across Randombook -> LibGen -> Z-Library -> WeLib -> Project Gutenberg,
 * local & bundled-torrent EPUB/PDF/FB2/TXT/LRC/SRT import (with embedded images),
 * pre-bundled Whisper models, hysteresis lookahead, load-time corrupted-timing self-healing,
 * multi-window passage re-sync, cross-window word stitching, and TXT/SRT export.
 */
class DesktopReadAlongRepository(
  private val database: TorrentDatabase,
  private val catalogMetadata: BookCatalogMetadata,
  val preferences: ReaderPreferences,
  val models: SpeechModelManager = SpeechModelManager(),
  private val catalog: BookCatalog = GutenbergFirstCatalog(
    gutenberg = GutenbergClient(),
    libgen = LibGenClient(),
    welib = WeLibClient(),
    zlibrary = ZLibraryClient(),
    randombook = RandombookClient(),
  ),
  private val whisper: DesktopWhisperEngine = DesktopWhisperEngine(),
) : AutoCloseable {
  private val store = ReadAlongStore(database)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val syncMutex = Mutex()
  private val mutable = MutableStateFlow(ReadAlongState())
  val state: StateFlow<ReadAlongState> = mutable.asStateFlow()

  private var currentBook: StoredReadAlongBook? = null
  private var sentences: List<BookSentence> = emptyList()
  private var matcher: NarrationMatcher? = null
  private var baseTimings: MutableMap<Long, TimedLine> = HashMap()
  private var chapterHint: Int? = null
  private var lastTrack: DesktopTrackSnapshot? = null
  private var loadJob: Job? = null
  private var searchJob: Job? = null
  private var syncLoopJob: Job? = null
  private var activeLookupRequest: BookLookupRequest? = null
  private var activePendingEdition: BookEdition? = null
  private var restingAtHorizon = false
  private var lastSyncSpeedRatio: Float? = null
  private var lastWindowEndMs = -1L
  private var lastWindowTailWords: List<SpeechWord> = emptyList()
  private val retryReplaceWindowStarts = HashSet<Long>()

  @Volatile private var readerVisible = false

  init {
    syncLoopJob = scope.launch { syncSchedulerLoop() }
  }

  fun setReaderVisible(visible: Boolean) {
    readerVisible = visible
  }

  fun onTrackChanged(snapshot: DesktopTrackSnapshot?) {
    val prev = lastTrack
    lastTrack = snapshot
    if (snapshot == null) {
      mutable.value = ReadAlongState()
      currentBook = null
      sentences = emptyList()
      matcher = null
      baseTimings.clear()
      return
    }
    val trackKey = ReadAlongTrack(snapshot.infoHash, snapshot.fileIndex)
    val trackChanged = prev?.infoHash != snapshot.infoHash || prev.fileIndex != snapshot.fileIndex
    if (trackChanged) {
      restingAtHorizon = false
      lastWindowEndMs = -1L
      lastWindowTailWords = emptyList()
      loadTrack(trackKey, snapshot)
    } else {
      updateActiveLine(snapshot.positionMs, snapshot.durationMs)
    }
  }

  private fun loadTrack(track: ReadAlongTrack, snapshot: DesktopTrackSnapshot) {
    loadJob?.cancel()
    loadJob = scope.launch {
      mutable.update {
        it.copy(
          track = track, phase = ReadAlongPhase.LOADING, bookId = null, title = null,
          lines = emptyList(), paragraphs = emptyList(), activeLineIndex = -1,
          message = "Loading book text…", searching = false, accessUrl = null,
          syncCoverage = null, preparingAhead = false,
        )
      }
      var stored = store.book(track)
      if (stored == null) {
        val siblings = ReadAlongText.defaultTracks(snapshot.files, snapshot.fileIndex) - snapshot.fileIndex
        val inherited = store.findUniqueNarrationBookForTracks(track.infoHash, siblings)
        if (inherited != null) {
          store.linkTrackToBook(track, inherited.id)
          stored = inherited
        }
      }
      if (stored == null && catalogMetadata.isScriptModeEnabled(track.infoHash)) {
        attachEmptyScriptBook(track, snapshot)
        return@launch
      }
      if (stored == null) {
        currentBook = null
        sentences = emptyList()
        matcher = null
        baseTimings.clear()
        mutable.update { st ->
          if (st.bookId != null || st.phase != ReadAlongPhase.LOADING) st
          else st.copy(phase = ReadAlongPhase.EMPTY, message = null, matchedSentences = 0)
        }
        return@launch
      }
      publishLoadedBook(track, stored, snapshot)
    }
  }

  private fun publishLoadedBook(track: ReadAlongTrack, stored: StoredReadAlongBook, snapshot: DesktopTrackSnapshot) {
    currentBook = stored
    val loadedSentences = ReadAlongText.sentences(stored.book, stored.id)
    sentences = loadedSentences
    matcher = if (stored.source == TextSyncSource.NARRATION && loadedSentences.isNotEmpty()) NarrationMatcher(loadedSentences) else null
    val rawTimings = store.timings(track, stored.id)
    val sanitizedTimings = if (stored.source == TextSyncSource.NARRATION) {
      sanitizePersistedTimings(track, stored.id, loadedSentences, rawTimings)
    } else rawTimings
    baseTimings = sanitizedTimings.associateBy { it.id }.toMutableMap()
    val offset = store.offset(track)
    chapterHint = store.chapterHint(track)
    val windows = store.windows(track, stored.id)
    val displayLines = buildDisplayLines(stored.source, loadedSentences, baseTimings)
    val paragraphs = buildParagraphs(stored.source, stored.book.chapters, loadedSentences, displayLines)
    val matched = baseTimings.size
    val activeIdx = ReadAlongTimeline.activeIndex(displayLines, snapshot.positionMs, offset)
    val coverage = ReadAlongTimeline.computeSyncCoverage(
      windows = windows,
      positionMs = snapshot.positionMs,
      durationMs = snapshot.durationMs,
      matchedSentences = matched,
      totalBookSentences = loadedSentences.size,
      isSyncingNow = false,
      syncPausedReason = null,
      syncSpeedRatio = lastSyncSpeedRatio,
      playbackSpeed = snapshot.speed,
    )
    val needsModel = stored.source == TextSyncSource.NARRATION && !models.isInstalled(preferences.speechModelTier.value)
    mutable.value = ReadAlongState(
      track = track,
      phase = if (needsModel) ReadAlongPhase.NEEDS_MODEL else ReadAlongPhase.READY,
      bookId = stored.id,
      title = stored.book.title,
      isbn = stored.book.isbn,
      chapters = stored.book.chapters,
      lines = displayLines,
      paragraphs = paragraphs,
      activeLineIndex = activeIdx,
      offsetMs = offset,
      source = stored.source,
      matchedSentences = matched,
      trackIndices = store.associatedTracks(stored.id),
      syncCoverage = coverage,
      transcribingFullTrack = preferences.syncMode.value == SyncMode.FULL_TRACK && stored.source == TextSyncSource.WHISPER_SCRIPT,
    )
  }

  private fun buildParagraphs(
    source: TextSyncSource,
    chapters: List<EpubChapter>,
    bookSentences: List<BookSentence>,
    displayLines: List<TimedLine>,
  ): List<ReaderParagraph> {
    return if (source == TextSyncSource.WHISPER_SCRIPT || chapters.none { it.images.any { img -> img.filePath.isNotBlank() } }) {
      readerParagraphs(displayLines, source)
    } else {
      readerParagraphsWithImages(bookSentences, chapters, source)
    }
  }

  private fun buildDisplayLines(
    source: TextSyncSource,
    bookSentences: List<BookSentence>,
    timings: Map<Long, TimedLine>,
  ): List<TimedLine> {
    if (source == TextSyncSource.WHISPER_SCRIPT) {
      return timings.values.sortedBy { it.startTimeMs }
    }
    if (bookSentences.isEmpty()) return emptyList()
    val raw = bookSentences.map { s -> s.withTiming(timings[s.id]) }
    return if (source == TextSyncSource.NARRATION) interpolateGaps(raw) else raw
  }

  private fun sanitizePersistedTimings(
    track: ReadAlongTrack,
    bookId: String,
    loadedSentences: List<BookSentence>,
    rawTimings: List<TimedLine>,
  ): List<TimedLine> {
    if (rawTimings.isEmpty() || loadedSentences.isEmpty()) return rawTimings
    val tokensById = HashMap<Long, Int>(loadedSentences.size)
    loadedSentences.forEach { s -> tokensById[s.id] = ReadAlongText.tokens(s.text).size.coerceAtLeast(1) }
    val badIds = ArrayList<Long>()
    val badWindows = LinkedHashSet<Long>()
    val kept = ArrayList<TimedLine>(rawTimings.size)
    for (line in rawTimings) {
      val tokenCount = tokensById[line.id]
      val valid = tokenCount != null &&
        line.startTimeMs >= 0L &&
        line.endTimeMs > line.startTimeMs &&
        NarrationMatcher.isPlausibleTiming(tokenCount, line.startTimeMs, line.endTimeMs)
      if (!valid) {
        badIds += line.id
        if (line.startTimeMs >= 0L) badWindows += (line.startTimeMs / 20_000L) * 20_000L
      } else {
        kept += line
      }
    }
    if (badIds.isNotEmpty()) {
      Log.i(TAG, "ReadAlongPerf: prunedCorrupted=${badIds.size} invalidatedWindows=${badWindows.size}")
      store.pruneCorruptedTimings(track, bookId, badIds, badWindows)
    }
    return kept
  }

  private fun interpolateGaps(lines: List<TimedLine>): List<TimedLine> {
    val result = lines.toMutableList()
    var lastTimedIdx = -1
    for (i in result.indices) {
      if (!result[i].isTimed) continue
      if (lastTimedIdx >= 0 && i - lastTimedIdx in 2..6) {
        val left = result[lastTimedIdx]
        val right = result[i]
        val gapMs = right.startTimeMs - left.endTimeMs
        val gapLines = (lastTimedIdx + 1) until i
        val totalWords = gapLines.sumOf { ReadAlongText.tokens(result[it].text).size.coerceAtLeast(1) }
        val wps = if (gapMs > 0L) totalWords / (gapMs / 1000.0) else 0.0
        if (gapMs in 201L..30_000L && wps in 1.1..6.5) {
          var cursor = left.endTimeMs
          gapLines.forEachIndexed { offset, idx ->
            val words = ReadAlongText.tokens(result[idx].text).size.coerceAtLeast(1)
            val end = if (offset == gapLines.last - gapLines.first) right.startTimeMs
            else (cursor + (gapMs * words / totalWords)).coerceAtMost(right.startTimeMs)
            result[idx] = result[idx].copy(startTimeMs = cursor, endTimeMs = maxOf(cursor + 100L, end))
            cursor = end
          }
        }
      }
      lastTimedIdx = i
    }
    return result
  }

  private fun updateActiveLine(positionMs: Long, durationMs: Long) {
    val st = mutable.value
    if (st.lines.isEmpty()) return
    val idx = ReadAlongTimeline.activeIndex(st.lines, positionMs, st.offsetMs)
    val windows = st.syncCoverage?.syncedWindowsMs.orEmpty()
    val cov = ReadAlongTimeline.computeSyncCoverage(
      windows = windows,
      positionMs = positionMs,
      durationMs = durationMs,
      matchedSentences = st.matchedSentences,
      totalBookSentences = sentences.size,
      isSyncingNow = st.preparingAhead,
      syncPausedReason = st.syncCoverage?.syncPausedReason,
      syncSpeedRatio = lastSyncSpeedRatio,
      playbackSpeed = lastTrack?.speed ?: 1f,
    )
    if (idx != st.activeLineIndex || cov.aheadSyncedMs != st.syncCoverage?.aheadSyncedMs) {
      mutable.update { it.copy(activeLineIndex = idx, syncCoverage = cov) }
    }
  }

  fun searchBooks(query: String, author: String = "", provider: TextProvider = TextProvider.ALL) {
    val snap = lastTrack ?: return
    val q = query.trim()
    if (q.isBlank()) return
    val request = BookLookupRequest(
      query = q,
      title = q,
      author = author.trim(),
      linkedTextUrl = catalogMetadata.book(snap.infoHash)?.textSourceUrl,
      provider = provider,
    )
    activeLookupRequest = request
    activePendingEdition = null
    searchJob?.cancel()
    searchJob = scope.launch {
      mutable.update {
        it.copy(
          searching = true,
          lookupMessage = "Searching ${provider.label}…",
          accessUrl = null,
          accessPrompts = emptyList(),
          isDownloadAccess = false,
          editions = emptyList(),
        )
      }
      try {
        val result = runInterruptible(Dispatchers.IO) { catalog.lookup(request) }
        val ranked = BookSearch.rank(result.editions, request.query, request.title, request.author)
        val triggerDialog = result.accessUrl != null && ranked.isEmpty() && provider in setOf(TextProvider.WELIB, TextProvider.ZLIBRARY)
        mutable.update {
          it.copy(
            searching = false,
            editions = ranked,
            accessUrl = result.accessUrl,
            accessPrompts = result.accessPrompts,
            isDownloadAccess = false,
            lookupMessage = result.message ?: if (ranked.isEmpty()) "No matching editions found." else null,
            interactiveAccessNonce = if (triggerDialog) it.interactiveAccessNonce + 1L else it.interactiveAccessNonce,
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (site: SiteAccessRequired) {
        val triggerDialog = provider in setOf(TextProvider.WELIB, TextProvider.ZLIBRARY, TextProvider.LIBGEN)
        val promptProvider = if (provider == TextProvider.ALL) TextProvider.ZLIBRARY else provider
        mutable.update {
          it.copy(
            searching = false,
            accessUrl = site.url,
            accessPrompts = listOf(SiteAccessPrompt(promptProvider, site.url, site.message)),
            isDownloadAccess = false,
            lookupMessage = site.message,
            interactiveAccessNonce = if (triggerDialog) it.interactiveAccessNonce + 1L else it.interactiveAccessNonce,
          )
        }
      } catch (t: Throwable) {
        mutable.update { it.copy(searching = false, lookupMessage = t.message ?: "Book search failed.") }
      }
    }
  }

  fun clearPendingDownloadForSearch() {
    activePendingEdition = null
    mutable.update { it.copy(isDownloadAccess = false) }
  }

  fun acceptRenderedSearch(renderedHtml: String, pageUrl: String? = null) {
    val request = activeLookupRequest
    val edition = activePendingEdition
    val targetUrl = pageUrl ?: mutable.value.accessUrl.orEmpty()
    if (targetUrl.isNotBlank()) {
      (catalog as? VerifiedHostAware)?.noteVerifiedUrl(targetUrl)
    }
    if (edition != null) {
      downloadEdition(edition, renderedHtml)
      return
    }
    val provider = when {
      targetUrl.contains("randombook", true) || targetUrl.contains("libgen.pw", true) || targetUrl.contains("libgen.xyz", true) -> TextProvider.RANDOMBOOK
      targetUrl.contains("welib", true) || renderedHtml.contains("aarecord-list", true) -> TextProvider.WELIB
      targetUrl.contains("z-lib", true) || targetUrl.contains("1lib", true) || targetUrl.contains("z-library", true) || renderedHtml.contains("z-bookcard", true) -> TextProvider.ZLIBRARY
      targetUrl.contains("libgen", true) || renderedHtml.contains("tablelibgen", true) -> TextProvider.LIBGEN
      else -> request?.provider ?: TextProvider.LIBGEN
    }
    if (provider == TextProvider.RANDOMBOOK && request != null) {
      searchBooks(request.query, request.author, request.provider)
      return
    }
    val parsed = when (provider) {
      TextProvider.WELIB -> WeLibClient.parseResults(renderedHtml, targetUrl.ifBlank { WeLibClient.BASE })
      TextProvider.ZLIBRARY -> ZLibraryClient.parseResults(renderedHtml, targetUrl.ifBlank { ZLibraryClient.BASE })
      else -> LibGenClient.parseResults(renderedHtml, targetUrl.ifBlank { LibGenClient.BASE })
    }
    val ranked = if (request != null) BookSearch.rank(parsed, request.query, request.title, request.author) else parsed
    mutable.update {
      it.copy(
        editions = ranked,
        searching = false,
        accessUrl = if (ranked.isNotEmpty()) null else it.accessUrl,
        accessPrompts = if (ranked.isNotEmpty()) emptyList() else it.accessPrompts,
        isDownloadAccess = false,
        lookupMessage = if (ranked.isNotEmpty()) "Loaded ${ranked.size} editions from verification browser." else "No books found on that page yet.",
      )
    }
  }

  fun downloadEdition(edition: BookEdition, renderedHtml: String? = null) {
    val snap = lastTrack ?: return
    activePendingEdition = edition
    searchJob?.cancel()
    searchJob = scope.launch {
      mutable.update {
        it.copy(
          searching = true,
          lookupMessage = "Downloading ${edition.title}…",
          accessUrl = null,
          accessPrompts = emptyList(),
          isDownloadAccess = false,
        )
      }
      try {
        val (bytes, fileName, mime) = runInterruptible(Dispatchers.IO) { catalog.download(edition, renderedHtml) }
        importBytes(bytes, fileName, mime, snap)
        activePendingEdition = null
        mutable.update {
          it.copy(
            searching = false,
            accessUrl = null,
            accessPrompts = emptyList(),
            isDownloadAccess = false,
            lookupMessage = null,
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (site: SiteAccessRequired) {
        val autoOpen = renderedHtml == null
        mutable.update {
          it.copy(
            searching = false,
            accessUrl = site.url,
            accessPrompts = listOf(SiteAccessPrompt(edition.provider, site.url, site.message)),
            isDownloadAccess = true,
            lookupMessage = site.message,
            interactiveAccessNonce = if (autoOpen) it.interactiveAccessNonce + 1L else it.interactiveAccessNonce,
          )
        }
      } catch (t: Throwable) {
        mutable.update { it.copy(searching = false, lookupMessage = t.message ?: "Download failed.") }
      }
    }
  }

  fun importLocalFile(file: File) {
    val snap = lastTrack ?: return
    scope.launch {
      mutable.update { it.copy(phase = ReadAlongPhase.LOADING, message = "Importing ${file.name}…") }
      runCatching {
        val bytes = file.inputStream().use { BookImport.read(it) }
        importBytes(bytes, file.name, null, snap)
      }.onFailure { t ->
        mutable.update { it.copy(phase = ReadAlongPhase.ERROR, message = t.message ?: "Could not import file.") }
      }
    }
  }

  /**
   * Attaches a downloaded local ebook/transcript file directly from a torrent to one or more of
   * that torrent's audio tracks, even if another book (or no book) is currently loaded in the player.
   */
  suspend fun attachLocalFileToTorrent(
    infoHash: String,
    targetTrackIndices: Set<Int>,
    file: File,
    displayName: String = file.name,
  ): Result<String> {
    if (targetTrackIndices.isEmpty()) {
      return Result.failure(IllegalArgumentException("Select at least one audio track for read-along."))
    }
    return runCatching {
      val bookTitle = withContext(Dispatchers.IO) {
        require(file.isFile) { "The selected file is no longer available on disk." }
        require(file.length() <= BookImport.MAX_BYTES) {
          "File exceeds the ${BookImport.MAX_BYTES / 1024 / 1024} MB read-along import limit."
        }
        val bytes = file.inputStream().use { BookImport.read(it) }
        val mime = com.example.audiotorrent.data.mimeTypeForFileName(displayName)
        val source = BookImport.source(bytes, displayName, mime)
        val textContent = String(bytes, Charsets.UTF_8)
        val book = when (source) {
          TextSyncSource.LRC -> {
            val lines = LrcParser.parseLrc(textContent)
            require(lines.isNotEmpty()) { "No valid timestamps were found in this file." }
            val ch = EpubChapter(1, "lrc", displayName, "Lyrics", lines.joinToString("\n\n") { it.text }, lines.size)
            EpubBook(displayName.substringBeforeLast('.'), "Attached LRC", listOf(ch))
          }
          TextSyncSource.SRT -> {
            val lines = LrcParser.parseSrt(textContent)
            require(lines.isNotEmpty()) { "No valid timestamps were found in this file." }
            val ch = EpubChapter(1, "srt", displayName, "Subtitles", lines.joinToString("\n\n") { it.text }, lines.size)
            EpubBook(displayName.substringBeforeLast('.'), "Attached SRT", listOf(ch))
          }
          else -> BookImport.book(bytes, displayName)
        }
        require(book.chapters.isNotEmpty()) { "The selected file has no readable book text." }
        val primaryTrack = ReadAlongTrack(infoHash, targetTrackIndices.min())
        val bookId = "$infoHash:${ReadAlongText.digest(bytes).take(24)}"
        val stored = StoredReadAlongBook(bookId, book, displayName, source)
        store.attach(primaryTrack, stored, targetTrackIndices)
        if (source == TextSyncSource.LRC || source == TextSyncSource.SRT) {
          val parsed = if (source == TextSyncSource.LRC) LrcParser.parseLrc(textContent) else LrcParser.parseSrt(textContent)
          val sents = ReadAlongText.sentences(book, bookId)
          val mapped = parsed.mapIndexedNotNull { idx, line ->
            sents.getOrNull(idx)?.let { TimedLine(it.id, line.startTimeMs, line.endTimeMs, it.text) }
          }
          targetTrackIndices.forEach { idx ->
            store.saveWindow(
              ReadAlongTrack(infoHash, idx),
              bookId,
              0L,
              mapped.lastOrNull()?.endTimeMs ?: 1L,
              mapped,
              complete = true,
              persistText = false,
            )
          }
        }
        catalogMetadata.setScriptModeEnabled(infoHash, false)
        book.title.ifBlank { displayName }
      }
      val activeSnap = lastTrack
      if (activeSnap != null && activeSnap.infoHash == infoHash && activeSnap.fileIndex in targetTrackIndices) {
        restingAtHorizon = false
        lastWindowEndMs = -1L
        lastWindowTailWords = emptyList()
        loadTrack(ReadAlongTrack(infoHash, activeSnap.fileIndex), activeSnap)
      }
      bookTitle
    }
  }

  private suspend fun importBytes(bytes: ByteArray, fileName: String, mime: String?, snapshot: DesktopTrackSnapshot) = withContext(Dispatchers.IO) {
    val track = ReadAlongTrack(snapshot.infoHash, snapshot.fileIndex)
    val source = BookImport.source(bytes, fileName, mime)
    val textContent = String(bytes, Charsets.UTF_8)
    val book = when (source) {
      TextSyncSource.LRC -> {
        val lines = LrcParser.parseLrc(textContent)
        val ch = EpubChapter(1, "lrc", fileName, "Lyrics", lines.joinToString("\n\n") { it.text }, lines.size)
        EpubBook(fileName.substringBeforeLast('.'), "Imported LRC", listOf(ch))
      }
      TextSyncSource.SRT -> {
        val lines = LrcParser.parseSrt(textContent)
        val ch = EpubChapter(1, "srt", fileName, "Subtitles", lines.joinToString("\n\n") { it.text }, lines.size)
        EpubBook(fileName.substringBeforeLast('.'), "Imported SRT", listOf(ch))
      }
      else -> BookImport.book(bytes, fileName)
    }
    val bookId = ReadAlongText.digest(bytes).take(24)
    val stored = StoredReadAlongBook(bookId, book, fileName, source)
    val defaultTracks = ReadAlongText.defaultTracks(snapshot.files, snapshot.fileIndex)
    store.attach(track, stored, defaultTracks)
    if (source == TextSyncSource.LRC || source == TextSyncSource.SRT) {
      val parsed = if (source == TextSyncSource.LRC) LrcParser.parseLrc(textContent) else LrcParser.parseSrt(textContent)
      val sents = ReadAlongText.sentences(book, bookId)
      val mapped = parsed.mapIndexedNotNull { idx, line ->
        sents.getOrNull(idx)?.let { TimedLine(it.id, line.startTimeMs, line.endTimeMs, it.text) }
      }
      store.saveWindow(track, bookId, 0L, mapped.lastOrNull()?.endTimeMs ?: 1L, mapped, complete = true, persistText = false)
    }
    catalogMetadata.setScriptModeEnabled(snapshot.infoHash, false)
    restingAtHorizon = false
    lastWindowEndMs = -1L
    lastWindowTailWords = emptyList()
    publishLoadedBook(track, stored, snapshot)
  }

  fun startScriptGeneration() {
    val snap = lastTrack ?: return
    val track = ReadAlongTrack(snap.infoHash, snap.fileIndex)
    scope.launch {
      catalogMetadata.setScriptModeEnabled(track.infoHash, true)
      attachEmptyScriptBook(track, snap)
    }
  }

  private fun attachEmptyScriptBook(track: ReadAlongTrack, snapshot: DesktopTrackSnapshot) {
    val bookId = "script:${track.infoHash}:${track.fileIndex}"
    val title = snapshot.title.ifBlank { "Generated Script" }
    val stored = StoredReadAlongBook(
      id = bookId,
      book = EpubBook(title, "Whisper Transcript", emptyList()),
      fileName = "$title.txt",
      source = TextSyncSource.WHISPER_SCRIPT,
    )
    store.attach(track, stored, setOf(track.fileIndex))
    restingAtHorizon = false
    lastWindowEndMs = -1L
    lastWindowTailWords = emptyList()
    publishLoadedBook(track, stored, snapshot)
  }

  fun removeBookText() {
    val track = mutable.value.track ?: return
    val bookId = mutable.value.bookId ?: return
    searchJob?.cancel()
    activePendingEdition = null
    restingAtHorizon = false
    lastWindowEndMs = -1L
    lastWindowTailWords = emptyList()
    scope.launch {
      store.clearScriptBook(track, bookId)
      catalogMetadata.setScriptModeEnabled(track.infoHash, false)
      currentBook = null
      sentences = emptyList()
      matcher = null
      baseTimings.clear()
      mutable.update { ReadAlongState(track = track, phase = ReadAlongPhase.EMPTY) }
    }
  }

  /** Reloads the currently active Read-Along track if an import updated it, without stopping mpv. */
  fun reloadCurrentTrackIfAffected(affectedHashes: Set<String>) {
    val snapshot = lastTrack ?: return
    if (snapshot.infoHash.lowercase() !in affectedHashes && snapshot.infoHash !in affectedHashes) return
    restingAtHorizon = false
    lastWindowEndMs = -1L
    lastWindowTailWords = emptyList()
    loadTrack(ReadAlongTrack(snapshot.infoHash, snapshot.fileIndex), snapshot)
  }

  fun clearBook(infoHash: String) {
    if (mutable.value.track?.infoHash == infoHash) {
      loadJob?.cancel()
      searchJob?.cancel()
      activePendingEdition = null
      restingAtHorizon = false
      lastWindowEndMs = -1L
      lastWindowTailWords = emptyList()
      currentBook = null
      sentences = emptyList()
      matcher = null
      baseTimings.clear()
      mutable.value = ReadAlongState()
    }
  }

  fun adjustOffset(deltaMs: Long) {
    val track = mutable.value.track ?: return
    val bookId = mutable.value.bookId ?: return
    val next = mutable.value.offsetMs + deltaMs
    store.setOffset(track, next, bookId)
    mutable.update { it.copy(offsetMs = next) }
  }

  fun syncHere(sentenceId: Long) {
    val snap = lastTrack ?: return
    val track = mutable.value.track ?: return
    val bookId = mutable.value.bookId ?: return
    val line = mutable.value.lines.firstOrNull { it.id == sentenceId } ?: return
    val targetSent = sentences.firstOrNull { it.id == sentenceId }
    if (line.isTimed) {
      val nextOffset = ReadAlongTimeline.calibration(line, snap.positionMs)
      store.setCorrection(track, bookId, nextOffset, targetSent?.chapterIndex)
      chapterHint = targetSent?.chapterIndex
      mutable.update { it.copy(offsetMs = nextOffset) }
    } else if (targetSent != null) {
      chapterHint = targetSent.chapterIndex
      store.setCorrection(track, bookId, mutable.value.offsetMs, targetSent.chapterIndex)
      restingAtHorizon = false
      val windowStart = (snap.positionMs / 20_000L) * 20_000L
      store.retryWindow(track, bookId, windowStart, windowStart + 20_000L, clearTimingsInWindow = false)
    }
  }

  fun onSyncModeChanged() {
    restingAtHorizon = false
  }

  fun retryCurrentPassage() {
    val snap = lastTrack ?: return
    val book = currentBook ?: return
    val track = mutable.value.track ?: return
    if (snap.durationMs <= 0L) return
    val base = (snap.positionMs.coerceAtLeast(0L) / 20_000L) * 20_000L
    val spanEnd = minOf(base + 40_000L, snap.durationMs)
    scope.launch {
      store.retryWindowsRange(
        track = track,
        bookId = book.id,
        startMs = base,
        endMs = spanEnd,
        clearTimingsInRange = book.source == TextSyncSource.WHISPER_SCRIPT,
      )
      if (book.source == TextSyncSource.NARRATION) {
        var cursor = base
        while (cursor < spanEnd) {
          retryReplaceWindowStarts += cursor
          cursor += 20_000L
        }
      } else {
        baseTimings.entries.removeAll { (_, line) ->
          val mid = (line.startTimeMs + line.endTimeMs) / 2L
          line.startTimeMs in base until spanEnd || mid in base until spanEnd
        }
      }
      lastWindowEndMs = -1L
      lastWindowTailWords = emptyList()
      restingAtHorizon = false
    }
  }

  fun exportCurrentScriptTxt(): String {
    val st = mutable.value
    return ScriptExporter.toPlainText(st.title ?: "Transcript", st.lines)
  }

  fun exportCurrentScriptSrt(): String = ScriptExporter.toSrt(mutable.value.lines)

  fun exportWholeBookScriptTxt(): String {
    val infoHash = mutable.value.track?.infoHash ?: return exportCurrentScriptTxt()
    val chapters = store.scriptChaptersForTorrent(infoHash).mapIndexed { i, (_, lines) ->
      "Chapter ${i + 1}" to lines
    }
    return ScriptExporter.toBookPlainText(mutable.value.title ?: "Audiobook Script", chapters)
  }

  private suspend fun syncSchedulerLoop() {
    while (scope.isActive) {
      delay(800)
      val snap = lastTrack ?: continue
      val book = currentBook ?: continue
      if (book.source != TextSyncSource.NARRATION && book.source != TextSyncSource.WHISPER_SCRIPT) continue
      val mode = preferences.syncMode.value
      val fullTrack = mode == SyncMode.FULL_TRACK
      if (!readerVisible && !fullTrack) continue
      if (snap.durationMs <= 0L) continue
      val tier = preferences.speechModelTier.value
      val modelFile = models.activeFile(tier)
      if (!modelFile.isFile) continue

      val track = ReadAlongTrack(snap.infoHash, snap.fileIndex)
      val windows = store.windows(track, book.id)
      val activeWinStart = (snap.positionMs.coerceAtLeast(0L) / 20_000L) * 20_000L
      val activeSynced = windows.any { activeWinStart in it.first until it.last }
      val merged = ReadAlongTimeline.mergeWindows(windows, snap.durationMs)
      val containing = merged.firstOrNull { snap.positionMs in it.first..it.last }
      val aheadMs = containing?.let { (it.last - snap.positionMs).coerceAtLeast(0L) } ?: 0L
      val horizonEnd = mode.horizonEndMs(snap.positionMs, snap.durationMs)
      val nextStart = findNextUnsyncedWindow(activeWinStart, horizonEnd, snap.durationMs, merged)
      val shouldRun = SyncScheduler.shouldSyncWithHysteresis(
        restingAtHorizon = restingAtHorizon,
        mode = mode,
        fullTrack = fullTrack,
        isPlaying = snap.isPlaying,
        positionMs = snap.positionMs,
        durationMs = snap.durationMs,
        aheadSyncedMs = aheadMs,
        activeWindowSynced = activeSynced,
        hasUnsyncedAheadWithinHorizon = nextStart != null,
      )
      if (!shouldRun || nextStart == null) {
        if (nextStart == null) restingAtHorizon = true
        continue
      }
      restingAtHorizon = false
      syncOneWindow(snap, track, book, modelFile, nextStart)
    }
  }

  private fun findNextUnsyncedWindow(startFrom: Long, horizonEnd: Long, durationMs: Long, merged: List<LongRange>): Long? {
    var cursor = startFrom.coerceAtLeast(0L)
    val limit = minOf(horizonEnd, durationMs)
    while (cursor < limit) {
      if (merged.none { cursor in it.first until it.last }) return cursor
      cursor += 20_000L
    }
    return null
  }

  private suspend fun syncOneWindow(
    snapshot: DesktopTrackSnapshot,
    track: ReadAlongTrack,
    book: StoredReadAlongBook,
    modelFile: File,
    windowStartMs: Long,
  ) = syncMutex.withLock {
    val windowEndMs = minOf(windowStartMs + 20_000L, snapshot.durationMs)
    val isScript = book.source == TextSyncSource.WHISPER_SCRIPT
    val (decodeStart, decodeDur) = SyncScheduler.windowDecodeBounds(windowStartMs, windowEndMs, snapshot.durationMs, isScript)
    mutable.update { it.copy(preparingAhead = true) }
    val wallStart = System.nanoTime()
    try {
      val pcm = withContext(Dispatchers.IO) {
        FfmpegAudioDecoder.decodeWindow(snapshot.audioSourceUrlOrPath, decodeStart, decodeDur)
      }
      val rawWords = whisper.transcribe(modelFile, pcm, null, DesktopWhisperEngine.defaultThreads())
      val shifted = rawWords.map { SpeechWord(it.text, it.startMs + decodeStart, it.endMs + decodeStart) }
      val elapsedMs = ((System.nanoTime() - wallStart) / 1_000_000L).coerceAtLeast(1L)
      lastSyncSpeedRatio = (decodeDur.toFloat() / elapsedMs.toFloat()).coerceIn(0.1f, 50f)

      if (isScript) {
        val assembled = TranscriptAssembler.assembleWindow(
          words = shifted,
          bookId = book.id,
          windowStartMs = windowStartMs,
          windowEndMs = windowEndMs,
        )
        store.saveWindow(track, book.id, windowStartMs, windowEndMs, assembled, complete = true, persistText = true)
        assembled.forEach { baseTimings[it.id] = it }
      } else {
        val combinedWords = if (lastWindowEndMs in (windowStartMs - 1_500L)..(windowStartMs + 1_500L) && lastWindowTailWords.isNotEmpty()) {
          val keptPrefix = lastWindowTailWords.filter { (it.startMs + it.endMs) / 2L < windowStartMs }.sortedBy { it.startMs }
          val keptCurrent = shifted.filter { (it.startMs + it.endMs) / 2L >= windowStartMs }.sortedBy { it.startMs }
          if (keptPrefix.isEmpty()) shifted else if (keptCurrent.isEmpty()) keptPrefix else (keptPrefix + keptCurrent).sortedBy { it.startMs }
        } else shifted
        lastWindowEndMs = windowEndMs
        val tail = shifted.filter { it.endMs >= windowEndMs - 6_000L }
        lastWindowTailWords = if (tail.size <= 45) tail else emptyList()

        val hintIdx = anchorHintSentenceIndex(windowStartMs)
          ?: chapterHint?.let { ch -> sentences.indexOfFirst { it.chapterIndex == ch }.takeIf { it >= 0 } }
        var matched = matcher?.align(combinedWords, hintIdx).orEmpty()
        if (matched.isEmpty() && combinedWords !== shifted && shifted.isNotEmpty()) {
          matched = matcher?.align(shifted, hintIdx).orEmpty()
        }
        if (matched.isEmpty() && hintIdx != null) {
          matched = matcher?.align(combinedWords, null).orEmpty()
        }
        val replaceMode = retryReplaceWindowStarts.remove(windowStartMs)
        val filtered = filterMonotonic(matched, excludeRange = if (replaceMode) windowStartMs until windowEndMs else null)
        if (replaceMode && filtered.isNotEmpty()) {
          store.replaceWindowTimings(track, book.id, windowStartMs, windowEndMs, filtered, complete = true, persistText = false)
          baseTimings.entries.removeAll { (_, line) ->
            val mid = (line.startTimeMs + line.endTimeMs) / 2L
            line.startTimeMs in windowStartMs until windowEndMs || mid in windowStartMs until windowEndMs
          }
          filtered.forEach { baseTimings[it.id] = it }
        } else {
          val newLines = filtered.filter { it.id !in baseTimings }
          store.saveWindow(track, book.id, windowStartMs, windowEndMs, newLines, complete = true, persistText = false)
          newLines.forEach { baseTimings[it.id] = it }
        }
      }

      if (currentBook?.id == book.id && mutable.value.track == track) {
        val updatedLines = buildDisplayLines(book.source, sentences, baseTimings)
        val updatedParagraphs = buildParagraphs(book.source, book.book.chapters, sentences, updatedLines)
        val windows = store.windows(track, book.id)
        val cov = ReadAlongTimeline.computeSyncCoverage(
          windows = windows,
          positionMs = lastTrack?.positionMs ?: snapshot.positionMs,
          durationMs = snapshot.durationMs,
          matchedSentences = baseTimings.size,
          totalBookSentences = sentences.size,
          isSyncingNow = false,
          syncPausedReason = null,
          syncSpeedRatio = lastSyncSpeedRatio,
          playbackSpeed = lastTrack?.speed ?: 1f,
        )
        mutable.update {
          it.copy(
            phase = ReadAlongPhase.READY,
            lines = updatedLines,
            paragraphs = updatedParagraphs,
            activeLineIndex = ReadAlongTimeline.activeIndex(updatedLines, lastTrack?.positionMs ?: snapshot.positionMs, it.offsetMs),
            matchedSentences = baseTimings.size,
            preparingAhead = false,
            syncCoverage = cov,
            analysisMillis = elapsedMs,
          )
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      Log.w(TAG, "Window sync failed at $windowStartMs ms: ${t.message}")
      mutable.update { it.copy(preparingAhead = false) }
      delay(3_000)
    }
  }

  private fun anchorHintSentenceIndex(windowStartMs: Long): Int? {
    val bestId = baseTimings.values
      .filter { it.isTimed && it.startTimeMs <= windowStartMs + 5_000L }
      .maxByOrNull { it.startTimeMs }?.id ?: return null
    return sentences.indexOfFirst { it.id == bestId }.takeIf { it >= 0 }
  }

  private fun filterMonotonic(matches: List<TimedLine>, excludeRange: LongRange? = null): List<TimedLine> {
    if (matches.isEmpty() || sentences.isEmpty()) return matches
    val idxById = HashMap<Long, Int>(sentences.size)
    sentences.forEachIndexed { idx, s -> idxById[s.id] = idx }
    val anchors = baseTimings.values
      .asSequence()
      .filter { line ->
        line.isTimed && (excludeRange == null || (line.startTimeMs !in excludeRange && ((line.startTimeMs + line.endTimeMs) / 2L) !in excludeRange))
      }
      .mapNotNull { line -> idxById[line.id]?.let { Triple(it, line.startTimeMs, line.endTimeMs) } }
      .sortedBy { it.first }
      .toList()
    val ordered = matches.mapNotNull { line -> idxById[line.id]?.let { it to line } }.sortedBy { it.first }
    val accepted = ArrayList<TimedLine>(ordered.size)
    var lastEnd = Long.MIN_VALUE
    for ((idx, candidate) in ordered) {
      val pos = anchors.binarySearch { it.first.compareTo(idx) }
      if (pos >= 0) {
        accepted += candidate
        lastEnd = maxOf(lastEnd, anchors[pos].third)
        continue
      }
      val ins = -pos - 1
      val prev = anchors.getOrNull(ins - 1)
      val next = anchors.getOrNull(ins)
      val floorEnd = maxOf(prev?.third ?: Long.MIN_VALUE, lastEnd)
      if (floorEnd > Long.MIN_VALUE) {
        if (candidate.endTimeMs <= floorEnd + 200L) continue
        if (candidate.startTimeMs < floorEnd - 4_000L) continue
      }
      if (next != null) {
        if (candidate.startTimeMs >= next.second - 200L) continue
        if (candidate.endTimeMs > next.second + 4_000L) continue
      }
      val clampedStart = if (floorEnd > Long.MIN_VALUE) maxOf(candidate.startTimeMs, floorEnd) else candidate.startTimeMs
      val clampedEnd = if (next != null) minOf(candidate.endTimeMs, next.second) else candidate.endTimeMs
      val tokenCount = ReadAlongText.tokens(sentences[idx].text).size.coerceAtLeast(1)
      if (!NarrationMatcher.isPlausibleTiming(tokenCount, clampedStart, clampedEnd)) continue
      accepted += candidate.copy(startTimeMs = clampedStart, endTimeMs = clampedEnd)
      lastEnd = clampedEnd
    }
    return accepted.sortedBy { it.startTimeMs }
  }

  override fun close() {
    syncLoopJob?.cancel()
    loadJob?.cancel()
    searchJob?.cancel()
    scope.cancel()
    whisper.close()
  }

  companion object {
    private const val TAG = "DesktopReadAlong"
  }
}
