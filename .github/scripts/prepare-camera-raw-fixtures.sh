#!/usr/bin/env bash
set -euo pipefail

assets=app/src/androidTest/assets/raw_samples
mkdir -p "$assets"
temporary="$(mktemp "$assets/.canon-original.XXXXXX")"
trap 'rm -f "$temporary"' EXIT

download_fixture() {
    local url="$1" digest="$2" name="$3"
    curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
        --max-time 90 --max-filesize 25165824 "$url" --output "$temporary"
    printf '%s  %s\n' "$digest" "$temporary" | sha256sum --check --strict
    mv -- "$temporary" "$assets/$name"
}

# Camera-produced CC0 originals. The provisioned bytes are Android-test assets only.
download_fixture 'https://raw.pixls.us/getfile.php/758/nice/Canon%20-%20EOS%20350D%20-%20RAW%20%283%3A2%29.CR2' \
    '8cbb84e04d93b005fe082da9c954122a612b5281af00aa088d767850f343fd38' 'canon_350d_raw_pixls_758.cr2'
download_fixture 'https://raw.pixls.us/getfile.php/1353/nice/Canon%20-%20EOS%20450D%20-%20RAW%20%283%3A2%29.CR2' \
    'e975f71429b939701dd618a7bac4709c1409f4bb6aa1c3607ceeaa86031c1c4a' 'canon_450d_raw_pixls_1353.cr2'
download_fixture 'https://raw.pixls.us/getfile.php/1764/nice/Canon%20-%20EOS%20400D%20-%20RAW%20%283%3A2%29.CR2' \
    '0e752ddaf81795885efc6443c78e5fee4d5f8f00c8d979ef20e235424f98d595' 'canon_400d_raw_pixls_1764.cr2'
download_fixture 'https://raw.pixls.us/getfile.php/2101/nice/Canon%20-%20EOS%2040D%20-%20RAW%20%283%3A2%29.CR2' \
    '775c806358fedddec7622113a5e399a3330bd5a65e35e37ae1108d8bf58067be' 'canon_40d_raw_pixls_2101.cr2'
download_fixture 'https://raw.pixls.us/getfile.php/1791/nice/Canon%20-%20EOS%2030D%20-%20RAW%20%283%3A2%29.CR2' \
    'fb216f8df8d7abca4eb9d9f8dc594c1d2b69d0a6369fb8b4107743343c37144f' 'canon_30d_raw_pixls_1791.cr2'
download_fixture 'https://raw.pixls.us/getfile.php/1616/nice/Canon%20-%20EOS%201000D%20-%20RAW%20%283%3A2%29.CR2' \
    '08b0843a7968315b68bd3c71a96c952ebf275d5b5eba4b6094ae8b103522584c' 'canon_1000d_raw_pixls_1616.cr2'
