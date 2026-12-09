#!/usr/bin/env python3
"""Сверяет каталог моделей распознавания (SherpaCatalog.kt) с источниками и выдаёт SHA-256.

Рекомендованной приложение считает модель, только если сошёлся SHA-256 скачанного: у модели
одним архивом — всего архива, у остальных — каждого файла. Хэши берутся у источников: у архива —
digest ассета в релизе asr-models (API GitHub), у файлов HuggingFace — из указателя LFS, где oid
и есть sha256. Чего источник не сообщил (старые ассеты, мелкие файлы вне LFS), то скачивается и
считается здесь. Веса сверяются тем же способом, каким их считает каталог.

    python3 scripts/sherpa-catalog.py           # сверить; расхождение — код 1
    python3 scripts/sherpa-catalog.py --write   # вписать свежие хэши в каталог

Автор перевыложил файлы — модель перестаёт узнаваться как рекомендованная, но работать не
перестаёт. Тогда --write и внимательный взгляд на git diff: что именно поменялось и почему.
"""

import hashlib
import json
import os
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path

CATALOG = Path(__file__).resolve().parent.parent / "app/src/main/java/com/pwnall/note/SherpaCatalog.kt"
HF = "https://huggingface.co"
RELEASE = "https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/asr-models"
MIB = 1024 * 1024

ENTRY = re.compile(r'SttModelInfo\(\s*"([^"]+)",(.*?)\n    \),', re.S)
SIZES = re.compile(r'listOf\([^)]*\),\s*(\d+),\s*(\d+),')
HASHES = re.compile(r'\n\s*sha256 = listOf\(([^)]*)\),')


def fetch_json(url):
    headers = {"User-Agent": "notes-model-catalog"}
    if url.startswith("https://api.github.com/") and (token := os.getenv("GH_TOKEN")):
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def download_sha256(url):
    digest = hashlib.sha256()
    with urllib.request.urlopen(url, timeout=60) as response:
        for chunk in iter(lambda: response.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def role(path):
    """Роль файла — как modelRole в Sherpa.kt: по ней приложение и раскладывает модель."""
    name = path.rsplit("/", 1)[-1].lower()
    if name.endswith(".txt"):
        return "tokens" if "tokens" in name else None
    if not name.endswith(".onnx"):
        return None
    for part, found in (
        ("preprocess", "preprocessor"), ("uncached_decode", "uncached_decoder"),
        ("cached_decode", "cached_decoder"), ("joiner", "joiner"), ("decode", "decoder"),
        ("encode", "encoder"),
    ):
        if part in name:
            return found
    return "model" if name.startswith(("model", "ctc")) else None


def hf_files(repo):
    """Файлы модели в репозитории без демонстрационных wav. None — репозиторий не открылся."""
    try:
        tree = fetch_json(f"{HF}/api/models/{repo}/tree/main?recursive=1")
    except urllib.error.URLError:
        return None
    return [f for f in tree if f["type"] == "file" and not f["path"].startswith("test_wav") and role(f["path"])]


def needed_mb(files):
    """Вес того, что поставит приложение: по файлу на роль, из пары fp32/int8 — int8."""
    picked = {}
    for f in files:
        known = picked.get(role(f["path"]))
        if known is None or (".int8." in f["path"] and ".int8." not in known["path"]):
            picked[role(f["path"])] = f
    if "joiner" in picked:
        picked.pop("model", None)
    return int(sum(f["size"] for f in picked.values()) / MIB + 0.5)


def file_hashes(repo, files):
    """SHA-256 всех файлов модели, и fp32, и int8: человек сохраняет с той страницы все .onnx."""
    out = set()
    for f in files:
        oid = (f.get("lfs") or {}).get("oid")
        out.add(oid or download_sha256(f"{HF}/{repo}/resolve/main/{f['path']}"))
    return sorted(out)


def kotlin(hashes):
    if len(hashes) == 1:
        return f'\n        sha256 = listOf("{hashes[0]}"),'
    lines = "".join(f'\n            "{h}",' for h in hashes)
    return f"\n        sha256 = listOf({lines}\n        ),"


def main(write):
    text = CATALOG.read_text(encoding="utf-8")
    assets = {a["name"]: a for a in fetch_json(RELEASE)["assets"]}
    wrong = 0
    # Правки копим и вписываем с конца: так смещения ещё не тронутых строк остаются верными.
    edits = []
    for entry in ENTRY.finditer(text):
        repo, body = entry.groups()
        folder = repo.split("/", 1)[1]
        mb, archive_mb = (int(x) for x in SIZES.search(body).groups())
        listed = HASHES.search(body)
        have = re.findall(r'"([0-9a-f]{64})"', listed.group(1)) if listed else []
        files = hf_files(repo)
        problems = []
        if archive_mb > 0:
            asset = assets.get(f"{folder}.tar.bz2")
            if asset is None:
                print(f"{folder}: архива нет в релизе asr-models")
                wrong += 1
                continue
            digest = (asset.get("digest") or "").removeprefix("sha256:")
            hashes = [digest or download_sha256(asset["browser_download_url"])]
            if int(asset["size"] / MIB + 0.5) != archive_mb:
                problems.append(f"архив {asset['size'] / MIB:.1f} МиБ, в каталоге {archive_mb}")
        elif files:
            hashes = file_hashes(repo, files)
        else:
            print(f"{folder}: на HuggingFace нет файлов модели")
            wrong += 1
            continue
        if files and needed_mb(files) != mb:
            problems.append(f"файлы {needed_mb(files)} МиБ, в каталоге {mb}")
        elif not files:
            print(f"  ({folder}: файлов модели в {repo} не нашлось — вес файлов не сверен)")
        verified = hashes[0] in have if archive_mb > 0 else hashes == have
        if not verified:
            problems.append("sha256 разошёлся" if have else "sha256 не проставлен")
            edits.append((entry.start(2), entry.end(2), HASHES.sub("", body) + kotlin(hashes)))
        if problems:
            wrong += 1
            print(f"{folder}: " + "; ".join(problems))
            for h in hashes:
                print(f"    {h}")
        else:
            print(f"{folder}: ok")
    if write and edits:
        for start, end, fresh in reversed(edits):
            text = text[:start] + fresh + text[end:]
        CATALOG.write_text(text, encoding="utf-8")
    print("всё сходится" if wrong == 0 else f"расхождений: {wrong}")
    return 1 if wrong else 0


if __name__ == "__main__":
    sys.exit(main("--write" in sys.argv[1:]))
