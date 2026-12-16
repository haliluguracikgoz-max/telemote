"""Tests for the App Store Connect tool's offline parts (#30)."""

import json
import pathlib
import tempfile
import unittest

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


if __name__ == "__main__":
    unittest.main()
