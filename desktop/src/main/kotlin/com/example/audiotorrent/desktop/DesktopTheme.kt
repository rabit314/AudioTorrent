package com.example.audiotorrent.desktop

import androidx.compose.foundation.DefaultContextMenuRepresentation
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.FontHinting
import androidx.compose.ui.text.FontRasterizationSettings
import androidx.compose.ui.text.FontSmoothing
import androidx.compose.ui.text.PlatformParagraphStyle
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.audiotorrent.theme.LocalThemeAppearance
import com.example.audiotorrent.theme.ReaderFontFamily
import com.example.audiotorrent.theme.ThemeAppearance
import com.example.audiotorrent.theme.appColorSchemeFor

/**
 * Crisp Windows desktop typography & theme wrapper.
 *
 * Compose Desktop defaults to grayscale anti-aliasing without Windows ClearType subpixel rendering,
 * which softens small UI glyphs at 125% / 150% DPI scaling. Providing explicit
 * [FontSmoothing.SubpixelAntiAlias] + [FontHinting.Normal] with native Windows font families
 * (`Segoe UI`, `Georgia`, `Consolas`) eliminates the muddy blur across every Material3 component
 * and inside the Read-Along reader.
 */
@OptIn(ExperimentalTextApi::class)
object DesktopTypographyTokens {
  val uiSans: FontFamily = runCatching { FontFamily("Segoe UI") }.getOrDefault(FontFamily.SansSerif)
  val bookSerif: FontFamily = runCatching { FontFamily("Georgia") }.getOrDefault(FontFamily.Serif)
  val codeMono: FontFamily = runCatching { FontFamily("Consolas") }.getOrDefault(FontFamily.Monospace)

  val crispRasterization = FontRasterizationSettings(
    smoothing = FontSmoothing.SubpixelAntiAlias,
    hinting = FontHinting.Normal,
    subpixelPositioning = false,
    autoHintingForced = false,
  )

  val crispPlatformStyle = PlatformTextStyle(
    spanStyle = null,
    paragraphStyle = PlatformParagraphStyle(fontRasterizationSettings = crispRasterization),
  )

  fun readerFontFamily(pref: ReaderFontFamily): FontFamily = when (pref) {
    ReaderFontFamily.SERIF -> bookSerif
    ReaderFontFamily.SANS -> uiSans
  }

  private fun TextStyle.crisp(fontFamily: FontFamily = uiSans): TextStyle = copy(
    fontFamily = fontFamily,
    platformStyle = crispPlatformStyle,
  )

  private val base = Typography()

  val typography: Typography = Typography(
    displayLarge = base.displayLarge.crisp(),
    displayMedium = base.displayMedium.crisp(),
    displaySmall = base.displaySmall.crisp(),
    headlineLarge = base.headlineLarge.crisp().copy(fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.2).sp),
    headlineMedium = base.headlineMedium.crisp().copy(fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.15).sp),
    headlineSmall = base.headlineSmall.crisp().copy(fontSize = 19.sp, lineHeight = 25.sp, letterSpacing = 0.sp),
    titleLarge = base.titleLarge.crisp().copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleMedium = base.titleMedium.crisp().copy(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleSmall = base.titleSmall.crisp().copy(fontSize = 13.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    bodyLarge = base.bodyLarge.crisp().copy(fontSize = 14.5.sp, lineHeight = 21.sp, letterSpacing = 0.sp),
    bodyMedium = base.bodyMedium.crisp().copy(fontSize = 13.5.sp, lineHeight = 19.sp, letterSpacing = 0.sp),
    bodySmall = base.bodySmall.crisp().copy(fontSize = 12.5.sp, lineHeight = 17.sp, letterSpacing = 0.sp),
    labelLarge = base.labelLarge.crisp().copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
    labelMedium = base.labelMedium.crisp().copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
    labelSmall = base.labelSmall.crisp().copy(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
  )
}

@Composable
fun DesktopAudioTorrentTheme(
  appearance: ThemeAppearance,
  systemDark: Boolean,
  content: @Composable () -> Unit,
) {
  val activePreset = appearance.resolvePreset(systemDark)
  val colorScheme = remember(activePreset, appearance.accent, appearance.oledPureBlack, appearance.textContrast) {
    appColorSchemeFor(
      preset = activePreset,
      accent = appearance.accent,
      oledPureBlack = appearance.oledPureBlack,
      textContrast = appearance.textContrast,
    )
  }
  val scrollbarStyle = remember(colorScheme) {
    ScrollbarStyle(
      minimalHeight = 24.dp,
      thickness = 7.dp,
      shape = RoundedCornerShape(4.dp),
      hoverDurationMillis = 250,
      unhoverColor = colorScheme.onSurfaceVariant.copy(alpha = 0.24f),
      hoverColor = colorScheme.primary.copy(alpha = 0.62f),
    )
  }
  val contextMenuRep = remember(colorScheme) {
    DefaultContextMenuRepresentation(
      backgroundColor = colorScheme.surfaceContainerHigh,
      textColor = colorScheme.onSurface,
      itemHoverColor = colorScheme.primaryContainer.copy(alpha = 0.65f),
    )
  }
  CompositionLocalProvider(
    LocalThemeAppearance provides appearance,
    LocalScrollbarStyle provides scrollbarStyle,
    LocalContextMenuRepresentation provides contextMenuRep,
  ) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = DesktopTypographyTokens.typography,
      content = content,
    )
  }
}
