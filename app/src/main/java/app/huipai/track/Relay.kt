package app.huipai.track

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/**
 * 请人帮拍：记住定好的画面。手机交到别人手里，带他把同一个画面找回来。
 * 先靠陀螺仪知道大概要转多少，画面里认出原来的背景以后再精确对准。
 */
class Relay(ref: Frame) {
    enum class Stage { FAR, NEAR, READY }

    private val tracker = Tracker().apply { start(ref, pin = true) }
    private val w = ref.w
    private val h = ref.h
    private var locked = true
    private var lostFrom = 0L
    private var soughtAt = 0L
    private var where = Move.NONE

    var stage = Stage.READY
        private set

    /** 大于 1 说明站得太近，小于 1 说明太远；还没认出背景时是 1。 */
    val scale get() = if (locked) where.scale else 1f

    /** 相对定好的样子转了多少度（横竖拿反了就是 ±90）。 */
    val roll get() = Math.toDegrees(atan2(where.my, where.mx).toDouble()).toFloat()

    /** 定好的画面里的一点（0..1），现在在屏幕上哪里。 */
    fun at(x: Float, y: Float): Pair<Float, Float> {
        val long = max(w, h).toFloat()
        val cx = (x - .5f) * w / long
        val cy = (y - .5f) * h / long
        return where.x(cx, cy) * long / w + .5f to where.y(cx, cy) * long / h + .5f
    }

    /**
     * @param gyro 上一帧到这一帧的转动
     * @param whole 从定好画面到现在一共转了多少；没有陀螺仪就是 null
     */
    fun frame(f: Frame, now: Long, gyro: Move?, whole: Move?) {
        if (locked) {
            tracker.next(f, gyro)
            where = tracker.total
            if (tracker.trust >= Tracker.LOST) lostFrom = 0 else if (lostFrom == 0L) lostFrom = now
            if (lostFrom > 0 && now - lostFrom > 500) locked = false
        } else {
            if (whole != null) where = whole
            if (hypot(where.tx, where.ty) < .5f && now - soughtAt > 150) {
                soughtAt = now
                if (tracker.seek(f, where)) { locked = true; lostFrom = 0; where = tracker.total }
            }
        }
        val off = hypot(where.tx, where.ty)
        stage = when {
            off > .55f -> Stage.FAR
            !locked || off > (if (stage == Stage.READY) .07f else .04f) || scale !in .8f..1.25f || abs(roll) > 12 -> Stage.NEAR
            else -> Stage.READY
        }
    }
}
