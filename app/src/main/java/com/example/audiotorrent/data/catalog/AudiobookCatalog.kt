package com.example.audiotorrent.data.catalog

import com.example.audiotorrent.data.audiobookbay.*
import kotlinx.coroutines.*

data class AudioCatalogPage(val books: List<AudioBookItem>, val hasMore: Boolean)

/** Sources are independent: an empty or failed source response never gates others. */
class AudiobookCatalog(
  private val bay: AudioBookBayClient,
  private val librivox: LibriVoxClient,
  private val hdaudiobooks: HdAudiobooksClient = HdAudiobooksClient(),
) {
  suspend fun page(source: AudioBookSource, query: String, page: Int): AudioCatalogPage {
    return when (source) {
      AudioBookSource.AUDIOBOOKBAY -> {
        (if (query.isBlank()) bay.getLatestPage(page) else bay.searchPage(query, page = page)).getOrThrow()
      }
      AudioBookSource.LIBRIVOX -> librivox.page(query, page)
      AudioBookSource.HDAUDIOBOOKS -> hdaudiobooks.page(query, page)
    }
  }
  suspend fun detail(item: AudioBookItem): AudioBookDetail = when (item.source) {
    AudioBookSource.AUDIOBOOKBAY -> {
      bay.login() // Preserve the old screen's access step without delaying independent catalogs.
      bay.getDetailAndMagnet(item).getOrThrow()
    }
    AudioBookSource.LIBRIVOX -> librivox.detail(item)
    AudioBookSource.HDAUDIOBOOKS -> hdaudiobooks.detail(item)
  }
  companion object {
    fun rank(books: List<AudioBookItem>, query: String): List<AudioBookItem> {
      val words = query.lowercase().split(Regex("\\W+")).filter(String::isNotBlank).toSet()
      return books.distinctBy { it.source to it.providerId }.sortedWith(compareByDescending<AudioBookItem> { book ->
        val title = book.title.lowercase().split(Regex("\\W+")).filter(String::isNotBlank).toSet()
        val author = book.author.lowercase().split(Regex("\\W+")).filter(String::isNotBlank).toSet()
        val extra = if (book.searchText.isBlank()) emptySet() else {
          book.searchText.lowercase().split(Regex("\\W+")).filter(String::isNotBlank).toSet() - title - author
        }
        words.intersect(title).size * 10 + words.intersect(author).size * 5 + words.intersect(extra).size * 4 +
          (if (title == words && words.isNotEmpty()) 100 else 0) + (if (author == words && words.isNotEmpty()) 150 else 0)
      }.thenBy {
        when (it.source) {
          AudioBookSource.LIBRIVOX -> 0
          AudioBookSource.HDAUDIOBOOKS -> 1
          AudioBookSource.AUDIOBOOKBAY -> 2
        }
      })
    }
  }
}
