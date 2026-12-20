import sys, subprocess, os, time
import skia
from s55 import frame, SCENES, W, H, FPS

def draw(t):
    surf = skia.Surface(W, H)
    c = surf.getCanvas()
    frame(c, t)
    return surf

if sys.argv[1] == 'stills':
    os.makedirs("stills55", exist_ok=True)
    for ts in sys.argv[2:]:
        t = float(ts)
        draw(t).makeImageSnapshot().save(f'stills55/t{t:05.2f}.jpg', skia.kJPEG, 90)
    print('ok')
elif sys.argv[1] == 'scene':
    idx = int(sys.argv[2])
    a, b, _ = SCENES[idx]
    n0, n1 = round(a * FPS), round(b * FPS)
    tmp = f'parts55/scene{idx:02d}.tmp.mp4'
    os.makedirs("parts55", exist_ok=True)
    p = subprocess.Popen(['ffmpeg', '-v', 'error', '-y', '-f', 'rawvideo', '-pix_fmt', 'bgra', '-s', f'{W}x{H}', '-r', str(FPS), '-i', '-',
                          '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '16', '-pix_fmt', 'yuv420p', '-r', str(FPS), tmp], stdin=subprocess.PIPE)
    t0 = time.time()
    surf = skia.Surface(W, H)
    for n in range(n0, n1):
        c = surf.getCanvas()
        c.save(); frame(c, n / FPS); c.restore()
        p.stdin.write(surf.makeImageSnapshot().tobytes())
    p.stdin.close(); rc = p.wait()
    if rc == 0: os.replace(tmp, f'parts55/scene{idx:02d}.mp4')
    print(idx, n1 - n0, 'frames', round(time.time() - t0, 1), 's', 'rc', rc)
