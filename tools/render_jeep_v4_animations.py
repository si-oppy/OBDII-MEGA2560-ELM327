#!/usr/bin/env python3
"""
Reference-exact 2015 Jeep Wrangler JK Sahara 4-frame x 64-angle animation renderer:
  - State 1: Idle Engine Thrum + 3D Exhaust Smoke Plume (from +X driver tailpipe)
  - State 2: Driving Suspension Bounce + 5-Spoke Wheel Rotation (0/18/36/54 deg) + 3D Road Dust & Exhaust Trail

Imports the approved vehicle geometry directly from tools/build_jeep_sahara_v4.py,
locks wheel ground contact strictly to y=168 across all animation phases,
uses a unified 32-color PixelForge-compliant palette (v4 + warm tan dust),
and labels every single frame/atlas/sheet with clear descriptive filenames.

Usage:
  python tools/render_jeep_v4_animations.py --verify
  python tools/render_jeep_v4_animations.py --render-all
"""

import argparse
from concurrent.futures import ProcessPoolExecutor
import json
import math
import os
import sys
import time
import numpy as np

TOOLS_DIR = os.path.dirname(os.path.abspath(__file__))
if TOOLS_DIR not in sys.path:
    sys.path.insert(0, TOOLS_DIR)

from build_jeep_sahara_v4 import (
    MAT_BODY,
    MAT_GLASS,
    WS_NORMAL,
    _rgb_to_oklab,
    build_all_parts,
    rot_axis,
    rot_x,
    rot_y,
    save_png_rgba,
    trans,
    upscale_nn,
)

# ---------------------------------------------------------------------------
# Unified 32-Color Palette (SAHARA_PALETTE_V4 trimmed to 28 + 4 Sahara Sand Dust slots)
# ---------------------------------------------------------------------------
SAHARA_PALETTE_V4_VFX = [
    "#0a101c",  # 0: Crisp 1px outer silhouette & dark trim seam
    "#14233b",  # 1: Deep blue AO
    "#1e334f",  # 2: Deep Sahara blue shadow & clean panel seam
    "#294466",  # 3: Mid-shadow Sahara blue
    "#35557c",  # 4: Primary Sahara steel-blue midtone
    "#466b94",  # 5: Lit Sahara blue band
    "#5a81aa",  # 6: 1px top-edge bevel highlight
    "#181c25",  # 7: Deep wheel-well / gasket / dark shadow
    "#313640",  # 8: Tire rubber & dark slate
    "#383e48",  # 9: Matte charcoal bumper / mirror / step
    "#4b5260",  # 10: Lit charcoal bevel / tread lug
    "#5f6672",  # 11: Dark alloy / interior headrest / EXHAUST SMOKE OUTLINE
    "#7d8692",  # 12: Medium alloy / EXHAUST SMOKE SHADOW
    "#9ca5b0",  # 13: Silver trim / EXHAUST SMOKE MID-SHADOW
    "#b7bfc9",  # 14: Bright alloy / EXHAUST SMOKE MIDTONE
    "#dce1e8",  # 15: Specular alloy / EXHAUST SMOKE HIGHLIGHT
    "#2c3642",  # 16: Deep tinted glass
    "#425262",  # 17: Medium tinted glass base
    "#57697c",  # 18: Soft interior glass highlight
    "#6e8296",  # 19: Crisp diagonal glass sheen streak
    "#b8541c",  # 20: Amber marker shadow
    "#e87c1e",  # 21: Amber turn signal midtone
    "#ffa353",  # 22: Amber highlight
    "#7a1e22",  # 23: Taillight dark red
    "#c33034",  # 24: Taillight bright red
    "#e34c4e",  # 25: Taillight highlight
    "#e8edf3",  # 26: Plate & headlight off-white
    "#494d57",  # 27: Interior seat / plate band gray
    "#e3c88d",  # 28: ROAD DUST SUNLIT HIGHLIGHT
    "#c7a466",  # 29: ROAD DUST WARM TAN MIDTONE
    "#997745",  # 30: ROAD DUST UNDERSIDE SHADOW
    "#5c4629",  # 31: ROAD DUST 1PX OUTLINE & FLYING PEBBLES
]
assert len(SAHARA_PALETTE_V4_VFX) == 32

PALETTE_VFX_JSON_PATH = (
    r"~\.gemini\antigravity-cli\brain"
    r"\614a4a7e-5a9a-4536-bc3d-b4e6279d3956\scratch\orbit_palette_v4_vfx.json"
)

_PAL_VFX_RGB = np.array(
    [[int(h[1:3], 16), int(h[3:5], 16), int(h[5:7], 16)] for h in SAHARA_PALETTE_V4_VFX],
    dtype=np.uint8,
)
_PAL_VFX_LAB = _rgb_to_oklab(_PAL_VFX_RGB)

SMOKE_COLORS = {
    "hi": (220, 225, 232),   # #dce1e8
    "mid": (183, 191, 201),  # #b7bfc9
    "sh": (125, 134, 146),   # #7d8692
    "out": (95, 102, 114),   # #5f6672
}
DUST_COLORS = {
    "hi": (227, 200, 141),   # #e3c88d
    "mid": (199, 164, 102),  # #c7a466
    "sh": (153, 119, 69),    # #997745
    "out": (92, 70, 41),     # #5c4629
}


def snap_rgba_to_vfx_palette(rgba: np.ndarray) -> np.ndarray:
    out = rgba.copy()
    mask = out[:, :, 3] > 0
    if not np.any(mask):
        return out
    pix_lab = _rgb_to_oklab(out[:, :, :3][mask])
    diff = pix_lab[:, None, :] - _PAL_VFX_LAB[None, :, :]
    idx = np.argmin(np.sum(diff * diff, axis=2), axis=1)
    out[:, :, :3][mask] = _PAL_VFX_RGB[idx]
    out[:, :, 3][mask] = 255
    return out


# ---------------------------------------------------------------------------
# Clear Descriptive Angle & Frame Naming Helpers
# ---------------------------------------------------------------------------
CARDINAL_ANGLE_NAMES = {
    0: "000p0deg_front",
    8: "045p0deg_front_left_driver",
    16: "090p0deg_left_driver_side",
    24: "135p0deg_rear_left_driver",
    32: "180p0deg_rear",
    40: "225p0deg_rear_right_passenger",
    48: "270p0deg_right_passenger_side",
    56: "315p0deg_front_right_passenger",
}

SECTOR_ANGLE_NAMES = [
    "front_to_front_left",
    "front_left_to_left_side",
    "left_side_to_rear_left",
    "rear_left_to_rear",
    "rear_to_rear_right",
    "rear_right_to_right_side",
    "right_side_to_front_right",
    "front_right_to_front",
]

SHORT_8_LABELS = [
    "000 FRONT",
    "045 FL DRV",
    "090 LEFT",
    "135 RL DRV",
    "180 REAR",
    "225 RR PAS",
    "270 RIGHT",
    "315 FR PAS",
]


def angle_slug(i: int) -> str:
    if i in CARDINAL_ANGLE_NAMES:
        return f"a{i:02d}_{CARDINAL_ANGLE_NAMES[i]}"
    yaw_s = f"{i * 5.625:05.1f}".replace(".", "p")
    return f"a{i:02d}_{yaw_s}deg_{SECTOR_ANGLE_NAMES[i // 8]}"


IDLE_PHASES = [
    {
        "phase_idx": 0,
        "slug": "f01_of_04_body_up_puff_start",
        "label": "IDLE F1/4: BODY UP + PUFF START",
        "body_bob_y": +0.015,
        "body_pitch_deg": 0.0,
        "wheel_spin_deg": 0.0,
        # Fresh tight puff emerging at +X tailpipe + high fading upper wisp
        "smoke": [
            (+0.46, 0.295, -1.625, 0.068),
            (+0.50, 0.320, -1.680, 0.058),
            (+0.58, 0.485, -1.780, 0.044),
        ],
        "dust": [],
        "pebbles": [],
    },
    {
        "phase_idx": 1,
        "slug": "f02_of_04_body_mid_puff_rise",
        "label": "IDLE F2/4: BODY MID + PUFF RISE",
        "body_bob_y": 0.000,
        "body_pitch_deg": 0.0,
        "wheel_spin_deg": 0.0,
        "smoke": [
            (+0.46, 0.290, -1.615, 0.052),
            (+0.50, 0.345, -1.685, 0.082),
            (+0.55, 0.390, -1.745, 0.068),
            (+0.56, 0.330, -1.725, 0.052),
        ],
        "dust": [],
        "pebbles": [],
    },
    {
        "phase_idx": 2,
        "slug": "f03_of_04_body_down_puff_expand",
        "label": "IDLE F3/4: BODY DOWN + PUFF EXPAND",
        "body_bob_y": -0.012,
        "body_pitch_deg": 0.0,
        "wheel_spin_deg": 0.0,
        "smoke": [
            (+0.455, 0.285, -1.610, 0.044),
            (+0.515, 0.375, -1.710, 0.088),
            (+0.560, 0.435, -1.775, 0.080),
            (+0.495, 0.425, -1.750, 0.064),
        ],
        "dust": [],
        "pebbles": [],
    },
    {
        "phase_idx": 3,
        "slug": "f04_of_04_body_mid_puff_fade",
        "label": "IDLE F4/4: BODY MID + PUFF FADE",
        "body_bob_y": 0.000,
        "body_pitch_deg": 0.0,
        "wheel_spin_deg": 0.0,
        "smoke": [
            (+0.455, 0.290, -1.615, 0.052),
            (+0.545, 0.435, -1.750, 0.070),
            (+0.580, 0.495, -1.795, 0.052),
        ],
        "dust": [],
        "pebbles": [],
    },
]


def _make_drive_dust(phase: int):
    """Build symmetric 4-wheel road dust metaball spheres & pebbles tucked safely inside 6..249."""
    rear_base = [
        # Phase 0: surge just behind & outside rear tires (z >= -1.69 -> well inside spare tire bounds!)
        [
            (+0.74, 0.090, -1.20, 0.098),
            (+0.78, 0.155, -1.33, 0.130),
            (+0.75, 0.200, -1.46, 0.145),
            (+0.82, 0.135, -1.53, 0.118),
            (+0.73, 0.260, -1.62, 0.108),
            (+0.76, 0.155, -1.68, 0.085),
        ],
        # Phase 1: billow rising and trailing
        [
            (+0.73, 0.085, -1.18, 0.092),
            (+0.79, 0.170, -1.35, 0.135),
            (+0.77, 0.245, -1.49, 0.148),
            (+0.72, 0.305, -1.62, 0.118),
            (+0.83, 0.165, -1.61, 0.112),
            (+0.74, 0.210, -1.69, 0.080),
        ],
        # Phase 2: elongated trailing cloud
        [
            (+0.75, 0.100, -1.22, 0.108),
            (+0.78, 0.165, -1.38, 0.125),
            (+0.74, 0.220, -1.52, 0.135),
            (+0.81, 0.265, -1.66, 0.116),
            (+0.72, 0.150, -1.69, 0.092),
        ],
        # Phase 3: fresh kick-up at tire patch + dispersing upper wisp
        [
            (+0.74, 0.095, -1.19, 0.105),
            (+0.80, 0.180, -1.32, 0.138),
            (+0.76, 0.150, -1.45, 0.128),
            (+0.80, 0.250, -1.56, 0.120),
            (+0.73, 0.290, -1.67, 0.094),
        ],
    ][phase]

    front_base = [
        [(+0.77, 0.080, +0.86, 0.088), (+0.80, 0.125, +0.72, 0.098), (+0.76, 0.090, +0.58, 0.074)],
        [(+0.76, 0.075, +0.88, 0.082), (+0.81, 0.140, +0.71, 0.104), (+0.77, 0.100, +0.55, 0.070)],
        [(+0.78, 0.085, +0.84, 0.092), (+0.79, 0.120, +0.67, 0.095), (+0.79, 0.110, +0.53, 0.068)],
        [(+0.77, 0.088, +0.87, 0.092), (+0.80, 0.135, +0.74, 0.098), (+0.75, 0.090, +0.59, 0.076)],
    ][phase]

    spheres = []
    for lst in (rear_base, front_base):
        for x, y, z, r in lst:
            spheres.append((x, y, z, r))
            spheres.append((-x, y, z, r * 0.96))

    peb_offsets = [
        [(+0.86, 0.35, -1.55), (+0.88, 0.23, -1.66), (+0.85, 0.24, +0.62)],
        [(+0.85, 0.40, -1.60), (+0.87, 0.29, -1.48), (+0.86, 0.22, +0.56)],
        [(+0.87, 0.32, -1.64), (+0.83, 0.37, -1.52), (+0.85, 0.26, +0.66)],
        [(+0.84, 0.38, -1.50), (+0.88, 0.26, -1.62), (+0.87, 0.23, +0.60)],
    ][phase]
    pebbles = []
    for px, py, pz in peb_offsets:
        pebbles.append((px, py, pz))
        pebbles.append((-px, py + 0.02, pz - 0.03))
    return spheres, pebbles


DRIVE_PHASES = [
    {
        "phase_idx": 0,
        "slug": "f01_of_04_wheels_00deg_dust_surge",
        "label": "DRIVE F1/4: WHEELS 00DEG + DUST SURGE",
        "body_bob_y": 0.000,
        "body_pitch_deg": 0.00,
        "wheel_spin_deg": 0.0,
        "smoke": [(+0.46, 0.295, -1.62, 0.052), (+0.52, 0.320, -1.72, 0.062)],
        "dust": _make_drive_dust(0)[0],
        "pebbles": _make_drive_dust(0)[1],
    },
    {
        "phase_idx": 1,
        "slug": "f02_of_04_wheels_18deg_dust_billow",
        "label": "DRIVE F2/4: WHEELS 18DEG + DUST BILLOW",
        "body_bob_y": +0.018,
        "body_pitch_deg": 0.00,
        "wheel_spin_deg": 18.0,
        "smoke": [(+0.46, 0.300, -1.63, 0.055), (+0.54, 0.335, -1.74, 0.055)],
        "dust": _make_drive_dust(1)[0],
        "pebbles": _make_drive_dust(1)[1],
    },
    {
        "phase_idx": 2,
        "slug": "f03_of_04_wheels_36deg_dust_trail",
        "label": "DRIVE F3/4: WHEELS 36DEG + DUST TRAIL",
        "body_bob_y": 0.000,
        "body_pitch_deg": 0.00,
        "wheel_spin_deg": 36.0,
        "smoke": [(+0.455, 0.290, -1.61, 0.048), (+0.51, 0.320, -1.70, 0.064)],
        "dust": _make_drive_dust(2)[0],
        "pebbles": _make_drive_dust(2)[1],
    },
    {
        "phase_idx": 3,
        "slug": "f04_of_04_wheels_54deg_dust_kick",
        "label": "DRIVE F4/4: WHEELS 54DEG + DUST KICK",
        "body_bob_y": -0.014,
        "body_pitch_deg": 0.00,
        "wheel_spin_deg": 54.0,
        "smoke": [(+0.46, 0.295, -1.62, 0.052), (+0.55, 0.335, -1.75, 0.050)],
        "dust": _make_drive_dust(3)[0],
        "pebbles": _make_drive_dust(3)[1],
    },
]


# ---------------------------------------------------------------------------
# 3D Depth-Tested Metaball VFX Compositor (Crisp Cel Shade + 1px Outline)
# ---------------------------------------------------------------------------
def _composite_metaballs(
    rgba_u8: np.ndarray,
    depth_buf: np.ndarray,
    spheres: list,
    palette_dict: dict,
    V: np.ndarray,
    focal_1x: float,
    cx_1x: float,
    cy_1x: float,
    dy_shift: int,
    width: int = 256,
    height: int = 192,
    pebbles: list = None,
):
    if not spheres and not pebbles:
        return rgba_u8, depth_buf

    field = np.zeros((height, width), dtype=np.float32)
    cloud_depth = np.full((height, width), 1e6, dtype=np.float32)
    off_x = np.zeros((height, width), dtype=np.float32)
    off_y = np.zeros((height, width), dtype=np.float32)
    weight_sum = np.zeros((height, width), dtype=np.float32)

    for wx, wy, wz, rad in spheres:
        pv = V @ np.array([wx, wy, wz, 1.0], dtype=np.float32)
        neg_z = max(float(-pv[2]), 0.25)
        sx = cx_1x + focal_1x * float(pv[0]) / neg_z
        sy = (cy_1x - focal_1x * float(pv[1]) / neg_z) + dy_shift
        sr = max(focal_1x * rad / neg_z, 1.5)

        minx = max(1, int(math.floor(sx - sr * 1.15)))
        maxx = min(width - 2, int(math.ceil(sx + sr * 1.15)))
        miny = max(1, int(math.floor(sy - sr * 1.15)))
        maxy = min(height - 2, int(math.ceil(sy + sr * 1.15)))
        if minx > maxx or miny > maxy:
            continue

        xs = np.arange(minx, maxx + 1, dtype=np.float32) + 0.5
        ys = np.arange(miny, maxy + 1, dtype=np.float32) + 0.5
        gx, gy = np.meshgrid(xs, ys)
        dx = (gx - sx) / sr
        dy = (gy - sy) / sr
        d2 = dx * dx + dy * dy
        contrib = np.maximum(0.0, 1.0 - d2) ** 2

        field[miny:maxy + 1, minx:maxx + 1] += contrib
        sphere_z = np.where(contrib > 0.02, neg_z - rad * np.sqrt(np.maximum(0.0, 1.0 - d2)), 1e6)
        sub_cd = cloud_depth[miny:maxy + 1, minx:maxx + 1]
        cloud_depth[miny:maxy + 1, minx:maxx + 1] = np.minimum(sub_cd, sphere_z)
        off_x[miny:maxy + 1, minx:maxx + 1] += dx * contrib
        off_y[miny:maxy + 1, minx:maxx + 1] += dy * contrib
        weight_sum[miny:maxy + 1, minx:maxx + 1] += contrib

    # Visible cloud interior: F >= 0.34 AND closer to camera than solid vehicle geometry (+small cushion)
    raw_cloud = field >= 0.34
    vis_cloud = raw_cloud & (cloud_depth < (depth_buf + 0.03))
    if np.any(vis_cloud):
        nx = off_x / np.maximum(weight_sum, 1e-5)
        ny = off_y / np.maximum(weight_sum, 1e-5)
        # Top-left key light in screen coords: (-0.55, -0.83)
        light_val = (-0.55 * nx - 0.83 * ny)

        hi_col = np.array(palette_dict["hi"], dtype=np.uint8)
        mid_col = np.array(palette_dict["mid"], dtype=np.uint8)
        sh_col = np.array(palette_dict["sh"], dtype=np.uint8)

        shade_rgb = np.where(
            (light_val > 0.18)[..., None],
            hi_col[None, None, :],
            np.where((light_val > -0.24)[..., None], mid_col[None, None, :], sh_col[None, None, :]),
        )
        rgba_u8[:, :, :3][vis_cloud] = shade_rgb[vis_cloud]
        rgba_u8[:, :, 3][vis_cloud] = 255
        depth_buf[vis_cloud] = cloud_depth[vis_cloud]

        # Crisp 1px colored-dark outline around visible cloud boundary (never over foreground jeep parts!)
        out_col = np.array(palette_dict["out"], dtype=np.uint8)
        cloud_edge = np.zeros_like(vis_cloud)
        for oy, ox in ((-1, 0), (1, 0), (0, -1), (0, 1)):
            nbr_cloud = np.roll(np.roll(vis_cloud, oy, axis=0), ox, axis=1)
            nbr_depth = np.roll(np.roll(cloud_depth, oy, axis=0), ox, axis=1)
            if oy == -1: nbr_cloud[-1, :] = False
            if oy == 1:  nbr_cloud[0, :] = False
            if ox == -1: nbr_cloud[:, -1] = False
            if ox == 1:  nbr_cloud[:, 0] = False
            cloud_edge |= (~vis_cloud) & nbr_cloud & (nbr_depth < (depth_buf + 0.05))
        # Clamp safely within PixelForge margin bounds [6..249] x [6..185]
        cloud_edge[:6, :] = False
        cloud_edge[-6:, :] = False
        cloud_edge[:, :6] = False
        cloud_edge[:, -6:] = False
        rgba_u8[:, :, :3][cloud_edge] = out_col
        rgba_u8[:, :, 3][cloud_edge] = 255

    # Small crisp 1px flying dirt pebbles
    if pebbles:
        peb_col = np.array(palette_dict["out"], dtype=np.uint8)
        for wx, wy, wz in pebbles:
            pv = V @ np.array([wx, wy, wz, 1.0], dtype=np.float32)
            neg_z = max(float(-pv[2]), 0.25)
            px_i = int(round(cx_1x + focal_1x * float(pv[0]) / neg_z))
            py_i = int(round((cy_1x - focal_1x * float(pv[1]) / neg_z) + dy_shift))
            if 6 <= px_i < width - 6 and 6 <= py_i < height - 6:
                if neg_z < depth_buf[py_i, px_i] + 0.02:
                    rgba_u8[py_i, px_i, :3] = peb_col
                    rgba_u8[py_i, px_i, 3] = 255
                    if px_i + 1 < width - 6 and ((px_i + py_i) % 2 == 0):
                        rgba_u8[py_i, px_i + 1, :3] = palette_dict["sh"]
                        rgba_u8[py_i, px_i + 1, 3] = 255

    return rgba_u8, depth_buf


# ---------------------------------------------------------------------------
# Animated 2x-SSAA View Renderer (Exact Ground-Locked Wheels + 3D VFX)
# ---------------------------------------------------------------------------
def render_animated_view(
    parts_data,
    yaw_deg: float,
    phase_cfg: dict,
    width: int = 256,
    height: int = 192,
    pitch_deg: float = 4.8,
    fov_y_deg: float = 21.5,
    cam_dist: float = 8.35,
    center_y: float = 0.86,
    ground_y: int = 168,
    ssaa: int = 2,
) -> np.ndarray:
    body_bob_y = float(phase_cfg.get("body_bob_y", 0.0))
    body_pitch_deg = float(phase_cfg.get("body_pitch_deg", 0.0))
    wheel_spin_deg = float(phase_cfg.get("wheel_spin_deg", 0.0))

    w_hi, h_hi = width * ssaa, height * ssaa
    focal_hi = 0.5 * h_hi / math.tan(math.radians(fov_y_deg * 0.5))
    cx_hi, cy_hi = w_hi * 0.5, h_hi * 0.5

    V = trans(0.0, 0.0, -cam_dist) @ rot_x(math.radians(pitch_deg)) @ rot_y(math.radians(-yaw_deg)) @ trans(0.0, -center_y, 0.0)
    body_xf = trans(0.0, body_bob_y, 0.0) @ rot_x(math.radians(body_pitch_deg))
    ws_norm = np.array(WS_NORMAL, dtype=np.float32)

    ldir_view = np.array([-0.36, 0.78, 0.51], dtype=np.float32)
    ldir_view /= np.linalg.norm(ldir_view)

    color_hi = np.zeros((h_hi, w_hi, 4), dtype=np.float32)
    depth_hi = np.full((h_hi, w_hi), 1e6, dtype=np.float32)
    sid_hi = np.zeros((h_hi, w_hi), dtype=np.int32)
    mid_hi = np.full((h_hi, w_hi), -1, dtype=np.int32)
    nvy_hi = np.zeros((h_hi, w_hi), dtype=np.float32)
    glass_depth = None

    def part_matrix(name, pivot):
        px, py, pz = pivot
        T = trans(px, py, pz)
        if name in ("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr"):
            # Wheels stay firmly planted on the ground and roll forward (+wheel_spin_deg)
            return T @ rot_x(math.radians(wheel_spin_deg))
        # All sprung components bob/pitch with engine/road suspension
        return body_xf @ T

    for glass_pass in (False, True):
        if glass_pass:
            glass_depth = depth_hi.copy()

        for name, pid, is_glass, pivot, verts in parts_data:
            if is_glass != glass_pass or verts.shape[0] == 0:
                continue
            M = part_matrix(name, pivot)
            MV = V @ M
            R3, VR3 = M[:3, :3], MV[:3, :3]

            pos_local = verts[:, 0:3]
            pos_h = np.hstack([pos_local, np.ones((pos_local.shape[0], 1), dtype=np.float32)])
            pos_w = (M @ pos_h.T).T[:, :3]
            pos_v = (MV @ pos_h.T).T[:, :3]
            nrm_w = (R3 @ verts[:, 3:6].T).T
            nrm_v = (VR3 @ verts[:, 3:6].T).T

            neg_z = np.maximum(-pos_v[:, 2], 0.25)
            inv_z = 1.0 / neg_z
            sx = cx_hi + focal_hi * pos_v[:, 0] * inv_z
            sy = cy_hi - focal_hi * pos_v[:, 1] * inv_z
            sz = neg_z

            ntris = pos_local.shape[0] // 3
            for ti in range(ntris):
                i0 = ti * 3
                e1x, e1y = sx[i0 + 1] - sx[i0], sy[i0 + 1] - sy[i0]
                e2x, e2y = sx[i0 + 2] - sx[i0], sy[i0 + 2] - sy[i0]
                if not glass_pass and (e1x * e2y - e1y * e2x) >= 0.0:
                    continue

                x0, x1, x2 = sx[i0], sx[i0 + 1], sx[i0 + 2]
                y0, y1, y2 = sy[i0], sy[i0 + 1], sy[i0 + 2]
                iz0, iz1, iz2 = inv_z[i0], inv_z[i0 + 1], inv_z[i0 + 2]
                minx = max(0, int(math.floor(min(x0, x1, x2))))
                maxx = min(w_hi - 1, int(math.ceil(max(x0, x1, x2))))
                miny = max(0, int(math.floor(min(y0, y1, y2))))
                maxy = min(h_hi - 1, int(math.ceil(max(y0, y1, y2))))
                if minx > maxx or miny > maxy:
                    continue
                denom = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
                if abs(denom) < 1e-6:
                    continue

                xs = np.arange(minx, maxx + 1, dtype=np.float32) + 0.5
                ys = np.arange(miny, maxy + 1, dtype=np.float32) + 0.5
                gx, gy = np.meshgrid(xs, ys)
                w0 = ((y1 - y2) * (gx - x2) + (x2 - x1) * (gy - y2)) / denom
                w1 = ((y2 - y0) * (gx - x2) + (x0 - x2) * (gy - y2)) / denom
                w2 = 1.0 - w0 - w1
                inside = (w0 >= -1e-4) & (w1 >= -1e-4) & (w2 >= -1e-4)
                if not np.any(inside):
                    continue

                iz_pix = w0 * iz0 + w1 * iz1 + w2 * iz2
                zpix = 1.0 / np.maximum(iz_pix, 1e-5)
                sub_d = (glass_depth if glass_pass else depth_hi)[miny:maxy + 1, minx:maxx + 1]
                mask = inside & (zpix < sub_d)
                if not np.any(mask):
                    continue

                pw0 = (w0 * iz0) * zpix
                pw1 = (w1 * iz1) * zpix
                pw2 = 1.0 - pw0 - pw1

                nw_interp = pw0[..., None] * nrm_w[i0] + pw1[..., None] * nrm_w[i0 + 1] + pw2[..., None] * nrm_w[i0 + 2]
                nw_len = np.linalg.norm(nw_interp, axis=2, keepdims=True)
                nw_interp = nw_interp / np.where(nw_len < 1e-6, 1.0, nw_len)

                nv_interp = pw0[..., None] * nrm_v[i0] + pw1[..., None] * nrm_v[i0 + 1] + pw2[..., None] * nrm_v[i0 + 2]
                nv_len = np.linalg.norm(nv_interp, axis=2, keepdims=True)
                nv_interp = nv_interp / np.where(nv_len < 1e-6, 1.0, nv_len)

                ndotl = np.sum(nv_interp * ldir_view, axis=2)
                mid = int(round(verts[i0, 9]))
                sid = int(round(verts[i0, 10]))
                base_col = verts[i0, 6:9]

                if not glass_pass:
                    pw = pw0[..., None] * pos_w[i0] + pw1[..., None] * pos_w[i0 + 1] + pw2[..., None] * pos_w[i0 + 2]
                    px_w, py_w, pz_w = pw[..., 0], pw[..., 1], pw[..., 2]

                    band = np.where(
                        (ndotl > 0.58) | (nw_interp[..., 1] > 0.80),
                        1.24,
                        np.where(ndotl > 0.06, 1.04, np.where(ndotl > -0.26, 0.88, 0.72)),
                    )
                    band = np.where(nw_interp[..., 1] < -0.50, 0.62, band)

                    ao = np.ones_like(band)
                    if sid in (1, 2, 3, 4):
                        near_fw = (np.abs(px_w) > 0.50) & (py_w < 0.82) & (pz_w > 0.65) & (pz_w < 1.50)
                        near_rw = (np.abs(px_w) > 0.50) & (py_w < 0.82) & (pz_w > -1.42) & (pz_w < -0.50)
                        ao = np.where(near_fw | near_rw, 0.80, ao)
                        ao = np.where(py_w < 0.52, np.minimum(ao, 0.82), ao)
                    if sid == 13:
                        ao = np.where((pz_w < 0.55) & (py_w < 1.135), 0.88, ao)

                    if mid in (2, 3, 4, 5, 6, 7, 8, 10) or np.all(base_col > 0.85):
                        band = np.maximum(band, 0.98)
                        ao = np.ones_like(band)
                    elif float(np.max(base_col)) < 0.18:
                        band = np.minimum(band, 0.86)

                    pix_rgb = np.clip(base_col[None, None, :] * (band * ao)[..., None], 0.0, 1.0)
                    sub_d[mask] = zpix[mask]
                    color_hi[miny:maxy + 1, minx:maxx + 1, :3][mask] = pix_rgb[mask]
                    color_hi[miny:maxy + 1, minx:maxx + 1, 3][mask] = 1.0
                    sid_hi[miny:maxy + 1, minx:maxx + 1][mask] = sid
                    mid_hi[miny:maxy + 1, minx:maxx + 1][mask] = mid
                    nvy_hi[miny:maxy + 1, minx:maxx + 1][mask] = nw_interp[..., 1][mask]
                else:
                    u = gx / float(w_hi)
                    v = gy / float(h_hi)
                    diag = u + v
                    sheen = (diag > 0.745) & (diag < 0.760)
                    gcol = np.where(
                        sheen[..., None],
                        np.array([0.345, 0.416, 0.486], dtype=np.float32)[None, None, :],
                        np.array([0.259, 0.322, 0.384], dtype=np.float32)[None, None, :],
                    )
                    a = np.where(sheen, 0.72, 0.65)
                    sub_d[mask] = zpix[mask]
                    dst = color_hi[miny:maxy + 1, minx:maxx + 1, :3]
                    dst[mask] = gcol[mask] * a[mask][..., None] + dst[mask] * (1.0 - a[mask][..., None])
                    color_hi[miny:maxy + 1, minx:maxx + 1, 3][mask] = 1.0
                    mid_hi[miny:maxy + 1, minx:maxx + 1][mask] = int(MAT_GLASS)
                    sid_hi[miny:maxy + 1, minx:maxx + 1][mask] = sid

    # 2x2 SSAA -> native 256x192 resolve
    a_blk = color_hi[:, :, 3].reshape(height, ssaa, width, ssaa)
    d_blk = depth_hi.reshape(height, ssaa, width, ssaa)
    c_blk = color_hi[:, :, :3].reshape(height, ssaa, width, ssaa, 3)
    s_blk = sid_hi.reshape(height, ssaa, width, ssaa)
    m_blk = mid_hi.reshape(height, ssaa, width, ssaa)
    n_blk = nvy_hi.reshape(height, ssaa, width, ssaa)

    solid_cnt = (a_blk > 0.5).sum(axis=(1, 3))
    keep = solid_cnt >= 2

    d_valid = np.where(a_blk > 0.5, d_blk, 1e9)
    flat_d = d_valid.transpose(0, 2, 1, 3).reshape(height, width, ssaa * ssaa)
    best_idx = np.argmin(flat_d, axis=2)
    yy_i, xx_i = np.meshgrid(np.arange(height), np.arange(width), indexing="ij")

    flat_c = c_blk.transpose(0, 2, 1, 3, 4).reshape(height, width, ssaa * ssaa, 3)
    flat_s = s_blk.transpose(0, 2, 1, 3).reshape(height, width, ssaa * ssaa)
    flat_m = m_blk.transpose(0, 2, 1, 3).reshape(height, width, ssaa * ssaa)
    flat_n = n_blk.transpose(0, 2, 1, 3).reshape(height, width, ssaa * ssaa)
    flat_d0 = flat_d[yy_i, xx_i, best_idx]

    best_s = flat_s[yy_i, xx_i, best_idx]
    best_m = flat_m[yy_i, xx_i, best_idx]
    flat_a = a_blk.transpose(0, 2, 1, 3).reshape(height, width, ssaa * ssaa) > 0.5
    same_sm = flat_a & (flat_s == best_s[..., None]) & (flat_m == best_m[..., None])
    sm_cnt = np.maximum(same_sm.sum(axis=2, keepdims=True), 1)
    avg_c = (flat_c * same_sm[..., None]).sum(axis=2) / sm_cnt

    color_buf = np.zeros((height, width, 4), dtype=np.float32)
    color_buf[:, :, :3] = np.where(keep[..., None], avg_c, 0.0)
    color_buf[:, :, 3] = np.where(keep, 1.0, 0.0)
    depth_buf = np.where(keep, flat_d0, 1e6)
    sid_buf = np.where(keep, best_s, 0)
    mid_buf = np.where(keep, best_m, -1)
    nvy_buf = np.where(keep, flat_n[yy_i, xx_i, best_idx], 0.0)

    # Pass 2: Crisp 1px top-edge bevel highlight
    out = color_buf.copy()
    solid = sid_buf > 0
    is_body = mid_buf == int(MAT_BODY)
    top_edge_body = is_body & (nvy_buf > 0.62)
    below_top = np.roll(top_edge_body, 1, axis=0)
    below_top[0, :] = False
    dep_up = np.roll(depth_buf, 1, axis=0)
    dep_up[0, :] = depth_buf[0, :]
    is_bevel = (
        is_body
        & (nvy_buf <= 0.55)
        & below_top
        & (sid_buf == np.roll(sid_buf, 1, axis=0))
        & (np.abs(depth_buf - dep_up) < 0.08)
    )
    out[is_bevel, :3] = np.array([0.353, 0.506, 0.667], dtype=np.float32)

    # Pass 3: Interior panel seams + 1px #0a101c outer silhouette
    for dy, dx in ((1, 0), (0, 1)):
        sid_n = np.roll(np.roll(sid_buf, dy, axis=0), dx, axis=1)
        dep_n = np.roll(np.roll(depth_buf, dy, axis=0), dx, axis=1)
        part_diff = (sid_buf != sid_n) & (sid_n > 0) & (dep_n >= depth_buf - 0.04)
        depth_jump = (dep_n - depth_buf) > 0.28
        seam = solid & (part_diff | depth_jump)
        out[seam, :3] = np.where(
            (mid_buf[seam, None] == int(MAT_BODY)),
            np.array([0.118, 0.200, 0.310], dtype=np.float32),
            np.array([0.039, 0.063, 0.110], dtype=np.float32),
        )

    depth_out = depth_buf.copy()
    for dy, dx in ((-1, 0), (1, 0), (0, -1), (0, 1)):
        shifted = np.roll(np.roll(solid, dy, axis=0), dx, axis=1)
        sdep = np.roll(np.roll(depth_buf, dy, axis=0), dx, axis=1)
        if dy == -1: shifted[-1, :] = False
        if dy == 1:  shifted[0, :] = False
        if dx == -1: shifted[:, -1] = False
        if dx == 1:  shifted[:, 0] = False
        edge_out = (~solid) & shifted
        out[edge_out, :3] = np.array([0.039, 0.063, 0.110], dtype=np.float32)
        out[edge_out, 3] = 1.0
        depth_out[edge_out] = np.minimum(depth_out[edge_out], sdep[edge_out])

    rgba_jeep = (np.clip(out, 0.0, 1.0) * 255.0 + 0.5).astype(np.uint8)

    # CRITICAL GROUND ANCHOR: compute vertical shift strictly from PLANTED WHEEL pixels (sid 6..9),
    # including 1px bottom outline under wheels, so dust never jitters tire height and body bobs cleanly!
    wheel_mask = np.isin(sid_buf, [6, 7, 8, 9])
    wy_nz, _ = np.where(wheel_mask)
    if len(wy_nz) > 0:
        max_y_wheel = int(wy_nz.max()) + 1  # +1 includes the 1px outer tire outline below rim
    else:
        ys_nz, _ = np.where(rgba_jeep[:, :, 3] > 0)
        max_y_wheel = int(ys_nz.max()) if len(ys_nz) > 0 else ground_y
    dy_shift = ground_y - max_y_wheel

    if dy_shift != 0:
        shifted_rgba = np.zeros_like(rgba_jeep)
        shifted_depth = np.full_like(depth_out, 1e6)
        src_y0 = max(0, -dy_shift)
        src_y1 = min(height, height - dy_shift)
        dst_y0 = max(0, dy_shift)
        dst_y1 = dst_y0 + (src_y1 - src_y0)
        shifted_rgba[dst_y0:dst_y1, :, :] = rgba_jeep[src_y0:src_y1, :, :]
        shifted_depth[dst_y0:dst_y1, :] = depth_out[src_y0:src_y1, :]
        rgba_jeep = shifted_rgba
        depth_out = shifted_depth

    # Composite 3D Depth-Tested Metaball VFX (Road Dust + Exhaust Smoke)
    focal_1x = 0.5 * height / math.tan(math.radians(fov_y_deg * 0.5))
    cx_1x, cy_1x = width * 0.5, height * 0.5

    if phase_cfg.get("dust") or phase_cfg.get("pebbles"):
        rgba_jeep, depth_out = _composite_metaballs(
            rgba_jeep, depth_out,
            phase_cfg.get("dust", []),
            DUST_COLORS,
            V, focal_1x, cx_1x, cy_1x, dy_shift,
            width=width, height=height,
            pebbles=phase_cfg.get("pebbles"),
        )

    if phase_cfg.get("smoke"):
        # Exhaust puff follows the body slightly as tailpipe is mounted near rear frame/body
        V_exh = V @ trans(0.0, body_bob_y * 0.6, 0.0)
        rgba_jeep, depth_out = _composite_metaballs(
            rgba_jeep, depth_out,
            phase_cfg["smoke"],
            SMOKE_COLORS,
            V_exh, focal_1x, cx_1x, cy_1x, dy_shift,
            width=width, height=height,
        )

    return snap_rgba_to_vfx_palette(rgba_jeep)


# ---------------------------------------------------------------------------
# Crisp 5x7 Bitmap Font Helper (for Clearly Labeled Inspection Sheets)
# ---------------------------------------------------------------------------
_FONT_5X7 = {
    " ": [0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00],
    "0": [0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E],
    "1": [0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E],
    "2": [0x0E, 0x11, 0x01, 0x06, 0x08, 0x10, 0x1F],
    "3": [0x0E, 0x11, 0x01, 0x06, 0x01, 0x11, 0x0E],
    "4": [0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02],
    "5": [0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E],
    "6": [0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E],
    "7": [0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08],
    "8": [0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E],
    "9": [0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C],
    "A": [0x0E, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11],
    "B": [0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E],
    "C": [0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E],
    "D": [0x1C, 0x12, 0x11, 0x11, 0x11, 0x12, 0x1C],
    "E": [0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F],
    "F": [0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10],
    "G": [0x0E, 0x11, 0x10, 0x17, 0x11, 0x11, 0x0F],
    "H": [0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11],
    "I": [0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E],
    "J": [0x07, 0x02, 0x02, 0x02, 0x12, 0x12, 0x0C],
    "K": [0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11],
    "L": [0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F],
    "M": [0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11],
    "N": [0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11],
    "O": [0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E],
    "P": [0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10],
    "R": [0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11],
    "S": [0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E],
    "T": [0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04],
    "U": [0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E],
    "V": [0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04],
    "W": [0x11, 0x11, 0x11, 0x15, 0x15, 0x1B, 0x11],
    "X": [0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11],
    "Y": [0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04],
    ":": [0x00, 0x0C, 0x0C, 0x00, 0x0C, 0x0C, 0x00],
    "+": [0x00, 0x04, 0x04, 0x1F, 0x04, 0x04, 0x00],
    "/": [0x01, 0x02, 0x02, 0x04, 0x08, 0x08, 0x10],
    "|": [0x04, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04],
    "-": [0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00],
}


def draw_text(canvas: np.ndarray, x: int, y: int, text: str, color=(232, 237, 243), scale: int = 2):
    H, W, _ = canvas.shape
    cx = x
    for ch in text.upper():
        rows = _FONT_5X7.get(ch, _FONT_5X7[" "])
        for ry, bits in enumerate(rows):
            for rx in range(5):
                if (bits >> (4 - rx)) & 1:
                    py0, px0 = y + ry * scale, cx + rx * scale
                    if 0 <= px0 and px0 + scale <= W and 0 <= py0 and py0 + scale <= H:
                        canvas[py0:py0 + scale, px0:px0 + scale, :3] = color
                        canvas[py0:py0 + scale, px0:px0 + scale, 3] = 255
        cx += 6 * scale


# ---------------------------------------------------------------------------
# Palette & Multiprocessing Worker Helpers
# ---------------------------------------------------------------------------
def save_vfx_palette_json():
    os.makedirs(os.path.dirname(PALETTE_VFX_JSON_PATH), exist_ok=True)
    with open(PALETTE_VFX_JSON_PATH, "w", encoding="utf-8") as f:
        json.dump({
            "palette": SAHARA_PALETTE_V4_VFX,
            "count": len(SAHARA_PALETTE_V4_VFX),
            "source": "v4 approved Jeep Sahara + idle exhaust smoke + driving Sahara sand dust",
        }, f, indent=2)
    print(f"Saved {len(SAHARA_PALETTE_V4_VFX)}-color VFX palette -> {PALETTE_VFX_JSON_PATH}")


_WORKER_PARTS = None


def _init_worker():
    global _WORKER_PARTS
    parts = build_all_parts()
    _WORKER_PARTS = [(p.name, p.part_id, p.is_glass, p.pivot, p.to_local_float_array()) for p in parts]


def _render_job(job):
    state_key, phase_idx, angle_idx = job
    phase_cfg = IDLE_PHASES[phase_idx] if state_key == "idle" else DRIVE_PHASES[phase_idx]
    yaw = angle_idx * 5.625
    frame = render_animated_view(_WORKER_PARTS, yaw_deg=yaw, phase_cfg=phase_cfg)
    ys, xs = np.where(frame[:, :, 3] > 0)
    bounds = (int(xs.min()), int(xs.max()), int(ys.min()), int(ys.max()))
    return state_key, phase_idx, angle_idx, frame, bounds


# ---------------------------------------------------------------------------
# Verify & Full Render Entry Points
# ---------------------------------------------------------------------------
def run_verify():
    save_vfx_palette_json()
    _init_worker()

    sample_angles = [i * 8 for i in range(8)]  # 0, 8, 16, 24, 32, 40, 48, 56
    cw, ch = 256, 192
    hdr_h = 34
    row_hdr_h = 24

    specs = [
        (
            "idle_exhaust",
            IDLE_PHASES,
            r"G:\image-gen\outputs\01_jeep_sahara_idle_exhaust\jeep_sahara_idle_exhaust_4frames_x_8angles_labeled_sheet.png",
        ),
        (
            "driving",
            DRIVE_PHASES,
            r"G:\image-gen\outputs\02_jeep_sahara_driving\jeep_sahara_drive_4frames_x_8angles_labeled_sheet.png",
        ),
    ]

    for state_name, phases, out_path in specs:
        t0 = time.time()
        sheet_w = 8 * cw
        sheet_h = hdr_h + 4 * (row_hdr_h + ch)
        sheet = np.full((sheet_h, sheet_w, 4), [24, 30, 42, 255], dtype=np.uint8)

        # Column angle headers
        for col, ai in enumerate(sample_angles):
            cx = col * cw
            sheet[0:hdr_h, cx:cx + cw] = [32, 40, 56, 255]
            draw_text(sheet, cx + 14, 10, SHORT_8_LABELS[col], color=(220, 228, 240), scale=2)

        min_x, max_x, min_y, max_y = cw, -1, ch, -1
        for p_idx, phase_cfg in enumerate(phases):
            ry0 = hdr_h + p_idx * (row_hdr_h + ch)
            sheet[ry0:ry0 + row_hdr_h, :] = [18, 23, 33, 255]
            draw_text(sheet, 12, ry0 + 5, phase_cfg["label"], color=(240, 204, 130), scale=2)

            for col, ai in enumerate(sample_angles):
                frame = render_animated_view(_WORKER_PARTS, yaw_deg=ai * 5.625, phase_cfg=phase_cfg)
                ys, xs = np.where(frame[:, :, 3] > 0)
                min_x = min(min_x, int(xs.min()))
                max_x = max(max_x, int(xs.max()))
                min_y = min(min_y, int(ys.min()))
                max_y = max(max_y, int(ys.max()))

                # Composite onto clean dark slate tile backing so white smoke & outlines pop cleanly
                cy0 = ry0 + row_hdr_h
                cx0 = col * cw
                tile_bg = np.full((ch, cw, 3), [38, 46, 60], dtype=np.float32)
                a = frame[:, :, 3:4].astype(np.float32) / 255.0
                sheet[cy0:cy0 + ch, cx0:cx0 + cw, :3] = (
                    frame[:, :, :3].astype(np.float32) * a + tile_bg * (1.0 - a) + 0.5
                ).astype(np.uint8)
                sheet[cy0:cy0 + ch, cx0:cx0 + cw, 3] = 255

        save_png_rgba(out_path, sheet)
        print(
            f"[{state_name}] 32-frame verify time={time.time() - t0:.2f}s | "
            f"union bounds x=[{min_x}..{max_x}] y=[{min_y}..{max_y}] -> {out_path}"
        )


def _write_atlas_json(path: str, image_name: str, state_label: str, phase_slug: str, cw: int = 256, ch: int = 192):
    frames_meta = {}
    for i in range(64):
        r, c = divmod(i, 8)
        frames_meta[f"{state_label}_{phase_slug}_{angle_slug(i)}.png"] = {
            "frame": {"x": c * cw, "y": r * ch, "w": cw, "h": ch},
            "rotated": False,
            "trimmed": False,
            "spriteSourceSize": {"x": 0, "y": 0, "w": cw, "h": ch},
            "sourceSize": {"w": cw, "h": ch},
            "angleDeg": round(i * 5.625, 3),
        }
    with open(path, "w", encoding="utf-8") as f:
        json.dump({
            "frames": frames_meta,
            "meta": {
                "app": "build_jeep_sahara_v4 + render_jeep_v4_animations",
                "image": image_name,
                "size": {"w": cw * 8, "h": ch * 8},
                "scale": "1",
            },
        }, f, indent=2)


def run_render_all():
    save_vfx_palette_json()
    cw, ch = 256, 192

    idle_ws = r"G:\Programming\OBDII-MEGA2560-ELM327\2d sprites\pixelforge\idle_exhaust_64"
    drive_ws = r"G:\Programming\OBDII-MEGA2560-ELM327\2d sprites\pixelforge\drive_64"
    idle_rem = r"G:\image-gen\outputs\01_jeep_sahara_idle_exhaust"
    drive_rem = r"G:\image-gen\outputs\02_jeep_sahara_driving"

    for root in (idle_ws, drive_ws, idle_rem, drive_rem):
        os.makedirs(root, exist_ok=True)
    for root in (idle_ws, drive_ws):
        os.makedirs(os.path.join(root, "frames"), exist_ok=True)
        os.makedirs(os.path.join(root, "atlases"), exist_ok=True)
    for root in (idle_rem, drive_rem):
        os.makedirs(os.path.join(root, "atlases"), exist_ok=True)
        os.makedirs(os.path.join(root, "sample_8angles_frames"), exist_ok=True)

    # Refresh verify sheets as well
    run_verify()

    jobs = []
    for p_idx in range(4):
        for a_idx in range(64):
            jobs.append(("idle", p_idx, a_idx))
            jobs.append(("drive", p_idx, a_idx))

    idle_atlases = [np.zeros((ch * 8, cw * 8, 4), dtype=np.uint8) for _ in range(4)]
    drive_atlases = [np.zeros((ch * 8, cw * 8, 4), dtype=np.uint8) for _ in range(4)]
    bounds_all = {
        "idle": [cw, -1, ch, -1],
        "drive": [cw, -1, ch, -1],
    }

    t0 = time.time()
    workers = min(8, os.cpu_count() or 4)
    print(f"Rendering {len(jobs)} total animation frames across {workers} workers...")
    completed = 0
    with ProcessPoolExecutor(max_workers=workers, initializer=_init_worker) as ex:
        for state_key, phase_idx, angle_idx, frame, (x0, x1, y0, y1) in ex.map(_render_job, jobs, chunksize=8):
            b = bounds_all[state_key]
            b[0] = min(b[0], x0)
            b[1] = max(b[1], x1)
            b[2] = min(b[2], y0)
            b[3] = max(b[3], y1)

            r, c = divmod(angle_idx, 8)
            ang_s = angle_slug(angle_idx)
            if state_key == "idle":
                p_slug = IDLE_PHASES[phase_idx]["slug"]
                fname = f"jeep_sahara_idle_exhaust_{p_slug}_{ang_s}.png"
                save_png_rgba(os.path.join(idle_ws, "frames", fname), frame)
                if angle_idx % 8 == 0:
                    save_png_rgba(os.path.join(idle_rem, "sample_8angles_frames", fname), frame)
                idle_atlases[phase_idx][r * ch:(r + 1) * ch, c * cw:(c + 1) * cw] = frame
            else:
                p_slug = DRIVE_PHASES[phase_idx]["slug"]
                fname = f"jeep_sahara_drive_{p_slug}_{ang_s}.png"
                save_png_rgba(os.path.join(drive_ws, "frames", fname), frame)
                if angle_idx % 8 == 0:
                    save_png_rgba(os.path.join(drive_rem, "sample_8angles_frames", fname), frame)
                drive_atlases[phase_idx][r * ch:(r + 1) * ch, c * cw:(c + 1) * cw] = frame

            completed += 1
            if completed % 64 == 0:
                print(f"  Rendered {completed}/{len(jobs)} frames [{time.time() - t0:.1f}s]")

    for p_idx in range(4):
        p_slug_i = IDLE_PHASES[p_idx]["slug"]
        aname_i = f"jeep_sahara_idle_exhaust_{p_slug_i}_64angles_8x8_atlas.png"
        jname_i = f"jeep_sahara_idle_exhaust_{p_slug_i}_64angles_8x8_atlas.json"
        for root in (idle_ws, idle_rem):
            save_png_rgba(os.path.join(root, "atlases", aname_i), idle_atlases[p_idx])
            _write_atlas_json(os.path.join(root, "atlases", jname_i), aname_i, "jeep_sahara_idle_exhaust", p_slug_i)

        p_slug_d = DRIVE_PHASES[p_idx]["slug"]
        aname_d = f"jeep_sahara_drive_{p_slug_d}_64angles_8x8_atlas.png"
        jname_d = f"jeep_sahara_drive_{p_slug_d}_64angles_8x8_atlas.json"
        for root in (drive_ws, drive_rem):
            save_png_rgba(os.path.join(root, "atlases", aname_d), drive_atlases[p_idx])
            _write_atlas_json(os.path.join(root, "atlases", jname_d), aname_d, "jeep_sahara_drive", p_slug_d)

    ib = bounds_all["idle"]
    db = bounds_all["drive"]
    print(f"DONE in {time.time() - t0:.1f}s")
    print(f"Idle+Exhaust 256-frame union bounds : x=[{ib[0]}..{ib[1]}] y=[{ib[2]}..{ib[3]}]")
    print(f"Driving      256-frame union bounds : x=[{db[0]}..{db[1]}] y=[{db[2]}..{db[3]}]")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--verify", action="store_true")
    parser.add_argument("--render-all", action="store_true")
    args = parser.parse_args()

    if args.render_all:
        run_render_all()
    else:
        run_verify()


if __name__ == "__main__":
    main()
