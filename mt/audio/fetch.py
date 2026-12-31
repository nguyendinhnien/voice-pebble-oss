"""Fetch the licensed clips in sources.tsv, check SHA1 published by Commons, write 16 kHz mono PCM16LE."""
import concurrent.futures, csv, hashlib, subprocess, sys, urllib.parse
from pathlib import Path

here = Path(__file__).resolve().parent
work = here.parent / '.work/audio/src'
work.mkdir(parents=True, exist_ok=True)
curl = ['curl', '-qfsSL', '--proto', '=https', '--retry', '3', '-m', '100', '-A', 'model-eval/1.0']


def one(row):
    title = row['commons_title']
    src = work / (row['name'] + Path(title).suffix)
    if not src.exists() or hashlib.sha1(src.read_bytes()).hexdigest() != row['sha1']:
        subprocess.run([*curl, '-o', src, 'https://commons.wikimedia.org/wiki/Special:FilePath/'
                        + urllib.parse.quote(title)], check=True)
    if hashlib.sha1(src.read_bytes()).hexdigest() != row['sha1']:
        raise ValueError(f'SHA1 mismatch: {title}')
    page = work / (row['name'] + '.wiki')
    if not page.exists() or not page.stat().st_size:
        subprocess.run([*curl, '-o', page, 'https://commons.wikimedia.org/w/index.php?action=raw&title='
                        + urllib.parse.quote('File:' + title)], check=True)
    out = here / (row['name'] + '.pcm')
    subprocess.run(['ffmpeg', '-nostdin', '-loglevel', 'error', '-y', '-i', src, '-ar', '16000', '-ac', '1',
                    '-f', 's16le', out], check=True)
    return out.name, out.stat().st_size


rows = list(csv.DictReader((here / 'sources.tsv').open(encoding='utf-8'), delimiter='\t', quoting=csv.QUOTE_NONE))
with concurrent.futures.ThreadPoolExecutor(3) as pool:
    for name, size in pool.map(one, rows):
        print(name, size, f'{size / 32000:.2f}s')
