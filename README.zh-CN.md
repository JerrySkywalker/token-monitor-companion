<p align="center">
  <img src="docs/assets/brand/token-monitor-companion.svg" width="92" height="92" alt="Token Monitor Companion 应用图标" />
</p>

<h1 align="center">Token Monitor Companion</h1>

<p align="center"><strong>在 Android 手机和 Wear OS 手表上查看 AI 用量、账户额度和余额。</strong></p>

<p align="center"><a href="README.md">English</a> · 简体中文</p>

<p align="center">
  <a href="https://github.com/JerrySkywalker/token-monitor-companion/releases/latest">下载 APK</a> ·
  <a href="docs/ACCEPTANCE.md">验收记录</a> ·
  <a href="LICENSE">MIT 许可证</a>
</p>

Token Monitor Companion 是现有 Token Monitor Hub 的开源客户端。Android 手机 App 可以独立使用。Wear OS 伴侣可接收手机推送的用量，也可使用手表自己的 Wi-Fi 或蜂窝网络独立直连。两端共用现有 Hub，无需另装 Companion Server。[Hub API](https://github.com/Javis603/token-monitor/blob/v0.101.0/docs/API.md)

## 应用截图

截图来自 Android 与 Wear OS 模拟器，使用合成用量和额度。

<p align="center">
  <img src="docs/assets/screenshots/phone-overview.png" width="230" alt="Android 总览，含用量与成本和 Tokens 趋势" />
  <img src="docs/assets/screenshots/wear-overview.png" width="170" alt="Wear OS 圆形手表用量看板" />
</p>

| 设备 | 查看其他界面 |
| --- | --- |
| Android | [首次启动](docs/assets/screenshots/phone-welcome.png) · [额度与余额](docs/assets/screenshots/phone-quotas.png) |
| Wear OS | [分组额度](docs/assets/screenshots/wear-quotas.png) · [趋势](docs/assets/screenshots/wear-trend.png) |

## 主要功能

- **总览和小工具。** 总览卡片可添加、移除和拖动，最多固定四个时间筛选。关注额度可精确选到工具、账号和限制窗口，支持已用或剩余口径，以及纯文字或带数据条样式。Glance 桌面小工具共用这些设置。
- **额度和订阅。** 查看剩余额度和 14、30 或 90 天的每日观测。在支持的 Hub 上添加或编辑共享订阅与充值，可显示 Hub 共享的账户别名和排序。
- **活动和设备。** 贡献热力图和每日柱状图支持 Tokens 与预估成本。选择昨天或日历上的某天，可查看当日用量、会话摘要、模型和项目排行。可按采集设备筛选，也可查看设备诊断。
- **成本币种和导出。** 使用手动汇率换算预估成本。在设置中导出 CSV 或 JSON，也可以把贡献日历添加为手机桌面小工具。
- **手表看板。** 横滑查看用量、分组额度、趋势、逐日活动和设备。Wear OS Tile 可选显示重置倒计时和可用重置次数。在手机实时预览并设置手表的额度顺序、趋势范围、间隔、图表类型和 OLED 纯黑。
- **外观和缓存。** 手机端支持跟随系统、浅色、深色和 OLED 纯黑。手机与手表预设均可选择 K 线的涨跌颜色。Hub 暂不可达时仍可查看最近的快照。

总览和活动页共用日期筛选。日内曲线根据成功取数之间的观测增量绘制，较长范围使用 Hub 日历史。显示间隔调整图表分桶，取数频率沿用现有同步方式。额度历史从手机首次成功观测起累积，没有可比较观测的日期留空。会话和项目明细的可用日期取决于采集端发布的日级数据。允许同步的会话标题仅在手机内存中显示。手表可在最近 7 天或 30 天内查看某日用量。

## Relay 兼容性

在「设置 → Token Monitor Hub → Hub 详情」查看部署类型、已发布明细的设备数、共享设置及扩展。手机支持官方 Node 和 Cloudflare Worker，并可加密保存多个连接。使用开启了公开统计的 Worker 时，可在连接页选择「Worker 公开统计」。

「活动 → 会话」支持按周期、设备和工具查看。官方 Relay 发布日级分页时，可以补拉快照中省略的会话。「项目」可读取累计项目分页。覆盖范围以采集端实际上报为准。Hub 详情可查看官方共享设置。

手机的 Wear OS 设置也可从图片识别有效配对码。配置通过同一 Wi‑Fi 加密发送，手表保存后返回确认。

[Relay 接口覆盖和模拟器验收环境](docs/RELAY.md)


## 快速开始

以下步骤对应当前代码。使用发布版 APK 时，请查看对应发布标签中的 README。

StopWatch 蓝牙同步与设备排序见 [v0.14.0 发布版](https://github.com/JerrySkywalker/token-monitor-companion/releases/tag/v0.14.0)。

1. 在发布页下载 Android APK 并安装到 Android 11 或以上的手机。手表需要单独的 Wear OS APK，可通过无线调试安装。下载后用同页的 \`SHA256SUMS.txt\` 核对文件。 [GitHub Releases](https://github.com/JerrySkywalker/token-monitor-companion/releases/latest) · [Wear OS 无线调试](https://developer.android.com/training/wearables/get-started/debug-wifi)
2. 打开手机 App，点「连接现有 Hub」，填写 Hub 的 HTTPS 地址和 Secret。想先看界面时，可以点「查看示例」。公开 Worker 的用户可在「高级选项」开启「Worker 公开统计」。
3. 验证成功后直接进入总览。可选择「添加手表」，也可点「稍后再说」。要重新查看引导，打开「设置 → Token Monitor Hub → 连接引导」。

Release 手机和手表 APK 使用同一应用 ID 和发布证书。同签名可以覆盖升级。切换 Debug 和 Release 安装渠道需要卸载旧版，卸载会清除本机配置。

## Wear OS 连接

| 连接方式 | 谁向 Hub 取数 | 使用条件 |
| --- | --- | --- |
| 系统手机同步 | 手机 | 完成 Wear OS 系统配对，两端安装同签名 App。 |
| 局域网手机同步 | 手机 | 手机和手表在可以互访的同一 Wi‑Fi。 |
| 独立直连 | 手表 | 手表可以联网访问 Hub。 |

手表默认使用「低功耗」，打开看板或 Tile 直接显示缓存。点击看板底部的来源和时间，或点「设置 → 连接与同步 → 刷新」才会取数。选择「刷新模式 → 高功耗」并确认后开启自动同步。高功耗独立直连也可在非计费网络后台刷新。

### 系统手机同步

1. 用手机系统的手表伴侣完成配对。在手表的 Token Monitor 首屏选择「从手机取数」。已配置的手表可经「设置 → 连接与同步 → 连接引导」打开相同入口。
2. 在手机打开「设置 → Wear OS → 连接手表 → 从手机取数」。点「查找手表」，选中设备并绑定。
3. 低功耗下在手表点「刷新」，取得首份快照后进入看板。手机手表详情中的「已同步」表示对应快照已被手表确认。断线时可看缓存。 [Wear OS Data Layer](https://developer.android.com/training/wearables/data/overview)

### 局域网手机同步

1. 让两端连到可以互访的同一 Wi‑Fi。在手表的「从手机取数」页面选「配对局域网手机同步」。
2. 在手机打开「设置 → Wear OS → 连接手表 → 从手机取数 → 使用局域网同步」，用相机扫码或选择有效二维码图片，然后点「配对并启动同步」。
3. 手机在前台服务运行期间提供局域网快照。低功耗下在手表点「刷新」取数。可以在手机「设置 → Wear OS」启动、停止同步或移除手表。

### 独立直连和显示管理

1. 在手表连接引导选择「手表自己取数」。可以点「本机配置 Hub」填写地址和 Secret，或点「从手机导入 Hub」显示配置二维码。
2. 使用二维码时，两端连到可互访的同一 Wi-Fi，从手机「设置 → Wear OS → 连接手表 → 手表自己取数」扫码，然后点「发送 Hub 配置」。低功耗下，手机确认手表保存配置后，在手表点「刷新」验证连接并取数。
3. 已绑定手表的额度、趋势和 OLED 设置可从手机手表详情的「显示与实时预览」修改。未使用系统绑定的手表可用「独立手表显示预设」扫码接收显示设置。

配对码有效两分钟。过期后在表端生成新码。Hub 配置通过加密连接传输，两端使用 Android Keystore 保护保存的 Secret。

预发布版支持在缺少 Google Play 服务的手表上使用局域网手机同步和独立直连，已在小米 Watch 5 实测。系统手机同步入口不可用时，可从「连接与同步」选择局域网手机同步。

## StopWatch 蓝牙与设备排序

1. 在支持 BLE 的 StopWatch 上打开「看板设置 → 数据来源 → 手机蓝牙 → 配对手机」。
2. 在手机里打开「设置 → StopWatch」，找到腕表并在 Android 配对提示中输入表上的配对码。保持同步服务运行即可后台发送快照。需要显示真实设备名称时，在这一页开启「显示设备名称」。
3. 在手机「设置 → Hub 采集设备」拖动排序。StopWatch 蓝牙同步和 Wear OS 的局域网／系统同步会在下一份快照中沿用手机顺序。Wear OS 独立直连可在「显示设置 → 设备顺序」保存自己的顺序。

[StopWatch 固件和 Relay 设置](https://github.com/JerrySkywalker/m5stack-stopwatch-token-monitor) · [腕表快照协议](docs/embedded-snapshot-v1.md)

## 常见连接问题

- **Hub 拒绝访问。** 检查 Hub 地址和 Secret。公开 Worker 请在连接页启用「Worker 公开统计」。
- **手机已配对，App 仍找不到手表。** 在手表打开 Token Monitor 并进入「从手机取数」，核对两端安装了同签名 APK，再尝试「查找手表」。
- **已连接但显示缓存。** 查看「手机取数」及「手表收到」两个时间。前者表示数据获取时间，后者表示手表应用接收的时间。独立直连显示「本机取数」。

## 本地构建与验收

使用 JDK 17、Android SDK Platform 36、Build Tools 36.0.0 和 Platform Tools。在仓库根目录运行 PowerShell。

```powershell
.\scripts\local-ci.ps1
.\scripts\local-ci.ps1 -Release
```

本地 CI 运行 Kotlin 测试、两端 Lint 和 Debug 构建。`-Release` 还会构建未签名的 Release APK。发布页文件以项目发布证书签名。[模拟器验收与截图复拍](docs/AVD.md) · [验收记录](docs/ACCEPTANCE.md)

## 致谢与许可

感谢 **Javis603 和 Token Monitor 的贡献者**提供桌面采集、Hub 及 API 文档，让手机和手表能够接入同一份用量数据。桌面采集和 Hub 部署请参阅上游项目。[Javis603/token-monitor](https://github.com/Javis603/token-monitor)

感谢 **AoXIUy** 提供 Android 客户端的参考。[AoXIUy/token-monitor-For-Android](https://github.com/AoXIUy/token-monitor-For-Android)

本项目采用 [MIT 许可证](LICENSE)。
