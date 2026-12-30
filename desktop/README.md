# AudioTorrent — Windows x64 Portable (`v0.9.1`)

**Unzip and run. No installer, no downloads, and nothing left behind when you delete the folder.**

Everything AudioTorrent needs is already inside this folder — including the Java runtime, `libtorrent4j`, `libmpv`, `ffmpeg`, `whisper-server`, and **all 3 Whisper English speech models** (`tiny.en-q8_0`, `base.en-q8_0`, and `small.en-q5_1`). Matches Android **`v0.9.1` (Build 21)** feature parity.

---

## 1. Quick Start

1. **Unzip** the `AudioTorrent\` folder anywhere you can write files — for example:
   - `Desktop\AudioTorrent`
   - `Downloads\AudioTorrent`
   - `D:\Apps\AudioTorrent`
   > **Important:** Do **not** unzip into `C:\Program Files\` or `C:\Program Files (x86)\`, because Windows blocks portable apps from saving their `data\` folder there.
2. **Double-click `AudioTorrent.exe`** inside the `AudioTorrent\` folder.
3. **Windows SmartScreen notice (first run only):** Because this `.exe` is unsigned, Windows may show *"Windows protected your PC"*. Click **More info** → **Run anyway**.
4. **Upgrading from an older portable version:** Copy your existing `data\` folder into the new unzipped `AudioTorrent\` folder before launching — SQLite upgrades automatically (`v10 → v11`).
5. **How to uninstall / remove completely:** Close AudioTorrent and **delete the `AudioTorrent\` folder**. Nothing is stored in `%APPDATA%`, `%LOCALAPPDATA%`, `%TEMP%`, or the Windows Registry.

### What's Inside This Folder

```text
AudioTorrent\
├── AudioTorrent.exe        # Double-click to launch
├── README.txt / README.md  # These instructions
├── app\
│   ├── ...                 # App libraries
│   └── resources\
│       ├── bin\            # ffmpeg, libmpv, libtorrent4j, whisper-server + CPU DLLs
│       └── models\         # All 3 pre-bundled Whisper speech models (~301 MB)
├── runtime\                # Private bundled Java 21 runtime
└── data\                   # Created automatically on first launch (all user data)
    ├── audiotorrent.db     # Library, resume positions, played flags, history, bookmarks, synced text
    ├── prefs\              # Theme, reader settings, cookies, catalog metadata
    ├── torrents\           # Downloaded BitTorrent files
    ├── direct_audio\       # Downloaded HDAudiobooks chapters
    ├── readalong_images\   # Extracted illustrations from EPUB / PDF / FB2
    ├── webview\            # Edge WebView2 profile & cookies
    ├── cache\              # Temporary files & cached cover art
    ├── home\               # Redirected user home directory
    └── logs\               # audiotorrent.log (for troubleshooting)
```

> Tip: To reset your library/settings while keeping all bundled models and binaries, close the app and delete the `data\` folder.

---

## 2. Features & How to Use

### Finding, Previewing & Playing Audiobooks
- **Pre-Add File Preview:** Clicking any audiobook in **Discover**, **Search**, or **Wishlist** — or opening a `.torrent` file / magnet link — opens a file preview dialog first so you can inspect formats, sizes, and bundled files before adding. Magnet metadata is cached so clicking **Add to Library** is instant.
- **Discover shelf (Home):** Switch between **AudiobookBay**, **HDAudiobooks** (direct HTTP streaming — no torrent needed), and **LibriVox** (public domain). Click **See All →** to browse that source in Search.
- **Search:** Open **Search** in the left bar to search across one or all 3 audio sources, clear queries with `×`, manage recent searches, load more pages, or bookmark books to **Wishlist**.
- **Add your own:** Click **Add Magnet** or **Open .torrent** — or **drag and drop** a `.torrent` file straight onto the AudioTorrent window (including non-audio-only torrents).
- **Command-line launch (optional):** `AudioTorrent.exe "magnet:?..."` or `AudioTorrent.exe "C:\path\to\book.torrent"`.
- **Playback Progress, Persistent Sort & Library Order:** **My Audiobooks** automatically keeps the currently playing / most recently played book on top. Chapter rows display a theme-matched proportional playback progress fill and accent bar; clicking an audio row opens the Player paused (preserving play/pause if already loaded), while clicking **Play** starts playback immediately. Toggle **Mark played / Mark unplayed** per track, filter by **All / Unplayed / Played**, persist **Torrent Order** vs **Path / Name** sorting per book (synced with the player queue), default mixed torrents to **Audio**, click **Resume** to jump straight to the next unfinished chapter, or delete individual local files without removing the book.

### Non-Audio Torrent Files & Built-In Viewers (`v0.7.0`)
- **All / Audio / Other filters:** Mixed torrents display images, PDFs, EPUB/FB2 ebooks, text/NFO/CUE/SRT/LRC notes, videos, and archives alongside audio chapters with unified search and per-file downloads.
- **Built-in viewers:**
  - **Images:** Full-screen viewer with mouse-wheel zoom, click-drag pan, and double-click reset.
  - **PDFs:** Native page-by-page PDFBox viewer (including scanned companion maps & booklets) with page jump and zoom.
  - **Text / NFO / CUE / SRT / LRC:** Encoding-safe viewer (UTF-8, UTF-16, CP437 for `.nfo`, Windows-1252) with selectable text.
  - **EPUB / FB2 / TXT.ZIP:** Chapter-by-chapter previewer with inline illustrations and table of contents.
- **Tap to download & auto-open:** Clicking an undownloaded non-audio file starts downloading it and opens it automatically when complete.
- **One-tap Read-Along attach:** Click **Read-Along** on any downloaded companion `.epub`, `.pdf`, `.fb2`, `.txt`, `.lrc`, or `.srt` file inside a torrent to attach it to the audiobook's tracks (with folder-aware scope selection for multi-book omnibuses).
- **External actions:** Open safe non-audio files in your default Windows app, **Reveal in File Explorer**, or **Save copy…** anywhere on disk (direct execution of `.exe`/`.bat`/`.ps1`/`.msi`/`.apk` files is blocked for safety).

### Player, Adaptive Modes & Keyboard Shortcuts
- **3 Player Modes:** Switch seamlessly between **Split** (side-by-side artwork/controls and Read-Along page), **Focus Reader** (distraction-free reading with compact bottom audio strip), and **Cover** (focused artwork and transport view), plus a slide-over **Chapters & Bookmarks** side panel.
- **Controls:** Previous/Next chapter, **−10s / +30s**, Play/Pause, scrubbable seek slider, **Volume & Mute** (persisted up to 150%), **Speed** (`0.5×–3.0×`, remembered per book), **Boost** (Voice Boost audio normalization), smart auto-rewind after pauses longer than 60 seconds, and timestamped **Bookmarks** with one-click quote capture from the active sentence.
- **Focus-Safe Keyboard Shortcuts** (automatically suspended while typing in text fields):
  - `Space` — Play / Pause
  - `←` / `J` — Back 10 seconds
  - `→` / `L` — Forward 30 seconds
  - `↑` / `↓` — Volume +5% / −5%
  - `M` — Mute / Unmute
  - `F` — Toggle Follow narration (in Player)
  - `Ctrl+F` — Search inside the Read-Along book (in Player)
  - `Esc` — Close side panel / exit Focus Reader / navigate back

### Synchronized Read-Along, Book Images & Whisper Scripts
- **Find book text:** Inside the Player, click **Find book text** (or **Replace edition**) to search **Randombook (`randombook.org`, `libgen.pw`, `libgen.xyz`) → LibGen → Z-Library → WeLib → Project Gutenberg**, showing subtle file sizes (`KB/MB/GB`) when available. When direct sources return no editions, clear **Open Z-Library** / **Open WeLib** prompt buttons appear automatically.
- **Import local books:** Click **Import file** (or drag and drop `.epub`, `.pdf`, `.fb2`, `.txt`, `.lrc`, or `.srt` onto the window while a book is open), or attach a bundled torrent book in one click.
- **Embedded book images:** Illustrations inside EPUB, PDF, and FB2 appear inline in the reader. Click any image to open the full-screen viewer with **mouse-wheel zoom**, **click-drag pan**, and **double-click reset**.
- **All 3 Whisper Models Pre-Bundled (offline-ready, no downloads):**
  - **Fast (`tiny.en-q8_0`, 44 MB)** — fastest sync for older PCs or high playback speed.
  - **Accurate (`base.en-q8_0`, 82 MB)** — default balanced choice for desktop CPUs.
  - **High Accuracy (`small.en-q5_1`, 190 MB)** — best punctuation and hard accents on modern PCs.
- **Generate script from audio:** Click **Generate script** if no ebook exists, then export via the Tune (`⚙`) button → **Export .txt**, **Export .srt**, or **Export book**.
- **Follow-Text & Sync Controls:** Read-Along smoothly tracks and centers the active sentence inside long paragraphs; scrolling manually pauses auto-follow and shows a floating **"Follow narration"** pill so you can browse freely and snap back anytime. Click the header pill (`Synced` / `Syncing…`) to switch speech models, lookahead horizon (**Playhead +1 min**, **Balanced 5m/3m**, **Extended 15m/10m**, **Full track**), click the Appearance (`Aa`) button for text size, Serif/Sans font, and column width (**Full / Wide / Medium / Narrow**), use **Book Nav & Search** to jump chapters or search inside the book, or open **Correct Sync** (or right-click any sentence) to align audio to an exact sentence with one-click **Undo**.
- **Site verification popup:** If LibGen, WeLib, or Z-Library asks you to verify you're human or log in, a built-in Edge WebView2 window opens (saving cookies strictly inside `data\webview\`). Complete the check and click **Use This Page** (or **Download**). If Windows WebView2 Runtime is missing on an older PC, click **Open in Browser** to download manually and import the file.

### Themes
- Click **Theme** in the left bar for **10 paired Light & Dark themes** (default: **Soft Sage** in light mode, **Dark Forest** in dark mode), **System / Light / Dark** mode (reads Windows Dark Mode), **Accent colors**, **Pure Black (OLED)**, and **Text contrast**.

---

## 3. Troubleshooting

- **Settings or downloads won't save:** Make sure the unzipped `AudioTorrent\` folder is in a writable folder (not `C:\Program Files\`).
- **Torrent stays on "Fetching metadata…":** Check that Windows Firewall allows outbound connections for `AudioTorrent.exe` and that the torrent has active peers/seeds.
- **Logs:** Diagnostic logs are stored inside `data\logs\audiotorrent.log`.
- **Legal notice:** AudioTorrent is a general-purpose BitTorrent and HTTP audio client intended for public-domain, Creative Commons, and legally authorized media. Follow copyright laws in your region.
