#!/usr/bin/env bash
# Sinh mt/notices/<engine>/MT-NOTICE.txt từ văn bản giấy phép gốc trong cây nguồn đã ghim.
# Chạy sau bước sources. Tệp sinh ra được commit và đóng vào APK.
set -euo pipefail
engine="${1:?marian hoặc ct2}"
mt="$(cd "$(dirname "$0")/.." && pwd)"
src="$mt/.work/build/$engine/src" out="$mt/notices/$engine/MT-NOTICE.txt"
[ -f "$src/.stamp" ] || { echo "chạy build-$engine.sh sources trước" >&2; exit 1; }
mkdir -p "$(dirname "$out")"

commit() { awk -F'\t' -v n="$1" '$1==n{print "https://github.com/"$2"/tree/"$3}' "$mt/$engine.sources.tsv"; }
part() { printf '\n%s\n%s\n%s\n\n' "$(printf '=%.0s' {1..78})" "$1" "$2"; }
whole() { part "$1" "$2"; cat "$src/$3"; }
# Lấy khối chú thích giấy phép ở đầu một tệp mã nguồn: header <tên> <nguồn> <tệp> <dòng đầu> <dòng cuối>
header() { part "$1" "$2"; sed -n "$4,$5p" "$src/$3"; }

{
if [ "$engine" = marian ]; then cat <<TEXT
Voice Pebble: offline translation, engine "marian". Third-party notices.

MODELS
Firefox Translations models vi-en and en-vi, by Mozilla and the Firefox
Translations project. Distributed here unmodified, in the form Mozilla
publishes them, under the Mozilla Public License 2.0.

You can get these files, and the training configuration they were made from,
free of charge at:
  https://github.com/mozilla/translations
$(awk -F'\t' '!/^#/{print "  "$3"\n    sha256 "$6"  "$2}' "$mt/marian.models.tsv")

Licence of the models: Mozilla Public License 2.0, full text at the end of
this file. Statement by the publisher: README.md of mozilla/translations at
commit 69c16b73f5e907466799d79e14b8df2241479c41, "The model files are
distributed under the MPL 2.0 license".

The MPL applies to the model files only. No source file under the MPL is
compiled into this library. The files modified by Voice Pebble belong to
marian-dev (MIT), pathie-cpp (BSD 2-Clause), fmt (BSD 2-Clause), CLI11 (BSD
3-Clause), sse2neon (MIT) and Protocol Buffers (BSD 3-Clause); the
modifications are kept as patch files in mt/patches/marian of the Voice Pebble
repository.
TEXT
else cat <<TEXT
Voice Pebble: offline translation, engine "ct2". Third-party notices.

MODELS
OPUS-MT models vie-eng opus+bt-2021-04-30 and eng-vie opus+bt-2021-04-10, by
the Language Technology Research Group at the University of Helsinki
(Helsinki-NLP), Tatoeba Translation Challenge.
$(awk -F'\t' '!/^#/{print "  "$2"\n    sha256 "$3}' "$mt/ct2.models.tsv")

The publisher offers them under "Apache-2.0 OR CC-BY-4.0". Voice Pebble uses
them under the Apache License 2.0, full text at the end of this file.

CHANGES: the weights were converted from Marian to the CTranslate2 4.9.5
format and quantized to 8-bit integers. The SentencePiece files are unchanged.

The modification to CTranslate2 (MIT) is kept as a patch file in
mt/patches/ct2 of the Voice Pebble repository.
TEXT
fi

spm="$src/sentencepiece/third_party"
if [ "$engine" = marian ]; then
  t=marian/src/3rd_party
  whole "marian-dev (browsermt fork), MIT" "$(commit marian)" marian/LICENSE.md
  whole "yaml-cpp, MIT" "bundled with marian-dev" $t/yaml-cpp/LICENSE
  whole "pathie-cpp, BSD 2-Clause" "bundled with marian-dev, modified: see mt/patches/marian/0001" $t/pathie-cpp/LICENSE
  whole "spdlog, MIT" "bundled with marian-dev" $t/spdlog/LICENSE
  header "fmt, BSD 2-Clause" "bundled with spdlog" $t/spdlog/include/spdlog/fmt/bundled/format.h 1 26
  header "Bounded MPMC queue by Dmitry Vyukov, BSD 2-Clause" "bundled with spdlog, modified by spdlog" $t/spdlog/details/mpmc_bounded_q.h 1 34
  part "ANSI colour sink, MIT" "bundled with spdlog, modified by spdlog, Copyright (c) 2016 Kevin M. Godby"
  sed '1,2d' "$mt/licenses/MIT.txt"
  whole "CLI11, BSD 3-Clause" "bundled with marian-dev" $t/CLI/LICENSE
  whole "cnpy, MIT" "bundled with marian-dev" $t/cnpy/LICENSE
  whole "mio, MIT" "bundled with marian-dev" $t/mio/LICENSE
  whole "phf, MIT" "bundled with marian-dev" $t/phf/LICENSE
  header "ThreadPool, zlib licence" "bundled with marian-dev, modified by marian-dev" $t/threadpool.h 3 25
  header "compile_time_crc32, MIT" "bundled with marian-dev" marian/src/common/compile_time_crc32.h 1 22
  part "ExceptionWithCallStack, MIT" "bundled with marian-dev, Copyright (c) Microsoft. All rights reserved."
  sed '1,2d' "$mt/licenses/MIT.txt"
  part "Parts of marian-dev contributed by Intel, MIT" "Copyright (C) 2017-2018 Intel Corporation"
  sed '1,2d' "$mt/licenses/MIT.txt"
  header "umHalf, BSD 3-Clause" "bundled with marian-dev" $t/half_float/umHalf.h 3 42
  header "umHalf, implementation, BSD 3-Clause" "bundled with marian-dev" $t/half_float/umHalf.inl 1 36
  part "Boost, Boost Software License 1.0" "hash_combine formula and intrusive pointer design used by marian-dev, https://www.boost.org"
  cat "$mt/licenses/BSL-1.0.txt"
  whole "simd_utils, BSD 2-Clause" "$(commit simd_utils)" $t/simd_utils/LICENSE
  header "neon_mathfun, zlib licence" "bundled with simd_utils" $t/simd_utils/neon_mathfun.h 1 35
  header "sse2neon, MIT" "bundled with simd_utils" $t/simd_utils/sse2neon.h 1 60
else
  whole "CTranslate2, MIT" "$(commit ct2)" ct2/LICENSE
  whole "spdlog, MIT" "$(commit spdlog)" ct2/third_party/spdlog/LICENSE
  whole "fmt, MIT" "bundled with spdlog" ct2/third_party/spdlog/include/spdlog/fmt/bundled/fmt.license.rst
  header "half, MIT" "bundled with CTranslate2" ct2/include/half_float/half.hpp 1 17
  header "neon_mathfun, zlib licence" "bundled with CTranslate2" ct2/third_party/neon_mathfun.h 1 30
  part "JSON for Modern C++, MIT" "bundled with CTranslate2, Copyright (c) 2013-2022 Niels Lohmann"
  sed '1,2d' "$mt/licenses/MIT.txt"
  part "BS::thread_pool, MIT" "https://github.com/bshoshany/thread-pool, Copyright (c) 2021-2026 Barak Shoshany"
  sed '1,2d' "$mt/licenses/MIT.txt"
fi
part "SentencePiece (browsermt fork), Apache License 2.0" "$(commit sentencepiece)"
echo "Full text at the end of this file."
whole "Protocol Buffers lite, BSD 3-Clause" "bundled with SentencePiece" sentencepiece/third_party/protobuf-lite/LICENSE
part "Abseil, Apache License 2.0" "bundled with SentencePiece"
echo "Full text at the end of this file."
whole "Darts-clone, BSD 2-Clause" "bundled with SentencePiece" sentencepiece/third_party/darts_clone/LICENSE
part "ruy, Apache License 2.0" "$(commit ruy)"
echo "Full text at the end of this file."
if [ "$engine" = marian ]; then
  part "pthreadpool, BSD 2-Clause" "floating-point state helpers copied into ruy, https://github.com/Maratyszcza/pthreadpool"
  cat "$mt/licenses/pthreadpool.txt"
fi
whole "cpuinfo, BSD 2-Clause" "$(commit cpuinfo)" "$(cd "$src" && find . -path '*third_party/cpuinfo/LICENSE' | head -1)"
[ ! -f "$src/ruy/third_party/cpuinfo/deps/clog/LICENSE" ] ||
  whole "clog, BSD 2-Clause" "bundled with cpuinfo" ruy/third_party/cpuinfo/deps/clog/LICENSE
part "libc++, libc++abi, libunwind, compiler-rt from Android NDK r28c" "Apache License 2.0 with LLVM Exceptions, https://llvm.org/LICENSE.txt"
echo "Full text of the Apache License 2.0 at the end of this file. LLVM Exceptions:"
cat "$mt/licenses/LLVM-exception.txt"
part "Apache License 2.0" "full text"
cat "$mt/licenses/Apache-2.0.txt"
if [ "$engine" = marian ]; then
  part "Mozilla Public License 2.0" "full text"
  cat "$mt/licenses/MPL-2.0.txt"
fi
} > "$out"
echo "$out $(wc -c < "$out") byte" >&2
