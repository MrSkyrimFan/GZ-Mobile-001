#!/usr/bin/env bash
set -euo pipefail
receipt=pro-02-legacy-writer
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
expected_parent=9fbd563acd7b37bf78adcecf04a05c26e4c40b14
git rev-parse HEAD^ | tee "$receipt/baseline.txt"
grep -Fx "$expected_parent" "$receipt/baseline.txt"
git diff --exit-code "$expected_parent" HEAD -- app/src/main app/build.gradle.kts gradle gradle.properties settings.gradle.kts build.gradle.kts .github/scripts/android-test-with-receipts.sh
adb shell getprop dalvik.vm.heapgrowthlimit | tee "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:assembleDebug :app:assembleDebugAndroidTest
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
test_class='com.greenezone.gzphotoeditor.AndroidProLegacyWriterProbeTest#captureCanonicalLegacyWriterBytes'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
adb shell am instrument -w -r -e class "$test_class" "$runner" | tee "$receipt/instrumentation.txt"
grep -Fx 'OK (1 test)' "$receipt/instrumentation.txt"
for v in 5 6 7; do
  name="prostore-v$v.json"
  adb exec-out run-as "$app_id" cat "files/pro02-fixtures/$name" > "$receipt/$name"
  test -s "$receipt/$name"
done
(cd "$receipt" && sha256sum prostore-v5.json prostore-v6.json prostore-v7.json) | tee "$receipt/fixtures.sha256"
