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

data class ReaderSearchHit(
  val sentenceId: Long,
  val chapterIndex: Int,
  val chapterTitle: String,
  val text: String,
  val startTimeMs: Long,
  val isTimed: Boolean,
)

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
 * Full Android-parity Read-Along & Whisper Script repository for Windows Desktop.
 *
 * Key guarantees:
 * - Caches immutable [ReaderParagraph] lists on EPUB/PDF/FB2/TXT load so background sync windows
 *   never replace `state.paragraphs` and never cancel active Follow-Narration scrolling.
 * - Uses balanced 12.5 s Whisper halves + overlap-anchored splicing (`SpeechBatches`) and
 *   once-per-session empty-window auto-heal (`autoHealEmptyWindowIfNeeded`).
 * - Supports full Android-parity interactive Correct Sync + Undo, Chapter Hints, Estimated Timing
 *   fallback, Track Scope editing, Book/Script Navigation & Search, and TXT/SRT export.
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
  private val localFileResolver: ((String, Int) -> File?)? = null,
) : AutoCloseable {
  private val store = ReadAlongStore(database)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val syncMutex = Mutex()
  private val mutable = MutableStateFlow(ReadAlongState())
  val state: StateFlow<ReadAlongState> = mutable.asStateFlow()

  private var currentBook: StoredReadAlongBook? = null
  private var sentences: List<BookSentence> = emptyList()
  private var cachedParagraphs: List<ReaderParagraph> = emptyList()
  private var matcher: NarrationMatcher? = null
  private var baseTimings: MutableMap<Long, TimedLine> = HashMap()
  private var chapterHint: Int? = null
  private var estimatedMode = false
  private var lastTrack: DesktopTrackSnapshot? = null
  private var loadJob: Job? = null
  private var searchJob: Job? = null
  private var correctionJob: Job? = null
  private var syncLoopJob: Job? = null
  private var activeLookupRequest: BookLookupRequest? = null
  private var activePendingEdition: BookEdition? = null
  private var restingAtHorizon = false
  private var lastSyncSpeedRatio: Float? = null
  private var lastWindowEndMs = -1L
  private var lastWindowTailWords: List<SpeechWord> = emptyList()
  private val retryReplaceWindowStarts = HashSet<Long>()
  private val autoRetriedHoleWindows = HashSet<Long>()
  private var consecutiveDecodeErrors = 0
  private var correctionEventSeq = 0L
  private var pendingCorrectionRef: SyncReference? = null

  private data class UndoSnapshot(val offsetMs: Long, val chapterHint: Int?)
  private var undoSnapshot: UndoSnapshot? = null

  @Volatile private var readerVisible = false

  init {
    syncLoopJob = scope.launch { syncSchedulerLoop() }
  }

  fun setReaderVisible(visible: Boolean) {
    readerVisible = visible
  }

  fun activeSpeechModelTag(): String = models.activeModelTag(preferences.speechModelTier.value)

  fun onTrackChanged(snapshot: DesktopTrackSnapshot?) {
    val prev = lastTrack
    lastTrack = snapshot
    if (snapshot == null) {
      mutable.value = ReadAlongState()
      currentBook = null
      sentences = emptyList()
      cachedParagraphs = emptyList()
      matcher = null
      baseTimings.clear()
      estimatedMode = false
      undoSnapshot = null
      return
    }
    val trackKey = ReadAlongTrack(snapshot.infoHash, snapshot.fileIndex)
    val trackChanged = prev?.infoHash != snapshot.infoHash || prev.fileIndex != snapshot.fileIndex
    if (trackChanged) {
      restingAtHorizon = false
      lastWindowEndMs = -1L
      lastWindowTailWords = emptyList()
      retryReplaceWindowStarts.clear()
      autoRetriedHoleWindows.clear()
      consecutiveDecodeErrors = 0
      estimatedMode = false
      undoSnapshot = null
      pendingCorrectionRef = null
      correctionJob?.cancel()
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
          track = track,
          phase = ReadAlongPhase.LOADING,
          bookId = null,
          title = null,
          lines = emptyList(),
          paragraphs = emptyList(),
          activeLineIndex = -1,
          message = "Loading book text…",
          searching = false,
          accessUrl = null,
          accessPrompts = emptyList(),
          syncCoverage = null,
          preparingAhead = false,
          correction = SyncCorrectionState(),
          canUndoCorrection = false,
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
        cachedParagraphs = emptyList()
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
    estimatedMode = false
    consecutiveDecodeErrors = 0
    val rawTimings = store.timings(track, stored.id)
    val offset = store.offset(track)
    chapterHint = store.chapterHint(track)
    val windows = store.windows(track, stored.id)

    if (stored.source == TextSyncSource.WHISPER_SCRIPT) {
      val structured = TranscriptAssembler.applyParagraphBreaks(
        rawTimings.filter { it.text.isNotBlank() && it.isTimed }.sortedBy { it.startTimeMs }
      )
      val chapterTitle = stored.book.chapters.firstOrNull()?.title ?: stored.book.title
      sentences = structured.map { BookSentence(it.id, 1, chapterTitle, it.text, it.isParagraphStart) }
      matcher = null
      baseTimings = structured.associateByTo(LinkedHashMap()) { it.id }
      cachedParagraphs = readerParagraphs(structured, stored.source)
      val activeIdx = ReadAlongTimeline.activeIndex(structured, snapshot.positionMs, offset, maxStickyGapMs = SCRIPT_STICKY_GAP_MS)
      val cov = ReadAlongTimeline.computeSyncCoverage(
        windows = windows,
        positionMs = snapshot.positionMs,
        durationMs = snapshot.durationMs,
        matchedSentences = structured.size,
        totalBookSentences = structured.size,
        isSyncingNow = false,
        syncPausedReason = null,
        syncSpeedRatio = lastSyncSpeedRatio,
        playbackSpeed = snapshot.speed,
      )
      mutable.value = ReadAlongState(
        track = track,
        phase = ReadAlongPhase.READY,
        bookId = stored.id,
        title = stored.book.title,
        isbn = null,
        chapters = stored.book.chapters,
        lines = structured,
        paragraphs = cachedParagraphs,
        activeLineIndex = activeIdx,
        offsetMs = offset,
        source = stored.source,
        matchedSentences = structured.size,
        trackIndices = store.associatedTracks(stored.id),
        syncCoverage = cov,
        syncProgress = cov.trackTimedRatio.takeIf { it > 0f },
        transcribingFullTrack = preferences.syncMode.value == SyncMode.FULL_TRACK,
      )
      return
    }

    val loadedSentences = ReadAlongText.sentences(stored.book, stored.id)
    sentences = loadedSentences
    matcher = if (stored.source == TextSyncSource.NARRATION && loadedSentences.isNotEmpty()) NarrationMatcher(loadedSentences) else null
    val sanitizedTimings = if (stored.source == TextSyncSource.NARRATION) {
      sanitizePersistedTimings(track, stored.id, loadedSentences, rawTimings)
    } else rawTimings
    baseTimings = sanitizedTimings.associateByTo(LinkedHashMap()) { it.id }
    val displayLines = buildDisplayLines(stored.source, loadedSentences, baseTimings, snapshot.durationMs)
    // Build & cache paragraphs ONCE for non-script books so background sync windows never rebuild them!
    cachedParagraphs = buildParagraphs(stored.source, stored.book.chapters, loadedSentences, displayLines)
    val matched = baseTimings.size
    val activeIdx = ReadAlongTimeline.activeIndex(displayLines, snapshot.positionMs, offset)
    val effectiveWindows = store.windows(track, stored.id)
    val coverage = ReadAlongTimeline.computeSyncCoverage(
      windows = effectiveWindows,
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
      paragraphs = cachedParagraphs,
      activeLineIndex = activeIdx,
      offsetMs = offset,
      source = stored.source,
      matchedSentences = matched,
      trackIndices = store.associatedTracks(stored.id),
      syncCoverage = coverage,
      syncProgress = coverage.trackTimedRatio.takeIf { it > 0f },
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
    durationMs: Long = lastTrack?.durationMs ?: 0L,
  ): List<TimedLine> {
    if (source == TextSyncSource.WHISPER_SCRIPT) {
      return TranscriptAssembler.applyParagraphBreaks(
        timings.values.filter { it.text.isNotBlank() && it.isTimed }.sortedBy { it.startTimeMs }
      )
    }
    if (bookSentences.isEmpty()) return emptyList()
    if (estimatedMode && durationMs > 0L) {
      return buildEstimatedDisplayLines(bookSentences, durationMs)
    }
    val raw = bookSentences.map { s -> s.withTiming(timings[s.id]) }
    return if (source == TextSyncSource.NARRATION) interpolateGaps(raw) else raw
  }

  private fun buildEstimatedDisplayLines(bookSentences: List<BookSentence>, durationMs: Long): List<TimedLine> {
    val activeChapter = chapterHint?.let { ch -> bookSentences.filter { it.chapterIndex == ch } }?.takeIf { it.isNotEmpty() }
      ?: bookSentences
    val totalWords = activeChapter.sumOf { ReadAlongText.tokens(it.text).size.coerceAtLeast(1) }.coerceAtLeast(1)
    val timedById = HashMap<Long, TimedLine>(activeChapter.size)
    var cursor = 0L
    activeChapter.forEachIndexed { idx, s ->
      val words = ReadAlongText.tokens(s.text).size.coerceAtLeast(1)
      val end = if (idx == activeChapter.lastIndex) durationMs
      else (cursor + (durationMs * words / totalWords)).coerceAtMost(durationMs)
      timedById[s.id] = TimedLine(s.id, cursor, maxOf(cursor + 100L, end), s.text, s.isParagraphStart)
      cursor = end
    }
    return bookSentences.map { s -> s.withTiming(timedById[s.id]) }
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
    val stickyGap = if (st.isScriptSource) SCRIPT_STICKY_GAP_MS else Long.MAX_VALUE
    val idx = ReadAlongTimeline.activeIndex(st.lines, positionMs, st.offsetMs, maxStickyGapMs = stickyGap)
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

  // ---------- Book Search & Acquisition ----------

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

  fun dismissLookupStatus() {
    mutable.update {
      it.copy(
        lookupMessage = null,
        accessUrl = null,
        accessPrompts = emptyList(),
        isDownloadAccess = false,
      )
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

  fun importLocalFile(file: File, targetTracksOverride: Set<Int>? = null) {
    val snap = lastTrack ?: return
    scope.launch {
      mutable.update { it.copy(phase = ReadAlongPhase.LOADING, message = "Importing ${file.name}…") }
      runCatching {
        val bytes = file.inputStream().use { BookImport.read(it) }
        importBytes(bytes, file.name, null, snap, targetTracksOverride)
      }.onFailure { t ->
        mutable.update { it.copy(phase = ReadAlongPhase.ERROR, message = t.message ?: "Could not import file.") }
      }
    }
  }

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

  private suspend fun importBytes(
    bytes: ByteArray,
    fileName: String,
    mime: String?,
    snapshot: DesktopTrackSnapshot,
    targetTracksOverride: Set<Int>? = null,
  ) = withContext(Dispatchers.IO) {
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
    val bookId = "${snapshot.infoHash}:${ReadAlongText.digest(bytes).take(24)}"
    val stored = StoredReadAlongBook(bookId, book, fileName, source)
    val targetTracks = (targetTracksOverride?.takeIf { it.isNotEmpty() } ?: ReadAlongText.defaultTracks(snapshot.files, snapshot.fileIndex)) + snapshot.fileIndex
    store.attach(track, stored, targetTracks)
    if (source == TextSyncSource.LRC || source == TextSyncSource.SRT) {
      val parsed = if (source == TextSyncSource.LRC) LrcParser.parseLrc(textContent) else LrcParser.parseSrt(textContent)
      val sents = ReadAlongText.sentences(book, bookId)
      val mapped = parsed.mapIndexedNotNull { idx, line ->
        sents.getOrNull(idx)?.let { TimedLine(it.id, line.startTimeMs, line.endTimeMs, it.text) }
      }
      targetTracks.forEach { idx ->
        store.saveWindow(ReadAlongTrack(snapshot.infoHash, idx), bookId, 0L, mapped.lastOrNull()?.endTimeMs ?: 1L, mapped, complete = true, persistText = false)
      }
    }
    catalogMetadata.setScriptModeEnabled(snapshot.infoHash, false)
    restingAtHorizon = false
    lastWindowEndMs = -1L
    lastWindowTailWords = emptyList()
    autoRetriedHoleWindows.clear()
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
    autoRetriedHoleWindows.clear()
    publishLoadedBook(track, stored, snapshot)
  }

  fun removeBookText() {
    val track = mutable.value.track ?: return
    val bookId = mutable.value.bookId ?: return
    searchJob?.cancel()
    correctionJob?.cancel()
    activePendingEdition = null
    restingAtHorizon = false
    lastWindowEndMs = -1L
    lastWindowTailWords = emptyList()
    autoRetriedHoleWindows.clear()
    scope.launch {
      store.clearScriptBook(track, bookId)
      catalogMetadata.setScriptModeEnabled(track.infoHash, false)
      currentBook = null
      sentences = emptyList()
      cachedParagraphs = emptyList()
      matcher = null
      baseTimings.clear()
      estimatedMode = false
      undoSnapshot = null
      mutable.update { ReadAlongState(track = track, phase = ReadAlongPhase.EMPTY) }
    }
  }

  fun clearGeneratedScript() = removeBookText()

  fun updateTrackSelection(newIndices: Set<Int>) {
    val snap = lastTrack ?: return
    val book = currentBook ?: return
    val track = mutable.value.track ?: return
    val merged = newIndices + track.fileIndex
    scope.launch {
      val currentIndices = store.associatedTracks(book.id)
      val toAdd = merged - currentIndices
      val toRemove = (currentIndices - merged) - track.fileIndex
      toAdd.forEach { idx -> store.linkTrackToBook(ReadAlongTrack(snap.infoHash, idx), book.id) }
      toRemove.forEach { idx -> store.clearScriptBook(ReadAlongTrack(snap.infoHash, idx), book.id) }
      val updated = store.associatedTracks(book.id)
      mutable.update { it.copy(trackIndices = updated) }
    }
  }

  fun setTranscribeFullTrack(enabled: Boolean) {
    preferences.setSyncMode(if (enabled) SyncMode.FULL_TRACK else SyncMode.BALANCED)
    restingAtHorizon = false
    mutable.update { it.copy(transcribingFullTrack = enabled) }
  }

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
      correctionJob?.cancel()
      activePendingEdition = null
      restingAtHorizon = false
      lastWindowEndMs = -1L
      lastWindowTailWords = emptyList()
      autoRetriedHoleWindows.clear()
      currentBook = null
      sentences = emptyList()
      cachedParagraphs = emptyList()
      matcher = null
      baseTimings.clear()
      estimatedMode = false
      undoSnapshot = null
      mutable.value = ReadAlongState()
    }
  }

  // ---------- Interactive Correct Sync, Undo, Chapter Hint & Estimated Timing ----------

  fun beginCorrection(sentenceId: Long? = null) {
    val st = mutable.value
    if (st.bookId == null) return
    val target = sentenceId?.let { st.syncTarget(it) }
    val msg = if (target != null) "Press Sync now when the selected sentence begins."
    else "Click a sentence, then press Sync now when it begins."
    mutable.update {
      it.copy(
        correction = SyncCorrectionState(
          phase = SyncCorrectionPhase.SELECTING,
          target = target,
          message = msg,
          event = it.correction.event,
        )
      )
    }
  }

  fun selectCorrectionSentence(sentenceId: Long) {
    val st = mutable.value
    if (!st.correction.isEditing) return
    val target = st.syncTarget(sentenceId) ?: return
    mutable.update {
      it.copy(
        correction = it.correction.copy(
          phase = SyncCorrectionPhase.SELECTING,
          target = target,
          message = "Press Sync now when this sentence begins.",
          canRetry = false,
        )
      )
    }
  }

  fun cancelCorrection() {
    correctionJob?.cancel()
    pendingCorrectionRef = null
    mutable.update { it.copy(correction = SyncCorrectionState(event = it.correction.event)) }
  }

  fun correctionUnavailable(message: String) {
    mutable.update {
      it.copy(
        correction = it.correction.copy(
          phase = SyncCorrectionPhase.ERROR,
          message = message,
          canRetry = false,
        )
      )
    }
  }

  fun applySyncNow(target: SyncTarget, positionMs: Long, durationMs: Long) {
    val st = mutable.value
    if (!st.accepts(target)) return
    val book = currentBook ?: return
    val snap = lastTrack ?: return
    val line = st.lines.firstOrNull { it.id == target.sentenceId } ?: return
    val targetIdx = sentences.indexOfFirst { it.id == target.sentenceId }
    val targetSentence = sentences.getOrNull(targetIdx)

    undoSnapshot = UndoSnapshot(st.offsetMs, chapterHint)

    if (line.isTimed) {
      val nextOffset = ReadAlongTimeline.calibration(line, positionMs)
      chapterHint = targetSentence?.chapterIndex ?: chapterHint
      store.setCorrection(target.track, target.bookId, nextOffset, chapterHint)
      val nextIdx = ReadAlongTimeline.activeIndex(st.lines, positionMs, nextOffset)
      mutable.update {
        it.copy(
          offsetMs = nextOffset,
          activeLineIndex = nextIdx,
          canUndoCorrection = true,
          correction = SyncCorrectionState(
            phase = SyncCorrectionPhase.APPLIED,
            target = target,
            event = ++correctionEventSeq,
          ),
        )
      }
      return
    }

    // Untimed sentence in NARRATION: decode local 30 s window around playhead and match with hint.
    if (book.source != TextSyncSource.NARRATION || targetIdx < 0 || durationMs <= 0L) {
      if (targetSentence != null) {
        chapterHint = targetSentence.chapterIndex
        store.setCorrection(target.track, target.bookId, st.offsetMs, targetSentence.chapterIndex)
        restingAtHorizon = false
      }
      mutable.update {
        it.copy(
          canUndoCorrection = true,
          correction = SyncCorrectionState(
            phase = SyncCorrectionPhase.APPLIED,
            target = target,
            event = ++correctionEventSeq,
          ),
        )
      }
      return
    }

    val ref = SyncReference(target, positionMs, durationMs)
    pendingCorrectionRef = ref
    runCorrectionMatch(ref, snap, book, targetIdx, targetSentence)
  }

  fun retryCorrection() {
    val ref = pendingCorrectionRef ?: return
    val snap = lastTrack ?: return
    val book = currentBook ?: return
    val targetIdx = sentences.indexOfFirst { it.id == ref.target.sentenceId }
    val targetSentence = sentences.getOrNull(targetIdx)
    if (targetIdx < 0) return
    runCorrectionMatch(ref, snap, book, targetIdx, targetSentence)
  }

  private fun runCorrectionMatch(
    ref: SyncReference,
    snapshot: DesktopTrackSnapshot,
    book: StoredReadAlongBook,
    targetIdx: Int,
    targetSentence: BookSentence?,
  ) {
    correctionJob?.cancel()
    correctionJob = scope.launch {
      mutable.update {
        it.copy(
          correction = SyncCorrectionState(
            phase = SyncCorrectionPhase.MATCHING,
            target = ref.target,
            message = "Matching the selected passage…",
            event = it.correction.event,
          )
        )
      }
      try {
        val modelFile = models.activeFile(preferences.speechModelTier.value)
        if (!modelFile.isFile) {
          mutable.update {
            it.copy(
              correction = it.correction.copy(
                phase = SyncCorrectionPhase.ERROR,
                message = "Speech model missing.",
                needsModel = true,
              )
            )
          }
          return@launch
        }
        val audioSource = resolveAudioSource(snapshot)
        val pcm = syncMutex.withLock {
          runInterruptible(Dispatchers.IO) {
            FfmpegAudioDecoder.decodeWindow(audioSource, ref.windowStartMs, ref.windowDurationMs)
          }
        }
        val rawWords = whisper.transcribeBalanced(modelFile, pcm, DesktopWhisperEngine.defaultThreads())
        val shifted = rawWords.map { SpeechWord(it.text, it.startMs + ref.windowStartMs, it.endMs + ref.windowStartMs) }
        val matched = matcher?.align(shifted, targetIdx).orEmpty()
        if (matched.isEmpty()) {
          // Even if acoustic match failed, anchor chapter hint and queue playhead window retry.
          if (targetSentence != null) {
            chapterHint = targetSentence.chapterIndex
            store.setChapterHint(ref.target.track, targetSentence.chapterIndex)
          }
          val winStart = (ref.positionMs / 20_000L) * 20_000L
          store.retryWindow(ref.target.track, book.id, winStart, winStart + 20_000L, clearTimingsInWindow = false)
          restingAtHorizon = false
          mutable.update {
            it.copy(
              correction = it.correction.copy(
                phase = SyncCorrectionPhase.ERROR,
                message = "Could not match speech at that spot. Try another sentence nearby or Retry.",
                canRetry = true,
              )
            )
          }
          return@launch
        }
        val winStart = (ref.positionMs / 20_000L) * 20_000L
        val winEnd = minOf(winStart + 20_000L, ref.durationMs)
        val filtered = filterMonotonic(matched, excludeRange = winStart until winEnd)
        store.replaceWindowTimings(ref.target.track, book.id, winStart, winEnd, filtered, complete = true, persistText = false)
        baseTimings.entries.removeAll { (_, l) ->
          val mid = (l.startTimeMs + l.endTimeMs) / 2L
          l.startTimeMs in winStart until winEnd || mid in winStart until winEnd
        }
        filtered.forEach { baseTimings[it.id] = it }
        if (targetSentence != null) {
          chapterHint = targetSentence.chapterIndex
        }
        val updatedLines = buildDisplayLines(book.source, sentences, baseTimings, ref.durationMs)
        val matchedTarget = updatedLines.firstOrNull { it.id == ref.target.sentenceId && it.isTimed }
        val nextOffset = if (matchedTarget != null) {
          ReadAlongTimeline.calibration(matchedTarget, ref.positionMs)
        } else mutable.value.offsetMs
        store.setCorrection(ref.target.track, book.id, nextOffset, chapterHint)
        val livePos = lastTrack?.positionMs ?: ref.positionMs
        val windows = store.windows(ref.target.track, book.id)
        val cov = ReadAlongTimeline.computeSyncCoverage(
          windows = windows,
          positionMs = livePos,
          durationMs = ref.durationMs,
          matchedSentences = baseTimings.size,
          totalBookSentences = sentences.size,
          isSyncingNow = false,
          syncPausedReason = null,
          syncSpeedRatio = lastSyncSpeedRatio,
          playbackSpeed = lastTrack?.speed ?: 1f,
        )
        restingAtHorizon = false
        mutable.update {
          it.copy(
            phase = ReadAlongPhase.READY,
            lines = updatedLines,
            offsetMs = nextOffset,
            activeLineIndex = ReadAlongTimeline.activeIndex(updatedLines, livePos, nextOffset),
            matchedSentences = baseTimings.size,
            syncCoverage = cov,
            canUndoCorrection = true,
            correction = SyncCorrectionState(
              phase = SyncCorrectionPhase.APPLIED,
              target = ref.target,
              event = ++correctionEventSeq,
            ),
          )
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        mutable.update {
          it.copy(
            correction = it.correction.copy(
              phase = SyncCorrectionPhase.ERROR,
              message = t.message ?: "Sync matching failed.",
              canRetry = true,
            )
          )
        }
      }
    }
  }

  fun undoSyncCorrection() {
    val snap = undoSnapshot ?: return
    val track = mutable.value.track ?: return
    val bookId = mutable.value.bookId ?: return
    undoSnapshot = null
    chapterHint = snap.chapterHint
    store.setCorrection(track, bookId, snap.offsetMs, snap.chapterHint)
    val pos = lastTrack?.positionMs ?: 0L
    mutable.update {
      it.copy(
        offsetMs = snap.offsetMs,
        activeLineIndex = ReadAlongTimeline.activeIndex(it.lines, pos, snap.offsetMs),
        canUndoCorrection = false,
      )
    }
  }

  fun resetSyncCorrection() {
    val track = mutable.value.track ?: return
    val bookId = mutable.value.bookId ?: return
    undoSnapshot = UndoSnapshot(mutable.value.offsetMs, chapterHint)
    chapterHint = null
    store.setCorrection(track, bookId, 0L, null)
    val pos = lastTrack?.positionMs ?: 0L
    mutable.update {
      it.copy(
        offsetMs = 0L,
        activeLineIndex = ReadAlongTimeline.activeIndex(it.lines, pos, 0L),
        canUndoCorrection = true,
      )
    }
  }

  fun chooseChapter(chapter: EpubChapter) {
    val track = mutable.value.track ?: return
    val book = currentBook ?: return
    chapterHint = chapter.index
    store.setChapterHint(track, chapter.index)
    restingAtHorizon = false
    if (estimatedMode) {
      val dur = lastTrack?.durationMs ?: 0L
      val updatedLines = buildDisplayLines(book.source, sentences, baseTimings, dur)
      mutable.update {
        it.copy(
          lines = updatedLines,
          activeLineIndex = ReadAlongTimeline.activeIndex(updatedLines, lastTrack?.positionMs ?: 0L, it.offsetMs),
        )
      }
    }
  }

  fun useEstimatedTiming() {
    val book = currentBook ?: return
    val dur = lastTrack?.durationMs ?: 0L
    if (dur <= 0L) return
    estimatedMode = true
    val updatedLines = buildDisplayLines(book.source, sentences, baseTimings, dur)
    val pos = lastTrack?.positionMs ?: 0L
    mutable.update {
      it.copy(
        source = TextSyncSource.EPUB_PACED,
        lines = updatedLines,
        activeLineIndex = ReadAlongTimeline.activeIndex(updatedLines, pos, it.offsetMs),
      )
    }
  }

  fun useNarrationTiming() {
    val book = currentBook ?: return
    estimatedMode = false
    val dur = lastTrack?.durationMs ?: 0L
    val updatedLines = buildDisplayLines(book.source, sentences, baseTimings, dur)
    val pos = lastTrack?.positionMs ?: 0L
    restingAtHorizon = false
    mutable.update {
      it.copy(
        source = book.source,
        lines = updatedLines,
        activeLineIndex = ReadAlongTimeline.activeIndex(updatedLines, pos, it.offsetMs),
      )
    }
  }

  fun adjustOffset(deltaMs: Long) {
    val track = mutable.value.track ?: return
    val bookId = mutable.value.bookId ?: return
    val next = mutable.value.offsetMs + deltaMs
    store.setOffset(track, next, bookId)
    val pos = lastTrack?.positionMs ?: 0L
    mutable.update {
      it.copy(
        offsetMs = next,
        activeLineIndex = ReadAlongTimeline.activeIndex(it.lines, pos, next),
      )
    }
  }

  /** Direct 1-click sync (used by right-click "Sync audio to this sentence"). */
  fun syncHere(sentenceId: Long) {
    val snap = lastTrack ?: return
    val target = mutable.value.syncTarget(sentenceId) ?: return
    applySyncNow(target, snap.positionMs, snap.durationMs)
  }

  fun onSyncModeChanged() {
    restingAtHorizon = false
    val full = preferences.syncMode.value == SyncMode.FULL_TRACK
    if (currentBook?.source == TextSyncSource.WHISPER_SCRIPT) {
      mutable.update { it.copy(transcribingFullTrack = full) }
    }
  }

  fun retryCurrentPassage() {
    val snap = lastTrack ?: return
    val book = currentBook ?: return
    val track = mutable.value.track ?: return
    if (snap.durationMs <= 0L) return
    val base = (snap.positionMs.coerceAtLeast(0L) / 20_000L) * 20_000L
    val spanEnd = minOf(base + 40_000L, snap.durationMs)
    consecutiveDecodeErrors = 0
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
          autoRetriedHoleWindows -= cursor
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
      if (mutable.value.phase == ReadAlongPhase.ERROR) {
        mutable.update { it.copy(phase = ReadAlongPhase.READY, message = null) }
      }
    }
  }

  // ---------- Book Navigation & Search ----------

  fun searchInBook(rawQuery: String, limit: Int = 80): List<ReaderSearchHit> {
    val q = rawQuery.trim()
    if (q.length < 2) return emptyList()
    val lines = mutable.value.lines
    if (lines.isEmpty()) return emptyList()
    val sentenceById = HashMap<Long, BookSentence>(sentences.size)
    sentences.forEach { sentenceById[it.id] = it }
    val hits = ArrayList<ReaderSearchHit>()
    for (line in lines) {
      if (line.text.contains(q, ignoreCase = true)) {
        val meta = sentenceById[line.id]
        hits += ReaderSearchHit(
          sentenceId = line.id,
          chapterIndex = meta?.chapterIndex ?: 1,
          chapterTitle = meta?.chapterTitle ?: mutable.value.title.orEmpty(),
          text = line.text,
          startTimeMs = line.startTimeMs,
          isTimed = line.isTimed,
        )
        if (hits.size >= limit) break
      }
    }
    return hits
  }

  fun firstSentenceIdForChapter(chapterIndex: Int): Long? =
    sentences.firstOrNull { it.chapterIndex == chapterIndex }?.id

  fun hasMultiChapterScripts(): Boolean {
    val infoHash = mutable.value.track?.infoHash ?: return false
    return store.scriptChaptersForTorrent(infoHash).size > 1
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

  // ---------- Background Sync Scheduler ----------

  private fun resolveAudioSource(snapshot: DesktopTrackSnapshot): String {
    val local = localFileResolver?.invoke(snapshot.infoHash, snapshot.fileIndex)
    if (local != null && local.isFile) return local.absolutePath
    return snapshot.audioSourceUrlOrPath
  }

  private fun autoHealEmptyWindowIfNeeded(
    track: ReadAlongTrack,
    book: StoredReadAlongBook,
    activeWinStart: Long,
    durationMs: Long,
  ): Boolean {
    if (book.source != TextSyncSource.NARRATION) return false
    if (activeWinStart in autoRetriedHoleWindows) return false
    val winEnd = minOf(activeWinStart + 20_000L, durationMs)
    val hasAnyTimingInWindow = baseTimings.values.any { l ->
      l.isTimed && (l.startTimeMs in activeWinStart until winEnd || (l.startTimeMs + l.endTimeMs) / 2L in activeWinStart until winEnd)
    }
    if (hasAnyTimingInWindow) return false
    autoRetriedHoleWindows += activeWinStart
    retryReplaceWindowStarts += activeWinStart
    store.retryWindowsRange(track, book.id, activeWinStart, winEnd, clearTimingsInRange = false)
    Log.i(TAG, "Auto-healing empty legacy window [$activeWinStart..$winEnd)")
    return true
  }

  private suspend fun syncSchedulerLoop() {
    while (scope.isActive) {
      delay(800)
      val snap = lastTrack ?: continue
      val book = currentBook ?: continue
      if (estimatedMode) continue
      if (book.source != TextSyncSource.NARRATION && book.source != TextSyncSource.WHISPER_SCRIPT) continue
      val mode = preferences.syncMode.value
      val fullTrack = mode == SyncMode.FULL_TRACK
      if (!readerVisible && !fullTrack) continue
      if (snap.durationMs <= 0L) continue
      if (mutable.value.correction.phase == SyncCorrectionPhase.MATCHING) continue
      val tier = preferences.speechModelTier.value
      val modelFile = models.activeFile(tier)
      if (!modelFile.isFile) continue

      val track = ReadAlongTrack(snap.infoHash, snap.fileIndex)
      val activeWinStart = (snap.positionMs.coerceAtLeast(0L) / 20_000L) * 20_000L
      var windows = store.windows(track, book.id)
      val activeSyncedBefore = windows.any { activeWinStart in it.first until it.last }
      if (activeSyncedBefore && autoHealEmptyWindowIfNeeded(track, book, activeWinStart, snap.durationMs)) {
        windows = store.windows(track, book.id)
      }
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
        val pausedReason = when {
          !snap.isPlaying && mode == SyncMode.PLAYHEAD_ONLY && activeSynced -> "Paused (Playhead mode)"
          nextStart == null && aheadMs > 0L -> "Synced ahead — resting"
          else -> null
        }
        if (mutable.value.syncCoverage?.syncPausedReason != pausedReason) {
          mutable.update { st ->
            st.copy(syncCoverage = st.syncCoverage?.copy(syncPausedReason = pausedReason))
          }
        }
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
      val audioSource = resolveAudioSource(snapshot)
      val pcm = runInterruptible(Dispatchers.IO) {
        FfmpegAudioDecoder.decodeWindow(audioSource, decodeStart, decodeDur)
      }
      val rawWords = if (isScript) {
        whisper.transcribeBalanced(modelFile, pcm, DesktopWhisperEngine.defaultThreads())
      } else {
        whisper.transcribeBalanced(modelFile, pcm, DesktopWhisperEngine.defaultThreads())
      }
      val shifted = rawWords.map { SpeechWord(it.text, it.startMs + decodeStart, it.endMs + decodeStart) }
      val elapsedMs = ((System.nanoTime() - wallStart) / 1_000_000L).coerceAtLeast(1L)
      lastSyncSpeedRatio = (decodeDur.toFloat() / elapsedMs.toFloat()).coerceIn(0.1f, 50f)
      consecutiveDecodeErrors = 0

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
        val updatedLines = buildDisplayLines(book.source, sentences, baseTimings, snapshot.durationMs)
        // CRITICAL: For EPUB/PDF/FB2 NARRATION, keep cachedParagraphs untouched so FlowingReader
        // NEVER recreates its sentence->paragraph map or cancels Follow-Narration mid-scroll!
        val updatedParagraphs = if (isScript) {
          val chapterTitle = book.book.chapters.firstOrNull()?.title ?: book.book.title
          sentences = updatedLines.map { BookSentence(it.id, 1, chapterTitle, it.text, it.isParagraphStart) }
          readerParagraphs(updatedLines, book.source).also { cachedParagraphs = it }
        } else {
          cachedParagraphs
        }
        val windows = store.windows(track, book.id)
        val livePos = lastTrack?.positionMs ?: snapshot.positionMs
        val cov = ReadAlongTimeline.computeSyncCoverage(
          windows = windows,
          positionMs = livePos,
          durationMs = snapshot.durationMs,
          matchedSentences = baseTimings.size,
          totalBookSentences = sentences.size,
          isSyncingNow = false,
          syncPausedReason = null,
          syncSpeedRatio = lastSyncSpeedRatio,
          playbackSpeed = lastTrack?.speed ?: 1f,
        )
        val stickyGap = if (isScript) SCRIPT_STICKY_GAP_MS else Long.MAX_VALUE
        mutable.update {
          it.copy(
            phase = ReadAlongPhase.READY,
            lines = updatedLines,
            paragraphs = updatedParagraphs,
            activeLineIndex = ReadAlongTimeline.activeIndex(updatedLines, livePos, it.offsetMs, maxStickyGapMs = stickyGap),
            matchedSentences = baseTimings.size,
            alignmentAttempted = true,
            preparingAhead = false,
            syncCoverage = cov,
            syncProgress = cov.trackTimedRatio.takeIf { r -> r > 0f },
            analysisMillis = elapsedMs,
          )
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      consecutiveDecodeErrors++
      Log.w(TAG, "Window sync failed at $windowStartMs ms (#$consecutiveDecodeErrors): ${t.message}")
      val isScriptEmptyError = isScript && baseTimings.isEmpty() && consecutiveDecodeErrors >= 3
      mutable.update { st ->
        st.copy(
          preparingAhead = false,
          alignmentAttempted = true,
          phase = if (isScriptEmptyError) ReadAlongPhase.ERROR else st.phase,
          message = if (isScriptEmptyError) (t.message ?: "Could not decode audio for script generation.") else st.message,
          syncCoverage = st.syncCoverage?.copy(
            isSyncingNow = false,
            syncPausedReason = "Waiting for audio buffer…",
          ),
        )
      }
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
    correctionJob?.cancel()
    scope.cancel()
    whisper.close()
  }

  companion object {
    private const val TAG = "DesktopReadAlong"
    private const val SCRIPT_STICKY_GAP_MS = 12_000L
  }
}
