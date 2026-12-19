#!/usr/bin/env python3
"""App Store Connect API tool for the store listing and the submission (#30).

Python 3 standard library only; the token is signed with the `openssl` command. The API key lives
in GitHub secrets, so every command except `check` runs in `.github/workflows/app-store.yml`.

The workflow log is public. This tool prints store data (public once the app is live) and states,
never personal data, contact details or the App Review sign-in: for those it prints only whether
they are set. It never writes the demo account, the contact phone or anything in
`review_information/` other than the notes, the names and the support address.

Commands
  check                     validate `store/fastlane/metadata` (limits, forbidden words, links)
  audit                     print what App Store Connect holds and what is still missing
  sync [--build N] [--dry-run]
                            write the store text and settings from the repository: categories,
                            localizations, version string and build, copyright, release type,
                            age rating, content rights, price (free), availability, review notes
  screenshots DIR           replace the screenshots of every DIR/<locale>/<display type>/*.png set
  withdraw                  take the app out of App Review; the version can be edited again
  submit --build N [--dry-run]
                            send the editable version to App Review with build N attached (sync it
                            first) and with every subscription and group that is not approved yet

Environment for the API commands: KEY_ID, ISSUER_ID and ASC_KEY_PATH (the .p8 file).
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import pathlib
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

API = "https://api.appstoreconnect.apple.com"
BUNDLE_ID = "app.telemote"
ROOT = pathlib.Path(__file__).resolve().parents[2]
METADATA = ROOT / "store" / "fastlane" / "metadata"
CAPTIONS = ROOT / "store" / "screenshots" / "captions.json"
# The screenshot captions (#30): one per screen that StoreScreenshotUITests takes, in every app
# language, drawn in large type over the screenshot by tools/appstore/compose.swift.
CAPTION_LANGUAGES = ("en", "fr", "es", "tr", "ar")
CAPTION_SCREENS = ("remote", "tv-list", "pairing", "numberpad", "source", "welcome", "troubleshooting")
CAPTION_LIMIT = 34

# Owner decision 2026-12-15: release in every storefront as soon as App Review approves.
RELEASE_TYPE = "AFTER_APPROVAL"
# China mainland needs an ICP filing number, which this app does not have, so it stays unavailable.
EXCLUDED_TERRITORIES = {"CHN"}
CONTENT_RIGHTS = "DOES_NOT_USE_THIRD_PARTY_CONTENT"

# file name, character limit (None: a URL)
LOCALE_FIELDS = {
    "name": ("name.txt", 30),
    "subtitle": ("subtitle.txt", 30),
    "keywords": ("keywords.txt", 100),
    "description": ("description.txt", 4000),
    "promotional_text": ("promotional_text.txt", 170),
    "marketing_url": ("marketing_url.txt", None),
    "support_url": ("support_url.txt", None),
    "privacy_url": ("privacy_url.txt", None),
}

# No brand names in the name, subtitle or keywords (spec §12, PLAN Phase 10); the description may
# name the supported brands as plain text, with the disclaimer.
BRAND_PATTERNS = [
    r"samsung", r"\blg\b", r"roku", r"google", r"android", r"amazon", r"fire ?tv", r"\bsony\b",
    r"bravia", r"vizio", r"philips", r"panasonic", r"hisense", r"\btcl\b", r"xiaomi", r"chromecast",
    r"apple ?tv", r"tizen", r"webos", r"سامسونج", r"إل ?جي", r"روكو", r"جوجل", r"غوغل", r"أندرويد",
]
FORBIDDEN_ANYWHERE = [r"coming soon", r"\bbeta\b", r"\btestflight\b"]

# Age rating answers for a TV remote: nothing applies. Attributes App Store Connect leaves empty
# get these values; an empty attribute not listed here is reported and must be answered by hand.
AGE_RATING_NONE = {
    "alcoholTobaccoOrDrugUseOrReferences": "NONE",
    "contests": "NONE",
    "gamblingSimulated": "NONE",
    "gunsOrOtherWeapons": "NONE",
    "horrorOrFearThemes": "NONE",
    "matureOrSuggestiveThemes": "NONE",
    "medicalOrTreatmentInformation": "NONE",
    "profanityOrCrudeHumor": "NONE",
    "sexualContentGraphicAndNudity": "NONE",
    "sexualContentOrNudity": "NONE",
    "violenceCartoonOrFantasy": "NONE",
    "violenceRealistic": "NONE",
    "violenceRealisticProlongedGraphicOrSadistic": "NONE",
    "advertising": False,
    "ageAssurance": False,
    "gambling": False,
    "healthOrWellnessTopics": False,
    "lootBox": False,
    "messagingAndChat": False,
    "parentalControls": False,
    "unrestrictedWebAccess": False,
    "userGeneratedContent": False,
    "datingAndRelationships": False,
    "sharedLocation": False,
    "socialMedia": False,
    "socialMediaAgeRestricted": False,
}
# Left empty on purpose: overrides, the kids band (not made for kids) and the optional info URL.
AGE_RATING_LEAVE_EMPTY = {
    "kidsAgeBand", "ageRatingOverride", "ageRatingOverrideV2", "koreaAgeRatingOverride",
    "developerAgeRatingInfoUrl", "seventeenPlus", "gracRatingClassificationNumber",
}

# Version states in which the store text and the build can still change.
EDITABLE_VERSION_STATES = {
    "PREPARE_FOR_SUBMISSION", "DEVELOPER_REJECTED", "REJECTED", "METADATA_REJECTED", "INVALID_BINARY",
    "READY_FOR_REVIEW",
}
LIVE_INFO_STATES = {"READY_FOR_DISTRIBUTION", "READY_FOR_SALE", "REPLACED_WITH_NEW_INFO"}
# Review submissions that are with App Review now.
UNDER_REVIEW_STATES = {"WAITING_FOR_REVIEW", "IN_REVIEW", "UNRESOLVED_ISSUES"}
# A subscription's or a group's version that can go to App Review, and one that needs no review.
SUBMITTABLE_STATES = {"PREPARE_FOR_SUBMISSION", "READY_FOR_REVIEW", "REJECTED", "DEVELOPER_REJECTED"}
APPROVED_STATES = {"APPROVED", "ACCEPTED"}
# What this app puts into a review submission: the item's relationship and its resource type.
SUBMISSION_ITEM_TYPES = {
    "appStoreVersion": "appStoreVersions",
    "subscriptionGroupVersion": "subscriptionGroupVersions",
    "subscriptionVersion": "subscriptionVersions",
}


# ---------------------------------------------------------------------------------------------
# Output

SUMMARY = os.environ.get("GITHUB_STEP_SUMMARY")


def out(line: str = "") -> None:
    print(line, flush=True)
    if SUMMARY:
        with open(SUMMARY, "a", encoding="utf-8") as handle:
            handle.write(line + "\n")


def fail(message: str) -> None:
    print(f"::error::{message}" if os.environ.get("GITHUB_ACTIONS") else f"error: {message}", flush=True)
    sys.exit(1)


def warn(message: str) -> None:
    print(f"::warning::{message}" if os.environ.get("GITHUB_ACTIONS") else f"warning: {message}", flush=True)


# ---------------------------------------------------------------------------------------------
# Store metadata in the repository (fastlane deliver layout)


def read_text(path: pathlib.Path) -> str | None:
    if not path.is_file():
        return None
    text = path.read_text(encoding="utf-8")
    return text[:-1] if text.endswith("\n") else text


def load_metadata(root: pathlib.Path = METADATA) -> dict:
    """{"locales": {locale: {field: text}}, "copyright", "primary_category", "secondary_category",
    "review": {"notes", "first_name", "last_name", "email_address"}}."""
    meta = {
        "locales": {},
        "copyright": read_text(root / "copyright.txt"),
        "primary_category": read_text(root / "primary_category.txt"),
        "secondary_category": read_text(root / "secondary_category.txt"),
        "review": {
            name: read_text(root / "review_information" / f"{name}.txt")
            for name in ("notes", "first_name", "last_name", "email_address")
        },
    }
    if root.is_dir():
        for folder in sorted(root.iterdir()):
            if folder.is_dir() and re.fullmatch(r"[a-z]{2,3}(-[A-Za-z]{2,4})?", folder.name):
                meta["locales"][folder.name] = {
                    field: read_text(folder / file) for field, (file, _) in LOCALE_FIELDS.items()
                }
    return meta


def words(text: str) -> set[str]:
    return {w for w in re.split(r"[^\w]+", text.casefold()) if w}


def strip_urls(text: str) -> str:
    return re.sub(r"https?://\S+", " ", text)


def french_spacing_problems(text: str) -> list[str]:
    """French needs U+202F before ! ? ; and U+00A0 before : (CLAUDE.md, Localization)."""
    problems = []
    body = strip_urls(text)
    for index, char in enumerate(body):
        if index == 0:
            continue
        before = body[index - 1]
        if char in "!?;" and before != " ":
            problems.append(f"'{char}' needs U+202F before it: …{body[max(0, index - 20):index + 1]!r}")
        if char == ":" and before != " " and not body[index - 1].isdigit():
            problems.append(f"':' needs U+00A0 before it: …{body[max(0, index - 20):index + 1]!r}")
    return problems


def terms_url(privacy_url: str) -> str:
    return privacy_url.replace("/privacy/", "/terms/")


def check_metadata(meta: dict) -> tuple[list[str], list[str]]:
    """(errors, warnings) for the repository's store text."""
    errors: list[str] = []
    warnings: list[str] = []
    locales = meta["locales"]
    if "en-US" not in locales:
        errors.append("en-US (the primary language) is missing")
    for key in ("copyright", "primary_category"):
        if not meta.get(key):
            errors.append(f"{key}.txt is missing or empty")
    if meta.get("review", {}).get("notes") is None:
        warnings.append("review_information/notes.txt is missing")
    for locale, fields in locales.items():
        where = f"{locale}"
        for field, (file, limit) in LOCALE_FIELDS.items():
            value = fields.get(field)
            if not value or not value.strip():
                errors.append(f"{where}/{file} is missing or empty")
                continue
            if value != value.strip() and field != "description":
                errors.append(f"{where}/{file} has leading or trailing whitespace")
            if limit is not None and len(value) > limit:
                errors.append(f"{where}/{file} has {len(value)} characters (limit {limit})")
            if limit is None and not re.fullmatch(r"https://www\.telemote\.help/(?:[a-z]{2}/)?(?:[a-z-]+/)?", value):
                errors.append(f"{where}/{file} is not a telemote.help page URL: {value!r}")
            lowered = value.casefold()
            for pattern in FORBIDDEN_ANYWHERE:
                if re.search(pattern, lowered):
                    errors.append(f"{where}/{file} contains forbidden wording /{pattern}/")
            if field in ("name", "subtitle", "keywords"):
                for pattern in BRAND_PATTERNS:
                    if re.search(pattern, lowered):
                        errors.append(f"{where}/{file} contains a brand name /{pattern}/")
            if locale.startswith("fr") and field in ("name", "subtitle", "description", "promotional_text"):
                for problem in french_spacing_problems(value):
                    errors.append(f"{where}/{file}: {problem}")
            if (locale.startswith("fr") or locale == "tr") and "'" in strip_urls(value):
                errors.append(f"{where}/{file} uses ' (U+0027); use the typographic apostrophe ’")
        keywords = fields.get("keywords") or ""
        if keywords:
            items = keywords.split(",")
            if any(item != item.strip() or not item for item in items):
                errors.append(f"{where}/keywords.txt: no spaces around commas and no empty keywords")
            seen: set[str] = set()
            indexed = words((fields.get("name") or "") + " " + (fields.get("subtitle") or ""))
            for item in items:
                key = item.strip().casefold()
                if key in seen:
                    errors.append(f"{where}/keywords.txt repeats {item!r}")
                seen.add(key)
                item_words = words(item)
                if item_words and item_words <= indexed:
                    errors.append(f"{where}/keywords.txt: {item!r} is already in the name or subtitle")
                elif item_words & indexed:
                    warnings.append(f"{where}/keywords.txt: {item!r} repeats a word of the name or subtitle")
            if len(keywords.encode("utf-8")) > 100:
                warnings.append(f"{where}/keywords.txt is {len(keywords.encode('utf-8'))} bytes in UTF-8 (100 characters is the documented limit)")
        description = fields.get("description") or ""
        privacy = fields.get("privacy_url") or ""
        if description and privacy:
            if privacy not in description:
                errors.append(f"{where}/description.txt must link the Privacy Policy {privacy}")
            if terms_url(privacy) not in description:
                errors.append(f"{where}/description.txt must link the Terms of Use {terms_url(privacy)}")
    return errors, warnings


def check_captions(path: pathlib.Path = CAPTIONS) -> list[str]:
    """Errors in the screenshot captions: every language and screen, short, no brand, no "!"."""
    if not path.exists():
        return [f"{path.relative_to(ROOT)} is missing"]
    try:
        captions = json.loads(path.read_text(encoding="utf-8"))
    except ValueError as error:
        return [f"{path.relative_to(ROOT)}: {error}"]
    errors = []
    for language in CAPTION_LANGUAGES:
        texts = captions.get(language) or {}
        for screen in CAPTION_SCREENS:
            text = texts.get(screen)
            where = f"captions {language}/{screen}"
            if not isinstance(text, str) or not text.strip():
                errors.append(f"{where}: missing")
                continue
            if len(text) > CAPTION_LIMIT:
                errors.append(f"{where}: {len(text)} characters, the limit is {CAPTION_LIMIT}")
            if "!" in text:
                errors.append(f"{where}: no exclamation marks")
            if any(re.search(pattern, text, re.IGNORECASE) for pattern in BRAND_PATTERNS):
                errors.append(f"{where}: no brand names")
            if language == "fr":
                errors.extend(f"{where}: {problem}" for problem in french_spacing_problems(text))
    return errors


def cmd_check(_args) -> None:
    meta = load_metadata()
    if not meta["locales"]:
        fail(f"no store text in {METADATA.relative_to(ROOT)}")
    errors, warnings = check_metadata(meta)
    errors += check_captions()
    for message in warnings:
        warn(message)
    for message in errors:
        print(f"::error::{message}" if os.environ.get("GITHUB_ACTIONS") else f"error: {message}")
    out(f"Store text: {len(meta['locales'])} locales, {len(errors)} errors, {len(warnings)} warnings")
    if errors:
        sys.exit(1)


# ---------------------------------------------------------------------------------------------
# API client


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def der_to_raw(der: bytes) -> bytes:
    """An ECDSA DER signature (SEQUENCE of INTEGER r, s) as JWS needs it: 32-byte r || s."""
    if len(der) < 8 or der[0] != 0x30:
        raise ValueError("not a DER ECDSA signature")
    index = 2 + (der[1] & 0x7F if der[1] & 0x80 else 0)
    raw = b""
    for _ in range(2):
        if der[index] != 0x02:
            raise ValueError("expected an INTEGER in the signature")
        length = der[index + 1]
        value = der[index + 2:index + 2 + length].lstrip(b"\0")
        if len(value) > 32:
            raise ValueError("signature integer longer than 32 bytes")
        raw += value.rjust(32, b"\0")
        index += 2 + length
    return raw


def make_token(key_id: str, issuer_id: str, key_path: str, now: int | None = None) -> str:
    """An ES256 token as Apple describes in "Generating tokens for API requests" (19 minutes)."""
    now = int(time.time()) if now is None else now
    header = b64url(json.dumps({"alg": "ES256", "kid": key_id, "typ": "JWT"}, separators=(",", ":")).encode())
    claims = {"iss": issuer_id, "iat": now, "exp": now + 1140, "aud": "appstoreconnect-v1"}
    body = b64url(json.dumps(claims, separators=(",", ":")).encode())
    signing_input = f"{header}.{body}".encode()
    der = subprocess.run(
        ["openssl", "dgst", "-sha256", "-sign", key_path], input=signing_input, capture_output=True, check=True
    ).stdout
    return f"{header}.{body}.{b64url(der_to_raw(der))}"


class ApiError(Exception):
    def __init__(self, method: str, path: str, status: int, body: str):
        self.status = status
        try:
            errors = json.loads(body).get("errors", [])
            detail = "; ".join(
                " ".join(
                    part for part in (
                        str(e.get("code", "")), str(e.get("title", "")), str(e.get("detail", "")),
                        json.dumps(e.get("source")) if e.get("source") else "",
                    ) if part
                )
                for e in errors
            )
        except ValueError:
            detail = body[:400]
        super().__init__(f"{method} {path.replace(API, '')} -> HTTP {status}: {detail}")


class Client:
    def __init__(self, key_id: str, issuer_id: str, key_path: str):
        self.key_id, self.issuer_id, self.key_path = key_id, issuer_id, key_path
        self._token = ""
        self._made = 0.0

    def token(self) -> str:
        if not self._token or time.time() - self._made > 900:
            self._token = make_token(self.key_id, self.issuer_id, self.key_path)
            self._made = time.time()
            if os.environ.get("GITHUB_ACTIONS"):
                print(f"::add-mask::{self._token}", flush=True)
        return self._token

    def call(self, method: str, path: str, body=None, params: dict | None = None, ok404: bool = False):
        url = path if path.startswith("https://") else API + path
        if params:
            url += ("&" if "?" in url else "?") + urllib.parse.urlencode(params, safe="[],")
        data = None if body is None else json.dumps(body).encode("utf-8")
        for attempt in range(5):
            headers = {"Authorization": f"Bearer {self.token()}"}
            if data is not None:
                headers["Content-Type"] = "application/json"
            request = urllib.request.Request(url, data=data, method=method, headers=headers)
            try:
                with urllib.request.urlopen(request, timeout=120) as response:
                    raw = response.read()
                    return json.loads(raw) if raw else {}
            except urllib.error.HTTPError as error:
                raw = error.read().decode("utf-8", "replace")
                if error.code == 404 and ok404:
                    return None
                if error.code in (429, 500, 502, 503, 504) and attempt < 4:
                    time.sleep(3 * 2 ** attempt)
                    continue
                raise ApiError(method, url, error.code, raw) from None
            except urllib.error.URLError:
                if attempt < 4:
                    time.sleep(3 * 2 ** attempt)
                    continue
                raise
        raise RuntimeError("unreachable")

    def get(self, path: str, ok404: bool = False, **params):
        return self.call("GET", path, params=params or None, ok404=ok404)

    def get_all(self, path: str, **params) -> tuple[list, list]:
        params.setdefault("limit", 200)
        document = self.call("GET", path, params=params) or {}
        data = list(document.get("data") or [])
        included = list(document.get("included") or [])
        next_url = (document.get("links") or {}).get("next")
        while next_url:
            document = self.call("GET", next_url) or {}
            data += document.get("data") or []
            included += document.get("included") or []
            next_url = (document.get("links") or {}).get("next")
        return data, included


def client_from_env() -> Client:
    key_id, issuer_id, key_path = os.environ.get("KEY_ID"), os.environ.get("ISSUER_ID"), os.environ.get("ASC_KEY_PATH")
    if not key_id or not issuer_id or not key_path or not os.path.isfile(key_path):
        fail("KEY_ID, ISSUER_ID and ASC_KEY_PATH (the .p8 file) must be set")
    return Client(key_id, issuer_id, key_path)


# ---------------------------------------------------------------------------------------------
# Lookups


def find_app(c: Client) -> dict:
    data, _ = c.get_all("/v1/apps", **{"filter[bundleId]": BUNDLE_ID})
    apps = [a for a in data if a["attributes"].get("bundleId") == BUNDLE_ID]
    if len(apps) != 1:
        fail(f"expected one app with bundle id {BUNDLE_ID}, found {len(apps)}")
    return apps[0]


def state_of(attributes: dict) -> str:
    return attributes.get("appVersionState") or attributes.get("state") or attributes.get("appStoreState") or "?"


def editable_app_info(c: Client, app_id: str) -> dict:
    infos, _ = c.get_all(f"/v1/apps/{app_id}/appInfos")
    for info in infos:
        if state_of(info["attributes"]) not in LIVE_INFO_STATES:
            return info
    return infos[0]


def app_versions(c: Client, app_id: str) -> list:
    versions, _ = c.get_all(f"/v1/apps/{app_id}/appStoreVersions", **{"filter[platform]": "IOS"})
    return versions


def editable_version(c: Client, app_id: str) -> dict | None:
    for version in app_versions(c, app_id):
        if state_of(version["attributes"]) in EDITABLE_VERSION_STATES:
            return version
    return None


def related_one(c: Client, path: str) -> dict | None:
    document = c.get(path, ok404=True)
    return (document or {}).get("data")


def manual_prices(c: Client, app_id: str) -> tuple[list, list]:
    """The app's manual prices with their price points; ([], []) while no price is set."""
    document = c.get(f"/v1/appPriceSchedules/{app_id}/manualPrices", ok404=True, include="appPricePoint,territory", limit=200)
    if not document:
        return [], []
    return list(document.get("data") or []), list(document.get("included") or [])


def review_submissions(c: Client, app_id: str, states: set[str]) -> list:
    submissions, _ = c.get_all("/v1/reviewSubmissions", **{
        "filter[app]": app_id, "filter[platform]": "IOS", "filter[state]": ",".join(sorted(states))})
    return submissions


def submission_items(c: Client, submission_id: str) -> list[tuple[str, str, str]]:
    """(relationship, resource id, state) of every item; an item of another kind is ("other", its id, state)."""
    items, _ = c.get_all(f"/v1/reviewSubmissions/{submission_id}/items", include=",".join(SUBMISSION_ITEM_TYPES))
    found = []
    for item in items:
        state = (item.get("attributes") or {}).get("state", "?")
        related = [(name, (item.get("relationships", {}).get(name) or {}).get("data")) for name in SUBMISSION_ITEM_TYPES]
        known = [(name, data["id"], state) for name, data in related if data]
        found += known or [("other", item["id"], state)]
    return found


def find_build(c: Client, app_id: str, number: str) -> dict:
    builds, included = c.get_all(
        "/v1/builds", **{"filter[app]": app_id, "filter[version]": number, "include": "preReleaseVersion"}
    )
    if len(builds) != 1:
        fail(f"expected one build {number}, found {len(builds)}")
    build = builds[0]
    pre = (build["relationships"].get("preReleaseVersion") or {}).get("data") or {}
    version = next((i["attributes"]["version"] for i in included if i["id"] == pre.get("id")), None)
    build["marketingVersion"] = version
    return build


# ---------------------------------------------------------------------------------------------
# audit


def yes(value) -> str:
    return "set" if value not in (None, "", []) else "MISSING"


def cmd_audit(args) -> None:
    c = client_from_env()
    failures = []
    for section in (audit_app, audit_versions, audit_price_and_availability, audit_subscriptions, audit_builds_and_submissions):
        try:
            section(c, find_app(c))
        except ApiError as error:
            failures.append(f"{section.__name__}: {error}")
            out(f"\n**{section.__name__} stopped:** {error}")
    out("\n## Not in the API (check in App Store Connect)")
    out("- App Privacy answers, the EU trader status (Digital Services Act), agreements, tax and banking")
    for failure in failures:
        print(f"::error::{failure}")
    if failures:
        sys.exit(1)


def audit_app(c: Client, app: dict) -> None:
    app_id, a = app["id"], app["attributes"]
    out(f"# App Store Connect audit: {a.get('name')} ({a.get('bundleId')}), Apple ID {app_id}")
    out(f"- primary locale: {a.get('primaryLocale')}")
    out(f"- content rights declaration: {a.get('contentRightsDeclaration') or 'MISSING'}")
    out(f"- made for kids: {a.get('isOrEverWasMadeForKids')}")
    out(f"- App Store server notifications URL (production): {yes(a.get('subscriptionStatusUrl'))}")
    eula = related_one(c, f"/v1/apps/{app_id}/endUserLicenseAgreement")
    out(f"- license agreement: {'custom' if eula else 'standard Apple EULA'}")

    info = editable_app_info(c, app_id)
    ia = info["attributes"]
    out(f"\n## App information ({state_of(ia)})")
    out(f"- age rating: {ia.get('appStoreAgeRating') or 'not computed yet'}")
    detailed = c.get(f"/v1/appInfos/{info['id']}", include="primaryCategory,secondaryCategory")
    rel = detailed["data"].get("relationships", {})
    primary = ((rel.get("primaryCategory") or {}).get("data") or {}).get("id")
    secondary = ((rel.get("secondaryCategory") or {}).get("data") or {}).get("id")
    out(f"- categories: primary {primary or 'MISSING'}, secondary {secondary or 'none'}")
    localizations, _ = c.get_all(f"/v1/appInfos/{info['id']}/appInfoLocalizations")
    for loc in sorted(localizations, key=lambda x: x["attributes"]["locale"]):
        la = loc["attributes"]
        out(f"- {la['locale']}: name {la.get('name')!r}, subtitle {la.get('subtitle')!r}, "
            f"privacy policy {la.get('privacyPolicyUrl') or 'MISSING'}")
    declaration = related_one(c, f"/v1/appInfos/{info['id']}/ageRatingDeclaration")
    if declaration:
        unanswered = sorted(k for k, v in declaration["attributes"].items() if v is None and k not in AGE_RATING_LEAVE_EMPTY)
        answered = {k: v for k, v in declaration["attributes"].items() if v is not None}
        out(f"- age rating answers: {len(answered)} answered, unanswered: {', '.join(unanswered) or 'none'}")
        out(f"  answers: {json.dumps(answered, sort_keys=True)}")
    else:
        out("- age rating declaration: MISSING")


def audit_versions(c: Client, app: dict) -> None:
    app_id = app["id"]
    out("\n## Versions")
    for version in app_versions(c, app_id):
        va = version["attributes"]
        out(f"- {va.get('versionString')}: {state_of(va)}, release {va.get('releaseType')}, "
            f"copyright {va.get('copyright')!r}, created {va.get('createdDate')}")
        build = related_one(c, f"/v1/appStoreVersions/{version['id']}/build")
        out(f"  build: {build['attributes'].get('version') if build else 'none'}")
    version = editable_version(c, app_id)
    if version:
        vid, va = version["id"], version["attributes"]
        out(f"\n## Editable version {va.get('versionString')} ({state_of(va)})")
        build = related_one(c, f"/v1/appStoreVersions/{vid}/build")
        if build:
            ba = build["attributes"]
            out(f"- build: {ba.get('version')} ({ba.get('processingState')}), non-exempt encryption: {ba.get('usesNonExemptEncryption')}")
        else:
            out("- build: MISSING")
        vlocs, _ = c.get_all(f"/v1/appStoreVersions/{vid}/appStoreVersionLocalizations")
        for loc in sorted(vlocs, key=lambda x: x["attributes"]["locale"]):
            la = loc["attributes"]
            sets, shots = c.get_all(f"/v1/appStoreVersionLocalizations/{loc['id']}/appScreenshotSets", include="appScreenshots")
            counts = ", ".join(
                f"{s['attributes']['screenshotDisplayType']} {len((s.get('relationships', {}).get('appScreenshots') or {}).get('data') or [])}"
                for s in sets
            ) or "none"
            out(f"- {la['locale']}: description {len(la.get('description') or '')} chars, keywords {la.get('keywords')!r}, "
                f"promotional text {len(la.get('promotionalText') or '')} chars, support {la.get('supportUrl') or 'MISSING'}, "
                f"marketing {la.get('marketingUrl') or 'none'}; screenshots: {counts}")
        review = related_one(c, f"/v1/appStoreVersions/{vid}/appStoreReviewDetail")
        if review:
            ra = review["attributes"]
            out(f"- App Review: contact first name {yes(ra.get('contactFirstName'))}, last name {yes(ra.get('contactLastName'))}, "
                f"phone {yes(ra.get('contactPhone'))}, email {yes(ra.get('contactEmail'))}; sign-in required "
                f"{ra.get('demoAccountRequired')}, demo user {yes(ra.get('demoAccountName'))}, demo password "
                f"{yes(ra.get('demoAccountPassword'))}; notes {len(ra.get('notes') or '')} chars; attachments not checked")
        else:
            out("- App Review information: MISSING")
    else:
        out("\nNo editable version (nothing in Prepare for Submission or rejected).")


def audit_price_and_availability(c: Client, app: dict) -> None:
    app_id = app["id"]
    out("\n## Price and availability")
    prices, included = manual_prices(c, app_id)
    if prices:
        points = {i["id"]: i["attributes"] for i in included if i["type"] == "appPricePoints"}
        shown = []
        for price in prices:
            point = ((price.get("relationships", {}).get("appPricePoint") or {}).get("data") or {}).get("id")
            territory = ((price.get("relationships", {}).get("territory") or {}).get("data") or {}).get("id")
            shown.append(f"{territory}: {points.get(point, {}).get('customerPrice', '?')}")
        out(f"- price schedule: {', '.join(shown)}")
    else:
        out("- price schedule: MISSING (no price set)")
    availability = related_one(c, f"/v1/apps/{app_id}/appAvailabilityV2")
    if availability:
        territories, _ = c.get_all(f"/v2/appAvailabilities/{availability['id']}/territoryAvailabilities", include="territory")
        available = [t for t in territories if t["attributes"].get("available")]
        missing = sorted(((t.get("relationships", {}).get("territory") or {}).get("data") or {}).get("id", "?")
                         for t in territories if not t["attributes"].get("available"))
        statuses = sorted({s for t in territories for s in (t["attributes"].get("contentStatuses") or []) if s != "AVAILABLE"})
        out(f"- availability: {len(available)} of {len(territories)} territories, new territories automatically: "
            f"{availability['attributes'].get('availableInNewTerritories')}; not available: {', '.join(missing) or 'none'}; "
            f"other content statuses: {', '.join(statuses) or 'none'}")
    else:
        out("- availability: MISSING")


def version_states(c: Client, path: str) -> str:
    try:
        return ", ".join(v["attributes"].get("state", "?") for v in c.get_all(path)[0]) or "none"
    except ApiError as error:
        return f"not readable ({error.status})"


def audit_subscriptions(c: Client, app: dict) -> None:
    app_id = app["id"]
    out("\n## Subscriptions")
    groups, included = c.get_all(f"/v1/apps/{app_id}/subscriptionGroups", include="subscriptions,subscriptionGroupLocalizations")
    by_id = {(i["type"], i["id"]): i for i in included}
    for group in groups:
        rel = group.get("relationships", {})
        glocs = [by_id.get(("subscriptionGroupLocalizations", d["id"])) for d in (rel.get("subscriptionGroupLocalizations") or {}).get("data") or []]
        out(f"- group {group['attributes'].get('referenceName')!r}: localizations "
            + (", ".join(f"{g['attributes']['locale']} {g['attributes'].get('name')!r} ({g['attributes'].get('state')})" for g in glocs if g) or "MISSING"))
        out("  versions: " + version_states(c, f"/v1/subscriptionGroups/{group['id']}/versions"))
        for ref in (rel.get("subscriptions") or {}).get("data") or []:
            sub = c.get(f"/v1/subscriptions/{ref['id']}")["data"]
            sa = sub["attributes"]
            out(f"  - {sa.get('productId')} {sa.get('name')!r}: {sa.get('state')}, period {sa.get('subscriptionPeriod')}, "
                f"family sharing {sa.get('familySharable')}, review note {yes(sa.get('reviewNote'))}")
            slocs, _ = c.get_all(f"/v1/subscriptions/{sub['id']}/subscriptionLocalizations")
            out("    localizations: " + (", ".join(
                f"{s['attributes']['locale']} {s['attributes'].get('name')!r} ({s['attributes'].get('state')})" for s in slocs) or "MISSING"))
            shot = related_one(c, f"/v1/subscriptions/{sub['id']}/appStoreReviewScreenshot")
            out(f"    review screenshot: {((shot or {}).get('attributes', {}).get('assetDeliveryState') or {}).get('state') if shot else 'MISSING'}")
            prices, _ = c.get_all(f"/v1/subscriptions/{sub['id']}/prices")
            out(f"    prices: {len(prices)} territories")
            savail = related_one(c, f"/v1/subscriptions/{sub['id']}/subscriptionAvailability")
            if savail:
                sterr, _ = c.get_all(f"/v1/subscriptionAvailabilities/{savail['id']}/availableTerritories")
                out(f"    availability: {len(sterr)} territories, new territories automatically: "
                    f"{savail['attributes'].get('availableInNewTerritories')}")
            else:
                out("    availability: MISSING")
            offers, _ = c.get_all(f"/v1/subscriptions/{sub['id']}/introductoryOffers")
            out(f"    introductory offers: {len(offers)}")
            out("    versions: " + version_states(c, f"/v1/subscriptions/{sub['id']}/versions"))


def audit_builds_and_submissions(c: Client, app: dict) -> None:
    app_id = app["id"]
    out("\n## Newest builds")
    builds, included = c.get_all("/v1/builds", **{"filter[app]": app_id, "sort": "-uploadedDate", "limit": 3, "include": "preReleaseVersion"})
    versions = {i["id"]: i["attributes"].get("version") for i in included if i["type"] == "preReleaseVersions"}
    for build in builds[:3]:
        ba = build["attributes"]
        pre = ((build.get("relationships", {}).get("preReleaseVersion") or {}).get("data") or {}).get("id")
        out(f"- {versions.get(pre, '?')} ({ba.get('version')}): {ba.get('processingState')}, expired {ba.get('expired')}, "
            f"non-exempt encryption {ba.get('usesNonExemptEncryption')}")

    out("\n## Review submissions")
    try:
        submissions, _ = c.get_all("/v1/reviewSubmissions", **{"filter[app]": app_id})
        for submission in submissions:
            sa = submission["attributes"]
            out(f"- {submission['id']}: {sa.get('state')}, platform {sa.get('platform')}, submitted {sa.get('submittedDate')}")
            for name, _, state in submission_items(c, submission["id"]):
                out(f"  - {name}: {state}")
        if not submissions:
            out("- none")
    except ApiError as error:
        out(f"- not readable: {error}")


# ---------------------------------------------------------------------------------------------
# sync


class Writer:
    def __init__(self, c: Client, dry_run: bool):
        self.c, self.dry_run, self.changes = c, dry_run, 0

    def __call__(self, method: str, path: str, body: dict, what: str):
        self.changes += 1
        out(f"- {what}" + (" (dry run, not written)" if self.dry_run else ""))
        if self.dry_run:
            return None
        return self.c.call(method, path, body=body)


def differs(current: dict, wanted: dict) -> dict:
    return {k: v for k, v in wanted.items() if (current.get(k) or None) != (v or None)}


def cmd_sync(args) -> None:
    meta = load_metadata()
    errors, warnings = check_metadata(meta)
    for message in warnings:
        warn(message)
    if errors:
        for message in errors:
            print(f"::error::{message}")
        fail("the store text has errors: run `python3 tools/appstore/asc.py check`")
    c = client_from_env()
    write = Writer(c, args.dry_run)
    # What could not be written; the sync goes on and fails at the end.
    problems: list[str] = []
    app = find_app(c)
    app_id = app["id"]
    out(f"# Sync to App Store Connect ({'dry run' if args.dry_run else 'writing'})")

    if app["attributes"].get("contentRightsDeclaration") != CONTENT_RIGHTS:
        write("PATCH", f"/v1/apps/{app_id}", {"data": {"type": "apps", "id": app_id, "attributes": {"contentRightsDeclaration": CONTENT_RIGHTS}}},
              f"content rights: {CONTENT_RIGHTS}")

    # App information: categories and localized name, subtitle, privacy policy.
    info = editable_app_info(c, app_id)
    detailed = c.get(f"/v1/appInfos/{info['id']}", include="primaryCategory,secondaryCategory")
    rel = detailed["data"].get("relationships", {})
    current = {
        "primaryCategory": ((rel.get("primaryCategory") or {}).get("data") or {}).get("id"),
        "secondaryCategory": ((rel.get("secondaryCategory") or {}).get("data") or {}).get("id"),
    }
    wanted = {"primaryCategory": meta["primary_category"], "secondaryCategory": meta["secondary_category"]}
    change = {k: v for k, v in wanted.items() if v and current.get(k) != v}
    if change:
        write("PATCH", f"/v1/appInfos/{info['id']}", {"data": {"type": "appInfos", "id": info["id"], "relationships": {
            k: {"data": {"type": "appCategories", "id": v}} for k, v in change.items()}}},
            "categories: " + ", ".join(f"{k} {v}" for k, v in change.items()))
    existing = {l["attributes"]["locale"]: l for l in c.get_all(f"/v1/appInfos/{info['id']}/appInfoLocalizations")[0]}
    for locale, fields in meta["locales"].items():
        attributes = {"name": fields["name"], "subtitle": fields["subtitle"], "privacyPolicyUrl": fields["privacy_url"]}
        if locale in existing:
            change = differs(existing[locale]["attributes"], attributes)
            if change:
                write("PATCH", f"/v1/appInfoLocalizations/{existing[locale]['id']}",
                      {"data": {"type": "appInfoLocalizations", "id": existing[locale]["id"], "attributes": change}},
                      f"{locale}: app information {', '.join(change)}")
        else:
            write("POST", "/v1/appInfoLocalizations", {"data": {"type": "appInfoLocalizations", "attributes": {"locale": locale, **attributes},
                  "relationships": {"appInfo": {"data": {"type": "appInfos", "id": info["id"]}}}}}, f"{locale}: new app information localization")
    for locale in sorted(set(existing) - set(meta["locales"])):
        warn(f"{locale} is in App Store Connect but not in the repository: left as is")

    # Age rating: every unanswered question that has a "none" answer, in one request (App Store
    # Connect refuses a declaration that leaves a required question out). A refusal is reported
    # and the sync goes on: the questionnaire can then be answered in App Store Connect.
    declaration = related_one(c, f"/v1/appInfos/{info['id']}/ageRatingDeclaration")
    if declaration:
        attributes = declaration["attributes"]
        answers = {k: AGE_RATING_NONE[k] for k, v in attributes.items() if v is None and k in AGE_RATING_NONE}
        unknown = sorted(k for k, v in attributes.items() if v is None and k not in AGE_RATING_NONE and k not in AGE_RATING_LEAVE_EMPTY)
        if answers:
            try:
                write("PATCH", f"/v1/ageRatingDeclarations/{declaration['id']}",
                      {"data": {"type": "ageRatingDeclarations", "id": declaration["id"], "attributes": answers}},
                      f"age rating: {len(answers)} questions answered with none/no")
            except ApiError as error:
                problems.append(f"age rating refused: {error}")
        for name in unknown:
            warn(f"age rating question {name} is unanswered and has no default here: answer it in App Store Connect")

    # The version: string and build, copyright, release type, localizations, App Review notes.
    version = editable_version(c, app_id)
    if not version:
        fail("no editable App Store version (Prepare for Submission)")
    vid, va = version["id"], version["attributes"]
    attributes = {"copyright": meta["copyright"], "releaseType": RELEASE_TYPE}
    if args.build:
        build = find_build(c, app_id, args.build)
        if build["attributes"].get("processingState") != "VALID":
            fail(f"build {args.build} is {build['attributes'].get('processingState')}, not VALID")
        if build.get("marketingVersion"):
            attributes["versionString"] = build["marketingVersion"]
    change = differs(va, attributes)
    if change:
        write("PATCH", f"/v1/appStoreVersions/{vid}", {"data": {"type": "appStoreVersions", "id": vid, "attributes": change}},
              "version: " + ", ".join(f"{k} {v!r}" for k, v in change.items()))
    if args.build:
        attached = related_one(c, f"/v1/appStoreVersions/{vid}/build")
        if not attached or attached["id"] != build["id"]:
            write("PATCH", f"/v1/appStoreVersions/{vid}/relationships/build", {"data": {"type": "builds", "id": build["id"]}},
                  f"build {args.build} ({build.get('marketingVersion')}) attached")
    existing = {l["attributes"]["locale"]: l for l in c.get_all(f"/v1/appStoreVersions/{vid}/appStoreVersionLocalizations")[0]}
    for locale, fields in meta["locales"].items():
        attributes = {
            "description": fields["description"], "keywords": fields["keywords"], "promotionalText": fields["promotional_text"],
            "marketingUrl": fields["marketing_url"], "supportUrl": fields["support_url"],
        }
        if locale in existing:
            change = differs(existing[locale]["attributes"], attributes)
            if change:
                write("PATCH", f"/v1/appStoreVersionLocalizations/{existing[locale]['id']}",
                      {"data": {"type": "appStoreVersionLocalizations", "id": existing[locale]["id"], "attributes": change}},
                      f"{locale}: version {', '.join(change)}")
        else:
            write("POST", "/v1/appStoreVersionLocalizations", {"data": {"type": "appStoreVersionLocalizations",
                  "attributes": {"locale": locale, **attributes},
                  "relationships": {"appStoreVersion": {"data": {"type": "appStoreVersions", "id": vid}}}}},
                  f"{locale}: new version localization")
    review = related_one(c, f"/v1/appStoreVersions/{vid}/appStoreReviewDetail")
    current = (review or {}).get("attributes", {})
    wanted = {"notes": meta["review"]["notes"]}
    # Contact names and address only where App Store Connect has none: never overwrite the owner's.
    for field, key in (("contactFirstName", "first_name"), ("contactLastName", "last_name"), ("contactEmail", "email_address")):
        if not current.get(field) and meta["review"].get(key):
            wanted[field] = meta["review"][key]
    if current.get("demoAccountRequired") is None:
        wanted["demoAccountRequired"] = True
    change = differs(current, {k: v for k, v in wanted.items() if v is not None})
    if change:
        if review:
            write("PATCH", f"/v1/appStoreReviewDetails/{review['id']}",
                  {"data": {"type": "appStoreReviewDetails", "id": review["id"], "attributes": change}},
                  f"App Review information: {', '.join(change)}")
        else:
            # App Store Connect creates it only with the contact phone, which is the owner's to enter.
            problems.append("App Review information does not exist yet: enter the contact phone and the sign-in in "
                            "App Store Connect, then sync again for the notes")

    # Price: the app is free (the subscription is the purchase).
    if not manual_prices(c, app_id)[0]:
        points, _ = c.get_all(f"/v1/apps/{app_id}/appPricePoints", **{"filter[territory]": "USA"})
        free = next((p for p in points if float(p["attributes"].get("customerPrice") or "nan") == 0.0), None)
        if not free:
            fail("no free price point for the USA")
        write("POST", "/v1/appPriceSchedules", {
            "data": {"type": "appPriceSchedules", "relationships": {
                "app": {"data": {"type": "apps", "id": app_id}},
                "baseTerritory": {"data": {"type": "territories", "id": "USA"}},
                "manualPrices": {"data": [{"type": "appPrices", "id": "${free}"}]}}},
            "included": [{"type": "appPrices", "id": "${free}", "attributes": {"startDate": None},
                          "relationships": {"appPricePoint": {"data": {"type": "appPricePoints", "id": free["id"]}}}}],
        }, "price: free (base territory USA)")

    # Availability: every territory except the excluded ones.
    availability = related_one(c, f"/v1/apps/{app_id}/appAvailabilityV2")
    if availability:
        territories, _ = c.get_all(f"/v2/appAvailabilities/{availability['id']}/territoryAvailabilities", include="territory")
        for item in territories:
            code = ((item.get("relationships", {}).get("territory") or {}).get("data") or {}).get("id")
            want = code not in EXCLUDED_TERRITORIES
            if bool(item["attributes"].get("available")) != want:
                write("PATCH", f"/v1/territoryAvailabilities/{item['id']}",
                      {"data": {"type": "territoryAvailabilities", "id": item["id"], "attributes": {"available": want}}},
                      f"availability: {code} {'on' if want else 'off'}")
    else:
        # Every territory is listed (App Store Connect refuses one that is left out), the excluded
        # ones as unavailable.
        territories, _ = c.get_all("/v1/territories")
        codes = sorted(t["id"] for t in territories)
        available = [code for code in codes if code not in EXCLUDED_TERRITORIES]
        write("POST", "/v2/appAvailabilities", {
            "data": {"type": "appAvailabilities", "attributes": {"availableInNewTerritories": True}, "relationships": {
                "app": {"data": {"type": "apps", "id": app_id}},
                "territoryAvailabilities": {"data": [{"type": "territoryAvailabilities", "id": f"${{{code}}}"} for code in codes]}}},
            "included": [{"type": "territoryAvailabilities", "id": f"${{{code}}}",
                          "attributes": {"available": code not in EXCLUDED_TERRITORIES},
                          "relationships": {"territory": {"data": {"type": "territories", "id": code}}}} for code in codes],
        }, f"availability: {len(available)} of {len(codes)} territories, all but {', '.join(sorted(EXCLUDED_TERRITORIES))}")

    out(f"\n{write.changes} change(s){' planned' if args.dry_run else ' written'}.")
    for problem in problems:
        print(f"::error::{problem}")
    if problems:
        sys.exit(1)


# ---------------------------------------------------------------------------------------------
# withdraw and submit


def wait_for(check, seconds: int = 600, pause: int = 10):
    """The first true value `check` returns; None after `seconds`."""
    deadline = time.time() + seconds
    while True:
        value = check()
        if value:
            return value
        if time.time() >= deadline:
            return None
        time.sleep(pause)


def cmd_withdraw(_args) -> None:
    c = client_from_env()
    app_id = find_app(c)["id"]
    out("# Withdraw from App Review")
    submissions = review_submissions(c, app_id, UNDER_REVIEW_STATES)
    if not submissions:
        fail("nothing is waiting for review or in review")
    for submission in submissions:
        items = ", ".join(f"{name} {state}" for name, _, state in submission_items(c, submission["id"]))
        out(f"- {submission['id']}: {submission['attributes'].get('state')} with {items or 'no items'}")
        c.call("PATCH", f"/v1/reviewSubmissions/{submission['id']}", body={"data": {
            "type": "reviewSubmissions", "id": submission["id"], "attributes": {"canceled": True}}})
        out("  canceled")
    version = wait_for(lambda: editable_version(c, app_id))
    if not version:
        fail("the submission is canceled, but no version can be edited after 10 minutes")
    out(f"- version {version['attributes'].get('versionString')}: {state_of(version['attributes'])}")


def items_to_review(c: Client, relationship: str, path: str, label: str) -> list[tuple[str, str, str]]:
    """(relationship, id, label) of a subscription's or a group's version that still needs App Review."""
    versions, _ = c.get_all(path)
    states = [v["attributes"].get("state", "?") for v in versions]
    ready = [(relationship, v["id"], f"{label}: {state}") for v, state in zip(versions, states) if state in SUBMITTABLE_STATES]
    if not ready and not APPROVED_STATES & set(states):
        fail(f"{label} is not approved and has nothing to submit ({', '.join(states) or 'no version'})")
    return ready


def cmd_submit(args) -> None:
    c = client_from_env()
    app_id = find_app(c)["id"]
    out(f"# Submit for App Review ({'dry run' if args.dry_run else 'writing'})")
    version = editable_version(c, app_id)
    if not version:
        fail("no editable App Store version: nothing to submit")
    name = version["attributes"].get("versionString")
    build = (related_one(c, f"/v1/appStoreVersions/{version['id']}/build") or {}).get("attributes", {})
    if build.get("version") != args.build:
        fail(f"version {name} has build {build.get('version') or 'none'}, not {args.build}: sync with --build first")
    if build.get("processingState") != "VALID":
        fail(f"build {args.build} is {build.get('processingState')}, not VALID")

    # The first subscription of an app goes to review together with its group and an app version.
    wanted = [("appStoreVersion", version["id"], f"iOS {name} ({args.build}): {state_of(version['attributes'])}")]
    groups, included = c.get_all(f"/v1/apps/{app_id}/subscriptionGroups", include="subscriptions")
    products = {i["id"]: i["attributes"].get("productId") for i in included if i["type"] == "subscriptions"}
    for group in groups:
        wanted += items_to_review(c, "subscriptionGroupVersion", f"/v1/subscriptionGroups/{group['id']}/versions",
                                  f"group {group['attributes'].get('referenceName')!r}")
        for ref in (group.get("relationships", {}).get("subscriptions") or {}).get("data") or []:
            wanted += items_to_review(c, "subscriptionVersion", f"/v1/subscriptions/{ref['id']}/versions",
                                      f"subscription {products.get(ref['id'])}")

    drafts = review_submissions(c, app_id, {"READY_FOR_REVIEW"})
    inside = {(kind, item_id) for kind, item_id, _ in submission_items(c, drafts[0]["id"])} if drafts else set()
    unexpected = inside - {(kind, item_id) for kind, item_id, _ in wanted}
    if unexpected:
        fail("the draft submission holds something else, remove it in App Store Connect: "
             + ", ".join(sorted(kind for kind, _ in unexpected)))
    for kind, item_id, label in wanted:
        out(f"- {label}" + (", already in the draft" if (kind, item_id) in inside else ""))
    if args.dry_run:
        out("Nothing was sent.")
        return

    if drafts:
        submission_id = drafts[0]["id"]
    else:
        submission_id = c.call("POST", "/v1/reviewSubmissions", body={"data": {
            "type": "reviewSubmissions", "attributes": {"platform": "IOS"},
            "relationships": {"app": {"data": {"type": "apps", "id": app_id}}}}})["data"]["id"]
    for kind, item_id, label in wanted:
        if (kind, item_id) not in inside:
            c.call("POST", "/v1/reviewSubmissionItems", body={"data": {"type": "reviewSubmissionItems", "relationships": {
                "reviewSubmission": {"data": {"type": "reviewSubmissions", "id": submission_id}},
                kind: {"data": {"type": SUBMISSION_ITEM_TYPES[kind], "id": item_id}}}}})
    inside = {(kind, item_id) for kind, item_id, _ in submission_items(c, submission_id)}
    missing = [label for kind, item_id, label in wanted if (kind, item_id) not in inside]
    if missing:
        fail(f"not submitted, the submission lacks: {', '.join(missing)}")
    c.call("PATCH", f"/v1/reviewSubmissions/{submission_id}", body={"data": {
        "type": "reviewSubmissions", "id": submission_id, "attributes": {"submitted": True}}})

    def state() -> str | None:
        current = c.get(f"/v1/reviewSubmissions/{submission_id}")["data"]["attributes"].get("state")
        return current if current in UNDER_REVIEW_STATES else None

    reached = wait_for(state, seconds=300)
    if not reached:
        fail(f"submission {submission_id} was sent, but is not waiting for review after 5 minutes")
    out(f"Submitted {len(wanted)} items: {submission_id} is {reached}.")


# ---------------------------------------------------------------------------------------------
# screenshots


def upload_screenshot(c: Client, set_id: str, path: pathlib.Path) -> str:
    data = path.read_bytes()
    created = c.call("POST", "/v1/appScreenshots", body={"data": {"type": "appScreenshots",
                     "attributes": {"fileName": path.name, "fileSize": len(data)},
                     "relationships": {"appScreenshotSet": {"data": {"type": "appScreenshotSets", "id": set_id}}}}})["data"]
    for operation in created["attributes"].get("uploadOperations") or []:
        chunk = data[operation["offset"]:operation["offset"] + operation["length"]]
        headers = {h["name"]: h["value"] for h in operation.get("requestHeaders") or []}
        request = urllib.request.Request(operation["url"], data=chunk, method=operation["method"], headers=headers)
        for attempt in range(4):
            try:
                with urllib.request.urlopen(request, timeout=180) as response:
                    response.read()
                break
            except (urllib.error.URLError, TimeoutError):
                if attempt == 3:
                    raise
                time.sleep(5 * (attempt + 1))
    c.call("PATCH", f"/v1/appScreenshots/{created['id']}", body={"data": {"type": "appScreenshots", "id": created["id"],
           "attributes": {"uploaded": True, "sourceFileChecksum": hashlib.md5(data).hexdigest()}}})
    return created["id"]


def cmd_screenshots(args) -> None:
    root = pathlib.Path(args.dir)
    if not root.is_dir():
        fail(f"{root} is not a folder")
    c = client_from_env()
    app = find_app(c)
    version = editable_version(c, app["id"])
    if not version:
        fail("no editable App Store version")
    localizations = {l["attributes"]["locale"]: l for l in c.get_all(f"/v1/appStoreVersions/{version['id']}/appStoreVersionLocalizations")[0]}
    pending: list[tuple[str, str]] = []
    for locale_dir in sorted(p for p in root.iterdir() if p.is_dir()):
        locale = locale_dir.name
        if locale not in localizations:
            warn(f"{locale}: no such localization in the version; run sync first. Skipped.")
            continue
        sets = {s["attributes"]["screenshotDisplayType"]: s for s in
                c.get_all(f"/v1/appStoreVersionLocalizations/{localizations[locale]['id']}/appScreenshotSets")[0]}
        for display_dir in sorted(p for p in locale_dir.iterdir() if p.is_dir()):
            display = display_dir.name
            files = sorted(display_dir.glob("*.png"))[:10]
            if not files:
                continue
            if display in sets:
                set_id = sets[display]["id"]
                old, _ = c.get_all(f"/v1/appScreenshotSets/{set_id}/appScreenshots")
                for shot in old:
                    c.call("DELETE", f"/v1/appScreenshots/{shot['id']}")
            else:
                set_id = c.call("POST", "/v1/appScreenshotSets", body={"data": {"type": "appScreenshotSets",
                                "attributes": {"screenshotDisplayType": display},
                                "relationships": {"appStoreVersionLocalization": {"data": {
                                    "type": "appStoreVersionLocalizations", "id": localizations[locale]["id"]}}}}})["data"]["id"]
            ids = [upload_screenshot(c, set_id, f) for f in files]
            c.call("PATCH", f"/v1/appScreenshotSets/{set_id}/relationships/appScreenshots",
                   body={"data": [{"type": "appScreenshots", "id": i} for i in ids]})
            pending += [(f"{locale} {display} {f.name}", i) for f, i in zip(files, ids)]
            out(f"- {locale} {display}: {len(ids)} uploaded")
    deadline = time.time() + 900
    failed = []
    while pending and time.time() < deadline:
        still = []
        for label, shot_id in pending:
            state = (c.get(f"/v1/appScreenshots/{shot_id}")["data"]["attributes"].get("assetDeliveryState") or {})
            if state.get("state") == "COMPLETE":
                continue
            if state.get("state") == "FAILED":
                failed.append(f"{label}: {json.dumps(state.get('errors'))}")
                continue
            still.append((label, shot_id))
        pending = still
        if pending:
            time.sleep(10)
    for message in failed:
        print(f"::error::{message}")
    if pending:
        fail(f"{len(pending)} screenshot(s) still processing after 15 minutes")
    if failed:
        sys.exit(1)
    out("Every screenshot is processed.")


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("check")
    sub.add_parser("audit")
    sync = sub.add_parser("sync")
    sync.add_argument("--build", help="the build number to attach; its version string becomes the version's")
    sync.add_argument("--dry-run", action="store_true")
    shots = sub.add_parser("screenshots")
    shots.add_argument("dir")
    sub.add_parser("withdraw")
    submit = sub.add_parser("submit")
    submit.add_argument("--build", required=True, help="the build number that must be attached to the version")
    submit.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)
    if getattr(args, "build", None) and not args.build.isdigit():
        fail("--build must be a build number")
    try:
        {"check": cmd_check, "audit": cmd_audit, "sync": cmd_sync, "screenshots": cmd_screenshots,
         "withdraw": cmd_withdraw, "submit": cmd_submit}[args.command](args)
    except ApiError as error:
        fail(str(error))


if __name__ == "__main__":
    main()
