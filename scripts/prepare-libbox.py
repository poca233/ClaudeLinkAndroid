"""Fetch the pinned public native artifact, or verify an explicitly supplied local AAR."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tempfile
import urllib.request

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument('--source', type=Path, help='Use an existing local AAR instead of downloading')
args = parser.parse_args()
spec = json.loads((root / 'native-core.json').read_text(encoding='utf-8'))
target = root / 'app/libs/libbox.aar'

def valid(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest() == spec['sha256']

target.parent.mkdir(parents=True, exist_ok=True)
if target.is_file() and valid(target):
    print('Native AAR verified; already prepared.')
else:
    with tempfile.TemporaryDirectory(prefix='claudelink-core-') as temporary:
        candidate = Path(temporary) / 'libbox.aar'
        if args.source:
            shutil.copyfile(args.source.resolve(strict=True), candidate)
        else:
            request = urllib.request.Request(spec['asset_url'], headers={'User-Agent': 'ClaudeLinkAndroid-build'})
            with urllib.request.urlopen(request, timeout=90) as response, candidate.open('wb') as stream:
                shutil.copyfileobj(response, stream)
        if not valid(candidate):
            raise SystemExit('Native AAR checksum mismatch; existing project file was not replaced.')
        staging = target.with_suffix('.aar.pending')
        shutil.copyfile(candidate, staging)
        staging.replace(target)
    print('Pinned native AAR verified and prepared.')
