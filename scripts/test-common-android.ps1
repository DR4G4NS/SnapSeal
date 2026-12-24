# Run after installing both isolated debug APKs built with -PdeviceUnitTests=true.
# This script never installs a package, changes device settings or chooses a phone.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[A-Za-z0-9_.:-]+$')]
    [string]$Serial,
    [string]$Adb = 'adb'
)

$ErrorActionPreference = 'Stop'
$namespace = 'org.snapseal.nativeapp'
$package = "$namespace.qa"
$runner = "$package.test/androidx.test.runner.AndroidJUnitRunner"
$target = @(& $Adb -s $Serial shell pm list instrumentation $package)
if ($LASTEXITCODE -ne 0 -or "instrumentation:$runner (target=$package)" -notin $target) {
    throw 'Install the isolated app and its test APK first.'
}
$path = Join-Path $PSScriptRoot '../app/src/test/kotlin/org/snapseal/nativeapp'
# These tests open files under the project directory on the development host.
$exclude = @('SitesReferenceTest', 'UiLanguageTest')
$classes = @(Get-ChildItem -LiteralPath $path -Filter '*Test.kt' |
    Where-Object { $_.BaseName -notin $exclude } |
    Sort-Object BaseName |
    ForEach-Object { "$namespace.$($_.BaseName)" })
if ($classes.Count -eq 0) { throw 'No tests found.' }
$total = 0
# Keep the command shorter than the Windows and ADB argument limits.
for ($i = 0; $i -lt $classes.Count; $i += 55) {
    $batch = @($classes | Select-Object -Skip $i -First 55)
    $report = @(& $Adb -s $Serial shell am instrument -w -r -e class ($batch -join ',') $runner)
    $code = $LASTEXITCODE
    $finished = @($report | Where-Object { $_ -match '^INSTRUMENTATION_STATUS_CODE: 0\s*$' }).Count
    $visited = @($report | Where-Object { $_ -match '^INSTRUMENTATION_STATUS: class=' } |
        ForEach-Object { ($_ -split '=', 2)[1].Trim() } | Sort-Object -Unique)
    $missing = @($batch | Where-Object { $_ -notin $visited })
    if ($code -ne 0 -or $missing.Count -or $finished -lt $batch.Count -or
        ($report -match '^INSTRUMENTATION_STATUS_CODE: -') -or
        !($report -match '^OK \([0-9]+ tests?\)') -or !($report -match '^INSTRUMENTATION_CODE: -1')) {
        $report | Select-String -Pattern 'stack=|\.kt:\d+\)|Error in |Tests run:|INSTRUMENTATION_FAILED|FAILURES'
        if ($missing.Count) { Write-Warning ('Missing classes ' + ($missing -join ', ')) }
        throw "Batch failed starting at $($batch[0])."
    }
    $total += $finished
    Write-Output "Passed $finished tests in $($batch.Count) classes."
}
Write-Output "Android passed $total tests in $($classes.Count) classes."
