package com.example.audiotorrent.ui.backup

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ImportExport
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.audiotorrent.data.backup.BackupBookSummary
import com.example.audiotorrent.data.backup.BackupConflictStrategy
import com.example.audiotorrent.data.backup.BackupExportOptions
import com.example.audiotorrent.data.backup.BackupExportPreview
import com.example.audiotorrent.data.backup.BackupImportOptions
import com.example.audiotorrent.data.backup.BackupInspectResult
import com.example.audiotorrent.data.backup.BackupSection
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val BOOK_SCOPED_SECTIONS = BackupSection.entries.filter { it.isBookScoped }
private val APP_WIDE_SECTIONS = BackupSection.entries.filter { !it.isBookScoped }

@Composable
fun BackupHubDialog(
  busy: Boolean,
  statusMessage: String?,
  error: String?,
  onExportClick: () -> Unit,
  onImportClick: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = { if (!busy) onDismiss() },
    icon = { Icon(Icons.Default.ImportExport, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
    title = { Text("Export / Import") },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(
          "Move or merge your library across Android and Windows using .atbackup files. Offline audio and Whisper models aren't bundled so backups stay compact.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        BackupActionCard(
          icon = Icons.Default.Upload,
          title = "Export Backup",
          subtitle = "Save selected books, progress, bookmarks, Read-Along & settings to a .atbackup file.",
          enabled = !busy,
          onClick = onExportClick,
        )

        BackupActionCard(
          icon = Icons.Default.Download,
          title = "Import Backup",
          subtitle = "Preview and merge a .atbackup file side by side without wiping your library.",
          enabled = !busy,
          onClick = onImportClick,
        )

        if (busy) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(top = 4.dp),
          ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(
              statusMessage ?: "Working…",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        if (!error.isNullOrBlank()) {
          Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              error,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.padding(10.dp),
            )
          }
        }
      }
    },
    confirmButton = {},
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !busy) { Text("Close") }
    },
  )
}

@Composable
private fun BackupActionCard(
  icon: ImageVector,
  title: String,
  subtitle: String,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(14.dp))
      .clickable(enabled = enabled, onClick = onClick),
  ) {
    Row(
      modifier = Modifier.padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.size(40.dp),
      ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
          Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
      }
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

@Composable
fun BackupExportDialog(
  preview: BackupExportPreview,
  busy: Boolean,
  error: String?,
  onConfirm: (BackupExportOptions) -> Unit,
  onDismiss: () -> Unit,
) {
  var selectedSections by remember(preview) {
    mutableStateOf(
      BackupSection.entries.filter { it.defaultExport && (preview.counts[it] ?: 0) > 0 }.toSet()
    )
  }
  var chooseSpecificBooks by remember(preview) { mutableStateOf(false) }
  var selectedBookHashes by remember(preview) {
    mutableStateOf<Set<String>>(preview.books.map { it.infoHash }.toSet())
  }
  var filterQuery by remember(preview) { mutableStateOf("") }
  var wishlistTouchedManually by remember(preview) { mutableStateOf(false) }

  val filteredBooks = remember(preview.books, filterQuery) {
    val q = filterQuery.trim().lowercase(Locale.ROOT)
    if (q.isEmpty()) preview.books
    else preview.books.filter { it.title.lowercase(Locale.ROOT).contains(q) }
  }

  // Recompute book-scoped counts live whenever the selected book subset changes.
  val activeCounts = remember(preview, chooseSpecificBooks, selectedBookHashes) {
    preview.countsForSelection(if (chooseSpecificBooks) selectedBookHashes else null)
  }

  val effectiveSections = selectedSections.filterTo(LinkedHashSet()) { section ->
    section == BackupSection.PREFERENCES || (activeCounts[section] ?: 0) > 0
  }
  val hasBookScopedSection = effectiveSections.any { it.isBookScoped }
  val needsBookPick = chooseSpecificBooks && preview.books.isNotEmpty() && selectedBookHashes.isEmpty() &&
    selectedSections.any { it.isBookScoped } && effectiveSections.none { !it.isBookScoped }
  val canExport = !busy && effectiveSections.isNotEmpty() &&
    (!chooseSpecificBooks || !hasBookScopedSection || selectedBookHashes.isNotEmpty() || preview.books.isEmpty())

  AlertDialog(
    onDismissRequest = { if (!busy) onDismiss() },
    title = { Text("Export Backup") },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 480.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (preview.books.isNotEmpty()) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
              selected = !chooseSpecificBooks,
              onClick = {
                chooseSpecificBooks = false
                if (!wishlistTouchedManually && (preview.counts[BackupSection.WISHLIST] ?: 0) > 0) {
                  selectedSections = selectedSections + BackupSection.WISHLIST
                }
              },
              label = { Text("All books (${preview.books.size})") },
              enabled = !busy,
            )
            FilterChip(
              selected = chooseSpecificBooks,
              onClick = {
                chooseSpecificBooks = true
                // Specific-book exports exclude app-wide Wishlist by default unless explicitly checked.
                if (!wishlistTouchedManually) {
                  selectedSections = selectedSections - BackupSection.WISHLIST
                }
              },
              label = { Text("Choose specific…") },
              enabled = !busy,
            )
          }
        }

        if (chooseSpecificBooks && preview.books.isNotEmpty()) {
          BookSelectionBox(
            books = preview.books,
            filteredBooks = filteredBooks,
            selectedBookHashes = selectedBookHashes,
            filterQuery = filterQuery,
            busy = busy,
            overlappingHashes = emptySet(),
            showOverlapBadges = false,
            onFilterChange = { filterQuery = it },
            onSelectionChange = { selectedBookHashes = it },
          )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
          if (chooseSpecificBooks) "Book data (for selected books)" else "Book data",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        BOOK_SCOPED_SECTIONS.forEach { section ->
          val count = activeCounts[section] ?: 0
          val enabled = !busy && count > 0
          val checked = section in selectedSections && enabled
          SectionCheckboxRow(
            section = section,
            countLabel = "$count",
            checked = checked,
            enabled = enabled,
            onToggle = { on ->
              selectedSections = if (on) selectedSections + section else selectedSections - section
            },
          )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
          if (chooseSpecificBooks) "App-wide data (optional · not tied to selected books)" else "App-wide data",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        APP_WIDE_SECTIONS.forEach { section ->
          val count = activeCounts[section] ?: 0
          val enabled = !busy && (count > 0 || section == BackupSection.PREFERENCES)
          val checked = section in selectedSections && enabled
          val countLabel = if (section == BackupSection.PREFERENCES) "Theme & sync" else "$count"
          SectionCheckboxRow(
            section = section,
            countLabel = countLabel,
            checked = checked,
            enabled = enabled,
            onToggle = { on ->
              if (section == BackupSection.WISHLIST) wishlistTouchedManually = true
              selectedSections = if (on) selectedSections + section else selectedSections - section
            },
          )
        }

        if (!canExport && !busy) {
          Text(
            if (needsBookPick) "Select at least one book above (or check an app-wide category) to export."
            else "Select at least one non-empty category to export.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        if (busy) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("Building .atbackup archive…", style = MaterialTheme.typography.bodySmall)
          }
        }
        if (!error.isNullOrBlank()) {
          Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
      }
    },
    confirmButton = {
      Button(
        enabled = canExport,
        onClick = {
          onConfirm(
            BackupExportOptions(
              selectedSections = effectiveSections,
              selectedBookHashes = if (chooseSpecificBooks) selectedBookHashes else null,
            )
          )
        },
      ) {
        Text("Export .atbackup")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
    },
  )
}

@Composable
fun BackupImportPreviewDialog(
  inspect: BackupInspectResult,
  busy: Boolean,
  error: String?,
  onConfirm: (BackupImportOptions) -> Unit,
  onDismiss: () -> Unit,
) {
  // App Preferences is ALWAYS unchecked by default on import.
  var selectedSections by remember(inspect) {
    mutableStateOf(
      inspect.availableSections.filter { it.defaultImport }.toSet()
    )
  }
  var strategy by remember(inspect) { mutableStateOf(BackupConflictStrategy.KEEP_MINE) }
  var chooseSpecificBooks by remember(inspect) { mutableStateOf(false) }
  var selectedBookHashes by remember(inspect) {
    mutableStateOf<Set<String>>(inspect.allBooks.map { it.infoHash }.toSet())
  }
  var filterQuery by remember(inspect) { mutableStateOf("") }

  val overlappingHashSet = remember(inspect) {
    inspect.overlappingBooks.mapTo(HashSet()) { it.infoHash }
  }
  val filteredBooks = remember(inspect.allBooks, filterQuery) {
    val q = filterQuery.trim().lowercase(Locale.ROOT)
    if (q.isEmpty()) inspect.allBooks
    else inspect.allBooks.filter { it.title.lowercase(Locale.ROOT).contains(q) }
  }

  val activeNewBooks = remember(inspect, chooseSpecificBooks, selectedBookHashes) {
    if (!chooseSpecificBooks) inspect.newBooks
    else inspect.newBooks.filter { it.infoHash in selectedBookHashes }
  }
  val activeOverlappingBooks = remember(inspect, chooseSpecificBooks, selectedBookHashes) {
    if (!chooseSpecificBooks) inspect.overlappingBooks
    else inspect.overlappingBooks.filter { it.infoHash in selectedBookHashes }
  }
  val activeCounts = remember(inspect, chooseSpecificBooks, selectedBookHashes) {
    inspect.countsForSelection(if (chooseSpecificBooks) selectedBookHashes else null)
  }

  val effectiveSections = selectedSections.filterTo(LinkedHashSet()) { section ->
    if (section == BackupSection.PREFERENCES) true
    else if (chooseSpecificBooks && section.isBookScoped && inspect.hasPerBookStats) (activeCounts[section] ?: 0) > 0
    else section in inspect.availableSections
  }
  val hasBookScopedSection = effectiveSections.any { it.isBookScoped }
  val canImport = !busy && effectiveSections.isNotEmpty() &&
    (!chooseSpecificBooks || !hasBookScopedSection || selectedBookHashes.isNotEmpty() || inspect.allBooks.isEmpty())

  val dateText = remember(inspect.manifest.createdAt) {
    if (inspect.manifest.createdAt > 0L) {
      DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(inspect.manifest.createdAt))
    } else "Unknown date"
  }

  AlertDialog(
    onDismissRequest = { if (!busy) onDismiss() },
    title = { Text("Import Backup Preview") },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 500.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              "From ${inspect.manifest.platform.displayLabel} · v${inspect.manifest.appVersion}",
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.SemiBold,
            )
            Text(
              dateText,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(2.dp))
            Text(
              if (inspect.allBooks.isEmpty()) {
                "App-wide backup (no library books)"
              } else {
                "${activeNewBooks.size} new book${if (activeNewBooks.size == 1) "" else "s"} · " +
                  "${activeOverlappingBooks.size} already in library"
              },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.primary,
              fontWeight = FontWeight.Medium,
            )
          }
        }

        if (inspect.allBooks.size > 1) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
              selected = !chooseSpecificBooks,
              onClick = { chooseSpecificBooks = false },
              label = { Text("All books (${inspect.allBooks.size})") },
              enabled = !busy,
            )
            FilterChip(
              selected = chooseSpecificBooks,
              onClick = { chooseSpecificBooks = true },
              label = { Text("Choose specific…") },
              enabled = !busy,
            )
          }
        }

        if (chooseSpecificBooks && inspect.allBooks.size > 1) {
          BookSelectionBox(
            books = inspect.allBooks,
            filteredBooks = filteredBooks,
            selectedBookHashes = selectedBookHashes,
            filterQuery = filterQuery,
            busy = busy,
            overlappingHashes = overlappingHashSet,
            showOverlapBadges = true,
            onFilterChange = { filterQuery = it },
            onSelectionChange = { selectedBookHashes = it },
          )
        }

        if (activeOverlappingBooks.isNotEmpty()) {
          if (!chooseSpecificBooks) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(
                "Already in your library:",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              val shown = activeOverlappingBooks.take(5)
              shown.forEach { book ->
                Text(
                  "• ${book.title}",
                  style = MaterialTheme.typography.bodySmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              if (activeOverlappingBooks.size > shown.size) {
                Text(
                  "+${activeOverlappingBooks.size - shown.size} more",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }

          Text(
            "When a book already exists:",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BackupConflictStrategy.entries.forEach { option ->
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (strategy == option) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                  width = if (strategy == option) 1.dp else 0.75.dp,
                  color = if (strategy == option) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
                modifier = Modifier
                  .fillMaxWidth()
                  .clip(RoundedCornerShape(10.dp))
                  .clickable(enabled = !busy) { strategy = option },
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  RadioButton(selected = strategy == option, onClick = { strategy = option }, enabled = !busy)
                  Column(Modifier.weight(1f)) {
                    Text(option.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(option.description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                  }
                }
              }
            }
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
          "Categories to import",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        BackupSection.entries.filter { it in inspect.availableSections }.forEach { section ->
          val count = activeCounts[section] ?: 0
          val sectionEnabled = !busy && (
            section == BackupSection.PREFERENCES ||
              !chooseSpecificBooks ||
              !section.isBookScoped ||
              !inspect.hasPerBookStats ||
              count > 0
            )
          val label = when {
            section == BackupSection.PREFERENCES -> "Off by default"
            count > 0 -> "$count"
            else -> "0"
          }
          SectionCheckboxRow(
            section = section,
            countLabel = label,
            checked = section in selectedSections && sectionEnabled,
            enabled = sectionEnabled,
            note = if (section == BackupSection.PREFERENCES) "Unchecked so your current theme & settings stay untouched." else null,
            onToggle = { on ->
              selectedSections = if (on) selectedSections + section else selectedSections - section
            },
          )
        }

        if (activeNewBooks.isNotEmpty() &&
          BackupSection.LIBRARY !in effectiveSections &&
          effectiveSections.any { it.isBookScoped }
        ) {
          Text(
            "Library & Sources is unchecked — progress, bookmarks, and Read-Along will only merge for books already in your library.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        if (BackupSection.LIBRARY in effectiveSections && activeNewBooks.isNotEmpty()) {
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
              Text(
                "New books are added ready to stream — nothing downloads automatically.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
            }
          }
        }

        if (inspect.warnings.isNotEmpty()) {
          Text(
            inspect.warnings.joinToString("\n"),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
          )
        }

        if (busy) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("Importing & merging safely…", style = MaterialTheme.typography.bodySmall)
          }
        }
        if (!error.isNullOrBlank()) {
          Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
      }
    },
    confirmButton = {
      Button(
        enabled = canImport,
        onClick = {
          onConfirm(
            BackupImportOptions(
              selectedSections = effectiveSections,
              conflictStrategy = strategy,
              selectedBookHashes = if (chooseSpecificBooks) selectedBookHashes else null,
            )
          )
        },
      ) {
        Text("Import & Merge")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
    },
  )
}

@Composable
private fun BookSelectionBox(
  books: List<BackupBookSummary>,
  filteredBooks: List<BackupBookSummary>,
  selectedBookHashes: Set<String>,
  filterQuery: String,
  busy: Boolean,
  overlappingHashes: Set<String>,
  showOverlapBadges: Boolean,
  onFilterChange: (String) -> Unit,
  onSelectionChange: (Set<String>) -> Unit,
) {
  val isFiltered = filterQuery.isNotBlank()
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      if (books.size > 5) {
        OutlinedTextField(
          value = filterQuery,
          onValueChange = onFilterChange,
          singleLine = true,
          placeholder = { Text("Filter books…") },
          leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
          modifier = Modifier.fillMaxWidth(),
        )
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          "${selectedBookHashes.size} of ${books.size} selected",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          TextButton(
            onClick = {
              val target = if (isFiltered) filteredBooks.map { it.infoHash } else books.map { it.infoHash }
              onSelectionChange(selectedBookHashes + target)
            },
            enabled = !busy,
          ) {
            Text(if (isFiltered) "Select shown" else "All")
          }
          TextButton(
            onClick = {
              val target = if (isFiltered) filteredBooks.mapTo(HashSet()) { it.infoHash } else selectedBookHashes
              onSelectionChange(selectedBookHashes - target)
            },
            enabled = !busy,
          ) {
            Text(if (isFiltered) "Clear shown" else "Clear")
          }
        }
      }
      if (filteredBooks.isEmpty()) {
        Text(
          "No books match \"$filterQuery\".",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(vertical = 6.dp),
        )
      } else {
        // Rendered flat inside the dialog's single outer scroll container (no nested verticalScroll trap).
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          filteredBooks.forEach { book ->
            val checked = book.infoHash in selectedBookHashes
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = !busy) {
                  onSelectionChange(if (checked) selectedBookHashes - book.infoHash else selectedBookHashes + book.infoHash)
                }
                .padding(horizontal = 4.dp, vertical = 2.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Checkbox(
                checked = checked,
                onCheckedChange = { on ->
                  onSelectionChange(if (on) selectedBookHashes + book.infoHash else selectedBookHashes - book.infoHash)
                },
                enabled = !busy,
              )
              Column(Modifier.weight(1f)) {
                Text(
                  book.title,
                  style = MaterialTheme.typography.bodySmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                val tags = buildList {
                  if (showOverlapBadges) {
                    add(if (book.infoHash in overlappingHashes) "In library" else "New")
                  }
                  if (book.isDirectHttp) add("Direct HTTP")
                  if (book.hasReadAlong) add("Read-Along")
                  if (book.hasScript) add("Script")
                }
                if (tags.isNotEmpty()) {
                  Text(
                    tags.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                  )
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
fun BackupResultDialog(
  title: String,
  summaryText: String,
  warnings: List<String> = emptyList(),
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(summaryText, style = MaterialTheme.typography.bodyMedium)
        if (warnings.isNotEmpty()) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
          Text("Notes:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
          warnings.take(8).forEach { w ->
            Text("• $w", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          if (warnings.size > 8) {
            Text(
              "+${warnings.size - 8} more notes",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    },
    confirmButton = {
      Button(onClick = onDismiss) { Text("Done") }
    },
  )
}

@Composable
private fun SectionCheckboxRow(
  section: BackupSection,
  countLabel: String,
  checked: Boolean,
  enabled: Boolean,
  note: String? = null,
  onToggle: (Boolean) -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(8.dp))
      .clickable(enabled = enabled) { onToggle(!checked) }
      .padding(horizontal = 2.dp, vertical = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Checkbox(checked = checked, onCheckedChange = onToggle, enabled = enabled)
    Spacer(Modifier.width(2.dp))
    Column(Modifier.weight(1f)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          section.label,
          style = MaterialTheme.typography.bodyMedium,
          color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
          modifier = Modifier.weight(1f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          countLabel,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.45f),
        )
      }
      Text(
        note ?: section.summary,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.45f),
      )
    }
  }
}
