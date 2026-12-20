# Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
# Run from PowerShell before USB tests. Never print device IDs or restart a shared ADB server.
param([ValidateRange(1, 120)][int]$TimeoutSeconds = 20)

$ErrorActionPreference = 'Stop'
$sdk = $env:ANDROID_HOME
$properties = Join-Path $PSScriptRoot '../local.properties'
if (Test-Path -LiteralPath $properties) {
    $line = Get-Content -LiteralPath $properties | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
    if ($line) { $sdk = ($line -replace '^sdk\.dir=', '') -replace '\\:', ':' -replace '\\\\', '\' }
}
if (-not $sdk) { throw 'Set sdk.dir or ANDROID_HOME.' }
$adb = Join-Path $sdk 'platform-tools/adb.exe'
if (-not (Test-Path -LiteralPath $adb)) { throw 'SDK platform-tools missing.' }

function Test-SunaroUsbShell {
    param([int]$WaitMs)
    $process = [System.Diagnostics.Process]::new()
    try {
        $process.StartInfo.FileName = $adb
        $process.StartInfo.Arguments = '-d shell echo sunaro-ready'
        $process.StartInfo.UseShellExecute = $false
        $process.StartInfo.CreateNoWindow = $true
        $process.StartInfo.RedirectStandardOutput = $true
        $process.StartInfo.RedirectStandardError = $true
        [void]$process.Start()
        $output = $process.StandardOutput.ReadToEndAsync()
        $errors = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit($WaitMs)) {
            # Only stop our short-lived client. Leave the daemon and other clients alone.
            if (-not $process.HasExited) { $process.Kill() }
            return 'timeout'
        }
        if ($process.ExitCode -eq 0 -and $output.Result.Trim() -eq 'sunaro-ready') { return 'ready' }
        switch -Regex ($errors.Result) {
            'more than one' { return 'multiple' }
            'unauthorized' { return 'unauthorized' }
            'offline' { return 'offline' }
            'no devices|no device|not found' { return 'absent' }
            default { return 'unresponsive' }
        }
    } finally { $process.Dispose() }
}

$timer = [Diagnostics.Stopwatch]::StartNew()
$attempts = 0
do {
    $attempts++
    $remaining = [Math]::Max(1, $TimeoutSeconds * 1000 - [int]$timer.ElapsedMilliseconds)
    $state = Test-SunaroUsbShell -WaitMs ([Math]::Min(3000, $remaining))
    if ($state -eq 'ready') {
        Write-Output "USB ADB shell ready after $attempts attempt(s)."
        return
    }
    if ($state -eq 'multiple') { throw 'Multiple USB devices. Select a target explicitly.' }
    $remaining = $TimeoutSeconds * 1000 - [int]$timer.ElapsedMilliseconds
    if ($remaining -gt 0) { Start-Sleep -Milliseconds ([Math]::Min(1500, $remaining)) }
} while ($timer.Elapsed.TotalSeconds -lt $TimeoutSeconds)

$driver = 'unknown'
try {
    $interfaces = @(Get-CimInstance Win32_PnPEntity -Filter "Name LIKE '%ADB%'" -OperationTimeoutSec 3 |
        Where-Object { $_.PNPDeviceID -like 'USB*' })
    $driver = if (!$interfaces.Count) { 'not listed' }
        elseif ($interfaces.ConfigManagerErrorCode -contains 0) { 'present' }
        else { 'driver issue' }
} catch { $driver = 'unknown' }
throw "USB ADB shell unavailable ($state) after $attempts attempts. Windows ADB interface: $driver."
