# Android Valkey 局域网缓存服务器 — 设计文档

- 日期：2026-11-27
- 状态：已与用户确认（技术路线、数据范围、持久化、密码策略、开机自启均已确认）
- 项目路径：`E:\Programming\android\valkey`
- 上游源码：`valkey/`（Valkey master，commit `b8d6a54e`，git describe `8.0.8-646-gb8d6a54e7`）
- 真机：小米 10（`b8c24e0c`，Android 12 / API 31 / arm64-v8a / 7.6GB RAM）

## 1. 背景与目标

在 Android 真机上运行一个 Valkey 服务，作为局域网内微服务开发时使用的模拟缓存服务器。手机充当一个随时可用的 Redis/Valkey 实例，开发者无需在电脑上安装 Redis。

核心目标：

1. 在 App 内配置端口、密码、局域网访问、内存上限、持久化等常用参数，按配置动态生成 `valkey.conf` 并启动服务。
2. 前台服务 + 守护线程保证服务在后台、锁屏、划掉任务后继续运行，崩溃后自动恢复。
3. 启动后可在 App 内浏览数据，并对五种常用类型（String/Hash/List/Set/ZSet）进行增删改查。
4. 展示服务状态、指标与实时日志，便于排查连接问题。

## 2. 已确认的产品决策

| 决策 | 结论 |
|---|---|
| 服务端运行方式 | 原生 Valkey 子进程 + 前台服务（非 JNI 内嵌、非 Termux） |
| 数据 CRUD 范围 | 五种常用类型全部表单化增删改查；Stream 等其他类型只读提示 + 可删除 |
| 默认持久化 | RDB 快照默认开启，AOF 默认关闭，均可在配置页修改 |
| 默认密码 | 空密码；绑定局域网时自动关闭 protected-mode，并持续显示安全警告 |
| 开机自启 | 不做；只保证手动启动后的后台保活 |
| 单实例 | 同一时刻只运行一个 Valkey 实例 |
| 命令控制台 | 不做（五种类型表单 CRUD 已覆盖需求） |

## 3. 可行性验证结论（已完成）

- 使用 NDK `28.2.13676358` + CMake `4.0.2` 成功交叉编译 arm64 PIE 可执行文件；strip 后 3.6MB，仅依赖 `libc.so`、`libm.so`、`libdl.so`，全部是 Android 系统库。
- Valkey 源码存在 4 处 Android/bionic 不兼容点，已编写并验证补丁：
  1. bionic 不提供 `pthread_cancel` / `pthread_setcancelstate` / `pthread_setcanceltype` / `pthread_testcancel`：涉及 `bio.c`、`io_threads.c`、`debug.c`、`server.c`。处理方式：崩溃路径跳过线程取消；IO 线程改为协作式停止标志（`io_thread_shutdown[]`），正常退出时执行 cleanup handler。
  2. bionic 不提供 glibc 的 `program_invocation_name` / `program_invocation_short_name`：`setproctitle.c` 增加 `__ANDROID__` 分支，保留其余 setproctitle 逻辑。
- 将编译产物推送到真机 `/data/local/tmp` 实际运行，`PING/SET/GET/DBSIZE/SHUTDOWN` 均正确，日志正常写出，进程可正常优雅退出。
- 环境依赖已解决：原脚手架依赖要求 compileSdk 37，已安装 `platforms;android-37.0` 与 `build-tools;37.0.0`。

尚未验证、将在实现第一阶段验证的点：从 App 进程通过 `nativeLibraryDir` 执行该二进制。预期需要 `android:extractNativeLibs="true"` + `packaging.jniLibs.useLegacyPackaging=true`。若该路径不可行，退路是把二进制放入 APK 的 `lib/arm64-v8a` 并确认安装后解压目录可执行；不接受从 `filesDir` 执行（Android 10+ W^X 禁止）。

## 4. 总体架构

```
┌─────────────────────────────────────────────────────────────┐
│ Compose UI（单 Activity，底部 Tab：服务 / 数据 / 日志）        │
│  Screen + ViewModel，状态通过 StateFlow 驱动                  │
└───────────────┬──────────────────────────────┬──────────────┘
                │ 观察状态/指标/日志             │ Jedis（127.0.0.1:port）
┌───────────────▼──────────────┐    ┌──────────▼─────────────┐
│ ValkeyService（前台服务）      │    │ ValkeyClient           │
│ 通知 / 唤醒锁 / 生命周期       │    │ JedisPool + 命令封装     │
└───────────────┬──────────────┘    └────────────────────────┘
                │ 驱动
┌───────────────▼────────────────────────────────────────────┐
│ ValkeyServerManager（App 进程级单例）                         │
│ - 配置生成（valkey.conf）                                     │
│ - ProcessBuilder 启动/停止子进程                              │
│ - stdout/stderr 采集、日志环形缓冲、日志文件滚动               │
│ - watchdog：存活 + PING 检测、指标轮询、崩溃自动重启           │
│ - pidfile 接管 / 清理孤儿进程                                 │
└───────────────┬────────────────────────────────────────────┘
                │ exec
┌───────────────▼────────────────────────────────────────────┐
│ libvalkey-server.so（打包在 jniLibs，安装后位于 nativeLibraryDir）│
└────────────────────────────────────────────────────────────┘
```

设计原则：

- UI 不直接操作进程；只看 `ServerManager` 暴露的 `StateFlow`，控制动作通过 `ValkeyService`。
- 服务端是独立子进程，崩溃不会拖死 App；普通进程回收时子进程可能继续运行，`force-stop` 会连同子进程一起终止。两种结果都在下次启动时通过 pidfile + PING 判断（接管或清理）。
- 数据读写完全走 Redis 协议（Jedis），不在 App 内直接访问 RDB/AOF 文件。
- 组件边界：`SettingsRepository`（配置）、`ValkeyConfigGenerator`（纯函数生成 conf）、`ValkeyServerManager`（进程与生命周期）、`ValkeyClient`（协议命令）、`ValkeyService`（系统前台服务与保活）、UI 层。各组件通过数据类和 StateFlow 通信，便于独立替换与测试。

## 5. 模块与文件规划

```
app/src/main/java/com/bingbaihanji/valkey/
├── ValkeyApplication.kt          # 创建 AppContainer、通知渠道
├── MainActivity.kt               # 单 Activity，设置 Compose 内容
├── container/AppContainer.kt     # 手工依赖装配（无 DI 框架）
├── data/
│   ├── settings/ServerConfig.kt  # 配置数据类 + 默认值 + 校验
│   ├── settings/SettingsRepository.kt  # DataStore 读写
│   ├── client/ValkeyClient.kt    # Jedis 封装（suspend API）
│   └── model/KeyInfo.kt          # Key 摘要、类型枚举、集合分页结果
├── server/
│   ├── ValkeyConfigGenerator.kt  # ServerConfig -> valkey.conf 文本
│   ├── ValkeyServerManager.kt    # 进程、日志、watchdog、接管
│   ├── ValkeyService.kt          # 前台服务、通知、唤醒锁
│   ├── ServerState.kt            # 阶段、指标、日志行定义
│   └── LogStore.kt               # 环形缓冲 + 文件滚动
├── ui/
│   ├── AppNavHost.kt             # Navigation Compose，底部 3 Tab
│   ├── theme/...                 # 现有主题
│   ├── server/                   # 服务页 + ViewModel
│   ├── config/                   # 配置页 + ViewModel
│   ├── data/                     # 数据列表、详情、各类型编辑器 + ViewModel
│   ├── logs/                     # 日志页 + ViewModel
│   └── components/               # 通用卡片、状态徽标、确认弹窗、空状态
└── util/                         # 网络地址、时间格式化、异常映射
```

不引入 Hilt/Koin、Room、Retrofit 等额外框架，保持依赖最小化。

## 6. 配置模型与 valkey.conf 生成

### 6.1 `ServerConfig` 字段与默认值

| 字段 | 默认值 | 说明 |
|---|---|---|
| `port` | `6379` | 1024–65535 |
| `allowLan` | `true` | true → bind 0.0.0.0；false → 127.0.0.1 |
| `password` | `""` | 空表示 requirepass 不写入 |
| `databases` | `16` | 1–64 |
| `maxMemoryMb` | `0` | 0 表示不限制 |
| `maxMemoryPolicy` | `noeviction` | 常用淘汰策略下拉 |
| `rdbEnabled` | `true` | 写入默认 save 规则 |
| `aofEnabled` | `false` | appendonly yes/no |
| `timeoutSeconds` | `0` | 客户端空闲超时 |
| `tcpKeepAlive` | `300` | tcp-keepalive |
| `logLevel` | `notice` | debug/verbose/notice/warning |
| `keepCpuAwake` | `true` | 运行期间持有 PARTIAL_WAKE_LOCK |
| `extraConfig` | `""` | 原样追加到配置文件末尾 |

此外持久化保存 `wantRunning: Boolean`（用户期望服务处于运行状态），用于前台服务被系统重建后的恢复判断。

### 6.2 生成规则

`ValkeyConfigGenerator` 是纯函数：输入 `ServerConfig` + 路径上下文，输出 conf 文本。路径类配置全部由 App 决定；附加配置追加在末尾，但保存前会校验并拒绝以下保留指令（避免破坏 App 的进程与路径管理）：`dir`、`pidfile`、`dbfilename`、`daemonize`、`logfile`、`port`、`bind`、`protected-mode`、`requirepass`。其余高级参数（如淘汰、压缩、慢日志等）允许通过附加配置调整。

示例（无密码、局域网、RDB 开启、AOF 关闭）：

```
bind 0.0.0.0
port 6379
protected-mode no
databases 16
dir /data/user/0/com.bingbaihanji.valkey/files/valkey-data
dbfilename dump.rdb
pidfile /data/user/0/com.bingbaihanji.valkey/files/valkey.pid
logfile ""
loglevel notice
daemonize no
supervised no
always-show-logo no
timeout 0
tcp-keepalive 300
maxmemory 0
maxmemory-policy noeviction
save 900 1
save 300 10
save 60 10000
appendonly no
io-threads 1
enable-debug-command no
# extraConfig 内容原样追加
```

规则：

- `protected-mode`：仅当 `allowLan=true` 且密码为空时为 `no`，否则 `yes`。
- 有密码时写 `requirepass "<escaped>"`；对 `\` 和 `"` 做转义，拒绝 NUL/CR/LF 的密码。
- `rdbEnabled=false` 时写 `save ""`；为 true 时写上述三条规则。
- `aofEnabled=true` 时写 `appendonly yes`、`appendfsync everysec`（默认 appenddirname 由 Valkey 管理）。
- `maxmemory` 以 `mb` 为单位；`maxMemoryPolicy` 直接透传白名单内的值。
- `io-threads 1` 固定：Android 上多 IO 线程不是必要能力，避免 bionic 取消语义差异带来的边缘问题。
- `daemonize no` 强制；pidfile 用于接管。
- 配置生成在每次启动前执行，运行中修改只保存设置，由用户选择“保存并重启”或“稍后生效”。

### 6.3 安全警告

`allowLan=true && password.isEmpty()` 时：

- 首页显示红色横幅：“无密码且允许局域网访问，同一网络内任何设备都可以读写数据”。
- 配置页密码输入框下方同样提示。
- 不做阻断，用户已明确选择默认无密码。

## 7. 服务生命周期与后台保活

### 7.1 启动流程

1. UI 校验配置 → 启动 `ValkeyService`（必须从前台 Activity 发起）。
2. Service 立即 `startForeground`（API < 34 使用两参重载；API ≥ 34 使用 `specialUse` 类型），通知显示“正在启动…”。
3. `ServerManager.start()`：
   - 加互斥锁，防止重复启动。
   - 若已有可接管的实例（pidfile 指向存活且 cmdline 含本 App nativeLibraryDir 的进程，且 PING 成功）→ 直接进入 RUNNING（接管模式）。
   - 否则检查端口：被占用且不是可接管实例 → 返回“端口 xxx 已被占用”。
   - 写入 `valkey.conf`，确保数据目录存在。
   - `ProcessBuilder(nativeLibraryDir/libvalkey-server.so, confPath)`，`redirectErrorStream(true)`。
   - 启动日志读取协程，读取 stdout，写入环形缓冲与日志文件。
   - 就绪探测：最多 15 秒，每秒一次“进程存活 + 带密码 PING”；超时则杀掉进程，记录最后 200 行日志并返回错误。
4. 成功后 `wantRunning=true`，Service 获取唤醒锁/WiFi 锁，通知切换为“运行中 · ip:port”。
5. 启动 watchdog 与指标轮询。

### 7.2 停止流程

1. 用户点击停止（首页按钮或通知动作）。
2. `wantRunning=false`，设置停止标志，避免 watchdog 误重启。
3. 通过 `ValkeyClient.shutdown()` 发送 `SHUTDOWN`（RDB 开启时会保存），等待进程退出最多 5 秒。
4. 未退出则 `process.destroy()` 等待 2 秒，仍未退出则 `destroyForcibly()`。
5. 清理 pidfile，状态置 STOPPED，Service 释放锁、移除通知并 `stopSelf()`。
6. 若服务未运行但存在孤儿 pid，提供清理逻辑（同一接管检查后 kill）。

### 7.3 watchdog 与自动重启

- 单一协程循环，每 3 秒执行：
  - `process.isAlive`（接管模式下检查 pid 是否存在 `/proc/<pid>`）。
  - 带密码 PING，超时 2 秒。
  - 每轮读取 INFO 更新指标。
- 连续 3 次 PING 失败或进程消失，且非用户主动停止 → 判定崩溃：
  - 记录错误与日志尾部，状态 `RESTARTING`。
  - 按 1s → 3s → 10s 退避重启（重新生成 conf），最多 3 次。
  - 稳定运行超过 60 秒后重置重启计数。
  - 3 次失败 → `ERROR`，通知显示“服务异常，点击查看日志”。
- 指标：uptime、connected_clients、used_memory(_human)、total_commands_processed、instantaneous_ops_per_sec、db0 keys、Valkey 版本。

### 7.4 接管与孤儿进程

- 启动时读取 pidfile；校验 `/proc/<pid>/cmdline` 包含 `nativeLibraryDir` 路径。
- 校验通过且带密码 PING 成功 → 接管，watchdog 改为监控 pid；UI 可用。
- pid 存活但 PING 失败 → 视为异常残留，kill 后重新启动。
- pid 不存在 → 删除陈旧 pidfile。
- 端口被非本 App 进程占用 → 明确报错，不杀外部进程。
- App 冷启动只做发现/接管，不自动新建服务；用户点击启动才创建新进程。只有前台服务被系统重建时，才依据 `wantRunning` 自动接管或重启。

### 7.5 前台服务与保活细节

- Manifest：
  - `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`
  - service 声明 `android:foregroundServiceType="specialUse"` + `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="Local Valkey cache server for LAN development"/>`
- 通知渠道 `IMPORTANCE_LOW`，内容入口打开 App；动作按钮“停止”。Android 13+ 首次启动请求 `POST_NOTIFICATIONS`；拒绝时前台服务仍可运行，但通知可能只在系统任务管理器中可见。
- `START_STICKY`；`onTaskRemoved` 不停止服务。Service 重建后依据 `wantRunning` 恢复：能接管则接管，否则重新启动。
- 唤醒锁：`PowerManager.PARTIAL_WAKE_LOCK`（`keepCpuAwake=true` 时）随运行状态获取/释放；WifiLock 使用 API 29+ 的 `WIFI_MODE_FULL_LOW_LATENCY`（低版本回退 `FULL_HIGH_PERF`）。
- 电池优化：首页卡片检测 `isIgnoringBatteryOptimizations`，未豁免时提供跳转按钮（`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`）；MIUI 另附“自启动/省电策略设为无限制”的文字指引。
- 不做开机广播接收器（用户已确认）。

## 8. 数据浏览与 CRUD

### 8.1 客户端

- Jedis `5.x` + `commons-pool2`；`JedisPool` 最大 4 连接，连接/读超时 2s/5s；配置变更后重建连接池。
- 所有命令封装为 `suspend`，内部 `Dispatchers.IO`。
- 密码认证、`SELECT db` 按数据库隔离。
- 提供统一异常映射：连接拒绝/超时/认证失败/服务未运行 → 中文提示。

### 8.2 列表页

- DB 下拉（`0..databases-1`），展示 `DBSIZE`。
- 搜索框支持 Redis glob pattern（默认 `*`），300ms 防抖。
- 使用 `SCAN cursor MATCH pattern COUNT 100` 分页，界面滚动到底部或点“加载更多”继续；不适用 `KEYS`，避免阻塞。
- 每页对 key 批量处理 `TYPE` 与 `TTL`（Jedis Pipeline），显示类型徽标与 TTL 文案（永久 / 剩余时长）。
- 点击进入详情；FAB 新建键；下拉刷新。

### 8.3 详情与编辑器

公共能力：

- 显示 key、类型、元素数量、TTL；TTL 操作：设置过期（秒/分钟/小时输入）、移除过期。
- 重命名（RENAME）、删除（DEL，二次确认）。
- 未提供表单编辑的类型（Stream 等）显示只读提示，仍允许删除整个 key。

| 类型 | 读取 | 新增/编辑 | 删除 |
|---|---|---|---|
| String | GET + STRLEN | 编辑文本值；可同时设置 TTL（KEEPTTL 保留原有 TTL） | 删除整个 key |
| Hash | HGETALL（超大时用 HSCAN 分批） | HSET 字段/值；编辑已有字段 | HDEL 字段 |
| List | LRANGE（按页加载，最大每页 200） | LPUSH/RPUSH；LSET 按索引修改 | LREM 删除指定值 |
| Set | SMEMBERS（超大时 SSCAN） | SADD 成员 | SREM 成员 |
| ZSet | ZRANGE 0 -1 WITHSCORES（超大时 ZSCAN） | ZADD 成员+分数 | ZREM 成员 |

新建键流程：底部弹层选择类型 → 输入 key 名 → 输入首个元素（按类型不同表单）→ 可选 TTL → 创建后进入详情。Redis 不支持空集合，因此必须至少提供一个元素。

限制说明：值按 UTF-8 文本展示与编辑；二进制内容可能显示为乱码，编辑会按文本写回，界面会提示“二进制内容请使用外部客户端处理”。

### 8.4 错误与空状态

- 服务未运行：数据页显示引导“先到服务页启动”。
- 命令失败：Snackbar 显示中文错误；鉴权失败提示检查密码；连接断开提示刷新或重启。
- 大集合：分页加载，避免一次拉取全部导致卡顿/内存峰值。

## 9. UI 设计

- 单 Activity + Navigation Compose；底部三个 Tab：**服务 / 数据 / 日志**。配置页从服务页顶部齿轮进入。
- 中文文案；Material 3，跟随系统深浅色；状态色：运行绿、启动中黄、停止灰、错误红。
- 服务页：状态卡片（阶段、PID、运行时长）、主操作按钮（启动/停止）、连接信息卡（局域网 IPv4 + 端口、密码状态、复制）、指标卡（客户端数/内存/keys/ops）、重启按钮、电池优化引导卡、配置摘要、安全警告。
- 配置页：分组表单（基础、持久化、高级），保存时校验；运行中保存弹窗选择“保存并重启 / 仅保存”。提供恢复默认。
- 数据页：DB 下拉、搜索、DBSIZE、键列表、加载更多、新建 FAB。
- 详情页：类型化编辑器 + TTL 卡 + 溢出菜单（重命名/删除）。
- 日志页：等宽字体、级别着色、自动滚动开关、清空（内存与当前日志文件）、复制。
- 关于：App 版本、Valkey 版本/commit、BSD 许可证入口（读取 assets 中的 COPYING）。

## 10. 打包、构建与依赖

### 10.1 构建脚本

`tools/build-valkey-android.sh`：

1. 从 `local.properties` / 环境变量定位 SDK、NDK、CMake（要求 CMake ≥ 3.24；当前机器使用 `D:/develop/cmake/cmake-4.0.2`，SDK 自带 3.22 不满足）。
2. 用 `git -C valkey worktree add --detach .build/valkey-src <commit>` 创建干净副本，避免污染用户源码。
3. 应用 `tools/patches/valkey-android.patch`（由本次已验证的 5 个文件改动生成）。
4. CMake 配置：`-DCMAKE_TOOLCHAIN_FILE=<ndk>/build/cmake/android.toolchain.cmake`、`-DANDROID_ABI=arm64-v8a`、`-DANDROID_PLATFORM=android-30`、`-DCMAKE_BUILD_TYPE=Release`、`-DBUILD_MALLOC=libc`、`-DBUILD_LUA=static`、`-DBUILD_ZSTD=no`。
5. 构建 `valkey-server`，`llvm-strip --strip-unneeded`，复制到 `app/src/main/jniLibs/arm64-v8a/libvalkey-server.so`。
6. 复制 `valkey/COPYING` 到 `app/src/main/assets/licenses/VALKEY-COPYING`；生成 `assets/valkey-build-info.txt`（版本/commit/构建时间）。
7. 输出校验：ELF AArch64、PIE、大小（strip 后约 3.6MB）。

脚本幂等：已有 worktree 时先 reset/clean 再应用补丁；补丁失败时提示上游源码已变化，需要更新补丁。

### 10.2 Gradle/Manifest 调整

- `compileSdk = 37`（已安装 `platforms;android-37.0`），`targetSdk = 36`，`minSdk = 30`。
- 若当前 AGP 9.3.3 + `android.builtInKotlin=false` 下缺少 Kotlin Android 插件，则补充 `org.jetbrains.kotlin.android`（版本与 Compose 插件一致 2.2.10）。
- `ndk { abiFilters += "arm64-v8a" }`；`packaging { jniLibs { useLegacyPackaging = true } }`；Manifest `android:extractNativeLibs="true"`。
- 依赖新增：`androidx.datastore:datastore-preferences`、`androidx.navigation:navigation-compose`、`androidx.lifecycle:lifecycle-viewmodel-compose`、`androidx.lifecycle:lifecycle-runtime-compose`、`kotlinx-coroutines-android`、`redis.clients:jedis`、`org.apache.commons:commons-pool2`、`org.slf4j:slf4j-nop`。
- 权限：`INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`WAKE_LOCK`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`。
- `allowBackup` 改为 `false`，避免缓存数据被系统备份。
- App 名称改为“Valkey 服务器”；包名保持 `com.bingbaihanji.valkey`。

### 10.3 交付物

- 可安装的 debug APK（`app/build/outputs/apk/debug/app-debug.apk`）。
- 构建脚本与补丁、设计文档、实现计划。
- 真机安装并完成验收测试。

## 11. 错误处理

| 场景 | 表现 |
|---|---|
| 端口被占用 | 启动失败，首页状态错误 + 中文说明，提示修改端口 |
| 配置文件非法 | Valkey 启动失败，展示日志尾部（含 Valkey 原始错误行） |
| 二进制无法执行 | 启动失败，提示打包配置问题（开发阶段重点验证） |
| 密码错误（UI 客户端） | 数据页提示认证失败，引导到配置页 |
| 进程崩溃 | 自动重启并通知；3 次失败转 ERROR，保留日志 |
| App 进程被杀 | 服务 START_STICKY 重建；通过 pidfile 接管或重启 |
| 服务未运行时访问数据页 | 空状态引导，不发请求 |
| 大集合/大字符串 | 分页上限提示，避免 ANR/OOM |
| 配置保存时服务运行中 | 弹窗选择重启或稍后生效 |

日志：`LogStore` 维护最多 5000 行内存环形缓冲；同时追加写入 `filesDir/logs/valkey.log`，超过 5MB 轮转为 `.1`。启动时加载文件尾部 300 行作为初始日志。

## 12. 安全与合规

- 默认无密码 + 局域网监听是用户明确选择；UI 持续警示。配置密码后 `protected-mode yes`。
- 密码不落日志；通知与首页密码默认掩码显示，提供复制。
- Valkey 二进制按 BSD-3-Clause 分发，App 内“关于/开源许可”展示 `COPYING` 原文；构建信息展示 commit。
- 不申请存储权限；数据仅保存在 App 私有目录，卸载即删除。

## 13. 验证计划

1. **构建**：脚本生成二进制；`./gradlew assembleDebug` 成功；APK 内含 `lib/arm64-v8a/libvalkey-server.so` 且解压目录可执行。
2. **安装启动**：adb 安装；App 内启动服务；通知出现；日志页可见 Valkey 启动日志。
3. **协议验证**：PC 与手机同一局域网时用外部客户端连接 `手机IP:6379` 执行 PING/SET/GET；同时用 adb forward 做协议级验证。
4. **CRUD**：五种类型分别新建、查看、编辑、删除成员/整键；TTL 设置与移除；DB 切换；搜索过滤。
5. **配置**：修改端口/密码/局域网开关/持久化，重启后生效；无密码连接被拒（开启密码后）；RDB 重启后数据保留。
6. **保活**：切后台/锁屏/划掉最近任务 5 分钟后仍可连接；观察 MIUI 是否杀进程并记录。
7. **自愈**：`adb shell` 杀死 valkey 进程，10 秒内自动重启并可连接；连续崩溃 3 次进入 ERROR。
8. **接管**：App 进程被 `am force-stop` 后重新打开，服务与子进程状态正确恢复或清理。
9. **日志**：日志实时刷新、文件轮转、清空与复制。

## 14. 风险与限制

- **App 内 exec 尚未验证**：第一阶段必须验证；不可行时按第 3 节退路处理。
- **MIUI 保活**：后台限制激进，唤醒锁 + 电池白名单 + 文字指引只能缓解，极端情况下仍可能被杀。
- **上游源码为 master**：版本不稳定，补丁绑定 commit；更新 valkey 时需重新验证补丁。
- **无 TLS/ACL**：仅适合可信局域网开发使用。
- **单实例**：端口冲突时只能修改端口，不能同时运行多个 Valkey。
- **二进制内容编辑**：仅支持 UTF-8 文本编辑，二进制值可能被破坏，界面已提示。
- **APK 体积**：native 库解压安装会增加约 4MB；可接受。

## 15. 不做（YAGNI）

开机自启、集群/哨兵/主从复制、TLS、ACL 用户管理、模块加载、多实例管理、命令控制台、数据导入导出、通知快捷启停小组件。
