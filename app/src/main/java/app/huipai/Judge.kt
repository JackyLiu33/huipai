package app.huipai

import android.graphics.Bitmap
import android.net.Uri
import app.huipai.brain.Advice
import app.huipai.brain.Box
import app.huipai.brain.Composer
import app.huipai.brain.Look
import app.huipai.brain.Repair
import app.huipai.brain.Say
import app.huipai.brain.Scene
import app.huipai.brain.Why
import app.huipai.brain.repair
import app.huipai.brain.tiltOf
import kotlin.math.abs
import kotlin.math.roundToInt

/** 做好的成片。[view] 是给屏幕看的，[before] 是拍下来的原样；[look] 是人挑的色调，自动配的是 null；[plain]：换回原图了。[face]：看得见脸；[patched] 是修过的每一张，这次打开 App 以后没做过的就是空的。 */
class Made(val shot: Shot, val before: Bitmap, val view: Bitmap, val did: Map<Fix, String>, val look: Look?, val plain: Boolean, val scene: Scene, val face: Boolean, val patched: List<Patched> = emptyList())

/** 一次对比：左边是原来的，右边是更好的（建议，还没真的改）。 */
class Compare(
    val uri: Uri,
    /** 拍下来的那张。 */
    val photo: Bitmap,
    val title: String,
    val before: Bitmap,
    val beforeName: String,
    /** 没有就说明原图已经很好。 */
    val after: Bitmap?,
    val afterName: String,
    /** 毛病 → 下次怎么拍 */
    val faults: List<Pair<String, String>>,
    /** 好在哪 */
    val points: List<String>,
    /** 建议留下的那一块，框在原图上。转正过的框上去对不准，就不框。 */
    val frame: Box?,
    /** 是会拍拍的，就有成片。 */
    val made: Made? = null,
) {
    /** 成片重新做过了。 */
    fun with(m: Made) = Compare(uri, m.view, title, before, beforeName, after, afterName, faults, points, frame, m)
}

/** 跟着圆点拍成了：开始时的画面，对比拍下来的照片。 */
fun followed(before: Bitmap, why: List<Why>, m: Made) =
    Compare(m.shot.uri, m.view, why.first().done, before, "一开始", m.view, "照着拍", emptyList(), why.map { it.done }.distinct().take(3), null, m)

/** 随手拍的成片：讲讲构图。自拍有自己的提醒，不讲。 */
fun shot(a: Advice, m: Made) = if (m.shot.selfie) Compare(m.shot.uri, m.view, "拍好了", m.before, "原图", null, "", emptyList(), emptyList(), null, m)
    else Compare(m.shot.uri, m.view, when { a.scene.blank -> "画面里没拍到什么"; a.frame != Box.FULL -> Say.why(a).first().done; a.good -> "这张构图很好"; else -> "拍好了" }, m.before, "原图", null, "", faults(a, 0f), points(a, a.good), null, m)

/** 看一张旧照片：有什么毛病、怎么裁更好。 */
fun Composer.judge(uri: Uri, photo: Bitmap): Compare {
    val tilt = tiltOf(photo.img())
    val level = Photos.level(photo, tilt)
    val a = advise(level.img(), live = false)
    val better = tilt != 0f || a.frame != Box.FULL
    return Compare(
        uri, photo, title(a, tilt), photo, "原图", if (better) Photos.crop(level, a.frame) else null, "建议",
        faults(a, tilt), points(a, better || a.good), a.frame.takeIf { tilt == 0f && it != Box.FULL },
    )
}

/** 一键改好该改哪些。@param level 要不要转正 */
fun Composer.plan(photo: Bitmap, level: Boolean): Repair {
    val tilt = if (level) tiltOf(photo.img()) else 0f
    return repair(advise(Photos.level(photo, tilt).img(), live = false), tilt)
}

private fun faults(a: Advice, tilt: Float) = buildList {
    if (tilt != 0f) add("画面歪了约 ${abs(tilt).roundToInt()} 度" to "按快门前看一眼中间那条水平线")
    addAll(a.faults.map { Say.fault(it, a.scene) })
}.take(3)

private fun points(a: Advice, any: Boolean) = if (any) Say.why(a).map { if (a.good) it.tip else it.done }.distinct().take(3) else emptyList()

private fun title(a: Advice, tilt: Float) = when {
    a.scene.blank -> "画面里没拍到什么"
    a.frame != Box.FULL -> Say.why(a).first().tip
    tilt != 0f -> "转正就好看了"
    a.good -> "这张构图很好"
    else -> Say.fault(a.faults.first(), a.scene).first
}
