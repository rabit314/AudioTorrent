package com.example.audiotorrent.data.backup

import com.example.audiotorrent.data.lyrics.BookImageUtils
import java.io.File
import java.util.Locale

/**
 * Pure-Kotlin export filtering and non-destructive side-by-side merge planner.
 * Shared verbatim between Android (`:app`) and Windows Desktop (`:desktop`).
 */
object BackupMergeEngine {

  fun buildExportPreview(snapshot: BackupSnapshot): BackupExportPreview {
    val readAlongHashes = snapshot.readAlongBooks.mapTo(HashSet()) { it.infoHash }
    val books = snapshot.torrents
      .mapNotNull { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@mapNotNull null
        BackupBookSummary(
          infoHash = hash,
          title = t.name.ifBlank { hash.take(12) },
          isDirectHttp = hash.startsWith("http:"),
          hasReadAlong = hash in readAlongHashes,
        )
      }
      .sortedBy { it.title.lowercase(Locale.ROOT) }

    val counts = LinkedHashMap<BackupSection, Int>()
    counts[BackupSection.LIBRARY] = books.size
    counts[BackupSection.PROGRESS] = snapshot.playbackStates.size + snapshot.history.size
    counts[BackupSection.BOOKMARKS] = snapshot.bookmarks.size
    counts[BackupSection.WISHLIST] = snapshot.wishlist.size
    counts[BackupSection.SEARCHES] = snapshot.searches.size
    counts[BackupSection.READ_ALONG_BOOKS] = snapshot.readAlongBooks.size
    counts[BackupSection.READ_ALONG_SYNC] = snapshot.readAlongTimings.size + snapshot.readAlongTracks.size
    counts[BackupSection.PREFERENCES] = if (snapshot.preferences != null) 1 else 0
    return BackupExportPreview(books = books, counts = counts)
  }

  fun buildExportPayload(
    snapshot: BackupSnapshot,
    options: BackupExportOptions,
    appVersion: String,
    platform: BackupPlatform,
    nowMs: Long = System.currentTimeMillis(),
  ): BackupPayload {
    val selected = options.selectedSections
    val normalizedBookFilter = options.selectedBookHashes
      ?.mapNotNull(::normalizeBackupInfoHash)
      ?.toSet()

    fun matchesBook(rawHash: String): Boolean {
      val hash = normalizeBackupInfoHash(rawHash) ?: return false
      return normalizedBookFilter == null || hash in normalizedBookFilter
    }

    val torrents = if (BackupSection.LIBRARY in selected) {
      snapshot.torrents.mapNotNull { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        t.copy(infoHash = hash)
      }
    } else emptyList()

    val directTracks = if (BackupSection.LIBRARY in selected) {
      snapshot.directTracks.mapNotNull { d ->
        val bookId = normalizeBackupInfoHash(d.bookId) ?: return@mapNotNull null
        if (!matchesBook(bookId)) return@mapNotNull null
        d.copy(bookId = bookId)
      }
    } else emptyList()

    val catalogMeta = if (BackupSection.LIBRARY in selected) {
      snapshot.catalogMeta.mapNotNull { c ->
        val hash = normalizeBackupInfoHash(c.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        c.copy(infoHash = hash)
      }
    } else emptyList()

    val playbackStates = if (BackupSection.PROGRESS in selected) {
      snapshot.playbackStates.mapNotNull { s ->
        val hash = normalizeBackupInfoHash(s.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        s.copy(infoHash = hash)
      }
    } else emptyList()

    val history = if (BackupSection.PROGRESS in selected) {
      snapshot.history.mapNotNull { h ->
        val hash = normalizeBackupInfoHash(h.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        h.copy(infoHash = hash)
      }
    } else emptyList()

    val bookmarks = if (BackupSection.BOOKMARKS in selected) {
      snapshot.bookmarks.mapNotNull { b ->
        val hash = normalizeBackupInfoHash(b.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        b.copy(infoHash = hash)
      }
    } else emptyList()

    val wishlist = if (BackupSection.WISHLIST in selected) snapshot.wishlist else emptyList()
    val searches = if (BackupSection.SEARCHES in selected) snapshot.searches else emptyList()

    val readAlongBooks = if (BackupSection.READ_ALONG_BOOKS in selected) {
      snapshot.readAlongBooks.mapNotNull { b ->
        val hash = normalizeBackupInfoHash(b.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        b.copy(infoHash = hash)
      }
    } else emptyList()
    val includedBookIds = readAlongBooks.mapTo(HashSet()) { it.id }

    val readAlongChapters = if (BackupSection.READ_ALONG_BOOKS in selected) {
      snapshot.readAlongChapters.filter { it.bookId in includedBookIds }
    } else emptyList()

    val readAlongImages = if (BackupSection.READ_ALONG_BOOKS in selected) {
      snapshot.readAlongImages.mapNotNull { img ->
        if (img.bookId !in includedBookIds) return@mapNotNull null
        val fileName = img.localFilePath?.let { File(it).name }
          ?.takeIf { it.isNotBlank() && !it.contains('/') && !it.contains('\\') && it != ".." && it != "." }
          ?: img.archivePath.substringAfterLast('/').takeIf { it.isNotBlank() }
          ?: return@mapNotNull null
        val safeDir = safeBookDirName(img.bookId)
        img.copy(archivePath = "images/$safeDir/$fileName")
      }
    } else emptyList()

    val readAlongTracks = if (BackupSection.READ_ALONG_SYNC in selected) {
      snapshot.readAlongTracks.mapNotNull { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        if (BackupSection.READ_ALONG_BOOKS in selected && t.bookId !in includedBookIds) return@mapNotNull null
        t.copy(infoHash = hash)
      }
    } else emptyList()
    val includedTrackKeys = readAlongTracks.mapTo(HashSet()) { Triple(it.infoHash, it.fileIndex, it.bookId) }

    val readAlongTimings = if (BackupSection.READ_ALONG_SYNC in selected) {
      snapshot.readAlongTimings.mapNotNull { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        val key = Triple(hash, t.fileIndex, t.bookId)
        if (includedTrackKeys.isNotEmpty() && key !in includedTrackKeys) return@mapNotNull null
        if (BackupSection.READ_ALONG_BOOKS in selected && t.bookId !in includedBookIds) return@mapNotNull null
        t.copy(infoHash = hash)
      }
    } else emptyList()

    val readAlongWindows = if (BackupSection.READ_ALONG_SYNC in selected) {
      snapshot.readAlongWindows.mapNotNull { w ->
        val hash = normalizeBackupInfoHash(w.infoHash) ?: return@mapNotNull null
        if (!matchesBook(hash)) return@mapNotNull null
        val key = Triple(hash, w.fileIndex, w.bookId)
        if (includedTrackKeys.isNotEmpty() && key !in includedTrackKeys) return@mapNotNull null
        if (BackupSection.READ_ALONG_BOOKS in selected && w.bookId !in includedBookIds) return@mapNotNull null
        w.copy(infoHash = hash)
      }
    } else emptyList()

    val preferences = if (BackupSection.PREFERENCES in selected) snapshot.preferences else null

    val readAlongHashes = (readAlongBooks.map { it.infoHash } + readAlongTracks.map { it.infoHash }).toSet()
    val summaryHashes = LinkedHashSet<String>().apply {
      torrents.forEach { add(it.infoHash) }
      playbackStates.forEach { add(it.infoHash) }
      bookmarks.forEach { add(it.infoHash) }
      readAlongHashes.forEach { add(it) }
    }
    val titleLookup = buildMap {
      snapshot.torrents.forEach { t ->
        normalizeBackupInfoHash(t.infoHash)?.let { put(it, t.name) }
      }
      readAlongBooks.forEach { b ->
        if (!containsKey(b.infoHash) && b.title.isNotBlank()) put(b.infoHash, b.title)
      }
    }
    val bookSummaries = summaryHashes.map { hash ->
      BackupBookSummary(
        infoHash = hash,
        title = titleLookup[hash]?.ifBlank { hash.take(12) } ?: hash.take(12),
        isDirectHttp = hash.startsWith("http:"),
        hasReadAlong = hash in readAlongHashes,
      )
    }.sortedBy { it.title.lowercase(Locale.ROOT) }

    val counts = LinkedHashMap<BackupSection, Int>()
    if (BackupSection.LIBRARY in selected) counts[BackupSection.LIBRARY] = torrents.size
    if (BackupSection.PROGRESS in selected) counts[BackupSection.PROGRESS] = playbackStates.size + history.size
    if (BackupSection.BOOKMARKS in selected) counts[BackupSection.BOOKMARKS] = bookmarks.size
    if (BackupSection.WISHLIST in selected) counts[BackupSection.WISHLIST] = wishlist.size
    if (BackupSection.SEARCHES in selected) counts[BackupSection.SEARCHES] = searches.size
    if (BackupSection.READ_ALONG_BOOKS in selected) counts[BackupSection.READ_ALONG_BOOKS] = readAlongBooks.size
    if (BackupSection.READ_ALONG_SYNC in selected) counts[BackupSection.READ_ALONG_SYNC] = readAlongTimings.size + readAlongTracks.size
    if (BackupSection.PREFERENCES in selected && preferences != null) counts[BackupSection.PREFERENCES] = 1

    val manifest = BackupManifest(
      formatVersion = BackupArchive.FORMAT_VERSION,
      appVersion = appVersion,
      platform = platform,
      createdAt = nowMs,
      selectedSections = selected,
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
      readAlongBooks = readAlongBooks,
      readAlongChapters = readAlongChapters,
      readAlongImages = readAlongImages,
      readAlongTracks = readAlongTracks,
      readAlongTimings = readAlongTimings,
      readAlongWindows = readAlongWindows,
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

    val localTorrents = local.torrents.associateBy { it.infoHash.lowercase(Locale.ROOT) }
    val localHashes = localTorrents.keys
    val localDirectTrackKeys = local.directTracks.mapTo(HashSet()) { it.bookId.lowercase(Locale.ROOT) to it.trackIndex }
    val localMeta = local.catalogMeta.associateBy { it.infoHash.lowercase(Locale.ROOT) }
    val localPlayback = local.playbackStates.associateBy { it.infoHash.lowercase(Locale.ROOT) to it.fileIndex }
    val localHistoryKeys = local.history.mapTo(HashSet()) { HistoryKey(it.infoHash.lowercase(Locale.ROOT), it.fileIndex, it.playedAt, it.positionMs) }
    val localBookmarkKeys = local.bookmarks.mapTo(HashSet()) { BookmarkKey(it.infoHash.lowercase(Locale.ROOT), it.fileIndex, it.positionMs, it.chapterTitle, it.note.orEmpty()) }
    val localWishlistIds = local.wishlist.mapTo(HashSet()) { it.infoHash.lowercase(Locale.ROOT) }
    val localSearches = local.searches.associateBy { it.query.trim() }

    val localRaBooks = local.readAlongBooks.associateBy { it.id }
    val localRaTracks = local.readAlongTracks.associateBy { it.infoHash.lowercase(Locale.ROOT) to it.fileIndex }
    val localRaTimingKeys = local.readAlongTimings.mapTo(HashSet()) { TimingKey(it.infoHash.lowercase(Locale.ROOT), it.fileIndex, it.bookId, it.sentenceId) }
    val localRaTimingCounts = local.readAlongTimings.groupingBy { Triple(it.infoHash.lowercase(Locale.ROOT), it.fileIndex, it.bookId) }.eachCount()
    val localRaWindowKeys = local.readAlongWindows.mapTo(HashSet()) { WindowKey(it.infoHash.lowercase(Locale.ROOT), it.fileIndex, it.bookId, it.startMs) }

    val incomingLatestActivityByHash = HashMap<String, Long>()
    incoming.playbackStates.forEach { s ->
      val h = s.infoHash.lowercase(Locale.ROOT)
      val cur = incomingLatestActivityByHash[h] ?: 0L
      if (s.updatedAt > cur) incomingLatestActivityByHash[h] = s.updatedAt
    }
    val localLatestActivityByHash = HashMap<String, Long>()
    local.playbackStates.forEach { s ->
      val h = s.infoHash.lowercase(Locale.ROOT)
      val cur = localLatestActivityByHash[h] ?: 0L
      if (s.updatedAt > cur) localLatestActivityByHash[h] = s.updatedAt
    }

    val torrentsToUpsert = ArrayList<BackupTorrentRecord>()
    val directTracksToInsert = ArrayList<BackupDirectTrackRecord>()
    val catalogMetaToApply = ArrayList<BackupCatalogMetaRecord>()
    val playbackStatesToUpsert = ArrayList<BackupPlaybackStateRecord>()
    val historyToInsert = ArrayList<BackupHistoryRecord>()
    val bookmarksToInsert = ArrayList<BackupBookmarkRecord>()
    val wishlistToInsert = ArrayList<BackupWishlistRecord>()
    val searchesToUpsert = ArrayList<BackupSearchRecord>()

    val newTorrentHashes = LinkedHashSet<String>()
    val newDirectBookIds = LinkedHashSet<String>()
    val updatedCoverUrls = LinkedHashMap<String, String>()
    val skippedHashes = HashSet<String>()
    val updatedHashes = HashSet<String>()

    // 1. Library & Sources
    if (BackupSection.LIBRARY in selected) {
      incoming.torrents.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
        val existing = localTorrents[hash]
        if (existing == null) {
          val normalized = inc.copy(infoHash = hash)
          torrentsToUpsert += normalized
          if (hash.startsWith("http:")) newDirectBookIds += hash else newTorrentHashes += hash
        } else if (strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
          skippedHashes += hash
        } else {
          val filledCover = if (existing.coverUrl.isNullOrBlank() && !inc.coverUrl.isNullOrBlank()) inc.coverUrl else existing.coverUrl
          val filledMagnet = if (existing.magnetUri.isNullOrBlank() && !inc.magnetUri.isNullOrBlank()) inc.magnetUri else existing.magnetUri
          val filledBytes = if ((existing.torrentBytes == null || existing.torrentBytes.isEmpty()) &&
            inc.torrentBytes != null && inc.torrentBytes.isNotEmpty()
          ) inc.torrentBytes else existing.torrentBytes
          val changed = filledCover != existing.coverUrl || filledMagnet != existing.magnetUri || filledBytes !== existing.torrentBytes
          if (changed) {
            torrentsToUpsert += existing.copy(coverUrl = filledCover, magnetUri = filledMagnet, torrentBytes = filledBytes)
            if (filledCover != existing.coverUrl && !filledCover.isNullOrBlank()) {
              updatedCoverUrls[hash] = filledCover
            }
            updatedHashes += hash
          }
        }
      }

      // Direct-HTTP tracks: never overwrite local wanted or downloaded_bytes; only add missing tracks.
      incoming.directTracks.forEach { d ->
        val bookId = normalizeBackupInfoHash(d.bookId) ?: return@forEach
        if (bookId in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) return@forEach
        if ((bookId to d.trackIndex) !in localDirectTrackKeys) {
          directTracksToInsert += d.copy(bookId = bookId)
          if (bookId in localHashes) updatedHashes += bookId
        }
      }

      // Book catalog metadata (title, CatalogBook JSON, speed, scriptMode, sortOrder).
      incoming.catalogMeta.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
        if (hash in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) return@forEach
        val existing = localMeta[hash]
        if (existing == null) {
          catalogMetaToApply += inc.copy(infoHash = hash)
        } else {
          val incomingNewer = strategy == BackupConflictStrategy.PREFER_NEWER &&
            (incomingLatestActivityByHash[hash] ?: 0L) > (localLatestActivityByHash[hash] ?: 0L)
          val nextTitle = if (existing.title.isNullOrBlank()) inc.title else existing.title
          val nextBookJson = if (existing.catalogBookJson.isNullOrBlank()) inc.catalogBookJson else existing.catalogBookJson
          val nextSpeed = if (incomingNewer && inc.speed != null) inc.speed else existing.speed
          val nextScript = if (incomingNewer && inc.scriptMode != null) inc.scriptMode else existing.scriptMode
          val nextSort = if (incomingNewer && !inc.sortOrder.isNullOrBlank()) inc.sortOrder else existing.sortOrder
          val merged = BackupCatalogMetaRecord(hash, nextTitle, nextBookJson, nextSpeed, nextScript, nextSort)
          if (merged != existing) {
            catalogMetaToApply += merged
            updatedHashes += hash
          }
        }
      }
    } else if (strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
      localHashes.forEach { skippedHashes += it }
    }

    // 2. Listening Progress & History
    if (BackupSection.PROGRESS in selected) {
      incoming.playbackStates.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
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
          strategy == BackupConflictStrategy.PREFER_NEWER ->
            inc.updatedAt > existing.updatedAt ||
              (inc.updatedAt == existing.updatedAt &&
                ((inc.completed && !existing.completed) || inc.positionMs > existing.positionMs))
          else -> false
        }
        if (shouldWrite) {
          playbackStatesToUpsert += inc.copy(infoHash = hash)
          if (isOverlap) updatedHashes += hash
        }
      }

      val seenHistory = HashSet<HistoryKey>(localHistoryKeys)
      incoming.history.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
        if (hash in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
          skippedHashes += hash
          return@forEach
        }
        val key = HistoryKey(hash, inc.fileIndex, inc.playedAt, inc.positionMs)
        if (seenHistory.add(key)) {
          historyToInsert += inc.copy(infoHash = hash)
        }
      }
    }

    // 3. Bookmarks & Notes
    if (BackupSection.BOOKMARKS in selected) {
      val seenBookmarks = HashSet<BookmarkKey>(localBookmarkKeys)
      incoming.bookmarks.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
        if (hash in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
          skippedHashes += hash
          return@forEach
        }
        val key = BookmarkKey(hash, inc.fileIndex, inc.positionMs, inc.chapterTitle, inc.note.orEmpty())
        if (seenBookmarks.add(key)) {
          bookmarksToInsert += inc.copy(infoHash = hash)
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

    // 6. Read-Along Books, Images & Sync/Scripts
    val incomingRaBooksById = incoming.readAlongBooks.associateBy { it.id }
    val incomingRaChaptersByBook = incoming.readAlongChapters.groupBy { it.bookId }
    val incomingRaImagesByBook = incoming.readAlongImages.groupBy { it.bookId }
    val incomingTimingCounts = incoming.readAlongTimings
      .groupingBy { Triple(it.infoHash.lowercase(Locale.ROOT), it.fileIndex, it.bookId) }
      .eachCount()

    val bookIdsToImport = LinkedHashSet<String>()
    val tracksToWrite = ArrayList<BackupReadAlongTrackRecord>()
    val trackKeysToClearSync = LinkedHashSet<Pair<String, Int>>()
    val allowedTimingTrackPairs = HashMap<Pair<String, Int>, String>() // (hash, fileIndex) -> bookId
    val affectedReadAlongHashes = LinkedHashSet<String>()

    if (BackupSection.READ_ALONG_BOOKS in selected) {
      incoming.readAlongBooks.forEach { b ->
        val hash = normalizeBackupInfoHash(b.infoHash) ?: return@forEach
        if (hash in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
          skippedHashes += hash
          return@forEach
        }
        if (b.id !in localRaBooks) {
          bookIdsToImport += b.id
          affectedReadAlongHashes += hash
        }
      }
    }

    if (BackupSection.READ_ALONG_SYNC in selected) {
      incoming.readAlongTracks.forEach { inc ->
        val hash = normalizeBackupInfoHash(inc.infoHash) ?: return@forEach
        if (hash in localHashes && strategy == BackupConflictStrategy.SKIP_OVERLAPPING) {
          skippedHashes += hash
          return@forEach
        }
        val trackKey = hash to inc.fileIndex
        val existing = localRaTracks[trackKey]
        val incBookAvailable = inc.bookId in localRaBooks || inc.bookId in incomingRaBooksById
        if (!incBookAvailable) return@forEach

        when {
          existing == null -> {
            tracksToWrite += inc.copy(infoHash = hash)
            if (inc.bookId !in localRaBooks && inc.bookId in incomingRaBooksById) {
              bookIdsToImport += inc.bookId
            }
            allowedTimingTrackPairs[trackKey] = inc.bookId
            affectedReadAlongHashes += hash
          }
          existing.bookId == inc.bookId -> {
            if (strategy == BackupConflictStrategy.PREFER_NEWER) {
              val nextOffset = if (existing.offsetMs == 0L && inc.offsetMs != 0L) inc.offsetMs else existing.offsetMs
              val nextHint = existing.chapterHint ?: inc.chapterHint
              if (nextOffset != existing.offsetMs || nextHint != existing.chapterHint) {
                tracksToWrite += existing.copy(offsetMs = nextOffset, chapterHint = nextHint)
                affectedReadAlongHashes += hash
              }
            }
            allowedTimingTrackPairs[trackKey] = inc.bookId
          }
          else -> {
            // Different bookId attached locally. Switch only under PREFER_NEWER if local has 0 timings and incoming has timings.
            val localTimed = localRaTimingCounts[Triple(hash, inc.fileIndex, existing.bookId)] ?: 0
            val incTimed = incomingTimingCounts[Triple(hash, inc.fileIndex, inc.bookId)] ?: 0
            if (strategy == BackupConflictStrategy.PREFER_NEWER && localTimed == 0 && incTimed > 0) {
              tracksToWrite += inc.copy(infoHash = hash)
              trackKeysToClearSync += trackKey
              if (inc.bookId !in localRaBooks && inc.bookId in incomingRaBooksById) {
                bookIdsToImport += inc.bookId
              }
              allowedTimingTrackPairs[trackKey] = inc.bookId
              affectedReadAlongHashes += hash
            }
          }
        }
      }
    }

    val readAlongBooksToUpsert = ArrayList<BackupReadAlongBookRecord>()
    val readAlongChaptersToReplace = ArrayList<BackupReadAlongChapterRecord>()
    val readAlongImagesToReplace = ArrayList<BackupReadAlongImageRecord>()
    val imagePromotions = ArrayList<BackupImagePromotion>()

    bookIdsToImport.forEach { bookId ->
      val book = incomingRaBooksById[bookId] ?: return@forEach
      val hash = normalizeBackupInfoHash(book.infoHash) ?: return@forEach
      readAlongBooksToUpsert += book.copy(infoHash = hash)
      readAlongChaptersToReplace += incomingRaChaptersByBook[bookId].orEmpty()
      val safeDir = File(targetImagesDir, safeBookDirName(bookId))
      incomingRaImagesByBook[bookId].orEmpty().forEach { img ->
        val stagedPath = img.localFilePath ?: return@forEach
        val stagedFile = File(stagedPath)
        if (!stagedFile.isFile) {
          warnings += "Missing image file skipped for '${book.title}'."
          return@forEach
        }
        val destName = img.archivePath.substringAfterLast('/')
          .takeIf { it.isNotBlank() && it != "." && it != ".." && !it.contains('\\') }
          ?: return@forEach
        val destFile = File(safeDir, destName)
        readAlongImagesToReplace += img.copy(localFilePath = destFile.absolutePath)
        imagePromotions += BackupImagePromotion(stagedFile = stagedFile, destinationFile = destFile)
      }
    }

    val timingsToInsert = ArrayList<BackupReadAlongTimingRecord>()
    val windowsToInsert = ArrayList<BackupReadAlongWindowRecord>()
    if (BackupSection.READ_ALONG_SYNC in selected) {
      val seenTimings = HashSet<TimingKey>(localRaTimingKeys)
      incoming.readAlongTimings.forEach { t ->
        val hash = normalizeBackupInfoHash(t.infoHash) ?: return@forEach
        val trackKey = hash to t.fileIndex
        val allowedBookId = allowedTimingTrackPairs[trackKey] ?: return@forEach
        if (allowedBookId != t.bookId) return@forEach
        val replacing = trackKey in trackKeysToClearSync
        val key = TimingKey(hash, t.fileIndex, t.bookId, t.sentenceId)
        if (replacing || seenTimings.add(key)) {
          timingsToInsert += t.copy(infoHash = hash)
          affectedReadAlongHashes += hash
        }
      }

      val seenWindows = HashSet<WindowKey>(localRaWindowKeys)
      incoming.readAlongWindows.forEach { w ->
        val hash = normalizeBackupInfoHash(w.infoHash) ?: return@forEach
        val trackKey = hash to w.fileIndex
        val allowedBookId = allowedTimingTrackPairs[trackKey] ?: return@forEach
        if (allowedBookId != w.bookId) return@forEach
        val replacing = trackKey in trackKeysToClearSync
        val key = WindowKey(hash, w.fileIndex, w.bookId, w.startMs)
        if (replacing || seenWindows.add(key)) {
          windowsToInsert += w.copy(infoHash = hash)
          affectedReadAlongHashes += hash
        }
      }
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
      historyAdded = historyToInsert.size,
      bookmarksAdded = bookmarksToInsert.size,
      wishlistAdded = wishlistToInsert.size,
      searchesAdded = searchesToUpsert.size,
      readAlongBooksMerged = readAlongBooksToUpsert.size,
      readAlongTimingsMerged = timingsToInsert.size,
      preferencesApplied = prefsToApply != null,
      warnings = warnings,
    )

    return BackupMergePlan(
      torrentsToUpsert = torrentsToUpsert,
      directTracksToInsert = directTracksToInsert,
      catalogMetaToApply = catalogMetaToApply,
      playbackStatesToUpsert = playbackStatesToUpsert,
      historyToInsert = historyToInsert,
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
    )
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

  private data class HistoryKey(val hash: String, val fileIndex: Int, val playedAt: Long, val positionMs: Long)
  private data class BookmarkKey(val hash: String, val fileIndex: Int, val positionMs: Long, val chapter: String, val note: String)
  private data class TimingKey(val hash: String, val fileIndex: Int, val bookId: String, val sentenceId: Long)
  private data class WindowKey(val hash: String, val fileIndex: Int, val bookId: String, val startMs: Long)
}
