# 会拍（huipai）

教人构图的安卓相机。用户不是程序员，全程用中文沟通；教他点手机时，菜单名用手机上显示的英文。
**这个仓库是公开的：代码、日志、截图、提交信息里都不能出现用户的任何个人信息，也不能放签名钥匙。**

## 不能破的规矩

1. **不联网。** 清单里只有 CAMERA 和 VIBRATE，INTERNET 用 `tools:node="remove"` 去掉；打包时和发版时各查一遍权限，多出一个就不发。
   不用 ML Kit 或别的 Google SDK（会连 Google）。更新靠「更多 → 下载最新版」打开浏览器下载。
2. 照片只存在本机相册 `DCIM/会拍`，不写拍摄位置，从不改动原图。
3. 不做滤镜、美颜、聊天 AI（和用户说好的）。
4. 代码精简，不写多余的防御代码。界面深色、全中文；只有“请人帮拍”交出去以后中英双语（接手机的可能是英国路人）。

## 结构（app/src/main/java/app/huipai）

```
brain/            构图大脑，不依赖安卓，电脑上能直接跑
  Models.kt       四个 ONNX 模型：body 找人和关节点、things 认 80 种东西、focus 找显眼的东西、crop 构图打分
  Scene.kt        看懂画面：主角是谁、在哪、朝哪看、地平线在哪。先看人，再看认得的东西（得真的显眼），都没有就找最显眼的一块；
                  山、湖、云这种横贯画面的不算主角。人点了哪里，主角就是哪个
  Composer.kt     列几百个候选取景框 → crop 模型打分 + 摄影常识加减分 → 最好的那个（Advice）
  Say.kt          把建议说成人话；每条理由有“带着走时”和“做到以后”两种说法
  Tilt.kt         从旧照片看出歪了几度（只在 1.5～4.5 度且很有把握时说）
track/            跟踪和流程，也不依赖安卓
  Tracker.kt      让圆点粘在景物上（反向合成 Lucas-Kanade + 陀螺仪；陀螺仪的比例边用边校，因为有的手机报的焦距不准）
  Coach.kt        教练：什么时候看、怎么带、什么时候算对准、什么时候改主意、点过的东西现在在哪
  Relay.kt        请人帮拍：把定好的画面找回来
Studio.kt         相机、传感器、模型、教练接在一起；界面只读它的状态
Motion.kt Frames.kt Photos.kt Judge.kt   传感器 / 画面转换 / 读存照片 / 诊断照片
ui/               Compose 界面：App（导航、欢迎、更多）Shoot（主界面）Overlay（画面上画的）Review（对比）Helping（请人帮拍）
```

坐标：`Box` 是人看到的正方向 0..1；`Coach.toView` 换成手机竖着时的屏幕坐标；`Move` 以画面中心为原点、长边为 1。

## 打包和发版

- 推到 `main` 不打包；`git push origin main:release` 触发 GitHub Actions：编译内测包 → 模拟手机上由 `scripts/pilot.py` 自动转动手机跟着圆点走、截图 → 编译正式包 → 查权限 → 放到 `apk` 分支（没签名）。日志和截图在 `ci` 分支。
- 发版：`bash scripts/publish.sh "改了什么"`，签名后放到 `download` 分支。
- **签名钥匙** `signing/huipai.jks`、`signing/pass.txt` 只在用户电脑和云端工作区，不进仓库。丢了就没法覆盖安装更新。
- 版本号 = Actions 的运行序号。

## 调构图

改 `brain/` 或 `track/` 后，先在电脑上用真照片跑：把 onnxruntime 的 Java 接口编译成桌面版，用同一份 Kotlin 代码
（1）看几十张照片的建议和文字对不对；（2）模拟一个手抖的人跟着圆点走，看能不能走到“可以拍”、会不会反复改主意。
