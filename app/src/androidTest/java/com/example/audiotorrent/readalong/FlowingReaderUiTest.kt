package com.example.audiotorrent.readalong

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.test.platform.app.InstrumentationRegistry
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.audiotorrent.data.PreviewFile
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.lyrics.*
import com.example.audiotorrent.playback.PlaybackUi
import com.example.audiotorrent.ui.common.TorrentPreviewSheet
import com.example.audiotorrent.ui.player.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class FlowingReaderUiTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val track = ReadAlongTrack("flow-public-fixture", 0)

  private fun fixture(text: String, action: (ReadAlongRepository) -> Unit) {
    val name = "flow-${UUID.randomUUID()}.db"; val db = TorrentDatabase(compose.activity, name)
    val store = ReadAlongStore(db)
    val book = StoredReadAlongBook("flow-book", EpubBook("Public Fixture", "Test Author",
      listOf(EpubChapter(1, "one", "one.xhtml", "One", text, text.split(' ').size))), "public.epub")
    store.attach(track, book, setOf(0))
    val sentences = ReadAlongText.sentences(book.book, book.id)
    store.saveWindow(track, book.id, 0, 200_000, sentences.mapIndexed { i, sentence -> TimedLine(sentence.id, i * 2000L + 1000, i * 2000L + 2900, sentence.text) })
    val r = ReadAlongRepository(compose.activity, store, ReadAlongAudioDecoder { _, _, _ -> error("Cached fixture must not decode") })
    val previous = r.readerPreferences.textSize.value
    try {
      compose.runOnUiThread { r.readerPreferences.setTextSize(18); r.activate(track) }
      compose.waitUntil(10_000) { r.state.value.lines.isNotEmpty() }
      compose.runOnUiThread { r.playback(1100, 200_000, prepared = false) }
      action(r)
    } finally { compose.runOnUiThread { r.readerPreferences.setTextSize(previous); r.close() }; db.close(); compose.activity.deleteDatabase(name) }
  }

  @Composable private fun FlowPlayer(r: ReadAlongRepository, modifier: Modifier = Modifier, onSeek: (TimedLine) -> Unit = {}) {
    PlayerLayout(PlaybackUi(infoHash = track.infoHash, fileIndex = 0, hasMedia = true, durationMs = 200_000, positionMs = 1100),
      "Public Fixture", "Chapter one", "Chapter 1 of 3", {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, modifier) { readerModifier, visible ->
      LyricsView(r, emptyList(), "Public Fixture", onSeek, readerModifier, isVisible = visible)
    }
  }

  private fun layout(text: String): TextLayoutResult {
    val results = mutableListOf<TextLayoutResult>()
    compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
    return results.single()
  }

  @Test fun inlineTapsLongPressAndAccessibilityKeepOriginalTargetsWithoutReflow() = fixture(
    "The door pressure\npad. The ramp withdrew with grinding\nhydraulics. Cyrian asked the next question.\n\nA new paragraph follows.") { r ->
    val seeks = mutableListOf<Long>()
    compose.setContent { MaterialTheme { LyricsView(r, emptyList(), "Fixture", { seeks += it.id }) } }
    val block = readerParagraphs(r.state.value.lines, TextSyncSource.NARRATION).first()
    assertTrue(block.text.contains("pressure pad.")); assertTrue(block.text.contains("grinding hydraulics."))
    val target = block.ranges.last()
    val before = layout(block.text)
    val point = before.getBoundingBox(target.start + 2).center
    compose.onNodeWithText(block.text).performTouchInput { click(point) }
    assertEquals(listOf(target.sentenceId), seeks)
    val timing = r.state.value.lines.first { it.id == target.sentenceId }
    compose.runOnUiThread { r.playback(timing.startTimeMs + 1, 200_000, prepared = false) }
    val after = layout(block.text)
    assertEquals(before.size, after.size)
    assertEquals(before.getBoundingBox(target.start), after.getBoundingBox(target.start))
    compose.onNodeWithText(block.text).performTouchInput { longClick(point) }
    assertEquals(target.sentenceId, r.state.value.correction.target!!.sentenceId)
    assertEquals(1, seeks.size)
    val actions = compose.onNodeWithText(block.text).fetchSemanticsNode().config[SemanticsActions.CustomActions]
    compose.runOnUiThread { assertTrue(actions.first { it.label.startsWith("Select:") }.action()) }
    assertEquals(block.ranges.first().sentenceId, r.state.value.correction.target!!.sentenceId)
    assertEquals(1, seeks.size)
  }

  @Test fun pagerSwipingDoesNotSearchAutomaticallyAndManualSearchStartsLookup() {
    val dbName = "pager-${UUID.randomUUID()}.db"; val db = TorrentDatabase(compose.activity, dbName)
    val searches = AtomicInteger(); val seeks = AtomicInteger()
    val r = ReadAlongRepository(compose.activity, ReadAlongStore(db), ReadAlongAudioDecoder { _, _, _ -> error("No audio") }, library = object : BookCatalog {
      override fun search(query: String): List<BookEdition> { searches.incrementAndGet(); return emptyList() }
      override fun download(edition: BookEdition, renderedHtml: String?) = error("No download")
    })
    try {
      compose.runOnUiThread { r.activate(track) }
      compose.waitUntil(10_000) { r.state.value.phase == ReadAlongPhase.EMPTY }
      compose.setContent { MaterialTheme { FlowPlayer(r) { seeks.incrementAndGet() } } }
      compose.waitForIdle()
      compose.onNodeWithTag("reader-visible").assertExists().assertIsNotDisplayed()
      assertEquals(0, searches.get())
      compose.onNodeWithTag("player-pager").performTouchInput { swipeLeft() }
      compose.onNodeWithTag("reader-visible").assertIsDisplayed()
      compose.waitForIdle()
      assertEquals(0, searches.get())
      compose.onNodeWithText("Find book text").performClick()
      compose.waitUntil(10_000) { searches.get() == 1 && !r.state.value.searching }
      compose.onNodeWithText("Done").performClick()
      compose.onNodeWithTag("player-pager").performTouchInput { swipeRight() }
      compose.onNodeWithTag("reader-visible").assertIsNotDisplayed()
      compose.onNodeWithTag("player-pager").performTouchInput { swipeLeft() }
      compose.onNodeWithTag("reader-visible").assertIsDisplayed()
      assertEquals(1, searches.get()); assertEquals(0, seeks.get())
    } finally { compose.runOnUiThread { r.close() }; db.close(); compose.activity.deleteDatabase(dbName) }
  }

  @Test fun longParagraphFollowsItsActiveSentenceAndRetainsManualScrollAcrossSwipeAndRestore() = fixture(
    (0..79).joinToString(" ") { "Public fixture sentence $it continues across the page." }) { r ->
    val restoration = StateRestorationTester(compose)
    val seeks = AtomicInteger()
    var landscape by mutableStateOf(false)
    restoration.setContent {
      val base = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(base.density * if (landscape) 0.5f else 1f, 1f)) {
        MaterialTheme { FlowPlayer(r, Modifier.requiredSize(if (landscape) 720.dp else 360.dp, if (landscape) 360.dp else 740.dp)
          .consumeWindowInsets(WindowInsets.safeDrawing)) { seeks.incrementAndGet() } }
      }
    }
    compose.onNodeWithTag("player-pager").performTouchInput { swipeLeft() }
    val target = r.state.value.lines[60]
    compose.runOnUiThread { r.playback(target.startTimeMs + 1, 200_000, prepared = false) }
    compose.waitForIdle()
    fun scroll() = compose.onNodeWithTag("readalong-lines").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
    assertTrue("Follow must scroll within the single paragraph", scroll() > 0)
    File(compose.activity.cacheDir, "plan017-flowing-text.png").outputStream().use {
      compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
    }
    compose.onNodeWithTag("readalong-lines").performTouchInput { swipeUp() }
    compose.onNodeWithText("Follow narration").assertIsDisplayed()
    val before = scroll()
    compose.onNodeWithTag("player-pager").performTouchInput { swipeRight() }
    compose.onNodeWithTag("player-pager").performTouchInput { swipeLeft() }
    compose.onNodeWithText("Follow narration").assertIsDisplayed()
    assertEquals(before, scroll(), 1f)
    val block = readerParagraphs(r.state.value.lines, TextSyncSource.NARRATION).single()
    fun firstVisibleCharacter(): Int {
      val measured = layout(block.text)
      val top = compose.onNodeWithTag("readalong-lines").getUnclippedBoundsInRoot().top - compose.onNodeWithText(block.text).getUnclippedBoundsInRoot().top
      return measured.getLineStart(measured.getLineForVerticalPosition(top.value * measured.layoutInput.density.density))
    }
    val character = firstVisibleCharacter()
    compose.runOnUiThread { landscape = true }
    compose.onNodeWithTag("readalong-lines").assertIsDisplayed()
    File(compose.activity.cacheDir, "plan017-reader-landscape.png").outputStream().use {
      compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
    }
    compose.onNodeWithText("Follow narration").assertIsDisplayed()
    assertTrue("Rotation must retain the words being read", kotlin.math.abs(character - firstVisibleCharacter()) < 100)
    compose.runOnUiThread { landscape = false }
    compose.onNodeWithText("Follow narration").assertIsDisplayed()
    assertTrue("Returning to portrait must retain the reading anchor", kotlin.math.abs(character - firstVisibleCharacter()) < 100)
    restoration.emulateSavedInstanceStateRestore()
    compose.onNodeWithText("Follow narration").assertIsDisplayed()
    assertEquals(before, scroll(), 1f)
    assertEquals(0, seeks.get()); assertFalse(r.state.value.correction.isEditing)
    compose.onNodeWithText("Follow narration").performClick()
    assertTrue(scroll() > 0)
  }

  @Test fun longParagraphSupportsPlatformAccessibilityAndEverySentenceAction() = fixture(
    (0..79).joinToString(" ") { "Public accessibility sentence continues across the page." }) { r ->
    compose.setContent { MaterialTheme { LyricsView(r, emptyList(), "Fixture", {}) } }
    val block = readerParagraphs(r.state.value.lines, TextSyncSource.NARRATION).single()
    val seen = mutableSetOf<String>()
    repeat(6) {
      val node = compose.onNodeWithText(block.text)
      val actions = node.fetchSemanticsNode().config[SemanticsActions.CustomActions]
      assertTrue("Keep navigation and sentence actions below the platform budget", actions.size < 32)
      seen += actions.filter { it.label.startsWith("Seek to:") }.map { it.label }
      // Compose semantics alone bypass Android's 32-action validation. Traverse real platform
      // accessibility nodes as UIAutomator/TalkBack do; this crashed on the previous implementation.
      var root: AccessibilityNodeInfo? = null
      compose.waitUntil(5_000) {
        root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
        root != null
      }
      assertNotNull(root)
      val queue = ArrayDeque<AccessibilityNodeInfo>(); queue.add(root!!)
      var visited = 0
      while (queue.isNotEmpty() && visited < 500) {
        val info = queue.removeFirst(); visited++
        repeat(info.childCount) { child -> info.getChild(child)?.let { queue.add(it) } }
      }
      assertTrue(visited > 0)
      val next = actions.firstOrNull { it.label == "More sentence actions" }
      if (next != null) { compose.runOnUiThread { assertTrue(next.action()) }; compose.waitForIdle() }
    }
    assertEquals(80, seen.size)
    assertEquals(0, r.state.value.activeLineIndex)
  }

  @Test fun plainTextPartialScrollDoesNotSelfAdjustOnRelease() = fixture(
    (0..79).joinToString(" ") { "Public fixture sentence $it continues across the flowing page." }) { r ->
    val visibleTrueTransitions = AtomicInteger(0)
    compose.setContent {
      MaterialTheme {
        PlayerLayout(
          PlaybackUi(infoHash = track.infoHash, fileIndex = 0, hasMedia = true, durationMs = 200_000, positionMs = 1100),
          "Public Fixture", "Chapter one", "Chapter 1 of 3", {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        ) { readerModifier, visible ->
          LaunchedEffect(visible) { if (visible) visibleTrueTransitions.incrementAndGet() }
          LyricsView(r, emptyList(), "Public Fixture", {}, readerModifier, isVisible = visible)
        }
      }
    }
    compose.onNodeWithTag("player-pager").performTouchInput { swipeLeft() }
    compose.waitForIdle()
    assertEquals(1, visibleTrueTransitions.get())

    fun scroll() = compose.onNodeWithTag("readalong-lines").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    // First drag exits Follow mode; wait for Follow narration button to settle.
    compose.onNodeWithTag("readalong-lines").performTouchInput {
      down(center)
      moveBy(Offset(0f, -140f), delayMillis = 16L)
      advanceEventTime(80L)
      up()
    }
    compose.waitForIdle()
    compose.onNodeWithText("Follow narration").assertIsDisplayed()

    // Second partial drag deliberately stops mid-line, pauses while held, then releases.
    compose.onNodeWithTag("readalong-lines").performTouchInput {
      down(center)
      moveBy(Offset(0f, -53f), delayMillis = 16L)
      advanceEventTime(120L)
    }
    compose.waitForIdle()
    val heldScroll = scroll()
    compose.onNodeWithTag("readalong-lines").performTouchInput { up() }
    compose.waitForIdle()
    val releasedScroll = scroll()

    assertEquals("Releasing a partial plain-text drag must not snap to line start", heldScroll, releasedScroll, 1.5f)
    assertEquals("Vertical scroll release must not pulse readerVisible", 1, visibleTrueTransitions.get())
  }

  @Test fun embeddedImagesScrollSmoothlyWithoutSnapBackAndSurviveSwipeAndRotation() {
    val dbName = "flow-img-${UUID.randomUUID()}.db"
    val db = TorrentDatabase(compose.activity, dbName)
    val store = ReadAlongStore(db)
    val tempFiles = mutableListOf<File>()
    fun writePng(name: String, width: Int, height: Int, color: Color): File {
      val file = File(compose.activity.cacheDir, "test-$name-${UUID.randomUUID()}.png")
      val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
      bmp.eraseColor(color.toArgb())
      file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
      bmp.recycle()
      tempFiles += file
      return file
    }
    val coverFile = writePng("cover", 480, 720, Color(0xFF2D5A3D))
    val bannerFile = writePng("banner", 720, 320, Color(0xFF3E4C59))
    val titleFile = writePng("title", 480, 720, Color(0xFF5A3D2D))

    val introText = "More Necrons from Black Library.\n\n" +
      (1..4).joinToString("\n\n") { "Various authors catalog entry number $it continues here." }
    val tocText = "Contents.\n\n" +
      (1..6).joinToString("\n\n") { "Chapter $it listing inside the table of contents." }
    val bodyText = "eBook license notice.\n\n" +
      (1..16).joinToString("\n\n") { "Chapter One paragraph $it continues smoothly across the page with multiple words." }

    val chapter2Text = "$introText\n\n$tocText"
    val bannerOffset = introText.length
    val chapter3Text = bodyText
    val titleOffset = "eBook license notice.".length

    val chapters = listOf(
      EpubChapter(
        index = 1,
        id = "cover",
        href = "cover.xhtml",
        title = "Cover",
        text = "",
        wordCount = 0,
        images = listOf(ChapterImagePlacement("cover", 0, "Book Cover", coverFile.absolutePath, 480, 720)),
      ),
      EpubChapter(
        index = 2,
        id = "front",
        href = "front.xhtml",
        title = "Front Matter",
        text = chapter2Text,
        wordCount = chapter2Text.split(' ').size,
        images = listOf(ChapterImagePlacement("banner", bannerOffset, "Black Library", bannerFile.absolutePath, 720, 320)),
      ),
      EpubChapter(
        index = 3,
        id = "ch1",
        href = "ch1.xhtml",
        title = "Chapter One",
        text = chapter3Text,
        wordCount = chapter3Text.split(' ').size,
        images = listOf(ChapterImagePlacement("title", titleOffset, "Title Page", titleFile.absolutePath, 480, 720)),
      ),
    )
    val book = StoredReadAlongBook("flow-img-book", EpubBook("Illustrated Fixture", "Test Author", chapters), "illustrated.epub")
    store.attach(track, book, setOf(0))
    val sentences = ReadAlongText.sentences(book.book, book.id)
    store.saveWindow(
      track,
      book.id,
      0,
      200_000,
      sentences.mapIndexed { i, sentence -> TimedLine(sentence.id, i * 2000L + 1000, i * 2000L + 2900, sentence.text) },
    )
    val r = ReadAlongRepository(compose.activity, store, ReadAlongAudioDecoder { _, _, _ -> error("Cached fixture must not decode") })
    val previous = r.readerPreferences.textSize.value
    var landscape by mutableStateOf(false)
    try {
      compose.runOnUiThread { r.readerPreferences.setTextSize(18); r.activate(track) }
      compose.waitUntil(10_000) { r.state.value.lines.isNotEmpty() }
      // Start near the bottom (Chapter One) so we first scroll up onto the cover image, then back down past images.
      val startLine = sentences.last()
      val startIndex = sentences.lastIndex
      compose.runOnUiThread { r.playback(startIndex * 2000L + 1100L, 200_000, prepared = false) }
      assertTrue(startLine.text.isNotBlank())

      compose.setContent {
        val base = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(base.density * if (landscape) 0.5f else 1f, 1f)) {
          MaterialTheme {
            FlowPlayer(
              r,
              Modifier.requiredSize(if (landscape) 720.dp else 360.dp, if (landscape) 360.dp else 740.dp)
                .consumeWindowInsets(WindowInsets.safeDrawing),
            )
          }
        }
      }
      compose.onNodeWithTag("player-pager").performTouchInput { swipeLeft() }
      compose.waitForIdle()

      fun scroll() = compose.onNodeWithTag("readalong-lines").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

      // Scroll all the way UP to the Cover image at index 0 and verify it stays displayed on release (no snap-back below cover).
      repeat(8) {
        compose.onNodeWithTag("readalong-lines").performTouchInput { swipeDown() }
        compose.waitForIdle()
      }
      compose.onNodeWithTag("reader-image-cover").assertIsDisplayed()
      val coverScrollAfterRelease = scroll()
      assertEquals("Cover image must remain at top after release", 0f, coverScrollAfterRelease, 2f)

      // Drag DOWN partially across the Cover image, hold still, then lift — must not snap back!
      compose.onNodeWithTag("readalong-lines").performTouchInput {
        down(center)
        moveBy(Offset(0f, -140f), delayMillis = 16L)
        advanceEventTime(100L)
      }
      compose.waitForIdle()
      val heldCoverOffset = scroll()
      assertTrue("Drag must have scrolled partway down cover", heldCoverOffset > 20f)
      compose.onNodeWithTag("readalong-lines").performTouchInput { up() }
      compose.waitForIdle()
      assertEquals("Releasing while partially past cover image must not snap back", heldCoverOffset, scroll(), 2f)

      // Scroll down until the Black Library banner image is visible, then drag partway past it and release.
      var bannerVisible = false
      repeat(6) {
        if (!bannerVisible) {
          bannerVisible = compose.onAllNodesWithTag("reader-image-banner").fetchSemanticsNodes().isNotEmpty()
          if (!bannerVisible) {
            compose.onNodeWithTag("readalong-lines").performTouchInput {
              down(center)
              moveBy(Offset(0f, -260f), delayMillis = 16L)
              advanceEventTime(80L)
              up()
            }
            compose.waitForIdle()
          }
        }
      }
      compose.onNodeWithTag("reader-image-banner").assertIsDisplayed()

      // Drag partially across the banner image, hold, and lift — must stay put (no trap at preceding text).
      compose.onNodeWithTag("readalong-lines").performTouchInput {
        down(center)
        moveBy(Offset(0f, -160f), delayMillis = 16L)
        advanceEventTime(100L)
      }
      compose.waitForIdle()
      val heldBannerOffset = scroll()
      compose.onNodeWithTag("readalong-lines").performTouchInput { up() }
      compose.waitForIdle()
      assertEquals("Releasing while crossing banner image must not snap back", heldBannerOffset, scroll(), 2f)

      // Swiping Cover <-> Text while stopped near an image preserves exact scroll position.
      val beforePagerSwipe = scroll()
      compose.onNodeWithTag("player-pager").performTouchInput { swipeRight() }
      compose.onNodeWithTag("player-pager").performTouchInput { swipeLeft() }
      compose.waitForIdle()
      assertEquals("Cover <-> Text swipe must preserve image scroll position", beforePagerSwipe, scroll(), 2f)

      // Rotate while viewing the banner image — must stay near banner instead of jumping back to earlier text.
      compose.runOnUiThread { landscape = true }
      compose.waitForIdle()
      compose.onNodeWithTag("readalong-lines").assertIsDisplayed()
      compose.runOnUiThread { landscape = false }
      compose.waitForIdle()
      assertTrue("Scroll must remain past the cover after rotation round-trip", scroll() > 100f)
    } finally {
      compose.runOnUiThread { r.readerPreferences.setTextSize(previous); r.close() }
      db.close()
      compose.activity.deleteDatabase(dbName)
      tempFiles.forEach { it.delete() }
    }
  }

  @Test fun torrentPreviewSheetBottomFlingDoesNotOscillateAndStillDismisses() {
    val files = (0 until 36).map { idx ->
      PreviewFile(idx, "Vainglorious/Vainglorious - %02d.mp3".format(idx + 1), "Vainglorious - %02d.mp3".format(idx + 1), 15_000_000L, true)
    } + listOf(
      PreviewFile(36, "Vainglorious/cover.jpg", "cover.jpg", 200_000L, false),
      PreviewFile(37, "Vainglorious/info.txt", "info.txt", 4_000L, false),
    )
    val preview = TorrentPreview(
      title = "Ciaphas Cain - Vainglorious - Sandy Mitchell",
      sourceLabel = "AudiobookBay",
      totalBytes = files.sumOf { it.sizeBytes },
      files = files,
    )
    var open by mutableStateOf(true)
    var dismissed = false

    compose.setContent {
      MaterialTheme {
        if (open) {
          TorrentPreviewSheet(
            title = preview.title,
            sourceLabel = preview.sourceLabel,
            preview = preview,
            loading = false,
            error = null,
            adding = false,
            onAdd = {},
            onDismiss = { dismissed = true; open = false },
          )
        }
      }
    }
    compose.waitForIdle()
    compose.onNodeWithTag("preview-file-list").assertIsDisplayed()
    val restingTop = compose.onNodeWithTag("torrent-preview-sheet").fetchSemanticsNode().boundsInRoot.top

    // Perform aggressive fast upward flings all the way into the bottom of the 36-file list.
    repeat(3) {
      compose.onNodeWithTag("preview-file-list").performTouchInput {
        swipeUp(startY = bottom * 0.9f, endY = top * 0.1f, durationMillis = 90L)
      }
      compose.waitForIdle()
    }
    compose.onNodeWithText("Vainglorious - 36.mp3").assertIsDisplayed()

    // Sample sheet top position repeatedly across frames to ensure zero upward jump or oscillation.
    val sampledTops = mutableListOf<Float>()
    repeat(10) {
      Thread.sleep(50)
      compose.waitForIdle()
      sampledTops += compose.onNodeWithTag("torrent-preview-sheet").fetchSemanticsNode().boundsInRoot.top
    }
    val minTop = sampledTops.min()
    val maxTop = sampledTops.max()
    assertTrue("Sheet top jumped above screen (minTop=$minTop, restingTop=$restingTop)", minTop >= restingTop - 8f)
    assertTrue("Sheet oscillated after bottom fling (minTop=$minTop, maxTop=$maxTop)", (maxTop - minTop) <= 4f)

    // Sheet still dismisses cleanly via Cancel.
    compose.onNodeWithText("Cancel").performClick()
    compose.waitForIdle()
    assertTrue("Cancel button must still dismiss TorrentPreviewSheet", dismissed)
  }
}
