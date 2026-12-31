#!/usr/bin/env python3
"""Dựng mt/audio/ab/*.pcm và mt/audio/manifest.tsv: mẫu âm chung cho hai chế độ A và B trên app đo.

python -I make_ab.py <vi-test.tgz> <vi_vn.tsv> <en-test.tgz> <en_us.tsv> <vais1000.onnx>
Hai tệp tgz có thể là phần đầu của test.tar.gz: chỉ các clip nằm trọn trong đó mới được xét. Cần piper-tts 1.9.3 và ffmpeg.

Luật chọn giọng thật, viết trước khi chạy bất kỳ mẫu nào qua ASR hay model dịch:
  long   mỗi ngôn ngữ lấy hai clip dài nhất không quá 26 s. Tập test tiếng Việt chỉ có nhãn giới tính MALE, nên không chọn theo giới
  mix    tiếng Việt, từ 6 s đến 26 s: nhiều từ mượn tiếng Anh nhất theo LOAN, bằng nhau thì lấy clip ngắn hơn
  pause  mỗi ngôn ngữ: clip chưa dùng có số câu nhỏ nhất, dài 7 đến 12 s, chèn im lặng 2 s vào quãng lặng nhất ở giữa
Chỉ xét câu có cả bản tiếng Việt lẫn tiếng Anh trong FLEURS, để có sẵn bản dịch chuẩn. Mỗi số câu dùng một lần.
"""
import array
import csv
import hashlib
import io
import random
import re
import struct
import subprocess
import sys
import tarfile
import zlib
import wave
from pathlib import Path

HERE = Path(__file__).resolve().parent
RATE = 16000
FLEURS_REV = "70bb2e84b976b7e960aa89f1c648e09c59f894dd"
PIPER_REV = "b35e8d70c72a6e090b48d2886a80bce91d8a9593"
LOAN = re.compile(r"\b(blog|internet|web|website|video|online|email|server|software|laptop|marketing|smartphone|podcast|"
                  r"visa|tour|radio|camera|game|radar|robot|gps|dvd|pc|tv|ceo|app|file|link|menu)\b", re.I)
# (mã, lời chuẩn, chữ đưa vào máy đọc, bản dịch chuẩn). Từ Anh được viết theo cách người Việt thường đọc.
SPOKEN = [
    ("mix-tts1", "Sáng nay team mình họp kick-off với khách hàng. Họ muốn dời deadline sang thứ Sáu tuần sau, nhưng budget thì giữ nguyên.",
     "Sáng nay tim mình họp kích óp với khách hàng. Họ muốn dời đét lai sang thứ sáu tuần sau, nhưng bắt dịt thì giữ nguyên.",
     "This morning our team had a kick-off meeting with the client. They want to move the deadline to next Friday, but the budget stays the same."),
    ("mix-tts2", "Em vừa gửi report lên Google Drive rồi, anh review giúp em phần marketing nhé. Nếu ổn thì em email cho sếp, còn không thì mình họp online lúc ba giờ chiều.",
     "Em vừa gửi ri pọt lên gu gồ đrai rồi, anh ri viu giúp em phần mác két tinh nhé. Nếu ổn thì em i meo cho sếp, còn không thì mình họp on lai lúc ba giờ chiều.",
     "I just uploaded the report to Google Drive, please review the marketing part for me. If it's fine I'll email the boss, otherwise let's meet online at three in the afternoon."),
    ("mix-tts3", "Bug này chỉ xảy ra trên staging, chưa ảnh hưởng production. Tối nay em sẽ fix, nhờ chị test lại rồi mình release vào sáng mai.",
     "Bấc này chỉ xảy ra trên xì tây ding, chưa ảnh hưởng pờ rô đắc sần. Tối nay em sẽ phích, nhờ chị tét lại rồi mình ri li vào sáng mai.",
     "This bug only happens on staging, it hasn't affected production. I'll fix it tonight, please test it again and then we'll release tomorrow morning."),
]
FIELDS = ("id file group language voice gold reference reference_origin source revision licence attribution "
          "seconds samples format sha256 steps").split()


def samples_of(wav):
    """FLEURS lưu WAV float 32 bit hoặc PCM 16 bit, mono 16 kHz."""
    at, fmt, data = 12, None, b""
    while at + 8 <= len(wav):
        kind, size = wav[at:at + 4], struct.unpack("<I", wav[at + 4:at + 8])[0]
        if kind == b"fmt ":
            fmt = struct.unpack("<HHI", wav[at + 8:at + 16])
        elif kind == b"data":
            data = wav[at + 8:at + 8 + size]
        at += 8 + size + (size & 1)
    assert fmt and fmt[1:] == (1, RATE), fmt
    if fmt[0] == 1:
        return array.array("h", data)
    assert fmt[0] == 3, fmt
    return array.array("h", (max(-32768, min(32767, round(x * 32767))) for x in array.array("f", data[:len(data) // 4 * 4])))


def rows_of(tsv):
    rows = [line.split("\t") for line in Path(tsv).read_text(encoding="utf-8").splitlines()]
    return {r[1]: {"number": int(r[0]), "name": r[1], "text": r[2], "samples": int(r[5])} for r in rows}


def whole_clips(tgz, rows):
    """Đọc tuần tự. Tệp tải dở thì dừng ở clip cuối còn nguyên."""
    try:
        with tarfile.open(tgz, "r|gz") as tar:
            for member in tar:
                name = Path(member.name).name
                if member.isfile() and name in rows:
                    wav = tar.extractfile(member).read()
                    if len(wav) == member.size:
                        yield rows[name], wav
    except (EOFError, tarfile.ReadError, zlib.error):
        return


def quietest(pcm, width=RATE // 10):
    """Đầu cửa sổ 100 ms nhỏ tiếng nhất trong khoảng 35% đến 65% của clip."""
    starts = range(len(pcm) * 35 // 100, len(pcm) * 65 // 100, RATE // 100)
    return min(starts, key=lambda s: sum(x * x for x in pcm[s:s + width])) + width // 2


def speak(voice, text):
    from piper_tts import SynthesisConfig
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as out:
        # Tắt nhiễu ngẫu nhiên để chạy lại cho cùng kết quả.
        voice.synthesize_wav(text, out, SynthesisConfig(noise_scale=0.0, noise_w_scale=0.0, sentence_silence=0.4))
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", "pipe:0", "-ar", str(RATE), "-ac", "1", "-bitexact", "-f", "s16le", "pipe:1"],
                         input=buffer.getvalue(), capture_output=True, check=True).stdout
    return array.array("h", raw)


def main(vi_tgz, vi_tsv, en_tgz, en_tsv, model):
    rows = {"vi": rows_of(vi_tsv), "en": rows_of(en_tsv)}
    text = {lang: {} for lang in rows}
    for lang in rows:
        for row in rows[lang].values():
            text[lang].setdefault(row["number"], row["text"])
    both, pool = set(text["vi"]) & set(text["en"]), {}
    for lang, tgz in (("vi", vi_tgz), ("en", en_tgz)):
        pool[lang] = {row["name"]: (row, wav) for row, wav in whole_clips(tgz, rows[lang]) if row["number"] in both}
        print(lang, "clip xét được:", len(pool[lang]), file=sys.stderr)

    out, used = [], set()
    (HERE / "ab").mkdir(exist_ok=True)

    def add(key, group, language, voice, gold, reference, origin, source, revision, licence, credit, pcm, steps):
        data = pcm.tobytes()
        (HERE / "ab" / f"{key}.pcm").write_bytes(data)
        out.append(dict(zip(FIELDS, (key, f"ab/{key}.pcm", group, language, voice, gold, reference, origin, source, revision, licence,
                                     credit, f"{len(pcm) / RATE:.2f}", len(pcm), "PCM16LE mono 16000 Hz",
                                     hashlib.sha256(data).hexdigest(), steps))))

    def pick(lang, low, high, order, keep=lambda row: True):
        found = [c for c in pool[lang].values() if c[0]["number"] not in used and low <= c[0]["samples"] / RATE <= high and keep(c[0])]
        assert found, (lang, low, high)
        row, wav = min(found, key=lambda c: order(c[0]) + (c[0]["name"],))
        used.add(row["number"])
        return row, wav

    def fleurs(key, group, lang, row, wav, pcm, steps, voice="giọng thật, đọc văn bản"):
        other = "en" if lang == "vi" else "vi"
        add(key, group, lang, voice, row["text"], text[other][row["number"]], "FLEURS",
            f"huggingface.co/datasets/google/fleurs data/{"vi_vn" if lang == "vi" else "en_us"}/audio/test.tar.gz, {row['name']}, câu {row['number']}, wav sha256 {hashlib.sha256(wav).hexdigest()}",
            FLEURS_REV, "CC-BY-4.0", "FLEURS, Google (Conneau et al., 2022), CC BY 4.0", pcm, steps)

    convert = "Đổi mẫu float 32 bit sang 16 bit. Không cắt, không đổi tốc độ hay âm lượng"
    loans = lambda row: len(LOAN.findall(row["text"]))
    for i in range(2):
        row, wav = pick("vi", 6, 26, lambda r: (-loans(r), r["samples"]), loans)
        fleurs(f"mix-real{i + 1}", "xen tiếng Anh", "vi", row, wav, samples_of(wav), convert)
    for lang in ("vi", "en"):
        for i in range(2):
            row, wav = pick(lang, 0, 26, lambda r: (-r["samples"],))
            fleurs(f"long-{lang}{i + 1}", "câu dài", lang, row, wav, samples_of(wav), convert)
    for lang in ("vi", "en"):
        row, wav = pick(lang, 7, 12, lambda r: (r["number"],))
        pcm = samples_of(wav)
        at = quietest(pcm)
        fleurs(f"pause-{lang}", "quãng nghỉ", lang, row, wav, pcm[:at] + array.array("h", bytes(4 * RATE)) + pcm[at:],
               f"{convert}. Chèn {2 * RATE} mẫu 0 (2 s) sau mẫu {at}", "giọng thật, đọc văn bản, quãng nghỉ do ghép")

    from piper_tts import PiperVoice
    voice = PiperVoice.load(model)
    for key, gold, spoken, reference in SPOKEN:
        add(key, "xen tiếng Anh", "vi", "tổng hợp", gold, reference, "mt viết",
            "huggingface.co/rhasspy/piper-voices vi_VN-vais1000-medium, piper-tts 1.9.3; lời do mt viết", PIPER_REV, "CC-BY-4.0",
            "Giọng vais1000 của Piper, huấn luyện từ VAIS1000 (CC BY 4.0)", speak(voice, spoken),
            f"Chữ đưa vào máy đọc: “{spoken}”. noise_scale 0, noise_w 0, nghỉ 0,4 s giữa câu. ffmpeg đổi 22.050 Hz sang 16.000 Hz")

    noise = random.Random(20261230)
    for key, pcm, steps in (
            ("silence-zero", array.array("h", bytes(2 * 5 * RATE)), "Toàn mẫu 0"),
            ("silence-noise", array.array("h", (round(noise.gauss(0, 33)) for _ in range(5 * RATE))),
             "Nhiễu trắng Gauss, độ lệch chuẩn 33 (khoảng -60 dBFS), random.Random(20261230)")):
        add(key, "im lặng", "không", "không có lời", "", "", "không", "mt/audio/make_ab.py", "không", "CC0-1.0", "không cần", pcm, steps)

    pinned = dict(reversed(line.split()) for line in (HERE / "pcm.sha256").read_text().splitlines())
    with open(HERE / "sources.tsv", encoding="utf-8", newline="") as f:
        old = list(csv.DictReader(f, delimiter="\t"))
    for row in old:
        name = row["name"] + ".pcm"
        data = (HERE / name).read_bytes()
        assert hashlib.sha256(data).hexdigest() == pinned[name], name
        out.append(dict(zip(FIELDS, (
            row["name"], name, "Happy New Year" if name.startswith("hny") else "đối chứng câu ngắn", "en", "giọng thật, đọc rời",
            row["text"], "", "chưa có", f"commons.wikimedia.org File:{row['commons_title']}", f"sha1 {row['sha1']}", row["license"],
            "Jimbo Wales" if row["name"] == "hny-jimbo" else "Flame, not lame", f"{len(data) / 2 / RATE:.2f}", len(data) // 2,
            "PCM16LE mono 16000 Hz", pinned[name], "ffmpeg đổi sang PCM. Không cắt"))))
    with open(HERE / "manifest.tsv", "w", encoding="utf-8", newline="") as f:
        table = csv.DictWriter(f, FIELDS, delimiter="\t", lineterminator="\n", quoting=csv.QUOTE_NONE, quotechar=None)
        table.writeheader()
        table.writerows(out)
    print(len(out), "mẫu,", sum(int(r["samples"]) * 2 for r in out), "byte PCM", file=sys.stderr)


main(*sys.argv[1:])
