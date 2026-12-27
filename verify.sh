#!/bin/sh
# Everything that can be proved without a phone, in one command.
#
#   1. the portable core, with a plain JDK
#   2. the app's own tests, on the JVM under Robolectric
#   3. a clean, offline release build
#
# A green run here means the code compiles, the rules hold, and the release artifact can be produced
# from a cold build directory with no network. It says nothing about a radio, a camera, or a handset.
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

echo "== portable core =="
JAVA_HOME="${JAVA_HOME:-$HOME/.local/jdk}" "$ROOT/build.sh"

echo ""
echo "== app tests =="
JAVA_HOME="${JAVA_HOME:-$HOME/.local/jdk}" "$ROOT/apptest.sh" --offline --rerun-tasks

echo ""
echo "== release build =="
cd "$ROOT/android"
JAVA_HOME="${JAVA_HOME:-$HOME/.local/jdk}" PATH="${JAVA_HOME:-$HOME/.local/jdk}/bin:$PATH" \
    ./gradlew clean assembleRelease --offline --console=plain

echo ""
echo "Verification: PASS (core suite, app tests, clean offline release build)"
