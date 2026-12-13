#!/usr/bin/env bash
# Ad hoc signs an app archived with CODE_SIGNING_ALLOWED=NO, so that `xcodebuild -exportArchive`
# finds a signature and the app's entitlements when it re-signs for the App Store (cloud signing
# with the App Store Connect API key). The archive cannot be signed for real on the runner:
# automatic signing would need an iOS App Development profile, which Apple only creates for a
# team with registered devices, and a new development certificate per run.
#
# Usage (macOS): adhoc-sign.sh <App.app> <team id> <bundle id> [<project .entitlements>]
set -euo pipefail

app=$1 team=$2 bundle=$3 ent_src=${4:-}
[ -d "$app" ] || { echo "::error::no app at $app"; exit 1; }

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
ent="$tmp/app.entitlements"

# The project's entitlements (none yet in Phase 0), plus the two keys Xcode adds to every signed app.
if [ -n "$ent_src" ] && [ -f "$ent_src" ]; then
  plutil -convert xml1 -o "$ent" "$ent_src"
else
  plutil -create xml1 "$ent"
fi
/usr/libexec/PlistBuddy -c "Add :application-identifier string $team.$bundle" \
  -c "Add :com.apple.developer.team-identifier string $team" "$ent"
echo "entitlements:"
plutil -p "$ent"

# Inside out: nested code first (deepest paths first), then the app that holds it.
while IFS= read -r -d '' code; do
  codesign --force --sign - --timestamp=none "$code"
  echo "signed ${code#"$app"/}"
done < <(find "$app" -mindepth 1 -depth \( -name '*.framework' -o -name '*.dylib' -o -name '*.appex' -o -name '*.app' \) -print0)

codesign --force --sign - --timestamp=none --generate-entitlement-der --entitlements "$ent" "$app"
codesign --verify --deep --strict "$app"
echo "ad hoc signed $(basename "$app")"
