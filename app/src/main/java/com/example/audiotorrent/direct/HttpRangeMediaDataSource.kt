package com.example.audiotorrent.direct

import android.media.MediaDataSource
import com.example.audiotorrent.data.catalog.HdAudiobooksClient
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.LinkedHashMap

/**
 * Random-access [MediaDataSource] backed by HTTP byte-range requests with an aligned LRU block cache.
 *
 * Allows [com.example.audiotorrent.data.lyrics.AudioWindowDecoder] and on-device Whisper alignment
 * / script generation to decode direct-HTTP audiobook chapters while streaming, without waiting for
 * a full file download.
 */
class HttpRangeMediaDataSource(
  private val url: String,
  knownSize: Long = -1L,
  private val client: OkHttpClient = HdAudiobooksClient.defaultClient(),
  private val referer: String? = "${HdAudiobooksClient.BASE_URL}/",
  private val blockSize: Int = DEFAULT_BLOCK_SIZE,
  private val maxCachedBlocks: Int = DEFAULT_MAX_BLOCKS,
) : MediaDataSource() {

  private val callLock = Any()
  @Volatile private var closed = false
  @Volatile private var totalSize: Long = if (knownSize > 0L) knownSize else -1L
  @Volatile private var activeCall: Call? = null

  private val cache = object : LinkedHashMap<Long, ByteArray>(maxCachedBlocks + 1, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
      size > maxCachedBlocks
  }

  @Synchronized
  override fun getSize(): Long {
    if (closed) throw IOException("HTTP audio source was closed.")
    if (totalSize > 0L) return totalSize
    val resolved = probeTotalSize()
    totalSize = resolved
    return resolved
  }

  @Synchronized
  override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
    if (closed) throw IOException("Audio analysis was cancelled.")
    if (size == 0) return 0
    if (position < 0L) return -1

    val fileSize = getSize()
    if (fileSize <= 0L || position >= fileSize) return -1

    val toRead = minOf(size.toLong(), fileSize - position).toInt()
    var copied = 0
    var cursor = position

    while (copied < toRead) {
      if (closed) throw IOException("Audio analysis was cancelled.")
      val blockIndex = cursor / blockSize
      val blockOffset = (cursor % blockSize).toInt()
      val block = cache[blockIndex] ?: fetchBlock(blockIndex, fileSize).also { cache[blockIndex] = it }
      if (blockOffset >= block.size) break
      val chunk = minOf(toRead - copied, block.size - blockOffset)
      System.arraycopy(block, blockOffset, buffer, offset + copied, chunk)
      copied += chunk
      cursor += chunk
    }
    return if (copied == 0) -1 else copied
  }

  override fun close() {
    val toCancel = synchronized(callLock) {
      closed = true
      val current = activeCall
      activeCall = null
      current
    }
    toCancel?.cancel()
    synchronized(this) {
      cache.clear()
    }
  }

  private fun startCall(req: Request): Call {
    val call = client.newCall(req)
    synchronized(callLock) {
      if (closed) throw IOException("Audio analysis was cancelled.")
      activeCall = call
    }
    return call
  }

  private fun finishCall(call: Call) {
    synchronized(callLock) {
      if (activeCall === call) activeCall = null
    }
  }

  private fun probeTotalSize(): Long {
    val headCall = startCall(requestBuilder().head().build())
    try {
      headCall.execute().use { res ->
        val len = res.header("Content-Length")?.toLongOrNull()
        if (res.isSuccessful && len != null && len > 0L) return len
      }
    } catch (_: IOException) {
      if (closed) throw IOException("Audio analysis was cancelled.")
    } finally {
      finishCall(headCall)
    }

    // Fallback: 1-byte range probe to parse `Content-Range: bytes 0-0/<total>`.
    val probeCall = startCall(requestBuilder().header("Range", "bytes=0-0").get().build())
    try {
      probeCall.execute().use { res ->
        if (!res.isSuccessful) throw IOException("Remote audio host returned HTTP ${res.code}.")
        val fromRange = parseTotalFromContentRange(res.header("Content-Range"))
        if (fromRange != null && fromRange > 0L) return fromRange
        val len = res.body?.contentLength() ?: -1L
        if (res.code == 200 && len > 0L) return len
        throw IOException("Remote audio host did not report file size.")
      }
    } finally {
      finishCall(probeCall)
    }
  }

  private fun fetchBlock(blockIndex: Long, fileSize: Long): ByteArray {
    val start = blockIndex * blockSize
    val end = minOf(start + blockSize - 1L, fileSize - 1L)
    val expectedLen = (end - start + 1L).toInt()
    val call = startCall(requestBuilder().header("Range", "bytes=$start-$end").get().build())
    try {
      call.execute().use { res ->
        if (res.code != 206 && !(res.code == 200 && start == 0L)) {
          throw IOException("Audio stream range request failed (HTTP ${res.code}).")
        }
        val body = res.body ?: throw IOException("Empty audio stream response.")
        val bytes = body.byteStream().use { input ->
          val out = ByteArray(expectedLen)
          var readTotal = 0
          while (readTotal < expectedLen) {
            if (closed) throw IOException("Audio analysis was cancelled.")
            val n = input.read(out, readTotal, expectedLen - readTotal)
            if (n < 0) break
            readTotal += n
          }
          if (readTotal == expectedLen) out else out.copyOf(readTotal)
        }
        if (bytes.isEmpty()) throw IOException("Unexpected EOF while reading audio stream.")
        return bytes
      }
    } finally {
      finishCall(call)
    }
  }

  private fun requestBuilder(): Request.Builder = Request.Builder()
    .url(url)
    .header("User-Agent", HdAudiobooksClient.USER_AGENT)
    .apply { if (!referer.isNullOrBlank()) header("Referer", referer) }

  companion object {
    const val DEFAULT_BLOCK_SIZE = 256 * 1024
    const val DEFAULT_MAX_BLOCKS = 16
    private val CONTENT_RANGE_TOTAL = Regex("bytes\\s+\\d+-\\d+/(\\d+)", RegexOption.IGNORE_CASE)

    fun parseTotalFromContentRange(header: String?): Long? =
      header?.let { CONTENT_RANGE_TOTAL.find(it)?.groupValues?.getOrNull(1)?.toLongOrNull() }
  }
}
