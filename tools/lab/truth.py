"""知道标准答案的画质测试：把一张真手机的 DNG 当成比感光元件细一倍的景物，造一组手持连拍，洗出来和景物本身比。
造：  truth.py make 源.dng 出到哪 [感光度=100] [少曝几档=2] [右下角暗到十的负几次方=0]
洗：  dark 出到哪/meta.txt 甲.ppm 出到哪/preview.ppm down=2      dark 出到哪/truth.txt 准.ppm 出到哪/preview.ppm down=2 k=2
打分：truth.py score 准.ppm 甲.ppm 乙.ppm …
粗细那几栏是“有多像／对比度剩几成”，单位是感光元件上每个点几个周期，0.5 以上是连拍多出来的细节；明暗那几栏是和标准答案差多少级（亮度／颜色）。"""
import os, sys, cv2, numpy as np
import burst

N = 256
BANDS = (.1, .25), (.25, .4), (.4, .5), (.5, .6), (.6, .7), (.7, .85)
TONES = (0, 25), (25, 60), (60, 110), (110, 170), (170, 235)


def make(src, out, iso=100., down=2., dark=0.):
    x, cfa, neutral, color, lamp = burst.load(src)
    s = burst.scene(x, cfa, neutral)
    s *= .12 / np.median(s[..., 1])
    h, w = s.shape[0] // 8 * 4, s.shape[1] // 8 * 4
    s = s[:2 * h, :2 * w]
    v, u = np.mgrid[0:2 * h, 0:2 * w].astype(np.float32)
    d = np.clip(((u / w / 2 - .55) / .45 + (v / h / 2 - .45) / .55) / 1.6, 0, 1)
    s *= (10 ** (-dark * d * d * (3 - 2 * d)))[..., None]
    iso = max(50, iso * 2 ** -down)
    noise = 8e-5 * iso / 100, .6e-6 * (iso / 100) ** 1.7 + 2.5e-7
    rng = np.random.default_rng(3)
    os.makedirs(out, exist_ok=True)
    seen = cv2.GaussianBlur(s, (0, 0), .7)                    # 镜头本身的模糊
    at = np.zeros(2)
    for i in range(8):
        m = cv2.getRotationMatrix2D((w, h), float(rng.normal(0, .03)) if i else 0, 1)
        m[:, 2] += at * 2
        t = cv2.resize(cv2.warpAffine(seen, m, (2 * w, 2 * h), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_REFLECT), (w, h), interpolation=cv2.INTER_AREA)
        burst.shoot(t, cfa, down, noise, rng, np.zeros(2), 0.).tofile(f'{out}/{i}.raw')
        at += rng.normal(0, 3, 2)
    white, black = burst.WHITE, burst.BLACK
    burst.WHITE, burst.BLACK = white * 32, black * 32         # 标准答案：不加噪点，明暗分得更细，免得暗处全是零
    burst.shoot(s, cfa, down, (0, 0), rng, np.zeros(2), 0.).tofile(f'{out}/truth.raw')
    for name, k, n, files in ('meta', 1, noise, [f'{i}.raw' for i in range(8)]), ('truth', 32, (1e-6, 1e-9), ['truth.raw']):
        with open(f'{out}/{name}.txt', 'w') as f:
            for line in [[w, h, cfa] if k == 1 else [2 * w, 2 * h, cfa], [black * k] * 4, [white * k], neutral, n, *color, lamp, [len(files)], files]: print(*line, file=f)
    m = np.array(color[0]).reshape(3, 3) @ np.array([[.4124, .3576, .1805], [.2126, .7152, .0722], [.0193, .1192, .9505]])
    m = np.linalg.inv(m)
    p = np.clip(cv2.resize(s / np.array(neutral, np.float32), (64, 48), interpolation=cv2.INTER_AREA) @ (m / m.sum(1, keepdims=True)).T, 0, None)
    open(f'{out}/preview.ppm', 'wb').write(b'P6\n64 48\n255\n' + (255 * (1 - np.exp(-1.6 * p)) ** (1 / 2.2) + .5).astype(np.uint8).tobytes())


def tiles(a): return [a[y:y + N, x:x + N] for y in range(N // 2, a.shape[0] - 3 * N // 2, N) for x in range(N // 2, a.shape[1] - 3 * N // 2, N)]


def score(truth, *files):
    rgb = lambda f: cv2.imread(f).astype(np.float32)
    grey = lambda a: a @ np.array([.0722, .7152, .2126], np.float32)
    t = rgb(truth)
    T = tiles(grey(t))
    hann = cv2.createHanningWindow((N, N), cv2.CV_32F)
    f = np.fft.fftfreq(N)
    r = 2 * np.hypot(*np.meshgrid(f, f))
    print(' ' * 24, '  '.join(f'{a:.2f}-{b:.2f}' for a, b in BANDS), ' |', '  '.join(f'{a:3d}-{b:3d}' for a, b in TONES))
    for name in files:
        a = cv2.resize(rgb(name), (t.shape[1], t.shape[0]), interpolation=cv2.INTER_LANCZOS4)
        spec, ref, off = [], [], []
        for p, q in zip(tiles(grey(a)), T):                    # 每一小块先对齐：洗的时候可能拿第二张当底
            (dx, dy), sure = cv2.phaseCorrelate(q, p, hann)
            if sure < .1 or abs(dx) + abs(dy) > 30: continue
            off.append((dx, dy))
            spec.append(np.fft.fft2((p - p.mean()) * hann) * np.exp(2j * np.pi * (f[None] * dx + f[:, None] * dy))); ref.append(np.fft.fft2((q - q.mean()) * hann))
        A, B = np.array(spec), np.array(ref)
        row = []
        for lo, hi in BANDS:
            m = (r >= lo) & (r < hi)
            c, bb = (A[:, m] * B[:, m].conj()).real.sum(), (abs(B[:, m]) ** 2).sum()
            row.append(f'{c / np.sqrt((abs(A[:, m]) ** 2).sum() * bb):4.2f}/{c / bb:4.2f}')
        dx, dy = np.median(off, 0)
        d = cv2.warpAffine(a, np.float32([[1, 0, -dx], [0, 1, -dy]]), a.shape[1::-1], borderMode=cv2.BORDER_REPLICATE) - t
        d -= cv2.GaussianBlur(d, (0, 0), 40)
        y, l = grey(d), cv2.GaussianBlur(grey(t), (0, 0), 4)
        flat = cv2.GaussianBlur((grey(t) - cv2.GaussianBlur(grey(t), (0, 0), 2)) ** 2, (0, 0), 6) < 4      # 只看平的地方，那里的差别就是噪点
        tone = [f'{y[m].std():3.1f}/{(d - y[..., None])[m].std():3.1f}' if (m := flat & (l >= lo) & (l < hi)).sum() > 5000 else '   -   ' for lo, hi in TONES]
        print(f'{os.path.basename(name):24s}', '  '.join(row), ' |', '  '.join(tone))


if __name__ == '__main__':
    if sys.argv[1] == 'make': make(*sys.argv[2:4], *map(float, sys.argv[4:]))
    else: score(*sys.argv[2:])
