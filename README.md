<p align="center">
  <img src="docs/assets/brand/token-monitor-companion.svg" width="92" height="92" alt="Token Monitor Companion app icon" />
</p>

<h1 align="center">Token Monitor Companion</h1>

<p align="center"><strong>See AI usage, account limits, and balances on Android and Wear OS.</strong></p>

<p align="center">English · <a href="README.zh-CN.md">简体中文</a></p>

<p align="center">
  <a href="https://github.com/JerrySkywalker/token-monitor-companion/releases/latest">Download APKs</a> ·
  <a href="docs/ACCEPTANCE.md">Acceptance results (Chinese)</a> ·
  <a href="LICENSE">MIT License</a>
</p>

Token Monitor Companion is an open-source client for your existing Token Monitor Hub. The Android app works on its own. The optional Wear OS app can receive usage from the phone or connect to the Hub directly over Wi-Fi or available cellular data. A single Token Monitor Hub serves both apps. [Hub API](https://github.com/Javis603/token-monitor/blob/v0.101.0/docs/API.md)

## Screenshots

The Android and Wear OS emulator screenshots show synthetic usage and quota data.

<p align="center">
  <img src="docs/assets/screenshots/phone-overview.png" width="230" alt="Android usage dashboard with costs and token trends" />
  <img src="docs/assets/screenshots/wear-overview.png" width="170" alt="Usage dashboard on a round Wear OS watch" />
</p>

| Device | More screens |
| --- | --- |
| Android | [First launch](docs/assets/screenshots/phone-welcome.png) · [Quotas and balances](docs/assets/screenshots/phone-quotas.png) |
| Wear OS | [Grouped quotas](docs/assets/screenshots/wear-quotas.png) · [Trends](docs/assets/screenshots/wear-trend.png) |

## Features

- **Overview and widgets.** Add, remove, and drag cards in the overview. Pin up to four time filters. Select watched quotas by tool, account, and limit window, then choose remaining or used values with bars or text. Glance home-screen widgets use the same preferences.
- **Quotas and subscriptions.** See remaining quota and daily changes across 14, 30, or 90 days. Add or edit shared subscription and top-up records on compatible Hubs. Account cards can use shared Hub labels and order.
- **Activity and devices.** View a GitHub-style contribution heatmap or daily bars, with token and estimated-cost views. Pick yesterday or a calendar date to inspect its usage, session summaries, model and project rankings. Filter by reporting device or open its collector diagnostics.
- **Currency and export.** Display estimated costs with a manually entered exchange rate. Export usage as CSV or JSON from Settings. The contribution calendar also has an Android home-screen widget.
- **Watch dashboard.** Swipe through usage, grouped quotas, trends, days in the recent activity chart, and reporting devices. Open the dashboard from a Wear OS Tile, which can show a quota reset countdown and available reset credits. Preview and configure watch quota order, time range, chart interval and type, and OLED black from the phone.
- **Appearance and cache.** Choose system, light, dark, or OLED black on Android. Choose which colors represent rising and falling candles on the phone and in the watch display preset. The last snapshot stays available when the Hub is temporarily unreachable.

The overview and Activity tab share calendar filters. Intraday charts use observed increments between successful fetches. Longer ranges use the Hub's daily history. Display intervals change chart buckets while keeping the existing fetch schedule. Quota history builds up on the phone from successful readings, and days without comparable observations remain blank.

## Relay compatibility

Open **Settings → Token Monitor Hub → Hub details** to inspect the relay type and published detail counts, manage encrypted Hub profiles or open shared settings. Android can read the official Node Hub and Cloudflare Worker. Choose **Worker public stats** to open an explicitly public Worker without sending credentials.

Open **Activity → Sessions** for date, device, and tool filters. When an official relay publishes daily detail pages, the app fills in sessions omitted from its summary. Projects can retrieve paged lifetime rollups. Coverage labels identify the supplying devices. Official shared settings are available from Hub details.

The Wear OS settings can also read a valid pairing code from an image. The phone sends the configuration over encrypted local Wi-Fi and confirms that the watch saved it.

[Relay interface coverage and emulator setup](docs/RELAY.md)


## Quick start

These steps follow the current checkout. For a released APK, use the README at its release tag.

StopWatch support and device ordering are available in the
[v0.14.0 release](https://github.com/JerrySkywalker/token-monitor-companion/releases/tag/v0.14.0).

1. Install the Android APK on a phone running Android 11 or later. Install the separate Wear OS APK on the watch through wireless debugging. Compare the downloads with \`SHA256SUMS.txt\` on the release page. [GitHub Releases](https://github.com/JerrySkywalker/token-monitor-companion/releases/latest) · [Wireless debugging for Wear OS](https://developer.android.com/training/wearables/get-started/debug-wifi)
2. Open the phone app and select **Connect an existing Hub** (连接现有 Hub). Enter its HTTPS URL and Secret. Select **View example** (查看示例) to explore first. Public Worker deployments can use **Worker public stats** under **Advanced options**.
3. The dashboard opens after the first successful fetch. Add a watch now or skip it and use the phone on its own. Reopen the setup guide from **Settings → Hub details → Connection guide**.

The Release APKs share a package ID and signing certificate. Updates signed with the same certificate install in place. Switching between Debug and Release requires uninstalling the existing app, which clears its local settings.

## Wear OS setup

| Connection | Who reads the Hub | Requirement |
| --- | --- | --- |
| System phone sync | Phone app | System-paired devices with matching app signatures. |
| Local phone sync | Phone app | Both devices can reach each other on the same Wi-Fi. |
| Direct mode | Watch app | The watch can reach the Hub over its available network. |

The watch defaults to **Low power**. Opening the dashboard or Tile shows saved usage. Tap the source and time at the bottom of the dashboard or **Refresh** in **Settings → Connection and sync** to fetch. Choose **Refresh mode → High power** and confirm to enable automatic sync. Direct mode can also refresh in the background on an unmetered network in High power.

### System phone sync

1. Pair the devices in the phone's system watch companion. In Token Monitor on the watch, select **Get usage from phone** (从手机取数). On a configured watch, reopen it from **Settings → Connection and sync → Connection guide**.
2. On the phone, open **Settings → Wear OS → Connect a watch → Get usage from phone**. Select **Find watch**, then bind the discovered device.
3. Tap **Refresh** on the watch to fetch the first snapshot in Low power. **Synced** (已同步) in the phone's watch detail means the watch acknowledged the snapshot. Cached data remains available during an interruption. [Wear OS Data Layer](https://developer.android.com/training/wearables/data/overview)

### Local phone sync

1. Join the same reachable Wi-Fi on both devices. Under **Get usage from phone** on the watch, select **Pair local phone sync** (配对局域网手机同步).
2. On the phone, open **Settings → Wear OS → Connect a watch → Get usage from phone → Use local sync**. Scan the code or open a valid QR image, then choose **Pair and start sync**.
3. The phone provides snapshots while its foreground sync service is running. Tap **Refresh** on the watch to fetch in Low power. Start or stop the service and manage the watch under **Settings → Wear OS**.

### Direct mode and display settings

1. Choose **Watch fetches directly** (手表自己取数) in the watch's connection guide. Enter the Hub configuration on the watch or select **Import Hub from phone** (从手机导入 Hub).
2. To import by QR, join the same reachable Wi-Fi on both devices. On the phone open **Settings → Wear OS → Connect a watch → Watch fetches directly**, scan the watch code and select **Send Hub configuration**. In Low power, tap **Refresh** on the watch to verify the saved connection and fetch usage.
3. For a system-bound watch, adjust quotas, chart options and OLED theme in **Display and live preview** in the phone's watch details. For a watch without system sync, use **Standalone watch display preset** and scan its display-setup QR code.

Pairing codes are valid for two minutes. Generate a fresh code on the watch if one expires. Configuration travels over an encrypted connection and the app protects stored Hub credentials with Android Keystore.

The prerelease supports local phone sync and direct Hub access on watches
without Google Play services, including the tested Xiaomi Watch 5. Select
local phone sync when the watch's system sync option is unavailable.

## StopWatch Bluetooth and device order

1. On a StopWatch with BLE firmware, open **Monitor settings → Data source → Phone BLE → Pair phone**.
2. On the phone, open **设置 → StopWatch**, find the watch and enter its passkey in Android's pairing prompt. Keep sync running for background delivery. Enable **显示设备名称** to send device names to this watch.
3. Drag devices into order under **设置 → Hub 采集设备**. StopWatch BLE and both Wear OS phone sync modes use that order on their next snapshot sync. Wear OS direct mode has its own order under **显示设置 → 设备顺序**.

[StopWatch firmware and Relay setup](https://github.com/JerrySkywalker/m5stack-stopwatch-token-monitor) · [Embedded snapshot protocol](docs/embedded-snapshot-v1.md)

## Troubleshooting

- **Hub access denied.** Check the URL and Secret. For an open Worker deployment, enable **Worker public stats**.
- **The phone cannot find a system-paired watch.** Open Token Monitor on the watch and enter **Get usage from phone**. Check that both apps have matching signatures, then retry discovery.
- **Connected with cached data.** Check the phone fetch time and the watch receipt time in connection details. Direct mode shows the watch's own fetch time.

## Build and verify locally

Use JDK 17, Android SDK Platform 36, Build Tools 36.0.0, and Platform Tools. Run from the repository root in PowerShell.

```powershell
.\scripts\local-ci.ps1
.\scripts\local-ci.ps1 -Release
```

Local CI runs Kotlin tests, Lint, and Debug builds for both apps. `-Release` also builds the unsigned Release APKs. Published APKs are signed with the project release certificate. [Emulator validation (Chinese)](docs/AVD.md) · [Acceptance results (Chinese)](docs/ACCEPTANCE.md)

## Acknowledgements and license

Thanks to **Javis603 and the Token Monitor contributors** for the desktop collectors, Hub, and documented API that make this companion possible. See the upstream project for desktop collection and Hub hosting. [Javis603/token-monitor](https://github.com/Javis603/token-monitor)

Thanks to **AoXIUy** for the Android companion reference. [AoXIUy/token-monitor-For-Android](https://github.com/AoXIUy/token-monitor-For-Android)

Token Monitor Companion is licensed under the [MIT License](LICENSE).
