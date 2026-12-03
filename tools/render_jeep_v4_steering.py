#!/usr/bin/env python3
"""
Reference-exact 2015 Jeep Wrangler JK Sahara 64-angle STEERING animation renderer
across all three operational modes:
  1. Engine Off / Parked + Steering (Left 28 deg & Right 28 deg x 64 angles = 128 frames)
  2. Idle + Exhaust Smoke + Steering (Left/Right x 4 phases x 64 angles = 512 frames)
  3. Driving + Wheel Spin + Road Dust + Steering (Left/Right x 4 phases x 64 angles = 512 frames)

Uses Ackermann front-wheel geometry (inner wheel 30 deg, outer wheel 25 deg),
rotates the USA driver-side (+X) steering wheel around its column axis (-/+126 deg),
recesses inner front wheel-well liners cleanly so tires never clip at +/-30 deg,
locks planted tire contact to y=168, and names every PNG, atlas, JSON, and sheet descriptively.

Usage:
  python tools/render_jeep_v4_steering.py --verify
  python tools/render_jeep_v4_steering.py --render-all
"""

import argparse
from concurrent.futures import ProcessPoolExecutor
import copy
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
    build_all_parts,
    rot_axis,
    rot_x,
    rot_y,
    save_png_rgba,
    trans,
)
from render_jeep_v4_animations import (
    DRIVE_PHASES,
    DUST_COLORS,
    IDLE_PHASES,
    SAHARA_PALETTE_V4_VFX,
    SHORT_8_LABELS,
    SMOKE_COLORS,
    _composite_metaballs,
    angle_slug,
    draw_text,
    save_vfx_palette_json,
    snap_rgba_to_vfx_palette,
)

# Ackermann steering presets
STEER_PRESETS = {
    "center": {
        "slug": "steer_center_00deg",
        "label": "CENTER 00DEG",
        "nom_deg": 0.0,
        "wheel_fl_deg": 0.0,
        "wheel_fr_deg": 0.0,
        "dust_dx": 0.0,
    },
    "left": {
        "slug": "steer_left_28deg",
        "label": "STEER LEFT 28DEG",
        "nom_deg": +28.0,
        "wheel_fl_deg": +30.0,   # Inner left wheel turns sharper (+X = Left turn in +Z forward world)
        "wheel_fr_deg": +25.0,
        "dust_dx": -0.05,        # Trail shifts slightly right relative to chassis on left turn
    },
    "right": {
        "slug": "steer_right_28deg",
        "label": "STEER RIGHT 28DEG",
        "nom_deg": -28.0,
        "wheel_fl_deg": -25.0,
        "wheel_fr_deg": -30.0,   # Inner right wheel turns sharper (-X = Right turn)
        "dust_dx": +0.05,        # Trail shifts slightly left relative to chassis on right turn
    },
}

OFF_PHASE = {
    "phase_idx": 0,
    "slug": "off_parked",
    "label": "ENGINE OFF / PARKED",
    "body_bob_y": 0.0,
    "body_pitch_deg": 0.0,
    "wheel_spin_deg": 0.0,
    "smoke": [],
    "dust": [],
    "pebbles": [],
}


def _recess_front_wheelwells(parts_data):
    """Recess dark front wheel-well liner vertices inward to |x|=0.34 so +/-30 deg turned tires never clip."""
    out = []
    for name, pid, is_glass, pivot, verts in parts_data:
        if name == "body" and verts.shape[0] > 0:
            v = verts.copy()
            px, py, pz = pivot
            wx = v[:, 0] + px
            wy = v[:, 1] + py
            wz = v[:, 2] + pz
            dark = np.max(v[:, 6:9], axis=1) < 0.18
            front_liner = (
                dark
                & (np.abs(wx) >= 0.42) & (np.abs(wx) <= 0.58)
                & (wy >= 0.37) & (wy <= 0.86)
                & (wz >= 0.66) & (wz <= 1.54)
            )
            v[front_liner, 0] = np.sign(wx[front_liner]) * 0.34 - px
            out.append((name, pid, is_glass, pivot, v))
        else:
            out.append((name, pid, is_glass, pivot, verts))
    return out


def _steer_phase_cfg(base_phase: dict, steer_dir: str) -> dict:
    dx = STEER_PRESETS[steer_dir]["dust_dx"]
    if dx == 0.0 or (not base_phase.get("dust") and not base_phase.get("pebbles")):
        return base_phase
    cfg = copy.deepcopy(base_phase)
    # Apply subtle lateral trail offset primarily to front dust spheres (z > 0)
    new_dust = []
    for x, y, z, r in cfg.get("dust", []):
        if z > 0.0:
            x += dx
        else:
            x += dx * 0.35
        new_dust.append((x, y, z, r))
    cfg["dust"] = new_dust
    cfg["pebbles"] = [
        (x + (dx if z > 0.0 else dx * 0.35), y, z)
        for (x, y, z) in cfg.get("pebbles", [])
    ]
    return cfg


def render_steered_view(
    parts_data,
    yaw_deg: float,
    phase_cfg: dict,
    steer_dir: str,
    width: int = 256,
    height: int = 192,
    pitch_deg: float = 4.8,
    fov_y_deg: float = 21.5,
    cam_dist: float = 8.35,
    center_y: float = 0.86,
    ground_y: int = 168,
    ssaa: int = 2,
) -> np.ndarray:
    scfg = STEER_PRESETS[steer_dir]
    wfl_deg = scfg["wheel_fl_deg"]
    wfr_deg = scfg["wheel_fr_deg"]
    nom_deg = scfg["nom_deg"]

    pcfg = _steer_phase_cfg(phase_cfg, steer_dir)
    body_bob_y = float(pcfg.get("body_bob_y", 0.0))
    body_pitch_deg = float(pcfg.get("body_pitch_deg", 0.0))
    wheel_spin_deg = float(pcfg.get("wheel_spin_deg", 0.0))

    w_hi, h_hi = width * ssaa, height * ssaa
    focal_hi = 0.5 * h_hi / math.tan(math.radians(fov_y_deg * 0.5))
    cx_hi, cy_hi = w_hi * 0.5, h_hi * 0.5

    V = trans(0.0, 0.0, -cam_dist) @ rot_x(math.radians(pitch_deg)) @ rot_y(math.radians(-yaw_deg)) @ trans(0.0, -center_y, 0.0)
    body_xf = trans(0.0, body_bob_y, 0.0) @ rot_x(math.radians(body_pitch_deg))
    sw_axis = np.array([0.0, math.sin(math.radians(22.0)), -math.cos(math.radians(22.0))], dtype=np.float32)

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
        if name == "wheel_fl":
            # Spin around wheel's own axle FIRST, then steer around vertical kingpin!
            return T @ rot_y(math.radians(wfl_deg)) @ rot_x(math.radians(wheel_spin_deg))
        if name == "wheel_fr":
            return T @ rot_y(math.radians(wfr_deg)) @ rot_x(math.radians(wheel_spin_deg))
        if name in ("wheel_rl", "wheel_rr"):
            return T @ rot_x(math.radians(wheel_spin_deg))
        if name == "steering_wheel":
            # Left turn (+nom_deg) rotates top of steering wheel CCW (-rot_axis around sw_axis pointing rearward)
            return body_xf @ T @ rot_axis(sw_axis, math.radians(-nom_deg * 4.5))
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

    # Wheel-only vertical ground anchor
    wheel_mask = np.isin(sid_buf, [6, 7, 8, 9])
    wy_nz, _ = np.where(wheel_mask)
    max_y_wheel = (int(wy_nz.max()) + 1) if len(wy_nz) > 0 else ground_y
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

    focal_1x = 0.5 * height / math.tan(math.radians(fov_y_deg * 0.5))
    cx_1x, cy_1x = width * 0.5, height * 0.5

    if pcfg.get("dust") or pcfg.get("pebbles"):
        rgba_jeep, depth_out = _composite_metaballs(
            rgba_jeep, depth_out,
            pcfg.get("dust", []),
            DUST_COLORS,
            V, focal_1x, cx_1x, cy_1x, dy_shift,
            width=width, height=height,
            pebbles=pcfg.get("pebbles"),
        )

    if pcfg.get("smoke"):
        V_exh = V @ trans(0.0, body_bob_y * 0.6, 0.0)
        rgba_jeep, depth_out = _composite_metaballs(
            rgba_jeep, depth_out,
            pcfg["smoke"],
            SMOKE_COLORS,
            V_exh, focal_1x, cx_1x, cy_1x, dy_shift,
            width=width, height=height,
        )

    return snap_rgba_to_vfx_palette(rgba_jeep)


# ---------------------------------------------------------------------------
# Multiprocessing Worker
# ---------------------------------------------------------------------------
_STEER_PARTS = None


def _init_worker():
    global _STEER_PARTS
    parts = build_all_parts()
    raw = [(p.name, p.part_id, p.is_glass, p.pivot, p.to_local_float_array()) for p in parts]
    _STEER_PARTS = _recess_front_wheelwells(raw)


def _render_job(job):
    mode, steer_dir, phase_idx, angle_idx = job
    if mode == "off":
        pcfg = OFF_PHASE
    elif mode == "idle":
        pcfg = IDLE_PHASES[phase_idx]
    else:
        pcfg = DRIVE_PHASES[phase_idx]
    frame = render_steered_view(_STEER_PARTS, yaw_deg=angle_idx * 5.625, phase_cfg=pcfg, steer_dir=steer_dir)
    ys, xs = np.where(frame[:, :, 3] > 0)
    bounds = (int(xs.min()), int(xs.max()), int(ys.min()), int(ys.max()))
    return mode, steer_dir, phase_idx, angle_idx, frame, bounds


# ---------------------------------------------------------------------------
# Labeled Inspection Sheet Builder (--verify)
# ---------------------------------------------------------------------------
def _compose_labeled_sheet(row_specs, out_path: str):
    """row_specs: list of (row_label, list_of_8_frames_256x192)."""
    cw, ch = 256, 192
    hdr_h, row_hdr_h = 34, 24
    sheet_w = 8 * cw
    sheet_h = hdr_h + len(row_specs) * (row_hdr_h + ch)
    sheet = np.full((sheet_h, sheet_w, 4), [24, 30, 42, 255], dtype=np.uint8)

    for col in range(8):
        cx = col * cw
        sheet[0:hdr_h, cx:cx + cw] = [32, 40, 56, 255]
        draw_text(sheet, cx + 14, 10, SHORT_8_LABELS[col], color=(220, 228, 240), scale=2)

    min_x, max_x, min_y, max_y = cw, -1, ch, -1
    for r_idx, (row_label, frames8) in enumerate(row_specs):
        ry0 = hdr_h + r_idx * (row_hdr_h + ch)
        sheet[ry0:ry0 + row_hdr_h, :] = [18, 23, 33, 255]
        draw_text(sheet, 12, ry0 + 5, row_label, color=(240, 204, 130), scale=2)
        cy0 = ry0 + row_hdr_h
        for col, frame in enumerate(frames8):
            ys, xs = np.where(frame[:, :, 3] > 0)
            min_x = min(min_x, int(xs.min()))
            max_x = max(max_x, int(xs.max()))
            min_y = min(min_y, int(ys.min()))
            max_y = max(max_y, int(ys.max()))

            cx0 = col * cw
            tile_bg = np.full((ch, cw, 3), [38, 46, 60], dtype=np.float32)
            a = frame[:, :, 3:4].astype(np.float32) / 255.0
            sheet[cy0:cy0 + ch, cx0:cx0 + cw, :3] = (
                frame[:, :, :3].astype(np.float32) * a + tile_bg * (1.0 - a) + 0.5
            ).astype(np.uint8)
            sheet[cy0:cy0 + ch, cx0:cx0 + cw, 3] = 255

    save_png_rgba(out_path, sheet)
    return min_x, max_x, min_y, max_y


def run_verify():
    save_vfx_palette_json()
    _init_worker()
    dirs8 = [i * 8 for i in range(8)]
    workers = min(8, os.cpu_count() or 4)

    jobs = []
    for sdir in ("left", "center", "right"):
        for ai in dirs8:
            jobs.append(("off", sdir, 0, ai))
    for sdir in ("left", "right"):
        for p in range(4):
            for ai in dirs8:
                jobs.append(("idle", sdir, p, ai))
                jobs.append(("drive", sdir, p, ai))

    cache = {}
    t0 = time.time()
    with ProcessPoolExecutor(max_workers=workers, initializer=_init_worker) as ex:
        for mode, sdir, p, ai, frame, bounds in ex.map(_render_job, jobs, chunksize=4):
            cache[(mode, sdir, p, ai)] = frame

    # Sheet 1: Off Steer Left / Center / Right
    off_rows = [
        ("OFF: STEER LEFT 28DEG (ACK FL+30 / FR+25)", [cache[("off", "left", 0, ai)] for ai in dirs8]),
        ("OFF: CENTER 00DEG (STRAIGHT AHEAD)",        [cache[("off", "center", 0, ai)] for ai in dirs8]),
        ("OFF: STEER RIGHT 28DEG (ACK FL-25 / FR-30)",[cache[("off", "right", 0, ai)] for ai in dirs8]),
    ]
    b_off = _compose_labeled_sheet(
        off_rows,
        r"G:\image-gen\outputs\03_jeep_sahara_steering_off\jeep_sahara_off_steer_left_center_right_x_8angles_labeled_sheet.png",
    )

    # Sheets 2 & 3: Idle + Exhaust + Steer Left / Right
    for sdir, sname in (("left", "LEFT 28DEG"), ("right", "RIGHT 28DEG")):
        irows = [
            (f"STEER {sname} | {IDLE_PHASES[p]['label']}", [cache[("idle", sdir, p, ai)] for ai in dirs8])
            for p in range(4)
        ]
        b_idle = _compose_labeled_sheet(
            irows,
            rf"G:\image-gen\outputs\04_jeep_sahara_steering_idle_exhaust\jeep_sahara_idle_exhaust_steer_{sdir}_28deg_4frames_x_8angles_labeled_sheet.png",
        )
        drows = [
            (f"STEER {sname} | {DRIVE_PHASES[p]['label']}", [cache[("drive", sdir, p, ai)] for ai in dirs8])
            for p in range(4)
        ]
        b_drive = _compose_labeled_sheet(
            drows,
            rf"G:\image-gen\outputs\05_jeep_sahara_steering_driving\jeep_sahara_drive_steer_{sdir}_28deg_4frames_x_8angles_labeled_sheet.png",
        )
        print(f"Verified steer={sdir:5s} | off={b_off} | idle={b_idle} | drive={b_drive}")

    print(f"5 labeled steering sheets verified in {time.time() - t0:.1f}s")


def _write_steer_atlas_json(path: str, image_name: str, frame_prefix: str, cw: int = 256, ch: int = 192):
    frames_meta = {}
    for i in range(64):
        r, c = divmod(i, 8)
        frames_meta[f"{frame_prefix}_{angle_slug(i)}.png"] = {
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
                "app": "build_jeep_sahara_v4 + render_jeep_v4_steering",
                "image": image_name,
                "size": {"w": cw * 8, "h": ch * 8},
                "scale": "1",
            },
        }, f, indent=2)


def run_render_all():
    save_vfx_palette_json()
    run_verify()

    cw, ch = 256, 192
    dirs_ws = {
        "off":   r"G:\Programming\OBDII-MEGA2560-ELM327\2d sprites\pixelforge\steer_off_64",
        "idle":  r"G:\Programming\OBDII-MEGA2560-ELM327\2d sprites\pixelforge\steer_idle_exhaust_64",
        "drive": r"G:\Programming\OBDII-MEGA2560-ELM327\2d sprites\pixelforge\steer_drive_64",
    }
    dirs_rem = {
        "off":   r"G:\image-gen\outputs\03_jeep_sahara_steering_off",
        "idle":  r"G:\image-gen\outputs\04_jeep_sahara_steering_idle_exhaust",
        "drive": r"G:\image-gen\outputs\05_jeep_sahara_steering_driving",
    }
    for d in dirs_ws.values():
        os.makedirs(os.path.join(d, "frames"), exist_ok=True)
        os.makedirs(os.path.join(d, "atlases"), exist_ok=True)
    for d in dirs_rem.values():
        os.makedirs(os.path.join(d, "atlases"), exist_ok=True)
        os.makedirs(os.path.join(d, "sample_8angles_frames"), exist_ok=True)

    jobs = []
    for sdir in ("left", "right"):
        for ai in range(64):
            jobs.append(("off", sdir, 0, ai))
            for p in range(4):
                jobs.append(("idle", sdir, p, ai))
                jobs.append(("drive", sdir, p, ai))

    # 18 atlases: key -> 2048x1536 RGBA
    atlases = {}
    for sdir in ("left", "right"):
        atlases[("off", sdir, 0)] = np.zeros((ch * 8, cw * 8, 4), dtype=np.uint8)
        for p in range(4):
            atlases[("idle", sdir, p)] = np.zeros((ch * 8, cw * 8, 4), dtype=np.uint8)
            atlases[("drive", sdir, p)] = np.zeros((ch * 8, cw * 8, 4), dtype=np.uint8)

    bounds_all = {
        "off":   [cw, -1, ch, -1],
        "idle":  [cw, -1, ch, -1],
        "drive": [cw, -1, ch, -1],
    }

    t0 = time.time()
    workers = min(8, os.cpu_count() or 4)
    print(f"Rendering {len(jobs)} total steering frames across {workers} workers...")
    completed = 0
    with ProcessPoolExecutor(max_workers=workers, initializer=_init_worker) as ex:
        for mode, sdir, p_idx, a_idx, frame, (x0, x1, y0, y1) in ex.map(_render_job, jobs, chunksize=8):
            b = bounds_all[mode]
            b[0] = min(b[0], x0)
            b[1] = max(b[1], x1)
            b[2] = min(b[2], y0)
            b[3] = max(b[3], y1)

            ang_s = angle_slug(a_idx)
            r, c = divmod(a_idx, 8)
            if mode == "off":
                prefix = f"jeep_sahara_off_{STEER_PRESETS[sdir]['slug']}"
            elif mode == "idle":
                prefix = f"jeep_sahara_idle_exhaust_{STEER_PRESETS[sdir]['slug']}_{IDLE_PHASES[p_idx]['slug']}"
            else:
                prefix = f"jeep_sahara_drive_{STEER_PRESETS[sdir]['slug']}_{DRIVE_PHASES[p_idx]['slug']}"

            fname = f"{prefix}_{ang_s}.png"
            save_png_rgba(os.path.join(dirs_ws[mode], "frames", fname), frame)
            if a_idx % 8 == 0:
                save_png_rgba(os.path.join(dirs_rem[mode], "sample_8angles_frames", fname), frame)
            atlases[(mode, sdir, p_idx)][r * ch:(r + 1) * ch, c * cw:(c + 1) * cw] = frame

            completed += 1
            if completed % 128 == 0:
                print(f"  Rendered {completed}/{len(jobs)} steering frames [{time.time() - t0:.1f}s]")

    for (mode, sdir, p_idx), sheet in atlases.items():
        if mode == "off":
            prefix = f"jeep_sahara_off_{STEER_PRESETS[sdir]['slug']}"
        elif mode == "idle":
            prefix = f"jeep_sahara_idle_exhaust_{STEER_PRESETS[sdir]['slug']}_{IDLE_PHASES[p_idx]['slug']}"
        else:
            prefix = f"jeep_sahara_drive_{STEER_PRESETS[sdir]['slug']}_{DRIVE_PHASES[p_idx]['slug']}"
        aname = f"{prefix}_64angles_8x8_atlas.png"
        jname = f"{prefix}_64angles_8x8_atlas.json"
        for root in (dirs_ws[mode], dirs_rem[mode]):
            save_png_rgba(os.path.join(root, "atlases", aname), sheet)
            _write_steer_atlas_json(os.path.join(root, "atlases", jname), aname, prefix)

    print(f"DONE all 1152 steering frames + 18 atlases in {time.time() - t0:.1f}s")
    for mode in ("off", "idle", "drive"):
        b = bounds_all[mode]
        print(f"  {mode:5s} union bounds : x=[{b[0]}..{b[1]}] y=[{b[2]}..{b[3]}]")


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
