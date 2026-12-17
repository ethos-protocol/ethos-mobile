"""Check the scheduled scan's treatment of Gradle failures without running Gradle."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

import yaml

WORKFLOW = Path(__file__).resolve().parents[2] / "workflows/android-dependency-check.yml"


class AndroidDependencyCheckTests(unittest.TestCase):
    def run_scan_step(self, message, status):
        workflow = yaml.safe_load(WORKFLOW.read_text())
        steps = workflow["jobs"]["dependency-check"]["steps"]
        scan = next(step for step in steps if "dependencyCheckAggregate" in step.get("run", ""))
        with tempfile.TemporaryDirectory() as directory:
            wrapper = Path(directory) / "gradlew"
            wrapper.write_text(
                '#!/bin/bash\n'
                'echo "$GRADLE_MESSAGE" >&2\n'
                'exit "$GRADLE_STATUS"\n'
            )
            wrapper.chmod(0o755)
            result = subprocess.run(
                ["bash", "-e", "-c", scan["run"]], cwd=directory,
                capture_output=True, text=True, timeout=10,
                env={"PATH": os.environ["PATH"], "GRADLE_MESSAGE": message,
                     "GRADLE_STATUS": str(status)},
            )
            self.assertIn(message, (Path(directory) / "dependency-check-output.log").read_text())
            return result

    def test_cyclonedx_resolution_failure_survives_tee(self):
        # #875 failed during Gradle configuration, before the NVD update.
        result = self.run_scan_step(
            "Plugin [id: 'org.cyclonedx.bom', version: '1.9.1', apply: false] "
            "was not found in any of the following sources:", 1,
        )
        self.assertEqual(result.returncode, 1)
        self.assertNotIn("::warning::", result.stdout)

    def test_rate_limit_is_reported_as_a_warning(self):
        result = self.run_scan_step("NVD Returned Status Code: 429", 1)
        self.assertEqual(result.returncode, 0)
        self.assertIn("::warning::", result.stdout)

    def test_success_needs_no_warning(self):
        result = self.run_scan_step("BUILD SUCCESSFUL", 0)
        self.assertEqual(result.returncode, 0)
        self.assertNotIn("::warning::", result.stdout)
