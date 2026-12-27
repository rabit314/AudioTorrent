package com.example.audiotorrent.data

import android.util.Log
import com.example.audiotorrent.data.lyrics.ReadAlongStore
import com.example.audiotorrent.desktop.DesktopPaths
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.Calendar
import java.util.LinkedHashMap

data class SavedTorrent(
  val infoHash: String,
  val name: String,
  val addedAt: Long,
  val magnetUri: String?,
  val torrentBytes: ByteArray?,
  val coverUrl: String? = null,
) {
  override fun equals(other: Any?): Boolean =
    this === other || (other is SavedTorrent && infoHash == other.infoHash)
  override fun hashCode(): Int = infoHash.hashCode()
}

data class ListeningHistoryItem(
  val infoHash: String,
  val bookTitle: String,
  val coverUrl: String?,
  val fileIndex: Int,
  val positionMs: Long,
  val durationMs: Long,
  val lastPlayedAt: Long,
) {
  val progress: Float
    get() = if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
  val remainingMs: Long get() = (durationMs - positionMs).coerceAtLeast(0L)
}

enum class HistoryDateGroup(val title: String) {
  TODAY("Today"),
  YESTERDAY("Yesterday"),
  THIS_WEEK("Earlier This Week"),
  EARLIER("Past Month & Earlier"),
}

data class HistoryEntry(
  val id: Long,
  val infoHash: String,
  val bookTitle: String,
  val coverUrl: String?,
  val fileIndex: Int,
  val fileName: String,
  val positionMs: Long,
  val durationMs: Long,
  val playedAt: Long,
) {
  val progress: Float
    get() = if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
  val remainingMs: Long get() = (durationMs - positionMs).coerceAtLeast(0L)
}

data class BookmarkEntry(
  val id: Long = 0L,
  val infoHash: String,
  val fileIndex: Int,
  val chapterTitle: String,
  val positionMs: Long,
  val note: String? = null,
  val createdAt: Long = System.currentTimeMillis(),
)

data class WishlistBook(
  val infoHash: String,
  val title: String,
  val author: String,
  val coverUrl: String?,
  val magnetUri: String,
  val addedAt: Long = System.currentTimeMillis(),
)

data class SavedDirectTrack(
  val bookId: String,
  val trackIndex: Int,
  val title: String,
  val url: String,
  val sizeBytes: Long,
  val downloadedBytes: Long,
  val wanted: Boolean,
)

class TorrentDatabase(
  dbFile: File = DesktopPaths.dbFile,
  internal val readAlongImagesDir: File = DesktopPaths.readAlongImagesDir,
) : AutoCloseable {
  internal val lock = Any()
  internal val connection: Connection

  init {
    dbFile.parentFile?.mkdirs()
    readAlongImagesDir.mkdirs()
    Class.forName("org.sqlite.JDBC")
    connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
    connection.createStatement().use { st ->
      st.execute("PRAGMA journal_mode=WAL")
      st.execute("PRAGMA synchronous=NORMAL")
      st.execute("PRAGMA busy_timeout=5000")
    }
    createSchema()
  }

  private fun createSchema() = synchronized(lock) {
    connection.createStatement().use { st ->
      st.execute(
        "CREATE TABLE IF NOT EXISTS torrents (" +
          "info_hash TEXT PRIMARY KEY, name TEXT NOT NULL, added_at INTEGER NOT NULL, " +
          "magnet_uri TEXT, torrent_bytes BLOB, cover_url TEXT)"
      )
      st.execute(
        "CREATE TABLE IF NOT EXISTS playback_state (" +
          "info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, position_ms INTEGER NOT NULL, " +
          "duration_ms INTEGER NOT NULL, updated_at INTEGER NOT NULL, completed INTEGER NOT NULL DEFAULT 0, " +
          "PRIMARY KEY (info_hash, file_index))"
      )
      // Safe v10 -> v11 migration for existing portable data/audiotorrent.db databases.
      val hasCompletedColumn = st.executeQuery("PRAGMA table_info(playback_state)").use { rs ->
        var found = false
        while (rs.next()) {
          if (rs.getString("name").equals("completed", ignoreCase = true)) {
            found = true
            break
          }
        }
        found
      }
      if (!hasCompletedColumn) {
        st.execute("ALTER TABLE playback_state ADD COLUMN completed INTEGER NOT NULL DEFAULT 0")
      }
      st.execute(
        "CREATE TABLE IF NOT EXISTS file_priorities (" +
          "info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, wanted INTEGER NOT NULL, " +
          "PRIMARY KEY (info_hash, file_index))"
      )
      st.execute(
        "CREATE TABLE IF NOT EXISTS playback_history (" +
          "id INTEGER PRIMARY KEY AUTOINCREMENT, info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, " +
          "file_name TEXT NOT NULL, position_ms INTEGER NOT NULL, duration_ms INTEGER NOT NULL, played_at INTEGER NOT NULL)"
      )
      st.execute(
        "CREATE TABLE IF NOT EXISTS page_text_cache (" +
          "info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, page_index INTEGER NOT NULL, " +
          "start_time_ms INTEGER NOT NULL, end_time_ms INTEGER NOT NULL, lines_json TEXT NOT NULL, " +
          "PRIMARY KEY (info_hash, file_index, page_index))"
      )
      st.execute("CREATE TABLE IF NOT EXISTS recent_searches (query TEXT PRIMARY KEY, searched_at INTEGER NOT NULL)")
      st.execute(
        "CREATE TABLE IF NOT EXISTS bookmarks (" +
          "id INTEGER PRIMARY KEY AUTOINCREMENT, info_hash TEXT NOT NULL, file_index INTEGER NOT NULL, " +
          "chapter_title TEXT NOT NULL, position_ms INTEGER NOT NULL, note TEXT, created_at INTEGER NOT NULL)"
      )
      st.execute(
        "CREATE TABLE IF NOT EXISTS wishlist_books (" +
          "info_hash TEXT PRIMARY KEY, title TEXT NOT NULL, author TEXT, cover_url TEXT, " +
          "magnet_uri TEXT NOT NULL, added_at INTEGER NOT NULL)"
      )
      st.execute(
        "CREATE TABLE IF NOT EXISTS companion_books (" +
          "info_hash TEXT PRIMARY KEY, title TEXT NOT NULL, author TEXT, file_name TEXT, " +
          "total_chapters INTEGER NOT NULL, created_at INTEGER NOT NULL, isbn TEXT)"
      )
      st.execute(
        "CREATE TABLE IF NOT EXISTS companion_chapters (" +
          "info_hash TEXT NOT NULL, chapter_index INTEGER NOT NULL, title TEXT NOT NULL, " +
          "content TEXT NOT NULL, word_count INTEGER NOT NULL, mapped_file_index INTEGER, " +
          "PRIMARY KEY (info_hash, chapter_index))"
      )
      st.execute(
        "CREATE TABLE IF NOT EXISTS direct_audio_tracks (" +
          "book_id TEXT NOT NULL, track_index INTEGER NOT NULL, title TEXT NOT NULL, audio_url TEXT NOT NULL, " +
          "size_bytes INTEGER NOT NULL DEFAULT 0, downloaded_bytes INTEGER NOT NULL DEFAULT 0, wanted INTEGER NOT NULL DEFAULT 0, " +
          "PRIMARY KEY (book_id, track_index))"
      )
      st.execute("CREATE INDEX IF NOT EXISTS idx_playback_updated ON playback_state(updated_at DESC)")
      st.execute("CREATE INDEX IF NOT EXISTS idx_torrents_added ON torrents(added_at DESC)")
      st.execute("CREATE INDEX IF NOT EXISTS idx_history_played ON playback_history(played_at DESC)")
      st.execute("CREATE INDEX IF NOT EXISTS idx_history_hash_file ON playback_history(info_hash, file_index)")
      st.execute("CREATE INDEX IF NOT EXISTS idx_recent_searches_time ON recent_searches(searched_at DESC)")
      st.execute("CREATE INDEX IF NOT EXISTS idx_bookmarks_hash ON bookmarks(info_hash, file_index)")
      st.execute("CREATE INDEX IF NOT EXISTS idx_comp_chap_hash_file ON companion_chapters(info_hash, mapped_file_index)")
      st.execute("PRAGMA user_version = $DATABASE_VERSION")
    }
    ReadAlongStore.createSchema(connection)
  }

  internal inline fun <T> withDb(block: (Connection) -> T): T = synchronized(lock) { block(connection) }

  internal inline fun <T> inTransaction(block: (Connection) -> T): T = synchronized(lock) {
    val prev = connection.autoCommit
    connection.autoCommit = false
    try {
      val res = block(connection)
      connection.commit()
      res
    } catch (t: Throwable) {
      runCatching { connection.rollback() }
      throw t
    } finally {
      runCatching { connection.autoCommit = prev }
    }
  }

  internal fun <T> query(sql: String, args: List<Any?> = emptyList(), mapper: (ResultSet) -> T): T = synchronized(lock) {
    connection.prepareStatement(sql).use { ps ->
      bindArgs(ps, args)
      ps.executeQuery().use(mapper)
    }
  }

  internal fun update(sql: String, args: List<Any?> = emptyList()): Int = synchronized(lock) {
    connection.prepareStatement(sql).use { ps ->
      bindArgs(ps, args)
      ps.executeUpdate()
    }
  }

  private fun bindArgs(ps: PreparedStatement, args: List<Any?>) {
    args.forEachIndexed { idx, arg ->
      val p = idx + 1
      when (arg) {
        null -> ps.setObject(p, null)
        is String -> ps.setString(p, arg)
        is Int -> ps.setInt(p, arg)
        is Long -> ps.setLong(p, arg)
        is ByteArray -> ps.setBytes(p, arg)
        is Boolean -> ps.setInt(p, if (arg) 1 else 0)
        else -> ps.setObject(p, arg)
      }
    }
  }

  fun saveTorrent(torrent: SavedTorrent) {
    runCatching {
      update(
        "INSERT OR REPLACE INTO torrents(info_hash, name, added_at, magnet_uri, torrent_bytes, cover_url) VALUES (?, ?, ?, ?, ?, ?)",
        listOf(torrent.infoHash, torrent.name, torrent.addedAt, torrent.magnetUri, torrent.torrentBytes, torrent.coverUrl),
      )
    }.onFailure { Log.e(TAG, "Error saving torrent ${torrent.infoHash}", it) }
  }

  fun updateTorrentName(infoHash: String, name: String) {
    runCatching { update("UPDATE torrents SET name = ? WHERE info_hash = ?", listOf(name, infoHash)) }
  }

  fun updateTorrentCover(infoHash: String, coverUrl: String) {
    runCatching { update("UPDATE torrents SET cover_url = ? WHERE info_hash = ?", listOf(coverUrl, infoHash)) }
  }

  fun deleteTorrent(infoHash: String) {
    runCatching {
      inTransaction { conn ->
        listOf(
          "DELETE FROM torrents WHERE info_hash = ?",
          "DELETE FROM playback_state WHERE info_hash = ?",
          "DELETE FROM file_priorities WHERE info_hash = ?",
          "DELETE FROM bookmarks WHERE info_hash = ?",
          "DELETE FROM playback_history WHERE info_hash = ?",
          "DELETE FROM page_text_cache WHERE info_hash = ?",
          "DELETE FROM wishlist_books WHERE info_hash = ?",
          "DELETE FROM companion_books WHERE info_hash = ?",
          "DELETE FROM companion_chapters WHERE info_hash = ?",
          "DELETE FROM direct_audio_tracks WHERE book_id = ?",
        ).forEach { sql ->
          conn.prepareStatement(sql).use { ps ->
            ps.setString(1, infoHash)
            ps.executeUpdate()
          }
        }
        ReadAlongStore.deleteTorrent(conn, infoHash, readAlongImagesDir)
      }
    }.onFailure { Log.e(TAG, "Error deleting torrent $infoHash", it) }
  }

  fun getTorrent(infoHash: String): SavedTorrent? = runCatching {
    query(
      "SELECT info_hash, name, added_at, magnet_uri, torrent_bytes, cover_url FROM torrents WHERE info_hash = ?",
      listOf(infoHash),
    ) { rs ->
      if (!rs.next()) null
      else SavedTorrent(
        infoHash = rs.getString(1),
        name = rs.getString(2),
        addedAt = rs.getLong(3),
        magnetUri = rs.getString(4),
        torrentBytes = rs.getBytes(5),
        coverUrl = rs.getString(6),
      )
    }
  }.getOrNull()

  fun getAllTorrents(): List<SavedTorrent> = runCatching {
    query("SELECT info_hash, name, added_at, magnet_uri, torrent_bytes, cover_url FROM torrents ORDER BY added_at DESC") { rs ->
      buildList {
        while (rs.next()) {
          add(
            SavedTorrent(
              infoHash = rs.getString(1),
              name = rs.getString(2),
              addedAt = rs.getLong(3),
              magnetUri = rs.getString(4),
              torrentBytes = rs.getBytes(5),
              coverUrl = rs.getString(6),
            )
          )
        }
      }
    }
  }.getOrDefault(emptyList())

  fun savePlaybackPosition(infoHash: String, fileIndex: Int, positionMs: Long, durationMs: Long) {
    if (positionMs <= 0L && durationMs <= 0L) return
    runCatching {
      val existingCompleted = isFileCompletedInternal(infoHash, fileIndex)
      val reachedThreshold =
        durationMs > 0L && positionMs >= (durationMs * AudioFile.PLAYED_COMPLETION_RATIO).toLong()
      val completed = existingCompleted || reachedThreshold
      update(
        "INSERT OR REPLACE INTO playback_state(info_hash, file_index, position_ms, duration_ms, updated_at, completed) VALUES (?, ?, ?, ?, ?, ?)",
        listOf(infoHash, fileIndex, positionMs, durationMs, System.currentTimeMillis(), completed),
      )
    }
  }

  private fun isFileCompletedInternal(infoHash: String, fileIndex: Int): Boolean = runCatching {
    query(
      "SELECT completed FROM playback_state WHERE info_hash = ? AND file_index = ?",
      listOf(infoHash, fileIndex),
    ) { rs -> rs.next() && rs.getInt(1) != 0 }
  }.getOrDefault(false)

  private fun getPlaybackUpdatedAtInternal(infoHash: String, fileIndex: Int): Long = runCatching {
    query(
      "SELECT updated_at FROM playback_state WHERE info_hash = ? AND file_index = ?",
      listOf(infoHash, fileIndex),
    ) { rs -> if (rs.next()) rs.getLong(1) else 0L }
  }.getOrDefault(0L)

  /**
   * Marks a file played (`completed = 1`) or resets it to unplayed (deletes `playback_state` row).
   * When [preserveOrder] is true, preserves existing `updated_at` (or `0L` if never played) so
   * manual marks do not hijack Continue Listening.
   */
  fun setFilePlayed(
    infoHash: String,
    fileIndex: Int,
    played: Boolean,
    durationMs: Long = 0L,
    preserveOrder: Boolean = false,
  ) {
    runCatching {
      if (!played) {
        update(
          "DELETE FROM playback_state WHERE info_hash = ? AND file_index = ?",
          listOf(infoHash, fileIndex),
        )
        return
      }
      val existingDuration = if (durationMs > 0L) durationMs else getPlaybackDuration(infoHash, fileIndex)
      val updatedAt = if (preserveOrder) {
        getPlaybackUpdatedAtInternal(infoHash, fileIndex)
      } else {
        System.currentTimeMillis()
      }
      update(
        "INSERT OR REPLACE INTO playback_state(info_hash, file_index, position_ms, duration_ms, updated_at, completed) VALUES (?, ?, ?, ?, ?, 1)",
        listOf(infoHash, fileIndex, existingDuration, existingDuration, updatedAt),
      )
    }
  }

  fun getPlaybackPosition(infoHash: String, fileIndex: Int): Long = runCatching {
    query("SELECT position_ms FROM playback_state WHERE info_hash = ? AND file_index = ?", listOf(infoHash, fileIndex)) { rs ->
      if (rs.next()) rs.getLong(1) else 0L
    }
  }.getOrDefault(0L)

  fun getPlaybackDuration(infoHash: String, fileIndex: Int): Long = runCatching {
    query("SELECT duration_ms FROM playback_state WHERE info_hash = ? AND file_index = ?", listOf(infoHash, fileIndex)) { rs ->
      if (rs.next()) rs.getLong(1) else 0L
    }
  }.getOrDefault(0L)

  fun getAllPlaybackPositions(infoHash: String): Map<Int, Long> = runCatching {
    query("SELECT file_index, position_ms FROM playback_state WHERE info_hash = ?", listOf(infoHash)) { rs ->
      buildMap { while (rs.next()) put(rs.getInt(1), rs.getLong(2)) }
    }
  }.getOrDefault(emptyMap())

  fun getAllPlaybackStates(infoHash: String): Map<Int, FilePlaybackState> = runCatching {
    query(
      "SELECT file_index, position_ms, duration_ms, completed FROM playback_state WHERE info_hash = ?",
      listOf(infoHash),
    ) { rs ->
      buildMap {
        while (rs.next()) {
          val fileIndex = rs.getInt(1)
          val positionMs = rs.getLong(2)
          val durationMs = rs.getLong(3)
          val completed = rs.getInt(4) != 0 ||
            (durationMs > 0L && positionMs >= (durationMs * AudioFile.PLAYED_COMPLETION_RATIO).toLong())
          put(fileIndex, FilePlaybackState(positionMs = positionMs, durationMs = durationMs, completed = completed))
        }
      }
    }
  }.getOrDefault(emptyMap())

  fun saveFileWanted(infoHash: String, fileIndex: Int, wanted: Boolean) {
    runCatching {
      update(
        "INSERT OR REPLACE INTO file_priorities(info_hash, file_index, wanted) VALUES (?, ?, ?)",
        listOf(infoHash, fileIndex, wanted),
      )
    }
  }

  fun getFilePriorities(infoHash: String): Map<Int, Boolean> = runCatching {
    query("SELECT file_index, wanted FROM file_priorities WHERE info_hash = ?", listOf(infoHash)) { rs ->
      buildMap { while (rs.next()) put(rs.getInt(1), rs.getInt(2) != 0) }
    }
  }.getOrDefault(emptyMap())

  fun isFileWanted(infoHash: String, fileIndex: Int): Boolean = runCatching {
    query("SELECT wanted FROM file_priorities WHERE info_hash = ? AND file_index = ?", listOf(infoHash, fileIndex)) { rs ->
      rs.next() && rs.getInt(1) != 0
    }
  }.getOrDefault(false)

  fun getListeningHistory(limit: Int = 10): List<ListeningHistoryItem> = runCatching {
    if (limit <= 0) return emptyList()
    val sqlLimit = (limit * 2).coerceAtLeast(limit)
    query(
      """
      SELECT t.info_hash, t.name, t.cover_url, p.file_index, p.position_ms, p.duration_ms, p.updated_at
      FROM playback_state p
      JOIN (
        SELECT info_hash, MAX(updated_at) AS max_updated
        FROM playback_state
        WHERE updated_at > 0
        GROUP BY info_hash
      ) latest ON latest.info_hash = p.info_hash AND latest.max_updated = p.updated_at
      JOIN torrents t ON t.info_hash = p.info_hash
      ORDER BY p.updated_at DESC
      LIMIT ?
      """.trimIndent(),
      listOf(sqlLimit),
    ) { rs ->
      val seen = HashSet<String>()
      val items = ArrayList<ListeningHistoryItem>()
      while (rs.next() && items.size < limit) {
        val hash = rs.getString(1)
        if (!seen.add(hash)) continue
        items += ListeningHistoryItem(hash, rs.getString(2), rs.getString(3), rs.getInt(4), rs.getLong(5), rs.getLong(6), rs.getLong(7))
      }
      items
    }
  }.getOrDefault(emptyList())

  fun getLatestPlayedBook(): ListeningHistoryItem? = getListeningHistory(1).firstOrNull()

  fun getBookSortTimestamps(): Map<String, BookSortTimestamps> = runCatching {
    query(
      """
      SELECT t.info_hash,
             COALESCE(p.max_updated, 0) AS last_played_at,
             t.added_at
      FROM torrents t
      LEFT JOIN (
        SELECT info_hash, MAX(updated_at) AS max_updated
        FROM playback_state
        WHERE updated_at > 0
        GROUP BY info_hash
      ) p ON p.info_hash = t.info_hash
      """.trimIndent(),
    ) { rs ->
      buildMap {
        while (rs.next()) {
          put(
            rs.getString(1),
            BookSortTimestamps(lastPlayedAt = rs.getLong(2), addedAt = rs.getLong(3)),
          )
        }
      }
    }
  }.getOrDefault(emptyMap())

  fun recordPlaybackHistory(infoHash: String, fileIndex: Int, fileName: String, positionMs: Long, durationMs: Long) {
    if (positionMs <= 0L && durationMs <= 0L) return
    runCatching {
      val now = System.currentTimeMillis()
      val updated = update(
        "UPDATE playback_history SET file_name = ?, position_ms = ?, duration_ms = ?, played_at = ? WHERE info_hash = ? AND file_index = ?",
        listOf(fileName, positionMs, durationMs, now, infoHash, fileIndex),
      )
      if (updated == 0) {
        update(
          "INSERT INTO playback_history(info_hash, file_index, file_name, position_ms, duration_ms, played_at) VALUES (?, ?, ?, ?, ?, ?)",
          listOf(infoHash, fileIndex, fileName, positionMs, durationMs, now),
        )
      }
    }
  }

  fun getOrganizedHistory(): Map<HistoryDateGroup, List<HistoryEntry>> = runCatching {
    val result = LinkedHashMap<HistoryDateGroup, MutableList<HistoryEntry>>()
    HistoryDateGroup.entries.forEach { result[it] = ArrayList() }
    val now = System.currentTimeMillis()
    val calNow = Calendar.getInstance().apply { timeInMillis = now }
    val calEntry = Calendar.getInstance()
    query(
      "SELECT h.id, h.info_hash, t.name, t.cover_url, h.file_index, h.file_name, h.position_ms, h.duration_ms, h.played_at " +
        "FROM playback_history h JOIN torrents t ON t.info_hash = h.info_hash ORDER BY h.played_at DESC LIMIT 120"
    ) { rs ->
      while (rs.next()) {
        val playedAt = rs.getLong(9)
        calEntry.timeInMillis = playedAt
        val isSameDay = calNow.get(Calendar.YEAR) == calEntry.get(Calendar.YEAR) &&
          calNow.get(Calendar.DAY_OF_YEAR) == calEntry.get(Calendar.DAY_OF_YEAR)
        val diffDays = (now - playedAt) / (24L * 60 * 60 * 1000)
        val group = when {
          isSameDay -> HistoryDateGroup.TODAY
          diffDays <= 1 || (calNow.get(Calendar.YEAR) == calEntry.get(Calendar.YEAR) &&
            calNow.get(Calendar.DAY_OF_YEAR) - calEntry.get(Calendar.DAY_OF_YEAR) == 1) -> HistoryDateGroup.YESTERDAY
          diffDays < 7 -> HistoryDateGroup.THIS_WEEK
          else -> HistoryDateGroup.EARLIER
        }
        result[group]!!.add(
          HistoryEntry(
            rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
            rs.getInt(5), rs.getString(6), rs.getLong(7), rs.getLong(8), playedAt,
          )
        )
      }
    }
    result.filterValues { it.isNotEmpty() }
  }.getOrDefault(emptyMap())

  fun deleteHistoryEntry(id: Long) { runCatching { update("DELETE FROM playback_history WHERE id = ?", listOf(id)) } }
  fun clearAllHistory() { runCatching { update("DELETE FROM playback_history") } }

  fun saveRecentSearch(query: String) {
    val clean = query.trim()
    if (clean.isBlank()) return
    runCatching { update("INSERT OR REPLACE INTO recent_searches(query, searched_at) VALUES (?, ?)", listOf(clean, System.currentTimeMillis())) }
  }

  fun getRecentSearches(limit: Int = 8): List<String> = runCatching {
    query("SELECT query FROM recent_searches ORDER BY searched_at DESC LIMIT ?", listOf(limit)) { rs ->
      buildList { while (rs.next()) add(rs.getString(1)) }
    }
  }.getOrDefault(emptyList())

  fun deleteRecentSearch(query: String) { runCatching { update("DELETE FROM recent_searches WHERE query = ?", listOf(query.trim())) } }
  fun clearRecentSearches() { runCatching { update("DELETE FROM recent_searches") } }

  fun addBookmark(bookmark: BookmarkEntry): Long = runCatching {
    synchronized(lock) {
      connection.prepareStatement(
        "INSERT INTO bookmarks(info_hash, file_index, chapter_title, position_ms, note, created_at) VALUES (?, ?, ?, ?, ?, ?)",
        java.sql.Statement.RETURN_GENERATED_KEYS,
      ).use { ps ->
        ps.setString(1, bookmark.infoHash)
        ps.setInt(2, bookmark.fileIndex)
        ps.setString(3, bookmark.chapterTitle)
        ps.setLong(4, bookmark.positionMs)
        ps.setString(5, bookmark.note)
        ps.setLong(6, bookmark.createdAt)
        ps.executeUpdate()
        ps.generatedKeys.use { keys -> if (keys.next()) keys.getLong(1) else -1L }
      }
    }
  }.getOrDefault(-1L)

  fun getBookmarks(infoHash: String): List<BookmarkEntry> = runCatching {
    query(
      "SELECT id, info_hash, file_index, chapter_title, position_ms, note, created_at FROM bookmarks WHERE info_hash = ? ORDER BY file_index ASC, position_ms ASC",
      listOf(infoHash),
    ) { rs ->
      buildList {
        while (rs.next()) {
          add(BookmarkEntry(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getString(4), rs.getLong(5), rs.getString(6), rs.getLong(7)))
        }
      }
    }
  }.getOrDefault(emptyList())

  fun deleteBookmark(id: Long) { runCatching { update("DELETE FROM bookmarks WHERE id = ?", listOf(id)) } }

  fun addToWishlist(book: WishlistBook) {
    runCatching {
      update(
        "INSERT OR REPLACE INTO wishlist_books(info_hash, title, author, cover_url, magnet_uri, added_at) VALUES (?, ?, ?, ?, ?, ?)",
        listOf(book.infoHash, book.title, book.author, book.coverUrl, book.magnetUri, book.addedAt),
      )
    }
  }

  fun getWishlist(): List<WishlistBook> = runCatching {
    query("SELECT info_hash, title, author, cover_url, magnet_uri, added_at FROM wishlist_books ORDER BY added_at DESC") { rs ->
      buildList {
        while (rs.next()) {
          add(WishlistBook(rs.getString(1), rs.getString(2), rs.getString(3) ?: "", rs.getString(4), rs.getString(5), rs.getLong(6)))
        }
      }
    }
  }.getOrDefault(emptyList())

  fun removeFromWishlist(infoHash: String) { runCatching { update("DELETE FROM wishlist_books WHERE info_hash = ?", listOf(infoHash)) } }

  fun saveDirectTracks(bookId: String, tracks: List<SavedDirectTrack>) {
    runCatching {
      inTransaction { conn ->
        conn.prepareStatement("DELETE FROM direct_audio_tracks WHERE book_id = ?").use { ps ->
          ps.setString(1, bookId)
          ps.executeUpdate()
        }
        conn.prepareStatement(
          "INSERT OR REPLACE INTO direct_audio_tracks(book_id, track_index, title, audio_url, size_bytes, downloaded_bytes, wanted) VALUES (?, ?, ?, ?, ?, ?, ?)"
        ).use { ps ->
          for (t in tracks) {
            ps.setString(1, bookId)
            ps.setInt(2, t.trackIndex)
            ps.setString(3, t.title)
            ps.setString(4, t.url)
            ps.setLong(5, t.sizeBytes)
            ps.setLong(6, t.downloadedBytes)
            ps.setInt(7, if (t.wanted) 1 else 0)
            ps.addBatch()
          }
          ps.executeBatch()
        }
      }
    }.onFailure { Log.e(TAG, "Error saving direct tracks for $bookId", it) }
  }

  fun getDirectTracks(bookId: String): List<SavedDirectTrack> = runCatching {
    query(
      "SELECT book_id, track_index, title, audio_url, size_bytes, downloaded_bytes, wanted FROM direct_audio_tracks WHERE book_id = ? ORDER BY track_index ASC",
      listOf(bookId),
    ) { rs ->
      buildList {
        while (rs.next()) {
          add(SavedDirectTrack(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getLong(5), rs.getLong(6), rs.getInt(7) != 0))
        }
      }
    }
  }.getOrDefault(emptyList())

  fun updateDirectTrackSize(bookId: String, trackIndex: Int, sizeBytes: Long) {
    runCatching { update("UPDATE direct_audio_tracks SET size_bytes = ? WHERE book_id = ? AND track_index = ?", listOf(sizeBytes, bookId, trackIndex)) }
  }

  fun updateDirectTrackProgress(bookId: String, trackIndex: Int, sizeBytes: Long, downloadedBytes: Long) {
    runCatching {
      if (sizeBytes > 0L) {
        update(
          "UPDATE direct_audio_tracks SET size_bytes = ?, downloaded_bytes = ? WHERE book_id = ? AND track_index = ?",
          listOf(sizeBytes, downloadedBytes, bookId, trackIndex),
        )
      } else {
        update(
          "UPDATE direct_audio_tracks SET downloaded_bytes = ? WHERE book_id = ? AND track_index = ?",
          listOf(downloadedBytes, bookId, trackIndex),
        )
      }
    }
  }

  fun saveDirectTrackWanted(bookId: String, trackIndex: Int, wanted: Boolean) {
    runCatching { update("UPDATE direct_audio_tracks SET wanted = ? WHERE book_id = ? AND track_index = ?", listOf(wanted, bookId, trackIndex)) }
  }

  override fun close() {
    synchronized(lock) { runCatching { connection.close() } }
  }

  companion object {
    private const val TAG = "AudioTorrentDB"
    private const val DATABASE_VERSION = 11
  }
}
