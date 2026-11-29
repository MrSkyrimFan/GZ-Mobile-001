#!/usr/bin/env bash
set -euo pipefail
receipt=pro-isolated-group-masks
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '668ac2b76c6464aebf692aebf7a692a3a4a79007' "$receipt/application-commit.txt"
grep -Fx '4015eb98f02ce345e780aed538fe4e35f63061b9' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*ProGroupMaskTest' --tests '*ProLayerTreeTest' --tests '*ProSavedSelectionsTest' --tests '*ProMaskCoverageTest' --tests '*ProCompoundSelectionTest' --tests '*ProSubjectExtractionTest' --tests '*ProEffectStackTest' --tests '*ProSelectionRefinementTest' --tests '*ProProjectedSelectionRefinementTest' :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/test-results/testDebugUnitTest/TEST-*ProGroupMaskTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProLayerTreeTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProSavedSelectionsTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProMaskCoverageTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProCompoundSelectionTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProSubjectExtractionTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProEffectStackTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProSelectionRefinementTest.xml app/build/test-results/testDebugUnitTest/TEST-*ProProjectedSelectionRefinementTest.xml "$receipt/"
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
test_class='com.greenezone.gzphotoeditor.AndroidProGroupMaskCodecTest,com.greenezone.gzphotoeditor.AndroidProGroupMaskRasterTest,com.greenezone.gzphotoeditor.AndroidProHierarchyGestureTest,com.greenezone.gzphotoeditor.AndroidProGroupRasterTest,com.greenezone.gzphotoeditor.AndroidProLayerHierarchyCodecTest,com.greenezone.gzphotoeditor.AndroidProPaintedMaskCodecTest,com.greenezone.gzphotoeditor.AndroidProSavedSelectionsCodecTest,com.greenezone.gzphotoeditor.AndroidProSavedSelectionGestureTest,com.greenezone.gzphotoeditor.AndroidProSubjectPanelTest,com.greenezone.gzphotoeditor.AndroidProSubjectMatteTest,com.greenezone.gzphotoeditor.AndroidProEffectStackRasterTest,com.greenezone.gzphotoeditor.AndroidProEffectStackIntegrationTest,com.greenezone.gzphotoeditor.AndroidProOrderedEffectsPanelTest,com.greenezone.gzphotoeditor.AndroidProDepartureContractTest#zeroLayerSetupCancelKeepsSetupAndDiscardRestoresEntry,com.greenezone.gzphotoeditor.AndroidProCompoundMaskGestureTest,com.greenezone.gzphotoeditor.AndroidProCompoundMaskCodecTest,com.greenezone.gzphotoeditor.AndroidProSelectionRefinementPanelTest'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
suite_status=0
timeout 480s adb shell am instrument -w -r -e class "$test_class" "$runner" | tee "$receipt/instrumentation.txt" || suite_status=1
grep -Fx 'OK (74 tests)' "$receipt/instrumentation.txt" || suite_status=1
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
