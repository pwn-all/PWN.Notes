#!/usr/bin/env python3
"""Сверяет, что проект собирается на последнем: библиотеки из gradle/libs.versions.toml приложения
и хранилища (vault) — с Maven Central, Google Maven и Gradle Plugin Portal.

Запуск: python3 scripts/check-versions.py [--allow-prerelease]
Код возврата 1, если хоть что-то отстало — этого достаточно для гейта в CI.

"""
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path
from xml.etree import ElementTree

REPOS = (
    "https://dl.google.com/dl/android/maven2",
    "https://repo1.maven.org/maven2",
    "https://plugins.gradle.org/m2",
)

# Каталог и обёртка Gradle есть и у приложения, и у хранилища: оно собирается и само по себе.
ROOTS = ("gradle", "vault/gradle")

PRERELEASE = re.compile(r"-(alpha|beta|rc|dev|eap|M|SNAPSHOT)", re.IGNORECASE)

# Зависимости, которых нет ни на одном maven: их версия — старший тег-номер среди релизов на GitHub.
GITHUB = {
    "com.k2fsa.sherpa.onnx:sherpa-onnx": "k2-fsa/sherpa-onnx",
}



def parse_catalog(path):
    """-> (versions, [(имя, group, artifact, ключ-версии)])"""
    text = open(path).read()
    versions = dict(re.findall(r'^(\w[\w-]*)\s*=\s*"([^"]+)"', text, re.M))
    coords = []
    for name, group, artifact, ref in re.findall(
        r'^([\w-]+)\s*=\s*\{\s*module\s*=\s*"([^:]+):([^"]+)"\s*,\s*version\.ref\s*=\s*"([^"]+)"',
        text, re.M,
    ):
        coords.append((name, group, artifact, ref))
    for name, plugin_id, ref in re.findall(
        r'^([\w-]+)\s*=\s*\{\s*id\s*=\s*"([^"]+)"\s*,\s*version\.ref\s*=\s*"([^"]+)"', text, re.M
    ):
        coords.append((name, plugin_id, f"{plugin_id}.gradle.plugin", ref))
    return versions, coords


def newest_release(releases):
    """Последним GitHub называет и ночную сборку, и набор моделей: версия — только тег-номер."""
    tags = [r["tag_name"] for r in releases if not r["prerelease"]]
    return max((t.lstrip("v") for t in tags if re.fullmatch(r"v?\d+(\.\d+)+", t)), key=key, default=None)


def latest(group, artifact, allow_pre):
    repo = GITHUB.get(f"{group}:{artifact}")
    if repo:
        try:
            return newest_release(fetch_json(f"https://api.github.com/repos/{repo}/releases?per_page=100"))
        except Exception:
            return None
    path = f"{group.replace('.', '/')}/{artifact}/maven-metadata.xml"
    found = []
    # Старшая по всем репозиториям, а не последняя в первом: исправление старой ветки выходит позже новой, а KSP
    # переехал из Google Maven в Maven Central, и прежний адрес остановился на 1.5.30.
    for repo in REPOS:
        try:
            with urllib.request.urlopen(f"{repo}/{path}", timeout=15) as response:
                tree = ElementTree.fromstring(response.read())
        except urllib.error.HTTPError as error:
            if error.code == 404:
                continue
            return None
        except Exception:
            return None
        found += [v.text for v in tree.iter("version") if v.text and (allow_pre or not PRERELEASE.search(v.text))]
    return max(found, key=key, default=None)


def asked(question):
    """Сервер изредка не отвечает с первого раза: до трёх попыток. None — ответа так и нет."""
    for pause in (0, 5, 20):
        time.sleep(pause)
        try:
            if answer := question():
                return answer
        except Exception:
            pass
    return None


def key(version):
    """Числовое сравнение с оглядкой на суффиксы: 1.10.0 > 1.9.0, 1.0 > 1.0-rc01."""
    pre = PRERELEASE.search(version)
    release, suffix = (version[:pre.start()], version[pre.start():].lower()) if pre else (version, "")
    # Суффикс — после номера выпуска целиком: внутри него «1.0-rc01» была бы длиннее, а значит, новее «1.0».
    # Слово младше числа: «r03» старше «33.8.0-jre» не бывает.
    numbers = [int(p) if p.isdigit() else -1 for p in re.split(r"[.\-]", release)]
    return (numbers, 0 if pre else 1, [(1, int(p)) if p.isdigit() else (0, p) for p in re.findall(r"\d+|[a-z]+", suffix)])


def fetch_json(url):
    headers = {"User-Agent": "notes-release-gate"}
    if url.startswith("https://api.github.com/") and (token := os.getenv("GH_TOKEN")):
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(request, timeout=20) as response:
        return json.load(response)


def main():
    allow_pre = "--allow-prerelease" in sys.argv
    coords = []
    for root in ROOTS:
        versions, found = parse_catalog(f"{root}/libs.versions.toml")
        coords += [(group, artifact, versions.get(ref), f"{ref} в {root}") for _, group, artifact, ref in found]
    stale, unknown, ahead = [], [], []
    seen = {}
    for group, artifact, current, ref in coords:
        if current is None:
            continue
        newest = seen.get((group, artifact)) or asked(lambda: latest(group, artifact, allow_pre))
        seen[(group, artifact)] = newest
        if newest is None:
            unknown.append(f"{group}:{artifact}")
            continue
        if key(newest) > key(current):
            stale.append((f"{group}:{artifact}", current, newest, ref))
        elif f"{group}:{artifact}" in GITHUB and key(current) > key(newest):
            # Версии новее последнего тега на GitHub у этих библиотек не бывает: так выглядит
            # подделка, выложенная под той же группой в Maven Central.
            ahead.append((f"{group}:{artifact}", current, newest))
        else:
            print(f"  ok       {group}:{artifact} {current}")
    newest_gradle = asked(lambda: fetch_json("https://services.gradle.org/versions/current")["version"])
    for root in ROOTS:
        wrapper = Path(f"{root}/wrapper/gradle-wrapper.properties").read_text(encoding="utf-8")
        installed = re.search(r"gradle-([\d.]+)-(?:bin|all)\.zip", wrapper)
        if not installed or not newest_gradle:
            unknown.append("Gradle Wrapper")
        elif key(newest_gradle) > key(installed[1]):
            stale.append(("Gradle Wrapper", installed[1], newest_gradle, f"distributionUrl в {root}"))
        else:
            print(f"  ok       Gradle Wrapper {installed[1]}")
    for module, current, newest, ref in stale:
        print(f"  ОТСТАЛА  {module} {current} -> {newest}   (ключ {ref})")
    for module in unknown:
        print(f"  ?        {module}: метаданные не найдены")
    for module, current, newest in ahead:
        print(f"  НОВЕЕ    {module} {current}: на GitHub последний релиз {newest} — не подмена ли из Central?")
    # Ненайденные метаданные — это «не проверили», а не «всё хорошо»: выпускать под таким
    # ответом нельзя, иначе отвалившаяся сеть молча превращает гейт в зелёный.
    if stale or unknown or ahead:
        print(f"\nустарело: библиотек {len(stale)}, не проверено: {len(unknown)}, нет в релизах: {len(ahead)}")
        return 1
    print("\nвсё на последних стабильных версиях")
    return 0


if __name__ == "__main__":
    sys.exit(main())
