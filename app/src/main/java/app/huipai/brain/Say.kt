package app.huipai.brain

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** 一条理由：带着走的时候怎么说、做到以后怎么说。[flat] 是管左右（true）还是管上下（false），都管就是 null。 */
class Why(val tip: String, val done: String, val flat: Boolean? = null)

/** 把建议说成人话。每句都从这张画面里真实量到的变化来，量不到的不说。 */
object Say {
    private fun third(x: Float) = when (x) {
        in .24f.. .42f -> "左边"
        in .58f.. .76f -> "右边"
        in .43f.. .57f -> "中间"
        else -> ""
    }

    /** 主角左右位置。大半身以上看脸，全身看整个人。 */
    private fun center(s: Scene) = if (s.kind == Kind.PERSON && s.hero.box.h > .7f) s.hero.faceX else s.box!!.cx

    /** 为什么这样拍更好，最重要的在最前面。 */
    fun why(a: Advice): List<Why> {
        val s = a.scene
        if (a.good) return listOf((if (Fault.EDGE in a.faults) "画面很匀称" else praise(s)).let { Why(it, it) })
        if (a.frame == Box.FULL) return a.faults.map { fault(it, s).second }.map { Why(it, it) }
        val c = a.frame
        val name = s.name
        val out = ArrayList<Why>()
        fun add(tip: String, done: String, flat: Boolean? = null) { out += Why(tip, done, flat) }
        fun fixed(f: Fault) = f in a.faults && f !in a.left
        val outside = c.x1 < 0 || c.x2 > 1 || c.y1 < 0 || c.y2 > 1

        if (fixed(Fault.HEAD_CUT)) add("头被切掉了，抬高一点把头拍全", "头拍全了", false)
        if (fixed(Fault.FEET_CUT) && c.y2 > 1) add("脚被切掉了，压低一点把脚拍进来", "脚拍进来了", false)
        if (fixed(Fault.FACE_CUT)) add("脸被切到了，移过去拍全", "脸拍全了")
        if (fixed(Fault.EDGE)) if (outside) add("${name}没拍全，移过去一点", "${name}拍全了") else add("${name}太贴边了，往里挪一点", "${name}离开了边缘，不挤了")
        if (fixed(Fault.GAZE)) (if (s.hero.gaze > 0) "右边" else "左边").let { add("人朝${it}看，${it}多留点空", "人看的那边留了空，不憋了", true) }
        if (Fault.HEADROOM in a.faults && (fixed(Fault.HEADROOM) || c.y1 > .06f)) add("头顶太空了，压低一点，人更显眼", "头顶不空了，人更显眼", false)
        if (fixed(Fault.HEAD_EDGE)) add("头顶给人留一点空", "头顶留了空，不挤了", false)
        if (fixed(Fault.FEET_EDGE)) add("脚下留一点地面", "脚下留了地面，站得稳", false)
        if (fixed(Fault.KNEE_CUT) && Fault.FEET_CUT !in a.left) add("正好切在膝盖上不好看，换到大腿", "没切在膝盖上，利落多了", false)
        if (fixed(Fault.ELBOW_CUT)) add("正好切在手肘上不好看，挪一点", "没切在手肘上，舒服多了", false)
        if (fixed(Fault.FEET_CUT) && c.y2 <= 1 && Fault.KNEE_CUT !in a.left) add("脚拍不全，就只拍到大腿，更利落", "只拍到大腿，利落多了", false)
        if (Fault.SMALL in a.faults && c.w < .8f) add("${name}太小了，拉近一点才突出", "拉近以后，${name}突出多了")
        if (fixed(Fault.PASSERBY)) add("边上有切到一半的人，避开更干净", "边上的路人避开了")

        if (s.box != null && s.sure) {
            val x0 = center(s)
            val x1 = (x0 - c.x1) / c.w
            fun off(x: Float) = minOf(abs(x - 1 / 3f), abs(x - .5f), abs(x - 2 / 3f))
            val to = third(x1)
            if (to != "" && to != third(x0) && off(x1) < off(x0) - .02f) when {
                to == "中间" -> add("${name}放正中间，左右一样空，很稳", "${name}在正中间，很稳", true)
                third(x0) == "中间" -> add("${name}放${to}三分之一，比正中间耐看", "${name}在${to}三分之一，比正中间耐看", true)
                else -> add("${name}放${to}三分之一，更舒服", "${name}在${to}三分之一，舒服多了", true)
            }
        }
        if (s.horizon != null && (s.box == null || s.box.area < .12f) && s.horizon > c.y1 && s.horizon < c.y2) {
            val h = (s.horizon - c.y1) / c.h
            fun off(y: Float) = min(abs(y - .34f), abs(y - .66f))
            if (abs(h - s.horizon) > .05f && off(h) < off(s.horizon) - .02f)
                if (h > .5f) add("地平线放低一点，天空更开阔", "地平线低了，天空更开阔", false) else add("天空少留一点，地平线放高", "天空少了，地平线的高度正好", false)
        }
        out += trimmed(s, c).filterNot { Fault.HEADROOM in a.faults && it.tip.startsWith("上面") }       // 头顶太空说过了
        if (c.w < .85f && Fault.SMALL !in a.faults) (if (s.box != null) name else "画面").let { add("拉近一点，${it}更${if (s.box != null) "突出" else "集中"}", "拉近以后，${it}更${if (s.box != null) "突出" else "集中"}了") }
        if (out.isEmpty()) add("挪一点点，画面更匀称", "画面更匀称了")
        return out
    }

    private fun praise(s: Scene): String {
        val at = if (s.box == null || !s.sure) "" else third(center(s))
        return when {
            s.kind == Kind.PERSON && at == "中间" -> "人在正中间，很稳"
            s.kind == Kind.PERSON && at != "" -> "人在${at}三分之一，留白刚好"
            s.kind == Kind.GROUP && at == "中间" -> "大家在正中间，很稳"
            at == "中间" -> "${s.name}在正中间，很醒目"
            at != "" -> "${s.name}在${at}三分之一，位置刚好"
            s.horizon != null && min(abs(s.horizon - .34f), abs(s.horizon - .66f)) < .08f -> "地平线的高度正好"
            else -> "画面很匀称"
        }
    }

    /** 左右、上下各看裁得最多的那一边：是乱、是空，还是没什么用。裁得多的排前面。 */
    private fun trimmed(s: Scene, c: Box): List<Why> {
        val n = Scene.GRID
        fun mean(x1: Float, y1: Float, x2: Float, y2: Float): Float {
            var sum = 0f
            var count = 0
            for (y in max(1, (y1 * n).toInt()) until min(n - 1, ceil(y2 * n).toInt())) for (x in max(1, (x1 * n).toInt()) until min(n - 1, ceil(x2 * n).toInt())) { sum += s.edges[y * n + x]; count++ }
            return if (count == 0) 0f else sum / count
        }
        val inside = mean(max(0f, c.x1), max(0f, c.y1), min(1f, c.x2), min(1f, c.y2)) + .5f
        val flat = listOf(Triple("左边", c.x1, Box(0f, 0f, c.x1, 1f)), Triple("右边", 1 - c.x2, Box(c.x2, 0f, 1f, 1f))).maxBy { it.second } to true
        val tall = listOf(Triple("上面", c.y1, Box(0f, 0f, 1f, c.y1)), Triple("下面", 1 - c.y2, Box(0f, c.y2, 1f, 1f))).maxBy { it.second } to false
        return listOf(flat, tall).filter { it.first.second >= .05f }.sortedByDescending { it.first.second }.map { (t, way) ->
            val (side, _, strip) = t
            val r = mean(strip.x1, strip.y1, strip.x2, strip.y2) / inside
            when {
                r > 1.25f -> Why("${side}有点乱，避开就干净了", "${side}避开了，画面干净", way)
                r < .55f -> Why("${side}太空了，去掉一些更饱满", "${side}不空了，画面更饱满", way)
                else -> Why("${side}没什么用，去掉更紧凑", "画面更紧凑了", way)
            }
        }
    }

    /** 要走两步的提示。 */
    fun step(a: Advice): String = when {
        a.step == Step.CLOSER -> "${a.scene.name}太小了，走近几步"
        Fault.HEAD_CUT in a.left -> "头被切掉了，后退一步"
        Fault.SIDES in a.left -> "两边都切到人了，后退一步"
        else -> "脚被切掉了，后退一步"
    }

    /** 旧照诊断：毛病 → 下次怎么拍。 */
    fun fault(f: Fault, s: Scene): Pair<String, String> = when (f) {
        Fault.HEAD_CUT -> "头被切掉了" to "手机抬高一点，头顶留一点空"
        Fault.FACE_CUT -> "脸被切到了" to "先看脸在不在画面里，再按快门"
        Fault.SIDES -> "两边都切到人了" to "后退一步，把大家都拍进来"
        Fault.HEAD_EDGE -> "头顶贴着边" to "手机抬高一点，头顶留一点空"
        Fault.FEET_CUT -> "脚被切掉了" to "后退一步，或者把手机压低一点"
        Fault.FEET_EDGE -> "脚底贴着边" to "脚下多留一点地面"
        Fault.KNEE_CUT -> "正好切在膝盖上" to "要么拍全身，要么拍到大腿"
        Fault.ELBOW_CUT -> "正好切在手肘上" to "往上或往下挪一点再拍"
        Fault.HEADROOM -> "头顶太空了" to "手机压低一点，让人往画面上面走"
        Fault.SMALL -> "${s.name}太小了" to "走近几步，或者放大再拍"
        Fault.EDGE -> edge(s)
        Fault.GAZE -> "人看的那一边太挤" to "人朝哪边看，就在哪边多留空"
        Fault.PASSERBY -> "边上有切到一半的人" to "等人走开，或者换个角度"
    }

    /** 主角没拍全（哪一边被切掉了），或者只是太贴边。 */
    private fun edge(s: Scene): Pair<String, String> {
        val b = s.box!!
        val (side, move) = when {
            b.x1 < .006f -> "左边" to "手机往左移一点"
            b.x2 > .994f -> "右边" to "手机往右移一点"
            b.y1 < .006f -> "上面" to "手机抬高一点"
            b.y2 > .994f -> "下面" to "手机压低一点"
            else -> return "${s.name}太贴边了" to "往${s.name}那边移一点，四周留点空"
        }
        return (if (s.kind == Kind.GROUP) "${side}的人没拍全" else "${s.name}${side}没拍全") to "$move，或者后退一步"
    }
}
