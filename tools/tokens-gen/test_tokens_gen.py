"""Tests for tools/tokens-gen/tokens_gen.py.

Run all tool tests: python -m unittest discover -s tools -p "test_*.py"
Every test works on in-memory data or in a temporary directory; the repository is never touched.
"""

from __future__ import annotations

import contextlib
import copy
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

_HERE = Path(__file__).resolve().parent
if str(_HERE) not in sys.path:
    sys.path.insert(0, str(_HERE))

import tokens_gen  # noqa: E402

_BASE_TOKENS = {
    "$comment": "Test fixture.",
    "palette": {"ink": "#0A102E", "teal": "#007380", "glow": "#23CEE1"},
    "color": {
        "background": {"light": "#FFFFFF", "dark": "#000000", "description": "Screen background."},
        "surface": {"light": "#F5F5F5", "dark": "#111111"},
        "surfaceElevated": {"light": "#FFFFFF", "dark": "#1C1C1C"},
        "textPrimary": {"light": "ink", "dark": "#FFFFFF"},
        "textSecondary": {"light": "#555555", "dark": "#BBBBBB"},
        "accent": {"light": "teal", "dark": "glow"},
        "onAccent": {"light": "#FFFFFF", "dark": "#000000"},
        "separator": {"light": "#DDDDDD", "dark": "#333333"},
        "success": {"light": "#12784F", "dark": "#3DD68C"},
        "warning": {"light": "#9A5B00", "dark": "#FFB547"},
        "danger": {"light": "#C42B36", "dark": "#FF6B6B"},
        "pressedOverlay": {"light": "#0000001A", "dark": "#FFFFFF1F"},
        "remoteButton": {"light": "#FFFFFF", "dark": "#222222"},
        "remoteButtonPressed": {"light": "#EEEEEE", "dark": "#333333"},
        "dpadRing": {"light": "teal", "dark": "glow"},
    },
    "spacing": {"xxs": 2, "xs": 4, "sm": 8, "md": 12, "lg": 16, "xl": 24, "xxl": 32, "xxxl": 48},
    "radius": {"sm": 6, "md": 10, "lg": 16, "xl": 24, "pill": 999},
    "size": {"minTouchTarget": 44, "remoteButton": 64, "dpadDiameter": 248, "iconSmall": 20, "iconLarge": 28},
    "typography": {
        "largeTitle": {"style": "largeTitle", "weight": "bold", "description": "Screen titles."},
        "title": {"style": "title", "weight": "bold"},
        "title2": {"style": "title2", "weight": "semibold"},
        "headline": {"style": "headline", "weight": "semibold"},
        "body": {"style": "body", "weight": "regular"},
        "callout": {"style": "callout", "weight": "regular"},
        "subheadline": {"style": "subheadline", "weight": "regular"},
        "footnote": {"style": "footnote", "weight": "regular"},
        "caption": {"style": "caption", "weight": "medium"},
    },
    "motion": {"fast": 0.12, "normal": 0.24, "slow": 0.4},
    "haptics": {"light": 0.4, "medium": 0.7, "strong": 1.0},
}


def base_tokens() -> dict:
    return copy.deepcopy(_BASE_TOKENS)


def problems_for(data: dict) -> list[str]:
    return tokens_gen.validate(data)[1]


class ProblemAssertions(unittest.TestCase):
    def assertProblem(self, problems: list[str], *fragments: str) -> None:
        if not any(all(fragment in problem for fragment in fragments) for problem in problems):
            self.fail(f"no problem contains {fragments!r}; got:\n" + "\n".join(problems or ["(none)"]))


class ColorMathTests(unittest.TestCase):
    def test_parse_hex(self) -> None:
        self.assertEqual(tokens_gen.parse_hex("#00B3C7"), 0x00B3C7FF)
        self.assertEqual(tokens_gen.parse_hex("#0a102e14"), 0x0A102E14)
        for bad in ("00B3C7", "#00B3C", "#00B3C7F", "#GG0000", "#00B3C7FF00", "", None, 123):
            with self.subTest(value=bad):
                self.assertIsNone(tokens_gen.parse_hex(bad))

    def test_format_hex(self) -> None:
        self.assertEqual(tokens_gen.format_hex(0x00B3C7FF), "#00B3C7")
        self.assertEqual(tokens_gen.format_hex(0x0A102E14), "#0A102E14")

    def test_contrast_ratio_reference_values(self) -> None:
        self.assertAlmostEqual(tokens_gen.contrast_ratio(0x000000FF, 0xFFFFFFFF), 21.0, places=6)
        self.assertAlmostEqual(tokens_gen.contrast_ratio(0xFFFFFFFF, 0x000000FF), 21.0, places=6)
        self.assertAlmostEqual(tokens_gen.contrast_ratio(0x777777FF, 0x777777FF), 1.0, places=6)
        # #767676 on white is the classic lightest gray that passes AA (4.54:1).
        self.assertAlmostEqual(tokens_gen.contrast_ratio(0x767676FF, 0xFFFFFFFF), 4.54, places=2)
        self.assertLess(tokens_gen.contrast_ratio(0x777777FF, 0xFFFFFFFF), 4.5)

    def test_translucent_foreground_is_composited(self) -> None:
        self.assertEqual(tokens_gen.composite(0x00000080, 0xFFFFFFFF), 0x7F7F7FFF)
        self.assertAlmostEqual(
            tokens_gen.contrast_ratio(0x00000080, 0xFFFFFFFF), tokens_gen.contrast_ratio(0x7F7F7FFF, 0xFFFFFFFF)
        )

    def test_ratios_are_rounded_down(self) -> None:
        self.assertEqual(tokens_gen.format_ratio(4.4999), "4.49")
        self.assertEqual(tokens_gen.format_ratio(21.0), "21.00")


class ValidationTests(ProblemAssertions):
    def test_base_fixture_is_valid(self) -> None:
        tokens, problems = tokens_gen.validate(base_tokens())
        self.assertEqual(problems, [])
        self.assertEqual(tokens.colors["accent"].light.rgba, 0x007380FF)
        self.assertEqual(tokens.colors["accent"].light.reference, "teal")
        self.assertEqual(tokens.colors["pressedOverlay"].dark.rgba, 0xFFFFFF1F)
        self.assertEqual(len(tokens.contrast), len(tokens_gen.REQUIRED_CONTRAST) * 2)

    def test_missing_light_or_dark_value(self) -> None:
        data = base_tokens()
        del data["color"]["surface"]["dark"]
        del data["color"]["separator"]["light"]
        problems = problems_for(data)
        self.assertProblem(problems, "color.surface: missing 'dark' value")
        self.assertProblem(problems, "color.separator: missing 'light' value")

    def test_invalid_hex(self) -> None:
        for value in ("#12345", "#1234567", "#GGGGGG", "red", "123456", 0x123456):
            with self.subTest(value=value):
                data = base_tokens()
                data["color"]["separator"]["light"] = value
                problems = problems_for(data)
                self.assertTrue(
                    any(problem.startswith("color.separator.light:") for problem in problems), problems
                )

    def test_invalid_palette_hex_and_unknown_reference(self) -> None:
        data = base_tokens()
        data["palette"]["mist"] = "#EEE"
        data["color"]["accent"]["dark"] = "tealGlow"
        problems = problems_for(data)
        self.assertProblem(problems, "palette.mist: invalid hex color")
        self.assertProblem(problems, "color.accent.dark: unknown palette color 'tealGlow'")

    def test_missing_required_tokens(self) -> None:
        data = base_tokens()
        del data["color"]["dpadRing"]
        del data["spacing"]["xxxl"]
        del data["radius"]["pill"]
        del data["size"]["minTouchTarget"]
        del data["typography"]["caption"]
        del data["motion"]["slow"]
        del data["haptics"]["strong"]
        problems = problems_for(data)
        for name in ("color.dpadRing", "spacing.xxxl", "radius.pill", "size.minTouchTarget", "typography.caption",
                     "motion.slow", "haptics.strong"):
            with self.subTest(name=name):
                self.assertProblem(problems, f"{name}: required token is missing")

    def test_missing_sections(self) -> None:
        data = base_tokens()
        del data["haptics"]
        del data["typography"]
        problems = problems_for(data)
        self.assertProblem(problems, "missing 'haptics'")
        self.assertProblem(problems, "missing 'typography'")

    def test_contrast_failure_reports_the_ratio(self) -> None:
        data = base_tokens()
        data["color"]["textSecondary"]["light"] = "#BBBBBB"
        problems = problems_for(data)
        ratio = tokens_gen.format_ratio(tokens_gen.contrast_ratio(0xBBBBBBFF, 0xFFFFFFFF))
        self.assertProblem(
            problems, f"contrast textSecondary on background (light): {ratio}:1 is below 4.5:1 (#BBBBBB on #FFFFFF)"
        )
        self.assertProblem(problems, "contrast textSecondary on surfaceElevated (light)")
        self.assertFalse(any("(dark)" in problem for problem in problems), problems)

    def test_on_accent_contrast_is_checked_in_dark_mode(self) -> None:
        data = base_tokens()
        data["color"]["onAccent"]["dark"] = "#FFFFFF"
        self.assertProblem(problems_for(data), "contrast onAccent on accent (dark)")

    def test_text_primary_is_checked_on_every_surface(self) -> None:
        data = base_tokens()
        data["color"]["surface"]["dark"] = "#EEEEEE"
        problems = problems_for(data)
        self.assertProblem(problems, "contrast textPrimary on surface (dark)")
        self.assertProblem(problems, "contrast textSecondary on surface (dark)")

    def test_extra_contrast_checks(self) -> None:
        data = base_tokens()
        data["contrastChecks"] = [{"foreground": "dpadRing", "background": "background", "minimum": 7}]
        self.assertProblem(problems_for(data), "contrast dpadRing on background (light)", "is below 7:1")
        data["contrastChecks"] = [{"foreground": "glowRing", "background": "background", "minimum": 3}]
        self.assertProblem(problems_for(data), "unknown color glowRing")
        data["contrastChecks"] = [{"foreground": "accent", "background": "background", "minimum": 30}]
        self.assertProblem(problems_for(data), "'minimum' must be a number within 1...21")

    def test_translucent_background_is_rejected(self) -> None:
        data = base_tokens()
        data["color"]["surface"]["light"] = "#FFFFFF80"
        self.assertProblem(problems_for(data), "contrast textPrimary on surface (light): the background #FFFFFF80 must be opaque")

    def test_typography_validation(self) -> None:
        data = base_tokens()
        data["typography"]["title"]["style"] = "huge"
        data["typography"]["body"]["weight"] = "thin"
        problems = problems_for(data)
        self.assertProblem(problems, "typography.title.style: 'huge' is not a Dynamic Type text style")
        self.assertProblem(problems, "typography.body.weight: 'thin' is not a supported weight")

    def test_number_validation(self) -> None:
        cases = (
            ("haptics", "strong", 1.5, "within 0...1"),
            ("haptics", "light", -0.1, "within 0...1"),
            ("motion", "fast", 0, "within (0, 5] seconds"),
            ("spacing", "md", -1, "must not be negative"),
            ("spacing", "md", "12", "must be a finite number"),
            ("radius", "pill", True, "must be a finite number"),
        )
        for section, name, value, message in cases:
            with self.subTest(section=section, name=name, value=value):
                data = base_tokens()
                data[section][name] = value
                self.assertProblem(problems_for(data), f"{section}.{name}:", message)

    def test_touch_target_rules(self) -> None:
        data = base_tokens()
        data["size"]["minTouchTarget"] = 40
        self.assertProblem(problems_for(data), "size.minTouchTarget: must be at least 44 points")
        data = base_tokens()
        data["size"]["remoteButton"] = 40
        self.assertProblem(problems_for(data), "size.remoteButton: must be at least size.minTouchTarget")

    def test_names_are_validated(self) -> None:
        data = base_tokens()
        data["color"]["Background"] = {"light": "#FFFFFF", "dark": "#000000"}
        data["spacing"]["default"] = 4
        problems = problems_for(data)
        self.assertProblem(problems, "color.Background: invalid name")
        self.assertProblem(problems, "spacing.default: Swift keyword")

    def test_unknown_fields(self) -> None:
        data = base_tokens()
        data["colour"] = {}
        data["$note"] = "notes are allowed"
        data["color"]["accent"]["lite"] = "#FFFFFF"
        problems = problems_for(data)
        self.assertProblem(problems, "unknown top-level field 'colour'")
        self.assertProblem(problems, "color.accent: unknown field 'lite'")
        self.assertFalse(any("$note" in problem for problem in problems), problems)


class SwiftOutputTests(unittest.TestCase):
    def setUp(self) -> None:
        tokens, problems = tokens_gen.validate(base_tokens())
        self.assertEqual(problems, [])
        self.swift = tokens_gen.tokens_swift(tokens)

    def test_header_and_foundation_only(self) -> None:
        self.assertTrue(self.swift.startswith(tokens_gen.SWIFT_HEADER + "\n\nimport Foundation\n\n"))
        imports = [line for line in self.swift.splitlines() if line.startswith("import ")]
        self.assertEqual(imports, ["import Foundation"])
        self.assertNotIn("SwiftUI", self.swift.replace("SwiftUI `Font", ""))
        self.assertNotIn("UIKit", self.swift)
        self.assertTrue(self.swift.endswith("}\n"))
        self.assertNotIn("\r", self.swift)

    def test_public_types(self) -> None:
        for declaration in (
            "public nonisolated struct ColorToken: Sendable, Hashable {",
            "    public let light: UInt32\n",
            "    public let dark: UInt32\n",
            "    public init(light: UInt32, dark: UInt32) {",
            "public nonisolated struct TypographyToken: Sendable, Hashable {",
            "    public nonisolated enum TextStyle: String, Sendable, CaseIterable {",
            "    public nonisolated enum Weight: String, Sendable, CaseIterable {",
            "    public let style: TextStyle\n",
            "    public let weight: Weight\n",
            "    public init(style: TextStyle, weight: Weight) {",
            "public nonisolated enum Tokens {",
        ):
            with self.subTest(declaration=declaration):
                self.assertIn(declaration, self.swift)
        for style in tokens_gen.TEXT_STYLES:
            self.assertIn(f"        case {style}\n", self.swift)
        for weight in tokens_gen.WEIGHTS:
            self.assertIn(f"        case {weight}\n", self.swift)
        for namespace in ("Color", "Spacing", "Radius", "Size", "Typography", "Motion", "Haptics"):
            self.assertIn(f"    public nonisolated enum {namespace} {{\n", self.swift)

    def test_color_literals_and_docs(self) -> None:
        self.assertIn(
            "        /// Light teal (#007380), dark glow (#23CEE1).\n"
            "        public static let accent = ColorToken(light: 0x007380FF, dark: 0x23CEE1FF)\n",
            self.swift,
        )
        self.assertIn(
            "        /// Screen background. Light #FFFFFF, dark #000000.\n"
            "        public static let background = ColorToken(light: 0xFFFFFFFF, dark: 0x000000FF)\n",
            self.swift,
        )
        self.assertIn("public static let pressedOverlay = ColorToken(light: 0x0000001A, dark: 0xFFFFFF1F)", self.swift)

    def test_numbers_and_typography(self) -> None:
        for line in (
            "        public static let md: Double = 12\n",
            "        public static let pill: Double = 999\n",
            "        public static let minTouchTarget: Double = 44\n",
            "        public static let fast: Double = 0.12\n",
            "        public static let strong: Double = 1\n",
            "        /// Screen titles.\n        public static let largeTitle = TypographyToken(style: .largeTitle, weight: .bold)\n",
            "        public static let caption = TypographyToken(style: .caption, weight: .medium)\n",
        ):
            with self.subTest(line=line):
                self.assertIn(line, self.swift)
        self.assertEqual(tokens_gen.swift_number(12.0), "12")
        self.assertEqual(tokens_gen.swift_number(0.12), "0.12")
        self.assertEqual(tokens_gen.swift_color_literal(0x00B3C7FF), "0x00B3C7FF")

    def test_static_lets_of_value_types_only(self) -> None:
        self.assertNotRegex(self.swift, r"\bstatic var\b")
        self.assertNotRegex(self.swift, r"\bpublic var\b")
        self.assertNotIn("class ", self.swift)

    def test_tokens_keep_source_order(self) -> None:
        self.assertLess(self.swift.index("let xxs:"), self.swift.index("let xs:"))
        self.assertLess(self.swift.index("let background ="), self.swift.index("let dpadRing ="))


class KotlinOutputTests(unittest.TestCase):
    def setUp(self) -> None:
        tokens, problems = tokens_gen.validate(base_tokens())
        self.assertEqual(problems, [])
        self.kotlin = tokens_gen.tokens_kotlin(tokens)

    def test_header_package_and_no_imports(self) -> None:
        lines = self.kotlin.splitlines()
        self.assertEqual(lines[0], tokens_gen.KOTLIN_HEADER)
        self.assertEqual(lines[2], "package app.telemote.designsystem.generated")
        self.assertNotIn("import ", self.kotlin)
        self.assertTrue(self.kotlin.endswith("}\n"))

    def test_colors_are_argb_longs(self) -> None:
        self.assertIn("val accent: ColorToken = ColorToken(light = 0xFF007380, dark = 0xFF23CEE1)", self.kotlin)
        self.assertIn("val pressedOverlay: ColorToken = ColorToken(light = 0x1A000000, dark = 0x1FFFFFFF)", self.kotlin)
        self.assertIn("/** Screen background. Light #FFFFFF, dark #000000. */", self.kotlin)

    def test_numbers_typography_and_enums(self) -> None:
        self.assertIn("const val xxs: Double = 2.0", self.kotlin)
        self.assertIn("const val fast: Double = 0.12", self.kotlin)
        self.assertIn("/** Spacing scale in dp (iOS points). */", self.kotlin)
        self.assertIn(
            "val largeTitle: TypographyToken = TypographyToken(TypographyToken.TextStyle.LargeTitle, "
            "TypographyToken.Weight.Bold)",
            self.kotlin,
        )
        self.assertIn("        Caption2,", self.kotlin)
        self.assertIn("        Semibold,", self.kotlin)

    def test_keywords_are_escaped_and_comments_cannot_close_early(self) -> None:
        self.assertEqual(tokens_gen.kotlin_identifier("in"), "`in`")
        self.assertEqual(tokens_gen.kotlin_identifier("inset"), "inset")
        data = base_tokens()
        data["color"]["background"]["description"] = "Ends */ early."
        tokens, _ = tokens_gen.validate(data)
        self.assertNotIn("Ends */", tokens_gen.tokens_kotlin(tokens))


class DriverTests(unittest.TestCase):
    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.write_tokens(base_tokens())

    def write_tokens(self, data: dict) -> None:
        path = self.root / tokens_gen.TOKENS_FILE
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(data, indent=2), encoding="utf-8", newline="\n")

    def run_main(self, *args: str) -> tuple[int, str, str]:
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = tokens_gen.main([*args, "--root", str(self.root)])
        return code, out.getvalue(), err.getvalue()

    def test_generate_is_deterministic(self) -> None:
        first, problems, _ = tokens_gen.generate(self.root)
        self.assertEqual(problems, [])
        second, _, _ = tokens_gen.generate(self.root)
        self.assertEqual(first, second)
        self.assertEqual(list(first), [tokens_gen.SWIFT_OUT, tokens_gen.KOTLIN_OUT])

    def test_main_writes_then_check_passes(self) -> None:
        code, out, err = self.run_main()
        self.assertEqual((code, err), (0, ""))
        self.assertIn("wrote ios/Packages/DesignSystem/Sources/DesignSystem/Generated/Tokens.swift", out)
        data = (self.root / tokens_gen.SWIFT_OUT).read_bytes()
        self.assertFalse(data.startswith(b"\xef\xbb\xbf"))
        self.assertNotIn(b"\r", data)
        self.assertTrue(data.endswith(b"}\n"))
        self.assertEqual(self.run_main("--check")[0], 0)
        self.assertIn("unchanged", self.run_main()[1])

    def test_check_detects_stale_and_missing_output(self) -> None:
        code, _, err = self.run_main("--check")
        self.assertEqual(code, 1)
        self.assertIn("missing: ios/Packages/DesignSystem/Sources/DesignSystem/Generated/Tokens.swift", err)
        self.assertEqual(self.run_main()[0], 0)
        data = base_tokens()
        data["spacing"]["md"] = 13
        self.write_tokens(data)
        code, _, err = self.run_main("--check")
        self.assertEqual(code, 1)
        self.assertIn("stale: ios/Packages/DesignSystem/Sources/DesignSystem/Generated/Tokens.swift", err)
        self.assertNotIn("13", (self.root / tokens_gen.SWIFT_OUT).read_text(encoding="utf-8").split("md:")[1][:8])

    def test_contrast_failure_exits_1_and_prints_every_ratio(self) -> None:
        data = base_tokens()
        data["color"]["textSecondary"]["light"] = "#BBBBBB"
        self.write_tokens(data)
        code, _, err = self.run_main()
        self.assertEqual(code, 1)
        self.assertIn("contrast textSecondary on background (light)", err)
        self.assertIn("FAIL light textSecondary on background", err)
        self.assertIn("ok   dark  textPrimary on background: 21.00:1", err)
        self.assertFalse((self.root / tokens_gen.SWIFT_OUT).exists())
        self.assertFalse((self.root / tokens_gen.KOTLIN_OUT).exists())

    def test_report_flag_prints_ratios(self) -> None:
        code, out, _ = self.run_main("--report", "--check")
        self.assertEqual(code, 1)  # nothing written yet
        self.assertIn("ok   light onAccent on accent:", out)

    def test_invalid_json_and_missing_file(self) -> None:
        (self.root / tokens_gen.TOKENS_FILE).write_text("{ broken", encoding="utf-8", newline="\n")
        code, _, err = self.run_main()
        self.assertEqual(code, 1)
        self.assertIn("shared/design-tokens/tokens.json:1:3: invalid JSON", err)
        (self.root / tokens_gen.TOKENS_FILE).unlink()
        code, _, err = self.run_main()
        self.assertEqual(code, 1)
        self.assertIn("shared/design-tokens/tokens.json: file not found", err)


if __name__ == "__main__":
    unittest.main()
