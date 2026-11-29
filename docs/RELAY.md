# Relay 数据覆盖与模拟器验收

手机以 Kotlin 和 Compose 读取官方 Token Monitor v0.101.0 Node Hub、Cloudflare Worker 及 AoXIUy 扩展。Wear OS 继续通过手机同步或独立直连显示轻量用量快照。

| 接口 | Companion 界面与行为 |
| --- | --- |
| `/api/health` | Hub 详情显示部署、构建与设备数 |
| `/api/stats` | 总览、额度与余额、设备、模型和内联会话、项目统计 |
| `/api/stats/stream` | 手机请求官方 v4，应用完整快照、增量和 freshness。修订失配重建连接，REST 定期刷新保留兼容 |
| `/api/history` | 趋势与贡献日历，保留活跃时长和已确认的累计覆盖 |
| `/api/devices` | 单设备历史，旧版固定范围的数据回退 |
| `/api/fixed-ranges` | 会话与项目按日分页，兼容旧固定窗口。以源设备的统计日为锚点 |
| `/api/all-time-projects` | 累计项目按修订取页，完整发布后核对 SHA-256 |
| `/api/subscriptions` | 订阅列表、成本与续费信息，保留原有订阅编辑 |
| `/api/sync/content` | 共享设置和标题能力 |
| `/api/sync/settings/{modelAliases,customPricing,limitAccountPresentation}` | 共享配置详情与现有额度呈现 |
| `/api/public/stats` | 通过 Worker 公开统计模式使用脱敏聚合数据 |

会话统计采用上游记账键，同组的标准会话、委派会话和多源记录在 UI 中可展开。汇总数据、模型拆分、额度样本和正文均按数据来源显示。图表保留缺失的日期和采样；历史聚合接口的覆盖以采集端实际上传为准。

## AoXIUy 扩展

- `/api/session-conversations` 在 Codex、Antigravity 会话详情中按设备和游标加载。支持纯文本搜索、续文、工具及上下文事件、断线和修订变化提示。页面离开和切到后台清除正文。
- `/api/query/*` 提供额外的 Hub 统计、诊断和逐轮信息。逐轮查询需要源端启用相应读取权限。
- `/api/reports` 及详情可查看日、周、月报告和已生成内容。`/api/reports/config`、`/api/reports/integrations` 和推送历史可只读查看。
- `/api/antigravity-manager` 查看账号池快照。`/api/approval-alerts` 查看仍在有效期内的只读待审批条目。

在线正文需 AoXIUy Node Hub 和在线常驻采集器共同开启。来源不在线、功能未启用、权限不够、日志缺失与分页修订变化均有对应状态。完成提醒由独立 AINotify 项目处理。

协议来源包括 [官方 v0.101.0](https://github.com/Javis603/token-monitor/blob/v0.101.0/docs/API.md) 和 [AoXIUy Hub 扩展](https://github.com/AoXIUy/token-monitor/blob/39c3d04df9a3233961e1894f141e87b5d2b365ba/docs/API.md)。

## 本地测试环境

1. 运行 `scripts/local-ci.ps1`，为 Android 和 Wear OS 构建同签名 Debug APK。
2. 准备官方 v0.101.0 源码（`78df916`）和 AoXIUy Node Hub 源码（`39c3d04`）。安装官方 `worker/` 的锁定 npm 依赖和 AoXIUy 的生产 npm 依赖。
3. 设置测试变量 `TMCOMP_FIXTURE_SECRET`，运行 `node scripts/relay-fixture.cjs <官方源码目录> <扩展源码目录> <本地临时输出目录>`。三个本地端口依次是官方 Node 17780、运行在 Miniflare 的官方 Worker 17781 和 AoXIUy Node 17782。
4. 在 Android Studio 启动手机和 Wear OS AVD。Debug 构建可通过模拟器宿主入口 `10.0.2.2` 访问这些本地测试端口。
5. `scripts/relay-avd-ui.ps1` 提供同签名覆盖、页面导航和 UI Automator 检查可用的辅助命令。脚本校验模拟器序列、镜像类型和启动状态。证据只使用合成数据与脱敏场景结果。
6. 让两台测试 AVD 加入共享虚拟 Wi‑Fi 并确认各自的 IPv4 地址。若宿主使用代理，为本地 AVD 启动进程配置回环例外。`scripts/relay-avd-qr.ps1 -Phone <手机序列> -Wear <手表序列>` 验证已连接官方 Node 测试实例的手机，通过图片导入手表现场生成的一次性码。
