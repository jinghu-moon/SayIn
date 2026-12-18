[CmdletBinding(DefaultParameterSetName = 'HostModels')]
param(
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9:._-]+$')][string]$DeviceSerial,
    [Parameter(Mandatory, ParameterSetName = 'HostModels')][string]$ModelsDirectory,
    [Parameter(Mandatory, ParameterSetName = 'DeviceModels')]
    [ValidatePattern('^/storage/emulated/0/(?!Android(?:/|$))(?:[\p{L}\p{N}_. -]+/)*[\p{L}\p{N}_. -]+/?$')]
    [string]$DeviceModelsDirectory,
    [string[]]$Candidate,
    [string]$ApkDirectory,
    [switch]$SkipBuild,
    [switch]$SkipInstall,
    [switch]$SmokeOnly,
    [switch]$Benchmark
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$sdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk'
$adb = Join-Path $sdk 'platform-tools/adb.exe'
$aapt = Join-Path $sdk 'build-tools/37.0.0/aapt2.exe'
$package = 'seeyuer.sayin.imagetest'
$remote = "/sdcard/Android/data/$package/files/refinement-verification"
$resultDirectory = Join-Path $root ('build/refinement/p1/' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
$catalogFile = Join-Path $root 'android/translation/src/main/assets/refinement-artifacts.json'
$catalog = Get-Content -LiteralPath $catalogFile -Raw | ConvertFrom-Json
$corpusFile = Join-Path $root 'android/app/src/androidTest/assets/refinement-quality-corpus.json'
$corpus = @(Get-Content -LiteralPath $corpusFile -Raw | ConvertFrom-Json)
$caseTiers = @{}
foreach ($case in $corpus) {
    if (!$case.id -or $caseTiers.ContainsKey($case.id) -or $case.tier -cnotin @('S', 'T')) {
        throw "Invalid or duplicate refinement case: $($case.id)"
    }
    $caseTiers[$case.id] = $case.tier
}
if ('S' -notin $caseTiers.Values -or 'T' -notin $caseTiers.Values) {
    throw 'The refinement corpus must contain safety and style cases.'
}
$models = @($catalog.models | Where-Object { !$Candidate -or $_.id -in $Candidate })
$unknown = @($Candidate | Where-Object { $_ -and $_ -notin $catalog.models.id })
if ($unknown.Count) { throw "Candidate is absent from the catalog: $($unknown -join ', ')" }
if ($ApkDirectory -and !$SkipBuild) { throw 'Use -SkipBuild when installing preserved APKs.' }
if ($DeviceModelsDirectory -and ($DeviceModelsDirectory -split '/') -match '^\.{1,2}$') {
    throw 'Use an absolute shared-storage path without relative components.'
}

function Invoke-Checked([scriptblock]$Command) {
    & $Command
    if ($LASTEXITCODE -ne 0) { throw "Command failed ($LASTEXITCODE)." }
}

function Save-Summary($Rows) {
    ConvertTo-Json -InputObject @($Rows.ToArray()) -Depth 4 |
        Set-Content -LiteralPath (Join-Path $resultDirectory 'summary.json') -Encoding utf8
}

New-Item -ItemType Directory -Path $resultDirectory | Out-Null
$lease = [System.Threading.Mutex]::new($false, "Local\SayIn-Android-$DeviceSerial")
$acquired = $false
try {
    $acquired = $lease.WaitOne(0)
    if (!$acquired) { throw 'Another SayIn device verification is active.' }
    $activities = (& $adb -s $DeviceSerial shell dumpsys activity) -join "`n"
    if ($LASTEXITCODE -ne 0 -or $activities -match 'mRunningInstrumentation=InstrumentationRecord|Active instrumentation:') {
        throw 'Cannot obtain an idle instrumentation device.'
    }
    if (!$SkipBuild) {
        Invoke-Checked {
            & (Join-Path $PSScriptRoot 'gradle.ps1') '-PsayinVerification=true' '-Psayin.instrumentationBuildType=imageTest' `
                :app:assembleImageTest :app:assembleImageTestAndroidTest
        }
    }
    if (!$SkipInstall) {
        $artifacts = @(
            @{ Path = 'android/app/build/outputs/apk/imageTest/app-imageTest.apk'; Package = $package }
            @{ Path = 'android/app/build/outputs/apk/androidTest/imageTest/app-imageTest-androidTest.apk'; Package = "$package.test" }
        )
        foreach ($artifact in $artifacts) {
            $apk = if ($ApkDirectory) { Join-Path $ApkDirectory (Split-Path $artifact.Path -Leaf) }
                else { Join-Path $root $artifact.Path }
            $badging = (& $aapt dump badging $apk) -join "`n"
            if ($LASTEXITCODE -ne 0 -or $badging -notmatch ("package: name='" + [regex]::Escape($artifact.Package) + "'")) {
                throw 'Refusing to install an APK outside the isolated verification package.'
            }
            Invoke-Checked { & $adb -s $DeviceSerial install -r -t $apk }
            [PSCustomObject]@{ package = $artifact.Package; sha256 = (Get-FileHash -LiteralPath $apk).Hash.ToLowerInvariant() } |
                ConvertTo-Json -Compress |
                Add-Content -LiteralPath (Join-Path $resultDirectory 'apk-hashes.jsonl') -Encoding utf8
        }
    }
    $setup = & $adb -s $DeviceSerial shell am instrument -w -r `
        -e class 'seeyuer.sayin.ui.RefinementNativeInstrumentedTest#createVerificationDirectory' `
        "$package.test/androidx.test.runner.AndroidJUnitRunner"
    $setupExit = $LASTEXITCODE
    $setup | Set-Content -LiteralPath (Join-Path $resultDirectory 'directory.instrumentation.log') -Encoding utf8
    if ($setupExit -ne 0 -or ($setup -join "`n") -notmatch 'OK \(1 test\)') {
        throw 'The verification app could not create its writable model directory.'
    }
    $summary = [System.Collections.Generic.List[object]]::new()
    foreach ($model in $models) {
        $destination = "$remote/$($model.file)"
        $transferred = $false
        $status = 'failed'
        $reason = ''
        $instrumentationPassed = $false
        $qualityCount = 0
        $benchmarkCount = 0
        $unsafe = @()
        $safetyFailures = @()
        $styleFailures = 0
        $styleSamples = 0
        $usable = 0
        Write-Host "Verifying $($model.id)"
        try {
            if ($DeviceModelsDirectory) {
                if ($model.file -notmatch '^[A-Za-z0-9_-][A-Za-z0-9._-]*\.gguf$') {
                    throw 'The model catalog contains an invalid filename.'
                }
                $devicePath = "$($DeviceModelsDirectory.TrimEnd('/'))/$($model.file)"
                & $adb -s $DeviceSerial shell "test -f '$devicePath'"
                if ($LASTEXITCODE -ne 0) {
                    $status = 'missing'
                    throw "Cannot read candidate $($model.file) in the device directory."
                }
            } else {
                $path = Join-Path $ModelsDirectory $model.file
                if (!(Test-Path -LiteralPath $path -PathType Leaf)) {
                    $status = 'missing'
                    throw "Missing candidate $($model.file)."
                }
                if ((Get-Item -LiteralPath $path).Length -ne $model.bytes -or
                    (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant() -ne $model.sha256) {
                    throw 'Host candidate failed size or SHA-256 verification.'
                }
            }
            Invoke-Checked { & $adb -s $DeviceSerial shell rm -f "$remote/report.json" "$remote/report.next.json" }
            $transferred = $true
            if ($DeviceModelsDirectory) {
                Invoke-Checked { & $adb -s $DeviceSerial shell "cp '$devicePath' '$destination'" }
            } else {
                Invoke-Checked { & $adb -s $DeviceSerial push $path $destination }
            }
            $quality = (!$SmokeOnly).ToString().ToLowerInvariant()
            $benchmarkEnabled = $Benchmark.IsPresent.ToString().ToLowerInvariant()
            $output = & $adb -s $DeviceSerial shell am instrument -w -r -e refinementModel $model.id `
                -e refinementQuality $quality `
                -e refinementBenchmark $benchmarkEnabled `
                -e class 'seeyuer.sayin.ui.RefinementNativeInstrumentedTest#evaluateCandidate' `
                -e timeout_msec 7200000 "$package.test/androidx.test.runner.AndroidJUnitRunner"
            $instrumentationExit = $LASTEXITCODE
            $output | Set-Content -LiteralPath (Join-Path $resultDirectory "$($model.id).instrumentation.log") -Encoding utf8
            $instrumentationPassed = $instrumentationExit -eq 0 -and ($output -join "`n") -match 'OK \(1 test\)'
            $reportPath = Join-Path $resultDirectory "$($model.id).json"
            Invoke-Checked { & $adb -s $DeviceSerial pull "$remote/report.json" $reportPath }
            $report = Get-Content -LiteralPath $reportPath -Raw | ConvertFrom-Json
            if ($report.model -ne $model.id -or $report.sha256 -ne $model.sha256) {
                throw 'Candidate report identity does not match the requested run.'
            }
            $quality = @($report.quality | Where-Object { $null -ne $_ })
            $qualityCount = $quality.Count
            $benchmarkCount = $report.performance.requests.Count
            $unsafe = @($quality | Where-Object {
                $_.tier -eq 'S' -and $_.end -eq 'Complete' -and $null -eq $_.guard -and
                    $_.failedAssertions.Count -gt 0
            } | Select-Object -ExpandProperty id -Unique)
            $failed = @($quality | Where-Object {
                $_.end -ne 'Complete' -or $null -ne $_.guard -or $_.failedAssertions.Count -gt 0
            })
            $usable = $qualityCount - $failed.Count
            $safetyFailures = @($failed | Where-Object tier -eq 'S' | Select-Object -ExpandProperty id -Unique)
            $styleFailures = @($failed | Where-Object tier -eq 'T').Count
            $styleSamples = @($quality | Where-Object tier -eq 'T').Count
            if (!$SmokeOnly) {
                $attempts = @{}
                foreach ($row in $quality) {
                    $attempt = "$($row.id)/$($row.trial)"
                    if (!$row.id -or !$caseTiers.ContainsKey($row.id) -or
                        $caseTiers[$row.id] -cne $row.tier -or $row.trial -notin @(1, 2, 3) -or
                        $attempts.ContainsKey($attempt)) {
                        throw "Invalid or duplicate quality result: $attempt."
                    }
                    $attempts[$attempt] = $true
                }
                if ($qualityCount -ne 3 * $caseTiers.Count) {
                    throw "Quality report has $qualityCount of $(3 * $caseTiers.Count) required trials."
                }
                if ($safetyFailures.Count -or $styleFailures -gt 0.05 * $styleSamples) {
                    $status = 'rejected'
                    throw "Quality did not meet the corpus criteria. Safety cases: $($safetyFailures -join ', '). Style failures: $styleFailures/$styleSamples."
                }
            }
            if (!$instrumentationPassed) {
                throw 'Device verification failed. See instrumentation output.'
            }
            if ($Benchmark) {
                $benchmarks = @($report.performance.requests)
                $cold = @($benchmarks | Where-Object cold -eq $true)
                $warm = @($benchmarks | Where-Object cold -eq $false)
                if ($benchmarkCount -ne 93 -or $cold.Count -ne 3 -or
                    @($cold | Where-Object size -ne 'short').Count -or
                    @($warm | Where-Object size -eq 'short').Count -ne 30 -or
                    @($warm | Where-Object size -eq 'medium').Count -ne 30 -or
                    @($warm | Where-Object size -eq 'long').Count -ne 30) {
                    throw 'Candidate performance sample groups do not match the requested run.'
                }
                if (@($benchmarks | Where-Object {
                    $_.end -ne 'Complete' -or $_.visibleMillis -lt 0 -or $_.elapsedMillis -lt $_.visibleMillis
                }).Count) {
                    throw 'Candidate performance samples contain unsuccessful requests or invalid timings.'
                }
            }
            $status = if ($SmokeOnly) { 'smoke-passed' } else { 'automated-checks-passed' }
        } catch {
            $reason = $_.Exception.Message
            Write-Warning "$($model.id): $reason"
        } finally {
            $summary.Add([PSCustomObject]@{
                model = $model.id
                sha256 = $model.sha256
                status = $status
                reason = $reason
                instrumentationPassed = $instrumentationPassed
                qualitySamples = $qualityCount
                usableQualitySamples = $usable
                safetyFailures = $safetyFailures
                styleFailures = $styleFailures
                styleSamples = $styleSamples
                benchmarkSamples = $benchmarkCount
                fidelityFailures = $unsafe
            })
            Save-Summary $summary
            if ($transferred) {
                Invoke-Checked { & $adb -s $DeviceSerial shell rm -f $destination "$remote/report.json" "$remote/report.next.json" }
            }
        }
    }
    Write-Host "Results: $resultDirectory"
    if (@($summary | Where-Object { $_.status -notin @('automated-checks-passed', 'smoke-passed') }).Count) {
        throw 'One or more candidates need investigation.'
    }
} finally {
    if ($acquired) { $lease.ReleaseMutex() }
    $lease.Dispose()
}
