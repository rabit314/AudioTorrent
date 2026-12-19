package com.example.audiotorrent

import com.example.audiotorrent.data.lyrics.*
import com.example.audiotorrent.ui.player.readerParagraphsWithImages
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EmbeddedBookImagesTest {

  private fun fakePng(width: Int, height: Int): ByteArray {
    val out = ByteArrayOutputStream()
    // 8-byte PNG signature
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    // IHDR chunk length (13) + "IHDR"
    out.write(byteArrayOf(0, 0, 0, 13, 'I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte()))
    // 4-byte BE width + 4-byte BE height
    out.write(byteArrayOf((width ushr 24).toByte(), (width ushr 16).toByte(), (width ushr 8).toByte(), width.toByte()))
    out.write(byteArrayOf((height ushr 24).toByte(), (height ushr 16).toByte(), (height ushr 8).toByte(), height.toByte()))
    // bit depth, color type, compression, filter, interlace + dummy CRC
    out.write(byteArrayOf(8, 2, 0, 0, 0, 0, 0, 0, 0))
    return out.toByteArray()
  }

  private fun fakeGif(width: Int, height: Int): ByteArray = byteArrayOf(
    'G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(),
    (width and 0xFF).toByte(), ((width ushr 8) and 0xFF).toByte(),
    (height and 0xFF).toByte(), ((height ushr 8) and 0xFF).toByte(),
    0, 0,
  )

  private fun buildEpub(entries: Map<String, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
      entries.forEach { (name, bytes) ->
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
      }
    }
    return out.toByteArray()
  }

  @Test
  fun probeDimensionsDetectsPngAndGifAndFiltersTinyIcons() {
    val bigPng = fakePng(640, 480)
    assertEquals("image/png", BookImageUtils.detectRasterMimeType(bigPng))
    assertEquals(640 to 480, BookImageUtils.probeDimensions(bigPng))
    assertTrue(BookImageUtils.isSubstantialImage(640, 480))

    val tinyGif = fakeGif(16, 16)
    assertEquals("image/gif", BookImageUtils.detectRasterMimeType(tinyGif))
    assertEquals(16 to 16, BookImageUtils.probeDimensions(tinyGif))
    assertFalse(BookImageUtils.isSubstantialImage(16, 16))
  }

  @Test
  fun epubExtractsInlineAndSvgImagesAndInterleavesWithoutAlteringSentences() {
    val mapPng = fakePng(800, 600)
    val crestPng = fakePng(320, 320)
    val tinyIcon = fakeGif(12, 12)

    val epubBytes = buildEpub(
      mapOf(
        "META-INF/container.xml" to """
          <?xml version="1.0"?>
          <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
            <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
          </container>
        """.trimIndent().toByteArray(),
        "OEBPS/content.opf" to """
          <?xml version="1.0"?>
          <package xmlns="http://www.idpf.org/2007/opf">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
              <dc:title>Illustrated Chronicle</dc:title>
              <dc:creator>Test Author</dc:creator>
            </metadata>
            <manifest>
              <item id="mapPage" href="Text/map.xhtml" media-type="application/xhtml+xml"/>
              <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
              <item id="imgMap" href="Images/map.png" media-type="image/png"/>
              <item id="imgCrest" href="Images/crest.png" media-type="image/png"/>
              <item id="imgTiny" href="Images/tiny.gif" media-type="image/gif"/>
            </manifest>
            <spine>
              <itemref idref="mapPage"/>
              <itemref idref="ch1"/>
            </spine>
          </package>
        """.trimIndent().toByteArray(),
        "OEBPS/Text/map.xhtml" to """
          <html><body>
            <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink">
              <image xlink:href="../Images/map.png" title="Map of the Hive"/>
            </svg>
          </body></html>
        """.trimIndent().toByteArray(),
        "OEBPS/Text/ch1.xhtml" to """
          <html><body>
            <h1>Chapter One</h1>
            <p>The fleet arrived at dawn.</p>
            <p><img src="../Images/tiny.gif" alt="spacer"/><img src="../Images/crest.png" alt="Chapter crest"/></p>
            <p><img src="https://example.com/external.png" alt="external"/></p>
            <p>The bells rang across the walls.</p>
          </body></html>
        """.trimIndent().toByteArray(),
        "OEBPS/Images/map.png" to mapPng,
        "OEBPS/Images/crest.png" to crestPng,
        "OEBPS/Images/tiny.gif" to tinyIcon,
      )
    )

    val book = EpubStructureParser.parse(ByteArrayInputStream(epubBytes))
    assertEquals(2, book.chapters.size)

    // Chapter 1 is an image-only map page
    val mapChapter = book.chapters[0]
    assertEquals("", mapChapter.text)
    assertEquals(1, mapChapter.images.size)
    assertEquals("oebps/images/map.png", mapChapter.images[0].imageId)
    assertEquals("Map of the Hive", mapChapter.images[0].altText)
    assertEquals(800, mapChapter.images[0].width)

    // Chapter 2 has text before and after the crest; tiny icon and external URL are excluded
    val ch1 = book.chapters[1]
    assertEquals(1, ch1.images.size)
    assertEquals("oebps/images/crest.png", ch1.images[0].imageId)
    assertEquals("Chapter crest", ch1.images[0].altText)
    assertTrue(ch1.text.contains("The fleet arrived at dawn."))
    assertTrue(ch1.text.contains("The bells rang across the walls."))
    assertFalse(ch1.text.contains("\uFFF0"))
    assertEquals(2, book.imageAssets.size)

    // Simulate persisted file paths and verify readerParagraphsWithImages interleaving
    val persistedChapters = book.chapters.map { ch ->
      ch.copy(images = ch.images.map { it.copy(filePath = "/tmp/${it.imageId}.png") })
    }
    val sentences = ReadAlongText.sentences(book.copy(chapters = persistedChapters), "book-id")
    // Spoken sentences only come from ch1 (map chapter has 0 sentences)
    assertTrue(sentences.all { it.chapterIndex == 2 })

    val blocks = readerParagraphsWithImages(sentences, persistedChapters, TextSyncSource.NARRATION)
    // First block is the map image from chapter 1
    assertTrue(blocks.first().isImage)
    assertEquals("oebps/images/map.png", blocks.first().image?.id)
    // Crest image sits between "The fleet arrived at dawn." and "The bells rang across the walls."
    val fleetIdx = blocks.indexOfFirst { it.text.contains("The fleet arrived at dawn.") }
    val crestIdx = blocks.indexOfFirst { it.image?.id == "oebps/images/crest.png" }
    val bellsIdx = blocks.indexOfFirst { it.text.contains("The bells rang across the walls.") }
    assertTrue("Expected fleet($fleetIdx) < crest($crestIdx) < bells($bellsIdx)", fleetIdx in 0 until crestIdx && crestIdx < bellsIdx)
  }

  @Test
  fun fb2ExtractsBase64BinaryImagesInReadingOrder() {
    val illusPng = fakePng(400, 300)
    val b64 = Base64.getEncoder().encodeToString(illusPng)
    val fb2 = """
      <?xml version="1.0" encoding="UTF-8"?>
      <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
        <description><title-info><book-title>FB2 With Art</book-title></title-info></description>
        <body>
          <section>
            <title><p>Part One</p></title>
            <p>Opening paragraph before the diagram.</p>
            <image l:href="#diag1.png" alt="Battle diagram"/>
            <p>Closing paragraph after the diagram.</p>
          </section>
        </body>
        <binary id="diag1.png" content-type="image/png">$b64</binary>
      </FictionBook>
    """.trimIndent()

    val book = EpubExtractor.parseFb2(fb2, "sample.fb2")
    assertEquals(1, book.chapters.size)
    assertEquals(1, book.imageAssets.size)
    val ch = book.chapters[0]
    assertEquals(1, ch.images.size)
    assertEquals("diag1.png", ch.images[0].imageId)
    assertEquals("Battle diagram", ch.images[0].altText)
    assertTrue(ch.images[0].charOffset > 0 && ch.images[0].charOffset < ch.text.length)
  }

  @Test
  fun pdfPreservesInlineAndFullPageIllustrationsBetweenTextPages() {
    val page1Text = "Chapter 1\n" + List(25) { "word$it" }.joinToString(" ") + "."
    val page3Text = "After the full-page map, the march continued across the plains."
    val mapImg = ExtractedPdfImage(pageNumber = 2, mimeType = "image/png", bytes = fakePng(500, 400), width = 500, height = 400)

    val book = PdfTextCleanup.toBook(
      PdfExtraction(
        title = "PDF Atlas",
        author = "Cartographer",
        pages = listOf(page1Text, "", page3Text),
        pageImages = mapOf(2 to listOf(mapImg)),
      ),
      "atlas.pdf",
    )

    assertEquals(1, book.imageAssets.size)
    val allImages = book.chapters.flatMap { it.images }
    assertEquals(1, allImages.size)
    assertEquals("pdf_p2_i0", allImages[0].imageId)
    val ch = book.chapters.first()
    val beforeIdx = ch.text.indexOf("word24.")
    val afterIdx = ch.text.indexOf("After the full-page map")
    assertTrue(allImages[0].charOffset in beforeIdx..afterIdx)
  }
}
