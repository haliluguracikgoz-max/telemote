#!/usr/bin/env python3
"""Checks for the Google Play listing texts in ``store/play/listings`` (#46, ADR 0005).

Usage (from the repository root)::

    python tools/play/play_store.py check

Every locale folder needs ``title.txt`` (30 characters), ``short_description.txt`` (80) and
``full_description.txt`` (4000), counted in Unicode code points as Play Console counts them. The
texts must not use Apple wording, must keep the non-affiliation disclaimer when they name TV
brands, and French texts must use the French spacing rules (CLAUDE.md). Python 3.12 standard
library only; importing this module has no side effects.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LISTINGS = Path("store/play/listings")
LOCALES = ("en-US", "en-GB", "en-AU", "en-CA", "fr-FR", "fr-CA", "es-ES", "es-419", "tr-TR", "ar")
FIELDS = {"title.txt": 30, "short_description.txt": 80, "full_description.txt": 4000}
FORBIDDEN = ("iPhone", "iPad", "Apple", "App Store", "iOS", "TestFlight")
BRANDS = ("Samsung", "LG", "Roku", "Google")
# The non-affiliation disclaimer names every brand once more in its own sentence (spec §12).
DISCLAIMER_MARKERS = {
    "en": "is not affiliated with",
    "fr": "n’est pas affilié",
    "es": "no está afiliado",
    "tr": "bağlantı bulunmamaktadır",
    "ar": "لا يرتبط",
}
PRIVACY_URL = re.compile(r"https://www\.telemote\.help/(?:[a-z]{2}/)?privacy/")
SUPERLATIVES = re.compile(r"\b(best|#1|number one|top rated|free download)\b", re.IGNORECASE)


def french_spacing_problems(text: str) -> list[str]:
    """French needs U+202F before ! ? ; and U+00A0 before : (URLs are skipped)."""
    problems = []
    for line_number, line in enumerate(text.splitlines(), start=1):
        line = re.sub(r"https?://\S+", "", line)
        for match in re.finditer(r"[!?;:]", line):
            mark = match.group()
            before = line[match.start() - 1] if match.start() > 0 else ""
            expected = " " if mark == ":" else " "
            if before != expected:
                problems.append(f"line {line_number}: '{mark}' needs U+{ord(expected):04X} before it")
    return problems


def check_listing(folder: Path, locale: str) -> list[str]:
    errors = []
    where = folder.as_posix()
    texts = {}
    for name, limit in FIELDS.items():
        path = folder / name
        if not path.is_file():
            errors.append(f"{where}/{name}: missing")
            continue
        text = path.read_text(encoding="utf-8").rstrip("\n")
        texts[name] = text
        if not text.strip():
            errors.append(f"{where}/{name}: empty")
        if len(text) > limit:
            errors.append(f"{where}/{name}: {len(text)} characters (limit {limit})")
        if name != "full_description.txt" and "\n" in text:
            errors.append(f"{where}/{name}: must be one line")
        for word in FORBIDDEN:
            if re.search(rf"(?<![\w]){re.escape(word)}(?![\w])", text):
                errors.append(f"{where}/{name}: Apple wording '{word}' is not allowed on Google Play")
        if SUPERLATIVES.search(text):
            errors.append(f"{where}/{name}: claims like 'best' or '#1' break Google Play's metadata policy")
        if locale.startswith("fr"):
            errors.extend(f"{where}/{name}: {problem}" for problem in french_spacing_problems(text))
    short = texts.get("short_description.txt", "")
    for brand in BRANDS:
        if brand in short:
            errors.append(f"{where}/short_description.txt: brand names belong in the full description only")
    full = texts.get("full_description.txt", "")
    marker = DISCLAIMER_MARKERS[locale.split("-")[0]]
    if any(brand in full for brand in BRANDS) and marker not in full:
        errors.append(f"{where}/full_description.txt: names TV brands but lacks the non-affiliation disclaimer")
    if full and not PRIVACY_URL.search(full):
        errors.append(f"{where}/full_description.txt: the privacy policy link is missing")
    return errors


def check(root: Path = ROOT) -> list[str]:
    base = root / LISTINGS
    errors = []
    present = sorted(path.name for path in base.iterdir() if path.is_dir()) if base.is_dir() else []
    for locale in LOCALES:
        if locale not in present:
            errors.append(f"{(LISTINGS / locale).as_posix()}: missing locale")
    for name in present:
        if name not in LOCALES:
            errors.append(f"{(LISTINGS / name).as_posix()}: unknown locale (expected one of {', '.join(LOCALES)})")
            continue
        errors.extend(error.replace(base.as_posix(), LISTINGS.as_posix()) for error in check_listing(base / name, name))
    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Google Play listing checks")
    parser.add_argument("command", choices=["check"])
    parser.add_argument("--root", type=Path, default=ROOT)
    options = parser.parse_args(argv)
    errors = check(options.root.resolve())
    if errors:
        print(f"play: {len(errors)} problem(s):", file=sys.stderr)
        for error in errors:
            print(f"  - {error}", file=sys.stderr)
        return 1
    print(f"play: {len(LOCALES)} listings are valid.")
    return 0


if __name__ == "__main__":
    for _stream in (sys.stdout, sys.stderr):
        if hasattr(_stream, "reconfigure"):
            _stream.reconfigure(errors="backslashreplace")
    sys.exit(main())
