package com.example.audiotorrent.desktop

import android.util.Log
import android.webkit.CookieManager
import com.example.audiotorrent.data.lyrics.CatalogDownloadBridge
import com.example.audiotorrent.data.lyrics.CatalogHttpHelpers
import org.eclipse.swt.SWT
import org.eclipse.swt.browser.Browser
import org.eclipse.swt.browser.LocationAdapter
import org.eclipse.swt.browser.LocationEvent
import org.eclipse.swt.browser.ProgressAdapter
import org.eclipse.swt.browser.ProgressEvent
import org.eclipse.swt.layout.FillLayout
import org.eclipse.swt.layout.GridData
import org.eclipse.swt.layout.GridLayout
import org.eclipse.swt.widgets.Button
import org.eclipse.swt.widgets.Display
import org.eclipse.swt.widgets.Label
import org.eclipse.swt.widgets.Shell
import java.awt.Desktop
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Interactive Edge WebView2 verification popup powered by SWT (profile stored strictly inside `data/webview/`).
 * Falls back cleanly to opening the user's default system browser if WebView2 Runtime is unavailable.
 */
object DesktopSiteAccessDialog {
  private val opened = AtomicBoolean(false)

  fun open(
    url: String,
    title: String = "Site Verification — AudioTorrent",
    isDownloadAccess: Boolean = false,
    onResultHtml: (html: String, finalUrl: String) -> Unit,
    onClosed: () -> Unit = {},
  ) {
    if (!opened.compareAndSet(false, true)) return
    Thread({
      try {
        // Ensure WebView2 keeps its entire profile strictly inside <appRoot>/data/webview/.
        System.setProperty("org.eclipse.swt.browser.DefaultType", "edge")
        System.setProperty("org.eclipse.swt.internal.win32.Edge.userDataFolder", DesktopPaths.webViewDir.absolutePath)
        System.setProperty("org.eclipse.swt.browser.EdgeArgs", "--no-first-run --disable-background-networking")
        val display = Display()
        try {
          val shell = Shell(display)
          shell.text = title
          shell.setSize(1020, 720)
          shell.layout = GridLayout(1, false)

          val bar = org.eclipse.swt.widgets.Composite(shell, SWT.NONE)
          bar.layoutData = GridData(SWT.FILL, SWT.CENTER, true, false)
          bar.layout = GridLayout(4, false)

          val statusLabel = Label(bar, SWT.NONE)
          statusLabel.text = if (isDownloadAccess) {
            "Sign in or complete any check below, then click Download on the book page (or Use This Page)."
          } else {
            "Complete verification if prompted, then click Use This Page or Download."
          }
          statusLabel.layoutData = GridData(SWT.FILL, SWT.CENTER, true, false)

          val browser = try {
            Browser(shell, SWT.EDGE)
          } catch (t: Throwable) {
            Log.w("SiteAccess", "Edge WebView2 unavailable, falling back to system browser: ${t.message}")
            openExternalFallback(url)
            shell.dispose()
            return@Thread
          }
          browser.layoutData = GridData(SWT.FILL, SWT.FILL, true, true)

          val captureBtn = Button(bar, SWT.PUSH)
          captureBtn.text = "Use This Page"
          captureBtn.addListener(SWT.Selection) {
            syncCookiesAndDeliver(browser, onResultHtml)
            shell.close()
          }

          val extBtn = Button(bar, SWT.PUSH)
          extBtn.text = "Open in Browser"
          extBtn.addListener(SWT.Selection) { openExternalFallback(browser.url.ifBlank { url }) }

          val closeBtn = Button(bar, SWT.PUSH)
          closeBtn.text = "Close"
          closeBtn.addListener(SWT.Selection) {
            syncCookies(browser)
            shell.close()
          }

          browser.addLocationListener(object : LocationAdapter() {
            override fun changing(event: LocationEvent) {
              val loc = event.location.orEmpty()
              val lower = loc.lowercase()
              if (lower.contains(".epub") || lower.contains(".pdf") || lower.contains(".fb2") ||
                lower.contains("/get.php") || lower.contains("/dl/") || lower.contains("/api/file/")
              ) {
                syncCookies(browser)
                val html = CatalogDownloadBridge.encode(
                  downloadUrl = loc,
                  referer = browser.url,
                  userAgent = CatalogHttpHelpers.DEFAULT_USER_AGENT,
                )
                event.doit = false
                onResultHtml(html, loc)
                display.asyncExec { if (!shell.isDisposed) shell.close() }
              }
            }
          })

          browser.addProgressListener(object : ProgressAdapter() {
            override fun completed(event: ProgressEvent) {
              val current = browser.url.orEmpty()
              statusLabel.text = "Loaded: ${current.take(80)}"
              syncCookies(browser)
            }
          })

          browser.url = url
          shell.open()
          while (!shell.isDisposed) {
            if (!display.readAndDispatch()) display.sleep()
          }
        } finally {
          display.dispose()
        }
      } catch (t: Throwable) {
        Log.w("SiteAccess", "SiteAccessDialog failed: ${t.message}")
        openExternalFallback(url)
      } finally {
        opened.set(false)
        onClosed()
      }
    }, "SiteAccessWebView").apply { isDaemon = true; start() }
  }

  private fun syncCookies(browser: Browser) {
    runCatching {
      val currentUrl = browser.url.orEmpty()
      if (!currentUrl.startsWith("https://")) return
      val raw = browser.evaluate("return document.cookie;") as? String ?: return
      if (raw.isNotBlank()) {
        CookieManager.getInstance().setCookiesBulk(currentUrl, raw)
      }
    }
  }

  private fun syncCookiesAndDeliver(browser: Browser, onResultHtml: (String, String) -> Unit) {
    runCatching {
      syncCookies(browser)
      val currentUrl = browser.url.orEmpty()
      val html = browser.text.orEmpty()
      if (html.isNotBlank()) onResultHtml(html, currentUrl)
    }
  }

  fun openExternalFallback(url: String) {
    runCatching {
      if (Desktop.isDesktopSupported()) {
        Desktop.getDesktop().browse(URI(url))
      }
    }
  }
}
