"""拿一张真手机拍的 DNG，造出一组手持连拍，给 dark 试：burst.py 源.dng 出到哪 [张数=8] [少曝几档=2] [正常曝光的感光度=300]
当真实景物用的是 DNG 本身，所以挑暗处干净的。要 pip install rawpy tifffile opencv-python-headless"""
import os, sys, cv2, numpy as np, rawpy, tifffile

CFA = [[0, 1, 1, 2], [1, 0, 2, 1], [1, 2, 0, 1], [2, 1, 1, 0]]      # RGGB GRBG GBRG BGGR，和 Camera2 的编号一样
WHITE, BLACK = 1023, 64


def load(path):
    """归一化的感光数据、色彩排列、颜色标定。"""
    r = rawpy.imread(path)
    x = r.raw_image_visible.astype(np.float32)
    kind = [[0, 1, 2, 1][r.raw_pattern[i // 2][i % 2]] for i in range(4)]
    black = r.black_level_per_channel
    for i in range(4):
        b = black[r.raw_pattern[i // 2][i % 2]]
        x[i // 2::2, i % 2::2] = (x[i // 2::2, i % 2::2] - b) / (r.white_level - b)
    with tifffile.TiffFile(path) as t:
        tags = t.pages[0].tags
        ratio = lambda c: [a / b for a, b in zip(tags[c].value[::2], tags[c].value[1::2])] if c in tags else [0] * 9
        code = lambda c: tags[c].value if c in tags else 21
        return np.clip(x, 0, 1), CFA.index(kind), ratio(50728), [ratio(c) for c in (50721, 50722, 50964, 50965)], [code(50778), code(50779)]


def scene(x, cfa, neutral):
    """每个点三种颜色都有的“真实景物”（还没做白平衡）。"""
    y = x.copy()
    for i in range(4): y[i // 2::2, i % 2::2] /= neutral[CFA[cfa][i]]
    k = min(65535 / max(y.max(), 1e-6), 65535 / 4)
    code = [cv2.COLOR_BayerBG2RGB_EA, cv2.COLOR_BayerGB2RGB_EA, cv2.COLOR_BayerGR2RGB_EA, cv2.COLOR_BayerRG2RGB_EA][cfa]
    return cv2.cvtColor(np.clip(y * k, 0, 65535).astype(np.uint16), code).astype(np.float32) / k * np.array(neutral, np.float32)


def shoot(s, cfa, down, noise, rng, shift, turn):
    """拍一张：手抖、少曝光、噪点、量化。"""
    h, w = s.shape[:2]
    m = cv2.getRotationMatrix2D((w / 2, h / 2), turn, 1)
    m[:, 2] += shift
    s = cv2.warpAffine(s, m, (w, h), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_REFLECT)
    x = np.empty((h, w), np.float32)
    for i in range(4): x[i // 2::2, i % 2::2] = s[i // 2::2, i % 2::2, CFA[cfa][i]]
    x = np.minimum(np.maximum(x, 0) * 2.0 ** -down, 3)
    x += rng.standard_normal(x.shape, dtype=np.float32) * np.sqrt(noise[0] * x + noise[1])
    return np.clip(np.round(x * (WHITE - BLACK) + BLACK), 0, WHITE).astype(np.uint16)


if __name__ == '__main__':
    src, out = sys.argv[1:3]
    n, down, iso = [f(v) for f, v in zip((int, float, float), sys.argv[3:] + ['8', '2', '300'][len(sys.argv) - 3:])]
    x, cfa, neutral, color, lamp = load(src)
    s = scene(x, cfa, neutral)
    s *= .12 / np.median(s[..., 1])
    iso = max(50, iso * 2 ** -down)                                    # 先降感光度，降到底再缩短快门
    noise = 8e-5 * iso / 100, .6e-6 * (iso / 100) ** 1.7 + 2.5e-7
    rng = np.random.default_rng(1)
    at = np.zeros(2)
    os.makedirs(out, exist_ok=True)
    names = [f'{os.path.abspath(out)}/{i}.raw' for i in range(n)]
    for name in names:
        shoot(s, cfa, down, noise, rng, at, float(rng.normal(0, .03))).tofile(name)
        at += rng.normal(0, 3, 2)
    h, w = x.shape
    with open(f'{out}/meta.txt', 'w') as f:
        for line in [[w, h, cfa], [BLACK] * 4, [WHITE], neutral, noise, *color, lamp, [n], names]: print(*line, file=f)
