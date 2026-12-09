#!/usr/bin/env python3
"""List recent model candidates from upstream without downloading or installing weights."""

import re
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import quote, urlencode

from importlib import import_module

speech = import_module("sherpa-catalog")
grammar = import_module("grammar-catalog")

HARDWARE = re.compile(r"-(?:rk\d{4}|axera|ascend|rknn)(?:-|\.)", re.I)
ARCHIVE = re.compile(r"(?:sherpa-onnx-.*\.tar\.bz2|vosk-model-.*-onnx(?:-int8)?\.zip)")
MODEL_ID = re.compile(r"[\w.-]+/[\w.-]+", re.ASCII)


def known_repos(catalog: Path, pattern: re.Pattern) -> set[str]:
    repos = {entry[1] for entry in pattern.finditer(catalog.read_text(encoding="utf-8"))}
    if not repos:
        raise ValueError(f"No model entries in {catalog.name}")
    return repos


def recent_archives(assets, known, since):
    for asset in assets:
        name = asset["name"]
        folder = name.removesuffix(".tar.bz2").removesuffix(".zip")
        if (asset["created_at"][:10] >= since and folder not in known
                and ARCHIVE.fullmatch(name) and not HARDWARE.search(name)):
            yield asset


def hf_candidates(known, since):
    seen = set(known)
    for term in ("sherpa-onnx", "grammar-correction", "spell-correction", "punctuation", "sage-ru"):
        query = urlencode({"search": term, "filter": "onnx", "sort": "lastModified", "direction": -1,
                           "limit": 50, "full": "true"})
        for model in speech.fetch_json(f"{speech.HF}/api/models?{query}"):
            repo = model["id"]
            if (not MODEL_ID.fullmatch(repo) or repo in seen or model.get("gated")
                    or (model.get("lastModified") or "")[:10] < since
                    or "onnx" not in model.get("tags", []) or HARDWARE.search(repo)):
                continue
            seen.add(repo)
            yield model


def main():
    speech_repos = known_repos(speech.CATALOG, speech.ENTRY)
    grammar_repos = known_repos(grammar.CATALOG, grammar.ENTRY)
    known_folders = {repo.rsplit("/", 1)[-1] for repo in speech_repos}
    # Keep one week of overlap so delayed weekly runs don't miss publication dates.
    since = (datetime.now(timezone.utc).date() - timedelta(days=14)).isoformat()
    print(f"\n### Model candidates since {since}\n")
    print("Candidates need format, license, and device checks before recommendation.\n")
    count = 0
    assets = speech.fetch_json(speech.RELEASE)["assets"]
    for asset in recent_archives(assets, known_folders, since):
        name = asset["name"]
        url = f"https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/{quote(name)}"
        digest = asset.get("digest") or "SHA-256 not published"
        print(f"- [{name}]({url}) · {asset['size'] / speech.MIB:.0f} MiB · {digest}")
        count += 1
    for model in hf_candidates(speech_repos | grammar_repos, since):
        repo = model["id"]
        license_ = next((tag for tag in model["tags"] if re.fullmatch(r"license:[\w.-]+", tag)), "license unlisted")
        print(f"- [{repo}]({speech.HF}/{quote(repo)}) · {license_}")
        count += 1
    if not count:
        print("No recent candidates in the monitored sources.")


if __name__ == "__main__":
    main()
