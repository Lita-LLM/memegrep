"""Verify the APK and the F-Droid listing from the same checkout. Needs Android aapt."""
import argparse
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
APP = 'io.github.lita_llm.memegrep'
LANGUAGES = {'de-DE', 'en-US', 'es-ES', 'fr-FR', 'ja-JP', 'ko-KR', 'pt-BR', 'ru-RU', 'zh-CN'}


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def verify(apk, aapt):
    def dump(*args):
        return subprocess.check_output([aapt, 'dump', *args], text=True)

    info = dump('badging', apk)
    package = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", info)
    require(package and package[1] == APP, 'Unexpected application ID')
    code, version = package[2], package[3]
    require('application-debuggable' not in info, 'Debug APK')
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        require(archive.testzip() is None, 'Invalid archive')
        require('META-INF/version-control-info.textproto' not in names, 'Checkout-dependent VCS metadata')
        require(not any(name.endswith(('.onnx', '.onnx.data', '.safetensors', '.tflite', '.ort'))
                        or 'qnn' in name.lower() or 'libcdsprpc' in name.lower() for name in names),
                'Found a bundled model or vendor artifact')
        require('mobile/' not in archive.read('assets/models.lock').decode(), 'Unexpected model')
        for abi in ('arm64-v8a', 'x86_64'):
            require(f'lib/{abi}/libonnxruntime.so' in names, f'Runtime missing for {abi}')
        for src in ['LICENSE', 'NOTICE.md', 'PRIVACY.md', 'THIRD_PARTY.md']:
            require(archive.read('assets/licenses/' + src) == (ROOT / src).read_bytes(), src)
        for src in (ROOT / 'licenses').rglob('*'):
            if src.is_file():
                require(archive.read('assets/' + src.relative_to(ROOT).as_posix()) == src.read_bytes(), str(src))

    resources = dump('--values', 'resources', apk)
    def resource(name):
        entry = re.search(r'resource (0x[0-9a-f]+) ' + re.escape(APP + ':' + name)
                          + r': t=[^\n]+\n\s*\(string(?:8|16)?\) "([^"]+)"', resources)
        require(entry, 'Missing resource ' + name)
        return entry[1], entry[2]

    target, value = resource('string/shortcut_package')
    require(value == APP, 'Launcher shortcut points at a different application')
    _, path = resource('xml/shortcuts')
    shortcuts = dump('xmltree', apk, path)
    require(len(re.findall('targetPackage.*=@' + target, shortcuts)) == 3, 'Shortcut target mismatch')
    recipe = (ROOT / 'distribution/fdroid' / (APP + '.yml')).read_text()
    fields = {line.strip() for line in recipe.splitlines()}
    for expected in ['- versionName: ' + version, 'versionCode: ' + code, 'CurrentVersion: ' + version,
                     'CurrentVersionCode: ' + code, 'commit: v' + version, '- fdroid']:
        require(expected in fields, expected)
    listing = ROOT / 'fastlane/metadata/android'
    require({path.name for path in listing.iterdir() if path.is_dir()} == LANGUAGES, 'Check listing locales')
    for locale in LANGUAGES:
        for filename, maximum in [('title.txt', 50), ('short_description.txt', 80),
                                  ('full_description.txt', 4000), (f'changelogs/{code}.txt', 500)]:
            f = listing / locale / filename
            require(0 < len(f.read_text().strip()) <= maximum, str(f))
    print(f'{APP} {version} ({code}) • {len(LANGUAGES)} locales • verified APK, notices and shortcuts')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', nargs='?', type=Path,
                        default=ROOT / 'app/build/outputs/apk/release/app-release-unsigned.apk')
    parser.add_argument('--aapt', default=shutil.which('aapt'))
    args = parser.parse_args()
    require(args.aapt and args.apk.is_file(), 'Provide --aapt and a built release APK')
    verify(args.apk, args.aapt)
