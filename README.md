<p align="center">
  <img src="docs/assets/brand/token-monitor-companion.svg" width="92" height="92" alt="Token Monitor Companion app icon" />
</p>

<h1 align="center">Token Monitor Companion</h1>

<p align="center"><strong>See AI usage, account limits, and balances on Android and Wear OS.</strong></p>

<p align="center">English · <a href="README.zh-CN.md">简体中文</a></p>

<p align="center">
  <a href="https://github.com/JerrySkywalker/token-monitor-companion/releases/latest">Download APKs</a> ·
  <a href="#screenshots">Screenshots</a> ·
  <a href="docs/ACCEPTANCE.md">Acceptance results (Chinese)</a> ·
  <a href="LICENSE">MIT License</a>
</p>

Token Monitor Companion is an open-source client for your existing Token Monitor Hub. The Android app works on its own. The optional Wear OS app can receive usage from the phone or connect to the Hub directly over Wi-Fi or available cellular data. A single Token Monitor Hub serves both apps. [Hub API](https://github.com/Javis603/token-monitor/blob/v0.101.0/docs/API.md)

## Screenshots

| Android overview | Account quotas | Usage trends |
| :---: | :---: | :---: |
| <img src="docs/assets/screenshots/android-overview.png" width="235" alt="Android overview of token usage and estimated cost" /> | <img src="docs/assets/screenshots/android-quotas.png" width="235" alt="Android quota cards with separate time windows for multiple AI tools" /> | <img src="docs/assets/screenshots/android-activity.png" width="235" alt="Android Activity screen with usage filters and a candlestick chart" /> |

| Wear OS overview | Wear OS quota groups |
| :---: | :---: |
| <img src="docs/assets/screenshots/wear-os-overview.png" width="190" alt="Round Wear OS overview with token and cost totals" /> | <img src="docs/assets/screenshots/wear-os-quotas.png" width="190" alt="Round Wear OS dashboard showing quotas grouped by tool" /> |

<p align="center"><sub>Native Android and Wear OS emulator captures from the v0.3.0 source, with synthetic Hub data.</sub></p>

## Features

- **Overview and widgets.** Add, remove, and drag cards in the overview. Pin up to four time filters. Select watched quotas by tool, account, and limit window, then choose remaining or used values with bars or text. Glance home-screen widgets use the same preferences.
- **Quotas and subscriptions.** See remaining quota and daily changes across 14, 30, or 90 days. Add or edit shared subscription and top-up records on compatible Hubs. Account cards can use shared Hub labels and order.
- **Activity and devices.** Inspect the contribution calendar, session summaries, model and project rankings, and stacked historical trends. Open a device to scope usage or inspect collector diagnostics.
- **Currency and export.** Display estimated costs with a manually entered exchange rate. Export usage as CSV or JSON from Settings. The contribution calendar also has an Android home-screen widget.
- **Watch dashboard.** Swipe through usage, grouped quotas, trends, and reporting devices. Open the dashboard from a Wear OS Tile. Preview and configure watch quota order, time range, chart interval and type, and OLED black from the phone.
- **Appearance and cache.** Choose system, light, dark, or OLED black on Android. Choose which colors represent rising and falling candles on the phone and in the watch display preset. The last snapshot stays available when the Hub is temporarily unreachable.

The overview and Activity tab share calendar filters. Intraday charts use observed increments between successful fetches. Longer ranges use the Hub's daily history. Display intervals change chart buckets while keeping the existing fetch schedule. Quota history builds up on the phone from successful readings, and days without comparable observations remain blank.

## Relay compatibility

Open **Settings → Token Monitor Hub → Hub details** to inspect the relay type and published detail counts, manage encrypted Hub profiles or open shared settings. Android can read the official Node Hub and Cloudflare Worker. Choose **Worker public stats** to open an explicitly public Worker without sending credentials.

Open **Activity → Sessions** for date, device, and tool filters. When the relay publishes daily detail pages, the app fills in sessions omitted from the overview snapshot. Projects can also retrieve paged lifetime rollups. Coverage labels identify devices that supplied complete details. On an AoXIUy Node Hub with online conversations enabled, open a supported Codex or Antigravity session and choose **View online conversation**. An online collector must have the transcript available. Shared settings and AoXIUy read-only reports, account pools, and approvals are accessible through Hub details.

The Wear OS settings can also read a valid pairing code from an image. The phone sends the configuration over encrypted local Wi-Fi and shows confirmation after the watch verifies the Hub.

[Relay interface coverage and emulator setup](docs/RELAY.md)

## Quick start

1. Download the `token-monitor-companion-android-v*.apk` for Android 11 or later. For a Wear OS watch, download `token-monitor-companion-wear-os-v*.apk` and install it via wireless debugging. Use `SHA256SUMS.txt` to verify the downloads. [GitHub Releases](https://github.com/JerrySkywalker/token-monitor-companion/releases/latest) · [Wear OS wireless debugging](https://developer.android.com/training/wearables/get-started/debug-wifi)
2. In the phone app, enter your Hub's HTTPS address and Hub Secret, then tap **Connect Hub** (连接 Hub). **Settings → Token Monitor Hub** shows connection status and lets you update the configuration.

Both Release APKs share an application ID and release certificate. Use the same signing channel for in-place upgrades. Switching between Debug and Release requires uninstalling the differently signed build, which clears its local configuration.

On the phone, open **Settings → Overview → Overview layout** (设置 → 总览 → 总览布局) to switch between **Standard** (普通) and **Compact** (紧凑). The app keeps your card selection and order. Open **Settings → About** (关于) to view the project links and check for a new stable release on GitHub.

## Wear OS setup

| Mode | How the watch gets data |
| --- | --- |
| **Phone sync** (手机同步) | The phone fetches Hub data and shares it with the watch using the Wear OS Data Layer or paired local Wi-Fi. |
| **Direct** (独立直连) | The watch fetches the HTTPS Hub API using its own connection. |

Session summaries cover Today and This Month when provided by the Hub. Synced titles are kept in phone memory. Wear OS shows a compact seven-day activity summary.

### Sync usage from the phone over Wi-Fi

On the watch, open **Settings → Connection and sync → Pair phone sync** (配对手机同步). On the phone, open **Settings → Wear OS → Pair local phone sync** (配对局域网手机同步), scan the watch code, then choose **Pair and start sync**. Both devices need to share a Wi-Fi network. The phone keeps a foreground sync service that can be stopped from its Wear OS settings. This pairing transfers a separate key for the watch, while the Hub credential stays on the phone.

After importing Hub credentials once, use the watch connection settings to switch between phone sync and direct mode. For an existing system Data Layer pairing, choose the mode on the phone.

### Scan the QR code for direct mode

1. Connect the phone and watch to the same Wi-Fi network and make sure they can reach each other.
2. On the watch, open **Settings → Connection and sync → Import Hub from phone** (设置 → 连接与同步 → 从手机导入 Hub). Use the dashboard gear to open Settings.
3. On the phone, open **Settings → Wear OS → Scan watch pairing code** (扫描手表配对码). Scan the watch QR code and tap **Send Hub configuration** (发送 Hub 配置).
4. Wait for **Watch verified the Hub** (手表已验证 Hub). The watch saves the connection and enters direct mode. It can then fetch over its own network. Tap the dashboard timestamp to refresh and check **Local fetch** (本机取数) in connection settings.

The scan uses a two-minute, single-use code and an encrypted local Wi-Fi transfer. Android Keystore protects the saved Hub Secret on each device. A watch-only installation can enter the HTTPS address and Secret under **Configure Hub on watch** (本机配置 Hub).

### Use phone push or update watch display settings

1. Pair the devices in Wear OS system settings and open Token Monitor on both. On the phone, open **Settings → Wear OS** and bind the watch. If the watch is already in direct mode after scanning, enable **Allow phone discovery** (允许手机发现) in its connection settings first.
2. Choose **Phone push** and check the watch's sync acknowledgement (已同步). For later switching to direct mode, send the Hub configuration from the bound watch's settings and select **Direct** after it is verified. Phone push requires the Wear OS Data Layer. [Data Layer overview](https://developer.android.com/training/wearables/data/overview)
3. For a bound watch, use **Display and live preview** (显示与实时预览). On a standalone watch, open **Display settings → Import display settings from phone** (显示设置 → 从手机导入显示设置). Scan from **Standalone watch display preset** (独立手表显示预设) on the phone.

While visible, the phone and a watch in direct mode listen for Hub events and refresh when new data arrives. In phone push mode, data item events update the watch. Periodic fetches cover Hubs without an event stream and refreshes scheduled in the background.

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
