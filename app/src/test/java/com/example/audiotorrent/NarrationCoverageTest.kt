package com.example.audiotorrent

import com.example.audiotorrent.data.lyrics.*
import org.junit.Assert.*
import org.junit.Test

class NarrationCoverageTest {
  private fun sentence(id: Long, text: String) = BookSentence(id, 1, "Fixture", text)
  private fun words(text: String) = ReadAlongText.tokens(text).mapIndexed { i, word -> SpeechWord(word, i * 200L, i * 200L + 180) }

  @Test fun separateSpokenIslandsSurviveLongNarratorOnlyGaps() {
    val first = "The little boat moved slowly across the quiet water."
    val second = "A bright moon appeared above the distant hills."
    val omitted = "This printed heading is never read aloud in the recording."
    val recognized = words(first + " " + (1..45).joinToString(" ") { "unrelated" } + " " + second)
    val matched = NarrationMatcher(listOf(sentence(1, first), sentence(2, omitted), sentence(3, second))).align(recognized)
    assertEquals(listOf(1L, 3L), matched.map { it.id })
    assertTrue(matched.first().endTimeMs < matched.last().startTimeMs)
  }

  @Test fun shortFragmentsNeedExactRecognitionAndAnAdjacentConfidentAnchor() {
    val preceding = "He pressed against the door pressure"
    val short = "pad."
    val next = "Then the enormous doors slammed shut behind them."
    val matcher = NarrationMatcher(listOf(sentence(1, preceding), sentence(2, short), sentence(3, next)))
    assertEquals(listOf(1L, 2L, 3L), matcher.align(words("$preceding $short $next")).map { it.id })
    assertEquals(listOf(1L, 3L), matcher.align(words("$preceding $next")).map { it.id })
    assertTrue(NarrationMatcher(listOf(sentence(2, short))).align(words("pad")).isEmpty())
  }

  @Test fun printedOnlySentencesAndMissingBoundariesNeverReceiveGuessedTimings() {
    val lines = listOf(sentence(1, "The little boat moved slowly across the quiet water."),
      sentence(2, "A printed paragraph omitted from the recording."), sentence(3, "A bright moon appeared above the distant hills."))
    assertEquals(listOf(1L, 3L), NarrationMatcher(lines).align(words(lines[0].text + " " + lines[2].text)).map { it.id })
    assertTrue(NarrationMatcher(listOf(lines[0])).align(words("moved slowly across the quiet water")).isEmpty())
  }

  @Test fun contractionsNumbersAndMinorProperNounTyposKeepSyncContinuous() {
    val lines = listOf(
      sentence(1, "Grimaldus didn't hesitate when 20 armoured warriors stepped forward."),
      sentence(2, "He'd sworn to hold Helsreach against the coming storm."),
    )
    val spoken = words(
      "Grimoldus did not hesitate when twenty armored warriors stepped forward " +
        "He would sworn to hold Helsrech against the coming storm"
    )
    val matched = NarrationMatcher(lines).align(spoken)
    assertEquals(listOf(1L, 2L), matched.map { it.id })
    assertTrue(matched[0].endTimeMs < matched[1].startTimeMs)
  }

  @Test fun interiorSentencesRecoverWhenWhisperDropsBoundaryWordsInContinuousPassage() {
    val lines = listOf(
      sentence(1, "The iron gates shuddered beneath the heavy artillery barrage."),
      sentence(2, "Soldiers rushed along the rain slick battlements with rifles raised."),
      sentence(3, "Smoke drifted across the courtyard and hid the broken banners."),
      sentence(4, "A distant horn echoed through the darkened city streets."),
    )
    // Sentence 2 loses its first word ("Soldiers"), Sentence 3 loses its last word ("banners").
    val spoken = words(
      "The iron gates shuddered beneath the heavy artillery barrage " +
        "rushed along the rain slick battlements with rifles raised " +
        "Smoke drifted across the courtyard and hid the broken " +
        "A distant horn echoed through the darkened city streets"
    )
    val matched = NarrationMatcher(lines).align(spoken)
    assertEquals(listOf(1L, 2L, 3L, 4L), matched.map { it.id })
    for (i in 0 until matched.lastIndex) {
      assertTrue("Timings must remain monotonic at $i", matched[i].endTimeMs <= matched[i + 1].startTimeMs)
    }
  }

  @Test fun consecutiveShortDialogueLinesAnchorInsideConfidentParagraph() {
    val lines = listOf(
      sentence(1, "The officer peered over the crumbling parapet into the fog."),
      sentence(2, "Wait."),
      sentence(3, "Hold fire!"),
      sentence(4, "Nobody moved until the shadow stepped into the lantern light."),
    )
    val spoken = words(lines.joinToString(" ") { it.text })
    val matched = NarrationMatcher(lines).align(spoken)
    assertEquals(listOf(1L, 2L, 3L, 4L), matched.map { it.id })
  }

  @Test fun compressedHallucinatedBurstsAreRejectedWhileRealNarrationMatches() {
    val hallucinated1 = "So many things are just habits now."
    val hallucinated2 = "He gets back to his feet."
    val shortEcho = "Seven."
    val realSpoken = "The grav field is off kilter and feels strangely light."
    val lines = listOf(
      sentence(1, hallucinated1),
      sentence(2, hallucinated2),
      sentence(3, shortEcho),
      sentence(4, realSpoken),
    )
    // Simulate Whisper echoing upcoming prompt sentences in 30ms/word bursts (~33 w/s) at window start,
    // followed by normal human narration (~3.3 w/s).
    val burstTokens = ReadAlongText.tokens("$hallucinated1 $hallucinated2 $shortEcho")
    val burstWords = burstTokens.mapIndexed { i, w -> SpeechWord(w, 178_560L + i * 30L, 178_560L + i * 30L + 25L) }
    val realTokens = ReadAlongText.tokens(realSpoken)
    val realWords = realTokens.mapIndexed { i, w -> SpeechWord(w, 201_000L + i * 300L, 201_000L + i * 300L + 260L) }

    val matched = NarrationMatcher(lines).align(burstWords + realWords)
    assertEquals(listOf(4L), matched.map { it.id })
    assertTrue(NarrationMatcher.isPlausibleTiming(7, 178_560L, 181_000L))
    assertFalse(NarrationMatcher.isPlausibleTiming(7, 178_560L, 178_790L))
    assertFalse(NarrationMatcher.isPlausibleTiming(1, 139_320L, 139_380L))
    assertTrue(NarrationMatcher.isPlausibleTiming(3, 332_530L, 333_000L))
  }

  @Test fun acousticBoundaryRecoveryRescuesMisheardProperNounWithoutInventingCutoffBoundaries() {
    val lines = listOf(
      sentence(1, "Vorx watched the rusted plague ship drift past the orbital defense platforms."),
      sentence(2, "He could've sworn the cold iron hull belonged to Astartes."),
    )
    // Misheard first proper noun ("Vorx" -> "Vorks") and misheard last proper noun ("Astartes" -> "astardis")
    // plus spoken contraction ("could have") — real spoken boundary words exist right at the edges.
    val spoken = words(
      "Vorks watched the rusted plague ship drift past the orbital defense platforms " +
        "He could have sworn the cold iron hull belonged to astardis"
    )
    val matched = NarrationMatcher(lines).align(spoken)
    assertEquals(listOf(1L, 2L), matched.map { it.id })
    assertEquals(0L, matched[0].startTimeMs)
    assertEquals(spoken.last().endMs, matched[1].endTimeMs)

    // Cut-off audio missing its first word (no spoken word precedes "watched") must STILL be rejected.
    val cutoff = words("watched the rusted plague ship drift past the orbital defense platforms")
    assertTrue(NarrationMatcher(listOf(lines[0])).align(cutoff).isEmpty())
  }

  @Test fun expandedLocalDriftRecoveryFindsPassageAheadWhenProperNounsBreakTrigrams() {
    val filler = (1..45).map { i ->
      sentence(i.toLong(), "Ordinary hallway passage number $i continued onward without revealing any notable secret.")
    }
    val targetText = "Khorne blessed Vorx beneath Nurgle while Mortarion watched Typhus march across Barbarus."
    val target = sentence(100L, targetText)
    val matcher = NarrationMatcher(filler + target)
    // Every 3rd token is a fantasy proper noun slightly mangled so exact 3-word trigrams fail,
    // and the target sits > 350 tokens ahead of hintSentence = 0.
    val recognized = words("Corn blessed Vorx beneath Nurgul while Mortarion watched Tyfus march across Barbarys")
    val matched = matcher.align(recognized, hintSentence = 0)
    assertEquals(listOf(100L), matched.map { it.id })
  }
}
