"""Keep the signed preview download, TV package and version pin in sync."""
import json
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
ANDROID = "{http://schemas.android.com/apk/res/android}"


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.pin = json.loads((ROOT / "partydeck-release.json").read_text(encoding="utf8"))
        self.manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()

    def test_tv_entry_point(self):
        app = self.manifest
        pin = self.pin
        self.assertEqual(app.get("package"), pin["packageName"])
        self.assertEqual(app.get(ANDROID + "versionName"), pin["version"])
        self.assertEqual(app.get(ANDROID + "versionCode"), str(pin["versionCode"]))
        self.assertEqual(app.find("uses-sdk").get(ANDROID + "minSdkVersion"), str(pin["minSdk"]))
        targets = []
        for activity in app.findall("./application/activity"):
            if activity.get(ANDROID + "exported") != "true":
                continue
            for intent in activity.findall("intent-filter"):
                if any(a.get(ANDROID + "name") == "android.intent.action.MAIN" for a in intent.findall("action")):
                    if any(c.get(ANDROID + "name") == pin["category"] for c in intent.findall("category")):
                        name = activity.get(ANDROID + "name")
                        targets.append(pin["packageName"] + name if name.startswith(".") else name)
        self.assertEqual(pin["category"], "android.intent.category.LEANBACK_LAUNCHER")
        self.assertEqual(targets, [pin["activity"]])

    def test_release_links(self):
        pin = self.pin
        self.assertEqual(pin["tag"], "v" + pin["version"])
        self.assertEqual(pin["apk"], "PartyDeck-" + pin["version"] + ".apk")
        base = "https://github.com/davidpckl77/PartyDeck-TV/releases/"
        self.assertEqual(pin["url"], base + "download/" + pin["tag"] + "/" + pin["apk"])
        for name in ("sha256", "signerSha256"):
            self.assertRegex(pin[name], r"^[0-9a-f]{64}$")
        for path in ("INSTALL.md", "docs/HAOS.md"):
            self.assertIn(pin["url"], (ROOT / path).read_text(encoding="utf8"))
        self.assertIn(pin["sha256"], (ROOT / "INSTALL.md").read_text(encoding="utf8").lower())
        self.assertIn(base + "tag/" + pin["tag"], (ROOT / "README.md").read_text(encoding="utf8"))


if __name__ == "__main__":
    unittest.main()
