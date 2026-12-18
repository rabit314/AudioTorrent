package com.example.audiotorrent

import com.example.audiotorrent.data.audiobookbay.AudioBookItem
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.catalog.AudioCatalogPage
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class HomeDiscoveryFeedTest {

  private fun book(source: AudioBookSource, id: String, title: String) = AudioBookItem(
    title = title,
    author = "Author $id",
    detailUrl = "https://example.org/${source.name.lowercase()}/$id",
    source = source,
    providerId = id,
  )

  @Test
  fun cachesPerSourceAndOnlyFetchesEachSourceOnceUntilRefreshed() = runTest {
    val calls = mutableMapOf<AudioBookSource, Int>()
    val saved = mutableListOf<AudioBookSource>()
    val feed = HomeDiscoveryFeed(
      initialSource = AudioBookSource.AUDIOBOOKBAY,
      onSourceSelected = { saved.add(it) },
      scope = this,
    ) { source, query, page ->
      assertEquals("", query)
      assertEquals(1, page)
      calls[source] = (calls[source] ?: 0) + 1
      AudioCatalogPage(listOf(book(source, "${calls[source]}", "${source.label} Book ${calls[source]}")), true)
    }

    feed.ensureLoaded()
    runCurrent()
    assertEquals(1, calls[AudioBookSource.AUDIOBOOKBAY])
    assertEquals("AudiobookBay Book 1", feed.state.value.activeItems.single().title)

    // Switch to HDAudiobooks: loads HDAudiobooks once and persists preference
    feed.selectSource(AudioBookSource.HDAUDIOBOOKS)
    runCurrent()
    assertEquals(listOf(AudioBookSource.HDAUDIOBOOKS), saved)
    assertEquals(1, calls[AudioBookSource.HDAUDIOBOOKS])
    assertEquals("HDAudiobooks Book 1", feed.state.value.activeItems.single().title)

    // Switch back to AudiobookBay: served from cache without re-fetching
    feed.selectSource(AudioBookSource.AUDIOBOOKBAY)
    runCurrent()
    assertEquals(1, calls[AudioBookSource.AUDIOBOOKBAY])
    assertEquals("AudiobookBay Book 1", feed.state.value.activeItems.single().title)

    // Explicit refresh forces a fresh fetch
    feed.refresh(AudioBookSource.AUDIOBOOKBAY)
    runCurrent()
    assertEquals(2, calls[AudioBookSource.AUDIOBOOKBAY])
    assertEquals("AudiobookBay Book 2", feed.state.value.activeItems.single().title)
  }

  @Test
  fun coldStartAudiobookBayFailureFallsBackToHdAudiobooksWithoutOverwritingSavedPreference() = runTest {
    val saved = mutableListOf<AudioBookSource>()
    val feed = HomeDiscoveryFeed(
      initialSource = AudioBookSource.AUDIOBOOKBAY,
      onSourceSelected = { saved.add(it) },
      scope = this,
    ) { source, _, _ ->
      when (source) {
        AudioBookSource.AUDIOBOOKBAY -> throw IOException("ABB unreachable")
        AudioBookSource.HDAUDIOBOOKS -> AudioCatalogPage(listOf(book(source, "hd-1", "Dune")), true)
        AudioBookSource.LIBRIVOX -> AudioCatalogPage(emptyList(), false)
      }
    }

    feed.ensureLoaded()
    runCurrent()

    // Automatically switched to HDAudiobooks and loaded its feed
    assertEquals(AudioBookSource.HDAUDIOBOOKS, feed.state.value.selectedSource)
    assertEquals("Dune", feed.state.value.activeItems.single().title)
    assertNull(feed.state.value.activeError)
    // Auto-fallback does NOT overwrite the user's persisted preference
    assertTrue(saved.isEmpty())
    // Original ABB error is preserved if the user explicitly switches back to ABB
    assertEquals("ABB unreachable", feed.state.value.errorsBySource[AudioBookSource.AUDIOBOOKBAY])
  }

  @Test
  fun manualSelectionFailureShowsErrorAndRecoversOnRetry() = runTest {
    var shouldFail = true
    val feed = HomeDiscoveryFeed(
      initialSource = AudioBookSource.HDAUDIOBOOKS,
      scope = this,
    ) { source, _, _ ->
      if (source == AudioBookSource.AUDIOBOOKBAY && shouldFail) {
        throw IOException("Network timeout")
      }
      AudioCatalogPage(listOf(book(source, "1", "${source.label} Title")), true)
    }

    feed.selectSource(AudioBookSource.AUDIOBOOKBAY)
    runCurrent()
    // Manual selection must NOT auto-fallback away from user's chosen tab
    assertEquals(AudioBookSource.AUDIOBOOKBAY, feed.state.value.selectedSource)
    assertEquals("Network timeout", feed.state.value.activeError)
    assertTrue(feed.state.value.activeItems.isEmpty())

    shouldFail = false
    feed.refresh()
    runCurrent()
    assertNull(feed.state.value.activeError)
    assertEquals("AudiobookBay Title", feed.state.value.activeItems.single().title)
  }

  @Test
  fun sectionTitlesAndPersistedSourceParsingWork() {
    assertEquals("Trending on AudiobookBay", HomeDiscoveryFeed.sectionTitle(AudioBookSource.AUDIOBOOKBAY))
    assertEquals("Latest on HDAudiobooks", HomeDiscoveryFeed.sectionTitle(AudioBookSource.HDAUDIOBOOKS))
    assertEquals("Browse LibriVox", HomeDiscoveryFeed.sectionTitle(AudioBookSource.LIBRIVOX))
    assertEquals(AudioBookSource.HDAUDIOBOOKS, HomeDiscoveryFeed.fromPersisted("HDAUDIOBOOKS"))
    assertEquals(AudioBookSource.AUDIOBOOKBAY, HomeDiscoveryFeed.fromPersisted("UNKNOWN"))
    assertEquals(AudioBookSource.AUDIOBOOKBAY, HomeDiscoveryFeed.fromPersisted(null))
  }
}
