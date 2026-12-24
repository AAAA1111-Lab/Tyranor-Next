# 外置 APK 引擎模块获取入口与更新检查统一接入方案

> P0、P1 已实现并通过 2026-12-24 设备验收（见第 5 节）。本文按当前源码说明接入方式，改动前的对照基线为 `92efc3ab`。现行行为见 [SPEC.md](../SPEC.md) 与 [ARCHITECTURE.md](../ARCHITECTURE.md)。

**统一模块声明、安装状态、更新检查和外部跳转。** 下载与安装继续由用户在外部完成。引擎页、游戏操作、设置页和启动失败弹窗共用一套规则，新增同类模块只需在模块定义中声明获取来源。主 App 自更新保持原样。

## 1. 定位与现状

引擎页的「下载」是外置 APK 引擎模块的获取入口。当前由 [EngineScreen](../app/src/main/java/com/tyranor/next/ui/engine/EngineScreen.kt) 调用 [ExternalEngineLauncher.openInstallPage](../app/src/main/java/com/tyranor/next/core/engine/external/ExternalEngineLauncher.kt)，通过 `ACTION_VIEW` 交给外部应用。返回前台再查询本机包。

[静态注册表](../app/src/main/java/com/tyranor/next/core/engine/external/ExternalEngineModuleRegistry.kt) 有 17 个模块。数量按模块 ID 统计，Ren’Py 一行对应四个模块。

| 现有来源 | 模块 | 获取或修复 | 可选更新 |
| --- | --- | --- | --- |
| SIRENA-Core 正式发布，9 个 | EasyRPG、MAGES.、YU-RIS、ShiinaRio、AGE、Majiro、Minori、N2System、AI5WIN | 外部打开最新发布的固定文件名直链 | 主 App 检查正式发布，发现新版时打开项目 Releases 页 |
| RinneMobile 的 `test` 标签，7 个 | Ren’Py 7.7.1、8.5.0、8.5.3，RPG Maker RGSS、Ruffle、Godot 3、Godot 4 | 外部打开各自的固定 APK 链接 | 主 App 不查更 |
| 运行时自行查更，1 个 | Ren’Py 8.6 | 外部打开最新发布页，由用户选择文件 | 保留运行时自行查更 |

内置引擎随包运行库继续走原有准备流程。第三方 APK 运行时模块继续由用户自行安装。外置模拟器保留独立注册表、官网、商店、发布页或直链与已安装时打开主界面的行为。Winlator 即便也使用固定 APK 链接，仍按模拟器处理。

### 入口与调用方

| 位置 | 取值与交互 |
| --- | --- |
| [EngineScreen](../app/src/main/java/com/tyranor/next/ui/engine/EngineScreen.kt) | 选中且恢复前台才查包及查更。未就绪的版本条目打开获取链接。「下载最新版本」打开项目发布页，排在「全局引擎设置」上方 |
| [GameActions](../app/src/main/java/com/tyranor/next/ui/game/GameScreen.kt) | 游戏操作抽屉和书内目录共用操作，按单游戏目标显示获取和更新项。离开书内引擎设置后重新确定目标 |
| [LaunchErrorDialog](../app/src/main/java/com/tyranor/next/ui/common/LaunchErrorDialog.kt) | 从启动结果中取出已选模块与游戏目标。系统没有处理程序时保留重试入口 |
| [ExternalHostStatusRow](../app/src/main/java/com/tyranor/next/ui/settings/ExternalHostStatusRow.kt) | 已提供模块状态的设置页共用状态行和按钮，保留各自的设置表单与说明 |

共用的 [ExternalModuleUi](../app/src/main/java/com/tyranor/next/ui/common/ExternalModuleUi.kt) 负责在恢复前台时发起新一轮查询。离开前台时取消旧任务，旧轮次的网络读取不会阻塞下一轮本地查包。[ExternalModuleStatus](../app/src/main/java/com/tyranor/next/core/engine/external/ExternalModuleStatus.kt) 将本地失败与远端更新分开保存。设置页和引擎页按模块判断，游戏操作及启动时还要考虑游戏目标。

## 2. 每个模块只声明一次来源

沿用 [ExternalEngineModule](../app/src/main/java/com/tyranor/next/core/engine/external/ExternalEngineModule.kt) 和现有注册表。按行为只需两种声明。固定 APK 链接与普通网页都交给系统打开，二者共用一种类型。

- `GitHubRelease(source, assetName)` 复用 `ExternalEngineReleaseSource`。从同一仓库派生获取链接 `${source.releasesUrl}/latest/download/$assetName` 和可选更新链接 `source.releasesUrl`。
- `ExternalLink(url)` 保留指定的 HTTPS 地址，主 App 不检查更新。没有来源的模块不显示获取操作。
- 可选发布者约束：覆写 `publisherCertificateSha256` 声明允许的安装包签名证书 SHA-256（小写十六进制）。非空时安装状态与启动门禁在包名和版本之外先校验签名证书，匹配不到时返回 `PACKAGE_PUBLISHER_MISMATCH` 并保留获取入口；空集合保持既有仅按包名与版本判定的行为。当前 AI5WIN 模块固定校验官方宿主签名证书，更换宿主签名密钥时须同步更新。

以 [EasyRPG](../app/src/main/java/com/tyranor/next/core/engine/external/EasyRpgExternalEngineModule.kt) 为例，以下是声明示意。

```kotlin
override val distribution = GitHubRelease(
    source = ExternalEngineReleaseSource("SIRENA-Core/Tyranor-Next-EasyRPG", "easyrpg-host-"),
    assetName = "Tyranor-Next-EasyRPG.apk",
)
```

从 `distribution` 派生原 `installUrl` 和 `updateSource`，避免维护两份地址。MAGES.、EasyRPG、YU-RIS 分别保留 `impacto-host-`、`easyrpg-host-`、`yuris-host-` 标签前缀，另外四个正式发布源保留 `v`。包名、版本上下限与系统限制仍在原模块定义。

## 3. 如何从四个入口得到一致的动作

**第一步，确定模块。** 引擎页使用用户点选的模块 ID，设置页使用当前模块。游戏操作按生效设置和探测结果选择版本。启动失败时直接沿用 [EngineLauncher](../app/src/main/java/com/tyranor/next/core/game/launch/EngineLauncher.kt) 已解析的模块 ID 和启动目标。避免按 URL 反查或默认取第一个版本。

**第二步，分别判断本地可用性与远端更新。** 在 `core/engine/external` 内复用 `ExternalEngineLauncher.checkInstallation` 和 `versionCodeError`，保留错误原因。每轮刷新在 IO 线程按包名去重查询，再按模块 ID 和可选的 `launchTarget` 判断。查更沿用现有检查器的正式版过滤、按源合并请求、30 分钟成功缓存和失败后 60 秒重试间隔。引擎页限制并发并逐项展示结果，旧请求不得覆盖新一轮安装状态。

**第三步，根据用户点击的动作选择链接。** UI 携带注册表选中的模块对象、可选的启动目标及动作类型。core 统一解析目标并复用 `ExternalEngineLauncher.openInstallPage`。获取和可选更新分别保留当前目的地，即使两个入口同时可见也不互相覆盖。

| 场景 | 处理规则 |
| --- | --- |
| 系统不支持，例如 Android 11 以下的 Majiro | 展示系统限制，隐藏获取和更新动作 |
| 缺包、版本过旧、目标要求更高或入口 Activity 缺失 | 显示对应原因，获取按钮用模块原有安装链接，无需等待 GitHub 查询 |
| Ren’Py 8.5.3 已装，用户选 8.5.0 | 提示同包互斥及手动切换要求，获取链接指向选中的 8.5.0 |
| 检测到较新的正式版 | 「下载最新版本」打开项目 Releases 页。满足启动要求时允许继续启动 |
| 查更失败 | 保留本机安装状态与原有获取入口，不显示「已是最新」 |
| 系统无法打开链接 | 沿用打开下载页失败的提示，保留重试入口 |

Ren’Py 8.5.0 接受 versionCode 10100–10199，8.5.3 接受至少 10200。引擎页自动模式沿用原有三组齐全度，游戏按各自版本判定。MAGES. 的 `sg-pc` 要求至少 versionCode 5，不能把该要求提高到整个引擎。

**第四步，返回前台复查。** 外部跳转成功只代表 Intent 已交给系统。恢复前台时重读包信息，用新版本重新比较缓存中的发布版本。用户取消或未完成安装时保留实际状态，升级到最新版后清除旧提示。授权、游戏启动和存档流程保持原样。

引擎页模块弹窗的已安装条目额外支持长按卸载：`canUninstall` 为真（系统支持且已安装；同包多版本只限模块版本区间接受已安装 versionCode 的条目，单包单模块已安装含版本过旧均可）时拉起系统卸载界面（`ACTION_DELETE` + `EXTRA_RETURN_RESULT`），弹窗保持打开，返回前台按上一步复查刷新；确认卸载后条目变为「模块未安装」并清除更新提示，取消则保留已安装判断、查更完成后恢复更新提示。卸载动作与获取/更新分开（`ExternalModuleAction` 仍只有 Install / Update），仅用于引擎页模块弹窗，不扩展到设置页共用状态行、游戏操作抽屉与启动失败弹窗，也不涉及内置引擎/版本、外置模拟器和工具页模块管理已提供的第三方运行时模块卸载。详见[长按卸载方案](外置APK引擎模块长按卸载方案.md)。

UI 保留现有 `AppAlertDialog`、`AppNavItem`、`DialogActionButton` 与退场回调。游戏操作沿用 `GameActions` 和书页规则。新增失败通过类型化结果映射三语言文案，协程取消原样传播。

## 4. 分批交付与验收

| 批次 | 交付范围 | 验收标准 |
| --- | --- | --- |
| P0 统一声明 | 将 15 个模块迁移到两种来源声明 | 所有获取链接逐一与原值相同。仅原有 7 个模块参与主 App 查更，标签前缀和发布页不变 |
| P1 统一入口 | 引擎页、游戏操作、设置页、启动失败弹窗共用本地状态、更新检查和外部跳转规则 | 相同模块、启动要求和动作产生相同目的地。断网不影响本地判断，返回前台不误报安装成功 |

### 新增同类模块的接入清单

1. 按[外置 APK 引擎模块接入方案](外置APK引擎模块接入方案.md)完成启动协议、注册表、Manifest 可见性和引擎页分类。增加版本时补充版本路由与安装状态汇总。
2. 选择一种来源声明。需要主 App 查更时提供仓库、标签前缀与固定文件名，否则提供原始外部链接。页面不拼接 URL，不添加按引擎区分的跳转分支。
3. 扩展 `ExternalEngineModuleRegistryTest`、`ExternalEngineManifestQueriesTest`、`ExternalEngineLauncherVersionTest` 和 `ExternalEngineUpdateCheckerTest`。覆盖 ID 唯一、同包区间互斥、目标最低版本、标签不匹配、预发布、无 APK、请求合并和旧结果失效。
4. 在设备上验证四类入口的目的地、无可处理应用、外跳后未安装、已安装、已升级和卸载后的刷新；引擎页模块弹窗的已安装条目长按拉起系统卸载、取消后保持已安装，同包多版本仅区间内条目可长按，新增或调整同包版本时复核。核对手机和平板、深浅色与关闭动画，单独复核 MAGES. 按钮顺序。
5. 实施时同步更新规格、架构说明、README、变更记录及涉及的三语言文案。执行 `./gradlew testDebugUnitTest :app:lintDebug --no-daemon` 和 `tools/` 下的 `check-hardcoded-ui-strings.py`、`check-dialog-actions.py`、`check-motion-boundaries.py`、`check-shelf-book-boundaries.py`。设备测试条件见 [androidTest 说明](../app/src/androidTest/README.md)。

## 5. 实施与验收记录（2026-12-24）

### 自动化与静态验证

- `./gradlew :app:testDebugUnitTest :engine:testDebugUnitTest --no-daemon`：app 3,500 项（0 失败、0 错误、4 跳过），engine 1,052 项（0 失败、0 错误、1 跳过）。
- `./gradlew :app:lintDebug --no-daemon`：0 error / 0 fatal，571 warning、10 hint（均为存量；此后仅改动 androidTest 一处测试辅助逻辑）。
- `tools/` 四个检查脚本（hardcoded-ui-strings、dialog-actions、motion-boundaries、shelf-book-boundaries）均 0 violations。

### 真机验收（平板）

设备：联想小新 Pad Pro 12.7（TB375FC，Android 16 / API 36，arm64-v8a，序列号 `HA2DY81R`），隔离包 `com.tyranor.next.ethornelltest`。

- `ExternalModuleEntryDeviceTest`（`-e external_module_test true`）：2/2 通过。游戏操作抽屉与启动失败弹窗对缺失的 Godot 3 模块发出指向 `Godot3ExternalEngineModule.installUrl` 的 `ACTION_VIEW`，启动失败保留游戏目标。
- `MainEngineUpdateDeviceTest`（`-e motion_device_acceptance true -e motion_target_package com.tyranor.next.ethornelltest`）：1/1 通过。引擎页在模拟 GitHub 响应下显示 MAGES. 更新提示与「下载最新版本」。用例已兼容平板侧栏展开态（按文字标签点击）与底栏/收起侧栏（按图标语义点击）。
- 引擎页（浅色、深色）：32 张引擎卡片状态与本机包一致：已集成、已安装、未安装、有新版本（MAGES. 0.4.4、EasyRPG 0.1.2）、版本过旧（YU-RIS versionCode 6）、部分版本未安装（Ren'Py）。真实网络查询得到 MAGES. 最新 0.4.8。
- MAGES. 弹窗：条目显示「已安装 0.4.4 · 最新 0.4.8」；操作顺序为「下载最新版本」（主操作）在上、「全局引擎设置」在下。点击「下载最新版本」打开 GitHub 应用的 `Tyranor-Next-MAGES` 发行版页面；返回应用后弹窗已退场，MAGES. 仍显示「模块有新版本」，未误报已安装或已是最新。
- 设置页共用状态行：MAGES. 设置显示「已安装 0.4.4 · 最新 0.4.8」与「下载最新版本」；YU-RIS 设置显示「模块版本过旧，请更新」「已安装 0.1.3 · 最新 0.2.5」以及「下载模块」「下载最新版本」两个入口。
- 卸载与获取刷新：卸载 EasyRPG 并经 HOME 返回前台后，引擎页变为「模块未安装」，弹窗只保留「全局引擎设置」；点击条目打开 mark.via 的 `Tyranor-Next-EasyRPG.apk`（54.3 MB）下载确认框，取消并返回后仍为「模块未安装」，`/sdcard/Download` 无残留；重装 0.1.2 后恢复「模块有新版本」。
- 升级与回退刷新：用 GitHub 最新 `Tyranor-Next-MAGES.apk` 0.4.8（versionCode 15）覆盖升级已安装的 0.4.4（versionCode 11），返回前台后 MAGES. 变为「模块已安装」、弹窗不再显示「下载最新版本」；Android 16 拒绝降级安装（`-d` 仍报 `INSTALL_FAILED_VERSION_DOWNGRADE`），卸载并重装原 0.4.4 后重新提示「模块有新版本」。
- 深色与关闭动效：应用设置切到默认外观主题与深色后，引擎页、MAGES. 弹窗及按钮配色正常且顺序不变；录屏帧序列确认弹窗以渐隐退场而非瞬间消失，点击操作按钮时先退场再外跳。走查后恢复浅色与「游戏画框」外观主题，Impacto/EasyRPG 已还原到原版本（Impacto 为重新安装，数据重置为初始态）。

### 手机形态（模拟器）

设备：Pixel_10a 模拟器（Android 17 / API 37，1080×2424，arm64-v8a；本轮无实体手机接入），隔离包同上。

- `MainEngineUpdateDeviceTest` 1/1 通过（底栏导航路径）；`ExternalModuleEntryDeviceTest` 2/2 通过。
- 引擎页底栏四标签、单列卡片与状态图标渲染正常。

### 未覆盖与边界

- 手机形态仅由模拟器覆盖，无实体手机复测。
- 「系统无法打开链接」的无可处理应用分支未在真机通过禁用系统浏览器构造；该分支沿用打开下载页失败提示并保留重试入口，外跳成功不等于已安装已由取消下载返回验证。
- 升级场景使用真实上游 0.4.8 APK；降级刷新通过卸载重装旧版验证，未在允许降级安装的旧系统上实测覆盖降级。
- 深色验收使用默认外观主题；「游戏画框」等固定配色主题保持固定浅色调色板。
