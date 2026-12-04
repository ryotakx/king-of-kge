#!/bin/bash
set -euo pipefail

base=$(cd "$(dirname "$0")/.." && pwd -P)
version=1.23.2
destination="$base/.tools/onnxruntime-ios-$version"
xcframework="$destination/onnxruntime.xcframework"
if [[ -d "$xcframework" && -s "$destination/include/onnxruntime_c_api.h" ]]; then
    exit 0
fi
if [[ -e "$destination" ]]; then
    echo "Incomplete iOS ONNX Runtime cache. Move $destination aside and rebuild." >&2
    exit 1
fi

mkdir -p "$base/.tools"
stage=$(mktemp -d "$base/.tools/onnxruntime-ios.XXXXXXXX")
trap 'find "$stage" -type f -delete; find "$stage" -depth -type d -empty -delete' EXIT
package="$stage/runtime.nupkg"
if [[ -n "${KAREOKE_ONNXRUNTIME_PACKAGE:-}" ]]; then
    cp "$KAREOKE_ONNXRUNTIME_PACKAGE" "$package"
else
    /usr/bin/curl --fail --location --silent --show-error --retry 2 --max-time 240 \
        "https://api.nuget.org/v3-flatcontainer/microsoft.ml.onnxruntime/$version/microsoft.ml.onnxruntime.$version.nupkg" \
        -o "$package"
fi
printf '%s  %s\n' '25fe172f7fcdf34f2b5b02c8b997f6b88abc282956849d4af4335af23d0c4e4a' "$package" | shasum -a 256 -c

runtime="$stage/onnxruntime-ios-$version"
mkdir -p "$runtime/include"
/usr/bin/unzip -j -q "$package" 'build/native/include/*.h' -d "$runtime/include"
/usr/bin/unzip -p "$package" 'runtimes/ios/native/onnxruntime.xcframework.zip' > "$stage/onnxruntime.xcframework.zip"
/usr/bin/unzip -q "$stage/onnxruntime.xcframework.zip" -d "$runtime"
/usr/bin/unzip -p "$package" 'LICENSE' > "$runtime/ONNXRuntime-LICENSE.txt"
/usr/bin/unzip -p "$package" 'ThirdPartyNotices.txt' > "$runtime/ONNXRuntime-ThirdPartyNotices.txt"
mv -n "$runtime" "$base/.tools/"
if [[ ! -d "$xcframework" || ! -s "$destination/include/onnxruntime_c_api.h" ]]; then
    echo "Incomplete iOS ONNX Runtime cache. Move $destination aside and rebuild." >&2
    exit 1
fi
