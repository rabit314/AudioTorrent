package com.example.audiotorrent.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.FileSortOrder
import com.example.audiotorrent.data.ReadAlongAttachScope
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.WishlistBook
import com.example.audiotorrent.data.audiobookbay.AudioBookItem
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.catalog.AudiobookCatalog
import com.example.audiotorrent.data.filterTorrentFiles
import com.example.audiotorrent.data.lyrics.*
import com.example.audiotorrent.data.resolveReadAlongAttachScope
import com.example.audiotorrent.data.sortedByOrder
import com.example.audiotorrent.playback.PlaybackUi
import com.example.audiotorrent.theme.*
import com.example.audiotorrent.ui.formatBytes
import com.example.audiotorrent.ui.formatDuration
import com.example.audiotorrent.ui.formatRate
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI

sealed interface DesktopRoute {
  data object Library : DesktopRoute
  data class Search(val initialSource: AudioBookSource? = null) : DesktopRoute
  data object History : DesktopRoute
  data object Wishlist : DesktopRoute
  data class BookDetail(val infoHash: String) : DesktopRoute
  data object Player : DesktopRoute
}

@Composable
fun DesktopLibraryScreen(
  container: DesktopAppContainer,
  library: List<TorrentUi>,
  onOpenBook: (String) -> Unit,
  onOpenSearch: (AudioBookSource?) -> Unit,
  onPreviewAudiobook: (AudioBookItem) -> Unit,
  onResumePlay: (String, Int) -> Unit,
  onAddMagnetClick: () -> Unit,
  onImportTorrentClick: () -> Unit,
  onShowMessage: (String) -> Unit,
) {
  val discovery by container.homeDiscovery.state.collectAsState()
  val historyRev by container.playback.historyRevision.collectAsState()
  val backupRev by container.backupRevision.collectAsState()
  val latestPlayed = remember(library, historyRev, backupRev) { container.database.getLatestPlayedBook() }
  val recentHistory = remember(library, historyRev, backupRev) { container.database.getListeningHistory(8) }
  var pendingDelete by remember { mutableStateOf<TorrentUi?>(null) }

  LazyColumn(
    modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
    contentPadding = PaddingValues(vertical = 20.dp),
    verticalArrangement = Arrangement.spacedBy(20.dp),
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column {
          Text("AudioTorrent", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
          Text(
            "Portable Windows Edition · v${DesktopPaths.APP_VERSION}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = onImportTorrentClick) {
            Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Open .torrent")
          }
          Button(onClick = onAddMagnetClick) {
            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Add Magnet")
          }
        }
      }
    }

    if (latestPlayed != null) {
      item {
        Surface(
          shape = RoundedCornerShape(18.dp),
          color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
          modifier = Modifier.fillMaxWidth().clickable { onResumePlay(latestPlayed.infoHash, latestPlayed.fileIndex) },
        ) {
          Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            DesktopAsyncImage(
              source = latestPlayed.coverUrl,
              contentDescription = latestPlayed.bookTitle,
              modifier = Modifier.size(72.dp).clip(RoundedCornerShape(12.dp)),
              placeholder = {
                Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                  Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = MaterialTheme.colorScheme.primary)
                }
              },
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text("CONTINUE LISTENING", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
              Text(latestPlayed.bookTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
              LinearProgressIndicator(
                progress = { latestPlayed.progress },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
              )
              Text(
                "${formatDuration(latestPlayed.positionMs)} / ${formatDuration(latestPlayed.durationMs)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            FilledIconButton(onClick = { onResumePlay(latestPlayed.infoHash, latestPlayed.fileIndex) }) {
              Icon(Icons.Default.PlayArrow, "Resume")
            }
          }
        }
      }
    }

    // Multi-source Discover Shelf (AudiobookBay, HDAudiobooks, LibriVox)
    item {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val heading = when (discovery.selectedSource) {
            AudioBookSource.AUDIOBOOKBAY -> "Trending on AudiobookBay"
            AudioBookSource.HDAUDIOBOOKS -> "Latest on HDAudiobooks"
            AudioBookSource.LIBRIVOX -> "Browse LibriVox"
          }
          Text(heading, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          TextButton(onClick = { onOpenSearch(discovery.selectedSource) }) {
            Text("See All →")
          }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
          AudioBookSource.entries.forEach { src ->
            FilterChip(
              selected = discovery.selectedSource == src,
              onClick = { container.homeDiscovery.selectSource(src) },
              label = { Text(src.label) },
            )
          }
          IconButton(onClick = { container.homeDiscovery.refresh(discovery.selectedSource) }) {
            Icon(Icons.Default.Refresh, "Refresh feed", Modifier.size(18.dp))
          }
        }
        when {
          discovery.isActiveLoading && discovery.activeItems.isEmpty() -> {
            Box(Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) {
              CircularProgressIndicator()
            }
          }
          discovery.activeError != null && discovery.activeItems.isEmpty() -> {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(discovery.activeError.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = { container.homeDiscovery.refresh(discovery.selectedSource) }) { Text("Retry") }
              }
            }
          }
          else -> {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              items(discovery.activeItems.take(18), key = { "${it.source.name}:${it.providerId}" }) { item ->
                DiscoverCard(
                  item = item,
                  loading = false,
                  onClick = { onPreviewAudiobook(item) },
                )
              }
            }
          }
        }
      }
    }

    if (recentHistory.size > 1) {
      item {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text("Recent History", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
          LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(recentHistory.drop(1), key = { "${it.infoHash}:${it.fileIndex}" }) { h ->
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.width(220.dp).clickable { onResumePlay(h.infoHash, h.fileIndex) },
              ) {
                Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                  DesktopAsyncImage(h.coverUrl, h.bookTitle, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)))
                  Column(Modifier.weight(1f)) {
                    Text(h.bookTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${(h.progress * 100).toInt()}% complete", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                  }
                }
              }
            }
          }
        }
      }
    }

    // My Audiobooks Library
    item {
      Text("My Audiobooks (${library.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
    if (library.isEmpty()) {
      item {
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text("Your library is empty", style = MaterialTheme.typography.titleMedium)
            Text(
              "Pick a book from Discover above, search AudiobookBay / HDAudiobooks / LibriVox, or drop a .torrent file onto this window.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    } else {
      items(library, key = { it.infoHash }) { book ->
        LibraryBookCard(
          book = book,
          onClick = { onOpenBook(book.infoHash) },
          onDelete = { pendingDelete = book },
        )
      }
    }
  }

  pendingDelete?.let { target ->
    AlertDialog(
      onDismissRequest = { pendingDelete = null },
      title = { Text("Remove from library?") },
      text = { Text("Remove \"${target.name}\"? You can keep downloaded files or delete them from data\\.") },
      confirmButton = {
        Button(
          onClick = { container.deleteBook(target.infoHash, deleteFiles = true); pendingDelete = null },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        ) { Text("Remove + Delete files") }
      },
      dismissButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
          OutlinedButton(onClick = { container.deleteBook(target.infoHash, deleteFiles = false); pendingDelete = null }) { Text("Entry only") }
        }
      },
    )
  }
}

@Composable
private fun DiscoverCard(item: AudioBookItem, loading: Boolean, onClick: () -> Unit) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.width(156.dp).clickable(enabled = !loading, onClick = onClick),
  ) {
    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Box(Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(10.dp))) {
        DesktopAsyncImage(
          source = item.coverUrl,
          contentDescription = item.title,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
          placeholder = {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
              Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
            }
          },
        )
        if (loading) {
          Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp))
          }
        }
      }
      Text(item.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (item.author.isNotBlank()) {
        Text(item.author, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      Text(
        listOf(item.source.label, item.format).filter { it.isNotBlank() }.joinToString(" · "),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun LibraryBookCard(book: TorrentUi, onClick: () -> Unit, onDelete: () -> Unit) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
  ) {
    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      DesktopAsyncImage(
        source = book.coverUrl,
        contentDescription = book.name,
        modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)),
        placeholder = {
          Box(Modifier.size(64.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = MaterialTheme.colorScheme.primary)
          }
        },
      )
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(book.catalogTitle ?: book.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val badge = buildString {
          append(if (book.isDirectHttp) "Direct HTTP" else "Torrent")
          append(" · ")
          append(book.state)
          if (book.audioFiles.isNotEmpty() && book.nonAudioFiles.isNotEmpty()) {
            append(" · ${book.audioFiles.size} audio, ${book.nonAudioFiles.size} other")
          } else if (book.audioFiles.isEmpty() && book.files.isNotEmpty()) {
            append(" · ${book.files.size} files")
          }
          if (book.downloadRate > 0) append(" · ${formatRate(book.downloadRate)}")
          if (book.totalBytes > 0) append(" · ${formatBytes(book.doneBytes)} / ${formatBytes(book.totalBytes)}")
          if (!book.isDirectHttp && book.peers > 0) append(" · ${book.peers} peers")
        }
        Text(badge, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        LinearProgressIndicator(progress = { book.progress }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape))
        if (book.error != null) Text(book.error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 1)
      }
      IconButton(onClick = onDelete) {
        Icon(Icons.Default.DeleteOutline, "Remove", tint = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

@Composable
fun DesktopSearchScreen(
  container: DesktopAppContainer,
  initialSource: AudioBookSource?,
  onPreviewAudiobook: (AudioBookItem) -> Unit,
  onShowMessage: (String) -> Unit,
) {
  val scope = rememberCoroutineScope()
  var query by remember { mutableStateOf("") }
  var selectedSource by remember(initialSource) { mutableStateOf(initialSource) }
  var results by remember { mutableStateOf<List<AudioBookItem>>(emptyList()) }
  var searching by remember { mutableStateOf(false) }
  var errorText by remember { mutableStateOf<String?>(null) }
  var page by remember { mutableStateOf(1) }
  var hasMore by remember { mutableStateOf(false) }
  val backupRev by container.backupRevision.collectAsState()
  var recent by remember(backupRev) { mutableStateOf(container.database.getRecentSearches(8)) }
  val wishlistIds = remember(results, backupRev) { container.database.getWishlist().map { it.infoHash }.toSet() }
  var wishSet by remember { mutableStateOf(wishlistIds) }

  fun runSearch(targetPage: Int) {
    val q = query.trim()
    val srcList = if (selectedSource != null) listOf(selectedSource!!) else AudioBookSource.entries
    searching = true
    errorText = null
    if (q.isNotBlank() && targetPage == 1) {
      container.database.saveRecentSearch(q)
      recent = container.database.getRecentSearches(8)
    }
    scope.launch {
      val collected = ArrayList<AudioBookItem>()
      var anyMore = false
      var lastErr: String? = null
      srcList.forEach { src ->
        runCatching { container.catalog.page(src, q, targetPage) }
          .onSuccess { p ->
            collected += p.books
            if (p.hasMore) anyMore = true
          }
          .onFailure { lastErr = it.message }
      }
      val ranked = if (q.isBlank()) collected else AudiobookCatalog.rank(collected, q)
      results = if (targetPage == 1) ranked else (results + ranked).distinctBy { it.source to it.providerId }
      hasMore = anyMore
      page = targetPage
      if (results.isEmpty() && lastErr != null) errorText = lastErr
      searching = false
    }
  }

  Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("Search Audiobooks", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text("Search title or author across AudiobookBay, HDAudiobooks, LibriVox…") },
        singleLine = true,
        trailingIcon = {
          if (query.isNotEmpty()) {
            IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear") }
          }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { runSearch(1) }),
        modifier = Modifier.weight(1f),
      )
      Button(onClick = { runSearch(1) }, enabled = !searching, modifier = Modifier.height(54.dp)) {
        Icon(Icons.Default.Search, null)
        Spacer(Modifier.width(6.dp))
        Text("Search")
      }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      FilterChip(selected = selectedSource == null, onClick = { selectedSource = null }, label = { Text("All Sources") })
      AudioBookSource.entries.forEach { src ->
        FilterChip(selected = selectedSource == src, onClick = { selectedSource = src }, label = { Text(src.label) })
      }
    }

    if (recent.isNotEmpty()) {
      LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        items(recent) { term ->
          InputChip(
            selected = false,
            onClick = { query = term; runSearch(1) },
            label = { Text(term, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = {
              Box(
                Modifier.size(20.dp).clip(CircleShape).clickable {
                  container.database.deleteRecentSearch(term)
                  recent = container.database.getRecentSearches(8)
                },
                contentAlignment = Alignment.Center,
              ) { Icon(Icons.Default.Close, "Remove", Modifier.size(14.dp)) }
            },
          )
        }
      }
    }

    if (searching && results.isEmpty()) {
      Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    } else if (errorText != null && results.isEmpty()) {
      Text(errorText.orEmpty(), color = MaterialTheme.colorScheme.error)
    } else {
      LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(results, key = { "${it.source.name}:${it.providerId}:${it.detailUrl}" }) { item ->
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().clickable { onPreviewAudiobook(item) },
          ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              DesktopAsyncImage(item.coverUrl, item.title, Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)))
              Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                  listOf(item.author, item.source.label, item.format, item.fileSize).filter { it.isNotBlank() }.joinToString(" · "),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                )
              }
              IconButton(onClick = {
                scope.launch {
                  runCatching {
                    val detail = container.catalog.detail(item)
                    val wishId = detail.infoHash.ifBlank { item.providerId }
                    if (wishId in wishSet) {
                      container.database.removeFromWishlist(wishId)
                      wishSet = wishSet - wishId
                    } else {
                      container.database.addToWishlist(WishlistBook(wishId, item.title, item.author, item.coverUrl, detail.magnetUri.ifBlank { item.detailUrl }))
                      wishSet = wishSet + wishId
                    }
                  }.onFailure { onShowMessage(it.message ?: "Could not update wishlist.") }
                }
              }) {
                Icon(Icons.Default.BookmarkBorder, "Save to wishlist")
              }
            }
          }
        }
        if (hasMore) {
          item {
            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
              OutlinedButton(onClick = { runSearch(page + 1) }, enabled = !searching) {
                Text(if (searching) "Loading…" else "Load more")
              }
            }
          }
        }
      }
    }
  }
}

private enum class DesktopFileTypeFilter(val label: String) {
  ALL("All"),
  AUDIO("Audio"),
  OTHER("Other"),
}

private enum class DesktopPlayedFilter(val label: String) {
  ALL("All"),
  UNPLAYED("Unplayed"),
  PLAYED("Played"),
}

@Composable
fun DesktopBookDetailScreen(
  container: DesktopAppContainer,
  book: TorrentUi,
  onBack: () -> Unit,
  onPlayFile: (String, Int, List<AudioFile>) -> Unit,
  onShowMessage: (String) -> Unit,
  onOpenFile: (String, Int, List<AudioFile>) -> Unit = onPlayFile,
) {
  val scope = rememberCoroutineScope()
  val hasNonAudio = !book.isDirectHttp && book.nonAudioFiles.isNotEmpty()
  val hasAudio = book.audioFiles.isNotEmpty()

  val backupRev by container.backupRevision.collectAsState()
  var fileQuery by remember(book.infoHash) { mutableStateOf("") }
  var fileSortOrder by remember(book.infoHash, backupRev) {
    mutableStateOf(container.catalogMetadata.fileSortOrder(book.infoHash))
  }
  var fileTypeFilter by remember(book.infoHash) {
    mutableStateOf(
      when {
        !hasAudio && hasNonAudio -> DesktopFileTypeFilter.OTHER
        else -> DesktopFileTypeFilter.AUDIO
      }
    )
  }
  var playedFilter by remember(book.infoHash) { mutableStateOf(DesktopPlayedFilter.ALL) }
  var pendingDeleteFile by remember { mutableStateOf<AudioFile?>(null) }
  var pendingDeleteAll by remember { mutableStateOf(false) }

  // Non-audio file viewer, action dialog, tap-to-download-and-open, and Read-Along scope states
  var viewingFile by remember { mutableStateOf<Pair<AudioFile, File>?>(null) }
  var actionDialogFile by remember { mutableStateOf<Pair<AudioFile, File>?>(null) }
  var pendingOpenFileIndex by remember(book.infoHash) { mutableStateOf<Int?>(null) }
  var attachScopePrompt by remember { mutableStateOf<Pair<AudioFile, ReadAlongAttachScope>?>(null) }

  // Keep filter valid if metadata arrives asynchronously
  LaunchedEffect(hasAudio, hasNonAudio) {
    if (!hasNonAudio && fileTypeFilter != DesktopFileTypeFilter.AUDIO) {
      fileTypeFilter = DesktopFileTypeFilter.AUDIO
    } else if (!hasAudio && hasNonAudio && fileTypeFilter == DesktopFileTypeFilter.AUDIO) {
      fileTypeFilter = DesktopFileTypeFilter.OTHER
    }
  }

  val sortedAudio = remember(book.audioFiles, fileSortOrder) {
    book.audioFiles.sortedByOrder(fileSortOrder)
  }
  val sortedOther = remember(book.nonAudioFiles, fileSortOrder) {
    book.nonAudioFiles.sortedByOrder(fileSortOrder)
  }
  val sortedAll = remember(book.files, fileSortOrder) {
    book.files.sortedByOrder(fileSortOrder)
  }

  val playedCount = remember(sortedAudio) { sortedAudio.count { it.isPlayed } }
  val unplayedCount = sortedAudio.size - playedCount
  val hasAnyPlaybackProgress = remember(sortedAudio) { sortedAudio.any { it.isTouched } }

  LaunchedEffect(playedFilter, playedCount, unplayedCount) {
    if (playedFilter == DesktopPlayedFilter.PLAYED && playedCount == 0) playedFilter = DesktopPlayedFilter.ALL
    if (playedFilter == DesktopPlayedFilter.UNPLAYED && unplayedCount == 0) playedFilter = DesktopPlayedFilter.ALL
  }

  val baseList = remember(fileTypeFilter, sortedAll, sortedAudio, sortedOther, playedFilter) {
    val typed = when (fileTypeFilter) {
      DesktopFileTypeFilter.ALL -> sortedAll
      DesktopFileTypeFilter.AUDIO -> sortedAudio
      DesktopFileTypeFilter.OTHER -> sortedOther
    }
    if (fileTypeFilter == DesktopFileTypeFilter.OTHER || playedFilter == DesktopPlayedFilter.ALL) {
      typed
    } else {
      typed.filter { f ->
        if (!f.isAudio) true
        else when (playedFilter) {
          DesktopPlayedFilter.UNPLAYED -> !f.isPlayed
          DesktopPlayedFilter.PLAYED -> f.isPlayed
          DesktopPlayedFilter.ALL -> true
        }
      }
    }
  }
  val filteredFiles = remember(baseList, fileQuery) {
    filterTorrentFiles(baseList, fileQuery)
  }

  fun openNonAudioFile(file: AudioFile, preferViewer: Boolean = true) {
    if (!file.isDownloaded) {
      container.setFileWanted(book.infoHash, file.index, true)
      pendingOpenFileIndex = file.index
      onShowMessage("Downloading ${file.name}… will open automatically when finished.")
      return
    }
    container.resolveLocalTorrentFile(book.infoHash, file.index)
      .onSuccess { local ->
        if (preferViewer && file.canViewInApp) {
          viewingFile = file to local
        } else {
          actionDialogFile = file to local
        }
      }
      .onFailure { onShowMessage(it.message ?: "Could not open file.") }
  }

  // Auto-open a non-audio file once a tap-to-download finishes
  LaunchedEffect(book.files, pendingOpenFileIndex) {
    val idx = pendingOpenFileIndex ?: return@LaunchedEffect
    val target = book.files.firstOrNull { it.index == idx } ?: return@LaunchedEffect
    if (target.isDownloaded) {
      pendingOpenFileIndex = null
      container.resolveLocalTorrentFile(book.infoHash, target.index)
        .onSuccess { local ->
          if (target.canViewInApp) viewingFile = target to local
          else actionDialogFile = target to local
        }
        .onFailure { onShowMessage(it.message ?: "Could not open downloaded file.") }
    }
  }

  fun performAttachToReadAlong(fileMeta: AudioFile, targetIndices: Set<Int>) {
    scope.launch {
      container.attachTorrentFileToReadAlong(book.infoHash, targetIndices, fileMeta.index, fileMeta.name)
        .onSuccess { title ->
          onShowMessage("Attached \"$title\" to Read-Along (${targetIndices.size} ${if (targetIndices.size == 1) "track" else "tracks"}). Open Player to read along.")
        }
        .onFailure { err ->
          onShowMessage(err.message ?: "Could not attach file to Read-Along.")
        }
    }
  }

  fun triggerAttachToReadAlong(fileMeta: AudioFile) {
    val attachScope = resolveReadAlongAttachScope(book.audioFiles, fileMeta)
    if (attachScope.allAudioIndices.isEmpty()) {
      onShowMessage("This torrent has no audio tracks to attach Read-Along text to.")
      return
    }
    if (attachScope.hasDistinctFolderSubset) {
      attachScopePrompt = fileMeta to attachScope
    } else {
      performAttachToReadAlong(fileMeta, attachScope.allAudioIndices)
    }
  }

  fun saveCopyDialog(fileMeta: AudioFile, localFile: File) {
    val fd = FileDialog(null as Frame?, "Save Copy of ${fileMeta.name}", FileDialog.SAVE)
    fd.file = fileMeta.name
    fd.isVisible = true
    val chosen = fd.file ?: return
    val dest = File(fd.directory, chosen)
    scope.launch {
      DesktopTorrentFileActions.saveCopyToFile(localFile, dest)
        .onSuccess { bytes -> onShowMessage("Saved ${formatBytes(bytes)} to ${dest.absolutePath}") }
        .onFailure { onShowMessage(it.message ?: "Failed to save copy.") }
    }
  }

  fun pickResumeFile(): AudioFile? {
    if (sortedAudio.isEmpty()) return null
    val inProgress = sortedAudio.firstOrNull { it.savedPositionMs > 0L && !it.isPlayed }
    if (inProgress != null) return inProgress
    return sortedAudio.firstOrNull { !it.isPlayed } ?: sortedAudio.first()
  }

  Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
      DesktopAsyncImage(book.coverUrl, book.name, Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)))
      Column(Modifier.weight(1f)) {
        Text(book.catalogTitle ?: book.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val summary = buildString {
          append(if (book.isDirectHttp) "Direct HTTP" else "BitTorrent")
          append(" · ")
          append(book.state)
          if (book.totalBytes > 0L) append(" · ${formatBytes(book.doneBytes)} / ${formatBytes(book.totalBytes)}")
          if (hasNonAudio && hasAudio) append(" · ${book.audioFiles.size} audio, ${book.nonAudioFiles.size} other")
          else if (!hasAudio && book.files.isNotEmpty()) append(" · ${book.files.size} files")
        }
        Text(summary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      if (hasAudio) {
        Button(onClick = {
          val target = pickResumeFile() ?: return@Button
          onPlayFile(book.infoHash, target.index, sortedAudio)
        }) {
          Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
          Spacer(Modifier.width(4.dp))
          Text(if (hasAnyPlaybackProgress) "Resume" else "Play")
        }
      }
      if (!book.isFullyDownloaded) {
        OutlinedButton(onClick = { container.setAllFilesWanted(book.infoHash, true) }) { Text("Download all") }
      }
      if (book.files.any { it.downloadedBytes > 0L }) {
        OutlinedButton(onClick = { pendingDeleteAll = true }) { Text("Delete local files") }
      }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      OutlinedTextField(
        value = fileQuery,
        onValueChange = { fileQuery = it },
        placeholder = { Text(if (hasNonAudio) "Filter chapters or files…" else "Filter chapters / files…") },
        singleLine = true,
        trailingIcon = {
          if (fileQuery.isNotEmpty()) IconButton(onClick = { fileQuery = "" }) { Icon(Icons.Default.Close, "Clear") }
        },
        modifier = Modifier.weight(1f),
      )
      FilterChip(
        selected = fileSortOrder == FileSortOrder.NATURAL_PATH,
        onClick = {
          val next = if (fileSortOrder == FileSortOrder.TORRENT_ORDER) FileSortOrder.NATURAL_PATH else FileSortOrder.TORRENT_ORDER
          fileSortOrder = next
          container.catalogMetadata.saveFileSortOrder(book.infoHash, next)
          container.playback.updateQueueOrder(book.infoHash, book.audioFiles.sortedByOrder(next))
        },
        label = { Text(if (fileSortOrder == FileSortOrder.NATURAL_PATH) "Path / Name" else "Torrent Order") },
      )
    }

    // Filter chips: All / Audio / Other + All / Unplayed / Played
    if (hasNonAudio || hasAnyPlaybackProgress) {
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (hasNonAudio) {
          FilterChip(
            selected = fileTypeFilter == DesktopFileTypeFilter.ALL,
            onClick = { fileTypeFilter = DesktopFileTypeFilter.ALL },
            label = { Text("All (${book.files.size})") },
          )
          if (hasAudio) {
            FilterChip(
              selected = fileTypeFilter == DesktopFileTypeFilter.AUDIO,
              onClick = { fileTypeFilter = DesktopFileTypeFilter.AUDIO },
              label = { Text("Audio (${book.audioFiles.size})") },
            )
          }
          FilterChip(
            selected = fileTypeFilter == DesktopFileTypeFilter.OTHER,
            onClick = { fileTypeFilter = DesktopFileTypeFilter.OTHER },
            label = { Text("Other (${book.nonAudioFiles.size})") },
          )
        }
        if (hasAudio && hasAnyPlaybackProgress && fileTypeFilter != DesktopFileTypeFilter.OTHER) {
          if (hasNonAudio) {
            VerticalDivider(Modifier.height(22.dp), color = MaterialTheme.colorScheme.outlineVariant)
          }
          FilterChip(
            selected = playedFilter == DesktopPlayedFilter.ALL,
            onClick = { playedFilter = DesktopPlayedFilter.ALL },
            label = { Text("All tracks") },
          )
          if (unplayedCount > 0) {
            FilterChip(
              selected = playedFilter == DesktopPlayedFilter.UNPLAYED,
              onClick = { playedFilter = DesktopPlayedFilter.UNPLAYED },
              label = { Text("Unplayed ($unplayedCount)") },
            )
          }
          if (playedCount > 0) {
            FilterChip(
              selected = playedFilter == DesktopPlayedFilter.PLAYED,
              onClick = { playedFilter = DesktopPlayedFilter.PLAYED },
              label = { Text("Played ($playedCount)") },
            )
          }
        }
      }
    }

    val listHeading = when (fileTypeFilter) {
      DesktopFileTypeFilter.ALL -> if (fileQuery.isBlank()) "Files (${baseList.size})" else "Files (${filteredFiles.size} of ${baseList.size})"
      DesktopFileTypeFilter.AUDIO -> if (fileQuery.isBlank()) "Audio files (${baseList.size})" else "Audio files (${filteredFiles.size} of ${baseList.size})"
      DesktopFileTypeFilter.OTHER -> if (fileQuery.isBlank()) "Other files (${baseList.size})" else "Other files (${filteredFiles.size} of ${baseList.size})"
    }
    Text(listHeading, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

    val primaryColor = MaterialTheme.colorScheme.primary
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      items(filteredFiles, key = { it.index }) { file ->
        if (file.isAudio) {
          val fillRatio = file.playbackProgress
          val fillAlpha = if (file.isPlayed) 0.16f else 0.11f
          val borderStroke = if (file.isPlayed) {
            BorderStroke(1.dp, primaryColor.copy(alpha = 0.45f))
          } else if (file.isTouched) {
            BorderStroke(0.75.dp, primaryColor.copy(alpha = 0.30f))
          } else null

          Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = borderStroke,
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .clickable { onOpenFile(book.infoHash, file.index, sortedAudio) },
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                  if (fillRatio > 0f) {
                    val w = size.width * fillRatio.coerceIn(0f, 1f)
                    drawRect(color = primaryColor.copy(alpha = fillAlpha), topLeft = Offset.Zero, size = Size(w, size.height))
                    drawRect(color = primaryColor.copy(alpha = if (file.isPlayed) 0.85f else 0.65f), topLeft = Offset.Zero, size = Size(3.dp.toPx(), size.height))
                  }
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              IconButton(onClick = { onPlayFile(book.infoHash, file.index, sortedAudio) }) {
                Icon(Icons.Default.PlayArrow, "Play", tint = primaryColor)
              }
              Column(Modifier.weight(1f)) {
                Text(file.displayTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                  buildString {
                    if (file.size > 0) append("${formatBytes(file.downloadedBytes)} / ${formatBytes(file.size)}")
                    if (file.isPlayed) {
                      append(" · Played")
                    } else if (file.savedPositionMs > 0) {
                      append(" · Resume ${formatDuration(file.savedPositionMs)}")
                      if (file.savedDurationMs > 0) append(" / ${formatDuration(file.savedDurationMs)}")
                    }
                  },
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              IconButton(onClick = {
                container.setFilePlayed(book.infoHash, file.index, !file.isPlayed, file.savedDurationMs)
              }) {
                Icon(
                  imageVector = if (file.isPlayed) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                  contentDescription = if (file.isPlayed) "Mark unplayed" else "Mark played",
                  tint = if (file.isPlayed) primaryColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                  modifier = Modifier.size(20.dp),
                )
              }
              TextButton(onClick = { container.setFileWanted(book.infoHash, file.index, !file.isWanted) }) {
                Text(if (file.isDownloaded) "Saved" else if (file.isWanted) "Pause" else "Get")
              }
              if (file.downloadedBytes > 0L) {
                IconButton(onClick = { pendingDeleteFile = file }) {
                  Icon(Icons.Default.DeleteOutline, "Delete local file", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
              }
            }
          }
        } else {
          // Non-audio file row (images, PDFs, ebooks, text/NFO/SRT/LRC, video, archives, other)
          val waitingToOpen = pendingOpenFileIndex == file.index
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .clickable { openNonAudioFile(file, preferViewer = true) },
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Icon(
                imageVector = DesktopTorrentFileActions.iconForKind(file.fileKind),
                contentDescription = file.fileKind.label,
                tint = if (file.isDownloaded) primaryColor else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
              )
              Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(file.displayTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val statusText = buildString {
                  append(file.extension.ifBlank { file.fileKind.label })
                  if (file.size > 0L) append(" · ${formatBytes(file.size)}")
                  when {
                    file.isDownloaded -> append(if (file.canViewInApp) " · Ready to view" else " · Downloaded")
                    waitingToOpen -> append(" · Downloading ${(file.progress * 100).toInt()}% (will open)…")
                    file.isWanted -> append(" · Downloading ${(file.progress * 100).toInt()}%")
                    file.downloadedBytes > 0L -> append(" · Partial (${(file.progress * 100).toInt()}%)")
                    else -> append(" · Tap to download")
                  }
                }
                Text(statusText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
              if (file.isDownloaded && file.canAttachToReadAlong && hasAudio) {
                TextButton(onClick = { triggerAttachToReadAlong(file) }) {
                  Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(16.dp))
                  Spacer(Modifier.width(4.dp))
                  Text("Read-Along")
                }
              }
              if (file.isDownloaded) {
                TextButton(onClick = { openNonAudioFile(file, preferViewer = true) }) {
                  Text(if (file.canViewInApp) "View" else "Open")
                }
                IconButton(onClick = { openNonAudioFile(file, preferViewer = false) }) {
                  Icon(Icons.Default.MoreVert, "More actions")
                }
              } else {
                TextButton(onClick = {
                  val nextWanted = !file.isWanted
                  if (!nextWanted && pendingOpenFileIndex == file.index) pendingOpenFileIndex = null
                  container.setFileWanted(book.infoHash, file.index, nextWanted)
                }) {
                  Text(if (file.isWanted) "Pause" else "Get")
                }
              }
              if (file.downloadedBytes > 0L) {
                IconButton(onClick = { pendingDeleteFile = file }) {
                  Icon(Icons.Default.DeleteOutline, "Delete local file", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
              }
            }
          }
        }
      }
    }
  }

  viewingFile?.let { (fileMeta, localFile) ->
    DesktopTorrentFileViewerDialog(
      fileMeta = fileMeta,
      localFile = localFile,
      canAttachToReadAlong = fileMeta.canAttachToReadAlong && hasAudio,
      onAttachToReadAlong = {
        viewingFile = null
        triggerAttachToReadAlong(fileMeta)
      },
      onOpenExternal = {
        DesktopTorrentFileActions.openWithSystemApp(localFile, fileMeta.name)
          .onFailure { onShowMessage(it.message ?: "Could not open externally.") }
      },
      onRevealInExplorer = {
        DesktopTorrentFileActions.revealInExplorer(localFile)
          .onFailure { onShowMessage(it.message ?: "Could not open File Explorer.") }
      },
      onSaveCopy = { saveCopyDialog(fileMeta, localFile) },
      onDismiss = { viewingFile = null },
    )
  }

  actionDialogFile?.let { (fileMeta, localFile) ->
    DesktopOtherFileActionsDialog(
      file = fileMeta,
      hasAudioInTorrent = hasAudio,
      onViewInApp = { viewingFile = fileMeta to localFile },
      onAttachToReadAlong = { triggerAttachToReadAlong(fileMeta) },
      onOpenExternal = {
        DesktopTorrentFileActions.openWithSystemApp(localFile, fileMeta.name)
          .onFailure { onShowMessage(it.message ?: "Could not open externally.") }
      },
      onRevealInExplorer = {
        DesktopTorrentFileActions.revealInExplorer(localFile)
          .onFailure { onShowMessage(it.message ?: "Could not open File Explorer.") }
      },
      onSaveCopy = { saveCopyDialog(fileMeta, localFile) },
      onDeleteLocal = { pendingDeleteFile = fileMeta },
      onDismiss = { actionDialogFile = null },
    )
  }

  attachScopePrompt?.let { (fileMeta, attachScope) ->
    AlertDialog(
      onDismissRequest = { attachScopePrompt = null },
      title = { Text("Attach Read-Along text") },
      text = {
        Text(
          "\"${fileMeta.name}\" is inside folder \"${fileMeta.directory}\". Attach it only to the ${attachScope.matchingFolderIndices.size} audio tracks in this folder, or to all ${attachScope.allAudioIndices.size} audio tracks in the torrent?"
        )
      },
      confirmButton = {
        Button(onClick = {
          attachScopePrompt = null
          performAttachToReadAlong(fileMeta, attachScope.matchingFolderIndices)
        }) { Text("This folder (${attachScope.matchingFolderIndices.size})") }
      },
      dismissButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          TextButton(onClick = { attachScopePrompt = null }) { Text("Cancel") }
          OutlinedButton(onClick = {
            attachScopePrompt = null
            performAttachToReadAlong(fileMeta, attachScope.allAudioIndices)
          }) { Text("All tracks (${attachScope.allAudioIndices.size})") }
        }
      },
    )
  }

  pendingDeleteFile?.let { file ->
    AlertDialog(
      onDismissRequest = { pendingDeleteFile = null },
      title = { Text("Delete local file?") },
      text = { Text("Delete downloaded copy of \"${file.name}\"? The book, progress, and synced text stay in your library.") },
      confirmButton = {
        Button(
          onClick = { container.deleteLocalFiles(book.infoHash, setOf(file.index)); pendingDeleteFile = null },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        ) { Text("Delete file") }
      },
      dismissButton = { TextButton(onClick = { pendingDeleteFile = null }) { Text("Cancel") } },
    )
  }

  if (pendingDeleteAll) {
    AlertDialog(
      onDismissRequest = { pendingDeleteAll = false },
      title = { Text("Delete all local files?") },
      text = { Text("Remove all downloaded files for \"${book.name}\" without removing the torrent from your library?") },
      confirmButton = {
        Button(
          onClick = {
            container.deleteLocalFiles(book.infoHash, book.files.filter { it.downloadedBytes > 0L }.map { it.index }.toSet())
            pendingDeleteAll = false
          },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        ) { Text("Delete files") }
      },
      dismissButton = { TextButton(onClick = { pendingDeleteAll = false }) { Text("Cancel") } },
    )
  }
}

@Composable
fun DesktopPlayerScreen(
  container: DesktopAppContainer,
  playback: PlaybackUi,
  readAlong: ReadAlongState,
  onBack: () -> Unit,
  onShowMessage: (String) -> Unit,
) {
  val textSize by container.preferences.textSize.collectAsState()
  val fontFamilyPref by container.preferences.fontFamily.collectAsState()
  val spacingPref by container.preferences.lineSpacing.collectAsState()
  val appearance by container.preferences.themeAppearance.collectAsState()
  val syncMode by container.preferences.syncMode.collectAsState()
  val modelTier by container.preferences.speechModelTier.collectAsState()
  val systemDark = remember { DesktopPaths.detectWindowsDarkMode() }
  val activePreset = appearance.resolvePreset(systemDark)
  val palette = buildReaderPalette(activePreset, appearance.accent, appearance.oledPureBlack, appearance.textContrast)

  val listState = rememberLazyListState()
  var following by remember { mutableStateOf(true) }
  var showSearchDialog by remember { mutableStateOf(false) }
  var showSettingsDialog by remember { mutableStateOf(false) }
  var showSpeedDialog by remember { mutableStateOf(false) }
  var showQueueDialog by remember { mutableStateOf(false) }
  var showBookmarkDialog by remember { mutableStateOf(false) }
  var readerSearch by remember { mutableStateOf("") }
  var bookIdBeforeSearch by remember { mutableStateOf<String?>(null) }
  var importStartedInSearch by remember { mutableStateOf(false) }
  var handledNonce by remember { mutableStateOf(0L) }

  DisposableEffect(Unit) {
    container.readAlong.setReaderVisible(true)
    onDispose { container.readAlong.setReaderVisible(false) }
  }

  // Only auto-close Find Book Text when a DIFFERENT book attaches or an import finishes — never on Replace Edition search completion!
  LaunchedEffect(readAlong.bookId, readAlong.phase, readAlong.searching, showSearchDialog) {
    if (!showSearchDialog) return@LaunchedEffect
    if (readAlong.phase == ReadAlongPhase.LOADING && !readAlong.searching) {
      importStartedInSearch = true
    } else if (readAlong.bookId != null && (readAlong.bookId != bookIdBeforeSearch || importStartedInSearch) && !readAlong.searching && readAlong.phase != ReadAlongPhase.LOADING) {
      showSearchDialog = false
    }
  }

  // Open visible Edge WebView2 verification dialog when a source requests human check.
  LaunchedEffect(readAlong.interactiveAccessNonce) {
    val url = readAlong.accessUrl
    if (readAlong.interactiveAccessNonce > handledNonce && !url.isNullOrBlank()) {
      handledNonce = readAlong.interactiveAccessNonce
      DesktopSiteAccessDialog.open(
        url = url,
        isDownloadAccess = readAlong.isDownloadAccess,
        onResultHtml = { html, finalUrl -> container.readAlong.acceptRenderedSearch(html, finalUrl) },
      )
    }
  }

  fun pickBookFile() {
    val fd = FileDialog(null as Frame?, "Import Book Text (EPUB, PDF, FB2, TXT, LRC, SRT)", FileDialog.LOAD)
    fd.isVisible = true
    val fileName = fd.file ?: return
    val file = File(fd.directory, fileName)
    if (file.isFile) container.readAlong.importLocalFile(file)
  }

  fun exportFile(suggestedName: String, content: String) {
    val fd = FileDialog(null as Frame?, "Export Script", FileDialog.SAVE)
    fd.file = suggestedName
    fd.isVisible = true
    val fileName = fd.file ?: return
    val target = File(fd.directory, fileName)
    runCatching { target.writeText(content, Charsets.UTF_8) }
      .onSuccess { onShowMessage("Exported to ${target.absolutePath}") }
      .onFailure { onShowMessage(it.message ?: "Export failed.") }
  }

  val fontFamily = when (fontFamilyPref) {
    ReaderFontFamily.SERIF -> FontFamily.Serif
    else -> FontFamily.SansSerif
  }
  val lineExtra = when (spacingPref) {
    ReaderLineSpacing.COMPACT -> 4
    ReaderLineSpacing.RELAXED -> 14
    else -> 8
  }

  Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    // Top bar
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
      Column(Modifier.weight(1f)) {
        Text(playback.bookTitle.ifBlank { "Now Playing" }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(playback.chapterTitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      IconButton(onClick = { showBookmarkDialog = true }, enabled = playback.hasMedia) { Icon(Icons.Default.BookmarkAdd, "Add bookmark") }
      IconButton(onClick = { showQueueDialog = true }, enabled = playback.hasMedia) { Icon(Icons.Default.FormatListNumbered, "Chapters & bookmarks") }
    }

    // Main split view (Cover + Controls on left, Synchronized Read-Along on right)
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
      val wide = maxWidth >= 820.dp
      val readerPanel: @Composable (Modifier) -> Unit = { mod ->
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = palette.background,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = mod,
        ) {
          Column(Modifier.fillMaxSize()) {
            // Reader header row
            Row(
              modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 12.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              val statusLabel = when {
                readAlong.preparingAhead -> "Syncing…"
                readAlong.bookId == null -> "No text attached"
                readAlong.isScriptSource -> "Script · ${readAlong.matchedSentences} lines"
                else -> "Synced · ${readAlong.matchedSentences} lines"
              }
              AssistChip(
                onClick = { showSettingsDialog = true },
                label = { Text(statusLabel, style = MaterialTheme.typography.labelSmall) },
                leadingIcon = { Icon(Icons.Default.GraphicEq, null, Modifier.size(14.dp)) },
              )
              if (readAlong.bookId != null) {
                OutlinedTextField(
                  value = readerSearch,
                  onValueChange = { readerSearch = it },
                  placeholder = { Text("Find in text…", style = MaterialTheme.typography.labelSmall) },
                  singleLine = true,
                  modifier = Modifier.widthIn(max = 180.dp).height(46.dp),
                  textStyle = MaterialTheme.typography.bodySmall,
                )
              }
              Spacer(Modifier.weight(1f))
              if (readAlong.bookId != null) {
                FilterChip(selected = following, onClick = { following = !following }, label = { Text("Follow", style = MaterialTheme.typography.labelSmall) })
              }
              TextButton(onClick = {
                bookIdBeforeSearch = readAlong.bookId
                importStartedInSearch = false
                showSearchDialog = true
              }) {
                Text(if (readAlong.bookId == null) "Find book text" else "Replace edition")
              }
              IconButton(onClick = { showSettingsDialog = true }) {
                Icon(Icons.Default.Tune, "Text & Sync Settings", Modifier.size(18.dp))
              }
            }

            if (readAlong.paragraphs.isEmpty()) {
              Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                  when (readAlong.phase) {
                    ReadAlongPhase.LOADING -> {
                      CircularProgressIndicator()
                      Text(readAlong.message ?: "Loading…")
                    }
                    ReadAlongPhase.ERROR -> {
                      Text(readAlong.message ?: "Read-along error.", color = MaterialTheme.colorScheme.error)
                    }
                    else -> {
                      Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                      Text(
                        if (readAlong.isScriptSource) "Listening to generate transcript with Whisper…"
                        else "Attach an ebook or generate a transcript with pre-bundled Whisper models.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                      Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = {
                          bookIdBeforeSearch = readAlong.bookId
                          importStartedInSearch = false
                          showSearchDialog = true
                        }) { Text("Find book text") }
                        OutlinedButton(onClick = ::pickBookFile) { Text("Import file") }
                        OutlinedButton(onClick = { container.readAlong.startScriptGeneration() }) { Text("Generate script") }
                      }
                    }
                  }
                }
              }
            } else {
              val activeId = readAlong.lines.getOrNull(readAlong.activeLineIndex)?.id
              DesktopFlowingReader(
                paragraphs = readAlong.paragraphs,
                listState = listState,
                textSizeSp = textSize,
                lineSpacingExtraSp = lineExtra,
                fontFamily = fontFamily,
                palette = palette,
                activeSentenceId = activeId,
                following = following,
                searchQuery = readerSearch,
                onSentenceClick = { id ->
                  val line = readAlong.lines.firstOrNull { it.id == id }
                  if (line != null && line.isTimed) {
                    container.playback.seekTo(ReadAlongTimeline.seekPosition(line, readAlong.offsetMs))
                  }
                },
                onSentenceSyncHere = { id ->
                  container.readAlong.syncHere(id)
                  onShowMessage("Synced highlight to current audio position.")
                },
                modifier = Modifier.weight(1f),
              )
            }
          }
        }
      }

      val coverControlsPanel: @Composable (Modifier) -> Unit = { mod ->
        Column(
          modifier = mod.verticalScroll(rememberScrollState()),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 340.dp),
          ) {
            DesktopAsyncImage(
              source = playback.coverUrl,
              contentDescription = playback.bookTitle,
              contentScale = ContentScale.Fit,
              modifier = Modifier.fillMaxSize().padding(12.dp),
              placeholder = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                  Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
                }
              },
            )
          }

          // Seek slider
          var dragFraction by remember(playback.infoHash, playback.fileIndex) { mutableStateOf<Float?>(null) }
          val dur = playback.durationMs.coerceAtLeast(1L)
          val fraction = dragFraction ?: (playback.positionMs.toFloat() / dur).coerceIn(0f, 1f)
          Slider(
            value = fraction,
            onValueChange = { dragFraction = it },
            onValueChangeFinished = {
              dragFraction?.let { f -> container.playback.seekTo((f * playback.durationMs).toLong()) }
              dragFraction = null
            },
            enabled = playback.hasMedia && playback.durationMs > 0L,
            modifier = Modifier.fillMaxWidth(),
          )
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatDuration(dragFraction?.let { (it * playback.durationMs).toLong() } ?: playback.positionMs), style = MaterialTheme.typography.labelMedium)
            Text(formatDuration(playback.durationMs), style = MaterialTheme.typography.labelMedium)
          }

          // Transport controls
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { container.playback.previous() }, enabled = playback.hasPrevious || playback.positionMs > 3500L) {
              Icon(Icons.Default.SkipPrevious, "Previous")
            }
            FilledTonalIconButton(onClick = { container.playback.skipBy(-10_000L) }, enabled = playback.hasMedia) {
              Icon(Icons.Default.Replay10, "Back 10s")
            }
            FilledIconButton(
              onClick = { container.playback.togglePlayPause() },
              enabled = playback.hasMedia,
              modifier = Modifier.size(56.dp),
            ) {
              Icon(if (playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, if (playback.isPlaying) "Pause" else "Play", Modifier.size(30.dp))
            }
            FilledTonalIconButton(onClick = { container.playback.skipBy(30_000L) }, enabled = playback.hasMedia) {
              Icon(Icons.Default.Forward30, "Forward 30s")
            }
            IconButton(onClick = { container.playback.next() }, enabled = playback.hasNext) {
              Icon(Icons.Default.SkipNext, "Next")
            }
          }

          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { showSpeedDialog = true }) {
              Icon(Icons.Default.Speed, null, Modifier.size(18.dp))
              Spacer(Modifier.width(6.dp))
              Text("Speed ${playback.speed}×")
            }
            TextButton(onClick = { container.playback.toggleVoiceBoost() }) {
              Icon(Icons.Default.GraphicEq, null, Modifier.size(18.dp))
              Spacer(Modifier.width(6.dp))
              Text(if (playback.isVoiceBoost) "Boost on" else "Boost")
            }
          }

          if (playback.isBuffering) Text("Buffering audio…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          playback.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
          Text("Shortcuts: Space Play/Pause · ←/→ Skip −10s/+30s", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }

      if (wide) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
          coverControlsPanel(Modifier.width(340.dp).fillMaxHeight())
          readerPanel(Modifier.weight(1f).fillMaxHeight())
        }
      } else {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          readerPanel(Modifier.weight(1f).fillMaxWidth())
          coverControlsPanel(Modifier.fillMaxWidth().heightIn(max = 260.dp))
        }
      }
    }
  }

  // Find Book Text dialog (Randombook -> LibGen -> Z-Library -> WeLib -> Gutenberg, with subtle file sizes)
  if (showSearchDialog) {
    var searchTitle by remember { mutableStateOf(playback.bookTitle) }
    var searchAuthor by remember { mutableStateOf("") }
    var selectedProvider by remember { mutableStateOf(TextProvider.ALL) }
    AlertDialog(
      onDismissRequest = { showSearchDialog = false },
      title = { Text("Find book text") },
      text = {
        Column(Modifier.widthIn(min = 520.dp, max = 660.dp).heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(searchTitle, { searchTitle = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(searchAuthor, { searchAuthor = it }, label = { Text("Author (optional)") }, singleLine = true, modifier = Modifier.weight(0.7f))
          }
          Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextProvider.entries.forEach { p ->
              FilterChip(selected = selectedProvider == p, onClick = {
                selectedProvider = p
                if (searchTitle.isNotBlank()) container.readAlong.searchBooks(searchTitle, searchAuthor, p)
              }, label = { Text(p.label) })
            }
          }
          Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { container.readAlong.searchBooks(searchTitle, searchAuthor, selectedProvider) }, enabled = !readAlong.searching) {
              Text(if (readAlong.searching) "Searching…" else "Search")
            }
            OutlinedButton(onClick = ::pickBookFile) { Text("Import local file") }
            if (readAlong.accessPrompts.isNotEmpty()) {
              readAlong.accessPrompts.forEachIndexed { idx, prompt ->
                val openPrompt = {
                  if (!readAlong.isDownloadAccess) container.readAlong.clearPendingDownloadForSearch()
                  DesktopSiteAccessDialog.open(
                    url = prompt.url,
                    isDownloadAccess = readAlong.isDownloadAccess,
                    onResultHtml = { html, finalUrl -> container.readAlong.acceptRenderedSearch(html, finalUrl) },
                  )
                }
                if (readAlong.editions.isEmpty() && idx == 0) {
                  FilledTonalButton(onClick = openPrompt) { Text("Open ${prompt.provider.label}") }
                } else {
                  OutlinedButton(onClick = openPrompt) { Text("Open ${prompt.provider.label}") }
                }
              }
            } else {
              val accessUrl = readAlong.accessUrl
              if (!accessUrl.isNullOrBlank()) {
                OutlinedButton(onClick = {
                  DesktopSiteAccessDialog.open(
                    url = accessUrl,
                    isDownloadAccess = readAlong.isDownloadAccess,
                    onResultHtml = { html, finalUrl -> container.readAlong.acceptRenderedSearch(html, finalUrl) },
                  )
                }) { Text("Open site access") }
              }
            }
          }
          readAlong.lookupMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
          LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(readAlong.editions, key = { "${it.provider.name}:${it.catalogKey}:${it.url}" }) { ed ->
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().clickable { container.readAlong.downloadEdition(ed) },
              ) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                  DesktopAsyncImage(ed.coverUrl, ed.title, Modifier.size(40.dp, 54.dp).clip(RoundedCornerShape(6.dp)))
                  Column(Modifier.weight(1f)) {
                    Text(ed.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val meta = buildList {
                      add(ed.provider.label)
                      if (ed.author.isNotBlank()) add(ed.author)
                      if (ed.language.isNotBlank()) add(ed.language)
                      if (ed.format.isNotBlank()) add(ed.format.uppercase())
                      ed.sizeBytes?.takeIf { it > 0L }?.let { add(formatBytes(it)) }
                    }.joinToString(" · ")
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                  }
                  Text("Attach", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
              }
            }
          }
        }
      },
      confirmButton = { TextButton(onClick = { showSearchDialog = false }) { Text("Close") } },
    )
  }

  // Reader & Whisper Sync Settings dialog (shows all 3 pre-bundled models!)
  if (showSettingsDialog) {
    AlertDialog(
      onDismissRequest = { showSettingsDialog = false },
      title = { Text("Text & Whisper Sync Settings") },
      text = {
        Column(Modifier.widthIn(min = 460.dp).heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text("Whisper Speech Model (All 3 Pre-Bundled)", style = MaterialTheme.typography.labelLarge)
          SpeechModelTier.entries.forEach { tier ->
            val selected = modelTier == tier
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
              modifier = Modifier.fillMaxWidth().clickable { container.preferences.setSpeechModelTier(tier) },
            ) {
              Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = selected, onClick = { container.preferences.setSpeechModelTier(tier) })
                Column(Modifier.weight(1f)) {
                  Text("${tier.label} (${tier.modelTag})", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                  Text(tier.summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
              }
            }
          }
          HorizontalDivider()
          Text("Sync Ahead Horizon", style = MaterialTheme.typography.labelLarge)
          SyncMode.entries.forEach { mode ->
            Row(Modifier.fillMaxWidth().clickable {
              container.preferences.setSyncMode(mode)
              container.readAlong.onSyncModeChanged()
            }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
              RadioButton(selected = syncMode == mode, onClick = {
                container.preferences.setSyncMode(mode)
                container.readAlong.onSyncModeChanged()
              })
              Column {
                Text(mode.label, style = MaterialTheme.typography.bodyMedium)
                Text(mode.summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          }
          HorizontalDivider()
          Text("Text Size: ${textSize}sp", style = MaterialTheme.typography.labelLarge)
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { container.preferences.setTextSize(textSize - 2) }) { Text("A−") }
            OutlinedButton(onClick = { container.preferences.setTextSize(textSize + 2) }) { Text("A+") }
            OutlinedButton(onClick = { container.preferences.setFontFamily(if (fontFamilyPref == ReaderFontFamily.SERIF) ReaderFontFamily.SANS else ReaderFontFamily.SERIF) }) {
              Text(if (fontFamilyPref == ReaderFontFamily.SERIF) "Serif" else "Sans")
            }
          }
          if (readAlong.bookId != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedButton(onClick = { container.readAlong.adjustOffset(-500L) }) { Text("Sync −0.5s") }
              Text("${readAlong.offsetMs / 1000.0}s", Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.labelMedium)
              OutlinedButton(onClick = { container.readAlong.adjustOffset(500L) }) { Text("Sync +0.5s") }
              OutlinedButton(onClick = {
                container.readAlong.retryCurrentPassage()
                onShowMessage("Re-syncing current passage…")
              }) { Text("Re-sync passage") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedButton(onClick = {
                exportFile(ScriptExporter.suggestedFileName(playback.bookTitle, playback.chapterTitle, "txt"), container.readAlong.exportCurrentScriptTxt())
              }) { Text("Export .txt") }
              OutlinedButton(onClick = {
                exportFile(ScriptExporter.suggestedFileName(playback.bookTitle, playback.chapterTitle, "srt"), container.readAlong.exportCurrentScriptSrt())
              }) { Text("Export .srt") }
              OutlinedButton(onClick = {
                exportFile(ScriptExporter.suggestedFileName(playback.bookTitle, "full-script", "txt"), container.readAlong.exportWholeBookScriptTxt())
              }) { Text("Export book") }
            }
            TextButton(onClick = { container.readAlong.removeBookText(); showSettingsDialog = false }) {
              Text("Detach book text", color = MaterialTheme.colorScheme.error)
            }
          }
        }
      },
      confirmButton = { TextButton(onClick = { showSettingsDialog = false }) { Text("Done") } },
    )
  }

  if (showSpeedDialog) {
    var speed by remember { mutableStateOf(playback.speed) }
    AlertDialog(
      onDismissRequest = { showSpeedDialog = false },
      title = { Text("Playback Speed") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text("${String.format(java.util.Locale.US, "%.2f", speed)}×", style = MaterialTheme.typography.headlineSmall)
          Slider(value = speed, onValueChange = { speed = it }, valueRange = 0.5f..3.0f)
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f).forEach { preset ->
              FilterChip(selected = kotlin.math.abs(speed - preset) < 0.03f, onClick = { speed = preset }, label = { Text("${preset}×") })
            }
          }
        }
      },
      confirmButton = { Button(onClick = { container.playback.setSpeed(speed); showSpeedDialog = false }) { Text("Apply") } },
      dismissButton = { TextButton(onClick = { showSpeedDialog = false }) { Text("Cancel") } },
    )
  }

  if (showBookmarkDialog) {
    var note by remember { mutableStateOf("") }
    AlertDialog(
      onDismissRequest = { showBookmarkDialog = false },
      title = { Text("Add Bookmark at ${formatDuration(playback.positionMs)}") },
      text = { OutlinedTextField(note, { note = it }, label = { Text("Note (optional)") }, modifier = Modifier.fillMaxWidth()) },
      confirmButton = {
        Button(onClick = { container.playback.addBookmark(note); showBookmarkDialog = false }) { Text("Save") }
      },
      dismissButton = { TextButton(onClick = { showBookmarkDialog = false }) { Text("Cancel") } },
    )
  }

  if (showQueueDialog) {
    var tab by remember { mutableStateOf(0) }
    AlertDialog(
      onDismissRequest = { showQueueDialog = false },
      title = { Text("Chapters & Bookmarks") },
      text = {
        Column(Modifier.widthIn(min = 420.dp).heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Chapters (${playback.queue.size})") })
            FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Bookmarks (${playback.bookmarks.size})") })
          }
          LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (tab == 0) {
              items(playback.queue, key = { it.index }) { ch ->
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = if (ch.index == playback.fileIndex) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                  modifier = Modifier.fillMaxWidth().clickable {
                    playback.infoHash?.let { h -> container.playback.requestPlayback(h, ch.index, queueOverride = playback.queue) }
                    showQueueDialog = false
                  },
                ) {
                  Text(ch.displayTitle, Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
              }
            } else {
              items(playback.bookmarks, key = { it.id }) { bm ->
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = MaterialTheme.colorScheme.surfaceContainerLow,
                  modifier = Modifier.fillMaxWidth().clickable {
                    container.playback.jumpToBookmark(bm)
                    showQueueDialog = false
                  },
                ) {
                  Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                      Text("${bm.chapterTitle} · ${formatDuration(bm.positionMs)}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                      if (!bm.note.isNullOrBlank()) Text(bm.note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { container.playback.deleteBookmark(bm.id) }) { Icon(Icons.Default.DeleteOutline, "Delete", Modifier.size(16.dp)) }
                  }
                }
              }
            }
          }
        }
      },
      confirmButton = { TextButton(onClick = { showQueueDialog = false }) { Text("Close") } },
    )
  }
}

@Composable
fun DesktopHistoryScreen(
  container: DesktopAppContainer,
  onResume: (String, Int) -> Unit,
) {
  val historyRev by container.playback.historyRevision.collectAsState()
  val backupRev by container.backupRevision.collectAsState()
  var grouped by remember(historyRev, backupRev) { mutableStateOf(container.database.getOrganizedHistory()) }
  Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
      Text("Listening History", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
      if (grouped.isNotEmpty()) {
        TextButton(onClick = { container.database.clearAllHistory(); grouped = emptyMap() }) { Text("Clear all") }
      }
    }
    if (grouped.isEmpty()) {
      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("No listening history yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    } else {
      LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        grouped.forEach { (group, entries) ->
          item(key = "hdr:${group.name}") {
            Text(group.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
          }
          items(entries, key = { it.id }) { e ->
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              modifier = Modifier.fillMaxWidth().clickable { onResume(e.infoHash, e.fileIndex) },
            ) {
              Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DesktopAsyncImage(e.coverUrl, e.bookTitle, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f)) {
                  Text(e.bookTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                  Text("${e.fileName} · ${formatDuration(e.positionMs)} / ${formatDuration(e.durationMs)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                IconButton(onClick = { container.database.deleteHistoryEntry(e.id); grouped = container.database.getOrganizedHistory() }) {
                  Icon(Icons.Default.Close, "Remove", Modifier.size(16.dp))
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
fun DesktopWishlistScreen(
  container: DesktopAppContainer,
  onPreviewMagnet: (String, String, String?) -> Unit,
  onShowMessage: (String) -> Unit,
) {
  val backupRev by container.backupRevision.collectAsState()
  var itemsList by remember(backupRev) { mutableStateOf(container.database.getWishlist()) }
  Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("Want to Listen", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    if (itemsList.isEmpty()) {
      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("No saved books yet. Bookmark audiobooks from Search.", color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    } else {
      LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(itemsList, key = { it.infoHash }) { w ->
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth().clickable {
              if (w.magnetUri.startsWith("magnet:", ignoreCase = true)) {
                onPreviewMagnet(w.magnetUri, w.title, w.coverUrl)
              } else {
                onShowMessage("Open this book from Search to preview its chapters.")
              }
            },
          ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              DesktopAsyncImage(w.coverUrl, w.title, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))
              Column(Modifier.weight(1f)) {
                Text(w.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (w.author.isNotBlank()) Text(w.author, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
              IconButton(onClick = { container.database.removeFromWishlist(w.infoHash); itemsList = container.database.getWishlist() }) {
                Icon(Icons.Default.DeleteOutline, "Remove")
              }
            }
          }
        }
      }
    }
  }
}

@Composable
fun DesktopAboutDialog(onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("AudioTorrent Windows Portable · v${DesktopPaths.APP_VERSION}") },
    text = {
      Column(Modifier.widthIn(min = 420.dp).heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Strictly portable unzip-and-go edition (Build ${DesktopPaths.APP_BUILD}). All user data stays inside:", style = MaterialTheme.typography.bodySmall)
        Text(DesktopPaths.dataDir.absolutePath, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        Text("Bundled Whisper speech models (zero download needed): tiny.en-q8_0, base.en-q8_0, small.en-q5_1.", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("What's New in v0.9.1 (Matches Android v0.9.1)", style = MaterialTheme.typography.labelLarge)
        listOf(
          "v0.9.1: Major Export / Import (.atbackup) hardening across Android and Windows Desktop: live recalculated category counts when choosing specific books, Book vs App-wide section separation (Wishlist auto-unchecked on specific-book export), optional specific-book cherry-picking on Import, date+time export filenames (yyyy-MM-dd_HH-mm-ss), clean Read-Along Text vs Sync & Whisper Script splitting, zero empty sections or fake 'Included' badges, repeated embedded image preservation, deduplicated playback history upserts, disjoint Whisper script window merging, orphan prevention, URL/enum security validation, and lightweight zero-blob export previews.",
          "v0.9.0: Added cross-platform Export / Import (.atbackup v1) compatible with Android and Windows Desktop.",
          "v0.8.1: Clicking an audio chapter row now opens the Player paused (preserving play/pause state if that track is already loaded), while the Play button starts playback immediately. Bundled ffmpeg already decodes .m4b audiobooks with malformed 0x12 0x12 AAC AudioSpecificConfig headers.",
          "Added Randombook (randombook.org, libgen.pw, libgen.xyz) as a fast, zero-CAPTCHA book-text source using its native JSON API and direct EPUB/PDF/FB2/TXT downloads.",
          "Fixed All Sources missing Z-Library fallback prompt: all providers search concurrently without slow/dead LibGen mirrors starving Z-Library, bare 403 mirrors rotate cleanly, and clear 'Open Z-Library' / 'Open WeLib' buttons appear automatically when direct sources return nothing.",
          "Fixed Z-Library downloads & site access: raised streaming download timeouts (60s read, unbounded streaming call timeout), preserved all cookies, added fresh /dl/ link retry & daily-limit detection, and kept verification popups interactive for downloads.",
          "Maximum audiobook search recall (v0.7.2): AudiobookBay session warmup, quote sanitization, empty-page skip, and sparse-query broadening; LibriVox ^ prefix & fallback search; last-played-first My Audiobooks sorting; persistent Torrent Order vs Path / Name sorting synced with the player queue; and Audio default tab on mixed torrents.",
          "Read-Along sync reliability (v0.7.1): overlap-anchored word splicing, boundary-word recovery, unstitched/unhinted fallbacks, and multi-window 'Re-sync passage'.",
          "Includes all v0.7.0 desktop features: non-audio torrent viewers (zoomable images, PDFBox pages, CP437/UTF-16 text, EPUB/FB2 preview), 1-tap Read-Along attach, pre-add file preview, and proportional playback progress fill.",
        ).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { runCatching { Desktop.getDesktop().open(DesktopPaths.dataDir) } }) { Text("Open data folder") }
          OutlinedButton(onClick = { runCatching { Desktop.getDesktop().browse(URI("https://github.com/rabit314/AudioTorrent/releases")) } }) {
            Text("GitHub")
            Spacer(Modifier.width(4.dp))
            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(14.dp))
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
  )
}
