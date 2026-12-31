#!/usr/bin/env bash
# Phương án dự phòng: OPUS-MT opus+bt trên CTranslate2. Ba bước giống build-marian.sh và không dùng chung gì với nó
# ngoài lib.sh. Bước models cần Python 3.12 với các gói trong ct2.requirements.txt (đặt PYTHON).
ENGINE=ct2 PATCH_ROOT=ct2
source "$(dirname "$0")/lib.sh"

prepare_models() {
  local direction url sha prefix dir archive
  "${PYTHON:-python3}" -I -c 'import ctranslate2; assert ctranslate2.__version__ == "4.9.5"' \
    || die "cần ctranslate2 4.9.5, cài bằng: pip install --require-hashes -r mt/ct2.requirements.txt"
  rm -rf "$OUT/assets/mt" "$WORK/opus"
  mkdir -p "$OUT/assets/mt"
  while IFS=$'\t' read -r direction url sha prefix; do
    archive="$CACHE/opus-$direction.zip" dir="$OUT/assets/mt/$direction"
    fetch "$url" "$archive"
    check "$archive" "$sha"
    mkdir -p "$WORK/opus/$direction"
    unzip -q "$archive" -d "$WORK/opus/$direction"
    "${PYTHON:-python3}" -I "$MT/tools/convert_opus.py" "$WORK/opus/$direction" "$dir"
    grep -F "  $direction/" "$MT/ct2.models.sha256" | (cd "$OUT/assets/mt" && sha256sum -c --quiet) \
      || die "kết quả chuyển đổi $direction khác bản đã đánh giá"
    [ "$prefix" = - ] && prefix=
    seal_model "$dir" <<CFG
engine=ct2
direction=$direction
source_spm=source.spm
target_spm=target.spm
source_prefix=$prefix
normalize=opus
beam=1
threads=1
max_source_tokens=128
max_length_factor=3
CFG
  done < <(rows "$MT/ct2.models.tsv")
}

main "$@"
