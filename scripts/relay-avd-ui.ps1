# Helpers for the v0.8 fixture acceptance. Every device command is scoped to an emulator.
$ErrorActionPreference = 'Stop'
$relayAdb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
$relayPackage = 'io.github.jerryskywalker.tmcomp'

function Avd([string]$Serial) {
    if ($Serial -notmatch '^emulator-[0-9]+$') { throw 'Expected a local emulator serial' }
    & $relayAdb -s $Serial @args
    if ($LASTEXITCODE) {
        # Report the command family only. Shell arguments can contain fixture credentials.
        $operation = @($args | Select-Object -First 2 | Where-Object { $_ -match '^[a-zA-Z_-]{1,30}$' }) -join ' '
        throw "ADB $operation failed on $Serial (exit $LASTEXITCODE)"
    }
}
function AssertAvd([string]$Serial, [ValidateSet('mobile','wear')][string]$Kind) {
    if ((Avd $Serial shell getprop ro.boot.qemu).Trim() -ne '1' -or
        (Avd $Serial shell getprop sys.boot_completed).Trim() -ne '1') { throw 'AVD not ready' }
    $isWear = (Avd $Serial shell getprop ro.product.name) -match 'wear'
    if ($isWear -ne ($Kind -eq 'wear')) { throw "Unexpected AVD type for $Serial" }
}
function RelayOpen($Serial, $Kind) {
    AssertAvd $Serial $Kind
    Avd $Serial shell input keyevent KEYCODE_WAKEUP
    Avd $Serial shell wm dismiss-keyguard
    Avd $Serial shell am start -W -n "$relayPackage/.$Kind.MainActivity" | Out-Null
}
function RelayTree($Serial) {
    $remote = '/data/local/tmp/tmcomp-avd.xml'
    for ($attempt = 1; $attempt -le 4; $attempt++) {
        try {
            Avd $Serial shell "rm -f $remote && uiautomator dump $remote && test -s $remote" 2>$null | Out-Null
            $xml = (Avd $Serial shell cat $remote) -join ''
            return [xml]$xml
        } catch {
            if ($attempt -eq 4) { throw }
            Start-Sleep -Seconds 1
        } finally { Avd $Serial shell rm -f $remote | Out-Null }
    }
}
function RelayLabels($Serial) {
    $tree = RelayTree $Serial
    @($tree.SelectNodes('//node/@text | //node/@content-desc') | ForEach-Object Value | Where-Object { $_ })
}
function RelayNodes($Tree, $Label) {
    $Tree.SelectNodes('//node') | Where-Object {
        $_.GetAttribute('text') -eq $Label -or $_.GetAttribute('content-desc') -eq $Label
    }
}
function RelayTapNode($Serial, $Node) {
    $box = @([regex]::Matches($Node.GetAttribute('bounds'),'\d+') | ForEach-Object { [int]$_.Value })
    if ($box.Count -ne 4 -or $box[3] -le $box[1] -or $box[2] -le $box[0]) { throw 'Label not visible' }
    Avd $Serial shell input tap ([int](($box[0]+$box[2])/2)) ([int](($box[1]+$box[3])/2))
    Start-Sleep -Milliseconds 400
}
function RelayTap($Serial, $Label) {
    $node = RelayNodes (RelayTree $Serial) $Label | Where-Object { $_.GetAttribute('enabled') -ne 'false' } | Select-Object -First 1
    if (!$node) { throw "Missing expected UI label $Label" }
    RelayTapNode $Serial $node
}
function RelayNav($Serial, $Label) {
    $node = RelayNodes (RelayTree $Serial) $Label | Sort-Object -Property @{
        Expression = { [int](([regex]::Matches($_.GetAttribute('bounds'), '\d+'))[3].Value) }
    } -Descending | Select-Object -First 1
    if (!$node) { throw "Missing navigation $Label" }
    RelayTapNode $Serial $node
}
function RelayScroll($Serial, [bool]$Down = $true) {
    $size = (Avd $Serial shell wm size | Select-Object -Last 1)
    if ($size -notmatch '(\d+)x(\d+)') { throw 'Missing AVD viewport' }
    $x = [int]([int]$Matches[1] * .5); $high = [int]([int]$Matches[2] * .27); $low = [int]([int]$Matches[2] * .76)
    if ($Down) { Avd $Serial shell input swipe $x $low $x $high 450 }
    else { Avd $Serial shell input swipe $x $high $x $low 450 }
    Start-Sleep -Milliseconds 400
}
function RelayScrollFind($Serial, $Label, [int]$Max = 6) {
    for ($i = 0; $i -le $Max; $i++) {
        if ((RelayLabels $Serial) -contains $Label) { return }
        if ($i -lt $Max) { RelayScroll $Serial }
    }
    throw "Missing expected scrolling label $Label"
}
function RelayAwait($Serial, $Pattern, [int]$Seconds = 28) {
    $end = (Get-Date).AddSeconds($Seconds)
    do {
        $match = RelayLabels $Serial | Where-Object { $_ -match $Pattern } | Select-Object -First 1
        if ($match) { return $match }
        Start-Sleep -Milliseconds 600
    } while ((Get-Date) -lt $end)
    throw "Expected label $Pattern"
}
function RelayFill($Serial, $Index, $Value) {
    $fields = @((RelayTree $Serial).SelectNodes('//node[@class="android.widget.EditText"]'))
    if ($Index -ge $fields.Length) { throw "Missing input field #$Index" }
    RelayTapNode $Serial $fields[$Index]
    $count = $fields[$Index].GetAttribute('text').Length
    Avd $Serial shell input keyevent KEYCODE_MOVE_END
    if ($count -gt 0) { Avd $Serial shell input keyevent @(@('KEYCODE_DEL') * $count) }
    Avd $Serial shell input text $Value
}
function RelayPhoneForm($Serial, [int]$Port, $Submit, [switch]$Public) {
    RelayFill $Serial 0 "http://10.0.2.2:$Port"
    if (!$Public) {
        if (!$env:TMCOMP_FIXTURE_SECRET) { throw 'Set TMCOMP_FIXTURE_SECRET to the local test value' }
        RelayFill $Serial 1 $env:TMCOMP_FIXTURE_SECRET
    }
    Avd $Serial shell input keyevent KEYCODE_BACK
    RelayTap $Serial $Submit
}
