#!/usr/bin/env bash
set -euo pipefail
receipt=regular-linear-optical-correction
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'ab482017674cdf6dddb4e400e4897865f34a44e8' "$receipt/application-commit.txt"
grep -Fx '59792ee1a40b2fa17f508b151a680418b7323c25' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularDngSourceTest' --tests '*PrecisionTiff16ReaderTest' --tests '*RegularTiffSourceTest' --tests '*PrecisionTiff16Test' --tests '*PrecisionWorkingProfilesTest' --tests '*RegularTiffDevelopSourceTest' --tests '*DngLosslessJpegTest' --tests '*DngSensorTest' --tests '*DngColorTransformTest' --tests '*RegularPrecisionSourceTest' --tests '*PrecisionPng16Test' --tests '*RegularOpticsTest' :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/test-results/testDebugUnitTest/TEST-*PrecisionTiff16ReaderTest.xml app/build/test-results/testDebugUnitTest/TEST-*RegularTiffSourceTest.xml app/build/test-results/testDebugUnitTest/TEST-*PrecisionTiff16Test.xml app/build/test-results/testDebugUnitTest/TEST-*PrecisionWorkingProfilesTest.xml app/build/test-results/testDebugUnitTest/TEST-*RegularTiffDevelopSourceTest.xml app/build/test-results/testDebugUnitTest/TEST-*DngLosslessJpegTest.xml app/build/test-results/testDebugUnitTest/TEST-*RegularDngSourceTest.xml app/build/test-results/testDebugUnitTest/TEST-*DngSensorTest.xml app/build/test-results/testDebugUnitTest/TEST-*DngColorTransformTest.xml app/build/test-results/testDebugUnitTest/TEST-*RegularPrecisionSourceTest.xml app/build/test-results/testDebugUnitTest/TEST-*PrecisionPng16Test.xml app/build/test-results/testDebugUnitTest/TEST-*RegularOpticsTest.xml "$receipt/"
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
test_class='com.greenezone.gzphotoeditor.AndroidRegularDngRouteTest,com.greenezone.gzphotoeditor.AndroidRegularDngRetentionTest,com.greenezone.gzphotoeditor.AndroidRegularDngNativeCodecTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionRouteTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionNativeTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionExportTest,com.greenezone.gzphotoeditor.AndroidRegularTiff16RouteTest,com.greenezone.gzphotoeditor.AndroidRegularTiffImportTest,com.greenezone.gzphotoeditor.AndroidRegularTiffNativeCodecTest'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
suite_status=0
timeout 480s adb shell am instrument -w -r -e class "$test_class" "$runner" | tee "$receipt/instrumentation.txt" || suite_status=1
grep -Fx 'OK (20 tests)' "$receipt/instrumentation.txt" || suite_status=1
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
