package com.example.audiotorrent.data.backup

import com.example.audiotorrent.data.lyrics.TextSyncSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.Locale

enum class BackupSection(
  val key: String,
  val label: String,
  val summary: String,
  val defaultExport: Boolean,
  val defaultImport: Boolean,
) {
  LIBRARY(
    key = "library",
    label = "Library & Sources",
    summary = "Books, magnets, .torrent metadata, direct-HTTP sources, speed & sort order",
    defaultExport = true,
    defaultImport = true,
  ),
  PROGRESS(
    key = "progress",
    label = "Listening Progress & History",
    summary = "Chapter positions, played/completed flags, and listening history",
    defaultExport = true,
    defaultImport = true,
  ),
  BOOKMARKS(
    key = "bookmarks",
    label = "Bookmarks & Notes",
    summary = "Saved chapter timestamps and personal notes",
    defaultExport = true,
    defaultImport = true,
  ),
  WISHLIST(
    key = "wishlist",
    label = "Wishlist",
    summary = "Want to Listen saved audiobooks",
    defaultExport = true,
    defaultImport = true,
  ),
  SEARCHES(
    key = "searches",
    label = "Recent Searches",
    summary = "Saved catalog search history",
    defaultExport = false,
    defaultImport = true,
  ),
  READ_ALONG_BOOKS(
    key = "readalong_books",
    label = "Read-Along Text & Images",
    summary = "Attached EPUB/PDF/FB2/TXT books, track links, and embedded illustrations",
    defaultExport = true,
    defaultImport = true,
  ),
  READ_ALONG_SYNC(
    key = "readalong_sync",
    label = "Read-Along Sync & Scripts",
    summary = "Sentence timings, sync windows, offsets, and generated Whisper scripts",
    defaultExport = true,
    defaultImport = true,
  ),
  PREFERENCES(
    key = "preferences",
    label = "App Preferences",
    summary = "Theme, font, spacing, accent, sync mode, Whisper tier, and discovery tab",
    defaultExport = false,
    defaultImport = false,
  );

  val isBookScoped: Boolean
    get() = this != WISHLIST && this != SEARCHES && this != PREFERENCES

  companion object {
    fun fromKey(key: String): BackupSection? = entries.firstOrNull { it.key == key }
  }
}

enum class BackupConflictStrategy(val label: String, val description: String) {
  KEEP_MINE(
    label = "Keep mine",
    description = "Keep existing books & progress; add new books, bookmarks & missing Read-Along.",
  ),
  PREFER_NEWER(
    label = "Prefer newer",
    description = "Keep whichever playback progress is more recent; merge bookmarks & Read-Along.",
  ),
  SKIP_OVERLAPPING(
    label = "Skip overlapping",
    description = "Leave existing books untouched; import only new books.",
  ),
}

enum class BackupPlatform(val wireName: String, val displayLabel: String) {
  ANDROID("android", "Android"),
  DESKTOP("desktop", "Windows Desktop");

  companion object {
    fun fromWire(raw: String?): BackupPlatform = when (raw?.lowercase(Locale.ROOT)) {
      "desktop", "windows" -> DESKTOP
      else -> ANDROID
    }
  }
}

data class BackupTorrentRecord(
  val infoHash: String,
  val name: String,
  val addedAt: Long,
  val magnetUri: String?,
  val coverUrl: String?,
  val torrentBytes: ByteArray? = null,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false
    other as BackupTorrentRecord
    return infoHash == other.infoHash &&
      name == other.name &&
      addedAt == other.addedAt &&
      magnetUri == other.magnetUri &&
      coverUrl == other.coverUrl &&
      ((torrentBytes == null && other.torrentBytes == null) ||
        (torrentBytes != null && other.torrentBytes != null && torrentBytes.contentEquals(other.torrentBytes)))
  }

  override fun hashCode(): Int {
    var result = infoHash.hashCode()
    result = 31 * result + name.hashCode()
    result = 31 * result + addedAt.hashCode()
    result = 31 * result + (magnetUri?.hashCode() ?: 0)
    result = 31 * result + (coverUrl?.hashCode() ?: 0)
    result = 31 * result + (torrentBytes?.contentHashCode() ?: 0)
    return result
  }
}

data class BackupDirectTrackRecord(
  val bookId: String,
  val trackIndex: Int,
  val title: String,
  val audioUrl: String,
  val sizeBytes: Long,
)

data class BackupCatalogMetaRecord(
  val infoHash: String,
  val title: String? = null,
  val catalogBookJson: String? = null,
  val speed: Float? = null,
  val scriptMode: Boolean? = null,
  val sortOrder: String? = null,
)

data class BackupPlaybackStateRecord(
  val infoHash: String,
  val fileIndex: Int,
  val positionMs: Long,
  val durationMs: Long,
  val updatedAt: Long,
  val completed: Boolean = false,
)

data class BackupHistoryRecord(
  val infoHash: String,
  val fileIndex: Int,
  val fileName: String,
  val positionMs: Long,
  val durationMs: Long,
  val playedAt: Long,
)

data class BackupBookmarkRecord(
  val infoHash: String,
  val fileIndex: Int,
  val chapterTitle: String,
  val positionMs: Long,
  val note: String? = null,
  val createdAt: Long,
)

data class BackupWishlistRecord(
  val infoHash: String,
  val title: String,
  val author: String,
  val coverUrl: String? = null,
  val magnetUri: String,
  val addedAt: Long,
)

data class BackupSearchRecord(
  val query: String,
  val searchedAt: Long,
)

data class BackupReadAlongBookRecord(
  val id: String,
  val infoHash: String,
  val title: String,
  val author: String? = null,
  val isbn: String? = null,
  val fileName: String,
  val source: String,
)

data class BackupReadAlongChapterRecord(
  val bookId: String,
  val chapterIndex: Int,
  val chapterId: String,
  val href: String,
  val title: String,
  val content: String,
  val wordCount: Int,
)

data class BackupReadAlongImageRecord(
  val bookId: String,
  val chapterIndex: Int,
  val imageOrder: Int,
  val imageId: String,
  val charOffset: Int,
  val altText: String,
  val archivePath: String,
  val width: Int,
  val height: Int,
  val localFilePath: String? = null,
)

data class BackupReadAlongTrackRecord(
  val infoHash: String,
  val fileIndex: Int,
  val bookId: String,
  val offsetMs: Long,
  val chapterHint: Int? = null,
)

data class BackupReadAlongTimingRecord(
  val infoHash: String,
  val fileIndex: Int,
  val bookId: String,
  val sentenceId: Long,
  val startMs: Long,
  val endMs: Long,
  val text: String,
)

data class BackupReadAlongWindowRecord(
  val infoHash: String,
  val fileIndex: Int,
  val bookId: String,
  val startMs: Long,
  val endMs: Long,
)

data class BackupPreferencesRecord(
  val textSizeSp: Int? = null,
  val themeMode: String? = null,
  val lightTheme: String? = null,
  val darkTheme: String? = null,
  val themeAccent: String? = null,
  val oledPureBlack: Boolean? = null,
  val textContrast: String? = null,
  val fontFamily: String? = null,
  val lineSpacing: String? = null,
  val keepScreenOn: Boolean? = null,
  val syncMode: String? = null,
  val speechModelTier: String? = null,
  val homeDiscoverySource: String? = null,
)

data class BackupBookStats(
  val progressCount: Int = 0,
  val bookmarkCount: Int = 0,
  val readAlongBookCount: Int = 0,
  val readAlongSyncCount: Int = 0,
  val hasScript: Boolean = false,
)

data class BackupBookSummary(
  val infoHash: String,
  val title: String,
  val isDirectHttp: Boolean,
  val hasReadAlong: Boolean,
  val hasScript: Boolean = false,
  val stats: BackupBookStats? = null,
)

data class BackupSnapshot(
  val torrents: List<BackupTorrentRecord> = emptyList(),
  val directTracks: List<BackupDirectTrackRecord> = emptyList(),
  val catalogMeta: List<BackupCatalogMetaRecord> = emptyList(),
  val playbackStates: List<BackupPlaybackStateRecord> = emptyList(),
  val history: List<BackupHistoryRecord> = emptyList(),
  val bookmarks: List<BackupBookmarkRecord> = emptyList(),
  val wishlist: List<BackupWishlistRecord> = emptyList(),
  val searches: List<BackupSearchRecord> = emptyList(),
  val readAlongBooks: List<BackupReadAlongBookRecord> = emptyList(),
  val readAlongChapters: List<BackupReadAlongChapterRecord> = emptyList(),
  val readAlongImages: List<BackupReadAlongImageRecord> = emptyList(),
  val readAlongTracks: List<BackupReadAlongTrackRecord> = emptyList(),
  val readAlongTimings: List<BackupReadAlongTimingRecord> = emptyList(),
  val readAlongWindows: List<BackupReadAlongWindowRecord> = emptyList(),
  val preferences: BackupPreferencesRecord? = null,
)

data class BackupManifest(
  val formatVersion: Int,
  val appVersion: String,
  val platform: BackupPlatform,
  val createdAt: Long,
  val selectedSections: Set<BackupSection>,
  val counts: Map<BackupSection, Int>,
  val bookSummaries: List<BackupBookSummary>,
) {
  fun toExportSuccessMessage(fileName: String? = null): String {
    val destination = fileName?.takeIf { it.isNotBlank() } ?: "a cross-platform .atbackup file"
    val booksCount = bookSummaries.size
    val sectionCount = selectedSections.size
    if (booksCount == 0) {
      val labels = selectedSections.joinToString(", ") { it.label }
      return if (labels.isNotBlank()) {
        "Exported $labels to $destination."
      } else {
        "Exported backup to $destination."
      }
    }
    return "Exported $booksCount book${if (booksCount == 1) "" else "s"} across " +
      "$sectionCount categor${if (sectionCount == 1) "y" else "ies"} to $destination."
  }
}

data class BackupPayload(
  val manifest: BackupManifest,
  val torrents: List<BackupTorrentRecord> = emptyList(),
  val directTracks: List<BackupDirectTrackRecord> = emptyList(),
  val catalogMeta: List<BackupCatalogMetaRecord> = emptyList(),
  val playbackStates: List<BackupPlaybackStateRecord> = emptyList(),
  val history: List<BackupHistoryRecord> = emptyList(),
  val bookmarks: List<BackupBookmarkRecord> = emptyList(),
  val wishlist: List<BackupWishlistRecord> = emptyList(),
  val searches: List<BackupSearchRecord> = emptyList(),
  val readAlongBooks: List<BackupReadAlongBookRecord> = emptyList(),
  val readAlongChapters: List<BackupReadAlongChapterRecord> = emptyList(),
  val readAlongImages: List<BackupReadAlongImageRecord> = emptyList(),
  val readAlongTrackLinks: List<BackupReadAlongTrackRecord> = emptyList(),
  val readAlongTracks: List<BackupReadAlongTrackRecord> = emptyList(),
  val readAlongTimings: List<BackupReadAlongTimingRecord> = emptyList(),
  val readAlongWindows: List<BackupReadAlongWindowRecord> = emptyList(),
  val scriptBooks: List<BackupReadAlongBookRecord> = emptyList(),
  val scriptChapters: List<BackupReadAlongChapterRecord> = emptyList(),
  val preferences: BackupPreferencesRecord? = null,
  val warnings: List<String> = emptyList(),
)

data class BackupExportPreview(
  val books: List<BackupBookSummary>,
  val counts: Map<BackupSection, Int>,
  val perBookStats: Map<String, BackupBookStats> = emptyMap(),
) {
  fun countsForSelection(selectedBookHashes: Set<String>?): Map<BackupSection, Int> {
    if (selectedBookHashes == null) return counts
    val statsByHash = perBookStats.ifEmpty {
      books.mapNotNull { b -> b.stats?.let { b.infoHash to it } }.toMap()
    }
    val matching = books.filter { it.infoHash in selectedBookHashes }
    var progress = 0
    var bookmarks = 0
    var raBooks = 0
    var raSync = 0
    matching.forEach { b ->
      val s = statsByHash[b.infoHash] ?: return@forEach
      progress += s.progressCount
      bookmarks += s.bookmarkCount
      raBooks += s.readAlongBookCount
      raSync += s.readAlongSyncCount
    }
    return LinkedHashMap<BackupSection, Int>().apply {
      put(BackupSection.LIBRARY, matching.size)
      put(BackupSection.PROGRESS, progress)
      put(BackupSection.BOOKMARKS, bookmarks)
      put(BackupSection.WISHLIST, counts[BackupSection.WISHLIST] ?: 0)
      put(BackupSection.SEARCHES, counts[BackupSection.SEARCHES] ?: 0)
      put(BackupSection.READ_ALONG_BOOKS, raBooks)
      put(BackupSection.READ_ALONG_SYNC, raSync)
      put(BackupSection.PREFERENCES, counts[BackupSection.PREFERENCES] ?: 0)
    }
  }
}

data class BackupExportOptions(
  val selectedSections: Set<BackupSection>,
  val selectedBookHashes: Set<String>? = null,
)

data class BackupInspectResult(
  val manifest: BackupManifest,
  val availableSections: Set<BackupSection>,
  val newBooks: List<BackupBookSummary>,
  val overlappingBooks: List<BackupBookSummary>,
  val warnings: List<String> = emptyList(),
) {
  val allBooks: List<BackupBookSummary> get() = manifest.bookSummaries
  val hasPerBookStats: Boolean get() = manifest.bookSummaries.any { it.stats != null }

  fun countsForSelection(selectedBookHashes: Set<String>?): Map<BackupSection, Int> {
    if (selectedBookHashes == null) return manifest.counts
    val matching = manifest.bookSummaries.filter { it.infoHash in selectedBookHashes }
    if (!hasPerBookStats) {
      return LinkedHashMap(manifest.counts).apply {
        if (BackupSection.LIBRARY in availableSections) put(BackupSection.LIBRARY, matching.size)
      }
    }
    var progress = 0
    var bookmarks = 0
    var raBooks = 0
    var raSync = 0
    matching.forEach { b ->
      val s = b.stats ?: return@forEach
      progress += s.progressCount
      bookmarks += s.bookmarkCount
      raBooks += s.readAlongBookCount
      raSync += s.readAlongSyncCount
    }
    return LinkedHashMap<BackupSection, Int>().apply {
      if (BackupSection.LIBRARY in availableSections) put(BackupSection.LIBRARY, matching.size)
      if (BackupSection.PROGRESS in availableSections) put(BackupSection.PROGRESS, progress)
      if (BackupSection.BOOKMARKS in availableSections) put(BackupSection.BOOKMARKS, bookmarks)
      if (BackupSection.WISHLIST in availableSections) put(BackupSection.WISHLIST, manifest.counts[BackupSection.WISHLIST] ?: 0)
      if (BackupSection.SEARCHES in availableSections) put(BackupSection.SEARCHES, manifest.counts[BackupSection.SEARCHES] ?: 0)
      if (BackupSection.READ_ALONG_BOOKS in availableSections) put(BackupSection.READ_ALONG_BOOKS, raBooks)
      if (BackupSection.READ_ALONG_SYNC in availableSections) put(BackupSection.READ_ALONG_SYNC, raSync)
      if (BackupSection.PREFERENCES in availableSections) put(BackupSection.PREFERENCES, manifest.counts[BackupSection.PREFERENCES] ?: 1)
    }
  }
}

data class BackupImportOptions(
  val selectedSections: Set<BackupSection>,
  val conflictStrategy: BackupConflictStrategy = BackupConflictStrategy.KEEP_MINE,
  val selectedBookHashes: Set<String>? = null,
)

data class BackupImagePromotion(
  val stagedFile: File,
  val destinationFile: File,
)

data class BackupImportSummary(
  val booksAdded: Int = 0,
  val booksUpdated: Int = 0,
  val booksSkipped: Int = 0,
  val progressMerged: Int = 0,
  val historyAdded: Int = 0,
  val bookmarksAdded: Int = 0,
  val wishlistAdded: Int = 0,
  val searchesAdded: Int = 0,
  val readAlongBooksMerged: Int = 0,
  val readAlongTimingsMerged: Int = 0,
  val preferencesApplied: Boolean = false,
  val warnings: List<String> = emptyList(),
) {
  fun toHumanMessage(): String {
    val importedParts = buildList {
      if (booksAdded > 0) add("$booksAdded new book${if (booksAdded == 1) "" else "s"} added")
      if (booksUpdated > 0) add("$booksUpdated updated")
      if (progressMerged > 0) add("$progressMerged progress entr${if (progressMerged == 1) "y" else "ies"}")
      if (historyAdded > 0) add("$historyAdded history item${if (historyAdded == 1) "" else "s"}")
      if (bookmarksAdded > 0) add("$bookmarksAdded bookmark${if (bookmarksAdded == 1) "" else "s"}")
      if (wishlistAdded > 0) add("$wishlistAdded wishlist item${if (wishlistAdded == 1) "" else "s"}")
      if (searchesAdded > 0) add("$searchesAdded search${if (searchesAdded == 1) "" else "es"}")
      if (readAlongBooksMerged > 0) add("$readAlongBooksMerged Read-Along book${if (readAlongBooksMerged == 1) "" else "s"}")
      if (readAlongTimingsMerged > 0) add("$readAlongTimingsMerged sync timing${if (readAlongTimingsMerged == 1) "" else "s"}")
      if (preferencesApplied) add("app preferences applied")
    }
    return when {
      importedParts.isEmpty() && booksSkipped > 0 ->
        "Skipped $booksSkipped overlapping book${if (booksSkipped == 1) "" else "s"} — nothing new needed to be imported."
      importedParts.isEmpty() ->
        "Everything was already up to date — nothing new needed to be imported."
      booksSkipped > 0 ->
        "Imported: ${importedParts.joinToString(", ")} ($booksSkipped overlapping skipped)."
      else ->
        "Imported: ${importedParts.joinToString(", ")}."
    }
  }
}

data class BackupMergePlan(
  val torrentsToUpsert: List<BackupTorrentRecord>,
  val directTracksToInsert: List<BackupDirectTrackRecord>,
  val catalogMetaToApply: List<BackupCatalogMetaRecord>,
  val playbackStatesToUpsert: List<BackupPlaybackStateRecord>,
  val historyToInsert: List<BackupHistoryRecord>,
  val bookmarksToInsert: List<BackupBookmarkRecord>,
  val wishlistToInsert: List<BackupWishlistRecord>,
  val searchesToUpsert: List<BackupSearchRecord>,
  val readAlongBooksToUpsert: List<BackupReadAlongBookRecord>,
  val readAlongChaptersToReplace: List<BackupReadAlongChapterRecord>,
  val readAlongImagesToReplace: List<BackupReadAlongImageRecord>,
  val readAlongBookIdsWithReplacedContent: Set<String>,
  val readAlongTracksToUpsert: List<BackupReadAlongTrackRecord>,
  val readAlongTimingsToInsert: List<BackupReadAlongTimingRecord>,
  val readAlongWindowsToInsert: List<BackupReadAlongWindowRecord>,
  val trackKeysToClearSyncBeforeInsert: Set<Pair<String, Int>>,
  val imagePromotions: List<BackupImagePromotion>,
  val preferencesToApply: BackupPreferencesRecord?,
  val newTorrentHashes: Set<String>,
  val newDirectBookIds: Set<String>,
  val updatedCoverUrls: Map<String, String>,
  val affectedReadAlongHashes: Set<String>,
  val summary: BackupImportSummary,
  val torrentHashesToReload: Set<String> = newTorrentHashes,
  val updatedCatalogHashes: Set<String> = emptySet(),
  val updatedPlaybackHashes: Set<String> = emptySet(),
  val updatedBookmarkHashes: Set<String> = emptySet(),
  val pruneOrphanedReadAlong: Boolean = false,
)

private val VALID_INFO_HASH_REGEX = Regex("^([0-9a-f]{40}|http:[0-9a-f]{40})$")
private val MAGNET_BTIH_REGEX = Regex("(?i)xt=urn:btih:([a-f0-9]{40}|[a-z2-7]{32})(?:&|$)")

/** Accepts 40-char hex SHA-1 or `http:<40-char-hex>` and normalizes to lowercase. */
fun normalizeBackupInfoHash(raw: String?): String? {
  val cleaned = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
  return cleaned.takeIf { VALID_INFO_HASH_REGEX.matches(it) }
}

/** Validates that a URL is strictly `http://` or `https://` with a non-blank host and no control characters. */
fun isValidBackupHttpUrl(raw: String?): Boolean {
  val cleaned = raw?.trim() ?: return false
  if (cleaned.isEmpty() || cleaned.any { it.code < 0x20 }) return false
  return runCatching {
    val uri = URI(cleaned)
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
  }.getOrDefault(false)
}

/** Validates a BitTorrent magnet URI with a real BTIH token and no control characters. */
fun isValidBackupMagnetUri(raw: String?): Boolean {
  val cleaned = raw?.trim() ?: return false
  if (cleaned.isEmpty() || cleaned.any { it.code < 0x20 }) return false
  return cleaned.startsWith("magnet:", ignoreCase = true) && MAGNET_BTIH_REGEX.containsMatchIn(cleaned)
}

/** Returns a valid [TextSyncSource] enum name, or null if unrecognized. */
fun normalizeReadAlongSource(raw: String?): String? {
  val cleaned = raw?.trim() ?: return null
  return TextSyncSource.entries.firstOrNull { it.name == cleaned }?.name
}

/**
 * Validates `BookCatalogMetadata`'s serialized `CatalogBook` JSON and strips unsafe non-HTTP(S)
 * `webSeeds` or `text` URLs before storing untrusted backup metadata.
 */
fun sanitizeCatalogBookJson(raw: String?): String? {
  val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
  return runCatching {
    val obj = JSONObject(trimmed)
    val id = obj.optString("id", "").trim()
    val title = obj.optString("title", "").trim()
    val chapters = obj.optJSONArray("chapters") ?: return@runCatching null
    if (id.isEmpty() || title.isEmpty()) return@runCatching null
    val textUrl = obj.optString("text", "").trim()
    if (textUrl.isNotEmpty() && !isValidBackupHttpUrl(textUrl)) {
      obj.put("text", "")
    }
    obj.optJSONArray("webSeeds")?.let { seeds ->
      val safeSeeds = JSONArray()
      for (i in 0 until seeds.length()) {
        val url = seeds.optString(i, "").trim()
        if (isValidBackupHttpUrl(url)) safeSeeds.put(url)
      }
      obj.put("webSeeds", safeSeeds)
    }
    // Validate chapter array objects have non-negative file indices.
    val validChapters = JSONArray()
    for (i in 0 until chapters.length()) {
      val ch = chapters.optJSONObject(i) ?: continue
      if (ch.optInt("index", -1) >= 0) validChapters.put(ch)
    }
    obj.put("chapters", validChapters)
    obj.toString()
  }.getOrNull()
}
