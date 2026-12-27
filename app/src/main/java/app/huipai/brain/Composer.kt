package app.huipai.brain

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 常见毛病。 */
enum class Fault { HEAD_CUT, FACE_CUT, HEAD_EDGE, FEET_CUT, FEET_EDGE, KNEE_CUT, ELBOW_CUT, HEADROOM, SMALL, EDGE, SIDES, GAZE, PASSERBY }

/** 光挪手机解决不了，得走两步的。 */
enum class Step { BACK, CLOSER }

/**
 * 一条建议。
 * @param frame 建议的取景框。取景时可以伸到画面外（把手机移过去就看得到）；旧照片永远在画面里
 * @param good 现在这样就很好，不用动
 */
class Advice(
    val scene: Scene,
    val frame: Box,
    val good: Boolean,
    val step: Step?,
    /** 现在的画面有哪些毛病。 */
    val faults: Set<Fault>,
    /** 照建议拍以后还剩哪些毛病。 */
    val left: Set<Fault>,
    /** 照建议拍能好多少分（1～5 分制里的差）。 */
    val gain: Float,
) {
    /** 建议放大多少倍。 */
    val zoom get() = 1 / frame.w
}

/**
 * 找最好的取景框：先列几百个候选，用模型（GAIC，学的是人给照片打的构图分）逐个打分，
 * 再按摄影常识加减分：别切头切脚、头顶别太空、朝哪看就在哪边留空、放在三分线或正中间……
 * 加减分和模型的 1～5 分是同一个单位。
 */
class Composer(private val models: Models) {

    /**
     * @param live 正在取景（可以建议把手机移到画面外）；旧照片传 false
     * @param pick 人点了画面上哪里：就拍那个
     * @param least 最多裁到原来的几成宽
     */
    fun advise(im: Img, live: Boolean, pick: Pair<Float, Float>? = null, least: Float = 0f): Advice {
        val s = Scene.of(im, models, pick)
        if (s.blank) return Advice(s, Box.FULL, false, null, emptySet(), emptySet(), 0f)
        val inside = frames(s).filter { it.w >= least }
        val model = models.score(im, inside)
        val whole = if (live) emptyList() else s.whole
        val (now, faults) = rules(s, Box.FULL)
        val stay = model[0] + now

        var best = Box.FULL
        var score = stay
        fun offer(f: Box, v: Float) { if (v > score) { best = f; score = v } }
        inside.forEachIndexed { i, f -> if (i > 0) offer(f, model[i] + rules(s, f).first - .5f * whole.count { f.inter(it) in .1f * it.area.. .96f * it.area } - .42f * log2(1 / f.w) - .25f * shift(f)) }
        if (live) for (f in beyond(s)) offer(f, model[0] + rules(s, f).first - .18f - .5f * (1 - f.inter(Box.FULL)) - .25f * shift(f))

        val left = rules(s, best).second
        val step = when {
            !live -> null
            left.any { it == Fault.FEET_CUT || it == Fault.HEAD_CUT || it == Fault.SIDES } -> Step.BACK
            s.name != "主角" && Fault.SMALL in faults && (Fault.SMALL in left || best.w < .45f) -> Step.CLOSER
            else -> null
        }
        // 旧照片裁一刀就少一块：要好很多才裁；连主角都认不出来的，更要慎重
        val move = score - stay > if (live) WORTH else if (s.heroes.isEmpty() && s.name == "主角") .55f else .42f
        val good = !move && step == null && faults.none { it in SERIOUS }
        return Advice(s, if (move) best else Box.FULL, good, step, faults, if (move) left else faults, score - stay)
    }

    private fun shift(f: Box) = hypot(f.cx - .5f, f.cy - .5f)

    /** 画面里的候选框：和画面同比例，大小 × 位置；另加把主角放在三分线、正中间的，和把地平线放在三分线的。 */
    private fun frames(s: Scene): List<Box> {
        val small = s.box != null && s.box.area < .03f
        val sizes = if (small) floatArrayOf(.93f, .87f, .81f, .72f, .63f, .54f, .45f, .38f, .32f) else floatArrayOf(.93f, .87f, .81f, .75f, .69f, .63f, .57f, .51f)
        val out = LinkedHashSet<Box>()
        out += Box.FULL
        for (k in sizes) {
            val r = 1 - k
            fun add(x: Float, y: Float) {
                fun snap(v: Float) = (v.coerceIn(0f, r) * 500).roundToInt() / 500f
                out += Box(snap(x), snap(y), min(1f, snap(x) + k), min(1f, snap(y) + k))
            }
            for (i in 0..4) for (j in 0..4) add(r * i / 4, r * j / 4)
            for (x in anchorsX(s)) for (tx in THIRDS) for ((y, ts) in anchorsY(s)) for (ty in ts) add(x - tx * k, y - ty * k)
            s.horizon?.let { h -> for (x in floatArrayOf(0f, r / 2, r)) for (t in floatArrayOf(.34f, .66f)) add(x, h - t * k) }
        }
        return out.toList()
    }

    private fun anchorsX(s: Scene): List<Float> = when {
        s.box == null -> emptyList()
        s.kind == Kind.PERSON -> listOf(if (s.hero.box.h > .7f) s.hero.faceX else s.hero.box.cx)
        else -> listOf(s.box.cx)
    }

    private fun anchorsY(s: Scene): List<Pair<Float, FloatArray>> = when {
        s.box == null -> emptyList()
        s.kind == Kind.PERSON -> listOf(s.hero.eyeY to floatArrayOf(.28f, .34f, .4f), s.hero.box.cy to floatArrayOf(.52f))
        else -> listOf(s.box.cy to floatArrayOf(.4f, .5f, .6f))
    }

    /** 主角被切掉、太靠边时，把手机往那边移的候选框（不放大）。 */
    private fun beyond(s: Scene): List<Box> {
        val b = s.box ?: return emptyList()
        val dx = anchorsX(s).flatMap { x -> THIRDS.map { x - it } } + 0f
        val dy = buildList {
            add(0f)
            if (s.heroes.isNotEmpty()) {
                add(s.hero.eyeY - .34f)
                if (s.heroes.any { it.headCut }) add(-.08f - s.heroes.maxOf { it.head } * .6f)
                s.heroes.filter { it.feetCut }.maxOfOrNull { it.feetAt }?.let { add(it - .94f) }
            } else {
                if (b.y1 < TOUCH) add(-.12f)
                if (b.y2 > 1 - TOUCH) add(.12f)
            }
        }
        return dx.flatMap { x -> dy.map { y -> x.coerceIn(-.32f, .32f) to y.coerceIn(-.32f, .32f) } }.distinct()
            .map { (x, y) -> Box(x, y, 1 + x, 1 + y) }.filter { shift(it) > .04f }
    }

    /** 摄影常识：给一个取景框加减分，顺便记下毛病。 */
    private fun rules(s: Scene, c: Box): Pair<Float, Set<Fault>> {
        var q = 0f
        val bad = LinkedHashSet<Fault>()
        fun x(v: Float) = (v - c.x1) / c.w
        fun y(v: Float) = (v - c.y1) / c.h
        fun near(v: Float, at: Float, width: Float) = exp(-((v - at) / width).let { it * it })
        fun out(b: Box) = 1 - b.inter(c) / max(1e-6f, b.area)

        if (s.heroes.isNotEmpty()) {
            for (p in s.heroes) {
                val tall = p.box.h / c.h
                val top = y(if (p.headCut) -p.head * .6f else p.top)
                if (top < -.01f && (p.headCut || p.top > .012f)) { q -= if (p.headCut) 1f else 2.5f; bad += Fault.HEAD_CUT }
                else if (top < .025f && p.top > .012f && tall < 1.6f) { q -= .45f; bad += Fault.HEAD_EDGE }
                val half = p.head * .42f / s.aspect / c.w
                if (x(p.faceX) - half < 0 || x(p.faceX) + half > 1) { q -= 2f; bad += Fault.FACE_CUT }

                // 下边切在哪：脚、膝盖、手肘都不能切
                if (p.full) {
                    val foot = y(p.ankles.maxOf { it[1] })
                    if (foot > 1 - .012f) { q -= 1.1f; bad += Fault.FEET_CUT } else if (foot > 1 - .045f) { q -= .35f; bad += Fault.FEET_EDGE }
                } else if (p.box.y2 >= c.y2 - .012f && !(p.feetCut && c.y2 >= p.feetAt + .02f)) {
                    val r = .028f * c.h + .012f
                    val knee = p.knees.maxOfOrNull { it[1] }
                    val cut = when {
                        p.ankles.any { abs(it[1] - c.y2) < r * 1.6f } -> Fault.FEET_CUT
                        knee != null && knee < c.y2 - .06f * max(.2f, p.box.h) -> Fault.FEET_CUT
                        knee != null && abs(knee - c.y2) < r -> Fault.KNEE_CUT
                        knee == null && p.elbows.any { abs(it[1] - c.y2) < r * .8f } -> Fault.ELBOW_CUT
                        else -> null
                    }
                    if (cut != null) { q -= .55f; bad += cut }
                }
                if (s.keep == s.box) for (side in floatArrayOf(if (p.box.x1 > .01f) x(p.box.x1) else 0f, if (p.box.x2 < .99f) 1 - x(p.box.x2) else 0f)) if (side < -.03f) q -= .5f
            }
            val b = s.box!!
            val tall = b.h / c.h
            if (s.single) {
                val p = s.hero
                val at = x(if (tall > .75f) p.faceX else p.box.cx)
                val g = p.gaze
                q += .35f * maxOf(near(at, 1 / 3f, .075f) * if (g < -.45f) .1f else 1f, near(at, .5f, .075f) * if (abs(g) < .45f) .8f else .2f, near(at, 2 / 3f, .075f) * if (g > .45f) .1f else 1f)
                if (at < .16f || at > .84f) q -= .5f
                if (abs(g) > .45f) {
                    val l = x(p.box.x1)
                    val r = 1 - x(p.box.x2)
                    if (if (g > 0) r < l - .12f else l < r - .12f) { q -= .35f; bad += Fault.GAZE }
                }
                if (tall < .95f && ((p.box.x1 < TOUCH && c.x1 > -.04f) != (p.box.x2 > 1 - TOUCH && c.x2 < 1.04f))) { q -= .4f; bad += Fault.EDGE }
                if (tall in .24f.. .95f && p.full) q += .15f
            } else {
                q += .35f * near((x(b.x1) + x(b.x2)) / 2, .5f, .09f)
                if (abs(x(b.x1) - (1 - x(b.x2))) > .3f) q -= .2f
                if (tall < .95f) {
                    val l = b.x1 < TOUCH && c.x1 > -.04f
                    val r = b.x2 > 1 - TOUCH && c.x2 < 1.04f
                    if (l && r) { q -= .4f; bad += Fault.SIDES } else if (l || r) { q -= .4f; bad += Fault.EDGE }
                }
            }
            val room = y(min(s.heroes.minOf { it.top }, s.above ?: 1f))      // 头顶上有高塔、大象，就不叫空
            if (s.above != null && s.above > .012f && room < 0) q -= .8f
            val limit = if (tall > .62f) .2f else if (tall > .4f) .34f else .6f
            if (room > limit) { q -= min(1f, (room - limit) * 3); bad += Fault.HEADROOM }
            if (tall < .24f) { q -= min(.8f, (.24f - tall) * 4); bad += Fault.SMALL }
            val k = s.keep!!
            if (k != b && k.x1 > .012f && k.x2 < .988f && out(k) > .04f) q -= .7f
        } else if (s.box != null) {
            val b = s.box
            val whole = b.x1 > .012f && b.y1 > .012f && b.x2 < .988f && b.y2 < .988f
            val lost = out(b)
            if (lost > .01f) q -= (if (whole) 2.2f else .6f) * min(1f, lost * 5)
            val l = x(b.x1); val t = y(b.y1); val r = 1 - x(b.x2); val d = 1 - y(b.y2)
            val size = b.area / c.area
            val margin = minOf(l, t, r, d)
            if (whole && margin in 0f.. .03f) { q -= .35f; bad += Fault.EDGE }
            if (!whole && b.area < .45f) {      // 有一边被切掉、对面还有空：移过去就能拍全
                val cutX = (b.x1 < TOUCH && c.x1 > -.05f) != (b.x2 > 1 - TOUCH && c.x2 < 1.05f)
                val cutY = (b.y1 < TOUCH && c.y1 > -.05f) != (b.y2 > 1 - TOUCH && c.y2 < 1.05f)
                if (cutX || cutY) { q -= .4f; bad += Fault.EDGE }
            }
            val cx = x(b.cx)
            q += .3f * max(max(near(cx, 1 / 3f, .08f), near(cx, 2 / 3f, .08f)), near(cx, .5f, .08f) * if (size > .16f) .95f else .55f)
            q += .12f * maxOf(near(y(b.cy), .4f, .1f), near(y(b.cy), .5f, .1f), near(y(b.cy), .6f, .1f))
            val seen = max(size, .29f * (max(b.w / c.w, b.h / c.h)).let { it * it })        // 塔、柱子细长，面积小也不算小
            if (seen < .035f) { q -= min(.7f, (.035f - seen) * 18); bad += Fault.SMALL }
        }
        // 地平线放在三分线上，别放正中间
        if (s.horizon != null && s.horizon > c.y1 && s.horizon < c.y2 && (s.box == null || s.box.area / c.area < .12f)) {
            val h = y(s.horizon)
            q += .28f * max(near(h, .34f, .07f), near(h, .66f, .07f))
            if (h in .46f.. .54f) q -= .12f
        }
        // 边上切到半个的路人
        val cut = s.people.count { p ->
            p !in s.heroes && p.box.area / c.area > .004f && (out(p.box) in .08f.. .92f ||
                out(p.box) < .08f && (p.box.x1 < .01f && c.x1 < .01f || p.box.x2 > .99f && c.x2 > .99f))
        }
        if (cut > 0) { q -= min(.5f, .22f * cut); bad += Fault.PASSERBY }
        return q to bad
    }

    private companion object {
        val THIRDS = listOf(1 / 3f, .5f, 2 / 3f)
        const val TOUCH = .006f
        /** 有这些毛病就不能夸“这样就好”。 */
        val SERIOUS = setOf(Fault.HEAD_CUT, Fault.FACE_CUT, Fault.FEET_CUT, Fault.KNEE_CUT, Fault.HEADROOM, Fault.GAZE, Fault.SIDES)
        /** 至少好这么多才值得让人动手机。 */
        const val WORTH = .22f
    }
}
