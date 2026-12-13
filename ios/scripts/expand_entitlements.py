#!/usr/bin/env python3
"""The app's entitlements for the release archive, expanded the way Xcode expands them.

The release workflow archives with CODE_SIGNING_ALLOWED=NO (a real device signature would need a
development profile), so Xcode never processes the entitlements file, and the export re-signs the
app with whatever entitlements the archived app carries. Two commands fill that gap:

  expand <build settings json> <team id> <bundle id> <out.plist>
      Reads CODE_SIGN_ENTITLEMENTS from `xcodebuild -showBuildSettings -json` output, replaces
      every $(SETTING) and ${SETTING} with its value, adds application-identifier and
      com.apple.developer.team-identifier, and writes the XML plist that adhoc-sign.sh signs with.
  compare <expected.plist> <actual.plist>
      Checks the App Store signature of the exported app (`codesign -d --entitlements - --xml`):
      it keeps every expected entitlement with the same value, and it is a distribution signature
      (beta-reports-active, no get-task-allow).

Exit status 1 with an ::error:: line on any problem. Python 3 standard library only.
"""

from __future__ import annotations

import json
import os
import plistlib
import re
import sys
from typing import Any

_REFERENCE = re.compile(r"\$\(([A-Za-z_][A-Za-z0-9_]*)\)|\$\{([A-Za-z_][A-Za-z0-9_]*)\}")
_TEAM_ID = re.compile(r"^[A-Z0-9]{10}$")
# Xcode sets these from the signing team only when it signs, so unsigned build settings may lack them.
_TEAM_PREFIXES = ("AppIdentifierPrefix", "TeamIdentifierPrefix")


class EntitlementsError(Exception):
    """A problem that must stop the release."""


def target_settings(entries: Any, bundle_id: str) -> dict[str, Any]:
    """The build settings of the target that builds `bundle_id`."""
    if isinstance(entries, list):
        for entry in entries:
            settings = entry.get("buildSettings") if isinstance(entry, dict) else None
            if isinstance(settings, dict) and settings.get("PRODUCT_BUNDLE_IDENTIFIER") == bundle_id:
                return settings
    raise EntitlementsError(f"no target in the build settings builds {bundle_id}")


def expand_value(value: Any, settings: dict[str, Any]) -> Any:
    """`value` with every build setting reference replaced; a missing or empty setting is an error."""
    if isinstance(value, str):

        def replace(match: re.Match[str]) -> str:
            name = match.group(1) or match.group(2)
            resolved = settings.get(name)
            if not isinstance(resolved, str) or not resolved:
                raise EntitlementsError(f"build setting {name} is empty or undefined")
            return resolved

        expanded = _REFERENCE.sub(replace, value)
        if "$(" in expanded or "${" in expanded:
            raise EntitlementsError(f"cannot expand {value!r}")
        return expanded
    if isinstance(value, list):
        return [expand_value(item, settings) for item in value]
    if isinstance(value, dict):
        return {key: expand_value(item, settings) for key, item in value.items()}
    return value


def expand(entries: Any, team: str, bundle_id: str) -> dict[str, Any]:
    """The entitlements Xcode would sign the app with, as a dictionary."""
    if not _TEAM_ID.match(team):
        raise EntitlementsError("the team id must be 10 capital letters or digits")
    settings = dict(target_settings(entries, bundle_id))
    for name in _TEAM_PREFIXES:
        if not settings.get(name):
            settings[name] = f"{team}."
    entitlements: dict[str, Any] = {}
    source = settings.get("CODE_SIGN_ENTITLEMENTS") or ""
    if source:
        if not os.path.isabs(source):
            root = settings.get("SRCROOT")
            if not root:
                raise EntitlementsError("SRCROOT is missing from the build settings")
            source = os.path.join(root, source)
        try:
            with open(source, "rb") as handle:
                loaded = plistlib.load(handle)
        except (OSError, plistlib.InvalidFileException) as error:
            raise EntitlementsError(f"cannot read {source}: {error}") from error
        if not isinstance(loaded, dict):
            raise EntitlementsError(f"{source} is not a dictionary")
        entitlements = expand_value(loaded, settings)
    entitlements.setdefault("application-identifier", f"{team}.{bundle_id}")
    entitlements.setdefault("com.apple.developer.team-identifier", team)
    return entitlements


def _normalized(value: Any) -> Any:
    # The order of an entitlement array carries no meaning.
    return sorted(value, key=repr) if isinstance(value, list) else value


def compare(expected: dict[str, Any], actual: dict[str, Any]) -> list[str]:
    """What is wrong with the exported app's signature; empty when it is right."""
    problems = []
    for key, value in sorted(expected.items()):
        if key not in actual:
            problems.append(f"{key} is missing from the signed app")
        elif _normalized(actual[key]) != _normalized(value):
            problems.append(f"{key} is {actual[key]!r} in the signed app, expected {value!r}")
    if actual.get("get-task-allow") is True:
        problems.append("get-task-allow is true: this is not an App Store signature")
    if actual.get("beta-reports-active") is not True:
        problems.append("beta-reports-active is missing: this is not an App Store signature")
    return problems


def load_plist(path: str) -> dict[str, Any]:
    """A plist file as a dictionary; text that codesign prints before the XML is skipped."""
    with open(path, "rb") as handle:
        data = handle.read()
    start = data.find(b"<?xml")
    if start < 0:
        start = data.find(b"<plist")
    loaded = plistlib.loads(data[start:] if start > 0 else data)
    if not isinstance(loaded, dict):
        raise EntitlementsError(f"{path} is not a dictionary")
    return loaded


def _print_entitlements(title: str, entitlements: dict[str, Any]) -> None:
    print(title)
    for key, value in sorted(entitlements.items()):
        print(f"  {key} = {value!r}")


def main(argv: list[str]) -> int:
    try:
        if len(argv) == 5 and argv[0] == "expand":
            settings_path, team, bundle_id, out_path = argv[1:]
            with open(settings_path, encoding="utf-8") as handle:
                text = handle.read()
            # The JSON array, even if xcodebuild printed a notice before it.
            entries = json.loads(text[max(text.find("["), 0) :])
            entitlements = expand(entries, team, bundle_id)
            with open(out_path, "wb") as handle:
                plistlib.dump(entitlements, handle, fmt=plistlib.FMT_XML)
            _print_entitlements(f"entitlements for {bundle_id}:", entitlements)
            return 0
        if len(argv) == 3 and argv[0] == "compare":
            actual = load_plist(argv[2])
            problems = compare(load_plist(argv[1]), actual)
            for problem in problems:
                print(f"::error::{problem}")
            if problems:
                return 1
            _print_entitlements("the App Store signature keeps every entitlement:", actual)
            return 0
    except (EntitlementsError, OSError, ValueError) as error:
        print(f"::error::{error}")
        return 1
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
