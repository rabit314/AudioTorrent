package com.example.audiotorrent.ui.player

import com.example.audiotorrent.data.lyrics.BookSentence
import com.example.audiotorrent.data.lyrics.EpubChapter
import com.example.audiotorrent.data.lyrics.TextSyncSource
import com.example.audiotorrent.data.lyrics.TimedLine

private val PARAGRAPH_SPLIT_REGEX = Regex("\\r?\\n[\\t \\r]*\\n+")
private val WHITESPACE_REGEX = Regex("\\s+")

/** Inline image anchored between or within chapters, rendered without disturbing sentence IDs. */
data class ReaderImage(
  val id: String,
  val filePath: String,
  val altText: String = "",
  val width: Int = 0,
  val height: Int = 0,
)

/** Display ranges point back to immutable narration/correction IDs, never new timing units. */
data class ReaderSentenceRange(val sentenceId: Long, val start: Int, val end: Int)
data class ReaderParagraph(
  val key: String,
  val text: String,
  val ranges: List<ReaderSentenceRange>,
  val image: ReaderImage? = null,
) {
  val isImage: Boolean get() = image != null
  fun sentenceAt(offset: Int): Long? = ranges.firstOrNull { offset >= it.start && offset < it.end }?.sentenceId
}

fun readerParagraphs(lines: List<TimedLine>, source: TextSyncSource?): List<ReaderParagraph> {
  val paragraphs = ArrayList<ReaderParagraph>()
  val text = StringBuilder()
  val ranges = ArrayList<ReaderSentenceRange>()
  val cues = source == TextSyncSource.LRC || source == TextSyncSource.SRT
  fun flush() {
    if (ranges.isNotEmpty()) paragraphs += ReaderParagraph("${ranges.first().sentenceId}:${paragraphs.size}", text.toString(), ranges.toList())
    text.clear(); ranges.clear()
  }
  lines.forEach { line ->
    if (cues || line.isParagraphStart) flush()
    // A source paragraph can fall inside an unchanged timing unit. Preserve both boundaries and ID.
    line.text.split(PARAGRAPH_SPLIT_REGEX).forEachIndexed { index, part ->
      if (index > 0) flush()
      val words = part.replace(WHITESPACE_REGEX, " ").trim()
      if (words.isNotEmpty()) {
        if (text.isNotEmpty()) text.append(' ')
        val start = text.length
        text.append(words)
        ranges += ReaderSentenceRange(line.id, start, text.length)
      }
    }
  }
  flush()
  return paragraphs
}

/**
 * Interleaves embedded chapter images at their original character offsets alongside the flowing
 * text paragraphs. Books without images delegate directly to [readerParagraphs].
 */
fun readerParagraphsWithImages(
  sentences: List<BookSentence>,
  chapters: List<EpubChapter>,
  source: TextSyncSource?,
): List<ReaderParagraph> {
  if (chapters.none { it.images.any { img -> img.filePath.isNotBlank() } }) {
    return readerParagraphs(sentences.map { it.withTiming(null) }, source)
  }
  val paragraphs = ArrayList<ReaderParagraph>()
  val text = StringBuilder()
  val ranges = ArrayList<ReaderSentenceRange>()
  val cues = source == TextSyncSource.LRC || source == TextSyncSource.SRT
  fun flush() {
    if (ranges.isNotEmpty()) paragraphs += ReaderParagraph("${ranges.first().sentenceId}:${paragraphs.size}", text.toString(), ranges.toList())
    text.clear(); ranges.clear()
  }
  val sentencesByChapter = sentences.groupBy { it.chapterIndex }
  var globalImageSeq = 0
  for (chapter in chapters) {
    flush()
    val chSentences = sentencesByChapter[chapter.index].orEmpty()
    val chImages = chapter.images.filter { it.filePath.isNotBlank() }.sortedBy { it.charOffset }
    var imgIdx = 0
    fun emitImage(order: Int) {
      val img = chImages[order]
      flush()
      paragraphs += ReaderParagraph(
        key = "img:${chapter.index}:${img.imageId}:${globalImageSeq++}",
        text = "",
        ranges = emptyList(),
        image = ReaderImage(
          id = img.imageId,
          filePath = img.filePath,
          altText = img.altText,
          width = img.width,
          height = img.height,
        ),
      )
    }
    for (sentence in chSentences) {
      val anchorPos = if (sentence.charStart >= 0) sentence.charStart else Int.MAX_VALUE
      while (imgIdx < chImages.size && chImages[imgIdx].charOffset <= anchorPos) {
        emitImage(imgIdx++)
      }
      if (cues || sentence.isParagraphStart) flush()
      sentence.text.split(PARAGRAPH_SPLIT_REGEX).forEachIndexed { index, part ->
        if (index > 0) flush()
        val words = part.replace(WHITESPACE_REGEX, " ").trim()
        if (words.isNotEmpty()) {
          if (text.isNotEmpty()) text.append(' ')
          val start = text.length
          text.append(words)
          ranges += ReaderSentenceRange(sentence.id, start, text.length)
        }
      }
    }
    while (imgIdx < chImages.size) {
      emitImage(imgIdx++)
    }
  }
  flush()
  return paragraphs
}
