"""Guard the TTLWidget source split and WidgetKit registration (#840)."""
from pathlib import Path
import re
import unittest

WIDGET = Path(__file__).resolve().parents[3] / "ios/EthosProtocol/Sources/Widget"
FAMILIES = {"systemSmall", "systemMedium", "systemLarge",
            "accessoryRectangular", "accessoryCircular"}


class TTLWidgetStructureTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.sources = {
            path: re.sub(r"(?m)^\s*//.*$", "", path.read_text(encoding="utf-8"))
            for path in WIDGET.rglob("*.swift")
        }

    def declaring_file(self, name):
        pattern = rf"\bstruct\s+{re.escape(name)}\b"
        matches = [path for path, source in self.sources.items() if re.search(pattern, source)]
        self.assertEqual(len(matches), 1, f"Expected one declaration of {name}, found {matches}")
        return matches[0]

    def test_registration_preserves_kind_configuration_and_families(self):
        registration = self.sources[self.declaring_file("TTLWidget")]
        self.assertRegex(registration, r'\bkind\s*=\s*"TTLWidget"')
        self.assertRegex(registration, r"intent:\s*VaultSelectionIntent\.self")
        self.assertRegex(registration, r"provider:\s*TTLTimelineProvider\(")
        families = re.search(r"\.supportedFamilies\(\s*\[(.*?)\]", registration, re.S)
        self.assertIsNotNone(families, "Missing WidgetKit family registration")
        self.assertCountEqual(re.findall(r"\.(\w+)", families.group(1)), FAMILIES)

    def test_provider_and_intents_are_separate_from_registration_and_views(self):
        provider = self.declaring_file("TTLTimelineProvider")
        registration = self.declaring_file("TTLWidget")
        intents = {self.declaring_file(name) for name in ("QuickCheckInIntent", "VaultSelectionIntent")}
        self.assertNotEqual(provider, registration)
        self.assertTrue(intents.isdisjoint({provider, registration}))
        for path in intents | {provider, registration}:
            with self.subTest(path=path):
                self.assertNotRegex(self.sources[path], r"\bstruct\s+\w+\s*:\s*(?:SwiftUI\.)?View\b")

    def test_each_family_routes_to_a_separate_view_file(self):
        router = self.declaring_file("TTLWidgetView")
        files = {}
        for family in sorted(FAMILIES):
            with self.subTest(family=family):
                call = re.search(rf"case\s+\.{family}\s*:\s*(?:return\s+)?(\w+)\s*\(",
                                 self.sources[router])
                self.assertIsNotNone(call, f"Missing view constructor for {family}")
                path = self.declaring_file(call.group(1))
                self.assertNotEqual(path, router)
                self.assertNotIn(path, files, f"{family} shares a file with {files.get(path)}")
                files[path] = family

    def test_quick_check_in_still_uses_shared_queue(self):
        source = self.sources[self.declaring_file("QuickCheckInIntent")]
        self.assertRegex(source, r"QueuedCheckIn\.perform\(\s*vaultID:\s*vaultID\s*\)")
