package com.example.audiotorrent.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.audiotorrent.data.PreviewFile
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.filterPreviewFiles
import com.example.audiotorrent.ui.formatBytes
import com.example.audiotorrent.ui.torrent.TorrentFileActions

/**
 * Prevents leftover fling velocity at the bottom/top of a scrollable list inside Material 3's
 * ModalBottomSheet from leaking into SheetState.settle() (which triggers upward spring overshoot
 * and status-bar WindowInsets oscillation in Material 3 1.4.0), while preserving:
 * - native Android bottom stretch ("jelly") overscroll on drag, and
 * - native swipe-down-to-dismiss when dragging/flinging down from the top of the list.
 */
internal fun createBottomSheetListScrollGuard(): NestedScrollConnection = object : NestedScrollConnection {
  override fun onPostScroll(
    consumed: Offset,
    available: Offset,
    source: NestedScrollSource,
  ): Offset {
    if (source == NestedScrollSource.SideEffect && available.y != 0f) {
      return Offset(0f, available.y)
    }
    return Offset.Zero
  }

  override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = when {
    available.y < 0f -> Velocity(0f, available.y)
    available.y > 0f && consumed.y > 0f -> Velocity(0f, available.y)
    else -> Velocity.Zero
  }
}

/**
 * Reusable pre-add inspection sheet showing the exact files inside a torrent or catalog audiobook
 * before committing it to the user's library.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TorrentPreviewSheet(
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
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val listScrollGuard = remember { createBottomSheetListScrollGuard() }
  var query by remember(preview) { mutableStateOf("") }
  var showNonAudio by remember(preview) { mutableStateOf(preview?.audioFiles?.isEmpty() == true) }

  ModalBottomSheet(
    onDismissRequest = { if (!adding) onDismiss() },
    sheetState = sheetState,
    contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom) },
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 20.dp)
        .padding(bottom = 24.dp)
        .testTag("torrent-preview-sheet"),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      // Header
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val resolvedCover = preview?.coverUrl ?: coverUrl
        if (!resolvedCover.isNullOrBlank()) {
          AsyncImage(
            model = resolvedCover,
            contentDescription = "Cover of $title",
            contentScale = ContentScale.Crop,
            modifier = Modifier
              .size(56.dp, 80.dp)
              .clip(RoundedCornerShape(6.dp)),
          )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
              if (preview.totalBytes > 0L) {
                append(" · ${formatBytes(preview.totalBytes)}")
              }
              if (preview.audioFiles.isNotEmpty() && preview.nonAudioCount > 0) {
                append(" · +${preview.nonAudioCount} other")
              }
            }
            Text(
              text = summary,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.testTag("preview-summary"),
            )
          }
        }
      }

      when {
        loading -> {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
              text = "Fetching file list…",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        error != null -> {
          Surface(
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(14.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
              )
              if (onRetry != null) {
                OutlinedButton(onClick = onRetry) {
                  Text("Retry")
                }
              }
            }
          }
        }

        preview != null -> {
          val baseFiles = remember(preview, showNonAudio) {
            if (showNonAudio) preview.files else preview.audioFiles
          }
          LaunchedEffect(baseFiles.size) {
            if (baseFiles.size <= 10 && query.isNotEmpty()) {
              query = ""
            }
          }
          val filteredFiles = remember(baseFiles, query) {
            filterPreviewFiles(baseFiles, query)
          }

          if (preview.audioFiles.isNotEmpty() && preview.nonAudioCount > 0) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = if (showNonAudio) {
                  "All files (${filteredFiles.size})"
                } else {
                  "Audio files (${filteredFiles.size})"
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              FilterChip(
                selected = showNonAudio,
                onClick = { showNonAudio = !showNonAudio },
                label = { Text("Show other (${preview.nonAudioCount})") },
              )
            }
          } else {
            Text(
              text = if (preview.audioFiles.isNotEmpty()) {
                "Audio files (${filteredFiles.size})"
              } else {
                "Files (${filteredFiles.size})"
              },
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }

          if (baseFiles.size > 10) {
            OutlinedTextField(
              value = query,
              onValueChange = { query = it },
              placeholder = { Text("Filter files…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
              leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
              trailingIcon = {
                if (query.isNotEmpty()) {
                  IconButton(onClick = { query = "" }) {
                    Icon(Icons.Default.Close, contentDescription = "Clear filter")
                  }
                }
              },
              singleLine = true,
              modifier = Modifier.fillMaxWidth(),
            )
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

          if (filteredFiles.isEmpty()) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 20.dp),
              contentAlignment = Alignment.Center,
            ) {
              Text(
                text = when {
                  query.isNotBlank() -> "No files match \"${query.trim()}\"."
                  preview.files.isEmpty() -> "No files found in this torrent."
                  else -> "No audio files found in this torrent."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          } else {
            LazyColumn(
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp)
                .nestedScroll(listScrollGuard)
                .testTag("preview-file-list"),
              contentPadding = PaddingValues(vertical = 4.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              items(filteredFiles, key = { it.index }, contentType = { "preview-file" }) { file ->
                PreviewFileRow(file = file)
              }
            }
          }

          Spacer(Modifier.height(4.dp))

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

          Button(
            onClick = { onAdd(preview) },
            enabled = !adding && preview.files.isNotEmpty(),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("preview-add-button"),
          ) {
            if (adding) {
              CircularProgressIndicator(
                modifier = Modifier
                  .size(18.dp)
                  .padding(end = 6.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary,
              )
              Text("Adding…")
            } else {
              Text("Add to Library")
            }
          }
        }
      }

      TextButton(
        onClick = onDismiss,
        enabled = !adding,
        modifier = Modifier.align(Alignment.End),
      ) {
        Text("Cancel")
      }
    }
  }
}

private val PreviewRowShape = RoundedCornerShape(10.dp)
private val PreviewDirShape = RoundedCornerShape(4.dp)

@Composable
private fun PreviewFileRow(file: PreviewFile) {
  val colors = MaterialTheme.colorScheme
  Surface(
    shape = PreviewRowShape,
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
        imageVector = TorrentFileActions.iconForKind(file.fileKind),
        contentDescription = null,
        tint = if (file.isAudio) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.75f),
        modifier = Modifier.size(18.dp),
      )
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (file.directory.isNotBlank()) {
          Text(
            text = file.directory,
            modifier = Modifier
              .background(colors.secondaryContainer, PreviewDirShape)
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
        Text(
          text = meta,
          style = MaterialTheme.typography.labelSmall,
          color = colors.onSurfaceVariant,
        )
      }
    }
  }
}
