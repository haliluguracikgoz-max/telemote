# Snapshot references (#26)

`SnapshotUITests` compares the key screens with the PNG files here: welcome, sign-in, code, Apple
Ads measurement, usage sharing, local network, TV list, troubleshooting, remote, number pad,
Settings, paywall and the update screen, in en, fr, es, tr and ar, light and dark, at the default
text size (Large) and at AX3.

## Layout

`<device>-<iOS version>/<screen>-<language>-<light|dark>-<large|ax3>.png`, for example
`iPhone_18_Pro-27.2/remote-ar-dark-ax3.png`. One pixel per point (a third of the simulator's @3x
screenshot), 8-bit RGBA in sRGB. Keep only the folder of the simulator that CI uses: when the iOS
runtime or the device changes, remove the old folder in the commit that adds the new one.

## Rules (`SnapshotSettings` in `Snapshotting.swift`)

- A pixel counts as changed when one of its channels moves more than 24 out of 255; a screen fails
  when more than 0.3% of its pixels changed.
- Left out of the comparison (painted gray in the references too): the keyboard on the sign-in and
  code screens, the row of the resend countdown on the code screen, and everything above the title
  on the welcome screen (its radio waves pulse). The TV list is shot once the search has given up
  and stopped pulsing.
- A screen is shot once two screenshots in a row are equal. A screen that differs in at most 5% of
  its pixels (still settling) gets up to three more tries, a second apart, before it fails.
- ios.yml fixes the status bar (9:41, Wi-Fi, full battery) in every test run.
- The app sets light or dark itself (`--ui-appearance=`, DEBUG builds only): `XCUIDevice.appearance`
  does not switch the CI simulator.

## When the tests run

Only in snapshot runs: the snapshots commit tag (used only by the app session and the CEO, on the
newest commit of a push that touches ios.yml's paths), or ios.yml's dispatch input `snapshots`
(`compare`, or `record` to make every shot a new reference). In other runs the tests are skipped.

## Recording and accepting changes

A missing reference fails with "Recorded"; a changed screen fails with the share of changed
pixels. Either way the run's `ios-screenshots` artifact has the new shot as
`snapshot--<folder>--<name>.png`, and a changed screen also has `snapshot-diff--<folder>--<name>.png`
(the reference faded, changed pixels in magenta). Look at every shot before accepting it, then copy
the accepted ones here:

```bash
gh run download <run id> -n ios-screenshots -D /tmp/shots
for file in /tmp/shots/snapshot--*.png; do
  rest=${file##*/snapshot--}
  mkdir -p "ios/AppUITests/Snapshots/${rest%%--*}"
  cp "$file" "ios/AppUITests/Snapshots/${rest%%--*}/${rest#*--}"
done
```
