// 在电脑上洗一组连拍：dark 组/meta.txt 出.ppm 预览.ppm|- [zoom=1] [n=8] [down=2] [turn=0] [k=自动，2～4 半倍]。组由 burst.py 造，内测时模拟手机拍的也会存一组（shots/burst.tar.xz）。
#include <cstdio>
#include <fstream>
#include <map>
#include <string>
#include "dark.h"
using namespace dark;

int main(int argc, char** argv) {
    std::map<std::string, float> o{{"zoom", 1}, {"n", 99}, {"down", 2}, {"turn", 0}, {"k", 0}};
    for (int i = 4; i < argc; ++i) { const std::string k = argv[i]; o[k.substr(0, k.find('='))] = std::stof(k.substr(k.find('=') + 1)); }

    std::ifstream in(argv[1]);
    Sensor s;
    int n;
    in >> s.w >> s.h >> s.cfa;
    for (auto& v : s.black) in >> v;
    in >> s.white;
    for (auto& v : s.neutral) in >> v;
    in >> s.shot >> s.read;
    for (auto* m : {&s.cm1, &s.cm2, &s.fm1, &s.fm2}) for (auto& v : *m) in >> v;
    float lamp[2];
    in >> lamp[0] >> lamp[1] >> n;
    s.ill1 = int(lamp[0]); s.ill2 = int(lamp[1]);
    s.cw = int(float(s.w) / o["zoom"]) & ~3; s.ch = int(float(s.h) / o["zoom"]) & ~3;
    s.x = ((s.w - s.cw) / 2) & ~1; s.y = ((s.h - s.ch) / 2) & ~1;

    Preview p;
    if (std::string(argv[3]) != "-") {
        std::ifstream f(argv[3], std::ios::binary);
        std::string magic;
        int max;
        f >> magic >> p.w >> p.h >> max;
        f.get();
        for (int i = 0; i < p.w * p.h; ++i) { unsigned char t[3]; f.read(reinterpret_cast<char*>(t), 3); p.px.push_back({decode(t[0] / 255.f), decode(t[1] / 255.f), decode(t[2] / 255.f)}); }
    }

    Burst b(s);
    std::vector<uint16_t> raw(size_t(s.w) * size_t(s.h));
    for (int i = 0; i < std::min(n, int(o["n"])); ++i) {
        std::string name;
        in >> name;
        std::ifstream f(name[0] == '/' ? name : std::string(argv[1]).substr(0, std::string(argv[1]).rfind('/') + 1) + name, std::ios::binary);
        f.read(reinterpret_cast<char*>(raw.data()), std::streamsize(raw.size() * 2));
        b.add(raw.data(), s.w);
    }
    if (in >> b.sensor.sc >> b.sensor.sr) { b.sensor.shade.resize(size_t(b.sensor.sc * b.sensor.sr * 4)); for (auto& v : b.sensor.shade) in >> v; }
    const int turn = int(o["turn"]), k = o["k"] > 0 ? int(o["k"]) : b.scale(s.shot);
    int w = s.cw / 2 * k, h = s.ch / 2 * k;
    if (turn % 180) std::swap(w, h);
    std::vector<uint8_t> out(size_t(w) * size_t(h) * 4);
    const Report r = b.develop(p, o["down"], turn, k, out.data(), w * 4);
    std::fprintf(stderr, "%dx%d 相当于 %d 张，手移 %.1f，噪点 %.1e %.1e，提亮 %.2f 档，颜色修正 %.2f，像预览 %.2f，用时 %d+%d+%d+%d+%d 毫秒\n", w, h, r.used, double(r.moved), double(r.shot), double(r.read), double(r.gain), double(r.fit), double(r.like), r.ms[0], r.ms[1], r.ms[2], r.ms[3], r.ms[4]);
    std::ofstream f(argv[2], std::ios::binary);
    f << "P6\n" << w << " " << h << "\n255\n";
    for (size_t i = 0; i < out.size(); i += 4) f.write(reinterpret_cast<char*>(&out[i]), 3);
}
