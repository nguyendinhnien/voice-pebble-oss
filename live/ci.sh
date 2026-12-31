#!/usr/bin/env bash
# The one build of the app with live translation, on a fresh standard GitHub-hosted Ubuntu runner. Never on a QA machine.
#
# live/ci.sh setup | inputs | tests | native | hear | package | check | collect
#
# Each stage is a step of .github/workflows/voice-pebble-v02-live.yml and writes its log into the evidence. It follows
# bench/ci.sh, which has built the measuring app: cheap checks and tests before the long build, so that a failed test leaves
# no APK, and the APK is uploaded before anything looks for faults in it.
set -euo pipefail
cd "$(dirname "$0")/.."
export LC_ALL=C.UTF-8
stage="${1:?stage}"

test "${GITHUB_ACTIONS:-}" = true
test "$GITHUB_REPOSITORY" = "REPLACE_WITH_YOUR_FORK/voice-pebble"
test "$GITHUB_REF" = refs/heads/ci/voice-pebble-v02-live-01
test "$GITHUB_RUN_NUMBER" = 1
test "$GITHUB_RUN_ATTEMPT" = 1
test "$GITHUB_SHA" = "$(git rev-parse HEAD)"

base="$RUNNER_TEMP/live"
delivery="$base/delivery" evidence="$base/evidence"
mkdir -p "$base"/{jdk,android,home,tmp,bin,download,sdk/platforms,sdk/build-tools,sdk/ndk} "$delivery" "$evidence/logs"
export JAVA_HOME="$base/jdk" GRADLE_USER_HOME="$base/gradle-home"
export ANDROID_HOME="$base/sdk" ANDROID_SDK_ROOT="$base/sdk" ANDROID_USER_HOME="$base/android"
# The image sets these to NDK 27.
unset ANDROID_NDK_HOME ANDROID_NDK_ROOT ANDROID_NDK ANDROID_SDK_HOME
export JAVA_TOOL_OPTIONS="-Duser.home=$base/home -Djava.io.tmpdir=$base/tmp"
export PATH="$JAVA_HOME/bin:$base/bin:$PATH"
tools="$ANDROID_HOME/build-tools/35.0.0"
ndk="$ANDROID_HOME/ndk/28.2.13676358"
apk="$delivery/voice-pebble-0.2.0-live01.apk"
marian="mt/.work/build/marian/arm64-v8a"

clean() { test -z "$(git status --porcelain)" || { git status --porcelain; return 1; }; }
gradle() { "$base/gradle-8.11.1/bin/gradle" --no-daemon --no-build-cache --console plain -Pandroid.builder.sdkDownload=false "$@"; }
room() { date -u +%FT%TZ; nproc; free -m; df -h "$PWD" "$base"; df -h /dev/shm || true; }

download() { # url, name, checksum
    curl -qfsSL --proto '=https' --proto-redir '=https' --retry 5 --retry-all-errors --connect-timeout 20 "$1" -o "$base/download/$2"
    case ${#3} in 64) echo "$3  $base/download/$2" | sha256sum -c - ;; 40) echo "$3  $base/download/$2" | sha1sum -c - ;; *) return 1 ;; esac
}

run_setup() {
    room
    echo "Image ${ImageOS:-unknown} ${ImageVersion:-unknown}"
    # The tests keep their files there, unless it is noexec, see bench/core/build.gradle.kts.
    grep -F ' /dev/shm ' /proc/mounts || echo "no /dev/shm"
    clean
    ln -s "$(command -v clang-18)" "$base/bin/clang" # The compiler v0.1 used for the recognizer.
    download https://corretto.aws/downloads/resources/17.0.21.1.2/amazon-corretto-17.0.21.1.2-linux-x64.tar.gz jdk.tar.gz d8a350b5988f58e6186ddc1db584af170e9d56862816d4a578e9570d85307e2c
    download https://services.gradle.org/distributions/gradle-8.11.1-bin.zip gradle.zip f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6
    download https://dl.google.com/android/repository/platform-35_r02.zip platform.zip 0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0
    download https://dl.google.com/android/repository/build-tools_r35_linux.zip bt.zip bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88
    download https://dl.google.com/android/repository/platform-tools_r37.0.3-linux.zip pt.zip 214548146cadb2ca3508143d8a1d4be4c59de5bb837253e3ede89ed74cf450d1
    # Google publishes only a SHA1 for this one, see docs/v0.1.0/TINYASR-NOTICE.md.
    download https://dl.google.com/android/repository/android-ndk-r28c-linux.zip ndk.zip a7b54a5de87fecd125a17d54f73c446199e72a64
    tar -xzf "$base/download/jdk.tar.gz" --strip-components=1 -C "$JAVA_HOME"
    unzip -q "$base/download/gradle.zip" -d "$base"
    unzip -q "$base/download/platform.zip" -d "$ANDROID_HOME/platforms"
    unzip -q "$base/download/bt.zip" -d "$ANDROID_HOME/build-tools"
    mv "$ANDROID_HOME/build-tools/android-15" "$tools"
    unzip -q "$base/download/pt.zip" -d "$ANDROID_HOME"
    unzip -q "$base/download/ndk.zip" -d "$ANDROID_HOME/ndk"
    mv "$ANDROID_HOME/ndk/android-ndk-r28c" "$ndk"
    rm -r "$base/download"
    grep -Fx 'Pkg.Revision = 28.2.13676358' "$ndk/source.properties"
    test -f "$ANDROID_HOME/platforms/android-35/android.jar"
    # Java 17 sources next to compileSdk 35 need an image of the JDK made from these. v0.1 had no such sources in its app.
    test -f "$ANDROID_HOME/platforms/android-35/core-for-system-modules.jar"
    test -f "$JAVA_HOME/lib/jrt-fs.jar"
    for tool in javac jmod jlink; do test -x "$JAVA_HOME/bin/$tool"; done
    java -version
    clang --version | head -1
    "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang" --version | head -1
    cmake --version | head -1
    ninja --version
    "$tools/aapt2" version
    "$tools/apksigner" version
    room
}

run_inputs() {
    echo '8e4e531463e18736eed94faf5a0916f9ef6afa28ced2caf3c27d6c324e6aff3b  tinyasr/inputs.sha256' | sha256sum -c -
    python3 -I bench/variants.py ready
    python3 -I bench/test_bench.py
    python3 -I live/test_live.py
    test -f app/src/main/res/drawable-xxxhdpi/pebble_foreground.png
    bash mt/build-marian.sh models
    python3 -I bench/stage.py --inputs a
    bash mt/build-marian.sh sources
    clean
}

# The library of v0.1 comes first: Gradle wants it before it compiles the app, and it takes about a minute.
run_tests() {
    local failed=0
    bash tinyasr/prepare.sh
    grep -Fx 'Pkg.Revision = 28.2.13676358' tinyasr/.work/sysroot/source.properties
    (cd tinyasr/prepared && sha256sum -c artifacts.sha256)
    gradle --continue :core:check :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin || failed=1
    count_tests bench/core/build/test-results | tee "$evidence/tests.txt"
    count_tests app/build/test-results | tee "$evidence/tests-app.txt"
    python3 tools/test_receipt.py || failed=1 # Every test of v0.1 is there.
    python3 tools/test_checkpoint_sqlite.py || failed=1
    for list in tests tests-app; do echo "$list: $(tail -n 1 "$evidence/$list.txt")" >> "$GITHUB_STEP_SUMMARY"; done
    clean
    return "$failed"
}

count_tests() {
    python3 -I - "$1" <<'PY'
import sys
import xml.etree.ElementTree as tree
from pathlib import Path
total = dict(tests=0, failures=0, errors=0, skipped=0)
for path in sorted(Path(sys.argv[1]).rglob("*.xml")):
    suite = tree.parse(path).getroot()
    counts = {key: int(suite.get(key, 0)) for key in total}
    print(path.parent.name, suite.get("name").rsplit(".", 1)[-1], *(f"{k} {v}" for k, v in counts.items()), sep="\t")
    for key, value in counts.items():
        total[key] += value
print("all", *(f"{k} {v}" for k, v in total.items()), sep="\t")
PY
}

build_marian() { bash mt/build-marian.sh native arm64-v8a; }

# arm64 first. Packaging only copies what this leaves behind and compiles no native code. The short parts come first.
run_native() {
    bash bench/build-asr.sh
    bash bench/build-asr-host.sh # For run_hear.
    room
    # After an error the rest is compiled too, to have all errors at once. If there is none then, it was no fault of the
    # sources, for example a compiler that ran out of memory, and the script goes on from there, once.
    time build_marian || { cmake --build "$marian" --target vpmt --parallel 2 -- -k 0 && build_marian; } || return 1
    python3 -I bench/elf.py mt/prepared/marian/jniLibs/arm64-v8a/libvpmt.so Java_vn_voicepebble_mt_ libc.so libm.so libdl.so liblog.so libandroid.so
    room
    clean
}

# The files of the APK are collected here. Before that, the code of the app loads the recognizer and all recordings from the
# same files under the names of the measuring app, with the same engine built for this computer. If that fails, nothing is
# packaged.
run_hear() {
    local failed=0
    python3 -I bench/stage.py a "$GITHUB_SHA"
    gradle :core:asrTest -PasrAssets="$PWD/bench/app/stage/a/assets" || failed=1
    count_tests bench/core/build/test-results/asrTest | tee "$evidence/tests-asr.txt"
    echo "recognizer from the staged files: $(tail -n 1 "$evidence/tests-asr.txt")" >> "$GITHUB_STEP_SUMMARY"
    grep -E $'^all\ttests [1-9][0-9]*\tfailures 0\terrors 0\tskipped 0$' "$evidence/tests-asr.txt" || failed=1
    python3 -I live/stage.py "$GITHUB_SHA"
    clean
    return "$failed"
}

run_package() {
    gradle :app:assembleTrial
    cp app/build/outputs/apk/trial/app-trial.apk "$apk"
    # Only now there is a key for certain. If this fails, the check of the APK says so, and the APK is there all the same.
    gradle :app:signingReport | tee "$base/signing.log" || true
    awk '/^Variant: /{mine=($2=="trial")} mine && /^SHA-256: /{print $2; exit}' "$base/signing.log" > "$base/cert"
    # Only facts here, no verdict: whatever is wrong with the APK, it is uploaded next.
    cp app/stage/contents.tsv "$delivery/contents.tsv"
    cp -R app/stage/assets/notices "$delivery/NOTICE"
    cp app/stage/assets/clips/pack.tsv "$delivery/samples.tsv"
    {
        echo "Voice Pebble 0.2 thử, live translation on trial, internal. One debug key made for this run."
        echo "apk $(basename "$apk") $(stat -c %s "$apk") bytes"
        echo "sha256 $(sha256sum "$apk" | cut -d' ' -f1)"
        echo "commit $GITHUB_SHA"
        echo "run $GITHUB_SERVER_URL/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID"
        "$tools/aapt2" dump badging "$apk" | sed -n "s/^package: /package: /p; /^\(min\)\{0,1\}[sS]dkVersion/p; /^targetSdkVersion/p; /^application-label:/p; /^native-code/p" || true
        echo "signer sha256 $(grep . "$base/cert" || echo unknown)"
        echo "permissions in the merged manifest:"
        "$tools/aapt2" dump permissions "$apk" || true
        for list in tests tests-app tests-asr; do echo "$list in this run: $(tail -n 1 "$evidence/$list.txt")"; done
        echo "built with Corretto 17.0.21.1.2, Gradle 8.11.1, AGP 8.9.2, Kotlin 2.1.20, SDK 35, Build Tools 35.0.0, NDK r28c"
        echo "No word here about the microphone, the screen or speed on a phone."
    } | tee "$delivery/receipt.txt"
    (cd "$delivery" && find . -type f -print0 | sort -z | xargs -0 sha256sum > "$base/sums")
    mv "$base/sums" "$delivery/SHA256SUMS"
    cat "$delivery/receipt.txt" >> "$GITHUB_STEP_SUMMARY"
}

run_check() {
    test -s "$base/cert"
    (cd "$delivery" && sha256sum --quiet -c SHA256SUMS)
    python3 -I live/check_apk.py "$apk" "$tools" "$GITHUB_SHA" "$(cat "$base/cert")" | tee "$evidence/package.txt"
    bash docs/v0.1.0/TINYASR-check-notice.sh "$apk" tinyasr/.work/sysroot/NOTICE tinyasr/prepared/assets/tinyasr/licenses/Android-sysroot.txt | tee "$evidence/notice.txt"
    clean
}

# Whatever there is, also after a failure, so nothing here may end it early. The library with its symbols makes a native
# crash on the phone readable. The two stripped ones are what goes into the APK.
run_collect() {
    set +e
    pkill -f GradleDaemon # It has left the group that bench/deadline.sh ends, and would still write.
    for library in mt/prepared/marian/jniLibs/arm64-v8a/libvpmt.so bench/.work/arm64-v8a/libvpbench.so; do
        if [ -f "$library" ]; then cp "$library" "$evidence/"; fi
    done
    if [ -f "$marian/libvpmt.so" ]; then gzip -6 -c "$marian/libvpmt.so" > "$evidence/libvpmt-with-symbols.so.gz"; fi
    find mt/.work/build/marian -maxdepth 1 -name '*.log' -exec cp {} "$evidence/logs/" \;
    if [ -d "$marian" ]; then
        find "$marian" -maxdepth 1 \( -name CMakeCache.txt -o -name .ninja_log \) -exec cp {} "$evidence/logs/" \;
    fi
    for module in bench/core app; do
        if [ -d "$module/build/test-results" ]; then mkdir -p "$evidence/$module"; cp -R "$module/build/test-results" "$evidence/$module/"; rm -rf "$evidence/$module"/test-results/*/binary; fi
    done
    if [ -d app/build ]; then
        find app/build/outputs/logs app/build/intermediates/merged_manifest* -type f \( -name '*.txt' -o -name AndroidManifest.xml \) -exec cp --backup=numbered {} "$evidence/logs/" \;
    fi
    if [ -f "$delivery/receipt.txt" ]; then cp "$delivery/receipt.txt" "$delivery/SHA256SUMS" "$evidence/"; fi
    room
    find "$evidence" -type f -printf '%s %P\n' | sort -k2 | head -n 200
}

case "$stage" in
    setup|inputs|tests|native|hear|package|check|collect) "run_$stage" 2>&1 | tee "$evidence/logs/$stage.log" ;;
    *) echo "no stage $stage" >&2; exit 2 ;;
esac
