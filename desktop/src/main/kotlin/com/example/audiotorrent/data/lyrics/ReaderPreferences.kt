package com.example.audiotorrent.data.lyrics

import com.example.audiotorrent.data.backup.BackupPreferencesRecord
import com.example.audiotorrent.desktop.PortableJsonPrefs
import com.example.audiotorrent.theme.ReaderFontFamily
import com.example.audiotorrent.theme.ReaderLineSpacing
import com.example.audiotorrent.theme.ReaderThemePreset
import com.example.audiotorrent.theme.TextContrast
import com.example.audiotorrent.theme.ThemeAccent
import com.example.audiotorrent.theme.ThemeAppearance
import com.example.audiotorrent.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SyncMode(
  val label: String,
  val summary: String,
  val targetAheadMs: Long?,
  val resumeAheadMs: Long?,
  val fixedWindows: Int?,
  val lookaheadCooldownMs: Long,
) {
  PLAYHEAD_ONLY(
    label = "Playhead (+1 min)",
    summary = "Syncs 1 min ahead while playing; waits until 40s remains before refilling. Rests when paused.",
    targetAheadMs = 60_000L,
    resumeAheadMs = 40_000L,
    fixedWindows = 3,
    lookaheadCooldownMs = 350L,
  ),
  BALANCED(
    label = "Balanced (5m / 3m)",
    summary = "Syncs 5 min ahead while reading or paused, then rests until 3 min remain.",
    targetAheadMs = 300_000L,
    resumeAheadMs = 180_000L,
    fixedWindows = 15,
    lookaheadCooldownMs = 1_200L,
  ),
  EXTENDED(
    label = "Extended (15m / 10m)",
    summary = "Syncs 15 min ahead while reading or paused, then rests until 10 min remain.",
    targetAheadMs = 900_000L,
    resumeAheadMs = 600_000L,
    fixedWindows = 45,
    lookaheadCooldownMs = 1_800L,
  ),
  FULL_TRACK(
    label = "Full track",
    summary = "Pre-syncs the entire active track even while paused or on Cover.",
    targetAheadMs = null,
    resumeAheadMs = null,
    fixedWindows = null,
    lookaheadCooldownMs = 2_000L,
  );

  fun horizonWindows(baseMs: Long, durationMs: Long): Int {
    if (durationMs <= baseMs) return 0
    val remaining = ((durationMs - baseMs - 1L) / 20_000L + 1).toInt().coerceAtLeast(1)
    return fixedWindows?.coerceAtMost(remaining) ?: remaining
  }

  fun horizonEndMs(positionMs: Long, durationMs: Long): Long {
    if (durationMs <= 0L) return 0L
    val cap = targetAheadMs ?: return durationMs
    val rawEnd = positionMs.coerceAtLeast(0L) + cap
    val aligned = ((rawEnd + 15_999L) / 20_000L) * 20_000L
    return minOf(durationMs, aligned)
  }

  companion object {
    fun fromPersisted(raw: String?): SyncMode = when (raw) {
      "CHARGING_FULL" -> FULL_TRACK
      else -> entries.firstOrNull { it.name == raw } ?: BALANCED
    }
  }
}

enum class SpeechModelTier(
  val label: String,
  val modelTag: String,
  val fileName: String,
  val approximateMb: Int,
  val exactBytes: Long,
  val sha256: String,
  val url: String,
  val summary: String,
) {
  FAST(
    label = "Fast (Real-Time)",
    modelTag = "tiny.en-q8_0",
    fileName = "ggml-tiny.en-q8_0.bin",
    approximateMb = 44,
    exactBytes = 43_550_795L,
    sha256 = "5bc2b3860aa151a4c6e7bb095e1fcce7cf12c7b020ca08dcec0c6d018bb7dd94",
    url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en-q8_0.bin",
    summary = "Pre-bundled · Fastest sync, ideal for older PCs or high playback speeds (44 MB).",
  ),
  ACCURATE(
    label = "Accurate (Balanced)",
    modelTag = "base.en-q8_0",
    fileName = "ggml-base.en-q8_0.bin",
    approximateMb = 82,
    exactBytes = 81_781_811L,
    sha256 = "a4d4a0768075e13cfd7e19df3ae2dbc4a68d37d36a7dad45e8410c9a34f8c87e",
    url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en-q8_0.bin",
    summary = "Pre-bundled · Great balance of speed and accuracy for desktop CPUs (82 MB).",
  ),
  HIGH(
    label = "High Accuracy (Desktop)",
    modelTag = "small.en-q5_1",
    fileName = "ggml-small.en-q5_1.bin",
    approximateMb = 190,
    exactBytes = 190_098_681L,
    sha256 = "bfdff4894dcb76bbf647d56263ea2a96645423f1669176f4844a1bf8e478ad30",
    url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.en-q5_1.bin",
    summary = "Pre-bundled · Best punctuation and hard-accent transcription on modern PCs (190 MB).",
  );

  companion object {
    fun fromPersisted(raw: String?): SpeechModelTier = entries.firstOrNull { it.name == raw } ?: ACCURATE
  }
}

enum class DesktopPlayerMode(val label: String) {
  SPLIT("Split"),
  FOCUS_READER("Focus Reader"),
  COVER("Cover");

  companion object {
    fun fromPersisted(raw: String?): DesktopPlayerMode =
      entries.firstOrNull { it.name == raw } ?: SPLIT
  }
}

enum class ReaderColumnWidth(val label: String, val maxWidthDp: Int?) {
  NARROW("Narrow", 580),
  MEDIUM("Medium", 700),
  WIDE("Wide", 880),
  FULL("Full", null);

  companion object {
    fun fromPersisted(raw: String?): ReaderColumnWidth =
      entries.firstOrNull { it.name == raw } ?: FULL
  }
}

/** Portable app-wide reading, theme, and sync preferences backed by `data/prefs/readalong_reader.json`. */
class ReaderPreferences {
  private val preferences = PortableJsonPrefs("readalong_reader")
  private val size = MutableStateFlow(normalize(preferences.getInt("text_size_sp", DEFAULT_SIZE)))
  val textSize = size.asStateFlow()

  private val appearanceState = MutableStateFlow(loadInitialAppearance())
  val themeAppearance = appearanceState.asStateFlow()

  private val themeState = MutableStateFlow(appearanceState.value.resolvePreset(systemDark = false))
  val readerTheme = themeState.asStateFlow()

  private fun loadInitialAppearance(): ThemeAppearance {
    val legacyRaw = preferences.getString("reader_theme", null)
    val savedModeRaw = preferences.getString("theme_mode", null)
    val accent = ThemeAccent.fromPersisted(preferences.getString("theme_accent", null))
    val contrast = TextContrast.fromPersisted(preferences.getString("text_contrast", null))
    if (savedModeRaw == null && legacyRaw != null) {
      val migrated = ReaderThemePreset.fromPersisted(legacyRaw, ReaderThemePreset.SOFT_SAGE)
      return ThemeAppearance(
        mode = if (migrated.isLight) ThemeMode.LIGHT else ThemeMode.DARK,
        lightTheme = if (migrated.isLight) migrated else migrated.pairedPreset(),
        darkTheme = if (!migrated.isLight) migrated else migrated.pairedPreset(),
        accent = accent,
        oledPureBlack = legacyRaw == "OLED_MIDNIGHT" || preferences.getBoolean("oled_pure_black", false),
        textContrast = contrast,
      )
    }
    val mode = ThemeMode.fromPersisted(savedModeRaw)
    val light = ReaderThemePreset.fromPersisted(preferences.getString("light_theme", null), ReaderThemePreset.SOFT_SAGE)
      .let { if (it.isLight) it else ReaderThemePreset.SOFT_SAGE }
    val dark = ReaderThemePreset.fromPersisted(preferences.getString("dark_theme", null), ReaderThemePreset.DARK_FOREST)
      .let { if (!it.isLight) it else ReaderThemePreset.DARK_FOREST }
    val oled = preferences.getBoolean("oled_pure_black", false)
    return ThemeAppearance(
      mode = mode,
      lightTheme = light,
      darkTheme = dark,
      accent = accent,
      oledPureBlack = oled,
      textContrast = contrast,
    )
  }

  private fun persistAppearance(next: ThemeAppearance) {
    appearanceState.value = next
    val resolved = next.resolvePreset(systemDark = false)
    themeState.value = resolved
    preferences.edit {
      putString("theme_mode", next.mode.name)
      putString("light_theme", next.lightTheme.name)
      putString("dark_theme", next.darkTheme.name)
      putString("theme_accent", next.accent.name)
      putBoolean("oled_pure_black", next.oledPureBlack)
      putString("text_contrast", next.textContrast.name)
      putString("reader_theme", resolved.name)
    }
  }

  private val fontState = MutableStateFlow(enumOrDefault(preferences.getString("reader_font", null), ReaderFontFamily.SANS))
  val fontFamily = fontState.asStateFlow()

  private val spacingState = MutableStateFlow(enumOrDefault(preferences.getString("reader_spacing", null), ReaderLineSpacing.COMFORTABLE))
  val lineSpacing = spacingState.asStateFlow()

  private val syncModeState = MutableStateFlow(SyncMode.fromPersisted(preferences.getString("sync_mode", null)))
  val syncMode = syncModeState.asStateFlow()

  private val speechModelTierState = MutableStateFlow(SpeechModelTier.fromPersisted(preferences.getString("speech_model_tier", null)))
  val speechModelTier = speechModelTierState.asStateFlow()

  private val playerModeState = MutableStateFlow(DesktopPlayerMode.fromPersisted(preferences.getString("desktop_player_mode", null)))
  val playerMode = playerModeState.asStateFlow()

  private val columnWidthState = MutableStateFlow(ReaderColumnWidth.fromPersisted(preferences.getString("reader_column_width", null)))
  val columnWidth = columnWidthState.asStateFlow()

  fun setTextSize(value: Int) {
    val next = normalize(value)
    size.value = next
    preferences.edit { putInt("text_size_sp", next) }
  }

  fun setThemeMode(mode: ThemeMode) = persistAppearance(appearanceState.value.copy(mode = mode))

  fun setLightTheme(preset: ReaderThemePreset) {
    if (!preset.isLight) return
    val cur = appearanceState.value
    persistAppearance(if (cur.mode == ThemeMode.DARK) cur.copy(mode = ThemeMode.LIGHT, lightTheme = preset) else cur.copy(lightTheme = preset))
  }

  fun setDarkTheme(preset: ReaderThemePreset) {
    if (preset.isLight) return
    val cur = appearanceState.value
    persistAppearance(if (cur.mode == ThemeMode.LIGHT) cur.copy(mode = ThemeMode.DARK, darkTheme = preset) else cur.copy(darkTheme = preset))
  }

  fun setThemeAccent(accent: ThemeAccent) = persistAppearance(appearanceState.value.copy(accent = accent))
  fun setOledPureBlack(enabled: Boolean) = persistAppearance(appearanceState.value.copy(oledPureBlack = enabled))
  fun setTextContrast(contrast: TextContrast) = persistAppearance(appearanceState.value.copy(textContrast = contrast))

  fun resetThemeCustomizations() = persistAppearance(
    appearanceState.value.copy(accent = ThemeAccent.DEFAULT, oledPureBlack = false, textContrast = TextContrast.BALANCED)
  )

  fun setFontFamily(family: ReaderFontFamily) {
    fontState.value = family
    preferences.edit { putString("reader_font", family.name) }
  }

  fun setLineSpacing(spacing: ReaderLineSpacing) {
    spacingState.value = spacing
    preferences.edit { putString("reader_spacing", spacing.name) }
  }

  fun setSyncMode(mode: SyncMode) {
    syncModeState.value = mode
    preferences.edit { putString("sync_mode", mode.name) }
  }

  fun setSpeechModelTier(tier: SpeechModelTier) {
    speechModelTierState.value = tier
    preferences.edit { putString("speech_model_tier", tier.name) }
  }

  fun setPlayerMode(mode: DesktopPlayerMode) {
    playerModeState.value = mode
    preferences.edit { putString("desktop_player_mode", mode.name) }
  }

  fun setColumnWidth(width: ReaderColumnWidth) {
    columnWidthState.value = width
    preferences.edit { putString("reader_column_width", width.name) }
  }

  fun toBackupRecord(homeDiscoverySource: String): BackupPreferencesRecord {
    val appearance = appearanceState.value
    return BackupPreferencesRecord(
      textSizeSp = size.value,
      themeMode = appearance.mode.name,
      lightTheme = appearance.lightTheme.name,
      darkTheme = appearance.darkTheme.name,
      themeAccent = appearance.accent.name,
      oledPureBlack = appearance.oledPureBlack,
      textContrast = appearance.textContrast.name,
      fontFamily = fontState.value.name,
      lineSpacing = spacingState.value.name,
      keepScreenOn = null,
      syncMode = syncModeState.value.name,
      speechModelTier = speechModelTierState.value.name,
      homeDiscoverySource = homeDiscoverySource,
    )
  }

  fun applyBackupRecord(record: BackupPreferencesRecord) {
    record.textSizeSp?.let(::setTextSize)
    val cur = appearanceState.value
    val nextMode = record.themeMode?.let { raw -> ThemeMode.entries.firstOrNull { it.name == raw } } ?: cur.mode
    val nextLight = record.lightTheme?.let { raw -> ReaderThemePreset.entries.firstOrNull { it.name == raw && it.isLight } } ?: cur.lightTheme
    val nextDark = record.darkTheme?.let { raw -> ReaderThemePreset.entries.firstOrNull { it.name == raw && !it.isLight } } ?: cur.darkTheme
    val nextAccent = record.themeAccent?.let { raw -> ThemeAccent.entries.firstOrNull { it.name == raw } } ?: cur.accent
    val nextOled = record.oledPureBlack ?: cur.oledPureBlack
    val nextContrast = record.textContrast?.let { raw -> TextContrast.entries.firstOrNull { it.name == raw } } ?: cur.textContrast
    persistAppearance(
      ThemeAppearance(
        mode = nextMode,
        lightTheme = nextLight,
        darkTheme = nextDark,
        accent = nextAccent,
        oledPureBlack = nextOled,
        textContrast = nextContrast,
      )
    )
    record.fontFamily?.let { raw -> ReaderFontFamily.entries.firstOrNull { it.name == raw }?.let(::setFontFamily) }
    record.lineSpacing?.let { raw -> ReaderLineSpacing.entries.firstOrNull { it.name == raw }?.let(::setLineSpacing) }
    record.syncMode?.let { setSyncMode(SyncMode.fromPersisted(it)) }
    record.speechModelTier?.let { raw ->
      SpeechModelTier.entries.firstOrNull { it.name == raw }?.let(::setSpeechModelTier)
    }
  }

  private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T =
    raw?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default

  companion object {
    const val DEFAULT_SIZE = 18
    fun normalize(value: Int): Int = (value.coerceIn(14, 26) / 2) * 2
  }
}
