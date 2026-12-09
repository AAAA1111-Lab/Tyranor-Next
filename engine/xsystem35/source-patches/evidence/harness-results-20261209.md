# 本地 harness 实测结果（2026-12-09）

把补丁后的真实 C 源码交叉编译成 aarch64，推到设备（iQOO Neo9 / Android 17 / API 37 / arm64）
上执行，ASan + UBSan 全程开启。工具与复现步骤见 `harness/README.md`。

这一份和 `gbk-*` / `ain-bounds-*` 那几份的区别：那几份是设计期的样本比对，这一份是
**对最终入库代码的运行时验证**，覆盖全码位与畸形输入。

## 一、编码层（`utfsjis.c`，0004 + 0006）

```
utf8 validity: cases=47880 invalid=0
GBK  roundtrip: tried=21791 lossy=0
SJIS roundtrip: tried=7724 lossy=0
codeconv paths ok
fuzz: iterations=200000 invalid_utf8=0
RESULT: ALL OK
```

- **47880 个解码用例**：GBK 与 Shift_JIS 的全部二字节组合，凡解码成功的都必须产出合法 UTF-8
  —— 0 个非法。
- **GBK 往返 21791 个已定义字符**（排除了解码成 U+FFFD 的未映射对）：`gbk2utf` 再 `utf2gbk`
  必须逐字节回到原码 —— 0 个失败。这一条直接验证 0006 对扩展区与 `€`→`0x80` 的改动没破坏往返。
- **Shift_JIS 往返 7724 个**：0 个失败。另有 398 个是「同一 Unicode 多个 Shift_JIS 码」的
  重复映射（NEC/IBM 扩展），回编取其中之一，字符不变——按设计接受。
- **`codeconv` 六个方向**：`GBK→UTF8→GBK` 回到源串；`UTF8→GBK` 输出仍是 GBK 形状。
- **200000 次随机字节串**喂给 `cjk_has_text_evidence` / `cjk_looks_like_gbk` /
  `cjk_score_sample` / `gbk2utf` / `sjis2utf` / `codeconv` 三个方向：0 次非法 UTF-8，
  没有一次 sanitizer 报告。

### 证据门（`cjk_has_text_evidence`）的边界

同一份真实代码在设备上的输出：

```
GBK hanzi(盗贼据点)     gate=1 gbk=1
GBK ext(FD93FD94 龘龜)  gate=1 gbk=1
GBK fullwidth 123       gate=0 gbk=0
SJIS kanji(漢字)        gate=1 gbk=0
SJIS fullwidth 123      gate=0 gbk=0
SJIS hiragana(あいう)   gate=1 gbk=0
SJIS katakana(アイウ)   gate=1 gbk=0
SJIS kana title(ﾊﾛﾊﾛﾊﾛ｡｣) gate=1 gbk=1   ← 见下
ASCII / empty           gate=0 gbk=0
```

最后一行的误判是**半角假名与 GBK 汉字字节区间重叠**导致的固有限制，0005 时代就存在，
不是这一轮引入的。字节层面无法两全：收紧到「两个字节都在 0xA1–0xDF 就不算」会把 GBK 的
「盗」（`B5 C1`）一起否掉。因此不做字节层面的修补，改为「判不清就不消耗探测机会」，
并把限制写进 `harness/README.md`。

## 二、`.ain` 加载器（`s39ain.c`，0003）

以两个真实样本为种子做三类畸形输入，全部在 sanitizer 下跑完：

| 种子 | 截断 | 位翻转 | 长度字段极端值 | sanitizer |
| --- | --- | --- | --- | --- |
| `escalayer/System39.ain`（1 760 683 B，日文） | 400 例，1 接通 | 800 轮，794 接通 | 432 例，99 接通 | 无报告 |
| `rance04/System39.ain`（813 183 B，GBK 汉化） | 400 例，1 接通 | 800 轮，800 接通 | 432 例，345 接通 | 无报告 |

- **截断**：从 16 字节到全长均匀取点。全部按「文件太小 / 读取失败 / 解析失败」拒绝或
  在越界读取前收敛，没有一次越界。
- **位翻转**：每轮在真实文件里随机翻 1–24 个位。大量用例仍然「接通」——说明加载器对
  损坏数据是宽容的（能读出结构就继续），但没有一次读到分配区之外。
- **长度字段极端值**：把头部后 48 字节内每个位置依次写成 `0/1/0x7f/0x80/0xff/0x100/
  0xffff/0x7fffffff/0xffffffff`，直接压 `dllnum`、各表计数这类长度字段。

合计 3264 个畸形用例，**ASan 与 UBSan 零报告**。这是 0003「按文件大小设界」的直接运行时证据。

**未覆盖**：`0001`（剧本页边界）需要 ALD 管理层才能构造输入，没有做成独立 harness；
它的证据仍是设备上跑真实作品 + `xsys35-page-bounds-20261208.md` 的样本比对。

## 三、过程中被证伪的两个怀疑

记录下来，免得下次重复怀疑：

- `codeconv(GBK, UTF8, x)` 的输出被我的第一版校验器判成「非法 UTF-8」——这个方向是
  **从 UTF-8 转成 GBK**，输出本来就不是 UTF-8。是校验器写错，不是代码错。
- ASan 报出「1.88 GB 泄漏 / 161750 次分配」——`S39AIN` 的表项指向 `s39ain_init` 里
  malloc 的镜像，引擎整局持有、成功路径不释放（上游 `021536f` 同样只有三处错误分支
  `free(buf)`）。在同一个进程里反复 init 必然"泄漏"，是工具用法与引擎用法不同。
