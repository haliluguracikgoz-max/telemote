#!/usr/bin/env python3
"""Render the Google Play graphics that are not screenshots, from the existing artwork.

Usage (from the repository root):
    python tools/play/render_play_art.py

Writes store/play/graphics/:
    icon-512.png                 Play Store icon: 512 x 512, 32-bit PNG, full bleed (Google Play
                                 applies its own rounded mask), from design/icon/telemote-icon-1024.png
    feature-graphic-1024x500.png feature graphic: 1024 x 500, RGB without alpha, the key art of the
                                 App Store product page header (store/art/header-3840x1646.png)
                                 centred, so both stores show the same art

No text, no logos and no brand marks (CLAUDE.md, Trademarks). Pillow is the only dependency.
Output is deterministic for a given Pillow version.
"""

from __future__ import annotations

import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
ICON_SOURCE = ROOT / "design/icon/telemote-icon-1024.png"
HEADER_SOURCE = ROOT / "store/art/header-3840x1646.png"
OUT = ROOT / "store/play/graphics"
FEATURE_SIZE = (1024, 500)
# The header's key art sits in Apple's safe area (1646 x 661 at 1097, 493). The crop keeps it
# centred with some of the surrounding light, at the feature graphic's aspect ratio.
CROP_HEIGHT = 1150


def render_icon() -> Image.Image:
    with Image.open(ICON_SOURCE) as source:
        return source.convert("RGBA").resize((512, 512), Image.Resampling.LANCZOS)


def render_feature_graphic() -> Image.Image:
    with Image.open(HEADER_SOURCE) as source:
        header = source.convert("RGB")
    width, height = header.size
    crop_height = min(CROP_HEIGHT, height)
    crop_width = round(crop_height * FEATURE_SIZE[0] / FEATURE_SIZE[1])
    left = (width - crop_width) // 2
    top = (height - crop_height) // 2
    return header.crop((left, top, left + crop_width, top + crop_height)).resize(FEATURE_SIZE, Image.Resampling.LANCZOS)


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    outputs = {
        OUT / "icon-512.png": render_icon(),
        OUT / "feature-graphic-1024x500.png": render_feature_graphic(),
    }
    for path, image in outputs.items():
        image.save(path, format="PNG", optimize=True)
        size = path.stat().st_size
        if size > 1024 * 1024:
            print(f"{path.relative_to(ROOT).as_posix()}: {size} bytes, Google Play allows 1 MB", file=sys.stderr)
            return 1
        print(f"wrote {path.relative_to(ROOT).as_posix()} ({image.size[0]}x{image.size[1]} {image.mode}, {size} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
