[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Phone,
    [Parameter(Mandatory)][string]$Wear,
    [ValidateRange(1024,65535)][int]$BridgePort = 18792,
    [ValidateRange(1024,65535)][int]$NodePort = 18780,
    [string]$Version = "0.13.0",
    [switch]$UseStudioBridge,
    [switch]$Baseline,
    [switch]$BackgroundOnly,
    [ValidateRange(0, 120)][int]$FaultHoldSeconds = 0,
    [switch]$ResetBridgeAtCut,
    [switch]$NotifyEmulatorRestored
)

. "$PSScriptRoot/relay-avd-ui.ps1"
AssertAvd $Phone mobile
AssertAvd $Wear wear
if (!$env:TMCOMP_FIXTURE_SECRET) { throw 'Set the local synthetic Relay fixture Secret' }
if ($UseStudioBridge) { $BridgePort = 5601 }
if (($BridgePort -eq 5601 -and !$UseStudioBridge) -or $BridgePort -eq $NodePort) { throw 'Invalid bridge port' }
if ($ResetBridgeAtCut -and ($UseStudioBridge -or $NotifyEmulatorRestored)) {
    throw 'A reset at cut requires the isolated loopback bridge and passive recovery'
}
if ((Avd $Wear shell su 0 id -u).Trim() -ne '0') { throw 'The Wear test AVD must support su 0' }
$expectedVersion = if ($Baseline) { '0.11.0' } else { $Version }
foreach ($serial in $Phone, $Wear) {
    if (!(Avd $serial shell dumpsys package $relayPackage | Select-String ('^\s*versionName=' + [regex]::Escape($expectedVersion) + '$'))) {
        throw "Expected version $expectedVersion on the selected test pair"
    }
}

function PairStatus($Serial) {
    $raw = (& $relayAdb -s $Serial shell timeout 6s am broadcast -a com.google.android.gms.wearable.EMULATOR `
        --es operation get-pairing-status 2>$null) -join "`n"
    if ($LASTEXITCODE) { return @{ Local = ''; Peers = @() } }
    $local = [regex]::Match($raw, 'Local:\[([a-zA-Z0-9_.-]{1,64})\]').Groups[1].Value
    $peers = @([regex]::Matches($raw, 'Peer:\[([^,\]]+),true,true\]') | ForEach-Object { $_.Groups[1].Value })
    @{ Local = $local; Peers = $peers }
}

function AwaitPair([bool]$Connected, [int]$Seconds = 60) {
    $until = (Get-Date).AddSeconds($Seconds)
    do {
        $p = PairStatus $Phone
        $w = PairStatus $Wear
        $pLive = if ($p.Local -and $w.Local) { $w.Local -in $p.Peers }
        $wLive = if ($p.Local -and $w.Local) { $p.Local -in $w.Peers }
        if ($null -ne $pLive -and $null -ne $wLive -and $Connected -eq $pLive -and $Connected -eq $wLive) { return }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $until)
    throw "Peer visibility expected connected=$Connected (phone=$pLive, watch=$wLive)"
}

function WatchRule($Family, $Action, $Rule, $Chain = 'OUTPUT') {
    $position = if ($Action -eq '-I') { @('1') } else { @() }
    Avd $Wear shell su 0 $Family -w 4 $Action $Chain @position @Rule
}

function Publish-Usage([long]$Tokens) {
    $now = [DateTime]::UtcNow
    $period = @{ totalTokens = $Tokens; costUsd = 0.1; clients = @{ codex = $Tokens } }
    $body = @{
        deviceId = 'fixture-system-sync'; hostname = 'Fixture sync'; updatedAt = $now.ToString('o')
        syncUploadIntervalMs = 60000; today = $period; month = $period
        periodWindows = @{ timeZone = 'UTC'; today = @{ key = $now.ToString('yyyy-MM-dd')
            endsAt = $now.Date.AddDays(1).ToString('o') } }
    } | ConvertTo-Json -Depth 7 -Compress
    $reply = Invoke-RestMethod "$origin/api/ingest" -NoProxy -Method Post -Headers $auth `
        -ContentType 'application/json' -Body $body
    if (!$reply.ok) { throw 'Official Node Relay rejected the synthetic usage record' }
    $stats = Invoke-RestMethod "$origin/api/stats" -NoProxy -Headers $auth
    [string]$stats.periods.today.totalTokens
}

function Check-ReducedNetworks {
    $requireDisabled = if ($UseStudioBridge) { @($Phone) } else { @($Phone, $Wear) }
    foreach ($serial in $requireDisabled) {
        if ((Avd $serial shell cmd wifi status | Select-Object -First 1) -notmatch '(?i)disabled') {
            throw 'The Wi-Fi radio is still on'
        }
    }
    if ((Avd $Wear shell settings get global bluetooth_on).Trim() -ne '0') { throw 'The watch Bluetooth radio is still on' }
    & $relayAdb -s $Wear shell "toybox nc -z -w 2 10.0.2.2 $NodePort" 2>$null
    if (!$LASTEXITCODE) { throw 'The watch can still reach the official Relay fixture' }
    if ($UseStudioBridge) {
        Avd $Wear shell 'toybox nc -z -w 2 10.0.2.2 5601'
    } else {
        & $relayAdb -s $Wear shell 'toybox nc -z -w 2 10.0.2.2 5601' 2>$null
        if (!$LASTEXITCODE) { throw 'The watch can still reach the default emulator bridge' }
        Avd $Wear shell 'toybox nc -z -w 2 127.0.0.1 5601'
    }
}

function Open-Receipts {
    RelayNav $Phone '设置'
    RelayScrollFind $Phone 'Wear OS'
    RelayTap $Phone 'Wear OS'
    RelayScrollFind $Phone '已绑定手表'
    for ($i = 0; $i -lt 4; $i++) {
        $tree = RelayTree $Phone
        $row = $tree.SelectNodes('//node[@text="已连接" or @text="未连接"]') | Select-Object -First 1
        if ($row) {
            RelayTapNode $Phone $row
            RelayAwait $Phone '^已同步$' 65
            return
        }
        RelayScroll $Phone
    }
    throw 'System-bound watch is not shown on phone'
}

function Open-PhoneOverview {
    RelayOpen $Phone mobile
    for ($i = 0; $i -lt 4; $i++) {
        if ((RelayLabels $Phone) -contains '总览') {
            RelayNav $Phone '总览'
            return
        }
        Avd $Phone shell input keyevent KEYCODE_BACK
    }
    throw 'Configured phone overview is not available'
}

function Move-PhoneToBackground {
    Avd $Phone shell input keyevent KEYCODE_HOME
    $component = [regex]::Escape("$relayPackage/.mobile.MainActivity")
    for ($attempt = 0; $attempt -lt 12; $attempt++) {
        $activity = Avd $Phone shell dumpsys activity activities |
            Select-String -Pattern "^\s*mActivityComponent=$component\s*$" -Context 0,24 |
            Select-Object -First 1
        if ($activity.Context.PostContext -match '^\s*state=STOPPED\b') { return }
        Start-Sleep -Seconds 1
    }
    throw 'Phone activity did not reach STOPPED before publishing the background refresh marker'
}

$origin = "http://127.0.0.1:$NodePort"
$auth = @{ Authorization = 'Bearer ' + $env:TMCOMP_FIXTURE_SECRET }
$health = Invoke-RestMethod "$origin/api/health" -NoProxy
if ($health.runtime -ne 'node-hub') { throw 'Expected the official local Node fixture' }
$phoneWifi = (Avd $Phone shell settings get global wifi_on).Trim() -in '1','3'
$wearWifi = (Avd $Wear shell settings get global wifi_on).Trim() -in '1','3'
$mobileOn = (Avd $Wear shell settings get global mobile_data).Trim() -eq '1'
$wearAirplane = (Avd $Wear shell settings get global airplane_mode_on).Trim() -eq '1'
$watchBluetooth = (Avd $Wear shell settings get global bluetooth_on).Trim() -ne '0'

$hostSocket = "tcp:$BridgePort"
$forwards = @(Avd $Phone forward --list)
$reverseMappings = @(Avd $Wear reverse --list)
$expectedForward = "$Phone $hostSocket tcp:5601"
$hasForward = $expectedForward -in $forwards
$hasReverse = [bool]($reverseMappings -match ('^\S+ tcp:5601 ' + [regex]::Escape($hostSocket) + '\s*$'))
if (!$hasForward -and (Get-NetTCPConnection -LocalPort $BridgePort -State Listen -ErrorAction SilentlyContinue)) {
    throw 'Bridge port occupied by a different listener'
}
if (!$hasReverse -and ($reverseMappings -match '\btcp:5601\b')) { throw 'Watch reverse is owned by a different bridge' }
if ($UseStudioBridge -and (!$hasForward -or $hasReverse)) { throw 'Expected the existing Studio host bridge and no watch reverse' }

$tag = "tmcomp-system-avd-$PID"
$isolated = @('!', '-o', 'lo', '-m', 'comment', '--comment', $tag, '-j', 'REJECT')
$allowBridge = @('-d', '10.0.2.2', '-p', 'tcp', '--dport', '5601', '-m', 'comment', '--comment', $tag, '-j', 'ACCEPT')
$bridgeDestination = if ($UseStudioBridge) { @('-d', '10.0.2.2') } else { @('-o', 'lo') }
$bridgeSource = if ($UseStudioBridge) { @('-s', '10.0.2.2') } else { @('-i', 'lo') }
$offline = $bridgeDestination + @('-p', 'tcp', '--dport', '5601', '-m', 'comment', '--comment', $tag, '-j', 'REJECT', '--reject-with', 'tcp-reset')
$offlineInput = $bridgeSource + @('-p', 'tcp', '--sport', '5601')
if ($ResetBridgeAtCut) { $offlineInput += @('!', '--tcp-flags', 'RST', 'RST') }
$offlineInput += @('-m', 'comment', '--comment', $tag, '-j', 'DROP')
$forward = $false
$reverse = $false
$v4 = $false
$v6 = $false
$allow = $false
$cut = $false
$cutInput = $false
$cutForward = $false

try {
    Open-PhoneOverview
    RelayOpen $Wear wear
    if (!$hasForward) {
        Avd $Phone forward --no-rebind $hostSocket tcp:5601
        $forward = $true
    }
    $listener = @(Get-NetTCPConnection -LocalPort $BridgePort -State Listen)
    if (!$listener -or ($listener.LocalAddress | Where-Object { $_ -notin '127.0.0.1', '::1' })) { throw 'Expected a loopback-only bridge' }
    if (!$hasReverse -and !$UseStudioBridge) {
        Avd $Wear reverse --no-rebind tcp:5601 $hostSocket
        $reverse = $true
    }
    WatchRule iptables '-I' $isolated
    $v4 = $true
    WatchRule ip6tables '-I' $isolated
    $v6 = $true
    if ($UseStudioBridge) {
        WatchRule iptables '-I' $allowBridge
        $allow = $true
    }
    Avd $Phone shell svc wifi disable
    Avd $Wear shell svc bluetooth disable
    if (!$UseStudioBridge) {
        Avd $Wear shell cmd connectivity airplane-mode enable | Out-Null
        Avd $Wear shell svc wifi disable
        Avd $Wear shell svc data disable
        Avd $Wear shell am broadcast -a com.google.android.gms.wearable.EMULATOR --es operation refresh-emulator-connection | Out-Null
    }
    AwaitPair $true
    Check-ReducedNetworks
    if ($UseStudioBridge) { 'PASS phone Wi-Fi off, only the verified Studio bridge reachable from the watch' }
    else { 'PASS both Wi-Fi radios off, isolated system bridge live, watch Relay and default bridge unreachable' }

    # A retry after an interrupted run must advance the watch's baseline revision.
    $initialTokens = if ('36' -in (RelayLabels $Wear)) { 37 } else { 36 }
    $a = Publish-Usage $initialTokens
    RelayAwait $Phone "^${a}$" 34
    RelayAwait $Wear "^${a}$" 42
    $label = if ($Baseline) { '^手机推送' } else { '^系统手机同步' }
    RelayAwait $Wear $label 24
    'PASS phone and watch display the initial official Relay revision'
    if ($Baseline) { return }

    if (!$BackgroundOnly) {
        $faultStarted = [Diagnostics.Stopwatch]::StartNew()
        WatchRule iptables '-I' $offline
        $cut = $true
        WatchRule iptables '-I' $offlineInput INPUT
        $cutInput = $true
        Avd $Phone forward --remove $hostSocket
        $cutForward = $true
        if ($ResetBridgeAtCut) {
            # Close only existing sockets on the isolated Wear AVD bridge, before measuring recovery.
            Avd $Wear shell 'su 0 ss -K -nt state established dst 127.0.0.1:5601' | Out-Null
            $established = (Avd $Wear shell 'su 0 ss -H -nt state established dst 127.0.0.1:5601') -join "`n"
            if ($established.Trim()) { throw 'The old loopback bridge connection survived the cut' }
            'PASS bridge fault simulates TCP reset and refusal'
        }
        $b = Publish-Usage 77
        RelayAwait $Phone "^${b}$" 35
        $check = if ($UseStudioBridge) { '10.0.2.2' } else { '127.0.0.1' }
        & $relayAdb -s $Wear shell "toybox nc -z -w 2 $check 5601" 2>$null
        if (!$LASTEXITCODE -and $UseStudioBridge) { throw 'The disabled bridge still accepts connections' }
        RelayAwait $Wear '^缓存|等待手机.*缓存' 28
        RelayAwait $Wear "^${a}$" 22
        if ($b -in (RelayLabels $Wear)) { throw 'Watch data advanced with all test transports cut' }
        'PASS gap: phone advanced and watch retained the last snapshot'

        $remaining = $FaultHoldSeconds - $faultStarted.Elapsed.TotalSeconds
        if ($remaining -gt 0) { Start-Sleep -Milliseconds ([int]($remaining * 1000)) }
        $recovery = [Diagnostics.Stopwatch]::StartNew()
        Avd $Phone forward --no-rebind $hostSocket tcp:5601
        $cutForward = $false
        WatchRule iptables '-D' $offline
        $cut = $false
        WatchRule iptables '-D' $offlineInput INPUT
        $cutInput = $false
        "PASS bridge restore operations completed after $($recovery.Elapsed.TotalSeconds.ToString('F2', [cultureinfo]::InvariantCulture)) seconds"
        if ($NotifyEmulatorRestored) {
            'DIAGNOSTIC explicit emulator transport notification at restore'
            Avd $Wear shell am broadcast -a com.google.android.gms.wearable.EMULATOR `
                --es operation refresh-emulator-connection | Out-Null
        }
        $until = $recovery.Elapsed.TotalSeconds + 69
        do {
            $labels = @(RelayLabels $Wear)
            $ready = $b -in $labels -and ($labels -match '^系统手机同步')
            if ($ready) { break }
            Start-Sleep -Milliseconds 600
        } while ($recovery.Elapsed.TotalSeconds -lt $until)
        if (!$ready) { throw 'Watch did not display the new value and online status together' }
        $recoveryMode = if ($NotifyEmulatorRestored) { 'diagnostic' } else { 'automatic' }
        "PASS $recoveryMode reconnect and new snapshot after $($recovery.Elapsed.TotalSeconds.ToString('F2', [cultureinfo]::InvariantCulture)) seconds"
        AwaitPair $true 75
        Open-Receipts
        'PASS phone UI acknowledges the current watch snapshot revision'

        Move-PhoneToBackground
        $c = Publish-Usage 119
        if ($c -in (RelayLabels $Wear)) { throw 'Phone background data already delivered before the watch requested a refresh' }
        RelayTap $Wear '刷新手表快照'
        RelayAwait $Wear "^${c}$" 46
        'PASS watch requested a new official Relay read while the phone UI was in the background'
    }

    Avd $Wear shell input keyevent KEYCODE_HOME
    Open-PhoneOverview
    $d = Publish-Usage 151
    RelayTap $Phone '刷新'
    RelayAwait $Phone "^${d}$" 35
    Open-Receipts
    'PASS phone acknowledged the new revision while the watch UI was in the background'
    Avd $Wear shell am force-stop $relayPackage
    RelayOpen $Wear wear
    RelayAwait $Wear "^${d}$" 30
    'PASS watch process restart retained the latest snapshot'
} finally {
    $phoneState = if ($phoneWifi) { 'enable' } else { 'disable' }
    $wearState = if ($wearWifi) { 'enable' } else { 'disable' }
    $dataState = if ($mobileOn) { 'enable' } else { 'disable' }
    $airplaneState = if ($wearAirplane) { 'enable' } else { 'disable' }
    $btState = if ($watchBluetooth) { 'enable' } else { 'disable' }
    $cleanup = @(
        { if ($cutForward -and !$forward) { Avd $Phone forward --no-rebind $hostSocket tcp:5601 } },
        { if ($cut) { WatchRule iptables '-D' $offline } },
        { if ($cutInput) { WatchRule iptables '-D' $offlineInput INPUT } },
        { if ($v6) { WatchRule ip6tables '-D' $isolated } },
        { if ($allow) { WatchRule iptables '-D' $allowBridge } },
        { if ($v4) { WatchRule iptables '-D' $isolated } },
        { if ($reverse) { Avd $Wear reverse --remove tcp:5601 } },
        { if ($forward -and !$cutForward) { Avd $Phone forward --remove "tcp:$BridgePort" } },
        { Avd $Wear shell cmd connectivity airplane-mode $airplaneState | Out-Null },
        { Avd $Phone shell svc wifi $phoneState },
        { Avd $Wear shell svc wifi $wearState },
        { Avd $Wear shell svc bluetooth $btState },
        { Avd $Wear shell svc data $dataState }
    )
    $errors = @()
    foreach ($undo in $cleanup) {
        try { & $undo }
        catch { $errors += $_.Exception.Message }
    }
    if ($errors) { throw "Failed to restore the emulator test environment: $($errors -join ', ')" }
}
