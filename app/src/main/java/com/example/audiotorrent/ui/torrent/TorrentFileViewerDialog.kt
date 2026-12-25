package com.example.audiotorrent.ui.torrent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.audiotorrent.data.AudioFile
import com.example.audiotorrent.data.TorrentFileKind
import com.example.audiotorrent.data.isBlockedExternalOpenFile
import com.example.audiotorrent.data.isEbookArchivePreviewFile
import com.example.audiotorrent.data.isMonospaceTextFile
import com.example.audiotorrent.data.lyrics.BookImport
import com.example.audiotorrent.data.lyrics.EpubBook
import com.example.audiotorrent.ui.formatBytes
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TorrentFileViewerDialog(
  fileMeta: AudioFile,
  localFile: File,
  canAttachToReadAlong: Boolean,
  onAttachToReadAlong: () -> Unit,
  onOpenExternal: () -> Unit,
  onSaveCopy: () -> Unit,
  onShare: () -> Unit,
  onDismiss: () -> Unit,
) {
  var menuExpanded by remember { mutableStateOf(false) }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Scaffold(
      modifier = Modifier.fillMaxSize().testTag("torrent-file-viewer-dialog"),
      topBar = {
        TopAppBar(
          title = {
            Column {
              Text(
                text = fileMeta.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              val subtitle = buildString {
                if (fileMeta.extension.isNotBlank()) {
                  append(fileMeta.extension)
                } else {
                  append(fileMeta.fileKind.label)
                }
                if (fileMeta.size > 0L) {
                  append(" · ${formatBytes(fileMeta.size)}")
                }
              }
              Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
              )
            }
          },
          navigationIcon = {
            IconButton(onClick = onDismiss) {
              Icon(Icons.Default.Close, contentDescription = "Close viewer")
            }
          },
          actions = {
            if (!isBlockedExternalOpenFile(fileMeta.name)) {
              IconButton(onClick = onOpenExternal) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open with another app")
              }
            }
            Box {
              IconButton(onClick = { menuExpanded = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = "More file actions")
              }
              DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                if (canAttachToReadAlong) {
                  DropdownMenuItem(
                    text = { Text("Use for Read-Along") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                    onClick = {
                      menuExpanded = false
                      onAttachToReadAlong()
                    },
                  )
                }
                if (!isBlockedExternalOpenFile(fileMeta.name)) {
                  DropdownMenuItem(
                    text = { Text("Open with another app") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
                    onClick = {
                      menuExpanded = false
                      onOpenExternal()
                    },
                  )
                }
                DropdownMenuItem(
                  text = { Text("Save copy to device") },
                  leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                  onClick = {
                    menuExpanded = false
                    onSaveCopy()
                  },
                )
                DropdownMenuItem(
                  text = { Text("Share") },
                  leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                  onClick = {
                    menuExpanded = false
                    onShare()
                  },
                )
              }
            }
          },
          colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
          ),
        )
      },
    ) { padding ->
      Box(
        modifier = Modifier
          .fillMaxSize()
          .padding(padding),
      ) {
        when {
          fileMeta.fileKind == TorrentFileKind.IMAGE -> {
            ZoomableImageViewerBody(
              file = localFile,
              contentDescription = fileMeta.name,
            )
          }
          fileMeta.fileKind == TorrentFileKind.PDF -> {
            PdfPageViewerBody(
              file = localFile,
              canAttachToReadAlong = canAttachToReadAlong,
              onAttachToReadAlong = onAttachToReadAlong,
              onOpenExternal = onOpenExternal,
            )
          }
          isEbookArchivePreviewFile(fileMeta.name) -> {
            EbookPreviewViewerBody(
              file = localFile,
              displayName = fileMeta.name,
              canAttachToReadAlong = canAttachToReadAlong,
              onAttachToReadAlong = onAttachToReadAlong,
              onOpenExternal = onOpenExternal,
            )
          }
          else -> {
            TextPreviewViewerBody(
              file = localFile,
              displayName = fileMeta.name,
              canAttachToReadAlong = canAttachToReadAlong,
              onAttachToReadAlong = onAttachToReadAlong,
              onOpenExternal = onOpenExternal,
              onSaveCopy = onSaveCopy,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ZoomableImageViewerBody(
  file: File,
  contentDescription: String,
) {
  var scale by remember(file.absolutePath) { mutableFloatStateOf(1f) }
  var offset by remember(file.absolutePath) { mutableStateOf(Offset.Zero) }
  val transformState = rememberTransformableState { zoomChange, panChange, _ ->
    val nextScale = (scale * zoomChange).coerceIn(1f, 5f)
    scale = nextScale
    offset = if (nextScale <= 1.01f) Offset.Zero else offset + panChange
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black)
      .pointerInput(file.absolutePath) {
        detectTapGestures(
          onDoubleTap = {
            if (scale > 1.25f) {
              scale = 1f
              offset = Offset.Zero
            } else {
              scale = 2.5f
            }
          },
        )
      },
    contentAlignment = Alignment.Center,
  ) {
    AsyncImage(
      model = file,
      contentDescription = contentDescription,
      contentScale = ContentScale.Fit,
      modifier = Modifier
        .fillMaxSize()
        .padding(8.dp)
        .graphicsLayer(
          scaleX = scale,
          scaleY = scale,
          translationX = offset.x,
          translationY = offset.y,
        )
        .transformable(state = transformState),
    )
    if (scale <= 1.05f) {
      Text(
        text = "Pinch or double-tap to zoom",
        style = MaterialTheme.typography.labelSmall,
        color = Color.White.copy(alpha = 0.72f),
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .navigationBarsPadding()
          .padding(bottom = 12.dp)
          .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
          .padding(horizontal = 10.dp, vertical = 4.dp),
      )
    }
  }
}

private class SafePdfSession(file: File) {
  private val lock = Any()
  private val pfd: ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
  private val renderer: PdfRenderer = try {
    PdfRenderer(pfd)
  } catch (t: Throwable) {
    runCatching { pfd.close() }
    throw t
  }
  @Volatile private var closed = false

  val pageCount: Int = renderer.pageCount

  fun renderPage(pageIndex: Int, maxSidePx: Int = 1600): Bitmap? = synchronized(lock) {
    if (closed || pageIndex !in 0 until pageCount) return null
    renderer.openPage(pageIndex).use { page ->
      val srcW = page.width.coerceAtLeast(1)
      val srcH = page.height.coerceAtLeast(1)
      val targetScale = (maxSidePx.toFloat() / maxOf(srcW, srcH).toFloat()).coerceIn(0.5f, 3.0f)
      val bmpW = (srcW * targetScale).toInt().coerceIn(1, maxSidePx)
      val bmpH = (srcH * targetScale).toInt().coerceIn(1, maxSidePx)
      val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
      Canvas(bitmap).drawColor(AndroidColor.WHITE)
      page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
      bitmap
    }
  }

  fun close() {
    closed = true
    synchronized(lock) {
      runCatching { renderer.close() }
      runCatching { pfd.close() }
    }
  }
}

@Composable
private fun PdfPageViewerBody(
  file: File,
  canAttachToReadAlong: Boolean,
  onAttachToReadAlong: () -> Unit,
  onOpenExternal: () -> Unit,
) {
  var session by remember(file.absolutePath) { mutableStateOf<SafePdfSession?>(null) }
  var pageCount by remember(file.absolutePath) { mutableIntStateOf(0) }
  var currentPage by remember(file.absolutePath) { mutableIntStateOf(0) }
  var currentBitmap by remember(file.absolutePath) { mutableStateOf<Bitmap?>(null) }
  var loading by remember(file.absolutePath) { mutableStateOf(true) }
  var error by remember(file.absolutePath) { mutableStateOf<String?>(null) }
  var showJumpDialog by remember { mutableStateOf(false) }
  var scale by remember(file.absolutePath, currentPage) { mutableFloatStateOf(1f) }
  var offset by remember(file.absolutePath, currentPage) { mutableStateOf(Offset.Zero) }

  LaunchedEffect(file.absolutePath) {
    loading = true
    error = null
    currentBitmap = null
    val opened = withContext(Dispatchers.IO) {
      runCatching { SafePdfSession(file) }
    }
    opened
      .onSuccess { pdf ->
        if (pdf.pageCount <= 0) {
          withContext(Dispatchers.IO) { pdf.close() }
          error = "This PDF has no readable pages."
          loading = false
        } else {
          session = pdf
          pageCount = pdf.pageCount
          currentPage = 0
        }
      }
      .onFailure { err ->
        error = err.message?.takeIf { it.isNotBlank() }
          ?: "Couldn't open this PDF in-app (it may be password-protected or unsupported)."
        loading = false
      }
  }

  DisposableEffect(session) {
    val active = session
    onDispose {
      if (active != null) {
        CoroutineScope(Dispatchers.IO).launch { active.close() }
      }
    }
  }

  LaunchedEffect(session, currentPage) {
    val active = session ?: return@LaunchedEffect
    loading = true
    val rendered = withContext(Dispatchers.IO) {
      runCatching { active.renderPage(currentPage) }
    }
    rendered
      .onSuccess { bmp ->
        if (bmp != null) {
          currentBitmap = bmp
          error = null
        }
      }
      .onFailure { err ->
        error = err.message ?: "Could not render page ${currentPage + 1}."
      }
    loading = false
  }

  val transformState = rememberTransformableState { zoomChange, panChange, _ ->
    val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
    scale = nextScale
    offset = if (nextScale <= 1.01f) Offset.Zero else offset + panChange
  }

  Column(Modifier.fillMaxSize()) {
    if (canAttachToReadAlong) {
      ReadAlongAttachBanner(onAttach = onAttachToReadAlong)
    }
    Box(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.surfaceContainerLowest)
        .pointerInput(currentPage) {
          detectTapGestures(
            onDoubleTap = {
              if (scale > 1.25f) {
                scale = 1f
                offset = Offset.Zero
              } else {
                scale = 2.2f
              }
            },
          )
        },
      contentAlignment = Alignment.Center,
    ) {
      when {
        error != null -> {
          ViewerErrorCard(
            message = error!!,
            onOpenExternal = onOpenExternal,
          )
        }
        currentBitmap != null -> {
          Image(
            bitmap = currentBitmap!!.asImageBitmap(),
            contentDescription = "PDF page ${currentPage + 1} of $pageCount",
            contentScale = ContentScale.Fit,
            modifier = Modifier
              .fillMaxSize()
              .padding(8.dp)
              .graphicsLayer(
                scaleX = scale,
                scaleY = scale,
                translationX = offset.x,
                translationY = offset.y,
              )
              .transformable(state = transformState),
          )
          if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
          }
        }
        else -> {
          CircularProgressIndicator()
        }
      }
    }

    if (pageCount > 0) {
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
      Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            enabled = currentPage > 0,
            onClick = { currentPage = (currentPage - 1).coerceAtLeast(0) },
          ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous page")
          }
          TextButton(onClick = { if (pageCount > 1) showJumpDialog = true }) {
            Text(
              text = "Page ${currentPage + 1} of $pageCount",
              style = MaterialTheme.typography.labelLarge,
            )
          }
          IconButton(
            enabled = currentPage < pageCount - 1,
            onClick = { currentPage = (currentPage + 1).coerceAtMost(pageCount - 1) },
          ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page")
          }
        }
      }
    }
  }

  if (showJumpDialog && pageCount > 1) {
    var pageInput by remember(currentPage) { mutableStateOf((currentPage + 1).toString()) }
    AlertDialog(
      onDismissRequest = { showJumpDialog = false },
      title = { Text("Go to page") },
      text = {
        OutlinedTextField(
          value = pageInput,
          onValueChange = { pageInput = it.filter(Char::isDigit) },
          label = { Text("Page (1–$pageCount)") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          modifier = Modifier.fillMaxWidth(),
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            val target = pageInput.toIntOrNull()
            if (target != null && target in 1..pageCount) {
              currentPage = target - 1
            }
            showJumpDialog = false
          },
        ) {
          Text("Go")
        }
      },
      dismissButton = {
        TextButton(onClick = { showJumpDialog = false }) { Text("Cancel") }
      },
    )
  }
}

@Composable
private fun TextPreviewViewerBody(
  file: File,
  displayName: String,
  canAttachToReadAlong: Boolean,
  onAttachToReadAlong: () -> Unit,
  onOpenExternal: () -> Unit,
  onSaveCopy: () -> Unit,
) {
  var preview by remember(file.absolutePath) { mutableStateOf<TextFilePreview?>(null) }
  var error by remember(file.absolutePath) { mutableStateOf<String?>(null) }
  var fontSizeSp by remember { mutableIntStateOf(if (isMonospaceTextFile(displayName)) 13 else 15) }
  val isMonospace = remember(displayName) { isMonospaceTextFile(displayName) }

  LaunchedEffect(file.absolutePath) {
    preview = null
    error = null
    withContext(Dispatchers.IO) {
      runCatching { TorrentFileActions.readTextPreview(file) }
    }
      .onSuccess { preview = it }
      .onFailure { error = it.message ?: "Couldn't read this text file." }
  }

  val lineChunks = remember(preview) {
    preview?.lines?.chunked(40)?.map { it.joinToString("\n") }.orEmpty()
  }

  Column(Modifier.fillMaxSize()) {
    if (canAttachToReadAlong) {
      ReadAlongAttachBanner(onAttach = onAttachToReadAlong)
    }
    preview?.takeIf { it.truncated }?.let { truncatedPreview ->
      Surface(
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Showing first ${formatBytes(truncatedPreview.previewBytes.toLong())} of ${formatBytes(truncatedPreview.totalBytes)}.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
          )
          TextButton(onClick = onSaveCopy) { Text("Save copy") }
        }
      }
    }

    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
      when {
        error != null -> {
          Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            ViewerErrorCard(message = error!!, onOpenExternal = onOpenExternal)
          }
        }
        preview == null -> {
          Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
          }
        }
        lineChunks.isEmpty() -> {
          Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
              "This file is empty.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        else -> {
          SelectionContainer {
            LazyColumn(
              modifier = Modifier.fillMaxSize(),
              contentPadding = PaddingValues(16.dp),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              itemsIndexed(lineChunks, key = { idx, _ -> idx }) { _, chunk ->
                Text(
                  text = chunk,
                  fontFamily = if (isMonospace) FontFamily.Monospace else FontFamily.SansSerif,
                  fontSize = fontSizeSp.sp,
                  lineHeight = (fontSizeSp + 6).sp,
                  color = MaterialTheme.colorScheme.onSurface,
                  modifier = Modifier.fillMaxWidth(),
                )
              }
            }
          }
        }
      }
    }

    preview?.let { loaded ->
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
      Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "${loaded.lines.size} lines · ${loaded.encodingLabel}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
              enabled = fontSizeSp > 11,
              onClick = { fontSizeSp = (fontSizeSp - 1).coerceAtLeast(11) },
            ) { Text("A−") }
            Text("${fontSizeSp}sp", style = MaterialTheme.typography.labelSmall)
            TextButton(
              enabled = fontSizeSp < 24,
              onClick = { fontSizeSp = (fontSizeSp + 1).coerceAtMost(24) },
            ) { Text("A+") }
          }
        }
      }
    }
  }
}

@Composable
private fun EbookPreviewViewerBody(
  file: File,
  displayName: String,
  canAttachToReadAlong: Boolean,
  onAttachToReadAlong: () -> Unit,
  onOpenExternal: () -> Unit,
) {
  var book by remember(file.absolutePath) { mutableStateOf<EpubBook?>(null) }
  var error by remember(file.absolutePath) { mutableStateOf<String?>(null) }
  var chapterIndex by remember(file.absolutePath) { mutableIntStateOf(0) }
  var showChaptersDialog by remember { mutableStateOf(false) }
  val listState = rememberLazyListState()

  LaunchedEffect(file.absolutePath) {
    book = null
    error = null
    chapterIndex = 0
    withContext(Dispatchers.IO) {
      runCatching {
        require(file.length() <= BookImport.MAX_BYTES) {
          "File exceeds the ${BookImport.MAX_BYTES / 1024 / 1024} MB in-app reader limit. Use Open with another app instead."
        }
        val bytes = file.inputStream().use { BookImport.read(it) }
        val parsed = BookImport.book(bytes, displayName)
        require(parsed.chapters.isNotEmpty()) { "No readable chapters were found in this file." }
        parsed
      }
    }
      .onSuccess { book = it }
      .onFailure { error = it.message ?: "Couldn't open this ebook in-app." }
  }

  LaunchedEffect(chapterIndex) {
    listState.scrollToItem(0)
  }

  Column(Modifier.fillMaxSize()) {
    if (canAttachToReadAlong) {
      ReadAlongAttachBanner(onAttach = onAttachToReadAlong)
    }

    when {
      error != null -> {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          ViewerErrorCard(message = error!!, onOpenExternal = onOpenExternal)
        }
      }
      book == null -> {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
          Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator()
            Text(
              "Preparing ebook preview…",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
      else -> {
        val loadedBook = book!!
        val safeIdx = chapterIndex.coerceIn(0, loadedBook.chapters.lastIndex)
        val chapter = loadedBook.chapters[safeIdx]
        val paragraphs = remember(chapter) {
          chapter.text.split(Regex("\\r?\\n\\s*\\r?\\n+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        }
        val chapterImages = remember(chapter, loadedBook) {
          chapter.images.mapNotNull { placement ->
            loadedBook.imageAssets[placement.imageId]?.let { asset -> placement to asset }
          }
        }

        SelectionContainer(modifier = Modifier.weight(1f).fillMaxWidth()) {
          LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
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
                HorizontalDivider(
                  modifier = Modifier.padding(top = 6.dp),
                  color = MaterialTheme.colorScheme.outlineVariant,
                )
              }
            }
            if (chapterImages.isNotEmpty()) {
              itemsIndexed(chapterImages, key = { idx, pair -> "img_${idx}_${pair.first.imageId}" }) { _, (placement, asset) ->
                val ratio = if (asset.width > 0 && asset.height > 0) {
                  (asset.width.toFloat() / asset.height.toFloat()).coerceIn(0.6f, 2.8f)
                } else null
                AsyncImage(
                  model = asset.bytes,
                  contentDescription = placement.altText.ifBlank { "Illustration" },
                  contentScale = ContentScale.Fit,
                  modifier = Modifier
                    .fillMaxWidth()
                    .let { mod -> if (ratio != null) mod.aspectRatio(ratio) else mod.heightIn(min = 100.dp, max = 320.dp) }
                    .heightIn(max = 360.dp)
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
          Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              IconButton(
                enabled = safeIdx > 0,
                onClick = { chapterIndex = (safeIdx - 1).coerceAtLeast(0) },
              ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous chapter")
              }
              TextButton(
                onClick = { showChaptersDialog = true },
                modifier = Modifier.weight(1f),
              ) {
                Text(
                  text = "Chapter ${safeIdx + 1} of ${loadedBook.chapters.size}",
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              IconButton(
                enabled = safeIdx < loadedBook.chapters.lastIndex,
                onClick = { chapterIndex = (safeIdx + 1).coerceAtMost(loadedBook.chapters.lastIndex) },
              ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next chapter")
              }
            }
          }
        }

        if (showChaptersDialog) {
          AlertDialog(
            onDismissRequest = { showChaptersDialog = false },
            title = { Text("Chapters (${loadedBook.chapters.size})") },
            text = {
              LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                itemsIndexed(loadedBook.chapters, key = { idx, _ -> idx }) { idx, ch ->
                  val selected = idx == safeIdx
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .clip(RoundedCornerShape(8.dp))
                      .background(
                        if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                        else Color.Transparent
                      )
                      .clickable {
                        chapterIndex = idx
                        showChaptersDialog = false
                      }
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
            confirmButton = {
              TextButton(onClick = { showChaptersDialog = false }) { Text("Close") }
            },
          )
        }
      }
    }
  }
}

@Composable
private fun ReadAlongAttachBanner(onAttach: () -> Unit) {
  Surface(
    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        Icons.AutoMirrored.Filled.MenuBook,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.size(18.dp),
      )
      Text(
        text = "Attach this file as Read-Along text for this audiobook?",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.weight(1f),
      )
      FilledTonalButton(
        onClick = onAttach,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
      ) {
        Text("Use", style = MaterialTheme.typography.labelMedium)
      }
    }
  }
}

@Composable
private fun ViewerErrorCard(
  message: String,
  onOpenExternal: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.padding(24.dp).fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(20.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
      )
      OutlinedButton(onClick = onOpenExternal) {
        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text("Open with another app")
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OtherFileActionsSheet(
  file: AudioFile,
  hasAudioInTorrent: Boolean,
  onViewInApp: () -> Unit,
  onAttachToReadAlong: () -> Unit,
  onOpenExternal: () -> Unit,
  onSaveCopy: () -> Unit,
  onShare: () -> Unit,
  onDeleteLocal: () -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val blockedExternal = isBlockedExternalOpenFile(file.name)

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 20.dp)
        .padding(bottom = 24.dp)
        .testTag("other-file-actions-sheet"),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
          imageVector = TorrentFileActions.iconForKind(file.fileKind),
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(28.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = file.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          val meta = buildString {
            if (file.directory.isNotBlank()) append("${file.directory} · ")
            if (file.extension.isNotBlank()) append("${file.extension} · ")
            append(formatBytes(file.size))
          }
          Text(
            text = meta,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      Spacer(Modifier.height(6.dp))
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
      Spacer(Modifier.height(4.dp))

      if (file.canViewInApp) {
        ActionSheetRow(
          icon = Icons.Default.Visibility,
          title = "View in app",
          subtitle = when (file.fileKind) {
            TorrentFileKind.IMAGE -> "Full-screen zoomable image viewer"
            TorrentFileKind.PDF -> "Built-in PDF page viewer"
            TorrentFileKind.EBOOK -> "Read chapters inside AudioTorrent"
            else -> "Scrollable text & metadata viewer"
          },
          onClick = {
            onDismiss()
            onViewInApp()
          },
        )
      }

      if (file.canAttachToReadAlong && hasAudioInTorrent) {
        ActionSheetRow(
          icon = Icons.AutoMirrored.Filled.MenuBook,
          title = "Use for Read-Along",
          subtitle = "Attach as synchronized companion text for this audiobook",
          onClick = {
            onDismiss()
            onAttachToReadAlong()
          },
        )
      }

      ActionSheetRow(
        icon = Icons.AutoMirrored.Filled.OpenInNew,
        title = "Open with another app",
        subtitle = if (blockedExternal) {
          "Disabled for .apk packages — use Save copy if you trust this file"
        } else {
          "Choose an installed viewer or reader app"
        },
        enabled = !blockedExternal,
        onClick = {
          onDismiss()
          onOpenExternal()
        },
      )

      ActionSheetRow(
        icon = Icons.Default.Download,
        title = "Save copy to device",
        subtitle = "Export a copy to Downloads or another folder",
        onClick = {
          onDismiss()
          onSaveCopy()
        },
      )

      ActionSheetRow(
        icon = Icons.Default.Share,
        title = "Share",
        subtitle = "Send via another app",
        onClick = {
          onDismiss()
          onShare()
        },
      )

      HorizontalDivider(
        modifier = Modifier.padding(vertical = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
      )

      ActionSheetRow(
        icon = Icons.Default.DeleteOutline,
        title = "Delete local file",
        subtitle = "Free ${formatBytes(file.downloadedBytes)} while keeping this torrent in your library",
        tint = MaterialTheme.colorScheme.error,
        onClick = {
          onDismiss()
          onDeleteLocal()
        },
      )
    }
  }
}

@Composable
private fun ActionSheetRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  enabled: Boolean = true,
  tint: Color = MaterialTheme.colorScheme.onSurface,
  onClick: () -> Unit,
) {
  val effectiveTint = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
  val subtitleColor = if (enabled) {
    MaterialTheme.colorScheme.onSurfaceVariant
  } else {
    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
  }
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(10.dp))
      .clickable(enabled = enabled, onClick = onClick)
      .padding(horizontal = 8.dp, vertical = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(14.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, contentDescription = null, tint = effectiveTint, modifier = Modifier.size(22.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge,
        color = effectiveTint,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = subtitleColor,
      )
    }
  }
}
