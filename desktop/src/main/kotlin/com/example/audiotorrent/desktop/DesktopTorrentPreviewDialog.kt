package com.example.audiotorrent.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.audiotorrent.data.PreviewFile
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.filterPreviewFiles
import com.example.audiotorrent.ui.formatBytes

/**
 * Desktop pre-add inspection dialog showing the exact files inside a torrent or catalog audiobook
 * before adding it to the user's library.
 */
@Composable
fun DesktopTorrentPreviewDialog(
  title: String,
  sourceLabel: String,
  coverUrl: String? = null,
  preview: TorrentPreview?,
  loading: Boolean,
  error: String?,
  adding: Boolean,
  onAdd: (TorrentPreview) -> Unit,
  onRetry: (() -> Unit)? = null,
  onDismiss: () -> Unit,
  addError: String? = null,
) {
  var query by remember(preview) { mutableStateOf("") }
  var showNonAudio by remember(preview) { mutableStateOf(preview?.audioFiles?.isEmpty() == true) }

  AlertDialog(
    onDismissRequest = { if (!adding) onDismiss() },
    title = {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val resolvedCover = preview?.coverUrl ?: coverUrl
        if (!resolvedCover.isNullOrBlank()) {
          DesktopAsyncImage(
            source = resolvedCover,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(48.dp, 68.dp).clip(RoundedCornerShape(6.dp)),
          )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = preview?.title ?: title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = preview?.sourceLabel ?: sourceLabel,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
          )
          if (preview != null) {
            val summary = buildString {
              append(preview.formatSummary)
              if (preview.totalBytes > 0L) append(" · ${formatBytes(preview.totalBytes)}")
              if (preview.audioFiles.isNotEmpty() && preview.nonAudioCount > 0) {
                append(" · +${preview.nonAudioCount} other")
              }
            }
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
    },
    text = {
      Column(Modifier.widthIn(min = 520.dp, max = 660.dp).heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
          loading -> {
            Column(
              modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              LinearProgressIndicator(Modifier.fillMaxWidth())
              Text("Fetching file list…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
          }
          error != null -> {
            Surface(
              color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                if (onRetry != null) {
                  OutlinedButton(onClick = onRetry) { Text("Retry") }
                }
              }
            }
          }
          preview != null -> {
            val baseFiles = remember(preview, showNonAudio) {
              if (showNonAudio) preview.files else preview.audioFiles
            }
            LaunchedEffect(baseFiles.size) {
              if (baseFiles.size <= 10 && query.isNotEmpty()) query = ""
            }
            val filteredFiles = remember(baseFiles, query) { filterPreviewFiles(baseFiles, query) }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = when {
                  preview.audioFiles.isEmpty() -> "Files (${filteredFiles.size})"
                  showNonAudio -> "All files (${filteredFiles.size})"
                  else -> "Audio files (${filteredFiles.size})"
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              if (preview.audioFiles.isNotEmpty() && preview.nonAudioCount > 0) {
                FilterChip(
                  selected = showNonAudio,
                  onClick = { showNonAudio = !showNonAudio },
                  label = { Text("Show other (${preview.nonAudioCount})") },
                )
              }
            }

            if (baseFiles.size > 10) {
              OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Filter files…") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                  if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear filter") }
                  }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().trackDesktopTextInputFocus(),
              )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            if (filteredFiles.isEmpty()) {
              Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                Text(
                  text = if (query.isNotBlank()) "No files match \"${query.trim()}\"." else "No files found in this torrent.",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            } else {
              LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                items(filteredFiles, key = { it.index }) { file ->
                  DesktopPreviewFileRow(file = file)
                }
              }
            }

            if (!addError.isNullOrBlank()) {
              Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = addError,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
              }
            }
          }
        }
      }
    },
    confirmButton = {
      if (preview != null && error == null && !loading) {
        Button(
          onClick = { onAdd(preview) },
          enabled = !adding && preview.files.isNotEmpty(),
        ) {
          if (adding) {
            CircularProgressIndicator(Modifier.size(16.dp).padding(end = 6.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            Text("Adding…")
          } else {
            Text("Add to Library")
          }
        }
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !adding) { Text("Cancel") }
    },
  )
}

private val DesktopPreviewRowShape = RoundedCornerShape(10.dp)
private val DesktopPreviewDirShape = RoundedCornerShape(4.dp)

@Composable
private fun DesktopPreviewFileRow(file: PreviewFile) {
  val colors = MaterialTheme.colorScheme
  Surface(
    shape = DesktopPreviewRowShape,
    color = if (file.isAudio) colors.surfaceContainerLow else colors.surfaceContainerLowest,
    border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = if (file.isAudio) 0.65f else 0.4f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = DesktopTorrentFileActions.iconForKind(file.fileKind),
        contentDescription = null,
        tint = if (file.isAudio) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.75f),
        modifier = Modifier.size(18.dp),
      )
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (file.directory.isNotBlank()) {
          Text(
            text = file.directory,
            modifier = Modifier
              .background(colors.secondaryContainer, DesktopPreviewDirShape)
              .padding(horizontal = 5.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSecondaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Text(
          text = file.name,
          style = MaterialTheme.typography.bodyMedium,
          color = if (file.isAudio) colors.onSurface else colors.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        val meta = buildString {
          append("#${file.index + 1}")
          if (file.sizeBytes > 0L) append(" · ${formatBytes(file.sizeBytes)}")
          if (!file.isAudio && file.extension.isNotBlank()) append(" · ${file.extension}")
        }
        Text(meta, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
      }
    }
  }
}
