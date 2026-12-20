"""Pulse 5.0 launch film. Every scene is f(canvas, t) with t in global seconds."""
import math
import skia
from engine import *
from s45 import (DP, WHITE, GREY, shape, vis, focus, compact_layer, wings, glow_glyph, glow_bar, glow_ring,
                 finger, marquee, battery45, logo_image, mixc)

PALETTE = [
    (8.0, 0x34D399, 0.45, 0x065F46, 0x0E7490), (11.5, 0xFF453A, 0.45, 0x7F1D1D, 0x4C1D95),
    (15.0, 0x5AA9FF, 0.45, 0x1D4ED8, 0x0E7490), (18.5, 0xFB923C, 0.5, 0xC2410C, 0x7C2D12),
    (22.0, 0x8A5CFF, 0.45, 0x312E81, 0x6D28D9), (25.5, 0xFFFFFF, 0.3, 0x334155, 0x1E3A8A),
    (29.0, 0xFF7A59, 0.5, 0x9A3412, 0x7F1D1D), (32.0, 0x38BDF8, 0.45, 0x0E7490, 0x1E3A8A),
    (35.0, 0xFACC15, 0.4, 0x854D0E, 0x1E3A8A), (38.5, 0xA78BFA, 0.5, 0x4C1D95, 0x0E7490),
    (41.5, 0xFF4F9A, 0.5, 0xE0457B, 0x5B2A86), (45.0, 0x34D399, 0.4, 0x064E3B, 0x1E3A8A),
    (51.0, 0x8A5CFF, 0.4, 0x312E81, 0x1E293B), (54.0, 0xFFFFFF, 0.25, 0x1E293B, 0x312E81),
]

def pal(t):
    cur = PALETTE[0]; idx = 0
    for i, p in enumerate(PALETTE):
        if t >= p[0]: cur = p; idx = i
    nxt = PALETTE[min(idx + 1, len(PALETTE) - 1)]
    k = ease_io(span(t, nxt[0] - 0.6, nxt[0])) if nxt is not cur else 0
    return (mixc(cur[1], nxt[1], k), lerp(cur[2], nxt[2], k), mixc(cur[3], nxt[3], k), mixc(cur[4], nxt[4], k))

def BG(c, t):
    g, s, _, _ = pal(t); background(c, g, s)

def PH(c, t, **kw):
    _, _, a, b = pal(t); phone(c, t, wall=(a, b), **kw)

def label(c, t, s, t0, t1, y=880):
    a = span(t, t0, t0 + 0.25) * (1 - span(t, t1 - 0.3, t1))
    if a > 0.01: text(c, s, CX, y, 40, 600, WHITE, 0.85 * a)

def rec_dot(c, x, y, r, t, a=1.0):
    k = 0.75 + 0.25 * math.sin(t * 4.2)
    gp = skia.Paint(AntiAlias=True, Color=col(0xFF3B30, 0.5 * a * k), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 8))
    c.drawCircle(x, y, r * 1.5, gp)
    c.drawCircle(x, y, r * (0.92 + 0.08 * k), P(0xFFFF3B30, a))

def shield(c, x, y, size, t, a=1.0):
    b = 0.5 + 0.5 * math.sin(t * 1.6)
    w, h = size * 0.74, size * 0.9
    top = y - h / 2
    p = skia.Path()
    p.moveTo(x, top); p.lineTo(x + w / 2, top + h * 0.16); p.lineTo(x + w / 2, top + h * 0.48)
    p.cubicTo(x + w / 2, top + h * 0.78, x + w * 0.22, top + h * 0.93, x, top + h)
    p.cubicTo(x - w * 0.22, top + h * 0.93, x - w / 2, top + h * 0.78, x - w / 2, top + h * 0.48)
    p.lineTo(x - w / 2, top + h * 0.16); p.close()
    gp = skia.Paint(AntiAlias=True, Color=col(0xFFFFFF, (0.3 + 0.25 * b) * a), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 8))
    c.drawPath(p, gp); c.drawPath(p, P(WHITE, a))
    ck = skia.Path(); ck.moveTo(x - w * 0.2, y + h * 0.02); ck.lineTo(x - w * 0.04, y + h * 0.17); ck.lineTo(x + w * 0.22, y - h * 0.12)
    sp = P(0xFF000000, a, size * 0.09); sp.setStrokeCap(skia.Paint.kRound_Cap); sp.setStrokeJoin(skia.Paint.kRound_Join)
    c.drawPath(ck, sp)

def face(c, x, y, r, a=1.0):
    """Simple contact avatar: a soft gradient disc with initials."""
    g = skia.GradientShader.MakeLinear([(x - r, y - r), (x + r, y + r)], [0xFF8E9AAF, 0xFF4B5563])
    pp = skia.Paint(AntiAlias=True, Shader=g); pp.setAlphaf(a)
    c.drawCircle(x, y, r, pp)
    text(c, 'MD', x, y + r * 0.34, r * 0.9, 700, WHITE, a)

def action_btn(c, x, y, r, gname, bg, a=1.0, gcol=WHITE):
    c.drawCircle(x, y, r, P(bg, a))
    glyph(c, gname, x, y, r * 0.95, gcol, a)

def card_expand(c, t, t0, t1, h_dp, w_open=387, w_closed=196):
    return shape(t, [(t0, w_closed, 36, 18), (t0 + 0.2, w_open, h_dp, 26), (t1 - 0.3, w_closed, 36, 18)])

# ════════════════════════════════════════════════════════════════════════
def s_intro(c, t):
    background(c, 0x34D399, span(t, 1.0, 3.0) * 0.6 * (1 - span(t, 5.4, 6.4) * 0.3), cy=900)
    rise = ease_io(span(t, 5.9, 7.6))
    y_center = lerp(780, ICY, rise)
    phone(c, t, top=lerp(H + 40, PHONE_TOP, rise), alpha=span(t, 5.9, 6.6), wall=(0x065F46, 0x0E7490), statusbar=False)
    dot = ease_out(span(t, 0.35, 1.0))
    w = track([(0, 11 * DP), (1.25, 120 * DP)], t, 0.62, 15)
    w = max(w, 11 * DP * dot)
    h = track([(0, 11 * DP), (1.25, 36 * DP)], t, 0.7, 15)
    if dot > 0.01:
        glow = 0.8 * ease_out(span(t, 1.2, 2.6)) * (1 - 0.6 * span(t, 5.6, 6.6))
        island_shape(c, CX, y_center - h / 2, w * (1 if t > 1.25 else dot), h * (1 if t > 1.25 else dot), h / 2, glow=glow, glow_col=0xFFFFFF)
        lens(c, CX, y_center, dot)
    headline(c, t, 2.0, 5.3, [('Pulse 5.0', 'h'), ('Your phone, more alive.', 's')], y=1000, sizes=(150, 50), gap=110)
    headline(c, t, 6.4, 7.7, [('Fourteen new moments.', 'h')], sizes=(80, 44))

# ── Calls ───────────────────────────────────────────────────────────────
def s_call(c, t):
    BG(c, t); PH(c, t)
    w, h, r = card_expand(c, t, 8.0, 11.5, 150)
    island_shape(c, CX, ITOP, w, h, r)
    ca, ea = vis(h)
    l0, l1, r0, r1 = wings(w)
    sec = int((t - 7.0) * 1)
    def cm():
        face(c, l0 + 12 * DP, ICY, 11 * DP)
        text(c, f'0:{sec:02d}', r1, ICY + 6.5 * DP, 16 * DP, 600, 0xFF30D158, 1, 'right')
    compact_layer(c, ca, 1 + (1 - ca) * 0.3, cm)
    lens(c)
    left, right = CX - w / 2 + 24 * DP, CX + w / 2 - 24 * DP
    def ex():
        top = ITOP + 28 * DP
        face(c, left + 26 * DP, top + 26 * DP, 26 * DP)
        text(c, 'Mom', left + 66 * DP, top + 22 * DP, 20 * DP, 700, WHITE, 1, 'left')
        text(c, f'Mobile · 0:{sec:02d}', left + 66 * DP, top + 44 * DP, 14 * DP, 500, GREY, 1, 'left')
        by = top + 92 * DP
        action_btn(c, CX - 100 * DP, by, 22 * DP, 'MIC', 0x33FFFFFF)
        action_btn(c, CX, by, 22 * DP, 'SPEAKER', 0x33FFFFFF)
        action_btn(c, CX + 100 * DP, by, 22 * DP, 'CALL_END', 0xFFFF453A)
    focus(c, ea, ex)
    headline(c, t, 8.3, 11.3, [('Calls, with faces.', 'h'), ('Their photo, the time, every control.', 's')])

# ── Recording ───────────────────────────────────────────────────────────
def s_rec(c, t):
    BG(c, t); PH(c, t)
    w, h, r = shape(t, [(11.5, 196, 36, 18), (11.7, 214, 36, 18), (13.4, 196, 36, 18), (13.55, 232, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    l0, l1, r0, r1 = wings(w)
    saved = t > 13.5
    def cm():
        if not saved:
            rec_dot(c, l0 + 11 * DP, ICY, 6.5 * DP, t)
            s = int((t - 11.7) * 1)
            text(c, f'00:{s:02d}', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
        else:
            th, tw = 26 * DP, 15 * DP
            c.drawRRect(rrect(l0, ICY - th / 2, l0 + tw, ICY + th / 2, 3 * DP), P(0xFF3B4A8F))
            c.drawRRect(rrect(l0 + 2 * DP, ICY - th / 2 + 4 * DP, l0 + tw - 2 * DP, ICY - 2 * DP, 2 * DP), P(0xFF6D28D9))
            text(c, 'Saved', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
    compact_layer(c, span(t, 11.7, 11.9), 1, cm)
    lens(c)
    label(c, t, 'Screen recording' if not saved else 'Recording saved', 11.8, 15.0)
    headline(c, t, 11.8, 14.8, [('Rolling.', 'h'), ('A live REC light and timer.', 's')])

# ── Screenshot ──────────────────────────────────────────────────────────
def s_shot(c, t):
    BG(c, t); PH(c, t)
    if 15.0 < t < 15.4:
        c.drawRect(skia.Rect(0, 0, W, H), P(WHITE, 0.5 * (1 - span(t, 15.0, 15.4))))
    w, h, r = card_expand(c, t, 15.6, 18.5, 120)
    if t < 15.6:
        w, h, r = 196 * DP, CH, 18 * DP
    island_shape(c, CX, ITOP, w, h, r)
    ca, ea = vis(h)
    lens(c)
    left, right = CX - w / 2 + 24 * DP, CX + w / 2 - 24 * DP
    def ex():
        top = ITOP + 26 * DP
        c.drawRRect(rrect(left, top, left + 44 * DP, top + 76 * DP, 7 * DP), P(0xFF1D4ED8))
        c.drawRRect(rrect(left + 4 * DP, top + 6 * DP, left + 40 * DP, top + 30 * DP, 4 * DP), P(0xFF0E7490))
        text(c, 'Screenshot saved', left + 58 * DP, top + 24 * DP, 18 * DP, 700, WHITE, 1, 'left')
        text(c, 'Tap to view', left + 58 * DP, top + 44 * DP, 14 * DP, 500, GREY, 1, 'left')
        by = top + 66 * DP
        for i, (g, lab) in enumerate((('SHARE', 'Share'), ('PEN', 'Edit'))):
            x = left + 58 * DP + i * 96 * DP
            c.drawRRect(rrect(x, by - 14 * DP, x + 86 * DP, by + 14 * DP, 14 * DP), P(0x33FFFFFF))
            glyph(c, g, x + 18 * DP, by, 14 * DP)
            text(c, lab, x + 32 * DP, by + 5 * DP, 13 * DP, 600, WHITE, 1, 'left')
    focus(c, ea, ex)
    headline(c, t, 15.6, 18.3, [('Snap.', 'h'), ('Share or edit, right from the island.', 's')])

# ── Loadshedding ────────────────────────────────────────────────────────
def s_load(c, t):
    BG(c, t); PH(c, t)
    w, h, r = shape(t, [(18.5, 232, 36, 18), (18.7, 214, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    l0, l1, r0, r1 = wings(w)
    left = 14 * 60 - 1 - (t - 18.7) * 60
    def cm():
        x = l0 + 12 * DP
        c.drawCircle(x, ICY, 11 * DP, P(WHITE, 0.16, 2.2 * DP))
        c.drawArc(skia.Rect(x - 11 * DP, ICY - 11 * DP, x + 11 * DP, ICY + 11 * DP), -90, -360 * (left / 3600), False, P(0xFFFF9F0A, 1, 2.2 * DP))
        glyph(c, 'BOLT', x, ICY, 11 * DP, 0xFFFF9F0A)
        text(c, f'{int(left // 60) + 1} min', r1, ICY + 6.5 * DP, 16 * DP, 600, 0xFFFF9F0A, 1, 'right')
    compact_layer(c, span(t, 18.7, 18.9), 1, cm)
    lens(c)
    label(c, t, 'Loadshedding · Stage 4 · 18:00–20:30', 18.9, 22.0)
    headline(c, t, 18.9, 21.8, [('Lights out in 14.', 'h'), ('Loadshedding, counted down.', 's')])

# ── Face unlock ─────────────────────────────────────────────────────────
def s_face(c, t):
    BG(c, t); PH(c, t)
    w, h, r = shape(t, [(22.0, 214, 36, 18), (22.2, 150, 36, 18), (24.6, 120, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    l0, l1, r0, r1 = wings(w)
    u = t - 23.0
    px = l0 + 12 * DP
    size = 18 * DP
    if t > 22.3:
        a = span(t, 22.3, 22.5) * (1 - span(t, 24.0, 24.4))
        open_ = 1 if u > 0.55 else 0
        lockp = skia.Path()
        glyph(c, 'LOCK', px, ICY, size * (1.12 if 0 < u < 0.35 else 1.0), WHITE, a)
        if u > 0:
            scan = clamp(u / 0.45)
            ba = a * (1 - span(u, 0.55, 0.95))
            half = size * (0.75 - 0.1 * scan)
            arm = half * 0.42
            sp = P(WHITE, ba, 1.6 * DP); sp.setStrokeCap(skia.Paint.kRound_Cap)
            for sx in (-1, 1):
                for sy in (-1, 1):
                    x0, y0 = px + sx * half, ICY + sy * half
                    c.drawLine(x0, y0, x0 - sx * arm, y0, sp)
                    c.drawLine(x0, y0, x0, y0 - sy * arm, sp)
            if scan < 1:
                ly = ICY - half + 2 * half * scan
                c.drawLine(px - half * 0.8, ly, px + half * 0.8, ly, P(WHITE, ba * (1 - scan), 1.6 * DP))
        if u > 0.5:
            tick(c, r1 - 10 * DP, ICY, 18 * DP, u - 0.5, WHITE, a)
    label(c, t, 'Face recognised', 23.2, 25.5)
    headline(c, t, 22.4, 25.3, [('Unlock, like Face ID.', 'h'), ('A scan, a tick, and you\'re in.', 's')])

# ── Battery protected ───────────────────────────────────────────────────
def s_shield(c, t):
    BG(c, t); PH(c, t)
    w, h, r = shape(t, [(25.5, 120, 36, 18), (25.7, 190, 36, 18), (26.9, 387, 120, 26), (28.7, 190, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    ca = vis(h)[0]; ea = vis(h + 30 * DP)[1]
    l0, l1, r0, r1 = wings(w)
    def cm():
        shield(c, l0 + 11 * DP, ICY, 19 * DP, t)
        text(c, '80%', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
    compact_layer(c, ca * span(t, 25.75, 26.0), 1, cm)
    left, right = CX - w / 2 + 24 * DP, CX + w / 2 - 24 * DP
    def ex():
        cy = ITOP + h / 2 + 4 * DP
        battery45(c, left + 2 * DP, cy - 15 * DP, 64 * DP, 30 * DP, 0.8, 0.0)
        shield(c, left + 78 * DP, cy - 14 * DP, 16 * DP, t)
        text(c, '80%', left + 96 * DP, cy + 6 * DP, 34 * DP, 700, WHITE, 1, 'left')
        text(c, 'Protected · stops at 80%', left + 96 * DP, cy + 26 * DP, 13 * DP, 500, GREY, 1, 'left')
    focus(c, ea, ex)
    headline(c, t, 25.8, 28.8, [('Protected.', 'h'), ('Shows your battery protection, your way.', 's')], sizes=(110, 40))

# ── Heat ────────────────────────────────────────────────────────────────
def s_heat(c, t):
    BG(c, t); PH(c, t)
    w, h, r = shape(t, [(29.0, 190, 36, 18), (29.2, 214, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    l0, l1, r0, r1 = wings(w)
    temp = 43 - span(t, 30.0, 31.8) * 2
    def cm():
        glow_glyph(c, 'THERMO', l0 + 11 * DP, ICY, 19 * DP, 0xFFFF9F0A, 1, 0.5)
        text(c, f'{int(temp)}°', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
        bl, br_ = CX - w / 2 + 15 * DP, CX + w / 2 - 15 * DP
        glow_bar(c, bl, ITOP + CH - 5.2 * DP, br_, 2.6 * DP, (temp - 35) / 15, 1, 0.12)
    compact_layer(c, span(t, 29.2, 29.4), 1, cm)
    label(c, t, 'Cooling down', 29.3, 32.0)
    headline(c, t, 29.3, 31.8, [('Too hot? You\'ll know.', 'h'), ('Live temperature until it cools.', 's')])

# ── Hotspot ─────────────────────────────────────────────────────────────
def s_hotspot(c, t):
    BG(c, t); PH(c, t)
    w, h, r = shape(t, [(32.0, 214, 36, 18), (32.2, 190, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    l0, l1, r0, r1 = wings(w)
    def cm():
        x = l0 + 11 * DP
        for i in range(2):
            ph = ((t * 0.6) + i * 0.5) % 1
            c.drawCircle(x, ICY, 10 * DP * (0.3 + 0.9 * ph), P(WHITE, (1 - ph) * 0.55, 1.3 * DP))
        glow_glyph(c, 'HOTSPOT', x, ICY, 13 * DP, WHITE, 1, 0.3)
        text(c, 'On', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
    compact_layer(c, span(t, 32.2, 32.4), 1, cm)
    label(c, t, 'Mobile hotspot', 32.3, 35.0)
    headline(c, t, 32.3, 34.8, [('Hotspot, live.', 'h'), ('See when you\'re sharing your connection.', 's')])

# ── Ride mini-map ───────────────────────────────────────────────────────
def s_ride(c, t):
    BG(c, t); PH(c, t)
    w, h, r = card_expand(c, t, 35.0, 38.5, 130)
    island_shape(c, CX, ITOP, w, h, r)
    ca, ea = vis(h)
    lens(c)
    left, right = CX - w / 2 + 24 * DP, CX + w / 2 - 24 * DP
    f = ease_io(span(t, 35.6, 38.0)) * 0.85
    mins = max(1, int(6 - f * 6))
    def ex():
        top = ITOP + 26 * DP
        text(c, 'Thabo is on the way', left, top + 22 * DP, 18 * DP, 700, WHITE, 1, 'left')
        text(c, 'White Polo · CA 123-456', left, top + 44 * DP, 14 * DP, 500, GREY, 1, 'left')
        text(c, f'{mins} min', right, top + 22 * DP, 18 * DP, 700, WHITE, 1, 'right')
        y = top + 86 * DP
        end = right - 13 * DP
        x = lerp(left, end, f)
        dash = skia.Paint(AntiAlias=True, Color=col(0xFFFFFF, 0.25), Style=skia.Paint.kStroke_Style, StrokeWidth=2.4 * DP,
                          PathEffect=skia.DashPathEffect.Make([5 * DP, 5 * DP], 0))
        c.drawLine(x, y, end, y, dash)
        c.drawLine(left, y, x, y, P(WHITE, 1, 2.4 * DP))
        glyph(c, 'PIN', right - 9 * DP, y - 3 * DP, 18 * DP)
        c.drawCircle(x, y, 11 * DP, P(0xFF000000))
        glyph(c, 'CAR', x, y, 17 * DP)
    focus(c, ea, ex)
    headline(c, t, 35.3, 38.3, [('Your ride, on a map.', 'h'), ('Uber, Bolt and deliveries.', 's')])

# ── Live Translate ──────────────────────────────────────────────────────
def s_translate(c, t):
    BG(c, t); PH(c, t)
    w, h, r = shape(t, [(38.5, 196, 36, 18), (38.7, 214, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    l0, l1, r0, r1 = wings(w)
    def cm():
        size = 22 * DP
        turn = (math.sin(t * 1.6) + 1) / 2
        for side in (0, 1):
            k = turn if side == 0 else 1 - turn
            bx = l0 + 2 * DP + side * size * 0.5
            for i in range(3):
                hh = size * (0.16 + 0.42 * k * (0.5 + 0.5 * math.sin(t * 9 + i * 1.7 + side)))
                x = bx + i * size * 0.13
                c.drawRRect(rrect(x, ICY - hh / 2, x + size * 0.07, ICY + hh / 2, size * 0.04), P(WHITE, 0.45 + 0.55 * k))
        text(c, 'Live', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
    compact_layer(c, span(t, 38.7, 38.9), 1, cm)
    label(c, t, 'Live Translate · English ↔ Afrikaans', 38.8, 41.5)
    headline(c, t, 38.8, 41.3, [('Every language, live.', 'h'), ('Galaxy AI calls, in the island.', 's')])

# ── Watch workout summary ───────────────────────────────────────────────
def s_watch(c, t):
    BG(c, t); PH(c, t)
    w, h, r = shape(t, [(41.5, 214, 36, 18), (41.7, 232, 36, 18), (42.9, 387, 140, 26), (44.7, 232, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    ca, ea = vis(h)
    l0, l1, r0, r1 = wings(w)
    def runner(x, y, s, a=1.0):
        glyph(c, 'RUN', x, y, s, WHITE, a)
        for i in range(2):
            lx = x - s * (0.75 + 0.18 * i) - ((t * 3) % 1) * s * 0.2
            c.drawLine(lx, y + s * (0.05 + i * 0.18), lx + s * 0.25, y + s * (0.05 + i * 0.18), P(WHITE, 0.4, 1.4 * DP))
    def cm():
        runner(l0 + 14 * DP, ICY, 20 * DP)
        text(c, '32 min', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
    compact_layer(c, ca * span(t, 41.75, 42.0), 1 + (1 - ca) * 0.3, cm)
    left, right = CX - w / 2 + 24 * DP, CX + w / 2 - 24 * DP
    def ex():
        top = ITOP + 26 * DP
        c.drawRRect(rrect(left, top, left + 52 * DP, top + 52 * DP, 14 * DP), P(0xFF1C1C1E))
        runner(left + 30 * DP, top + 26 * DP, 28 * DP)
        text(c, 'Run done', left + 66 * DP, top + 22 * DP, 20 * DP, 700, WHITE, 1, 'left')
        text(c, 'From your Galaxy Watch', left + 66 * DP, top + 44 * DP, 14 * DP, 500, GREY, 1, 'left')
        stats = [('32', 'min'), ('4.1', 'km'), ('148', 'avg bpm'), ('312', 'kcal')]
        cw = (right - left) / 4
        for i, (v, u) in enumerate(stats):
            x = left + cw * i + cw / 2
            text(c, v, x, top + 92 * DP, 22 * DP, 700, WHITE, 1)
            text(c, u, x, top + 110 * DP, 12 * DP, 500, GREY, 1)
        beat = (t % 0.405) / 0.405
        glyph(c, 'HEART', left + cw * 2 + cw / 2 - 34 * DP, top + 85 * DP, 12 * DP, 0xFFFF375F, scale=1 + 0.18 * math.exp(-beat * 9))
    focus(c, ea, ex)
    headline(c, t, 41.8, 44.8, [('Your watch workout,', 'h'), ('right on your phone.', 'h')], sizes=(70, 70))

# ── How to: Health Connect ──────────────────────────────────────────────
def toggle(c, x, y, on, a=1.0):
    k = clamp(on)
    c.drawRRect(rrect(x - 26, y - 16, x + 26, y + 16, 16), P(mixc(0x48484A, 0x34C759, k) | 0xFF000000, a))
    c.drawCircle(lerp(x - 10, x + 10, k), y, 12.5, P(WHITE, a))

def s_howto(c, t):
    background(c, 0x34D399, 0.35, cy=900)
    lt = t - 45.0
    out = 1 - span(t, 50.6, 51.0)
    text(c, 'Set up watch workouts', CX, 220 + (1 - ease_out(span(lt, 0, 0.5))) * 30, 70, 700, 0xFFF5F5F7, ease_out(span(lt, 0, 0.5)) * out)
    steps = [
        (0.4, '1', 'Samsung Health', 'Settings  ›  Health Connect'),
        (1.9, '2', 'Pulse  ›  Activities', 'Connect Health Connect'),
        (3.4, '3', 'Work out on your watch', 'The summary pops up after it syncs'),
    ]
    for i, (st, n, a_txt, b_txt) in enumerate(steps):
        a = ease_out(span(lt, st, st + 0.45)) * out
        if a <= 0.01: continue
        y = 330 + i * 300
        l, r_ = 90, W - 90
        c.drawRRect(rrect(l, y, r_, y + 270, 46), P(0xFF1C1C1E, a))
        c.drawCircle(l + 80, y + 85, 42, P(WHITE, a))
        text(c, n, l + 80, y + 101, 46, 700, 0xFF000000, a)
        text(c, a_txt, l + 150, y + 78, 44, 700, WHITE, a, 'left')
        text(c, b_txt, l + 150, y + 132, 34, 500, GREY, a, 'left')
        if i == 0:
            text(c, 'Share data with Health Connect', l + 60, y + 215, 32, 500, WHITE, a, 'left')
            toggle(c, r_ - 80, y + 204, ease_io(span(lt, st + 0.7, st + 1.0)), a)
        elif i == 1:
            k = ease_io(span(lt, st + 0.7, st + 1.0))
            bw = 430
            bx = l + 60
            fill_c = mixc(0xFFFFFF, 0x2C2C2E, k) | 0xFF000000
            c.drawRRect(rrect(bx, y + 175, bx + bw, y + 245, 35), P(fill_c, a))
            text(c, 'Connected ✓' if k > 0.5 else 'Connect Health Connect', bx + bw / 2, y + 222, 30, 700,
                 WHITE if k > 0.5 else 0xFF000000, a)
            fa = span(lt, st + 0.4, st + 0.6) * (1 - span(lt, st + 1.0, st + 1.2))
            finger(c, bx + bw * 0.7, y + 210, fa)
        else:
            glyph(c, 'WATCH', l + 100, y + 210, 56, WHITE, a)
            text(c, 'Run done · 32 min · avg 148 bpm', l + 150, y + 222, 30, 600, WHITE, a, 'left')

# ── Customise ───────────────────────────────────────────────────────────
def s_custom(c, t):
    BG(c, t); PH(c, t)
    w, h, r = shape(t, [(51.0, 190, 36, 18), (51.2, 214, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    l0, l1, r0, r1 = wings(w)
    opts = ['Glowing bolt', 'Battery', 'Ring']
    i = 0 if t < 52.0 else (1 if t < 52.9 else 2)
    def cm():
        x = l0 + 12 * DP
        if i == 0:
            glow_glyph(c, 'BOLT', x, ICY, 19 * DP, WHITE, 1, 0.6)
        elif i == 1:
            battery45(c, x - 12 * DP, ICY - 6 * DP, 22 * DP, 12 * DP, 0.64, t)
        else:
            glow_ring(c, x, ICY, 10 * DP, 0.64, 1, 2.2 * DP)
            glyph(c, 'BOLT', x, ICY, 10 * DP)
        text(c, '64%', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
    compact_layer(c, span(t, 51.2, 51.4), 1, cm)
    y = 880
    xs = [CX - 290, CX - 20, CX + 220]
    a = span(t, 51.3, 51.6) * (1 - span(t, 53.7, 54.0))
    for k, (o, x) in enumerate(zip(opts, xs)):
        tw = twidth(o, 34, 600) + 56
        on = k == i
        c.drawRRect(rrect(x - tw / 2, y - 40, x + tw / 2, y + 30, 35), P(WHITE if on else 0x33FFFFFF, a))
        text(c, o, x, y + 6, 34, 600, 0xFF000000 if on else WHITE, a)
    headline(c, t, 51.3, 53.8, [('Make it yours.', 'h'), ('Pick a look for every activity.', 's')])

# ── Recap ───────────────────────────────────────────────────────────────
RECAP = ['Calls with photos', 'REC light & timer', 'Screenshot Share / Edit', 'Loadshedding countdown',
         'Face-scan unlock', 'Battery protection shield', 'Full by 06:30', 'Heat warning',
         'Hotspot', 'Ride mini-map', 'Flight boarding countdown', 'Live Translate',
         'Galaxy Watch workouts', 'Customise every activity', 'Update notifications']

def s_recap(c, t):
    lt = t - 54.0
    background(c, 0xFFFFFF, 0.22 + 0.06 * math.sin(t * 1.4), cy=900)
    out = 1 - span(t, 57.45, 57.95)
    ha = ease_out(span(lt, 0.0, 0.5)) * out
    text(c, 'New in 5.0', CX, 230 + (1 - ha) * 30, 100, 700, 0xFFF5F5F7, ha)
    for i, s in enumerate(RECAP):
        row, cl = i // 2, i % 2
        x = 40 + cl * 470
        y = 370 + row * 100
        a = ease_out(span(lt, 0.3 + i * 0.2, 0.6 + i * 0.2)) * out
        if a <= 0.01: continue
        dy = (1 - a) * 24
        tick(c, x + 22, y - 12 + dy, 38, lt - (0.3 + i * 0.2), WHITE, a)
        text(c, s, x + 56, y + dy, 29, 600, WHITE, a, 'left')

# ── End ─────────────────────────────────────────────────────────────────
def s_end(c, t):
    lt = t - 58.0
    background(c, 0x34D399, 0.85 * ease_out(span(lt, 0, 0.6)) * (0.85 + 0.15 * math.sin(lt * 2.2)), cy=760)
    flash = math.exp(-lt * 5) * 0.25
    if flash > 0.01: c.drawRect(skia.Rect(0, 0, W, H), P(WHITE, flash))
    k = spring(lt - 0.05, 0.62, 12)
    if k > 0:
        img = logo_image(); s = 430 * k
        c.save(); c.translate(CX, 560); c.scale(s / 520, s / 520)
        pp = skia.Paint(AntiAlias=True); pp.setAlphaf(clamp(lt / 0.25))
        c.drawImageRect(img, skia.Rect(-260, -260, 260, 260), skia.SamplingOptions(skia.FilterMode.kLinear), pp)
        c.restore()
    out = 1 - span(t, 63.0, 63.8)
    headline(c, t, 58.5, 99, [('Pulse 5.0', 'h')], y=960, sizes=(150, 50))
    for i, (s, size, w, colr, y) in enumerate((('You\'ll get an update notification.', 40, 500, 0xFF86868B, 1040),
                                               ('Free on GitHub', 48, 700, 0xFFF5F5F7, 1140),
                                               ('github.com/rikusday-arch/Pulse-', 36, 500, 0xFF86868B, 1200))):
        a = ease_out(span(t, 59.2 + i * 0.25, 59.9 + i * 0.25)) * out
        text(c, s, CX, y + (1 - a) * 30, size, w, colr, a)
    if out < 1: c.drawRect(skia.Rect(0, 0, W, H), P(0xFF000000, 1 - out))

SCENES = [
    (0.0, 8.0, s_intro), (8.0, 11.5, s_call), (11.5, 15.0, s_rec), (15.0, 18.5, s_shot), (18.5, 22.0, s_load),
    (22.0, 25.5, s_face), (25.5, 29.0, s_shield), (29.0, 32.0, s_heat), (32.0, 35.0, s_hotspot),
    (35.0, 38.5, s_ride), (38.5, 41.5, s_translate), (41.5, 45.0, s_watch), (45.0, 51.0, s_howto),
    (51.0, 54.0, s_custom), (54.0, 58.0, s_recap), (58.0, 64.0, s_end),
]

def frame(c, t):
    for a, b, f in SCENES:
        if a <= t < b:
            f(c, t); return
    SCENES[-1][2](c, t)
