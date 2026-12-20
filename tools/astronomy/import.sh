#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
lib="${1:?Pass the absolute path to the EtcLib directory from google/etc2comp}"
runtime="$(xcrun simctl runtime list -v | sed -n 's/^    Bundle Path: \(.*\/iOS .*\.simruntime\)$/\1/p' | head -1)"
source_dir="${2:-$runtime/Contents/Resources/RuntimeRoot/System/Library/PrivateFrameworks/NanoUniverse.framework}"
test -f "$source_dir/p03-i00-a-calliope~iphone.art" || { echo "Missing NanoUniverse tiles in $source_dir" >&2; exit 1; }
work="$(mktemp -d)"
trap 'rm -r "$work"' EXIT
swiftc -O tools/astronomy/decode.swift -o "$work/decode"
clang++ -std=c++17 -O3 -I"$lib/Etc" -I"$lib/EtcCodec" tools/astronomy/pack.cpp \
    "$lib"/Etc/*.cpp "$lib"/EtcCodec/*.cpp -o "$work/pack"
"$work/decode" "$source_dir" "$work"
"$work/pack" "$work" "$work/astronomy"
mkdir -p assets/astronomy
cp "$work"/astronomy/*.ktx assets/astronomy/
