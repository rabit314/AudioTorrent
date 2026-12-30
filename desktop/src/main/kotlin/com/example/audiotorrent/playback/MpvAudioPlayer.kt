package com.example.audiotorrent.playback

import android.util.Log
import com.example.audiotorrent.desktop.DesktopPaths
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.util.Locale

private interface MsvcrtLocale : Library {
  fun setlocale(category: Int, locale: String): String?
}

private interface LibMpv : Library {
  fun mpv_create(): Pointer?
  fun mpv_initialize(ctx: Pointer): Int
  fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int
  fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int
  fun mpv_command(ctx: Pointer, args: Array<String?>): Int
  fun mpv_get_property(ctx: Pointer, name: String, format: Int, data: Pointer): Int
  fun mpv_free(data: Pointer)
  fun mpv_terminate_destroy(ctx: Pointer)
}

/**
 * Portable audio-only playback backend powered by bundled `libmpv-2.dll`.
 * Disables external config/history files (`config=no`) so nothing is written outside `data/`.
 */
class MpvAudioPlayer : AutoCloseable {
  private val lock = Any()
  private var mpv: LibMpv? = null
  private var handle: Pointer? = null
  @Volatile private var initError: String? = null

  val available: Boolean get() = handle != null
  val errorMessage: String? get() = initError

  init {
    runCatching {
      val dll = DesktopPaths.libmpvDll ?: error("Bundled libmpv-2.dll not found in ${DesktopPaths.binDir}.")
      // libmpv requires C numeric locale to parse float strings cleanly on non-US Windows installs.
      runCatching {
        val msvcrt = Native.load("msvcrt", MsvcrtLocale::class.java)
        msvcrt.setlocale(LC_NUMERIC, "C")
      }
      val lib = Native.load(dll.absolutePath, LibMpv::class.java)
      val ctx = lib.mpv_create() ?: error("mpv_create() returned null.")
      lib.mpv_set_option_string(ctx, "config", "no")
      lib.mpv_set_option_string(ctx, "vid", "no")
      lib.mpv_set_option_string(ctx, "vo", "null")
      lib.mpv_set_option_string(ctx, "ao", "wasapi,auto")
      lib.mpv_set_option_string(ctx, "ytdl", "no")
      lib.mpv_set_option_string(ctx, "network-timeout", "30")
      lib.mpv_set_option_string(ctx, "cache", "yes")
      lib.mpv_set_option_string(ctx, "demuxer-max-bytes", "32MiB")
      lib.mpv_set_option_string(ctx, "audio-pitch-correction", "yes")
      val rc = lib.mpv_initialize(ctx)
      check(rc >= 0) { "mpv_initialize() failed with code $rc." }
      mpv = lib
      handle = ctx
      Log.i(TAG, "libmpv initialized strictly portable (config=no)")
    }.onFailure { t ->
      initError = t.message ?: "Audio engine failed to initialize."
      Log.e(TAG, "libmpv init failed", t)
    }
  }

  fun load(source: String, startPositionMs: Long = 0L, startPaused: Boolean = false, headers: Map<String, String> = emptyMap()) {
    synchronized(lock) {
      val lib = mpv ?: error(initError ?: "Audio engine unavailable.")
      val ctx = handle ?: error(initError ?: "Audio engine unavailable.")
      if (headers.isNotEmpty()) {
        val joined = headers.entries.joinToString(",") { "${it.key}: ${it.value}" }
        lib.mpv_set_property_string(ctx, "http-header-fields", joined)
      } else {
        lib.mpv_set_property_string(ctx, "http-header-fields", "")
      }
      lib.mpv_set_property_string(ctx, "start", if (startPositionMs > 0L) String.format(Locale.US, "%.3f", startPositionMs / 1000.0) else "0")
      lib.mpv_set_property_string(ctx, "pause", if (startPaused) "yes" else "no")
      lib.mpv_command(ctx, arrayOf("loadfile", source, "replace", null))
    }
  }

  fun play() = setStringProp("pause", "no")
  fun pause() = setStringProp("pause", "yes")
  fun stop() = command("stop")

  fun seekMs(positionMs: Long) {
    val sec = (positionMs.coerceAtLeast(0L)) / 1000.0
    command("seek", String.format(Locale.US, "%.3f", sec), "absolute")
  }

  fun setSpeed(speed: Float) {
    setStringProp("speed", String.format(Locale.US, "%.2f", speed.coerceIn(0.5f, 3.0f)))
  }

  fun setVolume(volumePercent: Int) {
    setStringProp("volume", volumePercent.coerceIn(0, 150).toString())
  }

  fun setMute(muted: Boolean) {
    setStringProp("mute", if (muted) "yes" else "no")
  }

  fun setVoiceBoost(enabled: Boolean) {
    if (enabled) {
      setStringProp("af", "lavfi=[highpass=f=85,dynaudnorm=f=150:g=11:p=0.92]")
    } else {
      setStringProp("af", "")
    }
  }

  fun snapshot(): MpvSnapshot = synchronized(lock) {
    val lib = mpv ?: return MpvSnapshot()
    val ctx = handle ?: return MpvSnapshot()
    val posSec = getDouble(lib, ctx, "time-pos") ?: 0.0
    val durSec = getDouble(lib, ctx, "duration") ?: 0.0
    val paused = getFlag(lib, ctx, "pause") ?: true
    val idle = getFlag(lib, ctx, "idle-active") ?: true
    val eof = getFlag(lib, ctx, "eof-reached") ?: false
    val coreIdle = getFlag(lib, ctx, "core-idle") ?: false
    val buffering = !idle && !paused && coreIdle && !eof
    MpvSnapshot(
      positionMs = (posSec * 1000.0).toLong().coerceAtLeast(0L),
      durationMs = (durSec * 1000.0).toLong().coerceAtLeast(0L),
      isPlaying = !idle && !paused && !eof,
      isBuffering = buffering,
      isEnded = eof,
      hasMedia = !idle,
    )
  }

  private fun setStringProp(name: String, value: String) {
    synchronized(lock) {
      val lib = mpv ?: return
      val ctx = handle ?: return
      lib.mpv_set_property_string(ctx, name, value)
    }
  }

  private fun command(vararg args: String) {
    synchronized(lock) {
      val lib = mpv ?: return
      val ctx = handle ?: return
      lib.mpv_command(ctx, arrayOf(*args, null))
    }
  }

  private fun getDouble(lib: LibMpv, ctx: Pointer, name: String): Double? {
    val mem = Memory(8)
    val rc = lib.mpv_get_property(ctx, name, MPV_FORMAT_DOUBLE, mem)
    return if (rc >= 0) mem.getDouble(0) else null
  }

  private fun getFlag(lib: LibMpv, ctx: Pointer, name: String): Boolean? {
    val mem = Memory(4)
    val rc = lib.mpv_get_property(ctx, name, MPV_FORMAT_FLAG, mem)
    return if (rc >= 0) mem.getInt(0) != 0 else null
  }

  override fun close() {
    synchronized(lock) {
      val lib = mpv
      val ctx = handle
      mpv = null
      handle = null
      if (lib != null && ctx != null) {
        runCatching { lib.mpv_terminate_destroy(ctx) }
      }
    }
  }

  data class MpvSnapshot(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isEnded: Boolean = false,
    val hasMedia: Boolean = false,
  )

  companion object {
    private const val TAG = "MpvAudioPlayer"
    private const val LC_NUMERIC = 4
    private const val MPV_FORMAT_FLAG = 3
    private const val MPV_FORMAT_DOUBLE = 5
  }
}
