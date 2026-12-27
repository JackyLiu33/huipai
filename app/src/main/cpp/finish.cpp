// 收尾：去噪点、锐化。
#include "dark.h"

namespace dark {

/// 一行里每个点在 Noise 的小格子图上取值（双线性）。u：这一层一个点等于原始数据的几个点。
static void spread(const Plane& s, float u, int y, int w, std::vector<float>& o) {
    const float fy = std::clamp((float(y) + .5f) * u / GRID - .5f, 0.f, float(s.h - 1)), ty = fy - std::floor(fy);
    const float *p = s.row(int(fy)), *q = s.row(std::min(int(fy) + 1, s.h - 1));
    for (int x = 0; x < w; ++x) {
        const float fx = std::clamp((float(x) + .5f) * u / GRID - .5f, 0.f, float(s.w - 1));
        const int i = int(fx), j = std::min(i + 1, s.w - 1);
        const float t = fx - float(i);
        o[size_t(x)] = lerp(lerp(p[i], p[j], t), lerp(q[i], q[j], t), ty);
    }
}

/// 去噪点（线性）。把画面拆成由细到粗好几层，每一层里起伏比噪点大得多的是真东西，留着；和噪点差不多的就压平。
/// 噪点有多大是照实量的算出来的，所以亮处的纹理不动，只收拾暗处。颜色的噪点看着更难受，压得更狠。
/// 返回各处有多少把握（0..1，格子和 Noise 一样），锐化时用。
Plane clean(Rgb& c, const Noise& n, int k) {
    constexpr float HARD = 1.2f, TINT = 1.8f;      // 亮度、颜色各压多狠
    constexpr size_t DEEP = 6;
    const int w = c[0].w, h = c[0].h;
    // 各层里还剩多少噪点，拿白噪点量出来的（tools/lab/noise.cpp）。放得越大，噪点越往粗的层里跑
    const float f = n.tight - 1.9f;
    const std::array<float, DEEP> part = std::array<std::array<float, DEEP>, 3>{{{.8f + .28f * f, .095f, .019f, .0047f, .0012f, .0003f}, {.63f + .33f * f, .18f, .041f, .0105f, .0026f, .00066f}, {.59f + .34f * f, .28f, .071f, .018f, .0046f, .00115f}}}[size_t(k - 2)];
    const float floor = 2 * std::sqrt(quantile(n.b[0].v, .5f));      // 比这还暗的地方，颜色已经说不准了

    /// 压第 i 层，直接改在 v 上：v 减去 low 放大的是这一层的起伏，压好以后加到 base 放大的上面。
    /// which：0 亮度，1、2 颜色；算颜色时 bright 是这里的亮度。
    const auto tame = [&](Plane& v, const Plane& low, const Plane& base, const Plane* bright, size_t i, size_t which) {
        Plane e(low.w, low.h);      // 起伏有多大
        rows(e.h, lines(6 * e.w), [&](int a, int b) {
            auto l = zeros(v.w), d = zeros(v.w + 2);
            for (int y = a; y < b; ++y) {
                float* q = e.row(y);
                for (int j = -1; j <= 1; ++j) {
                    const int yy = std::clamp(2 * y + j, 0, v.h - 1);
                    const float *p = v.row(yy), t = j ? .0625f : .125f;
                    grow(low, yy, v.w, l.data());
                    for (int x = 0; x < v.w; ++x) d[size_t(x + 1)] = (p[x] - l[size_t(x)]) * (p[x] - l[size_t(x)]);
                    d[0] = d[1]; d[size_t(v.w + 1)] = d[size_t(v.w)];
                    for (int x = 0; x < e.w; ++x) q[x] += t * (d[size_t(2 * x)] + 2 * d[size_t(2 * x + 1)] + d[size_t(std::min(2 * x + 2, v.w + 1))]);
                }
            }
        });
        e = box(e, 1);
        const float u = float(2 << i) / float(k), much = (which ? TINT : HARD) * part[i];
        rows(v.h, lines(v.w), [&](int a, int b) {
            auto l = zeros(v.w), o = l, m = l, na = l, nb = l;
            for (int y = a; y < b; ++y) {
                grow(low, y, v.w, l.data()); grow(base, y, v.w, o.data()); grow(e, y, v.w, m.data());
                spread(n.a[which], u, y, v.w, na); spread(n.b[which], u, y, v.w, nb);
                float* p = v.row(y);
                const float* q = bright ? bright->row(y) : l.data();
                for (int x = 0; x < v.w; ++x) {
                    const auto j = size_t(x);
                    const float t = std::max(0.f, q[x]), s = which ? 1 / (t + floor) : 1.f, full = which ? 1 + std::max(0.f, l[j]) : 1.f;      // 红的东西，红色的噪点也多
                    const float v = na[j] * t * full + nb[j], dim = 1 + v / (v + .1f * t * t);      // 噪点快赶上亮度的地方，本来也看不见纹理，多压一点
                    p[x] = o[j] + (p[x] - l[j]) * std::max(0.f, 1 - much * dim * v * s * s / (std::max(0.f, m[j]) + 1e-12f));
                }
            }
        });
    };

    std::array<Plane, DEEP + 1> y, to;      // 亮度：原来的、压好的，由细到粗。最细的一层最大，直接改在 y[0] 上，省一份内存
    y[0] = Plane(w, h);
    rows(h, lines(w), [&](int a, int b) { for (size_t i = size_t(a) * size_t(w); i < size_t(b) * size_t(w); ++i) y[0].v[i] = LUM[0] * c[0].v[i] + LUM[1] * c[1].v[i] + LUM[2] * c[2].v[i]; });
    for (size_t i = 1; i <= DEEP; ++i) to[i] = y[i] = shrink(y[i - 1]);
    for (size_t i = DEEP - 1; i > 0; --i) tame(to[i], y[i + 1], to[i + 1], nullptr, i, 0);

    // 颜色：缩一半算，除掉亮度再压，这样小黑点还是黑的，不会染上旁边的颜色
    std::array<Plane, 2> tone;
    for (size_t t = 0; t < 2; ++t) {
        std::array<Plane, DEEP + 1> q;
        q[1] = shrink(c[2 * t]);
        for (size_t i = 0; i < q[1].v.size(); ++i) q[1].v[i] = (q[1].v[i] - y[1].v[i]) / (std::max(0.f, to[1].v[i]) + floor);
        for (size_t i = 2; i <= DEEP; ++i) q[i] = shrink(q[i - 1]);
        tone[t] = q[DEEP];
        for (size_t i = DEEP - 1; i > 0; --i) { Plane v = q[i]; tame(v, q[i + 1], tone[t], &to[i], i, t + 1); tone[t] = std::move(v); }
    }

    tame(y[0], y[1], to[1], nullptr, 0, 0);
    rows(h, 16, [&](int a, int b) {
        auto u = zeros(w), v = zeros(w);
        for (int j = a; j < b; ++j) {
            grow(tone[0], j, w, u.data()); grow(tone[1], j, w, v.data());
            float *r = c[0].row(j), *g = c[1].row(j), *l = c[2].row(j);
            const float* q = y[0].row(j);
            for (int x = 0; x < w; ++x) {
                const float e = std::max(0.f, q[x]), s = e + floor, du = u[size_t(x)] * s, dv = v[size_t(x)] * s;
                r[x] = std::max(0.f, e + du); l[x] = std::max(0.f, e + dv); g[x] = std::max(0.f, e - (LUM[0] * du + LUM[2] * dv) / LUM[1]);
            }
        }
    });

    // 亮度比噪点大多少倍，就有多少把握
    Plane sure = n.a[0];
    for (int j = 0; j < sure.h; ++j) for (int i = 0; i < sure.w; ++i) {
        const float l = std::max(1e-6f, to[5].at(std::min((2 * i + 1) * to[5].w / (2 * sure.w), to[5].w - 1), std::min((2 * j + 1) * to[5].h / (2 * sure.h), to[5].h - 1)));
        sure.at(i, j) = 1 / (1 + 60 * part[0] * (n.a[0].at(i, j) * l + n.b[0].at(i, j)) / (l * l));
    }
    return sure;
}

/// 锐化。sure 是各处有多少把握（噪点多的地方就不锐化），不碰细小的颗粒，也不让边缘冒白边。
void finish(Rgb& c, const Plane& sure, int k) {
    const int w = c[0].w, h = c[0].h;
    const float much = .8f * float(k) - .75f;      // 和理想的相机比出来的：放得越大，要补得越多
    Plane y(w, h);
    rows(h, lines(w), [&](int a, int b) { for (size_t i = size_t(a) * size_t(w); i < size_t(b) * size_t(w); ++i) y.v[i] = LUM[0] * c[0].v[i] + LUM[1] * c[1].v[i] + LUM[2] * c[2].v[i]; });
    rows(h, 16, [&](int a, int b) {
        auto t = zeros(w), v = t;
        for (int j = a; j < b; ++j) {
            spread(sure, 2 / float(k), j, w, t);
            const auto at = [&](int i) { return y.row(std::clamp(j + i, 0, h - 1)); };
            const float *p = at(0), *u = at(-1), *d = at(1), *uu = at(-2), *dd = at(2);
            for (int x = 0; x < w; ++x) v[size_t(x)] = .375f * p[x] + .25f * (u[x] + d[x]) + .0625f * (uu[x] + dd[x]);
            float *r = c[0].row(j), *g = c[1].row(j), *l = c[2].row(j);
            for (int x = 2; x < w - 2; ++x) {
                const float* q = v.data() + x;
                const float e = p[x] - (.375f * q[0] + .25f * (q[-1] + q[1]) + .0625f * (q[-2] + q[2])), s = e * e * e / (e * e + 1.2e-5f);
                const float lo = std::min({p[x - 1], p[x], p[x + 1], u[x], d[x]}), hi = std::max({p[x - 1], p[x], p[x + 1], u[x], d[x]}), gap = hi - lo, m = .012f + std::min(.6f * gap, .06f + .12f * gap);      // 细小的纹理放开了补，很硬的边只补一点，免得镶黑边、白边
                const float o = std::clamp(p[x] + much * t[size_t(x)] * s, lo - m, hi + m) - p[x];
                r[x] = std::clamp(r[x] + o, 0.f, 1.f); g[x] = std::clamp(g[x] + o, 0.f, 1.f); l[x] = std::clamp(l[x] + o, 0.f, 1.f);
            }
        }
    });
}

}  // namespace dark
