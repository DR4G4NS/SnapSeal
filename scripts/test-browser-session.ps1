# Install the two isolated debug APKs before running.
# Never start instrumentation in the application used for real browsing.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[A-Za-z0-9_.:-]+$')]
    [string]$Serial,
    [string]$Adb = 'adb'
)
$ErrorActionPreference = 'Stop'
$package = 'org.snapseal.nativeapp.qa'
$runner = "$package.test/androidx.test.runner.AndroidJUnitRunner"
$target = @(& $Adb -s $Serial shell pm list instrumentation $package)
if ($LASTEXITCODE -ne 0 -or "instrumentation:$runner (target=$package)" -notin $target) {
    throw 'Install both isolated debug APKs first. The normal browser must remain running.'
}

# Each phase runs in a different process. Only a reserved offline test site
# is used. The instrumented app never has access to the main app's profile.
foreach ($series in 'cookie', 'cookie-and-storage') {
    $storage = ($series -eq 'cookie-and-storage').ToString().ToLowerInvariant()
    foreach ($phase in 'write', 'read', 'cleared') {
        $argsList = @('-s', $Serial, 'shell', 'am', 'instrument', '-w', '-r',
            '-e', 'class', 'org.snapseal.nativeapp.BrowserSessionDeviceTest#persistentSessionSurvivesProcessRestartAndRespectsSignOut',
            '-e', 'sessionFixture', $phase, '-e', 'includeLocalStorage', $storage, $runner)
        $report = @(& $Adb @argsList)
        if ($LASTEXITCODE -ne 0 -or !($report -match '^INSTRUMENTATION_STATUS_CODE: 0\s*$') -or
            ($report -match '^INSTRUMENTATION_STATUS_CODE: -') -or
            !($report -match '^OK \(1 test\)') -or !($report -match '^INSTRUMENTATION_CODE: -1')) {
            throw "Session test failed for $series at $phase."
        }
        Write-Output "Session test passed for $series at $phase."
    }
}
