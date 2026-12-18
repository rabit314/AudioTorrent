package com.example.audiotorrent

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.example.audiotorrent.data.audiobookbay.AudioBookSource
import com.example.audiotorrent.ui.catalog.AudiobookSearchScreen
import com.example.audiotorrent.ui.history.HistoryScreen
import com.example.audiotorrent.ui.library.LibraryScreen
import com.example.audiotorrent.ui.player.PlayerScreen
import com.example.audiotorrent.ui.torrent.TorrentScreen

@Composable
fun MainNavigation(container: AppContainer, startInPlayer: Boolean = false) {
  val initialKeys = if (startInPlayer) arrayOf(Main, Player) else arrayOf(Main)
  val backStack = rememberNavBackStack(*initialKeys)

  NavDisplay(
    backStack = backStack,
    onBack = { backStack.removeLastOrNull() },
    entryProvider =
      entryProvider {
        entry<Main> {
          LibraryScreen(
            container = container,
            onOpenTorrent = { infoHash -> backStack.add(TorrentDetail(infoHash)) },
            onOpenPlayer = { backStack.add(Player) },
            onOpenAudioBookBay = { source -> backStack.add(AudioBookBay(source?.name)) },
            onOpenHistory = { backStack.add(History) },
          )
        }
        entry<History> {
          HistoryScreen(
            container = container,
            onBack = { backStack.removeLastOrNull() },
            onOpenPlayer = { backStack.add(Player) },
          )
        }
        entry<AudioBookBay> { key ->
          AudiobookSearchScreen(
            container = container,
            onBack = { backStack.removeLastOrNull() },
            onOpenTorrent = { infoHash -> backStack.add(TorrentDetail(infoHash)) },
            onOpenPlayer = { backStack.add(Player) },
            initialSource = AudioBookSource.entries.firstOrNull { it.name == key.sourceName },
          )
        }
        entry<TorrentDetail> { key ->
          TorrentScreen(
            container = container,
            infoHash = key.infoHash,
            onBack = { backStack.removeLastOrNull() },
            onPlay = { backStack.add(Player) },
          )
        }
        entry<Player> {
          PlayerScreen(container = container, onBack = { backStack.removeLastOrNull() })
        }
      },
  )
}
