// 收尾：去彩色噪点、去噪点、锐化。
#include "dark.h"

namespace dark {

/// 彩色噪点（线性）：颜色只在亮度相近的地方互相抹平，缩一半算，两遍，第二遍看得更远。
void quiet(Rgb& c, float noise) {
    const int w = c[0].w, h = c[0].h, w2 = (w + 1) / 2, h2 = (h + 1) / 2;
    const Plane r2 = half(c[0]), g2 = half(c[1]), b2 = half(c[2]);
    Plane y(w2, h2), u(w2, h2), v(w2, h2);
    rows(h2, 32, [&](int a, int b) {
        for (size_t i = size_t(a) * size_t(w2); i < size_t(b) * size_t(w2); ++i) {
            const float l = LUM[0] * r2.v[i] + LUM[1] * g2.v[i] + LUM[2] * b2.v[i];
            y.v[i] = std::sqrt(std::max(l, 0.f)); u.v[i] = r2.v[i] - l; v.v[i] = b2.v[i] - l;      // 开方以后，亮处暗处的噪点一样大
        }
    });
    const float s = .02f + 3 * noise, k2 = .5f / (s * s);
    for (int step = 1; step <= 2; ++step) {
        Plane nu(w2, h2), nv(w2, h2);
        rows(h2, 16, [&](int a, int b) {
            auto su = zeros(w2), sv = zeros(w2), sw = zeros(w2);
            for (int j = a; j < b; ++j) {
                std::fill(su.begin(), su.end(), 0.f); std::fill(sv.begin(), sv.end(), 0.f); std::fill(sw.begin(), sw.end(), 0.f);
                const float* m = y.row(j);
                for (int dy = -2; dy <= 2; ++dy) {
                    const int q = std::clamp(j + dy * step, 0, h2 - 1);
                    const float *yr = y.row(q), *ur = u.row(q), *vr = v.row(q);
                    for (int dx = -2; dx <= 2; ++dx) {
                        const float g = std::exp(-.125f * float(dx * dx + dy * dy));
                        const int o = dx * step, x0 = std::max(0, -o), x1 = std::min(w2, w2 - o);
                        for (int x = x0; x < x1; ++x) {
                            const float d = yr[x + o] - m[x], t = 1 + d * d * k2, wt = g / (t * t);
                            su[size_t(x)] += wt * ur[x + o]; sv[size_t(x)] += wt * vr[x + o]; sw[size_t(x)] += wt;
                        }
                    }
                }
                float *pu = nu.row(j), *pv = nv.row(j);
                for (int x = 0; x < w2; ++x) { pu[x] = su[size_t(x)] / sw[size_t(x)]; pv[x] = sv[size_t(x)] / sw[size_t(x)]; }
            }
        });
        u = std::move(nu); v = std::move(nv);
    }
    constexpr float keep = .25f;   // 留一点原来的颜色细节
    rows(h, 16, [&](int a, int b) {
        auto ru = zeros(w2), rv = zeros(w2);
        for (int j = a; j < b; ++j) {
            const float fy = std::max(0.f, float(j) * .5f - .25f), ty = fy - std::floor(fy);
            const int y0 = std::min(int(fy), h2 - 1), y1 = std::min(y0 + 1, h2 - 1);
            for (int x = 0; x < w2; ++x) { ru[size_t(x)] = lerp(u.at(x, y0), u.at(x, y1), ty); rv[size_t(x)] = lerp(v.at(x, y0), v.at(x, y1), ty); }
            float *r = c[0].row(j), *g = c[1].row(j), *bl = c[2].row(j);
            for (int x = 0; x < w; ++x) {
                const int m = x >> 1, n = std::clamp(m + (x & 1 ? 1 : -1), 0, w2 - 1);
                const float l = LUM[0] * r[x] + LUM[1] * g[x] + LUM[2] * bl[x];
                const float nu = lerp(.75f * ru[size_t(m)] + .25f * ru[size_t(n)], r[x] - l, keep), nv = lerp(.75f * rv[size_t(m)] + .25f * rv[size_t(n)], bl[x] - l, keep);
                r[x] = l + nu; bl[x] = l + nv; g[x] = l - (LUM[0] * nu + LUM[2] * nv) / LUM[1];
            }
        }
    });
}

/// 画面里噪点有多大：每 32×32 一块取中位数，再取偏低的那几块，免得把纹理当噪点。
static float grain(const Plane& y) {
    std::vector<float> all;
    for (int j = 1; j + 32 < y.h - 1; j += 32) for (int i = 1; i + 32 < y.w - 1; i += 32) {
        std::vector<float> d;
        for (int q = j; q < j + 32; q += 4) for (int x = i; x < i + 32; x += 4) d.push_back(std::abs(y.at(x, q) - .25f * (y.at(x - 1, q) + y.at(x + 1, q) + y.at(x, q - 1) + y.at(x, q + 1))));
        all.push_back(quantile(std::move(d), .5f));
    }
    return all.empty() ? 0 : quantile(std::move(all), .2f) * 1.326f;
}

/// 亮度去噪（5×5，只和差不多亮的点平均），再锐化。锐化不碰噪点，也不让边缘冒白边。
void finish(Rgb& c) {
    const int w = c[0].w, h = c[0].h;
    Plane y(w, h), q(w, h);
    rows(h, 32, [&](int a, int b) { for (size_t i = size_t(a) * size_t(w); i < size_t(b) * size_t(w); ++i) y.v[i] = LUM[0] * c[0].v[i] + LUM[1] * c[1].v[i] + LUM[2] * c[2].v[i]; });
    const float n = grain(y), k2 = .5f / (4.8f * n * n + 1e-7f), mix = .55f * smooth(.001f, .006f, n);
    rows(h, 16, [&](int a, int b) {
        auto s = zeros(w), t = zeros(w);
        for (int j = a; j < b; ++j) {
            std::fill(s.begin(), s.end(), 0.f); std::fill(t.begin(), t.end(), 0.f);
            const float* m = y.row(j);
            for (int dy = -2; dy <= 2; ++dy) {
                const float* r = y.row(std::clamp(j + dy, 0, h - 1));
                for (int dx = -2; dx <= 2; ++dx) {
                    const float g = std::exp(-float(dx * dx + dy * dy) / 4.5f);
                    for (int x = std::max(0, -dx); x < std::min(w, w - dx); ++x) { const float d = r[x + dx] - m[x], u = 1 + d * d * k2, wt = g / (u * u); s[size_t(x)] += wt * r[x + dx]; t[size_t(x)] += wt; }
                }
            }
            float* o = q.row(j);
            for (int x = 0; x < w; ++x) o[x] = lerp(m[x], s[size_t(x)] / t[size_t(x)], mix);
        }
    });
    const Plane f = blur(q);
    const float amount = .7f, core = 2.2f * n * n + 1e-8f;
    rows(h, 16, [&](int a, int b) {
        for (int j = a; j < b; ++j) {
            const float *p = q.row(j), *u = q.row(std::max(j - 1, 0)), *d = q.row(std::min(j + 1, h - 1)), *l = f.row(j), *o = y.row(j);
            float *r = c[0].row(j), *g = c[1].row(j), *bl = c[2].row(j);
            for (int x = 1; x < w - 1; ++x) {
                const float e = p[x] - l[x], s = e * e * e / (e * e + core);
                const float lo = std::min({p[x - 1], p[x], p[x + 1], u[x], d[x]}), hi = std::max({p[x - 1], p[x], p[x + 1], u[x], d[x]}), m = .012f + .12f * (hi - lo);
                const float t = std::clamp(p[x] + amount * s, lo - m, hi + m) - o[x];
                r[x] = std::clamp(r[x] + t, 0.f, 1.f); g[x] = std::clamp(g[x] + t, 0.f, 1.f); bl[x] = std::clamp(bl[x] + t, 0.f, 1.f);
            }
        }
    });
}

}  // namespace dark
