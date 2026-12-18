"""Tests for ios/scripts/expand_entitlements.py, which the release workflow signs the app with."""

from __future__ import annotations

import contextlib
import importlib.util
import io
import json
import plistlib
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
_SPEC = importlib.util.spec_from_file_location(
    "expand_entitlements", ROOT / "ios" / "scripts" / "expand_entitlements.py"
)
assert _SPEC is not None and _SPEC.loader is not None
ee = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(ee)

TEAM = "ABCDE12345"
BUNDLE = "app.telemote"


def build_settings(**overrides: str) -> list[dict]:
    """`xcodebuild -showBuildSettings -json` output for a test target and the app."""
    app = {
        "PRODUCT_BUNDLE_IDENTIFIER": BUNDLE,
        "SRCROOT": str(ROOT / "ios"),
        "CODE_SIGN_ENTITLEMENTS": "Config/Telemote.entitlements",
        "APP_GROUP_ID": "group.app.telemote",
        "KEYCHAIN_GROUP": "app.telemote.shared",
    }
    app.update(overrides)
    tests = {"PRODUCT_BUNDLE_IDENTIFIER": "app.telemote.tests", "SRCROOT": str(ROOT / "ios")}
    return [{"target": "TelemoteTests", "buildSettings": tests}, {"target": "Telemote", "buildSettings": app}]


def entitlements_file(directory: str, entitlements: dict) -> str:
    path = Path(directory) / "app.entitlements"
    path.write_bytes(plistlib.dumps(entitlements))
    return str(path)


class ExpandTests(unittest.TestCase):
    def test_the_projects_entitlements_expand(self) -> None:
        result = ee.expand(build_settings(), TEAM, BUNDLE)
        self.assertEqual(
            result,
            {
                "com.apple.developer.networking.multicast": True,
                "com.apple.security.application-groups": ["group.app.telemote"],
                "keychain-access-groups": [f"{TEAM}.app.telemote.shared"],
                "application-identifier": f"{TEAM}.{BUNDLE}",
                "com.apple.developer.team-identifier": TEAM,
            },
        )

    def test_a_signature_without_the_multicast_entitlement_fails(self) -> None:
        # A distribution profile from an App ID without Multicast Networking drops the key.
        expected = ee.expand(build_settings(), TEAM, BUNDLE)
        signed = dict(expected, **{"beta-reports-active": True})
        del signed["com.apple.developer.networking.multicast"]
        self.assertEqual(
            ee.compare(expected, signed),
            ["com.apple.developer.networking.multicast is missing from the signed app"],
        )

    def test_a_prefix_from_xcode_is_kept(self) -> None:
        result = ee.expand(build_settings(AppIdentifierPrefix="QWERTY1234."), TEAM, BUNDLE)
        self.assertEqual(result["keychain-access-groups"], ["QWERTY1234.app.telemote.shared"])

    def test_brace_references_expand(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            path = entitlements_file(directory, {"groups": ["${APP_GROUP_ID}"]})
            result = ee.expand(build_settings(CODE_SIGN_ENTITLEMENTS=path), TEAM, BUNDLE)
        self.assertEqual(result["groups"], ["group.app.telemote"])

    def test_no_entitlements_file_gives_the_signing_keys_only(self) -> None:
        result = ee.expand(build_settings(CODE_SIGN_ENTITLEMENTS=""), TEAM, BUNDLE)
        self.assertEqual(set(result), {"application-identifier", "com.apple.developer.team-identifier"})

    def test_an_empty_setting_stops_the_release(self) -> None:
        with self.assertRaisesRegex(ee.EntitlementsError, "APP_GROUP_ID"):
            ee.expand(build_settings(APP_GROUP_ID=""), TEAM, BUNDLE)

    def test_an_undefined_setting_stops_the_release(self) -> None:
        settings = build_settings()
        del settings[1]["buildSettings"]["KEYCHAIN_GROUP"]
        with self.assertRaisesRegex(ee.EntitlementsError, "KEYCHAIN_GROUP"):
            ee.expand(settings, TEAM, BUNDLE)

    def test_a_reference_with_a_modifier_stops_the_release(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            path = entitlements_file(directory, {"name": "$(PRODUCT_NAME:rfc1034identifier)"})
            with self.assertRaisesRegex(ee.EntitlementsError, "cannot expand"):
                ee.expand(build_settings(CODE_SIGN_ENTITLEMENTS=path), TEAM, BUNDLE)

    def test_a_missing_entitlements_file_stops_the_release(self) -> None:
        with self.assertRaisesRegex(ee.EntitlementsError, "cannot read"):
            ee.expand(build_settings(CODE_SIGN_ENTITLEMENTS="Config/Missing.entitlements"), TEAM, BUNDLE)

    def test_an_unknown_bundle_id_stops_the_release(self) -> None:
        with self.assertRaisesRegex(ee.EntitlementsError, "app.other"):
            ee.expand(build_settings(), TEAM, "app.other")

    def test_a_malformed_team_id_stops_the_release(self) -> None:
        with self.assertRaisesRegex(ee.EntitlementsError, "team id"):
            ee.expand(build_settings(), "abc", BUNDLE)


class CompareTests(unittest.TestCase):
    expected = {
        "com.apple.security.application-groups": ["group.app.telemote"],
        "keychain-access-groups": [f"{TEAM}.app.telemote.shared", f"{TEAM}.other"],
        "application-identifier": f"{TEAM}.{BUNDLE}",
    }

    def signed(self, **changes: object) -> dict:
        actual = dict(self.expected, **{"beta-reports-active": True, "get-task-allow": False})
        actual.update(changes)
        return actual

    def test_an_app_store_signature_with_every_entitlement_passes(self) -> None:
        self.assertEqual(ee.compare(self.expected, self.signed()), [])

    def test_array_order_does_not_matter(self) -> None:
        swapped = self.signed(**{"keychain-access-groups": [f"{TEAM}.other", f"{TEAM}.app.telemote.shared"]})
        self.assertEqual(ee.compare(self.expected, swapped), [])

    def test_a_dropped_entitlement_is_reported(self) -> None:
        actual = self.signed()
        del actual["com.apple.security.application-groups"]
        self.assertEqual(
            ee.compare(self.expected, actual),
            ["com.apple.security.application-groups is missing from the signed app"],
        )

    def test_a_changed_value_is_reported(self) -> None:
        problems = ee.compare(self.expected, self.signed(**{"keychain-access-groups": [f"{TEAM}.other"]}))
        self.assertEqual(len(problems), 1)
        self.assertIn("keychain-access-groups", problems[0])

    def test_a_development_signature_is_reported(self) -> None:
        actual = self.signed(**{"get-task-allow": True})
        del actual["beta-reports-active"]
        problems = ee.compare(self.expected, actual)
        self.assertEqual(len(problems), 2)
        self.assertTrue(all("not an App Store signature" in problem for problem in problems))


class MainTests(unittest.TestCase):
    def run_main(self, *argv: str) -> tuple[int, str]:
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(io.StringIO()):
            status = ee.main(list(argv))
        return status, output.getvalue()

    def test_expand_then_compare_round_trip(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            settings = Path(directory) / "settings.json"
            # xcodebuild may print a notice before the JSON.
            settings.write_text("note: using new build system\n" + json.dumps(build_settings()), encoding="utf-8")
            expected = Path(directory) / "expected.plist"
            status, output = self.run_main("expand", str(settings), TEAM, BUNDLE, str(expected))
            self.assertEqual(status, 0, output)
            self.assertIn("group.app.telemote", output)

            signed = plistlib.loads(expected.read_bytes())
            signed["beta-reports-active"] = True
            # codesign prints its own line before the XML when stdout is shared.
            actual = Path(directory) / "signed.plist"
            actual.write_bytes(b"Executable=/tmp/Telemote.app/Telemote\n" + plistlib.dumps(signed))
            status, output = self.run_main("compare", str(expected), str(actual))
            self.assertEqual(status, 0, output)

            del signed["keychain-access-groups"]
            actual.write_bytes(plistlib.dumps(signed))
            status, output = self.run_main("compare", str(expected), str(actual))
            self.assertEqual(status, 1)
            self.assertIn("::error::keychain-access-groups is missing", output)

    def test_errors_are_annotations(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            settings = Path(directory) / "settings.json"
            settings.write_text(json.dumps(build_settings(APP_GROUP_ID="")), encoding="utf-8")
            status, output = self.run_main("expand", str(settings), TEAM, BUNDLE, str(Path(directory) / "out"))
        self.assertEqual(status, 1)
        self.assertTrue(output.startswith("::error::build setting APP_GROUP_ID"))

    def test_bad_usage_exits_2(self) -> None:
        self.assertEqual(self.run_main("expand")[0], 2)


if __name__ == "__main__":
    unittest.main()
