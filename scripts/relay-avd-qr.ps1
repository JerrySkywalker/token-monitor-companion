[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Phone,
    [Parameter(Mandatory)][string]$Wear
)
. "$PSScriptRoot/relay-avd-ui.ps1"

AssertAvd $Phone mobile
AssertAvd $Wear wear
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
$null = RelayAwait $Phone '^645$' 18
RelayNav $Phone '设置'
RelayScrollFind $Phone 'Wear OS' 5
RelayTap $Phone 'Wear OS'

Avd $Wear shell am force-stop $relayPackage
RelayOpen $Wear wear
RelayTap $Wear '手表连接与外圈设置'
RelayTap $Wear '连接与同步'
RelayScrollFind $Wear '从手机导入 Hub' 6

$directory = Join-Path $env:TEMP ('tmcomp-avd-qr-' + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $directory
$remote = '/sdcard/Download/TMComp-Relay-QR.png'
$inputFile = Join-Path $directory 'qr-input.png'
$capture = $null

try {
    RelayTap $Wear '从手机导入 Hub'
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
    RelayTap $Phone '从图片识别配对码'
    $picture = (RelayTree $Phone).SelectNodes('//node[starts-with(@content-desc,"Photo taken on ")]') | Select-Object -First 1
    if (!$picture) { throw 'Expected the synthetic QR in the English AVD photo picker' }
    RelayTapNode $Phone $picture
    $null = RelayAwait $Phone '^发送 Hub 配置$' 18
    RelayTap $Phone '发送 Hub 配置'
    $null = RelayAwait $Phone '^手表已验证 Hub$' 26
    $null = RelayAwait $Wear '^645$' 20
    'PASS QR image import, encrypted transfer and live Wear read'
} finally {
    Avd $Phone shell rm -f $remote | Out-Null
    if ($capture) { Remove-Item -LiteralPath $capture.FullName }
    if (Test-Path -LiteralPath $inputFile) { Remove-Item -LiteralPath $inputFile }
    if (!(Get-ChildItem -LiteralPath $directory -Force)) { Remove-Item -LiteralPath $directory }
}
