#!/usr/bin/env bash
#
# Installs the app and its tests on the connected emulator or device, and runs them.
#
# Usage: scripts/run-device-tests.sh APP_APK TEST_APK OUTPUT_DIR
#
# An x86_64 emulator needs a system image that translates arm64: "Google APIs" of Android 11 or later.

set -euo pipefail

app=$1
tests=$2
out=$3
package=dev.mutwakil.androidide

mkdir -p "$out"

abis=$(adb shell getprop ro.product.cpu.abilist | tr -d '\r')
echo "ABIs of the device: $abis"
if [[ ",$abis," != *,arm64-v8a,* ]]; then
	echo "::error::The device does not run arm64-v8a apps"
	exit 1
fi

# The tests expect the colors of the dark theme
adb shell cmd uimode night yes
# Animations make screens slow to settle
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
	adb shell settings put global "$scale" 0
done

adb install -r -g --abi arm64-v8a "$app"
adb install -r -g "$tests"
adb logcat -c || true

# "am instrument" succeeds even if tests fail, so its output tells. Without the package it looks for tests in
# every class of the libraries.
status=0
timeout 900 adb shell am instrument -w -e package "$package" "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/result.txt" || status=$?

adb logcat -d > "$out/logcat.txt" || true
adb pull "/sdcard/Android/data/$package/files/screenshots" "$out/" || true

if [[ $status -ne 0 ]] || ! grep -q '^OK (' "$out/result.txt"; then
	echo "::error::The device tests failed"
	grep -E "FATAL EXCEPTION|Fatal signal|UnsatisfiedLinkError" -A 25 "$out/logcat.txt" | tail -80 || true
	exit 1
fi
