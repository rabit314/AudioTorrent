package com.example.audiotorrent.data.catalog

import com.example.audiotorrent.data.audiobookbay.AudioBookItem
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeDiscoveryState(
  val selectedSource: AudioBookSource = AudioBookSource.AUDIOBOOKBAY,
  val itemsBySource: Map<AudioBookSource, List<AudioBookItem>> = emptyMap(),
  val loadingSources: Set<AudioBookSource> = emptySet(),
  val errorsBySource: Map<AudioBookSource, String> = emptyMap(),
) {
  val activeItems: List<AudioBookItem> get() = itemsBySource[selectedSource].orEmpty()
  val isActiveLoading: Boolean get() = selectedSource in loadingSources
  val activeError: String? get() = errorsBySource[selectedSource]
}

/**
 * Caches page-1 homepage discovery feeds independently per [AudioBookSource].
 * Survives navigation between screens, loads non-selected sources lazily on demand,
 * and falls back once from AudiobookBay to HDAudiobooks if cold-start ABB fails.
 */
class HomeDiscoveryFeed(
  initialSource: AudioBookSource = AudioBookSource.AUDIOBOOKBAY,
  private val onSourceSelected: (AudioBookSource) -> Unit = {},
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
  private val loader: suspend (AudioBookSource, String, Int) -> AudioCatalogPage,
) {
  private val mutable = MutableStateFlow(HomeDiscoveryState(selectedSource = initialSource))
  val state: StateFlow<HomeDiscoveryState> = mutable.asStateFlow()

  private val jobs = mutableMapOf<AudioBookSource, Job>()
  private var userSelectedManually = false
  private var coldStartFallbackTriggered = false

  fun ensureLoaded(source: AudioBookSource = mutable.value.selectedSource) {
    val current = mutable.value
    if (source in current.loadingSources) return
    if (!current.itemsBySource[source].isNullOrEmpty()) return
    load(source)
  }

  fun selectSource(source: AudioBookSource) {
    userSelectedManually = true
    mutable.update { it.copy(selectedSource = source) }
    onSourceSelected(source)
    ensureLoaded(source)
  }

  fun refresh(source: AudioBookSource = mutable.value.selectedSource) {
    load(source, force = true)
  }

  private fun load(source: AudioBookSource, force: Boolean = false) {
    if (!force && source in mutable.value.loadingSources) return
    jobs.remove(source)?.cancel()
    mutable.update {
      it.copy(
        loadingSources = it.loadingSources + source,
        errorsBySource = it.errorsBySource - source,
      )
    }
    val job = scope.launch(start = CoroutineStart.LAZY) {
      try {
        val page = loader(source, "", 1)
        ensureActive()
        mutable.update {
          it.copy(
            itemsBySource = it.itemsBySource + (source to page.books),
            loadingSources = it.loadingSources - source,
            errorsBySource = it.errorsBySource - source,
          )
        }
      } catch (error: CancellationException) {
        throw error
      } catch (error: Exception) {
        val message = error.message?.takeIf(String::isNotBlank) ?: "${source.label} is unavailable right now."
        mutable.update {
          it.copy(
            loadingSources = it.loadingSources - source,
            errorsBySource = it.errorsBySource + (source to message),
          )
        }
        if (
          source == AudioBookSource.AUDIOBOOKBAY &&
          !userSelectedManually &&
          !coldStartFallbackTriggered &&
          mutable.value.selectedSource == AudioBookSource.AUDIOBOOKBAY
        ) {
          coldStartFallbackTriggered = true
          mutable.update { it.copy(selectedSource = AudioBookSource.HDAUDIOBOOKS) }
          ensureLoaded(AudioBookSource.HDAUDIOBOOKS)
        }
      } finally {
        if (jobs[source] === currentCoroutineContext()[Job]) {
          jobs.remove(source)
        }
      }
    }
    jobs[source] = job
    job.start()
  }

  companion object {
    val ORDERED_SOURCES: List<AudioBookSource> = listOf(
      AudioBookSource.AUDIOBOOKBAY,
      AudioBookSource.HDAUDIOBOOKS,
      AudioBookSource.LIBRIVOX,
    )

    fun sectionTitle(source: AudioBookSource): String = when (source) {
      AudioBookSource.AUDIOBOOKBAY -> "Trending on AudiobookBay"
      AudioBookSource.HDAUDIOBOOKS -> "Latest on HDAudiobooks"
      AudioBookSource.LIBRIVOX -> "Browse LibriVox"
    }

    fun fromPersisted(raw: String?): AudioBookSource =
      AudioBookSource.entries.firstOrNull { it.name == raw } ?: AudioBookSource.AUDIOBOOKBAY
  }
}
