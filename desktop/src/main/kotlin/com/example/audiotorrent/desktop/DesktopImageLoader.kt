package com.example.audiotorrent.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/**
 * High-clarity portable image loader & cache strictly inside `data/cache/images/`.
 * Uses progressive bicubic downscaling for huge remote images and [FilterQuality.High]
 * (Skia mipmapped bicubic sampling) so book covers and illustrations never look pixelated or blurry.
 */
object DesktopImageLoader {
  private val client = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS)
    .followRedirects(true)
    .build()

  private val memoryCache: MutableMap<String, ImageBitmap> = Collections.synchronizedMap(
    object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > 128
    }
  )

  suspend fun load(source: String, maxSidePx: Int = 1200): ImageBitmap? {
    if (source.isBlank()) return null
    val cacheKey = "$source#$maxSidePx"
    memoryCache[cacheKey]?.let { return it }
    return withContext(Dispatchers.IO) {
      runCatching {
        val bytes = when {
          source.startsWith("http://") || source.startsWith("https://") -> {
            val cacheFile = File(DesktopPaths.imageCacheDir, sha1(source) + ".img")
            if (cacheFile.isFile && cacheFile.length() > 64) {
              cacheFile.readBytes()
            } else {
              val req = Request.Builder()
                .url(source)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130.0.0.0 Safari/537.36")
                .build()
              val fetched = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.bytes() ?: return@runCatching null
              }
              if (fetched.size in 64..(10 * 1024 * 1024)) {
                runCatching { cacheFile.writeBytes(fetched) }
              }
              fetched
            }
          }
          else -> {
            val f = File(source)
            if (f.isFile) f.readBytes() else return@runCatching null
          }
        }
        val decoded = ImageIO.read(bytes.inputStream()) ?: return@runCatching null
        val prepared = if (maxSidePx > 0 && (decoded.width > maxSidePx || decoded.height > maxSidePx)) {
          val scale = maxSidePx.toDouble() / maxOf(decoded.width, decoded.height).toDouble()
          DesktopWindowChrome.downscaleHighQuality(
            decoded,
            (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1),
          )
        } else {
          decoded
        }
        prepared.toComposeImageBitmap().also { memoryCache[cacheKey] = it }
      }.getOrNull()
    }
  }

  private fun sha1(text: String): String =
    MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}

@Composable
fun DesktopAsyncImage(
  source: String?,
  contentDescription: String?,
  modifier: Modifier = Modifier,
  contentScale: ContentScale = ContentScale.Crop,
  maxSidePx: Int = 1200,
  placeholder: @Composable () -> Unit = { Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)) },
) {
  var bitmap by remember(source, maxSidePx) { mutableStateOf<ImageBitmap?>(null) }

  LaunchedEffect(source, maxSidePx) {
    bitmap = if (source.isNullOrBlank()) null else DesktopImageLoader.load(source, maxSidePx = maxSidePx)
  }

  val loaded = bitmap
  if (loaded != null) {
    Image(
      bitmap = loaded,
      contentDescription = contentDescription,
      modifier = modifier,
      contentScale = contentScale,
      filterQuality = FilterQuality.High,
    )
  } else {
    placeholder()
  }
}
