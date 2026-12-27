// 颜色标定：DNG 规范里的两光源插值，照 Luma 的 solve_color 写的。
#include "dark.h"

namespace dark {

static Mat3 mul(const Mat3& a, const Mat3& b) {
    Mat3 r{};
    for (size_t i = 0; i < 3; ++i) for (size_t j = 0; j < 3; ++j) for (size_t k = 0; k < 3; ++k) r[i * 3 + j] += a[i * 3 + k] * b[k * 3 + j];
    return r;
}
static Vec3 mul(const Mat3& m, const Vec3& v) { return {m[0] * v[0] + m[1] * v[1] + m[2] * v[2], m[3] * v[0] + m[4] * v[1] + m[5] * v[2], m[6] * v[0] + m[7] * v[1] + m[8] * v[2]}; }
static Mat3 diag(const Vec3& v) { return {v[0], 0, 0, 0, v[1], 0, 0, 0, v[2]}; }
static Mat3 mix(const Mat3& a, const Mat3& b, float t) { Mat3 r{}; for (size_t i = 0; i < 9; ++i) r[i] = lerp(b[i], a[i], t); return r; }
static bool none(const Mat3& m) { return std::all_of(m.begin(), m.end(), [](float v) { return v == 0; }); }
static Mat3 inverse(const Mat3& m) {
    const double a = m[0], b = m[1], c = m[2], d = m[3], e = m[4], f = m[5], g = m[6], h = m[7], i = m[8], q = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
    return {float((e * i - f * h) / q), float((c * h - b * i) / q), float((b * f - c * e) / q), float((f * g - d * i) / q), float((a * i - c * g) / q), float((c * d - a * f) / q), float((d * h - e * g) / q), float((b * g - a * h) / q), float((a * e - b * d) / q)};
}
/// 标定用的灯是多少色温（EXIF LightSource）
static float kelvin(int code) {
    switch (code) {
        case 17: case 3: return 2856; case 24: return 3200; case 15: return 3450; case 2: case 14: return 4150; case 18: return 4874; case 13: case 23: return 5003;
        case 1: case 4: case 9: case 20: return 5500; case 12: case 10: case 21: return 6504; case 19: return 6774; case 11: case 22: return 7504; default: return 5000;
    }
}

Mat3 calibrate(const Sensor& s) {
    constexpr Mat3 toRgb{3.1338561f, -1.6168667f, -.4906146f, -.9787684f, 1.9161415f, .0334540f, .0719453f, -.2289914f, 1.4052427f};   // XYZ(D50) → sRGB
    constexpr Vec3 d50{.9642f, 1, .8251f};
    if (none(s.cm1) && none(s.fm1)) return diag({1, 1, 1});
    const Vec3 n{s.neutral[0] / s.neutral[1], 1, s.neutral[2] / s.neutral[1]};
    const Mat3 cm2 = none(s.cm2) ? s.cm1 : s.cm2, fm2 = none(s.fm2) ? s.fm1 : s.fm2;
    const float k1 = 1 / kelvin(s.ill1), k2 = 1 / kelvin(s.ill2);
    // 白点的色温决定两套标定各用多少，标定又反过来决定白点，来回算几遍就稳了
    float t = .5f;
    if (!none(s.cm1)) for (int i = 0; i < 20; ++i) {
        const Vec3 xyz = mul(inverse(mix(s.cm1, cm2, t)), n);
        const float sum = xyz[0] + xyz[1] + xyz[2], a = (xyz[0] / sum - .332f) / (.1858f - xyz[1] / sum), cct = std::clamp(449 * a * a * a + 3525 * a * a + 6823.3f * a + 5520.33f, 1500.f, 25000.f);
        t = std::abs(k1 - k2) < 1e-6f ? 1 : std::clamp((1 / cct - k2) / (k1 - k2), 0.f, 1.f);
    }
    if (!none(s.fm1)) return mul(toRgb, mix(s.fm1, fm2, t));
    // 没有 ForwardMatrix：把相机的白对到 D50 的白（Bradford）
    constexpr Mat3 M{.8951f, .2664f, -.1614f, -.7502f, 1.7135f, .0367f, .0389f, -.0685f, 1.0296f};
    const Mat3 cam = inverse(mix(s.cm1, cm2, t));
    const Vec3 w = mul(cam, n), a = mul(M, w), b = mul(M, d50);
    return mul(toRgb, mul(mul(inverse(M), mul(diag({b[0] / a[0], b[1] / a[1], b[2] / a[2]}), M)), mul(cam, diag(n))));
}

}  // namespace dark
