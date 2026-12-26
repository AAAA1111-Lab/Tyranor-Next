# QLIE 宿主启动协议

主 App（Tyranor Next）与 QLIE 外置宿主（`SIRENA-Core/Tyranor-Next-QLIE`）之间的启动约定，协议版本 `1`。主 App 侧实现见 [QlieExternalEngineModule](../app/src/main/java/com/tyranor/next/core/engine/external/QlieExternalEngineModule.kt) 与 [QlieSettings](../app/src/main/java/com/tyranor/next/core/settings/QlieSettings.kt)。

目标是新增或修复作品兼容只需更新宿主 APK；主 App 只负责通用封包识别、配置与显式拉起，不维护作品清单、密钥或可执行文件名。

## 1. 组件

| 项目 | 值 |
| --- | --- |
| 包名 | `com.tyranor.next.qlie` |
| 唯一 exported 入口 | `com.tyranor.next.qlie.QlieLaunchActivity` |
| 运行 Activity | `com.tyranor.next.qlie.QliePlayerActivity`（`exported=false`、`process=":game"`、`singleTask`） |
| Action | `com.tyranor.next.qlie.action.RUN` |
| `versionCode` | 主 App 最低要求 `1`（宿主首个接入版本 `0.1.0`），并校验官方发布签名证书 SHA-256（拒绝同包名非官方 APK） |
| Release | 标签 `v<版本>`，资产名固定 `Tyranor-Next-QLIE.apk` |

宿主不声明 `MAIN` / `LAUNCHER`，不提供独立桌面图标与内置游戏库。主 App 使用显式组件启动，宿主自行申请读取游戏目录所需的共享存储权限（Android 11+ 为所有文件访问权限）。

## 2. Intent extras

前缀统一为 `com.tyranor.next.extra.`，与 Minori / AGE 外置宿主保持一致。

| 名称 | 类型 | 必带 | 语义 |
| --- | --- | --- | --- |
| `PROTOCOL_VERSION` | int | 是 | 当前为 `1`；大于 `1` 提示更新宿主，小于 `1` 或缺失拒绝启动 |
| `ENGINE` | String | 是 | 固定 `qlie` |
| `GAME_ID` | String | 是 | 主 App 游戏库条目标识（用于日志诊断，并在携带 `EXIT_TOKEN` 时作为退出回执配对键，不参与存档路径计算） |
| `GAME_NAME` | String | 是 | 游戏显示名，最长 200 字符，可为空串 |
| `GAME_DIR` | String | 是 | 游戏目录规范化绝对路径（须位于 `/storage/` 下且排除 `Android/data` 与 `Android/obb`） |
| `SETTINGS_JSON` | String | 是 | 扁平 JSON 对象，见第 3 节 |
| `LOCALE` | String | 是 | 主 App 界面语言的 BCP 47 标签（如 `zh-CN`、`ja`、`en`），用于宿主提示弹窗与局内控制面板语言 |
| `EXIT_TOKEN` | String | 否 | 受管理启动时由主 App 生成的 128 位随机 UUID（开启外置存档重定向时下发）；宿主在引擎会话彻底停止或启动失败取消后原样回传 |
| `EXIT_CALLBACK_PACKAGE` | String | 否 | 接收退出回执的主 App 包名（须为 `com.tyranor.next` 或 `com.tyranor.next.*`），与 `EXIT_TOKEN` 成对出现 |

## 3. `SETTINGS_JSON`

| 字段 | 类型 | 默认 | 宿主语义 |
| --- | --- | --- | --- |
| `externalSaveRedirect` | boolean | `true` | 为 `true` 时优先将存档写入 `<GAME_DIR>/SaveData/`（沿用已有大小写目录名，与宿主 `findChildCaseInsensitive` 及主 App 统一存档管理一致，并一次性无损迁移宿主私有旧档）；不可写或为 `false` 时写入宿主私有 `filesDir/games/<key>/`（不属于统一存档管理范围） |
| `unlockGalleryLogs` | boolean | `false` | 临时解锁鉴赏：仅在内存中解锁 CG/场景鉴赏日志，不改写磁盘存档 |
| `pcSystemDataFile` | string | `""` | 仅在 `unlockGalleryLogs` 为 `true` 时生效：经 SAF 选中的共享存储 PC 版 `SystemData.dat`（`IMOSYSDATA12`，≤ 32 MiB）路径；宿主校验并暂存只读副本后在内存中叠加，留空时仅做日志解锁（不自动读取 `pcsavedata/`） |
| `audio` | boolean | `true` | 为 `false` 时以静音模式启动会话（`muted = true`） |
| `floatingControls` | boolean | `true` | 是否显示局内 `···` 悬浮球控制入口；为 `false` 时隐藏悬浮球与虚拟手柄并使用直接触控 |
| `fontFile` | string | `""` | 共享存储中自定义字体绝对路径（`.ttf`/`.otf`/`.ttc`，≤ 32 MiB）；宿主校验格式后复制到私有目录缓存并覆盖默认字体，空串或无效路径回退默认字体 |

开启「显示悬浮球」后，触屏/模拟鼠标切换与虚拟手柄开关仍在宿主局内悬浮球面板中即时切换。

## 4. 后台复拉与退出

- 宿主记录上次启动的 `(canonicalGameDir, resolvedFontPath, resolvedSystemDataPath, canonicalSettingsJson)` 指纹。
- `:game` 进程仍在且指纹一致时直接将原会话带回前台，不重启游戏；目录或设置变化时结束旧 `:game` 进程后按新参数重开。
- 主 App 每次受管理启动都会生成新的 `EXIT_TOKEN`，并在同一 `GAME_ID`（URI）下同时保留多个未退休令牌。同指纹复拉复用既有 `:game` 会话时，宿主必须把本次携带的 `(EXIT_CALLBACK_PACKAGE, GAME_ID, EXIT_TOKEN)` 追加到该活动会话的去重令牌集合中，**不得覆盖或丢弃**此前已绑定的 `EXIT_TOKEN`。
- 局内选择「返回 TYN」、双击返回键、游戏自行退出，或在目录/设置变化导致切游戏重启并确认旧 `:game` 进程结束后，宿主必须针对该已停止会话关联集合中的**全部** `(EXIT_CALLBACK_PACKAGE, GAME_ID, EXIT_TOKEN)` 逐一向对应 `EXIT_CALLBACK_PACKAGE` 的 `com.tyranor.next.core.game.save.sync.ExternalLaunchExitReceiver` 发送显式广播 `com.tyranor.next.action.EXTERNAL_LAUNCH_EXITED`（携带 `ENGINE="qlie"`、`GAME_ID` 与各自 `EXIT_TOKEN`），避免只回执最新令牌而遗留旧运行标记。若本次启动在并入活动会话之前即校验失败或被取消，则仅回执该次失败启动自身的 `EXIT_TOKEN`，保留原活动会话的令牌集合直到其真正停止。
- 主 App 校验 `GAME_ID` + `EXIT_TOKEN` 精确匹配后即时解除对应外置运行标记（已退休令牌重复到达时静默无操作）；若宿主仍在后台存活或被系统强杀未触发回执，主 App 保留持久运行标记并由存档管理页的「确认已退出外部游戏」兜底。

## 5. 扫描规则

主 App 的 `QliePackProbe` 仅按数据结构识别：收集根目录与 `GameData/` 一级子目录下的 `.pack` 文件（不区分大小写，不含目录），按「`data<数字>.pack` 数字升序优先，其余 `.pack` 按小写文件名升序」排序，跳过已知或实际长度小于 28 字节的短文件（不消耗探测额度），最多探测前 **16** 个长度 ≥ 28 字节的候选文件末尾 28 字节，确认存在 `FilePackVer1.0` / `2.0` / `3.0` / `3.1` 尾标、有效条目数（`1..1_000_000`）与合法索引偏移（`0 ≤ indexOffset < fileSize - 28`，始终以真实文件长度校验）。若有效封包排在已探测的前 16 个正常大小候选之后，则本次扫描不会识别该目录。
