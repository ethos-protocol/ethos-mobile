"""Check the localized fastlane supply tree for Google Play (#839)."""
import os
from pathlib import Path
import unittest

from store_images import dimensions

METADATA = Path(__file__).resolve().parents[3] / "android/fastlane/metadata/android"


class PlayStoreListingTests(unittest.TestCase):
    def setUp(self):
        default = os.environ.get("PLAY_DEFAULT_LOCALE", "en-US")
        self.listings = {METADATA / default}
        self.listings.update(path for path in METADATA.glob("*") if path.is_dir())

    def test_localized_listing_text(self):
        for listing in sorted(self.listings):
            for field in ("title", "short_description", "full_description"):
                path = listing / f"{field}.txt"
                with self.subTest(locale=listing.name, field=field):
                    self.assertTrue(path.is_file(), f"Missing {path}")
                    self.assertTrue(path.read_text(encoding="utf-8").strip(), f"Empty {path}")

    def test_listing_graphics(self):
        for listing in sorted(self.listings):
            images = listing / "images"
            with self.subTest(locale=listing.name, asset="icon"):
                icon = images / "icon.png"
                self.assertTrue(icon.is_file(), f"Missing {icon}")
                self.assertEqual(dimensions(icon), (512, 512))
            with self.subTest(locale=listing.name, asset="featureGraphic"):
                graphics = [path for path in images.glob("featureGraphic.*")
                            if path.suffix.lower() in {".png", ".jpg", ".jpeg"}]
                self.assertEqual(len(graphics), 1, f"Expected one feature graphic in {images}")
                self.assertEqual(dimensions(graphics[0]), (1024, 500))

    def test_phone_screenshots(self):
        for listing in sorted(self.listings):
            with self.subTest(locale=listing.name):
                folder = listing / "images/phoneScreenshots"
                shots = [path for path in folder.glob("*")
                         if path.suffix.lower() in {".png", ".jpg", ".jpeg"}]
                self.assertGreaterEqual(len(shots), 2, f"Missing screenshots in {folder}")
                self.assertLessEqual(len(shots), 8)
                for shot in shots:
                    width, height = sorted(dimensions(shot))
                    self.assertGreaterEqual(width, 320, str(shot))
                    self.assertLessEqual(height, 3840, str(shot))
                    self.assertLessEqual(height, 2 * width, str(shot))
