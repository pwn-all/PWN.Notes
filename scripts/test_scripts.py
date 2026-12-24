#!/usr/bin/env python3
"""Проверки скриптов без сети: python3 scripts/test_scripts.py"""
import importlib.util
import unittest
from pathlib import Path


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


class Lockfile(unittest.TestCase):
    REPORT = [
        "releaseRuntimeClasspath - Runtime classpath of '/release'.\n",
        "+--- org.jetbrains.kotlin:kotlin-stdlib:2.1.20 -> 2.5.0 (*)\n",
        "+--- androidx.compose.ui:ui -> 1.9.0\n",
        "\\--- project :vault\n",
    ]

    def test_resolved_versions(self):
        self.assertEqual(
            {"org.jetbrains.kotlin:kotlin-stdlib:2.5.0", "androidx.compose.ui:ui:1.9.0"},
            load("runtime-lockfile").runtime_coords(self.REPORT),
        )

    def test_incomplete_report_is_an_error(self):
        coords = load("runtime-lockfile").runtime_coords
        vault = ["runtimeClasspath - Runtime classpath of 'main'.\n", "\\--- org.bouncycastle:bcprov-jdk18on:1.87\n"]
        for report in ([], vault, self.REPORT[:1], self.REPORT + ["+--- com.example:gone:1.0 FAILED\n"]):
            with self.assertRaises(ValueError):
                coords(report)


if __name__ == "__main__":
    unittest.main()
