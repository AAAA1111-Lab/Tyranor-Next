# Kirikiroid2（含已移除 1.2.6 历史记录）与 krkrwgpu3 的画质滤镜接入

> **更新（当前实现）**：Kirikiroid2 1.2.6 内核已从随包运行库中移除，本文涉及 1.2.6 的适配、身份哈希与显存预算仅作历史记录；当前随包版本为 auto / 1.3.9 / 1.3.4，以及 krkrwgpu3 内核。

分支最初从 `ac3a599799ea3088a412bf8f05a8832278bdac1e` 建立，随后快进同步 PR 审查修复至 `bec5d64bea110b19776b828e6b61a488f2c3c773`；分支为 `codex/krkr-local-raw-filters`。本文记录截至 `efc441141e3288f737982934d4119bc1d3033863` 的两条宿主适配路线（其中 1.2.6 路线现已随 1.2.6 内核移除，1.3.4 / 1.3.9 与 krkrwgpu3 为现行路线）。该范围现按用户要求合并至 PR #108 候选，保留项目当前打包的引擎二进制；源分支后续的 CuNNy2 等本地追加不在此次合并内。

## 接入选择

| 内核 | 路线 | 输入来源 |
| --- | --- | --- |
| Kirikiroid2 1.3.4 / 1.3.9（现行） | 原始帧滤镜桥接（PLT 拦截 + 宿主脏帧静态复用） | 租借游戏窗口原始纹理，经共用滤镜链处理后租回呈现 |
| Kirikiroid2 1.2.6（历史条目，已移除） | 公共 Cocos 接口适配（已移除） | 游戏窗口合成后的纹理，在屏幕缩放之前处理 |
| krkrwgpu3 OpenGL（历史/内部实验构建） | 尺寸限制舞台输出 | 按游戏逻辑像素尺度合成的完整画布，必要时保留舞台外叠加内容 |
| krkrwgpu3 Vulkan（历史/内部实验构建） | SDL_GPU 直出或单个默认 CAS | 复杂滤镜或性能分析器启用时改用 OpenGL |
| krkrwgpu3 wgpu（当前发布默认） | 不开放滤镜（宿主契约不再提供 GLES 后端） | 保留原有运行路径和已保存的滤镜设置 |
| krkrwgpu3 软件渲染（当前发布可选） | 不开放滤镜 | 保留原有运行路径和已保存的滤镜设置 |

1.2.6 的 `UpdateDrawBuffer` 参数与 1.3.x 不同，且关键绘制调用没有可替换的 PLT 入口，因此不能仅增加库名白名单。适配器需要独立处理其公共绘制接口，并保留现有 1.3.4 / 1.3.9 路径。

krkrwgpu3 的窗口纹理使用不透明句柄，当前库没有完整舞台的公共 GLuint 导出接口；已有呈现 Hook 被 Live2D 使用，不能覆盖。尺寸限制路线先在完整合成帧内使用宿主离屏逻辑画布，保留引擎原有的输入映射及呈现 Hook。画布覆盖整个物理窗口在逻辑像素尺度下的范围，主舞台的像素中心保持 1:1；不会先渲染成屏幕分辨率再降采样。内容均被主舞台包含时，在合成结束后按整数边界裁剪回主舞台尺寸；否则处理完整画布。这样可保留 Underlay 回调期间新加入的叠加层，分析器输入尺寸也随实际处理画布统计。

## 二进制身份

构建时自动解析最新发布的 [krkrwgpu3-android Release](https://github.com/SIRENA-Core/krkrwgpu3-android/releases)（`native-arm64-*`）并按 `SHA256SUMS` 校验；截至 2026-12-25 解析到 [native-arm64-f0f97bd-11](https://github.com/SIRENA-Core/krkrwgpu3-android/releases/tag/native-arm64-f0f97bd-11)（源提交 `f0f97bd`），是无 SDL3 的原生单库，只向宿主提供 wgpu（默认）与 software 渲染入口，不再开放 GLES 舞台或 SDL_GPU Vulkan 路径，因此 krkrwgpu3 画质滤镜标记为不支持（保留已保存链）。TYN 使用 `org.tvp.nativehost.NativeEngineActivity` JNI 桥、`org.tvp.wgpu.{EngineOutput,OutputLayer,SoftwareOutput}` 与 `RendererArgs`；GLES 图形桥和 `krkrwgpu3_graphics.cpp` 已从构建中移除，`krkrwgpu3_stage.h` 仅作为历史实验接口保留。最低要求 Android 10（API 29），更低版本应使用 Kirikiroid2。

本节二进制身份表对应 2026-12-25 检查到的 `native-arm64-f0f97bd-11`；后续构建自动拉取新 Release 后，以构建输出的 `build/krkrwgpu3-runtime/runtime.properties` 和 CI 打印的版本/摘要为准。

| 文件 | GNU Build ID | SHA-256 |
| --- | --- | --- |
| libkrkrwgpu3.so | db6926f713f9403cb0750ec462f2516cc9387cf9 | f088a1938346ec3fe147c6a75ca75ec51db184b31f2a9ddae8f06580aac993ec |

内核侧同源验证（移除 D3D EmoteTarget 过期的 V 轴翻转修复《NEKOPARA After》E-mote 立绘倒置、AutoPath 允许 `./` 相对名命中嵌套归档条目修复《NEKOPARA After》除根级资源外的动态立绘缺失，以及 wgpu 2D 图层 GPU 合成与零回读上屏、motionplayer 网格 Y 轴朝向修正、图像加载保留相对名、RGBA/RGB 软件源纹理进入 GPU 矩形合成、GPU 图层懒分配 CPU 影子与后台 compact 回收降低内存、旧版 msdfrender.dll / layerExAlpha.dll 兼容层、PackinOne v1、Emote/Live2D 等既有能力）见 [krkrwgpu3-android](https://github.com/SIRENA-Core/krkrwgpu3-android) 的实施与阶段记录；本次发布已在联想 TB375FC 真机复验《NEKOPARA After》多角色立绘显示与朝向修复。TYN 侧改为由 `fetchKrkrWgpu3Runtime` 在构建时解析最新 Release、按 `SHA256SUMS` 校验并生成摘要常量，运行库身份检查读取 `build/krkrwgpu3-runtime/runtime.properties`，不再维护锁文件；未重新执行真机回归。

### 旧版对照（tyn-arm64-d81a2b9-5，双库）

此前版本 [tyn-arm64-d81a2b9-5](https://github.com/SIRENA-Core/krkrwgpu3-android/releases/tag/tyn-arm64-d81a2b9-5)（源提交 `d81a2b9`）为 SDL3 双库，需同时加载 `libkrkrwgpu3.so` 与 `libSDL3.so`；其 wgpu/software 宿主契约见历史记录。

| 文件 | GNU Build ID | SHA-256 |
| --- | --- | --- |
| libkrkrwgpu3.so | 390000029ad99f34c5791998b80f86429cf949e2 | b96b882d732914b2d39c52d97697ed55fc7aafebdfe96b398dc06ca058fcabf7 |
| libSDL3.so | 3f0062013f070ff5d549ad874657ccdc654d4f72 | 32347132db053d2191236877c5a7d229c64dd43ce19597e982a7b595f17254e7 |

该双库版本引用 Android 9 的 libc 符号，不能通过应用 minSdk 推断 Android 8.x 可用；新单库版本统一要求 API 29。

### 旧版对照（tyn-arm64-a649668-4）

此前版本 [tyn-arm64-a649668-4](https://github.com/SIRENA-Core/krkrwgpu3-android/releases/tag/tyn-arm64-a649668-4) 在 GLES 模式下使用 Stage V1。Vulkan 直出或基础 CAS 由 SDL_GPU 处理。两库必须成对匹配。

| 文件 | GNU Build ID | SHA-256 |
| --- | --- | --- |
| libkrkrwgpu3.so | 70a72086660ff9e6ac22735b2751923ef6bcb28e | 81df964389a481d048acc3fccb4cc139b4fb94ef8e0f4b056c31f11655c26fc9 |
| libSDL3.so | 3f0062013f070ff5d549ad874657ccdc654d4f72 | 32347132db053d2191236877c5a7d229c64dd43ce19597e982a7b595f17254e7 |

2026-12-16，联想 TB375FC（Android 16，Mali-G615 MC5）通过 C11 舞台接口契约测试。隔离 Debug APK 解压的内核 SHA-256 与上表一致。自建测试场景分别以 OpenGL 和 Vulkan 启动，两次首帧均获 `PixelCopy.SUCCESS`，三个采样点的 RGB 一致。Vulkan 日志确认 `driver=vulkan filter=cas`。本次发布库未复测商业游戏存档页。

### 旧版对照（tyn-arm64-aa0db6b-1）

此前版本 [tyn-arm64-aa0db6b-1](https://github.com/SIRENA-Core/krkrwgpu3-android/releases/tag/tyn-arm64-aa0db6b-1) 通过 `krkrwgpu3_register_stage` 注册 GLES 舞台接口 V1。Debug 和 Release 均按下列 Build ID 成对匹配，未注册时保持引擎直出。新旧库均引用 Android 9 的 libc 符号，不能通过应用 minSdk 推断 Android 8.x 可用。

| 文件 | GNU Build ID | SHA-256 |
| --- | --- | --- |
| libkrkrwgpu3.so | 542206a72d40bda4bedd5cc470bdc577899c7c1b | 6b2183fc8a64283e099bf6ea2aaaeb235bb40b0ca36c82109b2997519d5fc0f6 |
| libSDL3.so | dc2906451ec01a6c81c6cfd1a6ab23c0aaa6c354 | 6399c8599f71fb31dac02b25857fd4a371caff218e055fb4487b109ade2795c9 |

2026-12-16，联想 TB375FC（Android 16，Mali-G615 MC5）使用 Gradle 从本次 Release 下载的双库。普通 Debug 和隔离 Debug APK 均通过双库字节校验，隔离宿主直接解压运行库，设备端内核 SHA-256 与上表一致。C11 接口契约测试通过。游戏用例 G1 在标题菜单显示 1280×720 → CAS → 2944×1656，切后台再返回一次，进程与滤镜状态保持。前后各采集 10 秒，分别呈现 490 和 498 帧，P95 帧间隔为 33.39 和 33.36 ms，均无超过 100 ms 的间隔。菜单确认退出后系统记录 EXIT_SELF，状态码 0。未覆盖长时间游玩、其他 GPU 或混淆 APK。

### 旧版对照（tyn-arm64-7ad3642-1）

| 文件 | GNU Build ID | SHA-256 |
| --- | --- | --- |
| libgame126.so（历史条目，已随 1.2.6 移除） | aaeecb4392e474ff267639faa0d5689210ca716e | c7d05f84d45deb3906987da7d02af288c1ea3bb949e4d6e5cbe80c09441b2560 |
| libkrkrwgpu3.so | e088c4563fdbc75118564e68acf6e3e70ec83a91 | d5dff5f84b410576415ddbf2afcfdbad112ef9d71851e153584a759065e163ac |
| libSDL3.so | c6ae4383b991cdf2c14bc5555f7273923e47581a | 9b1ae950c5b90168193f474c3f53dbcf7eba7230729ae025dcdba83f34def790 |

旧版的 `libkrkrwgpu3.so` 与 `libSDL3.so` 均使用现有打包文件（上表 `libgame126.so` 为已移除 1.2.6 内核的历史条目，仅保留供核对历史二进制身份，当前安装包不再随包）。新的宿主桥随项目构建，未重编译或替换引擎库。未知 Build ID、缺失接口或不可信尺寸应安全回退，不能将屏幕尺寸冒充原始帧尺寸。

## 候选内核验证（历史实验，当前构建不接受）

下列实验记录使用旧版双库对照表中的 SDL3；相关 `krkrwgpu3_graphics.cpp` 与 CMake Debug 图形桥已从当前工作树删除，仅作为历史记录保留。当前发布库的身份见上文。

### GLES 舞台接口 V1

实验内核 Build ID 为 `bea27df1fc36ed03655bd95ca05d27c089148c00`，SHA-256 为 `91409f6cc515fddd177fe757d6345f9913fa5fe7255b596c7c2005120f5dcdb6`。头文件从内核 `cpp/core/render/krkrwgpu3_stage.h` 同步到 [Engine](../engine/src/main/cpp/krkrwgpu3_stage.h)。验证时用 `cmp` 检查两份内容一致。

历史实验图形桥曾检查导出入口 `krkrwgpu3_register_stage` 所属镜像和双库身份。注册时传入版本、表大小、GLES 3 后端和 RGBA8 能力。新通路不解析 C++ 虚表或改写 PLT。协商失败直接退出适配，不再尝试安装旧桥。空主图、资源不足或帧缓冲不完整时内核直接显示。已接受的帧在滤镜失败时显示整个未处理画布。关闭时先停用回调再注销。

联想 TB375FC（Android 16，Mali-G615 MC5）实测。隔离包开启 CAS，自建场景前后台恢复后 10 秒呈现 305 帧。游戏用例 G1 的标题菜单显示 1280×720 → CAS → 2944×1656，切后台再返回后进程与滤镜状态保持。前后各采样 10 秒，分别为 510 和 512 帧，P95 为 33.38 和 33.41 ms，均无超过 100 ms 的间隔。点击菜单退出并确认后返回桌面。同 APK 加载原发布库仍能开启 CAS，未知身份的测试库保持直出。未验证滤镜像素精度、其他 GPU 或全部插件。

### 旧图形桥对照（已删除，仅历史）

历史实验分支中仅 CMake Debug 配置的 `krkrwgpu3_graphics_bridge` 额外接受 krkrwgpu3-android 本地提交 `01ccf94` 对应的 arm64 产物。Build ID 为 `43f9561b511dba3d22f122ba60ba25bb768b1197`，SHA-256 为 `6d3180544fea886db1409bf4872b00a2e34b1a191371c51578bc67c35dcce15f`。两种内核均须配对上表的 SDL3。运行时由 `supportedPair` 校验 Build ID，后续仍核对 304 字节的 OpenGL 虚表、帧入口和五处 PLT 重定位。重新编译若改变身份，需重新核对，不能直接套用本记录。

2026-12-15，联想 TB375FC，Android 16，Mali-G615 MC5。按内核仓库 `tests/render/README.md` 构建隔离宿主，在测试包私有目录替换内核，启动时传 `--ez cas true`。发布库和候选库的 640×360 场景均显示 CAS 及输出尺寸，回到桌面再返回后进程未变，浮层恢复，10 秒内呈现 306 帧。使用另一份未列入名单的故障注入库时场景能显示，浮层只有占位值。未做像素级锐化精度比较。

游戏用例 G1 使用独立副本，在候选内核 GLES 标题菜单观察到 1280×720 → CAS → 2944×1656。切到桌面再返回一次，进程未变，菜单和滤镜状态恢复。前后各采集 10 秒 SurfaceFlinger 呈现时间戳，分别为 490 和 499 帧，P95 帧间隔为 33.42 和 33.39 ms，均无超过 100 ms 的间隔。通过菜单确认退出后返回桌面。未验证长时间游玩或其他滤镜链。

## 参考与范围

公开舞台结构参考 [krkrwgpu3 固定版本的 PlatformView.h](https://github.com/krkrwgpu3/krkrwgpu3/blob/e5cabc20a0ebcc4bc024fa245fc661036bc1790a/environ/PlatformView.h)。打包库含扩展接口，实际挂接以当前 ELF 的导出符号、重定位和 Build ID 校验为准，不假定最新上游源码与打包库完全一致。

未引入新的滤镜上游或运行时依赖。本轮不包含 CuNNy2、用户自定义导入、自研 Artemis 内核或既有暂缓问题的修复。

## 实现与资源边界

### Kirikiroid2 1.3.4 / 1.3.9（现行）与 1.2.6（历史记录，已移除）

- **1.2.6 历史记录（已移除）**：曾使用 `UpdateDrawBuffer(iTVPBaseBitmap*)` 对应的独立路径，核对窗口、主 Sprite、可见纹理矩形和游戏舞台尺寸；拒绝多窗口歧义、不透明度或混合方式不匹配、批处理节点及源像素与内容尺寸不一致的情况。
- **1.2.6 历史记录（已移除）**：曾在屏幕放大前处理纹理，通过引擎公共 `RenderTexture` / `Sprite` 接口承载结果；同尺寸 GPU 拷贝，不做 CPU 读回。保留原几何和输入坐标，绘制队列 flush 后才恢复源纹理、UV 和混合方式。
- **1.2.6 历史记录（已移除）**：曾将承载纹理可能的 POT 填充及两份 RGBA 存储保守计入共享的 256 MiB 整链预算。新尺寸规划前释放旧承载目标；分配失败有限退避，GL 附件、拷贝及恢复失败均不发布无效结果。
- **1.3.4 / 1.3.9 现行路径**：原生桥跟踪 `drawBufferUpdated` 并传入保守复用标记 `frameDirty` 实现宿主脏帧静态复用——`frameDirty` 是**保守的复用门控标记**，而非精确的引擎纹理写入记录（在新建 GL 上下文首帧，或上一回调返回 `0` 后桥恢复脏标记时，即使未调用 `UpdateDrawBuffer` 也可能为 `true`，因此 `frameDirty=true` 不证明引擎确实写入过纹理；同时仍保持「不经 `UpdateDrawBuffer` hook 的纹理内容变更对此判定不可见」的信任边界，并由 Java 侧 `MAX_CONSECUTIVE_STATIC_REUSES = 60` 有界连续复用上限周期性强制刷新 1 帧，将任何潜在漏报的最坏表现由持续冻结降为偶发刷新）。区分输出缓存未命中与重新规划：`frameDirty=false` 仅是复用的必要条件，仅当输入纹理名、源几何、绑定尺寸、裁剪参数与物理行序也均未变化、命中有效缓存且未达连续复用上限时，`GraphicsFilterPipeline.renderCroppedTexture` 才跳过滤镜绘制直接复用前帧输出（开启性能分析且 GPU 计时器有效时仍可调用 `timer.poll(stats)` 轮询 `GL_GPU_DISJOINT_EXT` 或待收割样本，因此跳过的是滤镜绘制而非保证全无 GL 调用）；若同一纹理内仅将 512×512 裁剪区域平移 1 像素，裁剪 UV 变化会导致输出缓存未命中并重新执行滤镜，但只要管线状态健康且源尺寸、绑定尺寸与裁剪缓冲字节数（`extraOwnedBytes`）保持不变，`prepareGeometry()` 会直接沿用原计划而不重新规划（仅在源尺寸、绑定尺寸、裁剪开关或失败后恢复等情形才重新规划）；即使 `frameDirty=true`，遇到预算超限或目标不可用时 `renderCroppedTexture` 返回 `0`，原生桥继续呈现原纹理。以下为已随 1.2.6 内核一并移除的旧适配的历史行为记录，不属于现行路径：正常暂停在当前 GL 上下文内释放；意外上下文丢失且旧承载仍被保留时，最多放弃一份有界旧资源，并停用本次进程内的 1.2.6 滤镜，避免旧 GL 名称误删新上下文对象。这一保守路径仅适用于已移除的 1.2.6 适配，未经设备验证且不再随包。

### krkrwgpu3 GLES 舞台（历史与内部实验构建）

- 不替换 Live2D 使用的 PrePresent / Underlay / Overlay 回调。仅在已核验的 arm64 引擎、SDL Build ID、导出符号、304 字节 vtable 及重定位匹配时安装宿主适配器；未修改原库的磁盘文件。当前发布内核只向宿主提供 wgpu/software，不会触发舞台回调，krkrwgpu3 的滤镜能力由 App 侧标记为不支持。
- 以游戏源像素为尺度建立覆盖完整显示范围的画布，整数 padding 保持主舞台像素中心 1:1。实际 Draw 调用决定当帧裁回主舞台还是处理完整画布，兼容 Underlay 内新加入或改变可见性的叠加层。裁剪前再次核对 UV 能否恢复精确整数矩形。
- 分析器报告实际处理的主舞台或完整画布尺寸；舞台外叠加内容存在时，输入尺寸可含留白。不能把它误称为引擎内部直接导出的纯游戏纹理。
- 离屏 RGBA8 与 D24S8 合计按 8 字节/像素预留到共享预算，另计裁剪存储；临时分配失败按 2 / 4 / 8 / 16 / 30 秒退避，尺寸或上下文变化后可重新规划。
- GL 状态保存与恢复包含读写 FBO、viewport、VAO、采样器、像素解包 PBO、深度和 stencil 写掩码等。上下文代数防止 EGL 句柄复用时误删旧资源。JNI 回调限制在 SDLThread，结束时先停止渲染再解除适配；指针恢复无法确认时保留有界会话到进程结束，不卸载仍被引用的桥。
- 未验证的直接 GL 插件、自定义 viewport 和绕过标准合成路径的渲染不在保证范围内；可检测到契约不符时当前帧保留整张画布并跳过滤镜，之后交回原引擎直到几何或上下文变化。软件渲染仍走原路径。

### 设置与层次

全局、单游戏预览与实际启动共用能力判断；当前发布 krkrwgpu3 内核只提供 wgpu/software 输出，krkrwgpu3 的滤镜能力恒为不支持且不下发滤镜请求（已保存链保留）；`krkrwgpu3_graphics.cpp` 已随原生单库迁移删除；以下 GLES/Stage 记录仅描述历史实验分支，不借用 Kirikiroid2 的版本选项。Artemis 自动版本的原有运行时能力判断保留。引擎适配不依赖 App UI 或 Compose，设置页沿用现有 Miuix 组件，本轮没有新增布局或取色实现。

## 源分支静态审查记录（2026-10-16）

按 `AGENTS.md` 的逻辑、架构、健壮性、回归和规范视角完成独立交叉走读，并在修正后复核最终源码。复核闭环包括：

| 范围 | 检查与处理 | 最终结论 |
| --- | --- | --- |
| 1.2.6 ABI 与绘制生命周期 | 区分 bitmap / texture ABI；仅处理明确的主 Sprite；延迟至 flush 后恢复；retain 源对象 | 未遗留已确认的静态问题 |
| 1.2.6 资源与失败 | POT 及承载双份存储预算、旧尺寸释放、附件与拷贝错误、上下文丢失保守停用 | 未遗留已确认的静态问题；异常上下文仍待实机验证 |
| SDL 完整合成与输入 | 不占用现有插件回调；物理坐标逆变换只用于绘制，不反馈到输入；分数居中与整数像素裁剪 | 未遗留已确认的静态问题 |
| SDL 动态叠加层 | 初版主舞台 FBO 会裁去留白内内容；仅预判已存在叠加层仍漏掉当帧 Underlay 新增内容 | 已改为每帧完整画布，按实际 Draw 范围选择裁剪；独立复核确认闭环 |
| 原生资源 / JNI / 卸载 | 异常与分配出口、PBO 和深度 stencil 状态、上下文代数、事务失败与第三方 Hook 冲突 | 未遗留已确认的静态问题；未知插件契约不作兼容承诺 |
| App 能力 / 架构 / 回归 | renderer 预览与启动一致；切换版本保留设置；保持 Artemis 自动判断及 1.3.4 / 1.3.9 路径 | JVM 回归及静态检查通过 |
| 规范 / 资源归属 | 无引擎二进制替换、无新 UI 控件/色值、无重复滤镜资源；功能与文档分开提交 | 本地候选符合本轮改动范围 |

当前环境未找到 AGENTS 指定的 Android CLI 审查技能；没有把独立静态审查或 Gradle 构建声称为执行了该技能。静态复核未确认尚未闭环的可操作缺陷，不构成运行时兼容性证明。

## 源分支验证与本轮验收

源分支 `efc4411` 的历史记录：JDK 17、NDK 28.0.13004108，离线缓存下 `:engine:testDebugUnitTest :app:testDebugUnitTest :engine:externalNativeBuildDebug :app:assembleDebug` 成功；engine 310 项、app 557 项 JVM 测试无失败/错误，app 的大小写敏感文件系统用例在 Windows 跳过一项。这些数量及原调试包只属于源分支，不能作为当前合并树的执行结果；本地产物和机器索引不随 PR 提交。

独立 C++ 几何测试曾通过 NDK C++17 `-Wall -Wextra -Werror` 编译检查，未执行独立测试程序，也不计入 Gradle/JVM 运行数量。普通 Android 编译会编译新桥，但不自动运行这份独立几何测试。

提交者随后明确确认这两个新增接入的编译及实机验收通过。本次在较新 PR 基线上复查和整合，不重复本地编译或设备操作；精确合并 head 的 CI 结果由 PR 正文/评论另行记录。

设备验收没有被扩展成以下承诺：所有厂商 EGL/GL 故障、意外上下文丢失、未知外部插件、动态 Live2D 组合及全部异常输入都已测试。新增路径的静态整合报告见 [PR #108](https://github.com/Weiss-UltimateSavior/Tyranor-Next/pull/108)。
