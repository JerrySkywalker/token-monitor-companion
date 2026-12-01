[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Serial,
    [Parameter(Mandatory)]
    [ValidateSet('phone-welcome', 'phone-overview', 'phone-quotas', 'wear-overview', 'wear-quotas', 'wear-trend')]
    [string]$Scene,
    [Parameter(Mandatory)][switch]$SyntheticFixture
)

. "$PSScriptRoot/relay-avd-ui.ps1"
if (!$SyntheticFixture) { throw 'Use a clean emulator and an official synthetic Relay fixture' }

$kind = if ($Scene.StartsWith('phone-')) { 'mobile' } else { 'wear' }
AssertAvd $Serial $kind
$marker = @{
    'phone-welcome' = '随身查看 AI 用量'
    'phone-overview' = '用量与成本'
    'phone-quotas' = '额度与余额'
    'wear-overview' = '今日用量'
    'wear-quotas' = '额度'
    'wear-trend' = '趋势'
}[$Scene]
$tree = RelayTree $Serial
$labels = $tree.SelectNodes('//node[@package="io.github.jerryskywalker.tmcomp"]/@text') | ForEach-Object Value
if ($marker -notin $labels) { throw "Expected scene $Scene in the foreground" }
if ($labels -match '(?i)https?://|^Hub Secret$|一次性手表配对码') {
    throw 'The current page has a connection form or QR code'
}
$outputDir = Join-Path (Split-Path -Parent $PSScriptRoot) '.local/readme-screenshots'
$null = New-Item -ItemType Directory -Path $outputDir -Force
$destination = Join-Path $outputDir "$Scene.png"
$remote = "/data/local/tmp/tmcomp-readme-$PID.png"
try {
    Avd $Serial shell screencap -p $remote
    Avd $Serial pull $remote $destination | Out-Null
} finally {
    Avd $Serial shell rm -f $remote | Out-Null
}
$destination
