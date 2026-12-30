AudioTorrent - Windows x64 Portable (v0.9.1)
=============================================

UNZIP AND GO. No installer, no extra downloads, and nothing left behind when deleted.
Matches Android v0.9.1 (Build 21) feature parity.

Everything needed is bundled inside this folder: private Java 21 runtime,
libtorrent4j, libmpv, ffmpeg, whisper-server, and ALL 3 Whisper English models
(tiny.en-q8_0, base.en-q8_0, and small.en-q5_1).

QUICK START
-----------
1. Unzip the "AudioTorrent" folder anywhere writable
   (for example: Desktop\AudioTorrent, Downloads\AudioTorrent, or D:\Apps\AudioTorrent).
   DO NOT unzip into C:\Program Files\ (Windows blocks portable writes there).
2. Double-click AudioTorrent.exe.
3. First launch only: Windows SmartScreen may warn because the .exe is unsigned.
   Click "More info" -> "Run anyway".
4. Upgrading from an older portable version: copy your old "data\" folder into
   the new "AudioTorrent\" folder before launching (SQLite auto-upgrades to v11).
5. To remove completely: close the app and delete the "AudioTorrent" folder.
   Nothing is written to %APPDATA%, %LOCALAPPDATA%, %TEMP%, or the Registry.

WHERE YOUR DATA IS STORED
-------------------------
Everything writable stays strictly inside: AudioTorrent\data\
  audiotorrent.db   Library, resume positions, played flags, history, bookmarks, synced text
  prefs\            Themes, reader settings, cookies, catalog metadata
  torrents\         Downloaded BitTorrent files (audio & companion files)
  direct_audio\     Downloaded HDAudiobooks chapters
  readalong_images\ Extracted book illustrations (EPUB / PDF / FB2)
  webview\          Edge WebView2 profile & cookies
  cache\            Temp files & cover cache
  logs\             audiotorrent.log

Pre-bundled Whisper models stay read-only in app\resources\models\ so even
deleting data\ keeps all 3 models ready offline.

KEY FEATURES
------------
- Pre-add file preview for Discover, Search, Wishlist, Magnet links, and .torrent files
  (inspect file lists & sizes before adding; cached metadata makes Add instant).
- Non-audio torrent file support (v0.7.0): view and manage images, PDFs, EPUB/FB2 ebooks,
  text/NFO/CUE/SRT/LRC notes, videos, and archives alongside audio chapters with
  All / Audio / Other filters and built-in viewers (zoomable images, PDFBox page viewer,
  UTF-8/UTF-16/CP437 text viewer, EPUB/FB2 chapter previewer).
- One-tap "Read-Along" attach for companion ebooks/subtitles bundled inside torrents,
  plus Open with system app, Reveal in File Explorer, and Save copy.
- Theme-matched proportional playback progress fill on chapter rows (clicking a row
  opens Player paused; Play button starts playback immediately), Mark Played/Unplayed,
  and All / Unplayed / Played filters.
- Discover & search AudiobookBay, HDAudiobooks (direct HTTP streaming), and LibriVox.
- Drag and drop .torrent or ebook files onto the window (or use Add Magnet / Open .torrent).
- Read-along text lookup: Randombook (randombook.org / libgen.pw / libgen.xyz) ->
  LibGen -> Z-Library -> WeLib -> Project Gutenberg (with file sizes, concurrent
  All Sources search, guaranteed Z-Library prompt when direct sources fail, and
  hardened Z-Library download retries & timeouts).
- Last-played-first My Audiobooks sorting, persistent per-book Torrent Order vs
  Path / Name sorting synced with playback queues, Audio default tab on mixed torrents,
  and full-recall AudiobookBay & LibriVox search.
- Multi-window "Re-sync passage" and enhanced Read-Along alignment recovery.
- All 3 Whisper speech models pre-bundled for offline sync & script generation:
    Fast (tiny.en-q8_0, 44 MB)
    Accurate (base.en-q8_0, 82 MB) - default
    High Accuracy (small.en-q5_1, 190 MB)
- Export generated scripts to .txt, whole-book .txt, or .srt.
- 10 paired Light/Dark themes (Dark Forest, Soft Sage, etc.), Accent, OLED, Contrast.
- Desktop-native Studio UI: crisp ClearType text, high-quality artwork scaling,
  themed Windows title bar, persistent window bounds, visible scrollbars, hover shelf
  navigation, right-click context menus, and persistent Now Playing dock with volume.
- Adaptive 3-Mode Player (Split / Focus Reader / Cover) with slide-over Chapters &
  Bookmarks panel, smooth sentence-level Follow-Text with floating "Follow narration"
  resume pill, configurable reading width (Full by default, plus Wide / Medium / Narrow), in-book search, and
  interactive Correct Sync + Undo.
- Shortcuts (suspended while typing in text fields):
    Space = Play/Pause, Left/J = -10s, Right/L = +30s, Up/Down = Volume +/-5%,
    M = Mute, F = Follow narration, Ctrl+F = Search in Book, Esc = Back / Close panel.

TROUBLESHOOTING
---------------
- Cannot save settings/downloads: move AudioTorrent\ out of C:\Program Files\.
- Verification popup needs Edge WebView2 (built into Windows 10/11). If missing on
  an older PC, use "Open in Browser", download the ebook, and click "Import file".
- Check data\logs\audiotorrent.log for errors.
