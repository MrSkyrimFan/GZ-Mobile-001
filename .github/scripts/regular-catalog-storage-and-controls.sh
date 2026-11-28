#!/usr/bin/env bash
set -euo pipefail
receipt=regular-catalog-storage-and-controls
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '843dcc14af3c7de74ea9e072272c256745049164' "$receipt/application-commit.txt"
grep -Fx '56b21efae11685850a608095ea0a87f23cc19927' "$receipt/application-tree.txt"
adb shell getprop dalvik.vm.heapgrowthlimit | tr -d '\r' | tee "$receipt/heap.txt"
grep -Fxi '192m' "$receipt/heap.txt"
gradle --no-daemon --stacktrace :app:testDebugUnitTest --tests '*RegularCatalogTest' --tests '*RegularCatalogCodecTest' :app:assembleDebug :app:assembleDebugAndroidTest
cp app/build/test-results/testDebugUnitTest/TEST-*RegularCatalogTest.xml app/build/test-results/testDebugUnitTest/TEST-*RegularCatalogCodecTest.xml "$receipt/"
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
test_class='com.greenezone.gzphotoeditor.AndroidRegularCatalogStoreTest,com.greenezone.gzphotoeditor.AndroidRegularCatalogPanelTest,com.greenezone.gzphotoeditor.AndroidRegularCatalogRouteTest'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
suite_status=0
timeout 420s adb shell am instrument -w -r -e class "$test_class" "$runner" | tee "$receipt/instrumentation.txt" || suite_status=1
grep -Fx 'OK (10 tests)' "$receipt/instrumentation.txt" || suite_status=1
adb logcat -d | tail -n 700 > "$receipt/logcat.txt"
exit "$suite_status"
