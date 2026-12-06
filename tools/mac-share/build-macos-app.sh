#!/bin/sh
set -eu

here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
output="$here/build"
cache="${AURA_SHARE_RUNTIME_CACHE:-$output/runtime}"
architecture="${AURA_SHARE_ARCH:-$(uname -m)}"
release=20261124
case "$architecture" in
    arm64)
        platform=aarch64
        checksum=e9840948169972436f80241773458cdb95923a639f652c01bdc3f1066e45f113
        ;;
    x86_64)
        platform=x86_64
        checksum=3dd4e8c5fb66e8fa9bfcf5cb79d1c199d95aa04e93f9eedcc341e9622812165f
        ;;
    *) echo "Unsupported Mac architecture: $architecture" >&2; exit 1 ;;
esac

archive="cpython-3.11.18+$release-$platform-apple-darwin-install_only_stripped.tar.gz"
mkdir -p "$cache" "$output"
staging=$(mktemp -d "$output/.aura-share.XXXXXX")
trap 'rm -rf "$staging"' EXIT
if [ ! -f "$cache/$archive" ]; then
    curl --fail --location --silent --show-error --retry 2 \
        --output "$staging/$archive" \
        "https://github.com/astral-sh/python-build-standalone/releases/download/$release/$archive"
    printf '%s  %s\n' "$checksum" "$staging/$archive" | shasum -a 256 -c -
    mv "$staging/$archive" "$cache/$archive"
else
    printf '%s  %s\n' "$checksum" "$cache/$archive" | shasum -a 256 -c -
fi

app="$staging/Aura Share.app"
resources="$app/Contents/Resources"
mkdir -p "$app/Contents/MacOS" "$resources/Share" "$resources/Python"
tar -xzf "$cache/$archive" --strip-components 1 -C "$resources/Python"
cp "$here/macos/Info.plist" "$app/Contents/Info.plist"
cp "$here/share.py" "$here/share_state.py" "$here/share_control.py" "$here/code_pairing.py" "$resources/Share/"

xcrun --sdk macosx swiftc -O -target "$architecture-apple-macos13.0" \
    "$here"/macos/*.swift -o "$app/Contents/MacOS/AuraShare"
xcrun --sdk macosx swiftc -O -target "$architecture-apple-macos13.0" \
    "$here/qr.swift" -o "$resources/Share/qr-renderer"
codesign --force --deep --sign - "$app"
codesign --verify --deep --strict "$app"
product="$output/Aura Share.app"
if [ -d "$product" ]; then mv "$product" "$staging/Previous.app"; fi
mv "$app" "$product"
printf '%s\n' "$product"
