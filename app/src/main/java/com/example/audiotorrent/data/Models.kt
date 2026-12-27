package com.example.audiotorrent.data

/** Persisted playback position, duration, and completion flag for one file. */
data class FilePlaybackState(
  val positionMs: Long = 0L,
  val durationMs: Long = 0L,
  val completed: Boolean = false,
)

/** A single file inside a torrent. */
data class AudioFile(
  val index: Int,
  val path: String,
  val name: String,
  val size: Long,
  val downloadedBytes: Long,
  val isAudio: Boolean,
  val isWanted: Boolean = false,
  val savedPositionMs: Long = 0L,
  val chapterTitle: String? = null,
  val savedDurationMs: Long = 0L,
  val isPlayed: Boolean = false,
) {
  val progress: Float
    get() = if (size <= 0L) 0f else (downloadedBytes.toFloat() / size).coerceIn(0f, 1f)

  val isDownloaded: Boolean
    get() = size > 0L && downloadedBytes >= size

  /** True if the user has started, touched, or completed this file. */
  val isTouched: Boolean
    get() = isPlayed || savedPositionMs > 0L

  /** Precomputed playback fill ratio in [0f, 1f] for zero-allocation row rendering. */
  val playbackProgress: Float = computePlaybackProgress(savedPositionMs, savedDurationMs, isPlayed)

  /** Subdirectory path inside the torrent (excluding root folder name), e.g. "[01] Soul Hunter". */
  val directory: String = computeDirectory(path)

  /** Formatted title showing folder context if inside subfolders, e.g. "[01] Soul Hunter / Soul Hunter.m4b". */
  val displayTitle: String = chapterTitle ?: if (directory.isNotBlank()) "$directory / $name" else name

  /** Normalized uppercase file extension (including compound ebook/text archives like FB2.ZIP). */
  val extension: String = computeFileExtension(name).uppercase()

  /** High-level file category for icons, badges, and viewer dispatch. */
  val fileKind: TorrentFileKind = torrentFileKind(name)

  /** True when this non-audio file can be opened directly in one of the built-in viewers. */
  val canViewInApp: Boolean = !isAudio && isInAppViewableFile(name)

  /** True when this non-audio file can be attached as a Read-Along companion text/transcript. */
  val canAttachToReadAlong: Boolean = !isAudio && isReadAlongCompanionFile(name)

  companion object {
    const val PLAYED_COMPLETION_RATIO = 0.95f
    private const val UNKNOWN_DURATION_TOUCHED_FILL = 0.08f
    private const val MIN_VISIBLE_PLAYED_FILL = 0.04f

    fun computePlaybackProgress(positionMs: Long, durationMs: Long, isPlayed: Boolean): Float = when {
      isPlayed -> 1f
      durationMs > 0L && positionMs > 0L -> {
        val ratio = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        if (ratio >= PLAYED_COMPLETION_RATIO) 1f else ratio.coerceAtLeast(MIN_VISIBLE_PLAYED_FILL)
      }
      positionMs > 0L -> UNKNOWN_DURATION_TOUCHED_FILL
      else -> 0f
    }

    internal fun computeDirectory(rawPath: String): String {
      val len = rawPath.length
      if (len == 0) return ""
      var firstSep = -1
      var lastSep = -1
      for (i in 0 until len) {
        val c = rawPath[i]
        if (c == '/' || c == '\\') {
          if (firstSep < 0) firstSep = i
          lastSep = i
        }
      }
      if (lastSep < 0) return ""
      if (firstSep == lastSep) return rawPath.substring(0, firstSep)
      val start = firstSep + 1
      if (start >= lastSep) return ""
      val sub = rawPath.substring(start, lastSep)
      return if ('\\' in sub) sub.replace('\\', '/') else sub
    }
  }
}

/** UI snapshot of one torrent. */
data class TorrentUi(
  val infoHash: String,
  val name: String,
  val state: String,
  val progress: Float,
  val downloadRate: Long,
  val uploadRate: Long,
  val peers: Int,
  val seeds: Int,
  val totalBytes: Long,
  val doneBytes: Long,
  val hasMetadata: Boolean,
  val files: List<AudioFile>,
  val error: String? = null,
  val coverUrl: String? = null,
  val catalogTitle: String? = null,
  val catalogBook: CatalogBook? = null,
) {
  /**
   * Audio files serialized by the exact sequence defined by the torrent provider (index order).
   * Preserves author/creator sequencing by default.
   */
  val audioFiles: List<AudioFile> = if (catalogBook != null) {
    val byIndex = files.filter { it.isAudio }.associateBy { it.index }
    catalogBook.chapters.mapNotNull { chapter -> byIndex[chapter.fileIndex]?.copy(chapterTitle = chapter.title) }
  } else files.filter { it.isAudio }.sortedBy { it.index }

  /** Non-audio files included in the torrent (images, PDFs, ebooks, notes, metadata, etc.). */
  val nonAudioFiles: List<AudioFile> = files.filter { !it.isAudio }.sortedBy { it.index }

  val isReady: Boolean
    get() = hasMetadata && files.isNotEmpty()

  val isDirectHttp: Boolean
    get() = infoHash.startsWith(DIRECT_HTTP_PREFIX)

  val isFullyDownloaded: Boolean
    get() = hasMetadata && when {
      audioFiles.isNotEmpty() -> audioFiles.all { it.isDownloaded }
      files.isNotEmpty() -> files.all { it.isDownloaded }
      else -> false
    }

  companion object {
    const val DIRECT_HTTP_PREFIX = "http:"
  }
}

/** Zero-allocation natural alphanumeric comparator for chapters and filenames (e.g., Chapter 2 before Chapter 10). */
val NATURAL_NAME_COMPARATOR = Comparator<String> { s1, s2 ->
  val len1 = s1.length
  val len2 = s2.length
  var i1 = 0
  var i2 = 0
  while (i1 < len1 && i2 < len2) {
    val d1 = s1[i1] in '0'..'9'
    val d2 = s2[i2] in '0'..'9'
    var e1 = i1 + 1
    while (e1 < len1 && (s1[e1] in '0'..'9') == d1) e1++
    var e2 = i2 + 1
    while (e2 < len2 && (s2[e2] in '0'..'9') == d2) e2++
    if (d1 && d2) {
      var nz1 = i1
      while (nz1 < e1 && s1[nz1] == '0') nz1++
      var nz2 = i2
      while (nz2 < e2 && s2[nz2] == '0') nz2++
      val sig1 = e1 - nz1
      val sig2 = e2 - nz2
      if (sig1 != sig2) return@Comparator sig1.compareTo(sig2)
      var k = 0
      while (k < sig1) {
        val cmp = s1[nz1 + k].compareTo(s2[nz2 + k])
        if (cmp != 0) return@Comparator cmp
        k++
      }
    } else {
      val run1 = e1 - i1
      val run2 = e2 - i2
      val minRun = minOf(run1, run2)
      var k = 0
      while (k < minRun) {
        val c1 = s1[i1 + k]
        val c2 = s2[i2 + k]
        if (c1 != c2) {
          val u1 = c1.uppercaseChar()
          val u2 = c2.uppercaseChar()
          if (u1 != u2) {
            val l1 = u1.lowercaseChar()
            val l2 = u2.lowercaseChar()
            if (l1 != l2) return@Comparator l1.compareTo(l2)
          }
        }
        k++
      }
      if (run1 != run2) return@Comparator run1.compareTo(run2)
    }
    i1 = e1
    i2 = e2
  }
  (len1 - i1).compareTo(len2 - i2)
}

/** Alphanumeric comparator that respects directory paths and natural numbering (e.g. [01] before [02]). */
val NATURAL_PATH_COMPARATOR = Comparator<AudioFile> { a, b ->
  val cmp = NATURAL_NAME_COMPARATOR.compare(a.path, b.path)
  if (cmp != 0) cmp else a.index.compareTo(b.index)
}

enum class TorrentFileKind(val label: String) {
  AUDIO("Audio"),
  IMAGE("Image"),
  PDF("PDF"),
  EBOOK("Ebook"),
  TEXT("Text"),
  VIDEO("Video"),
  ARCHIVE("Archive"),
  OTHER("File"),
}

private val AUDIO_EXTENSIONS =
  setOf(
    "mp3",
    "m4a",
    "m4b",
    "mp4a",
    "aac",
    "flac",
    "ogg",
    "oga",
    "opus",
    "wav",
    "wma",
    "ape",
    "alac",
    "mka",
    "aiff",
    "aif",
    "mp2",
  )

private val IMAGE_EXTENSIONS =
  setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")

private val EBOOK_EXTENSIONS =
  setOf("epub", "epub.zip", "fb2", "fb2.zip", "mobi", "azw", "azw3", "djvu", "cbz", "cbr")

private val IN_APP_EBOOK_EXTENSIONS =
  setOf("epub", "epub.zip", "fb2", "fb2.zip")

private val TEXT_EXTENSIONS =
  setOf(
    "txt",
    "txt.zip",
    "nfo",
    "diz",
    "md",
    "markdown",
    "cue",
    "m3u",
    "m3u8",
    "log",
    "json",
    "xml",
    "csv",
    "tsv",
    "srt",
    "lrc",
    "vtt",
    "ini",
    "cfg",
    "conf",
    "sfv",
    "md5",
    "sha1",
    "sha256",
    "html",
    "htm",
    "opf",
    "ncx",
    "rtf",
  )

private val MONOSPACE_TEXT_EXTENSIONS =
  setOf("nfo", "diz", "cue", "m3u", "m3u8", "log", "json", "xml", "csv", "tsv", "ini", "cfg", "conf", "sfv", "md5", "sha1", "sha256", "opf", "ncx")

private val VIDEO_EXTENSIONS =
  setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "wmv", "flv", "ts", "3gp")

private val ARCHIVE_EXTENSIONS =
  setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")

private val READ_ALONG_COMPANION_EXTENSIONS =
  setOf("epub", "epub.zip", "pdf", "fb2", "fb2.zip", "txt", "txt.zip", "lrc", "srt")

private val BLOCKED_EXTERNAL_OPEN_EXTENSIONS =
  setOf("apk", "apks", "xapk")

fun computeFileExtension(name: String): String {
  val leaf = name.substringAfterLast('/').substringAfterLast('\\')
  val lower = leaf.lowercase()
  if (lower.endsWith(".fb2.zip") && lower.length > 8) return "fb2.zip"
  if (lower.endsWith(".epub.zip") && lower.length > 9) return "epub.zip"
  if (lower.endsWith(".txt.zip") && lower.length > 8) return "txt.zip"
  val dot = lower.lastIndexOf('.')
  if (dot <= 0 || dot == lower.lastIndex) return ""
  return lower.substring(dot + 1)
}

fun isAudioFile(name: String): Boolean = computeFileExtension(name) in AUDIO_EXTENSIONS

fun torrentFileKind(name: String): TorrentFileKind {
  val ext = computeFileExtension(name)
  return when {
    ext in AUDIO_EXTENSIONS -> TorrentFileKind.AUDIO
    ext in IMAGE_EXTENSIONS -> TorrentFileKind.IMAGE
    ext == "pdf" -> TorrentFileKind.PDF
    ext in EBOOK_EXTENSIONS -> TorrentFileKind.EBOOK
    ext in TEXT_EXTENSIONS -> TorrentFileKind.TEXT
    ext in VIDEO_EXTENSIONS -> TorrentFileKind.VIDEO
    ext in ARCHIVE_EXTENSIONS -> TorrentFileKind.ARCHIVE
    else -> TorrentFileKind.OTHER
  }
}

fun isReadAlongCompanionFile(name: String): Boolean =
  computeFileExtension(name) in READ_ALONG_COMPANION_EXTENSIONS

fun isInAppViewableFile(name: String): Boolean {
  val ext = computeFileExtension(name)
  return ext in IMAGE_EXTENSIONS ||
    ext == "pdf" ||
    ext in IN_APP_EBOOK_EXTENSIONS ||
    ext in TEXT_EXTENSIONS
}

fun isMonospaceTextFile(name: String): Boolean =
  computeFileExtension(name) in MONOSPACE_TEXT_EXTENSIONS

fun isEbookArchivePreviewFile(name: String): Boolean {
  val ext = computeFileExtension(name)
  return ext in IN_APP_EBOOK_EXTENSIONS || ext == "txt.zip"
}

fun isBlockedExternalOpenFile(name: String): Boolean =
  computeFileExtension(name) in BLOCKED_EXTERNAL_OPEN_EXTENSIONS

fun mimeTypeForFileName(name: String): String = when (computeFileExtension(name)) {
  "mp3", "mp2" -> "audio/mpeg"
  "m4a", "m4b", "mp4a", "aac" -> "audio/mp4"
  "flac" -> "audio/flac"
  "ogg", "oga" -> "audio/ogg"
  "opus" -> "audio/opus"
  "wav" -> "audio/wav"
  "wma" -> "audio/x-ms-wma"
  "mka" -> "audio/x-matroska"
  "aiff", "aif" -> "audio/aiff"
  "jpg", "jpeg" -> "image/jpeg"
  "png" -> "image/png"
  "webp" -> "image/webp"
  "gif" -> "image/gif"
  "bmp" -> "image/bmp"
  "heic" -> "image/heic"
  "heif" -> "image/heif"
  "pdf" -> "application/pdf"
  "epub", "epub.zip" -> "application/epub+zip"
  "fb2", "fb2.zip" -> "application/x-fictionbook+xml"
  "mobi", "azw", "azw3" -> "application/x-mobipocket-ebook"
  "djvu" -> "image/vnd.djvu"
  "cbz" -> "application/vnd.comicbook+zip"
  "cbr" -> "application/vnd.comicbook-rar"
  "txt", "nfo", "diz", "cue", "log", "lrc", "vtt", "ini", "cfg", "conf", "sfv", "md5", "sha1", "sha256" -> "text/plain"
  "md", "markdown" -> "text/markdown"
  "srt" -> "application/x-subrip"
  "m3u", "m3u8" -> "audio/x-mpegurl"
  "json" -> "application/json"
  "xml", "opf", "ncx" -> "application/xml"
  "csv" -> "text/csv"
  "tsv" -> "text/tab-separated-values"
  "html", "htm" -> "text/html"
  "rtf" -> "application/rtf"
  "txt.zip", "zip" -> "application/zip"
  "rar" -> "application/vnd.rar"
  "7z" -> "application/x-7z-compressed"
  "tar" -> "application/x-tar"
  "gz" -> "application/gzip"
  "mp4", "m4v" -> "video/mp4"
  "mkv" -> "video/x-matroska"
  "webm" -> "video/webm"
  "mov" -> "video/quicktime"
  "avi" -> "video/x-msvideo"
  "wmv" -> "video/x-ms-wmv"
  "3gp" -> "video/3gpp"
  "doc" -> "application/msword"
  "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
  "xls" -> "application/vnd.ms-excel"
  "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
  "ppt" -> "application/vnd.ms-powerpoint"
  "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
  else -> "application/octet-stream"
}

/** Target audio track scope when attaching a companion text/ebook file inside a torrent to Read-Along. */
data class ReadAlongAttachScope(
  val matchingFolderIndices: Set<Int>,
  val allAudioIndices: Set<Int>,
) {
  val hasDistinctFolderSubset: Boolean
    get() = matchingFolderIndices.isNotEmpty() && matchingFolderIndices.size < allAudioIndices.size
}

fun resolveReadAlongAttachScope(
  audioFiles: List<AudioFile>,
  companionFile: AudioFile,
): ReadAlongAttachScope {
  val all = audioFiles.map { it.index }.toSet()
  if (all.isEmpty()) return ReadAlongAttachScope(emptySet(), emptySet())
  val companionDir = companionFile.directory.trim()
  val matching = if (companionDir.isNotEmpty()) {
    audioFiles.filter { audio ->
      audio.directory.equals(companionDir, ignoreCase = true) ||
        audio.directory.startsWith("$companionDir/", ignoreCase = true)
    }.map { it.index }.toSet()
  } else emptySet()
  return ReadAlongAttachScope(matchingFolderIndices = matching, allAudioIndices = all)
}

private val FILE_QUERY_WS_REGEX = Regex("\\s+")
private val FILE_SEP_NORMALIZE_REGEX = Regex("[_\\-/\\\\]+")

private fun normalizeForPhraseMatch(text: String): String =
  FILE_SEP_NORMALIZE_REGEX.replace(text.lowercase(), " ").replace(FILE_QUERY_WS_REGEX, " ").trim()

/**
 * Filters a book/torrent's audio files case-insensitively across filename, directory, full path,
 * chapter title, and `#trackNumber`, preserving the caller's existing sort order.
 *
 * When a multi-word query matches one or more files as a contiguous normalized phrase (e.g.
 * `"disc 2"` matching `Disc 2/`), returns those exact phrase matches first so `"Disc 1/02..."`
 * does not pollute results; otherwise falls back to whitespace-separated multi-token AND matching.
 */
fun filterTorrentFiles(files: List<AudioFile>, rawQuery: String): List<AudioFile> {
  val trimmed = rawQuery.trim()
  if (trimmed.isEmpty()) return files
  val tokens = trimmed.lowercase().split(FILE_QUERY_WS_REGEX).filter { it.isNotEmpty() }
  if (tokens.isEmpty()) return files

  if (tokens.size > 1) {
    val phrase = normalizeForPhraseMatch(trimmed)
    if (phrase.isNotEmpty()) {
      val phraseMatches = files.filter { file ->
        phrase in normalizeForPhraseMatch(file.path) ||
          phrase in normalizeForPhraseMatch(file.name) ||
          (file.chapterTitle != null && phrase in normalizeForPhraseMatch(file.chapterTitle))
      }
      if (phraseMatches.isNotEmpty()) return phraseMatches
    }
  }

  return files.filter { file ->
    val trackTag = "#${file.index + 1}"
    val nameLower = file.name.lowercase()
    val dirLower = file.directory.lowercase()
    val pathLower = file.path.lowercase()
    val chapterLower = file.chapterTitle?.lowercase().orEmpty()
    tokens.all { token ->
      token in nameLower ||
        token in dirLower ||
        token in pathLower ||
        (chapterLower.isNotEmpty() && token in chapterLower) ||
        token == trackTag ||
        (token.startsWith("#") && trackTag.startsWith(token))
    }
  }
}

/** A single file entry shown in the pre-add preview sheet before adding a torrent/audiobook. */
data class PreviewFile(
  val index: Int,
  val path: String,
  val name: String,
  val sizeBytes: Long,
  val isAudio: Boolean,
) {
  val directory: String = AudioFile.computeDirectory(path)
  val extension: String = computeFileExtension(name).uppercase()
  val fileKind: TorrentFileKind = torrentFileKind(name)
}

/**
 * Read-only preview of a torrent or catalog audiobook before it is added to the library.
 * Carries optional pre-fetched [torrentBytes] or [audioBookDetail] so confirming Add is instant.
 */
data class TorrentPreview(
  val title: String,
  val infoHash: String? = null,
  val sourceLabel: String,
  val coverUrl: String? = null,
  val totalBytes: Long,
  val files: List<PreviewFile>,
  val torrentBytes: ByteArray? = null,
  val magnetUri: String? = null,
  val audioBookDetail: com.example.audiotorrent.data.audiobookbay.AudioBookDetail? = null,
) {
  val audioFiles: List<PreviewFile> = files.filter { it.isAudio }
  val nonAudioCount: Int = files.size - audioFiles.size

  /** Concise format summary, e.g. "1 M4B", "10 MP3 · 2 M4A", or "2 PDF · 1 EPUB" when audio-free. */
  val formatSummary: String = if (audioFiles.isNotEmpty()) {
    buildFormatSummary(audioFiles)
  } else {
    buildFormatSummary(files, emptyLabel = "No files", fallbackLabel = "FILE")
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false
    other as TorrentPreview
    return title == other.title &&
      infoHash == other.infoHash &&
      sourceLabel == other.sourceLabel &&
      coverUrl == other.coverUrl &&
      totalBytes == other.totalBytes &&
      files == other.files &&
      magnetUri == other.magnetUri &&
      audioBookDetail == other.audioBookDetail &&
      ((torrentBytes == null && other.torrentBytes == null) ||
        (torrentBytes != null && other.torrentBytes != null && torrentBytes.contentEquals(other.torrentBytes)))
  }

  override fun hashCode(): Int {
    var result = title.hashCode()
    result = 31 * result + (infoHash?.hashCode() ?: 0)
    result = 31 * result + sourceLabel.hashCode()
    result = 31 * result + totalBytes.hashCode()
    result = 31 * result + files.hashCode()
    return result
  }

  companion object {
    fun buildFormatSummary(
      files: List<PreviewFile>,
      emptyLabel: String = "No audio files",
      fallbackLabel: String = "AUDIO",
    ): String {
      if (files.isEmpty()) return emptyLabel
      val counts = LinkedHashMap<String, Int>()
      for (f in files) {
        val ext = f.extension.ifBlank { fallbackLabel }
        counts[ext] = (counts[ext] ?: 0) + 1
      }
      return counts.entries
        .sortedByDescending { it.value }
        .take(3)
        .joinToString(" · ") { (ext, count) -> "$count $ext" }
    }
  }
}

/** Filters preview files case-insensitively across filename, folder, full path, and #trackNumber. */
fun filterPreviewFiles(files: List<PreviewFile>, rawQuery: String): List<PreviewFile> {
  val trimmed = rawQuery.trim()
  if (trimmed.isEmpty()) return files
  val tokens = trimmed.lowercase().split(FILE_QUERY_WS_REGEX).filter { it.isNotEmpty() }
  if (tokens.isEmpty()) return files
  return files.filter { file ->
    val trackTag = "#${file.index + 1}"
    val nameLower = file.name.lowercase()
    val dirLower = file.directory.lowercase()
    val pathLower = file.path.lowercase()
    tokens.all { token ->
      token in nameLower ||
        token in dirLower ||
        token in pathLower ||
        token == trackTag ||
        (token.startsWith("#") && trackTag.startsWith(token))
    }
  }
}

/** Per-book sort order for files inside a torrent detail view and playback queue. */
enum class FileSortOrder {
  TORRENT_ORDER,
  NATURAL_PATH,
  SIZE_DESC,
}

/** Sorts a list of torrent files according to [order]. */
fun List<AudioFile>.sortedByOrder(order: FileSortOrder): List<AudioFile> = when (order) {
  FileSortOrder.TORRENT_ORDER -> this
  FileSortOrder.NATURAL_PATH -> sortedWith(NATURAL_PATH_COMPARATOR)
  FileSortOrder.SIZE_DESC -> sortedByDescending { it.size }
}

/** Persisted recency timestamps used to sort the "My Audiobooks" library list. */
data class BookSortTimestamps(
  val lastPlayedAt: Long = 0L,
  val addedAt: Long = 0L,
)

/**
 * Sorts library books with the currently active / most recently played book on top:
 * 1. Currently loaded book in the player ([activeInfoHash]), if present.
 * 2. Played books (`lastPlayedAt > 0`), newest played first (`lastPlayedAt DESC`).
 * 3. Unplayed books, most recently added first (`addedAt DESC`), then case-insensitive title.
 */
fun sortLibraryBooks(
  books: List<TorrentUi>,
  timestamps: Map<String, BookSortTimestamps>,
  activeInfoHash: String? = null,
): List<TorrentUi> = books.sortedWith(
  compareByDescending<TorrentUi> { it.infoHash == activeInfoHash }
    .thenByDescending { (timestamps[it.infoHash]?.lastPlayedAt ?: 0L) > 0L }
    .thenByDescending { timestamps[it.infoHash]?.lastPlayedAt ?: 0L }
    .thenByDescending { timestamps[it.infoHash]?.addedAt ?: 0L }
    .thenBy { it.name.lowercase() }
)
