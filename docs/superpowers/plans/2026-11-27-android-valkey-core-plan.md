# Android Valkey 服务器核心 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 Android 真机上构建一个可配置、可启停、可在后台保活的 Valkey 服务核心，并完成服务状态、配置、日志三块 UI，产出可安装的 APK。

**Architecture:** Valkey 用 NDK 交叉编译为 arm64 可执行文件，以 `libvalkey-server.so` 打包进 jniLibs；前台服务通过 `ProcessBuilder` 启动子进程并持有唤醒锁；`ValkeyServerManager` 负责配置生成、日志采集、watchdog 与 pid 接管；Compose UI 只订阅 StateFlow，通过 Service 控制启停；核心客户端使用 Jedis 走本机 Redis 协议完成 PING/SHUTDOWN/INFO。

**Tech Stack:** Kotlin 2.2.10、Jetpack Compose（Material 3）、Navigation Compose、DataStore Preferences、Kotlin Coroutines、Jedis 5.2.0、Android NDK 28.2、CMake 4.x、AGP 9.3.3。

**范围说明:** 本计划为拆分后的「计划 A」，只覆盖服务核心、配置与日志 UI；数据浏览与五种类型 CRUD 由后续「计划 B（数据浏览与 CRUD）」实现。本计划结束时 App 可以安装、启动/停止 Valkey、修改配置、查看实时日志；数据 Tab 暂时显示占位提示。

---

## 0. 环境与前置条件

- 工作目录：`E:\Programming\android\valkey`
- SDK：`D:\Android-develop\Android-sdk`（已安装 platform 37.0、build-tools 37.0.0、NDK 28.2.13676358）
- CMake：`D:/develop/cmake/cmake-4.0.2-windows-x86_64/bin/cmake.exe`（在 PATH 中）；SDK 自带 3.22 不满足 Valkey 的 3.24 要求
- 真机：`b8c24e0c`（小米 10，Android 12，arm64-v8a）
- 上游源码：`valkey/`（commit `b8d6a54e`），已经完成可行性验证
- 用户规则：不编写自动化测试；每个任务以「编译/自检/真机手工验证」结束

---

## 1. 文件结构总览（计划 A）

| 路径 | 职责 |
|---|---|
| `tools/patches/valkey-android.patch` | Valkey 源码的 Android 兼容补丁（5 个文件） |
| `tools/build-valkey-android.sh` | 交叉编译、strip、拷贝到 jniLibs，生成 license/版本信息 |
| `app/src/main/jniLibs/arm64-v8a/libvalkey-server.so` | 构建产物（纳入版本库） |
| `app/src/main/assets/licenses/VALKEY-COPYING` | Valkey BSD 许可证 |
| `app/src/main/assets/valkey-build-info.txt` | 版本/commit/构建时间 |
| `app/src/main/java/com/bingbaihanji/valkey/ValkeyApplication.kt` | Application，创建 AppContainer、通知渠道 |
| `app/src/main/java/com/bingbaihanji/valkey/MainActivity.kt` | 单 Activity，挂载 Compose |
| `app/src/main/java/com/bingbaihanji/valkey/container/AppContainer.kt` | 手工依赖装配 |
| `app/src/main/java/com/bingbaihanji/valkey/data/settings/ServerConfig.kt` | 配置数据类、默认值、校验 |
| `app/src/main/java/com/bingbaihanji/valkey/data/settings/SettingsRepository.kt` | DataStore 读写 |
| `app/src/main/java/com/bingbaihanji/valkey/data/client/ValkeyClient.kt` | Jedis 封装（PING/SHUTDOWN/INFO） |
| `app/src/main/java/com/bingbaihanji/valkey/server/ValkeyConfigGenerator.kt` | 纯函数生成 valkey.conf |
| `app/src/main/java/com/bingbaihanji/valkey/server/ServerState.kt` | 阶段、指标、日志行数据类 |
| `app/src/main/java/com/bingbaihanji/valkey/server/LogStore.kt` | 日志环形缓冲 + 文件滚动 |
| `app/src/main/java/com/bingbaihanji/valkey/server/ValkeyServerManager.kt` | 进程、watchdog、接管、重启 |
| `app/src/main/java/com/bingbaihanji/valkey/server/ValkeyService.kt` | 前台服务、通知、唤醒锁 |
| `app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt` | 底部导航与路由 |
| `app/src/main/java/com/bingbaihanji/valkey/ui/AppViewModelFactory.kt` | ViewModel 工厂 |
| `app/src/main/java/com/bingbaihanji/valkey/ui/server/ServerViewModel.kt` | 服务页状态与动作 |
| `app/src/main/java/com/bingbaihanji/valkey/ui/server/ServerScreen.kt` | 首页 UI |
| `app/src/main/java/com/bingbaihanji/valkey/ui/config/ConfigViewModel.kt` | 配置草稿、校验、保存 |
| `app/src/main/java/com/bingbaihanji/valkey/ui/config/ConfigScreen.kt` | 配置表单 UI |
| `app/src/main/java/com/bingbaihanji/valkey/ui/logs/LogScreen.kt` | 实时日志 UI |
| `app/src/main/java/com/bingbaihanji/valkey/ui/data/DataPlaceholderScreen.kt` | 数据 Tab 占位（计划 B 替换） |
| `app/src/main/java/com/bingbaihanji/valkey/ui/components/Common.kt` | 状态徽标、信息行、数字输入、下拉框 |
| `app/src/main/java/com/bingbaihanji/valkey/util/NetworkUtils.kt` | 局域网 IPv4 枚举 |
| `app/src/main/java/com/bingbaihanji/valkey/util/Formatters.kt` | 运行时长等格式化 |
| `app/src/main/res/drawable/ic_valkey_notification.xml` | 通知小图标 |

---

## 任务 1：Valkey Android 补丁与交叉编译脚本

**Files:**
- Create: `tools/patches/valkey-android.patch`
- Create: `tools/build-valkey-android.sh`
- Create (generated): `app/src/main/jniLibs/arm64-v8a/libvalkey-server.so`
- Create (generated): `app/src/main/assets/licenses/VALKEY-COPYING`
- Create (generated): `app/src/main/assets/valkey-build-info.txt`
- Modify (临时): `valkey/src/{bio,debug,io_threads,server,setproctitle}.c` → 生成补丁后恢复原状

- [ ] **Step 1: 创建补丁文件**

```bash
cd E:/Programming/android/valkey
mkdir -p tools/patches
cat > tools/patches/valkey-android.patch <<'PATCH'
diff --git a/src/bio.c b/src/bio.c
index 8c89de7e8..fbedc9fdb 100644
--- a/src/bio.c
+++ b/src/bio.c
@@ -367,10 +367,20 @@ void bioDrainWorker(int type) {
  * Currently the server does this only on crash (for instance on SIGSEGV) in order
  * to perform a fast memory check without other threads messing with memory. */
 void bioKillThreads(void) {
+#ifndef __ANDROID__
     int err;
+#endif
 
     for (bio_worker_data *bwd = bio_workers; bwd != bio_worker_end; ++bwd) {
         if (pthread_equal(bwd->bio_thread_id, pthread_self())) continue;
+#ifdef __ANDROID__
+        /* Bionic does not implement pthread_cancel(). This path is only used on
+         * crash/forced shutdown, where the process is about to exit anyway. */
+        if (bwd->bio_thread_id) {
+            serverLog(LL_WARNING, "Bio worker thread #%zu left running (pthread_cancel unsupported on Android)",
+                      bioWorkerNum(bwd));
+        }
+#else
         if (bwd->bio_thread_id && pthread_cancel(bwd->bio_thread_id) == 0) {
             if ((err = pthread_join(bwd->bio_thread_id, NULL)) != 0) {
                 serverLog(LL_WARNING, "Bio worker thread #%zu cannot be joined: %s", bioWorkerNum(bwd), strerror(err));
@@ -378,6 +388,7 @@ void bioKillThreads(void) {
                 serverLog(LL_WARNING, "Bio worker thread #%zu terminated", bioWorkerNum(bwd));
             }
         }
+#endif
     }
 }
 
diff --git a/src/debug.c b/src/debug.c
index a7d424c32..3226ad0cb 100644
--- a/src/debug.c
+++ b/src/debug.c
@@ -2344,6 +2344,11 @@ int memtest_test_linux_anonymous_maps(void) {
 #endif /* HAVE_PROC_MAPS */
 
 static void killMainThread(void) {
+#ifdef __ANDROID__
+    /* Bionic does not implement pthread_cancel(); skip the fast memory test's
+     * attempt to stop the main thread. */
+    UNUSED(server.main_thread_id);
+#else
     int err;
     if (pthread_self() != server.main_thread_id && pthread_cancel(server.main_thread_id) == 0) {
         if ((err = pthread_join(server.main_thread_id, NULL)) != 0) {
@@ -2352,6 +2357,7 @@ static void killMainThread(void) {
             serverLog(LL_WARNING, "main thread terminated");
         }
     }
+#endif
 }
 
 /* Kill the running threads (other than current) in an unclean way. This function
diff --git a/src/io_threads.c b/src/io_threads.c
index 24b8b3744..b438f69a9 100644
--- a/src/io_threads.c
+++ b/src/io_threads.c
@@ -40,6 +40,11 @@ static _Thread_local mpscTicket io_thread_ticket[JOB_PRIORITY_COUNT] = {0};
 static _Thread_local list *pending_io_responses[JOB_PRIORITY_COUNT] = {NULL, NULL};
 static pthread_t io_threads[IO_THREADS_MAX_NUM] = {0};
 static pthread_mutex_t io_threads_mutex[IO_THREADS_MAX_NUM];
+#ifdef __ANDROID__
+/* Bionic does not implement pthread_cancel(). IO threads poll this flag and
+ * return cooperatively instead of being cancelled. */
+static _Atomic int io_thread_shutdown[IO_THREADS_MAX_NUM] = {0};
+#endif
 static int cur_epoll_thread = 0;
 // Main -> IO: Shared Queue (Single Producer Multi Consumer) where all IO threads pull jobs from
 static spmcQueue io_shared_inbox[JOB_PRIORITY_COUNT] = {0};
@@ -389,8 +394,14 @@ static void *IOThreadMain(void *myid) {
     int processed = 0;
     monotime work_start_time = 0;
     while (1) {
+#ifdef __ANDROID__
+        /* Cancellation point: shutdownIOThread() sets this flag instead of
+         * calling pthread_cancel(), which bionic does not provide. */
+        if (atomic_load_explicit(&io_thread_shutdown[id], memory_order_relaxed)) break;
+#else
         /* Cancellation point so that pthread_cancel() from main thread is honored. */
         pthread_testcancel();
+#endif
         size_t batch_count = 0;
         monotime prev_work_start_time = work_start_time;
         work_start_time = getMonotonicUs();
@@ -453,7 +464,13 @@ static void *IOThreadMain(void *myid) {
             }
         }
     }
+#ifndef __ANDROID__
     pthread_cleanup_pop(0);
+#else
+    /* Normal return on Android: run the cleanup handler explicitly since there
+     * was no pthread_cancel() to unwind through it. */
+    pthread_cleanup_pop(1);
+#endif
     return NULL;
 }
 
@@ -475,6 +492,9 @@ static void createIOThread(int id) {
     pthread_attr_t attr;
     serverInitThreadAttribute(&attr);
 
+#ifdef __ANDROID__
+    atomic_store_explicit(&io_thread_shutdown[id], 0, memory_order_relaxed);
+#endif
     int err = pthread_create(&tid, &attr, IOThreadMain, (void *)(long)id);
     pthread_attr_destroy(&attr);
     if (err) {
@@ -491,11 +511,18 @@ static void shutdownIOThread(int id) {
     if (tid == pthread_self()) return;
     if (tid == 0) return;
 
+#ifdef __ANDROID__
+    /* Set the cooperative stop flag before waking the thread below, otherwise an
+     * inactive thread could re-lock its mutex before observing the flag. */
+    atomic_store_explicit(&io_thread_shutdown[id], 1, memory_order_seq_cst);
+#endif
     /* Only unlock mutex for inactive threads. Active threads are already unlocked. */
     if (id >= server.active_io_threads_num) {
         pthread_mutex_unlock(&io_threads_mutex[id]);
     }
+#ifndef __ANDROID__
     pthread_cancel(tid);
+#endif
 
     if ((err = pthread_join(tid, NULL)) != 0) {
         serverLog(LL_WARNING, "IO thread(tid:%lu) cannot be joined: %s", (unsigned long)tid, strerror(err));
diff --git a/src/server.c b/src/server.c
index 9e37c72a1..a447d527e 100644
--- a/src/server.c
+++ b/src/server.c
@@ -3025,8 +3025,11 @@ void resetServerStats(void) {
  * can work reliably (default cancellability type is PTHREAD_CANCEL_DEFERRED).
  * Needed for pthread_cancel used by the fast memory test used by the crash report. */
 void makeThreadKillable(void) {
+#ifndef __ANDROID__
+    /* Bionic does not implement POSIX thread cancellation. */
     pthread_setcancelstate(PTHREAD_CANCEL_ENABLE, NULL);
     pthread_setcanceltype(PTHREAD_CANCEL_ASYNCHRONOUS, NULL);
+#endif
 }
 
 /* Return non-zero if the database is empty  */
diff --git a/src/setproctitle.c b/src/setproctitle.c
index bab01fb3c..e27f5ed65 100644
--- a/src/setproctitle.c
+++ b/src/setproctitle.c
@@ -190,7 +190,11 @@ static int spt_copyargs(int argc, char *argv[]) {
  */
 void spt_init(int argc, char *argv[]) {
         char **envp = environ;
+#ifdef __ANDROID__
+	char *base, *end, *nul;
+#else
 	char *base, *end, *nul, *tmp;
+#endif
 	int i, error, envc;
 
 	if (!(base = argv[0]))
@@ -232,7 +236,7 @@ void spt_init(int argc, char *argv[]) {
 	if (!(SPT.arg0 = strdup(argv[0])))
 		goto syerr;
 
-#if defined __linux__
+#if defined __linux__ && !defined __ANDROID__
 	if (!(tmp = strdup(program_invocation_name)))
 		goto syerr;
 
PATCH
```

- [ ] **Step 2: 恢复上游源码到干净状态**

```bash
cd E:/Programming/android/valkey
git -C valkey checkout -- src/bio.c src/debug.c src/io_threads.c src/server.c src/setproctitle.c
git -C valkey status --porcelain
```

Expected: 无输出（工作区干净）。

- [ ] **Step 3: 编写构建脚本**

```bash
cat > tools/build-valkey-android.sh <<'SCRIPT'
#!/usr/bin/env bash
# 交叉编译 Valkey 服务端为 Android arm64 可执行文件。
# 依赖：Git Bash、Android SDK（含 NDK）、CMake >= 3.24、Ninja。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VALKEY_REPO="${VALKEY_REPO:-$ROOT_DIR/valkey}"
PATCH_FILE="$ROOT_DIR/tools/patches/valkey-android.patch"
BUILD_DIR="$ROOT_DIR/.build"
SRC_DIR="$BUILD_DIR/valkey-src"
CMAKE_BUILD_DIR="$BUILD_DIR/valkey-cmake"
JNI_DIR="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a"
ASSET_DIR="$ROOT_DIR/app/src/main/assets"
ABI="${ABI:-arm64-v8a}"
ANDROID_PLATFORM="${ANDROID_PLATFORM:-android-30}"
JOBS="${JOBS:-8}"

SDK_DIR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "$SDK_DIR" && -f "$ROOT_DIR/local.properties" ]]; then
    RAW_SDK="$(sed -n 's/^sdk\.dir=//p' "$ROOT_DIR/local.properties" | head -1)"
    SDK_DIR="$(printf '%s' "$RAW_SDK" | sed 's#\\\\#/#g' | sed 's#\\:#:#g')"
fi
if [[ -z "$SDK_DIR" ]]; then
    echo "错误：未找到 Android SDK，请设置 ANDROID_SDK_ROOT 或在 local.properties 写入 sdk.dir" >&2
    exit 1
fi

NDK_DIR="${ANDROID_NDK_HOME:-}"
if [[ -z "$NDK_DIR" ]]; then
    NDK_DIR="$(find "$SDK_DIR/ndk" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1)"
fi
if [[ -z "$NDK_DIR" || ! -d "$NDK_DIR" ]]; then
    echo "错误：未找到 NDK，请设置 ANDROID_NDK_HOME" >&2
    exit 1
fi
HOST_TAG="$(ls "$NDK_DIR/toolchains/llvm/prebuilt" | head -1)"
TOOLCHAIN_FILE="$NDK_DIR/build/cmake/android.toolchain.cmake"
STRIP_BIN="$(ls "$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin/llvm-strip"* 2>/dev/null | head -1)"
TOOLCHAIN_BIN="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin"

CMAKE_BIN="${CMAKE_BIN:-$(command -v cmake || true)}"
if [[ -z "$CMAKE_BIN" ]]; then
    echo "错误：未找到 cmake，请安装 CMake >= 3.24 或设置 CMAKE_BIN" >&2
    exit 1
fi
CMAKE_VERSION="$("$CMAKE_BIN" --version | head -1 | awk '{print $3}')"
CMAKE_MAJOR="${CMAKE_VERSION%%.*}"
CMAKE_REST="${CMAKE_VERSION#*.}"
CMAKE_MINOR="${CMAKE_REST%%.*}"
if (( CMAKE_MAJOR < 3 || (CMAKE_MAJOR == 3 && CMAKE_MINOR < 24) )); then
    echo "错误：需要 CMake >= 3.24，当前为 $CMAKE_VERSION" >&2
    exit 1
fi

NINJA_BIN="${NINJA_BIN:-}"
if [[ -z "$NINJA_BIN" ]]; then
    NINJA_BIN="$(find "$SDK_DIR/cmake" -maxdepth 3 \( -name ninja.exe -o -name ninja \) 2>/dev/null | head -1 || true)"
fi
if [[ -z "$NINJA_BIN" ]]; then
    NINJA_BIN="$(command -v ninja || true)"
fi
if [[ -z "$NINJA_BIN" ]]; then
    echo "错误：未找到 ninja" >&2
    exit 1
fi

mkdir -p "$BUILD_DIR" "$JNI_DIR" "$ASSET_DIR/licenses"

# 每次从干净 worktree 构建，避免污染用户源码
if [[ -e "$SRC_DIR" ]]; then
    git -C "$VALKEY_REPO" worktree remove --force "$SRC_DIR" 2>/dev/null || rm -rf "$SRC_DIR"
fi
git -C "$VALKEY_REPO" worktree prune
git -C "$VALKEY_REPO" worktree add --detach "$SRC_DIR" "${VALKEY_COMMIT:-HEAD}"
git -C "$SRC_DIR" apply --whitespace=nowarn "$PATCH_FILE"
echo "已应用补丁：$PATCH_FILE"

mkdir -p "$CMAKE_BUILD_DIR"
"$CMAKE_BIN" -S "$SRC_DIR" -B "$CMAKE_BUILD_DIR" -G Ninja \
    -DCMAKE_MAKE_PROGRAM="$NINJA_BIN" \
    -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN_FILE" \
    -DANDROID_ABI="$ABI" \
    -DANDROID_PLATFORM="$ANDROID_PLATFORM" \
    -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_MALLOC=libc \
    -DBUILD_LUA=static \
    -DBUILD_ZSTD=no

"$CMAKE_BIN" --build "$CMAKE_BUILD_DIR" --target valkey-server -j "$JOBS"

"$STRIP_BIN" --strip-unneeded "$CMAKE_BUILD_DIR/bin/valkey-server"
cp "$CMAKE_BUILD_DIR/bin/valkey-server" "$JNI_DIR/libvalkey-server.so"
chmod 644 "$JNI_DIR/libvalkey-server.so"

cp "$VALKEY_REPO/COPYING" "$ASSET_DIR/licenses/VALKEY-COPYING"
VALKEY_COMMIT_ID="$(git -C "$VALKEY_REPO" rev-parse --short HEAD)"
VALKEY_DESCRIBE="$(git -C "$VALKEY_REPO" describe --tags --always 2>/dev/null || echo unknown)"
{
    echo "valkey_commit=$VALKEY_COMMIT_ID"
    echo "valkey_describe=$VALKEY_DESCRIBE"
    echo "abi=$ABI"
    echo "platform=$ANDROID_PLATFORM"
    echo "built_at=$(date '+%Y-%m-%d %H:%M:%S')"
} > "$ASSET_DIR/valkey-build-info.txt"

echo "构建完成：$JNI_DIR/libvalkey-server.so"
ls -lh "$JNI_DIR/libvalkey-server.so"
"$TOOLCHAIN_BIN/llvm-readelf" -h "$JNI_DIR/libvalkey-server.so" | grep -E "Class|Machine|Type" || true
SCRIPT
chmod +x tools/build-valkey-android.sh
```

- [ ] **Step 4: 执行构建**

```bash
cd E:/Programming/android/valkey
./tools/build-valkey-android.sh
```

Expected:
- 输出 `构建完成：.../app/src/main/jniLibs/arm64-v8a/libvalkey-server.so`
- `ls -lh` 显示约 3.6MB
- `readelf` 显示 `ELF64`、`AArch64`、`DYN`

- [ ] **Step 5: 校验生成物**

```bash
cd E:/Programming/android/valkey
ls -l app/src/main/jniLibs/arm64-v8a/libvalkey-server.so
ls -l app/src/main/assets/licenses/VALKEY-COPYING app/src/main/assets/valkey-build-info.txt
cat app/src/main/assets/valkey-build-info.txt
```

Expected: 文件均存在；构建信息包含 commit `b8d6a54e`、abi `arm64-v8a`。

- [ ] **Step 6: 提交**

```bash
cd E:/Programming/android/valkey
git add tools/patches/valkey-android.patch tools/build-valkey-android.sh app/src/main/jniLibs/arm64-v8a/libvalkey-server.so app/src/main/assets/licenses/VALKEY-COPYING app/src/main/assets/valkey-build-info.txt
git commit -m "添加 Valkey Android 交叉编译脚本、兼容补丁与二进制"
```

---

## 任务 2：Gradle、依赖与 Manifest 改造

**Files:**
- Modify: `gradle/libs.versions.toml`
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `app/src/main/res/values/strings.xml`
- Create: `app/src/main/res/drawable/ic_valkey_notification.xml`

- [ ] **Step 1: 更新版本目录**

`gradle/libs.versions.toml` 新内容：

```toml
[versions]
agp = "9.3.3"
coreKtx = "1.19.1"
junit = "4.13.2"
junitVersion = "1.3.0"
espressoCore = "3.7.0"
lifecycleRuntimeKtx = "2.11.1"
activityCompose = "1.13.0"
kotlin = "2.2.10"
composeBom = "2026.02.01"
navigationCompose = "2.10.2"
datastore = "1.3.0"
coroutines = "1.10.2"
jedis = "5.2.0"
commonsPool2 = "2.12.1"
slf4j = "2.0.20"

[libraries]
androidx-core-ktx = { group = "androidx.core", name = "core-ktx", version.ref = "coreKtx" }
junit = { group = "junit", name = "junit", version.ref = "junit" }
androidx-junit = { group = "androidx.test.ext", name = "junit", version.ref = "junitVersion" }
androidx-espresso-core = { group = "androidx.test.espresso", name = "espresso-core", version.ref = "espressoCore" }
androidx-lifecycle-runtime-ktx = { group = "androidx.lifecycle", name = "lifecycle-runtime-ktx", version.ref = "lifecycleRuntimeKtx" }
androidx-lifecycle-runtime-compose = { group = "androidx.lifecycle", name = "lifecycle-runtime-compose", version.ref = "lifecycleRuntimeKtx" }
androidx-lifecycle-viewmodel-compose = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-compose", version.ref = "lifecycleRuntimeKtx" }
androidx-activity-compose = { group = "androidx.activity", name = "activity-compose", version.ref = "activityCompose" }
androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
androidx-compose-ui = { group = "androidx.compose.ui", name = "ui" }
androidx-compose-ui-graphics = { group = "androidx.compose.ui", name = "ui-graphics" }
androidx-compose-ui-tooling = { group = "androidx.compose.ui", name = "ui-tooling" }
androidx-compose-ui-tooling-preview = { group = "androidx.compose.ui", name = "ui-tooling-preview" }
androidx-compose-ui-test-manifest = { group = "androidx.compose.ui", name = "ui-test-manifest" }
androidx-compose-ui-test-junit4 = { group = "androidx.compose.ui", name = "ui-test-junit4" }
androidx-compose-material3 = { group = "androidx.compose.material3", name = "material3" }
androidx-compose-material-icons-core = { group = "androidx.compose.material", name = "material-icons-core" }
androidx-navigation-compose = { group = "androidx.navigation", name = "navigation-compose", version.ref = "navigationCompose" }
androidx-datastore-preferences = { group = "androidx.datastore", name = "datastore-preferences", version.ref = "datastore" }
kotlinx-coroutines-android = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-android", version.ref = "coroutines" }
jedis = { group = "redis.clients", name = "jedis", version.ref = "jedis" }
commons-pool2 = { group = "org.apache.commons", name = "commons-pool2", version.ref = "commonsPool2" }
slf4j-nop = { group = "org.slf4j", name = "slf4j-nop", version.ref = "slf4j" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
```

- [ ] **Step 2: 更新 `app/build.gradle.kts`**

```kotlin
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.bingbaihanji.valkey"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.bingbaihanji.valkey"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.jedis)
    implementation(libs.commons.pool2)
    implementation(libs.slf4j.nop)

    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
```

- [ ] **Step 3: 更新 Manifest**

`app/src/main/AndroidManifest.xml` 新内容：

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
    <uses-permission android:name="android.permission.CHANGE_WIFI_STATE" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />

    <application
        android:name=".ValkeyApplication"
        android:allowBackup="false"
        android:dataExtractionRules="@xml/data_extraction_rules"
        android:extractNativeLibs="true"
        android:fullBackupContent="@xml/backup_rules"
        android:icon="@mipmap/ic_launcher"
        android:label="@string/app_name"
        android:roundIcon="@mipmap/ic_launcher_round"
        android:supportsRtl="true"
        android:theme="@style/Theme.Valkey">

        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:label="@string/app_name"
            android:theme="@style/Theme.Valkey"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <service
            android:name=".server.ValkeyService"
            android:exported="false"
            android:foregroundServiceType="specialUse"
            android:stopWithTask="false">
            <property
                android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                android:value="Local Valkey cache server for LAN development" />
        </service>
    </application>

</manifest>
```

- [ ] **Step 4: 通知图标与字符串**

`app/src/main/res/drawable/ic_valkey_notification.xml`：

```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="M12,2C6.48,2 2,3.79 2,6s4.48,4 10,4 10,-1.79 10,-4 -4.48,-4 -10,-4zM2,8v4c0,2.21 4.48,4 10,4s10,-1.79 10,-4V8c-1.87,1.24 -5.62,2 -10,2S3.87,9.24 2,8zM2,14v4c0,2.21 4.48,4 10,4s10,-1.79 10,-4v-4c-1.87,1.24 -5.62,2 -10,2S3.87,15.24 2,14z" />
</vector>
```

`app/src/main/res/values/strings.xml`：

```xml
<resources>
    <string name="app_name">Valkey 服务器</string>
    <string name="notification_channel_name">Valkey 服务</string>
    <string name="notification_channel_description">保持本机 Valkey 缓存在后台运行</string>
</resources>
```

- [ ] **Step 5: 编译空壳**

```bash
cd E:/Programming/android/valkey
./gradlew :app:assembleDebug --console=plain
```

Expected: `BUILD SUCCESSFUL`，产物 `app/build/outputs/apk/debug/app-debug.apk` 存在。
若依赖版本解析失败，按错误提示改为同系列可用版本（只调版本号，不改架构）。

- [ ] **Step 6: 提交**

```bash
cd E:/Programming/android/valkey
git add gradle/libs.versions.toml app/build.gradle.kts app/src/main/AndroidManifest.xml app/src/main/res/values/strings.xml app/src/main/res/drawable/ic_valkey_notification.xml
git commit -m "配置 Android 构建、依赖、权限与前台服务声明"
```

---

## 任务 3：配置数据模型与 DataStore

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/data/settings/ServerConfig.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/data/settings/SettingsRepository.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/util/Formatters.kt`

- [ ] **Step 1: 编写 `ServerConfig.kt`**

```kotlin
package com.bingbaihanji.valkey.data.settings

data class ServerConfig(
    val port: Int = DEFAULT_PORT,
    val allowLan: Boolean = true,
    val password: String = "",
    val databases: Int = 16,
    val maxMemoryMb: Int = 0,
    val maxMemoryPolicy: String = "noeviction",
    val rdbEnabled: Boolean = true,
    val aofEnabled: Boolean = false,
    val timeoutSeconds: Int = 0,
    val tcpKeepAlive: Int = 300,
    val logLevel: String = "notice",
    val keepCpuAwake: Boolean = true,
    val extraConfig: String = "",
) {
    val bindAddress: String
        get() = if (allowLan) "0.0.0.0" else "127.0.0.1"

    val hasPassword: Boolean
        get() = password.isNotBlank()

    fun validate(): List<String> = buildList {
        if (port !in 1024..65535) add("端口必须在 1024–65535 之间")
        if (databases !in 1..64) add("数据库数量必须在 1–64 之间")
        if (maxMemoryMb < 0) add("最大内存不能为负数")
        if (timeoutSeconds < 0) add("客户端超时不能为负数")
        if (tcpKeepAlive < 0) add("TCP Keepalive 不能为负数")
        if (password.length > 512) add("密码长度不能超过 512 个字符")
        if (password.any { it == '\n' || it == '\r' || it == '\u0000' }) {
            add("密码不能包含换行或空字符")
        }
        if (maxMemoryPolicy !in MAX_MEMORY_POLICIES) add("不支持的淘汰策略")
        if (logLevel !in LOG_LEVELS) add("不支持的日志级别")
        extraConfig.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { it.split(Regex("\\s+"), limit = 2).first().lowercase() }
            .filter { it in RESERVED_EXTRA_DIRECTIVES }
            .forEach { add("附加配置不能包含保留指令：$it") }
    }

    companion object {
        const val DEFAULT_PORT = 6379
        val MAX_MEMORY_POLICIES = listOf(
            "noeviction",
            "allkeys-lru",
            "allkeys-lfu",
            "allkeys-random",
            "volatile-lru",
            "volatile-lfu",
            "volatile-random",
            "volatile-ttl",
        )
        val LOG_LEVELS = listOf("debug", "verbose", "notice", "warning")
        val RESERVED_EXTRA_DIRECTIVES = setOf(
            "dir", "pidfile", "dbfilename", "daemonize", "logfile",
            "port", "bind", "protected-mode", "requirepass",
        )
    }
}
```

- [ ] **Step 2: 编写 `SettingsRepository.kt`**

```kotlin
package com.bingbaihanji.valkey.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "valkey_settings")

class SettingsRepository(private val context: Context) {

    val configFlow: Flow<ServerConfig> = context.dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { it.toServerConfig() }

    suspend fun current(): ServerConfig = configFlow.first()

    suspend fun update(transform: (ServerConfig) -> ServerConfig) {
        context.dataStore.edit { prefs ->
            val next = transform(prefs.toServerConfig())
            prefs[Keys.port] = next.port
            prefs[Keys.allowLan] = next.allowLan
            prefs[Keys.password] = next.password
            prefs[Keys.databases] = next.databases
            prefs[Keys.maxMemoryMb] = next.maxMemoryMb
            prefs[Keys.maxMemoryPolicy] = next.maxMemoryPolicy
            prefs[Keys.rdbEnabled] = next.rdbEnabled
            prefs[Keys.aofEnabled] = next.aofEnabled
            prefs[Keys.timeoutSeconds] = next.timeoutSeconds
            prefs[Keys.tcpKeepAlive] = next.tcpKeepAlive
            prefs[Keys.logLevel] = next.logLevel
            prefs[Keys.keepCpuAwake] = next.keepCpuAwake
            prefs[Keys.extraConfig] = next.extraConfig
        }
    }

    suspend fun setWantRunning(value: Boolean) {
        context.dataStore.edit { it[Keys.wantRunning] = value }
    }

    suspend fun isWantRunning(): Boolean =
        context.dataStore.data.first()[Keys.wantRunning] ?: false

    private fun Preferences.toServerConfig(): ServerConfig {
        val defaults = ServerConfig()
        return ServerConfig(
            port = this[Keys.port] ?: defaults.port,
            allowLan = this[Keys.allowLan] ?: defaults.allowLan,
            password = this[Keys.password] ?: defaults.password,
            databases = this[Keys.databases] ?: defaults.databases,
            maxMemoryMb = this[Keys.maxMemoryMb] ?: defaults.maxMemoryMb,
            maxMemoryPolicy = this[Keys.maxMemoryPolicy] ?: defaults.maxMemoryPolicy,
            rdbEnabled = this[Keys.rdbEnabled] ?: defaults.rdbEnabled,
            aofEnabled = this[Keys.aofEnabled] ?: defaults.aofEnabled,
            timeoutSeconds = this[Keys.timeoutSeconds] ?: defaults.timeoutSeconds,
            tcpKeepAlive = this[Keys.tcpKeepAlive] ?: defaults.tcpKeepAlive,
            logLevel = this[Keys.logLevel] ?: defaults.logLevel,
            keepCpuAwake = this[Keys.keepCpuAwake] ?: defaults.keepCpuAwake,
            extraConfig = this[Keys.extraConfig] ?: defaults.extraConfig,
        )
    }

    private object Keys {
        val port = intPreferencesKey("port")
        val allowLan = booleanPreferencesKey("allow_lan")
        val password = stringPreferencesKey("password")
        val databases = intPreferencesKey("databases")
        val maxMemoryMb = intPreferencesKey("max_memory_mb")
        val maxMemoryPolicy = stringPreferencesKey("max_memory_policy")
        val rdbEnabled = booleanPreferencesKey("rdb_enabled")
        val aofEnabled = booleanPreferencesKey("aof_enabled")
        val timeoutSeconds = intPreferencesKey("timeout_seconds")
        val tcpKeepAlive = intPreferencesKey("tcp_keepalive")
        val logLevel = stringPreferencesKey("log_level")
        val keepCpuAwake = booleanPreferencesKey("keep_cpu_awake")
        val extraConfig = stringPreferencesKey("extra_config")
        val wantRunning = booleanPreferencesKey("want_running")
    }
}
```

- [ ] **Step 3: 编写 `Formatters.kt`**

```kotlin
package com.bingbaihanji.valkey.util

object Formatters {

    fun uptime(totalSeconds: Long): String {
        if (totalSeconds <= 0) return "—"
        val days = totalSeconds / 86_400
        val hours = (totalSeconds % 86_400) / 3_600
        val minutes = (totalSeconds % 3_600) / 60
        val seconds = totalSeconds % 60
        return buildString {
            if (days > 0) append("${days}天 ")
            if (days > 0 || hours > 0) append("%02d时 ".format(hours))
            if (days > 0 || hours > 0 || minutes > 0) append("%02d分 ".format(minutes))
            append("%02d秒".format(seconds))
        }.trim()
    }

    fun ttl(seconds: Long): String = when {
        seconds == -1L -> "永久"
        seconds == -2L -> "不存在"
        seconds >= 86_400 -> "${seconds / 86_400}天"
        seconds >= 3_600 -> "${seconds / 3_600}小时"
        seconds >= 60 -> "${seconds / 60}分钟"
        else -> "${seconds}秒"
    }
}
```

- [ ] **Step 4: 编译自检**

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。若报缺少 Kotlin 插件，回看任务 2 的 plugins 配置。

- [ ] **Step 5: 提交**

```bash
cd E:/Programming/android/valkey
git add app/src/main/java/com/bingbaihanji/valkey/data/settings/ServerConfig.kt app/src/main/java/com/bingbaihanji/valkey/data/settings/SettingsRepository.kt app/src/main/java/com/bingbaihanji/valkey/util/Formatters.kt
git commit -m "添加服务配置模型与 DataStore 持久化"
```

---

## 任务 4：配置生成、服务状态与日志存储

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/server/ServerState.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/server/ValkeyConfigGenerator.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/server/LogStore.kt`

- [ ] **Step 1: 编写 `ServerState.kt`**

```kotlin
package com.bingbaihanji.valkey.server

enum class ServerPhase {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    RESTARTING,
    ERROR,
}

data class ServerState(
    val phase: ServerPhase = ServerPhase.STOPPED,
    val pid: Long? = null,
    val startedAtMillis: Long? = null,
    val adopted: Boolean = false,
    val restartAttempt: Int = 0,
    val errorMessage: String? = null,
) {
    val isRunning: Boolean
        get() = phase == ServerPhase.RUNNING
}

data class ServerMetrics(
    val uptimeSeconds: Long = 0,
    val connectedClients: Int = 0,
    val usedMemoryHuman: String = "0B",
    val totalCommands: Long = 0,
    val opsPerSec: Int = 0,
    val totalKeys: Long = 0,
    val version: String = "unknown",
)

data class LogLine(
    val timestamp: Long,
    val text: String,
) {
    val isWarningOrError: Boolean
        get() = text.contains(" # ") || text.contains("!!!") || text.contains("FATAL")
}
```

- [ ] **Step 2: 编写 `ValkeyConfigGenerator.kt`**

```kotlin
package com.bingbaihanji.valkey.server

import com.bingbaihanji.valkey.data.settings.ServerConfig
import java.io.File

object ValkeyConfigGenerator {

    fun generate(config: ServerConfig, dataDir: File, pidFile: File): String {
        val protectedMode = if (config.allowLan && !config.hasPassword) "no" else "yes"
        val passwordLine = if (config.hasPassword) {
            "requirepass \"${escape(config.password)}\""
        } else {
            null
        }

        return buildString {
            appendLine("# 由 Valkey 服务器 App 自动生成，请勿手工修改")
            appendLine("bind ${config.bindAddress}")
            appendLine("port ${config.port}")
            appendLine("protected-mode $protectedMode")
            if (passwordLine != null) appendLine(passwordLine)
            appendLine("databases ${config.databases}")
            appendLine("dir ${dataDir.absolutePath}")
            appendLine("dbfilename dump.rdb")
            appendLine("pidfile ${pidFile.absolutePath}")
            appendLine("logfile \"\"")
            appendLine("loglevel ${config.logLevel}")
            appendLine("daemonize no")
            appendLine("supervised no")
            appendLine("always-show-logo no")
            // Android/ARM64 内核可能触发 Valkey 的 COW 检查并拒绝启动；官方建议用该配置放行
            appendLine("ignore-warnings ARM64-COW-BUG")
            appendLine("timeout ${config.timeoutSeconds}")
            appendLine("tcp-keepalive ${config.tcpKeepAlive}")
            appendLine("maxmemory ${if (config.maxMemoryMb == 0) "0" else "${config.maxMemoryMb}mb"}")
            appendLine("maxmemory-policy ${config.maxMemoryPolicy}")
            if (config.rdbEnabled) {
                appendLine("save 900 1")
                appendLine("save 300 10")
                appendLine("save 60 10000")
            } else {
                appendLine("save \"\"")
            }
            if (config.aofEnabled) {
                appendLine("appendonly yes")
                appendLine("appendfsync everysec")
            } else {
                appendLine("appendonly no")
            }
            appendLine("io-threads 1")
            appendLine("enable-debug-command no")
            if (config.extraConfig.isNotBlank()) {
                appendLine("# ---- 附加配置 ----")
                appendLine(config.extraConfig.trimEnd())
            }
        }
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
```

- [ ] **Step 3: 编写 `LogStore.kt`**

```kotlin
package com.bingbaihanji.valkey.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class LogStore(logDir: File) {

    private val lock = Any()
    private val logFile = File(logDir, "valkey.log").apply { parentFile?.mkdirs() }
    private val fileTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    private val _lines = MutableStateFlow<List<LogLine>>(emptyList())
    val lines: StateFlow<List<LogLine>> = _lines.asStateFlow()

    init {
        loadTail()
    }

    fun append(raw: String) {
        val line = LogLine(System.currentTimeMillis(), raw.trimEnd())
        synchronized(lock) {
            _lines.value = (_lines.value + line).takeLast(MAX_MEMORY_LINES)
            appendToFile(line)
        }
    }

    fun appendSystem(message: String) {
        append("[app] $message")
    }

    fun clear() {
        synchronized(lock) {
            _lines.value = emptyList()
            runCatching { logFile.delete() }
            runCatching { rotatedFile().delete() }
        }
    }

    private fun loadTail() {
        if (!logFile.exists()) return
        runCatching {
            val tail = logFile.readLines().takeLast(300)
            _lines.value = tail.map { LogLine(System.currentTimeMillis(), it) }
        }
    }

    private fun appendToFile(line: LogLine) {
        runCatching {
            if (logFile.length() >= MAX_FILE_BYTES) {
                val rotated = rotatedFile()
                rotated.delete()
                logFile.renameTo(rotated)
            }
            val stamp = Instant.ofEpochMilli(line.timestamp)
                .atZone(ZoneId.systemDefault())
                .format(fileTimeFormatter)
            logFile.appendText("[$stamp] ${line.text}\n")
        }
    }

    private fun rotatedFile(): File = File(logFile.parentFile, "${logFile.name}.1")

    companion object {
        const val MAX_MEMORY_LINES = 5000
        const val MAX_FILE_BYTES = 5L * 1024 * 1024
    }
}
```

- [ ] **Step 4: 编译自检**

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。

- [ ] **Step 5: 提交**

```bash
cd E:/Programming/android/valkey
git add app/src/main/java/com/bingbaihanji/valkey/server/ServerState.kt app/src/main/java/com/bingbaihanji/valkey/server/ValkeyConfigGenerator.kt app/src/main/java/com/bingbaihanji/valkey/server/LogStore.kt
git commit -m "添加配置生成、服务状态与日志存储"
```

---

## 任务 5：Valkey 客户端（Jedis）

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/data/client/ValkeyClient.kt`

- [ ] **Step 1: 编写 `ValkeyClient.kt`**

```kotlin
package com.bingbaihanji.valkey.data.client

import com.bingbaihanji.valkey.data.settings.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.pool2.impl.GenericObjectPoolConfig
import redis.clients.jedis.Jedis
import redis.clients.jedis.JedisPool

class ValkeyClient {

    @Volatile
    private var pool: JedisPool? = null

    @Volatile
    private var currentConfig: ServerConfig? = null

    fun reconfigure(config: ServerConfig) {
        synchronized(this) {
            // 每次都重建连接池：服务重启后旧连接已失效，必须强制重连
            pool?.close()
            val poolConfig = GenericObjectPoolConfig<Jedis>().apply {
                maxTotal = 4
                maxIdle = 4
                minIdle = 0
                blockWhenExhausted = true
                setMaxWait(java.time.Duration.ofSeconds(2))
                // Android 没有 java.lang.management，必须关闭 commons-pool2 的 JMX 注册
                jmxEnabled = false
            }
            pool = JedisPool(
                poolConfig,
                "127.0.0.1",
                config.port,
                2000,
                5000,
                config.password.takeIf { it.isNotBlank() },
                0,
                "valkey-android",
            )
            currentConfig = config
        }
    }

    suspend fun <T> execute(block: (Jedis) -> T): T = withContext(Dispatchers.IO) {
        val currentPool = pool ?: error("Valkey 客户端尚未配置")
        currentPool.resource.use { jedis -> block(jedis) }
    }

    suspend fun ping(): Boolean =
        runCatching { execute { it.ping() == "PONG" } }.getOrDefault(false)

    suspend fun info(): Map<String, String> =
        runCatching { parseInfo(execute { it.info() }) }.getOrDefault(emptyMap())

    suspend fun shutdown() {
        runCatching { execute { it.shutdown() } }
    }

    fun close() {
        synchronized(this) {
            pool?.close()
            pool = null
            currentConfig = null
        }
    }

    private fun parseInfo(info: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        info.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val separator = line.indexOf(':')
            if (separator > 0) {
                result[line.substring(0, separator)] = line.substring(separator + 1)
            }
        }
        return result
    }
}
```

- [ ] **Step 2: 编译自检**

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。若 Jedis 构造器参数不匹配，用 `D:/Android-develop/Android-sdk` 的 `javap -classpath` 检查本地缓存 jar 的构造器列表并调整参数顺序。

- [ ] **Step 3: 提交**

```bash
cd E:/Programming/android/valkey
git add app/src/main/java/com/bingbaihanji/valkey/data/client/ValkeyClient.kt
git commit -m "添加基于 Jedis 的 Valkey 客户端基础能力"
```

---

## 任务 6：ServerManager（进程、watchdog、接管、自动重启）

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/server/ValkeyServerManager.kt`

- [ ] **Step 1: 编写 `ValkeyServerManager.kt`**

```kotlin
package com.bingbaihanji.valkey.server

import android.content.Context
import android.os.Process as AndroidProcess
import com.bingbaihanji.valkey.data.client.ValkeyClient
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

class ValkeyServerManager(
    context: Context,
    private val settings: SettingsRepository,
    private val client: ValkeyClient,
    private val logStore: LogStore,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _state = MutableStateFlow(ServerState())
    val state: StateFlow<ServerState> = _state.asStateFlow()

    private val _metrics = MutableStateFlow<ServerMetrics?>(null)
    val metrics: StateFlow<ServerMetrics?> = _metrics.asStateFlow()

    val logs: StateFlow<List<LogLine>> = logStore.lines

    private val filesDir: File
        get() = appContext.filesDir
    private val configDir: File
        get() = File(filesDir, "config")
    private val dataDir: File
        get() = File(filesDir, "valkey-data")
    private val configFile: File
        get() = File(configDir, "valkey.conf")
    private val pidFile: File
        get() = File(filesDir, "valkey.pid")
    private val binaryFile: File
        get() = File(appContext.applicationInfo.nativeLibraryDir, "libvalkey-server.so")

    private var process: Process? = null
    private var logReaderJob: Job? = null
    private var monitorJob: Job? = null
    private var restartJob: Job? = null

    @Volatile
    private var stopRequested = false

    suspend fun start(): Result<Unit> = mutex.withLock {
        startLocked(settings.current(), attempt = 0)
    }

    suspend fun stop(): Result<Unit> {
        stopRequested = true
        monitorJob?.cancel()
        restartJob?.cancel()
        return mutex.withLock {
            try {
                val snapshot = _state.value
                if (snapshot.phase == ServerPhase.STOPPED) {
                    pidFile.delete()
                    return@withLock Result.success(Unit)
                }
                _state.value = snapshot.copy(phase = ServerPhase.STOPPING, errorMessage = null)
                logStore.appendSystem("正在停止服务…")
                client.reconfigure(settings.current())
                client.shutdown()

                val current = process
                if (current != null) {
                    waitForExit(current, 5000)
                    if (current.isAlive) current.destroy()
                    if (current.isAlive) {
                        delay(2000)
                        current.destroyForcibly()
                    }
                } else {
                    val pid = snapshot.pid
                    if (pid != null) {
                        waitForPidExit(pid, 5000)
                        if (File("/proc/$pid").exists()) killPid(pid)
                    }
                }

                process = null
                logReaderJob?.cancel()
                logReaderJob = null
                pidFile.delete()
                _metrics.value = null
                _state.value = ServerState(ServerPhase.STOPPED)
                logStore.appendSystem("服务已停止")
                Result.success(Unit)
            } catch (error: Exception) {
                logStore.appendSystem("停止服务失败：${error.message}")
                _state.value = ServerState(
                    ServerPhase.ERROR,
                    errorMessage = "停止服务失败：${error.message}",
                )
                Result.failure(error)
            }
        }
    }

    suspend fun restart(): Result<Unit> {
        stop()
        return start()
    }

    suspend fun discoverAdopted(): Boolean = mutex.withLock {
        if (_state.value.phase != ServerPhase.STOPPED) return@withLock _state.value.isRunning
        if (!pidFile.exists()) return@withLock false
        val config = settings.current()
        client.reconfigure(config)
        adoptLocked(config, attempt = 0)
    }

    private suspend fun startLocked(config: ServerConfig, attempt: Int): Result<Unit> {
        if (_state.value.phase == ServerPhase.RUNNING) return Result.success(Unit)

        stopRequested = false
        val errors = config.validate()
        if (errors.isNotEmpty()) {
            val message = errors.joinToString("；")
            _state.value = ServerState(ServerPhase.ERROR, errorMessage = "配置有误：$message")
            return Result.failure(IllegalArgumentException(message))
        }

        if (!binaryFile.exists()) {
            val message = "未找到 Valkey 可执行文件，请重新安装 APK：${binaryFile.absolutePath}"
            _state.value = ServerState(ServerPhase.ERROR, errorMessage = message)
            logStore.appendSystem(message)
            return Result.failure(IllegalStateException(message))
        }

        ensureDirectories()
        client.reconfigure(config)

        if (adoptLocked(config, attempt)) return Result.success(Unit)

        if (isPortInUse(config.port)) {
            val message = "端口 ${config.port} 已被占用，请修改端口后重试"
            _state.value = ServerState(ServerPhase.ERROR, errorMessage = message)
            logStore.appendSystem(message)
            return Result.failure(IllegalStateException(message))
        }

        _state.value = ServerState(ServerPhase.STARTING, restartAttempt = attempt)
        logStore.appendSystem("正在启动 Valkey（端口 ${config.port}）…")
        configFile.writeText(ValkeyConfigGenerator.generate(config, dataDir, pidFile))

        val builder = ProcessBuilder(binaryFile.absolutePath, configFile.absolutePath)
            .redirectErrorStream(true)
            .directory(dataDir)
        builder.environment()["TMPDIR"] = filesDir.absolutePath

        val newProcess = try {
            builder.start()
        } catch (error: Exception) {
            val message = "无法启动 Valkey 进程：${error.message}"
            logStore.appendSystem(message)
            _state.value = ServerState(ServerPhase.ERROR, restartAttempt = attempt, errorMessage = message)
            return Result.failure(error)
        }

        process = newProcess
        startLogReader(newProcess)

        if (!waitUntilReady(newProcess)) {
            newProcess.destroyForcibly()
            process = null
            val tail = logStore.lines.value.takeLast(8).joinToString(" | ") { it.text }
            if (tail.isNotBlank()) logStore.appendSystem("启动失败，最近日志：$tail")
            _state.value = ServerState(
                ServerPhase.ERROR,
                restartAttempt = attempt,
                errorMessage = "Valkey 启动失败，请查看日志",
            )
            return Result.failure(IllegalStateException("Valkey 启动失败"))
        }

        val newPid = readPidFile()
        _state.value = ServerState(
            ServerPhase.RUNNING,
            pid = newPid,
            startedAtMillis = System.currentTimeMillis(),
            restartAttempt = attempt,
        )
        logStore.appendSystem("服务已启动，pid=${newPid ?: "unknown"}")
        startMonitor()
        return Result.success(Unit)
    }

    private suspend fun adoptLocked(config: ServerConfig, attempt: Int): Boolean {
        if (!pidFile.exists()) return false
        val pid = pidFile.readText().trim().toLongOrNull()
        if (pid == null) {
            pidFile.delete()
            return false
        }
        val cmdline = readProcCmdline(pid)
        if (cmdline == null) {
            pidFile.delete()
            return false
        }
        if (!cmdline.contains("valkey-server")) {
            logStore.appendSystem("pidfile 指向非 Valkey 进程，忽略 pid=$pid")
            pidFile.delete()
            return false
        }
        if (!client.ping()) {
            logStore.appendSystem("发现残留 Valkey 进程但无法连接，清理 pid=$pid")
            killPid(pid)
            pidFile.delete()
            return false
        }

        process = null
        _state.value = ServerState(
            ServerPhase.RUNNING,
            pid = pid,
            startedAtMillis = null,
            adopted = true,
            restartAttempt = attempt,
        )
        logStore.appendSystem("已接管正在运行的 Valkey 进程，pid=$pid")
        startMonitor()
        return true
    }

    private fun startLogReader(target: Process) {
        logReaderJob?.cancel()
        logReaderJob = scope.launch {
            try {
                target.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> logStore.append(line) }
                }
            } catch (error: Exception) {
                logStore.appendSystem("日志读取结束：${error.message}")
            }
        }
    }

    private fun startMonitor() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var failures = 0
            while (isActive) {
                delay(3000)
                val snapshot = _state.value
                if (snapshot.phase != ServerPhase.RUNNING) return@launch

                val alive = isTargetAlive(snapshot)
                val pingOk = alive && client.ping()
                if (!alive || !pingOk) {
                    failures = if (!alive) 3 else failures + 1
                    logStore.appendSystem("健康检查失败（$failures/3）")
                    if (failures >= 3) {
                        triggerAutoRestart()
                        return@launch
                    }
                } else {
                    failures = 0
                    updateMetrics()
                }
            }
        }
    }

    private suspend fun updateMetrics() {
        val info = client.info()
        if (info.isEmpty()) return
        val totalKeys = info.entries
            .filter { it.key.startsWith("db") }
            .sumOf { entry ->
                Regex("keys=(\\d+)").find(entry.value)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            }
        val uptime = info["uptime_in_seconds"]?.toLongOrNull() ?: 0L
        _metrics.value = ServerMetrics(
            uptimeSeconds = uptime,
            connectedClients = info["connected_clients"]?.toIntOrNull() ?: 0,
            usedMemoryHuman = info["used_memory_human"] ?: "0B",
            totalCommands = info["total_commands_processed"]?.toLongOrNull() ?: 0,
            opsPerSec = info["instantaneous_ops_per_sec"]?.toIntOrNull() ?: 0,
            totalKeys = totalKeys,
            version = info["valkey_version"] ?: info["redis_version"] ?: "unknown",
        )
        val snapshot = _state.value
        if (snapshot.startedAtMillis == null && uptime > 0) {
            _state.value = snapshot.copy(
                startedAtMillis = System.currentTimeMillis() - uptime * 1000,
            )
        }
    }

    private fun triggerAutoRestart() {
        val initialAttempt = _state.value.restartAttempt
        restartJob?.cancel()
        restartJob = scope.launch {
            var attempt = initialAttempt
            while (isActive && attempt < MAX_AUTO_RESTARTS) {
                attempt++
                if (stopRequested) return@launch
                _state.value = ServerState(
                    ServerPhase.RESTARTING,
                    restartAttempt = attempt,
                    errorMessage = "检测到服务异常，正在第 $attempt 次自动重启",
                )
                logStore.appendSystem("自动重启：第 $attempt 次")
                delay(backoffMillis(attempt))
                if (stopRequested) return@launch

                val result = mutex.withLock {
                    if (stopRequested) return@withLock Result.failure(IllegalStateException("已停止"))
                    process?.destroyForcibly()
                    process = null
                    _metrics.value = null
                    startLocked(settings.current(), attempt)
                }

                if (result.isSuccess) {
                    logStore.appendSystem("自动重启成功")
                    scope.launch {
                        delay(60_000)
                        if (_state.value.phase == ServerPhase.RUNNING) {
                            _state.value = _state.value.copy(restartAttempt = 0)
                        }
                    }
                    return@launch
                }
            }
            if (!stopRequested) {
                _state.value = ServerState(
                    ServerPhase.ERROR,
                    restartAttempt = MAX_AUTO_RESTARTS,
                    errorMessage = "连续 $MAX_AUTO_RESTARTS 次重启失败，请查看日志",
                )
                logStore.appendSystem("连续 $MAX_AUTO_RESTARTS 次重启失败，停止自动恢复")
            }
        }
    }

    private suspend fun waitUntilReady(target: Process): Boolean {
        val deadline = System.currentTimeMillis() + START_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (!target.isAlive) return false
            if (client.ping()) return true
            delay(500)
        }
        return false
    }

    private suspend fun waitForExit(target: Process, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (target.isAlive && System.currentTimeMillis() < deadline) {
            delay(100)
        }
    }

    private suspend fun waitForPidExit(pid: Long, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (File("/proc/$pid").exists() && System.currentTimeMillis() < deadline) {
            delay(100)
        }
    }

    private fun isTargetAlive(snapshot: ServerState): Boolean {
        val current = process
        if (current != null) return current.isAlive
        val pid = snapshot.pid ?: return false
        return File("/proc/$pid").exists()
    }

    private fun readPidFile(): Long? =
        runCatching { pidFile.readText().trim().toLongOrNull() }.getOrNull()

    private fun readProcCmdline(pid: Long): String? {
        val file = File("/proc/$pid/cmdline")
        if (!file.exists()) return null
        return runCatching {
            file.readText().replace('\u0000', ' ').trim()
        }.getOrNull()
    }

    private fun killPid(pid: Long) {
        runCatching { AndroidProcess.killProcess(pid.toInt()) }
        if (File("/proc/$pid").exists()) {
            runCatching { ProcessBuilder("kill", "-9", pid.toString()).start() }
        }
        logStore.appendSystem("已终止进程 pid=$pid")
    }

    private fun isPortInUse(port: Int): Boolean {
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 500)
            }
            true
        }.getOrDefault(false)
    }

    private fun ensureDirectories() {
        configDir.mkdirs()
        dataDir.mkdirs()
        File(filesDir, "logs").mkdirs()
    }

    private fun backoffMillis(attempt: Int): Long = when (attempt) {
        1 -> 1000L
        2 -> 3000L
        else -> 10_000L
    }

    companion object {
        private const val START_TIMEOUT_MS = 15_000L
        private const val MAX_AUTO_RESTARTS = 3
    }
}
```

- [ ] **Step 2: 编译自检**

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。重点检查：`Process.pid()` 在 minSdk 30 可用；`JedisPool` 构造器参数与任务 5 一致。

- [ ] **Step 3: 提交**

```bash
cd E:/Programming/android/valkey
git add app/src/main/java/com/bingbaihanji/valkey/server/ValkeyServerManager.kt
git commit -m "添加 Valkey 进程管理、健康检查与自动重启"
```

---

## 任务 7：Application、AppContainer、前台服务与保活

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/container/AppContainer.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ValkeyApplication.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/util/NetworkUtils.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/server/ValkeyService.kt`

- [ ] **Step 1: 编写 `AppContainer.kt`**

```kotlin
package com.bingbaihanji.valkey.container

import android.content.Context
import com.bingbaihanji.valkey.data.client.ValkeyClient
import com.bingbaihanji.valkey.data.settings.SettingsRepository
import com.bingbaihanji.valkey.server.LogStore
import com.bingbaihanji.valkey.server.ValkeyServerManager
import java.io.File

class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext

    val settings: SettingsRepository = SettingsRepository(appContext)
    val logStore: LogStore = LogStore(File(appContext.filesDir, "logs"))
    val client: ValkeyClient = ValkeyClient()
    val serverManager: ValkeyServerManager =
        ValkeyServerManager(appContext, settings, client, logStore)
}
```

- [ ] **Step 2: 编写 `ValkeyApplication.kt`**

```kotlin
package com.bingbaihanji.valkey

import android.app.Application
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.server.ValkeyNotifications

class ValkeyApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ValkeyNotifications.createChannel(this)
    }
}
```

- [ ] **Step 3: 编写 `NetworkUtils.kt`**

```kotlin
package com.bingbaihanji.valkey.util

import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    fun lanAddresses(): List<String> {
        return runCatching {
            NetworkInterface.getNetworkInterfaces()
                .asSequence()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { iface -> iface.inetAddresses.asSequence().map { iface to it } }
                .filter { (_, address) ->
                    address is Inet4Address && address.isSiteLocalAddress
                }
                .sortedBy { (iface, _) -> if (iface.name.startsWith("wlan")) 0 else 1 }
                .mapNotNull { (_, address) -> address.hostAddress }
                .distinct()
                .toList()
        }.getOrDefault(emptyList())
    }

    fun primaryAddress(): String = lanAddresses().firstOrNull() ?: "127.0.0.1"
}
```

- [ ] **Step 4: 编写 `ValkeyService.kt`**

```kotlin
package com.bingbaihanji.valkey.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.bingbaihanji.valkey.MainActivity
import com.bingbaihanji.valkey.R
import com.bingbaihanji.valkey.ValkeyApplication
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.util.NetworkUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ValkeyService : Service() {

    private val container: AppContainer
        get() = (application as ValkeyApplication).container
    private val manager: ValkeyServerManager
        get() = container.serverManager
    private val settings
        get() = container.settings

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var configJob: Job? = null

    private var currentConfig = ServerConfig()
    private var keepCpuAwake = true
    private var foregroundStarted = false

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        ValkeyNotifications.createChannel(this)

        configJob = scope.launch {
            settings.configFlow.collectLatest { currentConfig = it }
        }
        stateJob = scope.launch {
            manager.state.collectLatest { state ->
                updateNotification(state)
                if (state.phase == ServerPhase.RUNNING) {
                    keepCpuAwake = settings.current().keepCpuAwake
                    acquireLocks()
                } else {
                    releaseLocks()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNow(buildNotification(manager.state.value))

        when (intent?.action) {
            ACTION_START -> scope.launch(Dispatchers.IO) {
                settings.setWantRunning(true)
                manager.start()
            }

            ACTION_STOP -> scope.launch(Dispatchers.IO) {
                settings.setWantRunning(false)
                manager.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            ACTION_RESTART -> scope.launch(Dispatchers.IO) {
                settings.setWantRunning(true)
                manager.restart()
            }

            else -> scope.launch(Dispatchers.IO) {
                if (settings.isWantRunning()) {
                    manager.start()
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stateJob?.cancel()
        configJob?.cancel()
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNow(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            ServiceCompat.startForeground(
                this,
                ValkeyNotifications.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(ValkeyNotifications.NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    private fun updateNotification(state: ServerState) {
        if (!foregroundStarted) return
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.notify(
            ValkeyNotifications.NOTIFICATION_ID,
            buildNotification(state),
        )
    }

    private fun buildNotification(state: ServerState): Notification {
        val address = NetworkUtils.primaryAddress()
        val title = when (state.phase) {
            ServerPhase.STOPPED -> "Valkey 已停止"
            ServerPhase.STARTING -> "Valkey 正在启动"
            ServerPhase.RUNNING -> "Valkey 运行中 · $address:${currentConfig.port}"
            ServerPhase.STOPPING -> "Valkey 正在停止"
            ServerPhase.RESTARTING -> "Valkey 正在重启"
            ServerPhase.ERROR -> "Valkey 服务异常"
        }
        val text = state.errorMessage ?: when (state.phase) {
            ServerPhase.RUNNING -> "局域网设备可连接，点击打开 App"
            ServerPhase.ERROR -> "点击查看日志"
            else -> "正在处理…"
        }

        return NotificationCompat.Builder(this, ValkeyNotifications.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_valkey_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(0, "停止", stopPendingIntent())
            .build()
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun stopPendingIntent(): PendingIntent {
        val intent = Intent(this, ValkeyService::class.java).setAction(ACTION_STOP)
        return PendingIntent.getService(
            this,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun acquireLocks() {
        if (keepCpuAwake) {
            if (wakeLock == null) {
                val powerManager = getSystemService(PowerManager::class.java)
                wakeLock = powerManager
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Valkey::ServerWakeLock")
                    .apply {
                        setReferenceCounted(false)
                        acquire()
                    }
            }
        } else {
            releaseWakeLock()
        }

        if (wifiLock == null) {
            val wifiManager = getSystemService(WifiManager::class.java)
            wifiLock = wifiManager
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "Valkey::WifiLock")
                .apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }
    }

    private fun releaseLocks() {
        releaseWakeLock()
        wifiLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        wifiLock = null
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        wakeLock = null
    }

    companion object {
        const val ACTION_START = "com.bingbaihanji.valkey.action.START_SERVER"
        const val ACTION_STOP = "com.bingbaihanji.valkey.action.STOP_SERVER"
        const val ACTION_RESTART = "com.bingbaihanji.valkey.action.RESTART_SERVER"
    }
}

object ValkeyNotifications {
    const val CHANNEL_ID = "valkey_server"
    const val NOTIFICATION_ID = 1001

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
```

- [ ] **Step 5: 编译自检**

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。若 `ServiceCompat.startForeground` 报类型不匹配，改为 `startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)` 的三参重载（仅 API 34 分支）。

- [ ] **Step 6: 提交**

```bash
cd E:/Programming/android/valkey
git add app/src/main/java/com/bingbaihanji/valkey/container/AppContainer.kt app/src/main/java/com/bingbaihanji/valkey/ValkeyApplication.kt app/src/main/java/com/bingbaihanji/valkey/util/NetworkUtils.kt app/src/main/java/com/bingbaihanji/valkey/server/ValkeyService.kt
git commit -m "添加应用容器、局域网地址工具与前台保活服务"
```

---

## 任务 8：Compose 外壳、服务页与通用组件

**Files:**
- Modify: `app/src/main/java/com/bingbaihanji/valkey/MainActivity.kt`（整体替换）
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/AppViewModelFactory.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/components/Common.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/server/ServerViewModel.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/server/ServerScreen.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/data/DataPlaceholderScreen.kt`

- [ ] **Step 1: 替换 `MainActivity.kt`**

```kotlin
package com.bingbaihanji.valkey

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.bingbaihanji.valkey.ui.ValkeyApp
import com.bingbaihanji.valkey.ui.theme.ValkeyTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as ValkeyApplication).container
        setContent {
            ValkeyTheme {
                ValkeyApp(container)
            }
        }
    }
}
```

- [ ] **Step 2: 编写 `AppViewModelFactory.kt`**

```kotlin
package com.bingbaihanji.valkey.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.ui.server.ServerViewModel

class AppViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
        modelClass.isAssignableFrom(ServerViewModel::class.java) ->
            ServerViewModel(container) as T

        else -> error("未知的 ViewModel：${modelClass.name}")
    }
}
```

- [ ] **Step 3: 编写 `Common.kt`**

```kotlin
package com.bingbaihanji.valkey.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bingbaihanji.valkey.server.ServerPhase

@Composable
fun StatusBadge(phase: ServerPhase) {
    val runningColor = Color(0xFF2E7D32)
    val (label, color) = when (phase) {
        ServerPhase.STOPPED -> "已停止" to MaterialTheme.colorScheme.onSurfaceVariant
        ServerPhase.STARTING -> "启动中" to MaterialTheme.colorScheme.tertiary
        ServerPhase.RUNNING -> "运行中" to runningColor
        ServerPhase.STOPPING -> "停止中" to MaterialTheme.colorScheme.tertiary
        ServerPhase.RESTARTING -> "重启中" to MaterialTheme.colorScheme.tertiary
        ServerPhase.ERROR -> "异常" to MaterialTheme.colorScheme.error
    }
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            modifier = Modifier.width(96.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
fun SectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            content()
        }
    }
}

@Composable
fun MetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.background(Color.Transparent),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
```

- [ ] **Step 4: 编写 `ServerViewModel.kt`**

```kotlin
package com.bingbaihanji.valkey.ui.server

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.server.ServerMetrics
import com.bingbaihanji.valkey.server.ServerState
import com.bingbaihanji.valkey.server.ValkeyService
import com.bingbaihanji.valkey.util.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ServerViewModel(private val container: AppContainer) : ViewModel() {

    private val manager = container.serverManager

    val state: StateFlow<ServerState> = manager.state
    val metrics: StateFlow<ServerMetrics?> = manager.metrics
    val config: StateFlow<ServerConfig> = container.settings.configFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        ServerConfig(),
    )

    private val _addresses = MutableStateFlow(NetworkUtils.lanAddresses())
    val addresses: StateFlow<List<String>> = _addresses.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    init {
        // 文件/网络探测不能跑在主线程
        viewModelScope.launch(Dispatchers.IO) {
            // 冷启动发现孤儿进程：接管后立即拉起前台服务，保证通知与唤醒锁生效
            val adopted = manager.discoverAdopted()
            if (adopted) {
                dispatchService(
                    container.appContext,
                    ValkeyService.ACTION_START,
                    foreground = true,
                )
            }
        }
    }

    fun refreshAddresses() {
        viewModelScope.launch(Dispatchers.IO) {
            _addresses.value = NetworkUtils.lanAddresses()
        }
    }

    fun start(context: Context) {
        dispatchService(context, ValkeyService.ACTION_START, foreground = true)
    }

    fun stop(context: Context) {
        dispatchService(context, ValkeyService.ACTION_STOP, foreground = false)
    }

    fun restart(context: Context) {
        dispatchService(context, ValkeyService.ACTION_RESTART, foreground = false)
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean = runCatching {
        val powerManager = context.getSystemService(PowerManager::class.java)
        powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    fun requestBatteryOptimizationExemption(context: Context) {
        val directIntent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
        runCatching { context.startActivity(directIntent) }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun dispatchService(context: Context, action: String, foreground: Boolean) {
        val intent = Intent(context, ValkeyService::class.java).setAction(action)
        runCatching {
            if (foreground) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }.onFailure { error ->
            _events.tryEmit("操作失败：${error.message}")
        }
    }
}
```

- [ ] **Step 5: 编写 `ServerScreen.kt`**

```kotlin
package com.bingbaihanji.valkey.ui.server

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.server.ServerMetrics
import com.bingbaihanji.valkey.server.ServerPhase
import com.bingbaihanji.valkey.server.ServerState
import com.bingbaihanji.valkey.ui.components.InfoRow
import com.bingbaihanji.valkey.ui.components.MetricCell
import com.bingbaihanji.valkey.ui.components.SectionCard
import com.bingbaihanji.valkey.ui.components.StatusBadge
import com.bingbaihanji.valkey.util.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerScreen(
    container: AppContainer,
    factory: ViewModelProvider.Factory,
    onOpenConfig: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    val viewModel: ServerViewModel = viewModel(factory = factory)
    val context = LocalContext.current

    val state by viewModel.state.collectAsStateWithLifecycle()
    val metrics by viewModel.metrics.collectAsStateWithLifecycle()
    val config by viewModel.config.collectAsStateWithLifecycle()
    val addresses by viewModel.addresses.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var batteryIgnored by remember {
        mutableStateOf(viewModel.isBatteryOptimizationIgnored(context))
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { message -> snackbarHostState.showSnackbar(message) }
    }
    LaunchedEffect(state.phase) {
        batteryIgnored = viewModel.isBatteryOptimizationIgnored(context)
        viewModel.refreshAddresses()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Valkey 服务器") },
                actions = {
                    IconButton(onClick = onOpenConfig) {
                        Icon(Icons.Default.Settings, contentDescription = "配置")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { StatusCard(state, metrics) }
            item { ControlRow(state, viewModel, context) }
            item { ConnectionCard(config, addresses, state) }
            if (config.allowLan && !config.hasPassword) {
                item { SecurityWarning() }
            }
            item { MetricsCard(metrics) }
            item { BatteryCard(batteryIgnored, viewModel, context) }
            item { ConfigSummaryCard(config, onOpenConfig) }
            item {
                SectionCard("日志") {
                    Text(
                        text = state.errorMessage ?: "查看 Valkey 原始输出与 App 运行日志。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.errorMessage != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    TextButton(onClick = onOpenLogs) { Text("查看实时日志") }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(state: ServerState, metrics: ServerMetrics?) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(state.phase)
                Spacer(Modifier.weight(1f))
                state.pid?.let {
                    Text("PID $it", style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(
                text = when (state.phase) {
                    ServerPhase.STOPPED -> "服务未运行"
                    ServerPhase.STARTING -> "正在启动服务"
                    ServerPhase.RUNNING -> if (state.adopted) "服务运行中（已接管）" else "服务运行中"
                    ServerPhase.STOPPING -> "正在停止服务"
                    ServerPhase.RESTARTING -> "正在自动重启"
                    ServerPhase.ERROR -> "服务异常"
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            val detail = when {
                state.phase == ServerPhase.RUNNING && metrics != null ->
                    "已运行 ${Formatters.uptime(metrics.uptimeSeconds)}"

                state.errorMessage != null -> state.errorMessage
                else -> "启动后局域网客户端即可连接"
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ControlRow(
    state: ServerState,
    viewModel: ServerViewModel,
    context: Context,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (state.phase) {
            ServerPhase.RUNNING -> {
                Button(
                    onClick = { viewModel.stop(context) },
                    modifier = Modifier.weight(1f),
                ) { Text("停止服务") }
                OutlinedButton(
                    onClick = { viewModel.restart(context) },
                    modifier = Modifier.weight(1f),
                ) { Text("重启服务") }
            }

            ServerPhase.STOPPED, ServerPhase.ERROR -> {
                Button(
                    onClick = { viewModel.start(context) },
                    modifier = Modifier.weight(1f),
                ) { Text("启动服务") }
            }

            else -> {
                Button(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.weight(1f),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.size(8.dp))
                    Text("处理中…")
                }
            }
        }
    }
}

@Composable
private fun ConnectionCard(
    config: ServerConfig,
    addresses: List<String>,
    state: ServerState,
) {
    val context = LocalContext.current
    val address = if (!config.allowLan) "127.0.0.1" else addresses.firstOrNull() ?: "127.0.0.1"
    val endpoint = "$address:${config.port}"

    SectionCard("连接信息") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = endpoint,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Monospace,
            )
            TextButton(onClick = { copyText(context, "Valkey 地址", endpoint) }) {
                Text("复制")
            }
        }
        Text(
            text = if (state.isRunning) "正在监听，局域网客户端可连接" else "服务未运行",
            style = MaterialTheme.typography.bodySmall,
            color = if (state.isRunning) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        if (config.hasPassword) {
            InfoRow("密码", "已设置")
            TextButton(onClick = { copyText(context, "Valkey 密码", config.password) }) {
                Text("复制密码")
            }
        } else {
            Text(
                text = "密码：未设置（同一网络内可直接连接）",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (addresses.size > 1) {
            Text(
                text = "其他地址：" + addresses.drop(1).joinToString(", ") { "$it:${config.port}" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = "手机与电脑需要处于同一 Wi-Fi/局域网；IP 变化后请重新复制。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SecurityWarning() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "安全警告",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = "当前允许局域网访问且未设置密码，同一网络内任何设备都可以读写数据。建议只在可信网络使用。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun MetricsCard(metrics: ServerMetrics?) {
    SectionCard("运行指标") {
        if (metrics == null) {
            Text(
                text = "服务启动后可查看连接数、内存、键数量与每秒命令数。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MetricCell("已连接客户端", "${metrics.connectedClients}", Modifier.weight(1f))
                MetricCell("键总数", "${metrics.totalKeys}", Modifier.weight(1f))
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MetricCell("内存占用", metrics.usedMemoryHuman, Modifier.weight(1f))
                MetricCell("每秒命令", "${metrics.opsPerSec}", Modifier.weight(1f))
            }
            Text(
                text = "Valkey ${metrics.version}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BatteryCard(
    batteryIgnored: Boolean,
    viewModel: ServerViewModel,
    context: Context,
) {
    SectionCard("后台保活") {
        Text(
            text = if (batteryIgnored) {
                "已加入电池优化白名单。"
            } else {
                "为避免系统在锁屏后终止服务，建议将 App 加入电池优化白名单。"
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!batteryIgnored) {
            OutlinedButton(onClick = { viewModel.requestBatteryOptimizationExemption(context) }) {
                Text("前往设置")
            }
        }
        Text(
            text = "MIUI 额外设置：应用设置 → 自启动允许；省电策略设为「无限制」，并在最近任务中锁定本应用。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ConfigSummaryCard(config: ServerConfig, onOpenConfig: () -> Unit) {
    SectionCard("当前配置") {
        InfoRow("端口", config.port.toString())
        InfoRow("局域网访问", if (config.allowLan) "允许" else "仅本机")
        InfoRow("密码", if (config.hasPassword) "已设置" else "未设置")
        InfoRow(
            "持久化",
            when {
                config.rdbEnabled && config.aofEnabled -> "RDB + AOF"
                config.rdbEnabled -> "RDB 快照"
                config.aofEnabled -> "AOF"
                else -> "关闭"
            },
        )
        TextButton(onClick = onOpenConfig) { Text("编辑配置") }
    }
}

private fun copyText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
}
```

- [ ] **Step 6: 编写 `AppNavHost.kt`**

```kotlin
package com.bingbaihanji.valkey.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.ui.data.DataPlaceholderScreen
import com.bingbaihanji.valkey.ui.server.ServerScreen

object Routes {
    const val SERVER = "server"
    const val DATA = "data"
    const val LOGS = "logs"
    const val CONFIG = "config"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ValkeyApp(container: AppContainer) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showTabs = currentRoute == Routes.SERVER ||
        currentRoute == Routes.DATA ||
        currentRoute == Routes.LOGS

    val factory = remember(container) { AppViewModelFactory(container) }
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = Routes.SERVER,
            modifier = Modifier.weight(1f),
        ) {
            composable(Routes.SERVER) {
                ServerScreen(
                    container = container,
                    factory = factory,
                    onOpenConfig = { navController.navigate(Routes.CONFIG) },
                    onOpenLogs = { navController.navigate(Routes.LOGS) },
                )
            }
            composable(Routes.DATA) {
                DataPlaceholderScreen(onOpenServer = { navController.navigateToTab(Routes.SERVER) })
            }
            composable(Routes.CONFIG) {
                PlaceholderScreen(title = "配置", onBack = { navController.popBackStack() })
            }
            composable(Routes.LOGS) {
                PlaceholderScreen(title = "日志", onBack = { navController.popBackStack() })
            }
        }

        if (showTabs) {
            NavigationBar {
                NavigationBarItem(
                    selected = currentRoute == Routes.SERVER,
                    onClick = { navController.navigateToTab(Routes.SERVER) },
                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                    label = { Text("服务") },
                )
                NavigationBarItem(
                    selected = currentRoute == Routes.DATA,
                    onClick = { navController.navigateToTab(Routes.DATA) },
                    icon = { Icon(Icons.Default.List, contentDescription = null) },
                    label = { Text("数据") },
                )
                NavigationBarItem(
                    selected = currentRoute == Routes.LOGS,
                    onClick = { navController.navigateToTab(Routes.LOGS) },
                    icon = { Icon(Icons.Default.Info, contentDescription = null) },
                    label = { Text("日志") },
                )
            }
        }
    }
}

private fun NavHostController.navigateToTab(route: String) {
    navigate(route) {
        popUpTo(Routes.SERVER) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaceholderScreen(title: String, onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text("返回") }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "该功能将在后续计划中接入",
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}
```

- [ ] **Step 7: 编写 `DataPlaceholderScreen.kt`**

```kotlin
package com.bingbaihanji.valkey.ui.data

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataPlaceholderScreen(onOpenServer: () -> Unit) {
    Scaffold(
        topBar = { TopAppBar(title = { Text("数据浏览") }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "数据浏览与 CRUD 将在计划 B 中接入。",
                style = MaterialTheme.typography.bodyLarge,
            )
            Button(onClick = onOpenServer) { Text("去启动服务") }
        }
    }
}
```

- [ ] **Step 8: 编译自检**

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。常见问题：
- `Modifier.weight` 在非 ColumnScope 报错 → 确认只在 `Column`/`Row` 直接作用域使用。
- 图标不存在 → 换用 `Icons.Default.Home/Info/Settings`，不要使用 extended 图标。

- [ ] **Step 9: 提交**

```bash
cd E:/Programming/android/valkey
git add app/src/main/java/com/bingbaihanji/valkey/MainActivity.kt app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt app/src/main/java/com/bingbaihanji/valkey/ui/AppViewModelFactory.kt app/src/main/java/com/bingbaihanji/valkey/ui/components/Common.kt app/src/main/java/com/bingbaihanji/valkey/ui/server/ServerViewModel.kt app/src/main/java/com/bingbaihanji/valkey/ui/server/ServerScreen.kt app/src/main/java/com/bingbaihanji/valkey/ui/data/DataPlaceholderScreen.kt
git commit -m "添加 Compose 导航外壳与服务状态首页"
```

---

## 任务 9：配置页与「保存后生效」状态

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/config/ConfigViewModel.kt`
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/config/ConfigScreen.kt`
- Modify: `app/src/main/java/com/bingbaihanji/valkey/ui/components/Common.kt`（追加控件）
- Modify: `app/src/main/java/com/bingbaihanji/valkey/ui/AppViewModelFactory.kt`（注册 ConfigViewModel）
- Modify: `app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt`（替换 config 路由）
- Modify: `app/src/main/java/com/bingbaihanji/valkey/server/ServerState.kt`（增加 appliedConfig）
- Modify: `app/src/main/java/com/bingbaihanji/valkey/server/ValkeyServerManager.kt`（记录已生效配置）
- Modify: `app/src/main/java/com/bingbaihanji/valkey/server/ValkeyService.kt`（通知端口使用已生效配置）
- Modify: `app/src/main/java/com/bingbaihanji/valkey/ui/server/ServerScreen.kt`（显示待生效提示与有效连接信息）

- [ ] **Step 1: 给 `ServerState` 增加 `appliedConfig`**

`ServerState.kt` 顶部增加 import：

```kotlin
import com.bingbaihanji.valkey.data.settings.ServerConfig
```

`ServerState` 数据类改为：

```kotlin
data class ServerState(
    val phase: ServerPhase = ServerPhase.STOPPED,
    val pid: Long? = null,
    val startedAtMillis: Long? = null,
    val adopted: Boolean = false,
    val restartAttempt: Int = 0,
    val appliedConfig: ServerConfig? = null,
    val errorMessage: String? = null,
) {
    val isRunning: Boolean
        get() = phase == ServerPhase.RUNNING
}
```

- [ ] **Step 2: ServerManager 记录已生效配置**

在 `startLocked()` 成功分支中，把：

```kotlin
        val newPid = readPidFile()
        _state.value = ServerState(
            ServerPhase.RUNNING,
            pid = newPid,
            startedAtMillis = System.currentTimeMillis(),
            restartAttempt = attempt,
        )
```

改为：

```kotlin
        val newPid = readPidFile()
        _state.value = ServerState(
            ServerPhase.RUNNING,
            pid = newPid,
            startedAtMillis = System.currentTimeMillis(),
            restartAttempt = attempt,
            appliedConfig = config,
        )
```

在 `adoptLocked()` 中，把：

```kotlin
        _state.value = ServerState(
            ServerPhase.RUNNING,
            pid = pid,
            startedAtMillis = null,
            adopted = true,
            restartAttempt = attempt,
        )
```

改为：

```kotlin
        _state.value = ServerState(
            ServerPhase.RUNNING,
            pid = pid,
            startedAtMillis = null,
            adopted = true,
            restartAttempt = attempt,
            appliedConfig = config,
        )
```

停止成功后的 `_state.value = ServerState(ServerPhase.STOPPED)` 保持不变（`appliedConfig` 自动为 null）。

- [ ] **Step 3: 在 `Common.kt` 末尾追加表单控件**

```kotlin
@Composable
fun NumberField(
    label: String,
    value: Int,
    onValueChange: (Int) -> Unit,
    supportingText: String? = null,
    modifier: Modifier = Modifier,
) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            val digits = raw.filter { it.isDigit() }
            if (digits.length <= 7) {
                text = digits
                digits.toIntOrNull()?.let(onValueChange)
            }
        },
        label = { Text(label) },
        supportingText = if (supportingText != null) {
            { Text(supportingText) }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChoiceField(
    label: String,
    options: List<String>,
    value: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        onSelect(option)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    supportingText: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (supportingText != null) {
                Text(
                    text = supportingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
```

`Common.kt` 顶部补充以下**尚不存在**的 import（已有的 `fillMaxWidth`、`Row`、`Column`、`Text`、`padding`、`dp` 等不要重复添加）：

```kotlin
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.KeyboardType
```

若 `ExposedDropdownMenuAnchorType` 在当前 Compose 版本不存在，则把 `.menuAnchor(...)` 改为 `.menuAnchor()`。

- [ ] **Step 4: 编写 `ConfigViewModel.kt`**

```kotlin
package com.bingbaihanji.valkey.ui.config

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.server.ServerPhase
import com.bingbaihanji.valkey.server.ValkeyService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ConfigViewModel(private val container: AppContainer) : ViewModel() {

    private val settings = container.settings
    private val manager = container.serverManager

    private val _draft = MutableStateFlow<ServerConfig?>(null)
    val draft: StateFlow<ServerConfig?> = _draft.asStateFlow()

    private val _errors = MutableStateFlow<List<String>>(emptyList())
    val errors: StateFlow<List<String>> = _errors.asStateFlow()

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    val serverState = manager.state

    init {
        viewModelScope.launch { _draft.value = settings.current() }
    }

    fun update(transform: (ServerConfig) -> ServerConfig) {
        _draft.value = _draft.value?.let(transform)
    }

    fun resetToDefaults() {
        _draft.value = ServerConfig()
        _errors.value = emptyList()
    }

    fun save(context: Context, restart: Boolean, onSaved: () -> Unit) {
        val value = _draft.value ?: return
        val validationErrors = value.validate()
        if (validationErrors.isNotEmpty()) {
            _errors.value = validationErrors
            return
        }
        _errors.value = emptyList()
        _saving.value = true
        viewModelScope.launch {
            runCatching {
                settings.update { value }
            }.onSuccess {
                if (restart && manager.state.value.phase == ServerPhase.RUNNING) {
                    context.startService(
                        Intent(context, ValkeyService::class.java)
                            .setAction(ValkeyService.ACTION_RESTART),
                    )
                }
                onSaved()
            }.onFailure { error ->
                _errors.value = listOf("保存失败：${error.message}")
            }
            _saving.value = false
        }
    }
}
```

- [ ] **Step 5: 编写 `ConfigScreen.kt`**

```kotlin
package com.bingbaihanji.valkey.ui.config

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bingbaihanji.valkey.data.settings.ServerConfig
import com.bingbaihanji.valkey.server.ServerPhase
import com.bingbaihanji.valkey.ui.components.ChoiceField
import com.bingbaihanji.valkey.ui.components.NumberField
import com.bingbaihanji.valkey.ui.components.SectionCard
import com.bingbaihanji.valkey.ui.components.SwitchRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigScreen(
    factory: ViewModelProvider.Factory,
    onBack: () -> Unit,
) {
    val viewModel: ConfigViewModel = viewModel(factory = factory)
    val context = LocalContext.current
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val errors by viewModel.errors.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val serverState by viewModel.serverState.collectAsStateWithLifecycle()
    var showRestartDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("配置") },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text("返回") }
                },
                actions = {
                    TextButton(onClick = { viewModel.resetToDefaults() }) {
                        Text("恢复默认")
                    }
                },
            )
        },
    ) { padding ->
        val value = draft
        if (value == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (errors.isNotEmpty()) {
                    item { ValidationErrors(errors) }
                }

                item {
                    SectionCard("基础") {
                        NumberField(
                            label = "端口",
                            value = value.port,
                            onValueChange = { port -> viewModel.update { it.copy(port = port) } },
                            supportingText = "1024–65535，客户端连接端口",
                        )
                        SwitchRow(
                            title = "允许局域网访问",
                            checked = value.allowLan,
                            onCheckedChange = { allow -> viewModel.update { it.copy(allowLan = allow) } },
                            supportingText = "关闭时只监听 127.0.0.1",
                        )
                        OutlinedTextField(
                            value = value.password,
                            onValueChange = { password ->
                                viewModel.update { config -> config.copy(password = password) }
                            },
                            label = { Text("密码（可选）") },
                            singleLine = true,
                            isError = value.allowLan && value.password.isBlank(),
                            supportingText = {
                                Text(
                                    if (value.allowLan && value.password.isBlank()) {
                                        "无密码且允许局域网访问，同一网络内任何设备均可连接"
                                    } else {
                                        "留空表示不启用密码"
                                    },
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        NumberField(
                            label = "数据库数量",
                            value = value.databases,
                            onValueChange = { count -> viewModel.update { it.copy(databases = count) } },
                            supportingText = "1–64，数据页将按此数量提供 DB 选择",
                        )
                    }
                }

                item {
                    SectionCard("内存") {
                        NumberField(
                            label = "最大内存（MB）",
                            value = value.maxMemoryMb,
                            onValueChange = { memory -> viewModel.update { it.copy(maxMemoryMb = memory) } },
                            supportingText = "0 表示不限制",
                        )
                        ChoiceField(
                            label = "淘汰策略",
                            options = ServerConfig.MAX_MEMORY_POLICIES,
                            value = value.maxMemoryPolicy,
                            onSelect = { policy -> viewModel.update { it.copy(maxMemoryPolicy = policy) } },
                        )
                    }
                }

                item {
                    SectionCard("持久化") {
                        SwitchRow(
                            title = "RDB 快照",
                            checked = value.rdbEnabled,
                            onCheckedChange = { enabled -> viewModel.update { it.copy(rdbEnabled = enabled) } },
                            supportingText = "默认保存规则：900秒1次 / 300秒10次 / 60秒10000次修改",
                        )
                        SwitchRow(
                            title = "AOF 追加日志",
                            checked = value.aofEnabled,
                            onCheckedChange = { enabled -> viewModel.update { it.copy(aofEnabled = enabled) } },
                            supportingText = "每秒刷盘，数据更安全但增加闪存写入",
                        )
                    }
                }

                item {
                    SectionCard("连接与日志") {
                        NumberField(
                            label = "客户端空闲超时（秒）",
                            value = value.timeoutSeconds,
                            onValueChange = { timeout -> viewModel.update { it.copy(timeoutSeconds = timeout) } },
                            supportingText = "0 表示不主动断开",
                        )
                        NumberField(
                            label = "TCP Keepalive（秒）",
                            value = value.tcpKeepAlive,
                            onValueChange = { keepAlive -> viewModel.update { it.copy(tcpKeepAlive = keepAlive) } },
                        )
                        ChoiceField(
                            label = "日志级别",
                            options = ServerConfig.LOG_LEVELS,
                            value = value.logLevel,
                            onSelect = { level -> viewModel.update { it.copy(logLevel = level) } },
                        )
                    }
                }

                item {
                    SectionCard("后台保活") {
                        SwitchRow(
                            title = "运行期间保持 CPU 唤醒",
                            checked = value.keepCpuAwake,
                            onCheckedChange = { enabled -> viewModel.update { it.copy(keepCpuAwake = enabled) } },
                            supportingText = "锁屏后服务更稳定，但会增加耗电",
                        )
                    }
                }

                item {
                    SectionCard("附加配置") {
                        OutlinedTextField(
                            value = value.extraConfig,
                            onValueChange = { extra -> viewModel.update { it.copy(extraConfig = extra) } },
                            label = { Text("高级参数（原样追加）") },
                            minLines = 4,
                            maxLines = 10,
                            supportingText = {
                                Text("每行一个指令；不允许 port/bind/dir/pidfile/daemonize/logfile/requirepass/protected-mode/dbfilename")
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                item {
                    Button(
                        onClick = {
                            if (serverState.phase == ServerPhase.RUNNING) {
                                showRestartDialog = true
                            } else {
                                viewModel.save(context, restart = false, onSaved = onBack)
                            }
                        },
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (saving) "保存中…" else "保存配置")
                    }
                }
            }
        }
    }

    if (showRestartDialog) {
        AlertDialog(
            onDismissRequest = { showRestartDialog = false },
            title = { Text("服务正在运行") },
            text = { Text("配置保存后需要重启 Valkey 才会生效。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestartDialog = false
                        viewModel.save(context, restart = true, onSaved = onBack)
                    },
                ) { Text("保存并重启") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showRestartDialog = false
                            viewModel.save(context, restart = false, onSaved = onBack)
                        },
                    ) { Text("仅保存") }
                    TextButton(onClick = { showRestartDialog = false }) { Text("取消") }
                }
            },
        )
    }
}

@Composable
private fun ValidationErrors(errors: List<String>) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "请修正以下问题",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            errors.forEach { error ->
                Text(
                    text = "• $error",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}
```

- [ ] **Step 6: 注册 ConfigViewModel 与替换路由**

`AppViewModelFactory.kt` 改为：

```kotlin
package com.bingbaihanji.valkey.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.ui.config.ConfigViewModel
import com.bingbaihanji.valkey.ui.server.ServerViewModel

class AppViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
        modelClass.isAssignableFrom(ServerViewModel::class.java) ->
            ServerViewModel(container) as T

        modelClass.isAssignableFrom(ConfigViewModel::class.java) ->
            ConfigViewModel(container) as T

        else -> error("未知的 ViewModel：${modelClass.name}")
    }
}
```

`AppNavHost.kt` 增加 import：

```kotlin
import com.bingbaihanji.valkey.ui.config.ConfigScreen
```

把 config 路由：

```kotlin
            composable(Routes.CONFIG) {
                PlaceholderScreen(title = "配置", onBack = { navController.popBackStack() })
            }
```

改为：

```kotlin
            composable(Routes.CONFIG) {
                ConfigScreen(
                    factory = factory,
                    onBack = { navController.popBackStack() },
                )
            }
```

- [ ] **Step 7: 服务页使用「已生效配置」并显示待重启提示**

在 `ServerScreen` 的 `ServerScreen(...)` 函数中，`val config by ...` 之后增加：

```kotlin
    val effectiveConfig = if (state.isRunning) state.appliedConfig ?: config else config
    val pendingChanges = state.isRunning && state.appliedConfig != null && state.appliedConfig != config
```

把 `LazyColumn` 中的：

```kotlin
            item { ConnectionCard(config, addresses, state) }
            if (config.allowLan && !config.hasPassword) {
                item { SecurityWarning() }
            }
```

改为：

```kotlin
            if (pendingChanges) {
                item { PendingChangesWarning() }
            }
            item { ConnectionCard(effectiveConfig, addresses, state) }
            if (effectiveConfig.allowLan && !effectiveConfig.hasPassword) {
                item { SecurityWarning() }
            }
```

在 `ServerScreen.kt` 末尾追加：

```kotlin
@Composable
private fun PendingChangesWarning() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Text(
            text = "配置已保存，重启服务后生效。当前页面展示的是正在运行的旧配置。",
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}
```

`ValkeyService.kt` 的 `buildNotification` 中，把：

```kotlin
        val address = NetworkUtils.primaryAddress()
        val title = when (state.phase) {
```

改为：

```kotlin
        val address = NetworkUtils.primaryAddress()
        val port = state.appliedConfig?.port ?: currentConfig.port
        val title = when (state.phase) {
```

并把 RUNNING 分支的 `"Valkey 运行中 · $address:${currentConfig.port}"` 改为 `"Valkey 运行中 · $address:$port"`。

- [ ] **Step 8: 编译自检**

```bash
cd E:/Programming/android/valkey
./gradlew :app:compileDebugKotlin --console=plain
```

Expected: `BUILD SUCCESSFUL`。若 `ExposedDropdownMenuBox` 的 `menuAnchor` API 不匹配，按 Step 3 末尾的说明修改。

- [ ] **Step 9: 提交**

```bash
cd E:/Programming/android/valkey
git add app/src/main/java/com/bingbaihanji/valkey/ui/config/ConfigViewModel.kt app/src/main/java/com/bingbaihanji/valkey/ui/config/ConfigScreen.kt app/src/main/java/com/bingbaihanji/valkey/ui/components/Common.kt app/src/main/java/com/bingbaihanji/valkey/ui/AppViewModelFactory.kt app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt app/src/main/java/com/bingbaihanji/valkey/server/ServerState.kt app/src/main/java/com/bingbaihanji/valkey/server/ValkeyServerManager.kt app/src/main/java/com/bingbaihanji/valkey/server/ValkeyService.kt app/src/main/java/com/bingbaihanji/valkey/ui/server/ServerScreen.kt
git commit -m "添加配置页与保存后生效状态提示"
```

---

## 任务 10：日志页、打包安装与真机验收

**Files:**
- Create: `app/src/main/java/com/bingbaihanji/valkey/ui/logs/LogScreen.kt`
- Modify: `app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt`（替换 logs 路由、删除占位组件）

- [ ] **Step 1: 编写 `LogScreen.kt`**

```kotlin
package com.bingbaihanji.valkey.ui.logs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bingbaihanji.valkey.container.AppContainer
import com.bingbaihanji.valkey.server.LogLine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(container: AppContainer) {
    val lines by container.serverManager.logs.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var autoScroll by rememberSaveable { mutableStateOf(true) }
    val context = LocalContext.current

    LaunchedEffect(lines.size, autoScroll) {
        if (autoScroll && lines.isNotEmpty()) {
            listState.animateScrollToItem(lines.lastIndex)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("实时日志") },
                actions = {
                    TextButton(onClick = { autoScroll = !autoScroll }) {
                        Text(if (autoScroll) "自动滚动：开" else "自动滚动：关")
                    }
                    TextButton(onClick = { container.logStore.clear() }) {
                        Text("清空")
                    }
                    TextButton(onClick = { copyLogs(context, lines) }) {
                        Text("复制")
                    }
                },
            )
        },
    ) { padding ->
        if (lines.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "暂无日志。启动服务后这里会显示 Valkey 输出。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(lines) { line -> LogRow(line) }
            }
        }
    }
}

@Composable
private fun LogRow(line: LogLine) {
    val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(line.timestamp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = time,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = line.text,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = if (line.isWarningOrError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

private fun copyLogs(context: Context, lines: List<LogLine>) {
    val content = lines.joinToString("\n") { it.text }
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText("Valkey 日志", content))
    Toast.makeText(context, "已复制 ${lines.size} 行日志", Toast.LENGTH_SHORT).show()
}
```

- [ ] **Step 2: 替换日志路由**

`AppNavHost.kt` 增加 import：

```kotlin
import com.bingbaihanji.valkey.ui.logs.LogScreen
```

把 logs 路由：

```kotlin
            composable(Routes.LOGS) {
                PlaceholderScreen(title = "日志", onBack = { navController.popBackStack() })
            }
```

改为：

```kotlin
            composable(Routes.LOGS) {
                LogScreen(container = container)
            }
```

删除不再使用的 `PlaceholderScreen` 私有函数（从 `@OptIn(ExperimentalMaterial3Api::class)` 前的那一行开始，到文件末尾的 `}` 结束；若 `@OptIn` 同时标注了 `ValkeyApp`，保留 `ValkeyApp` 上的注解）。同时删除不再使用的 import：`Button`、`Scaffold`、`TextButton`、`TopAppBar`、`MaterialTheme`、`Alignment`、`fillMaxWidth`。

- [ ] **Step 3: 完整构建**

```bash
cd E:/Programming/android/valkey
./gradlew :app:assembleDebug --console=plain
```

Expected: `BUILD SUCCESSFUL`。
校验 APK：

```bash
ls -lh app/build/outputs/apk/debug/app-debug.apk
unzip -l app/build/outputs/apk/debug/app-debug.apk | grep libvalkey-server
```

Expected: APK 存在；包含 `lib/arm64-v8a/libvalkey-server.so`。

- [ ] **Step 4: 安装并启动 App**

```bash
export MSYS_NO_PATHCONV=1
ADB="D:/Android-develop/Android-sdk/platform-tools/adb.exe"
$ADB -s b8c24e0c install -r app/build/outputs/apk/debug/app-debug.apk
$ADB -s b8c24e0c shell am start -n com.bingbaihanji.valkey/.MainActivity
$ADB -s b8c24e0c logcat -c
```

Expected: `Success`；App 启动，无闪退。

- [ ] **Step 5: 验证 App 内执行二进制（本计划最关键一步）**

在 App 内点击「启动服务」，等待状态变为「运行中」，然后：

```bash
export MSYS_NO_PATHCONV=1
ADB="D:/Android-develop/Android-sdk/platform-tools/adb.exe"
$ADB -s b8c24e0c shell "ps -A | grep -i valkey || echo 'NO VALKEY PROCESS'"
$ADB -s b8c24e0c shell "ls -l /data/app/*/com.bingbaihanji.valkey*/lib/arm64/ 2>/dev/null | head"
$ADB -s b8c24e0c shell "run-as com.bingbaihanji.valkey cat files/config/valkey.conf"
$ADB -s b8c24e0c shell "run-as com.bingbaihanji.valkey ls -l files files/valkey-data files/logs"
```

Expected:
- 出现 `valkey-server` 进程（进程名可能被截断为 `libvalkey-serve`）
- nativeLibraryDir 中存在 `libvalkey-server.so`
- conf 内容与配置页一致
- 数据目录与日志文件存在

若进程未启动，执行 `adb logcat -d | grep -i -E "valkey|AndroidRuntime"` 并把错误写入计划执行记录；若是 `Permission denied`/`ENOEXEC`，检查 `extractNativeLibs` 与 `useLegacyPackaging` 是否同时生效，或设备是否禁止从 lib 目录执行。

- [ ] **Step 6: 协议级验证**

```bash
export MSYS_NO_PATHCONV=1
ADB="D:/Android-develop/Android-sdk/platform-tools/adb.exe"
$ADB -s b8c24e0c forward tcp:16379 tcp:6379
python -I -c "
import socket
s = socket.create_connection(('127.0.0.1', 16379), 3)
def cmd(*parts):
    b = ('*%d\r\n' % len(parts)).encode() + b''.join(('$%d\r\n%s\r\n' % (len(p), p)).encode() for p in parts)
    s.sendall(b); print(parts[0], '->', s.recv(4096))
cmd('PING'); cmd('SET', 'planA:check', 'ok'); cmd('GET', 'planA:check'); cmd('DBSIZE')
s.close()
"
```

Expected: `+PONG`、`+OK`、`ok`、`:1`。

- [ ] **Step 7: 日志、后台保活与崩溃自愈验收**

1. App 日志页应实时出现 Valkey 启动日志。
2. 按 Home 键退到后台，锁屏 1 分钟后重复 Step 6，仍应 PING 成功。
3. 从最近任务划掉 App，1 分钟后重复 Step 6，仍应 PING 成功（前台服务保持）。
4. 模拟崩溃（`adb shell` 与 App 不同 UID，必须用 `run-as` 进入 App 用户执行 kill）：

```bash
export MSYS_NO_PATHCONV=1
ADB="D:/Android-develop/Android-sdk/platform-tools/adb.exe"
PID=$($ADB -s b8c24e0c shell run-as com.bingbaihanji.valkey cat files/valkey.pid | tr -d '\r')
echo "pid=$PID"
$ADB -s b8c24e0c shell run-as com.bingbaihanji.valkey kill -9 "$PID"
sleep 10
$ADB -s b8c24e0c shell "ps -A | grep -i valkey | grep -v grep || echo 'NO VALKEY PROCESS'"
$ADB -s b8c24e0c shell run-as com.bingbaihanji.valkey cat files/valkey.pid
```

Expected: 10 秒内 pidfile 变为新 pid；App 首页/日志显示自动重启记录；PING 仍成功。

- [ ] **Step 8: 配置生效与密码验收**

1. 在 App 配置页修改端口（如 6380），选择「仅保存」：首页出现“配置已保存，重启后生效”提示，连接信息仍显示旧端口。
2. 点击「重启服务」后：连接信息变为新端口；旧端口连接失败。
3. 设置密码 `test-pass`，保存并重启；无密码 PING 返回 `NOAUTH Authentication required`；带密码 PING 成功。
4. 恢复空密码后重启，局域网地址可正常连接。

- [ ] **Step 9: 清理 adb 转发并提交**

```bash
export MSYS_NO_PATHCONV=1
ADB="D:/Android-develop/Android-sdk/platform-tools/adb.exe"
$ADB -s b8c24e0c forward --remove tcp:16379

cd E:/Programming/android/valkey
git add app/src/main/java/com/bingbaihanji/valkey/ui/logs/LogScreen.kt app/src/main/java/com/bingbaihanji/valkey/ui/AppNavHost.kt
git commit -m "添加实时日志页并完成真机启动验收"
```

---

## 验收清单（计划 A 完成标准）

- [ ] `tools/build-valkey-android.sh` 可从干净源码重新产出 3.6MB 左右的 arm64 二进制
- [ ] `./gradlew assembleDebug` 成功，APK 包含 `libvalkey-server.so`
- [ ] App 内可启动/停止 Valkey；状态、PID、运行时长、指标实时更新
- [ ] 通知常驻，停止按钮可用；锁屏/后台/划掉任务后服务仍可连接
- [ ] kill 服务进程后 10 秒内自动恢复；连续 3 次失败进入错误状态
- [ ] 配置页生成 conf 正确；保存后可选立即重启；待生效提示准确
- [ ] 密码、端口、持久化、局域网开关按配置生效；RDB 重启后数据保留
- [ ] 日志实时显示、清空、复制、文件滚动正常
- [ ] 无自动化测试（按用户要求），以上均为真机手工验收

## 计划 B 交接

以下内容本计划未覆盖，由「计划 B（数据浏览与 CRUD）」实现：

- 扩展 `ValkeyClient`：SCAN/TYPE/TTL/GET/SET/DEL/EXPIRE/PERSIST/RENAME 与 Hash/List/Set/ZSet 命令
- 数据页：DB 选择、SCAN 搜索与分页、键列表、新建键
- 详情页：五种类型表单化增删改查、TTL 管理、删除、重命名、只读类型提示
- 关于页：Valkey 版本/commit 与 BSD 许可证
- 计划 B 需替换 `DataPlaceholderScreen`，并补充最终验收

---

## 风险与回退

| 风险 | 回退方案 |
|---|---|
| App 内 exec 失败（Permission denied / ENOEXEC） | 确认 `extractNativeLibs=true`、`useLegacyPackaging=true`；检查 APK 是否解压到 nativeLibraryDir；若仍失败，保留 logcat 与 `ls -lZ` 输出并暂停后续任务，重新评估执行方案（不要跳过该验证继续开发） |
| API 31 不识别 `specialUse` 类型 | 改用 `dataSync` 并测试；或在 manifest 中使用无类型声明（仅 targetSdk 34+ 需要类型） |
| MIUI 杀掉进程 | 引导电池白名单、自启动、锁定任务；必要时增加前台服务心跳/重启 |
| 进程启动超时 | 查看日志页与 `files/logs/valkey.log`；确认端口未被占用、密码无非法字符 |
| Jedis 依赖/API 不兼容 | `javap` 检查构造器；或降级到 5.1.x；必要时改为最小 RESP 客户端（计划 B 前再评估） |

## 实现偏差记录（执行期间已修正）

1. **NDK 自动发现**：`$SDK_DIR/ndk` 下存在 `android-ndk-r29-windows.zip`，旧 `ls -d` 会误选；已改为 `find ... -type d`，无需手动设置 `ANDROID_NDK_HOME`。
2. **前台服务线程**：`onStartCommand` 的 START/STOP/RESTART/恢复分支改为 `scope.launch(Dispatchers.IO)`；`ServerViewModel` 冷启动接管探测也切到 IO，避免 `Socket.connect`/`ProcessBuilder` 在主线程执行。
3. **Jedis PING 类型**：`ping()` 返回 `String`，已改为 `execute { it.ping() == "PONG" }` 再 `getOrDefault(false)`。
4. **PID 获取**：Kotlin 编译期无法解析 Android stub 的 `Process.pid()`，改为 waitReady 后读取 Valkey 写出的 pidfile（新增 `readPidFile()`）；接管路径同样使用 pidfile。
5. **历史日志**：`LogStore.loadTail()` 解析文件行前缀 `[yyyy-MM-dd HH:mm:ss]` 并剥离，避免重启后时间戳错误与重复显示。
6. **DataStore 容错**：`SettingsRepository.isWantRunning()` 使用 `runCatching`，读取异常时返回 false，不崩溃前台服务。
7. **构建脚本可重现**：每次构建前 `rm -rf` CMake 目录；`valkey-build-info.txt` 的 commit/describe 取自构建 worktree `$SRC_DIR` 而非源仓库 HEAD。
8. **Kotlin 插件**：根 `build.gradle.kts` 增加 `alias(libs.plugins.kotlin.android) apply false`，解决插件已在 classpath 但版本未知的解析错误。

## 审查后硬化（2026-11-27）

9. **生效配置持久化**：新增 `ActiveConfigStore`（`filesDir/active-config.json`）。启动/接管成功时写入，停止或接管时优先使用，解决「保存配置但未重启」时 SHUTDOWN 用错端口/密码、以及 App 进程重启后接管误判的问题。停止等待延长到 10 秒，尽量让 RDB 保存完成。
10. **接管失败不杀进程**：pidfile 指向存活 Valkey 但所有候选配置都 PING 失败时，保留进程与 pidfile，状态转 ERROR 并提示核对配置；同时 `startLocked` 检测到该孤儿进程会拒绝启动第二个实例。
11. **连接池健康检查**：`testOnBorrow=true`、`testWhileIdle=true`、30 秒驱逐周期，减少服务端空闲超时导致 watchdog 误判。
12. **通知仅本机文案**：`allowLan=false` 时通知显示 `127.0.0.1` 与「仅本机可连接」。
13. **主线程 IO**：`LogStore.loadTail()` 改为由 ServerManager 的 IO 协程懒加载；ServerViewModel 网卡枚举改为 IO 协程初始化。
14. **并发与异常**：`restart()` 在同一 Mutex 内完成 stop+start；启动等待期间响应 `stopRequested`；`_state` 的指标/重启计数改为 `update` 原子写；ConfigViewModel 的 `startService` 异常会显示错误而不是崩溃。

## 真机验收记录（2026-11-27，小米 10 / Android 12 / API 31）

- `:app:assembleDebug` 成功，APK 35MB，内含 `lib/arm64-v8a/libvalkey-server.so`（3,681,592 字节）。
- App 内启动成功：进程 `libvalkey-server.so` 以 App UID 运行，监听 `0.0.0.0:6379`，pidfile 写入正确；`INFO` 的 `executable` 指向 `/data/app/.../lib/arm64/libvalkey-server.so`，确认 nativeLibraryDir 执行路径可行。
- 通过 adb forward 验证 `PING/SET/GET/DBSIZE/INFO` 正常；RDB 重启后 `GET android:check` 仍为 `ok`。
- Home 后台 15 秒后仍可 PING；外部 `SHUTDOWN` 后 watchdog 在 12 秒内自动重启并加载 RDB。
- 配置页把端口改为 6380 并「保存并重启」后生效；密码 `test123` 生效（无密码返回 `NOAUTH`，AUTH 后 PONG）；随后恢复 6379 与空密码。
- 日志页实时显示 Valkey 输出；配置页完整渲染；停止按钮清理进程与 pidfile。
- Android 兼容修复：commons-pool2 必须 `jmxEnabled=false`（Android 无 `java.lang.management`）；生成配置必须包含 `ignore-warnings ARM64-COW-BUG`（否则 ARM64 内核告警导致服务主动退出）。
- 硬化验证：服务运行在 6379 时把配置改为 6380 并选「仅保存」，首页出现待生效提示且连接信息仍显示 6379；随后停止服务：日志显示用旧配置成功 SHUTDOWN、`Saving the final RDB snapshot`、pidfile 与 active-config.json 均清理。再次启动按新配置监听 6380；恢复 6379 后 PING 正常。

