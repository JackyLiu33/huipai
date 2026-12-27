package app.huipai.brain

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class Kind { PERSON, GROUP, ANIMAL, FOOD, OBJECT, SCENERY }

private const val SEEN = .35f

/** 画面里的一个人：框、关节点，以及由它们算出来的头顶、眼睛、朝向。 */
class Person(val box: Box, val score: Float, private val kp: Array<FloatArray>?, aspect: Float) {
    private fun seen(vararg i: Int) =
        if (kp == null) emptyList() else i.map { kp[it] }.filter { it[2] > SEEN && it[0] in -.02f..1.02f && it[1] in -.02f..1.02f }

    private val eyes = seen(1, 2)
    private val face = seen(0, 1, 2, 3, 4)
    private val shoulders = seen(5, 6)
    val elbows = seen(7, 8)
    val hips = seen(11, 12)
    val knees = seen(13, 14)
    val ankles = seen(15, 16)

    val faceX = if (face.isEmpty()) box.cx else face.map { it[0] }.average().toFloat()
    val eyeY = when {
        eyes.isNotEmpty() -> eyes.map { it[1] }.average().toFloat()
        face.isNotEmpty() -> face.map { it[1] }.average().toFloat()
        else -> box.y1 + .08f * box.h
    }
    val top = min(box.y1, eyeY)
    val head = if (face.isEmpty()) .14f * box.h else max((eyeY - top) * 2.1f, .02f * box.h)

    /** 朝向：-1 朝画面左边看，+1 朝右边看，0 看镜头或看不出来。 */
    val gaze: Float = run {
        val k = kp ?: return@run 0f
        if (k[0][2] <= SEEN) return@run 0f
        val left = k[3][2] > SEEN
        val right = k[4][2] > SEEN
        val half = abs(k[3][0] - k[4][0]) / 2
        when {
            left && right -> if (half > .004f) ((k[0][0] - (k[3][0] + k[4][0]) / 2) / half).coerceIn(-1f, 1f) else 0f
            left || right -> if (k[0][0] > (if (k[3][2] > k[4][2]) k[3] else k[4])[0]) 1f else -1f
            else -> 0f
        }
    }

    /** 正对着镜头，像是在摆姿势。 */
    val facing = eyes.size == 2 && abs(gaze) < .8f

    /** 从头到脚都在画面里。 */
    val full = ankles.isNotEmpty() && ankles.maxOf { it[1] } < .985f

    /** 看得到膝盖、看不到脚：脚被画面下边切掉了。 */
    val feetCut = !full && box.y2 > .985f && knees.isNotEmpty() && (ankles.isNotEmpty() || knees.maxOf { it[1] } < .94f - .06f * box.h)

    /** 照小腿和大腿差不多长估一下，脚应该在画面下面多远。 */
    val feetAt = if (knees.isEmpty()) 1f else {
        val knee = knees.maxOf { it[1] }
        val hip = if (hips.isEmpty()) box.y1 + .52f * box.h else hips.maxOf { it[1] }
        max(1f, knee + (knee - hip) * 1.15f)
    }

    /** 头顶被切掉一截，或者整个头都不在画面里。脸贴得很近的特写不算。 */
    val headCut = box.y1 < .008f && when {
        eyes.size == 2 -> abs(eyes[0][0] - eyes[1][0]) * aspect * 1.3f > eyeY && head < .5f
        face.isEmpty() -> shoulders.isNotEmpty() && shoulders.minOf { it[1] } < .1f
        else -> false
    }
}

/** 看懂画面：主角是谁、在哪、地平线在哪、哪里乱。 */
class Scene(
    val aspect: Float,
    val kind: Kind,
    val name: String,
    val heroes: List<Person>,
    val people: List<Person>,
    /** 主角的框；风景没有。 */
    val box: Box?,
    /** 主角的位置说得准。靠“显眼”猜出来的，太宽、重心又偏的，可能是两样东西，就别说它在正中间还是三分之一。 */
    val sure: Boolean,
    /** 主角连同他骑的、拿的东西，裁的时候要保全。 */
    val keep: Box?,
    /** 人会背着、拿着、骑着的东西。 */
    val held: List<Box>,
    /** 完完整整在画面里的东西，认不准是什么也算：别从它们中间裁过去。 */
    val whole: List<Box>,
    /** 人头顶以上还有值得拍进来的东西（高塔、雕像、大象）时，它的顶在哪。没有就是 null。 */
    val above: Float?,
    val horizon: Float?,
    val edges: FloatArray,
    /** 夜里、暗处：画面大半是黑的。 */
    val dark: Boolean,
    /** 主角要是认得的东西，它是什么（COCO 的编号）；不是就是 -1。 */
    val label: Int = -1,
    /** 桌上最大的那样吃的、喝的，编号；没有就是 -1。 */
    val dish: Int = -1,
    /** 上面是天：发蓝，又干净。 */
    val sky: Boolean = false,
) {
    val hero get() = heroes.first()
    val single get() = heroes.size == 1
    /** 每个人的头周围那一块：脸小的，凑近了找。 */
    val heads get() = people.filter { it.head * 3 < .8f }.map { p -> (1.5f * p.head).let { r -> Box(p.faceX - r / aspect, p.eyeY - r, p.faceX + r / aspect, p.eyeY + r).clip() } }
    /** 镜头被挡住、对着白墙：画面里什么都没有。 */
    val blank = edges.count { it > 5 } < 30

    companion object {
        const val GRID = 96

        /** @param pick 人点了画面上哪里：就拍那个 */
        fun of(im: Img, models: Models, pick: Pair<Float, Float>? = null): Scene {
            val edges = edges(im)
            val dark = im.gray(48, 48).sorted()[48 * 24] < 50
            Scene(im.aspect, Kind.SCENERY, "主角", emptyList(), emptyList(), null, false, null, emptyList(), emptyList(), null, null, edges, dark).let { if (it.blank) return it }
            val things = models.things(im)
            val people = people(models.bodies(im), things, im.aspect)
            val known = things.filter { Names.interest(it.label) > 0 }
            fun pull(t: Thing) = weight(t.box, t.score) * Names.interest(t.label)
            var glance: Glance? = null
            var heroes = emptyList<Person>()
            var found = emptyList<Thing>()
            if (pick == null) {
                heroes = posing(people)
                val pet = known.filter { Names.isAnimal(it.label) && it.score > .6f }.maxByOrNull(::pull)
                if (heroes.isEmpty()) {
                    val g = Glance(models.focus(im)).also { glance = it }
                    heroes = alike(people).takeIf { g.share(it.map(Person::box)) > .35f }.orEmpty()
                    if (heroes.isEmpty()) found = noticed(known, g, ::pull)
                } else if (pet != null && pull(pet) > 2.2f * heroes.maxOf { weight(it.box, it.score) }) {      // 动物比人抢眼得多
                    heroes = emptyList()
                    found = listOf(pet)
                }
            } else {
                // 点了哪个人就拍哪个人；点的是合影里的一个，就还是拍大家
                heroes = people.filter { pick in it.box }.minByOrNull { hypot((it.faceX - pick.first) * im.aspect, it.eyeY - pick.second) / it.head }
                    ?.let { p -> posing(people).takeIf { p in it } ?: listOf(p) }.orEmpty()
                if (heroes.isEmpty()) found = listOfNotNull(things.filter { it.label != 0 && it.box.area < .8f && pick in it.box }.minByOrNull { it.box.area })
                if (heroes.isEmpty() && found.isEmpty()) glance = Glance(models.focus(im))
            }

            val kind: Kind
            var name = if (pick == null) "主角" else "它"
            val box: Box?
            var sure = true
            var keep: Box? = null
            if (heroes.isNotEmpty()) {
                kind = if (heroes.size == 1) Kind.PERSON else Kind.GROUP
                name = if (heroes.size == 1) "人" else "大家"
                box = heroes.map { it.box }.reduce(Box::union)
                keep = things.filter { t -> t.score > .5f && Names.isGear(t.label) && heroes.any { it.box.inter(t.box) > .15f * min(t.box.area, it.box.area) } }
                    .fold(box) { a, t -> a.union(t.box) }
            } else if (found.isNotEmpty()) {
                val t = found[0]
                box = found.map { it.box }.reduce(Box::union)
                kind = if (Names.isAnimal(t.label)) Kind.ANIMAL else if (Names.isFood(t.label)) Kind.FOOD else Kind.OBJECT
                if (t.score > .8f) name = Names.of(t.label) ?: name
            } else {
                val part = glance!!.standout(im.aspect, pick)
                box = part?.box
                sure = part != null && part.box.w < .45f && abs(part.x - part.box.cx) < .04f
                kind = if (box == null) Kind.SCENERY else Kind.OBJECT
            }
            val top = heroes.minOfOrNull { it.top }
            val above = if (top != null && top > .15f) (glance ?: Glance(models.focus(im))).above(top, heroes.map { it.box }, edges) else null
            val held = things.filter { it.score > .5f && Names.isHeld(it.label) }.map { it.box }
            val whole = things.filter { it.score > .35f && it.box.area > .004f && it.box.x1 > .01f && it.box.y1 > .01f && it.box.x2 < .99f && it.box.y2 < .99f }.map { it.box }
            return Scene(im.aspect, kind, name, heroes, people, box, sure, keep ?: box, held, whole, above, horizon(im), edges, dark,
                found.firstOrNull()?.label ?: -1, things.filter { it.label != 39 && Names.isDish(it.label) && it.score > .6f && it.box.area > .03f }.maxByOrNull { it.box.area }?.label ?: -1,
                im.planes(16, 16).map { it.take(64).average() }.let { (r, _, b) -> b > 95 && b > 1.05 * r } && edges.take(GRID * GRID / 4).average() < 9)
        }

        /** 摆好了要拍的人：够大，或者虽然远但正对着镜头。路过的、远处的不算。 */
        private fun posing(people: List<Person>) = alike(people).takeIf { all -> all.any { it.box.h > .24f || it.facing && it.box.h > .1f } }.orEmpty()

        /** 最抢眼的人，和跟他差不多抢眼的。一大片小人是人群，不算。 */
        private fun alike(people: List<Person>): List<Person> {
            val big = people.firstOrNull() ?: return emptyList()
            if (people.size >= 8 && people.maxOf { it.box.area } < .03f) return emptyList()
            return people.filter { it.box.area >= .3f * big.box.area && weight(it.box, it.score) >= .5f * weight(big.box, big.score) }
        }

        /**
         * 认得的东西里谁是主角，同一种的几个算一起。
         * 猫狗、一盘菜，够大就是；别的得真的显眼，楼前面停的车、墙角的椅子不算。
         */
        private fun noticed(known: List<Thing>, g: Glance, pull: (Thing) -> Float): List<Thing> =
            known.filter { it.box.area > .003f && it.score > if (it.box.area < .01f || Names.isPlain(it.label)) .8f else .6f }.groupBy { it.label }.values.map { all ->
                val best = all.maxBy(pull)
                val same = all.filter { it.box.area > .35f * best.box.area }
                (if (same.size in 2..4) listOf(best) + (same - best) else listOf(best)).let { it to g.share(it.map(Thing::box)) }
            }.filter { (all, share) ->
                val t = all[0]
                val area = all.map { it.box.area }.sum()
                share > .35f || when {
                    Names.isAnimal(t.label) -> !g.blank && (area > .03f || area > .01f && t.score > .8f)
                    Names.isDish(t.label) -> area > .04f && t.score > .7f
                    else -> false
                } || g.blank && t.score > .85f && area > .006f && !Names.isPlain(t.label)
            }.maxByOrNull { (all, share) -> pull(all[0]) * (.3f + share) }?.first.orEmpty()

        /** 越大、越靠中间、越有把握，越像主角。 */
        private fun weight(b: Box, score: Float) = sqrt(b.area) * (1 - .6f * hypot(b.cx - .5f, b.cy - .5f)) * score

        private fun people(bodies: List<Body>, things: List<Thing>, aspect: Float): List<Person> {
            val left = bodies.toMutableList()
            val out = ArrayList<Person>()
            for (t in things) if (t.label == 0 && t.score >= .5f) {
                val b = left.maxByOrNull { it.box.iou(t.box) }?.takeIf { it.box.iou(t.box) > .4f }
                if (b != null) {
                    left -= b
                    out += Person((if (b.box.iou(t.box) > .6f) t.box.union(b.box) else t.box).clip(), t.score, b.kp, aspect)
                } else if (t.score > .6f) out += Person(t.box, t.score, null, aspect)
            }
            for (b in left) if (b.score > .6f && out.none { it.box.iou(b.box) > .4f } && things.none { it.label != 0 && it.score > .5f && it.box.iou(b.box) > .5f })
                out += Person(b.box.clip(), b.score, b.kp, aspect)
            // 搂在一起的人，框几乎重叠、把握也低，但脸清清楚楚在另一个地方：也是一个人
            for (b in left) if (b.kp.take(3).all { it[2] > .8f } && out.all { hypot((it.faceX - b.kp[0][0]) * aspect, it.eyeY - b.kp[0][1]) > .4f * it.head })
                out += Person(b.box.clip(), .8f, b.kp, aspect)
            // 电视、手机屏幕里的人不算
            return out.filter { p -> things.none { Names.isScreen(it.label) && p.box.inter(it.box) > .85f * p.box.area } }
                .sortedByDescending { weight(it.box, it.score) }
        }

        /**
         * 地平线：上面一整片平滑（天空），下面紧接着一条横贯画面的明暗分界。
         * 两个条件都满足才算，免得把桌沿、墙角当成地平线。
         */
        private fun horizon(im: Img): Float? {
            val n = 64
            val p = im.planes(n, n).map { soft(it, n) }
            val depth = IntArray(n) { x ->
                val c = FloatArray(3) { p[it][x] }
                var y = 1
                while (y < n) {
                    var away = 0f
                    var step = 0f
                    for (k in 0..2) { away += abs(p[k][y * n + x] - c[k]); step += abs(p[k][y * n + x] - p[k][(y - 1) * n + x]) }
                    if (away > 41f || step > 25f) break
                    for (k in 0..2) c[k] = c[k] * .9f + p[k][y * n + x] * .1f
                    y++
                }
                y
            }.sorted()
            val sky = depth[n / 2] / n.toFloat()
            val l = FloatArray(n * n) { (p[0][it] + p[1][it] + p[2][it]) / 765f }
            var best = 0f
            var row = 0
            for (y in 6 until n - 7) {
                var sum = 0f
                var abs = 0f
                for (x in 0 until n) { val d = l[(y + 1) * n + x] - l[(y - 1) * n + x]; sum += d; abs += abs(d) }
                val q = abs(sum) / n * (abs(sum) / (abs + .006f))          // 整行往同一个方向变，才是一条线
                if (q > best) { best = q; row = y }
            }
            val y = (row + .5f) / n
            // 两边的天空都要够深、深度差不多，才是远处的地平线
            val level = depth[n * 5 / 6] - depth[n / 6] < n * .28f
            return y.takeIf { best > .035f && sky > .12f && abs(sky - y) < .1f && level }
        }

        private fun soft(a: FloatArray, n: Int): FloatArray {
            val t = FloatArray(a.size) { i -> val x = i % n; .27f * a[i - if (x > 0) 1 else 0] + .46f * a[i] + .27f * a[i + if (x < n - 1) 1 else 0] }
            return FloatArray(a.size) { i -> .27f * t[if (i >= n) i - n else i] + .46f * t[i] + .27f * t[if (i < a.size - n) i + n else i] }
        }

        /** 96×96 的边缘强度图：哪里花、哪里空。 */
        private fun edges(im: Img): FloatArray {
            val n = GRID
            val g = im.gray(n, n)
            return FloatArray(n * n) { i ->
                val x = i % n
                val y = i / n
                if (x == 0 || y == 0 || x == n - 1 || y == n - 1) 0f else hypot(g[i + 1] - g[i - 1], g[i + n] - g[i - n])
            }
        }
    }
}

/** 一眼看过去什么最显眼：320×320，每个点 0..1。 */
private class Glance(private val m: FloatArray) {
    /** 连成一片的显眼部分。[x] 是重心的左右位置。 */
    class Part(val size: Int, val sure: Float, val box: Box, val x: Float) {
        fun with(o: Part) = Part(size + o.size, sure, box.union(o.box), (x * size + o.x * o.size) / (size + o.size))
    }

    private val n = 320
    private val all = m.sumOf { if (it > .5f) it.toDouble() else 0.0 }.toFloat()

    /** 没什么特别显眼的。 */
    val blank get() = all < .004f * n * n

    /** 显眼的部分有多少落在这几个框里。 */
    fun share(boxes: List<Box>): Float {
        var sum = 0f
        for (i in m.indices) if (m[i] > .5f && boxes.any { it.has((i % n + .5f) / n, (i / n + .5f) / n) }) sum += m[i]
        return sum / (all + 1)
    }

    /** 人头顶（[top]）以上有没有抢眼的东西；有就给出它的顶。塔尖这种细的地方看不出显眼，就顺着边缘往上爬到头。 */
    fun above(top: Float, heroes: List<Box>, edges: FloatArray): Float? {
        val up = (0 until ((top - .02f) * n).toInt() * n).filter { m[it] > .3f && heroes.none { b -> b.has((it % n + .5f) / n, (it / n + .5f) / n) } }
        if (up.sumOf { m[it].toDouble() } < .1 * all || up.size < .003f * n * n) return null
        val g = Scene.GRID
        val first = up[up.size / 50] / n                                    // 最上面零星几点不算
        val near = up.filter { it / n < first + n / 16 }.map { it % n * g / n }
        var x = near.average().toInt()
        val half = ((near.max() - near.min()) / 2).coerceIn(2, g / 8)
        var y = first * g / n
        var gap = 0
        var end = y
        while (y > 0 && gap < 3) {
            val hit = (max(1, x - half)..min(g - 2, x + half)).filter { edges[y * g + it] > 12f }
            if (hit.isEmpty()) gap++ else { gap = 0; end = y; x = hit.average().toInt() }
            y--
        }
        return end.toFloat() / g
    }

    /** 不认识的东西：找出最突出的一块。太散、太满、横贯画面的（山、湖、云）就当没有主角。 */
    fun standout(aspect: Float, pick: Pair<Float, Float>?): Part? {
        val seen = BooleanArray(n * n) { m[it] <= .5f }
        val stack = IntArray(n * n)
        val parts = ArrayList<Part>()
        for (i in m.indices) if (!seen[i]) {
            var top = 0
            var size = 0
            var sum = 0f
            var across = 0f
            var x1 = n; var y1 = n; var x2 = 0; var y2 = 0
            stack[top++] = i
            seen[i] = true
            while (top > 0) {
                val p = stack[--top]
                val x = p % n
                val y = p / n
                size++; sum += m[p]; across += x
                x1 = min(x1, x); x2 = max(x2, x + 1); y1 = min(y1, y); y2 = max(y2, y + 1)
                if (x > 0 && !seen[p - 1]) { seen[p - 1] = true; stack[top++] = p - 1 }
                if (x < n - 1 && !seen[p + 1]) { seen[p + 1] = true; stack[top++] = p + 1 }
                if (y > 0 && !seen[p - n]) { seen[p - n] = true; stack[top++] = p - n }
                if (y < n - 1 && !seen[p + n]) { seen[p + n] = true; stack[top++] = p + n }
            }
            parts += Part(size, sum / size, Box(x1 / 320f, y1 / 320f, x2 / 320f, y2 / 320f), across / size / 320f)
        }
        if (pick != null) {
            val near = Box(pick.first - .12f, pick.second - .12f * aspect, pick.first + .12f, pick.second + .12f * aspect).clip()
            val box = parts.filter { pick in it.box && it.box.area < .7f }.maxByOrNull { it.size }?.box?.union(near) ?: near
            return Part(0, 1f, box, box.cx)
        }
        val first = parts.maxByOrNull { it.size * (1 - .6f * hypot(it.box.cx - .5f, it.box.cy - .5f)) } ?: return null
        if (first.sure < .8f || first.size < .004f * n * n) return null
        // 挨得近的几块算一个（一排树、一束花），离得远的是别的东西
        var all = first
        val reach = .35f * sqrt(first.box.area)
        val rest = parts.filter { it !== first && it.size > .3f * first.size }.toMutableList()
        while (true) all = all.with((rest.find { it.box.gap(all.box) < reach } ?: break).also { rest -= it })
        fun across(b: Box) = b.area > .7f || b.w > .5f && (b.x1 < .015f || b.x2 > .985f) || b.w * aspect > 4.5f * b.h
        return listOf(all, first).firstOrNull { !across(it.box) }
    }
}

/** 80 种认得的东西里，哪些可能是主角、叫什么。 */
object Names {
    private val animals = mapOf(14 to "小鸟", 15 to "猫", 16 to "狗", 17 to "马", 18 to "羊", 19 to "牛", 20 to "大象", 22 to "斑马", 23 to "长颈鹿")
    private val foods = mapOf(39 to "瓶子", 40 to "酒杯", 41 to "杯子", 45 to "碗", 46 to "香蕉", 47 to "苹果", 48 to "三明治", 49 to "水果", 50 to "菜", 51 to "菜", 52 to "热狗", 53 to "披萨", 54 to "甜甜圈", 55 to "蛋糕")
    private val rides = mapOf(1 to "自行车", 2 to "车", 3 to "摩托车", 4 to "飞机", 5 to "巴士", 6 to "火车", 7 to "车", 8 to "船")
    private val objects = mapOf(9 to "红绿灯", 10 to "消防栓", 11 to "路牌", 13 to "长椅", 25 to "伞", 32 to "球", 33 to "风筝", 37 to "冲浪板", 56 to "椅子", 57 to "沙发", 58 to "植物", 63 to "电脑", 73 to "书", 74 to "钟", 75 to "花瓶", 77 to "玩偶")
    private val dull = setOf(9, 25, 32, 37, 39, 56, 57, 63, 73)
    /** 街上、屋里到处都有，不显眼就不是主角。 */
    private val plain = dull + setOf(1, 2, 3, 5, 6, 7, 10, 11, 13, 58)
    private val gear = setOf(1, 3, 15, 16, 17, 20, 25, 29, 30, 31, 32, 34, 36, 37, 38)
    private val held = (24..46) + setOf(1, 3, 17, 20, 63, 67, 73)
    private val names = animals + foods + rides + objects

    fun of(label: Int) = names[label]
    fun isAnimal(label: Int) = label in animals
    fun isFood(label: Int) = label in foods
    /** 远处的树常被认成“菜”，不算。 */
    fun isDish(label: Int) = label in foods && label != 50 && label != 51
    fun isGear(label: Int) = label in gear
    /** 人会背着、拿着、骑着的。 */
    fun isHeld(label: Int) = label in held
    fun isPlain(label: Int) = label in plain
    fun isScreen(label: Int) = label == 62 || label == 63 || label == 67
    fun interest(label: Int) = when (label) {
        in dull -> .3f
        in animals -> 1f
        in foods -> .8f
        in rides -> .7f
        in objects -> .6f
        else -> 0f
    }
}
