package com.example.audiotorrent.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.audiotorrent.theme.ReaderPalette
import com.example.audiotorrent.ui.player.ReaderImage
import com.example.audiotorrent.ui.player.ReaderParagraph

/**
 * Desktop Flowing Reader sharing `ReaderParagraph` with Android.
 * Supports sentence-level highlight painting, tap-to-seek, inline book images (EPUB/PDF/FB2),
 * and a mouse-wheel zoom + click-drag pan full-screen image lightbox.
 */
@Composable
fun DesktopFlowingReader(
  paragraphs: List<ReaderParagraph>,
  listState: LazyListState,
  textSizeSp: Int,
  lineSpacingExtraSp: Int,
  fontFamily: FontFamily,
  palette: ReaderPalette,
  activeSentenceId: Long?,
  following: Boolean,
  searchQuery: String,
  onSentenceClick: (Long) -> Unit,
  onSentenceSyncHere: (Long) -> Unit,
  modifier: Modifier = Modifier,
) {
  var expandedImage by remember { mutableStateOf<ReaderImage?>(null) }
  val sentenceToParagraphIndex = remember(paragraphs) {
    buildMap<Long, Int>(paragraphs.size * 4) {
      paragraphs.forEachIndexed { idx, p ->
        p.ranges.forEach { range -> put(range.sentenceId, idx) }
      }
    }
  }

  LaunchedEffect(activeSentenceId, following, sentenceToParagraphIndex) {
    if (!following || activeSentenceId == null) return@LaunchedEffect
    val idx = sentenceToParagraphIndex[activeSentenceId] ?: return@LaunchedEffect
    val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == idx }
    if (!visible) listState.animateScrollToItem((idx - 1).coerceAtLeast(0))
  }

  LazyColumn(
    state = listState,
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 18.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    items(paragraphs, key = { it.key }) { block ->
      val img = block.image
      if (img != null) {
        InlineBookImageCard(
          image = img,
          borderColor = palette.accent.copy(alpha = 0.25f),
          captionColor = palette.mutedText,
          onClick = { expandedImage = img },
        )
      } else {
        var layoutResult by remember(block.key, textSizeSp, fontFamily, lineSpacingExtraSp) {
          mutableStateOf<TextLayoutResult?>(null)
        }
        val activeRange = remember(block, activeSentenceId) {
          if (activeSentenceId == null) null else block.ranges.firstOrNull { it.sentenceId == activeSentenceId }
        }
        val matchHighlightRanges = remember(block.text, searchQuery) {
          val q = searchQuery.trim()
          if (q.length < 2) emptyList() else {
            val hits = ArrayList<IntRange>()
            var from = 0
            while (true) {
              val found = block.text.indexOf(q, from, ignoreCase = true)
              if (found < 0) break
              hits += found until (found + q.length)
              from = found + q.length
            }
            hits
          }
        }
        Text(
          text = block.text,
          style = TextStyle(
            fontFamily = fontFamily,
            fontSize = textSizeSp.sp,
            lineHeight = (textSizeSp + lineSpacingExtraSp).sp,
            color = palette.bodyText,
          ),
          onTextLayout = { layoutResult = it },
          modifier = Modifier
            .fillMaxWidth()
            .drawWithContent {
              val layout = layoutResult
              if (layout != null) {
                matchHighlightRanges.forEach { range ->
                  val path = runCatching { layout.getPathForRange(range.first, range.last + 1) }.getOrNull()
                  if (path != null) {
                    drawPath(path, color = palette.accent.copy(alpha = 0.28f))
                  }
                }
                if (activeRange != null && activeRange.start < activeRange.end && activeRange.end <= block.text.length) {
                  val path = runCatching { layout.getPathForRange(activeRange.start, activeRange.end) }.getOrNull()
                  if (path != null) {
                    drawPath(path, color = palette.activeHighlightFill)
                    clipPath(path) {
                      this@drawWithContent.drawContent()
                    }
                  }
                }
              }
              drawContent()
            }
            .pointerInput(block, layoutResult) {
              detectTapGestures(
                onTap = { pos ->
                  val layout = layoutResult ?: return@detectTapGestures
                  val offset = layout.getOffsetForPosition(pos)
                  block.sentenceAt(offset)?.let(onSentenceClick)
                },
                onLongPress = { pos ->
                  val layout = layoutResult ?: return@detectTapGestures
                  val offset = layout.getOffsetForPosition(pos)
                  block.sentenceAt(offset)?.let(onSentenceSyncHere)
                },
              )
            },
        )
      }
    }
  }

  expandedImage?.let { img ->
    DesktopImageLightbox(image = img, onDismiss = { expandedImage = null })
  }
}

@Composable
private fun InlineBookImageCard(
  image: ReaderImage,
  borderColor: Color,
  captionColor: Color,
  onClick: () -> Unit,
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 4.dp)
      .clip(RoundedCornerShape(12.dp))
      .border(1.dp, borderColor, RoundedCornerShape(12.dp))
      .clickable(onClick = onClick)
      .padding(8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    DesktopAsyncImage(
      source = image.filePath,
      contentDescription = image.altText.ifBlank { "Book illustration" },
      contentScale = ContentScale.Fit,
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 120.dp, max = 380.dp)
        .clip(RoundedCornerShape(8.dp)),
      placeholder = {
        Box(
          Modifier.fillMaxWidth().height(120.dp).background(MaterialTheme.colorScheme.surfaceContainerLow),
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Default.Image, contentDescription = null, tint = captionColor)
        }
      },
    )
    Text(
      text = image.altText.ifBlank { "Click to zoom illustration" },
      style = MaterialTheme.typography.labelSmall,
      color = captionColor,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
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
