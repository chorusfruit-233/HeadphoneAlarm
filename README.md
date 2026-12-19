# 耳机闹钟 · HeadphoneAlarm

默认等待耳机接入、也可自行选择震动或允许外放的 Android 闹钟。

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-3DDC84.svg)](https://developer.android.com)
[![minSdk](https://img.shields.io/badge/minSdk-26-orange.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF.svg)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4.svg)](https://developer.android.com/jetpack/compose)

---

## 这个 App 解决什么问题

早上在宿舍、合租屋、通勤路上设闹钟，最怕两件事：

1. **闹钟响了却把整个房间吵醒** —— 你只想自己被叫醒；
2. **戴了耳机却没声音** —— 系统把闹钟音频丢到了机身扬声器，或者耳机还没连上就错过了叫醒时刻。

耳机闹钟的默认做法是：**只在确认耳机输出后响铃**。它会在响铃前先确认耳机是否在线，并在整个响铃过程中持续校验音频真正的输出设备；若路由不再是可识别的耳机，则静音等待。用户也可以为单条闹钟明确选择“允许外放”，此时不启用仅耳机限制。

## 核心特性

### 仅耳机模式的防外放保障

Android 的 `setPreferredDevice` 只是「偏好」而非「强制」，系统音频策略（尤其蓝牙）有最终决定权，所以单一的偏好声明并不可靠。本项目层层兜底：

| 层级 | 手段 | 作用 |
| --- | --- | --- |
| 1 | 耳机模式播放前必须存在耳机设备 | 没有可识别的耳机就不创建音频流，避免误外放 |
| 2 | `setPreferredDevice` 多次声明 | 在准备音频和播放前指定耳机，路由不安全时重试，稳定播放时不重复提交 |
| 3 | 静音启动 + 路由确认后出声 | 播放开始时增益为 0，只有巡检确认实际输出确实是耳机后才开始出声 |
| 4 | 600ms 路由巡检 + 插拔回调 | 监听音频路由、设备插拔与 `ACTION_AUDIO_BECOMING_NOISY` 广播，每 600ms 额外复查一次。发现路由不安全时静音 |

Android 16 及以上会核对所有实际输出设备。只要同时输出到扬声器，或任一输出已断开，播放器就会静音。Android 9 至 15 只能核对系统报告的单个路由。Android 8 无法核实播放器路由，选择仅耳机播放且检测到耳机时仍会保持静音。

### 耳机识别

通过 `AudioManager.getDevices()` 枚举真实输出设备并判断类型，不使用在部分机型上恒为 `false` 的废弃属性 `isWiredHeadsetOn`。覆盖类型：

- 有线耳机 / 带麦耳麦
- 系统明确报告为 `TYPE_USB_HEADSET` 的 Type-C / USB 耳机
- 蓝牙 A2DP / SCO
- Android 12+ 的 BLE 耳机，Android 9+ 的助听器设备

通用的 `TYPE_USB_DEVICE` 也可能是 USB 音箱或 DAC，不能安全地当作耳机；部分被系统仅报告为此类型的无麦 Type-C 耳机将保持静音。只要目标输出被识别为耳机，音频 `usage` 就使用 `USAGE_MEDIA`：`USAGE_ALARM` 可能被机型强制留在机身扬声器。明确选择扬声器播放时才使用 `USAGE_ALARM`。

### 无耳机时的策略

每条闹钟可独立选择没有耳机时的行为：

- **静默等待**：保持静音并监听，可识别的耳机一插入立刻开始播放（默认，无耳机时不出声）
- **仅震动**：只震动提醒，不产生任何声音
- **允许外放**：回退到扬声器播放

### 护耳的音量渐强

音量不是线性拉升，而是按指数插值 `v(t) = start · (target/start)^(t/T)` 爬升。人耳感知响度近似与振幅的对数成正比，线性增长会导致「前几秒突然很响、后面反而听不出变化」，指数插值才能让分贝值匀速上升，听感上才是真正平缓的「由小到大」。

百分比配置同样按感知（dB）换算成播放器增益：`gain = 10^((p-1)·40/20)`。若把「20%」直接当作线性增益 0.2 使用，实际只衰减约 14dB，听感依然很响；经过 dB 映射后，「上限 20%」的听感才与把系统音量条拉到 20% 相当。

仅在确认输出到单个耳机后，应用才会尝试临时提高系统媒体音量。停止时，若仍连接同一耳机且音量保持在应用设置的值，会恢复之前的音量。手动调节过音量、系统限制导致音量改变或切换设备时，会保留当前值。耳机播放期间可点「立即升至设定音量」跳过渐强。系统听力保护仍然生效。

渐强起点（1%~30%）、渐强时长（0~120 秒）、音量上限（20%~100%，默认 85%）均可逐条配置。

## 功能一览

- 时间滚轮选择，上午/下午 12 小时制
- 重复规则：仅一次 / 每天 / 工作日 / 周末 / 任意星期组合
- 标签备注（如「起床」「吃药」）
- 4 组内置铃声（晨曦、脉冲、风铃、回响），由 `tools/generate_tones.py` 合成、首尾淡入淡出可无缝循环
- 自定义铃声导入：通过 SAF 选择音频，立即复制到应用私有目录，规避 `content://` 授权失效与云盘文件不可随机读取两类播放失败
- 贪睡时长、响铃自动超时关闭（超时自动停止，避免无人处理时长时间响铃）
- 开关状态一键切换，响铃前可试听
- 在底部「设置」的「界面风格」中切换 Miuix 和 Material。打开「主题设置」可查看手机预览、切换明暗、选择主题色并调整界面缩放
- Miuix 可开启 Monet 颜色和悬浮底栏。Material 可横向浏览配色圆盘，并选择纯黑模式
- 可继续使用极光、赛博朋克、安卓原生、动漫、海洋、森林六套经典主题
- 「设置 → 后台保活」分别提供 Shizuku 强制保活和电池优化豁免开关
- 全屏响铃界面：锁屏直接展示，显示音量渐强进度条，提供贪睡与关闭按钮
- 开机、应用更新、恢复精确闹钟权限以及系统时间或时区变化后自动重排闹钟
- 已记录触发时间的普通闹钟和贪睡，在恢复排程时可补响最近 10 分钟内错过的提醒。手动改时间或切换时区时，普通闹钟按新的本地时间重新计算
- 多个提醒同时到达时依次响铃。编辑、停用、删除后，旧的广播和通知操作不能误触发新闹钟
- 异步准备铃声，自选音频无法准备时按顺序尝试系统闹钟铃声和内置「晨曦」

## 技术栈

- **Kotlin 2.2.21** + **Jetpack Compose**（BOM 2025.10.01、Material 3、Miuix 和 MaterialKolor）
- **Navigation Compose** 单 Activity 架构
- **DataStore Preferences** + **kotlinx.serialization** 做轻量持久化（整表 JSON 存储，读多写少，避免引入数据库层）
- **AlarmManager.setAlarmClock** 精确闹钟，无权限时使用非精确的 `setAndAllowWhileIdle(RTC_WAKEUP, …)`，系统可能延迟投递
- **前台服务**（`mediaPlayback` 类型）承载播放与通知，响铃期间持有 `PARTIAL_WAKE_LOCK`
- **Shizuku UserService** 在独立进程监测应用进程退出，并在系统回收应用后恢复前台服务和闹钟排程

## 项目结构

```
app/src/main/java/com/headphonealarm/
├── AlarmApp.kt                  应用入口 + 轻量依赖容器 + 通知渠道
├── audio/
│   ├── HeadphoneAlarmPlayer.kt  播放引擎：路由保障、音量渐强、震动
│   ├── HeadphoneDetector.kt     耳机识别与插拔监听
│   └── BuiltInTones.kt          内置铃声定义
├── data/
│   ├── AlarmItem.kt             闹钟数据模型与下一次触发时间计算
│   ├── AlarmRepository.kt       闹钟持久化
│   ├── AlarmScheduler.kt        AlarmManager 注册 / 取消 / 贪睡
│   └── SettingsRepository.kt    外观设置持久化
├── keepalive/                  Shizuku 授权、守护恢复与电池优化豁免
├── receiver/
│   ├── AlarmReceiver.kt         闹钟触发广播
│   └── BootReceiver.kt          开机 / 更新 / 时间或时区变更后恢复闹钟
├── service/
│   └── AlarmRingService.kt      响铃前台服务：生命周期与状态编排
├── ui/
│   ├── MainActivity.kt          导航宿主
│   ├── list/                    闹钟列表
│   ├── edit/                    闹钟编辑
│   ├── ring/                    全屏响铃界面
│   ├── settings/                外观与主题、后台保活
│   ├── components/              滚轮选择器和应用卡片
│   └── theme/                   主题、调色板与经典背景画布
└── util/                        权限引导、铃声导入、时间工具
```

## 构建

使用 JDK 17、Android SDK Platform 36 和 Build Tools 35.0.0。项目自带 Gradle 8.13 Wrapper。

```bash
git clone https://github.com/chorusfruit-233/HeadphoneAlarm.git
cd HeadphoneAlarm

# 指定 SDK 路径（该文件不入库）
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 构建 Debug 包
./gradlew :app:assembleDebug

# 运行回归测试和静态检查，构建开启 R8 与资源压缩的 Release 包
./gradlew :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease

# 需要保留已有安装时，额外构建可共存的预览包
./gradlew :app:assemblePreview
```

Release APK 位于 `app/build/outputs/apk/release/app-release.apk`，使用当前构建环境的 Debug 签名。覆盖安装需要与已有 APK 的签名一致。请妥善备份本机的 `~/.android/debug.keystore`，不要将私钥提交到仓库。

**签名兼容性**　v1.3.0 预发布包使用新的 Debug 证书，与 v1.2.0 公开版不兼容。已有旧版时请选择以 `-preview.apk` 结尾的「耳机闹钟·预览」。其包名为 `com.headphonealarm.preview`，可与旧版共存。两者的闹钟、设置和授权相互独立，请避免设置两份相同的闹钟。卸载原应用会删除本地闹钟、设置和导入的铃声。

两种安装包构建完成后，将 Android SDK 的 `build-tools/35.0.0` 加入 `PATH`，运行 `python3 tools/verify_release.py`。脚本会核对包名、版本号、可调试标志、签名、Shizuku 服务类名和内置铃声，并打印两个 APK 的 SHA-256。它默认使用 v1.3.0 预发布证书指纹。自行构建时可以通过 `--certificate` 指定自己的预期证书 SHA-256。

如需重新生成内置铃声：

```bash
python tools/generate_tones.py
```

## 使用须知

首次启动建议在应用内依次完成以下授权，否则闹钟可能不响或界面不弹出：

- **精确闹钟**（Android 12+）：`SCHEDULE_EXACT_ALARM`，未授权时只能使用非精确闹钟
- **通知权限**（Android 13+）：`POST_NOTIFICATIONS`
- **全屏通知**（Android 14+）：`USE_FULL_SCREEN_INTENT`，用于锁屏弹出响铃界面
- **关闭电池优化**：国内定制 ROM（MIUI / HyperOS / EMUI / ColorOS 等）在电池优化开启时会限制后台唤醒，可能延迟甚至拦截闹钟。小米机型还需在应用详情页额外放开自启动与省电策略

### Shizuku 后台保活

1. 安装并启动 Shizuku v12 或更新版本。非 root 设备重启后需重新启动 Shizuku。[Shizuku 使用指南](https://shizuku.rikka.app/guide/setup/)
2. 在「设置 → 后台保活」点「Shizuku」完成授权，打开「强制保活」，等待状态显示为「守护运行中」。
3. 可用通知里的「停止保活」或设置中的开关停止守护。「电池优化豁免」可独立设置。

应用进程被系统回收后，Shizuku 守护服务会启动耳机闹钟的前台服务并恢复排程。若在系统中主动停止应用，重新打开耳机闹钟后可恢复守护。Shizuku 停止运行时，守护也会停止。

Android 的听力保护可能限制耳机音量。建议先在清醒时试听，选择舒适的渐强时长和音量上限。

## 已知限制

- 仅在 Android 8.0（API 26）及以上可用
- 仅耳机模式的防外放依赖系统如实上报音频路由；部分设备/ROM 可能上报不准，请在实际设备上测试，并为重要日程设置备用闹钟。用户显式选择“允许外放”时可通过扬声器响铃
- GitHub Release 使用 Debug 签名，适合侧载测试

## AI 生成声明

**本项目的全部内容——包括应用源代码、资源文件、UI 设计、内置铃声合成脚本以及本文档——完全由 AI 生成**，在人类提出的需求、反馈与真机测试结果驱动下迭代完成，项目作者未直接编写代码。

因此请务必注意：

- 代码未经系统性的专业人工代码审查，可能存在设计缺陷、边界情况处理不周或潜在安全问题
- 虽已在真机验证过主要功能，但**不保证在所有 Android 机型与系统 ROM 上行为一致**
- 涉及起床、吃药、通勤等真实作息场景时，请自行评估风险，并为重要日程设置备用闹钟
- 本项目按「原样（AS IS）」提供，不附带任何明示或暗示的担保，详见 [LICENSE](LICENSE) 第 7、8 条（免责声明与责任限制）

## 贡献

欢迎提交 Issue 与 Pull Request。提交前请确保 `./gradlew :app:assembleDebug` 可以通过。

## 许可证

基于 [Apache License 2.0](LICENSE) 开源，详见 [NOTICE](NOTICE)。

设置首页、两套主题页和实时预览参照 KernelSU Manager v3.3.1 的界面实现。导航目的地和保活设置对应耳机闹钟的功能。[KernelSU 设置首页](https://github.com/tiann/KernelSU/tree/v3.3.1/manager/app/src/main/java/me/weishu/kernelsu/ui/screen/settings) · [KernelSU 主题设置](https://github.com/tiann/KernelSU/tree/v3.3.1/manager/app/src/main/java/me/weishu/kernelsu/ui/screen/colorpalette) · [KernelSU 主题实现](https://github.com/tiann/KernelSU/tree/v3.3.1/manager/app/src/main/java/me/weishu/kernelsu/ui/theme) · [Miuix](https://github.com/compose-miuix-ui/miuix) [MaterialKolor](https://github.com/jordond/MaterialKolor)
