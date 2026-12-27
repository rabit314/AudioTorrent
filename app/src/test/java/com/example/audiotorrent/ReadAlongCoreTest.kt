package com.example.audiotorrent

import androidx.compose.ui.graphics.luminance
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.lyrics.*
import com.example.audiotorrent.theme.ReaderThemePreset
import com.example.audiotorrent.theme.TextContrast
import com.example.audiotorrent.theme.ThemeAccent
import com.example.audiotorrent.theme.ThemeAppearance
import com.example.audiotorrent.theme.ThemeMode
import com.example.audiotorrent.theme.appColorSchemeFor
import com.example.audiotorrent.theme.buildReaderPalette
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ReadAlongCoreTest {
  private fun epub(entries: Map<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
    ZipOutputStream(out).use { zip -> entries.forEach { (name, text) -> zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() } }
  }.toByteArray()

  @Test fun epub3SpineNavAndRelativePathsArePreserved() {
    val data = epub(mapOf(
      "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/package.opf'/></rootfiles></container>",
      "OPS/package.opf" to """<package><metadata><dc:title>Sample &amp; More</dc:title><dc:creator>Author</dc:creator></metadata><manifest><item id='b' href='text/b.xhtml'/><item id='a' href='text/a.xhtml'/><item id='nav' href='nav/toc.xhtml' properties='nav'/></manifest><spine><itemref idref='a'/><itemref idref='b'/></spine></package>""",
      "OPS/nav/toc.xhtml" to "<nav><a href='../text/a.xhtml#start'>First chapter</a><a href='../text/b.xhtml'>Second chapter</a></nav>",
      "OPS/text/a.xhtml" to "<html><body><p>Short text.</p><p>Another paragraph &mdash; with entities.</p></body></html>",
      "OPS/text/b.xhtml" to "<html><body><p>The second chapter has readable text.</p></body></html>",
    ))
    val book = EpubStructureParser.parse(data.inputStream())
    assertEquals("Sample & More", book.title)
    assertEquals(listOf("First chapter", "Second chapter"), book.chapters.map { it.title })
    assertEquals(listOf("a", "b"), book.chapters.map { it.id })
    assertTrue(book.chapters.first().text.contains("—"))
    assertTrue(book.chapters.first().text.contains("\n\n"))
  }

  @Test fun displayNameCanBeOpaqueWhenMimeAndMagicIdentifyEpub() {
    val data = epub(mapOf("META-INF/container.xml" to "<container/>"))
    assertEquals(TextSyncSource.NARRATION, BookImport.source(data, "document:927", "application/epub+zip"))
  }

  @Test fun htmlDownloadIsNeverImportedAsBookText() {
    assertThrows(IllegalArgumentException::class.java) { BookImport.source("<!doctype html><html>Sign in</html>".toByteArray(), "book.epub", "application/epub+zip") }
  }

  @Test fun unsupportedAndOversizeImportsFailClearly() {
    assertEquals(TextSyncSource.NARRATION, BookImport.source("%PDF-1.4".toByteArray(), "book.pdf", "application/pdf"))
    assertThrows(IllegalStateException::class.java) { BookImport.source("AT&TFORM".toByteArray(), "book.djvu", "image/vnd.djvu") }
    assertThrows(IllegalArgumentException::class.java) { BookImport.read(ByteArray(10).inputStream(), 5) }
    assertThrows(IllegalArgumentException::class.java) { BookImport.read(ByteArray(0).inputStream()) }
  }

  @Test fun sentenceIdentitySurvivesReloadAndDiffersBetweenBooks() {
    val book = EpubBook("Test", "Author", listOf(EpubChapter(1, "one", "one.xhtml", "One", "First sentence is here. Second sentence follows.", 8)))
    val first = ReadAlongText.sentences(book, "book-a")
    assertEquals(first, ReadAlongText.sentences(book, "book-a"))
    assertEquals(2, first.size)
    assertNotEquals(first.first().id, ReadAlongText.sentences(book, "book-b").first().id)
  }

  @Test fun omnibusNamedFilesDoNotShareTextByDefault() {
    val files = listOf(audio(2, "Night Lords/Soul Hunter.m4b"), audio(5, "Night Lords/Blood Reaver.m4b"))
    assertEquals(setOf(2), ReadAlongText.defaultTracks(files, 2))
  }

  @Test fun chapterTracksShareOnlyTheirOwnDirectory() {
    val files = listOf(audio(2, "Omnibus/Book A/Chapter 1.mp3"), audio(5, "Omnibus/Book A/Chapter 2.mp3"), audio(9, "Omnibus/Book B/Chapter 1.mp3"))
    assertEquals(setOf(2, 5), ReadAlongText.defaultTracks(files, 2))
  }

  @Test fun titledNumberedChaptersAndMultiDiscFoldersPreserveBookAcrossChapters() {
    val titled = listOf(
      audio(0, "Helsreach/01 - Prologue.mp3"),
      audio(1, "Helsreach/02 - Chapter One - The Dock.mp3"),
      audio(2, "Helsreach/03 - Epilogue.mp3"),
    )
    assertEquals(setOf(0, 1, 2), ReadAlongText.defaultTracks(titled, 0))
    assertEquals(setOf(0, 1, 2), ReadAlongText.defaultTracks(titled, 1))

    val prefixed = listOf(
      audio(10, "Helsreach/Helsreach - 01.mp3"),
      audio(11, "Helsreach/Helsreach - 02.mp3"),
      audio(12, "Helsreach/Helsreach - 03.mp3"),
    )
    assertEquals(setOf(10, 11, 12), ReadAlongText.defaultTracks(prefixed, 10))

    val multiDisc = listOf(
      audio(20, "Helsreach/CD 1/01 - Intro.mp3"),
      audio(21, "Helsreach/CD 1/02 - The Siege.mp3"),
      audio(22, "Helsreach/CD 2/01 - The Wall.mp3"),
      audio(23, "Other Book/01.mp3"),
    )
    assertEquals(setOf(20, 21, 22), ReadAlongText.defaultTracks(multiDisc, 20))
  }

  @Test fun gapInterpolationNeverMutatesRealTimingsAndChecksSpeechPace() {
    val sentences = listOf(
      BookSentence(1L, 1, "Ch 1", "First anchored sentence right here."),
      BookSentence(2L, 1, "Ch 1", "Missed middle sentence with six words."),
      BookSentence(3L, 1, "Ch 1", "Another missed sentence with six words."),
      BookSentence(4L, 1, "Ch 1", "Final anchored sentence right after."),
    )
    val counts = IntArray(sentences.size) { ReadAlongText.tokens(sentences[it].text).size }
    val real = linkedMapOf(
      1L to TimedLine(1L, 0L, 2_000L, ""),
      4L to TimedLine(4L, 8_000L, 10_000L, ""),
    )
    val derived = ReadAlongRepository.computeInterpolatedGaps(sentences, counts, real)
    assertEquals(2, real.size) // Real acoustic timings map must never be polluted by guesses.
    assertTrue(2L in derived && 3L in derived)
    assertTrue(derived.getValue(2L).startTimeMs >= 2_000L)
    assertTrue(derived.getValue(3L).endTimeMs <= 8_000L)

    // Unrealistic pace (12 words squeezed into 500ms = 24 words/sec -> likely omitted text) must NOT interpolate.
    val omittedGap = linkedMapOf(
      1L to TimedLine(1L, 0L, 2_000L, ""),
      4L to TimedLine(4L, 2_500L, 4_500L, ""),
    )
    assertTrue(ReadAlongRepository.computeInterpolatedGaps(sentences, counts, omittedGap).isEmpty())
  }

  @Test fun correctionIsAppliedOnceToSelectionAndSeeking() {
    val line = TimedLine(1, 90_000, 95_000, "At a page boundary.")
    assertEquals(5_000, ReadAlongTimeline.calibration(line, 95_000))
    assertEquals(95_000, ReadAlongTimeline.seekPosition(line, 5_000))
    assertEquals(0, ReadAlongTimeline.activeIndex(listOf(line), 95_001, 5_000))
    assertEquals(-1, ReadAlongTimeline.activeIndex(listOf(line), 94_999, 5_000))
    assertEquals(5_000, ReadAlongTimeline.calibration(line, 95_000))
  }

  @Test fun untimedTextCannotBecomeActive() {
    assertEquals(-1, ReadAlongTimeline.activeIndex(listOf(TimedLine(1, -1, -1, "Unknown timing")), 0, 0))
  }

  @Test fun narrationFindsLaterChaptersAndIgnoresIntroductions() {
    val sentences = listOf(
      BookSentence(1, 1, "First", "A completely different chapter starts in the forest."),
      BookSentence(2, 2, "Second", "The little boat moved slowly across the quiet water."),
      BookSentence(3, 2, "Second", "A bright moon appeared above the distant hills."),
    )
    val words = timedWords("Welcome to this recording. The little boat moved slowly across the quiet water. A bright moon appeared above the distant hills.")
    val lines = NarrationMatcher(sentences).align(words)
    assertEquals(listOf(2L, 3L), lines.map { it.id })
    assertEquals(2_000, lines.first().startTimeMs)
  }

  @Test fun unrelatedNarrationHasNoConfidentHighlight() {
    val matcher = NarrationMatcher(listOf(BookSentence(1, 1, "Chapter", "The little boat moved slowly across the quiet water.")))
    assertTrue(matcher.align(timedWords("Please visit our website for the full list of available recordings and updates.")).isEmpty())
  }

  @Test fun missingSentenceBoundaryDoesNotInventItsStart() {
    val matcher = NarrationMatcher(listOf(BookSentence(1, 1, "Chapter", "The little boat moved slowly across the quiet water.")))
    assertTrue(matcher.align(timedWords("moved slowly across the quiet water")).isEmpty())
  }

  @Test fun repeatedPassagesNeedAnAnchorAndChapterHintDisambiguates() {
    val text = "The little boat moved slowly across the quiet water."
    val matcher = NarrationMatcher(listOf(BookSentence(1, 1, "One", text), BookSentence(2, 2, "Two", text)))
    assertTrue(matcher.align(timedWords(text)).isEmpty())
    assertEquals(listOf(2L), matcher.align(timedWords(text), hintSentence = 1).map { it.id })
  }

  @Test fun siteChallengeDetectionAndHostValidation() {
    assertTrue(CatalogHttpHelpers.isChallengeHtml(503, "<title>Checking your browser ...</title>"))
    assertTrue(CatalogHttpHelpers.isChallengeHtml(403, "<title>Just a moment...</title>"))
    assertTrue(CatalogHttpHelpers.isChallengeHtml(200, "<form id='captcha'><div class='h-captcha'></div></form>"))
    assertFalse(CatalogHttpHelpers.isChallengeHtml(200, "<title>Search results</title>"))
    assertTrue(LibGenClient.isAllowedHost("libgen.li"))
    assertFalse(LibGenClient.isAllowedHost("evillibgen.li"))
    assertThrows(IllegalArgumentException::class.java) { LibGenClient.validateUrl("http://libgen.li/index.php") }
    assertTrue(WeLibClient.isAllowedHost("welib.gl"))
    assertTrue(WeLibClient.isAllowedHost("welib.org"))
    assertFalse(WeLibClient.isAllowedHost("evilwelib.gl"))
    assertThrows(IllegalArgumentException::class.java) { WeLibClient.validateUrl("http://welib.gl/search?q=dune") }
    assertTrue(ZLibraryClient.isAllowedHost("z-lib.gd"))
    assertTrue(ZLibraryClient.isAllowedHost("1lib.sk"))
    assertFalse(ZLibraryClient.isAllowedHost("evilz-lib.gd"))
    assertThrows(IllegalArgumentException::class.java) { ZLibraryClient.validateUrl("http://z-lib.gd/s/dune") }
    assertTrue(RandombookClient.isAllowedHost("randombook.org"))
    assertTrue(RandombookClient.isAllowedHost("libgen.pw"))
    assertTrue(RandombookClient.isAllowedHost("libgen.xyz"))
    assertFalse(RandombookClient.isAllowedHost("evilrandombook.org"))
  }

  @Test fun textProviderLabelsExposeAllSixSources() {
    assertEquals(
      listOf(
        TextProvider.ALL,
        TextProvider.RANDOMBOOK,
        TextProvider.LIBGEN,
        TextProvider.ZLIBRARY,
        TextProvider.WELIB,
        TextProvider.GUTENBERG,
      ),
      TextProvider.entries,
    )
    assertEquals("All Sources", TextProvider.ALL.label)
    assertEquals("Randombook", TextProvider.RANDOMBOOK.label)
    assertEquals("LibGen", TextProvider.LIBGEN.label)
    assertEquals("Z-Library", TextProvider.ZLIBRARY.label)
    assertEquals("WeLib", TextProvider.WELIB.label)
    assertEquals("Public Domain (Gutenberg)", TextProvider.GUTENBERG.label)
  }

  @Test fun binarySearchStickyTrackingKeepsSentenceActiveDuringPauses() {
    val line1 = TimedLine(1, 10_000, 14_000, "First sentence here.")
    val line2 = TimedLine(2, 16_000, 20_000, "Second sentence follows after pause.")
    val lines = listOf(line1, line2)

    // Prior to first sentence
    assertEquals(-1, ReadAlongTimeline.activeIndex(lines, 9_999, 0))

    // During first sentence
    assertEquals(0, ReadAlongTimeline.activeIndex(lines, 10_000, 0))
    assertEquals(0, ReadAlongTimeline.activeIndex(lines, 12_000, 0))
    assertEquals(0, ReadAlongTimeline.activeIndex(lines, 13_999, 0))

    // In the pause between first and second sentence (14_000 to 16_000): sticky line 0
    assertEquals(0, ReadAlongTimeline.activeIndex(lines, 14_500, 0))
    assertEquals(0, ReadAlongTimeline.activeIndex(lines, 15_999, 0))

    // Exactly at second sentence start
    assertEquals(1, ReadAlongTimeline.activeIndex(lines, 16_000, 0))
    assertEquals(1, ReadAlongTimeline.activeIndex(lines, 18_000, 0))

    // Within 3 seconds after last sentence ends: sticky line 1
    assertEquals(1, ReadAlongTimeline.activeIndex(lines, 21_000, 0))
    // Past 3 seconds after last sentence: inactive
    assertEquals(-1, ReadAlongTimeline.activeIndex(lines, 24_000, 0))
  }

  @Test fun withTimingAlwaysPopulatesCanonicalText() {
    val sentence = BookSentence(42L, 1, "Chapter 1", "The true canonical text from epub.")
    // Database returns empty text to save 75% space
    val dbTimedLine = TimedLine(42L, 5_000, 8_000, "")
    val hydrated = sentence.withTiming(dbTimedLine)

    assertEquals(42L, hydrated.id)
    assertEquals(5_000L, hydrated.startTimeMs)
    assertEquals(8_000L, hydrated.endTimeMs)
    assertEquals("The true canonical text from epub.", hydrated.text)
    assertTrue(hydrated.isTimed)
  }

  @Test fun syncCoverageComputesContiguousAheadBufferAndTrackRatio() {
    val windows = listOf(0L..20_000L, 20_000L..40_000L, 40_000L..60_000L, 120_000L..140_000L)
    val merged = ReadAlongTimeline.mergeWindows(windows, 200_000L)
    assertEquals(listOf(0L..60_000L, 120_000L..140_000L), merged)

    val stats = ReadAlongTimeline.computeSyncCoverage(
      windows = windows,
      positionMs = 15_000L,
      durationMs = 200_000L,
      matchedSentences = 30,
      totalBookSentences = 1000,
      isSyncingNow = false,
      syncPausedReason = "Balanced (+3m limit)",
    )
    assertEquals(45_000L, stats.aheadSyncedMs)
    assertEquals(0.4f, stats.trackTimedRatio, 0.001f)
    assertEquals(30, stats.matchedSentences)
    assertEquals(1000, stats.totalBookSentences)
    assertEquals("Balanced (+3m limit)", stats.syncPausedReason)
    assertNull(stats.syncSpeedRatio)
    assertEquals(1.0f, stats.playbackSpeed, 0.001f)

    val withSpeed = ReadAlongTimeline.computeSyncCoverage(
      windows = windows,
      positionMs = 15_000L,
      durationMs = 200_000L,
      matchedSentences = 30,
      totalBookSentences = 1000,
      isSyncingNow = true,
      syncPausedReason = null,
      syncSpeedRatio = 2.4f,
      playbackSpeed = 1.5f,
    )
    assertEquals(2.4f, withSpeed.syncSpeedRatio!!, 0.001f)
    assertEquals(1.5f, withSpeed.playbackSpeed, 0.001f)
  }

  @Test fun syncSchedulerSprintsBelowWallRunwayAndAccountsForPlaybackSpeed() {
    assertEquals(SyncBudget(4, 0L), SyncScheduler.computeBudget(ahead = false, isImmediate = true, effectiveAheadWallMs = 0L, transcribeFullTrack = false, isPlaying = true, syncMode = SyncMode.BALANCED))
    // 60s ahead audio at 2.0x speed is only 30s wall runway (< 45s) -> still sprints with 4 threads, 0ms cooldown.
    val runway2x = SyncScheduler.effectiveWallRunwayMs(60_000L, 2.0f)
    assertEquals(30_000L, runway2x)
    assertEquals(SyncBudget(4, 0L), SyncScheduler.computeBudget(ahead = true, isImmediate = false, effectiveAheadWallMs = runway2x, transcribeFullTrack = false, isPlaying = true, syncMode = SyncMode.BALANCED))
    // 60s ahead audio at 1.0x speed is 60s wall runway (45s..90s) -> tapers to 3 threads, 300ms cooldown.
    val runway1x = SyncScheduler.effectiveWallRunwayMs(60_000L, 1.0f)
    assertEquals(60_000L, runway1x)
    assertEquals(SyncBudget(3, 300L), SyncScheduler.computeBudget(ahead = true, isImmediate = false, effectiveAheadWallMs = runway1x, transcribeFullTrack = false, isPlaying = true, syncMode = SyncMode.BALANCED))
    // >= 90s runway drops to 2 threads + SyncMode cooldown.
    assertEquals(SyncBudget(2, SyncMode.BALANCED.lookaheadCooldownMs), SyncScheduler.computeBudget(ahead = true, isImmediate = false, effectiveAheadWallMs = 95_000L, transcribeFullTrack = false, isPlaying = true, syncMode = SyncMode.BALANCED))
    // Paused buffer building sprints to build a 1m..3m cushion instead of starving at 3000ms sleeps.
    assertEquals(SyncBudget(4, 0L), SyncScheduler.computeBudget(ahead = true, isImmediate = false, effectiveAheadWallMs = 20_000L, transcribeFullTrack = true, isPlaying = false, syncMode = SyncMode.FULL_TRACK))
    assertEquals(SyncBudget(3, 300L), SyncScheduler.computeBudget(ahead = true, isImmediate = false, effectiveAheadWallMs = 120_000L, transcribeFullTrack = false, isPlaying = false, syncMode = SyncMode.EXTENDED))
    assertEquals(SyncBudget(2, SyncMode.EXTENDED.lookaheadCooldownMs), SyncScheduler.computeBudget(ahead = true, isImmediate = false, effectiveAheadWallMs = 200_000L, transcribeFullTrack = false, isPlaying = false, syncMode = SyncMode.EXTENDED))
    // Decode bounds: 23s narration vs 24s script.
    assertEquals(18_500L to 23_000L, SyncScheduler.windowDecodeBounds(20_000L, 40_000L, 100_000L, isScript = false))
    assertEquals(18_000L to 24_000L, SyncScheduler.windowDecodeBounds(20_000L, 40_000L, 100_000L, isScript = true))
  }

  @Test fun hintScopedMatcherFastPathMatchesSequentialPassages() {
    val sentences = (1..20).map { i ->
      BookSentence(i.toLong(), 1, "Chapter 1", "Sentence number $i describes a distinct voyage across the quiet northern ocean.")
    }
    val matcher = NarrationMatcher(sentences)
    val words = timedWords(sentences[9].text + " " + sentences[10].text)
    val matched = matcher.align(words, hintSentence = 8)
    assertEquals(listOf(10L, 11L), matched.map { it.id })
  }

  @Test fun appColorSchemesPreservePolarityAndContrastAcrossAllPresets() {
    assertEquals(5, ReaderThemePreset.lightPresets.size)
    assertEquals(5, ReaderThemePreset.darkPresets.size)
    for (preset in ReaderThemePreset.entries) {
      val paired = preset.pairedPreset()
      assertEquals(preset.pairKey, paired.pairKey)
      assertNotEquals(preset.isLight, paired.isLight)
      assertEquals(preset, paired.pairedPreset())

      val scheme = appColorSchemeFor(preset)
      val bgLum = scheme.background.luminance()
      val fgLum = scheme.onBackground.luminance()
      val containerLum = scheme.primaryContainer.luminance()
      val onContainerLum = scheme.onPrimaryContainer.luminance()
      if (preset.isLight) {
        assertTrue("${preset.name} background should be light", bgLum > 0.5f)
        assertTrue("${preset.name} text should contrast darker than background", fgLum < 0.1f)
        assertTrue("${preset.name} onPrimaryContainer should contrast darker than primaryContainer", onContainerLum < containerLum)
      } else {
        assertTrue("${preset.name} background should be dark", bgLum < 0.05f)
        assertTrue("${preset.name} text should contrast lighter than background", fgLum > 0.5f)
        assertTrue("${preset.name} onPrimaryContainer should contrast lighter than primaryContainer", onContainerLum > containerLum)
      }
      assertNotEquals(scheme.primary, scheme.background)
      assertNotEquals(scheme.surfaceContainerLowest, scheme.primary)
    }
  }

  @Test fun themeCustomizationsApplyOledAccentContrastAndLegacyMigration() {
    assertEquals(ReaderThemePreset.DARK_FOREST, ReaderThemePreset.SOFT_SAGE.pairedPreset())
    assertEquals(ReaderThemePreset.DEEP_MIDNIGHT, ReaderThemePreset.fromPersisted("BLACK_BLUE"))
    assertEquals(ReaderThemePreset.DEEP_MIDNIGHT, ReaderThemePreset.fromPersisted("OLED_MIDNIGHT"))

    val systemAppearance = ThemeAppearance(
      mode = ThemeMode.SYSTEM,
      lightTheme = ReaderThemePreset.SOFT_SAGE,
      darkTheme = ReaderThemePreset.DARK_FOREST,
    )
    assertEquals(ReaderThemePreset.SOFT_SAGE, systemAppearance.resolvePreset(systemDark = false))
    assertEquals(ReaderThemePreset.DARK_FOREST, systemAppearance.resolvePreset(systemDark = true))

    val oledScheme = appColorSchemeFor(
      preset = ReaderThemePreset.DARK_FOREST,
      accent = ThemeAccent.AMBER,
      oledPureBlack = true,
      textContrast = TextContrast.SOFT,
    )
    assertEquals(androidx.compose.ui.graphics.Color.Black, oledScheme.background)
    assertEquals(ThemeAccent.AMBER.darkPrimary, oledScheme.primary)

    val softPalette = buildReaderPalette(ReaderThemePreset.DARK_FOREST, textContrast = TextContrast.SOFT)
    val crispPalette = buildReaderPalette(ReaderThemePreset.DARK_FOREST, textContrast = TextContrast.CRISP)
    assertTrue("Crisp dark text should have higher luminance than Soft dark text", crispPalette.bodyText.luminance() > softPalette.bodyText.luminance())
  }

  @Test fun syncModesExposeFourTiersAndCorrectLookaheadHorizons() {
    assertEquals(
      listOf(SyncMode.PLAYHEAD_ONLY, SyncMode.BALANCED, SyncMode.EXTENDED, SyncMode.FULL_TRACK),
      SyncMode.entries,
    )
    val oneHourMs = 3_600_000L
    assertEquals(3, SyncMode.PLAYHEAD_ONLY.horizonWindows(0L, oneHourMs))
    assertEquals(15, SyncMode.BALANCED.horizonWindows(0L, oneHourMs))
    assertEquals(45, SyncMode.EXTENDED.horizonWindows(0L, oneHourMs))
    assertEquals(180, SyncMode.FULL_TRACK.horizonWindows(0L, oneHourMs))

    assertEquals(60_000L, SyncMode.PLAYHEAD_ONLY.horizonEndMs(0L, oneHourMs))
    assertEquals(80_000L, SyncMode.PLAYHEAD_ONLY.horizonEndMs(20_000L, oneHourMs))
    assertEquals(300_000L, SyncMode.BALANCED.horizonEndMs(0L, oneHourMs))
    assertEquals(420_000L, SyncMode.BALANCED.horizonEndMs(120_000L, oneHourMs))
    assertEquals(900_000L, SyncMode.EXTENDED.horizonEndMs(0L, oneHourMs))
    assertEquals(1_200_000L, SyncMode.EXTENDED.horizonEndMs(300_000L, oneHourMs))
    assertEquals(oneHourMs, SyncMode.FULL_TRACK.horizonEndMs(0L, oneHourMs))

    assertEquals(SyncMode.FULL_TRACK, SyncMode.fromPersisted("CHARGING_FULL"))
    assertEquals(SyncMode.EXTENDED, SyncMode.fromPersisted("EXTENDED"))
    assertEquals(SyncMode.BALANCED, SyncMode.fromPersisted("UNKNOWN"))
  }

  @Test fun hysteresisSyncSchedulerRestsUntilLowWaterAndRefillsToHighWater() {
    val dur = 3_600_000L
    // Playhead: 1m (60s) top, rests until 40s remain while playing, paused syncs current passage only.
    assertFalse(
      SyncScheduler.shouldSyncWithHysteresis(
        restingAtHorizon = true, mode = SyncMode.PLAYHEAD_ONLY, fullTrack = false,
        isPlaying = true, positionMs = 15_000L, durationMs = dur,
        aheadSyncedMs = 45_000L, activeWindowSynced = true, hasUnsyncedAheadWithinHorizon = true,
      ),
    )
    assertTrue(
      SyncScheduler.shouldSyncWithHysteresis(
        restingAtHorizon = true, mode = SyncMode.PLAYHEAD_ONLY, fullTrack = false,
        isPlaying = true, positionMs = 20_000L, durationMs = dur,
        aheadSyncedMs = 40_000L, activeWindowSynced = true, hasUnsyncedAheadWithinHorizon = true,
      ),
    )
    assertFalse(
      SyncScheduler.shouldSyncWithHysteresis(
        restingAtHorizon = false, mode = SyncMode.PLAYHEAD_ONLY, fullTrack = false,
        isPlaying = false, positionMs = 5_000L, durationMs = dur,
        aheadSyncedMs = 15_000L, activeWindowSynced = true, hasUnsyncedAheadWithinHorizon = true,
      ),
    )

    // Balanced: 5m (300s) top, rests until 3m (180s) remain.
    assertFalse(
      SyncScheduler.shouldSyncWithHysteresis(
        restingAtHorizon = true, mode = SyncMode.BALANCED, fullTrack = false,
        isPlaying = false, positionMs = 100_000L, durationMs = dur,
        aheadSyncedMs = 200_000L, activeWindowSynced = true, hasUnsyncedAheadWithinHorizon = true,
      ),
    )
    assertTrue(
      SyncScheduler.shouldSyncWithHysteresis(
        restingAtHorizon = true, mode = SyncMode.BALANCED, fullTrack = false,
        isPlaying = false, positionMs = 120_000L, durationMs = dur,
        aheadSyncedMs = 180_000L, activeWindowSynced = true, hasUnsyncedAheadWithinHorizon = true,
      ),
    )

    // Extended: 15m (900s) top, rests until 10m (600s) remain, or stops at track end.
    assertFalse(
      SyncScheduler.shouldSyncWithHysteresis(
        restingAtHorizon = true, mode = SyncMode.EXTENDED, fullTrack = false,
        isPlaying = true, positionMs = 250_000L, durationMs = dur,
        aheadSyncedMs = 650_000L, activeWindowSynced = true, hasUnsyncedAheadWithinHorizon = true,
      ),
    )
    assertTrue(
      SyncScheduler.shouldSyncWithHysteresis(
        restingAtHorizon = true, mode = SyncMode.EXTENDED, fullTrack = false,
        isPlaying = true, positionMs = 300_000L, durationMs = dur,
        aheadSyncedMs = 600_000L, activeWindowSynced = true, hasUnsyncedAheadWithinHorizon = true,
      ),
    )
    assertFalse(
      SyncScheduler.shouldSyncWithHysteresis(
        restingAtHorizon = true, mode = SyncMode.EXTENDED, fullTrack = false,
        isPlaying = true, positionMs = 3_300_000L, durationMs = dur,
        aheadSyncedMs = 300_000L, activeWindowSynced = true, hasUnsyncedAheadWithinHorizon = false,
      ),
    )
  }

  @Test fun maxStickyGapPreventsStaleHighlightAcrossUntranscribedSeekGaps() {
    val lines = listOf(
      TimedLine(1, 1_000, 4_000, "Opening sentence."),
      TimedLine(2, 300_000, 304_000, "Sentence five minutes later."),
    )
    // Within 3s trailing window: sticky holds
    assertEquals(0, ReadAlongTimeline.activeIndex(lines, 6_500, 0, maxStickyGapMs = 6_000L))
    // Far into untranscribed gap: highlight clears instead of sticking for 5 minutes
    assertEquals(-1, ReadAlongTimeline.activeIndex(lines, 120_000, 0, maxStickyGapMs = 6_000L))
    // Default unbounded sticky mode preserves existing NARRATION behavior
    assertEquals(0, ReadAlongTimeline.activeIndex(lines, 120_000, 0))
  }

  @Test fun stitchNarrationWordsUsesBoundaryMidpointAndDeduplicatesSeam() {
    val prefix = listOf(
      SpeechWord("from", 38_600, 39_000),
      SpeechWord("prev", 39_100, 39_600),
      SpeechWord("hello", 39_700, 39_950),
      SpeechWord("padTail", 40_100, 40_400),
    )
    val current = listOf(
      SpeechWord("noisyZero", 38_500, 38_800),
      SpeechWord("noisyPad", 39_100, 39_400),
      SpeechWord("Hello", 39_900, 40_200),
      SpeechWord("next", 40_300, 40_700),
    )
    val stitched = ReadAlongRepository.stitchNarrationWords(prefix, current, boundaryMs = 40_000L)
    assertEquals(listOf("from", "prev", "hello", "next"), stitched.map { it.text })
  }

  @Test fun monotonicFilterRejectsNestedHallucinationsAndClampsBoundaryBleed() {
    val sentences = listOf(
      BookSentence(10L, 1, "Ch 1", "Crew stagger out of the dark across the broken deck."),
      BookSentence(11L, 1, "Ch 1", "Around them the battered ship starts to come alive again."),
      BookSentence(12L, 1, "Ch 1", "It is hard to kill a ship like this."),
    )
    val idxById = mapOf(10L to 0, 11L to 1, 12L to 2)
    val counts = IntArray(sentences.size) { ReadAlongText.tokens(sentences[it].text).size }
    val committed = mapOf(10L to TimedLine(10L, 333_740L, 341_270L, sentences[0].text))

    val candidates = listOf(
      // Genuine window-edge t0=0 overlap (2.77s bleed before prev ended, ends cleanly at 345.0s -> 3.73s for 10 words).
      TimedLine(11L, 338_500L, 345_000L, sentences[1].text),
      // Nested hallucination stamped entirely inside sentence 10 (338.67s..339.04s).
      TimedLine(12L, 338_670L, 339_040L, sentences[2].text),
    )
    val filtered = ReadAlongRepository.filterAndClampMonotonicMatches(candidates, committed, idxById, counts)
    assertEquals(listOf(11L), filtered.map { it.id })
    assertEquals(341_270L, filtered.single().startTimeMs)
    assertEquals(345_000L, filtered.single().endTimeMs)
  }

  @Test fun sanitizePersistedTimingsPrunesImpossibleBurstsAndClampsMildOverlap() {
    val sentences = listOf(
      BookSentence(1L, 1, "Ch 1", "The greatest cruelty was not being deprived of what we wanted."),
      BookSentence(2L, 1, "Ch 1", "The greatest cruelty as it turned out was being given it."),
      BookSentence(3L, 1, "Ch 1", "So many things are just habits now."),
      BookSentence(4L, 1, "Ch 1", "He gets back to his feet."),
      BookSentence(5L, 1, "Ch 1", "The grav field is off kilter."),
    )
    val counts = IntArray(sentences.size) { ReadAlongText.tokens(sentences[it].text).size }
    val persisted = listOf(
      TimedLine(1L, 72_830L, 81_490L, ""),
      // Mild 2.99s window-edge bleed (valid after clamping to 81_490..85_850 -> 11 words in 4.36s).
      TimedLine(2L, 78_500L, 85_850L, ""),
      // Corrupted prompt-echo bursts at decodeStart of window 180s (30+ words/sec).
      TimedLine(3L, 178_560L, 178_790L, ""),
      TimedLine(4L, 178_790L, 178_940L, ""),
      // Valid later sentence.
      TimedLine(5L, 201_740L, 204_080L, ""),
    )
    val result = ReadAlongRepository.sanitizePersistedTimings(sentences, counts, persisted)
    assertEquals(listOf(3L, 4L), result.corruptedIds)
    assertTrue(160_000L in result.invalidatedWindowStarts && 180_000L in result.invalidatedWindowStarts)
    assertFalse(60_000L in result.invalidatedWindowStarts || 80_000L in result.invalidatedWindowStarts)
    assertEquals(setOf(1L, 2L, 5L), result.cleanTimings.keys)
    assertEquals(81_490L, result.cleanTimings.getValue(2L).startTimeMs)
  }

  @Test fun retryPassageSpanCoversCurrentAndNextWindowPlusContiguousEmptyHoles() {
    val cached = listOf(0L..20_000L, 20_000L..40_000L, 40_000L..60_000L, 60_000L..80_000L)
    val timings = mapOf(
      1L to TimedLine(1L, 2_000L, 6_000L, ""),
      2L to TimedLine(2L, 62_000L, 68_000L, ""),
    )
    // At 28s (inside 20..40s): always covers current + next (20..60s); 60..80s has a timing so stop at 60s.
    assertEquals(20_000L..60_000L, ReadAlongRepository.computeRetryPassageSpan(28_000L, 120_000L, cached, timings))

    // If 60..80s is ALSO cached with zero timings, extend one extra bucket to 80s (max 60s forward).
    val emptyTimings = mapOf(1L to TimedLine(1L, 2_000L, 6_000L, ""))
    assertEquals(20_000L..80_000L, ReadAlongRepository.computeRetryPassageSpan(28_000L, 120_000L, cached, emptyTimings))

    // Within first 5s of 40..60s while preceding 20..40s is cached with zero timings -> also include 20..40s.
    assertEquals(20_000L..80_000L, ReadAlongRepository.computeRetryPassageSpan(42_000L, 120_000L, cached, emptyTimings))
  }

  @Test fun autoHealEmptyWindowTriggersOnceOnlyForCachedZeroMatchHolesWithStaleHighlight() {
    val cached = listOf(0L..20_000L, 20_000L..40_000L)
    val earlyTiming = mapOf(1L to TimedLine(1L, 2_000L, 8_000L, "Earlier line."))
    val retried = HashSet<Long>()

    // 20..40s is cached with zero timings and highlight ended > 3.5s ago -> should heal!
    assertTrue(
      ReadAlongRepository.shouldAutoHealEmptyWindow(
        baseMs = 20_000L, positionMs = 25_000L, offsetMs = 0L,
        cachedWindows = cached, realTimings = earlyTiming,
        activeLine = earlyTiming.getValue(1L), alreadyRetried = retried,
      ),
    )

    // Once marked retried, never fires a second time (prevents infinite loops on silence/credits).
    retried += 20_000L
    assertFalse(
      ReadAlongRepository.shouldAutoHealEmptyWindow(
        baseMs = 20_000L, positionMs = 28_000L, offsetMs = 0L,
        cachedWindows = cached, realTimings = earlyTiming,
        activeLine = earlyTiming.getValue(1L), alreadyRetried = retried,
      ),
    )

    // Window with existing real timings never auto-heals.
    assertFalse(
      ReadAlongRepository.shouldAutoHealEmptyWindow(
        baseMs = 0L, positionMs = 15_000L, offsetMs = 0L,
        cachedWindows = cached, realTimings = earlyTiming,
        activeLine = earlyTiming.getValue(1L), alreadyRetried = emptySet(),
      ),
    )

    // Uncached window is already pending normal sync, so auto-heal returns false.
    assertFalse(
      ReadAlongRepository.shouldAutoHealEmptyWindow(
        baseMs = 40_000L, positionMs = 45_000L, offsetMs = 0L,
        cachedWindows = cached, realTimings = earlyTiming,
        activeLine = earlyTiming.getValue(1L), alreadyRetried = emptySet(),
      ),
    )
  }

  private fun timedWords(text: String) = ReadAlongText.tokens(text).mapIndexed { i, word -> SpeechWord(word, i * 500L, (i + 1) * 500L) }
  private fun audio(index: Int, path: String) = AudioFile(index, path, path.substringAfterLast('/'), 100, 100, true)
}
