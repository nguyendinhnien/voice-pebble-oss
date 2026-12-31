#!/usr/bin/env bash
# Hosted runner only, after tinyasr/prepare.sh, which leaves the engine, the sysroot and the linker in tinyasr/.work.
# Links the same engine as v0.1 with the bridge of the bench and fetches the English model.
set -euo pipefail
cd "$(dirname "$0")/.."
export LC_ALL=C
work=bench/.work out=bench/.work/arm64-v8a sys=tinyasr/.work/sysroot
lib="$sys/usr/lib/aarch64-linux-android/26"
mkdir -p "$out"
while IFS=$'\t' read -r name url sha _; do
    [ -f "$work/$name" ] || curl -qfsSL --proto '=https' --proto-redir '=https' --retry 5 --retry-all-errors "$url" -o "$work/$name"
    echo "$sha  $work/$name" | sha256sum -c -
done < <(grep -v '^#' bench/inputs.tsv)
clang --target=aarch64-linux-android26 --sysroot="$sys" -fPIC -fstack-protector-strong -Wall -Werror -O2 \
    -Itinyasr/.work/download/engine/include -c bench/native/asr.c -o "$work/asr.o"
tinyasr/.work/rust/lib/rustlib/x86_64-unknown-linux-gnu/bin/rust-lld -flavor gnu -shared --gc-sections --exclude-libs=ALL \
    -z defs -z now -z relro -z noexecstack -z max-page-size=16384 --build-id=sha1 --strip-all -soname libvpbench.so \
    "$lib/crtbegin_so.o" "$work/asr.o" tinyasr/.work/aarch64/libtinyasr.a "$lib/libm.so" "$lib/libc.so" "$lib/crtend_so.o" \
    -o "$out/libvpbench.so"
python3 -I bench/elf.py "$out/libvpbench.so" Java_vn_voicepebble_bench_Asr_ libc.so libm.so
sha256sum "$out/libvpbench.so"
