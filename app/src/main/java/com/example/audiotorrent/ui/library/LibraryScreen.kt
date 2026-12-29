package com.example.audiotorrent.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.ImportExport
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.audiotorrent.AppContainer
import com.example.audiotorrent.BuildConfig
import com.example.audiotorrent.R
import com.example.audiotorrent.data.ListeningHistoryItem
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.WishlistBook
import com.example.audiotorrent.ui.common.TorrentPreviewSheet
import com.example.audiotorrent.data.audiobookbay.AudioBookItem
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import com.example.audiotorrent.playback.PlaybackProgress
import com.example.audiotorrent.theme.ReaderThemePreset
import com.example.audiotorrent.theme.TextContrast
import com.example.audiotorrent.theme.ThemeAccent
import com.example.audiotorrent.theme.ThemeAppearance
import com.example.audiotorrent.theme.ThemeCustomizationSection
import com.example.audiotorrent.theme.ThemeMode
import com.example.audiotorrent.ui.formatBytes
import com.example.audiotorrent.ui.formatDuration
import com.example.audiotorrent.ui.formatRate
import com.example.audiotorrent.ui.main.AboutDialog
import com.example.audiotorrent.ui.main.AppLinks
import com.example.audiotorrent.ui.main.ChangelogDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
  container: AppContainer,
  onOpenTorrent: (String) -> Unit,
  onOpenPlayer: () -> Unit = {},
  onOpenAudioBookBay: (AudioBookSource?) -> Unit = {},
  onOpenHistory: () -> Unit = {},
  onOpenBackup: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val torrents by container.library.collectAsStateWithLifecycle()
  val playbackState by container.playback.metaState.collectAsStateWithLifecycle()
  val historyRevision by container.playback.historyRevision.collectAsStateWithLifecycle()
  val backupRevision by container.backupRevision.collectAsStateWithLifecycle()
  val discoveryState by container.homeDiscovery.state.collectAsStateWithLifecycle()
  val themeAppearance by container.playback.readAlong.readerPreferences.themeAppearance.collectAsStateWithLifecycle()
  val activeTheme = themeAppearance.resolvePreset(isSystemInDarkTheme())
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  var historyItems by remember { mutableStateOf<List<ListeningHistoryItem>>(emptyList()) }
  var wishlistItems by remember { mutableStateOf<List<WishlistBook>>(emptyList()) }
  var streamingItemId by remember { mutableStateOf<String?>(null) }
  var filterOfflineOnly by remember { mutableStateOf(false) }

  var showAddDialog by remember { mutableStateOf(false) }
  var showAboutDialog by remember { mutableStateOf(false) }
  var showChangelogDialog by remember { mutableStateOf(false) }
  var showThemeDialog by remember { mutableStateOf(false) }
  val drawerState = rememberDrawerState(DrawerValue.Closed)
  val historyRowState = rememberLazyListState()
  val wishlistRowState = rememberLazyListState()
  val sourceChipsRowState = rememberLazyListState()
  val discoverRowState = rememberLazyListState()
  val uriHandler = LocalUriHandler.current
  var deleteCandidate by remember { mutableStateOf<TorrentUi?>(null) }
  var deleteDiskFiles by remember { mutableStateOf(false) }
  var magnet by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }

  var previewSheetOpen by remember { mutableStateOf(false) }
  var previewTitle by remember { mutableStateOf("") }
  var previewSourceLabel by remember { mutableStateOf("") }
  var previewCoverUrl by remember { mutableStateOf<String?>(null) }
  var previewData by remember { mutableStateOf<TorrentPreview?>(null) }
  var previewLoading by remember { mutableStateOf(false) }
  var previewError by remember { mutableStateOf<String?>(null) }
  var previewAddError by remember { mutableStateOf<String?>(null) }
  var previewAdding by remember { mutableStateOf(false) }
  var previewRetryAction by remember { mutableStateOf<(() -> Unit)?>(null) }
  var previewJob by remember { mutableStateOf<Job?>(null) }
  var previewSeq by remember { mutableLongStateOf(0L) }

  fun closePreview() {
    previewSeq++
    previewJob?.cancel()
    previewJob = null
    previewSheetOpen = false
    previewData = null
    previewError = null
    previewAddError = null
    previewLoading = false
    previewAdding = false
    previewRetryAction = null
  }

  fun openDiscoverPreview(book: AudioBookItem) {
    previewJob?.cancel()
    val seq = ++previewSeq
    previewTitle = book.title
    previewSourceLabel = book.source.label
    previewCoverUrl = book.coverUrl
    previewData = null
    previewError = null
    previewAddError = null
    previewLoading = true
    previewSheetOpen = true
    previewRetryAction = { openDiscoverPreview(book) }
    previewJob = scope.launch {
      try {
        val detail = container.catalog.detail(book)
        val result = container.inspectAudiobook(detail)
        if (seq != previewSeq) return@launch
        result
          .onSuccess { previewData = it }
          .onFailure { previewError = it.message ?: "Could not inspect this audiobook." }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (seq == previewSeq) {
          previewError = e.message ?: "Could not load this audiobook."
        }
      } finally {
        if (seq == previewSeq) {
          previewLoading = false
        }
      }
    }
  }

  fun openMagnetPreview(link: String) {
    previewJob?.cancel()
    val seq = ++previewSeq
    previewTitle = "Torrent preview"
    previewSourceLabel = "Magnet link"
    previewCoverUrl = null
    previewData = null
    previewError = null
    previewAddError = null
    previewLoading = true
    previewSheetOpen = true
    previewRetryAction = { openMagnetPreview(link) }
    previewJob = scope.launch {
      val result = container.engine.inspectMagnet(link)
      if (seq != previewSeq) return@launch
      result
        .onSuccess { previewData = it }
        .onFailure { previewError = it.message ?: "Couldn't inspect that magnet link." }
      previewLoading = false
    }
  }

  val totalStorageUsed = remember(torrents) { torrents.sumOf { it.doneBytes } }
  val displayedTorrents = remember(torrents, filterOfflineOnly) {
    if (filterOfflineOnly) torrents.filter { it.isFullyDownloaded } else torrents
  }

  fun refreshHistory() {
    scope.launch(Dispatchers.IO) {
      val items = container.database.getListeningHistory(10)
      withContext(Dispatchers.Main) {
        historyItems = items
      }
    }
  }

  fun refreshWishlist() {
    scope.launch(Dispatchers.IO) {
      val items = container.database.getWishlist()
      withContext(Dispatchers.Main) {
        wishlistItems = items
      }
    }
  }

  // Load history, wishlist and active homepage discovery feed on launch
  LaunchedEffect(Unit) {
    refreshHistory()
    refreshWishlist()
    container.homeDiscovery.ensureLoaded()
  }

  // Refresh history after persisted DB commits or track transitions (avoids racing async pause writes)
  LaunchedEffect(playbackState.infoHash, playbackState.fileIndex, historyRevision) {
    refreshHistory()
  }

  LaunchedEffect(backupRevision) {
    if (backupRevision > 0L) {
      refreshHistory()
      refreshWishlist()
    }
  }

  val filePicker =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri == null) return@rememberLauncherForActivityResult
      showAddDialog = false
      scope.launch {
        val bytes = withContext(Dispatchers.IO) {
          runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
          }.getOrNull()
        }
        if (bytes == null) {
          error = "Couldn't read that file."
          return@launch
        }
        container.engine
          .inspectTorrentBytes(bytes)
          .onSuccess { preview ->
            previewJob?.cancel()
            previewSeq++
            previewTitle = preview.title
            previewSourceLabel = preview.sourceLabel
            previewCoverUrl = preview.coverUrl
            previewData = preview
            previewError = null
            previewAddError = null
            previewLoading = false
            previewAdding = false
            previewRetryAction = null
            previewSheetOpen = true
          }
          .onFailure {
            error = it.message ?: "Couldn't read that .torrent file."
          }
      }
    }

  ModalNavigationDrawer(
    drawerState = drawerState,
    gesturesEnabled = drawerState.isOpen,
    drawerContent = {
      AppDrawerSheet(
        currentTheme = activeTheme,
        onOpenTheme = {
          scope.launch { drawerState.close() }
          showThemeDialog = true
        },
        onOpenHistory = {
          scope.launch { drawerState.close() }
          onOpenHistory()
        },
        onOpenSearch = {
          scope.launch { drawerState.close() }
          onOpenAudioBookBay(null)
        },
        onAddTorrent = {
          scope.launch { drawerState.close() }
          showAddDialog = true
        },
        onOpenBackup = {
          scope.launch { drawerState.close() }
          onOpenBackup()
        },
        onOpenChangelog = {
          scope.launch { drawerState.close() }
          showChangelogDialog = true
        },
        onOpenAbout = {
          scope.launch { drawerState.close() }
          showAboutDialog = true
        },
        onOpenUrl = { url ->
          scope.launch { drawerState.close() }
          uriHandler.openUri(url)
        },
      )
    },
  ) {
    Scaffold(
      modifier = modifier.safeDrawingPadding(),
      topBar = {
        TopAppBar(
          navigationIcon = {
            IconButton(
              onClick = { scope.launch { drawerState.open() } },
              modifier = Modifier.testTag("open-app-menu"),
            ) {
              Icon(
                Icons.Default.Menu,
                contentDescription = "Open menu",
                tint = MaterialTheme.colorScheme.onSurface,
              )
            }
          },
        title = {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
              painter = painterResource(R.drawable.app_logo),
              contentDescription = "AudioTorrent Icon",
              modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)),
            )
            Spacer(Modifier.width(10.dp))
            Column {
              Text("AudioTorrent", maxLines = 1, overflow = TextOverflow.Ellipsis)
              Text(
                "${torrents.size} book${if (torrents.size == 1) "" else "s"} in library · ${formatBytes(totalStorageUsed)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        },
        actions = {
          IconButton(onClick = { showThemeDialog = true }) {
            Icon(Icons.Default.Palette, contentDescription = "App theme")
          }
          IconButton(onClick = onOpenHistory) {
            Icon(Icons.Default.History, contentDescription = "Listening History")
          }
          IconButton(onClick = { onOpenAudioBookBay(null) }) {
            Icon(Icons.Default.Search, contentDescription = "Search audiobooks")
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.background,
          scrolledContainerColor = MaterialTheme.colorScheme.surface,
        ),
      )
    },
    bottomBar = {
      if (playbackState.hasMedia) {
        Card(
          modifier =
            Modifier.fillMaxWidth()
              .clickable(onClick = onOpenPlayer)
              .padding(horizontal = 16.dp, vertical = 8.dp),
          border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
          colors =
            CardDefaults.cardColors(
              containerColor = MaterialTheme.colorScheme.primaryContainer,
              contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        ) {
          MiniPlayerProgressBar(progressFlow = container.playback.progress)
          Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            if (!playbackState.coverUrl.isNullOrBlank()) {
              AsyncImage(
                model = playbackState.coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)),
              )
              Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
              Text(
                playbackState.title.ifBlank { "Now playing" },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              if (playbackState.subtitle.isNotBlank()) {
                Text(
                  playbackState.subtitle,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = { container.playback.togglePlayPause() }) {
              Icon(
                if (playbackState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
              )
            }
          }
        }
      }
    },
    floatingActionButton = {
      FloatingActionButton(
        onClick = { showAddDialog = true },
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
      ) {
        Icon(Icons.Default.Add, contentDescription = "Add torrent")
      }
    },
  ) { padding ->
    LazyColumn(
      modifier = Modifier.fillMaxSize().padding(padding),
      contentPadding = PaddingValues(bottom = 80.dp),
    ) {
      // 1. Hero Card: Continue Listening
      val latestHistory = historyItems.firstOrNull()
      if (latestHistory != null) {
        item(key = "hero-continue", contentType = "hero") {
          HeroContinueListeningCard(
            item = latestHistory,
            isPlaying = playbackState.isPlaying && playbackState.infoHash == latestHistory.infoHash,
            onResume = {
              if (playbackState.infoHash == latestHistory.infoHash && playbackState.hasMedia) {
                container.playback.togglePlayPause()
              } else {
                scope.launch {
                  container.playback.requestPlayback(
                    infoHash = latestHistory.infoHash,
                    fileIndex = latestHistory.fileIndex,
                  )
                }
              }
            },
            onClick = { onOpenTorrent(latestHistory.infoHash) },
            modifier = Modifier.padding(16.dp),
          )
        }
      }

      // 2. Listening History Carousel
      if (historyItems.size > 1) {
        item(key = "history-carousel", contentType = "carousel") {
          Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                "Listening History",
                style = MaterialTheme.typography.titleMedium,
              )
              TextButton(onClick = onOpenHistory) {
                Text("See all", style = MaterialTheme.typography.labelMedium)
              }
            }
            LazyRow(
              state = historyRowState,
              contentPadding = PaddingValues(horizontal = 16.dp),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              items(historyItems, key = { it.infoHash }, contentType = { "history-book" }) { hist ->
                HistoryBookCard(
                  item = hist,
                  onClick = { onOpenTorrent(hist.infoHash) },
                )
              }
            }
          }
        }
      }

      // 2.5. Want to Listen (Wishlist) Shelf
      if (wishlistItems.isNotEmpty()) {
        item(key = "wishlist-carousel", contentType = "carousel") {
          Column(modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
            Text(
              "Want to Listen",
              style = MaterialTheme.typography.titleMedium,
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyRow(
              state = wishlistRowState,
              contentPadding = PaddingValues(horizontal = 16.dp),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              items(wishlistItems, key = { it.infoHash }, contentType = { "wishlist-book" }) { item ->
                WishlistBookCard(
                  item = item,
                  onStart = {
                    scope.launch {
                      container.engine.addMagnet(item.magnetUri, item.coverUrl)
                        .onSuccess { hash -> onOpenTorrent(hash) }
                    }
                  },
                  onRemove = {
                    scope.launch(Dispatchers.IO) {
                      container.database.removeFromWishlist(item.infoHash)
                      refreshWishlist()
                    }
                  },
                )
              }
            }
          }
        }
      }

      // 3. Multi-Source Discovery Shelf (AudiobookBay, HDAudiobooks, LibriVox)
      item(key = "discover-shelf", contentType = "discover") {
        val activeSource = discoveryState.selectedSource
        val activeBooks = discoveryState.activeItems
        val isActiveLoading = discoveryState.isActiveLoading
        val activeError = discoveryState.activeError
        Column(modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = HomeDiscoveryFeed.sectionTitle(activeSource),
              style = MaterialTheme.typography.titleMedium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onOpenAudioBookBay(activeSource) }) {
              Text("See All →")
            }
          }

          LazyRow(
            state = sourceChipsRowState,
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 8.dp),
          ) {
            items(HomeDiscoveryFeed.ORDERED_SOURCES, key = { it.name }, contentType = { "source-chip" }) { source ->
              FilterChip(
                selected = activeSource == source,
                onClick = { container.homeDiscovery.selectSource(source) },
                label = { Text(source.label) },
                modifier = Modifier.testTag("home-source-${source.name}"),
              )
            }
          }

          when {
            isActiveLoading && activeBooks.isEmpty() -> {
              Box(
                modifier = Modifier.fillMaxWidth().height(216.dp),
                contentAlignment = Alignment.Center,
              ) {
                CircularProgressIndicator(strokeWidth = 2.dp)
              }
            }
            activeBooks.isEmpty() && activeError != null -> {
              Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(14.dp),
                  horizontalArrangement = Arrangement.spacedBy(12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      "${activeSource.label} unavailable",
                      style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                      activeError,
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                  FilledTonalButton(onClick = { container.homeDiscovery.refresh(activeSource) }) {
                    Text("Retry")
                  }
                }
              }
            }
            activeBooks.isEmpty() -> {
              Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(14.dp),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    "No titles loaded from ${activeSource.label} yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                  )
                  TextButton(onClick = { container.homeDiscovery.refresh(activeSource) }) {
                    Text("Refresh")
                  }
                }
              }
            }
            else -> {
              LazyRow(
                state = discoverRowState,
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
              ) {
                items(activeBooks, key = { "${it.source.name}:${it.providerId}" }, contentType = { "discover-book" }) { book ->
                  val bookKey = "${book.source.name}:${book.providerId}"
                  val isStreaming = streamingItemId == bookKey
                  DiscoverBookCard(
                    book = book,
                    isStreaming = isStreaming,
                    enabled = streamingItemId == null,
                    onStream = {
                      if (streamingItemId != null) return@DiscoverBookCard
                      openDiscoverPreview(book)
                    },
                  )
                }
              }
            }
          }
        }
      }

      // 5. My Audiobooks & Downloads
      item(key = "library-header", contentType = "section-header") {
        Column(modifier = Modifier.fillMaxWidth().padding(top = 20.dp, start = 16.dp, end = 16.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text("My Audiobooks", style = MaterialTheme.typography.titleMedium)
            FilterChip(
              selected = filterOfflineOnly,
              onClick = { filterOfflineOnly = !filterOfflineOnly },
              label = { Text("Downloaded Only") },
            )
          }
        }
      }

      if (displayedTorrents.isEmpty()) {
        item(key = "library-empty", contentType = "empty") {
          Box(
            modifier = Modifier.fillMaxWidth().padding(32.dp),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              if (filterOfflineOnly) "No fully downloaded offline books yet."
              else "No audiobooks added yet. Tap a book above to start streaming!",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      } else {
        items(displayedTorrents, key = { it.infoHash }, contentType = { "torrent-card" }) { torrent ->
          TorrentCard(
            torrent = torrent,
            onClick = { onOpenTorrent(torrent.infoHash) },
            onDelete = {
              deleteCandidate = torrent
              deleteDiskFiles = false
            },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
          )
        }
      }
    }
  }
  } // end ModalNavigationDrawer

  // Delete Confirmation Dialog
  deleteCandidate?.let { torrent ->
    AlertDialog(
      onDismissRequest = { deleteCandidate = null },
      title = { Text("Delete ${torrent.name}?") },
      text = {
        Column {
          Text("Are you sure you want to remove this audiobook from your library?")
          Spacer(Modifier.height(12.dp))
          Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
              checked = deleteDiskFiles,
              onCheckedChange = { deleteDiskFiles = it },
            )
            Spacer(Modifier.width(8.dp))
            Text("Also delete downloaded files from phone storage")
          }
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            val candidate = deleteCandidate ?: return@TextButton
            deleteCandidate = null
            scope.launch {
              container.removeBook(candidate.infoHash, deleteDiskFiles)
              refreshHistory()
            }
          },
        ) {
          Text("Delete", color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { deleteCandidate = null }) { Text("Cancel") }
      },
    )
  }

  // Add Torrent Dialog
  if (showAddDialog) {
    AlertDialog(
      onDismissRequest = { if (!busy) showAddDialog = false },
      title = { Text("Add torrent") },
      text = {
        Column {
          OutlinedTextField(
            value = magnet,
            onValueChange = { magnet = it },
            label = { Text("Magnet link") },
            placeholder = { Text("magnet:?xt=urn:btih:…") },
            minLines = 2,
            maxLines = 4,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
          )
          Spacer(Modifier.height(12.dp))
          TextButton(
            onClick = {
              filePicker.launch(arrayOf("application/x-bittorrent", "application/octet-stream"))
            },
            enabled = !busy,
          ) {
            Text("Choose a .torrent file…")
          }
          if (busy) {
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
              Spacer(Modifier.size(12.dp))
              Text("Fetching metadata…", style = MaterialTheme.typography.bodyMedium)
            }
          }
        }
      },
      confirmButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          TextButton(
            enabled = magnet.isNotBlank() && !busy,
            onClick = {
              val link = magnet.trim()
              showAddDialog = false
              magnet = ""
              openMagnetPreview(link)
            },
          ) {
            Text("Inspect")
          }
          TextButton(
            enabled = magnet.isNotBlank() && !busy,
            onClick = {
              val link = magnet.trim()
              scope.launch {
                busy = true
                container.engine
                  .addMagnet(link)
                  .onSuccess {
                    busy = false
                    showAddDialog = false
                    magnet = ""
                    onOpenTorrent(it)
                  }
                  .onFailure {
                    busy = false
                    error = it.message ?: "Couldn't add that magnet link."
                  }
              }
            },
          ) {
            Text("Add")
          }
        }
      },
      dismissButton = {
        TextButton(onClick = { showAddDialog = false }, enabled = !busy) { Text("Cancel") }
      },
    )
  }

  if (previewSheetOpen) {
    TorrentPreviewSheet(
      title = previewTitle,
      sourceLabel = previewSourceLabel,
      coverUrl = previewCoverUrl,
      preview = previewData,
      loading = previewLoading,
      error = previewError,
      addError = previewAddError,
      adding = previewAdding,
      onAdd = { preview ->
        val seq = previewSeq
        previewAdding = true
        previewAddError = null
        scope.launch {
          val result = container.addPreview(preview)
          if (seq != previewSeq) return@launch
          result
            .onSuccess { hash ->
              closePreview()
              onOpenTorrent(hash)
            }
            .onFailure {
              previewAdding = false
              previewAddError = it.message ?: "Could not add this torrent."
            }
        }
      },
      onRetry = previewRetryAction,
      onDismiss = { closePreview() },
    )
  }

  error?.let { message ->
    AlertDialog(
      onDismissRequest = { error = null },
      title = { Text("Notice") },
      text = { Text(message) },
      confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } },
    )
  }

  if (showAboutDialog) {
    AboutDialog(
      onDismiss = { showAboutDialog = false },
      onOpenChangelog = { showChangelogDialog = true },
    )
  }

  if (showChangelogDialog) {
    ChangelogDialog(
      onOpenReleases = {
        showChangelogDialog = false
        uriHandler.openUri(AppLinks.GITHUB_RELEASES)
      },
      onDismiss = { showChangelogDialog = false },
    )
  }

  if (showThemeDialog) {
    AppThemeDialog(
      appearance = themeAppearance,
      onModeChange = container.playback.readAlong.readerPreferences::setThemeMode,
      onSelectLightTheme = container.playback.readAlong.readerPreferences::setLightTheme,
      onSelectDarkTheme = container.playback.readAlong.readerPreferences::setDarkTheme,
      onAccentChange = container.playback.readAlong.readerPreferences::setThemeAccent,
      onOledChange = container.playback.readAlong.readerPreferences::setOledPureBlack,
      onContrastChange = container.playback.readAlong.readerPreferences::setTextContrast,
      onResetCustomizations = container.playback.readAlong.readerPreferences::resetThemeCustomizations,
      onDismiss = { showThemeDialog = false },
    )
  }
}

@Composable
private fun AppDrawerSheet(
  currentTheme: ReaderThemePreset,
  onOpenTheme: () -> Unit,
  onOpenHistory: () -> Unit,
  onOpenSearch: () -> Unit,
  onAddTorrent: () -> Unit,
  onOpenBackup: () -> Unit,
  onOpenChangelog: () -> Unit,
  onOpenAbout: () -> Unit,
  onOpenUrl: (String) -> Unit,
) {
  ModalDrawerSheet(
    modifier = Modifier.widthIn(max = 312.dp),
    windowInsets = DrawerDefaults.windowInsets,
    drawerContainerColor = MaterialTheme.colorScheme.surface,
    drawerContentColor = MaterialTheme.colorScheme.onSurface,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
      // Brand & Version Card
      Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onOpenChangelog),
      ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(
              painter = painterResource(R.drawable.app_logo),
              contentDescription = "AudioTorrent Logo",
              modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
            )
            Column(Modifier.weight(1f)) {
              Text(
                "AudioTorrent",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                "Audiobook Torrent & Read-Along",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = MaterialTheme.colorScheme.primaryContainer,
            ) {
              Text(
                "v${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
              )
            }
            Text(
              "Build ${BuildConfig.VERSION_CODE}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
              "Changelog →",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
              fontWeight = FontWeight.Medium,
            )
          }
        }
      }

      Spacer(Modifier.height(14.dp))
      Text(
        "Library & Appearance",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
      )

      val itemColors = NavigationDrawerItemDefaults.colors(
        unselectedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unselectedTextColor = MaterialTheme.colorScheme.onSurface,
      )

      NavigationDrawerItem(
        label = { Text("App Theme") },
        icon = { Icon(Icons.Default.Palette, contentDescription = null) },
        badge = {
          Text(
            currentTheme.label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
          )
        },
        selected = false,
        onClick = onOpenTheme,
        colors = itemColors,
      )
      NavigationDrawerItem(
        label = { Text("Listening History") },
        icon = { Icon(Icons.Default.History, contentDescription = null) },
        selected = false,
        onClick = onOpenHistory,
        colors = itemColors,
      )
      NavigationDrawerItem(
        label = { Text("Search Audiobooks") },
        icon = { Icon(Icons.Default.Search, contentDescription = null) },
        selected = false,
        onClick = onOpenSearch,
        colors = itemColors,
      )
      NavigationDrawerItem(
        label = { Text("Add Magnet / .torrent") },
        icon = { Icon(Icons.Default.AddCircleOutline, contentDescription = null) },
        selected = false,
        onClick = onAddTorrent,
        colors = itemColors,
      )
      NavigationDrawerItem(
        label = { Text("Export / Import") },
        icon = { Icon(Icons.Default.ImportExport, contentDescription = null) },
        selected = false,
        onClick = onOpenBackup,
        colors = itemColors,
      )

      Spacer(Modifier.height(6.dp))
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
      Spacer(Modifier.height(10.dp))

      Text(
        "App Info & Project",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
      )

      NavigationDrawerItem(
        label = { Text("What's New & Changelog") },
        icon = { Icon(Icons.Default.NewReleases, contentDescription = null) },
        badge = {
          Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Text(
              "v${BuildConfig.VERSION_NAME}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        },
        selected = false,
        onClick = onOpenChangelog,
        colors = itemColors,
      )
      NavigationDrawerItem(
        label = { Text("About AudioTorrent") },
        icon = { Icon(Icons.Default.Info, contentDescription = null) },
        selected = false,
        onClick = onOpenAbout,
        colors = itemColors,
      )
      NavigationDrawerItem(
        label = {
          Column {
            Text("GitHub Repository")
            Text(
              "github.com/rabit314/AudioTorrent",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        },
        icon = { Icon(Icons.Default.Code, contentDescription = null) },
        badge = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp)) },
        selected = false,
        onClick = { onOpenUrl(AppLinks.GITHUB_REPO) },
        colors = itemColors,
      )
      NavigationDrawerItem(
        label = {
          Column {
            Text("Latest Releases & APK")
            Text(
              "Download or verify builds",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        },
        icon = { Icon(Icons.Default.Download, contentDescription = null) },
        badge = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp)) },
        selected = false,
        onClick = { onOpenUrl(AppLinks.GITHUB_RELEASES) },
        colors = itemColors,
      )
      NavigationDrawerItem(
        label = { Text("Report Issue / Feedback") },
        icon = { Icon(Icons.Default.BugReport, contentDescription = null) },
        badge = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp)) },
        selected = false,
        onClick = { onOpenUrl(AppLinks.GITHUB_ISSUES) },
        colors = itemColors,
      )

      Spacer(Modifier.weight(1f))
      Spacer(Modifier.height(12.dp))
      Text(
        "AudioTorrent v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
      )
    }
  }
}

@Composable
private fun AppThemeDialog(
  appearance: ThemeAppearance,
  onModeChange: (ThemeMode) -> Unit,
  onSelectLightTheme: (ReaderThemePreset) -> Unit,
  onSelectDarkTheme: (ReaderThemePreset) -> Unit,
  onAccentChange: (ThemeAccent) -> Unit,
  onOledChange: (Boolean) -> Unit,
  onContrastChange: (TextContrast) -> Unit,
  onResetCustomizations: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("App theme") },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          "Applies seamlessly across the library, player, and reading pages.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ThemeCustomizationSection(
          appearance = appearance,
          onModeChange = onModeChange,
          onSelectLightTheme = onSelectLightTheme,
          onSelectDarkTheme = onSelectDarkTheme,
          onAccentChange = onAccentChange,
          onOledChange = onOledChange,
          onContrastChange = onContrastChange,
          onResetCustomizations = onResetCustomizations,
          compactPresets = false,
        )
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
  )
}

private val CardShape12 = RoundedCornerShape(12.dp)
private val CardShape16 = RoundedCornerShape(16.dp)
private val CoverShape8 = RoundedCornerShape(8.dp)
private val CoverShape10 = RoundedCornerShape(10.dp)
private val BadgeShape4 = RoundedCornerShape(4.dp)

@Composable
private fun HeroContinueListeningCard(
  item: ListeningHistoryItem,
  isPlaying: Boolean,
  onResume: () -> Unit,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val borderColor = remember(colors.outlineVariant) { colors.outlineVariant.copy(alpha = 0.7f) }
  Row(
    modifier = modifier
      .fillMaxWidth()
      .clip(CardShape16)
      .background(colors.surfaceContainerLow)
      .border(0.75.dp, borderColor, CardShape16)
      .clickable(onClick = onClick)
      .padding(16.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      modifier = Modifier.size(width = 80.dp, height = 110.dp).clip(CoverShape10).background(colors.surface),
      contentAlignment = Alignment.Center,
    ) {
      if (!item.coverUrl.isNullOrBlank()) {
        AsyncImage(
          model = item.coverUrl,
          contentDescription = item.bookTitle,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = colors.primary)
      }
    }

    Spacer(Modifier.width(16.dp))

    Column(modifier = Modifier.weight(1f)) {
      Text(
        "Continue Listening",
        style = MaterialTheme.typography.labelSmall,
        color = colors.primary,
      )
      Spacer(Modifier.height(4.dp))
      Text(
        item.bookTitle,
        style = MaterialTheme.typography.titleMedium,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Spacer(Modifier.height(8.dp))
      LinearProgressIndicator(
        progress = { item.progress },
        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
      )
      Spacer(Modifier.height(6.dp))
      val progressSummary = remember(item.progress, item.remainingMs) {
        val percent = (item.progress * 100).toInt()
        val remainingText = if (item.remainingMs > 0) "${formatDuration(item.remainingMs)} left" else ""
        "$percent% completed ${if (remainingText.isNotBlank()) "· $remainingText" else ""}"
      }
      Text(
        progressSummary,
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
      )
    }

    Spacer(Modifier.width(8.dp))

    FilledIconButton(
      onClick = onResume,
      modifier = Modifier.size(52.dp),
    ) {
      Icon(
        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
        contentDescription = if (isPlaying) "Pause" else "Play",
        modifier = Modifier.size(28.dp),
      )
    }
  }
}

@Composable
private fun HistoryBookCard(
  item: ListeningHistoryItem,
  onClick: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val borderColor = remember(colors.outlineVariant) { colors.outlineVariant.copy(alpha = 0.6f) }
  Column(
    modifier = Modifier
      .width(100.dp)
      .clip(CardShape12)
      .background(colors.surfaceContainerLow)
      .border(0.75.dp, borderColor, CardShape12)
      .clickable(onClick = onClick)
      .padding(8.dp),
  ) {
    Box(
      modifier = Modifier.fillMaxWidth().height(120.dp).clip(CoverShape8).background(colors.surface),
      contentAlignment = Alignment.Center,
    ) {
      if (!item.coverUrl.isNullOrBlank()) {
        AsyncImage(
          model = item.coverUrl,
          contentDescription = item.bookTitle,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = colors.primary)
      }
    }
    Spacer(Modifier.height(6.dp))
    LinearProgressIndicator(
      progress = { item.progress },
      modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
    )
    Spacer(Modifier.height(4.dp))
    Text(
      item.bookTitle,
      style = MaterialTheme.typography.labelMedium,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun DiscoverBookCard(
  book: AudioBookItem,
  isStreaming: Boolean,
  enabled: Boolean,
  onStream: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val borderColor = remember(colors.outlineVariant) { colors.outlineVariant.copy(alpha = 0.6f) }
  val badgeLabel = remember(book.format, book.source) {
    when {
      book.format.isNotBlank() -> book.format
      book.source == AudioBookSource.LIBRIVOX -> "Public"
      else -> ""
    }
  }
  Column(
    modifier = Modifier
      .width(136.dp)
      .clip(CardShape12)
      .background(colors.surfaceContainerLow)
      .border(0.75.dp, borderColor, CardShape12)
      .clickable(enabled = enabled, onClick = onStream)
      .padding(8.dp),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(150.dp)
        .clip(CoverShape8)
        .background(colors.surface),
      contentAlignment = Alignment.Center,
    ) {
      if (!book.coverUrl.isNullOrBlank()) {
        AsyncImage(
          model = book.coverUrl,
          contentDescription = book.title,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        Icon(
          Icons.AutoMirrored.Filled.MenuBook,
          contentDescription = null,
          tint = colors.primary,
        )
      }
    }
    Spacer(Modifier.height(6.dp))
    Text(
      book.title,
      style = MaterialTheme.typography.labelMedium,
      minLines = 2,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
    Text(
      book.author.ifBlank { " " },
      style = MaterialTheme.typography.labelSmall,
      color = colors.onSurfaceVariant,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(4.dp))
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (badgeLabel.isNotBlank()) {
        Text(
          text = badgeLabel,
          modifier = Modifier
            .weight(1f, fill = false)
            .background(colors.primaryContainer, BadgeShape4)
            .padding(horizontal = 5.dp, vertical = 2.dp),
          style = MaterialTheme.typography.labelSmall,
          color = colors.onPrimaryContainer,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      } else {
        Spacer(Modifier.width(1.dp))
      }
      Spacer(Modifier.width(4.dp))
      if (isStreaming) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
      } else {
        Box(
          modifier = Modifier
            .size(24.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onStream),
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Default.PlayArrow, contentDescription = "Stream", tint = colors.primary)
        }
      }
    }
  }
}

@Composable
private fun TorrentCard(
  torrent: TorrentUi,
  onClick: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val borderColor = remember(colors.outlineVariant) { colors.outlineVariant.copy(alpha = 0.65f) }
  val status = remember(
    torrent.state,
    torrent.isDirectHttp,
    torrent.totalBytes,
    torrent.doneBytes,
    torrent.peers,
    torrent.downloadRate,
  ) {
    buildString {
      append(torrent.state)
      if (!torrent.isDirectHttp || torrent.totalBytes > 0L) {
        append(" · ${formatBytes(torrent.doneBytes)} / ${formatBytes(torrent.totalBytes)}")
      } else if (torrent.doneBytes > 0L) {
        append(" · ${formatBytes(torrent.doneBytes)} offline")
      }
      if (torrent.peers > 0) append(" · ${torrent.peers} peers")
      if (torrent.downloadRate > 0) append(" · ↓ ${formatRate(torrent.downloadRate)}")
    }
  }
  Column(
    modifier = modifier
      .fillMaxWidth()
      .clip(CardShape12)
      .background(colors.surfaceContainerLow)
      .border(0.75.dp, borderColor, CardShape12)
      .clickable(onClick = onClick)
      .padding(14.dp),
  ) {
    Row(verticalAlignment = Alignment.Top) {
      if (!torrent.coverUrl.isNullOrBlank()) {
        AsyncImage(
          model = torrent.coverUrl,
          contentDescription = torrent.name,
          contentScale = ContentScale.Crop,
          modifier = Modifier.size(54.dp).clip(CoverShape8),
        )
        Spacer(Modifier.width(12.dp))
      }
      Column(modifier = Modifier.weight(1f)) {
        Text(
          torrent.name,
          style = MaterialTheme.typography.titleMedium,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Spacer(Modifier.size(8.dp))
      Text(
        "${(torrent.progress * 100).toInt()}%",
        style = MaterialTheme.typography.labelLarge,
        color = colors.primary,
      )
      Box(
        modifier = Modifier
          .size(28.dp)
          .clip(CircleShape)
          .clickable(role = Role.Button, onClick = onDelete),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          Icons.Default.Delete,
          contentDescription = "Delete",
          tint = colors.onSurfaceVariant,
          modifier = Modifier.size(20.dp),
        )
      }
    }

    Spacer(Modifier.height(8.dp))
    LinearProgressIndicator(
      progress = { torrent.progress },
      modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
    )
    Spacer(Modifier.height(8.dp))

    Text(
      status,
      style = MaterialTheme.typography.bodySmall,
      color = colors.onSurfaceVariant,
    )

    if (torrent.hasMetadata) {
      val audioCount = torrent.audioFiles.size
      val otherCount = torrent.nonAudioFiles.size
      val fileSummary = when {
        audioCount > 0 && otherCount > 0 ->
          "$audioCount audio chapter${if (audioCount == 1) "" else "s"} · $otherCount other file${if (otherCount == 1) "" else "s"}"
        audioCount > 0 ->
          "$audioCount audio chapter${if (audioCount == 1) "" else "s"}"
        otherCount > 0 ->
          "$otherCount file${if (otherCount == 1) "" else "s"}"
        else -> "0 files"
      }
      Text(
        fileSummary,
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
      )
    }

    torrent.error?.let {
      Spacer(Modifier.height(6.dp))
      Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error)
    }
  }
}

@Composable
private fun WishlistBookCard(
  item: WishlistBook,
  onStart: () -> Unit,
  onRemove: () -> Unit,
) {
  Card(
    modifier = Modifier.width(130.dp),
    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
  ) {
    Column(modifier = Modifier.padding(8.dp)) {
      Box(
        modifier = Modifier.fillMaxWidth().height(140.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
      ) {
        if (!item.coverUrl.isNullOrBlank()) {
          coil.compose.AsyncImage(
            model = item.coverUrl,
            contentDescription = item.title,
            modifier = Modifier.fillMaxSize(),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
          )
        } else {
          Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
      }
      Spacer(Modifier.height(6.dp))
      Text(
        item.title,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
        maxLines = 2,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
      )
      Spacer(Modifier.height(6.dp))
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        FilledTonalButton(
          onClick = onStart,
          contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
          modifier = Modifier.height(28.dp),
        ) {
          Text("Play", style = MaterialTheme.typography.labelSmall)
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
          Icon(
            Icons.Default.DeleteOutline,
            contentDescription = "Remove",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
          )
        }
      }
    }
  }
}

@Composable
private fun MiniPlayerProgressBar(progressFlow: StateFlow<PlaybackProgress>) {
  val progressState by progressFlow.collectAsStateWithLifecycle()
  if (progressState.durationMs > 0L) {
    val fraction = (progressState.positionMs.toFloat() / progressState.durationMs.toFloat()).coerceIn(0f, 1f)
    LinearProgressIndicator(
      progress = { fraction },
      modifier = Modifier.fillMaxWidth().height(2.dp),
      color = MaterialTheme.colorScheme.primary,
      trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.18f),
    )
  }
}
