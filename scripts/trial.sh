#!/usr/bin/env bash
# 内测：在模拟手机上把 App 从头用一遍。模拟手机的摄像头看到的是一间虚拟客厅，pilot.py 会像真人一样转动手机跟着圆点走。
set -u
exec > >(tee /tmp/trial.log) 2>&1
PKG=app.huipai
SHOTS=/tmp/shots; mkdir -p $SHOTS
shot() { adb exec-out screencap -p > /tmp/s.png; python3 -c "from PIL import Image; Image.open('/tmp/s.png').convert('RGB').resize((540,1200)).save('$SHOTS/$1.jpg',quality=85)" 2>/dev/null || cp /tmp/s.png "$SHOTS/$1.png"; }
finish() {
  rc=$?
  adb logcat -d -v time 2>/dev/null | grep -E "Huipai|AndroidRuntime|CameraX|onnx|FATAL|lowmemory" | tail -9000 > /tmp/logcat.txt
  adb logcat -d 2>/dev/null | grep -A 25 "FATAL EXCEPTION" | tail -60
  shot 99-end
  sleep 1
}
trap finish EXIT
pip install -q pillow 2>/dev/null
adb shell settings put global hide_error_dialogs 1
adb install -r app/build/outputs/apk/release/*.apk || exit 1
adb logcat -G 8M; adb logcat -c
sleep 15   # 等模拟手机自己的桌面缓过来

echo "== 1. 第一次打开"
adb shell am start -W -n $PKG/.MainActivity | grep -E "Status|TotalTime"; sleep 4; python3 scripts/pilot.py clear; shot 01-welcome
adb shell pm grant $PKG android.permission.CAMERA; adb shell am force-stop $PKG

echo "== 2. 跟着圆点走"
python3 scripts/pilot.py live || echo "!! 跟圆点这一段有问题"

echo "== 3. 旧照诊断"
i=0
for f in person coffee rocket; do
  i=$((i+1))
  adb push scripts/photos/$f.jpg /sdcard/Pictures/$f.jpg > /dev/null
  adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/$f.jpg > /dev/null; sleep 2
  ID=$(adb shell content query --uri content://media/external/images/media --projection _id --where "_display_name=\'$f.jpg\'" | grep -oE "_id=[0-9]+" | tail -1 | cut -d= -f2)
  echo "$f id=$ID"
  adb shell am start -W -a android.intent.action.SEND -d content://media/external/images/media/$ID -t image/jpeg --eu android.intent.extra.STREAM content://media/external/images/media/$ID --grant-read-uri-permission -n $PKG/.MainActivity > /dev/null
  for k in $(seq 1 25); do sleep 1; adb shell uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1; adb shell cat /data/local/tmp/u.xml | grep -q 再看一张旧照 && break; done; python3 scripts/pilot.py clear; sleep 1; shot 3$i-$f
  adb shell input keyevent KEYCODE_BACK; sleep 1
done

echo "== 4. 请人帮拍"
python3 scripts/pilot.py help || echo "!! 请人帮拍这一段有问题"

echo "== 有没有崩溃"
if adb logcat -d | grep -A 3 "FATAL EXCEPTION" | grep -q "Process: $PKG"; then echo "崩溃了"; exit 1; fi
adb shell pidof $PKG > /dev/null || { echo "App 不在了"; exit 1; }
adb shell dumpsys meminfo $PKG | grep -E "TOTAL PSS|TOTAL RSS" | head -2
echo "没有崩溃"
