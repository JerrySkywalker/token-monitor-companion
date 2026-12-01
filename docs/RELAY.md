# Relay 数据覆盖与模拟器验收

手机以 Kotlin 和 Compose 读取官方 Token Monitor v0.101.0 Node Hub 和 Cloudflare Worker。Wear OS 继续通过手机同步或独立直连显示轻量用量快照。

| 接口 | Companion 界面与行为 |
| --- | --- |
| `/api/health` | Hub 详情显示部署、构建与设备数 |
| `/api/stats` | 总览、账号重置次数及额度窗口、余额与供应商账单、各设备上报的额度、模型和内联会话、项目统计 |
| `/api/stats/stream` | 手机请求官方 v4，应用完整快照、增量和 freshness。修订失配重建连接，REST 定期刷新保留兼容 |
| `/api/history` | 趋势与贡献日历，保留活跃时长和已确认的累计覆盖 |
| `/api/devices` | 单设备历史，旧版固定范围的数据回退 |
| `/api/fixed-ranges` | 会话与项目按日分页，兼容旧固定窗口。以源设备的统计日为锚点 |
| `/api/all-time-projects` | 累计项目按修订取页，完整发布后核对 SHA-256 |
| `/api/subscriptions` | 订阅列表、成本与续费信息，保留原有订阅编辑 |
| `/api/sync/content` | 共享设置和标题能力 |
| `/api/sync/settings/{modelAliases,customPricing,limitAccountPresentation}` | 共享配置详情、模型分组、采集端费率说明和额度呈现 |
| `/api/public/stats` | 通过 Worker 公开统计模式使用脱敏聚合数据 |

会话统计采用上游记账键，同组的标准会话、委派会话和多源记录在 UI 中可展开。总览、趋势、贡献图、会话、模型和项目共用选中的统计日和采集设备。选日和贡献图以 Relay 发布的日历日期为准，日内趋势使用可比较的本机采样。确认零用量的日期显示 0，未上报的日期留空。支持日级明细的采集端可为连续 31 个设备本地日期发布会话、项目和汇总。更早的日期按可用的日历史展示。

## 额度重置

- 手机「额度与余额」和 Wear OS「额度」按账号显示 Codex 可用重置次数和最近到期。数值 `0` 显示为「0 次」，缺少数值显示「未上报」。手机详情也展示 Relay 提供的 Claude 重置券和适用额度。公开 Relay 移除账号身份后，同供应商的匿名账号会分别显示，只有具备可区分身份的读数才用于这些账号的连续历史。
- 各额度窗口单独显示重置、到期或混合边界的倒计时。手机额度详情保留绝对日期，手表的独立直连与手机同步共用同一份精简额度模型。
- 手机在本机观察到已知重置边界并收到新周期读数时记录一次重置。这个统计自 v0.9.0 开始，可用重置次数继续采用供应商读数。

官方 Relay 提供会话统计和经授权同步的标题。额度历史由 Companion 在手机记录官方快照。协议请见 [官方 v0.101.0 API](https://github.com/Javis603/token-monitor/blob/v0.101.0/docs/API.md)。

## 本地测试环境

1. 运行 `scripts/local-ci.ps1`，为 Android 和 Wear OS 构建同签名 Debug APK。
2. 准备官方 v0.101.0 源码（`78df916`），并安装 `worker/` 的锁定 npm 依赖。
3. 设置测试变量 `TMCOMP_FIXTURE_SECRET`，运行 `node scripts/relay-fixture.cjs <官方源码目录> <本地临时输出目录>`。默认本地端口为官方 Node 17780 和运行在 Miniflare 的官方 Worker 17781。使用 `TMCOMP_NODE_PORT` 和 `TMCOMP_WORKER_PORT` 可另选空闲端口。
4. 在 Android Studio 启动手机和 Wear OS AVD。Debug 构建可通过模拟器宿主入口 `10.0.2.2` 访问这些本地测试端口。
5. `scripts/relay-avd-ui.ps1` 提供同签名覆盖、页面导航和 UI Automator 检查可用的辅助命令。脚本校验模拟器序列、镜像类型和启动状态。证据只使用合成数据与脱敏场景结果。
6. 让两台测试 AVD 加入共享虚拟 Wi‑Fi 并确认各自的 IPv4 地址。若宿主使用代理，为本地 AVD 启动进程配置回环例外。`scripts/relay-avd-qr.ps1 -Phone <手机序列> -Wear <手表序列>` 验证已连接官方 Node 测试实例的手机，通过图片导入手表现场生成的一次性码。
