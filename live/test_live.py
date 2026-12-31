"""Tests of the checks of the APK, without an APK: python3 -I live/test_live.py. The manifest has the form aapt2 prints for the APK of v0.1."""
import gzip
import hashlib
import importlib.util
import io
import json
import struct
import sys
import tempfile
import unittest
import zipfile
import zlib
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


check = load("live_check", ROOT / "live/check_apk.py")
stage = load("live_stage", ROOT / "live/stage.py")
from variants import Bad

A = "A: http://schemas.android.com/apk/res/android:"


def tree(extra="", permission=check.MICROPHONE, **change):
    v = {"package": check.PACKAGE, "version": "0.2.0-live01", "label": check.LABEL, "debuggable": "false", "exported": "true", "backup": "false", "own": check.OWN,
         "category": "android.intent.category.LAUNCHER", "more": ""} | change
    return f'''N: android=http://schemas.android.com/apk/res/android (line=2)
  E: manifest (line=2)
    {A}versionCode(0x0101021b)=1
    {A}versionName(0x0101021c)="{v['version']}" (Raw: "{v['version']}")
    A: package="{v['package']}" (Raw: "{v['package']}")
      E: uses-sdk (line=7)
        {A}minSdkVersion(0x0101020c)=26
        {A}targetSdkVersion(0x01010270)=35
      E: uses-permission (line=11)
        {A}name(0x01010003)="{permission}" (Raw: "{permission}")
      E: uses-feature (line=13)
        {A}name(0x01010003)="android.hardware.microphone" (Raw: "android.hardware.microphone")
        {A}required(0x0101028e)=false
      E: permission (line=17)
        {A}name(0x01010003)="{v['own']}" (Raw: "{v['own']}")
        {A}protectionLevel(0x01010009)=0x00000002
      E: uses-permission (line=21)
        {A}name(0x01010003)="{check.OWN}" (Raw: "{check.OWN}")
{extra}      E: application (line=23)
        {A}label(0x01010001)="{v['label']}" (Raw: "{v['label']}")
        {A}debuggable(0x0101000f)={v['debuggable']}
        {A}allowBackup(0x01010280)={v['backup']}
        {A}fullBackupContent(0x010104eb)=false
        {A}usesCleartextTraffic(0x010104ec)=false
        {A}dataExtractionRules(0x0101063e)=@0x7f0c0000
          E: activity (line=36)
            {A}label(0x01010001)="{v['label']}" (Raw: "{v['label']}")
            {A}name(0x01010003)="vn.voicepebble.notebook.MainActivity" (Raw: "vn.voicepebble.notebook.MainActivity")
            {A}exported(0x01010010)={v['exported']}
              E: intent-filter (line=41)
                  E: action (line=42)
                    {A}name(0x01010003)="android.intent.action.MAIN" (Raw: "android.intent.action.MAIN")
                  E: category (line=44)
                    {A}name(0x01010003)="{v['category']}" (Raw: "{v['category']}")
{v['more']}          E: provider (line=48)
            {A}name(0x01010003)="androidx.startup.InitializationProvider" (Raw: "x")
            {A}exported(0x01010010)=false
            {A}authorities(0x01010018)="{check.PACKAGE}.androidx-startup" (Raw: "x")
          E: receiver (line=63)
            {A}name(0x01010003)="androidx.profileinstaller.ProfileInstallReceiver" (Raw: "x")
            {A}permission(0x01010006)="android.permission.DUMP" (Raw: "x")
            {A}exported(0x01010010)=true
'''


class Manifest(unittest.TestCase):
    def test_as_it_should_be(self):
        self.assertEqual(check.manifest(tree()), sorted([check.MICROPHONE, check.OWN]))

    def test_anything_else_is_refused(self):
        network = f'      E: uses-permission (line=22)\n        {A}name(0x01010003)="android.permission.INTERNET" (Raw: "x")\n'
        again = f'              E: intent-filter (line=45)\n                  E: category (line=46)\n                    {A}name(0x01010003)="android.intent.category.LAUNCHER" (Raw: "x")\n'
        service = "          E: service (line=70)\n"
        for name, text in {"network": tree(network), "service": tree(service), "other permission": tree(permission="android.permission.CAMERA"),
                           "v0.1": tree(package="vn.voicepebble.notebook.qa03"), "version": tree(version="0.1.0"), "label": tree(label="Voice Pebble"),
                           "debug": tree(debuggable="true"), "backup": tree(backup="true"), "launcher": tree(exported="false"), "no icon": tree(category="android.intent.category.DEFAULT"),
                           "two icons": tree(more=again), "state of the network": tree(network.replace("INTERNET", "ACCESS_NETWORK_STATE")), "bench": tree(package="vn.voicepebble.bench.a"), "own": tree(own="x")}.items():
            with self.subTest(name), self.assertRaises(Bad):
                check.manifest(text)


def digest(data):
    return hashlib.sha256(data).hexdigest()


class Contents(unittest.TestCase):
    """A small APK with the real recordings. The recognizers, directions and libraries are made up, and so are their pins."""
    @classmethod
    def setUpClass(cls):
        with tempfile.TemporaryDirectory() as folder:
            assets = Path(folder)
            (assets / "notices").mkdir()
            stage.clips(assets)
            cls.good = {f"assets/{p.relative_to(assets).as_posix()}": p.read_bytes() for p in assets.rglob("*") if p.is_file()}
        cls.pins = {}
        for name, (old, _, _) in check.RECOGNIZERS.items():
            raw = name.encode() * 50
            cls.good[name] = gzip.compress(raw, mtime=0)
            cls.pins[name] = (old, digest(cls.good[name]), digest(raw))
        cls.directions = {}
        for way in check.DIRECTIONS:
            cls.good[f"assets/mt/{way}/made-up.bin"] = way.encode()
            cls.good[f"assets/mt/{way}/files.sha256"] = f"{digest(way.encode())}  made-up.bin\n".encode()
            cls.directions[way] = digest(cls.good[f"assets/mt/{way}/files.sha256"])
        for folder, names in check.NOTICES.items():
            for name in names:
                cls.good.setdefault(f"{folder}/{name}", b"licence " * 40)
        cls.good |= {f"lib/arm64-v8a/{name}": name.encode() for name in check.JNI}
        cls.good |= {check.ANDROIDX: b"x", "classes.dex": b"dex Lvn/voicepebble/notebook/Live; Lvn/voicepebble/bench/core/Interpreter;", "AndroidManifest.xml": b"x", "resources.arsc": b"x",
                     "assets/build.json": json.dumps({"commit": "0" * 40}).encode()}

    def check(self, change=None, without=None, listed=None, deflate=False):
        """[listed]: what the stage script wrote down. Without it, it wrote down what is in the APK, so only the pins can notice."""
        files = {n: d for n, d in (self.good | (change or {})).items() if n != without}
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "a.apk"
            with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED if deflate else zipfile.ZIP_STORED) as out:
                for name, data in files.items():
                    out.writestr(name, data)
            listing = "".join(f"{n}\t{len(d)}\t{digest(d)}\n" for n, d in (listed or files).items() if n.startswith(("assets/", "lib/")) and n != check.ANDROIDX)
            variant = {"notices": ["mt/MT-NOTICE.txt"], "models": {w: {"name": "made up", "sealed": x} for w, x in self.directions.items()}}
            # The table of mt pins the real directions.
            table = Path(folder) / "mt/package.tsv"
            table.parent.mkdir()
            table.write_text("path\tsha256\n")
            with zipfile.ZipFile(path) as package, mock.patch.object(check, "RECOGNIZERS", self.pins), mock.patch.object(check, "DIRECTIONS", self.directions), \
                    mock.patch.object(check.elf, "check", lambda *_: "made up"), mock.patch.object(check, "ROOT", Path(folder)), \
                    mock.patch("builtins.print"):
                check.contents(package, listing, "0" * 40, variant)

    def test_as_it_should_be(self):
        self.check()

    def test_the_apk_holds_what_was_staged(self):
        for name, arguments in {"more": {"change": {"assets/b.pcm": b"b"}}, "less": {"without": "assets/clips/audio/pause-vi.pcm"},
                                "changed": {"change": {"assets/build.json": b"{}"}}, "elsewhere": {"change": {"old.txt": b"x"}}}.items():
            with self.subTest(name), self.assertRaisesRegex(Bad, "other files|differs|unexpected"):
                self.check(listed=self.good, **arguments)

    def test_what_was_staged_is_what_was_measured_and_checked(self):
        row = "assets/clips/audio/long-vi1.pcm"
        cases = {
            "Vietnamese": ({"assets/tinyasr/vi.tzf.gz": gzip.compress(b"other", mtime=0)}, "vi.tzf.gz is not the measured one"),
            "voice detector": ({"assets/tinyasr/silero_vad.onnx.gz": gzip.compress(b"other", mtime=0)}, "silero_vad.onnx.gz is not"),
            "English": ({"assets/asr/en-ru-uk.tzf.z": gzip.compress(b"other", mtime=0)}, "en-ru-uk.tzf.z is not"),
            "seal": ({"assets/mt/vi-en/files.sha256": b""}, "model vi-en"),
            "model": ({"assets/mt/en-vi/made-up.bin": b"other"}, "model en-vi made-up.bin"),
            "recording": ({row: self.good[row][:-2] + b"xx"}, "recording long-vi1"),
            "one more recording": ({"assets/clips/audio/new.pcm": b"xx"}, "other recordings"),
            "table": ({"assets/clips/pack.tsv": self.good["assets/clips/pack.tsv"] + b"\n"}, "other table"),
            "attribution": ({"assets/notices/Audio.txt": self.good["assets/notices/Audio.txt"] + b"\n"}, "other attribution"),
            "empty licence": ({"assets/tinyasr/licenses/Silero-MIT.txt": b""}, "missing assets/tinyasr/licenses/Silero-MIT.txt"),
            "commit": ({"assets/build.json": b'{"commit": "1"}'}, "build.json"),
            "database": ({"assets/old.db": b"x"}, "fixture"),
            "test": ({"classes2.dex": b"Lvn/voicepebble/bench/core/SchemaTest;"}, "SchemaTest"),
            "network": ({"classes2.dex": b"java/net/HttpURLConnection"}, "HttpURLConnection"),
            "player": ({"classes2.dex": b"android/media/AudioTrack"}, "AudioTrack"),
        }
        for name, (change, message) in cases.items():
            with self.subTest(name), self.assertRaisesRegex(Bad, message):
                self.check(change)
        for folder, names in check.NOTICES.items():
            for name in names[1:] or names:
                with self.subTest(name), self.assertRaisesRegex(Bad, "missing"):
                    self.check(without=f"{folder}/{name}")
        with self.assertRaisesRegex(Bad, "libraries"):
            self.check(without="lib/arm64-v8a/libvpmt.so")
        with self.assertRaisesRegex(Bad, "is compressed"):
            self.check(deflate=True)

    def test_the_pins_are_those_of_the_measuring_app(self):
        with open(ROOT / "mt/package.tsv", encoding="utf-8") as file:
            listed = {line.split("\t")[0]: line for line in file}
        pins = stage.bench.pins()
        for name, (old, packed, _) in check.RECOGNIZERS.items():
            self.assertIn(packed, listed[old])
            self.assertEqual(pins[Path(old).name.removesuffix(".z") + ".gz"], packed)
        self.assertEqual({w: m["sealed"] for w, m in stage.variants.pick("a")["models"].items()}, check.DIRECTIONS)
        self.assertEqual((stage.PACK, stage.CREDITS), (check.PACK, check.CREDITS))

    def test_the_app_opens_the_recognizers_that_are_checked(self):
        code = (ROOT / "app/src/main/kotlin/vn/voicepebble/notebook/Engines.kt").read_text(encoding="utf-8")
        for name, (old, _, _) in check.RECOGNIZERS.items():
            if name != old:
                self.assertIn(f'"{old.removeprefix("assets/")}" to "{name.removeprefix("assets/")}"', code)

    def test_the_classes_of_the_tests_are_not_classes_of_the_app(self):
        found = check.test_classes()
        self.assertGreater(len(found), 60)
        for base in ("app", "bench/core"):
            for path in (ROOT / base / "src/main").rglob("*.kt"):
                text = path.read_text(encoding="utf-8")
                package = check.re.search(r"^package ([\w.]+)", text, check.re.M).group(1).replace(".", "/")
                own = {f"L{package}/{n};" for n in check.re.findall(r"^(?:\w+ )*(?:class|object|interface) (\w+)", text, check.re.M)} | {f"L{package}/{path.stem}Kt;"}
                self.assertFalse(own & found, path)

    def test_renamed_classes_would_hide_test_code(self):
        with self.assertRaisesRegex(Bad, "own names"):
            self.check({"classes.dex": b"dex La/a; La/b;"})


def png(colour, rows, *extra, filters=(0,)):
    """A small PNG as the tools of Android could write it. [filters]: one for each row, in turn."""
    step, above, raw = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[colour], bytes(len(rows[0])), b""
    for y, row in enumerate(rows):
        how, out = filters[y % len(filters)], bytearray()
        for x, value in enumerate(row):
            a, b, c = row[x - step] if x >= step else 0, above[x], above[x - step] if x >= step else 0
            paeth = min((a, b, c), key=lambda v: abs(a + b - c - v)) # min keeps the first of equals: left, above, corner.
            out.append((value - (0, a, b, (a + b) // 2, paeth)[how]) & 255)
        raw, above = raw + bytes([how]) + out, row
    chunk = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    head = struct.pack(">IIBBBBB", len(rows[0]) // step, len(rows), 8, colour, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + b"".join(chunk(k, d) for k, d in ((b"IHDR", head), *extra, (b"IDAT", zlib.compress(raw)), (b"IEND", b"")))


class Icon(unittest.TestCase):
    """The build of run 52934253936 gave the layers short names and packed them anew. The check looked for the old names."""
    LAYERS = ("background", "foreground", "monochrome")
    rows = [bytes((7 * x + 31 * y) % 256 if (x + 1) % 4 else 255 for x in range(24)) for y in range(10)]

    def check(self, packed, paths=None, density="xxxhdpi"):
        paths = paths or {layer: f"res/{layer[0]}Q.png" for layer in self.LAYERS}
        table = "".join(f"    resource 0x7f04001{i} drawable/pebble_{layer}\n      ({density}) (file) {paths[layer]} type=PNG\n" for i, layer in enumerate(self.LAYERS))
        data = io.BytesIO()
        with zipfile.ZipFile(data, "w") as out:
            for layer in self.LAYERS:
                out.writestr(paths[layer], packed if layer == "foreground" else png(6, self.rows))
        with tempfile.TemporaryDirectory() as folder, zipfile.ZipFile(data) as package, mock.patch("builtins.print"):
            for layer in self.LAYERS:
                (Path(folder) / f"pebble_{layer}.png").write_bytes(png(6, self.rows))
            check.icon(package, "  type drawable id=04 entryCount=3\n" + table + "  type id id=05 entryCount=89\n", Path(folder))

    def test_the_approved_pictures_under_any_name_and_packing(self):
        self.check(png(6, self.rows))
        self.check(png(6, self.rows), {layer: f"res/drawable-xxxhdpi-v4/pebble_{layer}.png" for layer in self.LAYERS})
        self.check(png(6, self.rows, filters=(0, 1, 2, 3, 4)))
        self.check(png(2, [bytes(v for i, v in enumerate(row) if i % 4 < 3) for row in self.rows])) # No alpha is all opaque.

    def test_other_pictures_are_refused(self):
        one = [bytes([self.rows[0][0] ^ 1]) + self.rows[0][1:]] + self.rows[1:]
        faint = [self.rows[0][:3] + b"\xfe" + self.rows[0][4:]] + self.rows[1:]
        for packed in (png(6, one), png(6, faint), png(6, self.rows[:-1]), png(6, [row[:-4] for row in self.rows]), b"no picture"):
            with self.assertRaises(check.variants.Bad):
                self.check(packed)
        with self.assertRaises(check.variants.Bad):
            self.check(png(6, self.rows), density="hdpi")

    def test_every_form_of_a_picture_gives_the_same_pixels(self):
        grey = [bytes((x * 9 + y) % 256 for x in range(8)) for y in range(3)]
        full = [b"".join(bytes([v, v, v, 255]) for v in row) for row in grey]
        table = (b"PLTE", b"".join(bytes([v]) * 3 for v in range(256)))
        for packed in (png(0, grey), png(3, grey, table), png(4, [b"".join(bytes([v, 255]) for v in row) for row in grey], filters=(4, 3))):
            self.assertEqual(check.pixels(packed), check.pixels(png(6, full)))
        tie = [bytes([100, 80]), bytes([110, 7])] # Above and the corner are as near as each other to the guess. Above goes first.
        self.assertEqual(check.pixels(png(0, tie, filters=(0, 4))), check.pixels(png(0, tie)))
        self.assertEqual(check.pixels(png(3, [b"\0\1"], (b"PLTE", b"abcdef"), (b"tRNS", b"\0")))[2], bytes(4) + b"def\xff")


class Stage(unittest.TestCase):
    def test_the_recordings_are_the_ones_that_were_checked(self):
        with tempfile.TemporaryDirectory() as folder:
            assets = Path(folder)
            (assets / "notices").mkdir()
            stage.clips(assets)
            rows = (assets / "clips/pack.tsv").read_text().splitlines()[2:]
            self.assertEqual(len(rows), 20)
            for row in (r.split("\t") for r in rows):
                data = (assets / "clips" / row[2]).read_bytes()
                self.assertEqual((str(len(data)), hashlib.sha256(data).hexdigest()), (row[3], row[4]))
            for language in ("vi", "en"):
                long = [r for r in (x.split("\t") for x in rows) if r[1] == language and int(r[6]) - int(r[5]) >= 8 * 16_000]
                self.assertTrue(long, f"no recording of {language} longer than 8 seconds without a pause")


if __name__ == "__main__":
    unittest.main()
