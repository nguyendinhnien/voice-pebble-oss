"""Collects everything one APK may contain into bench/app/stage/<variant>, after checking every input.

python3 -I bench/stage.py VARIANT COMMIT
python3 -I bench/stage.py --inputs VARIANT     only checks models, recordings and sentences, before anything is compiled

The list stage/<variant>/contents.tsv is what check_apk.py later compares the APK with. Nothing is packaged that is
not on it. Runs without network.
"""
import csv
import json
import re
import shutil
import sys
import zlib
from array import array
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import variants
from variants import ROOT, need, sha

ABI = "arm64-v8a"
AUDIO = ROOT / "mt/audio"
AUDIO_SHA = "0f7967b59a71873bf04e7e356dbe508e51ca115becf272f05ea86ac1f453ae7d"
SENTENCES = ROOT / "mt/eval/sentences.tsv"
SENTENCES_SHA = "0f34b462732b0581df811629125b63424d2ecb378d8bfa34eb0233eda1f362b8"
# AGP unpacks assets that end in .gz, so the archives get another name. The bytes stay.
ASR = {"vi.tzf.gz": "tinyasr/.work/download", "silero_vad.onnx.gz": "tinyasr/.work/download", "en-ru-uk.tzf.gz": "bench/.work"}
# The bytes the engine gets. The app unpacks to exactly these sizes, see Speech in Unpack.kt.
UNPACKED = {"vi.tzf.z": 41_179_177, "en-ru-uk.tzf.z": 38_257_705, "silero_vad.onnx.z": 2_204_103}
PACK_COLUMNS = ["key", "lang", "file", "bytes", "sha256", "speech_start", "speech_end", "source", "license", "reference"]


def pins(root=ROOT):
    result = {}
    for line in (root / "tinyasr/inputs.sha256").read_text().splitlines():
        digest, name = line.split()
        result[name] = digest
    for line in (root / "bench/inputs.tsv").read_text().splitlines():
        if not line.startswith("#"):
            name, _, digest, _ = line.split("\t")
            result[name] = digest
    return result


def unpacked(name, data):
    """The size after unpacking. One whole gzip member with the right checksum, and nothing behind it."""
    stream = zlib.decompressobj(wbits=31)
    try:
        size = len(stream.decompress(data)) + len(stream.flush())
    except zlib.error as error:
        raise variants.Bad(f"{name}: {error}")
    need(stream.eof and not stream.unused_data, f"{name}: not one whole gzip file")
    need(size == UNPACKED.get(name), f"{name}: {size} bytes unpacked, not {UNPACKED.get(name)}")
    return size


def speech(samples, rate=16000):
    """First and last sample of sound: 20 ms frames louder than a tenth of the loudest one. A rule, not an opinion."""
    size = rate // 50
    power = [sum(abs(x) for x in samples[i:i + size]) / size for i in range(0, len(samples) - size + 1, size)]
    limit = max(power, default=0) / 10
    if limit < 10:
        return 0, 0
    loud = [i for i, p in enumerate(power) if p > limit]
    return loud[0] * size, min(len(samples), (loud[-1] + 1) * size)


def clean(text):
    return re.sub(r"\s+", " ", text).strip()


def clips(folder, manifest, audio):
    """Turns the list of mt into pack.tsv. The PCM is copied byte for byte."""
    (folder / "audio").mkdir(parents=True)
    rows, credits = [], []
    with open(manifest, encoding="utf-8", newline="") as file:
        for row in csv.DictReader(file, delimiter="\t", quoting=csv.QUOTE_NONE):
            source = variants.inside(audio, row["file"])
            data = source.read_bytes()
            need(sha(source) == row["sha256"] and len(data) == 2 * int(row["samples"]), f"clip {row['id']}")
            samples = array("h", data)
            silent = row["language"] == "không"
            begin, end = (0, 0) if silent else speech(samples)
            need(silent or end > begin, f"clip {row['id']}: no speech found")
            name = f"audio/{row['id']}.pcm"
            shutil.copyfile(source, folder / name)
            voice = clean(row["voice"]) or "không có lời"
            rows.append([row["id"], "vi" if silent else row["language"], name, str(len(data)), row["sha256"], str(begin),
                         str(end), clean(f"{row['source']} {row['revision']} ({voice})"), clean(row["licence"]), clean(row["gold"])])
            credits.append(f"{row['id']}: {clean(row['licence'])}. {clean(row['attribution'])}. {clean(row['source'])}. "
                           f"Thay đổi: {clean(row['steps'])}. Giọng: {voice}.")
    text = "voice-pebble-pack\t1\n" + "\t".join(PACK_COLUMNS) + "\n" + "".join("\t".join(r) + "\n" for r in rows)
    (folder / "pack.tsv").write_text(text, encoding="utf-8")
    return credits


def inputs(name, root=ROOT):
    """What was made elsewhere and must be exactly what was agreed. Cheap, so it runs before the long build."""
    variant = variants.pick(name, root)
    need(sha(AUDIO / "manifest.tsv") == AUDIO_SHA, "other audio list than the one agreed with mt")
    need(sha(SENTENCES) == SENTENCES_SHA, "other sentences than the ones agreed with mt")
    with open(AUDIO / "manifest.tsv", encoding="utf-8", newline="") as file:
        rows = list(csv.DictReader(file, delimiter="\t", quoting=csv.QUOTE_NONE))
    for row in rows:
        need(sha(variants.inside(AUDIO, row["file"])) == row["sha256"], f"clip {row['id']}")
    for direction, model in variant["models"].items():
        files = variants.sealed_files(variants.inside(root, model["folder"]), model["sealed"])
        print(f"model {direction}: {model['name']}, {len(files)} files, sealed {model['sealed']}")
    print(f"recordings {len(rows)}, list {AUDIO_SHA}")
    print(f"sentences {SENTENCES_SHA}")


def main(name, commit, root=ROOT):
    need(re.fullmatch(r"[0-9a-f]{40}", commit), "commit")
    variant = variants.pick(name, root)
    out = root / "bench/app/stage" / name
    shutil.rmtree(out, ignore_errors=True)
    assets, libs = out / "assets", out / "jniLibs" / ABI
    libs.mkdir(parents=True)
    pin = pins(root)

    (assets / "asr").mkdir(parents=True)
    for file, folder in ASR.items():
        path = root / folder / file
        need(path.is_file() and sha(path) == pin[file], f"missing or wrong {path}")
        name_in_apk = file.removesuffix(".gz") + ".z"
        unpacked(name_in_apk, path.read_bytes())
        shutil.copyfile(path, assets / "asr" / name_in_apk)
    shutil.copyfile(root / f"bench/.work/{ABI}/libvpbench.so", libs / "libvpbench.so")

    models = {}
    if variant["real"]:
        shutil.copyfile(variants.inside(root, variant["library"]), libs / "libvpmt.so")
        for direction, model in variant["models"].items():
            folder = variants.inside(root, model["folder"])
            files = variants.sealed_files(folder, model["sealed"])
            shutil.copytree(folder, assets / "mt" / direction)
            models[direction] = {"name": model["name"], "sealed": model["sealed"],
                                 "bytes": sum((folder / f).stat().st_size for f in files)}

    inputs(name, root)
    (assets / "eval").mkdir()
    shutil.copyfile(SENTENCES, assets / "eval/sentences.tsv")
    credits = clips(assets / "clips", AUDIO / "manifest.tsv", AUDIO)

    notices = assets / "notices"
    notices.mkdir()
    for path in variant["notices"]:
        shutil.copyfile(variants.inside(root, path), notices / Path(path).name)
    shutil.copyfile(root / "bench/native/NOTICE.txt", notices / "TinyASR-NOTICE.txt")
    for path in sorted((root / "tinyasr/src/main/assets/tinyasr/licenses").glob("*.txt")):
        shutil.copyfile(path, notices / path.name)
    shutil.copyfile(root / "tinyasr/.work/sysroot/NOTICE", notices / "Android-sysroot.txt")
    # First one line for each recording, then the notice mt wrote, which has the addresses of the licences.
    (notices / "Audio.txt").write_text("Mẫu âm trong app đo. Danh sách gốc: mt/audio/manifest.tsv.\n\n" + "\n".join(credits) + "\n\n"
                                       + (AUDIO / "AUDIO-NOTICE.txt").read_text(encoding="utf-8"), encoding="utf-8")

    (assets / "build.json").write_text(json.dumps({
        "commit": commit, "variant": name, "engine": variant["engine"], "real": variant["real"], "models": models,
        "audio": AUDIO_SHA, "sentences": SENTENCES_SHA,
    }, ensure_ascii=False, sort_keys=True, indent=1) + "\n", encoding="utf-8")

    lines = []
    for path in sorted(p for p in out.rglob("*") if p.is_file()):
        place = path.relative_to(out).as_posix().replace("jniLibs/", "lib/", 1)
        lines.append(f"{place}\t{path.stat().st_size}\t{sha(path)}\n")
    (out / "contents.tsv").write_text("".join(lines), encoding="utf-8")
    print(f"{name}: {len(lines)} files, {sum(int(x.split(chr(9))[1]) for x in lines)} bytes")


if __name__ == "__main__":
    try:
        inputs(*sys.argv[2:]) if sys.argv[1:2] == ["--inputs"] else main(*sys.argv[1:])
    except (variants.Bad, OSError, KeyError, ValueError) as error:
        raise SystemExit(f"stage: {error}")
