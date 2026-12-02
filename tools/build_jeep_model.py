#!/usr/bin/env python3
"""
Blueprint-accurate, sculpted 3D model builder & pixel-art verification renderer
for the 2015 2-Door Jeep Wrangler JK Sahara (Hydro/Slate Blue).

Measured directly against 1796142087030.jpg:
  - Total height H = 1.78m, length L = 3.78m (L/H = 2.12), width W = 1.76m
  - Smooth vertex normals on curved lofts (hood crown, roof fillets, tires)
  - Hard normals on deliberate panel edges (door seams, grille slots, bumpers)
  - Tapered downward-sloping hood + narrow nose exposing wide trapezoidal Sahara flares
  - Tumblehome-tapered hardtop cabin + rounded Freedom Top roof cap
  - Wide 5-spoke 18" Sahara alloy rims on all 4 road wheels + full-size spare

Generates:
  - app/src/main/assets/jeep3d/jeep_jk_sahara.j3d   (binary articulated mesh)
  - tools/export/jeep_2015_sahara.obj & .mtl        (Wavefront 3D export)
  - tools/preview/turnaround_8angles.png             (8-angle transparent RGBA sheet)
  - tools/preview/states_showcase.png                (articulation/lights/closeup check)
"""

import math
import os
import struct
import zlib
import numpy as np

# ---------------------------------------------------------------------------
# Palette & Material IDs (sampled directly from 1796142087030.jpg)
# ---------------------------------------------------------------------------
MAT_BODY        = 0.0   # Recolorable Sahara navy-slate blue paint
MAT_STATIC      = 1.0   # Trim, bumpers, tires, alloy rims, interior, plates
MAT_HEADLIGHT   = 2.0   # Round headlights
MAT_TURN_L      = 3.0   # Left turn signals
MAT_TURN_R      = 4.0   # Right turn signals
MAT_BRAKE_L     = 5.0   # Rear left tail / brake
MAT_BRAKE_R     = 6.0   # Rear right tail / brake
MAT_BRAKE_HIGH  = 7.0   # 3rd brake light above spare tire
MAT_REVERSE     = 8.0   # Rear reverse white lamps
MAT_GLASS       = 9.0   # Translucent tinted window glass
MAT_FOG         = 10.0  # Front bumper fog lights
MAT_GRILLE_BAY  = 11.0  # Grille slots / engine bay recess (overheat glow)

C_BODY       = (0.184, 0.267, 0.400)  # Exact sampled Sahara Blue (#2F4466)
C_BODY_DARK  = (0.145, 0.212, 0.325)  # Subtle panel recess / gasket lip blue
C_TRIM       = (0.175, 0.195, 0.228)  # Matte charcoal bumpers, mirrors, hinges
C_TRIM_DARK  = (0.110, 0.125, 0.150)  # Deep wheel wells, undercarriage, grille backing
C_TIRE       = (0.180, 0.198, 0.236)  # Slate rubber tire sidewall
C_TREAD      = (0.225, 0.246, 0.288)  # Tire tread lugs
C_ALLOY      = (0.715, 0.745, 0.785)  # Sahara 5-spoke silver alloy / step plate / bezels
C_ALLOY_DARK = (0.505, 0.540, 0.585)  # Recessed rim pocket / badge shading
C_INTERIOR   = (0.175, 0.190, 0.215)  # Cabin tub, dash, steering column
C_SEAT       = (0.260, 0.275, 0.305)  # Cloth/leather seats
C_SEAT_LIGHT = (0.335, 0.350, 0.380)  # Seat bolsters / headrests
C_PLATE      = (0.970, 0.980, 0.995)  # License plate crisp white
C_PLATE_TEXT = (0.360, 0.390, 0.430)  # Subtle plate lettering band
C_HEADLIGHT  = (0.835, 0.865, 0.900)  # Headlight off reflector lens
C_FOG        = (0.740, 0.775, 0.815)  # Fog lamp off lens
C_AMBER      = (0.850, 0.435, 0.085)  # Front amber turn marker off
C_RED_TAIL   = (0.675, 0.135, 0.150)  # Tail / brake off
C_REVERSE    = (0.860, 0.885, 0.910)  # Reverse lamp off
C_GLASS      = (0.275, 0.345, 0.395)  # Tinted olive-slate glass base
C_GLASS_GLNT = (0.560, 0.650, 0.720)  # Subtle diagonal window reflection
C_EXHAUST    = (0.400, 0.425, 0.460)  # Exhaust pipe steel

WS_NORMAL = (0.0, 0.4671, 0.8842)     # Unit normal of ~27.8 deg raked windshield


# ---------------------------------------------------------------------------
# Sculpted Mesh Builder (Flat + Smooth-Normal Loft Primitives)
# ---------------------------------------------------------------------------
class PartBuilder:
    def __init__(self, name: str, part_id: int, pivot=(0.0, 0.0, 0.0), is_glass: bool = False):
        self.name = name
        self.part_id = part_id
        self.pivot = np.array(pivot, dtype=np.float32)
        self.is_glass = is_glass
        # List of (p0, p1, p2, n0, n1, n2, color, mat_id)
        self.tris = []

    def _add_tri_normals(self, a, b, c, na, nb, nc, color, mat_id):
        a = np.asarray(a, dtype=np.float32)
        b = np.asarray(b, dtype=np.float32)
        c = np.asarray(c, dtype=np.float32)
        area_n = np.cross(b - a, c - a)
        if float(np.linalg.norm(area_n)) < 1e-8:
            return
        self.tris.append((
            a, b, c,
            np.asarray(na, dtype=np.float32),
            np.asarray(nb, dtype=np.float32),
            np.asarray(nc, dtype=np.float32),
            np.asarray(color, dtype=np.float32),
            float(mat_id),
        ))

    def _add_tri(self, a, b, c, color, mat_id, flip=False):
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
        self.tris.append((a, b, c, n, n, n, np.asarray(color, dtype=np.float32), float(mat_id)))

    def add_quad(self, p0, p1, p2, p3, color, mat_id=MAT_STATIC, double_sided=False):
        """CCW outward flat-shaded quad."""
        self._add_tri(p0, p1, p2, color, mat_id)
        self._add_tri(p0, p2, p3, color, mat_id)
        if double_sided:
            self._add_tri(p0, p1, p2, color, mat_id, flip=True)
            self._add_tri(p0, p2, p3, color, mat_id, flip=True)

    def add_quad_smooth(self, p0, p1, p2, p3, n0, n1, n2, n3, color, mat_id=MAT_STATIC):
        self._add_tri_normals(p0, p1, p2, n0, n1, n2, color, mat_id)
        self._add_tri_normals(p0, p2, p3, n0, n2, n3, color, mat_id)

    def add_smooth_loft(self, rings, color, mat_id=MAT_STATIC, closed_u=False,
                        cap_start=False, cap_end=False, smooth_u=True, smooth_v=True):
        """
        Loft a grid of points rings[v][u] (v=0..M-1, u=0..N-1) with outward winding
        and optional smooth vertex normals along u and/or v.
        """
        m = len(rings)
        n = len(rings[0])
        pts = np.array(rings, dtype=np.float32)  # (M, N, 3)

        u_count = n if closed_u else (n - 1)
        # Accumulate area-weighted face normals per grid vertex
        vnorms = np.zeros_like(pts)
        quads = []
        for v in range(m - 1):
            for u in range(u_count):
                u2 = (u + 1) % n
                p00 = pts[v, u]
                p10 = pts[v + 1, u]
                p11 = pts[v + 1, u2]
                p01 = pts[v, u2]
                fn1 = np.cross(p10 - p00, p11 - p00)
                fn2 = np.cross(p11 - p00, p01 - p00)
                fn = fn1 + fn2
                quads.append((v, u, u2, fn1, fn2))
                vnorms[v, u] += fn
                vnorms[v + 1, u] += fn
                vnorms[v + 1, u2] += fn
                vnorms[v, u2] += fn

        lens = np.linalg.norm(vnorms, axis=2, keepdims=True)
        lens = np.where(lens < 1e-7, 1.0, lens)
        vnorms = vnorms / lens

        for v, u, u2, fn1, fn2 in quads:
            p00 = pts[v, u]
            p10 = pts[v + 1, u]
            p11 = pts[v + 1, u2]
            p01 = pts[v, u2]
            if smooth_u and smooth_v:
                self.add_quad_smooth(p00, p10, p11, p01,
                                     vnorms[v, u], vnorms[v + 1, u], vnorms[v + 1, u2], vnorms[v, u2],
                                     color, mat_id)
            else:
                self.add_quad(p00, p10, p11, p01, color, mat_id)

        if cap_start:
            c0 = np.mean(pts[0], axis=0)
            for u in range(u_count):
                u2 = (u + 1) % n
                self._add_tri(c0, pts[0, u], pts[0, u2], color, mat_id)
        if cap_end:
            c1 = np.mean(pts[-1], axis=0)
            for u in range(u_count):
                u2 = (u + 1) % n
                self._add_tri(c1, pts[-1, u2], pts[-1, u], color, mat_id)

    def add_box(self, x0, y0, z0, x1, y1, z1, color, mat_id=MAT_STATIC,
                faces=None, x_taper_top=0.0, z_taper_top=0.0):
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
            self.add_quad(q[0], q[1], q[2], q[3], color, mat_id)

    def add_tapered_prism_y(self, y0, y1, x0_bot, x1_bot, z0_bot, z1_bot,
                            x0_top, x1_top, z0_top, z1_top, color, mat_id=MAT_STATIC, faces=None):
        b00 = (x0_bot, y0, z0_bot)
        b10 = (x1_bot, y0, z0_bot)
        b11 = (x1_bot, y0, z1_bot)
        b01 = (x0_bot, y0, z1_bot)
        t00 = (x0_top, y1, z0_top)
        t10 = (x1_top, y1, z0_top)
        t11 = (x1_top, y1, z1_top)
        t01 = (x0_top, y1, z1_top)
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
            self.add_quad(q[0], q[1], q[2], q[3], color, mat_id)

    def add_extruded_poly_x(self, x0, x1, yz_pts, color, mat_id=MAT_STATIC):
        n = len(yz_pts)
        area = sum(yz_pts[i][0] * yz_pts[(i + 1) % n][1] - yz_pts[(i + 1) % n][0] * yz_pts[i][1] for i in range(n))
        pts = list(yz_pts) if area > 0 else list(reversed(yz_pts))
        cy = sum(p[0] for p in pts) / n
        cz = sum(p[1] for p in pts) / n
        for i in range(n):
            y1, z1 = pts[i]
            y2, z2 = pts[(i + 1) % n]
            self.add_quad((x0, y1, z1), (x1, y1, z1), (x1, y2, z2), (x0, y2, z2), color, mat_id)
            self._add_tri((x1, cy, cz), (x1, y1, z1), (x1, y2, z2), color, mat_id)
            self._add_tri((x0, cy, cz), (x0, y2, z2), (x0, y1, z1), color, mat_id)

    def add_cylinder(self, p0, p1, r0, r1, segs, color, mat_id=MAT_STATIC,
                     cap0=True, cap1=True, smooth_side=True):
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
                                     rads[i], rads[j], rads[j], rads[i], color, mat_id)
            else:
                self.add_quad(ring0[i], ring0[j], ring1[j], ring1[i], color, mat_id)
            if cap0 and r0 > 1e-5:
                self._add_tri(p0, ring0[j], ring0[i], color, mat_id)
            if cap1 and r1 > 1e-5:
                self._add_tri(p1, ring1[i], ring1[j], color, mat_id)

    def add_trapezoid_flare(self, x_in_pts, x_out_pts, profile_yz, lip_drop,
                            color, mat_id=MAT_BODY, is_left=True):
        """
        Builds a sculpted flat-topped trapezoidal Jeep Sahara fender flare from
        explicit (y_in, z_in) and (y_out, z_out) profile chains so the front flare
        juts out prominently beside the narrow grille, matching 1796142087030.jpg!
        profile_yz: list of (y_arch, z_arch, y_top, z_top) from front leg -> top shelf -> rear leg.
        """
        n = len(profile_yz)
        # Build top shelf + outer skirt + underside wheel-well lip with crisp Sahara profile
        for i in range(n - 1):
            yi0, zi0, yo0, zo0 = profile_yz[i]
            yi1, zi1, yo1, zo1 = profile_yz[i + 1]
            xi0, xi1 = x_in_pts[i], x_in_pts[i + 1]
            xo0, xo1 = x_out_pts[i], x_out_pts[i + 1]
            yd0, yd1 = yo0 - lip_drop, yo1 - lip_drop

            if is_left:
                # Top sloped blue shelf (+Y)
                self.add_quad((xi0, yo0, zo0), (xi1, yo1, zo1), (xo1, yd1, zo1), (xo0, yd0, zo0), color, mat_id)
                # Outer lip vertical face (-X)
                self.add_quad((xo0, yd0, zo0), (xo1, yd1, zo1), (xo1, yi1, zi1), (xo0, yi0, zi0), color, mat_id)
                # Dark underside wheel-well arch liner (-Y)
                self.add_quad((xo0, yi0, zi0), (xo1, yi1, zi1), (xi1, yi1, zi1), (xi0, yi0, zi0), C_TRIM_DARK, MAT_STATIC)
                # Inner mounting face (+X)
                self.add_quad((xi0, yi0, zi0), (xi1, yi1, zi1), (xi1, yo1, zo1), (xi0, yo0, zo0), color, mat_id)
            else:
                # Top sloped blue shelf (+Y)
                self.add_quad((xi1, yo1, zo1), (xi0, yo0, zo0), (xo0, yd0, zo0), (xo1, yd1, zo1), color, mat_id)
                # Outer lip vertical face (+X)
                self.add_quad((xo1, yd1, zo1), (xo0, yd0, zo0), (xo0, yi0, zi0), (xo1, yi1, zi1), color, mat_id)
                # Dark underside wheel-well arch liner (-Y)
                self.add_quad((xo1, yi1, zi1), (xo0, yi0, zi0), (xi0, yi0, zi0), (xi1, yi1, zi1), C_TRIM_DARK, MAT_STATIC)
                # Inner mounting face (-X)
                self.add_quad((xi1, yi1, zi1), (xi0, yi0, zi0), (xi0, yo0, zo0), (xi1, yo1, zo1), color, mat_id)

        # End caps (front bottom +Z & rear bottom -Z)
        for idx, flip_cap in [(0, is_left), (n - 1, not is_left)]:
            yi, zi, yo, zo = profile_yz[idx]
            xi, xo = x_in_pts[idx], x_out_pts[idx]
            yd = yo - lip_drop
            q = ((xi, yi, zi), (xo, yi, zi), (xo, yd, zo), (xi, yo, zo))
            if flip_cap:
                self.add_quad(q[0], q[3], q[2], q[1], color, mat_id)
            else:
                self.add_quad(q[0], q[1], q[2], q[3], color, mat_id)

    def to_local_float_array(self) -> np.ndarray:
        if not self.tris:
            return np.zeros((0, 10), dtype=np.float32)
        arr = np.empty((len(self.tris) * 3, 10), dtype=np.float32)
        px, py, pz = self.pivot
        for idx, (a, b, c, na, nb, nc, col, mid) in enumerate(self.tris):
            base = idx * 3
            for k, (pt, nrm) in enumerate(((a, na), (b, nb), (c, nc))):
                arr[base + k, 0] = pt[0] - px
                arr[base + k, 1] = pt[1] - py
                arr[base + k, 2] = pt[2] - pz
                arr[base + k, 3:6] = nrm
                arr[base + k, 6:9] = col
                arr[base + k, 9] = mid
        return arr


# ---------------------------------------------------------------------------
# Sculpted 18" 5-Spoke Sahara Wheel Builder (24 segments, smooth rubber)
# ---------------------------------------------------------------------------
def build_sahara_wheel(part: PartBuilder, cx: float, cy: float, cz: float,
                       tire_r: float = 0.385, tire_w: float = 0.255,
                       facing_sign: float = -1.0, axis: str = "x"):
    segs = 24
    rim_r = tire_r * 0.64      # Larger 18" Sahara alloy rim (~64% of tire OD!)
    bevel_r = tire_r * 0.91
    hw = tire_w * 0.5
    bw = hw * 0.83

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
        ns0 = nr0 * 0.65 + ax_dir * 0.76
        ns0 /= np.linalg.norm(ns0)
        ns1 = nr1 * 0.65 + ax_dir * 0.76
        ns1 /= np.linalg.norm(ns1)

        # Smooth curved tread band with subtle alternating shoulder lugs
        tread_col = C_TREAD if (i % 2 == 0) else C_TIRE
        quad_ws(P(-bw, tire_r, a0), P(-bw, tire_r, a1), P(+bw, tire_r, a1), P(+bw, tire_r, a0),
                nr0, nr1, nr1, nr0, tread_col)

        # Smooth outer & inner shoulder bevels
        quad_ws(P(+bw, tire_r, a0), P(+bw, tire_r, a1), P(+hw, bevel_r, a1), P(+hw, bevel_r, a0),
                nr0, nr1, ns1, ns0, C_TIRE)
        quad_ws(P(-hw, bevel_r, a0), P(-hw, bevel_r, a1), P(-bw, tire_r, a1), P(-bw, tire_r, a0),
                nr0, nr1, nr1, nr0, C_TIRE)

        # Smooth outer & inner sidewalls down to rim
        quad_ws(P(+hw, bevel_r, a0), P(+hw, bevel_r, a1), P(+hw, rim_r, a1), P(+hw, rim_r, a0),
                ns0, ns1, ax_dir, ax_dir, C_TIRE)
        quad_w(P(-hw, rim_r, a0), P(-hw, rim_r, a1), P(-hw, bevel_r, a1), P(-hw, bevel_r, a0), C_TRIM_DARK)

        # Outer alloy rim lip
        rim_lip = rim_r * 0.87
        quad_w(P(+hw, rim_r, a0), P(+hw, rim_r, a1), P(+hw * 0.86, rim_lip, a1), P(+hw * 0.86, rim_lip, a0), C_ALLOY)
        # Inner dark rim barrel behind spokes (shows realistic dark pockets between 5 spokes!)
        quad_w(P(+hw * 0.86, rim_lip, a0), P(+hw * 0.86, rim_lip, a1),
               P(+hw * 0.28, rim_lip * 0.90, a1), P(+hw * 0.28, rim_lip * 0.90, a0), C_TRIM_DARK)
        quad_w(P(-hw, rim_r, a1), P(-hw, rim_r, a0), P(-hw * 0.35, 0.02, a0), P(-hw * 0.35, 0.02, a1), C_TRIM_DARK)
        # Brake rotor / dark backing disc inside wheel
        quad_w(P(+hw * 0.28, rim_lip * 0.90, a0), P(+hw * 0.28, rim_lip * 0.90, a1),
               P(+hw * 0.28, 0.04, a1), P(+hw * 0.28, 0.04, a0), C_TRIM_DARK)

    # Center alloy hub + 5 wide Sahara star spokes
    hub_r = rim_r * 0.30
    spoke_out_r = rim_r * 0.89
    hub_ax_in = hw * 0.40
    hub_ax_out = hw * 0.93

    if axis == "x":
        part.add_cylinder((cx + hub_ax_in * facing_sign, cy, cz),
                          (cx + hub_ax_out * facing_sign, cy, cz),
                          hub_r, hub_r * 0.90, 12, C_ALLOY)
        part.add_cylinder((cx + hub_ax_out * facing_sign, cy, cz),
                          (cx + (hub_ax_out + 0.014) * facing_sign, cy, cz),
                          hub_r * 0.44, hub_r * 0.40, 10, C_ALLOY_DARK)
    else:
        part.add_cylinder((cx, cy, cz + hub_ax_in * facing_sign),
                          (cx, cy, cz + hub_ax_out * facing_sign),
                          hub_r, hub_r * 0.90, 12, C_ALLOY)
        part.add_cylinder((cx, cy, cz + hub_ax_out * facing_sign),
                          (cx, cy, cz + (hub_ax_out + 0.014) * facing_sign),
                          hub_r * 0.44, hub_r * 0.40, 10, C_ALLOY_DARK)

    for s in range(5):
        ang = 2.0 * math.pi * s / 5.0 + 0.18
        da_in = 0.34
        da_out = 0.26
        ax_hub = hw * 0.92
        ax_tip = hw * 0.85   # Slightly dished toward rim lip
        ax_b = hw * 0.56

        p_in0 = P(ax_hub, hub_r * 0.78, ang - da_in)
        p_in1 = P(ax_hub, hub_r * 0.78, ang + da_in)
        p_out1 = P(ax_tip, spoke_out_r, ang + da_out)
        p_out0 = P(ax_tip, spoke_out_r, ang - da_out)
        quad_w(p_out0, p_out1, p_in1, p_in0, C_ALLOY)

        b_in0 = P(ax_b, hub_r * 0.78, ang - da_in)
        b_in1 = P(ax_b, hub_r * 0.78, ang + da_in)
        b_out1 = P(ax_b, spoke_out_r, ang + da_out)
        b_out0 = P(ax_b, spoke_out_r, ang - da_out)
        quad_w(b_out0, p_out0, p_in0, b_in0, C_ALLOY_DARK)
        quad_w(p_out1, b_out1, b_in1, p_in1, C_ALLOY_DARK)

        # Lug nut recess between spokes
        la = ang + math.pi / 5.0
        lr = hub_r * 0.64
        if axis == "x":
            part.add_cylinder((cx + (hub_ax_out - 0.008) * facing_sign, cy + lr * math.sin(la), cz + lr * math.cos(la)),
                              (cx + (hub_ax_out + 0.012) * facing_sign, cy + lr * math.sin(la), cz + lr * math.cos(la)),
                              0.013, 0.010, 6, C_TRIM_DARK)
        else:
            part.add_cylinder((cx + lr * math.cos(la), cy + lr * math.sin(la), cz + (hub_ax_out - 0.008) * facing_sign),
                              (cx + lr * math.cos(la), cy + lr * math.sin(la), cz + (hub_ax_out + 0.012) * facing_sign),
                              0.013, 0.010, 6, C_TRIM_DARK)


# ---------------------------------------------------------------------------
# Sculpted 2015 2-Door Jeep Wrangler JK Sahara Assembly
# ---------------------------------------------------------------------------
def build_all_parts():
    FRONT_AXLE_Z = 1.08
    REAR_AXLE_Z  = -1.12
    WHEEL_X      = 0.74
    TIRE_R       = 0.385

    body = PartBuilder("body", part_id=1, pivot=(0.0, 0.0, 0.0), is_glass=False)
    body_glass = PartBuilder("body_glass", part_id=1, pivot=(0.0, 0.0, 0.0), is_glass=True)

    # 1. Undercarriage, Solid Axles, Differentials & Rear-Left Tailpipe
    body.add_box(-0.54, 0.33, -1.56, +0.54, 0.45, +1.58, C_TRIM_DARK)
    body.add_cylinder((-0.66, TIRE_R, FRONT_AXLE_Z), (+0.66, TIRE_R, FRONT_AXLE_Z), 0.052, 0.052, 8, C_TRIM_DARK)
    body.add_cylinder((-0.66, TIRE_R, REAR_AXLE_Z), (+0.66, TIRE_R, REAR_AXLE_Z), 0.052, 0.052, 8, C_TRIM_DARK)
    body.add_box(-0.13, 0.28, FRONT_AXLE_Z - 0.09, +0.13, 0.47, FRONT_AXLE_Z + 0.09, C_TRIM_DARK)
    body.add_box(-0.13, 0.28, REAR_AXLE_Z - 0.09, +0.13, 0.47, REAR_AXLE_Z + 0.09, C_TRIM_DARK)
    body.add_cylinder((-0.46, 0.34, -1.42), (-0.48, 0.31, -1.72), 0.036, 0.034, 8, C_EXHAUST)

    # 2. Full 3D Cabin Interior (visible through tinted glass & open doors)
    body.add_box(-0.64, 0.43, -1.54, +0.64, 0.50, +0.46, C_INTERIOR)
    body.add_box(-0.68, 0.50, -1.52, -0.46, 0.84, -0.82, C_INTERIOR)
    body.add_box(+0.46, 0.50, -1.52, +0.68, 0.84, -0.82, C_INTERIOR)
    # Dashboard & center console
    body.add_box(-0.62, 0.72, +0.12, +0.62, 1.13, +0.42, C_INTERIOR, z_taper_top=0.04)
    body.add_box(-0.14, 0.50, -0.20, +0.14, 0.84, +0.20, C_TRIM_DARK)
    body.add_box(-0.48, 1.12, +0.10, -0.20, 1.19, +0.28, C_TRIM_DARK)
    # Contoured Front Bucket Seats + Headrests
    for sx in (-0.34, +0.34):
        body.add_box(sx - 0.20, 0.51, -0.26, sx + 0.20, 0.65, +0.08, C_SEAT)
        body.add_box(sx - 0.18, 0.63, -0.35, sx + 0.18, 1.21, -0.18, C_SEAT, x_taper_top=0.02)
        body.add_box(sx - 0.10, 1.21, -0.34, sx + 0.10, 1.39, -0.23, C_SEAT_LIGHT, x_taper_top=0.02)
    # Rear Seat Bench
    body.add_box(-0.44, 0.51, -1.04, +0.44, 0.66, -0.72, C_SEAT)
    body.add_box(-0.43, 0.64, -1.16, +0.43, 1.13, -1.00, C_SEAT)
    # Interior Roll Cage (tucked cleanly inside tumblehome cabin!)
    body.add_cylinder((-0.51, 1.59, -0.52), (+0.51, 1.59, -0.52), 0.028, 0.028, 8, C_TRIM_DARK)
    body.add_cylinder((-0.51, 1.59, -1.36), (+0.51, 1.59, -1.36), 0.028, 0.028, 8, C_TRIM_DARK)
    body.add_cylinder((-0.51, 1.59, -0.52), (-0.51, 1.59, -1.36), 0.028, 0.028, 8, C_TRIM_DARK)
    body.add_cylinder((+0.51, 1.59, -0.52), (+0.51, 1.59, -1.36), 0.028, 0.028, 8, C_TRIM_DARK)
    body.add_cylinder((-0.51, 1.59, -1.36), (-0.50, 0.84, -1.48), 0.028, 0.028, 8, C_TRIM_DARK)
    body.add_cylinder((+0.51, 1.59, -1.36), (+0.50, 0.84, -1.48), 0.028, 0.028, 8, C_TRIM_DARK)
    # Interior rearview mirror
    body.add_box(-0.10, 1.57, +0.09, +0.10, 1.62, +0.14, C_TRIM_DARK)

    # 3. Sculpted Tapered Downward-Sloping Hood & Narrow Front Nose
    # Engine bay core (tucked inside narrow tapered nose halfW=0.53)
    body.add_tapered_prism_y(0.56, 1.01, -0.66, +0.66, +0.34, +1.55,
                             -0.55, +0.55, +0.34, +1.55, C_TRIM_DARK, MAT_GRILLE_BAY)
    # Tapered outer engine/fender cheek panels behind front flare (flush ±0.715 at cowl -> ±0.56 at grille)
    for sign in (-1.0, +1.0):
        p_cowl_bot = (sign * 0.715, 0.70, 0.34)
        p_cowl_top = (sign * 0.715, 1.13, 0.34)
        p_nose_bot = (sign * 0.56, 0.68, 1.58)
        p_nose_top = (sign * 0.56, 0.99, 1.58)
        if sign < 0:
            body.add_quad(p_cowl_bot, p_nose_bot, p_nose_top, p_cowl_top, C_BODY, MAT_BODY)
        else:
            body.add_quad(p_nose_bot, p_cowl_bot, p_cowl_top, p_nose_top, C_BODY, MAT_BODY)

    # Smoothly domed, tapered, downward-sloping JK Hood (lofted across 6 Z-stations x 7 curved crown points!)
    hood_stations = [
        (0.32, 1.13, 1.195, 0.715),  # Cowl base flush with ±0.72 beltline
        (0.65, 1.10, 1.175, 0.675),
        (1.02, 1.06, 1.135, 0.630),
        (1.36, 1.02, 1.090, 0.588),
        (1.56, 0.98, 1.045, 0.565),  # Curved front brow
        (1.625, 0.96, 1.005, 0.560), # Nose lip meeting grille smoothly
    ]
    hood_rings = []
    xs_frac = [-1.0, -0.92, -0.60, 0.0, +0.60, +0.92, +1.0]
    ys_crown = [0.0, 0.65, 0.94, 1.00, 0.94, 0.65, 0.0]
    for z_st, y_edge, y_top, hw in hood_stations:
        ring = []
        for xf, yc in zip(xs_frac, ys_crown):
            ring.append((xf * hw, y_edge + (y_top - y_edge) * yc, z_st))
        hood_rings.append(ring)
    body.add_smooth_loft(hood_rings, C_BODY, MAT_BODY, closed_u=False, cap_start=False, cap_end=False)
    # Hood front brow lip & rear cowl vent grille
    body.add_box(-0.51, 1.14, +0.31, +0.51, 1.18, +0.41, C_TRIM, MAT_STATIC)
    # Black exterior hood latches on tapered hood flanks
    body.add_box(-0.60, 0.96, +1.28, -0.55, 1.04, +1.36, C_TRIM, MAT_STATIC)
    body.add_box(+0.55, 0.96, +1.28, +0.60, 1.04, +1.36, C_TRIM, MAT_STATIC)

    # 4. Iconic 7-Slot JK Grille (narrow width ±0.57, curved upper tilt matching hood brow!)
    # Lower chin bar (y = 0.55..0.63, z = 1.56..1.65)
    body.add_box(-0.57, 0.55, +1.56, +0.57, 0.63, +1.65, C_BODY, MAT_BODY)
    # Outer headlight cheek panels (vertical lower + slightly swept-back upper)
    for x0, x1 in ((-0.57, -0.29), (+0.29, +0.57)):
        body.add_box(x0, 0.63, +1.56, x1, 0.87, +1.65, C_BODY, MAT_BODY)
        body.add_tapered_prism_y(0.87, 1.00, x0, x1, 1.55, 1.65, x0, x1, 1.54, 1.60, C_BODY, MAT_BODY)
    # Upper grille header bar across 7 slots
    body.add_tapered_prism_y(0.92, 1.00, -0.30, +0.30, 1.55, 1.64, -0.30, +0.30, 1.54, 1.60, C_BODY, MAT_BODY)
    # Dark radiator recessed backing behind the 7 slots
    body.add_box(-0.30, 0.62, +1.55, +0.30, 0.93, +1.59, C_TRIM_DARK, MAT_GRILLE_BAY)
    # 8 vertical blue grille bars creating 7 tall dark vertical slots!
    for bx in np.linspace(-0.275, +0.275, 8):
        body.add_box(bx - 0.017, 0.63, +1.58, bx + 0.017, 0.88, +1.645, C_BODY, MAT_BODY)
        body.add_tapered_prism_y(0.88, 0.93, bx - 0.017, bx + 0.017, 1.58, 1.645,
                                 bx - 0.017, bx + 0.017, 1.57, 1.62, C_BODY, MAT_BODY)
    # Silver "Jeep" nose badge above slots
    body.add_box(-0.075, 0.955, +1.615, +0.075, 0.978, +1.628, C_ALLOY, MAT_STATIC)

    # Recessed 7" Round Headlights + Silver Bezel Rings + Lower Amber Turn Signals
    for hx in (-0.42, +0.42):
        body.add_cylinder((hx, 0.79, 1.625), (hx, 0.79, 1.650), 0.095, 0.090, 16, C_TRIM_DARK, MAT_STATIC)
        body.add_cylinder((hx, 0.79, 1.630), (hx, 0.79, 1.653), 0.084, 0.082, 16, C_ALLOY, MAT_STATIC)
        body.add_cylinder((hx, 0.79, 1.635), (hx, 0.79, 1.656), 0.072, 0.072, 16, C_HEADLIGHT, MAT_HEADLIGHT)
    body.add_cylinder((-0.43, 0.64, 1.630), (-0.43, 0.64, 1.658), 0.036, 0.033, 10, C_AMBER, MAT_TURN_L)
    body.add_cylinder((+0.43, 0.64, 1.630), (+0.43, 0.64, 1.658), 0.036, 0.033, 10, C_AMBER, MAT_TURN_R)

    # 5. Sculpted Full-Width Front Bumper, Fog Lamps, Tow Hooks & License Plate
    # Center main bumper bar (halfW=0.72) + tapered outer wings to ±0.87
    body.add_box(-0.72, 0.36, +1.62, +0.72, 0.54, +1.81, C_TRIM, MAT_STATIC, z_taper_top=0.02)
    body.add_tapered_prism_y(0.37, 0.52, -0.87, -0.71, +1.56, +1.76, -0.85, -0.71, +1.58, +1.74, C_TRIM, MAT_STATIC)
    body.add_tapered_prism_y(0.37, 0.52, +0.71, +0.87, +1.56, +1.76, +0.71, +0.85, +1.58, +1.74, C_TRIM, MAT_STATIC)
    # Raised center bumper valance & lower skid tray
    body.add_box(-0.42, 0.33, +1.64, +0.42, 0.56, +1.83, C_TRIM_DARK, MAT_STATIC)
    # Recessed Front Fog Lamps
    body.add_cylinder((-0.50, 0.45, 1.79), (-0.50, 0.45, 1.818), 0.046, 0.042, 10, C_FOG, MAT_FOG)
    body.add_cylinder((+0.50, 0.45, 1.79), (+0.50, 0.45, 1.818), 0.046, 0.042, 10, C_FOG, MAT_FOG)
    # Front License Plate + subtle text bar
    body.add_box(-0.18, 0.385, +1.825, +0.18, 0.515, +1.842, C_PLATE, MAT_STATIC)
    body.add_box(-0.13, 0.430, +1.838, +0.13, 0.470, +1.846, C_PLATE_TEXT, MAT_STATIC)

    # 6. Body Tub, Rocker Sills, Sahara Running Boards & Rear Quarter Panels
    # Rocker sills below doors (z = -0.54 .. +0.36)
    body.add_tapered_prism_y(0.42, 0.49, -0.69, -0.60, -0.54, +0.36, -0.72, -0.60, -0.54, +0.36, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.42, 0.49, +0.60, +0.69, -0.54, +0.36, +0.60, +0.72, -0.54, +0.36, C_BODY, MAT_BODY)
    # Front cowl side panels (between front flare & door hinge z = +0.30 .. +0.60)
    body.add_tapered_prism_y(0.44, 1.19, -0.69, -0.60, +0.30, +0.60, -0.72, -0.60, +0.30, +0.60, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.44, 1.19, +0.60, +0.69, +0.30, +0.60, +0.60, +0.72, +0.30, +0.60, C_BODY, MAT_BODY)
    # Crisp thin silver "SAHARA / Jeep" side emblem on cowl flank
    body.add_box(-0.732, 0.87, +0.37, -0.718, 0.90, +0.52, C_ALLOY, MAT_STATIC)
    body.add_box(+0.718, 0.87, +0.37, +0.732, 0.90, +0.52, C_ALLOY, MAT_STATIC)

    # Sahara Running Boards (charcoal body + metallic silver top trim)
    for sx_in, sx_out in ((-0.70, -0.87), (+0.70, +0.87)):
        body.add_box(sx_in, 0.34, -0.58, sx_out, 0.40, +0.54, C_TRIM, MAT_STATIC)
        body.add_box(sx_in + (0.01 if sx_in < 0 else -0.01), 0.395, -0.55,
                     sx_out - (-0.012 if sx_out < 0 else 0.012), 0.415, +0.51, C_ALLOY, MAT_STATIC)

    # Rear Quarter Panels (z = -1.62 .. -0.50, leaving rear arch & tailgate cutout)
    body.add_box(-0.72, 0.84, -1.62, -0.60, 1.19, -0.50, C_BODY, MAT_BODY)
    body.add_box(+0.60, 0.84, -1.62, +0.72, 1.19, -0.50, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.45, 0.85, -0.69, -0.60, -0.74, -0.50, -0.72, -0.60, -0.74, -0.50, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.45, 0.85, +0.60, +0.69, -0.74, -0.50, +0.60, +0.72, -0.74, -0.50, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.48, 0.85, -0.69, -0.60, -1.62, -1.44, -0.72, -0.60, -1.62, -1.44, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(0.48, 0.85, +0.60, +0.69, -1.62, -1.44, +0.60, +0.72, -1.62, -1.44, C_BODY, MAT_BODY)
    # Deep inner wheel-well liners
    body.add_box(-0.62, 0.42, +0.64, -0.46, 0.85, +1.52, C_TRIM_DARK, MAT_STATIC)
    body.add_box(+0.46, 0.42, +0.64, +0.62, 0.85, +1.52, C_TRIM_DARK, MAT_STATIC)
    body.add_box(-0.64, 0.42, -1.52, -0.48, 0.85, -0.72, C_TRIM_DARK, MAT_STATIC)
    body.add_box(+0.48, 0.42, -1.52, +0.64, 0.85, -0.72, C_TRIM_DARK, MAT_STATIC)
    # Recessed round fuel filler cap on driver rear quarter
    body.add_cylinder((-0.722, 0.99, -1.36), (-0.734, 0.99, -1.36), 0.062, 0.058, 12, C_TRIM_DARK, MAT_STATIC)

    # 7. Iconic Flat-Topped Trapezoidal Sahara Fender Flares (Front & Rear!)
    # Front flares: inner edge follows tapered hood/fender (±0.57 front -> ±0.69 rear), outer flares out to ±0.88!
    front_prof = [
        (0.49, 1.56, 0.56, 1.62),  # Front bottom leg meeting bumper
        (0.67, 1.46, 0.77, 1.54),  # Front angled rise
        (0.81, 1.32, 0.87, 1.38),  # Front top corner
        (0.83, 1.08, 0.88, 1.08),  # Flat top middle
        (0.81, 0.84, 0.87, 0.80),  # Rear top corner
        (0.65, 0.70, 0.75, 0.62),  # Rear angled drop
        (0.42, 0.62, 0.49, 0.54),  # Rear bottom leg meeting running board
    ]
    front_x_in_l  = [-0.57, -0.585, -0.615, -0.645, -0.675, -0.695, -0.71]
    front_x_out_l = [-0.84, -0.87, -0.88, -0.88, -0.88, -0.87, -0.86]
    front_x_in_r  = [-v for v in front_x_in_l]
    front_x_out_r = [-v for v in front_x_out_l]
    body.add_trapezoid_flare(front_x_in_l, front_x_out_l, front_prof, 0.032, C_BODY, MAT_BODY, is_left=True)
    body.add_trapezoid_flare(front_x_in_r, front_x_out_r, front_prof, 0.032, C_BODY, MAT_BODY, is_left=False)

    # Rear flares (around z = -1.12)
    rear_prof = [
        (0.42, -0.64, 0.49, -0.58),  # Front bottom leg meeting running board
        (0.65, -0.74, 0.75, -0.66),
        (0.81, -0.88, 0.87, -0.82),
        (0.83, -1.12, 0.88, -1.12),  # Flat top shelf
        (0.81, -1.36, 0.87, -1.42),
        (0.67, -1.48, 0.76, -1.56),
        (0.49, -1.56, 0.56, -1.62),  # Rear bottom leg meeting rear bumper
    ]
    rear_x_in_l  = [-0.71] * 7
    rear_x_out_l = [-0.86, -0.87, -0.88, -0.88, -0.88, -0.86, -0.84]
    rear_x_in_r  = [+0.71] * 7
    rear_x_out_r = [-v for v in rear_x_out_l]
    body.add_trapezoid_flare(rear_x_in_l, rear_x_out_l, rear_prof, 0.030, C_BODY, MAT_BODY, is_left=True)
    body.add_trapezoid_flare(rear_x_in_r, rear_x_out_r, rear_prof, 0.030, C_BODY, MAT_BODY, is_left=False)

    # 8. Tapered Greenhouse (Tumblehome) + Raked Windshield + Rounded Freedom Top Roof
    # Left & Right Windshield A-pillars (taper inward from ±0.72 at y=1.19 to ±0.58 at y=1.72!)
    for sign in (-1.0, +1.0):
        # Outer pillar skin + inner pillar
        x_b_out, x_b_in = sign * 0.72, sign * 0.62
        x_t_out, x_t_in = sign * 0.58, sign * 0.49
        if sign < 0:
            body.add_quad((x_b_out, 1.19, 0.34), (x_b_out, 1.19, 0.26), (x_t_out, 1.72, -0.02), (x_t_out, 1.72, 0.06), C_BODY, MAT_BODY)
            body.add_quad((x_b_in, 1.19, 0.34), (x_b_out, 1.19, 0.34), (x_t_out, 1.72, 0.06), (x_t_in, 1.72, 0.06), C_BODY, MAT_BODY)
            body.add_quad((x_b_out, 1.19, 0.26), (x_b_in, 1.19, 0.26), (x_t_in, 1.72, -0.02), (x_t_out, 1.72, -0.02), C_BODY, MAT_BODY)
            body.add_quad((x_b_in, 1.19, 0.26), (x_b_in, 1.19, 0.34), (x_t_in, 1.72, 0.06), (x_t_in, 1.72, -0.02), C_BODY, MAT_BODY)
        else:
            body.add_quad((x_b_out, 1.19, 0.26), (x_b_out, 1.19, 0.34), (x_t_out, 1.72, 0.06), (x_t_out, 1.72, -0.02), C_BODY, MAT_BODY)
            body.add_quad((x_b_out, 1.19, 0.34), (x_b_in, 1.19, 0.34), (x_t_in, 1.72, 0.06), (x_t_out, 1.72, 0.06), C_BODY, MAT_BODY)
            body.add_quad((x_b_in, 1.19, 0.26), (x_b_out, 1.19, 0.26), (x_t_out, 1.72, -0.02), (x_t_in, 1.72, -0.02), C_BODY, MAT_BODY)
            body.add_quad((x_b_in, 1.19, 0.34), (x_b_in, 1.19, 0.26), (x_t_in, 1.72, -0.02), (x_t_in, 1.72, 0.06), C_BODY, MAT_BODY)

    # Bottom & Top Windshield Header Bars (thin realistic header matching 1796142087030.jpg)
    body.add_tapered_prism_y(1.18, 1.24, -0.63, +0.63, +0.26, +0.35, -0.61, +0.61, +0.23, +0.33, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(1.65, 1.72, -0.58, +0.58, -0.03, +0.09, -0.57, +0.57, -0.05, +0.06, C_BODY, MAT_BODY)
    # Windshield Glass + subtle diagonal reflection highlight
    body_glass.add_quad((-0.60, 1.23, 0.32), (+0.60, 1.23, 0.32), (+0.50, 1.66, 0.08), (-0.50, 1.66, 0.08),
                        C_GLASS, MAT_GLASS, double_sided=True)
    body_glass.add_quad((-0.36, 1.25, 0.312), (-0.22, 1.25, 0.312), (-0.02, 1.64, 0.092), (-0.16, 1.64, 0.092),
                        C_GLASS_GLNT, MAT_GLASS, double_sided=True)

    # Tumblehome B-pillars (behind doors z = -0.56 .. -0.48)
    body.add_tapered_prism_y(1.18, 1.72, -0.72, -0.62, -0.58, -0.48, -0.58, -0.50, -0.58, -0.48, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(1.18, 1.72, +0.62, +0.72, -0.58, -0.48, +0.50, +0.58, -0.58, -0.48, C_BODY, MAT_BODY)
    # Roof side rails above doors (tapered inward at ±0.58)
    body.add_box(-0.59, 1.65, -0.50, -0.50, 1.72, +0.06, C_BODY, MAT_BODY)
    body.add_box(+0.50, 1.65, -0.50, +0.59, 1.72, +0.06, C_BODY, MAT_BODY)
    # Upper & lower frame rails around rear quarter windows + wide C/D rear corner pillars
    body.add_tapered_prism_y(1.18, 1.72, -0.72, -0.60, -1.62, -1.44, -0.58, -0.48, -1.55, -1.41, C_BODY, MAT_BODY)
    body.add_tapered_prism_y(1.18, 1.72, +0.60, +0.72, -1.62, -1.44, +0.48, +0.58, -1.55, -1.41, C_BODY, MAT_BODY)
    body.add_box(-0.59, 1.64, -1.52, -0.49, 1.72, -0.56, C_BODY, MAT_BODY)
    body.add_box(+0.49, 1.64, -1.52, +0.59, 1.72, -0.56, C_BODY, MAT_BODY)
    body.add_box(-0.58, 1.65, -1.56, +0.58, 1.72, -1.43, C_BODY, MAT_BODY)
    # Black window trim sill on rear quarter windows
    body.add_tapered_prism_y(1.18, 1.23, -0.72, -0.63, -1.46, -0.56, -0.70, -0.62, -1.46, -0.56, C_TRIM, MAT_STATIC)
    body.add_tapered_prism_y(1.18, 1.23, +0.63, +0.72, -1.46, -0.56, +0.62, +0.70, -1.46, -0.56, C_TRIM, MAT_STATIC)
    # Tinted Rear Side Quarter Glass (exact tumblehome slant!)
    body_glass.add_quad((-0.69, 1.22, -1.44), (-0.69, 1.22, -0.57), (-0.57, 1.65, -0.57), (-0.57, 1.65, -1.42),
                        C_GLASS, MAT_GLASS, double_sided=True)
    body_glass.add_quad((+0.69, 1.22, -0.57), (+0.69, 1.22, -1.44), (+0.57, 1.65, -1.42), (+0.57, 1.65, -0.57),
                        C_GLASS, MAT_GLASS, double_sided=True)

    # Smoothly Rounded Freedom Top Roof Cap (ordered -Z -> +Z so (+Z)x(+X)=+Y UPWARD!)
    roof_stations = [
        (-1.55, 1.71, 1.745, 0.57, 0.51),
        (-1.38, 1.72, 1.780, 0.58, 0.52),
        (-0.80, 1.72, 1.785, 0.58, 0.52),
        (-0.18, 1.72, 1.780, 0.58, 0.52),
        (+0.06, 1.71, 1.745, 0.57, 0.51),
    ]
    roof_rings = []
    for z_st, y_bot, y_top, hw_b, hw_t in roof_stations:
        y_mid = y_bot + (y_top - y_bot) * 0.65
        roof_rings.append([
            (-hw_b, y_bot, z_st),
            (-hw_b * 0.96, y_mid, z_st),
            (-hw_t, y_top, z_st),
            (0.0, y_top + 0.008, z_st),
            (+hw_t, y_top, z_st),
            (+hw_b * 0.96, y_mid, z_st),
            (+hw_b, y_bot, z_st),
        ])
    body.add_smooth_loft(roof_rings, C_BODY, MAT_BODY, closed_u=False, cap_start=True, cap_end=True)

    # 9. Rear Bumper, Tail Lights & Rear-Left License Plate
    body.add_box(-0.72, 0.37, -1.78, +0.72, 0.55, -1.58, C_TRIM, MAT_STATIC, z_taper_top=0.02)
    body.add_tapered_prism_y(0.38, 0.53, -0.84, -0.71, -1.74, -1.58, -0.82, -0.71, -1.72, -1.58, C_TRIM, MAT_STATIC)
    body.add_tapered_prism_y(0.38, 0.53, +0.71, +0.84, -1.74, -1.58, +0.71, +0.82, -1.72, -1.58, C_TRIM, MAT_STATIC)
    # Rear-left license plate
    body.add_box(-0.71, 0.63, -1.635, -0.54, 0.77, -1.610, C_PLATE, MAT_STATIC)
    # Square JK Tail Lights (red upper brake/tail + white lower reverse)
    for brake_mat, xl, xh in [(MAT_BRAKE_L, -0.72, -0.58), (MAT_BRAKE_R, +0.58, +0.72)]:
        body.add_box(xl - 0.01, 0.80, -1.65, xh + 0.01, 1.04, -1.59, C_TRIM, MAT_STATIC)
        body.add_box(xl, 0.88, -1.662, xh, 1.02, -1.60, C_RED_TAIL, brake_mat)
        body.add_box(xl, 0.82, -1.662, xh, 0.875, -1.60, C_REVERSE, MAT_REVERSE)

    # 10. Articulated Driver Door (tumblehome-tapered upper frame + mirror!)
    door_fl = PartBuilder("door_fl", part_id=2, pivot=(-0.72, 0.82, +0.30), is_glass=False)
    door_fl_glass = PartBuilder("door_fl_glass", part_id=2, pivot=(-0.72, 0.82, +0.30), is_glass=True)
    # Lower blue door skin (slight tuck at bottom matching body tub)
    door_fl.add_tapered_prism_y(0.47, 1.19, -0.70, -0.64, -0.50, +0.30, -0.725, -0.64, -0.50, +0.30, C_BODY, MAT_BODY)
    # Interior door panel & armrest
    door_fl.add_box(-0.645, 0.51, -0.47, -0.61, 1.15, +0.27, C_INTERIOR, MAT_STATIC)
    door_fl.add_box(-0.615, 0.80, -0.34, -0.57, 0.88, +0.14, C_TRIM_DARK, MAT_STATIC)
    # Black exterior hinges & handle
    door_fl.add_box(-0.740, 0.64, +0.24, -0.71, 0.70, +0.31, C_TRIM, MAT_STATIC)
    door_fl.add_box(-0.740, 1.01, +0.24, -0.71, 1.07, +0.31, C_TRIM, MAT_STATIC)
    door_fl.add_box(-0.745, 0.94, -0.44, -0.72, 0.99, -0.31, C_TRIM, MAT_STATIC)
    # Tumblehome window frame (slanted inward from x=-0.72 at y=1.19 to x=-0.59 at y=1.65)
    door_fl.add_tapered_prism_y(1.19, 1.65, -0.72, -0.66, -0.50, -0.43, -0.59, -0.53, -0.50, -0.43, C_BODY, MAT_BODY)
    door_fl.add_box(-0.60, 1.60, -0.50, -0.53, 1.66, +0.06, C_BODY, MAT_BODY)
    # Front slanted A-pillar edge of door frame
    door_fl.add_quad((-0.72, 1.19, +0.30), (-0.72, 1.19, +0.22), (-0.59, 1.65, -0.02), (-0.59, 1.65, +0.06), C_BODY, MAT_BODY)
    door_fl.add_quad((-0.66, 1.19, +0.22), (-0.66, 1.19, +0.30), (-0.53, 1.65, +0.06), (-0.53, 1.65, -0.02), C_BODY, MAT_BODY)
    door_fl.add_quad((-0.66, 1.19, +0.30), (-0.72, 1.19, +0.30), (-0.59, 1.65, +0.06), (-0.53, 1.65, +0.06), C_BODY, MAT_BODY)
    door_fl.add_quad((-0.72, 1.19, +0.22), (-0.66, 1.19, +0.22), (-0.53, 1.65, -0.02), (-0.59, 1.65, -0.02), C_BODY, MAT_BODY)
    # Compact rectangular side mirror (matched to 1796142087030.jpg!)
    door_fl.add_box(-0.81, 1.18, +0.18, -0.71, 1.23, +0.24, C_TRIM, MAT_STATIC)
    door_fl.add_box(-0.91, 1.16, +0.14, -0.79, 1.31, +0.24, C_TRIM, MAT_STATIC)
    # Tinted door glass (slanted inward cleanly)
    door_fl_glass.add_quad((-0.69, 1.20, -0.44), (-0.69, 1.20, +0.23), (-0.56, 1.61, +0.00), (-0.56, 1.61, -0.44),
                           C_GLASS, MAT_GLASS, double_sided=True)

    # 11. Articulated Passenger Door (mirrored)
    door_fr = PartBuilder("door_fr", part_id=3, pivot=(+0.72, 0.82, +0.30), is_glass=False)
    door_fr_glass = PartBuilder("door_fr_glass", part_id=3, pivot=(+0.72, 0.82, +0.30), is_glass=True)
    door_fr.add_tapered_prism_y(0.47, 1.19, +0.64, +0.70, -0.50, +0.30, +0.64, +0.725, -0.50, +0.30, C_BODY, MAT_BODY)
    door_fr.add_box(+0.61, 0.51, -0.47, +0.645, 1.15, +0.27, C_INTERIOR, MAT_STATIC)
    door_fr.add_box(+0.57, 0.80, -0.34, +0.615, 0.88, +0.14, C_TRIM_DARK, MAT_STATIC)
    door_fr.add_box(+0.71, 0.64, +0.24, +0.740, 0.70, +0.31, C_TRIM, MAT_STATIC)
    door_fr.add_box(+0.71, 1.01, +0.24, +0.740, 1.07, +0.31, C_TRIM, MAT_STATIC)
    door_fr.add_box(+0.72, 0.94, -0.44, +0.745, 0.99, -0.31, C_TRIM, MAT_STATIC)
    door_fr.add_tapered_prism_y(1.19, 1.65, +0.66, +0.72, -0.50, -0.43, +0.53, +0.59, -0.50, -0.43, C_BODY, MAT_BODY)
    door_fr.add_box(+0.53, 1.60, -0.50, +0.60, 1.66, +0.06, C_BODY, MAT_BODY)
    door_fr.add_quad((+0.72, 1.19, +0.22), (+0.72, 1.19, +0.30), (+0.59, 1.65, +0.06), (+0.59, 1.65, -0.02), C_BODY, MAT_BODY)
    door_fr.add_quad((+0.66, 1.19, +0.30), (+0.66, 1.19, +0.22), (+0.53, 1.65, -0.02), (+0.53, 1.65, +0.06), C_BODY, MAT_BODY)
    door_fr.add_quad((+0.72, 1.19, +0.30), (+0.66, 1.19, +0.30), (+0.53, 1.65, +0.06), (+0.59, 1.65, +0.06), C_BODY, MAT_BODY)
    door_fr.add_quad((+0.66, 1.19, +0.22), (+0.72, 1.19, +0.22), (+0.59, 1.65, -0.02), (+0.53, 1.65, -0.02), C_BODY, MAT_BODY)
    door_fr.add_box(+0.71, 1.18, +0.18, +0.81, 1.23, +0.24, C_TRIM, MAT_STATIC)
    door_fr.add_box(+0.79, 1.16, +0.14, +0.91, 1.31, +0.24, C_TRIM, MAT_STATIC)
    door_fr_glass.add_quad((+0.69, 1.20, +0.23), (+0.69, 1.20, -0.44), (+0.56, 1.61, -0.44), (+0.56, 1.61, +0.00),
                           C_GLASS, MAT_GLASS, double_sided=True)

    # 12. Articulated Rear Tailgate + Full-Size 18" 5-Spoke Spare Tire + 3rd Brake Light
    tailgate = PartBuilder("tailgate", part_id=4, pivot=(+0.57, 0.84, -1.61), is_glass=False)
    tailgate.add_box(-0.58, 0.60, -1.62, +0.58, 1.18, -1.53, C_BODY, MAT_BODY)
    tailgate.add_box(-0.54, 0.63, -1.53, +0.54, 1.14, -1.50, C_INTERIOR, MAT_STATIC)
    tailgate.add_box(+0.46, 0.70, -1.64, +0.59, 0.76, -1.60, C_TRIM, MAT_STATIC)
    tailgate.add_box(+0.46, 1.01, -1.64, +0.59, 1.07, -1.60, C_TRIM, MAT_STATIC)
    tailgate.add_box(-0.50, 0.86, -1.645, -0.40, 0.94, -1.615, C_TRIM, MAT_STATIC)
    # Spare tire carrier + high-mount 3rd brake light right above spare
    tailgate.add_box(-0.13, 0.80, -1.72, +0.13, 1.04, -1.61, C_TRIM_DARK, MAT_STATIC)
    tailgate.add_box(-0.04, 1.02, -1.71, +0.04, 1.39, -1.64, C_TRIM_DARK, MAT_STATIC)
    tailgate.add_box(-0.10, 1.35, -1.75, +0.10, 1.41, -1.67, C_TRIM, MAT_STATIC)
    tailgate.add_box(-0.08, 1.36, -1.765, +0.08, 1.40, -1.73, C_RED_TAIL, MAT_BRAKE_HIGH)
    build_sahara_wheel(tailgate, 0.0, 0.96, -1.78, tire_r=0.365, tire_w=0.24, facing_sign=-1.0, axis="z")

    # 13. Articulated Rear Liftgate Glass Hatch (tapered inward to match hardtop!)
    rear_glass = PartBuilder("rear_glass", part_id=5, pivot=(0.0, 1.66, -1.55), is_glass=False)
    rear_glass_pane = PartBuilder("rear_glass_pane", part_id=5, pivot=(0.0, 1.66, -1.55), is_glass=True)
    rear_glass.add_box(-0.49, 1.60, -1.57, +0.49, 1.66, -1.52, C_TRIM, MAT_STATIC)
    rear_glass.add_box(-0.58, 1.18, -1.62, +0.58, 1.23, -1.56, C_TRIM, MAT_STATIC)
    rear_glass.add_tapered_prism_y(1.23, 1.60, -0.58, -0.52, -1.62, -1.56, -0.49, -0.43, -1.57, -1.52, C_TRIM, MAT_STATIC)
    rear_glass.add_tapered_prism_y(1.23, 1.60, +0.52, +0.58, -1.62, -1.56, +0.43, +0.49, -1.57, -1.52, C_TRIM, MAT_STATIC)
    rear_glass.add_box(-0.40, 1.63, -1.59, -0.32, 1.68, -1.53, C_TRIM_DARK, MAT_STATIC)
    rear_glass.add_box(+0.32, 1.63, -1.59, +0.40, 1.68, -1.53, C_TRIM_DARK, MAT_STATIC)
    rear_glass.add_box(-0.02, 1.36, -1.61, +0.02, 1.61, -1.56, C_TRIM_DARK, MAT_STATIC)
    rear_glass_pane.add_quad((-0.52, 1.23, -1.59), (+0.52, 1.23, -1.59), (+0.43, 1.60, -1.54), (-0.43, 1.60, -1.54),
                             C_GLASS, MAT_GLASS, double_sided=True)

    # 14. Four Sculpted 18" 5-Spoke Sahara Road Wheels
    wheel_fl = PartBuilder("wheel_fl", part_id=6, pivot=(-WHEEL_X, TIRE_R, FRONT_AXLE_Z))
    build_sahara_wheel(wheel_fl, -WHEEL_X, TIRE_R, FRONT_AXLE_Z, TIRE_R, 0.255, facing_sign=-1.0, axis="x")

    wheel_fr = PartBuilder("wheel_fr", part_id=7, pivot=(+WHEEL_X, TIRE_R, FRONT_AXLE_Z))
    build_sahara_wheel(wheel_fr, +WHEEL_X, TIRE_R, FRONT_AXLE_Z, TIRE_R, 0.255, facing_sign=+1.0, axis="x")

    wheel_rl = PartBuilder("wheel_rl", part_id=8, pivot=(-WHEEL_X, TIRE_R, REAR_AXLE_Z))
    build_sahara_wheel(wheel_rl, -WHEEL_X, TIRE_R, REAR_AXLE_Z, TIRE_R, 0.255, facing_sign=-1.0, axis="x")

    wheel_rr = PartBuilder("wheel_rr", part_id=9, pivot=(+WHEEL_X, TIRE_R, REAR_AXLE_Z))
    build_sahara_wheel(wheel_rr, +WHEEL_X, TIRE_R, REAR_AXLE_Z, TIRE_R, 0.255, facing_sign=+1.0, axis="x")

    # 15. Dual Front Windshield Wipers (flush on ~27.8 deg windshield plane!)
    # U_ws = (0, 0.8842, -0.4671), WS_NORMAL = (0, 0.4671, 0.8842)
    wipers = []
    for wname, pid, px in [("wiper_l", 10, -0.32), ("wiper_r", 11, +0.08)]:
        wp = PartBuilder(wname, part_id=pid, pivot=(px, 1.22, 0.335))
        wp.add_cylinder((px, 1.22, 0.335), (px + WS_NORMAL[0]*0.02, 1.22 + WS_NORMAL[1]*0.02, 0.335 + WS_NORMAL[2]*0.02),
                        0.020, 0.016, 8, C_TRIM_DARK)
        p_end = (px + 0.23, 1.22 + 0.055 * 0.8842 + WS_NORMAL[1] * 0.015, 0.335 - 0.055 * 0.4671 + WS_NORMAL[2] * 0.015)
        wp.add_cylinder((px + WS_NORMAL[0]*0.015, 1.22 + WS_NORMAL[1]*0.015, 0.335 + WS_NORMAL[2]*0.015),
                        p_end, 0.008, 0.007, 6, C_TRIM_DARK)
        b0 = (p_end[0] - 0.17, p_end[1] - 0.008, p_end[2] + 0.004)
        b1 = (p_end[0] + 0.17, p_end[1] + 0.008, p_end[2] - 0.004)
        wp.add_cylinder(b0, b1, 0.009, 0.009, 6, C_TRIM)
        wipers.append(wp)
    wiper_l, wiper_r = wipers

    # 16. Interior Steering Wheel
    sw = PartBuilder("steering_wheel", part_id=12, pivot=(-0.34, 1.01, +0.04))
    sc = np.array([-0.34, 1.01, +0.04], dtype=np.float32)
    s_ax = np.array([0.0, math.sin(math.radians(22.0)), -math.cos(math.radians(22.0))], dtype=np.float32)
    u_ax = np.array([1.0, 0.0, 0.0], dtype=np.float32)
    v_ax = np.cross(s_ax, u_ax)
    sw.add_cylinder(sc, sc + s_ax * 0.14, 0.026, 0.022, 8, C_TRIM_DARK)
    rim_c = sc + s_ax * 0.03
    rim_r = 0.16
    for i in range(12):
        a0 = 2.0 * math.pi * i / 12.0
        a1 = 2.0 * math.pi * (i + 1) / 12.0
        q0 = rim_c + rim_r * (math.cos(a0) * u_ax + math.sin(a0) * v_ax)
        q1 = rim_c + rim_r * (math.cos(a1) * u_ax + math.sin(a1) * v_ax)
        sw.add_cylinder(q0, q1, 0.017, 0.017, 6, C_TRIM)
    sw.add_cylinder(rim_c - s_ax * 0.014, rim_c + s_ax * 0.020, 0.052, 0.048, 8, C_TRIM_DARK)
    for sp_ang in (0.0, math.pi, -0.5 * math.pi):
        sp_end = rim_c + rim_r * (math.cos(sp_ang) * u_ax + math.sin(sp_ang) * v_ax)
        sw.add_cylinder(rim_c, sp_end, 0.013, 0.011, 6, C_TRIM)

    return [
        body, door_fl, door_fr, tailgate, rear_glass,
        wheel_fl, wheel_fr, wheel_rl, wheel_rr,
        wiper_l, wiper_r, sw,
        body_glass, door_fl_glass, door_fr_glass, rear_glass_pane,
    ]


# ---------------------------------------------------------------------------
# Binary .j3d & Wavefront .obj/.mtl Exporters
# ---------------------------------------------------------------------------
def write_j3d(parts, out_path: str):
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(b"J3D1")
        f.write(struct.pack("<H", len(parts)))
        total_verts = 0
        for p in parts:
            arr = p.to_local_float_array()
            vcount = arr.shape[0]
            total_verts += vcount
            nb = p.name.encode("utf-8")
            flags = 1 if p.is_glass else 0
            f.write(struct.pack("<H", len(nb)))
            f.write(nb)
            f.write(struct.pack("<BBfffI", p.part_id, flags,
                                float(p.pivot[0]), float(p.pivot[1]), float(p.pivot[2]), vcount))
            if vcount > 0:
                f.write(arr.astype("<f4").tobytes())
    print(f"Wrote {out_path} ({os.path.getsize(out_path)} bytes, {len(parts)} parts, {total_verts // 3} tris)")


def write_obj(parts, obj_path: str):
    os.makedirs(os.path.dirname(obj_path), exist_ok=True)
    mtl_path = os.path.splitext(obj_path)[0] + ".mtl"
    mtl_name = os.path.basename(mtl_path)

    mats = {}
    with open(obj_path, "w", encoding="utf-8") as fo:
        fo.write(f"# 2015 Jeep Wrangler JK Sahara (2-door)\nmtllib {mtl_name}\n")
        v_idx = 1
        vn_idx = 1
        for p in parts:
            fo.write(f"g {p.name}\n")
            last_mat = None
            for a, b, c, na, nb, nc, col, mid in p.tris:
                key = (round(float(col[0]), 3), round(float(col[1]), 3), round(float(col[2]), 3), int(round(mid)))
                if key not in mats:
                    mats[key] = f"mat_{len(mats)}"
                mname = mats[key]
                if mname != last_mat:
                    fo.write(f"usemtl {mname}\n")
                    last_mat = mname
                for pt in (a, b, c):
                    fo.write(f"v {pt[0]:.5f} {pt[1]:.5f} {pt[2]:.5f}\n")
                for nm in (na, nb, nc):
                    fo.write(f"vn {nm[0]:.5f} {nm[1]:.5f} {nm[2]:.5f}\n")
                fo.write(f"f {v_idx}//{vn_idx} {v_idx+1}//{vn_idx+1} {v_idx+2}//{vn_idx+2}\n")
                v_idx += 3
                vn_idx += 3

    with open(mtl_path, "w", encoding="utf-8") as fm:
        fm.write("# 2015 Jeep Wrangler JK Sahara materials\n")
        for (r, g, b, mid), mname in mats.items():
            fm.write(f"newmtl {mname}\nKd {r:.4f} {g:.4f} {b:.4f}\n")
            if mid == int(MAT_GLASS):
                fm.write("d 0.42\n")
    print(f"Wrote {obj_path} & {mtl_path} ({len(mats)} materials)")


# ---------------------------------------------------------------------------
# Software Pixel-Art Z-Buffer Verification Renderer (4-band + colored-dark 1px)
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
    m[0, 0] = t*ux*ux + c;    m[0, 1] = t*ux*uy - s*uz; m[0, 2] = t*ux*uz + s*uy
    m[1, 0] = t*ux*uy + s*uz; m[1, 1] = t*uy*uy + c;    m[1, 2] = t*uy*uz - s*ux
    m[2, 0] = t*ux*uz - s*uy; m[2, 1] = t*uy*uz + s*ux; m[2, 2] = t*uz*uz + c
    return m

def trans(x, y, z):
    m = np.eye(4, dtype=np.float32); m[0, 3] = x; m[1, 3] = y; m[2, 3] = z
    return m


def shade_color(base_rgb, mat_id, normal_w, light_states):
    """4-band cel-shading + subtle top specular glint matching 1796142087030.jpg."""
    ldir = np.array([-0.40, 0.80, 0.44], dtype=np.float32)
    ldir /= np.linalg.norm(ldir)
    ndotl = float(np.dot(normal_w, ldir))
    if ndotl > 0.62:
        band = 1.28
    elif ndotl > 0.24:
        band = 1.06
    elif ndotl > -0.15:
        band = 0.84
    else:
        band = 0.62
    if normal_w[1] < -0.5:
        band = 0.56

    col = base_rgb * band
    mid = int(round(mat_id))
    if mid == 2 and (light_states.get("headlights") or light_states.get("high_beams")):
        col = np.array([1.0, 0.98, 0.88] if light_states.get("high_beams") else [1.0, 0.94, 0.72], dtype=np.float32)
    elif mid == 10 and (light_states.get("headlights") or light_states.get("high_beams")):
        col = np.array([1.0, 0.93, 0.72], dtype=np.float32)
    elif mid == 3 and (light_states.get("blink_l") or light_states.get("hazards")):
        col = np.array([1.0, 0.72, 0.05], dtype=np.float32)
    elif mid == 4 and (light_states.get("blink_r") or light_states.get("hazards")):
        col = np.array([1.0, 0.72, 0.05], dtype=np.float32)
    elif mid in (5, 6) and (light_states.get("brake") or light_states.get("hazards")):
        col = np.array([1.0, 0.16, 0.14] if light_states.get("brake") else [1.0, 0.62, 0.08], dtype=np.float32)
    elif mid == 7 and light_states.get("brake"):
        col = np.array([1.0, 0.18, 0.15], dtype=np.float32)
    elif mid == 8 and light_states.get("reverse"):
        col = np.array([1.0, 1.0, 0.98], dtype=np.float32)
    return np.clip(col, 0.0, 1.0)


def render_pixel_view(parts_data, width=280, height=220, yaw_deg=45.0, pitch_deg=12.0,
                      ortho_half_h=1.34, center_y=0.88,
                      door_fl=0.0, door_fr=0.0, tailgate_ang=0.0, rear_glass_ang=0.0,
                      steer_deg=0.0, wheel_spin_deg=0.0, wiper_deg=0.0,
                      lights=None):
    if lights is None:
        lights = {}
    aspect = width / height
    half_w = ortho_half_h * aspect
    V = rot_x(math.radians(pitch_deg)) @ rot_y(math.radians(-yaw_deg)) @ trans(0.0, -center_y, 0.0)
    ws_norm = np.array(WS_NORMAL, dtype=np.float32)
    sw_axis = np.array([0.0, math.sin(math.radians(22.0)), -math.cos(math.radians(22.0))], dtype=np.float32)

    color_buf = np.zeros((height, width, 4), dtype=np.float32)
    depth_buf = np.full((height, width), 1e6, dtype=np.float32)
    norm_buf  = np.zeros((height, width, 3), dtype=np.float32)
    pid_buf   = np.zeros((height, width), dtype=np.int32)

    def part_matrix(name, pivot):
        px, py, pz = pivot
        T = trans(px, py, pz)
        if name in ("door_fl", "door_fl_glass"): return T @ rot_y(math.radians(door_fl))
        if name in ("door_fr", "door_fr_glass"): return T @ rot_y(math.radians(-door_fr))
        if name == "tailgate":                   return T @ rot_y(math.radians(-tailgate_ang))
        if name in ("rear_glass", "rear_glass_pane"): return T @ rot_x(math.radians(rear_glass_ang))
        if name in ("wheel_fl", "wheel_fr"):     return T @ rot_y(math.radians(steer_deg)) @ rot_x(math.radians(wheel_spin_deg))
        if name in ("wheel_rl", "wheel_rr"):     return T @ rot_x(math.radians(wheel_spin_deg))
        if name in ("wiper_l", "wiper_r"):       return T @ rot_axis(ws_norm, math.radians(wiper_deg))
        if name == "steering_wheel":             return T @ rot_axis(sw_axis, math.radians(steer_deg * 4.5))
        return T

    for glass_pass in (False, True):
        for name, pid, is_glass, pivot, verts in parts_data:
            if is_glass != glass_pass or verts.shape[0] == 0:
                continue
            M = part_matrix(name, pivot)
            MV = V @ M
            R3, VR3 = M[:3, :3], MV[:3, :3]

            pos_local = verts[:, 0:3]
            pos_h = np.hstack([pos_local, np.ones((pos_local.shape[0], 1), dtype=np.float32)])
            pos_v = (MV @ pos_h.T).T[:, :3]
            nrm_w = (R3 @ verts[:, 3:6].T).T
            nrm_v = (VR3 @ verts[:, 3:6].T).T

            sx = (pos_v[:, 0] / half_w * 0.5 + 0.5) * width
            sy = (0.5 - pos_v[:, 1] / ortho_half_h * 0.5) * height
            sz = -pos_v[:, 2]

            ntris = pos_local.shape[0] // 3
            for ti in range(ntris):
                i0 = ti * 3
                # Geometric face normal check in view space for culling
                e1x, e1y = sx[i0 + 1] - sx[i0], sy[i0 + 1] - sy[i0]
                e2x, e2y = sx[i0 + 2] - sx[i0], sy[i0 + 2] - sy[i0]
                # Since sy is screen-down, CCW front face has e1x*e2y - e1y*e2x < 0
                if not glass_pass and (e1x * e2y - e1y * e2x) >= 0.0:
                    continue

                x0, x1, x2 = sx[i0], sx[i0 + 1], sx[i0 + 2]
                y0, y1, y2 = sy[i0], sy[i0 + 1], sy[i0 + 2]
                z0, z1, z2 = sz[i0], sz[i0 + 1], sz[i0 + 2]
                minx = max(0, int(math.floor(min(x0, x1, x2))))
                maxx = min(width - 1, int(math.ceil(max(x0, x1, x2))))
                miny = max(0, int(math.floor(min(y0, y1, y2))))
                maxy = min(height - 1, int(math.ceil(max(y0, y1, y2))))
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

                zpix = w0 * z0 + w1 * z1 + w2 * z2
                sub_d = depth_buf[miny:maxy + 1, minx:maxx + 1]
                mask = inside & (zpix < sub_d)
                if not np.any(mask):
                    continue

                # Smoothly interpolate normals for curved surfaces
                nw_interp = (w0[..., None] * nrm_w[i0] + w1[..., None] * nrm_w[i0 + 1] + w2[..., None] * nrm_w[i0 + 2])
                nw_len = np.linalg.norm(nw_interp, axis=2, keepdims=True)
                nw_interp = nw_interp / np.where(nw_len < 1e-6, 1.0, nw_len)

                nv_interp = (w0[..., None] * nrm_v[i0] + w1[..., None] * nrm_v[i0 + 1] + w2[..., None] * nrm_v[i0 + 2])
                nv_len = np.linalg.norm(nv_interp, axis=2, keepdims=True)
                nv_interp = nv_interp / np.where(nv_len < 1e-6, 1.0, nv_len)

                # Vectorized 4-band shade across masked pixels
                ldir = np.array([-0.40, 0.80, 0.44], dtype=np.float32); ldir /= np.linalg.norm(ldir)
                ndotl = np.sum(nw_interp * ldir, axis=2)
                band = np.where(ndotl > 0.62, 1.28, np.where(ndotl > 0.24, 1.06, np.where(ndotl > -0.15, 0.84, 0.62)))
                band = np.where(nw_interp[..., 1] < -0.5, 0.56, band)
                base_col = verts[i0, 6:9]
                mid = int(round(verts[i0, 9]))
                pix_rgb = np.clip(base_col[None, None, :] * band[..., None], 0.0, 1.0)

                # Emissives override
                em_col = None
                if mid == 2 and (lights.get("headlights") or lights.get("high_beams")):
                    em_col = np.array([1.0, 0.98, 0.88] if lights.get("high_beams") else [1.0, 0.94, 0.72], dtype=np.float32)
                elif mid == 10 and (lights.get("headlights") or lights.get("high_beams")):
                    em_col = np.array([1.0, 0.93, 0.72], dtype=np.float32)
                elif mid == 3 and (lights.get("blink_l") or lights.get("hazards")):
                    em_col = np.array([1.0, 0.72, 0.05], dtype=np.float32)
                elif mid == 4 and (lights.get("blink_r") or lights.get("hazards")):
                    em_col = np.array([1.0, 0.72, 0.05], dtype=np.float32)
                elif mid in (5, 6) and (lights.get("brake") or lights.get("hazards")):
                    em_col = np.array([1.0, 0.16, 0.14] if lights.get("brake") else [1.0, 0.62, 0.08], dtype=np.float32)
                elif mid == 7 and lights.get("brake"):
                    em_col = np.array([1.0, 0.18, 0.15], dtype=np.float32)
                elif mid == 8 and lights.get("reverse"):
                    em_col = np.array([1.0, 1.0, 0.98], dtype=np.float32)
                if em_col is not None:
                    pix_rgb[:] = em_col

                if not glass_pass:
                    sub_d[mask] = zpix[mask]
                    color_buf[miny:maxy + 1, minx:maxx + 1, :3][mask] = pix_rgb[mask]
                    color_buf[miny:maxy + 1, minx:maxx + 1, 3][mask] = 1.0
                    norm_buf[miny:maxy + 1, minx:maxx + 1][mask] = nv_interp[mask]
                    pid_buf[miny:maxy + 1, minx:maxx + 1][mask] = pid
                else:
                    a = 0.42
                    dst = color_buf[miny:maxy + 1, minx:maxx + 1, :3]
                    dst[mask] = pix_rgb[mask] * a + dst[mask] * (1.0 - a)
                    color_buf[miny:maxy + 1, minx:maxx + 1, 3][mask] = np.maximum(
                        color_buf[miny:maxy + 1, minx:maxx + 1, 3][mask], 0.85
                    )

    # Pass 2: Soft colored-dark 1px panel lines & crisp #181F29 outer silhouette
    out = color_buf.copy()
    solid = pid_buf > 0
    for dy, dx in ((-1, 0), (1, 0), (0, -1), (0, 1)):
        shifted = np.roll(np.roll(solid, dy, axis=0), dx, axis=1)
        if dy == -1: shifted[-1, :] = False
        if dy == 1:  shifted[0, :] = False
        if dx == -1: shifted[:, -1] = False
        if dx == 1:  shifted[:, 0] = False
        edge_out = (~solid) & shifted
        out[edge_out, :3] = np.array([0.094, 0.122, 0.161], dtype=np.float32)  # #181F29
        out[edge_out, 3] = 1.0

    for dy, dx in ((1, 0), (0, 1)):
        pid_n = np.roll(np.roll(pid_buf, dy, axis=0), dx, axis=1)
        dep_n = np.roll(np.roll(depth_buf, dy, axis=0), dx, axis=1)
        nrm_n = np.roll(np.roll(norm_buf, dy, axis=0), dx, axis=1)
        ndot = np.sum(norm_buf * nrm_n, axis=2)
        part_diff = (pid_buf != pid_n) & (pid_n > 0)
        depth_jump = (dep_n - depth_buf) > 0.20
        normal_crease = (ndot < 0.35) & (pid_n > 0)
        crease = solid & (part_diff | depth_jump | normal_crease)
        out[crease, :3] = out[crease, :3] * 0.275 + np.array([0.041, 0.059, 0.086], dtype=np.float32)

    return (np.clip(out, 0.0, 1.0) * 255.0 + 0.5).astype(np.uint8)


def save_png_rgba(path: str, rgba: np.ndarray):
    h, w, _ = rgba.shape
    raw = b"".join(b"\x00" + rgba[y].tobytes() for y in range(h))
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    idat = zlib.compress(raw, level=6)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n")
        f.write(chunk(b"IHDR", ihdr))
        f.write(chunk(b"IDAT", idat))
        f.write(chunk(b"IEND", b""))


def upscale_nn(img: np.ndarray, factor: int) -> np.ndarray:
    return np.repeat(np.repeat(img, factor, axis=0), factor, axis=1)


def main():
    repo_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    parts = build_all_parts()
    write_j3d(parts, os.path.join(repo_root, "app", "src", "main", "assets", "jeep3d", "jeep_jk_sahara.j3d"))
    write_obj(parts, os.path.join(repo_root, "tools", "export", "jeep_2015_sahara.obj"))

    parts_data = [(p.name, p.part_id, p.is_glass, p.pivot, p.to_local_float_array()) for p in parts]

    # 1. 8-Angle Turnaround matching 1796142087030.jpg camera elevations!
    cw, ch = 312, 224
    cols, rows = 4, 2
    hero_pitches = [6.0, 12.0, 2.0, 12.0, 6.0, 12.0, 2.0, 12.0]
    sheet = np.zeros((rows * ch, cols * cw, 4), dtype=np.uint8)
    for idx in range(8):
        yaw = -idx * 45.0
        tile = render_pixel_view(parts_data, width=cw, height=ch, yaw_deg=yaw, pitch_deg=hero_pitches[idx], ortho_half_h=1.38)
        r, c = divmod(idx, cols)
        sheet[r * ch:(r + 1) * ch, c * cw:(c + 1) * cw] = tile
    save_png_rgba(os.path.join(repo_root, "tools", "preview", "turnaround_8angles.png"), upscale_nn(sheet, 2))

    # 2. States Showcase (articulation, steering, wipers, lights, closeups)
    configs = [
        dict(yaw_deg=-45, pitch_deg=14, door_fl=65, door_fr=65, tailgate_ang=75, rear_glass_ang=82),
        dict(yaw_deg=-35, pitch_deg=14, steer_deg=-30, wiper_deg=45, lights={"headlights": True, "blink_l": True}),
        dict(yaw_deg=+35, pitch_deg=14, steer_deg=+30, wiper_deg=75, lights={"headlights": True, "high_beams": True, "blink_r": True}),
        dict(yaw_deg=+145, pitch_deg=14, door_fl=60, tailgate_ang=70, rear_glass_ang=80, lights={"brake": True, "reverse": True, "hazards": True}),
        dict(yaw_deg=-15, pitch_deg=9, ortho_half_h=0.90, center_y=0.90, steer_deg=-25, wiper_deg=55, lights={"headlights": True, "blink_l": True}),
        dict(yaw_deg=-90, pitch_deg=2, ortho_half_h=1.08, center_y=0.88, wheel_spin_deg=36),
        dict(yaw_deg=+175, pitch_deg=8, ortho_half_h=0.98, center_y=0.90, lights={"brake": True, "reverse": True}),
        dict(yaw_deg=-45, pitch_deg=24, door_fl=65, rear_glass_ang=82),
    ]
    sheet2 = np.zeros((rows * ch, cols * cw, 4), dtype=np.uint8)
    for idx, cfg in enumerate(configs):
        tile = render_pixel_view(parts_data, width=cw, height=ch, **cfg)
        r, c = divmod(idx, cols)
        sheet2[r * ch:(r + 1) * ch, c * cw:(c + 1) * cw] = tile
    save_png_rgba(os.path.join(repo_root, "tools", "preview", "states_showcase.png"), upscale_nn(sheet2, 2))
    print("Preview renders saved to tools/preview/")


if __name__ == "__main__":
    main()
