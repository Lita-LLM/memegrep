"""Transfer matching CLIP features between two debuggable apps via USB."""
import sqlite3
import struct
import subprocess
import tempfile
import itertools
from pathlib import Path


def adb(*args, **kwargs):
    return subprocess.run(['adb', *args], check=True, **kwargs)


def export(db, dest):
    rows = db.execute("""SELECT uri,stamp,embedding FROM media JOIN vectors ON media.id=item
                       WHERE model='clip-multi-int8-v1' ORDER BY item,frame""")
    count = 0
    for (uri, stamp), group in itertools.groupby(rows, lambda r: r[:2]):
        vectors = [r[2] for r in group]
        if not 1 <= len(vectors) <= 3 or not all(len(v) == 2048 for v in vectors):
            continue
        for field in (uri.encode('ascii'), stamp.encode('utf-8')):
            dest.write(struct.pack('>H', len(field)) + field)
        dest.write(bytes([len(vectors)]) + b''.join(vectors))
        count += 1
    dest.write(b'\0\0')
    return count


if __name__ == '__main__':
    old, new = 'app.memegrep', 'dev.memegrep.lab'
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        for package in (old, new):
            adb('shell', 'run-as', package, 'id')
            adb('shell', 'am', 'force-stop', package)
        names = subprocess.check_output(['adb','shell','run-as',old,'ls','databases']).decode().split()
        if 'media.db' not in names:
            raise SystemExit('media.db missing')
        for name in ('media.db', 'media.db-wal', 'media.db-journal'):
            if name in names:
                with (root / name).open('wb') as f:
                    adb('exec-out', 'run-as', old, 'cat', 'databases/'+name, stdout=f)
        db = sqlite3.connect(root/'media.db')
        with (root/'vectors').open('wb') as out:
            print('CLIP records:', export(db, out))
        db.close()
        with (root/'vectors').open('rb') as f:
            adb('shell', '-T', 'run-as', new, 'sh', '-c',
                "'mkdir -p files && cat > files/legacy.part && mv files/legacy.part files/legacy.bin'", stdin=f)
    print('Open MemeGrep Lab and start the indexer.')
