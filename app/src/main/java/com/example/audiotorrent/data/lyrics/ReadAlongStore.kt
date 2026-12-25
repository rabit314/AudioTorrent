package com.example.audiotorrent.data.lyrics

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.example.audiotorrent.data.TorrentDatabase
import java.io.File

/** Persistent source and immutable base timestamps; user offsets are stored separately. */
class ReadAlongStore(private val database: TorrentDatabase) {
  fun attach(track: ReadAlongTrack, stored: StoredReadAlongBook, fileIndices: Set<Int>) {
    require(fileIndices.isNotEmpty()) { "Select at least one audio track." }
    val db = database.writableDatabase
    db.beginTransaction()
    try {
      db.insertWithOnConflict("readalong_books", null, ContentValues().apply {
        put("id", stored.id); put("info_hash", track.infoHash); put("title", stored.book.title)
        put("author", stored.book.author); put("isbn", stored.book.isbn); put("file_name", stored.fileName)
        put("source", stored.source.name)
      }, SQLiteDatabase.CONFLICT_REPLACE)
      db.delete("readalong_chapters", "book_id = ?", arrayOf(stored.id))
      db.delete("readalong_images", "book_id = ?", arrayOf(stored.id))
      val savedAssetPaths = persistImageAssets(stored.id, stored.book.imageAssets)
      stored.book.chapters.forEach { chapter ->
        db.insertOrThrow("readalong_chapters", null, ContentValues().apply {
          put("book_id", stored.id); put("chapter_index", chapter.index); put("chapter_id", chapter.id)
          put("href", chapter.href); put("title", chapter.title); put("content", chapter.text); put("word_count", chapter.wordCount)
        })
        chapter.images.forEachIndexed { order, img ->
          val resolvedPath = savedAssetPaths[img.imageId] ?: img.filePath
          if (resolvedPath.isNotBlank()) {
            val asset = stored.book.imageAssets[img.imageId]
            db.insertOrThrow("readalong_images", null, ContentValues().apply {
              put("book_id", stored.id)
              put("chapter_index", chapter.index)
              put("image_order", order)
              put("image_id", img.imageId)
              put("char_offset", img.charOffset)
              put("alt_text", img.altText)
              put("file_path", resolvedPath)
              put("width", if (img.width > 0) img.width else (asset?.width ?: 0))
              put("height", if (img.height > 0) img.height else (asset?.height ?: 0))
            })
          }
        }
      }
      fileIndices.forEach { index ->
        db.insertWithOnConflict("readalong_tracks", null, ContentValues().apply {
          put("info_hash", track.infoHash); put("file_index", index); put("book_id", stored.id); put("offset_ms", 0L)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        db.delete("readalong_timings", "info_hash = ? AND file_index = ?", arrayOf(track.infoHash, index.toString()))
        db.delete("readalong_windows", "info_hash = ? AND file_index = ?", arrayOf(track.infoHash, index.toString()))
        db.delete("page_text_cache", "info_hash = ? AND file_index = ?", arrayOf(track.infoHash, index.toString()))
      }
      // Prune unreferenced books/chapters/images left behind after replacing an edition.
      val orphanedBookIds = queryOrphanedBookIds(db)
      db.execSQL("DELETE FROM readalong_images WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
      db.execSQL("DELETE FROM readalong_chapters WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
      db.execSQL("DELETE FROM readalong_books WHERE id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
      db.setTransactionSuccessful()
      orphanedBookIds.forEach { deleteBookImageDir(database.readAlongImagesDir, it) }
    } finally { db.endTransaction() }
  }

  fun book(track: ReadAlongTrack): StoredReadAlongBook? {
    val db = database.readableDatabase
    val row = db.rawQuery("SELECT b.id,b.title,b.author,b.isbn,b.file_name,b.source FROM readalong_books b JOIN readalong_tracks t ON t.book_id=b.id WHERE t.info_hash=? AND t.file_index=?", arrayOf(track.infoHash, track.fileIndex.toString())).use { c ->
      if (!c.moveToFirst()) return null
      arrayOf(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5))
    }
    val imagesByChapter = loadBookImages(db, row[0])
    val chapters = db.query("readalong_chapters", null, "book_id=?", arrayOf(row[0]), null, null, "chapter_index ASC").use { c ->
      buildList { while (c.moveToNext()) {
        val chIdx = c.getInt(c.getColumnIndexOrThrow("chapter_index"))
        add(EpubChapter(
          chIdx, c.getString(c.getColumnIndexOrThrow("chapter_id")),
          c.getString(c.getColumnIndexOrThrow("href")), c.getString(c.getColumnIndexOrThrow("title")),
          c.getString(c.getColumnIndexOrThrow("content")), c.getInt(c.getColumnIndexOrThrow("word_count")),
          images = imagesByChapter[chIdx].orEmpty(),
        ))
      } }
    }
    return StoredReadAlongBook(row[0], EpubBook(row[1], row[2] ?: "Unknown Author", chapters, row[3]), row[4], TextSyncSource.valueOf(row[5]))
  }

  fun associatedTracks(bookId: String): Set<Int> = database.readableDatabase.query("readalong_tracks", arrayOf("file_index"), "book_id=?", arrayOf(bookId), null, null, null).use { c ->
    buildSet { while (c.moveToNext()) add(c.getInt(0)) }
  }

  /**
   * Finds a unique non-script companion book already attached to any of [siblingFileIndices] in
   * the same torrent, so navigating across chapters preserves the user's added book text.
   */
  fun findUniqueNarrationBookForTracks(infoHash: String, siblingFileIndices: Set<Int>): StoredReadAlongBook? {
    if (siblingFileIndices.isEmpty()) return null
    val db = database.readableDatabase
    val placeholders = siblingFileIndices.joinToString(",") { "?" }
    val args = arrayOf(infoHash, TextSyncSource.WHISPER_SCRIPT.name) + siblingFileIndices.map { it.toString() }.toTypedArray()
    val bookIds = db.rawQuery(
      "SELECT DISTINCT b.id, b.title, b.author, b.isbn, b.file_name, b.source " +
        "FROM readalong_books b " +
        "JOIN readalong_tracks t ON t.book_id = b.id " +
        "WHERE t.info_hash = ? AND b.source != ? AND t.file_index IN ($placeholders)",
      args,
    ).use { c ->
      buildList {
        while (c.moveToNext()) {
          add(arrayOf(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5)))
        }
      }
    }
    if (bookIds.size != 1) return null
    val row = bookIds.single()
    val imagesByChapter = loadBookImages(db, row[0])
    val chapters = db.query("readalong_chapters", null, "book_id=?", arrayOf(row[0]), null, null, "chapter_index ASC").use { c ->
      buildList {
        while (c.moveToNext()) {
          val chIdx = c.getInt(c.getColumnIndexOrThrow("chapter_index"))
          add(EpubChapter(
            chIdx, c.getString(c.getColumnIndexOrThrow("chapter_id")),
            c.getString(c.getColumnIndexOrThrow("href")), c.getString(c.getColumnIndexOrThrow("title")),
            c.getString(c.getColumnIndexOrThrow("content")), c.getInt(c.getColumnIndexOrThrow("word_count")),
            images = imagesByChapter[chIdx].orEmpty(),
          ))
        }
      }
    }
    return StoredReadAlongBook(row[0], EpubBook(row[1], row[2] ?: "Unknown Author", chapters, row[3]), row[4], TextSyncSource.valueOf(row[5]))
  }

  fun linkTrackToBook(track: ReadAlongTrack, bookId: String) {
    val db = database.writableDatabase
    db.insertWithOnConflict("readalong_tracks", null, ContentValues().apply {
      put("info_hash", track.infoHash)
      put("file_index", track.fileIndex)
      put("book_id", bookId)
      put("offset_ms", 0L)
    }, SQLiteDatabase.CONFLICT_IGNORE)
  }

  fun setTrackSelection(track: ReadAlongTrack, bookId: String, indices: Set<Int>) {
    val db = database.writableDatabase
    db.beginTransaction()
    try {
      val current = book(track)?.id
      if (current != bookId) return
      val selected = indices + track.fileIndex
      associatedTracks(bookId).filter { it !in selected }.forEach { index ->
        db.delete("readalong_tracks", "info_hash=? AND file_index=? AND book_id=?", arrayOf(track.infoHash, index.toString(), bookId))
      }
      selected.forEach { index ->
        val unchanged = db.rawQuery("SELECT 1 FROM readalong_tracks WHERE info_hash=? AND file_index=? AND book_id=?", arrayOf(track.infoHash, index.toString(), bookId)).use { it.moveToFirst() }
        if (unchanged) return@forEach // Preserve both the offset and chapter_hint on the existing row.
        db.insertWithOnConflict("readalong_tracks", null, ContentValues().apply {
          put("info_hash", track.infoHash); put("file_index", index); put("book_id", bookId); put("offset_ms", 0L)
        }, SQLiteDatabase.CONFLICT_REPLACE)
      }
      db.setTransactionSuccessful()
    } finally { db.endTransaction() }
  }

  fun offset(track: ReadAlongTrack): Long = database.readableDatabase.query("readalong_tracks", arrayOf("offset_ms"), "info_hash=? AND file_index=?", arrayOf(track.infoHash, track.fileIndex.toString()), null, null, null).use { if (it.moveToFirst()) it.getLong(0) else 0L }
  fun setOffset(track: ReadAlongTrack, value: Long, bookId: String? = null) {
    val where = "info_hash=? AND file_index=?" + if (bookId == null) "" else " AND book_id=?"
    val args = if (bookId == null) arrayOf(track.infoHash, track.fileIndex.toString()) else arrayOf(track.infoHash, track.fileIndex.toString(), bookId)
    database.writableDatabase.update("readalong_tracks", ContentValues().apply { put("offset_ms", value) }, where, args)
  }

  fun chapterHint(track: ReadAlongTrack): Int? = database.readableDatabase.query("readalong_tracks", arrayOf("chapter_hint"), "info_hash=? AND file_index=?", arrayOf(track.infoHash, track.fileIndex.toString()), null, null, null).use { if (it.moveToFirst() && !it.isNull(0)) it.getInt(0) else null }
  fun setCorrection(track: ReadAlongTrack, bookId: String, offsetMs: Long, chapterHint: Int?) {
    database.writableDatabase.update("readalong_tracks", ContentValues().apply {
      put("offset_ms", offsetMs)
      if (chapterHint == null) putNull("chapter_hint") else put("chapter_hint", chapterHint)
    }, "info_hash=? AND file_index=? AND book_id=?", arrayOf(track.infoHash, track.fileIndex.toString(), bookId))
  }
  fun setChapterHint(track: ReadAlongTrack, chapter: Int) { database.writableDatabase.update("readalong_tracks", ContentValues().apply { put("chapter_hint", chapter) }, "info_hash=? AND file_index=?", arrayOf(track.infoHash, track.fileIndex.toString())) }

  fun timings(track: ReadAlongTrack, bookId: String): List<TimedLine> = database.readableDatabase.query("readalong_timings", null, "info_hash=? AND file_index=? AND book_id=?", arrayOf(track.infoHash, track.fileIndex.toString(), bookId), null, null, "start_ms").use { c ->
    buildList { while (c.moveToNext()) add(TimedLine(c.getLong(c.getColumnIndexOrThrow("sentence_id")), c.getLong(c.getColumnIndexOrThrow("start_ms")), c.getLong(c.getColumnIndexOrThrow("end_ms")), c.getString(c.getColumnIndexOrThrow("text")) ?: "")) }
  }

  fun saveWindow(
    track: ReadAlongTrack,
    bookId: String,
    startMs: Long,
    endMs: Long,
    lines: List<TimedLine>,
    complete: Boolean = true,
    persistText: Boolean = false,
  ) {
    val db = database.writableDatabase
    db.beginTransaction()
    try {
      // A delayed result must not write into a replaced attachment.
      val current = db.rawQuery("SELECT book_id FROM readalong_tracks WHERE info_hash=? AND file_index=?", arrayOf(track.infoHash, track.fileIndex.toString())).use { if (it.moveToFirst()) it.getString(0) else null }
      if (current != bookId) return
      // Lean storage for matched EPUBs (`""`); generated scripts store sentences directly in `text`.
      lines.filter { it.isTimed }.forEach { line -> db.insertWithOnConflict("readalong_timings", null, ContentValues().apply {
        put("info_hash", track.infoHash); put("file_index", track.fileIndex); put("book_id", bookId)
        put("sentence_id", line.id); put("start_ms", line.startTimeMs); put("end_ms", line.endTimeMs)
        put("text", if (persistText) line.text else "")
      }, SQLiteDatabase.CONFLICT_REPLACE) }
      if (complete) db.insertWithOnConflict("readalong_windows", null, ContentValues().apply {
        put("info_hash", track.infoHash); put("file_index", track.fileIndex); put("book_id", bookId); put("start_ms", startMs); put("end_ms", endMs)
      }, SQLiteDatabase.CONFLICT_REPLACE)
      db.setTransactionSuccessful()
    } finally { db.endTransaction() }
  }

  fun windowReady(track: ReadAlongTrack, bookId: String, startMs: Long): Boolean = database.readableDatabase.rawQuery("SELECT 1 FROM readalong_windows WHERE info_hash=? AND file_index=? AND book_id=? AND start_ms<=? AND end_ms>? LIMIT 1", arrayOf(track.infoHash, track.fileIndex.toString(), bookId, startMs.toString(), startMs.toString())).use { it.moveToFirst() }

  fun windows(track: ReadAlongTrack, bookId: String): List<LongRange> = database.readableDatabase.query(
    "readalong_windows",
    arrayOf("start_ms", "end_ms"),
    "info_hash=? AND file_index=? AND book_id=?",
    arrayOf(track.infoHash, track.fileIndex.toString(), bookId),
    null,
    null,
    "start_ms ASC",
  ).use { c ->
    buildList { while (c.moveToNext()) add(c.getLong(0)..c.getLong(1)) }
  }

  /** Explicit retry invalidates completion markers; generated scripts also replace lines in that span. */
  fun retryWindow(
    track: ReadAlongTrack,
    bookId: String,
    startMs: Long,
    endMs: Long = startMs + 20_000L,
    clearTimingsInWindow: Boolean = false,
  ) {
    retryWindowsRange(track, bookId, startMs, endMs, clearTimingsInWindow)
  }

  /** Clears completion markers across a passage span [rangeStartMs, rangeEndMs). */
  fun retryWindowsRange(
    track: ReadAlongTrack,
    bookId: String,
    rangeStartMs: Long,
    rangeEndMs: Long,
    clearTimingsInWindow: Boolean = false,
  ) {
    if (rangeEndMs <= rangeStartMs) return
    val db = database.writableDatabase
    db.beginTransaction()
    try {
      db.delete(
        "readalong_windows",
        "info_hash=? AND file_index=? AND book_id=? AND start_ms<? AND end_ms>?",
        arrayOf(track.infoHash, track.fileIndex.toString(), bookId, rangeEndMs.toString(), rangeStartMs.toString()),
      )
      if (clearTimingsInWindow) {
        val overlapFloor = (rangeStartMs - 500L).coerceAtLeast(0L)
        db.delete(
          "readalong_timings",
          "info_hash=? AND file_index=? AND book_id=? AND ((start_ms>=CAST(? AS INTEGER) AND start_ms<CAST(? AS INTEGER)) OR (start_ms>=CAST(? AS INTEGER) AND ((start_ms+end_ms)/2)>=CAST(? AS INTEGER) AND ((start_ms+end_ms)/2)<CAST(? AS INTEGER)))",
          arrayOf(
            track.infoHash,
            track.fileIndex.toString(),
            bookId,
            rangeStartMs.toString(),
            rangeEndMs.toString(),
            overlapFloor.toString(),
            rangeStartMs.toString(),
            rangeEndMs.toString(),
          ),
        )
      }
      db.setTransactionSuccessful()
    } finally { db.endTransaction() }
  }

  /**
   * Atomically replaces stale narration timings inside an explicitly retried window only when
   * fresh alignment produced valid replacement lines.
   */
  fun replaceWindowTimings(
    track: ReadAlongTrack,
    bookId: String,
    replacedSentenceIds: Collection<Long>,
    lines: List<TimedLine>,
  ) {
    val validLines = lines.filter { it.isTimed }
    if (validLines.isEmpty()) return
    val db = database.writableDatabase
    db.beginTransaction()
    try {
      val current = db.rawQuery(
        "SELECT book_id FROM readalong_tracks WHERE info_hash=? AND file_index=?",
        arrayOf(track.infoHash, track.fileIndex.toString()),
      ).use { if (it.moveToFirst()) it.getString(0) else null }
      if (current != bookId) return
      val fileIdx = track.fileIndex.toString()
      val keptIds = validLines.mapTo(HashSet()) { it.id }
      replacedSentenceIds.forEach { oldId ->
        if (oldId !in keptIds) {
          db.delete(
            "readalong_timings",
            "info_hash=? AND file_index=? AND book_id=? AND sentence_id=?",
            arrayOf(track.infoHash, fileIdx, bookId, oldId.toString()),
          )
        }
      }
      validLines.forEach { line ->
        db.insertWithOnConflict("readalong_timings", null, ContentValues().apply {
          put("info_hash", track.infoHash); put("file_index", track.fileIndex); put("book_id", bookId)
          put("sentence_id", line.id); put("start_ms", line.startTimeMs); put("end_ms", line.endTimeMs)
          put("text", "")
        }, SQLiteDatabase.CONFLICT_REPLACE)
      }
      db.setTransactionSuccessful()
    } finally { db.endTransaction() }
  }

  fun clearScriptBook(track: ReadAlongTrack, bookId: String) {
    val db = database.writableDatabase
    db.beginTransaction()
    try {
      val args = arrayOf(track.infoHash, track.fileIndex.toString(), bookId)
      db.delete("readalong_timings", "info_hash=? AND file_index=? AND book_id=?", args)
      db.delete("readalong_windows", "info_hash=? AND file_index=? AND book_id=?", args)
      db.delete("readalong_tracks", "info_hash=? AND file_index=? AND book_id=?", args)
      val orphanedBookIds = queryOrphanedBookIds(db)
      db.execSQL("DELETE FROM readalong_images WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
      db.execSQL("DELETE FROM readalong_chapters WHERE book_id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
      db.execSQL("DELETE FROM readalong_books WHERE id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)")
      db.setTransactionSuccessful()
      orphanedBookIds.forEach { deleteBookImageDir(database.readAlongImagesDir, it) }
    } finally { db.endTransaction() }
  }

  fun scriptChaptersForTorrent(infoHash: String): List<Pair<Int, List<TimedLine>>> {
    val grouped = LinkedHashMap<Int, ArrayList<TimedLine>>()
    database.readableDatabase.rawQuery(
      "SELECT t.file_index, tm.sentence_id, tm.start_ms, tm.end_ms, tm.text " +
        "FROM readalong_timings tm " +
        "JOIN readalong_books b ON b.id = tm.book_id " +
        "JOIN readalong_tracks t ON t.info_hash = tm.info_hash AND t.file_index = tm.file_index AND t.book_id = tm.book_id " +
        "WHERE tm.info_hash = ? AND b.source = ? " +
        "ORDER BY t.file_index ASC, tm.start_ms ASC",
      arrayOf(infoHash, TextSyncSource.WHISPER_SCRIPT.name),
    ).use { c ->
      while (c.moveToNext()) {
        val fileIndex = c.getInt(0)
        val line = TimedLine(c.getLong(1), c.getLong(2), c.getLong(3), c.getString(4) ?: "")
        if (line.text.isNotBlank()) grouped.getOrPut(fileIndex) { ArrayList() }.add(line)
      }
    }
    return grouped.entries.map { it.key to it.value }
  }

  fun resetAlignment(track: ReadAlongTrack, bookId: String) {
    val db = database.writableDatabase
    db.beginTransaction()
    try {
      listOf("readalong_timings", "readalong_windows").forEach { table -> db.delete(table, "info_hash=? AND file_index=? AND book_id=?", arrayOf(track.infoHash, track.fileIndex.toString(), bookId)) }
      db.setTransactionSuccessful()
    } finally { db.endTransaction() }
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
    val db = database.writableDatabase
    db.beginTransaction()
    try {
      val current = db.rawQuery(
        "SELECT book_id FROM readalong_tracks WHERE info_hash=? AND file_index=?",
        arrayOf(track.infoHash, track.fileIndex.toString()),
      ).use { if (it.moveToFirst()) it.getString(0) else null }
      if (current != bookId) return
      val fileIdx = track.fileIndex.toString()
      badSentenceIds.forEach { sentenceId ->
        db.delete(
          "readalong_timings",
          "info_hash=? AND file_index=? AND book_id=? AND sentence_id=?",
          arrayOf(track.infoHash, fileIdx, bookId, sentenceId.toString()),
        )
      }
      windowStartsToInvalidate.forEach { startMs ->
        db.delete(
          "readalong_windows",
          "info_hash=? AND file_index=? AND book_id=? AND start_ms<=? AND end_ms>?",
          arrayOf(track.infoHash, fileIdx, bookId, startMs.toString(), startMs.toString()),
        )
      }
      db.setTransactionSuccessful()
    } finally { db.endTransaction() }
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

  private fun loadBookImages(db: SQLiteDatabase, bookId: String): Map<Int, List<ChapterImagePlacement>> {
    val result = LinkedHashMap<Int, ArrayList<ChapterImagePlacement>>()
    runCatching {
      db.query(
        "readalong_images",
        arrayOf("chapter_index", "image_id", "char_offset", "alt_text", "file_path", "width", "height"),
        "book_id=?",
        arrayOf(bookId),
        null,
        null,
        "chapter_index ASC, image_order ASC",
      ).use { c ->
        while (c.moveToNext()) {
          val chIdx = c.getInt(0)
          result.getOrPut(chIdx) { ArrayList() }.add(
            ChapterImagePlacement(
              imageId = c.getString(1),
              charOffset = c.getInt(2),
              altText = c.getString(3) ?: "",
              filePath = c.getString(4) ?: "",
              width = c.getInt(5),
              height = c.getInt(6),
            )
          )
        }
      }
    }
    return result
  }

  private fun queryOrphanedBookIds(db: SQLiteDatabase): List<String> = runCatching {
    db.rawQuery("SELECT id FROM readalong_books WHERE id NOT IN (SELECT DISTINCT book_id FROM readalong_tracks)", null).use { c ->
      buildList { while (c.moveToNext()) add(c.getString(0)) }
    }
  }.getOrDefault(emptyList())

  companion object {
    fun createImagesSchema(db: SQLiteDatabase) {
      db.execSQL(
        "CREATE TABLE IF NOT EXISTS readalong_images (" +
          "book_id TEXT NOT NULL, chapter_index INTEGER NOT NULL, image_order INTEGER NOT NULL, " +
          "image_id TEXT NOT NULL, char_offset INTEGER NOT NULL, alt_text TEXT NOT NULL DEFAULT '', " +
          "file_path TEXT NOT NULL, width INTEGER NOT NULL DEFAULT 0, height INTEGER NOT NULL DEFAULT 0, " +
          "PRIMARY KEY(book_id,chapter_index,image_order))"
      )
    }

    fun createSchema(db: SQLiteDatabase) {
      db.execSQL("CREATE TABLE IF NOT EXISTS readalong_books (id TEXT PRIMARY KEY, info_hash TEXT NOT NULL, title TEXT NOT NULL, author TEXT, isbn TEXT, file_name TEXT NOT NULL, source TEXT NOT NULL)")
      db.execSQL("CREATE TABLE IF NOT EXISTS readalong_chapters (book_id TEXT NOT NULL, chapter_index INTEGER NOT NULL, chapter_id TEXT NOT NULL, href TEXT NOT NULL, title TEXT NOT NULL, content TEXT NOT NULL, word_count INTEGER NOT NULL, PRIMARY KEY(book_id,chapter_index))")
      db.execSQL("CREATE TABLE IF NOT EXISTS readalong_tracks (info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, book_id TEXT NOT NULL, offset_ms INTEGER NOT NULL DEFAULT 0, chapter_hint INTEGER, PRIMARY KEY(info_hash,file_index))")
      db.execSQL("CREATE TABLE IF NOT EXISTS readalong_timings (info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, book_id TEXT NOT NULL, sentence_id INTEGER NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, text TEXT NOT NULL, PRIMARY KEY(info_hash,file_index,book_id,sentence_id))")
      db.execSQL("CREATE TABLE IF NOT EXISTS readalong_windows (info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, book_id TEXT NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, PRIMARY KEY(info_hash,file_index,book_id,start_ms))")
      db.execSQL("CREATE INDEX IF NOT EXISTS idx_readalong_book_tracks ON readalong_tracks(book_id)")
      createImagesSchema(db)
    }

    fun migrateLegacy(db: SQLiteDatabase) {
      createSchema(db)
      db.execSQL("INSERT OR IGNORE INTO readalong_books SELECT 'legacy:'||info_hash,info_hash,title,author,isbn,COALESCE(file_name,'book.epub'),'NARRATION' FROM companion_books")
      db.execSQL("INSERT OR IGNORE INTO readalong_chapters SELECT 'legacy:'||info_hash,chapter_index,'legacy:'||chapter_index,'',title,content,word_count FROM companion_chapters")
      db.execSQL("INSERT OR IGNORE INTO readalong_tracks(info_hash,file_index,book_id) SELECT info_hash,mapped_file_index,'legacy:'||info_hash FROM companion_chapters WHERE mapped_file_index IS NOT NULL")
      // Preserve historical fallback associations only for tracks already recorded in playback history.
      db.execSQL("INSERT OR IGNORE INTO readalong_tracks(info_hash,file_index,book_id) SELECT DISTINCT h.info_hash,h.file_index,'legacy:'||h.info_hash FROM playback_history h JOIN companion_books b ON b.info_hash=h.info_hash")
    }

    fun deleteTorrent(db: SQLiteDatabase, infoHash: String, imagesDir: File? = null) {
      val args = arrayOf(infoHash)
      val bookIds = runCatching {
        db.rawQuery("SELECT id FROM readalong_books WHERE info_hash=?", args).use { c ->
          buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
      }.getOrDefault(emptyList())
      runCatching { db.execSQL("DELETE FROM readalong_images WHERE book_id IN (SELECT id FROM readalong_books WHERE info_hash=?)", args) }
      db.execSQL("DELETE FROM readalong_chapters WHERE book_id IN (SELECT id FROM readalong_books WHERE info_hash=?)", args)
      listOf("readalong_tracks", "readalong_timings", "readalong_windows", "readalong_books").forEach { db.delete(it, "info_hash=?", args) }
      if (imagesDir != null) {
        bookIds.forEach { deleteBookImageDir(imagesDir, it) }
      }
    }

    private fun deleteBookImageDir(root: File, bookId: String) {
      runCatching {
        val dir = BookImageUtils.safeBookDir(root, bookId)
        if (dir.exists()) dir.deleteRecursively()
      }
    }
  }
}
