$ErrorActionPreference = 'Continue'
$env:Path = "C:\Program Files\Git\cmd;C:\Program Files\GitHub CLI;$env:Path"

$gh = "C:\Program Files\GitHub CLI\gh.exe"
$git = "C:\Program Files\Git\cmd\git.exe"
$root = Split-Path -Parent $PSScriptRoot

$projects = @(
    @{ Name = "TroLyAndroid (ASIS)"; Dir = $root; Repo = "thanhsusan/TroLyAndroid" },
    @{ Name = "LichGiaDinhWidget (Android)"; Dir = (Join-Path $root "LichGiaDinhWidget"); Repo = "thanhsusan/LichGiaDinhWidget" },
    @{ Name = "LichGiaDinh-iOS (iPhone)"; Dir = (Join-Path $root "LichGiaDinh-iOS"); Repo = "thanhsusan/LichGiaDinh-iOS" }
)

Write-Host "=== TONG HOP CAC DU AN GITHUB TAI KHOAN thanhsusan ===" -ForegroundColor Cyan
$rows = foreach ($p in $projects) {
    $dirExists = Test-Path $p.Dir
    $isGit = $dirExists -and (Test-Path (Join-Path $p.Dir ".git"))
    $branch = "-"
    $dirty = "-"
    if ($isGit) {
        $branch = (& $git -C $p.Dir branch --show-current 2>$null | Out-String).Trim()
        $changes = @(& $git -C $p.Dir status --porcelain 2>$null)
        $dirty = if ($changes.Count -eq 0) { "Sach" } else { "$($changes.Count) thay doi" }
    }

    $latestRelease = "-"
    try {
        $relJson = & $gh release list --repo $p.Repo --limit 1 --json tagName 2>$null | ConvertFrom-Json
        if ($relJson -and $relJson.Count -gt 0) {
            $latestRelease = $relJson[0].tagName
        } else {
            $latestRelease = "Chua co release"
        }
    } catch {
        $latestRelease = "Chua co repo"
    }

    [pscustomobject]@{
        Project       = $p.Name
        Repository    = $p.Repo
        LocalBranch   = $branch
        WorkingTree   = $dirty
        LatestRelease = $latestRelease
    }
}

$rows | Format-Table -AutoSize
