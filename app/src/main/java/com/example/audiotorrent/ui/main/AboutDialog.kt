package com.example.audiotorrent.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.OfflineBolt
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.audiotorrent.BuildConfig
import com.example.audiotorrent.R

object AppLinks {
  const val GITHUB_REPO = "https://github.com/rabit314/AudioTorrent"
  const val GITHUB_RELEASES = "https://github.com/rabit314/AudioTorrent/releases"
  const val GITHUB_ISSUES = "https://github.com/rabit314/AudioTorrent/issues/new/choose"
}

data class ReleaseNote(
  val version: String,
  val subtitle: String,
  val highlights: List<String>,
)

val APP_CHANGELOG = listOf(
  ReleaseNote(
    version = "v0.9.1 (Build 21)",
    subtitle = "Current · Export / Import Hardening & Specific-Book Fixes",
    highlights = listOf(
      "Fixed specific-book Export (e.g. picking 1 of 10 books): category counts now recalculate live for the selected books, empty categories disable and are omitted from the .atbackup archive (no fake 'Included' badges on import), and app-wide Wishlist is separated and auto-unchecked in specific-book mode.",
      "Added specific-book selection on Import Preview too so you can cherry-pick individual books out of a multi-book backup, and included local export time in default backup filenames (AudioTorrent-backup-yyyy-MM-dd_HH-mm-ss.atbackup).",
      "Fixed Read-Along tick-box combinations: 'Read-Along Text & Images' now carries track attachments standalone so imported EPUBs/PDFs appear immediately even without timings, and 'Read-Along Sync & Scripts' carries self-contained Whisper generated scripts standalone while merging disjoint script windows cleanly.",
      "Fixed repeated embedded EPUB/PDF image destruction on import, eliminated duplicate playback_history rows, prevented orphaned rows when Library & Sources is unchecked, fixed re-importing previously deleted torrents in the same session, preserved SAF export options across rotation, added URL/enum security validation, and switched Export Preview to lightweight SQLite aggregate queries.",
    ),
  ),
  ReleaseNote(
    version = "v0.9.0 (Build 20)",
    subtitle = "Cross-Platform Export / Import (.atbackup)",
    highlights = listOf(
      "Added cross-platform Export / Import (.atbackup v1) under 'Add Magnet / .torrent' in the navigation drawer (and Backup on Windows Desktop), compatible Android ↔ Windows Desktop.",
      "Choose exactly which categories to export (Library & Sources, Progress & History, Bookmarks, Wishlist, Recent Searches, Read-Along Text & Images, Read-Along Sync & Scripts, and optional App Preferences) plus an optional 'Choose specific books…' filter.",
      "Side-by-side non-destructive Import Preview detects overlapping books and lets you pick Keep mine (default), Prefer newer, or Skip overlapping — App Preferences is always unchecked by default on import.",
      "Tapping a .atbackup file in Files/Telegram/WhatsApp opens AudioTorrent straight into Import Preview (and drag-and-drop works on Windows Desktop). Offline audio and Whisper models are excluded, and newly imported books arrive ready to stream with zero auto-downloading.",
    ),
  ),
  ReleaseNote(
    version = "v0.8.1 (Build 19)",
    subtitle = "M4B Read-Along/Script Decoding & File Row UX Fixes",
    highlights = listOf(
      "Added an automatic Media3 audio-extractor fallback and malformed 2-byte AAC AudioSpecificConfig repair (e.g. 0x12 0x12 → 0x12 0x10) in AudioWindowDecoder so .m4b audiobooks that play in ExoPlayer also decode cleanly for Read-Along and Audio Script instead of failing with 'This file has no decodable audio track.'",
      "Stopped the Audio Script placeholder spinner from displaying 'Listening to audio and writing script…' when an error occurs, replacing it with a paused-error state until you tap Retry matching.",
      "Made tapping an audio file row open the Player paused (preserving play/pause state if that track is already loaded), while keeping the Play button starting playback immediately.",
      "Fixed the pinched left-edge rounded sliver on narrow 1% playback progress fills in TorrentScreen and labelled started/in-progress filter chips accurately as 'Started' or 'Active' instead of 'Played'.",
    ),
  ),
  ReleaseNote(
    version = "v0.8.0 (Build 18)",
    subtitle = "Randombook Source & Z-Library Search/Download Fixes",
    highlights = listOf(
      "Added Randombook (randombook.org, libgen.pw, libgen.xyz) as a fast, zero-CAPTCHA book-text source using its native JSON search API and direct binary downloads.",
      "Fixed All Sources leaving an empty list with no Z-Library prompt when direct sources fail or return nothing: sources now run concurrently without LibGen stalling Z-Library, bare nginx 403 mirrors rotate cleanly, and clear 'Open Z-Library' / 'Open WeLib' prompts are surfaced automatically.",
      "Fixed Z-Library's in-app browser opening and immediately closing itself on book detail pages, keeping it interactive until you sign in or tap Download.",
      "Eliminated premature Z-Library download timeouts (60s read timeout and no 35s streaming cutoff), added automatic fresh /dl/ link retry when cached links expire, remembered verified mirror hosts, preserved all WebView cookies, and made explicit Search taps always run a fresh lookup without needing to close/reopen the tab.",
    ),
  ),
  ReleaseNote(
    version = "v0.7.3 (Build 17)",
    subtitle = "Smooth Reader & Bottom-Sheet Scroll Stability",
    highlights = listOf(
      "Fixed Read-Along EPUB reader scroll snap-back on both plain text (subtle line-top self-adjustment on finger lift) and embedded images (trapping/teleporting back to earlier text when scrolling across covers, banners, and title pages).",
      "Stopped HorizontalPager nested post-fling pulses from flickering reader visibility, Keep Screen On, and anchor restoration during normal vertical scrolling, while preserving reading position across rotation, font, and spacing changes (including for embedded images).",
      "Stabilized inline EPUB/PDF/FB2 image sizing so portrait covers and unknown-dimension illustrations render without oversized framing or async decode height jumps.",
      "Fixed Inspect Files and Chapters/Bookmarks bottom sheets oscillating into the status bar when flinging into the bottom of long file lists, while keeping natural bottom overscroll and top swipe-to-dismiss.",
    ),
  ),
  ReleaseNote(
    version = "v0.7.2 (Build 16)",
    subtitle = "Maximum Search Recall, Last-Played Library & Persistent Sort",
    highlights = listOf(
      "Fixed AudiobookBay search silently dropping newer 2023–2026 uploads by warming and refreshing PHPSESSID sessions, sending the browser-matching search parameter, sanitizing quotes/punctuation, auto-skipping empty server pagination holes, merging complementary fallback matches, and broadening sparse 3+ word queries.",
      "Upgraded LibriVox title search to prefix matching (^title) with leading-article and low-recall fallbacks so multi-edition and subtitled classics like Frankenstein, Dracula, and Pride and Prejudice return all recordings.",
      "Sorted My Audiobooks with the currently playing / most recently played book always on top (followed by played books by recency, then newest added).",
      "Persisted each torrent's Torrent Order vs Path / Name sort choice across Player navigation, app restarts, and the player's Next/Previous/autoplay queue.",
      "Defaulted mixed torrents with both audio and other files to the Audio filter tab (while non-audio-only torrents still display their files automatically).",
    ),
  ),
  ReleaseNote(
    version = "v0.7.1 (Build 15)",
    subtitle = "Dec 25, 2026 · Read-Along Sync Reliability & Full-Passage Re-Sync",
    highlights = listOf(
      "Switched Read-Along background lookahead to the same balanced ~12.5s pure-acoustic Whisper chunking used by playhead sync (keeping audio_ctx=768 and zero prompt-echo risk), eliminating long 23s greedy lookahead dropouts.",
      "Upgraded chunk seam merging to overlap-anchored word splicing so words spoken near the 11.5s half-window seam are never silently dropped or duplicated.",
      "Added acoustic single-boundary-word recovery, expanded local drift fallback, zero-cost unstitched/unhinted alignment retries, and broader English contraction matching so misheard proper nouns at sentence edges no longer drop entire sentences.",
      "Expanded 'Re-sync passage' to clear the active and immediately following 20s windows (40–60s span) and atomically replace stale blocking anchors so multi-sentence passages recover in one tap instead of sentence by sentence.",
      "Added once-per-session automatic playhead self-healing for legacy empty (matched=0) cached windows without looping on genuine silence or credits.",
    ),
  ),
  ReleaseNote(
    version = "v0.7.0 (Build 14)",
    subtitle = "Dec 25, 2026 · Full Support for Non-Audio Files in Torrents",
    highlights = listOf(
      "View and manage every file inside a torrent — images, PDFs, EPUB/FB2 ebooks, text/NFO/CUE/SRT/LRC notes, videos, and archives — right alongside audio tracks with All / Audio / Other filter chips and unified search.",
      "Built-in in-app viewers for zoomable images, native page-by-page PDFs (including scanned companion maps and booklets), encoding-safe plain text/NFO files, and EPUB/FB2 chapter previews.",
      "One-tap 'Use for Read-Along' on companion EPUB, PDF, FB2, TXT, LRC, or SRT files bundled inside audiobook torrents, with folder-aware track targeting for multi-book omnibuses.",
      "Open any downloaded torrent file in another installed app via scoped FileProvider, save a copy anywhere on your device, share it, or tap an undownloaded file to download and auto-open when ready.",
      "Allowed inspecting and adding non-audio-only torrents from .torrent files or magnet links, with full download and local-file deletion controls.",
    ),
  ),
  ReleaseNote(
    version = "v0.6.2 (Build 13)",
    subtitle = "Dec 23, 2026 · Reliability, Sync & Catalog Hardening",
    highlights = listOf(
      "Hardened Read-Along Whisper sync: stopped internal chunk-prompt drift during pure-acoustic narration matching, prevented unbuffered torrent reads from masquerading as end-of-file, made manual Sync Now corrections monotonic without leaving bogus 30s unaligned blocks, and prevented stale decoder releases from interrupting active sessions.",
      "Fixed playback, history, and UI state sync: Listening History now shows one deduplicated entry per book with accurate chapter titles, Resume skips finished chapters, marking chapters played/unplayed stays in sync without hijacking Continue Listening, and bookmarks/previous/seek work cleanly on cold restore.",
      "Fixed pre-add file preview, search, and external .torrent opens: preview errors stay retryable without losing the file list, external .torrent/magnet opens work from any screen, switching search tabs preserves your query, and History resume protects against double-taps.",
      "Hardened Torrent, Direct HTTP, and Streaming engines: magnet preview no longer leaks temporary handles or blocks library ops, manual file downloads obey pause/wanted priority, offline HTTP downloads verify full byte size before finalizing and handle HTTP 416 retries, and range stream cleanup cancels cleanly without stalling.",
      "Improved book importers & catalogs: fixed false TXT chapter splits, preserved front matter, added UTF-16/Windows-1251 FB2 and TXT.ZIP support, bounded multi-source All-Sources lookups against stalled mirrors, fixed Z-Library post-login download reuse and hidden modal detection, and fixed AudiobookBay pagination & magnet hash parsing.",
    ),
  ),
  ReleaseNote(
    version = "v0.6.1 (Build 12)",
    subtitle = "Dec 23, 2026 · Smooth Navigation Drawer Fix",
    highlights = listOf(
      "Fixed the hamburger navigation drawer flashing ~72 dp onto the screen, snapping back off-screen, and stalling on open (removed the lazy drawer placeholder whose 240 dp minimum width clashed with the 312 dp drawer anchor).",
      "Always mounts the drawer sheet so opening and closing slides smoothly from the very first frame.",
    ),
  ),
  ReleaseNote(
    version = "v0.6.0 (Build 11)",
    subtitle = "Pre-Add File Preview & Theme-Matched Playback Progress",
    highlights = listOf(
      "Inspect torrent and audiobook file lists before adding them to your library — across Search, Homepage Discover, manual .torrent/magnet dialogs, and external .torrent opens.",
      "Pre-fetched magnet metadata is cached during preview so tapping Add to Library is instant with no double wait.",
      "Added zero-jank, theme-matched proportional progress fill and borders directly on file rows so you can see at a glance which chapters or books in large collections you have started or finished.",
      "Long-press any file row to manually mark it as played or unplayed, and filter large lists by All, Unplayed, or Played.",
    ),
  ),
  ReleaseNote(
    version = "v0.5.4 (Build 10)",
    subtitle = "Dec 20, 2026 · Homepage & File List Scroll Speedup + R8 Native Compilation",
    highlights = listOf(
      "Stopped 1.5-second background torrent refresh storms on idle finished torrents and preserved unchanged torrent/file list references for Compose skipping.",
      "Precomputed AudioFile subfolder paths and replaced regex-based natural filename sorting with a zero-allocation comparator.",
      "Lightened Homepage cards and Torrent file rows (~3× fewer Compose nodes per row) with hoisted LazyRow scroll states, lazy drawer composition, and full 32-bit cover quality.",
      "Enabled R8 optimization & resource shrinking for release APKs so Android AOT-compiles Compose to native ARM64 machine code instead of running uncompiled DEX.",
    ),
  ),
  ReleaseNote(
    version = "v0.5.3 (Build 9)",
    subtitle = "Dec 20, 2026 · UI Responsiveness & Smooth Scrolling",
    highlights = listOf(
      "Eliminated main-thread SQLite stalls during playback and chapter switching by enabling WAL mode and offloading position/history writes.",
      "Stopped 350ms full-screen recomposition storms across Library, Player, Torrent Detail, and Search by isolating live seek-bar progress into leaf components.",
      "Optimized FlowingReader scrolling and highlighting with O(1) sentence lookup, per-paragraph active-state scoping, cached highlight paths, and faster book-search cards.",
      "Added a full-quality Coil image cache (20% memory cache + 64 MB disk cache) and LazyList content-type reuse for smoother scrolling without reducing cover quality.",
    ),
  ),
  ReleaseNote(
    version = "v0.5.2 (Build 8)",
    subtitle = "Dec 19, 2026 · Read-Along Sync Stability Fix",
    highlights = listOf(
      "Fixed read-along highlighting jumping ahead too early by removing narration prompt priming that caused upcoming lines to echo early.",
      "Added speaking-rate checks, stricter midpoint window stitching, and monotonic timestamp bounds so bad matches are ignored.",
      "Automatically cleans up previously corrupted read-along timings when opening an affected book, without losing valid sync data.",
      "Scaled Whisper's per-window token cap to audio length to prevent repetition loops.",
    ),
  ),
  ReleaseNote(
    version = "v0.5.1-beta (Build 7)",
    subtitle = "Dec 19, 2026 · Embedded Book Images, Search Fixes & File Sizes",
    highlights = listOf(
      "Embedded book images in EPUB, PDF, and FB2 now display inline inside the reader — tap any illustration to zoom and pan.",
      "Book search results subtly show file sizes (KB/MB/GB) when available and appear in order: LibGen, Z-Library, WeLib, then Gutenberg.",
      "Improved search result consistency across AudiobookBay, HDAudiobooks, LibriVox, LibGen, Gutenberg, WeLib, and Z-Library.",
      "Fixed the Replace edition dialog closing automatically after searching LibGen.",
    ),
  ),
  ReleaseNote(
    version = "v0.5.0-beta (Build 6)",
    subtitle = "Dec 18, 2026 · Direct Streaming, Paired Themes & Expanded Book Sources",
    highlights = listOf(
      "New HDAudiobooks source for direct streaming and offline chapter or full-book downloads — no torrent required.",
      "Updated homepage Discover shelf lets you switch between AudiobookBay, HDAudiobooks, and LibriVox with source-aware browsing.",
      "10 paired Light & Dark themes (including Dark Forest), accent color choices, Pure Black (OLED) mode, and text contrast options.",
      "WeLib and Z-Library are available alongside Project Gutenberg and LibGen when finding book text, with smoother in-app sign-in and verification prompts.",
      "Improved read-along sync accuracy with fewer gaps, and attached book text stays linked as you move between chapters.",
      "Delete individual downloaded files to free up storage without removing the book, plus quick search inside any book's file list.",
      "Added a search bar clear button and tidier recent-search chips.",
    ),
  ),
  ReleaseNote(
    version = "v0.4.0-beta (Build 5)",
    subtitle = "Nov 27, 2026 · Whole-App Themes, UI Polish, Performance & Read-Along Overhaul",
    highlights = listOf(
      "System-wide Material 3 theme engine (Black & Blue, Kindle Paper, Warm Sepia, Soft Sage, OLED Midnight) with adaptive light/dark system bars.",
      "Swipe-first Cover/Text player, streamlined single-row reader header with T-settings menu, and unified Correct sync tools.",
      "On-device Whisper Read-Along matching across Gutenberg, LibriVox, Z-Library, and EPUB/TXT/LRC/SRT files with lean SQLite timing storage and gap interpolation.",
      "4 charger-independent sync horizons (Playhead 1m/40s, Balanced 5m/3m, Extended 15m/10m, Full track) plus clickable sync coverage breakdown.",
      "Chapter TOC search, quote bookmarks, per-book playback speed memory, and major idle CPU & thermal reductions.",
    ),
  ),
  ReleaseNote(
    version = "v0.3.0-beta (Build 4)",
    subtitle = "Oct 24, 2026 · AudiobookBay Discovery & Library",
    highlights = listOf(
      "AudiobookBay trending shelf & full-catalog search with recent query history and want-to-listen wishlist.",
      "Listening history timeline grouped by date, natural chapter track ordering, and smart resume positions.",
    ),
  ),
  ReleaseNote(
    version = "v0.2.0-beta (Build 3)",
    subtitle = "Oct 23, 2026 · Streaming Engine & Media3 Player",
    highlights = listOf(
      "Zero-wait sequential BitTorrent audio streaming over local HTTP range bridge (libtorrent4j).",
      "Media3 foreground service notifications, Bluetooth controls, playback speed, and Voice Boost.",
    ),
  ),
)

@Composable
fun ChangelogDialog(
  onOpenReleases: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.NewReleases, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text("Changelog")
      }
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        APP_CHANGELOG.forEachIndexed { index, release ->
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (index == 0) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface,
            border = BorderStroke(
              if (index == 0) 1.dp else 0.75.dp,
              if (index == 0) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant,
            ),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              Text(
                release.version,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (index == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
              )
              Text(
                release.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
              release.highlights.forEach { bullet ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
                  Text("•", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                  Text(
                    bullet,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    lineHeight = 16.sp,
                  )
                }
              }
            }
          }
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    dismissButton = {
      TextButton(onClick = onOpenReleases) {
        Text("GitHub Releases")
        Spacer(Modifier.width(4.dp))
        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
      }
    },
  )
}

@Composable
fun AboutDialog(
  onDismiss: () -> Unit,
  onOpenChangelog: () -> Unit = {},
) {
  val uriHandler = LocalUriHandler.current
  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth(0.92f)
        .padding(vertical = 24.dp),
      shape = RoundedCornerShape(24.dp),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
      ),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(24.dp)
          .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        // Top row with close icon
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
        ) {
          IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(32.dp),
          ) {
            Icon(
              Icons.Default.Close,
              contentDescription = "Close",
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        // App Logo
        Image(
          painter = painterResource(R.drawable.app_logo),
          contentDescription = "AudioTorrent Logo",
          modifier = Modifier
            .size(72.dp)
            .clip(RoundedCornerShape(16.dp)),
        )

        Spacer(Modifier.height(12.dp))

        Text(
          text = "AudioTorrent",
          style = MaterialTheme.typography.headlineMedium,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.onSurface,
        )

        Spacer(Modifier.height(4.dp))

        // Version Badge
        Surface(
          color = MaterialTheme.colorScheme.primaryContainer,
          shape = RoundedCornerShape(12.dp),
        ) {
          Text(
            text = "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }

        Spacer(Modifier.height(8.dp))

        Text(
          text = "Streaming Torrent Audiobook Player with Synchronized Read-Along",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
          modifier = Modifier.padding(horizontal = 8.dp),
        )

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        Spacer(Modifier.height(16.dp))

        // Feature Highlights
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          FeatureRow(
            icon = Icons.Default.OfflineBolt,
            title = "Zero-Wait Streaming Engine",
            description = "High-priority sequential piece streaming powered by native libtorrent4j.",
          )
          FeatureRow(
            icon = Icons.AutoMirrored.Filled.MenuBook,
            title = "Companion Ebook Read-Along",
            description = "Native ebook lookup, EPUB/TXT imports and on-phone English narration matching with saved sync corrections.",
          )
          FeatureRow(
            icon = Icons.Default.Headphones,
            title = "Background Audio & UX",
            description = "Media3 MediaSessionService, silence skipping, and speed adjustment.",
          )
          FeatureRow(
            icon = Icons.Default.Storage,
            title = "Durable Offline Library",
            description = "SQLite resume positions, listening history, bookmarks, and downloads.",
          )
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        Spacer(Modifier.height(12.dp))

        // System Info
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text("Package", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
          Text("com.example.audiotorrent", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
        }
        Spacer(Modifier.height(4.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text("Compatibility", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
          Text("Android 8.0+ (API 26–36)", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
        }

        Spacer(Modifier.height(16.dp))

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
            onClick = { uriHandler.openUri(AppLinks.GITHUB_REPO) },
            modifier = Modifier.weight(1f),
          ) {
            Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("GitHub", maxLines = 1)
          }
          OutlinedButton(
            onClick = {
              onDismiss()
              onOpenChangelog()
            },
            modifier = Modifier.weight(1f),
          ) {
            Icon(Icons.Default.NewReleases, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Changelog", maxLines = 1)
          }
        }

        Spacer(Modifier.height(10.dp))

        FilledTonalButton(
          onClick = onDismiss,
          modifier = Modifier.fillMaxWidth(),
          colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
          ),
        ) {
          Text("Close", fontWeight = FontWeight.Bold)
        }
      }
    }
  }
}

@Composable
private fun FeatureRow(
  icon: ImageVector,
  title: String,
  description: String,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.Top,
  ) {
    Surface(
      color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
      shape = RoundedCornerShape(8.dp),
      modifier = Modifier.size(32.dp),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onPrimaryContainer,
          modifier = Modifier.size(18.dp),
        )
      }
    }
    Spacer(Modifier.width(12.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = description,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 11.sp,
        lineHeight = 15.sp,
      )
    }
  }
}
