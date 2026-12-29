# Run only the language action in an open package, never the installation sequence.
param([Parameter(Mandatory)][string]$Package)
$ErrorActionPreference = 'Stop'
$base = Join-Path $PSScriptRoot '../../src/main/resources/com/smushytaco/apkshelf/lang'
$installer = New-Object -ComObject WindowsInstaller.Installer
$installer.UILevel = 2
$session = $installer.OpenPackage((Get-Item -LiteralPath $Package).FullName, 0)
function Test-SetupLanguage([string]$Requested, [string]$Expected) {
    $session.Property('SHELF_LANG') = $Requested
    $session.Property('ShelfLanguage') = ''
    $null = $session.DoAction('SelectLanguage')
    $selected = $session.Property('ShelfLanguage')
    if (!$selected -or ($Expected -and $selected -cne $Expected)) {
        throw "Expected $Expected for $Requested, got $selected"
    }
    return $selected
}
$automatic = Test-SetupLanguage '' ''
$catalogs = Get-ChildItem -LiteralPath $base -Filter 'messages*.properties'
foreach ($file in $catalogs) {
    $tag = $file.BaseName.Substring(8).TrimStart('_').Replace('_','-')
    if (!$tag) { $tag = 'en' }
    $null = Test-SetupLanguage $tag $tag
    $count = 0
    foreach ($line in Get-Content -Encoding utf8 -LiteralPath $file.FullName) {
        if ($line -cmatch '^installer\.([a-z])([A-Za-z]+)=(.+)$') {
            $key = 'S' + $Matches[1].ToUpperInvariant() + $Matches[2]
            if ($session.Property($key) -cne $Matches[3]) { throw "Incorrect $key for $tag" }
            $count++
        }
        if ($line -cmatch '^cli\.addPath=(.+)$') {
            $expected = $Matches[1].Replace('{0}', 'apk-shelf').Replace('{1}', 'PATH')
            if ($session.Property('SPath') -cne $expected) { throw "Incorrect PATH label for $tag" }
        }
    }
    if ($count -lt 17) { throw "Incomplete MSI messages for $tag" }
}
$cases = @{ 'fr-CA'='fr'; 'zh-HK'='zh-Hant'; 'zh-CN'='zh-Hans'; 'sr-Latn-RS'='sr-Latn';
    'pt'='pt-PT'; 'prs-AF'='fa-AF'; 'ar-EG'='arz'; 'ku-TR'='kmr'; 'xx-ZZ'='en'
    'ka-GE'='ka'; 'mk-MK'='mk'; 'hy-AM'='hy'; 'hyw-LB'='hyw'; 'am-ET'='am'
    'ti-ER'='ti'; 'ml-IN'='ml'; 'om-ET'='om'; 'sw-KE'='sw'; 'sw-TZ'='sw' }
foreach ($tag in $cases.Keys) { $null = Test-SetupLanguage $tag $cases[$tag] }
Write-Output "Verified $($catalogs.Count) Windows installer locales. Automatic choice was $automatic."
