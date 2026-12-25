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
    /** 主角连同他骑的、拿的东西，裁的时候要保全。 */
    val keep: Box?,
    val horizon: Float?,
    val edges: FloatArray,
) {
    val hero get() = heroes.first()
    val single get() = heroes.size == 1

    companion object {
        const val GRID = 96

        fun of(im: Img, models: Models): Scene {
            val things = models.things(im)
            val people = people(models.bodies(im), things, im.aspect)
            val big = people.firstOrNull()
            val crowd = people.size >= 8 && people.maxOf { it.box.area } < .03f
            var heroes = if (big == null || crowd || big.box.area < .003f) emptyList() else people.filter {
                it.box.area >= .3f * big.box.area && weight(it.box, it.score) >= .5f * weight(big.box, big.score)
            }
            val others = things.filter { it.label != 0 && it.score > if (it.box.area < .01f) .8f else .6f }
                .filter { it.box.area < .8f || Names.isAnimal(it.label) }       // 占满画面的多半是墙面、桌面
                .map { it to weight(it.box, it.score) * Names.interest(it.label) }.filter { it.second > .02f }.sortedByDescending { it.second }
            val best = others.firstOrNull()
            // 动物比人抢眼得多：主角是动物
            if (best != null && heroes.isNotEmpty() && Names.isAnimal(best.first.label) && best.second > 2.2f * heroes.maxOf { weight(it.box, it.score) }) heroes = emptyList()

            val kind: Kind
            var name = "主角"
            var box: Box? = null
            var keep: Box? = null
            if (heroes.isNotEmpty()) {
                kind = if (heroes.size == 1) Kind.PERSON else Kind.GROUP
                name = if (heroes.size == 1) "人" else "大家"
                box = heroes.map { it.box }.reduce(Box::union)
                keep = things.filter { t -> t.score > .5f && Names.isGear(t.label) && heroes.any { it.box.inter(t.box) > .15f * min(t.box.area, it.box.area) } }
                    .fold(box) { a, t -> a.union(t.box) }
            } else if (best != null) {
                val t = best.first
                val same = others.map { it.first }.filter { it.label == t.label && it.box.area > .35f * t.box.area }
                box = if (same.size <= 4) same.map { it.box }.reduce(Box::union) else t.box
                keep = box
                kind = if (Names.isAnimal(t.label)) Kind.ANIMAL else if (Names.isFood(t.label)) Kind.FOOD else Kind.OBJECT
                if (t.score > .8f) name = Names.of(t.label)
            } else {
                box = standout(models.focus(im))
                keep = box
                kind = if (box == null) Kind.SCENERY else Kind.OBJECT
            }
            return Scene(im.aspect, kind, name, heroes, people, box, keep, horizon(im), edges(im))
        }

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
            // 电视、手机屏幕里的人不算
            return out.filter { p -> things.none { Names.isScreen(it.label) && p.box.inter(it.box) > .85f * p.box.area } }
                .sortedByDescending { weight(it.box, it.score) }
        }

        /** 不认识的东西：从“显眼程度”图里找出一块集中的，太散或太满就当没有主角。 */
        private fun standout(m: FloatArray): Box? {
            val n = 320
            val seen = BooleanArray(n * n) { m[it] <= .5f }
            val stack = IntArray(n * n)
            val parts = ArrayList<Pair<Int, Box>>()
            var sum = 0f
            var count = 0
            for (i in m.indices) if (!seen[i]) {
                var top = 0
                var size = 0
                var x1 = n; var y1 = n; var x2 = 0; var y2 = 0
                stack[top++] = i
                seen[i] = true
                while (top > 0) {
                    val p = stack[--top]
                    val x = p % n
                    val y = p / n
                    size++; sum += m[p]; count++
                    x1 = min(x1, x); x2 = max(x2, x + 1); y1 = min(y1, y); y2 = max(y2, y + 1)
                    if (x > 0 && !seen[p - 1]) { seen[p - 1] = true; stack[top++] = p - 1 }
                    if (x < n - 1 && !seen[p + 1]) { seen[p + 1] = true; stack[top++] = p + 1 }
                    if (y > 0 && !seen[p - n]) { seen[p - n] = true; stack[top++] = p - n }
                    if (y < n - 1 && !seen[p + n]) { seen[p + n] = true; stack[top++] = p + n }
                }
                parts += size to Box(x1 / 320f, y1 / 320f, x2 / 320f, y2 / 320f)
            }
            val big = parts.maxOfOrNull { it.first } ?: return null
            val share = big / (n * n).toFloat()
            val box = parts.filter { it.first > .3f * big }.map { it.second }.reduce(Box::union)
            return box.takeIf { share > .004f && share < .6f && sum / count > .8f && it.area < .7f }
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

/** 80 种认得的东西里，哪些可能是主角、叫什么。 */
object Names {
    private val animals = mapOf(14 to "小鸟", 15 to "猫", 16 to "狗", 17 to "马", 18 to "羊", 19 to "牛", 20 to "大象", 21 to "熊", 22 to "斑马", 23 to "长颈鹿")
    private val foods = mapOf(39 to "瓶子", 40 to "酒杯", 41 to "杯子", 45 to "碗", 46 to "香蕉", 47 to "苹果", 48 to "三明治", 49 to "水果", 50 to "菜", 51 to "菜", 52 to "热狗", 53 to "披萨", 54 to "甜甜圈", 55 to "蛋糕")
    private val rides = mapOf(1 to "自行车", 2 to "车", 3 to "摩托车", 4 to "飞机", 5 to "巴士", 6 to "火车", 7 to "车", 8 to "船")
    private val objects = mapOf(9 to "红绿灯", 10 to "消防栓", 11 to "路牌", 13 to "长椅", 25 to "伞", 32 to "球", 33 to "风筝", 37 to "冲浪板", 56 to "椅子", 57 to "沙发", 58 to "植物", 63 to "电脑", 73 to "书", 74 to "钟", 75 to "花瓶", 77 to "玩偶")
    private val dull = setOf(9, 25, 32, 37, 39, 56, 57, 63, 73)
    private val gear = setOf(1, 3, 15, 16, 17, 20, 25, 29, 30, 31, 32, 34, 36, 37, 38)
    private val names = animals + foods + rides + objects

    fun of(label: Int) = names.getValue(label)
    fun isAnimal(label: Int) = label in animals
    fun isFood(label: Int) = label in foods
    fun isGear(label: Int) = label in gear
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
