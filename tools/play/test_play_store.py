"""Tests for tools/play/play_store.py (run: python -m unittest discover -s tools -p "test_*.py")."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

_HERE = Path(__file__).resolve().parent
if str(_HERE) not in sys.path:
    sys.path.insert(0, str(_HERE))

import play_store  # noqa: E402

GOOD_FULL = (
    "Your phone becomes a remote for Samsung and LG TVs.\n\n"
    "Privacy Policy: https://www.telemote.help/privacy/\n\n"
    "Telemote is not affiliated with or endorsed by Samsung, LG, Roku or Google.\n"
)


class PlayStoreTests(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        for locale in play_store.LOCALES:
            self.write(locale)

    def write(self, locale: str, title: str = "Telemote - Universal TV Remote", short: str = "A fast TV remote.",
              full: str = GOOD_FULL) -> None:
        folder = self.root / play_store.LISTINGS / locale
        folder.mkdir(parents=True, exist_ok=True)
        if locale.startswith("fr"):
            full = full.replace("Privacy Policy:", "Politique de confidentialité :").replace(
                "is not affiliated with", "n’est pas affilié à")
        elif locale.startswith("es"):
            full = full.replace("is not affiliated with", "no está afiliado a")
        elif locale.startswith("tr"):
            full = full.replace("is not affiliated with", "ile bağlantı bulunmamaktadır")
        elif locale == "ar":
            full = full.replace("Telemote is not affiliated with", "لا يرتبط Telemote")
        for name, text in (("title.txt", title), ("short_description.txt", short), ("full_description.txt", full)):
            (folder / name).write_text(text + "\n", encoding="utf-8", newline="\n")

    def test_valid_listings_pass(self) -> None:
        self.assertEqual(play_store.check(self.root), [])

    def test_limits_count_code_points(self) -> None:
        self.write("en-US", title="T" * 31, short="ğ" * 80)
        errors = play_store.check(self.root)
        self.assertIn("store/play/listings/en-US/title.txt: 31 characters (limit 30)", errors)
        self.assertFalse(any("short_description" in error for error in errors))

    def test_apple_wording_and_brands_in_short_text_fail(self) -> None:
        self.write("en-GB", short="The remote for your iPhone and Samsung TV")
        errors = play_store.check(self.root)
        self.assertTrue(any("Apple wording 'iPhone'" in error for error in errors))
        self.assertTrue(any("brand names belong in the full description" in error for error in errors))

    def test_disclaimer_and_privacy_link_are_required(self) -> None:
        self.write("es-ES", full="Mando para Samsung.\n")
        errors = play_store.check(self.root)
        self.assertTrue(any("lacks the non-affiliation disclaimer" in error for error in errors))
        self.assertTrue(any("privacy policy link is missing" in error for error in errors))

    def test_localized_privacy_link_is_accepted(self) -> None:
        self.write("tr-TR", full=GOOD_FULL.replace("https://www.telemote.help/privacy/", "https://www.telemote.help/tr/privacy/"))
        self.assertEqual(play_store.check(self.root), [])

    def test_french_spacing(self) -> None:
        self.write("fr-CA", short="Simple : rapide !")
        errors = play_store.check(self.root)
        self.assertTrue(any("':' needs U+00A0" in error for error in errors))
        self.assertTrue(any("'!' needs U+202F" in error for error in errors))

    def test_missing_and_unknown_locales(self) -> None:
        for name in ("title.txt", "short_description.txt", "full_description.txt"):
            (self.root / play_store.LISTINGS / "ar" / name).unlink()
        (self.root / play_store.LISTINGS / "ar").rmdir()
        (self.root / play_store.LISTINGS / "de-DE").mkdir()
        errors = play_store.check(self.root)
        self.assertIn("store/play/listings/ar: missing locale", errors)
        self.assertTrue(any("de-DE: unknown locale" in error for error in errors))

    def test_superlatives_fail(self) -> None:
        self.write("en-CA", short="The best TV remote")
        self.assertTrue(any("'best' or '#1'" in error for error in play_store.check(self.root)))


if __name__ == "__main__":
    unittest.main()
