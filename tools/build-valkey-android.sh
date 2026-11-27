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

# 清理旧 CMake 缓存，保证切换 ABI/commit/工具链后不会复用过期配置
rm -rf "$CMAKE_BUILD_DIR"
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
VALKEY_COMMIT_ID="$(git -C "$SRC_DIR" rev-parse --short HEAD)"
VALKEY_DESCRIBE="$(git -C "$SRC_DIR" describe --tags --always 2>/dev/null || echo unknown)"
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
