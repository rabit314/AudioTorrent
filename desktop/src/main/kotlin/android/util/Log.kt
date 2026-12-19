package android.util

import com.example.audiotorrent.desktop.DesktopPaths

object Log {
  fun d(tag: String, msg: String): Int {
    DesktopPaths.log("D", tag, msg, null)
    return 0
  }

  fun d(tag: String, msg: String, tr: Throwable?): Int {
    DesktopPaths.log("D", tag, msg, tr)
    return 0
  }

  fun i(tag: String, msg: String): Int {
    DesktopPaths.log("I", tag, msg, null)
    return 0
  }

  fun w(tag: String, msg: String): Int {
    DesktopPaths.log("W", tag, msg, null)
    return 0
  }

  fun w(tag: String, msg: String, tr: Throwable?): Int {
    DesktopPaths.log("W", tag, msg, tr)
    return 0
  }

  fun e(tag: String, msg: String): Int {
    DesktopPaths.log("E", tag, msg, null)
    return 0
  }

  fun e(tag: String, msg: String, tr: Throwable?): Int {
    DesktopPaths.log("E", tag, msg, tr)
    return 0
  }
}
