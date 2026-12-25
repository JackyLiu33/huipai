package app.huipai.track

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 画面的整体移动：平移 + 缩放 + 转动。
 * 坐标以画面中心为原点、画面长边为 1。点 p 移动后在 m·p + t（m、t 当复数看）。
 */
data class Move(val mx: Float, val my: Float, val tx: Float, val ty: Float) {
    fun x(px: Float, py: Float) = mx * px - my * py + tx
    fun y(px: Float, py: Float) = my * px + mx * py + ty
    /** 先做 o，再做自己。 */
    operator fun times(o: Move) = Move(mx * o.mx - my * o.my, mx * o.my + my * o.mx, x(o.tx, o.ty), y(o.tx, o.ty))
    val scale get() = hypot(mx, my)
    fun inverse(): Move { val n = mx * mx + my * my; val a = mx / n; val b = -my / n; return Move(a, b, -(a * tx - b * ty), -(b * tx + a * ty)) }

    companion object {
        val NONE = Move(1f, 0f, 0f, 0f)
    }
}

/** 一帧黑白小图和它的两级缩小图；每个点都减去周围平均、除以周围反差，明暗变化就不影响跟踪。 */
class Frame(val w: Int, val h: Int, gray: FloatArray) {
    class Level(val w: Int, val h: Int, val v: FloatArray)

    val levels: List<Level> = buildList {
        var g = gray
        var lw = w
        var lh = h
        repeat(3) {
            add(Level(lw, lh, flatten(g, lw, lh)))
            val nw = lw / 2
            val nh = lh / 2
            g = FloatArray(nw * nh) { i -> val p = i / nw * 2 * lw + i % nw * 2; (g[p] + g[p + 1] + g[p + lw] + g[p + lw + 1]) / 4 }
            lw = nw
            lh = nh
        }
    }

    private companion object {
        const val R = 4

        fun flatten(g: FloatArray, w: Int, h: Int): FloatArray {
            val s = DoubleArray((w + 1) * (h + 1))
            val q = DoubleArray((w + 1) * (h + 1))
            for (y in 0 until h) {
                var a = 0.0
                var b = 0.0
                for (x in 0 until w) {
                    val v = g[y * w + x].toDouble()
                    a += v; b += v * v
                    val i = (y + 1) * (w + 1) + x + 1
                    s[i] = s[i - w - 1] + a
                    q[i] = q[i - w - 1] + b
                }
            }
            return FloatArray(w * h) { i ->
                val x = i % w
                val y = i / w
                val x1 = max(0, x - R); val x2 = min(w, x + R + 1)
                val a = max(0, y - R) * (w + 1); val b = min(h, y + R + 1) * (w + 1)
                val n = (x2 - x1) * (b - a) / (w + 1)
                val mean = (s[b + x2] - s[b + x1] - s[a + x2] + s[a + x1]) / n
                val varr = (q[b + x2] - q[b + x1] - q[a + x2] + q[a + x1]) / n - mean * mean
                ((g[i] - mean) / sqrt(max(0.0, varr) + 16.0)).toFloat()
            }
        }
    }
}

/**
 * 让圆点粘在景物上：记住一张参考图，之后每一帧都算出画面相对它怎么移动了。
 * 做法是经典的直接对齐（反向合成 Lucas-Kanade，由粗到细），画面里走动的人会被自动降权。
 */
class Tracker {
    private var ref: Frame? = null
    private var base = Move.NONE        // 起点 → 参考图
    private var now = Move.NONE         // 参考图 → 当前帧
    private var last = Move.NONE        // 上一帧的 now，用来估速度

    /** 跟得有多准，0..1；低于 [LOST] 就是跟丢了。 */
    var trust = 1f
        private set

    /** 起点到当前帧的总移动。 */
    val total get() = now * base

    /** 请人帮拍时参考图不许换：始终对着定好的那一张。 */
    private var pinned = false

    fun start(f: Frame, pin: Boolean = false) {
        pinned = pin
        ref = f
        base = Move.NONE
        now = Move.NONE
        last = Move.NONE
        trust = 1f
    }

    /** 把起点改成过去某一刻：[then] 是那一刻的 [total]。 */
    fun rebase(then: Move) {
        base *= then.inverse()
    }

    /** 陀螺仪和画面说法一致的程度。对不上（比如某台手机方向相反）就不用陀螺仪。 */
    var agree = .5f
        private set

    /** 陀螺仪算出的移动要乘几倍才和画面一样大：有的手机报的焦距不准，边用边校。 */
    var gain = 1f
        private set
    private var checks = 0
    var note = ""

    /** @param gyro 陀螺仪算出的“上一帧到这一帧”的移动；没有就传 null */
    fun next(f: Frame, gyro: Move?) {
        val r = ref!!
        val turn = gyro?.takeIf { agree > .2f }?.let { Move(it.mx, it.my, it.tx * gain, it.ty * gain) }
        val same = Move(now.mx, now.my, now.tx, now.ty)
        val coast = Move(now.mx, now.my, 2 * now.tx - last.tx, 2 * now.ty - last.ty)
        val guess = listOfNotNull(coast, same, turn?.let { it * now }).maxBy { match(r.levels[2], f.levels[2], it) }
        var m = guess
        for (l in 2 downTo 0) m = align(r.levels[l], f.levels[l], m, if (l == 2) 10 else if (l == 1) 6 else 4)
        trust = match(r.levels[1], f.levels[1], m)
        val held = turn?.let { it * now } ?: now
        note = "像%.2f 画面%.3f,%.3f 陀螺%.3f,%.3f".format(trust, m.tx, m.ty, held.tx, held.ty)
        if (gyro != null && trust > SURE && hypot(gyro.tx, gyro.ty) > .008f) {
            val dx = m.tx - now.tx
            val dy = m.ty - now.ty
            val g = hypot(gyro.tx, gyro.ty)
            val along = (dx * gyro.tx + dy * gyro.ty) / g
            val alike = along / (hypot(dx, dy) + 1e-6f)
            agree += .1f * (alike - agree)
            if (alike > .8f) { checks++; gain += (along / g - gain) / min(checks, 20) }
        }
        // 白墙、条纹会让画面看走眼：陀螺仪说的位置也差不多对得上，就信陀螺仪。
        // 对不上就还是信画面：手机平移着走，陀螺仪是不知道的
        if (turn != null && checks > 3 && hypot(m.tx - held.tx, m.ty - held.ty) > .02f + .5f * hypot(turn.tx, turn.ty)) {
            val there = match(r.levels[1], f.levels[1], held)
            if (there > trust - .15f) { m = held; trust = there }
        }
        // 一下子动得太快：在附近找一遍，要很像才算找到
        if (trust < LOST) { m = around(f, held); if (trust < FOUND) trust = 0f }
        last = now
        now = if (trust >= LOST) m else held
        // 看到的内容和参考图差得多了，就换一张参考图接着跟
        if (!pinned && trust >= SURE && (hypot(now.tx, now.ty) > .28f || now.scale !in .8f..1.25f)) {
            base = now * base
            ref = f
            now = Move.NONE
            last = Move.NONE
        }
    }

    /** 手机离开过又回来了：在 [guess] 附近重新找参考图。找到返回 true。 */
    fun seek(f: Frame, guess: Move): Boolean {
        now = around(f, guess)
        last = now
        return trust > FOUND
    }

    private fun around(f: Frame, guess: Move): Move {
        val r = ref!!
        val near = floatArrayOf(-.12f, -.06f, 0f, .06f, .12f)
        var m = near.flatMap { x -> near.map { y -> Move(guess.mx, guess.my, guess.tx + x, guess.ty + y) } }.maxBy { match(r.levels[2], f.levels[2], it) }
        for (l in 2 downTo 0) m = align(r.levels[l], f.levels[l], m, 10)
        trust = match(r.levels[1], f.levels[1], m)
        return m
    }

    private fun align(a: Frame.Level, b: Frame.Level, start: Move, rounds: Int): Move {
        val w = a.w
        val h = a.h
        val len = max(w, h).toFloat()
        val cx = (w - 1) / 2f
        val cy = (h - 1) / 2f
        var m = start
        val step = if (w * h > 10000) 2 else 1
        val s = FloatArray(14)
        for (k in 0 until rounds) {
            s.fill(0f)
            for (y in 2 until h - 2 step step) for (x in 2 until w - 2 step step) {
                val i = y * w + x
                val px = (x - cx) / len
                val py = (y - cy) / len
                val v = sample(b, m.x(px, py) * len + cx, m.y(px, py) * len + cy)
                if (v.isNaN()) continue
                val gx = (a.v[i + 1] - a.v[i - 1]) * .5f * len
                val gy = (a.v[i + w] - a.v[i - w]) * .5f * len
                val d = v - a.v[i]
                val wt = 1 / (1 + d * d * 1.5f)
                val j0 = gx * px + gy * py
                val j1 = gy * px - gx * py
                s[0] += wt * j0 * j0; s[1] += wt * j0 * j1; s[2] += wt * j0 * gx; s[3] += wt * j0 * gy
                s[4] += wt * j1 * j1; s[5] += wt * j1 * gx; s[6] += wt * j1 * gy
                s[7] += wt * gx * gx; s[8] += wt * gx * gy; s[9] += wt * gy * gy
                s[10] += wt * j0 * d; s[11] += wt * j1 * d; s[12] += wt * gx * d; s[13] += wt * gy * d
            }
            val e = solve(s) ?: return m
            // 把这一步的小移动反过来合成进去
            val dx = 1 + e[0]
            val dy = e[1]
            val n = dx * dx + dy * dy
            val nx = (m.mx * dx + m.my * dy) / n
            val ny = (m.my * dx - m.mx * dy) / n
            m = Move(nx, ny, m.tx - (nx * e[2] - ny * e[3]), m.ty - (ny * e[2] + nx * e[3]))
            if (abs(e[2]) + abs(e[3]) < .0004f && abs(e[0]) + abs(e[1]) < .0006f) break
        }
        return m
    }

    /** 两张图照 m 叠起来有多像，-1..1。重叠太少算不像。 */
    private fun match(a: Frame.Level, b: Frame.Level, m: Move): Float {
        val len = max(a.w, a.h).toFloat()
        val cx = (a.w - 1) / 2f
        val cy = (a.h - 1) / 2f
        var ab = 0f; var aa = 1e-3f; var bb = 1e-3f
        var n = 0
        for (y in 1 until a.h - 1) for (x in 1 until a.w - 1) {
            val px = (x - cx) / len
            val py = (y - cy) / len
            val v = sample(b, m.x(px, py) * len + cx, m.y(px, py) * len + cy)
            if (v.isNaN()) continue
            val u = a.v[y * a.w + x]
            ab += u * v; aa += u * u; bb += v * v; n++
        }
        return if (n < a.w * a.h / 6) -1f else ab / sqrt(aa * bb)
    }

    private fun sample(l: Frame.Level, x: Float, y: Float): Float {
        if (!(x >= 0 && y >= 0 && x < l.w - 1 && y < l.h - 1)) return Float.NaN
        val i = x.toInt()
        val j = y.toInt()
        val fx = x - i
        val fy = y - j
        val p = j * l.w + i
        return (l.v[p] * (1 - fx) + l.v[p + 1] * fx) * (1 - fy) + (l.v[p + l.w] * (1 - fx) + l.v[p + l.w + 1] * fx) * fy
    }

    /** 解 4×4 对称方程组；画面太平（白墙、天空）解不出来就返回 null。 */
    private fun solve(s: FloatArray): FloatArray? {
        val a = arrayOf(
            floatArrayOf(s[0], s[1], s[2], s[3], s[10]), floatArrayOf(s[1], s[4], s[5], s[6], s[11]),
            floatArrayOf(s[2], s[5], s[7], s[8], s[12]), floatArrayOf(s[3], s[6], s[8], s[9], s[13]),
        )
        for (i in 0..3) {
            val p = (i..3).maxBy { abs(a[it][i]) }
            if (abs(a[p][i]) < 1f) return null
            val t = a[i]; a[i] = a[p]; a[p] = t
            for (r in i + 1..3) { val f = a[r][i] / a[i][i]; for (c in i..4) a[r][c] -= f * a[i][c] }
        }
        val o = FloatArray(4)
        for (i in 3 downTo 0) { var v = a[i][4]; for (c in i + 1..3) v -= a[i][c] * o[c]; o[i] = v / a[i][i] }
        return o
    }

    companion object {
        const val LOST = .35f
        private const val SURE = .6f
        private const val FOUND = .5f
    }
}
