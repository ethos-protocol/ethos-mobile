"""App Store listing requirements from the fastlane READMEs (#838)."""
from collections import Counter
from pathlib import Path
import re
import unittest

from store_images import dimensions

IOS = Path(__file__).resolve().parents[3] / "ios/EthosProtocol"
FASTLANE = IOS / "fastlane"
METADATA = FASTLANE / "metadata"
SCREENSHOTS = FASTLANE / "screenshots"
IPHONE = {(1320, 2868), (1290, 2796), (1284, 2778), (1242, 2688)}
IPAD = {(2064, 2752), (2048, 2732)}


class AppStoreListingTests(unittest.TestCase):
    def setUp(self):
        project = (IOS / "project.yml").read_text(encoding="utf-8")
        version = re.search(r'MARKETING_VERSION:\s*["\']?([\d.]+)', project)
        self.assertIsNotNone(version, "Missing app marketing version")
        self.notes = FASTLANE / "release_notes" / version.group(1)
        self.locales = {"en-US"}
        for root in (METADATA, SCREENSHOTS):
            self.locales.update(path.name for path in root.glob("*") if path.is_dir())
        self.locales.update(path.stem for path in self.notes.glob("*.txt"))

    def require_text(self, path):
        self.assertTrue(path.is_file(), f"Missing {path}")
        text = path.read_text(encoding="utf-8").strip()
        self.assertTrue(text, f"Empty {path}")
        return text

    def test_shared_listing_fields(self):
        for field in ("copyright", "primary_category"):
            with self.subTest(field=field):
                self.require_text(METADATA / f"{field}.txt")

    def test_localized_listing_fields(self):
        fields = ("name", "subtitle", "description", "keywords", "promotional_text",
                  "support_url", "marketing_url", "privacy_url")
        for locale in sorted(self.locales):
            for field in fields:
                with self.subTest(locale=locale, field=field):
                    self.require_text(METADATA / locale / f"{field}.txt")

    def test_release_notes_for_current_version(self):
        for locale in sorted(self.locales):
            with self.subTest(locale=locale):
                text = self.require_text(self.notes / f"{locale}.txt")
                self.assertLessEqual(len(text), 4000)

    def test_phone_and_tablet_screenshots(self):
        for locale in sorted(self.locales):
            with self.subTest(locale=locale):
                counts = Counter(
                    tuple(sorted(dimensions(path))) for path in (SCREENSHOTS / locale).glob("*")
                    if path.suffix.lower() in {".png", ".jpg", ".jpeg"}
                )
                self.assertTrue(IPHONE.intersection(counts), "Missing required iPhone screenshot")
                self.assertTrue(IPAD.intersection(counts), "Missing required iPad screenshot")
                for size, count in counts.items():
                    self.assertLessEqual(count, 10, f"Too many screenshots at {size}")
