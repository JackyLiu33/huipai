// 对齐和合成。
// 对齐：先估整张画面怎么动（平移、旋转、缩放、果冻效应），再让每一小块自己微调，近处远处动得不一样也对得上。
// 合成：照 Wronski 等人 2019 年的做法（Google 的 Super Res Zoom），每个点直接从好几张原始数据里取离它最近的
// 真实采样，不再靠猜颜色补点；手抖正好让各张采到不同的位置，所以比单张更清楚。对不上的（走动的人）就只用那一张。
#include <chrono>

#include "dark.h"

namespace dark {
namespace {

constexpr int T = 32;   // 对齐时一块多大（半尺寸的点）
constexpr int N = 8;    // 合成时一格多大：同一格里的点移动得一样

/// 每一格往哪移（半尺寸的点）。
struct Field {
    int nx = 0, ny = 0;
    std::vector<std::array<float, 2>> d;
    const std::array<float, 2>* row(int j) const { return d.data() + size_t(std::min(j, ny - 1)) * size_t(nx); }
};

inline float sample(const Plane& p, float x, float y) {
    x = std::clamp(x, 0.f, float(p.w) - 1.001f); y = std::clamp(y, 0.f, float(p.h) - 1.001f);
    const int i = int(x), j = int(y);
    const float *a = p.row(j) + i, *b = a + p.w, u = x - float(i), v = y - float(j);
    return (a[0] * (1 - u) + a[1] * u) * (1 - v) + (b[0] * (1 - u) + b[1] * u) * v;
}

using Six = std::array<double, 6>;
bool solve(std::array<Six, 6>& a, Six& b, size_t n) {
    for (size_t c = 0; c < n; ++c) {
        size_t p = c;
        for (size_t r = c + 1; r < n; ++r) if (std::abs(a[r][c]) > std::abs(a[p][c])) p = r;
        if (std::abs(a[p][c]) < 1e-18) return false;
        std::swap(a[c], a[p]); std::swap(b[c], b[p]);
        for (size_t r = 0; r < n; ++r) if (r != c) { const double f = a[r][c] / a[c][c]; for (size_t k = c; k < n; ++k) a[r][k] -= f * a[c][k]; b[r] -= f * b[c]; }
    }
    for (size_t c = 0; c < n; ++c) b[c] /= a[c][c];
    return true;
}

std::vector<Plane> pyramid(const Plane& g) {
    std::vector<Plane> p{blur(g)};
    while (p.size() < 6 && std::min(p.back().w, p.back().h) >= 48) p.push_back(half(blur(p.back())));
    return p;
}

/// 整张画面的移动：dx = p0 + p1·u + p2·v，dy = p3 + p4·u + p5·v（u、v 以画面中心为原点、宽为 1）。
Six global(const std::vector<Plane>& ref, const std::vector<Plane>& alt) {
    Six p{};
    const int top = int(ref.size()) - 1, W = ref[0].w;
    const double cx = .5 * (ref[0].w - 1), cy = .5 * (ref[0].h - 1);
    {   // 最小的一层里把可能的位置都试一遍
        const Plane &r = ref[size_t(top)], &a = alt[size_t(top)];
        double best = 1e300;
        for (int dy = -5; dy <= 5; ++dy) for (int dx = -5; dx <= 5; ++dx) {
            double e = 0;
            for (int y = 5; y < r.h - 5; ++y) for (int x = 5; x < r.w - 5; ++x) { const double d = a.at(x + dx, y + dy) - r.at(x, y); e += d * d; }
            if (e < best) { best = e; p[0] = dx * double(1 << top); p[3] = dy * double(1 << top); }
        }
    }
    for (int l = top; l >= 1; --l) {   // 一层层往细里修
        const Plane &r = ref[size_t(l)], &a = alt[size_t(l)];
        const double f = double(1 << l), off = .5 * (f - 1);
        const int step = std::max(1, int(std::sqrt(double(r.w) * r.h / 20000)));
        const size_t n = l >= top - 1 ? 2 : 6;
        double spread = 0;
        for (int it = 0; it < 6; ++it) {
            std::array<Six, 6> H{};
            Six g{};
            double sum = 0;
            int count = 0;
            for (int y = 2; y < r.h - 2; y += step) for (int x = 2; x < r.w - 2; x += step) {
                const double X = f * x + off, Y = f * y + off, u = (X - cx) / W, v = (Y - cy) / W;
                const float wx = float(x + (p[0] + p[1] * u + p[2] * v) / f), wy = float(y + (p[3] + p[4] * u + p[5] * v) / f);
                if (wx < 1 || wy < 1 || wx > float(r.w - 2) || wy > float(r.h - 2)) continue;
                const double e = sample(a, wx, wy) - r.at(x, y), gx = .5 * (r.at(x + 1, y) - r.at(x - 1, y)) / f, gy = .5 * (r.at(x, y + 1) - r.at(x, y - 1)) / f;
                const double w = spread > 0 ? 1 / (1 + e * e / (spread * spread)) : 1;    // 走动的人不参加
                const Six j = n == 2 ? Six{gx, gy} : Six{gx, gx * u, gx * v, gy, gy * u, gy * v};
                sum += std::abs(e); ++count;
                for (size_t q = 0; q < n; ++q) { g[q] -= w * j[q] * e; for (size_t k = 0; k < n; ++k) H[q][k] += w * j[q] * j[k]; }
            }
            double tr = 0;
            for (size_t q = 0; q < n; ++q) tr += H[q][q];
            for (size_t q = 0; q < n; ++q) H[q][q] += 1e-6 * tr / double(n) + 1e-12;      // 一片空白也解得出
            if (count < 16 || !solve(H, g, n)) break;
            if (n == 2) { p[0] += g[0]; p[3] += g[1]; } else for (size_t q = 0; q < 6; ++q) p[q] += g[q];
            spread = std::max(1e-5, 1.5 * sum / count);
            if (std::abs(g[0]) + std::abs(g[n == 2 ? 1 : 3]) < 2e-3) break;
        }
    }
    return p;
}

/// 参考帧上每个小块的纹理：有多少可以拿来对齐。
struct Corner { float xx, xy, yy, still; };
constexpr int R = 8, L = 3;                   // 每块看 17×17 个点，从粗到细三层
using Corners = std::array<std::vector<Corner>, size_t(L)>;

Corners corners(const std::vector<Plane>& ref, const Sensor& s, int nx, int ny) {
    Corners out;
    for (size_t l = 0; l < size_t(L); ++l) {
        const Plane& r = ref[l];
        out[l].resize(size_t(nx) * size_t(ny));
        const float f = float(1 << l);
        rows(ny, 2, [&](int a, int b) {
            for (int j = a; j < b; ++j) for (int i = 0; i < nx; ++i) {
                const int cx = int(float(i * T) / f), cy = int(float(j * T) / f);
                Corner c{0, 0, 0, 0};
                float sum = 0, k = 0;
                for (int y = std::max(1, cy - R); y <= std::min(r.h - 2, cy + R); ++y) for (int x = std::max(1, cx - R); x <= std::min(r.w - 2, cx + R); ++x) {
                    const float gx = .5f * (r.at(x + 1, y) - r.at(x - 1, y)), gy = .5f * (r.at(x, y + 1) - r.at(x, y - 1));
                    c.xx += gx * gx; c.xy += gx * gy; c.yy += gy * gy; sum += r.at(x, y); ++k;
                }
                // 噪点越大、纹理越少，越相信整张画面的移动；相信多少正好按统计上的方差来
                c.still = (s.shot * sum / std::max(1.f, k) + s.read + 1e-7f) * .075f * std::pow(.3f, float(l)) * f * f;
                out[l][size_t(j) * size_t(nx) + size_t(i)] = c;
            }
        });
    }
    return out;
}

Field track(const std::vector<Plane>& ref, const std::vector<Plane>& alt, const Corners& c, int nx, int ny) {
    const Six p = global(ref, alt);
    std::vector<float> ex(size_t(nx) * size_t(ny)), ey = ex, sure = ex;
    const double cx = .5 * (ref[0].w - 1), cy = .5 * (ref[0].h - 1), W = ref[0].w;
    const auto whole = [&](double x, double y) { const double u = (x - cx) / W, v = (y - cy) / W; return std::array<float, 2>{float(p[0] + p[1] * u + p[2] * v), float(p[3] + p[4] * u + p[5] * v)}; };
    rows(ny, 2, [&](int a, int b) {
        for (int j = a; j < b; ++j) for (int i = 0; i < nx; ++i) {
            const size_t k = size_t(j) * size_t(nx) + size_t(i);
            const auto [mx, my] = whole(i * T, j * T);
            float ox = 0, oy = 0;
            for (int l = L - 1; l >= 0; --l) {
                const Plane &r = ref[size_t(l)], &q = alt[size_t(l)];
                const Corner& e = c[size_t(l)][k];
                const float f = float(1 << l), xx = e.xx + e.still, yy = e.yy + e.still, det = xx * yy - e.xy * e.xy;
                const int X = int(float(i * T) / f), Y = int(float(j * T) / f);
                for (int it = 0; it < (l == 0 ? 3 : 2); ++it) {
                    float gx = e.still * ox / f, gy = e.still * oy / f;
                    const float tx = (mx + ox) / f, ty = (my + oy) / f;
                    for (int y = std::max(1, Y - R); y <= std::min(r.h - 2, Y + R); ++y) for (int x = std::max(1, X - R); x <= std::min(r.w - 2, X + R); ++x) {
                        const float t = sample(q, float(x) + tx, float(y) + ty) - r.at(x, y);
                        gx += .5f * (r.at(x + 1, y) - r.at(x - 1, y)) * t; gy += .5f * (r.at(x, y + 1) - r.at(x, y - 1)) * t;
                    }
                    ox = std::clamp(ox - f * (yy * gx - e.xy * gy) / det, -8.f, 8.f); oy = std::clamp(oy - f * (xx * gy - e.xy * gx) / det, -8.f, 8.f);
                }
            }
            const Corner& e = c[0][k];
            const float half = .5f * (e.xx + e.yy), low = half - std::sqrt(std::max(0.f, half * half - (e.xx * e.yy - e.xy * e.xy)));
            ex[k] = ox; ey[k] = oy; sure[k] = low / (low + e.still) + .02f;
        }
    });
    // 和周围几块商量一下，有把握的说了算
    std::vector<std::array<float, 2>> q(ex.size());
    for (int j = 0; j < ny; ++j) for (int i = 0; i < nx; ++i) {
        float sx = 0, sy = 0, sw = 0;
        for (int v = std::max(0, j - 1); v <= std::min(ny - 1, j + 1); ++v) for (int u = std::max(0, i - 1); u <= std::min(nx - 1, i + 1); ++u) {
            const size_t k = size_t(v) * size_t(nx) + size_t(u);
            const float w = sure[k] * (u == i && v == j ? 4.f : u == i || v == j ? .5f : .25f);
            sx += w * ex[k]; sy += w * ey[k]; sw += w;
        }
        q[size_t(j) * size_t(nx) + size_t(i)] = {sx / sw, sy / sw};
    }
    // 分到每一格。一格周围的几块动得不一样（走动的人的边上）时，挨个试，哪个对得上用哪个
    const Plane &r = ref[0], &o = alt[0];
    Field d;
    d.nx = (r.w + N - 1) / N; d.ny = (r.h + N - 1) / N; d.d.resize(size_t(d.nx) * size_t(d.ny));
    rows(d.ny, 4, [&](int a, int b) {
        for (int j = a; j < b; ++j) for (int i = 0; i < d.nx; ++i) {
            const float x = float(i * N + N / 2), y = float(j * N + N / 2), fx = x / T, fy = y / T, tx = fx - std::floor(fx), ty = fy - std::floor(fy);
            const int i0 = int(fx), j0 = int(fy), i1 = std::min(i0 + 1, nx - 1), j1 = std::min(j0 + 1, ny - 1);
            const std::array<std::array<float, 2>, 4> near{q[size_t(j0 * nx + i0)], q[size_t(j0 * nx + i1)], q[size_t(j1 * nx + i0)], q[size_t(j1 * nx + i1)]};
            std::array<float, 2> e{lerp(lerp(near[0][0], near[1][0], tx), lerp(near[2][0], near[3][0], tx), ty), lerp(lerp(near[0][1], near[1][1], tx), lerp(near[2][1], near[3][1], tx), ty)};
            float apart = 0;
            for (const auto& n : near) apart = std::max(apart, std::abs(n[0] - e[0]) + std::abs(n[1] - e[1]));
            const auto m = whole(x, y);
            if (apart > .7f) {
                const auto off = [&](const std::array<float, 2>& t) {
                    float s = 0;
                    for (int v = std::max(0, j * N - 2); v < std::min(r.h, j * N + N + 2); ++v) for (int u = std::max(0, i * N - 2); u < std::min(r.w, i * N + N + 2); ++u) s += std::abs(sample(o, float(u) + m[0] + t[0], float(v) + m[1] + t[1]) - r.at(u, v));
                    return s;
                };
                float best = off(e) * .97f;
                for (const auto& n : {near[0], near[1], near[2], near[3], std::array<float, 2>{0, 0}}) if (const float s = off(n); s < best) { best = s; e = n; }
            }
            d.d[size_t(j) * size_t(d.nx) + size_t(i)] = {m[0] + e[0], m[1] + e[1]};
        }
    });
    return d;
}

/// 参考帧的样子，用来判断别的几张信不信得过。
struct Guide { Plane soft, mean, var; };

/// 每个点能不能信这一张（0..255）：对齐以后和参考帧差得比噪点还多，就是有东西在动，或者没对上。
/// 看两种粗细：细的看得出花纹错位，粗的看得出暗处的微小变化。
std::vector<uint8_t> trust(const Guide& g, const Plane& soft, const Plane& mean, const Field& d, const Sensor& s) {
    const int w = g.mean.w, h = g.mean.h;
    Plane q(w, h);
    rows(h, 16, [&](int a, int b) {
        for (int y = a; y < b; ++y) {
            const auto* f = d.row(y / N);
            const float *m = g.mean.row(y), *v = g.var.row(y), *t = g.soft.row(y);
            float* o = q.row(y);
            for (int x = 0; x < w; ++x) {
                const auto [dx, dy] = f[x / N];
                const float e = sample(mean, float(x) + dx, float(y) + dy) - m[x], k = sample(soft, float(x) + dx, float(y) + dy) - t[x], n = s.shot * std::max(0.f, m[x]) + s.read + 1e-7f;
                o[x] = 1 / (1 + std::max(0.f, std::max(e * e / (n * .04f + .02f * v[x]), k * k / (n * .075f + .03f * v[x])) - 3) * .5f);
                if (o[x] < .06f) o[x] = 0;
            }
        }
    });
    std::vector<uint8_t> out(size_t(w) * size_t(h));
    rows(h, 32, [&](int a, int b) {      // 动的东西边上一圈也不信，免得留下影子
        for (int y = a; y < b; ++y) {
            const float *u = q.row(std::max(0, y - 1)), *m = q.row(y), *l = q.row(std::min(h - 1, y + 1));
            uint8_t* o = out.data() + size_t(y) * size_t(w);
            for (int x = 0; x < w; ++x) { const int i = std::max(0, x - 1), j = std::min(w - 1, x + 1); o[x] = uint8_t(255 * std::min({u[i], u[x], u[j], m[i], m[x], m[j], l[i], l[x], l[j]})); }
        }
    });
    return out;
}

/// 一行里三种颜色各攒了多少（单双列分开放，好一次算 8 个点）。
struct Line {
    std::vector<float> n[3][2], d[3][2];
    explicit Line(int w) { for (int c = 0; c < 3; ++c) for (int p = 0; p < 2; ++p) { n[c][p].resize(size_t(w / 2 + 8)); d[c][p].resize(size_t(w / 2 + 8)); } }
    void clear() { for (int c = 0; c < 3; ++c) for (int p = 0; p < 2; ++p) { std::fill(n[c][p].begin(), n[c][p].end(), 0.f); std::fill(d[c][p].begin(), d[c][p].end(), 0.f); } }
};

struct Merge {
    const Sensor& s;
    const std::vector<std::vector<uint16_t>>& raw;
    size_t ref;
    std::vector<Field> field;
    std::vector<std::vector<uint8_t>> ok;
    std::array<int, 4> col;
    float tight;      // 取采样时看多近：噪点少就只要最近的，更清楚；噪点多就多看几个，更干净

    /// 输出第 y 行：每个点从各张里取最近的 3×3 个采样，离得越近分量越重。(ox, oy) 是这个点偏离采样格子多少。
    void line(int y, float ox, float oy, float sg, float sc, Line& l) const {
        const int w = s.cw, h = s.ch;
        l.clear();
        for (size_t f = 0; f < raw.size(); ++f) {
            const bool own = f == ref;
            const auto* d = own ? nullptr : field[f].row(y / (2 * N));
            const uint8_t* trusted = own ? nullptr : ok[f].data() + size_t(y / 2) * size_t(w / 2);
            for (int x0 = 0; x0 < w; x0 += 2 * N) {
                float qx = ox, qy = oy, rob[N];
                if (own) std::fill(rob, rob + N, 1.f);
                else {
                    qx += 2 * d[x0 / (2 * N)][0]; qy += 2 * d[x0 / (2 * N)][1];
                    float any = 0;
                    for (int m = 0; m < N; ++m) { rob[m] = float(trusted[std::min(x0 / 2 + m, w / 2 - 1)]) / 255.f; any += rob[m]; }
                    if (any == 0) continue;
                }
                const int ix = int(std::lround(qx)), iy = int(std::lround(qy));
                const float fx = qx - float(ix), fy = qy - float(iy);
                const bool inside = x0 + ix - 1 >= 0 && x0 + ix + 2 * N < w;
                for (int p = 0; p < 2; ++p) {
                    float sum[3][N] = {}, weight[3] = {}, base[3] = {};
                    for (int j = -1; j <= 1; ++j) {
                        int yy = y + iy + j;
                        yy = yy < 0 ? -yy : yy >= h ? 2 * h - 2 - yy : yy;      // 对着边照镜子，单双行不会乱
                        yy = std::clamp(yy, 0, h - 1);
                        const uint16_t* r = raw[f].data() + size_t(yy) * size_t(w);
                        for (int i = -1; i <= 1; ++i) {
                            const size_t k = size_t(((yy & 1) << 1) | ((p + ix + i) & 1));
                            const int c = col[k];
                            const float d2 = (float(i) - fx) * (float(i) - fx) + (float(j) - fy) * (float(j) - fy), g = std::exp(-d2 * (c == 1 ? sg : sc)), u = g / (s.white - s.black[k]);
                            weight[c] += g; base[c] += u * s.black[k];
                            const int at = x0 + p + ix + i;
                            if (inside) { const uint16_t* q = r + at; for (int m = 0; m < N; ++m) sum[c][m] += u * float(q[2 * m]); }
                            else for (int m = 0; m < N; ++m) { int xx = at + 2 * m; xx = xx < 0 ? -xx : xx >= w ? 2 * w - 2 - xx : xx; sum[c][m] += u * float(r[std::clamp(xx, 0, w - 1)]); }
                        }
                    }
                    for (int c = 0; c < 3; ++c) {
                        float *n = l.n[c][p].data() + x0 / 2, *d = l.d[c][p].data() + x0 / 2;
                        const int e = std::min(N, w / 2 - x0 / 2);
                        for (int m = 0; m < e; ++m) { n[m] += rob[m] * (sum[c][m] - base[c]); d[m] += rob[m] * weight[c]; }
                    }
                }
            }
        }
    }

    /// 合成一条（y0..y1 行）写进 out。k 倍尺寸。
    void strip(int y0, int y1, int k, const Vec3& wb, Rgb& out) const;
};

/// 从合成好的马赛克补出三种颜色（Hamilton-Adams）：各张没采到的地方用它顶上。
void demosaic(const Plane& m, int top, const std::array<int, 4>& col, Rgb& o) {
    const int w = m.w, h = m.h;
    const auto at = [&](const Plane& p, int x, int y) { x = x < 0 ? -x : x >= w ? 2 * w - 2 - x : x; y = y < 0 ? -y : y >= h ? 2 * h - 2 - y : y; return p.at(x, y); };
    const auto color = [&](int x, int y) { return col[size_t((((y + top) & 1) << 1) | (x & 1))]; };
    for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
        const float c = m.at(x, y);
        if (color(x, y) == 1) { o[1].at(x, y) = c; continue; }
        const float l = at(m, x - 1, y), r = at(m, x + 1, y), u = at(m, x, y - 1), d = at(m, x, y + 1);
        const float hh = 2 * c - at(m, x - 2, y) - at(m, x + 2, y), vv = 2 * c - at(m, x, y - 2) - at(m, x, y + 2);
        const float a = std::abs(l - r) + std::abs(hh) + 1e-5f, b = std::abs(u - d) + std::abs(vv) + 1e-5f;      // 顺着边缘的方向补
        const float eh = .5f * (l + r) + .25f * hh, ev = .5f * (u + d) + .25f * vv, lo = std::min({l, r, u, d}), hi = std::max({l, r, u, d});
        o[1].at(x, y) = std::clamp(a < .5f * b ? eh : b < .5f * a ? ev : (eh * b + ev * a) / (a + b), lo - .35f * (hi - lo), hi + .35f * (hi - lo));
    }
    const auto diff = [&](int x, int y) { return at(m, x, y) - at(o[1], x, y); };
    for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
        const int c = color(x, y);
        const float g = o[1].at(x, y);
        if (c == 1) {
            const size_t row = size_t(color(x + 1, y));
            o[row].at(x, y) = g + .5f * (diff(x - 1, y) + diff(x + 1, y)); o[2 - row].at(x, y) = g + .5f * (diff(x, y - 1) + diff(x, y + 1));
        } else {
            o[size_t(c)].at(x, y) = m.at(x, y); o[size_t(2 - c)].at(x, y) = g + .25f * (diff(x - 1, y - 1) + diff(x + 1, y - 1) + diff(x - 1, y + 1) + diff(x + 1, y + 1));
        }
    }
}

void Merge::strip(int y0, int y1, int k, const Vec3& wb, Rgb& out) const {
    constexpr int M = 4;      // 上下多算几行，去马赛克要看邻居
    const int w = s.cw, a = std::max(0, y0 - M), b = std::min(s.ch, y1 + M), h = b - a;
    const float full = std::min({wb[0], wb[1], wb[2]});
    Line l(w);
    Rgb got{Plane(w, h), Plane(w, h), Plane(w, h)}, share = got, dem = got;
    Plane mosaic(w, h);
    const auto spread = [&](Rgb& v, Rgb& t, int row) {      // 攒好的一行 → 颜色和“采到多少”
        for (size_t c = 0; c < 3; ++c) for (int x = 0; x < w; ++x) {
            const float d = l.d[c][x & 1][size_t(x / 2)];
            v[c].at(x, row) = l.n[c][x & 1][size_t(x / 2)] / (d + 1e-6f) * wb[c]; t[c].at(x, row) = d;
        }
    };
    for (int y = a; y < b; ++y) {
        line(y, 0, 0, tight, .62f * tight, l);
        spread(got, share, y - a);
        for (int x = 0; x < w; ++x) mosaic.at(x, y - a) = got[size_t(col[size_t(((y & 1) << 1) | (x & 1))])].at(x, y - a);
    }
    demosaic(mosaic, a, col, dem);
    const auto shade = [&](size_t c, float x, float y) {
        if (s.shade.empty()) return 1.f;
        const float fx = (x + float(s.x)) / float(s.w - 1) * float(s.sc - 1), fy = (y + float(s.y)) / float(s.h - 1) * float(s.sr - 1);
        const int i = std::clamp(int(fx), 0, s.sc - 2), j = std::clamp(int(fy), 0, s.sr - 2);
        const auto g = [&](int u, int v) { const float* q = &s.shade[size_t(v * s.sc + u) * 4]; return c == 0 ? q[0] : c == 2 ? q[3] : .5f * (q[1] + q[2]); };
        const float u = fx - float(i), v = fy - float(j);
        return lerp(lerp(g(i, j), g(i + 1, j), u), lerp(g(i, j + 1), g(i + 1, j + 1), u), v);
    };
    const auto put = [&](int X, int Y, float x, float y, Vec3 v) {
        const Vec3 g{shade(0, x, y), shade(1, x, y), shade(2, x, y)};
        const float top = full * std::min({g[0], g[1], g[2]});      // 有一种颜色满了，就当是白，免得亮处发紫
        for (size_t c = 0; c < 3; ++c) out[c].at(X, Y) = std::clamp(v[c] * g[c], 0.f, top);
    };
    if (k == 1) {
        for (int y = y0; y < y1; ++y) for (int x = 0; x < w; ++x) {
            Vec3 v;
            for (size_t c = 0; c < 3; ++c) v[c] = lerp(dem[c].at(x, y - a), got[c].at(x, y - a), smooth(.3f, 1.1f, share[c].at(x, y - a)));
            put(x, y, float(x), float(y), v);
        }
        return;
    }
    Rgb fine{Plane(w, 1), Plane(w, 1), Plane(w, 1)}, part = fine;
    for (int y = y0; y < y1; ++y) for (int q = 0; q < 2; ++q) for (int p = 0; p < 2; ++p) {      // 放大时：每个点分成四个，各自去找最近的采样
        const float oy = q ? .25f : -.25f, ox = p ? .25f : -.25f;
        line(y, ox, oy, 2 * tight, 1.24f * tight, l);
        spread(fine, part, 0);
        for (int x = 0; x < w; ++x) {
            Vec3 v;
            for (size_t c = 0; c < 3; ++c) v[c] = lerp(sample(dem[c], float(x) + ox, float(y - a) + oy), fine[c].at(x, 0), smooth(.25f, 1.f, part[c].at(x, 0)));
            put(2 * x + p, 2 * y + q, float(x) + ox, float(y) + oy, v);
        }
    }
}

/// 让照片的明暗、颜色和手机自己的预览对上。返回 相机颜色 → 线性 sRGB 的矩阵；fit 是改动有多大。
Mat3 match(const Rgb& c, const Sensor& s, const Preview& p, float& fit) {
    Mat3 m = calibrate(s);
    const Mat3 m0 = m;
    const int w = c[0].w, h = c[0].h;
    std::array<Six, 6> H{};      // 只用前 3 行
    std::array<Six, 6> A{};
    std::vector<std::array<Vec3, 2>> seen;      // 同一块地方：相机的颜色、预览的颜色，都除掉了亮度
    for (int j = 0; j < p.h; ++j) for (int i = 0; i < p.w; ++i) {
        const Vec3 t = p.px[size_t(j * p.w + i)];
        const float ty = LUM[0] * t[0] + LUM[1] * t[1] + LUM[2] * t[2];
        if (std::max({t[0], t[1], t[2]}) > .8f || ty < .015f) continue;      // 太亮、太暗的说不准颜色
        Vec3 v{};
        for (size_t k = 0; k < 3; ++k) { int e = 0; for (int y = j * h / p.h; y < (j + 1) * h / p.h; y += 4) for (int x = i * w / p.w; x < (i + 1) * w / p.w; x += 4, ++e) v[k] += c[k].at(x, y); v[k] /= float(std::max(1, e)); }
        const float y = LUM[0] * (m0[0] * v[0] + m0[1] * v[1] + m0[2] * v[2]) + LUM[1] * (m0[3] * v[0] + m0[4] * v[1] + m0[5] * v[2]) + LUM[2] * (m0[6] * v[0] + m0[7] * v[1] + m0[8] * v[2]);
        if (y <= 1e-5f) continue;
        const Vec3 a{v[0] / y, v[1] / y, v[2] / y}, b{t[0] / ty, t[1] / ty, t[2] / ty};
        for (size_t p1 = 0; p1 < 3; ++p1) for (size_t p2 = 0; p2 < 3; ++p2) { H[p1][p2] += double(a[p1] * a[p2]); A[p2][p1] += double(a[p1] * b[p2]); }
        seen.push_back({a, b});
    }
    if (seen.size() < 30) return m0;
    const double keep = .03 * double(seen.size());      // 没看到的颜色照标定来
    for (size_t b = 0; b < 3; ++b) {
        std::array<Six, 6> q{};
        Six g{};
        for (size_t i = 0; i < 3; ++i) { for (size_t j = 0; j < 3; ++j) q[i][j] = H[i][j] + (i == j ? keep : 0); g[i] = A[b][i] + keep * double(m0[b * 3 + i]); }
        if (solve(q, g, 3)) for (size_t i = 0; i < 3; ++i) m[b * 3 + i] = float(g[i]);
    }
    // 对得上才听它的：预览和照片要是差了一截（手机正好在快速转动），就照标定来
    Vec3 mid{};
    for (const auto& [v, t] : seen) for (size_t b = 0; b < 3; ++b) mid[b] += t[b] / float(seen.size());
    float left = 0, all = .0005f * float(seen.size());
    for (const auto& [v, t] : seen) for (size_t b = 0; b < 3; ++b) { const float e = m[b * 3] * v[0] + m[b * 3 + 1] * v[1] + m[b * 3 + 2] * v[2] - t[b]; left += e * e; all += (t[b] - mid[b]) * (t[b] - mid[b]); }
    const float trust = std::clamp(1.4f * (1 - left / all), 0.f, 1.f);
    for (size_t i = 0; i < 9; ++i) { m[i] = lerp(m0[i], m[i], trust); fit = std::max(fit, std::abs(m[i] - m0[i])); }
    return m;
}

}  // namespace

void Burst::add(const uint16_t* data, int stride) {
    std::vector<uint16_t> f(size_t(sensor.cw) * size_t(sensor.ch));
    for (int y = 0; y < sensor.ch; ++y) std::copy_n(data + size_t(sensor.y + y) * size_t(stride) + sensor.x, sensor.cw, f.data() + size_t(y) * size_t(sensor.cw));
    raw_.push_back(std::move(f));
}

int Burst::scale() const { return sensor.cw * 17 < sensor.w * 10 && raw_.size() > 3 ? 2 : 1; }

Report Burst::develop(const Preview& p, float down, int turn, uint8_t* rgba, int stride) {
    Report o;
    auto t = std::chrono::steady_clock::now();
    const auto lap = [&] { const auto n = std::chrono::steady_clock::now(); const int ms = int(std::chrono::duration_cast<std::chrono::milliseconds>(n - t).count()); t = n; return ms; };
    const int w2 = sensor.cw / 2, h2 = sensor.ch / 2, nx = (w2 + T - 1) / T + 1, ny = (h2 + T - 1) / T + 1;
    // 有的手机报的黑电平比实际高一大截，照着减，暗处会偏色：真有不少点比它低得多，就以实际的为准
    for (size_t k = 0; k < 4; ++k) {
        std::vector<float> v;
        for (int y = int(k >> 1); y < sensor.ch; y += 16) for (int x = int(k & 1); x < sensor.cw; x += 16) v.push_back(raw_[0][size_t(y) * size_t(sensor.cw) + size_t(x)]);
        const float low = quantile(std::move(v), .002f);
        if (low < sensor.black[k] - .02f * sensor.white) sensor.black[k] = low;
    }
    const auto col = colors(sensor.cfa);
    const size_t g0 = col[0] == 1 ? 0 : 1, g1 = col[3] == 1 ? 3 : 2;
    const auto green = [&](const std::vector<uint16_t>& r) {
        Plane g(w2, h2);
        const float a = .5f / (sensor.white - sensor.black[g0]), b = .5f / (sensor.white - sensor.black[g1]), k = a * sensor.black[g0] + b * sensor.black[g1];
        rows(h2, 32, [&](int y0, int y1) { for (int y = y0; y < y1; ++y) { const uint16_t *u = r.data() + size_t(2 * y) * size_t(sensor.cw) + (g0 & 1), *d = r.data() + size_t(2 * y + 1) * size_t(sensor.cw) + (g1 & 1); float* q = g.row(y); for (int x = 0; x < w2; ++x) q[x] = a * float(u[2 * x]) + b * float(d[2 * x]) - k; } });
        return g;
    };

    // 前三张里最清楚的那张当底：离按下快门最近，手也抖得最少
    size_t ref = 0;
    double best = -1;
    for (size_t i = 0; i < std::min<size_t>(3, raw_.size()); ++i) {
        const Plane g = half(green(raw_[i]));
        double e = 0;
        for (int y = 1; y < g.h; ++y) for (int x = 1; x < g.w; ++x) e += std::abs(g.at(x, y) - g.at(x - 1, y)) + std::abs(g.at(x, y) - g.at(x, y - 1));
        if (e > best) { best = e; ref = i; }
    }
    Merge m{sensor, raw_, ref, std::vector<Field>(raw_.size()), std::vector<std::vector<uint8_t>>(raw_.size()), col, lerp(4.2f, 1.9f, smooth(.003f, .012f, .5f * std::sqrt(sensor.shot)))};
    double trusted = 0;
    if (raw_.size() > 1) {
        const Plane g = green(raw_[ref]);
        const auto pyr = pyramid(g);
        Guide guide{pyr[0], box(g, 2), Plane(w2, h2)};
        for (size_t i = 0; i < g.v.size(); ++i) guide.var.v[i] = g.v[i] * g.v[i];
        guide.var = box(guide.var, 2);
        for (size_t i = 0; i < g.v.size(); ++i) guide.var.v[i] = std::max(0.f, guide.var.v[i] - guide.mean.v[i] * guide.mean.v[i]);
        const Corners c = corners(pyr, sensor, nx, ny);
        std::vector<double> share(raw_.size());
        std::vector<float> far(raw_.size());
        const int team = std::clamp(int(std::thread::hardware_concurrency()) / 2, 1, 4);      // 几张同时对，每张用两个核
        std::atomic<size_t> next{0};
        const auto work = [&] {
            crowd = team;
            for (size_t i; (i = next++) < raw_.size();) if (i != ref) {
                const Plane a = green(raw_[i]);
                const auto other = pyramid(a);
                m.field[i] = track(pyr, other, c, nx, ny);
                m.ok[i] = trust(guide, other[0], box(a, 2), m.field[i], sensor);
                for (size_t k = 0; k < m.ok[i].size(); k += 7) share[i] += m.ok[i][k];
                share[i] *= 7 / 255. / double(m.ok[i].size());
                const auto [dx, dy] = m.field[i].row(m.field[i].ny / 2)[m.field[i].nx / 2];
                far[i] = 2 * std::hypot(dx, dy);
            }
        };
        std::vector<std::thread> t;
        for (int i = 0; i < team; ++i) t.emplace_back(work);
        for (auto& i : t) i.join();
        for (double v : share) trusted += v;
        o.moved = *std::max_element(far.begin(), far.end());
    }
    o.used = int(std::lround(1 + trusted));
    o.ms[0] = lap();

    const int k = scale();
    Rgb c;
    c.fill(Plane(sensor.cw * k, sensor.ch * k));
    rows(sensor.ch, 64, [&](int a, int b) { m.strip(a, b, k, {sensor.neutral[1] / sensor.neutral[0], 1, sensor.neutral[1] / sensor.neutral[2]}, c); });
    m.ok.clear(); raw_.clear(); raw_.shrink_to_fit();
    o.ms[1] = lap();

    const Mat3 q = match(c, sensor, p, o.fit);
    rows(c[0].h, 32, [&](int a, int b) {
        for (size_t i = size_t(a) * size_t(c[0].w); i < size_t(b) * size_t(c[0].w); ++i) {
            const float r = c[0].v[i], g = c[1].v[i], l = c[2].v[i];
            c[0].v[i] = q[0] * r + q[1] * g + q[2] * l; c[1].v[i] = q[3] * r + q[4] * g + q[5] * l; c[2].v[i] = q[6] * r + q[7] * g + q[8] * l;
        }
    });
    quiet(c, .5f * std::sqrt(sensor.shot / float(o.used)));
    o.ms[2] = lap();

    // 提亮多少：让中间调和预览一样亮
    Plane y(128, 96);
    for (int j = 0; j < y.h; ++j) for (int i = 0; i < y.w; ++i) { float e = 0; int n = 0; for (int v = j * c[0].h / y.h; v < (j + 1) * c[0].h / y.h; v += 3) for (int u = i * c[0].w / y.w; u < (i + 1) * c[0].w / y.w; u += 3, ++n) e += std::max(0.f, LUM[0] * c[0].at(u, v) + LUM[1] * c[1].at(u, v) + LUM[2] * c[2].at(u, v)); y.at(i, j) = e / float(n); }
    std::vector<float> want;
    for (const Vec3& v : p.px) want.push_back(encode(LUM[0] * v[0] + LUM[1] * v[1] + LUM[2] * v[2]));
    float ev = down;
    if (!want.empty()) {
        const float mid = quantile(want, .5f);
        float lo = down - 3, hi = down + 3;
        for (int i = 0; i < 10; ++i) {
            ev = .5f * (lo + hi);
            Plane z = y;
            for (float& v : z.v) v *= std::exp2(ev);
            const Plane e = fuse(z, std::max(.3f, ev), 1);
            (Levels(e, CONTRAST)(quantile(e.v, .5f)) < mid ? lo : hi) = ev;
        }
    }
    o.gain = ev;
    light(c, std::exp2(ev), std::max(.3f, ev), 1, CONTRAST);
    if (!want.empty()) {      // 和预览比一比明暗分布，像不像同一个画面
        float sa = 0, sb = 0, aa = 0, bb = 0, ab = 0;
        for (int j = 0; j < p.h; ++j) for (int i = 0; i < p.w; ++i) {
            float a = 0;
            int m = 0;
            for (int v = j * c[0].h / p.h; v < (j + 1) * c[0].h / p.h; v += 5) for (int u = i * c[0].w / p.w; u < (i + 1) * c[0].w / p.w; u += 5, ++m) a += c[1].at(u, v);
            a /= float(std::max(1, m));
            const float b = want[size_t(j * p.w + i)];
            sa += a; sb += b; aa += a * a; bb += b * b; ab += a * b;
        }
        const float n = float(want.size()), va = aa - sa * sa / n, vb = bb - sb * sb / n;
        if (vb > .002f * n) o.like = (ab - sa * sb / n) / std::sqrt(va * vb + 1e-9f);      // 一片空白的画面比不出来，就当像
    }
    o.ms[3] = lap();
    finish(c);
    // 写出去的时候顺便转正
    const int W = c[0].w, H = c[0].h, w = turn % 180 ? H : W, h = turn % 180 ? W : H;
    rows(h, 64, [&](int a, int b) {
        for (int j0 = a; j0 < b; j0 += 16) for (int i0 = 0; i0 < w; i0 += 16) for (int j = j0; j < std::min(b, j0 + 16); ++j) for (int i = i0; i < std::min(w, i0 + 16); ++i) {
            const int x = turn == 90 ? j : turn == 180 ? W - 1 - i : turn == 270 ? W - 1 - j : i, y = turn == 90 ? H - 1 - i : turn == 180 ? H - 1 - j : turn == 270 ? i : j;
            uint8_t* q = rgba + size_t(j) * size_t(stride) + size_t(i) * 4;
            for (size_t n = 0; n < 3; ++n) q[n] = uint8_t(c[n].at(x, y) * 255 + .5f);
            q[3] = 255;
        }
    });
    o.ms[4] = lap();
    return o;
}

}  // namespace dark
