package com.example.audiotorrent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.audiobookbay.AudioBookItem
import com.example.audiotorrent.data.backup.BackupArchive
import com.example.audiotorrent.data.backup.BackupExportPreview
import com.example.audiotorrent.data.backup.BackupInspectResult
import com.example.audiotorrent.data.lyrics.BookImport
import com.example.audiotorrent.desktop.*
import com.example.audiotorrent.theme.AudioTorrentTheme
import com.example.audiotorrent.theme.ThemeCustomizationSection
import com.example.audiotorrent.torrent.TorrentEngine
import com.example.audiotorrent.ui.backup.BackupExportDialog
import com.example.audiotorrent.ui.backup.BackupHubDialog
import com.example.audiotorrent.ui.backup.BackupImportPreviewDialog
import com.example.audiotorrent.ui.backup.BackupResultDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.awt.FileDialog
import java.awt.Frame
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import javax.imageio.ImageIO

fun main(args: Array<String>) {
  DesktopPaths.initPortableEnvironment()
  val initialArg = args.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

  application {
    val container = remember { DesktopAppContainer() }
    val windowState = rememberWindowState(width = 1220.dp, height = 800.dp)
    val iconPainter = remember {
      runCatching {
        object {}.javaClass.getResourceAsStream("/app_logo.png")?.use { stream ->
          BitmapPainter(ImageIO.read(stream).toComposeImageBitmap())
        }
      }.getOrNull()
    }

    // Smoke-test hook: exits cleanly after verifying portable environment, DB, models, and UI startup.
    LaunchedEffect(Unit) {
      if (System.getProperty("audiotorrent.smokeExit") == "true") {
        DesktopPaths.log("I", "SmokeTest", "Portable UI & container initialized successfully; exiting cleanly.", null)
        container.close()
        exitApplication()
      }
    }

    Window(
      onCloseRequest = {
        container.close()
        exitApplication()
      },
      title = "AudioTorrent — Portable (${DesktopPaths.APP_VERSION})",
      state = windowState,
      icon = iconPainter,
      onKeyEvent = { event ->
        if (event.type == KeyEventType.KeyDown && !event.isCtrlPressed && !event.isAltPressed) {
          when (event.key) {
            Key.Spacebar -> {
              if (container.playback.state.value.hasMedia) {
                container.playback.togglePlayPause()
                true
              } else false
            }
            Key.DirectionLeft -> {
              if (container.playback.state.value.hasMedia) {
                container.playback.skipBy(-10_000L)
                true
              } else false
            }
            Key.DirectionRight -> {
              if (container.playback.state.value.hasMedia) {
                container.playback.skipBy(30_000L)
                true
              } else false
            }
            else -> false
          }
        } else false
      },
    ) {
      val appearance by container.preferences.themeAppearance.collectAsState()
      val systemDark = remember { DesktopPaths.detectWindowsDarkMode() }
      val library by container.library.collectAsState()
      val playback by container.playback.state.collectAsState()
      val readAlong by container.readAlong.state.collectAsState()
      val snackbar = remember { SnackbarHostState() }
      val scope = rememberCoroutineScope()

      var route by remember { mutableStateOf<DesktopRoute>(DesktopRoute.Library) }
      var showMagnetDialog by remember { mutableStateOf(false) }
      var showThemeDialog by remember { mutableStateOf(false) }
      var showAboutDialog by remember { mutableStateOf(false) }

      // Cross-platform Export / Import (.atbackup) dialog state
      var showBackupHub by remember { mutableStateOf(false) }
      var backupBusy by remember { mutableStateOf(false) }
      var backupStatus by remember { mutableStateOf<String?>(null) }
      var backupError by remember { mutableStateOf<String?>(null) }
      var exportPreview by remember { mutableStateOf<BackupExportPreview?>(null) }
      var importInspect by remember { mutableStateOf<BackupInspectResult?>(null) }
      var importSourceFile by remember { mutableStateOf<File?>(null) }
      var backupResult by remember { mutableStateOf<Triple<String, String, List<String>>?>(null) }

      // Pre-add torrent/audiobook file preview dialog state (v0.6.0+ / v0.7.0)
      var previewVisible by remember { mutableStateOf(false) }
      var previewTitle by remember { mutableStateOf("") }
      var previewSourceLabel by remember { mutableStateOf("") }
      var previewCoverUrl by remember { mutableStateOf<String?>(null) }
      var previewLoading by remember { mutableStateOf(false) }
      var previewData by remember { mutableStateOf<TorrentPreview?>(null) }
      var previewError by remember { mutableStateOf<String?>(null) }
      var previewAdding by remember { mutableStateOf(false) }
      var previewAddError by remember { mutableStateOf<String?>(null) }
      var previewJob by remember { mutableStateOf<Job?>(null) }
      var previewRetry by remember { mutableStateOf<(() -> Unit)?>(null) }

      fun showMsg(msg: String) {
        scope.launch { snackbar.showSnackbar(msg) }
      }

      fun dismissPreview() {
        previewJob?.cancel()
        previewJob = null
        previewVisible = false
        previewLoading = false
        previewAdding = false
        previewData = null
        previewError = null
        previewAddError = null
        previewRetry = null
      }

      fun startPreview(
        title: String,
        sourceLabel: String,
        coverUrl: String? = null,
        loader: suspend () -> Result<TorrentPreview>,
      ) {
        previewJob?.cancel()
        previewTitle = title
        previewSourceLabel = sourceLabel
        previewCoverUrl = coverUrl
        previewData = null
        previewError = null
        previewAddError = null
        previewAdding = false
        previewLoading = true
        previewVisible = true
        previewRetry = { startPreview(title, sourceLabel, coverUrl, loader) }
        previewJob = scope.launch {
          val result = try {
            loader()
          } catch (ce: CancellationException) {
            throw ce
          } catch (t: Throwable) {
            Result.failure(t)
          }
          previewLoading = false
          result
            .onSuccess { previewData = it }
            .onFailure { previewError = it.message ?: "Failed to inspect file list." }
        }
      }

      fun previewAudiobook(item: AudioBookItem) {
        startPreview(item.title, item.source.label, item.coverUrl) {
          runCatching {
            val detail = container.catalog.detail(item)
            container.inspectAudiobook(detail).getOrThrow()
          }
        }
      }

      fun previewMagnet(uri: String, titleHint: String? = null, coverUrl: String? = null) {
        val label = titleHint?.takeIf { it.isNotBlank() } ?: TorrentEngine.extractDisplayName(uri) ?: "Magnet link"
        startPreview(label, "Magnet link", coverUrl) {
          container.torrentEngine.inspectMagnet(uri, coverUrl, titleHint)
        }
      }

      fun inspectIncomingBackup(file: File) {
        backupBusy = true
        backupStatus = "Inspecting backup archive…"
        backupError = null
        scope.launch {
          container.backupAccess.inspectFile(file)
            .onSuccess { result ->
              backupBusy = false
              backupStatus = null
              showBackupHub = false
              importSourceFile = file
              importInspect = result
            }
            .onFailure { err ->
              backupBusy = false
              backupStatus = null
              backupError = err.message ?: "Could not open backup file."
              showBackupHub = true
            }
        }
      }

      fun handleIncomingFile(file: File) {
        val name = file.name.lowercase()
        when {
          name.endsWith(BackupArchive.FILE_EXTENSION) -> inspectIncomingBackup(file)
          name.endsWith(".torrent") -> {
            startPreview(file.nameWithoutExtension.ifBlank { file.name }, "Torrent file", null) {
              runCatching {
                container.torrentEngine.inspectTorrentBytes(
                  bytes = file.readBytes(),
                  sourceLabel = "Torrent file",
                  titleHint = file.nameWithoutExtension.takeIf { it.isNotBlank() },
                ).getOrThrow()
              }
            }
          }
          name.endsWith(".epub") || name.endsWith(".pdf") || name.endsWith(".fb2") ||
            name.endsWith(".txt") || name.endsWith(".lrc") || name.endsWith(".srt") || name.endsWith(".zip") -> {
            if (playback.hasMedia) {
              container.readAlong.importLocalFile(file)
              route = DesktopRoute.Player
              showMsg("Importing ${file.name}…")
            } else {
              showMsg("Start playing an audiobook first, then drop ${file.name} to attach its text.")
            }
          }
        }
      }

      // Attach drag-and-drop support onto the main desktop window.
      DisposableEffect(window) {
        window.dropTarget = object : DropTarget() {
          @Synchronized
          override fun drop(evt: DropTargetDropEvent) {
            runCatching {
              evt.acceptDrop(DnDConstants.ACTION_COPY)
              @Suppress("UNCHECKED_CAST")
              val files = evt.transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
              files?.firstOrNull()?.let(::handleIncomingFile)
              evt.dropComplete(true)
            }
          }
        }
        onDispose { window.dropTarget = null }
      }

      // Handle command-line argument (magnet:? URI or .torrent path).
      LaunchedEffect(initialArg) {
        val arg = initialArg ?: return@LaunchedEffect
        when {
          arg.startsWith("magnet:", ignoreCase = true) -> previewMagnet(arg)
          else -> {
            val f = File(arg)
            if (f.isFile) handleIncomingFile(f)
          }
        }
      }

      // Ensure Window icon is set on Swing frame too.
      LaunchedEffect(window) {
        runCatching {
          object {}.javaClass.getResourceAsStream("/app_logo.png")?.use { stream ->
            window.iconImage = ImageIO.read(stream)
          }
        }
      }

      AudioTorrentTheme(appearance = appearance, systemDark = systemDark) {
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { innerPadding ->
          Column(Modifier.fillMaxSize().padding(innerPadding)) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
              NavigationRail(
                header = {
                  if (iconPainter != null) {
                    IconButton(onClick = { route = DesktopRoute.Library }, modifier = Modifier.padding(top = 8.dp)) {
                      androidx.compose.foundation.Image(
                        painter = iconPainter,
                        contentDescription = "AudioTorrent",
                        modifier = Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)),
                      )
                    }
                  }
                },
              ) {
                NavigationRailItem(
                  selected = route is DesktopRoute.Library,
                  onClick = { route = DesktopRoute.Library },
                  icon = { Icon(Icons.Default.Home, "Library") },
                  label = { Text("Library") },
                )
                NavigationRailItem(
                  selected = route is DesktopRoute.Search,
                  onClick = { route = DesktopRoute.Search() },
                  icon = { Icon(Icons.Default.Search, "Search") },
                  label = { Text("Search") },
                )
                NavigationRailItem(
                  selected = route is DesktopRoute.History,
                  onClick = { route = DesktopRoute.History },
                  icon = { Icon(Icons.Default.History, "History") },
                  label = { Text("History") },
                )
                NavigationRailItem(
                  selected = route is DesktopRoute.Wishlist,
                  onClick = { route = DesktopRoute.Wishlist },
                  icon = { Icon(Icons.Default.BookmarkBorder, "Wishlist") },
                  label = { Text("Wishlist") },
                )
                Spacer(Modifier.weight(1f))
                NavigationRailItem(
                  selected = false,
                  onClick = {
                    backupError = null
                    backupStatus = null
                    showBackupHub = true
                  },
                  icon = { Icon(Icons.Default.ImportExport, "Backup") },
                  label = { Text("Backup") },
                )
                NavigationRailItem(
                  selected = false,
                  onClick = { showThemeDialog = true },
                  icon = { Icon(Icons.Default.Palette, "Theme") },
                  label = { Text("Theme") },
                )
                NavigationRailItem(
                  selected = false,
                  onClick = { showAboutDialog = true },
                  icon = { Icon(Icons.Default.Info, "About") },
                  label = { Text("About") },
                )
              }

              VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)

              Box(Modifier.weight(1f).fillMaxHeight()) {
                when (val r = route) {
                  is DesktopRoute.Library -> DesktopLibraryScreen(
                    container = container,
                    library = library,
                    onOpenBook = { route = DesktopRoute.BookDetail(it) },
                    onOpenSearch = { route = DesktopRoute.Search(it) },
                    onPreviewAudiobook = ::previewAudiobook,
                    onResumePlay = { hash, idx ->
                      container.playback.requestPlayback(hash, idx)
                      route = DesktopRoute.Player
                    },
                    onAddMagnetClick = { showMagnetDialog = true },
                    onImportTorrentClick = {
                      val fd = FileDialog(null as Frame?, "Open .torrent File", FileDialog.LOAD)
                      fd.setFilenameFilter { _, name -> name.endsWith(".torrent", true) }
                      fd.isVisible = true
                      val f = fd.file ?: return@DesktopLibraryScreen
                      handleIncomingFile(File(fd.directory, f))
                    },
                    onShowMessage = ::showMsg,
                  )
                  is DesktopRoute.Search -> DesktopSearchScreen(
                    container = container,
                    initialSource = r.initialSource,
                    onPreviewAudiobook = ::previewAudiobook,
                    onShowMessage = ::showMsg,
                  )
                  is DesktopRoute.History -> DesktopHistoryScreen(
                    container = container,
                    onResume = { hash, idx ->
                      container.playback.requestPlayback(hash, idx)
                      route = DesktopRoute.Player
                    },
                  )
                  is DesktopRoute.Wishlist -> DesktopWishlistScreen(
                    container = container,
                    onPreviewMagnet = { uri, title, cover -> previewMagnet(uri, title, cover) },
                    onShowMessage = ::showMsg,
                  )
                  is DesktopRoute.BookDetail -> {
                    val book = library.firstOrNull { it.infoHash == r.infoHash }
                    if (book != null) {
                      DesktopBookDetailScreen(
                        container = container,
                        book = book,
                        onBack = { route = DesktopRoute.Library },
                        onPlayFile = { hash, idx, queue ->
                          container.playback.requestPlayback(hash, idx, queueOverride = queue, startPaused = false)
                          route = DesktopRoute.Player
                        },
                        onOpenFile = { hash, idx, queue ->
                          if (!(playback.hasMedia && playback.infoHash == hash && playback.fileIndex == idx)) {
                            container.playback.requestPlayback(hash, idx, queueOverride = queue, startPaused = true)
                          }
                          route = DesktopRoute.Player
                        },
                        onShowMessage = ::showMsg,
                      )
                    } else {
                      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                          Text("Book not found or still restoring…")
                          TextButton(onClick = { route = DesktopRoute.Library }) { Text("Back to Library") }
                        }
                      }
                    }
                  }
                  is DesktopRoute.Player -> DesktopPlayerScreen(
                    container = container,
                    playback = playback,
                    readAlong = readAlong,
                    onBack = { route = DesktopRoute.Library },
                    onShowMessage = ::showMsg,
                  )
                }
              }
            }

            // Persistent mini-player bar (hidden when already inside full Player view)
            if (playback.hasMedia && route !is DesktopRoute.Player) {
              Surface(
                tonalElevation = 3.dp,
                shadowElevation = 4.dp,
                modifier = Modifier.fillMaxWidth().clickable { route = DesktopRoute.Player },
              ) {
                Row(
                  Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                  DesktopAsyncImage(
                    playback.coverUrl,
                    playback.bookTitle,
                    Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)),
                    placeholder = {
                      Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = MaterialTheme.colorScheme.primary)
                      }
                    },
                  )
                  Column(Modifier.weight(1f)) {
                    Text(playback.bookTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(playback.chapterTitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                  }
                  IconButton(onClick = { container.playback.skipBy(-10_000L) }) { Icon(Icons.Default.Replay10, "Back 10s") }
                  FilledIconButton(onClick = { container.playback.togglePlayPause() }) {
                    Icon(if (playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/Pause")
                  }
                  IconButton(onClick = { container.playback.skipBy(30_000L) }) { Icon(Icons.Default.Forward30, "Forward 30s") }
                }
              }
            }
          }
        }

        if (showMagnetDialog) {
          var magnet by remember { mutableStateOf("") }
          AlertDialog(
            onDismissRequest = { showMagnetDialog = false },
            title = { Text("Add Magnet Link") },
            text = {
              OutlinedTextField(
                value = magnet,
                onValueChange = { magnet = it },
                label = { Text("magnet:?xt=urn:btih:…") },
                modifier = Modifier.widthIn(min = 420.dp),
                maxLines = 4,
              )
            },
            confirmButton = {
              Button(onClick = {
                val uri = magnet.trim()
                showMagnetDialog = false
                if (uri.startsWith("magnet:", true)) {
                  previewMagnet(uri)
                } else showMsg("Enter a valid magnet:? URI.")
              }) { Text("Inspect & Add") }
            },
            dismissButton = { TextButton(onClick = { showMagnetDialog = false }) { Text("Cancel") } },
          )
        }

        if (previewVisible) {
          DesktopTorrentPreviewDialog(
            title = previewTitle,
            sourceLabel = previewSourceLabel,
            coverUrl = previewCoverUrl,
            preview = previewData,
            loading = previewLoading,
            error = previewError,
            adding = previewAdding,
            addError = previewAddError,
            onRetry = previewRetry,
            onAdd = { preview ->
              if (previewAdding) return@DesktopTorrentPreviewDialog
              previewAdding = true
              previewAddError = null
              scope.launch {
                container.addPreview(preview)
                  .onSuccess { id ->
                    dismissPreview()
                    route = DesktopRoute.BookDetail(id)
                  }
                  .onFailure { err ->
                    previewAdding = false
                    previewAddError = err.message ?: "Failed to add torrent to library."
                  }
              }
            },
            onDismiss = ::dismissPreview,
          )
        }

        if (showThemeDialog) {
          AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            title = { Text("Appearance & Themes") },
            text = {
              Column(Modifier.widthIn(min = 440.dp).heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                ThemeCustomizationSection(
                  appearance = appearance,
                  onModeChange = container.preferences::setThemeMode,
                  onSelectLightTheme = container.preferences::setLightTheme,
                  onSelectDarkTheme = container.preferences::setDarkTheme,
                  onAccentChange = container.preferences::setThemeAccent,
                  onOledChange = container.preferences::setOledPureBlack,
                  onContrastChange = container.preferences::setTextContrast,
                  onResetCustomizations = container.preferences::resetThemeCustomizations,
                )
              }
            },
            confirmButton = { TextButton(onClick = { showThemeDialog = false }) { Text("Done") } },
          )
        }

        if (showAboutDialog) {
          DesktopAboutDialog(onDismiss = { showAboutDialog = false })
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
                    backupError = err.message ?: "Could not read library for export."
                  }
              }
            },
            onImportClick = {
              val fd = FileDialog(null as Frame?, "Import AudioTorrent Backup (.atbackup)", FileDialog.LOAD)
              fd.setFilenameFilter { _, name -> name.endsWith(BackupArchive.FILE_EXTENSION, true) }
              fd.isVisible = true
              val f = fd.file ?: return@BackupHubDialog
              inspectIncomingBackup(File(fd.directory, f))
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
              val fd = FileDialog(null as Frame?, "Export AudioTorrent Backup", FileDialog.SAVE)
              fd.file = container.backupAccess.defaultExportFileName()
              fd.isVisible = true
              val f = fd.file ?: return@BackupExportDialog
              val chosenName = if (f.endsWith(BackupArchive.FILE_EXTENSION, true)) f else "$f${BackupArchive.FILE_EXTENSION}"
              val targetFile = File(fd.directory, chosenName)
              backupBusy = true
              backupError = null
              scope.launch {
                container.backupAccess.exportToFile(targetFile, options)
                  .onSuccess { (manifest, warnings) ->
                    backupBusy = false
                    exportPreview = null
                    val booksCount = manifest.bookSummaries.size
                    backupResult = Triple(
                      "Backup Saved",
                      "Exported $booksCount book${if (booksCount == 1) "" else "s"} across ${manifest.selectedSections.size} categor${if (manifest.selectedSections.size == 1) "y" else "ies"} to ${targetFile.name}.",
                      warnings,
                    )
                  }
                  .onFailure { err ->
                    backupBusy = false
                    backupError = err.message ?: "Could not export backup."
                  }
              }
            },
            onDismiss = {
              exportPreview = null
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
                container.backupAccess.importFromFile(file, options)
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
    }
  }
}
