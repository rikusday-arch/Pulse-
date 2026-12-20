"""Pulse 5.5 launch film (~41 s). Every scene is f(canvas, t) with t in global seconds."""
import math
import skia
from engine import *
from s45 import DP, WHITE, shape, vis, focus, compact_layer, wings, finger, logo_image, mixc

GREEN = 0xFF3FD878
PINK = 0xFFFF5C8A
ORANGE = 0xFFFFA23A
RED = 0xFFFF3B30
INDIGO = 0xFF7C7CFF
BLUE = 0xFF3D7BFF
AMBER = 0xFFFFB340

def mix(a, b, k):
    return 0xFF000000 | mixc(a & 0xFFFFFF, b & 0xFFFFFF, k)

# ── Pulse 5.5 icon finish: lit from above + soft glow ───────────────────
def pglyph(c, name, x, y, size, color=WHITE, alpha=1.0, glow=0.7, scale=1.0):
    if alpha <= 0.01: return
    white = (color & 0xFFFFFF) == 0xFFFFFF
    top = WHITE if white else mix(color, WHITE, 0.55)
    bot = 0xFFB9C0CE if white else mix(color, 0xFF000000, 0.08)
    path = GLY[name]
    k = size / 24 * scale
    def draw_path(paint):
        c.save(); c.translate(x, y); c.scale(k, k); c.translate(-12, -12); c.drawPath(path, paint); c.restore()
    gp = skia.Paint(AntiAlias=True, Color=col(color, glow * alpha), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 7))
    draw_path(gp)
    sh = skia.GradientShader.MakeLinear([(0, 0), (0, 24)], [top, bot])
    p = skia.Paint(AntiAlias=True, Shader=sh); p.setAlphaf(alpha)
    draw_path(p)

def rec_lens(c, x, y, r, t, a=1.0):
    k = 0.75 + 0.25 * math.sin(t * 4.2)
    gp = skia.Paint(AntiAlias=True, Color=col(0xFF3B30, 0.55 * a * k), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 9))
    c.drawCircle(x, y, r * 1.25, gp)
    rr = r * (0.92 + 0.08 * k)
    sh = skia.GradientShader.MakeRadial((x - rr * 0.35, y - rr * 0.4), rr * 1.5, [0xFFFF8A80, 0xFFFF3B30, 0xFFB3140C], [0, 0.5, 1])
    p = skia.Paint(AntiAlias=True, Shader=sh); p.setAlphaf(a)
    c.drawCircle(x, y, rr, p)
    c.drawCircle(x - rr * 0.35, y - rr * 0.4, rr * 0.22, P(WHITE, 0.6 * a))

def glint(c, cx, top, w, h, p, a=1.0):
    """A streak of light gliding across the glass once (p 0→1)."""
    if not (0 < p < 1) or a <= 0.01: return
    band = h * 1.4
    x = cx - w / 2 - band + (w + 2 * band) * p
    sh = skia.GradientShader.MakeLinear([(x - band, 0), (x + band, 0)], [0x00FFFFFF, 0x59FFFFFF, 0x00FFFFFF])
    pp = skia.Paint(AntiAlias=True, Shader=sh); pp.setAlphaf(a * (1 - p * 0.6))
    c.save(); c.clipRRect(rrect(cx - w / 2, top, cx + w / 2, top + h, h / 2), skia.ClipOp.kIntersect, True)
    c.drawRect(skia.Rect(cx - w / 2, top, cx + w / 2, top + h), pp); c.restore()

def sheen_bar(c, l, cy, r, h, f, t, a=1.0):
    c.drawRRect(rrect(l, cy - h / 2, r, cy + h / 2, h / 2), P(WHITE, 0.16 * a))
    x = lerp(l, r, clamp(f))
    gp = skia.Paint(AntiAlias=True, Color=col(0xFFFFFF, 0.5 * a), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 7))
    c.drawRRect(rrect(l, cy - h / 2, x, cy + h / 2, h / 2), gp)
    c.drawRRect(rrect(l, cy - h / 2, x, cy + h / 2, h / 2), P(WHITE, a))
    px = l + ((t % 2.4) / 2.4) * (x - l + h * 12) - h * 6
    sh = skia.GradientShader.MakeLinear([(px - h * 6, 0), (px + h * 6, 0)], [0x00000000, 0x30000000, 0x00000000])
    c.save(); c.clipRect(skia.Rect(l, cy - h, x, cy + h))
    pp = skia.Paint(AntiAlias=True, Shader=sh); pp.setAlphaf(a)
    c.drawRRect(rrect(l, cy - h / 2, x, cy + h / 2, h / 2), pp); c.restore()
    hp = skia.Paint(AntiAlias=True, Color=col(0xFFFFFF, 0.85 * a), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 5))
    c.drawCircle(x - h / 2, cy, h * 1.3, hp)

def tile(c, x, y, s, color, a=1.0):
    """Glass icon tile: tinted gradient squircle with a lit rim."""
    rad = s * 0.27
    sh = skia.GradientShader.MakeLinear([(x - s / 2, y - s / 2), (x + s / 2, y + s / 2)], [col(color, 0.34), col(mix(color, 0xFF000000, 0.35), 0.2)])
    p = skia.Paint(AntiAlias=True, Shader=sh); p.setAlphaf(a)
    c.drawRRect(rrect(x - s / 2, y - s / 2, x + s / 2, y + s / 2, rad), p)
    rim = skia.GradientShader.MakeLinear([(0, y - s / 2), (0, y + s / 2)], [col(mix(color, WHITE, 0.45), 0.65), col(color, 0.15)])
    rp = skia.Paint(AntiAlias=True, Shader=rim, Style=skia.Paint.kStroke_Style, StrokeWidth=2.2); rp.setAlphaf(a)
    c.drawRRect(rrect(x - s / 2 + 1, y - s / 2 + 1, x + s / 2 - 1, y + s / 2 - 1, rad), rp)

def switch(c, x, y, on, a=1.0):
    w, h = 104, 62
    c.drawRRect(rrect(x - w / 2, y - h / 2, x + w / 2, y + h / 2, h / 2), P(mix(0xFF3A3F4F, BLUE, on), a))
    kx = lerp(x - w / 2 + h / 2, x + w / 2 - h / 2, on)
    sp = skia.Paint(AntiAlias=True, Color=col(0x000000, 0.35 * a), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 4))
    c.drawCircle(kx, y + 3, h / 2 - 4, sp)
    c.drawCircle(kx, y, h / 2 - 4, P(WHITE, a))

def label(c, t, s, t0, t1, y=880):
    a = span(t, t0, t0 + 0.25) * (1 - span(t, t1 - 0.3, t1))
    if a > 0.01: text(c, s, CX, y, 40, 600, WHITE, 0.85 * a)

def droplet(c, x, cy, r, ax, side, a=1.0):
    """A drop pulling away from the pill end ax, on a liquid neck."""
    if r < 1: return
    goo_bridge(c, ax, cy, CH, x, r, a, side)
    c.drawCircle(x, cy, r, P(0xFF000000, a))

# ════════════════════════════════════════════════════════════════════════
def s_intro(c, t):
    background(c, BLUE & 0xFFFFFF, 0.55 * span(t, 0.6, 2.4) * (1 - span(t, 3.9, 4.5) * 0.4), cy=760)
    dot = ease_out(span(t, 0.2, 0.8))
    w = track([(0, 11 * DP), (1.0, 150 * DP), (2.0, 180 * DP)], t, 0.6, 14)
    w = max(w, 11 * DP * dot)
    h = track([(0, 11 * DP), (1.0, 40 * DP)], t, 0.7, 14)
    y = 620
    if dot > 0:
        island_shape(c, CX, y - h / 2, w, h, h / 2, dot, glow=0.6 * span(t, 1.0, 1.8), glow_col=0x3D7BFF)
        glint(c, CX, y - h / 2, w, h, span(t, 1.4, 2.4), 1)
        if t > 1.6:
            a = span(t, 1.6, 2.0)
            pglyph(c, 'SPARK', CX - w / 2 + 26 * DP, y, 20 * DP, 0xFF5AC8FF, a)
            text(c, '5.5', CX + w / 2 - 20 * DP, y + 7 * DP, 18 * DP, 700, WHITE, a, 'right')
    headline(c, t, 2.0, 4.1, [('Pulse 5.5', 'h'), ('Liquid. Premium. Smoother.', 's')], y=900, sizes=(120, 46), gap=96)

def s_liquid(c, t):
    lt = t - 4.5
    background(c, 0x5AA9FF, 0.45)
    phone(c, t, wall=(0x1D4ED8, 0x6D28D9))
    # finger drags left twice (1.2–2.0, 3.6–4.4)
    def drag(t0):
        k = span(lt, t0, t0 + 0.7)
        rel = span(lt, t0 + 0.7, t0 + 1.2)
        return -150 * ease_out(k) * (1 - ease_out(rel) if rel > 0 else 1), k > 0 and rel < 1
    d1, on1 = drag(1.2)
    d2, on2 = drag(3.6)
    dx = d1 + d2
    lim = 14 * DP
    pull = lim * math.tanh(dx / (lim * 2.2))
    content = 0 if lt < 1.95 else (1 if lt < 4.35 else 2)
    base_w = [150, 170, 160][content] * DP
    w = base_w + abs(pull) * 0.45
    cx = CX + pull * 0.35
    h = CH
    # bubble on the right (always there): charging when music/timer is main
    br = CH * 0.43
    bx = CX + base_w / 2 + 6 * DP + br
    island_shape(c, cx, ITOP, w, h, h / 2)
    c.drawCircle(bx, ICY, br, P(0xFF000000))
    goo_bridge(c, cx + w / 2, ICY, CH, bx, br, 0.25 + 0.75 * clamp(abs(pull) / lim), 1)
    pglyph(c, 'BOLT' if content else 'MUSIC', bx, ICY, br * 1.05, GREEN if content else PINK, 1)
    # droplet on each swipe release
    for t0 in (1.95, 4.35):
        dt = lt - t0
        if 0 <= dt < 0.62:
            e = 1 - (1 - dt / 0.62) ** 3
            dr = h * 0.30 * (1 - (dt / 0.62) ** 2)
            x = cx - (w / 2 * 0.62 + (w / 2 * 0.38 + 16 * DP) * e)
            droplet(c, x, ICY, dr, cx - w / 2, -1)
    # content
    sw = spring(lt - [0, 1.95, 4.35][content], 0.7, 16) if content else 1
    l0, l1, r0, r1 = wings(w)
    def cm():
        if content == 0:
            pglyph(c, 'BOLT', l0 + 10 * DP, ICY, 20 * DP, GREEN)
            text(c, '82%', r1, ICY + 6.5 * DP, 16 * DP, 700, GREEN, 1, 'right')
        elif content == 1:
            album_art(c, l0 + 11 * DP, ICY, 24 * DP, 6 * DP)
            wave(c, r1 - 26 * DP, ICY, 26 * DP, 16 * DP, t, PINK)
        else:
            ring(c, l0 + 11 * DP, ICY, 9 * DP, 1 - (lt - 4.35) / 300, ORANGE, 1, 2.6 * DP)
            secs = 299 - int(lt - 4.35)
            text(c, f'{secs // 60}:{secs % 60:02d}', r1, ICY + 6.5 * DP, 16 * DP, 700, ORANGE, 1, 'right')
    c.save(); c.translate(pull * 0.35, 0)
    compact_layer(c, clamp(sw), 0.86 + 0.14 * clamp(sw), cm)
    c.restore()
    for t0 in (1.95, 4.35):
        glint(c, cx, ITOP, w, h, span(lt, t0 + 0.05, t0 + 0.75), 1)
    lens(c, cx - pull * 0.35 + pull * 0.35)
    fa = (span(lt, 0.9, 1.1) * (1 - span(lt, 2.1, 2.3))) + (span(lt, 3.3, 3.5) * (1 - span(lt, 4.5, 4.7)))
    finger(c, CX + 120 + dx, ICY + 30, fa)
    headline(c, t, 4.9, 10.7, [('Liquid glass.', 'h'), ('Swipe, and it pulls apart.', 's')])

ICONS = [('BOLT', GREEN, '82%'), ('REC', RED, '00:42'), ('THERMO', AMBER, '41°'), ('TIMER', ORANGE, '4:59'),
         ('MUSIC', PINK, ''), ('PLANE', INDIGO, '1h 20'), ('SHIELD', WHITE, '80%')]

def s_icons(c, t):
    lt = t - 11.0
    i = min(int(lt / 0.72), len(ICONS) - 1)
    name, colr, val = ICONS[i]
    background(c, colr & 0xFFFFFF if colr != WHITE else 0x9AA4B8, 0.55, cy=640)
    y, w, h = 640, 820, 210
    island_shape(c, CX, y - h / 2, w, h, h / 2, 1, glow=0.35, glow_col=colr & 0xFFFFFF)
    k = spring(lt - i * 0.72, 0.62, 15)
    sz = 120
    ix = CX - w / 2 + 150
    if name == 'REC':
        rec_lens(c, ix, y, 44 * k, t)
    else:
        pglyph(c, name, ix, y, sz, colr, clamp(k), 0.8, scale=0.6 + 0.4 * k)
    if val:
        text(c, val, CX + w / 2 - 80, y + 32, 92, 700, colr if colr != WHITE else WHITE, clamp(k), 'right')
    elif name == 'MUSIC':
        wave(c, CX + w / 2 - 230, y, 150, 100, t, PINK, clamp(k))
    glint(c, CX, y - h / 2, w, h, span(lt - i * 0.72, 0.0, 0.55), 1)
    headline(c, t, 11.3, 16.2, [('Icons, lit like glass.', 'h'), ('Every activity, redrawn.', 's')], y=980)

def s_float(c, t):
    lt = t - 16.5
    background(c, 0xFF5C8A, 0.45)
    phone(c, t, wall=(0xE0457B, 0x5B2A86))
    w, h, r = shape(t, [(16.5, 170, 36, 18), (17.0, 387, 178, 30), (20.6, 170, 36, 18)])
    ca, ea = vis(h)
    island_shape(c, CX, ITOP, w, h, r)
    glint(c, CX, ITOP, w, min(h, 80 * DP), span(lt, 0.5, 1.3), 1)
    def cm():
        l0, l1, r0, r1 = wings(w)
        album_art(c, l0 + 11 * DP, ICY, 24 * DP, 6 * DP)
        wave(c, r1 - 26 * DP, ICY, 26 * DP, 16 * DP, t, PINK)
    compact_layer(c, ca, 1, cm)
    left, right = CX - w / 2 + 24 * DP, CX + w / 2 - 24 * DP
    def ex():
        top = ITOP + 24 * DP
        album_art(c, left + 30 * DP, top + 30 * DP, 60 * DP, 13 * DP)
        c.drawRRect(rrect(left, top, left + 60 * DP, top + 60 * DP, 13 * DP), P(WHITE, 0.15, 2))
        text(c, 'Golden Hour', left + 74 * DP, top + 24 * DP, 18 * DP, 700, WHITE, 1, 'left')
        text(c, 'Pulse Sessions', left + 74 * DP, top + 46 * DP, 14 * DP, 500, 0x8CFFFFFF, 1, 'left')
        wave(c, right - 30 * DP, top + 30 * DP, 30 * DP, 22 * DP, t, PINK)
        by = top + 82 * DP
        sheen_bar(c, left, by, right, 5 * DP, 0.38 + (t - 17) * 0.01, t)
        cy = by + 38 * DP
        for j, (g, s) in enumerate((('PREV', 24), ('PAUSE', 32), ('NEXT', 24))):
            x = CX + (j - 1) * 80 * DP
            c.drawCircle(x, cy, (27 if j == 1 else 23) * DP, P(WHITE, 0.1))
            pglyph(c, g, x, cy, s * DP, WHITE, 1, 0.35)
    focus(c, ea, ex)
    lens(c)
    headline(c, t, 17.0, 20.4, [('It floats.', 'h'), ('Glass buttons. Glowing progress.', 's')])

# ── The new app ─────────────────────────────────────────────────────────
APPROWS = [('PHONE', GREEN, 'Calls'), ('MUSIC', PINK, 'Media'), ('TIMER', ORANGE, 'Timers'),
           ('BOLT', GREEN, 'Charging'), ('PLANE', INDIGO, 'Flights')]

def app_bg(c, l, top, r, bottom):
    sh = skia.GradientShader.MakeLinear([(0, top), (0, bottom)], [0xFF0B1124, 0xFF03050B])
    c.drawRect(skia.Rect(l, top, r, bottom), skia.Paint(Shader=sh))
    sh = skia.GradientShader.MakeRadial((l + 120, top + 120), 700, [0x402A4BFF, 0x00000000])
    c.drawRect(skia.Rect(l, top, r, bottom), skia.Paint(Shader=sh))

def card(c, l, t0, r, b):
    sh = skia.GradientShader.MakeLinear([(0, t0), (0, b)], [0xE6141B30, 0xE60C1222])
    c.drawRRect(rrect(l, t0, r, b, 48), skia.Paint(AntiAlias=True, Shader=sh))
    c.drawRRect(rrect(l, t0, r, b, 48), P(WHITE, 0.12, 2))

def section(c, s, x, y, a=1.0):
    c.drawRRect(rrect(x, y - 26, x + 6, y, 3), P(BLUE, a))
    text(c, s, x + 20, y, 24, 700, 0x73FFFFFF, a, 'left')

def s_app(c, t):
    lt = t - 21.0
    background(c, 0x3D7BFF, 0.45)
    sl, sr, st = 38, W - 38, PHONE_TOP + 16
    phone(c, t, wall=(0x1D4ED8, 0x312E81), statusbar=False)
    c.save()
    c.clipRRect(rrect(sl, st, sr, st + 1700, 118), skia.ClipOp.kIntersect, True)
    app_bg(c, sl, st, sr, st + 1700)
    # list page
    push = ease_io(span(lt, 2.5, 3.1))
    c.save(); c.translate(-120 * push, 0)
    la = 1 - 0.4 * push
    text(c, 'Activities', sl + 60, st + 150, 72, 700, WHITE, la, 'left')
    text(c, 'Turn activities on, and make each one yours.', sl + 60, st + 196, 28, 500, 0xB3FFFFFF, la, 'left')
    card(c, sl + 40, st + 225, sr - 40, st + 330)
    text(c, 'ACTIVE', sl + 80, st + 265, 22, 700, 0x73FFFFFF, la, 'left')
    text(c, '21 / 21', sl + 80, st + 312, 42, 700, WHITE, la, 'left')
    section(c, 'ALL ACTIVITIES', sl + 50, st + 385, la)
    card(c, sl + 40, st + 405, sr - 40, st + 405 + 4 * 100 + 30)
    for i, (g, colr, name) in enumerate(APPROWS[:4]):
        y = st + 470 + i * 100
        a = ease_out(span(lt, 0.2 + i * 0.12, 0.7 + i * 0.12)) * la
        tile(c, sl + 115, y, 76, colr, a)
        pglyph(c, g, sl + 115, y, 42, colr, a, 0.6)
        text(c, name, sl + 175, y + 0, 32, 600, WHITE, a, 'left')
        text(c, 'Live in your island', sl + 175, y + 34, 23, 500, 0xB3FFFFFF, a, 'left')
        switch(c, sr - 190, y, 1.0, a)
        if i < 3:
            c.drawRect(skia.Rect(sl + 170, y + 49, sr - 60, y + 51), P(WHITE, 0.08 * a))
    c.restore()
    # tap on Media row
    fa = span(lt, 1.6, 1.9) * (1 - span(lt, 2.5, 2.8))
    finger(c, sl + 380, st + 570, fa)
    # detail page slides in
    if push > 0:
        ox = (1 - push) * (sr - sl)
        c.save(); c.translate(ox, 0)
        app_bg(c, sl, st, sr, st + 1700)
        c.drawCircle(sl + 100, st + 85, 38, P(WHITE, 0.12))
        text(c, '‹', sl + 98, st + 102, 56, 400, WHITE, 1)
        text(c, 'Media', sl + 60, st + 200, 72, 700, WHITE, 1, 'left')
        section(c, 'LIVE PREVIEW', sl + 50, st + 250)
        card(c, sl + 40, st + 265, sr - 40, st + 440)
        pick = 0 if lt < 4.6 else 1
        tint = [PINK, 0xFF5AC8FF][pick]
        pw, ph = 380, 86
        py = st + 352
        island_shape(c, CX, py - ph / 2, pw, ph, ph / 2)
        album_art(c, CX - pw / 2 + 50, py, 54, 13)
        wave(c, CX + pw / 2 - 110, py, 64, 40, t, tint)
        section(c, 'COLOUR', sl + 50, st + 490)
        dots = [None, 0xFFFFFFFF, 0xFF5AC8FF, 0xFF3D7BFF, 0xFFB57BFF, PINK, 0xFFFF5A52, ORANGE]
        for j, d in enumerate(dots):
            x = sl + 100 + j * 96
            y = st + 548
            sel = (j == 5 and pick == 0) or (j == 2 and pick == 1)
            rr = 32 * (1.12 if sel else 1)
            if d is None:
                sh = skia.GradientShader.MakeSweep(x, y, [0xFF5AC8FF, 0xFFB57BFF, 0xFFFF5C8A, 0xFF5AC8FF])
                c.drawCircle(x, y, 32, skia.Paint(AntiAlias=True, Shader=sh))
            else:
                c.drawCircle(x, y, rr, P(d))
            c.drawCircle(x, y, rr, P(WHITE if sel else 0x33FFFFFF, 1, 6 if sel else 2))
        fa2 = span(lt, 4.1, 4.3) * (1 - span(lt, 4.8, 5.0))
        finger(c, sl + 100 + 2 * 96, st + 548, fa2)
        section(c, 'PRIORITY LEVEL', sl + 50, st + 630)
        segs = ['Low', 'Default', 'High', 'Max']
        sx0, sx1, sy = sl + 50, sr - 150, st + 690
        c.drawRRect(rrect(sx0, sy - 38, sx1, sy + 38, 38), P(WHITE, 0.08))
        sw = (sx1 - sx0) / 4
        pos = 1 + track([(0, 0), (6.0, 1)], lt, 0.7, 10)
        c.drawRRect(rrect(sx0 + pos * sw + 6, sy - 32, sx0 + (pos + 1) * sw - 6, sy + 32, 32), P(BLUE))
        for j, s2 in enumerate(segs):
            text(c, s2, sx0 + sw * (j + 0.5), sy + 10, 27, 600, WHITE if abs(pos - j) < 0.5 else 0xB3FFFFFF)
        fa3 = span(lt, 5.6, 5.8) * (1 - span(lt, 6.3, 6.5))
        finger(c, sx0 + sw * 2.5, sy, fa3)
        c.restore()
    c.restore()
    # bottom of the phone fades into black under the headline
    fade = skia.GradientShader.MakeLinear([(0, 1080), (0, 1400)], [0x00000000, 0xFF000000])
    c.drawRect(skia.Rect(0, 1080, W, H), skia.Paint(Shader=fade))
    hl = [('A whole new app.', 'h'), ('Every activity, your way.', 's')] if lt < 3.6 else [('Your colours.', 'h'), ('Colour, width and priority.', 's')]
    if lt < 3.6:
        headline(c, t, 21.3, 24.4, hl, y=1170)
    else:
        headline(c, t, 24.7, 28.6, hl, y=1170)

def s_steady(c, t):
    lt = t - 29.0
    background(c, 0x3FD878, 0.4)
    phone(c, t, wall=(0x065F46, 0x1E3A8A))
    w, h, r = 176 * DP, CH, 18 * DP
    island_shape(c, CX, ITOP, w, h, r)
    l0, l1, r0, r1 = wings(w)
    b = 0.5 + 0.5 * math.sin(t * 1.6)
    pglyph(c, 'SHIELD', l0 + 10 * DP, ICY, 20 * DP, WHITE, 1, 0.3 + 0.3 * b)
    text(c, '80%', r1, ICY + 6.5 * DP, 16 * DP, 700, GREEN, 1, 'right')
    lens(c)
    label(c, t, 'Protected · stops at 80%', 29.2, 32.4)
    headline(c, t, 29.3, 32.3, [('Rock steady.', 'h'), ('Battery protection, no flicker.', 's')])

RECAP = ['Liquid glass swiping', 'Premium icons', 'Floating island', 'Glass buttons',
         'Glowing progress', 'Brand-new app', 'Colour per activity', 'Width per activity',
         'Priority levels', 'Physics presets', 'Motion blur control', 'Quality profiles',
         'Steady battery shield', 'Recording comes first']

def s_recap(c, t):
    lt = t - 33.0
    background(c, 0x9AA4B8, 0.22 + 0.06 * math.sin(t * 1.4), cy=900)
    out = 1 - span(t, 37.0, 37.5)
    ha = ease_out(span(lt, 0.0, 0.5)) * out
    text(c, 'New in 5.5', CX, 260 + (1 - ha) * 30, 100, 700, 0xFFF5F5F7, ha)
    for i, s in enumerate(RECAP):
        row, cl = i // 2, i % 2
        x = 60 + cl * 440
        y = 400 + row * 100
        a = ease_out(span(lt, 0.3 + i * 0.16, 0.6 + i * 0.16)) * out
        if a <= 0.01: continue
        dy = (1 - a) * 24
        tick(c, x + 22, y - 12 + dy, 38, lt - (0.3 + i * 0.16), BLUE, a)
        text(c, s, x + 56, y + dy, 29, 600, WHITE, a, 'left')

def s_end(c, t):
    lt = t - 37.5
    background(c, 0x3D7BFF, 0.85 * ease_out(span(lt, 0, 0.6)) * (0.85 + 0.15 * math.sin(lt * 2.2)), cy=760)
    flash = math.exp(-lt * 5) * 0.25
    if flash > 0.01: c.drawRect(skia.Rect(0, 0, W, H), P(WHITE, flash))
    k = spring(lt - 0.05, 0.62, 12)
    if k > 0:
        img = logo_image(); s = 430 * k
        c.save(); c.translate(CX, 560); c.scale(s / 520, s / 520)
        pp = skia.Paint(AntiAlias=True); pp.setAlphaf(clamp(lt / 0.25))
        c.drawImageRect(img, skia.Rect(-260, -260, 260, 260), skia.SamplingOptions(skia.FilterMode.kLinear), pp)
        c.restore()
    out = 1 - span(t, 41.6, 42.4)
    headline(c, t, 38.0, 99, [('Pulse 5.5', 'h')], y=960, sizes=(150, 50))
    for i, (s, size, w, colr, y) in enumerate((('Tap the update notification.', 40, 500, 0xFF86868B, 1040),
                                               ('Free on GitHub', 48, 700, 0xFFF5F5F7, 1140),
                                               ('github.com/rikusday-arch/Pulse-', 36, 500, 0xFF86868B, 1200))):
        a = ease_out(span(t, 38.7 + i * 0.25, 39.4 + i * 0.25)) * out
        text(c, s, CX, y + (1 - a) * 30, size, w, colr, a)
    if out < 1: c.drawRect(skia.Rect(0, 0, W, H), P(0xFF000000, 1 - out))

SCENES = [
    (0.0, 4.5, s_intro), (4.5, 11.0, s_liquid), (11.0, 16.5, s_icons), (16.5, 21.0, s_float),
    (21.0, 29.0, s_app), (29.0, 33.0, s_steady), (33.0, 37.5, s_recap), (37.5, 42.5, s_end),
]

def frame(c, t):
    for a, b, f in SCENES:
        if a <= t < b:
            f(c, t); return
    SCENES[-1][2](c, t)
