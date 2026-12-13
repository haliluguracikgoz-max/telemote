# Design tokens (single source of truth)

`tokens.json` holds Telemote's colors, spacing, radii, sizes, typography roles, motion durations
and haptic intensities. It is platform-neutral: the iOS output exists now, a Kotlin output for
Android follows in Track B.

```sh
python tools/tokens-gen/tokens_gen.py            # validate, then regenerate Tokens.swift
python tools/tokens-gen/tokens_gen.py --check    # CI: validate, fail if Tokens.swift is stale
python tools/tokens-gen/tokens_gen.py --report   # also print every contrast ratio
```

Output: `ios/Packages/DesignSystem/Sources/DesignSystem/Generated/Tokens.swift` (Foundation only,
builds on Linux). Never edit it by hand; change `tokens.json` and rerun the generator.

## Palette: "Midnight Glow"

A TV glowing in a dark room: **electric teal/cyan** light on **deep blue-indigo** night. Hues stay
at 186° (teal), 194° (cyan) and 230° (indigo), well away from purple (about 275°, reads as Roku)
and red/magenta (reads as LG). Indigo is used mostly as deep midnight backgrounds and teal as the
hero color, so the pair does not read as any TV maker's royal blue either. Red appears only as the
semantic `danger` color.

| Palette | Hex | Used for |
| --- | --- | --- |
| teal400 | `#23CEE1` | dark accent, D-pad ring, brand teal (electric) |
| teal500 | `#00B3C7` | light brand teal |
| teal600 | `#008E9E` | light D-pad ring |
| teal700 | `#007380` | light accent (white text on it: 5.57:1) |
| teal100 / teal800 | `#D6FBFF` / `#00535C` | pressed remote button glow (light / dark) |
| cyan400 / cyan600 | `#1AC9FF` / `#0095C2` | brand cyan (dark / light), gradients |
| indigo400 / indigo700 | `#5870E4` / `#1F2E7A` | brand indigo (dark / light) |
| indigo750 ... indigo950 | `#182253` ... `#060A1E` | dark surfaces, light primary text |
| slate25 ... slate700 | `#F8F9FC` ... `#29324C` | light surfaces, secondary text, separators |
| green, amber, red | | success, warning, danger (both modes) |

Semantic colors and their light / dark values are listed with their ratios by `--report`.

## Schema

```jsonc
{
  "$comment": "...",                       // keys starting with "$" are notes, ignored
  "palette": { "<name>": "#RRGGBB" },      // base colors; referenced by name below; not emitted
  "color": {
    "<name>": {
      "light": "<palette name> | #RRGGBB | #RRGGBBAA",
      "dark": "<palette name> | #RRGGBB | #RRGGBBAA",
      "description": "what the color is for"          // optional, becomes the doc comment
    }
  },
  "spacing": { "<name>": <points> },
  "radius": { "<name>": <points> },
  "size": { "<name>": <points> },
  "typography": { "<role>": { "style": "<Dynamic Type style>", "weight": "<weight>", "description": "..." } },
  "motion": { "<name>": <seconds> },
  "haptics": { "<name>": <0...1> },
  "contrastChecks": [ { "foreground": "<color>", "background": "<color>", "minimum": 3.0 } ]
}
```

- Names are lowerCamelCase (`surfaceElevated`), not Swift keywords; they become Swift names as is.
- Section order is fixed in the output; token order follows the JSON.
- Hex: `#RRGGBB` (opaque) or `#RRGGBBAA` (alpha last), case-insensitive. Swift gets `0xRRGGBBAA`.
- Typography styles: `largeTitle`, `title`, `title2`, `title3`, `headline`, `body`, `callout`,
  `subheadline`, `footnote`, `caption`, `caption2`. Weights: `regular`, `medium`, `semibold`,
  `bold`, `heavy`. Text styles keep Dynamic Type scaling; never use fixed font sizes.

### Required tokens

| Section | Names |
| --- | --- |
| color | background, surface, surfaceElevated, textPrimary, textSecondary, accent, onAccent, separator, success, warning, danger, pressedOverlay, remoteButton, remoteButtonPressed, dpadRing |
| spacing | xxs 2, xs 4, sm 8, md 12, lg 16, xl 24, xxl 32, xxxl 48 |
| radius | sm, md, lg, xl, pill |
| size | minTouchTarget (>= 44), remoteButton (>= minTouchTarget), dpadDiameter, iconSmall, iconLarge |
| typography | largeTitle, title, title2, headline, body, callout, subheadline, footnote, caption |
| motion | fast, normal, slow (seconds, > 0) |
| haptics | light, medium, strong (0...1, for `UIImpactFeedbackGenerator.impactOccurred(intensity:)`) |

Extra tokens are allowed (for example the `brand*` colors).

## Validation

- Every color has `light` and `dark`; each is a valid 6- or 8-digit hex or a known palette name.
- WCAG 2.1 contrast, checked in light and dark mode (translucent foregrounds are composited over the
  background first; backgrounds must be opaque):
  - always: `textPrimary` and `textSecondary` on `background`, `surface`, `surfaceElevated`, and
    `onAccent` on `accent`, at least 4.5:1;
  - plus every pair in `contrastChecks` (here: primary text on remote buttons 4.5:1; accent,
    D-pad ring and status colors as non-text UI 3:1).
- A failure prints every ratio, rounded down to two decimals.

## Using the tokens in Swift

`Tokens.swift` is Foundation-only; the DesignSystem package adds the platform bridges (for example a
`SwiftUI.Color` built from a `ColorToken` with a dynamic `UIColor` that picks `light` or `dark` from
the trait collection, and `Font.system(_:weight:)` from a `TypographyToken`).

```swift
Tokens.Color.accent            // ColorToken(light: 0x007380FF, dark: 0x23CEE1FF)
Tokens.Spacing.md              // 12
Tokens.Size.minTouchTarget     // 44
Tokens.Typography.headline     // TypographyToken(style: .headline, weight: .semibold)
Tokens.Motion.fast             // 0.12 s
Tokens.Haptics.medium          // 0.7
```
