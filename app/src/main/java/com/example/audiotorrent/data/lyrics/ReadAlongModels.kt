package com.example.audiotorrent.data.lyrics

import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.ui.player.ReaderParagraph
import java.security.MessageDigest
import java.text.BreakIterator
import java.util.Locale

enum class ReadAlongPhase { EMPTY, LOADING, READY, PREPARING, NEEDS_MODEL, ERROR }
enum class ReadAlongRecovery { RETRY, PICK_FILE }

data class ReadAlongTrack(val infoHash: String, val fileIndex: Int)

data class BookSentence(
  val id: Long, val chapterIndex: Int, val chapterTitle: String, val text: String,
  val isParagraphStart: Boolean = false,
  val charStart: Int = -1,
  val charEnd: Int = -1,
) {
  /** Rebuilt from source on load; display metadata never changes a saved timing or identity. */
  fun withTiming(timing: TimedLine?): TimedLine =
    TimedLine(
      id = id,
      startTimeMs = timing?.startTimeMs ?: -1,
      endTimeMs = timing?.endTimeMs ?: -1,
      text = text,
      isParagraphStart = isParagraphStart || timing?.isParagraphStart == true
    )
}

data class SyncCoverageStats(
  val aheadSyncedMs: Long = 0L,
  val syncedWindowsMs: List<LongRange> = emptyList(),
  val trackDurationMs: Long = 0L,
  val trackTimedRatio: Float = 0f,
  val matchedSentences: Int = 0,
  val totalBookSentences: Int = 0,
  val isSyncingNow: Boolean = false,
  val syncPausedReason: String? = null,
  val syncSpeedRatio: Float? = null,
  val playbackSpeed: Float = 1.0f,
)

internal data class SyncBudget(val threads: Int, val cooldownMs: Long)

internal object SyncScheduler {
  fun effectiveWallRunwayMs(aheadSyncedMs: Long, playbackSpeed: Float): Long {
    val speed = playbackSpeed.coerceIn(0.5f, 4.0f)
    return (aheadSyncedMs.coerceAtLeast(0L) / speed).toLong()
  }

  /**
   * Determines whether hysteresis refill should run for [positionMs].
   * - If currently resting at horizon, stay idle until [aheadSyncedMs] drops to `mode.resumeAheadMs`
   *   (with remaining unsynced track ahead) or the active window is no longer covered.
   * - If paused in `PLAYHEAD_ONLY`, sync only the active passage window cleanly and then rest.
   */
  fun shouldSyncWithHysteresis(
    restingAtHorizon: Boolean,
    mode: SyncMode,
    fullTrack: Boolean,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    aheadSyncedMs: Long,
    activeWindowSynced: Boolean,
    hasUnsyncedAheadWithinHorizon: Boolean,
  ): Boolean {
    if (durationMs <= 0L) return false
    if (fullTrack) return true
    if (!activeWindowSynced) return true
    if (!isPlaying && mode == SyncMode.PLAYHEAD_ONLY) return false
    val resumeMs = mode.resumeAheadMs ?: return true
    if (!restingAtHorizon) return hasUnsyncedAheadWithinHorizon
    val pos = positionMs.coerceAtLeast(0L)
    val contiguousEnd = (pos + aheadSyncedMs).coerceAtLeast(pos)
    if (contiguousEnd >= durationMs) return false
    return aheadSyncedMs <= resumeMs
  }

  fun computeBudget(
    ahead: Boolean,
    isImmediate: Boolean,
    effectiveAheadWallMs: Long,
    transcribeFullTrack: Boolean,
    isPlaying: Boolean,
    syncMode: SyncMode,
  ): SyncBudget = when {
    !ahead -> SyncBudget(threads = 4, cooldownMs = 0L)
    !isPlaying -> when {
      isImmediate || effectiveAheadWallMs < 60_000L -> SyncBudget(threads = 4, cooldownMs = 0L)
      effectiveAheadWallMs < 180_000L -> SyncBudget(threads = 3, cooldownMs = 300L)
      transcribeFullTrack -> SyncBudget(threads = 2, cooldownMs = SyncMode.FULL_TRACK.lookaheadCooldownMs)
      else -> SyncBudget(threads = 2, cooldownMs = syncMode.lookaheadCooldownMs)
    }
    isImmediate || effectiveAheadWallMs < 45_000L -> SyncBudget(threads = 4, cooldownMs = 0L)
    effectiveAheadWallMs < 90_000L -> SyncBudget(threads = 3, cooldownMs = 300L)
    transcribeFullTrack -> SyncBudget(threads = 2, cooldownMs = SyncMode.FULL_TRACK.lookaheadCooldownMs)
    else -> SyncBudget(threads = 2, cooldownMs = syncMode.lookaheadCooldownMs)
  }

  fun windowDecodeBounds(
    startMs: Long,
    windowEndMs: Long,
    durationMs: Long,
    isScript: Boolean,
  ): Pair<Long, Long> {
    val padMs = if (isScript) 2_000L else 1_500L
    val decodeStart = (startMs - padMs).coerceAtLeast(0L)
    val decodeEnd = minOf(windowEndMs + padMs, durationMs)
    val decodeDur = (decodeEnd - decodeStart).coerceIn(1L, 30_000L)
    return decodeStart to decodeDur
  }
}

data class ReadAlongState(
  val track: ReadAlongTrack? = null,
  val phase: ReadAlongPhase = ReadAlongPhase.EMPTY,
  val bookId: String? = null,
  val title: String? = null,
  val isbn: String? = null,
  val chapters: List<EpubChapter> = emptyList(),
  val lines: List<TimedLine> = emptyList(),
  val paragraphs: List<ReaderParagraph> = emptyList(),
  val activeLineIndex: Int = -1,
  val offsetMs: Long = 0,
  val source: TextSyncSource? = null,
  val message: String? = null,
  val modelProgress: Int? = null,
  val matchedSentences: Int = 0,
  val analysisMillis: Long? = null,
  val searching: Boolean = false,
  val editions: List<BookEdition> = emptyList(),
  val accessUrl: String? = null,
  val accessPrompts: List<SiteAccessPrompt> = emptyList(),
  val isDownloadAccess: Boolean = false,
  val interactiveAccessNonce: Long = 0L,
  val lookupMessage: String? = null,
  val trackIndices: Set<Int> = emptySet(),
  val recoveryLabel: String? = null,
  val recovery: ReadAlongRecovery? = null,
  val alignmentAttempted: Boolean = false,
  val correction: SyncCorrectionState = SyncCorrectionState(),
  val canUndoCorrection: Boolean = false,
  val preparingAhead: Boolean = false,
  val syncProgress: Float? = null,
  val syncCoverage: SyncCoverageStats? = null,
  val transcribingFullTrack: Boolean = false,
) {
  val isScriptSource: Boolean get() = source == TextSyncSource.WHISPER_SCRIPT
  val canEstimate: Boolean get() = bookId != null && source == TextSyncSource.NARRATION && matchedSentences == 0 &&
    (phase == ReadAlongPhase.NEEDS_MODEL ||
      (phase == ReadAlongPhase.ERROR && recoveryLabel in setOf("Retry matching", "Retry model download")) ||
      (phase == ReadAlongPhase.READY && alignmentAttempted))
  val canChooseChapter: Boolean get() = source == TextSyncSource.NARRATION && chapters.isNotEmpty()
  val progressLabel: String? get() = when {
    modelProgress != null -> "Downloading speech model… $modelProgress%"
    searching -> lookupMessage?.takeIf { it.startsWith("Downloading ") } ?: "Searching for book text…"
    correction.phase == SyncCorrectionPhase.MATCHING -> "Matching the selected sentence… Audio can keep playing."
    phase == ReadAlongPhase.LOADING -> message?.takeIf { it.startsWith("Importing ") } ?: "Loading book text…"
    phase == ReadAlongPhase.PREPARING -> "Preparing read-along…"
    else -> null
  }
}

data class StoredReadAlongBook(val id: String, val book: EpubBook, val fileName: String, val source: TextSyncSource = TextSyncSource.NARRATION)
data class SpeechWord(val text: String, val startMs: Long, val endMs: Long)

object ReadAlongText {
  private val PARAGRAPH_BREAK_REGEX = Regex("\\r?\\n[\\t \\r]*\\n+")
  private val TOKEN_REGEX = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}]+)?")

  fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it) }

  fun sentences(book: EpubBook, identity: String): List<BookSentence> = book.chapters.flatMap { chapter ->
    val iterator = BreakIterator.getSentenceInstance(Locale.ENGLISH)
    iterator.setText(chapter.text)
    val result = ArrayList<BookSentence>()
    var start = iterator.first()
    var end = iterator.next()
    var previousTextEnd = 0
    while (end != BreakIterator.DONE) {
      val raw = chapter.text.substring(start, end)
      val text = raw.trim()
      if (text.isNotBlank()) {
        val hash = digest("$identity:${chapter.index}:$start".toByteArray())
        val contentStart = start + raw.indexOfFirst { !it.isWhitespace() }
        val contentEnd = start + raw.indexOfLast { !it.isWhitespace() } + 1
        val paragraphStart = result.isEmpty() || PARAGRAPH_BREAK_REGEX.containsMatchIn(chapter.text.substring(previousTextEnd, contentStart))
        result += BookSentence(hash.take(15).toLong(16), chapter.index, chapter.title, text, paragraphStart, contentStart, contentEnd)
        previousTextEnd = contentEnd
      }
      start = end
      end = iterator.next()
    }
    result
  }

  fun tokens(text: String): List<String> = TOKEN_REGEX
    .findAll(text.lowercase(Locale.ENGLISH).replace('’', '\'')).map { it.value }.toList()

  private val DISC_SUBDIR_REGEX = Regex(
    "^(?:cd|disc|disk|part|pt|side|tape|vol(?:ume)?)\\s*[-_.]?\\s*\\d+$",
    RegexOption.IGNORE_CASE,
  )
  private val CHAPTER_KEYWORD_REGEX = Regex(
    "(?:^|[\\s._\\-\\[\\(])(?:chapter|ch|part|pt|track|disc|disk|cd|section|prologue|epilogue|preface|foreword|afterword|intro(?:duction)?|outro|credits|interlude|act|scene)(?:[\\s._\\-\\]\\)]|\\d|$)",
    RegexOption.IGNORE_CASE,
  )
  private val LEADING_NUMBER_REGEX = Regex("^(?:[\\[\\(]?\\s*\\d{1,4}\\s*[\\]\\)]?[\\s._\\-]+|\\d{1,4}$)")
  private val TRAILING_PART_NUMBER_REGEX = Regex(
    "(?:[\\s._\\-]+(?:chapter|ch|part|pt|track|disc|disk|cd|section)?[\\s._\\-]*\\d{1,4}|\\s*\\(\\s*\\d{1,4}\\s*\\)|\\s*\\[\\s*\\d{1,4}\\s*\\])+$",
    RegexOption.IGNORE_CASE,
  )

  private fun bookGroupDirectory(directory: String): String {
    val norm = directory.replace('\\', '/').trim('/')
    if (norm.isEmpty()) return ""
    val leaf = norm.substringAfterLast('/')
    return if (DISC_SUBDIR_REGEX.matches(leaf)) {
      norm.substringBeforeLast('/', "")
    } else {
      norm
    }
  }

  private fun baseNameWithoutExt(fileName: String): String =
    fileName.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.').trim()

  private fun isChapterLikeFile(file: AudioFile): Boolean {
    val cleaned = BookTitleCleaner.cleanFileNameOrTrack(file.name)
    if (BookTitleCleaner.isGenericTrackName(cleaned)) return true
    val base = baseNameWithoutExt(file.name)
    if (CHAPTER_KEYWORD_REGEX.containsMatchIn(base)) return true
    val isSingleBookContainer = file.name.endsWith(".m4b", ignoreCase = true)
    if (!isSingleBookContainer && LEADING_NUMBER_REGEX.containsMatchIn(base)) return true
    return false
  }

  private fun commonStem(fileName: String): String {
    val base = baseNameWithoutExt(fileName).replace('_', ' ').trim()
    val stripped = TRAILING_PART_NUMBER_REGEX.replace(base, "").trim()
    return if (stripped.length >= 3 && stripped != base) stripped.lowercase(Locale.ENGLISH) else ""
  }

  fun defaultTracks(files: List<AudioFile>, currentIndex: Int): Set<Int> {
    val current = files.firstOrNull { it.index == currentIndex } ?: return setOf(currentIndex)
    val currentGroup = bookGroupDirectory(current.directory)
    val siblings = files.filter { bookGroupDirectory(it.directory) == currentGroup }
    if (siblings.size <= 1) return setOf(currentIndex)

    // Multi-disc folders (e.g. Book/CD 1/01.mp3, Book/CD 2/01.mp3) belong to one book.
    val inDiscFolder = currentGroup != current.directory.replace('\\', '/').trim('/')
    if (inDiscFolder) return siblings.map { it.index }.toSet()

    // Generic/numbered/chapter-titled files in the same book directory belong to one audiobook.
    val chapterCount = siblings.count(::isChapterLikeFile)
    if (isChapterLikeFile(current) || chapterCount >= 2 && chapterCount * 2 >= siblings.size) {
      return siblings.map { it.index }.toSet()
    }

    // Files sharing a trailing-numbered book title stem (e.g. "Helsreach - 01.mp3", "Helsreach - 02.mp3").
    val stem = commonStem(current.name)
    if (stem.isNotEmpty()) {
      val matchingStem = siblings.filter { commonStem(it.name) == stem }
      if (matchingStem.size >= 2) return matchingStem.map { it.index }.toSet()
    }

    // Distinctly named standalone files in an omnibus (e.g. "Soul Hunter.m4b", "Blood Reaver.m4b").
    return setOf(currentIndex)
  }
}

object ReadAlongTimeline {
  fun mergeWindows(windows: List<LongRange>, durationMs: Long): List<LongRange> {
    if (windows.isEmpty()) return emptyList()
    val maxMs = if (durationMs > 0L) durationMs else Long.MAX_VALUE
    val sorted = windows
      .map { it.first.coerceAtLeast(0L)..it.last.coerceAtMost(maxMs) }
      .filter { it.last > it.first }
      .sortedBy { it.first }
    if (sorted.isEmpty()) return emptyList()
    val merged = ArrayList<LongRange>(sorted.size)
    var curStart = sorted[0].first
    var curEnd = sorted[0].last
    for (i in 1 until sorted.size) {
      val next = sorted[i]
      if (next.first <= curEnd + 1_000L) {
        curEnd = maxOf(curEnd, next.last)
      } else {
        merged += curStart..curEnd
        curStart = next.first
        curEnd = next.last
      }
    }
    merged += curStart..curEnd
    return merged
  }

  fun computeSyncCoverage(
    windows: List<LongRange>,
    positionMs: Long,
    durationMs: Long,
    matchedSentences: Int,
    totalBookSentences: Int,
    isSyncingNow: Boolean,
    syncPausedReason: String?,
    syncSpeedRatio: Float? = null,
    playbackSpeed: Float = 1.0f,
  ): SyncCoverageStats {
    val merged = mergeWindows(windows, durationMs)
    val pos = positionMs.coerceAtLeast(0L)
    val containing = merged.firstOrNull { pos in it.first..it.last }
    val aheadMs = containing?.let { (it.last - pos).coerceAtLeast(0L) } ?: 0L
    val coveredMs = merged.sumOf { (it.last - it.first).coerceAtLeast(0L) }
    val trackRatio = if (durationMs > 0L) (coveredMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    return SyncCoverageStats(
      aheadSyncedMs = aheadMs,
      syncedWindowsMs = merged,
      trackDurationMs = durationMs,
      trackTimedRatio = trackRatio,
      matchedSentences = matchedSentences,
      totalBookSentences = totalBookSentences,
      isSyncingNow = isSyncingNow,
      syncPausedReason = syncPausedReason,
      syncSpeedRatio = syncSpeedRatio,
      playbackSpeed = playbackSpeed.coerceIn(0.5f, 4.0f),
    )
  }

  fun activeIndex(
    lines: List<TimedLine>,
    positionMs: Long,
    offsetMs: Long,
    maxStickyGapMs: Long = Long.MAX_VALUE,
  ): Int {
    if (lines.isEmpty()) return -1
    val targetMs = positionMs - offsetMs
    if (targetMs < 0) return -1

    // Fast binary search across timed lines
    var low = 0
    var high = lines.size - 1
    var candidate = -1

    while (low <= high) {
      val mid = (low + high).ushr(1)
      val line = lines[mid]
      if (line.isTimed) {
        if (line.startTimeMs <= targetMs) {
          candidate = mid
          low = mid + 1
        } else {
          high = mid - 1
        }
      } else {
        // Find nearest timed line on left to maintain binary search invariant
        var leftTimed = -1
        for (k in mid downTo low) {
          if (lines[k].isTimed) { leftTimed = k; break }
        }
        if (leftTimed != -1) {
          if (lines[leftTimed].startTimeMs <= targetMs) {
            candidate = maxOf(candidate, leftTimed)
            low = mid + 1
          } else {
            high = leftTimed - 1
          }
        } else {
          low = mid + 1
        }
      }
    }

    if (candidate != -1) {
      val line = lines[candidate]
      // Directly within the active spoken duration
      if (targetMs < line.endTimeMs) {
        return candidate
      }
      // Sticky tracking: remain active during pause until the next timed line starts
      var nextTimedStart = Long.MAX_VALUE
      for (j in (candidate + 1) until lines.size) {
        if (lines[j].isTimed) {
          nextTimedStart = lines[j].startTimeMs
          break
        }
      }
      if (nextTimedStart != Long.MAX_VALUE) {
        val stickyUntil = if (maxStickyGapMs != Long.MAX_VALUE && nextTimedStart - line.endTimeMs > maxStickyGapMs) {
          minOf(nextTimedStart, line.endTimeMs + 3_000L)
        } else {
          nextTimedStart
        }
        if (targetMs < stickyUntil) {
          return candidate
        }
      } else {
        // Last timed sentence: stay sticky for up to 3 seconds of trailing silence
        if (targetMs <= line.endTimeMs + 3_000L) {
          return candidate
        }
      }
    }
    return -1
  }

  fun seekPosition(line: TimedLine, offsetMs: Long): Long = (line.startTimeMs + offsetMs).coerceAtLeast(0)
  fun calibration(line: TimedLine, positionMs: Long): Long = positionMs - line.startTimeMs
}
