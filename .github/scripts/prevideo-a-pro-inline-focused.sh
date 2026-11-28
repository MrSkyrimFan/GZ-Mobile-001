#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-a-pro-inline-focused
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^{tree}' | tee "$receipt/checkout-tree.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '8a7dc642a0edaf7214ac1a8aadfeef7f18e461a6' "$receipt/application-commit.txt"
grep -Fx '513920ef2d4ef535df985a4221b92f3a1f8d89d2' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
bash -n .github/scripts/android-test-with-receipts.sh
gradle --no-daemon --stacktrace :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
sha256sum "$apk" "$test_apk" | tee "$receipt/apks.sha256"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_id="$("$aapt" dump badging "$apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
test_id="$("$aapt" dump badging "$test_apk" | sed -n "1s/^package: name='\([^']*\)'.*$/\1/p")"
[[ "$test_id" == "$app_id.test" ]]
adb install -r "$apk"
adb install -r "$test_apk"
adb shell pm clear "$app_id" | grep -Fx Success
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
suite_status=0
adb shell am instrument -w -r -e class 'com.greenezone.gzphotoeditor.AndroidProInlineDockTest' "$runner" \
  | tee "$receipt/suite.txt" || suite_status=1
grep -Fx 'OK (8 tests)' "$receipt/suite.txt" || suite_status=1
adb logcat -d | tail -n 700 > "$receipt/suite-logcat.txt"
for name in pro-inline-layers pro-layer-properties pro-inline-landscape-large-text pro-inline-landscape-layers; do
  adb exec-out run-as "$app_id" cat "files/pre-video-a-ui/$name.png" > "$receipt/$name.png" || suite_status=1
  test -s "$receipt/$name.png" || suite_status=1
done
exit "$suite_status"
