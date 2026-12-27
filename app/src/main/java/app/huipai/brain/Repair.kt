package app.huipai.brain

import kotlin.math.max
import kotlin.math.min

/** 一件东西有这么多在一个人的框里，就是他身上的，跟着他一起抹。 */
const val MINE = .6f

/** 照片该怎么改：先转正 [tilt] 度，再抹掉 [erase] 里的人，再裁成 [frame]。框都是转正以后的画面 0..1，[scene] 也是。 */
class Repair(val tilt: Float, val erase: List<Box>, val frame: Box, val scene: Scene)

/**
 * 照片该怎么改。有更好的构图就照着裁；边上切到一半的路人，边上收一点点能避开就收，收不掉、人又不大的就抹掉。
 * @param a 转正以后的画面得到的建议（旧照片，框都在画面里面）
 */
fun repair(a: Advice, tilt: Float): Repair {
    val s = a.scene
    val others = s.people.filter { it !in s.heroes }.map { it.box }
    var f = a.frame
    fun cut(b: Box, f: Box) = b.area > .002f && b.inter(f) > .06f * b.area && (b.x1 < f.x1 + .008f || b.x2 > f.x2 - .008f)
    if (others.none { cut(it, f) }) return Repair(tilt, emptyList(), f, s)

    // 从左右两边往里收，直到没有人是切到一半的
    var x1 = f.x1
    var x2 = f.x2
    repeat(4) {
        for (b in others) if (cut(b, Box(x1, f.y1, x2, f.y2))) if (b.cx < (x1 + x2) / 2) x1 = max(x1, b.x2 + .012f) else x2 = min(x2, b.x1 - .012f)
    }
    val k = s.keep
    if (x2 - x1 > .88f * f.w && (k == null || k.x1 > x1 + .02f && k.x2 < x2 - .02f)) f = Box(x1, f.y1, x2, f.y2)
    // 和别人挨着的、骑着车的、手伸进来端着杯子的，抹了旁边会坏，就留着
    fun alone(b: Box) = s.people.none { it.box !== b && it.box.inter(b) > .2f * min(b.area, it.box.area) } && s.held.none { it.inter(b) in .15f * min(b.area, it.area)..MINE * it.area }
    val gone = others.filter { b -> cut(b, f) && b.area < .045f && alone(b) }
    return Repair(tilt, gone, f, s)
}
