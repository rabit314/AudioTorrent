package com.example.audiotorrent.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.audiotorrent.playback.PlaybackProgress
import com.example.audiotorrent.playback.PlaybackUi
import com.example.audiotorrent.ui.formatDuration
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class PlayerContentMode { COVER, TEXT }
data class PlayerTrackKey(val hash: String?, val index: Int)
data class PlayerSeekGesture(val track: PlayerTrackKey, val fraction: Float) {
  fun positionFor(current: PlayerTrackKey, durationMs: Long): Long? =
    if (track == current && durationMs > 0) (fraction.coerceIn(0f, 1f) * durationMs).toLong() else null
}

/** Same bounded reading/artwork panel in both modes; only its contents scroll. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerLayout(
  state: PlaybackUi,
  title: String,
  subtitle: String,
  chapterLabel: String?,
  onBack: () -> Unit,
  onBookmark: () -> Unit,
  onQueue: () -> Unit,
  onPrevious: () -> Unit,
  onBackTen: () -> Unit,
  onPlayPause: () -> Unit,
  onForwardThirty: () -> Unit,
  onNext: () -> Unit,
  onSeek: (Long) -> Unit,
  onSpeed: () -> Unit,
  onBoost: () -> Unit,
  modifier: Modifier = Modifier,
  progressFlow: StateFlow<PlaybackProgress>? = null,
  textContent: @Composable (Modifier, Boolean) -> Unit,
) {
  val pager = rememberPagerState { PlayerContentMode.entries.size }
  val readerState = rememberSaveableStateHolder()
  val readerVisible by remember(pager) {
    derivedStateOf { pager.settledPage == PlayerContentMode.TEXT.ordinal }
  }
  val appBarHeight = 48.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
  Scaffold(modifier = modifier.safeDrawingPadding(), topBar = {
    TopAppBar(title = {
      Column {
        Text("Now playing", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          chapterLabel?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
          Row(
            modifier = Modifier.testTag("player-pager-dots"),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            repeat(PlayerContentMode.entries.size) { pageIndex ->
              val active = pager.currentPage == pageIndex
              Box(
                Modifier
                  .size(width = if (active) 12.dp else 4.dp, height = 4.dp)
                  .clip(CircleShape)
                  .background(
                    if (active) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                  )
              )
            }
          }
        }
      }
    }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }, actions = {
      IconButton(onClick = onBookmark, enabled = state.hasMedia) { Icon(Icons.Default.BookmarkBorder, "Add bookmark") }
      IconButton(onClick = onQueue, enabled = state.hasMedia) { Icon(Icons.Default.FormatListNumbered, "Chapters and bookmarks") }
    }, colors = TopAppBarDefaults.topAppBarColors(
      containerColor = MaterialTheme.colorScheme.background,
      scrolledContainerColor = MaterialTheme.colorScheme.surface,
    ), expandedHeight = appBarHeight)
  }) { insets ->
    BoxWithConstraints(Modifier.fillMaxSize().padding(insets).padding(horizontal = 14.dp)) {
      val landscape = maxWidth >= 480.dp && maxWidth > maxHeight
      val controlsMaxHeight = (maxHeight - 108.dp).coerceAtLeast(120.dp)
      val media: @Composable (Modifier) -> Unit = { panelModifier ->
        Box(
          panelModifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), RoundedCornerShape(18.dp))
            .testTag("player-media")
        ) {
          HorizontalPager(state = pager, beyondViewportPageCount = 1, modifier = Modifier.fillMaxSize().testTag("player-pager")) { page ->
            if (page == PlayerContentMode.COVER.ordinal) {
              if (!state.coverUrl.isNullOrBlank()) AsyncImage(state.coverUrl, "Book cover", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(12.dp))
              else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Icon(Icons.AutoMirrored.Filled.MenuBook, "No cover available", Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary) }
            } else readerState.SaveableStateProvider("reader") {
              textContent(Modifier.fillMaxSize().testTag("reader-visible"), readerVisible)
            }
          }
        }
      }
      val controls: @Composable (Modifier) -> Unit = { controlsModifier ->
        PlayerControls(state, progressFlow, title, subtitle, onPrevious, onBackTen, onPlayPause, onForwardThirty, onNext, onSeek, onSpeed, onBoost, landscape, controlsModifier)
      }
      // Move the same media composition between Column and Row; keep pager/reader slots alive.
      val latestMedia by rememberUpdatedState(media)
      val mediaPanel = remember { movableContentOf<Modifier> { latestMedia(it) } }
      if (landscape) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        mediaPanel(Modifier.weight(1f).fillMaxHeight())
        controls(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()))
      } else Column(Modifier.fillMaxSize()) {
        mediaPanel(Modifier.fillMaxWidth().weight(1f))
        controls(Modifier.fillMaxWidth().heightIn(max = controlsMaxHeight).verticalScroll(rememberScrollState()))
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerControls(
  state: PlaybackUi, progressFlow: StateFlow<PlaybackProgress>?, title: String, subtitle: String,
  onPrevious: () -> Unit, onBackTen: () -> Unit, onPlayPause: () -> Unit,
  onForwardThirty: () -> Unit, onNext: () -> Unit, onSeek: (Long) -> Unit,
  onSpeed: () -> Unit, onBoost: () -> Unit, compact: Boolean, modifier: Modifier,
) {
  val track = remember(state.infoHash, state.fileIndex) { PlayerTrackKey(state.infoHash, state.fileIndex) }
  val canRewindFromProgress by remember(progressFlow) {
    progressFlow?.map { it.positionMs > 3000L }?.distinctUntilChanged()
  }?.collectAsStateWithLifecycle(initialValue = (progressFlow?.value?.positionMs ?: state.positionMs) > 3000L)
    ?: remember(state.positionMs) { mutableStateOf(state.positionMs > 3000L) }
  Column(modifier.padding(top = if (compact) 0.dp else 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(title.ifBlank { "Nothing playing" }, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
    if (subtitle.isNotBlank() && subtitle != title) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
    PlayerSeekSection(
      track = track,
      hasMedia = state.hasMedia,
      fallbackPositionMs = state.positionMs,
      fallbackDurationMs = state.durationMs,
      progressFlow = progressFlow,
      onSeek = onSeek,
    )
    Row(Modifier.fillMaxWidth().widthIn(max = 420.dp).padding(vertical = if (compact) 0.dp else 2.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
      TransportButton(Icons.Default.SkipPrevious, "Previous chapter", state.hasPrevious || canRewindFromProgress, onPrevious)
      TransportButton(Icons.Default.Replay10, "Back 10 seconds", state.hasMedia, onBackTen, tonal = true)
      TransportButton(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, if (state.isPlaying) "Pause" else "Play",
        state.hasMedia, onPlayPause, primarySize = if (compact) 44.8.dp else 51.2.dp)
      TransportButton(Icons.Default.Forward30, "Forward 30 seconds", state.hasMedia, onForwardThirty, tonal = true)
      TransportButton(Icons.Default.SkipNext, "Next chapter", state.hasNext, onNext)
    }
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
      val bottomTint = if (state.hasMedia) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
      Row(
        modifier = Modifier
          .clip(RoundedCornerShape(10.dp))
          .clickable(enabled = state.hasMedia, onClick = onSpeed)
          .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Default.Speed, null, Modifier.size(18.dp), tint = bottomTint)
        Spacer(Modifier.width(6.dp))
        Text("Speed ${state.speed}×", style = MaterialTheme.typography.labelLarge, color = bottomTint)
      }
      Row(
        modifier = Modifier
          .clip(RoundedCornerShape(10.dp))
          .clickable(enabled = state.hasMedia, onClick = onBoost)
          .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Default.GraphicEq, null, Modifier.size(18.dp), tint = bottomTint)
        Spacer(Modifier.width(6.dp))
        Text(if (state.isVoiceBoost) "Boost on" else "Boost", style = MaterialTheme.typography.labelLarge, color = bottomTint)
      }
    }
    if (state.isBuffering || state.error != null) {
      Box(Modifier.fillMaxWidth().padding(bottom = 2.dp), contentAlignment = Alignment.Center) {
        if (state.isBuffering) {
          Text("Buffering audio…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (state.error != null) {
          Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
      }
    }
  }
}

/** Isolated leaf composable for the seek slider and time labels so 350ms ticks don't recompose the whole player. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerSeekSection(
  track: PlayerTrackKey,
  hasMedia: Boolean,
  fallbackPositionMs: Long,
  fallbackDurationMs: Long,
  progressFlow: StateFlow<PlaybackProgress>?,
  onSeek: (Long) -> Unit,
) {
  val liveProgress = progressFlow?.collectAsStateWithLifecycle()?.value
  val positionMs = liveProgress?.positionMs ?: fallbackPositionMs
  val durationMs = liveProgress?.durationMs ?: fallbackDurationMs
  val latestTrack by rememberUpdatedState(track)
  var drag by remember(track) { mutableStateOf<PlayerSeekGesture?>(null) }
  val safeDuration = durationMs.coerceAtLeast(1L)
  val fraction = drag?.fraction ?: (positionMs.toFloat() / safeDuration).coerceIn(0f, 1f)
  key(track) {
    val interaction = remember { MutableInteractionSource() }
    Slider(
      value = fraction,
      onValueChange = { drag = PlayerSeekGesture(track, it) },
      onValueChangeFinished = {
        drag?.positionFor(latestTrack, durationMs)?.let(onSeek)
        drag = null
      },
      enabled = hasMedia && durationMs > 0,
      interactionSource = interaction,
      thumb = {
        SliderDefaults.Thumb(
          interactionSource = interaction,
          enabled = hasMedia && durationMs > 0,
          thumbSize = DpSize(4.dp, 22.dp),
          modifier = Modifier.testTag("player-seek-thumb"),
        )
      },
      modifier = Modifier.fillMaxWidth().testTag("player-seek"),
    )
  }
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(formatDuration(drag?.positionFor(track, durationMs) ?: positionMs), style = MaterialTheme.typography.labelMedium)
    Text(formatDuration(durationMs), style = MaterialTheme.typography.labelMedium)
  }
}

/** Visual geometry shrinks independently of the non-overlapping accessible button target. */
@Composable
private fun TransportButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit, tonal: Boolean = false, primarySize: Dp? = null) {
  val colors = MaterialTheme.colorScheme
  val background = when {
    primarySize != null -> colors.primary
    tonal -> colors.secondaryContainer
    else -> androidx.compose.ui.graphics.Color.Transparent
  }
  val foreground = when {
    primarySize != null -> colors.onPrimary
    tonal -> colors.onSecondaryContainer
    else -> colors.onSurface
  }
  val visualSize = primarySize ?: 32.dp
  IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(visualSize.coerceAtLeast(48.dp))) {
    Box(Modifier.size(visualSize).background(if (enabled || background == androidx.compose.ui.graphics.Color.Transparent) background else background.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
      Icon(icon, label, Modifier.size(if (primarySize != null) 28.8.dp else 19.2.dp), tint = if (enabled) foreground else colors.onSurface.copy(alpha = 0.38f))
    }
  }
}
