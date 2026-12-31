#!/usr/bin/env python3
"""Chuyển model HPLT v2.0 (Marian npz, một tệp .spm chung) sang CTranslate2.

python -I convert_hplt.py <model.npz> <model.spm> <thư mục ra> [int8|float32]
"""
import sys
import tempfile
from pathlib import Path

import sentencepiece
from ctranslate2.converters import MarianConverter
from ctranslate2.converters.marian import load_vocab

model, spm, target = map(Path, sys.argv[1:4])
kind = sys.argv[4] if len(sys.argv) > 4 else "int8"
processor = sentencepiece.SentencePieceProcessor(model_file=str(spm))
pieces = [processor.id_to_piece(i) for i in range(processor.get_piece_size())]
assert pieces[:2] == ["</s>", "<unk>"], pieces[:2]
target.mkdir(parents=True)
with tempfile.TemporaryDirectory() as temporary:
    vocab = Path(temporary) / "vocab.yml"  # bộ chuyển chỉ đọc từ vựng dạng yml của Marian
    vocab.write_text("".join('"%s": %d\n' % (p.replace("\\", "\\\\").replace('"', '\\"'), i) for i, p in enumerate(pieces)), encoding="utf-8")
    assert load_vocab(vocab) == pieces
    MarianConverter(str(model), [str(vocab), str(vocab)]).convert(str(target), quantization=None if kind == "float32" else kind, force=True)
for name in ("source.spm", "target.spm"):
    (target / name).write_bytes(spm.read_bytes())
