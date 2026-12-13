# Telemote app icon

The product owner's requirement: the name and the icon must make it obvious that Telemote is a
TV remote. The icon is therefore a TV remote, drawn so it still reads as one at 40 px.

![Preview sheet](preview.png)

## Concept

A slim, light remote, tilted 18 degrees clockwise and gently tapered toward the grip, floats over an
electric-teal to deep blue-indigo gradient. It carries the controls people recognise instantly: a
large dark D-pad ring with a white OK button and four cyan chevrons, a lit cyan power key at the
top, and the volume (+/-) and channel (up/down) rockers near the bottom. Two signal arcs rise from
the tip, turning "a remote" into "a remote talking to the TV". Only simple geometric shapes are
used: no text, letters or brand marks, and the layout (centred power key, chevron D-pad, two
parallel rockers, tapered white body) is generic rather than any manufacturer's remote (not the
Siri Remote silhouette, no Roku purple, no LG red/magenta).

The Liquid Glass icon is an Icon Composer package (`AppIcon.icon` in this folder): the remote's
parts as flat layers, to which iOS 26 adds the depth (Liquid Glass highlights, shadows and
translucency). The flat artwork (`telemote-icon-1024.png`) paints that depth instead, with a side
edge and soft shadows; the website uses it.

At small sizes the silhouette carries the meaning: a light tilted bar with a dark ring in its upper
half and two dark strokes below. Details (chevrons, rocker marks, power glyph) only add polish at
larger sizes and fade out cleanly.

## Status

- The app's icon is the package: `ios/App/Resources/AppIcon.icon`, a copy of `AppIcon.icon` in
  this folder made by `render_icon.py --install`. The flat icon set (`AppIcon.appiconset`) was
  removed in the same commit; Xcode builds the icons for iOS 18 to 25 and the App Store icon from
  the package.
- The first package went into the app in `eba9f23` and stopped every iOS build in Xcode 27.2's
  asset compiler (run 49093643211): "The data couldn't be read because it isn't in the correct
  format", "Icon export exited with status 255", "Failed to create a catalog from the Icon Studio
  document". The app went back to the icon set in `717055d`.
- Cause: the package declared `"color-space-for-untagged-svg-colors": "srgb"`. In 198 `icon.json`
  files saved by Icon Composer in public GitHub repositories (GitHub code search, December 2026),
  that key is `"display-p3"` (105 files) or absent (93); every other key, type and value of our
  `icon.json` appears in them. `app-icon.yml` run 49100392188 confirmed it: the old package fails
  in `actool` and `ictool` with the build's errors, the same package without the key compiles.
  The package now declares `display-p3`, and its SVG layers hold the Display P3 coordinates of
  the same colours (`#1CDEFF` is written as `#68DBFB`), so the icon looks the same: rendered
  chevrons `#85EBF7` for the palette's `#86ECF8`. Without the key, Icon Composer reads plain SVG
  colours as sRGB. `render_icon.py` refuses any value those files do not use.
- Checks before the package went into the app: `actool` for iPhone and the simulator with no
  warnings, `ictool` renders of all six appearances (runs 49100392188, 49101474076 and, for the
  package as it landed, 49104864692), and `ios.yml` runs with the package in the app (49101471219
  and 49104867074): build and tests green, no icon warning in the build log, the icon on the iOS
  27.2 simulator's home screen as `ictool` draws it.
- Dark, tinted and clear are checked in `ictool`'s renders, not on the home screen: on iOS 26 and
  later the home screen's Default icon style stays light in dark mode, and the Dark style
  (Customize > Dark) cannot be set with `simctl`. In the dark screenshot of `ios.yml` run
  49104867074 the wallpaper was dark and Apple's own icons were still light (issue #20).

## Changing the icon

Xcode stops the whole build on a package it cannot read, so a changed package goes into the app
only after Xcode's own tools have accepted it:

1. Change the parameters in `render_icon.py` and re-render (below). Rendering writes only to this
   folder; it prints a note when the app's copy differs from the new package.
2. Push the change to a branch and run the manual workflow `.github/workflows/app-icon.yml` on it
   (`gh workflow run app-icon.yml --ref main -f ref=<branch>`): `actool` compiles every package
   under `design/icon` as an Xcode build does, `ictool` renders the six appearances as iOS 27 and
   as iOS 26 draw them, and the `app-icon` artifact holds the results.
3. Copy the package into the app with `python design/icon/render_icon.py --install`, push that to
   a branch, and run `ios.yml` (mode `test`) on it: build, tests and the home-screen screenshot
   (light; dark, tinted and clear are checked in step 2's renders, see Status).
4. When both are green, the change goes to `main` as one commit.

## Liquid Glass icon

`render_icon.py` writes `design/icon/AppIcon.icon/`: `icon.json` and one SVG per layer in
`Assets/`; `--install` copies it to `ios/App/Resources/AppIcon.icon`. Every layer covers the whole 1024 x 1024 canvas, unmasked, with flat opaque shapes and
no painted shadows or highlights; iOS draws the glass. The layers use the flat artwork's geometry:
the SVG outlines are the same circles, capsules and arcs, exact to 0.01 px. In the app, Xcode
compiles the package because its name matches the target's App Icon setting
(`ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon`).

Groups, front to back (each group is one step in depth and casts its shadow on the groups behind
it; all have specular highlights on):

| Group | Layers, front to back | Liquid Glass | Shadow | Translucency | Lighting |
| --- | --- | --- | --- | --- | --- |
| OK button | `ok` | on | neutral, 0.40 | off | individual |
| Keys | `chevrons`, `power-glyph`, `rocker-marks`, `dpad`, `power-key`, `rockers` | off for the three marks, on for the keys | chromatic (`layer-color`), 0.50 | off | individual |
| Remote | `body` | on | neutral, 0.50 | off | combined |
| Signal | `signal-1`, `signal-2` (layer opacity 0.62) | on | neutral, 0.25 | 0.25 | individual |
| Background | the icon's fill: linear gradient `#1CDEFF` -> `#202DA5`, top to bottom, from 10 % to 90 % of the height | | | | |

- The OK button has its own group, so it sits above the D-pad ring like a raised key.
- The chevrons, power glyph and rocker marks are small: their glass is off so they stay crisp at
  40 px. They share the Keys group with the keys they sit on.
- The chromatic shadow tints the white body with the colour of the keys above it (cyan under the
  power key), as the glow did in the flat artwork.
- The arcs are slightly translucent, so they read as a signal rather than solid objects.

What differs from the flat artwork:

- No painted side edge, drop shadows, rim light, inset ring around the D-pad, power-key glow or
  OK-button shadow: Apple asks for flat layers and renders these effects itself.
- The background is a two-colour gradient (Icon Composer gradients take exactly two colours),
  drawn top to bottom instead of along the flat artwork's diagonal: iOS draws the icon's fill
  that way whatever axis the package gives (see Background gradient). Its colours are a
  least-squares fit, in sRGB, of the flat artwork's three-stop OKLab gradient along the
  diagonal, so the top is the artwork's electric teal and the bottom its blue-indigo. No glow or
  vignette.
- The signal arcs are plain strokes; the outer arc has layer opacity 0.62 (the flat artwork's
  100 % and 62 %) instead of fading at the ends.

Appearances:

| Appearance | Background | Layers |
| --- | --- | --- |
| Default | the gradient above | the SVGs' own colours (palette below) |
| Dark | `system-dark`, Apple's dark gradient | body `#46E8F3` -> `#1D6EDC` (the brand gradient moves into the remote, as in the flat dark artwork); D-pad `#09112A`, power key `#0A1331`, rockers `#0B173F`; OK `#C7F4FB`; chevrons `#8DF3FF`, power glyph `#7FF4FF`, rocker marks `#6FD8F0`, arcs `#5DEBFF` |
| Tinted (mono) | set by iOS | greys: body and OK `#FFFFFF`, power glyph `#F2F2F2`, arcs `#E8E8E8`, chevrons `#E0E0E0`, rocker marks `#BDBDBD`, keys `#323232` to `#3C3C3C` |

iOS 26 derives the tinted light, tinted dark, clear light and clear dark appearances from the
mono settings. The dark and mono fills come from the flat artwork's dark and tinted palettes
(dark: the colour midway between a gradient's stops, in OKLab; mono: the lightest grey).

iOS 18 to 25 have no Liquid Glass: Xcode generates their icons from the package at build time
(see Research), so they show the same layered design, flattened.

Icon Composer (macOS Tahoe 26.4 or later) can open the package to look at it, but
`render_icon.py` is its source: change the parameters there and re-render rather than editing the
package by hand.

## Research

### The `.icon` package format

Apple does not publish the `icon.json` schema. The keys below come from files saved by Icon
Composer, as collected by community projects ([icon-composer-skill schema][giginet] (Apache-2.0),
[icon-composer-template][poliwoda] and [its notes][poliwoda-blog], [icon-composer-mcp][ethbak]
(MIT)), checked against 198 `icon.json` files in public GitHub repositories. We read them for
facts only: no code, data or artwork was copied.

- A package is a folder `<Name>.icon/` with `icon.json` and an `Assets/` folder of layer images
  (SVG or PNG), referenced by file name.
- Top level: `fill` or `fill-specializations` (a `{"linear-gradient": [colour, colour],
  "orientation": {"start": {"x", "y"}, "stop": {"x", "y"}}}` with exactly two colours, a
  `{"solid": colour}`, an `{"automatic-gradient": colour}`, or the keywords `automatic`,
  `system-light`, `system-dark`, `none`), `groups`, `supported-platforms` (`{"squares":
  "shared"}`, plus `"circles": ["watchOS"]` for Apple Watch), `color-space-for-untagged-svg-colors`
  (how plain SVG colours are read: Icon Composer writes `display-p3` or leaves the key out; the
  community schema's `srgb` is not in any saved file, and Xcode 27.2 stopped on it, see Status).
- Group: `name`, `layers`, `shadow` (`{"kind": "neutral" | "layer-color" | "none", "opacity"}`),
  `translucency` (`{"enabled", "value"}`), `specular` (true or false), `lighting` (`individual` or
  `combined`), and optionally `blur-material`, `opacity`, `blend-mode`, `hidden`, `position`.
- Layer: `name`, `image-name`, `glass` (true or false), `fill` (replaces the image's colours),
  `opacity`, and optionally `blend-mode`, `hidden`, `position` (`{"scale",
  "translation-in-points"}`, both required).
- Any property `X` can vary by appearance with `X-specializations`: a list of `{"appearance":
  "dark" | "tinted", "value": ...}` entries; an entry without `appearance` is the default.
- Colours are strings such as `"srgb:0.10980,0.87059,1.00000,1.00000"` (also `display-p3`,
  `extended-srgb`, `extended-gray`).
- Groups, and the layers within a group, are listed front to back: the first entry is on top.
- Icon Composer 2.0 adds keys (`features`, `refractivity`, `specular-highlight-placement`, and
  others) that older versions refuse to open. We write only Icon Composer 1.x keys.
- Not documented anywhere we found: whether the gradient `orientation` has y pointing down. We
  assume it does (0 is the top edge). For the icon's fill it does not matter (next section).

### Background gradient

The icon's fill is drawn top to bottom, from 10 % to 90 % of the height, whatever `orientation`
the package gives:

- `app-icon.yml` run 49101474076 compiled six copies of the package that differ only in that axis:
  (0.12, 0) to (0.88, 1), (0, 0) to (1, 1), left to right (0, 0.5) to (1, 0.5), and the vertical
  (0.5, 0) to (0.5, 1), (0.5, 0.1) to (0.5, 0.9) and (0.5, 0) to (0.5, 0.7) (Icon Composer's
  default). The `ictool` renders and the icons `actool` made for iOS 18 to 25 are byte for byte
  the same for all six. The compiled catalog does keep each axis as written.
- On the iOS 27.2 simulator's home screen (`ios.yml` run 49101471219) the icon with the
  (0.12, 0) to (0.88, 1) axis has the same colour on its left and right edges at every height,
  and its gradient runs from 10 % to 90 % of the height, like the `ictool` render.
- Icon Composer's own files agree: in the 198 saved `icon.json` files every background axis is
  vertical (x = 0.5; 69 of them the default (0.5, 0) to (0.5, 0.7)), while layer fills do use
  diagonal axes.

So the package states the axis iOS draws, (0.5, 0.1) to (0.5, 0.9) (`FILL_AXIS` in
`render_icon.py`), and `preview.png` draws it the same way. A least-squares fit of the flat
artwork for that vertical axis (`#1DB4F3` -> `#1F57BC`) would be closer on average (RMS 17
against 25 of 255) but loses both the teal top and the indigo bottom, so the fill keeps the
artwork's gradient ends. iOS 26 devices use an older icon renderer; it draws the same background
(next section).

### iOS 26 and iOS 27

`app-icon.yml` renders each appearance twice: as iOS 27 draws it and, with `ictool
--design-generation 26`, as iOS 26 does (run 49108420567). The artwork comes out the same in both:
identical shapes (the alpha masks match), the same background in the default appearance (vertical,
from 10 % to 90 % of the height; mean colour difference CIE76 delta E 1.2), and at 40 px all twelve
renders read as a remote. What differs is what each renderer adds and the package does not set:

- The glass: iOS 26 draws the layers glossier, with bevelled D-pad ring and keys, white highlights
  along the signal arcs and a soft shadow beside the remote; iOS 27 draws them flatter, with thin
  outlines (mean delta E 5.5 on the remote, mostly along the edges).
- The system fills of the other appearances: the dark background is lighter on iOS 26 (`#2E2E2E`
  to `#161616` against `#1D1D1D` to `#0F0F0F`), and the tinted and clear backgrounds shift (mean
  delta E 3 to 11).
- The contrast between the remote's body and the D-pad ring is a little lower on iOS 26 (default
  10.6:1 against 13.1:1, tinted light 3.1:1 against 3.4:1).

### Apple's guidance for iOS 26 icons

From [Creating your app icon using Icon Composer][apple-ic], [Configuring your app
icon][apple-config], the [Human Interface Guidelines: App icons][hig], the [Icon Composer
page][apple-ic-page] and the WWDC25 sessions [Say hello to the new look of app icons][wwdc220]
and [Create icons with Icon Composer][wwdc361]:

- Canvas: 1024 x 1024 px for iPhone, iPad and Mac (1088 x 1088 px for Apple Watch). Export full
  canvas, unmasked layers: the system applies the rounded mask. Keep the primary content centred.
- Source art is flat and opaque. Blurs, shadows, specular highlights, opacity, translucency and
  the background colour or gradient are set in Icon Composer, not painted into the layers: no
  "drop shadows between layers, beveled edges, blurs, glows".
- SVG whenever possible; PNG for mesh gradients and raster art. Text must be converted to
  outlines.
- At most four groups; each layer is a step in depth.
- Avoid thin lines and sharp corners; bolder shapes keep their detail at small sizes.
- iOS shows six appearances: default, dark, clear light, clear dark, tinted light and tinted dark.
  Icon Composer edits default, dark and mono; under mono it previews the clear and tinted
  appearances, which the system produces from the artwork. For dark, change the fills rather than
  reuse the light colours, on a coloured or System Dark background; for mono, make at least one
  element white.
- Before iOS 27 the specular placement options (Inside, Outside) both just turn the highlights on,
  and refraction has no visible effect. We use only the on/off switch and no refraction.

### Xcode, the iOS 18 deployment target and the asset catalog

- The `.icon` file belongs in the project, not in the asset catalog, and the target's App Icon
  setting must match its name without the extension ([Apple][apple-ic]). `ios/App` is a
  synchronized group, so the package is part of the app target as soon as it is on disk, and the
  project already set `ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon`. No project change was
  needed.
- Apple: when the minimum deployment target includes earlier releases, Xcode "automatically
  generates app icon images at build time for those releases from the Icon Composer file", and
  the package "replaces any existing icon asset catalog". Only an app that wants to keep a
  different, older icon on earlier releases should keep using an asset catalog ([Apple][apple-ic]).
- Developer forums ([1][forum-787576], [2][forum-792421], [3][forum-794028], [4][forum-799917],
  [5][forum-794485]), Xcode 26 betas to 26.4:
  - Apple DTS: the `.icon` file also produces icons for earlier iOS versions, so an asset-catalog
    icon is not required ([3][forum-794028]); Apple's sample code for alternate icons uses only
    Icon Composer files ([1][forum-787576], [4][forum-799917]).
  - With both `AppIcon.icon` and `AppIcon.appiconset`, early Xcode 26 builds could keep the
    asset-catalog icon for earlier systems: by the name match ([1][forum-787576]), or, up to Xcode
    26.0, with the undocumented `ASSETCATALOG_OTHER_FLAGS` value
    `--enable-icon-stack-fallback-generation=disabled`. Xcode 26.1 and later ignore the flag and
    use the `.icon` file for every OS version ([5][forum-794485]).
  - Beta builds that held both failed App Store validation with missing-icon errors
    ([2][forum-792421]; ITMS-90022, ITMS-90023 and ITMS-91111 in [3][forum-794028]).
- Decision: one source. The package replaced `Assets.xcassets/AppIcon.appiconset` in the same
  commit, and Xcode generates the icons for iOS 18 to 25 and the App Store icon from it. They
  show the same design (the owner wants the same icon on every version), so the name-match and
  flag workarounds are not needed. The build log shows the generated `AppIcon60x60@2x.png` and
  `AppIcon76x76@2x~ipad.png`; the compiled catalog holds the icon stack in light, dark and
  tinted, 1024 px icons in any, dark and tinted appearance, and `CFBundleIconName = AppIcon`.

### Checking an icon without a phone (macOS)

- `ictool`, inside Xcode at `Contents/Applications/Icon Composer.app/Contents/Executables/ictool`
  (formerly `icontool`), renders any appearance: `ictool AppIcon.icon --export-image
  --output-file out.png --platform iOS --rendition Default --width 1024 --height 1024 --scale 1`,
  with renditions `Default`, `Dark`, `TintedLight`, `TintedDark`, `ClearLight`, `ClearDark`
  ([Michael Tsai][mjtsai], [LabImporter #96][labimporter], [Virtual Sanity][virtualsanity]).
- `xcrun actool` compiles the package like an Xcode build does (with `--app-icon AppIcon
  --minimum-deployment-target 18.0`), and `xcrun assetutil --info Assets.car` lists the images it
  generated for earlier systems. The manual workflow `app-icon.yml` runs both tools and `ictool`
  on every package under `design/icon` and uploads the results as the `app-icon` artifact.

[apple-ic]: https://developer.apple.com/documentation/xcode/creating-your-app-icon-using-icon-composer
[apple-config]: https://developer.apple.com/documentation/xcode/configuring-your-app-icon
[hig]: https://developer.apple.com/design/human-interface-guidelines/app-icons
[apple-ic-page]: https://developer.apple.com/icon-composer/
[wwdc220]: https://developer.apple.com/videos/play/wwdc2025/220/
[wwdc361]: https://developer.apple.com/videos/play/wwdc2025/361/
[forum-787576]: https://developer.apple.com/forums/thread/787576
[forum-792421]: https://developer.apple.com/forums/thread/792421
[forum-794028]: https://developer.apple.com/forums/thread/794028
[forum-799917]: https://developer.apple.com/forums/thread/799917
[forum-794485]: https://developer.apple.com/forums/thread/794485
[giginet]: https://github.com/giginet/apple-icon-composer-skill
[poliwoda]: https://github.com/peterpoliwoda/icon-composer-template
[poliwoda-blog]: https://peterpoliwoda.me/untitled-2/
[ethbak]: https://github.com/ethbak/icon-composer-mcp
[mjtsai]: https://mjtsai.com/blog/2025/10/02/how-to-export-a-mac-icon-file-with-the-proper-margins/
[labimporter]: https://github.com/idoodler/LabImporter/pull/96
[virtualsanity]: https://www.virtualsanity.com/202507/icon-composer-notes/

## Files

| File | Content |
| --- | --- |
| `render_icon.py` | Deterministic renderer for every file below; design parameters at the top |
| `AppIcon.icon/` | The Liquid Glass icon: `icon.json` and `Assets/<layer>.svg` |
| `ios/App/Resources/AppIcon.icon/` | The app's icon: a copy of `AppIcon.icon`, made by `render_icon.py --install` after the checks (see Changing the icon) |
| `telemote-icon-1024.png` | Flat artwork, default appearance, 1024 x 1024, RGB, no alpha channel; source of the website's icons and logo (`website/build/render-images.mjs`) |
| `telemote-icon-dark-1024.png` | Flat artwork, dark appearance: the remote lit in the brand gradient, transparent background |
| `telemote-icon-tinted-1024.png` | Flat artwork, tinted appearance: grayscale remote, transparent background |
| `preview.png` | Review sheet: the glass look of every appearance (approximated) at 1024/180/120/87/60/40 px on light and dark wallpapers, the groups of the package, the flat artwork, palette, alternatives |
| `alt-1.png`, `alt-2.png` | Alternative concepts (not in the app) |

## Palette

Default appearance (gradients run top to bottom unless noted):

| Role | Hex |
| --- | --- |
| App icon background (Liquid Glass fill), top to bottom | `#1CDEFF` -> `#202DA5` |
| Flat artwork background, top-left (electric teal) | `#25DCEB` |
| Flat artwork background, middle (azure) | `#1E8DEB` |
| Flat artwork background, bottom-right (deep blue-indigo) | `#1D2C8E` |
| Remote body | `#FFFFFF` -> `#F1F6FC` -> `#D9E5F3` |
| Remote side edge (flat artwork only) | `#A9BDDA` -> `#6A82AE` |
| D-pad ring | `#22346F` -> `#0C1537` |
| D-pad chevrons | `#86ECF8` |
| OK button | `#FFFFFF` -> `#D2DEEE` |
| Power key (accent) | `#3BE6F3` -> `#1A8FE6`, glyph `#FFFFFF` (flat artwork: glow `#22C8F0`) |
| Rockers | `#28396F` -> `#16214B`, marks `#9DB3DA` |
| Signal arcs | `#FFFFFF` at 100 % and 62 % (flat artwork: fading to 40 % at the ends) |
| Shadow (flat artwork only) | `#08124A` |

Flat dark appearance: body `#46E8F3` -> `#2AAEEB` -> `#1D6EDC`, side edge `#123E95` ->
`#0A1E57`, D-pad `#0E1838` -> `#050A1D`, chevrons `#8DF3FF`, OK `#EFFFFF` -> `#9DE9F7`, power key
`#0E1A40` -> `#060C22` with a `#7FF4FF` glyph, rockers `#0F1D4C` -> `#081232` with `#6FD8F0`
marks, arcs `#5DEBFF`.

Flat tinted appearance (grayscale only): body `#FFFFFF` -> `#D4D4D4`, D-pad `#323232` ->
`#181818`, chevrons `#E0E0E0`, OK `#FFFFFF` -> `#CFCFCF`, power key `#363636` -> `#1E1E1E` with a
`#F2F2F2` glyph, rockers `#3C3C3C` -> `#242424`, arcs `#E8E8E8`.

The flat artwork interpolates its gradients in OKLab, so the teal-to-indigo blend stays clean in
the middle; its darkest background corner renders at about `#19267F` (hue 232 degrees):
blue-indigo, not purple. The SVG layers use plain gradients, as iOS draws them, and hold the
Display P3 coordinates of these sRGB colours (the package reads plain SVG colours as Display P3).

## Preview sheet

`preview.png` approximates what iOS draws, so the design can be reviewed without a Mac: glass edge
highlights and sheen, each group's shadow (neutral or chromatic) and frosted translucency, drawn
with Pillow. The dark backdrop is drawn as `#2F2F31` -> `#111112`, the clear appearances from the
mono greys over the wallpaper, the tinted appearance with a sample amber tint, and the rounded mask
as a superellipse. The simulator screenshots are the reference for the real rendering.

The flat dark and tinted PNGs are the colour reference for the package's dark and mono fills; iOS
18 to 25 show Xcode's rendering of the package, not these files.

## Re-render

```sh
python design/icon/render_icon.py            # final quality (4x supersampling), about 30 s
python design/icon/render_icon.py --ss 2     # quick draft
python design/icon/render_icon.py --install  # copy the checked package into the app
```

Needs Python 3.10+ and Pillow 10.1+ only (made with Python 3.12 and Pillow 12.3). Nothing is
downloaded and no fonts are used in the icons (the preview labels use Pillow's built-in font). The
output is byte-for-byte identical between runs for a given Pillow version; the SVGs and
`icon.json` do not depend on Pillow at all.

To change the design, edit the parameters at the top of `render_icon.py` and re-render: tilt,
remote proportions, signal arcs and palettes for both outputs, and `GLASS_FILL`, `GLASS_LAYERS`
and `GLASS_GROUPS` for the package. The remote and its arcs are fitted automatically into the
central 80 % of the canvas, and the script prints a warning if any concept leaves that safe area.
Before writing the package it checks it (one to four groups, every layer in exactly one group,
every image present, every colour and enumerated value one that Icon Composer writes, and the
background axis iOS draws) and stops on an error. Commit the regenerated PNGs and the package
together with the script change; the package goes into the app as described in Changing the
icon.

## Alternatives

- **`alt-1.png`, "Graphite":** the same remote standing upright, in dark graphite (the classic
  black TV remote) with a glowing cyan D-pad ring and a lit power key, on a bright aqua-to-azure
  gradient (`#7FF3E6` -> `#2CC4F0` -> `#2A6FE6`). Calm and symmetric; the inverse palette.
- **`alt-2.png`, "Screen":** a TV with a glowing teal-to-indigo screen (`#31E2EF` -> `#1C86E6` ->
  `#2638A6`) and the white remote in front of it, pointing at the screen, on midnight indigo
  (`#1A2C78` -> `#0A1236`). The most literal "TV + remote" reading, with more detail at small sizes.

Shipping an alternative instead would need its own layers, dark and mono fills in
`render_icon.py`.

## Notes

- No brand names or logos appear in any icon (spec section 12).
- Verification (simulator screenshots of the home screen in light and dark, build log) is
  recorded in issue #20.
