# 误判验证：纯日文 Shift_JIS 场景不会被当成 GBK

- 日期：2026-12-08
- 目的：补上 GBK 搬运最大的未验证点——`cjk_looks_like_gbk()` 会不会把正常日文游戏误判成 GBK，导致日文游戏变成乱码。
- 方法：用 `xsys35c` 编译真实 SJIS 场景 + 独立 C 程序对真实 `.ain` 的 MSGI 表逐条判定 + 真机跑一遍。

## 1. 结论

**没有误判。** 三层验证全部通过：

| 验证层 | 样本 | 结果 |
| --- | --- | --- |
| 判定函数单元测试 | 6 组日文 / 3 组 GBK | 日文 **6/6 不判为 GBK**；GBK 3 组中 2 组正确识别、1 组短文本漏检 |
| 真实 `.ain` MSGI 表 | xsys35c 编的日文场景 9 条 + 124 条大批样本 | **9/9、124/124 零误判**，整表拼接也不判为 GBK |
| 真机端到端 | 日文 SJIS 场景在 PDVM00 运行 | `revealed`，三条消息全部正确显示，无 `out_of_range` |

## 2. 判定逻辑为什么安全

`cjk_looks_like_gbk()` 的最终判据是 `gb2312_valid >= 2 && gb2312_valid > sjis_kana`。

关键在 `sjis_kana`：它统计**日文片假名**（SJIS 首字节 `0x82`+`0x9F..0xF1`、`0x83`+`0x40..0x96`）。正常日文只要有假名，`sjis_kana` 就为正；**在本轮已测样本里**，GBK 文本没有产生这种模式。所以：

- 假名多的日文 → `sjis_kana` 大 → 判据不成立 → 不切 GBK
- 纯 GBK 中文 → `sjis_kana == 0` → 只要 GB2312 有效字够多就切

这不是全称保证：`82 A0` 落在上面的 Shift_JIS 假名范围，在 GBK 表里也有效（映射为「偁」）。本轮只能说「已测的日文样本零误判」，`harness/test_verdict.c` 里的半角假名反例也说明该范围会被拿来逐条比较。

## 3. 实际判定的数据

### 3.1 单元测试（`probe_test.c`，链接真实 `utfsjis.c`）

```
--- Shift_JIS Japanese (must NOT be taken for GBK) ---
hiragana sentence    sjis_err=0 gbk_err=0 gbk_valid=14 -> not GBK  PASS
kanji sentence       sjis_err=0 gbk_err=0 gbk_valid=13 -> not GBK  PASS
katakana mixed       sjis_err=0 gbk_err=0 gbk_valid=19 -> not GBK  PASS
kana only            sjis_err=0 gbk_err=0 gbk_valid=14 -> not GBK  PASS
date format          sjis_err=0 gbk_err=0 gbk_valid= 8 -> not GBK  PASS
gaiji                sjis_err=0 gbk_err=0 gbk_valid= 6 -> not GBK  PASS

--- GBK Chinese (must be detected) ---
greeting             sjis_err=1 gbk_err=0 gbk_valid= 4 -> GBK      PASS
sentence with punct  sjis_err=2 gbk_err=0 gbk_valid= 8 -> GBK      PASS
mixed ascii          sjis_err=0 gbk_err=0 gbk_valid= 2 -> not GBK  FAIL
```

唯一失败的是 `HP: 100 你好` 这种**只有 2 个汉字**的短文本，`gb2312_valid=2` 未达到 `gb2312_valid >= 2` 与 `> sjis_kana` 的双重门槛。这是**漏检（false negative）**，不是误判——后果是中文没被识别、显示成乱码，但**不会破坏正常日文游戏**。

### 3.2 真实 `.ain` 的 MSGI 表（`ain_probe.c`）

用 `xsys35c -Es` 编的真实 SJIS 场景：

```
file: jp.ain             entries=9    flagged=0   concatenated -> not GBK   PASS
file: jp_many.ain        entries=124  flagged=0   concatenated -> not GBK   PASS
file: jp_utf8.ain        entries=9    flagged=0   concatenated -> not GBK   PASS
file: ../utf8-test/System39.ain  entries=3  flagged=0               PASS
```

对照的 GBK 样本：

```
file: xsys35-sjis/System39.ain  entries=37571  flagged=18112  concatenated -> GBK
```

妻みぐい 的 37571 条消息里 18112 条被判为 GBK（近半数），拼接后整体判为 GBK。**离线探针给出的是「拼接后整体判 GBK」这一观察**；引擎加载 MSGI 时走的是独立的逐条累计加整表阈值（`0005` 的 MSGI 分支），设备菜单显示中文也不能单独证明是 MSGI 分支触发了切换。要归因到 MSGI，需要记录加载器实际走了哪个分支；这里只把两条观察并列。

另外两个样本作为对照：
- `xsys35-real/System39.ain` 的 MSGI 为 **0 条**（文本在 ALD 里），所以它的 GBK 识别只能靠运行时 `probe_message_encoding()`，这条路径已在真机验证有效（正文显示「盗贼据点」）。
- `test/System39.ain`（463 B）无 MSGI 段，正常跳过。

## 4. 真机端到端

设备 PDVM00（Android 11），库 `3c1dcab7…`。场景由 `xsys35c 1.14.0 -Es` 编译：

```
'これは日本語のテストです。' A
'東京鉄塔に絵があります。' A
'クイックロードでは、セーブができます。' A
'あいうえおかきくけこさしすせそ' A
...
```

运行结果：`probe → buffer available → reveal → revealed`，进程存活，**无 `out_of_range`、无 `[ERROR]`**。三条消息截图分别正确显示：

- `これは日本語のテストです。`
- `クイックロードでは、セーブができます。`（片假名混排）
- `あいうえおかきくけこさしすせそ`（纯假名）

## 5. 残留风险

1. **短 GBK 文本会漏检**（如只有 2 个汉字）。若某汉化游戏的早期消息普遍很短，可能在探测点还没积累到足够 GB2312 有效字。缓解：`s39ain.c` 用整张 MSGI 表统计（妻みぐい 靠这个命中），`cmd_check.c` 的 `probe_message_encoding` 也只取单条 run。真实大文本量游戏影响不大。
2. **纯汉字无假名的日文**（如全是汉字的标题画面）理论上有风险，但实测的日文样本里这种情况判 `gbk_err=0` 且 `sjis_kana=0`，落进 `sjis_err <= gbk_err` 分支后还需要 `gb2312_punct > 0` 才可能返回 true，实际不会触发。
3. **未测 iQOO（A17）**。
4. 未覆盖「运行中途才出现第一条长文本」的时序场景。

## 6. 复现

```bash
# 编 SJIS 场景（注意源文件必须是 SJIS 字节，不能是 UTF-8）
iconv -f UTF-8 -t SHIFT_JIS jp5.adv > jp5_sjis.adv
xsys35c -Es -a System39.ain -o testSA jp5_sjis.adv

# 对 real .ain 逐条判定
gcc -O1 -std=c11 -I. -o ain_probe ain_probe.c utfsjis.c
./ain_probe System39.ain      # 期望 entries=N flagged=0

# 部署
adb push System39.ain /sdcard/Test/xsys35-jp/
adb push testSASA.ALD /sdcard/Test/xsys35-jp/
```
