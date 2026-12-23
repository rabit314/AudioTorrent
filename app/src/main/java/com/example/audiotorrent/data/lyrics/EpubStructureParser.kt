package com.example.audiotorrent.data.lyrics

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.ZipInputStream

data class EpubBook(
  val title: String,
  val author: String,
  val chapters: List<EpubChapter>,
  val isbn: String? = null,
  val imageAssets: Map<String, BookImageAsset> = emptyMap(),
) {
  val totalWordCount: Int get() = chapters.sumOf { it.wordCount }
}

data class EpubChapter(
  val index: Int,
  val id: String,
  val href: String,
  val title: String,
  val text: String,
  val wordCount: Int,
  val images: List<ChapterImagePlacement> = emptyList(),
)

/** Bounded EPUB container, OPF spine, EPUB 2 NCX and EPUB 3 navigation reader. */
object EpubStructureParser {
  private const val MAX_EXPANDED = 64 * 1024 * 1024
  private const val MAX_DOCUMENT = 8 * 1024 * 1024

  fun parse(inputStream: InputStream): EpubBook {
    val entries = LinkedHashMap<String, String>()
    val rawImages = LinkedHashMap<String, ByteArray>()
    var expandedText = 0L
    var expandedImages = 0L
    var expandedOther = 0L
    var entryCount = 0
    val maxTotalArchiveBytes = MAX_EXPANDED.toLong() + BookImageUtils.MAX_TOTAL_IMAGE_BYTES.toLong() * 2L
    ZipInputStream(inputStream).use { zip ->
      var entry = zip.nextEntry
      while (entry != null) {
        require(++entryCount <= 10_000) { "EPUB contains too many files." }
        val name = entry.name.replace('\\', '/').removePrefix("./").trimStart('/')
        if (!entry.isDirectory && name.isNotEmpty()) {
          val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
          val readableText = ext in setOf("xml", "opf", "xhtml", "html", "htm", "ncx")
          val readableImage = !readableText &&
            BookImageUtils.isRasterExtension(name) &&
            rawImages.size < BookImageUtils.MAX_IMAGES_PER_BOOK &&
            expandedImages < BookImageUtils.MAX_TOTAL_IMAGE_BYTES
          val buffer = if (readableText || readableImage) java.io.ByteArrayOutputStream() else null
          var skipImage = false
          val chunk = ByteArray(8192)
          while (true) {
            val count = zip.read(chunk)
            if (count < 0) break
            if (readableText) {
              require(buffer!!.size() + count <= MAX_DOCUMENT) { "An EPUB chapter is too large." }
              expandedText += count
              require(expandedText <= MAX_EXPANDED) { "EPUB text exceeds the import limit." }
              buffer.write(chunk, 0, count)
            } else if (readableImage && !skipImage) {
              if (buffer!!.size() + count > BookImageUtils.MAX_SINGLE_IMAGE_BYTES ||
                expandedImages + buffer.size() + count > BookImageUtils.MAX_TOTAL_IMAGE_BYTES
              ) {
                skipImage = true
                expandedOther += buffer.size() + count
                require(expandedText + expandedImages + expandedOther <= maxTotalArchiveBytes) { "EPUB exceeds the import limit." }
              } else {
                buffer.write(chunk, 0, count)
              }
            } else {
              expandedOther += count
              require(expandedText + expandedImages + expandedOther <= maxTotalArchiveBytes) { "EPUB exceeds the import limit." }
            }
          }
          if (readableText && buffer != null) {
            entries[name] = buffer.toString("UTF-8")
          } else if (readableImage && !skipImage && buffer != null && buffer.size() > 0) {
            val bytes = buffer.toByteArray()
            val mime = BookImageUtils.detectRasterMimeType(bytes, name)
            if (mime != null) {
              val (w, h) = BookImageUtils.probeDimensions(bytes)
              if (BookImageUtils.isSubstantialImage(w, h)) {
                rawImages[name] = bytes
                expandedImages += bytes.size
              }
            }
          }
        }
        zip.closeEntry()
        entry = zip.nextEntry
      }
    }
    require(entries.isNotEmpty()) { "This file is not a readable EPUB." }
    fun entry(path: String) = entries[path] ?: entries.entries.firstOrNull { it.key.equals(path, true) }?.value
    fun imageEntry(path: String): Pair<String, ByteArray>? {
      rawImages[path]?.let { return path to it }
      val decoded = runCatching { URLDecoder.decode(path, "UTF-8") }.getOrNull()
      if (decoded != null) rawImages[decoded]?.let { return decoded to it }
      return rawImages.entries.firstOrNull {
        it.key.equals(path, true) || (decoded != null && it.key.equals(decoded, true))
      }?.let { it.key to it.value }
    }
    val referencedAssets = LinkedHashMap<String, BookImageAsset>()
    val container = entry("META-INF/container.xml")?.let { Jsoup.parse(it, "", Parser.xmlParser()) }
    val requestedOpf = container?.getAllElements()?.firstOrNull { it.localTag() == "rootfile" }?.attr("full-path")
    val opfPath = requestedOpf?.takeIf { entry(it) != null }
      ?: entries.keys.firstOrNull { it.endsWith(".opf", true) }
      ?: error("EPUB package metadata is missing.")
    val opf = Jsoup.parse(entry(opfPath)!!, "", Parser.xmlParser())
    fun metadata(tag: String) = opf.getAllElements().firstOrNull { it.localTag() == tag }?.text()
    val title = metadata("title") ?: "Imported Ebook"
    val author = metadata("creator") ?: "Unknown Author"
    val isbn = opf.getAllElements().filter { it.localTag() == "identifier" }
      .firstNotNullOfOrNull { IsbnValidator.extractFirstValidIsbn(it.text()) }
    val manifest = opf.getAllElements().filter { it.localTag() == "item" }.associateBy { it.attr("id") }
    val titles = LinkedHashMap<String, String>()
    manifest.values.filter { it.attr("media-type") == "application/x-dtbncx+xml" || "nav" in it.attr("properties").split(' ') }
      .forEach { item ->
        val tocPath = runCatching { resolveHref(opfPath, item.attr("href")) }.getOrNull() ?: return@forEach
        val toc = entry(tocPath)?.let { Jsoup.parse(it, "", Parser.xmlParser()) } ?: return@forEach
        toc.getAllElements().filter { it.localTag() == "navPoint" }.forEach { point ->
          val content = point.getAllElements().firstOrNull { it.localTag() == "content" }
          val label = point.getAllElements().firstOrNull { it.localTag() == "navLabel" }?.text()
          if (content != null && !label.isNullOrBlank()) {
            runCatching { resolveHref(tocPath, content.attr("src")) }.getOrNull()?.let { resolved ->
              titles.putIfAbsent(resolved, label)
            }
          }
        }
        toc.getAllElements().filter { it.localTag() == "a" && it.hasAttr("href") }.forEach { link ->
          if (link.text().isNotBlank()) {
            runCatching { resolveHref(tocPath, link.attr("href")) }.getOrNull()?.let { resolved ->
              titles.putIfAbsent(resolved, link.text())
            }
          }
        }
      }
    data class RawChapter(val id: String, val path: String, val title: String, val text: String, val words: Int, val images: List<ChapterImagePlacement>)
    val chapters = opf.getAllElements().filter { it.localTag() == "itemref" && it.attr("linear") != "no" }
      .mapNotNull { ref -> manifest[ref.attr("idref")] }.mapNotNull { item ->
        val path = resolveHref(opfPath, item.attr("href"))
        val html = entry(path) ?: return@mapNotNull null
        val (text, placements) = EpubExtractor.stripHtmlWithImages(html) { rawSrc, alt ->
          val resolvedPath = runCatching { resolveHref(path, rawSrc.substringBefore('#')) }.getOrNull() ?: return@stripHtmlWithImages null
          val (canonicalPath, bytes) = imageEntry(resolvedPath) ?: return@stripHtmlWithImages null
          val mime = BookImageUtils.detectRasterMimeType(bytes, canonicalPath) ?: return@stripHtmlWithImages null
          val (w, h) = BookImageUtils.probeDimensions(bytes)
          val assetId = canonicalPath.lowercase(Locale.ROOT)
          referencedAssets.putIfAbsent(assetId, BookImageAsset(assetId, mime, bytes, w, h))
          ChapterImagePlacement(imageId = assetId, charOffset = 0, altText = alt, width = w, height = h)
        }
        if (text.isBlank() && placements.isEmpty()) return@mapNotNull null
        val heading = Jsoup.parse(html).selectFirst("h1, h2, h3")?.text()
        RawChapter(
          id = item.attr("id"),
          path = path,
          title = titles[path] ?: heading ?: if (text.isBlank()) "Illustration" else "Chapter",
          text = text,
          words = ReadAlongText.tokens(text).size,
          images = placements,
        )
      }.mapIndexed { index, raw ->
        EpubChapter(index + 1, raw.id, raw.path, raw.title, raw.text, raw.words, raw.images)
      }
    require(chapters.isNotEmpty()) { "EPUB has no readable chapters in its reading order." }
    return EpubBook(title, author, chapters, isbn, referencedAssets)
  }

  fun resolveHref(baseFile: String, href: String): String {
    val cleanHref = href.substringBefore('#').trim()
    val uri = URI("/" + encodePathChars(baseFile)).resolve(encodePathChars(cleanHref)).normalize()
    require(uri.scheme == null && uri.host == null) { "EPUB contains an external chapter reference." }
    val path = uri.path.removePrefix("/")
    require(!path.startsWith("../")) { "Invalid EPUB chapter path." }
    return path
  }

  private fun encodePathChars(raw: String): String =
    raw.replace(" ", "%20")
      .replace("[", "%5B")
      .replace("]", "%5D")
      .replace("{", "%7B")
      .replace("}", "%7D")

  private fun Element.localTag() = tagName().substringAfter(':')
}
