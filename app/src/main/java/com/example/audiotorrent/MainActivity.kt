package com.example.audiotorrent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import android.provider.OpenableColumns
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.audiotorrent.data.backup.BackupArchive
import com.example.audiotorrent.theme.AudioTorrentTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    val container = (application as AudioTorrentApp).container

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
      }
    }

    val initialSystemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val initialLight = container.playback.readAlong.readerPreferences.themeAppearance.value.resolvePreset(initialSystemDark).isLight
    enableEdgeToEdge(
      statusBarStyle = if (initialLight) {
        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
      } else {
        SystemBarStyle.dark(Color.TRANSPARENT)
      },
      navigationBarStyle = if (initialLight) {
        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
      } else {
        SystemBarStyle.dark(Color.TRANSPARENT)
      },
    )
    val startInPlayer = intent?.getBooleanExtra("openPlayer", false) ?: false
    setContent {
      val appearance by container.playback.readAlong.readerPreferences.themeAppearance.collectAsStateWithLifecycle()
      val systemDark = isSystemInDarkTheme()
      val activePreset = appearance.resolvePreset(systemDark)
      val isLight = activePreset.isLight
      DisposableEffect(isLight) {
        enableEdgeToEdge(
          statusBarStyle = if (isLight) {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
          } else {
            SystemBarStyle.dark(Color.TRANSPARENT)
          },
          navigationBarStyle = if (isLight) {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
          } else {
            SystemBarStyle.dark(Color.TRANSPARENT)
          },
        )
        WindowCompat.getInsetsController(window, window.decorView).apply {
          isAppearanceLightStatusBars = isLight
          isAppearanceLightNavigationBars = isLight
        }
        onDispose {}
      }
      AudioTorrentTheme(appearance = appearance, systemDark = systemDark) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          MainNavigation(container, startInPlayer = startInPlayer)
        }
      }
    }

    if (savedInstanceState == null) {
      handleIntent(intent)
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIntent(intent)
  }

  private fun handleIntent(intent: Intent?) {
    val container = (application as AudioTorrentApp).container
    when (intent?.action) {
      Intent.ACTION_VIEW -> {
        val uri = intent.data ?: return
        when {
          uri.scheme.equals("magnet", ignoreCase = true) -> {
            lifecycleScope.launch {
              container.engine
                .addMagnet(uri.toString())
                .onSuccess { container.pendingTorrent.value = it }
            }
          }
          intent.type == "application/vnd.audiotorrent.backup" ||
            isBackupUri(uri) -> {
            lifecycleScope.launch {
              container.backupAccess
                .stageIncomingUri(uri, requireExtensionOrMagic = true)
                .onSuccess { container.pendingBackupFile.value = it }
                .onFailure { err ->
                  container.pendingBackupError.value =
                    err.message ?: "Could not open that backup file."
                }
            }
          }
          intent.type == "application/x-bittorrent" ||
            uri.path?.endsWith(".torrent", ignoreCase = true) == true -> {
            lifecycleScope.launch {
              val bytes = withContext(Dispatchers.IO) {
                runCatching {
                  contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }.getOrNull()
              }
              if (bytes != null) {
                container.engine
                  .inspectTorrentBytes(bytes)
                  .onSuccess { container.pendingPreview.value = it }
              }
            }
          }
        }
      }
      Intent.ACTION_SEND -> {
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
        if (text != null && text.startsWith("magnet:", ignoreCase = true)) {
          lifecycleScope.launch {
            container.engine
              .addMagnet(text)
              .onSuccess { container.pendingTorrent.value = it }
          }
        }
      }
    }
  }

  private fun isBackupUri(uri: android.net.Uri): Boolean {
    if (uri.path?.endsWith(BackupArchive.FILE_EXTENSION, ignoreCase = true) == true) return true
    val displayName = runCatching {
      contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
      }
    }.getOrNull()
    return displayName?.endsWith(BackupArchive.FILE_EXTENSION, ignoreCase = true) == true
  }
}
