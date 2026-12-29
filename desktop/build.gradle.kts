import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
  kotlin("jvm")
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
  id("org.jetbrains.compose") version "1.10.3"
}

group = "com.example.audiotorrent"
version = "0.9.1"

val appJavaRoot = rootProject.file("app/src/main/java")
val appResRoot = rootProject.file("app/src/main/res")

val excludedAndroidFiles = setOf(
  "com/example/audiotorrent/AudioTorrentApp.kt",
  "com/example/audiotorrent/MainActivity.kt",
  "com/example/audiotorrent/Navigation.kt",
  "com/example/audiotorrent/NavigationKeys.kt",
  "com/example/audiotorrent/data/BookCatalogMetadata.kt",
  "com/example/audiotorrent/data/TorrentDatabase.kt",
  "com/example/audiotorrent/data/backup/AndroidBackupAccess.kt",
  "com/example/audiotorrent/data/lyrics/AudioWindowDecoder.kt",
  "com/example/audiotorrent/data/lyrics/BookImport.kt",
  "com/example/audiotorrent/data/lyrics/PdfTextExtractor.kt",
  "com/example/audiotorrent/data/lyrics/ReadAlongRepository.kt",
  "com/example/audiotorrent/data/lyrics/ReadAlongStore.kt",
  "com/example/audiotorrent/data/lyrics/ReaderPreferences.kt",
  "com/example/audiotorrent/data/lyrics/SpeechModelManager.kt",
  "com/example/audiotorrent/data/lyrics/WhisperEngine.kt",
  "com/example/audiotorrent/direct/DirectAudioEngine.kt",
  "com/example/audiotorrent/direct/HttpRangeMediaDataSource.kt",
  "com/example/audiotorrent/playback/AudioTorrentMediaService.kt",
  "com/example/audiotorrent/playback/PlaybackController.kt",
  "com/example/audiotorrent/torrent/TorrentEngine.kt",
  "com/example/audiotorrent/ui/catalog/AudiobookSearchScreen.kt",
  "com/example/audiotorrent/ui/common/TorrentPreviewSheet.kt",
  "com/example/audiotorrent/ui/history/HistoryScreen.kt",
  "com/example/audiotorrent/ui/library/LibraryScreen.kt",
  "com/example/audiotorrent/ui/main/AboutDialog.kt",
  "com/example/audiotorrent/ui/player/FlowingReader.kt",
  "com/example/audiotorrent/ui/player/LyricsView.kt",
  "com/example/audiotorrent/ui/player/PlayerLayout.kt",
  "com/example/audiotorrent/ui/player/PlayerScreen.kt",
  "com/example/audiotorrent/ui/player/SiteAccessDialog.kt",
  "com/example/audiotorrent/ui/torrent/TorrentFileActions.kt",
  "com/example/audiotorrent/ui/torrent/TorrentFileViewerDialog.kt",
  "com/example/audiotorrent/ui/torrent/TorrentScreen.kt",
)

val excludedSet = excludedAndroidFiles
val androidPathNormalized = appJavaRoot.toPath().toAbsolutePath().normalize()

class ExcludeAndroidSources(
  private val rootPath: java.nio.file.Path,
  private val excluded: Set<String>,
) : org.gradle.api.specs.Spec<FileTreeElement> {
  override fun isSatisfiedBy(element: FileTreeElement): Boolean {
    val filePath = element.file.toPath().toAbsolutePath().normalize()
    return filePath.startsWith(rootPath) &&
      rootPath.relativize(filePath).toString().replace('\\', '/') in excluded
  }
}

// Reuse existing Android pure-Kotlin and Compose sources directly — zero duplicated files.
sourceSets {
  main {
    kotlin {
      srcDir("src/main/kotlin")
      srcDir(appJavaRoot)
      // Exclude ONLY Android-side files; desktop replacements live under src/main/kotlin.
      exclude(ExcludeAndroidSources(androidPathNormalized, excludedSet))
    }
    resources {
      srcDir("src/main/resources")
      srcDir(File(appResRoot, "drawable"))
      include("*.png", "*.txt", "*.md", "audiotorrent_logo.png", "app_logo.png")
    }
  }
  test {
    kotlin {
      srcDir("src/test/kotlin")
    }
  }
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  implementation(compose.desktop.currentOs)
  implementation(compose.material3)
  implementation(compose.materialIconsExtended)

  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
  implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")

  implementation("com.squareup.okhttp3:okhttp:4.12.0")
  implementation("org.jsoup:jsoup:1.18.3")
  implementation("org.json:json:20250517")
  implementation("org.xerial:sqlite-jdbc:3.54.1.0")
  implementation("org.apache.pdfbox:pdfbox:2.0.37")
  implementation("net.java.dev.jna:jna:5.19.1")
  implementation("org.eclipse.platform:org.eclipse.swt.win32.win32.x86_64:3.135.0")

  implementation("org.libtorrent4j:libtorrent4j:2.1.0-35")
  implementation("org.libtorrent4j:libtorrent4j-windows:2.1.0-35")

  testImplementation("junit:junit:4.13.2")
  testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

val nativeBinsDir = layout.projectDirectory.dir("build-inputs/bin")
val bundledModelsDir = layout.projectDirectory.dir("build-inputs/models")
val generatedIconFile = layout.projectDirectory.file("build-inputs/app-icon/audiotorrent.ico")

compose.desktop {
  application {
    mainClass = "com.example.audiotorrent.DesktopMainKt"
    jvmArgs += listOf(
      "-Dfile.encoding=UTF-8",
      "-Dawt.useSystemAAFontSettings=on",
      "-Dswing.aatext=true",
    )
    nativeDistributions {
      targetFormats(TargetFormat.AppImage)
      packageName = "AudioTorrent"
      packageVersion = "0.9.1"
      description = "AudioTorrent — Portable Audiobook Streaming & Read-Along Player"
      vendor = "AudioTorrent"
      modules(
        "java.base",
        "java.desktop",
        "java.logging",
        "java.management",
        "java.naming",
        "java.net.http",
        "java.sql",
        "java.xml",
        "jdk.crypto.ec",
        "jdk.unsupported",
      )
      windows {
        console = false
        if (generatedIconFile.asFile.isFile) {
          iconFile.set(generatedIconFile.asFile)
        }
      }
      appResourcesRootDir.set(layout.projectDirectory.dir("build-inputs/empty-res"))
    }
  }
}

// Keep generated resource staging explicit inside package_portable.ps1 so Gradle doesn't copy 550 MB twice.
tasks.matching { it.name == "prepareAppResources" }.configureEach {
  doFirst {
    layout.projectDirectory.dir("build-inputs/empty-res").asFile.mkdirs()
  }
}
