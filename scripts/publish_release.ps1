param(
    [Parameter(Mandatory = $true)][int]$VersionCode,
    [Parameter(Mandatory = $true)][string]$VersionName,
    [string]$ReleaseNotes = "Cập nhật phiên bản mới $VersionName",
    [switch]$Mandatory
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$env:JAVA_HOME = 'C:\Android\jdk17'
$env:ANDROID_HOME = 'C:\Android\Sdk'
$env:ANDROID_SDK_ROOT = 'C:\Android\Sdk'
$env:Path = "C:\Android\jdk17\bin;C:\Program Files\Git\cmd;C:\Program Files\GitHub CLI;$env:Path"

$gradlew = Join-Path $root "gradlew.bat"
$git = "C:\Program Files\Git\cmd\git.exe"
$gh = "C:\Program Files\GitHub CLI\gh.exe"
$repoSlug = "thanhsusan/TroLyAndroid"

if (-not (Test-Path (Join-Path $root "keystore.properties"))) {
    throw "Thieu keystore.properties! Hay tao keystore/release.jks truoc khi phat hanh APK OTA."
}

Write-Host "=== 1. Cap nhat versionCode=$VersionCode versionName=$VersionName trong app/build.gradle.kts ===" -ForegroundColor Cyan
$gradleFile = Join-Path $root "app\build.gradle.kts"
$content = Get-Content $gradleFile -Raw -Encoding UTF8
$content = $content -replace 'versionCode = \d+', "versionCode = $VersionCode"
$content = $content -replace 'versionName = "[^"]+"', "versionName = `"$VersionName`""
[System.IO.File]::WriteAllText($gradleFile, $content, [System.Text.UTF8Encoding]::new($false))

Write-Host "=== 2. Chay Unit Tests & Build Release APK da ky ===" -ForegroundColor Cyan
& $gradlew testDebugUnitTest :app:assembleRelease --console=plain
if ($LASTEXITCODE -ne 0) { throw "Gradle test/assembleRelease that bai!" }

$releaseApk = Join-Path $root "app\build\outputs\apk\release\app-release.apk"
if (-not (Test-Path $releaseApk)) { throw "Khong tim thay $releaseApk" }

$tag = "v$VersionName"
$apkName = "TroLyAndroid-$tag.apk"
$releasesDir = Join-Path $root "releases"
New-Item -ItemType Directory -Force -Path $releasesDir | Out-Null
$outApk = Join-Path $releasesDir $apkName
Copy-Item $releaseApk $outApk -Force

Write-Host "=== 3. Xac minh chu ky APK ===" -ForegroundColor Cyan
$apksigner = Get-ChildItem "C:\Android\Sdk\build-tools" -Recurse -Filter "apksigner.bat" | Sort-Object FullName -Descending | Select-Object -First 1
if ($apksigner) {
    & $apksigner.FullName verify --print-certs $outApk
    if ($LASTEXITCODE -ne 0) { throw "apksigner verify that bai!" }
}

Write-Host "=== 4. Cap nhat remote/version.json ===" -ForegroundColor Cyan
$versionObj = [ordered]@{
    versionCode  = $VersionCode
    versionName  = $VersionName
    apkUrl       = "https://github.com/$repoSlug/releases/download/$tag/$apkName"
    releaseNotes = $ReleaseNotes
    mandatory    = [bool]$Mandatory
}
$versionJson = $versionObj | ConvertTo-Json -Depth 4
[System.IO.File]::WriteAllText((Join-Path $root "remote\version.json"), $versionJson + "`n", [System.Text.UTF8Encoding]::new($false))

Write-Host "=== 5. Commit & push len GitHub ($repoSlug) ===" -ForegroundColor Cyan
& $git add -A
$pending = & $git status --porcelain
if ($pending) {
    & $git commit -m "Release $tag"
}
& $git push origin main

Write-Host "=== 6. Tao/Cap nhat GitHub Release $tag ===" -ForegroundColor Cyan
$existing = $null
try {
    $existing = & $gh release view $tag --repo $repoSlug --json tagName 2>$null
} catch {
    $existing = $null
}

if ($existing) {
    & $gh release upload $tag $outApk --repo $repoSlug --clobber
    & $gh release edit $tag --repo $repoSlug --title "ASIS Tro Ly $tag" --notes $ReleaseNotes
} else {
    & $gh release create $tag $outApk --repo $repoSlug --title "ASIS Tro Ly $tag" --notes $ReleaseNotes
}

$sizeMB = [math]::Round((Get-Item $outApk).Length / 1MB, 2)
Write-Host "HOAN TAT! Da phat hanh $tag ($sizeMB MB) len https://github.com/$repoSlug/releases/tag/$tag" -ForegroundColor Green
