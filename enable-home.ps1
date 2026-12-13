param([Parameter(Mandatory)][string]$Device)
$ErrorActionPreference = 'Stop'
$service = 'com.newgen.launcher/com.newgen.launcher.HomeOverrideService'

function Read-HomeServices {
    $value = adb -s $Device shell settings get secure enabled_accessibility_services
    if ($LASTEXITCODE -ne 0 -or @($value).Count -ne 1) { throw 'Could not read TV accessibility settings.' }
    $value = $value.Trim()
    if ($value -eq 'null') { return @() }
    if ($value -notmatch '^[a-zA-Z0-9_./:$-]+$') { throw 'Unexpected accessibility settings.' }
    return $value.Split(':') | Where-Object { $_ }
}

$before = @(Read-HomeServices)
if ($before -cnotcontains $service -and $before -cnotcontains 'com.newgen.launcher/.HomeOverrideService') {
    $updated = ($before + $service) -join ':'
    adb -s $Device shell settings put secure enabled_accessibility_services "'$updated'"
    if ($LASTEXITCODE -ne 0) { throw 'Could not enable Home override.' }
}
adb -s $Device shell settings put secure accessibility_enabled 1
if ($LASTEXITCODE -ne 0) { throw 'Could not turn accessibility on.' }
$after = @(Read-HomeServices)
if ($after -cnotcontains $service -and $after -cnotcontains 'com.newgen.launcher/.HomeOverrideService') {
    throw 'Home override was not enabled.'
}
foreach ($item in $before) {
    if ($after -cnotcontains $item) { throw 'Enabled services changed during setup. Check TV accessibility settings.' }
}
Write-Output 'NewGen Home override enabled.'
