"""Pulse launch film: drawing engine (springs, island, phone, glyphs, Apple-style type)."""
import json, math
import skia
from svgp import parse

W, H, FPS = 1080, 1920, 30
U = 2.5                                   # px per dp (island shown ~2.5x for a phone screen)
CX = W / 2
PHONE_TOP = 230
ITOP = PHONE_TOP + 14 + 10 * U            # island top inside the phone
CH = 36 * U                               # compact island height
ICY = ITOP + CH / 2                       # island / lens centre
LENS = 5.6 * U

GLY = {k: parse(v) for k, v in json.load(open('glyphs.json')).items()}
KICKS = json.load(open('beats.json'))['kicks']

# ── fonts ───────────────────────────────────────────────────────────────
def _tf(w):
    return skia.Typeface('Inter Display', skia.FontStyle(w, 5, skia.FontStyle.kUpright_Slant))
TF = {w: _tf(w) for w in (400, 500, 600, 700, 800)}
_fonts = {}
def font(size, w=600):
    k = (round(size, 1), w)
    f = _fonts.get(k)
    if f is None:
        f = skia.Font(TF[w], size)
        f.setSubpixel(True)
        f.setEdging(skia.Font.Edging.kSubpixelAntiAlias)
        _fonts[k] = f
    return f

def text(c, s, x, y, size, w=600, color=0xFFFFFFFF, alpha=1.0, align='center'):
    if alpha <= 0.003 or not s:
        return 0
    f = font(size, w)
    tw = f.measureText(s)
    if align == 'center': x -= tw / 2
    elif align == 'right': x -= tw
    p = skia.Paint(AntiAlias=True, Color=color)
    p.setAlphaf(max(0.0, min(1.0, alpha)) * ((color >> 24) & 255) / 255)
    c.drawString(s, x, y, f, p)
    return tw

def twidth(s, size, w=600):
    return font(size, w).measureText(s)

# ── maths ───────────────────────────────────────────────────────────────
def clamp(x, a=0.0, b=1.0): return max(a, min(b, x))
def span(t, a, b): return clamp((t - a) / (b - a))
def ease_out(x): x = clamp(x); return 1 - (1 - x) ** 3
def ease_in(x): x = clamp(x); return x ** 3
def ease_io(x): x = clamp(x); return 4 * x ** 3 if x < 0.5 else 1 - (-2 * x + 2) ** 3 / 2
def lerp(a, b, k): return a + (b - a) * k

def spring(x, z=0.76, w=17.0):
    if x <= 0: return 0.0
    if z >= 1: return 1 - math.exp(-w * x) * (1 + w * x)
    wd = w * math.sqrt(1 - z * z)
    return 1 - math.exp(-z * w * x) * (math.cos(wd * x) + z * w / wd * math.sin(wd * x))

def track(keys, t, z=0.76, w=17.0):
    """keys: [(time, value), …] — spring from wherever it is toward each new value."""
    frm = to = keys[0][1]; t0 = keys[0][0]
    for tk, vk in keys[1:]:
        if t < tk: break
        frm = frm + (to - frm) * spring(tk - t0, z, w)
        to = vk; t0 = tk
    return frm + (to - frm) * spring(t - t0, z, w)

def kick_env(t, decay=7.0):
    e = 0.0
    for k in KICKS:
        if k > t: break
        if t - k < 1.0: e += math.exp(-(t - k) * decay)
    return min(1.0, e)

def hex2(c): return 0xFF000000 | c

def col(argb, a):
    return (int(max(0, min(1, a)) * 255) << 24) | (argb & 0xFFFFFF)

# ── paint helpers ───────────────────────────────────────────────────────
def P(color=0xFFFFFFFF, alpha=1.0, stroke=None, cap=True):
    p = skia.Paint(AntiAlias=True, Color=color)
    p.setAlphaf(clamp(alpha) * ((color >> 24) & 255) / 255)
    if stroke:
        p.setStyle(skia.Paint.kStroke_Style)
        p.setStrokeWidth(stroke)
        if cap:
            p.setStrokeCap(skia.Paint.kRound_Cap)
            p.setStrokeJoin(skia.Paint.kRound_Join)
    return p

def rrect(l, t, r, b, rad):
    return skia.RRect.MakeRectXY(skia.Rect(l, t, r, b), rad, rad)

def glyph(c, name, x, y, size, color=0xFFFFFFFF, alpha=1.0, rot=0.0, scale=1.0):
    if alpha <= 0.01 or scale <= 0.01: return
    path = GLY[name]
    c.save()
    c.translate(x, y)
    if rot: c.rotate(rot)
    k = size / 24 * scale
    c.scale(k, k)
    c.translate(-12, -12)
    c.drawPath(path, P(color, alpha))
    c.restore()

def blurred(c, radius, draw, bounds=None):
    """Draw through a gaussian blur layer (used for focus-pull reveals)."""
    if radius < 0.4:
        draw(); return
    p = skia.Paint(ImageFilter=skia.ImageFilters.Blur(radius, radius))
    c.saveLayer(bounds, p) if bounds is not None else c.saveLayer(None, p)
    draw()
    c.restore()

# ── Apple-style headline reveal ─────────────────────────────────────────
def headline(c, t, t_in, t_out, lines, y=1010, sizes=(88, 40), gap=76):
    """lines: [(text, kind)] kind 'h' = headline, 's' = subline. Rise + focus-pull in, blur out."""
    yy = y
    for i, (s, kind) in enumerate(lines):
        d = i * 0.14
        pin = ease_out(span(t, t_in + d, t_in + d + 0.7))
        pout = ease_in(span(t, t_out, t_out + 0.4))
        a = pin * (1 - pout)
        if a <= 0.003:
            yy += gap if kind == 'h' else 60
            continue
        size = sizes[0] if kind == 'h' else sizes[1]
        w = 700 if kind == 'h' else 500
        colr = 0xFFF5F5F7 if kind == 'h' else 0xFF86868B
        dy = (1 - pin) * 46 - pout * 24
        bl = (1 - pin) * 14 + pout * 12
        tw = twidth(s, size, w)
        bounds = skia.Rect(CX - tw / 2 - 60, yy + dy - size - 40, CX + tw / 2 + 60, yy + dy + size * 0.4 + 40)
        blurred(c, bl, lambda s=s, size=size, w=w, colr=colr, a=a, dy=dy, yy=yy: text(c, s, CX, yy + dy, size, w, colr, a), bounds)
        yy += gap if kind == 'h' else 60

# ── backgrounds and the phone ───────────────────────────────────────────
def background(c, glow=0x2E7BFF, strength=0.5, cy=1050):
    c.clear(0xFF000000)
    if strength <= 0.01: return
    sh = skia.GradientShader.MakeRadial((CX, cy), 900, [col(glow, 0.32 * strength), col(glow, 0.0)], [0.0, 1.0])
    c.drawRect(skia.Rect(0, 0, W, H), skia.Paint(Shader=sh))

def phone(c, t, top=PHONE_TOP, alpha=1.0, wall=(0x3B5BDB, 0x9C36B5), dim=0.0, statusbar=True, clock=False):
    if alpha <= 0.01: return
    c.saveLayerAlpha(None, int(255 * clamp(alpha)))
    l, r = 22, W - 22
    body = rrect(l, top, r, top + 1700, 132)
    c.drawRRect(body, P(0xFF0E0E10))
    edge = skia.GradientShader.MakeLinear([(l, top), (r, top + 200)], [0xFF8E9099, 0xFF2A2B30, 0xFFB9BCC6, 0xFF3A3B40], [0, 0.35, 0.6, 1])
    p = skia.Paint(AntiAlias=True, Shader=edge, Style=skia.Paint.kStroke_Style, StrokeWidth=5)
    c.drawRRect(body, p)
    sl, st, sr = l + 16, top + 16, r - 16
    screen = rrect(sl, st, sr, top + 1700, 118)
    c.save()
    c.clipRRect(screen, skia.ClipOp.kIntersect, True)
    base = skia.GradientShader.MakeLinear([(0, st), (0, st + 1300)], [0xFF07080F, 0xFF0B0716], None)
    c.drawRect(skia.Rect(sl, st, sr, st + 1700), skia.Paint(Shader=base))
    # soft moving colour blobs (wallpaper)
    for i, (cc, ox, oy, rad) in enumerate([(wall[0], 260, 520, 620), (wall[1], 820, 760, 680), (wall[0], 600, 1150, 560)]):
        dx = math.sin(t * 0.25 + i * 2) * 40
        dy = math.cos(t * 0.2 + i) * 30
        sh = skia.GradientShader.MakeRadial((ox + dx, st + oy + dy), rad, [col(cc, 0.55), col(cc, 0.0)], [0, 1])
        c.drawRect(skia.Rect(sl, st, sr, st + 1700), skia.Paint(Shader=sh))
    if clock:
        text(c, '9:41', CX, st + 420, 250, 600, 0xFFFFFFFF, 0.92)
        text(c, 'Friday, 11 December', CX, st + 170, 44, 500, 0xFFFFFFFF, 0.8)
    if dim > 0:
        c.drawRect(skia.Rect(sl, st, sr, st + 1700), P(0xFF000000, dim))
    if statusbar:
        y = ICY + 14
        text(c, '9:41', 150, y, 40, 600, 0xFFFFFFFF, 1.0, 'center')
        bx = 860
        for i in range(4):                                     # signal
            h = 10 + i * 6
            c.drawRRect(rrect(bx + i * 11, y - h, bx + i * 11 + 7, y, 2), P(0xFFFFFFFF))
        wx, wy = 935, y - 2                                    # wifi
        for i, rr in enumerate((24, 16, 8)):
            c.drawArc(skia.Rect(wx - rr, wy - rr, wx + rr, wy + rr), 225, 90, False, P(0xFFFFFFFF, 1, 4.2))
        c.drawCircle(wx, wy - 1, 3.5, P())
        c.drawRRect(rrect(965, y - 24, 1012, y - 1, 7), P(0xFFFFFFFF, 0.45, 2.4))  # battery
        c.drawRRect(rrect(969, y - 20, 1000, y - 5, 4), P(0xFFFFFFFF))
        c.drawRRect(rrect(1014, y - 16, 1018, y - 9, 1.5), P(0xFFFFFFFF, 0.45))
    c.restore()
    # fade the bottom of the phone into black
    fade = skia.GradientShader.MakeLinear([(0, 1080), (0, 1400)], [0x00000000, 0xFF000000], None)
    c.drawRect(skia.Rect(0, 1080, W, H), skia.Paint(Shader=fade))
    c.restore()

# ── the island itself ───────────────────────────────────────────────────
def island_shape(c, cx, top, w, h, r, alpha=1.0, glow=0.0, glow_col=0x8A5CFF):
    """Pure black body, hairline glass rim, soft depth shadow, real lens."""
    if w < 2: return
    rr = rrect(cx - w / 2, top, cx + w / 2, top + h, min(r, h / 2, w / 2))
    if glow > 0.01:
        gp = skia.Paint(AntiAlias=True, Color=col(glow_col, 0.55 * glow), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 26))
        c.drawRRect(rr, gp)
    sp = skia.Paint(AntiAlias=True, Color=col(0x000000, 0.55 * alpha), MaskFilter=skia.MaskFilter.MakeBlur(skia.kNormal_BlurStyle, 22))
    c.save(); c.translate(0, 10); c.drawRRect(rr, sp); c.restore()
    c.drawRRect(rr, P(0xFF000000, alpha))
    rim = skia.GradientShader.MakeLinear([(0, top), (0, top + h)], [0x3AFFFFFF, 0x05FFFFFF, 0x1CFFFFFF], [0, 0.5, 1])
    c.drawRRect(rr, skia.Paint(AntiAlias=True, Shader=rim, Style=skia.Paint.kStroke_Style, StrokeWidth=1.6))

def lens(c, x=CX, y=ICY, alpha=1.0):
    c.drawCircle(x, y, LENS, P(0xFF0A0B10, alpha))
    c.drawCircle(x, y, LENS * 0.62, P(0xFF141826, alpha))
    c.drawCircle(x - LENS * 0.25, y - LENS * 0.25, LENS * 0.2, P(0xFF3E4A66, alpha * 0.9))

def goo_bridge(c, ax, cy, h, bx, br, alpha=1.0, side=1):
    """Liquid neck between the pill's end (ax) and a bubble centred at bx."""
    gap = abs((bx - side * br) - ax)
    k = clamp(1 - gap / (34 * U))
    if k <= 0.01: return
    neck = max(2.0, h * 0.42 * k * k)
    x0 = ax - side * h * 0.32
    x1 = bx - side * br * 0.45
    y0 = h / 2 * 0.96
    y1 = br * 0.96
    p = skia.Path()
    p.moveTo(x0, cy - y0)
    p.cubicTo(lerp(x0, x1, 0.45), cy - neck, lerp(x0, x1, 0.55), cy - neck, x1, cy - y1)
    p.lineTo(x1, cy + y1)
    p.cubicTo(lerp(x0, x1, 0.55), cy + neck, lerp(x0, x1, 0.45), cy + neck, x0, cy + y0)
    p.close()
    c.drawPath(p, P(0xFF000000, alpha))

def roll_text(c, s, x, y, size, w=600, color=0xFFFFFFFF, alpha=1.0, align='right'):
    text(c, s, x, y, size, w, color, alpha, align)

def ring(c, x, y, r, f, color=0xFFFFFFFF, alpha=1.0, width=2.4 * U, track_a=0.18, start=-90, sweep_sign=1):
    c.drawCircle(x, y, r, P(0xFFFFFFFF, alpha * track_a, width))
    if f > 0.001:
        c.drawArc(skia.Rect(x - r, y - r, x + r, y + r), start, sweep_sign * 360 * clamp(f), False, P(color, alpha, width))

def tick(c, x, y, size, t, color=0xFF4CD964, alpha=1.0):
    ringk = ease_out(span(t, 0, 0.45))
    rr = size / 2
    if ringk > 0:
        c.drawArc(skia.Rect(x - rr, y - rr, x + rr, y + rr), -90, 360 * ringk, False, P(color, alpha, 2.0 * U))
    tk = ease_out(span(t, 0.25, 0.65))
    if tk > 0:
        pts = [(x - rr * 0.42, y + rr * 0.02), (x - rr * 0.1, y + rr * 0.34), (x + rr * 0.45, y - rr * 0.3)]
        segs = [math.dist(pts[0], pts[1]), math.dist(pts[1], pts[2])]
        L = sum(segs) * tk
        p = skia.Path(); p.moveTo(*pts[0])
        if L <= segs[0]:
            f = L / segs[0]; p.lineTo(lerp(pts[0][0], pts[1][0], f), lerp(pts[0][1], pts[1][1], f))
        else:
            p.lineTo(*pts[1]); f = (L - segs[0]) / segs[1]
            p.lineTo(lerp(pts[1][0], pts[2][0], f), lerp(pts[1][1], pts[2][1], f))
        c.drawPath(p, P(color, alpha, 2.3 * U))

def album_art(c, x, y, s, rad, alpha=1.0):
    """Original album art: warm sunset gradient with a sun disc."""
    c.save()
    c.clipRRect(rrect(x - s / 2, y - s / 2, x + s / 2, y + s / 2, rad), skia.ClipOp.kIntersect, True)
    sh = skia.GradientShader.MakeLinear([(x, y - s / 2), (x, y + s / 2)], [0xFFFF7A59, 0xFFE0457B, 0xFF5B2A86], [0, 0.55, 1])
    c.drawRect(skia.Rect(x - s / 2, y - s / 2, x + s / 2, y + s / 2), skia.Paint(Shader=sh))
    c.drawCircle(x + s * 0.12, y + s * 0.05, s * 0.24, P(0xFFFFD27A, 0.95 * alpha))
    c.drawRect(skia.Rect(x - s / 2, y + s * 0.22, x + s / 2, y + s / 2), P(0xFF2B1650, 0.85 * alpha))
    c.restore()

ART_TINT = 0xFFFF8FA3

def wave(c, x, cy, w, maxh, t, color=ART_TINT, alpha=1.0, level=1.0):
    """5 bars that actually follow the soundtrack's kick (bass in the middle)."""
    bars = 5
    bw = w / (bars + (bars - 1) * 0.75)
    gap = bw * 0.75
    k = kick_env(t, 7.5)
    hat = math.exp(-((t * 2 + 0.5) % 1.0) * 10)
    for i in range(bars):
        dist = abs(i - 2)
        v = (k * (1.0 - 0.28 * dist) + hat * 0.25 * dist + 0.18 + 0.12 * math.sin(t * (5 + i) + i)) * level
        bh = max(bw, maxh * clamp(v, 0.15, 1.0))
        bx = x + i * (bw + gap)
        c.drawRRect(rrect(bx, cy - bh / 2, bx + bw, cy + bh / 2, bw / 2), P(color, alpha))
