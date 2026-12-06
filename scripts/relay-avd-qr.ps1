[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Phone,
    [Parameter(Mandatory)][string]$Wear,
    [string]$PhoneTokens = '645',
    [string]$WatchTokens = $PhoneTokens,
    [switch]$PhoneLan
)
. "$PSScriptRoot/relay-avd-ui.ps1"

AssertAvd $Phone mobile
AssertAvd $Wear wear
$watchEntry = if ($PhoneLan) { '配对局域网手机同步' } else { '从手机导入 Hub' }
$scanEntry = if ($PhoneLan) { '从图片配对手机同步' } else { '从图片识别配对码' }
$submit = if ($PhoneLan) { '配对并启动同步' } else { '发送 Hub 配置' }
$ack = if ($PhoneLan) { '^停止局域网同步$' } else { '^手表已(?:验证|保存) Hub$' }
function AvdWifiAddress($Serial) {
    $address = (Avd $Serial shell 'ip -o -4 addr show wlan0') -join ''
    if ($address -match 'inet\s+([0-9.]+)/') { return $Matches[1] }
    throw 'Connect both fixture AVDs to the shared virtual Wi-Fi'
}
if ((AvdWifiAddress $Phone) -eq (AvdWifiAddress $Wear)) {
    throw 'The two AVDs have the same guest address. Enable the shared emulator Wi-Fi network.'
}

Avd $Phone shell am force-stop $relayPackage
RelayOpen $Phone mobile
$null = RelayAwait $Phone ('^' + [regex]::Escape($PhoneTokens) + '$') 18
RelayNav $Phone '设置'
RelayScrollFind $Phone 'Wear OS' 5
RelayTap $Phone 'Wear OS'
if ((RelayLabels $Phone) -contains '连接手表') {
    RelayTap $Phone '连接手表'
    if ($PhoneLan) {
        RelayTap $Phone '从手机取数'
        RelayScrollFind $Phone '使用局域网同步'
        RelayTap $Phone '使用局域网同步'
    } else {
        RelayTap $Phone '手表自己取数'
    }
}

Avd $Wear shell am force-stop $relayPackage
RelayOpen $Wear wear
if ((RelayLabels $Wear) -contains '手表连接与外圈设置') {
    RelayTap $Wear '手表连接与外圈设置'
    RelayTap $Wear '连接与同步'
}
$labels = RelayLabels $Wear
if ($labels -contains '从手机取数' -or $labels -contains '连接手表') {
    RelayScrollFind $Wear $(if ($PhoneLan) { '从手机取数' } else { '手表自己取数' })
    RelayTap $Wear $(if ($PhoneLan) { '从手机取数' } else { '手表自己取数' })
} else {
    RelayScrollFind $Wear '连接引导'
    RelayTap $Wear '连接引导'
    $path = if ($PhoneLan) { '从手机取数' } else { '手表自己取数' }
    RelayScrollFind $Wear $path
    RelayTap $Wear $path
}
RelayScrollFind $Wear $watchEntry 6

$nonce = [guid]::NewGuid().ToString('N')
$directory = Join-Path $env:TEMP ('tmcomp-avd-qr-' + $nonce)
$null = New-Item -ItemType Directory -Path $directory
$remote = "/sdcard/Download/TMComp-Relay-QR-$nonce.png"
$inputFile = Join-Path $directory 'qr-input.png'
$capture = $null

try {
    RelayTap $Wear $watchEntry
    $null = RelayAwait $Wear '^一次性手表配对码$' 14
    $node = RelayNodes (RelayTree $Wear) '一次性手表配对码' | Select-Object -First 1
    $box = @([regex]::Matches($node.GetAttribute('bounds'), '\d+') | ForEach-Object { [int]$_.Value })
    Avd $Wear emu screenrecord screenshot $directory | Out-Null
    $capture = Get-ChildItem -LiteralPath $directory -Filter '*.png' | Select-Object -First 1

    Add-Type -AssemblyName System.Drawing.Common
    $source = [Drawing.Bitmap]::new($capture.FullName)
    $target = [Drawing.Bitmap]::new(900, 900)
    $canvas = [Drawing.Graphics]::FromImage($target)
    try {
        $rect = [Drawing.Rectangle]::new($box[0], $box[1], ($box[2] - $box[0]), ($box[3] - $box[1]))
        $canvas.Clear([Drawing.Color]::White)
        $canvas.InterpolationMode = [Drawing.Drawing2D.InterpolationMode]::NearestNeighbor
        $canvas.DrawImage($source, [Drawing.Rectangle]::new(110, 110, 680, 680), $rect, [Drawing.GraphicsUnit]::Pixel)
        $target.Save($inputFile, [Drawing.Imaging.ImageFormat]::Png)
    } finally {
        $canvas.Dispose()
        $target.Dispose()
        $source.Dispose()
    }

    Avd $Phone shell mkdir -p /sdcard/Download
    Avd $Phone push $inputFile $remote | Out-Null
    Avd $Phone shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$remote" | Out-Null
    RelayTap $Phone $scanEntry
    $picture = (RelayTree $Phone).SelectNodes('//node[starts-with(@content-desc,"Photo taken on ")]') | Select-Object -First 1
    if (!$picture) { throw 'Expected the synthetic QR in the English AVD photo picker' }
    RelayTapNode $Phone $picture
    $null = RelayAwait $Phone ('^' + [regex]::Escape($submit) + '$') 18
    RelayTap $Phone $submit
    $confirmed = RelayAwait $Phone $ack 30
    $wearLabels = RelayLabels $Wear
    if ($confirmed -eq '手表已保存 Hub' -or ($PhoneLan -and '连接与同步' -in $wearLabels)) {
        if ('刷新手表快照' -in $wearLabels) {
            RelayTap $Wear '刷新手表快照'
        } else {
            RelayScrollFind $Wear '刷新'
            RelayTap $Wear '刷新'
        }
    }
    $null = RelayAwait $Wear ('^' + [regex]::Escape($WatchTokens) + '$') 25
    'PASS QR image import, encrypted transfer and live Wear read'
} finally {
    Avd $Phone shell rm -f $remote | Out-Null
    if ($capture) { Remove-Item -LiteralPath $capture.FullName }
    if (Test-Path -LiteralPath $inputFile) { Remove-Item -LiteralPath $inputFile }
    if (!(Get-ChildItem -LiteralPath $directory -Force)) { Remove-Item -LiteralPath $directory }
}
