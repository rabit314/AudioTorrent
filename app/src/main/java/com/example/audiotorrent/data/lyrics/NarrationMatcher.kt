package com.example.audiotorrent.data.lyrics

import kotlin.math.abs

/** Local sequence alignment of recognized words to the original book, never generated book text. */
class NarrationMatcher(private val sentences: List<BookSentence>) {
  private data class Token(val value: String, val sentence: Int, val within: Int)

  private val sentenceTokenCounts = IntArray(sentences.size)
  private val sentenceFirstToken = IntArray(sentences.size) { -1 }
  private val tokens: List<Token> = buildList {
    sentences.forEachIndexed { index, sentence ->
      val parsed = normalizeTokens(ReadAlongText.tokens(sentence.text))
      sentenceTokenCounts[index] = parsed.size
      if (parsed.isNotEmpty()) sentenceFirstToken[index] = size
      parsed.forEachIndexed { within, word -> add(Token(word, index, within)) }
    }
  }
  private val trigrams = HashMap<String, MutableList<Int>>().apply {
    for (i in 0 until tokens.size - 2) getOrPut(key(tokens[i].value, tokens[i + 1].value, tokens[i + 2].value)) { ArrayList() }.add(i)
  }

  fun align(recognized: List<SpeechWord>, hintSentence: Int? = null): List<TimedLine> {
    val words = recognized.flatMap { word ->
      val parts = normalizeTokens(ReadAlongText.tokens(word.text))
      if (parts.isEmpty()) emptyList()
      else parts.mapIndexed { i, text ->
        SpeechWord(
          text,
          word.startMs + (word.endMs - word.startMs) * i / parts.size,
          word.startMs + (word.endMs - word.startMs) * (i + 1) / parts.size,
        )
      }
    }.filter { it.endMs > it.startMs }.take(600)
    if (words.size < 6 || tokens.isEmpty()) return emptyList()

    val preferred = hintSentence?.takeIf { it in sentences.indices }?.let { sentenceFirstToken[it] }?.takeIf { it >= 0 }

    // Fast path: when anchored by an active/previous sentence, align locally first without scanning whole book trigrams.
    val localFrom = preferred?.let { (it - 140).coerceAtLeast(0) } ?: 0
    val localTo = preferred?.let { (it + words.size + 260).coerceAtMost(tokens.size) } ?: 0
    val localBest = preferred?.let {
      alignWindow(words, localFrom, localTo, preferred)
    }
    val best = if (localBest != null && localBest.size >= maxOf(8, words.size / 3)) {
      localBest
    } else {
      // Repeated boilerplate alone cannot locate a passage without a chapter/previous-line anchor.
      if (hintSentence == null && (0 until words.size - 2).none { i -> trigrams[key(words[i].text, words[i + 1].text, words[i + 2].text)]?.size == 1 }) return emptyList()
      val votes = HashMap<Int, Int>()
      for (i in 0 until words.size - 2) {
        trigrams[key(words[i].text, words[i + 1].text, words[i + 2].text)]?.takeIf { it.size <= 30 }?.forEach { at ->
          val bucket = Math.floorDiv(at - i, 20)
          votes[bucket] = (votes[bucket] ?: 0) + 1
        }
      }
      val candidates = votes.entries.sortedByDescending { it.value }.take(6).map { it.key * 20 }
      val candidateAlignments = ArrayList<List<Pair<Int, Int>>>(candidates.size + 2)
      if (preferred != null) {
        localBest?.takeIf { it.isNotEmpty() }?.let { candidateAlignments += it }
        // Widen the local forward band so multi-window drift or proper-noun misrecognitions still align
        // even when exact 3-word trigrams fail.
        val wideFrom = (preferred - 200).coerceAtLeast(0)
        val wideTo = (preferred + words.size + 650).coerceAtMost(tokens.size)
        if (wideFrom < localFrom || wideTo > localTo) {
          candidateAlignments += alignWindow(words, wideFrom, wideTo, preferred)
        }
      }
      for (center in candidates) {
        candidateAlignments += alignWindow(words, (center - 100).coerceAtLeast(0), (center + words.size + 160).coerceAtMost(tokens.size), preferred)
      }
      if (candidateAlignments.isEmpty()) return emptyList()
      candidateAlignments.maxByOrNull { matches ->
        matches.size * 10_000 - (hintSentence?.let { hint -> matches.firstOrNull()?.let { abs(tokens[it.second].sentence - hint) } } ?: 0)
      } ?: return emptyList()
    }
    if (best.size < 6) return emptyList()

    val groups = best.groupBy { tokens[it.second].sentence }
    fun strictComplete(index: Int, pairs: List<Pair<Int, Int>>): Boolean {
      val count = sentenceTokenCounts[index]
      val covered = pairs.map { tokens[it.second].within }.toSet()
      if (!(count >= 3 && 0 in covered && count - 1 in covered && covered.size.toDouble() / count >= 0.70)) return false
      return isPlausibleTiming(count, words[pairs.first().first].startMs, words[pairs.last().first].endMs)
    }

    val matchedSentenceOrder = groups.keys.sorted()
    val strictConfident = groups.filter { (index, pairs) -> strictComplete(index, pairs) }.keys

    // Interior-anchored recovery: when a sentence is bracketed inside a continuous aligned passage
    // (preceding/following words in the same chapter align right next to it), recover it even if
    // Whisper dropped or misheard the first or last boundary word.
    val interiorRecovered = LinkedHashMap<Int, Pair<Long, Long>>()
    for (pos in matchedSentenceOrder.indices) {
      val sentenceIndex = matchedSentenceOrder[pos]
      if (sentenceIndex in strictConfident) continue
      val pairs = groups.getValue(sentenceIndex)
      val count = sentenceTokenCounts[sentenceIndex]
      if (count < 3) continue
      val covered = pairs.map { tokens[it.second].within }.toSet()
      val minMatched = if (count >= 5) 3 else 2
      if (covered.size < minMatched || covered.size.toDouble() / count < 0.55) continue

      val firstWithin = tokens[pairs.first().second].within
      val lastWithin = tokens[pairs.last().second].within
      val missedStart = firstWithin
      val missedEnd = (count - 1 - lastWithin).coerceAtLeast(0)

      val prevIdx = matchedSentenceOrder.getOrNull(pos - 1)
      val nextIdx = matchedSentenceOrder.getOrNull(pos + 1)
      val prevPairs = prevIdx?.takeIf {
        sentences[it].chapterIndex == sentences[sentenceIndex].chapterIndex && sentenceIndex - it in 1..2
      }?.let { groups[it] }
      val nextPairs = nextIdx?.takeIf {
        sentences[it].chapterIndex == sentences[sentenceIndex].chapterIndex && it - sentenceIndex in 1..2
      }?.let { groups[it] }

      val startAnchored = missedStart == 0 || (
        prevPairs != null &&
          missedStart <= 3 &&
          (pairs.first().first - prevPairs.last().first) in 1..(missedStart + 4) &&
          (words[pairs.first().first].startMs - words[prevPairs.last().first].endMs) in -500L..4_000L
        )
      val endAnchored = missedEnd == 0 || (
        nextPairs != null &&
          missedEnd <= 3 &&
          (nextPairs.first().first - pairs.last().first) in 1..(missedEnd + 4) &&
          (words[nextPairs.first().first].startMs - words[pairs.last().first].endMs) in -500L..4_000L
        )

      if (!startAnchored || !endAnchored) continue

      val startMs = if (missedStart == 0) {
        words[pairs.first().first].startMs
      } else {
        val prevWordIdx = prevPairs!!.last().first
        val estWordIdx = (pairs.first().first - missedStart).coerceIn(prevWordIdx + 1, pairs.first().first)
        maxOf(words[prevWordIdx].endMs, words[estWordIdx].startMs)
      }
      val endMs = if (missedEnd == 0) {
        words[pairs.last().first].endMs
      } else {
        val nextWordIdx = nextPairs!!.first().first
        val estWordIdx = (pairs.last().first + missedEnd).coerceIn(pairs.last().first, nextWordIdx - 1)
        minOf(words[nextWordIdx].startMs, words[estWordIdx].endMs)
      }
      if (isPlausibleTiming(count, startMs, endMs)) {
        interiorRecovered[sentenceIndex] = startMs to endMs
      }
    }

    // Acoustic single-boundary-word recovery: when a long sentence (>= 5 words, >= 75% matched)
    // misses at most 1 word at the start or end (e.g. a misheard proper noun at a window edge),
    // recover using an actual unassigned adjacent SpeechWord rather than dropping the whole sentence.
    val assignedWordIndices = HashSet<Int>(best.size).apply {
      best.forEach { add(it.first) }
    }
    for (sentenceIndex in matchedSentenceOrder) {
      if (sentenceIndex in strictConfident || sentenceIndex in interiorRecovered) continue
      val pairs = groups.getValue(sentenceIndex)
      val count = sentenceTokenCounts[sentenceIndex]
      if (count < 5) continue
      val covered = pairs.map { tokens[it.second].within }.toSet()
      if (covered.size < 4 || covered.size.toDouble() / count < 0.75) continue

      val missedStart = tokens[pairs.first().second].within
      val missedEnd = (count - 1 - tokens[pairs.last().second].within).coerceAtLeast(0)
      if (missedStart > 1 || missedEnd > 1) continue

      val startMs = if (missedStart == 0) {
        words[pairs.first().first].startMs
      } else {
        val prevWordIdx = pairs.first().first - 1
        if (prevWordIdx < 0 || prevWordIdx in assignedWordIndices) continue
        val gap = words[pairs.first().first].startMs - words[prevWordIdx].endMs
        if (gap !in -300L..1_500L) continue
        words[prevWordIdx].startMs
      }

      val endMs = if (missedEnd == 0) {
        words[pairs.last().first].endMs
      } else {
        val nextWordIdx = pairs.last().first + 1
        if (nextWordIdx >= words.size || nextWordIdx in assignedWordIndices) continue
        val gap = words[nextWordIdx].startMs - words[pairs.last().first].endMs
        if (gap !in -300L..1_500L) continue
        words[nextWordIdx].endMs
      }

      if (isPlausibleTiming(count, startMs, endMs)) {
        interiorRecovered[sentenceIndex] = startMs to endMs
        if (missedStart == 1) assignedWordIndices.add(pairs.first().first - 1)
        if (missedEnd == 1) assignedWordIndices.add(pairs.last().first + 1)
      }
    }

    val confident = HashSet<Int>(strictConfident.size + interiorRecovered.size).apply {
      addAll(strictConfident)
      addAll(interiorRecovered.keys)
    }

    // Iteratively anchor short 1..2-token sentences (e.g. dialogue "Wait." "No!") next to confident neighbors.
    var addedShort = true
    while (addedShort) {
      addedShort = false
      for ((sentenceIndex, pairs) in groups) {
        if (sentenceIndex in confident) continue
        val tokenCount = sentenceTokenCounts[sentenceIndex]
        val covered = pairs.map { tokens[it.second].within }.toSet()
        if (tokenCount !in 1..2 || covered.size != tokenCount) continue
        if (!isPlausibleTiming(tokenCount, words[pairs.first().first].startMs, words[pairs.last().first].endMs)) continue
        val anchored = confident.any { neighbor ->
          if (abs(neighbor - sentenceIndex) != 1 || sentences[neighbor].chapterIndex != sentences[sentenceIndex].chapterIndex) false
          else {
            val adjacent = groups.getValue(neighbor)
            val before = if (neighbor < sentenceIndex) adjacent.last().first else pairs.last().first
            val after = if (neighbor < sentenceIndex) pairs.first().first else adjacent.first().first
            after - before in 1..3 && words[after].startMs - words[before].endMs in -500L..2000L
          }
        }
        if (anchored) {
          confident.add(sentenceIndex)
          addedShort = true
        }
      }
    }

    return groups.mapNotNull { (sentenceIndex, pairs) ->
      if (sentenceIndex !in confident) return@mapNotNull null
      val bounds = interiorRecovered[sentenceIndex]
      val startMs = bounds?.first ?: words[pairs.first().first].startMs
      val endMs = bounds?.second ?: words[pairs.last().first].endMs
      if (!isPlausibleTiming(sentenceTokenCounts[sentenceIndex], startMs, endMs)) return@mapNotNull null
      TimedLine(sentences[sentenceIndex].id, startMs, endMs, sentences[sentenceIndex].text)
    }.sortedBy { it.startTimeMs }
  }

  private fun alignWindow(words: List<SpeechWord>, from: Int, to: Int, preferred: Int?, depth: Int = 0): List<Pair<Int, Int>> {
    if (from >= to) return emptyList()
    val width = to - from + 1
    val scores = Array(words.size + 1) { IntArray(width) }
    var best = 0; var bi = 0; var bj = 0
    for (i in 1..words.size) {
      val w = words[i - 1].text
      val prevRow = scores[i - 1]
      val curRow = scores[i]
      for (j in 1 until width) {
        val diag = prevRow[j - 1] + tokenScore(w, tokens[from + j - 1].value)
        val score = maxOf(0, diag, prevRow[j] - 2, curRow[j - 1] - 2)
        curRow[j] = score
        if (score > best || (score == best && preferred != null && abs(from + j - i - preferred) < abs(from + bj - bi - preferred))) {
          best = score; bi = i; bj = j
        }
      }
    }
    val pairs = ArrayList<Pair<Int, Int>>()
    var i = bi; var j = bj
    while (i > 0 && j > 0 && scores[i][j] > 0) {
      val matchScore = tokenScore(words[i - 1].text, tokens[from + j - 1].value)
      when (scores[i][j]) {
        scores[i - 1][j - 1] + matchScore -> {
          if (matchScore > 0) pairs += (i - 1) to (from + j - 1)
          i--; j--
        }
        scores[i - 1][j] - 2 -> i--
        else -> j--
      }
    }
    val core = pairs.asReversed()
    if (core.size < 6 || depth >= 3) return core
    val first = core.first(); val last = core.last()
    // A long spoken-only introduction/gap can reset local alignment. Recover ordered evidence on
    // either side of the best island instead of discarding it or timing the unspoken book gap.
    val prefix = if (first.first >= 6 && first.second - from >= 6)
      alignWindow(words.subList(0, first.first), from, first.second, preferred, depth + 1).takeIf { it.size >= 6 }.orEmpty() else emptyList()
    val suffixStart = last.first + 1
    val suffix = if (words.size - suffixStart >= 6 && to - last.second - 1 >= 6)
      alignWindow(words.subList(suffixStart, words.size), last.second + 1, to, preferred, depth + 1)
        .takeIf { it.size >= 6 }.orEmpty().map { it.first + suffixStart to it.second } else emptyList()
    return prefix + core + suffix
  }

  private fun key(a: String, b: String, c: String) = "$a\u0001$b\u0001$c"

  companion object {
    internal const val MAX_PLAUSIBLE_WORDS_PER_SEC = 8.5

    /**
     * Rejects physically impossible compressed timestamps (e.g. Whisper prompt echoes or segment-edge
     * hallucination bursts where 6-15 words are stamped inside 150-500ms). Decoded 16kHz PCM is
     * always at 1.0x narration speed regardless of ExoPlayer playback speed.
     */
    internal fun isPlausibleTiming(tokenCount: Int, startMs: Long, endMs: Long): Boolean {
      val durationMs = endMs - startMs
      if (durationMs <= 0L || tokenCount <= 0) return false
      return when {
        tokenCount >= 4 -> tokenCount / (durationMs / 1000.0) <= MAX_PLAUSIBLE_WORDS_PER_SEC
        tokenCount == 3 -> durationMs >= 260L
        tokenCount == 2 -> durationMs >= 160L
        else -> durationMs >= 80L
      }
    }

    private val CONTRACTIONS = mapOf(
      "don't" to listOf("do", "not"),
      "doesn't" to listOf("does", "not"),
      "didn't" to listOf("did", "not"),
      "can't" to listOf("cannot"),
      "won't" to listOf("will", "not"),
      "isn't" to listOf("is", "not"),
      "aren't" to listOf("are", "not"),
      "wasn't" to listOf("was", "not"),
      "weren't" to listOf("were", "not"),
      "hasn't" to listOf("has", "not"),
      "haven't" to listOf("have", "not"),
      "hadn't" to listOf("had", "not"),
      "couldn't" to listOf("could", "not"),
      "wouldn't" to listOf("would", "not"),
      "shouldn't" to listOf("should", "not"),
      "mustn't" to listOf("must", "not"),
      "i'm" to listOf("i", "am"),
      "you're" to listOf("you", "are"),
      "we're" to listOf("we", "are"),
      "they're" to listOf("they", "are"),
      "i've" to listOf("i", "have"),
      "you've" to listOf("you", "have"),
      "we've" to listOf("we", "have"),
      "they've" to listOf("they", "have"),
      "i'll" to listOf("i", "will"),
      "you'll" to listOf("you", "will"),
      "he'll" to listOf("he", "will"),
      "she'll" to listOf("she", "will"),
      "we'll" to listOf("we", "will"),
      "they'll" to listOf("they", "will"),
      "it'll" to listOf("it", "will"),
      "i'd" to listOf("i", "would"),
      "you'd" to listOf("you", "would"),
      "he'd" to listOf("he", "would"),
      "she'd" to listOf("she", "would"),
      "we'd" to listOf("we", "would"),
      "they'd" to listOf("they", "would"),
      "it's" to listOf("it", "is"),
      "that's" to listOf("that", "is"),
      "there's" to listOf("there", "is"),
      "he's" to listOf("he", "is"),
      "she's" to listOf("she", "is"),
      "what's" to listOf("what", "is"),
      "who's" to listOf("who", "is"),
      "here's" to listOf("here", "is"),
      "where's" to listOf("where", "is"),
      "when's" to listOf("when", "is"),
      "why's" to listOf("why", "is"),
      "how's" to listOf("how", "is"),
      "let's" to listOf("let", "us"),
      "could've" to listOf("could", "have"),
      "would've" to listOf("would", "have"),
      "should've" to listOf("should", "have"),
      "might've" to listOf("might", "have"),
      "must've" to listOf("must", "have"),
      "that'll" to listOf("that", "will"),
      "there'll" to listOf("there", "will"),
      "who'll" to listOf("who", "will"),
      "there'd" to listOf("there", "would"),
      "that'd" to listOf("that", "would"),
      "needn't" to listOf("need", "not"),
      "shan't" to listOf("shall", "not"),
    )

    private val NUMBER_WORDS = mapOf(
      "0" to "zero", "1" to "one", "2" to "two", "3" to "three", "4" to "four",
      "5" to "five", "6" to "six", "7" to "seven", "8" to "eight", "9" to "nine",
      "10" to "ten", "11" to "eleven", "12" to "twelve", "13" to "thirteen", "14" to "fourteen",
      "15" to "fifteen", "16" to "sixteen", "17" to "seventeen", "18" to "eighteen", "19" to "nineteen",
      "20" to "twenty", "30" to "thirty", "40" to "forty", "50" to "fifty",
      "60" to "sixty", "70" to "seventy", "80" to "eighty", "90" to "ninety",
      "100" to "hundred", "1000" to "thousand",
    )

    internal fun normalizeTokens(raw: List<String>): List<String> {
      if (raw.isEmpty()) return emptyList()
      val out = ArrayList<String>(raw.size)
      for (tok in raw) {
        val expanded = CONTRACTIONS[tok]
        if (expanded != null) {
          out.addAll(expanded)
        } else {
          out.add(NUMBER_WORDS[tok] ?: tok)
        }
      }
      return out
    }

    internal fun tokenScore(a: String, b: String): Int {
      if (a == b) return 3
      val la = a.length
      val lb = b.length
      if (la < 5 || lb < 5) return -3
      val maxDist = if (minOf(la, lb) >= 8) 2 else 1
      if (abs(la - lb) > maxDist) return -3
      if (a[0] != b[0] && a[la - 1] != b[lb - 1]) return -3
      return if (editDistanceAtMost(a, b, maxDist)) 2 else -3
    }

    private fun editDistanceAtMost(a: String, b: String, maxDist: Int): Boolean {
      val m = a.length
      val n = b.length
      var prev = IntArray(n + 1) { it }
      var curr = IntArray(n + 1)
      for (i in 1..m) {
        val from = (i - maxDist).coerceAtLeast(1)
        val to = (i + maxDist).coerceAtMost(n)
        curr[0] = i
        var rowMin = i
        if (from > 1) curr[from - 1] = maxDist + 1
        for (j in from..to) {
          val cost = if (a[i - 1] == b[j - 1]) 0 else 1
          val best = minOf(
            prev[j] + 1,
            curr[j - 1] + 1,
            prev[j - 1] + cost,
          )
          curr[j] = best
          if (best < rowMin) rowMin = best
        }
        if (to < n) curr[to + 1] = maxDist + 1
        if (rowMin > maxDist) return false
        val tmp = prev; prev = curr; curr = tmp
      }
      return prev[n] <= maxDist
    }
  }
}
