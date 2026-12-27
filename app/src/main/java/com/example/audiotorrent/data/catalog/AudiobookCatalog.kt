package com.example.audiotorrent.data.catalog

import com.example.audiotorrent.data.audiobookbay.*
import kotlinx.coroutines.*

data class AudioCatalogPage(
  val books: List<AudioBookItem>,
  val hasMore: Boolean,
  val resolvedPage: Int? = null,
)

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
    private val NON_WORD_REGEX = Regex("\\W+")
    private val RANK_STOPWORDS = setOf(
      "the", "and", "for", "with", "from", "into", "that", "this", "of", "in", "to", "by", "on", "at", "an", "a", "or"
    )

    private fun normalizeTokens(text: String): List<String> =
      text.lowercase().split(NON_WORD_REGEX).filter(String::isNotBlank)

    fun rank(books: List<AudioBookItem>, query: String): List<AudioBookItem> {
      val orderedWords = normalizeTokens(query)
      val words = orderedWords.toSet()
      val meaningful = words.filter { it.length >= 2 && it !in RANK_STOPWORDS }.toSet().ifEmpty { words }
      val phrase = if (orderedWords.size >= 2) orderedWords.joinToString(" ") else ""
      return books.distinctBy { it.source to it.providerId }.sortedWith(compareByDescending<AudioBookItem> { book ->
        val titleTokens = normalizeTokens(book.title)
        val authorTokens = normalizeTokens(book.author)
        val extraTokens = if (book.searchText.isBlank()) emptyList() else normalizeTokens(book.searchText)
        val title = titleTokens.toSet()
        val author = authorTokens.toSet()
        val extra = extraTokens.toSet() - title - author
        val allBookWords = title + author + extra

        var score = words.intersect(title).size * 10 +
          words.intersect(author).size * 5 +
          words.intersect(extra).size * 4 +
          (if (title == words && words.isNotEmpty()) 100 else 0) +
          (if (author == words && words.isNotEmpty()) 150 else 0)

        if (meaningful.size >= 2 && allBookWords.containsAll(meaningful)) {
          score += 20
        }
        if (phrase.isNotEmpty()) {
          val titleNorm = titleTokens.joinToString(" ")
          if (titleNorm.contains(phrase)) {
            score += 25
          } else {
            val secondaryNorm = (authorTokens + extraTokens).joinToString(" ")
            if (secondaryNorm.contains(phrase)) {
              score += 10
            }
          }
        }
        score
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
