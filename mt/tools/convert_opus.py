#!/usr/bin/env python3
"""Chuyển một gói OPUS-MT (Marian npz) sang CTranslate2 int8. Chạy bằng: python -I convert_opus.py <gói đã giải nén> <thư mục ra>"""
import sys
from pathlib import Path

from ctranslate2.converters import OpusMTConverter

source, target = Path(sys.argv[1]), Path(sys.argv[2])
target.mkdir(parents=True)
OpusMTConverter(str(source)).convert(str(target), quantization="int8", force=True)
for name in ("source.spm", "target.spm"):
    (target / name).write_bytes((source / name).read_bytes())
