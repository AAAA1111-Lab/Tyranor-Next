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
- 恢复前先看 `git status --short <路径>`；有本地修改时把暂存区（`git diff --cached -- <路径>`）
  与工作区内容都备份。不要用 `git reset --hard`，那会连带丢掉其它文件的未提交改动。
- 恢复后用 `git status --short <路径>` 确认工作区与索引一致，再跑对应的 provenance 校验；
  `--local-static` 只覆盖 ELF/依赖/包内字节，不比对补丁哈希，不能当作补丁完整性的门禁。
