package com.example.audiotorrent.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun ThemeCustomizationSection(
  appearance: ThemeAppearance,
  onModeChange: (ThemeMode) -> Unit,
  onSelectLightTheme: (ReaderThemePreset) -> Unit,
  onSelectDarkTheme: (ReaderThemePreset) -> Unit,
  onAccentChange: (ThemeAccent) -> Unit,
  onOledChange: (Boolean) -> Unit,
  onContrastChange: (TextContrast) -> Unit,
  onResetCustomizations: () -> Unit,
  compactPresets: Boolean = false,
) {
  val systemDark = isSystemInDarkTheme()
  val activePreset = appearance.resolvePreset(systemDark)
  val isCurrentlyDark = !activePreset.isLight

  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    // Mode selector: System / Light / Dark
    Text("Mode", style = MaterialTheme.typography.labelLarge)
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      ThemeMode.entries.forEach { mode ->
        val selected = appearance.mode == mode
        FilterChip(
          selected = selected,
          onClick = { onModeChange(mode) },
          label = { Text(mode.label) },
          modifier = Modifier.weight(1f),
        )
      }
    }
    Text(
      text = when (appearance.mode) {
        ThemeMode.SYSTEM -> "Follows Android theme · ${appearance.lightTheme.label} (day) / ${appearance.darkTheme.label} (night)"
        ThemeMode.LIGHT -> "Using ${appearance.lightTheme.label} · Night pair: ${appearance.darkTheme.label}"
        ThemeMode.DARK -> "Using ${appearance.darkTheme.label} · Day pair: ${appearance.lightTheme.label}"
      },
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    // Dark Themes section
    Text("Dark themes", style = MaterialTheme.typography.labelLarge)
    if (compactPresets) {
      PresetChipRow(
        presets = ReaderThemePreset.darkPresets,
        selectedPreset = appearance.darkTheme,
        isActiveGroup = isCurrentlyDark || appearance.mode == ThemeMode.SYSTEM,
        appearance = appearance,
        onSelect = onSelectDarkTheme,
      )
    } else {
      PresetCardList(
        presets = ReaderThemePreset.darkPresets,
        selectedPreset = appearance.darkTheme,
        isActiveGroup = isCurrentlyDark || appearance.mode == ThemeMode.SYSTEM,
        appearance = appearance,
        onSelect = onSelectDarkTheme,
      )
    }

    Spacer(Modifier.height(2.dp))

    // Light Themes section
    Text("Light themes", style = MaterialTheme.typography.labelLarge)
    if (compactPresets) {
      PresetChipRow(
        presets = ReaderThemePreset.lightPresets,
        selectedPreset = appearance.lightTheme,
        isActiveGroup = !isCurrentlyDark || appearance.mode == ThemeMode.SYSTEM,
        appearance = appearance,
        onSelect = onSelectLightTheme,
      )
    } else {
      PresetCardList(
        presets = ReaderThemePreset.lightPresets,
        selectedPreset = appearance.lightTheme,
        isActiveGroup = !isCurrentlyDark || appearance.mode == ThemeMode.SYSTEM,
        appearance = appearance,
        onSelect = onSelectLightTheme,
      )
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    // Customize header + Reset
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text("Customize", style = MaterialTheme.typography.labelLarge)
      val hasCustomizations = appearance.accent != ThemeAccent.DEFAULT ||
        appearance.oledPureBlack ||
        appearance.textContrast != TextContrast.BALANCED
      if (hasCustomizations) {
        TextButton(onClick = onResetCustomizations) {
          Text("Reset", style = MaterialTheme.typography.labelMedium)
        }
      }
    }

    // Accent color swatches
    Text("Accent color", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      ThemeAccent.entries.forEach { accent ->
        val swatch = if (accent == ThemeAccent.DEFAULT) {
          buildReaderPalette(activePreset).accent
        } else {
          (if (activePreset.isLight) accent.lightPrimary else accent.darkPrimary)
            ?: MaterialTheme.colorScheme.primary
        }
        FilterChip(
          selected = appearance.accent == accent,
          onClick = { onAccentChange(accent) },
          leadingIcon = {
            Box(
              Modifier
                .size(12.dp)
                .clip(CircleShape)
                .background(swatch)
            )
          },
          label = { Text(accent.label) },
        )
      }
    }

    // Pure Black (OLED) toggle
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(Modifier.weight(1f)) {
        Text("Pure Black (OLED)", style = MaterialTheme.typography.bodyMedium)
        Text(
          text = if (isCurrentlyDark) {
            "Drops dark backgrounds to true #000000."
          } else {
            "Applies whenever a dark theme is active."
          },
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Spacer(Modifier.width(12.dp))
      Switch(checked = appearance.oledPureBlack, onCheckedChange = onOledChange)
    }

    // Text contrast / softness
    Text(
      text = "Text contrast · ${appearance.textContrast.summary}",
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      TextContrast.entries.forEach { contrast ->
        FilterChip(
          selected = appearance.textContrast == contrast,
          onClick = { onContrastChange(contrast) },
          label = { Text(contrast.label) },
          modifier = Modifier.weight(1f),
        )
      }
    }
  }
}

@Composable
private fun PresetCardList(
  presets: List<ReaderThemePreset>,
  selectedPreset: ReaderThemePreset,
  isActiveGroup: Boolean,
  appearance: ThemeAppearance,
  onSelect: (ReaderThemePreset) -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    presets.forEach { preset ->
      val previewScheme = appColorSchemeFor(
        preset = preset,
        accent = appearance.accent,
        oledPureBlack = appearance.oledPureBlack,
        textContrast = appearance.textContrast,
      )
      val selected = preset == selectedPreset && isActiveGroup
      val isSavedPairChoice = preset == selectedPreset && !isActiveGroup
      Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
          if (selected) 1.25.dp else 0.75.dp,
          when {
            selected -> MaterialTheme.colorScheme.primary
            isSavedPairChoice -> MaterialTheme.colorScheme.outline
            else -> MaterialTheme.colorScheme.outlineVariant
          },
        ),
        modifier = Modifier
          .fillMaxWidth()
          .clip(RoundedCornerShape(12.dp))
          .clickable { onSelect(preset) },
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(
            modifier = Modifier
              .size(28.dp)
              .clip(CircleShape)
              .background(previewScheme.background)
              .border(2.dp, previewScheme.primary, CircleShape),
            contentAlignment = Alignment.Center,
          ) {
            Box(
              Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(previewScheme.primary)
            )
          }
          Spacer(Modifier.width(12.dp))
          Column(Modifier.weight(1f)) {
            Text(
              preset.label,
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
              color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            )
            Text(
              preset.tagline,
              style = MaterialTheme.typography.labelSmall,
              color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
            )
          }
          RadioButton(selected = preset == selectedPreset, onClick = { onSelect(preset) })
        }
      }
    }
  }
}

@Composable
private fun PresetChipRow(
  presets: List<ReaderThemePreset>,
  selectedPreset: ReaderThemePreset,
  isActiveGroup: Boolean,
  appearance: ThemeAppearance,
  onSelect: (ReaderThemePreset) -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState()),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    presets.forEach { preset ->
      val p = buildReaderPalette(
        preset = preset,
        accent = appearance.accent,
        oledPureBlack = appearance.oledPureBlack,
        textContrast = appearance.textContrast,
      )
      FilterChip(
        selected = preset == selectedPreset && isActiveGroup,
        onClick = { onSelect(preset) },
        leadingIcon = {
          Box(
            Modifier
              .size(14.dp)
              .clip(CircleShape)
              .background(p.background)
              .border(1.2.dp, p.accent, CircleShape)
          )
        },
        label = { Text(preset.label) },
      )
    }
  }
}
