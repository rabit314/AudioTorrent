package com.example.audiotorrent.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class ThemeMode(val label: String) {
  SYSTEM("System"),
  LIGHT("Light"),
  DARK("Dark");

  companion object {
    fun fromPersisted(raw: String?): ThemeMode =
      entries.firstOrNull { it.name == raw } ?: LIGHT
  }
}

enum class ThemeAccent(
  val label: String,
  val lightPrimary: Color?,
  val lightOnPrimary: Color?,
  val lightContainer: Color?,
  val lightOnContainer: Color?,
  val lightHighlight: Color?,
  val lightSelectedHighlight: Color?,
  val darkPrimary: Color?,
  val darkOnPrimary: Color?,
  val darkContainer: Color?,
  val darkOnContainer: Color?,
  val darkHighlight: Color?,
  val darkSelectedHighlight: Color?,
) {
  DEFAULT(
    label = "Default",
    lightPrimary = null,
    lightOnPrimary = null,
    lightContainer = null,
    lightOnContainer = null,
    lightHighlight = null,
    lightSelectedHighlight = null,
    darkPrimary = null,
    darkOnPrimary = null,
    darkContainer = null,
    darkOnContainer = null,
    darkHighlight = null,
    darkSelectedHighlight = null,
  ),
  MOSS(
    label = "Moss",
    lightPrimary = Color(0xFF225B34),
    lightOnPrimary = Color(0xFFF5FAF4),
    lightContainer = Color(0xFFBAD5BB),
    lightOnContainer = Color(0xFF0B2D16),
    lightHighlight = Color(0xFFC3DBC1),
    lightSelectedHighlight = Color(0xFFA7CBA6),
    darkPrimary = Color(0xFF6CA87C),
    darkOnPrimary = Color(0xFF07150B),
    darkContainer = Color(0xFF162B1D),
    darkOnContainer = Color(0xFFD5E9DA),
    darkHighlight = Color(0xFF162B1D),
    darkSelectedHighlight = Color(0xFF1F3D29),
  ),
  AMBER(
    label = "Amber",
    lightPrimary = Color(0xFF7A4E24),
    lightOnPrimary = Color(0xFFFFFDF9),
    lightContainer = Color(0xFFE5D2B4),
    lightOnContainer = Color(0xFF361E0A),
    lightHighlight = Color(0xFFE7D8BC),
    lightSelectedHighlight = Color(0xFFD8C197),
    darkPrimary = Color(0xFFC89258),
    darkOnPrimary = Color(0xFF1A1006),
    darkContainer = Color(0xFF2D2014),
    darkOnContainer = Color(0xFFF0DFCA),
    darkHighlight = Color(0xFF2D2014),
    darkSelectedHighlight = Color(0xFF3F2C1B),
  ),
  TERRACOTTA(
    label = "Terracotta",
    lightPrimary = Color(0xFF8F3F2B),
    lightOnPrimary = Color(0xFFFFF8F5),
    lightContainer = Color(0xFFEBCBC0),
    lightOnContainer = Color(0xFF3A130A),
    lightHighlight = Color(0xFFECD1C8),
    lightSelectedHighlight = Color(0xFFDFB5A7),
    darkPrimary = Color(0xFFCE7D66),
    darkOnPrimary = Color(0xFF210C06),
    darkContainer = Color(0xFF301B15),
    darkOnContainer = Color(0xFFF3DDD6),
    darkHighlight = Color(0xFF301B15),
    darkSelectedHighlight = Color(0xFF42251D),
  ),
  DUSK_BLUE(
    label = "Dusk Blue",
    lightPrimary = Color(0xFF2E568C),
    lightOnPrimary = Color(0xFFF6FAFF),
    lightContainer = Color(0xFFC4D6ED),
    lightOnContainer = Color(0xFF0E2547),
    lightHighlight = Color(0xFFC7D8EE),
    lightSelectedHighlight = Color(0xFFA9C3E3),
    darkPrimary = Color(0xFF789DD6),
    darkOnPrimary = Color(0xFF071121),
    darkContainer = Color(0xFF16243B),
    darkOnContainer = Color(0xFFD9E6FA),
    darkHighlight = Color(0xFF16243B),
    darkSelectedHighlight = Color(0xFF1F3354),
  ),
  PLUM(
    label = "Plum",
    lightPrimary = Color(0xFF5C437A),
    lightOnPrimary = Color(0xFFFAF7FD),
    lightContainer = Color(0xFFD4C6E6),
    lightOnContainer = Color(0xFF221336),
    lightHighlight = Color(0xFFD6CAE6),
    lightSelectedHighlight = Color(0xFFBFAED9),
    darkPrimary = Color(0xFFA88AC7),
    darkOnPrimary = Color(0xFF140B1F),
    darkContainer = Color(0xFF241A33),
    darkOnContainer = Color(0xFFE8DDF5),
    darkHighlight = Color(0xFF241A33),
    darkSelectedHighlight = Color(0xFF322447),
  ),
  TEAL(
    label = "Teal",
    lightPrimary = Color(0xFF1F5E61),
    lightOnPrimary = Color(0xFFF4FCFC),
    lightContainer = Color(0xFFBDDCDD),
    lightOnContainer = Color(0xFF0A2B2D),
    lightHighlight = Color(0xFFC2DFE0),
    lightSelectedHighlight = Color(0xFFA3CECF),
    darkPrimary = Color(0xFF62A8AB),
    darkOnPrimary = Color(0xFF061617),
    darkContainer = Color(0xFF142B2D),
    darkOnContainer = Color(0xFFD2ECED),
    darkHighlight = Color(0xFF142B2D),
    darkSelectedHighlight = Color(0xFF1D3D40),
  );

  companion object {
    fun fromPersisted(raw: String?): ThemeAccent =
      entries.firstOrNull { it.name == raw } ?: DEFAULT
  }
}

enum class TextContrast(val label: String, val summary: String) {
  SOFT("Soft", "Lowest glare for pitch-dark rooms"),
  BALANCED("Balanced", "Restful everyday contrast"),
  CRISP("Crisp", "Sharper text clarity");

  companion object {
    fun fromPersisted(raw: String?): TextContrast =
      entries.firstOrNull { it.name == raw } ?: BALANCED
  }
}

enum class ReaderThemePreset(
  val label: String,
  val tagline: String,
  val isLight: Boolean,
  val pairKey: String,
) {
  // Light themes (5)
  SOFT_SAGE("Soft Sage", "Calm matte green paper", isLight = true, pairKey = "sage"),
  KINDLE_PAPER("Kindle Paper", "Warm matte paper", isLight = true, pairKey = "paper"),
  WARM_SEPIA("Warm Sepia", "Low-strain evening tone", isLight = true, pairKey = "sepia"),
  COOL_MIST("Cool Mist", "Soft overcast slate paper", isLight = true, pairKey = "mist"),
  DUSK_LAVENDER("Dusk Lavender", "Muted matte lilac-stone", isLight = true, pairKey = "lavender"),

  // Dark themes (5 — paired 1:1 with Light themes)
  DARK_FOREST("Dark Forest", "Deep matte moss-forest", isLight = false, pairKey = "sage"),
  CHARCOAL_INK("Charcoal Ink", "Warm matte obsidian charcoal", isLight = false, pairKey = "paper"),
  DEEP_ESPRESSO("Deep Espresso", "Ultra-warm roasted espresso", isLight = false, pairKey = "sepia"),
  DEEP_MIDNIGHT("Deep Midnight", "Deep restful night-sky slate", isLight = false, pairKey = "mist"),
  NIGHT_PLUM("Night Plum", "Deep velvety aubergine-black", isLight = false, pairKey = "lavender");

  fun pairedPreset(): ReaderThemePreset =
    entries.first { it.pairKey == pairKey && it.isLight != isLight }

  companion object {
    val lightPresets: List<ReaderThemePreset> = entries.filter { it.isLight }
    val darkPresets: List<ReaderThemePreset> = entries.filter { !it.isLight }

    fun fromPersisted(raw: String?, fallback: ReaderThemePreset = SOFT_SAGE): ReaderThemePreset = when (raw) {
      "BLACK_BLUE", "OLED_MIDNIGHT" -> DEEP_MIDNIGHT
      else -> entries.firstOrNull { it.name == raw } ?: fallback
    }
  }
}

data class ThemeAppearance(
  val mode: ThemeMode = ThemeMode.LIGHT,
  val lightTheme: ReaderThemePreset = ReaderThemePreset.SOFT_SAGE,
  val darkTheme: ReaderThemePreset = ReaderThemePreset.DARK_FOREST,
  val accent: ThemeAccent = ThemeAccent.DEFAULT,
  val oledPureBlack: Boolean = false,
  val textContrast: TextContrast = TextContrast.BALANCED,
) {
  fun resolvePreset(systemDark: Boolean): ReaderThemePreset = when (mode) {
    ThemeMode.LIGHT -> if (lightTheme.isLight) lightTheme else ReaderThemePreset.SOFT_SAGE
    ThemeMode.DARK -> if (!darkTheme.isLight) darkTheme else ReaderThemePreset.DARK_FOREST
    ThemeMode.SYSTEM -> if (systemDark) {
      if (!darkTheme.isLight) darkTheme else ReaderThemePreset.DARK_FOREST
    } else {
      if (lightTheme.isLight) lightTheme else ReaderThemePreset.SOFT_SAGE
    }
  }
}

enum class ReaderFontFamily(val label: String) {
  SANS("Clean Sans"),
  SERIF("Book Serif"),
}

enum class ReaderLineSpacing(val label: String, val extraSp: Int) {
  COMPACT("Compact", 4),
  COMFORTABLE("Standard", 8),
  RELAXED("Relaxed", 12),
}

data class ReaderPalette(
  val background: Color,
  val headerBackground: Color,
  val bodyText: Color,
  val activeText: Color,
  val untimedText: Color,
  val activeHighlightFill: Color,
  val selectedHighlightFill: Color,
  val selectedBorder: Color,
  val accent: Color,
  val mutedText: Color,
  val chipContainer: Color,
  val isLight: Boolean,
)

private data class ContrastTextRamp(
  val body: Color,
  val active: Color,
  val untimed: Color,
  val muted: Color,
)

private fun contrastRampFor(preset: ReaderThemePreset, contrast: TextContrast): ContrastTextRamp = when (preset) {
  ReaderThemePreset.SOFT_SAGE -> when (contrast) {
    TextContrast.SOFT -> ContrastTextRamp(Color(0xFF3C4E41), Color(0xFF1A291F), Color(0xFF65786A), Color(0xFF5D7062))
    TextContrast.BALANCED -> ContrastTextRamp(Color(0xFF2A392F), Color(0xFF0F1B13), Color(0xFF546859), Color(0xFF4E6254))
    TextContrast.CRISP -> ContrastTextRamp(Color(0xFF1A271E), Color(0xFF070F0A), Color(0xFF46594B), Color(0xFF3F5244))
  }

  ReaderThemePreset.KINDLE_PAPER -> when (contrast) {
    TextContrast.SOFT -> ContrastTextRamp(Color(0xFF4D4238), Color(0xFF261F18), Color(0xFF807163), Color(0xFF7A6B5D))
    TextContrast.BALANCED -> ContrastTextRamp(Color(0xFF3A3129), Color(0xFF16110C), Color(0xFF6E6053), Color(0xFF6B5D50))
    TextContrast.CRISP -> ContrastTextRamp(Color(0xFF241E18), Color(0xFF0C0906), Color(0xFF5E5145), Color(0xFF594C40))
  }

  ReaderThemePreset.WARM_SEPIA -> when (contrast) {
    TextContrast.SOFT -> ContrastTextRamp(Color(0xFF5B4935), Color(0xFF2F1F0F), Color(0xFF856F56), Color(0xFF7D674F))
    TextContrast.BALANCED -> ContrastTextRamp(Color(0xFF473725), Color(0xFF201307), Color(0xFF745F47), Color(0xFF6C5740))
    TextContrast.CRISP -> ContrastTextRamp(Color(0xFF312416), Color(0xFF140B03), Color(0xFF614D37), Color(0xFF594631))
  }

  ReaderThemePreset.COOL_MIST -> when (contrast) {
    TextContrast.SOFT -> ContrastTextRamp(Color(0xFF3B4A5E), Color(0xFF1A2636), Color(0xFF6B7D94), Color(0xFF63748A))
    TextContrast.BALANCED -> ContrastTextRamp(Color(0xFF293545), Color(0xFF0E1724), Color(0xFF5B6C82), Color(0xFF536378))
    TextContrast.CRISP -> ContrastTextRamp(Color(0xFF192330), Color(0xFF070C14), Color(0xFF4B5B70), Color(0xFF435266))
  }

  ReaderThemePreset.DUSK_LAVENDER -> when (contrast) {
    TextContrast.SOFT -> ContrastTextRamp(Color(0xFF493E57), Color(0xFF241B30), Color(0xFF796D8A), Color(0xFF716582))
    TextContrast.BALANCED -> ContrastTextRamp(Color(0xFF362D42), Color(0xFF181121), Color(0xFF6A5F7A), Color(0xFF625772))
    TextContrast.CRISP -> ContrastTextRamp(Color(0xFF241D2E), Color(0xFF0E0914), Color(0xFF594F69), Color(0xFF514761))
  }

  ReaderThemePreset.DARK_FOREST -> when (contrast) {
    TextContrast.SOFT -> ContrastTextRamp(Color(0xFF899B8E), Color(0xFFC2D1C6), Color(0xFF64776A), Color(0xFF5D7062))
    TextContrast.BALANCED -> ContrastTextRamp(Color(0xFFA4B6A9), Color(0xFFDAE6DD), Color(0xFF75877A), Color(0xFF6F8275))
    TextContrast.CRISP -> ContrastTextRamp(Color(0xFFBED0C3), Color(0xFFEDF5EF), Color(0xFF889B8E), Color(0xFF819487))
  }

  ReaderThemePreset.CHARCOAL_INK -> when (contrast) {
    TextContrast.SOFT -> ContrastTextRamp(Color(0xFF969087), Color(0xFFD1CAC0), Color(0xFF706A62), Color(0xFF69635B))
    TextContrast.BALANCED -> ContrastTextRamp(Color(0xFFB0A99E), Color(0xFFE5DFD5), Color(0xFF827C73), Color(0xFF7A746B))
    TextContrast.CRISP -> ContrastTextRamp(Color(0xFFC9C2B7), Color(0xFFF3EEE6), Color(0xFF948E84), Color(0xFF8E887E))
  }

  ReaderThemePreset.DEEP_ESPRESSO -> when (contrast) {
    TextContrast.SOFT -> ContrastTextRamp(Color(0xFFA18D79), Color(0xFFD9C6B0), Color(0xFF786655), Color(0xFF705F4E))
    TextContrast.BALANCED -> ContrastTextRamp(Color(0xFFBBA690), Color(0xFFEDE0CE), Color(0xFF8B7763), Color(0xFF826F5C))
    TextContrast.CRISP -> ContrastTextRamp(Color(0xFFD1BEA8), Color(0xFFF8EDE0), Color(0xFF9C8873), Color(0xFF94806C))
  }

  ReaderThemePreset.DEEP_MIDNIGHT -> when (contrast) {
    TextContrast.SOFT -> ContrastTextRamp(Color(0xFF8894A6), Color(0xFFC5D0E0), Color(0xFF657184), Color(0xFF5E6A7C))
    TextContrast.BALANCED -> ContrastTextRamp(Color(0xFFA3B0C2), Color(0xFFDFE7F2), Color(0xFF778599), Color(0xFF707D91))
    TextContrast.CRISP -> ContrastTextRamp(Color(0xFFBDC9D9), Color(0xFFF0F4FA), Color(0xFF8A98AD), Color(0xFF8391A6))
  }

  ReaderThemePreset.NIGHT_PLUM -> when (contrast) {
    TextContrast.SOFT -> ContrastTextRamp(Color(0xFF948AA1), Color(0xFFD0C6DC), Color(0xFF70667D), Color(0xFF695F75))
    TextContrast.BALANCED -> ContrastTextRamp(Color(0xFFAEA3BD), Color(0xFFE6DEF0), Color(0xFF837991), Color(0xFF7B718A))
    TextContrast.CRISP -> ContrastTextRamp(Color(0xFFC7BCD6), Color(0xFFF5F0FA), Color(0xFF968CA6), Color(0xFF8E849E))
  }
}

fun buildReaderPalette(
  preset: ReaderThemePreset,
  accent: ThemeAccent = ThemeAccent.DEFAULT,
  oledPureBlack: Boolean = false,
  textContrast: TextContrast = TextContrast.BALANCED,
): ReaderPalette {
  val base = when (preset) {
    ReaderThemePreset.SOFT_SAGE -> ReaderPalette(
      background = Color(0xFFEDF4EB),
      headerBackground = Color(0xFFE0EAD8),
      bodyText = Color(0xFF2A392F),
      activeText = Color(0xFF0F1B13),
      untimedText = Color(0xFF546859),
      activeHighlightFill = Color(0xFFC3DBC1),
      selectedHighlightFill = Color(0xFFA7CBA6),
      selectedBorder = Color(0xFF225B34),
      accent = Color(0xFF225B34),
      mutedText = Color(0xFF4E6254),
      chipContainer = Color(0xFFD8E6D5),
      isLight = true,
    )

    ReaderThemePreset.KINDLE_PAPER -> ReaderPalette(
      background = Color(0xFFFAF6EE),
      headerBackground = Color(0xFFF1E9DA),
      bodyText = Color(0xFF3A3129),
      activeText = Color(0xFF16110C),
      untimedText = Color(0xFF6E6053),
      activeHighlightFill = Color(0xFFE7D8BC),
      selectedHighlightFill = Color(0xFFD8C197),
      selectedBorder = Color(0xFF7A4E24),
      accent = Color(0xFF7A4E24),
      mutedText = Color(0xFF6B5D50),
      chipContainer = Color(0xFFECE3D3),
      isLight = true,
    )

    ReaderThemePreset.WARM_SEPIA -> ReaderPalette(
      background = Color(0xFFF0E4CE),
      headerBackground = Color(0xFFE6D7BC),
      bodyText = Color(0xFF473725),
      activeText = Color(0xFF201307),
      untimedText = Color(0xFF745F47),
      activeHighlightFill = Color(0xFFDDC396),
      selectedHighlightFill = Color(0xFFCFA96F),
      selectedBorder = Color(0xFF6E3E14),
      accent = Color(0xFF6E3E14),
      mutedText = Color(0xFF6C5740),
      chipContainer = Color(0xFFE3D3B4),
      isLight = true,
    )

    ReaderThemePreset.COOL_MIST -> ReaderPalette(
      background = Color(0xFFEFF4FA),
      headerBackground = Color(0xFFE2E9F2),
      bodyText = Color(0xFF293545),
      activeText = Color(0xFF0E1724),
      untimedText = Color(0xFF5B6C82),
      activeHighlightFill = Color(0xFFC7D8EE),
      selectedHighlightFill = Color(0xFFA9C3E3),
      selectedBorder = Color(0xFF2E568C),
      accent = Color(0xFF2E568C),
      mutedText = Color(0xFF536378),
      chipContainer = Color(0xFFD8E2EE),
      isLight = true,
    )

    ReaderThemePreset.DUSK_LAVENDER -> ReaderPalette(
      background = Color(0xFFF3EFF8),
      headerBackground = Color(0xFFE7E1F0),
      bodyText = Color(0xFF362D42),
      activeText = Color(0xFF181121),
      untimedText = Color(0xFF6A5F7A),
      activeHighlightFill = Color(0xFFD6CAE6),
      selectedHighlightFill = Color(0xFFBFAED9),
      selectedBorder = Color(0xFF5C437A),
      accent = Color(0xFF5C437A),
      mutedText = Color(0xFF625772),
      chipContainer = Color(0xFFDFD8EA),
      isLight = true,
    )

    ReaderThemePreset.DARK_FOREST -> ReaderPalette(
      background = Color(0xFF080D0A),
      headerBackground = Color(0xFF0C130E),
      bodyText = Color(0xFFA4B6A9),
      activeText = Color(0xFFDAE6DD),
      untimedText = Color(0xFF75877A),
      activeHighlightFill = Color(0xFF162B1D),
      selectedHighlightFill = Color(0xFF1F3D29),
      selectedBorder = Color(0xFF6CA87C),
      accent = Color(0xFF6CA87C),
      mutedText = Color(0xFF6F8275),
      chipContainer = Color(0xFF152018),
      isLight = false,
    )

    ReaderThemePreset.CHARCOAL_INK -> ReaderPalette(
      background = Color(0xFF0B0B0A),
      headerBackground = Color(0xFF121110),
      bodyText = Color(0xFFB0A99E),
      activeText = Color(0xFFE5DFD5),
      untimedText = Color(0xFF827C73),
      activeHighlightFill = Color(0xFF262019),
      selectedHighlightFill = Color(0xFF362D22),
      selectedBorder = Color(0xFFC49B6E),
      accent = Color(0xFFC49B6E),
      mutedText = Color(0xFF7A746B),
      chipContainer = Color(0xFF1C1B18),
      isLight = false,
    )

    ReaderThemePreset.DEEP_ESPRESSO -> ReaderPalette(
      background = Color(0xFF0D0A08),
      headerBackground = Color(0xFF14100C),
      bodyText = Color(0xFFBBA690),
      activeText = Color(0xFFEDE0CE),
      untimedText = Color(0xFF8B7763),
      activeHighlightFill = Color(0xFF2D1F13),
      selectedHighlightFill = Color(0xFF3E2B1A),
      selectedBorder = Color(0xFFC88D55),
      accent = Color(0xFFC88D55),
      mutedText = Color(0xFF826F5C),
      chipContainer = Color(0xFF201812),
      isLight = false,
    )

    ReaderThemePreset.DEEP_MIDNIGHT -> ReaderPalette(
      background = Color(0xFF070A10),
      headerBackground = Color(0xFF0C111A),
      bodyText = Color(0xFFA3B0C2),
      activeText = Color(0xFFDFE7F2),
      untimedText = Color(0xFF778599),
      activeHighlightFill = Color(0xFF15243D),
      selectedHighlightFill = Color(0xFF1F3457),
      selectedBorder = Color(0xFF789DD6),
      accent = Color(0xFF789DD6),
      mutedText = Color(0xFF707D91),
      chipContainer = Color(0xFF141C2B),
      isLight = false,
    )

    ReaderThemePreset.NIGHT_PLUM -> ReaderPalette(
      background = Color(0xFF0B080F),
      headerBackground = Color(0xFF120E18),
      bodyText = Color(0xFFAEA3BD),
      activeText = Color(0xFFE6DEF0),
      untimedText = Color(0xFF837991),
      activeHighlightFill = Color(0xFF241A33),
      selectedHighlightFill = Color(0xFF322447),
      selectedBorder = Color(0xFFA88AC7),
      accent = Color(0xFFA88AC7),
      mutedText = Color(0xFF7B718A),
      chipContainer = Color(0xFF1C1626),
      isLight = false,
    )
  }

  val ramp = contrastRampFor(preset, textContrast)
  val isOled = !preset.isLight && oledPureBlack
  val accentColor = (if (preset.isLight) accent.lightPrimary else accent.darkPrimary) ?: base.accent
  val highlightFill = (if (preset.isLight) accent.lightHighlight else accent.darkHighlight) ?: base.activeHighlightFill
  val selectedFill = (if (preset.isLight) accent.lightSelectedHighlight else accent.darkSelectedHighlight) ?: base.selectedHighlightFill

  return base.copy(
    background = if (isOled) Color.Black else base.background,
    headerBackground = if (isOled) Color(0xFF050606) else base.headerBackground,
    chipContainer = if (isOled) Color(0xFF0E1010) else base.chipContainer,
    bodyText = ramp.body,
    activeText = ramp.active,
    untimedText = ramp.untimed,
    mutedText = ramp.muted,
    accent = accentColor,
    selectedBorder = accentColor,
    activeHighlightFill = highlightFill,
    selectedHighlightFill = selectedFill,
  )
}

@Composable
fun readerPaletteFor(
  preset: ReaderThemePreset,
  scheme: ColorScheme,
  appearance: ThemeAppearance = LocalThemeAppearance.current,
): ReaderPalette = buildReaderPalette(
  preset = preset,
  accent = appearance.accent,
  oledPureBlack = appearance.oledPureBlack,
  textContrast = appearance.textContrast,
)
