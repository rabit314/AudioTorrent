package com.example.audiotorrent.desktop

import org.json.JSONObject
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * Strictly portable path resolver. Every writable file lives inside `<appRoot>/data/`
 * so deleting the unzipped folder completely removes the application and all state.
 */
object DesktopPaths {
  const val APP_VERSION = "0.9.0"
  const val APP_BUILD = 20

  val appRoot: File by lazy { resolveAppRoot() }
  val dataDir: File by lazy { File(appRoot, "data").apply { mkdirs() } }
  val dbFile: File by lazy { File(dataDir, "audiotorrent.db") }
  val prefsDir: File by lazy { File(dataDir, "prefs").apply { mkdirs() } }
  val torrentsDir: File by lazy { File(dataDir, "torrents").apply { mkdirs() } }
  val directAudioDir: File by lazy { File(dataDir, "direct_audio").apply { mkdirs() } }
  val readAlongImagesDir: File by lazy { File(dataDir, "readalong_images").apply { mkdirs() } }
  val userModelsDir: File by lazy { File(dataDir, "models").apply { mkdirs() } }
  val webViewDir: File by lazy { File(dataDir, "webview").apply { mkdirs() } }
  val logsDir: File by lazy { File(dataDir, "logs").apply { mkdirs() } }
  val cacheDir: File by lazy { File(dataDir, "cache").apply { mkdirs() } }
  val tempDir: File by lazy { File(cacheDir, "tmp").apply { mkdirs() } }
  val sqliteTempDir: File by lazy { File(cacheDir, "sqlite").apply { mkdirs() } }
  val jnaTempDir: File by lazy { File(cacheDir, "jna").apply { mkdirs() } }
  val swtTempDir: File by lazy { File(cacheDir, "swt").apply { mkdirs() } }
  val imageCacheDir: File by lazy { File(cacheDir, "images").apply { mkdirs() } }
  val homeDir: File by lazy { File(dataDir, "home").apply { mkdirs() } }
  val magnetTempDir: File by lazy { File(cacheDir, "magnet").apply { mkdirs() } }

  val resourcesDir: File by lazy { resolveResourcesDir() }
  val binDir: File by lazy { resolveBinDir() }
  val whisperDir: File by lazy { File(binDir, "whisper") }
  val bundledModelsDir: File by lazy { resolveModelsDir() }

  val ffmpegExe: File? get() = File(binDir, "ffmpeg.exe").takeIf { it.isFile }
  val libmpvDll: File? get() = File(binDir, "libmpv-2.dll").takeIf { it.isFile }
  val libtorrentDll: File? get() = File(binDir, "libtorrent4j.dll").takeIf { it.isFile }
  val whisperServerExe: File? get() = File(whisperDir, "whisper-server.exe").takeIf { it.isFile }

  private val logLock = Any()
  private val logFile: File by lazy { File(logsDir, "audiotorrent.log") }
  private val tsFormat = DateTimeFormatter.ISO_OFFSET_DATE_TIME
  @Volatile private var initialized = false

  fun initPortableEnvironment() {
    if (initialized) return
    synchronized(this) {
      if (initialized) return
      // Ensure every portable subdirectory exists before libraries initialize.
      listOf(
        dataDir, prefsDir, torrentsDir, directAudioDir, readAlongImagesDir,
        userModelsDir, webViewDir, logsDir, cacheDir, tempDir, sqliteTempDir,
        jnaTempDir, swtTempDir, imageCacheDir, homeDir, magnetTempDir,
      ).forEach { it.mkdirs() }

      // Redirect JVM/native library caches strictly inside data/.
      System.setProperty("user.home", homeDir.absolutePath)
      System.setProperty("java.io.tmpdir", tempDir.absolutePath)
      System.setProperty("org.sqlite.tmpdir", sqliteTempDir.absolutePath)
      System.setProperty("jna.tmpdir", jnaTempDir.absolutePath)
      System.setProperty("swt.library.path", swtTempDir.absolutePath)
      System.setProperty("org.eclipse.swt.browser.DefaultType", "edge")
      System.setProperty("org.eclipse.swt.internal.win32.Edge.userDataFolder", webViewDir.absolutePath)
      System.setProperty("org.eclipse.swt.browser.EdgeArgs", "--no-first-run --disable-background-networking")

      // Configure libtorrent4j native library if present in resources/bin.
      libtorrentDll?.let { dll ->
        System.setProperty("libtorrent4j.jni.path", dll.absolutePath)
      }

      initialized = true
      log("I", "DesktopPaths", "Portable AudioTorrent $APP_VERSION initialized at ${appRoot.absolutePath}", null)
      log("I", "DesktopPaths", "binDir=${binDir.absolutePath} (ffmpeg=${ffmpegExe != null}, libmpv=${libmpvDll != null}, libtorrent=${libtorrentDll != null}, whisper=${whisperServerExe != null})", null)
      log("I", "DesktopPaths", "bundledModelsDir=${bundledModelsDir.absolutePath}", null)
    }
  }

  private fun resolveAppRoot(): File {
    System.getProperty("audiotorrent.home")?.takeIf { it.isNotBlank() }?.let {
      return File(it).canonicalFile
    }
    val jpackagePath = System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() }
    if (jpackagePath != null) {
      val exe = File(jpackagePath)
      if (exe.exists() && exe.parentFile != null) return exe.parentFile.canonicalFile
    }
    val composeRes = System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }
    if (composeRes != null) {
      val resDir = File(composeRes)
      // Packaged layout: AudioTorrent/app/resources -> AudioTorrent/
      if (resDir.name == "resources" && resDir.parentFile?.name == "app" && resDir.parentFile?.parentFile != null) {
        return resDir.parentFile.parentFile.canonicalFile
      }
    }
    // Dev/test fallback inside repo workspace
    return File(System.getProperty("user.dir")).canonicalFile
  }

  private fun resolveResourcesDir(): File {
    System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let {
      val f = File(it)
      if (f.isDirectory) return f.canonicalFile
    }
    val packaged = File(appRoot, "app/resources")
    if (packaged.isDirectory) return packaged.canonicalFile
    return File(appRoot, "desktop/build-inputs").canonicalFile
  }

  private fun resolveBinDir(): File {
    val inResources = File(resourcesDir, "bin")
    if (inResources.isDirectory) return inResources
    val inDev = File(appRoot, "build-inputs/bin")
    if (inDev.isDirectory) return inDev
    return File(appRoot, "desktop/build-inputs/bin")
  }

  private fun resolveModelsDir(): File {
    val inResources = File(resourcesDir, "models")
    if (inResources.isDirectory) return inResources
    val inDev = File(appRoot, "build-inputs/models")
    if (inDev.isDirectory) return inDev
    return File(appRoot, "desktop/build-inputs/models")
  }

  fun log(level: String, tag: String, message: String, error: Throwable?) {
    synchronized(logLock) {
      runCatching {
        if (!logFile.parentFile.exists()) logFile.parentFile.mkdirs()
        // Rotate once past 4 MiB so logs never balloon.
        if (logFile.isFile && logFile.length() > 4L * 1024 * 1024) {
          val old = File(logsDir, "audiotorrent.log.1")
          if (old.exists()) old.delete()
          logFile.renameTo(old)
        }
        val stamp = OffsetDateTime.now().format(tsFormat)
        FileWriter(logFile, true).use { fw ->
          fw.append("$stamp [$level/$tag] $message\n")
          if (error != null) {
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            fw.append(sw.toString()).append('\n')
          }
        }
      }
    }
  }

  fun detectWindowsDarkMode(): Boolean {
    return runCatching {
      val proc = ProcessBuilder(
        "reg", "query",
        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
        "/v", "AppsUseLightTheme",
      ).redirectErrorStream(true).start()
      if (!proc.waitFor(2, TimeUnit.SECONDS)) {
        proc.destroyForcibly()
        return@runCatching false
      }
      val output = proc.inputStream.bufferedReader().readText()
      // 0x0 means Dark mode, 0x1 means Light mode
      Regex("AppsUseLightTheme\\s+REG_DWORD\\s+0x0\\b", RegexOption.IGNORE_CASE).containsMatchIn(output)
    }.getOrDefault(false)
  }
}

/** Tiny thread-safe JSON key-value store strictly inside `data/prefs/<name>.json`. */
class PortableJsonPrefs(name: String) {
  private val file = File(DesktopPaths.prefsDir, "$name.json")
  private val lock = Any()
  private var data: JSONObject = load()

  private fun load(): JSONObject {
    if (!file.isFile) return JSONObject()
    return runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrDefault(JSONObject())
  }

  private fun saveLocked() {
    runCatching {
      file.parentFile?.mkdirs()
      val tmp = File(file.parentFile, "${file.name}.tmp")
      tmp.writeText(data.toString(), Charsets.UTF_8)
      if (file.exists()) file.delete()
      tmp.renameTo(file)
    }
  }

  fun getString(key: String, default: String? = null): String? = synchronized(lock) {
    if (!data.has(key) || data.isNull(key)) default else data.optString(key, default ?: "")
  }

  fun getInt(key: String, default: Int): Int = synchronized(lock) {
    if (!data.has(key) || data.isNull(key)) default else data.optInt(key, default)
  }

  fun getBoolean(key: String, default: Boolean): Boolean = synchronized(lock) {
    if (!data.has(key) || data.isNull(key)) default else data.optBoolean(key, default)
  }

  fun getFloat(key: String, default: Float): Float = synchronized(lock) {
    if (!data.has(key) || data.isNull(key)) default else data.optDouble(key, default.toDouble()).toFloat()
  }

  fun contains(key: String): Boolean = synchronized(lock) {
    data.has(key) && !data.isNull(key)
  }

  fun keys(): Set<String> = synchronized(lock) {
    buildSet {
      val iter = data.keys()
      while (iter.hasNext()) add(iter.next())
    }
  }

  fun edit(block: Editor.() -> Unit) {
    synchronized(lock) {
      Editor(data).block()
      saveLocked()
    }
  }

  class Editor internal constructor(private val obj: JSONObject) {
    fun putString(key: String, value: String?) {
      if (value == null) obj.remove(key) else obj.put(key, value)
    }
    fun putInt(key: String, value: Int) { obj.put(key, value) }
    fun putBoolean(key: String, value: Boolean) { obj.put(key, value) }
    fun putFloat(key: String, value: Float) { obj.put(key, value.toDouble()) }
    fun remove(key: String) { obj.remove(key) }
  }
}
