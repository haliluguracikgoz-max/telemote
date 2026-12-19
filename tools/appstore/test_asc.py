"""Tests for the App Store Connect tool's offline parts (#30)."""

import contextlib
import io
import json
import pathlib
import tempfile
import unittest
from unittest import mock

from . import asc


def write_locale(root: pathlib.Path, locale: str, **overrides: str) -> None:
    lang = "" if locale.startswith("en") else locale.split("-")[0] + "/"
    fields = {
        "name": "Telemote - Universal TV Remote",
        "subtitle": "Smart TV control over Wi-Fi",
        "keywords": "controller,television,channel,volume",
        "description": (
            "Control your TV.\nTerms of Use: https://www.telemote.help/"
            f"{lang}terms/\nPrivacy Policy: https://www.telemote.help/{lang}privacy/"
        ),
        "promotional_text": "Your TV in your hand.",
        "marketing_url": f"https://www.telemote.help/{lang}",
        "support_url": f"https://www.telemote.help/{lang}support/",
        "privacy_url": f"https://www.telemote.help/{lang}privacy/",
    }
    fields.update(overrides)
    folder = root / locale
    folder.mkdir(parents=True, exist_ok=True)
    for field, (file, _) in asc.LOCALE_FIELDS.items():
        (folder / file).write_text(fields[field] + "\n", encoding="utf-8")


class MetadataCheckTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.temp.name)
        (self.root / "copyright.txt").write_text("2026 Example\n", encoding="utf-8")
        (self.root / "primary_category.txt").write_text("UTILITIES\n", encoding="utf-8")

    def tearDown(self):
        self.temp.cleanup()

    def check(self):
        return asc.check_metadata(asc.load_metadata(self.root))

    def test_valid_text_passes(self):
        write_locale(self.root, "en-US")
        errors, _ = self.check()
        self.assertEqual(errors, [])

    def test_limits_brands_and_repeated_keywords_fail(self):
        write_locale(self.root, "en-US", subtitle="Remote for Samsung and LG TVs, fast",
                     keywords="remote,tv remote,controller, volume,controller")
        errors, _ = self.check()
        text = "\n".join(errors)
        self.assertIn("subtitle.txt has 35 characters", text)
        self.assertIn("brand name", text)
        self.assertIn("no spaces around commas", text)
        self.assertIn("repeats 'controller'", text)
        self.assertIn("'tv remote' is already in the name or subtitle", text)

    def test_description_must_link_terms_and_privacy(self):
        write_locale(self.root, "en-US", description="Control your TV.")
        errors, _ = self.check()
        self.assertTrue(any("Privacy Policy" in e for e in errors))
        self.assertTrue(any("Terms of Use" in e for e in errors))

    def test_french_spacing_and_apostrophes(self):
        write_locale(self.root, "en-US")
        write_locale(self.root, "fr-FR", name="Telemote - Télécommande TV", subtitle="Contrôlez votre TV !",
                     promotional_text="L'appli !")
        errors, _ = self.check()
        text = "\n".join(errors)
        self.assertIn("needs U+202F", text)
        self.assertIn("typographic apostrophe", text)

    def test_french_spacing_accepts_correct_text(self):
        self.assertEqual(asc.french_spacing_problems("Prêt ? Oui : voir https://www.telemote.help/fr/"), [])


class TokenTests(unittest.TestCase):
    def test_der_signature_becomes_raw_r_and_s(self):
        r = bytes([0x00, 0x80]) + bytes(31)  # 33 bytes with a leading zero: r is 32 bytes
        s = bytes([0x01, 0x02])  # short s is left-padded
        der = bytes([0x30, 2 + len(r) + 2 + len(s), 0x02, len(r)]) + r + bytes([0x02, len(s)]) + s
        raw = asc.der_to_raw(der)
        self.assertEqual(len(raw), 64)
        self.assertEqual(raw[:32], bytes([0x80]) + bytes(31))
        self.assertEqual(raw[32:], bytes(30) + bytes([0x01, 0x02]))

    def test_bad_signature_is_refused(self):
        with self.assertRaises(ValueError):
            asc.der_to_raw(b"\x31\x00")


class RepositoryTextTests(unittest.TestCase):
    def test_repository_store_text_passes_the_check(self):
        meta = asc.load_metadata()
        if not meta["locales"]:
            self.skipTest("no store text yet")
        errors, _ = asc.check_metadata(meta)
        self.assertEqual(errors, [])

    def test_repository_captions_pass_the_check(self):
        if not asc.CAPTIONS.exists():
            self.skipTest("no captions yet")
        self.assertEqual(asc.check_captions(), [])


class CaptionCheckTests(unittest.TestCase):
    def check(self, captions: dict) -> list[str]:
        with tempfile.TemporaryDirectory(dir=asc.ROOT) as folder:
            path = pathlib.Path(folder) / "captions.json"
            path.write_text(json.dumps(captions), encoding="utf-8")
            return asc.check_captions(path)

    def valid(self) -> dict:
        return {language: {screen: "Short caption" for screen in asc.CAPTION_SCREENS}
                for language in asc.CAPTION_LANGUAGES}

    def test_valid_captions_pass(self):
        self.assertEqual(self.check(self.valid()), [])

    def test_missing_long_loud_and_branded_captions_fail(self):
        captions = self.valid()
        del captions["tr"]["source"]
        captions["en"]["remote"] = "x" * (asc.CAPTION_LIMIT + 1)
        captions["es"]["welcome"] = "Sin anuncios!"
        captions["ar"]["tv-list"] = "Finds your Roku"
        captions["fr"]["pairing"] = "TV introuvable? On vous aide"
        errors = self.check(captions)
        self.assertEqual(len(errors), 5, errors)


class FakeConnect:
    """App Store Connect with one app version, its subscription and the subscription's group."""

    def __init__(self, version_state="DEVELOPER_REJECTED", build="12", submissions=()):
        self.version = {"id": "version", "attributes": {"versionString": "0.1.0", "appVersionState": version_state}}
        self.build = {"id": "build", "attributes": {"version": build, "processingState": "VALID"}} if build else None
        self.product_states = {"groupVersion": ["DEVELOPER_REJECTED"], "subscriptionVersion": ["DEVELOPER_REJECTED"]}
        self.submissions = {s["id"]: s for s in submissions}
        self.writes = []
        self.refused_items = set()

    @staticmethod
    def submission(identifier, state, *items):
        return {"id": identifier, "attributes": {"state": state}, "items": list(items)}

    def get(self, path, ok404=False, **params):
        if path.endswith("/build"):
            return {"data": self.build}
        return {"data": self.submissions[path.rsplit("/", 1)[-1]]}

    def get_all(self, path, **params):
        if path.endswith("/appStoreVersions"):
            return [self.version], []
        if path.endswith("/subscriptionGroups"):
            group = {"id": "group", "attributes": {"referenceName": "Telemote Premium"},
                     "relationships": {"subscriptions": {"data": [{"type": "subscriptions", "id": "annual"}]}}}
            return [group], [{"type": "subscriptions", "id": "annual", "attributes": {"productId": "premium.annual"}}]
        if path == "/v1/subscriptionGroups/group/versions":
            return self.versions("groupVersion"), []
        if path == "/v1/subscriptions/annual/versions":
            return self.versions("subscriptionVersion"), []
        if path == "/v1/reviewSubmissions":
            states = params["filter[state]"].split(",")
            return [s for s in self.submissions.values() if s["attributes"]["state"] in states], []
        if path.startswith("/v1/reviewSubmissions/") and path.endswith("/items"):
            items = self.submissions[path.split("/")[3]]["items"]
            return [{"id": f"item-{name}", "attributes": {"state": "READY_FOR_REVIEW"},
                     "relationships": {name: {"data": {"type": "x", "id": item_id}}}} for name, item_id in items], []
        raise AssertionError(f"unexpected read: {path}")

    def versions(self, name):
        return [{"id": name, "attributes": {"state": state}} for state in self.product_states[name]]

    def call(self, method, path, body=None, **_):
        data = body["data"]
        self.writes.append((method, path, data.get("attributes")))
        if method == "POST" and path == "/v1/reviewSubmissions":
            self.submissions["new"] = self.submission("new", "READY_FOR_REVIEW")
            return {"data": self.submissions["new"]}
        if method == "POST":
            related = {k: v["data"]["id"] for k, v in data["relationships"].items()}
            submission = self.submissions[related.pop("reviewSubmission")]
            submission["items"] += [item for item in related.items() if item[0] not in self.refused_items]
        elif data["attributes"].get("canceled"):
            self.submissions[data["id"]]["attributes"]["state"] = "COMPLETE"
            self.version["attributes"]["appVersionState"] = "DEVELOPER_REJECTED"
        elif data["attributes"].get("submitted"):
            self.submissions[data["id"]]["attributes"]["state"] = "WAITING_FOR_REVIEW"
        return {"data": {}}


ALL_ITEMS = {("appStoreVersion", "version"), ("subscriptionGroupVersion", "groupVersion"),
             ("subscriptionVersion", "subscriptionVersion")}


class ReviewSubmissionTests(unittest.TestCase):
    def run_command(self, connect, *argv):
        """The command's output; an exit code other than 0 raises SystemExit."""
        output = io.StringIO()
        with mock.patch.object(asc, "client_from_env", lambda: connect), \
                mock.patch.object(asc, "find_app", lambda _: {"id": "app", "attributes": {}}), \
                mock.patch.object(asc.time, "sleep"), contextlib.redirect_stdout(output):
            try:
                asc.main(list(argv))
            except SystemExit:
                self.failure = output.getvalue()
                raise
        return output.getvalue()

    def test_withdraw_cancels_what_is_with_app_review(self):
        connect = FakeConnect("IN_REVIEW", submissions=[
            FakeConnect.submission("old", "COMPLETE"), FakeConnect.submission("open", "IN_REVIEW", *ALL_ITEMS)])
        text = self.run_command(connect, "withdraw")
        self.assertEqual(connect.writes, [("PATCH", "/v1/reviewSubmissions/open", {"canceled": True})])
        self.assertIn("version 0.1.0: DEVELOPER_REJECTED", text)

    def test_withdraw_without_an_open_submission_fails(self):
        connect = FakeConnect("READY_FOR_DISTRIBUTION", submissions=[FakeConnect.submission("old", "COMPLETE")])
        with self.assertRaises(SystemExit):
            self.run_command(connect, "withdraw")
        self.assertEqual(connect.writes, [])

    def test_submit_sends_the_version_with_its_subscription_and_group(self):
        connect = FakeConnect()
        text = self.run_command(connect, "submit", "--build", "12")
        self.assertEqual(set(connect.submissions["new"]["items"]), ALL_ITEMS)
        self.assertEqual(connect.writes[-1], ("PATCH", "/v1/reviewSubmissions/new", {"submitted": True}))
        self.assertIn("WAITING_FOR_REVIEW", text)

    def test_submit_completes_a_draft_that_is_already_open(self):
        draft = FakeConnect.submission("draft", "READY_FOR_REVIEW", ("appStoreVersion", "version"))
        connect = FakeConnect("READY_FOR_REVIEW", submissions=[draft])
        self.run_command(connect, "submit", "--build", "12")
        self.assertEqual(len(draft["items"]), 3)
        self.assertEqual(set(draft["items"]), ALL_ITEMS)
        self.assertNotIn("new", connect.submissions)

    def test_submit_leaves_an_approved_subscription_out(self):
        connect = FakeConnect()
        connect.product_states = {"groupVersion": ["APPROVED"], "subscriptionVersion": ["REPLACED_WITH_NEW_VERSION", "APPROVED"]}
        self.run_command(connect, "submit", "--build", "12")
        self.assertEqual(connect.submissions["new"]["items"], [("appStoreVersion", "version")])

    def test_dry_run_writes_nothing(self):
        connect = FakeConnect()
        text = self.run_command(connect, "submit", "--dry-run", "--build", "12")
        self.assertEqual(connect.writes, [])
        self.assertIn("iOS 0.1.0 (12)", text)
        self.assertIn("subscription premium.annual", text)
        self.assertIn("Nothing was sent.", text)

    def test_submit_refuses_before_it_writes(self):
        unknown = FakeConnect.submission("draft", "READY_FOR_REVIEW", ("appEvent", "event"))
        no_product = FakeConnect()
        no_product.product_states["subscriptionVersion"] = ["IN_REVIEW"]
        cases = {
            "has build 9, not 12": FakeConnect(build="9"),
            "has build none, not 12": FakeConnect(build=None),
            "no editable App Store version": FakeConnect("IN_REVIEW"),
            "holds something else": FakeConnect(submissions=[unknown]),
            "subscription premium.annual is not approved": no_product,
        }
        for message, connect in cases.items():
            with self.subTest(message):
                with self.assertRaises(SystemExit):
                    self.run_command(connect, "submit", "--build", "12")
                self.assertIn(message, self.failure)
                self.assertEqual(connect.writes, [])

    def test_submit_stops_when_an_item_did_not_get_in(self):
        connect = FakeConnect()
        connect.refused_items = {"subscriptionGroupVersion"}
        with self.assertRaises(SystemExit):
            self.run_command(connect, "submit", "--build", "12")
        self.assertIn("the submission lacks: group", self.failure)
        self.assertNotIn({"submitted": True}, [attributes for _, _, attributes in connect.writes])


if __name__ == "__main__":
    unittest.main()
