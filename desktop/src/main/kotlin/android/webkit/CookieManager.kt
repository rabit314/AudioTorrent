package android.webkit

import com.example.audiotorrent.desktop.DesktopPaths
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Portable file-backed CookieManager shim shared between CatalogHttpHelpers (OkHttp)
 * and the Edge WebView2 verification dialog. Writes strictly inside `<appRoot>/data/prefs/cookies.json`.
 */
class CookieManager private constructor() {
  private val lock = Any()
  private val byDomain = ConcurrentHashMap<String, LinkedHashMap<String, String>>()
  private var acceptCookie = true
  private val storeFile: File
    get() = File(DesktopPaths.prefsDir, "cookies.json")

  init {
    loadFromDisk()
  }

  fun setAcceptCookie(accept: Boolean) {
    acceptCookie = accept
  }

  fun getCookie(url: String): String? {
    val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return null
    val collected = LinkedHashMap<String, String>()
    synchronized(lock) {
      byDomain.forEach { (domain, entries) ->
        val cleanDomain = domain.trimStart('.').lowercase(Locale.ROOT)
        if (host == cleanDomain || host.endsWith(".$cleanDomain")) {
          collected.putAll(entries)
        }
      }
    }
    if (collected.isEmpty()) return null
    return collected.entries.joinToString("; ") { "${it.key}=${it.value}" }
  }

  fun setCookie(url: String, value: String) {
    if (!acceptCookie || value.isBlank()) return
    val fallbackHost = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return
    val parts = value.split(';').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) return
    val pair = parts.first()
    val eq = pair.indexOf('=')
    if (eq <= 0) return
    val name = pair.substring(0, eq).trim()
    val cookieVal = pair.substring(eq + 1).trim()
    if (name.isEmpty()) return
    var domain = fallbackHost
    var expired = false
    for (attr in parts.drop(1)) {
      val idx = attr.indexOf('=')
      val k = (if (idx >= 0) attr.substring(0, idx) else attr).trim().lowercase(Locale.ROOT)
      val v = if (idx >= 0) attr.substring(idx + 1).trim() else ""
      when (k) {
        "domain" -> if (v.isNotBlank()) domain = v.trimStart('.').lowercase(Locale.ROOT)
        "max-age" -> if (v.toLongOrNull()?.let { it <= 0L } == true) expired = true
      }
    }
    synchronized(lock) {
      val map = byDomain.getOrPut(domain) { LinkedHashMap() }
      if (expired || cookieVal.isEmpty()) map.remove(name) else map[name] = cookieVal
      if (map.isEmpty()) byDomain.remove(domain)
    }
  }

  fun setCookiesBulk(url: String, rawCookieHeader: String) {
    if (rawCookieHeader.isBlank()) return
    val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return
    synchronized(lock) {
      val map = byDomain.getOrPut(host) { LinkedHashMap() }
      rawCookieHeader.split(';').forEach { entry ->
        val eq = entry.indexOf('=')
        if (eq > 0) {
          val k = entry.substring(0, eq).trim()
          val v = entry.substring(eq + 1).trim()
          if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
        }
      }
    }
    flush()
  }

  fun flush() {
    synchronized(lock) {
      runCatching {
        storeFile.parentFile?.mkdirs()
        val root = JSONObject()
        byDomain.forEach { (domain, map) ->
          val arr = JSONArray()
          map.forEach { (k, v) ->
            arr.put(JSONObject().put("n", k).put("v", v))
          }
          root.put(domain, arr)
        }
        val tmp = File(storeFile.parentFile, "${storeFile.name}.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (storeFile.exists()) storeFile.delete()
        tmp.renameTo(storeFile)
      }
    }
  }

  private fun loadFromDisk() {
    synchronized(lock) {
      if (!storeFile.isFile) return
      runCatching {
        val root = JSONObject(storeFile.readText(Charsets.UTF_8))
        val keys = root.keys()
        while (keys.hasNext()) {
          val domain = keys.next()
          val arr = root.optJSONArray(domain) ?: continue
          val map = LinkedHashMap<String, String>()
          for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val n = obj.optString("n")
            val v = obj.optString("v")
            if (n.isNotEmpty()) map[n] = v
          }
          if (map.isNotEmpty()) byDomain[domain.lowercase(Locale.ROOT)] = map
        }
      }
    }
  }

  companion object {
    @Volatile private var instance: CookieManager? = null

    fun getInstance(): CookieManager =
      instance ?: synchronized(this) {
        instance ?: CookieManager().also { instance = it }
      }
  }
}
