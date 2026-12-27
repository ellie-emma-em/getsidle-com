#!/usr/bin/env sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cd "$ROOT"

if [ -n "${JAVA_HOME:-}" ]; then
    JAVAC="$JAVA_HOME/bin/javac"
    JAVA="$JAVA_HOME/bin/java"
    JAR="$JAVA_HOME/bin/jar"
else
    JAVAC=$(command -v javac || true)
    JAVA=$(command -v java || true)
    JAR=$(command -v jar || true)
fi

if [ -z "${JAVAC:-}" ] || [ ! -x "$JAVAC" ] || [ -z "${JAVA:-}" ] || [ ! -x "$JAVA" ]; then
    echo "A JDK (9 or newer) is required. Set JAVA_HOME or put java/javac on PATH." >&2
    exit 1
fi

# Portability gate: production sources must not depend on device/framework APIs.
if grep -R -n -E '^[[:space:]]*import[[:space:]]+(android|androidx|javax\.bluetooth|java\.awt|javax\.swing|com\.google\.android)' src/main/java; then
    echo "Portability violation: device/framework import in production sources" >&2
    exit 1
fi
if grep -n -E '\.onSend[[:space:]]*\(' src/main/java/com/sidle/protocol/core/MeshGossipProtocol.java; then
    echo "Boundary violation: MeshGossipProtocol must never send through Radio" >&2
    exit 1
fi
if find src/main/java -name 'Frame.java' -print | grep -q .; then
    echo "Boundary violation: Cell is the gossip unit; do not add a Frame type" >&2
    exit 1
fi

rm -rf build
mkdir -p build/classes/main build/classes/test
find "$ROOT/src/main/java" -name '*.java' -print | sort > build/main-sources.txt
find "$ROOT/src/test/java" -name '*.java' -print | sort > build/test-sources.txt

"$JAVAC" --release 8 -Xlint:all -d build/classes/main @build/main-sources.txt
"$JAVAC" --release 8 -Xlint:all -cp build/classes/main -d build/classes/test @build/test-sources.txt

if ! "$JAVA" -cp build/classes/main:build/classes/test \
        com.sidle.protocol.test.AllTests > build/test-report.txt 2>&1; then
    cat build/test-report.txt
if ! grep -q -E '^Test result: [1-9][0-9]* passed, 0 failed$' build/test-report.txt; then
    echo "Core suite: FAIL no passing tests were reported" >&2
    exit 1
fi
    exit 1
fi
cat build/test-report.txt

"$JAR" cf build/sidle-core.jar -C build/classes/main .
echo ""
echo "Portability checks: PASS (Java 8 API/language target, no device imports, no core Frame, no engine send)"
echo "Artifact: build/sidle-core.jar"
