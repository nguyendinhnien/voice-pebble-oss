"""Offline checks of one packaged APK of the bench. Reads only.

python3 -I bench/check_apk.py APK BUILD_TOOLS VARIANT COMMIT CERT_SHA256
python3 -I bench/check_apk.py --files APK      every file with size, SHA256, licence and the notice that covers it

Every asset and library must be on the list that stage.py wrote, byte for byte, and nothing else may be there.
"""
import csv
import hashlib
import json
import re
import subprocess
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import elf
import stage
import variants
from variants import ROOT, need

VERSION = ("2", "0.2.0-bench02")
MAIN, TRIAL, CHECK = (f"vn.voicepebble.bench.{name}Activity" for name in ("Main", "Trial", "Check"))
SYSTEM = ("libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so")
JNI = {"libvpbench.so": "Java_vn_voicepebble_bench_Asr_", "libvpmt.so": "Java_vn_voicepebble_mt_"}
OWN, KOTLIN = "của dự án", "Apache-2.0"
# What the build itself adds. Everything else in the APK is staged and has a row in mt/package.tsv.
BUILT = [(re.compile(pattern), licence, notice) for pattern, licence, notice in (
    (r"classes\d*\.dex", f"{OWN}; Kotlin stdlib 2.1.20 và JetBrains annotations 13.0: {KOTLIN}", "TinyASR-NOTICE.txt"),
    (r"kotlin/[\w./-]+\.kotlin_builtins|META-INF/kotlin-[\w./-]+\.kotlin_module|kotlin-tooling-metadata\.json", KOTLIN, "TinyASR-NOTICE.txt"),
    (r"resources\.arsc|AndroidManifest\.xml|res/[\w./-]+\.xml", OWN, "không cần"),
    # Module names of the own code, versions of the build tools, the commit. No code.
    (r"META-INF/[\w./-]+", f"{OWN}, do Android Gradle Plugin sinh", "không cần"),
    # Only if some library brings a start-up profile. Names of classes, no code.
    (r"assets/dexopt/baseline\.profm?", f"{OWN}, do Android Gradle Plugin sinh", "không cần"),
)]


def run(*command):
    return subprocess.check_output([str(c) for c in command], text=True)


def built(name):
    return next(((licence, notice) for pattern, licence, notice in BUILT if pattern.fullmatch(name)), None)


def files(package):
    """Every file of the APK. One without a known licence is an error."""
    with open(ROOT / "mt/package.tsv", encoding="utf-8", newline="") as source:
        listed = {r["path"]: r for r in csv.DictReader(source, delimiter="\t", quoting=csv.QUOTE_NONE)}
    rows, unknown = [], []
    for info in package.infolist():
        row = listed.get(info.filename)
        known = (row["licence"], row["notice"]) if row else built(info.filename)
        if known is None:
            unknown.append(info.filename)
            continue
        rows.append((info.filename, str(info.file_size), hashlib.sha256(package.read(info.filename)).hexdigest(), *known))
    need(not unknown, f"no licence known for {unknown[:5]}")
    return rows


def elements(tree):
    """aapt2 xmltree as (depth, tag, attributes). Values keep only what is compared."""
    result = []
    for line in tree.splitlines():
        depth = len(line) - len(line.lstrip())
        tag = re.match(r"E: ([\w-]+)", line.strip())
        if tag:
            result.append((depth, tag.group(1), {}))
            continue
        attribute = re.match(r"A: (?:[^\s=(]*:)?([\w-]+)(?:\(0x[0-9a-f]+\))?=(\"[^\"]*\"|\S+)", line.strip())
        if attribute and result:
            result[-1][2][attribute.group(1)] = attribute.group(2).strip('"')
    return result


def manifest(tree, variant):
    """No permission of any kind, no way in but the launcher, nothing shared with another app."""
    tags = elements(tree)
    names = [tag for _, tag, _ in tags]
    root = tags[0]
    need(root[1] == "manifest" and root[2].get("package") == variant["package"], "package")
    need((root[2].get("versionCode"), root[2].get("versionName")) == VERSION, "version")
    need("sharedUserId" not in root[2], "shared user id")
    for tag in names:
        need("permission" not in tag, f"permission element {tag}")
    known = {"manifest", "uses-sdk", "application", "profileable", "activity", "intent-filter", "action", "category"}
    need(set(names) <= known, f"unexpected elements {sorted(set(names) - known)}")
    sdk = next(a for _, tag, a in tags if tag == "uses-sdk")
    need((sdk.get("minSdkVersion"), sdk.get("targetSdkVersion")) == ("29", "35"), "SDK")
    app = next(a for _, tag, a in tags if tag == "application")
    need(app.get("label") == variant["label"], "label")
    need(app.get("debuggable", "false") in ("false", "0x0"), "debuggable")
    for flag in ("allowBackup", "fullBackupContent", "usesCleartextTraffic"):
        need(app.get(flag) in ("false", "0x0"), flag)
    need("dataExtractionRules" in app, "data extraction rules")
    activities = {a["name"]: a for _, tag, a in tags if tag == "activity"}
    need(set(activities) == {MAIN, TRIAL, CHECK}, f"activities {sorted(activities)}")
    need(activities[MAIN].get("exported") in ("true", "0xffffffff"), "launcher not exported")
    for name, process in ((TRIAL, ":trial"), (CHECK, ":check")):
        need(activities[name].get("exported") in ("false", "0x0"), f"{process[1:]} exported")
        need(activities[name].get("process") == process, f"{process[1:]} process")
    return app


def contents(package, variant, listing, commit):
    """The files in the APK against the staged list."""
    names = package.namelist()
    need(len(names) == len(set(names)), "an entry is there twice")
    expected = {}
    for line in listing.splitlines():
        name, size, digest = line.split("\t")
        expected[name] = (int(size), digest)
    found = {n for n in names if n.startswith(("assets/", "lib/")) and not built(n)}
    need(found == set(expected), f"other files than staged: {sorted(found ^ set(expected))[:5]}")
    strange = [n for n in names if n not in found and not built(n)]
    need(not strange, f"unexpected {strange[:5]}")
    for name, (size, digest) in sorted(expected.items()):
        data = package.read(name)
        need(len(data) == size and hashlib.sha256(data).hexdigest() == digest, f"{name} differs from the staged file")
        if name.startswith("lib/"):
            place, library = name.rsplit("/", 1)
            need(place == "lib/arm64-v8a" and library in JNI, f"library {name}")
            print("library", name, digest, elf.check(data, JNI[library], SYSTEM))
        elif name.endswith((".z", ".bin", ".spm", ".pcm")):
            need(package.getinfo(name).compress_type == zipfile.ZIP_STORED, f"{name} is compressed")
        if name.startswith("assets/asr/"):
            print("recognizer", name, len(data), "bytes,", stage.unpacked(name.rsplit("/", 1)[1], data), "unpacked")
    need({n.rsplit("/", 1)[1] for n in found if n.startswith("lib/")} == ({"libvpbench.so", "libvpmt.so"} if variant["real"] else {"libvpbench.so"}), "libraries")
    build = json.loads(package.read("assets/build.json"))
    need((build["commit"], build["variant"], build["engine"], build["real"]) == (commit, variant["id"], variant["engine"], variant["real"]), "build.json")
    need({n for n in found if n.startswith("assets/asr/")} == {f"assets/asr/{n}" for n in stage.UNPACKED}, "recognizer files")
    notices = {n.rsplit("/", 1)[1] for n in names if n.startswith("assets/notices/")}
    wanted = {"TinyASR-NOTICE.txt", "Android-sysroot.txt", "Audio.txt", "TinyASR-Apache-2.0.txt", "Model-Apache-2.0.txt", "Silero-MIT.txt", "Rust-MIT.txt", "Rust-compiler-builtins.txt"}
    wanted |= {Path(n).name for n in variant["notices"]}
    need(wanted <= notices, f"missing notices {sorted(wanted - notices)}")
    for direction, model in variant["models"].items():
        need(expected[f"assets/mt/{direction}/files.sha256"][1] == model["sealed"], f"model {direction}")
    clips = [n for n in names if n.startswith("assets/clips/audio/")]
    credits = package.read("assets/notices/Audio.txt").decode()
    need(clips and all(f"\n{Path(n).stem}: " in credits for n in clips), "a recording without attribution")
    dex = b"".join(package.read(n) for n in names if n.endswith(".dex"))
    # kotlin-stdlib itself names java.net.URL, so only what opens a connection or a microphone is looked for.
    for word in (b"android/media/AudioRecord", b"android/media/MediaRecorder", b"java/net/HttpURLConnection", b"java/net/Socket", b"android/net/http"):
        need(word not in dex, f"code refers to {word.decode()}")
    return build


def main(apk, tools, name, commit, cert):
    apk, tools = Path(apk), Path(tools)
    variant = variants.pick(name)
    data = apk.read_bytes()
    print("apk", hashlib.sha256(data).hexdigest(), len(data), "bytes")
    print("package", variant["package"], "version", *VERSION, "label", variant["label"])
    cert = cert.replace(":", "").lower()
    need(re.fullmatch(r"[0-9a-f]{64}", cert), "certificate")
    signature = run(tools / "apksigner", "verify", "--verbose", "--print-certs", apk)
    need("Verified using v2 scheme (APK Signature Scheme v2): true" in signature and "Number of signers: 1" in signature, "signature")
    need(f"Signer #1 certificate SHA-256 digest: {cert}" in signature, "other signer")
    print("signer", cert, "(debug key made for this one run)")
    run(tools / "zipalign", "-c", "-P", "16", "4", apk)
    badging = run(tools / "aapt", "dump", "badging", apk)
    need("uses-permission" not in badging, "permission in badging")
    need("native-code: 'arm64-v8a'" in badging, "ABI")
    manifest(run(tools / "aapt2", "dump", "xmltree", apk, "--file", "AndroidManifest.xml"), variant)
    print("permissions: none")
    print("abi arm64-v8a, 16 KiB pages and zip alignment checked")
    with zipfile.ZipFile(apk) as package:
        build = contents(package, variant, (ROOT / f"bench/app/stage/{name}/contents.tsv").read_text(), commit)
    print("build", json.dumps(build, ensure_ascii=False, sort_keys=True))
    print("all checks passed")


if __name__ == "__main__":
    try:
        if sys.argv[1:2] == ["--files"]:
            with zipfile.ZipFile(sys.argv[2]) as opened:
                print("path", "bytes", "sha256", "licence", "notice", sep="\t")
                print(*("\t".join(row) for row in files(opened)), sep="\n")
        else:
            main(*sys.argv[1:])
    except (variants.Bad, elf.Bad, subprocess.CalledProcessError, KeyError, OSError, StopIteration) as error:
        raise SystemExit(f"check_apk: {type(error).__name__} {error}")
