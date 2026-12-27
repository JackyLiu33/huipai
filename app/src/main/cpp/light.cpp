// 光影：把线性画面变成看得见的照片，亮处不死白、暗处看得清。
// 做法是曝光融合（Mertens 2007，手机上的用法见 HDR+，Hasinoff 2016）：同一张画面假装用几种曝光各洗一张，
// 暗的那张管亮处，亮的那张管暗处，再按“哪张在这里曝光合适”拼起来。融合在缩小的亮度图上算，
// 得到的明暗变化用导向滤波带回原尺寸，细节一点不少，边缘也没有光晕。
#include "dark.h"

namespace dark {

Plane fuse(const Plane& y, float down, float up) {
    // 几种曝光，相邻的最多差 1.3 档，差太多融合出来会发灰
    std::vector<float> ev;
    const int nd = int(std::ceil(down / 1.3f)), nu = int(std::ceil(up / 1.3f));
    for (int i = -nd; i <= nu; ++i) ev.push_back(i < 0 ? down * float(i) / float(nd) : i > 0 ? up * float(i) / float(nu) : 0);
    const size_t n = ev.size();
    std::vector<Plane> e(n, Plane(y.w, y.h)), w = e;
    rows(y.h, lines(4 * y.w), [&](int a, int b) {
        for (size_t i = 0; i < n; ++i) {
            const float k = std::exp2(ev[i]), mid = std::min(.86f, .5f - (ev[i] < 0 ? .14f : .16f) * ev[i]);      // 暗的那几张只管亮处，亮处就该亮；亮的只管暗处，暗处还得比别处暗
            for (size_t j = size_t(a) * size_t(y.w); j < size_t(b) * size_t(y.w); ++j) { const float v = encode(y.v[j] * k), d = (v - mid) / .22f; e[i].v[j] = v; w[i].v[j] = exp2q(-.7213f * d * d) + 1e-5f; }
        }
        for (size_t j = size_t(a) * size_t(y.w); j < size_t(b) * size_t(y.w); ++j) { float s = 0; for (size_t i = 0; i < n; ++i) s += w[i].v[j]; for (size_t i = 0; i < n; ++i) w[i].v[j] /= s; }
    });
    const int depth = std::max(1, int(std::log2(float(std::min(y.w, y.h)))) - 2);
    std::vector<Plane> out;      // 各张的细节按分量加起来（拉普拉斯金字塔）
    for (size_t i = 0; i < n; ++i) for (int l = 0; l <= depth; ++l) {
        Plane &a = e[i], &m = w[i], next;
        if (l < depth) { next = shrink(a); const Plane g = grow(next, a.w, a.h); for (size_t j = 0; j < a.v.size(); ++j) a.v[j] -= g.v[j]; }
        if (i == 0) out.emplace_back(a.w, a.h);
        for (size_t j = 0; j < a.v.size(); ++j) out[size_t(l)].v[j] += a.v[j] * m.v[j];
        if (l < depth) { m = shrink(m); a = std::move(next); }
    }
    for (size_t l = size_t(depth); l > 0; --l) { const Plane g = grow(out[l], out[l - 1].w, out[l - 1].h); for (size_t j = 0; j < g.v.size(); ++j) out[l - 1].v[j] += g.v[j]; }
    return std::move(out[0]);
}

void light(Rgb& c, float gain, float down, float up, float contrast) {
    const int W = c[0].w, H = c[0].h, k = std::max(1, (std::max(W, H) + 1023) / 1024), w = (W + k - 1) / k, h = (H + k - 1) / k;
    // 亮度：颜色很浓的灯牌按亮度算会偏暗，掺一点最亮的那种颜色
    const auto key = [gain](float r, float g, float b) { return std::max(1e-6f, (.7f * (LUM[0] * r + LUM[1] * g + LUM[2] * b) + .3f * std::max({r, g, b})) * gain); };
    Plane y(w, h);
    rows(h, 8, [&](int a, int b) {
        for (int j = a; j < b; ++j) for (int i = 0; i < w; ++i) {
            float s = 0; int n = 0;
            for (int v = j * k; v < std::min(H, (j + 1) * k); ++v) for (int u = i * k; u < std::min(W, (i + 1) * k); ++u, ++n) s += key(c[0].at(u, v), c[1].at(u, v), c[2].at(u, v));
            y.at(i, j) = s / float(n);
        }
    });
    const Plane e = fuse(y, down, up);
    const Levels level(e, contrast);
    // 导向滤波：每一小片里，“要亮多少”是原来亮度的一次函数
    Plane x(w, h), p(w, h), xx(w, h), xp(w, h);
    for (size_t i = 0; i < x.v.size(); ++i) { x.v[i] = log2q(y.v[i] + 2e-3f); p.v[i] = log2q((decode(e.v[i]) + 2e-4f) / (y.v[i] + 2e-4f)); xx.v[i] = x.v[i] * x.v[i]; xp.v[i] = x.v[i] * p.v[i]; }
    const int r = std::max(2, std::max(w, h) / 90);
    x = box(x, r); p = box(p, r); xx = box(xx, r); xp = box(xp, r);
    Plane A(w, h), B(w, h);
    for (size_t i = 0; i < A.v.size(); ++i) { A.v[i] = (xp.v[i] - x.v[i] * p.v[i]) / (xx.v[i] - x.v[i] * x.v[i] + .06f); B.v[i] = p.v[i] - A.v[i] * x.v[i]; }
    A = box(A, r); B = box(B, r);

    rows(H, 16, [&](int a, int b) {
        auto la = zeros(w + 1), lb = zeros(w + 1), ga = zeros(W + 1), gb = zeros(W + 1);
        for (int j = a; j < b; ++j) {
            const float fy = std::max(0.f, (float(j) + .5f) / float(k) - .5f), ty = fy - std::floor(fy);
            const int y0 = std::min(int(fy), h - 1), y1 = std::min(y0 + 1, h - 1);
            for (int i = 0; i < w; ++i) { la[size_t(i)] = lerp(A.at(i, y0), A.at(i, y1), ty); lb[size_t(i)] = lerp(B.at(i, y0), B.at(i, y1), ty); }
            for (int i = 0; i < W; ++i) { const float fx = std::clamp((float(i) + .5f) / float(k) - .5f, 0.f, float(w - 1)); const int x0 = int(fx), x1 = std::min(x0 + 1, w - 1); const float tx = fx - float(x0); ga[size_t(i)] = lerp(la[size_t(x0)], la[size_t(x1)], tx); gb[size_t(i)] = lerp(lb[size_t(x0)], lb[size_t(x1)], tx); }
            float *R = c[0].row(j), *G = c[1].row(j), *L = c[2].row(j);
            for (int i = 0; i < W; ++i) {
                const float in = key(R[i], G[i], L[i]);
                const float o = level(encode(in * exp2q(ga[size_t(i)] * log2q(in + 2e-3f) + gb[size_t(i)])));
                float q = decode(o) / in * gain;
                // 颜色浓的东西，提亮以前先看它还剩多少余地：最亮的那种颜色顶到头了还硬提，就会发白、变淡
                const float top = std::max({R[i], G[i], L[i], 1e-6f}), want = top * q, sat = 1 - std::min({R[i], G[i], L[i]}) / top;
                if (want > .7f && q > gain) q *= lerp(1.f, std::max(gain * top, 1 - .3f * exp2q((.7f - want) * 4.8f)) / want, sat);
                float r_ = R[i] * q, g_ = G[i] * q, b_ = L[i] * q;
                // 颜色：到了最亮处慢慢回到白；超出屏幕能显示的，往灰里收，色相不变
                const float l = LUM[0] * r_ + LUM[1] * g_ + LUM[2] * b_, f = (o - .88f) * 8.3f, hot = f <= 0 ? 0.f : f >= 1 ? 1.f : f * f * (3 - 2 * f), s = 1 - .35f * hot;
                r_ = l + (r_ - l) * s; g_ = l + (g_ - l) * s; b_ = l + (b_ - l) * s;
                const float hi = std::max({r_, g_, b_, l + 1e-6f}), lo = std::min({r_, g_, b_, l - 1e-6f}), m = std::min(1.f, l), z = std::min({1.f, (1 - m) / (hi - l), l / (l - lo)});
                R[i] = encode(m + (r_ - l) * z); G[i] = encode(m + (g_ - l) * z); L[i] = encode(m + (b_ - l) * z);
            }
        }
    });
}

std::array<float, 2> relight(uint8_t* rgba, int w, int h, int stride, const std::array<float, 4>& subject, bool face) {
    Rgb c{Plane(w, h), Plane(w, h), Plane(w, h)};
    std::array<float, 256> table{};
    for (size_t i = 0; i < 256; ++i) table[i] = decode(float(i) / 255);
    std::array<std::atomic<int>, 256> count{}, mine{};
    const int x0 = int(subject[0] * float(w)), x1 = int(subject[2] * float(w)), y0 = int(subject[1] * float(h)), y1 = int(subject[3] * float(h));
    rows(h, 32, [&](int a, int b) {
        std::array<int, 256> n{}, m{};
        for (int y = a; y < b; ++y) { const uint8_t* p = rgba + size_t(y) * size_t(stride); for (int x = 0; x < w; ++x, p += 4) {
            for (size_t k = 0; k < 3; ++k) c[k].at(x, y) = table[p[k]];
            const size_t l = size_t((54 * p[0] + 183 * p[1] + 19 * p[2]) >> 8);
            ++n[l]; if (y >= y0 && y < y1 && x >= x0 && x < x1) ++m[l];
        } }
        for (size_t i = 0; i < 256; ++i) { count[i] += n[i]; mine[i] += m[i]; }
    });
    // 亮处：发白的占多少，占得越多压得越多。暗处：看要拍的那块够不够亮，不看黑的有多少——黑的东西本来就该黑，硬提就发灰
    int hot = 0;
    for (size_t i = 237; i < 256; ++i) hot += count[i];
    long half = 0;
    for (auto& i : mine) half += i;
    size_t mid = 0;
    for (long s = 0; mid < 255 && (s += mine[mid]) * 2 < half;) ++mid;
    const float down = 1.2f * smooth(.004f, .05f, float(hot) / (float(w) * float(h))), up = face ? std::clamp(.8f * std::log2(.24f / decode(float(mid) / 255)), 0.f, 1.5f) : 1.2f * smooth(.34f, .14f, float(mid) / 255);
    if (down + up < .1f) return {0, 0};
    light(c, 1, std::max(.05f, down), std::max(.05f, up), .12f);      // 照片出相机时已经加过反差了，少加一点
    rows(h, 32, [&](int a, int b) { for (int y = a; y < b; ++y) { uint8_t* p = rgba + size_t(y) * size_t(stride); for (int x = 0; x < w; ++x, p += 4) for (size_t k = 0; k < 3; ++k) p[k] = uint8_t(c[k].at(x, y) * 255 + .5f); } });
    return {down, up};
}

}  // namespace dark
