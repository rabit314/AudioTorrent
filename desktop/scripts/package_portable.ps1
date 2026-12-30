param(
  [string]$Version = "0.9.1",
  [string]$OutZip = "d:\Work\Projects\AudioTorrent\exports\AudioTorrent-v0.9.1-win64-portable.zip",
  [string]$InstallDir = "",
  [switch]$SkipGradleBuild,
  [switch]$SkipZip
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$desktopRoot = Join-Path $repoRoot "desktop"
$binSrc = Join-Path $desktopRoot "build-inputs\bin"
$modelsSrc = Join-Path $desktopRoot "build-inputs\models"
$stageRoot = Join-Path $desktopRoot "dist\stage"
$appOut = Join-Path $stageRoot "AudioTorrent"

if (-not (Test-Path (Join-Path $binSrc "libmpv-2.dll"))) { throw "Missing native binaries in $binSrc" }
if (-not (Test-Path (Join-Path $binSrc "ffmpeg.exe"))) { throw "Missing ffmpeg.exe in $binSrc" }
if (-not (Test-Path (Join-Path $binSrc "whisper\whisper-server.exe"))) { throw "Missing whisper-server.exe in $binSrc\whisper" }

$expectedModels = @(
  @{ Name = "ggml-tiny.en-q8_0.bin"; Size = 43550795; Sha = "5bc2b3860aa151a4c6e7bb095e1fcce7cf12c7b020ca08dcec0c6d018bb7dd94" },
  @{ Name = "ggml-base.en-q8_0.bin"; Size = 81781811; Sha = "a4d4a0768075e13cfd7e19df3ae2dbc4a68d37d36a7dad45e8410c9a34f8c87e" },
  @{ Name = "ggml-small.en-q5_1.bin"; Size = 190098681; Sha = "bfdff4894dcb76bbf647d56263ea2a96645423f1669176f4844a1bf8e478ad30" }
)
foreach ($m in $expectedModels) {
  $p = Join-Path $modelsSrc $m.Name
  if (-not (Test-Path $p)) { throw "Missing Whisper model: $p" }
  $len = (Get-Item $p).Length
  $sha = (Get-FileHash $p -Algorithm SHA256).Hash.ToLowerInvariant()
  if ($len -ne $m.Size -or $sha -ne $m.Sha) {
    throw "Model checksum mismatch for $($m.Name): len=$len sha=$sha"
  }
  Write-Host "Model verified: $($m.Name) ($len bytes)"
}

if (-not $SkipGradleBuild) {
  Write-Host "Building :desktop:createDistributable ..."
  Push-Location $repoRoot
  try {
    & ".\gradlew.bat" ":desktop:createDistributable" "--console=plain" "--no-configuration-cache"
    if ($LASTEXITCODE -ne 0) { throw "Gradle :desktop:createDistributable failed with exit $LASTEXITCODE" }
  } finally {
    Pop-Location
  }
}

$distSource = Join-Path $desktopRoot "build\compose\binaries\main\app\AudioTorrent"
if (-not (Test-Path (Join-Path $distSource "AudioTorrent.exe"))) {
  throw "App image missing at $distSource"
}

Write-Host "Staging portable layout at $appOut ..."
if (Test-Path $stageRoot) { Remove-Item $stageRoot -Recurse -Force }
New-Item -ItemType Directory -Force -Path $stageRoot | Out-Null
Copy-Item -Path $distSource -Destination $appOut -Recurse -Force

$resDir = Join-Path $appOut "app\resources"
New-Item -ItemType Directory -Force -Path (Join-Path $resDir "bin"), (Join-Path $resDir "models") | Out-Null
Copy-Item -Path "$binSrc\*" -Destination (Join-Path $resDir "bin") -Recurse -Force
Copy-Item -Path "$modelsSrc\*.bin" -Destination (Join-Path $resDir "models") -Force
Copy-Item -Path (Join-Path $desktopRoot "README.md") -Destination (Join-Path $appOut "README.md") -Force
Copy-Item -Path (Join-Path $desktopRoot "README.txt") -Destination (Join-Path $appOut "README.txt") -Force

# Update AudioTorrent.cfg with portable JVM options (UTF-8 WITHOUT BOM — jpackage rejects BOM!)
$cfgPath = Join-Path $appOut "app\AudioTorrent.cfg"
if (Test-Path $cfgPath) {
  $cfg = [System.IO.File]::ReadAllText($cfgPath).TrimStart([char]0xFEFF)
  if ($cfg -notmatch 'org\.eclipse\.swt\.browser\.DefaultType') {
    $cfg = $cfg.TrimEnd() + "`r`njava-options=-Dorg.eclipse.swt.browser.DefaultType=edge`r`n"
    [System.IO.File]::WriteAllText($cfgPath, $cfg, (New-Object System.Text.UTF8Encoding($false)))
  }
}

# Clean any stray data/ before smoke test, then run portable smoke test
$dataDir = Join-Path $appOut "data"
if (Test-Path $dataDir) { Remove-Item $dataDir -Recurse -Force }

Write-Host "Running portable smoke test (-Daudiotorrent.smokeExit=true) ..."
$exe = Join-Path $appOut "AudioTorrent.exe"
$env:JAVA_TOOL_OPTIONS = "-Daudiotorrent.smokeExit=true"
try {
  $p = Start-Process -FilePath $exe -WorkingDirectory $appOut -PassThru -Wait
  if ($p.ExitCode -ne 0) {
    throw "Smoke test exited with code $($p.ExitCode)"
  }
} finally {
  Remove-Item Env:\JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
}

$logFile = Join-Path $dataDir "logs\audiotorrent.log"
$dbFile = Join-Path $dataDir "audiotorrent.db"
if (-not (Test-Path $logFile)) { throw "Smoke test did not create portable log at $logFile" }
if (-not (Test-Path $dbFile)) { throw "Smoke test did not create portable DB at $dbFile" }
$logContent = Get-Content $logFile -Raw
if ($logContent -notmatch "SmokeTest") {
  Write-Host $logContent
  throw "Smoke test log missing completion marker!"
}
Write-Host "=== SMOKE TEST LOG ==="
Get-Content $logFile | Select-Object -First 30

# Remove test-generated data\ so the shipped build starts completely clean!
Remove-Item $dataDir -Recurse -Force

if (-not [string]::IsNullOrWhiteSpace($InstallDir)) {
  $targetDir = [System.IO.Path]::GetFullPath($InstallDir)
  Write-Host "Deploying in-place to $targetDir (preserving data\) ..."

  # Refuse to overwrite if AudioTorrent.exe is currently running from $targetDir
  $runningInTarget = Get-Process -Name "AudioTorrent" -ErrorAction SilentlyContinue | Where-Object {
    $p = $null
    try { $p = $_.Path } catch { $p = $null }
    $p -and $p.StartsWith($targetDir, [System.StringComparison]::OrdinalIgnoreCase)
  }
  if ($runningInTarget) {
    throw "AudioTorrent.exe is currently running from $targetDir (PID: $(($runningInTarget.Id) -join ', ')). Close it before updating."
  }

  $targetDataDir = Join-Path $targetDir "data"
  $targetDbPath = Join-Path $targetDataDir "audiotorrent.db"
  $hadDataDir = Test-Path $targetDataDir
  $dbBefore = if (Test-Path $targetDbPath) { Get-Item $targetDbPath } else { $null }

  New-Item -ItemType Directory -Force -Path $targetDir | Out-Null

  # Replace ONLY application runtime & executable files; NEVER touch data\
  foreach ($dirName in @("app", "runtime")) {
    $destSub = Join-Path $targetDir $dirName
    if (Test-Path $destSub) { Remove-Item $destSub -Recurse -Force }
    Copy-Item -Path (Join-Path $appOut $dirName) -Destination $destSub -Recurse -Force
  }
  foreach ($fileName in @("AudioTorrent.exe", "README.md", "README.txt")) {
    $srcFile = Join-Path $appOut $fileName
    if (Test-Path $srcFile) {
      Copy-Item -Path $srcFile -Destination (Join-Path $targetDir $fileName) -Force
    }
  }

  if ($hadDataDir -and -not (Test-Path $targetDataDir)) {
    throw "SAFETY FAILURE: $targetDataDir disappeared during deployment!"
  }
  if ($null -ne $dbBefore) {
    if (-not (Test-Path $targetDbPath)) {
      throw "SAFETY FAILURE: $targetDbPath missing after deployment!"
    }
    $dbAfter = Get-Item $targetDbPath
    if ($dbAfter.Length -ne $dbBefore.Length -or $dbAfter.LastWriteTimeUtc -ne $dbBefore.LastWriteTimeUtc) {
      throw "SAFETY FAILURE: $targetDbPath was modified during deployment!"
    }
    Write-Host "Verified preserved data\audiotorrent.db ($($dbAfter.Length) bytes, unchanged)."
  }
  Write-Host "========================================"
  Write-Host "DEPLOYED IN-PLACE: $targetDir"
  Write-Host "========================================"
}

if (-not $SkipZip) {
  Write-Host "Creating portable zip archive: $OutZip ..."
  $outParent = Split-Path $OutZip -Parent
  New-Item -ItemType Directory -Force -Path $outParent | Out-Null
  if (Test-Path $OutZip) { Remove-Item $OutZip -Force }

  python -c "
import zipfile
from pathlib import Path
src = Path(r'$stageRoot')
out = Path(r'$OutZip')
with zipfile.ZipFile(out, 'w', compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
    for p in sorted(src.rglob('*')):
        if p.is_file():
            zf.write(p, p.relative_to(src).as_posix())
"
  if ($LASTEXITCODE -ne 0) { throw "Failed creating zip archive" }

  $zipItem = Get-Item $OutZip
  $zipSha = (Get-FileHash $OutZip -Algorithm SHA256).Hash.ToUpperInvariant()
  Write-Host "========================================"
  Write-Host "PACKAGED: $($zipItem.FullName)"
  Write-Host "SIZE_BYTES: $($zipItem.Length)"
  Write-Host "SIZE_MIB: $([math]::Round($zipItem.Length / 1MB, 2))"
  Write-Host "SHA256: $zipSha"
  Write-Host "========================================"
} else {
  Write-Host "Skipped zip creation (-SkipZip). Staged app image at: $appOut"
}
