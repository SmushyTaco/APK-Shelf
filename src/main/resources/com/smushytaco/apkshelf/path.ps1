# Only edit the current account. Preserve unexpanded references, order, type and unrelated entries.
$ErrorActionPreference = 'Stop'
$folder = $env:APK_SHELF_CLI_FOLDER
$remove = $env:APK_SHELF_CLI_ACTION -eq 'remove'
$root = [Microsoft.Win32.Registry]::CurrentUser
$key = $root.OpenSubKey('Environment', $true)
if (!$key) { throw 'Cannot open environment' }
$state = $root.CreateSubKey('Software\SmushyTaco\APKShelf')
try {
    $previous = $key.GetValue('Path', $null, [Microsoft.Win32.RegistryValueOptions]::DoNotExpandEnvironmentNames)
    $kind = if ($null -eq $previous) { [Microsoft.Win32.RegistryValueKind]::ExpandString } else { $key.GetValueKind('Path') }
    $parts = @()
    if ($previous) { $parts = @($previous.Split(';')) }
    $owned = $state.GetValue('PortableCliPath')
    $present = @($parts | Where-Object { $_.TrimEnd('\') -eq $folder })
    if ($remove) {
        if ($owned -cne $folder) { 'unmanaged'; exit 0 }
        if ($present.Count -eq 1 -and $parts -ccontains $folder) {
            $new = @($parts | Where-Object { $_ -cne $folder }) -join ';'
            $key.SetValue('Path', $new, $kind)
        }
        $state.DeleteValue('PortableCliPath', $false)
        'removed'
    } else {
        if ($present.Count -gt 0) { 'present'; exit 0 }
        if ($owned -and $owned -cne $folder) { throw 'Another portable installation owns the command' }
        $key.SetValue('Path', (($parts + $folder) -join ';'), $kind)
        $state.SetValue('PortableCliPath', $folder)
        'added'
    }
} finally {
    $state.Dispose()
    $key.Dispose()
}
