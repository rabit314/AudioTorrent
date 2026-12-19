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
import com.example.audiotorrent.data.lyrics.BookImport
import com.example.audiotorrent.desktop.*
import com.example.audiotorrent.theme.AudioTorrentTheme
import com.example.audiotorrent.theme.ThemeCustomizationSection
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

      fun showMsg(msg: String) {
        scope.launch { snackbar.showSnackbar(msg) }
      }

      fun handleIncomingFile(file: File) {
        val name = file.name.lowercase()
        when {
          name.endsWith(".torrent") -> scope.launch {
            runCatching { container.torrentEngine.addTorrentBytes(file.readBytes()).getOrThrow() }
              .onSuccess { hash -> route = DesktopRoute.BookDetail(hash) }
              .onFailure { showMsg(it.message ?: "Could not open .torrent file.") }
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
          arg.startsWith("magnet:", ignoreCase = true) -> {
            container.torrentEngine.addMagnet(arg)
              .onSuccess { hash -> route = DesktopRoute.BookDetail(hash) }
              .onFailure { showMsg(it.message ?: "Invalid magnet link.") }
          }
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
                    onOpenBook = { route = DesktopRoute.BookDetail(it) },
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
                    onOpenBook = { route = DesktopRoute.BookDetail(it) },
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
                          container.playback.requestPlayback(hash, idx, queueOverride = queue)
                          route = DesktopRoute.Player
                        },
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
                  scope.launch {
                    container.torrentEngine.addMagnet(uri)
                      .onSuccess { hash -> route = DesktopRoute.BookDetail(hash) }
                      .onFailure { showMsg(it.message ?: "Failed to add magnet link.") }
                  }
                } else showMsg("Enter a valid magnet:? URI.")
              }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { showMagnetDialog = false }) { Text("Cancel") } },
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
      }
    }
  }
}
