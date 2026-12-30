package com.example.audiotorrent.desktop

import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import org.jetbrains.skia.PixelGeometry
import org.jetbrains.skiko.SkiaLayer
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.RenderingHints
import java.awt.Window
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.SwingUtilities

/**
 * Windows native chrome helpers:
 * - DWM titlebar theming (dark/light mode + caption & text color matching the active theme)
 * - High-quality multi-resolution window icons (eliminates jagged 16x16/32x32 taskbar/titlebar icons)
 * - Persisted window size, position, and maximized state strictly inside `data/prefs/window_state.json`.
 */
object DesktopWindowChrome {
  private const val TAG = "DesktopChrome"
  private const val DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1 = 19
  private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
  private const val DWMWA_CAPTION_COLOR = 35
  private const val DWMWA_TEXT_COLOR = 36

  private const val SPI_GETFONTSMOOTHING = 0x004A
  private const val SPI_GETFONTSMOOTHINGTYPE = 0x200A
  private const val SPI_GETFONTSMOOTHINGORIENTATION = 0x2012
  private const val FE_FONTSMOOTHINGCLEARTYPE = 0x0002
  private const val FE_FONTSMOOTHINGORIENTATIONRGB = 0x0001

  const val DEFAULT_WIDTH_DP = 1140
  const val DEFAULT_HEIGHT_DP = 740
  const val MIN_WIDTH_DP = 820
  const val MIN_HEIGHT_DP = 560

  private interface Dwmapi : Library {
    fun DwmSetWindowAttribute(hwnd: Pointer, dwAttribute: Int, pvAttribute: Pointer, cbAttribute: Int): Int
  }

  private interface User32 : Library {
    fun SystemParametersInfoW(uiAction: Int, uiParam: Int, pvParam: Pointer, fWinIni: Int): Boolean
  }

  private val dwmapi: Dwmapi? by lazy {
    runCatching {
      if (!System.getProperty("os.name", "").contains("windows", ignoreCase = true)) return@runCatching null
      Native.load("dwmapi", Dwmapi::class.java)
    }.getOrNull()
  }

  private val user32: User32? by lazy {
    runCatching {
      if (!System.getProperty("os.name", "").contains("windows", ignoreCase = true)) return@runCatching null
      Native.load("user32", User32::class.java)
    }.getOrNull()
  }

  /**
   * Reads the user's Windows ClearType LCD subpixel setting (`RGB_H` / `BGR_H` / `UNKNOWN`).
   * Compose Desktop 1.10.x hardcodes `PixelGeometry.UNKNOWN` when instantiating `SkiaLayer`,
   * which causes Skia Direct3D surfaces to silently downgrade ClearType subpixel text back to
   * soft grayscale anti-aliasing. Restoring the real OS pixel geometry enables genuine ClearType.
   */
  fun detectWindowsClearTypeGeometry(): PixelGeometry {
    val u32 = user32 ?: return PixelGeometry.UNKNOWN
    return runCatching {
      val smoothing = IntByReference(0)
      if (!u32.SystemParametersInfoW(SPI_GETFONTSMOOTHING, 0, smoothing.pointer, 0) || smoothing.value == 0) {
        return@runCatching PixelGeometry.UNKNOWN
      }
      val type = IntByReference(0)
      if (!u32.SystemParametersInfoW(SPI_GETFONTSMOOTHINGTYPE, 0, type.pointer, 0) || type.value != FE_FONTSMOOTHINGCLEARTYPE) {
        return@runCatching PixelGeometry.UNKNOWN
      }
      val orient = IntByReference(FE_FONTSMOOTHINGORIENTATIONRGB)
      u32.SystemParametersInfoW(SPI_GETFONTSMOOTHINGORIENTATION, 0, orient.pointer, 0)
      if (orient.value == FE_FONTSMOOTHINGORIENTATIONRGB) PixelGeometry.RGB_H else PixelGeometry.BGR_H
    }.getOrDefault(PixelGeometry.UNKNOWN)
  }

  /**
   * Applies the detected Windows ClearType [PixelGeometry] to every [SkiaLayer] inside [window]
   * and triggers a thread-safe swapchain surface rebuild on the next render pass.
   */
  fun applyClearTypePixelGeometry(window: Window) {
    val target = detectWindowsClearTypeGeometry()
    if (target == PixelGeometry.UNKNOWN) return
    fun walk(comp: Component) {
      if (comp is SkiaLayer) {
        runCatching {
          val field = SkiaLayer::class.java.getDeclaredField("pixelGeometry")
          field.isAccessible = true
          if (field.get(comp) != target) {
            field.set(comp, target)
            // Reset cached Direct3D / OpenGL surface dimensions so initCanvas() recreates
            // SurfaceProps with the new PixelGeometry safely inside Skiko's render lock.
            runCatching {
              val ctxField = SkiaLayer::class.java.getDeclaredField("contextHandler")
              ctxField.isAccessible = true
              val ctx = ctxField.get(comp)
              if (ctx != null) {
                runCatching {
                  val cw = ctx.javaClass.getDeclaredField("currentWidth")
                  cw.isAccessible = true
                  cw.setInt(ctx, 0)
                }
              }
            }
            comp.needRender(false)
            Log.i(TAG, "Enabled ClearType SkiaLayer PixelGeometry=$target")
          }
        }.onFailure { t ->
          Log.d(TAG, "Could not apply ClearType PixelGeometry: ${t.message}")
        }
      }
      if (comp is Container) {
        for (child in comp.components) walk(child)
      }
    }
    if (SwingUtilities.isEventDispatchThread()) {
      walk(window)
    } else {
      SwingUtilities.invokeLater { walk(window) }
    }
  }

  /** Converts a Compose [Color] into a Windows GDI `COLORREF` (`0x00BBGGRR`). */
  fun toWin32ColorRef(color: Color): Int {
    val argb = color.toArgb()
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    return (b shl 16) or (g shl 8) or r
  }

  /**
   * Synchronizes the native Windows titlebar with the active AudioTorrent theme.
   * Silently degrades on Windows 10 builds that do not support custom caption colors.
   */
  fun applyTitleBarTheme(window: Window, dark: Boolean, captionColor: Color, textColor: Color) {
    val lib = dwmapi ?: return
    runCatching {
      val hwndPtr = Native.getWindowPointer(window) ?: return
      val darkVal = IntByReference(if (dark) 1 else 0)
      val rcDark = lib.DwmSetWindowAttribute(hwndPtr, DWMWA_USE_IMMERSIVE_DARK_MODE, darkVal.pointer, 4)
      if (rcDark != 0) {
        lib.DwmSetWindowAttribute(hwndPtr, DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1, darkVal.pointer, 4)
      }
      val capRef = IntByReference(toWin32ColorRef(captionColor))
      lib.DwmSetWindowAttribute(hwndPtr, DWMWA_CAPTION_COLOR, capRef.pointer, 4)
      val txtRef = IntByReference(toWin32ColorRef(textColor))
      lib.DwmSetWindowAttribute(hwndPtr, DWMWA_TEXT_COLOR, txtRef.pointer, 4)
    }.onFailure { t ->
      Log.d(TAG, "DWM titlebar theming unavailable: ${t.message}")
    }
  }

  /**
   * Progressive multi-step bicubic downscaler so small icons (16/24/32/48/64 px) and thumbnails
   * stay razor-sharp without single-step bilinear aliasing.
   */
  fun downscaleHighQuality(source: BufferedImage, targetWidth: Int, targetHeight: Int): BufferedImage {
    val tw = targetWidth.coerceAtLeast(1)
    val th = targetHeight.coerceAtLeast(1)
    if (source.width == tw && source.height == th) return source
    var current = source
    var w = source.width
    var h = source.height
    // Halve iteratively when shrinking by >2x so every pixel is cleanly anti-aliased.
    while (w / 2 >= tw && h / 2 >= th) {
      w = (w / 2).coerceAtLeast(tw)
      h = (h / 2).coerceAtLeast(th)
      val next = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
      val g = next.createGraphics()
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
      g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g.drawImage(current, 0, 0, w, h, null)
      g.dispose()
      current = next
    }
    if (w == tw && h == th) return current
    val out = BufferedImage(tw, th, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.drawImage(current, 0, 0, tw, th, null)
    g.dispose()
    return out
  }

  /** Loads the bundled AudioTorrent logo as crisp multi-size AWT window icons + a crisp Compose bitmap. */
  fun loadAppIcons(): Pair<List<Image>, ImageBitmap?> {
    return runCatching {
      val stream = object {}.javaClass.getResourceAsStream("/app_logo.png") ?: return emptyList<Image>() to null
      val raw = stream.use { ImageIO.read(it) } ?: return emptyList<Image>() to null
      val awtIcons = listOf(16, 20, 24, 32, 48, 64, 128, 256).map { size ->
        downscaleHighQuality(raw, size, size)
      }
      val composeBmp = downscaleHighQuality(raw, 128, 128).toComposeImageBitmap()
      awtIcons to composeBmp
    }.getOrDefault(emptyList<Image>() to null)
  }

  data class SavedBounds(
    val widthDp: Int,
    val heightDp: Int,
    val xDp: Int?,
    val yDp: Int?,
    val maximized: Boolean,
  )

  fun clampBounds(
    widthDp: Int,
    heightDp: Int,
    xDp: Int?,
    yDp: Int?,
    screenWidthDp: Int,
    screenHeightDp: Int,
  ): SavedBounds {
    val maxW = screenWidthDp.coerceAtLeast(MIN_WIDTH_DP)
    val maxH = screenHeightDp.coerceAtLeast(MIN_HEIGHT_DP)
    val w = widthDp.coerceIn(MIN_WIDTH_DP, maxW)
    val h = heightDp.coerceIn(MIN_HEIGHT_DP, maxH)
    val clampedX = xDp?.coerceIn(-40, (maxW - 120).coerceAtLeast(0))
    val clampedY = yDp?.coerceIn(0, (maxH - 120).coerceAtLeast(0))
    return SavedBounds(w, h, clampedX, clampedY, maximized = false)
  }

  fun loadWindowState(prefs: PortableJsonPrefs = PortableJsonPrefs("window_state")): WindowState {
    val screen = runCatching {
      GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
    }.getOrNull()
    val maxW = (screen?.width ?: 1536).coerceAtLeast(MIN_WIDTH_DP)
    val maxH = (screen?.height ?: 816).coerceAtLeast(MIN_HEIGHT_DP)
    val defaultW = DEFAULT_WIDTH_DP.coerceAtMost((maxW - 48).coerceAtLeast(MIN_WIDTH_DP))
    val defaultH = DEFAULT_HEIGHT_DP.coerceAtMost((maxH - 48).coerceAtLeast(MIN_HEIGHT_DP))

    val rawW = prefs.getInt("width_dp", defaultW)
    val rawH = prefs.getInt("height_dp", defaultH)
    val hasPos = prefs.contains("x_dp") && prefs.contains("y_dp")
    val rawX = if (hasPos) prefs.getInt("x_dp", 0) else null
    val rawY = if (hasPos) prefs.getInt("y_dp", 0) else null
    val maximized = prefs.getBoolean("maximized", false)
    val clamped = clampBounds(rawW, rawH, rawX, rawY, maxW, maxH)

    val pos = if (clamped.xDp != null && clamped.yDp != null) {
      WindowPosition(clamped.xDp.dp, clamped.yDp.dp)
    } else {
      WindowPosition.Aligned(androidx.compose.ui.Alignment.Center)
    }
    return WindowState(
      placement = if (maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
      position = pos,
      size = DpSize(clamped.widthDp.dp, clamped.heightDp.dp),
    )
  }

  fun saveWindowState(state: WindowState, prefs: PortableJsonPrefs = PortableJsonPrefs("window_state")) {
    runCatching {
      val maximized = state.placement == WindowPlacement.Maximized
      prefs.edit {
        putBoolean("maximized", maximized)
        if (!maximized) {
          val w = state.size.width.value.toInt()
          val h = state.size.height.value.toInt()
          if (w >= MIN_WIDTH_DP && h >= MIN_HEIGHT_DP) {
            putInt("width_dp", w)
            putInt("height_dp", h)
          }
          val p = state.position
          if (p is WindowPosition.Absolute) {
            putInt("x_dp", p.x.value.toInt())
            putInt("y_dp", p.y.value.toInt())
          }
        }
      }
    }
  }
}
