package com.example.audiotorrent.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.audiotorrent.theme.ReaderPalette
import com.example.audiotorrent.theme.ReaderThemePreset
import com.example.audiotorrent.theme.readerPaletteFor
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import java.io.File
import kotlin.math.roundToInt

internal fun readerLayoutMetricsKey(
  viewportWidth: Int,
  textSize: Int,
  fontScale: Float,
  density: Float,
  fontFamily: FontFamily,
  lineSpacingExtraSp: Int,
): String = "$viewportWidth:$textSize:$fontScale:$density:${fontFamily == FontFamily.Serif}:$lineSpacingExtraSp"

internal fun computeIntraLineFraction(scrollOffsetPx: Float, lineTop: Float, lineBottom: Float): Float {
  val lineHeight = (lineBottom - lineTop).coerceAtLeast(1f)
  return ((scrollOffsetPx - lineTop) / lineHeight).coerceIn(0f, 0.999f)
}

internal fun computeRestoredLineScrollOffset(lineTop: Float, lineBottom: Float, intraLineFraction: Float): Int {
  val lineHeight = (lineBottom - lineTop).coerceAtLeast(1f)
  return (lineTop + intraLineFraction.coerceIn(0f, 0.999f) * lineHeight).roundToInt().coerceAtLeast(0)
}

@Composable
internal fun FlowingReader(
  paragraphs: List<ReaderParagraph>, list: LazyListState, textSize: Int,
  activeId: Long?, selectedId: Long?, following: Boolean, editing: Boolean, visible: Boolean,
  onTap: (Long) -> Boolean, onLongPress: (Long) -> Unit, modifier: Modifier = Modifier,
  palette: ReaderPalette = readerPaletteFor(ReaderThemePreset.SOFT_SAGE, MaterialTheme.colorScheme),
  fontFamily: FontFamily = FontFamily.SansSerif,
  lineSpacingExtraSp: Int = 8,
  scrollTargetSentenceId: Long? = null,
  scrollTargetNonce: Long = 0L,
) {
  val layouts = remember(paragraphs) { mutableStateMapOf<String, TextLayoutResult>() }
  val sentenceToParagraphIndex = remember(paragraphs) {
    buildMap<Long, Int> {
      paragraphs.forEachIndexed { index, block ->
        block.ranges.forEach { range -> put(range.sentenceId, index) }
      }
    }
  }
  var viewportWidth by remember { mutableIntStateOf(0) }
  var anchorKey by rememberSaveable { mutableStateOf<String?>(null) }
  var anchorCharacter by rememberSaveable { mutableIntStateOf(0) }
  var anchorIntraLineFraction by rememberSaveable { mutableFloatStateOf(0f) }
  var anchorIsImage by rememberSaveable { mutableStateOf(false) }
  var anchorImageFraction by rememberSaveable { mutableFloatStateOf(0f) }
  var anchorMetrics by rememberSaveable { mutableStateOf<String?>(null) }
  var restoringAnchor by remember { mutableStateOf(false) }
  var expandedImage by remember { mutableStateOf<ReaderImage?>(null) }
  val fontScale = LocalDensity.current.fontScale
  val density = LocalDensity.current.density
  val currentMetrics = if (viewportWidth > 0) {
    readerLayoutMetricsKey(viewportWidth, textSize, fontScale, density, fontFamily, lineSpacingExtraSp)
  } else null

  fun TextLayoutResult.matchesCurrentMetrics(): Boolean =
    size.width == viewportWidth &&
      layoutInput.style.fontSize == textSize.sp &&
      layoutInput.style.lineHeight == (textSize + lineSpacingExtraSp).sp &&
      layoutInput.style.fontFamily == fontFamily &&
      layoutInput.density.fontScale == fontScale &&
      layoutInput.density.density == density

  fun captureCurrentAnchor(metrics: String) {
    val index = list.firstVisibleItemIndex
    val paragraph = paragraphs.getOrNull(index) ?: return
    val scrollOffset = list.firstVisibleItemScrollOffset
    if (paragraph.isImage) {
      val itemHeight = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size ?: 0
      anchorKey = paragraph.key
      anchorIsImage = true
      anchorCharacter = 0
      anchorIntraLineFraction = 0f
      anchorImageFraction = if (itemHeight > 0) (scrollOffset.toFloat() / itemHeight.toFloat()).coerceIn(0f, 0.999f) else 0f
      anchorMetrics = metrics
    } else {
      val layout = layouts[paragraph.key]?.takeIf { it.matchesCurrentMetrics() } ?: return
      val offsetPx = scrollOffset.toFloat()
      val line = layout.getLineForVerticalPosition(offsetPx)
      anchorKey = paragraph.key
      anchorIsImage = false
      anchorCharacter = layout.getLineStart(line)
      anchorIntraLineFraction = computeIntraLineFraction(offsetPx, layout.getLineTop(line), layout.getLineBottom(line))
      anchorImageFraction = 0f
      anchorMetrics = metrics
    }
  }

  LaunchedEffect(list, paragraphs, following, visible, currentMetrics) {
    if (following) {
      anchorKey = null
      anchorMetrics = null
      return@LaunchedEffect
    }
    val metrics = currentMetrics ?: return@LaunchedEffect
    if (!visible) return@LaunchedEffect
    var wasScrolling = false
    snapshotFlow {
      val index = list.firstVisibleItemIndex
      val offset = list.firstVisibleItemScrollOffset
      val paragraph = paragraphs.getOrNull(index)
      val layoutReady = paragraph != null && (paragraph.isImage || layouts[paragraph.key]?.matchesCurrentMetrics() == true)
      list.isScrollInProgress to Triple(index, offset, layoutReady)
    }.collect { (scrolling, _) ->
      if (restoringAnchor) {
        wasScrolling = false
        return@collect
      }
      // Never overwrite a saved pre-reflow anchor before reflow restoration completes.
      val savedMetrics = anchorMetrics
      if (savedMetrics != null && savedMetrics != metrics) {
        wasScrolling = false
        return@collect
      }
      if (scrolling || wasScrolling || anchorKey == null) {
        captureCurrentAnchor(metrics)
      }
      wasScrolling = scrolling
    }
  }
  LaunchedEffect(paragraphs, currentMetrics, visible, following) {
    val metrics = currentMetrics ?: return@LaunchedEffect
    if (!visible || following) return@LaunchedEffect
    val key = anchorKey ?: return@LaunchedEffect
    val savedMetrics = anchorMetrics ?: return@LaunchedEffect
    // Only restore when layout/typography geometry actually changed (rotation, density, font, spacing).
    if (savedMetrics == metrics) return@LaunchedEffect
    val index = paragraphs.indexOfFirst { it.key == key }
    if (index < 0) {
      anchorMetrics = metrics
      return@LaunchedEffect
    }
    val block = paragraphs[index]
    restoringAnchor = true
    try {
      if (block.isImage || anchorIsImage || block.text.isEmpty()) {
        if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) {
          list.scrollToItem(index)
        }
        val itemHeight = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size ?: 0
        val targetOffset = if (itemHeight > 0) (anchorImageFraction * itemHeight).roundToInt().coerceAtLeast(0) else 0
        list.scrollToItem(index, targetOffset)
      } else {
        val character = anchorCharacter
        val intraFraction = anchorIntraLineFraction
        if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
        val layout = snapshotFlow { layouts[key]?.takeIf { it.matchesCurrentMetrics() } }.filterNotNull().first()
        val line = layout.getLineForOffset(character.coerceIn(0, block.text.lastIndex))
        val targetOffset = computeRestoredLineScrollOffset(
          lineTop = layout.getLineTop(line),
          lineBottom = layout.getLineBottom(line),
          intraLineFraction = intraFraction,
        )
        list.scrollToItem(index, targetOffset)
      }
      anchorMetrics = metrics
    } finally {
      restoringAnchor = false
    }
  }
  LaunchedEffect(paragraphs, activeId, following, editing, visible, textSize, fontScale, density, viewportWidth, fontFamily, lineSpacingExtraSp) {
    if (!visible || !following || editing || activeId == null) return@LaunchedEffect
    val index = sentenceToParagraphIndex[activeId] ?: return@LaunchedEffect
    val block = paragraphs[index]
    if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
    val layout = snapshotFlow { layouts[block.key]?.takeIf { it.matchesCurrentMetrics() } }
      .filterNotNull().first()
    val range = block.ranges.first { it.sentenceId == activeId }
    val sentenceTop = layout.getBoundingBox(range.start).top
    // Follow the sentence inside a long paragraph, with readable context above it.
    val offset = (sentenceTop - list.layoutInfo.viewportSize.height * 0.25f).roundToInt()
    list.animateScrollToItem(index, offset)
  }
  LaunchedEffect(scrollTargetNonce, scrollTargetSentenceId, paragraphs) {
    val targetId = scrollTargetSentenceId ?: return@LaunchedEffect
    if (scrollTargetNonce <= 0L) return@LaunchedEffect
    val index = sentenceToParagraphIndex[targetId] ?: return@LaunchedEffect
    val block = paragraphs[index]
    restoringAnchor = true
    try {
      if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
      val layout = snapshotFlow { layouts[block.key] }.filterNotNull().first()
      val range = block.ranges.firstOrNull { it.sentenceId == targetId }
      val offset = range?.let { (layout.getBoundingBox(it.start).top - 24f).roundToInt().coerceAtLeast(0) } ?: 0
      list.scrollToItem(index, offset)
      currentMetrics?.let { metrics ->
        anchorKey = block.key
        anchorIsImage = false
        val line = layout.getLineForVerticalPosition(offset.toFloat())
        anchorCharacter = layout.getLineStart(line)
        anchorIntraLineFraction = computeIntraLineFraction(offset.toFloat(), layout.getLineTop(line), layout.getLineBottom(line))
        anchorImageFraction = 0f
        anchorMetrics = metrics
      }
    } finally {
      restoringAnchor = false
    }
  }
  LazyColumn(state = list, modifier = modifier.onSizeChanged { viewportWidth = it.width }.testTag("readalong-lines"),
    contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    itemsIndexed(
      items = paragraphs,
      key = { _, it -> it.key },
      contentType = { _, it -> if (it.image != null) "image" else "paragraph" },
    ) { index, paragraph ->
      val inlineImage = paragraph.image
      if (inlineImage != null) {
        ReaderInlineImage(
          image = inlineImage,
          palette = palette,
          onClick = { expandedImage = inlineImage },
        )
      } else {
        val localActiveId = activeId?.takeIf { sentenceToParagraphIndex[it] == index }
        val localSelectedId = selectedId?.takeIf { sentenceToParagraphIndex[it] == index }
        ReaderParagraphText(paragraph, textSize, localActiveId, localSelectedId, editing, palette, fontFamily, lineSpacingExtraSp, onTap, onLongPress,
          onLayout = { layouts[paragraph.key] = it })
        DisposableEffect(paragraph.key) { onDispose { layouts.remove(paragraph.key) } }
      }
    }
  }
  expandedImage?.let { image ->
    ExpandedReaderImageDialog(image = image, onDismiss = { expandedImage = null })
  }
}

@Composable
private fun ReaderInlineImage(
  image: ReaderImage,
  palette: ReaderPalette,
  onClick: () -> Unit,
) {
  val file = remember(image.filePath) { File(image.filePath) }
  val exists = remember(image.filePath) { file.isFile }
  if (!exists) return
  val ratio = remember(image.width, image.height) {
    if (image.width > 0 && image.height > 0) {
      (image.width.toFloat() / image.height.toFloat()).coerceIn(0.6f, 2.8f)
    } else null
  }
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 6.dp)
      .testTag("reader-image-${image.id}"),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    val imageModifier = (
      if (ratio != null) {
        Modifier
          .heightIn(min = 80.dp, max = 360.dp)
          .aspectRatio(ratio, matchHeightConstraintsFirst = false)
      } else {
        Modifier
          .fillMaxWidth()
          .height(220.dp)
      }
      )
      .clip(RoundedCornerShape(12.dp))
      .background(palette.chipContainer.copy(alpha = 0.35f))
      .border(0.75.dp, palette.mutedText.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
      .clickable(onClick = onClick)
    AsyncImage(
      model = file,
      contentDescription = image.altText.ifBlank { "Book illustration" },
      contentScale = ContentScale.Fit,
      modifier = imageModifier,
    )
    if (image.altText.isNotBlank()) {
      Text(
        text = image.altText,
        style = MaterialTheme.typography.labelSmall,
        color = palette.mutedText,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, start = 8.dp, end = 8.dp),
      )
    }
  }
}

@Composable
private fun ExpandedReaderImageDialog(
  image: ReaderImage,
  onDismiss: () -> Unit,
) {
  val file = remember(image.filePath) { File(image.filePath) }
  var scale by remember(image.filePath) { mutableFloatStateOf(1f) }
  var offset by remember(image.filePath) { mutableStateOf(Offset.Zero) }
  val transformState = rememberTransformableState { zoomChange, panChange, _ ->
    val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
    scale = nextScale
    offset = if (nextScale <= 1.01f) Offset.Zero else offset + panChange
  }
  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(Color.Black.copy(alpha = 0.92f))
        .clickable(onClick = onDismiss),
      contentAlignment = Alignment.Center,
    ) {
      AsyncImage(
        model = file,
        contentDescription = image.altText.ifBlank { "Expanded book illustration" },
        contentScale = ContentScale.Fit,
        modifier = Modifier
          .fillMaxSize()
          .padding(16.dp)
          .graphicsLayer(
            scaleX = scale,
            scaleY = scale,
            translationX = offset.x,
            translationY = offset.y,
          )
          .transformable(state = transformState),
      )
      IconButton(
        onClick = onDismiss,
        modifier = Modifier
          .align(Alignment.TopEnd)
          .statusBarsPadding()
          .padding(12.dp)
          .background(Color.Black.copy(alpha = 0.55f), CircleShape),
      ) {
        Icon(Icons.Default.Close, contentDescription = "Close illustration", tint = Color.White)
      }
      if (image.altText.isNotBlank()) {
        Text(
          text = image.altText,
          style = MaterialTheme.typography.bodySmall,
          color = Color.White.copy(alpha = 0.9f),
          textAlign = TextAlign.Center,
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        )
      }
    }
  }
}

@Composable
private fun ReaderParagraphText(
  paragraph: ReaderParagraph, textSize: Int, activeId: Long?, selectedId: Long?, editing: Boolean,
  palette: ReaderPalette, fontFamily: FontFamily, lineSpacingExtraSp: Int,
  onTap: (Long) -> Boolean, onLongPress: (Long) -> Unit, onLayout: (TextLayoutResult) -> Unit,
) {
  var layout by remember(paragraph.text) { mutableStateOf<TextLayoutResult?>(null) }
  val tap by rememberUpdatedState(onTap)
  val longPress by rememberUpdatedState(onLongPress)
  var accessibilityPage by rememberSaveable(paragraph.key) { mutableStateOf<Int?>(null) }
  val preferred = selectedId ?: activeId
  val lastActionPage = (paragraph.ranges.size - 1) / 14
  val actionPage = (accessibilityPage ?: (paragraph.ranges.indexOfFirst { it.sentenceId == preferred }.coerceAtLeast(0) / 14)).coerceIn(0, lastActionPage)
  fun sentenceAt(point: Offset): Long? {
    val result = layout ?: return null
    if (point.y < 0 || point.y >= result.size.height) return null
    // A cue/single-sentence paragraph remains tappable across its row, including short final lines.
    if (paragraph.ranges.size == 1 && point.x >= 0 && point.x < result.size.width) return paragraph.ranges.single().sentenceId
    val line = result.getLineForVerticalPosition(point.y)
    if (point.x < result.getLineLeft(line) || point.x > result.getLineRight(line)) return null
    return paragraph.sentenceAt(result.getOffsetForPosition(point))
  }
  val highlightPaths = remember(layout, activeId, selectedId, paragraph.ranges) {
    val measured = layout ?: return@remember emptyList()
    if (activeId == null && selectedId == null) return@remember emptyList()
    paragraph.ranges.mapNotNull { range ->
      if (range.sentenceId == activeId || range.sentenceId == selectedId) {
        range to measured.getPathForRange(range.start, range.end)
      } else null
    }
  }
  Text(paragraph.text, fontSize = textSize.sp, lineHeight = (textSize + lineSpacingExtraSp).sp,
    fontFamily = fontFamily,
    fontWeight = if (palette.isLight) FontWeight.Normal else FontWeight.Medium,
    color = palette.bodyText, onTextLayout = { layout = it; onLayout(it) },
    modifier = Modifier.fillMaxWidth().testTag("reader-paragraph-${paragraph.key}").drawWithContent {
      val measured = layout
      highlightPaths.forEach { (range, path) ->
        drawPath(path, if (range.sentenceId == selectedId) palette.selectedHighlightFill else palette.activeHighlightFill)
      }
      drawContent()
      if (measured != null) highlightPaths.forEach { (range, path) ->
        clipPath(path) { drawText(measured, color = palette.activeText) }
        if (range.sentenceId == selectedId) drawPath(path, palette.selectedBorder, style = Stroke(1.dp.toPx()))
      }
    }.pointerInput(paragraph) {
      // Tap detectors cancel on parent horizontal/vertical scrolling; swipes never select or seek.
      detectTapGestures(onTap = { point -> sentenceAt(point)?.let { tap(it) } },
        onLongPress = { point -> sentenceAt(point)?.let { longPress(it) } })
    }.semantics {
      // Stay below Compose's 32 reserved IDs, including both page-navigation actions.
      // Every sentence remains reachable without overflowing the platform action budget.
      customActions = paragraph.ranges.drop(actionPage * 14).take(14).flatMapIndexed { index, range ->
        val label = "${actionPage * 14 + index + 1}. ${paragraph.text.substring(range.start, range.end)}"
        listOf(
          CustomAccessibilityAction(if (editing) "Select: $label" else "Seek to: $label") { tap(range.sentenceId) },
          CustomAccessibilityAction("Correct sync: $label") { longPress(range.sentenceId); true },
        )
      } + buildList {
        if (actionPage > 0) add(CustomAccessibilityAction("Previous sentence actions") { accessibilityPage = actionPage - 1; true })
        if (actionPage < lastActionPage) add(CustomAccessibilityAction("More sentence actions") { accessibilityPage = actionPage + 1; true })
      }
      if (paragraph.ranges.size == 1) {
        val id = paragraph.ranges.single().sentenceId
        onClick(if (editing) "Select sentence" else "Seek to sentence") { tap(id) }
        onLongClick("Correct sync") { longPress(id); true }
      }
    })
}
