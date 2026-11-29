package com.example.audiotorrent

import com.example.audiotorrent.data.lyrics.*
import com.example.audiotorrent.ui.player.PlayerSeekGesture
import com.example.audiotorrent.ui.player.PlayerTrackKey
import org.junit.Assert.*
import org.junit.Test

class PlayerReadAlongRegressionTest {
  private fun row(image: String) = """
    <table id="tablelibgen">
      <tbody>
        <tr>
          <td>$image</td>
          <td><a href="edition.php?id=1">Example</a></td>
          <td>Author</td><td></td><td>2020</td><td>English</td><td>100</td><td>1 MB</td><td>epub</td>
          <td><a href="/ads.php?md5=0123456789abcdef0123456789abcdef">1</a></td>
        </tr>
      </tbody>
    </table>
  """.trimIndent()

  @Test fun normalAndRenderedCardsResolveLazyAndNormalCoverUrls() {
    assertEquals("https://covers.example/book.jpg", LibGenClient.parseResults(row("<img data-src='//covers.example/book.jpg' src='placeholder.jpg'>"), "https://libgen.li/index.php?req=query").single().coverUrl)
    assertEquals("https://libgen.li/covers/book.jpg", LibGenClient.parseResults(row("<img src='../covers/book.jpg'>"), "https://libgen.li/s/query").single().coverUrl)
    assertEquals("https://libgen.li/book/cover.jpg", LibGenClient.parseResults(row("<img src='cover.jpg'>"), "https://libgen.li/book/1").single().coverUrl)
  }

  @Test fun missingOrInvalidCoverDoesNotLoseEditionAndNormalUrlIsFallback() {
    assertNull(LibGenClient.parseResults(row(""), LibGenClient.BASE).single().coverUrl)
    assertNull(LibGenClient.parseResults(row("<img src='data:image/png;base64,abc'>"), LibGenClient.BASE).single().coverUrl)
    assertEquals("${LibGenClient.BASE}/real.jpg", LibGenClient.parseResults(row("<img data-src='javascript:alert(1)' src='/real.jpg'>"), LibGenClient.BASE).single().coverUrl)
  }

  @Test fun trustworthyTimingsAndTranscriptsNeverOfferEstimation() {
    val matching = ReadAlongState(bookId = "b", source = TextSyncSource.NARRATION, phase = ReadAlongPhase.NEEDS_MODEL)
    assertTrue(matching.canEstimate)
    assertFalse(matching.copy(matchedSentences = 1).canEstimate)
    assertFalse(matching.copy(source = TextSyncSource.LRC).canEstimate)
    assertFalse(matching.copy(source = TextSyncSource.SRT).canEstimate)
    assertFalse(matching.copy(phase = ReadAlongPhase.ERROR, recoveryLabel = "Choose another file").canEstimate)
    assertTrue(matching.copy(phase = ReadAlongPhase.ERROR, recoveryLabel = "Retry matching").canEstimate)
    assertFalse(matching.copy(phase = ReadAlongPhase.READY).canEstimate)
    assertTrue(matching.copy(phase = ReadAlongPhase.READY, alignmentAttempted = true).canEstimate)
  }

  @Test fun acquisitionAndSyncHaveOnePrioritizedLabel() {
    val both = ReadAlongState(phase = ReadAlongPhase.PREPARING, searching = true)
    assertEquals("Searching for book text…", both.progressLabel)
    assertEquals("Downloading Example…", both.copy(lookupMessage = "Downloading Example…").progressLabel)
    assertEquals("Downloading speech model… 25%", both.copy(modelProgress = 25).progressLabel)
    assertEquals("Preparing read-along…", both.copy(searching = false).progressLabel)
    assertNull(both.copy(searching = false, phase = ReadAlongPhase.READY).progressLabel)
  }

  @Test fun unfinishedSeekCannotJumpTheNextTrack() {
    val track = PlayerTrackKey("a", 2)
    val gesture = PlayerSeekGesture(track, 0.5f)
    assertEquals(5_000L, gesture.positionFor(track, 10_000))
    assertNull(gesture.positionFor(PlayerTrackKey("a", 3), 10_000))
    assertNull(gesture.positionFor(PlayerTrackKey("b", 2), 10_000))
    assertNull(gesture.positionFor(track, 0))
  }
}
