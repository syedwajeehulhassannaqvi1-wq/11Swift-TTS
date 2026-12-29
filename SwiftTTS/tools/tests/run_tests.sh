#!/bin/bash
# Urdu / Arabic routing tests on a normal JDK (no Android needed). From the project root:  bash tools/tests/run_tests.sh
set -e
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SRC="$ROOT/app/src/main/java/com/wajeeh/swifttts"
OUT="$(mktemp -d)"
javac -encoding UTF-8 -d "$OUT" "$SRC/ScriptRouter.java" "$SRC/Lang.java" "$SRC/WordRules.java" "$SRC/UrduArabic.java" \
      "$SRC/DebugLog.java" "$SRC/UrduWords.java" "$SRC/UrduWordData.java" \
      "$SRC/DialPadKeys.java" "$SRC/DialPadWav.java" "$SRC/PhoneNumbers.java" "$ROOT"/tools/tests/*.java
J="java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp $OUT"
$J com.wajeeh.swifttts.RouteTest
$J com.wajeeh.swifttts.Fuzz
$J com.wajeeh.swifttts.DialTest "$ROOT"
HUB="$(mktemp -d)"
javac -encoding UTF-8 -d "$HUB" $(find "$ROOT/tools/tests/hub" -name '*.java') "$SRC/EngineHub.java" "$SRC/EngineProfile.java" \
      "$SRC/KeepPolicy.java" "$SRC/Lang.java" "$SRC/DebugLog.java"
java -cp "$HUB" com.wajeeh.swifttts.HubTest
echo "ALL TESTS PASSED"
