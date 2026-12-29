package com.example.audiotorrent.data.backup

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.example.audiotorrent.BuildConfig
import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import com.example.audiotorrent.data.lyrics.BookImageUtils
import com.example.audiotorrent.data.lyrics.ReaderPreferences
import com.example.audiotorrent.data.lyrics.TextSyncSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Android persistence, SAF streaming, staged image promotion, and incremental reload adapter
 * for cross-platform `.atbackup` v1 archives. Excluded from `:desktop`.
 */
class AndroidBackupAccess(
  context: Context,
  private val database: TorrentDatabase,
  private val catalogMetadata: BookCatalogMetadata,
  private val readerPreferences: ReaderPreferences,
  private val homeDiscovery: HomeDiscoveryFeed,
  private val onReloadTorrents: suspend (hashesToReload: Set<String>, updatedCoverUrls: Map<String, String>, updatedCatalogHashes: Set<String>) -> Unit,
  private val onReloadDirectBooks: suspend (newBookIds: Set<String>) -> Unit,
  private val onReloadReadAlong: (affectedHashes: Set<String>) -> Unit,
  private val onPlaybackImported: (updatedPlaybackHashes: Set<String>, updatedBookmarkHashes: Set<String>, updatedCatalogHashes: Set<String>) -> Unit = { _, _, _ -> },
  private val onDataImported: () -> Unit,
) {
  private val appContext = context.applicationContext
  private val discoveryPrefs = appContext.getSharedPreferences("home_discovery", Context.MODE_PRIVATE)
  private val incomingDir = File(appContext.cacheDir, "incoming_backup")

  fun defaultExportFileName(now: Date = Date()): String {
    val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(now)
    return BackupArchive.defaultFileName(stamp)
  }

  /**
   * Lightweight SQLite aggregate preview: never loads `.torrent` blobs, EPUB chapter text,
   * or timing strings into memory just to render the Export dialog.
   */
  suspend fun buildExportPreview(): Result<BackupExportPreview> = withContext(Dispatchers.IO) {
    runCatching { readLightweightExportPreview() }
  }

  suspend fun exportToUri(uri: Uri, options: BackupExportOptions): Result<Pair<BackupManifest, List<String>>> =
    withContext(Dispatchers.IO) {
      runCatching {
        val snapshot = readSnapshot()
        val payload = BackupMergeEngine.buildExportPayload(
          snapshot = snapshot,
          options = options,
          appVersion = BuildConfig.VERSION_NAME,
          platform = BackupPlatform.ANDROID,
        )
        if (payload.manifest.selectedSections.isEmpty()) {
          throw IOException("Nothing matched the selected books and categories to export.")
        }
        val outStream = appContext.contentResolver.openOutputStream(uri)
          ?: throw IOException("Couldn't open the selected location for writing.")
        val warnings = outStream.use { BackupArchive.writeArchive(payload, it) }
        payload.manifest to warnings
      }.onFailure {
        // Best-effort cleanup of the empty/partial SAF document created by CreateDocument.
        runCatching {
          if (DocumentsContract.isDocumentUri(appContext, uri)) {
            DocumentsContract.deleteDocument(appContext.contentResolver, uri)
          } else if (uri.scheme == "file") {
            uri.path?.let { File(it).delete() }
          }
        }
      }
    }

  /**
   * Copies an incoming SAF/intent URI into a bounded temp file under `cacheDir/incoming_backup/`
   * so read permissions never expire across Activity/Compose lifecycle changes.
   */
  suspend fun stageIncomingUri(uri: Uri, requireExtensionOrMagic: Boolean = false): Result<File> =
    withContext(Dispatchers.IO) {
      runCatching {
        cleanStaleIncomingFiles()
        incomingDir.mkdirs()
        val displayName = resolveDisplayName(uri)
        val looksLikeBackup = displayName.endsWith(BackupArchive.FILE_EXTENSION, ignoreCase = true) ||
          uri.path?.endsWith(BackupArchive.FILE_EXTENSION, ignoreCase = true) == true
        val dest = File(incomingDir, "import_${UUID.randomUUID()}${BackupArchive.FILE_EXTENSION}")
        try {
          val input = appContext.contentResolver.openInputStream(uri)
            ?: throw IOException("Couldn't read the selected backup file.")
          input.use { src ->
            FileOutputStream(dest).buffered().use { dst ->
              val buf = ByteArray(32 * 1024)
              var total = 0L
              while (true) {
                val n = src.read(buf)
                if (n <= 0) break
                total += n
                if (total > BackupArchive.MAX_TOTAL_UNCOMPRESSED_BYTES) {
                  throw IOException("Selected backup file is too large.")
                }
                dst.write(buf, 0, n)
              }
            }
          }
          if (requireExtensionOrMagic && !looksLikeBackup) {
            val valid = dest.inputStream().use { BackupArchive.isBackupArchive(it) }
            if (!valid) throw IOException("This file is not an AudioTorrent backup (.atbackup).")
          }
          dest
        } catch (t: Throwable) {
          dest.delete()
          throw t
        }
      }
    }

  suspend fun inspectFile(file: File): Result<BackupInspectResult> = withContext(Dispatchers.IO) {
    runCatching {
      val (manifest, presentSections) = file.inputStream().use {
        BackupArchive.inspectArchive(it).getOrThrow()
      }
      val localBooks = readLocalBookMap()
      BackupMergeEngine.inspectForImport(manifest, presentSections, localBooks)
    }
  }

  suspend fun importFromFile(
    file: File,
    options: BackupImportOptions,
    deleteSourceAfter: Boolean = false,
  ): Result<BackupImportSummary> = withContext(Dispatchers.IO) {
    cleanStaleStagingDirs()
    val stagingDir = File(database.readAlongImagesDir, ".import_staging_${UUID.randomUUID()}")
    var succeeded = false
    try {
      val payload = file.inputStream().use {
        BackupArchive.readArchiveForImport(it, options.selectedSections, stagingDir).getOrThrow()
      }
      val local = readSnapshot()
      val plan = BackupMergeEngine.planMerge(
        local = local,
        incoming = payload,
        options = options,
        targetPlatform = BackupPlatform.ANDROID,
        targetImagesDir = database.readAlongImagesDir,
      )

      val orphanedBookIds = applyMergeTransaction(plan)
      promoteStagedImages(plan.imagePromotions)
      orphanedBookIds.forEach { bookId ->
        runCatching {
          val dir = BookImageUtils.safeBookDir(database.readAlongImagesDir, bookId)
          if (dir.exists()) dir.deleteRecursively()
        }
      }

      // Apply SharedPreferences-backed metadata through cache-aware helpers after DB commit.
      plan.catalogMetaToApply.forEach { record ->
        catalogMetadata.applyBackupRecord(record)
      }

      // Preferences are applied only when explicitly checked in BackupImportOptions.
      plan.preferencesToApply?.let { prefs ->
        readerPreferences.applyBackupRecord(prefs)
        prefs.homeDiscoverySource?.let { raw ->
          AudioBookSource.entries.firstOrNull { it.name == raw }?.let { source ->
            withContext(Dispatchers.Main) { homeDiscovery.selectSource(source) }
          }
        }
      }

      // Incremental live engine reloads — never touches active streams or offline files.
      if (plan.torrentHashesToReload.isNotEmpty() || plan.updatedCoverUrls.isNotEmpty() || plan.updatedCatalogHashes.isNotEmpty()) {
        runCatching {
          onReloadTorrents(plan.torrentHashesToReload, plan.updatedCoverUrls, plan.updatedCatalogHashes)
        }
      }
      if (plan.newDirectBookIds.isNotEmpty()) {
        runCatching { onReloadDirectBooks(plan.newDirectBookIds) }
      }
      if (plan.affectedReadAlongHashes.isNotEmpty()) {
        withContext(Dispatchers.Main) {
          onReloadReadAlong(plan.affectedReadAlongHashes)
        }
      }
      if (plan.updatedPlaybackHashes.isNotEmpty() || plan.updatedBookmarkHashes.isNotEmpty() || plan.updatedCatalogHashes.isNotEmpty()) {
        withContext(Dispatchers.Main) {
          onPlaybackImported(plan.updatedPlaybackHashes, plan.updatedBookmarkHashes, plan.updatedCatalogHashes)
        }
      }
      withContext(Dispatchers.Main) {
        onDataImported()
      }

      succeeded = true
      Result.success(plan.summary)
    } catch (t: Throwable) {
      Result.failure(t)
    } finally {
      runCatching { if (stagingDir.exists()) stagingDir.deleteRecursively() }
      // Delete the staged incoming file ONLY on success so retrying after a failure works cleanly.
      if (succeeded && deleteSourceAfter) {
        deleteStagedFileIfManaged(file)
      }
    }
  }

  fun deleteStagedFileIfManaged(file: File?) {
    if (file == null) return
    runCatching {
      if (file.isFile && file.canonicalPath.startsWith(incomingDir.canonicalPath + File.separator)) {
        file.delete()
      }
    }
  }

  private fun resolveDisplayName(uri: Uri): String = runCatching {
    appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
      if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else ""
    }.orEmpty()
  }.getOrDefault("")

  private fun cleanStaleIncomingFiles() {
    runCatching {
      val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
      incomingDir.listFiles()?.forEach { f ->
        if (f.isFile && f.lastModified() < cutoff) f.delete()
      }
    }
  }

  private fun cleanStaleStagingDirs() {
    runCatching {
      val cutoff = System.currentTimeMillis() - 60L * 60L * 1000L
      database.readAlongImagesDir.listFiles()?.forEach { dir ->
        if (dir.isDirectory && dir.name.startsWith(".import_staging_") && dir.lastModified() < cutoff) {
          dir.deleteRecursively()
        }
      }
    }
  }

  private fun readLocalBookMap(): Map<String, String> {
    val db = database.readableDatabase
    val out = LinkedHashMap<String, String>()
    db.query("torrents", arrayOf("info_hash", "name"), null, null, null, null, null).use { c ->
      while (c.moveToNext()) {
        normalizeBackupInfoHash(c.getString(0))?.let { hash ->
          out[hash] = c.getString(1) ?: hash
        }
      }
    }
    return out
  }

  private fun readLightweightExportPreview(): BackupExportPreview {
    val db = database.readableDatabase
    val scriptSource = TextSyncSource.WHISPER_SCRIPT.name

    fun countByHash(sql: String, args: Array<String>? = null): Map<String, Int> {
      val map = HashMap<String, Int>()
      db.rawQuery(sql, args).use { c ->
        while (c.moveToNext()) {
          val hash = normalizeBackupInfoHash(c.getString(0)) ?: continue
          map[hash] = (map[hash] ?: 0) + c.getInt(1)
        }
      }
      return map
    }

    fun singleInt(sql: String, args: Array<String>? = null): Int =
      db.rawQuery(sql, args).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    val pbByHash = countByHash("SELECT info_hash, COUNT(*) FROM playback_state GROUP BY info_hash")
    val histByHash = countByHash("SELECT info_hash, COUNT(*) FROM playback_history GROUP BY info_hash")
    val bmByHash = countByHash("SELECT info_hash, COUNT(*) FROM bookmarks GROUP BY info_hash")
    val nonScriptRaByHash = countByHash(
      "SELECT info_hash, COUNT(*) FROM readalong_books WHERE source != ? GROUP BY info_hash",
      arrayOf(scriptSource),
    )
    val scriptRaHashes = HashSet<String>()
    db.rawQuery("SELECT DISTINCT info_hash FROM readalong_books WHERE source = ?", arrayOf(scriptSource)).use { c ->
      while (c.moveToNext()) {
        normalizeBackupInfoHash(c.getString(0))?.let(scriptRaHashes::add)
      }
    }
    val timingsByHash = countByHash("SELECT info_hash, COUNT(*) FROM readalong_timings GROUP BY info_hash")
    val trackCorrByHash = countByHash(
      "SELECT info_hash, COUNT(*) FROM readalong_tracks WHERE offset_ms != 0 OR chapter_hint IS NOT NULL GROUP BY info_hash"
    )

    val perBookStats = LinkedHashMap<String, BackupBookStats>()
    val books = ArrayList<BackupBookSummary>()
    db.query("torrents", arrayOf("info_hash", "name"), null, null, null, null, null).use { c ->
      while (c.moveToNext()) {
        val hash = normalizeBackupInfoHash(c.getString(0)) ?: continue
        val rawName = c.getString(1).orEmpty()
        val cleanTitle = catalogMetadata.book(hash)?.title?.takeIf { it.isNotBlank() }
          ?: catalogMetadata.title(hash)?.takeIf { it.isNotBlank() }
          ?: rawName.ifBlank { hash.take(12) }
        val raBookCount = nonScriptRaByHash[hash] ?: 0
        val raSyncCount = (timingsByHash[hash] ?: 0) + (trackCorrByHash[hash] ?: 0)
        val hasScript = hash in scriptRaHashes && raSyncCount > 0
        val stats = BackupBookStats(
          progressCount = (pbByHash[hash] ?: 0) + (histByHash[hash] ?: 0),
          bookmarkCount = bmByHash[hash] ?: 0,
          readAlongBookCount = raBookCount,
          readAlongSyncCount = raSyncCount,
          hasScript = hasScript,
        )
        perBookStats[hash] = stats
        books += BackupBookSummary(
          infoHash = hash,
          title = cleanTitle,
          isDirectHttp = hash.startsWith("http:"),
          hasReadAlong = raBookCount > 0,
          hasScript = hasScript,
          stats = stats,
        )
      }
    }
    books.sortBy { it.title.lowercase(Locale.ROOT) }

    val counts = LinkedHashMap<BackupSection, Int>()
    counts[BackupSection.LIBRARY] = books.size
    counts[BackupSection.PROGRESS] = singleInt("SELECT COUNT(*) FROM playback_state") +
      singleInt("SELECT COUNT(*) FROM playback_history")
    counts[BackupSection.BOOKMARKS] = singleInt("SELECT COUNT(*) FROM bookmarks")
    counts[BackupSection.WISHLIST] = singleInt("SELECT COUNT(*) FROM wishlist_books")
    counts[BackupSection.SEARCHES] = singleInt("SELECT COUNT(*) FROM recent_searches")
    counts[BackupSection.READ_ALONG_BOOKS] = singleInt(
      "SELECT COUNT(*) FROM readalong_books WHERE source != ?",
      arrayOf(scriptSource),
    )
    counts[BackupSection.READ_ALONG_SYNC] = singleInt("SELECT COUNT(*) FROM readalong_timings") +
      singleInt("SELECT COUNT(*) FROM readalong_tracks WHERE offset_ms != 0 OR chapter_hint IS NOT NULL")
    counts[BackupSection.PREFERENCES] = 1
    return BackupExportPreview(books = books, counts = counts, perBookStats = perBookStats)
  }

  private fun readSnapshot(): BackupSnapshot {
    val db = database.readableDatabase
    val torrents = ArrayList<BackupTorrentRecord>()
    val knownHashes = HashSet<String>()

    db.query("torrents", arrayOf("info_hash", "name", "added_at", "magnet_uri", "torrent_bytes", "cover_url"), null, null, null, null, "added_at DESC").use { c ->
      while (c.moveToNext()) {
        val hash = normalizeBackupInfoHash(c.getString(0)) ?: continue
        knownHashes += hash
        torrents += BackupTorrentRecord(
          infoHash = hash,
          name = c.getString(1) ?: hash,
          addedAt = c.getLong(2),
          magnetUri = if (c.isNull(3)) null else c.getString(3),
          coverUrl = if (c.isNull(5)) null else c.getString(5),
          torrentBytes = if (c.isNull(4)) null else c.getBlob(4),
        )
      }
    }

    val directTracks = ArrayList<BackupDirectTrackRecord>()
    db.query("direct_audio_tracks", arrayOf("book_id", "track_index", "title", "audio_url", "size_bytes"), null, null, null, null, "book_id, track_index").use { c ->
      while (c.moveToNext()) {
        val bookId = normalizeBackupInfoHash(c.getString(0)) ?: continue
        directTracks += BackupDirectTrackRecord(
          bookId = bookId,
          trackIndex = c.getInt(1),
          title = c.getString(2) ?: "",
          audioUrl = c.getString(3) ?: "",
          sizeBytes = c.getLong(4),
        )
      }
    }

    val playbackStates = ArrayList<BackupPlaybackStateRecord>()
    db.query("playback_state", arrayOf("info_hash", "file_index", "position_ms", "duration_ms", "updated_at", "completed"), null, null, null, null, null).use { c ->
      while (c.moveToNext()) {
        val hash = normalizeBackupInfoHash(c.getString(0)) ?: continue
        playbackStates += BackupPlaybackStateRecord(
          infoHash = hash,
          fileIndex = c.getInt(1),
          positionMs = c.getLong(2),
          durationMs = c.getLong(3),
          updatedAt = c.getLong(4),
          completed = c.getInt(5) != 0,
        )
      }
    }

    val history = ArrayList<BackupHistoryRecord>()
    db.query("playback_history", arrayOf("info_hash", "file_index", "file_name", "position_ms", "duration_ms", "played_at"), null, null, null, null, "played_at DESC").use { c ->
      while (c.moveToNext()) {
        val hash = normalizeBackupInfoHash(c.getString(0)) ?: continue
        history += BackupHistoryRecord(
          infoHash = hash,
          fileIndex = c.getInt(1),
          fileName = c.getString(2) ?: "",
          positionMs = c.getLong(3),
          durationMs = c.getLong(4),
          playedAt = c.getLong(5),
        )
      }
    }

    val bookmarks = ArrayList<BackupBookmarkRecord>()
    db.query("bookmarks", arrayOf("info_hash", "file_index", "chapter_title", "position_ms", "note", "created_at"), null, null, null, null, "created_at ASC").use { c ->
      while (c.moveToNext()) {
        val hash = normalizeBackupInfoHash(c.getString(0)) ?: continue
        bookmarks += BackupBookmarkRecord(
          infoHash = hash,
          fileIndex = c.getInt(1),
          chapterTitle = c.getString(2) ?: "",
          positionMs = c.getLong(3),
          note = if (c.isNull(4)) null else c.getString(4),
          createdAt = c.getLong(5),
        )
      }
    }

    val wishlist = ArrayList<BackupWishlistRecord>()
    db.query("wishlist_books", arrayOf("info_hash", "title", "author", "cover_url", "magnet_uri", "added_at"), null, null, null, null, "added_at DESC").use { c ->
      while (c.moveToNext()) {
        wishlist += BackupWishlistRecord(
          infoHash = c.getString(0) ?: continue,
          title = c.getString(1) ?: "",
          author = if (c.isNull(2)) "" else c.getString(2),
          coverUrl = if (c.isNull(3)) null else c.getString(3),
          magnetUri = c.getString(4) ?: continue,
          addedAt = c.getLong(5),
        )
      }
    }

    val searches = ArrayList<BackupSearchRecord>()
    db.query("recent_searches", arrayOf("query", "searched_at"), null, null, null, null, "searched_at DESC").use { c ->
      while (c.moveToNext()) {
        val q = c.getString(0)?.takeIf { it.isNotBlank() } ?: continue
        searches += BackupSearchRecord(q, c.getLong(1))
      }
    }

    val raBooks = ArrayList<BackupReadAlongBookRecord>()
    db.query("readalong_books", arrayOf("id", "info_hash", "title", "author", "isbn", "file_name", "source"), null, null, null, null, null).use { c ->
      while (c.moveToNext()) {
        val id = c.getString(0) ?: continue
        val hash = normalizeBackupInfoHash(c.getString(1)) ?: continue
        raBooks += BackupReadAlongBookRecord(
          id = id,
          infoHash = hash,
          title = c.getString(2) ?: "",
          author = if (c.isNull(3)) null else c.getString(3),
          isbn = if (c.isNull(4)) null else c.getString(4),
          fileName = c.getString(5) ?: "book.epub",
          source = c.getString(6) ?: "NARRATION",
        )
      }
    }

    val raChapters = ArrayList<BackupReadAlongChapterRecord>()
    db.query("readalong_chapters", arrayOf("book_id", "chapter_index", "chapter_id", "href", "title", "content", "word_count"), null, null, null, null, "book_id, chapter_index").use { c ->
      while (c.moveToNext()) {
        raChapters += BackupReadAlongChapterRecord(
          bookId = c.getString(0) ?: continue,
          chapterIndex = c.getInt(1),
          chapterId = c.getString(2) ?: "",
          href = c.getString(3) ?: "",
          title = c.getString(4) ?: "",
          content = c.getString(5) ?: "",
          wordCount = c.getInt(6),
        )
      }
    }

    val raImages = ArrayList<BackupReadAlongImageRecord>()
    db.query("readalong_images", arrayOf("book_id", "chapter_index", "image_order", "image_id", "char_offset", "alt_text", "file_path", "width", "height"), null, null, null, null, "book_id, chapter_index, image_order").use { c ->
      while (c.moveToNext()) {
        val localPath = c.getString(6) ?: ""
        raImages += BackupReadAlongImageRecord(
          bookId = c.getString(0) ?: continue,
          chapterIndex = c.getInt(1),
          imageOrder = c.getInt(2),
          imageId = c.getString(3) ?: "",
          charOffset = c.getInt(4),
          altText = c.getString(5) ?: "",
          archivePath = "",
          width = c.getInt(7),
          height = c.getInt(8),
          localFilePath = localPath.takeIf { it.isNotBlank() },
        )
      }
    }

    val raTracks = ArrayList<BackupReadAlongTrackRecord>()
    db.query("readalong_tracks", arrayOf("info_hash", "file_index", "book_id", "offset_ms", "chapter_hint"), null, null, null, null, null).use { c ->
      while (c.moveToNext()) {
        val hash = normalizeBackupInfoHash(c.getString(0)) ?: continue
        raTracks += BackupReadAlongTrackRecord(
          infoHash = hash,
          fileIndex = c.getInt(1),
          bookId = c.getString(2) ?: continue,
          offsetMs = c.getLong(3),
          chapterHint = if (c.isNull(4)) null else c.getInt(4),
        )
      }
    }

    val raTimings = ArrayList<BackupReadAlongTimingRecord>()
    db.query("readalong_timings", arrayOf("info_hash", "file_index", "book_id", "sentence_id", "start_ms", "end_ms", "text"), null, null, null, null, null).use { c ->
      while (c.moveToNext()) {
        val hash = normalizeBackupInfoHash(c.getString(0)) ?: continue
        raTimings += BackupReadAlongTimingRecord(
          infoHash = hash,
          fileIndex = c.getInt(1),
          bookId = c.getString(2) ?: continue,
          sentenceId = c.getLong(3),
          startMs = c.getLong(4),
          endMs = c.getLong(5),
          text = c.getString(6) ?: "",
        )
      }
    }

    val raWindows = ArrayList<BackupReadAlongWindowRecord>()
    db.query("readalong_windows", arrayOf("info_hash", "file_index", "book_id", "start_ms", "end_ms"), null, null, null, null, null).use { c ->
      while (c.moveToNext()) {
        val hash = normalizeBackupInfoHash(c.getString(0)) ?: continue
        raWindows += BackupReadAlongWindowRecord(
          infoHash = hash,
          fileIndex = c.getInt(1),
          bookId = c.getString(2) ?: continue,
          startMs = c.getLong(3),
          endMs = c.getLong(4),
        )
      }
    }

    val discoverySource = HomeDiscoveryFeed.fromPersisted(discoveryPrefs.getString("selected_source", null)).name
    val prefs = readerPreferences.toBackupRecord(discoverySource)
    val meta = catalogMetadata.exportAll(knownHashes)

    return BackupSnapshot(
      torrents = torrents,
      directTracks = directTracks,
      catalogMeta = meta,
      playbackStates = playbackStates,
      history = history,
      bookmarks = bookmarks,
      wishlist = wishlist,
      searches = searches,
      readAlongBooks = raBooks,
      readAlongChapters = raChapters,
      readAlongImages = raImages,
      readAlongTracks = raTracks,
      readAlongTimings = raTimings,
      readAlongWindows = raWindows,
      preferences = prefs,
    )
  }

  private fun applyMergeTransaction(plan: BackupMergePlan): List<String> {
    val db = database.writableDatabase
    val orphanedBookIds = ArrayList<String>()
    db.beginTransaction()
    try {
      plan.torrentsToUpsert.forEach { t ->
        db.insertWithOnConflict("torrents", null, ContentValues().apply {
          put("info_hash", t.infoHash)
          put("name", t.name)
          put("added_at", t.addedAt)
          if (t.magnetUri != null) put("magnet_uri", t.magnetUri) else putNull("magnet_uri")
          if (t.torrentBytes != null) put("torrent_bytes", t.torrentBytes) else putNull("torrent_bytes")
          if (t.coverUrl != null) put("cover_url", t.coverUrl) else putNull("cover_url")
        }, SQLiteDatabase.CONFLICT_REPLACE)
      }

      // Newly imported direct tracks ALWAYS arrive stream-ready (downloaded_bytes=0, wanted=0).
      plan.directTracksToInsert.forEach { d ->
        db.insertWithOnConflict("direct_audio_tracks", null, ContentValues().apply {
          put("book_id", d.bookId)
          put("track_index", d.trackIndex)
          put("title", d.title)
          put("audio_url", d.audioUrl)
          put("size_bytes", d.sizeBytes)
          put("downloaded_bytes", 0L)
          put("wanted", 0)
        }, SQLiteDatabase.CONFLICT_IGNORE)
      }

      plan.playbackStatesToUpsert.forEach { s ->
        db.insertWithOnConflict("playback_state", null, ContentValues().apply {
          put("info_hash", s.infoHash)
          put("file_index", s.fileIndex)
          put("position_ms", s.positionMs)
          put("duration_ms", s.durationMs)
          put("updated_at", s.updatedAt)
          put("completed", if (s.completed) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
      }

      // Upsert playback_history per (info_hash, file_index) — never create duplicate chapter rows.
      plan.historyToInsert.forEach { h ->
        val cv = ContentValues().apply {
          put("info_hash", h.infoHash)
          put("file_index", h.fileIndex)
          put("file_name", h.fileName)
          put("position_ms", h.positionMs)
          put("duration_ms", h.durationMs)
          put("played_at", h.playedAt)
        }
        val updated = db.update(
          "playback_history",
          cv,
          "info_hash = ? AND file_index = ?",
          arrayOf(h.infoHash, h.fileIndex.toString()),
        )
        if (updated == 0) {
          db.insert("playback_history", null, cv)
        }
      }

      plan.bookmarksToInsert.forEach { b ->
        db.insert("bookmarks", null, ContentValues().apply {
          put("info_hash", b.infoHash)
          put("file_index", b.fileIndex)
          put("chapter_title", b.chapterTitle)
          put("position_ms", b.positionMs)
          if (b.note != null) put("note", b.note) else putNull("note")
          put("created_at", b.createdAt)
        })
      }

      plan.wishlistToInsert.forEach { w ->
        db.insertWithOnConflict("wishlist_books", null, ContentValues().apply {
          put("info_hash", w.infoHash)
          put("title", w.title)
          put("author", w.author)
          if (w.coverUrl != null) put("cover_url", w.coverUrl) else putNull("cover_url")
          put("magnet_uri", w.magnetUri)
          put("added_at", w.addedAt)
        }, SQLiteDatabase.CONFLICT_IGNORE)
      }

      plan.searchesToUpsert.forEach { s ->
        db.insertWithOnConflict("recent_searches", null, ContentValues().apply {
          put("query", s.query)
          put("searched_at", s.searchedAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
      }

      plan.readAlongBooksToUpsert.forEach { b ->
        db.insertWithOnConflict("readalong_books", null, ContentValues().apply {
          put("id", b.id)
          put("info_hash", b.infoHash)
          put("title", b.title)
          if (b.author != null) put("author", b.author) else putNull("author")
          if (b.isbn != null) put("isbn", b.isbn) else putNull("isbn")
          put("file_name", b.fileName)
          put("source", b.source)
        }, SQLiteDatabase.CONFLICT_REPLACE)
      }

      plan.readAlongBookIdsWithReplacedContent.forEach { bookId ->
        db.delete("readalong_chapters", "book_id = ?", arrayOf(bookId))
        db.delete("readalong_images", "book_id = ?", arrayOf(bookId))
      }

      plan.readAlongChaptersToReplace.forEach { c ->
        db.insertWithOnConflict("readalong_chapters", null, ContentValues().apply {
          put("book_id", c.bookId)
          put("chapter_index", c.chapterIndex)
          put("chapter_id", c.chapterId)
          put("href", c.href)
          put("title", c.title)
          put("content", c.content)
          put("word_count", c.wordCount)
        }, SQLiteDatabase.CONFLICT_REPLACE)
      }

      plan.readAlongImagesToReplace.forEach { img ->
        val destPath = img.localFilePath ?: return@forEach
        db.insertWithOnConflict("readalong_images", null, ContentValues().apply {
          put("book_id", img.bookId)
          put("chapter_index", img.chapterIndex)
          put("image_order", img.imageOrder)
          put("image_id", img.imageId)
          put("char_offset", img.charOffset)
          put("alt_text", img.altText)
          put("file_path", destPath)
          put("width", img.width)
          put("height", img.height)
        }, SQLiteDatabase.CONFLICT_REPLACE)
      }

      plan.trackKeysToClearSyncBeforeInsert.forEach { (hash, fileIndex) ->
        db.delete("readalong_timings", "info_hash = ? AND file_index = ?", arrayOf(hash, fileIndex.toString()))
        db.delete("readalong_windows", "info_hash = ? AND file_index = ?", arrayOf(hash, fileIndex.toString()))
        db.delete("page_text_cache", "info_hash = ? AND file_index = ?", arrayOf(hash, fileIndex.toString()))
      }

      plan.readAlongTracksToUpsert.forEach { t ->
        db.insertWithOnConflict("readalong_tracks", null, ContentValues().apply {
          put("info_hash", t.infoHash)
          put("file_index", t.fileIndex)
          put("book_id", t.bookId)
          put("offset_ms", t.offsetMs)
          if (t.chapterHint != null) put("chapter_hint", t.chapterHint) else putNull("chapter_hint")
        }, SQLiteDatabase.CONFLICT_REPLACE)
      }

      plan.readAlongTimingsToInsert.forEach { t ->
        db.insertWithOnConflict("readalong_timings", null, ContentValues().apply {
          put("info_hash", t.infoHash)
          put("file_index", t.fileIndex)
          put("book_id", t.bookId)
          put("sentence_id", t.sentenceId)
          put("start_ms", t.startMs)
          put("end_ms", t.endMs)
          put("text", t.text)
        }, SQLiteDatabase.CONFLICT_IGNORE)
      }

      plan.readAlongWindowsToInsert.forEach { w ->
        db.insertWithOnConflict("readalong_windows", null, ContentValues().apply {
          put("info_hash", w.infoHash)
          put("file_index", w.fileIndex)
          put("book_id", w.bookId)
          put("start_ms", w.startMs)
          put("end_ms", w.endMs)
        }, SQLiteDatabase.CONFLICT_IGNORE)
      }

      if (plan.pruneOrphanedReadAlong) {
        db.rawQuery("SELECT id FROM readalong_books WHERE id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)", null).use { c ->
          while (c.moveToNext()) {
            c.getString(0)?.let(orphanedBookIds::add)
          }
        }
        db.execSQL("DELETE FROM readalong_images WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
        db.execSQL("DELETE FROM readalong_chapters WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
        db.execSQL("DELETE FROM readalong_books WHERE id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
      }

      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    return orphanedBookIds
  }

  private fun promoteStagedImages(promotions: List<BackupImagePromotion>) {
    val promotedDestinations = HashSet<String>()
    promotions.forEach { p ->
      runCatching {
        val destKey = p.destinationFile.canonicalPath
        if (!promotedDestinations.add(destKey)) return@forEach
        if (!p.stagedFile.isFile) return@forEach
        p.destinationFile.parentFile?.mkdirs()
        if (p.destinationFile.exists()) p.destinationFile.delete()
        if (!p.stagedFile.renameTo(p.destinationFile)) {
          p.stagedFile.inputStream().use { src ->
            FileOutputStream(p.destinationFile).use { dst -> src.copyTo(dst) }
          }
          p.stagedFile.delete()
        }
      }
    }
  }
}
