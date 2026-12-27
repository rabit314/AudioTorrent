package com.example.audiotorrent.data.lyrics

import com.example.audiotorrent.data.TorrentDatabase
import java.io.File
import java.sql.Connection

/** Persistent read-along source, images, and immutable base timestamps backed by SQLite JDBC. */
class ReadAlongStore(private val database: TorrentDatabase) {
  fun attach(track: ReadAlongTrack, stored: StoredReadAlongBook, fileIndices: Set<Int>) {
    require(fileIndices.isNotEmpty()) { "Select at least one audio track." }
    database.inTransaction { conn ->
      conn.prepareStatement(
        "INSERT OR REPLACE INTO readalong_books(id, info_hash, title, author, isbn, file_name, source) VALUES (?, ?, ?, ?, ?, ?, ?)"
      ).use { ps ->
        ps.setString(1, stored.id); ps.setString(2, track.infoHash); ps.setString(3, stored.book.title)
        ps.setString(4, stored.book.author); ps.setString(5, stored.book.isbn)
        ps.setString(6, stored.fileName); ps.setString(7, stored.source.name)
        ps.executeUpdate()
      }
      conn.prepareStatement("DELETE FROM readalong_chapters WHERE book_id = ?").use { it.setString(1, stored.id); it.executeUpdate() }
      conn.prepareStatement("DELETE FROM readalong_images WHERE book_id = ?").use { it.setString(1, stored.id); it.executeUpdate() }

      val savedAssetPaths = persistImageAssets(stored.id, stored.book.imageAssets)
      conn.prepareStatement(
        "INSERT INTO readalong_chapters(book_id, chapter_index, chapter_id, href, title, content, word_count) VALUES (?, ?, ?, ?, ?, ?, ?)"
      ).use { chPs ->
        conn.prepareStatement(
          "INSERT INTO readalong_images(book_id, chapter_index, image_order, image_id, char_offset, alt_text, file_path, width, height) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
        ).use { imgPs ->
          stored.book.chapters.forEach { chapter ->
            chPs.setString(1, stored.id); chPs.setInt(2, chapter.index); chPs.setString(3, chapter.id)
            chPs.setString(4, chapter.href); chPs.setString(5, chapter.title); chPs.setString(6, chapter.text); chPs.setInt(7, chapter.wordCount)
            chPs.addBatch()
            chapter.images.forEachIndexed { order, img ->
              val resolvedPath = savedAssetPaths[img.imageId] ?: img.filePath
              if (resolvedPath.isNotBlank()) {
                val asset = stored.book.imageAssets[img.imageId]
                imgPs.setString(1, stored.id); imgPs.setInt(2, chapter.index); imgPs.setInt(3, order)
                imgPs.setString(4, img.imageId); imgPs.setInt(5, img.charOffset); imgPs.setString(6, img.altText)
                imgPs.setString(7, resolvedPath)
                imgPs.setInt(8, if (img.width > 0) img.width else (asset?.width ?: 0))
                imgPs.setInt(9, if (img.height > 0) img.height else (asset?.height ?: 0))
                imgPs.addBatch()
              }
            }
          }
          chPs.executeBatch()
          imgPs.executeBatch()
        }
      }

      fileIndices.forEach { index ->
        conn.prepareStatement(
          "INSERT OR REPLACE INTO readalong_tracks(info_hash, file_index, book_id, offset_ms) VALUES (?, ?, ?, 0)"
        ).use { ps -> ps.setString(1, track.infoHash); ps.setInt(2, index); ps.setString(3, stored.id); ps.executeUpdate() }
        listOf("readalong_timings", "readalong_windows", "page_text_cache").forEach { table ->
          conn.prepareStatement("DELETE FROM $table WHERE info_hash = ? AND file_index = ?").use { ps ->
            ps.setString(1, track.infoHash); ps.setInt(2, index); ps.executeUpdate()
          }
        }
      }

      val orphaned = queryOrphanedBookIds(conn)
      conn.createStatement().use { st ->
        st.execute("DELETE FROM readalong_images WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
        st.execute("DELETE FROM readalong_chapters WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
        st.execute("DELETE FROM readalong_books WHERE id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
      }
      orphaned.forEach { deleteBookImageDir(database.readAlongImagesDir, it) }
    }
  }

  fun book(track: ReadAlongTrack): StoredReadAlongBook? = database.withDb { conn ->
    val row = conn.prepareStatement(
      "SELECT b.id, b.title, b.author, b.isbn, b.file_name, b.source FROM readalong_books b " +
        "JOIN readalong_tracks t ON t.book_id = b.id WHERE t.info_hash = ? AND t.file_index = ?"
    ).use { ps ->
      ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex)
      ps.executeQuery().use { rs ->
        if (!rs.next()) return@withDb null
        arrayOf(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6))
      }
    }
    loadBookByRow(conn, row)
  }

  private fun loadBookByRow(conn: Connection, row: Array<String?>): StoredReadAlongBook {
    val bookId = row[0]!!
    val imagesByChapter = loadBookImages(conn, bookId)
    val chapters = conn.prepareStatement(
      "SELECT chapter_index, chapter_id, href, title, content, word_count FROM readalong_chapters WHERE book_id = ? ORDER BY chapter_index ASC"
    ).use { ps ->
      ps.setString(1, bookId)
      ps.executeQuery().use { rs ->
        buildList {
          while (rs.next()) {
            val chIdx = rs.getInt(1)
            add(
              EpubChapter(
                index = chIdx, id = rs.getString(2), href = rs.getString(3), title = rs.getString(4),
                text = rs.getString(5), wordCount = rs.getInt(6), images = imagesByChapter[chIdx].orEmpty(),
              )
            )
          }
        }
      }
    }
    return StoredReadAlongBook(
      id = bookId,
      book = EpubBook(row[1] ?: "", row[2] ?: "Unknown Author", chapters, row[3]),
      fileName = row[4] ?: "book.epub",
      source = runCatching { TextSyncSource.valueOf(row[5] ?: "NARRATION") }.getOrDefault(TextSyncSource.NARRATION),
    )
  }

  fun associatedTracks(bookId: String): Set<Int> = database.query(
    "SELECT file_index FROM readalong_tracks WHERE book_id = ?",
    listOf(bookId),
  ) { rs -> buildSet { while (rs.next()) add(rs.getInt(1)) } }

  fun findUniqueNarrationBookForTracks(infoHash: String, siblingFileIndices: Set<Int>): StoredReadAlongBook? {
    if (siblingFileIndices.isEmpty()) return null
    return database.withDb { conn ->
      val placeholders = siblingFileIndices.joinToString(",") { "?" }
      val sql = "SELECT DISTINCT b.id, b.title, b.author, b.isbn, b.file_name, b.source " +
        "FROM readalong_books b JOIN readalong_tracks t ON t.book_id = b.id " +
        "WHERE t.info_hash = ? AND b.source != ? AND t.file_index IN ($placeholders)"
      val rows = conn.prepareStatement(sql).use { ps ->
        ps.setString(1, infoHash)
        ps.setString(2, TextSyncSource.WHISPER_SCRIPT.name)
        siblingFileIndices.forEachIndexed { i, idx -> ps.setInt(3 + i, idx) }
        ps.executeQuery().use { rs ->
          buildList {
            while (rs.next()) {
              add(arrayOf(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6)))
            }
          }
        }
      }
      if (rows.size != 1) null else loadBookByRow(conn, rows.single())
    }
  }

  fun linkTrackToBook(track: ReadAlongTrack, bookId: String) {
    database.update(
      "INSERT OR IGNORE INTO readalong_tracks(info_hash, file_index, book_id, offset_ms) VALUES (?, ?, ?, 0)",
      listOf(track.infoHash, track.fileIndex, bookId),
    )
  }

  fun offset(track: ReadAlongTrack): Long = database.query(
    "SELECT offset_ms FROM readalong_tracks WHERE info_hash = ? AND file_index = ?",
    listOf(track.infoHash, track.fileIndex),
  ) { rs -> if (rs.next()) rs.getLong(1) else 0L }

  fun setOffset(track: ReadAlongTrack, value: Long, bookId: String? = null) {
    if (bookId == null) {
      database.update("UPDATE readalong_tracks SET offset_ms = ? WHERE info_hash = ? AND file_index = ?", listOf(value, track.infoHash, track.fileIndex))
    } else {
      database.update("UPDATE readalong_tracks SET offset_ms = ? WHERE info_hash = ? AND file_index = ? AND book_id = ?", listOf(value, track.infoHash, track.fileIndex, bookId))
    }
  }

  fun chapterHint(track: ReadAlongTrack): Int? = database.query(
    "SELECT chapter_hint FROM readalong_tracks WHERE info_hash = ? AND file_index = ?",
    listOf(track.infoHash, track.fileIndex),
  ) { rs -> if (rs.next() && rs.getObject(1) != null) rs.getInt(1) else null }

  fun setCorrection(track: ReadAlongTrack, bookId: String, offsetMs: Long, chapterHint: Int?) {
    database.update(
      "UPDATE readalong_tracks SET offset_ms = ?, chapter_hint = ? WHERE info_hash = ? AND file_index = ? AND book_id = ?",
      listOf(offsetMs, chapterHint, track.infoHash, track.fileIndex, bookId),
    )
  }

  fun setChapterHint(track: ReadAlongTrack, chapter: Int) {
    database.update("UPDATE readalong_tracks SET chapter_hint = ? WHERE info_hash = ? AND file_index = ?", listOf(chapter, track.infoHash, track.fileIndex))
  }

  fun timings(track: ReadAlongTrack, bookId: String): List<TimedLine> = database.query(
    "SELECT sentence_id, start_ms, end_ms, text FROM readalong_timings WHERE info_hash = ? AND file_index = ? AND book_id = ? ORDER BY start_ms",
    listOf(track.infoHash, track.fileIndex, bookId),
  ) { rs -> buildList { while (rs.next()) add(TimedLine(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4) ?: "")) } }

  fun saveWindow(
    track: ReadAlongTrack,
    bookId: String,
    startMs: Long,
    endMs: Long,
    lines: List<TimedLine>,
    complete: Boolean = true,
    persistText: Boolean = false,
  ) {
    database.inTransaction { conn ->
      val current = conn.prepareStatement("SELECT book_id FROM readalong_tracks WHERE info_hash = ? AND file_index = ?").use { ps ->
        ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
      }
      if (current != bookId) return@inTransaction
      conn.prepareStatement(
        "INSERT OR REPLACE INTO readalong_timings(info_hash, file_index, book_id, sentence_id, start_ms, end_ms, text) VALUES (?, ?, ?, ?, ?, ?, ?)"
      ).use { ps ->
        lines.filter { it.isTimed }.forEach { line ->
          ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId)
          ps.setLong(4, line.id); ps.setLong(5, line.startTimeMs); ps.setLong(6, line.endTimeMs)
          ps.setString(7, if (persistText) line.text else "")
          ps.addBatch()
        }
        ps.executeBatch()
      }
      if (complete) {
        conn.prepareStatement(
          "INSERT OR REPLACE INTO readalong_windows(info_hash, file_index, book_id, start_ms, end_ms) VALUES (?, ?, ?, ?, ?)"
        ).use { ps ->
          ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId)
          ps.setLong(4, startMs); ps.setLong(5, endMs)
          ps.executeUpdate()
        }
      }
    }
  }

  fun windowReady(track: ReadAlongTrack, bookId: String, startMs: Long): Boolean = database.query(
    "SELECT 1 FROM readalong_windows WHERE info_hash = ? AND file_index = ? AND book_id = ? AND start_ms <= ? AND end_ms > ? LIMIT 1",
    listOf(track.infoHash, track.fileIndex, bookId, startMs, startMs),
  ) { it.next() }

  fun windows(track: ReadAlongTrack, bookId: String): List<LongRange> = database.query(
    "SELECT start_ms, end_ms FROM readalong_windows WHERE info_hash = ? AND file_index = ? AND book_id = ? ORDER BY start_ms ASC",
    listOf(track.infoHash, track.fileIndex, bookId),
  ) { rs -> buildList { while (rs.next()) add(rs.getLong(1)..rs.getLong(2)) } }

  fun retryWindow(track: ReadAlongTrack, bookId: String, startMs: Long, endMs: Long = startMs + 20_000L, clearTimingsInWindow: Boolean = false) {
    retryWindowsRange(track, bookId, startMs, endMs, clearTimingsInRange = clearTimingsInWindow)
  }

  fun retryWindowsRange(
    track: ReadAlongTrack,
    bookId: String,
    startMs: Long,
    endMs: Long,
    clearTimingsInRange: Boolean = false,
  ) {
    if (endMs <= startMs) return
    database.inTransaction { conn ->
      conn.prepareStatement(
        "DELETE FROM readalong_windows WHERE info_hash = ? AND file_index = ? AND book_id = ? AND start_ms < ? AND end_ms > ?"
      ).use { ps ->
        ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId)
        ps.setLong(4, endMs); ps.setLong(5, startMs); ps.executeUpdate()
      }
      if (clearTimingsInRange) {
        val overlapFloor = (startMs - 500L).coerceAtLeast(0L)
        conn.prepareStatement(
          "DELETE FROM readalong_timings WHERE info_hash = ? AND file_index = ? AND book_id = ? AND " +
            "((start_ms >= ? AND start_ms < ?) OR (start_ms >= ? AND ((start_ms + end_ms) / 2) >= ? AND ((start_ms + end_ms) / 2) < ?))"
        ).use { ps ->
          ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId)
          ps.setLong(4, startMs); ps.setLong(5, endMs)
          ps.setLong(6, overlapFloor); ps.setLong(7, startMs); ps.setLong(8, endMs)
          ps.executeUpdate()
        }
      }
    }
  }

  fun replaceWindowTimings(
    track: ReadAlongTrack,
    bookId: String,
    startMs: Long,
    endMs: Long,
    lines: List<TimedLine>,
    complete: Boolean = true,
    persistText: Boolean = false,
  ) {
    database.inTransaction { conn ->
      val current = conn.prepareStatement("SELECT book_id FROM readalong_tracks WHERE info_hash = ? AND file_index = ?").use { ps ->
        ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
      }
      if (current != bookId) return@inTransaction
      if (lines.any { it.isTimed }) {
        val overlapFloor = (startMs - 500L).coerceAtLeast(0L)
        conn.prepareStatement(
          "DELETE FROM readalong_timings WHERE info_hash = ? AND file_index = ? AND book_id = ? AND " +
            "((start_ms >= ? AND start_ms < ?) OR (start_ms >= ? AND ((start_ms + end_ms) / 2) >= ? AND ((start_ms + end_ms) / 2) < ?))"
        ).use { ps ->
          ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId)
          ps.setLong(4, startMs); ps.setLong(5, endMs)
          ps.setLong(6, overlapFloor); ps.setLong(7, startMs); ps.setLong(8, endMs)
          ps.executeUpdate()
        }
        conn.prepareStatement(
          "INSERT OR REPLACE INTO readalong_timings(info_hash, file_index, book_id, sentence_id, start_ms, end_ms, text) VALUES (?, ?, ?, ?, ?, ?, ?)"
        ).use { ps ->
          lines.filter { it.isTimed }.forEach { line ->
            ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId)
            ps.setLong(4, line.id); ps.setLong(5, line.startTimeMs); ps.setLong(6, line.endTimeMs)
            ps.setString(7, if (persistText) line.text else "")
            ps.addBatch()
          }
          ps.executeBatch()
        }
      }
      if (complete) {
        conn.prepareStatement(
          "INSERT OR REPLACE INTO readalong_windows(info_hash, file_index, book_id, start_ms, end_ms) VALUES (?, ?, ?, ?, ?)"
        ).use { ps ->
          ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId)
          ps.setLong(4, startMs); ps.setLong(5, endMs)
          ps.executeUpdate()
        }
      }
    }
  }

  fun clearScriptBook(track: ReadAlongTrack, bookId: String) {
    database.inTransaction { conn ->
      listOf("readalong_timings", "readalong_windows", "readalong_tracks").forEach { table ->
        conn.prepareStatement("DELETE FROM $table WHERE info_hash = ? AND file_index = ? AND book_id = ?").use { ps ->
          ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId); ps.executeUpdate()
        }
      }
      val orphaned = queryOrphanedBookIds(conn)
      conn.createStatement().use { st ->
        st.execute("DELETE FROM readalong_images WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
        st.execute("DELETE FROM readalong_chapters WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
        st.execute("DELETE FROM readalong_books WHERE id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
      }
      orphaned.forEach { deleteBookImageDir(database.readAlongImagesDir, it) }
    }
  }

  fun scriptChaptersForTorrent(infoHash: String): List<Pair<Int, List<TimedLine>>> = database.withDb { conn ->
    val grouped = LinkedHashMap<Int, ArrayList<TimedLine>>()
    conn.prepareStatement(
      "SELECT t.file_index, tm.sentence_id, tm.start_ms, tm.end_ms, tm.text " +
        "FROM readalong_timings tm JOIN readalong_books b ON b.id = tm.book_id " +
        "JOIN readalong_tracks t ON t.info_hash = tm.info_hash AND t.file_index = tm.file_index AND t.book_id = tm.book_id " +
        "WHERE tm.info_hash = ? AND b.source = ? ORDER BY t.file_index ASC, tm.start_ms ASC"
    ).use { ps ->
      ps.setString(1, infoHash); ps.setString(2, TextSyncSource.WHISPER_SCRIPT.name)
      ps.executeQuery().use { rs ->
        while (rs.next()) {
          val line = TimedLine(rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getString(5) ?: "")
          if (line.text.isNotBlank()) grouped.getOrPut(rs.getInt(1)) { ArrayList() }.add(line)
        }
      }
    }
    grouped.entries.map { it.key to it.value }
  }

  fun resetAlignment(track: ReadAlongTrack, bookId: String) {
    database.inTransaction { conn ->
      listOf("readalong_timings", "readalong_windows").forEach { table ->
        conn.prepareStatement("DELETE FROM $table WHERE info_hash = ? AND file_index = ? AND book_id = ?").use { ps ->
          ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId); ps.executeUpdate()
        }
      }
    }
  }

  /**
   * Prunes specifically corrupted narration timing rows (e.g. legacy prompt-echo bursts) and
   * invalidates only their enclosing 20s window markers so those passages re-sync cleanly without
   * disturbing valid cached timings elsewhere in the track.
   */
  fun pruneCorruptedTimings(
    track: ReadAlongTrack,
    bookId: String,
    badSentenceIds: Collection<Long>,
    windowStartsToInvalidate: Collection<Long>,
  ) {
    if (badSentenceIds.isEmpty() && windowStartsToInvalidate.isEmpty()) return
    database.inTransaction { conn ->
      val current = conn.prepareStatement("SELECT book_id FROM readalong_tracks WHERE info_hash = ? AND file_index = ?").use { ps ->
        ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex)
        ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
      }
      if (current != bookId) return@inTransaction
      if (badSentenceIds.isNotEmpty()) {
        conn.prepareStatement(
          "DELETE FROM readalong_timings WHERE info_hash = ? AND file_index = ? AND book_id = ? AND sentence_id = ?"
        ).use { ps ->
          badSentenceIds.forEach { sentenceId ->
            ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId); ps.setLong(4, sentenceId)
            ps.addBatch()
          }
          ps.executeBatch()
        }
      }
      if (windowStartsToInvalidate.isNotEmpty()) {
        conn.prepareStatement(
          "DELETE FROM readalong_windows WHERE info_hash = ? AND file_index = ? AND book_id = ? AND start_ms <= ? AND end_ms > ?"
        ).use { ps ->
          windowStartsToInvalidate.forEach { startMs ->
            ps.setString(1, track.infoHash); ps.setInt(2, track.fileIndex); ps.setString(3, bookId)
            ps.setLong(4, startMs); ps.setLong(5, startMs)
            ps.addBatch()
          }
          ps.executeBatch()
        }
      }
    }
  }

  private fun persistImageAssets(bookId: String, assets: Map<String, BookImageAsset>): Map<String, String> {
    if (assets.isEmpty()) return emptyMap()
    val dir = BookImageUtils.safeBookDir(database.readAlongImagesDir, bookId)
    runCatching {
      if (dir.exists()) dir.deleteRecursively()
      dir.mkdirs()
    }
    if (!dir.isDirectory) return emptyMap()
    val saved = LinkedHashMap<String, String>(assets.size)
    assets.values.forEachIndexed { idx, asset ->
      val ext = BookImageUtils.extensionForMime(asset.mimeType)
      val file = File(dir, "img_${idx}_${ReadAlongText.digest(asset.id.toByteArray()).take(12)}.$ext")
      runCatching {
        file.writeBytes(asset.bytes)
        saved[asset.id] = file.absolutePath
      }
    }
    return saved
  }

  private fun loadBookImages(conn: Connection, bookId: String): Map<Int, List<ChapterImagePlacement>> {
    val result = LinkedHashMap<Int, ArrayList<ChapterImagePlacement>>()
    runCatching {
      conn.prepareStatement(
        "SELECT chapter_index, image_id, char_offset, alt_text, file_path, width, height FROM readalong_images WHERE book_id = ? ORDER BY chapter_index ASC, image_order ASC"
      ).use { ps ->
        ps.setString(1, bookId)
        ps.executeQuery().use { rs ->
          while (rs.next()) {
            val chIdx = rs.getInt(1)
            result.getOrPut(chIdx) { ArrayList() }.add(
              ChapterImagePlacement(
                imageId = rs.getString(2), charOffset = rs.getInt(3), altText = rs.getString(4) ?: "",
                filePath = rs.getString(5) ?: "", width = rs.getInt(6), height = rs.getInt(7),
              )
            )
          }
        }
      }
    }
    return result
  }

  private fun queryOrphanedBookIds(conn: Connection): List<String> = runCatching {
    conn.createStatement().use { st ->
      st.executeQuery("SELECT id FROM readalong_books WHERE id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)").use { rs ->
        buildList { while (rs.next()) add(rs.getString(1)) }
      }
    }
  }.getOrDefault(emptyList())

  companion object {
    fun createImagesSchema(conn: Connection) {
      conn.createStatement().use { st ->
        st.execute(
          "CREATE TABLE IF NOT EXISTS readalong_images (" +
            "book_id TEXT NOT NULL, chapter_index INTEGER NOT NULL, image_order INTEGER NOT NULL, " +
            "image_id TEXT NOT NULL, char_offset INTEGER NOT NULL, alt_text TEXT NOT NULL DEFAULT '', " +
            "file_path TEXT NOT NULL, width INTEGER NOT NULL DEFAULT 0, height INTEGER NOT NULL DEFAULT 0, " +
            "PRIMARY KEY(book_id, chapter_index, image_order))"
        )
      }
    }

    fun createSchema(conn: Connection) {
      conn.createStatement().use { st ->
        st.execute("CREATE TABLE IF NOT EXISTS readalong_books (id TEXT PRIMARY KEY, info_hash TEXT NOT NULL, title TEXT NOT NULL, author TEXT, isbn TEXT, file_name TEXT NOT NULL, source TEXT NOT NULL)")
        st.execute("CREATE TABLE IF NOT EXISTS readalong_chapters (book_id TEXT NOT NULL, chapter_index INTEGER NOT NULL, chapter_id TEXT NOT NULL, href TEXT NOT NULL, title TEXT NOT NULL, content TEXT NOT NULL, word_count INTEGER NOT NULL, PRIMARY KEY(book_id, chapter_index))")
        st.execute("CREATE TABLE IF NOT EXISTS readalong_tracks (info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, book_id TEXT NOT NULL, offset_ms INTEGER NOT NULL DEFAULT 0, chapter_hint INTEGER, PRIMARY KEY(info_hash, file_index))")
        st.execute("CREATE TABLE IF NOT EXISTS readalong_timings (info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, book_id TEXT NOT NULL, sentence_id INTEGER NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, text TEXT NOT NULL, PRIMARY KEY(info_hash, file_index, book_id, sentence_id))")
        st.execute("CREATE TABLE IF NOT EXISTS readalong_windows (info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, book_id TEXT NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, PRIMARY KEY(info_hash, file_index, book_id, start_ms))")
        st.execute("CREATE INDEX IF NOT EXISTS idx_readalong_book_tracks ON readalong_tracks(book_id)")
      }
      createImagesSchema(conn)
    }

    fun deleteTorrent(conn: Connection, infoHash: String, imagesDir: File? = null) {
      val bookIds = runCatching {
        conn.prepareStatement("SELECT id FROM readalong_books WHERE info_hash = ?").use { ps ->
          ps.setString(1, infoHash)
          ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
        }
      }.getOrDefault(emptyList())
      runCatching {
        conn.prepareStatement("DELETE FROM readalong_images WHERE book_id IN (SELECT id FROM readalong_books WHERE info_hash = ?)").use {
          it.setString(1, infoHash); it.executeUpdate()
        }
      }
      conn.prepareStatement("DELETE FROM readalong_chapters WHERE book_id IN (SELECT id FROM readalong_books WHERE info_hash = ?)").use {
        it.setString(1, infoHash); it.executeUpdate()
      }
      listOf("readalong_tracks", "readalong_timings", "readalong_windows", "readalong_books").forEach { table ->
        conn.prepareStatement("DELETE FROM $table WHERE info_hash = ?").use { ps ->
          ps.setString(1, infoHash); ps.executeUpdate()
        }
      }
      if (imagesDir != null) bookIds.forEach { deleteBookImageDir(imagesDir, it) }
    }

    private fun deleteBookImageDir(root: File, bookId: String) {
      runCatching {
        val dir = BookImageUtils.safeBookDir(root, bookId)
        if (dir.exists()) dir.deleteRecursively()
      }
    }
  }
}
