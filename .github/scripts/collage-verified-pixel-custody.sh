#!/usr/bin/env bash
set -euo pipefail
receipt=collage-verified-pixel-custody
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx 'b08d282976d6d2ab68c6203603f2d4896b2b83dc' "$receipt/application-commit.txt"
grep -Fx '5d0691775e725328e8c7d618951e32ee892e5d05' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest  :app:assembleDebug :app:assembleDebugAndroidTest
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
test_class='com.greenezone.gzphotoeditor.AndroidCollagePickerOwnershipTest,com.greenezone.gzphotoeditor.CollageReopenUiTest,com.greenezone.gzphotoeditor.AndroidCollageValidationTest,com.greenezone.gzphotoeditor.AndroidBackNavigationTest#dirtyTileBackAppliesExactlyOnce,com.greenezone.gzphotoeditor.AndroidBackNavigationTest#replacedTileDiscardLeavesActualCollageUnchanged,com.greenezone.gzphotoeditor.AndroidBackNavigationTest#replacedTileKeepThenApplyChangesOnlySelectedActualTile,com.greenezone.gzphotoeditor.AndroidBackNavigationTest#visibleDoneCommitsOnlySelectedActualTile,com.greenezone.gzphotoeditor.AndroidBackNavigationTest#verifiedChildReplacementKeepsTheSiblingAndCommitsTheReplacementIdentity,com.greenezone.gzphotoeditor.CollageExportUiTest'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
suite_status=0
timeout 480s adb shell am instrument -w -r -e class "$test_class" "$runner" | tee "$receipt/instrumentation.txt" || suite_status=1
grep -Fx 'OK (26 tests)' "$receipt/instrumentation.txt" || suite_status=1
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
