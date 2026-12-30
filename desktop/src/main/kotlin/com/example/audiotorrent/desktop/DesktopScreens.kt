package com.example.audiotorrent.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.FileSortOrder
import com.example.audiotorrent.data.ListeningHistoryItem
import com.example.audiotorrent.data.ReadAlongAttachScope
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.WishlistBook
import com.example.audiotorrent.data.audiobookbay.AudioBookDetail
import com.example.audiotorrent.data.audiobookbay.AudioBookItem
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.data.catalog.HomeDiscoveryFeed
import com.example.audiotorrent.data.filterTorrentFiles
import com.example.audiotorrent.data.resolveReadAlongAttachScope
import com.example.audiotorrent.data.sortedByOrder
import com.example.audiotorrent.playback.PlaybackUi
import com.example.audiotorrent.ui.formatBytes
import com.example.audiotorrent.ui.formatDuration
import com.example.audiotorrent.ui.formatRate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface DesktopRoute {
  data object Library : DesktopRoute
  data class Search(val initialSource: AudioBookSource? = null, val requestNonce: Long = 0L) : DesktopRoute
  data object History : DesktopRoute
  data object Wishlist : DesktopRoute
  data class BookDetail(val infoHash: String) : DesktopRoute
  data object Player : DesktopRoute
}

/** Matches Android `TorrentScreen.filePlayedFilterLabel()` for truthful Started/Active/Played chips. */
internal fun desktopPlayedFilterLabel(playedCount: Int, touchedCount: Int): String = when {
  playedCount > 0 && playedCount == touchedCount -> "Played ($playedCount)"
  playedCount > 0 -> "Active ($touchedCount)"
  else -> "Started ($touchedCount)"
}

@Composable
fun DesktopLibraryScreen(
  container: DesktopAppContainer,
  library: List<TorrentUi>,
  playback: PlaybackUi,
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
  var filterOfflineOnly by remember { mutableStateOf(false) }
  var libraryQuery by remember { mutableStateOf("") }

  val totalStorageUsed = remember(library) { library.sumOf { it.doneBytes } }
  val displayedBooks = remember(library, filterOfflineOnly, libraryQuery) {
    val base = if (filterOfflineOnly) library.filter { it.isFullyDownloaded } else library
    val q = libraryQuery.trim()
    if (q.isEmpty()) base else base.filter { b ->
      (b.catalogTitle ?: b.name).contains(q, ignoreCase = true) || b.name.contains(q, ignoreCase = true)
    }
  }

  val listState = rememberLazyListState()
  val discoverRowState = rememberLazyListState()
  val historyRowState = rememberLazyListState()

  BoxWithConstraints(Modifier.fillMaxSize()) {
    val twoColumnLibrary = maxWidth >= 860.dp

    DesktopVerticalScrollContainer(listState = listState, modifier = Modifier.fillMaxSize()) {
      LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
        contentPadding = PaddingValues(top = 18.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
      ) {
        // Header with library storage stats & add actions
        item(key = "header") {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text("Library", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
              Text(
                "${library.size} book${if (library.size == 1) "" else "s"} · ${formatBytes(totalStorageUsed)} stored · v${DesktopPaths.APP_VERSION}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedButton(onClick = onImportTorrentClick, modifier = Modifier.handPointer()) {
                Icon(Icons.Default.FolderOpen, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Open .torrent")
              }
              Button(onClick = onAddMagnetClick, modifier = Modifier.handPointer()) {
                Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add Magnet")
              }
            }
          }
        }

        // Continue Listening Hero Card
        if (latestPlayed != null) {
          item(key = "continue-hero") {
            val isActivelyPlaying = playback.isPlaying && playback.infoHash == latestPlayed.infoHash
            Surface(
              shape = RoundedCornerShape(16.dp),
              color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .handPointer()
                .clickable { onOpenBook(latestPlayed.infoHash) },
            ) {
              Row(
                Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
              ) {
                DesktopAsyncImage(
                  source = latestPlayed.coverUrl,
                  contentDescription = latestPlayed.bookTitle,
                  contentScale = ContentScale.Crop,
                  modifier = Modifier.size(76.dp).clip(RoundedCornerShape(10.dp)),
                  placeholder = {
                    Box(Modifier.size(76.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                      Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = MaterialTheme.colorScheme.primary)
                    }
                  },
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  Text(
                    "CONTINUE LISTENING",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                  )
                  Text(
                    latestPlayed.bookTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                  LinearProgressIndicator(
                    progress = { latestPlayed.progress },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                  )
                  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                      "${formatDuration(latestPlayed.positionMs)} / ${formatDuration(latestPlayed.durationMs)}",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (latestPlayed.remainingMs > 0L) {
                      Text(
                        "${formatDuration(latestPlayed.remainingMs)} left",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                  }
                }
                FilledIconButton(
                  onClick = {
                    if (playback.infoHash == latestPlayed.infoHash && playback.hasMedia) {
                      container.playback.togglePlayPause()
                    } else {
                      onResumePlay(latestPlayed.infoHash, latestPlayed.fileIndex)
                    }
                  },
                  modifier = Modifier.size(48.dp).handPointer(),
                ) {
                  Icon(
                    if (isActivelyPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (isActivelyPlaying) "Pause" else "Resume",
                    Modifier.size(24.dp),
                  )
                }
              }
            }
          }
        }

        // Multi-source Discover Shelf with hover arrows & crisp portrait book covers
        item(key = "discover") {
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                HomeDiscoveryFeed.sectionTitle(discovery.selectedSource),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
              )
              TextButton(onClick = { onOpenSearch(discovery.selectedSource) }, modifier = Modifier.handPointer()) {
                Text("See All →")
              }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
              HomeDiscoveryFeed.ORDERED_SOURCES.forEach { src ->
                FilterChip(
                  selected = discovery.selectedSource == src,
                  onClick = { container.homeDiscovery.selectSource(src) },
                  label = { Text(src.label) },
                )
              }
              DesktopTooltip("Refresh feed") {
                IconButton(
                  onClick = { container.homeDiscovery.refresh(discovery.selectedSource) },
                  modifier = Modifier.size(34.dp).handPointer(),
                ) {
                  Icon(Icons.Default.Refresh, "Refresh feed", Modifier.size(18.dp))
                }
              }
            }
            when {
              discovery.isActiveLoading && discovery.activeItems.isEmpty() -> {
                Box(Modifier.fillMaxWidth().height(230.dp), contentAlignment = Alignment.Center) {
                  CircularProgressIndicator(strokeWidth = 2.dp)
                }
              }
              discovery.activeError != null && discovery.activeItems.isEmpty() -> {
                Surface(
                  shape = RoundedCornerShape(12.dp),
                  color = MaterialTheme.colorScheme.surfaceContainerLow,
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                      discovery.activeError.orEmpty(),
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = { container.homeDiscovery.refresh(discovery.selectedSource) }) { Text("Retry") }
                  }
                }
              }
              else -> {
                DesktopHorizontalShelf(state = discoverRowState, itemSpacing = 12.dp) {
                  items(discovery.activeItems.take(20), key = { "${it.source.name}:${it.providerId}" }) { item ->
                    DiscoverCard(item = item, onClick = { onPreviewAudiobook(item) })
                  }
                }
              }
            }
          }
        }

        // Recent History Horizontal Shelf
        if (recentHistory.size > 1) {
          item(key = "recent-history") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Text("Recently Played", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
              DesktopHorizontalShelf(state = historyRowState, itemSpacing = 10.dp) {
                items(recentHistory.drop(1), key = { "${it.infoHash}:${it.fileIndex}" }) { h ->
                  RecentHistoryChipCard(
                    item = h,
                    onClick = { onOpenBook(h.infoHash) },
                    onPlay = { onResumePlay(h.infoHash, h.fileIndex) },
                  )
                }
              }
            }
          }
        }

        // My Audiobooks Header + Filter
        item(key = "library-heading") {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              "My Audiobooks (${displayedBooks.size})",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            if (library.size > 4) {
              OutlinedTextField(
                value = libraryQuery,
                onValueChange = { libraryQuery = it },
                placeholder = { Text("Filter library…", style = MaterialTheme.typography.bodySmall) },
                singleLine = true,
                trailingIcon = {
                  if (libraryQuery.isNotEmpty()) {
                    IconButton(onClick = { libraryQuery = "" }, modifier = Modifier.size(24.dp)) {
                      Icon(Icons.Default.Close, "Clear", Modifier.size(16.dp))
                    }
                  }
                },
                modifier = Modifier.width(220.dp).trackDesktopTextInputFocus(),
              )
            }
            FilterChip(
              selected = filterOfflineOnly,
              onClick = { filterOfflineOnly = !filterOfflineOnly },
              label = { Text("Downloaded Only") },
            )
          }
        }

        if (displayedBooks.isEmpty()) {
          item(key = "library-empty") {
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                Modifier.padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                  if (filterOfflineOnly) "No fully downloaded books yet"
                  else if (libraryQuery.isNotBlank()) "No books match \"$libraryQuery\""
                  else "Your library is empty",
                  style = MaterialTheme.typography.titleMedium,
                )
                Text(
                  "Pick an audiobook from Discover above, search AudiobookBay / HDAudiobooks / LibriVox, or drop a .torrent or .atbackup file onto this window.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  textAlign = TextAlign.Center,
                )
              }
            }
          }
        } else if (twoColumnLibrary) {
          val rows = displayedBooks.chunked(2)
          items(rows, key = { pair -> pair.joinToString("|") { it.infoHash } }) { rowBooks ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              rowBooks.forEach { book ->
                LibraryBookCard(
                  book = book,
                  isPlayingNow = playback.infoHash == book.infoHash && playback.hasMedia,
                  onClick = { onOpenBook(book.infoHash) },
                  onPlay = {
                    val target = pickResumeAudioFile(book.audioFiles.sortedByOrder(container.catalogMetadata.fileSortOrder(book.infoHash)))
                    if (target != null) onResumePlay(book.infoHash, target.index) else onOpenBook(book.infoHash)
                  },
                  onDelete = { pendingDelete = book },
                  modifier = Modifier.weight(1f),
                )
              }
              if (rowBooks.size == 1) Spacer(Modifier.weight(1f))
            }
          }
        } else {
          items(displayedBooks, key = { it.infoHash }) { book ->
            LibraryBookCard(
              book = book,
              isPlayingNow = playback.infoHash == book.infoHash && playback.hasMedia,
              onClick = { onOpenBook(book.infoHash) },
              onPlay = {
                val target = pickResumeAudioFile(book.audioFiles.sortedByOrder(container.catalogMetadata.fileSortOrder(book.infoHash)))
                if (target != null) onResumePlay(book.infoHash, target.index) else onOpenBook(book.infoHash)
              },
              onDelete = { pendingDelete = book },
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }
      }
    }
  }

  pendingDelete?.let { target ->
    AlertDialog(
      onDismissRequest = { pendingDelete = null },
      title = { Text("Remove from library?") },
      text = { Text("Remove \"${target.catalogTitle ?: target.name}\"? You can keep downloaded files or delete them from data\\.") },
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

private fun pickResumeAudioFile(sortedAudio: List<AudioFile>): AudioFile? {
  if (sortedAudio.isEmpty()) return null
  return sortedAudio.firstOrNull { it.savedPositionMs > 0L && !it.isPlayed }
    ?: sortedAudio.firstOrNull { !it.isPlayed }
    ?: sortedAudio.first()
}

@Composable
private fun DiscoverCard(item: AudioBookItem, onClick: () -> Unit) {
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.width(142.dp).clip(RoundedCornerShape(12.dp)).handPointer().clickable(onClick = onClick),
  ) {
    Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Box(
        Modifier
          .fillMaxWidth()
          .height(182.dp)
          .clip(RoundedCornerShape(8.dp))
          .background(MaterialTheme.colorScheme.surfaceContainerHigh),
      ) {
        DesktopAsyncImage(
          source = item.coverUrl,
          contentDescription = item.title,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
          placeholder = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
            }
          },
        )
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
private fun RecentHistoryChipCard(
  item: ListeningHistoryItem,
  onClick: () -> Unit,
  onPlay: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.width(260.dp).clip(RoundedCornerShape(12.dp)).handPointer().clickable(onClick = onClick),
  ) {
    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      DesktopAsyncImage(
        source = item.coverUrl,
        contentDescription = item.bookTitle,
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(44.dp, 62.dp).clip(RoundedCornerShape(6.dp)),
        placeholder = {
          Box(Modifier.size(44.dp, 62.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
          }
        },
      )
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(item.bookTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        LinearProgressIndicator(progress = { item.progress }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape))
        Text(
          if (item.remainingMs > 0L) "${formatDuration(item.remainingMs)} left" else "${(item.progress * 100).toInt()}%",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      FilledTonalIconButton(onClick = onPlay, modifier = Modifier.size(34.dp).handPointer()) {
        Icon(Icons.Default.PlayArrow, "Resume", Modifier.size(18.dp))
      }
    }
  }
}

@Composable
private fun LibraryBookCard(
  book: TorrentUi,
  isPlayingNow: Boolean,
  onClick: () -> Unit,
  onPlay: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(
      1.dp,
      if (isPlayingNow) MaterialTheme.colorScheme.primary.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outlineVariant,
    ),
    modifier = modifier.clip(RoundedCornerShape(12.dp)).handPointer().clickable(onClick = onClick),
  ) {
    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      DesktopAsyncImage(
        source = book.coverUrl,
        contentDescription = book.name,
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(52.dp, 74.dp).clip(RoundedCornerShape(8.dp)),
        placeholder = {
          Box(Modifier.size(52.dp, 74.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = MaterialTheme.colorScheme.primary)
          }
        },
      )
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            book.catalogTitle ?: book.name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (isPlayingNow) {
            Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primaryContainer) {
              Text(
                "Active",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
              )
            }
          }
        }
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
      if (book.audioFiles.isNotEmpty()) {
        DesktopTooltip("Play / Resume") {
          FilledTonalIconButton(onClick = onPlay, modifier = Modifier.size(34.dp).handPointer()) {
            Icon(Icons.Default.PlayArrow, "Play", Modifier.size(18.dp))
          }
        }
      }
      DesktopTooltip("Remove from library") {
        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp).handPointer()) {
          Icon(Icons.Default.DeleteOutline, "Remove", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
  }
}

@Composable
fun DesktopSearchScreen(
  container: DesktopAppContainer,
  initialSource: AudioBookSource?,
  requestNonce: Long,
  onPreviewAudiobook: (AudioBookItem) -> Unit,
  onPreviewDetail: (AudioBookDetail) -> Unit,
  onAddedBook: (String) -> Unit,
  onShowMessage: (String) -> Unit,
) {
  val searchState by container.catalogSearch.state.collectAsState()
  val wishlist by container.wishlist.collectAsState()
  val backupRev by container.backupRevision.collectAsState()
  val scope = rememberCoroutineScope()

  var query by remember { mutableStateOf(searchState.query) }
  var recent by remember(backupRev) { mutableStateOf(container.database.getRecentSearches(10)) }
  var selectedBook by remember { mutableStateOf<AudioBookItem?>(null) }
  var selectedDetail by remember { mutableStateOf<AudioBookDetail?>(null) }
  var detailError by remember { mutableStateOf<String?>(null) }
  var addingDirect by remember { mutableStateOf(false) }

  val wishSet = remember(wishlist) { wishlist.map { it.infoHash }.toSet() }
  val listState = rememberLazyListState()

  fun submit(q: String = query, src: AudioBookSource? = searchState.source) {
    val trimmed = q.trim()
    container.catalogSearch.search(trimmed, src)
    if (trimmed.isNotBlank()) {
      container.database.saveRecentSearch(trimmed)
      recent = container.database.getRecentSearches(10)
    }
  }

  // Auto-load results immediately when navigated from "See All →" or first visit!
  LaunchedEffect(initialSource, requestNonce) {
    if (initialSource != null) {
      query = ""
      container.catalogSearch.search("", initialSource)
    } else if (!searchState.started) {
      query = ""
      container.catalogSearch.search("", null)
    }
  }

  // Load book detail sheet when user clicks a search result
  LaunchedEffect(selectedBook) {
    selectedDetail = null
    detailError = null
    addingDirect = false
    val item = selectedBook ?: return@LaunchedEffect
    try {
      selectedDetail = container.catalog.detail(item)
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      detailError = t.message ?: "Could not load audiobook details."
    }
  }

  Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("Search Audiobooks", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text("Search title or author across AudiobookBay, HDAudiobooks, LibriVox…") },
        singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(18.dp)) },
        trailingIcon = {
          if (query.isNotEmpty()) {
            IconButton(onClick = { query = "" }, modifier = Modifier.handPointer()) { Icon(Icons.Default.Close, "Clear", Modifier.size(18.dp)) }
          }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }),
        modifier = Modifier.weight(1f).trackDesktopTextInputFocus(),
      )
      Button(
        onClick = { submit() },
        enabled = searchState.loading.isEmpty(),
        modifier = Modifier.height(52.dp).handPointer(),
      ) {
        Text("Search")
      }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      FilterChip(
        selected = searchState.source == null,
        onClick = { submit(query, null) },
        label = { Text("All Sources") },
      )
      AudioBookSource.entries.forEach { src ->
        FilterChip(
          selected = searchState.source == src,
          onClick = { submit(query, src) },
          label = { Text(src.label) },
        )
      }
    }

    if (recent.isNotEmpty()) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
          items(recent, key = { it }) { term ->
            InputChip(
              selected = searchState.query == term,
              onClick = { query = term; submit(term) },
              label = { Text(term, maxLines = 1, overflow = TextOverflow.Ellipsis) },
              trailingIcon = {
                Box(
                  Modifier.size(20.dp).clip(CircleShape).handPointer().clickable {
                    container.database.deleteRecentSearch(term)
                    recent = container.database.getRecentSearches(10)
                  },
                  contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Close, "Remove", Modifier.size(14.dp)) }
              },
            )
          }
        }
        TextButton(onClick = {
          container.database.clearRecentSearches()
          recent = emptyList()
        }) { Text("Clear recent") }
      }
    }

    if (searchState.loading.isNotEmpty()) {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(
          "Searching ${searchState.loading.joinToString { it.label }}…",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    DesktopVerticalScrollContainer(listState = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
      LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(end = 10.dp, bottom = 12.dp)) {
        searchState.errors.forEach { (src, msg) ->
          item(key = "err:${src.name}") {
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${src.label}: $msg", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                TextButton(onClick = { container.catalogSearch.retry(src) }) { Text("Retry ${src.label}") }
              }
            }
          }
        }

        items(searchState.books, key = { "${it.source.name}:${it.providerId}:${it.detailUrl}" }) { item ->
          val isSaved = item.providerId in wishSet
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).handPointer().clickable { selectedBook = item },
          ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              DesktopAsyncImage(
                source = item.coverUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(52.dp, 74.dp).clip(RoundedCornerShape(6.dp)),
                placeholder = {
                  Box(Modifier.size(52.dp, 74.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                  }
                },
              )
              Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (item.author.isNotBlank()) {
                  Text(item.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                  listOf(item.source.label, item.language, item.format, item.fileSize).filter { it.isNotBlank() }.joinToString(" · "),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.primary,
                  maxLines = 1,
                )
              }
              OutlinedButton(onClick = { onPreviewAudiobook(item) }, modifier = Modifier.handPointer()) {
                Text("Inspect")
              }
              DesktopTooltip(if (isSaved) "Remove from Wishlist" else "Save to Wishlist") {
                IconButton(
                  onClick = {
                    scope.launch {
                      runCatching {
                        val detail = container.catalog.detail(item)
                        val wishId = detail.infoHash.ifBlank { item.providerId }
                        if (wishId in wishSet || item.providerId in wishSet) {
                          container.removeFromWishlist(wishId)
                          container.removeFromWishlist(item.providerId)
                          onShowMessage("Removed from Wishlist.")
                        } else {
                          container.addToWishlist(WishlistBook(wishId, item.title, item.author, detail.coverUrl ?: item.coverUrl, detail.magnetUri.ifBlank { item.detailUrl }))
                          onShowMessage("Saved to Wishlist.")
                        }
                      }.onFailure { onShowMessage(it.message ?: "Could not update wishlist.") }
                    }
                  },
                  modifier = Modifier.handPointer(),
                ) {
                  Icon(
                    if (isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                    if (isSaved) "Saved" else "Save to wishlist",
                    tint = if (isSaved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }
          }
        }

        if (searchState.books.isEmpty() && searchState.loading.isEmpty()) {
          item(key = "empty") {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
              Text(
                if (searchState.errors.isEmpty()) "No audiobooks found. Try another title or author."
                else "Retry an unavailable source or try another search.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }

        if (searchState.more.isNotEmpty()) {
          item(key = "load-more") {
            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
              OutlinedButton(
                onClick = container.catalogSearch::more,
                enabled = searchState.loading.isEmpty(),
                modifier = Modifier.handPointer(),
              ) {
                Text(if (searchState.loading.isNotEmpty()) "Loading…" else "Load more")
              }
            }
          }
        }
      }
    }
  }

  // Book Detail Dialog (matches Android AudiobookSearchScreen sheet before inspecting/adding)
  selectedBook?.let { item ->
    val loaded = selectedDetail
    val isWish = loaded?.let { it.infoHash in wishSet || item.providerId in wishSet } ?: (item.providerId in wishSet)
    AlertDialog(
      onDismissRequest = { if (!addingDirect) selectedBook = null },
      title = {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
          DesktopAsyncImage(
            source = loaded?.coverUrl ?: item.coverUrl,
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(54.dp, 78.dp).clip(RoundedCornerShape(8.dp)),
          )
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (item.author.isNotBlank()) Text(item.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(item.source.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
          }
        }
      },
      text = {
        Column(Modifier.widthIn(min = 460.dp, max = 560.dp).heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          if (detailError != null) {
            Text(detailError!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
          } else if (loaded == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Loading audiobook details…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          } else {
            if (loaded.directTracks.isNotEmpty()) {
              Text(
                "${loaded.directTracks.size} chapter${if (loaded.directTracks.size == 1) "" else "s"} · Direct HTTP stream",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
              )
            }
            if (loaded.description.isNotBlank()) {
              Text(loaded.description.take(900), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            }
          }
        }
      },
      confirmButton = {
        if (loaded != null) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
              onClick = {
                selectedBook = null
                onPreviewDetail(loaded)
              },
              enabled = !addingDirect,
              modifier = Modifier.handPointer(),
            ) { Text("Inspect files") }
            Button(
              onClick = {
                addingDirect = true
                scope.launch {
                  container.addAudiobook(loaded)
                    .onSuccess { hash ->
                      addingDirect = false
                      selectedBook = null
                      onAddedBook(hash)
                    }
                    .onFailure { err ->
                      addingDirect = false
                      detailError = err.message ?: "Could not add audiobook."
                    }
                }
              },
              enabled = !addingDirect,
              modifier = Modifier.handPointer(),
            ) { Text(if (addingDirect) "Adding…" else "Add to Library") }
          }
        }
      },
      dismissButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          if (loaded != null && loaded.source == AudioBookSource.AUDIOBOOKBAY) {
            TextButton(
              onClick = {
                val wid = loaded.infoHash.ifBlank { item.providerId }
                if (isWish) {
                  container.removeFromWishlist(wid)
                  onShowMessage("Removed from Wishlist.")
                } else {
                  container.addToWishlist(WishlistBook(wid, loaded.title, item.author, loaded.coverUrl ?: item.coverUrl, loaded.magnetUri))
                  onShowMessage("Saved to Wishlist.")
                }
              },
              enabled = !addingDirect,
            ) { Text(if (isWish) "Saved in Wishlist" else "Save to Wishlist") }
          }
          TextButton(onClick = { selectedBook = null }, enabled = !addingDirect) { Text("Close") }
        }
      },
    )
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
  playback: PlaybackUi,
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
    mutableStateOf(if (!hasAudio && hasNonAudio) DesktopFileTypeFilter.OTHER else DesktopFileTypeFilter.AUDIO)
  }
  var playedFilter by remember(book.infoHash) { mutableStateOf(DesktopPlayedFilter.ALL) }
  var pendingDeleteFile by remember { mutableStateOf<AudioFile?>(null) }
  var pendingDeleteAll by remember { mutableStateOf(false) }

  var viewingFile by remember { mutableStateOf<Pair<AudioFile, File>?>(null) }
  var actionDialogFile by remember { mutableStateOf<Pair<AudioFile, File>?>(null) }
  var pendingOpenFileIndex by remember(book.infoHash) { mutableStateOf<Int?>(null) }
  var attachScopePrompt by remember { mutableStateOf<Pair<AudioFile, ReadAlongAttachScope>?>(null) }

  LaunchedEffect(hasAudio, hasNonAudio) {
    if (!hasNonAudio && fileTypeFilter != DesktopFileTypeFilter.AUDIO) fileTypeFilter = DesktopFileTypeFilter.AUDIO
    else if (!hasAudio && hasNonAudio && fileTypeFilter == DesktopFileTypeFilter.AUDIO) fileTypeFilter = DesktopFileTypeFilter.OTHER
  }

  val sortedAudio = remember(book.audioFiles, fileSortOrder) { book.audioFiles.sortedByOrder(fileSortOrder) }
  val sortedOther = remember(book.nonAudioFiles, fileSortOrder) { book.nonAudioFiles.sortedByOrder(fileSortOrder) }
  val sortedAll = remember(book.files, fileSortOrder) { book.files.sortedByOrder(fileSortOrder) }

  val touchedCount = remember(sortedAudio) { sortedAudio.count { it.isTouched } }
  val playedCount = remember(sortedAudio) { sortedAudio.count { it.isPlayed } }
  val unplayedCount = sortedAudio.size - touchedCount

  LaunchedEffect(playedFilter, touchedCount, unplayedCount) {
    if (playedFilter == DesktopPlayedFilter.PLAYED && touchedCount == 0) playedFilter = DesktopPlayedFilter.ALL
    if (playedFilter == DesktopPlayedFilter.UNPLAYED && unplayedCount == 0) playedFilter = DesktopPlayedFilter.ALL
  }

  val baseList = remember(fileTypeFilter, sortedAll, sortedAudio, sortedOther, playedFilter) {
    val typed = when (fileTypeFilter) {
      DesktopFileTypeFilter.ALL -> sortedAll
      DesktopFileTypeFilter.AUDIO -> sortedAudio
      DesktopFileTypeFilter.OTHER -> sortedOther
    }
    if (fileTypeFilter == DesktopFileTypeFilter.OTHER || playedFilter == DesktopPlayedFilter.ALL) typed
    else typed.filter { f ->
      if (!f.isAudio) true
      else when (playedFilter) {
        DesktopPlayedFilter.UNPLAYED -> !f.isTouched
        DesktopPlayedFilter.PLAYED -> f.isTouched
        DesktopPlayedFilter.ALL -> true
      }
    }
  }
  val filteredFiles = remember(baseList, fileQuery) { filterTorrentFiles(baseList, fileQuery) }
  val listState = rememberLazyListState()

  fun openNonAudioFile(file: AudioFile, preferViewer: Boolean = true) {
    if (!file.isDownloaded) {
      container.setFileWanted(book.infoHash, file.index, true)
      pendingOpenFileIndex = file.index
      onShowMessage("Downloading ${file.name}… will open automatically when finished.")
      return
    }
    container.resolveLocalTorrentFile(book.infoHash, file.index)
      .onSuccess { local ->
        if (preferViewer && file.canViewInApp) viewingFile = file to local
        else actionDialogFile = file to local
      }
      .onFailure { onShowMessage(it.message ?: "Could not open file.") }
  }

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
        .onFailure { err -> onShowMessage(err.message ?: "Could not attach file to Read-Along.") }
    }
  }

  fun triggerAttachToReadAlong(fileMeta: AudioFile) {
    val attachScope = resolveReadAlongAttachScope(book.audioFiles, fileMeta)
    if (attachScope.allAudioIndices.isEmpty()) {
      onShowMessage("This torrent has no audio tracks to attach Read-Along text to.")
      return
    }
    if (attachScope.hasDistinctFolderSubset) attachScopePrompt = fileMeta to attachScope
    else performAttachToReadAlong(fileMeta, attachScope.allAudioIndices)
  }

  fun saveCopyDialog(fileMeta: AudioFile, localFile: File) {
    val fd = FileDialog(null as Frame?, "Save Copy of ${fileMeta.name}", FileDialog.SAVE)
    fd.file = fileMeta.name
    fd.isVisible = true
    val chosen = fd.file ?: return
    val dest = File(fd.directory, chosen)
    scope.launch {
      DesktopTorrentFileActions.saveCopyToFile(localFile, dest)
        .onSuccess { bytes -> onShowMessage("Saved ${formatBytes(bytes)} to ${dest.name}") }
        .onFailure { onShowMessage(it.message ?: "Failed to save copy.") }
    }
  }

  val resumeTarget = remember(sortedAudio) { pickResumeAudioFile(sortedAudio) }
  val allWanted = remember(book.files) { book.files.isNotEmpty() && book.files.all { it.isWanted || it.isDownloaded } }

  Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      IconButton(onClick = onBack, modifier = Modifier.handPointer()) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
      DesktopAsyncImage(
        source = book.coverUrl,
        contentDescription = book.name,
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)),
        placeholder = {
          Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = MaterialTheme.colorScheme.primary)
          }
        },
      )
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(book.catalogTitle ?: book.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val summary = buildString {
          append(if (book.isDirectHttp) "Direct HTTP" else "BitTorrent")
          append(" · ")
          append(book.state)
          if (book.totalBytes > 0L) append(" · ${formatBytes(book.doneBytes)} / ${formatBytes(book.totalBytes)}")
          if (book.peers > 0) append(" · ${book.peers} peers")
          if (book.downloadRate > 0L) append(" · ↓ ${formatRate(book.downloadRate)}")
          if (hasNonAudio && hasAudio) append(" · ${book.audioFiles.size} audio, ${book.nonAudioFiles.size} other")
        }
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LinearProgressIndicator(progress = { book.progress }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape))
      }
      if (resumeTarget != null) {
        Button(onClick = { onPlayFile(book.infoHash, resumeTarget.index, sortedAudio) }, modifier = Modifier.handPointer()) {
          Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
          Spacer(Modifier.width(4.dp))
          val label = when {
            !resumeTarget.isPlayed && resumeTarget.savedPositionMs > 3_000L -> "Resume #${resumeTarget.index + 1} · ${formatDuration(resumeTarget.savedPositionMs)}"
            resumeTarget != sortedAudio.firstOrNull() -> "Play #${resumeTarget.index + 1}"
            else -> "Play"
          }
          Text(label)
        }
      }
      if (!book.isFullyDownloaded) {
        OutlinedButton(onClick = { container.setAllFilesWanted(book.infoHash, !allWanted) }, modifier = Modifier.handPointer()) {
          Text(if (allWanted) "Stop downloading all" else "Download all")
        }
      }
      if (book.files.any { it.downloadedBytes > 0L }) {
        OutlinedButton(onClick = { pendingDeleteAll = true }, modifier = Modifier.handPointer()) { Text("Delete local files") }
      }
    }

    // Search + Sort Chips Row
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      OutlinedTextField(
        value = fileQuery,
        onValueChange = { fileQuery = it },
        placeholder = { Text(if (hasNonAudio) "Filter chapters or files…" else "Filter chapters / files…") },
        leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(18.dp)) },
        singleLine = true,
        trailingIcon = {
          if (fileQuery.isNotEmpty()) IconButton(onClick = { fileQuery = "" }) { Icon(Icons.Default.Close, "Clear", Modifier.size(16.dp)) }
        },
        modifier = Modifier.weight(1f).trackDesktopTextInputFocus(),
      )
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
          FileSortOrder.TORRENT_ORDER to "Torrent Order",
          FileSortOrder.NATURAL_PATH to "Path / Name",
          FileSortOrder.SIZE_DESC to "Size",
        ).forEach { (order, label) ->
          FilterChip(
            selected = fileSortOrder == order,
            onClick = {
              fileSortOrder = order
              container.catalogMetadata.saveFileSortOrder(book.infoHash, order)
              container.playback.updateQueueOrder(book.infoHash, book.audioFiles.sortedByOrder(order))
            },
            label = { Text(label) },
          )
        }
      }
    }

    // Type + Played Filter Chips
    if (hasNonAudio || touchedCount > 0) {
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (hasNonAudio) {
          FilterChip(selected = fileTypeFilter == DesktopFileTypeFilter.ALL, onClick = { fileTypeFilter = DesktopFileTypeFilter.ALL }, label = { Text("All (${book.files.size})") })
          if (hasAudio) {
            FilterChip(selected = fileTypeFilter == DesktopFileTypeFilter.AUDIO, onClick = { fileTypeFilter = DesktopFileTypeFilter.AUDIO }, label = { Text("Audio (${book.audioFiles.size})") })
          }
          FilterChip(selected = fileTypeFilter == DesktopFileTypeFilter.OTHER, onClick = { fileTypeFilter = DesktopFileTypeFilter.OTHER }, label = { Text("Other (${book.nonAudioFiles.size})") })
        }
        if (hasAudio && touchedCount > 0 && fileTypeFilter != DesktopFileTypeFilter.OTHER) {
          if (hasNonAudio) VerticalDivider(Modifier.height(22.dp), color = MaterialTheme.colorScheme.outlineVariant)
          FilterChip(selected = playedFilter == DesktopPlayedFilter.ALL, onClick = { playedFilter = DesktopPlayedFilter.ALL }, label = { Text("All tracks") })
          if (unplayedCount > 0) {
            FilterChip(selected = playedFilter == DesktopPlayedFilter.UNPLAYED, onClick = { playedFilter = DesktopPlayedFilter.UNPLAYED }, label = { Text("Unplayed ($unplayedCount)") })
          }
          FilterChip(
            selected = playedFilter == DesktopPlayedFilter.PLAYED,
            onClick = { playedFilter = DesktopPlayedFilter.PLAYED },
            label = { Text(desktopPlayedFilterLabel(playedCount, touchedCount)) },
          )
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
    DesktopVerticalScrollContainer(listState = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
      LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(end = 10.dp, bottom = 12.dp)) {
        items(filteredFiles, key = { it.index }) { file ->
          if (file.isAudio) {
            val isActiveTrack = playback.hasMedia && playback.infoHash == book.infoHash && playback.fileIndex == file.index
            val fillRatio = file.playbackProgress.coerceIn(0f, 1f)
            val fillAlpha = if (file.isPlayed) 0.16f else 0.11f
            val borderStroke = when {
              isActiveTrack -> BorderStroke(1.dp, primaryColor)
              file.isPlayed -> BorderStroke(1.dp, primaryColor.copy(alpha = 0.45f))
              file.isTouched -> BorderStroke(1.dp, primaryColor.copy(alpha = 0.28f))
              else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            }

            ContextMenuArea(
              items = {
                buildList {
                  add(ContextMenuItem("Play now") { onPlayFile(book.infoHash, file.index, sortedAudio) })
                  add(ContextMenuItem("Open in Player (paused)") { onOpenFile(book.infoHash, file.index, sortedAudio) })
                  add(ContextMenuItem(if (file.isPlayed) "Mark unplayed" else "Mark played") {
                    container.setFilePlayed(book.infoHash, file.index, !file.isPlayed, file.savedDurationMs)
                  })
                  if (!file.isDownloaded) {
                    add(ContextMenuItem(if (file.isWanted) "Pause download" else "Download for offline") {
                      container.setFileWanted(book.infoHash, file.index, !file.isWanted)
                    })
                  }
                  if (file.downloadedBytes > 0L) {
                    add(ContextMenuItem("Delete local file") { pendingDeleteFile = file })
                  }
                }
              },
            ) {
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = borderStroke,
                modifier = Modifier
                  .fillMaxWidth()
                  .clip(RoundedCornerShape(10.dp))
                  .handPointer()
                  .clickable { onOpenFile(book.infoHash, file.index, sortedAudio) },
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                      if (fillRatio > 0f) {
                        val corner = 10.dp.toPx()
                        val roundPath = Path().apply {
                          addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(corner, corner)))
                        }
                        val fillWidth = size.width * fillRatio
                        clipPath(roundPath) {
                          clipRect(left = 0f, top = 0f, right = fillWidth, bottom = size.height) {
                            drawRect(color = primaryColor.copy(alpha = fillAlpha), topLeft = Offset.Zero, size = size)
                            drawPath(
                              roundPath,
                              color = primaryColor.copy(alpha = if (file.isPlayed) 0.55f else 0.4f),
                              style = Stroke(width = 1.5.dp.toPx()),
                            )
                          }
                          if (fillRatio in 0.05f..<0.98f) {
                            drawLine(
                              color = primaryColor.copy(alpha = 0.42f),
                              start = Offset(fillWidth, 0f),
                              end = Offset(fillWidth, size.height),
                              strokeWidth = 1.dp.toPx(),
                            )
                          }
                        }
                      }
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                  IconButton(onClick = { onPlayFile(book.infoHash, file.index, sortedAudio) }, modifier = Modifier.size(34.dp).handPointer()) {
                    Icon(
                      if (isActiveTrack && playback.isPlaying) Icons.Default.GraphicEq else Icons.Default.PlayArrow,
                      "Play",
                      tint = primaryColor,
                      modifier = Modifier.size(20.dp),
                    )
                  }
                  Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                      file.displayTitle,
                      style = MaterialTheme.typography.bodyMedium,
                      fontWeight = if (isActiveTrack) FontWeight.SemiBold else FontWeight.Medium,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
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
                  DesktopTooltip(if (file.isPlayed) "Mark unplayed" else "Mark played") {
                    IconButton(
                      onClick = { container.setFilePlayed(book.infoHash, file.index, !file.isPlayed, file.savedDurationMs) },
                      modifier = Modifier.size(32.dp).handPointer(),
                    ) {
                      Icon(
                        if (file.isPlayed) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        if (file.isPlayed) "Mark unplayed" else "Mark played",
                        tint = if (file.isPlayed) primaryColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.size(18.dp),
                      )
                    }
                  }
                  TextButton(onClick = { container.setFileWanted(book.infoHash, file.index, !file.isWanted) }, modifier = Modifier.handPointer()) {
                    Text(if (file.isDownloaded) "Saved" else if (file.isWanted) "Pause" else "Get")
                  }
                  if (file.downloadedBytes > 0L) {
                    IconButton(onClick = { pendingDeleteFile = file }, modifier = Modifier.size(32.dp).handPointer()) {
                      Icon(Icons.Default.DeleteOutline, "Delete local file", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                  }
                }
              }
            }
          } else {
            val waitingToOpen = pendingOpenFileIndex == file.index
            ContextMenuArea(
              items = {
                buildList {
                  add(ContextMenuItem(if (file.canViewInApp) "View in app" else "Open") { openNonAudioFile(file, preferViewer = true) })
                  if (file.isDownloaded && file.canAttachToReadAlong && hasAudio) {
                    add(ContextMenuItem("Use for Read-Along") { triggerAttachToReadAlong(file) })
                  }
                  if (file.isDownloaded) {
                    add(ContextMenuItem("More actions…") { openNonAudioFile(file, preferViewer = false) })
                  }
                  if (file.downloadedBytes > 0L) {
                    add(ContextMenuItem("Delete local file") { pendingDeleteFile = file })
                  }
                }
              },
            ) {
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).handPointer().clickable { openNonAudioFile(file, preferViewer = true) },
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                  Icon(
                    DesktopTorrentFileActions.iconForKind(file.fileKind),
                    file.fileKind.label,
                    tint = if (file.isDownloaded) primaryColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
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
                        else -> append(" · Click to download")
                      }
                    }
                    Text(statusText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                  }
                  if (file.isDownloaded && file.canAttachToReadAlong && hasAudio) {
                    TextButton(onClick = { triggerAttachToReadAlong(file) }, modifier = Modifier.handPointer()) {
                      Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(15.dp))
                      Spacer(Modifier.width(4.dp))
                      Text("Read-Along")
                    }
                  }
                  if (file.isDownloaded) {
                    TextButton(onClick = { openNonAudioFile(file, preferViewer = true) }, modifier = Modifier.handPointer()) {
                      Text(if (file.canViewInApp) "View" else "Open")
                    }
                    IconButton(onClick = { openNonAudioFile(file, preferViewer = false) }, modifier = Modifier.size(32.dp).handPointer()) {
                      Icon(Icons.Default.MoreVert, "More actions", Modifier.size(18.dp))
                    }
                  } else {
                    TextButton(onClick = {
                      val nextWanted = !file.isWanted
                      if (!nextWanted && pendingOpenFileIndex == file.index) pendingOpenFileIndex = null
                      container.setFileWanted(book.infoHash, file.index, nextWanted)
                    }, modifier = Modifier.handPointer()) {
                      Text(if (file.isWanted) "Pause" else "Get")
                    }
                  }
                  if (file.downloadedBytes > 0L) {
                    IconButton(onClick = { pendingDeleteFile = file }, modifier = Modifier.size(32.dp).handPointer()) {
                      Icon(Icons.Default.DeleteOutline, "Delete local file", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                  }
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
      onAttachToReadAlong = { viewingFile = null; triggerAttachToReadAlong(fileMeta) },
      onOpenExternal = { DesktopTorrentFileActions.openWithSystemApp(localFile, fileMeta.name).onFailure { onShowMessage(it.message ?: "Could not open externally.") } },
      onRevealInExplorer = { DesktopTorrentFileActions.revealInExplorer(localFile).onFailure { onShowMessage(it.message ?: "Could not open File Explorer.") } },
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
      onOpenExternal = { DesktopTorrentFileActions.openWithSystemApp(localFile, fileMeta.name).onFailure { onShowMessage(it.message ?: "Could not open externally.") } },
      onRevealInExplorer = { DesktopTorrentFileActions.revealInExplorer(localFile).onFailure { onShowMessage(it.message ?: "Could not open File Explorer.") } },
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
        Text("\"${fileMeta.name}\" is inside folder \"${fileMeta.directory}\". Attach it only to the ${attachScope.matchingFolderIndices.size} audio tracks in this folder, or to all ${attachScope.allAudioIndices.size} audio tracks?")
      },
      confirmButton = {
        Button(onClick = { attachScopePrompt = null; performAttachToReadAlong(fileMeta, attachScope.matchingFolderIndices) }) {
          Text("This folder (${attachScope.matchingFolderIndices.size})")
        }
      },
      dismissButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          TextButton(onClick = { attachScopePrompt = null }) { Text("Cancel") }
          OutlinedButton(onClick = { attachScopePrompt = null; performAttachToReadAlong(fileMeta, attachScope.allAudioIndices) }) {
            Text("All tracks (${attachScope.allAudioIndices.size})")
          }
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
fun DesktopHistoryScreen(
  container: DesktopAppContainer,
  onResume: (String, Int) -> Unit,
) {
  val historyRev by container.playback.historyRevision.collectAsState()
  val backupRev by container.backupRevision.collectAsState()
  var grouped by remember(historyRev, backupRev) { mutableStateOf(container.database.getOrganizedHistory()) }
  var showClearConfirm by remember { mutableStateOf(false) }
  val timeFormat = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }
  val totalSessions = remember(grouped) { grouped.values.sumOf { it.size } }
  val listState = rememberLazyListState()

  Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
      Column {
        Text("Listening History", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
          if (totalSessions == 0) "No recent activity" else "$totalSessions session${if (totalSessions == 1) "" else "s"}",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (grouped.isNotEmpty()) {
        OutlinedButton(onClick = { showClearConfirm = true }, modifier = Modifier.handPointer()) {
          Icon(Icons.Default.DeleteSweep, null, Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text("Clear all")
        }
      }
    }

    if (grouped.isEmpty()) {
      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Icon(Icons.Default.History, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
          Text("No listening history yet", style = MaterialTheme.typography.titleMedium)
          Text("Your listening sessions and chapters will appear here organized by date.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    } else {
      DesktopVerticalScrollContainer(listState = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(end = 10.dp, bottom = 12.dp)) {
          grouped.forEach { (group, entries) ->
            item(key = "hdr:${group.name}") {
              Text(group.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
            }
            items(entries, key = { it.id }) { e ->
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).handPointer().clickable { onResume(e.infoHash, e.fileIndex) },
              ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                  DesktopAsyncImage(
                    source = e.coverUrl,
                    contentDescription = e.bookTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(48.dp, 68.dp).clip(RoundedCornerShape(8.dp)),
                    placeholder = {
                      Box(Modifier.size(48.dp, 68.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                      }
                    },
                  )
                  Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(e.bookTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(e.fileName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    LinearProgressIndicator(progress = { e.progress }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                      Text(
                        if (e.remainingMs > 0L) "${formatDuration(e.remainingMs)} left" else "${(e.progress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                      Text(timeFormat.format(Date(e.playedAt)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                  }
                  FilledTonalIconButton(onClick = { onResume(e.infoHash, e.fileIndex) }, modifier = Modifier.size(36.dp).handPointer()) {
                    Icon(Icons.Default.PlayArrow, "Resume", Modifier.size(18.dp))
                  }
                  IconButton(onClick = {
                    container.database.deleteHistoryEntry(e.id)
                    grouped = container.database.getOrganizedHistory()
                  }, modifier = Modifier.size(32.dp).handPointer()) {
                    Icon(Icons.Default.DeleteOutline, "Remove", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  if (showClearConfirm) {
    AlertDialog(
      onDismissRequest = { showClearConfirm = false },
      title = { Text("Clear Listening History?") },
      text = { Text("This removes recorded listening sessions from your history. Downloaded files and bookmarks stay untouched.") },
      confirmButton = {
        Button(
          onClick = { container.database.clearAllHistory(); grouped = emptyMap(); showClearConfirm = false },
          colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        ) { Text("Clear All") }
      },
      dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") } },
    )
  }
}

@Composable
fun DesktopWishlistScreen(
  container: DesktopAppContainer,
  onPreviewMagnet: (String, String, String?) -> Unit,
  onSearchForTitle: (String) -> Unit,
  onShowMessage: (String) -> Unit,
) {
  val itemsList by container.wishlist.collectAsState()
  val listState = rememberLazyListState()

  Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Column {
      Text("Want to Listen", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
      Text("${itemsList.size} saved audiobook${if (itemsList.size == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (itemsList.isEmpty()) {
      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Icon(Icons.Default.BookmarkBorder, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
          Text("No saved books yet", style = MaterialTheme.typography.titleMedium)
          Text("Bookmark audiobooks from Search to save them here for later.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    } else {
      DesktopVerticalScrollContainer(listState = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(end = 10.dp, bottom = 12.dp)) {
          items(itemsList, key = { it.infoHash }) { w ->
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
              modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).handPointer().clickable {
                if (w.magnetUri.startsWith("magnet:", ignoreCase = true)) {
                  onPreviewMagnet(w.magnetUri, w.title, w.coverUrl)
                } else {
                  onSearchForTitle(w.title)
                }
              },
            ) {
              Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DesktopAsyncImage(
                  source = w.coverUrl,
                  contentDescription = w.title,
                  contentScale = ContentScale.Crop,
                  modifier = Modifier.size(48.dp, 68.dp).clip(RoundedCornerShape(8.dp)),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Text(w.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                  if (w.author.isNotBlank()) Text(w.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(
                  onClick = {
                    if (w.magnetUri.startsWith("magnet:", ignoreCase = true)) onPreviewMagnet(w.magnetUri, w.title, w.coverUrl)
                    else onSearchForTitle(w.title)
                  },
                  modifier = Modifier.handPointer(),
                ) { Text(if (w.magnetUri.startsWith("magnet:", ignoreCase = true)) "Inspect & Add" else "Find in Search") }
                IconButton(onClick = { container.removeFromWishlist(w.infoHash); onShowMessage("Removed from Wishlist.") }, modifier = Modifier.handPointer()) {
                  Icon(Icons.Default.DeleteOutline, "Remove", tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
fun DesktopAboutDialog(appLogo: ImageBitmap?, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (appLogo != null) {
          Image(
            bitmap = appLogo,
            contentDescription = "AudioTorrent",
            filterQuality = FilterQuality.High,
            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)),
          )
        }
        Column {
          Text("AudioTorrent", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
          Text(
            "Windows Portable · v${DesktopPaths.APP_VERSION} (Build ${DesktopPaths.APP_BUILD})",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
          )
        }
      }
    },
    text = {
      Column(Modifier.widthIn(min = 460.dp, max = 560.dp).heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Strictly portable unzip-and-go edition aligned 1:1 with Android v${DesktopPaths.APP_VERSION}. All user data stays inside:", style = MaterialTheme.typography.bodySmall)
        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
          Text(DesktopPaths.dataDir.absolutePath, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
        }
        Text("Pre-bundled Whisper models: tiny.en-q8_0, base.en-q8_0, small.en-q5_1 (zero download needed).", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Keyboard Shortcuts", style = MaterialTheme.typography.labelLarge)
        Text(
          "Space: Play / Pause · ←/→ or J/L: Skip −10s / +30s · ↑/↓: Volume ±5% · M: Mute · F: Follow narration · Ctrl+F: Search in book · Esc: Close panel / Back",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider()
        Text("Desktop Highlights (v${DesktopPaths.APP_VERSION})", style = MaterialTheme.typography.labelLarge)
        listOf(
          "Crisp native ClearType subpixel typography (Segoe UI & Georgia), high-quality bicubic cover/icon rendering, and Windows DWM themed title bars matching Light, Dark, and OLED themes.",
          "Fixed Follow-Narration scrolling & highlighting: exact sentence-top centering, cached paragraphs (zero 4.5s scroll cancellations), automatic mouse-wheel pause + floating 'Follow narration' pill, balanced 12.5s Whisper chunking, disconnect auto-recovery, and right-click sentence actions.",
          "Adaptive 3-Mode Player (Split, Focus Reader, Cover) with configurable reading column width, slide-over Chapters & Bookmarks panel, volume/mute control, and complete Android-parity Sync Coverage, Book Navigation, Appearance, and Correct Sync + Undo dialogs.",
          "Concurrent multi-source Search, responsive 2-column Library, clipped rounded progress rows, cross-platform Export / Import (.atbackup v1), and built-in non-audio viewers.",
        ).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { runCatching { Desktop.getDesktop().open(DesktopPaths.dataDir) } }, modifier = Modifier.handPointer()) {
            Text("Open data folder")
          }
          OutlinedButton(onClick = { runCatching { Desktop.getDesktop().browse(URI("https://github.com/rabit314/AudioTorrent/releases")) } }, modifier = Modifier.handPointer()) {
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
