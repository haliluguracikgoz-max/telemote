#!/usr/bin/env python3
"""Render the Telemote app icon: the Icon Composer package of the Liquid Glass icon (iOS 26+;
Xcode generates the flat icons for iOS 18-25 and the App Store from it), the flat artwork with
its dark and tinted appearances, two alternative concepts and a preview sheet.

Usage (from the repository root):
    python design/icon/render_icon.py            # final quality (4x supersampling)
    python design/icon/render_icon.py --ss 2     # quick draft
    python design/icon/render_icon.py --install  # copy the checked package into the app

Rendering writes only to design/icon/, never into ios/. --install renders nothing: it copies
design/icon/AppIcon.icon to ios/App/Resources/AppIcon.icon, the app's icon, once the package has
passed the checks in README.md ("Changing the icon"). Rendering writes:
    AppIcon.icon/icon.json          groups, layers, glass settings, appearance fills
    AppIcon.icon/Assets/<layer>.svg one vector layer per part of the remote, 1024 x 1024 canvas
    telemote-icon-1024.png          flat artwork, default appearance, RGB, no alpha (website)
    telemote-icon-dark-1024.png     flat artwork, dark appearance, transparent background
    telemote-icon-tinted-1024.png   flat artwork, tinted appearance, grayscale glyph
    alt-1.png, alt-2.png            alternative concepts (not used by the app)
    preview.png                     review sheet: the glass look of every appearance,
                                    approximated, at 1024/180/120/87/60/40 px

Everything is plain geometry. The PNGs are drawn with Pillow at SUPERSAMPLE x the final size and
reduced with LANCZOS; the SVG layers are written as text from the same geometry. The output is
deterministic for a given Pillow version. No fonts or bitmaps are used in the icons (the preview
sheet labels use Pillow's built-in font).
"""

from __future__ import annotations

import argparse
import json
import math
import re
import shutil
from functools import lru_cache
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

# =============================================================================
# Design parameters
# =============================================================================

ICON_SIZE = 1024            # final artwork size in px
SUPERSAMPLE = 4             # drawing scale; reduced to ICON_SIZE with LANCZOS

# Pose and fit of the main concept.
TILT_DEG = 18.0             # clockwise tilt of the remote
CONTENT_FRACTION = 0.80     # the remote + signal arcs fit in this share of the canvas
OPTICAL_OFFSET = (0.0, 0.0)  # nudge of the composition, as a fraction of the canvas

# Remote proportions, in "icon units" (px of the 1024 canvas before auto-fit).
# Positions along the remote are fractions of its length from the top tip; sizes of
# round parts are fractions of the top width.
REMOTE = {
    "length": 720.0,
    "width_top": 236.0,
    "width_bottom": 206.0,      # gentle taper toward the grip
    "corner_top": 0.44,         # corner radius / width
    "corner_bottom": 0.40,
    "thickness": 18.0,          # visible side depth (screen space, light from top-left)
    "rim": 5.0,                 # width of the edge highlight / shade
    "power_y": 0.108,
    "power_r": 0.125,
    "dpad_y": 0.338,
    "dpad_r": 0.40,
    "ok_r": 0.40,               # fraction of dpad_r
    "mark": "chevron",          # D-pad direction marks: chevron | triangle | dot | none
    "mark_r": 0.715,            # distance of the marks from the centre, fraction of dpad_r
    "mark_size": 0.24,          # width of a mark, fraction of dpad_r
    "mark_stroke": 0.11,        # chevron stroke, fraction of dpad_r
    "keys": 0,                  # round keys in a row under the D-pad: 0, 2 or 3
    "keys_y": 0.585,
    "keys_dx": 0.215,           # x offset, fraction of width_top
    "keys_r": 0.105,
    "rockers": True,            # volume / channel rockers near the bottom
    "rockers_y": (0.60, 0.85),
    "rockers_dx": 0.215,
    "rockers_w": 0.21,          # fraction of width_top
}

# Signal arcs above the remote tip (concentric with the rounded top end).
ARCS = {
    "enabled": True,
    "gap": 36.0,                # from the top edge to the first arc's centre line
    "spacing": 46.0,            # between arc centre lines
    "count": 2,
    "width": 24.0,              # stroke width
    "half_angle": 40.0,         # degrees each side of the remote's axis
    "alpha": (1.0, 0.62, 0.36),
    "end_fade": 0.40,           # opacity at the arc ends relative to the middle
}

# Palette of the default appearance. Gradient stops are (position, colour[, alpha]);
# gradients are interpolated in OKLab.
PALETTE = {
    "bg": [(0.0, "#25DCEB"), (0.46, "#1E8DEB"), (1.0, "#1D2C8E")],
    "bg_from": (0.12, 0.0),     # gradient direction, fractions of the canvas
    "bg_to": (0.88, 1.0),
    "glow": ("#FFFFFF", 0.20),  # soft light behind the remote
    "vignette": ("#0B154F", 0.28),
    "arc": "#FFFFFF",
    "shadow": "#08124A",
    "shadows": [(8, 26, 30, 0.42), (3, 10, 9, 0.25)],   # (dx, dy, blur, alpha) in icon units
    "side": [(0.0, "#A9BDDA"), (1.0, "#6A82AE")],
    "face": [(0.0, "#FFFFFF"), (0.55, "#F1F6FC"), (1.0, "#D9E5F3")],
    "face_shade": ("#4F6CA6", 0.13),    # soft shading toward the right edge (rounded top)
    "rim_light": ("#FFFFFF", 0.95),
    "rim_shade": ("#8EA5CB", 0.55),
    "well": ("#B6C7E0", 0.55),  # inset ring around the D-pad
    "power": [(0.0, "#3BE6F3"), (1.0, "#1A8FE6")],
    "power_glow": ("#22C8F0", 0.40),
    "power_glyph": "#FFFFFF",
    "dpad": [(0.0, "#22346F"), (1.0, "#0C1537")],
    "dpad_rim": ("#FFFFFF", 0.16),
    "mark": "#86ECF8",
    "ok": [(0.0, "#FFFFFF"), (1.0, "#D2DEEE")],
    "ok_shadow": ("#050B26", 0.45),
    "button": [(0.0, "#28396F"), (1.0, "#16214B")],
    "button_mark": "#9DB3DA",
}

# Dark appearance (iOS 18+): transparent background (the system draws its dark backdrop),
# the remote itself carries the brand gradient, details are lit in cyan.
PALETTE_DARK = dict(
    PALETTE,
    bg=None, glow=None, vignette=None,
    arc="#5DEBFF",
    shadow="#000000",
    shadows=[(6, 20, 26, 0.35)],
    side=[(0.0, "#123E95"), (1.0, "#0A1E57")],
    face=[(0.0, "#46E8F3"), (0.5, "#2AAEEB"), (1.0, "#1D6EDC")],
    face_shade=("#0B2C78", 0.18),
    rim_light=("#FFFFFF", 0.60),
    rim_shade=("#0B2C78", 0.45),
    well=("#0A2E7A", 0.40),
    power=[(0.0, "#0E1A40"), (1.0, "#060C22")],
    power_glow=None,
    power_glyph="#7FF4FF",
    dpad=[(0.0, "#0E1838"), (1.0, "#050A1D")],
    dpad_rim=("#5DEBFF", 0.22),
    mark="#8DF3FF",
    ok=[(0.0, "#EFFFFF"), (1.0, "#9DE9F7")],
    ok_shadow=("#000000", 0.50),
    button=[(0.0, "#0F1D4C"), (1.0, "#081232")],
    button_mark="#6FD8F0",
)

# Tinted appearance (iOS 18+): grayscale glyph on a transparent background; the system maps
# luminance to the user's tint colour, so the body is the brightest element.
PALETTE_TINTED = dict(
    PALETTE,
    bg=None, glow=None, vignette=None,
    arc="#E8E8E8",
    shadow="#000000",
    shadows=[],
    side=[(0.0, "#8C8C8C"), (1.0, "#5E5E5E")],
    face=[(0.0, "#FFFFFF"), (1.0, "#D4D4D4")],
    face_shade=("#5A5A5A", 0.12),
    rim_light=("#FFFFFF", 0.70),
    rim_shade=("#8F8F8F", 0.45),
    well=("#A8A8A8", 0.50),
    power=[(0.0, "#363636"), (1.0, "#1E1E1E")],
    power_glow=None,
    power_glyph="#F2F2F2",
    dpad=[(0.0, "#323232"), (1.0, "#181818")],
    dpad_rim=("#FFFFFF", 0.14),
    mark="#E0E0E0",
    ok=[(0.0, "#FFFFFF"), (1.0, "#CFCFCF")],
    ok_shadow=("#000000", 0.45),
    button=[(0.0, "#3C3C3C"), (1.0, "#242424")],
    button_mark="#BDBDBD",
)

# Liquid Glass icon: the Icon Composer package of the app (iOS 26+). Its layers are the parts of
# the flat artwork without the baked-in depth (side edge, drop shadows, rim light, wells, glows):
# the system draws real glass highlights, shadows and translucency for each group.
#
# Background: the icon's fill. Icon Composer gradients take exactly two colours; these two are a
# least-squares fit (sRGB) of the flat artwork's three-stop OKLab gradient along its diagonal axis.
# iOS draws the fill top to bottom whatever axis icon.json gives (FILL_AXIS), so the colours run
# from the top to the bottom of the icon.
#
# FILL_AXIS: Xcode 27.2's export (ictool, and actool's icons for iOS 18 to 25 and the App Store)
# and the iOS 27 home screen draw the fill from 10 % to 90 % of the height for every axis tried
# (README.md, "Background gradient"). The package states that axis, so a renderer that does read
# it draws the same icon.
FILL_AXIS = ((0.5, 0.1), (0.5, 0.9))   # unit canvas coordinates, y down
GLASS_FILL = {
    "colours": ("#1CDEFF", "#202DA5"),
    "start": FILL_AXIS[0],
    "stop": FILL_AXIS[1],
    "dark": "system-dark",          # Apple's dark gradient for the dark appearance
}

# How Icon Composer reads the plain colours of the SVG layers. Documents saved by Icon Composer
# say "display-p3" or leave the key out; "srgb" stopped Xcode 27.2's icon export (README.md,
# "Status"). The SVGs therefore hold the Display P3 coordinates of the palette's sRGB colours.
SVG_COLOUR_SPACE = "display-p3"

# Layers. "palette" names an entry of PALETTE (the SVG's own colours: default appearance),
# PALETTE_DARK (dark appearance: its OKLab midpoint as a solid fill; with dark_gradient the
# first and last colours as a gradient) and PALETTE_TINTED (mono, which iOS turns into the
# tinted and clear appearances: its lightest colour). Small details stay solid (glass off) so
# they stay crisp at 40 px.
GLASS_LAYERS = {
    "ok": {"palette": "ok", "glass": True},
    "chevrons": {"palette": "mark", "glass": False},
    "power-glyph": {"palette": "power_glyph", "glass": False},
    "rocker-marks": {"palette": "button_mark", "glass": False},
    "dpad": {"palette": "dpad", "glass": True},
    "power-key": {"palette": "power", "glass": True},
    "rockers": {"palette": "button", "glass": True},
    "body": {"palette": "face", "glass": True, "dark_gradient": True},
    "signal-1": {"palette": "arc", "glass": True, "opacity": ARCS["alpha"][0]},
    "signal-2": {"palette": "arc", "glass": True, "opacity": ARCS["alpha"][1]},
}

# Groups, front to back (Icon Composer draws the first entry on top, and lists a group's layers
# front to back too; at most four groups). Each group is one step in depth and casts its shadow
# on everything behind it. shadow: (kind, opacity), kind neutral | layer-color | none
# (layer-color lets the cyan power key glow onto the body); translucency: None (opaque) or 0-1;
# lighting: individual (each layer is its own piece of glass) | combined.
GLASS_GROUPS = [
    {"name": "OK button", "layers": ["ok"], "shadow": ("neutral", 0.40),
     "translucency": None, "specular": True, "lighting": "individual"},
    {"name": "Keys",
     "layers": ["chevrons", "power-glyph", "rocker-marks", "dpad", "power-key", "rockers"],
     "shadow": ("layer-color", 0.50), "translucency": None, "specular": True,
     "lighting": "individual"},
    {"name": "Remote", "layers": ["body"], "shadow": ("neutral", 0.50),
     "translucency": None, "specular": True, "lighting": "combined"},
    {"name": "Signal", "layers": ["signal-1", "signal-2"], "shadow": ("neutral", 0.25),
     "translucency": 0.25, "specular": True, "lighting": "individual"},
]

# Alternative 1, "Graphite": an upright dark remote (the classic black remote) with a glowing
# cyan D-pad ring, on a bright aqua-to-azure background.
ALT1_TILT_DEG = 0.0
ALT1_REMOTE = dict(REMOTE, dpad_style="ring", mark_r=0.60, mark_size=0.20, mark_stroke=0.095)
ALT1_PALETTE = dict(
    PALETTE,
    bg=[(0.0, "#7FF3E6"), (0.5, "#2CC4F0"), (1.0, "#2A6FE6")],
    bg_from=(0.0, 0.0), bg_to=(0.75, 1.0),
    glow=("#FFFFFF", 0.26),
    vignette=("#0B3A8F", 0.20),
    shadow="#06306B",
    shadows=[(0, 28, 34, 0.40), (0, 10, 10, 0.25)],
    side=[(0.0, "#0E131F"), (1.0, "#05070D")],
    face=[(0.0, "#3A465E"), (0.5, "#262F43"), (1.0, "#151A28")],
    face_shade=("#000000", 0.20),
    rim_light=("#FFFFFF", 0.30),
    rim_shade=("#000000", 0.35),
    well=None,
    power=[(0.0, "#55F5FF"), (1.0, "#1BB8EE")],
    power_glow=("#43F0FF", 0.45),
    power_glyph="#0A1426",
    dpad=[(0.0, "#141A28"), (1.0, "#0A0E18")],
    dpad_ring="#43F0FF",
    dpad_rim=("#FFFFFF", 0.10),
    mark="#9FB8D8",
    ok=[(0.0, "#FFFFFF"), (1.0, "#CDEFFF")],
    ok_shadow=("#000000", 0.55),
    button=[(0.0, "#4A5670"), (1.0, "#2C3448")],
    button_mark="#C3CFE4",
)

# Alternative 2, "Screen": a TV with a glowing screen, the remote in front of it,
# on a midnight-indigo background.
ALT2_PALETTE = dict(
    PALETTE,
    bg=[(0.0, "#1A2C78"), (1.0, "#0A1236")],
    bg_from=(0.0, 0.0), bg_to=(0.35, 1.0),
    glow=("#3FD8FF", 0.16),
    vignette=("#050A24", 0.30),
    shadows=[(6, 22, 26, 0.55), (2, 8, 8, 0.30)],
    shadow="#020617",
)
ALT2_TV = {
    "centre": (-46.0, -128.0),   # icon units from the canvas centre
    "size": (700.0, 420.0),
    "radius": 44.0,
    "bezel": 21.0,
    "bezel_colour": [(0.0, "#1B2550"), (1.0, "#0A0F26")],
    "screen": [(0.0, "#31E2EF"), (0.5, "#1C86E6"), (1.0, "#2638A6")],
    "glare": ("#FFFFFF", 0.10),
    "stand": [(0.0, "#1B2550"), (1.0, "#0A0F26")],
    "neck": (68.0, 56.0),        # width, height below the TV
    "foot": (300.0, 22.0),       # width, height; its bottom is the stand's bottom
}
ALT2_REMOTE = dict(REMOTE, length=560.0, width_top=184.0, width_bottom=162.0, thickness=15.0)
# The remote sits in front of the TV's lower-right corner and points back at the screen.
ALT2_REMOTE_POSE = {"centre": (232.0, 118.0), "tilt": -20.0, "scale": 1.0}

# Preview sheet colours (not part of the icon).
SYSTEM_DARK_PREVIEW = [(0.0, "#2F2F31"), (1.0, "#111112")]  # approximation of "system-dark"
TINT_PREVIEW = "#F5B94A"                                     # sample tint for the tinted mock-up

# Approximation of the system's Liquid Glass rendering, for preview.png only (lengths in icon px).
GLASS_PREVIEW = {
    "ss": 2,                    # supersampling (at most --ss)
    "edge": 3.2,                # width of the specular rim
    "rim_top": 0.60,            # rim light on the edges facing the light (top left)
    "rim_bottom": 0.28,         # and on the opposite edges
    "sheen": 0.10,              # soft light over the upper part of a glass layer
    "shadow_blur": 10.0,
    "shadow_dy": 8.0,
    "frost_blur": 14.0,         # blur of what shows through translucent glass
}

# Output names.
HERE = Path(__file__).resolve().parent
# Rendering writes the package here. Only --install copies it into the app, after the checks in
# README.md ("Changing the icon"): Xcode stops the whole build on a package it cannot read.
ICON_PACKAGE = HERE / "AppIcon.icon"
APP_ICON_PACKAGE = HERE.parent.parent / "ios" / "App" / "Resources" / "AppIcon.icon"
MAIN_PNG = "telemote-icon-1024.png"
DARK_PNG = "telemote-icon-dark-1024.png"
TINTED_PNG = "telemote-icon-tinted-1024.png"


# =============================================================================
# Colour helpers
# =============================================================================

def rgba(colour, alpha=None):
    """'#RRGGBB' | '#RRGGBBAA' | tuple -> (r, g, b, a) with 0-255 ints."""
    if isinstance(colour, str):
        h = colour.lstrip("#")
        r, g, b = int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)
        a = int(h[6:8], 16) if len(h) == 8 else 255
    else:
        r, g, b = colour[:3]
        a = colour[3] if len(colour) > 3 else 255
    if alpha is not None:
        a = round(255 * alpha)
    return (r, g, b, a)


def _to_linear(v):
    return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4


def _to_srgb(v):
    v = min(1.0, max(0.0, v))
    return 12.92 * v if v <= 0.0031308 else 1.055 * v ** (1 / 2.4) - 0.055


def _inverse3(m):
    (a, b, c), (d, e, f), (g, h, i) = m
    det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
    adjugate = [[e * i - f * h, c * h - b * i, b * f - c * e],
                [f * g - d * i, a * i - c * g, c * d - a * f],
                [d * h - e * g, b * g - a * h, a * e - b * d]]
    return [[v / det for v in row] for row in adjugate]


def _mat_vec(m, v):
    return tuple(sum(m[r][k] * v[k] for k in range(3)) for r in range(3))


def _rgb_to_xyz(primaries, white=(0.3127, 0.3290)):
    """Linear RGB -> CIE XYZ matrix from the xy chromaticities of the primaries (D65 white)."""
    m = [[(x / y, 1.0, (1 - x - y) / y)[row] for x, y in primaries] for row in range(3)]
    wx, wy = white
    scale = _mat_vec(_inverse3(m), (wx / wy, 1.0, (1 - wx - wy) / wy))
    return [[m[r][c] * scale[c] for c in range(3)] for r in range(3)]


_SRGB_TO_XYZ = _rgb_to_xyz(((0.640, 0.330), (0.300, 0.600), (0.150, 0.060)))
_XYZ_TO_P3 = _inverse3(_rgb_to_xyz(((0.680, 0.320), (0.265, 0.690), (0.150, 0.060))))
SRGB_TO_DISPLAY_P3 = [[sum(_XYZ_TO_P3[r][k] * _SRGB_TO_XYZ[k][c] for k in range(3))
                       for c in range(3)] for r in range(3)]


def to_display_p3(colour):
    """An sRGB colour as 8-bit Display P3 coordinates: the same colour (P3 uses the sRGB curve)."""
    r, g, b, a = rgba(colour)
    linear = _mat_vec(SRGB_TO_DISPLAY_P3, tuple(_to_linear(v / 255) for v in (r, g, b)))
    return tuple(round(255 * _to_srgb(v)) for v in linear) + (a,)


def to_oklab(c):
    r, g, b = (_to_linear(x / 255) for x in c[:3])
    l = 0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b
    m = 0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b
    s = 0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b
    l, m, s = (math.copysign(abs(x) ** (1 / 3), x) for x in (l, m, s))
    return (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s)


def from_oklab(lab):
    L, a, b = lab
    l = (L + 0.3963377774 * a + 0.2158037573 * b) ** 3
    m = (L - 0.1055613458 * a - 0.0638541728 * b) ** 3
    s = (L - 0.0894841775 * a - 1.2914855480 * b) ** 3
    r = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s
    g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s
    bl = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
    return tuple(round(255 * _to_srgb(x)) for x in (r, g, bl))


def gradient_lut(stops, space="oklab"):
    """Gradient stops -> four 256-entry lookup tables (R, G, B, A), interpolated in OKLab, or
    in gamma-encoded sRGB (as SVG and Core Graphics do) with space="srgb"."""
    pts = []
    for stop in stops:
        col = rgba(stop[1], stop[2] if len(stop) > 2 else None)
        pts.append((stop[0], to_oklab(col) if space == "oklab" else col[:3], col[3]))
    luts = ([], [], [], [])
    for i in range(256):
        t = i / 255
        if t <= pts[0][0]:
            lab, a = pts[0][1], pts[0][2]
        elif t >= pts[-1][0]:
            lab, a = pts[-1][1], pts[-1][2]
        else:
            for (t0, l0, a0), (t1, l1, a1) in zip(pts, pts[1:]):
                if t0 <= t <= t1:
                    u = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
                    lab = tuple(x + (y - x) * u for x, y in zip(l0, l1))
                    a = a0 + (a1 - a0) * u
                    break
        rgb = from_oklab(lab) if space == "oklab" else tuple(round(v) for v in lab)
        for lut, v in zip(luts, (*rgb, round(a))):
            lut.append(v)
    return luts


# =============================================================================
# Paints: produce an RGBA tile for a box (x0, y0, x1, y1) of the canvas
# =============================================================================

class Solid:
    def __init__(self, colour, alpha=None):
        self.colour = rgba(colour, alpha)

    def render(self, box):
        return Image.new("RGBA", (box[2] - box[0], box[3] - box[1]), self.colour)


class _Gradient:
    def __init__(self, stops, space="oklab"):
        self.luts = gradient_lut(stops, space)

    def render(self, box):
        t = self.tmask(box)
        return Image.merge("RGBA", [t.point(lut) for lut in self.luts])


class Linear(_Gradient):
    """Linear gradient from p0 (t = 0) to p1 (t = 1), canvas px."""

    RAMP = 16384

    def __init__(self, p0, p1, stops, space="oklab"):
        super().__init__(stops, space)
        self.p0, self.p1 = p0, p1

    def tmask(self, box):
        x0, y0, x1, y1 = box
        w, h = x1 - x0, y1 - y0
        dx, dy = self.p1[0] - self.p0[0], self.p1[1] - self.p0[1]
        d2 = dx * dx + dy * dy
        a, b = dx / d2, dy / d2
        c = ((x0 - self.p0[0]) * dx + (y0 - self.p0[1]) * dy) / d2
        corners = (c, c + a * w, c + b * h, c + a * w + b * h)
        span = max(corners) - min(corners)
        tmin, tmax = min(corners) - 0.02 * span - 1e-6, max(corners) + 0.02 * span + 1e-6
        n = self.RAMP
        vals = []
        for i in range(n):
            t = min(1.0, max(0.0, tmin + (tmax - tmin) * i / (n - 1)))
            v = int(255 * t + 0.5)
            vals += (v, v)
        ramp = Image.new("L", (2, n))
        ramp.putdata(vals)
        k = (n - 1) / (tmax - tmin)
        return ramp.transform((w, h), Image.Transform.AFFINE,
                              (0, 0, 1.0, a * k, b * k, (c - tmin) * k + 0.5),
                              resample=Image.Resampling.BILINEAR)


@lru_cache(maxsize=1)
def _radial_base(m=512):
    """L image: 0 at the centre, 255 at radius m/2 - 2 and beyond."""
    r = m / 2 - 2
    c = m / 2
    data = bytearray(m * m)
    for y in range(m):
        dy2 = (y + 0.5 - c) ** 2
        row = y * m
        for x in range(m):
            d = math.sqrt((x + 0.5 - c) ** 2 + dy2) / r
            data[row + x] = 255 if d >= 1 else int(d * 255 + 0.5)
    return Image.frombytes("L", (m, m), bytes(data))


class Radial(_Gradient):
    """Elliptical radial gradient: t = 0 at the centre, 1 at the ellipse (rx, ry, angle)."""

    def __init__(self, centre, rx, ry, stops, angle=0.0):
        super().__init__(stops)
        self.c, self.rx, self.ry = centre, rx, ry
        self.angle = math.radians(angle)

    def tmask(self, box):
        base = _radial_base()
        m = base.size[0]
        r = m / 2 - 2
        x0, y0, x1, y1 = box
        ca, sa = math.cos(self.angle), math.sin(self.angle)
        ox, oy = x0 - self.c[0], y0 - self.c[1]
        data = (r * ca / self.rx, r * sa / self.rx, m / 2 + r * (ox * ca + oy * sa) / self.rx,
                -r * sa / self.ry, r * ca / self.ry, m / 2 + r * (-ox * sa + oy * ca) / self.ry)
        return base.transform((x1 - x0, y1 - y0), Image.Transform.AFFINE, data,
                              resample=Image.Resampling.BILINEAR, fillcolor=255)


# =============================================================================
# Canvas and geometry
# =============================================================================

class Canvas:
    """RGBA drawing surface. Shapes are polygons in canvas px; masks are built per element
    inside the element's bounding box, then the paint is composited through the mask."""

    def __init__(self, size):
        self.size = size
        self.img = Image.new("RGBA", (size, size), (0, 0, 0, 0))

    def _box(self, pts, pad):
        xs = [p[0] for p in pts]
        ys = [p[1] for p in pts]
        return (max(0, int(math.floor(min(xs) - pad))), max(0, int(math.floor(min(ys) - pad))),
                min(self.size, int(math.ceil(max(xs) + pad))),
                min(self.size, int(math.ceil(max(ys) + pad))))

    def mask(self, shapes, blur=0.0):
        """Full-canvas L mask of shapes [(points, 0|255), ...] drawn in order."""
        m = Image.new("L", (self.size, self.size), 0)
        d = ImageDraw.Draw(m)
        for pts, value in shapes:
            d.polygon(pts, fill=value)
        return m.filter(ImageFilter.GaussianBlur(blur)) if blur else m

    def fill(self, shapes, paint, opacity=1.0, blur=0.0, clip=None):
        """Composite `paint` through the mask of `shapes` (255 adds, 0 cuts)."""
        add = [p for pts, value in shapes if value for p in pts]
        if not add:
            return
        box = self._box(add, 3 * blur + 2)
        w, h = box[2] - box[0], box[3] - box[1]
        if w <= 0 or h <= 0:
            return
        m = Image.new("L", (w, h), 0)
        d = ImageDraw.Draw(m)
        for pts, value in shapes:
            d.polygon([(x - box[0], y - box[1]) for x, y in pts], fill=value)
        if blur:
            m = m.filter(ImageFilter.GaussianBlur(blur))
        if clip is not None:
            m = ImageChops.multiply(m, clip.crop(box))
        layer = paint.render(box)
        alpha = ImageChops.multiply(layer.getchannel("A"), m)
        if opacity < 1.0:
            alpha = alpha.point([int(v * opacity + 0.5) for v in range(256)])
        layer.putalpha(alpha)
        self.img.alpha_composite(layer, (box[0], box[1]))

    def paint_all(self, paint, opacity=1.0):
        s = self.size
        self.fill([([(0, 0), (s, 0), (s, s), (0, s)], 255)], paint, opacity)


class Xf:
    """Local units -> canvas px: rotate clockwise by angle, scale, translate."""

    def __init__(self, ox, oy, angle=0.0, scale=1.0):
        self.ox, self.oy, self.s = ox, oy, scale
        a = math.radians(angle)
        self.c, self.sn = math.cos(a), math.sin(a)

    def p(self, x, y):
        return (self.ox + self.s * (x * self.c - y * self.sn),
                self.oy + self.s * (x * self.sn + y * self.c))

    def pts(self, seq):
        return [self.p(x, y) for x, y in seq]


def circle_pts(cx, cy, r, n=200):
    return [(cx + r * math.cos(2 * math.pi * i / n), cy + r * math.sin(2 * math.pi * i / n))
            for i in range(n)]


def convex_hull(points):
    pts = sorted(set(points))
    if len(pts) <= 2:
        return pts

    def cross(o, a, b):
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])

    lower, upper = [], []
    for p in pts:
        while len(lower) >= 2 and cross(lower[-2], lower[-1], p) <= 0:
            lower.pop()
        lower.append(p)
    for p in reversed(pts):
        while len(upper) >= 2 and cross(upper[-2], upper[-1], p) <= 0:
            upper.pop()
        upper.append(p)
    return lower[:-1] + upper[:-1]


def capsule(p0, p1, r, n=96):
    return convex_hull(circle_pts(p0[0], p0[1], r, n) + circle_pts(p1[0], p1[1], r, n))


def rrect(x0, y0, x1, y1, r, n=48):
    r = min(r, (x1 - x0) / 2, (y1 - y0) / 2)
    pts = []
    for cx, cy, a0 in ((x1 - r, y0 + r, -90), (x1 - r, y1 - r, 0), (x0 + r, y1 - r, 90),
                       (x0 + r, y0 + r, 180)):
        for i in range(n + 1):
            a = math.radians(a0 + 90 * i / n)
            pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    return pts


def arc_band(cx, cy, r, width, a0, a1, n=240):
    """Annular arc (centre-line radius r) from angle a0 to a1 (degrees, y down, a1 > a0),
    with round caps."""
    ro, ri, rc = r + width / 2, r - width / 2, width / 2
    steps = max(12, int(n * (a1 - a0) / 360))
    cap = 24
    pts = []
    for i in range(steps + 1):
        a = math.radians(a0 + (a1 - a0) * i / steps)
        pts.append((cx + ro * math.cos(a), cy + ro * math.sin(a)))
    e = math.radians(a1)
    ex, ey = cx + r * math.cos(e), cy + r * math.sin(e)
    for i in range(1, cap):
        a = e + math.pi * i / cap
        pts.append((ex + rc * math.cos(a), ey + rc * math.sin(a)))
    for i in range(steps + 1):
        a = math.radians(a1 - (a1 - a0) * i / steps)
        pts.append((cx + ri * math.cos(a), cy + ri * math.sin(a)))
    s = math.radians(a0)
    sx, sy = cx + r * math.cos(s), cy + r * math.sin(s)
    for i in range(1, cap):
        a = s + math.pi + math.pi * i / cap
        pts.append((sx + rc * math.cos(a), sy + rc * math.sin(a)))
    return pts


def shift(pts, dx, dy):
    return [(x + dx, y + dy) for x, y in pts]


def bbox_of(pts):
    xs = [p[0] for p in pts]
    ys = [p[1] for p in pts]
    return min(xs), min(ys), max(xs), max(ys)


# =============================================================================
# The remote
# =============================================================================

def body_outline(g):
    length, wt, wb = g["length"], g["width_top"], g["width_bottom"]
    rt, rb = g["corner_top"] * wt, g["corner_bottom"] * wb
    top, bot = -length / 2, length / 2
    pts = []
    for cx, cy, r in ((-wt / 2 + rt, top + rt, rt), (wt / 2 - rt, top + rt, rt),
                      (-wb / 2 + rb, bot - rb, rb), (wb / 2 - rb, bot - rb, rb)):
        pts += circle_pts(cx, cy, r, 240)
    return convex_hull(pts)


def arcs_geometry(g, a):
    """Signal arcs as (points, alpha, end_left, end_right) in local units, concentric with
    the rounded top end."""
    if not a or not a.get("enabled"):
        return []
    wt = g["width_top"]
    cy = -g["length"] / 2 + wt / 2
    out = []
    for k in range(a["count"]):
        r = wt / 2 + a["gap"] + k * a["spacing"]
        a0, a1 = -90 - a["half_angle"], -90 + a["half_angle"]
        pts = arc_band(0.0, cy, r, a["width"], a0, a1)
        ends = [(r * math.cos(math.radians(x)), cy + r * math.sin(math.radians(x)))
                for x in (a0, a1)]
        out.append((pts, a["alpha"][k], ends[0], ends[1]))
    return out


def side_offset(g, scale):
    t = g["thickness"] * scale
    return (0.28 * t, t)


def chevron_strokes(cx, cy, direction, dist, size, stroke):
    """A chevron pointing along `direction` (degrees, y down) as two strokes (p0, p1, radius)."""
    d = math.radians(direction)
    ux, uy = math.cos(d), math.sin(d)
    px, py = -uy, ux
    depth = size * 0.5          # 90 degree opening
    apex = (cx + (dist + depth / 2) * ux, cy + (dist + depth / 2) * uy)
    base = (cx + (dist - depth / 2) * ux, cy + (dist - depth / 2) * uy)
    left = (base[0] + px * size / 2, base[1] + py * size / 2)
    right = (base[0] - px * size / 2, base[1] - py * size / 2)
    return [(apex, left, stroke / 2), (apex, right, stroke / 2)]


def chevron(cx, cy, direction, dist, size, stroke):
    """Two capsules forming a chevron pointing along `direction` (degrees, y down)."""
    return [capsule(a, b, r, 48)
            for a, b, r in chevron_strokes(cx, cy, direction, dist, size, stroke)]


def triangle(cx, cy, direction, dist, size):
    d = math.radians(direction)
    ux, uy = math.cos(d), math.sin(d)
    px, py = -uy, ux
    depth = size * 0.62
    rr = size * 0.12
    apex = (cx + (dist + depth / 2 - rr) * ux, cy + (dist + depth / 2 - rr) * uy)
    base = (cx + (dist - depth / 2 + rr) * ux, cy + (dist - depth / 2 + rr) * uy)
    half = size / 2 - rr * 1.6
    pts = []
    for q in (apex, (base[0] + px * half, base[1] + py * half),
              (base[0] - px * half, base[1] - py * half)):
        pts += circle_pts(q[0], q[1], rr, 48)
    return [convex_hull(pts)]


def draw_remote(cv, xf, g, pal, arcs=None):
    u = xf.s
    length, wt = g["length"], g["width_top"]
    top = -length / 2

    def grad_v(cx, cy, r, stops):      # gradient across a round part, top to bottom on screen
        return Linear((xf.p(cx, cy)[0], xf.p(cx, cy)[1] - r * u),
                      (xf.p(cx, cy)[0], xf.p(cx, cy)[1] + r * u), stops)

    def disc(cx, cy, r):
        return xf.pts(circle_pts(cx, cy, r, 256))

    # Signal arcs, behind everything else; they fade toward their ends.
    for pts, alpha, end0, end1 in arcs_geometry(g, arcs):
        fade = arcs.get("end_fade", 1.0)
        stops = [(0.0, pal["arc"], fade), (0.5, pal["arc"], 1.0), (1.0, pal["arc"], fade)]
        cv.fill([(xf.pts(pts), 255)], Linear(xf.p(*end0), xf.p(*end1), stops), opacity=alpha)

    body = xf.pts(body_outline(g))

    # Drop shadows.
    for dx, dy, blur, alpha in pal.get("shadows") or ():
        cv.fill([(shift(body, dx * u, dy * u), 255)], Solid(pal["shadow"]), opacity=alpha,
                blur=blur * u)

    # Thickness (Minkowski sum of the convex body with the side offset).
    ox, oy = side_offset(g, u)
    side = convex_hull(body + shift(body, ox, oy))
    p_top, p_bot = xf.p(0, top), xf.p(0, -top)
    cv.fill([(side, 255)], Linear(p_top, (p_bot[0] + ox, p_bot[1] + oy), pal["side"]))

    # Face, soft cross shading (reads as a gently rounded top), edge light.
    cv.fill([(body, 255)], Linear(p_top, p_bot, pal["face"]))
    clip = cv.mask([(body, 255)])
    if pal.get("face_shade"):
        col, alpha = pal["face_shade"]
        ymid = top + 0.5 * length
        cv.fill([(body, 255)], Linear(xf.p(-wt / 2, ymid), xf.p(wt / 2, ymid),
                                      [(0.0, col, 0.0), (0.45, col, 0.0), (1.0, col, alpha)]))
    k = g["rim"] * u
    if pal.get("rim_light"):
        col, alpha = pal["rim_light"]
        cv.fill([(body, 255), (shift(body, 0.55 * k, 1.0 * k), 0)], Solid(col), opacity=alpha,
                blur=0.35 * k, clip=clip)
    if pal.get("rim_shade"):
        col, alpha = pal["rim_shade"]
        cv.fill([(body, 255), (shift(body, -0.55 * k, -1.0 * k), 0)], Solid(col), opacity=alpha,
                blur=0.5 * k, clip=clip)

    # Power key (with a soft "lit" halo when the palette asks for one).
    pr = g["power_r"] * wt
    pcx, pcy = 0.0, top + g["power_y"] * length
    if pal.get("power_glow"):
        col, alpha = pal["power_glow"]
        cv.fill([(disc(pcx, pcy, pr * 1.18), 255)], Solid(col), opacity=alpha,
                blur=0.30 * pr * u, clip=clip)
    elif pal.get("well"):
        col, alpha = pal["well"]
        cv.fill([(disc(pcx, pcy, pr * 1.16), 255)], Solid(col), opacity=alpha)
    cv.fill([(disc(pcx, pcy, pr), 255)], grad_v(pcx, pcy, pr, pal["power"]))
    gs = 0.16 * pr
    ring = arc_band(pcx, pcy, 0.47 * pr, gs, -90 + 44, 270 - 44, 160)
    bar = capsule((pcx, pcy - 0.66 * pr), (pcx, pcy - 0.16 * pr), gs / 2, 48)
    cv.fill([(xf.pts(ring), 255), (xf.pts(bar), 255)], Solid(pal["power_glyph"]))

    # D-pad.
    dr = g["dpad_r"] * wt
    dcx, dcy = 0.0, top + g["dpad_y"] * length
    if pal.get("well"):
        col, alpha = pal["well"]
        cv.fill([(disc(dcx, dcy, dr * 1.075), 255)], Solid(col), opacity=alpha)
    cv.fill([(disc(dcx, dcy, dr), 255)], grad_v(dcx, dcy, dr, pal["dpad"]))
    if g.get("dpad_style") == "ring" and pal.get("dpad_ring"):
        ring_w = 0.15 * dr
        band = (disc(dcx, dcy, dr * 0.93), 255), (disc(dcx, dcy, dr * 0.93 - ring_w), 0)
        cv.fill(list(band), Solid(pal["dpad_ring"]), opacity=0.55, blur=0.10 * dr * u)
        cv.fill(list(band), Solid(pal["dpad_ring"]))
    if pal.get("dpad_rim"):
        col, alpha = pal["dpad_rim"]
        d0 = disc(dcx, dcy, dr)
        cv.fill([(d0, 255), (shift(d0, 0, 0.05 * dr * u), 0)], Solid(col), opacity=alpha)
    style = g.get("mark", "chevron")
    for direction in (-90, 0, 90, 180):
        if style == "chevron":
            parts = chevron(dcx, dcy, direction, g["mark_r"] * dr, g["mark_size"] * dr,
                            g["mark_stroke"] * dr)
        elif style == "triangle":
            parts = triangle(dcx, dcy, direction, g["mark_r"] * dr, g["mark_size"] * dr)
        elif style == "dot":
            a = math.radians(direction)
            parts = [circle_pts(dcx + g["mark_r"] * dr * math.cos(a),
                                dcy + g["mark_r"] * dr * math.sin(a), g["mark_stroke"] * dr, 64)]
        else:
            parts = []
        if parts:
            cv.fill([(xf.pts(p), 255) for p in parts], Solid(pal["mark"]))
    orr = g["ok_r"] * dr
    col, alpha = pal["ok_shadow"]
    cv.fill([(shift(disc(dcx, dcy, orr), 0, 0.10 * orr * u), 255)], Solid(col), opacity=alpha,
            blur=0.14 * orr * u)
    cv.fill([(disc(dcx, dcy, orr), 255)], grad_v(dcx, dcy, orr, pal["ok"]))

    # Row of round keys.
    kr = g["keys_r"] * wt
    ky = top + g["keys_y"] * length
    columns = {0: (), 2: (-1, 1), 3: (-1, 0, 1)}[g.get("keys", 2)]
    for sx in columns:
        kx = sx * g["keys_dx"] * wt
        cv.fill([(disc(kx, ky, kr), 255)], grad_v(kx, ky, kr, pal["button"]))

    # Volume and channel rockers.
    if g.get("rockers"):
        rw = g["rockers_w"] * wt
        y0, y1 = (top + f * length for f in g["rockers_y"])
        for sx in (-1, 1):
            rx = sx * g["rockers_dx"] * wt
            pill = xf.pts(capsule((rx, y0 + rw / 2), (rx, y1 - rw / 2), rw / 2, 96))
            cv.fill([(pill, 255)], Linear(xf.p(rx, y0), xf.p(rx, y1), pal["button"]))
        ms = 0.085 * rw   # mark stroke
        ml = 0.30 * rw    # mark half length
        lx = -g["rockers_dx"] * wt
        ya, yb = y0 + 0.24 * (y1 - y0), y1 - 0.24 * (y1 - y0)
        marks = [capsule((lx - ml, ya), (lx + ml, ya), ms, 32),
                 capsule((lx, ya - ml), (lx, ya + ml), ms, 32),
                 capsule((lx - ml, yb), (lx + ml, yb), ms, 32)]
        rx = g["rockers_dx"] * wt
        marks += chevron(rx, ya + ml * 0.1, -90, 0, 2 * ml, 2 * ms)
        marks += chevron(rx, yb - ml * 0.1, 90, 0, 2 * ml, 2 * ms)
        cv.fill([(xf.pts(p), 255) for p in marks], Solid(pal["button_mark"]))


def remote_extent(g, arcs, tilt, scale=1.0):
    """Bounding box of the remote (+ thickness + arcs) in icon units, rotated, around (0, 0)."""
    xf = Xf(0, 0, tilt, scale)
    pts = xf.pts(body_outline(g))
    ox, oy = side_offset(g, scale)
    pts += shift(pts, ox, oy)
    for arc, *_ in arcs_geometry(g, arcs):
        pts += xf.pts(arc)
    return bbox_of(pts)


def check_safe_area(name, box):
    """Warn when important content leaves the central CONTENT_FRACTION of the canvas."""
    lo = ICON_SIZE * (1 - CONTENT_FRACTION) / 2 - 0.5
    hi = ICON_SIZE - lo
    if min(box[0], box[1]) < lo or max(box[2], box[3]) > hi:
        print(f"warning: {name} content {tuple(round(v) for v in box)} leaves the safe area "
              f"{lo:.0f}..{hi:.0f}")


# =============================================================================
# Compositions
# =============================================================================

def draw_background(cv, pal):
    s = cv.size
    if not pal.get("bg"):
        return
    (fx, fy), (tx, ty) = pal["bg_from"], pal["bg_to"]
    cv.paint_all(Linear((fx * s, fy * s), (tx * s, ty * s), pal["bg"]))
    if pal.get("glow"):
        col, alpha = pal["glow"]
        cv.paint_all(Radial((0.40 * s, 0.34 * s), 0.62 * s, 0.62 * s,
                            [(0.0, col, alpha), (0.55, col, alpha * 0.35), (1.0, col, 0.0)]))
    if pal.get("vignette"):
        col, alpha = pal["vignette"]
        cv.paint_all(Radial((0.50 * s, 0.46 * s), 0.78 * s, 0.78 * s,
                            [(0.0, col, 0.0), (0.6, col, 0.0), (1.0, col, alpha)]))


def finish(cv, opaque):
    """Reduce the supersampled canvas to ICON_SIZE (premultiplied, LANCZOS)."""
    img = cv.img.convert("RGBa").resize((ICON_SIZE, ICON_SIZE), Image.Resampling.LANCZOS)
    img = img.convert("RGBA")
    return img.convert("RGB") if opaque else img


def render_remote_icon(pal, g=REMOTE, arcs=ARCS, tilt=TILT_DEG, ss=SUPERSAMPLE):
    s = ICON_SIZE * ss
    cv = Canvas(s)
    draw_background(cv, pal)
    x0, y0, x1, y1 = remote_extent(g, arcs, tilt)
    scale = CONTENT_FRACTION * ICON_SIZE / max(x1 - x0, y1 - y0)
    cx = ICON_SIZE * (0.5 + OPTICAL_OFFSET[0]) - scale * (x0 + x1) / 2
    cy = ICON_SIZE * (0.5 + OPTICAL_OFFSET[1]) - scale * (y0 + y1) / 2
    check_safe_area("remote", (cx + scale * x0, cy + scale * y0, cx + scale * x1, cy + scale * y1))
    draw_remote(cv, Xf(cx * ss, cy * ss, tilt, scale * ss), g, pal, arcs)
    return finish(cv, opaque=bool(pal.get("bg")))


def render_alt2(ss=SUPERSAMPLE):
    """Alternative 2: TV with a glowing screen, the remote in front of it."""
    pal, tv = ALT2_PALETTE, ALT2_TV
    s = ICON_SIZE * ss
    cv = Canvas(s)
    draw_background(cv, pal)
    u = ss
    c0 = ICON_SIZE / 2
    xf = Xf((c0 + tv["centre"][0]) * u, (c0 + tv["centre"][1]) * u, 0.0, u)
    w, h = tv["size"]
    r, b = tv["radius"], tv["bezel"]
    outer = xf.pts(rrect(-w / 2, -h / 2, w / 2, h / 2, r))
    screen = xf.pts(rrect(-w / 2 + b, -h / 2 + b, w / 2 - b, h / 2 - b, r - b * 0.6))
    # Stand: a neck under the TV and a foot overlapping the neck's lower end.
    (nw, nh), (fw, fh) = tv["neck"], tv["foot"]
    stand_bottom = h / 2 + nh + fh * 0.5
    neck = xf.pts(rrect(-nw / 2, h / 2 - 4, nw / 2, h / 2 + nh, 6))
    foot = xf.pts(rrect(-fw / 2, stand_bottom - fh, fw / 2, stand_bottom, fh / 2))
    cv.fill([(shift(outer, 0, 18 * u), 255)], Solid(pal["shadow"]), opacity=0.55, blur=26 * u)
    cv.fill([(neck, 255), (foot, 255)], Linear(xf.p(0, h / 2), xf.p(0, stand_bottom),
                                               tv["stand"]))
    cv.fill([(outer, 255)], Linear(xf.p(0, -h / 2), xf.p(0, h / 2), tv["bezel_colour"]))
    cv.fill([(outer, 255), (shift(outer, 0, 3 * u), 0)], Solid("#FFFFFF"), opacity=0.22)
    cv.fill([(screen, 255)], Linear(xf.p(-w / 2, -h / 2), xf.p(w / 2, h / 2), tv["screen"]))
    clip = cv.mask([(screen, 255)])
    col, alpha = tv["glare"]
    glare = xf.pts([(-w / 2 + 40, -h / 2), (-w / 2 + 300, -h / 2), (-w / 2 + 60, h / 2),
                    (-w / 2 - 200, h / 2)])
    cv.fill([(glare, 255)], Solid(col), opacity=alpha, clip=clip)
    cv.fill([(screen, 255)], Radial(xf.p(-w / 2, -h / 2), w * 0.9, h * 1.2,
                                    [(0.0, "#FFFFFF", 0.16), (1.0, "#FFFFFF", 0.0)]), clip=clip)
    pose = ALT2_REMOTE_POSE
    rx, ry = c0 + pose["centre"][0], c0 + pose["centre"][1]
    draw_remote(cv, Xf(rx * u, ry * u, pose["tilt"], pose["scale"] * u), ALT2_REMOTE, pal)
    x0, y0, x1, y1 = remote_extent(ALT2_REMOTE, None, pose["tilt"], pose["scale"])
    tx, ty = c0 + tv["centre"][0], c0 + tv["centre"][1]
    check_safe_area("alt-2", (min(rx + x0, tx - w / 2), min(ry + y0, ty - h / 2),
                              max(rx + x1, tx + w / 2), max(ry + y1, ty + stand_bottom)))
    return finish(cv, opaque=True)


# =============================================================================
# Liquid Glass icon: vector layers and the Icon Composer package
# =============================================================================

def _num(v):
    """Compact, deterministic SVG number: 2 decimals (1/100 px), no trailing zeros, no -0."""
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def _pt(p):
    return f"{_num(p[0])} {_num(p[1])}"


def _at(c, r, angle):
    a = math.radians(angle)
    return (c[0] + r * math.cos(a), c[1] + r * math.sin(a))


def _arc_to(c, r, a0, a1):
    """SVG arcs around c (radius r) from angle a0 to a1 (degrees, y down; increasing angles
    turn clockwise on screen). Pieces of at most 90 degrees: a half circle written as one arc
    becomes ambiguous once its end points are rounded."""
    n = max(1, math.ceil(abs(a1 - a0) / 90 - 1e-9))
    rr, sweep = f"{_num(r)} {_num(r)}", 1 if a1 > a0 else 0
    return " ".join(f"A {rr} 0 0 {sweep} {_pt(_at(c, r, a0 + (a1 - a0) * i / n))}"
                    for i in range(1, n + 1))


class Disc:
    """Circle, canvas units (1024 canvas)."""

    def __init__(self, c, r):
        self.c, self.r = c, r

    def polygon(self, k):
        return circle_pts(self.c[0] * k, self.c[1] * k, self.r * k, 256)

    def path(self):
        return f"M {_pt(_at(self.c, self.r, 0))} {_arc_to(self.c, self.r, 0, 360)} Z"


class Capsule:
    """Stadium of radius r around the segment p0-p1, canvas units."""

    def __init__(self, p0, p1, r):
        self.p0, self.p1, self.r = p0, p1, r

    def polygon(self, k):
        return capsule((self.p0[0] * k, self.p0[1] * k), (self.p1[0] * k, self.p1[1] * k),
                       self.r * k, 96)

    def path(self):
        (x0, y0), (x1, y1), r = self.p0, self.p1, self.r
        d = math.hypot(x1 - x0, y1 - y0)
        if d < 1e-6:
            return Disc(self.p0, r).path()
        nx, ny = -(y1 - y0) / d * r, (x1 - x0) / d * r
        side = math.degrees(math.atan2(ny, nx))     # the path starts at p0 + n
        return (f"M {_pt((x0 + nx, y0 + ny))} L {_pt((x1 + nx, y1 + ny))} "
                f"{_arc_to(self.p1, r, side, side - 180)} L {_pt((x0 - nx, y0 - ny))} "
                f"{_arc_to(self.p0, r, side - 180, side - 360)} Z")


class ArcBand:
    """Annular arc with round caps: centre-line radius r, from angle a0 to a1 (degrees, y down,
    a1 > a0), canvas units."""

    def __init__(self, c, r, width, a0, a1):
        self.c, self.r, self.w, self.a0, self.a1 = c, r, width, a0, a1

    def polygon(self, k):
        return arc_band(self.c[0] * k, self.c[1] * k, self.r * k, self.w * k, self.a0, self.a1)

    def path(self):
        c, r, a0, a1 = self.c, self.r, self.a0, self.a1
        ro, ri, rc = r + self.w / 2, r - self.w / 2, self.w / 2
        return (f"M {_pt(_at(c, ro, a0))} {_arc_to(c, ro, a0, a1)} "
                f"{_arc_to(_at(c, r, a1), rc, a1, a1 + 180)} {_arc_to(c, ri, a1, a0)} "
                f"{_arc_to(_at(c, r, a0), rc, a0 + 180, a0 + 360)} Z")


class Hull:
    """Convex hull of circles [((x, y), r), ...] listed clockwise on screen, canvas units: the
    remote's tapered, rounded body (straight outer tangents joined by circular arcs)."""

    def __init__(self, circles):
        self.circles = circles

    def polygon(self, k):
        pts = []
        for (x, y), r in self.circles:
            pts += circle_pts(x * k, y * k, r * k, 240)
        return convex_hull(pts)

    def path(self):
        n = len(self.circles)
        edges = []          # outer tangent from circle i to circle i + 1: start, end, normal angle
        for i in range(n):
            (ci, ri), (cj, rj) = self.circles[i], self.circles[(i + 1) % n]
            dx, dy = cj[0] - ci[0], cj[1] - ci[1]
            dist = math.hypot(dx, dy)
            ux, uy = dx / dist, dy / dist
            along = (ri - rj) / dist
            out = math.sqrt(max(0.0, 1.0 - along * along))
            nx, ny = along * ux + out * uy, along * uy - out * ux     # outward normal
            edges.append(((ci[0] + ri * nx, ci[1] + ri * ny), (cj[0] + rj * nx, cj[1] + rj * ny),
                          math.atan2(ny, nx)))
        parts = [f"M {_pt(edges[0][0])}"]
        for i in range(n):
            c, r = self.circles[(i + 1) % n]
            start = math.degrees(edges[i][2])
            span = math.degrees((edges[(i + 1) % n][2] - edges[i][2]) % (2 * math.pi))
            parts.append(f"L {_pt(edges[i][1])} {_arc_to(c, r, start, start + span)}")
        return " ".join(parts) + " Z"


def composition(g=REMOTE, arcs=ARCS, tilt=TILT_DEG):
    """Local remote units -> canvas units: the same fit as render_remote_icon at 1x."""
    x0, y0, x1, y1 = remote_extent(g, arcs, tilt)
    scale = CONTENT_FRACTION * ICON_SIZE / max(x1 - x0, y1 - y0)
    cx = ICON_SIZE * (0.5 + OPTICAL_OFFSET[0]) - scale * (x0 + x1) / 2
    cy = ICON_SIZE * (0.5 + OPTICAL_OFFSET[1]) - scale * (y0 + y1) / 2
    return Xf(cx, cy, tilt, scale)


def glass_layers(g=REMOTE, arcs=ARCS, tilt=TILT_DEG):
    """The remote as Icon Composer layers, {name: [(shape, paint), ...]} in canvas units, with
    the geometry of draw_remote. Paints: ("solid", colour) | ("linear", p0, p1, stops)."""
    if g.get("mark", "chevron") != "chevron" or g.get("keys", 0):
        raise SystemExit("glass_layers draws chevron marks and no round keys only")
    xf = composition(g, arcs, tilt)
    s, P, pal = xf.s, xf.p, PALETTE
    length, wt, wb = g["length"], g["width_top"], g["width_bottom"]
    top, bot = -length / 2, length / 2

    def round_part(y, r, stops):        # gradient top to bottom on screen, like grad_v
        c = P(0.0, y)
        return Disc(c, r * s), ("linear", (c[0], c[1] - r * s), (c[0], c[1] + r * s), stops)

    def strokes(items, colour):
        return [(Capsule(P(*a), P(*b), r * s), ("solid", colour)) for a, b, r in items]

    layers = {}
    rt, rb = g["corner_top"] * wt, g["corner_bottom"] * wb
    body = Hull([(P(-wt / 2 + rt, top + rt), rt * s), (P(wt / 2 - rt, top + rt), rt * s),
                 (P(wb / 2 - rb, bot - rb), rb * s), (P(-wb / 2 + rb, bot - rb), rb * s)])
    layers["body"] = [(body, ("linear", P(0, top), P(0, bot), pal["face"]))]

    pr = g["power_r"] * wt
    py = top + g["power_y"] * length
    gs = 0.16 * pr
    layers["power-key"] = [round_part(py, pr, pal["power"])]
    layers["power-glyph"] = [(ArcBand(P(0.0, py), 0.47 * pr * s, gs * s, -90 + 44 + tilt,
                                      270 - 44 + tilt), ("solid", pal["power_glyph"]))]
    layers["power-glyph"] += strokes([((0.0, py - 0.66 * pr), (0.0, py - 0.16 * pr), gs / 2)],
                                     pal["power_glyph"])

    dr = g["dpad_r"] * wt
    dy = top + g["dpad_y"] * length
    layers["dpad"] = [round_part(dy, dr, pal["dpad"])]
    marks = []
    for direction in (-90, 0, 90, 180):
        marks += chevron_strokes(0.0, dy, direction, g["mark_r"] * dr, g["mark_size"] * dr,
                                 g["mark_stroke"] * dr)
    layers["chevrons"] = strokes(marks, pal["mark"])
    layers["ok"] = [round_part(dy, g["ok_r"] * dr, pal["ok"])]

    rw = g["rockers_w"] * wt
    y0, y1 = (top + f * length for f in g["rockers_y"])
    layers["rockers"] = []
    for sx in (-1, 1):
        rx = sx * g["rockers_dx"] * wt
        layers["rockers"].append((Capsule(P(rx, y0 + rw / 2), P(rx, y1 - rw / 2), rw / 2 * s),
                                  ("linear", P(rx, y0), P(rx, y1), pal["button"])))
    ms, ml = 0.085 * rw, 0.30 * rw      # mark stroke, mark half length
    lx, rx = -g["rockers_dx"] * wt, g["rockers_dx"] * wt
    ya, yb = y0 + 0.24 * (y1 - y0), y1 - 0.24 * (y1 - y0)
    items = [((lx - ml, ya), (lx + ml, ya), ms), ((lx, ya - ml), (lx, ya + ml), ms),
             ((lx - ml, yb), (lx + ml, yb), ms)]
    items += chevron_strokes(rx, ya + ml * 0.1, -90, 0, 2 * ml, 2 * ms)
    items += chevron_strokes(rx, yb - ml * 0.1, 90, 0, 2 * ml, 2 * ms)
    layers["rocker-marks"] = strokes(items, pal["button_mark"])

    cy = top + wt / 2                   # arcs are concentric with the rounded top end
    for k in range(arcs["count"]):
        r = wt / 2 + arcs["gap"] + k * arcs["spacing"]
        band = ArcBand(P(0.0, cy), r * s, arcs["width"] * s,
                       -90 - arcs["half_angle"] + tilt, -90 + arcs["half_angle"] + tilt)
        layers[f"signal-{k + 1}"] = [(band, ("solid", pal["arc"]))]
    return layers


def _mid_colour(entry):
    """A palette entry's middle colour (OKLab), or the colour itself."""
    if isinstance(entry, str):
        return entry
    r, g, b, _ = (lut[128] for lut in gradient_lut(entry))
    return "#%02X%02X%02X" % (r, g, b)


def _lightest_colour(entry):
    if isinstance(entry, str):
        return entry
    return max((stop[1] for stop in entry), key=lambda c: to_oklab(rgba(c))[0])


def appearance_fill(name, paint, appearance):
    """A layer's fill in the dark or tinted (mono) appearance, as a paint. `paint` is the
    layer's own (first) paint, whose axis a dark gradient follows."""
    cfg = GLASS_LAYERS[name]
    if appearance == "dark":
        entry = PALETTE_DARK[cfg["palette"]]
        if cfg.get("dark_gradient") and paint[0] == "linear" and not isinstance(entry, str):
            return ("linear", paint[1], paint[2], [(0.0, entry[0][1]), (1.0, entry[-1][1])])
        return ("solid", _mid_colour(entry))
    return ("solid", _lightest_colour(PALETTE_TINTED[cfg["palette"]]))


def svg_colour(colour):
    """An sRGB palette colour written for an SVG layer, in SVG_COLOUR_SPACE."""
    return "#%02X%02X%02X" % to_display_p3(colour)[:3]


def layer_svg(shapes):
    """One Icon Composer layer: an unmasked 1024 x 1024 SVG, one path per part."""
    defs, paths = [], []
    for i, (shape, paint) in enumerate(shapes):
        if paint[0] == "solid":
            fill = svg_colour(paint[1])
        else:
            _, p0, p1, stops = paint
            gid = f"gradient-{i + 1}"
            defs.append(f'    <linearGradient id="{gid}" gradientUnits="userSpaceOnUse" '
                        f'x1="{_num(p0[0])}" y1="{_num(p0[1])}" '
                        f'x2="{_num(p1[0])}" y2="{_num(p1[1])}">')
            for stop in stops:
                col = rgba(stop[1], stop[2] if len(stop) > 2 else None)
                extra = "" if col[3] == 255 else f' stop-opacity="{_num(col[3] / 255)}"'
                defs.append(f'      <stop offset="{_num(stop[0])}" '
                            f'stop-color="{svg_colour(col)}"{extra}/>')
            defs.append("    </linearGradient>")
            fill = f"url(#{gid})"
        paths.append(f'  <path fill="{fill}" d="{shape.path()}"/>')
    lines = ['<?xml version="1.0" encoding="UTF-8"?>',
             f'<svg xmlns="http://www.w3.org/2000/svg" width="{ICON_SIZE}" height="{ICON_SIZE}" '
             f'viewBox="0 0 {ICON_SIZE} {ICON_SIZE}">']
    if defs:
        lines += ["  <defs>", *defs, "  </defs>"]
    return "\n".join(lines + paths + ["</svg>", ""])


def colour_value(colour):
    """Icon Composer colour string: "srgb:r,g,b,a" with 5 decimals."""
    return "srgb:" + ",".join(f"{v / 255:.5f}" for v in rgba(colour))


def fill_value(paint):
    """Icon Composer fill object for a paint (gradient points in unit canvas coordinates)."""
    if paint[0] == "solid":
        return {"solid": colour_value(paint[1])}
    _, p0, p1, stops = paint

    def unit(p):
        return {"x": round(p[0] / ICON_SIZE, 4), "y": round(p[1] / ICON_SIZE, 4)}

    return {"linear-gradient": [colour_value(stops[0][1]), colour_value(stops[-1][1])],
            "orientation": {"start": unit(p0), "stop": unit(p1)}}


def icon_document(layers):
    """The icon.json of the Icon Composer package."""
    (fx, fy), (tx, ty) = GLASS_FILL["start"], GLASS_FILL["stop"]
    background = {"linear-gradient": [colour_value(c) for c in GLASS_FILL["colours"]],
                  "orientation": {"start": {"x": fx, "y": fy}, "stop": {"x": tx, "y": ty}}}
    groups = []
    for group in GLASS_GROUPS:
        entries = []
        for name in group["layers"]:
            cfg, paint = GLASS_LAYERS[name], layers[name][0][1]
            entry = {
                "name": name,
                "image-name": f"{name}.svg",
                "glass": cfg["glass"],
                "fill-specializations": [
                    {"appearance": "dark",
                     "value": fill_value(appearance_fill(name, paint, "dark"))},
                    {"appearance": "tinted",
                     "value": fill_value(appearance_fill(name, paint, "tinted"))},
                ],
            }
            if cfg.get("opacity", 1.0) != 1.0:
                entry["opacity"] = cfg["opacity"]
            entries.append(entry)
        kind, opacity = group["shadow"]
        translucency = group["translucency"]
        groups.append({
            "name": group["name"],
            "layers": entries,
            "lighting": group["lighting"],
            "shadow": {"kind": kind, "opacity": opacity},
            "specular": group["specular"],
            "translucency": {"enabled": translucency is not None,
                             "value": 0.5 if translucency is None else translucency},
        })
    return {
        "color-space-for-untagged-svg-colors": SVG_COLOUR_SPACE,
        "fill-specializations": [{"value": background},
                                 {"appearance": "dark", "value": GLASS_FILL["dark"]}],
        "groups": groups,
        "supported-platforms": {"squares": "shared"},
    }


# Values found in documents saved by Icon Composer (198 public icon.json files, December 2026).
# Xcode stops on a value it cannot read, so check_icon_document() accepts only these.
ICON_JSON_VALUES = {
    "color-space-for-untagged-svg-colors": {"display-p3"},
    "fill": {"automatic", "system-light", "system-dark", "none"},
    "appearance": {"light", "dark", "tinted"},
    "shadow": {"neutral", "layer-color", "none"},
    "lighting": {"individual", "combined"},
}
COLOUR_STRING = re.compile(r"^(srgb|extended-srgb|display-p3):\d\.\d{5}(,\d\.\d{5}){3}$")


def check_icon_document(doc, assets):
    """Fail loudly on a package that Icon Composer or Xcode would reject or render wrongly."""
    def fail(message):
        raise SystemExit(f"icon.json: {message}")

    def check_fill(value, where):
        if isinstance(value, str):
            if value not in ICON_JSON_VALUES["fill"]:
                fail(f"unknown fill {value!r} in {where}")
            return
        if set(value) == {"solid"}:
            colours = [value["solid"]]
        elif (set(value) == {"linear-gradient", "orientation"}
              and len(value["linear-gradient"]) == 2):
            colours = value["linear-gradient"]
        else:
            fail(f"unsupported fill {sorted(value)} in {where}")
        for colour in colours:
            if not COLOUR_STRING.match(colour):
                fail(f"colour {colour!r} in {where} is not colour-space:r,g,b,a (5 decimals)")

    def check_fills(entries, where):
        for entry in entries:
            if entry.get("appearance", "light") not in ICON_JSON_VALUES["appearance"]:
                fail(f"unknown appearance {entry['appearance']!r} in {where}")
            check_fill(entry["value"], where)

    space = doc.get("color-space-for-untagged-svg-colors", "display-p3")
    if space not in ICON_JSON_VALUES["color-space-for-untagged-svg-colors"]:
        fail(f"color-space-for-untagged-svg-colors {space!r} is not a value Icon Composer writes")
    check_fills(doc["fill-specializations"], "the background")
    for entry in doc["fill-specializations"]:
        value = entry["value"]
        if isinstance(value, dict) and "orientation" in value:
            o = value["orientation"]
            axis = ((o["start"]["x"], o["start"]["y"]), (o["stop"]["x"], o["stop"]["y"]))
            if axis != FILL_AXIS:
                fail(f"background axis {axis}: iOS draws it as {FILL_AXIS}, so the package says so")
    groups = doc["groups"]
    if not 1 <= len(groups) <= 4:
        fail(f"{len(groups)} groups; Icon Composer allows 1 to 4")
    names = [layer["name"] for group in groups for layer in group["layers"]]
    if sorted(names) != sorted(GLASS_LAYERS) or len(set(names)) != len(names):
        fail("every layer of GLASS_LAYERS must be in exactly one group")
    for group in groups:
        if group["shadow"]["kind"] not in ICON_JSON_VALUES["shadow"]:
            fail(f"unknown shadow kind in {group['name']}")
        if group["lighting"] not in ICON_JSON_VALUES["lighting"]:
            fail(f"unknown lighting in {group['name']}")
        for layer in group["layers"]:
            if not (assets / layer["image-name"]).is_file():
                fail(f"missing layer image {layer['image-name']}")
            check_fills(layer.get("fill-specializations", []), layer["name"])


def write_icon_package(layers):
    """Write design/icon/AppIcon.icon: Assets/<layer>.svg and icon.json."""
    assets = ICON_PACKAGE / "Assets"
    assets.mkdir(parents=True, exist_ok=True)
    wanted = set()
    for name, shapes in layers.items():
        (assets / f"{name}.svg").write_bytes(layer_svg(shapes).encode("utf-8"))
        wanted.add(f"{name}.svg")
    for path in sorted(assets.iterdir()):
        if path.is_file() and path.name not in wanted:
            path.unlink()               # the whole package is generated: drop removed layers
    doc = icon_document(layers)
    check_icon_document(doc, assets)
    write_json(ICON_PACKAGE / "icon.json", doc)


def package_files(package):
    """{relative path: bytes} of every file in an icon package."""
    return {path.relative_to(package).as_posix(): path.read_bytes()
            for path in sorted(package.rglob("*")) if path.is_file()}


def install_icon_package():
    """Replace the app's icon (ios/App/Resources/AppIcon.icon) with design/icon/AppIcon.icon."""
    if not (ICON_PACKAGE / "icon.json").is_file():
        raise SystemExit("design/icon/AppIcon.icon is missing: render it first")
    check_icon_document(json.loads((ICON_PACKAGE / "icon.json").read_text(encoding="utf-8")),
                        ICON_PACKAGE / "Assets")
    if APP_ICON_PACKAGE.exists():
        shutil.rmtree(APP_ICON_PACKAGE)
    shutil.copytree(ICON_PACKAGE, APP_ICON_PACKAGE)
    print("copied design/icon/AppIcon.icon to ios/App/Resources/AppIcon.icon")


# Approximation of the system's glass rendering (preview.png only; iOS renders the real thing).

def _shifted(img, dx, dy):
    """Move an L or RGBa image by (dx, dy) px."""
    return img.transform(img.size, Image.Transform.AFFINE, (1, 0, -dx, 0, 1, -dy),
                         resample=Image.Resampling.BILINEAR)


def _scaled(mask, factor):
    return mask.point([min(255, int(v * factor + 0.5)) for v in range(256)])


def _paint(paint, k):
    if paint[0] == "solid":
        return Solid(paint[1])
    _, p0, p1, stops = paint
    return Linear((p0[0] * k, p0[1] * k), (p1[0] * k, p1[1] * k), stops, space="srgb")


def _glassify(img, below, translucency, k, rim=1.0):
    """Liquid Glass on one layer image, approximated: translucency (frosted view of what is
    behind), a specular rim on the edges, a soft sheen over the upper part."""
    gp = GLASS_PREVIEW
    a = img.getchannel("A")
    if translucency:
        frost = below.convert("RGB").filter(ImageFilter.GaussianBlur(gp["frost_blur"] * k))
        frost = Image.blend(frost, Image.new("RGB", img.size, (255, 255, 255)), 0.25)
        img = Image.blend(img.convert("RGB"), frost, translucency).convert("RGBA")
        img.putalpha(a)
    e = gp["edge"] * k
    lit = ImageChops.subtract(a, _shifted(a, 0.5 * e, e)).filter(ImageFilter.GaussianBlur(0.5 * e))
    far = ImageChops.subtract(a, _shifted(a, -0.4 * e, -0.8 * e))
    far = far.filter(ImageFilter.GaussianBlur(0.6 * e))
    light = ImageChops.add(_scaled(lit, gp["rim_top"] * rim), _scaled(far, gp["rim_bottom"] * rim))
    white = Image.new("RGBA", img.size, (255, 255, 255, 0))
    white.putalpha(ImageChops.multiply(light, a))
    img.alpha_composite(white)
    box = a.getbbox()
    if box and gp["sheen"]:
        x0, y0, x1, y1 = box
        sheen = Canvas(img.size[0])
        sheen.fill([([(x0, y0), (x1, y0), (x1, y1), (x0, y1)], 255)],
                   Linear((0, y0), (0, y0 + 0.6 * (y1 - y0)),
                          [(0.0, "#FFFFFF", gp["sheen"] * rim), (1.0, "#FFFFFF", 0.0)]), clip=a)
        img.alpha_composite(sheen.img)
    return img


def _group_shadow(group_img, kind, opacity, k):
    gp = GLASS_PREVIEW
    if kind == "none" or opacity <= 0:
        return None
    blur = ImageFilter.GaussianBlur(gp["shadow_blur"] * k)
    if kind == "layer-color":       # the artwork's own colour spills onto what is behind
        soft = group_img.convert("RGBa").filter(blur).convert("RGBA")
        shadow = soft.convert("RGB").point(lambda v: int(v * 0.55)).convert("RGBA")
        shadow.putalpha(_scaled(soft.getchannel("A"), opacity * 0.85))
    else:
        shadow = Image.new("RGBA", group_img.size, (0, 0, 0, 0))
        shadow.putalpha(_scaled(group_img.getchannel("A").filter(blur), opacity * 0.6))
    return _shifted(shadow.convert("RGBa"), 0, gp["shadow_dy"] * k).convert("RGBA")


def render_glass(appearance, backdrop=None, tint=TINT_PREVIEW, ss=None):
    """Approximate the iOS 26 rendering of the .icon in one appearance: default, dark, tinted
    (dark tint), clear-light or clear-dark (these need `backdrop`, the wallpaper behind the
    icon). Returns a full-bleed RGB image of ICON_SIZE."""
    k = ss or GLASS_PREVIEW["ss"]
    size = ICON_SIZE * k
    layers = glass_layers()
    cv = Canvas(size)
    mono = appearance in ("tinted", "clear-light", "clear-dark")
    ramp = None                     # mono: colours of grey 0 and grey 255
    if appearance == "default":
        (fx, fy), (tx, ty) = GLASS_FILL["start"], GLASS_FILL["stop"]
        c0, c1 = GLASS_FILL["colours"]
        cv.paint_all(Linear((fx * size, fy * size), (tx * size, ty * size),
                            [(0.0, c0), (1.0, c1)], space="srgb"))
    elif appearance == "dark":
        cv.paint_all(Linear((0, 0), (0, size), SYSTEM_DARK_PREVIEW, space="srgb"))
    elif appearance == "tinted":
        t = rgba(tint)[:3]

        def shade(f):
            return tuple(int(c * f) for c in t)

        cv.paint_all(Linear((0, 0), (0, size), [(0.0, shade(0.20)), (1.0, shade(0.08))]))
        ramp = (Image.new("RGB", (size, size), shade(0.12)), Image.new("RGB", (size, size), t))
    else:
        wall = backdrop.convert("RGB").resize((size, size), Image.Resampling.LANCZOS)
        wall = wall.filter(ImageFilter.GaussianBlur(24 * k))
        if appearance == "clear-dark":
            base = wall.point(lambda v: int(v * 0.55))
            ramp = (base.point(lambda v: int(v * 0.6)), Image.new("RGB", (size, size),
                                                                   (236, 238, 242)))
        else:
            base = Image.blend(wall, Image.new("RGB", (size, size), (255, 255, 255)), 0.35)
            ramp = (base.point(lambda v: int(v * 0.55)), Image.new("RGB", (size, size),
                                                                    (255, 255, 255)))
        cv.img = base.convert("RGBA")
    for group in reversed(GLASS_GROUPS):
        below = cv.img.copy()
        group_img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        for name in reversed(group["layers"]):
            cfg, shapes = GLASS_LAYERS[name], layers[name]
            lay = Canvas(size)
            if mono:
                level = rgba(appearance_fill(name, shapes[0][1], "tinted")[1])[0] / 255
                lay.fill([(shape.polygon(k), 255) for shape, _ in shapes], Solid("#FFFFFF"))
                img = Image.blend(ramp[0], ramp[1], level).convert("RGBA")
                img.putalpha(lay.img.getchannel("A"))
            else:
                for shape, paint in shapes:
                    fill = paint if appearance == "default" else appearance_fill(name, paint,
                                                                                 "dark")
                    lay.fill([(shape.polygon(k), 255)], _paint(fill, k))
                img = lay.img
            if cfg.get("opacity", 1.0) < 1.0:
                img.putalpha(_scaled(img.getchannel("A"), cfg["opacity"]))
            if cfg["glass"]:
                img = _glassify(img, below, group["translucency"], k, rim=0.6 if mono else 1.0)
            group_img.alpha_composite(img)
        shadow = _group_shadow(group_img, *group["shadow"], k)
        if shadow is not None:
            cv.img.alpha_composite(shadow)
        cv.img.alpha_composite(group_img)
    return finish(cv, opaque=True)


# =============================================================================
# Preview sheet
# =============================================================================

def squircle_mask(size, n=5.0, ss=4):
    big = size * ss
    a = big / 2
    pts = []
    for i in range(1440):
        t = 2 * math.pi * i / 1440
        c, s = math.cos(t), math.sin(t)
        pts.append((a + a * math.copysign(abs(c) ** (2 / n), c),
                    a + a * math.copysign(abs(s) ** (2 / n), s)))
    m = Image.new("L", (big, big), 0)
    ImageDraw.Draw(m).polygon(pts, fill=255)
    return m.resize((size, size), Image.Resampling.BOX)


def resize_icon(img, size):
    if img.mode == "RGBA":
        return img.convert("RGBa").resize((size, size), Image.Resampling.LANCZOS).convert("RGBA")
    return img.convert("RGBA").resize((size, size), Image.Resampling.LANCZOS)


def tile_default(img, size):
    tile = resize_icon(img, size)
    tile.putalpha(squircle_mask(size))
    return tile


def wallpaper(w, h, dark):
    cv = Canvas(max(w, h))
    s = cv.size
    if dark:
        cv.paint_all(Linear((0, 0), (s, s), [(0.0, "#0B0F1C"), (1.0, "#1C2440")]))
        cv.paint_all(Radial((0.85 * s, 0.15 * s), 0.6 * s, 0.6 * s,
                            [(0.0, "#2A3F8F", 0.55), (1.0, "#2A3F8F", 0.0)]))
        cv.paint_all(Radial((0.1 * s, 0.9 * s), 0.5 * s, 0.5 * s,
                            [(0.0, "#3B1F5E", 0.35), (1.0, "#3B1F5E", 0.0)]))
    else:
        cv.paint_all(Linear((0, 0), (s, s), [(0.0, "#F3F6FB"), (1.0, "#C9D5E8")]))
        cv.paint_all(Radial((0.85 * s, 0.15 * s), 0.6 * s, 0.6 * s,
                            [(0.0, "#FFE2C6", 0.70), (1.0, "#FFE2C6", 0.0)]))
        cv.paint_all(Radial((0.1 * s, 0.9 * s), 0.5 * s, 0.5 * s,
                            [(0.0, "#BFE3FF", 0.60), (1.0, "#BFE3FF", 0.0)]))
    return cv.img.crop((0, 0, w, h))


def rounded_panel(sheet, box, dark, radius=36):
    x0, y0, x1, y1 = box
    wp = wallpaper(x1 - x0, y1 - y0, dark)
    m = Image.new("L", wp.size, 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, wp.size[0] - 1, wp.size[1] - 1), radius, fill=255)
    sheet.paste(wp, (x0, y0), m)


def font(size):
    return ImageFont.load_default(size=size)


def text(sheet, xy, s, size, fill, anchor="la"):
    ImageDraw.Draw(sheet).text(xy, s, font=font(size), fill=fill, anchor=anchor)


PREVIEW_SIZES = (180, 120, 87, 60, 40)
PREVIEW_SWATCHES = [
    ("fill start", GLASS_FILL["colours"][0]), ("fill end", GLASS_FILL["colours"][1]),
    ("remote", PALETTE["face"][0][1]), ("remote shade", PALETTE["face"][2][1]),
    ("D-pad", PALETTE["dpad"][0][1]), ("D-pad deep", PALETTE["dpad"][1][1]),
    ("accent", PALETTE["power"][0][1]), ("accent deep", PALETTE["power"][1][1]),
    ("chevrons", PALETTE["mark"]),
]
ALT_NOTES = {
    "alt1": ("alt-1.png - Graphite", "Upright dark remote with a glowing cyan D-pad ring "
                                     "on a bright aqua-to-azure background."),
    "alt2": ("alt-2.png - Screen", "A TV with a glowing screen and the remote in front, "
                                   "pointing at it, on midnight indigo."),
}


def layer_tiles(size, ss=2):
    """The background fill and each group of the .icon, drawn flat (no glass) on a
    checkerboard: what Icon Composer gets, front to back."""
    s = ICON_SIZE * ss
    checker = Image.new("RGBA", (size, size), (150, 158, 174, 255))   # mid grey: white and
    cell = max(4, size // 16)                                          # navy parts both show
    draw = ImageDraw.Draw(checker)
    for y in range(0, size, cell):
        for x in range(0, size, cell):
            if (x // cell + y // cell) % 2:
                draw.rectangle((x, y, x + cell - 1, y + cell - 1), fill=(172, 180, 196, 255))
    (fx, fy), (tx, ty) = GLASS_FILL["start"], GLASS_FILL["stop"]
    fill = Canvas(s)
    fill.paint_all(Linear((fx * s, fy * s), (tx * s, ty * s),
                          [(0.0, GLASS_FILL["colours"][0]), (1.0, GLASS_FILL["colours"][1])],
                          space="srgb"))
    tiles = [("Background fill", ["two-colour gradient", "dark: system dark"],
              resize_icon(fill.img, size))]
    layers = glass_layers()
    for group in GLASS_GROUPS:
        cv = Canvas(s)
        for name in reversed(group["layers"]):
            for shape, paint in layers[name]:
                cv.fill([(shape.polygon(ss), 255)], _paint(paint, ss),
                        opacity=GLASS_LAYERS[name].get("opacity", 1.0))
        tile = checker.copy()
        tile.alpha_composite(resize_icon(cv.img, size))
        kind, opacity = group["shadow"]
        count = len(group["layers"])
        glass = sum(GLASS_LAYERS[n]["glass"] for n in group["layers"])
        lines = [f"{count} layer{'' if count == 1 else 's'}, {glass} glass",
                 f"shadow {kind} {opacity:g}"]
        if group["translucency"]:
            lines.append(f"translucency {group['translucency']:g}")
        tiles.append((group["name"], lines, tile))
    return tiles


def size_strip(sheet, box, title, tiles, dark):
    """Wallpaper panel with a title and icon tiles bottom-aligned, sizes labelled."""
    x0, y0, x1, y1 = box
    rounded_panel(sheet, box, dark)
    label = (232, 236, 245, 255) if dark else (40, 46, 66, 255)
    text(sheet, (x0 + 36, y0 + 20), title, 22, label)
    gap = (x1 - x0 - 72 - sum(t.size[0] for t in tiles)) / (len(tiles) - 1)
    x = x0 + 36
    base = y1 - 48
    for t in tiles:
        s = t.size[0]
        sheet.alpha_composite(t, (round(x), base - s))
        text(sheet, (round(x) + s // 2, base + 10), str(s), 18, label, "ma")
        x += s + gap


def make_preview(icons, glass):
    """Review sheet. `glass`: full-bleed approximations of the .icon per appearance;
    `icons`: the flat artwork and the alternatives."""
    margin, gutter = 64, 40
    big_panel = ICON_SIZE + 2 * 56
    row_w = sum(PREVIEW_SIZES) + 44 * (len(PREVIEW_SIZES) - 1) + 72
    row_h = 60 + max(PREVIEW_SIZES) + 56
    rows = [("Liquid Glass, default - light wallpaper", glass["default"], False),
            ("Liquid Glass, default - dark wallpaper", glass["default"], True),
            ("Dark (system dark fill)", glass["dark"], True),
            ("Clear light", glass["clear-light"], False),
            ("Clear dark", glass["clear-dark"], True),
            ("Tinted dark, sample tint", glass["tinted"], True),
            ("Flat artwork (website, not in the app)", icons["default"], False)]
    right_x = margin + big_panel + gutter
    W = right_x + row_w + margin
    top = 176
    rows_h = len(rows) * row_h + (len(rows) - 1) * 24
    stack_gap = 24
    stack = layer_tiles((big_panel - 4 * stack_gap) // 5)
    stack = stack[1:] + stack[:1]       # front to back: the groups, then the background fill
    stack_y = top + big_panel + 64 + 150
    left_h = stack_y + 46 + stack[0][2].size[1] + 110 - top
    main_h = max(left_h, rows_h)
    alt_row_h = 380
    lead = 300 + 2 * 28
    H = top + main_h + 70 + 60 + alt_row_h + lead + margin
    sheet = Image.new("RGBA", (W, H), (246, 247, 250, 255))
    ink, sub = (22, 27, 45, 255), (98, 106, 128, 255)

    text(sheet, (margin, 56), "Telemote - app icon (Icon Composer, Liquid Glass)", 50, ink)
    text(sheet, (margin, 120), "An approximation of how iOS 26 renders AppIcon.icon (iOS draws "
                               "the real glass). Rounded mask applied, sizes in px.", 24, sub)

    # Big 1024 tile on a light wallpaper, palette underneath.
    rounded_panel(sheet, (margin, top, margin + big_panel, top + big_panel), dark=False, radius=48)
    sheet.alpha_composite(tile_default(glass["default"], ICON_SIZE), (margin + 56, top + 56))
    text(sheet, (margin + big_panel // 2, top + big_panel + 14), "1024 px, default appearance",
         24, sub, "ma")
    sw_y = top + big_panel + 64
    step = big_panel // len(PREVIEW_SWATCHES)
    for i, (name, hexcol) in enumerate(PREVIEW_SWATCHES):
        sx = margin + i * step
        swatch = Image.new("RGBA", (step - 18, 64), rgba(hexcol))
        m = Image.new("L", swatch.size, 0)
        ImageDraw.Draw(m).rounded_rectangle((0, 0, swatch.size[0] - 1, 63), 14, fill=255)
        sheet.paste(swatch, (sx, sw_y), m)
        ImageDraw.Draw(sheet).rounded_rectangle((sx, sw_y, sx + swatch.size[0] - 1, sw_y + 63), 14,
                                                outline=(210, 214, 224, 255), width=2)
        text(sheet, (sx, sw_y + 74), hexcol.upper(), 18, ink)
        text(sheet, (sx, sw_y + 98), name, 16, sub)

    # The layers as Icon Composer gets them (flat, no glass), front to back.
    text(sheet, (margin, stack_y), "Icon Composer groups, front to back (drawn flat; iOS adds "
                                   "the glass)", 24, ink)
    for i, (name, lines, tile) in enumerate(stack):
        tx, ty = margin + i * (tile.size[0] + stack_gap), stack_y + 46
        m = Image.new("L", tile.size, 0)
        ImageDraw.Draw(m).rounded_rectangle((0, 0, tile.size[0] - 1, tile.size[1] - 1), 18,
                                            fill=255)
        sheet.paste(tile, (tx, ty), m)
        ImageDraw.Draw(sheet).rounded_rectangle(
            (tx, ty, tx + tile.size[0] - 1, ty + tile.size[1] - 1), 18,
            outline=(210, 214, 224, 255), width=2)
        text(sheet, (tx, ty + tile.size[1] + 12), name, 18, ink)
        for j, line in enumerate(lines):
            text(sheet, (tx, ty + tile.size[1] + 38 + 21 * j), line, 15, sub)

    y = top
    for title, img, dark in rows:
        tiles = [tile_default(img, s) for s in PREVIEW_SIZES]
        size_strip(sheet, (right_x, y, right_x + row_w, y + row_h), title, tiles, dark)
        y += row_h + 24

    # Alternatives: a 300 px tile, then the size strip on light and dark wallpapers.
    ay = top + main_h + 70
    text(sheet, (margin, ay), "Alternative concepts (not in the app)", 32, ink)
    ay += 60
    for key in ("alt1", "alt2"):
        name, note = ALT_NOTES[key]
        rounded_panel(sheet, (margin, ay, margin + lead, ay + lead), dark=False)
        sheet.alpha_composite(tile_default(icons[key], 300), (margin + 28, ay + 28))
        sx = margin + lead + gutter
        text(sheet, (sx, ay + 4), name, 26, ink)
        text(sheet, (sx, ay + 40), note, 20, sub)
        strip_w = (W - margin - sx - gutter) // 2
        tiles = [tile_default(icons[key], s) for s in PREVIEW_SIZES]
        strip_top = ay + 76
        for j, dark in enumerate((False, True)):
            bx = sx + j * (strip_w + gutter)
            size_strip(sheet, (bx, strip_top, bx + strip_w, ay + lead),
                       "Dark wallpaper" if dark else "Light wallpaper", tiles, dark)
        ay += alt_row_h
    return sheet.convert("RGB")


# =============================================================================
# Main
# =============================================================================

def write_json(path, obj):
    """JSON the way Xcode and Icon Composer write it: sorted keys, "key" : value, LF."""
    data = json.dumps(obj, indent=2, separators=(",", " : "), sort_keys=True) + "\n"
    path.write_bytes(data.encode("utf-8"))


def save_png(img, name):
    img.save(HERE / name, optimize=True)
    print(f"wrote design/icon/{name} ({img.mode} {img.size[0]}x{img.size[1]})")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--ss", type=int, default=SUPERSAMPLE, help="supersampling factor")
    parser.add_argument("--install", action="store_true",
                        help="copy design/icon/AppIcon.icon into the app (after the checks)")
    args = parser.parse_args()
    if args.install:
        install_icon_package()
        return
    ss = max(1, args.ss)

    icons = {
        "default": render_remote_icon(PALETTE, ss=ss),
        "dark": render_remote_icon(PALETTE_DARK, ss=ss),
        "tinted": render_remote_icon(PALETTE_TINTED, ss=ss),
        "alt1": render_remote_icon(ALT1_PALETTE, g=ALT1_REMOTE, arcs=None, tilt=ALT1_TILT_DEG,
                                   ss=ss),
        "alt2": render_alt2(ss=ss),
    }
    # The tinted appearance is grayscale by construction; enforce it exactly.
    t = icons["tinted"]
    gray = t.convert("L")
    icons["tinted"] = Image.merge("RGBA", (gray, gray, gray, t.getchannel("A")))

    gss = min(ss, GLASS_PREVIEW["ss"])
    glass = {
        "default": render_glass("default", ss=gss),
        "dark": render_glass("dark", ss=gss),
        "tinted": render_glass("tinted", ss=gss),
        "clear-light": render_glass("clear-light", wallpaper(ICON_SIZE, ICON_SIZE, False), ss=gss),
        "clear-dark": render_glass("clear-dark", wallpaper(ICON_SIZE, ICON_SIZE, True), ss=gss),
    }

    save_png(icons["default"], MAIN_PNG)
    save_png(icons["dark"], DARK_PNG)
    save_png(icons["tinted"], TINTED_PNG)
    save_png(icons["alt1"], "alt-1.png")
    save_png(icons["alt2"], "alt-2.png")
    save_png(make_preview(icons, glass), "preview.png")
    write_icon_package(glass_layers())
    print("wrote design/icon/AppIcon.icon (icon.json, Assets/*.svg)")
    if APP_ICON_PACKAGE.exists() and package_files(APP_ICON_PACKAGE) != package_files(ICON_PACKAGE):
        print("note: the app's icon (ios/App/Resources/AppIcon.icon) differs from the new package;"
              " check the package, then run --install (README.md, \"Changing the icon\")")


if __name__ == "__main__":
    main()
