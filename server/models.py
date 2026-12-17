"""Fetch only the exact, checksum-verified weights required by this device."""
from pathlib import Path
import argparse
import hashlib
import os
import shutil
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
LOCK = {n: (url, sha) for n, url, sha in
        (line.split() for line in (ROOT / 'tools/models.lock').read_text().splitlines())}
FOLDER = Path(os.environ.get("MEMEGREP_MODELS", ROOT / "models"))


EXTRA_OCR = tuple(sorted({path.split('/')[0] for path in LOCK
                          if path.endswith('.yml') and not path.startswith('ocr/')}))


def reader_path(name):
    return f'ocr/{name}' if name in ('eslav', 'cyrillic') else f'{name}/{name}'


def valid(path, expected):
    if not path.is_file():
        return False
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest() == expected


def ensure(name):
    url, sha = LOCK[name]
    target = FOLDER / name
    if not valid(target, sha):
        target.parent.mkdir(parents=True, exist_ok=True)
        temp = target.with_suffix(target.suffix + '.part')
        print('Download', name, flush=True)
        with urllib.request.urlopen(url, timeout=180) as src, temp.open('wb') as dst:
            shutil.copyfileobj(src, dst)
        if not valid(temp, sha):
            raise ValueError('Checksum mismatch for ' + name)
        temp.replace(target)
    return target


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument("packs", nargs="+", choices=['clip', 'ocr', 'siglip', *EXTRA_OCR])
    args = parser.parse_args()
    if set(args.packs).intersection(EXTRA_OCR):
        ensure('ocr/det.onnx')
    for name in LOCK:
        if name.split('/')[0] in args.packs and not name.endswith('/gpu.onnx'):
            ensure(name)
