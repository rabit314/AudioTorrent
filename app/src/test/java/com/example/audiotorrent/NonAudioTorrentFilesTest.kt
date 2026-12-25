package com.example.audiotorrent

import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.PreviewFile
import com.example.audiotorrent.data.TorrentFileKind
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.computeFileExtension
import com.example.audiotorrent.data.filterTorrentFiles
import com.example.audiotorrent.data.isBlockedExternalOpenFile
import com.example.audiotorrent.data.isEbookArchivePreviewFile
import com.example.audiotorrent.data.isInAppViewableFile
import com.example.audiotorrent.data.isMonospaceTextFile
import com.example.audiotorrent.data.isReadAlongCompanionFile
import com.example.audiotorrent.data.mimeTypeForFileName
import com.example.audiotorrent.data.resolveReadAlongAttachScope
import com.example.audiotorrent.data.torrentFileKind
import com.example.audiotorrent.ui.torrent.TorrentFileActions
import java.io.File
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NonAudioTorrentFilesTest {

  @Test
  fun classifiesCommonTorrentFileExtensionsAndCompoundArchives() {
    assertEquals("mp3", computeFileExtension("Book/01.mp3"))
    assertEquals("fb2.zip", computeFileExtension("Book/novel.FB2.ZIP"))
    assertEquals("epub.zip", computeFileExtension("novel.epub.zip"))
    assertEquals("txt.zip", computeFileExtension("notes.txt.zip"))
    assertEquals("", computeFileExtension("README"))
    assertEquals("", computeFileExtension(".DS_Store"))

    assertEquals(TorrentFileKind.AUDIO, torrentFileKind("01.m4b"))
    assertEquals(TorrentFileKind.IMAGE, torrentFileKind("cover.jpg"))
    assertEquals(TorrentFileKind.IMAGE, torrentFileKind("map.WEBP"))
    assertEquals(TorrentFileKind.PDF, torrentFileKind("companion_booklet.pdf"))
    assertEquals(TorrentFileKind.EBOOK, torrentFileKind("novel.epub"))
    assertEquals(TorrentFileKind.EBOOK, torrentFileKind("novel.fb2.zip"))
    assertEquals(TorrentFileKind.EBOOK, torrentFileKind("legacy.mobi"))
    assertEquals(TorrentFileKind.TEXT, torrentFileKind("release.nfo"))
    assertEquals(TorrentFileKind.TEXT, torrentFileKind("tracklist.cue"))
    assertEquals(TorrentFileKind.TEXT, torrentFileKind("subs.srt"))
    assertEquals(TorrentFileKind.TEXT, torrentFileKind("notes.txt.zip"))
    assertEquals(TorrentFileKind.VIDEO, torrentFileKind("bonus_interview.mp4"))
    assertEquals(TorrentFileKind.ARCHIVE, torrentFileKind("extras.7z"))
    assertEquals(TorrentFileKind.OTHER, torrentFileKind("installer.apk"))
    assertEquals(TorrentFileKind.OTHER, torrentFileKind("LICENSE"))
  }

  @Test
  fun identifiesInAppViewableReadAlongCompanionAndBlockedExternalFiles() {
    assertTrue(isInAppViewableFile("cover.png"))
    assertTrue(isInAppViewableFile("maps.pdf"))
    assertTrue(isInAppViewableFile("book.epub"))
    assertTrue(isInAppViewableFile("book.fb2.zip"))
    assertTrue(isInAppViewableFile("release.nfo"))
    assertTrue(isInAppViewableFile("notes.txt.zip"))
    assertFalse(isInAppViewableFile("book.mobi"))
    assertFalse(isInAppViewableFile("extras.zip"))
    assertFalse(isInAppViewableFile("video.mkv"))

    assertTrue(isReadAlongCompanionFile("book.epub"))
    assertTrue(isReadAlongCompanionFile("book.pdf"))
    assertTrue(isReadAlongCompanionFile("book.fb2.zip"))
    assertTrue(isReadAlongCompanionFile("book.txt"))
    assertTrue(isReadAlongCompanionFile("book.lrc"))
    assertTrue(isReadAlongCompanionFile("book.srt"))
    assertFalse(isReadAlongCompanionFile("cover.jpg"))
    assertFalse(isReadAlongCompanionFile("release.nfo"))
    assertFalse(isReadAlongCompanionFile("book.mobi"))

    assertTrue(isEbookArchivePreviewFile("book.epub"))
    assertTrue(isEbookArchivePreviewFile("book.fb2.zip"))
    assertTrue(isEbookArchivePreviewFile("notes.txt.zip"))
    assertFalse(isEbookArchivePreviewFile("notes.txt"))

    assertTrue(isMonospaceTextFile("info.nfo"))
    assertTrue(isMonospaceTextFile("album.cue"))
    assertFalse(isMonospaceTextFile("readme.txt"))

    assertTrue(isBlockedExternalOpenFile("suspicious.apk"))
    assertTrue(isBlockedExternalOpenFile("bundle.xapk"))
    assertFalse(isBlockedExternalOpenFile("companion.pdf"))
  }

  @Test
  fun mapsMimeTypesDeterministicallyAcrossFileTypes() {
    assertEquals("application/pdf", mimeTypeForFileName("map.PDF"))
    assertEquals("application/epub+zip", mimeTypeForFileName("book.epub"))
    assertEquals("image/jpeg", mimeTypeForFileName("cover.jpg"))
    assertEquals("image/png", mimeTypeForFileName("diagram.png"))
    assertEquals("text/plain", mimeTypeForFileName("info.nfo"))
    assertEquals("application/x-subrip", mimeTypeForFileName("captions.srt"))
    assertEquals("video/mp4", mimeTypeForFileName("clip.mp4"))
    assertEquals("application/zip", mimeTypeForFileName("archive.zip"))
    assertEquals("application/octet-stream", mimeTypeForFileName("unknown.xyz"))
  }

  @Test
  fun torrentUiTracksNonAudioFilesAndFullyDownloadedForMixedAndNonAudioOnlyTorrents() {
    val audioDone = AudioFile(0, "Book/01.mp3", "01.mp3", 1000L, 1000L, isAudio = true)
    val coverUndownloaded = AudioFile(1, "Book/cover.jpg", "cover.jpg", 500L, 0L, isAudio = false)
    val pdfDone = AudioFile(2, "Book/maps.pdf", "maps.pdf", 2000L, 2000L, isAudio = false)

    val mixed = TorrentUi(
      infoHash = "1111111111111111111111111111111111111111",
      name = "Mixed Audiobook",
      state = "Finished",
      progress = 0.85f,
      downloadRate = 0L,
      uploadRate = 0L,
      peers = 0,
      seeds = 1,
      totalBytes = 3500L,
      doneBytes = 3000L,
      hasMetadata = true,
      files = listOf(audioDone, coverUndownloaded, pdfDone),
    )
    assertEquals(1, mixed.audioFiles.size)
    assertEquals(2, mixed.nonAudioFiles.size)
    assertTrue(mixed.isReady)
    assertTrue("Audio torrent with all audio downloaded remains isFullyDownloaded", mixed.isFullyDownloaded)
    assertTrue(pdfDone.canViewInApp)
    assertTrue(pdfDone.canAttachToReadAlong)
    assertTrue(coverUndownloaded.canViewInApp)
    assertFalse(coverUndownloaded.canAttachToReadAlong)

    val nonAudioPartial = mixed.copy(files = listOf(coverUndownloaded, pdfDone))
    assertTrue(nonAudioPartial.audioFiles.isEmpty())
    assertEquals(2, nonAudioPartial.nonAudioFiles.size)
    assertTrue(nonAudioPartial.isReady)
    assertFalse(nonAudioPartial.isFullyDownloaded)

    val nonAudioComplete = mixed.copy(files = listOf(coverUndownloaded.copy(downloadedBytes = 500L), pdfDone))
    assertTrue(nonAudioComplete.isFullyDownloaded)
  }

  @Test
  fun torrentPreviewSummarizesNonAudioOnlyTorrentsWithoutNoAudioDeadEnd() {
    val nonAudioOnly = TorrentPreview(
      title = "Reference Pack",
      sourceLabel = "Torrent file",
      totalBytes = 15_000L,
      files = listOf(
        PreviewFile(0, "Pack/map1.pdf", "map1.pdf", 5_000L, isAudio = false),
        PreviewFile(1, "Pack/map2.pdf", "map2.pdf", 5_000L, isAudio = false),
        PreviewFile(2, "Pack/novel.epub", "novel.epub", 5_000L, isAudio = false),
      ),
    )
    assertTrue(nonAudioOnly.audioFiles.isEmpty())
    assertEquals(3, nonAudioOnly.nonAudioCount)
    assertEquals("2 PDF · 1 EPUB", nonAudioOnly.formatSummary)

    val emptyPreview = TorrentPreview(
      title = "Empty",
      sourceLabel = "Torrent file",
      totalBytes = 0L,
      files = emptyList(),
    )
    assertEquals("No files", emptyPreview.formatSummary)
  }

  @Test
  fun filterTorrentFilesMatchesNonAudioNamesExtensionsFoldersAndIndices() {
    val files = listOf(
      AudioFile(0, "Collection/Book 1/01.mp3", "01.mp3", 100L, 0L, isAudio = true),
      AudioFile(1, "Collection/Book 1/maps.pdf", "maps.pdf", 200L, 200L, isAudio = false),
      AudioFile(2, "Collection/Extras/cover.jpg", "cover.jpg", 300L, 300L, isAudio = false),
    )
    assertEquals(listOf(1), filterTorrentFiles(files, "pdf").map { it.index })
    assertEquals(listOf(2), filterTorrentFiles(files, "extras cover").map { it.index })
    assertEquals(listOf(1), filterTorrentFiles(files, "#2").map { it.index })
  }

  @Test
  fun resolveReadAlongAttachScopeDistinguishesSingleBookAndMultiFolderOmnibus() {
    val book1Ch1 = AudioFile(0, "Omnibus/[01] Soul Hunter/Disc 1/01.mp3", "01.mp3", 100L, 0L, true)
    val book1Ch2 = AudioFile(1, "Omnibus/[01] Soul Hunter/Disc 2/02.mp3", "02.mp3", 100L, 0L, true)
    val book2Ch1 = AudioFile(2, "Omnibus/[02] Blood Reaver/01.mp3", "01.mp3", 100L, 0L, true)
    val book1Epub = AudioFile(3, "Omnibus/[01] Soul Hunter/Soul Hunter.epub", "Soul Hunter.epub", 100L, 100L, false)
    val rootEpub = AudioFile(4, "Omnibus/Complete.epub", "Complete.epub", 100L, 100L, false)

    val folderScoped = resolveReadAlongAttachScope(listOf(book1Ch1, book1Ch2, book2Ch1), book1Epub)
    assertTrue(folderScoped.hasDistinctFolderSubset)
    assertEquals(setOf(0, 1), folderScoped.matchingFolderIndices)
    assertEquals(setOf(0, 1, 2), folderScoped.allAudioIndices)

    val rootScoped = resolveReadAlongAttachScope(listOf(book1Ch1, book1Ch2, book2Ch1), rootEpub)
    assertFalse(rootScoped.hasDistinctFolderSubset)
    assertEquals(setOf(0, 1, 2), rootScoped.allAudioIndices)
  }

  @Test
  fun readTextPreviewDecodesUtf8Utf16Cp437AndEnforcesTruncationCap() {
    val utf8 = TorrentFileActions.decodeTextPreviewBytes("Line 1\r\nLine 2\nLine 3".toByteArray(Charsets.UTF_8), "readme.txt")
    assertEquals(listOf("Line 1", "Line 2", "Line 3"), utf8.lines)
    assertEquals("UTF-8", utf8.encodingLabel)
    assertFalse(utf8.truncated)

    val utf16Bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Hello".toByteArray(Charsets.UTF_16LE)
    val utf16 = TorrentFileActions.decodeTextPreviewBytes(utf16Bytes, "notes.txt")
    assertEquals(listOf("Hello"), utf16.lines)
    assertEquals("UTF-16LE", utf16.encodingLabel)

    val cp437Bytes = byteArrayOf(0xC9.toByte(), 0xCD.toByte(), 0xBB.toByte()) // ╔═╗ box drawing in CP437
    val nfo = TorrentFileActions.decodeTextPreviewBytes(cp437Bytes, "release.nfo")
    assertEquals(1, nfo.lines.size)
    if (runCatching { Charset.forName("IBM437") }.isSuccess) {
      assertEquals("CP437", nfo.encodingLabel)
      assertEquals("╔═╗", nfo.lines.single())
    }

    val tmp = File.createTempFile("preview_cap_", ".txt")
    try {
      tmp.writeBytes("A".repeat(200).toByteArray(Charsets.UTF_8))
      val capped = TorrentFileActions.readTextPreview(tmp, maxBytes = 64)
      assertTrue(capped.truncated)
      assertEquals(200L, capped.totalBytes)
      assertEquals(64, capped.previewBytes)
      assertEquals(64, capped.lines.single().length)
    } finally {
      tmp.delete()
    }
  }
}
