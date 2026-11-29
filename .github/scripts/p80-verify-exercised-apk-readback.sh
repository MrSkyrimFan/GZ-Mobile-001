#!/usr/bin/env bash
set -euo pipefail

receipt=exercised-apk-proof
mkdir "$receipt"
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT

artifact_id=15307765820
qualified_run=46249664187
qualified_head=dec941e810ce21cbb951c43f1100ca6aba95f831
expected_zip=b53f33c0c852d0b84ffc5d2c0bc57799dad6111336cb490a575b561820f13b67
api="https://api.github.com/repos/$GITHUB_REPOSITORY/actions/artifacts/$artifact_id"
curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --max-time 90 \
  -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/vnd.github+json" \
  "$api" -o "$scratch/metadata.json"
jq -e --argjson id "$artifact_id" --argjson run "$qualified_run" --arg head "$qualified_head" --arg sha "$expected_zip" \
  '.id == $id and .name == "gz-editor-pro-phone-test" and .workflow_run.id == $run and .workflow_run.head_sha == $head
   and .digest == ("sha256:" + $sha) and .expired == false' "$scratch/metadata.json" >/dev/null
jq '{id,name,size_in_bytes,digest,workflow_run: {id: .workflow_run.id,head_sha: .workflow_run.head_sha}}' \
  "$scratch/metadata.json" > "$receipt/source-artifact.json"

curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --max-time 120 \
  --max-filesize 65000000 -H "Authorization: Bearer $GH_TOKEN" -H "Accept: application/vnd.github+json" \
  "$api/zip" -o "$scratch/tested-apk.zip"
printf '%s  %s\n' "$expected_zip" "$scratch/tested-apk.zip" | sha256sum --check
printf '%s\n' "$expected_zip" > "$receipt/raw-archive-sha256.txt"
python3 - "$scratch/tested-apk.zip" "$scratch/tested-app.apk" <<'PY'
import shutil
import sys
import zipfile
with zipfile.ZipFile(sys.argv[1]) as bundle:
    objects = [member for member in bundle.infolist() if not member.is_dir()]
    assert len(objects) == 1 and objects[0].filename == "app-debug.apk"
    assert 1 <= objects[0].file_size <= 65_000_000
    with bundle.open(objects[0]) as source, open(sys.argv[2], "wb") as result:
        shutil.copyfileobj(source, result, 262144)
PY

apk="$scratch/tested-app.apk"
sha256sum "$apk" | cut -d ' ' -f 1 > "$receipt/apk-sha256.txt"
wc -c < "$apk" | tr -d ' ' > "$receipt/apk-bytes.txt"
signer="$ANDROID_HOME/build-tools/36.0.0/apksigner"
badging="$ANDROID_HOME/build-tools/36.0.0/aapt"
"$signer" verify --verbose --min-sdk-version 29 --print-certs "$apk" | tee "$receipt/apk-signature.txt"
grep -Fx 'Verified using v2 scheme (APK Signature Scheme v2): true' "$receipt/apk-signature.txt"
grep -Fx 'Number of signers: 1' "$receipt/apk-signature.txt"
"$badging" dump badging "$apk" | sed -n '/^package: /p; /^sdkVersion: /p; /^targetSdkVersion: /p' > "$receipt/apk-package.txt"
grep -F "package: name='com.greenezone.gzphotoeditor.phonetest.v28' versionCode='28'" "$receipt/apk-package.txt"
grep -Fx "sdkVersion:'29'" "$receipt/apk-package.txt"
