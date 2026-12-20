package com.example.audiotorrent.data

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
) {
  val progress: Float
    get() = if (size <= 0L) 0f else (downloadedBytes.toFloat() / size).coerceIn(0f, 1f)

  val isDownloaded: Boolean
    get() = size > 0L && downloadedBytes >= size

  /** Subdirectory path inside the torrent (excluding root folder name), e.g. "[01] Soul Hunter". */
  val directory: String = computeDirectory(path)

  /** Formatted title showing folder context if inside subfolders, e.g. "[01] Soul Hunter / Soul Hunter.m4b". */
  val displayTitle: String = chapterTitle ?: if (directory.isNotBlank()) "$directory / $name" else name

  companion object {
    private fun computeDirectory(rawPath: String): String {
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

  val isReady: Boolean
    get() = hasMetadata && audioFiles.isNotEmpty()

  val isDirectHttp: Boolean
    get() = infoHash.startsWith(DIRECT_HTTP_PREFIX)

  val isFullyDownloaded: Boolean
    get() = isReady && audioFiles.isNotEmpty() && audioFiles.all { it.isDownloaded }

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

fun isAudioFile(name: String): Boolean {
  val ext = name.substringAfterLast('.', "").lowercase()
  return ext in AUDIO_EXTENSIONS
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
