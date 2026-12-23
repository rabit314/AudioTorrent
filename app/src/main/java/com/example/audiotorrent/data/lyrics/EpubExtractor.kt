package com.example.audiotorrent.data.lyrics

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipInputStream

object EpubExtractor {
  private val CHAPTER_PATTERN = Regex(
    "(?m)^(?:(?:chapter|part|section|book)\\s+(?:\\d{1,4}|[ivxlcdm]{1,7}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth)(?:\\b|[\\t :.\\-–—])|(?:prologue|epilogue)\\b)[^\\r\\n]*$",
    RegexOption.IGNORE_CASE,
  )
  private val XML_ENCODING_REGEX = Regex("""<\?xml[^>]*encoding\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
  private val WHITESPACE_REGEX = Regex("\\s+")
  private val HORIZONTAL_WS_REGEX = Regex("[ \\t]+")
  private val MULTI_NEWLINE_REGEX = Regex("\\n{3,}")
  private const val MAX_FB2_EXPANDED = 24 * 1024 * 1024
  private const val MAX_ZIP_ENTRIES = 10_000

  fun extractBookFromBytes(bytes: ByteArray, fileName: String): EpubBook {
    val lower = fileName.lowercase()
    if (lower.endsWith(".epub")) {
      return EpubStructureParser.parse(ByteArrayInputStream(bytes))
    }
    if (lower.endsWith(".fb2")) {
      return parseFb2Bytes(bytes, fileName)
    }

    // TXT file handling: split by Chapter headers if present, or split into sensible segments
    val rawText = decodeTextBytes(bytes)
    val title = fileName.substringBeforeLast('.')
    val chapters = parseTextIntoChapters(rawText)
    return EpubBook(title, "Unknown Author", chapters)
  }

  fun extractZipBookFromBytes(bytes: ByteArray, fileName: String): EpubBook {
    val epubError = runCatching { return EpubStructureParser.parse(ByteArrayInputStream(bytes)) }.exceptionOrNull()
    val fb2Bytes = extractEntryByExtensionFromZip(bytes, ".fb2")
    if (fb2Bytes != null) {
      return parseFb2Bytes(fb2Bytes, fileName)
    }
    val txtBytes = extractEntryByExtensionFromZip(bytes, ".txt")
    if (txtBytes != null) {
      val rawText = decodeTextBytes(txtBytes)
      val title = fileName.removeSuffix(".zip").substringBeforeLast('.').ifBlank { "Imported Book" }
      val chapters = parseTextIntoChapters(rawText)
      require(chapters.isNotEmpty()) { "This archive does not contain readable text." }
      return EpubBook(title, "Unknown Author", chapters)
    }
    if (epubError != null) throw epubError
    error("This archive does not contain a readable EPUB, FB2, or TXT book.")
  }

  fun parseFb2Bytes(bytes: ByteArray, fallbackFileName: String): EpubBook =
    parseFb2(decodeXmlBytes(bytes), fallbackFileName)

  internal fun decodeXmlBytes(bytes: ByteArray): String {
    if (bytes.size >= 2) {
      if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
      if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
      return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    val asciiHead = String(bytes, 0, minOf(bytes.size, 512), Charsets.ISO_8859_1)
    val declared = XML_ENCODING_REGEX.find(asciiHead)?.groupValues?.getOrNull(1)?.trim()
    val charset = declared?.let { name -> runCatching { Charset.forName(name) }.getOrNull() } ?: Charsets.UTF_8
    return String(bytes, charset)
  }

  private fun decodeTextBytes(bytes: ByteArray): String {
    if (bytes.size >= 2) {
      if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
      if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
      return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    return String(bytes, Charsets.UTF_8)
  }

  fun parseFb2(xml: String, fallbackFileName: String): EpubBook {
    val doc = Jsoup.parse(xml, "", Parser.xmlParser())
    val title = doc.selectFirst("description > title-info > book-title")?.text()?.trim()?.takeIf { it.isNotBlank() }
      ?: fallbackFileName.substringBeforeLast('.').ifBlank { "Imported FB2" }
    val author = doc.select("description > title-info > author").mapNotNull { authorEl ->
      listOfNotNull(
        authorEl.selectFirst("first-name")?.text()?.trim(),
        authorEl.selectFirst("middle-name")?.text()?.trim(),
        authorEl.selectFirst("last-name")?.text()?.trim(),
      ).filter { it.isNotBlank() }.joinToString(" ").takeIf { it.isNotBlank() }
    }.joinToString(", ").ifBlank { "Unknown Author" }

    val decodedBinaries = LinkedHashMap<String, BookImageAsset>()
    var totalImageBytes = 0L
    for (binary in doc.select("FictionBook > binary")) {
      if (decodedBinaries.size >= BookImageUtils.MAX_IMAGES_PER_BOOK || totalImageBytes >= BookImageUtils.MAX_TOTAL_IMAGE_BYTES) break
      val id = binary.attr("id").trim()
      if (id.isBlank()) continue
      val encoded = binary.text().trim()
      if (encoded.isBlank() || encoded.length > BookImageUtils.MAX_SINGLE_IMAGE_BYTES * 2) continue
      val bytes = runCatching { Base64.getMimeDecoder().decode(encoded) }.getOrNull() ?: continue
      if (bytes.size > BookImageUtils.MAX_SINGLE_IMAGE_BYTES || totalImageBytes + bytes.size > BookImageUtils.MAX_TOTAL_IMAGE_BYTES) continue
      val mime = BookImageUtils.detectRasterMimeType(bytes, binary.attr("content-type")) ?: continue
      val (w, h) = BookImageUtils.probeDimensions(bytes)
      if (!BookImageUtils.isSubstantialImage(w, h)) continue
      decodedBinaries[id.lowercase(Locale.ROOT)] = BookImageAsset(id.lowercase(Locale.ROOT), mime, bytes, w, h)
      totalImageBytes += bytes.size
    }
    val referencedAssets = LinkedHashMap<String, BookImageAsset>()

    val bodies = doc.select("FictionBook > body").filterNot { it.attr("name").equals("notes", true) }
    val sectionEls = bodies.flatMap { body ->
      val topSections = body.children().filter { it.tagName().equals("section", true) }
      if (topSections.isNotEmpty()) topSections else listOf(body)
    }

    val chapters = sectionEls.mapIndexedNotNull { idx, section ->
      val heading = section.children().firstOrNull { it.tagName().equals("title", true) }?.text()?.trim()
        ?.takeIf { it.isNotBlank() } ?: "Section ${idx + 1}"
      val (text, placements) = extractFb2SectionWithImages(section) { refId, alt ->
        val asset = decodedBinaries[refId.lowercase(Locale.ROOT)] ?: return@extractFb2SectionWithImages null
        referencedAssets.putIfAbsent(asset.id, asset)
        ChapterImagePlacement(imageId = asset.id, charOffset = 0, altText = alt, width = asset.width, height = asset.height)
      }
      if (text.isBlank() && placements.isEmpty()) null
      else EpubChapter(
        index = idx + 1,
        id = "fb2_ch_${idx + 1}",
        href = "fb2_${idx + 1}.xml",
        title = heading.take(80),
        text = text,
        wordCount = ReadAlongText.tokens(text).size,
        images = placements,
      )
    }
    require(chapters.isNotEmpty()) { "FB2 file has no readable chapters." }
    return EpubBook(title, author, chapters, imageAssets = referencedAssets)
  }

  private fun extractFb2SectionWithImages(
    section: Element,
    resolveImage: (refId: String, alt: String) -> ChapterImagePlacement?,
  ): Pair<String, List<ChapterImagePlacement>> {
    val out = ArrayList<String>()
    val drafts = ArrayList<ChapterImagePlacement>()
    fun resolveFb2ImageElement(el: Element) {
      val rawHref = el.attr("l:href").ifBlank { el.attr("xlink:href") }.ifBlank { el.attr("href") }.trim()
      val refId = rawHref.removePrefix("#").trim()
      if (refId.isBlank()) return
      val alt = el.attr("alt").ifBlank { el.attr("title") }.trim()
      val placement = resolveImage(refId, alt) ?: return
      val idx = drafts.size
      drafts += placement
      out += BookImageUtils.sentinel(idx).trim()
    }
    fun walk(el: Element, skipTitle: Boolean) {
      for (child in el.children()) {
        when (child.tagName().lowercase(Locale.ROOT)) {
          "title" -> if (!skipTitle) {
            val t = child.text().trim()
            if (t.isNotBlank()) out += t
          }
          "image" -> resolveFb2ImageElement(child)
          "p", "subtitle", "v", "text-author" -> {
            val t = child.text().trim()
            if (t.isNotBlank()) out += t
            child.select("image").forEach { resolveFb2ImageElement(it) }
          }
          "empty-line" -> Unit
          else -> walk(child, skipTitle = false)
        }
      }
    }
    walk(section, skipTitle = true)
    val normalized = out.joinToString("\n\n").replace(HORIZONTAL_WS_REGEX, " ").replace(MULTI_NEWLINE_REGEX, "\n\n").trim()
    return BookImageUtils.extractPlacementsFromSentinels(normalized, drafts)
  }

  private fun extractEntryByExtensionFromZip(bytes: ByteArray, suffix: String): ByteArray? {
    var entryCount = 0
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
      var entry = zip.nextEntry
      while (entry != null) {
        require(++entryCount <= MAX_ZIP_ENTRIES) { "Archive contains too many files." }
        if (!entry.isDirectory && entry.name.endsWith(suffix, ignoreCase = true)) {
          val out = ByteArrayOutputStream()
          val buf = ByteArray(8192)
          while (true) {
            val n = zip.read(buf)
            if (n < 0) break
            require(out.size() + n <= MAX_FB2_EXPANDED) { "Archive entry exceeds the import limit." }
            out.write(buf, 0, n)
          }
          return out.toByteArray()
        }
        zip.closeEntry()
        entry = zip.nextEntry
      }
    }
    return null
  }

  fun parseTextIntoChapters(text: String): List<EpubChapter> {
    val clean = text.trim()
    if (clean.isBlank()) return emptyList()

    val matches = CHAPTER_PATTERN.findAll(clean).filter { match ->
      val line = match.value.trim()
      // Reject unwrapped narrative prose lines that happen to start with "Chapter one of..."
      line.length <= 100 && !(line.length > 65 && line.endsWith('.'))
    }.toList()

    if (matches.size >= 2) {
      val result = ArrayList<EpubChapter>(matches.size + 1)
      var chapterNum = 1
      val leading = clean.substring(0, matches[0].range.first).trim()
      if (leading.isNotBlank()) {
        val leadingWords = leading.split(WHITESPACE_REGEX).count { it.isNotBlank() }
        result.add(
          EpubChapter(
            index = chapterNum,
            id = "txt_ch_$chapterNum",
            href = "ch_$chapterNum.txt",
            title = "Front Matter",
            text = leading,
            wordCount = leadingWords,
          )
        )
        chapterNum++
      }
      for (i in matches.indices) {
        val start = matches[i].range.first
        val end = if (i + 1 < matches.size) matches[i + 1].range.first else clean.length
        val chunk = clean.substring(start, end).trim()
        val lines = chunk.lines()
        val titleLine = lines.firstOrNull()?.trim() ?: "Chapter $chapterNum"
        val content = if (lines.size > 1) lines.drop(1).joinToString("\n").trim() else chunk
        val words = chunk.split(WHITESPACE_REGEX).count { it.isNotBlank() }

        result.add(
          EpubChapter(
            index = chapterNum,
            id = "txt_ch_$chapterNum",
            href = "ch_$chapterNum.txt",
            title = titleLine.take(80),
            text = content,
            wordCount = words,
          )
        )
        chapterNum++
      }
      return result
    }

    // Single chapter fallback
    val words = clean.split(WHITESPACE_REGEX).count { it.isNotBlank() }
    return listOf(
      EpubChapter(
        index = 1,
        id = "txt_ch_1",
        href = "full_text.txt",
        title = "Full Text",
        text = clean,
        wordCount = words,
      )
    )
  }

  fun stripHtml(html: String): String = stripHtmlWithImages(html) { _, _ -> null }.first

  fun stripHtmlWithImages(
    html: String,
    resolveImage: (src: String, alt: String) -> ChapterImagePlacement?,
  ): Pair<String, List<ChapterImagePlacement>> {
    val doc = Jsoup.parse(html)
    doc.select("script, style, nav").remove()
    val drafts = ArrayList<ChapterImagePlacement>()
    for (el in doc.select("img, image")) {
      val rawSrc = when (el.tagName().lowercase(Locale.ROOT)) {
        "img" -> el.attr("src").trim()
        else -> el.attr("xlink:href").ifBlank { el.attr("href") }.trim()
      }
      if (rawSrc.isBlank() || rawSrc.startsWith("data:", ignoreCase = true)) continue
      val alt = el.attr("alt").ifBlank { el.attr("title") }.trim()
      val placement = resolveImage(rawSrc, alt) ?: continue
      val idx = drafts.size
      drafts += placement
      el.before(TextNode(BookImageUtils.sentinel(idx)))
    }
    doc.select("br").forEach { it.before(TextNode("\n")) }
    doc.select("p, div, h1, h2, h3, li").forEach { it.appendChild(TextNode("\n\n")) }
    val normalized = doc.body().wholeText().replace('\u00a0', ' ').replace(HORIZONTAL_WS_REGEX, " ")
      .replace(MULTI_NEWLINE_REGEX, "\n\n").trim()
    return BookImageUtils.extractPlacementsFromSentinels(normalized, drafts)
  }
}