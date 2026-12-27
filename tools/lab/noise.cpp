// 量一量白噪点经过合成以后，在 clean（finish.cpp）的每一层里还剩多少，也就是那张 part 表该填的数。改了合成时怎么取采样，就重新量一次：
// S=../../app/src/main/cpp; g++ -std=c++20 -O3 -march=native -ffast-math -I$S noise.cpp $S/{base,color,light,finish}.cpp -o /tmp/noise -lpthread && /tmp/noise
#include <cstdio>
#include <random>

#include "merge.cpp"
using namespace dark;

/// 从第 from 层起，每一层的方差除以 unit。
static void layers(Plane t, size_t from, double unit) {
    for (size_t i = from; i < 6; ++i) {
        const Plane next = shrink(t), low = grow(next, t.w, t.h);
        double a = 0, b = 0;
        int n = 0;
        for (int y = 8; y < t.h - 8; ++y) for (int x = 8; x < t.w - 8; ++x, ++n) { const double d = t.at(x, y) - low.at(x, y); a += d; b += d * d; }
        std::printf(" %.5f", (b / n - a / n * a / n) / unit);
        t = next;
    }
}

int main() {
    std::mt19937 rng(1);
    std::normal_distribution<float> noise(0, 600);
    std::uniform_real_distribution<float> shake(-1, 1);
    constexpr int S = 1024, n = 8;
    for (int k : {2, 3, 4}) for (float tight : {1.9f, 3.f, 4.2f}) {
        Sensor s;
        s.w = s.cw = s.h = s.ch = S; s.black.fill(512); s.white = 60512;
        std::vector<std::vector<uint16_t>> raw(n, std::vector<uint16_t>(S * S));
        for (auto& f : raw) for (auto& v : f) v = uint16_t(std::lround(20000 + noise(rng)));
        Merge m{s, raw, 0, std::vector<Field>(n), std::vector<std::vector<uint8_t>>(n, std::vector<uint8_t>(S * S / 4, 255)), colors(0), tight};
        for (auto& f : m.field) { f.nx = f.ny = S / 16; f.d.resize(size_t(f.nx * f.ny)); for (auto& d : f.d) d = {shake(rng), shake(rng)}; }
        Rgb c;
        c.fill(Plane(S / 2 * k, S / 2 * k));
        rows(S, 64, [&](int a, int b) { m.strip(a, b, k, {1, 1, 1}, c); });
        Plane l = c[0];
        for (size_t i = 0; i < l.v.size(); ++i) l.v[i] = LUM[0] * c[0].v[i] + LUM[1] * c[1].v[i] + LUM[2] * c[2].v[i];
        std::printf("k=%d tight=%.1f 亮度", k, double(tight));
        for (size_t p = 0; p < 3; ++p) {
            double unit = 1e-4 / n, sum = 0;      // 600 / 60000 的平方
            for (size_t i = 0; i < 3; ++i) { const double e = p == 0 ? LUM[i] : (i == 2 * p - 2) - LUM[i]; sum += (i == 1 ? 1 : 2) * e * e; }
            if (p == 0) { layers(l, 0, unit * sum); continue; }
            Plane q = shrink(c[2 * p - 2]);
            const Plane low = shrink(l);
            for (size_t i = 0; i < q.v.size(); ++i) q.v[i] -= low.v[i];
            std::printf(p == 1 ? "  红差" : "  蓝差");
            layers(q, 1, unit * sum);
        }
        std::printf("\n");
    }
}
