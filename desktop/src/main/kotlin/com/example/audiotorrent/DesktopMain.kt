package com.example.audiotorrent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.audiobookbay.AudioBookDetail
import com.example.audiotorrent.data.audiobookbay.AudioBookItem
import com.example.audiotorrent.data.backup.BackupArchive
import com.example.audiotorrent.data.backup.BackupExportPreview
import com.example.audiotorrent.data.backup.BackupInspectResult
import com.example.audiotorrent.desktop.*
import com.example.audiotorrent.playback.DesktopPlaybackProgress
import com.example.audiotorrent.theme.ThemeCustomizationSection
import com.example.audiotorrent.theme.appColorSchemeFor
import com.example.audiotorrent.torrent.TorrentEngine
import com.example.audiotorrent.ui.backup.BackupExportDialog
import com.example.audiotorrent.ui.backup.BackupHubDialog
import com.example.audiotorrent.ui.backup.BackupImportPreviewDialog
import com.example.audiotorrent.ui.backup.BackupResultDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.awt.Dimension
import java.awt.FileDialog
import java.awt.Frame
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetDropEvent
import java.io.File

fun main(args: Array<String>) {
  DesktopPaths.initPortableEnvironment()
  val initialArg = args.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

  application {
    val container = remember { DesktopAppContainer() }
    val windowState = remember { DesktopWindowChrome.loadWindowState() }
    val (awtIcons, appLogoBmp) = remember { DesktopWindowChrome.loadAppIcons() }
    val iconPainter = remember(appLogoBmp) {
      appLogoBmp?.let { BitmapPainter(it, filterQuality = FilterQuality.High) }
    }
    val textFocusTracker = remember { DesktopTextInputFocusTracker() }

    val backStack = remember { mutableStateListOf<DesktopRoute>(DesktopRoute.Library) }
    val currentRoute = backStack.lastOrNull() ?: DesktopRoute.Library
    var searchNavNonce by remember { mutableLongStateOf(0L) }
    var toggleFollowNonce by remember { mutableLongStateOf(0L) }
    var openBookSearchNonce by remember { mutableLongStateOf(0L) }
    var playerEscapeHandler by remember { mutableStateOf<(() -> Boolean)?>(null) }

    fun navigateTo(next: DesktopRoute, clearToRoot: Boolean = false) {
      if (clearToRoot) {
        backStack.clear()
        backStack.add(next)
      } else if (backStack.lastOrNull() != next) {
        backStack.add(next)
        if (backStack.size > 20) backStack.removeAt(0)
      }
    }

    fun popBack(): Boolean {
      return if (backStack.size > 1) {
        backStack.removeAt(backStack.lastIndex)
        true
      } else if (backStack.firstOrNull() != DesktopRoute.Library) {
        backStack.clear()
        backStack.add(DesktopRoute.Library)
        true
      } else false
    }

    // Persist window size/position/maximized state gently when changed.
    LaunchedEffect(windowState.size, windowState.position, windowState.placement) {
      delay(400)
      DesktopWindowChrome.saveWindowState(windowState)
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
        DesktopWindowChrome.saveWindowState(windowState)
        container.close()
        exitApplication()
      },
      title = "AudioTorrent — Portable (${DesktopPaths.APP_VERSION})",
      state = windowState,
      icon = iconPainter,
      onPreviewKeyEvent = { event ->
        if (event.type != KeyEventType.KeyDown) return@Window false
        if (event.key == Key.Escape) {
          val handledByPlayer = if (currentRoute is DesktopRoute.Player) playerEscapeHandler?.invoke() == true else false
          if (handledByPlayer) return@Window true
          if (!textFocusTracker.isTextInputFocused && popBack()) return@Window true
          return@Window false
        }
        // Ctrl+F opens Book Search inside Player regardless of focus.
        if (event.isCtrlPressed && !event.isAltPressed && event.key == Key.F) {
          if (currentRoute is DesktopRoute.Player) {
            openBookSearchNonce++
            return@Window true
          }
          return@Window false
        }
        // Never hijack typing inside any text field!
        if (textFocusTracker.isTextInputFocused) return@Window false
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return@Window false

        val hasMedia = container.playback.state.value.hasMedia
        when (event.key) {
          Key.Spacebar -> if (hasMedia) { container.playback.togglePlayPause(); true } else false
          Key.DirectionLeft, Key.J -> if (hasMedia) { container.playback.skipBy(-10_000L); true } else false
          Key.DirectionRight, Key.L -> if (hasMedia) { container.playback.skipBy(30_000L); true } else false
          Key.DirectionUp -> if (hasMedia) { container.playback.adjustVolume(5); true } else false
          Key.DirectionDown -> if (hasMedia) { container.playback.adjustVolume(-5); true } else false
          Key.M -> if (hasMedia) { container.playback.toggleMute(); true } else false
          Key.F -> if (currentRoute is DesktopRoute.Player) { toggleFollowNonce++; true } else false
          else -> false
        }
      },
    ) {
      val appearance by container.preferences.themeAppearance.collectAsState()
      val systemDark = remember { DesktopPaths.detectWindowsDarkMode() }
      val activePreset = appearance.resolvePreset(systemDark)
      val library by container.library.collectAsState()
      val playback by container.playback.state.collectAsState()
      val readAlong by container.readAlong.state.collectAsState()
      val snackbar = remember { SnackbarHostState() }
      val scope = rememberCoroutineScope()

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

      // Pre-add torrent/audiobook file preview dialog state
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

      fun previewDetail(detail: AudioBookDetail) {
        startPreview(detail.title, detail.source.label, detail.coverUrl) {
          container.inspectAudiobook(detail)
        }
      }

      fun previewMagnet(uri: String, titleHint: String? = null, coverUrl: String? = null) {
        val label = titleHint?.takeIf { it.isNotBlank() } ?: TorrentEngine.extractDisplayName(uri) ?: "Magnet link"
        startPreview(label, "Magnet link", coverUrl) {
          container.torrentEngine.inspectMagnet(uri, coverUrl, titleHint)
        }
      }

      fun inspectIncomingBackup(file: File) {
        exportPreview = null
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
              navigateTo(DesktopRoute.Player)
              showMsg("Importing ${file.name}…")
            } else {
              showMsg("Start playing an audiobook first, then drop ${file.name} to attach its text.")
            }
          }
        }
      }

      // Attach drag-and-drop, multi-size icons, and Windows ClearType PixelGeometry onto the main window.
      DisposableEffect(window) {
        window.minimumSize = Dimension(DesktopWindowChrome.MIN_WIDTH_DP, DesktopWindowChrome.MIN_HEIGHT_DP)
        if (awtIcons.isNotEmpty()) {
          window.iconImages = awtIcons
        }
        DesktopWindowChrome.applyClearTypePixelGeometry(window)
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

      // Ensure ClearType PixelGeometry is applied once SkiaLayer finishes attaching to the window.
      LaunchedEffect(window) {
        delay(250)
        DesktopWindowChrome.applyClearTypePixelGeometry(window)
      }

      // Sync Windows DWM native titlebar with active Light/Dark/OLED theme.
      LaunchedEffect(window, activePreset, appearance.accent, appearance.oledPureBlack, appearance.textContrast) {
        val scheme = appColorSchemeFor(
          preset = activePreset,
          accent = appearance.accent,
          oledPureBlack = appearance.oledPureBlack,
          textContrast = appearance.textContrast,
        )
        DesktopWindowChrome.applyTitleBarTheme(
          window = window,
          dark = !activePreset.isLight,
          captionColor = scheme.surface,
          textColor = scheme.onSurface,
        )
      }

      // Handle command-line argument (magnet:? URI or .torrent/.atbackup path).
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

      CompositionLocalProvider(LocalDesktopTextInputFocusTracker provides textFocusTracker) {
        DesktopAudioTorrentTheme(appearance = appearance, systemDark = systemDark) {
          Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { innerPadding ->
            Column(Modifier.fillMaxSize().padding(innerPadding)) {
              Row(Modifier.weight(1f).fillMaxWidth()) {
                NavigationRail(
                  containerColor = MaterialTheme.colorScheme.surface,
                  header = {
                    if (appLogoBmp != null) {
                      DesktopTooltip("AudioTorrent Home") {
                        IconButton(
                          onClick = { navigateTo(DesktopRoute.Library, clearToRoot = true) },
                          modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).handPointer(),
                        ) {
                          Image(
                            bitmap = appLogoBmp,
                            contentDescription = "AudioTorrent",
                            filterQuality = FilterQuality.High,
                            modifier = Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)),
                          )
                        }
                      }
                    }
                  },
                ) {
                  NavigationRailItem(
                    selected = currentRoute is DesktopRoute.Library,
                    onClick = { navigateTo(DesktopRoute.Library, clearToRoot = true) },
                    icon = { Icon(Icons.Default.Home, "Library") },
                    label = { Text("Library") },
                  )
                  NavigationRailItem(
                    selected = currentRoute is DesktopRoute.Search,
                    onClick = {
                      searchNavNonce++
                      navigateTo(DesktopRoute.Search(null, searchNavNonce), clearToRoot = true)
                    },
                    icon = { Icon(Icons.Default.Search, "Search") },
                    label = { Text("Search") },
                  )
                  NavigationRailItem(
                    selected = currentRoute is DesktopRoute.History,
                    onClick = { navigateTo(DesktopRoute.History, clearToRoot = true) },
                    icon = { Icon(Icons.Default.History, "History") },
                    label = { Text("History") },
                  )
                  NavigationRailItem(
                    selected = currentRoute is DesktopRoute.Wishlist,
                    onClick = { navigateTo(DesktopRoute.Wishlist, clearToRoot = true) },
                    icon = { Icon(Icons.Default.BookmarkBorder, "Wishlist") },
                    label = { Text("Wishlist") },
                  )
                  if (playback.hasMedia) {
                    NavigationRailItem(
                      selected = currentRoute is DesktopRoute.Player,
                      onClick = { navigateTo(DesktopRoute.Player) },
                      icon = {
                        Box {
                          Icon(Icons.Default.Headphones, "Player")
                          if (playback.isPlaying) {
                            Box(
                              Modifier
                                .size(7.dp)
                                .align(Alignment.TopEnd)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                            )
                          }
                        }
                      },
                      label = { Text("Player") },
                    )
                  }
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
                  when (val r = currentRoute) {
                    is DesktopRoute.Library -> DesktopLibraryScreen(
                      container = container,
                      library = library,
                      playback = playback,
                      onOpenBook = { navigateTo(DesktopRoute.BookDetail(it)) },
                      onOpenSearch = { src ->
                        searchNavNonce++
                        navigateTo(DesktopRoute.Search(src, searchNavNonce))
                      },
                      onPreviewAudiobook = ::previewAudiobook,
                      onResumePlay = { hash, idx ->
                        container.playback.requestPlayback(hash, idx)
                        navigateTo(DesktopRoute.Player)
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
                      requestNonce = r.requestNonce,
                      onPreviewAudiobook = ::previewAudiobook,
                      onPreviewDetail = ::previewDetail,
                      onAddedBook = { hash -> navigateTo(DesktopRoute.BookDetail(hash)) },
                      onShowMessage = ::showMsg,
                    )
                    is DesktopRoute.History -> DesktopHistoryScreen(
                      container = container,
                      onResume = { hash, idx ->
                        container.playback.requestPlayback(hash, idx)
                        navigateTo(DesktopRoute.Player)
                      },
                    )
                    is DesktopRoute.Wishlist -> DesktopWishlistScreen(
                      container = container,
                      onPreviewMagnet = { uri, title, cover -> previewMagnet(uri, title, cover) },
                      onSearchForTitle = { title ->
                        container.catalogSearch.search(title, null)
                        searchNavNonce++
                        navigateTo(DesktopRoute.Search(null, searchNavNonce))
                      },
                      onShowMessage = ::showMsg,
                    )
                    is DesktopRoute.BookDetail -> {
                      val book = library.firstOrNull { it.infoHash == r.infoHash }
                      if (book != null) {
                        DesktopBookDetailScreen(
                          container = container,
                          book = book,
                          playback = playback,
                          onBack = { popBack() },
                          onPlayFile = { hash, idx, queue ->
                            container.playback.requestPlayback(hash, idx, queueOverride = queue, startPaused = false)
                            navigateTo(DesktopRoute.Player)
                          },
                          onOpenFile = { hash, idx, queue ->
                            if (!container.playback.isLoadedInPlayer(hash, idx)) {
                              container.playback.requestPlayback(hash, idx, queueOverride = queue, startPaused = true)
                            }
                            navigateTo(DesktopRoute.Player)
                          },
                          onShowMessage = ::showMsg,
                        )
                      } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                          Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Book not found or still restoring…")
                            TextButton(onClick = { popBack() }) { Text("Back") }
                          }
                        }
                      }
                    }
                    is DesktopRoute.Player -> DesktopPlayerScreen(
                      container = container,
                      playback = playback,
                      readAlong = readAlong,
                      library = library,
                      systemDark = systemDark,
                      toggleFollowNonce = toggleFollowNonce,
                      openBookSearchNonce = openBookSearchNonce,
                      onRegisterEscapeHandler = { playerEscapeHandler = it },
                      onBack = { popBack() },
                      onShowMessage = ::showMsg,
                    )
                  }
                }
              }

              // Persistent Bottom Player Dock (hidden when already in Player view)
              if (playback.hasMedia && currentRoute !is DesktopRoute.Player) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Surface(
                  color = MaterialTheme.colorScheme.surfaceContainerLow,
                  tonalElevation = 2.dp,
                  modifier = Modifier.fillMaxWidth().handPointer().clickable { navigateTo(DesktopRoute.Player) },
                ) {
                  Column(Modifier.fillMaxWidth()) {
                    DesktopMiniPlayerProgressBar(progressFlow = container.playback.progress)
                    Row(
                      Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                      DesktopAsyncImage(
                        playback.coverUrl,
                        playback.bookTitle,
                        Modifier.size(40.dp, 52.dp).clip(RoundedCornerShape(6.dp)),
                        placeholder = {
                          Box(Modifier.size(40.dp, 52.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                            Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                          }
                        },
                      )
                      Column(Modifier.weight(1f)) {
                        Text(playback.bookTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(playback.chapterTitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                      }
                      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        DesktopTooltip("Back 10s") {
                          IconButton(onClick = { container.playback.skipBy(-10_000L) }, modifier = Modifier.size(36.dp).handPointer()) {
                            Icon(Icons.Default.Replay10, "Back 10s", Modifier.size(20.dp))
                          }
                        }
                        DesktopTooltip(if (playback.isPlaying) "Pause" else "Play") {
                          FilledIconButton(onClick = { container.playback.togglePlayPause() }, modifier = Modifier.size(40.dp).handPointer()) {
                            Icon(if (playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/Pause", Modifier.size(22.dp))
                          }
                        }
                        DesktopTooltip("Forward 30s") {
                          IconButton(onClick = { container.playback.skipBy(30_000L) }, modifier = Modifier.size(36.dp).handPointer()) {
                            Icon(Icons.Default.Forward30, "Forward 30s", Modifier.size(20.dp))
                          }
                        }
                      }
                      DesktopVolumeControl(
                        volume = playback.volume,
                        muted = playback.isMuted,
                        onVolumeChange = container.playback::setVolume,
                        onToggleMute = container.playback::toggleMute,
                        compact = true,
                        modifier = Modifier.width(142.dp),
                      )
                    }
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
                  modifier = Modifier.widthIn(min = 420.dp).trackDesktopTextInputFocus(),
                  maxLines = 4,
                )
              },
              confirmButton = {
                Button(onClick = {
                  val uri = magnet.trim()
                  showMagnetDialog = false
                  if (uri.startsWith("magnet:", true)) previewMagnet(uri)
                  else showMsg("Enter a valid magnet:? URI.")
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
                      navigateTo(DesktopRoute.BookDetail(id))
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
                Column(Modifier.widthIn(min = 460.dp).heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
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
            DesktopAboutDialog(appLogo = appLogoBmp, onDismiss = { showAboutDialog = false })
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
                      backupResult = Triple("Backup Saved", manifest.toExportSuccessMessage(targetFile.name), warnings)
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
}

/** Isolated leaf progress strip for the bottom mini-player dock. */
@Composable
private fun DesktopMiniPlayerProgressBar(progressFlow: StateFlow<DesktopPlaybackProgress>) {
  val prog by progressFlow.collectAsState()
  if (prog.durationMs > 0L) {
    LinearProgressIndicator(
      progress = { prog.fraction },
      modifier = Modifier.fillMaxWidth().height(3.dp),
    )
  }
}
