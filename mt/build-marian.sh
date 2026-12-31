#!/usr/bin/env bash
# Phương án chính: Firefox Translations trên browsermt/marian-dev. Ba bước tách rời:
#   sources            tải nguồn đã ghim, kiểm SHA256, áp bản vá
#   native <abi>       biên dịch và liên kết libvpmt.so (host hoặc arm64-v8a). Không cần model.
#   models             tải model đã ghim, kiểm SHA256, bung vào prepared/marian/assets. Không cần NDK.
ENGINE=marian PATCH_ROOT=.
source "$(dirname "$0")/lib.sh"

prepare_models() {
  local direction file url gz_sha gz_bytes sha bytes dir source target
  while IFS=$'\t' read -r direction file url gz_sha gz_bytes sha bytes; do
    fetch "$url" "$CACHE/$file.gz" &
  done < <(rows "$MT/marian.models.tsv")
  local failed=0 job
  for job in $(jobs -p); do wait "$job" || failed=1; done
  [ $failed = 0 ] || die "thiếu model"
  rm -rf "$OUT/assets/mt"
  while IFS=$'\t' read -r direction file url gz_sha gz_bytes sha bytes; do
    dir="$OUT/assets/mt/$direction"
    mkdir -p "$dir"
    check "$CACHE/$file.gz" "$gz_sha"
    gzip -dc "$CACHE/$file.gz" > "$dir/$file"
    check "$dir/$file" "$sha"
  done < <(rows "$MT/marian.models.tsv")
  for direction in vi-en en-vi; do
    local pair="${direction/-/}"
    # Tham số theo cấu hình Firefox: beam 1, bỏ softmax, int8shiftAlphaAll. Xem docs/v0.2/models/DOSSIER.md.
    seal_model "$OUT/assets/mt/$direction" <<CFG
engine=marian
direction=$direction
model=model.$pair.intgemm.alphas.bin
lexicon=lex.50.50.$pair.s2t.bin
source_spm=vocab.$pair.spm
target_spm=vocab.$pair.spm
source_prefix=
normalize=none
gemm_precision=int8shiftAlphaAll
beam=1
max_source_tokens=128
max_length_factor=3
workspace_mb=64
CFG
  done
}

main "$@"
