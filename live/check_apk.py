"""Offline checks of the one APK with live translation. Reads only.

python3 -I live/check_apk.py APK BUILD_TOOLS COMMIT CERT_SHA256
"""
import csv
import hashlib
import json
import re
import struct
import subprocess
import sys
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "bench"))
import elf
import variants
from check_apk import elements, run
from variants import need

PACKAGE, LABEL = "vn.voicepebble.notebook.live01", "Voice Pebble 0.2 thử"
VERSION = ("1", "0.2.0-live01")
OWN = PACKAGE + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" # AndroidX makes it, only this app can hold it.
MICROPHONE = "android.permission.RECORD_AUDIO"
SYSTEM = ("libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so")
JNI = {"libvp_asr.so": "Java_vn_voicepebble_tinyasr_", "libvpbench.so": "Java_vn_voicepebble_bench_Asr_", "libvpmt.so": "Java_vn_voicepebble_mt_"}
ANDROIDX = "lib/arm64-v8a/libandroidx.graphics.path.so" # From Compose, as in v0.1.
NOTEBOOK = ("vn.voicepebble.notebook", "vn.voicepebble.notebook.qa03") # v0.1 and its version for QA. The measuring apps are in variants.json.
# The recognizers as they were measured: these bytes are in the APK of A 02 (run 52890737908), packed and unpacked, under the second name.
RECOGNIZERS = {
    "assets/tinyasr/vi.tzf.gz": ("assets/asr/vi.tzf.z", "57435cb0ccc03aabd571b15fe550dcb5474f7abc75d4e7f541aaa7d5cf6d25fe", "6c4f2ad58ad6444bae8c636c98d0ed6ef8305f266bac5769d948dcb366ade31f"),
    "assets/tinyasr/silero_vad.onnx.gz": ("assets/asr/silero_vad.onnx.z", "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13", "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"),
    "assets/asr/en-ru-uk.tzf.z": ("assets/asr/en-ru-uk.tzf.z", "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53", "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"),
}
DIRECTIONS = {"vi-en": "ebb65e0f8f1c3d934dbbc85f7a371b21d5ecac0997d6ee6b33cfdd4c11274512", "en-vi": "c4548f31138b64d4d161a91ae1d34405dd0447ee99237b2d69f69de5dd09d8d0"}
PACK = "91c63fafd94c6727c63a2beb786b60b4da417438415db80bc56c30b6257112f9"
CREDITS = "40ea184aee3ea3cf845d817d6ed816ff9c553c0eda3486e88ec56da54e2afb3b"
NOTICES = {
    "assets/notices": ("Audio.txt", "MT-NOTICE.txt", "TinyASR-NOTICE.txt"),
    "assets/tinyasr": ("NOTICE.txt",),
    "assets/tinyasr/licenses": ("Android-sysroot.txt", "TinyASR-Apache-2.0.txt", "Model-Apache-2.0.txt", "Silero-MIT.txt", "Rust-MIT.txt", "Rust-compiler-builtins.txt"),
}
# What the build adds to the staged files. Anything else has no place in the APK.
BUILT = re.compile(r"classes\d*\.dex|AndroidManifest\.xml|resources\.arsc|res/[\w./-]+|META-INF/[\w./-]+|kotlin/[\w./-]+\.kotlin_builtins|DebugProbesKt\.bin"
                   r"|kotlin-tooling-metadata\.json|assets/dexopt/baseline\.profm?")
YES, NO = ("true", "0xffffffff"), ("false", "0x0")


def manifest(tree):
    """The microphone and nothing else, no way in but the launcher, nothing shared with another app."""
    tags = elements(tree)
    def only(tag):
        found = [a for _, name, a in tags if name == tag]
        need(len(found) == 1, f"{len(found)} of {tag}")
        return found[0]
    root = tags[0]
    need(root[1] == "manifest" and root[2].get("package") == PACKAGE, "package")
    need((root[2].get("versionCode"), root[2].get("versionName")) == VERSION, "version")
    need("sharedUserId" not in root[2], "shared user id")
    need(PACKAGE not in {*NOTEBOOK, *(v["package"] for v in variants.load())}, "the package of another app")
    names = {tag for _, tag, _ in tags}
    known = {"manifest", "uses-sdk", "uses-feature", "uses-permission", "permission", "application", "activity", "intent-filter", "action", "category",
             "provider", "receiver", "meta-data", "profileable"}
    need(names <= known, f"unexpected elements {sorted(names - known)}")
    asked = sorted(a.get("name") for _, tag, a in tags if tag == "uses-permission")
    need(asked == sorted([MICROPHONE, OWN]), f"permissions {asked}")
    own = only("permission")
    need(own.get("name") == OWN and own.get("protectionLevel") in ("2", "0x2", "0x00000002", "signature"), "own permission")
    need(only("uses-feature").get("required") in NO, "the microphone is required")
    sdk = only("uses-sdk")
    need((sdk.get("minSdkVersion"), sdk.get("targetSdkVersion")) == ("26", "35"), "SDK")
    app, activity, provider, receiver = map(only, ("application", "activity", "provider", "receiver"))
    need(app.get("label") == LABEL and activity.get("label") == LABEL, "label")
    need(app.get("debuggable", "false") in NO, "debuggable")
    for flag in ("allowBackup", "fullBackupContent", "usesCleartextTraffic"):
        need(app.get(flag) in NO, flag)
    need("dataExtractionRules" in app, "data extraction rules")
    need(activity.get("name") == "vn.voicepebble.notebook.MainActivity" and activity.get("exported") in YES, "launcher")
    # One icon and one way in: MAIN and LAUNCHER stand once each, and in the one activity.
    starts = [a.get("name") for _, tag, a in tags if tag in ("action", "category") and a.get("name", "").startswith("android.intent.")]
    need(starts == ["android.intent.action.MAIN", "android.intent.category.LAUNCHER"], f"ways in: {starts}")
    need(provider.get("name") == "androidx.startup.InitializationProvider" and provider.get("exported") in NO
         and provider.get("authorities") == PACKAGE + ".androidx-startup", "provider")
    need(receiver.get("name") == "androidx.profileinstaller.ProfileInstallReceiver" and receiver.get("permission") == "android.permission.DUMP", "receiver")
    return asked


def test_classes(root=ROOT):
    """The names of all classes that only tests have, as they would stand in the code. The rows of v0.1 for the migration are written in them."""
    result = set()
    for path in [p for base in ("app", "bench/core") for p in sorted((root / base / "src/test").rglob("*.kt"))]:
        text = path.read_text(encoding="utf-8")
        package = re.search(r"^package ([\w.]+)", text, re.M).group(1).replace(".", "/")
        result |= {f"L{package}/{name};" for name in re.findall(r"^(?:(?:internal|private|open|abstract|data) )*(?:class|object|interface) (\w+)", text, re.M)}
        result.add(f"L{package}/{path.stem}Kt;")
    return result


def recognizers(package):
    for name, (_, packed, unpacked) in RECOGNIZERS.items():
        data = package.read(name)
        need(hashlib.sha256(data).hexdigest() == packed, f"{name} is not the measured one")
        need(hashlib.sha256(zlib.decompress(data, wbits=31)).hexdigest() == unpacked, f"{name} unpacks to something else than the measured one")
        print("recognizer", name, packed, "unpacked", unpacked)


def recordings(package):
    """The table is the one that was checked, and every recording is the one in the table."""
    names = {n for n in package.namelist() if n.startswith("assets/clips/")}
    table, credits = package.read("assets/clips/pack.tsv"), package.read("assets/notices/Audio.txt")
    need(hashlib.sha256(table).hexdigest() == PACK, "other table of recordings")
    need(hashlib.sha256(credits).hexdigest() == CREDITS, "other attribution")
    rows = list(csv.DictReader(table.decode().splitlines()[1:], delimiter="\t", quoting=csv.QUOTE_NONE))
    need(len(rows) == 20 and names == {"assets/clips/pack.tsv"} | {f"assets/clips/{r['file']}" for r in rows}, "other recordings than in the table")
    for row in rows:
        data = package.read(f"assets/clips/{row['file']}")
        need((str(len(data)), hashlib.sha256(data).hexdigest()) == (row["bytes"], row["sha256"]), f"recording {row['key']}")
        need(row["license"] and f"\n{row['key']}: " in credits.decode(), f"{row['key']} without licence or attribution")
    licences = sorted(r["license"] for r in rows)
    print("recordings", len(rows), "as in", PACK, ", ".join(f"{licences.count(x)} {x}" for x in sorted(set(licences))))


def contents(package, listing, commit, variant):
    names = package.namelist()
    need(len(names) == len(set(names)), "an entry is there twice")
    expected = {}
    for line in listing.splitlines():
        name, size, digest = line.split("\t")
        expected[name] = (int(size), digest)
    found = {n for n in names if n.startswith(("assets/", "lib/")) and not re.fullmatch(r"assets/dexopt/baseline\.profm?", n)}
    need(ANDROIDX in found, ANDROIDX)
    need(found - {ANDROIDX} == set(expected), f"other files than staged: {sorted((found - {ANDROIDX}) ^ set(expected))[:5]}")
    strange = [n for n in names if n not in found and not BUILT.fullmatch(n)]
    need(not strange, f"unexpected {strange[:5]}")
    for name, (size, digest) in sorted(expected.items()):
        data = package.read(name)
        need(len(data) == size and hashlib.sha256(data).hexdigest() == digest, f"{name} differs from the staged file")
        if name.startswith("lib/"):
            place, library = name.rsplit("/", 1)
            need(place == "lib/arm64-v8a" and library in JNI, f"library {name}")
            print("library", name, digest, elf.check(data, JNI[library], SYSTEM))
        elif name.endswith((".gz", ".z", ".bin", ".spm", ".pcm")):
            need(package.getinfo(name).compress_type == zipfile.ZIP_STORED, f"{name} is compressed")
    need({n.rsplit("/", 1)[1] for n in expected if n.startswith("lib/")} == set(JNI), "libraries")
    # The licence file of mt names origin, licence and hash of what it brought. It was written by hand, not by the stage script.
    with open(ROOT / "mt/package.tsv", encoding="utf-8", newline="") as file:
        for row in csv.DictReader(file, delimiter="\t", quoting=csv.QUOTE_NONE):
            need(len(row["sha256"]) != 64 or row["path"] not in expected or expected[row["path"]][1] == row["sha256"], f"{row['path']} is not what its licence was checked for")
            need(row["path"] in expected or not row["path"].startswith(("assets/mt/", "assets/clips/")), f"missing {row['path']}")
    need({d: m["sealed"] for d, m in variant["models"].items()} == DIRECTIONS, "other directions than the measured ones")
    for direction, model in variant["models"].items():
        need(expected[f"assets/mt/{direction}/files.sha256"][1] == model["sealed"], f"model {direction}")
        # The seal lists the files of the direction with their hashes, so these are the measured ones too.
        for line in package.read(f"assets/mt/{direction}/files.sha256").decode().splitlines():
            digest, name = line.split()
            need(expected[f"assets/mt/{direction}/{name}"][1] == digest, f"model {direction} {name}")
        print("model", direction, model["name"], model["sealed"])
    recognizers(package)
    recordings(package)
    need(json.loads(package.read("assets/build.json"))["commit"] == commit, "build.json")
    for folder, files in NOTICES.items():
        for name in files:
            need(f"{folder}/{name}" in expected and expected[f"{folder}/{name}"][0] > 200, f"missing {folder}/{name}")
    for path in variant["notices"]:
        need(f"assets/notices/{Path(path).name}" in expected, f"missing {path}")
    print("notices", sum(len(f) for f in NOTICES.values()), "files")
    # Data of tests: no database, and none of the classes that make one.
    need(not [n for n in names if re.search(r"(fixture|\.(db|sqlite|wav|jks|keystore)$)", n, re.I)], "fixture or key")
    dex = b"".join(package.read(n) for n in names if n.endswith(".dex"))
    # A build that renames classes would make the search below find nothing, whatever is in it.
    need(b"Lvn/voicepebble/notebook/Live;" in dex and b"Lvn/voicepebble/bench/core/Interpreter;" in dex, "the classes of the app under their own names")
    own = test_classes()
    need({"Lvn/voicepebble/notebook/World;", "Lvn/voicepebble/bench/core/SchemaTest;"} <= own, "the tests with the data of v0.1 were not found")
    for word in sorted(own | {"Lorg/sqlite/", "Lorg/junit/", "Lvn/voicepebble/tinyasr/spike/"}):
        need(word.encode() not in dex, f"test code {word}")
    print("test code absent,", len(own), "classes looked for")
    # AndroidX itself names java.net.Socket. What opens a connection by address is looked for.
    for word in (b"java/net/HttpURLConnection", b"java/net/URLConnection", b"android/net/http", b"Lokhttp3/", b"android/media/MediaPlayer", b"android/media/AudioTrack"):
        need(word not in dex, f"code refers to {word.decode()}")


def pixels(data):
    """Width, height and RGBA of a PNG with 8 bits a channel. What nobody sees, the colour of a clear pixel, is left out."""
    need(data[:8] == b"\x89PNG\r\n\x1a\n", "no PNG")
    chunks, at = {}, 8
    while at < len(data):
        size, kind = struct.unpack(">I4s", data[at:at + 8])
        chunks[kind] = chunks.get(kind, b"") + data[at + 8:at + 8 + size]
        at += 12 + size
    width, height, depth, colour, _, _, interlaced = struct.unpack(">IIBBBBB", chunks[b"IHDR"])
    need(depth == 8 and not interlaced and colour in (0, 2, 3, 4, 6), f"PNG of another form: {depth} {colour} {interlaced}")
    step = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[colour]
    raw, above, rows = zlib.decompress(chunks[b"IDAT"]), bytes(width * step), []
    need(len(raw) == height * (width * step + 1), "PNG size")
    for y in range(height):
        start = y * (width * step + 1)
        how, row = raw[start], bytearray(raw[start + 1:start + 1 + width * step])
        need(how < 5, "PNG filter")
        for x in range(len(row) if how else 0):
            left, up, corner = (row[x - step] if x >= step else 0), above[x], (above[x - step] if x >= step else 0)
            guess = left + up - corner
            nearest = min((abs(guess - left), 0, left), (abs(guess - up), 1, up), (abs(guess - corner), 2, corner))[2]
            row[x] = (row[x] + (0, left, up, (left + up) // 2, nearest)[how]) & 255
        rows.append(bytes(row))
        above = row
    clear, palette = chunks.get(b"tRNS", b""), chunks.get(b"PLTE", b"")
    if colour == 3:
        colours = [palette[3 * i:3 * i + 3] + (clear[i:i + 1] or b"\xff") for i in range(len(palette) // 3)]
    else:
        need(not clear, "a PNG with one clear colour")
    def shown(p):
        rgba = colours[p[0]] if colour == 3 else p * 3 + b"\xff" if colour == 0 else p + b"\xff" if colour == 2 else p[:1] * 3 + p[1:] if colour == 4 else p
        return rgba if rgba[3] else bytes(4)
    return width, height, b"".join(shown(row[x:x + step]) for row in rows for x in range(0, len(row), step))


def icon(package, table, approved):
    """The layers of the icon are the approved pictures. A build like a release gives resources short names and packs a PNG anew without
    a loss, so the table of the APK says where a layer is, and its pixels are compared."""
    for layer in ("background", "foreground", "monochrome"):
        entry = re.search(rf"^ *resource 0x[0-9a-f]+ drawable/pebble_{layer}\n((?: +\([^)]*\) .*\n)+)", table, re.M)
        files = re.findall(r"^ +\(([^)]*)\) \(file\) (\S+) type=PNG$", entry.group(1), re.M) if entry else []
        need([density for density, _ in files] == ["xxxhdpi"] and len(entry.group(1).splitlines()) == 1, f"icon layer {layer}: {files}")
        data, wanted = package.read(files[0][1]), (approved / f"pebble_{layer}.png").read_bytes()
        need(data == wanted or pixels(data) == pixels(wanted), f"icon layer {layer} is not the approved picture")
        print("icon", layer, files[0][1], "same bytes" if data == wanted else "same pixels, packed anew", hashlib.sha256(data).hexdigest())


def main(apk, tools, commit, cert):
    apk, tools = Path(apk), Path(tools)
    data = apk.read_bytes()
    print("apk", hashlib.sha256(data).hexdigest(), len(data), "bytes")
    cert = cert.replace(":", "").lower()
    need(re.fullmatch(r"[0-9a-f]{64}", cert), "certificate")
    signature = run(tools / "apksigner", "verify", "--verbose", "--print-certs", apk)
    need("Verified using v2 scheme (APK Signature Scheme v2): true" in signature and "Number of signers: 1" in signature, "signature")
    need(f"Signer #1 certificate SHA-256 digest: {cert}" in signature, "other signer")
    print("signer", cert, "(debug key made for this one run)")
    run(tools / "zipalign", "-c", "-P", "16", "4", apk)
    badging = run(tools / "aapt", "dump", "badging", apk)
    need("native-code: 'arm64-v8a'" in badging, "ABI")
    need("INTERNET" not in badging, "network")
    starts = [x for x in badging.splitlines() if x.startswith("launchable-activity:")]
    need(len(starts) == 1 and f"label='{LABEL}'" in starts[0], f"{len(starts)} icons")
    print("package", PACKAGE, "version", *VERSION, "label", LABEL)
    print("permissions", *manifest(run(tools / "aapt2", "dump", "xmltree", apk, "--file", "AndroidManifest.xml")))
    print("abi arm64-v8a, 16 KiB pages and zip alignment checked")
    with zipfile.ZipFile(apk) as package:
        contents(package, (ROOT / "app/stage/contents.tsv").read_text(), commit, variants.pick("a"))
        icon(package, run(tools / "aapt2", "dump", "resources", apk), ROOT / "app/src/main/res/drawable-xxxhdpi")
    print("all checks passed")


if __name__ == "__main__":
    try:
        main(*sys.argv[1:])
    except (variants.Bad, elf.Bad, subprocess.CalledProcessError, KeyError, OSError, StopIteration) as error:
        raise SystemExit(f"check_apk: {type(error).__name__} {error}")
