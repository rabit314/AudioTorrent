package com.example.audiotorrent.data.backup

import java.io.File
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
    summary = "Attached EPUB/PDF/FB2/TXT books and embedded illustrations",
    defaultExport = true,
    defaultImport = true,
  ),
  READ_ALONG_SYNC(
    key = "readalong_sync",
    label = "Read-Along Sync & Scripts",
    summary = "Sentence timings, sync windows, offsets, and generated scripts",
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

data class BackupBookSummary(
  val infoHash: String,
  val title: String,
  val isDirectHttp: Boolean,
  val hasReadAlong: Boolean,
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
)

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
  val readAlongTracks: List<BackupReadAlongTrackRecord> = emptyList(),
  val readAlongTimings: List<BackupReadAlongTimingRecord> = emptyList(),
  val readAlongWindows: List<BackupReadAlongWindowRecord> = emptyList(),
  val preferences: BackupPreferencesRecord? = null,
  val warnings: List<String> = emptyList(),
)

data class BackupExportPreview(
  val books: List<BackupBookSummary>,
  val counts: Map<BackupSection, Int>,
)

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
)

data class BackupImportOptions(
  val selectedSections: Set<BackupSection>,
  val conflictStrategy: BackupConflictStrategy = BackupConflictStrategy.KEEP_MINE,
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
    val parts = buildList {
      if (booksAdded > 0) add("$booksAdded new book${if (booksAdded == 1) "" else "s"} added")
      if (booksUpdated > 0) add("$booksUpdated updated")
      if (booksSkipped > 0) add("$booksSkipped skipped")
      if (progressMerged > 0) add("$progressMerged progress entr${if (progressMerged == 1) "y" else "ies"}")
      if (historyAdded > 0) add("$historyAdded history item${if (historyAdded == 1) "" else "s"}")
      if (bookmarksAdded > 0) add("$bookmarksAdded bookmark${if (bookmarksAdded == 1) "" else "s"}")
      if (wishlistAdded > 0) add("$wishlistAdded wishlist item${if (wishlistAdded == 1) "" else "s"}")
      if (searchesAdded > 0) add("$searchesAdded search${if (searchesAdded == 1) "" else "es"}")
      if (readAlongBooksMerged > 0) add("$readAlongBooksMerged Read-Along book${if (readAlongBooksMerged == 1) "" else "s"}")
      if (readAlongTimingsMerged > 0) add("$readAlongTimingsMerged sync timing${if (readAlongTimingsMerged == 1) "" else "s"}")
      if (preferencesApplied) add("app preferences applied")
    }
    return if (parts.isEmpty()) "Everything was already up to date — nothing new needed to be imported."
    else "Imported: ${parts.joinToString(", ")}."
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
)

private val VALID_INFO_HASH_REGEX = Regex("^([0-9a-f]{40}|http:[0-9a-f]{40})$")

/** Accepts 40-char hex SHA-1 or `http:<40-char-hex>` and normalizes to lowercase. */
fun normalizeBackupInfoHash(raw: String?): String? {
  val cleaned = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
  return cleaned.takeIf { VALID_INFO_HASH_REGEX.matches(it) }
}
