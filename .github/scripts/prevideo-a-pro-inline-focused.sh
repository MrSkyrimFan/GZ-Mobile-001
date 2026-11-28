#!/usr/bin/env bash
set -euo pipefail
receipt=prevideo-a-pro-inline-focused
mkdir -p "$receipt"
git rev-parse HEAD | tee "$receipt/checkout.txt"
git rev-parse 'HEAD^' | tee "$receipt/application-commit.txt"
git rev-parse 'HEAD^{tree}' | tee "$receipt/checkout-tree.txt"
git rev-parse 'HEAD^^{tree}' | tee "$receipt/application-tree.txt"
grep -Fx '437e46739ad1f52461b7a85ad9e5202d07d56159' "$receipt/application-commit.txt"
grep -Fx '14c52bfc0f03ae37a2faeac97ed6461232a86f08' "$receipt/application-tree.txt"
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
receipt_dir="$receipt"
test_class='com.greenezone.gzphotoeditor.AndroidU1ProcessRecoveryTest#verifyNativeRecovery'
runner="$test_id/androidx.test.runner.AndroidJUnitRunner"
suite_status=0
adb shell am instrument -w -r -e class 'com.greenezone.gzphotoeditor.AndroidBackNavigationTest,com.greenezone.gzphotoeditor.AndroidBackRotationTest,com.greenezone.gzphotoeditor.AndroidProDepartureContractTest,com.greenezone.gzphotoeditor.AndroidProLassoGestureTest,com.greenezone.gzphotoeditor.AndroidU1ProcessRecoveryTest,com.greenezone.gzphotoeditor.AndroidU1ReviewProSaveTest,com.greenezone.gzphotoeditor.AndroidU1ReviewProShortcutsTest,com.greenezone.gzphotoeditor.AndroidRegularDepartureContractTest,com.greenezone.gzphotoeditor.AndroidU1ProBaselineTest,com.greenezone.gzphotoeditor.PhotoFirstUiTest,com.greenezone.gzphotoeditor.ProBlendRasterTest,com.greenezone.gzphotoeditor.ProCanvasInteractionTest,com.greenezone.gzphotoeditor.ProCanvasLifecycleTest,com.greenezone.gzphotoeditor.ProNamedSaveTest,com.greenezone.gzphotoeditor.ProToolOwnershipTest,com.greenezone.gzphotoeditor.ProWorkingDocumentTest,com.greenezone.gzphotoeditor.AndroidProInlineDockTest,com.greenezone.gzphotoeditor.AndroidProObjectInteractionTest,com.greenezone.gzphotoeditor.ProImportedGeometryTest' "$runner" \
  | tee "$receipt/suite.txt" || suite_status=1
grep -Fx 'OK (114 tests)' "$receipt/suite.txt" || suite_status=1
adb logcat -d | tail -n 700 > "$receipt/suite-logcat.txt"
for name in pro-inline-layers pro-layer-properties pro-inline-landscape-large-text; do
  adb exec-out run-as "$app_id" cat "files/pre-video-a-ui/$name.png" > "$receipt/$name.png" || suite_status=1
  test -s "$receipt/$name.png" || suite_status=1
done
  pro_status=0
  if adb shell pm clear "$app_id" | grep -Fx Success; then
    for phase in pro01-seed pro01-reopen; do
      if ! adb shell am instrument -w -r -e class "$test_class" -e u1ProcessPhase "$phase" "$runner" \
        | tee "$receipt_dir/pro01-native-process-$phase.txt"; then
        pro_status=1
        break
      fi
      if ! grep -F 'OK (1 test)' "$receipt_dir/pro01-native-process-$phase.txt"; then
        pro_status=1
        break
      fi
      if [[ "$phase" == pro01-seed ]]; then
        # Instrumentation can exit its process. Start a real host, verify it is
        # alive, then exercise external force-stop before the cold reopen.
        if ! adb shell am start -W -n "$app_id/com.greenezone.gzphotoeditor.MainActivity" \
             | tee "$receipt_dir/pro01-native-process-start.txt"; then
          pro_status=1
          break
        fi
        before_pid="$(adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }')"
        if [[ ! "$before_pid" =~ ^[1-9][0-9]*$ ]]; then
          printf 'Expected one live Pro host before force-stop, observed %s\n' "$before_pid"
          pro_status=1
          break
        fi
        adb shell am force-stop "$app_id"
        after_pid="$(adb shell ps -A -o PID,NAME | tr -d '\r' | awk -v app="$app_id" '$2 == app { print $1 }')"
        printf 'external force-stop package=%s before=%s after=%s\n' \
          "$app_id" "$before_pid" "${after_pid:-absent}" \
          | tee "$receipt_dir/pro01-native-process-force-stop.txt"
        if [[ -n "$after_pid" ]]; then
          pro_status=1
          break
        fi
      fi
    done
  else
    pro_status=1
  fi
  adb logcat -d -s GzPro01Process:I | tee "$receipt_dir/pro01-native-process-logcat.txt"
adb logcat -d | tail -n 500 > "$receipt/process-logcat.txt"
if [[ "$suite_status" != 0 || "$pro_status" != 0 ]]; then exit 1; fi
