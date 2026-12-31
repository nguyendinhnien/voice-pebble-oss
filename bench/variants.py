"""Reads bench/variants.json. The Gradle build, staging and the APK check all take package and contents from here."""
import hashlib
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DIRECTIONS = ("vi-en", "en-vi")
ENGINES = ("fake", "marian", "ct2")


class Bad(Exception):
    pass


def need(condition, reason):
    if not condition:
        raise Bad(reason)


def sha(path):
    digest = hashlib.sha256()
    with open(path, "rb") as file:
        for block in iter(lambda: file.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def inside(root, path):
    need(isinstance(path, str) and not path.startswith("/") and ".." not in Path(path).parts, f"path {path!r}")
    return root / path


def parse(text):
    config = json.loads(text)
    base = config["base"]
    need(re.fullmatch(r"vn\.voicepebble\.bench\.v02b2", base), "base package")
    seen = set()
    for v in config["variants"]:
        name = v["id"]
        need(re.fullmatch(r"[a-z][a-z0-9]{0,11}", name), f"id {name!r}")
        need(name not in seen, f"id {name} twice")
        seen.add(name)
        need(v["engine"] in ENGINES, f"{name}: engine")
        need(isinstance(v["required"], bool) and isinstance(v["ci"], bool), f"{name}: flags")
        need(v["label"].strip() and len(v["label"]) <= 30, f"{name}: label")
        v["package"] = f"{base}.{name}"
        v["real"] = v["engine"] != "fake"
        if v["real"]:
            need(set(v["models"]) == set(DIRECTIONS), f"{name}: needs both directions")
            need(v["notices"], f"{name}: no notice")
            inside(ROOT, v["library"])
            inside(ROOT, v["build"])
        else:
            need(not v["models"] and "library" not in v and not v["ci"], f"{name}: a fake holds no model and is not for CI")
        for model in v["models"].values():
            inside(ROOT, model["folder"])
            need(model["sealed"] is None or re.fullmatch(r"[0-9a-f]{64}", model["sealed"]), f"{name}: sealed")
            need((model["sealed"] is None) == (model["name"] is None), f"{name}: name and sealed belong together")
    labels = [v["label"] for v in config["variants"]]
    need(len(set(labels)) == len(labels), "label twice")
    return config["variants"]


def load(root=ROOT):
    return parse((root / "bench/variants.json").read_text(encoding="utf-8"))


def ready(found):
    """What is still open before a run on the hosted runner makes sense."""
    chosen = [v for v in found if v["ci"]]
    missing = [f"{v['id']} {direction}" for v in chosen for direction, model in v["models"].items() if model["sealed"] is None]
    return (["no variant for CI"] if not chosen else []) + (["no required variant"] if chosen and not any(v["required"] for v in chosen) else []) + \
        [f"model not decided: {m}" for m in missing]


def pick(name, root=ROOT):
    for v in load(root):
        if v["id"] == name:
            return v
    raise Bad(f"no variant {name}")


def sealed_files(folder, expected):
    """Files of one model folder, after checking the seal, every hash and that nothing else lies there."""
    listing = folder / "files.sha256"
    need(listing.is_file(), f"missing {listing}")
    need(expected is not None, f"{folder}: model not decided in variants.json")
    need(sha(listing) == expected, f"{folder}: other files.sha256 than in variants.json")
    result = {"files.sha256": expected}
    for line in listing.read_text().splitlines():
        match = re.fullmatch(r"([0-9a-f]{64})  ([\w.-]+)", line)
        need(match, f"{folder}: bad line in files.sha256")
        digest, name = match.groups()
        need((folder / name).is_file() and sha(folder / name) == digest, f"{folder / name}: wrong or missing")
        result[name] = digest
    found = {p.name for p in folder.iterdir()}
    need(found == set(result), f"{folder}: unexpected {sorted(found ^ set(result))}")
    return result


if __name__ == "__main__":
    # variants.py ready            stops with a list when a model is not decided
    # variants.py ci               id, required, build script and engine of each APK to package, one per line
    import sys
    try:
        everything = load()
    except (Bad, KeyError, ValueError) as error:
        raise SystemExit(f"variants.json: {error}")
    if sys.argv[1:] == ["ready"]:
        if ready(everything):
            raise SystemExit("\n".join(ready(everything)))
        print("every model is decided")
    elif sys.argv[1:] == ["ci"]:
        for v in everything:
            if v["ci"]:
                print(v["id"], "required" if v["required"] else "optional", v["build"], v["engine"], sep="\t")
    else:
        raise SystemExit("usage: variants.py ready | ci")
