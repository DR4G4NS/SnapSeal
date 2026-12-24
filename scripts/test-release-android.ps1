# Exercise an already installed single-APK build. Never install, clear data,
# open the vault, record the view hierarchy or press the download control.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[A-Za-z0-9_.:-]+$')]
    [string]$Serial,
    [Parameter(Mandatory = $true)]
    [string]$Apk,
    [string]$Adb = 'adb',
    [switch]$Isolated
)

$ErrorActionPreference = 'Stop'
$namespace = 'org.snapseal.nativeapp'
$package = if ($Isolated) { "$namespace.qa" } else { $namespace }
$component = "$package/$namespace.MainActivity"

function Invoke-SnapSealShell([string]$Command) {
    $rows = @(& $Adb -s $Serial shell $Command)
    if ($LASTEXITCODE -ne 0) { throw 'ADB shell failed.' }
    return $rows
}

function Assert-SnapSealFocused {
    $line = Invoke-SnapSealShell 'dumpsys window displays | grep mCurrentFocus='
    $target = [regex]::Escape($package) + '/(?:org\.snapseal\.nativeapp)?\.MainActivity\b'
    if (($line -join '') -notmatch $target) {
        throw 'SnapSeal is not focused. No further input will be sent.'
    }
}

function Get-SnapSealNodes {
    Assert-SnapSealFocused
    # A noninteractive shell can return just the success banner for /dev/tty.
    # exec-out streams the hierarchy to memory without a shared storage file.
    $data = (& $Adb -s $Serial exec-out uiautomator dump /dev/tty) -join ''
    if ($LASTEXITCODE -ne 0) { throw 'ADB view inspection failed.' }
    $start = $data.IndexOf('<hierarchy')
    $end = $data.LastIndexOf('</hierarchy>')
    if ($start -lt 0 -or $end -lt $start) { throw 'The view hierarchy is unavailable.' }
    [xml]$tree = $data.Substring($start, $end + '</hierarchy>'.Length - $start)
    $nodes = $tree.SelectNodes("//node[@package='$package']")
    if (!$nodes.Count) { throw 'No SnapSeal controls found.' }
    return $nodes
}

function Find-SnapSealNode($Nodes, [string[]]$Names) {
    $match = @($Nodes | Where-Object { $_.text -in $Names -or $_.'content-desc' -in $Names })
    if ($match.Count -ne 1) { throw "Expected one control matching '$($Names[0])'." }
    return $match[0]
}

function Toggle-SnapSealSelection($Nodes, [string[]]$Names) {
    $target = Find-SnapSealNode $Nodes $Names
    if ($target.bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw 'No control bounds.' }
    $x = [int](([int]$Matches[1] + [int]$Matches[3]) / 2)
    $y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
    Assert-SnapSealFocused
    Invoke-SnapSealShell "input tap $x $y" | Out-Null
}

function Assert-SnapSealNavigation {
    $nodes = Get-SnapSealNodes
    foreach ($names in @(@('Reproducir','Play','Reproduzir'), @('Herramientas','Tools','Ferramentas'))) {
        if (!($nodes | Where-Object { $_.text -in $names -or $_.'content-desc' -in $names })) {
            throw 'The navigation bar is unavailable.'
        }
    }
}

$hash = (Get-FileHash -LiteralPath $Apk -Algorithm SHA256).Hash.ToLowerInvariant()
$paths = @(Invoke-SnapSealShell "pm path $package")
if ($paths.Count -ne 1 -or $paths[0].Trim() -notmatch '^package:(/data/app/[A-Za-z0-9_~/.=-]+/base\.apk)$') {
    throw 'Expected a single installed base APK.'
}
$installed = (Invoke-SnapSealShell "sha256sum '$($Matches[1])'") -join ''
if (($installed -split '\s+')[0] -ne $hash) { throw 'Installed APK does not match the local file.' }
Write-Output "SHA256 $hash"
$launch = Invoke-SnapSealShell "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $component"
if (!($launch -match '^Status: ok')) { throw 'Launch failed.' }
$launch | Where-Object { $_ -match '^(LaunchState|TotalTime|WaitTime):' }
Assert-SnapSealNavigation
$links = 'https://example.org/video-1.mp4 https://example.org/video-2.mp4'
$share = Invoke-SnapSealShell "am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT '$links' -n $component"
if (!($share -match '^Status: ok')) { throw 'Sharing failed.' }
$selected = @('Desmarcar todo','Deselect all','Desmarcar tudo')
$empty = @('Seleccionar todo','Select all','Selecionar tudo')
$download = @('Descargar (2)','Download (2)','Baixar (2)')
$list = Get-SnapSealNodes
Find-SnapSealNode $list $download | Out-Null
Toggle-SnapSealSelection $list $selected
$list = Get-SnapSealNodes
Toggle-SnapSealSelection $list $empty
$list = Get-SnapSealNodes
Find-SnapSealNode $list $selected | Out-Null
Find-SnapSealNode $list $download | Out-Null
Assert-SnapSealFocused
Invoke-SnapSealShell 'input keyevent KEYCODE_BACK' | Out-Null
Assert-SnapSealNavigation
Write-Output 'Passed launch, two shared links, deselect, reselect and return.'
