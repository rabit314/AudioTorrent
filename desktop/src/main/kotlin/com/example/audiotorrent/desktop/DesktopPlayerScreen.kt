package com.example.audiotorrent.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.TorrentUi
import com.example.audiotorrent.data.lyrics.*
import com.example.audiotorrent.playback.DesktopPlaybackProgress
import com.example.audiotorrent.playback.PlaybackUi
import com.example.audiotorrent.theme.*
import com.example.audiotorrent.ui.formatBytes
import com.example.audiotorrent.ui.formatDuration
import kotlinx.coroutines.flow.StateFlow
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Adaptive 3-Mode Desktop Player (`Split` · `Focus Reader` · `Cover`) with slide-over
 * Chapters & Bookmarks side panel and complete Android-parity Read-Along tooling.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopPlayerScreen(
  container: DesktopAppContainer,
  playback: PlaybackUi,
  readAlong: ReadAlongState,
  library: List<TorrentUi>,
  systemDark: Boolean,
  toggleFollowNonce: Long,
  openBookSearchNonce: Long,
  onRegisterEscapeHandler: ((() -> Boolean)?) -> Unit,
  onBack: () -> Unit,
  onShowMessage: (String) -> Unit,
) {
  val textSize by container.preferences.textSize.collectAsState()
  val fontFamilyPref by container.preferences.fontFamily.collectAsState()
  val spacingPref by container.preferences.lineSpacing.collectAsState()
  val appearance by container.preferences.themeAppearance.collectAsState()
  val syncMode by container.preferences.syncMode.collectAsState()
  val modelTier by container.preferences.speechModelTier.collectAsState()
  val playerMode by container.preferences.playerMode.collectAsState()
  val columnWidth by container.preferences.columnWidth.collectAsState()

  val activePreset = appearance.resolvePreset(systemDark)
  val palette = remember(activePreset, appearance) {
    buildReaderPalette(activePreset, appearance.accent, appearance.oledPureBlack, appearance.textContrast)
  }
  val composeFont = remember(fontFamilyPref) { DesktopTypographyTokens.readerFontFamily(fontFamilyPref) }

  val currentBook = remember(library, playback.infoHash) {
    library.firstOrNull { it.infoHash == playback.infoHash }
  }
  val audioFiles = currentBook?.audioFiles ?: playback.queue
  val currentFile = remember(audioFiles, playback.fileIndex) {
    audioFiles.firstOrNull { it.index == playback.fileIndex }
  }
  val identity = remember(
    currentBook?.catalogBook, currentFile?.name, currentFile?.directory,
    playback.chapterTitle, currentBook?.name, playback.bookTitle, currentBook?.catalogTitle, audioFiles.size,
  ) {
    currentBook?.catalogBook?.let { BookIdentity(it.title, it.author) }
      ?: BookIdentityResolver.resolve(
        fileName = currentFile?.name ?: playback.chapterTitle,
        directory = currentFile?.directory,
        container = currentBook?.name ?: playback.bookTitle,
        catalogTitle = currentBook?.catalogTitle,
        chapterTrack = audioFiles.size > 1,
      )
  }

  val listState = key(readAlong.track, readAlong.bookId, readAlong.source) { rememberLazyListState() }
  var following by remember(readAlong.track, readAlong.bookId, readAlong.source) { mutableStateOf(true) }
  var followingBeforeCorrection by remember(readAlong.track, readAlong.bookId, readAlong.source) { mutableStateOf(true) }
  var followTriggerNonce by remember { mutableLongStateOf(0L) }
  var handledCorrectionEvent by remember(readAlong.track, readAlong.bookId, readAlong.source) { mutableLongStateOf(-1L) }

  var showSidePanel by remember { mutableStateOf(false) }
  var sidePanelTab by remember { mutableIntStateOf(0) }
  var showSearchDialog by remember { mutableStateOf(false) }
  var showBookNavDialog by remember { mutableStateOf(false) }
  var showAppearanceDialog by remember { mutableStateOf(false) }
  var showSyncCoverageDialog by remember { mutableStateOf(false) }
  var showAdjustmentDialog by remember { mutableStateOf(false) }
  var showTracksDialog by remember { mutableStateOf(false) }
  var showChaptersHintDialog by remember { mutableStateOf(false) }
  var showOptionsMenu by remember { mutableStateOf(false) }
  var showSpeedDialog by remember { mutableStateOf(false) }
  var showBookmarkDialog by remember { mutableStateOf(false) }
  var prefillBookmarkNote by remember { mutableStateOf("") }
  var showReplaceScriptConfirm by remember { mutableStateOf(false) }

  var bookIdBeforeSearch by remember { mutableStateOf<String?>(null) }
  var importStartedInSearch by remember { mutableStateOf(false) }
  var handledAccessNonce by remember { mutableLongStateOf(readAlong.interactiveAccessNonce) }
  var scrollTargetSentenceId by remember { mutableStateOf<Long?>(null) }
  var scrollTargetNonce by remember { mutableLongStateOf(0L) }
  var handledToggleFollowNonce by remember { mutableLongStateOf(toggleFollowNonce) }
  var handledBookSearchNonce by remember { mutableLongStateOf(openBookSearchNonce) }

  val readerVisible = playerMode != DesktopPlayerMode.COVER
  DisposableEffect(readerVisible) {
    container.readAlong.setReaderVisible(readerVisible)
    onDispose { container.readAlong.setReaderVisible(false) }
  }

  // Register Escape priority handler: close side panel or cancel Correct Sync before popping route.
  DisposableEffect(showSidePanel, readAlong.correction.isEditing) {
    onRegisterEscapeHandler {
      when {
        readAlong.correction.isEditing -> {
          container.readAlong.cancelCorrection()
          following = followingBeforeCorrection
          true
        }
        showSidePanel -> {
          showSidePanel = false
          true
        }
        else -> false
      }
    }
    onDispose { onRegisterEscapeHandler(null) }
  }

  // Handle F shortcut from DesktopMain.
  LaunchedEffect(toggleFollowNonce) {
    if (toggleFollowNonce > handledToggleFollowNonce) {
      handledToggleFollowNonce = toggleFollowNonce
      if (readAlong.bookId != null && !readAlong.correction.isEditing) {
        if (!following) {
          following = true
          followTriggerNonce++
        } else {
          following = false
        }
      }
    }
  }

  // Handle Ctrl+F shortcut from DesktopMain.
  LaunchedEffect(openBookSearchNonce) {
    if (openBookSearchNonce > handledBookSearchNonce) {
      handledBookSearchNonce = openBookSearchNonce
      if (readAlong.bookId != null) {
        showBookNavDialog = true
      }
    }
  }

  // Resume following automatically when a Correct Sync operation succeeds.
  LaunchedEffect(readAlong.correction.phase, readAlong.correction.event) {
    if (readAlong.correction.phase == SyncCorrectionPhase.APPLIED && handledCorrectionEvent != readAlong.correction.event) {
      handledCorrectionEvent = readAlong.correction.event
      following = true
      followTriggerNonce++
      onShowMessage("Text aligned to current audio position.")
    }
  }

  // Auto-close Find Book Text only when a different book attaches or an import finishes.
  LaunchedEffect(readAlong.bookId, readAlong.phase, readAlong.searching, showSearchDialog) {
    if (!showSearchDialog) return@LaunchedEffect
    if (readAlong.phase == ReadAlongPhase.LOADING && !readAlong.searching) {
      importStartedInSearch = true
    } else if (
      readAlong.bookId != null &&
      (readAlong.bookId != bookIdBeforeSearch || importStartedInSearch) &&
      !readAlong.searching &&
      readAlong.phase != ReadAlongPhase.LOADING
    ) {
      showSearchDialog = false
      importStartedInSearch = false
    }
  }

  // Open visible Edge WebView2 verification popup when a source requires human verification.
  LaunchedEffect(readAlong.interactiveAccessNonce) {
    val url = readAlong.accessUrl
    if (readAlong.interactiveAccessNonce > handledAccessNonce && !url.isNullOrBlank()) {
      handledAccessNonce = readAlong.interactiveAccessNonce
      DesktopSiteAccessDialog.open(
        url = url,
        isDownloadAccess = readAlong.isDownloadAccess,
        onResultHtml = { html, finalUrl -> container.readAlong.acceptRenderedSearch(html, finalUrl) },
      )
    }
  }

  val beginCorrection: (Long?) -> Unit = { sentenceId ->
    if (!readAlong.correction.isEditing) followingBeforeCorrection = following
    following = false
    container.readAlong.beginCorrection(sentenceId)
  }

  fun openFindBookText() {
    bookIdBeforeSearch = readAlong.bookId
    importStartedInSearch = false
    showSearchDialog = true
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
      .onSuccess { onShowMessage("Exported to ${target.name}") }
      .onFailure { onShowMessage(it.message ?: "Export failed.") }
  }

  val timedById = remember(readAlong.lines) {
    buildMap<Long, TimedLine>(readAlong.lines.size) {
      readAlong.lines.forEach { put(it.id, it) }
    }
  }

  val chapterLabel = remember(playback.currentQueueIndex, playback.queue.size) {
    if (playback.currentQueueIndex >= 0 && playback.queue.isNotEmpty()) {
      "Chapter ${playback.currentQueueIndex + 1} of ${playback.queue.size}"
    } else null
  }

  Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    // Clean Studio Top Bar
    Surface(
      color = MaterialTheme.colorScheme.surface,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        DesktopTooltip("Back (Esc)") {
          IconButton(onClick = onBack, modifier = Modifier.size(36.dp).handPointer()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", Modifier.size(20.dp))
          }
        }
        Column(Modifier.weight(1f)) {
          Text(
            text = identity.title.ifBlank { playback.bookTitle.ifBlank { "Now Playing" } },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          val sub = listOfNotNull(chapterLabel, playback.chapterTitle.takeIf { it.isNotBlank() }).joinToString(" · ")
          if (sub.isNotBlank()) {
            Text(
              text = sub,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        // 3-Mode Segmented Switcher (Split / Focus Reader / Cover)
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
          Row(Modifier.padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            DesktopPlayerMode.entries.forEach { mode ->
              val selected = playerMode == mode
              Surface(
                onClick = { container.preferences.setPlayerMode(mode) },
                shape = RoundedCornerShape(8.dp),
                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.handPointer(),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                  val icon = when (mode) {
                    DesktopPlayerMode.SPLIT -> Icons.Default.VerticalSplit
                    DesktopPlayerMode.FOCUS_READER -> Icons.AutoMirrored.Filled.MenuBook
                    DesktopPlayerMode.COVER -> Icons.Default.Album
                  }
                  Icon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  Text(
                    text = mode.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
            }
          }
        }

        DesktopTooltip("Add bookmark") {
          IconButton(
            onClick = {
              prefillBookmarkNote = ""
              showBookmarkDialog = true
            },
            enabled = playback.hasMedia,
            modifier = Modifier.size(36.dp).handPointer(playback.hasMedia),
          ) {
            Icon(Icons.Default.BookmarkAdd, "Add bookmark", Modifier.size(20.dp))
          }
        }

        DesktopTooltip("Chapters & Bookmarks") {
          FilledTonalIconToggleButton(
            checked = showSidePanel,
            onCheckedChange = { showSidePanel = it },
            enabled = playback.hasMedia,
            modifier = Modifier.size(36.dp).handPointer(playback.hasMedia),
          ) {
            Icon(Icons.Default.FormatListNumbered, "Chapters & Bookmarks", Modifier.size(20.dp))
          }
        }
      }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    // Main Content Area + Slide-Over Chapters/Bookmarks Side Panel
    Row(Modifier.weight(1f).fillMaxWidth()) {
      BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().padding(14.dp)) {
        val canSplit = maxWidth >= 740.dp
        val effectiveMode = if (playerMode == DesktopPlayerMode.SPLIT && !canSplit) DesktopPlayerMode.FOCUS_READER else playerMode

        val readerSurface: @Composable (Modifier) -> Unit = { mod ->
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = palette.background,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = mod,
          ) {
            Column(Modifier.fillMaxSize()) {
              // Android-Parity Single-Row Reader Header
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .background(palette.headerBackground)
                  .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Row(
                  modifier = Modifier.weight(1f),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  if (readAlong.correction.isEditing) {
                    Surface(shape = RoundedCornerShape(10.dp), color = palette.activeHighlightFill) {
                      Text(
                        "Correct sync",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.activeText,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                      )
                    }
                  } else {
                    val badge = desktopSyncBadgeLabel(readAlong)
                    if (badge != null) {
                      DesktopTooltip("Sync details, Whisper model & horizon") {
                        Surface(
                          shape = RoundedCornerShape(10.dp),
                          color = palette.chipContainer,
                          modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .handPointer()
                            .clickable { showSyncCoverageDialog = true },
                        ) {
                          Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                          ) {
                            if (readAlong.syncCoverage?.isSyncingNow == true || readAlong.preparingAhead || readAlong.phase == ReadAlongPhase.PREPARING) {
                              CircularProgressIndicator(
                                modifier = Modifier.size(11.dp),
                                strokeWidth = 1.6.dp,
                                color = palette.accent,
                              )
                            }
                            Text(
                              text = badge,
                              style = MaterialTheme.typography.labelSmall,
                              color = palette.mutedText,
                              maxLines = 1,
                              overflow = TextOverflow.Ellipsis,
                            )
                          }
                        }
                      }
                    } else {
                      Text(
                        "Read-Along",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.mutedText,
                      )
                    }
                  }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                  if (readAlong.bookId != null) {
                    DesktopTooltip("Chapters & Search in book (Ctrl+F)") {
                      IconButton(onClick = { showBookNavDialog = true }, modifier = Modifier.size(34.dp).handPointer()) {
                        Icon(Icons.Default.Search, "Search or jump chapters", tint = palette.mutedText, modifier = Modifier.size(18.dp))
                      }
                    }
                  }
                  DesktopTooltip("Reading appearance, font & column width") {
                    IconButton(onClick = { showAppearanceDialog = true }, modifier = Modifier.size(34.dp).handPointer()) {
                      Icon(Icons.Default.Palette, "Reading appearance", tint = palette.mutedText, modifier = Modifier.size(18.dp))
                    }
                  }
                  Box {
                    DesktopTooltip("Text & sync options") {
                      IconButton(onClick = { showOptionsMenu = true }, modifier = Modifier.size(34.dp).handPointer()) {
                        TextSettingsGlyph(tint = palette.accent)
                      }
                    }
                    DropdownMenu(expanded = showOptionsMenu, onDismissRequest = { showOptionsMenu = false }) {
                      DropdownMenuItem(
                        text = { Text("Appearance & text layout") },
                        onClick = { showOptionsMenu = false; showAppearanceDialog = true },
                      )
                      if (readAlong.bookId != null) {
                        DropdownMenuItem(
                          text = { Text("Sync coverage & Whisper model") },
                          onClick = { showOptionsMenu = false; showSyncCoverageDialog = true },
                        )
                        DropdownMenuItem(
                          text = { Text("Correct sync") },
                          onClick = { showOptionsMenu = false; beginCorrection(null) },
                        )
                      }
                      if (readAlong.isScriptSource) {
                        DropdownMenuItem(
                          text = { Text(if (readAlong.transcribingFullTrack) "Stop full transcription" else "Transcribe entire track") },
                          onClick = { showOptionsMenu = false; container.readAlong.setTranscribeFullTrack(!readAlong.transcribingFullTrack) },
                        )
                        DropdownMenuItem(
                          text = { Text("Export script (.txt)") },
                          enabled = readAlong.lines.any { it.text.isNotBlank() },
                          onClick = {
                            showOptionsMenu = false
                            exportFile(
                              ScriptExporter.suggestedFileName(identity.title.ifBlank { playback.bookTitle }, playback.chapterTitle, "txt"),
                              container.readAlong.exportCurrentScriptTxt(),
                            )
                          },
                        )
                        if (container.readAlong.hasMultiChapterScripts()) {
                          DropdownMenuItem(
                            text = { Text("Export book script (.txt)") },
                            onClick = {
                              showOptionsMenu = false
                              exportFile(
                                ScriptExporter.suggestedFileName(identity.title.ifBlank { playback.bookTitle }, "Full Script", "txt"),
                                container.readAlong.exportWholeBookScriptTxt(),
                              )
                            },
                          )
                        }
                        DropdownMenuItem(
                          text = { Text("Export timestamps (.srt)") },
                          enabled = readAlong.lines.any { it.isTimed },
                          onClick = {
                            showOptionsMenu = false
                            exportFile(
                              ScriptExporter.suggestedFileName(identity.title.ifBlank { playback.bookTitle }, playback.chapterTitle, "srt"),
                              container.readAlong.exportCurrentScriptSrt(),
                            )
                          },
                        )
                      }
                      HorizontalDivider()
                      DropdownMenuItem(
                        text = {
                          Text(
                            when {
                              readAlong.bookId == null -> "Find book text"
                              readAlong.isScriptSource -> "Replace with ebook"
                              else -> "Replace edition"
                            }
                          )
                        },
                        onClick = { showOptionsMenu = false; openFindBookText() },
                      )
                      DropdownMenuItem(
                        text = { Text("Import EPUB / PDF / FB2 / TXT") },
                        onClick = { showOptionsMenu = false; pickBookFile() },
                      )
                      if (!readAlong.isScriptSource) {
                        DropdownMenuItem(
                          text = { Text("Generate script from audio") },
                          onClick = {
                            showOptionsMenu = false
                            if (readAlong.bookId == null) container.readAlong.startScriptGeneration()
                            else showReplaceScriptConfirm = true
                          },
                        )
                        if (audioFiles.size > 1 && readAlong.bookId != null) {
                          DropdownMenuItem(
                            text = { Text("Select audio tracks") },
                            onClick = { showOptionsMenu = false; showTracksDialog = true },
                          )
                        }
                      }
                      if (readAlong.bookId != null) {
                        HorizontalDivider()
                        DropdownMenuItem(
                          text = {
                            Text(
                              if (readAlong.isScriptSource) "Clear generated script" else "Detach book text",
                              color = MaterialTheme.colorScheme.error,
                            )
                          },
                          onClick = { showOptionsMenu = false; container.readAlong.removeBookText() },
                        )
                      }
                    }
                  }
                }
              }

              HorizontalDivider(color = palette.mutedText.copy(alpha = 0.16f))

              // Interactive Correct Sync Bar
              if (readAlong.correction.isEditing) {
                val corr = readAlong.correction
                Surface(color = palette.headerBackground.copy(alpha = 0.85f), modifier = Modifier.fillMaxWidth()) {
                  Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                      corr.message ?: "Click a sentence, then press Sync now when it begins.",
                      style = MaterialTheme.typography.bodySmall,
                      color = palette.bodyText,
                    )
                    corr.target?.let { target ->
                      timedById[target.sentenceId]?.let { line ->
                        Text(
                          "Selected: \"${line.text}\"",
                          style = MaterialTheme.typography.labelSmall,
                          color = palette.mutedText,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                        )
                      }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                      FilledTonalButton(
                        onClick = { corr.target?.let(container.playback::syncReadAlongNow) },
                        enabled = corr.target != null && corr.phase != SyncCorrectionPhase.MATCHING,
                        modifier = Modifier.handPointer(corr.target != null),
                      ) {
                        if (corr.phase == SyncCorrectionPhase.MATCHING) {
                          CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                          Spacer(Modifier.width(6.dp))
                          Text("Matching…")
                        } else {
                          Text("Sync now")
                        }
                      }
                      if (corr.canRetry) {
                        OutlinedButton(onClick = container.readAlong::retryCorrection) { Text("Retry matching") }
                      }
                      OutlinedButton(onClick = { showAdjustmentDialog = true }) { Text("Fine-tune & tools") }
                      TextButton(onClick = {
                        container.readAlong.cancelCorrection()
                        following = followingBeforeCorrection
                      }) { Text("Cancel") }
                    }
                  }
                }
                HorizontalDivider(color = palette.mutedText.copy(alpha = 0.16f))
              } else if (readAlong.canUndoCorrection) {
                Row(
                  modifier = Modifier.fillMaxWidth().background(palette.headerBackground.copy(alpha = 0.5f)).padding(horizontal = 14.dp, vertical = 4.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Text("Text aligned", style = MaterialTheme.typography.labelSmall, color = palette.mutedText)
                  TextButton(onClick = container.readAlong::undoSyncCorrection) { Text("Undo correction") }
                }
                HorizontalDivider(color = palette.mutedText.copy(alpha = 0.14f))
              }

              // Reader Body
              Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                  readAlong.phase == ReadAlongPhase.LOADING -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(color = palette.accent)
                        Text(readAlong.message ?: "Loading book text…", style = MaterialTheme.typography.bodyMedium, color = palette.mutedText)
                      }
                    }
                  }
                  readAlong.bookId == null -> {
                    Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                      Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.widthIn(max = 460.dp),
                      ) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(48.dp), tint = palette.accent)
                        Text(
                          "Follow along as you listen",
                          style = MaterialTheme.typography.titleMedium,
                          color = palette.activeText,
                        )
                        Text(
                          "Search for a matching ebook, import a local EPUB/PDF/FB2/TXT, or generate a live transcript with pre-bundled Whisper models.",
                          style = MaterialTheme.typography.bodySmall,
                          color = palette.mutedText,
                          textAlign = TextAlign.Center,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                          Button(onClick = ::openFindBookText, modifier = Modifier.handPointer()) { Text("Find book text") }
                          OutlinedButton(onClick = ::pickBookFile, modifier = Modifier.handPointer()) { Text("Import file") }
                          FilledTonalButton(
                            onClick = { container.readAlong.startScriptGeneration() },
                            modifier = Modifier.handPointer(),
                          ) { Text("Generate script") }
                        }
                      }
                    }
                  }
                  readAlong.isScriptSource && readAlong.lines.isEmpty() && readAlong.phase == ReadAlongPhase.ERROR -> {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Script generation paused", style = MaterialTheme.typography.titleSmall, color = palette.activeText)
                        Text(
                          readAlong.message ?: "Audio isn't ready to decode yet. Retry once buffering catches up.",
                          style = MaterialTheme.typography.bodySmall,
                          color = palette.mutedText,
                          textAlign = TextAlign.Center,
                        )
                        FilledTonalButton(onClick = { container.readAlong.retryCurrentPassage() }) { Text("Retry matching") }
                      }
                    }
                  }
                  readAlong.isScriptSource && readAlong.lines.isEmpty() -> {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp, color = palette.accent)
                        Text("Listening to audio and writing script…", style = MaterialTheme.typography.titleSmall, color = palette.activeText)
                        Text(
                          "First lines appear in a few seconds · Audio keeps playing",
                          style = MaterialTheme.typography.bodySmall,
                          color = palette.mutedText,
                        )
                        if (!readAlong.transcribingFullTrack) {
                          TextButton(onClick = { container.readAlong.setTranscribeFullTrack(true) }) {
                            Text("Transcribe entire track")
                          }
                        }
                      }
                    }
                  }
                  else -> {
                    val activeId = readAlong.lines.getOrNull(readAlong.activeLineIndex)?.id
                    val selectedId = readAlong.correction.target?.sentenceId.takeIf { readAlong.correction.isEditing }
                    DesktopFlowingReader(
                      paragraphs = readAlong.paragraphs,
                      listState = listState,
                      textSizeSp = textSize,
                      lineSpacingExtraSp = spacingPref.extraSp,
                      fontFamily = composeFont,
                      columnMaxWidth = columnWidth.maxWidthDp?.dp ?: Dp.Unspecified,
                      palette = palette,
                      activeSentenceId = activeId,
                      selectedSentenceId = selectedId,
                      following = following,
                      followTriggerNonce = followTriggerNonce,
                      editing = readAlong.correction.isEditing,
                      scrollTargetSentenceId = scrollTargetSentenceId,
                      scrollTargetNonce = scrollTargetNonce,
                      isSentenceTimed = { id -> timedById[id]?.isTimed == true },
                      onSentenceClick = { id ->
                        if (readAlong.correction.isEditing) {
                          container.readAlong.selectCorrectionSentence(id)
                        } else {
                          val line = timedById[id]
                          if (line != null && line.isTimed) {
                            container.playback.seekToLine(line)
                            following = true
                            followTriggerNonce++
                          }
                        }
                      },
                      onSentenceSyncHere = { id ->
                        if (readAlong.correction.isEditing) {
                          container.readAlong.selectCorrectionSentence(id)
                        } else {
                          container.readAlong.syncHere(id)
                        }
                      },
                      onSentenceBookmarkQuote = { quote ->
                        prefillBookmarkNote = quote
                        showBookmarkDialog = true
                      },
                      onUserManualScroll = { following = false },
                      onCopiedMessage = onShowMessage,
                      modifier = Modifier.fillMaxSize(),
                    )

                    // Floating "Follow narration" resume pill when user scrolled manually
                    androidx.compose.animation.AnimatedVisibility(
                      visible = !following && !readAlong.correction.isEditing && readAlong.lines.isNotEmpty(),
                      enter = fadeIn() + slideInVertically { it / 2 },
                      exit = fadeOut() + slideOutVertically { it / 2 },
                      modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
                    ) {
                      Surface(
                        onClick = {
                          following = true
                          followTriggerNonce++
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shadowElevation = 6.dp,
                        modifier = Modifier.handPointer(),
                      ) {
                        Row(
                          modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                          verticalAlignment = Alignment.CenterVertically,
                          horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                          Icon(Icons.Default.MyLocation, null, Modifier.size(16.dp))
                          Text("Follow narration", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        }
                      }
                    }
                  }
                }
              }
            }
          }
        }

        when (effectiveMode) {
          DesktopPlayerMode.SPLIT -> {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
              DesktopControlsCard(
                playback = playback,
                progressFlow = container.playback.progress,
                displayTitle = identity.title.ifBlank { playback.bookTitle },
                displayAuthor = identity.author,
                onPrevious = container.playback::previous,
                onBackTen = { container.playback.skipBy(-10_000L) },
                onPlayPause = container.playback::togglePlayPause,
                onForwardThirty = { container.playback.skipBy(30_000L) },
                onNext = container.playback::next,
                onSeek = container.playback::seekTo,
                onSpeedClick = { showSpeedDialog = true },
                onToggleBoost = container.playback::toggleVoiceBoost,
                onVolumeChange = container.playback::setVolume,
                onToggleMute = container.playback::toggleMute,
                modifier = Modifier.width(316.dp).fillMaxHeight(),
              )
              readerSurface(Modifier.weight(1f).fillMaxHeight())
            }
          }
          DesktopPlayerMode.FOCUS_READER -> {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
              readerSurface(Modifier.weight(1f).fillMaxWidth())
              DesktopFocusBottomBar(
                playback = playback,
                progressFlow = container.playback.progress,
                onPrevious = container.playback::previous,
                onBackTen = { container.playback.skipBy(-10_000L) },
                onPlayPause = container.playback::togglePlayPause,
                onForwardThirty = { container.playback.skipBy(30_000L) },
                onNext = container.playback::next,
                onSeek = container.playback::seekTo,
                onSpeedClick = { showSpeedDialog = true },
                onToggleBoost = container.playback::toggleVoiceBoost,
                onVolumeChange = container.playback::setVolume,
                onToggleMute = container.playback::toggleMute,
              )
            }
          }
          DesktopPlayerMode.COVER -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              DesktopControlsCard(
                playback = playback,
                progressFlow = container.playback.progress,
                displayTitle = identity.title.ifBlank { playback.bookTitle },
                displayAuthor = identity.author,
                onPrevious = container.playback::previous,
                onBackTen = { container.playback.skipBy(-10_000L) },
                onPlayPause = container.playback::togglePlayPause,
                onForwardThirty = { container.playback.skipBy(30_000L) },
                onNext = container.playback::next,
                onSeek = container.playback::seekTo,
                onSpeedClick = { showSpeedDialog = true },
                onToggleBoost = container.playback::toggleVoiceBoost,
                onVolumeChange = container.playback::setVolume,
                onToggleMute = container.playback::toggleMute,
                largeCover = true,
                modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().fillMaxHeight(),
              )
            }
          }
        }
      }

      // Slide-Over Chapters & Bookmarks Side Panel
      AnimatedVisibility(
        visible = showSidePanel,
        enter = expandHorizontally(expandFrom = Alignment.End) + fadeIn(),
        exit = shrinkHorizontally(shrinkTowards = Alignment.End) + fadeOut(),
      ) {
        Row(Modifier.fillMaxHeight()) {
          VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
          DesktopChaptersBookmarksPanel(
            playback = playback,
            selectedTab = sidePanelTab,
            onSelectTab = { sidePanelTab = it },
            onSelectChapter = { idx -> container.playback.jumpToQueueIndex(idx) },
            onJumpBookmark = { bm -> container.playback.jumpToBookmark(bm) },
            onAddBookmarkHere = {
              prefillBookmarkNote = ""
              showBookmarkDialog = true
            },
            onDeleteBookmark = container.playback::deleteBookmark,
            onClose = { showSidePanel = false },
            modifier = Modifier.width(316.dp).fillMaxHeight(),
          )
        }
      }
    }
  }

  // ---------- Dialogs ----------

  if (showSearchDialog) {
    DesktopFindBookTextDialog(
      initialTitle = identity.title.ifBlank { playback.bookTitle },
      initialAuthor = identity.author,
      readAlong = readAlong,
      onSearch = { title, author, provider -> container.readAlong.searchBooks(title, author, provider) },
      onDownloadEdition = { ed -> container.readAlong.downloadEdition(ed) },
      onImportLocal = ::pickBookFile,
      onGenerateScript = {
        showSearchDialog = false
        container.readAlong.startScriptGeneration()
      },
      onOpenAccess = { url ->
        if (!readAlong.isDownloadAccess) container.readAlong.clearPendingDownloadForSearch()
        DesktopSiteAccessDialog.open(
          url = url,
          isDownloadAccess = readAlong.isDownloadAccess,
          onResultHtml = { html, finalUrl -> container.readAlong.acceptRenderedSearch(html, finalUrl) },
        )
      },
      onDismiss = {
        showSearchDialog = false
        if (readAlong.bookId != null) container.readAlong.dismissLookupStatus()
      },
    )
  }

  if (showBookNavDialog) {
    DesktopBookNavigationDialog(
      state = readAlong,
      repository = container.readAlong,
      onJumpToSentence = { id ->
        following = false
        scrollTargetSentenceId = id
        scrollTargetNonce++
        showBookNavDialog = false
      },
      onJumpToHit = { hit ->
        if (hit.isTimed) {
          container.playback.seekToLine(TimedLine(hit.sentenceId, hit.startTimeMs, hit.startTimeMs + 1000L, hit.text))
          following = true
          followTriggerNonce++
        } else {
          following = false
          scrollTargetSentenceId = hit.sentenceId
          scrollTargetNonce++
        }
        showBookNavDialog = false
      },
      onDismiss = { showBookNavDialog = false },
    )
  }

  if (showAppearanceDialog) {
    DesktopReaderAppearanceDialog(
      appearance = appearance,
      systemDark = systemDark,
      fontFamily = fontFamilyPref,
      lineSpacing = spacingPref,
      textSize = textSize,
      columnWidth = columnWidth,
      onModeChange = container.preferences::setThemeMode,
      onSelectLightTheme = container.preferences::setLightTheme,
      onSelectDarkTheme = container.preferences::setDarkTheme,
      onAccentChange = container.preferences::setThemeAccent,
      onOledChange = container.preferences::setOledPureBlack,
      onContrastChange = container.preferences::setTextContrast,
      onResetCustomizations = container.preferences::resetThemeCustomizations,
      onFontChange = container.preferences::setFontFamily,
      onSpacingChange = container.preferences::setLineSpacing,
      onSizeChange = container.preferences::setTextSize,
      onColumnWidthChange = container.preferences::setColumnWidth,
      onDismiss = { showAppearanceDialog = false },
    )
  }

  if (showSyncCoverageDialog) {
    DesktopSyncCoverageDialog(
      state = readAlong,
      syncMode = syncMode,
      modelTier = modelTier,
      activeModelTag = container.readAlong.activeSpeechModelTag(),
      onSelectMode = { mode ->
        container.preferences.setSyncMode(mode)
        container.readAlong.onSyncModeChanged()
      },
      onSelectModelTier = { tier -> container.preferences.setSpeechModelTier(tier) },
      onToggleFullTrack = container.readAlong::setTranscribeFullTrack,
      onRetryCurrent = {
        container.readAlong.retryCurrentPassage()
        showSyncCoverageDialog = false
        onShowMessage("Re-syncing current passage…")
      },
      onOpenCorrectSync = {
        showSyncCoverageDialog = false
        beginCorrection(null)
      },
      onExportTxt = {
        showSyncCoverageDialog = false
        exportFile(
          ScriptExporter.suggestedFileName(identity.title.ifBlank { playback.bookTitle }, playback.chapterTitle, "txt"),
          container.readAlong.exportCurrentScriptTxt(),
        )
      },
      onClearScript = {
        showSyncCoverageDialog = false
        container.readAlong.clearGeneratedScript()
      },
      onDismiss = { showSyncCoverageDialog = false },
    )
  }

  if (showAdjustmentDialog) {
    AlertDialog(
      onDismissRequest = { showAdjustmentDialog = false },
      title = { Text("Correct sync & timing tools") },
      text = {
        Column(Modifier.widthIn(min = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text("Offset correction: ${String.format(Locale.US, "%.1f", readAlong.offsetMs / 1000.0)}s", style = MaterialTheme.typography.titleSmall)
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { container.readAlong.adjustOffset(-500L) }, modifier = Modifier.weight(1f)) { Text("−0.5s") }
            OutlinedButton(onClick = container.readAlong::resetSyncCorrection, modifier = Modifier.weight(1f)) { Text("Reset") }
            OutlinedButton(onClick = { container.readAlong.adjustOffset(500L) }, modifier = Modifier.weight(1f)) { Text("+0.5s") }
          }
          if (readAlong.source == TextSyncSource.NARRATION || readAlong.isScriptSource) {
            TextButton(onClick = { container.readAlong.retryCurrentPassage(); showAdjustmentDialog = false }) {
              Text(if (readAlong.isScriptSource) "Re-transcribe passage" else "Re-sync current passage")
            }
          }
          if (readAlong.canChooseChapter) {
            TextButton(onClick = { showAdjustmentDialog = false; showChaptersHintDialog = true }) {
              Text("Choose chapter hint")
            }
          }
          TextButton(onClick = { showAdjustmentDialog = false; showSyncCoverageDialog = true }) {
            Text("Sync coverage & Whisper model")
          }
          if (readAlong.canEstimate) {
            Text(
              "Narration matching is unavailable for this passage. Estimated timing uses reading pace and may drift.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { container.readAlong.useEstimatedTiming(); showAdjustmentDialog = false }) {
              Text("Use estimated timing")
            }
          }
          if (readAlong.source == TextSyncSource.EPUB_PACED) {
            TextButton(onClick = { container.readAlong.useNarrationTiming(); showAdjustmentDialog = false }) {
              Text("Return to narration matching")
            }
          }
          readAlong.isbn?.let {
            Text("ISBN $it · checksum valid.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          Text(
            "${readAlong.matchedSentences} sentences timed · ${readAlong.source?.displayName ?: "No text"}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      },
      confirmButton = { TextButton(onClick = { showAdjustmentDialog = false }) { Text("Done") } },
    )
  }

  if (showChaptersHintDialog && readAlong.canChooseChapter) {
    AlertDialog(
      onDismissRequest = { showChaptersHintDialog = false },
      title = { Text("Choose a chapter hint") },
      text = {
        LazyColumn(Modifier.widthIn(min = 380.dp).heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          items(readAlong.chapters, key = { it.index }) { ch ->
            TextButton(
              onClick = {
                container.readAlong.chooseChapter(ch)
                showChaptersHintDialog = false
                following = false
                container.readAlong.firstSentenceIdForChapter(ch.index)?.let { sid ->
                  scrollTargetSentenceId = sid
                  scrollTargetNonce++
                }
              },
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(ch.title, Modifier.fillMaxWidth(), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
          }
        }
      },
      confirmButton = { TextButton(onClick = { showChaptersHintDialog = false }) { Text("Close") } },
    )
  }

  if (showTracksDialog) {
    var selectedTracks by remember(readAlong.trackIndices, playback.fileIndex) {
      mutableStateOf(readAlong.trackIndices.ifEmpty { setOf(playback.fileIndex) })
    }
    AlertDialog(
      onDismissRequest = { showTracksDialog = false },
      title = { Text("Attach text to audio tracks") },
      text = {
        LazyColumn(Modifier.widthIn(min = 380.dp).heightIn(max = 380.dp)) {
          items(audioFiles, key = { it.index }) { file ->
            Row(
              modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Checkbox(
                checked = file.index in selectedTracks,
                enabled = file.index != playback.fileIndex,
                onCheckedChange = { checked ->
                  selectedTracks = if (checked) selectedTracks + file.index else selectedTracks - file.index
                },
              )
              Text(file.displayTitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
        }
      },
      confirmButton = {
        Button(onClick = {
          container.readAlong.updateTrackSelection(selectedTracks)
          showTracksDialog = false
        }) { Text("Save") }
      },
      dismissButton = { TextButton(onClick = { showTracksDialog = false }) { Text("Cancel") } },
    )
  }

  if (showReplaceScriptConfirm) {
    AlertDialog(
      onDismissRequest = { showReplaceScriptConfirm = false },
      title = { Text("Generate audio script?") },
      text = { Text("This replaces the current companion text on this track with a transcript generated from English audio.") },
      confirmButton = {
        Button(onClick = {
          showReplaceScriptConfirm = false
          container.readAlong.startScriptGeneration()
        }) { Text("Generate") }
      },
      dismissButton = { TextButton(onClick = { showReplaceScriptConfirm = false }) { Text("Cancel") } },
    )
  }

  if (showSpeedDialog) {
    var speed by remember(playback.speed) { mutableStateOf(playback.speed) }
    AlertDialog(
      onDismissRequest = { showSpeedDialog = false },
      title = { Text("Playback Speed") },
      text = {
        Column(Modifier.widthIn(min = 360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            "${String.format(Locale.US, "%.2f", speed)}×",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
          )
          DesktopSlimSlider(value = speed, onValueChange = { speed = it }, valueRange = 0.5f..3.0f, modifier = Modifier.fillMaxWidth())
          FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f).forEach { preset ->
              FilterChip(
                selected = kotlin.math.abs(speed - preset) < 0.03f,
                onClick = { speed = preset; container.playback.setSpeed(preset) },
                label = { Text("${preset}×") },
              )
            }
          }
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = {
              speed = (speed - 0.05f).coerceAtLeast(0.5f)
              container.playback.setSpeed(speed)
            }) { Text("−0.05×") }
            TextButton(onClick = {
              speed = (speed + 0.05f).coerceAtMost(3.0f)
              container.playback.setSpeed(speed)
            }) { Text("+0.05×") }
          }
        }
      },
      confirmButton = {
        Button(onClick = { container.playback.setSpeed(speed); showSpeedDialog = false }) { Text("Done") }
      },
    )
  }

  if (showBookmarkDialog) {
    val liveProg by container.playback.progress.collectAsState()
    var note by remember(prefillBookmarkNote) { mutableStateOf(prefillBookmarkNote) }
    val activeQuote = remember(readAlong.activeLineIndex, readAlong.lines, readAlong.correction.target) {
      (readAlong.correction.target?.sentenceId?.let { id -> readAlong.lines.firstOrNull { it.id == id }?.text }
        ?: readAlong.lines.getOrNull(readAlong.activeLineIndex)?.text)?.takeIf { it.isNotBlank() }
    }
    AlertDialog(
      onDismissRequest = { showBookmarkDialog = false },
      title = { Text("Add Bookmark at ${formatDuration(liveProg.positionMs)}") },
      text = {
        Column(Modifier.widthIn(min = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text("Save this moment with an optional note:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          if (activeQuote != null) {
            SuggestionChip(
              onClick = { note = "\"$activeQuote\"" },
              label = { Text("Quote active sentence", maxLines = 1) },
            )
          }
          OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            placeholder = { Text("Note or quote…") },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth().trackDesktopTextInputFocus(),
          )
        }
      },
      confirmButton = {
        Button(onClick = {
          container.playback.addBookmark(note)
          showBookmarkDialog = false
          onShowMessage("Bookmark saved.")
        }) { Text("Save Bookmark") }
      },
      dismissButton = { TextButton(onClick = { showBookmarkDialog = false }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun DesktopControlsCard(
  playback: PlaybackUi,
  progressFlow: StateFlow<DesktopPlaybackProgress>,
  displayTitle: String,
  displayAuthor: String,
  onPrevious: () -> Unit,
  onBackTen: () -> Unit,
  onPlayPause: () -> Unit,
  onForwardThirty: () -> Unit,
  onNext: () -> Unit,
  onSeek: (Long) -> Unit,
  onSpeedClick: () -> Unit,
  onToggleBoost: () -> Unit,
  onVolumeChange: (Int) -> Unit,
  onToggleMute: () -> Unit,
  largeCover: Boolean = false,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = modifier,
  ) {
    Column(
      modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = if (largeCover) 260.dp else 210.dp, max = if (largeCover) 360.dp else 270.dp),
      ) {
        DesktopAsyncImage(
          source = playback.coverUrl,
          contentDescription = displayTitle,
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize().padding(10.dp),
          placeholder = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
            }
          },
        )
      }

      Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = displayTitle.ifBlank { "Nothing playing" },
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        val sub = listOf(displayAuthor, playback.chapterTitle)
          .filter { it.isNotBlank() && !it.equals(displayTitle, ignoreCase = true) }
          .joinToString(" · ")
        if (sub.isNotBlank()) {
          Text(
            text = sub,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      DesktopSeekSection(
        trackKey = "${playback.infoHash}:${playback.fileIndex}",
        hasMedia = playback.hasMedia,
        progressFlow = progressFlow,
        onSeek = onSeek,
      )

      // Transport Controls
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        DesktopTooltip("Previous chapter") {
          IconButton(onClick = onPrevious, enabled = playback.hasMedia, modifier = Modifier.handPointer(playback.hasMedia)) {
            Icon(Icons.Default.SkipPrevious, "Previous")
          }
        }
        DesktopTooltip("Back 10s (← / J)") {
          FilledTonalIconButton(onClick = onBackTen, enabled = playback.hasMedia, modifier = Modifier.size(40.dp).handPointer(playback.hasMedia)) {
            Icon(Icons.Default.Replay10, "Back 10s", Modifier.size(20.dp))
          }
        }
        DesktopTooltip(if (playback.isPlaying) "Pause (Space)" else "Play (Space)") {
          FilledIconButton(
            onClick = onPlayPause,
            enabled = playback.hasMedia,
            modifier = Modifier.size(52.dp).handPointer(playback.hasMedia),
          ) {
            Icon(
              if (playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
              if (playback.isPlaying) "Pause" else "Play",
              Modifier.size(28.dp),
            )
          }
        }
        DesktopTooltip("Forward 30s (→ / L)") {
          FilledTonalIconButton(onClick = onForwardThirty, enabled = playback.hasMedia, modifier = Modifier.size(40.dp).handPointer(playback.hasMedia)) {
            Icon(Icons.Default.Forward30, "Forward 30s", Modifier.size(20.dp))
          }
        }
        DesktopTooltip("Next chapter") {
          IconButton(onClick = onNext, enabled = playback.hasNext, modifier = Modifier.handPointer(playback.hasNext)) {
            Icon(Icons.Default.SkipNext, "Next")
          }
        }
      }

      // Speed & Boost Pills
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
          onClick = onSpeedClick,
          enabled = playback.hasMedia,
          shape = RoundedCornerShape(10.dp),
          color = MaterialTheme.colorScheme.surfaceContainer,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.weight(1f).handPointer(playback.hasMedia),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(Icons.Default.Speed, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(6.dp))
            Text("${String.format(Locale.US, "%.2f", playback.speed).trimEnd('0').trimEnd('.')}×", style = MaterialTheme.typography.labelMedium)
          }
        }
        Surface(
          onClick = onToggleBoost,
          enabled = playback.hasMedia,
          shape = RoundedCornerShape(10.dp),
          color = if (playback.isVoiceBoost) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
          border = BorderStroke(1.dp, if (playback.isVoiceBoost) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.weight(1f).handPointer(playback.hasMedia),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              Icons.Default.GraphicEq,
              null,
              Modifier.size(16.dp),
              tint = if (playback.isVoiceBoost) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(6.dp))
            Text(
              if (playback.isVoiceBoost) "Boost on" else "Boost",
              style = MaterialTheme.typography.labelMedium,
              color = if (playback.isVoiceBoost) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            )
          }
        }
      }

      // Desktop Volume & Mute Control
      DesktopVolumeControl(
        volume = playback.volume,
        muted = playback.isMuted,
        onVolumeChange = onVolumeChange,
        onToggleMute = onToggleMute,
        modifier = Modifier.fillMaxWidth(),
      )

      if (playback.isBuffering) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.8.dp)
          Text("Buffering audio…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
      playback.error?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
      }
    }
  }
}

@Composable
private fun DesktopFocusBottomBar(
  playback: PlaybackUi,
  progressFlow: StateFlow<DesktopPlaybackProgress>,
  onPrevious: () -> Unit,
  onBackTen: () -> Unit,
  onPlayPause: () -> Unit,
  onForwardThirty: () -> Unit,
  onNext: () -> Unit,
  onSeek: (Long) -> Unit,
  onSpeedClick: () -> Unit,
  onToggleBoost: () -> Unit,
  onVolumeChange: (Int) -> Unit,
  onToggleMute: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      DesktopAsyncImage(
        source = playback.coverUrl,
        contentDescription = playback.bookTitle,
        modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)),
        placeholder = {
          Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
          }
        },
      )

      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        IconButton(onClick = onPrevious, enabled = playback.hasMedia, modifier = Modifier.size(34.dp).handPointer(playback.hasMedia)) {
          Icon(Icons.Default.SkipPrevious, "Previous", Modifier.size(18.dp))
        }
        IconButton(onClick = onBackTen, enabled = playback.hasMedia, modifier = Modifier.size(34.dp).handPointer(playback.hasMedia)) {
          Icon(Icons.Default.Replay10, "Back 10s", Modifier.size(18.dp))
        }
        FilledIconButton(onClick = onPlayPause, enabled = playback.hasMedia, modifier = Modifier.size(38.dp).handPointer(playback.hasMedia)) {
          Icon(if (playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/Pause", Modifier.size(20.dp))
        }
        IconButton(onClick = onForwardThirty, enabled = playback.hasMedia, modifier = Modifier.size(34.dp).handPointer(playback.hasMedia)) {
          Icon(Icons.Default.Forward30, "Forward 30s", Modifier.size(18.dp))
        }
        IconButton(onClick = onNext, enabled = playback.hasNext, modifier = Modifier.size(34.dp).handPointer(playback.hasNext)) {
          Icon(Icons.Default.SkipNext, "Next", Modifier.size(18.dp))
        }
      }

      DesktopSeekSection(
        trackKey = "${playback.infoHash}:${playback.fileIndex}",
        hasMedia = playback.hasMedia,
        progressFlow = progressFlow,
        onSeek = onSeek,
        inlineTimes = true,
        modifier = Modifier.weight(1f),
      )

      TextButton(onClick = onSpeedClick, enabled = playback.hasMedia, modifier = Modifier.handPointer(playback.hasMedia)) {
        Text("${String.format(Locale.US, "%.2f", playback.speed).trimEnd('0').trimEnd('.')}×", style = MaterialTheme.typography.labelMedium)
      }
      IconToggleButton(checked = playback.isVoiceBoost, onCheckedChange = { onToggleBoost() }, modifier = Modifier.size(34.dp).handPointer()) {
        Icon(
          Icons.Default.GraphicEq,
          "Voice Boost",
          Modifier.size(18.dp),
          tint = if (playback.isVoiceBoost) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      DesktopVolumeControl(
        volume = playback.volume,
        muted = playback.isMuted,
        onVolumeChange = onVolumeChange,
        onToggleMute = onToggleMute,
        compact = true,
        modifier = Modifier.width(136.dp),
      )
    }
  }
}

/** Isolated leaf seek slider subscribing strictly to [progressFlow] so 350 ms ticks never recompose the player. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DesktopSeekSection(
  trackKey: String,
  hasMedia: Boolean,
  progressFlow: StateFlow<DesktopPlaybackProgress>,
  onSeek: (Long) -> Unit,
  inlineTimes: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val prog by progressFlow.collectAsState()
  var dragFraction by remember(trackKey) { mutableStateOf<Float?>(null) }
  var showRemaining by remember { mutableStateOf(false) }
  val safeDur = prog.durationMs.coerceAtLeast(1L)
  val fraction = dragFraction ?: (prog.positionMs.toFloat() / safeDur).coerceIn(0f, 1f)
  val displayedPos = dragFraction?.let { (it * prog.durationMs).toLong() } ?: prog.positionMs
  val rightLabel = if (showRemaining && prog.durationMs > 0L) {
    "−${formatDuration((prog.durationMs - displayedPos).coerceAtLeast(0L))}"
  } else {
    formatDuration(prog.durationMs)
  }
  if (inlineTimes) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(formatDuration(displayedPos), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      DesktopSlimSlider(
        value = fraction,
        onValueChange = { dragFraction = it },
        onValueChangeFinished = {
          dragFraction?.let { f -> onSeek((f * prog.durationMs).toLong()) }
          dragFraction = null
        },
        enabled = hasMedia && prog.durationMs > 0L,
        modifier = Modifier.weight(1f),
      )
      Text(
        text = rightLabel,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clip(RoundedCornerShape(4.dp)).handPointer().clickable { showRemaining = !showRemaining }.padding(horizontal = 2.dp),
      )
    }
  } else {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      DesktopSlimSlider(
        value = fraction,
        onValueChange = { dragFraction = it },
        onValueChangeFinished = {
          dragFraction?.let { f -> onSeek((f * prog.durationMs).toLong()) }
          dragFraction = null
        },
        enabled = hasMedia && prog.durationMs > 0L,
        modifier = Modifier.fillMaxWidth(),
      )
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatDuration(displayedPos), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DesktopTooltip("Click to toggle remaining / total") {
          Text(
            text = rightLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clip(RoundedCornerShape(4.dp)).handPointer().clickable { showRemaining = !showRemaining }.padding(horizontal = 2.dp),
          )
        }
      }
    }
  }
}

@Composable
fun DesktopVolumeControl(
  volume: Int,
  muted: Boolean,
  onVolumeChange: (Int) -> Unit,
  onToggleMute: () -> Unit,
  compact: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val icon = when {
    muted || volume == 0 -> Icons.AutoMirrored.Filled.VolumeOff
    volume < 55 -> Icons.AutoMirrored.Filled.VolumeDown
    else -> Icons.AutoMirrored.Filled.VolumeUp
  }
  Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    DesktopTooltip(if (muted) "Unmute (M)" else "Mute (M)") {
      IconButton(onClick = onToggleMute, modifier = Modifier.size(30.dp).handPointer()) {
        Icon(icon, if (muted) "Unmute" else "Mute", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    DesktopSlimSlider(
      value = if (muted) 0f else volume.toFloat(),
      onValueChange = { onVolumeChange(it.roundToInt()) },
      valueRange = 0f..150f,
      modifier = Modifier.weight(1f),
    )
    if (!compact) {
      Text(
        text = if (muted) "Mute" else "$volume%",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.width(36.dp),
        textAlign = TextAlign.End,
      )
    }
  }
}

@Composable
private fun DesktopChaptersBookmarksPanel(
  playback: PlaybackUi,
  selectedTab: Int,
  onSelectTab: (Int) -> Unit,
  onSelectChapter: (Int) -> Unit,
  onJumpBookmark: (com.example.audiotorrent.data.BookmarkEntry) -> Unit,
  onAddBookmarkHere: () -> Unit,
  onDeleteBookmark: (Long) -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val listState = rememberLazyListState()
  Surface(color = MaterialTheme.colorScheme.surface, modifier = modifier) {
    Column(Modifier.fillMaxSize()) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text("Chapters & Bookmarks", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        IconButton(onClick = onClose, modifier = Modifier.size(30.dp).handPointer()) {
          Icon(Icons.Default.Close, "Close panel", Modifier.size(18.dp))
        }
      }
      PrimaryTabRow(selectedTabIndex = selectedTab) {
        Tab(selected = selectedTab == 0, onClick = { onSelectTab(0) }, text = { Text("Chapters (${playback.queue.size})") })
        Tab(selected = selectedTab == 1, onClick = { onSelectTab(1) }, text = { Text("Bookmarks (${playback.bookmarks.size})") })
      }
      if (selectedTab == 1) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("Saved moments", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
          TextButton(onClick = onAddBookmarkHere, modifier = Modifier.handPointer()) { Text("+ Bookmark here") }
        }
      }
      DesktopVerticalScrollContainer(listState = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
          state = listState,
          contentPadding = PaddingValues(10.dp),
          verticalArrangement = Arrangement.spacedBy(5.dp),
          modifier = Modifier.fillMaxSize(),
        ) {
          if (selectedTab == 0) {
            if (playback.queue.isEmpty()) {
              item {
                Text("No chapter queue available.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
              }
            } else {
              itemsIndexed(playback.queue, key = { _, ch -> ch.index }) { idx, ch ->
                val isCurrent = ch.index == playback.fileIndex
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                  border = if (isCurrent) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)) else null,
                  modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).handPointer().clickable { onSelectChapter(idx) },
                ) {
                  Row(Modifier.padding(horizontal = 10.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                      "${idx + 1}.",
                      style = MaterialTheme.typography.labelSmall,
                      color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                      fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                    )
                    Text(
                      ch.displayTitle,
                      style = MaterialTheme.typography.bodySmall,
                      fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                      color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier.weight(1f),
                    )
                    if (isCurrent && playback.isPlaying) {
                      Icon(Icons.Default.GraphicEq, "Playing", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                  }
                }
              }
            }
          } else {
            if (playback.bookmarks.isEmpty()) {
              item {
                Text("No bookmarks saved yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
              }
            } else {
              items(playback.bookmarks, key = { it.id }) { bm ->
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = MaterialTheme.colorScheme.surfaceContainerLow,
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                  modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).handPointer().clickable { onJumpBookmark(bm) },
                ) {
                  Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                      Text(formatDuration(bm.positionMs), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                      Text(bm.note ?: bm.chapterTitle, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { onDeleteBookmark(bm.id) }, modifier = Modifier.size(28.dp).handPointer()) {
                      Icon(Icons.Default.DeleteOutline, "Delete bookmark", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
}

private fun desktopSyncBadgeLabel(state: ReadAlongState): String? {
  if (state.bookId == null) return null
  return when (state.source) {
    TextSyncSource.LRC, TextSyncSource.SRT -> "✓ Transcript synced"
    TextSyncSource.EPUB_PACED -> "~ Estimated pace"
    TextSyncSource.WHISPER_SCRIPT -> {
      val cov = state.syncCoverage
      when {
        cov != null && cov.trackTimedRatio >= 0.99f -> "✓ Script ready"
        cov != null && cov.aheadSyncedMs >= 60_000L -> "Script · +${cov.aheadSyncedMs / 60_000}m"
        cov != null && cov.aheadSyncedMs > 0L -> "Script · +${cov.aheadSyncedMs / 1000}s"
        cov?.isSyncingNow == true || state.preparingAhead || state.transcribingFullTrack -> "Writing script…"
        cov != null && cov.trackDurationMs > 0L && cov.trackTimedRatio > 0f -> "Script · ${(cov.trackTimedRatio * 100).toInt()}%"
        cov != null && cov.matchedSentences > 0 -> "Script · ${cov.matchedSentences} lines"
        else -> "Audio script"
      }
    }
    else -> {
      val cov = state.syncCoverage
      if (cov != null) {
        when {
          cov.trackTimedRatio >= 0.99f -> "✓ Track synced"
          cov.aheadSyncedMs >= 60_000L -> "Synced +${cov.aheadSyncedMs / 60_000}m ahead"
          cov.aheadSyncedMs > 0L -> "Synced +${cov.aheadSyncedMs / 1000}s ahead"
          cov.isSyncingNow || state.preparingAhead -> "Syncing…"
          cov.trackDurationMs > 0L && cov.trackTimedRatio > 0f -> "${(cov.trackTimedRatio * 100).toInt()}% synced"
          cov.matchedSentences > 0 -> "${cov.matchedSentences} lines synced"
          else -> "Ready to sync"
        }
      } else "Ready to sync"
    }
  }
}

@Composable
private fun DesktopFindBookTextDialog(
  initialTitle: String,
  initialAuthor: String,
  readAlong: ReadAlongState,
  onSearch: (String, String, TextProvider) -> Unit,
  onDownloadEdition: (BookEdition) -> Unit,
  onImportLocal: () -> Unit,
  onGenerateScript: () -> Unit,
  onOpenAccess: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  var searchTitle by remember(initialTitle) { mutableStateOf(initialTitle) }
  var searchAuthor by remember(initialAuthor) { mutableStateOf(initialAuthor) }
  var selectedProvider by remember { mutableStateOf(TextProvider.ALL) }
  val listState = rememberLazyListState()

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Find book text") },
    text = {
      Column(Modifier.widthIn(min = 560.dp, max = 680.dp).heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(
            value = searchTitle,
            onValueChange = { searchTitle = it },
            label = { Text("Title") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch(searchTitle, searchAuthor, selectedProvider) }),
            modifier = Modifier.weight(1f).trackDesktopTextInputFocus(),
          )
          OutlinedTextField(
            value = searchAuthor,
            onValueChange = { searchAuthor = it },
            label = { Text("Author (optional)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch(searchTitle, searchAuthor, selectedProvider) }),
            modifier = Modifier.weight(0.75f).trackDesktopTextInputFocus(),
          )
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          TextProvider.entries.forEach { p ->
            FilterChip(
              selected = selectedProvider == p,
              onClick = {
                selectedProvider = p
                if (searchTitle.isNotBlank()) onSearch(searchTitle, searchAuthor, p)
              },
              label = { Text(p.label) },
            )
          }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
          Button(
            onClick = { onSearch(searchTitle, searchAuthor, selectedProvider) },
            enabled = !readAlong.searching && searchTitle.isNotBlank(),
            modifier = Modifier.handPointer(),
          ) {
            Text(if (readAlong.searching) "Searching…" else "Search")
          }
          OutlinedButton(onClick = onImportLocal, modifier = Modifier.handPointer()) { Text("Import local file") }
          val accessUrl = readAlong.accessUrl
          if (readAlong.accessPrompts.isNotEmpty()) {
            readAlong.accessPrompts.forEachIndexed { idx, prompt ->
              if (readAlong.editions.isEmpty() && idx == 0) {
                FilledTonalButton(onClick = { onOpenAccess(prompt.url) }) { Text("Open ${prompt.provider.label}") }
              } else {
                OutlinedButton(onClick = { onOpenAccess(prompt.url) }) { Text("Open ${prompt.provider.label}") }
              }
            }
          } else if (!accessUrl.isNullOrBlank()) {
            OutlinedButton(onClick = { onOpenAccess(accessUrl) }) { Text("Open site access") }
          }
        }
        if (readAlong.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        readAlong.lookupMessage?.let {
          Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (readAlong.editions.isEmpty() || readAlong.accessUrl != null) {
          TextButton(onClick = onGenerateScript) { Text("No ebook found? Generate script from audio") }
        }
        DesktopVerticalScrollContainer(listState = listState, modifier = Modifier.weight(1f, fill = false).fillMaxWidth()) {
          LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(readAlong.editions, key = { "${it.provider.name}:${it.catalogKey}:${it.url}" }) { ed ->
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).handPointer().clickable(enabled = !readAlong.searching) { onDownloadEdition(ed) },
              ) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                  DesktopAsyncImage(
                    source = ed.coverUrl,
                    contentDescription = ed.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(44.dp, 64.dp).clip(RoundedCornerShape(6.dp)),
                    placeholder = {
                      Box(Modifier.size(44.dp, 64.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                      }
                    },
                  )
                  Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(ed.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val meta = buildList {
                      add(ed.provider.label)
                      if (ed.author.isNotBlank()) add(ed.author)
                      if (ed.language.isNotBlank()) add(ed.language)
                      if (ed.format.isNotBlank()) add(ed.format.uppercase())
                      ed.sizeBytes?.takeIf { it > 0L }?.let { add(formatBytes(it)) }
                    }.joinToString(" · ")
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                  }
                  Text("Attach", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
              }
            }
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
  )
}

@Composable
private fun DesktopBookNavigationDialog(
  state: ReadAlongState,
  repository: DesktopReadAlongRepository,
  onJumpToSentence: (Long) -> Unit,
  onJumpToHit: (ReaderSearchHit) -> Unit,
  onDismiss: () -> Unit,
) {
  var tab by remember { mutableIntStateOf(0) }
  var query by remember { mutableStateOf("") }
  val hits = remember(query, state.lines) { repository.searchInBook(query) }
  val sections = remember(state.lines, state.isScriptSource) {
    if (state.isScriptSource) TranscriptAssembler.buildTimeSections(state.lines) else emptyList()
  }
  val listState = rememberLazyListState()

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (state.isScriptSource) "Script navigation" else "Book navigation") },
    text = {
      Column(Modifier.widthIn(min = 500.dp, max = 620.dp).heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PrimaryTabRow(selectedTabIndex = tab) {
          Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(if (state.isScriptSource) "Sections (${sections.size})" else "Chapters (${state.chapters.size})") })
          Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Find text") })
        }
        if (tab == 0) {
          DesktopVerticalScrollContainer(listState = listState, modifier = Modifier.weight(1f, fill = false).fillMaxWidth()) {
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
              if (state.isScriptSource) {
                if (sections.isEmpty()) {
                  item { Text("Script sections appear as audio is transcribed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else {
                  items(sections, key = { it.index }) { section ->
                    OutlinedCard(onClick = { onJumpToSentence(section.firstSentenceId) }, modifier = Modifier.fillMaxWidth().handPointer()) {
                      Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                          Text(section.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                          Text("${section.wordCount} words", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (section.previewText.isNotBlank()) {
                          Text(section.previewText, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                      }
                    }
                  }
                }
              } else {
                items(state.chapters, key = { it.index }) { ch ->
                  OutlinedCard(
                    onClick = { repository.firstSentenceIdForChapter(ch.index)?.let(onJumpToSentence) },
                    modifier = Modifier.fillMaxWidth().handPointer(),
                  ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                      Text(ch.title.ifBlank { "Chapter ${ch.index}" }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                      Text("${ch.wordCount} words", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                  }
                }
              }
            }
          }
        } else {
          OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search phrases or names") },
            singleLine = true,
            trailingIcon = {
              if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear") }
            },
            modifier = Modifier.fillMaxWidth().trackDesktopTextInputFocus(),
          )
          when {
            query.trim().length < 2 -> Text("Type at least 2 characters to search the loaded book.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            hits.isEmpty() -> Text("No matching passages found.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
              DesktopVerticalScrollContainer(listState = listState, modifier = Modifier.weight(1f, fill = false).fillMaxWidth()) {
                LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  items(hits, key = { it.sentenceId }) { hit ->
                    OutlinedCard(onClick = { onJumpToHit(hit) }, modifier = Modifier.fillMaxWidth().handPointer()) {
                      Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                          Text(hit.chapterTitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                          if (hit.isTimed) {
                            Text("▶ ${formatDuration(hit.startTimeMs)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                          }
                        }
                        Text(hit.text, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                      }
                    }
                  }
                }
              }
            }
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
  )
}

@Composable
private fun DesktopReaderAppearanceDialog(
  appearance: ThemeAppearance,
  systemDark: Boolean,
  fontFamily: ReaderFontFamily,
  lineSpacing: ReaderLineSpacing,
  textSize: Int,
  columnWidth: ReaderColumnWidth,
  onModeChange: (ThemeMode) -> Unit,
  onSelectLightTheme: (ReaderThemePreset) -> Unit,
  onSelectDarkTheme: (ReaderThemePreset) -> Unit,
  onAccentChange: (ThemeAccent) -> Unit,
  onOledChange: (Boolean) -> Unit,
  onContrastChange: (TextContrast) -> Unit,
  onResetCustomizations: () -> Unit,
  onFontChange: (ReaderFontFamily) -> Unit,
  onSpacingChange: (ReaderLineSpacing) -> Unit,
  onSizeChange: (Int) -> Unit,
  onColumnWidthChange: (ReaderColumnWidth) -> Unit,
  onDismiss: () -> Unit,
) {
  val activePreset = appearance.resolvePreset(systemDark)
  val previewPalette = buildReaderPalette(activePreset, appearance.accent, appearance.oledPureBlack, appearance.textContrast)
  val previewFont = DesktopTypographyTokens.readerFontFamily(fontFamily)

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Reading appearance") },
    text = {
      Column(
        modifier = Modifier.widthIn(min = 480.dp, max = 560.dp).heightIn(max = 540.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Surface(
          color = previewPalette.background,
          shape = RoundedCornerShape(12.dp),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              "The pages rustled gently in the quiet room.",
              color = previewPalette.bodyText,
              fontSize = textSize.coerceAtMost(20).sp,
              lineHeight = (textSize.coerceAtMost(20) + lineSpacing.extraSp).sp,
              fontFamily = previewFont,
            )
            Box(Modifier.background(previewPalette.activeHighlightFill, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) {
              Text(
                "This active sentence stands out cleanly as narration follows along.",
                color = previewPalette.activeText,
                fontSize = textSize.coerceAtMost(20).sp,
                lineHeight = (textSize.coerceAtMost(20) + lineSpacing.extraSp).sp,
                fontFamily = previewFont,
              )
            }
          }
        }

        ThemeCustomizationSection(
          appearance = appearance,
          onModeChange = onModeChange,
          onSelectLightTheme = onSelectLightTheme,
          onSelectDarkTheme = onSelectDarkTheme,
          onAccentChange = onAccentChange,
          onOledChange = onOledChange,
          onContrastChange = onContrastChange,
          onResetCustomizations = onResetCustomizations,
          compactPresets = true,
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Text size · $textSize sp", style = MaterialTheme.typography.labelLarge)
        DesktopSlimSlider(value = textSize.toFloat(), onValueChange = { onSizeChange(it.roundToInt()) }, valueRange = 14f..26f, steps = 5, modifier = Modifier.fillMaxWidth())

        Text("Font style", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          ReaderFontFamily.entries.forEach { family ->
            FilterChip(selected = fontFamily == family, onClick = { onFontChange(family) }, label = { Text(family.label) })
          }
        }

        Text("Line spacing", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          ReaderLineSpacing.entries.forEach { spacing ->
            FilterChip(selected = lineSpacing == spacing, onClick = { onSpacingChange(spacing) }, label = { Text(spacing.label) })
          }
        }

        Text("Reading column width", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          ReaderColumnWidth.entries.forEach { width ->
            FilterChip(selected = columnWidth == width, onClick = { onColumnWidthChange(width) }, label = { Text(width.label) })
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesktopSyncCoverageDialog(
  state: ReadAlongState,
  syncMode: SyncMode,
  modelTier: SpeechModelTier,
  activeModelTag: String,
  onSelectMode: (SyncMode) -> Unit,
  onSelectModelTier: (SpeechModelTier) -> Unit,
  onToggleFullTrack: (Boolean) -> Unit,
  onRetryCurrent: () -> Unit,
  onOpenCorrectSync: () -> Unit,
  onExportTxt: () -> Unit,
  onClearScript: () -> Unit,
  onDismiss: () -> Unit,
) {
  val cov = state.syncCoverage
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (state.isScriptSource) "Generated script details" else "Synchronization details") },
    text = {
      Column(
        modifier = Modifier.widthIn(min = 480.dp, max = 560.dp).heightIn(max = 540.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (state.isScriptSource) {
          Text(
            "Generated locally from English speech using bundled Whisper. Proper nouns may vary slightly.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        if (cov != null) {
          val aheadText = when {
            cov.aheadSyncedMs >= 60_000L -> "${cov.aheadSyncedMs / 60_000}m ${(cov.aheadSyncedMs % 60_000) / 1000}s ahead of playhead"
            cov.aheadSyncedMs > 0L -> "${cov.aheadSyncedMs / 1000}s ahead of playhead"
            else -> if (state.isScriptSource) "Waiting to transcribe around playhead" else "Waiting to sync around playhead"
          }
          Text(aheadText, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
          cov.syncSpeedRatio?.let { ratio ->
            val syncLabel = String.format(Locale.US, "%.1f×", ratio)
            val playLabel = String.format(Locale.US, "%.1f×", cov.playbackSpeed)
            Text(
              "Sync speed: $syncLabel real-time (playback $playLabel)",
              style = MaterialTheme.typography.bodySmall,
              color = if (ratio >= cov.playbackSpeed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
          }
          Text(
            if (state.isScriptSource) "Track transcribed: ${(cov.trackTimedRatio * 100).toInt()}% (${cov.syncedWindowsMs.size} cached spans)"
            else "Current track synced: ${(cov.trackTimedRatio * 100).toInt()}% (${cov.syncedWindowsMs.size} cached spans)",
            style = MaterialTheme.typography.bodySmall,
          )
          Text(
            if (state.isScriptSource) "Sentences generated: ${cov.matchedSentences}"
            else "Book sentences timed: ${cov.matchedSentences} / ${cov.totalBookSentences}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          cov.syncPausedReason?.let {
            Text("Status: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          if (cov.trackDurationMs > 0L) {
            val barBg = MaterialTheme.colorScheme.surfaceVariant
            val barFg = MaterialTheme.colorScheme.primary
            Canvas(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp))) {
              drawRect(barBg, size = size)
              val dur = cov.trackDurationMs.toFloat()
              cov.syncedWindowsMs.forEach { range ->
                val x = (range.first / dur).coerceIn(0f, 1f) * size.width
                val w = ((range.last - range.first) / dur).coerceIn(0f, 1f) * size.width
                drawRect(barFg, topLeft = Offset(x, 0f), size = Size(w.coerceAtLeast(2f), size.height))
              }
            }
          }
        }

        if (state.isScriptSource) {
          HorizontalDivider()
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
              Text("Transcribe entire track", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
              Text("Runs across the entire track even while paused or on Cover.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = state.transcribingFullTrack || syncMode == SyncMode.FULL_TRACK, onCheckedChange = onToggleFullTrack)
          }
        }

        if (state.source == TextSyncSource.NARRATION || state.isScriptSource) {
          HorizontalDivider()
          Text("Whisper Speech Model (All 3 Pre-Bundled)", style = MaterialTheme.typography.labelLarge)
          Text("Active engine: $activeModelTag", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          SpeechModelTier.entries.forEach { tier ->
            val selected = modelTier == tier
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
              border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
              modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).handPointer().clickable { onSelectModelTier(tier) },
            ) {
              Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = selected, onClick = { onSelectModelTier(tier) })
                Column(Modifier.weight(1f)) {
                  Text("${tier.label} (${tier.modelTag})", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                  Text(tier.summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
              }
            }
          }
          HorizontalDivider()
          Text("Background sync horizon", style = MaterialTheme.typography.labelLarge)
          SyncMode.entries.forEach { mode ->
            Row(
              modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).handPointer().clickable { onSelectMode(mode) }.padding(vertical = 3.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              RadioButton(selected = syncMode == mode, onClick = { onSelectMode(mode) })
              Column(Modifier.weight(1f)) {
                Text(mode.label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                Text(mode.summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          }
          HorizontalDivider()
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = onRetryCurrent) { Text(if (state.isScriptSource) "Re-transcribe passage" else "Re-sync passage") }
            OutlinedButton(onClick = onOpenCorrectSync) { Text("Correct sync") }
            if (state.isScriptSource && state.lines.any { it.text.isNotBlank() }) {
              OutlinedButton(onClick = onExportTxt) { Text("Export .txt") }
            }
            if (state.isScriptSource) {
              TextButton(onClick = onClearScript) { Text("Clear script", color = MaterialTheme.colorScheme.error) }
            }
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
  )
}
