# 外置 APK 引擎模块长按卸载方案

> 状态：已实施并通过 2026-12-24 Pixel_10a（Android 17 / API 37）模拟器验收，记录见第 6 节。基线为 `19ca488c`（已包含 PR #303 合入的 N2System 模块注册等 6 个提交；原基线 `a95b6749` 已过时）。现行行为见 [SPEC.md](../SPEC.md) 与 [ARCHITECTURE.md](../ARCHITECTURE.md)，统一接入方式见[统一接入方案](外置APK引擎模块下载与更新统一接入方案.md)。

**在引擎页模块弹窗的长按手势中补上卸载动作。** 沿用工具页「模块管理」已有的系统卸载通道写法与返回前台刷新，不改动现有安装/更新入口与弹窗底部按钮顺序。

## 1. 定位与范围

引擎页的每个引擎卡片会打开版本/模块列表弹窗（[EngineScreen](../app/src/main/java/com/tyranor/next/ui/engine/EngineScreen.kt) 的 `engineDialogEntries`），点击条目时，可获取的条目打开下载页（`failure.installTarget`），其余关闭弹窗，外跳失败时重建弹窗实例供重试；底部按钮提供「下载最新版本」与「全局引擎设置」。本方案在弹窗条目的长按手势上增加卸载能力：

- 长按已安装模块条目 → 跳转系统卸载确认页面，确认后卸载该模块。
- 未安装条目、内置引擎条目、系统不支持的条目长按无动作。
- 与工具页「模块管理」的长按卸载交互保持一致（[EngineModuleManagementScreen](../app/src/main/java/com/tyranor/next/ui/runtime/EngineModuleManagementScreen.kt)）；只沿用其 `ACTION_DELETE` 通道写法与返回刷新语义，不重构该页的既有实现。

不在本方案范围：

- 内置引擎与内置版本条目（不可卸载）。
- 外置模拟器（独立注册表，不参与模块安装/更新语义）。
- 第三方 APK 运行时模块（工具页模块管理已提供长按卸载）。
- 游戏操作抽屉与启动失败弹窗（启动链路中不提供卸载动作）。
- 设置页共用状态行 `ExternalHostStatusRow` 当前只有获取/更新按钮、没有卸载按钮；本期不新增显式卸载入口（可作为后续扩展）。

## 2. 交互设计

| 场景 | 行为 |
| --- | --- |
| 长按已安装且版本可用的模块条目 | 拉起系统卸载界面（`ACTION_DELETE` + `EXTRA_RETURN_RESULT`）；弹窗保持打开，返回后刷新条目 |
| 长按单包单模块且版本过旧的条目 | 同样允许卸载（便于清理旧宿主后重装）；同包多模块的其它变体不提供（见下） |
| 长按未安装/内置/系统不支持条目 | 无动作，不弹提示 |
| 用户确认卸载 | 系统卸载界面结束返回后，前台重新读包，条目变为「模块未安装」，更新提示清除 |
| 用户取消卸载 | 返回前台触发一轮既有重查：本地判断仍为已安装；远端查更完成后恢复原有更新提示（查更失败按现有语义不保留旧提示） |
| 无法打开系统卸载界面 | 捕获 `ActivityNotFoundException` / `SecurityException`，提示「无法打开系统卸载界面」，不改变本地判断 |

细节：

- 长按动作的无障碍标签复用现有 `engine_module_management_uninstall`，失败提示复用 `engine_module_management_uninstall_failed`（三语言已有文案，无需新增 key）。
- 卸载不增加应用内二次确认或额外警告，直接依赖系统卸载界面自带的确认与提示。
- 长按后弹窗**保持打开**：系统卸载界面覆盖在上层，返回前台由 `rememberExternalModuleStatuses` 的 RESUME 重查刷新条目；取消卸载时弹窗保持，已安装状态不变。
- 同包多版本（Ren'Py 8.5.0 与 8.5.3 共用 `cyou.joiplay.runtime.renpy.v8d4d1`；同引擎的 7.7.1 与 8.6 包名独立）：只在模块版本区间接受当前已安装 versionCode（`versionCodeError(installed.code, module, launchTarget) == null`）的条目上挂长按。不能只判断 `PACKAGE_VERSION_MISMATCH`：已安装 8.5.0（versionCode 10100）时 8.5.3 条目的失败原因是 `PACKAGE_OUTDATED`（[ExternalEngineLauncherVersionTest](../app/src/test/java/com/tyranor/next/core/engine/external/ExternalEngineLauncherVersionTest.kt) 已锁定），会被误放行。已安装 10000（低于 8.5.0 最低版本 10100）时两行都不在区间内，都不挂长按。单包单模块（YU-RIS、MAGES. 等）已安装且过旧仍允许卸载。
- 系统不支持的条目一律不挂长按，即使本机已安装对应包；`canUninstall` 显式排除。
- 卸载入口只做引擎页模块弹窗的长按，不扩展到设置页 `ExternalHostStatusRow`。

## 3. 分层改动

| 位置 | 改动 |
| --- | --- |
| [ExternalModuleStatus.kt](../app/src/main/java/com/tyranor/next/core/engine/external/ExternalModuleStatus.kt) | `ExternalModuleStatus` 由 public data class 改为 `internal`（它只在 app 模块内使用：`ExternalModuleUi` 及其返回类型流向的 EngineScreen/GameScreen/ExternalHostStatusRow，另有 JVM 单测；单测可访问 internal，`:engine` 与 androidTest 均未引用）。原因：`ExternalEngineLauncher.InstalledPackage` 是 internal，public 属性暴露 internal 类型会编译失败。新增 `installed: ExternalEngineLauncher.InstalledPackage?` 与 `canUninstall: Boolean` 作为主构造属性（保证 `copy(update = ...)` 保留）。`externalModuleStatuses` 每轮先按包名去重预读包信息（系统不支持提前返回的条目也读，保证 `installed` 语义一致；沿用 `name !in packages` 缓存 null，缺失包只查询一次，不能用 `getOrPut`）。`canUninstall` = 系统支持 且 `installed != null` 且（该包在全量注册表 `ExternalEngineModuleRegistry.modules` 中仅对应一个模块，或 `versionCodeError(installed.code, module, target.launchTarget) == null`）。同包按全量注册表分组，不依赖调用方传入的 targets 子集（游戏操作、设置页只传单个目标）；Ren'Py 四个模块中只有 8.5.0/8.5.3 同组，7.7.1 与 8.6 独立 |
| [ExternalEngineLauncher.kt](../app/src/main/java/com/tyranor/next/core/engine/external/ExternalEngineLauncher.kt) | 新增 `internal fun buildUninstallIntent(module: ExternalEngineModule): Intent`（`ACTION_DELETE` + `Uri.fromParts("package", module.packageName, null)` + `EXTRA_RETURN_RESULT=true`）；只接受 `ExternalEngineModuleRegistry.modules` 中的模块对象（不在注册表则拒绝），包名不来自任意字符串。`ExternalModuleAction` 只保留 `Install/Update` 两种 HTTPS 外跳，不把卸载塞进 `url()` |
| [ExternalModuleUi.kt](../app/src/main/java/com/tyranor/next/ui/common/ExternalModuleUi.kt) | 新增 `rememberExternalModuleUninstaller()`：`rememberLauncherForActivityResult(StartActivityForResult()) {}` + 启动与异常捕获（`ActivityNotFoundException` / `SecurityException`）+ 失败提示（`engine_module_management_uninstall_failed`），卸载完成后的状态刷新交给既有 RESUME 重查。在 `EngineScreen` 顶层调用一次，不随 `moduleDialogSeq` 或弹窗重建重复注册；只供引擎页模块弹窗使用，工具页管理页保持原实现 |
| [AppNavItem.kt](../app/src/main/java/com/tyranor/next/ui/common/AppNavItem.kt) | 增加可选 `onLongClick` / `onLongClickLabel` 参数，**新参数放在 `onClick` 之前，`onClick` 保持末位**（现有大量调用以尾随 lambda 绑定 `onClick`）。只有提供长按时改用 `combinedClickable`（当前 Compose 版本已稳定，MotionSwitch 同样无 OptIn 使用），其余调用方仍走原 `clickable`。`enabled = onClick != null || onLongClick != null`；提供长按时 `pressSquish` 传 `charge = onLongClick != null`（与 HomeScreen/GameScreen 既有长按用法一致）；书页与普通两条分支都按是否提供长按切换，并显式传 indication（弹窗内仍为 null）。同步更新 KDoc 与 [ui-components 规范](standards/ui-components.md) |
| [EngineScreen.kt](../app/src/main/java/com/tyranor/next/ui/engine/EngineScreen.kt) | `engineDialogEntries` 条目按 `status?.canUninstall == true` 传入 `onLongClick`（内置条目 `status` 为空，用安全调用）；卸载目标取条目自身对应的模块（按 `entry.id` 取 `status.target.module` 或从注册表解析），不能使用 `resolveModule(dialogEngine, renpyVersion)` 的代表模块（Ren'Py 8.6、7.7.1 与 8.5 同属 RENPY 但包名不同）。弹窗保持打开，返回后由既有状态流刷新。底部动作区保持不变，MAGES.「下载最新版本」在「全局引擎设置」之上的顺序不受影响 |

平台约束与既有条件：

- 普通应用无法静默卸载其它应用，系统卸载界面是唯一路径；`ACTION_DELETE` 在 `minSdk 26` 至当前 API 都可用，工具页模块管理已使用同一写法。
- `REQUEST_DELETE_PACKAGES` 已在 [AndroidManifest.xml](../app/src/main/AndroidManifest.xml) 声明；模块包名均已在 `<queries>` 中登记，由 `ExternalEngineManifestQueriesTest` 守护，无需新增权限或包可见性。
- `combinedClickable` 长按自带系统触觉反馈，不再叠加 `MotionHaptics`；`pressSquish` 以 `charge = onLongClick != null` 配合长按蓄力与成立时弹回，弹窗内 `indication = null` 与 `combinedClickable` 兼容；长按与弹窗正文纵向滚动的手势竞争需真机确认。
- 弹窗位于 MainActivity 内，可继承 `ActivityResultRegistryOwner`；`ActivityResultLauncher` 走 `startActivityForResult` 路径并返回前台的时序需设备实测确认。
- 卸载宿主模块后其私有目录数据随系统卸载清除，包括旧版 MAGES.、Minori 宿主的存档，以及新版宿主尚未迁移或因游戏目录写不了而暂存的存档；游戏目录内的存档不受影响。不增加应用内额外警告。卸载成功后返回前台的新一轮状态先显示缺包，更新查询会因缺包跳过，不会残留「模块有新版本」提示；取消卸载同样会走既有 RESUME 刷新（先发本地状态，查更完成后补回更新提示）。

## 4. 测试与验收

JVM：

- `ExternalModuleStatusTest`：覆盖 `installed` 与 `canUninstall`——缺包、已安装可用、单包单模块过旧（允许卸载）、同包 Ren'Py 变体（已装 10100/10199 仅 8.5.0 行可卸载；10200 仅 8.5.3 行；10000 两行均不可；7.7.1、8.6 按单包单模块判定）、系统不支持（预读后 `installed` 有值但 `canUninstall=false`，沿用现有包装模块模拟 SDK 的写法，如传 30 模拟支持、29 模拟不支持）；现有安装/更新、lookup 次数断言不回归。
- `ExternalEngineLauncher` 相关测试：app 单测未配置 Robolectric / `returnDefaultValues`（只有 `:engine` 配置了），JVM 不能直接构造 Android `Intent`。`buildUninstallIntent` 的 action、包 URI 与 `EXTRA_RETURN_RESULT` 断言放到设备用例；JVM 继续覆盖纯规则，不改动 `ExternalModuleTarget.url` 的既有断言。
- `tools/` 四个脚本作为回归门禁：`check-hardcoded-ui-strings.py`（复用 `engine_module_management_uninstall` / `engine_module_management_uninstall_failed` 现有三语文案，无需新增 key）、`check-dialog-actions.py`（不改弹窗底部动作）、`check-motion-boundaries.py`（`AppNavItem` 已在 OWNERS 名单，新增长按手势不触发新豁免）、`check-shelf-book-boundaries.py`（不涉及拟改文件，仅确认无回归）。

设备（隔离包 `com.tyranor.next.ethornelltest`）：

- 前置：设备上已安装独立宿主 APK（如 EasyRPG 宿主，满足最低 versionCode；不是隔离包自带），测试使用隔离包运行。新用例独立成类或使用独立 opt-in 参数（如 `external_module_uninstall_test`），避免与 `ExternalModuleEntryDeviceTest` 的 Godot 缺装前置及 `external_module_test` 冲突；若经 MainScreen 渲染，按 `MainEngineUpdateDeviceTest` 通过 `MotionDeviceAcceptance` 校验 opt-in 与隔离 applicationId；模块带更新源时打开引擎页会发起查更，按 `MainEngineUpdateDeviceTest` 的方式用 `testHttpRoundTrip` 模拟响应，避免真实网络请求。用例沿用 `ActivityMonitor` 方式拦截 `ACTION_DELETE`，断言 action、目标包 URI 与 `EXTRA_RETURN_RESULT`，不实际卸载；长按用 Compose `performTouchInput { longClick() }` 触发，并确认普通点击正常、未安装/内置条目长按不触发。`ActivityResultLauncher` 的 `startActivityForResult` 路径能否被 `ActivityMonitor` 拦截需设备实测；系统不支持与同包变体的门控由 JVM 用例覆盖（真机无法同时安装同一包的两个版本）。新用例运行条件登记到 [androidTest 说明](../app/src/androidTest/README.md)。
- 真机手测：安装 EasyRPG → 长按条目 → 系统卸载确认中取消 → 仍显示已安装，且查更完成后恢复原有更新提示 → 再次确认卸载 → 返回引擎页显示「模块未安装」、更新提示消失 → 重装恢复；Ren'Py 8.5.3 与同包 8.5.0 条目只在实际安装版本行可长按；深浅色、手机与平板布局核对；核对长按与弹窗滚动的手势竞争、系统是否出现额外厂商提示。
- 文档：同步更新 SPEC、ARCHITECTURE、[统一接入方案](外置APK引擎模块下载与更新统一接入方案.md)的卸载动作说明、[ui-components 规范](standards/ui-components.md)的 `AppNavItem` 参数说明；[docs/README.md](README.md) 索引已补。

## 5. 已确认决策

1. 长按后弹窗保持打开，系统卸载返回前台后刷新条目与状态；取消卸载时弹窗与已安装判断不变，远端更新提示按既有刷新语义在查更完成后恢复。
2. 同包多版本只在模块版本区间接受当前已安装 versionCode（`versionCodeError == null`）的条目启用长按；单包单模块已安装（含过旧）允许；同包但在区间外（含低于最低版本的旧变体）不启用；系统不支持一律不启用；同包判定按全量注册表分组。
3. 不增加应用内二次确认或额外警告，依赖系统卸载界面的原生确认与提示。
4. 卸载入口只做引擎页模块弹窗长按，不扩展到设置页 `ExternalHostStatusRow`。
5. `ExternalModuleStatus` 改为 `internal` 并继续持有 internal 的 `InstalledPackage`；卸载 Intent 只接受注册表模块对象（`internal`，校验注册表成员），Intent 断言放在设备用例，JVM 不直接构造 `Intent`。
6. `AppNavItem` 长按新参数放在 `onClick` 之前，`onClick` 保持末位以免破坏现有尾随 lambda 调用。

## 6. 实施与验收记录（2026-12-24）

- 自动化：`ExternalModuleStatusTest` 11 项通过（新增 7 项）；全量 `:app:testDebugUnitTest` 3,536 项（0 失败、0 错误、4 跳过）；`:app:lintDebug` 0 errors / 572 warnings / 10 hints，改动文件无新增告警；`tools/` 四个检查脚本均 0 violations；三语言 `engine_module_management_uninstall` / `engine_module_management_uninstall_failed` key 一致复用。
- 设备（Pixel_10a 模拟器，Android 17 / API 37，隔离包 `com.tyranor.next.ethornelltest`；设备已安装独立 EasyRPG 宿主 0.1.2 / versionCode 1002）：`ExternalModuleUninstallDeviceTest` 使用 `-e external_module_uninstall_test true` 运行，2/2 通过。用例经 `testHttpRoundTrip` 模拟查更，`ActivityMonitor` 拦截 `ACTION_DELETE` 断言 action、`package:com.tyranor.next.easyrpg` 与 `EXTRA_RETURN_RESULT=true`，取消后弹窗仍在且条目仍为已安装；内置条目长按不发出卸载请求。
- 真实界面走查（同模拟器）：长按 EasyRPG 弹窗条目拉起系统「Uninstall this app? Tyranor EasyRPG」界面；取消返回后弹窗保持并显示「已安装 0.1.2 · 最新 0.1.5」；确认卸载后弹窗条目变为「模块未安装」且「下载最新版本」消失；重装 0.1.2 后返回引擎页恢复已安装与更新提示。
- 边界：手机形态由模拟器覆盖，未在实体手机复测；系统不支持与同包 Ren'Py 变体门控由 JVM 用例覆盖，未在设备上构造。
