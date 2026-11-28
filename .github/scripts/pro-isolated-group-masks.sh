#!/usr/bin/env bash
set -euo pipefail
receipt=pro-isolated-group-masks
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '24c567d640c88abdf180f8a51c0c421b5b4fd8f2' "$receipt/application-commit.txt"
grep -Fx 'e3aa58e34172ef565bf60f277a17a001622b1fe8' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*ProGroupMaskTest' --tests '*ProLayerTreeTest' --tests '*ProSavedSelectionsTest' --tests '*ProMaskCoverageTest' --tests '*ProCompoundSelectionTest' :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/test-results/testDebugUnitTest/TEST-*ProGroupMaskTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProLayerTreeTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProSavedSelectionsTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProMaskCoverageTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProCompoundSelectionTest.xml "$receipt/"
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
test_class='com.greenezone.gzphotoeditor.AndroidProGroupMaskCodecTest,com.greenezone.gzphotoeditor.AndroidProGroupMaskRasterTest,com.greenezone.gzphotoeditor.AndroidProHierarchyGestureTest,com.greenezone.gzphotoeditor.AndroidProGroupRasterTest,com.greenezone.gzphotoeditor.AndroidProLayerHierarchyCodecTest,com.greenezone.gzphotoeditor.AndroidProPaintedMaskCodecTest,com.greenezone.gzphotoeditor.AndroidProSavedSelectionsCodecTest,com.greenezone.gzphotoeditor.AndroidProSavedSelectionGestureTest'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
suite_status=0
timeout 480s adb shell am instrument -w -r -e class "$test_class" "$runner" | tee "$receipt/instrumentation.txt" || suite_status=1
grep -Fx 'OK (33 tests)' "$receipt/instrumentation.txt" || suite_status=1
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
