// 微 P：别人看不出修过，但其实修了。
// 哪里有痘、磨皮层长什么样，由阿里达摩院 ABPN（Apache 2.0）的两个网络给出；这里照着动照片：
// 痘用旁边的好皮肤补上（像修图师的修复画笔），磨皮层只管大块的明暗和颜色，毛孔、胡茬、睫毛一点不碰。痣留着。
#include "dark.h"

namespace dark {
namespace {

constexpr int S = 768, L = 512;      // 两个网络各看多大的图

// 脸上的点（MediaPipe 的编号）
constexpr std::array OVAL{10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109};
constexpr std::array EYE1{33, 7, 163, 144, 145, 153, 154, 155, 133, 173, 157, 158, 159, 160, 161, 246}, EYE2{263, 249, 390, 373, 374, 380, 381, 382, 362, 398, 384, 385, 386, 387, 388, 466};
constexpr std::array BROW1{70, 63, 105, 66, 107, 55, 65, 52, 53, 46}, BROW2{300, 293, 334, 296, 336, 285, 295, 282, 283, 276};
constexpr std::array LIPS{61, 146, 91, 181, 84, 17, 314, 405, 321, 375, 291, 409, 270, 269, 267, 0, 37, 39, 40, 185};

using Spot = std::array<float, 2>;

/// 把一圈点围起来的地方填上 v。grow：往外多填多少。
void fill(Plane& m, std::vector<Spot> p, float grow, float v) {
    Spot c{};
    for (const Spot& q : p) { c[0] += q[0] / float(p.size()); c[1] += q[1] / float(p.size()); }
    for (Spot& q : p) { const float d = std::hypot(q[0] - c[0], q[1] - c[1]) + 1e-3f; for (size_t k : {0, 1}) q[k] += (q[k] - c[k]) / d * grow; }
    for (int y = 0; y < m.h; ++y) {
        std::vector<float> x;
        for (size_t i = 0, j = p.size() - 1; i < p.size(); j = i++) if ((p[i][1] > float(y)) != (p[j][1] > float(y))) x.push_back(p[j][0] + (float(y) - p[j][1]) / (p[i][1] - p[j][1]) * (p[i][0] - p[j][0]));
        std::sort(x.begin(), x.end());
        for (size_t i = 0; i + 1 < x.size(); i += 2) for (int u = std::max(0, int(std::ceil(x[i]))); u <= std::min(m.w - 1, int(x[i + 1])); ++u) m.at(u, y) = v;
    }
}

Plane gauss(Plane a, float sigma) { const int r = std::max(1, int(sigma * .95f + .5f)); return box(box(box(a, r), r), r); }

float look(const Plane& p, float x, float y) {
    x = std::clamp(x, 0.f, float(p.w - 1)); y = std::clamp(y, 0.f, float(p.h - 1));
    const int i = std::min(int(x), p.w - 2), j = std::min(int(y), p.h - 2);
    const float *a = p.row(j) + i, *b = a + p.w, u = x - float(i), v = y - float(j);
    return lerp(lerp(a[0], a[1], u), lerp(b[0], b[1], u), v);
}

/// 照片上的一块。
struct Patch {
    uint8_t* rgba; int stride, x, y, w, h;
    uint8_t* at(int i, int j) const { return rgba + size_t(y + j) * size_t(stride) + size_t(x + i) * 4; }
    /// 缩成 n×n，按面积平均。
    Rgb small(int n) const {
        Rgb o{Plane(n, n), Plane(n, n), Plane(n, n)};
        rows(n, 16, [&](int a, int b) {
            for (int j = a; j < b; ++j) for (int i = 0; i < n; ++i) {
                const int x0 = i * w / n, x1 = std::max(x0 + 1, (i + 1) * w / n), y0 = j * h / n, y1 = std::max(y0 + 1, (j + 1) * h / n);
                std::array<int, 3> s{};
                for (int v = y0; v < y1; ++v) { const uint8_t* p = at(x0, v); for (int u = x0; u < x1; ++u, p += 4) for (size_t k = 0; k < 3; ++k) s[k] += p[k]; }
                for (size_t k = 0; k < 3; ++k) o[k].at(i, j) = float(s[k]) / (255.f * float((x1 - x0) * (y1 - y0)));
            }
        });
        return o;
    }
};

/// 脸在 n×n 的小图上的样子。
struct Map {
    std::vector<Spot> p; float wide;      // 每个点、脸有多宽
    Map(const Face& f, int n) {
        for (const Vec3& q : f.mesh) p.push_back({(q[0] - float(f.x)) * float(n) / float(f.w) - .5f, (q[1] - float(f.y)) * float(n) / float(f.h) - .5f});
        wide = std::hypot(p[454][0] - p[234][0], p[454][1] - p[234][1]);
    }
    template <class A> std::vector<Spot> ring(const A& ids) const { std::vector<Spot> o; for (int i : ids) o.push_back(p[size_t(i)]); return o; }
    /// 能动的皮肤：脸的轮廓（往上多给一截额头），去掉眼睛、眉毛、嘴。
    Plane skin(int n) const {
        Plane m(n, n);
        std::vector<Spot> o = ring(OVAL);
        const float dx = p[10][0] - p[152][0], dy = p[10][1] - p[152][1], d = std::hypot(dx, dy) + 1e-3f;
        for (size_t i : {0, 1, 2, 3, 4, 32, 33, 34, 35}) { o[i][0] += dx / d * wide * .14f; o[i][1] += dy / d * wide * .14f; }
        fill(m, o, 0, 1);
        fill(m, ring(EYE1), wide * .03f, 0); fill(m, ring(EYE2), wide * .03f, 0); fill(m, ring(BROW1), wide * .015f, 0); fill(m, ring(BROW2), wide * .015f, 0); fill(m, ring(LIPS), wide * .015f, 0);
        return m;
    }
};

/// 把 hole 里的填成四周平滑过渡过来的颜色：一层层缩小，缩到洞没了，再一层层放回来。
Plane patch(const Plane& a, const Plane& keep) {
    if (a.w < 8) return a;
    Plane x(a.w, a.h);
    for (size_t i = 0; i < x.v.size(); ++i) x.v[i] = a.v[i] * keep.v[i];
    Plane s = shrink(x), k = shrink(keep);
    for (size_t i = 0; i < s.v.size(); ++i) { s.v[i] /= std::max(k.v[i], 1e-4f); k.v[i] = k.v[i] > .02f ? 1.f : 0.f; }
    const Plane g = grow(patch(s, k), a.w, a.h);
    for (size_t i = 0; i < x.v.size(); ++i) x.v[i] += g.v[i] * (1 - keep.v[i]);
    return x;
}

}  // namespace

std::vector<float> small(uint8_t* rgba, int stride, int x, int y, int w, int h, int n) {
    std::vector<float> o;
    for (const Plane& p : Patch{rgba, stride, x, y, w, h}.small(n)) o.insert(o.end(), p.v.begin(), p.v.end());
    return o;
}

std::vector<Vec3> heal(uint8_t* rgba, int stride, const Face& f, const float* prob) {
    const Patch q{rgba, stride, f.x, f.y, f.w, f.h};
    const Map map(f, S);
    const Plane skin = map.skin(S);
    const Rgb c = q.small(S);
    const auto lum = [&](size_t i) { return .299f * c[0].v[i] + .587f * c[1].v[i] + .114f * c[2].v[i]; };
    // 一颗一颗分开
    struct Mark { std::vector<int> at; int x0 = S, y0 = S, x1 = 0, y1 = 0; };
    std::vector<Mark> marks;
    std::vector<uint8_t> seen(size_t(S) * S);
    for (int i = 0; i < S * S; ++i) if (!seen[size_t(i)] && prob[i] > .3f && skin.v[size_t(i)] > 0) {
        Mark m;
        std::vector<int> todo{i};
        seen[size_t(i)] = 1;
        while (!todo.empty()) {
            const int k = todo.back(), x = k % S, y = k / S;
            todo.pop_back(); m.at.push_back(k);
            m.x0 = std::min(m.x0, x); m.x1 = std::max(m.x1, x); m.y0 = std::min(m.y0, y); m.y1 = std::max(m.y1, y);
            for (int n : {x > 0 ? k - 1 : k, x < S - 1 ? k + 1 : k, y > 0 ? k - S : k, y < S - 1 ? k + S : k}) if (!seen[size_t(n)] && prob[n] > .3f) { seen[size_t(n)] = 1; todo.push_back(n); }
        }
        if (float(m.at.size()) < .012f * map.wide * map.wide) marks.push_back(std::move(m));
    }
    const int r = std::max(1, int(map.wide * .006f + .5f));
    Plane keep(S, S);
    std::fill(keep.v.begin(), keep.v.end(), 1.f);
    std::vector<Vec3> moles;
    std::erase_if(marks, [&](const Mark& m) {
        // 痣比周围黑得多；痘和痘印是红的、褐的，没那么黑
        std::vector<float> in;
        for (int k : m.at) in.push_back(lum(size_t(k)));
        std::sort(in.begin(), in.end());
        float ring = 0, core = 0;
        int n = 0;
        for (int y = std::max(0, m.y0 - 4 * r); y <= std::min(S - 1, m.y1 + 4 * r); ++y) for (int x = std::max(0, m.x0 - 4 * r); x <= std::min(S - 1, m.x1 + 4 * r); ++x)
            if (const size_t i = size_t(y * S + x); prob[i] < .1f && skin.v[i] > 0) { ring += lum(i); ++n; }
        const size_t half = std::max<size_t>(1, in.size() / 5);
        for (size_t i = 0; i < half; ++i) core += in[i] / float(half);
        if (n == 0) return true;
        ring /= float(n);
        const bool mole = core < ring * lerp(.62f, .8f, smooth(.3f, .5f, ring));      // 皮肤深的人，痘印本来就黑，门槛高一点
        if (mole) moles.push_back({float(m.x0 + m.x1 + 1) / (2.f * S), float(m.y0 + m.y1 + 1) / (2.f * S), float(std::max(m.x1 - m.x0, m.y1 - m.y0) + 2 * r) / (2.f * S)});
        for (int k : m.at) for (int v = -2 * r; v <= 2 * r; ++v) for (int u = -2 * r; u <= 2 * r; ++u) if (u * u + v * v <= 4 * r * r) keep.v[size_t(std::clamp(k / S + v, 0, S - 1) * S + std::clamp(k % S + u, 0, S - 1))] = 0;
        return mole;
    });
    if (marks.empty()) return moles;

    Rgb base, soft;
    for (size_t k = 0; k < 3; ++k) { base[k] = gauss(patch(c[k], keep), map.wide * .006f); soft[k] = gauss(c[k], map.wide * .012f); }
    const float fx = float(S) / float(f.w), fy = float(S) / float(f.h);
    for (const Mark& m : marks) {
        const int p = 3 * r, x0 = std::max(0, m.x0 - p), y0 = std::max(0, m.y0 - p), w = std::min(S, m.x1 + p + 1) - x0, h = std::min(S, m.y1 + p + 1) - y0;
        // 附近哪块皮肤最平整、颜色最像，就借它的纹理
        float best = 1e9f, ox = 0, oy = 0;
        for (int t = 0; t < 48; ++t) {
            const float a = float(t % 16) * .3927f, far = float(std::max(w, h)) * (1 + .55f * float(t / 16)), dx = std::round(std::cos(a) * far), dy = std::round(std::sin(a) * far);
            const int u = x0 + int(dx), v = y0 + int(dy);
            if (u < 0 || v < 0 || u + w > S || v + h > S) continue;
            float bad = 0, mean = 0, sq = 0, off = 0;
            for (int j = 0; j < h; j += 2) for (int i = 0; i < w; i += 2) {
                const size_t k = size_t((v + j) * S + u + i);
                bad += keep.v[k] * skin.v[k] > 0 ? 0.f : 1.f; mean += soft[1].v[k]; sq += soft[1].v[k] * soft[1].v[k];
                for (size_t z = 0; z < 3; ++z) off += soft[z].v[k] - base[z].at(x0 + i, y0 + j);
            }
            const float n = float(((h + 1) / 2) * ((w + 1) / 2)), cost = 60 * bad / n + std::abs(off) / n + 4 * std::sqrt(std::max(0.f, sq / n - mean * mean / (n * n)));
            if (cost < best) { best = cost; ox = dx / fx; oy = dy / fy; }
        }
        Plane al(w, h);
        for (int k : m.at) for (int v = -r; v <= r; ++v) for (int u = -r; u <= r; ++u) if (u * u + v * v <= r * r) al.at(std::clamp(k % S + u - x0, 0, w - 1), std::clamp(k / S + v - y0, 0, h - 1)) = 1;
        al = gauss(std::move(al), float(r) * .8f);
        const int X0 = int(float(x0) / fx), Y0 = int(float(y0) / fy), X1 = std::min(f.w, int(float(x0 + w) / fx) + 1), Y1 = std::min(f.h, int(float(y0 + h) / fy) + 1), dx = int(ox), dy = int(oy);
        for (int y = Y0; y < Y1; ++y) for (int x = X0; x < X1; ++x) {
            const float sx = (float(x) + .5f) * fx - .5f, sy = (float(y) + .5f) * fy - .5f, a = std::min(1.f, 1.6f * look(al, sx - float(x0), sy - float(y0)));
            if (a <= .004f) continue;
            uint8_t* o = q.at(x, y);
            const int u = x + dx, v = y + dy;
            const uint8_t* s = best < 1 && u >= 0 && v >= 0 && u < f.w && v < f.h ? q.at(u, v) : nullptr;
            for (size_t k = 0; k < 3; ++k) {
                const float fresh = look(base[k], sx, sy) + (s ? float(s[k]) / 255 - look(soft[k], (float(u) + .5f) * fx - .5f, (float(v) + .5f) * fy - .5f) : 0.f);
                o[k] = uint8_t(std::clamp(lerp(float(o[k]), fresh * 255, a) + .5f, 0.f, 255.f));
            }
        }
    }
    return moles;
}

void soften(uint8_t* rgba, int W, int H, int stride, const Face& f, const float* layer, const std::vector<Vec3>& moles, float focal) {
    const Patch q{rgba, stride, f.x, f.y, f.w, f.h};
    const Map map(f, L);
    const Rgb c = q.small(L);
    const Plane skin = map.skin(L), edge = gauss(skin, map.wide * .025f);
    const size_t n = size_t(L) * L;
    // 磨皮层：.5 是不动，比它大是提亮，比它小是压暗。力度八成；到边上慢慢收掉；痣那里不动
    Rgb m{Plane(L, L), Plane(L, L), Plane(L, L)};
    for (int y = 0; y < L; ++y) for (int x = 0; x < L; ++x) {
        float k = .8f * std::clamp(float(std::min({x, y, L - 1 - x, L - 1 - y})) / 20.f, 0.f, 1.f);
        for (const Vec3& s : moles) k *= smooth(1.f, 1.6f, std::hypot(float(x) - s[0] * L, float(y) - s[1] * L) / (s[2] * L));
        for (size_t z = 0; z < 3; ++z) m[z].at(x, y) = (layer[z * n + size_t(y * L + x)] - .5f) * k;
    }
    // 泛红：比脸上大多数地方红出来的，收回一半
    Plane red(L, L);
    std::vector<float> all, bright;
    for (size_t i = 0; i < n; ++i) { red.v[i] = c[0].v[i] - c[1].v[i]; if (skin.v[i] > 0) { all.push_back(red.v[i]); bright.push_back(decode(.299f * c[0].v[i] + .587f * c[1].v[i] + .114f * c[2].v[i])); } }
    if (all.empty()) return;
    const float usual = quantile(all, .5f), face = quantile(bright, .5f);
    red = gauss(std::move(red), map.wide * .02f);
    for (size_t i = 0; i < n; ++i) red.v[i] = .5f * std::max(0.f, red.v[i] - usual - .015f) * edge.v[i];
    // 补光：像面前有一块柔光板。脸比整张照片暗得多（背着光）就多补一点
    double sum = 0; int cnt = 0;
    for (int y = 0; y < H; y += 16) for (int x = 0; x < W; x += 16, ++cnt) { const uint8_t* p = rgba + size_t(y) * size_t(stride) + size_t(x) * 4; sum += double(decode((.299f * float(p[0]) + .587f * float(p[1]) + .114f * float(p[2])) / 255)); }
    const float lift = std::clamp(.12f + .12f * std::log2(float(sum / cnt) / std::max(.02f, face)), .08f, .34f);
    const Spot mid = map.p[6];
    Plane glow(L, L);
    for (int y = 0; y < L; ++y) for (int x = 0; x < L; ++x) glow.at(x, y) = lift * smooth(1.2f, .25f, std::hypot(float(x) - mid[0], (float(y) - mid[1]) * .8f) / map.wide);

    rows(f.h, 16, [&](int a, int b) {
        for (int y = a; y < b; ++y) for (int x = 0; x < f.w; ++x) {
            const float sx = (float(x) + .5f) * float(L) / float(f.w) - .5f, sy = (float(y) + .5f) * float(L) / float(f.h) - .5f;
            const float t = look(red, sx, sy), g = look(glow, sx, sy);
            uint8_t* o = q.at(x, y);
            for (size_t k = 0; k < 3; ++k) {
                float v = float(o[k]) / 255;
                v += 2 * look(m[k], sx, sy) * v * (1 - v);      // 柔光叠加
                v += k == 0 ? -.55f * t : k == 1 ? .45f * t : .1f * t;
                v = std::clamp(v, 0.f, 1.f);
                v += g * v * (1 - v);
                o[k] = uint8_t(v * 255 + .5f);
            }
        }
    });

    // 手机离脸太近，鼻子会被拍大：照脸上每个点有多近，还原成一米多外看到的样子。只收鼻子和嘴周围，脸的轮廓不动
    if (focal <= 0) return;
    const auto far = [&](size_t i, size_t j) { const Vec3 &a_ = f.mesh[i], &b_ = f.mesh[j]; return std::hypot(a_[0] - b_[0], a_[1] - b_[1], a_[2] - b_[2]); };
    const float mm = 63 / std::max(1.f, far(468, 473)), away = focal * mm;      // 两眼间距大约 63 毫米：由此知道一个像素多大、脸离镜头多远
    if (away > 900) return;
    const float eyes = (f.mesh[33][2] + f.mesh[263][2] + f.mesh[133][2] + f.mesh[362][2]) / 4;
    constexpr int G = 64;
    Plane mx(G, G), my(G, G), mw(G, G);
    const float cx = f.mesh[6][0], cy = f.mesh[6][1] + .25f * (f.mesh[152][1] - f.mesh[6][1]), spread = .06f * map.wide / float(L) * float(G);
    for (size_t i = 0; i < 468; ++i) {
        const float d = std::max(0.f, (eyes - f.mesh[i][2]) * mm), k = .8f * ((away - d) / away * 1300 / (1300 - d) - 1);
        const float gx = (f.mesh[i][0] - float(f.x)) / float(f.w) * G - .5f, gy = (f.mesh[i][1] - float(f.y)) / float(f.h) * G - .5f;
        for (int y = 0; y < G; ++y) for (int x = 0; x < G; ++x) {
            const float e = (std::pow(float(x) - gx, 2.f) + std::pow(float(y) - gy, 2.f)) / (2 * spread * spread);
            if (e < 9) { const float w = std::exp(-e); mw.at(x, y) += w; mx.at(x, y) += w * k * (f.mesh[i][0] - cx); my.at(x, y) += w * k * (f.mesh[i][1] - cy); }
        }
    }
    for (size_t i = 0; i < mw.v.size(); ++i) { mx.v[i] /= mw.v[i] + .3f; my.v[i] /= mw.v[i] + .3f; }
    mx = blur(mx); my = blur(my);
    std::vector<uint8_t> src(size_t(f.w) * size_t(f.h) * 4);
    for (int y = 0; y < f.h; ++y) std::copy_n(q.at(0, y), f.w * 4, src.data() + size_t(y) * size_t(f.w) * 4);
    rows(f.h, 16, [&](int a, int b) {
        for (int y = a; y < b; ++y) for (int x = 0; x < f.w; ++x) {
            const float gx = (float(x) + .5f) * G / float(f.w) - .5f, gy = (float(y) + .5f) * G / float(f.h) - .5f, u = float(x) - look(mx, gx, gy), v = float(y) - look(my, gx, gy);
            if (std::abs(u - float(x)) + std::abs(v - float(y)) < .02f) continue;
            const int i = int(std::floor(u)), j = int(std::floor(v));
            if (i < 1 || j < 1 || i > f.w - 3 || j > f.h - 3) continue;
            const auto cubic = [](float t) { return std::array{((-.5f * t + 1) * t - .5f) * t, (1.5f * t - 2.5f) * t * t + 1, ((-1.5f * t + 2) * t + .5f) * t, (.5f * t - .5f) * t * t}; };      // 三次插值，放缩了也不糊
            const auto wx = cubic(u - float(i)), wy = cubic(v - float(j));
            std::array<float, 3> s{};
            for (int r = 0; r < 4; ++r) { const uint8_t* p = src.data() + (size_t(j - 1 + r) * size_t(f.w) + size_t(i - 1)) * 4; for (int e = 0; e < 4; ++e, p += 4) for (size_t k = 0; k < 3; ++k) s[k] += wy[size_t(r)] * wx[size_t(e)] * float(p[k]); }
            uint8_t* o = q.at(x, y);
            for (size_t k = 0; k < 3; ++k) o[k] = uint8_t(std::clamp(s[k] + .5f, 0.f, 255.f));
        }
    });
}

}  // namespace dark
