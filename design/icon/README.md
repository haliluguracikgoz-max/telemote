# Telemote app icon

The product owner's requirement: the name and the icon must make it obvious that Telemote is a
TV remote. The icon is therefore a TV remote, drawn so it still reads as one at 40 px.

![Preview sheet](preview.png)

## Concept

A slim, light remote, tilted 18 degrees clockwise and gently tapered toward the grip, floats over an
electric-teal to deep blue-indigo gradient. It carries the controls people recognise instantly: a
large dark D-pad ring with a white OK button and four cyan chevrons, a lit cyan power key at the
top, and the volume (+/-) and channel (up/down) rockers near the bottom. Two signal arcs fade out
from the tip, turning "a remote" into "a remote talking to the TV". Soft gradients, a visible side
edge and a soft shadow give gentle depth without baked-in gloss, so the artwork sits well under the
iOS 26 Liquid Glass treatment. Only simple geometric shapes are used: no text, letters or brand
marks, and the layout (centred power key, chevron D-pad, two parallel rockers, tapered white body)
is generic rather than any manufacturer's remote (not the Siri Remote silhouette, no Roku purple,
no LG red/magenta).

At small sizes the silhouette carries the meaning: a light tilted bar with a dark ring in its upper
half and two dark strokes below. Details (chevrons, rocker marks, power glyph) only add polish at
larger sizes and fade out cleanly.

## Files

| File | Content |
| --- | --- |
| `render_icon.py` | Deterministic Pillow renderer for every file below; design parameters at the top |
| `telemote-icon-1024.png` | Default appearance, 1024 x 1024, RGB, no alpha channel (also the App Store icon) |
| `telemote-icon-dark-1024.png` | iOS 18+ dark appearance: the remote lit in the brand gradient, transparent background |
| `telemote-icon-tinted-1024.png` | iOS 18+ tinted appearance: grayscale remote, transparent background |
| `preview.png` | Review sheet: iOS mask at 1024/180/120/87/60/40 px, light and dark wallpapers, dark and tinted appearances, palette, alternatives |
| `alt-1.png`, `alt-2.png` | Alternative concepts (not in the asset catalog) |

The renderer also writes `ios/App/Resources/Assets.xcassets/Contents.json` and
`ios/App/Resources/Assets.xcassets/AppIcon.appiconset/` (copies of the three appearance PNGs and
Xcode's single-size iOS `Contents.json`: one 1024 px universal image per appearance, `luminosity`
`dark` and `tinted` for the variants).

## Palette

Default appearance (gradients run top to bottom unless noted):

| Role | Hex |
| --- | --- |
| Background, top-left (electric teal) | `#25DCEB` |
| Background, middle (azure) | `#1E8DEB` |
| Background, bottom-right (deep blue-indigo) | `#1D2C8E` |
| Remote body | `#FFFFFF` -> `#F1F6FC` -> `#D9E5F3` |
| Remote side edge | `#A9BDDA` -> `#6A82AE` |
| D-pad ring | `#22346F` -> `#0C1537` |
| D-pad chevrons | `#86ECF8` |
| OK button | `#FFFFFF` -> `#D2DEEE` |
| Power key (accent) | `#3BE6F3` -> `#1A8FE6`, glow `#22C8F0`, glyph `#FFFFFF` |
| Rockers | `#28396F` -> `#16214B`, marks `#9DB3DA` |
| Signal arcs | `#FFFFFF` at 100 % and 62 %, fading to 40 % at the ends |
| Shadow | `#08124A` |

Dark appearance: body `#46E8F3` -> `#2AAEEB` -> `#1D6EDC`, side edge `#123E95` -> `#0A1E57`,
D-pad `#0E1838` -> `#050A1D`, chevrons `#8DF3FF`, OK `#EFFFFF` -> `#9DE9F7`, power key
`#0E1A40` -> `#060C22` with a `#7FF4FF` glyph, rockers `#0F1D4C` -> `#081232` with `#6FD8F0`
marks, arcs `#5DEBFF`.

Tinted appearance (grayscale only): body `#FFFFFF` -> `#D4D4D4`, D-pad `#323232` -> `#181818`,
chevrons `#E0E0E0`, OK `#FFFFFF` -> `#CFCFCF`, power key `#363636` -> `#1E1E1E` with a `#F2F2F2`
glyph, rockers `#3C3C3C` -> `#242424`, arcs `#E8E8E8`.

Gradients are interpolated in OKLab, so the teal-to-indigo blend stays clean in the middle. The
darkest background corner renders at about `#19267F` (hue 232 degrees): blue-indigo, not purple.

## Dark and tinted appearances

- **Dark:** built from the light icon, as Apple's guidance asks, with complementary colours and a
  transparent background so iOS draws its own dark backdrop. As in Apple's own dark icons (Mail,
  Messages), the background colour moves into the glyph: the remote is lit in the brand
  teal-to-blue gradient and its details glow cyan.
- **Tinted:** a grayscale image; iOS maps its luminance to the user's tint colour. The body is the
  brightest part (full tint), the D-pad is dark, and the OK button, chevrons and power glyph are
  light. The background is transparent so iOS supplies the tinted backdrop.
- `preview.png` only approximates the system rendering: the dark backdrop is drawn as
  `#313131` -> `#141414`, the tinted appearance uses a sample amber tint, and the rounded mask is a
  superellipse. On a device iOS renders these itself.

## Re-render

```sh
python design/icon/render_icon.py                # final quality (4x supersampling), about 15 s
python design/icon/render_icon.py --ss 2         # quick draft
python design/icon/render_icon.py --no-catalog   # leave the asset catalog untouched
```

Needs Python 3.10+ and Pillow 10.1+ only (made with Python 3.12 and Pillow 12.3). Nothing is downloaded
and no fonts are used in the icons (the preview labels use Pillow's built-in font). The output is
byte-for-byte identical between runs for a given Pillow version.

To change the design, edit the parameters at the top of `render_icon.py` (tilt, remote
proportions, signal arcs, palettes) and re-render. The remote and its arcs are fitted
automatically into the central 80 % of the canvas, and the script prints a warning if any concept
leaves that safe area. Commit the regenerated PNGs together with the script change.

## Alternatives

- **`alt-1.png`, "Graphite":** the same remote standing upright, in dark graphite (the classic
  black TV remote) with a glowing cyan D-pad ring and a lit power key, on a bright aqua-to-azure
  gradient (`#7FF3E6` -> `#2CC4F0` -> `#2A6FE6`). Calm and symmetric; the inverse palette.
- **`alt-2.png`, "Screen":** a TV with a glowing teal-to-indigo screen (`#31E2EF` -> `#1C86E6` ->
  `#2638A6`) and the white remote in front of it, pointing at the screen, on midnight indigo
  (`#1A2C78` -> `#0A1236`). The most literal "TV + remote" reading, with more detail at small sizes.

Shipping an alternative instead would need its own dark and tinted palettes in `render_icon.py`.

## Notes

- iOS 26 shows this single-size asset-catalog icon with its Liquid Glass treatment. If we later
  want the system's fully dynamic glass lighting, the same layers (background gradient, remote,
  arcs) can be rebuilt as an Icon Composer `.icon` file.
- No brand names or logos appear in any icon (spec section 12).
