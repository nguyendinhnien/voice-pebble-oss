# Hàm chung cho build-marian.sh và build-ct2.sh. Mỗi script có danh sách nguồn, bản vá, thư mục và nhật ký riêng.
set -euo pipefail
umask 022
MT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WORK="$MT/.work/build/$ENGINE" CACHE="$MT/.work/cache" OUT="$MT/prepared/$ENGINE"
NDK_REVISION=28.2.13676358 API=26
mkdir -p "$WORK" "$CACHE"

die() { echo "LỖI [$ENGINE]: $*" >&2; exit 1; }
say() { echo "[$ENGINE] $*" >&2; }
hash_of() { sha256sum "$@" | cut -d' ' -f1; }
rows() { grep -v '^#' "$1"; }

# fetch <url> <tệp đích>: tải lại từ đầu nếu dang dở. Bên gọi phải kiểm băm trước khi dùng.
fetch() {
  [ -s "$2" ] && return
  say "tải $1"
  curl -qfsSL --proto '=https' --proto-redir '=https' --retry 5 --retry-all-errors --connect-timeout 20 \
    -A model-eval/1.0 -o "$2.part" "$1" || die "không tải được $1"
  mv "$2.part" "$2"
}

check() {  # <tệp> <sha256>
  local got; got="$(hash_of "$1")"
  [ "$got" = "$2" ] || { rm -f "$1"; die "sai SHA256: $1, cần $2, nhận $got"; }
}

# Băm tính trên tar đã bung gzip: nội dung cây nguồn theo đúng commit, không phụ thuộc cách GitHub nén.
prepare_sources() {
  local stamp name repo commit sha dest archive got patch path
  stamp="$(cat "$MT/$ENGINE.sources.tsv" "$MT"/patches/"$ENGINE"/* | sha256sum | cut -d' ' -f1)"
  [ "$(cat "$WORK/src/.stamp" 2>/dev/null)" = "$stamp" ] && { say "nguồn đã sẵn"; return; }
  while IFS=$'\t' read -r name repo commit sha dest; do
    fetch "https://codeload.github.com/$repo/tar.gz/$commit" "$CACHE/$name-$commit.tar.gz" &
  done < <(rows "$MT/$ENGINE.sources.tsv")
  local failed=0 job
  for job in $(jobs -p); do wait "$job" || failed=1; done
  [ $failed = 0 ] || die "thiếu nguồn"
  rm -rf "$WORK/src"
  mkdir -p "$WORK/src"
  while IFS=$'\t' read -r name repo commit sha dest; do
    archive="$CACHE/$name-$commit.tar.gz"
    got="$(gzip -dc "$archive" | sha256sum | cut -d' ' -f1)"
    [ "$got" = "$sha" ] || { rm -f "$archive"; die "sai SHA256 nguồn $name: cần $sha, nhận $got"; }
    mkdir -p "$WORK/src/$dest"
    tar -xzf "$archive" -C "$WORK/src/$dest" --strip-components=1 --no-same-owner
    say "nguồn $name $commit"
  done < <(rows "$MT/$ENGINE.sources.tsv")
  for patch in "$MT"/patches/"$ENGINE"/*.patch; do
    patch -d "$WORK/src/$PATCH_ROOT" -p1 --fuzz=0 --no-backup-if-mismatch < "$patch" >&2 || die "không áp được $patch"
  done
  # Tệp không được phép biên dịch thì xoá hẳn: nếu còn chỗ nào gọi tới, bước biên dịch sẽ báo lỗi.
  if [ -f "$MT/patches/$ENGINE/removed.txt" ]; then
    while read -r path; do rm "$WORK/src/$path" || die "không xoá được $path"; done < <(rows "$MT/patches/$ENGINE/removed.txt")
  fi
  echo "$stamp" > "$WORK/src/.stamp"
}

# Runner GitHub đặt sẵn ANDROID_NDK_HOME trỏ tới NDK 27, nên phải chọn theo đúng bản ghim, không theo biến nào có trước.
find_ndk() {
  local dir
  for dir in "${ANDROID_NDK_HOME:-}" "${ANDROID_HOME:-}/ndk/$NDK_REVISION" "${ANDROID_SDK_ROOT:-}/ndk/$NDK_REVISION"; do
    grep -qxF "Pkg.Revision = $NDK_REVISION" "$dir/source.properties" 2>/dev/null && { echo "$dir"; return; }
  done
  die "cần NDK $NDK_REVISION ở \$ANDROID_HOME/ndk/$NDK_REVISION hoặc \$ANDROID_NDK_HOME"
}

build_native() {  # host | arm64-v8a
  local abi="$1" build="$WORK/$1" args=()
  [ -f "$WORK/src/.stamp" ] || die "chạy '$0 sources' trước"
  if [ "$abi" = arm64-v8a ]; then
    local ndk; ndk="$(find_ndk)"
    args=(-DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a
      -DANDROID_PLATFORM="android-$API" -DANDROID_STL=c++_static)
  elif [ "$abi" = host ]; then
    args=(-DCMAKE_C_COMPILER="${CC:-clang}" -DCMAKE_CXX_COMPILER="${CXX:-clang++}")
  else
    die "ABI không hỗ trợ: $abi"
  fi
  cmake -S "$MT/native/$ENGINE" -B "$build" -G Ninja -DVPMT_SRC="$WORK/src" "${args[@]}"
  cmake --build "$build" --parallel "${JOBS:-$(nproc)}" --target vpmt $([ "$abi" = host ] && echo vpmt-cli)
  if [ "$abi" = arm64-v8a ]; then
    mkdir -p "$OUT/jniLibs/$abi"
    "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded \
      -o "$OUT/jniLibs/$abi/libvpmt.so" "$build/libvpmt.so"
    check_library "$OUT/jniLibs/$abi/libvpmt.so" "$ndk"
  fi
}

# Cổng tĩnh cho thư viện sẽ đóng gói: trang 16 KiB, chỉ lộ hàm JNI, chỉ cần thư viện hệ thống có từ API 26.
check_library() {
  local so="$1" bin="$2/toolchains/llvm/prebuilt/linux-x86_64/bin" align needed exported
  while read -r align; do
    [ $((align)) -ge 16384 ] || die "LOAD căn $align, cần 0x4000"
  done < <("$bin/llvm-readelf" -lW "$so" | awk '$1=="LOAD"{print $NF}')
  while read -r needed; do
    case "$needed" in libc.so|libm.so|libdl.so|liblog.so|libandroid.so) ;; *) die "cần thư viện lạ: $needed" ;; esac
  done < <("$bin/llvm-readelf" -dW "$so" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p')
  exported="$("$bin/llvm-nm" -D --defined-only "$so" | awk '$2=="T"{print $3}' | grep -v '^Java_vn_voicepebble_mt_' || true)"
  [ -z "$exported" ] || die "lộ ký hiệu ngoài JNI: $exported"
  say "thư viện đạt: $(stat -c%s "$so") byte, sha256 $(hash_of "$so")"
}

# Chốt một thư mục model: ghi mt.cfg từ stdin rồi ghi files.sha256 cho Translator.load kiểm.
seal_model() {
  local list
  cat > "$1/mt.cfg"
  rm -f "$1/files.sha256"
  list="$(cd "$1" && LC_ALL=C ls | xargs sha256sum)"
  echo "$list" > "$1/files.sha256"
  say "model $(basename "$1"): $(du -b --apparent-size -s "$1" | cut -f1) byte"
}

main() {
  local step="${1:-}"
  case "$step" in
    sources) prepare_sources ;;
    native) build_native "${2:?thiếu ABI: host hoặc arm64-v8a}" ;;
    models) prepare_models ;;
    *) echo "dùng: $0 sources | native host | native arm64-v8a | models" >&2; exit 2 ;;
  esac 2>&1 | tee "$WORK/$step${2:+-$2}.log"
}
