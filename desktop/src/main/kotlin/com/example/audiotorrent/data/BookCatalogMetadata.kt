package com.example.audiotorrent.data

import com.example.audiotorrent.data.backup.BackupCatalogMetaRecord
import com.example.audiotorrent.data.backup.normalizeBackupInfoHash
import com.example.audiotorrent.desktop.PortableJsonPrefs
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

class BookCatalogMetadata {
  private val preferences = PortableJsonPrefs("book_catalog_metadata")
  private val books = ConcurrentHashMap<String, Pair<String, CatalogBook>>()

  fun title(hash: String): String? = preferences.getString(hash, null)
  fun save(hash: String, title: String) {
    preferences.edit { putString(hash, title.take(1000)) }
  }

  fun speed(hash: String): Float = preferences.getFloat("$hash:speed", 1.0f).coerceIn(0.5f, 3.0f)
  fun saveSpeed(hash: String, speed: Float) {
    preferences.edit { putFloat("$hash:speed", speed.coerceIn(0.5f, 3.0f)) }
  }

  fun isScriptModeEnabled(hash: String): Boolean = preferences.getBoolean("$hash:scriptMode", false)
  fun setScriptModeEnabled(hash: String, enabled: Boolean) {
    preferences.edit { putBoolean("$hash:scriptMode", enabled) }
  }

  fun fileSortOrder(hash: String): FileSortOrder =
    preferences.getString("$hash:sortOrder", null)
      ?.let { runCatching { FileSortOrder.valueOf(it) }.getOrNull() }
      ?: FileSortOrder.TORRENT_ORDER

  fun saveFileSortOrder(hash: String, order: FileSortOrder) {
    preferences.edit { putString("$hash:sortOrder", order.name) }
  }

  fun book(hash: String): CatalogBook? = preferences.getString("$hash:book", null)?.let { json ->
    books[hash]?.takeIf { it.first == json }?.let { return it.second }
    runCatching {
      val value = JSONObject(json)
      val entries = value.getJSONArray("chapters")
      CatalogBook(
        providerId = value.getString("id"),
        title = value.getString("title"),
        author = value.getString("author"),
        textSourceUrl = value.optString("text").takeIf(String::isNotBlank),
        chapters = (0 until entries.length()).map {
          val chapter = entries.getJSONObject(it)
          CatalogChapter(chapter.getString("path"), chapter.getString("title"), chapter.getInt("index"))
        },
        language = value.optString("language", "English"),
        webSeeds = value.optJSONArray("webSeeds")?.let { seeds ->
          (0 until seeds.length()).map { seeds.getString(it) }
        }.orEmpty(),
      )
    }.getOrNull()?.also { books[hash] = json to it }
  }

  fun saveBook(hash: String, book: CatalogBook) {
    val json = JSONObject().put("id", book.providerId).put("title", book.title).put("author", book.author)
      .put("text", book.textSourceUrl.orEmpty()).put("language", book.language)
      .put("webSeeds", JSONArray(book.webSeeds))
      .put("chapters", JSONArray().apply {
        book.chapters.forEach { put(JSONObject().put("path", it.path).put("title", it.title).put("index", it.fileIndex)) }
      })
    preferences.edit {
      putString("$hash:book", json.toString())
      putString(hash, "${book.title} - ${book.author}")
    }
    books[hash] = json.toString() to book
  }

  fun remove(hash: String) {
    books.remove(hash)
    preferences.edit {
      remove(hash)
      remove("$hash:book")
      remove("$hash:speed")
      remove("$hash:scriptMode")
      remove("$hash:sortOrder")
    }
  }

  fun exportAll(knownHashes: Set<String>): List<BackupCatalogMetaRecord> {
    val hashes = LinkedHashSet<String>()
    knownHashes.forEach { normalizeBackupInfoHash(it)?.let(hashes::add) }
    preferences.keys().forEach { key ->
      val base = when {
        key.endsWith(":book") -> key.removeSuffix(":book")
        key.endsWith(":speed") -> key.removeSuffix(":speed")
        key.endsWith(":scriptMode") -> key.removeSuffix(":scriptMode")
        key.endsWith(":sortOrder") -> key.removeSuffix(":sortOrder")
        else -> key
      }
      normalizeBackupInfoHash(base)?.let(hashes::add)
    }
    return hashes.mapNotNull { hash ->
      val title = preferences.getString(hash, null)
      val bookJson = preferences.getString("$hash:book", null)
      val hasSpeed = preferences.contains("$hash:speed")
      val hasScript = preferences.contains("$hash:scriptMode")
      val sortOrder = preferences.getString("$hash:sortOrder", null)
      if (title == null && bookJson == null && !hasSpeed && !hasScript && sortOrder == null) null
      else BackupCatalogMetaRecord(
        infoHash = hash,
        title = title,
        catalogBookJson = bookJson,
        speed = if (hasSpeed) preferences.getFloat("$hash:speed", 1.0f).coerceIn(0.5f, 3.0f) else null,
        scriptMode = if (hasScript) preferences.getBoolean("$hash:scriptMode", false) else null,
        sortOrder = sortOrder,
      )
    }
  }

  fun applyBackupRecord(record: BackupCatalogMetaRecord) {
    val hash = record.infoHash
    preferences.edit {
      record.title?.takeIf { it.isNotBlank() }?.let { putString(hash, it.take(1000)) }
      record.catalogBookJson?.takeIf { it.isNotBlank() }?.let { putString("$hash:book", it) }
      record.speed?.let { putFloat("$hash:speed", it.coerceIn(0.5f, 3.0f)) }
      record.scriptMode?.let { putBoolean("$hash:scriptMode", it) }
      record.sortOrder?.let { raw ->
        runCatching { FileSortOrder.valueOf(raw) }.getOrNull()?.let { order ->
          putString("$hash:sortOrder", order.name)
        }
      }
    }
    if (!record.catalogBookJson.isNullOrBlank()) {
      books.remove(hash)
    }
  }
}
