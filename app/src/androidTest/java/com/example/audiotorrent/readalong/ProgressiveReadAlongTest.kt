package com.example.audiotorrent.readalong

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.example.audiotorrent.data.TorrentDatabase
import com.example.audiotorrent.data.lyrics.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ProgressiveReadAlongTest {
  private val context: Context get() = ApplicationProvider.getApplicationContext()
  private val text = "The little boat moved slowly across the quiet water."
  private suspend fun main(action: () -> Unit) = withContext(Dispatchers.Main) { action() }
  private suspend fun eventually(condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(10) }

  private suspend fun fixture(failAfterPartial: Boolean, action: suspend (ReadAlongRepository, ReadAlongStore, CompletableDeferred<Unit>) -> Unit) {
    val name = "progressive-${UUID.randomUUID()}.db"; val db = TorrentDatabase(context, name); val store = ReadAlongStore(db)
    val files = File(context.cacheDir, "progressive-${UUID.randomUUID()}")
    val models = SpeechModelManager(object : ContextWrapper(context) { override fun getNoBackupFilesDir() = files })
    models.file.parentFile!!.mkdirs(); models.file.writeBytes(byteArrayOf(1))
    val finish = CompletableDeferred<Unit>()
    val speech = object : SpeechRecognizer {
      override suspend fun transcribe(model: File, pcm: FloatArray): List<SpeechWord> = error("Must publish progressively")
      override suspend fun transcribeProgressive(model: File, pcm: FloatArray, focusMs: Long, onPartial: suspend (List<SpeechWord>) -> Unit): List<SpeechWord> {
        val words = ReadAlongText.tokens(text).mapIndexed { i, token -> SpeechWord(token, 1000L + i * 200, 1180L + i * 200) }
        onPartial(words)
        finish.await()
        if (failAfterPartial) error("Later batch unavailable")
        return words
      }
    }
    val r = ReadAlongRepository(context, store, ReadAlongAudioDecoder { _, _, _ -> FloatArray(1600) }, speech, models)
    val track = ReadAlongTrack("progressive-public", 0)
    val b = StoredReadAlongBook("progressive-book", EpubBook("Public Fixture", "Author", listOf(EpubChapter(1, "one", "one.xhtml", "One", text, 10))), "fixture.epub")
    try {
      store.attach(track, b, setOf(0))
      main { r.activate(track) }; eventually { r.state.value.bookId != null }
      main { r.playback(1500, 100_000); r.setVisible(true) }
      eventually { r.state.value.lines.any { it.isTimed } }
      action(r, store, finish)
    } finally { finish.complete(Unit); main { r.close() }; db.close(); context.deleteDatabase(name); files.deleteRecursively() }
  }

  @Test fun partialTimingIsUsableAndDurableBeforeTheWindowCompletes() = runBlocking {
    fixture(false) { r, store, finish ->
      val track = r.state.value.track!!; val book = r.state.value.bookId!!
      assertEquals(ReadAlongPhase.READY, r.state.value.phase)
      assertEquals(0, r.state.value.activeLineIndex)
      assertTrue(r.state.value.lines.single().isTimed)
      assertEquals(1000L, store.timings(track, book).single().startTimeMs)
      assertFalse(store.windowReady(track, book, 0))
      main { r.setVisible(false) }; finish.complete(Unit)
      eventually { store.windowReady(track, book, 0) }
      assertFalse(store.windowReady(track, book, 20_000))
    }
  }

  @Test fun aLaterBatchFailureKeepsAlreadyConfidentTextReady() = runBlocking {
    fixture(true) { r, store, finish ->
      finish.complete(Unit)
      eventually { r.state.value.recoveryLabel == "Retry matching" }
      assertEquals(ReadAlongPhase.READY, r.state.value.phase)
      assertTrue(r.state.value.lines.single().isTimed)
      assertFalse(store.windowReady(r.state.value.track!!, r.state.value.bookId!!, 0))
    }
  }

  @Test fun multiWindowResyncPassageAndOnceOnlyEmptyHoleSelfHealRecoverAcrossBoundary() = runBlocking {
    val s1 = "The ancient iron cruiser emerged quietly from the silver storm clouds."
    val s2 = "Captain Vorx leaned forward across the brass tactical table."
    val s3 = "Three escort destroyers formed a crescent around the flagship prow."
    val s4 = "Distant signal lanterns flickered along the battered orbital dockyard."
    val s5 = "A steady mechanical hum vibrated through the armored observation gallery."
    val fullBookText = "$s1 $s2 $s3 $s4 $s5"

    val name = "resync-span-${UUID.randomUUID()}.db"
    val db = TorrentDatabase(context, name)
    val store = ReadAlongStore(db)
    val files = File(context.cacheDir, "resync-span-${UUID.randomUUID()}")
    val models = SpeechModelManager(object : ContextWrapper(context) { override fun getNoBackupFilesDir() = files })
    models.file.parentFile!!.mkdirs(); models.file.writeBytes(byteArrayOf(1))

    var lookaheadBalancedCalls = 0
    var silenceWindowCalls = 0
    fun speechWords(sentence: String, startOffsetMs: Long): List<SpeechWord> =
      ReadAlongText.tokens(sentence).mapIndexed { i, tok ->
        SpeechWord(tok, startOffsetMs + i * 300L, startOffsetMs + i * 300L + 240L)
      }

    // Track is 100s long:
    // - Window 0..20s (decodeStart=0): s1 at 2s..6s, s2 at 12s..16s
    // - Window 20..40s (decodeStart=18.5s): s3 at +3.5s..+7.5s (22s..26s), s4 at +11.5s..+15.5s (30s..34s)
    // - Window 40..60s: already has s5 timed at 44s..48s (stops retry span at 40s)
    // - Window 60..80s (decodeStart=58.5s): legacy empty hole (genuine silence) -> auto-heal must try at most ONCE.
    val speech = object : SpeechRecognizer {
      override suspend fun transcribe(model: File, pcm: FloatArray): List<SpeechWord> =
        error("Lookahead narration must use transcribeNarrationWindow, not single-shot transcribe")

      override suspend fun transcribeProgressive(
        model: File,
        pcm: FloatArray,
        focusMs: Long,
        nThreads: Int,
        onPartial: suspend (List<SpeechWord>) -> Unit,
      ): List<SpeechWord> {
        val windowKey = pcm[0].toLong()
        val words = when (windowKey) {
          0L -> speechWords(s1, 2_000L) + speechWords(s2, 12_000L)
          18_500L -> speechWords(s3, 3_500L) + speechWords(s4, 11_500L)
          58_500L -> { silenceWindowCalls++; emptyList() }
          else -> emptyList()
        }
        onPartial(words)
        return words
      }

      override suspend fun transcribeNarrationWindow(
        model: File,
        pcm: FloatArray,
        nThreads: Int,
      ): List<SpeechWord> {
        lookaheadBalancedCalls++
        val windowKey = pcm[0].toLong()
        return when (windowKey) {
          0L -> speechWords(s1, 2_000L) + speechWords(s2, 12_000L)
          18_500L -> speechWords(s3, 3_500L) + speechWords(s4, 11_500L)
          58_500L -> { silenceWindowCalls++; emptyList() }
          else -> emptyList()
        }
      }
    }

    val decoder = ReadAlongAudioDecoder { _, startMs, _ ->
      FloatArray(1600).also { it[0] = startMs.toFloat() }
    }
    val r = ReadAlongRepository(context, store, decoder, speech, models)
    val prevMode = r.readerPreferences.syncMode.value
    val track = ReadAlongTrack("resync-span-track", 0)
    val stored = StoredReadAlongBook(
      "resync-span-book",
      EpubBook("Span Fixture", "Author", listOf(EpubChapter(1, "c1", "c1.xhtml", "One", fullBookText, 50))),
      "fixture.epub",
    )
    try {
      // Simulate legacy v0.7.0 DB state: windows sealed as complete, with a stale/wrong timing inside 0..20s
      // (sentence 4 wrongly placed at 14s) and empty matched=0 holes in 20..40s and 60..80s.
      store.attach(track, stored, setOf(0))
      val sentences = ReadAlongText.sentences(stored.book, stored.id)
      assertEquals(5, sentences.size)
      store.saveWindow(track, stored.id, 0L, 20_000L, listOf(TimedLine(sentences[3].id, 14_000L, 17_000L, "")))
      store.saveWindow(track, stored.id, 20_000L, 40_000L, emptyList())
      store.saveWindow(track, stored.id, 40_000L, 60_000L, listOf(TimedLine(sentences[4].id, 44_000L, 48_000L, "")))
      store.saveWindow(track, stored.id, 60_000L, 80_000L, emptyList())
      store.saveWindow(track, stored.id, 80_000L, 100_000L, emptyList())

      main {
        r.readerPreferences.setSyncMode(SyncMode.BALANCED)
        r.activate(track)
      }
      eventually { r.state.value.bookId != null }
      main {
        r.playback(13_000L, 100_000L, track = track, prepared = true, isPlaying = true)
        r.setVisible(true)
      }

      // User taps "Re-sync passage" while playing sentence 2 (at 13s inside 0..20s):
      // It must clear [0..40s), replace the stale blocking timing, and recover ALL 5 sentences across the 20s boundary.
      main { r.retryCurrentPassage() }
      eventually { r.state.value.lines.all { it.isTimed } && store.windowReady(track, stored.id, 20_000L) }
      assertEquals(5, r.state.value.matchedSentences)
      assertTrue("Lookahead window 20..40s must use transcribeNarrationWindow", lookaheadBalancedCalls >= 1)
      // Verify sentence 4's stale 14s timing was replaced by its true ~30s timing.
      assertTrue(r.state.value.lines[3].startTimeMs >= 29_000L)
      assertEquals(0, silenceWindowCalls)

      // Now move playhead into legacy empty window 60..80s (genuine silence):
      // auto-heal should retry it ONCE and never spin in an infinite loop on subsequent playback ticks.
      main { r.playback(65_000L, 100_000L, track = track, prepared = true, isPlaying = true) }
      eventually { silenceWindowCalls == 1 && store.windowReady(track, stored.id, 60_000L) }
      repeat(3) { tick ->
        main { r.playback(67_000L + tick * 2_000L, 100_000L, track = track, prepared = true, isPlaying = true) }
        delay(80)
      }
      assertEquals("Auto-heal must not loop on genuine silence windows", 1, silenceWindowCalls)
    } finally {
      main { r.readerPreferences.setSyncMode(prevMode); r.close() }
      db.close()
      context.deleteDatabase(name)
      files.deleteRecursively()
    }
  }
}
