#!/usr/bin/env python3
"""
Package 64-angle Jeep Wrangler JK Sahara pixel-art sprite atlases into Android assets
(`app/src/main/assets/jeep_sprites/`) and build `manifest.json`.

- Ensures scale-matched `off_steer_center_00deg` (cam_dist=8.35) atlas exists.
- Copies all 27 ready 8x8 base atlases (`off`, `idle`, `drive` x `center/left/right`).
- Auto-discovers future rendered `doors/`, `braking/`, and `overlays/` atlases so any
  newly rendered door combos, brake poses, headlights, blinkers, wipers, or door overlays
  plug into the Android app with zero code edits.

Usage:
  python tools/sync_sprites_to_android.py [--force]
"""

import argparse
from concurrent.futures import ProcessPoolExecutor
import json
import os
import shutil
import sys
import numpy as np

TOOLS_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(TOOLS_DIR)
if TOOLS_DIR not in sys.path:
    sys.path.insert(0, TOOLS_DIR)

from build_jeep_sahara_v4 import save_png_rgba
from render_jeep_v4_animations import (
    DRIVE_PHASES,
    IDLE_PHASES,
    SAHARA_PALETTE_V4_VFX,
    angle_slug,
)
from render_jeep_v4_steering import (
    OFF_PHASE,
    _init_worker,
    _write_steer_atlas_json,
    render_steered_view,
)
import render_jeep_v4_steering as rjs

PIX_ROOT = os.path.join(REPO_ROOT, "2d sprites", "pixelforge")
ANDROID_SPRITES_DIR = os.path.join(REPO_ROOT, "app", "src", "main", "assets", "jeep_sprites")


def _render_center_job(ai: int):
    frame = render_steered_view(rjs._STEER_PARTS, yaw_deg=ai * 5.625, phase_cfg=OFF_PHASE, steer_dir="center")
    return ai, frame


def ensure_off_center_atlas(force: bool = False) -> str:
    """Render scale-matched (cam_dist=8.35) 64-angle straight parked atlas if missing."""
    atlas_dir = os.path.join(PIX_ROOT, "steer_off_64", "atlases")
    frames_dir = os.path.join(PIX_ROOT, "steer_off_64", "frames")
    os.makedirs(atlas_dir, exist_ok=True)
    os.makedirs(frames_dir, exist_ok=True)

    aname = "jeep_sahara_off_steer_center_00deg_64angles_8x8_atlas.png"
    jname = "jeep_sahara_off_steer_center_00deg_64angles_8x8_atlas.json"
    atlas_path = os.path.join(atlas_dir, aname)
    json_path = os.path.join(atlas_dir, jname)

    if os.path.exists(atlas_path) and os.path.exists(json_path) and not force:
        print(f"Using existing scale-matched center atlas -> {atlas_path}")
        return atlas_path

    cw, ch = 256, 192
    sheet = np.zeros((ch * 8, cw * 8, 4), dtype=np.uint8)
    workers = min(8, os.cpu_count() or 4)
    print("Rendering scale-matched off_steer_center_00deg (64 angles, cam_dist=8.35)...")
    with ProcessPoolExecutor(max_workers=workers, initializer=_init_worker) as ex:
        for ai, frame in ex.map(_render_center_job, range(64), chunksize=8):
            r, c = divmod(ai, 8)
            sheet[r * ch:(r + 1) * ch, c * cw:(c + 1) * cw] = frame
            save_png_rgba(
                os.path.join(frames_dir, f"jeep_sahara_off_steer_center_00deg_{angle_slug(ai)}.png"),
                frame,
            )
    save_png_rgba(atlas_path, sheet)
    _write_steer_atlas_json(json_path, aname, "jeep_sahara_off_steer_center_00deg")
    print(f"Saved scale-matched center atlas -> {atlas_path}")
    return atlas_path


def build_base_mapping():
    mapping = {}
    # Off (1 phase x 3 steer directions)
    mapping["off_center_f01"] = os.path.join(
        PIX_ROOT, "steer_off_64", "atlases", "jeep_sahara_off_steer_center_00deg_64angles_8x8_atlas.png"
    )
    for sd in ("left", "right"):
        mapping[f"off_{sd}_f01"] = os.path.join(
            PIX_ROOT, "steer_off_64", "atlases", f"jeep_sahara_off_steer_{sd}_28deg_64angles_8x8_atlas.png"
        )

    # Idle + Exhaust (4 phases x 3 steer directions)
    for p_idx, pcfg in enumerate(IDLE_PHASES):
        pslug = pcfg["slug"]
        ftag = f"f{p_idx + 1:02d}"
        mapping[f"idle_center_{ftag}"] = os.path.join(
            PIX_ROOT, "idle_exhaust_64", "atlases", f"jeep_sahara_idle_exhaust_{pslug}_64angles_8x8_atlas.png"
        )
        for sd in ("left", "right"):
            mapping[f"idle_{sd}_{ftag}"] = os.path.join(
                PIX_ROOT,
                "steer_idle_exhaust_64",
                "atlases",
                f"jeep_sahara_idle_exhaust_steer_{sd}_28deg_{pslug}_64angles_8x8_atlas.png",
            )

    # Drive + Wheel Spin + Road Dust (4 phases x 3 steer directions)
    for p_idx, pcfg in enumerate(DRIVE_PHASES):
        pslug = pcfg["slug"]
        ftag = f"f{p_idx + 1:02d}"
        mapping[f"drive_center_{ftag}"] = os.path.join(
            PIX_ROOT, "drive_64", "atlases", f"jeep_sahara_drive_{pslug}_64angles_8x8_atlas.png"
        )
        for sd in ("left", "right"):
            mapping[f"drive_{sd}_{ftag}"] = os.path.join(
                PIX_ROOT,
                "steer_drive_64",
                "atlases",
                f"jeep_sahara_drive_steer_{sd}_28deg_{pslug}_64angles_8x8_atlas.png",
            )
    return mapping


def _scan_optional_group(src_subdir: str, dst_subdir: str):
    """Discover future rendered optional 8x8 PNG atlases (doors, braking, overlays/*)."""
    src_dir = os.path.join(PIX_ROOT, src_subdir)
    entries = {}
    if not os.path.isdir(src_dir):
        return entries
    dst_dir = os.path.join(ANDROID_SPRITES_DIR, dst_subdir)
    os.makedirs(dst_dir, exist_ok=True)
    for root, _, files in os.walk(src_dir):
        for fn in sorted(files):
            if not fn.lower().endswith(".png") or "atlas" not in fn.lower():
                continue
            full_src = os.path.join(root, fn)
            rel_inside = os.path.relpath(full_src, src_dir).replace("\\", "/")
            dst_file = os.path.join(dst_dir, rel_inside)
            os.makedirs(os.path.dirname(dst_file), exist_ok=True)
            shutil.copy2(full_src, dst_file)
            key = os.path.splitext(rel_inside)[0].replace("_64angles_8x8_atlas", "")
            entries[key] = f"jeep_sprites/{dst_subdir}/{rel_inside}"
    return entries


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--force", action="store_true")
    args = parser.parse_args()

    ensure_off_center_atlas(force=args.force)

    base_dst = os.path.join(ANDROID_SPRITES_DIR, "base")
    os.makedirs(base_dst, exist_ok=True)

    mapping = build_base_mapping()
    manifest_base = {}
    total_bytes = 0
    for key, src_path in sorted(mapping.items()):
        if not os.path.exists(src_path):
            raise FileNotFoundError(f"Missing required sprite atlas: {src_path}")
        dst_name = f"{key}.png"
        dst_path = os.path.join(base_dst, dst_name)
        shutil.copy2(src_path, dst_path)
        total_bytes += os.path.getsize(dst_path)
        manifest_base[key] = f"jeep_sprites/base/{dst_name}"

    doors_map = _scan_optional_group("doors_64", "doors")
    braking_map = _scan_optional_group("braking_64", "braking")
    lights_map = _scan_optional_group(os.path.join("overlays", "lights"), "overlays/lights")
    wipers_map = _scan_optional_group(os.path.join("overlays", "wipers"), "overlays/wipers")
    door_overlays_map = _scan_optional_group(os.path.join("overlays", "doors"), "overlays/doors")

    manifest = {
        "version": 1,
        "vehicle": "2015 Jeep Wrangler JK 2-Door Sahara",
        "tileWidth": 256,
        "tileHeight": 192,
        "cols": 8,
        "rows": 8,
        "angles": 64,
        "camera": {
            "fovYDeg": 21.5,
            "camDist": 8.35,
            "pitchDeg": 4.8,
            "centerY": 0.86,
            "groundY": 168,
        },
        "palette": SAHARA_PALETTE_V4_VFX,
        "base": manifest_base,
        "doors": doors_map,
        "braking": braking_map,
        "overlays": {
            "lights": lights_map,
            "wipers": wipers_map,
            "doors": door_overlays_map,
        },
    }

    manifest_path = os.path.join(ANDROID_SPRITES_DIR, "manifest.json")
    os.makedirs(ANDROID_SPRITES_DIR, exist_ok=True)
    with open(manifest_path, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2)

    print(
        f"Synced {len(manifest_base)} base atlases ({total_bytes / (1024 * 1024):.2f} MB) + "
        f"{len(doors_map)} door/{len(braking_map)} braking/{len(lights_map)} light/"
        f"{len(wipers_map)} wiper/{len(door_overlays_map)} door-overlay atlases -> {manifest_path}"
    )


if __name__ == "__main__":
    main()
