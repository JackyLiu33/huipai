package app.huipai

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import app.huipai.track.Hold
import app.huipai.track.Move
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 手机的姿态：歪不歪、横着竖着、端得稳不稳、转了多少。 */
class Motion(context: Context) : SensorEventListener {
    private class Pose(val time: Long, val r: FloatArray)

    private val sensors = context.getSystemService(SensorManager::class.java)
    private val poses = ArrayDeque<Pose>()

    @Volatile private var speed = 0f
    @Volatile var lean = 0f
        private set
    @Volatile private var down = 0f
    @Volatile var turned = 0
        private set

    val hold get() = Hold(speed, lean, down, turned)

    fun start() {
        for (type in intArrayOf(Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GRAVITY, Sensor.TYPE_GYROSCOPE))
            sensors.getDefaultSensor(type)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() = sensors.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        when (e.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                val r = FloatArray(9)
                SensorManager.getRotationMatrixFromVector(r, v)
                synchronized(poses) {
                    poses.addLast(Pose(e.timestamp, r))
                    if (poses.size > 40) poses.removeFirst()
                }
            }
            Sensor.TYPE_GYROSCOPE -> speed += .25f * (sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]) * DEG - speed)
            Sensor.TYPE_GRAVITY -> {
                val g = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                down = asin((v[2] / g).coerceIn(-1f, 1f)) * DEG
                if (hypot(v[0], v[1]) < .45f * g) {       // 平放着俯拍（比如拍桌上的菜），说不上歪不歪
                    lean = 0f
                    return
                }
                val angle = atan2(-v[0], v[1]) * DEG       // 顺时针转了多少
                if (abs(wrap(angle - turned)) > 55) turned = ((angle / 90).roundToInt() * 90 + 360) % 360
                lean += .3f * (wrap(angle - turned) - lean)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun wrap(a: Float) = ((a + 540) % 360) - 180

    /** 拍下这一帧时手机的姿态。相机的时间戳有两种钟，先对到传感器用的那种。 */
    fun pose(frameTime: Long): FloatArray? {
        val now = SystemClock.elapsedRealtimeNanos()
        val up = System.nanoTime()
        val t = when {
            abs(now - frameTime) < 1_000_000_000 -> frameTime
            abs(up - frameTime) < 1_000_000_000 -> frameTime + now - up
            else -> now - 50_000_000
        }
        return synchronized(poses) { poses.minByOrNull { abs(it.time - t) }?.r }
    }

    companion object {
        private const val DEG = 57.29578f

        /**
         * 手机从姿态 [a] 转到 [b]，画面会怎么移动。
         * @param focal 焦距，以画面长边为 1
         */
        fun turn(a: FloatArray, b: FloatArray, focal: Float): Move {
            fun m(i: Int, j: Int) = b[i] * a[j] + b[3 + i] * a[3 + j] + b[6 + i] * a[6 + j]
            fun project(px: Float): Pair<Float, Float> {
                val x = m(0, 0) * px - m(0, 2) * focal
                val y = m(1, 0) * px - m(1, 2) * focal
                val z = m(2, 0) * px - m(2, 2) * focal
                if (z > -.1f * focal) return hypot(x, y).let { 9 * x / (it + 1e-6f) to -9 * y / (it + 1e-6f) }   // 转到身后去了
                return focal * x / -z to focal * y / z
            }
            val (x0, y0) = project(0f)
            val (x1, y1) = project(.25f)
            return if (hypot(x0, y0) > 3) Move(1f, 0f, x0, y0) else Move((x1 - x0) / .25f, (y1 - y0) / .25f, x0, y0)
        }
    }
}
