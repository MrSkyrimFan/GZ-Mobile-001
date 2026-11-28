#!/usr/bin/env bash
set -euo pipefail
receipt=regular-dng-open-history-export
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '8c4816fc393b688fc477d3e9fabe21f0c39be144' "$receipt/application-commit.txt"
grep -Fx '4a5c01cc6a77ee03a5b200c16cb50bf4370afa73' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularDngSourceTest' --tests '*PrecisionTiff16Test' --tests '*PrecisionWorkingProfilesTest' --tests '*RegularTiffDevelopSourceTest' --tests '*DngLosslessJpegTest' --tests '*DngSensorTest' --tests '*DngColorTransformTest' --tests '*RegularPrecisionSourceTest' --tests '*PrecisionPng16Test' :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/test-results/testDebugUnitTest/TEST-*PrecisionTiff16Test.xml app/build/test-results/testDebugUnitTest/TEST-*PrecisionWorkingProfilesTest.xml app/build/test-results/testDebugUnitTest/TEST-*RegularTiffDevelopSourceTest.xml app/build/test-results/testDebugUnitTest/TEST-*DngLosslessJpegTest.xml app/build/test-results/testDebugUnitTest/TEST-*RegularDngSourceTest.xml app/build/test-results/testDebugUnitTest/TEST-*DngSensorTest.xml app/build/test-results/testDebugUnitTest/TEST-*DngColorTransformTest.xml app/build/test-results/testDebugUnitTest/TEST-*RegularPrecisionSourceTest.xml app/build/test-results/testDebugUnitTest/TEST-*PrecisionPng16Test.xml "$receipt/"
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
test_class='com.greenezone.gzphotoeditor.AndroidRegularDngRouteTest,com.greenezone.gzphotoeditor.AndroidRegularDngRetentionTest,com.greenezone.gzphotoeditor.AndroidRegularDngNativeCodecTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionRouteTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionNativeTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionExportTest,com.greenezone.gzphotoeditor.AndroidRegularTiff16RouteTest'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
suite_status=0
adb shell am instrument -w -r -e class "$test_class" "$runner" | tee "$receipt/instrumentation.txt" || suite_status=1
grep -Fx 'OK (15 tests)' "$receipt/instrumentation.txt" || suite_status=1
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
