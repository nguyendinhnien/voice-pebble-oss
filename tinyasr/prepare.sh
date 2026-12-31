#!/usr/bin/env bash
# Rebuild the JNI binaries and assets from verified archives in this module only.
set -euo pipefail
cd "$(dirname "$0")"
export LC_ALL=C
unset RUSTFLAGS RUSTC_WRAPPER
python3 inputs.py
(cd .work/download && sha256sum --quiet -c ../../inputs.sha256)
work="$PWD/.work"
rust="$work/rust"
mkdir -p "$rust" "$work/tmp"
export TMPDIR="$work/tmp"
for archive in "$work"/download/rust*.tar.xz; do
    component=$(basename "$archive" .tar.xz)
    if [[ $component = rustc-* ]]; then
        subdir=rustc
    else
        subdir=rust-std-${component#rust-std-1.101.0-}
    fi
    tar -xf "$archive" -C "$rust" --strip-components=2 "$component/$subdir"
done
"$rust/bin/rustc" -V
clang --version | head -1
lld="$rust/lib/rustlib/x86_64-unknown-linux-gnu/bin/rust-lld"
engine="$work/download/engine"
out="$PWD/prepared"
mkdir -p "$out/assets/tinyasr/licenses"
cp "$work"/download/{vi.tzf.gz,silero_vad.onnx.gz} "$out/assets/tinyasr/"
cp "$work/sysroot/NOTICE" "$out/assets/tinyasr/licenses/Android-sysroot.txt"
for arch in aarch64 x86_64; do
    target="$arch-linux-android"
    abi=x86_64
    if [[ $arch == aarch64 ]]; then abi=arm64-v8a; fi
    obj="$work/$arch"
    lib="$work/sysroot/usr/lib/$target/26"
    mkdir -p "$obj" "$out/jniLibs/$abi"
    # No Cargo registry, build.rs, runtime std, C++ STL or ONNX Runtime.
    "$rust/bin/rustc" --edition 2024 --target "$target" --crate-name tinyasr \
        --crate-type staticlib --cfg 'feature="c-api"' -C opt-level=3 -C panic=abort \
        -C lto=fat -C codegen-units=1 -C relocation-model=pic --remap-path-prefix="$engine=tinyasr" \
        "$engine/src/lib.rs" -o "$obj/libtinyasr.a"
    clang --target="${target}26" --sysroot="$work/sysroot" -fPIC -fstack-protector-strong \
        -Wall -Werror -O2 -I"$engine/include" -c src/main/cpp/bridge.c -o "$obj/bridge.o"
    "$lld" -flavor gnu -shared --gc-sections --exclude-libs=ALL -z defs -z now -z relro \
        -z noexecstack -z max-page-size=16384 --build-id=sha1 --strip-all -soname libvp_asr.so \
        "$lib/crtbegin_so.o" "$obj/bridge.o" "$obj/libtinyasr.a" "$lib/libm.so" "$lib/libc.so" \
        "$lib/crtend_so.o" -o "$out/jniLibs/$abi/libvp_asr.so"
done
(cd prepared && sha256sum assets/tinyasr/*.gz jniLibs/*/*.so > artifacts.sha256 && cat artifacts.sha256)
