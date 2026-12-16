"""Tests for tools/i18n-gen: i18n_gen.py and check_hardcoded_strings.py.

Run all tool tests: python -m unittest discover -s tools -p "test_*.py"
Every test works in a temporary directory; the repository is never touched.
"""

from __future__ import annotations

import contextlib
import io
import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

_HERE = Path(__file__).resolve().parent
if str(_HERE) not in sys.path:
    sys.path.insert(0, str(_HERE))

import check_hardcoded_strings as checker  # noqa: E402
import i18n_gen  # noqa: E402

NNBSP = "\u202f"  # narrow no-break space
NBSP = "\u00a0"  # no-break space


def simple_entry() -> dict:
    return {
        "comment": "Greeting at the top of the screen.",
        "values": {"en": "Hello!", "fr": f"Bonjour{NNBSP}!", "es": "¡Hola!", "tr": "Merhaba!", "ar": "مرحبًا!"},
    }


def plural_entry() -> dict:
    return {
        "comment": "Number of TVs found. {count} is the number of TVs.",
        "args": {"count": "int"},
        "plural": "count",
        "values": {
            "en": {"one": "{count} TV", "other": "{count} TVs"},
            "fr": {"one": "{count} téléviseur", "many": "{count} de téléviseurs", "other": "{count} téléviseurs"},
            "es": {"one": "{count} televisor", "many": "{count} de televisores", "other": "{count} televisores"},
            "tr": {"one": "{count} televizyon", "other": "{count} televizyon"},
            "ar": {
                "zero": "لا توجد أجهزة تلفاز",
                "one": "جهاز تلفاز واحد",
                "two": "جهازا تلفاز",
                "few": "{count} أجهزة تلفاز",
                "many": "{count} جهاز تلفاز",
                "other": "{count} جهاز تلفاز",
            },
        },
    }


def plural_room_entry() -> dict:
    """Plural on count with a second (string) arg."""
    return {
        "comment": "TVs in a room. {count} is the number of TVs, {room} the room name.",
        "args": {"count": "int", "room": "string"},
        "plural": "count",
        "values": {
            "en": {"one": "{count} TV in {room}", "other": "{count} TVs in {room}"},
            "fr": {"one": "{count} téléviseur dans {room}", "many": "{count} de téléviseurs dans {room}",
                   "other": "{count} téléviseurs dans {room}"},
            "es": {"one": "{count} televisor en {room}", "many": "{count} de televisores en {room}",
                   "other": "{count} televisores en {room}"},
            "tr": {"one": "{room} odasında {count} televizyon", "other": "{room} odasında {count} televizyon"},
            "ar": {
                "zero": "لا توجد أجهزة تلفاز في {room}",
                "one": "جهاز تلفاز واحد في {room}",
                "two": "جهازا تلفاز في {room}",
                "few": "{count} أجهزة تلفاز في {room}",
                "many": "{count} جهاز تلفاز في {room}",
                "other": "{count} جهاز تلفاز في {room}",
            },
        },
    }


def two_arg_entry() -> dict:
    """Non-plural entry with two args; Turkish reorders them."""
    return {
        "comment": "Connected TV. {tvName} is the TV name, {room} the room name.",
        "args": {"tvName": "string", "room": "string"},
        "values": {
            "en": "{tvName} in {room}",
            "fr": "{tvName} dans {room}",
            "es": "{tvName} en {room}",
            "tr": "{room} odasındaki {tvName}",
            "ar": "{tvName} في {room}",
        },
    }


def info_plist_entry() -> dict:
    return {
        "comment": "Local network permission prompt.",
        "values": {
            "en": "Used to find TVs on your Wi\u2011Fi network.",
            "fr": "Permet de trouver les téléviseurs de votre réseau Wi\u2011Fi.",
            "es": "Se usa para encontrar los televisores de tu red Wi\u2011Fi.",
            "tr": "Wi\u2011Fi ağınızdaki televizyonları bulmak için kullanılır.",
            "ar": "يُستخدم للعثور على أجهزة التلفاز في شبكة Wi\u2011Fi لديك.",
        },
    }


class GeneratorTestCase(unittest.TestCase):
    """Writes source files into a temporary repository root."""

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def write_sources(self, strings=None, info_plist=None, features=None) -> None:
        main: dict = {}
        if strings is not None:
            main["strings"] = strings
        if info_plist is not None:
            main["infoPlist"] = info_plist
        self._write(self.root / i18n_gen.STRINGS_FILE, main)
        for name, content in (features or {}).items():
            self._write(self.root / i18n_gen.FEATURES_DIR / f"{name}.json", content)

    @staticmethod
    def _write(path: Path, content) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        text = content if isinstance(content, str) else json.dumps(content, ensure_ascii=False, indent=2)
        path.write_text(text, encoding="utf-8", newline="\n")

    def problems(self, strings=None, info_plist=None, features=None) -> list[str]:
        self.write_sources(strings, info_plist, features)
        return i18n_gen.load_catalog(self.root)[1]

    def catalog(self, strings=None, info_plist=None, features=None) -> i18n_gen.Catalog:
        self.write_sources(strings, info_plist, features)
        catalog, problems = i18n_gen.load_catalog(self.root)
        self.assertEqual(problems, [])
        return catalog

    def assertProblem(self, problems: list[str], *fragments: str) -> None:
        if not any(all(fragment in problem for fragment in fragments) for problem in problems):
            self.fail(f"no problem contains {fragments!r}; got:\n" + "\n".join(problems or ["(none)"]))

    def run_main(self, *args: str) -> tuple[int, str, str]:
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = i18n_gen.main([*args, "--root", str(self.root)])
        return code, out.getvalue(), err.getvalue()


class ValidationTests(GeneratorTestCase):
    def test_valid_sources_have_no_problems(self) -> None:
        catalog = self.catalog(
            strings={
                "hello.title": simple_entry(),
                "hello.tv_count": plural_entry(),
                "hello.room_tvs": plural_room_entry(),
                "hello.tv_location": two_arg_entry(),
            },
            info_plist={"NSLocalNetworkUsageDescription": info_plist_entry()},
        )
        self.assertEqual(sorted(catalog.strings), ["hello.room_tvs", "hello.title", "hello.tv_count", "hello.tv_location"])
        self.assertEqual(list(catalog.info_plist), ["NSLocalNetworkUsageDescription"])

    def test_missing_language(self) -> None:
        entry = simple_entry()
        del entry["values"]["tr"]
        self.assertProblem(self.problems(strings={"hello.title": entry}), "hello.title", "tr: missing translation")

    def test_missing_plural_language(self) -> None:
        entry = plural_entry()
        del entry["values"]["ar"]
        self.assertProblem(self.problems(strings={"hello.tv_count": entry}), "ar: missing translation")

    def test_empty_translation(self) -> None:
        entry = simple_entry()
        entry["values"]["es"] = "   "
        self.assertProblem(self.problems(strings={"hello.title": entry}), "es: empty translation")

    def test_unknown_language(self) -> None:
        entry = simple_entry()
        entry["values"]["de"] = "Hallo!"
        self.assertProblem(self.problems(strings={"hello.title": entry}), "unknown language 'de'")

    def test_missing_comment(self) -> None:
        for comment in (None, "", "  "):
            with self.subTest(comment=comment):
                entry = simple_entry()
                if comment is None:
                    del entry["comment"]
                else:
                    entry["comment"] = comment
                self.assertProblem(self.problems(strings={"hello.title": entry}), "missing translator comment")

    def test_unknown_field(self) -> None:
        entry = simple_entry()
        entry["coment"] = "typo"
        self.assertProblem(self.problems(strings={"hello.title": entry}), "unknown field 'coment'")

    def test_unknown_top_level_section(self) -> None:
        self.write_sources(strings={"hello.title": simple_entry()})
        path = self.root / i18n_gen.STRINGS_FILE
        data = json.loads(path.read_text(encoding="utf-8"))
        data["string"] = {}
        path.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8", newline="\n")
        self.assertProblem(i18n_gen.load_catalog(self.root)[1], "unknown top-level field 'string'")

    def test_invalid_keys(self) -> None:
        for key in ("hello", "Hello.title", "hello.Title", "hello..title", "hello.title.", "1hello.title",
                    "hello-world.title", "hello._title"):
            with self.subTest(key=key):
                self.assertProblem(self.problems(strings={key: simple_entry()}), "invalid key")

    def test_invalid_arg_type(self) -> None:
        entry = two_arg_entry()
        entry["args"]["room"] = "float"
        self.assertProblem(self.problems(strings={"tv.location": entry}), "arg 'room': invalid type 'float'")

    def test_invalid_arg_name(self) -> None:
        entry = two_arg_entry()
        entry["args"] = {"TvName": "string", "room": "string"}
        self.assertProblem(self.problems(strings={"tv.location": entry}), "arg 'TvName': invalid name")

    def test_plural_must_name_an_int_arg(self) -> None:
        entry = plural_entry()
        entry["args"] = {"count": "string"}
        self.assertProblem(self.problems(strings={"hello.tv_count": entry}), "plural arg 'count' must have type 'int'")
        entry = plural_entry()
        entry["plural"] = "number"
        self.assertProblem(self.problems(strings={"hello.tv_count": entry}), "plural refers to 'number'")

    def test_plural_arg_must_be_first(self) -> None:
        entry = plural_room_entry()
        entry["args"] = {"room": "string", "count": "int"}
        self.assertProblem(self.problems(strings={"hello.room_tvs": entry}), "must be the first declared arg")

    def test_plural_categories_must_match_cldr(self) -> None:
        cases = (
            ("fr", lambda values: values["fr"].pop("many"), "{one, many, other}", "missing many"),
            ("es", lambda values: values["es"].pop("many"), "{one, many, other}", "missing many"),
            ("en", lambda values: values["en"].update(few="{count} TVs"), "{one, other}", "unexpected few"),
            ("tr", lambda values: values["tr"].update(many="{count} televizyon"), "{one, other}", "unexpected many"),
            ("ar", lambda values: values["ar"].pop("zero"), "{zero, one, two, few, many, other}", "missing zero"),
        )
        for lang, mutate, expected, detail in cases:
            with self.subTest(lang=lang):
                entry = plural_entry()
                mutate(entry["values"])
                problems = self.problems(strings={"hello.tv_count": entry})
                self.assertProblem(problems, f"{lang}: plural categories must be exactly {expected}", detail)

    def test_plural_value_must_be_an_object(self) -> None:
        entry = plural_entry()
        entry["values"]["tr"] = "{count} televizyon"
        self.assertProblem(self.problems(strings={"hello.tv_count": entry}), "tr: a plural value must be an object")

    def test_non_plural_value_must_be_a_string(self) -> None:
        entry = simple_entry()
        entry["values"]["en"] = {"one": "Hello!", "other": "Hello!"}
        self.assertProblem(self.problems(strings={"hello.title": entry}), "en: must be a string")

    def test_undeclared_placeholder(self) -> None:
        entry = simple_entry()
        entry["values"]["es"] = "¡Hola, {name}!"
        self.assertProblem(self.problems(strings={"hello.title": entry}), "es: placeholder {name} is not a declared arg")

    def test_non_plural_value_must_use_every_arg(self) -> None:
        entry = two_arg_entry()
        entry["values"]["es"] = "{tvName}"
        self.assertProblem(self.problems(strings={"tv.location": entry}), "es: does not use {room}")

    def test_plural_forms_must_keep_the_other_args(self) -> None:
        entry = plural_room_entry()
        entry["values"]["ar"]["two"] = "جهازا تلفاز"
        self.assertProblem(
            self.problems(strings={"hello.room_tvs": entry}), "ar.two: does not use {room}", "keep the other args"
        )

    def test_plural_number_may_be_omitted_only_for_single_number_categories(self) -> None:
        allowed = plural_entry()
        allowed["values"]["en"]["one"] = "One TV"
        allowed["values"]["es"]["one"] = "Un televisor"
        self.assertEqual(self.problems(strings={"hello.tv_count": allowed}), [])

        french = plural_entry()
        french["values"]["fr"]["one"] = "Un téléviseur"
        self.assertProblem(
            self.problems(strings={"hello.tv_count": french}), "fr.one: does not use {count}", "every fr form must show the number"
        )

        arabic = plural_entry()
        arabic["values"]["ar"]["few"] = "بضعة أجهزة تلفاز"
        self.assertProblem(self.problems(strings={"hello.tv_count": arabic}), "ar.few: does not use {count}", "one/two/zero")

        other = plural_entry()
        other["values"]["en"]["other"] = "Several TVs"
        self.assertProblem(self.problems(strings={"hello.tv_count": other}), "en.other: does not use {count}")

    def test_english_must_use_args_once_in_declared_order(self) -> None:
        reordered = two_arg_entry()
        reordered["values"]["en"] = "In {room}: {tvName}"
        self.assertProblem(
            self.problems(strings={"tv.location": reordered}), "en: must use each arg exactly once, in the order declared"
        )
        repeated = two_arg_entry()
        repeated["values"]["en"] = "{tvName} in {room} ({tvName})"
        self.assertProblem(self.problems(strings={"tv.location": repeated}), "en: must use each arg exactly once")
        plural = plural_room_entry()
        plural["args"] = {"count": "int", "room": "string"}
        plural["values"]["en"]["other"] = "In {room}: {count} TVs"
        self.assertProblem(self.problems(strings={"hello.room_tvs": plural}), "en.other: must use each arg exactly once")

    def test_translations_may_reorder_args(self) -> None:
        self.catalog(strings={"tv.location": two_arg_entry()})

    def test_unbalanced_braces_and_invalid_placeholders(self) -> None:
        for text, message in (("Hello {", "unmatched '{'"), ("Hello }", "unmatched '}'"),
                              ("Hello {bad name}", "invalid placeholder"), ("Hello {}", "invalid placeholder")):
            with self.subTest(text=text):
                entry = simple_entry()
                entry["values"]["en"] = text
                self.assertProblem(self.problems(strings={"hello.title": entry}), f"en: {message}")

    def test_printf_specifiers_and_double_percent_are_rejected(self) -> None:
        for text, message in (("Hello %@", "looks like a printf specifier"), ("Found %lld TVs", "looks like a printf"),
                              ("100%% sure", "single '%'")):
            with self.subTest(text=text):
                entry = simple_entry()
                entry["values"]["en"] = text
                self.assertProblem(self.problems(strings={"hello.title": entry}), message)

    def test_percent_and_turkish_percent_prefix_are_allowed(self) -> None:
        entry = simple_entry()
        entry["values"]["en"] = "100% sure"
        entry["values"]["tr"] = "%100 emin"
        self.catalog(strings={"hello.title": entry})

    def test_leading_or_trailing_whitespace(self) -> None:
        entry = simple_entry()
        entry["values"]["en"] = "Hello! "
        self.assertProblem(self.problems(strings={"hello.title": entry}), "en: leading or trailing whitespace")

    def test_french_typography_rules(self) -> None:
        bad = {
            "Bonjour !": "regular space before '!'",
            "Vraiment ?": "regular space before '?'",
            "Oui ; non": "regular space before ';'",
            "Note : oui": "regular space before ':'",
            "Bonjour!": "missing space before '!'",
            "Vraiment?": "missing space before '?'",
            "Oui; non": "missing space before ';'",
            "Prêt en 3!": "missing space before '!'",
            f"Bonjour{NBSP}!": "U+00A0 before '!'",
            f"Note{NNBSP}: oui": "U+202F before ':'",
            "Prêt\t?": "U+0009 before '?'",
        }
        for text, message in bad.items():
            with self.subTest(text=text):
                template = tuple(i18n_gen.parse_template(text)[0])
                problems = i18n_gen.french_typography_problems(template)
                self.assertTrue(any(message in problem for problem in problems), problems)
        good = (f"Bonjour{NNBSP}!", f"Vraiment{NNBSP}?", f"Oui{NNBSP}; non", f"Note{NBSP}: oui",
                "Rendez-vous à 12:30", f"Quoi{NNBSP}?!", "Bonjour", "Téléviseur")
        for text in good:
            with self.subTest(text=text):
                template = tuple(i18n_gen.parse_template(text)[0])
                self.assertEqual(i18n_gen.french_typography_problems(template), [])

    def test_french_placeholder_counts_as_a_word(self) -> None:
        template = tuple(i18n_gen.parse_template("Total : {count}!")[0])
        problems = i18n_gen.french_typography_problems(template)
        self.assertEqual(len(problems), 2, problems)  # regular space before ':' and nothing before '!'

    def test_french_typography_is_enforced_by_the_catalog(self) -> None:
        entry = simple_entry()
        entry["values"]["fr"] = "Bonjour !"
        self.assertProblem(self.problems(strings={"hello.title": entry}), "hello.title", "fr: regular space before '!'")
        plural = plural_entry()
        plural["values"]["fr"]["other"] = "{count} téléviseurs!"
        self.assertProblem(self.problems(strings={"hello.tv_count": plural}), "fr.other: missing space before '!'")

    def test_arabic_must_contain_arabic_script(self) -> None:
        for text in ("Hello!", "TV", "\u061f!", "123"):
            with self.subTest(text=text):
                entry = simple_entry()
                entry["values"]["ar"] = text
                self.assertProblem(self.problems(strings={"hello.title": entry}), "ar: Arabic text must contain Arabic script")
        plural = plural_entry()
        plural["values"]["ar"]["few"] = "{count} TVs"
        self.assertProblem(self.problems(strings={"hello.tv_count": plural}), "ar.few: Arabic text must contain Arabic script")

    def test_duplicate_key_across_files(self) -> None:
        problems = self.problems(
            strings={"hello.title": simple_entry()},
            features={"remote": {"strings": {"hello.title": simple_entry()}}},
        )
        self.assertProblem(problems, "shared/i18n/features/remote.json: hello.title", "duplicate key", "shared/i18n/strings.json")

    def test_duplicate_key_is_reported_even_when_the_first_copy_is_invalid(self) -> None:
        invalid = simple_entry()
        del invalid["values"]["ar"]
        problems = self.problems(strings={"hello.title": invalid}, features={"remote": {"strings": {"hello.title": simple_entry()}}})
        self.assertProblem(problems, "duplicate key")

    def test_duplicate_key_within_a_file(self) -> None:
        entry = json.dumps(simple_entry(), ensure_ascii=False)
        raw = '{"strings": {"hello.title": ' + entry + ', "hello.title": ' + entry + "}}"
        self.assertProblem(self.problems(features={"remote": raw}), "remote.json: duplicate JSON key 'hello.title'")

    def test_feature_files_cannot_define_info_plist_strings(self) -> None:
        problems = self.problems(
            info_plist={"NSLocalNetworkUsageDescription": info_plist_entry()},
            features={"discovery": {"infoPlist": {"NSCameraUsageDescription": info_plist_entry()}}},
        )
        self.assertProblem(problems, "features/discovery.json", "'infoPlist' is only allowed in shared/i18n/strings.json")

    def test_feature_files_load_into_their_own_tables(self) -> None:
        catalog = self.catalog(
            strings={"hello.title": simple_entry()},
            features={"remote": {"strings": {"remote.tv_count": plural_entry()}}, "paywall": {"strings": {}}},
        )
        self.assertEqual(sorted(catalog.strings), ["hello.title", "remote.tv_count"])
        self.assertEqual([table.name for table in catalog.tables], ["Localizable", "Paywall", "Remote"])
        self.assertEqual(list(catalog.default.strings), ["hello.title"])
        remote = catalog.features["remote"]
        self.assertEqual((remote.name, remote.feature, remote.source), ("Remote", "remote", "shared/i18n/features/remote.json"))
        self.assertEqual(list(remote.strings), ["remote.tv_count"])

    def test_info_plist_rules(self) -> None:
        with_args = info_plist_entry()
        with_args["args"] = {"count": "int"}
        self.assertProblem(self.problems(info_plist={"NSCameraUsageDescription": with_args}), "cannot have 'args'")
        self.assertProblem(self.problems(info_plist={"nsCamera": info_plist_entry()}), "invalid Info.plist key")
        placeholder = info_plist_entry()
        placeholder["values"]["en"] = "Used by {appName}."
        self.assertProblem(
            self.problems(info_plist={"NSCameraUsageDescription": placeholder}), "placeholder {appName} is not a declared arg"
        )
        missing = info_plist_entry()
        del missing["values"]["fr"]
        self.assertProblem(self.problems(info_plist={"NSCameraUsageDescription": missing}), "fr: missing translation")

    def test_invalid_json_reports_the_position(self) -> None:
        self.assertProblem(self.problems(strings={}, features={"broken": "{ not json"}), "broken.json:1:3: invalid JSON")

    def test_missing_strings_file(self) -> None:
        self.assertProblem(i18n_gen.load_catalog(self.root)[1], "shared/i18n/strings.json: file not found")


class SwiftNamingTests(GeneratorTestCase):
    def test_camel_case_conversion(self) -> None:
        self.assertEqual(i18n_gen.upper_camel("hello"), "Hello")
        self.assertEqual(i18n_gen.upper_camel("cta_continue"), "CtaContinue")
        self.assertEqual(i18n_gen.lower_camel("cta_continue"), "ctaContinue")
        self.assertEqual(i18n_gen.lower_camel("tv_2_count"), "tv2Count")
        self.assertEqual(i18n_gen.swift_path("hello.title"), (["Hello"], "title"))
        self.assertEqual(i18n_gen.swift_path("onboarding.email.cta_continue"), (["Onboarding", "Email"], "ctaContinue"))

    def test_generated_accessors(self) -> None:
        catalog = self.catalog(
            strings={
                "hello.title": simple_entry(),
                "onboarding.email.cta_continue": simple_entry(),
                "hello.tv_count": plural_entry(),
            }
        )
        swift = i18n_gen.l10n_swift(catalog.strings)
        self.assertTrue(swift.startswith(
            "// Generated by tools/i18n-gen/i18n_gen.py from shared/i18n. Do not edit.\n\nimport Foundation\n\n"
        ))
        self.assertIn("nonisolated enum L10n {\n", swift)
        self.assertIn(
            "    nonisolated enum Hello {\n"
            "        /// Hello!\n"
            "        static var title: LocalizedStringResource {\n"
            '            LocalizedStringResource("hello.title", defaultValue: "Hello!", table: "Localizable")\n'
            "        }\n",
            swift,
        )
        self.assertIn(
            "        /// one: {count} TV\n"
            "        /// other: {count} TVs\n"
            "        static func tvCount(_ count: Int) -> LocalizedStringResource {\n"
            '            LocalizedStringResource("hello.tv_count", defaultValue: "\\(count) TVs", table: "Localizable")\n'
            "        }\n",
            swift,
        )
        self.assertIn("    nonisolated enum Onboarding {\n        nonisolated enum Email {\n", swift)
        self.assertIn("static var ctaContinue: LocalizedStringResource {", swift)
        self.assertTrue(swift.endswith("}\n"))
        # Internal access, computed members only (no stored globals).
        self.assertNotIn("public", swift)
        self.assertNotIn("static let", swift)

    def test_parameter_labels_types_and_interpolation_order(self) -> None:
        entry = {
            "comment": "{count} TVs in {room} at {level} percent.",
            "args": {"count": "int", "room": "string", "level": "double"},
            "values": {
                "en": "{count} TVs in {room} at {level}%",
                "fr": "{count} téléviseurs dans {room} à {level}\u00a0%",
                "es": "{count} televisores en {room} al {level}\u00a0%",
                "tr": "{room} odasında {count} televizyon, %{level}",
                "ar": "{count} أجهزة تلفاز في {room} بنسبة {level}٪",
            },
        }
        catalog = self.catalog(strings={"rooms.summary": entry})
        swift = i18n_gen.l10n_swift(catalog.strings)
        self.assertIn("static func summary(_ count: Int, room: String, level: Double) -> LocalizedStringResource {", swift)
        self.assertIn('defaultValue: "\\(count) TVs in \\(room) at \\(level)%"', swift)
        localizations = json.loads(i18n_gen.xcstrings_document(catalog.strings))["strings"]["rooms.summary"]["localizations"]
        self.assertEqual(localizations["en"]["stringUnit"]["value"], "%1$lld TVs in %2$@ at %3$lf%%")
        self.assertEqual(localizations["tr"]["stringUnit"]["value"], "%2$@ odasında %1$lld televizyon, %%%3$lf")

    def test_swift_keywords_get_backticks(self) -> None:
        keyword_arg = {
            "comment": "{count} items, {default} is a name.",
            "args": {"count": "int", "default": "string"},
            "values": {
                "en": "{count} items for {default}",
                "fr": "{count} éléments pour {default}",
                "es": "{count} elementos para {default}",
                "tr": "{default} için {count} öğe",
                "ar": "{count} عناصر لـ {default}",
            },
        }
        catalog = self.catalog(strings={"common.default": simple_entry(), "common.repeat": keyword_arg})
        swift = i18n_gen.l10n_swift(catalog.strings)
        self.assertIn("static var `default`: LocalizedStringResource {", swift)
        self.assertIn("static func `repeat`(_ count: Int, `default`: String) -> LocalizedStringResource {", swift)
        self.assertIn('defaultValue: "\\(count) items for \\(`default`)"', swift)
        self.assertEqual(i18n_gen.swift_identifier("title"), "title")
        self.assertEqual(i18n_gen.swift_identifier("in"), "`in`")

    def test_reserved_names_are_rejected(self) -> None:
        for key in ("common.self", "common.init", "type.title", "self.title", "int.value", "string.value",
                    "localized_string_resource.title", "l10n.title"):
            with self.subTest(key=key):
                self.assertProblem(self.problems(strings={key: simple_entry()}), key, "reserved Swift")

    def test_name_collisions_are_rejected(self) -> None:
        self.assertProblem(
            self.problems(strings={"hello.tv_2": simple_entry(), "hello.tv2": simple_entry()}), "both become L10n.Hello.tv2"
        )
        self.assertProblem(
            self.problems(strings={"a_b.title": simple_entry(), "a__b.subtitle": simple_entry()}), "both become L10n.AB"
        )

    def test_swift_string_escaping(self) -> None:
        text = 'Say "hi" \\ now\nnext \\(x)\tend\u200e'
        self.assertEqual(i18n_gen.swift_escape(text), 'Say \\"hi\\" \\\\ now\\nnext \\\\(x)\\tend\\u{200E}')

    def test_escaping_in_generated_accessor(self) -> None:
        entry = simple_entry()
        entry["values"]["en"] = 'Say "hi" \\ now\nnext \\(x) {{braces}}'
        catalog = self.catalog(strings={"hello.title": entry})
        swift = i18n_gen.l10n_swift(catalog.strings)
        self.assertIn('defaultValue: "Say \\"hi\\" \\\\ now\\nnext \\\\(x) {braces}"', swift)
        self.assertIn('        /// Say "hi" \\ now\n        /// next \\(x) {{braces}}\n', swift)


class FormatTests(unittest.TestCase):
    @staticmethod
    def render(text: str, args: tuple, positional: bool = False) -> str:
        template = tuple(i18n_gen.parse_template(text)[0])
        return i18n_gen.format_template(template, args, positional, escape_percent=bool(args))

    def test_single_arg_specifiers(self) -> None:
        for kind, specifier in (("int", "%lld"), ("string", "%@"), ("double", "%lf")):
            with self.subTest(kind=kind):
                self.assertEqual(self.render("Value {v}", (("v", kind),)), f"Value {specifier}")

    def test_positional_specifiers_follow_declaration_order(self) -> None:
        args = (("count", "int"), ("room", "string"), ("level", "double"))
        self.assertEqual(self.render("{room}: {level} / {count}", args, positional=True), "%2$@: %3$lf / %1$lld")

    def test_percent_is_escaped_only_with_args(self) -> None:
        self.assertEqual(self.render("{count}% done", (("count", "int"),)), "%lld%% done")
        self.assertEqual(self.render("100% sure", ()), "100% sure")

    def test_literal_braces(self) -> None:
        self.assertEqual(self.render("{{literal}} {count}", (("count", "int"),)), "{literal} %lld")
        self.assertEqual(self.render("{{{count}}}", (("count", "int"),)), "{%lld}")

    def test_parse_template_segments(self) -> None:
        segments, problems = i18n_gen.parse_template("a {b} {{c}} d")
        self.assertEqual(problems, [])
        self.assertEqual(segments, ["a ", i18n_gen.Placeholder("b"), " {c} d"])


class XcstringsTests(GeneratorTestCase):
    def test_document_structure(self) -> None:
        catalog = self.catalog(strings={"hello.title": simple_entry()})
        document = json.loads(i18n_gen.xcstrings_document(catalog.strings))
        self.assertEqual(document["sourceLanguage"], "en")
        self.assertEqual(document["version"], "1.0")
        entry = document["strings"]["hello.title"]
        self.assertEqual(entry["comment"], "Greeting at the top of the screen.")
        self.assertEqual(entry["extractionState"], "manual")
        self.assertEqual(sorted(entry["localizations"]), sorted(i18n_gen.LANGUAGES))
        self.assertEqual(entry["localizations"]["fr"], {"stringUnit": {"state": "translated", "value": f"Bonjour{NNBSP}!"}})

    def test_plural_structure(self) -> None:
        catalog = self.catalog(strings={"hello.tv_count": plural_entry()})
        localizations = json.loads(i18n_gen.xcstrings_document(catalog.strings))["strings"]["hello.tv_count"]["localizations"]
        for lang, categories in i18n_gen.PLURAL_CATEGORIES.items():
            with self.subTest(lang=lang):
                self.assertEqual(list(localizations[lang]), ["variations"])
                plural = localizations[lang]["variations"]["plural"]
                self.assertEqual(sorted(plural), sorted(categories))
                for category in categories:
                    self.assertEqual(plural[category]["stringUnit"]["state"], "translated")
        plural = {lang: localizations[lang]["variations"]["plural"] for lang in i18n_gen.LANGUAGES}
        self.assertEqual(plural["en"]["one"]["stringUnit"]["value"], "%lld TV")
        self.assertEqual(plural["en"]["other"]["stringUnit"]["value"], "%lld TVs")
        self.assertEqual(plural["fr"]["many"]["stringUnit"]["value"], "%lld de téléviseurs")
        self.assertEqual(plural["ar"]["zero"]["stringUnit"]["value"], "لا توجد أجهزة تلفاز")
        self.assertEqual(plural["ar"]["few"]["stringUnit"]["value"], "%lld أجهزة تلفاز")

    def test_plural_with_second_arg_is_positional(self) -> None:
        catalog = self.catalog(strings={"hello.room_tvs": plural_room_entry()})
        localizations = json.loads(i18n_gen.xcstrings_document(catalog.strings))["strings"]["hello.room_tvs"]["localizations"]
        plural = localizations["tr"]["variations"]["plural"]
        self.assertEqual(plural["other"]["stringUnit"]["value"], "%2$@ odasında %1$lld televizyon")
        arabic = localizations["ar"]["variations"]["plural"]
        self.assertEqual(arabic["one"]["stringUnit"]["value"], "جهاز تلفاز واحد في %2$@")

    def test_two_args_use_positional_specifiers(self) -> None:
        catalog = self.catalog(strings={"tv.location": two_arg_entry()})
        localizations = json.loads(i18n_gen.xcstrings_document(catalog.strings))["strings"]["tv.location"]["localizations"]
        self.assertEqual(localizations["en"]["stringUnit"]["value"], "%1$@ in %2$@")
        self.assertEqual(localizations["tr"]["stringUnit"]["value"], "%2$@ odasındaki %1$@")

    def test_repeated_placeholder_uses_positional_specifiers(self) -> None:
        entry = plural_entry()
        entry["values"]["fr"]["other"] = "{count} téléviseurs sur {count}"
        catalog = self.catalog(strings={"hello.tv_count": entry})
        localizations = json.loads(i18n_gen.xcstrings_document(catalog.strings))["strings"]["hello.tv_count"]["localizations"]
        self.assertEqual(localizations["fr"]["variations"]["plural"]["other"]["stringUnit"]["value"], "%1$lld téléviseurs sur %1$lld")
        self.assertEqual(localizations["en"]["variations"]["plural"]["other"]["stringUnit"]["value"], "%1$lld TVs")

    def test_serialization_matches_xcode_style(self) -> None:
        catalog = self.catalog(strings={"hello.title": simple_entry(), "common.arrow_left": simple_entry()})
        text = i18n_gen.xcstrings_document(catalog.strings)
        self.assertTrue(text.startswith('{\n  "sourceLanguage" : "en",\n  "strings" : {\n    "common.arrow_left" : {\n'))
        self.assertTrue(text.endswith('\n  "version" : "1.0"\n}\n'))
        self.assertNotIn("\r", text)
        self.assertIn("مرحبًا!", text)  # raw UTF-8, not \u escapes
        self.assertIn(NNBSP, text)
        self.assertLess(text.index('"common.arrow_left"'), text.index('"hello.title"'))

    def test_info_plist_catalog(self) -> None:
        catalog = self.catalog(strings={}, info_plist={"NSLocalNetworkUsageDescription": info_plist_entry()})
        document = json.loads(i18n_gen.xcstrings_document(catalog.info_plist))
        entry = document["strings"]["NSLocalNetworkUsageDescription"]
        self.assertEqual(entry["extractionState"], "manual")
        self.assertEqual(entry["localizations"]["en"]["stringUnit"]["value"], "Used to find TVs on your Wi\u2011Fi network.")


class DriverTests(GeneratorTestCase):
    def test_output_is_deterministic_and_independent_of_source_order(self) -> None:
        strings = {"hello.title": simple_entry(), "hello.tv_count": plural_entry(), "common.location": two_arg_entry()}
        self.write_sources(strings=strings, info_plist={"NSLocalNetworkUsageDescription": info_plist_entry()})
        first, problems = i18n_gen.generate(self.root)
        self.assertEqual(problems, [])
        second, _ = i18n_gen.generate(self.root)
        self.assertEqual(first, second)
        self.write_sources(strings=dict(reversed(list(strings.items()))),
                           info_plist={"NSLocalNetworkUsageDescription": info_plist_entry()})
        third, _ = i18n_gen.generate(self.root)
        self.assertEqual(first, third)
        self.assertEqual(
            set(first),
            {i18n_gen.LOCALIZABLE_OUT, i18n_gen.INFOPLIST_OUT, i18n_gen.SWIFT_OUT, i18n_gen.ANDROID_LOCALES_OUT}
            | set(android_paths("strings.xml")),
        )
        for content in first.values():
            self.assertTrue(content.endswith("\n"))
            self.assertNotIn("\r", content)

    def test_main_writes_outputs_then_check_passes(self) -> None:
        self.write_sources(strings={"hello.title": simple_entry()}, info_plist={"NSLocalNetworkUsageDescription": info_plist_entry()})
        code, out, err = self.run_main()
        self.assertEqual((code, err), (0, ""))
        for rel in (i18n_gen.LOCALIZABLE_OUT, i18n_gen.INFOPLIST_OUT, i18n_gen.SWIFT_OUT):
            data = (self.root / rel).read_bytes()
            self.assertFalse(data.startswith(b"\xef\xbb\xbf"))
            self.assertNotIn(b"\r", data)
            self.assertIn(f"wrote {rel.as_posix()}", out)
        code, out, _ = self.run_main("--check")
        self.assertEqual(code, 0)
        self.assertIn("up to date", out)
        code, out, _ = self.run_main()
        self.assertEqual(code, 0)
        self.assertIn("unchanged ios/App/Generated/L10n.swift", out)

    def test_check_detects_stale_and_missing_outputs(self) -> None:
        self.write_sources(strings={"hello.title": simple_entry()}, info_plist={"NSLocalNetworkUsageDescription": info_plist_entry()})
        self.assertEqual(self.run_main()[0], 0)
        changed = simple_entry()
        changed["values"]["en"] = "Hi!"
        self.write_sources(strings={"hello.title": changed}, info_plist={"NSLocalNetworkUsageDescription": info_plist_entry()})
        (self.root / i18n_gen.INFOPLIST_OUT).unlink()
        code, _, err = self.run_main("--check")
        self.assertEqual(code, 1)
        self.assertIn("stale: ios/App/Resources/Localizable.xcstrings", err)
        self.assertIn("stale: ios/App/Generated/L10n.swift", err)
        self.assertIn("missing: ios/App/Resources/InfoPlist.xcstrings", err)
        self.assertFalse((self.root / i18n_gen.INFOPLIST_OUT).exists(), "--check must not write")

    def test_validation_errors_exit_1_without_writing(self) -> None:
        entry = simple_entry()
        del entry["values"]["ar"]
        self.write_sources(strings={"hello.title": entry})
        code, _, err = self.run_main()
        self.assertEqual(code, 1)
        self.assertIn("ar: missing translation", err)
        self.assertFalse((self.root / i18n_gen.SWIFT_OUT).exists())
        code, _, err = self.run_main("--check")
        self.assertEqual(code, 1)
        self.assertIn("ar: missing translation", err)


def remote_feature() -> dict:
    return {
        "strings": {
            "remote.power": {
                "comment": "Remote: label of the power button.",
                "values": {"en": "Power", "fr": "Marche/Arrêt", "es": "Encendido", "tr": "Güç", "ar": "التشغيل"},
            },
            "remote.dpad.up": {
                "comment": "Remote: accessibility label of the D-pad up arrow.",
                "values": {"en": "Up", "fr": "Haut", "es": "Arriba", "tr": "Yukarı", "ar": "أعلى"},
            },
            "remote.tv_count": plural_entry(),
        }
    }


REMOTE_CATALOG = Path("ios/App/Resources/Remote.xcstrings")
ANDROID_RES = Path("android/l10n/src/main/res")


def android_paths(file_name: str) -> list[Path]:
    """The five language files of one Android table, English first."""
    return [ANDROID_RES / folder / file_name for folder in ("values", "values-fr", "values-es", "values-tr", "values-ar")]
REMOTE_SWIFT = Path("ios/App/Generated/L10n+Remote.swift")


class FeatureTableTests(GeneratorTestCase):
    def test_feature_generates_its_own_table(self) -> None:
        self.write_sources(strings={"hello.title": simple_entry()}, features={"remote": remote_feature()})
        outputs, problems = i18n_gen.generate(self.root)
        self.assertEqual(problems, [])
        self.assertEqual(
            set(outputs),
            {i18n_gen.LOCALIZABLE_OUT, i18n_gen.INFOPLIST_OUT, i18n_gen.SWIFT_OUT, REMOTE_CATALOG, REMOTE_SWIFT,
             i18n_gen.ANDROID_LOCALES_OUT}
            | set(android_paths("strings.xml")) | set(android_paths("strings_remote.xml")),
        )
        swift = outputs[REMOTE_SWIFT]
        self.assertTrue(swift.startswith(
            "// Generated by tools/i18n-gen/i18n_gen.py from shared/i18n/features/remote.json. Do not edit.\n\n"
            "import Foundation\n\n"
            "extension L10n {\n"
            "    nonisolated enum Remote {\n"
        ))
        self.assertIn(
            "        /// Power\n"
            "        static var power: LocalizedStringResource {\n"
            '            LocalizedStringResource("remote.power", defaultValue: "Power", table: "Remote")\n'
            "        }\n",
            swift,
        )
        self.assertIn("        static func tvCount(_ count: Int) -> LocalizedStringResource {\n", swift)
        self.assertIn("        nonisolated enum Dpad {\n            /// Up\n            static var up: LocalizedStringResource {\n", swift)
        self.assertTrue(swift.endswith("    }\n}\n"))
        self.assertNotIn('table: "Localizable"', swift)
        self.assertEqual(sorted(json.loads(outputs[REMOTE_CATALOG])["strings"]), ["remote.dpad.up", "remote.power", "remote.tv_count"])
        self.assertEqual(sorted(json.loads(outputs[i18n_gen.LOCALIZABLE_OUT])["strings"]), ["hello.title"])
        self.assertNotIn("Remote", outputs[i18n_gen.SWIFT_OUT])

    def test_default_table_always_declares_l10n(self) -> None:
        self.write_sources(strings={})
        outputs, problems = i18n_gen.generate(self.root)
        self.assertEqual(problems, [])
        self.assertEqual(outputs[i18n_gen.SWIFT_OUT], i18n_gen.SWIFT_HEADER + "\n\nimport Foundation\n\nnonisolated enum L10n {\n}\n")

    def test_empty_feature_keeps_its_namespace(self) -> None:
        self.write_sources(strings={}, features={"paywall": {"strings": {}}})
        outputs, problems = i18n_gen.generate(self.root)
        self.assertEqual(problems, [])
        self.assertIn("extension L10n {\n    nonisolated enum Paywall {\n    }\n}\n", outputs[Path("ios/App/Generated/L10n+Paywall.swift")])
        self.assertEqual(json.loads(outputs[Path("ios/App/Resources/Paywall.xcstrings")])["strings"], {})

    def test_feature_keys_must_start_with_the_feature_name(self) -> None:
        problems = self.problems(
            strings={}, features={"remote": {"strings": {"power.button": simple_entry(), "remotes.title": simple_entry()}}}
        )
        self.assertProblem(problems, "features/remote.json: power.button", "keys in this file must start with 'remote.'")
        self.assertProblem(problems, "features/remote.json: remotes.title", "keys in this file must start with 'remote.'")

    def test_feature_file_names(self) -> None:
        for name in ("Remote", "tv-list", "tv_list", "1st", "remote.v2"):
            with self.subTest(name=name):
                shutil.rmtree(self.root / i18n_gen.FEATURES_DIR, ignore_errors=True)
                problems = self.problems(strings={}, features={name: {"strings": {}}})
                self.assertProblem(problems, f"features/{name}.json", "invalid feature file name")

    def test_reserved_feature_names(self) -> None:
        for name in ("localizable", "infoplist", "appshortcuts", "type", "self", "int", "string", "double", "l10n", "swift", "foundation"):
            with self.subTest(name=name):
                shutil.rmtree(self.root / i18n_gen.FEATURES_DIR, ignore_errors=True)
                problems = self.problems(strings={}, features={name: {"strings": {}}})
                self.assertProblem(problems, f"features/{name}.json", "reserved feature name")

    def test_default_table_must_not_use_a_feature_namespace(self) -> None:
        problems = self.problems(strings={"remote.title": simple_entry()}, features={"remote": remote_feature()})
        self.assertProblem(
            problems, "shared/i18n/strings.json: remote.title", "L10n.Remote belongs to shared/i18n/features/remote.json"
        )
        self.catalog(strings={"common.ok": simple_entry(), "remote_hint.title": simple_entry()}, features={"remote": remote_feature()})

    def test_swift_name_collisions_inside_a_feature(self) -> None:
        feature = {"strings": {"remote.tv_2": simple_entry(), "remote.tv2": simple_entry()}}
        self.assertProblem(self.problems(strings={}, features={"remote": feature}), "both become L10n.Remote.tv2")

    def test_feature_outputs_depend_only_on_their_own_json(self) -> None:
        self.write_sources(strings={"hello.title": simple_entry()}, features={"remote": remote_feature()})
        before, problems = i18n_gen.generate(self.root)
        self.assertEqual(problems, [])
        changed = simple_entry()
        changed["values"]["en"] = "Hi!"
        self.write_sources(
            strings={"hello.title": changed, "common.ok": simple_entry()},
            features={"remote": remote_feature(), "paywall": {"strings": {"paywall.title": simple_entry()}}},
        )
        after, problems = i18n_gen.generate(self.root)
        self.assertEqual(problems, [])
        self.assertEqual(before[REMOTE_CATALOG], after[REMOTE_CATALOG])
        self.assertEqual(before[REMOTE_SWIFT], after[REMOTE_SWIFT])
        self.assertNotEqual(before[i18n_gen.SWIFT_OUT], after[i18n_gen.SWIFT_OUT])

    def test_check_detects_stale_feature_outputs(self) -> None:
        self.write_sources(strings={"hello.title": simple_entry()}, features={"remote": remote_feature()})
        self.assertEqual(self.run_main()[0], 0)
        feature = remote_feature()
        feature["strings"]["remote.power"]["values"]["en"] = "Power button"
        self._write(self.root / i18n_gen.FEATURES_DIR / "remote.json", feature)
        code, _, err = self.run_main("--check")
        self.assertEqual(code, 1)
        self.assertIn("stale: ios/App/Resources/Remote.xcstrings", err)
        self.assertIn("stale: ios/App/Generated/L10n+Remote.swift", err)
        self.assertNotIn("Localizable", err)

    def test_orphaned_feature_outputs_are_reported_then_removed(self) -> None:
        self.write_sources(strings={"hello.title": simple_entry()}, features={"remote": remote_feature()})
        self.assertEqual(self.run_main()[0], 0)
        catalog_path, swift_path = self.root / REMOTE_CATALOG, self.root / REMOTE_SWIFT
        self.assertTrue(catalog_path.is_file() and swift_path.is_file())
        # Files this generator did not write are never reported or deleted.
        manual_swift = self.root / "ios/App/Generated/L10n+Manual.swift"
        manual_swift.write_text("// Written by hand.\n", encoding="utf-8", newline="\n")
        other_catalog = self.root / "ios/App/Resources/Shortcuts.xcstrings"
        other_catalog.write_text(
            json.dumps({"sourceLanguage": "en", "strings": {"Open the remote": {}}, "version": "1.0"}),
            encoding="utf-8", newline="\n",
        )
        (self.root / i18n_gen.FEATURES_DIR / "remote.json").unlink()

        code, _, err = self.run_main("--check")
        self.assertEqual(code, 1)
        self.assertIn("orphaned: ios/App/Resources/Remote.xcstrings", err)
        self.assertIn("orphaned: ios/App/Generated/L10n+Remote.swift", err)
        self.assertNotIn("Manual", err)
        self.assertNotIn("Shortcuts", err)
        self.assertTrue(catalog_path.exists(), "--check must not delete")

        code, out, _ = self.run_main()
        self.assertEqual(code, 0)
        self.assertIn("removed ios/App/Resources/Remote.xcstrings", out)
        self.assertIn("removed ios/App/Generated/L10n+Remote.swift", out)
        self.assertFalse(catalog_path.exists())
        self.assertFalse(swift_path.exists())
        self.assertTrue(manual_swift.exists())
        self.assertTrue(other_catalog.exists())
        self.assertEqual(self.run_main("--check")[0], 0)

    def test_empty_catalogs_are_removed_only_with_their_generated_swift(self) -> None:
        self.write_sources(strings={}, features={"paywall": {"strings": {}}})
        self.assertEqual(self.run_main()[0], 0)
        paywall = self.root / "ios/App/Resources/Paywall.xcstrings"
        self.assertTrue(paywall.is_file())
        # An empty catalog made in Xcode (no generated L10n+AppShortcuts.swift next to it) stays.
        xcode_catalog = self.root / "ios/App/Resources/AppShortcuts.xcstrings"
        xcode_catalog.write_text('{\n  "sourceLanguage" : "en",\n  "strings" : {\n\n  },\n  "version" : "1.0"\n}', encoding="utf-8", newline="\n")
        (self.root / i18n_gen.FEATURES_DIR / "paywall.json").unlink()

        code, _, err = self.run_main("--check")
        self.assertEqual(code, 1)
        self.assertIn("orphaned: ios/App/Resources/Paywall.xcstrings", err)
        self.assertNotIn("AppShortcuts", err)
        code, out, _ = self.run_main()
        self.assertEqual(code, 0)
        self.assertIn("removed ios/App/Resources/Paywall.xcstrings", out)
        self.assertIn("removed ios/App/Generated/L10n+Paywall.swift", out)
        self.assertFalse(paywall.exists())
        self.assertTrue(xcode_catalog.exists())

    def test_feature_flag_limits_validation_and_output(self) -> None:
        broken = {"strings": {"paywall.title": {"comment": "Paywall title.", "values": {"en": "Go premium"}}}}
        self.write_sources(strings={"hello.title": simple_entry()}, features={"remote": remote_feature(), "paywall": broken})
        ghost = self.root / "ios/App/Generated/L10n+Ghost.swift"
        ghost.parent.mkdir(parents=True, exist_ok=True)
        ghost.write_text(f"{i18n_gen.GENERATED_MARKER} from shared/i18n/features/ghost.json. Do not edit.\n", encoding="utf-8", newline="\n")

        code, _, err = self.run_main()
        self.assertEqual(code, 1)
        self.assertIn("paywall.title", err)

        code, out, err = self.run_main("--feature", "remote")
        self.assertEqual((code, err), (0, ""))
        self.assertTrue((self.root / REMOTE_SWIFT).is_file())
        self.assertFalse((self.root / i18n_gen.SWIFT_OUT).exists(), "--feature must not write the default table")
        self.assertTrue(ghost.exists(), "--feature must not clean up other features")
        self.assertEqual(self.run_main("--check", "--feature", "remote")[0], 0)

        code, _, err = self.run_main("--feature", "settings")
        self.assertEqual(code, 1)
        self.assertIn("shared/i18n/features/settings.json: file not found", err)
        code, _, err = self.run_main("--feature", "Remote")
        self.assertEqual(code, 1)
        self.assertIn("invalid feature file name", err)


class AndroidOutputTests(GeneratorTestCase):
    def outputs(self, strings=None, features=None) -> dict[Path, str]:
        self.write_sources(strings=strings, features=features)
        outputs, problems = i18n_gen.generate(self.root)
        self.assertEqual(problems, [])
        return outputs

    def test_simple_strings_in_every_language(self) -> None:
        outputs = self.outputs(strings={"hello.title": simple_entry()})
        english, french, _, _, arabic = (outputs[path] for path in android_paths("strings.xml"))
        self.assertEqual(
            english,
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<!-- Generated by tools/i18n-gen/i18n_gen.py from shared/i18n/strings.json. Do not edit. -->\n"
            "<resources>\n"
            '    <string name="hello_title">Hello!</string>\n'
            "</resources>\n",
        )
        self.assertIn(f'<string name="hello_title">Bonjour{NNBSP}!</string>', french)
        self.assertIn('<string name="hello_title">مرحبًا!</string>', arabic)

    def test_placeholders_are_positional_in_declared_order(self) -> None:
        outputs = self.outputs(strings={"common.location": two_arg_entry()})
        english, _, _, turkish, _ = (outputs[path] for path in android_paths("strings.xml"))
        self.assertIn("    <!-- args in this order: tvName (string), room (string) -->\n", english)
        self.assertIn('<string name="common_location">%1$s in %2$s</string>', english)
        self.assertIn('<string name="common_location">%2$s odasındaki %1$s</string>', turkish)
        self.assertNotIn("<!--", turkish.split("<resources>")[1])

    def test_plurals_use_every_cldr_category_of_the_language(self) -> None:
        outputs = self.outputs(features={"remote": {"strings": {"remote.tv_count": plural_entry()}}})
        english, french, _, _, arabic = (outputs[path] for path in android_paths("strings_remote.xml"))
        self.assertIn(
            '    <plurals name="remote_tv_count">\n'
            '        <item quantity="one">%1$d TV</item>\n'
            '        <item quantity="other">%1$d TVs</item>\n'
            "    </plurals>\n",
            english,
        )
        self.assertIn('<item quantity="many">%1$d de téléviseurs</item>', french)
        for category in ("zero", "one", "two", "few", "many", "other"):
            self.assertIn(f'<item quantity="{category}">', arabic)
        self.assertIn('<item quantity="zero">لا توجد أجهزة تلفاز</item>', arabic)

    def test_escaping(self) -> None:
        entry = simple_entry()
        entry["values"]["en"] = "@Home: it's \"on\" \\ 5 < 6 & 7 > 1\nnext"
        outputs = self.outputs(strings={"hello.title": entry})
        english = outputs[android_paths("strings.xml")[0]]
        self.assertIn(
            '<string name="hello_title">\\@Home: it\\\'s \\"on\\" \\\\ 5 &lt; 6 &amp; 7 &gt; 1\\nnext</string>',
            english,
        )

    def test_spaces_that_aapt2_would_collapse_or_trim_are_escaped(self) -> None:
        self.assertEqual(i18n_gen.android_value((" a  b ",), (), False), "\\u0020a\\u0020\\u0020b\\u0020")
        self.assertEqual(i18n_gen.android_value(("a b",), (), False), "a b")
        self.assertEqual(i18n_gen.android_value(("?",), (), False), "\\?")

    def test_percent_signs(self) -> None:
        self.assertEqual(i18n_gen.android_value(("50% off",), (), False), "50% off")
        count = i18n_gen.Placeholder("count")
        self.assertEqual(i18n_gen.android_value((count, "% off"), (("count", "int"),), True), "%1$d%% off")
        entry = simple_entry()
        entry["values"]["en"] = "100% free"
        english = self.outputs(strings={"hello.title": entry})[android_paths("strings.xml")[0]]
        self.assertIn('<string name="hello_title" formatted="false">100% free</string>', english)

    def test_resource_name_collisions_are_problems(self) -> None:
        other = simple_entry()
        problems = self.problems(strings={"common.tv_name": simple_entry(), "common_tv.name": other})
        self.assertProblem(problems, "common_tv.name", "Android resource 'common_tv_name'", "common.tv_name")

    def test_locales_config_lists_every_language(self) -> None:
        outputs = self.outputs(strings={"hello.title": simple_entry()})
        config = outputs[i18n_gen.ANDROID_LOCALES_OUT]
        self.assertTrue(config.startswith('<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated by'))
        for lang in ("en", "fr", "es", "tr", "ar"):
            self.assertIn(f'<locale android:name="{lang}" />', config)

    def test_feature_runs_write_only_their_own_android_files(self) -> None:
        self.write_sources(strings={"hello.title": simple_entry()}, features={"remote": remote_feature()})
        outputs, problems = i18n_gen.generate(self.root, ["remote"])
        self.assertEqual(problems, [])
        self.assertEqual(
            {path for path in outputs if path.parts[0] == "android"}, set(android_paths("strings_remote.xml"))
        )

    def test_orphaned_android_files_are_removed(self) -> None:
        self.write_sources(strings={"hello.title": simple_entry()}, features={"remote": remote_feature()})
        self.assertEqual(self.run_main()[0], 0)
        handwritten = self.root / ANDROID_RES / "values" / "strings_manual.xml"
        handwritten.write_text('<?xml version="1.0" encoding="utf-8"?>\n<resources />\n', encoding="utf-8")
        (self.root / i18n_gen.FEATURES_DIR / "remote.json").unlink()
        code, _, err = self.run_main("--check")
        self.assertEqual(code, 1)
        self.assertIn("orphaned: android/l10n/src/main/res/values-ar/strings_remote.xml", err)
        self.assertNotIn("strings_manual", err)
        self.assertEqual(self.run_main()[0], 0)
        self.assertFalse((self.root / android_paths("strings_remote.xml")[0]).exists())
        self.assertTrue(handwritten.exists())
        self.assertEqual(self.run_main("--check")[0], 0)

class HardcodedStringCheckerTests(unittest.TestCase):
    @staticmethod
    def lines(source: str) -> list[int]:
        return [finding.line for finding in checker.find_in_source(source, "View.swift")]

    def test_flags_string_literals_in_ui_calls(self) -> None:
        positives = (
            'Text("Hello")',
            'Text ( "Hello" )',
            'Button("Save") { save() }',
            'Label("Settings", systemImage: "gear")',
            'Toggle("Haptics", isOn: $on)',
            'TextField("Email", text: $email)',
            'SecureField("Code", text: $code)',
            'Link("Privacy", destination: url)',
            'Menu("More") { }',
            'Picker("TV", selection: $tv) { }',
            'Section("Devices") { }',
            '.navigationTitle("Remote")',
            'view.accessibilityLabel("Power")',
            '.accessibilityHint("Turns the TV off")',
            '.accessibilityValue("50%")',
            '.alert("Error", isPresented: $shown) { }',
            '.confirmationDialog("Delete?", isPresented: $shown) { }',
            '.help("Volume")',
            '.badge("New")',
            'Text(#"Raw "quoted""#)',
            'Text("""\nMulti-line\n""")',
            'SwiftUI.Text("Qualified")',
            'Text("Count: \\(count)")',
            'Text("")',
        )
        for source in positives:
            with self.subTest(source=source):
                self.assertEqual(self.lines(source + "\n"), [1])

    def test_allows_localized_and_verbatim_text(self) -> None:
        negatives = (
            'Text(verbatim: "192.168.1.20")',
            "Text(L10n.Hello.title)",
            "Button(L10n.Common.save) { }",
            "Text(String(localized: L10n.Hello.title))",
            ".navigationTitle(Text(L10n.Hello.title))",
            "Text(title)",
            'Image("logo")',
            'MyText("Hello")',
            'RichText("Hello")',
            'UILabel("Hello")',
            '// Text("Hello")',
            '/* Text("Hello") */',
            '/* outer /* nested */ Text("Hello") */',
            'let s = "Text(\\"Hello\\")"',
            'print("Text(\\"x\\")")',
            'let raw = #"Text("raw")"#',
            'let multi = """\nText("inside")\n"""',
            'Text("Hello") // i18n-ignore',
        )
        for source in negatives:
            with self.subTest(source=source):
                self.assertEqual(self.lines(source + "\n"), [])

    def test_reports_the_line_of_a_multi_line_call(self) -> None:
        source = (
            "struct HelloView: View {\n"
            "    var body: some View {\n"
            "        VStack {\n"
            "            Text(\n"
            '                "Hello"\n'
            "            )\n"
            "        }\n"
            "    }\n"
            "}\n"
        )
        findings = checker.find_in_source(source, "ios/App/HelloView.swift")
        self.assertEqual([(f.line, f.snippet) for f in findings], [(4, "Text(")])
        self.assertEqual(str(findings[0]), "ios/App/HelloView.swift:4: Text(")

    def test_ignore_marker_on_the_literal_line(self) -> None:
        self.assertEqual(self.lines('Text(\n    "Hello" // i18n-ignore\n)\n'), [])

    def test_crlf_line_endings(self) -> None:
        self.assertEqual(self.lines('let a = 1\r\nText("Hello")\r\n'), [2])

    def test_mask_keeps_offsets_and_lines(self) -> None:
        source = 'let a = "hello" // note\n/* b */ let b = "x\\(y)z"\n'
        masked = checker.mask_swift(source)
        self.assertEqual(len(masked), len(source))
        self.assertEqual(masked.count("\n"), source.count("\n"))
        self.assertEqual(masked, 'let a = "xxxxx"        \n        let b = "xx(y)x"\n')

    def test_scan_skips_generated_and_test_folders(self) -> None:
        files = {
            "ios/App/Features/Hello/HelloView.swift": 'Text("Hello")\n',
            "ios/App/Generated/L10n.swift": 'Text("Generated")\n',
            "ios/App/SnapshotTests/HelloTests.swift": 'Text("Test")\n',
            "ios/Packages/DesignSystem/Sources/DesignSystem/RemoteKey.swift": 'Button("Tap") { }\n',
            "ios/Packages/DesignSystem/Sources/DesignSystem/Generated/Tokens.swift": 'Text("x")\n',
            "ios/Packages/DesignSystem/Tests/DesignSystemTests/KeyTests.swift": 'Text("x")\n',
            "ios/Packages/RemoteCore/Sources/RemoteCoreTesting/Fake.swift": 'Text("x")\n',
            "ios/AppTests/HelloTests.swift": 'Text("x")\n',
            "ios/App/Features/Remote/SpeedTest/SpeedTestView.swift": 'Text(verbatim: "42 ms")\n',
        }
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for rel, source in files.items():
                path = root / rel
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(source, encoding="utf-8", newline="\n")
            findings = checker.scan(root)
            self.assertEqual(
                [(f.path, f.line) for f in findings],
                [
                    ("ios/App/Features/Hello/HelloView.swift", 1),
                    ("ios/Packages/DesignSystem/Sources/DesignSystem/RemoteKey.swift", 1),
                ],
            )
            out, err = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                code = checker.main(["--root", temporary])
            self.assertEqual(code, 1)
            self.assertIn('ios/App/Features/Hello/HelloView.swift:1: Text("Hello")', err.getvalue())

    def test_main_passes_on_a_clean_tree(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "ios/App/HelloView.swift"
            path.parent.mkdir(parents=True)
            path.write_text("Text(L10n.Hello.title)\n", encoding="utf-8", newline="\n")
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                code = checker.main(["--root", temporary])
            self.assertEqual(code, 0)
            self.assertIn("1 Swift file(s)", out.getvalue())


if __name__ == "__main__":
    unittest.main()
