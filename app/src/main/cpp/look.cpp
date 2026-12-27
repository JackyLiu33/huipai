// 调色：加一点明暗的层次，照着一张色表把每种颜色换成另一种，再撒一点胶片颗粒、把主角四周压暗一点。
#include "dark.h"

namespace dark {

void grade(uint8_t* rgba, int w, int h, int stride, const float* lut, float grain, float corner, std::array<float, 2> at, float depth) {
    constexpr int N = LOOK, T = 256;
    // 层次：先看每一大片有多亮（缩小了再糊开）
    const int s = std::max(1, std::max(w, h) / 256);
    Plane base((w + s - 1) / s, (h + s - 1) / s);
    if (depth > 0) {
        rows(base.h, 8, [&](int a, int b) {
            for (int j = a; j < b; ++j) for (int i = 0; i < base.w; ++i) {
                int sum = 0, n = 0;
                for (int y = j * s; y < std::min(h, (j + 1) * s); ++y) { const uint8_t* p = rgba + size_t(y) * size_t(stride) + size_t(i * s) * 4; for (int x = i * s; x < std::min(w, (i + 1) * s); ++x, p += 4, ++n) sum += 77 * p[0] + 150 * p[1] + 29 * p[2]; }
                base.at(i, j) = float(sum) / (65280.f * float(n));
            }
        });
        base = gauss(std::move(base), .04f * float(std::max(base.w, base.h)));
    }
    // 颗粒：先做一块不重样的小图，大小跟着照片走，放大看是一颗一颗的，不是电视雪花
    std::vector<float> dust(size_t(T) * T);
    uint32_t seed = 7;
    const auto dice = [&] { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return float(seed >> 8) / float(1 << 24) - .5f; };
    for (float& v : dust) v = dice() + dice() + dice();
    const float cell = 1300.f / float(std::max(w, h)), far = 4.f / float(w * w + h * h);
    rows(h, 16, [&](int a, int b) {
        for (int y = a; y < b; ++y) {
            uint8_t* p = rgba + size_t(y) * size_t(stride);
            const float gy = float(y) * cell, ty = gy - std::floor(gy), dy = float(y) - at[1] * float(h);
            const float *up = dust.data() + size_t(int(gy) % T) * T, *down = dust.data() + size_t((int(gy) + 1) % T) * T;
            for (int x = 0; x < w; ++x, p += 4) {
                float deep = float(N - 1) / 255;
                if (depth > 0) {
                    const float v = float(77 * p[0] + 150 * p[1] + 29 * p[2]) / 65280, d = v - look(base, (float(x) + .5f) / float(s) - .5f, (float(y) + .5f) / float(s) - .5f);
                    // 最亮最暗的地方少动，免得糊成一片；本来就暗的（眼珠、头发）不许再压，压了眼睛就成了两个黑洞
                    deep *= std::clamp(1 + depth * d * (d < 0 ? smooth(.05f, .35f, v) : 1.f) * (.3f + 2.8f * v * (1 - v)) / std::max(v, .02f), .6f, 1.6f);
                }
                const float r = std::min(float(N - 1), float(p[0]) * deep), g = std::min(float(N - 1), float(p[1]) * deep), l = std::min(float(N - 1), float(p[2]) * deep);
                const int i = std::min(int(r), N - 2), j = std::min(int(g), N - 2), k = std::min(int(l), N - 2);
                const float fr = r - float(i), fg = g - float(j), fb = l - float(k);
                const float* c = lut + ((k * N + j) * N + i) * 3;
                std::array<float, 3> o;
                for (int z = 0; z < 3; ++z) {
                    const auto line = [&](int at) { return lerp(c[at + z], c[at + 3 + z], fr); };
                    o[size_t(z)] = lerp(lerp(line(0), line(N * 3), fg), lerp(line(N * N * 3), line((N * N + N) * 3), fg), fb);
                }
                const float gx = float(x) * cell, tx = gx - std::floor(gx), dx = float(x) - at[0] * float(w), d = std::min(1.2f, (dx * dx + dy * dy) * far);
                const size_t u = size_t(int(gx) % T), v = (u + 1) % T;
                const float lum = std::clamp(.3f * o[0] + .59f * o[1] + .11f * o[2], 0.f, 1.f), add = grain * lerp(lerp(up[u], up[v], tx), lerp(down[u], down[v], tx), ty) * (.25f + 3 * lum * (1 - lum)), dim = 1 - corner * d * d;
                const float mix = .06711056f * float(x) + .00583715f * float(y), dither = 52.9829189f * (mix - std::floor(mix));      // 天空这种慢慢变的颜色，不会分成一条一条
                for (size_t z = 0; z < 3; ++z) p[z] = uint8_t(std::clamp((o[z] * dim + add) * 255 + dither - std::floor(dither), 0.f, 255.f));
            }
        }
    });
}

void mirror(uint8_t* rgba, int w, int h, int stride) {
    rows(h, 64, [&](int a, int b) { for (int y = a; y < b; ++y) { auto* p = reinterpret_cast<uint32_t*>(rgba + size_t(y) * size_t(stride)); std::reverse(p, p + w); } });
}

}  // namespace dark
