package app.huipai.brain

import java.time.DayOfWeek
import java.time.LocalDateTime
import kotlin.random.Random

/** 一条文案：什么风格、写的什么。 */
class Caption(val style: String, val text: String)

/** 配文案。句子都提前写好了放在 words.txt 里（不联网，没有大模型），照着拍的是什么、什么时候拍的来挑。 */
class Words(text: String) {
    private class Topic(val tags: List<String>, val lines: Map<Char, List<String>>)

    private val topics = text.split("\n# ").filter { it.isNotBlank() }.associate { part ->
        val rows = part.trim().removePrefix("# ").lines()
        val head = rows[0].split(" ")
        head[0] to Topic(head.drop(1), rows.drop(1).groupBy({ it[0] }, { it.drop(2) }))
    }

    /** 第 [round] 批：六种风格各一条。换一批就换新的，全出过了才从头来。[at] 是什么时候拍的；[seed] 是哪张照片：同一张每次点开，顺序不变。 */
    fun of(s: Scene, selfie: Boolean, face: Boolean, at: LocalDateTime?, seed: Int, round: Int): List<Caption> {
        val main = topics.getValue(topic(s, selfie, face))
        val now = at?.let(::moments).orEmpty().map(topics::getValue)
        fun pool(style: Char) = Random(seed + style.code).let { r ->
            val own = main.lines.getValue(style).shuffled(r).toMutableList()
            for (t in now) own.add(r.nextInt(1, 4), t.lines.getValue(style).random(r))      // 应景的夹在前几条里
            (own + topics.getValue("日常").lines.getValue(style).shuffled(r)).distinct()
        }
        val tagged = pool(if (seed % 2 == 0) '可' else '文')
        val tags = (main.tags + now.flatMap { it.tags }).shuffled(Random(seed + round)).take(5).sortedBy { it[1] < '\u007f' }      // 中文的在前
        return STYLES.map { (key, name) -> pool(key).let { Caption(name, it[round % it.size]) } } +
            Caption("带 tag", tagged[(round + 4) % tagged.size] + "\n" + tags.joinToString(" "))
    }

    private fun topic(s: Scene, selfie: Boolean, face: Boolean) = when {
        s.heroes.size > 1 && face -> "合影"
        selfie -> "自拍"
        face -> "人像"
        s.dish in 39..41 -> "喝的"
        s.dish in 54..55 -> "甜品"
        s.dish >= 0 -> "吃的"
        s.heroes.isNotEmpty() -> "人像"
        s.label == 15 -> "猫"
        s.label == 16 -> "狗"
        s.kind == Kind.ANIMAL -> "动物"
        s.dark -> "夜景"
        s.label in 1..13 -> "街上"
        s.label == 58 || s.label == 75 -> "花草"
        s.sky || s.horizon != null -> "风景"
        else -> "日常"
    }

    private fun moments(t: LocalDateTime) = listOfNotNull(
        when { t.monthValue == 12 && t.dayOfMonth in 20..26 -> "圣诞"; t.monthValue == 12 && t.dayOfMonth >= 30 || t.monthValue == 1 && t.dayOfMonth <= 3 -> "新年"; else -> null },
        when (t.hour) { in 5..9 -> "早上"; in 16..18 -> "傍晚"; 23, in 0..3 -> "深夜"; else -> null },
        "周末".takeIf { t.dayOfWeek == DayOfWeek.SATURDAY || t.dayOfWeek == DayOfWeek.SUNDAY },
    )

    private companion object { val STYLES = listOf('冷' to "高冷", '文' to "文艺", '笑' to "搞笑", '可' to "可爱", '英' to "英文") }
}
