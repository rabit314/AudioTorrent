# AudioTorrent — Windows x64 Portable (`v0.5.1-beta`)

**Unzip and run. No installer, no downloads, and nothing left behind when you delete the folder.**

Everything AudioTorrent needs is already inside this folder — including the Java runtime, `libtorrent4j`, `libmpv`, `ffmpeg`, `whisper-server`, and **all 3 Whisper English speech models** (`tiny.en-q8_0`, `base.en-q8_0`, and `small.en-q5_1`).

---

## 1. Quick Start

1. **Unzip** the `AudioTorrent\` folder anywhere you can write files — for example:
   - `Desktop\AudioTorrent`
   - `Downloads\AudioTorrent`
   - `D:\Apps\AudioTorrent`
   > **Important:** Do **not** unzip into `C:\Program Files\` or `C:\Program Files (x86)\`, because Windows blocks portable apps from saving their `data\` folder there.
2. **Double-click `AudioTorrent.exe`** inside the `AudioTorrent\` folder.
3. **Windows SmartScreen notice (first run only):** Because this `.exe` is unsigned, Windows may show *"Windows protected your PC"*. Click **More info** → **Run anyway**.
4. **How to uninstall / remove completely:** Close AudioTorrent and **delete the `AudioTorrent\` folder**. Nothing is stored in `%APPDATA%`, `%LOCALAPPDATA%`, `%TEMP%`, or the Windows Registry.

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
    ├── audiotorrent.db     # Library, resume positions, history, bookmarks, synced text
    ├── prefs\              # Theme, reader settings, cookies, catalog metadata
    ├── torrents\           # Downloaded BitTorrent audiobooks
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

### Finding & Playing Audiobooks
- **Discover shelf (Home):** Switch between **AudiobookBay**, **HDAudiobooks** (direct HTTP streaming — no torrent needed), and **LibriVox** (public domain). Click **See All →** to browse that source in Search.
- **Search:** Open **Search** in the left bar to search across one or all 3 audio sources, clear queries with `×`, manage recent searches, load more pages, or bookmark books to **Wishlist**.
- **Add your own:** Click **Add Magnet** or **Open .torrent** — or **drag and drop** a `.torrent` file straight onto the AudioTorrent window.
- **Command-line launch (optional):** `AudioTorrent.exe "magnet:?..."` or `AudioTorrent.exe "C:\path\to\book.torrent"`.
- **Stream vs. Offline:** Open any book to filter chapters (`Filter chapters / files…`), toggle **Natural order / Source order**, click any chapter to stream immediately, click **Get** / **Download all** to save offline inside `data\`, or click the trash icon next to any chapter to delete just that local file without removing the book.

### Player & Keyboard Shortcuts
- **Controls:** Previous/Next chapter, **−10s / +30s**, Play/Pause, scrubbable seek slider, **Speed** (`0.5×–3.0×`, remembered per book), **Boost** (Voice Boost audio normalization), smart auto-rewind after pauses longer than 60 seconds, and timestamped **Bookmarks** with notes.
- **Keyboard Shortcuts:**
  - `Space` — Play / Pause
  - `←` (Left arrow) — Back 10 seconds
  - `→` (Right arrow) — Forward 30 seconds

### Synchronized Read-Along, Book Images & Whisper Scripts
- **Find book text:** Inside the Player, click **Find book text** (or **Replace edition**) to search **LibGen → Z-Library → WeLib → Project Gutenberg**, showing subtle file sizes (`KB/MB/GB`) when available.
- **Import local books:** Click **Import file** (or drag and drop `.epub`, `.pdf`, `.fb2`, `.txt`, `.lrc`, or `.srt` onto the window while a book is open).
- **Embedded book images:** Illustrations inside EPUB, PDF, and FB2 appear inline in the reader. Click any image to open the full-screen viewer with **mouse-wheel zoom**, **click-drag pan**, and **double-click reset**.
- **All 3 Whisper Models Pre-Bundled (offline-ready, no downloads):**
  - **Fast (`tiny.en-q8_0`, 44 MB)** — fastest sync for older PCs or high playback speed.
  - **Accurate (`base.en-q8_0`, 82 MB)** — default balanced choice for desktop CPUs.
  - **High Accuracy (`small.en-q5_1`, 190 MB)** — best punctuation and hard accents on modern PCs.
- **Generate script from audio:** Click **Generate script** if no ebook exists, then export via the Tune (`⚙`) button → **Export .txt**, **Export .srt**, or **Export book**.
- **Sync controls:** Click the status chip (`Synced` / `Syncing…`) to switch speech models, lookahead horizon (**Playhead +1 min**, **Balanced 5m/3m**, **Extended 15m/10m**, **Full track**), text size, Serif/Sans font, or nudge sync offset (`±0.5s`). Long-press any sentence to sync it to the current audio position.
- **Site verification popup:** If LibGen, WeLib, or Z-Library asks you to verify you're human or log in, a built-in Edge WebView2 window opens (saving cookies strictly inside `data\webview\`). Complete the check and click **Use This Page** (or **Download**). If Windows WebView2 Runtime is missing on an older PC, click **Open in Browser** to download manually and import the file.

### Themes
- Click **Theme** in the left bar for **10 paired Light & Dark themes** (default: **Soft Sage** in light mode, **Dark Forest** in dark mode), **System / Light / Dark** mode (reads Windows Dark Mode), **Accent colors**, **Pure Black (OLED)**, and **Text contrast**.

---

## 3. Troubleshooting

- **Settings or downloads won't save:** Make sure the unzipped `AudioTorrent\` folder is in a writable folder (not `C:\Program Files\`).
- **Torrent stays on "Fetching metadata…":** Check that Windows Firewall allows outbound connections for `AudioTorrent.exe` and that the torrent has active peers/seeds.
- **Logs:** Diagnostic logs are stored inside `data\logs\audiotorrent.log`.
- **Legal notice:** AudioTorrent is a general-purpose BitTorrent and HTTP audio client intended for public-domain, Creative Commons, and legally authorized media. Follow copyright laws in your region.
