#!/bin/sh
# Runs the on-device self-test and prints what it found.
#
#   ./selftest.sh                 # first attached device
#   ./selftest.sh emulator-5562   # a named one
#
# The debug build carries a hidden activity that runs the checks needing a real Android runtime:
# the keystore signing and later unwrapping, a camera JPEG becoming a portrait, current local state
# surviving an encrypted save and reload, and two controllers in one process talking through a radio
# that never touches Bluetooth. Nothing here is in the release APK.
#
# Exit status is 0 only when every check passed. The output contract is on the app's own log tag,
# so this never has to scrape a UI.

set -u

SERIAL="${1:-}"
SDK="${ANDROID_SDK_ROOT:-$HOME/.local/android-sdk}"
ADB="$SDK/platform-tools/adb"
HERE=$(cd "$(dirname "$0")" && pwd)
APK="$HERE/android/app/build/outputs/apk/debug/app-debug.apk"
TAG=Sidle
LIMIT=300
# The debug build carries an application id suffix, so the package is not the release one; ask the
# APK rather than guessing.
AAPT=$(ls "$SDK"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1)

if [ ! -x "$ADB" ]; then
    echo "selftest: no adb at $ADB" >&2
    exit 2
fi

if [ -n "$SERIAL" ]; then
    ADB="$ADB -s $SERIAL"
fi

if ! $ADB get-state >/dev/null 2>&1; then
    echo "selftest: no device${SERIAL:+ $SERIAL}" >&2
    exit 2
fi

echo "selftest: building the debug APK"
( cd "$HERE/android" && ./gradlew assembleDebug --console=plain -q ) || {
    echo "selftest: the build failed" >&2
    exit 2
}

if [ ! -f "$APK" ]; then
    echo "selftest: no APK at $APK" >&2
    exit 2
fi

PACKAGE=$("$AAPT" dump badging "$APK" 2>/dev/null \
    | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -1)
ACTIVITY=com.sidle.app.SelfTestActivity
if [ -z "$PACKAGE" ]; then
    echo "selftest: could not read the package name from $APK" >&2
    exit 2
fi

echo "selftest: installing $(basename "$APK")"
$ADB install -r "$APK" >/dev/null || {
    echo "selftest: the install failed" >&2
    exit 2
}

$ADB shell am force-stop "$PACKAGE" >/dev/null 2>&1
$ADB logcat -c >/dev/null 2>&1
$ADB shell am start -W -n "$PACKAGE/$ACTIVITY" >/dev/null 2>&1 || {
    echo "selftest: the self-test activity would not start" >&2
    exit 2
}

echo "selftest: waiting for a verdict"
waited=0
while [ "$waited" -lt "$LIMIT" ]; do
    if $ADB logcat -d -s "$TAG" 2>/dev/null | grep -q "SELFTEST DONE"; then
        break
    fi
    sleep 2
    waited=$((waited + 2))
done

RESULT=$($ADB logcat -d -s "$TAG" 2>/dev/null | grep "SELFTEST" | sed 's/^.*SELFTEST/SELFTEST/')

if [ -z "$RESULT" ]; then
    echo "selftest: the app said nothing in ${LIMIT}s" >&2
    exit 1
fi

echo "$RESULT"

if ! echo "$RESULT" | grep -q "^SELFTEST DONE"; then
    echo "selftest: no verdict in ${LIMIT}s" >&2
    exit 1
fi

if echo "$RESULT" | grep -q "^SELFTEST FAIL"; then
    exit 1
fi

exit 0
