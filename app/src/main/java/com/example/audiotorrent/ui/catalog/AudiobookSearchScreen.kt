package com.example.audiotorrent.ui.catalog

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.audiotorrent.AppContainer
import com.example.audiotorrent.data.TorrentPreview
import com.example.audiotorrent.data.audiobookbay.*
import com.example.audiotorrent.data.catalog.AudioCatalogSearch
import com.example.audiotorrent.ui.common.TorrentPreviewSheet
import kotlinx.coroutines.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudiobookSearchScreen(
  container: AppContainer,
  onBack: () -> Unit,
  onOpenTorrent: (String) -> Unit,
  onOpenPlayer: () -> Unit,
  search: AudioCatalogSearch = container.catalogSearch,
  initialSource: AudioBookSource? = null,
) {
  val state by search.state.collectAsStateWithLifecycle()
  val player by container.playback.metaState.collectAsStateWithLifecycle()
  val backupRevision by container.backupRevision.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val focus = LocalFocusManager.current
  var query by rememberSaveable { mutableStateOf(state.query) }
  var initializedForEntry by rememberSaveable { mutableStateOf(false) }
  var recent by remember { mutableStateOf<List<String>>(emptyList()) }
  var selected by remember { mutableStateOf<AudioBookItem?>(null) }
  var detail by remember { mutableStateOf<AudioBookDetail?>(null) }
  var detailError by remember { mutableStateOf<String?>(null) }
  var adding by remember { mutableStateOf(false) }
  var saved by remember(selected) { mutableStateOf(false) }
  fun refreshRecent() { scope.launch { recent = withContext(Dispatchers.IO) { container.database.getRecentSearches(10) } } }
  fun submit() {
    focus.clearFocus()
    search.search(query, state.source)
    if (query.isNotBlank()) scope.launch { withContext(Dispatchers.IO) { container.database.saveRecentSearch(query.trim()) }; refreshRecent() }
  }
  LaunchedEffect(backupRevision) {
    if (backupRevision > 0L) refreshRecent()
  }
  LaunchedEffect(initialSource) {
    refreshRecent()
    if (!initializedForEntry) {
      initializedForEntry = true
      if (initialSource != null) {
        query = ""
        search.search("", initialSource)
      } else if (!state.started || state.source != null) {
        query = ""
        search.search("", null)
      }
    }
  }
  LaunchedEffect(selected) {
    detail = null; detailError = null; adding = false
    val item = selected ?: return@LaunchedEffect
    try { detail = container.catalog.detail(item) }
    catch (error: CancellationException) { throw error }
    catch (error: Exception) { detailError = error.message ?: "Could not load this recording." }
  }
  Scaffold(modifier = Modifier.safeDrawingPadding(), topBar = {
    TopAppBar(
      title = { Text("Search audiobooks") },
      navigationIcon = {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
      },
      colors = TopAppBarDefaults.topAppBarColors(
        containerColor = MaterialTheme.colorScheme.background,
        scrolledContainerColor = MaterialTheme.colorScheme.surface,
      ),
    )
  }, bottomBar = {
    if (player.hasMedia) Surface(
      color = MaterialTheme.colorScheme.primaryContainer,
      contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
      modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenPlayer),
    ) {
      Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(player.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = container.playback::togglePlayPause) {
          Text(if (player.isPlaying) "Pause" else "Play", color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
      }
    }
  }) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
          value = query,
          onValueChange = { query = it },
          label = { Text("Book title or author") },
          singleLine = true,
          trailingIcon = {
            if (query.isNotEmpty()) {
              IconButton(
                onClick = { query = "" },
                modifier = Modifier.testTag("audiobook-query-clear"),
              ) {
                Icon(Icons.Default.Close, contentDescription = "Clear search")
              }
            }
          },
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
          keyboardActions = KeyboardActions(onSearch = { submit() }),
          modifier = Modifier.weight(1f).testTag("audiobook-query"),
        )
        TextButton(onClick = { submit() }) { Text("Search") }
      }
      LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { FilterChip(state.source == null, { search.search(query, null) }, label = { Text("All") }) }
        items(AudioBookSource.entries) { source ->
          FilterChip(state.source == source, { search.search(query, source) }, label = { Text(source.label) })
        }
      }
      if (recent.isNotEmpty()) LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        items(recent) { term ->
          InputChip(
            selected = state.query == term,
            onClick = { query = term; submit() },
            label = { Text(term, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = {
              Box(
                modifier = Modifier
                  .size(24.dp)
                  .clip(CircleShape)
                  .clickable(role = Role.Button) {
                    scope.launch {
                      withContext(Dispatchers.IO) { container.database.deleteRecentSearch(term) }
                      refreshRecent()
                    }
                  },
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  imageVector = Icons.Default.Close,
                  contentDescription = "Remove $term",
                  modifier = Modifier.size(InputChipDefaults.IconSize),
                )
              }
            },
          )
        }
        item {
          TextButton(onClick = {
            scope.launch {
              withContext(Dispatchers.IO) { container.database.clearRecentSearches() }
              refreshRecent()
            }
          }) { Text("Clear recent") }
        }
      }
      LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        state.errors.forEach { (source, message) -> item(key = "error:$source") {
          Text("${source.label}: $message", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
          TextButton(onClick = { search.retry(source) }) { Text("Retry ${source.label}") }
        } }
        items(state.books, key = { "${it.source}:${it.providerId}" }, contentType = { "book-result" }) { book ->
          OutlinedCard(
            onClick = { selected = book },
            colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().testTag("audiobook-result"),
          ) {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
              if (!book.coverUrl.isNullOrBlank()) {
                AsyncImage(book.coverUrl, "Cover of ${book.title}", Modifier.size(64.dp, 88.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
              } else {
                Box(
                  Modifier
                    .size(64.dp, 88.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                  contentAlignment = Alignment.Center,
                ) {
                  Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
              }
              Column(Modifier.weight(1f)) {
                Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (book.author.isNotBlank()) Text(book.author, style = MaterialTheme.typography.bodyMedium)
                Text(listOf(book.source.label, book.language, book.format.takeIf { book.source == AudioBookSource.HDAUDIOBOOKS }.orEmpty()).filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.labelMedium)
              }
            }
          }
        }
        if (state.loading.isNotEmpty()) item {
          LinearProgressIndicator(Modifier.fillMaxWidth())
          Text("Searching ${state.loading.joinToString { it.label }}…", style = MaterialTheme.typography.bodySmall)
        }
        if (state.books.isEmpty() && state.loading.isEmpty()) item {
          Text(if (state.errors.isEmpty()) "No audiobooks found. Try another title or author." else "Retry an unavailable source or try another search.")
        }
        if (state.more.isNotEmpty()) item { TextButton(onClick = search::more, enabled = state.loading.isEmpty()) { Text("Load more") } }
      }
    }
  }
  var inspecting by remember { mutableStateOf(false) }
  var previewDetail by remember { mutableStateOf<AudioBookDetail?>(null) }
  var previewData by remember { mutableStateOf<TorrentPreview?>(null) }
  var previewError by remember { mutableStateOf<String?>(null) }
  var previewAddError by remember { mutableStateOf<String?>(null) }
  var previewAdding by remember { mutableStateOf(false) }
  var previewJob by remember { mutableStateOf<Job?>(null) }
  var previewSeq by remember { mutableLongStateOf(0L) }

  fun dismissPreview() {
    previewSeq++
    previewJob?.cancel()
    previewJob = null
    previewDetail = null
    previewData = null
    previewError = null
    previewAddError = null
    inspecting = false
    previewAdding = false
  }

  fun startInspect(loaded: AudioBookDetail) {
    previewJob?.cancel()
    val seq = ++previewSeq
    previewDetail = loaded
    previewData = null
    previewError = null
    previewAddError = null
    inspecting = true
    previewJob = scope.launch {
      val result = container.inspectAudiobook(loaded)
      if (seq != previewSeq) return@launch
      result
        .onSuccess { previewData = it }
        .onFailure { previewError = it.message ?: "Could not inspect files." }
      inspecting = false
    }
  }

  selected?.let { item ->
    ModalBottomSheet(onDismissRequest = { if (!adding) selected = null }) {
      Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(item.title, style = MaterialTheme.typography.titleLarge)
        Text(item.source.label, style = MaterialTheme.typography.labelMedium)
        detailError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val loaded = detail
        if (loaded == null && detailError == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (loaded != null) {
          val detailCover = loaded.coverUrl ?: item.coverUrl
          if (!detailCover.isNullOrBlank() || loaded.directTracks.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
              if (!detailCover.isNullOrBlank()) {
                AsyncImage(
                  model = detailCover,
                  contentDescription = "Cover of ${loaded.title}",
                  modifier = Modifier.size(64.dp, 92.dp).clip(RoundedCornerShape(6.dp)),
                  contentScale = ContentScale.Crop,
                )
              }
              Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (item.author.isNotBlank()) {
                  Text(item.author, style = MaterialTheme.typography.bodyMedium)
                }
                if (loaded.directTracks.isNotEmpty()) {
                  Text(
                    "${loaded.directTracks.size} chapter${if (loaded.directTracks.size == 1) "" else "s"} · Direct HTTP stream",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                  )
                }
              }
            }
          }
          Text(loaded.description.take(700), maxLines = 10, overflow = TextOverflow.Ellipsis)
          Button(onClick = {
            adding = true; detailError = null
            scope.launch {
              container.addAudiobook(loaded).onSuccess { hash -> selected = null; onOpenTorrent(hash) }
                .onFailure { detailError = it.message ?: "Could not add this recording." }
              adding = false
            }
          }, enabled = !adding, modifier = Modifier.fillMaxWidth()) { Text(if (adding) "Adding audiobook…" else "Stream & Download Audiobook") }
          OutlinedButton(
            onClick = { startInspect(loaded) },
            enabled = !adding,
            modifier = Modifier.fillMaxWidth().testTag("inspect-files-button"),
          ) {
            Text(
              when (loaded.source) {
                AudioBookSource.HDAUDIOBOOKS -> "Inspect chapters (${loaded.directTracks.size})"
                AudioBookSource.LIBRIVOX -> {
                  val count = loaded.catalogBook?.chapters?.size ?: 0
                  if (count > 0) "Inspect chapters ($count)" else "Inspect files"
                }
                AudioBookSource.AUDIOBOOKBAY -> "Inspect files before adding"
              }
            )
          }
          if (loaded.source == AudioBookSource.AUDIOBOOKBAY) OutlinedButton(onClick = {
            scope.launch {
              withContext(Dispatchers.IO) {
                container.database.addToWishlist(com.example.audiotorrent.data.WishlistBook(loaded.infoHash, loaded.title, item.author, loaded.coverUrl, loaded.magnetUri, System.currentTimeMillis()))
              }
              saved = true
            }
          }, enabled = !saved && !adding) { Text(if (saved) "Saved to Wishlist" else "Save to Wishlist") }
        }
        TextButton(onClick = { selected = null }, enabled = !adding) { Text("Close") }
      }
    }
  }

  previewDetail?.let { loaded ->
    TorrentPreviewSheet(
      title = loaded.title,
      sourceLabel = loaded.source.label,
      coverUrl = loaded.coverUrl,
      preview = previewData,
      loading = inspecting,
      error = previewError,
      addError = previewAddError,
      adding = previewAdding,
      onAdd = { preview ->
        val seq = previewSeq
        previewAdding = true
        previewAddError = null
        scope.launch {
          val result = container.addPreview(preview)
          if (seq != previewSeq) return@launch
          result
            .onSuccess { hash ->
              dismissPreview()
              selected = null
              onOpenTorrent(hash)
            }
            .onFailure {
              previewAdding = false
              previewAddError = it.message ?: "Could not add this audiobook."
            }
        }
      },
      onRetry = { startInspect(loaded) },
      onDismiss = { dismissPreview() },
    )
  }
}
