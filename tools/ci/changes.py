#!/usr/bin/env python3
"""Decide which CI jobs a change needs (Python 3 standard library only).

Reads changed file paths (one per line) on stdin, or takes --all, and prints GitHub Actions
outputs (key=value lines) for .github/workflows/ci.yml:

  generators=true|false   string/token generators, tool unit tests, hard-coded string check
  lint=true|false         SwiftLint and swift-format
  packages=A B C          Swift packages to build and test: the changed ones plus every package
                          that depends on them, directly or not (space separated, may be empty)
  mocktvs=true|false      mock TV self-tests

Many sessions push to main in parallel, so each push tests only what it can break.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
PACKAGES_DIR = "ios/Packages"
CI_FILES = ("tools/ci/", ".github/workflows/ci.yml")
_PACKAGE_DEPENDENCY = re.compile(r'\.package\(\s*path:\s*"\.\./([A-Za-z0-9_]+)"')


def package_graph(packages_dir: Path) -> dict[str, set[str]]:
    """Map each local package to the local packages it depends on."""
    graph: dict[str, set[str]] = {}
    for manifest in sorted(packages_dir.glob("*/Package.swift")):
        text = manifest.read_text(encoding="utf-8")
        graph[manifest.parent.name] = set(_PACKAGE_DEPENDENCY.findall(text))
    return graph


def with_dependents(changed: set[str], graph: dict[str, set[str]]) -> set[str]:
    """`changed` plus every package that depends on one of them, transitively."""
    result = set(changed) & set(graph)
    grew = True
    while grew:
        grew = False
        for package, dependencies in graph.items():
            if package not in result and dependencies & result:
                result.add(package)
                grew = True
    return result


def _starts(path: str, *prefixes: str) -> bool:
    return any(path == p.rstrip("/") or path.startswith(p) for p in prefixes)


def decide(paths: list[str], graph: dict[str, set[str]], run_all: bool = False) -> dict[str, str]:
    paths = [p.strip().replace("\\", "/") for p in paths if p.strip()]
    if run_all or any(_starts(p, *CI_FILES) for p in paths):
        return {
            "generators": "true",
            "lint": "true",
            "packages": " ".join(sorted(graph)),
            "mocktvs": "true",
        }

    swift = any(p.startswith("ios/") and p.endswith(".swift") for p in paths)
    generators = swift or any(
        _starts(p, "tools/i18n-gen/", "tools/tokens-gen/", "tools/play/", "shared/i18n/", "shared/design-tokens/",
                "store/play/", "android/l10n/", "android/designsystem/src/main/kotlin/app/telemote/designsystem/generated/")
        or (p.startswith("ios/App/Resources/") and p.endswith(".xcstrings"))
        for p in paths
    )
    lint = swift or any(p in ("ios/.swiftlint.yml", "ios/.swift-format") for p in paths)
    mocktvs = any(_starts(p, "tools/mock-tvs/", "shared/protocol-fixtures/", ".nvmrc") for p in paths)

    changed: set[str] = set()
    for p in paths:
        if p.startswith(PACKAGES_DIR + "/"):
            parts = p.split("/")
            if len(parts) > 3:
                changed.add(parts[2])
        elif _starts(p, "shared/protocol-fixtures/"):
            changed.add("Protocols")  # adapter tests replay these fixtures
        elif _starts(p, "shared/design-tokens/", "tools/tokens-gen/"):
            changed.add("DesignSystem")  # generated tokens live in DesignSystem
    return {
        "generators": str(generators).lower(),
        "lint": str(lint).lower(),
        "packages": " ".join(sorted(with_dependents(changed, graph))),
        "mocktvs": str(mocktvs).lower(),
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--all", action="store_true", help="select every job and package")
    parser.add_argument("--root", type=Path, default=REPO_ROOT, help="repository root (for tests)")
    args = parser.parse_args(argv)
    graph = package_graph(args.root / PACKAGES_DIR)
    paths = [] if args.all else sys.stdin.read().splitlines()
    for key, value in decide(paths, graph, run_all=args.all).items():
        print(f"{key}={value}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
