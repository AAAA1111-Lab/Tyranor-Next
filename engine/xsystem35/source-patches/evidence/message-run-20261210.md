# 未决窗口修复的确定性验证（0007，2026-12-10）

补丁：`engine/xsystem35/source-patches/0007-undecided-run-and-string-buffers.patch`
基线：`021536f` + `0001`–`0006`，按编号顺序应用 7/7 干净（`git apply --check` / `apply` 均 exit 0）。
入库库：`libxsystem35.so` 1 740 896 B / `947a95e38e03e40b40aadd6a88df02b409ef40404245112b00c729e632dc19aa`（上一版 `91feca9a…` / 1 741 552 B）。补丁同时删除未接线的 `CHS.TBL` 重映射。

## 要解决的问题

`message()` 按 `nact->encoding` 解码游程，而 GBK 的首字节区间 `0xA1–0xDF` 在 Shift_JIS 里是**单字节半角假名**。
当一个 GBK 字的尾字节落在 ASCII（`0x40–0x7E`）时，Shift_JIS 会在尾字节处结束游程，剩下的正文被交给命令解析器执行——
这正是 #266 的崩溃机制。三态改造只把"判出 GBK 就整体切换"做对了，"判不出"的窗口仍然暴露在这条路径上。

## 修法

`message()` 先用 GBK 配对收集这一条游程的原始字节，再问编码层 `cjk_run_reads_as_gbk()` 该不该把**这一条**按 GBK 解码；
不锁编码，下一条重新判定。判定成立需要同时满足：

1. 至少两个"首字节 `0xA1–0xDF` + ASCII 尾字节"的歧义对；
2. 每个歧义对后面还接着正文（`>=0x80` 或空格），不是 ASCII 命令字节；
3. 游程带有文字证据（`cjk_has_text_evidence`）；
4. 并且要么 `cjk_gbk_verdict` 判 YES，要么「GBK 零错误而 Shift_JIS 明确出错」且 GBK 合法字数 ≥2；\n5. 空格（`0x20`）不算游程边界，跳过继续配对（否则含空格的 GBK 句子仍走旧的切断路径）。\n\n判定成立后，这一条消息按 GBK 渲染（`sys_addMsgEncoded` 在渲染期间临时切换会话编码并在调用结束恢复），**不锁**会话编码。

第 4 条的第二分支是为短句准备的：没有标点的句子够不到 YES 的阈值，但 GBK 全通、SJIS 报错同样是 GBK 的证据。

## 设备实测

设备：iQOO Neo9 `V2338A`，Android 17 / API 37，arm64-v8a。
构建：NDK r28 `clang --target=aarch64-linux-android26 -O1 -g -fsanitize=address,undefined`，
链接真实 `utfsjis.c`；`ASAN_OPTIONS=detect_leaks=0` 运行。`test_encoding`、`test_verdict`、`fuzz_ain` 在同一份源码上复跑：200000 次迭代 `ALL OK`、三态判定 `0 mismatch`、`fuzz_ain` 无崩溃。

`test_message_run` 17/17 通过（`all message-run cases passed`，无 ASan/UBSan 报告）：

| 用例 | 期望 | 结果 |
| --- | --- | --- |
| ASCII 尾歧义对 ×2 + GB2312 + 标点 | GBK | ok |
| ASCII 尾歧义对 ×2 + Shift_JIS 非法对 `FD 93` | GBK | ok |\n| **含 ASCII 空格的 GBK 句子** | GBK | ok |
| 两者叠加 | GBK | ok |
| 只有 1 个歧义对 | Shift_JIS | ok |
| 歧义对后紧跟 ASCII 命令字节 | Shift_JIS | ok |
| 歧义对在游程末尾 | Shift_JIS | ok |
| **半角假名 + ASCII 数字（日文）** | Shift_JIS | ok |
| 纯 Shift_JIS 半角假名串 | Shift_JIS | ok |
| 纯 ASCII / ASCII 首字节 | Shift_JIS | ok |
| 奇数长度 / 非法尾字节 / 空 / NULL / 超长 | Shift_JIS | ok |
| 纯 GB2312（无歧义） | Shift_JIS | ok |

其中「半角假名 + ASCII 数字」（`CA DE C4 31 C8 32`）是关键反例：字节形态与歧义对相同，
但 GBK 解析出 2 个错误、只 1 个合法字，因此保持 Shift_JIS —— 普通日文文本不会被误切。

## 边界（必须如实记录）

- 一个游程里如果**只有** ASCII 尾的 GBK 扩展字、没有 GB2312 正文、也没有 Shift_JIS 非法字节，
  现有证据无法把它和"半角假名 + ASCII"区分开，函数会保持 Shift_JIS。这是有意的取舍：
  宁可保留一个已知的未决窗口，也不误判日文。
- 端到端只在 `daiakuji`（GBK）与 `xsys35-real`（SJIS）两个样本上做了正文确认（见末节）；兰斯IV、超昂天使这类更长的流程未复跑。
- 判定函数只覆盖"这一条消息怎么解码"，不改变全局编码切换与探测机会语义（那些由 0004/0005/0006 决定）。

## 复现

```bash
NDK=<ndk>/toolchains/llvm/prebuilt/windows-x86_64/bin/clang
CC="$NDK --target=aarch64-linux-android26"
WORK=<已应用 0001–0007 的源码树>        # 另需 config.h（取自构建树）
$CC -O1 -g -w -fsanitize=address,undefined -I"$WORK/src" -I"$WORK/config" \
    -o test_message_run test_message_run.c "$WORK/src/utfsjis.c" -lm
adb push test_message_run /data/local/tmp/
adb shell chmod 755 /data/local/tmp/test_message_run
adb shell "ASAN_OPTIONS=detect_leaks=0 /data/local/tmp/test_message_run"
```

## 端到端确认（同一库 `947a95e3…`，iQOO V2338A / Android 17 / arm64）

运行库身份由设备用例钉住，而不是靠"看起来对"：

- `Xsystem35RuntimePackDeviceTest#runtimePackExtractsTheShippedEngineLibrary`
  走 `NativeRuntimePack.ensure(PACK_XSYSTEM)` 让应用自己解压资产包，再断言
  `libxsystem35.so` 的 SHA-256 等于 `947a95e3…`、`libSDL2x.so` 存在。
  结果 `OK (1 test)`。解压后的 `.stamp` 为 `1796909835754:1.77`。
- 宿主 `com.core.xsys35.Xs35Activity` 用 `gamedir` 直接拉起（不经过书架），
  两次运行的截图与日志：

| 样本 | 类型 | 观察 | 错误行 |
| --- | --- | --- | --- |
| `daiakuji`（大悪司 汉化） | GBK | 正文全中文：「在遥远的东方有一个岛国，其名日本。首都京都位于日本西部。…」 | 0 |
| `xsys35-real` | Shift_JIS | 正文全日文：「ガイは人間達に関心を示さず、大陸の東半分を、人間達が自由に住める土地として開放した。」 | 0 |

第二行是兔子那条 Major 的直接反证：第十一至十二轮改过 GBK 判定，当前库仍不会把日文正文判成 GBK。

已知的验收方法限制：

- 宿主是 `exported="false"`，只能由 root 或被授权的调用方启动；`gamedir` 必须让
  `Xs35Activity.containsScenarioScript()` 认出一条场景档——它要求 `adisk.ald` 或「结尾 6 个字符为
  `s` + 小写字母 + `.ald`」的文件名（如 `RANCEKSA.ALD`、`大悪司SA.ALD`）。`RANCE4SA.ALD`、`R5D_SA.ALD`
  的名字在第 6 个字符上是数字或下划线，因此被判成"缺少场景档"而直接结束；兰斯IV 与兰斯5D 因此
  没能在本条路径上跑，改用大悪司。这是宿主的入场检查，不是引擎的限制。
- 直接 `am start` 时运行库包必须已由应用解压；手工铺文件会因 `.stamp` 不匹配报
  "xsystem runtime pack missing"，所以先用设备用例解压再启动。
- 退出阶段偶发 SIGSEGV 与该补丁无关且非确定（既有结论：同库三次里 1 次干净、2 次 signal 11），
  验收只看运行期间有无 `[ERROR]` 与屏幕内容，不看退出码。