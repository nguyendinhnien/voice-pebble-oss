#!/usr/bin/env bash
# Kiểm hợp đồng API trên host qua đúng Translator.java và cầu JNI. Cần JAVA_HOME (JDK 17 trở lên).
# host/check.sh marian|ct2     sau khi đã chạy build-<engine>.sh sources, native host, models
set -euo pipefail
engine="${1:?marian hoặc ct2}"
cd "$(dirname "$0")/.."
classes=".work/build/$engine/check"
mkdir -p "$classes"
"$JAVA_HOME/bin/javac" -J-Xmx256m --release 17 -Xlint:all,-serial -Werror -d "$classes" src/main/java/vn/voicepebble/mt/*.java host/Check.java
"$JAVA_HOME/bin/java" -Xmx64m -Xcheck:jni -Djava.library.path=".work/build/$engine/host" -cp "$classes" \
  vn.voicepebble.mt.Check "prepared/$engine/assets"
