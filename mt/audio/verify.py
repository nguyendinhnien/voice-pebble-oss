#!/usr/bin/env python3
"""Kiểm mọi mẫu trong manifest.tsv: có tệp, đúng số mẫu, đúng SHA256. python3 -I mt/audio/verify.py"""
import csv
import hashlib
import sys
from pathlib import Path

here = Path(__file__).resolve().parent
with open(here / "manifest.tsv", encoding="utf-8", newline="") as f:
    rows = list(csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE))
bad = [r["id"] for r in rows if len(d := (here / r["file"]).read_bytes()) != 2 * int(r["samples"]) or hashlib.sha256(d).hexdigest() != r["sha256"]]
extra = {str(p.relative_to(here)) for p in here.rglob("*.pcm")} - {r["file"] for r in rows}
print(len(rows), "mẫu,", sum(2 * int(r["samples"]) for r in rows), "byte, sai:", bad or "không", ", ngoài manifest:", sorted(extra) or "không")
sys.exit(bool(bad or extra))
