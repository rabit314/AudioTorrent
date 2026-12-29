package com.example.audiotorrent.data.backup

import com.example.audiotorrent.data.BookCatalogMetadata
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import com.example.audiotorrent.data.lyrics.BookImageUtils
import com.example.audiotorrent.data.lyrics.ReaderPreferences
import com.example.audiotorrent.data.lyrics.TextSyncSource
import com.example.audiotorrent.desktop.DesktopPaths
import com.example.audiotorrent.desktop.PortableJsonPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.sql.Types
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Windows Desktop persistence, JDBC transaction, staged image promotion, and incremental reload
 * adapter for cross-platform `.atbackup` v1 archives.
 */
class DesktopBackupAccess(
  private val database: TorrentDatabase,
  private val catalogMetadata: BookCatalogMetadata,
  private val readerPreferences: ReaderPreferences,
  private val homeDiscovery: HomeDiscoveryFeed,
  private val homePrefs: PortableJsonPrefs,
  private val onReloadTorrents: suspend (hashesToReload: Set<String>, updatedCoverUrls: Map<String, String>, updatedCatalogHashes: Set<String>) -> Unit,
  private val onReloadDirectBooks: suspend (newBookIds: Set<String>) -> Unit,
  private val onReloadReadAlong: (affectedHashes: Set<String>) -> Unit,
  private val onPlaybackImported: (updatedBookmarkHashes: Set<String>, updatedCatalogHashes: Set<String>) -> Unit = { _, _ -> },
  private val onDataImported: () -> Unit,
) {
  private val exportDateTimeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.US)

  fun defaultExportFileName(now: LocalDateTime = LocalDateTime.now()): String =
    BackupArchive.defaultFileName(now.format(exportDateTimeFmt))

  /**
   * Lightweight SQLite aggregate preview: never loads `.torrent` blobs, EPUB chapter text,
   * or timing strings into memory just to render the Export dialog.
   */
  suspend fun buildExportPreview(): Result<BackupExportPreview> = withContext(Dispatchers.IO) {
    runCatching { readLightweightExportPreview() }
  }

  suspend fun exportToFile(targetFile: File, options: BackupExportOptions): Result<Pair<BackupManifest, List<String>>> =
    withContext(Dispatchers.IO) {
      val parent = targetFile.absoluteFile.parentFile
      val tmpFile = File(parent ?: File("."), ".${targetFile.name}.${UUID.randomUUID()}.tmp")
      runCatching {
        val snapshot = readSnapshot()
        val payload = BackupMergeEngine.buildExportPayload(
          snapshot = snapshot,
          options = options,
          appVersion = DesktopPaths.APP_VERSION,
          platform = BackupPlatform.DESKTOP,
        )
        if (payload.manifest.selectedSections.isEmpty()) {
          throw IOException("Nothing matched the selected books and categories to export.")
        }
        parent?.mkdirs()
        val warnings = FileOutputStream(tmpFile).use { BackupArchive.writeArchive(payload, it) }
        try {
          Files.move(
            tmpFile.toPath(),
            targetFile.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
          )
        } catch (_: Throwable) {
          Files.move(tmpFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        payload.manifest to warnings
      }.onFailure {
        runCatching { if (tmpFile.exists()) tmpFile.delete() }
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

  suspend fun importFromFile(file: File, options: BackupImportOptions): Result<BackupImportSummary> =
    withContext(Dispatchers.IO) {
      cleanStaleStagingDirs()
      val stagingDir = File(database.readAlongImagesDir, ".import_staging_${UUID.randomUUID()}")
      try {
        val payload = file.inputStream().use {
          BackupArchive.readArchiveForImport(it, options.selectedSections, stagingDir).getOrThrow()
        }
        val local = readSnapshot()
        val plan = BackupMergeEngine.planMerge(
          local = local,
          incoming = payload,
          options = options,
          targetPlatform = BackupPlatform.DESKTOP,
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

        plan.catalogMetaToApply.forEach { record ->
          catalogMetadata.applyBackupRecord(record)
        }

        plan.preferencesToApply?.let { prefs ->
          readerPreferences.applyBackupRecord(prefs)
          prefs.homeDiscoverySource?.let { raw ->
            AudioBookSource.entries.firstOrNull { it.name == raw }?.let { source ->
              homeDiscovery.selectSource(source)
            }
          }
        }

        if (plan.torrentHashesToReload.isNotEmpty() || plan.updatedCoverUrls.isNotEmpty() || plan.updatedCatalogHashes.isNotEmpty()) {
          runCatching {
            onReloadTorrents(plan.torrentHashesToReload, plan.updatedCoverUrls, plan.updatedCatalogHashes)
          }
        }
        if (plan.newDirectBookIds.isNotEmpty()) {
          runCatching { onReloadDirectBooks(plan.newDirectBookIds) }
        }
        if (plan.affectedReadAlongHashes.isNotEmpty()) {
          onReloadReadAlong(plan.affectedReadAlongHashes)
        }
        if (plan.updatedBookmarkHashes.isNotEmpty() || plan.updatedCatalogHashes.isNotEmpty()) {
          onPlaybackImported(plan.updatedBookmarkHashes, plan.updatedCatalogHashes)
        }
        onDataImported()

        Result.success(plan.summary)
      } catch (t: Throwable) {
        Result.failure(t)
      } finally {
        runCatching { if (stagingDir.exists()) stagingDir.deleteRecursively() }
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

  private fun readLocalBookMap(): Map<String, String> = database.withDb { conn ->
    val out = LinkedHashMap<String, String>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT info_hash, name FROM torrents").use { rs ->
        while (rs.next()) {
          normalizeBackupInfoHash(rs.getString(1))?.let { hash ->
            out[hash] = rs.getString(2) ?: hash
          }
        }
      }
    }
    out
  }

  private fun readLightweightExportPreview(): BackupExportPreview = database.withDb { conn ->
    val scriptSource = TextSyncSource.WHISPER_SCRIPT.name

    fun countByHash(sql: String, param: String? = null): Map<String, Int> {
      val map = HashMap<String, Int>()
      conn.prepareStatement(sql).use { ps ->
        if (param != null) ps.setString(1, param)
        ps.executeQuery().use { rs ->
          while (rs.next()) {
            val hash = normalizeBackupInfoHash(rs.getString(1)) ?: continue
            map[hash] = (map[hash] ?: 0) + rs.getInt(2)
          }
        }
      }
      return map
    }

    fun singleInt(sql: String, param: String? = null): Int =
      conn.prepareStatement(sql).use { ps ->
        if (param != null) ps.setString(1, param)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
      }

    val pbByHash = countByHash("SELECT info_hash, COUNT(*) FROM playback_state GROUP BY info_hash")
    val histByHash = countByHash("SELECT info_hash, COUNT(*) FROM playback_history GROUP BY info_hash")
    val bmByHash = countByHash("SELECT info_hash, COUNT(*) FROM bookmarks GROUP BY info_hash")
    val nonScriptRaByHash = countByHash(
      "SELECT info_hash, COUNT(*) FROM readalong_books WHERE source != ? GROUP BY info_hash",
      scriptSource,
    )
    val scriptRaHashes = HashSet<String>()
    conn.prepareStatement("SELECT DISTINCT info_hash FROM readalong_books WHERE source = ?").use { ps ->
      ps.setString(1, scriptSource)
      ps.executeQuery().use { rs ->
        while (rs.next()) {
          normalizeBackupInfoHash(rs.getString(1))?.let(scriptRaHashes::add)
        }
      }
    }
    val timingsByHash = countByHash("SELECT info_hash, COUNT(*) FROM readalong_timings GROUP BY info_hash")
    val trackCorrByHash = countByHash(
      "SELECT info_hash, COUNT(*) FROM readalong_tracks WHERE offset_ms != 0 OR chapter_hint IS NOT NULL GROUP BY info_hash"
    )

    val perBookStats = LinkedHashMap<String, BackupBookStats>()
    val books = ArrayList<BackupBookSummary>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT info_hash, name FROM torrents").use { rs ->
        while (rs.next()) {
          val hash = normalizeBackupInfoHash(rs.getString(1)) ?: continue
          val rawName = rs.getString(2).orEmpty()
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
      scriptSource,
    )
    counts[BackupSection.READ_ALONG_SYNC] = singleInt("SELECT COUNT(*) FROM readalong_timings") +
      singleInt("SELECT COUNT(*) FROM readalong_tracks WHERE offset_ms != 0 OR chapter_hint IS NOT NULL")
    counts[BackupSection.PREFERENCES] = 1
    BackupExportPreview(books = books, counts = counts, perBookStats = perBookStats)
  }

  private fun readSnapshot(): BackupSnapshot = database.withDb { conn ->
    val torrents = ArrayList<BackupTorrentRecord>()
    val knownHashes = HashSet<String>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT info_hash, name, added_at, magnet_uri, torrent_bytes, cover_url FROM torrents ORDER BY added_at DESC").use { rs ->
        while (rs.next()) {
          val hash = normalizeBackupInfoHash(rs.getString(1)) ?: continue
          knownHashes += hash
          torrents += BackupTorrentRecord(
            infoHash = hash,
            name = rs.getString(2) ?: hash,
            addedAt = rs.getLong(3),
            magnetUri = rs.getString(4),
            coverUrl = rs.getString(6),
            torrentBytes = rs.getBytes(5),
          )
        }
      }
    }

    val directTracks = ArrayList<BackupDirectTrackRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT book_id, track_index, title, audio_url, size_bytes FROM direct_audio_tracks ORDER BY book_id, track_index").use { rs ->
        while (rs.next()) {
          val bookId = normalizeBackupInfoHash(rs.getString(1)) ?: continue
          directTracks += BackupDirectTrackRecord(
            bookId = bookId,
            trackIndex = rs.getInt(2),
            title = rs.getString(3) ?: "",
            audioUrl = rs.getString(4) ?: "",
            sizeBytes = rs.getLong(5),
          )
        }
      }
    }

    val playbackStates = ArrayList<BackupPlaybackStateRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT info_hash, file_index, position_ms, duration_ms, updated_at, completed FROM playback_state").use { rs ->
        while (rs.next()) {
          val hash = normalizeBackupInfoHash(rs.getString(1)) ?: continue
          playbackStates += BackupPlaybackStateRecord(
            infoHash = hash,
            fileIndex = rs.getInt(2),
            positionMs = rs.getLong(3),
            durationMs = rs.getLong(4),
            updatedAt = rs.getLong(5),
            completed = rs.getInt(6) != 0,
          )
        }
      }
    }

    val history = ArrayList<BackupHistoryRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT info_hash, file_index, file_name, position_ms, duration_ms, played_at FROM playback_history ORDER BY played_at DESC").use { rs ->
        while (rs.next()) {
          val hash = normalizeBackupInfoHash(rs.getString(1)) ?: continue
          history += BackupHistoryRecord(
            infoHash = hash,
            fileIndex = rs.getInt(2),
            fileName = rs.getString(3) ?: "",
            positionMs = rs.getLong(4),
            durationMs = rs.getLong(5),
            playedAt = rs.getLong(6),
          )
        }
      }
    }

    val bookmarks = ArrayList<BackupBookmarkRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT info_hash, file_index, chapter_title, position_ms, note, created_at FROM bookmarks ORDER BY created_at ASC").use { rs ->
        while (rs.next()) {
          val hash = normalizeBackupInfoHash(rs.getString(1)) ?: continue
          bookmarks += BackupBookmarkRecord(
            infoHash = hash,
            fileIndex = rs.getInt(2),
            chapterTitle = rs.getString(3) ?: "",
            positionMs = rs.getLong(4),
            note = rs.getString(5),
            createdAt = rs.getLong(6),
          )
        }
      }
    }

    val wishlist = ArrayList<BackupWishlistRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT info_hash, title, author, cover_url, magnet_uri, added_at FROM wishlist_books ORDER BY added_at DESC").use { rs ->
        while (rs.next()) {
          val id = rs.getString(1) ?: continue
          val magnet = rs.getString(5) ?: continue
          wishlist += BackupWishlistRecord(
            infoHash = id,
            title = rs.getString(2) ?: "",
            author = rs.getString(3) ?: "",
            coverUrl = rs.getString(4),
            magnetUri = magnet,
            addedAt = rs.getLong(6),
          )
        }
      }
    }

    val searches = ArrayList<BackupSearchRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT query, searched_at FROM recent_searches ORDER BY searched_at DESC").use { rs ->
        while (rs.next()) {
          val q = rs.getString(1)?.takeIf { it.isNotBlank() } ?: continue
          searches += BackupSearchRecord(q, rs.getLong(2))
        }
      }
    }

    val raBooks = ArrayList<BackupReadAlongBookRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT id, info_hash, title, author, isbn, file_name, source FROM readalong_books").use { rs ->
        while (rs.next()) {
          val id = rs.getString(1) ?: continue
          val hash = normalizeBackupInfoHash(rs.getString(2)) ?: continue
          raBooks += BackupReadAlongBookRecord(
            id = id,
            infoHash = hash,
            title = rs.getString(3) ?: "",
            author = rs.getString(4),
            isbn = rs.getString(5),
            fileName = rs.getString(6) ?: "book.epub",
            source = rs.getString(7) ?: "NARRATION",
          )
        }
      }
    }

    val raChapters = ArrayList<BackupReadAlongChapterRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT book_id, chapter_index, chapter_id, href, title, content, word_count FROM readalong_chapters ORDER BY book_id, chapter_index").use { rs ->
        while (rs.next()) {
          raChapters += BackupReadAlongChapterRecord(
            bookId = rs.getString(1) ?: continue,
            chapterIndex = rs.getInt(2),
            chapterId = rs.getString(3) ?: "",
            href = rs.getString(4) ?: "",
            title = rs.getString(5) ?: "",
            content = rs.getString(6) ?: "",
            wordCount = rs.getInt(7),
          )
        }
      }
    }

    val raImages = ArrayList<BackupReadAlongImageRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT book_id, chapter_index, image_order, image_id, char_offset, alt_text, file_path, width, height FROM readalong_images ORDER BY book_id, chapter_index, image_order").use { rs ->
        while (rs.next()) {
          val localPath = rs.getString(7) ?: ""
          raImages += BackupReadAlongImageRecord(
            bookId = rs.getString(1) ?: continue,
            chapterIndex = rs.getInt(2),
            imageOrder = rs.getInt(3),
            imageId = rs.getString(4) ?: "",
            charOffset = rs.getInt(5),
            altText = rs.getString(6) ?: "",
            archivePath = "",
            width = rs.getInt(8),
            height = rs.getInt(9),
            localFilePath = localPath.takeIf { it.isNotBlank() },
          )
        }
      }
    }

    val raTracks = ArrayList<BackupReadAlongTrackRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT info_hash, file_index, book_id, offset_ms, chapter_hint FROM readalong_tracks").use { rs ->
        while (rs.next()) {
          val hash = normalizeBackupInfoHash(rs.getString(1)) ?: continue
          val rawHint = rs.getInt(5)
          val hint = if (rs.wasNull()) null else rawHint
          raTracks += BackupReadAlongTrackRecord(
            infoHash = hash,
            fileIndex = rs.getInt(2),
            bookId = rs.getString(3) ?: continue,
            offsetMs = rs.getLong(4),
            chapterHint = hint,
          )
        }
      }
    }

    val raTimings = ArrayList<BackupReadAlongTimingRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT info_hash, file_index, book_id, sentence_id, start_ms, end_ms, text FROM readalong_timings").use { rs ->
        while (rs.next()) {
          val hash = normalizeBackupInfoHash(rs.getString(1)) ?: continue
          raTimings += BackupReadAlongTimingRecord(
            infoHash = hash,
            fileIndex = rs.getInt(2),
            bookId = rs.getString(3) ?: continue,
            sentenceId = rs.getLong(4),
            startMs = rs.getLong(5),
            endMs = rs.getLong(6),
            text = rs.getString(7) ?: "",
          )
        }
      }
    }

    val raWindows = ArrayList<BackupReadAlongWindowRecord>()
    conn.createStatement().use { st ->
      st.executeQuery("SELECT info_hash, file_index, book_id, start_ms, end_ms FROM readalong_windows").use { rs ->
        while (rs.next()) {
          val hash = normalizeBackupInfoHash(rs.getString(1)) ?: continue
          raWindows += BackupReadAlongWindowRecord(
            infoHash = hash,
            fileIndex = rs.getInt(2),
            bookId = rs.getString(3) ?: continue,
            startMs = rs.getLong(4),
            endMs = rs.getLong(5),
          )
        }
      }
    }

    val discoverySource = HomeDiscoveryFeed.fromPersisted(homePrefs.getString("source", null)).name
    val prefs = readerPreferences.toBackupRecord(discoverySource)
    val meta = catalogMetadata.exportAll(knownHashes)

    BackupSnapshot(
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

  private fun applyMergeTransaction(plan: BackupMergePlan): List<String> = database.inTransaction { conn ->
    val orphanedBookIds = ArrayList<String>()

    if (plan.torrentsToUpsert.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR REPLACE INTO torrents(info_hash, name, added_at, magnet_uri, torrent_bytes, cover_url) VALUES (?, ?, ?, ?, ?, ?)"
      ).use { ps ->
        plan.torrentsToUpsert.forEach { t ->
          ps.setString(1, t.infoHash)
          ps.setString(2, t.name)
          ps.setLong(3, t.addedAt)
          if (t.magnetUri != null) ps.setString(4, t.magnetUri) else ps.setNull(4, Types.VARCHAR)
          if (t.torrentBytes != null) ps.setBytes(5, t.torrentBytes) else ps.setNull(5, Types.BLOB)
          if (t.coverUrl != null) ps.setString(6, t.coverUrl) else ps.setNull(6, Types.VARCHAR)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    if (plan.directTracksToInsert.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR IGNORE INTO direct_audio_tracks(book_id, track_index, title, audio_url, size_bytes, downloaded_bytes, wanted) VALUES (?, ?, ?, ?, ?, 0, 0)"
      ).use { ps ->
        plan.directTracksToInsert.forEach { d ->
          ps.setString(1, d.bookId)
          ps.setInt(2, d.trackIndex)
          ps.setString(3, d.title)
          ps.setString(4, d.audioUrl)
          ps.setLong(5, d.sizeBytes)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    if (plan.playbackStatesToUpsert.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR REPLACE INTO playback_state(info_hash, file_index, position_ms, duration_ms, updated_at, completed) VALUES (?, ?, ?, ?, ?, ?)"
      ).use { ps ->
        plan.playbackStatesToUpsert.forEach { s ->
          ps.setString(1, s.infoHash)
          ps.setInt(2, s.fileIndex)
          ps.setLong(3, s.positionMs)
          ps.setLong(4, s.durationMs)
          ps.setLong(5, s.updatedAt)
          ps.setInt(6, if (s.completed) 1 else 0)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    // Upsert playback_history per (info_hash, file_index) — never create duplicate chapter rows.
    if (plan.historyToInsert.isNotEmpty()) {
      conn.prepareStatement(
        "UPDATE playback_history SET file_name = ?, position_ms = ?, duration_ms = ?, played_at = ? WHERE info_hash = ? AND file_index = ?"
      ).use { updatePs ->
        conn.prepareStatement(
          "INSERT INTO playback_history(info_hash, file_index, file_name, position_ms, duration_ms, played_at) VALUES (?, ?, ?, ?, ?, ?)"
        ).use { insertPs ->
          plan.historyToInsert.forEach { h ->
            updatePs.setString(1, h.fileName)
            updatePs.setLong(2, h.positionMs)
            updatePs.setLong(3, h.durationMs)
            updatePs.setLong(4, h.playedAt)
            updatePs.setString(5, h.infoHash)
            updatePs.setInt(6, h.fileIndex)
            val changed = updatePs.executeUpdate()
            if (changed == 0) {
              insertPs.setString(1, h.infoHash)
              insertPs.setInt(2, h.fileIndex)
              insertPs.setString(3, h.fileName)
              insertPs.setLong(4, h.positionMs)
              insertPs.setLong(5, h.durationMs)
              insertPs.setLong(6, h.playedAt)
              insertPs.executeUpdate()
            }
          }
        }
      }
    }

    if (plan.bookmarksToInsert.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT INTO bookmarks(info_hash, file_index, chapter_title, position_ms, note, created_at) VALUES (?, ?, ?, ?, ?, ?)"
      ).use { ps ->
        plan.bookmarksToInsert.forEach { b ->
          ps.setString(1, b.infoHash)
          ps.setInt(2, b.fileIndex)
          ps.setString(3, b.chapterTitle)
          ps.setLong(4, b.positionMs)
          if (b.note != null) ps.setString(5, b.note) else ps.setNull(5, Types.VARCHAR)
          ps.setLong(6, b.createdAt)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    if (plan.wishlistToInsert.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR IGNORE INTO wishlist_books(info_hash, title, author, cover_url, magnet_uri, added_at) VALUES (?, ?, ?, ?, ?, ?)"
      ).use { ps ->
        plan.wishlistToInsert.forEach { w ->
          ps.setString(1, w.infoHash)
          ps.setString(2, w.title)
          ps.setString(3, w.author)
          if (w.coverUrl != null) ps.setString(4, w.coverUrl) else ps.setNull(4, Types.VARCHAR)
          ps.setString(5, w.magnetUri)
          ps.setLong(6, w.addedAt)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    if (plan.searchesToUpsert.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR REPLACE INTO recent_searches(query, searched_at) VALUES (?, ?)"
      ).use { ps ->
        plan.searchesToUpsert.forEach { s ->
          ps.setString(1, s.query)
          ps.setLong(2, s.searchedAt)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    if (plan.readAlongBooksToUpsert.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR REPLACE INTO readalong_books(id, info_hash, title, author, isbn, file_name, source) VALUES (?, ?, ?, ?, ?, ?, ?)"
      ).use { ps ->
        plan.readAlongBooksToUpsert.forEach { b ->
          ps.setString(1, b.id)
          ps.setString(2, b.infoHash)
          ps.setString(3, b.title)
          if (b.author != null) ps.setString(4, b.author) else ps.setNull(4, Types.VARCHAR)
          if (b.isbn != null) ps.setString(5, b.isbn) else ps.setNull(5, Types.VARCHAR)
          ps.setString(6, b.fileName)
          ps.setString(7, b.source)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    plan.readAlongBookIdsWithReplacedContent.forEach { bookId ->
      conn.prepareStatement("DELETE FROM readalong_chapters WHERE book_id = ?").use { it.setString(1, bookId); it.executeUpdate() }
      conn.prepareStatement("DELETE FROM readalong_images WHERE book_id = ?").use { it.setString(1, bookId); it.executeUpdate() }
    }

    if (plan.readAlongChaptersToReplace.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR REPLACE INTO readalong_chapters(book_id, chapter_index, chapter_id, href, title, content, word_count) VALUES (?, ?, ?, ?, ?, ?, ?)"
      ).use { ps ->
        plan.readAlongChaptersToReplace.forEach { c ->
          ps.setString(1, c.bookId)
          ps.setInt(2, c.chapterIndex)
          ps.setString(3, c.chapterId)
          ps.setString(4, c.href)
          ps.setString(5, c.title)
          ps.setString(6, c.content)
          ps.setInt(7, c.wordCount)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    if (plan.readAlongImagesToReplace.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR REPLACE INTO readalong_images(book_id, chapter_index, image_order, image_id, char_offset, alt_text, file_path, width, height) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
      ).use { ps ->
        plan.readAlongImagesToReplace.forEach { img ->
          val destPath = img.localFilePath ?: return@forEach
          ps.setString(1, img.bookId)
          ps.setInt(2, img.chapterIndex)
          ps.setInt(3, img.imageOrder)
          ps.setString(4, img.imageId)
          ps.setInt(5, img.charOffset)
          ps.setString(6, img.altText)
          ps.setString(7, destPath)
          ps.setInt(8, img.width)
          ps.setInt(9, img.height)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    plan.trackKeysToClearSyncBeforeInsert.forEach { (hash, fileIndex) ->
      listOf("readalong_timings", "readalong_windows", "page_text_cache").forEach { table ->
        conn.prepareStatement("DELETE FROM $table WHERE info_hash = ? AND file_index = ?").use { ps ->
          ps.setString(1, hash)
          ps.setInt(2, fileIndex)
          ps.executeUpdate()
        }
      }
    }

    if (plan.readAlongTracksToUpsert.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR REPLACE INTO readalong_tracks(info_hash, file_index, book_id, offset_ms, chapter_hint) VALUES (?, ?, ?, ?, ?)"
      ).use { ps ->
        plan.readAlongTracksToUpsert.forEach { t ->
          ps.setString(1, t.infoHash)
          ps.setInt(2, t.fileIndex)
          ps.setString(3, t.bookId)
          ps.setLong(4, t.offsetMs)
          if (t.chapterHint != null) ps.setInt(5, t.chapterHint) else ps.setNull(5, Types.INTEGER)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    if (plan.readAlongTimingsToInsert.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR IGNORE INTO readalong_timings(info_hash, file_index, book_id, sentence_id, start_ms, end_ms, text) VALUES (?, ?, ?, ?, ?, ?, ?)"
      ).use { ps ->
        plan.readAlongTimingsToInsert.forEach { t ->
          ps.setString(1, t.infoHash)
          ps.setInt(2, t.fileIndex)
          ps.setString(3, t.bookId)
          ps.setLong(4, t.sentenceId)
          ps.setLong(5, t.startMs)
          ps.setLong(6, t.endMs)
          ps.setString(7, t.text)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    if (plan.readAlongWindowsToInsert.isNotEmpty()) {
      conn.prepareStatement(
        "INSERT OR IGNORE INTO readalong_windows(info_hash, file_index, book_id, start_ms, end_ms) VALUES (?, ?, ?, ?, ?)"
      ).use { ps ->
        plan.readAlongWindowsToInsert.forEach { w ->
          ps.setString(1, w.infoHash)
          ps.setInt(2, w.fileIndex)
          ps.setString(3, w.bookId)
          ps.setLong(4, w.startMs)
          ps.setLong(5, w.endMs)
          ps.addBatch()
        }
        ps.executeBatch()
      }
    }

    if (plan.pruneOrphanedReadAlong) {
      conn.createStatement().use { st ->
        st.executeQuery("SELECT id FROM readalong_books WHERE id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)").use { rs ->
          while (rs.next()) {
            rs.getString(1)?.let(orphanedBookIds::add)
          }
        }
        st.executeUpdate("DELETE FROM readalong_images WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
        st.executeUpdate("DELETE FROM readalong_chapters WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
        st.executeUpdate("DELETE FROM readalong_books WHERE id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
      }
    }

    orphanedBookIds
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
