#!/usr/bin/env python3
"""Root-owned private verification of one exact published signed-input archive."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import zipfile

import verify_apks


def require(condition, message):
    if not condition:
        raise ValueError(message)


def file_sha(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def inspect(archive_path, spec_path, output_dir):
    archive_path, output_dir = Path(archive_path), Path(output_dir)
    spec = json.loads(Path(spec_path).read_text())
    artifact = spec['artifact']
    digest = file_sha(archive_path)
    require(archive_path.stat().st_size == artifact['size_in_bytes'], 'Published input size mismatch')
    require('sha256:' + digest == artifact['digest'], 'Published input SHA256 mismatch')
    expected_names = {'app.apk', 'test.apk', 'app-signature.txt', 'test-signature.txt',
                      'apks.sha256', 'pilot-checkout.txt', 'application-tree.txt', 'precheck-methods.csv'}
    output_dir.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive_path) as archive:
        names = archive.namelist()
        require(len(names) == 8 and set(names) == expected_names, 'Unexpected or duplicate input entries')
        require(sum(x.file_size for x in archive.infolist()) <= 1 << 30, 'Unpacked input exceeds bound')
        require(archive.testzip() is None, 'Input ZIP CRC failure')
        metadata = {name: archive.read(name).decode('utf-8') for name in names if not name.endswith('.apk')}
        require(metadata['pilot-checkout.txt'] == spec['check'] + '\n', 'Exact check pin mismatch')
        require(metadata['application-tree.txt'] == spec['application_tree'] + '\n', 'Exact app tree mismatch')
        require(metadata['precheck-methods.csv'] == ','.join(spec['selectors']) + '\n', 'Exact selector CSV mismatch')
        hashes = {}
        for line in metadata['apks.sha256'].splitlines():
            match = re.fullmatch(r'([0-9a-f]{64})  (app[.]apk|test[.]apk)', line)
            require(match is not None, 'Invalid signed-input hash line')
            value, name = match.groups()
            require(name not in hashes, 'Repeated signed-input hash entry')
            hashes[name] = value
        require(set(hashes) == {'app.apk', 'test.apk'}, 'Missing APK byte hash')
        for name in names:
            with archive.open(name) as source, (output_dir / name).open('wb') as target:
                while True:
                    chunk = source.read(1 << 20)
                    if not chunk:
                        break
                    target.write(chunk)
    app = verify_apks.inspect(output_dir / 'app.apk', output_dir / 'app-signature.txt', spec['package'])
    test = verify_apks.inspect(output_dir / 'test.apk', output_dir / 'test-signature.txt', spec['package'] + '.test')
    require(app['sha256'] == hashes['app.apk'] and test['sha256'] == hashes['test.apk'], 'Actual APK bytes mismatch')
    app_signers = [(x['certificate_sha256'], x['public_key_sha256']) for x in app['v2_signers']]
    test_signers = [(x['certificate_sha256'], x['public_key_sha256']) for x in test['v2_signers']]
    require(len(app_signers) == 1 and app_signers == test_signers, 'Own app/test signer identity mismatch')
    return {'passed': True, 'artifact': artifact, 'run': spec['run'], 'attempt': spec['attempt'],
            'application': spec['application'], 'application_tree': spec['application_tree'], 'check': spec['check'],
            'archive_sha256': digest, 'archive_size': archive_path.stat().st_size, 'archive_crc': 'PASS',
            'unique_entries': 8, 'metadata': metadata, 'selectors': spec['selectors'], 'app': app, 'test': test,
            'signer': app_signers[0][0], 'public_key': app_signers[0][1],
            'signer_binding': 'Each APK binds to its OWN archived certificate/public key; current app and test match.',
            'verifier_sha256': {name: file_sha(Path(__file__).parent / name)
                               for name in ('verify_apks.py', 'verify_inputs.py', 'verify_receipts.py')}}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive')
    parser.add_argument('spec')
    parser.add_argument('output_dir')
    args = parser.parse_args()
    try:
        print(json.dumps(inspect(args.archive, args.spec, args.output_dir), indent=2))
    except Exception as exc:
        print(json.dumps({'passed': False, 'error_type': type(exc).__name__, 'error': str(exc)}, indent=2))
        raise SystemExit(1)
