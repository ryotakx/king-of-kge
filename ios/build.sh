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

mode="ipa"
open_sim=0
for arg in "$@"; do
    case "$arg" in
        --ipa) mode="ipa" ;;
        --simulator) mode="simulator" ;;
        --open) open_sim=1 ;;
        *) echo "Usage: $0 [--ipa | --simulator [--open]]" >&2; exit 2 ;;
    esac
done

/bin/bash "$root/deploy.sh" prepare
/bin/bash "$base/prepare-onnxruntime.sh"

if [[ "$mode" == "simulator" ]]; then
    configuration="${KAREOKE_CONFIGURATION:-Debug}"
    xcodebuild -project "$base/Kareoke.xcodeproj" -scheme Kareoke \
        -configuration "$configuration" \
        -destination 'generic/platform=iOS Simulator' \
        -derivedDataPath "$output" \
        -quiet build
    app="$output/Build/Products/$configuration-iphonesimulator/Kareoke.app"
    if [[ $open_sim == 1 ]]; then
        udid=$(xcrun simctl list devices available | awk -F '[()]' '/iPhone 16 Pro \(/ {print $2; exit}')
        if [[ -z "$udid" ]]; then
            udid=$(xcrun simctl list devices available | awk -F '[()]' '/iPhone / {print $2; exit}')
        fi
        if [[ -n "$udid" ]]; then
            resolved_dev_dir="${DEVELOPER_DIR:-$(xcode-select -p 2>/dev/null || true)}"
            xcode_contents="${resolved_dev_dir:+$(dirname "$resolved_dev_dir")}"
            if [[ -n "$resolved_dev_dir" && -d "$resolved_dev_dir/Applications/Simulator.app" ]]; then
                open -a "$resolved_dev_dir/Applications/Simulator.app" || true
            elif [[ -n "$xcode_contents" && -d "$xcode_contents/Applications/DeviceHub.app" ]]; then
                open -a "$xcode_contents/Applications/DeviceHub.app" || true
            else
                open -a Simulator || true
            fi
            xcrun simctl boot "$udid" >/dev/null 2>&1 || true
            xcrun simctl bootstatus "$udid" -b
            xcrun simctl install "$udid" "$app"
            xcrun simctl launch "$udid" io.github.ryotakx.kingofkge.ios >/dev/null 2>&1 || true
        fi
    fi
    printf '%s\n' "$app"
else
    configuration="${KAREOKE_CONFIGURATION:-Release}"
    xcodebuild -project "$base/Kareoke.xcodeproj" -scheme Kareoke \
        -configuration "$configuration" \
        -sdk iphoneos \
        -arch arm64 \
        -derivedDataPath "$output" \
        CODE_SIGNING_ALLOWED=NO \
        CODE_SIGNING_REQUIRED=NO \
        CODE_SIGN_IDENTITY="" \
        -quiet build
    app="$output/Build/Products/$configuration-iphoneos/Kareoke.app"
    stage=$(mktemp -d "$output/ipa-stage.XXXXXXXX")
    trap 'rm -rf -- "$stage"' EXIT
    mkdir -p "$stage/Payload"
    cp -R "$app" "$stage/Payload/"
    rm -rf "$stage/Payload/Kareoke.app/_CodeSignature"
    version=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$base/Info.plist")
    ipa="$output/KingOfKge-${version}-ios-unsigned.ipa"
    rm -f "$ipa"
    (cd "$stage" && /usr/bin/zip -qry "$ipa" Payload)
    printf '%s\n' "$ipa"
fi
