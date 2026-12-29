package com.example.audiotorrent

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.backup.BackupExportOptions
import com.example.audiotorrent.data.backup.BackupExportPreview
import com.example.audiotorrent.data.backup.BackupInspectResult
import com.example.audiotorrent.ui.backup.BackupExportDialog
import com.example.audiotorrent.ui.backup.BackupHubDialog
import com.example.audiotorrent.ui.backup.BackupImportPreviewDialog
import com.example.audiotorrent.ui.backup.BackupResultDialog
import com.example.audiotorrent.ui.catalog.AudiobookSearchScreen
import com.example.audiotorrent.ui.common.TorrentPreviewSheet
import com.example.audiotorrent.ui.history.HistoryScreen
import com.example.audiotorrent.ui.library.LibraryScreen
import com.example.audiotorrent.ui.player.PlayerScreen
import com.example.audiotorrent.ui.torrent.TorrentScreen
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun MainNavigation(container: AppContainer, startInPlayer: Boolean = false) {
  val initialKeys = if (startInPlayer) arrayOf(Main, Player) else arrayOf(Main)
  val backStack = rememberNavBackStack(*initialKeys)
  val scope = rememberCoroutineScope()
  val popBack: () -> Unit = { if (backStack.size > 1) backStack.removeLastOrNull() }
  val navigateTo: (NavKey) -> Unit = { key ->
    if (backStack.lastOrNull() != key) backStack.add(key)
  }

  var externalPreview by remember { mutableStateOf<TorrentPreview?>(null) }
  var externalPreviewAdding by remember { mutableStateOf(false) }
  var externalPreviewAddError by remember { mutableStateOf<String?>(null) }

  // Global Export / Import (.atbackup) dialog state
  var showBackupHub by remember { mutableStateOf(false) }
  var backupBusy by remember { mutableStateOf(false) }
  var backupStatus by remember { mutableStateOf<String?>(null) }
  var backupError by remember { mutableStateOf<String?>(null) }
  var exportPreview by remember { mutableStateOf<BackupExportPreview?>(null) }
  var importInspect by remember { mutableStateOf<BackupInspectResult?>(null) }
  var importSourceFile by remember { mutableStateOf<File?>(null) }
  var backupResult by remember { mutableStateOf<Triple<String, String, List<String>>?>(null) }

  val exportLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("application/octet-stream")
  ) { uri ->
    val options = container.pendingExportOptions
    container.pendingExportOptions = null
    if (uri == null || options == null) return@rememberLauncherForActivityResult
    backupBusy = true
    backupStatus = "Building .atbackup archive…"
    backupError = null
    scope.launch {
      container.backupAccess.exportToUri(uri, options)
        .onSuccess { (manifest, warnings) ->
          backupBusy = false
          backupStatus = null
          exportPreview = null
          backupResult = Triple(
            "Backup Saved",
            manifest.toExportSuccessMessage(),
            warnings,
          )
        }
        .onFailure { err ->
          backupBusy = false
          backupStatus = null
          backupError = err.message ?: "Could not export backup."
          if (exportPreview == null) showBackupHub = true
        }
    }
  }

  val importLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.OpenDocument()
  ) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    backupBusy = true
    backupStatus = "Inspecting backup archive…"
    backupError = null
    scope.launch {
      container.backupAccess.stageIncomingUri(uri, requireExtensionOrMagic = false)
        .onSuccess { stagedFile ->
          container.backupAccess.inspectFile(stagedFile)
            .onSuccess { result ->
              backupBusy = false
              backupStatus = null
              showBackupHub = false
              importSourceFile = stagedFile
              importInspect = result
            }
            .onFailure { err ->
              container.backupAccess.deleteStagedFileIfManaged(stagedFile)
              backupBusy = false
              backupStatus = null
              backupError = err.message ?: "Couldn't read that backup file."
            }
        }
        .onFailure { err ->
          backupBusy = false
          backupStatus = null
          backupError = err.message ?: "Couldn't open that file."
        }
    }
  }

  LaunchedEffect(container) {
    container.pendingTorrent.collect { hash ->
      if (hash != null) {
        container.pendingTorrent.value = null
        navigateTo(TorrentDetail(hash))
      }
    }
  }

  LaunchedEffect(container) {
    container.pendingPreview.collect { preview ->
      if (preview != null) {
        container.pendingPreview.value = null
        externalPreview = preview
        externalPreviewAdding = false
        externalPreviewAddError = null
      }
    }
  }

  LaunchedEffect(container) {
    container.pendingBackupFile.collect { file ->
      if (file != null) {
        container.pendingBackupFile.value = null
        // Dismiss any active export dialog and clean up any prior staged file so dialogs never stack.
        exportPreview = null
        container.pendingExportOptions = null
        container.backupAccess.deleteStagedFileIfManaged(importSourceFile)
        importSourceFile = null
        importInspect = null
        backupError = null
        backupBusy = true
        backupStatus = "Inspecting backup archive…"
        container.backupAccess.inspectFile(file)
          .onSuccess { result ->
            backupBusy = false
            backupStatus = null
            showBackupHub = false
            importSourceFile = file
            importInspect = result
          }
          .onFailure { err ->
            container.backupAccess.deleteStagedFileIfManaged(file)
            backupBusy = false
            backupStatus = null
            backupError = err.message ?: "This file is not a valid AudioTorrent backup."
            showBackupHub = true
          }
      }
    }
  }

  LaunchedEffect(container) {
    container.pendingBackupError.collect { err ->
      if (!err.isNullOrBlank()) {
        container.pendingBackupError.value = null
        exportPreview = null
        container.pendingExportOptions = null
        backupBusy = false
        backupStatus = null
        backupError = err
        showBackupHub = true
      }
    }
  }

  NavDisplay(
    backStack = backStack,
    onBack = popBack,
    entryProvider =
      entryProvider {
        entry<Main> {
          LibraryScreen(
            container = container,
            onOpenTorrent = { infoHash -> navigateTo(TorrentDetail(infoHash)) },
            onOpenPlayer = { navigateTo(Player) },
            onOpenAudioBookBay = { source -> navigateTo(AudioBookBay(source?.name)) },
            onOpenHistory = { navigateTo(History) },
            onOpenBackup = {
              backupError = null
              backupStatus = null
              showBackupHub = true
            },
          )
        }
        entry<History> {
          HistoryScreen(
            container = container,
            onBack = popBack,
            onOpenPlayer = { navigateTo(Player) },
          )
        }
        entry<AudioBookBay> { key ->
          AudiobookSearchScreen(
            container = container,
            onBack = popBack,
            onOpenTorrent = { infoHash -> navigateTo(TorrentDetail(infoHash)) },
            onOpenPlayer = { navigateTo(Player) },
            initialSource = AudioBookSource.entries.firstOrNull { it.name == key.sourceName },
          )
        }
        entry<TorrentDetail> { key ->
          TorrentScreen(
            container = container,
            infoHash = key.infoHash,
            onBack = popBack,
            onPlay = { navigateTo(Player) },
          )
        }
        entry<Player> {
          PlayerScreen(container = container, onBack = popBack)
        }
      },
  )

  externalPreview?.let { preview ->
    TorrentPreviewSheet(
      title = preview.title,
      sourceLabel = preview.sourceLabel,
      coverUrl = preview.coverUrl,
      preview = preview,
      loading = false,
      error = null,
      addError = externalPreviewAddError,
      adding = externalPreviewAdding,
      onAdd = { selected ->
        externalPreviewAdding = true
        externalPreviewAddError = null
        scope.launch {
          container.addPreview(selected)
            .onSuccess { hash ->
              externalPreviewAdding = false
              externalPreview = null
              navigateTo(TorrentDetail(hash))
            }
            .onFailure {
              externalPreviewAdding = false
              externalPreviewAddError = it.message ?: "Could not add this torrent."
            }
        }
      },
      onDismiss = {
        externalPreview = null
        externalPreviewAdding = false
        externalPreviewAddError = null
      },
    )
  }

  if (showBackupHub) {
    BackupHubDialog(
      busy = backupBusy,
      statusMessage = backupStatus,
      error = backupError,
      onExportClick = {
        backupBusy = true
        backupStatus = "Reading library summary…"
        backupError = null
        scope.launch {
          container.backupAccess.buildExportPreview()
            .onSuccess { preview ->
              backupBusy = false
              backupStatus = null
              showBackupHub = false
              exportPreview = preview
            }
            .onFailure { err ->
              backupBusy = false
              backupStatus = null
              backupError = err.message ?: "Could not read your library for export."
            }
        }
      },
      onImportClick = {
        backupError = null
        importLauncher.launch(arrayOf("*/*"))
      },
      onDismiss = {
        showBackupHub = false
        backupError = null
      },
    )
  }

  exportPreview?.let { preview ->
    BackupExportDialog(
      preview = preview,
      busy = backupBusy,
      error = backupError,
      onConfirm = { options ->
        container.pendingExportOptions = options
        backupError = null
        exportLauncher.launch(container.backupAccess.defaultExportFileName())
      },
      onDismiss = {
        exportPreview = null
        container.pendingExportOptions = null
        backupError = null
      },
    )
  }

  importInspect?.let { inspect ->
    BackupImportPreviewDialog(
      inspect = inspect,
      busy = backupBusy,
      error = backupError,
      onConfirm = { options ->
        val file = importSourceFile ?: return@BackupImportPreviewDialog
        backupBusy = true
        backupError = null
        scope.launch {
          container.backupAccess.importFromFile(file, options, deleteSourceAfter = true)
            .onSuccess { summary ->
              backupBusy = false
              importInspect = null
              importSourceFile = null
              backupResult = Triple("Backup Imported", summary.toHumanMessage(), summary.warnings)
            }
            .onFailure { err ->
              backupBusy = false
              backupError = err.message ?: "Could not import this backup."
            }
        }
      },
      onDismiss = {
        container.backupAccess.deleteStagedFileIfManaged(importSourceFile)
        importSourceFile = null
        importInspect = null
        backupError = null
      },
    )
  }

  backupResult?.let { (title, message, warnings) ->
    BackupResultDialog(
      title = title,
      summaryText = message,
      warnings = warnings,
      onDismiss = { backupResult = null },
    )
  }
}
