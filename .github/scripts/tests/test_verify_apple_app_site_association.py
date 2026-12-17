"""Exercise AASA fetch failures offline, including the DNS failure in #870."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[3] / "scripts/verify_apple_app_site_association.sh"
URL = "https://ethos-protocol.app/.well-known/apple-app-site-association"


class AppleAssociationFetchTests(unittest.TestCase):
    def run_verifier(self, curl_exit, http_code):
        with tempfile.TemporaryDirectory() as directory:
            curl = Path(directory) / "curl"
            curl.write_text(
                '#!/bin/bash\n'
                'echo "$MOCK_STATUS"\n'
                'exit "$MOCK_EXIT"\n'
            )
            curl.chmod(0o755)
            return subprocess.run(
                ["bash", str(SCRIPT)], cwd=directory, capture_output=True, text=True,
                timeout=10, env={
                    "PATH": directory + os.pathsep + os.environ["PATH"],
                    "AASA_URL": URL,
                    "TEAM_IDENTIFIER": "ABCDEFGHIJ",
                    "MOCK_EXIT": str(curl_exit),
                    "MOCK_STATUS": http_code,
                },
            )

    def test_transport_failures_report_the_cause_before_parsing(self):
        for code, reason in [(6, "could not resolve host"), (28, "timed out"),
                             (60, "certificate failure")]:
            with self.subTest(code=code):
                result = self.run_verifier(code, "000")
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"{URL} is unreachable", result.stderr)
                self.assertIn(reason, result.stderr)
                self.assertNotIn("not valid JSON", result.stderr)

    def test_missing_association_file_reports_http_status(self):
        result = self.run_verifier(22, "404")
        self.assertEqual(result.returncode, 1)
        self.assertIn("Expected HTTP 200, got 404", result.stderr)
        self.assertNotIn("unreachable", result.stderr)
