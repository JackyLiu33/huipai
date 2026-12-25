package app.huipai.track

import app.huipai.brain.Advice
import app.huipai.brain.Box
import app.huipai.brain.Kind
import app.huipai.brain.Say
import app.huipai.brain.Step
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class Phase {
    /** 等手机端稳、正在看 */
    LOOK,
    /** 圆点亮着，带着走 */
    GUIDE,
    /** 对准了，正在自动拉近 */
    ZOOM,
    /** 可以拍了 */
    READY,
    /** 得走两步：后退、走近 */
    STEP,
}

/** 屏幕上此刻该显示什么。坐标是取景画面里的 0..1。 */
class Cue(
    val phase: Phase,
    val title: String,
    val why: String = "",
    val dot: Pair<Float, Float>? = null,
    /** 建议取景框的四个角，从左上顺时针。 */
    val corners: List<Pair<Float, Float>>? = null,
    val step: Step? = null,
)

/** 手机此刻的姿态。 */
class Hold(
    /** 转得多快，度/秒 */
    val speed: Float,
    /** 歪了几度，正 = 顺时针 */
    val lean: Float,
    /** 镜头朝下几度 */
    val down: Float,
    /** 横着拿：0 / 90 / 180 / 270，顺时针 */
    val turned: Int,
)

/**
 * 教练：什么时候看画面、看完怎么带、什么时候算对准。
 * 不依赖安卓，电脑上能把“一个人跟着圆点走”整个模拟一遍。
 */
class Coach(
    /** 去看一眼当前画面，看完回调 [advise] */
    private val think: (Look) -> Unit,
    private val zoomTo: (Float) -> Unit,
    /** 对准了，震一下 */
    private val tick: () -> Unit,
) {
    /** 看一次画面。[pick] 是人点过的东西现在在哪（摆正后的画面 0..1）。 */
    class Look(val pick: Pair<Float, Float>?)

    /** 正在跟着的建议：目标点、取景框角，都记在看画面那一刻的坐标里。 */
    class Plan(val advice: Advice, val turned: Int, val x: Float, val y: Float, val corners: List<Pair<Float, Float>>, val since: Long) {
        val whys = Say.why(advice)
        /** 剩下的路主要是左右走，还是上下走。 */
        var flat = true
        /** 离目标最近到过多近、什么时候。好一会儿没再靠近，就是人不想往那边走。 */
        var near = 9f
        var nearAt = since
        /** 照着拍过了：手机一移开，就去看新的画面，不再往回带。 */
        var taken = false
    }

    private val tracker = Tracker()
    /** 给内测脚本看的：跟得准不准、陀螺仪方向对不对、主角是谁。 */
    val trace get() = "trust=${tracker.trust} agree=${tracker.agree} gain=${tracker.gain} hero=${plan?.advice?.scene?.let { "${it.name}@${it.box?.cx},${it.box?.cy}" }}"
    var plan: Plan? = null
        private set
    var phase = Phase.LOOK
        private set

    /** 正在等哪一次看画面的结果。 */
    private var looking: Look? = null
    private var began = false
    private var steadyFrom = 0L
    private var alignedFrom = 0L
    private var lostFrom = 0L
    private var zoomFrom = 0L
    private var thoughtAt = -10_000L
    private var turnedThen = 0
    /** 看画面那一刻，画面相对起点已经移动了多少。 */
    private var shift = Move.NONE
    /** 提示过“后退”，但退不了：这个场景里不再提。 */
    private var skip: Step? = null
    /** 自动拉近之前的倍数；0 = 没有自动拉近过。 */
    private var home = 0f
    /** 人点了要拍的东西：记在起点的坐标里，手机怎么动都粘在它上面。 */
    private var pick: Pair<Float, Float>? = null
    private var tapped: Pair<Float, Float>? = null
    /** 对准过几次。 */
    private var done = 0
    /** 刚才那一眼，画面里什么都没有。 */
    private var empty = false
    /** 正在说的话：怎么动、为什么。[saidAt] 是它最后一次还对的时间。 */
    private var said: Pair<String, String>? = null
    private var saidAt = 0L
    private var w = 120
    private var h = 160

    var cue = look(HELLO)
        private set

    fun reset() {
        home = 0f
        pick = null
        tapped = null
        empty = false
        steadyFrom = 0
        again(-10_000)
        cue = look(HELLO)
    }

    /** 人点了取景画面上的一点（0..1）：就拍它。 */
    fun pick(x: Float, y: Float) {
        reset()
        tapped = cx(x) to cy(y)
    }

    /** 人自己变焦了：重新看，点过的东西还算数。 */
    fun zoomed(now: Long) {
        home = 0f
        again(now)
    }

    /** 按了快门。 */
    fun shot() {
        plan?.taken = true
    }

    /** 点过的东西现在在哪（摆正后的画面 0..1）。 */
    fun picked(turned: Int) = pick?.let { spot(it) }?.let { upright(it.first * long / w + .5f, it.second * long / h + .5f, turned) }

    private fun spot(p: Pair<Float, Float>) = tracker.total.let { it.x(p.first, p.second) to it.y(p.first, p.second) }

    /** 从这一帧重新开始跟。 */
    private fun begin(f: Frame) {
        pick = pick?.let(::spot)
        tracker.start(f)
        began = true
    }

    /** 点过的东西跟丢了、出画面了，就不算了。 */
    private fun forget() {
        val p = pick?.let(::spot) ?: return
        if (tracker.trust < Tracker.LOST || abs(p.first) > .5f * w / long || abs(p.second) > .5f * h / long) pick = null
    }

    /** 每来一帧调一次。@param gyro 上一帧到这一帧手机转动造成的画面移动 */
    fun frame(f: Frame, now: Long, hold: Hold, zoom: Float, gyro: Move?) {
        w = f.w
        h = f.h
        if (began) tracker.next(f, gyro)
        tapped?.let { begin(f); pick = it; tapped = null }
        if (hold.speed > 9) steadyFrom = 0 else if (steadyFrom == 0L) steadyFrom = now
        val steady = steadyFrom > 0 && now - steadyFrom >= 250
        plan?.let { follow(it, now, hold, zoom) }
        if (looking == null && steady && due(now)) {
            forget()
            // 从这一帧开始跟，等看完再把结果换算到最新画面上
            if (plan == null) { begin(f); shift = Move.NONE } else shift = tracker.total
            thoughtAt = now
            turnedThen = hold.turned
            looking = Look(picked(hold.turned)).also(think)
        }
        cue = show(now, hold)
    }

    private fun due(now: Long) = when (phase) {
        Phase.LOOK -> now - thoughtAt > 350
        Phase.STEP -> now - thoughtAt > 900
        Phase.GUIDE -> now - thoughtAt > 3500
        Phase.READY -> now - thoughtAt > 2500
        Phase.ZOOM -> false
    }

    /** 看完了。 */
    fun advise(look: Look, a: Advice, now: Long) {
        if (look !== looking) return          // 中途换了场景，这次的结果作废
        looking = null
        thoughtAt = now
        empty = a.scene.blank
        if (empty) return again(now + 1000)
        val old = plan
        if (old != null && phase != Phase.STEP) {
            // 已经在带了：只有来了新主角、或者好很多，才改主意，免得圆点跳来跳去
            val fresh = place(a, now)
            val moved = hypot(fresh.x - shift.x(old.x, old.y), fresh.y - shift.y(old.x, old.y))
            val missed = pick != null && a.scene.kind != old.advice.scene.kind          // 点过的东西这次没认出来
            val stay = if (phase == Phase.GUIDE && now - old.nearAt > 2500) !a.good && moved < .1f       // 停在别处不走了：照现在的画面重新想
            else a.step != null || a.good || moved < .1f || a.gain < .4f
            if (missed || sameHero(a, old.advice) && stay) return
        }
        val since = if (old != null && a.step != null && old.advice.step == a.step) old.since else now
        if (old != null) tracker.rebase(shift)      // 起点换成看画面的那一刻
        plan = place(a, since)
        if (pick != null) pick = a.scene.box!!.let { toView(it.cx, it.cy, turnedThen) }.let { cx(it.first) to cy(it.second) }
        if (a.step != null && now - since > 5000) skip = a.step
        phase = when {
            a.step != null && a.step != skip -> Phase.STEP
            a.good || a.frame == Box.FULL -> Phase.READY
            else -> Phase.GUIDE
        }
        alignedFrom = 0
        lostFrom = 0
        said = null
    }

    private fun sameHero(a: Advice, b: Advice) = a.scene.heroes.isEmpty() == b.scene.heroes.isEmpty() && (a.scene.box == null) == (b.scene.box == null)

    private fun place(a: Advice, since: Long): Plan {
        val f = a.frame
        val t = turnedThen
        return Plan(a, t, cx(toView(f.cx, f.cy, t).first), cy(toView(f.cx, f.cy, t).second),
            listOf(f.x1 to f.y1, f.x2 to f.y1, f.x2 to f.y2, f.x1 to f.y2).map { (x, y) -> toView(x, y, t).let { cx(it.first) to cy(it.second) } }, since)
    }

    private fun follow(p: Plan, now: Long, hold: Hold, zoom: Float) {
        val m = tracker.total
        val off = hypot(m.x(p.x, p.y), m.y(p.x, p.y))
        if (off < p.near - .02f) { p.near = off; p.nearAt = now }
        if (tracker.trust >= Tracker.LOST) lostFrom = 0 else if (lostFrom == 0L) lostFrom = now
        val lost = if (lostFrom == 0L) 0 else now - lostFrom
        val gone = off > .5f || hold.turned != p.turned || lost > 1200 && off > .2f || lost > 8000
        when (phase) {
            Phase.GUIDE -> {
                if (gone) return again(now)
                if (off < NEAR && hold.speed < 20) { if (alignedFrom == 0L) alignedFrom = now } else alignedFrom = 0
                if (alignedFrom > 0 && now - alignedFrom >= 180) {
                    tick()
                    done++
                    if (home == 0f) home = zoom
                    val more = min(p.advice.zoom / m.scale, home * MOST / zoom)
                    if (more > 1.04f) { zoomTo(zoom * more); zoomFrom = now; phase = Phase.ZOOM } else phase = Phase.READY
                    thoughtAt = now
                }
            }
            Phase.ZOOM -> if (now - zoomFrom > 700) { phase = Phase.READY; thoughtAt = now }
            Phase.READY -> when {
                gone -> again(now)
                p.advice.good || p.advice.frame == Box.FULL -> if (off > .1f) again(now)
                off > AWAY * max(1f, p.advice.zoom) -> if (p.taken) again(now) else { phase = Phase.GUIDE; alignedFrom = 0; p.near = 9f }
            }
            else -> {}
        }
    }

    /** 换场景了：把自动拉近的还原，重新看。 */
    private fun again(now: Long) {
        if (home > 0) zoomTo(home)
        home = 0f
        thoughtAt = now + 350
        plan = null
        looking = null
        phase = Phase.LOOK
        alignedFrom = 0
        skip = null
        forget()
        if (pick == null) began = false
    }

    private fun look(title: String) = Cue(Phase.LOOK, title, if (pick != null) "拿稳，我看看怎么拍" else if (done < 2) "圆点一亮，就用圆环去套住它" else "想拍哪个，就点一下哪个")

    private fun show(now: Long, hold: Hold): Cue {
        val p = plan ?: return look(when {
            empty -> HELLO
            pick != null -> "好，就拍它"
            steadyFrom > 0 -> "拿稳，我看看"
            else -> HELLO
        })
        val m = tracker.total
        fun at(x: Float, y: Float) = m.x(x, y) * long / w + .5f to m.y(x, y) * long / h + .5f
        val dot = at(p.x, p.y)
        val corners = p.corners.map { at(it.first, it.second) }
        val why = p.whys.first().let { if (phase == Phase.READY) it.done else it.tip }
        return when (phase) {
            Phase.GUIDE -> {
                // 往哪边走，就说哪边的理由
                val (dx, dy) = m.x(p.x, p.y) to m.y(p.x, p.y)
                val (side, up) = (if (hold.turned % 180 == 0) dx to dy else dy to dx).let { abs(it.first) to abs(it.second) }
                if (side > 1.5f * up) p.flat = true else if (up > 1.5f * side) p.flat = false
                val (title, tip) = say(direction(dx, dy, hold.turned) to (p.whys.firstOrNull { it.flat == null || it.flat == p.flat } ?: p.whys.first()).tip, now)
                Cue(phase, title, tip, dot, corners)
            }
            Phase.ZOOM -> Cue(phase, "对准了，拿稳", why, dot, corners)
            Phase.STEP -> Cue(phase, Say.step(p.advice), if (p.advice.step == Step.BACK) "退不了也没事，等一下我换个拍法" else "走近比放大更清楚", step = p.advice.step)
            Phase.READY -> {
                val s = p.advice.scene
                when {
                    // 位置对了但歪着：还不算好，转正才变绿
                    abs(hold.lean) in 2.5f..15f -> Cue(Phase.GUIDE, if (hold.lean > 0) "手机往左转正一点" else "手机往右转正一点", "画面有点歪，黄线对齐白线就正了", dot.takeIf { !p.advice.good })
                    s.kind == Kind.PERSON && s.hero.full && s.hero.box.h > .45f && hold.down > 12 -> Cue(phase, "好，按快门", "蹲低一点拍，人更显高", dot)
                    p.advice.good -> Cue(phase, "这样就很好，直接拍", why)
                    p.advice.frame == Box.FULL -> Cue(phase, "可以拍，还能更好", why)         // 有毛病，但光挪手机帮不上
                    else -> Cue(phase, "好，按快门", why, dot)
                }
            }
            Phase.LOOK -> look("拿稳，我看看")
        }
    }

    /** 说出去的话不对了半秒，才换新的，免得闪来闪去。 */
    private fun say(new: Pair<String, String>, now: Long): Pair<String, String> {
        val old = said
        if (old == null || new.first == old.first || now - saidAt > 500) {
            if (new.first != old?.first) said = new
            saidAt = now
        }
        return said!!
    }

    /** 圆点在哪边，就让手机往哪边移。横着拿时按人看到的方向说。 */
    private fun direction(x: Float, y: Float, turned: Int): String {
        val (dx, dy) = when (turned) { 90 -> -y to x; 180 -> -x to -y; 270 -> y to -x; else -> x to y }
        val side = if (abs(dx) * 2.2f < abs(dy)) "" else if (dx > 0) "右" else "左"
        val up = if (abs(dy) * 2.2f < abs(dx)) "" else if (dy > 0) "下" else "上"
        return if (hypot(dx, dy) < .09f) "再往$side${up}一点点" else "手机往$side${up}移"
    }

    private val long get() = max(w, h).toFloat()
    private fun cx(vx: Float) = (vx - .5f) * w / long
    private fun cy(vy: Float) = (vy - .5f) * h / long

    companion object {
        private const val HELLO = "对着想拍的，停一下"
        /** 最多自动拉近几倍，再多就糊了，不如走近。 */
        private const val MOST = 2.2f
        /** 圆点离中心多近算对准、多远算又跑偏了（画面长边为 1）。 */
        private const val NEAR = .035f
        private const val AWAY = .075f

        /** 摆正后的画面坐标 → 手机竖着时的取景坐标。 */
        fun toView(u: Float, v: Float, turned: Int): Pair<Float, Float> = when (turned) {
            90 -> v to 1 - u
            180 -> 1 - u to 1 - v
            270 -> 1 - v to u
            else -> u to v
        }

        /** 反过来：取景坐标 → 摆正后的画面坐标。 */
        fun upright(x: Float, y: Float, turned: Int): Pair<Float, Float> = when (turned) {
            90 -> 1 - y to x
            180 -> 1 - x to 1 - y
            270 -> y to 1 - x
            else -> x to y
        }
    }
}
