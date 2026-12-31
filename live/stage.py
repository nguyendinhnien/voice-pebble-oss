"""Collects what the app needs for live translation into app/stage, after checking every input. Runs without network.

python3 -I live/stage.py COMMIT

The recognizer for Vietnamese and the voice detector are already in the APK, as files of tinyasr/. The app reads them there.
The list app/stage/contents.tsv names every asset and library of the APK. live/check_apk.py compares the APK with it.
"""
import json
import re
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "bench"))
import stage as bench
import variants
from variants import need, sha

ABI = "arm64-v8a"
OUT = ROOT / "app/stage"
# The same table and the same attribution as in the measuring app A 02, which Producer has checked.
PACK = "91c63fafd94c6727c63a2beb786b60b4da417438415db80bc56c30b6257112f9"
CREDITS = "40ea184aee3ea3cf845d817d6ed816ff9c553c0eda3486e88ec56da54e2afb3b"


def clips(assets):
    credits = bench.clips(assets / "clips", bench.AUDIO / "manifest.tsv", bench.AUDIO)
    need(sha(assets / "clips/pack.tsv") == PACK, "other table of recordings than the one that was checked")
    path = assets / "notices/Audio.txt"
    path.write_text("Mẫu âm trong app đo. Danh sách gốc: mt/audio/manifest.tsv.\n\n" + "\n".join(credits) + "\n\n"
                    + (bench.AUDIO / "AUDIO-NOTICE.txt").read_text(encoding="utf-8"), encoding="utf-8")
    need(sha(path) == CREDITS, "other attribution than the one that was checked")


def tinyasr(root=ROOT):
    """Assets and library that the module of v0.1 brings. Its own build has checked them, so here they are only listed."""
    module, files = root / "tinyasr", {}
    for base in (module / "prepared/assets", module / "src/main/assets"):
        for path in sorted(p for p in base.rglob("*") if p.is_file()):
            files["assets/" + path.relative_to(base).as_posix()] = path
    files[f"lib/{ABI}/libvp_asr.so"] = module / f"prepared/jniLibs/{ABI}/libvp_asr.so"
    pins = bench.pins(root)
    for name in ("vi.tzf.gz", "silero_vad.onnx.gz"):
        need(sha(files[f"assets/tinyasr/{name}"]) == pins[name], name)
        bench.unpacked(name.removesuffix(".gz") + ".z", files[f"assets/tinyasr/{name}"].read_bytes())
    return files


def main(commit, root=ROOT):
    need(re.fullmatch(r"[0-9a-f]{40}", commit), "commit")
    variant = variants.pick("a", root)
    bench.inputs("a", root)
    shutil.rmtree(OUT, ignore_errors=True)
    assets, libs = OUT / "assets", OUT / "jniLibs" / ABI
    for folder in (libs, assets / "asr", assets / "notices"):
        folder.mkdir(parents=True)

    english = root / bench.ASR["en-ru-uk.tzf.gz"] / "en-ru-uk.tzf.gz"
    need(sha(english) == bench.pins(root)["en-ru-uk.tzf.gz"], "recognizer for English")
    bench.unpacked("en-ru-uk.tzf.z", english.read_bytes())
    shutil.copyfile(english, assets / "asr/en-ru-uk.tzf.z")
    shutil.copyfile(root / f"bench/.work/{ABI}/libvpbench.so", libs / "libvpbench.so")
    shutil.copyfile(variants.inside(root, variant["library"]), libs / "libvpmt.so")
    models = {}
    for direction, model in variant["models"].items():
        folder = variants.inside(root, model["folder"])
        variants.sealed_files(folder, model["sealed"])
        shutil.copytree(folder, assets / "mt" / direction)
        models[direction] = {"name": model["name"], "sealed": model["sealed"]}
    clips(assets)
    for path in variant["notices"]:
        shutil.copyfile(variants.inside(root, path), assets / "notices" / Path(path).name)
    shutil.copyfile(root / "bench/native/NOTICE.txt", assets / "notices/TinyASR-NOTICE.txt")
    (assets / "build.json").write_text(json.dumps({"commit": commit, "models": models, "clips": PACK}, ensure_ascii=False,
                                                  sort_keys=True, indent=1) + "\n", encoding="utf-8")

    files = {p.relative_to(OUT).as_posix().replace("jniLibs/", "lib/", 1): p for p in OUT.rglob("*") if p.is_file()}
    module = tinyasr(root)
    need(not files.keys() & module.keys(), "a file comes from two places")
    files |= module
    lines = [f"{name}\t{path.stat().st_size}\t{sha(path)}\n" for name, path in sorted(files.items())]
    (OUT / "contents.tsv").write_text("".join(lines), encoding="utf-8")
    print(f"{len(lines)} files, {sum(int(x.split(chr(9))[1]) for x in lines)} bytes")


if __name__ == "__main__":
    try:
        main(*sys.argv[1:])
    except (variants.Bad, OSError, KeyError, ValueError) as error:
        raise SystemExit(f"stage: {type(error).__name__} {error}")
