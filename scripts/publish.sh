#!/usr/bin/env bash
# 发版：取回云端打好的正式包 → 对齐、签名 → 再查一遍 → 放到 download 分支（手机上的「下载最新版」就下这里的）。
# 要先有 signing/huipai.jks 和 signing/pass.txt（不在仓库里）。用法：bash scripts/publish.sh "这一版改了什么"
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=$(mktemp -d); trap 'rm -rf "$OUT"' EXIT
git fetch -q origin +apk:refs/remotes/origin/apk
git archive origin/apk | tar -x -C "$OUT"
RUN=$(grep -oP '(?<=run=)\d+' "$OUT/version.txt")
zipalign -f -P 16 4 "$OUT/huipai-unsigned.apk" "$OUT/a.apk" 2>/dev/null || zipalign -f -p 4 "$OUT/huipai-unsigned.apk" "$OUT/a.apk"
apksigner sign --ks signing/huipai.jks --ks-key-alias huipai --ks-pass file:signing/pass.txt --key-pass file:signing/pass.txt --out "$OUT/huipai.apk" "$OUT/a.apk" 2>&1 | grep -v Picked || true
apksigner verify --print-certs "$OUT/huipai.apk" 2>/dev/null | grep "DN: CN=Huipai" || { echo "签名不对"; exit 1; }
aapt dump badging "$OUT/huipai.apk" | grep -E "^package|native-code|uses-permission"
if aapt dump badging "$OUT/huipai.apk" | grep "uses-permission" | grep -v -e "android.permission.CAMERA'" -e "android.permission.VIBRATE'" -e "app.huipai.DYNAMIC"; then echo "多出了权限，不发"; exit 1; fi
D="$OUT/d"; mkdir "$D"; cp "$OUT/huipai.apk" "$D/"
printf '{"version":"0.1.%s","size":%s,"sha256":"%s","notes":"%s"}\n' "$RUN" "$(stat -c %s "$D/huipai.apk")" "$(sha256sum "$D/huipai.apk" | cut -d' ' -f1)" "${1:-}" > "$D/version.json"
cd "$D"; git init -q -b download; git config user.name Claude; git config user.email noreply@anthropic.com
git add .; git commit -q -m "会拍 0.1.$RUN：${1:-}"
git push -q -f "$(git -C "$OLDPWD" remote get-url origin)" download
echo "发好了 0.1.$RUN：https://github.com/JackyLiu33/huipai/raw/download/huipai.apk"
