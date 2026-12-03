#!/usr/bin/env python3
"""
Reference-exact 2015 2-Door Jeep Wrangler JK Sahara sculpted 3D model &
2x-SSAA native 256x192 pixel-art renderer (telephoto perspective + AO + 30-color palette).

Matches G:/Programming/OBDII-MEGA2560-ELM327/2d sprites/base.png and
uploaded_media_1796255208297.jpg in hood sculpting, swept-back 7-slot grille,
wide horizontal Sahara fender flare shelves, telephoto stance, and crisp pixel art.

Usage:
  python tools/build_jeep_sahara_v4.py --verify
  python tools/build_jeep_sahara_v4.py --orbit64
"""

import argparse
import json
import math
import os
import struct
import time
import zlib
import numpy as np

# ---------------------------------------------------------------------------
# Material IDs (preserved for future door/light/wiper/steering animation)
# ---------------------------------------------------------------------------
MAT_BODY        = 0.0
MAT_STATIC      = 1.0
MAT_HEADLIGHT   = 2.0
MAT_TURN_L      = 3.0
MAT_TURN_R      = 4.0
MAT_BRAKE_L     = 5.0
MAT_BRAKE_R     = 6.0
MAT_BRAKE_HIGH  = 7.0
MAT_REVERSE     = 8.0
MAT_GLASS       = 9.0
MAT_FOG         = 10.0
MAT_GRILLE_BAY  = 11.0

# Seam group IDs:
# 1=body tub, 2=door_fl, 3=door_fr, 4=tailgate, 5=rear_glass, 6..9=wheels, 10..11=wipers,
# 12=steering_wheel, 13=hood, 14=grille bay, 15=bumpers, 16=flares, 17=hardtop cap

# Reference-matched Steel Blue & Trim Colors (sampled from base.png / uploaded_media)
C_BODY       = (0.208, 0.333, 0.486)  # #35557c rich Sahara steel-blue midtone
C_BODY_DARK  = (0.161, 0.267, 0.400)  # #294466 mid-shadow blue
C_TRIM       = (0.220, 0.243, 0.282)  # #383e48 matte charcoal bumper/mirror/step/gasket
C_TRIM_DARK  = (0.118, 0.137, 0.173)  # #1e232c deep wells/grille backing/undercarriage
C_TIRE       = (0.192, 0.212, 0.251)  # #313640 tire rubber sidewall
C_TREAD      = (0.243, 0.267, 0.314)  # #3e4450 tire shoulder tread lug
C_ALLOY      = (0.718, 0.749, 0.788)  # #b7bfc9 Sahara 18" 5-spoke bright alloy
C_ALLOY_DARK = (0.490, 0.525, 0.573)  # #7d8692 alloy pocket / badge shadow
C_INTERIOR   = (0.176, 0.192, 0.224)  # #2d3139 cabin tub
C_SEAT       = (0.275, 0.294, 0.333)  # #464b55 seats
C_SEAT_LIGHT = (0.353, 0.373, 0.412)  # #5a5f69 headrests
C_PLATE      = (0.910, 0.929, 0.953)  # #e8edf3 license plate off-white
C_PLATE_TEXT = (0.360, 0.392, 0.435)  # #5c646f plate text band
C_HEADLIGHT  = (0.875, 0.902, 0.925)  # #dfe6ec bright headlight reflector
C_FOG        = (0.765, 0.796, 0.835)  # #c3cbd5 fog lamp reflector
C_AMBER      = (0.910, 0.486, 0.118)  # #e87c1e amber turn marker
C_RED_TAIL   = (0.765, 0.188, 0.204)  # #c33034 brake/tail red
C_REVERSE    = (0.880, 0.906, 0.929)  # #e0e7ed reverse lens
C_GLASS      = (0.259, 0.322, 0.384)  # #425262 medium-slate tinted glass

WS_NORMAL = (0.0, 0.4820, 0.8762)

# Curated 30-color Sahara Pixel-Art Palette (<= 32 colors for PixelForge validate_style)
SAHARA_PALETTE_V4 = [
    "#0a101c",  # 0: Crisp 1px outer silhouette outline
    "#14233b",  # 1: Colored-dark blue interior panel seam / deep AO
    "#1e334f",  # 2: Deep Sahara blue shadow band
    "#294466",  # 3: Mid-shadow Sahara blue
    "#35557c",  # 4: Primary Sahara steel-blue midtone
    "#466b94",  # 5: Lit Sahara blue band
    "#5a81aa",  # 6: 1px top-edge bevel & hood crown specular highlight
    "#181c25",  # 7: Deep black-navy wheel-well / gasket / tire recess
    "#222732",  # 8: Dark charcoal shadow trim
    "#313640",  # 9: Tire rubber & dark slate midtone
    "#383e48",  # 10: Matte charcoal bumper / mirror / gasket midtone
    "#4b5260",  # 11: Lit charcoal bumper bevel / tread lug
    "#5f6672",  # 12: Dark alloy / interior headrest
    "#7d8692",  # 13: Medium alloy / trim silver shadow
    "#9ca5b0",  # 14: Silver rim highlight / bezel
    "#b7bfc9",  # 15: Bright 18" 5-spoke silver alloy
    "#dce1e8",  # 16: Specular alloy / crisp glint
    "#2c3642",  # 17: Deep tinted glass
    "#425262",  # 18: Medium tinted glass base
    "#57697c",  # 19: Soft interior glass highlight
    "#6e8296",  # 20: Crisp subtle glass sheen streak
    "#b8541c",  # 21: Amber marker shadow
    "#e87c1e",  # 22: Amber turn signal midtone
    "#ffa353",  # 23: Amber highlight
    "#7a1e22",  # 24: Taillight dark red
    "#c33034",  # 25: Taillight bright red
    "#e34c4e",  # 26: Taillight highlight
    "#e8edf3",  # 27: Plate & headlight off-white
    "#494d57",  # 28: Interior seat / plate band gray
    "#101724",  # 29: Trim interior seam dark
]

PALETTE_JSON_PATH = (
    r"~\.gemini\antigravity-cli\brain"
    r"\614a4a7e-5a9a-4536-bc3d-b4e6279d3956\scratch\orbit_palette_v4.json"
)


# ---------------------------------------------------------------------------
# Color / Palette Helpers
# ---------------------------------------------------------------------------
def _srgb_to_lin(c: np.ndarray) -> np.ndarray:
    s = c / 255.0
    return np.where(s <= 0.04045, s / 12.92, np.power((s + 0.055) / 1.055, 2.4))


def _rgb_to_oklab(rgb_u8: np.ndarray) -> np.ndarray:
    lr = _srgb_to_lin(rgb_u8[..., 0].astype(np.float32))
    lg = _srgb_to_lin(rgb_u8[..., 1].astype(np.float32))
    lb = _srgb_to_lin(rgb_u8[..., 2].astype(np.float32))
    l = np.cbrt(0.4122214708 * lr + 0.5363325363 * lg + 0.0514459929 * lb)
    m = np.cbrt(0.2119034982 * lr + 0.6806995451 * lg + 0.1073969566 * lb)
    s = np.cbrt(0.0883024619 * lr + 0.2817188376 * lg + 0.6299787005 * lb)
    return np.stack([
        0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
        1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
        0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
    ], axis=-1)


_PAL_RGB = np.array(
    [[int(h[1:3], 16), int(h[3:5], 16), int(h[5:7], 16)] for h in SAHARA_PALETTE_V4],
    dtype=np.uint8,
)
_PAL_LAB = _rgb_to_oklab(_PAL_RGB)


def snap_rgba_to_palette(rgba: np.ndarray) -> np.ndarray:
    out = rgba.copy()
    mask = out[:, :, 3] > 0
    if not np.any(mask):
        return out
    pix_lab = _rgb_to_oklab(out[:, :, :3][mask])
    diff = pix_lab[:, None, :] - _PAL_LAB[None, :, :]
    idx = np.argmin(np.sum(diff * diff, axis=2), axis=1)
    out[:, :, :3][mask] = _PAL_RGB[idx]
    out[:, :, 3][mask] = 255
    return out


# ---------------------------------------------------------------------------
# Sculpted Mesh Builder
# ---------------------------------------------------------------------------
class PartBuilder:
    def __init__(self, name: str, part_id: int, pivot=(0.0, 0.0, 0.0), is_glass: bool = False):
        self.name = name
        self.part_id = part_id
        self.pivot = np.array(pivot, dtype=np.float32)
        self.is_glass = is_glass
        self.tris = []  # (a, b, c, na, nb, nc, col, mat_id, seam_id)

    def _add_tri_normals(self, a, b, c, na, nb, nc, color, mat_id, seam_id=None):
        a = np.asarray(a, dtype=np.float32)
        b = np.asarray(b, dtype=np.float32)
        c = np.asarray(c, dtype=np.float32)
        if float(np.linalg.norm(np.cross(b - a, c - a))) < 1e-8:
            return
        sid = float(self.part_id if seam_id is None else seam_id)
        self.tris.append((
            a, b, c,
            np.asarray(na, dtype=np.float32),
            np.asarray(nb, dtype=np.float32),
            np.asarray(nc, dtype=np.float32),
            np.asarray(color, dtype=np.float32),
            float(mat_id),
            sid,
        ))

    def _add_tri(self, a, b, c, color, mat_id, flip=False, seam_id=None):
        a = np.asarray(a, dtype=np.float32)
        b = np.asarray(b, dtype=np.float32)
        c = np.asarray(c, dtype=np.float32)
        if flip:
            b, c = c, b
        n = np.cross(b - a, c - a)
        ln = float(np.linalg.norm(n))
        if ln < 1e-8:
            return
        n /= ln
        sid = float(self.part_id if seam_id is None else seam_id)
        self.tris.append((a, b, c, n, n, n, np.asarray(color, dtype=np.float32), float(mat_id), sid))

    def add_quad(self, p0, p1, p2, p3, color, mat_id=MAT_STATIC, double_sided=False, seam_id=None):
        self._add_tri(p0, p1, p2, color, mat_id, seam_id=seam_id)
        self._add_tri(p0, p2, p3, color, mat_id, seam_id=seam_id)
        if double_sided:
            self._add_tri(p0, p1, p2, color, mat_id, flip=True, seam_id=seam_id)
            self._add_tri(p0, p2, p3, color, mat_id, flip=True, seam_id=seam_id)

    def add_quad_smooth(self, p0, p1, p2, p3, n0, n1, n2, n3, color, mat_id=MAT_STATIC, seam_id=None):
        self._add_tri_normals(p0, p1, p2, n0, n1, n2, color, mat_id, seam_id=seam_id)
        self._add_tri_normals(p0, p2, p3, n0, n2, n3, color, mat_id, seam_id=seam_id)

    def add_smooth_loft(self, rings, color, mat_id=MAT_STATIC, closed_u=False,
                        cap_start=False, cap_end=False, smooth_u=True, smooth_v=True, seam_id=None):
        m = len(rings)
        n = len(rings[0])
        pts = np.array(rings, dtype=np.float32)
        u_count = n if closed_u else (n - 1)
        vnorms = np.zeros_like(pts)
        quads = []
        for v in range(m - 1):
            for u in range(u_count):
                u2 = (u + 1) % n
                p00, p10, p11, p01 = pts[v, u], pts[v + 1, u], pts[v + 1, u2], pts[v, u2]
                fn = np.cross(p10 - p00, p11 - p00) + np.cross(p11 - p00, p01 - p00)
                quads.append((v, u, u2))
                vnorms[v, u] += fn
                vnorms[v + 1, u] += fn
                vnorms[v + 1, u2] += fn
                vnorms[v, u2] += fn
        lens = np.linalg.norm(vnorms, axis=2, keepdims=True)
        vnorms = vnorms / np.where(lens < 1e-7, 1.0, lens)

        for v, u, u2 in quads:
            p00, p10, p11, p01 = pts[v, u], pts[v + 1, u], pts[v + 1, u2], pts[v, u2]
            if smooth_u and smooth_v:
                self.add_quad_smooth(p00, p10, p11, p01,
                                     vnorms[v, u], vnorms[v + 1, u], vnorms[v + 1, u2], vnorms[v, u2],
                                     color, mat_id, seam_id=seam_id)
            else:
                self.add_quad(p00, p10, p11, p01, color, mat_id, seam_id=seam_id)
        if cap_start:
            c0 = np.mean(pts[0], axis=0)
            for u in range(u_count):
                self._add_tri(c0, pts[0, u], pts[0, (u + 1) % n], color, mat_id, seam_id=seam_id)
        if cap_end:
            c1 = np.mean(pts[-1], axis=0)
            for u in range(u_count):
                self._add_tri(c1, pts[-1, (u + 1) % n], pts[-1, u], color, mat_id, seam_id=seam_id)

    def add_box(self, x0, y0, z0, x1, y1, z1, color, mat_id=MAT_STATIC,
                faces=None, x_taper_top=0.0, z_taper_top=0.0, seam_id=None):
        if x0 > x1: x0, x1 = x1, x0
        if y0 > y1: y0, y1 = y1, y0
        if z0 > z1: z0, z1 = z1, z0
        xt, zt = x_taper_top, z_taper_top
        b00, b10, b11, b01 = (x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1)
        t00, t10, t11, t01 = (x0 + xt, y1, z0 + zt), (x1 - xt, y1, z0 + zt), (x1 - xt, y1, z1 - zt), (x0 + xt, y1, z1 - zt)
        all_faces = {
            "px": (b11, b10, t10, t11),
            "nx": (b00, b01, t01, t00),
            "py": (t01, t11, t10, t00),
            "ny": (b00, b10, b11, b01),
            "pz": (b01, b11, t11, t01),
            "nz": (b10, b00, t00, t10),
        }
        for f in (faces if faces is not None else all_faces.keys()):
            q = all_faces[f]
            self.add_quad(q[0], q[1], q[2], q[3], color, mat_id, seam_id=seam_id)

    def add_tapered_prism_y(self, y0, y1, x0_bot, x1_bot, z0_bot, z1_bot,
                            x0_top, x1_top, z0_top, z1_top, color, mat_id=MAT_STATIC, faces=None, seam_id=None):
        b00, b10, b11, b01 = (x0_bot, y0, z0_bot), (x1_bot, y0, z0_bot), (x1_bot, y0, z1_bot), (x0_bot, y0, z1_bot)
        t00, t10, t11, t01 = (x0_top, y1, z0_top), (x1_top, y1, z0_top), (x1_top, y1, z1_top), (x0_top, y1, z1_top)
        all_faces = {
            "px": (b11, b10, t10, t11),
            "nx": (b00, b01, t01, t00),
            "py": (t01, t11, t10, t00),
            "ny": (b00, b10, b11, b01),
            "pz": (b01, b11, t11, t01),
            "nz": (b10, b00, t00, t10),
        }
        for f in (faces if faces is not None else all_faces.keys()):
            q = all_faces[f]
            self.add_quad(q[0], q[1], q[2], q[3], color, mat_id, seam_id=seam_id)

    def add_cylinder(self, p0, p1, r0, r1, segs, color, mat_id=MAT_STATIC,
                     cap0=True, cap1=True, smooth_side=True, seam_id=None):
        p0 = np.asarray(p0, dtype=np.float32)
        p1 = np.asarray(p1, dtype=np.float32)
        axis = p1 - p0
        ln = float(np.linalg.norm(axis))
        if ln < 1e-6:
            return
        w = axis / ln
        ref = np.array([0.0, 1.0, 0.0], dtype=np.float32) if abs(w[1]) < 0.9 else np.array([1.0, 0.0, 0.0], dtype=np.float32)
        u = np.cross(ref, w); u /= np.linalg.norm(u)
        v = np.cross(w, u)
        ring0, ring1, rads = [], [], []
        for i in range(segs):
            ang = 2.0 * math.pi * i / segs
            d = math.cos(ang) * u + math.sin(ang) * v
            ring0.append(p0 + r0 * d)
            ring1.append(p1 + r1 * d)
            rads.append(d)
        for i in range(segs):
            j = (i + 1) % segs
            if smooth_side:
                self.add_quad_smooth(ring0[i], ring0[j], ring1[j], ring1[i],
                                     rads[i], rads[j], rads[j], rads[i], color, mat_id, seam_id=seam_id)
            else:
                self.add_quad(ring0[i], ring0[j], ring1[j], ring1[i], color, mat_id, seam_id=seam_id)
            if cap0 and r0 > 1e-5:
                self._add_tri(p0, ring0[j], ring0[i], color, mat_id, seam_id=seam_id)
            if cap1 and r1 > 1e-5:
                self._add_tri(p1, ring1[i], ring1[j], color, mat_id, seam_id=seam_id)

    def add_smooth_flare_arch(self, x_in_pts, x_out_pts, profile_yz, lip_drop,
                              color, mat_id=MAT_BODY, is_left=True, seam_id=16):
        n = len(profile_yz)
        for i in range(n - 1):
            yi0, zi0, yo0, zo0 = profile_yz[i]
            yi1, zi1, yo1, zo1 = profile_yz[i + 1]
            xi0, xi1 = x_in_pts[i], x_in_pts[i + 1]
            xo0, xo1 = x_out_pts[i], x_out_pts[i + 1]
            yd0, yd1 = yo0 - lip_drop, yo1 - lip_drop

            if is_left:
                self.add_quad((xi0, yo0, zo0), (xi1, yo1, zo1), (xo1, yd1, zo1), (xo0, yd0, zo0), color, mat_id, seam_id=seam_id)
                self.add_quad((xo0, yd0, zo0), (xo1, yd1, zo1), (xo1, yi1, zi1), (xo0, yi0, zi0), color, mat_id, seam_id=seam_id)
                self.add_quad((xo0, yi0, zi0), (xo1, yi1, zi1), (xi1, yi1, zi1), (xi0, yi0, zi0), C_TRIM_DARK, MAT_STATIC, seam_id=seam_id)
                self.add_quad((xi0, yi0, zi0), (xi1, yi1, zi1), (xi1, yo1, zo1), (xi0, yo0, zo0), color, mat_id, seam_id=seam_id)
            else:
                self.add_quad((xi1, yo1, zo1), (xi0, yo0, zo0), (xo0, yd0, zo0), (xo1, yd1, zo1), color, mat_id, seam_id=seam_id)
                self.add_quad((xo1, yd1, zo1), (xo0, yd0, zo0), (xo0, yi0, zi0), (xo1, yi1, zi1), color, mat_id, seam_id=seam_id)
                self.add_quad((xo1, yi1, zi1), (xo0, yi0, zi0), (xi0, yi0, zi0), (xi1, yi1, zi1), C_TRIM_DARK, MAT_STATIC, seam_id=seam_id)
                self.add_quad((xi1, yi1, zi1), (xi0, yi0, zi0), (xi0, yo0, zo0), (xi1, yo1, zo1), color, mat_id, seam_id=seam_id)

        for idx, flip_cap in [(0, is_left), (n - 1, not is_left)]:
            yi, zi, yo, zo = profile_yz[idx]
            xi, xo = x_in_pts[idx], x_out_pts[idx]
            yd = yo - lip_drop
            q = ((xi, yi, zi), (xo, yi, zi), (xo, yd, zo), (xi, yo, zo))
            if flip_cap:
                self.add_quad(q[0], q[3], q[2], q[1], color, mat_id, seam_id=seam_id)
            else:
                self.add_quad(q[0], q[1], q[2], q[3], color, mat_id, seam_id=seam_id)

    def to_local_float_array(self) -> np.ndarray:
        if not self.tris:
            return np.zeros((0, 11), dtype=np.float32)
        arr = np.empty((len(self.tris) * 3, 11), dtype=np.float32)
        px, py, pz = self.pivot
        for idx, (a, b, c, na, nb, nc, col, mid, sid) in enumerate(self.tris):
            base = idx * 3
            for k, (pt, nrm) in enumerate(((a, na), (b, nb), (c, nc))):
                arr[base + k, 0] = pt[0] - px
                arr[base + k, 1] = pt[1] - py
                arr[base + k, 2] = pt[2] - pz
                arr[base + k, 3:6] = nrm
                arr[base + k, 6:9] = col
                arr[base + k, 9] = mid
                arr[base + k, 10] = sid
        return arr


# ---------------------------------------------------------------------------
# Sculpted 18" 5-Spoke Sahara Wheel Builder
# ---------------------------------------------------------------------------
def build_sahara_wheel(part: PartBuilder, cx: float, cy: float, cz: float,
                       tire_r: float = 0.355, tire_w: float = 0.255,
                       facing_sign: float = -1.0, axis: str = "x"):
    segs = 26
    rim_r = tire_r * 0.60
    bevel_r = tire_r * 0.90
    hw = tire_w * 0.5
    bw = hw * 0.82

    def P(axial, rad, ang):
        if axis == "x":
            return (cx + axial * facing_sign, cy + rad * math.sin(ang), cz + rad * math.cos(ang))
        return (cx + rad * math.cos(ang), cy + rad * math.sin(ang), cz + axial * facing_sign)

    def N_rad(ang):
        if axis == "x":
            return np.array([0.0, math.sin(ang), math.cos(ang)], dtype=np.float32)
        return np.array([math.cos(ang), math.sin(ang), 0.0], dtype=np.float32)

    flip_w = (axis == "x" and facing_sign > 0) or (axis == "z" and facing_sign < 0)

    def quad_w(a, b, c, d, col, mat=MAT_STATIC):
        if flip_w:
            part.add_quad(a, d, c, b, col, mat)
        else:
            part.add_quad(a, b, c, d, col, mat)

    def quad_ws(a, b, c, d, na, nb, nc, nd, col, mat=MAT_STATIC):
        if flip_w:
            part.add_quad_smooth(a, d, c, b, na, nd, nc, nb, col, mat)
        else:
            part.add_quad_smooth(a, b, c, d, na, nb, nc, nd, col, mat)

    ax_dir = np.array([facing_sign, 0.0, 0.0], dtype=np.float32) if axis == "x" else np.array([0.0, 0.0, facing_sign], dtype=np.float32)

    for i in range(segs):
        a0 = 2.0 * math.pi * i / segs
        a1 = 2.0 * math.pi * (i + 1) / segs
        nr0, nr1 = N_rad(a0), N_rad(a1)
        ns0 = nr0 * 0.65 + ax_dir * 0.76; ns0 /= np.linalg.norm(ns0)
        ns1 = nr1 * 0.65 + ax_dir * 0.76; ns1 /= np.linalg.norm(ns1)

        tread_col = C_TREAD if (i % 2 == 0) else C_TIRE
        quad_ws(P(-bw, tire_r, a0), P(-bw, tire_r, a1), P(+bw, tire_r, a1), P(+bw, tire_r, a0),
                nr0, nr1, nr1, nr0, tread_col)
        quad_ws(P(+bw, tire_r, a0), P(+bw, tire_r, a1), P(+hw, bevel_r, a1), P(+hw, bevel_r, a0),
                nr0, nr1, ns1, ns0, C_TIRE)
        quad_ws(P(-hw, bevel_r, a0), P(-hw, bevel_r, a1), P(-bw, tire_r, a1), P(-bw, tire_r, a0),
                nr0, nr1, nr1, nr0, C_TIRE)
        quad_ws(P(+hw, bevel_r, a0), P(+hw, bevel_r, a1), P(+hw, rim_r, a1), P(+hw, rim_r, a0),
                ns0, ns1, ax_dir, ax_dir, C_TIRE)
        quad_w(P(-hw, rim_r, a0), P(-hw, rim_r, a1), P(-hw, bevel_r, a1), P(-hw, bevel_r, a0), C_TRIM_DARK)

        rim_lip = rim_r * 0.87
        quad_w(P(+hw, rim_r, a0), P(+hw, rim_r, a1), P(+hw * 0.86, rim_lip, a1), P(+hw * 0.86, rim_lip, a0), C_ALLOY)
        quad_w(P(+hw * 0.86, rim_lip, a0), P(+hw * 0.86, rim_lip, a1),
               P(+hw * 0.28, rim_lip * 0.90, a1), P(+hw * 0.28, rim_lip * 0.90, a0), C_TRIM_DARK)
        quad_w(P(-hw, rim_r, a1), P(-hw, rim_r, a0), P(-hw * 0.35, 0.02, a0), P(-hw * 0.35, 0.02, a1), C_TRIM_DARK)
        quad_w(P(+hw * 0.28, rim_lip * 0.90, a0), P(+hw * 0.28, rim_lip * 0.90, a1),
               P(+hw * 0.28, 0.04, a1), P(+hw * 0.28, 0.04, a0), C_TRIM_DARK)

    hub_r = rim_r * 0.31
    spoke_out_r = rim_r * 0.89
    hub_ax_in = hw * 0.40
    hub_ax_out = hw * 0.93

    if axis == "x":
        part.add_cylinder((cx + hub_ax_in * facing_sign, cy, cz),
                          (cx + hub_ax_out * facing_sign, cy, cz),
                          hub_r, hub_r * 0.90, 10, C_ALLOY)
        part.add_cylinder((cx + hub_ax_out * facing_sign, cy, cz),
                          (cx + (hub_ax_out + 0.014) * facing_sign, cy, cz),
                          hub_r * 0.44, hub_r * 0.40, 8, C_ALLOY_DARK)
    else:
        part.add_cylinder((cx, cy, cz + hub_ax_in * facing_sign),
                          (cx, cy, cz + hub_ax_out * facing_sign),
                          hub_r, hub_r * 0.90, 10, C_ALLOY)
        part.add_cylinder((cx, cy, cz + hub_ax_out * facing_sign),
                          (cx, cy, cz + (hub_ax_out + 0.014) * facing_sign),
                          hub_r * 0.44, hub_r * 0.40, 8, C_ALLOY_DARK)

    for s in range(5):
        ang = 2.0 * math.pi * s / 5.0 + 0.18
        da_in, da_out = 0.35, 0.27
        ax_hub, ax_tip, ax_b = hw * 0.92, hw * 0.85, hw * 0.56
        quad_w(P(ax_tip, spoke_out_r, ang - da_out), P(ax_tip, spoke_out_r, ang + da_out),
               P(ax_hub, hub_r * 0.78, ang + da_in), P(ax_hub, hub_r * 0.78, ang - da_in), C_ALLOY)
        quad_w(P(ax_b, spoke_out_r, ang - da_out), P(ax_tip, spoke_out_r, ang - da_out),
               P(ax_hub, hub_r * 0.78, ang - da_in), P(ax_b, hub_r * 0.78, ang - da_in), C_ALLOY_DARK)
        quad_w(P(ax_tip, spoke_out_r, ang + da_out), P(ax_b, spoke_out_r, ang + da_out),
               P(ax_b, hub_r * 0.78, ang + da_in), P(ax_hub, hub_r * 0.78, ang + da_in), C_ALLOY_DARK)


# ---------------------------------------------------------------------------
# Reference-Fitted 2015 Jeep Wrangler JK 2-Door Sahara Assembly (v4)
# Normalized to base.png ratios: H=1.70, L=3.59, W=1.63
# ---------------------------------------------------------------------------
def build_all_parts():
    FRONT_AXLE_Z = +1.130
    REAR_AXLE_Z  = -0.950
    WHEEL_X      = 0.660
    TIRE_R       = 0.380
    TIRE_W       = 0.255

    body = PartBuilder("body", part_id=1, pivot=(0.0, 0.0, 0.0), is_glass=False)
    body_glass = PartBuilder("body_glass", part_id=1, pivot=(0.0, 0.0, 0.0), is_glass=True)

    # 1. Undercarriage, Solid Axles, Differentials & Driver-Side (+X) Tailpipe
    body.add_box(-0.52, 0.32, -1.44, +0.52, 0.44, +1.52, C_TRIM_DARK)
    body.add_cylinder((-0.62, TIRE_R, FRONT_AXLE_Z), (+0.62, TIRE_R, FRONT_AXLE_Z), 0.050, 0.050, 8, C_TRIM_DARK)
    body.add_cylinder((-0.62, TIRE_R, REAR_AXLE_Z), (+0.62, TIRE_R, REAR_AXLE_Z), 0.050, 0.050, 8, C_TRIM_DARK)
    body.add_box(-0.12, 0.28, FRONT_AXLE_Z - 0.08, +0.12, 0.46, FRONT_AXLE_Z + 0.08, C_TRIM_DARK)
    body.add_box(-0.12, 0.28, REAR_AXLE_Z - 0.08, +0.12, 0.46, REAR_AXLE_Z + 0.08, C_TRIM_DARK)
    body.add_cylinder((+0.42, 0.32, -1.32), (+0.45, 0.29, -1.58), 0.034, 0.032, 8, C_ALLOY_DARK)

    # 2. Cabin Interior (seats, headrests, dashboard & center console visible behind glass)
    body.add_box(-0.60, 0.42, -1.42, +0.60, 0.50, +0.50, C_INTERIOR)
    body.add_box(-0.58, 0.72, +0.24, +0.58, 1.09, +0.50, C_INTERIOR, z_taper_top=0.04)
    body.add_box(-0.13, 0.50, -0.10, +0.13, 0.84, +0.28, C_TRIM_DARK)
    for sx in (-0.31, +0.31):
        body.add_box(sx - 0.17, 0.50, -0.14, sx + 0.17, 0.64, +0.18, C_SEAT)
        body.add_box(sx - 0.16, 0.62, -0.24, sx + 0.16, 1.15, -0.07, C_SEAT, x_taper_top=0.02)
        body.add_box(sx - 0.10, 1.15, -0.23, sx + 0.10, 1.34, -0.12, C_SEAT_LIGHT, x_taper_top=0.02)
    body.add_box(-0.42, 0.50, -0.88, +0.42, 0.65, -0.58, C_SEAT)
    body.add_box(-0.41, 0.64, -1.00, +0.41, 1.11, -0.85, C_SEAT)
    body.add_box(-0.09, 1.50, +0.18, +0.09, 1.55, +0.23, C_TRIM_DARK)

    # 3. Sculpted Clamshell JK Hood (10 stations x 13 profile points)
    # Rounded front bullnose overhanging slightly over the 7-slot grille (+1.53),
    # gentle twin-stepped Wrangler JK power crown, and smoothly rolled side shoulders!
    hood_stations = [
        # (z,      y_skirt, y_shld, y_side, y_crown, hw,    side_roll_y)
        (0.52,    1.015,   1.072,  1.095,  1.128,   0.642, 0.020),  # Flush cowl edge
        (0.68,    1.000,   1.058,  1.080,  1.114,   0.630, 0.022),
        (0.86,    0.982,   1.040,  1.062,  1.096,   0.616, 0.024),
        (1.04,    0.964,   1.020,  1.042,  1.076,   0.600, 0.026),
        (1.20,    0.946,   0.998,  1.020,  1.054,   0.584, 0.027),
        (1.34,    0.928,   0.976,  0.998,  1.030,   0.570, 0.027),
        (1.43,    0.914,   0.956,  0.978,  1.006,   0.560, 0.025),  # Pre-brow roll
        (1.485,   0.898,   0.935,  0.955,  0.980,   0.550, 0.020),  # Rounded brow lip
        (1.520,   0.884,   0.916,  0.934,  0.956,   0.540, 0.015),  # Overhanging nose arch
        (1.535,   0.872,   0.898,  0.914,  0.934,   0.528, 0.010),  # Rolled front seam above grille
    ]
    xf_prof = [-1.00, -0.96, -0.89, -0.78, -0.58, -0.32, 0.00, +0.32, +0.58, +0.78, +0.89, +0.96, +1.00]
    hood_rings = []
    for z_st, y_sk, y_sh, y_sd, y_cr, hw, sroll in hood_stations:
        ring = []
        # Taper nose width corners slightly more smoothly at front brow stations
        corner_round = max(0.0, (z_st - 1.38) / 0.16) * 0.018
        for xf in xf_prof:
            ax = abs(xf)
            if ax >= 0.999:
                y = y_sk
            elif ax >= 0.94:
                y = y_sh - sroll * 0.45
            elif ax >= 0.86:
                y = y_sd - corner_round
            else:
                t = ax / 0.88
                # Classic flat-centered JK hood with raised subtle center rib + outer chamfer
                crown_shape = (1.0 - (t ** 1.6)) * 0.65 + (1.0 - t * t) * 0.35
                y = y_sd + (y_cr - y_sd) * crown_shape - corner_round * 0.5
            ring.append((xf * hw, y, z_st))
        hood_rings.append(ring)
    body.add_smooth_loft(hood_rings, C_BODY, MAT_BODY, closed_u=False, cap_start=False, cap_end=False, seam_id=13)

    # Gently sloped bright upper fender shelf bridging hood skirt cleanly into flare inner edge (zero Z-fighting)
    fender_stations = [
        # (z,     x_in,  y_in,  x_out, y_out)
        (0.52,   0.635, 1.028, 0.652, 0.900),
        (0.84,   0.605, 0.992, 0.618, 0.865),
        (1.16,   0.578, 0.958, 0.592, 0.865),
        (1.38,   0.562, 0.930, 0.568, 0.840),
        (1.49,   0.542, 0.905, 0.548, 0.820),
    ]
    for sign in (-1.0, +1.0):
        frings = []
        for z_f, xi, yi, xo, yo in fender_stations:
            # Flat/upward-beveled shoulder catches studio light cleanly with zero black trough
            xm, ym = xi + (xo - xi) * 0.58, yi - (yi - yo) * 0.35
            if sign < 0:
                frings.append([(-xo, 0.60, z_f), (-xo, yo, z_f), (-xm, ym, z_f), (-xi, yi, z_f)])
            else:
                frings.append([(xi, yi, z_f), (xm, ym, z_f), (xo, yo, z_f), (xo, 0.60, z_f)])
        body.add_smooth_loft(frings, C_BODY, MAT_BODY, closed_u=False, cap_start=False, cap_end=False)

    # Dark engine bay underside & cowl vent trim strip + crisp JK hood latches + twin rubber bumpers + washer
    body.add_box(-0.54, 0.54, +0.50, +0.54, 0.88, +1.46, C_TRIM_DARK, MAT_GRILLE_BAY)
    body.add_box(-0.46, 1.088, +0.52, +0.46, 1.118, +0.59, C_TRIM, MAT_STATIC, seam_id=13)
    body.add_box(-0.04, 1.125, +0.60, +0.04, 1.142, +0.63, C_TRIM_DARK, MAT_STATIC, seam_id=13)
    for sx in (-1.0, +1.0):
        body.add_box(sx * 0.562, 0.895, +1.18, sx * 0.605, 0.968, +1.25, C_TRIM, MAT_STATIC, seam_id=13)
        body.add_box(sx * 0.25, 1.106, +0.62, sx * 0.31, 1.138, +0.69, C_TRIM_DARK, MAT_STATIC, seam_id=13)

    # 4. Swept-Back Curved 7-Slot JK Grille & Large Inset Round Headlights (width ±0.55)
    body.add_tapered_prism_y(0.54, 0.60, -0.540, +0.540, +1.45, +1.54,
                             -0.540, +0.540, +1.45, +1.54, C_BODY, MAT_BODY)
    for sign in (-1.0, +1.0):
        x_in = min(sign * 0.275, sign * 0.515)
        x_out = max(sign * 0.275, sign * 0.515)
        body.add_tapered_prism_y(0.60, 0.86, x_in, x_out, +1.45, +1.54,
                                 x_in, x_out, +1.45, +1.525, C_BODY, MAT_BODY)
        body.add_tapered_prism_y(0.86, 0.920, x_in, x_out, +1.45, +1.525,
                                 x_in * 0.98, x_out * 0.97, +1.44, +1.500, C_BODY, MAT_BODY)
        # Smoothly rounded 2-step outer bevel cheek around headlight corner
        ex0, ex1 = (sign * 0.515, sign * 0.548) if sign > 0 else (sign * 0.548, sign * 0.515)
        ex2, ex3 = (sign * 0.545, sign * 0.562) if sign > 0 else (sign * 0.562, sign * 0.545)
        body.add_tapered_prism_y(0.55, 0.90, ex0, ex1, +1.44, +1.515,
                                 ex0, ex1, +1.43, +1.490, C_BODY, MAT_BODY)
        body.add_tapered_prism_y(0.56, 0.88, ex2, ex3, +1.42, +1.485,
                                 ex2, ex3, +1.41, +1.465, C_BODY, MAT_BODY)

    body.add_tapered_prism_y(0.875, 0.935, -0.280, +0.280, +1.45, +1.528,
                             -0.280, +0.280, +1.44, +1.505, C_BODY, MAT_BODY)
    body.add_box(-0.280, 0.595, +1.45, +0.280, 0.885, +1.495, C_TRIM_DARK, MAT_GRILLE_BAY, seam_id=14)
    for bx in np.linspace(-0.252, +0.252, 8):
        body.add_tapered_prism_y(0.595, 0.880, bx - 0.016, bx + 0.016, +1.485, +1.535,
                                 bx - 0.016, bx + 0.016, +1.480, +1.520, C_BODY, MAT_BODY)
    body.add_box(-0.072, 0.896, +1.506, +0.072, 0.920, +1.522, C_ALLOY, MAT_STATIC)

    for hx in (-0.405, +0.405):
        body.add_cylinder((hx, 0.770, 1.510), (hx, 0.770, 1.536), 0.098, 0.093, 16, C_TRIM_DARK, MAT_STATIC)
        body.add_cylinder((hx, 0.770, 1.516), (hx, 0.770, 1.540), 0.087, 0.084, 16, C_ALLOY, MAT_STATIC)
        body.add_cylinder((hx, 0.770, 1.520), (hx, 0.770, 1.544), 0.072, 0.072, 16, C_HEADLIGHT, MAT_HEADLIGHT)
    body.add_cylinder((-0.405, 0.625, 1.518), (-0.405, 0.625, 1.545), 0.036, 0.032, 12, C_AMBER, MAT_TURN_R)
    body.add_cylinder((+0.405, 0.625, 1.518), (+0.405, 0.625, 1.545), 0.036, 0.032, 12, C_AMBER, MAT_TURN_L)

    # 5. Slimmer Off-Road Front Bumper (reveals gap below grille + crisp tire clearance below!)
    body.add_tapered_prism_y(0.355, 0.515, -0.66, +0.66, +1.52, +1.78,
                             -0.64, +0.64, +1.53, +1.75, C_TRIM, MAT_STATIC, seam_id=15)
    body.add_tapered_prism_y(0.365, 0.505, -0.770, -0.65, +1.48, +1.72,
                             -0.745, -0.64, +1.50, +1.69, C_TRIM, MAT_STATIC, seam_id=15)
    body.add_tapered_prism_y(0.365, 0.505, +0.65, +0.770, +1.48, +1.72,
                             +0.64, +0.745, +1.50, +1.69, C_TRIM, MAT_STATIC, seam_id=15)
    body.add_box(-0.46, 0.305, +1.54, +0.46, 0.36, +1.70, C_TRIM_DARK, MAT_STATIC, seam_id=15)
    body.add_box(-0.35, 0.37, +1.70, +0.35, 0.50, +1.785, C_TRIM_DARK, MAT_STATIC, seam_id=15)
    body.add_box(-0.29, 0.38, +1.775, +0.29, 0.49, +1.792, C_ALLOY_DARK, MAT_STATIC, seam_id=15)
    body.add_cylinder((-0.47, 0.435, 1.74), (-0.47, 0.435, 1.775), 0.046, 0.042, 12, C_FOG, MAT_FOG, seam_id=15)
    body.add_cylinder((+0.47, 0.435, 1.74), (+0.47, 0.435, 1.775), 0.046, 0.042, 12, C_FOG, MAT_FOG, seam_id=15)
    body.add_box(-0.20, 0.385, +1.782, +0.20, 0.485, +1.802, C_PLATE, MAT_STATIC, seam_id=15)
    body.add_box(-0.145, 0.422, +1.798, +0.145, 0.450, +1.806, C_PLATE_TEXT, MAT_STATIC, seam_id=15)

    # 6. Body Tub, Cowl Sides (±0.665 beltline), Running Boards & Rear Quarters
    body.add_tapered_prism_y(0.41, 0.50, -0.64, -0.54, -0.48, +0.52, -0.665, -0.54, -0.48, +0.52, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.41, 0.50, +0.54, +0.64, -0.48, +0.52, +0.54, +0.665, -0.48, +0.52, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.48, 1.11, -0.645, -0.54, +0.48, +0.68, -0.665, -0.54, +0.48, +0.68, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.48, 1.11, +0.54, +0.645, +0.48, +0.68, +0.54, +0.665, +0.48, +0.68, C_BODY, MAT_BODY)
    body.add_box(-0.674, 0.87, +0.54, -0.660, 0.90, +0.68, C_ALLOY, MAT_STATIC)
    body.add_box(+0.660, 0.87, +0.54, +0.674, 0.90, +0.68, C_ALLOY, MAT_STATIC)

    for sx_in, sx_out in ((-0.64, -0.785), (+0.64, +0.785)):
        body.add_box(sx_in, 0.33, -0.50, sx_out, 0.39, +0.64, C_TRIM, MAT_STATIC)
        body.add_box(sx_in + (0.01 if sx_in < 0 else -0.01), 0.385, -0.47,
                     sx_out - (-0.012 if sx_out < 0 else 0.012), 0.408, +0.61, C_ALLOY, MAT_STATIC)

    body.add_box(-0.665, 0.84, -1.48, -0.54, 1.12, -0.42, C_BODY, MAT_BODY)
    body.add_box(+0.54, 0.84, -1.48, +0.665, 1.12, -0.42, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.44, 0.85, -0.645, -0.54, -0.60, -0.42, -0.665, -0.54, -0.60, -0.42, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.44, 0.85, +0.54, +0.645, -0.60, -0.42, +0.54, +0.665, -0.60, -0.42, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.46, 0.85, -0.645, -0.54, -1.48, -1.30, -0.665, -0.54, -1.48, -1.30, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.46, 0.85, +0.54, +0.645, -1.48, -1.30, +0.54, +0.665, -1.48, -1.30, C_BODY, MAT_BODY)
    body.add_box(-0.56, 0.40, +0.68, -0.44, 0.84, +1.52, C_TRIM_DARK, MAT_STATIC)
    body.add_box(+0.44, 0.40, +0.68, +0.56, 0.84, +1.52, C_TRIM_DARK, MAT_STATIC)
    body.add_box(-0.56, 0.40, -1.38, -0.44, 0.84, -0.56, C_TRIM_DARK, MAT_STATIC)
    body.add_box(+0.44, 0.40, -1.38, +0.56, 0.84, -0.56, C_TRIM_DARK, MAT_STATIC)
    body.add_cylinder((+0.666, 0.94, -1.26), (+0.684, 0.94, -1.26), 0.058, 0.054, 12, C_TRIM_DARK, MAT_STATIC)

    # 7. Wide Flat-Topped Trapezoidal JK Sahara Fender Flares (centered around +1.13 / -0.95 axles!)
    front_prof = [
        (0.46, 1.52, 0.52, 1.57),
        (0.64, 1.46, 0.71, 1.52),
        (0.77, 1.37, 0.84, 1.43),
        (0.83, 1.25, 0.880, 1.29),
        (0.84, 1.130, 0.885, 1.130),
        (0.83, 0.99, 0.880, 0.95),
        (0.76, 0.85, 0.84, 0.77),
        (0.58, 0.73, 0.68, 0.65),
        (0.38, 0.66, 0.45, 0.60),
    ]
    fx_in_l  = [-0.545, -0.555, -0.570, -0.590, -0.610, -0.630, -0.645, -0.655, -0.662]
    fx_out_l = [-0.790, -0.805, -0.812, -0.815, -0.815, -0.815, -0.810, -0.800, -0.790]
    body.add_smooth_flare_arch(fx_in_l, fx_out_l, front_prof, 0.032, C_BODY, MAT_BODY, is_left=True, seam_id=16)
    body.add_smooth_flare_arch([-v for v in fx_in_l], [-v for v in fx_out_l], front_prof, 0.032, C_BODY, MAT_BODY, is_left=False, seam_id=16)

    rear_prof = [
        (0.38, -0.50, 0.45, -0.44),
        (0.58, -0.57, 0.68, -0.50),
        (0.75, -0.68, 0.84, -0.60),
        (0.83, -0.82, 0.880, -0.76),
        (0.84, -0.950, 0.885, -0.950),
        (0.83, -1.09, 0.880, -1.14),
        (0.76, -1.22, 0.84, -1.28),
        (0.64, -1.32, 0.72, -1.39),
        (0.46, -1.40, 0.53, -1.46),
    ]
    rx_in_l  = [-0.662] * 9
    rx_out_l = [-0.790, -0.802, -0.812, -0.815, -0.815, -0.815, -0.810, -0.798, -0.785]
    body.add_smooth_flare_arch(rx_in_l, rx_out_l, rear_prof, 0.032, C_BODY, MAT_BODY, is_left=True, seam_id=16)
    body.add_smooth_flare_arch([-v for v in rx_in_l], [-v for v in rx_out_l], rear_prof, 0.032, C_BODY, MAT_BODY, is_left=False, seam_id=16)

    body.add_cylinder((-0.808, 0.70, 1.40), (-0.822, 0.70, 1.40), 0.024, 0.022, 8, C_AMBER, MAT_TURN_R, seam_id=16)
    body.add_cylinder((+0.808, 0.70, 1.40), (+0.822, 0.70, 1.40), 0.024, 0.022, 8, C_AMBER, MAT_TURN_L, seam_id=16)

    # 8. Tall Raked JK Greenhouse (shifted forward to z=+0.52 cowl -> +0.25 header!) + Clean Roof Cap
    for sign in (-1.0, +1.0):
        x_b_out, x_b_in = sign * 0.665, sign * 0.565
        x_t_out, x_t_in = sign * 0.595, sign * 0.505
        if sign < 0:
            body.add_quad((x_b_out, 1.110, 0.52), (x_b_out, 1.110, 0.44), (x_t_out, 1.625, 0.17), (x_t_out, 1.625, 0.25), C_BODY, MAT_BODY)
            body.add_quad((x_b_in, 1.110, 0.52), (x_b_out, 1.110, 0.52), (x_t_out, 1.625, 0.25), (x_t_in, 1.625, 0.25), C_BODY, MAT_BODY)
            body.add_quad((x_b_out, 1.110, 0.44), (x_b_in, 1.110, 0.44), (x_t_in, 1.625, 0.17), (x_t_out, 1.625, 0.17), C_BODY, MAT_BODY)
            body.add_quad((x_b_in, 1.110, 0.44), (x_b_in, 1.110, 0.52), (x_t_in, 1.625, 0.25), (x_t_in, 1.625, 0.17), C_BODY, MAT_BODY)
        else:
            body.add_quad((x_b_out, 1.110, 0.44), (x_b_out, 1.110, 0.52), (x_t_out, 1.625, 0.25), (x_t_out, 1.625, 0.17), C_BODY, MAT_BODY)
            body.add_quad((x_b_out, 1.110, 0.52), (x_b_in, 1.110, 0.52), (x_t_in, 1.625, 0.25), (x_t_out, 1.625, 0.25), C_BODY, MAT_BODY)
            body.add_quad((x_b_in, 1.110, 0.44), (x_b_out, 1.110, 0.44), (x_t_out, 1.625, 0.17), (x_t_in, 1.625, 0.17), C_BODY, MAT_BODY)
            body.add_quad((x_b_in, 1.110, 0.52), (x_b_in, 1.110, 0.44), (x_t_in, 1.625, 0.17), (x_t_in, 1.625, 0.25), C_BODY, MAT_BODY)

    body.add_tapered_prism_y(1.105, 1.150, -0.58, +0.58, +0.44, +0.52, -0.57, +0.57, +0.42, +0.50, C_TRIM_DARK, MAT_STATIC)
    body.add_tapered_prism_y(1.56, 1.625, -0.595, +0.595, +0.16, +0.26, -0.585, +0.585, +0.14, +0.24, C_BODY, MAT_BODY)
    body_glass.add_quad((-0.565, 1.14, 0.495), (+0.565, 1.14, 0.495), (+0.510, 1.565, 0.255), (-0.510, 1.565, 0.255),
                        C_GLASS, MAT_GLASS, double_sided=True)

    # B-pillars, top rails & rear quarter hardtop surround
    body.add_tapered_prism_y(1.12, 1.625, -0.665, -0.57, -0.44, -0.34, -0.595, -0.51, -0.44, -0.34, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(1.12, 1.625, +0.57, +0.665, -0.44, -0.34, +0.51, +0.595, -0.44, -0.34, C_BODY, MAT_BODY)
    body.add_box(-0.60, 1.555, -0.36, -0.505, 1.625, +0.25, C_BODY, MAT_BODY)
    body.add_box(+0.505, 1.555, -0.36, +0.60, 1.625, +0.25, C_BODY, MAT_BODY)

    body.add_tapered_prism_y(1.12, 1.625, -0.665, -0.54, -1.48, -1.32, -0.595, -0.50, -1.44, -1.30, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(1.12, 1.625, +0.54, +0.665, -1.48, -1.32, +0.50, +0.595, -1.44, -1.30, C_BODY, MAT_BODY)
    body.add_box(-0.60, 1.55, -1.40, -0.50, 1.625, -0.42, C_BODY, MAT_BODY)
    body.add_box(+0.50, 1.55, -1.40, +0.60, 1.625, -0.42, C_BODY, MAT_BODY)
    body.add_box(-0.595, 1.555, -1.44, +0.595, 1.625, -1.32, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(1.12, 1.165, -0.665, -0.585, -1.34, -0.42, -0.655, -0.575, -1.34, -0.42, C_TRIM_DARK, MAT_STATIC)
    body.add_tapered_prism_y(1.12, 1.165, +0.585, +0.665, -1.34, -0.42, +0.575, +0.655, -1.34, -0.42, C_TRIM_DARK, MAT_STATIC)

    body_glass.add_quad((-0.642, 1.16, -1.31), (-0.642, 1.16, -0.44), (-0.582, 1.555, -0.44), (-0.582, 1.555, -1.30),
                        C_GLASS, MAT_GLASS, double_sided=True)
    body_glass.add_quad((+0.642, 1.16, -0.44), (+0.642, 1.16, -1.31), (+0.582, 1.555, -1.30), (+0.582, 1.555, -0.44),
                        C_GLASS, MAT_GLASS, double_sided=True)

    # Softly Rounded Freedom Top Roof Cap (seam_id=1 eliminates noisy zigzags along top rail!)
    roof_stations = [
        (-1.44, 1.615, 1.655, 0.595, 0.52),
        (-1.34, 1.625, 1.692, 0.602, 0.535),
        (-0.58, 1.625, 1.700, 0.602, 0.535),
        (+0.14, 1.625, 1.692, 0.602, 0.535),
        (+0.25, 1.615, 1.655, 0.595, 0.52),
    ]
    roof_rings = []
    for z_st, y_bot, y_top, hw_b, hw_t in roof_stations:
        y_mid1 = y_bot + (y_top - y_bot) * 0.55
        y_mid2 = y_bot + (y_top - y_bot) * 0.88
        roof_rings.append([
            (-hw_b, y_bot, z_st),
            (-hw_b * 0.96, y_mid1, z_st),
            (-hw_t * 1.03, y_mid2, z_st),
            (-hw_t * 0.72, y_top, z_st),
            (0.0, y_top + 0.008, z_st),
            (+hw_t * 0.72, y_top, z_st),
            (+hw_t * 1.03, y_mid2, z_st),
            (+hw_b * 0.96, y_mid1, z_st),
            (+hw_b, y_bot, z_st),
        ])
    body.add_smooth_loft(roof_rings, C_BODY, MAT_BODY, closed_u=False, cap_start=True, cap_end=True, seam_id=1)

    # 9. Rear Bumper (±0.770 matching front bumper & tires), Tail Lights & Driver-Side (+X) Rear Plate
    body.add_box(-0.66, 0.34, -1.66, +0.66, 0.54, -1.46, C_TRIM, MAT_STATIC, z_taper_top=0.02, seam_id=15)
    body.add_tapered_prism_y(0.35, 0.52, -0.770, -0.65, -1.62, -1.46, -0.750, -0.65, -1.60, -1.46, C_TRIM, MAT_STATIC, seam_id=15)
    body.add_tapered_prism_y(0.35, 0.52, +0.65, +0.770, -1.62, -1.46, +0.65, +0.750, -1.60, -1.46, C_TRIM, MAT_STATIC, seam_id=15)
    body.add_box(+0.50, 0.62, -1.495, +0.66, 0.76, -1.472, C_PLATE, MAT_STATIC)
    for brake_mat, xl, xh in [(MAT_BRAKE_R, -0.668, -0.535), (MAT_BRAKE_L, +0.535, +0.668)]:
        body.add_box(xl - 0.01, 0.80, -1.51, xh + 0.01, 1.03, -1.45, C_TRIM, MAT_STATIC)
        body.add_box(xl, 0.875, -1.522, xh, 1.015, -1.46, C_RED_TAIL, brake_mat)
        body.add_box(xl, 0.815, -1.522, xh, 0.870, -1.46, C_REVERSE, MAT_REVERSE)

    # 10. Articulated Doors (+X USA driver, -X passenger, matching forward windshield z=+0.52!)
    door_fl = PartBuilder("door_fl", part_id=2, pivot=(+0.665, 0.80, +0.50), is_glass=False)
    door_fl_glass = PartBuilder("door_fl_glass", part_id=2, pivot=(+0.665, 0.80, +0.50), is_glass=True)
    door_fl.add_tapered_prism_y(0.45, 1.12, +0.58, +0.648, -0.34, +0.50, +0.58, +0.668, -0.34, +0.50, C_BODY, MAT_BODY)
    door_fl.add_box(+0.56, 0.49, -0.31, +0.59, 1.09, +0.47, C_INTERIOR, MAT_STATIC)
    door_fl.add_box(+0.654, 0.64, +0.44, +0.682, 0.70, +0.51, C_TRIM, MAT_STATIC)
    door_fl.add_box(+0.654, 0.96, +0.44, +0.682, 1.02, +0.51, C_TRIM, MAT_STATIC)
    door_fl.add_box(+0.664, 0.93, -0.29, +0.688, 0.98, -0.16, C_TRIM, MAT_STATIC)
    door_fl.add_tapered_prism_y(1.12, 1.565, +0.60, +0.668, -0.34, -0.28, +0.53, +0.595, -0.34, -0.28, C_BODY, MAT_BODY)
    door_fl.add_box(+0.52, 1.515, -0.34, +0.60, 1.575, +0.25, C_BODY, MAT_BODY)
    door_fl.add_quad((+0.668, 1.12, +0.42), (+0.668, 1.12, +0.50), (+0.595, 1.565, +0.25), (+0.595, 1.565, +0.17), C_BODY, MAT_BODY)
    door_fl.add_quad((+0.60, 1.12, +0.50), (+0.60, 1.12, +0.42), (+0.53, 1.565, +0.17), (+0.53, 1.565, +0.25), C_BODY, MAT_BODY)
    door_fl.add_quad((+0.668, 1.12, +0.50), (+0.60, 1.12, +0.50), (+0.53, 1.565, +0.25), (+0.595, 1.565, +0.25), C_BODY, MAT_BODY)
    door_fl.add_quad((+0.60, 1.12, +0.42), (+0.668, 1.12, +0.42), (+0.595, 1.565, +0.17), (+0.53, 1.565, +0.17), C_BODY, MAT_BODY)
    # Chunky Sahara mirror at z=+0.42, y=1.20..1.36 out to +0.845
    door_fl.add_box(+0.66, 1.20, +0.38, +0.74, 1.25, +0.44, C_TRIM, MAT_STATIC)
    door_fl.add_box(+0.72, 1.22, +0.34, +0.845, 1.37, +0.44, C_TRIM, MAT_STATIC)
    door_fl_glass.add_quad((+0.642, 1.145, +0.43), (+0.642, 1.145, -0.28), (+0.575, 1.525, -0.28), (+0.575, 1.525, +0.19),
                           C_GLASS, MAT_GLASS, double_sided=True)

    door_fr = PartBuilder("door_fr", part_id=3, pivot=(-0.665, 0.80, +0.50), is_glass=False)
    door_fr_glass = PartBuilder("door_fr_glass", part_id=3, pivot=(-0.665, 0.80, +0.50), is_glass=True)
    door_fr.add_tapered_prism_y(0.45, 1.12, -0.648, -0.58, -0.34, +0.50, -0.668, -0.58, -0.34, +0.50, C_BODY, MAT_BODY)
    door_fr.add_box(-0.59, 0.49, -0.31, -0.56, 1.09, +0.47, C_INTERIOR, MAT_STATIC)
    door_fr.add_box(-0.682, 0.64, +0.44, -0.654, 0.70, +0.51, C_TRIM, MAT_STATIC)
    door_fr.add_box(-0.682, 0.96, +0.44, -0.654, 1.02, +0.51, C_TRIM, MAT_STATIC)
    door_fr.add_box(-0.688, 0.93, -0.29, -0.664, 0.98, -0.16, C_TRIM, MAT_STATIC)
    door_fr.add_tapered_prism_y(1.12, 1.565, -0.668, -0.60, -0.34, -0.28, -0.595, -0.53, -0.34, -0.28, C_BODY, MAT_BODY)
    door_fr.add_box(-0.60, 1.515, -0.34, -0.52, 1.575, +0.25, C_BODY, MAT_BODY)
    door_fr.add_quad((-0.668, 1.12, +0.50), (-0.668, 1.12, +0.42), (-0.595, 1.565, +0.17), (-0.595, 1.565, +0.25), C_BODY, MAT_BODY)
    door_fr.add_quad((-0.60, 1.12, +0.42), (-0.60, 1.12, +0.50), (-0.53, 1.565, +0.25), (-0.53, 1.565, +0.17), C_BODY, MAT_BODY)
    door_fr.add_quad((-0.60, 1.12, +0.50), (-0.668, 1.12, +0.50), (-0.595, 1.565, +0.25), (-0.53, 1.565, +0.25), C_BODY, MAT_BODY)
    door_fr.add_quad((-0.668, 1.12, +0.42), (-0.60, 1.12, +0.42), (-0.53, 1.565, +0.17), (-0.595, 1.565, +0.17), C_BODY, MAT_BODY)
    door_fr.add_box(-0.74, 1.20, +0.38, -0.66, 1.25, +0.44, C_TRIM, MAT_STATIC)
    door_fr.add_box(-0.845, 1.22, +0.34, -0.72, 1.37, +0.44, C_TRIM, MAT_STATIC)
    door_fr_glass.add_quad((-0.642, 1.145, -0.28), (-0.642, 1.145, +0.43), (-0.575, 1.525, +0.19), (-0.575, 1.525, -0.28),
                           C_GLASS, MAT_GLASS, double_sided=True)

    # 12. Articulated Tailgate (huge centered spare tire_r=0.380 matching road wheels!)
    tailgate = PartBuilder("tailgate", part_id=4, pivot=(-0.53, 0.85, -1.47), is_glass=False)
    tailgate.add_box(-0.53, 0.56, -1.48, +0.53, 1.12, -1.39, C_BODY, MAT_BODY)
    tailgate.add_box(-0.50, 0.59, -1.39, +0.50, 1.09, -1.36, C_INTERIOR, MAT_STATIC)
    tailgate.add_box(-0.54, 0.69, -1.50, -0.42, 0.75, -1.46, C_TRIM, MAT_STATIC)
    tailgate.add_box(-0.54, 0.96, -1.50, -0.42, 1.02, -1.46, C_TRIM, MAT_STATIC)
    tailgate.add_box(+0.38, 0.86, -1.505, +0.47, 0.94, -1.475, C_TRIM, MAT_STATIC)
    tailgate.add_box(-0.12, 0.76, -1.58, +0.12, 0.98, -1.47, C_TRIM_DARK, MAT_STATIC)
    tailgate.add_box(-0.04, 0.96, -1.58, +0.04, 1.32, -1.50, C_TRIM_DARK, MAT_STATIC)
    tailgate.add_box(-0.10, 1.28, -1.62, +0.10, 1.34, -1.53, C_TRIM, MAT_STATIC)
    tailgate.add_box(-0.08, 1.29, -1.635, +0.08, 1.33, -1.60, C_RED_TAIL, MAT_BRAKE_HIGH)
    build_sahara_wheel(tailgate, 0.0, 0.91, -1.68, tire_r=0.375, tire_w=0.25, facing_sign=-1.0, axis="z")

    # 13. Articulated Rear Liftgate Glass
    rear_glass = PartBuilder("rear_glass", part_id=5, pivot=(0.0, 1.56, -1.42), is_glass=False)
    rear_glass_pane = PartBuilder("rear_glass_pane", part_id=5, pivot=(0.0, 1.56, -1.42), is_glass=True)
    rear_glass.add_box(-0.50, 1.50, -1.44, +0.50, 1.56, -1.38, C_TRIM_DARK, MAT_STATIC)
    rear_glass.add_box(-0.53, 1.12, -1.48, +0.53, 1.17, -1.42, C_TRIM_DARK, MAT_STATIC)
    rear_glass.add_tapered_prism_y(1.17, 1.50, -0.53, -0.47, -1.48, -1.42, -0.50, -0.44, -1.44, -1.38, C_TRIM_DARK, MAT_STATIC)
    rear_glass.add_tapered_prism_y(1.17, 1.50, +0.47, +0.53, -1.48, -1.42, +0.44, +0.50, -1.44, -1.38, C_TRIM_DARK, MAT_STATIC)
    rear_glass.add_box(-0.38, 1.53, -1.45, -0.30, 1.58, -1.40, C_TRIM_DARK, MAT_STATIC)
    rear_glass.add_box(+0.30, 1.53, -1.45, +0.38, 1.58, -1.40, C_TRIM_DARK, MAT_STATIC)
    rear_glass.add_box(-0.02, 1.46, -1.45, +0.20, 1.485, -1.43, C_TRIM_DARK, MAT_STATIC)
    rear_glass_pane.add_quad((-0.47, 1.17, -1.45), (+0.47, 1.17, -1.45), (+0.44, 1.50, -1.40), (-0.44, 1.50, -1.40),
                             C_GLASS, MAT_GLASS, double_sided=True)

    # 14. Four Sculpted 18" 5-Spoke Sahara Road Wheels
    wheel_fl = PartBuilder("wheel_fl", part_id=6, pivot=(+WHEEL_X, TIRE_R, FRONT_AXLE_Z))
    build_sahara_wheel(wheel_fl, +WHEEL_X, TIRE_R, FRONT_AXLE_Z, TIRE_R, TIRE_W, facing_sign=+1.0, axis="x")
    wheel_fr = PartBuilder("wheel_fr", part_id=7, pivot=(-WHEEL_X, TIRE_R, FRONT_AXLE_Z))
    build_sahara_wheel(wheel_fr, -WHEEL_X, TIRE_R, FRONT_AXLE_Z, TIRE_R, TIRE_W, facing_sign=-1.0, axis="x")
    wheel_rl = PartBuilder("wheel_rl", part_id=8, pivot=(+WHEEL_X, TIRE_R, REAR_AXLE_Z))
    build_sahara_wheel(wheel_rl, +WHEEL_X, TIRE_R, REAR_AXLE_Z, TIRE_R, TIRE_W, facing_sign=+1.0, axis="x")
    wheel_rr = PartBuilder("wheel_rr", part_id=9, pivot=(-WHEEL_X, TIRE_R, REAR_AXLE_Z))
    build_sahara_wheel(wheel_rr, -WHEEL_X, TIRE_R, REAR_AXLE_Z, TIRE_R, TIRE_W, facing_sign=-1.0, axis="x")

    # 15. Dual Front Windshield Wipers
    wipers = []
    for wname, pid, px in [("wiper_l", 10, +0.09), ("wiper_r", 11, -0.29)]:
        wp = PartBuilder(wname, part_id=pid, pivot=(px, 1.145, 0.505))
        wp.add_cylinder((px, 1.145, 0.505), (px + WS_NORMAL[0]*0.02, 1.145 + WS_NORMAL[1]*0.02, 0.505 + WS_NORMAL[2]*0.02),
                        0.020, 0.016, 8, C_TRIM_DARK)
        p_end = (px + 0.21, 1.145 + 0.055 * 0.8762 + WS_NORMAL[1] * 0.015, 0.505 - 0.055 * 0.4820 + WS_NORMAL[2] * 0.015)
        wp.add_cylinder((px + WS_NORMAL[0]*0.015, 1.145 + WS_NORMAL[1]*0.015, 0.505 + WS_NORMAL[2]*0.015),
                        p_end, 0.008, 0.007, 6, C_TRIM_DARK)
        b0 = (p_end[0] - 0.15, p_end[1] - 0.008, p_end[2] + 0.004)
        b1 = (p_end[0] + 0.15, p_end[1] + 0.008, p_end[2] - 0.004)
        wp.add_cylinder(b0, b1, 0.009, 0.009, 6, C_TRIM)
        wipers.append(wp)
    wiper_l, wiper_r = wipers

    # 16. Interior Steering Wheel on USA driver side (+0.31)
    sw = PartBuilder("steering_wheel", part_id=12, pivot=(+0.31, 0.98, +0.22))
    sc = np.array([+0.31, 0.98, +0.22], dtype=np.float32)
    s_ax = np.array([0.0, math.sin(math.radians(22.0)), -math.cos(math.radians(22.0))], dtype=np.float32)
    u_ax = np.array([1.0, 0.0, 0.0], dtype=np.float32)
    v_ax = np.cross(s_ax, u_ax)
    sw.add_cylinder(sc, sc + s_ax * 0.14, 0.026, 0.022, 8, C_TRIM_DARK)
    rim_c = sc + s_ax * 0.03
    for i in range(12):
        a0, a1 = 2.0 * math.pi * i / 12.0, 2.0 * math.pi * (i + 1) / 12.0
        q0 = rim_c + 0.16 * (math.cos(a0) * u_ax + math.sin(a0) * v_ax)
        q1 = rim_c + 0.16 * (math.cos(a1) * u_ax + math.sin(a1) * v_ax)
        sw.add_cylinder(q0, q1, 0.017, 0.017, 6, C_TRIM)
    sw.add_cylinder(rim_c - s_ax * 0.014, rim_c + s_ax * 0.020, 0.052, 0.048, 8, C_TRIM_DARK)

    return [
        body, door_fl, door_fr, tailgate, rear_glass,
        wheel_fl, wheel_fr, wheel_rl, wheel_rr,
        wiper_l, wiper_r, sw,
        body_glass, door_fl_glass, door_fr_glass, rear_glass_pane,
    ]


# ---------------------------------------------------------------------------
# Math Transforms
# ---------------------------------------------------------------------------
def rot_x(a):
    c, s = math.cos(a), math.sin(a)
    m = np.eye(4, dtype=np.float32); m[1, 1] = c; m[1, 2] = -s; m[2, 1] = s; m[2, 2] = c
    return m


def rot_y(a):
    c, s = math.cos(a), math.sin(a)
    m = np.eye(4, dtype=np.float32); m[0, 0] = c; m[0, 2] = s; m[2, 0] = -s; m[2, 2] = c
    return m


def rot_axis(axis, a):
    ux, uy, uz = axis / np.linalg.norm(axis)
    c, s = math.cos(a), math.sin(a); t = 1.0 - c
    m = np.eye(4, dtype=np.float32)
    m[0, 0] = t * ux * ux + c;    m[0, 1] = t * ux * uy - s * uz; m[0, 2] = t * ux * uz + s * uy
    m[1, 0] = t * ux * uy + s * uz; m[1, 1] = t * uy * uy + c;    m[1, 2] = t * uy * uz - s * ux
    m[2, 0] = t * ux * uz - s * uy; m[2, 1] = t * uy * uz + s * ux; m[2, 2] = t * uz * uz + c
    return m


def trans(x, y, z):
    m = np.eye(4, dtype=np.float32); m[0, 3] = x; m[1, 3] = y; m[2, 3] = z
    return m


# ---------------------------------------------------------------------------
# 2x-SSAA Telephoto Perspective Pixel-Art Renderer + Analytical AO
# ---------------------------------------------------------------------------
def render_pixel_art_view(parts_data, width=256, height=192, yaw_deg=45.0, pitch_deg=4.8,
                          fov_y_deg=21.5, cam_dist=8.15, center_y=0.86, ground_y=168,
                          ssaa=2, door_fl=0.0, door_fr=0.0, tailgate_ang=0.0, rear_glass_ang=0.0,
                          steer_deg=0.0, wheel_spin_deg=0.0, wiper_deg=0.0, lights=None):
    if lights is None:
        lights = {}

    w_hi, h_hi = width * ssaa, height * ssaa
    focal_y = 0.5 * h_hi / math.tan(math.radians(fov_y_deg * 0.5))
    focal_x = focal_y
    cx_hi, cy_hi = w_hi * 0.5, h_hi * 0.5

    # Camera sits at (0, 0, +cam_dist) looking down -Z after rotating world around (0, center_y, 0)
    V = trans(0.0, 0.0, -cam_dist) @ rot_x(math.radians(pitch_deg)) @ rot_y(math.radians(-yaw_deg)) @ trans(0.0, -center_y, 0.0)
    ws_norm = np.array(WS_NORMAL, dtype=np.float32)
    sw_axis = np.array([0.0, math.sin(math.radians(22.0)), -math.cos(math.radians(22.0))], dtype=np.float32)

    # View-space top-left-front studio light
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
        if name in ("door_fl", "door_fl_glass"): return T @ rot_y(math.radians(-door_fl))
        if name in ("door_fr", "door_fr_glass"): return T @ rot_y(math.radians(door_fr))
        if name == "tailgate": return T @ rot_y(math.radians(tailgate_ang))
        if name in ("rear_glass", "rear_glass_pane"): return T @ rot_x(math.radians(rear_glass_ang))
        if name in ("wheel_fl", "wheel_fr"): return T @ rot_y(math.radians(steer_deg)) @ rot_x(math.radians(wheel_spin_deg))
        if name in ("wheel_rl", "wheel_rr"): return T @ rot_x(math.radians(wheel_spin_deg))
        if name in ("wiper_l", "wiper_r"): return T @ rot_axis(ws_norm, math.radians(wiper_deg))
        if name == "steering_wheel": return T @ rot_axis(sw_axis, math.radians(steer_deg * 4.5))
        return T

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
            sx = cx_hi + focal_x * pos_v[:, 0] * inv_z
            sy = cy_hi - focal_y * pos_v[:, 1] * inv_z
            sz = neg_z  # true linear positive depth

            ntris = pos_local.shape[0] // 3
            for ti in range(ntris):
                i0 = ti * 3
                e1x, e1y = sx[i0 + 1] - sx[i0], sy[i0 + 1] - sy[i0]
                e2x, e2y = sx[i0 + 2] - sx[i0], sy[i0 + 2] - sy[i0]
                if not glass_pass and (e1x * e2y - e1y * e2x) >= 0.0:
                    continue

                x0, x1, x2 = sx[i0], sx[i0 + 1], sx[i0 + 2]
                y0, y1, y2 = sy[i0], sy[i0 + 1], sy[i0 + 2]
                z0, z1, z2 = sz[i0], sz[i0 + 1], sz[i0 + 2]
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

                # Perspective-correct depth & barycentric weights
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

                    # 4-band crisp studio cel lighting
                    band = np.where(
                        (ndotl > 0.58) | (nw_interp[..., 1] > 0.80),
                        1.24,
                        np.where(ndotl > 0.06, 1.04, np.where(ndotl > -0.26, 0.88, 0.72)),
                    )
                    band = np.where(nw_interp[..., 1] < -0.50, 0.62, band)

                    # Analytical Ambient Occlusion for crisp pixel-art depth (flares, rockers, grille bay)
                    ao = np.ones_like(band)
                    if sid in (1, 2, 3, 4):
                        # Under fender flare overhang & lower rocker skirt
                        near_fw = (np.abs(px_w) > 0.50) & (py_w < 0.82) & (pz_w > 0.65) & (pz_w < 1.50)
                        near_rw = (np.abs(px_w) > 0.50) & (py_w < 0.82) & (pz_w > -1.42) & (pz_w < -0.50)
                        ao = np.where(near_fw | near_rw, 0.80, ao)
                        ao = np.where(py_w < 0.52, np.minimum(ao, 0.82), ao)
                    if sid == 13:
                        # Subtle cowl shadow recess at rear of hood
                        ao = np.where((pz_w < 0.55) & (py_w < 1.135), 0.88, ao)

                    if mid in (2, 3, 4, 5, 6, 7, 8, 10) or np.all(base_col > 0.85):
                        band = np.maximum(band, 0.98)
                        ao = np.ones_like(band)
                    elif float(np.max(base_col)) < 0.18:
                        # Keep wheel wells, grille bay, and dark rubber gaskets deep & crisp (no washed gray!)
                        band = np.minimum(band, 0.86)

                    pix_rgb = np.clip(base_col[None, None, :] * (band * ao)[..., None], 0.0, 1.0)

                    em_col = None
                    if mid == 2 and (lights.get("headlights") or lights.get("high_beams")):
                        em_col = np.array([1.0, 0.98, 0.90], dtype=np.float32)
                    elif mid == 10 and (lights.get("headlights") or lights.get("high_beams")):
                        em_col = np.array([1.0, 0.94, 0.76], dtype=np.float32)
                    elif mid == 3 and (lights.get("blink_l") or lights.get("hazards")):
                        em_col = np.array([1.0, 0.72, 0.08], dtype=np.float32)
                    elif mid == 4 and (lights.get("blink_r") or lights.get("hazards")):
                        em_col = np.array([1.0, 0.72, 0.08], dtype=np.float32)
                    elif mid in (5, 6) and (lights.get("brake") or lights.get("hazards")):
                        em_col = np.array([1.0, 0.22, 0.20] if lights.get("brake") else [1.0, 0.65, 0.12], dtype=np.float32)
                    elif mid == 7 and lights.get("brake"):
                        em_col = np.array([1.0, 0.22, 0.20], dtype=np.float32)
                    elif mid == 8 and lights.get("reverse"):
                        em_col = np.array([1.0, 1.0, 0.98], dtype=np.float32)
                    if em_col is not None:
                        pix_rgb[:] = em_col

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

    # 2x2 SSAA -> native 256x192 crisp resolve (smooth diagonals, zero blurry haloes)
    if ssaa > 1:
        a_blk = color_hi[:, :, 3].reshape(height, ssaa, width, ssaa)
        d_blk = depth_hi.reshape(height, ssaa, width, ssaa)
        c_blk = color_hi[:, :, :3].reshape(height, ssaa, width, ssaa, 3)
        s_blk = sid_hi.reshape(height, ssaa, width, ssaa)
        m_blk = mid_hi.reshape(height, ssaa, width, ssaa)
        n_blk = nvy_hi.reshape(height, ssaa, width, ssaa)

        solid_cnt = (a_blk > 0.5).sum(axis=(1, 3))
        keep = solid_cnt >= 2

        # Pick nearest solid subpixel per 2x2 block for crisp IDs/depth/material
        d_valid = np.where(a_blk > 0.5, d_blk, 1e9)
        flat_d = d_valid.transpose(0, 2, 1, 3).reshape(height, width, ssaa * ssaa)
        best_idx = np.argmin(flat_d, axis=2)
        yy_i, xx_i = np.meshgrid(np.arange(height), np.arange(width), indexing="ij")

        flat_c = c_blk.transpose(0, 2, 1, 3, 4).reshape(height, width, ssaa * ssaa, 3)
        flat_s = s_blk.transpose(0, 2, 1, 3).reshape(height, width, ssaa * ssaa)
        flat_m = m_blk.transpose(0, 2, 1, 3).reshape(height, width, ssaa * ssaa)
        flat_n = n_blk.transpose(0, 2, 1, 3).reshape(height, width, ssaa * ssaa)
        flat_d0 = flat_d[yy_i, xx_i, best_idx]

        # Average color ONLY across subpixels matching the winning solid material+part for clean edges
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
    else:
        color_buf, depth_buf, sid_buf, mid_buf, nvy_buf = color_hi, depth_hi, sid_hi, mid_hi, nvy_hi

    # Pass 2: Clean 1px top-edge bevel highlight on sharp body panel ridges (no roof-edge speckles)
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
    out[is_bevel, :3] = np.array([0.353, 0.506, 0.667], dtype=np.float32)  # #5a81aa 1px highlight

    # Pass 3: Crisp 1px colored-dark interior panel seams (foreground-biased, zero double-thick staircases)
    for dy, dx in ((1, 0), (0, 1)):
        sid_n = np.roll(np.roll(sid_buf, dy, axis=0), dx, axis=1)
        dep_n = np.roll(np.roll(depth_buf, dy, axis=0), dx, axis=1)
        part_diff = (sid_buf != sid_n) & (sid_n > 0) & (dep_n >= depth_buf - 0.04)
        depth_jump = (dep_n - depth_buf) > 0.28
        seam = solid & (part_diff | depth_jump)
        out[seam, :3] = np.where(
            (mid_buf[seam, None] == int(MAT_BODY)),
            np.array([0.118, 0.200, 0.310], dtype=np.float32),  # #1e334f clean dark-blue panel line
            np.array([0.063, 0.090, 0.141], dtype=np.float32),  # #101724
        )

    for dy, dx in ((-1, 0), (1, 0), (0, -1), (0, 1)):
        shifted = np.roll(np.roll(solid, dy, axis=0), dx, axis=1)
        if dy == -1: shifted[-1, :] = False
        if dy == 1:  shifted[0, :] = False
        if dx == -1: shifted[:, -1] = False
        if dx == 1:  shifted[:, 0] = False
        edge_out = (~solid) & shifted
        out[edge_out, :3] = np.array([0.039, 0.063, 0.110], dtype=np.float32)  # #0a101c
        out[edge_out, 3] = 1.0

    rgba_raw = (np.clip(out, 0.0, 1.0) * 255.0 + 0.5).astype(np.uint8)
    rgba_pal = snap_rgba_to_palette(rgba_raw)

    # Align lowest pixel onto ground_y vertically while keeping horizontal center exact
    ys_nz, _ = np.where(rgba_pal[:, :, 3] > 0)
    if len(ys_nz) > 0:
        max_y = int(ys_nz.max())
        dy = ground_y - max_y
        if dy != 0:
            shifted_buf = np.zeros_like(rgba_pal)
            src_y0 = max(0, -dy)
            src_y1 = min(height, height - dy)
            dst_y0 = max(0, dy)
            dst_y1 = dst_y0 + (src_y1 - src_y0)
            shifted_buf[dst_y0:dst_y1, :, :] = rgba_pal[src_y0:src_y1, :, :]
            rgba_pal = shifted_buf
    return rgba_pal


# ---------------------------------------------------------------------------
# Pure-Python PNG I/O & Helpers
# ---------------------------------------------------------------------------
def save_png_rgba(path: str, rgba: np.ndarray):
    h, w, _ = rgba.shape
    raw = b"".join(b"\x00" + rgba[y].tobytes() for y in range(h))

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    idat = zlib.compress(raw, level=9)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n")
        f.write(chunk(b"IHDR", ihdr))
        f.write(chunk(b"IDAT", idat))
        f.write(chunk(b"IEND", b""))


def decode_png_rgba(path: str) -> np.ndarray:
    with open(path, "rb") as f:
        data = f.read()
    pos = 8
    idat_chunks = []
    w = h = bit_depth = color_type = 0
    while pos < len(data):
        length = struct.unpack(">I", data[pos:pos + 4])[0]
        tag = data[pos + 4:pos + 8]
        payload = data[pos + 8:pos + 8 + length]
        pos += 12 + length
        if tag == b"IHDR":
            w, h, bit_depth, color_type = struct.unpack(">IIBB", payload[:10])
        elif tag == b"IDAT":
            idat_chunks.append(payload)
        elif tag == b"IEND":
            break
    assert bit_depth == 8 and color_type == 6, f"Expected 8-bit RGBA PNG, got {bit_depth}/{color_type}"
    raw = zlib.decompress(b"".join(idat_chunks))
    stride = w * 4 + 1
    out = np.zeros((h, w, 4), dtype=np.uint8)
    prev = np.zeros(w * 4, dtype=np.uint8)
    for y in range(h):
        ftype = raw[y * stride]
        row = np.frombuffer(raw, dtype=np.uint8, count=w * 4, offset=y * stride + 1).astype(np.int16)
        if ftype == 1:
            for x in range(4, w * 4):
                row[x] = (row[x] + row[x - 4]) & 0xFF
        elif ftype == 2:
            row = (row + prev) & 0xFF
        elif ftype == 3:
            for x in range(w * 4):
                a = row[x - 4] if x >= 4 else 0
                row[x] = (row[x] + ((a + int(prev[x])) >> 1)) & 0xFF
        elif ftype == 4:
            for x in range(w * 4):
                a = int(row[x - 4]) if x >= 4 else 0
                b = int(prev[x])
                c = int(prev[x - 4]) if x >= 4 else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                row[x] = (row[x] + pr) & 0xFF
        out[y] = row.astype(np.uint8).reshape(w, 4)
        prev = out[y].reshape(-1)
    return out


def upscale_nn(img: np.ndarray, factor: int) -> np.ndarray:
    return np.repeat(np.repeat(img, factor, axis=0), factor, axis=1)


def save_palette_json():
    os.makedirs(os.path.dirname(PALETTE_JSON_PATH), exist_ok=True)
    with open(PALETTE_JSON_PATH, "w", encoding="utf-8") as f:
        json.dump({
            "palette": SAHARA_PALETTE_V4,
            "count": len(SAHARA_PALETTE_V4),
            "source": "base.png / uploaded_media_1796255208297.jpg (v4 telephoto + AO)",
        }, f, indent=2)
    print(f"Saved {len(SAHARA_PALETTE_V4)}-color palette -> {PALETTE_JSON_PATH}")


# ---------------------------------------------------------------------------
# Quantitative Silhouette IoU + 3-Row Verify Diagnostic
# ---------------------------------------------------------------------------
def run_verify(parts_data):
    save_palette_json()
    angles = [("0 deg", 0.0, 0), ("45 deg", 45.0, 1), ("90 deg", 90.0, 2), ("180 deg", 180.0, 4)]
    cw, ch = 256, 192

    base_png = r"G:\Programming\OBDII-MEGA2560-ELM327\2d sprites\base.png"
    base_arr = decode_png_rgba(base_png)
    ref_cell_w = base_arr.shape[1] // 8

    # 3-row 2x comparison diagnostic sheet:
    # Row 0: v4 rendered | Row 1: base.png reference | Row 2: silhouette overlap (Green=match, Red=base only, Blue=v4 only)
    comp = np.full((3 * ch * 2, len(angles) * cw * 2, 4), [245, 246, 248, 255], dtype=np.uint8)

    t0 = time.time()
    rendered_map = {}
    for name, ang, _ in angles + [("270 deg", 270.0, 6)]:
        im = render_pixel_art_view(parts_data, width=cw, height=ch, yaw_deg=ang)
        rendered_map[ang] = im
        ys, xs = np.where(im[:, :, 3] > 0)
        w, h = int(xs.max() - xs.min() + 1), int(ys.max() - ys.min() + 1)
        print(f"v4 {name:8s}: x=[{xs.min()}..{xs.max()}] y=[{ys.min()}..{ys.max()}] size={w}x{h} W/H={w / h:.3f}")
    print(f"5-angle render time: {time.time() - t0:.2f}s")

    for col_i, (label, ang, base_idx) in enumerate(angles):
        im_v4 = rendered_map[ang]
        vy, vx = np.where(im_v4[:, :, 3] > 0)
        v_crop = im_v4[vy.min():vy.max() + 1, vx.min():vx.max() + 1]
        v4_2x = upscale_nn(im_v4, 2)
        a4 = v4_2x[:, :, 3:4].astype(np.float32) / 255.0
        comp[0:ch * 2, col_i * cw * 2:(col_i + 1) * cw * 2, :3] = (
            v4_2x[:, :, :3].astype(np.float32) * a4 + 245.0 * (1.0 - a4) + 0.5
        ).astype(np.uint8)

        ref_tile = base_arr[:, base_idx * ref_cell_w:(base_idx + 1) * ref_cell_w]
        ry, rx = np.where(ref_tile[:, :, 3] > 20)
        crop = ref_tile[ry.min():ry.max() + 1, rx.min():rx.max() + 1]

        # Display reference scaled to match height in Row 1
        scale_disp = min((cw * 2 - 24) / crop.shape[1], (ch * 2 - 24) / crop.shape[0])
        nw_d, nh_d = max(1, int(crop.shape[1] * scale_disp)), max(1, int(crop.shape[0] * scale_disp))
        yi_d = np.clip((np.arange(nh_d) / scale_disp).astype(int), 0, crop.shape[0] - 1)
        xi_d = np.clip((np.arange(nw_d) / scale_disp).astype(int), 0, crop.shape[1] - 1)
        resized = crop[yi_d[:, None], xi_d[None, :]]
        ox = col_i * cw * 2 + (cw * 2 - nw_d) // 2
        oy = ch * 2 + (ch * 2 - nh_d) - 24
        ra = resized[:, :, 3:4].astype(np.float32) / 255.0
        comp[oy:oy + nh_d, ox:ox + nw_d, :3] = (
            resized[:, :, :3].astype(np.float32) * ra + 245.0 * (1.0 - ra) + 0.5
        ).astype(np.uint8)

        # Compute quantitative Silhouette IoU aligned by height & centered bottom
        vh, vw = v_crop.shape[0], v_crop.shape[1]
        rh, rw = crop.shape[0], crop.shape[1]
        ref_scaled_h = vh
        ref_scaled_w = max(1, int(round(rw * (vh / float(rh)))))
        yi_r = np.clip((np.arange(ref_scaled_h) * (rh / float(ref_scaled_h))).astype(int), 0, rh - 1)
        xi_r = np.clip((np.arange(ref_scaled_w) * (rw / float(ref_scaled_w))).astype(int), 0, rw - 1)
        ref_mask_scaled = crop[yi_r[:, None], xi_r[None, :], 3] > 20
        v_mask = v_crop[:, :, 3] > 0

        ov_w = max(vw, ref_scaled_w)
        ov_h = vh
        m_v = np.zeros((ov_h, ov_w), dtype=bool)
        m_r = np.zeros((ov_h, ov_w), dtype=bool)
        ox_v = (ov_w - vw) // 2
        ox_r = (ov_w - ref_scaled_w) // 2
        m_v[:, ox_v:ox_v + vw] = v_mask
        m_r[:, ox_r:ox_r + ref_scaled_w] = ref_mask_scaled

        inter = np.logical_and(m_v, m_r).sum()
        union = np.logical_or(m_v, m_r).sum()
        iou = inter / float(max(union, 1))
        print(f"Silhouette IoU ({label:7s}): {iou:.4f} (v4_WH={vw/vh:.3f} vs base_WH={rw/rh:.3f})")

        # Draw 2x color-coded overlap in Row 2: Green=match, Red=missing(base only), Blue=extra(v4 only)
        ov_rgb = np.full((ov_h, ov_w, 3), 245, dtype=np.uint8)
        both = m_v & m_r
        only_r = (~m_v) & m_r
        only_v = m_v & (~m_r)
        ov_rgb[both] = [46, 170, 82]
        ov_rgb[only_r] = [220, 62, 62]
        ov_rgb[only_v] = [56, 118, 224]
        ov_2x = upscale_nn(ov_rgb, 2)
        px0 = col_i * cw * 2 + (cw * 2 - ov_2x.shape[1]) // 2
        py0 = 2 * ch * 2 + (ch * 2 - ov_2x.shape[0]) // 2
        py1 = min(comp.shape[0], py0 + ov_2x.shape[0])
        px1 = min(comp.shape[1], px0 + ov_2x.shape[1])
        comp[max(0, py0):py1, max(0, px0):px1, :3] = ov_2x[:py1 - max(0, py0), :px1 - max(0, px0)]

    out_path = r"G:\image-gen\outputs\orbit_64_v4_verify.png"
    save_png_rgba(out_path, comp)
    print("Saved 3-row verify diagnostic PNG ->", out_path)


def run_orbit64(parts_data):
    save_palette_json()
    out_root = r"G:\Programming\OBDII-MEGA2560-ELM327\2d sprites\pixelforge\orbit_64"
    frames_dir = os.path.join(out_root, "frames")
    share_dir = r"G:\image-gen\outputs\orbit_64_final"
    os.makedirs(frames_dir, exist_ok=True)
    os.makedirs(share_dir, exist_ok=True)

    cw, ch = 256, 192
    grid = np.zeros((ch * 8, cw * 8, 4), dtype=np.uint8)
    preview_8 = np.zeros((ch * 2, cw * 4, 4), dtype=np.uint8)

    t0 = time.time()
    min_x_all, max_x_all, min_y_all, max_y_all = cw, -1, ch, -1
    for i in range(64):
        yaw = i * 5.625
        frame = render_pixel_art_view(parts_data, width=cw, height=ch, yaw_deg=yaw)
        ys, xs = np.where(frame[:, :, 3] > 0)
        min_x_all = min(min_x_all, int(xs.min()))
        max_x_all = max(max_x_all, int(xs.max()))
        min_y_all = min(min_y_all, int(ys.min()))
        max_y_all = max(max_y_all, int(ys.max()))

        save_png_rgba(os.path.join(frames_dir, f"frame_{i:02d}.png"), frame)
        r, c = divmod(i, 8)
        grid[r * ch:(r + 1) * ch, c * cw:(c + 1) * cw] = frame

        if i % 8 == 0:
            pr, pc = divmod(i // 8, 4)
            preview_8[pr * ch:(pr + 1) * ch, pc * cw:(pc + 1) * cw] = frame

        if (i + 1) % 16 == 0:
            print(f"Rendered pixel-art orbit frame {i + 1}/64 ({yaw:.3f} deg) [{time.time() - t0:.1f}s]")

    print(f"All 64 frames union bounds: x=[{min_x_all}..{max_x_all}] y=[{min_y_all}..{max_y_all}]")
    grid_path = os.path.join(out_root, "orbit_64_grid_8x8.png")
    save_png_rgba(grid_path, grid)
    prev_path = os.path.join(share_dir, "orbit_64_v4_preview_8dir.png")
    save_png_rgba(prev_path, upscale_nn(preview_8, 2))
    print("Saved 8x8 grid ->", grid_path)
    print("Saved 8-dir 2x preview ->", prev_path)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--verify", action="store_true")
    parser.add_argument("--orbit64", action="store_true")
    args = parser.parse_args()

    parts = build_all_parts()
    parts_data = [(p.name, p.part_id, p.is_glass, p.pivot, p.to_local_float_array()) for p in parts]

    if args.orbit64:
        run_orbit64(parts_data)
    else:
        run_verify(parts_data)


if __name__ == "__main__":
    main()
