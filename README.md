<p align="center">
  <img src="screenshots/index1.png" alt="Tyranor Next" width="900" />
</p>

<p align="center">
  一款安卓原生的多内核模拟器 - 具体功能与兼容边界见 <a href="SPEC.md">SPEC.md</a>。
</p>

圣诞版桌面名称为 Tyranor Xmas，默认使用圣诞图标，保留经典图标选项。升级后首次启动会临时展示「游戏画框」主题，下次冷启动恢复原配置。

<p align="center">
  <img src="https://img.shields.io/badge/QQ%E7%BE%A4-364439133-1EBAFC" alt="QQ群">
  <a href="https://t.me/tyranornext"><img src="https://img.shields.io/badge/%E9%A3%9E%E6%9C%BA%E9%A2%91%E9%81%93-@tyranornext-26A5E4?logo=telegram&logoColor=white" alt="飞机频道"></a>
  <a href="https://github.com/SIRENA-Core/Tyranor-Next/releases"><img src="https://img.shields.io/github/v/release/SIRENA-Core/Tyranor-Next?color=blue" alt="release"></a>
  <a href="https://github.com/SIRENA-Core/Tyranor-Next/blob/main/LICENSE"><img src="https://img.shields.io/github/license/SIRENA-Core/Tyranor-Next?color=blue" alt="license"></a>
</p>


默认主题界面（浅色）
<p align="center">
  <img src="screenshots/index2.png" alt="Tyranor Next" width="900" />
</p>

多种不同风格主题（旧截图，不包含深浅色模式对比与新主题）
<p align="center">
  <img src="screenshots/index3.png" alt="Tyranor Next" width="900" />
</p>

多种个性化设置（部分展示）
<p align="center">
  <img src="screenshots/index4.png" alt="Tyranor Next" width="900" />
</p>

更多拓展功能（部分展示，第三方插件支持见 [docs/第三方APK运行时模块接入指南.md](docs/第三方APK运行时模块接入指南.md)）
<p align="center">
  <img src="screenshots/index5.png" alt="Tyranor Next" width="900" />
</p>

画面超分（共用画质滤镜链，历史配置截图；原理、接入范围与验证边界见 [画质滤镜说明](docs/graphics-filters.md)）

SoftPAL、Ethornell / BGI、FVP 支持在引擎设置和单游戏设置中启用画质滤镜，默认关闭。SoftPAL 处理原始帧，保留整数倍缩放。BGI 和 FVP 处理引擎的窗口输出。窗口像素总数超过 1920×1080且启用 VN-SR 时，宿主会请求半宽半高的缓冲，再放大 2 倍，文字也会一起处理。

<p align="center">
  <img src="screenshots/index6.png" alt="Tyranor Next" width="900" />
</p>

## 感谢各位贡献者们！一起成为光吧！

<a href="https://github.com/SIRENA-Core/Tyranor-Next/graphs/contributors">
  <img src="https://contrib.rocks/image?repo=SIRENA-Core/Tyranor-Next" />
</a>

## 支持范围

### 引擎与游戏类型

| 游戏类型                 | 典型识别特征                                                              | 运行环境 |
| -------------------- | ------------------------------------------------------------------- | --- |
| Kirikiri / Kirikiri2 | `.xp3`、`startup.tjs`                                                | 内置引擎 |
| ONScripter           | `nscript.dat`、`.nsa`                                                | 内置引擎 |
| Artemis              | `system.ini`、`.pfs`                                                 | 内置引擎 |
| SiglusEngine         | `Gameexe.dat`/`Gameexe.ini`、`Scene.pck`（根或 `Data/`）                | 内置引擎 |
| RealLive             | 有效的 `SEEN.TXT`（检查全部 10,000 个目录项），或 `Gameexe.ini` + 非空 `SEEN####.TXT` | 内置引擎 |
| AVG32                | `Gameexe.ini` + `SEEN.TXT`（`PACL`）或 `SEEN###.TXT`（`TPC32`）          | 内置引擎 |
| UK2（PC-98）          | `UK2.CFG`、`*.MES`（`<< UK2 TEXT Ver1.00 >>` 头）                       | 内置引擎 |
| FVP                  | `*.hcb`/`*.bch` 脚本、`graph.bin`/`voice.bin` 等资源包                   | 内置引擎 |
| CMVS                 | `data/pack/script.cpz` + `start.ps3/ps2/pss`，可在单游戏引擎设置指定启动配置 | 内置引擎 |
| System35             | `*.ALD`（`SA.ALD` 等；根目录或 `GAMEDATA/`）、`System39.ain`/`System39.ini`/`*.wai`/`*.bgi`/`*.alk` | 内置引擎 |
| System4              | `System40.ini` 或 `AliceStart.ini`（根目录；`*.ain` 为辅助特征）                    | 内置引擎 |
| SystemNNN            | 游戏目录下的 `spt/sys.spt`（不区分大小写）                            | 内置引擎 |
| Ethornell / BGI      | 根目录的 `system.arc` 或 `system.<语言>.arc` 含 BGI 启动脚本 `ipl._bp` | 内置引擎 |
| SoftPAL              | `data/archive.dat`；根 `archive.dat`/`Script.src`；根 `data.pac`/`csv.pac` + 根 `koikake.exe`、根 `PAL.dll` 或根下 `dll/Pal.dll`；`File/Text/Mem/Point.dat` 至少三类。已有引擎的判据优先 | 内置引擎 |
| YU-RIS               | `yscfg.dat`、`pac/*.ypf`、`YS*.DLL`、`.ymv`                          | 外置 APK 引擎模块 |
| CatSystem2           | `config/startup.xml`、`*.int`、`*.cst`、`*.hg3`、`*.kcs` 等组合         | 外置 Winlator（仅限扫描入库） |
| TyranoBuilder        | `index.html`、`tyrano/`                                              | 内置引擎 |
| EasyRPG              | RPG Maker 2000／2003 的 `RPG_RT.ldb` + `RPG_RT.lmt`，或 EasyRPG 格式的 `Easy_RT.edb` + `Easy_RT.emt`（同一根目录，文件名不区分大小写） | 外置 APK 引擎模块 |
| RPG Maker XP         | `.rgssad`、`Game.ini` + `Data/*.rxdata`                              | 外置 APK 引擎模块 |
| RPG Maker VX         | `.rgss2a`、`Game.ini` + `Data/*.rvdata`                              | 外置 APK 引擎模块 |
| RPG Maker VX Ace     | `.rgss3a`、`Game.ini` + `Data/*.rvdata2`                             | 外置 APK 引擎模块 |
| mkxp-z               | 用户选择/内部别名 `internal.mkxp-z`                                         | 外置 APK 引擎模块 |
| RPG Maker MV         | `www/`、`js/rpg_core.js`                                             | 内置引擎 |
| RPG Maker MZ         | `www/`、`js/rmmz_core.js`                                            | 内置引擎 |
| VN                   | `globalData.vndata`                                                 | 内置引擎 |
| WebOther             | 通用 `index.html` 网页游戏                                                | 内置引擎 |
| Ren'Py               | `.rpa`、`game/script.rpy`、`game/options.rpy`、`renpy/` + `.rpy/.rpyc` | 外置 APK 引擎模块 |
| Ruffle / Flash       | 顶层 `.swf`；根 `index.html/index.htm` + 唯一 SWF 的叶子目录                   | 外置 APK 引擎模块 |
| Godot 3 / 4          | 共享存储中每个游戏目录放一个小写 `.pck` 游戏包，按文件头区分大版本 | 外置 APK 引擎模块 |
| MAGES.（impacto）    | 按精确大小写识别 profile，规则优先取自已安装的宿主：上游 profile 看根目录条目（如 `mo6tw` 的 `SYSTEM.CPK`、`SCRIPT.cls`），Windows／Steam 版《秋之回忆6》看根目录 `game.exe` 与 `data/` 里的 `script.cpk`、`mes00.cpk`，Steam 版 STEINS;GATE 看 `Game.exe` 与 `USRDIR/` 里的 `script.mpk`、`system.mpk`；像 MAGES. 但没有 profile 的目录列为「暂不支持」，可尝试运行 | 外置 APK 引擎模块 |
| ShiinaRio            | 根目录同时有 `RIO.INI` 和 WARC 1.0–1.7 的 `.war` 封包（文件名不区分大小写） | 外置 APK 引擎模块 |
| AGE                  | 根目录存在 `S4IC` 头的 `SYS4INI.BIN`（排除 `XSYS4`）；匹配宿主 `tyn/profiles.json`（回退内置 13 作品）或同目录含 `.alf` 封包 | 外置 APK 引擎模块 |
| Majiro               | 游戏根目录有 Majiro V1/V2/V3 格式的 `.arc` 或 `start.mjo` | 外置 APK 引擎模块 |
| Minori               | 根目录存在 `scr.paz` 与至少 2 个伴生核心 `.paz`（`bg/sys/bgm/voice/se/mov/st.paz`，忽略大小写），且全部通过 PAZ（v1+ 36 字节 / v0 4 字节）XOR 与 8 字节对齐头部校验 | 外置 APK 引擎模块 |
| N2System             | 优先匹配宿主清单，未安装时使用内置表。具备脚本和配套资源的表外目录标注为未验证，可尝试启动，不保证可玩 | 外置 N2System 宿主 APK（Android 11+，[v0.1.0](https://github.com/SIRENA-Core/Tyranor-Next-N2System/releases/tag/v0.1.0) 起，可在引擎页获取和检查更新）。全局与单游戏引擎设置可调画面拉伸、帧率上限、交换手柄确认 / 取消键与渲染后端偏好 |
| PSP                  | `.pbp`、`.cso`、`.iso`、`.chd`                                         | 外置模拟器 |
| Nintendo Switch      | `.nsp`、`.xci`、`.nca`、`.nro`                                         | 外置模拟器 |

- **内置引擎**随应用提供，无需另行安装。
- **外置 APK 引擎模块**需单独安装。可从引擎页、模块设置或游戏操作打开外部下载链接，启动时缺少模块也会提供获取入口。支持更新检查的模块会显示「下载最新版本」，点击打开项目发布页。安装后返回应用会重新检查版本。
- **外置模拟器**需单独安装，启动游戏时会跳转到对应的模拟器。

### 平台与文件要求

- Android 8.0（API 26）及以上。
- 当前原生引擎库仅提供 `arm64-v8a`，设备需为 64 位 ARM 架构。
- 游戏目录需位于 Android 可访问的本地存储，并通过系统文件选择器（SAF）授权。需要直接读取共享存储的引擎会在权限不足时引导授权：Android 8–10 使用系统的应用存储权限，Android 11 及以上使用「所有文件访问」。Android 10 的「下载」入口可通过 MediaStore 解析已索引的本地游戏目录。
- 实际兼容性取决于游戏使用的引擎版本、封包/加密方式和脚本特性；特殊修改版可能需要调整引擎设置或补丁。

### 游戏名称语言

在「应用设置 → 语言」下方选择「游戏名称语言」，默认为「本地名称」，通常是文件夹或文件名，部分引擎会读取游戏内的标题。也可以跟随应用语言，或选择简体中文、繁体中文、日文、英文、罗马音。本地名称、译名和自定义名称都能搜索，游戏文件夹不用改名。

点开游戏 →「数据刮削」，选中封面时会一并保存该作品可用的多语言名称。游戏页的云朵按钮可批量刮削。两种操作都遵循「设置 → 刮削设置」中的「刮削封面时获取多语言名称」开关（默认开启）。

使用「本地名称」也会获取译名，方便以后切换语言或搜索。批量刮削时，已有封面但没有在线名称的游戏也会补名；单款保存失败会计入失败数，其余游戏继续处理。

「刮削设置 → 批量补全游戏名称」按每款游戏的显示语言判断缺失。想尽量补齐所有支持的语言（包括 Steam 的英文和繁体中文），请使用默认的「本地名称」。单游戏设置优先于全局设置：例如某款游戏单独指定了英文且已有英文名，即使缺少繁体中文名也会跳过。可在「名称修改」中将该游戏改回「跟随全局」或「本地名称」。

未萌 NextMoe 有时会给同一种语言提供多个译名。单款游戏选好封面后，可以为每种有多个译名的语言选一个，再点「确定」。批量刮削会自动选择，其他译名也能搜到这款游戏。

升级时保留原有名称。首次选择缺少名称的语言时可选择批量补全，也可以稍后到「设置 → 刮削设置」中单独补全或刷新名称。长按游戏 →「名称修改」（书架中为「管理 → 名称修改」）可查看刮削结果、单独指定显示语言、编辑或恢复各语言名称。自定义名称始终优先，清空后跟随语言设置。

### 诊断日志

RPG Maker MZ 开启存档互通后，应用在游戏的 `save/` 与当前生效的存档目录之间自动转换标准档和 Tyranor 存档。缺少 `global` 索引时可从进度补全基础列表信息，但无法还原缺失的插件截图等自定义数据。

游戏移动、改名或从库中移除后，多语言名称、时长、设置、封面、书笺和独立存档仍保留在「工具 → 游戏档案」。长按游戏选择「关联档案」（书架布局先打开游戏的书，再进「管理」）可以恢复到新位置的游戏，也可以在「游戏档案」中导出为 ZIP 或永久删除。若两边的名称资料不同，可选择保留哪一份，另一份会留在离线档案里。

回退到旧版再升级时，应用会尝试从已保存的备份恢复名称。离线档案按档案 ID 和游戏资料核对，避免把同路径另一款游戏的译名带回来。

在「工具 → 日志诊断工具」可查看近期应用错误、内置引擎故障和可用的崩溃记录。列表支持按来源、级别和时间筛选，启动诊断 ID 可串联同一次启动的记录。日志仅保存在本机，最多保留 7 天，应用私有诊断文件总上限为 32 MiB。可手动导出脱敏 ZIP 或清空记录；并发轮转导致列表无法完整读取时可重试，不会将读取失败显示为空记录。诊断不包含全量原生日志，外置播放器的运行期错误仍需由对应应用提供。 [诊断范围](SPEC.md#诊断日志)

## 参与贡献

欢迎参与项目开发与维护！

在提交 Pull Request 前，请先阅读务必阅读遵守 [贡献指南](./CONTRIBUTING.md)。
如果不符合贡献指南的要求，可能会被拒绝合并。
代码务必符合项目整体风格，避免引入新的问题。
提交前请务必使用项目内AGENTS.md文件内的审核方式进行提交前审核。
如果代码一眼丁真，一定拒绝合并。

## 技术架构

开发与维护文档：[仓库规范](AGENTS.md) · [架构说明](ARCHITECTURE.md) · [功能规格与验收清单](SPEC.md) · [领域术语](CONTEXT.md) · [内置引擎宿主接入指南](docs/内置引擎宿主接入指南.md) · [变更记录](CHANGELOG.md)。专题方案与 `.archify/` 图表保留其生成时的上下文；当前实现以源码及上述架构/规格说明为准。


## 可视化文档

`.archify/` 下随仓库提供一组基于当前代码生成、经自动化校验（schema 校验 + 真实浏览器渲染检查）的交互式图表：均为自包含 HTML，浏览器直接打开即可缩放、检索/聚焦节点、切换深浅主题并导出图片；每个目录内同时保留可编辑的 `candidate.json` 源数据与校验回执，可配合 archify skill 重新渲染。

| 图表 | 类型 | 覆盖内容 |
| --- | --- | --- |
| [系统总览](.archify/架构图-系统总览-20261006-022735/architecture-overview.html) | 架构图 | 三层架构、主进程 / 引擎进程族边界、外置模块与模拟器、在线服务集成 |
| [引擎运行时与原生插件体系](.archify/架构图-引擎运行时-20261006-022735/architecture-engine-runtime.html) | 架构图 | 插件供给链、宿主与 JNI 桥接、预编译运行库、Rust XP3 与 Web 壳 |
| [应用功能地图](.archify/功能图-应用功能地图-20261006-022735/architecture-feature-map.html) | 功能图 | 六大功能域 × 18 项能力及对应实现组件 |
| [游戏扫描与入库流程](.archify/流程图-游戏扫描入库-20261006-022735/workflow-scan-import.html) | 流程图 | SAF 授权、目录遍历、引擎识别优先链、差量合并与 Room 落库 |
| [游戏启动编排流程](.archify/流程图-游戏启动编排-20261006-022735/workflow-launch-orchestration.html) | 流程图 | 四级分流（安卓 / 模拟器 / 外置模块 / 内置引擎）与启动前确认 |
| [KiriKiri 启动请求时序](.archify/时序图-KiriKiri启动-20261006-022735/sequence-kirikiri-launch.html) | 时序图 | 插件保障 → SAF 镜像 → Intent → JNI 桥接 → TVP 就绪全链路 |
| [游戏库数据与封面管线](.archify/数据流图-游戏库与封面-20261006-022735/dataflow-library-covers.html) | 数据流图 | 采集、识别、Room 权威存储、prefs 镜像、封面缓存与消费方 |
| [RPG Maker MV/MZ 存档生命周期](.archify/生命周期图-存档互通-20261006-022735/lifecycle-save-interop.html) | 生命周期图 | 互通同步、格式转化、延迟回前台与中止等状态 |

## 构建

Gradle 首次打包时自动从 [krkrwgpu3-android Release](https://github.com/SIRENA-Core/krkrwgpu3-android/releases/tag/native-arm64-f0f97bd-11) 下载 arm64-v8a 的 `libkrkrwgpu3.so`，按[锁定的 SHA-256](gradle/krkrwgpu3.properties) 校验。可提前运行 `./gradlew fetchKrkrWgpu3Runtime`，详见[离线构建与更新](docs/standards/build-and-release.md#krkrwgpu3-运行库)。

SystemNNN 运行库按固定版本从 [SystemNNN-Emberfall Release](https://github.com/SIRENA-Core/SystemNNN-Emberfall/releases/tag/native-arm64-810a494-3) 下载 arm64-v8a 单库 `libsystemnnn.so`，按[锁定的 SHA-256](gradle/systemnnn.properties) 校验。可提前运行 `./gradlew fetchSystemNnnRuntime`，详见 [SystemNNN 运行库](docs/standards/build-and-release.md#systemnnn-运行库)。

本地打包 APK 或运行 App lint 前，按 [Siglus 运行库说明](engine/patches/siglus/README.md) 准备运行库产物。Android CI 与 Beta 发版在构建时从上游 `main` 编译 Siglus 运行库。

```bash
# 编译 Debug APK
./gradlew assembleDebug --no-daemon
```

产物位于 `app/build/outputs/apk/debug/`。应用层和引擎层均使用 Android SDK 平台 `android-37.2`。

CI 使用 JDK 17。Gradle Wrapper 9.9.3 与 AGP 9.5.3 使用 Build Tools 37.0.0，JNI 桥使用 NDK 30.0.16248370 与 CMake 4.1.2。Windows 使用 `./gradlew.bat`。JVM 回归运行 `./gradlew testDebugUnitTest --no-daemon`。SDK 安装与锁定 NDK r28 的流程见[构建配置](docs/standards/build-and-release.md#android-sdk-与原生工具链)，设备验收边界见 [AGENTS.md](AGENTS.md#构建)。除 krkrwgpu3、SystemNNN 与 Siglus 外，其余随包运行库使用仓库内的预编译文件。

## 目录结构

```
app/
├── src/main/java/com/tyranor/next/
│   ├── core/      功能抽象层：扫描、启动、引擎模块、封面、游玩状态、存档、补丁、拆封包、配置、授权、网络（各域共享 HTTP 层）、更新
│   ├── ui/        界面 UI 交互层：主界面、游戏页、设置页、弹窗、公共组件
│   └── theme/     Compose / Miuix 主题、色调、深浅色适配
├── src/main/assets/rtp/    App 自有 RTP 资源
├── src/main/nativeplugins/ 插件 manifest 与 app-only 插件源头
├── build/generated/assets/ 构建生成的 engine/ 共享脚本与 nativeplugins/ 插件资产（.zip.xz）
├── schemas/                Room schema（随代码提交）
└── src/{test,androidTest,releaseProbe}/ JVM、设备与 release probe 测试

engine/
├── src/main/java/          底层引擎宿主、桥接代码与运行时入口
├── src/main/cpp/           本地编译的 Native/JNI 与图形桥
├── src/main/assets/        底层引擎资源与共享引擎脚本源头
├── src/main/nativeplugins/ 共享 Native 插件 so 源头
├── src/main/jniLibs/       预编译原生运行库（arm64-v8a）
├── src/test/              JVM 回归与 Node Web 桥 harness
└── rust/                   XP3 解封包 Rust 源码（xp3 解析与 KSD mode-2 隐性解码；许可证见 LICENSE.usefulunpack）

buildSrc/、tools/、.github/workflows/  构建校验、工具与 CI
docs/、.archify/                     专题方案、审查记录与可视化
```

## 许可证

本项目基于 **GNU General Public License v3.0 或更新版本** 发布（GPL-3.0-or-later），详见 [LICENSE](LICENSE)。

`engine/` 引擎运行时基于 Tyranor 模拟器逆向重写，上游涉及 Kirikiroid2 / ONScripter 等 GPL-2.0 项目；本项目自身以 GPL-3.0-or-later 分发，衍生作品须遵循 GPL-3.0-or-later 条款，并随发行物提供完整源码。各随包引擎运行库与第三方依赖仍按各自许可证分发，详见下表及 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

| 运行库 | 上游 | 许可证 | 溯源与许可文本 |
| --- | --- | --- | --- |
| Siglus / RealLive / AVG32 / UK2 | [siglus_rs](https://github.com/xmoezzz/siglus_rs) | MPL-2.0 | [CI 构建来源与校验](engine/patches/siglus/README.md)、[许可文本](engine/src/main/assets/siglus-stage-size/LICENSE.MPL-2.0.txt) |
| FVP | [rfvp](https://github.com/xmoezzz/rfvp) | MPL-2.0 | [`1f0c279` 构建来源与校验值](engine/src/main/assets/licenses/fvp/upstream-source.txt)、[许可文本](engine/src/main/assets/licenses/fvp/MPL-2.0.txt) |
| Ethornell / BGI | [ethornell-rs](https://github.com/xmoezzz/ethornell-rs) | MPL-2.0 | [源码来源及许可](engine/src/main/assets/licenses/ethornell/upstream-source.txt)、[本地补丁](tools/ethornell/patches/README.md) |
| SoftPAL | [sena-rs](https://github.com/Weiss-UltimateSavior/sena-rs) | MPL-2.0 | [构建来源与校验值](engine/src/main/jniLibs/arm64-v8a/libsena.provenance.json)、[本地补丁](tools/sena/patches/0001-audio-master-mute.patch) |
| CMVS | [cmvs-rs](https://github.com/Weiss-UltimateSavior/cmvs-rs) | MIT OR Apache-2.0 | `tools/cmvs/` |
| SystemNNN | [SystemNNN-Emberfall](https://github.com/SIRENA-Core/SystemNNN-Emberfall)（固定单库 Release 拉取；原版 SystemNNN 由 tinyan 开发） | GPL-2.0-only | [对应源码及构建记录](engine/src/main/assets/licenses/systemnnn/ffmpeg-source.txt)、[归属与许可](engine/src/main/assets/licenses/systemnnn/upstream-source.txt) |
| System35 | [xsystem35-sdl2](https://github.com/kichikuou/xsystem35-sdl2) | GPL-2.0-or-later | `engine/xsystem35/BUILD.md`、`engine/xsystem35/licenses/` |
| System4 | [xsystem4](https://github.com/nunuhara/xsystem4) / [libsys4](https://github.com/nunuhara/libsys4) | GPL-2.0-or-later | `engine/xsystem4/BUILD.md`、`engine/xsystem4/licenses/` |
| Anime4K 着色器 | [bloc97/Anime4K](https://github.com/bloc97/Anime4K) | MIT | `engine/src/main/assets/anime4k/` |
| VN-SR C08 / C12 / C16 | [AAAA1111-Lab/VN-SR](https://github.com/AAAA1111-Lab/VN-SR) | MIT | [VN-SR滤镜集](docs/vnsr-filters.md) |

System35 / System4 的源码取自对应 fork（固定 commit），构建剧本、补丁记录与静态依赖（SDL2、freetype、libwebp、libsndfile 等）的完整许可证文本见上述 BUILD.md 与 `licenses/` 目录。

System4 运行时包含 libjpeg-turbo；依 IJG 许可要求，随分发文档声明：**This software is based in part on the work of the Independent JPEG Group.**（原文见 `engine/xsystem4/licenses/README.ijg`，许可说明见 `engine/xsystem4/licenses/libjpeg-turbo-LICENSE.md`）

## 致谢
- [Kirikiroid2](https://github.com/zeas2/Kirikiroid2): Kirikiroid2引擎
- **Tyranor 模拟器**：本项目引擎运行时与核心架构的逆向重写基础
- [Artemis-Compat](https://github.com/Weiss-UltimateSavior/artemis-compat)：自研兼容内核
- [siglus_rs](https://github.com/xmoezzz/siglus_rs)（MPL-2.0）：SiglusEngine / RealLive / AVG32 / UK2 的 Rust 重写与多平台移植，四个引擎的运行时
- [rfvp](https://github.com/xmoezzz/rfvp)（MPL-2.0）：FVP 引擎的 Rust 重写与多平台移植，FVP 运行时
- [sena-rs](https://github.com/Weiss-UltimateSavior/sena-rs)（MPL-2.0）：SoftPAL 引擎的 Rust 重实现与 Android 移植，SoftPAL 运行时；内嵌 MS PGothic 字体来源自上游（版权归 RICOH / RYOBI IMAGIX），随运行库按上游产物现状再分发
- [xsystem35-sdl2](https://github.com/kichikuou/xsystem35-sdl2)（GPL-2.0-or-later）：AliceSoft System 3.x 引擎的开源重实现（SDL2 移植），System35 运行时；依赖 [SDL2](https://github.com/libsdl-org/SDL) / [SDL2_mixer](https://github.com/libsdl-org/SDL_mixer)（zlib）、[freetype](https://freetype.org/)（FTL/GPLv2）、[libwebp](https://chromium.googlesource.com/webm/libwebp)（BSD-3-Clause）
- [xsystem4](https://github.com/nunuhara/xsystem4) 与 [libsys4](https://github.com/nunuhara/libsys4)（GPL-2.0-or-later）：AliceSoft System 4 引擎的开源重实现及其底层库，System4 运行时；Android 构建参考 [xsystem4-android](https://github.com/kichikuou/xsystem4-android)（kichikuou），仅作事实参考。依赖 [libsndfile](https://github.com/kichikuou/libsndfile)（LGPL-2.1-or-later，`xsystem4` 分支）等，见「许可证」
- **RinneMobile**：游戏扫描识别/SAF路径映射逻辑/独立存档映射/krkrwgpu3 等多个功能的参考与实现
- [Miuix](https://github.com/compose-miuix-ui/miuix)：设置界面组件库
- [Anime4K](https://github.com/bloc97/Anime4K):（bloc97，MIT）：KRKR 游戏画面实时超分（线条重建 CNN 着色器）
- [OnscripterYuri](https://github.com/YuriSizuku/OnscripterYuri): ONS引擎
- [UsefulUnpack](https://github.com/znso4pa/usefulunpack)（znso4pa，MIT）：XP3 / KSD 解封包 Rust 实现（`engine/rust` 的 `lib.rs` / `common.rs` / `ksd.rs` 来源，许可证见 `engine/rust/LICENSE.usefulunpack`）
- [corescript](https://github.com/rpgtkoolmv/corescript)（MIT）：RPG Maker MV引擎(TynMV-0.1)参考实现
- [@安音](https://www.pixiv.net/users/8182248) 感谢为本项目绘画的logo娘！
