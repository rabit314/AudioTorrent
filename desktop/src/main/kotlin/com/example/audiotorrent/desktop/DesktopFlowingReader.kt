package com.example.audiotorrent.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.audiotorrent.theme.ReaderPalette
import com.example.audiotorrent.ui.player.ReaderImage
import com.example.audiotorrent.ui.player.ReaderParagraph
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import kotlin.math.roundToInt

/**
 * Desktop Flowing Reader with exact Android `v0.7.3` Follow-Narration accuracy + desktop ergonomics:
 * - Instant jump to off-screen paragraph followed by exact sentence-top centering (`28%` down the
 *   viewport), even inside long multi-sentence paragraphs.
 * - Automatic Follow pause on mouse wheel, scrollbar drag, or touch drag without false pauses
 *   during programmatic follow scrolling.
 * - Crisp single-pass ClearType (`SubpixelAntiAlias`) rendering + high-contrast `palette.activeText`
 *   active-sentence painting (fixing the legacy double-draw blur).
 * - Layout-change anchor preservation (resizing window, switching Split <-> Focus, changing font/width).
 * - Centered readable column width + full-height edge [VerticalScrollbar].
 * - Right-click context menu on every sentence (Seek, Sync here, Bookmark quote, Copy quote).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DesktopFlowingReader(
  paragraphs: List<ReaderParagraph>,
  listState: LazyListState,
  textSizeSp: Int,
  lineSpacingExtraSp: Int,
  fontFamily: FontFamily,
  columnMaxWidth: Dp,
  palette: ReaderPalette,
  activeSentenceId: Long?,
  selectedSentenceId: Long?,
  following: Boolean,
  followTriggerNonce: Long,
  editing: Boolean,
  scrollTargetSentenceId: Long? = null,
  scrollTargetNonce: Long = 0L,
  isSentenceTimed: (Long) -> Boolean = { true },
  onSentenceClick: (Long) -> Unit,
  onSentenceSyncHere: (Long) -> Unit,
  onSentenceBookmarkQuote: (String) -> Unit = {},
  onUserManualScroll: () -> Unit = {},
  onCopiedMessage: (String) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val layouts = remember(paragraphs) { mutableStateMapOf<String, TextLayoutResult>() }
  val sentenceToParagraphIndex = remember(paragraphs) {
    buildMap<Long, Int>(paragraphs.size * 4) {
      paragraphs.forEachIndexed { idx, p ->
        p.ranges.forEach { range -> put(range.sentenceId, idx) }
      }
    }
  }

  var expandedImage by remember { mutableStateOf<ReaderImage?>(null) }
  var viewportWidth by remember { mutableIntStateOf(0) }
  var anchorKey by remember { mutableStateOf<String?>(null) }
  var anchorChar by remember { mutableIntStateOf(0) }
  var anchorIntraLineFraction by remember { mutableFloatStateOf(0f) }
  var anchorMetrics by remember { mutableStateOf<String?>(null) }
  var restoringAnchor by remember { mutableStateOf(false) }
  var programmaticScrolling by remember { mutableStateOf(false) }
  var lastForcedFollowNonce by remember { mutableLongStateOf(followTriggerNonce) }

  val scrollbarInteraction = remember { MutableInteractionSource() }
  val listDragged by listState.interactionSource.collectIsDraggedAsState()
  val scrollbarDragged by scrollbarInteraction.collectIsDraggedAsState()

  val density = LocalDensity.current.density
  val fontScale = LocalDensity.current.fontScale
  val colKey = if (columnMaxWidth == Dp.Unspecified) "full" else columnMaxWidth.value.roundToInt().toString()
  val currentMetrics = if (viewportWidth > 0) {
    "$viewportWidth:$textSizeSp:$fontScale:$density:${fontFamily.hashCode()}:$lineSpacingExtraSp:$colKey"
  } else null

  fun TextLayoutResult.matchesCurrentMetrics(): Boolean =
    layoutInput.style.fontSize == textSizeSp.sp &&
      layoutInput.style.lineHeight == (textSizeSp + lineSpacingExtraSp).sp &&
      layoutInput.style.fontFamily == fontFamily

  fun captureAnchor(metrics: String) {
    val index = listState.firstVisibleItemIndex
    val block = paragraphs.getOrNull(index) ?: return
    val scrollOffset = listState.firstVisibleItemScrollOffset
    if (block.isImage) {
      anchorKey = block.key
      anchorChar = 0
      anchorIntraLineFraction = 0f
      anchorMetrics = metrics
    } else {
      val layout = layouts[block.key]?.takeIf { it.matchesCurrentMetrics() } ?: return
      val offsetPx = scrollOffset.toFloat()
      val line = layout.getLineForVerticalPosition(offsetPx)
      val lineH = (layout.getLineBottom(line) - layout.getLineTop(line)).coerceAtLeast(1f)
      anchorKey = block.key
      anchorChar = layout.getLineStart(line)
      anchorIntraLineFraction = ((offsetPx - layout.getLineTop(line)) / lineH).coerceIn(0f, 0.999f)
      anchorMetrics = metrics
    }
  }

  // Pause follow automatically if the user drags the list or scrollbar thumb.
  LaunchedEffect(listDragged, scrollbarDragged, following) {
    if (following && !programmaticScrolling && (listDragged || scrollbarDragged)) {
      onUserManualScroll()
    }
  }

  // Capture reading position anchor when not following so window/typography reflow keeps the user's spot.
  LaunchedEffect(listState, paragraphs, following, currentMetrics) {
    if (following) {
      anchorKey = null
      anchorMetrics = null
      return@LaunchedEffect
    }
    val metrics = currentMetrics ?: return@LaunchedEffect
    snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
      .collect {
        if (restoringAnchor || programmaticScrolling) return@collect
        val saved = anchorMetrics
        if (saved != null && saved != metrics) return@collect
        captureAnchor(metrics)
      }
  }

  // Restore reading position anchor strictly on geometry/typography reflows.
  LaunchedEffect(paragraphs, currentMetrics, following) {
    val metrics = currentMetrics ?: return@LaunchedEffect
    if (following) return@LaunchedEffect
    val key = anchorKey ?: return@LaunchedEffect
    val saved = anchorMetrics ?: return@LaunchedEffect
    if (saved == metrics) return@LaunchedEffect
    val index = paragraphs.indexOfFirst { it.key == key }
    if (index < 0) {
      anchorMetrics = metrics
      return@LaunchedEffect
    }
    val block = paragraphs[index]
    restoringAnchor = true
    try {
      if (block.isImage || block.text.isEmpty()) {
        listState.scrollToItem(index)
      } else {
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
          listState.scrollToItem(index)
        }
        val layout = snapshotFlow { layouts[key]?.takeIf { it.matchesCurrentMetrics() } }.filterNotNull().first()
        val line = layout.getLineForOffset(anchorChar.coerceIn(0, block.text.lastIndex))
        val lineH = (layout.getLineBottom(line) - layout.getLineTop(line)).coerceAtLeast(1f)
        val targetOffset = (layout.getLineTop(line) + anchorIntraLineFraction * lineH).roundToInt().coerceAtLeast(0)
        listState.scrollToItem(index, targetOffset)
      }
      anchorMetrics = metrics
    } finally {
      restoringAnchor = false
    }
  }

  // Core Follow-Narration engine: jumps off-screen paragraphs immediately, then smoothly centers
  // the exact active sentence ~28% down the reading viewport (even inside long paragraphs).
  LaunchedEffect(
    sentenceToParagraphIndex,
    activeSentenceId,
    following,
    followTriggerNonce,
    editing,
    currentMetrics,
  ) {
    if (!following || editing || activeSentenceId == null) return@LaunchedEffect
    val index = sentenceToParagraphIndex[activeSentenceId] ?: return@LaunchedEffect
    val block = paragraphs.getOrNull(index) ?: return@LaunchedEffect
    val range = block.ranges.firstOrNull { it.sentenceId == activeSentenceId } ?: return@LaunchedEffect
    programmaticScrolling = true
    try {
      val itemVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == index }
      if (!itemVisible) {
        listState.scrollToItem(index)
      }
      val layout = snapshotFlow { layouts[block.key]?.takeIf { it.matchesCurrentMetrics() } }
        .filterNotNull()
        .first()
      val sentenceTop = layout.getBoundingBox(range.start.coerceIn(0, (block.text.length - 1).coerceAtLeast(0))).top
      val viewportH = listState.layoutInfo.viewportSize.height.coerceAtLeast(240)
      val desiredOffset = (sentenceTop - viewportH * 0.28f).roundToInt()

      val forced = followTriggerNonce != lastForcedFollowNonce
      lastForcedFollowNonce = followTriggerNonce
      val visibleItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
      val sentenceScreenY = if (visibleItem != null) visibleItem.offset + sentenceTop else Float.NaN
      val needsScroll = forced ||
        !itemVisible ||
        sentenceScreenY.isNaN() ||
        sentenceScreenY < viewportH * 0.12f ||
        sentenceScreenY > viewportH * 0.58f
      if (needsScroll) {
        listState.animateScrollToItem(index, desiredOffset)
      }
    } finally {
      programmaticScrolling = false
    }
  }

  // Explicit jump-to-sentence (from Book Navigation chapters / script sections / search hits).
  LaunchedEffect(scrollTargetNonce, scrollTargetSentenceId, sentenceToParagraphIndex) {
    val targetId = scrollTargetSentenceId ?: return@LaunchedEffect
    if (scrollTargetNonce <= 0L) return@LaunchedEffect
    val index = sentenceToParagraphIndex[targetId] ?: return@LaunchedEffect
    val block = paragraphs.getOrNull(index) ?: return@LaunchedEffect
    programmaticScrolling = true
    restoringAnchor = true
    try {
      if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
        listState.scrollToItem(index)
      }
      val layout = snapshotFlow { layouts[block.key] }.filterNotNull().first()
      val range = block.ranges.firstOrNull { it.sentenceId == targetId }
      val offset = range?.let { (layout.getBoundingBox(it.start).top - 32f).roundToInt().coerceAtLeast(0) } ?: 0
      listState.scrollToItem(index, offset)
      currentMetrics?.let(::captureAnchor)
    } finally {
      restoringAnchor = false
      programmaticScrolling = false
    }
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .onSizeChanged { viewportWidth = it.width }
      .onPointerEvent(PointerEventType.Scroll) {
        // Mouse wheel scroll immediately yields Follow to the reader.
        if (following && !programmaticScrolling) {
          onUserManualScroll()
        }
      },
  ) {
    LazyColumn(
      state = listState,
      modifier = Modifier.fillMaxSize(),
      horizontalAlignment = Alignment.CenterHorizontally,
      contentPadding = PaddingValues(start = 28.dp, end = 34.dp, top = 22.dp, bottom = 76.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      itemsIndexed(
        items = paragraphs,
        key = { _, it -> it.key },
        contentType = { _, it -> if (it.image != null) "image" else "paragraph" },
      ) { index, block ->
        val widthModifier = if (columnMaxWidth == Dp.Unspecified) {
          Modifier.fillMaxWidth()
        } else {
          Modifier.widthIn(max = columnMaxWidth).fillMaxWidth()
        }
        val img = block.image
        if (img != null) {
          Box(widthModifier) {
            InlineBookImageCard(
              image = img,
              palette = palette,
              onClick = { expandedImage = img },
            )
          }
        } else {
          val localActiveId = activeSentenceId?.takeIf { sentenceToParagraphIndex[it] == index }
          val localSelectedId = selectedSentenceId?.takeIf { sentenceToParagraphIndex[it] == index }
          Box(widthModifier) {
            DesktopReaderParagraphBlock(
              block = block,
              textSizeSp = textSizeSp,
              lineSpacingExtraSp = lineSpacingExtraSp,
              fontFamily = fontFamily,
              palette = palette,
              activeId = localActiveId,
              selectedId = localSelectedId,
              isSentenceTimed = isSentenceTimed,
              onLayout = { layouts[block.key] = it },
              onTapSentence = onSentenceClick,
              onSyncHere = onSentenceSyncHere,
              onBookmarkQuote = onSentenceBookmarkQuote,
              onCopiedMessage = onCopiedMessage,
            )
          }
          DisposableEffect(block.key) {
            onDispose { layouts.remove(block.key) }
          }
        }
      }
    }

    VerticalScrollbar(
      adapter = rememberScrollbarAdapter(listState),
      interactionSource = scrollbarInteraction,
      modifier = Modifier
        .align(Alignment.CenterEnd)
        .fillMaxHeight()
        .padding(end = 4.dp, top = 8.dp, bottom = 8.dp),
    )
  }

  expandedImage?.let { img ->
    DesktopImageLightbox(image = img, onDismiss = { expandedImage = null })
  }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DesktopReaderParagraphBlock(
  block: ReaderParagraph,
  textSizeSp: Int,
  lineSpacingExtraSp: Int,
  fontFamily: FontFamily,
  palette: ReaderPalette,
  activeId: Long?,
  selectedId: Long?,
  isSentenceTimed: (Long) -> Boolean,
  onLayout: (TextLayoutResult) -> Unit,
  onTapSentence: (Long) -> Unit,
  onSyncHere: (Long) -> Unit,
  onBookmarkQuote: (String) -> Unit,
  onCopiedMessage: (String) -> Unit,
) {
  var layoutResult by remember(block.key, textSizeSp, fontFamily, lineSpacingExtraSp) {
    mutableStateOf<TextLayoutResult?>(null)
  }
  var contextSentence by remember(block.key) { mutableStateOf<Pair<Long, String>?>(null) }

  fun sentenceAtPoint(pos: Offset): Long? {
    val layout = layoutResult ?: return null
    if (pos.y < 0f || pos.y >= layout.size.height) return null
    if (block.ranges.size == 1 && pos.x >= 0f && pos.x < layout.size.width) {
      return block.ranges.single().sentenceId
    }
    val line = layout.getLineForVerticalPosition(pos.y)
    if (pos.x < layout.getLineLeft(line) || pos.x > layout.getLineRight(line)) return null
    return block.sentenceAt(layout.getOffsetForPosition(pos))
  }

  val highlightPaths = remember(layoutResult, activeId, selectedId, block.ranges) {
    val measured = layoutResult ?: return@remember emptyList()
    if (activeId == null && selectedId == null) return@remember emptyList()
    block.ranges.mapNotNull { range ->
      if ((range.sentenceId == activeId || range.sentenceId == selectedId) &&
        range.start < range.end && range.end <= block.text.length
      ) {
        runCatching { range to measured.getPathForRange(range.start, range.end) }.getOrNull()
      } else null
    }
  }

  val textStyle = remember(fontFamily, textSizeSp, lineSpacingExtraSp, palette.bodyText, palette.isLight) {
    TextStyle(
      fontFamily = fontFamily,
      fontSize = textSizeSp.sp,
      lineHeight = (textSizeSp + lineSpacingExtraSp).sp,
      fontWeight = if (palette.isLight) FontWeight.Normal else FontWeight.Normal,
      color = palette.bodyText,
      platformStyle = DesktopTypographyTokens.crispPlatformStyle,
    )
  }

  Box(Modifier.fillMaxWidth()) {
    Text(
      text = block.text,
      style = textStyle,
      onTextLayout = {
        layoutResult = it
        onLayout(it)
      },
      modifier = Modifier
        .fillMaxWidth()
        .drawWithContent {
          val measured = layoutResult
          highlightPaths.forEach { (range, path) ->
            val fill = if (range.sentenceId == selectedId) palette.selectedHighlightFill else palette.activeHighlightFill
            drawPath(path, color = fill)
          }
          drawContent()
          if (measured != null) {
            highlightPaths.forEach { (range, path) ->
              clipPath(path) {
                drawText(measured, color = palette.activeText)
              }
              if (range.sentenceId == selectedId) {
                drawPath(path, color = palette.selectedBorder, style = Stroke(width = 1.dp.toPx()))
              }
            }
          }
        }
        .onPointerEvent(PointerEventType.Press) { event ->
          if (event.buttons.isSecondaryPressed || event.button == PointerButton.Secondary) {
            val pos = event.changes.firstOrNull()?.position ?: return@onPointerEvent
            val sid = sentenceAtPoint(pos) ?: block.ranges.firstOrNull()?.sentenceId ?: return@onPointerEvent
            val range = block.ranges.firstOrNull { it.sentenceId == sid }
            val sentenceText = range?.let {
              block.text.substring(it.start.coerceAtLeast(0), it.end.coerceAtMost(block.text.length)).trim()
            } ?: block.text.trim()
            contextSentence = sid to sentenceText
          }
        }
        .pointerInput(block, layoutResult) {
          detectTapGestures(
            onTap = { pos -> sentenceAtPoint(pos)?.let(onTapSentence) },
            onLongPress = { pos -> sentenceAtPoint(pos)?.let(onSyncHere) },
          )
        },
    )

    val menuTarget = contextSentence
    DropdownMenu(
      expanded = menuTarget != null,
      onDismissRequest = { contextSentence = null },
    ) {
      if (menuTarget != null) {
        val (sid, sentenceText) = menuTarget
        val timed = isSentenceTimed(sid)
        if (timed) {
          DropdownMenuItem(
            text = { Text("Seek audio here") },
            leadingIcon = { Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp)) },
            onClick = {
              contextSentence = null
              onTapSentence(sid)
            },
          )
        }
        DropdownMenuItem(
          text = { Text("Sync audio to this sentence") },
          leadingIcon = { Icon(Icons.Default.MyLocation, null, Modifier.size(18.dp)) },
          onClick = {
            contextSentence = null
            onSyncHere(sid)
          },
        )
        DropdownMenuItem(
          text = { Text("Bookmark this quote") },
          leadingIcon = { Icon(Icons.Default.BookmarkAdd, null, Modifier.size(18.dp)) },
          onClick = {
            contextSentence = null
            onBookmarkQuote("\"$sentenceText\"")
          },
        )
        DropdownMenuItem(
          text = { Text("Copy sentence") },
          leadingIcon = { Icon(Icons.Default.ContentCopy, null, Modifier.size(18.dp)) },
          onClick = {
            contextSentence = null
            runCatching {
              Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(sentenceText), null)
            }
            onCopiedMessage("Copied sentence to clipboard.")
          },
        )
      }
    }
  }
}

@Composable
private fun InlineBookImageCard(
  image: ReaderImage,
  palette: ReaderPalette,
  onClick: () -> Unit,
) {
  val ratio = remember(image.width, image.height) {
    if (image.width > 0 && image.height > 0) {
      (image.width.toFloat() / image.height.toFloat()).coerceIn(0.6f, 2.8f)
    } else null
  }
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 6.dp)
      .clip(RoundedCornerShape(12.dp))
      .border(1.dp, palette.mutedText.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
      .background(palette.chipContainer.copy(alpha = 0.35f))
      .handPointer()
      .clickable(onClick = onClick)
      .padding(10.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    val imgMod = (
      if (ratio != null) {
        Modifier.heightIn(min = 100.dp, max = 380.dp).aspectRatio(ratio, matchHeightConstraintsFirst = false)
      } else {
        Modifier.fillMaxWidth().height(240.dp)
      }
      ).clip(RoundedCornerShape(8.dp))

    DesktopAsyncImage(
      source = image.filePath,
      contentDescription = image.altText.ifBlank { "Book illustration" },
      contentScale = ContentScale.Fit,
      modifier = imgMod,
      placeholder = {
        Box(
          Modifier.fillMaxWidth().height(120.dp).background(MaterialTheme.colorScheme.surfaceContainerLow),
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Default.Image, contentDescription = null, tint = palette.mutedText)
        }
      },
    )
    if (image.altText.isNotBlank()) {
      Text(
        text = image.altText,
        style = MaterialTheme.typography.labelSmall,
        color = palette.mutedText,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DesktopImageLightbox(
  image: ReaderImage,
  onDismiss: () -> Unit,
) {
  var scale by remember { mutableStateOf(1f) }
  var offset by remember { mutableStateOf(Offset.Zero) }

  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(Color.Black.copy(alpha = 0.92f))
        .onPointerEvent(PointerEventType.Scroll) { event ->
          val deltaY = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
          val next = (scale * if (deltaY < 0f) 1.18f else 0.85f).coerceIn(1f, 5f)
          scale = next
          if (next == 1f) offset = Offset.Zero
        }
        .pointerInput(Unit) {
          detectDragGestures { change, drag ->
            change.consume()
            if (scale > 1f) offset += drag
          }
        }
        .pointerInput(Unit) {
          detectTapGestures(onDoubleTap = {
            if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.2f
          })
        },
    ) {
      DesktopAsyncImage(
        source = image.filePath,
        contentDescription = image.altText,
        contentScale = ContentScale.Fit,
        maxSidePx = 2400,
        modifier = Modifier
          .fillMaxSize()
          .padding(32.dp)
          .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
      )

      Row(
        modifier = Modifier
          .align(Alignment.TopEnd)
          .padding(16.dp)
          .clip(RoundedCornerShape(24.dp))
          .background(Color.Black.copy(alpha = 0.6f))
          .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        IconButton(onClick = { scale = (scale / 1.25f).coerceAtLeast(1f); if (scale == 1f) offset = Offset.Zero }) {
          Icon(Icons.Default.Remove, "Zoom out", tint = Color.White)
        }
        Text("${(scale * 100).toInt()}%", color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        IconButton(onClick = { scale = (scale * 1.25f).coerceAtMost(5f) }) {
          Icon(Icons.Default.Add, "Zoom in", tint = Color.White)
        }
        IconButton(onClick = { scale = 1f; offset = Offset.Zero }) {
          Icon(Icons.Default.Refresh, "Reset zoom", tint = Color.White)
        }
        IconButton(onClick = onDismiss) {
          Icon(Icons.Default.Close, "Close", tint = Color.White)
        }
      }

      if (image.altText.isNotBlank()) {
        Text(
          text = image.altText,
          color = Color.White.copy(alpha = 0.85f),
          style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.align(Alignment.BottomCenter).padding(20.dp),
        )
      }
    }
  }
}
