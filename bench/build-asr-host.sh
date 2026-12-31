#!/usr/bin/env bash
# The recognizer and the bridge for this computer, so that :core:asrTest loads the files of the APK with the code of the app.
# The engine has the sources, the flags and the pinned compiler of tinyasr/prepare.sh, only another target, and AVX2 if this
# computer has it: "every level computes the same bits" (kernels.rs), only faster. None of this goes into an APK. A development machine names the folder prepare.sh left somewhere else: TINYASR_WORK=... JAVA_HOME=...
set -euo pipefail
cd "$(dirname "$0")/.."
export LC_ALL=C
unset RUSTFLAGS RUSTC_WRAPPER
work="${TINYASR_WORK:-tinyasr/.work}" out=bench/.work/host target=x86_64-unknown-linux-gnu
engine="$work/download/engine"
(cd "$work/download" && grep ' engine/' "$OLDPWD/tinyasr/inputs.sha256" | sha256sum --quiet -c -)
mkdir -p "$out"
cpu=x86-64
if grep -qw avx2 /proc/cpuinfo && grep -qw fma /proc/cpuinfo; then cpu=x86-64-v3; fi
"$work/rust/bin/rustc" --edition 2024 --target "$target" --crate-name tinyasr --crate-type staticlib --cfg 'feature="c-api"' \
    -C opt-level=3 -C panic=abort -C lto=fat -C codegen-units=1 -C relocation-model=pic -C target-cpu="$cpu" --remap-path-prefix="$engine=tinyasr" \
    "$engine/src/lib.rs" -o "$out/libtinyasr.a"
clang -fPIC -fstack-protector-strong -Wall -Werror -O2 -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" -I"$engine/include" \
    -shared -Wl,-z,defs -Wl,--exclude-libs=ALL bench/native/asr.c "$out/libtinyasr.a" -lm -o "$out/libvpbench.so"
sha256sum "$out/libtinyasr.a" "$out/libvpbench.so"
