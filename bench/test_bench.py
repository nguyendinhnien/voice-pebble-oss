"""Tests of the packaging scripts with made-up files. No network, no Android tools.  python3 -I bench/test_bench.py"""
import copy
import gzip
import hashlib
import json
import re
import struct
import subprocess
import sys
import tempfile
import time
import unittest
import unittest.mock
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_apk
import elf
import stage
import variants

COMMIT = "a" * 40
# Small stand-ins for the three files of the recognizer, with the sizes they have when unpacked.
SPEECH = {name: gzip.compress(name.encode() * 50, mtime=0) for name in stage.UNPACKED}
SIZES = {name: len(name) * 50 for name in stage.UNPACKED}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def library(names, needed=("libc.so",), machine=183, align=16384):
    """The smallest ELF that has what elf.py reads."""
    strings = bytearray(b"\0")

    def text(value):
        strings.extend(value.encode() + b"\0")
        return len(strings) - len(value) - 1
    dynamic = b"".join(struct.pack("<QQ", 1, text(n)) for n in needed) + struct.pack("<QQ", 0, 0)
    symbols = bytes(24) + b"".join(struct.pack("<IBBHQQ", text(n), 0x12, 0, 1, 64, 8) for n in names)
    symbols += struct.pack("<IBBHQQ", text("not_defined_here"), 0x12, 0, 0, 0, 0)
    head = 64 + 56
    at = {"strings": head, "dynamic": head + len(strings), "symbols": head + len(strings) + len(dynamic)}
    end = at["symbols"] + len(symbols)
    section = lambda kind, offset, size, link: struct.pack("<IIQQQQIIQQ", 0, kind, 0, 0, offset, size, link, 0, 8, 0)
    table = section(3, at["strings"], len(strings), 0) + section(6, at["dynamic"], len(dynamic), 0) + section(11, at["symbols"], len(symbols), 0)
    header = b"\x7fELF\x02\x01\x01" + bytes(9) + struct.pack("<HHIQQQIHHHHHH", 3, machine, 1, 0, 64, end, 0, 64, 56, 1, 64, 3, 0)
    return header + struct.pack("<IIQQQQQQ", 1, 5, 0, 0, 0, end, end, align) + bytes(strings) + dynamic + symbols + table


TREE = """N: android=http://schemas.android.com/apk/res/android (line=2)
  E: manifest (line=2)
    A: http://schemas.android.com/apk/res/android:versionCode(0x0101021b)=2
    A: http://schemas.android.com/apk/res/android:versionName(0x0101021c)="0.2.0-bench02" (Raw: "0.2.0-bench02")
    A: package="vn.voicepebble.bench.v02b2.a" (Raw: "vn.voicepebble.bench.v02b2.a")
      E: uses-sdk (line=7)
        A: http://schemas.android.com/apk/res/android:minSdkVersion(0x0101020c)=29
        A: http://schemas.android.com/apk/res/android:targetSdkVersion(0x01010270)=35
      E: application (line=11)
        A: http://schemas.android.com/apk/res/android:label(0x01010001)="VP Bench A 02" (Raw: "VP Bench A 02")
        A: http://schemas.android.com/apk/res/android:allowBackup(0x01010280)=false
        A: http://schemas.android.com/apk/res/android:fullBackupContent(0x010104eb)=false
        A: http://schemas.android.com/apk/res/android:usesCleartextTraffic(0x010104ec)=false
        A: http://schemas.android.com/apk/res/android:dataExtractionRules(0x0101063e)=@0x7f0c0000
          E: profileable (line=20)
            A: http://schemas.android.com/apk/res/android:shell(0x01010594)=true
          E: activity (line=21)
            A: http://schemas.android.com/apk/res/android:name(0x01010003)="vn.voicepebble.bench.MainActivity" (Raw: "vn.voicepebble.bench.MainActivity")
            A: http://schemas.android.com/apk/res/android:exported(0x01010010)=true
              E: intent-filter (line=26)
                  E: action (line=27)
                    A: http://schemas.android.com/apk/res/android:name(0x01010003)="android.intent.action.MAIN" (Raw: "android.intent.action.MAIN")
          E: activity (line=33)
            A: http://schemas.android.com/apk/res/android:name(0x01010003)="vn.voicepebble.bench.TrialActivity" (Raw: "vn.voicepebble.bench.TrialActivity")
            A: http://schemas.android.com/apk/res/android:exported(0x01010010)=false
            A: http://schemas.android.com/apk/res/android:process(0x01010011)=":trial" (Raw: ":trial")
          E: activity (line=40)
            A: http://schemas.android.com/apk/res/android:name(0x01010003)="vn.voicepebble.bench.CheckActivity" (Raw: "vn.voicepebble.bench.CheckActivity")
            A: http://schemas.android.com/apk/res/android:exported(0x01010010)=false
            A: http://schemas.android.com/apk/res/android:process(0x01010011)=":check" (Raw: ":check")
"""


class Config(unittest.TestCase):
    raw = json.loads((variants.ROOT / "bench/variants.json").read_text(encoding="utf-8"))

    def changed(self, edit):
        config = copy.deepcopy(self.raw)
        edit(config["variants"])
        return variants.parse(json.dumps(config))

    def test_the_file_in_the_repository(self):
        found = variants.load()
        self.assertEqual(len(found), len({v["package"] for v in found}))
        self.assertTrue(all(v["package"].startswith("vn.voicepebble.bench.v02b2.") for v in found), "installed next to bench-01, which had v02")
        self.assertEqual([("vn.voicepebble.bench.v02b2.a", "VP Bench A 02")], [(v["package"], v["label"]) for v in found if v["ci"]])
        self.assertEqual([("a", "marian")], [(v["id"], v["engine"]) for v in found if v["ci"]], "one APK with the engine the Producer chose")
        self.assertEqual([], variants.ready(found))
        for v in found:
            if v["real"]:
                self.assertTrue((variants.ROOT / v["build"]).is_file())
                self.assertTrue(all((variants.ROOT / n).is_file() for n in v["notices"]))

    def test_two_apks_may_share_an_engine(self):
        def edit(v):
            v[2].update(engine="marian", build="mt/build-marian.sh", ci=True)
            for one, name in ((v[1], "x"), (v[2], "y")):
                for direction, model in one["models"].items():
                    model.update(name=name, sealed="0" * 64, folder=f"mt/prepared/{name}/{direction}")
        found = self.changed(edit)
        self.assertEqual(["fake", "marian", "marian"], [v["engine"] for v in found])
        self.assertEqual([], variants.ready(found))

    def test_open_models_stop_the_run(self):
        def edit(v):
            for model in v[1]["models"].values():
                model.update(name="x", sealed="0" * 64)
            v[2].update(ci=True)
            v[2]["models"]["vi-en"].update(name=None, sealed=None)
            v[2]["models"]["en-vi"].update(name="x", sealed="0" * 64)
        self.assertEqual(["model not decided: b vi-en"], variants.ready(self.changed(edit)))
        self.assertEqual(["no variant for CI"], variants.ready(self.changed(lambda v: [one.update(ci=False) for one in v])))

    def test_bad_entries(self):
        edits = [
            lambda v: v[1].update(id="A b"), lambda v: v[2].update(id="a"), lambda v: v[2].update(label=v[1]["label"]),
            lambda v: v[1].update(engine="cloud"), lambda v: v[0].update(ci=True), lambda v: v[1]["models"].pop("en-vi"),
            lambda v: v[1]["models"]["vi-en"].update(folder="../elsewhere"), lambda v: v[1].update(library="/etc/passwd"),
            lambda v: v[1]["models"]["vi-en"].update(sealed="12", name="x"), lambda v: v[1]["models"]["vi-en"].update(sealed="0" * 64, name=None),
            lambda v: v[1].update(notices=[]), lambda v: v[1].update(required="yes"),
        ]
        for i, edit in enumerate(edits):
            with self.subTest(i), self.assertRaises(variants.Bad):
                self.changed(edit)


class Files(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)

    def test_sealed_model(self):
        folder = self.root / "vi-en"
        folder.mkdir()
        (folder / "m.bin").write_bytes(b"model")
        (folder / "files.sha256").write_text(f"{sha(b'model')}  m.bin\n")
        seal = sha((folder / "files.sha256").read_bytes())
        self.assertEqual({"files.sha256", "m.bin"}, set(variants.sealed_files(folder, seal)))
        for name, spoil in {
            "other seal": lambda: variants.sealed_files(folder, "0" * 64), "not decided": lambda: variants.sealed_files(folder, None),
            "extra file": lambda: ((folder / "x").write_text("x"), variants.sealed_files(folder, seal)),
            "other bytes": lambda: ((folder / "x").unlink(), (folder / "m.bin").write_bytes(b"mode1"), variants.sealed_files(folder, seal)),
        }.items():
            with self.subTest(name), self.assertRaises(variants.Bad):
                spoil()

    def test_speech_bounds(self):
        loud = [3000 if i % 2 else -3000 for i in range(16000)]
        self.assertEqual((8000, 24000), stage.speech([0] * 8000 + loud + [0] * 8000))
        self.assertEqual((0, 0), stage.speech([0] * 16000))

    def test_the_real_recordings(self):
        """All of them, byte for byte, each with a licence and an attribution."""
        credits = stage.clips(self.root / "clips", stage.AUDIO / "manifest.tsv", stage.AUDIO)
        rows = (self.root / "clips/pack.tsv").read_text(encoding="utf-8").splitlines()
        self.assertEqual("voice-pebble-pack\t1", rows[0])
        self.assertEqual(22, len(rows))
        self.assertEqual(20, len(credits))
        for row in rows[2:]:
            key, lang, file, size, digest, begin, end, source, licence, gold = row.split("\t")
            data = (self.root / "clips" / file).read_bytes()
            self.assertEqual((int(size), digest), (len(data), sha(data)))
            self.assertIn(lang, ("vi", "en"))
            self.assertTrue(source and licence)
            self.assertEqual(key.startswith("silence"), end == "0")
            self.assertTrue(int(end) == 0 or gold and 0 <= int(begin) < int(end) <= int(size) // 2, key)
        self.assertEqual(sha((stage.AUDIO / "manifest.tsv").read_bytes()), stage.AUDIO_SHA)

    def test_from_staging_to_package(self):
        """The whole way with made-up models: stage both kinds, zip what was staged, check the result."""
        def put(path, data):
            (self.root / path).parent.mkdir(parents=True, exist_ok=True)
            (self.root / path).write_bytes(data)
        config = copy.deepcopy(Config.raw)
        for direction in variants.DIRECTIONS:
            folder = f"mt/prepared/marian/assets/mt/{direction}"
            put(f"{folder}/model.bin", direction.encode() * 9)
            put(f"{folder}/files.sha256", f"{sha(direction.encode() * 9)}  model.bin\n".encode())
            config["variants"][1]["models"][direction].update(name="made up", sealed=sha((self.root / folder / "files.sha256").read_bytes()))
        put("bench/variants.json", json.dumps(config).encode())
        packed = {name: SPEECH[name.removesuffix(".gz") + ".z"] for name in stage.ASR}
        put("tinyasr/inputs.sha256", "".join(f"{sha(packed[n])}  {n}\n" for n in ("vi.tzf.gz", "silero_vad.onnx.gz")).encode())
        put("bench/inputs.tsv", f"# head\nen-ru-uk.tzf.gz\turl\t{sha(packed['en-ru-uk.tzf.gz'])}\t1\n".encode())
        for name, folder in stage.ASR.items():
            put(f"{folder}/{name}", packed[name])
        sizes = unittest.mock.patch.object(stage, "UNPACKED", SIZES)
        sizes.start()
        self.addCleanup(sizes.stop)
        put("bench/.work/arm64-v8a/libvpbench.so", library(["Java_vn_voicepebble_bench_Asr_load"]))
        put(config["variants"][1]["library"], library(["Java_vn_voicepebble_mt_Translator_x"]))
        put("tinyasr/.work/sysroot/NOTICE", b"ndk")
        for path in ["bench/native/NOTICE.txt", "mt/notices/marian/MT-NOTICE.txt"]:
            put(path, (variants.ROOT / path).read_bytes())
        for path in (variants.ROOT / "tinyasr/src/main/assets/tinyasr/licenses").glob("*.txt"):
            put(path.relative_to(variants.ROOT), path.read_bytes())
        sys.stdout, real = open("/dev/null", "w"), sys.stdout
        try:
            for name in ("fake", "a", "a"):
                stage.main(name, COMMIT, self.root)
                out = self.root / "bench/app/stage" / name
                target = self.root / "x.zip"
                with zipfile.ZipFile(target, "w") as apk:
                    for line in (out / "contents.tsv").read_text().splitlines():
                        place = line.split("\t")[0]
                        apk.write(out / place.replace("lib/", "jniLibs/", 1), place)
                    apk.writestr("classes.dex", b"dex")
                with zipfile.ZipFile(target) as apk:
                    build = check_apk.contents(apk, variants.pick(name, self.root), (out / "contents.tsv").read_text(), COMMIT)
                self.assertEqual(name == "a", build["real"])
                self.assertIn("https://creativecommons.org/licenses/by/4.0/", (out / "assets/notices/Audio.txt").read_text(encoding="utf-8"))
            for path in ("tinyasr/.work/download/vi.tzf.gz", "mt/prepared/marian/assets/mt/vi-en/model.bin"):
                kept = (self.root / path).read_bytes()
                put(path, b"spoiled")
                with self.subTest(path), self.assertRaises(variants.Bad):
                    stage.main("a", COMMIT, self.root)
                put(path, kept)
            with self.assertRaises((variants.Bad, OSError)):
                stage.main("b", COMMIT, self.root)
            with unittest.mock.patch.object(stage, "UNPACKED", {**SIZES, "vi.tzf.z": 1}), self.assertRaises(variants.Bad):
                stage.main("a", COMMIT, self.root)
            stage.inputs("a", self.root)
            for other in ("AUDIO_SHA", "SENTENCES_SHA"):
                with self.subTest(other), unittest.mock.patch.object(stage, other, "0" * 64), self.assertRaises(variants.Bad):
                    stage.inputs("a", self.root)
        finally:
            sys.stdout.close()
            sys.stdout = real

    def test_the_recognizer_gets_plain_bytes_of_the_right_size(self):
        """The first APK handed the engine the packed files. Packed is right for the APK, but then it has to be one whole gzip file of the size the app expects."""
        name, data = "vi.tzf.z", SPEECH["vi.tzf.z"]
        with unittest.mock.patch.object(stage, "UNPACKED", SIZES):
            self.assertEqual(400, stage.unpacked(name, data))
            for what, bad in {"not packed": name.encode() * 50, "cut": data[:-9], "no checksum": data[:-4], "wrong checksum": data[:-8] + b"0000" + data[-4:],
                              "something behind it": data + b"x", "twice": data + data, "one byte more": gzip.compress(name.encode() * 50 + b"x"), "nothing": b"", "unknown": None}.items():
                with self.subTest(what), self.assertRaises(variants.Bad):
                    stage.unpacked(name if bad is not None else "other.z", data if bad is None else bad)
        speech = (variants.ROOT / "bench/core/src/main/kotlin/vn/voicepebble/bench/core/Unpack.kt").read_text(encoding="utf-8")
        self.assertEqual(stage.UNPACKED, {n: int(size.replace("_", "")) for n, size in re.findall(r'Packed\("asr/([\w.-]+)", ([\d_]+)\)', speech)}, "the app expects the same sizes")

    def test_one_version_everywhere(self):
        code, name = check_apk.VERSION
        gradle = (variants.ROOT / "bench/app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn(f'versionCode = {code}\n        versionName = "{name}"\n', gradle)
        self.assertIn(f"voice-pebble-bench-{name}-$variant.apk", (variants.ROOT / "bench/ci.sh").read_text(encoding="utf-8"))

    def test_no_text_in_the_system_log(self):
        """Words may only go to the screen and into the file for words. One line about the start-up time is all that is logged."""
        found = []
        for path in [*(variants.ROOT / "bench").rglob("src/**/*.kt"), *(variants.ROOT / "bench/native").glob("*.c"), *(variants.ROOT / "mt/src/main").rglob("*.java")]:
            if {"test", "asrTest"} & set(path.relative_to(variants.ROOT).parts):
                continue  # On the host only, never in an APK.
            for line in path.read_text(encoding="utf-8").splitlines():
                if re.search(r"\bLog\.\w+\(|\bprintln?\(|printStackTrace|System\.(out|err)|__android_log|\bprintf\(|\bfprintf\(", line):
                    found.append((path.name, line.strip()))
        self.assertEqual(["TrialActivity.kt"], [name for name, _ in found], found)
        self.assertIn('"set up in ${(System.nanoTime() - began) / 1_000_000} ms"', found[0][1])

    def test_the_list_moves_by_one_rule_only(self):
        """No test on the host can run a ListView. So what Follow decides is all that may place the list, and the room for a translation is known when it is drawn."""
        board = (variants.ROOT / "bench/app/src/main/kotlin/vn/voicepebble/bench/Board.kt").read_text(encoding="utf-8")
        self.assertEqual([], re.findall(r"setSelection\w*|smoothScroll\w*|scroll(?:To|By|List)\w*|requestChildFocus|requestRectangle\w*", board))
        self.assertEqual(["if (follow.on) AbsListView.TRANSCRIPT_MODE_ALWAYS_SCROLL else AbsListView.TRANSCRIPT_MODE_DISABLED"], re.findall(r"transcriptMode = (.+?) \}\n", board))
        body = lambda name: re.search(rf"fun {name}\(.*?\n(    +)\}}\n", board, re.S)[0]
        self.assertLess(body("show").index("aim()"), body("show").index("notifyDataSetChanged()"))
        self.assertIn("aim()", body("onScrollStateChanged"))
        self.assertNotIn("minLines", board.replace(body("onMeasure"), ""), "before it is measured a new view has no lines to count")
        self.assertLess(body("onMeasure").index("super.onMeasure"), body("onMeasure").index("source.lineCount"))

    def test_what_was_out_of_sight_reaches_the_report(self):
        """Every frame is looked at, also one that shows nothing new, and what [Sight] missed goes to [Recorder] at the end of the same recording."""
        board, trial = ((variants.ROOT / "bench/app/src/main/kotlin/vn/voicepebble/bench" / name).read_text(encoding="utf-8") for name in ("Board.kt", "Trial.kt"))
        self.assertEqual(["{ visible(); true }"], re.findall(r"addOnPreDrawListener (.+)", board))
        visible = re.search(r"fun visible\(\) \{\n(.+?)\n    \}\n", board, re.S)[1].splitlines()
        self.assertRegex(visible[0], r"^ +val look = sight\.look\(.+, lines\)$", "before anything can end the function, and with the whole transcript")
        self.assertEqual(["sight.missed"], re.findall(r"val missed get\(\) = (.+)", board))
        self.assertEqual(["sight.clear(); follow.clear(); "], re.findall(r"fun clear\(\) \{ (.+?)show\(null\)", board))
        self.assertEqual(["transcript.lines.associate { it.segment to it.shown }, board.missed"], re.findall(r"recorder\.finish\((.+)\)\n", trial))

    def test_one_function_says_what_became_of_a_plan(self):
        """No test on the host can run the main screen. So the text at the end, the table and the file all take [Tally], and nothing beside it counts or names a cause."""
        main = (variants.ROOT / "bench/app/src/main/kotlin/vn/voicepebble/bench/MainActivity.kt").read_text(encoding="utf-8")
        body = lambda name: re.search(rf"    private fun {name}\(.*?\n(?=\n)", main, re.S)[0]
        self.assertEqual((1, 0), (main.count("Tally.all("), main.count("Tally.of(")))
        self.assertIn("Tally.explain(files.results, exits()); return Tally.all(files.results)", body("plans"))
        for name, use in (("over", "plans().firstOrNull { it.getString(\"batch\") == mine }?.let { Tally.text(it)"), ("show", "Tally.text(it)"), ("export", '.put("plans", JSONArray(plans))')):
            self.assertIn("plans()", body(name))
            self.assertIn(use, body(name))
        self.assertIn("?: return over()", body("advance"))
        self.assertIn("{ Tally.note(folder, it) }", body("begin"))
        self.assertEqual(["Lượt", "tới lượt"], re.findall(r"(Lượt|tới lượt) \$\{course\.over \+ 1\}/\$\{course\.runs\.size\}", main), "only to say which run is next")
        self.assertEqual(2, main.count("course.runs.size"))
        for name in ("ended", "checked"):
            self.assertIn('.put("problems", JSONArray(listOf(Tally.MISSING))).put("exit", Tally.UNKNOWN)', body(name))
        self.assertNotRegex(main, r"process died|firstOrNull \{ it\.processName")

    def test_the_file_and_the_screen_get_what_was_written_down(self):
        """The summary judges the target only with the real answer for each run, and the file has the process of each run and of each check, to compare them."""
        main = (variants.ROOT / "bench/app/src/main/kotlin/vn/voicepebble/bench/MainActivity.kt").read_text(encoding="utf-8")
        self.assertEqual(["all, Tally.measures(plans)", "reports(), Tally.measures(plans)"], re.findall(r"Report\.summary\((.+?\(plans\))\)", main))
        self.assertEqual(2, main.count("Report.summary("))
        self.assertEqual(2, main.count("val plans = plans()\n"))
        self.assertIn("fun summary(reports: List<JSONObject>, measures: (JSONObject) -> Boolean?)", (variants.ROOT / "bench/core/src/main/kotlin/vn/voicepebble/bench/core/Report.kt").read_text(encoding="utf-8"), "nothing is taken for granted")
        began = '.put("began", Tally.read(File(file.path + ".began")) ?: JSONObject.NULL)'
        runs, checks = main[main.index("private fun reports()"):main.index("private fun export(")], main[main.index('.put("checks", '):main.index("contentResolver.openOutputStream(uri")]
        for part, ending in ((runs, '".json"'), (checks, '".check"')):
            self.assertIn(f"it.name.endsWith({ending})", part)
            self.assertEqual(1, part.count(began), ending)

    def test_a_run_says_which_process_it_is_before_anything_else(self):
        trial = (variants.ROOT / "bench/app/src/main/kotlin/vn/voicepebble/bench/TrialActivity.kt").read_text(encoding="utf-8")
        create = re.search(r"override fun onCreate\(.*?\n    \}\n", trial, re.S)[0]
        began = create.index('write(File(out.path + ".began"), JSONObject().put("pid", Process.myPid()).put("wallMs", System.currentTimeMillis()))')
        self.assertLess(create.index("return finish()"), began, "a second start of the same run leaves the first one's")
        self.assertLess(began, create.index("return check(out)"))

    def test_pins_cover_every_archive(self):
        self.assertTrue(all(len(stage.pins()[name]) == 64 for name in stage.ASR))


class Deadline(unittest.TestCase):
    """bench/deadline.sh with a clock that is made up."""
    def run_until(self, minute, *command, began=1_000_000, now=1_000_000):
        clock = {k: str(v) for k, v in (("BEGAN", began), ("NOW", now)) if v is not None}
        started = time.monotonic()
        done = subprocess.run(["bash", variants.ROOT / "bench/deadline.sh", str(minute), *command], env={"PATH": "/usr/bin:/bin:/sbin", **clock}, capture_output=True, text=True, timeout=60)
        return done.returncode, done.stdout, time.monotonic() - started

    def test_what_is_left_of_the_job(self):
        for minute, passed, left in ((44, 0, 2640), (44, 22 * 60, 1320), (54, 43 * 60 + 59, 601), (57, 56 * 60, 60)):
            code, said, _ = self.run_until(minute, "true", now=1_000_000 + passed)
            self.assertEqual((0, f"Minute {passed // 60} of the job. {left} s left until minute {minute}.\n"), (code, said))

    def test_the_result_of_the_command_stays(self):
        self.assertEqual(3, self.run_until(44, "bash", "-c", "exit 3")[0])
        code, said, _ = self.run_until(44, "echo", "two words", "x")
        self.assertEqual((0, "two words x"), (code, said.splitlines()[1]))

    def test_it_ends_in_time_with_everything_it_started(self):
        with tempfile.TemporaryDirectory() as folder:
            mark = Path(folder) / "late"
            code, said, took = self.run_until(44, "bash", "-c", f"(sleep 4; touch {mark}) & echo begun; wait", now=1_000_000 + 44 * 60 - 1)
            self.assertEqual(124, code)
            self.assertIn("begun", said)
            self.assertIn("::error::Stopped at minute 44", said)
            self.assertLess(took, 4)
            time.sleep(4)
            self.assertFalse(mark.exists(), "what it started goes on")

    def test_too_late_to_begin(self):
        for passed in (44 * 60, 50 * 60):
            code, said, _ = self.run_until(44, "echo", "begun", now=1_000_000 + passed)
            self.assertEqual(124, code)
            self.assertNotIn("begun", said.splitlines())
            self.assertIn("::error::", said)

    def test_without_a_beginning_the_limit_of_the_step_holds(self):
        self.assertEqual(0, self.run_until(44, "true", began=None, now=5)[0])


class Stages(unittest.TestCase):
    """Single functions of bench/ci.sh, with everything they call made up."""
    def play(self, functions, prelude, after, **values):
        script = (variants.ROOT / "bench/ci.sh").read_text(encoding="utf-8")
        found = "\n".join(re.search(rf"^{name}\(\) {{.*?(?: }}|^}})$", script, re.M | re.S).group() for name in functions)
        done = subprocess.run(["bash", "-c", f"set -euo pipefail\n{prelude}\n{found}\n{after}"], env={"PATH": "/usr/bin:/bin:/sbin", **values}, capture_output=True, text=True, timeout=60)
        return done.returncode, done.stdout.splitlines()

    def test_all_errors_of_the_compiler_and_one_second_try(self):
        made_up = """marian=build n=0
bash() { case "$1 ${2:-}" in "mt/build-marian.sh native") n=$((n + 1)); echo "try $n"; [ "$n" -ge "$GOOD" ] ;; esac; }
cmake() { echo "go on: $KEEP"; return "$KEEP"; }
grep() { :; }; sha256sum() { :; }; cd() { :; }; room() { :; }; clean() { :; }; python3() { echo checked; }"""
        for good, keep, code, said in (("1", "0", 0, ["try 1", "checked"]), ("2", "0", 0, ["try 1", "go on: 0", "try 2", "checked"]),
                                       ("9", "1", 1, ["try 1", "go on: 1"]), ("9", "0", 1, ["try 1", "go on: 0", "try 2"])):
            self.assertEqual((code, said), self.play(("build_marian", "run_native"), made_up, "run_native", GOOD=good, KEEP=keep))

    def test_the_recognizer_loads_from_the_staged_files_or_nothing_is_packaged(self):
        made_up = """python3() { case "$2" in bench/stage.py) echo "stage $3"; [ "$STAGE" = 0 ] ;; esac; }
gradle() { echo "gradle $*"; return "$CODE"; }
count_tests() { echo "count $1" >&2; printf "$COUNT\\n"; }
clean() { :; }; variant=a GITHUB_SHA=c evidence=$PWD GITHUB_STEP_SUMMARY=/dev/null"""
        good = "all\\ttests 7\\tfailures 0\\terrors 0\\tskipped 0"
        for stage_code, code, count, passes in (("0", "0", good, True), ("1", "0", good, False), ("0", "1", good, False), ("0", "0", good.replace("7", "0"), False),
                                                ("0", "0", good.replace("skipped 0", "skipped 1"), False), ("0", "0", good.replace("failures 0", "failures 1"), False)):
            with self.subTest((stage_code, code, count)), tempfile.TemporaryDirectory() as folder:
                got, said = self.play(("run_hear",), f"cd {folder}\n{made_up}", "run_hear", STAGE=stage_code, CODE=code, COUNT=count)
                self.assertEqual(passes, got == 0, said)
                if stage_code == "0":
                    self.assertEqual(["stage a", f"gradle -PhostOnly=true :core:asrTest -PasrAssets={Path(folder).resolve()}/bench/app/stage/a/assets"], said[:2])
                else:
                    self.assertEqual(["stage a"], said, "nothing runs without the files")

    def test_the_apk_is_there_before_the_key_is_read(self):
        report = "Variant: benchUnitTest\nSHA-256: 00:00\n----------\nVariant: bench\nConfig: debug\nMD5: 11\nSHA1: 22\nSHA-256: AB:CD\nValid until: x\n----------\n"
        made_up = """gradle() { case "$*" in *assembleBench*) mkdir -p bench/app/build/outputs/apk/bench; echo apk > bench/app/build/outputs/apk/bench/app-bench.apk ;;
    *) test -s "$apk"; printf "$REPORT"; return "$CODE" ;; esac; }
python3() { echo "nothing is staged anew after the test of the recognizer"; return 1; }
mkdir -p bench/app/stage/a/{assets/notices,jniLibs/arm64-v8a}; echo x > bench/app/stage/a/contents.tsv
variant=a base=$PWD delivery=$PWD/delivery evidence=$PWD/evidence tools=$PWD/none ndk=$PWD/none apk=$PWD/delivery/x.apk GITHUB_SHA=c GITHUB_SERVER_URL=s GITHUB_REPOSITORY=r GITHUB_RUN_ID=1
GITHUB_STEP_SUMMARY=$PWD/summary; mkdir -p delivery evidence; echo 280 > evidence/tests.txt; echo 7 > evidence/tests-asr.txt; cd() { builtin cd "$@"; }"""
        for said, code, signer in ((report, "0", "AB:CD"), ("", "1", "unknown"), ("Variant: bench\nError: Missing keystore\n", "0", "unknown")):
            with tempfile.TemporaryDirectory() as folder:
                code, lines = self.play(("run_package",), f"cd {folder}\n{made_up}", "run_package", REPORT=said, CODE=code)
                self.assertEqual(0, code, lines)
                self.assertIn(f"signer sha256 {signer}", lines)
                self.assertTrue((Path(folder) / "delivery/x.apk").is_file() and (Path(folder) / "delivery/SHA256SUMS").is_file())


class Workflow(unittest.TestCase):
    """Read as plain text: PyYAML is not needed for anything else, and actionlint has checked the form."""
    text = (variants.ROOT / "bench/workflow.fixture.yml").read_text(encoding="utf-8")
    steps = [dict(re.findall(r"^ {8}([\w-]+): (.+)$", "        " + step, re.M)) for step in re.split(r"^      - (?=name:)", text, flags=re.M)[1:]]

    def step(self, name):
        return next(s for s in self.steps if name in s.get("run", "") or name == s["name"])

    def test_no_apk_without_tests(self):
        order = [next(i for i, s in enumerate(self.steps) if f"ci.sh {stage}" in s.get("run", "")) for stage in ("setup", "inputs", "tests", "native", "hear", "package", "check", "collect")]
        self.assertEqual(sorted(order), order)
        for stage in ("setup", "inputs", "tests", "native", "hear", "package"):
            self.assertNotIn("if", self.step(f"ci.sh {stage}"), "runs only after a success")
            self.assertNotIn("continue-on-error", self.step(f"ci.sh {stage}"))
        upload = self.step("Upload the APK before looking for faults")
        self.assertIn("steps.tests.outcome == 'success'", upload["if"])
        self.assertIn("steps.package.outcome != 'skipped'", upload["if"], "and so nothing if the recognizer did not load")
        self.assertEqual("tests", self.step("ci.sh tests")["id"])
        self.assertLess(self.steps.index(upload), self.steps.index(self.step("ci.sh check")))

    def test_the_logs_have_their_time(self):
        """Even if every step takes as long as it may, the evidence is uploaded before the job limit."""
        limit = int(re.search(r"^    timeout-minutes: (\d+)$", self.text, re.M).group(1))
        self.assertEqual(60, limit)
        at = 0
        for step in self.steps:
            begins, own = at, int(step.get("timeout-minutes", 0))
            until = re.search(r"deadline\.sh (\d+) ", step.get("run", ""))
            at = begins + own if until is None else max(begins, min(begins + own, int(until.group(1))))
            if "ci.sh native" in step.get("run", ""):
                self.assertGreaterEqual(at - begins, 18)
        self.assertLessEqual(at, limit)
        last = [s for s in self.steps if s.get("if") == "always()"]
        self.assertEqual(3, len(last), "logs, evidence and the list of artifacts")

    def test_it_can_run_only_once(self):
        for part in ("branches:\n      - ci/voice-pebble-v02-bench-02\n", "github.ref == 'refs/heads/ci/voice-pebble-v02-bench-02'", "github.run_number == 2 && github.run_attempt == 1", "github.event.created && !github.event.deleted",
                     "contents: read", "persist-credentials: false", "retention-days: 1", "runs-on: ubuntu-24.04"):
            self.assertIn(part, self.text)
        for part in ("secrets", "workflow_dispatch", "pull_request", "schedule", "write", "bench-01-", "bench-01\n"):
            self.assertNotIn(part, self.text)
        self.assertEqual(2, self.text.count("retention-days: 1\n"))
        script = (variants.ROOT / "bench/ci.sh").read_text(encoding="utf-8")
        for part in ('test "$GITHUB_REF" = refs/heads/ci/voice-pebble-v02-bench-02\n', 'test "$GITHUB_RUN_NUMBER" = 2 ', 'test "$GITHUB_RUN_ATTEMPT" = 1\n'):
            self.assertIn(part, script)


class Library(unittest.TestCase):
    def test_good_and_bad(self):
        self.assertEqual({"needed": ["libc.so"], "jni": ["load"]}, elf.check(library(["Java_x_load"]), "Java_x_", ["libc.so"]))
        for name, data in {
            "other machine": library(["Java_x_load"], machine=62), "4 KiB pages": library(["Java_x_load"], align=4096),
            "unknown library": library(["Java_x_load"], needed=["libcurl.so"]), "visible name": library(["Java_x_load", "secret"]),
            "no JNI": library([]), "text": b"hello" * 40,
        }.items():
            with self.subTest(name), self.assertRaises(elf.Bad):
                elf.check(data, "Java_x_", ["libc.so"])


class Apk(unittest.TestCase):
    variant = dict(next(v for v in variants.load() if v["id"] == "a"))

    def test_manifest(self):
        check_apk.manifest(TREE, self.variant)
        activity = "          E: activity (line=33)\n"
        for name, tree in {
            "microphone": TREE.replace("      E: application (line=11)", '      E: uses-permission (line=9)\n        A: x:name(0x1)="android.permission.RECORD_AUDIO" (Raw: "")\n      E: application (line=11)'),
            "own permission": TREE.replace("      E: application (line=11)", "      E: permission (line=9)\n      E: application (line=11)"),
            "provider": TREE.replace(activity, "          E: provider (line=30)\n" + activity), "service": TREE.replace(activity, "          E: service (line=30)\n" + activity),
            "other package": TREE.replace("v02b2.a", "v02b2.b"), "the package of bench-01": TREE.replace("v02b2.a", "v02.a"), "product package": TREE.replace("bench.v02b2.a", "notebook"),
            "backup": TREE.replace("allowBackup(0x01010280)=false", "allowBackup(0x01010280)=true"), "no backup flag": TREE.replace("allowBackup", "other"),
            "trial open": TREE.replace("exported(0x01010010)=false", "exported(0x01010010)=true"), "same process": TREE.replace(":trial", ":main"),
            "check open": TREE[:TREE.index("CheckActivity")] + TREE[TREE.index("CheckActivity"):].replace("exported(0x01010010)=false", "exported(0x01010010)=true"),
            "check in the process of the runs": TREE.replace(":check", ":trial"), "no check": TREE[:TREE.index("          E: activity (line=40)")],
            "debuggable": TREE.replace("        A: http://schemas.android.com/apk/res/android:allowBackup", "        A: http://schemas.android.com/apk/res/android:debuggable(0x0101000f)=true\n        A: http://schemas.android.com/apk/res/android:allowBackup"),
            "other version": TREE.replace("0.2.0-bench02", "0.1.0"), "other build": TREE.replace("versionCode(0x0101021b)=2", "versionCode(0x0101021b)=1"), "other label": TREE.replace("VP Bench A 02", "VP Bench A"),
            "shared id": TREE.replace('    A: package=', '    A: x:sharedUserId(0x1)="android.uid" (Raw: "")\n    A: package='),
        }.items():
            with self.subTest(name), self.assertRaises(variants.Bad):
                check_apk.manifest(tree, self.variant)

    def package(self, change=lambda files, stored: None, listed=None):
        files = {
            "AndroidManifest.xml": b"x", "classes.dex": b"dex", "resources.arsc": b"", "META-INF/com/android/build/gradle/app-metadata.properties": b"",
            "res/drawable/icon.xml": b"", "kotlin/kotlin.kotlin_builtins": b"",
            "lib/arm64-v8a/libvpbench.so": library(["Java_vn_voicepebble_bench_Asr_load"]), "lib/arm64-v8a/libvpmt.so": library(["Java_vn_voicepebble_mt_Translator_x"]),
            "assets/build.json": json.dumps({"commit": COMMIT, "variant": "a", "engine": "marian", "real": True}).encode(),
            **{f"assets/asr/{name}": data for name, data in SPEECH.items()}, "assets/clips/pack.tsv": b"t", "assets/clips/audio/one.pcm": b"pcm",
            "assets/notices/Audio.txt": "Mẫu âm\n\none: CC0. Ai đó.\n".encode(),
        }
        for name in ("TinyASR-NOTICE.txt", "Android-sysroot.txt", "TinyASR-Apache-2.0.txt", "Model-Apache-2.0.txt", "Silero-MIT.txt", "Rust-MIT.txt", "Rust-compiler-builtins.txt", "MT-NOTICE.txt"):
            files[f"assets/notices/{name}"] = name.encode()
        for direction in variants.DIRECTIONS:
            files[f"assets/mt/{direction}/files.sha256"] = direction.encode()
        listing = "".join(f"{n}\t{len(d)}\t{sha(d)}\n" for n, d in files.items() if n.startswith(("assets/", "lib/")))
        variant = copy.deepcopy(self.variant)
        for direction, model in variant["models"].items():
            model["sealed"] = sha(direction.encode())
        stored = {n for n in files if n.endswith((".z", ".pcm"))}
        change(files, stored)
        with tempfile.TemporaryFile() as raw, unittest.mock.patch.object(stage, "UNPACKED", SIZES):
            with zipfile.ZipFile(raw, "w", zipfile.ZIP_DEFLATED) as apk:
                for name, data in files.items():
                    apk.writestr(name, data, zipfile.ZIP_STORED if name in stored else zipfile.ZIP_DEFLATED)
            with zipfile.ZipFile(raw) as apk:
                return check_apk.contents(apk, variant, listed(listing) if listed else listing, COMMIT)

    def test_contents(self):
        sys.stdout, real = open("/dev/null", "w"), sys.stdout
        try:
            self.assertEqual("a", self.package()["variant"])
            for name, change in {
                "changed model": lambda f, s: f.update({"assets/asr/vi.tzf.z": b"as r"}), "extra asset": lambda f, s: f.update({"assets/x": b""}),
                "missing asset": lambda f, s: f.pop("assets/clips/pack.tsv"), "extra file": lambda f, s: f.update({"notes.txt": b""}),
                "microphone code": lambda f, s: f.update({"classes2.dex": b"..Landroid/media/AudioRecord;"}),
                "network code": lambda f, s: f.update({"classes2.dex": b"..Ljava/net/HttpURLConnection;"}),
                "compressed model": lambda f, s: s.discard("assets/asr/vi.tzf.z"),
                "other ABI": lambda f, s: f.update({"lib/x86_64/libvpmt.so": b""}),
            }.items():
                with self.subTest(name), self.assertRaises(variants.Bad):
                    self.package(change)
            with self.subTest("no VAD, and nobody listed it"), self.assertRaises(variants.Bad):
                self.package(lambda f, s: f.pop("assets/asr/silero_vad.onnx.z"), lambda text: "".join(l + "\n" for l in text.splitlines() if "silero_vad" not in l))
            for name, change in {
                "other commit": ("assets/build.json", lambda d: d.replace(b"a" * 40, b"b" * 40)),
                "recording without attribution": ("assets/notices/Audio.txt", lambda d: d.replace(b"one:", b"two:")),
                "other model": ("assets/mt/vi-en/files.sha256", lambda d: b"en-vi"),
                "a model that is not packed": ("assets/asr/vi.tzf.z", lambda d: gzip.decompress(d)),
                "a model of another size": ("assets/asr/vi.tzf.z", lambda d: gzip.compress(b"x")),
                "library with a foreign name": ("lib/arm64-v8a/libvpmt.so", lambda d: library(["Java_vn_voicepebble_mt_Translator_x", "leak"])),
            }.items():
                path, edit = change
                kept = {}

                def both(files, stored):
                    files[path] = kept["new"] = edit(files[path])

                def listed(text):
                    return "".join(f"{path}\t{len(kept['new'])}\t{sha(kept['new'])}\n" if line.startswith(path + "\t") else line + "\n" for line in text.splitlines())
                with self.subTest(name), self.assertRaises((variants.Bad, elf.Bad)):
                    self.package(both, listed)
        finally:
            sys.stdout.close()
            sys.stdout = real


if __name__ == "__main__":
    unittest.main()
