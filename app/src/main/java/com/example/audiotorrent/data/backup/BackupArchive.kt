package com.example.audiotorrent.data.backup

import com.example.audiotorrent.data.lyrics.TextSyncSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Streaming `.atbackup` v1 ZIP reader/writer with explicit `org.json` serialization (R8-safe),
 * Zip-Slip & duplicate-entry rejection, URL/enum validation, and bounded decompression caps.
 * Zero `android.*` dependencies.
 */
object BackupArchive {
  const val FORMAT_ID = "audiotorrent-backup"
  const val FORMAT_VERSION = 1
  const val FILE_EXTENSION = ".atbackup"

  const val ENTRY_MANIFEST = "manifest.json"
  const val ENTRY_LIBRARY = "library.json"
  const val ENTRY_PROGRESS = "progress.json"
  const val ENTRY_BOOKMARKS = "bookmarks.json"
  const val ENTRY_WISHLIST = "wishlist.json"
  const val ENTRY_SEARCHES = "searches.json"
  const val ENTRY_READALONG_BOOKS = "readalong_books.json"
  const val ENTRY_READALONG_SYNC = "readalong_sync.json"
  const val ENTRY_PREFERENCES = "preferences.json"

  const val MAX_ENTRIES = 10_000
  const val MAX_JSON_ENTRY_BYTES = 64L * 1024L * 1024L
  const val MAX_IMAGE_ENTRY_BYTES = 10L * 1024L * 1024L
  const val MAX_TORRENT_ENTRY_BYTES = 16L * 1024L * 1024L
  const val MAX_TOTAL_UNCOMPRESSED_BYTES = 256L * 1024L * 1024L

  private const val PEEK_MAX_ENTRIES = 64
  private const val PEEK_MAX_MANIFEST_BYTES = 2L * 1024L * 1024L
  private val DRIVE_PREFIX_REGEX = Regex("^[a-zA-Z]:")
  private val TORRENT_ENTRY_REGEX = Regex("^torrents/([0-9a-f]{40})\\.torrent$")

  fun defaultFileName(dateTimeStamp: String): String {
    val safe = dateTimeStamp.trim()
      .replace(':', '-')
      .replace('/', '-')
      .replace('\\', '-')
      .replace(Regex("\\s+"), "_")
      .ifBlank { "export" }
    return "AudioTorrent-backup-$safe$FILE_EXTENSION"
  }

  fun sectionForEntry(entryName: String): BackupSection? = when (entryName) {
    ENTRY_LIBRARY -> BackupSection.LIBRARY
    ENTRY_PROGRESS -> BackupSection.PROGRESS
    ENTRY_BOOKMARKS -> BackupSection.BOOKMARKS
    ENTRY_WISHLIST -> BackupSection.WISHLIST
    ENTRY_SEARCHES -> BackupSection.SEARCHES
    ENTRY_READALONG_BOOKS -> BackupSection.READ_ALONG_BOOKS
    ENTRY_READALONG_SYNC -> BackupSection.READ_ALONG_SYNC
    ENTRY_PREFERENCES -> BackupSection.PREFERENCES
    else -> null
  }

  /**
   * Validates a relative ZIP entry path strictly against Zip-Slip, absolute paths,
   * backslashes, Windows drive letters, and control characters.
   */
  fun validateEntryPath(rawName: String): String {
    if (rawName.isBlank()) throw IOException("Archive contains an empty entry path.")
    if (rawName.any { it.code < 0x20 }) throw IOException("Archive entry path contains invalid control characters.")
    if (rawName.startsWith('/') || rawName.startsWith('\\') || rawName.contains('\\')) {
      throw IOException("Archive entry path is not portable: $rawName")
    }
    if (DRIVE_PREFIX_REGEX.containsMatchIn(rawName)) {
      throw IOException("Archive entry path contains a drive prefix: $rawName")
    }
    val segments = rawName.split('/')
    if (segments.any { it == ".." || it == "." || it.isEmpty() }) {
      throw IOException("Archive entry path escapes root: $rawName")
    }
    return rawName
  }

  /**
   * Lightweight bounded check confirming an incoming stream is an AudioTorrent `.atbackup` v1 archive.
   */
  fun isBackupArchive(input: InputStream): Boolean = runCatching {
    ZipInputStream(input).use { zip ->
      var count = 0
      while (count < PEEK_MAX_ENTRIES) {
        val entry = zip.nextEntry ?: break
        count++
        if (entry.isDirectory) {
          zip.closeEntry()
          continue
        }
        val name = validateEntryPath(entry.name)
        if (name == ENTRY_MANIFEST) {
          val bytes = readBoundedBytes(zip, PEEK_MAX_MANIFEST_BYTES)
          val json = JSONObject(String(bytes, Charsets.UTF_8))
          return json.optNullableString("format") == FORMAT_ID &&
            json.optInt("formatVersion", -1) == FORMAT_VERSION
        }
        zip.closeEntry()
      }
      false
    }
  }.getOrDefault(false)

  fun writeArchive(payload: BackupPayload, output: OutputStream): List<String> {
    val warnings = ArrayList<String>(payload.warnings)
    val selected = payload.manifest.selectedSections
    val writtenEntries = HashSet<String>()
    var totalUncompressed = 0L

    fun reserveBytes(added: Long) {
      totalUncompressed += added
      if (totalUncompressed > MAX_TOTAL_UNCOMPRESSED_BYTES) {
        throw IOException(
          "This backup exceeds the 256 MB uncompressed size limit. Try exporting fewer books or unchecking Read-Along Text & Images."
        )
      }
    }

    ZipOutputStream(output.buffered()).use { zip ->
      fun writeJson(name: String, json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size.toLong() > MAX_JSON_ENTRY_BYTES) {
          throw IOException("Backup section '$name' exceeds the 64 MB maximum entry size.")
        }
        reserveBytes(bytes.size.toLong())
        writeBytesEntry(zip, name, bytes, writtenEntries)
      }

      writeJson(ENTRY_MANIFEST, encodeManifest(payload.manifest))

      if (BackupSection.LIBRARY in selected &&
        (payload.torrents.isNotEmpty() || payload.directTracks.isNotEmpty() || payload.catalogMeta.isNotEmpty())
      ) {
        writeJson(ENTRY_LIBRARY, encodeLibrary(payload.torrents, payload.directTracks, payload.catalogMeta))
        payload.torrents.forEach { torrent ->
          val blob = torrent.torrentBytes
          val hash = normalizeBackupInfoHash(torrent.infoHash)
          if (blob != null && blob.isNotEmpty() && hash != null && !hash.startsWith("http:")) {
            if (blob.size.toLong() <= MAX_TORRENT_ENTRY_BYTES) {
              reserveBytes(blob.size.toLong())
              writeBytesEntry(zip, "torrents/$hash.torrent", blob, writtenEntries)
            } else {
              warnings += "Skipped oversized .torrent blob for '${torrent.name}'."
            }
          }
        }
      }

      if (BackupSection.PROGRESS in selected &&
        (payload.playbackStates.isNotEmpty() || payload.history.isNotEmpty())
      ) {
        writeJson(ENTRY_PROGRESS, encodeProgress(payload.playbackStates, payload.history))
      }

      if (BackupSection.BOOKMARKS in selected && payload.bookmarks.isNotEmpty()) {
        writeJson(ENTRY_BOOKMARKS, encodeBookmarks(payload.bookmarks))
      }

      if (BackupSection.WISHLIST in selected && payload.wishlist.isNotEmpty()) {
        writeJson(ENTRY_WISHLIST, encodeWishlist(payload.wishlist))
      }

      if (BackupSection.SEARCHES in selected && payload.searches.isNotEmpty()) {
        writeJson(ENTRY_SEARCHES, encodeSearches(payload.searches))
      }

      if (BackupSection.READ_ALONG_BOOKS in selected && payload.readAlongBooks.isNotEmpty()) {
        val validImages = ArrayList<BackupReadAlongImageRecord>(payload.readAlongImages.size)
        var missingImages = 0
        payload.readAlongImages.forEach { img ->
          val archivePath = img.archivePath.takeIf { it.isNotBlank() } ?: return@forEach
          val safePath = runCatching { validateEntryPath(archivePath) }.getOrNull() ?: return@forEach
          val diskFile = img.localFilePath?.let(::File)
          if (diskFile != null && diskFile.isFile) {
            val size = diskFile.length()
            if (size in 1..MAX_IMAGE_ENTRY_BYTES) {
              if (writtenEntries.add(safePath)) {
                reserveBytes(size)
                zip.putNextEntry(ZipEntry(safePath))
                diskFile.inputStream().buffered().use { it.copyTo(zip) }
                zip.closeEntry()
              }
              validImages += img.copy(archivePath = safePath)
            } else {
              missingImages++
            }
          } else {
            missingImages++
          }
        }
        if (missingImages > 0) {
          warnings += "$missingImages embedded image${if (missingImages == 1) "" else "s"} could not be read from disk and were skipped."
        }
        writeJson(
          ENTRY_READALONG_BOOKS,
          encodeReadAlongBooks(payload.readAlongBooks, payload.readAlongChapters, validImages, payload.readAlongTrackLinks),
        )
      }

      if (BackupSection.READ_ALONG_SYNC in selected &&
        (payload.readAlongTracks.isNotEmpty() || payload.readAlongTimings.isNotEmpty() ||
          payload.readAlongWindows.isNotEmpty() || payload.scriptBooks.isNotEmpty())
      ) {
        writeJson(
          ENTRY_READALONG_SYNC,
          encodeReadAlongSync(
            payload.readAlongTracks,
            payload.readAlongTimings,
            payload.readAlongWindows,
            payload.scriptBooks,
            payload.scriptChapters,
          ),
        )
      }

      if (BackupSection.PREFERENCES in selected && payload.preferences != null) {
        writeJson(ENTRY_PREFERENCES, encodePreferences(payload.preferences))
      }
    }
    return warnings
  }

  fun inspectArchive(input: InputStream): Result<Pair<BackupManifest, Set<BackupSection>>> = runCatching {
    var manifest: BackupManifest? = null
    val presentSections = LinkedHashSet<BackupSection>()
    val seenTopLevel = HashSet<String>()
    var entryCount = 0
    var totalBytes = 0L

    ZipInputStream(input.buffered()).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        entryCount++
        if (entryCount > MAX_ENTRIES) {
          throw IOException("Backup archive exceeds the maximum allowed entry count ($MAX_ENTRIES).")
        }
        if (entry.isDirectory) {
          zip.closeEntry()
          continue
        }
        val name = validateEntryPath(entry.name)
        if (name == ENTRY_MANIFEST || sectionForEntry(name) != null) {
          if (!seenTopLevel.add(name)) {
            throw IOException("Backup archive contains a duplicate '$name' entry.")
          }
        }
        when {
          name == ENTRY_MANIFEST -> {
            val bytes = readBoundedBytes(zip, MAX_JSON_ENTRY_BYTES)
            totalBytes += bytes.size
            if (totalBytes > MAX_TOTAL_UNCOMPRESSED_BYTES) {
              throw IOException("Backup archive exceeds the maximum uncompressed size.")
            }
            manifest = decodeManifest(JSONObject(String(bytes, Charsets.UTF_8)))
          }
          else -> {
            sectionForEntry(name)?.let { presentSections += it }
            zip.closeEntry()
            continue
          }
        }
        zip.closeEntry()
      }
    }

    val parsedManifest = manifest ?: throw IOException("This file is not a valid AudioTorrent backup (missing manifest.json).")
    val rawSections = parsedManifest.selectedSections.intersect(presentSections)
      .ifEmpty { presentSections }
    // Drop 0-count non-preference sections (including legacy v0.9.0 exports that wrote empty JSON files).
    val filteredSections = rawSections.filterTo(LinkedHashSet()) { section ->
      section == BackupSection.PREFERENCES ||
        !parsedManifest.counts.containsKey(section) ||
        (parsedManifest.counts[section] ?: 0) > 0
    }
    parsedManifest to filteredSections
  }

  fun readArchiveForImport(
    input: InputStream,
    selectedSections: Set<BackupSection>,
    stagingDir: File,
  ): Result<BackupPayload> = runCatching {
    val warnings = ArrayList<String>()
    var manifest: BackupManifest? = null
    var torrents: List<BackupTorrentRecord> = emptyList()
    var directTracks: List<BackupDirectTrackRecord> = emptyList()
    var catalogMeta: List<BackupCatalogMetaRecord> = emptyList()
    val torrentBlobs = LinkedHashMap<String, ByteArray>()
    var playbackStates: List<BackupPlaybackStateRecord> = emptyList()
    var history: List<BackupHistoryRecord> = emptyList()
    var bookmarks: List<BackupBookmarkRecord> = emptyList()
    var wishlist: List<BackupWishlistRecord> = emptyList()
    var searches: List<BackupSearchRecord> = emptyList()
    var readAlongBooks: List<BackupReadAlongBookRecord> = emptyList()
    var readAlongChapters: List<BackupReadAlongChapterRecord> = emptyList()
    var readAlongImages: List<BackupReadAlongImageRecord> = emptyList()
    var readAlongTrackLinks: List<BackupReadAlongTrackRecord> = emptyList()
    var readAlongTracks: List<BackupReadAlongTrackRecord> = emptyList()
    var readAlongTimings: List<BackupReadAlongTimingRecord> = emptyList()
    var readAlongWindows: List<BackupReadAlongWindowRecord> = emptyList()
    var scriptBooks: List<BackupReadAlongBookRecord> = emptyList()
    var scriptChapters: List<BackupReadAlongChapterRecord> = emptyList()
    var preferences: BackupPreferencesRecord? = null

    val stagedImages = HashMap<String, File>()
    val stagingCanonical = if (BackupSection.READ_ALONG_BOOKS in selectedSections) {
      stagingDir.mkdirs()
      stagingDir.canonicalPath
    } else {
      null
    }

    val seenTopLevel = HashSet<String>()
    var entryCount = 0
    var totalBytes = 0L

    ZipInputStream(input.buffered()).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        entryCount++
        if (entryCount > MAX_ENTRIES) {
          throw IOException("Backup archive exceeds the maximum allowed entry count ($MAX_ENTRIES).")
        }
        if (entry.isDirectory) {
          zip.closeEntry()
          continue
        }
        val name = validateEntryPath(entry.name)
        if (name == ENTRY_MANIFEST || sectionForEntry(name) != null) {
          if (!seenTopLevel.add(name)) {
            throw IOException("Backup archive contains a duplicate '$name' entry.")
          }
        }
        when {
          name == ENTRY_MANIFEST -> {
            val bytes = readBoundedBytes(zip, MAX_JSON_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, bytes.size.toLong())
            manifest = decodeManifest(JSONObject(String(bytes, Charsets.UTF_8)))
          }
          name == ENTRY_LIBRARY && BackupSection.LIBRARY in selectedSections -> {
            val bytes = readBoundedBytes(zip, MAX_JSON_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, bytes.size.toLong())
            val parsed = decodeLibrary(JSONObject(String(bytes, Charsets.UTF_8)), warnings)
            torrents = parsed.first
            directTracks = parsed.second
            catalogMeta = parsed.third
          }
          BackupSection.LIBRARY in selectedSections && TORRENT_ENTRY_REGEX.matches(name) -> {
            val hash = TORRENT_ENTRY_REGEX.matchEntire(name)!!.groupValues[1]
            val bytes = readBoundedBytes(zip, MAX_TORRENT_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, bytes.size.toLong())
            torrentBlobs[hash] = bytes
          }
          name == ENTRY_PROGRESS && BackupSection.PROGRESS in selectedSections -> {
            val bytes = readBoundedBytes(zip, MAX_JSON_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, bytes.size.toLong())
            val parsed = decodeProgress(JSONObject(String(bytes, Charsets.UTF_8)), warnings)
            playbackStates = parsed.first
            history = parsed.second
          }
          name == ENTRY_BOOKMARKS && BackupSection.BOOKMARKS in selectedSections -> {
            val bytes = readBoundedBytes(zip, MAX_JSON_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, bytes.size.toLong())
            bookmarks = decodeBookmarks(JSONObject(String(bytes, Charsets.UTF_8)), warnings)
          }
          name == ENTRY_WISHLIST && BackupSection.WISHLIST in selectedSections -> {
            val bytes = readBoundedBytes(zip, MAX_JSON_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, bytes.size.toLong())
            wishlist = decodeWishlist(JSONObject(String(bytes, Charsets.UTF_8)), warnings)
          }
          name == ENTRY_SEARCHES && BackupSection.SEARCHES in selectedSections -> {
            val bytes = readBoundedBytes(zip, MAX_JSON_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, bytes.size.toLong())
            searches = decodeSearches(JSONObject(String(bytes, Charsets.UTF_8)))
          }
          name == ENTRY_READALONG_BOOKS && BackupSection.READ_ALONG_BOOKS in selectedSections -> {
            val bytes = readBoundedBytes(zip, MAX_JSON_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, bytes.size.toLong())
            val parsed = decodeReadAlongBooks(JSONObject(String(bytes, Charsets.UTF_8)), warnings)
            readAlongBooks = parsed.books
            readAlongChapters = parsed.chapters
            readAlongImages = parsed.images
            readAlongTrackLinks = parsed.trackLinks
          }
          BackupSection.READ_ALONG_BOOKS in selectedSections && name.startsWith("images/") && stagingCanonical != null -> {
            val targetFile = File(stagingDir, name)
            val targetCanonical = targetFile.canonicalPath
            if (!targetCanonical.startsWith(stagingCanonical + File.separator)) {
              throw IOException("Backup image entry escapes staging directory: $name")
            }
            targetFile.parentFile?.mkdirs()
            val written = copyBoundedToFile(zip, targetFile, MAX_IMAGE_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, written)
            stagedImages[name] = targetFile
          }
          name == ENTRY_READALONG_SYNC && BackupSection.READ_ALONG_SYNC in selectedSections -> {
            val bytes = readBoundedBytes(zip, MAX_JSON_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, bytes.size.toLong())
            val parsed = decodeReadAlongSync(JSONObject(String(bytes, Charsets.UTF_8)), warnings)
            readAlongTracks = parsed.tracks
            readAlongTimings = parsed.timings
            readAlongWindows = parsed.windows
            scriptBooks = parsed.scriptBooks
            scriptChapters = parsed.scriptChapters
          }
          name == ENTRY_PREFERENCES && BackupSection.PREFERENCES in selectedSections -> {
            val bytes = readBoundedBytes(zip, MAX_JSON_ENTRY_BYTES)
            totalBytes = checkTotalCap(totalBytes, bytes.size.toLong())
            preferences = decodePreferences(JSONObject(String(bytes, Charsets.UTF_8)))
          }
        }
        zip.closeEntry()
      }
    }

    val parsedManifest = manifest ?: throw IOException("This file is not a valid AudioTorrent backup (missing manifest.json).")
    val mergedTorrents = torrents.map { t ->
      val blob = torrentBlobs[t.infoHash]
      if (blob != null) t.copy(torrentBytes = blob) else t
    }
    val attachedImages = readAlongImages.map { img ->
      val staged = stagedImages[img.archivePath]
      if (staged != null && staged.isFile) img.copy(localFilePath = staged.absolutePath) else img
    }

    BackupPayload(
      manifest = parsedManifest,
      torrents = mergedTorrents,
      directTracks = directTracks,
      catalogMeta = catalogMeta,
      playbackStates = playbackStates,
      history = history,
      bookmarks = bookmarks,
      wishlist = wishlist,
      searches = searches,
      readAlongBooks = readAlongBooks,
      readAlongChapters = readAlongChapters,
      readAlongImages = attachedImages,
      readAlongTrackLinks = readAlongTrackLinks,
      readAlongTracks = readAlongTracks,
      readAlongTimings = readAlongTimings,
      readAlongWindows = readAlongWindows,
      scriptBooks = scriptBooks,
      scriptChapters = scriptChapters,
      preferences = preferences,
      warnings = warnings,
    )
  }

  private fun writeBytesEntry(zip: ZipOutputStream, name: String, bytes: ByteArray, written: MutableSet<String>) {
    val safe = validateEntryPath(name)
    if (!written.add(safe)) return
    zip.putNextEntry(ZipEntry(safe))
    zip.write(bytes)
    zip.closeEntry()
  }

  private fun checkTotalCap(currentTotal: Long, added: Long): Long {
    val next = currentTotal + added
    if (next > MAX_TOTAL_UNCOMPRESSED_BYTES) {
      throw IOException("Backup archive exceeds the maximum uncompressed size (256 MB).")
    }
    return next
  }

  private fun readBoundedBytes(input: InputStream, maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
      val read = input.read(buf)
      if (read <= 0) break
      total += read
      if (total > maxBytes) {
        throw IOException("Backup entry exceeds maximum allowed size ($maxBytes bytes).")
      }
      out.write(buf, 0, read)
    }
    return out.toByteArray()
  }

  private fun copyBoundedToFile(input: InputStream, target: File, maxBytes: Long): Long {
    val buf = ByteArray(16 * 1024)
    var total = 0L
    FileOutputStream(target).buffered().use { out ->
      while (true) {
        val read = input.read(buf)
        if (read <= 0) break
        total += read
        if (total > maxBytes) {
          target.delete()
          throw IOException("Backup image exceeds maximum allowed size ($maxBytes bytes).")
        }
        out.write(buf, 0, read)
      }
    }
    return total
  }

  // -----------------------------------------------------------------------------------------------
  // JSON Encoders (explicit org.json, zero reflection)
  // -----------------------------------------------------------------------------------------------

  private fun encodeManifest(m: BackupManifest): JSONObject = JSONObject().apply {
    put("format", FORMAT_ID)
    put("formatVersion", m.formatVersion)
    put("appVersion", m.appVersion)
    put("platform", m.platform.wireName)
    put("createdAt", m.createdAt)
    put("selectedSections", JSONArray().apply { m.selectedSections.forEach { put(it.key) } })
    put("counts", JSONObject().apply { m.counts.forEach { (section, count) -> put(section.key, count) } })
    put("bookSummaries", JSONArray().apply {
      m.bookSummaries.forEach { b ->
        put(JSONObject().apply {
          put("infoHash", b.infoHash)
          put("title", b.title)
          put("isDirectHttp", b.isDirectHttp)
          put("hasReadAlong", b.hasReadAlong)
          put("hasScript", b.hasScript)
          b.stats?.let { s ->
            put("stats", JSONObject().apply {
              put("progressCount", s.progressCount)
              put("bookmarkCount", s.bookmarkCount)
              put("readAlongBookCount", s.readAlongBookCount)
              put("readAlongSyncCount", s.readAlongSyncCount)
              put("hasScript", s.hasScript)
            })
          }
        })
      }
    })
  }

  private fun encodeLibrary(
    torrents: List<BackupTorrentRecord>,
    directTracks: List<BackupDirectTrackRecord>,
    catalogMeta: List<BackupCatalogMetaRecord>,
  ): JSONObject = JSONObject().apply {
    put("torrents", JSONArray().apply {
      torrents.forEach { t ->
        put(JSONObject().apply {
          put("infoHash", t.infoHash)
          put("name", t.name)
          put("addedAt", t.addedAt)
          putNullable("magnetUri", t.magnetUri)
          putNullable("coverUrl", t.coverUrl)
          put("hasTorrentBlob", t.torrentBytes != null && t.torrentBytes.isNotEmpty())
        })
      }
    })
    put("directTracks", JSONArray().apply {
      directTracks.forEach { d ->
        put(JSONObject().apply {
          put("bookId", d.bookId)
          put("trackIndex", d.trackIndex)
          put("title", d.title)
          put("audioUrl", d.audioUrl)
          put("sizeBytes", d.sizeBytes)
        })
      }
    })
    put("catalogMeta", JSONArray().apply {
      catalogMeta.forEach { c ->
        put(JSONObject().apply {
          put("infoHash", c.infoHash)
          putNullable("title", c.title)
          putNullable("catalogBookJson", c.catalogBookJson)
          putNullable("speed", c.speed?.toDouble())
          putNullable("scriptMode", c.scriptMode)
          putNullable("sortOrder", c.sortOrder)
        })
      }
    })
  }

  private fun encodeProgress(
    states: List<BackupPlaybackStateRecord>,
    history: List<BackupHistoryRecord>,
  ): JSONObject = JSONObject().apply {
    put("playbackState", JSONArray().apply {
      states.forEach { s ->
        put(JSONObject().apply {
          put("infoHash", s.infoHash)
          put("fileIndex", s.fileIndex)
          put("positionMs", s.positionMs)
          put("durationMs", s.durationMs)
          put("updatedAt", s.updatedAt)
          put("completed", s.completed)
        })
      }
    })
    put("playbackHistory", JSONArray().apply {
      history.forEach { h ->
        put(JSONObject().apply {
          put("infoHash", h.infoHash)
          put("fileIndex", h.fileIndex)
          put("fileName", h.fileName)
          put("positionMs", h.positionMs)
          put("durationMs", h.durationMs)
          put("playedAt", h.playedAt)
        })
      }
    })
  }

  private fun encodeBookmarks(bookmarks: List<BackupBookmarkRecord>): JSONObject = JSONObject().apply {
    put("bookmarks", JSONArray().apply {
      bookmarks.forEach { b ->
        put(JSONObject().apply {
          put("infoHash", b.infoHash)
          put("fileIndex", b.fileIndex)
          put("chapterTitle", b.chapterTitle)
          put("positionMs", b.positionMs)
          putNullable("note", b.note)
          put("createdAt", b.createdAt)
        })
      }
    })
  }

  private fun encodeWishlist(items: List<BackupWishlistRecord>): JSONObject = JSONObject().apply {
    put("wishlist", JSONArray().apply {
      items.forEach { w ->
        put(JSONObject().apply {
          put("infoHash", w.infoHash)
          put("title", w.title)
          put("author", w.author)
          putNullable("coverUrl", w.coverUrl)
          put("magnetUri", w.magnetUri)
          put("addedAt", w.addedAt)
        })
      }
    })
  }

  private fun encodeSearches(items: List<BackupSearchRecord>): JSONObject = JSONObject().apply {
    put("searches", JSONArray().apply {
      items.forEach { s ->
        put(JSONObject().apply {
          put("query", s.query)
          put("searchedAt", s.searchedAt)
        })
      }
    })
  }

  private fun encodeReadAlongBookArray(books: List<BackupReadAlongBookRecord>): JSONArray = JSONArray().apply {
    books.forEach { b ->
      put(JSONObject().apply {
        put("id", b.id)
        put("infoHash", b.infoHash)
        put("title", b.title)
        putNullable("author", b.author)
        putNullable("isbn", b.isbn)
        put("fileName", b.fileName)
        put("source", b.source)
      })
    }
  }

  private fun encodeReadAlongChapterArray(chapters: List<BackupReadAlongChapterRecord>): JSONArray = JSONArray().apply {
    chapters.forEach { c ->
      put(JSONObject().apply {
        put("bookId", c.bookId)
        put("chapterIndex", c.chapterIndex)
        put("chapterId", c.chapterId)
        put("href", c.href)
        put("title", c.title)
        put("content", c.content)
        put("wordCount", c.wordCount)
      })
    }
  }

  private fun encodeReadAlongTrackArray(tracks: List<BackupReadAlongTrackRecord>): JSONArray = JSONArray().apply {
    tracks.forEach { t ->
      put(JSONObject().apply {
        put("infoHash", t.infoHash)
        put("fileIndex", t.fileIndex)
        put("bookId", t.bookId)
        put("offsetMs", t.offsetMs)
        putNullable("chapterHint", t.chapterHint)
      })
    }
  }

  private fun encodeReadAlongBooks(
    books: List<BackupReadAlongBookRecord>,
    chapters: List<BackupReadAlongChapterRecord>,
    images: List<BackupReadAlongImageRecord>,
    trackLinks: List<BackupReadAlongTrackRecord>,
  ): JSONObject = JSONObject().apply {
    put("books", encodeReadAlongBookArray(books))
    put("chapters", encodeReadAlongChapterArray(chapters))
    put("images", JSONArray().apply {
      images.forEach { img ->
        put(JSONObject().apply {
          put("bookId", img.bookId)
          put("chapterIndex", img.chapterIndex)
          put("imageOrder", img.imageOrder)
          put("imageId", img.imageId)
          put("charOffset", img.charOffset)
          put("altText", img.altText)
          put("archivePath", img.archivePath)
          put("width", img.width)
          put("height", img.height)
        })
      }
    })
    if (trackLinks.isNotEmpty()) {
      put("trackLinks", encodeReadAlongTrackArray(trackLinks))
    }
  }

  private fun encodeReadAlongSync(
    tracks: List<BackupReadAlongTrackRecord>,
    timings: List<BackupReadAlongTimingRecord>,
    windows: List<BackupReadAlongWindowRecord>,
    scriptBooks: List<BackupReadAlongBookRecord>,
    scriptChapters: List<BackupReadAlongChapterRecord>,
  ): JSONObject = JSONObject().apply {
    put("tracks", encodeReadAlongTrackArray(tracks))
    put("timings", JSONArray().apply {
      timings.forEach { t ->
        put(JSONObject().apply {
          put("infoHash", t.infoHash)
          put("fileIndex", t.fileIndex)
          put("bookId", t.bookId)
          put("sentenceId", t.sentenceId)
          put("startMs", t.startMs)
          put("endMs", t.endMs)
          put("text", t.text)
        })
      }
    })
    put("windows", JSONArray().apply {
      windows.forEach { w ->
        put(JSONObject().apply {
          put("infoHash", w.infoHash)
          put("fileIndex", w.fileIndex)
          put("bookId", w.bookId)
          put("startMs", w.startMs)
          put("endMs", w.endMs)
        })
      }
    })
    if (scriptBooks.isNotEmpty()) {
      put("scriptBooks", encodeReadAlongBookArray(scriptBooks))
    }
    if (scriptChapters.isNotEmpty()) {
      put("scriptChapters", encodeReadAlongChapterArray(scriptChapters))
    }
  }

  private fun encodePreferences(p: BackupPreferencesRecord): JSONObject = JSONObject().apply {
    putNullable("textSizeSp", p.textSizeSp)
    putNullable("themeMode", p.themeMode)
    putNullable("lightTheme", p.lightTheme)
    putNullable("darkTheme", p.darkTheme)
    putNullable("themeAccent", p.themeAccent)
    putNullable("oledPureBlack", p.oledPureBlack)
    putNullable("textContrast", p.textContrast)
    putNullable("fontFamily", p.fontFamily)
    putNullable("lineSpacing", p.lineSpacing)
    putNullable("keepScreenOn", p.keepScreenOn)
    putNullable("syncMode", p.syncMode)
    putNullable("speechModelTier", p.speechModelTier)
    putNullable("homeDiscoverySource", p.homeDiscoverySource)
  }

  // -----------------------------------------------------------------------------------------------
  // JSON Decoders (null-safe across Android org.json & JVM org.json, strict URL/enum/bounds checks)
  // -----------------------------------------------------------------------------------------------

  private fun decodeManifest(json: JSONObject): BackupManifest {
    val format = json.optNullableString("format")
    if (format != FORMAT_ID) {
      throw IOException("Unsupported backup file format: ${format ?: "unknown"}.")
    }
    val version = json.optInt("formatVersion", -1)
    if (version != FORMAT_VERSION) {
      throw IOException("Unsupported backup version $version. Please update AudioTorrent to open this backup.")
    }
    val selected = LinkedHashSet<BackupSection>()
    json.optJSONArray("selectedSections")?.let { arr ->
      for (i in 0 until arr.length()) {
        BackupSection.fromKey(arr.optString(i, ""))?.let { selected += it }
      }
    }
    val counts = LinkedHashMap<BackupSection, Int>()
    json.optJSONObject("counts")?.let { obj ->
      BackupSection.entries.forEach { section ->
        if (obj.has(section.key) && !obj.isNull(section.key)) {
          counts[section] = obj.optInt(section.key, 0).coerceAtLeast(0)
        }
      }
    }
    val summaries = ArrayList<BackupBookSummary>()
    json.optJSONArray("bookSummaries")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val hash = normalizeBackupInfoHash(obj.optNullableString("infoHash")) ?: continue
        val statsObj = obj.optJSONObject("stats")
        val stats = statsObj?.let { s ->
          BackupBookStats(
            progressCount = s.optInt("progressCount", 0).coerceAtLeast(0),
            bookmarkCount = s.optInt("bookmarkCount", 0).coerceAtLeast(0),
            readAlongBookCount = s.optInt("readAlongBookCount", 0).coerceAtLeast(0),
            readAlongSyncCount = s.optInt("readAlongSyncCount", 0).coerceAtLeast(0),
            hasScript = s.optBoolean("hasScript", false),
          )
        }
        summaries += BackupBookSummary(
          infoHash = hash,
          title = obj.optNullableString("title").orEmpty().ifBlank { hash.take(12) },
          isDirectHttp = obj.optBoolean("isDirectHttp", hash.startsWith("http:")),
          hasReadAlong = obj.optBoolean("hasReadAlong", false),
          hasScript = obj.optBoolean("hasScript", stats?.hasScript ?: false),
          stats = stats,
        )
      }
    }
    return BackupManifest(
      formatVersion = version,
      appVersion = json.optNullableString("appVersion").orEmpty().ifBlank { "unknown" },
      platform = BackupPlatform.fromWire(json.optNullableString("platform")),
      createdAt = json.optLong("createdAt", 0L).coerceAtLeast(0L),
      selectedSections = selected,
      counts = counts,
      bookSummaries = summaries,
    )
  }

  private fun decodeLibrary(
    json: JSONObject,
    warnings: MutableList<String>,
  ): Triple<List<BackupTorrentRecord>, List<BackupDirectTrackRecord>, List<BackupCatalogMetaRecord>> {
    val torrents = ArrayList<BackupTorrentRecord>()
    json.optJSONArray("torrents")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val hash = normalizeBackupInfoHash(obj.optNullableString("infoHash"))
        if (hash == null) {
          warnings += "Skipped a library entry with an invalid book identifier."
          continue
        }
        val rawMagnet = obj.optNullableString("magnetUri")?.takeIf { it.isNotBlank() }
        val safeMagnet = when {
          rawMagnet == null -> null
          isValidBackupMagnetUri(rawMagnet) -> rawMagnet.trim()
          else -> {
            warnings += "Ignored an invalid magnet link in '${obj.optNullableString("name") ?: hash.take(12)}'."
            null
          }
        }
        val rawCover = obj.optNullableString("coverUrl")?.takeIf { it.isNotBlank() }
        val safeCover = when {
          rawCover == null -> null
          isValidBackupHttpUrl(rawCover) -> rawCover.trim()
          else -> {
            warnings += "Ignored an unsupported cover URL in '${obj.optNullableString("name") ?: hash.take(12)}'."
            null
          }
        }
        torrents += BackupTorrentRecord(
          infoHash = hash,
          name = obj.optNullableString("name").orEmpty().ifBlank { hash.take(12) },
          addedAt = obj.optLong("addedAt", System.currentTimeMillis()).coerceAtLeast(0L),
          magnetUri = safeMagnet,
          coverUrl = safeCover,
        )
      }
    }
    val directTracks = ArrayList<BackupDirectTrackRecord>()
    json.optJSONArray("directTracks")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val bookId = normalizeBackupInfoHash(obj.optNullableString("bookId")) ?: continue
        val trackIndex = obj.optInt("trackIndex", -1)
        if (trackIndex < 0) continue
        val audioUrl = obj.optNullableString("audioUrl")?.trim()?.takeIf { it.isNotBlank() } ?: continue
        if (!isValidBackupHttpUrl(audioUrl)) {
          warnings += "Skipped a direct-HTTP track with an unsupported URL scheme."
          continue
        }
        directTracks += BackupDirectTrackRecord(
          bookId = bookId,
          trackIndex = trackIndex,
          title = obj.optNullableString("title").orEmpty(),
          audioUrl = audioUrl,
          sizeBytes = obj.optLong("sizeBytes", 0L).coerceAtLeast(0L),
        )
      }
    }
    val catalogMeta = ArrayList<BackupCatalogMetaRecord>()
    json.optJSONArray("catalogMeta")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val hash = normalizeBackupInfoHash(obj.optNullableString("infoHash")) ?: continue
        val sanitizedBook = sanitizeCatalogBookJson(obj.optNullableString("catalogBookJson"))
        catalogMeta += BackupCatalogMetaRecord(
          infoHash = hash,
          title = obj.optNullableString("title")?.takeIf { it.isNotBlank() },
          catalogBookJson = sanitizedBook,
          speed = obj.optNullableDouble("speed")?.toFloat()?.coerceIn(0.5f, 3.0f),
          scriptMode = obj.optNullableBoolean("scriptMode"),
          sortOrder = obj.optNullableString("sortOrder")?.takeIf { it.isNotBlank() },
        )
      }
    }
    return Triple(torrents, directTracks, catalogMeta)
  }

  private fun decodeProgress(
    json: JSONObject,
    warnings: MutableList<String>,
  ): Pair<List<BackupPlaybackStateRecord>, List<BackupHistoryRecord>> {
    val states = ArrayList<BackupPlaybackStateRecord>()
    json.optJSONArray("playbackState")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val hash = normalizeBackupInfoHash(obj.optNullableString("infoHash"))
        if (hash == null) {
          warnings += "Skipped a playback progress row with an invalid identifier."
          continue
        }
        val fileIndex = obj.optInt("fileIndex", -1)
        if (fileIndex < 0) continue
        states += BackupPlaybackStateRecord(
          infoHash = hash,
          fileIndex = fileIndex,
          positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
          durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
          updatedAt = obj.optLong("updatedAt", 0L).coerceAtLeast(0L),
          completed = obj.optBoolean("completed", false),
        )
      }
    }
    val history = ArrayList<BackupHistoryRecord>()
    json.optJSONArray("playbackHistory")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val hash = normalizeBackupInfoHash(obj.optNullableString("infoHash")) ?: continue
        val fileIndex = obj.optInt("fileIndex", -1)
        if (fileIndex < 0) continue
        history += BackupHistoryRecord(
          infoHash = hash,
          fileIndex = fileIndex,
          fileName = obj.optNullableString("fileName").orEmpty(),
          positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
          durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
          playedAt = obj.optLong("playedAt", 0L).coerceAtLeast(0L),
        )
      }
    }
    return states to history
  }

  private fun decodeBookmarks(json: JSONObject, warnings: MutableList<String>): List<BackupBookmarkRecord> {
    val list = ArrayList<BackupBookmarkRecord>()
    json.optJSONArray("bookmarks")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val hash = normalizeBackupInfoHash(obj.optNullableString("infoHash"))
        if (hash == null) {
          warnings += "Skipped a bookmark with an invalid book identifier."
          continue
        }
        val fileIndex = obj.optInt("fileIndex", -1)
        if (fileIndex < 0) continue
        list += BackupBookmarkRecord(
          infoHash = hash,
          fileIndex = fileIndex,
          chapterTitle = obj.optNullableString("chapterTitle").orEmpty(),
          positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
          note = obj.optNullableString("note"),
          createdAt = obj.optLong("createdAt", System.currentTimeMillis()).coerceAtLeast(0L),
        )
      }
    }
    return list
  }

  private fun decodeWishlist(json: JSONObject, warnings: MutableList<String>): List<BackupWishlistRecord> {
    val list = ArrayList<BackupWishlistRecord>()
    json.optJSONArray("wishlist")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val rawHash = obj.optNullableString("infoHash")?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        if (rawHash == null) {
          warnings += "Skipped a wishlist entry with a missing identifier."
          continue
        }
        val rawMagnet = obj.optNullableString("magnetUri")?.trim()?.takeIf { it.isNotBlank() } ?: continue
        if (!isValidBackupMagnetUri(rawMagnet)) {
          warnings += "Skipped a wishlist entry with an invalid magnet link."
          continue
        }
        val rawCover = obj.optNullableString("coverUrl")?.trim()?.takeIf { it.isNotBlank() }
        val safeCover = rawCover?.takeIf(::isValidBackupHttpUrl)
        list += BackupWishlistRecord(
          infoHash = rawHash,
          title = obj.optNullableString("title").orEmpty(),
          author = obj.optNullableString("author").orEmpty(),
          coverUrl = safeCover,
          magnetUri = rawMagnet,
          addedAt = obj.optLong("addedAt", System.currentTimeMillis()).coerceAtLeast(0L),
        )
      }
    }
    return list
  }

  private fun decodeSearches(json: JSONObject): List<BackupSearchRecord> {
    val list = ArrayList<BackupSearchRecord>()
    json.optJSONArray("searches")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val query = obj.optNullableString("query")?.trim()?.takeIf { it.isNotBlank() } ?: continue
        list += BackupSearchRecord(
          query = query,
          searchedAt = obj.optLong("searchedAt", System.currentTimeMillis()).coerceAtLeast(0L),
        )
      }
    }
    return list
  }

  private data class DecodedReadAlongBooks(
    val books: List<BackupReadAlongBookRecord>,
    val chapters: List<BackupReadAlongChapterRecord>,
    val images: List<BackupReadAlongImageRecord>,
    val trackLinks: List<BackupReadAlongTrackRecord>,
  )

  private data class DecodedReadAlongSync(
    val tracks: List<BackupReadAlongTrackRecord>,
    val timings: List<BackupReadAlongTimingRecord>,
    val windows: List<BackupReadAlongWindowRecord>,
    val scriptBooks: List<BackupReadAlongBookRecord>,
    val scriptChapters: List<BackupReadAlongChapterRecord>,
  )

  private fun decodeReadAlongBookArray(
    arr: JSONArray?,
    warnings: MutableList<String>,
  ): List<BackupReadAlongBookRecord> {
    val books = ArrayList<BackupReadAlongBookRecord>()
    arr?.let { list ->
      for (i in 0 until list.length()) {
        val obj = list.optJSONObject(i) ?: continue
        val id = obj.optNullableString("id")?.takeIf { it.isNotBlank() } ?: continue
        val hash = normalizeBackupInfoHash(obj.optNullableString("infoHash"))
        if (hash == null) {
          warnings += "Skipped a Read-Along book with an invalid book identifier."
          continue
        }
        val rawSource = obj.optNullableString("source")
        val validSource = normalizeReadAlongSource(rawSource)
        if (validSource == null) {
          warnings += "Read-Along book '${obj.optNullableString("title") ?: id}' had unknown source '$rawSource' and was defaulted to NARRATION."
        }
        books += BackupReadAlongBookRecord(
          id = id,
          infoHash = hash,
          title = obj.optNullableString("title").orEmpty(),
          author = obj.optNullableString("author"),
          isbn = obj.optNullableString("isbn"),
          fileName = obj.optNullableString("fileName").orEmpty().ifBlank { "book.epub" },
          source = validSource ?: TextSyncSource.NARRATION.name,
        )
      }
    }
    return books
  }

  private fun decodeReadAlongChapterArray(arr: JSONArray?): List<BackupReadAlongChapterRecord> {
    val chapters = ArrayList<BackupReadAlongChapterRecord>()
    arr?.let { list ->
      for (i in 0 until list.length()) {
        val obj = list.optJSONObject(i) ?: continue
        val bookId = obj.optNullableString("bookId")?.takeIf { it.isNotBlank() } ?: continue
        val chIdx = obj.optInt("chapterIndex", -1)
        if (chIdx < 0) continue
        chapters += BackupReadAlongChapterRecord(
          bookId = bookId,
          chapterIndex = chIdx,
          chapterId = obj.optNullableString("chapterId").orEmpty(),
          href = obj.optNullableString("href").orEmpty(),
          title = obj.optNullableString("title").orEmpty(),
          content = obj.optNullableString("content").orEmpty(),
          wordCount = obj.optInt("wordCount", 0).coerceAtLeast(0),
        )
      }
    }
    return chapters
  }

  private fun decodeReadAlongTrackArray(
    arr: JSONArray?,
    warnings: MutableList<String>,
  ): List<BackupReadAlongTrackRecord> {
    val tracks = ArrayList<BackupReadAlongTrackRecord>()
    arr?.let { list ->
      for (i in 0 until list.length()) {
        val obj = list.optJSONObject(i) ?: continue
        val hash = normalizeBackupInfoHash(obj.optNullableString("infoHash"))
        if (hash == null) {
          warnings += "Skipped a Read-Along track link with an invalid identifier."
          continue
        }
        val fileIndex = obj.optInt("fileIndex", -1)
        if (fileIndex < 0) continue
        val bookId = obj.optNullableString("bookId")?.takeIf { it.isNotBlank() } ?: continue
        tracks += BackupReadAlongTrackRecord(
          infoHash = hash,
          fileIndex = fileIndex,
          bookId = bookId,
          offsetMs = obj.optLong("offsetMs", 0L),
          chapterHint = obj.optNullableInt("chapterHint")?.takeIf { it >= 0 },
        )
      }
    }
    return tracks
  }

  private fun decodeReadAlongBooks(
    json: JSONObject,
    warnings: MutableList<String>,
  ): DecodedReadAlongBooks {
    val books = decodeReadAlongBookArray(json.optJSONArray("books"), warnings)
    val chapters = decodeReadAlongChapterArray(json.optJSONArray("chapters"))
    val images = ArrayList<BackupReadAlongImageRecord>()
    json.optJSONArray("images")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val bookId = obj.optNullableString("bookId")?.takeIf { it.isNotBlank() } ?: continue
        val chIdx = obj.optInt("chapterIndex", -1)
        val imgOrder = obj.optInt("imageOrder", -1)
        if (chIdx < 0 || imgOrder < 0) continue
        val rawPath = obj.optNullableString("archivePath") ?: continue
        val safePath = runCatching { validateEntryPath(rawPath) }.getOrNull() ?: continue
        images += BackupReadAlongImageRecord(
          bookId = bookId,
          chapterIndex = chIdx,
          imageOrder = imgOrder,
          imageId = obj.optNullableString("imageId").orEmpty(),
          charOffset = obj.optInt("charOffset", 0).coerceAtLeast(0),
          altText = obj.optNullableString("altText").orEmpty(),
          archivePath = safePath,
          width = obj.optInt("width", 0).coerceAtLeast(0),
          height = obj.optInt("height", 0).coerceAtLeast(0),
        )
      }
    }
    val trackLinks = decodeReadAlongTrackArray(json.optJSONArray("trackLinks"), warnings)
    return DecodedReadAlongBooks(books, chapters, images, trackLinks)
  }

  private fun decodeReadAlongSync(
    json: JSONObject,
    warnings: MutableList<String>,
  ): DecodedReadAlongSync {
    val tracks = decodeReadAlongTrackArray(json.optJSONArray("tracks"), warnings)
    val timings = ArrayList<BackupReadAlongTimingRecord>()
    json.optJSONArray("timings")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val hash = normalizeBackupInfoHash(obj.optNullableString("infoHash")) ?: continue
        val fileIndex = obj.optInt("fileIndex", -1)
        if (fileIndex < 0) continue
        val bookId = obj.optNullableString("bookId")?.takeIf { it.isNotBlank() } ?: continue
        timings += BackupReadAlongTimingRecord(
          infoHash = hash,
          fileIndex = fileIndex,
          bookId = bookId,
          sentenceId = obj.optLong("sentenceId", 0L),
          startMs = obj.optLong("startMs", 0L).coerceAtLeast(0L),
          endMs = obj.optLong("endMs", 0L).coerceAtLeast(0L),
          text = obj.optNullableString("text").orEmpty(),
        )
      }
    }
    val windows = ArrayList<BackupReadAlongWindowRecord>()
    json.optJSONArray("windows")?.let { arr ->
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val hash = normalizeBackupInfoHash(obj.optNullableString("infoHash")) ?: continue
        val fileIndex = obj.optInt("fileIndex", -1)
        if (fileIndex < 0) continue
        val bookId = obj.optNullableString("bookId")?.takeIf { it.isNotBlank() } ?: continue
        val startMs = obj.optLong("startMs", 0L).coerceAtLeast(0L)
        val endMs = obj.optLong("endMs", 0L).coerceAtLeast(0L)
        if (endMs <= startMs) continue
        windows += BackupReadAlongWindowRecord(
          infoHash = hash,
          fileIndex = fileIndex,
          bookId = bookId,
          startMs = startMs,
          endMs = endMs,
        )
      }
    }
    val scriptBooks = decodeReadAlongBookArray(json.optJSONArray("scriptBooks"), warnings)
    val scriptChapters = decodeReadAlongChapterArray(json.optJSONArray("scriptChapters"))
    return DecodedReadAlongSync(tracks, timings, windows, scriptBooks, scriptChapters)
  }

  private fun decodePreferences(json: JSONObject): BackupPreferencesRecord = BackupPreferencesRecord(
    textSizeSp = json.optNullableInt("textSizeSp"),
    themeMode = json.optNullableString("themeMode"),
    lightTheme = json.optNullableString("lightTheme"),
    darkTheme = json.optNullableString("darkTheme"),
    themeAccent = json.optNullableString("themeAccent"),
    oledPureBlack = json.optNullableBoolean("oledPureBlack"),
    textContrast = json.optNullableString("textContrast"),
    fontFamily = json.optNullableString("fontFamily"),
    lineSpacing = json.optNullableString("lineSpacing"),
    keepScreenOn = json.optNullableBoolean("keepScreenOn"),
    syncMode = json.optNullableString("syncMode"),
    speechModelTier = json.optNullableString("speechModelTier"),
    homeDiscoverySource = json.optNullableString("homeDiscoverySource"),
  )

  private fun JSONObject.putNullable(key: String, value: Any?) {
    if (value == null) put(key, JSONObject.NULL) else put(key, value)
  }

  // Android's org.json.JSONObject.optString returns literal "null" when a key maps to JSONObject.NULL.
  internal fun JSONObject.optNullableString(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key)

  internal fun JSONObject.optNullableInt(key: String): Int? =
    if (!has(key) || isNull(key)) null else runCatching { getInt(key) }.getOrNull()

  internal fun JSONObject.optNullableBoolean(key: String): Boolean? =
    if (!has(key) || isNull(key)) null else runCatching { getBoolean(key) }.getOrNull()

  internal fun JSONObject.optNullableDouble(key: String): Double? =
    if (!has(key) || isNull(key)) null else runCatching { getDouble(key) }.getOrNull()
}
