#!/usr/bin/env bash
# Ad hoc signs an app archived with CODE_SIGNING_ALLOWED=NO, so that `xcodebuild -exportArchive`
# finds a signature and the app's entitlements when it re-signs for the App Store (cloud signing
# with the App Store Connect API key). The archive cannot be signed for real on the runner:
# automatic signing would need an iOS App Development profile, which Apple only creates for a
# team with registered devices, and a new development certificate per run.
#
# Usage (macOS): adhoc-sign.sh <App.app> <entitlements.plist>
#   <entitlements.plist>: the app's entitlements with every build setting expanded, from
#   `expand_entitlements.py expand`. The export keeps them in the App Store signature.
set -euo pipefail

app=$1 ent=$2
[ -d "$app" ] || { echo "::error::no app at $app"; exit 1; }
[ -f "$ent" ] || { echo "::error::no entitlements at $ent"; exit 1; }
if grep -qE '\$[({]' "$ent"; then
  echo "::error::$ent still names build settings: expand it first"; exit 1
fi
# An extension needs its own expanded entitlements (App Group, Keychain group): signing it with
# none here would make the export drop them without a word.
if [ -n "$(find "$app" -name '*.appex' -print -quit)" ]; then
  echo "::error::$(basename "$app") has app extensions: give each its expanded entitlements in adhoc-sign.sh first"
  exit 1
fi

# Inside out: nested code first (deepest paths first), then the app that holds it.
while IFS= read -r -d '' code; do
  codesign --force --sign - --timestamp=none "$code"
  echo "signed ${code#"$app"/}"
done < <(find "$app" -mindepth 1 -depth \( -name '*.framework' -o -name '*.dylib' -o -name '*.app' \) -print0)

codesign --force --sign - --timestamp=none --generate-entitlement-der --entitlements "$ent" "$app"
codesign --verify --deep --strict "$app"
echo "ad hoc signed $(basename "$app") with these entitlements:"
plutil -p "$ent"
