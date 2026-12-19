AudioTorrent - Windows x64 Portable (v0.5.1-beta)
==================================================

UNZIP AND GO. No installer, no extra downloads, and nothing left behind when deleted.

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
4. To remove completely: close the app and delete the "AudioTorrent" folder.
   Nothing is written to %APPDATA%, %LOCALAPPDATA%, %TEMP%, or the Registry.

WHERE YOUR DATA IS STORED
-------------------------
Everything writable stays strictly inside: AudioTorrent\data\
  audiotorrent.db   Library, resume positions, history, bookmarks, synced text
  prefs\            Themes, reader settings, cookies, catalog metadata
  torrents\         Downloaded BitTorrent audiobooks
  direct_audio\     Downloaded HDAudiobooks chapters
  readalong_images\ Extracted book illustrations (EPUB / PDF / FB2)
  webview\          Edge WebView2 profile & cookies
  cache\            Temp files & cover cache
  logs\             audiotorrent.log

Pre-bundled Whisper models stay read-only in app\resources\models\ so even
deleting data\ keeps all 3 models ready offline.

KEY FEATURES
------------
- Discover & search AudiobookBay, HDAudiobooks (direct HTTP streaming), and LibriVox.
- Drag and drop .torrent files onto the window (or use Add Magnet / Open .torrent).
- Filter chapters inside any book, and delete individual downloaded files without
  removing the book from your library.
- Read-along text lookup: LibGen -> Z-Library -> WeLib -> Project Gutenberg
  (shows file sizes when available).
- Local book import: EPUB, PDF, FB2, TXT, LRC, SRT (with inline zoomable images).
- All 3 Whisper speech models pre-bundled for offline sync & script generation:
    Fast (tiny.en-q8_0, 44 MB)
    Accurate (base.en-q8_0, 82 MB) - default
    High Accuracy (small.en-q5_1, 190 MB)
- Export generated scripts to .txt, whole-book .txt, or .srt.
- 10 paired Light/Dark themes (Dark Forest, Soft Sage, etc.), Accent, OLED, Contrast.
- Shortcuts: Space = Play/Pause, Left Arrow = -10s, Right Arrow = +30s.

TROUBLESHOOTING
---------------
- Cannot save settings/downloads: move AudioTorrent\ out of C:\Program Files\.
- Verification popup needs Edge WebView2 (built into Windows 10/11). If missing on
  an older PC, use "Open in Browser", download the ebook, and click "Import file".
- Check data\logs\audiotorrent.log for errors.
