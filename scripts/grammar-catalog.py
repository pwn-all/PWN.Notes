#!/usr/bin/env python3
"""Сверяет каталог моделей проверки текста (GrammarCatalog.kt) с HuggingFace.

Установленная модель узнаётся по SHA-256 своих файлов, поэтому стоит автору перевыложить
файлы — и приложение перестанет её узнавать (а с ней и затравку, без которой часть моделей
молчит). Скрипт сравнивает вес и SHA-256 каждого файла каталога с API — у больших файлов хэш
лежит в указателе LFS, мелкие скачиваются и считаются здесь — и падает на расхождении.

    python3 scripts/grammar-catalog.py           # сверить; расхождение — код 1
    python3 scripts/grammar-catalog.py --write   # вписать свежие хэши в каталог
"""

import hashlib
import json
import re
import sys
import urllib.request
from pathlib import Path

CATALOG = Path(__file__).resolve().parent.parent / "app/src/main/java/com/pwnall/note/GrammarCatalog.kt"
ENTRY = re.compile(r'GrammarModelInfo\(\s*"([^"]+)"(.*?)\n    \),', re.S)
FILE = re.compile(r'GrammarFile\("([^"]+)",\s*(\d+),\s*"([0-9a-f]*)"\)')


def siblings(repo):
    url = f"https://huggingface.co/api/models/{repo}?blobs=true"
    with urllib.request.urlopen(url, timeout=30) as response:
        data = json.load(response)
    files = {s["rfilename"]: s for s in data["siblings"]}
    return files, (data.get("cardData") or {}).get("license"), data.get("gated")


def sha256(repo, sibling):
    """Хэш из указателя LFS, а у файла вне LFS — скачанного."""
    known = (sibling.get("lfs") or {}).get("sha256")
    if known:
        return known
    digest = hashlib.sha256()
    url = f"https://huggingface.co/{repo}/resolve/main/{sibling['rfilename']}"
    with urllib.request.urlopen(url, timeout=60) as response:
        for chunk in iter(lambda: response.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main(write):
    text = CATALOG.read_text(encoding="utf-8")
    wrong = 0
    edits = []
    for entry in ENTRY.finditer(text):
        repo, body = entry.groups()
        files = [(path, int(size), sha) for path, size, sha in FILE.findall(body)]
        actual, license_, gated = siblings(repo)
        total = sum(size for _, size, _ in files)
        print(f"{repo}: {total / 1048576:.1f} MiB, license {license_}, gated {gated}")
        fresh = body
        for path, size, sha in files:
            sibling = actual.get(path)
            if sibling is None:
                wrong += 1
                print(f"  ! {path}: на HuggingFace такого файла нет")
                continue
            real_size = (sibling.get("lfs") or {}).get("size") or sibling.get("size")
            real_sha = sha256(repo, sibling)
            if real_size != size:
                wrong += 1
                print(f"  ! {path}: вес в каталоге {size}, на HuggingFace {real_size}")
            if real_sha != sha:
                wrong += 1
                print(f"  ! {path}: sha256 в каталоге {sha or '—'}, на HuggingFace {real_sha}")
                fresh = fresh.replace(f'GrammarFile("{path}", {size}, "{sha}")', f'GrammarFile("{path}", {size}, "{real_sha}")')
        if fresh != body:
            edits.append((entry.start(2), entry.end(2), fresh))
    if write and edits:
        # С конца: смещения ещё не тронутых строк остаются верными.
        for start, end, fresh in reversed(edits):
            text = text[:start] + fresh + text[end:]
        CATALOG.write_text(text, encoding="utf-8")
    print("всё сходится" if wrong == 0 else f"расхождений: {wrong}")
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main("--write" in sys.argv[1:]))
