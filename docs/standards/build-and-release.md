# 构建、授权与发版配置

改动 OAuth、构建参数或发版前，须先阅读本页对应章节。固定工具链、常用验证命令和版本规则见 [根规范的构建章节](../../AGENTS.md#构建)。

## Android SDK 与原生工具链

通过 Android SDK Manager 安装 `platforms;android-37.2`、`build-tools;37.0.0`、`ndk;30.0.16248370`、`cmake;4.1.2`、`cmdline-tools;24.0` 与稳定版 `platform-tools`。Android CI、Beta 发版和 macOS WebDAV 流程共用 [SDK 安装脚本](../../tools/install-android-build-sdk.sh)。脚本为后续 CI 步骤启用 Command-line Tools 24.0，Platform-Tools 通过稳定渠道安装，版本核对时为 37.0.3。

独立构建 Siglus 或 Ethornell、执行 Ethornell 或 SoftPAL 原生来源校验、构建设备 JNI 探针时，另装 `ndk;28.0.13004108`。设备探针可通过 `ANDROID_NDK_HOME` 指定 NDK。Beta 发版使用 Build Tools 37.0.0 的 `zipalign` 和 `aapt2` 检查最终 APK。 [原生构建链](../../ARCHITECTURE.md#6-资源与原生构建链)

## krkrwgpu3 运行库

本地、Android CI 和 Beta 发版共用 `fetchKrkrWgpu3Runtime`。每次在线构建时，Gradle 从 `https://github.com/SIRENA-Core/krkrwgpu3-android/releases/latest` 解析最新发布的 Release（标签须为 `native-arm64-*`，否则构建失败），匿名下载该 Release 的 arm64-v8a `libkrkrwgpu3.so` 与 `SHA256SUMS`，校验格式与 SHA-256 后写入 `build/krkrwgpu3-runtime/runtime.properties` 并生成编译期常量 `KrkrWgpu3RuntimeInfo.SHA256`；`NativeRuntimePack` 以该摘要复核解压缓存和 stamp。构建不再维护版本锁文件。内核发布由 [native-runtime 工作流](https://github.com/SIRENA-Core/krkrwgpu3-android/actions/workflows/native-runtime.yml) 手动触发，以 NDK 28.0.13004108、CMake 3.31.1 和构建平台 API 28 构建 C 组单库（运行最低 API 29）。许可见[引擎](https://github.com/SIRENA-Core/krkrwgpu3-android/blob/main/LICENSE)和 [Cubism Core](https://github.com/SIRENA-Core/krkrwgpu3-android/blob/main/third_party/CubismCore/LICENSE.md)。

运行 `./gradlew fetchKrkrWgpu3Runtime` 可提前准备内核。每次在线执行都会解析最新 Release；`build/krkrwgpu3-runtime/arm64-v8a/` 中的缓存符合该 Release 的 `SHA256SUMS` 时直接复用，无需重复下载，缺失或损坏时重新下载，校验通过后替换。`--offline` 不访问网络，按 `build/krkrwgpu3-runtime/runtime.properties` 校验并复用上次缓存；若缓存被删除（例如新克隆或手动删除 `build/krkrwgpu3-runtime/`），离线构建会因缺少元数据或库直接失败。APK 的 `assets/engine-runtime/krkrwgpu3.zip.xz` 仅包含内核单库。启动准备时按同一 SHA-256 复核解压缓存，切换运行库后重建。游戏启动无需下载。

发布内核前由维护者手动测试并核实 Release 的 `runtime.md` 与 `SHA256SUMS`；新的 `native-arm64-*` Release 会在下一次构建自动采用，无需手改宿主仓库。TYN 侧仍需完成下方成品检查和对应真机回归。应用内也可在 KRKR 全局引擎设置的「内核切换与更新」二级页查看最近三个包含 `libkrkrwgpu3.so` 的 Release（及其 SHA-256），选中并确定后后台下载，校验一致后切换到 `files/engine_runtime/krkrwgpu3_downloaded/` 并激活；APK 内置内核保留，可随时恢复。该页面的「导入本地内核」经 SAF 选取本地 so 文件后不做验证、原样替换激活，风险由用户自行承担。运行 `python3 tools/check-krkrwgpu3-runtime.py app/build/outputs/apk/debug/*.apk` 读取已解析元数据并检查成品的分片位置、库字节和 JNI 名称，拒绝混入 SDL3、旧图形桥或额外内核。Android CI 与 Beta 发版分别对 Debug、Release 执行此检查。跨双库与单库版本回退时必须整包切换，不能只替换同名内核。

### krkrwgpu3 渲染器

Debug 和 Release 共用构建时解析出的最新运行库。原生宿主要求 Android 10（API 29）及以上，默认使用 `wgpu`，通过 `EngineOutput` 在 SurfaceControl 子图层呈现；`SoftwareOutput` 支持显式 `software` 或 wgpu 初始化失败时的软件输出。内核 JNI 绑定 `org.tvp.nativehost.NativeEngineActivity` 和 `org.tvp.wgpu.*`，无需 SDL3 或旧的 GLES 图形桥。验证 wgpu 时检查 `Render backend initialized: wgpu` 与 `KR wgpu ready: Vulkan`，回退时检查 `wgpu unavailable before startup, falling back to software` 与 `KR software ready: native`，并确认画面、触摸和前后台恢复。

## SystemNNN 运行库

本地、Android CI 和 Beta 发版共用 `fetchSystemNnnRuntime`。Gradle 按 [gradle/systemnnn.properties](../../gradle/systemnnn.properties) 中的 `release` 标签从 [SystemNNN-Emberfall Release](https://github.com/SIRENA-Core/SystemNNN-Emberfall/releases/tag/native-arm64-810a494-3) 匿名下载 arm64-v8a 单库 `libsystemnnn.so`，并按同一文件锁定的 SHA-256 校验。来源与构建记录见 `engine/src/main/assets/licenses/systemnnn/ffmpeg-source.txt`（固定提交 `810a494…`，`Emberfall release` 与锁一致）和 `upstream-source.txt`。

运行 `./gradlew fetchSystemNnnRuntime` 可提前准备运行库，产物固定到 `build/systemnnn-runtime/arm64-v8a/libsystemnnn.so`。每次执行都按锁校验现有文件，摘要命中时直接复用且无需联网；缺失或损坏时重新下载并校验后替换，`--offline` 直接失败。APK 的 `assets/engine-runtime/systemnnn.zip.xz` 仅包含该单库。启动准备时 `NativeRuntimePack` 按 `BuildConfig.SYSTEMNNN_RUNTIME_SHA256` 复核已解压缓存，stamp 含该摘要，不符或应用升级后自动从 APK 重解压；游戏启动无需下载。

运行 `python3 tools/check-systemnnn-runtime.py` 核对锁、来源记录、库大小、SHA-256、ELF 类型与 JNI 导出；附加 `--apk <apk>` 检查成品不含 `lib/*/libsystemnnn.so`、恰有一个 `assets/engine-runtime/systemnnn.zip.xz` 且内层仅 `libsystemnnn.so`、字节与校验库一致。Android CI 与 Beta 发版分别对每个 Debug、Release APK 执行此检查。升级时核实 Release 的 `runtime.md` 与 `SHA256SUMS`，同步更新锁文件的标签和摘要以及来源/许可记录，并复核 JNI 保留规则；回退时同步切换锁、来源记录与运行库，不能只替换同名库文件。

## OAuth 配置

`HIKARINAGI_CLIENT_ID` 可由环境、`local.properties` 或 Gradle 属性提供（按此顺序取值）；它配置 OAuth 客户端，不应填写用户 token。

`BANGUMI_CLIENT_ID` / `BANGUMI_CLIENT_SECRET` 同理（Bangumi OAuth 令牌交换必须携带 client_secret，经 BuildConfig 注入、不入库；第三方使用者需在 bgm.tv/dev/app 自行注册，**应用回调地址必须登记为 `tyranornext://oauth/bangumi`**——授权为浏览器一次性网页流程，授权后浏览器跳转该 scheme，由 AppAuth 的 `RedirectUriReceiverActivity`（exported）接收并转发至应用内回调 Activity（exported=false）完成校验；不注册应用的用户可在应用内粘贴个人访问令牌，next.bgm.tv/demo/access-token 生成、无需应用凭据）。

`NEXTMOE_CLIENT_ID` 同理（未萌 NextMoe 为 Public Client + 强制 PKCE S256，不携带 client_secret；NextMoe 禁止自定义 scheme 与 `localhost`，在开发者控制台「用户登录」卡片开启后将回调地址登记为 **`http://127.0.0.1/callback`**，scope 勾选 `openid`、`profile`、`catalog:read`，应用运行期监听 `127.0.0.1:0` 临时环回端口接收回调并换码）。

## 测试安装与应用名

测试安装采用隔离包名 `TYRANOR_APPLICATION_ID=com.tyranor.next.ethornelltest`，避免覆盖正式安装；PowerShell 用 `$env:TYRANOR_APPLICATION_ID = 'com.tyranor.next.ethornelltest'`，操作后恢复。

`TYRANOR_APP_LABEL` 可按同一来源（环境/local.properties/Gradle 属性）注入 launcher 应用名占位符，应用默认回落 `@string/app_name`，两个桌面别名在圣诞活动开启时默认使用 `@string/desktop_name_xmas`。

根目录 `gradle.properties` 中的 `CHRISTMAS_EVENT_ENABLED=true` 统一控制桌面名称、默认入口的普通和圆形图标，以及启动主题。节后改为 `false` 并重新构建。单次构建可用 `-PCHRISTMAS_EVENT_ENABLED=false` 覆盖。经典图标和显式指定的名称始终保留。

## 行尾属性与旧检出恢复

补丁与两个受校验文件固定为 LF（`*.patch text eol=lf` 等，见根 `.gitattributes` 与各目录下的副本），
原因是 `git apply` 在 LF 源上遇到 CRLF 补丁会因上下文不匹配失败，而 provenance 记录的是索引字节的
SHA-256。属性只影响之后的检出，**不会重写已有工作区**。

旧检出的文件仍是 CRLF 时，先检查本地状态。只有确认目标路径没有暂存、未暂存或未跟踪改动，才可原地恢复。
有任何本地改动时，不要在原工作区执行 restore 或 renormalize：先按下方步骤备份，再在新的干净 worktree
完成 LF 迁移；原工作区保留不动。不要整仓重置：

```bash
# 先检查所有目标路径
git status --short -- \
  engine/xsystem4/patches engine/xsystem35/patches \
  tools/cmvs/patches tools/ethornell/patches tools/sena/patches \
  app/src/main/res/values/cmvs_profiles.xml \
  engine/src/main/cpp/ethornell_android.h

  # 仅当上面的 status 确认目标路径无任何改动时才运行以下命令。
# 五个补丁目录
git restore --worktree --source=HEAD -- \
  engine/xsystem4/patches engine/xsystem35/patches \
  tools/cmvs/patches tools/ethornell/patches tools/sena/patches

# 两个被 provenance 记录哈希的受检文件
git restore --worktree --source=HEAD -- \
  app/src/main/res/values/cmvs_profiles.xml \
  engine/src/main/cpp/ethornell_android.h
```

- `--worktree` 只写工作区，索引与暂存状态保持不变；目录里被 `.git/info/exclude` 忽略的未跟踪补丁
  不会被删。不要用 `rm -f <目录>/*.patch` 先删再检出：那会删掉用户自己放进去的未跟踪补丁，而且
  `git checkout HEAD -- <目录>` 会连索引一起重置，暂存内容无法由备份还原。
- **该命令只改写 git 认为已修改的文件。** 索引是 LF、工作区是 CRLF 且大小未变时，`git status`
  可能是空的，此时 `git restore --worktree` 与 `git checkout-index -f` **都不会重写**该文件：
  两条命令都受 stat 缓存支配，`checkout-index -f` 的 `-f` 只覆盖「已修改」判定，不绕过内容等价
  跳过（git 2.56 实测：索引 blob 无 CR、工作区 2 个 CR、`status` 为空时，两条命令执行后仍是 2 个 CR）。
  恢复后必须直接查字节，且只查受 LF 属性约束的已跟踪文件——目录里正常以 CRLF 检出的
  `README.md` 不该算失败：

  ```bash
  git ls-files -z -- '*.patch' \
    app/src/main/res/values/cmvs_profiles.xml \
    engine/src/main/cpp/ethornell_android.h \
  | xargs -0 grep -lU $'\r' || true        # 仍有输出 = 还是 CRLF
  ```

  对仍有输出的文件，必须先确认该文件**没有本地改动**（`status` 为空只说明 git 认为没改，
  不代表磁盘上是你想保留的内容），然后强制让 git 重新物化它。实测有效的是「删掉再 checkout」
  ——文件不存在时 git 不再做内容等价比较，会按当前属性写出 LF：

  ```bash
  # 逐个文件执行；不要对整目录 rm
  git status --short -- <文件>            # 必须为空，否则先按下面的本地改动分支备份
  rm -f -- <文件>
  git checkout -- <文件>                  # 按当前 .gitattributes 重新检出（LF）
  ```

  改完再按上面的 `grep -lU` 查一次，确认干净。`git cat-file blob :<文件> > <文件>` 也能得到
  索引字节（同样实测有效），但它绕过了 clean 过滤器写工作区，之后 `status` 会显示为已修改，
  需要再 `git add` 对齐索引；只在「删了又不想让 git 参与」时用。
- 如果这些路径上**有任何本地修改**，只备份，不在原工作区继续自动恢复。分别保存暂存差异、未暂存差异，
  并单独复制未跟踪文件；随后在新的干净 worktree 按上方通用步骤恢复 LF：

  ```bash
  git diff --cached -- <路径> > /tmp/index-before-restore.patch
  git diff -- <路径> > /tmp/worktree-before-restore.patch
  ```

  在新建的干净 worktree 中，按以下步骤规范索引和工作区。不要把这些命令用于原 dirty worktree。
  `--source=:0` 在 git 2.56 上会报 `could not resolve ':0'`，不要用：

  ```bash
  # 1) 干净 worktree：工作区回到索引内容；此时工作区 == 索引
  git ls-files -z -- <路径> | xargs -0 git checkout-index -f --

  # 2) 规范索引：clean 过滤把 CRLF blob 变成 LF
  git add --renormalize -- <路径>

  # 3) 把规范化后的索引写回工作区
  git ls-files -z -- <路径> | xargs -0 git checkout-index -f --
  ```

  原工作区保持不变。备份的暂存差异、未暂存差异和未跟踪文件只作为人工核对/移植输入；确认移植目标后再按
  原提交意图分别应用和暂存。不要把一个 diff 同时用于恢复工作区与索引。不要用 `git reset --hard`，那会连带丢掉其它文件的未提交改动。
- 恢复后先查 CR 字节再跑对应的 provenance 校验。**各引擎的校验器参数并不相同，不要互相套用：**

  | 引擎 | 静态校验 | 是否比对本地补丁哈希 | 严格来源校验入口 |
  | --- | --- | --- | --- |
  | Ethornell | `--local-static`（可加 `--apk` 校验 APK 内字节） | **否**（`local_patches` 只记录，不比对） | `--source-root` 或 `--fetch-source`，两者都会调用 `verify_source` |
  | CMVS | 默认路径即比对 | **是** | 无 |
  | Sena | `--local-static` | **是** | **无**（不支持 `--source-root` / `--fetch-source`） |

  对 Ethornell，`--local-static` 是**静态 ELF 与打包依赖闭包**门禁，不只是哈希核对：它强制要求
  `--ndk`（缺参直接拒绝，provenance-only 不算静态验收），并用该 NDK 的工具链解析运行库，检查
  ELF 头与 ABI、`PT_LOAD` 段按 **16 KiB** 页对齐、动态符号表包含宿主解析的必需符号、以及
  `DT_NEEDED` 依赖闭包落在允许清单内；此外才校验 provenance 里的 ABI、vendored 头哈希、
  `Cargo.lock` 哈希字段与运行库哈希，传入 `--apk` 时才额外校验 APK 内运行库字节与其依赖闭包。
  因此**即使运行库哈希正确**，缺必需符号、段对齐不足或依赖越界仍会让自动发版校验失败——
  别把哈希与清单检查当成完整门槛。
  只有 `--source-root` 或 `--fetch-source`
  会遍历源码并比对入库文件。Sena 只有静态路径且会比对本地补丁，因此补丁一旦被改成 CRLF 会直接
  报哈希不符——这也是它同样需要 `eol=lf` 的原因。不要把任一引擎的静态校验当成另一引擎的
  锁文件或补丁完整性门禁。
## 已知边界（不追，别再当待办重提）

以下几项是当前实现的有意取舍，改动它们需要单独评审，不要在一次构建链或引擎补丁 PR 里顺手改：

- **`--allow-unsynced-fork` 的产物不能作为发版来源。** 它只跳过「fork `master` 是否已包含固定 `FORK_COMMIT`」这项**来源可得性**校验，构建目标提交本身不变，因此不能说产物与 `BUILD.md` 记录的基线不同源。禁用它的理由是：该选项使**来源的持久可得性未经校验确认**——脚本没有验证过 fork 上能否长期取回该提交，别人可能无法据记录复现；即使实际上 fork 已包含它，这次构建也没有确认过。脚本会打印 warning，产物不得作为发版来源。**适用范围**：「目标仍是固定基线」只对默认目标、或显式用 `--ref` 指定 `FORK_COMMIT` 成立；若 `--ref` 指向别的提交，脚本会跳过应用宿主补丁并额外打印 warning——跳过应用不等于移除，若所选提交本身已含这些补丁，产物是否带 Android 宿主选项与引擎修复取决于该提交，此时产物与记录的基线不同，同样不能入库或发版。
- **`.gitattributes` 只影响之后的检出，不重写已有工作区。** 老 checkout 里的文件仍是 CRLF 时，按上文「行尾属性与旧检出恢复」人工处理；不要在构建脚本里加自动 `git checkout --`/`reset --hard` 去"修好"用户的工作区。
- **从干净 clone 直接 `assembleDebug` 会失败。** 两个校验任务的输入要求不同，别把前者通过当成两级输入都已就绪：`:app:verifySiglusRuntimePackSources` **只**检查清单里列出的库文件（siglus 为 `libsiglus.so`）是否存在于 `build/siglus-runtime/`（或 `SIGLUS_RUNTIME_DIR` 指向的目录），目录里只有库、没有 `siglus-provenance.json` 时它仍会通过；`:app:verifySiglusRuntimePackContainer` 依赖前者打包出的暂存容器，并额外要求 `siglus-provenance.json` 可被解析（缺失即失败），据此比对容器内 `libsiglus.so` 的 SHA-256，再用 NDK 的 `llvm-nm` 校验宿主解析的动态符号齐全。见 [Siglus 运行库构建说明](../../engine/patches/siglus/README.md)。CI 会准备；本地从零构建必须先做这一步，这是输入缺失而不是构建缺陷。
- **Ethornell 的 provenance 校验目前不比对补丁文件哈希。** 两种模式覆盖面不同：自动发版用的 `--local-static` 只比对运行库字节与 vendored ABI 头、检查源码清单结构以及清单里记录的两个 `Cargo.lock` 哈希字段是否自洽，**不遍历源码、也不读 `Cargo.lock` 文件本身**；只有 `--source-root` / `--fetch-source` 才遍历源码并逐文件比对（见上文「静态校验与严格来源校验」的区分）。注意严格模式的「逐文件」也**只覆盖 inventory policy 纳入的文件**：`tools/ethornell/verify_provenance.py` 的 `INVENTORY_POLICY`（`cargo-workspace-build-inputs-v1`）按 `EXCLUDED_PARTS`（`target`/`dist`/`raw`/`.git`/`testcase`/`reverse`/`out` 等目录）与 `EXCLUDED_SUFFIXES`（`.so`/`.zip`/字体/归档等）排除条目；被排除目录里若出现 `.rs`/`.sh`/`.h`/`.hpp`/`.toml`/`Cargo.lock` 会 fail-closed 要求复核，其余则不在比对范围内（例如 `raw/` 下的反向工程 C 源码刻意排除在 Rust 构建边界之外）。**该 fail-closed 检查只覆盖 `git ls-files --stage` 枚举到的跟踪文件**——未被 Git 跟踪或被忽略的文件（如 `--source-root` 工作区里的 `target/example.rs`）既不在 inventory 内、也不会触发复核，因此不能把它当作「工作区内所有文件都已被校验」的保证。两种模式都不看 `tools/ethornell/patches/`：这些本地补丁被改动不会被这个门禁发现（CMVS 与 Sena 会比对补丁哈希）。在补齐之前，Ethornell 补丁的完整性只能靠评审与 `git diff` 核对。
