# Valkey 服务器（Android）

把 [Valkey](https://github.com/valkey-io/valkey)（Redis 兼容）缓存服务运行在 Android 手机上，作为局域网微服务开发时的模拟缓存服务器。

- 原生 Valkey 子进程 + Android 前台服务，锁屏/后台/划掉任务后继续运行
- App 内动态生成 `valkey.conf`，可配置端口、密码、局域网访问、内存、持久化等
- 五种常用类型（String / Hash / List / Set / ZSet）可视化增删改查
- SCAN 搜索、DB 切换、TTL、重命名、删除、实时日志、关于/许可证

> 仅面向可信局域网开发调试。默认无密码监听 `0.0.0.0`，App 会持续显示安全警告。

## 截图

| 服务 | 数据 | 详情 | 关于 |
|---|---|---|---|
| ![服务](docs/screenshots/server.png) | ![数据](docs/screenshots/data.png) | ![详情](docs/screenshots/detail.png) | ![关于](docs/screenshots/about.png) |

## 功能

- **服务管理**：启动/停止/重启、运行状态、PID、运行时长、客户端数、键数量、内存、每秒命令
- **配置**：端口、密码、仅本机/局域网、数据库数量、最大内存与淘汰策略、RDB/AOF、客户端超时、TCP Keepalive、日志级别、CPU 唤醒、附加配置
- **保活**：前台服务通知、CPU/WiFi 锁、电池优化白名单引导、MIUI 自启动提示
- **守护**：每 3 秒健康检查，异常自动重启（1s/3s/10s 退避，最多 3 次）；pidfile 接管；停止时优雅 SHUTDOWN 并保留 RDB
- **数据**：SCAN 分页、模式搜索、DB 切换、五种类型表单 CRUD、TTL 设置/移除、重命名、删除、新建键
- **日志**：实时日志、级别着色、自动滚动、清空、复制
- **关于**：App 版本、Valkey commit、BSD-3-Clause 许可证

## 环境要求

- Android SDK Platform 37、Build-Tools 37
- Android NDK `28.2.13676358`（重新编译 Valkey 时需要）
- CMake ≥ 3.24（Valkey 构建要求；SDK 自带 3.22 不满足）
- JDK 21、Git Bash（Windows）
- 目标设备：arm64-v8a，Android 12+（minSdk 30）

`local.properties` 写入 SDK 路径：

```properties
sdk.dir=D:\\Android-develop\\Android-sdk
```

## 构建

仓库已内置交叉编译好的 `app/src/main/jniLibs/arm64-v8a/libvalkey-server.so`，只构建 App 时无需 Valkey 源码：

```bash
./gradlew :app:assembleDebug
```

Release APK（个人/侧载分发，使用 debug 证书签名，可直接安装）：

```bash
./gradlew :app:assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

### 重新编译 Valkey

仓库已内置 Valkey 原生源码 `native/valkey/`（来自上游 commit `b8d6a54e7`，不含 `.git`），克隆后可直接重新编译，无需额外下载：

```bash
./tools/build-valkey-android.sh
```

脚本会把 `native/valkey` 复制到 `.build/valkey-src`，应用 Android 兼容补丁，再用 NDK 交叉编译并 strip。

- 版本信息：`native/VALKEY_VERSION.txt`
- 脚本产物：`app/src/main/jniLibs/arm64-v8a/libvalkey-server.so`、`assets/licenses/VALKEY-COPYING`、`assets/valkey-build-info.txt`
- 兼容补丁：`tools/patches/valkey-android.patch`（bionic 缺少 `pthread_cancel`、glibc 变量等适配）
- 更新上游：用 `git archive` 从新 commit 重新导出到 `native/valkey`，更新 `native/VALKEY_VERSION.txt`，并重新验证补丁
- 开发者也可通过 `VALKEY_REPO=/path/to/valkey-git ./tools/build-valkey-android.sh` 指向自己的上游 git 仓库（脚本会使用干净的 git worktree）

## 使用

1. 安装 APK，打开 App。
2. 在「配置」页按需修改端口/密码/局域网访问等；默认 `6379`、无密码、允许局域网。
3. 回到「服务」页点击「启动服务」，通知出现后局域网客户端即可连接 `手机IP:6379`。
4. 「数据」页可浏览/搜索/新建/编辑/删除键；「日志」页查看 Valkey 原始输出。
5. 运行中修改配置可选择「保存并重启」或「仅保存」；仅保存时首页会显示待生效提示。

默认生成的关键配置：

```conf
bind 0.0.0.0
protected-mode no          # 仅无密码且允许局域网时
ignore-warnings ARM64-COW-BUG
save 900 1
save 300 10
save 60 10000
appendonly no
daemonize no
```

## 实现要点

- Valkey 编译为 arm64 PIE，改名 `libvalkey-server.so` 打包进 jniLibs，由 `nativeLibraryDir` 执行（Android 10+ 不允许从 App 数据目录执行）
- `android:extractNativeLibs=true` + `jniLibs.useLegacyPackaging=true`
- App 进程被杀后通过 pidfile + 实际生效配置（`active-config.json`）接管仍存活的 Valkey，避免误杀
- commons-pool2 必须关闭 JMX（Android 无 `java.lang.management`）
- Valkey 在部分 ARM64 内核需 `ignore-warnings ARM64-COW-BUG` 才能启动

## 已知限制

- 仅打包 arm64-v8a；不支持 x86 模拟器
- 未做开机自启（按设计选择）
- 无 TLS/ACL 用户管理，适合可信局域网
- 值按 UTF-8 文本编辑，二进制内容请使用外部客户端
- MIUI 后台策略较激进，建议加入电池优化白名单、允许自启动并锁定最近任务
- API 33/34 的前台服务/通知路径尚未在真机验证（当前验证设备为 Android 12/API 31）
- 大集合截断展示：Hash/Set/ZSet 最多 500 项，List 分页 200 项

## 项目结构

```
app/                     Android 应用（Kotlin + Compose）
native/valkey/           内置的 Valkey 原生源码（不含 .git）
tools/                   Valkey 交叉编译脚本与 Android 兼容补丁
docs/superpowers/        设计文档、实现计划与真机验收记录
```

## 许可证

- App 内置的 Valkey 二进制及许可证：Valkey BSD-3-Clause，见 `app/src/main/assets/licenses/VALKEY-COPYING`
- App 自身代码暂未声明开源许可证，使用前请与作者确认
