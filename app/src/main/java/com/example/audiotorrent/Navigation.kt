package com.example.audiotorrent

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
import com.example.audiotorrent.ui.catalog.AudiobookSearchScreen
import com.example.audiotorrent.ui.common.TorrentPreviewSheet
import com.example.audiotorrent.ui.history.HistoryScreen
import com.example.audiotorrent.ui.library.LibraryScreen
import com.example.audiotorrent.ui.player.PlayerScreen
import com.example.audiotorrent.ui.torrent.TorrentScreen
import kotlinx.coroutines.launch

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
}
