package com.example.audiotorrent.ui.torrent

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.core.content.FileProvider
import com.example.audiotorrent.data.TorrentFileKind
import com.example.audiotorrent.data.computeFileExtension
import com.example.audiotorrent.data.isBlockedExternalOpenFile
import com.example.audiotorrent.data.mimeTypeForFileName
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class TextFilePreview(
  val lines: List<String>,
  val truncated: Boolean,
  val totalBytes: Long,
  val previewBytes: Int,
  val encodingLabel: String,
)

object TorrentFileActions {
  const val MAX_TEXT_PREVIEW_BYTES = 512 * 1024
  private const val STREAM_BUFFER_BYTES = 32 * 1024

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

  fun contentUri(context: Context, file: File): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

  fun openWithExternalApp(context: Context, file: File, displayName: String = file.name): Result<Unit> = runCatching {
    if (isBlockedExternalOpenFile(displayName)) {
      error("Opening Android installer packages (.apk) directly from torrents is disabled for safety. Use Save copy if you trust this file.")
    }
    require(file.isFile) { "File is not available on storage." }
    val uri = contentUri(context, file)
    val mime = mimeTypeForFileName(displayName)
    val intent = Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, mime)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      clipData = ClipData.newRawUri(displayName, uri)
    }
    try {
      context.startActivity(Intent.createChooser(intent, "Open $displayName"))
    } catch (_: ActivityNotFoundException) {
      val fallback = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "*/*")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newRawUri(displayName, uri)
      }
      try {
        context.startActivity(Intent.createChooser(fallback, "Open $displayName"))
      } catch (_: ActivityNotFoundException) {
        error("No installed app can open $displayName. You can still save a copy to your device.")
      }
    }
  }

  fun shareFile(context: Context, file: File, displayName: String = file.name): Result<Unit> = runCatching {
    require(file.isFile) { "File is not available on storage." }
    val uri = contentUri(context, file)
    val mime = mimeTypeForFileName(displayName)
    val intent = Intent(Intent.ACTION_SEND).apply {
      type = mime
      putExtra(Intent.EXTRA_STREAM, uri)
      putExtra(Intent.EXTRA_SUBJECT, displayName)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      clipData = ClipData.newRawUri(displayName, uri)
    }
    try {
      context.startActivity(Intent.createChooser(intent, "Share $displayName"))
    } catch (_: ActivityNotFoundException) {
      error("No app available to share $displayName.")
    }
  }

  suspend fun exportFileToUri(context: Context, sourceFile: File, destUri: Uri): Result<Long> =
    withContext(Dispatchers.IO) {
      runCatching {
        require(sourceFile.isFile) { "Source file is no longer available on disk." }
        var total = 0L
        sourceFile.inputStream().use { input ->
          val output = context.contentResolver.openOutputStream(destUri)
            ?: error("Could not open the chosen destination for writing.")
          output.use { out ->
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

  fun readTextPreview(file: File, maxBytes: Int = MAX_TEXT_PREVIEW_BYTES): TextFilePreview {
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
  ): TextFilePreview {
    if (bytes.isEmpty()) {
      return TextFilePreview(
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
    return TextFilePreview(
      lines = lines,
      truncated = truncated,
      totalBytes = totalBytes,
      previewBytes = bytes.size,
      encodingLabel = encoding,
    )
  }
}
