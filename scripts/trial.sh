#!/usr/bin/env bash
# 内测：在模拟手机上把 App 从头用一遍。模拟手机的摄像头看到的是一间虚拟客厅，pilot.py 会像真人一样转动手机跟着圆点走。
set -u
exec > >(tee /tmp/trial.log) 2>&1
PKG=app.huipai
SHOTS=/tmp/shots; mkdir -p $SHOTS
shot() { adb exec-out screencap -p > /tmp/s.png; python3 -c "from PIL import Image; Image.open('/tmp/s.png').convert('RGB').resize((540,1200)).save('$SHOTS/$1.jpg',quality=85)" 2>/dev/null || cp /tmp/s.png "$SHOTS/$1.png"; }
finish() {
  rc=$?
  adb logcat -d 2>/dev/null | grep -A 25 "FATAL EXCEPTION" | tail -60
  shot 99-end
  sleep 1
}
trap finish EXIT
memory() { adb shell dumpsys meminfo $PKG | grep -E "Native Heap:|Java Heap:|Code:|Graphics:|TOTAL PSS" | awk '{printf "%s  ", $0} END {print ""}' | tr -s " "; }
pip install -q pillow 2>/dev/null
adb shell settings put global hide_error_dialogs 1
adb install -r app/build/outputs/apk/release/*.apk || exit 1
adb logcat -G 8M; adb logcat -c
# 边跑边记，中途被掐断也有日志
nohup adb logcat -v time 2>/dev/null | grep --line-buffered -E "Huipai|E/AndroidRuntime|onnx|FATAL|lowmemory|am_kill|am_proc_died|Killing|has died|DEBUG  |Camera3|CameraDevice|MPEG4Writer|AudioRecord" > /tmp/logcat.txt &
sleep 15   # 等模拟手机自己的桌面缓过来

echo "== 1. 第一次打开"
adb shell am start -W -n $PKG/.MainActivity | grep -E "Status|TotalTime"; sleep 4; python3 scripts/pilot.py clear; shot 01-welcome
adb shell pm grant $PKG android.permission.CAMERA; adb shell am force-stop $PKG

echo "== 2. 跟着圆点走"
python3 scripts/pilot.py live || echo "!! 跟圆点这一段有问题"
memory

echo "== 3. 旧照诊断和一键改好"
# passerby：同一张人像拼出来的，左边有个切到一半的人，应该被抹掉
python3 -c "
from PIL import Image
a = Image.open('scripts/photos/person.jpg').convert('RGB'); who = a.crop((384, 600, 900, 1200)); b = a.crop((0, 0, 900, 600)).resize((900, 1200))
b.paste(who.resize((760, 883)), (140, 317)); b.paste(who.resize((280, 325)).crop((140, 0, 280, 325)), (0, 120)); b.save('/tmp/passerby.jpg', quality=95)"
# mole：同一张脸放大，画上两颗痣、两颗痘
python3 -c "
from PIL import Image, ImageDraw, ImageFilter
a = Image.open('scripts/photos/person.jpg').convert('RGB').crop((500, 600, 800, 1000)).resize((1200, 1600), Image.LANCZOS)
for x, y, r, c, k, soft in ((760, 640, 5, (70, 42, 34), .8, 1.5), (720, 590, 4, (110, 74, 60), .6, 1.5), (440, 640, 11, (190, 70, 70), .55, 5), (470, 585, 9, (196, 84, 80), .5, 4)):
    m = Image.new('L', a.size, 0); ImageDraw.Draw(m).ellipse((x - r, y - r, x + r, y + r), fill=int(255 * k)); a.paste(Image.new('RGB', a.size, c), (0, 0), m.filter(ImageFilter.GaussianBlur(soft)))
a.save('/tmp/mole.jpg', quality=95)"
i=0
for f in passerby person mole coffee rocket; do
  i=$((i+1))
  P=scripts/photos/$f.jpg; [ -f $P ] || P=/tmp/$f.jpg
  adb push $P /sdcard/Pictures/$f.jpg > /dev/null
  adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/$f.jpg > /dev/null; sleep 2
  ID=$(adb shell content query --uri content://media/external/images/media --projection _id --where "_display_name=\'$f.jpg\'" | grep -oE "_id=[0-9]+" | tail -1 | cut -d= -f2)
  echo "$f id=$ID"
  adb shell am start -W -a android.intent.action.SEND -d content://media/external/images/media/$ID -t image/jpeg --eu android.intent.extra.STREAM content://media/external/images/media/$ID --grant-read-uri-permission -n $PKG/.MainActivity > /dev/null
  for k in $(seq 1 25); do sleep 1; adb shell uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1; adb shell cat /data/local/tmp/u.xml | grep -q 再看一张旧照 && break; done; python3 scripts/pilot.py clear; sleep 1; shot 3$i-$f
  python3 scripts/pilot.py fix 3$i-$f || echo "!! 一键改好有问题"
done

echo "== 4. 请人帮拍"
python3 scripts/pilot.py help || echo "!! 请人帮拍这一段有问题"

echo "== 5. 自拍"
python3 scripts/pilot.py selfie || echo "!! 自拍这一段有问题"
memory

echo "== 拍照方式和每张是怎么合成的"
adb logcat -d -v raw -s Huipai:I | grep -E "^(camera|photo) " | sort | uniq -c
adb logcat -d -v raw -s Huipai:I | grep -E "^(镜头|有效) " | tail -2
# 最后一组连拍的原始数据带回来，电脑上用 tools/lab 的 dark 再洗
adb root > /dev/null; adb wait-for-device; rm -rf /tmp/burst; adb pull /data/data/$PKG/cache/burst /tmp/burst > /dev/null && tar -C /tmp -cJf $SHOTS/burst.tar.xz burst; ls -l $SHOTS/burst.tar.xz

echo "== 拍出来的照片"
for p in $(adb shell "ls /sdcard/DCIM/会拍/" | tr -d '\r' | tail -9); do adb pull "/sdcard/DCIM/会拍/$p" /tmp/p.jpg > /dev/null 2>&1; python3 -c "
from PIL import Image; i=Image.open('/tmp/p.jpg'); e=i.getexif(); print('$p', i.size, '方向', e.get(274), '拍摄参数', dict(e.get_ifd(0x8769)).get(33434), dict(e.get_ifd(0x8769)).get(34855)); i.convert('RGB').resize((i.width*900//max(i.size), i.height*900//max(i.size))).save('$SHOTS/photo-${p%.jpg}.jpg', quality=88)"; done

echo "== 实况"
i=0; for P in $(adb shell "ls /sdcard/DCIM/会拍/" | tr -d '\r' | grep MVIMG | head -3); do i=$((i+1)); adb pull "/sdcard/DCIM/会拍/$P" $SHOTS/live$i.jpg | tail -1; done
python3 - $SHOTS/live*.jpg <<'PY'
import re, sys
for f in sys.argv[1:]: b = open(f, 'rb').read(); n = int(re.search(rb'MicroVideoOffset="(\d+)"', b)[1]); print('整个', len(b), '视频', n, '视频开头', b[-n + 4:-n + 8], '照片结尾', b[-n - 2:-n], '0x8897', b'\x88\x97\x00\x01\x00\x00\x00\x01\x01' in b[:70000])
PY

if grep -q -e "麦克风不该开着" -e "取景是黑的" -e "痣没认对" -e "点了没照办" /tmp/trial.log; then exit 1; fi
echo "== 有没有崩溃"
if adb logcat -d | grep -A 3 "FATAL EXCEPTION" | grep -q "Process: $PKG"; then echo "崩溃了"; exit 1; fi
adb shell pidof $PKG > /dev/null || { echo "App 不在了"; exit 1; }
memory
echo "没有崩溃"
