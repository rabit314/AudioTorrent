package com.example.audiotorrent.ui.torrent

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import com.example.audiotorrent.data.FileSortOrder
import com.example.audiotorrent.data.NATURAL_PATH_COMPARATOR
import com.example.audiotorrent.data.ReadAlongAttachScope
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.filterTorrentFiles
import com.example.audiotorrent.data.resolveReadAlongAttachScope
import com.example.audiotorrent.data.sortedByOrder
import com.example.audiotorrent.playback.QueueTrack
import com.example.audiotorrent.ui.formatBytes
import com.example.audiotorrent.ui.formatDuration
import com.example.audiotorrent.ui.formatRate
import java.io.File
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
  val context = LocalContext.current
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
  var statusMessage by remember { mutableStateOf<String?>(null) }
  var pendingOpenFileIndex by remember(infoHash) { mutableStateOf<Int?>(null) }
  var viewerTarget by remember(infoHash) { mutableStateOf<Pair<AudioFile, File>?>(null) }
  var actionSheetTarget by remember(infoHash) { mutableStateOf<Pair<AudioFile, File>?>(null) }
  var pendingExportTarget by remember(infoHash) { mutableStateOf<Pair<AudioFile, File>?>(null) }
  var pendingDeleteFromSheet by remember(infoHash) { mutableStateOf<AudioFile?>(null) }
  var pendingReadAlongChoice by remember(infoHash) { mutableStateOf<Pair<AudioFile, ReadAlongAttachScope>?>(null) }
  var attachingReadAlong by remember(infoHash) { mutableStateOf(false) }

  val exportLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("*/*"),
  ) { uri ->
    val target = pendingExportTarget
    pendingExportTarget = null
    if (uri == null || target == null) return@rememberLauncherForActivityResult
    scope.launch {
      TorrentFileActions.exportFileToUri(context, target.second, uri)
        .onSuccess { bytes ->
          statusMessage = "Saved copy of \"${target.first.name}\" (${formatBytes(bytes)})."
        }
        .onFailure {
          error = it.message ?: "Couldn't save a copy of ${target.first.name}."
        }
    }
  }

  fun openResolvedFile(fileMeta: AudioFile, preferActionsSheet: Boolean = false) {
    scope.launch {
      val resolved = withContext(Dispatchers.IO) {
        container.resolveLocalTorrentFile(infoHash, fileMeta.index)
      }
      resolved
        .onSuccess { localFile ->
          if (preferActionsSheet || !fileMeta.canViewInApp) {
            actionSheetTarget = fileMeta to localFile
          } else {
            viewerTarget = fileMeta to localFile
          }
        }
        .onFailure {
          error = it.message ?: "Couldn't open ${fileMeta.name}."
        }
    }
  }

  fun attachCompanionFile(fileMeta: AudioFile, targetIndices: Set<Int>) {
    scope.launch {
      attachingReadAlong = true
      viewerTarget = null
      actionSheetTarget = null
      container.attachTorrentFileToReadAlong(
        infoHash = infoHash,
        targetTrackIndices = targetIndices,
        fileIndex = fileMeta.index,
        displayName = fileMeta.name,
      )
        .onSuccess { title ->
          statusMessage = "Attached \"$title\" for Read-Along (${targetIndices.size} audio ${if (targetIndices.size == 1) "track" else "tracks"})."
        }
        .onFailure {
          error = it.message ?: "Couldn't attach ${fileMeta.name} for Read-Along."
        }
      attachingReadAlong = false
    }
  }

  fun requestReadAlongAttach(fileMeta: AudioFile) {
    val currentTorrent = torrent ?: return
    val attachScope = resolveReadAlongAttachScope(currentTorrent.audioFiles, fileMeta)
    if (attachScope.allAudioIndices.isEmpty()) {
      error = "This torrent has no audio tracks to attach Read-Along text to."
      return
    }
    if (attachScope.hasDistinctFolderSubset) {
      pendingReadAlongChoice = fileMeta to attachScope
    } else {
      attachCompanionFile(fileMeta, attachScope.allAudioIndices)
    }
  }

  LaunchedEffect(torrent?.files, pendingOpenFileIndex) {
    val targetIdx = pendingOpenFileIndex ?: return@LaunchedEffect
    val currentFile = torrent?.files?.firstOrNull { it.index == targetIdx } ?: run {
      pendingOpenFileIndex = null
      return@LaunchedEffect
    }
    if (currentFile.isDownloaded) {
      pendingOpenFileIndex = null
      openResolvedFile(currentFile, preferActionsSheet = false)
    }
  }

  val backupRevision by container.backupRevision.collectAsStateWithLifecycle()
  val initialSortOrder = remember(container, infoHash, backupRevision) {
    container.catalogMetadata.fileSortOrder(infoHash)
  }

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
    initialSortOrder = initialSortOrder,
    onSortOrderChanged = { newOrder ->
      container.catalogMetadata.saveFileSortOrder(infoHash, newOrder)
      torrent?.let { current ->
        container.playback.updateQueueOrder(infoHash, container.buildAudioQueue(current, newOrder))
      }
    },
    onToggleBookDownload = { wanted -> container.setBookDownloadWanted(infoHash, wanted) },
    onToggleFileDownload = { fileIndex, wanted ->
      if (!wanted && pendingOpenFileIndex == fileIndex) {
        pendingOpenFileIndex = null
      }
      container.setFileDownloadWanted(infoHash, fileIndex, wanted)
    },
    onToggleFilesDownload = { indices, wanted ->
      if (!wanted && pendingOpenFileIndex in indices) {
        pendingOpenFileIndex = null
      }
      container.setFilesDownloadWanted(infoHash, indices, wanted)
    },
    onPlayFile = { file, fullSortedQueue ->
      val currentTorrent = torrent ?: return@TorrentDetailContent
      scope.launch {
        preparing = file.index
        val queueTracks = buildQueueTracks(infoHash, currentTorrent, fullSortedQueue)
        container.playback.requestPlayback(
          infoHash = infoHash,
          fileIndex = file.index,
          queueOverride = queueTracks,
          autoplay = true,
        )
          .onSuccess { onPlay() }
          .onFailure { error = it.message ?: "Couldn't start playback." }
        preparing = null
      }
    },
    onOpenFile = { file, fullSortedQueue ->
      val currentTorrent = torrent ?: return@TorrentDetailContent
      if (container.playback.isLoadedInPlayer(infoHash, file.index)) {
        onPlay()
      } else {
        scope.launch {
          preparing = file.index
          val queueTracks = buildQueueTracks(infoHash, currentTorrent, fullSortedQueue)
          container.playback.requestPlayback(
            infoHash = infoHash,
            fileIndex = file.index,
            queueOverride = queueTracks,
            autoplay = false,
          )
            .onSuccess { onPlay() }
            .onFailure { error = it.message ?: "Couldn't open player." }
          preparing = null
        }
      }
    },
    onOpenOtherFile = { file ->
      if (file.isDownloaded) {
        openResolvedFile(file, preferActionsSheet = false)
      } else {
        pendingOpenFileIndex = file.index
        if (!file.isWanted) {
          container.setFileDownloadWanted(infoHash, file.index, true)
        }
      }
    },
    onShowOtherFileActions = { file ->
      if (file.isDownloaded) {
        openResolvedFile(file, preferActionsSheet = true)
      } else {
        pendingOpenFileIndex = file.index
        if (!file.isWanted) {
          container.setFileDownloadWanted(infoHash, file.index, true)
        }
      }
    },
    pendingOpenFileIndex = pendingOpenFileIndex,
    onCancelPendingOpen = { pendingOpenFileIndex = null },
    statusMessage = statusMessage,
    onDismissStatus = { statusMessage = null },
    attachingReadAlong = attachingReadAlong,
    onDeleteLocalFiles = { indices ->
      if (pendingOpenFileIndex in indices) pendingOpenFileIndex = null
      if (viewerTarget?.first?.index in indices) viewerTarget = null
      if (actionSheetTarget?.first?.index in indices) actionSheetTarget = null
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

  viewerTarget?.let { (fileMeta, localFile) ->
    TorrentFileViewerDialog(
      fileMeta = fileMeta,
      localFile = localFile,
      canAttachToReadAlong = fileMeta.canAttachToReadAlong && (torrent?.audioFiles?.isNotEmpty() == true),
      onAttachToReadAlong = { requestReadAlongAttach(fileMeta) },
      onOpenExternal = {
        TorrentFileActions.openWithExternalApp(context, localFile, fileMeta.name)
          .onFailure { error = it.message ?: "Couldn't open ${fileMeta.name}." }
      },
      onSaveCopy = {
        pendingExportTarget = fileMeta to localFile
        exportLauncher.launch(fileMeta.name)
      },
      onShare = {
        TorrentFileActions.shareFile(context, localFile, fileMeta.name)
          .onFailure { error = it.message ?: "Couldn't share ${fileMeta.name}." }
      },
      onDismiss = { viewerTarget = null },
    )
  }

  actionSheetTarget?.let { (fileMeta, localFile) ->
    OtherFileActionsSheet(
      file = fileMeta,
      hasAudioInTorrent = torrent?.audioFiles?.isNotEmpty() == true,
      onViewInApp = { viewerTarget = fileMeta to localFile },
      onAttachToReadAlong = { requestReadAlongAttach(fileMeta) },
      onOpenExternal = {
        TorrentFileActions.openWithExternalApp(context, localFile, fileMeta.name)
          .onFailure { error = it.message ?: "Couldn't open ${fileMeta.name}." }
      },
      onSaveCopy = {
        pendingExportTarget = fileMeta to localFile
        exportLauncher.launch(fileMeta.name)
      },
      onShare = {
        TorrentFileActions.shareFile(context, localFile, fileMeta.name)
          .onFailure { error = it.message ?: "Couldn't share ${fileMeta.name}." }
      },
      onDeleteLocal = { pendingDeleteFromSheet = fileMeta },
      onDismiss = { actionSheetTarget = null },
    )
  }

  pendingDeleteFromSheet?.let { file ->
    AlertDialog(
      onDismissRequest = { pendingDeleteFromSheet = null },
      title = { Text("Delete local file?") },
      text = {
        Text(
          "Delete the downloaded copy of \"${file.displayTitle}\" (${formatBytes(file.downloadedBytes)}) from storage? The torrent stays in your library so you can re-download it anytime.",
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            val targetIdx = file.index
            pendingDeleteFromSheet = null
            scope.launch {
              deletingFileIndices = setOf(targetIdx)
              container.deleteLocalFiles(infoHash, setOf(targetIdx))
                .onFailure { error = it.message ?: "Couldn't delete downloaded file." }
              deletingFileIndices = emptySet()
            }
          },
        ) {
          Text("Delete file", color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDeleteFromSheet = null }) { Text("Cancel") }
      },
    )
  }

  pendingReadAlongChoice?.let { (fileMeta, attachScope) ->
    val folderLabel = fileMeta.directory.ifBlank { "this folder" }
    AlertDialog(
      onDismissRequest = { pendingReadAlongChoice = null },
      title = { Text("Attach for Read-Along") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text("Choose which audio tracks should use \"${fileMeta.name}\":")
          Text(
            "Matching folder: $folderLabel (${attachScope.matchingFolderIndices.size} of ${attachScope.allAudioIndices.size} audio tracks)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      },
      confirmButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          TextButton(
            onClick = {
              pendingReadAlongChoice = null
              attachCompanionFile(fileMeta, attachScope.allAudioIndices)
            },
          ) {
            Text("All (${attachScope.allAudioIndices.size})")
          }
          TextButton(
            onClick = {
              pendingReadAlongChoice = null
              attachCompanionFile(fileMeta, attachScope.matchingFolderIndices)
            },
          ) {
            Text("This folder (${attachScope.matchingFolderIndices.size})")
          }
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingReadAlongChoice = null }) { Text("Cancel") }
      },
    )
  }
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
  onOpenFile: (AudioFile, List<AudioFile>) -> Unit = { file, queue -> onPlayFile(file, queue) },
  onToggleFilePlayed: (AudioFile, Boolean) -> Unit = { _, _ -> },
  onToggleFilesDownload: (Set<Int>, Boolean) -> Unit = { indices, wanted ->
    indices.forEach { onToggleFileDownload(it, wanted) }
  },
  onOpenOtherFile: (AudioFile) -> Unit = {},
  onShowOtherFileActions: (AudioFile) -> Unit = {},
  pendingOpenFileIndex: Int? = null,
  onCancelPendingOpen: () -> Unit = {},
  statusMessage: String? = null,
  onDismissStatus: () -> Unit = {},
  attachingReadAlong: Boolean = false,
  initialSortOrder: FileSortOrder = FileSortOrder.TORRENT_ORDER,
  onSortOrderChanged: (FileSortOrder) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val focusManager = LocalFocusManager.current
  var showRemoveBookDialog by remember(infoHash) { mutableStateOf(false) }
  var deleteDiskFilesOnRemove by remember(infoHash) { mutableStateOf(false) }
  var pendingDeleteFile by remember(infoHash) { mutableStateOf<AudioFile?>(null) }
  var pendingPlayedActionFile by remember(infoHash) { mutableStateOf<AudioFile?>(null) }
  var showClearAllOfflineDialog by remember(infoHash) { mutableStateOf(false) }
  var sortOrder by remember(infoHash, initialSortOrder) { mutableStateOf(initialSortOrder) }
  var typeFilter by rememberSaveable(infoHash) { mutableStateOf(FileTypeFilter.AUDIO) }
  var playedFilter by rememberSaveable(infoHash) { mutableStateOf(FilePlayedFilter.ALL) }
  var fileQuery by rememberSaveable(infoHash) { mutableStateOf("") }

  val sortedAudioFiles = remember(torrent?.audioFiles, sortOrder) {
    (torrent?.audioFiles ?: emptyList()).sortedByOrder(sortOrder)
  }

  val sortedOtherFiles = remember(torrent?.nonAudioFiles, sortOrder) {
    (torrent?.nonAudioFiles ?: emptyList()).sortedByOrder(sortOrder)
  }

  val allSortedFiles = remember(torrent?.files, torrent?.catalogBook, sortedAudioFiles, sortedOtherFiles, sortOrder) {
    if (torrent == null) {
      emptyList()
    } else if (torrent.catalogBook != null) {
      sortedAudioFiles + sortedOtherFiles
    } else {
      when (sortOrder) {
        FileSortOrder.TORRENT_ORDER -> torrent.files.sortedBy { it.index }
        FileSortOrder.NATURAL_PATH -> torrent.files.sortedWith(NATURAL_PATH_COMPARATOR)
        FileSortOrder.SIZE_DESC -> torrent.files.sortedByDescending { it.size }
      }
    }
  }

  val hasAudio = sortedAudioFiles.isNotEmpty()
  val hasOther = sortedOtherFiles.isNotEmpty()
  val effectiveTypeFilter = when {
    !hasOther -> FileTypeFilter.AUDIO
    !hasAudio -> FileTypeFilter.OTHER
    else -> typeFilter
  }

  val baseFiles = remember(effectiveTypeFilter, allSortedFiles, sortedAudioFiles, sortedOtherFiles) {
    when (effectiveTypeFilter) {
      FileTypeFilter.ALL -> allSortedFiles
      FileTypeFilter.AUDIO -> sortedAudioFiles
      FileTypeFilter.OTHER -> sortedOtherFiles
    }
  }

  val touchedCount = remember(sortedAudioFiles) { sortedAudioFiles.count { it.isTouched } }
  val playedCount = remember(sortedAudioFiles) { sortedAudioFiles.count { it.isPlayed } }

  LaunchedEffect(touchedCount, effectiveTypeFilter) {
    if ((touchedCount == 0 || effectiveTypeFilter == FileTypeFilter.OTHER) && playedFilter != FilePlayedFilter.ALL) {
      playedFilter = FilePlayedFilter.ALL
    }
  }

  val filteredFiles = remember(baseFiles, fileQuery, playedFilter, effectiveTypeFilter) {
    val byQuery = filterTorrentFiles(baseFiles, fileQuery)
    if (effectiveTypeFilter == FileTypeFilter.OTHER) {
      byQuery
    } else {
      when (playedFilter) {
        FilePlayedFilter.ALL -> byQuery
        FilePlayedFilter.UNPLAYED -> byQuery.filter { it.isAudio && !it.isTouched }
        FilePlayedFilter.PLAYED -> byQuery.filter { it.isAudio && it.isTouched }
      }
    }
  }

  val downloadedFiles = remember(torrent?.files) {
    torrent?.files?.filter { it.downloadedBytes > 0L }.orEmpty()
  }

  val pendingOpenFile = remember(torrent?.files, pendingOpenFileIndex) {
    pendingOpenFileIndex?.let { idx -> torrent?.files?.firstOrNull { it.index == idx } }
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

        if (attachingReadAlong) {
          Spacer(Modifier.height(8.dp))
          Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text(
              "Attaching companion text for Read-Along…",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }

        if (pendingOpenFile != null && !pendingOpenFile.isDownloaded) {
          Spacer(Modifier.height(8.dp))
          Surface(
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
              Text(
                text = "Downloading ${pendingOpenFile.name} (${(pendingOpenFile.progress * 100).toInt()}%) — will open when ready",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
              )
              TextButton(onClick = onCancelPendingOpen) { Text("Cancel") }
            }
          }
        }

        if (!statusMessage.isNullOrBlank()) {
          Spacer(Modifier.height(8.dp))
          Surface(
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().testTag("torrent-status-banner"),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f),
              )
              IconButton(onClick = onDismissStatus, modifier = Modifier.size(28.dp)) {
                Icon(
                  Icons.Default.Close,
                  contentDescription = "Dismiss message",
                  tint = MaterialTheme.colorScheme.onPrimaryContainer,
                  modifier = Modifier.size(16.dp),
                )
              }
            }
          }
        }

        if (allSortedFiles.isNotEmpty()) {
          Spacer(Modifier.height(12.dp))
          val allAudioWanted = hasAudio && sortedAudioFiles.all { it.isWanted || it.isDownloaded }
          val allOtherWanted = hasOther && sortedOtherFiles.all { it.isWanted || it.isDownloaded }
          val resumeFile = if (hasAudio) pickResumeFile(sortedAudioFiles) else null
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 12.dp),
          ) {
            if (resumeFile != null) {
              FilledTonalButton(
                enabled = preparingFileIndex == null && !isDeletingAny,
                onClick = { onPlayFile(resumeFile, sortedAudioFiles) },
              ) {
                Text(
                  when {
                    !resumeFile.isPlayed && resumeFile.savedPositionMs > 3000L ->
                      "Resume #${resumeFile.index + 1} · ${formatDuration(resumeFile.savedPositionMs)}"
                    resumeFile != sortedAudioFiles.firstOrNull() ->
                      "Play #${resumeFile.index + 1}"
                    else -> "Play from start"
                  },
                  maxLines = 1,
                )
              }
            }
            when {
              !hasOther -> {
                OutlinedButton(
                  enabled = !isDeletingAny && !isCheckingFiles,
                  onClick = { onToggleBookDownload(!allAudioWanted) },
                ) {
                  Text(if (allAudioWanted) "Stop downloading all" else "Download all for offline")
                }
              }
              !hasAudio -> {
                OutlinedButton(
                  enabled = !isDeletingAny && !isCheckingFiles,
                  onClick = { onToggleBookDownload(!allOtherWanted) },
                  modifier = Modifier.testTag("download-all-other-files"),
                ) {
                  Text(if (allOtherWanted) "Stop downloading all" else "Download all files")
                }
              }
              effectiveTypeFilter == FileTypeFilter.OTHER -> {
                OutlinedButton(
                  enabled = !isDeletingAny && !isCheckingFiles,
                  onClick = { onToggleFilesDownload(sortedOtherFiles.map { it.index }.toSet(), !allOtherWanted) },
                  modifier = Modifier.testTag("download-all-other-files"),
                ) {
                  Text(if (allOtherWanted) "Stop downloading other" else "Download all other")
                }
              }
              else -> {
                OutlinedButton(
                  enabled = !isDeletingAny && !isCheckingFiles,
                  onClick = { onToggleBookDownload(!allAudioWanted) },
                ) {
                  Text(if (allAudioWanted) "Stop downloading audio" else "Download all audio")
                }
              }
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
              val labelPrefix = when {
                !hasOther -> "Audio files"
                !hasAudio -> "Files"
                effectiveTypeFilter == FileTypeFilter.AUDIO -> "Audio files"
                effectiveTypeFilter == FileTypeFilter.OTHER -> "Other files"
                else -> "Files"
              }
              if (fileQuery.isNotBlank() || playedFilter != FilePlayedFilter.ALL) {
                append("$labelPrefix (${filteredFiles.size} of ${baseFiles.size})")
              } else {
                append("$labelPrefix (${baseFiles.size})")
              }
              if (effectiveTypeFilter != FileTypeFilter.OTHER) {
                if (playedCount > 0) {
                  append(" · $playedCount played")
                } else if (touchedCount > 0) {
                  append(" · $touchedCount started")
                }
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
                onClick = {
                  if (sortOrder != FileSortOrder.TORRENT_ORDER) {
                    sortOrder = FileSortOrder.TORRENT_ORDER
                    onSortOrderChanged(FileSortOrder.TORRENT_ORDER)
                  }
                },
                label = { Text(if (torrent.catalogBook != null) "Chapter Order" else "Torrent Order") },
                modifier = Modifier.testTag("file-sort-TORRENT_ORDER"),
              )
              FilterChip(
                selected = sortOrder == FileSortOrder.NATURAL_PATH,
                onClick = {
                  if (sortOrder != FileSortOrder.NATURAL_PATH) {
                    sortOrder = FileSortOrder.NATURAL_PATH
                    onSortOrderChanged(FileSortOrder.NATURAL_PATH)
                  }
                },
                label = { Text("Path / Name") },
                modifier = Modifier.testTag("file-sort-NATURAL_PATH"),
              )
            }
          }
        }

        if (hasAudio && hasOther) {
          item(key = "type-filter", contentType = "filter") {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              FilterChip(
                selected = effectiveTypeFilter == FileTypeFilter.ALL,
                onClick = { typeFilter = FileTypeFilter.ALL },
                label = { Text("All (${allSortedFiles.size})") },
                modifier = Modifier.testTag("file-type-filter-ALL"),
              )
              FilterChip(
                selected = effectiveTypeFilter == FileTypeFilter.AUDIO,
                onClick = { typeFilter = FileTypeFilter.AUDIO },
                label = { Text("Audio (${sortedAudioFiles.size})") },
                modifier = Modifier.testTag("file-type-filter-AUDIO"),
              )
              FilterChip(
                selected = effectiveTypeFilter == FileTypeFilter.OTHER,
                onClick = { typeFilter = FileTypeFilter.OTHER },
                label = { Text("Other (${sortedOtherFiles.size})") },
                modifier = Modifier.testTag("file-type-filter-OTHER"),
              )
            }
          }
        }

        if (effectiveTypeFilter != FileTypeFilter.OTHER && (touchedCount > 0 || playedFilter != FilePlayedFilter.ALL)) {
          item(key = "played-filter", contentType = "filter") {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              FilterChip(
                selected = playedFilter == FilePlayedFilter.ALL,
                onClick = { playedFilter = FilePlayedFilter.ALL },
                label = { Text("All (${sortedAudioFiles.size})") },
              )
              FilterChip(
                selected = playedFilter == FilePlayedFilter.UNPLAYED,
                onClick = { playedFilter = FilePlayedFilter.UNPLAYED },
                label = { Text("Unplayed (${sortedAudioFiles.size - touchedCount})") },
              )
              FilterChip(
                selected = playedFilter == FilePlayedFilter.PLAYED,
                onClick = { playedFilter = FilePlayedFilter.PLAYED },
                label = { Text(filePlayedFilterLabel(playedCount, touchedCount)) },
              )
            }
          }
        }

        if (allSortedFiles.isNotEmpty()) {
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

        if (allSortedFiles.isEmpty()) {
          item(key = "no-files", contentType = "empty") {
            Text(
              if (torrent.hasMetadata) "This torrent has no files."
              else "Waiting for torrent file list…",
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
                  playedFilter == FilePlayedFilter.UNPLAYED -> "All audio files in this book have been started or played."
                  playedFilter == FilePlayedFilter.PLAYED -> "No played audio files in this book."
                  else -> "No files in this category."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              TextButton(
                onClick = {
                  fileQuery = ""
                  playedFilter = FilePlayedFilter.ALL
                  if (hasAudio && hasOther) typeFilter = FileTypeFilter.ALL
                },
                modifier = Modifier.testTag("torrent-file-search-reset"),
              ) {
                Text("Clear filter")
              }
            }
          }
        }

        items(
          items = filteredFiles,
          key = { it.index },
          contentType = { if (it.isAudio) "file-row" else "other-file-row" },
        ) { file ->
          if (file.isAudio) {
            FileRow(
              file = file,
              isDirectHttp = torrent.isDirectHttp,
              preparing = preparingFileIndex == file.index,
              deleting = file.index in deletingFileIndices,
              actionsEnabled = !isDeletingAny && !isCheckingFiles,
              onToggleDownload = { wanted -> onToggleFileDownload(file.index, wanted) },
              onDeleteLocal = { pendingDeleteFile = file },
              onOpen = { onOpenFile(file, sortedAudioFiles) },
              onPlay = { onPlayFile(file, sortedAudioFiles) },
              onLongClick = { pendingPlayedActionFile = file },
            )
          } else {
            OtherFileRow(
              file = file,
              pendingAutoOpen = pendingOpenFileIndex == file.index,
              deleting = file.index in deletingFileIndices,
              actionsEnabled = !isDeletingAny && !isCheckingFiles,
              onToggleDownload = { wanted -> onToggleFileDownload(file.index, wanted) },
              onDeleteLocal = { pendingDeleteFile = file },
              onOpen = { onOpenOtherFile(file) },
              onShowActions = { onShowOtherFileActions(file) },
            )
          }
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

internal fun filePlayedFilterLabel(playedCount: Int, touchedCount: Int): String = when {
  playedCount >= touchedCount -> "Played ($playedCount)"
  playedCount == 0 -> "Started ($touchedCount)"
  else -> "Active ($touchedCount)"
}

private fun buildQueueTracks(
  infoHash: String,
  currentTorrent: TorrentUi,
  fullSortedQueue: List<AudioFile>,
): List<QueueTrack> = fullSortedQueue.map {
  val titleText = it.chapterTitle ?: if (it.directory.isNotBlank()) "${it.directory} - ${it.name}" else it.name
  QueueTrack(
    infoHash = infoHash,
    fileIndex = it.index,
    title = titleText,
    subtitle = currentTorrent.name,
    coverUrl = currentTorrent.coverUrl,
  )
}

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
  onOpen: () -> Unit,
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
          val radiusPx = 12.dp.toPx()
          val cardRadius = CornerRadius(radiusPx, radiusPx)
          val insetRadius = CornerRadius((radiusPx - halfStroke).coerceAtLeast(0f))

          progressPath.rewind()
          progressPath.addRoundRect(
            RoundRect(
              rect = Rect(0f, 0f, size.width, size.height),
              cornerRadius = cardRadius,
            )
          )
          clipPath(progressPath) {
            clipRect(right = fillWidth) {
              drawRect(color = playedFillColor, size = Size(fillWidth, size.height))
              if (size.width > strokePx && size.height > strokePx) {
                borderPath.rewind()
                borderPath.addRoundRect(
                  RoundRect(
                    rect = Rect(halfStroke, halfStroke, size.width - halfStroke, size.height - halfStroke),
                    cornerRadius = insetRadius,
                  )
                )
                drawPath(
                  path = borderPath,
                  color = playedBorderColor,
                  style = Stroke(width = strokePx),
                )
              }
            }
            if (playbackProgress in 0.05f..<0.98f) {
              val edgeX = (fillWidth - halfStroke).coerceIn(halfStroke, size.width - halfStroke)
              drawLine(
                color = playedBorderColor,
                start = Offset(edgeX, 0f),
                end = Offset(edgeX, size.height),
                strokeWidth = strokePx,
              )
            }
          }
        }
      }
      .combinedClickable(
        enabled = actionsEnabled,
        onClick = onOpen,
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OtherFileRow(
  file: AudioFile,
  pendingAutoOpen: Boolean,
  deleting: Boolean,
  actionsEnabled: Boolean,
  onToggleDownload: (Boolean) -> Unit,
  onDeleteLocal: () -> Unit,
  onOpen: () -> Unit,
  onShowActions: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val borderColor = remember(colors.outlineVariant) { colors.outlineVariant.copy(alpha = 0.55f) }
  val disabledTint = remember(colors.onSurface) { colors.onSurface.copy(alpha = 0.38f) }
  val statusText = remember(file.index, file.size, file.downloadedBytes, file.isWanted, file.extension, file.fileKind) {
    buildString {
      append("#${file.index + 1}")
      if (file.extension.isNotBlank()) {
        append(" · ${file.extension}")
      } else {
        append(" · ${file.fileKind.label}")
      }
      if (file.size > 0L) {
        append(" · ${formatBytes(file.size)}")
        append(" · ${(file.progress * 100).toInt()}%")
      }
      if (file.isDownloaded) {
        append(" · Downloaded")
      } else if (file.isWanted) {
        append(" · Downloading")
      }
    }
  }

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(FileRowShape)
      .background(colors.surfaceContainerLowest)
      .border(0.75.dp, borderColor, FileRowShape)
      .combinedClickable(
        enabled = actionsEnabled,
        onClick = onOpen,
        onLongClick = { if (file.isDownloaded) onShowActions() else onOpen() },
      )
      .padding(12.dp)
      .testTag("torrent-other-file-row-${file.index}"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      modifier = Modifier
        .size(36.dp)
        .clip(RoundedCornerShape(8.dp))
        .background(colors.secondaryContainer.copy(alpha = 0.55f)),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = TorrentFileActions.iconForKind(file.fileKind),
        contentDescription = file.fileKind.label,
        tint = colors.onSecondaryContainer,
        modifier = Modifier.size(20.dp),
      )
    }

    Spacer(Modifier.width(10.dp))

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
        if (pendingAutoOpen) {
          Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
          }
        }
        Box(
          modifier = Modifier
            .clip(ActionChipShape)
            .clickable(enabled = actionsEnabled, role = Role.Button) { onToggleDownload(!file.isWanted) }
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("toggle-download-file-${file.index}"),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = if (file.isWanted) "Stop" else "Get",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = if (actionsEnabled) colors.primary else disabledTint,
          )
        }
      } else {
        Box(
          modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = actionsEnabled, role = Role.Button, onClick = onOpen)
            .testTag("open-other-file-${file.index}"),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = if (file.canViewInApp) Icons.Default.Visibility else Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = if (file.canViewInApp) "View ${file.name}" else "Open ${file.name}",
            tint = if (actionsEnabled) colors.primary else disabledTint,
          )
        }
        Box(
          modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = actionsEnabled, role = Role.Button, onClick = onShowActions)
            .testTag("more-other-file-${file.index}"),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Default.MoreVert,
            contentDescription = "More actions for ${file.name}",
            tint = if (actionsEnabled) colors.onSurfaceVariant else disabledTint,
          )
        }
      }
    }
  }
}

enum class FileTypeFilter {
  ALL,
  AUDIO,
  OTHER,
}

enum class FilePlayedFilter {
  ALL,
  UNPLAYED,
  PLAYED,
}
