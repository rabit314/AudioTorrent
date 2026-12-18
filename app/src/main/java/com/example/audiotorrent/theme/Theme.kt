package com.example.audiotorrent.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

val LocalThemeAppearance = staticCompositionLocalOf { ThemeAppearance() }

// ---------- Light Color Schemes (5) ----------

private val SoftSageColorScheme = lightColorScheme(
  primary = Color(0xFF225B34),
  onPrimary = Color(0xFFF5FAF4),
  primaryContainer = Color(0xFFBAD5BB),
  onPrimaryContainer = Color(0xFF0B2D16),
  secondary = Color(0xFF4A5D4F),
  onSecondary = Color(0xFFF5FAF4),
  secondaryContainer = Color(0xFFC6D8C5),
  onSecondaryContainer = Color(0xFF1A291E),
  background = Color(0xFFE2ECE0),
  onBackground = Color(0xFF131F16),
  surface = Color(0xFFDAE6D7),
  onSurface = Color(0xFF131F16),
  surfaceVariant = Color(0xFFCEDCCB),
  onSurfaceVariant = Color(0xFF485A4D),
  surfaceContainerLowest = Color(0xFFEDF4EB),
  surfaceContainerLow = Color(0xFFE0EAD8),
  surfaceContainer = Color(0xFFD6E3D2),
  surfaceContainerHigh = Color(0xFFCADAC6),
  surfaceContainerHighest = Color(0xFFBFD1BA),
  outline = Color(0xFF778C7B),
  outlineVariant = Color(0xFFB6C9B6),
  error = Color(0xFF9E2A2B),
  onError = Color(0xFFFFF9F8),
)

private val KindlePaperColorScheme = lightColorScheme(
  primary = Color(0xFF7A4E24),
  onPrimary = Color(0xFFFFFDF9),
  primaryContainer = Color(0xFFE5D2B4),
  onPrimaryContainer = Color(0xFF361E0A),
  secondary = Color(0xFF66584B),
  onSecondary = Color(0xFFFFFDF9),
  secondaryContainer = Color(0xFFDED2BE),
  onSecondaryContainer = Color(0xFF2B2219),
  background = Color(0xFFF3ECE0),
  onBackground = Color(0xFF1E1812),
  surface = Color(0xFFEDE4D5),
  onSurface = Color(0xFF1E1812),
  surfaceVariant = Color(0xFFE5DAC7),
  onSurfaceVariant = Color(0xFF5B4F43),
  surfaceContainerLowest = Color(0xFFFAF6EE),
  surfaceContainerLow = Color(0xFFF1E9DA),
  surfaceContainer = Color(0xFFEBE2D2),
  surfaceContainerHigh = Color(0xFFE3D8C5),
  surfaceContainerHighest = Color(0xFFDACDB8),
  outline = Color(0xFF9A8B78),
  outlineVariant = Color(0xFFD2C5B0),
  error = Color(0xFF9E2A2B),
  onError = Color(0xFFFFF9F8),
)

private val WarmSepiaColorScheme = lightColorScheme(
  primary = Color(0xFF6E3E14),
  onPrimary = Color(0xFFFDF6EB),
  primaryContainer = Color(0xFFD2B383),
  onPrimaryContainer = Color(0xFF2A1403),
  secondary = Color(0xFF68543E),
  onSecondary = Color(0xFFFDF6EB),
  secondaryContainer = Color(0xFFD4C09E),
  onSecondaryContainer = Color(0xFF2B1F12),
  background = Color(0xFFE9DBC3),
  onBackground = Color(0xFF23170B),
  surface = Color(0xFFE3D3B7),
  onSurface = Color(0xFF23170B),
  surfaceVariant = Color(0xFFDAC6A4),
  onSurfaceVariant = Color(0xFF5B4834),
  surfaceContainerLowest = Color(0xFFF0E4CE),
  surfaceContainerLow = Color(0xFFE6D7BC),
  surfaceContainer = Color(0xFFDFCEAD),
  surfaceContainerHigh = Color(0xFFD6C29C),
  surfaceContainerHighest = Color(0xFFCCB68D),
  outline = Color(0xFF8A745A),
  outlineVariant = Color(0xFFC4AF8A),
  error = Color(0xFF962825),
  onError = Color(0xFFFDF6EB),
)

private val CoolMistColorScheme = lightColorScheme(
  primary = Color(0xFF2E568C),
  onPrimary = Color(0xFFF6FAFF),
  primaryContainer = Color(0xFFC4D6ED),
  onPrimaryContainer = Color(0xFF0E2547),
  secondary = Color(0xFF4F5F73),
  onSecondary = Color(0xFFF6FAFF),
  secondaryContainer = Color(0xFFCEDAE8),
  onSecondaryContainer = Color(0xFF1A2533),
  background = Color(0xFFE4EAF1),
  onBackground = Color(0xFF121C29),
  surface = Color(0xFFDCE4EE),
  onSurface = Color(0xFF121C29),
  surfaceVariant = Color(0xFFD1DCE9),
  onSurfaceVariant = Color(0xFF4B5B70),
  surfaceContainerLowest = Color(0xFFEFF4FA),
  surfaceContainerLow = Color(0xFFE2E9F2),
  surfaceContainer = Color(0xFFD8E2EE),
  surfaceContainerHigh = Color(0xFFCDD8E6),
  surfaceContainerHighest = Color(0xFFC1CFDF),
  outline = Color(0xFF7A8B9E),
  outlineVariant = Color(0xFFBCC8D8),
  error = Color(0xFF9E2A2B),
  onError = Color(0xFFFFF9F8),
)

private val DuskLavenderColorScheme = lightColorScheme(
  primary = Color(0xFF5C437A),
  onPrimary = Color(0xFFFAF7FD),
  primaryContainer = Color(0xFFD4C6E6),
  onPrimaryContainer = Color(0xFF221336),
  secondary = Color(0xFF605570),
  onSecondary = Color(0xFFFAF7FD),
  secondaryContainer = Color(0xFFDAD2E6),
  onSecondaryContainer = Color(0xFF241B30),
  background = Color(0xFFEAE6F0),
  onBackground = Color(0xFF1B1424),
  surface = Color(0xFFE2DCEB),
  onSurface = Color(0xFF1B1424),
  surfaceVariant = Color(0xFFD8D0E3),
  onSurfaceVariant = Color(0xFF594E69),
  surfaceContainerLowest = Color(0xFFF3EFF8),
  surfaceContainerLow = Color(0xFFE7E1F0),
  surfaceContainer = Color(0xFFDFD8EA),
  surfaceContainerHigh = Color(0xFFD5CCE3),
  surfaceContainerHighest = Color(0xFFCAC0DB),
  outline = Color(0xFF837694),
  outlineVariant = Color(0xFFC7BDD6),
  error = Color(0xFF9E2A2B),
  onError = Color(0xFFFFF9F8),
)

// ---------- Dark Color Schemes (5 — Deep Matte, Low-Glare) ----------

private val DarkForestColorScheme = darkColorScheme(
  primary = Color(0xFF6CA87C),
  onPrimary = Color(0xFF07150B),
  primaryContainer = Color(0xFF162B1D),
  onPrimaryContainer = Color(0xFFD5E9DA),
  secondary = Color(0xFF879C8D),
  onSecondary = Color(0xFF0C150F),
  secondaryContainer = Color(0xFF17241B),
  onSecondaryContainer = Color(0xFFCFDCD2),
  background = Color(0xFF060A07),
  onBackground = Color(0xFFDAE6DD),
  surface = Color(0xFF0B110D),
  onSurface = Color(0xFFDAE6DD),
  surfaceVariant = Color(0xFF141E17),
  onSurfaceVariant = Color(0xFF8C9F91),
  surfaceContainerLowest = Color(0xFF040705),
  surfaceContainerLow = Color(0xFF0D140F),
  surfaceContainer = Color(0xFF111A14),
  surfaceContainerHigh = Color(0xFF17231B),
  surfaceContainerHighest = Color(0xFF1E2D23),
  outline = Color(0xFF334739),
  outlineVariant = Color(0xFF1E2C22),
  error = Color(0xFFE07A7A),
  onError = Color(0xFF2B0A0A),
)

private val CharcoalInkColorScheme = darkColorScheme(
  primary = Color(0xFFC49B6E),
  onPrimary = Color(0xFF181108),
  primaryContainer = Color(0xFF262019),
  onPrimaryContainer = Color(0xFFEDE2D3),
  secondary = Color(0xFF9B958C),
  onSecondary = Color(0xFF141311),
  secondaryContainer = Color(0xFF1F1E1B),
  onSecondaryContainer = Color(0xFFDAD4CB),
  background = Color(0xFF090908),
  onBackground = Color(0xFFE5DFD5),
  surface = Color(0xFF10100E),
  onSurface = Color(0xFFE5DFD5),
  surfaceVariant = Color(0xFF1A1917),
  onSurfaceVariant = Color(0xFF989289),
  surfaceContainerLowest = Color(0xFF060605),
  surfaceContainerLow = Color(0xFF121110),
  surfaceContainer = Color(0xFF171614),
  surfaceContainerHigh = Color(0xFF1F1E1B),
  surfaceContainerHighest = Color(0xFF282623),
  outline = Color(0xFF3D3A34),
  outlineVariant = Color(0xFF262420),
  error = Color(0xFFE07A7A),
  onError = Color(0xFF2B0A0A),
)

private val DeepEspressoColorScheme = darkColorScheme(
  primary = Color(0xFFC88D55),
  onPrimary = Color(0xFF1C1106),
  primaryContainer = Color(0xFF2D1F13),
  onPrimaryContainer = Color(0xFFF2E2CF),
  secondary = Color(0xFFA6927E),
  onSecondary = Color(0xFF17110C),
  secondaryContainer = Color(0xFF241B14),
  onSecondaryContainer = Color(0xFFE2D3C3),
  background = Color(0xFF0A0806),
  onBackground = Color(0xFFEDE0CE),
  surface = Color(0xFF120E0B),
  onSurface = Color(0xFFEDE0CE),
  surfaceVariant = Color(0xFF1E1712),
  onSurfaceVariant = Color(0xFFA38F7B),
  surfaceContainerLowest = Color(0xFF070504),
  surfaceContainerLow = Color(0xFF14100C),
  surfaceContainer = Color(0xFF1A140F),
  surfaceContainerHigh = Color(0xFF231B15),
  surfaceContainerHighest = Color(0xFF2C221B),
  outline = Color(0xFF453629),
  outlineVariant = Color(0xFF2B221A),
  error = Color(0xFFE07A7A),
  onError = Color(0xFF2B0A0A),
)

private val DeepMidnightColorScheme = darkColorScheme(
  primary = Color(0xFF789DD6),
  onPrimary = Color(0xFF071121),
  primaryContainer = Color(0xFF15243D),
  onPrimaryContainer = Color(0xFFD9E6FA),
  secondary = Color(0xFF8C98AA),
  onSecondary = Color(0xFF0B1018),
  secondaryContainer = Color(0xFF161E2B),
  onSecondaryContainer = Color(0xFFD1DAE8),
  background = Color(0xFF05070B),
  onBackground = Color(0xFFDFE7F2),
  surface = Color(0xFF0A0E15),
  onSurface = Color(0xFFDFE7F2),
  surfaceVariant = Color(0xFF141C29),
  onSurfaceVariant = Color(0xFF8B98AB),
  surfaceContainerLowest = Color(0xFF030508),
  surfaceContainerLow = Color(0xFF0C111A),
  surfaceContainer = Color(0xFF111722),
  surfaceContainerHigh = Color(0xFF172030),
  surfaceContainerHighest = Color(0xFF1F2A3E),
  outline = Color(0xFF334159),
  outlineVariant = Color(0xFF1E2738),
  error = Color(0xFFE07A7A),
  onError = Color(0xFF2B0A0A),
)

private val NightPlumColorScheme = darkColorScheme(
  primary = Color(0xFFA88AC7),
  onPrimary = Color(0xFF140B1F),
  primaryContainer = Color(0xFF241A33),
  onPrimaryContainer = Color(0xFFE8DDF5),
  secondary = Color(0xFF9A8FA8),
  onSecondary = Color(0xFF120D17),
  secondaryContainer = Color(0xFF1F1829),
  onSecondaryContainer = Color(0xFFDCD3E8),
  background = Color(0xFF08060A),
  onBackground = Color(0xFFE6DEF0),
  surface = Color(0xFF100C14),
  onSurface = Color(0xFFE6DEF0),
  surfaceVariant = Color(0xFF1B1524),
  onSurfaceVariant = Color(0xFF978CA6),
  surfaceContainerLowest = Color(0xFF050407),
  surfaceContainerLow = Color(0xFF120E18),
  surfaceContainer = Color(0xFF17121E),
  surfaceContainerHigh = Color(0xFF20192A),
  surfaceContainerHighest = Color(0xFF292036),
  outline = Color(0xFF3D314D),
  outlineVariant = Color(0xFF261F30),
  error = Color(0xFFE07A7A),
  onError = Color(0xFF2B0A0A),
)

fun appColorSchemeFor(
  preset: ReaderThemePreset,
  accent: ThemeAccent = ThemeAccent.DEFAULT,
  oledPureBlack: Boolean = false,
  textContrast: TextContrast = TextContrast.BALANCED,
): ColorScheme {
  val base = when (preset) {
    ReaderThemePreset.SOFT_SAGE -> SoftSageColorScheme
    ReaderThemePreset.KINDLE_PAPER -> KindlePaperColorScheme
    ReaderThemePreset.WARM_SEPIA -> WarmSepiaColorScheme
    ReaderThemePreset.COOL_MIST -> CoolMistColorScheme
    ReaderThemePreset.DUSK_LAVENDER -> DuskLavenderColorScheme
    ReaderThemePreset.DARK_FOREST -> DarkForestColorScheme
    ReaderThemePreset.CHARCOAL_INK -> CharcoalInkColorScheme
    ReaderThemePreset.DEEP_ESPRESSO -> DeepEspressoColorScheme
    ReaderThemePreset.DEEP_MIDNIGHT -> DeepMidnightColorScheme
    ReaderThemePreset.NIGHT_PLUM -> NightPlumColorScheme
  }

  val palette = buildReaderPalette(preset, accent, oledPureBlack, textContrast)
  val isOled = !preset.isLight && oledPureBlack

  val primary = (if (preset.isLight) accent.lightPrimary else accent.darkPrimary) ?: base.primary
  val onPrimary = (if (preset.isLight) accent.lightOnPrimary else accent.darkOnPrimary) ?: base.onPrimary
  val primaryContainer = (if (preset.isLight) accent.lightContainer else accent.darkContainer) ?: base.primaryContainer
  val onPrimaryContainer = (if (preset.isLight) accent.lightOnContainer else accent.darkOnContainer) ?: base.onPrimaryContainer

  return base.copy(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    background = if (isOled) Color.Black else base.background,
    surface = if (isOled) Color(0xFF050606) else base.surface,
    surfaceContainerLowest = if (isOled) Color.Black else base.surfaceContainerLowest,
    surfaceContainerLow = if (isOled) Color(0xFF0A0B0B) else base.surfaceContainerLow,
    surfaceContainer = if (isOled) Color(0xFF0F1111) else base.surfaceContainer,
    surfaceContainerHigh = if (isOled) Color(0xFF161818) else base.surfaceContainerHigh,
    onBackground = palette.activeText,
    onSurface = palette.activeText,
    onSurfaceVariant = palette.mutedText,
  )
}

@Composable
fun AudioTorrentTheme(
  appearance: ThemeAppearance,
  systemDark: Boolean = isSystemInDarkTheme(),
  content: @Composable () -> Unit,
) {
  val activePreset = appearance.resolvePreset(systemDark)
  val colorScheme = appColorSchemeFor(
    preset = activePreset,
    accent = appearance.accent,
    oledPureBlack = appearance.oledPureBlack,
    textContrast = appearance.textContrast,
  )
  CompositionLocalProvider(LocalThemeAppearance provides appearance) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = Typography,
      content = content,
    )
  }
}

@Composable
fun AudioTorrentTheme(
  preset: ReaderThemePreset = ReaderThemePreset.SOFT_SAGE,
  content: @Composable () -> Unit,
) {
  val appearance = ThemeAppearance(
    mode = if (preset.isLight) ThemeMode.LIGHT else ThemeMode.DARK,
    lightTheme = if (preset.isLight) preset else preset.pairedPreset(),
    darkTheme = if (!preset.isLight) preset else preset.pairedPreset(),
  )
  AudioTorrentTheme(appearance = appearance, systemDark = !preset.isLight, content = content)
}
