#!/usr/bin/env bash
set -euo pipefail

assets=app/src/androidTest/assets/raw_samples
mkdir -p "$assets"
temporary="$(mktemp "$assets/.camera-original.XXXXXX")"
trap 'rm -f "$temporary"' EXIT

verify_fixture() {
    local file="$1" digest="$2" size="$3"
    printf '%s  %s\n' "$digest" "$file" | sha256sum --check --strict || return 1
    [[ -z "$size" || "$(wc -c < "$file")" -eq "$size" ]]
}

download_fixture() {
    local url="$1" digest="$2" name="$3" size="${4:-}"
    local destination="$assets/$name"
    if [[ -f "$destination" ]] && verify_fixture "$destination" "$digest" "$size"; then
        return
    fi
    curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
        --max-time 90 --max-filesize "${size:-25165824}" "$url" --output "$temporary"
    if ! verify_fixture "$temporary" "$digest" "$size"; then
        printf 'Fixture verification failed for %s\n' "$name" >&2
        return 1
    fi
    mv -- "$temporary" "$destination"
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
download_fixture 'https://raw.pixls.us/getfile.php/1018/nice/Canon%20-%20EOS%2020D%20-%20RAW%20%283%3A2%29.CR2' \
    'db78660d48589130d99e0bc621424851eb0f84df052634fb5bc89c7a02fe7033' 'canon_20d_raw_pixls_1018.cr2' 7489116
download_fixture 'https://raw.pixls.us/getfile.php/5417/nice/Sony%20-%20ILCE-7SM3%20-%2014bit%2014bit%20uncompressed%20%283%3A2%29.ARW' \
    '876c7b74c957b6d8c7f9a1c285806d4a3f62269c1a3af070965bcc02fcf903f1' 'sony_a7s_iii_raw_pixls_5417.arw' 26533888
download_fixture 'https://raw.pixls.us/getfile.php/911/nice/Canon%20-%20EOS%20500D%20-%20RAW%20%283%3A2%29.CR2' \
    '0b57eb8b0dece6f63d4ea61660279488121c9a0aa250113852fa84c051c6da3e' 'canon_500d_raw_pixls_911.cr2' 19156997
download_fixture 'https://raw.pixls.us/getfile.php/1222/nice/Canon%20-%20EOS%20Rebel%20T1i%20-%20RAW%20%283%3A2%29.CR2' \
    '19690738ec7f3d0a80dbc50c6a5ee49eae38978cd42cb8f410551b0a3ae134a3' 'canon_t1i_pixls_1222.cr2' 23440801
download_fixture 'https://raw.pixls.us/getfile.php/1258/nice/Canon%20-%20EOS%20Kiss%20X3%20-%20RAW%20%283%3A2%29.CR2' \
    'bf089ee834e39316d803488b404ca39846e4ba65a6d65603ffc57052cfdebd3e' 'canon_kiss_pixls_1258.cr2' 22438430
