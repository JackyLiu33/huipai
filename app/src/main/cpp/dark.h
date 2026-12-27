// 暗房：把一次连拍的好几张原始数据合成一张照片，也负责把旧照片的光线调好。不依赖安卓，电脑上能直接编译了试。
// 对齐、颜色标定、去马赛克的底子来自 Luma（MIT，见 LICENSE-luma.txt）。
#pragma once
#include <algorithm>
#include <array>
#include <atomic>
#include <bit>
#include <cmath>
#include <cstdint>
#include <thread>
#include <vector>

namespace dark {

struct Plane {
    int w = 0, h = 0;
    std::vector<float> v;
    Plane() = default;
    Plane(int w_, int h_) : w(w_), h(h_), v(size_t(w_) * size_t(h_)) {}
    float* row(int y) { return v.data() + size_t(y) * size_t(w); }
    const float* row(int y) const { return v.data() + size_t(y) * size_t(w); }
    float& at(int x, int y) { return row(y)[x]; }
    float at(int x, int y) const { return row(y)[x]; }
};
using Rgb = std::array<Plane, 3>;
using Mat3 = std::array<float, 9>;
using Vec3 = std::array<float, 3>;

/// 一次连拍共有的参数，都来自相机报的数据。
struct Sensor {
    int w = 0, h = 0;                 // 整块感光元件
    int x = 0, y = 0, cw = 0, ch = 0; // 只用这一块（放大时）
    int cfa = 0;                      // 0 RGGB 1 GRBG 2 GBRG 3 BGGR
    std::array<float, 4> black{};
    float white = 1023;
    Vec3 neutral{1, 1, 1};            // 白色在这块感光元件上是什么颜色
    float shot = 0, read = 0;         // 噪点：方差 = shot * 亮度 + read
    int sc = 0, sr = 0;               // 暗角补偿图：sc×sr 个点，每点 [R, G偶, G奇, B]
    std::vector<float> shade;
    Mat3 cm1{}, cm2{}, fm1{}, fm2{};  // 颜色标定，DNG 的那一套
    int ill1 = 17, ill2 = 21;
};

/// 手机自己的预览小图（线性 RGB）：照片的明暗和颜色以它为准，拍出来的就和取景时看到的一样。
struct Preview {
    int w = 0, h = 0;
    std::vector<Vec3> px;
};

struct Report {
    int used = 1;             // 相当于几张叠在一起
    float moved = 0;          // 连拍期间手移动了多少像素
    float shot = 0, read = 0; // 实际量出来的噪点
    float gain = 0;           // 提亮了几档
    float fit = 0;            // 颜色按预览修正了多少
    float like = 1;           // 洗出来的和预览有多像（-1..1）。不像就是哪里读错了，不能用
    std::array<int, 5> ms{};  // 对齐、合成、颜色、光影、收尾各花了多少毫秒
};

class Burst {
public:
    explicit Burst(Sensor s) : sensor(std::move(s)) {}
    Sensor sensor;
    void add(const uint16_t* data, int stride);
    void drop(int which) { raw_.erase(raw_.begin() + which); }
    int size() const { return int(raw_.size()); }
    /// 出图多大，以半倍为单位（出图的几个点对着原始数据的 2 个）：放大拍的时候 4，光线够 3，太暗 2（再大也没有更多细节）。shot 是噪点
    int scale(float shot) const;
    /// 合成一张照片。down 是连拍时故意少曝了几档；turn 是顺时针转多少度才正；k 就是 scale。
    Report develop(const Preview& p, float down, int turn, int k, uint8_t* rgba, int stride);

private:
    std::vector<std::vector<uint16_t>> raw_;
};

/// 调色。lut 是 33×33×33 的色表（蓝变得最慢，每格 RGB 0..1）；grain 颗粒多少；corner 四周压暗多少，at 是不压的那一点（主角在哪，0..1）；
/// depth 明暗的层次加几成：每个点和周围一大片比，亮的再亮一点、暗的再暗一点
constexpr int LOOK = 33;
void grade(uint8_t* rgba, int w, int h, int stride, const float* lut, float grain, float corner, std::array<float, 2> at, float depth);
void mirror(uint8_t* rgba, int w, int h, int stride);      // 左右翻

/// 一张脸：照片上要动的那一块，和脸上的 478 个点（都是照片上的像素；第三个数是深浅，单位也是像素，越小离镜头越近）。
struct Face { int x = 0, y = 0, w = 0, h = 0; std::vector<Vec3> mesh; };
/// 照片上 (x, y) 起 w×h 的一块，按面积平均缩成 n×n：红、绿、蓝三个平面，0..1
std::vector<float> small(uint8_t* rgba, int stride, int x, int y, int w, int h, int n);
/// 脸上的一颗：在这一块的什么地方（左右、上下）、多大（0..1），1 是当痣留着、0 是去掉了
using Speck = std::array<float, 4>;
/// 祛痘。prob 是网络说的哪里有痘（768×768）；said 是人点过的：照片上的 x、y，1 留着、0 去掉。返回找到的每一颗
std::vector<Speck> heal(uint8_t* rgba, int stride, const Face& f, const float* prob, const std::vector<Vec3>& said);
/// 深一块浅一块的地方匀一匀、泛红收一点、还原鼻子大小，留着的痣不动。layer 是网络给的提亮压暗层（3×512×512）；focal 是焦距（像素），不知道就是 0
void soften(uint8_t* rgba, int stride, const Face& f, const float* layer, const std::vector<Speck>& spots, float focal);

/// 旧照片的光线：压亮处、提暗处。subject 是要拍的那块在哪（0..1），face：它是不是人脸。返回亮处、暗处各改了多少（档）；本来就好的不动，返回 0。
std::array<float, 2> relight(uint8_t* rgba, int w, int h, int stride, const std::array<float, 4>& subject, bool face);

// ---------- 下面是各个文件之间用的 ----------

/// 几件事同时在做的时候，每件事里面再分工，只能用几分之一的核。
inline thread_local int crowd = 1;

/// f(从第几行, 到第几行)，几个核一起干。
template <class F>
void rows(int n, int grain, F&& f) {
    std::atomic<int> next{0};
    const int mine = crowd;
    auto run = [&] { crowd = mine; for (int a; (a = next.fetch_add(grain)) < n;) f(a, std::min(n, a + grain)); };
    const int k = std::min(int(std::thread::hardware_concurrency()) / mine, (n + grain - 1) / grain) - 1;
    std::vector<std::thread> t;
    for (int i = 0; i < k; ++i) t.emplace_back(run);
    run();
    for (auto& i : t) i.join();
}

/// 宽 w 的图，一份至少该有几行：一份不到十万个点，就不值得叫别的核来帮忙。
inline int lines(int w) { return std::max(16, 100000 / std::max(1, w)); }

inline std::vector<float> zeros(int n) { return std::vector<float>(size_t(n)); }
inline float lerp(float a, float b, float t) { return a + (b - a) * t; }
inline float smooth(float a, float b, float x) { const float t = std::clamp((x - a) / (b - a), 0.f, 1.f); return t * t * (3 - 2 * t); }

// 快速的对数、指数：误差十万分之二以内，编译器能一次算好几个点
inline float log2q(float x) {
    const uint32_t i = std::bit_cast<uint32_t>(x);
    const float m = std::bit_cast<float>((i & 0x7fffffu) | 0x3f800000u);
    return float(int(i >> 23) - 127) - 2.78792621f + m * (5.04785541f + m * (-3.48987855f + m * (1.58947429f + m * (-.40251339f + m * .04300496f))));
}
inline float exp2q(float x) {
    const float f = std::floor(x), r = x - f;
    const float p = 1.f + r * (.69315449f + r * (.24014182f + r * (.05586034f + r * (.00894959f + r * .00189375f))));
    return std::bit_cast<float>(std::bit_cast<uint32_t>(p) + (uint32_t(int(f)) << 23));
}
inline float powq(float x, float y) { return exp2q(y * log2q(x)); }
/// 线性亮度 ↔ 照片里存的数值（sRGB）
inline float encode(float x) { x = std::clamp(x, 1e-6f, 1.f); return x <= .0031308f ? 12.92f * x : 1.055f * powq(x, 1 / 2.4f) - .055f; }
inline float decode(float e) { e = std::clamp(e, 1e-5f, 1.f); return e <= .04045f ? e / 12.92f : powq((e + .055f) / 1.055f, 2.4f); }

constexpr Vec3 LUM{.2126f, .7152f, .0722f};
inline std::array<int, 4> colors(int cfa) {
    constexpr std::array<std::array<int, 4>, 4> t{{{0, 1, 1, 2}, {1, 0, 2, 1}, {1, 2, 0, 1}, {2, 1, 1, 0}}};
    return t[size_t(cfa)];
}

Plane box(const Plane& s, int r);         // 方框平均
Plane blur(const Plane& s);               // 1-4-6-4-1
Plane half(const Plane& s);               // 缩一半（两两平均）
Plane shrink(const Plane& s);             // 先模糊再隔一个取一个，和 grow 配着拆金字塔用
Plane grow(const Plane& s, int w, int h); // 放大一倍
void grow(const Plane& s, int y, int w, float* o);      // 只放大出第 y 行
Plane gauss(Plane a, float sigma);        // 模糊，sigma 是多少个点（方框平均三遍）
float look(const Plane& p, float x, float y);      // 取 (x, y) 那里的值，不在格子上就按远近掺
float quantile(std::vector<float> v, float p);

/// 从亮度图（线性，1 = 正常曝光时刚好全白）算出融合后的明暗（照片里的数值 0..1）。
Plane fuse(const Plane& y, float down, float up);
/// 整体的明暗：最暗的压到黑、最亮的提到白，都有限度（雾天和夜里不硬拉），再加一点反差。
struct Levels {
    float black, white, contrast;
    Levels(const Plane& e, float contrast_) : black(std::clamp(quantile(e.v, .003f), 0.f, .14f) * .85f), white(std::clamp(quantile(e.v, .997f), .84f, 1.f)), contrast(contrast_) {}
    float operator()(float v) const { const float o = std::clamp((v - black) / (white - black), 0.f, 1.f); return o + contrast * (o * o * (3 - 2 * o) - o); }
};
constexpr float CONTRAST = .4f;
/// 光影：线性 RGB → 照片。gain 提亮几倍；down、up 往暗、往亮各看几档。
void light(Rgb& c, float gain, float down, float up, float contrast);
/// 白平衡以后的相机颜色 → 线性 sRGB
Mat3 calibrate(const Sensor& s);

/// 合成以后各处还剩多少噪点。每 GRID×GRID 个点（按原始数据算）一格，亮度、红差、蓝差各一份：方差 = a·亮度 + b。
/// 暗角补得多的、叠的张数少的地方，噪点大。
constexpr int GRID = 32;
struct Noise { std::array<Plane, 3> a, b; float tight = 0; };      // tight 见 Merge
Plane clean(Rgb& c, const Noise& n, int k);                 // 去噪点（线性）。k 同 Burst::scale
void finish(Rgb& c, const Plane& sure, int k);              // 锐化（照片数值）

}  // namespace dark
