# Test-only target in a fresh, non-interactive console. Never record typed text.
param([int]$Seconds = 12)
$ErrorActionPreference = 'Stop'
[Console]::Title = Split-Path -Leaf $PSScriptRoot
$path = Join-Path $PSScriptRoot 'events'
'ready' | Set-Content -LiteralPath $path
$timer = [Diagnostics.Stopwatch]::StartNew()
while ($timer.Elapsed.TotalSeconds -lt $Seconds -and (Test-Path -LiteralPath $path)) {
    if ([Console]::KeyAvailable) {
        $key = [Console]::ReadKey($true)
        $event = if ($key.Key -eq 'U' -and $key.Modifiers -eq 'Control') { 'Ctrl+U' }
            elseif ($key.Key -in 'End','Escape','Enter' -and $key.Modifiers -eq 0) { $key.Key.ToString() }
            else { 'unexpected' }
        $event | Add-Content -LiteralPath $path
    }
    Start-Sleep -Milliseconds 10
}
