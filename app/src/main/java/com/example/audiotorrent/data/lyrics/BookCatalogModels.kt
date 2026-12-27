package com.example.audiotorrent.data.lyrics

import java.io.IOException

enum class TextProvider(val label: String) {
  ALL("All Sources"),
  RANDOMBOOK("Randombook"),
  LIBGEN("LibGen"),
  ZLIBRARY("Z-Library"),
  WELIB("WeLib"),
  GUTENBERG("Public Domain (Gutenberg)"),
}

data class SiteAccessPrompt(
  val provider: TextProvider,
  val url: String,
  val message: String? = null,
)

interface VerifiedHostAware {
  fun noteVerifiedUrl(url: String)
}

data class BookEdition(
  val title: String,
  val author: String,
  val language: String,
  val format: String,
  val isbn: String?,
  val url: String,
  val downloadUrl: String? = null,
  val coverUrl: String? = null,
  val provider: TextProvider = TextProvider.LIBGEN,
  val providerId: String = "",
  val linkedSource: Boolean = false,
  val sizeBytes: Long? = null,
) {
  val catalogKey: String get() = providerId.ifBlank { url.substringBefore('#').trimEnd('/') }
}

data class BookLookupRequest(
  val query: String,
  val title: String = query,
  val author: String = "",
  val linkedTextUrl: String? = null,
  val provider: TextProvider = TextProvider.ALL,
)

data class BookLookupResult(
  val editions: List<BookEdition>,
  val message: String? = null,
  val accessUrl: String? = null,
  val complete: Boolean = true,
  val accessPrompts: List<SiteAccessPrompt> = emptyList(),
)

class SiteAccessRequired(val url: String, message: String = "This site needs a browser check or login.") : IOException(message)

interface BookCatalog {
  fun search(query: String): List<BookEdition>
  fun lookup(request: BookLookupRequest): BookLookupResult = BookLookupResult(search(request.query))
  fun download(edition: BookEdition, renderedHtml: String? = null): Triple<ByteArray, String, String>
}
