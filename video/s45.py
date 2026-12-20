"""Pulse 4.5 launch film: what's new. Every scene is f(canvas, t) with t in global seconds."""
import math
import skia
from engine import *

DP = U
WHITE = 0xFFFFFFFF
GREY = 0xFF8E8E93

PALETTE = [  # (start, glow colour, glow strength, wallpaper A, wallpaper B)
    (8.0, 0x7C8CFF, 0.45, 0x3B4A8F, 0x6D28D9), (12.5, 0xFF4F9A, 0.5, 0xE0457B, 0x5B2A86),
    (16.5, 0xFF7A59, 0.45, 0xC2410C, 0x7C2D12), (20.0, 0x5AA9FF, 0.5, 0x1D4ED8, 0x0E7490),
    (24.0, 0xFFFFFF, 0.3, 0x334155, 0x1E3A8A), (28.5, 0x38BDF8, 0.45, 0x0E7490, 0x1E3A8A),
    (32.5, 0xFB923C, 0.45, 0xC2410C, 0x9D174D), (36.5, 0xA78BFA, 0.5, 0x4C1D95, 0x1E3A8A),
    (40.0, 0xFF4F9A, 0.5, 0xE0457B, 0x5B2A86), (43.5, 0x8A5CFF, 0.5, 0x6D28D9, 0x0E7490),
    (47.0, 0x34D399, 0.4, 0x065F46, 0x1E3A8A), (51.0, 0xFFFFFF, 0.25, 0x1E293B, 0x312E81),
]

def mixc(a, b, k):
    return sum(int(lerp((a >> s) & 255, (b >> s) & 255, k)) << s for s in (16, 8, 0))

def pal(t):
    cur = PALETTE[0]; idx = 0
    for i, p in enumerate(PALETTE):
        if t >= p[0]: cur = p; idx = i
    nxt = PALETTE[min(idx + 1, len(PALETTE) - 1)] if t >= PALETTE[0][0] else PALETTE[0]
    k = ease_io(span(t, nxt[0] - 0.6, nxt[0])) if nxt is not cur else 0
    return (mixc(cur[1], nxt[1], k), lerp(cur[2], nxt[2], k), mixc(cur[3], nxt[3], k), mixc(cur[4], nxt[4], k))

def BG(c, t):
    g, s, _, _ = pal(t); background(c, g, s)

def PH(c, t, **kw):
    _, _, a, b = pal(t); phone(c, t, wall=(a, b), **kw)

def shape(t, keys, z=0.78):
    w = track([(k[0], k[1] * DP) for k in keys], t, z)
    h = track([(k[0], k[2] * DP) for k in keys], t, z)
    r = track([(k[0], k[3] * DP) for k in keys], t, max(z, 0.85))
    return w, h, r

def vis(h):
    ca = clamp(1 - (h - CH) / (14 * DP))
    ea = clamp((h - CH - 50 * DP) / (40 * DP))
    return ca, ea

def focus(c, a, draw, bounds=None, top=ITOP):
    if a <= 0.01: return
    s = 0.94 + 0.06 * a
    def inner():
        c.save(); c.translate(CX, top); c.scale(s, s); c.translate(-CX, -top)
        c.saveLayerAlpha(None, int(255 * a)); draw(); c.restore()
        c.restore()
    blurred(c, (1 - a) * 14, inner, bounds)

def compact_layer(c, a, z, draw):
    if a <= 0.01: return
    c.save(); c.translate(CX, ICY); c.scale(z, z); c.translate(-CX, -ICY)
    c.saveLayerAlpha(None, int(255 * a)); draw(); c.restore()
    c.restore()

def wings(w):
    gap = LENS + 5 * DP
    l0, l1 = CX - w / 2 + 14 * DP, CX - gap
    r0, r1 = CX + gap, CX + w / 2 - 14 * DP
    return l0, l1, r0, r1

def glow_glyph(c, name, x, y, size, color=WHITE, alpha=1.0, glow=0.6, rot=0.0, scale=1.0):
    """Glyph with a soft light halo (Pulse 4.5's white-glow look)."""
    def halo():
        glyph(c, name, x, y, size * 1.04, color, alpha * glow, rot, scale)
    b = skia.Rect(x - size * 1.6, y - size * 1.6, x + size * 1.6, y + size * 1.6)
    blurred(c, 9, halo, b)
    glyph(c, name, x, y, size, color, alpha, rot, scale)

def glow_bar(c, l, cy, r, h, f, alpha=1.0, track_a=0.16):
    """White progress with a soft glow underneath."""
    c.drawRRect(rrect(l, cy - h / 2, r, cy + h / 2, h / 2), P(WHITE, alpha * track_a))
    if f <= 0.001: return
    x = lerp(l, r, clamp(f))
    gp = skia.Paint(AntiAlias=True, Color=col(0xFFFFFF, 0.55 * alpha), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 7))
    c.drawRRect(rrect(l, cy - h / 2, max(x, l + h), cy + h / 2, h / 2), gp)
    c.drawRRect(rrect(l, cy - h / 2, max(x, l + h), cy + h / 2, h / 2), P(WHITE, alpha))

def glow_ring(c, x, y, r, f, alpha=1.0, width=2.4 * U):
    c.drawCircle(x, y, r, P(WHITE, alpha * 0.16, width))
    if f <= 0.001: return
    gp = skia.Paint(AntiAlias=True, Color=col(0xFFFFFF, 0.6 * alpha), Style=skia.Paint.kStroke_Style, StrokeWidth=width * 1.6,
                    StrokeCap=skia.Paint.kRound_Cap, MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 6))
    c.drawArc(skia.Rect(x - r, y - r, x + r, y + r), -90, 360 * clamp(f), False, gp)
    c.drawArc(skia.Rect(x - r, y - r, x + r, y + r), -90, 360 * clamp(f), False, P(WHITE, alpha, width))

def finger(c, x, y, a):
    """Touch indicator: a soft translucent fingertip."""
    if a <= 0.01: return
    c.drawCircle(x, y, 44, P(WHITE, 0.22 * a))
    c.drawCircle(x, y, 44, P(WHITE, 0.55 * a, 3))

def stylus(c, tip_x, tip_y, a, ang=-128):
    """An S Pen seen from above: tip at (tip_x, tip_y), body running off to the bottom-right."""
    if a <= 0.01: return
    c.save(); c.translate(tip_x, tip_y); c.rotate(ang + 90)
    L, Wd = 760, 34
    # soft hover shadow
    sp = skia.Paint(AntiAlias=True, Color=col(0x000000, 0.45 * a), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 18))
    c.drawRRect(rrect(-Wd / 2 + 14, 70, Wd / 2 + 14, L, Wd / 2), sp)
    tip = skia.Path(); tip.moveTo(0, 0); tip.lineTo(-Wd * 0.18, 34); tip.lineTo(Wd * 0.18, 34); tip.close()
    c.drawPath(tip, P(0xFF3A3A40, a))
    cone = skia.Path(); cone.moveTo(-Wd * 0.18, 34); cone.lineTo(-Wd / 2, 96); cone.lineTo(Wd / 2, 96); cone.lineTo(Wd * 0.18, 34); cone.close()
    g = skia.GradientShader.MakeLinear([(-Wd / 2, 0), (Wd / 2, 0)], [0xFF2A2C33, 0xFF6B6F7A, 0xFF1C1D22], [0, 0.45, 1])
    pp = skia.Paint(AntiAlias=True, Shader=g); pp.setAlphaf(a)
    c.drawPath(cone, pp)
    c.drawRRect(rrect(-Wd / 2, 92, Wd / 2, L, Wd * 0.3), pp)
    c.drawRRect(rrect(-Wd * 0.22, 210, Wd * 0.22, 290, 6), P(0xFF111216, a))   # button
    c.restore()

def marquee(c, s, x, y, maxw, size, w, color, t0, t, alpha=1.0, bg=0xFF000000):
    """Long text that waits, then glides sideways, with soft faded edges (iOS-style)."""
    tw = twidth(s, size, w)
    if tw <= maxw:
        text(c, s, x, y, size, w, color, alpha, 'left'); return
    gap = 60
    loop = tw + gap
    speed = 120.0
    lt = max(0.0, t - t0)
    cyc = 1.4 + loop / speed
    ph = lt % cyc
    off = 0 if ph < 1.4 else (ph - 1.4) * speed
    c.save(); c.clipRect(skia.Rect(x, y - size * 1.2, x + maxw, y + size * 0.5))
    text(c, s, x - off, y, size, w, color, alpha, 'left')
    if off > 0: text(c, s, x - off + loop, y, size, w, color, alpha, 'left')
    fade = 40
    for (a0, a1, b0) in ((x + maxw - fade, x + maxw, False), (x, x + fade, True)):
        if b0 and off <= 0: continue
        cols = [col(bg & 0xFFFFFF, 0.0), col(bg & 0xFFFFFF, 1.0)] if not b0 else [col(bg & 0xFFFFFF, 1.0), col(bg & 0xFFFFFF, 0.0)]
        g = skia.GradientShader.MakeLinear([(a0, 0), (a1, 0)], cols, None)
        c.drawRect(skia.Rect(a0, y - size * 1.2, a1, y + size * 0.5), skia.Paint(Shader=g))
    c.restore()

def statusbar_s(c, t, mute=0.0, y=None):
    """One UI-style status bar: clock left; optional silent icon, 5G, signal, battery % right."""
    y = ICY + 13 if y is None else y
    text(c, '2:30', 110, y, 38, 600, WHITE, 1.0, 'left')
    text(c, '44%', 1006, y, 34, 600, WHITE, 1.0, 'right')
    bx = 880
    for i in range(4):
        h = 9 + i * 6
        c.drawRRect(rrect(bx + i * 10, y - h, bx + i * 10 + 6, y, 2), P(WHITE))
    text(c, '5G', 852, y - 2, 26, 700, WHITE, 1.0, 'center')
    if mute > 0.01:
        sc = 0.6 + 0.4 * spring(mute, 0.55, 14)
        glyph(c, 'BELL_OFF', 806, y - 13, 34, WHITE, clamp(mute * 1.4), scale=sc)

# ════════════════════════════════════════════════════════════════════════
# 0 · Intro
# ════════════════════════════════════════════════════════════════════════
def s_intro(c, t):
    background(c, 0x7C8CFF, span(t, 1.0, 3.0) * 0.6 * (1 - span(t, 5.4, 6.4) * 0.3), cy=900)
    rise = ease_io(span(t, 5.9, 7.6))
    y_center = lerp(900, ICY, rise)
    phone(c, t, top=lerp(H + 40, PHONE_TOP, rise), alpha=span(t, 5.9, 6.6), wall=(0x3B4A8F, 0x6D28D9), statusbar=False)
    dot = ease_out(span(t, 0.35, 1.0))
    w = track([(0, 11 * DP), (1.25, 120 * DP)], t, 0.62, 15)
    w = max(w, 11 * DP * dot)
    h = track([(0, 11 * DP), (1.25, 36 * DP)], t, 0.7, 15)
    if dot > 0.01:
        glow = 0.8 * ease_out(span(t, 1.2, 2.6)) * (1 - 0.6 * span(t, 5.6, 6.6))
        island_shape(c, CX, y_center - h / 2, w * (1 if t > 1.25 else dot), h * (1 if t > 1.25 else dot), h / 2, glow=glow, glow_col=0xFFFFFF)
        lens(c, CX, y_center, dot)
    headline(c, t, 2.0, 5.3, [('Pulse 4.5', 'h'), ('The biggest update yet.', 's')], y=1180, sizes=(170, 54), gap=120)
    headline(c, t, 6.4, 7.7, [('Smarter. Smoother. Brighter.', 'h')], sizes=(80, 44))

# ════════════════════════════════════════════════════════════════════════
# 1 · Fits your status bar (fills the free room, makes space for new icons)
# ════════════════════════════════════════════════════════════════════════
def s_room(c, t):
    BG(c, t)
    PH(c, t, statusbar=False)
    mute = span(t, 9.9, 10.15) * (1 - span(t, 11.55, 11.8))
    statusbar_s(c, t, mute)
    br = 38
    # right-hand limit = first status icon minus a margin; the group fills up to it.
    wide = 2 * (816 - CX - 15 - 2 * br)
    narrow = 2 * (768 - CX - 15 - 2 * br)
    w = track([(8.0, 190), (8.35, wide), (10.05, narrow), (11.7, wide)], t, 0.72, 14)
    h = CH
    island_shape(c, CX, ITOP, w, h, h / 2)
    spread = ease_out(span(t, 8.1, 8.5))
    off = w / 2 + 15 + br
    for side in (-1, 1):
        bx = CX + side * off
        rr = br * spread
        if rr > 1:
            island_shape(c, bx, ICY - rr, rr * 2, rr * 2, rr)
    if spread > 0.05:
        album_art(c, CX - off, ICY, br * 1.25 * spread, br * 0.62)
        glyph(c, 'TIMER', CX + off, ICY, br * 0.95 * spread, 0xFFCFCFD4)
    l0, l1, r0, r1 = wings(w)
    def cm():
        x = l0 + 12 * DP
        glow_ring(c, x, ICY, 11 * DP, 0.72, 1, 2.2 * DP)
        glyph(c, 'TIMER', x, ICY, 12 * DP)
        sec = int(796 - (t - 8))
        text(c, f'{sec // 60}:{sec % 60:02d}', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
    compact_layer(c, span(t, 8.2, 8.45), 1, cm)
    lens(c)
    lab = 'Silent on: it makes room' if 9.9 < t < 11.7 else 'Fills every free pixel'
    la = span(t, 8.6, 8.9) * (1 - span(t, 12.1, 12.4))
    text(c, lab, CX, ITOP + CH + 70, 38, 600, WHITE, 0.85 * la)
    headline(c, t, 8.5, 12.2, [('Made to fit.', 'h'), ('Never touches your clock or icons.', 's')])

# ════════════════════════════════════════════════════════════════════════
# 2 · Pull to peek + the new staged motion
# ════════════════════════════════════════════════════════════════════════
def s_peek(c, t):
    BG(c, t)
    PH(c, t)
    # Opening: width leads, height follows. Closing: height folds first, then width slims.
    wk = [(12.5, 196), (13.15, 387), (14.62, 196), (15.35, 387), (16.05, 196)]
    hk = [(12.5, 36), (13.22, 214), (14.5, 36), (15.42, 214), (15.95, 36)]
    w = track([(k[0], k[1] * DP) for k in wk], t, 0.74, 17)
    h = track([(k[0], k[1] * DP) for k in hk], t, 0.8, 16)
    pull = 0
    if 12.8 < t < 13.25:
        pull = math.sin(span(t, 12.8, 13.25) * math.pi * 0.5) * 18 * DP * (1 - span(t, 13.15, 13.3))
    h += pull * 0.6
    r = min(26 * DP if h > 60 * DP else h / 2, h / 2)
    island_shape(c, CX, ITOP, w, h, r)
    ca, ea = vis(h)
    l0, l1, r0, r1 = wings(w)
    def cm():
        album_art(c, l0 + 13 * DP, ICY, 24 * DP, 6 * DP)
        wave(c, r1 - 24 * DP, ICY, 24 * DP, 17 * DP, t)
    compact_layer(c, ca, 1 + (1 - ca) * 0.3, cm)
    lens(c)
    left, right = CX - w / 2 + 22 * DP, CX + w / 2 - 22 * DP
    def ex():
        top = ITOP + 26 * DP
        album_art(c, left + 32 * DP, top + 32 * DP, 64 * DP, 14 * DP)
        tx = left + 80 * DP
        text(c, 'Golden Hour', tx, top + 28 * DP, 18 * DP, 600, WHITE, 1, 'left')
        text(c, 'Nova Rae', tx, top + 50 * DP, 15 * DP, 500, GREY, 1, 'left')
        wave(c, right - 30 * DP, top + 32 * DP, 30 * DP, 26 * DP, t)
        sy = top + 88 * DP
        glow_bar(c, left, sy, right, 5 * DP, 0.41 + (t - 12.5) * 0.01)
        cy = sy + 50 * DP
        glyph(c, 'PREV', CX - 88 * DP, cy, 32 * DP)
        glyph(c, 'PAUSE', CX, cy, 40 * DP)
        glyph(c, 'NEXT', CX + 88 * DP, cy, 32 * DP)
    focus(c, ea, ex)
    # finger: press, pull down a little, hold, lift
    fa = span(t, 12.6, 12.8) * (1 - span(t, 14.35, 14.55))
    fy = ICY + 30 + 60 * ease_out(span(t, 12.8, 13.2))
    finger(c, CX + 170, fy, fa)
    lab = 'Pull down: peek' if t < 14.4 else ('Let go: gone' if t < 15.1 else 'Widens, then drops. Folds, then slims.')
    la = span(t, 12.9, 13.1) * (1 - span(t, 16.1, 16.4))
    text(c, lab, CX, 1200, 40, 600, WHITE, 0.85 * la)
    headline(c, t, 12.7, 16.2, [('Pull to peek.', 'h'), ('Smoother opening and closing.', 's')])

# ════════════════════════════════════════════════════════════════════════
# 3 · Long titles glide (marquee) and text stays readable
# ════════════════════════════════════════════════════════════════════════
def s_marquee(c, t):
    BG(c, t)
    PH(c, t)
    w, h, r = shape(t, [(16.5, 196, 36, 18), (16.7, 387, 214, 26), (19.7, 196, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    ca, ea = vis(h)
    lens(c)
    left, right = CX - w / 2 + 22 * DP, CX + w / 2 - 22 * DP
    def ex():
        top = ITOP + 26 * DP
        album_art(c, left + 32 * DP, top + 32 * DP, 64 * DP, 14 * DP)
        tx = left + 80 * DP
        maxw = right - 46 * DP - tx
        marquee(c, 'Thank You (Not So Bad) · Extended Club Mix', tx, top + 28 * DP, maxw, 18 * DP, 600, WHITE, 17.2, t)
        marquee(c, 'Dimitri Vegas & Like Mike, Tiësto, Dido, W&W', tx, top + 50 * DP, maxw, 15 * DP, 500, GREY, 17.6, t)
        wave(c, right - 30 * DP, top + 32 * DP, 30 * DP, 26 * DP, t)
        sy = top + 88 * DP
        glow_bar(c, left, sy, right, 5 * DP, 0.55 + (t - 16.5) * 0.01)
        cy = sy + 50 * DP
        glyph(c, 'PREV', CX - 88 * DP, cy, 32 * DP)
        glyph(c, 'PAUSE', CX, cy, 40 * DP)
        glyph(c, 'NEXT', CX + 88 * DP, cy, 32 * DP)
    focus(c, ea, ex)
    headline(c, t, 16.8, 19.8, [('Every word.', 'h'), ('Long titles glide by, like on iPhone.', 's')])

# ════════════════════════════════════════════════════════════════════════
# 4 · Quick Share & AirDrop, in glowing white
# ════════════════════════════════════════════════════════════════════════
def s_share(c, t):
    BG(c, t)
    PH(c, t)
    w, h, r = shape(t, [(20.0, 196, 36, 18), (20.2, 214, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    l0, l1, r0, r1 = wings(w)
    f = ease_io(span(t, 20.5, 22.9))
    done = t > 22.95
    def cm():
        x = l0 + 12 * DP
        c.drawCircle(x, ICY, 12 * DP, P(0xFF2C2C2E))
        glyph(c, 'SHARE', x, ICY, 13 * DP)
        if done:
            tick(c, r1 - 11 * DP, ICY, 20 * DP, t - 22.95, WHITE)
        else:
            glow_ring(c, r1 - 11 * DP, ICY, 9 * DP, f, 1, 2.4 * DP)
        bl, br_ = CX - w / 2 + 15 * DP, CX + w / 2 - 15 * DP
        glow_bar(c, bl, ITOP + CH - 5.2 * DP, br_, 2.6 * DP, f, 1, 0.12)
    compact_layer(c, span(t, 20.15, 20.4), 1, cm)
    lab = 'Sending to iPhone · AirDrop' if t < 22.0 else ('Sending to Galaxy Tab' if t < 22.95 else 'Sent')
    text(c, lab, CX, ITOP + CH + 70, 38, 600, WHITE, 0.85 * span(t, 20.4, 20.7) * (1 - span(t, 23.6, 23.9)))
    headline(c, t, 20.3, 23.8, [('Quick Share, live.', 'h'), ('Galaxy or AirDrop, in glowing white.', 's')])

# ════════════════════════════════════════════════════════════════════════
# 5 · Charging, reimagined (wired → wireless)
# ════════════════════════════════════════════════════════════════════════
def battery45(c, l, top, bw, bh, level, t, alpha=1.0):
    rad = bh * 0.32; line = max(1.0 * DP, bh * 0.05)
    c.drawRRect(rrect(l + line / 2, top + line / 2, l + bw - line / 2, top + bh - line / 2, rad), P(WHITE, 0.38 * alpha, line))
    nub = max(1.5 * DP, bw * 0.04)
    c.drawRRect(rrect(l + bw + line * 0.8, top + bh * 0.35, l + bw + line * 0.8 + nub, top + bh * 0.65, nub), P(WHITE, 0.38 * alpha))
    inset = line + max(1.3 * DP, bh * 0.075)
    fl, ft, fb = l + inset, top + inset, top + bh - inset
    fr = fl + (l + bw - inset - fl) * level
    ir = max(rad - inset * 0.6, 1.5 * DP)
    gp = skia.Paint(AntiAlias=True, Color=col(0xFFFFFF, (0.42 + 0.12 * math.sin(t * 2.2)) * alpha), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 12))
    c.drawRRect(rrect(fl, ft, fr, fb, ir), gp)
    c.drawRRect(rrect(fl, ft, fr, fb, ir), P(WHITE, alpha))
    ph = (t % 2.8) / 2.8
    band = max(12 * DP, (fr - fl) * 0.5)
    sx = fl - band + (fr - fl + 2 * band) * ease_io(ph)
    c.save(); c.clipRect(skia.Rect(fl, ft, fr, fb))
    sg = skia.GradientShader.MakeLinear([(sx - band / 2, 0), (sx + band / 2, 0)], [0x00000000, 0x22000000, 0x00000000], None)
    c.drawRect(skia.Rect(sx - band / 2, ft, sx + band / 2, fb), skia.Paint(Shader=sg))
    c.restore()

def s_charge(c, t):
    BG(c, t)
    PH(c, t)
    w, h, r = shape(t, [(24.0, 214, 36, 18), (24.2, 190, 36, 18), (25.0, 387, 120, 26), (28.1, 190, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r, glow=0.3 * clamp((h - CH) / (60 * DP)), glow_col=0xFFFFFF)
    lens(c)
    ca = vis(h)[0]
    ea = vis(h + 30 * DP)[1]
    left, right = CX - w / 2 + 24 * DP, CX + w / 2 - 24 * DP
    wl = ease_io(span(t, 26.6, 27.1))
    lvl = 0.64 + (t - 24.0) * 0.004
    breathe = 0.5 + 0.5 * math.sin(t * 2.2)
    def ex():
        cy = ITOP + h / 2 + 4 * DP
        a1 = 1 - wl
        if a1 > 0.01:
            battery45(c, left + 2 * DP, cy - 18 * DP, 84 * DP, 36 * DP, lvl, t, a1)
        if wl > 0.01:
            gx = left + 30 * DP
            ph = (t * 0.35) % 1.0
            c.drawCircle(gx, cy, 26 * DP + ph * 20 * DP, P(WHITE, (1 - ph) * 0.3 * wl, 1.1 * DP))
            glow_ring(c, gx, cy, 24 * DP, lvl, wl, 4 * DP)
            glow_glyph(c, 'BOLT', gx, cy, 20 * DP, WHITE, wl, 0.4 + 0.3 * breathe)
        tx = left + lerp(106, 80, wl) * DP
        text(c, f'{int(lvl * 100)}%', tx, cy + 10 * DP, 34 * DP, 700, WHITE, 1, 'left')
        sub = 'Wired · Full in 38 min' if wl < 0.5 else 'Wireless · Full in 52 min'
        text(c, sub, tx, cy + 30 * DP, 13 * DP, 500, GREY, 1, 'left')
    focus(c, ea, ex)
    l0, l1, r0, r1 = wings(w)
    def cm():
        glow_glyph(c, 'BOLT', l0 + 11 * DP, ICY, 19 * DP, WHITE, 1, 0.45 + 0.35 * breathe, scale=1 + 0.03 * breathe)
        text(c, f'{int(lvl * 100)}%', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
    compact_layer(c, ca * span(t, 24.25, 24.5) if t < 25.5 else ca * span(t, 28.2, 28.4), 1, cm)
    headline(c, t, 24.3, 28.2, [('Charging, reimagined.', 'h'), ('Clean, white and glowing.', 's')])

# ════════════════════════════════════════════════════════════════════════
# 6 · Washers & home appliances (SmartThings)
# ════════════════════════════════════════════════════════════════════════
def drum(c, x, y, s, t, a=1.0):
    """Washer front: door ring with water sloshing and a spinning tumble."""
    c.drawRRect(rrect(x - s * 0.5, y - s * 0.5, x + s * 0.5, y + s * 0.5, s * 0.18), P(WHITE, a * 0.9, 1.4 * DP))
    c.drawCircle(x - s * 0.3, y - s * 0.36, s * 0.04, P(WHITE, a))
    rr = s * 0.28
    cy = y + s * 0.07
    c.drawCircle(x, cy, rr, P(WHITE, a, 1.4 * DP))
    c.save()
    pth = skia.Path(); pth.addCircle(x, cy, rr - 1.6 * DP); c.clipPath(pth, skia.ClipOp.kIntersect, True)
    wv = skia.Path(); wv.moveTo(x - rr, cy + rr)
    for i in range(13):
        u = i / 12
        wv.lineTo(x - rr + u * 2 * rr, cy + math.sin(u * 7 + t * 6) * rr * 0.12)
    wv.lineTo(x + rr, cy + rr); wv.close()
    c.drawPath(wv, P(WHITE, a * 0.55))
    an = t * 7
    c.drawCircle(x + math.cos(an) * rr * 0.45, cy + math.sin(an) * rr * 0.45, rr * 0.16, P(WHITE, a))
    c.restore()

def s_washer(c, t):
    BG(c, t)
    PH(c, t)
    w, h, r = shape(t, [(28.5, 190, 36, 18), (28.7, 232, 36, 18), (29.6, 387, 136, 26), (32.1, 232, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    ca, ea = vis(h)
    l0, l1, r0, r1 = wings(w)
    mins = 83 - int(max(0, t - 28.7) * 0.4)
    def cm():
        drum(c, l0 + 12 * DP, ICY, 21 * DP, t)
        text(c, f'1h {mins - 60}m', r1, ICY + 6 * DP, 15 * DP, 600, WHITE, 1, 'right')
    compact_layer(c, ca * span(t, 28.75, 29.0), 1 + (1 - ca) * 0.3, cm)
    left, right = CX - w / 2 + 24 * DP, CX + w / 2 - 24 * DP
    def ex():
        top = ITOP + 28 * DP
        c.drawRRect(rrect(left, top, left + 58 * DP, top + 58 * DP, 15 * DP), P(0xFF1C1C1E))
        drum(c, left + 29 * DP, top + 29 * DP, 36 * DP, t)
        tx = left + 72 * DP
        text(c, 'Washer', tx, top + 24 * DP, 20 * DP, 700, WHITE, 1, 'left')
        text(c, 'Kitchen · Cotton 40°', tx, top + 46 * DP, 14 * DP, 500, GREY, 1, 'left')
        text(c, f'1h {mins - 60}m', right, top + 24 * DP, 20 * DP, 700, WHITE, 1, 'right')
        text(c, 'left', right, top + 46 * DP, 14 * DP, 500, GREY, 1, 'right')
        glow_bar(c, left, top + 78 * DP, right, 5 * DP, 0.38 + 0.02 * (t - 29.6))
    focus(c, ea, ex)
    labels = ['Washer', 'Dryer', 'Dishwasher', 'Oven']
    i = int(clamp((t - 30.0) / 0.55, 0, 3.999)) if t > 30.0 else 0
    la = span(t, 29.0, 29.3) * (1 - span(t, 32.1, 32.4))
    text(c, '  ·  '.join(labels), CX, 1210, 36, 600, WHITE, 0.8 * la)
    headline(c, t, 28.8, 32.2, [('Your home, live.', 'h'), ('Washers, dryers and more, from SmartThings.', 's')], sizes=(104, 40))

# ════════════════════════════════════════════════════════════════════════
# 7 · South African deliveries
# ════════════════════════════════════════════════════════════════════════
def s_delivery(c, t):
    BG(c, t)
    PH(c, t)
    w, h, r = shape(t, [(32.5, 232, 36, 18), (32.7, 230, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    l0, l1, r0, r1 = wings(w)
    stages = [('Packing', 32.8), ('On the way', 33.6), ('3 stops', 34.4), ('Next', 35.1), ('done', 35.7)]
    cur = 0
    for i, (_, st) in enumerate(stages):
        if t >= st: cur = i
    lt = t - stages[cur][1]
    def cm():
        glyph(c, 'BAG', l0 + 11 * DP, ICY - DP, 19 * DP, WHITE, 1, scale=1 + 0.12 * math.exp(-lt * 6) * math.sin(lt * 20))
        if stages[cur][0] == 'done':
            tick(c, r1 - 11 * DP, ICY, 20 * DP, lt, WHITE)
        else:
            a = ease_out(span(lt, 0, 0.25))
            text(c, stages[cur][0], r1, ICY + 6 * DP + (1 - a) * 10, 15 * DP, 600, WHITE, a, 'right')
        bl, br_ = CX - w / 2 + 15 * DP, CX + w / 2 - 15 * DP
        glow_bar(c, bl, ITOP + CH - 5.2 * DP, br_, 2.6 * DP, min(1.0, (cur + span(lt, 0, 0.6)) / 4), 1, 0.12)
    compact_layer(c, span(t, 32.75, 33.0), 1, cm)
    apps = ['Mr D', 'Checkers Sixty60', 'Pick n Pay asap!', 'Takealot']
    i = int(clamp((t - 32.9) / 0.8, 0, 3.999))
    lt2 = (t - 32.9) - i * 0.8
    a = ease_out(span(lt2, 0, 0.2)) * (1 - span(lt2, 0.65, 0.8) if i < 3 else 1) * (1 - span(t, 36.1, 36.4))
    text(c, apps[i], CX, ITOP + CH + 72, 42, 700, WHITE, 0.9 * a * span(t, 32.9, 33.0))
    headline(c, t, 32.8, 36.2, [('Made for Mzansi.', 'h'), ('Track your local deliveries, step by step.', 's')], sizes=(104, 40))

# ════════════════════════════════════════════════════════════════════════
# 8 · S Pen: out and back in
# ════════════════════════════════════════════════════════════════════════
def pen_scene(c, l0, r1, t, out):
    lc = l0 + 12 * DP
    size = 22 * DP
    slot = ICY + size * 0.42
    c.drawLine(lc - size * 0.45, slot, lc + size * 0.45, slot, P(WHITE, 0.35, 1.4 * DP))
    k = spring(t - 0.05, 0.55, 13) if out else 1 - ease_out(span(t, 0.1, 0.7))
    drop = (1 - clamp(k, -0.2, 1.2)) * size * 0.9
    c.save(); c.clipRect(skia.Rect(lc - size, ICY - size * 1.4, lc + size, slot))
    def pen_shape(alpha):
        c.save(); c.translate(lc, ICY - size * 0.05 + drop); c.rotate(-45)
        c.drawRRect(rrect(-size * 0.1, -size * 0.48, size * 0.1, size * 0.3, size * 0.06), P(WHITE, alpha))
        p = skia.Path(); p.moveTo(-size * 0.1, size * 0.3); p.lineTo(size * 0.1, size * 0.3); p.lineTo(0, size * 0.5); p.close()
        c.drawPath(p, P(WHITE, alpha))
        c.restore()
    blurred(c, 8, lambda: pen_shape(0.4), skia.Rect(lc - size, ICY - size * 1.4, lc + size, slot))
    pen_shape(1.0)
    c.restore()
    rc = r1 - 11 * DP
    if out:
        g = spring(t - 0.5, 0.5, 12)
        rr = 8 * DP * max(0, g)
        if rr > 0.5:
            p = skia.Path()
            p.moveTo(rc, ICY - rr); p.quadTo(rc, ICY, rc + rr, ICY); p.quadTo(rc, ICY, rc, ICY + rr); p.quadTo(rc, ICY, rc - rr, ICY); p.quadTo(rc, ICY, rc, ICY - rr)
            c.drawPath(p, P(WHITE))
    else:
        tick(c, rc, ICY, 18 * DP, t - 0.65, WHITE)

def s_pen(c, t):
    BG(c, t)
    PH(c, t)
    w, h, r = shape(t, [(36.5, 230, 36, 18), (36.7, 120, 36, 18), (36.85, 196, 36, 18), (38.2, 120, 36, 18), (38.4, 196, 36, 18), (39.75, 120, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    l0, l1, r0, r1 = wings(w)
    if 36.85 < t < 38.2:
        compact_layer(c, span(t, 36.9, 37.05) * (1 - span(t, 38.0, 38.2)), 1, lambda: pen_scene(c, l0, r1, t - 36.9, True))
        lab = 'S Pen out'
    elif 38.4 < t < 39.75:
        compact_layer(c, span(t, 38.45, 38.6) * (1 - span(t, 39.55, 39.75)), 1, lambda: pen_scene(c, l0, r1, t - 38.45, False))
        lab = 'S Pen back in'
    else:
        lab = ''
    if lab:
        text(c, lab, CX, ITOP + CH + 70, 38, 600, WHITE, 0.85)
    headline(c, t, 36.8, 39.8, [('S Pen, noticed.', 'h'), ('Pull it out. Click it home.', 's')])

# ════════════════════════════════════════════════════════════════════════
# 9 · Hover the song bar: the time follows the pen
# ════════════════════════════════════════════════════════════════════════
def s_scrub(c, t):
    BG(c, t)
    PH(c, t)
    w, h, r = shape(t, [(40.0, 120, 36, 18), (40.2, 387, 214, 26), (43.25, 196, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    ca, ea = vis(h)
    lens(c)
    left, right = CX - w / 2 + 22 * DP, CX + w / 2 - 22 * DP
    hover = ease_io(span(t, 41.0, 42.8))
    hf = lerp(0.25, 0.78, hover)
    top = ITOP + 26 * DP
    sy = top + 88 * DP
    ha = span(t, 40.8, 41.0) * (1 - span(t, 42.9, 43.1))
    def ex():
        album_art(c, left + 32 * DP, top + 32 * DP, 64 * DP, 14 * DP)
        tx = left + 80 * DP
        text(c, 'Golden Hour', tx, top + 28 * DP, 18 * DP, 600, WHITE, 1, 'left')
        text(c, 'Nova Rae', tx, top + 50 * DP, 15 * DP, 500, GREY, 1, 'left')
        wave(c, right - 30 * DP, top + 32 * DP, 30 * DP, 26 * DP, t)
        glow_bar(c, left, sy, right, 5 * DP, 0.36)
        text(c, '1:20', left, sy + 20 * DP, 12 * DP, 500, GREY, 1, 'left')
        text(c, '-2:22', right, sy + 20 * DP, 12 * DP, 500, GREY, 1, 'right')
        if ha > 0.01:
            hx = lerp(left, right, hf)
            c.drawCircle(hx, sy, 4.5 * DP, P(WHITE, ha))
            secs = int(hf * 222)
            lab = f'{secs // 60}:{secs % 60:02d}'
            tw = twidth(lab, 13 * DP, 600) + 16 * DP
            lx = clamp(hx - tw / 2, left - 4 * DP, right - tw + 4 * DP)
            ly = sy - 34 * DP
            c.drawRRect(rrect(lx, ly, lx + tw, ly + 22 * DP, 11 * DP), P(0xF2303033, ha))
            text(c, lab, lx + tw / 2, ly + 15.5 * DP, 13 * DP, 600, WHITE, ha)
        cy = sy + 50 * DP
        glyph(c, 'PREV', CX - 88 * DP, cy, 32 * DP)
        glyph(c, 'PAUSE', CX, cy, 40 * DP)
        glyph(c, 'NEXT', CX + 88 * DP, cy, 32 * DP)
    focus(c, ea, ex)
    if ea > 0.5:
        pa = span(t, 40.5, 40.9) * (1 - span(t, 42.9, 43.2))
        hx = lerp(left, right, hf)
        stylus(c, hx + 6, sy + 26 + (1 - span(t, 40.5, 41.0)) * 120, pa)
    headline(c, t, 40.6, 43.3, [('Hover to scrub.', 'h'), ('The time follows your pen.', 's')])

# ════════════════════════════════════════════════════════════════════════
# 10 · Hover a bubble to preview it (any stylus)
# ════════════════════════════════════════════════════════════════════════
def s_preview(c, t):
    BG(c, t)
    PH(c, t, statusbar=False)
    statusbar_s(c, t)
    w = 150 * DP
    island_shape(c, CX, ITOP, w, CH, CH / 2)
    br = track([(43.5, 0), (43.65, 17 * DP)], t, 0.55, 14)
    bx = CX + w / 2 + 6 * DP + 17 * DP
    swap = ease_io(span(t, 44.45, 44.8)) * (1 - ease_io(span(t, 46.0, 46.35)))
    if br > 1:
        island_shape(c, bx, ICY - br, br * 2, br * 2, br)
    l0, l1, r0, r1 = wings(w)
    def music_c(a):
        album_art(c, l0 + 11 * DP, ICY, 21 * DP, 5 * DP, a)
        wave(c, r1 - 20 * DP, ICY, 20 * DP, 15 * DP, t, alpha=a)
    def timer_c(a):
        x = l0 + 12 * DP
        sec = int(295 - (t - 43.5))
        glow_ring(c, x, ICY, 11 * DP, sec / 300, a, 2.2 * DP)
        glyph(c, 'TIMER', x, ICY, 12 * DP, WHITE, a)
        text(c, f'{sec // 60:02d}:{sec % 60:02d}', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, a, 'right')
    c.save(); c.translate(0, swap * -6); music_c(1 - swap); c.restore()
    if swap > 0.01:
        c.save(); c.translate(0, (1 - swap) * 8); timer_c(swap); c.restore()
    if br > 1:
        if swap < 0.99:
            glyph(c, 'TIMER', bx, ICY, br * 0.95, WHITE, 1 - swap)
        if swap > 0.01:
            album_art(c, bx, ICY, br * 1.2, br * 0.6, swap)
    lens(c)
    pa = span(t, 43.9, 44.2) * (1 - span(t, 45.9, 46.2))
    stylus(c, bx + 4, ICY + 34 + (1 - span(t, 43.9, 44.4)) * 140 + span(t, 45.9, 46.4) * 160, pa)
    lab = 'Hover a bubble: take a look' if t < 46.0 else 'Move away: back in place'
    text(c, lab, CX, 1200, 40, 600, WHITE, 0.85 * span(t, 44.2, 44.5) * (1 - span(t, 46.7, 46.95)))
    headline(c, t, 43.8, 46.8, [('Hover to preview.', 'h'), ('Works with any stylus.', 's')])

# ════════════════════════════════════════════════════════════════════════
# 11 · Lighter on battery: 120 Hz when it moves, 1 Hz when it rests
# ════════════════════════════════════════════════════════════════════════
def s_hz(c, t):
    BG(c, t)
    PH(c, t)
    w, h, r = shape(t, [(47.0, 196, 36, 18), (47.25, 280, 36, 18), (47.75, 200, 36, 18), (48.2, 250, 36, 18), (48.55, 214, 36, 18)])
    island_shape(c, CX, ITOP, w, h, r)
    lens(c)
    ca, ea = vis(h)
    l0, l1, r0, r1 = wings(w)
    def cm():
        x = l0 + 12 * DP
        glow_ring(c, x, ICY, 11 * DP, 0.6, 1, 2.2 * DP)
        glyph(c, 'TIMER', x, ICY, 12 * DP)
        sec = int(512 - (t - 47.0))
        text(c, f'{sec // 60:02d}:{sec % 60:02d}', r1, ICY + 6.5 * DP, 16 * DP, 600, WHITE, 1, 'right')
    compact_layer(c, ca, 1, cm)
    moving = t < 48.9
    hz = 120 if moving else (60 if t < 49.25 else (30 if t < 49.55 else 1))
    a = span(t, 47.2, 47.5) * (1 - span(t, 50.7, 50.95))
    text(c, f'{hz} Hz', CX, 1150, 150, 700, WHITE, a)
    text(c, 'moving' if moving else 'resting', CX, 1215, 40, 500, GREY, a)
    headline(c, t, 47.3, 50.8, [('Lighter on battery.', 'h'), ('Full speed when it moves. Asleep when it rests.', 's')], sizes=(100, 40))

# ════════════════════════════════════════════════════════════════════════
# 12 · Everything new in 4.5
# ════════════════════════════════════════════════════════════════════════
RECAP = ['Fits your status bar', 'Pull-down peek', 'Smoother motion', 'Scrolling titles',
         'White glowing progress', 'Quick Share & AirDrop', 'New charging look', 'Washers & appliances',
         'SA deliveries', 'S Pen moments', 'Hover to scrub & preview', 'Battery-smart frame rate',
         'Readable text, always', 'Spotify fix & more']

def s_recap(c, t):
    lt = t - 51.0
    background(c, 0xFFFFFF, 0.22 + 0.06 * math.sin(t * 1.4), cy=900)
    out = 1 - span(t, 57.4, 57.95)
    head_a = ease_out(span(lt, 0.0, 0.6)) * out
    text(c, 'New in 4.5', CX, 330 + (1 - head_a) * 30, 110, 700, 0xFFF5F5F7, head_a)
    cols = 2
    for i, s in enumerate(RECAP):
        row, cl = i // cols, i % cols
        x = 70 + cl * 500
        y = 520 + row * 128
        a = ease_out(span(lt, 0.5 + i * 0.32, 0.9 + i * 0.32)) * out
        if a <= 0.01: continue
        dy = (1 - a) * 24
        tick(c, x + 22, y - 14 + dy, 40, lt - (0.5 + i * 0.32), WHITE, a)
        text(c, s, x + 62, y + dy, 34, 600, WHITE, a, 'left')

# ════════════════════════════════════════════════════════════════════════
# 13 · End card
# ════════════════════════════════════════════════════════════════════════
_logo = None
def logo_image():
    global _logo
    if _logo is None:
        dom = skia.SVGDOM.MakeFromStream(skia.Stream.MakeFromFile('/tmp/pulse.svg'))
        s = skia.Surface(520, 520); cc = s.getCanvas(); cc.clear(0)
        dom.setContainerSize(skia.Size(520, 520)); dom.render(cc)
        _logo = s.makeImageSnapshot()
    return _logo

def s_end(c, t):
    lt = t - 58.0
    background(c, 0x8A5CFF, 0.9 * ease_out(span(lt, 0, 0.6)) * (0.85 + 0.15 * math.sin(lt * 2.2)), cy=760)
    flash = math.exp(-lt * 5) * 0.25
    if flash > 0.01: c.drawRect(skia.Rect(0, 0, W, H), P(WHITE, flash))
    k = spring(lt - 0.05, 0.62, 12)
    if k > 0:
        img = logo_image(); s = 430 * k
        c.save(); c.translate(CX, 740); c.scale(s / 520, s / 520)
        pp = skia.Paint(AntiAlias=True); pp.setAlphaf(clamp(lt / 0.25))
        c.drawImageRect(img, skia.Rect(-260, -260, 260, 260), skia.SamplingOptions(skia.FilterMode.kLinear), pp)
        c.restore()
    out = 1 - span(t, 63.0, 63.8)
    headline(c, t, 58.5, 99, [('Pulse 4.5', 'h')], y=1170, sizes=(170, 50))
    for i, (s, size, w, colr, y) in enumerate((('Update from inside the app.', 46, 500, 0xFF86868B, 1260),
                                               ('Free on GitHub', 50, 700, 0xFFF5F5F7, 1440),
                                               ('github.com/rikusday-arch/Pulse-', 38, 500, 0xFF86868B, 1505))):
        a = ease_out(span(t, 59.2 + i * 0.25, 59.9 + i * 0.25)) * out
        text(c, s, CX, y + (1 - a) * 30, size, w, colr, a)
    if out < 1: c.drawRect(skia.Rect(0, 0, W, H), P(0xFF000000, 1 - out))

SCENES = [
    (0.0, 8.0, s_intro), (8.0, 12.5, s_room), (12.5, 16.5, s_peek), (16.5, 20.0, s_marquee),
    (20.0, 24.0, s_share), (24.0, 28.5, s_charge), (28.5, 32.5, s_washer), (32.5, 36.5, s_delivery),
    (36.5, 40.0, s_pen), (40.0, 43.5, s_scrub), (43.5, 47.0, s_preview), (47.0, 51.0, s_hz),
    (51.0, 58.0, s_recap), (58.0, 64.0, s_end),
]

def frame(c, t):
    for a, b, f in SCENES:
        if a <= t < b:
            f(c, t); return
    SCENES[-1][2](c, t)
