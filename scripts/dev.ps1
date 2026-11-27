param(
    [string]$Device = "",
    [switch]$NoBuild,
    [switch]$Clean,
    [switch]$AutoStart,
    [int]$WaitSec = 6
)

$ErrorActionPreference = 'Continue'
$root = Resolve-Path (Join-Path $PSScriptRoot "..")

$env:JAVA_HOME = 'C:\Android\jdk17'
$env:ANDROID_HOME = 'C:\Android\Sdk'
$env:ANDROID_SDK_ROOT = 'C:\Android\Sdk'
$env:Path = "C:\Android\jdk17\bin;C:\Android\gradle-8.10.2\bin;$env:Path"

Push-Location $root
try {
    # Tu dong phat hien thiet bi neu khong truyen tham so
    if ([string]::IsNullOrWhiteSpace($Device)) {
        $devList = @(adb devices | Where-Object { $_ -match "\s+device$" } | ForEach-Object { ($_ -split "\s+")[0] })
        if ($devList.Count -gt 0) {
            $Device = $devList[0]
            Write-Host "Phat hien thiet bi ADB: $Device" -ForegroundColor Green
        } else {
            $Device = "192.168.110.138:41183"
        }
    }

    Write-Host "=== 1. Kiem tra ADB toi $Device ===" -ForegroundColor Cyan
    if ($Device -match ":\d+$") {
        adb connect $Device 2>&1 | Out-Host
    }
    $state = (adb -s $Device get-state 2>$null | Out-String).Trim()
    if ($state -ne "device") {
        Write-Host "LOI: Khong ket noi duoc voi thiet bi $Device (state='$state')." -ForegroundColor Red
        Write-Host "Huong dan: Kiem tra cap USB hoac bat lai Wireless Debugging tren TCL NXTPAPER 11 Plus." -ForegroundColor Yellow
        exit 1
    }

    if ($Clean) {
        Write-Host "=== Clean project ===" -ForegroundColor Cyan
        & .\gradlew.bat clean --console=plain
        if ($LASTEXITCODE -ne 0) {
            Write-Host "Gradle clean that bai ($LASTEXITCODE)" -ForegroundColor Red
            exit 1
        }
    }

    if (-not $NoBuild) {
        Write-Host "=== 2. Build APK Debug ===" -ForegroundColor Cyan
        & .\gradlew.bat :app:assembleDebug --console=plain
        if ($LASTEXITCODE -ne 0) {
            Write-Host "Build that bai ($LASTEXITCODE)" -ForegroundColor Red
            exit 1
        }
    }

    $apkPath = Join-Path $root "app\build\outputs\apk\debug\app-debug.apk"
    if (-not (Test-Path $apkPath)) {
        Write-Host "LOI: Khong tim thay file APK tai $apkPath" -ForegroundColor Red
        exit 1
    }

    Write-Host "=== 3. Cai dat APK len TCL ===" -ForegroundColor Cyan
    $installOut = adb -s $Device install -r $apkPath 2>&1 | Out-String
    Write-Host $installOut
    if ($LASTEXITCODE -ne 0 -or $installOut -notmatch "Success") {
        Write-Host "Cai dat APK that bai!" -ForegroundColor Red
        exit 1
    }

    Write-Host "=== 4. Xoa log cu & Mo app ===" -ForegroundColor Cyan
    adb -s $Device logcat -c
    if ($AutoStart) {
        adb -s $Device shell am start -n vn.asis.assistant/.MainActivity --ez autostart true 2>&1 | Out-Host
    } else {
        adb -s $Device shell am start -n vn.asis.assistant/.MainActivity 2>&1 | Out-Host
    }

    Start-Sleep -Seconds $WaitSec

    $appPid = (adb -s $Device shell pidof vn.asis.assistant 2>$null | Out-String).Trim()
    Write-Host "PID cua vn.asis.assistant: '$appPid'" -ForegroundColor Cyan

    Write-Host "=== 5. Log ASIS & AndroidRuntime ===" -ForegroundColor Cyan
    $asisAndErr = adb -s $Device logcat -d -v time AndroidRuntime:E ASIS:V *:S 2>&1 | Out-String
    Write-Host $asisAndErr

    if ($appPid) {
        Write-Host "=== 6. 60 dong canh bao/loi gan nhat theo PID $appPid ===" -ForegroundColor Cyan
        $pidLogs = adb -s $Device logcat -d -v time --pid $appPid *:W 2>&1
        $pidLogs | Select-Object -Last 60 | Out-Host
    }

    if ($asisAndErr -match "FATAL EXCEPTION" -and $asisAndErr -match "vn\.asis\.assistant") {
        Write-Host "CANH BAO: Phat hien FATAL EXCEPTION trong vn.asis.assistant!" -ForegroundColor Red
        exit 2
    }

    if (-not $appPid) {
        Write-Host "CANH BAO: App khong con chay sau $WaitSec giay (khong co PID)." -ForegroundColor Red
        exit 3
    }

    Write-Host "Hoan tat build, cai dat va kiem tra khoi dong OK." -ForegroundColor Green
    exit 0
}
finally {
    Pop-Location
}
