"""End-to-end checks for #837. Requires SwiftLint and an Android build environment.

Run from the repository root with python3 tests/acceptance/test_force_operations.py.
Use tracked files in a disposable tree so injected violations never reach the checkout.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]


class ForceOperationTests(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        files = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT, text=True)
        for name in files.split("\0"):
            if name and (ROOT / name).is_file():
                target = self.root / name
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(ROOT / name, target)

    def lint(self, *command, directory="."):
        return subprocess.run(
            command, cwd=self.root / directory, text=True,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=False,
        )

    def test_detekt_accepts_baseline_but_rejects_new_unsafe_call(self):
        probe = self.root / "android/app/src/main/java/com/ethosprotocol/LintProbe.kt"
        command = ("./gradlew", ":app:detektDebug", "--console=plain")
        probe.write_text("package com.ethosprotocol\n\nfun probe(value: String?) = value?.length\n")
        clean = self.lint(*command, directory="android")
        self.assertEqual(clean.returncode, 0, clean.stdout)

        probe.write_text("package com.ethosprotocol\n\nfun probe(value: String?) = value!!.length\n")
        result = self.lint(*command, directory="android")
        self.assertNotEqual(result.returncode, 0, result.stdout)
        self.assertRegex(result.stdout, r"LintProbe\.kt:3:.*UnsafeCallOnNullableType")

    def test_swiftlint_accepts_baseline_but_rejects_each_new_force_operation(self):
        sources = "ios/EthosProtocol/Sources"
        probe = self.root / sources / "LintProbe.swift"
        command = ("swiftlint", "lint", "--no-cache", "--reporter", "xcode", sources)
        probe.write_text("func probe(_ value: Any) -> String? { value as? String }\n")
        clean = self.lint(*command)
        self.assertEqual(clean.returncode, 0, clean.stdout)

        for rule, expression in (
            ("force_cast", "value as! String"),
            ("force_try", "try! String(contentsOf: value)"),
        ):
            with self.subTest(rule=rule):
                parameter = "URL" if rule == "force_try" else "Any"
                probe.write_text(
                    f"import Foundation\n\nfunc probe(_ value: {parameter}) -> String {{ {expression} }}\n"
                )
                result = self.lint(*command)
                self.assertNotEqual(result.returncode, 0, result.stdout)
                self.assertRegex(result.stdout, rf"LintProbe\.swift:3:.*error:.*\({rule}\)")


if __name__ == "__main__":
    unittest.main()
