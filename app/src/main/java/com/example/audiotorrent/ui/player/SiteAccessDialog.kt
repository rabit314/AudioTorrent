package com.example.audiotorrent.ui.player

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.audiotorrent.data.lyrics.CatalogDownloadBridge
import com.example.audiotorrent.data.lyrics.CatalogHttpHelpers
import com.example.audiotorrent.data.lyrics.LibGenClient
import com.example.audiotorrent.data.lyrics.RandombookClient
import com.example.audiotorrent.data.lyrics.WeLibClient
import com.example.audiotorrent.data.lyrics.ZLibraryClient
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrl

internal enum class SiteAccessDecision {
  STAY_INTERACTIVE,
  AUTO_FINISH_IMMEDIATE,
  AUTO_FINISH_WHEN_STABLE,
}

internal fun evaluateSiteAccessProbe(
  currentUrl: String,
  isDownloadAccess: Boolean,
  inChallenge: Boolean,
  hasPassword: Boolean,
  hasContent: Boolean,
  hasNoResults: Boolean,
  isDetailDownloadPage: Boolean,
  cardCount: Int,
): SiteAccessDecision {
  if (inChallenge || (hasPassword && !hasContent)) return SiteAccessDecision.STAY_INTERACTIVE
  val currentHost = runCatching { currentUrl.toHttpUrl().host }.getOrDefault("")
  val isWeLib = WeLibClient.isAllowedHost(currentHost)
  val isZLib = ZLibraryClient.isAllowedHost(currentHost)
  val isLibGen = LibGenClient.isAllowedHost(currentHost)
  val isRandombook = RandombookClient.isAllowedHost(currentHost)

  // On WeLib detail/slow_download pages, stay interactive so the user can tap Read or Slow download.
  if (isWeLib && (isDownloadAccess || isDetailDownloadPage ||
      currentUrl.contains("/md5/", ignoreCase = true) || currentUrl.contains("_download/", ignoreCase = true))
  ) {
    return SiteAccessDecision.STAY_INTERACTIVE
  }

  // On Z-Library detail/download pages, NEVER auto-close on /dl/ links or footer z-bookcards;
  // stay interactive so the user can sign in, see limits, or tap Download (captured by DownloadListener).
  if (isZLib && (isDownloadAccess ||
      currentUrl.contains("/book/", ignoreCase = true) ||
      currentUrl.contains("/dl/", ignoreCase = true) ||
      currentUrl.contains("/download/", ignoreCase = true))
  ) {
    return SiteAccessDecision.STAY_INTERACTIVE
  }

  // On Randombook detail/download pages, stay interactive so DownloadListener captures /api/file/{id}.
  if (isRandombook && (isDownloadAccess ||
      currentUrl.contains("/book/", ignoreCase = true) ||
      currentUrl.contains("/download/", ignoreCase = true))
  ) {
    return SiteAccessDecision.STAY_INTERACTIVE
  }

  val isSearchUrl = currentUrl.contains("/s/", ignoreCase = true) ||
    currentUrl.contains("/search", ignoreCase = true) ||
    currentUrl.contains("index.php", ignoreCase = true)
  val noResultsOnly = hasNoResults && cardCount == 0 && !hasContent
  val ready = when {
    isWeLib -> isSearchUrl && (hasContent || noResultsOnly)
    isZLib -> !isDownloadAccess && isSearchUrl && (hasContent || noResultsOnly)
    isLibGen -> hasContent || (isSearchUrl && noResultsOnly)
    else -> !isDownloadAccess && (hasContent || (noResultsOnly && isSearchUrl))
  }
  if (!ready) return SiteAccessDecision.STAY_INTERACTIVE
  return if (isSearchUrl) SiteAccessDecision.AUTO_FINISH_WHEN_STABLE else SiteAccessDecision.AUTO_FINISH_IMMEDIATE
}

/**
 * Visible user-interactive in-app browser for solving CAPTCHAs, browser checks,
 * or site logins across Randombook, LibGen, WeLib, and Z-Library.
 * Has no JS bridge and never handles or stores site account credentials.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SiteAccessDialog(
  url: String,
  onDismiss: () -> Unit,
  onReady: (String, String) -> Unit,
  onImportLocalFile: (() -> Unit)? = null,
  isDownloadAccess: Boolean = false,
) {
  val context = LocalContext.current
  var webView by remember { mutableStateOf<WebView?>(null) }
  var loading by remember { mutableStateOf(true) }
  var canGoBack by remember { mutableStateOf(false) }
  var completed by remember { mutableStateOf(false) }
  var disposed by remember { mutableStateOf(false) }
  var probeInFlight by remember { mutableStateOf(false) }
  var autoNavigatedTarget by remember { mutableStateOf(false) }
  var lastProbeSignature by remember { mutableStateOf<String?>(null) }
  var stableProbeHits by remember { mutableIntStateOf(0) }
  val ready by rememberUpdatedState(onReady)

  fun finish(view: WebView, resolvedOverride: String? = null) {
    if (completed || disposed) return
    completed = true
    CookieManager.getInstance().flush()
    view.evaluateJavascript("document.documentElement ? document.documentElement.outerHTML : ''") { value ->
      if (disposed) return@evaluateJavascript
      val html = runCatching {
        val parsed = org.json.JSONArray("[$value]")
        if (parsed.isNull(0)) "" else parsed.getString(0)
      }.getOrDefault("")
      ready(html.take(4 * 1024 * 1024), resolvedOverride ?: view.url ?: url)
    }
  }

  fun probeDom(view: WebView) {
    if (completed || disposed || probeInFlight) return
    val currentUrl = view.url ?: return
    probeInFlight = true
    val currentHost = runCatching { currentUrl.toHttpUrl().host }.getOrDefault("")
    val isWeLib = WeLibClient.isAllowedHost(currentHost)

    val js = """
      JSON.stringify([
        document.title || '',
        Array.from(document.querySelectorAll('input[type=password]')).some(function(el) { return el.offsetParent !== null; }),
        Boolean(document.querySelector('z-bookcard, .resItemBox, .bookRow, a[href*="/dl/"], a[href*="/download/"], #tablelibgen a[href*="ads.php"], a[href*="get.php"], #aarecord-list .book-card a[href*="/md5/"], .book-list .book-card a[href*="/md5/"]')),
        Boolean(/no (books|matches|results)|nothing found/i.test((document.body && document.body.innerText) || '')),
        Boolean(document.querySelector('#md5-panel-downloads, a[href*="/slow_download/"], a[href*="/fast_download/"]')),
        (function() {
          var docs = [document];
          var bf = document.querySelector('iframe#bookIframe');
          try { if (bf && bf.contentDocument) docs.push(bf.contentDocument); } catch (e) {}
          for (var i = 0; i < docs.length; i++) {
            var d = docs[i];
            var f = d.querySelector('iframe#foliate-iframe');
            if (f && f.src) return f.src;
            var a = d.querySelector('a[href*="/fast_view"]');
            if (a && a.href) return a.href;
          }
          if (bf && bf.src && bf.src.indexOf('url=') !== -1) return bf.src;
          return '';
        })(),
        document.querySelectorAll('z-bookcard, .resItemBox, .bookRow, #tablelibgen tbody tr, #aarecord-list .book-card, .book-list .book-card').length
      ])
    """.trimIndent()

    view.evaluateJavascript(js) { raw ->
      probeInFlight = false
      if (completed || disposed) return@evaluateJavascript
      val probe = runCatching {
        val unquoted = org.json.JSONArray("[$raw]")
        if (unquoted.isNull(0)) return@runCatching SiteProbe("", false, false, false, false, "", 0)
        val arr = org.json.JSONArray(unquoted.getString(0))
        SiteProbe(
          title = arr.optString(0, ""),
          hasPassword = arr.optBoolean(1, false),
          hasContent = arr.optBoolean(2, false),
          hasNoResults = arr.optBoolean(3, false),
          isDetailDownloadPage = arr.optBoolean(4, false),
          viewerSrc = arr.optString(5, ""),
          cardCount = arr.optInt(6, 0),
        )
      }.getOrDefault(SiteProbe("", false, false, false, false, "", 0))

      val inChallenge = CatalogHttpHelpers.isChallengeTitle(probe.title)
      loading = inChallenge
      canGoBack = view.canGoBack()
      if (inChallenge || (probe.hasPassword && !probe.hasContent)) {
        lastProbeSignature = null
        stableProbeHits = 0
        return@evaluateJavascript
      }

      // When tapping "Read" on WeLib, intercept the Foliate/fast_view CDN book URL directly into AudioTorrent.
      if (isWeLib && probe.viewerSrc.isNotBlank()) {
        val previewBookUrl = WeLibClient.extractFileUrlFromViewerSrc(probe.viewerSrc)
        if (previewBookUrl != null) {
          CookieManager.getInstance().flush()
          completed = true
          val encoded = CatalogDownloadBridge.encode(
            downloadUrl = previewBookUrl,
            referer = currentUrl,
            userAgent = CatalogHttpHelpers.DEFAULT_USER_AGENT,
          )
          ready(encoded, currentUrl)
          return@evaluateJavascript
        }
      }

      val parsedCurrent = runCatching { currentUrl.toHttpUrl() }.getOrNull()
      val parsedTarget = runCatching { url.toHttpUrl() }.getOrNull()
      if (!autoNavigatedTarget &&
        parsedCurrent != null &&
        parsedTarget != null &&
        parsedTarget.encodedPath.length > 1 &&
        (parsedCurrent.encodedPath == "/" || parsedCurrent.encodedPath.isEmpty()) &&
        !probe.hasContent
      ) {
        autoNavigatedTarget = true
        val redirected = parsedTarget.newBuilder()
          .scheme(parsedCurrent.scheme)
          .host(parsedCurrent.host)
          .build()
          .toString()
        loading = true
        view.loadUrl(redirected)
        return@evaluateJavascript
      }

      val decision = evaluateSiteAccessProbe(
        currentUrl = currentUrl,
        isDownloadAccess = isDownloadAccess,
        inChallenge = inChallenge,
        hasPassword = probe.hasPassword,
        hasContent = probe.hasContent,
        hasNoResults = probe.hasNoResults,
        isDetailDownloadPage = probe.isDetailDownloadPage,
        cardCount = probe.cardCount,
      )
      val noResultsOnly = probe.hasNoResults && probe.cardCount == 0 && !probe.hasContent
      when (decision) {
        SiteAccessDecision.STAY_INTERACTIVE -> {
          lastProbeSignature = null
          stableProbeHits = 0
        }
        SiteAccessDecision.AUTO_FINISH_WHEN_STABLE -> {
          // Wait for two consecutive identical card counts (~900ms) so lazy-loaded cards finish hydrating.
          val sig = "$currentUrl|${probe.cardCount}|$noResultsOnly"
          if (sig == lastProbeSignature) {
            stableProbeHits++
          } else {
            lastProbeSignature = sig
            stableProbeHits = 1
          }
          if (stableProbeHits >= 2) {
            finish(view)
          }
        }
        SiteAccessDecision.AUTO_FINISH_IMMEDIATE -> {
          finish(view)
        }
      }
    }
  }

  LaunchedEffect(webView, completed) {
    val activeView = webView ?: return@LaunchedEffect
    while (!completed) {
      delay(450L)
      probeDom(activeView)
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      disposed = true
      webView?.stopLoading()
      webView?.destroy()
      webView = null
    }
  }

  val dismissAndFlush = {
    runCatching { CookieManager.getInstance().flush() }
    onDismiss()
  }

  Dialog(onDismissRequest = dismissAndFlush, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(Modifier.fillMaxSize()) {
      Column(Modifier.safeDrawingPadding()) {
        Row(
          Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row {
            TextButton(onClick = dismissAndFlush) { Text("Close") }
            if (canGoBack) {
              TextButton(onClick = { webView?.goBack() }) { Text("Back") }
            }
            TextButton(onClick = { loading = true; webView?.reload() }) { Text("Reload") }
          }
          Row {
            TextButton(onClick = {
              val activeUrl = webView?.url ?: url
              runCatching {
                CatalogHttpHelpers.validateHttpsUrl(activeUrl)
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(activeUrl)))
              }
            }) { Text("Browser") }
            if (onImportLocalFile != null) {
              TextButton(onClick = { dismissAndFlush(); onImportLocalFile() }) { Text("Import") }
            }
            TextButton(onClick = { webView?.let { finish(it) } }) { Text("Use page") }
          }
        }
        Text(
          if (isDownloadAccess) {
            "Sign in or complete any check below, then tap Download on the book page."
          } else {
            "Solve any CAPTCHA or browser check below, then wait for results or tap Download."
          },
          Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        AndroidView(modifier = Modifier.fillMaxWidth().weight(1f), factory = { viewContext ->
          WebView(viewContext).apply {
            webView = this
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.userAgentString = CatalogHttpHelpers.DEFAULT_USER_AGENT
            resumeTimers()
            val targetWebView = this
            CookieManager.getInstance().apply {
              setAcceptCookie(true)
              setAcceptThirdPartyCookies(targetWebView, true)
            }
            webChromeClient = object : WebChromeClient() {
              override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (!completed && !disposed && newProgress < 100) loading = true
              }
            }
            setDownloadListener { downloadUrl, userAgent, contentDisposition, mimeType, _ ->
              if (!completed && !disposed && runCatching { CatalogHttpHelpers.validateHttpsUrl(downloadUrl) }.isSuccess) {
                CookieManager.getInstance().flush()
                completed = true
                val referer = webView?.url ?: url
                val encoded = CatalogDownloadBridge.encode(
                  downloadUrl = downloadUrl,
                  referer = referer,
                  userAgent = userAgent.ifBlank { CatalogHttpHelpers.DEFAULT_USER_AGENT },
                  filename = contentDisposition,
                  mimeType = mimeType,
                )
                ready(encoded, referer)
              }
            }
            webViewClient = object : WebViewClient() {
              override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url.toString()
                if (!request.isForMainFrame) {
                  val scheme = request.url.scheme?.lowercase()
                  return scheme !in setOf("https", "about", "data", "blob")
                }
                return runCatching {
                  CatalogHttpHelpers.validateHttpsUrl(target)
                  false
                }.getOrDefault(true)
              }

              override fun onPageFinished(view: WebView, loadedUrl: String) {
                if (disposed) return
                canGoBack = view.canGoBack()
                probeDom(view)
              }
            }
            loadUrl(url)
          }
        })
      }
    }
  }
}

private data class SiteProbe(
  val title: String,
  val hasPassword: Boolean,
  val hasContent: Boolean,
  val hasNoResults: Boolean,
  val isDetailDownloadPage: Boolean = false,
  val viewerSrc: String = "",
  val cardCount: Int = 0,
)
