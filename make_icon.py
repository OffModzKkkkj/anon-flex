#!/usr/bin/env python3
# [MAHI68] make_icon.py — generates the ANON Flex app icon (iOS squircle style).
# pure python (no PIL): analytic anti-aliased renderer + PNG writer.
import math, struct, zlib, os, sys

ROOT = os.path.dirname(os.path.abspath(__file__))

def clamp(x, a=0.0, b=1.0):
    return a if x < a else b if x > b else x

def lerp(a, b, t):
    return a + (b - a) * t

def rrect_sd(px, py, cx, cy, hw, hh, r):
    dx = abs(px - cx) - (hw - r)
    dy = abs(py - cy) - (hh - r)
    ax = dx if dx > 0 else 0.0
    ay = dy if dy > 0 else 0.0
    m = dx if dx > dy else dy
    return math.hypot(ax, ay) + (m if m < 0 else 0.0) - r

def seg_dist(px, py, ax, ay, bx, by):
    vx, vy = bx - ax, by - ay
    wx, wy = px - ax, py - ay
    L = vx * vx + vy * vy
    t = clamp((wx * vx + wy * vy) / L) if L > 0 else 0.0
    dx, dy = px - (ax + vx * t), py - (ay + vy * t)
    return math.hypot(dx, dy)

WAVE = [
    (-0.70, 0.68), (-0.47, 0.68), (-0.38, 0.68), (-0.31, 0.58),
    (-0.25, 0.79), (-0.18, 0.45), (-0.11, 0.86), (-0.04, 0.60),
    (0.02, 0.73), (0.09, 0.66), (0.17, 0.68), (0.42, 0.68), (0.52, 0.68),
]

def render(size, round_icon=False):
    buf = bytearray(size * size * 4)
    n = 5.0
    a = 0.955
    pix_scale = size / 2.0
    for y in range(size):
        py = (y + 0.5) / size * 2.0 - 1.0
        for x in range(size):
            px = (x + 0.5) / size * 2.0 - 1.0

            # --- mask (iOS squircle or circle) ---
            if round_icon:
                rr = math.hypot(px, py)
                d_mask = (rr - a * 0.985) / 0.985       # coordinate units (approx 1)
                d_mask_px = d_mask * pix_scale
            else:
                ax = abs(px) / a
                ay = abs(py) / a
                f = ax ** n + ay ** n - 1.0
                gx = (n / a) * (ax ** (n - 1.0))
                gy = (n / a) * (ay ** (n - 1.0))
                g = math.hypot(gx, gy)
                d_mask = f / g if g > 1e-9 else 10.0
                d_mask_px = d_mask * pix_scale
            alpha = clamp(0.5 - d_mask_px)
            if alpha <= 0.0:
                continue

            # --- background gradient (top #0D162A -> bottom #04060C) ---
            t = clamp((py + 1.0) * 0.5)
            r = lerp(13.0, 4.0, t)
            g = lerp(23.0, 6.0, t)
            b = lerp(44.0, 13.0, t)

            # upper-left cyan atmospheric glow
            gl = math.exp(-(((px + 0.42) ** 2 + (py + 0.40) ** 2) * 2.6))
            r += gl * 18.0; g += gl * 74.0; b += gl * 130.0
            # lower-right indigo glow
            gl2 = math.exp(-(((px - 0.48) ** 2 + (py - 0.55) ** 2) * 3.2))
            r += gl2 * 36.0; g += gl2 * 16.0; b += gl2 * 84.0
            # top sheen
            sheen = clamp(1.0 - (py + 1.0) * 1.15) * clamp(0.55 - px * 0.45)
            r += sheen * 26.0; g += sheen * 34.0; b += sheen * 48.0

            # inner rim light (subtle glass edge)
            rim_d = abs(d_mask_px)
            if rim_d < size * 0.030:
                rim = math.exp(-((rim_d / (size * 0.011)) ** 2))
                lw = clamp(0.62 - 0.34 * px - 0.42 * py)
                k = rim * lw * 0.42
                r += 190.0 * k; g += 224.0 * k; b += 255.0 * k

            # --- waveform pulse (lower third) ---
            wd = min(seg_dist(px, py, WAVE[i][0], WAVE[i][1], WAVE[i + 1][0], WAVE[i + 1][1])
                     for i in range(len(WAVE) - 1))
            wglow = math.exp(-(wd * 24.0) ** 2)
            r += wglow * 34.0; g += wglow * 112.0; b += wglow * 150.0
            wa = clamp(0.5 - (wd - 0.026) * pix_scale * 0.9)
            if wa > 0.0:
                k = wa * 0.96
                wr, wg, wb = 128.0, 229.0, 255.0
                r = lerp(r, wr, k); g = lerp(g, wg, k); b = lerp(b, wb, k)

            # --- F monogram geometry (shifted up a touch) ---
            bars = [
                (-0.24, -0.07, 0.115, 0.465, 0.045),   # stem
                (0.030, -0.495, 0.385, 0.105, 0.050),  # top bar
                (-0.045, -0.045, 0.305, 0.095, 0.050), # middle bar
            ]
            d_f = 1e9
            for (cx, cy, hw, hh, rad) in bars:
                sd = rrect_sd(px, py, cx, cy, hw, hh, rad)
                if sd < d_f:
                    d_f = sd
            # parallax frosted plate behind the F
            d_p = 1e9
            for (cx, cy, hw, hh, rad) in bars:
                sd = rrect_sd(px, py, cx + 0.065, cy + 0.070, hw, hh, rad)
                if sd < d_p:
                    d_p = sd
            pa = clamp(0.5 - d_p * pix_scale / 2.2) * 0.34
            if pa > 0.0:
                r = lerp(r, 84.0, pa); g = lerp(g, 190.0, pa); b = lerp(b, 255.0, pa)

            # cyan glow around F
            fg = math.exp(-(max(d_f, 0.0) * 7.5) ** 2) * 0.44
            r += fg * 24.0; g += fg * 110.0; b += fg * 165.0

            # main F fill: white -> electric cyan gradient
            fa = clamp(0.5 - d_f * pix_scale)
            if fa > 0.0:
                tf = clamp((py + 0.52) / 0.95)
                fr = lerp(244.0, 86.0, tf)
                fg2 = lerp(251.0, 204.0, tf)
                fb = lerp(255.0, 244.0, tf)
                # top-left bevel light
                bev = clamp(0.5 - d_f * pix_scale + 0.24) * clamp((-(py + 0.15)) * 0.8 + 0.2)
                fr = clamp(fr + bev * 36.0); fg2 = clamp(fg2 + bev * 36.0); fb = clamp(fb + bev * 36.0)
                r = lerp(r, fr, fa); g = lerp(g, fg2, fa); b = lerp(b, fb, fa)

            i = (y * size + x) * 4
            buf[i] = int(clamp(r, 0, 255) + 0.5)
            buf[i + 1] = int(clamp(g, 0, 255) + 0.5)
            buf[i + 2] = int(clamp(b, 0, 255) + 0.5)
            buf[i + 3] = int(clamp(alpha) * 255.0 + 0.5)
    return bytes(buf)

def chunk(tag, data):
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff)

def write_png(path, w, h, rgba):
    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)
        raw += rgba[y * stride:(y + 1) * stride]
    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(raw), 9))
    png += chunk(b"IEND", b"")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)

def main():
    densities = [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)]
    for name, sz in densities:
        sq = render(sz, round_icon=False)
        write_png(os.path.join(ROOT, "res", "mipmap-" + name, "ic_launcher.png"), sz, sz, sq)
        rd = render(sz, round_icon=True)
        write_png(os.path.join(ROOT, "res", "mipmap-" + name, "ic_launcher_round.png"), sz, sz, rd)
        print("icon", name, sz)
    prev = render(512, round_icon=False)
    write_png("/tmp/opencode/anon-flex-icon-512.png", 512, 512, prev)
    print("preview /tmp/opencode/anon-flex-icon-512.png")

if __name__ == "__main__":
    main()
