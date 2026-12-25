#!/usr/bin/env python3
"""Собирает models/: каждую модель каталогов — одним zip-файлом с описанием, лицензией и хэшами.

Человек качает один файл и выбирает его в приложении — дальше всё само; по имени видно, что скачано:

    models/ocr/ocr_<модель>.zip               текст на снимках (OcrCatalog.kt)
    models/spellcheck/spellcheck_<модель>.zip проверка текста (GrammarCatalog.kt)
    models/dictation/dictation_<модель>.zip   распознавание речи (SherpaCatalog.kt)
    models/SHA256SUMS, models/README.md        хэши архивов и карточка репозитория моделей
    app/src/main/java/com/pwnall/note/ModelZips.kt  какие архивы приложение знает в лицо

В корне архива — model.json (формат 1): вид модели, имя, языки, лицензия, автор, источник и файлы модели с
размером и SHA-256; рядом сами файлы — без изменений, их хэши сверены с каталогом, а где каталог знает только
архив — с LFS HuggingFace (мелкие файлы таких моделей лежат мимо LFS и не сверяются), — LICENSE и README. Приложение по model.json узнаёт, куда ставить модель, и сверяет каждый файл; по SHA-256 всего
архива — что он из каталога. Свою модель человек может упаковать так же. Хэш архива внутри него быть не может
(он от этого изменился бы) — он в ModelZips.kt и в SHA256SUMS. Архив воспроизводим: одинаковые файлы дают
байт в байт одинаковый zip.

Берутся только модели из LICENSES — с лицензией, которая разрешает раздавать копии (Apache-2.0, MIT, CC-BY-4.0,
CC-BY-SA-4.0). Некоммерческие (NC), без переделок (ND) и без лицензии не берутся: приложение ведёт к авторам.

Архивы лежат на Hugging Face (pwn-all/notes-models), в git приложения — только SHA256SUMS и README:

    python3 -I scripts/build-models.py            # собрать
    python3 -I scripts/build-models.py --check    # пересчитать хэши лежащих zip и сверить
    hf upload pwn-all/notes-models models . --repo-type model

Скачанное кэшируется в $MODELS_CACHE (по умолчанию ~/.cache/notes-models-src).
"""

import hashlib
import io
import json
import os
import re
import sys
import tarfile
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP = ROOT / "app/src/main/java/com/pwnall/note"
OUT = ROOT / "models"
# Не общий /tmp: чужой файл под именем скачанного, чей хэш неизвестен, ушёл бы в архив модели.
CACHE = Path(os.environ.get("MODELS_CACHE", Path.home() / ".cache/notes-models-src"))
HF = "https://huggingface.co"
RELEASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"
MIB = 1024 * 1024
# Hugging Face берёт файлы до 50 ГБ; гигабайт — предел здравого смысла для телефона.
MAX_ZIP = 1024 * MIB
MAX_RAW = 2 * MAX_ZIP
# Где архивы лежат публично: корень репозитория моделей на Hugging Face — это models/.
PUBLIC = "https://huggingface.co/pwn-all/notes-models/resolve/main/"
FORMAT = 1

APACHE = (ROOT / "vault/LICENSE").read_text(encoding="utf-8")
MIT = """MIT License

Copyright (c) {holder}

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
"""
CC = """{name} ({spdx})

{holder}

This model is licensed under the Creative Commons {name} license:
{url}

The files in this archive are unchanged copies of the files published by the authors at the
source below. You may share and adapt them under the terms of the license above, giving
appropriate credit{share}.
"""
CC_LICENSES = {
    "CC-BY-4.0": ("Attribution 4.0 International", "https://creativecommons.org/licenses/by/4.0/", ""),
    "CC-BY-SA-4.0": (
        "Attribution-ShareAlike 4.0 International", "https://creativecommons.org/licenses/by-sa/4.0/",
        " and distributing adaptations under the same license",
    ),
}

# Лицензии сверены вручную по карточкам моделей и их исходников (2026-12-09). Модель вне этого списка в
# models/ не попадает, как бы мала она ни была: раздавать чужое можно, только если это разрешили.
# Значение: (SPDX, правообладатель для LICENSE, исходная модель).
LICENSES = {
    # Текст на снимках: PaddlePaddle, Apache-2.0 у всех.
    **{repo: ("Apache-2.0", "PaddlePaddle Authors", f"https://huggingface.co/PaddlePaddle/{repo}") for repo in [
        "PP-OCRv5_mobile_det_onnx", "PP-OCRv5_mobile_rec_onnx", "en_PP-OCRv5_mobile_rec_onnx",
        "latin_PP-OCRv5_mobile_rec_onnx", "eslav_PP-OCRv5_mobile_rec_onnx", "cyrillic_PP-OCRv5_mobile_rec_onnx",
        "arabic_PP-OCRv5_mobile_rec_onnx", "devanagari_PP-OCRv5_mobile_rec_onnx", "korean_PP-OCRv5_mobile_rec_onnx",
        "el_PP-OCRv5_mobile_rec_onnx", "ta_PP-OCRv5_mobile_rec_onnx", "te_PP-OCRv5_mobile_rec_onnx",
        "th_PP-OCRv5_mobile_rec_onnx", "PP-OCRv6_tiny_det_onnx", "PP-OCRv6_tiny_rec_onnx",
    ]},
    # Проверка текста.
    "krut42/voice-sage95m-int8": ("MIT", "ai-forever (SAGE)", "https://huggingface.co/ai-forever/sage-fredt5-distilled-95m"),
    "davnozdubv/sage-ru-dictation-onnx": ("MIT", "ai-forever (SAGE)", "https://huggingface.co/ai-forever/sage-fredt5-distilled-95m"),
    "TonyRaju/visheratin-t5-tiny-grammar-correction-onnx-int8": (
        "MIT", "Alexander Visheratin", "https://huggingface.co/visheratin/t5-efficient-tiny-grammar-correction"),
    "TonyRaju/visheratin-t5-mini-grammar-correction-onnx-int8": (
        "MIT", "Alexander Visheratin", "https://huggingface.co/visheratin/t5-efficient-mini-grammar-correction"),
    "JonaWhisper/jonawhisper-t5-spell-fr-onnx": ("MIT", "fdemelo", "https://huggingface.co/fdemelo/t5-base-spell-correction-fr"),
    "nrl-ai/vn-spell-correction-small-onnx-int8": ("Apache-2.0", "nrl-ai", "https://huggingface.co/nrl-ai/vn-spell-correction-small"),
    "Xenova/macbert4csc-base-chinese": ("Apache-2.0", "shibing624", "https://huggingface.co/shibing624/macbert4csc-base-chinese"),
    "hueyjeong/et5-typos-corrector-onnx-q8": ("Apache-2.0", "j5ng", "https://huggingface.co/j5ng/et5-typos-corrector"),
    # Речь. Не берутся: Shenava (CC-BY-NC-4.0), вьетнамская 30M (CC-BY-NC-ND-4.0, исходник hynt), многоязычная NeMo 20k
    # (NGC Terms of Use, исходник stt_multilingual_fastconformer_hybrid_large_pc). PengChengStarling авторы выложили под
    # Apache-2.0 (huggingface.co/stdo/PengChengStarling), своего архива у нас нет.
    "csukuangfj/sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16": (
        "Apache-2.0", "Alpha Cephei (Vosk)", "https://huggingface.co/alphacep/vosk-model-small-streaming-ru"),
    "csukuangfj/sherpa-onnx-streaming-t-one-russian-2025-09-08": ("Apache-2.0", "T-Software DC", "https://github.com/voicekit-team/T-one"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06": ("CC-BY-SA-4.0", "Banafo (Kroko ASR)", "https://huggingface.co/Banafo/Kroko-ASR"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26": ("Apache-2.0", "k2-fsa (icefall)", "https://github.com/k2-fsa/icefall"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17": ("Apache-2.0", "k2-fsa (icefall)", "https://github.com/k2-fsa/icefall"),
    "csukuangfj/sherpa-onnx-nemo-streaming-fast-conformer-transducer-en-480ms-int8": (
        "CC-BY-4.0", "NVIDIA", "https://huggingface.co/nvidia/stt_en_fastconformer_hybrid_large_streaming_multi"),
    "csukuangfj/sherpa-onnx-nemo-streaming-fast-conformer-ctc-en-480ms-int8": (
        "CC-BY-4.0", "NVIDIA", "https://huggingface.co/nvidia/stt_en_fastconformer_hybrid_large_streaming_multi"),
    **{f"{owner}/sherpa-onnx-streaming-zipformer-{lang}-kroko{suffix}": ("CC-BY-SA-4.0", "Banafo (Kroko ASR)", "https://huggingface.co/Banafo/Kroko-ASR")
       for owner, lang, suffix in [("csukuangfj", "de", "-2025-08-06"), ("csukuangfj", "es", "-2025-08-06"),
                                   ("csukuangfj", "fr", "-2025-08-06"), ("kouhxp", "it", ""), ("kouhxp", "nl", ""),
                                   ("kouhxp", "pt", ""), ("kouhxp", "sv", ""), ("kouhxp", "tr", ""), ("kouhxp", "iw", "")]},
    "bookbot/sherpa-onnx-zipformer-streaming-robust-es-v0": ("Apache-2.0", "Bookbot", "https://huggingface.co/bookbot/sherpa-onnx-zipformer-streaming-robust-es-v0"),
    "shaojieli/sherpa-onnx-streaming-zipformer-fr-2023-04-14": ("Apache-2.0", "shaojieli", "https://huggingface.co/shaojieli/sherpa-onnx-streaming-zipformer-fr-2023-04-14"),
    "TalTechNLP/streaming-zipformer.et-en": ("MIT", "TalTech NLP", "https://huggingface.co/TalTechNLP/streaming-zipformer.et-en"),
    "csukuangfj2/sherpa-onnx-streaming-zipformer-bn-vosk-2026-02-09": (
        "Apache-2.0", "Alpha Cephei (Vosk)", "https://huggingface.co/alphacep/vosk-model-small-streaming-bn"),
    "k2-fsa/sherpa-onnx-streaming-zipformer-korean-2024-06-16": ("Apache-2.0", "k2-fsa (icefall)", "https://github.com/k2-fsa/icefall"),
    "spacewave/sherpa-onnx-streaming-zipformer2-id": ("MIT", "spacewave", "https://huggingface.co/spacewave/sherpa-onnx-streaming-zipformer2-id"),
    "bookbot/sherpa-onnx-pruned-transducer-stateless7-streaming-id": (
        "Apache-2.0", "Bookbot", "https://huggingface.co/bookbot/sherpa-onnx-pruned-transducer-stateless7-streaming-id"),
    "bookbot/sherpa-onnx-zipformer-streaming-robust-sw-v4": ("Apache-2.0", "Bookbot", "https://huggingface.co/bookbot/sherpa-onnx-zipformer-streaming-robust-sw-v4"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-zh-int8-2025-06-30": ("Apache-2.0", "k2-fsa (icefall)", "https://github.com/k2-fsa/icefall"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-multi-zh-hans-int8-2023-12-13": ("Apache-2.0", "k2-fsa (icefall)", "https://github.com/k2-fsa/icefall"),
    "k2-fsa/sherpa-onnx-streaming-zipformer-ctc-multi-zh-hans-int8-2023-12-13": ("Apache-2.0", "k2-fsa (icefall)", "https://github.com/k2-fsa/icefall"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01": ("Apache-2.0", "k2-fsa (icefall)", "https://github.com/k2-fsa/icefall"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23": ("Apache-2.0", "k2-fsa (icefall)", "https://github.com/k2-fsa/icefall"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20": ("Apache-2.0", "k2-fsa (icefall)", "https://github.com/k2-fsa/icefall"),
    "csukuangfj/sherpa-onnx-nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28": ("MIT", "SberDevices (GigaAM)", "https://github.com/salute-developers/GigaAM"),
}


def fetch(url, timeout=120):
    request = urllib.request.Request(url, headers={"User-Agent": "notes-models-build"})
    return urllib.request.urlopen(request, timeout=timeout)


def api(repo):
    with fetch(f"{HF}/api/models/{repo}") as r:
        info = json.load(r)
    with fetch(f"{HF}/api/models/{repo}/tree/{info['sha']}?recursive=1") as r:
        tree = json.load(r)
    return info["sha"], {f["path"]: f for f in tree if f["type"] == "file"}


def download(url, sha256=None):
    """Файл в кэш; если хэш известен — сверяется, и несошедшийся не берётся."""
    target = CACHE / hashlib.sha256(url.encode()).hexdigest()
    if not target.exists():
        CACHE.mkdir(parents=True, exist_ok=True)
        partial = target.with_suffix(".part")
        with fetch(url, timeout=600) as r, open(partial, "wb") as out:
            for chunk in iter(lambda: r.read(1 << 20), b""):
                out.write(chunk)
        partial.rename(target)
    actual = hashlib.sha256(target.read_bytes()).hexdigest()
    if sha256 and actual != sha256:
        target.unlink()
        sys.exit(f"SHA-256 mismatch for {url}: {actual} != {sha256}")
    return target, actual


def hf_file(repo, revision, files, path, expected=None):
    lfs = (files[path].get("lfs") or {}).get("oid")
    return download(f"{HF}/{repo}/resolve/{revision}/{path}", expected or lfs)


def license_text(repo):
    spdx, holder, _ = LICENSES[repo]
    if spdx == "Apache-2.0":
        return APACHE
    if spdx == "MIT":
        return MIT.format(holder=holder)
    name, url, share = CC_LICENSES[spdx]
    return CC.format(name=name, spdx=spdx, holder=holder, url=url, share=share)


def readme(kind, title, license_key, sources, entries):
    """sources — откуда взяты файлы: адреса с ревизией."""
    spdx, holder, upstream = LICENSES[license_key]
    lines = [f"# {title}", "", f"Model for the Notes app for Android ({kind}).", "",
             f"- License: {spdx} — see LICENSE", f"- Author: {holder}", f"- Original model: {upstream}"]
    lines += [f"- Files from: {source}" for source in sources]
    lines += ["", "The model files are unchanged copies of the files published by the authors.", "",
              "| File | SHA-256 |", "| --- | --- |"]
    lines += [f"| `{name}` | `{digest}` |" for name, digest in entries]
    return "\n".join(lines) + "\n"


def manifest(kind, name, license_key, langs, files, folder=""):
    """model.json: что это и из каких файлов — с размером и SHA-256 каждого."""
    spdx, holder, upstream = LICENSES[license_key]
    data = {
        "format": FORMAT, "type": kind, "name": name,
        "languages": [x.strip().strip('"') for x in langs.split(",") if x.strip()],
        "license": spdx, "author": holder, "source": upstream,
    }
    if folder:
        data["folder"] = folder
    data["files"] = [{"path": path, "size": size, "sha256": digest} for path, size, digest in files]
    return (json.dumps(data, ensure_ascii=False, indent=2) + "\n").encode()


def hf_source(repo, revision):
    return f"{HF}/{repo} (revision {revision})"


def write_zip(path, members):
    """members: (имя в архиве, байты или путь к файлу). Порядок, время и права постоянны — zip воспроизводим."""
    path.parent.mkdir(parents=True, exist_ok=True)
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name, data in sorted(members, key=lambda m: m[0]):
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.external_attr = 0o644 << 16
            info.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(info, data if isinstance(data, bytes) else Path(data).read_bytes(), compresslevel=9)
    blob = buffer.getvalue()
    if len(blob) > MAX_ZIP:
        return None
    path.write_bytes(blob)
    return blob


# ---------------------------------------------------------------- каталоги


def ocr_catalog():
    """(репозиторий, языки, SHA-256 inference.onnx, поиск строк)."""
    text = (APP / "OcrCatalog.kt").read_text(encoding="utf-8")
    out = []
    # Записи каталога — вызовы, которые начинаются со строки репозитория; объявление класса так не начинается.
    for block in (part for part in text.split("OcrModelInfo(")[1:] if re.match(r'\s*"', part)):
        repo = re.search(r'"([^"]+)"', block).group(1)
        langs = re.search(r'listOf\(([^)]*)\)', block)
        sha = re.search(r'"([0-9a-f]{64})"', block).group(1)
        det = re.search(r'detector = "([^"]+)"', block)
        out.append((repo, langs.group(1) if langs else "", sha, det.group(1) if det else "PP-OCRv5_mobile_det_onnx"))
    return out


def grammar_catalog():
    text = (APP / "GrammarCatalog.kt").read_text(encoding="utf-8")
    out = []
    for m in re.finditer(r'GrammarModelInfo\(\s*"([^"]+)",\s*listOf\(([^)]*)\),\s*listOf\((.*?)\n        \),', text, re.S):
        files = re.findall(r'GrammarFile\("([^"]+)",\s*(\d+),\s*"([0-9a-f]{64})"\)', m.group(3))
        out.append((m.group(1), m.group(2), files))
    return out


def stt_catalog():
    text = (APP / "SherpaCatalog.kt").read_text(encoding="utf-8")
    out = []
    for m in re.finditer(r'SttModelInfo\(\s*"([^"]+)",\s*listOf\(([^)]*)\),\s*(\d+),\s*(\d+),.*?sha256 = listOf\(([^)]*)\)', text, re.S):
        out.append((m.group(1), m.group(2), int(m.group(4)), re.findall(r'"([0-9a-f]{64})"', m.group(5))))
    return out


def role(path):
    """Как modelRole в Sherpa.kt: по роли приложение и раскладывает модель."""
    name = path.rsplit("/", 1)[-1].lower()
    if name.endswith(".txt"):
        return "tokens" if "tokens" in name else None
    if not name.endswith(".onnx"):
        return None
    for part, found in (("preprocess", "preprocessor"), ("uncached_decode", "uncached_decoder"),
                        ("cached_decode", "cached_decoder"), ("joiner", "joiner"), ("decode", "decoder"),
                        ("encode", "encoder")):
        if part in name:
            return found
    return "model" if name.startswith(("model", "ctc")) else None


def pick(paths):
    """По файлу на роль, из пары fp32/int8 — int8, как ставит приложение."""
    picked = {}
    for p in paths:
        r = role(p)
        if r is None or "test_wav" in p:
            continue
        known = picked.get(r)
        if known is None or (".int8." in p and ".int8." not in known):
            picked[r] = p
    if "joiner" in picked:
        picked.pop("model", None)
    return sorted(picked.values())


def short(name):
    return name.replace("_onnx", "").replace("-onnx", "").replace("sherpa-", "")


# ---------------------------------------------------------------- сборка


def build_ocr(results):
    catalog = ocr_catalog()
    detectors = {repo: sha for repo, _, sha, _ in catalog if repo.endswith("_det_onnx")}
    for repo, langs, sha, det_repo in catalog:
        if repo.endswith("_det_onnx"):
            continue
        det_rev, det_files = api(f"PaddlePaddle/{det_repo}")
        det = hf_file(f"PaddlePaddle/{det_repo}", det_rev, det_files, "inference.onnx", detectors[det_repo])
        det_yml = hf_file(f"PaddlePaddle/{det_repo}", det_rev, det_files, "inference.yml")
        rev, files = api(f"PaddlePaddle/{repo}")
        rec = hf_file(f"PaddlePaddle/{repo}", rev, files, "inference.onnx", sha)
        rec_yml = hf_file(f"PaddlePaddle/{repo}", rev, files, "inference.yml")
        name = short(repo).removesuffix("_rec")
        parts = [("det.onnx", det), ("det.yml", det_yml), ("rec.onnx", rec), ("rec.yml", rec_yml)]
        listed = [(path, Path(cached).stat().st_size, digest) for path, (cached, digest) in parts]
        members = [(path, cached) for path, (cached, _) in parts] + [
            ("model.json", manifest("ocr", name, repo, langs, listed)),
            ("LICENSE", license_text(repo).encode()),
            ("README.md", readme("text in photos", name, repo,
                                 [hf_source(f"PaddlePaddle/{det_repo}", det_rev), hf_source(f"PaddlePaddle/{repo}", rev)],
                                 [(p, d) for p, _, d in listed]).encode()),
        ]
        results.append(("ocr", repo, name, langs, members))


def build_spellcheck(results):
    for repo, langs, files in grammar_catalog():
        if repo not in LICENSES:
            print(f"skip {repo}: license does not allow redistribution")
            continue
        if sum(int(size) for _, size, _ in files) > MAX_RAW:
            print(f"skip {repo}: {sum(int(s) for _, s, _ in files) / MIB:.0f} MiB, over the GitHub limit")
            continue
        rev, tree = api(repo)
        got = [(path, hf_file(repo, rev, tree, path, sha)) for path, _, sha in files]
        entries = [(path.rsplit("/", 1)[-1], digest) for path, (_, digest) in got]
        members = [(path.rsplit("/", 1)[-1], cached) for path, (cached, _) in got]
        name = short(repo.split("/", 1)[1])
        listed = [(path.rsplit("/", 1)[-1], Path(cached).stat().st_size, digest) for path, (cached, digest) in got]
        members += [("model.json", manifest("spellcheck", name, repo, langs, listed)),
                    ("LICENSE", license_text(repo).encode()),
                    ("README.md", readme("spell check", name, repo, [hf_source(repo, rev)], entries).encode())]
        results.append(("spellcheck", repo, name, langs, members))


def build_dictation(results):
    for repo, langs, archive_mb, hashes in stt_catalog():
        if repo not in LICENSES:
            print(f"skip {repo}: license does not allow redistribution")
            continue
        folder = repo.split("/", 1)[1]
        try:
            rev, tree = api(repo)
        except urllib.error.HTTPError as error:
            # Репозитория нет — это 401: от закрытого Hugging Face его не отличает. Всё остальное — сбой, а не «файлов
            # нет»: сборка пошла бы дальше без модели, и готовый архив стёрся бы ([main]).
            if error.code not in (401, 404):
                raise
            rev, tree = None, {}
        paths = pick([p for p in tree])
        if "tokens" in {role(p) for p in paths} and len(paths) > 1:
            size = sum(tree[p]["size"] for p in paths)
            if size > MAX_RAW:
                print(f"skip {repo}: {size / MIB:.0f} MiB, over the GitHub limit")
                continue
            source = hf_source(repo, rev)
            got = [(p, hf_file(repo, rev, tree, p, None)) for p in paths]
            # Где в каталоге хэш архива, а не файлов, сверять здесь не с чем: остаётся LFS ([hf_file]).
            foreign = [p for p, (_, digest) in got if digest not in hashes] if archive_mb == 0 else []
            if foreign:
                sys.exit(f"{repo}: {', '.join(foreign)} not in SherpaCatalog.kt")
            entries = [(p.rsplit("/", 1)[-1], digest) for p, (_, digest) in got]
            members = [(p.rsplit("/", 1)[-1], cached) for p, (cached, _) in got]
        elif archive_mb > 0:
            if archive_mb > MAX_RAW / MIB:
                print(f"skip {repo}: archive {archive_mb} MiB, over the GitHub limit")
                continue
            source = f"{RELEASE}/{folder}.tar.bz2"
            cached, _ = download(source, hashes[0])
            members, entries = [], []
            with tarfile.open(cached, "r:bz2") as tar:
                names = [m.name.removeprefix("./") for m in tar.getmembers() if m.isfile()]
                for p in pick(names):
                    data = tar.extractfile(next(m for m in tar.getmembers() if m.name.removeprefix("./") == p)).read()
                    members.append((p.rsplit("/", 1)[-1], data))
                    entries.append((p.rsplit("/", 1)[-1], hashlib.sha256(data).hexdigest()))
        else:
            print(f"skip {repo}: no files found")
            continue
        name = short(folder)
        sizes = {n: (len(d) if isinstance(d, bytes) else Path(d).stat().st_size) for n, d in members}
        listed = [(n, sizes[n], digest) for n, digest in entries]
        members += [("model.json", manifest("dictation", name, repo, langs, listed, folder=folder)),
                    ("LICENSE", license_text(repo).encode()),
                    ("README.md", readme("dictation", folder, repo, [source], entries).encode())]
        results.append(("dictation", repo, name, langs, members))


def kotlin(zips):
    rows = "".join(
        f'    "{repo}" to ModelZip("{path}", {size}, "{sha}"),\n' for repo, path, size, sha in sorted(zips))
    return f'''package com.pwnall.note

// Сгенерировано scripts/build-models.py — не править руками.

/**
 * Модель одним zip-файлом в нашем публичном репозитории моделей ([MODELS_BASE]): файлы авторов без изменений,
 * LICENSE и README. Человек качает один файл вместо нескольких и по имени видит, что скачал; SHA-256 — чтобы
 * узнать именно этот файл. Ключ — репозиторий модели в каталоге.
 */
data class ModelZip(val path: String, val bytes: Long, val sha256: String)

const val MODELS_BASE = "{PUBLIC}"

val ModelZip.url: String get() = MODELS_BASE + path

/** Имя файла, под которым его сохранит браузер. */
val ModelZip.fileName: String get() = path.substringAfterLast('/')

val MODEL_ZIPS: Map<String, ModelZip> = mapOf(
{rows})
'''


def main(check):
    if check:
        bad = 0
        for line in (OUT / "SHA256SUMS").read_text().splitlines():
            digest, path = line.split("  ", 1)
            actual = hashlib.sha256((OUT / path).read_bytes()).hexdigest()
            if actual != digest:
                print(f"{path}: {actual} != {digest}")
                bad += 1
        sys.exit(1 if bad else 0)
    results = []
    build_ocr(results)
    build_spellcheck(results)
    build_dictation(results)
    zips, table = [], []
    for kind, repo, name, langs, members in results:
        path = f"{kind}/{kind}_{name}.zip"
        blob = write_zip(OUT / path, members)
        if blob is None:
            print(f"skip {repo}: zip over {MAX_ZIP // MIB} MiB")
            continue
        sha = hashlib.sha256(blob).hexdigest()
        zips.append((repo, path, len(blob), sha))
        spdx, holder, upstream = LICENSES[repo]
        table.append(f"| `{path}` | {langs.replace(chr(34), '')} | {len(blob) / MIB:.1f} MiB | {spdx} | {holder} | {upstream} |")
        print(f"{path}: {len(blob) / MIB:.1f} MiB")
    # Модель выпала из сборки (лицензия, размер, каталог) — её прежний архив не должен остаться и уйти наружу.
    kept = {OUT / path for _, path, _, _ in zips}
    for stale in OUT.glob("*/*.zip"):
        if stale not in kept:
            print(f"remove {stale.relative_to(OUT)}")
            stale.unlink()
    (OUT / "SHA256SUMS").write_text("".join(f"{sha}  {path}\n" for _, path, _, sha in sorted(zips, key=lambda z: z[1])))
    (OUT / "README.md").write_text(
        "---\nlicense: other\nlicense_name: per-model\nlicense_link: https://huggingface.co/pwn-all/notes-models/blob/main/README.md\n"
        "tags:\n- onnx\n- sherpa-onnx\n- paddleocr\n- speech-recognition\n- ocr\n- spell-correction\n---\n\n"
        "# Models for the Notes app\n\n"
        "Each model is one zip file: `model.json` (type, name, languages, license, author, source and every model\n"
        "file with its size and SHA-256), the authors' files unchanged, their LICENSE and a README with the source\n"
        "revision. The app has no network access: the browser downloads a file from here, you pick it in the app,\n"
        "and the app installs it by `model.json`, checking every file; the SHA-256 of the whole zip (`SHA256SUMS`)\n"
        "tells it the model is one of these. Each model keeps its own license — see the table and each zip.\n\n"
        "Built by `scripts/build-models.py` in the app repository. Only models whose license allows\n"
        "redistribution are here; the others are linked to their authors from the app.\n\n"
        "| File | Languages | Size | License | Author | Original |\n| --- | --- | --- | --- | --- | --- |\n"
        + "\n".join(sorted(table)) + "\n", encoding="utf-8")
    (APP / "ModelZips.kt").write_text(kotlin(zips), encoding="utf-8")


if __name__ == "__main__":
    main("--check" in sys.argv[1:])
