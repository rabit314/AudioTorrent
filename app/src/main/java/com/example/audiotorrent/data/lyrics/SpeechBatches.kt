package com.example.audiotorrent.data.lyrics

internal data class SpeechBatch(val startSample: Int, val endSample: Int) {
  val startMs: Long get() = startSample / 16L
  val endMs: Long get() = endSample / 16L
}

/** Batch planner and seam merger for bounded Whisper windows. */
internal object SpeechBatches {
  fun plan(samples: Int, focusMs: Long): List<SpeechBatch> {
    if (samples <= 0) return emptyList()
    val size = 12 * 16_000
    val starts = buildList {
      var at = 0
      while (at < samples) {
        add(SpeechBatch(at, minOf(at + size, samples)))
        if (at + size >= samples) break
        at += 9 * 16_000
      }
    }
    return starts.sortedBy { kotlin.math.abs((it.startMs + it.endMs) / 2 - focusMs) }
  }

  /**
   * Splits a full decode window (e.g. 24s) into chronological chunks <= 13s so each call stays within
   * Whisper's fast `audio_ctx=768` envelope while preserving 2s acoustic overlap across the midpoint.
   */
  fun planBalanced(samples: Int, maxBatchSeconds: Int = 13, overlapSeconds: Int = 2): List<SpeechBatch> {
    if (samples <= 0) return emptyList()
    val maxSamples = maxBatchSeconds * 16_000
    if (samples <= maxSamples) return listOf(SpeechBatch(0, samples))
    val overlapSamples = overlapSeconds * 16_000
    val twoChunkLimit = (maxBatchSeconds * 2 - overlapSeconds) * 16_000
    if (samples <= twoChunkLimit) {
      val mid = samples / 2
      val halfOverlap = overlapSamples / 2
      return listOf(
        SpeechBatch(0, minOf(samples, mid + halfOverlap)),
        SpeechBatch(maxOf(0, mid - halfOverlap), samples),
      )
    }
    val step = maxOf(16_000, maxSamples - overlapSamples)
    return buildList {
      var at = 0
      while (at < samples) {
        add(SpeechBatch(at, minOf(at + maxSamples, samples)))
        if (at + maxSamples >= samples) break
        at += step
      }
    }
  }

  fun planFocusBalanced(
    samples: Int,
    focusMs: Long,
    maxBatchSeconds: Int = 13,
    overlapSeconds: Int = 2,
  ): List<SpeechBatch> =
    planBalanced(samples, maxBatchSeconds, overlapSeconds)
      .sortedBy { kotlin.math.abs((it.startMs + it.endMs) / 2 - focusMs) }

  fun merge(completed: Map<SpeechBatch, List<SpeechWord>>): List<SpeechWord> {
    if (completed.isEmpty()) return emptyList()
    val ordered = completed.keys.sortedBy { it.startSample }
    val merged = completed.getValue(ordered[0])
      .filter { it.endMs > it.startMs }
      .sortedBy { it.startMs }
      .toMutableList()
    for (index in 1 until ordered.size) {
      val prevBatch = ordered[index - 1]
      val currBatch = ordered[index]
      val curr = completed.getValue(currBatch)
        .filter { it.endMs > it.startMs }
        .sortedBy { it.startMs }
      if (curr.isEmpty()) continue
      if (merged.isEmpty()) {
        merged.addAll(curr)
        continue
      }
      val overlapStart = currBatch.startMs
      val overlapEnd = prevBatch.endMs
      if (overlapEnd <= overlapStart) {
        merged.addAll(curr)
        continue
      }
      val mid = (overlapEnd + overlapStart) / 2L
      val anchor = findOverlapAnchor(merged, curr, overlapStart, overlapEnd, mid)
      if (anchor != null) {
        val (prevIdx, currIdx) = anchor
        val prevMid = (merged[prevIdx].startMs + merged[prevIdx].endMs) / 2L
        if (prevMid <= mid) {
          if (prevIdx + 1 < merged.size) merged.subList(prevIdx + 1, merged.size).clear()
          if (currIdx + 1 < curr.size) merged.addAll(curr.subList(currIdx + 1, curr.size))
        } else {
          merged.subList(prevIdx, merged.size).clear()
          merged.addAll(curr.subList(currIdx, curr.size))
        }
      } else {
        // Fallback when no normalized token matches across the overlap: cut at midpoint with seam dedup.
        val keptPrev = merged.filter { (it.startMs + it.endMs) / 2L < mid }
        val keptCurr = curr.filter { (it.startMs + it.endMs) / 2L >= mid }
        merged.clear()
        merged.addAll(keptPrev)
        if (merged.isNotEmpty() && keptCurr.isNotEmpty()) {
          val tailNorm = TranscriptAssembler.normalizedToken(merged.last().text)
          val firstNorm = TranscriptAssembler.normalizedToken(keptCurr.first().text)
          val seamGap = keptCurr.first().startMs - merged.last().endMs
          if (tailNorm.isNotEmpty() && tailNorm == firstNorm && seamGap <= 450L) {
            merged.addAll(keptCurr.drop(1))
            continue
          }
        }
        merged.addAll(keptCurr)
      }
    }
    return merged.sortedBy { it.startMs }
  }

  private fun findOverlapAnchor(
    prev: List<SpeechWord>,
    curr: List<SpeechWord>,
    overlapStartMs: Long,
    overlapEndMs: Long,
    midMs: Long,
  ): Pair<Int, Int>? {
    val minMs = overlapStartMs - 250L
    val maxMs = overlapEndMs + 250L
    val prevCandidates = ArrayList<Int>()
    for (i in prev.indices) {
      val m = (prev[i].startMs + prev[i].endMs) / 2L
      if (m in minMs..maxMs) prevCandidates += i
    }
    val currCandidates = ArrayList<Int>()
    for (j in curr.indices) {
      val m = (curr[j].startMs + curr[j].endMs) / 2L
      if (m in minMs..maxMs) currCandidates += j
    }
    if (prevCandidates.isEmpty() || currCandidates.isEmpty()) return null

    var bestPrev = -1
    var bestCurr = -1
    var bestScore = Long.MIN_VALUE
    for (i in prevCandidates) {
      val pNorm = TranscriptAssembler.normalizedToken(prev[i].text)
      if (pNorm.isEmpty()) continue
      val pMid = (prev[i].startMs + prev[i].endMs) / 2L
      for (j in currCandidates) {
        val cNorm = TranscriptAssembler.normalizedToken(curr[j].text)
        if (cNorm != pNorm) continue
        val cMid = (curr[j].startMs + curr[j].endMs) / 2L
        val diff = kotlin.math.abs(pMid - cMid)
        if (diff > 650L) continue
        var runBonus = 0L
        if (i + 1 < prev.size && j + 1 < curr.size) {
          val pNext = TranscriptAssembler.normalizedToken(prev[i + 1].text)
          val cNext = TranscriptAssembler.normalizedToken(curr[j + 1].text)
          if (pNext.isNotEmpty() && pNext == cNext) {
            runBonus += 2_000L
            if (i + 2 < prev.size && j + 2 < curr.size) {
              val pNext2 = TranscriptAssembler.normalizedToken(prev[i + 2].text)
              val cNext2 = TranscriptAssembler.normalizedToken(curr[j + 2].text)
              if (pNext2.isNotEmpty() && pNext2 == cNext2) runBonus += 2_000L
            }
          }
        }
        val distFromMid = kotlin.math.abs((pMid + cMid) / 2L - midMs)
        val score = runBonus - distFromMid - diff
        if (score > bestScore) {
          bestScore = score
          bestPrev = i
          bestCurr = j
        }
      }
    }
    return if (bestPrev >= 0) bestPrev to bestCurr else null
  }
}
