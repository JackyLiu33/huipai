package app.huipai.brain

import kotlin.math.hypot

/**
 * 人在脸上点过的：哪里的留着，哪里的去掉。记的是在脸上的位置，以后每张照片都照办。
 * 一处这样记：离脸上 478 个点里的哪个最近，从它往右、往下巴各走多远（脸宽、脸长的几分之几）；换个角度、换个远近也对得上。
 * 左右按照镜子的来，自拍就是这么存的；别人拍的，要用左右翻过来认出的那些点（[Models.mesh] 的 flip）。
 */
class Moles private constructor(private val all: List<Said>) {
    /** [until]：到什么时候为止。痣一直在，痘过一阵就好了。 */
    private class Said(val near: Int, val across: Float, val down: Float, val keep: Boolean, val until: Long)

    /** 一张脸：[p] 是那些点，三个数一个。 */
    private class Frame(val p: FloatArray) {
        fun x(i: Int) = p[3 * i]
        fun y(i: Int) = p[3 * i + 1]
        val ax = x(454) - x(234); val ay = y(454) - y(234)      // 从左脸到右脸
        val bx = x(152) - x(10); val by = y(152) - y(10)        // 从额头到下巴
        fun at(s: Said) = x(s.near) + s.across * ax + s.down * bx to y(s.near) + s.across * ay + s.down * by
    }

    /** 在这张脸上各是哪里。三个数一处：x、y，1 留着、0 去掉。 */
    fun on(mesh: FloatArray) = Frame(mesh).let { f -> all.flatMap { s -> f.at(s).let { (x, y) -> listOf(x, y, if (s.keep) 1f else 0f) } }.toFloatArray() }

    /** 又在 [mesh] 这张脸的 (x, y) 点了一处。同一个地方以前说过的不算了。 */
    fun say(mesh: FloatArray, x: Float, y: Float, keep: Boolean, until: Long): Moles {
        val f = Frame(mesh)
        val n = (0 until 468).minBy { hypot(f.x(it) - x, f.y(it) - y) }
        val dx = x - f.x(n)
        val dy = y - f.y(n)
        val d = f.ax * f.by - f.ay * f.bx
        val same = .03f * hypot(f.ax, f.ay)
        return Moles(all.filter { s -> f.at(s).let { (u, v) -> hypot(u - x, v - y) > same } } + Said(n, (dx * f.by - dy * f.bx) / d, (f.ax * dy - f.ay * dx) / d, keep, until))
    }

    /** 存起来的样子。 */
    override fun toString() = all.joinToString(";") { "${it.near} ${it.across} ${it.down} ${if (it.keep) 1 else 0} ${it.until}" }

    companion object {
        /** 从存着的 [s] 读回来，过期的不要。 */
        fun of(s: String, now: Long) = Moles(s.split(";").filter { it.isNotEmpty() }.map { it.split(" ") }.map { (n, a, b, k, u) -> Said(n.toInt(), a.toFloat(), b.toFloat(), k == "1", u.toLong()) }.filter { it.until > now })
    }
}
