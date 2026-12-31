#!/usr/bin/env python3
"""Đối chiếu APK đo, phương án A, với mt/package.tsv. Độc lập với danh sách mà bench/stage.py tự sinh.

python3 -I mt/tools/check_package.py <apk>. Mã thoát 1 khi thiếu tệp, thừa tệp, sai SHA256 hoặc thiếu ghi công CC BY.
Tệp do CI hoặc bench sinh ra không có băm định trước: script in băm để ghi lại.
"""
import csv
import hashlib
import sys
import zipfile
from pathlib import Path

with open(Path(__file__).resolve().parents[1] / "package.tsv", encoding="utf-8", newline="") as f:
    listed = {r["path"]: r for r in csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE)}
problems = []
with zipfile.ZipFile(sys.argv[1]) as apk:
    names = [n for n in apk.namelist() if n.startswith(("assets/", "lib/"))]
    problems += [f"thiếu {n}" for n in listed if n not in names]
    problems += [f"ngoài hồ sơ {n}" for n in names if n not in listed]
    for name in names:
        row = listed.get(name)
        if row is None:
            continue
        digest = hashlib.sha256(apk.read(name)).hexdigest()
        if len(row["sha256"]) != 64:
            print(f"{row['sha256']}: {name} {apk.getinfo(name).file_size} {digest}")
        elif digest != row["sha256"]:
            problems.append(f"sai SHA256 {name}")
    # CC BY 4.0 mục 3(a)(1)(C) đòi văn bản hoặc đường dẫn tới giấy phép, không chỉ tên.
    credit = "assets/notices/Audio.txt"
    if credit in names and b"creativecommons.org/licenses/by/4.0" not in apk.read(credit):
        problems.append(f"{credit} thiếu đường dẫn giấy phép CC BY 4.0")
print(*problems, sep="\n")
print(f"{len(names)} tệp, hồ sơ {len(listed)}, lỗi {len(problems)}")
sys.exit(bool(problems))
