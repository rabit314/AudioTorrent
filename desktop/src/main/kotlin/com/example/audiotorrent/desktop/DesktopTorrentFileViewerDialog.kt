package com.example.audiotorrent.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.TorrentFileKind
import com.example.audiotorrent.data.isEbookArchivePreviewFile
import com.example.audiotorrent.data.isMonospaceTextFile
import com.example.audiotorrent.data.lyrics.BookImport
import com.example.audiotorrent.data.lyrics.EpubBook
import com.example.audiotorrent.ui.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO

/**
 * Thread-safe PDF page renderer powered by bundled Apache PDFBox.
 * Supports scanned maps, companion booklets, and standard PDF documents cleanly inside Desktop.
 */
internal class DesktopPdfSession(file: File) : AutoCloseable {
  private val lock = Any()
  private val document: PDDocument = PDDocument.load(file)
  private val renderer: PDFRenderer = PDFRenderer(document)
  @Volatile private var closed = false

  val pageCount: Int = document.numberOfPages

  fun renderPage(pageIndex: Int, maxSidePx: Int = 1600): ImageBitmap? = synchronized(lock) {
    if (closed || pageIndex !in 0 until pageCount) return null
    val mediaBox = document.getPage(pageIndex).mediaBox
    val maxPt = maxOf(mediaBox?.width ?: 612f, mediaBox?.height ?: 792f).coerceAtLeast(72f)
    val dpi = ((maxSidePx.toFloat() / maxPt) * 72f).coerceIn(72f, 220f)
    val buffered = renderer.renderImageWithDPI(pageIndex, dpi, ImageType.RGB)
    buffered.toComposeImageBitmap()
  }

  override fun close() = synchronized(lock) {
    if (!closed) {
      closed = true
      runCatching { document.close() }
    }
  }
}

@Composable
internal fun DesktopTorrentFileViewerDialog(
  fileMeta: AudioFile,
  localFile: File,
  canAttachToReadAlong: Boolean,
  onAttachToReadAlong: () -> Unit,
  onOpenExternal: () -> Unit,
  onRevealInExplorer: () -> Unit,
  onSaveCopy: () -> Unit,
  onDismiss: () -> Unit,
) {
  val blockedExternal = DesktopTorrentFileActions.isBlockedExternalOpen(fileMeta.name)

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = RoundedCornerShape(16.dp),
      color = MaterialTheme.colorScheme.surface,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      modifier = Modifier.fillMaxSize().padding(24.dp),
    ) {
      Column(Modifier.fillMaxSize()) {
        // Header bar
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 12.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            DesktopTorrentFileActions.iconForKind(fileMeta.fileKind),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
          )
          Column(Modifier.weight(1f)) {
            Text(
              text = fileMeta.name,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            val subtitle = buildString {
              append(fileMeta.extension.ifBlank { fileMeta.fileKind.label })
              if (fileMeta.size > 0L) append(" · ${formatBytes(fileMeta.size)}")
            }
            Text(
              text = subtitle,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
            )
          }
          if (canAttachToReadAlong) {
            FilledTonalButton(onClick = onAttachToReadAlong) {
              Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(16.dp))
              Spacer(Modifier.width(6.dp))
              Text("Use for Read-Along")
            }
          }
          if (!blockedExternal) {
            OutlinedButton(onClick = onOpenExternal) {
              Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(16.dp))
              Spacer(Modifier.width(6.dp))
              Text("Open externally")
            }
          }
          IconButton(onClick = onRevealInExplorer) {
            Icon(Icons.Default.FolderOpen, "Reveal in Explorer")
          }
          IconButton(onClick = onSaveCopy) {
            Icon(Icons.Default.Download, "Save copy")
          }
          IconButton(onClick = onDismiss) {
            Icon(Icons.Default.Close, "Close viewer")
          }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Box(Modifier.weight(1f).fillMaxWidth()) {
          when {
            fileMeta.fileKind == TorrentFileKind.IMAGE -> {
              DesktopZoomableImageViewerBody(localFile = localFile, contentDescription = fileMeta.name)
            }
            fileMeta.fileKind == TorrentFileKind.PDF -> {
              DesktopPdfViewerBody(
                localFile = localFile,
                canAttachToReadAlong = canAttachToReadAlong,
                onAttachToReadAlong = onAttachToReadAlong,
                onOpenExternal = onOpenExternal,
                blockedExternal = blockedExternal,
              )
            }
            isEbookArchivePreviewFile(fileMeta.name) -> {
              DesktopEbookPreviewViewerBody(
                localFile = localFile,
                displayName = fileMeta.name,
                canAttachToReadAlong = canAttachToReadAlong,
                onAttachToReadAlong = onAttachToReadAlong,
                onOpenExternal = onOpenExternal,
                blockedExternal = blockedExternal,
              )
            }
            else -> {
              DesktopTextPreviewViewerBody(
                localFile = localFile,
                displayName = fileMeta.name,
                canAttachToReadAlong = canAttachToReadAlong,
                onAttachToReadAlong = onAttachToReadAlong,
                onOpenExternal = onOpenExternal,
                onSaveCopy = onSaveCopy,
                blockedExternal = blockedExternal,
              )
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DesktopZoomableImageViewerBody(
  localFile: File,
  contentDescription: String,
) {
  var scale by remember(localFile.absolutePath) { mutableStateOf(1f) }
  var offset by remember(localFile.absolutePath) { mutableStateOf(Offset.Zero) }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color(0xFF101214))
      .onPointerEvent(PointerEventType.Scroll) { event ->
        val deltaY = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
        val next = (scale * if (deltaY < 0f) 1.18f else 0.85f).coerceIn(1f, 5f)
        scale = next
        if (next <= 1.01f) offset = Offset.Zero
      }
      .pointerInput(localFile.absolutePath) {
        detectDragGestures { change, drag ->
          change.consume()
          if (scale > 1.01f) offset += drag
        }
      }
      .pointerInput(localFile.absolutePath) {
        detectTapGestures(onDoubleTap = {
          if (scale > 1.25f) {
            scale = 1f
            offset = Offset.Zero
          } else {
            scale = 2.4f
          }
        })
      },
    contentAlignment = Alignment.Center,
  ) {
    DesktopAsyncImage(
      source = localFile.absolutePath,
      contentDescription = contentDescription,
      contentScale = ContentScale.Fit,
      modifier = Modifier
        .fillMaxSize()
        .padding(20.dp)
        .graphicsLayer(
          scaleX = scale,
          scaleY = scale,
          translationX = offset.x,
          translationY = offset.y,
        ),
    )

    Row(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .padding(14.dp)
        .clip(RoundedCornerShape(24.dp))
        .background(Color.Black.copy(alpha = 0.65f))
        .padding(horizontal = 10.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      IconButton(onClick = { scale = (scale / 1.25f).coerceAtLeast(1f); if (scale <= 1.01f) offset = Offset.Zero }) {
        Icon(Icons.Default.Remove, "Zoom out", tint = Color.White)
      }
      Text("${(scale * 100).toInt()}%", color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
      IconButton(onClick = { scale = (scale * 1.25f).coerceAtMost(5f) }) {
        Icon(Icons.Default.Add, "Zoom in", tint = Color.White)
      }
      IconButton(onClick = { scale = 1f; offset = Offset.Zero }) {
        Icon(Icons.Default.Refresh, "Reset zoom", tint = Color.White)
      }
    }
  }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DesktopPdfViewerBody(
  localFile: File,
  canAttachToReadAlong: Boolean,
  onAttachToReadAlong: () -> Unit,
  onOpenExternal: () -> Unit,
  blockedExternal: Boolean,
) {
  var session by remember(localFile.absolutePath) { mutableStateOf<DesktopPdfSession?>(null) }
  var openError by remember(localFile.absolutePath) { mutableStateOf<String?>(null) }
  var pageIndex by remember(localFile.absolutePath) { mutableStateOf(0) }
  var pageBitmap by remember(localFile.absolutePath) { mutableStateOf<ImageBitmap?>(null) }
  var rendering by remember(localFile.absolutePath) { mutableStateOf(true) }
  var scale by remember(localFile.absolutePath) { mutableStateOf(1f) }
  var offset by remember(localFile.absolutePath) { mutableStateOf(Offset.Zero) }
  var showJumpDialog by remember { mutableStateOf(false) }

  LaunchedEffect(localFile.absolutePath) {
    rendering = true
    openError = null
    val opened = withContext(Dispatchers.IO) { runCatching { DesktopPdfSession(localFile) } }
    opened.onSuccess { s ->
      if (s.pageCount <= 0) {
        s.close()
        openError = "This PDF has no pages."
      } else {
        session = s
      }
    }.onFailure { err ->
      openError = err.message ?: "Could not open this PDF."
    }
    rendering = false
  }

  DisposableEffect(session) {
    val active = session
    onDispose { active?.close() }
  }

  LaunchedEffect(session, pageIndex) {
    val s = session ?: return@LaunchedEffect
    rendering = true
    scale = 1f
    offset = Offset.Zero
    val bmp = withContext(Dispatchers.IO) { runCatching { s.renderPage(pageIndex) }.getOrNull() }
    pageBitmap = bmp
    rendering = false
  }

  Column(Modifier.fillMaxSize()) {
    if (canAttachToReadAlong) {
      DesktopReadAlongAttachBanner(onAttach = onAttachToReadAlong)
    }
    when {
      openError != null -> {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          DesktopViewerErrorCard(openError!!, blockedExternal, onOpenExternal)
        }
      }
      session == null -> {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator()
            Text("Opening PDF…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
      else -> {
        val totalPages = session!!.pageCount
        Box(
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .onPointerEvent(PointerEventType.Scroll) { event ->
              val deltaY = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
              val next = (scale * if (deltaY < 0f) 1.15f else 0.87f).coerceIn(1f, 4f)
              scale = next
              if (next <= 1.01f) offset = Offset.Zero
            }
            .pointerInput(pageIndex) {
              detectDragGestures { change, drag ->
                change.consume()
                if (scale > 1.01f) offset += drag
              }
            },
          contentAlignment = Alignment.Center,
        ) {
          val bmp = pageBitmap
          if (bmp != null) {
            Image(
              bitmap = bmp,
              contentDescription = "PDF page ${pageIndex + 1} of $totalPages",
              contentScale = ContentScale.Fit,
              filterQuality = FilterQuality.High,
              modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
                .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
            )
          }
          if (rendering) {
            CircularProgressIndicator()
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 14.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconButton(enabled = pageIndex > 0, onClick = { pageIndex = (pageIndex - 1).coerceAtLeast(0) }) {
              Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous page")
            }
            TextButton(onClick = { showJumpDialog = true }) {
              Text("Page ${pageIndex + 1} of $totalPages")
            }
            IconButton(enabled = pageIndex < totalPages - 1, onClick = { pageIndex = (pageIndex + 1).coerceAtMost(totalPages - 1) }) {
              Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next page")
            }
          }
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconButton(onClick = { scale = (scale / 1.25f).coerceAtLeast(1f); if (scale <= 1.01f) offset = Offset.Zero }) {
              Icon(Icons.Default.Remove, "Zoom out")
            }
            Text("${(scale * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
            IconButton(onClick = { scale = (scale * 1.25f).coerceAtMost(4f) }) {
              Icon(Icons.Default.Add, "Zoom in")
            }
            IconButton(onClick = { scale = 1f; offset = Offset.Zero }) {
              Icon(Icons.Default.Refresh, "Reset zoom")
            }
          }
        }

        if (showJumpDialog) {
          var pageInput by remember(pageIndex) { mutableStateOf("${pageIndex + 1}") }
          AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            title = { Text("Go to page") },
            text = {
              OutlinedTextField(
                value = pageInput,
                onValueChange = { pageInput = it.filter(Char::isDigit) },
                label = { Text("Page (1–$totalPages)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.trackDesktopTextInputFocus(),
              )
            },
            confirmButton = {
              Button(onClick = {
                val target = pageInput.toIntOrNull()
                if (target != null && target in 1..totalPages) pageIndex = target - 1
                showJumpDialog = false
              }) { Text("Go") }
            },
            dismissButton = { TextButton(onClick = { showJumpDialog = false }) { Text("Cancel") } },
          )
        }
      }
    }
  }
}

@Composable
private fun DesktopTextPreviewViewerBody(
  localFile: File,
  displayName: String,
  canAttachToReadAlong: Boolean,
  onAttachToReadAlong: () -> Unit,
  onOpenExternal: () -> Unit,
  onSaveCopy: () -> Unit,
  blockedExternal: Boolean,
) {
  var preview by remember(localFile.absolutePath) { mutableStateOf<DesktopTextFilePreview?>(null) }
  var loadError by remember(localFile.absolutePath) { mutableStateOf<String?>(null) }

  LaunchedEffect(localFile.absolutePath) {
    loadError = null
    val res = withContext(Dispatchers.IO) { runCatching { DesktopTorrentFileActions.readTextPreview(localFile) } }
    res.onSuccess { preview = it }.onFailure { loadError = it.message ?: "Could not read text file." }
  }

  val mono = remember(displayName) { isMonospaceTextFile(displayName) }

  Column(Modifier.fillMaxSize()) {
    if (canAttachToReadAlong) {
      DesktopReadAlongAttachBanner(onAttach = onAttachToReadAlong)
    }
    when {
      loadError != null -> {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          DesktopViewerErrorCard(loadError!!, blockedExternal, onOpenExternal)
        }
      }
      preview == null -> {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator()
        }
      }
      else -> {
        val loaded = preview!!
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(horizontal = 14.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "${loaded.encodingLabel} · ${loaded.lines.size} lines · ${formatBytes(loaded.totalBytes)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (loaded.truncated) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Text(
                "Showing first ${formatBytes(loaded.previewBytes.toLong())}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
              )
              TextButton(onClick = onSaveCopy) { Text("Save full copy") }
            }
          }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
          LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
          ) {
            itemsIndexed(loaded.lines, key = { idx, _ -> idx }) { _, line ->
              Text(
                text = line.ifEmpty { " " },
                style = if (mono) {
                  MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, lineHeight = 19.sp)
                } else {
                  MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp)
                },
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun DesktopEbookPreviewViewerBody(
  localFile: File,
  displayName: String,
  canAttachToReadAlong: Boolean,
  onAttachToReadAlong: () -> Unit,
  onOpenExternal: () -> Unit,
  blockedExternal: Boolean,
) {
  var book by remember(localFile.absolutePath) { mutableStateOf<EpubBook?>(null) }
  var loadError by remember(localFile.absolutePath) { mutableStateOf<String?>(null) }
  var chapterIndex by remember(localFile.absolutePath) { mutableStateOf(0) }
  var showChaptersDialog by remember { mutableStateOf(false) }
  val listState = rememberLazyListState()

  LaunchedEffect(localFile.absolutePath) {
    loadError = null
    val res = withContext(Dispatchers.IO) {
      runCatching {
        val bytes = localFile.inputStream().use { BookImport.read(it) }
        val parsed = BookImport.book(bytes, displayName)
        require(parsed.chapters.isNotEmpty()) { "This ebook has no readable chapters." }
        parsed
      }
    }
    res.onSuccess { book = it }.onFailure { loadError = it.message ?: "Could not open ebook preview." }
  }

  LaunchedEffect(chapterIndex) {
    listState.scrollToItem(0)
  }

  Column(Modifier.fillMaxSize()) {
    if (canAttachToReadAlong) {
      DesktopReadAlongAttachBanner(onAttach = onAttachToReadAlong)
    }
    when {
      loadError != null -> {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          DesktopViewerErrorCard(loadError!!, blockedExternal, onOpenExternal)
        }
      }
      book == null -> {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator()
            Text("Preparing ebook preview…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
      else -> {
        val loadedBook = book!!
        val safeIdx = chapterIndex.coerceIn(0, loadedBook.chapters.lastIndex)
        val chapter = loadedBook.chapters[safeIdx]
        val paragraphs = remember(chapter) {
          chapter.text.split(Regex("\\r?\\n\\s*\\r?\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        }
        val chapterImages = remember(chapter, loadedBook) {
          chapter.images.mapNotNull { placement ->
            loadedBook.imageAssets[placement.imageId]?.let { asset ->
              val bmp = runCatching { ImageIO.read(ByteArrayInputStream(asset.bytes))?.toComposeImageBitmap() }.getOrNull()
              bmp?.let { placement to it }
            }
          }
        }

        SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
          LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            item(key = "chapter-header") {
              Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                  text = chapter.title.ifBlank { "Chapter ${safeIdx + 1}" },
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.SemiBold,
                )
                if (loadedBook.author.isNotBlank() && loadedBook.author != "Unknown Author") {
                  Text(
                    text = "${loadedBook.title} · ${loadedBook.author}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                HorizontalDivider(Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
              }
            }
            if (chapterImages.isNotEmpty()) {
              itemsIndexed(chapterImages, key = { idx, pair -> "img_${idx}_${pair.first.imageId}" }) { _, (placement, bmp) ->
                Image(
                  bitmap = bmp,
                  contentDescription = placement.altText.ifBlank { "Illustration" },
                  contentScale = ContentScale.Fit,
                  filterQuality = FilterQuality.High,
                  modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 100.dp, max = 380.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
                )
              }
            }
            itemsIndexed(paragraphs, key = { idx, _ -> "p_$idx" }) { _, paragraph ->
              Text(
                text = paragraph,
                style = MaterialTheme.typography.bodyLarge,
                lineHeight = 25.sp,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }

        if (loadedBook.chapters.size > 1) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .background(MaterialTheme.colorScheme.surfaceContainerLow)
              .padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            IconButton(enabled = safeIdx > 0, onClick = { chapterIndex = (safeIdx - 1).coerceAtLeast(0) }) {
              Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous chapter")
            }
            TextButton(onClick = { showChaptersDialog = true }) {
              Text("Chapter ${safeIdx + 1} of ${loadedBook.chapters.size}")
            }
            IconButton(enabled = safeIdx < loadedBook.chapters.lastIndex, onClick = { chapterIndex = (safeIdx + 1).coerceAtMost(loadedBook.chapters.lastIndex) }) {
              Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next chapter")
            }
          }
        }

        if (showChaptersDialog) {
          AlertDialog(
            onDismissRequest = { showChaptersDialog = false },
            title = { Text("Chapters (${loadedBook.chapters.size})") },
            text = {
              LazyColumn(Modifier.widthIn(min = 360.dp).heightIn(max = 380.dp)) {
                itemsIndexed(loadedBook.chapters, key = { idx, _ -> idx }) { idx, ch ->
                  val selected = idx == safeIdx
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .clip(RoundedCornerShape(8.dp))
                      .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f) else Color.Transparent)
                      .clickable { chapterIndex = idx; showChaptersDialog = false }
                      .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Text(
                      text = "${idx + 1}. ${ch.title.ifBlank { "Chapter ${idx + 1}" }}",
                      style = MaterialTheme.typography.bodyMedium,
                      fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                      color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
              }
            },
            confirmButton = { TextButton(onClick = { showChaptersDialog = false }) { Text("Close") } },
          )
        }
      }
    }
  }
}

@Composable
private fun DesktopReadAlongAttachBanner(onAttach: () -> Unit) {
  Surface(
    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(Icons.AutoMirrored.Filled.MenuBook, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(18.dp))
      Text(
        text = "Attach this file as Read-Along companion text for this audiobook?",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.weight(1f),
      )
      FilledTonalButton(onClick = onAttach) { Text("Use") }
    }
  }
}

@Composable
private fun DesktopViewerErrorCard(
  message: String,
  blockedExternal: Boolean,
  onOpenExternal: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.padding(24.dp).widthIn(max = 460.dp),
  ) {
    Column(
      modifier = Modifier.padding(20.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(message, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
      if (!blockedExternal) {
        OutlinedButton(onClick = onOpenExternal) {
          Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(16.dp))
          Spacer(Modifier.width(8.dp))
          Text("Open with system app")
        }
      }
    }
  }
}

@Composable
internal fun DesktopOtherFileActionsDialog(
  file: AudioFile,
  hasAudioInTorrent: Boolean,
  onViewInApp: () -> Unit,
  onAttachToReadAlong: () -> Unit,
  onOpenExternal: () -> Unit,
  onRevealInExplorer: () -> Unit,
  onSaveCopy: () -> Unit,
  onDeleteLocal: () -> Unit,
  onDismiss: () -> Unit,
) {
  val blockedExternal = DesktopTorrentFileActions.isBlockedExternalOpen(file.name)
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(DesktopTorrentFileActions.iconForKind(file.fileKind), null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
          Text(file.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
          val meta = buildString {
            if (file.directory.isNotBlank()) append("${file.directory} · ")
            if (file.extension.isNotBlank()) append("${file.extension} · ")
            append(formatBytes(file.size))
          }
          Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    },
    text = {
      Column(Modifier.widthIn(min = 380.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (file.canViewInApp) {
          DesktopActionDialogRow(
            icon = Icons.Default.Visibility,
            title = "View in app",
            subtitle = when (file.fileKind) {
              TorrentFileKind.IMAGE -> "Full-screen zoomable image viewer"
              TorrentFileKind.PDF -> "Built-in PDF page viewer"
              TorrentFileKind.EBOOK -> "Read chapters inside AudioTorrent"
              else -> "Scrollable text & metadata viewer"
            },
            onClick = { onDismiss(); onViewInApp() },
          )
        }
        if (file.canAttachToReadAlong && hasAudioInTorrent) {
          DesktopActionDialogRow(
            icon = Icons.AutoMirrored.Filled.MenuBook,
            title = "Use for Read-Along",
            subtitle = "Attach as synchronized companion text for this audiobook",
            onClick = { onDismiss(); onAttachToReadAlong() },
          )
        }
        DesktopActionDialogRow(
          icon = Icons.AutoMirrored.Filled.OpenInNew,
          title = "Open with system app",
          subtitle = if (blockedExternal) "Disabled for executable/installer files — use Save copy or Reveal in Explorer" else "Open in your default Windows application",
          enabled = !blockedExternal,
          onClick = { onDismiss(); onOpenExternal() },
        )
        DesktopActionDialogRow(
          icon = Icons.Default.FolderOpen,
          title = "Reveal in File Explorer",
          subtitle = "Highlight this file inside data\\torrents\\",
          onClick = { onDismiss(); onRevealInExplorer() },
        )
        DesktopActionDialogRow(
          icon = Icons.Default.Download,
          title = "Save copy…",
          subtitle = "Export a copy to another folder",
          onClick = { onDismiss(); onSaveCopy() },
        )
        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
        DesktopActionDialogRow(
          icon = Icons.Default.DeleteOutline,
          title = "Delete local file",
          subtitle = "Free ${formatBytes(file.downloadedBytes)} while keeping this torrent in your library",
          tint = MaterialTheme.colorScheme.error,
          onClick = { onDismiss(); onDeleteLocal() },
        )
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
  )
}

@Composable
private fun DesktopActionDialogRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  enabled: Boolean = true,
  tint: Color = MaterialTheme.colorScheme.onSurface,
  onClick: () -> Unit,
) {
  val effectiveTint = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
  val subColor = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(10.dp))
      .clickable(enabled = enabled, onClick = onClick)
      .padding(horizontal = 8.dp, vertical = 9.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = effectiveTint, modifier = Modifier.size(20.dp))
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = effectiveTint)
      Text(subtitle, style = MaterialTheme.typography.labelSmall, color = subColor)
    }
  }
}
