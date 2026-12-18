#!/bin/sh
set -eu

apk=${1:?Pass the APK to check}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME to the Android SDK}}
tools="$sdk/build-tools/35.0.0"
case "$(uname -s)" in
    Darwin) host=darwin-x86_64 ;;
    Linux) host=linux-x86_64 ;;
    *) echo "Use macOS or x86-64 Linux to check the APK." >&2; exit 1 ;;
esac
objdump="$sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/$host/bin/llvm-objdump"

"$tools/zipalign" -c -P 16 4 "$apk"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
unzip -q "$apk" 'lib/*/*.so' -d "$work"
for required in liborganizer.so libjnidispatch.so; do
    test -f "$work/lib/arm64-v8a/$required" || {
        echo "Missing ARM64 library $required." >&2
        exit 1
    }
done
for abi in "$work"/lib/*; do
    test "${abi##*/}" = arm64-v8a || {
        echo "Unexpected native ABI ${abi##*/}." >&2
        exit 1
    }
done
for library in "$work"/lib/arm64-v8a/*.so; do
    "$objdump" -p "$library" > "$work/segments"
    awk '$1 == "LOAD" {
        seen = 1
        if (split($NF, alignment, /\*\*/) != 2 || alignment[2] + 0 < 14) bad = 1
    }
    END { exit (!seen || bad) }' "$work/segments" || {
        echo "Invalid 16 KB alignment in ${library##*/}." >&2
        exit 1
    }
done
echo "ARM64 libraries and 16 KB alignment verified for $apk."
