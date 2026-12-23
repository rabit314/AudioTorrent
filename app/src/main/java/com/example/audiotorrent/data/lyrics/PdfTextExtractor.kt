package com.example.audiotorrent.data.lyrics

import android.content.Context
import android.graphics.Bitmap
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

data class ExtractedPdfImage(
  val pageNumber: Int,
  val mimeType: String,
  val bytes: ByteArray,
  val width: Int = 0,
  val height: Int = 0,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false
    other as ExtractedPdfImage
    return pageNumber == other.pageNumber && mimeType == other.mimeType && width == other.width && height == other.height && bytes.contentEquals(other.bytes)
  }

  override fun hashCode(): Int {
    var result = pageNumber
    result = 31 * result + mimeType.hashCode()
    result = 31 * result + bytes.contentHashCode()
    result = 31 * result + width
    result = 31 * result + height
    return result
  }
}

data class PdfExtraction(
  val title: String?,
  val author: String?,
  val pages: List<String>,
  val pageImages: Map<Int, List<ExtractedPdfImage>> = emptyMap(),
)

fun interface PdfPageTextReader {
  fun readPages(bytes: ByteArray): PdfExtraction
}

class AndroidPdfPageReader(private val appContext: Context) : PdfPageTextReader {
  override fun readPages(bytes: ByteArray): PdfExtraction {
    ensureInitialized(appContext)
    return try {
      PDDocument.load(ByteArrayInputStream(bytes)).use { document ->
        val info = document.documentInformation
        val title = info?.title?.trim()?.takeIf { it.isNotBlank() }
        val author = info?.author?.trim()?.takeIf { it.isNotBlank() }
        val pageCount = document.numberOfPages.coerceAtMost(MAX_PDF_PAGES)
        val stripper = PDFTextStripper().apply {
          sortByPosition = true
          addMoreFormatting = false
        }
        val pages = ArrayList<String>(pageCount.coerceAtLeast(1))
        val pageImages = LinkedHashMap<Int, List<ExtractedPdfImage>>()
        var totalChars = 0
        var totalImageCount = 0
        var totalImageBytes = 0L
        for (page in 1..pageCount) {
          stripper.startPage = page
          stripper.endPage = page
          val raw = stripper.getText(document).orEmpty()
          pages += raw
          totalChars += raw.length

          if (totalImageCount < BookImageUtils.MAX_IMAGES_PER_BOOK && totalImageBytes < BookImageUtils.MAX_TOTAL_IMAGE_BYTES) {
            val resources = runCatching { document.getPage(page - 1)?.resources }.getOrNull()
            if (resources != null) {
              val extracted = extractPageImages(
                resources = resources,
                pageNumber = page,
                remainingCount = BookImageUtils.MAX_IMAGES_PER_BOOK - totalImageCount,
                remainingBytes = BookImageUtils.MAX_TOTAL_IMAGE_BYTES - totalImageBytes,
                depth = 0,
              )
              if (extracted.isNotEmpty()) {
                pageImages[page] = extracted
                totalImageCount += extracted.size
                totalImageBytes += extracted.sumOf { it.bytes.size.toLong() }
              }
            }
          }

          if (totalChars >= MAX_EXTRACTED_CHARS) break
        }
        PdfExtraction(title, author, pages, pageImages)
      }
    } catch (error: InvalidPasswordException) {
      throw IllegalStateException("This PDF is password-protected and cannot be read.", error)
    }
  }

  private fun extractPageImages(
    resources: PDResources,
    pageNumber: Int,
    remainingCount: Int,
    remainingBytes: Long,
    depth: Int,
  ): List<ExtractedPdfImage> {
    if (remainingCount <= 0 || remainingBytes <= 0L || depth > 1) return emptyList()
    val result = ArrayList<ExtractedPdfImage>()
    var usedBytes = 0L
    val names = runCatching { resources.xObjectNames }.getOrNull() ?: return emptyList()
    for (name in names) {
      if (result.size >= remainingCount || usedBytes >= remainingBytes) break
      val xObject = runCatching { resources.getXObject(name) }.getOrNull() ?: continue
      when (xObject) {
        is PDImageXObject -> {
          if (xObject.width < MIN_PDF_IMAGE_DIM || xObject.height < MIN_PDF_IMAGE_DIM) continue
          val encoded = encodePdfImage(xObject) ?: continue
          if (encoded.bytes.size > BookImageUtils.MAX_SINGLE_IMAGE_BYTES || usedBytes + encoded.bytes.size > remainingBytes) continue
          result += encoded.copy(pageNumber = pageNumber)
          usedBytes += encoded.bytes.size
        }
        is PDFormXObject -> {
          val nestedResources = runCatching { xObject.resources }.getOrNull() ?: continue
          val nested = extractPageImages(
            resources = nestedResources,
            pageNumber = pageNumber,
            remainingCount = remainingCount - result.size,
            remainingBytes = remainingBytes - usedBytes,
            depth = depth + 1,
          )
          result.addAll(nested)
          usedBytes += nested.sumOf { it.bytes.size.toLong() }
        }
      }
    }
    return result
  }

  private fun encodePdfImage(xObject: PDImageXObject): ExtractedPdfImage? = runCatching {
    val rawBitmap = xObject.image ?: return null
    var scaled: Bitmap? = null
    try {
      val target = scaleDownIfNeeded(rawBitmap, MAX_PDF_IMAGE_SIDE)
      scaled = target
      val out = ByteArrayOutputStream()
      val hasAlpha = target.hasAlpha()
      val format = if (hasAlpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
      val mime = if (hasAlpha) "image/png" else "image/jpeg"
      if (!target.compress(format, 85, out)) return null
      val bytes = out.toByteArray()
      if (bytes.isEmpty()) return null
      ExtractedPdfImage(0, mime, bytes, target.width, target.height)
    } finally {
      if (scaled != null && scaled !== rawBitmap && !scaled.isRecycled) scaled.recycle()
      if (!rawBitmap.isRecycled) rawBitmap.recycle()
    }
  }.getOrNull()

  private fun scaleDownIfNeeded(bitmap: Bitmap, maxSide: Int): Bitmap {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= maxSide && h <= maxSide) return bitmap
    val scale = maxSide.toFloat() / maxOf(w, h).toFloat()
    val targetW = (w * scale).toInt().coerceAtLeast(1)
    val targetH = (h * scale).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
  }

  companion object {
    const val MAX_PDF_PAGES = 2_500
    const val MAX_EXTRACTED_CHARS = 12_000_000
    private const val MIN_PDF_IMAGE_DIM = 64
    private const val MAX_PDF_IMAGE_SIDE = 1440
    @Volatile private var initialized = false

    private fun ensureInitialized(context: Context) {
      if (initialized) return
      synchronized(this) {
        if (!initialized) {
          PDFBoxResourceLoader.init(context.applicationContext)
          initialized = true
        }
      }
    }
  }
}

object PdfTextCleanup {
  private val CRLF_REGEX = Regex("\\r\\n?")
  private val SOFT_HYPHEN_REGEX = Regex("\\u00AD")
  private val HYPHEN_BREAK_REGEX = Regex("([\\p{L}])[-\u2010]\\n([\\p{L}])")
  private val PAGE_NUMBER_ONLY_REGEX = Regex("^\\s*(?:page\\s+)?\\d{1,5}\\s*$", RegexOption.IGNORE_CASE)
  private val DIGIT_NORM_REGEX = Regex("\\d+")
  private val HORIZONTAL_WS_REGEX = Regex("[ \\t]+")
  private val LINE_WRAP_REGEX = Regex("(?<![.!?:;\"”’\\]\\n])\\n(?=[\\p{Ll}0-9(\"'“‘])")
  private val MULTI_NL_REGEX = Regex("\\n{3,}")
  private const val MIN_READABLE_TOKENS = 20
  private const val PAGES_PER_SECTION = 15

  fun toBook(extraction: PdfExtraction, fallbackFileName: String): EpubBook {
    val cleanedPages = cleanPages(extraction.pages)
    val allAssets = LinkedHashMap<String, BookImageAsset>()
    val drafts = ArrayList<ChapterImagePlacement>()
    val pagesWithContent = cleanedPages.mapIndexedNotNull { idx, text ->
      val pageNum = idx + 1
      val imgs = extraction.pageImages[pageNum].orEmpty()
      if (text.isBlank() && imgs.isEmpty()) return@mapIndexedNotNull null
      val sb = StringBuilder()
      if (text.isNotBlank()) sb.append(text)
      imgs.forEachIndexed { imgIdx, img ->
        val assetId = "pdf_p${pageNum}_i${imgIdx}"
        allAssets[assetId] = BookImageAsset(assetId, img.mimeType, img.bytes, img.width, img.height)
        val draftIdx = drafts.size
        drafts += ChapterImagePlacement(
          imageId = assetId,
          charOffset = 0,
          altText = "Page $pageNum illustration",
          width = img.width,
          height = img.height,
        )
        sb.append(BookImageUtils.sentinel(draftIdx))
      }
      pageNum to sb.toString().trim()
    }
    val combinedWithSentinels = pagesWithContent.joinToString("\n\n") { it.second }
    val (plainCombined, _) = BookImageUtils.extractPlacementsFromSentinels(combinedWithSentinels, drafts)
    val totalTokens = ReadAlongText.tokens(plainCombined).size
    check(totalTokens >= MIN_READABLE_TOKENS) {
      "This PDF contains scanned images with no selectable text. Use 'Generate script from audio' instead."
    }

    val title = extraction.title?.takeIf { it.isNotBlank() }
      ?: fallbackFileName.substringBeforeLast('.').ifBlank { "Imported PDF" }
    val author = extraction.author?.takeIf { it.isNotBlank() } ?: "Unknown Author"

    val headingChapters = EpubExtractor.parseTextIntoChapters(combinedWithSentinels)
    val chapters = if (headingChapters.size >= 2) {
      headingChapters.map { ch ->
        val (cleanText, placements) = BookImageUtils.extractPlacementsFromSentinels(ch.text, drafts)
        ch.copy(text = cleanText, wordCount = ReadAlongText.tokens(cleanText).size, images = placements)
      }
    } else {
      pagesWithContent.chunked(PAGES_PER_SECTION).mapIndexed { chunkIdx, group ->
        val firstPage = group.first().first
        val lastPage = group.last().first
        val label = if (firstPage == lastPage) "Page $firstPage" else "Pages $firstPage–$lastPage"
        val rawSectionText = group.joinToString("\n\n") { it.second }
        val (sectionText, placements) = BookImageUtils.extractPlacementsFromSentinels(rawSectionText, drafts)
        EpubChapter(
          index = chunkIdx + 1,
          id = "pdf_sec_${chunkIdx + 1}",
          href = "pages_${firstPage}_$lastPage.txt",
          title = label,
          text = sectionText,
          wordCount = ReadAlongText.tokens(sectionText).size,
          images = placements,
        )
      }
    }
    return EpubBook(title, author, chapters, imageAssets = allAssets)
  }

  fun cleanPages(rawPages: List<String>): List<String> {
    if (rawPages.isEmpty()) return emptyList()
    val normalizedLinesPerPage = rawPages.map { page ->
      CRLF_REGEX.replace(page, "\n")
        .replace(SOFT_HYPHEN_REGEX, "")
        .lines()
        .map { it.replace(HORIZONTAL_WS_REGEX, " ").trimEnd() }
    }

    val topCounts = HashMap<String, Int>()
    val bottomCounts = HashMap<String, Int>()
    normalizedLinesPerPage.forEach { lines ->
      val nonEmpty = lines.filter { it.isNotBlank() }
      nonEmpty.firstOrNull()?.let { first ->
        val norm = normalizeHeaderCandidate(first)
        if (norm.length in 3..70) topCounts[norm] = (topCounts[norm] ?: 0) + 1
      }
      nonEmpty.lastOrNull()?.let { last ->
        val norm = normalizeHeaderCandidate(last)
        if (norm.length in 3..70) bottomCounts[norm] = (bottomCounts[norm] ?: 0) + 1
      }
    }
    val repeatedThreshold = (rawPages.size / 3).coerceAtLeast(3)
    val repeatedTops = topCounts.filterValues { it >= repeatedThreshold }.keys
    val repeatedBottoms = bottomCounts.filterValues { it >= repeatedThreshold }.keys

    return normalizedLinesPerPage.map { lines ->
      val trimmed = lines.toMutableList()
      while (trimmed.isNotEmpty() && trimmed.first().isBlank()) trimmed.removeAt(0)
      while (trimmed.isNotEmpty() && trimmed.last().isBlank()) trimmed.removeAt(trimmed.lastIndex)

      if (trimmed.isNotEmpty()) {
        val top = trimmed.first()
        if (PAGE_NUMBER_ONLY_REGEX.matches(top) || normalizeHeaderCandidate(top) in repeatedTops) {
          trimmed.removeAt(0)
        }
      }
      if (trimmed.isNotEmpty()) {
        val bottom = trimmed.last()
        if (PAGE_NUMBER_ONLY_REGEX.matches(bottom) || normalizeHeaderCandidate(bottom) in repeatedBottoms) {
          trimmed.removeAt(trimmed.lastIndex)
        }
      }

      val joined = trimmed
        .filterNot { PAGE_NUMBER_ONLY_REGEX.matches(it) }
        .joinToString("\n") { it.trim() }
      val dehyphenated = HYPHEN_BREAK_REGEX.replace(joined, "$1$2")
      LINE_WRAP_REGEX.replace(dehyphenated, " ")
        .replace(MULTI_NL_REGEX, "\n\n")
        .trim()
    }
  }

  private fun normalizeHeaderCandidate(line: String): String =
    DIGIT_NORM_REGEX.replace(line.trim().lowercase(), "#").replace(HORIZONTAL_WS_REGEX, " ")
}
