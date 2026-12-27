package app.huipai.track

import app.huipai.brain.Box
import app.huipai.brain.Face
import app.huipai.brain.Img
import kotlin.math.max

/**
 * 自拍时的提醒：脸在不在画面里、离得多远、手机高低、光从哪边来。一次只说最要紧的一句。
 * 画面和照镜子一样，左右都按屏幕上看到的说。
 */
class Selfie {
    var cue = Cue(Phase.LOOK, HELLO)
        private set
    private var next = HELLO
    private var since = 0L

    /** 每来一帧调一次。[im] 是这一帧（摆正后的小图），[faces] 是上面找到的脸。 */
    fun frame(im: Img, faces: List<Face>, hold: Hold, now: Long) {
        val new = say(im, faces, hold)
        if (new.title == cue.title) { cue = new; next = new.title; return }
        if (new.title != next) { next = new.title; since = now }
        if (now - since > 600) cue = new      // 站得住半秒多才换，免得闪来闪去
    }

    private fun say(im: Img, faces: List<Face>, hold: Hold): Cue {
        fun step(title: String, why: String) = Cue(Phase.STEP, title, why)
        val big = faces.maxByOrNull { it.box.area } ?: return Cue(Phase.LOOK, HELLO)
        val b = big.box
        val eyes = (big.points[0].second + big.points[1].second) / 2
        // 脸有多亮、左右两半差多少、背后有多亮
        val g = im.gray(48, 48)
        fun mean(a: Box) = g.indices.filter { a.has((it % 48 + .5f) / 48, (it / 48 + .5f) / 48) }.let { at -> if (at.isEmpty()) 128f else at.sumOf { g[it].toDouble() }.toFloat() / at.size }
        val left = mean(Box(b.x1 + .12f * b.w, b.y1 + .2f * b.h, b.cx, b.y2 - .1f * b.h))
        val right = mean(Box(b.cx, b.y1 + .2f * b.h, b.x2 - .12f * b.w, b.y2 - .1f * b.h))
        val face = (left + right) / 2
        val all = g.average().toFloat()
        return when {
            b.w > (if (im.aspect < 1) .62f else .4f) -> step("手机拿远一点", "离太近，鼻子和脸都会显大")
            hold.down > 16 -> step("手机再抬高一点", "从下往上拍显脸大，和眼睛一样高最好")
            face < 75 && all > 1.6f * face -> step("转个身，让光照到脸上", "背后太亮，脸会黑")
            face < 45 -> step("找个亮一点的地方", "脸上光不够，拍出来不干净")
            max(left, right) > 1.9f * minOf(left, right) -> step("脸往${if (left > right) "左" else "右"}边转一点", "那边亮，脸上的光会更匀")
            faces.size == 1 && eyes > .62f -> step("手机往下压一点", "头顶太空了，人更显眼")
            faces.size == 1 && b.y1 < .03f -> step("手机往上抬一点", "头顶快切到了")
            else -> Cue(Phase.READY, if (faces.size > 1) "可以拍了，看镜头" else "可以拍了", if (faces.size > 1) "大家都在画面里" else "看镜头，不看屏幕，眼睛更有神")
        }
    }

    private companion object { const val HELLO = "把脸放进画面里" }
}
