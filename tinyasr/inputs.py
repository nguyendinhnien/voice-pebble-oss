"""Fetch fixed inputs or verify a local copy. Linux x86_64, Python >= 3.10."""
import concurrent.futures
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

ENGINE = 'c2e03f26442ab2e4b9e14c3919a85eede2f86d84'
MODEL = '0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239'
NDK = 'https://dl.google.com/android/repository/android-ndk-r28c-linux.zip'
CACHE = Path('.work/download')
PIN = {name: digest for digest, name in
       (line.split() for line in Path('inputs.sha256').read_text().splitlines())}


def fetch(name):
    dest = CACHE / name
    dest.parent.mkdir(parents=True, exist_ok=True)
    if not dest.exists():
        if 'VP_ASR_CACHE' in os.environ:
            shutil.copyfile(Path(os.environ['VP_ASR_CACHE']) / name, dest)
        elif os.getenv('VP_OFFLINE') == '1':
            raise FileNotFoundError(name)
        else:
            cmd = ['curl', '-qfsSL', '--proto', '=https', '--retry', '3']
            if name.startswith('engine/'):
                url = f'https://raw.githubusercontent.com/dkaraush/tinyasr/{ENGINE}/{name[7:]}'
            elif name.endswith('.gz'):
                url = f'https://huggingface.co/TelegramMessenger/TinyASR/resolve/{MODEL}/models/{name}'
            elif name.endswith('.xz'):
                url = f'https://static.rust-lang.org/dist/2026-12-24/{name}'
            else:
                url = NDK
                bounds = '720720887-722261333' if name == 'ndk-index.zip' else name[:-5]
                cmd.extend(['--range', bounds])
            temp = dest.with_suffix(dest.suffix + '.tmp')
            subprocess.run([*cmd, url, '-o', temp], check=True)
            temp.replace(dest)
    if hashlib.sha256(dest.read_bytes()).hexdigest() != PIN[name]:
        raise ValueError(f'SHA256 mismatch: {dest}')


def ndk():
    # A sparse ZIP, only the index and pinned ranges. zipfile checks each CRC.
    with tempfile.TemporaryFile(dir='.work') as sparse:
        for name in PIN:
            if name.endswith('.part') or name == 'ndk-index.zip':
                sparse.seek(720720887 if name == 'ndk-index.zip' else int(name.split('-')[0]))
                sparse.write((CACHE / name).read_bytes())
        with zipfile.ZipFile(sparse) as archive:
            prefix = 'android-ndk-r28c/toolchains/llvm/prebuilt/linux-x86_64/sysroot/'
            files = {prefix + 'NOTICE': 'NOTICE', 'android-ndk-r28c/NOTICE': 'NDK-NOTICE',
                     'android-ndk-r28c/source.properties': 'source.properties'}
            for name in archive.namelist():
                if name.startswith(prefix + 'usr/include/') and not name.endswith('/'):
                    files[name] = name[len(prefix):]
            for arch in ('aarch64', 'x86_64'):
                for lib in ('libc.so', 'libm.so', 'crtbegin_so.o', 'crtend_so.o'):
                    path = f'usr/lib/{arch}-linux-android/26/{lib}'
                    files[prefix + path] = path
            for src, rel in files.items():
                dest = Path('.work/sysroot') / rel
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(archive.read(src))


if __name__ == '__main__':
    with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
        list(pool.map(fetch, PIN))
    ndk()
