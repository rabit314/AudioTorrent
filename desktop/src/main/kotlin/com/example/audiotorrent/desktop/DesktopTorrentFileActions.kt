package com.example.audiotorrent.desktop

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.audiotorrent.data.TorrentFileKind
import com.example.audiotorrent.data.computeFileExtension
import com.example.audiotorrent.data.isBlockedExternalOpenFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

data class DesktopTextFilePreview(
  val lines: List<String>,
  val truncated: Boolean,
  val totalBytes: Long,
  val previewBytes: Int,
  val encodingLabel: String,
)

object DesktopTorrentFileActions {
  const val MAX_TEXT_PREVIEW_BYTES = 512 * 1024
  private const val STREAM_BUFFER_BYTES = 32 * 1024

  private val BLOCKED_DESKTOP_EXEC_EXTENSIONS = setOf(
    "exe", "bat", "cmd", "com", "msi", "msp", "ps1", "vbs", "vbe",
    "js", "jse", "wsf", "wsh", "scr", "pif", "reg", "hta", "lnk", "jar",
  )

  fun isBlockedExternalOpen(name: String): Boolean {
    if (isBlockedExternalOpenFile(name)) return true
    return computeFileExtension(name) in BLOCKED_DESKTOP_EXEC_EXTENSIONS
  }

  fun iconForKind(kind: TorrentFileKind): ImageVector = when (kind) {
    TorrentFileKind.AUDIO -> Icons.Default.AudioFile
    TorrentFileKind.IMAGE -> Icons.Default.Image
    TorrentFileKind.PDF -> Icons.Default.PictureAsPdf
    TorrentFileKind.EBOOK -> Icons.AutoMirrored.Filled.MenuBook
    TorrentFileKind.TEXT -> Icons.Default.Description
    TorrentFileKind.VIDEO -> Icons.Default.Movie
    TorrentFileKind.ARCHIVE -> Icons.Default.FolderZip
    TorrentFileKind.OTHER -> Icons.AutoMirrored.Filled.InsertDriveFile
  }

  fun openWithSystemApp(file: File, displayName: String = file.name): Result<Unit> = runCatching {
    if (isBlockedExternalOpen(displayName)) {
      error("Direct execution of executable/installer files (.${computeFileExtension(displayName)}) from torrents is disabled for safety. Use Save copy or Reveal in Explorer if you trust this file.")
    }
    require(file.isFile) { "File is not available on storage." }
    check(Desktop.isDesktopSupported()) { "Opening external files is not supported on this system." }
    Desktop.getDesktop().open(file)
  }

  fun revealInExplorer(file: File): Result<Unit> = runCatching {
    require(file.exists()) { "File is not available on storage." }
    ProcessBuilder("explorer.exe", "/select,${file.absolutePath}").start()
    Unit
  }

  suspend fun saveCopyToFile(sourceFile: File, targetFile: File): Result<Long> =
    withContext(Dispatchers.IO) {
      runCatching {
        require(sourceFile.isFile) { "Source file is no longer available on disk." }
        targetFile.parentFile?.mkdirs()
        var total = 0L
        sourceFile.inputStream().use { input ->
          targetFile.outputStream().use { out ->
            val buf = ByteArray(STREAM_BUFFER_BYTES)
            while (true) {
              val read = input.read(buf)
              if (read < 0) break
              out.write(buf, 0, read)
              total += read
            }
            out.flush()
          }
        }
        total
      }
    }

  fun readTextPreview(file: File, maxBytes: Int = MAX_TEXT_PREVIEW_BYTES): DesktopTextFilePreview {
    require(file.isFile) { "Text file is not available on disk." }
    val totalBytes = file.length().coerceAtLeast(0L)
    val cap = maxBytes.coerceAtLeast(1)
    val out = ByteArrayOutputStream(minOf(totalBytes, cap.toLong()).toInt().coerceAtLeast(64))
    var truncated = false
    file.inputStream().use { input ->
      val buf = ByteArray(8192)
      var remaining = cap
      while (remaining > 0) {
        val read = input.read(buf, 0, minOf(buf.size, remaining))
        if (read < 0) break
        out.write(buf, 0, read)
        remaining -= read
      }
      if (remaining == 0 && input.read() >= 0) {
        truncated = true
      }
    }
    return decodeTextPreviewBytes(
      bytes = out.toByteArray(),
      fileName = file.name,
      totalBytes = totalBytes,
      truncated = truncated,
    )
  }

  internal fun decodeTextPreviewBytes(
    bytes: ByteArray,
    fileName: String,
    totalBytes: Long = bytes.size.toLong(),
    truncated: Boolean = false,
  ): DesktopTextFilePreview {
    if (bytes.isEmpty()) {
      return DesktopTextFilePreview(
        lines = emptyList(),
        truncated = false,
        totalBytes = totalBytes,
        previewBytes = 0,
        encodingLabel = "UTF-8",
      )
    }

    val (text, encoding) = when {
      bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() &&
        bytes[1] == 0xBB.toByte() &&
        bytes[2] == 0xBF.toByte() -> {
        String(bytes, 3, bytes.size - 3, Charsets.UTF_8) to "UTF-8"
      }
      bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> {
        String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE) to "UTF-16LE"
      }
      bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> {
        String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE) to "UTF-16BE"
      }
      else -> {
        val strictUtf8 = runCatching {
          Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
        }.getOrNull()
        if (strictUtf8 != null) {
          strictUtf8 to "UTF-8"
        } else {
          val ext = computeFileExtension(fileName)
          val fallbackName = if (ext == "nfo" || ext == "diz") "IBM437" else "windows-1252"
          val charset = runCatching { Charset.forName(fallbackName) }.getOrDefault(Charsets.ISO_8859_1)
          val label = when (charset.name().uppercase()) {
            "IBM437", "CP437" -> "CP437"
            else -> charset.displayName()
          }
          String(bytes, charset) to label
        }
      }
    }

    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.split('\n')
    return DesktopTextFilePreview(
      lines = lines,
      truncated = truncated,
      totalBytes = totalBytes,
      previewBytes = bytes.size,
      encodingLabel = encoding,
    )
  }
}
