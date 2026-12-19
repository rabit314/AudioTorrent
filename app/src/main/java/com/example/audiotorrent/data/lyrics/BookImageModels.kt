package com.example.audiotorrent.data.lyrics

import java.io.File
import java.util.Locale

data class BookImageAsset(
  val id: String,
  val mimeType: String,
  val bytes: ByteArray,
  val width: Int = 0,
  val height: Int = 0,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false
    other as BookImageAsset
    return id == other.id && mimeType == other.mimeType && width == other.width && height == other.height && bytes.contentEquals(other.bytes)
  }

  override fun hashCode(): Int {
    var result = id.hashCode()
    result = 31 * result + mimeType.hashCode()
    result = 31 * result + bytes.contentHashCode()
    result = 31 * result + width
    result = 31 * result + height
    return result
  }
}

data class ChapterImagePlacement(
  val imageId: String,
  val charOffset: Int,
  val altText: String = "",
  val filePath: String = "",
  val width: Int = 0,
  val height: Int = 0,
)

object BookImageUtils {
  const val MAX_SINGLE_IMAGE_BYTES = 8 * 1024 * 1024
  const val MAX_TOTAL_IMAGE_BYTES = 48 * 1024 * 1024
  const val MAX_IMAGES_PER_BOOK = 200
  const val MIN_IMAGE_DIMENSION_PX = 32

  private const val SENTINEL_START = '\uFFF0'
  private const val SENTINEL_END = '\uFFF1'
  private val SENTINEL_REGEX = Regex("\\uFFF0IMG:(\\d+)\\uFFF1")
  private val MULTI_NEWLINE_REGEX = Regex("\\n{3,}")

  fun sentinel(index: Int): String = "\n\n${SENTINEL_START}IMG:${index}${SENTINEL_END}\n\n"

  /**
   * Strips temporary image sentinels from normalized chapter text and computes exact character
   * offsets for each image placement without ever mutating spoken text.
   */
  fun extractPlacementsFromSentinels(
    normalizedText: String,
    drafts: List<ChapterImagePlacement>,
  ): Pair<String, List<ChapterImagePlacement>> {
    if (drafts.isEmpty() || !normalizedText.contains(SENTINEL_START)) {
      return normalizedText to emptyList()
    }
    val out = StringBuilder(normalizedText.length)
    val placements = ArrayList<ChapterImagePlacement>(drafts.size)
    var cursor = 0
    for (match in SENTINEL_REGEX.findAll(normalizedText)) {
      if (match.range.first > cursor) {
        out.append(normalizedText, cursor, match.range.first)
      }
      val draftIndex = match.groupValues[1].toIntOrNull()
      if (draftIndex != null && draftIndex in drafts.indices) {
        // Trim trailing newlines at current boundary so offset aligns cleanly to preceding text.
        val rawSoFar = MULTI_NEWLINE_REGEX.replace(out.toString(), "\n\n").trimStart()
        val offset = rawSoFar.trimEnd().length
        placements += drafts[draftIndex].copy(charOffset = offset)
      }
      cursor = match.range.last + 1
    }
    if (cursor < normalizedText.length) {
      out.append(normalizedText, cursor, normalizedText.length)
    }
    val clean = MULTI_NEWLINE_REGEX.replace(out.toString(), "\n\n").trim()
    val clamped = placements.map { it.copy(charOffset = it.charOffset.coerceIn(0, clean.length)) }
    return clean to clamped
  }

  fun detectRasterMimeType(bytes: ByteArray, hintNameOrMime: String = ""): String? {
    if (bytes.size < 12) return null
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF
    val b2 = bytes[2].toInt() and 0xFF
    val b3 = bytes[3].toInt() and 0xFF
    return when {
      b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 -> "image/png"
      b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF -> "image/jpeg"
      b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38 -> "image/gif"
      b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
        bytes[8].toInt() == 0x57 && bytes[9].toInt() == 0x45 &&
        bytes[10].toInt() == 0x42 && bytes[11].toInt() == 0x50 -> "image/webp"
      else -> {
        val hint = hintNameOrMime.lowercase(Locale.ROOT)
        when {
          hint.endsWith(".jpg") || hint.endsWith(".jpeg") || hint == "image/jpeg" -> null
          else -> null
        }
      }
    }
  }

  fun extensionForMime(mimeType: String): String = when (mimeType.lowercase(Locale.ROOT)) {
    "image/png" -> "png"
    "image/gif" -> "gif"
    "image/webp" -> "webp"
    else -> "jpg"
  }

  fun isRasterExtension(path: String): Boolean {
    val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return ext in setOf("jpg", "jpeg", "png", "webp", "gif")
  }

  fun safeBookDir(root: File, bookId: String): File =
    File(root, ReadAlongText.digest(bookId.toByteArray()).take(32))

  /**
   * Pure-Kotlin image header dimension probe (PNG, GIF, JPEG, WebP).
   * Returns (width, height), or (0, 0) if dimensions cannot be parsed.
   */
  fun probeDimensions(bytes: ByteArray): Pair<Int, Int> {
    if (bytes.size < 12) return 0 to 0
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF
    val b2 = bytes[2].toInt() and 0xFF
    val b3 = bytes[3].toInt() and 0xFF

    // PNG: 8-byte signature + 4-byte len + "IHDR" + 4-byte width + 4-byte height
    if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 && bytes.size >= 24) {
      val w = readIntBE(bytes, 16)
      val h = readIntBE(bytes, 20)
      if (w in 1..100_000 && h in 1..100_000) return w to h
    }

    // GIF: "GIF87a" / "GIF89a" + 2-byte LE width + 2-byte LE height
    if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38 && bytes.size >= 10) {
      val w = readShortLE(bytes, 6)
      val h = readShortLE(bytes, 8)
      if (w in 1..100_000 && h in 1..100_000) return w to h
    }

    // JPEG: scan SOF markers
    if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) {
      var pos = 2
      while (pos + 4 < bytes.size) {
        while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) != 0xFF) pos++
        while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) == 0xFF) pos++
        if (pos >= bytes.size) break
        val marker = bytes[pos++].toInt() and 0xFF
        if (marker == 0xD9 || marker == 0xDA) break // EOI or SOS
        if (marker == 0x01 || marker in 0xD0..0xD8) continue // standalone markers
        if (pos + 2 > bytes.size) break
        val segLen = readShortBE(bytes, pos)
        if (segLen < 2 || pos + segLen > bytes.size) break
        val isSof = marker in setOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)
        if (isSof && pos + 7 <= bytes.size) {
          val h = readShortBE(bytes, pos + 3)
          val w = readShortBE(bytes, pos + 5)
          if (w in 1..100_000 && h in 1..100_000) return w to h
        }
        pos += segLen
      }
    }

    // WebP: RIFF....WEBP + VP8 / VP8L / VP8X
    if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 && bytes.size >= 30 &&
      bytes[8].toInt() == 0x57 && bytes[9].toInt() == 0x45 &&
      bytes[10].toInt() == 0x42 && bytes[11].toInt() == 0x50
    ) {
      val chunk = String(bytes, 12, 4, Charsets.US_ASCII)
      when (chunk) {
        "VP8X" -> {
          val w = 1 + ((bytes[24].toInt() and 0xFF) or ((bytes[25].toInt() and 0xFF) shl 8) or ((bytes[26].toInt() and 0xFF) shl 16))
          val h = 1 + ((bytes[27].toInt() and 0xFF) or ((bytes[28].toInt() and 0xFF) shl 8) or ((bytes[29].toInt() and 0xFF) shl 16))
          if (w in 1..100_000 && h in 1..100_000) return w to h
        }
        "VP8L" -> {
          val bits = (bytes[21].toInt() and 0xFF) or
            ((bytes[22].toInt() and 0xFF) shl 8) or
            ((bytes[23].toInt() and 0xFF) shl 16) or
            ((bytes[24].toInt() and 0xFF) shl 24)
          val w = (bits and 0x3FFF) + 1
          val h = ((bits ushr 14) and 0x3FFF) + 1
          if (w in 1..100_000 && h in 1..100_000) return w to h
        }
        "VP8 " -> {
          val w = readShortLE(bytes, 26) and 0x3FFF
          val h = readShortLE(bytes, 28) and 0x3FFF
          if (w in 1..100_000 && h in 1..100_000) return w to h
        }
      }
    }

    return 0 to 0
  }

  fun isSubstantialImage(width: Int, height: Int): Boolean {
    if (width == 0 || height == 0) return true // unknown dimensions: keep
    return width >= MIN_IMAGE_DIMENSION_PX && height >= MIN_IMAGE_DIMENSION_PX
  }

  private fun readShortBE(b: ByteArray, offset: Int): Int =
    ((b[offset].toInt() and 0xFF) shl 8) or (b[offset + 1].toInt() and 0xFF)

  private fun readShortLE(b: ByteArray, offset: Int): Int =
    (b[offset].toInt() and 0xFF) or ((b[offset + 1].toInt() and 0xFF) shl 8)

  private fun readIntBE(b: ByteArray, offset: Int): Int =
    ((b[offset].toInt() and 0xFF) shl 24) or
      ((b[offset + 1].toInt() and 0xFF) shl 16) or
      ((b[offset + 2].toInt() and 0xFF) shl 8) or
      (b[offset + 3].toInt() and 0xFF)
}
