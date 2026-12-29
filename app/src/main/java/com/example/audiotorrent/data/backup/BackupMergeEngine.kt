package com.example.audiotorrent.data.backup

import com.example.audiotorrent.data.lyrics.BookImageUtils
import com.example.audiotorrent.data.lyrics.TextSyncSource
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Pure-Kotlin export filtering and non-destructive side-by-side merge planner.
 * Shared verbatim between Android (`:app`) and Windows Desktop (`:desktop`).
 */
object BackupMergeEngine {

  private val SCRIPT_SOURCE = TextSyncSource.WHISPER_SCRIPT.name

  private fun resolveCleanTitle(meta: BackupCatalogMetaRecord?): String? {
    if (meta == null) return null
    meta.catalogBookJson?.takeIf { it.isNotBlank() }?.let { raw ->
      val parsed = runCatching { JSONObject(raw).optString("title", "").trim() }.getOrNull()
      if (!parsed.isNullOrBlank()) return parsed
    }
    return meta.title?.trim()?.takeIf { it.isNotBlank() }
  }

  fun buildExportPreview(snapshot: BackupSnapshot): BackupExportPreview {
    val metaByHash = snapshot.catalogMeta
      .mapNotNull { m -> normalizeBackupInfoHash(m.infoHash)?.let { it to m } }
      .toMap()

    val nonScriptBooksByHash = HashMap<String, Int>()
    val scriptHashes = HashSet<String>()
    snapshot.readAlongBooks.forEach { b ->
      val h = normalizeBackupInfoHash(b.infoHash) ?: return@forEach
      if (b.source == SCRIPT_SOURCE) {
        scriptHashes += h
      } else {
        nonScriptBooksByHash[h] = (nonScriptBooksByHash[h] ?: 0) + 1
      }
    }

    val progressByHash = HashMap<String, Int>()
    snapshot.playbackStates.forEach { s ->
      val h = normalizeBackupInfoHash(s.infoHash) ?: return@forEach
      progressByHash[h] = (progressByHash[h] ?: 0) + 1
    }
    snapshot.history.forEach { hEntry ->
      val h = normalizeBackupInfoHash(hEntry.infoHash) ?: return@forEach
      progressByHash[h] = (progressByHash[h] ?: 0) + 1
    }

    val bookmarksByHash = HashMap<String, Int>()
    snapshot.bookmarks.forEach { b ->
      val h = normalizeBackupInfoHash(b.infoHash) ?: return@forEach
      bookmarksByHash[h] = (bookmarksByHash[h] ?: 0) + 1
    }

    val syncByHash = HashMap<String, Int>()
    snapshot.readAlongTimings.forEach { t ->
      val h = normalizeBackupInfoHash(t.infoHash) ?: return@forEach
      syncByHash[h] = (syncByHash[h] ?: 0) + 1
    }
    snapshot.readAlongTracks.forEach { t ->
      if (t.offsetMs != 0L || t.chapterHint != null) {
        val h = normalizeBackupInfoHash(t.infoHash) ?: return@forEach
        syncByHash[h] = (syncByHash[h] ?: 0) + 1
      }
    }

    val perBookStats = LinkedHashMap<String, BackupBookStats>()
    val books = snapshot.torrents
      .mapNotNull { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@mapNotNull null
        val raBookCount = nonScriptBooksByHash[hash] ?: 0
        val raSyncCount = syncByHash[hash] ?: 0
        val hasScript = hash in scriptHashes && raSyncCount > 0
        val stats = BackupBookStats(
          progressCount = progressByHash[hash] ?: 0,
          bookmarkCount = bookmarksByHash[hash] ?: 0,
          readAlongBookCount = raBookCount,
          readAlongSyncCount = raSyncCount,
          hasScript = hasScript,
        )
        perBookStats[hash] = stats
        BackupBookSummary(
          infoHash = hash,
          title = resolveCleanTitle(metaByHash[hash]) ?: t.name.ifBlank { hash.take(12) },
          isDirectHttp = hash.startsWith("http:"),
          hasReadAlong = raBookCount > 0,
          hasScript = hasScript,
          stats = stats,
        )
      }
      .sortedBy { it.title.lowercase(Locale.ROOT) }

    val totalProgress = snapshot.playbackStates.size + snapshot.history.size
    val totalBookmarks = snapshot.bookmarks.size
    val totalRaBooks = snapshot.readAlongBooks.count { it.source != SCRIPT_SOURCE }
    val totalRaSync = snapshot.readAlongTimings.size +
      snapshot.readAlongTracks.count { it.offsetMs != 0L || it.chapterHint != null }

    val counts = LinkedHashMap<BackupSection, Int>()
    counts[BackupSection.LIBRARY] = books.size
    counts[BackupSection.PROGRESS] = totalProgress
    counts[BackupSection.BOOKMARKS] = totalBookmarks
    counts[BackupSection.WISHLIST] = snapshot.wishlist.size
    counts[BackupSection.SEARCHES] = snapshot.searches.size
    counts[BackupSection.READ_ALONG_BOOKS] = totalRaBooks
    counts[BackupSection.READ_ALONG_SYNC] = totalRaSync
    counts[BackupSection.PREFERENCES] = if (snapshot.preferences != null) 1 else 0
    return BackupExportPreview(books = books, counts = counts, perBookStats = perBookStats)
  }

  fun buildExportPayload(
    snapshot: BackupSnapshot,
    options: BackupExportOptions,
    appVersion: String,
    platform: BackupPlatform,
    nowMs: Long = System.currentTimeMillis(),
  ): BackupPayload {
    val requested = options.selectedSections
    val normalizedBookFilter = options.selectedBookHashes
      ?.mapNotNull(::normalizeBackupInfoHash)
      ?.toSet()

    fun matchesBook(rawHash: String): Boolean {
      val hash = normalizeBackupInfoHash(rawHash) ?: return false
      return normalizedBookFilter == null || hash in normalizedBookFilter
    }

    val knownTorrentHashes = snapshot.torrents.mapNotNullTo(HashSet()) { normalizeBackupInfoHash(it.infoHash) }

    val torrents = if (BackupSection.LIBRARY in requested) {
      snapshot.torrents.mapNotNull { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        t.copy(infoHash = hash)
      }
    } else emptyList()

    val directTracks = if (BackupSection.LIBRARY in requested) {
      snapshot.directTracks.mapNotNull { d ->
        val bookId = normalizeBackupInfoHash(d.bookId) ?: return@mapNotNull null
        if (!matchesBook(bookId)) return@mapNotNull null
        d.copy(bookId = bookId)
      }
    } else emptyList()

    // Restrict catalogMeta to books actually present in torrents so stale leftover prefs never leak.
    val catalogMeta = if (BackupSection.LIBRARY in requested) {
      snapshot.catalogMeta.mapNotNull { c ->
        val hash = normalizeBackupInfoHash(c.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        if (hash !in knownTorrentHashes) return@mapNotNull null
        c.copy(infoHash = hash)
      }
    } else emptyList()

    val playbackStates = if (BackupSection.PROGRESS in requested) {
      snapshot.playbackStates.mapNotNull { s ->
        val hash = normalizeBackupInfoHash(s.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        s.copy(infoHash = hash)
      }
    } else emptyList()

    val history = if (BackupSection.PROGRESS in requested) {
      snapshot.history.mapNotNull { h ->
        val hash = normalizeBackupInfoHash(h.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        h.copy(infoHash = hash)
      }
    } else emptyList()

    val bookmarks = if (BackupSection.BOOKMARKS in requested) {
      snapshot.bookmarks.mapNotNull { b ->
        val hash = normalizeBackupInfoHash(b.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        b.copy(infoHash = hash)
      }
    } else emptyList()

    val wishlist = if (BackupSection.WISHLIST in requested) snapshot.wishlist else emptyList()
    val searches = if (BackupSection.SEARCHES in requested) snapshot.searches else emptyList()

    // Separate companion EPUB/PDF/FB2/TXT/LRC/SRT books from Whisper generated scripts.
    val allNormalizedRaBooks = snapshot.readAlongBooks.mapNotNull { b ->
      val hash = normalizeBackupInfoHash(b.infoHash) ?: return@mapNotNull null
      if (!matchesBook(hash)) return@mapNotNull null
      b.copy(infoHash = hash)
    }
    val nonScriptRaBooks = allNormalizedRaBooks.filter { it.source != SCRIPT_SOURCE }
    val scriptRaBooksAll = allNormalizedRaBooks.filter { it.source == SCRIPT_SOURCE }
    val nonScriptBookIds = nonScriptRaBooks.mapTo(HashSet()) { it.id }
    val scriptBookIdsAll = scriptRaBooksAll.mapTo(HashSet()) { it.id }

    // Precompute tracks that carry real sync data (timings, windows, non-zero offsets, chapter hints, or scripts).
    val normalizedAllTimings = snapshot.readAlongTimings.mapNotNull { t ->
      val hash = normalizeBackupInfoHash(t.infoHash) ?: return@mapNotNull null
      if (!matchesBook(hash)) return@mapNotNull null
      t.copy(infoHash = hash)
    }
    val normalizedAllWindows = snapshot.readAlongWindows.mapNotNull { w ->
      val hash = normalizeBackupInfoHash(w.infoHash) ?: return@mapNotNull null
      if (!matchesBook(hash)) return@mapNotNull null
      w.copy(infoHash = hash)
    }
    val trackKeysWithSyncData = HashSet<Triple<String, Int, String>>().apply {
      normalizedAllTimings.forEach { add(Triple(it.infoHash, it.fileIndex, it.bookId)) }
      normalizedAllWindows.forEach { add(Triple(it.infoHash, it.fileIndex, it.bookId)) }
    }

    val readAlongSyncRequested = BackupSection.READ_ALONG_SYNC in requested
    val readAlongBooksRequested = BackupSection.READ_ALONG_BOOKS in requested

    val readAlongTracks = if (readAlongSyncRequested) {
      snapshot.readAlongTracks.mapNotNull { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        val key = Triple(hash, t.fileIndex, t.bookId)
        val hasSync = key in trackKeysWithSyncData || t.offsetMs != 0L || t.chapterHint != null
        val includeForLegacyCompat = readAlongBooksRequested && t.bookId in nonScriptBookIds
        if (!hasSync && !includeForLegacyCompat) return@mapNotNull null
        t.copy(infoHash = hash)
      }
    } else emptyList()
    val includedSyncTrackKeys = readAlongTracks.mapTo(HashSet()) { Triple(it.infoHash, it.fileIndex, it.bookId) }

    val readAlongTimings = if (readAlongSyncRequested) {
      normalizedAllTimings.filter { Triple(it.infoHash, it.fileIndex, it.bookId) in includedSyncTrackKeys }
    } else emptyList()

    val readAlongWindows = if (readAlongSyncRequested) {
      normalizedAllWindows.filter { Triple(it.infoHash, it.fileIndex, it.bookId) in includedSyncTrackKeys }
    } else emptyList()

    val activeScriptBookIds = if (readAlongSyncRequested) {
      val referenced = readAlongTracks.mapTo(HashSet()) { it.bookId }
      scriptBookIdsAll.intersect(referenced)
    } else emptySet()

    val scriptBooks = if (readAlongSyncRequested) {
      scriptRaBooksAll.filter { it.id in activeScriptBookIds }
    } else emptyList()

    val scriptChapters = if (readAlongSyncRequested && activeScriptBookIds.isNotEmpty()) {
      snapshot.readAlongChapters.filter { it.bookId in activeScriptBookIds }
    } else emptyList()

    // READ_ALONG_BOOKS carries non-script books + track attachment links (and includes scriptBooks
    // as well when BOTH sections are selected so legacy v0.9.0 clients remain 100% compatible).
    val readAlongBooks = if (readAlongBooksRequested) {
      if (readAlongSyncRequested && scriptBooks.isNotEmpty()) {
        nonScriptRaBooks + scriptBooks
      } else {
        nonScriptRaBooks
      }
    } else emptyList()
    val includedRaBookIds = readAlongBooks.mapTo(HashSet()) { it.id }

    val readAlongChapters = if (readAlongBooksRequested) {
      snapshot.readAlongChapters.filter { it.bookId in includedRaBookIds }
    } else emptyList()

    val readAlongImages = if (readAlongBooksRequested) {
      snapshot.readAlongImages.mapNotNull { img ->
        if (img.bookId !in includedRaBookIds) return@mapNotNull null
        val fileName = img.localFilePath
          ?.substringAfterLast('/')
          ?.substringAfterLast('\\')
          ?.takeIf { it.isNotBlank() && it != ".." && it != "." }
          ?: img.archivePath.substringAfterLast('/').substringAfterLast('\\').takeIf { it.isNotBlank() }
          ?: return@mapNotNull null
        val safeDir = safeBookDirName(img.bookId)
        img.copy(archivePath = "images/$safeDir/$fileName")
      }
    } else emptyList()

    // Lightweight book-to-track attachment links (offsetMs=0, chapterHint=null) so READ_ALONG_BOOKS
    // restores usable attached EPUBs even when READ_ALONG_SYNC is unchecked!
    val readAlongTrackLinks = if (readAlongBooksRequested && nonScriptBookIds.isNotEmpty()) {
      snapshot.readAlongTracks.mapNotNull { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        if (t.bookId !in nonScriptBookIds) return@mapNotNull null
        BackupReadAlongTrackRecord(
          infoHash = hash,
          fileIndex = t.fileIndex,
          bookId = t.bookId,
          offsetMs = 0L,
          chapterHint = null,
        )
      }
    } else emptyList()

    val preferences = if (BackupSection.PREFERENCES in requested) snapshot.preferences else null

    // Compute exact truthful counts and prune 0-count non-preference sections from the archive.
    val syncItemCount = readAlongTimings.size +
      readAlongTracks.count { it.offsetMs != 0L || it.chapterHint != null }
    val nonScriptBookCount = if (readAlongBooksRequested) nonScriptRaBooks.size else 0

    val counts = LinkedHashMap<BackupSection, Int>()
    val effectiveSelected = LinkedHashSet<BackupSection>()

    if (BackupSection.LIBRARY in requested && torrents.isNotEmpty()) {
      effectiveSelected += BackupSection.LIBRARY
      counts[BackupSection.LIBRARY] = torrents.size
    }
    if (BackupSection.PROGRESS in requested && (playbackStates.isNotEmpty() || history.isNotEmpty())) {
      effectiveSelected += BackupSection.PROGRESS
      counts[BackupSection.PROGRESS] = playbackStates.size + history.size
    }
    if (BackupSection.BOOKMARKS in requested && bookmarks.isNotEmpty()) {
      effectiveSelected += BackupSection.BOOKMARKS
      counts[BackupSection.BOOKMARKS] = bookmarks.size
    }
    if (BackupSection.WISHLIST in requested && wishlist.isNotEmpty()) {
      effectiveSelected += BackupSection.WISHLIST
      counts[BackupSection.WISHLIST] = wishlist.size
    }
    if (BackupSection.SEARCHES in requested && searches.isNotEmpty()) {
      effectiveSelected += BackupSection.SEARCHES
      counts[BackupSection.SEARCHES] = searches.size
    }
    if (readAlongBooksRequested && nonScriptBookCount > 0) {
      effectiveSelected += BackupSection.READ_ALONG_BOOKS
      counts[BackupSection.READ_ALONG_BOOKS] = nonScriptBookCount
    }
    if (readAlongSyncRequested && (syncItemCount > 0 || scriptBooks.isNotEmpty())) {
      effectiveSelected += BackupSection.READ_ALONG_SYNC
      counts[BackupSection.READ_ALONG_SYNC] = maxOf(syncItemCount, scriptBooks.size)
    }
    if (BackupSection.PREFERENCES in requested && preferences != null) {
      effectiveSelected += BackupSection.PREFERENCES
      counts[BackupSection.PREFERENCES] = 1
    }

    // Build per-book summaries + stats across ALL exported book-scoped data (including history & catalogMeta).
    val metaByHash = snapshot.catalogMeta
      .mapNotNull { m -> normalizeBackupInfoHash(m.infoHash)?.let { it to m } }
      .toMap()
    val readAlongHashes = nonScriptRaBooks.filter { readAlongBooksRequested }.mapTo(HashSet()) { it.infoHash }
    val exportedScriptHashes = scriptBooks.mapTo(HashSet()) { it.infoHash }

    val summaryHashes = LinkedHashSet<String>().apply {
      torrents.forEach { add(it.infoHash) }
      catalogMeta.forEach { add(it.infoHash) }
      playbackStates.forEach { add(it.infoHash) }
      history.forEach { add(it.infoHash) }
      bookmarks.forEach { add(it.infoHash) }
      readAlongHashes.forEach { add(it) }
      exportedScriptHashes.forEach { add(it) }
      readAlongTracks.forEach { add(it.infoHash) }
    }
    val titleLookup = buildMap {
      snapshot.torrents.forEach { t ->
        normalizeBackupInfoHash(t.infoHash)?.let { h ->
          put(h, resolveCleanTitle(metaByHash[h]) ?: t.name)
        }
      }
      allNormalizedRaBooks.forEach { b ->
        if (!containsKey(b.infoHash) && b.title.isNotBlank()) put(b.infoHash, b.title)
      }
    }

    val pbCountByHash = HashMap<String, Int>()
    playbackStates.forEach { pbCountByHash[it.infoHash] = (pbCountByHash[it.infoHash] ?: 0) + 1 }
    history.forEach { pbCountByHash[it.infoHash] = (pbCountByHash[it.infoHash] ?: 0) + 1 }
    val bmCountByHash = bookmarks.groupingBy { it.infoHash }.eachCount()
    val raBookCountByHash = if (readAlongBooksRequested) {
      nonScriptRaBooks.groupingBy { it.infoHash }.eachCount()
    } else emptyMap()
    val raSyncCountByHash = HashMap<String, Int>()
    readAlongTimings.forEach { raSyncCountByHash[it.infoHash] = (raSyncCountByHash[it.infoHash] ?: 0) + 1 }
    readAlongTracks.forEach {
      if (it.offsetMs != 0L || it.chapterHint != null) {
        raSyncCountByHash[it.infoHash] = (raSyncCountByHash[it.infoHash] ?: 0) + 1
      }
    }

    val bookSummaries = summaryHashes.map { hash ->
      val raBooksCnt = raBookCountByHash[hash] ?: 0
      val raSyncCnt = raSyncCountByHash[hash] ?: 0
      val hasScript = hash in exportedScriptHashes
      BackupBookSummary(
        infoHash = hash,
        title = titleLookup[hash]?.ifBlank { hash.take(12) } ?: hash.take(12),
        isDirectHttp = hash.startsWith("http:"),
        hasReadAlong = raBooksCnt > 0,
        hasScript = hasScript,
        stats = BackupBookStats(
          progressCount = pbCountByHash[hash] ?: 0,
          bookmarkCount = bmCountByHash[hash] ?: 0,
          readAlongBookCount = raBooksCnt,
          readAlongSyncCount = raSyncCnt,
          hasScript = hasScript,
        ),
      )
    }.sortedBy { it.title.lowercase(Locale.ROOT) }

    val manifest = BackupManifest(
      formatVersion = BackupArchive.FORMAT_VERSION,
      appVersion = appVersion,
      platform = platform,
      createdAt = nowMs,
      selectedSections = effectiveSelected,
      counts = counts,
      bookSummaries = bookSummaries,
    )

    return BackupPayload(
      manifest = manifest,
      torrents = torrents,
      directTracks = directTracks,
      catalogMeta = catalogMeta,
      playbackStates = playbackStates,
      history = history,
      bookmarks = bookmarks,
      wishlist = wishlist,
      searches = searches,
      readAlongBooks = if (BackupSection.READ_ALONG_BOOKS in effectiveSelected) readAlongBooks else emptyList(),
      readAlongChapters = if (BackupSection.READ_ALONG_BOOKS in effectiveSelected) readAlongChapters else emptyList(),
      readAlongImages = if (BackupSection.READ_ALONG_BOOKS in effectiveSelected) readAlongImages else emptyList(),
      readAlongTrackLinks = if (BackupSection.READ_ALONG_BOOKS in effectiveSelected) readAlongTrackLinks else emptyList(),
      readAlongTracks = if (BackupSection.READ_ALONG_SYNC in effectiveSelected) readAlongTracks else emptyList(),
      readAlongTimings = if (BackupSection.READ_ALONG_SYNC in effectiveSelected) readAlongTimings else emptyList(),
      readAlongWindows = if (BackupSection.READ_ALONG_SYNC in effectiveSelected) readAlongWindows else emptyList(),
      scriptBooks = if (BackupSection.READ_ALONG_SYNC in effectiveSelected) scriptBooks else emptyList(),
      scriptChapters = if (BackupSection.READ_ALONG_SYNC in effectiveSelected) scriptChapters else emptyList(),
      preferences = preferences,
    )
  }

  fun inspectForImport(
    manifest: BackupManifest,
    presentSections: Set<BackupSection>,
    localBooks: Map<String, String>,
    warnings: List<String> = emptyList(),
  ): BackupInspectResult {
    val normalizedLocal = localBooks.keys.mapNotNull(::normalizeBackupInfoHash).toSet()
    val overlapping = ArrayList<BackupBookSummary>()
    val newBooks = ArrayList<BackupBookSummary>()
    manifest.bookSummaries.forEach { summary ->
      if (summary.infoHash in normalizedLocal) overlapping += summary else newBooks += summary
    }
    return BackupInspectResult(
      manifest = manifest,
      availableSections = presentSections,
      newBooks = newBooks,
      overlappingBooks = overlapping,
      warnings = warnings,
    )
  }

  fun planMerge(
    local: BackupSnapshot,
    incoming: BackupPayload,
    options: BackupImportOptions,
    targetPlatform: BackupPlatform,
    targetImagesDir: File,
  ): BackupMergePlan {
    val selected = options.selectedSections
    val strategy = options.conflictStrategy
    val warnings = ArrayList<String>(incoming.warnings)
    val bookFilter = options.selectedBookHashes
      ?.mapNotNull(::normalizeBackupInfoHash)
      ?.toSet()

    fun matchesImportBook(hash: String): Boolean = bookFilter == null || hash in bookFilter

    val localTorrents = local.torrents
      .mapNotNull { t -> normalizeBackupInfoHash(t.infoHash)?.let { it to t.copy(infoHash = it) } }
      .toMap()
    val localHashes = localTorrents.keys
    val localDirectTrackKeys = local.directTracks
      .mapNotNullTo(HashSet()) { d -> normalizeBackupInfoHash(d.bookId)?.let { it to d.trackIndex } }
    val localMeta = local.catalogMeta
      .mapNotNull { m -> normalizeBackupInfoHash(m.infoHash)?.let { it to m.copy(infoHash = it) } }
      .toMap()
    val localPlayback = local.playbackStates
      .mapNotNull { s -> normalizeBackupInfoHash(s.infoHash)?.let { (it to s.fileIndex) to s.copy(infoHash = it) } }
      .toMap()
    // Maintain at most one playback_history entry per (infoHash, fileIndex).
    val localHistoryByTrack = HashMap<Pair<String, Int>, BackupHistoryRecord>()
    local.history.forEach { h ->
      val hash = normalizeBackupInfoHash(h.infoHash) ?: return@forEach
      val key = hash to h.fileIndex
      val prev = localHistoryByTrack[key]
      if (prev == null || h.playedAt > prev.playedAt) {
        localHistoryByTrack[key] = h.copy(infoHash = hash)
      }
    }
    val localBookmarkKeys = local.bookmarks.mapNotNullTo(HashSet()) { b ->
      normalizeBackupInfoHash(b.infoHash)?.let {
        BookmarkKey(it, b.fileIndex, b.positionMs, b.chapterTitle, b.note.orEmpty())
      }
    }
    val localWishlistIds = local.wishlist.mapTo(HashSet()) { it.infoHash.trim().lowercase(Locale.ROOT) }
    val localSearches = local.searches.associateBy { it.query.trim() }

    val localRaBooks = local.readAlongBooks.associateBy { it.id }
    val localRaTracks = local.readAlongTracks
      .mapNotNull { t -> normalizeBackupInfoHash(t.infoHash)?.let { (it to t.fileIndex) to t.copy(infoHash = it) } }
      .toMap()
    val localRaTimingKeys = local.readAlongTimings.mapNotNullTo(HashSet()) { t ->
      normalizeBackupInfoHash(t.infoHash)?.let { TimingKey(it, t.fileIndex, t.bookId, t.sentenceId) }
    }
    val localRaTimingCounts = local.readAlongTimings
      .mapNotNull { t -> normalizeBackupInfoHash(t.infoHash)?.let { Triple(it, t.fileIndex, t.bookId) } }
      .groupingBy { it }
      .eachCount()
    val localRaWindowKeys = local.readAlongWindows.mapNotNullTo(HashSet()) { w ->
      normalizeBackupInfoHash(w.infoHash)?.let { WindowKey(it, w.fileIndex, w.bookId, w.startMs) }
    }
    val localWindowsByTrack = HashMap<Triple<String, Int, String>, MutableList<LongRange>>()
    local.readAlongWindows.forEach { w ->
      val hash = normalizeBackupInfoHash(w.infoHash) ?: return@forEach
      localWindowsByTrack.getOrPut(Triple(hash, w.fileIndex, w.bookId)) { ArrayList() }
        .add(w.startMs..w.endMs)
    }

    val incomingLatestActivityByHash = HashMap<String, Long>()
    incoming.playbackStates.forEach { s ->
      val h = normalizeBackupInfoHash(s.infoHash) ?: return@forEach
      if (!matchesImportBook(h)) return@forEach
      val cur = incomingLatestActivityByHash[h] ?: 0L
      if (s.updatedAt > cur) incomingLatestActivityByHash[h] = s.updatedAt
    }
    val localLatestActivityByHash = HashMap<String, Long>()
    local.playbackStates.forEach { s ->
      val h = normalizeBackupInfoHash(s.infoHash) ?: return@forEach
      val cur = localLatestActivityByHash[h] ?: 0L
      if (s.updatedAt > cur) localLatestActivityByHash[h] = s.updatedAt
    }

    val torrentsToUpsert = ArrayList<BackupTorrentRecord>()
    val directTracksToInsert = ArrayList<BackupDirectTrackRecord>()
    val catalogMetaToApply = ArrayList<BackupCatalogMetaRecord>()
    val playbackStatesToUpsert = ArrayList<BackupPlaybackStateRecord>()
    val historyToUpsert = ArrayList<BackupHistoryRecord>()
    val bookmarksToInsert = ArrayList<BackupBookmarkRecord>()
    val wishlistToInsert = ArrayList<BackupWishlistRecord>()
    val searchesToUpsert = ArrayList<BackupSearchRecord>()

    val newTorrentHashes = LinkedHashSet<String>()
    val newDirectBookIds = LinkedHashSet<String>()
    val torrentHashesToReload = LinkedHashSet<String>()
    val updatedCoverUrls = LinkedHashMap<String, String>()
    val updatedCatalogHashes = LinkedHashSet<String>()
    val updatedPlaybackHashes = LinkedHashSet<String>()
    val updatedBookmarkHashes = LinkedHashSet<String>()
    val skippedHashes = HashSet<String>()
    val updatedHashes = HashSet<String>()
    val orphanedMissingBooks = LinkedHashSet<String>()

    // Pre-group valid incoming direct tracks so we reject empty direct-HTTP books cleanly.
    val incomingDirectByBook = HashMap<String, MutableList<BackupDirectTrackRecord>>()
    incoming.directTracks.forEach { d ->
      val bookId = normalizeBackupInfoHash(d.bookId) ?: return@forEach
      if (!matchesImportBook(bookId)) return@forEach
      if (d.trackIndex < 0 || !isValidBackupHttpUrl(d.audioUrl)) return@forEach
      incomingDirectByBook.getOrPut(bookId) { ArrayList() }.add(d.copy(bookId = bookId))
    }

    // 1. Library & Sources
    if (BackupSection.LIBRARY in selected) {
      incoming.torrents.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        val existing = localTorrents[hash]
        if (existing == null) {
          if (hash.startsWith("http:")) {
            if (incomingDirectByBook[hash].isNullOrEmpty()) {
              warnings += "Skipped direct-HTTP book '${inc.name}' because no playable audio chapters were included."
              return@forEach
            }
            torrentsToUpsert += inc.copy(infoHash = hash)
            newDirectBookIds += hash
          } else {
            val hasTorrentSource = !inc.magnetUri.isNullOrBlank() ||
              (inc.torrentBytes != null && inc.torrentBytes.isNotEmpty())
            if (!hasTorrentSource) {
              warnings += "Skipped '${inc.name}' because the backup contains neither a magnet link nor .torrent metadata."
              return@forEach
            }
            torrentsToUpsert += inc.copy(infoHash = hash)
            newTorrentHashes += hash
            torrentHashesToReload += hash
          }
        } else if (strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
          skippedHashes += hash
        } else {
          val filledCover = if (existing.coverUrl.isNullOrBlank() && !inc.coverUrl.isNullOrBlank()) inc.coverUrl else existing.coverUrl
          val filledMagnet = if (existing.magnetUri.isNullOrBlank() && !inc.magnetUri.isNullOrBlank()) inc.magnetUri else existing.magnetUri
          val backfilledBytes = (existing.torrentBytes == null || existing.torrentBytes.isEmpty()) &&
            inc.torrentBytes != null && inc.torrentBytes.isNotEmpty()
          val filledBytes = if (backfilledBytes) inc.torrentBytes else existing.torrentBytes
          val changed = filledCover != existing.coverUrl || filledMagnet != existing.magnetUri || backfilledBytes
          if (changed) {
            torrentsToUpsert += existing.copy(coverUrl = filledCover, magnetUri = filledMagnet, torrentBytes = filledBytes)
            if (filledCover != existing.coverUrl && !filledCover.isNullOrBlank()) {
              updatedCoverUrls[hash] = filledCover
            }
            if (backfilledBytes && !hash.startsWith("http:")) {
              torrentHashesToReload += hash
            }
            updatedHashes += hash
          }
        }
      }
    }

    // All book-scoped sections below only apply to books that exist locally OR are being imported now.
    val availableTargetHashes = HashSet<String>(localHashes.size + newTorrentHashes.size + newDirectBookIds.size).apply {
      addAll(localHashes)
      addAll(newTorrentHashes)
      addAll(newDirectBookIds)
    }

    if (BackupSection.LIBRARY in selected) {
      // Direct-HTTP tracks: never overwrite local wanted or downloaded_bytes; only add missing tracks.
      incomingDirectByBook.forEach { (bookId, tracks) ->
        if (bookId !in availableTargetHashes) return@forEach
        if (bookId in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) return@forEach
        tracks.forEach { d ->
          if ((bookId to d.trackIndex) !in localDirectTrackKeys) {
            directTracksToInsert += d
            if (bookId in localHashes) updatedHashes += bookId
          }
        }
      }

      // Book catalog metadata (title, CatalogBook JSON, speed, scriptMode, sortOrder).
      incoming.catalogMeta.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        if (hash !in availableTargetHashes) return@forEach
        if (hash in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) return@forEach
        val existing = localMeta[hash]
        if (existing == null) {
          catalogMetaToApply += inc.copy(infoHash = hash)
          updatedCatalogHashes += hash
        } else {
          val incActivity = incomingLatestActivityByHash[hash] ?: 0L
          val locActivity = localLatestActivityByHash[hash] ?: 0L
          val incomingNewer = strategy == BackupConflictStrategy.PREFER_NEWER && when {
            incActivity > 0L || locActivity > 0L -> incActivity > locActivity
            else -> incoming.manifest.createdAt > (localTorrents[hash]?.addedAt ?: 0L)
          }
          val nextTitle = if (existing.title.isNullOrBlank()) inc.title else existing.title
          val nextBookJson = if (existing.catalogBookJson.isNullOrBlank()) inc.catalogBookJson else existing.catalogBookJson
          val nextSpeed = when {
            existing.speed == null -> inc.speed
            incomingNewer && inc.speed != null -> inc.speed
            else -> existing.speed
          }
          val nextScript = when {
            existing.scriptMode == null -> inc.scriptMode
            incomingNewer && inc.scriptMode != null -> inc.scriptMode
            else -> existing.scriptMode
          }
          val nextSort = when {
            existing.sortOrder.isNullOrBlank() -> inc.sortOrder
            incomingNewer && !inc.sortOrder.isNullOrBlank() -> inc.sortOrder
            else -> existing.sortOrder
          }
          val merged = BackupCatalogMetaRecord(hash, nextTitle, nextBookJson, nextSpeed, nextScript, nextSort)
          if (merged != existing) {
            catalogMetaToApply += merged
            updatedCatalogHashes += hash
            if (hash in localHashes) updatedHashes += hash
          }
        }
      }
    }

    // 2. Listening Progress & History
    if (BackupSection.PROGRESS in selected) {
      incoming.playbackStates.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        if (hash !in availableTargetHashes) {
          orphanedMissingBooks += hash
          return@forEach
        }
        val isOverlap = hash in localHashes
        if (isOverlap && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
          skippedHashes += hash
          return@forEach
        }
        val key = hash to inc.fileIndex
        val existing = localPlayback[key]
        val shouldWrite = when {
          existing == null -> true
          strategy == BackupConflictStrategy.KEEP_MINE -> false
          strategy == BackupConflictStrategy.PREFER_NEWER -> shouldIncomingProgressWin(existing, inc)
          else -> false
        }
        if (shouldWrite) {
          playbackStatesToUpsert += inc.copy(infoHash = hash)
          updatedPlaybackHashes += hash
          if (isOverlap) updatedHashes += hash
        }
      }

      // Deduplicate incoming history per (hash, fileIndex) and merge against local per track.
      val latestIncomingHistory = LinkedHashMap<Pair<String, Int>, BackupHistoryRecord>()
      incoming.history.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        if (hash !in availableTargetHashes) {
          orphanedMissingBooks += hash
          return@forEach
        }
        if (hash in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
          skippedHashes += hash
          return@forEach
        }
        val key = hash to inc.fileIndex
        val prev = latestIncomingHistory[key]
        if (prev == null || inc.playedAt > prev.playedAt) {
          latestIncomingHistory[key] = inc.copy(infoHash = hash)
        }
      }
      latestIncomingHistory.forEach { (key, inc) ->
        val existing = localHistoryByTrack[key]
        val shouldWrite = when {
          existing == null -> true
          strategy == BackupConflictStrategy.KEEP_MINE -> false
          strategy == BackupConflictStrategy.PREFER_NEWER ->
            inc.playedAt > existing.playedAt ||
              (inc.playedAt == existing.playedAt && inc.positionMs > existing.positionMs)
          else -> false
        }
        if (shouldWrite) {
          historyToUpsert += inc
        }
      }
    }

    // 3. Bookmarks & Notes
    if (BackupSection.BOOKMARKS in selected) {
      val seenBookmarks = HashSet<BookmarkKey>(localBookmarkKeys)
      incoming.bookmarks.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        if (hash !in availableTargetHashes) {
          orphanedMissingBooks += hash
          return@forEach
        }
        if (hash in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
          skippedHashes += hash
          return@forEach
        }
        val key = BookmarkKey(hash, inc.fileIndex, inc.positionMs, inc.chapterTitle, inc.note.orEmpty())
        if (seenBookmarks.add(key)) {
          bookmarksToInsert += inc.copy(infoHash = hash)
          updatedBookmarkHashes += hash
        }
      }
    }

    // 4. Wishlist (global union)
    if (BackupSection.WISHLIST in selected) {
      val seenWishlist = HashSet<String>(localWishlistIds)
      incoming.wishlist.forEach { w ->
        val key = w.infoHash.trim().lowercase(Locale.ROOT)
        if (key.isNotBlank() && seenWishlist.add(key)) {
          wishlistToInsert += w.copy(infoHash = key)
        }
      }
    }

    // 5. Recent Searches (global union)
    if (BackupSection.SEARCHES in selected) {
      incoming.searches.forEach { s ->
        val q = s.query.trim()
        if (q.isBlank()) return@forEach
        val existing = localSearches[q]
        if (existing == null || s.searchedAt > existing.searchedAt) {
          searchesToUpsert += BackupSearchRecord(q, s.searchedAt)
        }
      }
    }

    // 6. Read-Along Books, Images, Track Links, Sync & Scripts
    val incomingRaBooksById = LinkedHashMap<String, BackupReadAlongBookRecord>()
    if (BackupSection.READ_ALONG_BOOKS in selected) {
      incoming.readAlongBooks.forEach { b ->
        val hash = normalizeBackupInfoHash(b.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        if (hash !in availableTargetHashes) {
          orphanedMissingBooks += hash
          return@forEach
        }
        incomingRaBooksById[b.id] = b.copy(infoHash = hash)
      }
    }
    if (BackupSection.READ_ALONG_SYNC in selected) {
      incoming.scriptBooks.forEach { b ->
        val hash = normalizeBackupInfoHash(b.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        if (hash !in availableTargetHashes) {
          orphanedMissingBooks += hash
          return@forEach
        }
        incomingRaBooksById.putIfAbsent(b.id, b.copy(infoHash = hash))
      }
    }

    val incomingRaChaptersByBook = HashMap<String, MutableList<BackupReadAlongChapterRecord>>()
    if (BackupSection.READ_ALONG_BOOKS in selected) {
      incoming.readAlongChapters.forEach { c ->
        incomingRaChaptersByBook.getOrPut(c.bookId) { ArrayList() }.add(c)
      }
    }
    if (BackupSection.READ_ALONG_SYNC in selected) {
      incoming.scriptChapters.forEach { c ->
        if (c.bookId !in incomingRaChaptersByBook) {
          incomingRaChaptersByBook.getOrPut(c.bookId) { ArrayList() }.add(c)
        }
      }
    }
    val incomingRaImagesByBook = if (BackupSection.READ_ALONG_BOOKS in selected) {
      incoming.readAlongImages.groupBy { it.bookId }
    } else emptyMap()

    val incomingTimingCounts = if (BackupSection.READ_ALONG_SYNC in selected) {
      incoming.readAlongTimings
        .mapNotNull { t ->
          val h = normalizeBackupInfoHash(t.infoHash) ?: return@mapNotNull null
          if (!matchesImportBook(h)) return@mapNotNull null
          Triple(h, t.fileIndex, t.bookId)
        }
        .groupingBy { it }
        .eachCount()
    } else emptyMap()

    // Merge candidate track links: sync tracks first (have offsets/hints), then book-attachment links.
    val candidateTracksByKey = LinkedHashMap<Pair<String, Int>, BackupReadAlongTrackRecord>()
    if (BackupSection.READ_ALONG_SYNC in selected) {
      incoming.readAlongTracks.forEach { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        candidateTracksByKey[hash to t.fileIndex] = t.copy(infoHash = hash)
      }
    }
    if (BackupSection.READ_ALONG_BOOKS in selected) {
      incoming.readAlongTrackLinks.forEach { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        candidateTracksByKey.putIfAbsent(hash to t.fileIndex, t.copy(infoHash = hash))
      }
    }

    val bookIdsToImport = LinkedHashSet<String>()
    val tracksToWrite = ArrayList<BackupReadAlongTrackRecord>()
    val trackKeysToClearSync = LinkedHashSet<Pair<String, Int>>()
    val allowedTimingTrackPairs = HashMap<Pair<String, Int>, String>()
    val affectedReadAlongHashes = LinkedHashSet<String>()
    var missingBookSyncTracks = 0

    candidateTracksByKey.values.forEach { inc ->
      val hash = inc.infoHash
      if (hash !in availableTargetHashes) {
        orphanedMissingBooks += hash
        return@forEach
      }
      if (hash in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
        skippedHashes += hash
        return@forEach
      }
      val trackKey = hash to inc.fileIndex
      val existing = localRaTracks[trackKey]
      val incBookAvailable = inc.bookId in localRaBooks || inc.bookId in incomingRaBooksById
      if (!incBookAvailable) {
        if (BackupSection.READ_ALONG_SYNC in selected) missingBookSyncTracks++
        return@forEach
      }

      when {
        existing == null -> {
          tracksToWrite += inc
          if (inc.bookId !in localRaBooks && inc.bookId in incomingRaBooksById) {
            bookIdsToImport += inc.bookId
          }
          if (BackupSection.READ_ALONG_SYNC in selected) {
            allowedTimingTrackPairs[trackKey] = inc.bookId
          }
          affectedReadAlongHashes += hash
        }
        existing.bookId == inc.bookId -> {
          if (BackupSection.READ_ALONG_SYNC in selected) {
            val incNewer = strategy == BackupConflictStrategy.PREFER_NEWER &&
              (incomingLatestActivityByHash[hash] ?: 0L) > (localLatestActivityByHash[hash] ?: 0L)
            val nextOffset = when {
              existing.offsetMs == 0L && inc.offsetMs != 0L -> inc.offsetMs
              incNewer && inc.offsetMs != 0L -> inc.offsetMs
              else -> existing.offsetMs
            }
            val nextHint = when {
              existing.chapterHint == null && inc.chapterHint != null -> inc.chapterHint
              incNewer && inc.chapterHint != null -> inc.chapterHint
              else -> existing.chapterHint
            }
            if (nextOffset != existing.offsetMs || nextHint != existing.chapterHint) {
              tracksToWrite += existing.copy(offsetMs = nextOffset, chapterHint = nextHint)
              affectedReadAlongHashes += hash
            }
            allowedTimingTrackPairs[trackKey] = inc.bookId
          }
        }
        else -> {
          // Different bookId attached locally. Under KEEP_MINE leave untouched (0 orphans!).
          // Under PREFER_NEWER, switch only when local has 0 timings and incoming has timings.
          val localTimed = localRaTimingCounts[Triple(hash, inc.fileIndex, existing.bookId)] ?: 0
          val incTimed = incomingTimingCounts[Triple(hash, inc.fileIndex, inc.bookId)] ?: 0
          if (strategy == BackupConflictStrategy.PREFER_NEWER && localTimed == 0 && incTimed > 0) {
            tracksToWrite += inc
            trackKeysToClearSync += trackKey
            if (inc.bookId !in localRaBooks && inc.bookId in incomingRaBooksById) {
              bookIdsToImport += inc.bookId
            }
            if (BackupSection.READ_ALONG_SYNC in selected) {
              allowedTimingTrackPairs[trackKey] = inc.bookId
            }
            affectedReadAlongHashes += hash
          }
        }
      }
    }

    // Legacy fallback: if a v0.9.0 backup exported READ_ALONG_BOOKS without trackLinks and without
    // READ_ALONG_SYNC, warn cleanly instead of inserting unreachable orphaned books.
    if (BackupSection.READ_ALONG_BOOKS in selected &&
      candidateTracksByKey.isEmpty() &&
      incomingRaBooksById.isNotEmpty()
    ) {
      warnings += "This older backup contains Read-Along text without track attachments; include Read-Along Sync & Scripts when importing it."
    }

    if (missingBookSyncTracks > 0) {
      warnings += "Skipped sync timings for $missingBookSyncTracks track${if (missingBookSyncTracks == 1) "" else "s"} whose Read-Along book isn't attached yet (enable 'Read-Along Text & Images' to import the book too)."
    }

    val readAlongBooksToUpsert = ArrayList<BackupReadAlongBookRecord>()
    val readAlongChaptersToReplace = ArrayList<BackupReadAlongChapterRecord>()
    val readAlongImagesToReplace = ArrayList<BackupReadAlongImageRecord>()
    val imagePromotions = ArrayList<BackupImagePromotion>()
    val seenPromoDestPaths = HashSet<String>()

    bookIdsToImport.forEach { bookId ->
      val book = incomingRaBooksById[bookId] ?: return@forEach
      val hash = book.infoHash
      readAlongBooksToUpsert += book
      readAlongChaptersToReplace += incomingRaChaptersByBook[bookId].orEmpty()
      val safeDir = File(targetImagesDir, safeBookDirName(bookId))
      incomingRaImagesByBook[bookId].orEmpty().forEach { img ->
        val stagedPath = img.localFilePath ?: return@forEach
        val stagedFile = File(stagedPath)
        if (!stagedFile.isFile) {
          warnings += "Missing image file skipped for '${book.title}'."
          return@forEach
        }
        val destName = img.archivePath.substringAfterLast('/').substringAfterLast('\\')
          .takeIf { it.isNotBlank() && it != "." && it != ".." }
          ?: return@forEach
        val destFile = File(safeDir, destName)
        readAlongImagesToReplace += img.copy(localFilePath = destFile.absolutePath)
        // Deduplicate physical file promotions so repeated placements of the same image never delete it!
        if (seenPromoDestPaths.add(destFile.absolutePath)) {
          imagePromotions += BackupImagePromotion(stagedFile = stagedFile, destinationFile = destFile)
        }
      }
      affectedReadAlongHashes += hash
    }

    val timingsToInsert = ArrayList<BackupReadAlongTimingRecord>()
    val windowsToInsert = ArrayList<BackupReadAlongWindowRecord>()
    if (BackupSection.READ_ALONG_SYNC in selected) {
      val seenTimings = HashSet<TimingKey>(localRaTimingKeys)
      incoming.readAlongTimings.forEach { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        val trackKey = hash to t.fileIndex
        val allowedBookId = allowedTimingTrackPairs[trackKey] ?: return@forEach
        if (allowedBookId != t.bookId) return@forEach
        val replacing = trackKey in trackKeysToClearSync
        val isScript = (localRaBooks[t.bookId] ?: incomingRaBooksById[t.bookId])?.source == SCRIPT_SOURCE
        if (isScript && !replacing) {
          val localWins = localWindowsByTrack[Triple(hash, t.fileIndex, t.bookId)].orEmpty()
          if (localWins.isNotEmpty()) {
            val mid = (t.startMs + t.endMs) / 2L
            if (localWins.any { w -> mid >= w.first && mid < w.last }) {
              return@forEach
            }
          }
        }
        val key = TimingKey(hash, t.fileIndex, t.bookId, t.sentenceId)
        if (replacing || seenTimings.add(key)) {
          timingsToInsert += t.copy(infoHash = hash)
          affectedReadAlongHashes += hash
        }
      }

      val seenWindows = HashSet<WindowKey>(localRaWindowKeys)
      incoming.readAlongWindows.forEach { w ->
        val hash = normalizeBackupInfoHash(w.infoHash) ?: return@forEach
        if (!matchesImportBook(hash)) return@forEach
        val trackKey = hash to w.fileIndex
        val allowedBookId = allowedTimingTrackPairs[trackKey] ?: return@forEach
        if (allowedBookId != w.bookId) return@forEach
        val replacing = trackKey in trackKeysToClearSync
        val isScript = (localRaBooks[w.bookId] ?: incomingRaBooksById[w.bookId])?.source == SCRIPT_SOURCE
        if (isScript && !replacing) {
          val localWins = localWindowsByTrack[Triple(hash, w.fileIndex, w.bookId)].orEmpty()
          if (localWins.any { lw -> w.startMs < lw.last && w.endMs > lw.first }) {
            return@forEach
          }
        }
        val key = WindowKey(hash, w.fileIndex, w.bookId, w.startMs)
        if (replacing || seenWindows.add(key)) {
          windowsToInsert += w.copy(infoHash = hash)
          affectedReadAlongHashes += hash
        }
      }
    }

    if (orphanedMissingBooks.isNotEmpty()) {
      val n = orphanedMissingBooks.size
      warnings += "Skipped data for $n book${if (n == 1) "" else "s"} not in your library (enable 'Library & Sources' to add ${if (n == 1) "it" else "them"})."
    }

    // 7. Global Preferences (strictly opt-in + cross-platform normalized)
    val prefsToApply = if (BackupSection.PREFERENCES in selected && incoming.preferences != null) {
      normalizePreferencesForTarget(incoming.preferences, targetPlatform)
    } else null

    val summary = BackupImportSummary(
      booksAdded = newTorrentHashes.size + newDirectBookIds.size,
      booksUpdated = updatedHashes.size,
      booksSkipped = skippedHashes.size,
      progressMerged = playbackStatesToUpsert.size,
      historyAdded = historyToUpsert.size,
      bookmarksAdded = bookmarksToInsert.size,
      wishlistAdded = wishlistToInsert.size,
      searchesAdded = searchesToUpsert.size,
      readAlongBooksMerged = readAlongBooksToUpsert.count { it.source != SCRIPT_SOURCE },
      readAlongTimingsMerged = timingsToInsert.size,
      preferencesApplied = prefsToApply != null,
      warnings = warnings,
    )

    return BackupMergePlan(
      torrentsToUpsert = torrentsToUpsert,
      directTracksToInsert = directTracksToInsert,
      catalogMetaToApply = catalogMetaToApply,
      playbackStatesToUpsert = playbackStatesToUpsert,
      historyToInsert = historyToUpsert,
      bookmarksToInsert = bookmarksToInsert,
      wishlistToInsert = wishlistToInsert,
      searchesToUpsert = searchesToUpsert,
      readAlongBooksToUpsert = readAlongBooksToUpsert,
      readAlongChaptersToReplace = readAlongChaptersToReplace,
      readAlongImagesToReplace = readAlongImagesToReplace,
      readAlongBookIdsWithReplacedContent = bookIdsToImport,
      readAlongTracksToUpsert = tracksToWrite,
      readAlongTimingsToInsert = timingsToInsert,
      readAlongWindowsToInsert = windowsToInsert,
      trackKeysToClearSyncBeforeInsert = trackKeysToClearSync,
      imagePromotions = imagePromotions,
      preferencesToApply = prefsToApply,
      newTorrentHashes = newTorrentHashes,
      newDirectBookIds = newDirectBookIds,
      updatedCoverUrls = updatedCoverUrls,
      affectedReadAlongHashes = affectedReadAlongHashes,
      summary = summary,
      torrentHashesToReload = torrentHashesToReload,
      updatedCatalogHashes = updatedCatalogHashes,
      updatedPlaybackHashes = updatedPlaybackHashes,
      updatedBookmarkHashes = updatedBookmarkHashes,
      pruneOrphanedReadAlong = trackKeysToClearSync.isNotEmpty(),
    )
  }

  /**
   * Determines whether an incoming playback_state row should overwrite a local row under
   * [BackupConflictStrategy.PREFER_NEWER], protecting manual "Mark played" rows (`updatedAt == 0L`,
   * `completed == true`) from being reverted by uncompleted plays.
   */
  private fun shouldIncomingProgressWin(
    existing: BackupPlaybackStateRecord,
    incoming: BackupPlaybackStateRecord,
  ): Boolean {
    // Manual "Mark played" uses updatedAt=0 to avoid hijacking Continue Listening order; never revert it to uncompleted.
    if (existing.completed && existing.updatedAt == 0L && !incoming.completed) return false
    return when {
      incoming.updatedAt > existing.updatedAt -> true
      incoming.updatedAt == existing.updatedAt -> when {
        existing.completed && !incoming.completed -> false
        incoming.completed && !existing.completed -> true
        else -> incoming.positionMs > existing.positionMs
      }
      else -> incoming.completed && incoming.updatedAt == 0L && !existing.completed
    }
  }

  /** Bridges Android ↔ Desktop preference differences cleanly. */
  fun normalizePreferencesForTarget(
    prefs: BackupPreferencesRecord,
    targetPlatform: BackupPlatform,
  ): BackupPreferencesRecord {
    val normalizedTier = when {
      targetPlatform == BackupPlatform.ANDROID && prefs.speechModelTier == "HIGH" -> "ACCURATE"
      else -> prefs.speechModelTier
    }
    val normalizedKeepScreen = if (targetPlatform == BackupPlatform.DESKTOP) null else prefs.keepScreenOn
    return prefs.copy(
      speechModelTier = normalizedTier,
      keepScreenOn = normalizedKeepScreen,
    )
  }

  fun safeBookDirName(bookId: String): String =
    BookImageUtils.safeBookDir(File("."), bookId).name

  private data class BookmarkKey(val hash: String, val fileIndex: Int, val positionMs: Long, val chapter: String, val note: String)
  private data class TimingKey(val hash: String, val fileIndex: Int, val bookId: String, val sentenceId: Long)
  private data class WindowKey(val hash: String, val fileIndex: Int, val bookId: String, val startMs: Long)
}
