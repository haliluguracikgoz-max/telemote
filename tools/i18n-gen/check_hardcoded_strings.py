#!/usr/bin/env python3
"""Fail when Swift UI code passes a string literal where a localized string belongs.

Scans ``ios/App/**/*.swift`` and ``ios/Packages/*/Sources/**/*.swift`` (skipping ``Generated/`` and
test folders) for SwiftUI/UIKit calls whose first argument is a string literal, such as
``Text("Hello")``, ``Button("Save") {}`` or ``.navigationTitle("Settings")``. UI text must come from
the generated accessors (``Text(L10n.Hello.title)``).

Allowed: ``Text(verbatim: ...)`` for non-language data, and any line that ends with the marker
``// i18n-ignore``. String literals inside comments are ignored.

Usage::

    python tools/i18n-gen/check_hardcoded_strings.py [--root REPO_ROOT]

Exit code 1 with a ``file:line: snippet`` list when something is found. Python 3.12 standard
library only; importing this module has no side effects.

Known limit: the lexer does not understand Swift regex literals (``/"x"/``); avoid quotes in regex
literals in UI files or move them to a separate file.
"""

from __future__ import annotations

import argparse
import re
import sys
from dataclasses import dataclass
from pathlib import Path

DEFAULT_ROOT = Path(__file__).resolve().parents[2]

SCAN_GLOBS = ("ios/App/**/*.swift", "ios/Packages/*/Sources/**/*.swift")
IGNORE_MARKER = "// i18n-ignore"

UI_INITIALIZERS = (
    "Text", "Button", "Label", "Toggle", "TextField", "SecureField", "Link", "Menu", "Picker", "Section",
)
UI_MODIFIERS = (
    "navigationTitle", "accessibilityLabel", "accessibilityHint", "accessibilityValue", "alert",
    "confirmationDialog", "help", "badge",
)

# Matched against masked source (comments blanked, string contents replaced), so a quote right
# after the opening parenthesis can only be the start of a real string literal.
CALL_RE = re.compile(
    r"(?:(?<![\w.])|(?<=SwiftUI\.))(?:" + "|".join(UI_INITIALIZERS) + r")\s*\(\s*(?=#*\")"
    r"|(?:\.|(?<![\w.]))(?:" + "|".join(UI_MODIFIERS) + r")\s*\(\s*(?=#*\")"
)

_STRING_OPEN_RE = re.compile(r'(#*)("""|")')
_SKIPPED_DIR_RE = re.compile(r"Generated|Tests?|.+Tests|TestSupport|.+Testing")


@dataclass(frozen=True)
class Finding:
    path: str
    line: int
    snippet: str

    def __str__(self) -> str:
        return f"{self.path}:{self.line}: {self.snippet}"


def mask_swift(source: str) -> str:
    """Blank out comments and the contents of string literals.

    Delimiters, interpolated code (``\\(...)``) and line breaks are kept, so offsets and line
    numbers match ``source``. Handles nested block comments, multi-line and raw strings.
    """
    out = list(source)
    n = len(source)

    def blank(start: int, end: int, fill: str) -> None:
        for k in range(start, end):
            if out[k] != "\n":
                out[k] = fill

    # Context stack entries: ["code", paren_depth, is_interpolation] or ["string", hashes, multiline].
    stack: list[list] = [["code", 0, False]]
    i = 0
    while i < n:
        context = stack[-1]
        ch = source[i]
        if context[0] == "code":
            if source.startswith("//", i):
                end = source.find("\n", i)
                end = n if end == -1 else end
                blank(i, end, " ")
                i = end
                continue
            if source.startswith("/*", i):
                depth = 1
                j = i + 2
                while j < n and depth:
                    if source.startswith("/*", j):
                        depth += 1
                        j += 2
                    elif source.startswith("*/", j):
                        depth -= 1
                        j += 2
                    else:
                        j += 1
                blank(i, j, " ")
                i = j
                continue
            if ch in "\"#":
                match = _STRING_OPEN_RE.match(source, i)
                if match:
                    stack.append(["string", len(match.group(1)), match.group(2) == '"""'])
                    i = match.end()
                    continue
            if context[2]:
                if ch == "(":
                    context[1] += 1
                elif ch == ")":
                    if context[1] == 0:
                        stack.pop()  # end of the interpolation, back inside the string
                        i += 1
                        continue
                    context[1] -= 1
            i += 1
            continue
        _, hashes, multiline = context
        closer = ('"""' if multiline else '"') + "#" * hashes
        if source.startswith(closer, i):
            stack.pop()
            i += len(closer)
            continue
        escape = "\\" + "#" * hashes
        if source.startswith(escape, i):
            j = i + len(escape)
            if j < n and source[j] == "(":
                blank(i, j, "x")
                stack.append(["code", 0, True])
                i = j + 1
                continue
            blank(i, min(j + 1, n), "x")
            i = j + 1
            continue
        if ch == "\n" and not multiline:
            stack.pop()  # unterminated literal: recover at the end of the line
            i += 1
            continue
        if ch != "\n":
            out[i] = "x"
        i += 1
    return "".join(out)


def find_in_source(source: str, path: str) -> list[Finding]:
    """Return the hard-coded UI strings in one Swift file's text."""
    source = source.replace("\r\n", "\n").replace("\r", "\n")
    if source.startswith("\ufeff"):
        source = " " + source[1:]
    lines = source.split("\n")
    masked = mask_swift(source)
    findings = []
    for match in CALL_RE.finditer(masked):
        call_line = masked.count("\n", 0, match.start()) + 1
        literal_line = masked.count("\n", 0, match.end()) + 1
        if any(lines[number - 1].rstrip().endswith(IGNORE_MARKER) for number in {call_line, literal_line}):
            continue
        snippet = lines[call_line - 1].strip()
        if len(snippet) > 160:
            snippet = snippet[:157] + "..."
        findings.append(Finding(path, call_line, snippet))
    return findings


def is_skipped(rel_path: Path) -> bool:
    """Skip generated code and test folders."""
    return any(_SKIPPED_DIR_RE.fullmatch(part) for part in rel_path.parts[:-1])


def swift_files(root: Path) -> list[Path]:
    files: set[Path] = set()
    for pattern in SCAN_GLOBS:
        files.update(path for path in root.glob(pattern) if path.is_file())
    return sorted(
        (path for path in files if not is_skipped(path.relative_to(root))),
        key=lambda path: path.relative_to(root).as_posix(),
    )


def scan(root: Path) -> list[Finding]:
    findings = []
    for path in swift_files(root):
        rel = path.relative_to(root).as_posix()
        source = path.read_bytes().decode("utf-8", errors="replace")
        findings.extend(find_in_source(source, rel))
    return findings


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Find hard-coded UI strings in the iOS Swift sources.")
    parser.add_argument("--root", type=Path, default=DEFAULT_ROOT, help="repository root (default: %(default)s)")
    options = parser.parse_args(argv)
    root = options.root.resolve()
    files = swift_files(root)
    findings = scan(root)
    if findings:
        print(f"Hard-coded UI strings ({len(findings)}): use L10n accessors, Text(verbatim:) for "
              f"non-language data, or end the line with '{IGNORE_MARKER}'.", file=sys.stderr)
        for finding in findings:
            print(f"{finding}", file=sys.stderr)
        return 1
    print(f"No hard-coded UI strings in {len(files)} Swift file(s).")
    return 0


if __name__ == "__main__":
    for _stream in (sys.stdout, sys.stderr):
        if hasattr(_stream, "reconfigure"):
            _stream.reconfigure(errors="backslashreplace")
    sys.exit(main())
