#!/usr/bin/env bash
# From repository root. Fetch only the original ZIP entries; never execute NDK code.
set -euo pipefail
apk=${1:-spike/build/voice-pebble-tinyasr-spike.apk}
sysroot=${2:-tinyasr/.work/sysroot/NOTICE}
staged=${3:-tinyasr/prepared/assets/tinyasr/licenses/Android-sysroot.txt}
mkdir -p spike/.work
qa=$(mktemp -d "$PWD/spike/.work/notice.XXXXXXXX")
url=https://dl.google.com/android/repository/android-ndk-r28c-linux.zip
for range in 343293978-343333000 701586002-701586300; do
    curl -qfsSL --proto '=https' --retry 3 --range "$range" --dump-header "$qa/$range.headers" \
        "$url" -o "$qa/$range.part"
    grep -i "^content-range: bytes $range/722261334" "$qa/$range.headers"
done
(
cd "$qa"
sha256sum -c <<'HASH'
0a7ac1e18842555610510cdf560c816fa3ca50072335527767292c07734fa4b0  343293978-343333000.part
8657746ef87c554b825e1c8d033e066af621d98d43639ea3c19d2c069cf38eb5  701586002-701586300.part
HASH
python3 - <<'PY'
import struct, zlib
from pathlib import Path
for part, name in [
    ("343293978-343333000", "toolchains/llvm/prebuilt/linux-x86_64/sysroot/NOTICE"),
    ("701586002-701586300", "source.properties")]:
    raw = Path(part + ".part").read_bytes()
    sig, ver, flags, method, tm, day, crc, compressed, size, n, extra = struct.unpack_from("<4s5H3I2H",raw)
    assert sig == b'PK\x03\x04' and method == 8 and flags == 2
    assert raw[30:30+n] == ("android-ndk-r28c/" + name).encode()
    start = 30+n+extra
    data = zlib.decompress(raw[start:start+compressed], -15)
    assert len(data) == size and zlib.crc32(data) == crc
    print(name, size, f"{crc:08x}")
    Path(Path(name).name).write_bytes(data)
PY
grep -F 'Pkg.Revision = 28.2.13676358' source.properties
echo '2905ac5c59628352af990c748a8f4c3675a04f36eca7914612e3068661d2c6a6  NOTICE' | sha256sum -c
)
unzip -p "$apk" assets/tinyasr/licenses/Android-sysroot.txt > "$qa/apk.txt"
wc -c "$qa/NOTICE" "$sysroot" "$staged" "$qa/apk.txt"
sha256sum "$apk" "$qa/NOTICE" "$sysroot" "$staged" "$qa/apk.txt"
for copy in "$sysroot" "$staged" "$qa/apk.txt"; do
    cmp "$qa/NOTICE" "$copy"
    echo "cmp OK: $copy"
done
