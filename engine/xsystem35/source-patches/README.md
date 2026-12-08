# source-patches/ —— 对 xsystem35 源码的自身补丁

这里的 patch 作用于 **xsystem35 源码**（不是 SDL2 依赖，后者见 `../patches/`）。
上游 `kichikuou/xsystem35-sdl2` 不接受这类改动，因此这些补丁由本项目自己维护：
`scripts/build-xsys35.sh` 在 checkout 固定 commit 之后按文件名顺序对**未改动的源码树**逐个应用，
上游推进基线时由我们负责 rebase（见 `../BUILD.md` §3.5）。

| patch | 作用 | 依赖 |
| --- | --- | --- |
| `0001-scenario-page-bounds.patch` | 页边界成为权威：`sl_getc` 越界即致命并报 page/offset/size，`sl_jmpNear` 验界，`sl_jmpFar2` 越界夹回页入口，`*At` 防溢出、越界返回 0，`message()`/`strbuf` 按需增长，`sl_init` 处理 page 0 失败 | — |
| `0002-fatal-error-logging.patch` | `sys_error()` 先写日志再弹框（Android 上弹框是 no-op，致命原因会彻底消失） | 无（独立） |
| `0003-ain-loader-bounds.patch` | `s39ain_init()` 全部读操作由带边界的游标完成；尾部 4 字节显式清零；`malloc` 判 NULL；失败时 `free` 并清零结构体 | 无（独立） |
| `0004-gbk-encoding.patch` | `CharacterEncoding` 增加 GBK；`gbk2utf`/`utf2gbk` 镜像 SJIS 那对；`codeconv` 任意两编码经 UTF-8 互转；`gbk_table.h` 单向码表、反向表首次使用时构建 | `0001`（同文件不同函数，可单独应用） |
| `0005-gbk-integration.patch` | 三处探测点（`.ain` MSGI 表、首条执行的消息、窗口标题）接入编码判定，全部在 `sys_isCharacterEncodingLocked()` 之下；`cmd_check.c` 游程解码增加 GBK 分支；字体侧优先选带简体覆盖的系统字体（以 `这` U+8FD9 判定） | `0004` |

## 来源与许可

`0004` / `0005` 的转码与探测实现取自 [AliceHub](https://github.com/TomorrowX6/AliceHub) 的 xsystem35，
GPL-2.0-or-later，与本项目一致。其余三个由本项目编写。

## 为什么必须在这里而不是上游

上游不收外部 PR（体量与维护成本考虑，先例 `nunuhara/xsystem4#397`、`kichikuou/xsystem35-sdl2#85` 均因过大被关）。
同生态的 Aether 与 AliceHub 也都是各自维护补丁自用。本项目的做法相同：补丁留在这个目录，
构建剧本每次对干净源码重放，上游 bump 时我们 rebase 并把补丁清单同步进 CHANGELOG。

## 验证

`0001`–`0005` 在 `18af9be`（本项目固定的 fork commit）、`021536f`（Android SDL2 上限）与 `4cabebf`（上游 master）
三个基线上 `git apply --check --3way` 全部 clean；`18af9be` 上普通 `git apply` 亦全部 clean（补丁顺序应用）。

真机与单元验证见 `../../../../tyn-contrib/xsys35-page-bounds-20261208.md`、`ain-bounds-20260808.md`、
`gbk-backport-20261208.md`、`gbk-falsepositive-test-20261208.md`。
