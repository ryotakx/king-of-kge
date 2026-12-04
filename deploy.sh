#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")" && pwd -P)
tools_dir="$root/.tools"
model_dir="$root/android/app/src/main/assets/models"
model_sha=d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a
model_url=https://huggingface.co/StemSplitio/htdemucs-onnx/resolve/d54ed9eb60e258ea82131c6ee14578628816456a/htdemucs_fp16weights.onnx

usage() {
    cat <<'EOF'
Usage: ./deploy.sh prepare | macos [--open] | ios [--simulator] [--open] | android [--install]
  prepare   Fetch pinned native dependencies and the verified HT Demucs model.
  macos     Build the Apple silicon macOS app. --open also launches it.
  ios       Build an unsigned arm64 .ipa for Sideloadly. --simulator builds for iOS Simulator; --open launches it.
  android   Build the Android debug APK. --install also installs it with adb.
EOF
}

fail() {
    printf '%s\n' "$*" >&2
    exit 1
}

prepare_native() (
    local name=$1 url=$2 revision=$3 destination="$tools_dir/$1" stage
    if [[ ! -e "$destination" ]]; then
        printf 'Fetching %s (%s)\n' "$name" "$revision" >&2
        stage=$(mktemp -d "$tools_dir/$name.XXXXXXXX")
        trap 'rm -rf -- "$stage"' EXIT
        git init --quiet "$stage/$name"
        git -C "$stage/$name" remote add origin "$url"
        git -C "$stage/$name" fetch --quiet --depth=1 origin "$revision"
        git -C "$stage/$name" checkout --quiet --detach FETCH_HEAD
        mv -n "$stage/$name" "$tools_dir/"
    fi
    [[ $(git -C "$destination" rev-parse --show-toplevel 2>/dev/null) == "$destination" &&
       $(git -C "$destination" rev-parse HEAD) == "$revision" &&
       -z $(git -C "$destination" status --porcelain --untracked-files=no) ]] ||
        fail "Expected a clean $name checkout at $revision in $destination. Move the existing copy aside and retry."
)

has_model_checksum() {
    [[ -f "$1" ]] || return 1
    if command -v shasum >/dev/null 2>&1; then
        printf '%s  %s\n' "$model_sha" "$1" | shasum -a 256 -c - >/dev/null 2>&1
    else
        printf '%s  %s\n' "$model_sha" "$1" | sha256sum -c - >/dev/null 2>&1
    fi
}

prepare_model() (
    local destination="$model_dir/htdemucs.onnx" stage
    if has_model_checksum "$destination"; then
        return 0
    fi
    [[ ! -e "$destination" ]] || fail "SHA-256 mismatch: $destination. Move the existing file aside and retry."
    mkdir -p "$model_dir"
    stage=$(mktemp "$tools_dir/htdemucs.XXXXXXXX")
    trap 'rm -f -- "$stage"' EXIT
    if [[ -n ${KAREOKE_HTDEMUCS_FILE:-} ]]; then
        cp -- "$KAREOKE_HTDEMUCS_FILE" "$stage"
    else
        command -v curl >/dev/null 2>&1 || fail 'Install curl to download the HT Demucs model.'
        printf 'Downloading HT Demucs (~158 MiB)\n' >&2
        curl --fail --location --silent --show-error --retry 2 --connect-timeout 20 --max-time 600 \
            --proto '=https' --proto-redir '=https' "$model_url" -o "$stage"
    fi
    has_model_checksum "$stage" || fail 'HT Demucs download failed SHA-256 verification.'
    mv -f "$stage" "$destination"
)

prepare() {
    command -v git >/dev/null 2>&1 || fail 'Install Git before running this script.'
    command -v shasum >/dev/null 2>&1 || command -v sha256sum >/dev/null 2>&1 ||
        fail 'Install shasum or sha256sum before running this script.'
    mkdir -p "$tools_dir"
    prepare_native rubberband https://github.com/breakfastquay/rubberband.git e4296ac80b1170018a110bc326fd0d45a0eb27d6
    prepare_native dr_libs https://github.com/mackron/dr_libs.git a466dbe88fe2576d46c43877d602f3d66b8561a7
    prepare_model
}

configure_android() {
    local sdk_manager candidate java_version
    local missing=()
    ANDROID_HOME=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
    if [[ -z "$ANDROID_HOME" ]]; then
        if [[ $(uname -s) == Darwin ]]; then
            ANDROID_HOME="$HOME/Library/Android/sdk"
        else
            ANDROID_HOME="$HOME/Android/Sdk"
        fi
    fi
    [[ -d "$ANDROID_HOME" ]] || fail 'Install the Android SDK and set ANDROID_HOME to its directory.'
    ANDROID_HOME=$(cd "$ANDROID_HOME" && pwd -P)
    export ANDROID_HOME ANDROID_SDK_ROOT="$ANDROID_HOME"

    if [[ -z ${JAVA_HOME:-} && $(uname -s) == Darwin ]]; then
        for candidate in "$(/usr/libexec/java_home -F -v 21 2>/dev/null || true)" \
            "$(/usr/libexec/java_home -F -v 17 2>/dev/null || true)" \
            '/Applications/Android Studio.app/Contents/jbr/Contents/Home'; do
            if [[ -n "$candidate" && -x "$candidate/bin/java" ]]; then
                export JAVA_HOME="$candidate"
                break
            fi
        done
    fi
    java_version=$("${JAVA_HOME:+$JAVA_HOME/bin/}java" -version 2>&1) ||
        fail 'Install JDK 17 or 21 and set JAVA_HOME.'
    [[ "$java_version" =~ version\ \"(17|21)(\.|\+|\") ]] ||
        fail 'Point JAVA_HOME to JDK 17 or 21.'

    [[ -f "$ANDROID_HOME/platforms/android-35/android.jar" ]] || missing+=('platforms;android-35')
    [[ -x "$ANDROID_HOME/build-tools/34.0.0/aapt2" ]] || missing+=('build-tools;34.0.0')
    [[ -x "$ANDROID_HOME/platform-tools/adb" ]] || missing+=('platform-tools')
    [[ -f "$ANDROID_HOME/ndk/29.0.14206865/source.properties" ]] || missing+=('ndk;29.0.14206865')
    [[ -x "$ANDROID_HOME/cmake/3.22.1/bin/cmake" ]] || missing+=('cmake;3.22.1')
    if (( ${#missing[@]} > 0 )); then
        sdk_manager="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
        if [[ ! -x "$sdk_manager" ]]; then
            sdk_manager=$(command -v sdkmanager || true)
        fi
        [[ -n "$sdk_manager" ]] || fail 'Install Android SDK Command-line Tools (latest) in Android Studio.'
        "$sdk_manager" --sdk_root="$ANDROID_HOME" --install "${missing[@]}" ||
            fail 'Android SDK installation failed. Check the error above and review sdkmanager --licenses if prompted.'
    fi
}

case ${1:---help} in
    --help|-h)
        usage
        ;;
    prepare)
        [[ $# == 1 ]] || fail 'Usage: ./deploy.sh prepare'
        prepare
        ;;
    macos)
        [[ $# == 1 || ( $# == 2 && $2 == --open ) ]] || fail 'Usage: ./deploy.sh macos [--open]'
        [[ $(uname -s) == Darwin && $(uname -m) == arm64 ]] || fail 'The macOS build requires Apple silicon.'
        "$root/macos/build.sh"
        if [[ ${2:-} == --open ]]; then
            open "$root/macos/.build/Build/Products/${KAREOKE_CONFIGURATION:-Debug}/K歌之王.app"
        fi
        ;;
    ios)
        [[ $(uname -s) == Darwin ]] || fail 'The iOS build requires macOS and Xcode.'
        shift
        "$root/ios/build.sh" "$@"
        ;;
    android)
        [[ $# == 1 || ( $# == 2 && $2 == --install ) ]] || fail 'Usage: ./deploy.sh android [--install]'
        configure_android
        prepare
        (cd "$root/android" && ./gradlew :app:assembleDebug)
        apk="$root/android/app/build/outputs/apk/debug/app-debug.apk"
        if [[ ${2:-} == --install ]]; then
            "$ANDROID_HOME/platform-tools/adb" install -r "$apk"
        fi
        printf '%s\n' "$apk"
        ;;
    *)
        usage >&2
        exit 2
        ;;
esac
