# 本地模拟器验收

## 准备

1. 在 Android Studio Device Manager 创建 Android 手机 AVD 和 Wear OS 圆形 AVD。示例使用 Android 15 和 Wear OS 5.1。
2. 运行 `./scripts/local-ci.ps1`。使用 Android Studio Run 或 `adb install -r` 安装相应模块的 Debug APK。两端须由同一证书签名。
3. 准备可从模拟器访问的 HTTPS Token Monitor Hub 或兼容 `GET /api/stats` 和 `GET /api/history` 的测试实例。使用系统配对相关场景时，在 Android Studio 通过 [Pair Wearable](https://developer.android.com/training/wearables/get-started/connect-phone) 完成系统配对。

## 无共享 Wi‑Fi 的 Data Layer 验收

使用装有 Google Play 和手表伴侣、已完成系统配对的手机 AVD，以及支持 `su 0` 的 Wear OS AVD。先打开两端 App，在手机 Wear OS 设置绑定手表并选择「系统手机同步」。让手机连接本机运行的官方 Node Relay 合成夹具。夹具和合成密钥的设置见 [Relay 测试环境](RELAY.md)。

自动同步测试需在手表「设置 → 连接与同步 → 刷新模式」确认开启「高功耗」。验证低功耗时，应在两端先取得一份快照，再让手表熄屏，并在手机刷新到新的合成用量。重新打开手表看板时应仍显示旧值，手动刷新后才应显示新值并产生回执。

运行 `./scripts/wear-system-avd.ps1 -Phone <手机模拟器序列> -Wear <手表模拟器序列> -NodePort <本地 Node 端口>`。默认路径关闭两端虚拟 Wi‑Fi，使用专用宿主端口和手表回环配对桥。依赖默认 Studio 桥的镜像可加 `-UseStudioBridge`。此时手机 Wi‑Fi 和手表蓝牙关闭，手表允许虚拟网络访问宿主配对桥，其他外部网络访问均被阻断。两条路径都验证手表无法直读 Relay。脚本通过不同的合成快照核对断线缓存、自动恢复、回执、后台刷新和进程重开，结束时恢复测试设备网络与映射。对 v0.11.0 加 `-Baseline` 可验证已有系统手机同步链路。

必要时用 `-BackgroundOnly` 独立复验手表退到后台后的快照回执和应用进程重开后的缓存。系统配对桥验证的是 Data Layer 应用逻辑。蓝牙无线传输需要单独的模拟蓝牙验收。

重连对照可用 `-FaultHoldSeconds 40` 固定最短故障窗口。默认模拟静默丢包。回环桥可加 `-ResetBridgeAtCut` 单独模拟 TCP 中断与拒绝连接。该选项仅在故障开始时关闭手表的旧桥接 socket，并允许故障期间收到 TCP RST。恢复时两种模式都只恢复转发和过滤规则。脚本从恢复动作开始计时，在同一份界面采样中确认新用量和在线状态，再独立核对手机回执。

`-NotifyEmulatorRestored` 会在恢复时显式通知模拟器传输层，只用于定位问题。该模式的重连输出标为 `diagnostic`，单独记录。

## 验收清单

| 场景 | 核对点 |
| --- | --- |
| 手机直连 | 手机填入测试 Hub 地址与 Secret，连接详情显示已连接。重启后配置保留。 |
| 扫码导入 | 手机和手表使用可互访的 Wi‑Fi 网络。手表生成配对码，手机打开扫码相机并确认发送。手表成功取数后，手机收到确认。 |
| 系统手机同步 | 手机在 Wear OS 页面发现并绑定手表，选择「系统手机同步」。手表显示手机使用的 Hub 数据，手机收到「已同步」回执。 |
| 远程配置与模式切换 | 给手表下发另一套测试 Hub 配置。切换到独立直连，表上用量来自手表配置的 Hub。切回手机推送，表上用量切回手机使用的 Hub。 |
| 手表独立刷新 | 让手表使用自己的网络，关闭手表蓝牙并停止手机 App。手动刷新后「本机取数」推进。真机额外验收电脑完全关机后刷新。 |
| 断网恢复 | 独立直连模式下断开手表网络，确认缓存仍可查看。恢复网络后重新刷新。 |
| 总览与桌面小工具 | 在设置里修改卡片顺序与可见性并重启 App。添加 Glance 小工具，核对卡片和跳转目标。 |
| 总览时间与趋势 | 在设置中更改固定时间并核对最多四项。切换当日和日历史范围，核对总览与活动同一范围。连续采样后检查增量、断档、折线和 K 线。已有快照时停掉测试 Hub，核对总览顶部只出现一条缓存状态。 |
| 排序和手表额度 | 拖动展示队列和账户顺序，保存后重启。手表分别检查短时、周期和余额，同一工具在当前类别只显示一次，各有效窗口与账户仍可查阅。 |
| 额度与 Wear OS Tile | 验证标准与紧凑布局。手表横滑查看额度及趋势，添加系统 Tile 后点击回到看板。 |

对真实 Hub 截取的画面、日志和测试数据应保存在本地。报告面向外部读者时可使用合成数据。

## 首次安装和 README 截图

1. 在两台空白测试 AVD 安装同签名的新 APK。先核对手机欢迎页和示例页，以及手表两个数据来源入口。
2. 用 [官方 Relay 合成夹具](RELAY.md) 验证手机首次连接。确认错误 Secret 显示提示、地址保留，重新填写正确值后进入总览，添加手表可跳过。
3. 对已系统配对的测试设备，从两端连接引导进入系统手机同步。局域网和独立直连的图片扫码可用 `scripts/relay-avd-qr.ps1` 验证。检查配对码过期后出现「生成新配对码」。
4. 复拍使用干净的 Android 和 Wear OS AVD、合成账号和采集设备、同一主题。手机总览选「7 天」以显示日历史曲线。手表横滑进入额度和趋势。
5. 页面停在目标界面后运行 `./scripts/readme-shot.ps1 -Serial <模拟器序列> -Scene <场景> -SyntheticFixture`。手机场景为 `phone-welcome`、`phone-overview` 和 `phone-quotas`。手表场景为 `wear-overview`、`wear-quotas` 和 `wear-trend`。
6. 检查 `.local/readme-screenshots` 里的图片和状态栏。人工审查后，将两份 README 引用的六张图复制到 `docs/assets/screenshots`。

可从同一台测试设备的 Debug 日志按 `TmCompSyncPerf` 标签统计前台检测、快照写入和后台任务次数。比较时固定连接拓扑、UI 前后台状态和 Relay 更新频率，保留分母和采样时长。
