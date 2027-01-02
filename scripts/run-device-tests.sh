#!/usr/bin/env bash
#
# Installs the app and its tests on the connected emulator or device, and runs them.
#
# Usage: scripts/run-device-tests.sh APP_APK TEST_APK OUTPUT_DIR
#
# Use a device that is only for tests: this replaces the app, changes settings and clears the log, and undoes
# none of it.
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
# The launcher of a slow emulator may not respond, and that dialog would cover the app
adb shell settings put global hide_error_dialogs 1
# Animations make screens slow to settle
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
	adb shell settings put global "$scale" 0
done

adb install -r -g --abi arm64-v8a "$app"
adb install -r -g "$tests"

# A device that has just started is busy for a while. Android stops an app that takes more than 10 seconds to
# load, so this waits until the load of the last minute is low.
for _ in {1..30}; do
	load=$(adb shell cat /proc/loadavg | cut -d ' ' -f 1)
	echo "Load of the device: $load"
	if awk -v device_load="$load" 'BEGIN { exit !(device_load < 3) }'; then break; fi
	sleep 10
done

# "am instrument" succeeds even if tests fail, so its output tells. Without the package it looks for tests in
# every class of the libraries.
for attempt in 1 2 3; do
	status=0
	adb logcat -c || true
	timeout 900 adb shell am instrument -w -e package "$package" "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/result.txt" || status=$?
	adb logcat -d > "$out/logcat.txt" || true

	# Only if no test has run yet: the device was too slow to load the app. Any other failure counts.
	if grep -q "TestRunner: run started" "$out/logcat.txt" ||
		! grep -q "$package.*timeout publishing content providers" "$out/logcat.txt"; then
		break
	fi
	echo "::warning::The device took too long to load the app (attempt $attempt)"
done

rm -rf "$out/screenshots"
adb pull "/sdcard/Android/data/$package/files/screenshots" "$out/" || true
for file in logcat.txt screenshots/app.png screenshots/kotlin.png screenshots/java.png; do
	[[ -s "$out/$file" ]] || echo "::warning::The results have no $file"
done

if [[ $status -ne 0 ]] || ! grep -q '^OK (' "$out/result.txt"; then
	echo "::error::The device tests failed"
	grep -E "FATAL EXCEPTION|Fatal signal|UnsatisfiedLinkError" -A 25 "$out/logcat.txt" | tail -80 || true
	exit 1
fi
