#!/bin/sh
# The app's own unit tests, on the JVM, with no emulator and no phone.
#
# The core is tested by ./build.sh with a plain JDK and nothing else. This is the other half: code that
# needs a real Context and real widget classes, run under JUnit 4 and Robolectric. The two-phone flows
# still need ./selftest.sh, because the keystore that holds an identity is not something a JVM can
# pretend to have.
set -e

export JAVA_HOME="${JAVA_HOME:-$HOME/.local/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"

cd "$(dirname "$0")/android"
./gradlew testDebugUnitTest --console=plain "$@"

results=app/build/test-results/testDebugUnitTest
if [ -d "$results" ]; then
    total=0
    failed=0
    for report in "$results"/*.xml; do
        [ -f "$report" ] || continue
        tests=$(sed -n 's/.*tests="\([0-9]*\)".*/\1/p' "$report" | head -1)
        bad=$(sed -n 's/.*failures="\([0-9]*\)".*/\1/p' "$report" | head -1)
        total=$((total + ${tests:-0}))
        failed=$((failed + ${bad:-0}))
    done
    if [ "$failed" -eq 0 ]; then
        echo "App tests: PASS $total/$total"
    else
        echo "App tests: FAIL $failed of $total"
        exit 1
    fi
fi
