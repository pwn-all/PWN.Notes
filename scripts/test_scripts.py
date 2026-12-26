#!/usr/bin/env python3
"""Проверки скриптов без сети: python3 scripts/test_scripts.py"""
import contextlib
import importlib.util
import io
import tempfile
import unittest
import urllib.error
from pathlib import Path
from unittest import mock


def load(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), Path(__file__).with_name(f"{name}.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class Versions(unittest.TestCase):
    def test_order(self):
        key = load("check-versions").key
        order = ["1.0-alpha02", "1.0-beta01", "1.0-rc01", "1.0-rc2", "1.0-rc10", "1.0", "1.0.1", "1.9", "1.10-rc01", "1.10"]
        self.assertEqual(order, sorted(reversed(order), key=key))

    def test_newest_release_is_a_version(self):
        tags = [("nightly", False), ("asr-models", False), ("v2.1.0", True), ("v2.0.9", False), ("v2.0.10", False), ("v1.13.8", False)]
        releases = [{"tag_name": tag, "prerelease": pre} for tag, pre in tags]
        self.assertEqual("2.0.10", load("check-versions").newest_release(releases))
        self.assertIsNone(load("check-versions").newest_release(releases[:2]))

    def test_the_vault_is_checked_too(self):
        script = load("check-versions")
        catalogs = {
            "gradle/libs.versions.toml": '[versions]\na = "2"\n[libraries]\na = { module = "x:a", version.ref = "a" }\n',
            "vault/gradle/libs.versions.toml": '[versions]\nb = "1"\n[plugins]\nb = { id = "x.b", version.ref = "b" }\n',
        }
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        for path, text in catalogs.items():
            file = Path(folder.name, path)
            (file.parent / "wrapper").mkdir(parents=True)
            file.write_text(text)
            (file.parent / "wrapper/gradle-wrapper.properties").write_text("distributionUrl=gradle-9.0-bin.zip")
        out = io.StringIO()
        with (
            contextlib.chdir(folder.name),
            contextlib.redirect_stdout(out),
            mock.patch.object(script, "latest", lambda *_: "2"),
            mock.patch.object(script, "fetch_json", lambda _: {"version": "9.0"}),
        ):
            self.assertEqual(1, script.main())
        self.assertIn("x:a 2\n", out.getvalue())
        self.assertIn("x.b:x.b.gradle.plugin 1 -> 2", out.getvalue())

    def test_a_silent_server_is_asked_three_times(self):
        script = load("check-versions")
        with mock.patch.object(script.time, "sleep"):
            question = mock.Mock(side_effect=[None, OSError(), "1.2"])
            self.assertEqual("1.2", script.asked(question))
            question = mock.Mock(return_value=None)
            self.assertIsNone(script.asked(question))
            self.assertEqual(3, question.call_count)

    def latest(self, *repos):
        """Ответы репозиториев по порядку: список версий, None — такой библиотеки там нет, исключение — не ответил."""
        script = load("check-versions")
        answers = dict(zip(script.REPOS, repos, strict=True))

        def urlopen(url, timeout):
            answer = next(answers[repo] for repo in answers if url.startswith(repo))
            if answer is None:
                raise urllib.error.HTTPError(url, 404, "Not Found", None, None)
            if isinstance(answer, Exception):
                raise answer
            return io.BytesIO(f"<m>{''.join(f'<version>{v}</version>' for v in answer)}</m>".encode())

        with mock.patch("urllib.request.urlopen", urlopen):
            return script.latest("a.b", "c", False)

    def test_latest_is_the_highest_of_all_repositories(self):
        # Исправление старой ветки вышло последним.
        self.assertEqual("2.2.0", self.latest(None, ["2.1.0", "2.2.0", "2.3.0-rc01", "2.1.1"], None))
        # Первый репозиторий давно не обновляется: так лежит KSP.
        self.assertEqual("2.3.16", self.latest(["1.5.30-1.0.0"], ["2.3.10", "2.3.16"], None))
        # Древняя нумерация словом: так лежит Guava.
        self.assertEqual("33.8.0-jre", self.latest(None, ["r03", "33.8.0-jre"], None))
        self.assertIsNone(self.latest(None, None, None))
        # Не ответил хоть один — не проверено: новая версия могла лежать там.
        self.assertIsNone(self.latest(["1.0"], OSError("нет сети"), None))


class Models(unittest.TestCase):
    def build(self, failure):
        """Сборка единственной модели каталога, у которой архива нет, а файлы не отдали с ошибкой [failure]."""
        script = load("build-models")
        repo = next(repo for repo in script.LICENSES if "/" in repo)
        with (
            mock.patch.object(script, "stt_catalog", lambda: [(repo, "", 0, [])]),
            mock.patch("urllib.request.urlopen", side_effect=failure),
            contextlib.redirect_stdout(io.StringIO()) as out,
        ):
            script.build_dictation([])
        return out.getvalue()

    def test_missing_repository_is_skipped(self):
        for code in (401, 404):
            self.assertIn("no files found", self.build(urllib.error.HTTPError("", code, "", None, None)))

    def test_failed_request_stops_the_build(self):
        # Сборка дальше стёрла бы готовый архив модели, которая никуда не делась.
        for failure in (urllib.error.HTTPError("", 503, "", None, None), urllib.error.URLError("нет сети"), TimeoutError()):
            with self.assertRaises(OSError):
                self.build(failure)


class Lockfile(unittest.TestCase):
    REPORT = [
        "releaseRuntimeClasspath - Runtime classpath of '/release'.\n",
        "+--- org.jetbrains.kotlin:kotlin-stdlib:2.1.20 -> 2.5.0 (*)\n",
        "+--- androidx.compose.ui:ui -> 1.9.0\n",
        "\\--- project :vault\n",
        "runtimeClasspath - Runtime classpath of 'main'.\n",
        "\\--- org.bouncycastle:bcprov-jdk18on:1.87\n",
    ]

    def test_resolved_versions(self):
        self.assertEqual(
            {"org.jetbrains.kotlin:kotlin-stdlib:2.5.0", "androidx.compose.ui:ui:1.9.0", "org.bouncycastle:bcprov-jdk18on:1.87"},
            load("runtime-lockfile").runtime_coords(self.REPORT),
        )

    def test_incomplete_report_is_an_error(self):
        coords = load("runtime-lockfile").runtime_coords
        app, vault = self.REPORT[:4], self.REPORT[4:]
        for report in ([], vault, app, app[:1] + vault, app + vault[:1], self.REPORT + ["+--- com.example:gone:1.0 FAILED\n"]):
            with self.assertRaises(ValueError):
                coords(report)


if __name__ == "__main__":
    unittest.main()
