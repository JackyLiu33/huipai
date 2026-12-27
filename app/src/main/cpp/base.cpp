#include "dark.h"

namespace dark {

Plane box(const Plane& s, int r) {
    Plane t(s.w, s.h), o(s.w, s.h);
    const float n = 1.f / float(2 * r + 1);
    rows(s.h, lines(s.w), [&](int a, int b) {
        for (int y = a; y < b; ++y) {
            const float* i = s.row(y);
            float* q = t.row(y);
            float sum = 0;
            for (int k = -r; k <= r; ++k) sum += i[std::clamp(k, 0, s.w - 1)];
            for (int x = 0; x < s.w; ++x) { q[x] = sum * n; sum += i[std::min(x + r + 1, s.w - 1)] - i[std::max(x - r, 0)]; }
        }
    });
    rows(s.w, std::max(128, lines(s.h)), [&](int a, int b) {
        std::vector<float> sum(size_t(b - a));
        for (int k = -r; k <= r; ++k) { const float* i = t.row(std::clamp(k, 0, s.h - 1)) + a; for (int x = 0; x < b - a; ++x) sum[size_t(x)] += i[x]; }
        for (int y = 0; y < s.h; ++y) {
            float* q = o.row(y) + a;
            const float *in = t.row(std::min(y + r + 1, s.h - 1)) + a, *out = t.row(std::max(y - r, 0)) + a;
            for (int x = 0; x < b - a; ++x) { q[x] = sum[size_t(x)] * n; sum[size_t(x)] += in[x] - out[x]; }
        }
    });
    return o;
}

Plane blur(const Plane& s) {
    Plane t(s.w, s.h), o(s.w, s.h);
    rows(s.h, lines(s.w), [&](int a, int b) {
        for (int y = a; y < b; ++y) {
            const float* i = s.row(y);
            float* q = t.row(y);
            const auto at = [&](int x) { return i[std::clamp(x, 0, s.w - 1)]; };
            for (int x = 0; x < s.w; ++x) if (x == 2 && s.w > 6) x = s.w - 3; else q[x] = .375f * i[x] + .25f * (at(x - 1) + at(x + 1)) + .0625f * (at(x - 2) + at(x + 2));
            for (int x = 2; x < s.w - 2; ++x) q[x] = .375f * i[x] + .25f * (i[x - 1] + i[x + 1]) + .0625f * (i[x - 2] + i[x + 2]);
        }
    });
    rows(s.h, lines(s.w), [&](int a, int b) {
        for (int y = a; y < b; ++y) {
            const auto r = [&](int k) { return t.row(std::clamp(y + k, 0, s.h - 1)); };
            const float *m = r(0), *u = r(-1), *d = r(1), *uu = r(-2), *dd = r(2);
            float* q = o.row(y);
            for (int x = 0; x < s.w; ++x) q[x] = .375f * m[x] + .25f * (u[x] + d[x]) + .0625f * (uu[x] + dd[x]);
        }
    });
    return o;
}

Plane half(const Plane& s) {
    Plane o((s.w + 1) / 2, (s.h + 1) / 2);
    rows(o.h, lines(2 * o.w), [&](int a, int b) {
        for (int y = a; y < b; ++y) {
            const float *p = s.row(2 * y), *q = s.row(std::min(2 * y + 1, s.h - 1));
            float* r = o.row(y);
            for (int x = 0; x < s.w / 2; ++x) r[x] = .25f * (p[2 * x] + p[2 * x + 1] + q[2 * x] + q[2 * x + 1]);
            if (s.w & 1) r[o.w - 1] = .5f * (p[s.w - 1] + q[s.w - 1]);
        }
    });
    return o;
}

void grow(const Plane& s, int y, int w, float* o) {
    const float *p = s.row(std::min(y / 2, s.h - 1)), *q = s.row(std::min((y + 1) / 2, s.h - 1));
    const int in = std::min(w, 2 * s.w - 2);
    for (int x = 0; x < in; ++x) o[x] = .25f * (p[x / 2] + p[(x + 1) / 2] + q[x / 2] + q[(x + 1) / 2]);
    for (int x = in; x < w; ++x) o[x] = .5f * (p[s.w - 1] + q[s.w - 1]);
}

Plane grow(const Plane& s, int w, int h) {
    Plane o(w, h);
    rows(h, lines(w), [&](int a, int b) { for (int y = a; y < b; ++y) grow(s, y, w, o.row(y)); });
    return o;
}

Plane shrink(const Plane& s) {
    const int w = (s.w + 1) / 2, h = (s.h + 1) / 2;
    Plane t(w, s.h), o(w, h);
    rows(s.h, lines(s.w), [&](int a, int b) {
        for (int y = a; y < b; ++y) {
            const float* i = s.row(y);
            float* q = t.row(y);
            const auto at = [&](int x) { return i[std::clamp(x, 0, s.w - 1)]; };
            for (int x = 0; x < w; ++x) if (x == 1 && w > 3) x = w - 2; else q[x] = .375f * at(2 * x) + .25f * (at(2 * x - 1) + at(2 * x + 1)) + .0625f * (at(2 * x - 2) + at(2 * x + 2));
            for (int x = 1; x < w - 1; ++x) q[x] = .375f * i[2 * x] + .25f * (i[2 * x - 1] + i[2 * x + 1]) + .0625f * (i[2 * x - 2] + i[2 * x + 2]);
        }
    });
    rows(h, lines(2 * w), [&](int a, int b) {
        for (int y = a; y < b; ++y) {
            const auto r = [&](int k) { return t.row(std::clamp(2 * y + k, 0, s.h - 1)); };
            const float *m = r(0), *u = r(-1), *d = r(1), *uu = r(-2), *dd = r(2);
            float* q = o.row(y);
            for (int x = 0; x < w; ++x) q[x] = .375f * m[x] + .25f * (u[x] + d[x]) + .0625f * (uu[x] + dd[x]);
        }
    });
    return o;
}

Plane gauss(Plane a, float sigma) { const int r = std::max(1, int(sigma * .95f + .5f)); return box(box(box(a, r), r), r); }

float look(const Plane& p, float x, float y) {
    x = std::clamp(x, 0.f, float(p.w - 1)); y = std::clamp(y, 0.f, float(p.h - 1));
    const int i = std::min(int(x), p.w - 2), j = std::min(int(y), p.h - 2);
    const float *a = p.row(j) + i, *b = a + p.w, u = x - float(i), v = y - float(j);
    return lerp(lerp(a[0], a[1], u), lerp(b[0], b[1], u), v);
}

float quantile(std::vector<float> v, float p) {
    const auto i = v.begin() + std::ptrdiff_t(p * float(v.size() - 1));
    std::nth_element(v.begin(), i, v.end());
    return *i;
}

}  // namespace dark
