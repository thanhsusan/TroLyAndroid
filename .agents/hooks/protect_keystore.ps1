$ErrorActionPreference = 'Stop'

try {
    $raw = [Console]::In.ReadToEnd()
    if ([string]::IsNullOrWhiteSpace($raw)) {
        Write-Output '{"decision":"allow"}'
        exit 0
    }

    $payload = $raw | ConvertFrom-Json
    $argsJson = if ($payload.toolCall -and $payload.toolCall.args) {
        $payload.toolCall.args | ConvertTo-Json -Depth 10 -Compress
    } else {
        ""
    }

    $sensitive = '(?i)(^|[^a-z0-9_])(keystore(\\\\|\\|/)[^"''\s]*|keystore\.properties|[^"''\s\\\/]+\.(jks|keystore))(\b|["''\s]|$)'
    if ($argsJson -match $sensitive) {
        $resp = @{
            decision = "deny"
            reason   = "Bao ve khoa ky APK: cam truy cap/sua/ghi keystore/, keystore.properties, *.jks hoac *.keystore. Hay dung .\scripts\publish_release.ps1."
        } | ConvertTo-Json -Compress
        Write-Output $resp
        exit 0
    }

    Write-Output '{"decision":"allow"}'
    exit 0
}
catch {
    $resp = @{
        decision = "ask"
        reason   = "Hook protect_keystore loi phan tich payload: $($_.Exception.Message)"
    } | ConvertTo-Json -Compress
    Write-Output $resp
    exit 0
}
