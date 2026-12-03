#!/bin/bash
set -euo pipefail

base=$(cd "$(dirname "$0")" && pwd -P)
root=$(dirname "$base")
output="$base/.build"
if [[ -z "${DEVELOPER_DIR:-}" ]] && ! xcodebuild -version >/dev/null 2>&1; then
    for candidate in /Applications/Xcode.app /Applications/Xcode-*.app; do
        if [[ -x "$candidate/Contents/Developer/usr/bin/xcodebuild" ]]; then
            export DEVELOPER_DIR="$candidate/Contents/Developer"
            break
        fi
    done
fi
if ! xcodebuild -version >/dev/null 2>&1; then
    echo '请安装并初始化完整的 Xcode，或用 DEVELOPER_DIR 指定它。' >&2
    exit 1
fi

configuration="${KAREOKE_CONFIGURATION:-Debug}"
app="$output/Build/Products/$configuration/K歌之王.app"
# Re-signing an app at its running executable's path breaks sandbox bookmark creation.
if /bin/ps -axww -o comm= | /usr/bin/grep -Fx -- "$app/Contents/MacOS/Kareoke" >/dev/null; then
    echo 'K歌之王预览版正在运行。请先按 Command-Q 退出，再重新构建。' >&2
    exit 1
fi
/bin/bash "$root/deploy.sh" prepare
/bin/bash "$base/prepare-onnxruntime.sh"
xcodebuild -project "$base/Kareoke.xcodeproj" -scheme Kareoke \
    -configuration "$configuration" -destination 'platform=macOS,arch=arm64' \
    -derivedDataPath "$output" CODE_SIGN_IDENTITY="${KAREOKE_SIGN_IDENTITY:--}" \
    -quiet build
codesign --verify --strict "$app"
printf '%s\n' "$app"
