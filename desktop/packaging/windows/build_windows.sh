#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
WIN_PKG_DIR="$ROOT_DIR/desktop/packaging/windows"
TOOLCHAIN_DIR="$ROOT_DIR/desktop/build/windows-toolchain"
STAGE_APP_DIR="$ROOT_DIR/desktop/build/windows-staging/app"
DIST_DIR="$ROOT_DIR/desktop/build/windows-dist"
APP_IMAGE_DIR="$DIST_DIR/Spoopify"
RELEASE_DIR="$ROOT_DIR/release"
LINUX_BUILD_SRC="$ROOT_DIR/desktop/build/compose/binaries/main/app/Spoopify"

JRE_URL="https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jre_x64_windows_hotspot_17.0.21.1_2.zip"
JRE_SHA256="739d8f2fd286dc2736d55cc8c9260980baefd275ad48cda242335bb0f08e0795"
YTDLP_URL="https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe"

export JAVA_HOME="${JAVA_HOME:-/home/platinum/Android/jdk-17}"

for tool in x86_64-w64-mingw32-gcc x86_64-w64-mingw32-windres makensis unzip python3; do
  command -v "$tool" >/dev/null 2>&1 || { echo "Missing required build tool: $tool" >&2; exit 1; }
done

mkdir -p "$TOOLCHAIN_DIR" "$DIST_DIR" "$RELEASE_DIR"

if [[ ! -f "$ROOT_DIR/desktop/src/main/resources/icon.ico" ]]; then
  magick "$ROOT_DIR/desktop/src/main/resources/icon.png" \
    -define icon:auto-resize=256,128,64,48,32,24,16 \
    "$ROOT_DIR/desktop/src/main/resources/icon.ico"
fi

echo "[1/6] Compiling native Win64 Spoopify launcher..."
x86_64-w64-mingw32-windres "$WIN_PKG_DIR/spoopify.rc" -O coff -o "$TOOLCHAIN_DIR/spoopify_res.o"
x86_64-w64-mingw32-gcc -O2 -Wall -Wextra -mwindows \
  "-I$WIN_PKG_DIR" "-I$JAVA_HOME/include" \
  "$WIN_PKG_DIR/spoopify_launcher.c" "$TOOLCHAIN_DIR/spoopify_res.o" \
  -lshell32 -o "$TOOLCHAIN_DIR/SpoopifyLauncher.exe"

echo "[2/6] Verifying Windows x64 OpenJDK 17 JRE and yt-dlp.exe..."
if [[ ! -f "$TOOLCHAIN_DIR/win-jre17.zip" ]]; then
  curl -fSL "$JRE_URL" -o "$TOOLCHAIN_DIR/win-jre17.zip"
fi
echo "$JRE_SHA256  $TOOLCHAIN_DIR/win-jre17.zip" | sha256sum -c -
if [[ ! -f "$TOOLCHAIN_DIR/yt-dlp.exe" ]]; then
  curl -fSL "$YTDLP_URL" -o "$TOOLCHAIN_DIR/yt-dlp.exe"
fi

echo "[3/6] Staging Spoopify Desktop Windows classpath JARs..."
(cd "$ROOT_DIR" && ./gradlew :desktop:stageWindowsClasspath --console=plain)

echo "[4/6] Assembling self-contained Windows application image..."
rm -rf "$APP_IMAGE_DIR"
mkdir -p "$APP_IMAGE_DIR/app/resources" "$APP_IMAGE_DIR/bin" "$APP_IMAGE_DIR/runtime"

cp "$TOOLCHAIN_DIR/SpoopifyLauncher.exe" "$APP_IMAGE_DIR/Spoopify.exe"
cp "$STAGE_APP_DIR"/*.jar "$APP_IMAGE_DIR/app/"
cp "$ROOT_DIR/desktop/src/main/resources/icon.png" "$APP_IMAGE_DIR/app/resources/"
cp "$ROOT_DIR/desktop/src/main/resources/icon.ico" "$APP_IMAGE_DIR/app/resources/"

# Unpack Skiko Windows x64 DLL right next to skiko.library.path
SKIKO_WIN_JAR="$(ls "$APP_IMAGE_DIR"/app/skiko-awt-runtime-windows-x64-*.jar | head -n 1)"
unzip -o -j "$SKIKO_WIN_JAR" "skiko-windows-x64.dll" "skiko-windows-x64.dll.sha256" -d "$APP_IMAGE_DIR/app/" >/dev/null

# Pre-extract Windows ffmpeg.exe from jave-nativebin-win64 and bundle yt-dlp.exe
JAVE_WIN_JAR="$(ls "$APP_IMAGE_DIR"/app/jave-nativebin-win64-*.jar | head -n 1)"
unzip -o -p "$JAVE_WIN_JAR" "ws/schild/jave/nativebin/ffmpeg-amd64.exe" > "$APP_IMAGE_DIR/bin/ffmpeg.exe"
cp "$TOOLCHAIN_DIR/yt-dlp.exe" "$APP_IMAGE_DIR/bin/yt-dlp.exe"

# Unpack Windows JRE 17 into $APP_IMAGE_DIR/runtime
JRE_TMP="$(mktemp -d)"
unzip -q "$TOOLCHAIN_DIR/win-jre17.zip" -d "$JRE_TMP"
JRE_TOP="$(find "$JRE_TMP" -mindepth 1 -maxdepth 1 -type d | head -n 1)"
cp -a "$JRE_TOP"/. "$APP_IMAGE_DIR/runtime/"
rm -rf "$JRE_TMP"

echo "[5/6] Building NSIS installer (Spoopify-Setup.exe) and portable Spoopify.exe..."
BUILD_STAMP="$(date +%Y%m%d%H%M%S)"
makensis \
  "-DSTAGE_DIR=$APP_IMAGE_DIR" \
  "-DICON_FILE=$ROOT_DIR/desktop/src/main/resources/icon.ico" \
  "-DOUT_FILE=$DIST_DIR/Spoopify-Setup.exe" \
  "$WIN_PKG_DIR/spoopify-installer.nsi"

makensis \
  "-DBUILD_STAMP=$BUILD_STAMP" \
  "-DSTAGE_DIR=$APP_IMAGE_DIR" \
  "-DICON_FILE=$ROOT_DIR/desktop/src/main/resources/icon.ico" \
  "-DOUT_FILE=$DIST_DIR/Spoopify.exe" \
  "$WIN_PKG_DIR/spoopify-portable.nsi"

echo "[6/6] Organizing release outputs (preserving existing Linux build)..."
if [[ -d "$LINUX_BUILD_SRC" ]]; then
  rm -rf "$RELEASE_DIR/Spoopify-Linux"
  cp -a "$LINUX_BUILD_SRC" "$RELEASE_DIR/Spoopify-Linux"
fi
rm -rf "$RELEASE_DIR/Spoopify-Windows-Portable"
cp -a "$APP_IMAGE_DIR" "$RELEASE_DIR/Spoopify-Windows-Portable"
cp "$DIST_DIR/Spoopify-Setup.exe" "$RELEASE_DIR/Spoopify-Setup.exe"
cp "$DIST_DIR/Spoopify.exe" "$RELEASE_DIR/Spoopify.exe"

echo "Done:"
ls -lh "$RELEASE_DIR"
