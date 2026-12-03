#!/usr/bin/env python3
"""
Copy the APPROVED chibi isometric Jeep sprites into the Android app and write manifest.json.

Only folders under <src>/APPROVED_SAFE are read, so rejected or still-in-review batches
can never leak into the app. A new batch is picked up as soon as it is moved into
APPROVED_SAFE (e.g. braking frames named brake_{left,center,right}_fNN.png).

Usage:
  pip install pillow numpy
  python tools/sync_approved_sprites.py --src <image-gen outputs dir>
  # or set JEEP_SPRITES_SRC instead of passing --src

Output (replaced on every run): app/src/main/assets/jeep_sprites_iso/
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import sys
from pathlib import Path

import numpy as np
from PIL import Image

REPO_ROOT = Path(__file__).resolve().parent.parent
OUT = REPO_ROOT / "app" / "src" / "main" / "assets" / "jeep_sprites_iso"
ASSET_PREFIX = "jeep_sprites_iso"

TILE_W, TILE_H = 144, 128
STILL_OFFSET = (26, 16)  # where the 96x96 master sprite sits on the 144x128 canvas

FRAME_RE = re.compile(r"^(idle|drive|brake)_(left|center|right)_f(\d\d)\.png$")
STILLS = {  # parked (engine off) poses from the steering batch
    "left": "01b_jeep_chibi_v2_steer_left_1x.png",
    "center": "02b_jeep_chibi_v2_steer_center_1x.png",
    "right": "03b_jeep_chibi_v2_steer_right_1x.png",
}
LIGHTS = ["headlights_low", "headlights_high", "fog_lights", "blink_left", "blink_right",
          "brake_lights", "reverse_lights"]
DOORS = ["door_driver_open", "door_passenger_behind", "door_tailgate_behind",
         "door_tailgate_seam", "hood_open", "rear_glass_open"]
MASKS = ["door_passenger_erase_mask", "door_tailgate_erase_mask"]


def find_one(approved: Path, name: str) -> Path:
    hits = sorted(approved.glob(f"*/**/{name}"))
    if not hits:
        sys.exit(f"missing approved sprite: {name}")
    return hits[-1]  # highest-numbered batch wins if a sprite was re-approved


def load_rgba(p: Path) -> Image.Image:
    im = Image.open(p).convert("RGBA")
    if im.size != (TILE_W, TILE_H):
        sys.exit(f"{p.name}: expected {TILE_W}x{TILE_H}, got {im.size}")
    return im


def bob_offset(frame: Image.Image, ref: np.ndarray) -> int:
    """Vertical pixel shift of a frame's body relative to the parked center pose."""
    a = np.asarray(frame)
    best = None
    for dy in range(-3, 4):
        r = np.roll(ref, dy, axis=0)
        both = (a[..., 3] == 255) & (r[..., 3] == 255)
        score = int(np.any(a[..., :3] != r[..., :3], axis=-1)[both].sum())
        if best is None or score < best[0]:
            best = (score, dy)
    return best[1]


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--src", default=os.environ.get("JEEP_SPRITES_SRC"),
                    help="image-gen outputs dir containing APPROVED_SAFE/ (or env JEEP_SPRITES_SRC)")
    args = ap.parse_args()
    if not args.src:
        ap.error("pass --src or set JEEP_SPRITES_SRC")
    approved = Path(args.src) / "APPROVED_SAFE"
    if not approved.is_dir():
        sys.exit(f"not found: {approved}")

    if OUT.exists():
        shutil.rmtree(OUT)
    for sub in ("base", "overlays/lights", "overlays/wipers", "overlays/doors"):
        (OUT / sub).mkdir(parents=True)

    manifest = {
        "version": 3,
        "style": "chibi_v2_isometric",
        "tileWidth": TILE_W, "tileHeight": TILE_H, "cols": 1, "rows": 1, "angles": 1,
        "base": {}, "overlays": {"lights": {}, "wipers": {}, "doors": {}, "obd": {}},
        "bobPx": {}, "sourceBatches": [],
    }
    used_batches: set[str] = set()

    def put(im: Image.Image, rel: str, section: dict, key: str, src: Path) -> None:
        im.save(OUT / rel, optimize=True)
        section[key] = f"{ASSET_PREFIX}/{rel}"
        used_batches.add(src.relative_to(approved).parts[0])

    # Parked stills: pad the 96x96 masters onto the shared canvas
    ref_center = None
    for steer, fname in STILLS.items():
        src = find_one(approved, fname)
        still = Image.open(src).convert("RGBA")
        canvas = Image.new("RGBA", (TILE_W, TILE_H), (0, 0, 0, 0))
        canvas.paste(still, STILL_OFFSET)
        put(canvas, f"base/off_{steer}_f01.png", manifest["base"], f"off_{steer}_f01", src)
        if steer == "center":
            ref_center = np.asarray(canvas)

    # Animated frames from every approved batch
    frames = {}
    for p in sorted(approved.glob("*/frames_1x/*.png")):
        m = FRAME_RE.match(p.name)
        if m:
            frames[p.name] = p  # later batches override earlier ones
    bob: dict[str, dict[int, int]] = {}
    for name, src in sorted(frames.items()):
        motion, steer, idx = FRAME_RE.match(name).groups()
        im = load_rgba(src)
        put(im, f"base/{name}", manifest["base"], name[:-4], src)
        if steer == "center":
            bob.setdefault(motion, {})[int(idx)] = bob_offset(im, ref_center)
    for motion, by_idx in bob.items():
        manifest["bobPx"][motion] = [by_idx[i] for i in sorted(by_idx)]

    for name in LIGHTS:
        src = find_one(approved, f"{name}.png")
        put(load_rgba(src), f"overlays/lights/{name}.png", manifest["overlays"]["lights"], name, src)
    for i in range(1, 5):
        name = f"wiper_f{i:02d}"
        src = find_one(approved, f"{name}.png")
        put(load_rgba(src), f"overlays/wipers/{name}.png", manifest["overlays"]["wipers"], name, src)
    for name in DOORS:
        src = find_one(approved, f"{name}.png")
        put(load_rgba(src), f"overlays/doors/{name}.png", manifest["overlays"]["doors"], name, src)
    for name in MASKS:
        # Greyscale mask -> white RGBA whose alpha marks the pixels to cut out of the body
        src = find_one(approved, f"{name}.png")
        alpha = Image.open(src).convert("L").point(lambda v: 255 if v > 127 else 0)
        im = Image.new("RGBA", alpha.size, (255, 255, 255, 0))
        im.putalpha(alpha)
        put(im, f"overlays/doors/{name}.png", manifest["overlays"]["doors"], name, src)

    manifest["sourceBatches"] = sorted(used_batches)
    (OUT / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    n = sum(1 for _ in OUT.rglob("*.png"))
    print(f"wrote {n} sprites from {len(used_batches)} approved batches -> {OUT.relative_to(REPO_ROOT)}")
    print("bobPx:", manifest["bobPx"])


if __name__ == "__main__":
    main()
