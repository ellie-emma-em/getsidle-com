#!/bin/sh
# The app's own unit tests, on the JVM, with no emulator and no phone.
#
# The core is tested by ./build.sh with a plain JDK and nothing else. This is the other half: code that
# needs a real Context and real widget classes, run under JUnit 4 and Robolectric. Two phones are
# stood up with in-memory identities for these; the cases that need a real Keystore key or a real JPEG
# decoder still belong to ./selftest.sh on a device.
set -e

export JAVA_HOME="${JAVA_HOME:-$HOME/.local/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"

cd "$(dirname "$0")/android"
./gradlew testDebugUnitTest --console=plain "$@"

# Gradle exits zero on a build that ran no tests at all, so the reports are counted here rather than
# trusted. A missing report is a failure: silence is not a pass.
results=app/build/test-results/testDebugUnitTest
if [ ! -d "$results" ]; then
    echo "App tests: FAIL no test reports in $results" >&2
    exit 1
fi
total=0
failed=0
reports=0
for report in "$results"/*.xml; do
    [ -f "$report" ] || continue
    reports=$((reports + 1))
    tests=$(sed -n 's/.*tests="\([0-9]*\)".*/\1/p' "$report" | head -1)
    bad=$(sed -n 's/.*failures="\([0-9]*\)".*/\1/p' "$report" | head -1)
    err=$(sed -n 's/.*errors="\([0-9]*\)".*/\1/p' "$report" | head -1)
    total=$((total + ${tests:-0}))
    failed=$((failed + ${bad:-0} + ${err:-0}))
done
if [ "$reports" -eq 0 ] || [ "$total" -eq 0 ]; then
    echo "App tests: FAIL no tests were reported" >&2
    exit 1
fi
if [ "$failed" -ne 0 ]; then
    echo "App tests: FAIL $failed of $total" >&2
    exit 1
fi
echo "App tests: PASS $total/$total"
