package com.example.audiotorrent.ui.torrent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.audiotorrent.AppContainer
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.NATURAL_PATH_COMPARATOR
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.filterTorrentFiles
import com.example.audiotorrent.playback.QueueTrack
import com.example.audiotorrent.ui.formatBytes
import com.example.audiotorrent.ui.formatDuration
import com.example.audiotorrent.ui.formatRate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun TorrentScreen(
  container: AppContainer,
  infoHash: String,
  onBack: () -> Unit,
  onPlay: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val torrentFlow = remember(container, infoHash) {
    container.library.map { list -> list.firstOrNull { it.infoHash == infoHash } }.distinctUntilChanged()
  }
  val torrent by torrentFlow.collectAsStateWithLifecycle(
    initialValue = remember(container, infoHash) { container.findBook(infoHash) }
  )
  val playbackState by container.playback.metaState.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()

  LaunchedEffect(infoHash) {
    if (infoHash.startsWith(TorrentUi.DIRECT_HTTP_PREFIX)) {
      withContext(Dispatchers.IO) {
        container.directEngine.refresh()
      }
    }
  }

  var preparing by remember { mutableStateOf<Int?>(null) }
  var deletingFileIndices by remember { mutableStateOf<Set<Int>>(emptySet()) }
  var error by remember { mutableStateOf<String?>(null) }

  TorrentDetailContent(
    infoHash = infoHash,
    torrent = torrent,
    activePlaybackHash = playbackState.infoHash,
    activePlaybackFileIndex = playbackState.fileIndex,
    preparingFileIndex = preparing,
    deletingFileIndices = deletingFileIndices,
    errorMessage = error,
    onDismissError = { error = null },
    onBack = onBack,
    onToggleBookDownload = { wanted -> container.setBookDownloadWanted(infoHash, wanted) },
    onToggleFileDownload = { fileIndex, wanted -> container.setFileDownloadWanted(infoHash, fileIndex, wanted) },
    onPlayFile = { file, fullSortedQueue ->
      val currentTorrent = torrent ?: return@TorrentDetailContent
      scope.launch {
        preparing = file.index
        val queueTracks = fullSortedQueue.map {
          val titleText = it.chapterTitle ?: if (it.directory.isNotBlank()) "${it.directory} - ${it.name}" else it.name
          QueueTrack(
            infoHash = infoHash,
            fileIndex = it.index,
            title = titleText,
            subtitle = currentTorrent.name,
            coverUrl = currentTorrent.coverUrl,
          )
        }
        container.playback.requestPlayback(
          infoHash = infoHash,
          fileIndex = file.index,
          queueOverride = queueTracks,
        )
          .onSuccess { onPlay() }
          .onFailure { error = it.message ?: "Couldn't start playback." }
        preparing = null
      }
    },
    onDeleteLocalFiles = { indices ->
      scope.launch {
        deletingFileIndices = indices
        container.deleteLocalFiles(infoHash, indices)
          .onFailure { error = it.message ?: "Couldn't delete downloaded file." }
        deletingFileIndices = emptySet()
      }
    },
    onRemoveBook = { deleteDiskFiles ->
      scope.launch {
        container.removeBook(infoHash, deleteDiskFiles)
        onBack()
      }
    },
    onToggleFilePlayed = { file, played ->
      container.setFilePlayed(infoHash, file.index, played, file.savedDurationMs)
    },
    modifier = modifier,
  )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TorrentDetailContent(
  infoHash: String,
  torrent: TorrentUi?,
  activePlaybackHash: String?,
  activePlaybackFileIndex: Int,
  preparingFileIndex: Int?,
  deletingFileIndices: Set<Int>,
  errorMessage: String?,
  onDismissError: () -> Unit,
  onBack: () -> Unit,
  onToggleBookDownload: (Boolean) -> Unit,
  onToggleFileDownload: (Int, Boolean) -> Unit,
  onPlayFile: (AudioFile, List<AudioFile>) -> Unit,
  onDeleteLocalFiles: (Set<Int>) -> Unit,
  onRemoveBook: (Boolean) -> Unit,
  onToggleFilePlayed: (AudioFile, Boolean) -> Unit = { _, _ -> },
  modifier: Modifier = Modifier,
) {
  val focusManager = LocalFocusManager.current
  var showRemoveBookDialog by remember(infoHash) { mutableStateOf(false) }
  var deleteDiskFilesOnRemove by remember(infoHash) { mutableStateOf(false) }
  var pendingDeleteFile by remember(infoHash) { mutableStateOf<AudioFile?>(null) }
  var pendingPlayedActionFile by remember(infoHash) { mutableStateOf<AudioFile?>(null) }
  var showClearAllOfflineDialog by remember(infoHash) { mutableStateOf(false) }
  var sortOrder by remember(infoHash) { mutableStateOf(FileSortOrder.TORRENT_ORDER) }
  var playedFilter by rememberSaveable(infoHash) { mutableStateOf(FilePlayedFilter.ALL) }
  var fileQuery by rememberSaveable(infoHash) { mutableStateOf("") }

  val sortedFiles = remember(torrent?.audioFiles, sortOrder) {
    val list = torrent?.audioFiles ?: emptyList()
    when (sortOrder) {
      FileSortOrder.TORRENT_ORDER -> list
      FileSortOrder.NATURAL_PATH -> list.sortedWith(NATURAL_PATH_COMPARATOR)
      FileSortOrder.SIZE_DESC -> list.sortedByDescending { it.size }
    }
  }

  val touchedCount = remember(sortedFiles) { sortedFiles.count { it.isTouched } }
  val playedCount = remember(sortedFiles) { sortedFiles.count { it.isPlayed } }

  LaunchedEffect(touchedCount) {
    if (touchedCount == 0 && playedFilter != FilePlayedFilter.ALL) {
      playedFilter = FilePlayedFilter.ALL
    }
  }

  val filteredFiles = remember(sortedFiles, fileQuery, playedFilter) {
    val byQuery = filterTorrentFiles(sortedFiles, fileQuery)
    when (playedFilter) {
      FilePlayedFilter.ALL -> byQuery
      FilePlayedFilter.UNPLAYED -> byQuery.filter { !it.isTouched }
      FilePlayedFilter.PLAYED -> byQuery.filter { it.isTouched }
    }
  }

  val downloadedFiles = remember(torrent?.audioFiles) {
    torrent?.audioFiles?.filter { it.downloadedBytes > 0L }.orEmpty()
  }

  val isCheckingFiles = torrent?.state == "Checking files"
  val isDeletingAny = deletingFileIndices.isNotEmpty()

  Scaffold(
    modifier = modifier.safeDrawingPadding(),
    topBar = {
      TopAppBar(
        title = {
          Text(
            torrent?.name ?: "Torrent",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        navigationIcon = {
          IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
        actions = {
          if (torrent != null) {
            IconButton(
              onClick = { showRemoveBookDialog = true },
              modifier = Modifier.testTag("remove-torrent-button"),
            ) {
              Icon(
                Icons.Default.Delete,
                contentDescription = if (torrent.isDirectHttp) "Remove audiobook from library" else "Remove torrent from library",
              )
            }
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.background,
          scrolledContainerColor = MaterialTheme.colorScheme.surface,
        ),
      )
    },
  ) { padding ->
    if (torrent == null) {
      Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
        Text("Torrent not found.")
      }
      return@Scaffold
    }

    Column(Modifier.fillMaxSize().padding(padding)) {
      Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!torrent.coverUrl.isNullOrBlank()) {
          AsyncImage(
            model = torrent.coverUrl,
            contentDescription = torrent.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)),
          )
          Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
          LinearProgressIndicator(
            progress = { torrent.progress },
            modifier = Modifier.fillMaxWidth(),
          )
          Spacer(Modifier.height(10.dp))
          val status = buildString {
            append(torrent.state)
            if (!torrent.isDirectHttp || torrent.totalBytes > 0L) {
              append(" · ${formatBytes(torrent.doneBytes)} / ${formatBytes(torrent.totalBytes)}")
            } else if (torrent.doneBytes > 0L) {
              append(" · ${formatBytes(torrent.doneBytes)} offline")
            }
            if (torrent.peers > 0) append(" · ${torrent.peers} peers")
            if (torrent.seeds > 0) append(" · ${torrent.seeds} seeds")
            if (torrent.downloadRate > 0) append(" · ↓ ${formatRate(torrent.downloadRate)}")
          }
          Text(
            status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
      Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (!torrent.hasMetadata) {
          Spacer(Modifier.height(8.dp))
          Text(
            "Waiting for torrent metadata…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
          )
        }

        torrent.error?.let {
          Spacer(Modifier.height(8.dp))
          Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        if (preparingFileIndex != null) {
          Spacer(Modifier.height(8.dp))
          Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text(
              "Buffering audio…",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }

        if (torrent.audioFiles.isNotEmpty()) {
          Spacer(Modifier.height(12.dp))
          val allWanted = torrent.audioFiles.all { it.isWanted || it.isDownloaded }
          val resumeFile = pickResumeFile(sortedFiles)
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 12.dp),
          ) {
            if (resumeFile != null) {
              FilledTonalButton(
                enabled = preparingFileIndex == null && !isDeletingAny,
                onClick = { onPlayFile(resumeFile, sortedFiles) },
              ) {
                Text(
                  when {
                    !resumeFile.isPlayed && resumeFile.savedPositionMs > 3000L ->
                      "Resume #${resumeFile.index + 1} · ${formatDuration(resumeFile.savedPositionMs)}"
                    resumeFile != sortedFiles.firstOrNull() ->
                      "Play #${resumeFile.index + 1}"
                    else -> "Play from start"
                  },
                  maxLines = 1,
                )
              }
            }
            OutlinedButton(
              enabled = !isDeletingAny && !isCheckingFiles,
              onClick = { onToggleBookDownload(!allWanted) },
            ) {
              Text(if (allWanted) "Stop downloading all" else "Download all for offline")
            }
            if (downloadedFiles.isNotEmpty()) {
              OutlinedButton(
                enabled = !isDeletingAny && !isCheckingFiles,
                onClick = { showClearAllOfflineDialog = true },
                modifier = Modifier.testTag("clear-offline-files"),
              ) {
                Text("Delete local files")
              }
            }
          }
        }
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

      LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
      ) {
        item(key = "file-header", contentType = "header") {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            val countText = buildString {
              if (fileQuery.isNotBlank() || playedFilter != FilePlayedFilter.ALL) {
                append("Audio files (${filteredFiles.size} of ${sortedFiles.size})")
              } else {
                append("Audio files (${sortedFiles.size})")
              }
              if (playedCount > 0) {
                append(" · $playedCount played")
              } else if (touchedCount > 0) {
                append(" · $touchedCount started")
              }
            }
            Text(
              countText,
              style = MaterialTheme.typography.titleMedium,
              modifier = Modifier.weight(1f).testTag("torrent-file-count"),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              FilterChip(
                selected = sortOrder == FileSortOrder.TORRENT_ORDER,
                onClick = { sortOrder = FileSortOrder.TORRENT_ORDER },
                label = { Text(if (torrent.catalogBook != null) "Chapter Order" else "Torrent Order") },
              )
              FilterChip(
                selected = sortOrder == FileSortOrder.NATURAL_PATH,
                onClick = { sortOrder = FileSortOrder.NATURAL_PATH },
                label = { Text("Path / Name") },
              )
            }
          }
        }

        if (touchedCount > 0 || playedFilter != FilePlayedFilter.ALL) {
          item(key = "played-filter", contentType = "filter") {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              FilterChip(
                selected = playedFilter == FilePlayedFilter.ALL,
                onClick = { playedFilter = FilePlayedFilter.ALL },
                label = { Text("All (${sortedFiles.size})") },
              )
              FilterChip(
                selected = playedFilter == FilePlayedFilter.UNPLAYED,
                onClick = { playedFilter = FilePlayedFilter.UNPLAYED },
                label = { Text("Unplayed (${sortedFiles.size - touchedCount})") },
              )
              FilterChip(
                selected = playedFilter == FilePlayedFilter.PLAYED,
                onClick = { playedFilter = FilePlayedFilter.PLAYED },
                label = { Text("Played ($touchedCount)") },
              )
            }
          }
        }

        if (sortedFiles.isNotEmpty()) {
          item(key = "file-search", contentType = "search") {
            OutlinedTextField(
              value = fileQuery,
              onValueChange = { fileQuery = it },
              placeholder = {
                Text(
                  if (torrent.isDirectHttp) "Filter chapters in this book…"
                  else "Filter files in this torrent…",
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              },
              leadingIcon = {
                Icon(Icons.Default.Search, contentDescription = null)
              },
              trailingIcon = {
                if (fileQuery.isNotEmpty()) {
                  IconButton(
                    onClick = { fileQuery = "" },
                    modifier = Modifier.testTag("torrent-file-search-clear"),
                  ) {
                    Icon(Icons.Default.Close, contentDescription = "Clear file filter")
                  }
                }
              },
              singleLine = true,
              keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
              keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
              modifier = Modifier.fillMaxWidth().testTag("torrent-file-search"),
            )
          }
        }

        if (sortedFiles.isEmpty()) {
          item(key = "no-audio", contentType = "empty") {
            Text(
              "This torrent has no playable audio files.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        } else if (filteredFiles.isEmpty()) {
          item(key = "no-filter-matches", contentType = "empty") {
            Column(
              modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                when {
                  fileQuery.isNotBlank() -> "No files match \"${fileQuery.trim()}\"."
                  playedFilter == FilePlayedFilter.UNPLAYED -> "All files in this book have been started or played."
                  else -> "No played files in this book."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              TextButton(
                onClick = {
                  fileQuery = ""
                  playedFilter = FilePlayedFilter.ALL
                },
                modifier = Modifier.testTag("torrent-file-search-reset"),
              ) {
                Text("Clear filter")
              }
            }
          }
        }

        items(filteredFiles, key = { it.index }, contentType = { "file-row" }) { file ->
          FileRow(
            file = file,
            isDirectHttp = torrent.isDirectHttp,
            preparing = preparingFileIndex == file.index,
            deleting = file.index in deletingFileIndices,
            actionsEnabled = !isDeletingAny && !isCheckingFiles,
            onToggleDownload = { wanted -> onToggleFileDownload(file.index, wanted) },
            onDeleteLocal = { pendingDeleteFile = file },
            onPlay = { onPlayFile(file, sortedFiles) },
            onLongClick = { pendingPlayedActionFile = file },
          )
        }
      }
    }
  }

  pendingDeleteFile?.let { file ->
    val isCurrentlyActive = activePlaybackHash == infoHash && activePlaybackFileIndex == file.index
    AlertDialog(
      onDismissRequest = { pendingDeleteFile = null },
      title = { Text("Delete local file?") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            "Delete the downloaded copy of \"${file.displayTitle}\" (${formatBytes(file.downloadedBytes)}) from storage?",
          )
          Text(
            if (torrent?.isDirectHttp == true) {
              "The audiobook stays in your library and other chapters are untouched. Your resume position and read-along sync stay saved so you can stream or re-download anytime."
            } else {
              "The torrent stays in your library and other files are untouched. Your resume position and read-along sync stay saved so you can stream or re-download anytime."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (isCurrentlyActive) {
            Text(
              "This chapter is currently loaded — playback will stop before deleting the local file.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
            )
          }
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            val targetIndex = file.index
            pendingDeleteFile = null
            onDeleteLocalFiles(setOf(targetIndex))
          },
          modifier = Modifier.testTag("confirm-delete-local-file"),
        ) {
          Text("Delete file", color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDeleteFile = null }) { Text("Cancel") }
      },
    )
  }

  if (showClearAllOfflineDialog && torrent != null && downloadedFiles.isNotEmpty()) {
    val totalReclaimable = downloadedFiles.sumOf { it.downloadedBytes }
    val affectsActive = activePlaybackHash == infoHash && downloadedFiles.any { it.index == activePlaybackFileIndex }
    AlertDialog(
      onDismissRequest = { showClearAllOfflineDialog = false },
      title = { Text("Delete all local files?") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            "Delete ${downloadedFiles.size} downloaded ${if (downloadedFiles.size == 1) "file" else "files"} (${formatBytes(totalReclaimable)}) from storage?",
          )
          Text(
            if (torrent.isDirectHttp) {
              "\"${torrent.name}\" stays in your library with its resume position and read-along sync preserved. You can stream or re-download chapters anytime."
            } else {
              "\"${torrent.name}\" stays in your library with its torrent entry, resume positions, and read-along sync preserved. You can stream or re-download files anytime."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (affectsActive) {
            Text(
              "A chapter from this book is currently loaded — playback will stop first.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
            )
          }
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            val indices = downloadedFiles.map { it.index }.toSet()
            showClearAllOfflineDialog = false
            onDeleteLocalFiles(indices)
          },
          modifier = Modifier.testTag("confirm-clear-offline-files"),
        ) {
          Text("Delete local files", color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { showClearAllOfflineDialog = false }) { Text("Cancel") }
      },
    )
  }

  if (showRemoveBookDialog && torrent != null) {
    AlertDialog(
      onDismissRequest = { showRemoveBookDialog = false },
      title = { Text(if (torrent.isDirectHttp) "Remove audiobook from library" else "Remove torrent from library") },
      text = {
        Column {
          Text("Remove \"${torrent.name}\" from your library?")
          Spacer(Modifier.height(12.dp))
          Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
              checked = deleteDiskFilesOnRemove,
              onCheckedChange = { deleteDiskFilesOnRemove = it },
            )
            Spacer(Modifier.width(8.dp))
            Text("Also delete all downloaded files from storage")
          }
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            val delFiles = deleteDiskFilesOnRemove
            showRemoveBookDialog = false
            onRemoveBook(delFiles)
          }
        ) {
          Text(if (torrent.isDirectHttp) "Remove" else "Remove torrent", color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { showRemoveBookDialog = false }) { Text("Cancel") }
      },
    )
  }

  pendingPlayedActionFile?.let { file ->
    AlertDialog(
      onDismissRequest = { pendingPlayedActionFile = null },
      title = { Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
      text = {
        Text(
          if (file.isPlayed) {
            "This file is marked as played. Reset its playback progress to unplayed?"
          } else if (file.isTouched) {
            "Mark this file as fully played, or reset its progress to unplayed?"
          } else {
            "Mark this file as played so you can track it in this list?"
          }
        )
      },
      confirmButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          if (file.isTouched) {
            TextButton(
              onClick = {
                val target = file
                pendingPlayedActionFile = null
                onToggleFilePlayed(target, false)
              }
            ) {
              Text("Mark unplayed")
            }
          }
          if (!file.isPlayed) {
            TextButton(
              onClick = {
                val target = file
                pendingPlayedActionFile = null
                onToggleFilePlayed(target, true)
              }
            ) {
              Text("Mark played")
            }
          }
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingPlayedActionFile = null }) { Text("Cancel") }
      },
    )
  }

  errorMessage?.let { message ->
    AlertDialog(
      onDismissRequest = onDismissError,
      title = { Text("Error") },
      text = { Text(message) },
      confirmButton = { TextButton(onClick = onDismissError) { Text("OK") } },
    )
  }
}

internal fun pickResumeFile(sortedFiles: List<AudioFile>): AudioFile? =
  sortedFiles.firstOrNull { !it.isPlayed && it.savedPositionMs > 3000L }
    ?: sortedFiles.firstOrNull { !it.isPlayed }
    ?: sortedFiles.firstOrNull()

private val FileRowShape = RoundedCornerShape(12.dp)
private val DirBadgeShape = RoundedCornerShape(4.dp)
private val ActionChipShape = RoundedCornerShape(8.dp)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
  file: AudioFile,
  isDirectHttp: Boolean = false,
  preparing: Boolean,
  deleting: Boolean,
  actionsEnabled: Boolean,
  onToggleDownload: (Boolean) -> Unit,
  onDeleteLocal: () -> Unit,
  onPlay: () -> Unit,
  onLongClick: () -> Unit = {},
) {
  val colors = MaterialTheme.colorScheme
  val isDarkSurface = remember(colors.surface) { colors.surface.luminance() < 0.5f }
  val playedFillColor = remember(colors.primary, isDarkSurface) {
    colors.primary.copy(alpha = if (isDarkSurface) 0.20f else 0.14f)
  }
  val playedBorderColor = remember(colors.primary, isDarkSurface) {
    colors.primary.copy(alpha = if (isDarkSurface) 0.80f else 0.72f)
  }
  val borderColor = remember(colors.outlineVariant) { colors.outlineVariant.copy(alpha = 0.65f) }
  val disabledTint = remember(colors.onSurface) { colors.onSurface.copy(alpha = 0.38f) }
  val playbackProgress = file.playbackProgress
  val progressPath = remember { Path() }
  val borderPath = remember { Path() }
  val statusText = remember(
    file.index,
    file.size,
    file.downloadedBytes,
    file.isWanted,
    file.savedPositionMs,
    file.savedDurationMs,
    file.isPlayed,
    isDirectHttp,
  ) {
    buildString {
      append("#${file.index + 1}")
      if (file.size > 0L) {
        append(" · ${formatBytes(file.size)}")
        if (!isDirectHttp || file.downloadedBytes > 0L) {
          append(" · ${(file.progress * 100).toInt()}%")
        }
      } else if (isDirectHttp) {
        append(" · Direct stream")
      } else {
        append(" · ${formatBytes(file.size)} · ${(file.progress * 100).toInt()}%")
      }
      if (file.isDownloaded) {
        append(" · Downloaded")
      } else if (file.isWanted) {
        append(" · Downloading")
      }
      if (file.isPlayed) {
        append(" · Played")
      } else if (file.savedPositionMs > 3000L) {
        val pct = if (file.savedDurationMs > 0L) {
          " (${((file.savedPositionMs.toFloat() / file.savedDurationMs) * 100).toInt().coerceIn(1, 99)}%)"
        } else ""
        append(" · Resume ${formatDuration(file.savedPositionMs)}$pct")
      }
    }
  }
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(FileRowShape)
      .background(colors.surfaceContainerLow)
      .border(0.75.dp, borderColor, FileRowShape)
      .drawBehind {
        if (playbackProgress > 0f) {
          val fillWidth = (size.width * playbackProgress).coerceIn(0f, size.width)
          val strokePx = 1.5.dp.toPx()
          val halfStroke = strokePx * 0.5f
          val leftRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx())
          val rightRadiusPx = if (playbackProgress >= 0.98f) 12.dp.toPx() else 2.dp.toPx()
          val rightRadius = CornerRadius(rightRadiusPx, rightRadiusPx)

          progressPath.rewind()
          progressPath.addRoundRect(
            RoundRect(
              rect = Rect(0f, 0f, fillWidth, size.height),
              topLeft = leftRadius,
              bottomLeft = leftRadius,
              topRight = rightRadius,
              bottomRight = rightRadius,
            )
          )
          drawPath(path = progressPath, color = playedFillColor)

          if (fillWidth > strokePx && size.height > strokePx) {
            val insetLeftRadius = CornerRadius((12.dp.toPx() - halfStroke).coerceAtLeast(0f))
            val insetRightRadius = CornerRadius((rightRadiusPx - halfStroke).coerceAtLeast(0f))
            borderPath.rewind()
            borderPath.addRoundRect(
              RoundRect(
                rect = Rect(halfStroke, halfStroke, fillWidth - halfStroke, size.height - halfStroke),
                topLeft = insetLeftRadius,
                bottomLeft = insetLeftRadius,
                topRight = insetRightRadius,
                bottomRight = insetRightRadius,
              )
            )
            drawPath(
              path = borderPath,
              color = playedBorderColor,
              style = Stroke(width = strokePx),
            )
          }
        }
      }
      .combinedClickable(
        enabled = actionsEnabled,
        onClick = {},
        onLongClick = onLongClick,
      )
      .padding(12.dp)
      .testTag("torrent-file-row-${file.index}"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      if (file.directory.isNotBlank()) {
        Text(
          text = file.directory,
          modifier = Modifier
            .padding(bottom = 4.dp)
            .background(colors.secondaryContainer, DirBadgeShape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
          style = MaterialTheme.typography.labelSmall,
          color = colors.onSecondaryContainer,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Text(
        file.name,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(Modifier.height(4.dp))
      Text(
        statusText,
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
      )
      if (file.progress > 0f && file.progress < 1f) {
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
          progress = { file.progress },
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }

    Spacer(Modifier.width(4.dp))

    if (deleting) {
      CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
    } else {
      if (file.downloadedBytes > 0L) {
        Box(
          modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = actionsEnabled, role = Role.Button, onClick = onDeleteLocal)
            .testTag("delete-file-${file.index}"),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            Icons.Default.DeleteOutline,
            contentDescription = "Delete local file ${file.name}",
            tint = if (actionsEnabled) colors.onSurfaceVariant else disabledTint,
          )
        }
      }

      if (!file.isDownloaded) {
        Box(
          modifier = Modifier
            .clip(ActionChipShape)
            .clickable(enabled = actionsEnabled, role = Role.Button) { onToggleDownload(!file.isWanted) }
            .padding(horizontal = 10.dp, vertical = 8.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = if (file.isWanted) "Stop" else "Get",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = if (actionsEnabled) colors.primary else disabledTint,
          )
        }
      }
    }

    if (preparing) {
      Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
      }
    } else {
      Box(
        modifier = Modifier
          .size(40.dp)
          .clip(CircleShape)
          .clickable(enabled = actionsEnabled, role = Role.Button, onClick = onPlay),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          Icons.Default.PlayArrow,
          contentDescription = "Play ${file.name}",
          tint = if (actionsEnabled) colors.onSurface else disabledTint,
        )
      }
    }
  }
}

enum class FileSortOrder {
  TORRENT_ORDER,
  NATURAL_PATH,
  SIZE_DESC,
}

enum class FilePlayedFilter {
  ALL,
  UNPLAYED,
  PLAYED,
}
