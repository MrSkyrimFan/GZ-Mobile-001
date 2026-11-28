#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-integrated-authoring
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '884ef0852fd7d3766cee001255a5c2f4af9fc18d' "$receipt/application-commit.txt"
grep -Fx '1df6d8b460903297eb1efb6761d9ba3fc4f1ab28' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*ProMaskCoverageTest' --tests '*ProLayerTreeTest' --tests '*ProCompositeTileTest' --tests '*ProCompoundSelectionTest' --tests '*ProCompoundMaskTest' --tests '*DngSensorTest' --tests '*DngLosslessJpegTest' --tests '*DngColorTransformTest' --tests '*PrecisionPng16Test' --tests '*RegularPrecisionSourceTest' --tests '*RegularDngSourceTest' --tests '*PrecisionTiff16Test' --tests '*PrecisionWorkingProfilesTest' --tests '*RegularTiffDevelopSourceTest' :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/test-results/testDebugUnitTest/TEST-*ProMaskCoverageTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProLayerTreeTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProCompositeTileTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProCompoundSelectionTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProCompoundMaskTest.xml app/build/test-results/testDebugUnitTest/TEST-*DngSensorTest.xml app/build/test-results/testDebugUnitTest/TEST-*DngLosslessJpegTest.xml app/build/test-results/testDebugUnitTest/TEST-*DngColorTransformTest.xml app/build/test-results/testDebugUnitTest/TEST-*PrecisionPng16Test.xml app/build/test-results/testDebugUnitTest/TEST-*RegularPrecisionSourceTest.xml app/build/test-results/testDebugUnitTest/TEST-*RegularDngSourceTest.xml app/build/test-results/testDebugUnitTest/TEST-*PrecisionTiff16Test.xml app/build/test-results/testDebugUnitTest/TEST-*PrecisionWorkingProfilesTest.xml app/build/test-results/testDebugUnitTest/TEST-*RegularTiffDevelopSourceTest.xml "$receipt/"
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
test_class='com.greenezone.gzphotoeditor.AndroidProInlineDockTest,com.greenezone.gzphotoeditor.AndroidProMaskProjectionTest,com.greenezone.gzphotoeditor.AndroidProMaskSourceTest,com.greenezone.gzphotoeditor.AndroidProPaintedMaskRasterTest,com.greenezone.gzphotoeditor.AndroidProPaintedMaskCodecTest,com.greenezone.gzphotoeditor.AndroidProPaintedMaskGestureTest,com.greenezone.gzphotoeditor.AndroidProLayerHierarchyCodecTest,com.greenezone.gzphotoeditor.AndroidProGroupRasterTest,com.greenezone.gzphotoeditor.AndroidProHierarchyGestureTest,com.greenezone.gzphotoeditor.AndroidProCompoundMaskCodecTest,com.greenezone.gzphotoeditor.AndroidProCompoundMaskGestureTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionRouteTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionNativeTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionExportTest,com.greenezone.gzphotoeditor.AndroidRegularDngRouteTest,com.greenezone.gzphotoeditor.AndroidRegularDngRetentionTest,com.greenezone.gzphotoeditor.AndroidRegularDngNativeCodecTest,com.greenezone.gzphotoeditor.AndroidRegularTiff16RouteTest,com.greenezone.gzphotoeditor.AndroidGifDepartureContractTest,com.greenezone.gzphotoeditor.AndroidGifExportRecoveryTest,com.greenezone.gzphotoeditor.AndroidGifExportStageProcessTest'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
suite_status=0
adb shell am instrument -w -r -e class "$test_class" "$runner" | tee "$receipt/instrumentation.txt" || suite_status=1
grep -Fx 'OK (65 tests)' "$receipt/instrumentation.txt" || suite_status=1
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
