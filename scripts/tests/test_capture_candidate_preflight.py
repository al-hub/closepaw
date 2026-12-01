"""Pre-CI preflight checks for the side-by-side capture candidate variant.

Verifies that ONLY the capture-candidate debug variant is bumped to code 176
(`0.1.175-capturecandidate`, package `ai.closepaw.capturecandidate`) while
release `VERSION_CODE` and `VERSION_NAME` in `gradle.properties` stay unchanged.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]


class CaptureCandidatePreflightTest(unittest.TestCase):
    def test_candidate_version_code_176_and_name_without_touching_release(self):
        gradle_props = (ROOT / "gradle.properties").read_text(encoding="utf-8")
        self.assertRegex(gradle_props, r"(?m)^VERSION_CODE=160$")
        self.assertRegex(gradle_props, r"(?m)^VERSION_NAME=0\.1\.159$")

        build_gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        m = re.search(
            r'if\s*\(providers\.gradleProperty\("closepawCaptureCandidate"\)\.orNull\s*==\s*"true"\)\s*\{(?P<body>.*?)stageCaptureCandidate',
            build_gradle,
            re.DOTALL,
        )
        self.assertIsNotNone(m, "closepawCaptureCandidate block must exist in app/build.gradle.kts")
        body = m.group("body")
        self.assertIn("output.versionCode.set(176)", body)
        self.assertIn('output.versionName.set("0.1.175-capturecandidate")', body)
        self.assertNotIn("output.versionCode.set(171)", body)

        # Candidate applicationId (base + suffix) and CaptureQaAcceptance.CANDIDATE must remain exact.
        self.assertIn('applicationId = "ai.closepaw"', build_gradle)
        self.assertIn('applicationIdSuffix = ".capturecandidate"', build_gradle)
        acceptance = (
            ROOT / "app/src/debug/kotlin/ai/closepaw/qa/CaptureQaAcceptance.kt"
        ).read_text(encoding="utf-8")
        self.assertIn('const val CANDIDATE = "ai.closepaw.capturecandidate"', acceptance)


if __name__ == "__main__":
    unittest.main()
