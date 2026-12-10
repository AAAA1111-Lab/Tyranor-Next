# 构建、授权与发版配置

改动 OAuth、构建参数或发版前，须先阅读本页对应章节。固定工具链、常用验证命令和版本规则见 [根规范的构建章节](../../AGENTS.md#构建)。

## OAuth 配置

`HIKARINAGI_CLIENT_ID` 可由环境、`local.properties` 或 Gradle 属性提供（按此顺序取值）；它配置 OAuth 客户端，不应填写用户 token。

`BANGUMI_CLIENT_ID` / `BANGUMI_CLIENT_SECRET` 同理（Bangumi OAuth 令牌交换必须携带 client_secret，经 BuildConfig 注入、不入库；第三方使用者需在 bgm.tv/dev/app 自行注册，**应用回调地址必须登记为 `tyranornext://oauth/bangumi`**——授权为浏览器一次性网页流程，授权后浏览器跳转该 scheme，由 AppAuth 的 `RedirectUriReceiverActivity`（exported）接收并转发至应用内回调 Activity（exported=false）完成校验；不注册应用的用户可在应用内粘贴个人访问令牌，next.bgm.tv/demo/access-token 生成、无需应用凭据）。

`NEXTMOE_CLIENT_ID` 同理（未萌 NextMoe 为 Public Client + 强制 PKCE S256，不携带 client_secret；NextMoe 禁止自定义 scheme 与 `localhost`，在开发者控制台「用户登录」卡片开启后将回调地址登记为 **`http://127.0.0.1/callback`**，scope 勾选 `openid`、`profile`、`catalog:read`，应用运行期监听 `127.0.0.1:0` 临时环回端口接收回调并换码）。

## 测试安装与应用名

测试安装采用隔离包名 `TYRANOR_APPLICATION_ID=com.tyranor.next.ethornelltest`，避免覆盖正式安装；PowerShell 用 `$env:TYRANOR_APPLICATION_ID = 'com.tyranor.next.ethornelltest'`，操作后恢复。

`TYRANOR_APP_LABEL` 可按同一来源（环境/local.properties/Gradle 属性）注入 launcher 应用名占位符，默认回落 `@string/app_name`（见 `app/build.gradle.kts` 的 `launcherLabel`）。

## 行尾属性与旧检出恢复

补丁与两个受校验文件固定为 LF（`*.patch text eol=lf` 等，见根 `.gitattributes` 与各目录下的副本），
原因是 `git apply` 在 LF 源上遇到 CRLF 补丁会因上下文不匹配失败，而 provenance 记录的是索引字节的
SHA-256。属性只影响之后的检出，**不会重写已有工作区**。

旧检出的文件仍是 CRLF 时，按路径分别恢复已跟踪文件；不要整仓重置：

```bash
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
  可能是空的，`git restore` 不会重写这个文件。恢复后必须直接查字节，而且只查受 LF 属性约束的
  已跟踪文件——目录里正常以 CRLF 检出的 `README.md` 不该算失败：

  ```bash
  git ls-files -z -- '*.patch' \
    app/src/main/res/values/cmvs_profiles.xml \
    engine/src/main/cpp/ethornell_android.h \
  | xargs -0 grep -lU $'\r' || true        # 仍有输出 = 还是 CRLF
  git checkout-index -f -- <文件>          # 强制从索引重写工作区（绕过 stat 缓存）
  ```

  改完再按同一命令查一次，确认干净。
- 如果这些路径上**有暂存修改**，`--source=HEAD` 会把工作区写回 HEAD、索引仍是暂存版本，工作区与
  索引不一致，暂存新增的文件还会从工作区消失。`git add --renormalize` 又会把工作区内容一起暂存，
  所以顺序必须是「先冻结未暂存改动，再规范索引」，最后回放（`--source=:0` 在 git 2.56 上会报
  `could not resolve ':0'`，不要用）：

  ```bash
  # 1) 先保存未暂存改动（存成补丁文件，仓库外也能用）
  git diff -- <路径> > /tmp/worktree-before-restore.patch

  # 2) 工作区回到索引内容（丢掉未暂存改动，已备份）；此时工作区 == 索引
  git ls-files -z -- <路径> | xargs -0 git checkout-index -f --

  # 3) 规范索引：clean 过滤把 CRLF blob 变成 LF（会改暂存内容，做完核对）
  git add --renormalize -- <路径>

  # 4) 把规范化后的索引写回工作区
  git ls-files -z -- <路径> | xargs -0 git checkout-index -f --

  # 5) 回放未暂存改动；空补丁直接跳过（git apply 对空文件返回 128）
  if [ -s /tmp/worktree-before-restore.patch ]; then
    git apply --check /tmp/worktree-before-restore.patch
    git apply /tmp/worktree-before-restore.patch
  fi
  ```

  未跟踪的新补丁不在 `git diff` 里，单独拷贝备份。
- 恢复前先看 `git status --short <路径>`；有本地修改时把暂存区（`git diff --cached -- <路径>`）
  与工作区内容都备份。不要用 `git reset --hard`，那会连带丢掉其它文件的未提交改动。
- 恢复后先查 CR 字节再跑对应的 provenance 校验。`--local-static` 不比对补丁哈希，也不读取源码里的
  `Cargo.lock`：它校验 provenance 里的 ABI、vendored 头哈希、`Cargo.lock` 哈希字段与运行库哈希；
  传入 `--apk` 时才额外校验 APK 内运行库字节。只有严格来源校验（`--source-root` **或**
  `--fetch-source`）会遍历源码并比对入库文件；不能把静态校验当成锁文件或补丁完整性的门禁。
