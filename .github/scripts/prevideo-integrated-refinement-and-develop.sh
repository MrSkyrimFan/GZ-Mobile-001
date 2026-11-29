#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-integrated-refinement-and-develop
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '1e21dbd90675e75d30625746f5e8224d6ce65e25' "$receipt/application-commit.txt"
grep -Fx 'fe2e1339293366686417f95cf1676e1379ce4dfa' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/test-results/testDebugUnitTest/TEST-*.xml "$receipt/"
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
run_group() {
  local name="$1" count="$2" classes="$3"
  local log="$receipt/instrumentation-$name.txt"
  timeout 720s adb shell am instrument -w -r -e class "$classes" "$runner" | tee "$log" || suite_status=1
  grep -Fx "OK ($count tests)" "$log" || suite_status=1
  grep -Fx "INSTRUMENTATION_CODE: -1" "$log" || suite_status=1
}
run_group pro 80 'com.greenezone.gzphotoeditor.AndroidProGroupMaskCodecTest,com.greenezone.gzphotoeditor.AndroidProGroupMaskRasterTest,com.greenezone.gzphotoeditor.AndroidProHierarchyGestureTest,com.greenezone.gzphotoeditor.AndroidProGroupRasterTest,com.greenezone.gzphotoeditor.AndroidProLayerHierarchyCodecTest,com.greenezone.gzphotoeditor.AndroidProPaintedMaskCodecTest,com.greenezone.gzphotoeditor.AndroidProSavedSelectionsCodecTest,com.greenezone.gzphotoeditor.AndroidProSavedSelectionGestureTest,com.greenezone.gzphotoeditor.AndroidProSubjectPanelTest,com.greenezone.gzphotoeditor.AndroidProSubjectMatteTest,com.greenezone.gzphotoeditor.AndroidProEffectStackRasterTest,com.greenezone.gzphotoeditor.AndroidProEffectStackIntegrationTest,com.greenezone.gzphotoeditor.AndroidProOrderedEffectsPanelTest,com.greenezone.gzphotoeditor.AndroidProDepartureContractTest,com.greenezone.gzphotoeditor.AndroidProCompoundMaskGestureTest,com.greenezone.gzphotoeditor.AndroidProCompoundMaskCodecTest,com.greenezone.gzphotoeditor.AndroidProSelectionRefinementPanelTest'
run_group regular 21 'com.greenezone.gzphotoeditor.AndroidRegularCatalogStoreTest,com.greenezone.gzphotoeditor.AndroidRegularCatalogPanelTest,com.greenezone.gzphotoeditor.AndroidRegularCatalogRouteTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionRouteTest,com.greenezone.gzphotoeditor.AndroidRegularPrecisionExportTest,com.greenezone.gzphotoeditor.AndroidRegularTiffImportTest,com.greenezone.gzphotoeditor.AndroidRegularTiffNativeCodecTest'
run_group creative 44 'com.greenezone.gzphotoeditor.AndroidBackNavigationTest,com.greenezone.gzphotoeditor.AndroidCollagePickerOwnershipTest,com.greenezone.gzphotoeditor.CollageExportUiTest,com.greenezone.gzphotoeditor.AndroidGifDepartureContractTest,com.greenezone.gzphotoeditor.AndroidGifExportRecoveryTest,com.greenezone.gzphotoeditor.AndroidGifBorrowedArgbParityTest'
cat "$receipt"/instrumentation-*.txt > "$receipt/instrumentation.txt"
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
