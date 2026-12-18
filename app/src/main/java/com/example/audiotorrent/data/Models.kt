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
  val directory: String
    get() {
      val normalized = path.replace('\\', '/')
      val parts = normalized.split('/')
      return if (parts.size > 2) {
        parts.subList(1, parts.size - 1).joinToString("/")
      } else if (parts.size == 2) {
        parts[0]
      } else {
        ""
      }
    }

  /** Formatted title showing folder context if inside subfolders, e.g. "[01] Soul Hunter / Soul Hunter.m4b". */
  val displayTitle: String
    get() = chapterTitle ?: if (directory.isNotBlank()) "$directory / $name" else name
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

private val NATURAL_TOKEN_REGEX = Regex("(\\d+)|(\\D+)")

/** Natural alphanumeric comparator for chapters and filenames (e.g., Chapter 2 before Chapter 10). */
val NATURAL_NAME_COMPARATOR = Comparator<String> { s1, s2 ->
  val m1 = NATURAL_TOKEN_REGEX.findAll(s1).map { it.value }.toList()
  val m2 = NATURAL_TOKEN_REGEX.findAll(s2).map { it.value }.toList()
  val minLen = minOf(m1.size, m2.size)
  for (i in 0 until minLen) {
    val p1 = m1[i]
    val p2 = m2[i]
    if (p1 != p2) {
      val n1 = p1.toLongOrNull()
      val n2 = p2.toLongOrNull()
      if (n1 != null && n2 != null) {
        val cmp = n1.compareTo(n2)
        if (cmp != 0) return@Comparator cmp
      } else {
        val cmp = p1.compareTo(p2, ignoreCase = true)
        if (cmp != 0) return@Comparator cmp
      }
    }
  }
  m1.size.compareTo(m2.size)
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
