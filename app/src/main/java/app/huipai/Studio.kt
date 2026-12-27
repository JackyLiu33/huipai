package app.huipai

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.net.Uri
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.huipai.brain.Box
import app.huipai.brain.Composer
import app.huipai.brain.Img
import app.huipai.brain.Models
import app.huipai.brain.Say
import app.huipai.track.Coach
import app.huipai.track.Cue
import app.huipai.track.Phase
import app.huipai.track.Relay
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/** 请人帮拍走到哪一步了。 */
enum class Help { OFF, SET, GO }

/** 相机、传感器、模型、教练在这里接到一起。界面只读这里的状态。 */
class Studio(private val act: ComponentActivity) : DefaultLifecycleObserver {
    private val prefs = act.getSharedPreferences("huipai", Context.MODE_PRIVATE)
    private val vibrator = act.getSystemService(VibratorManager::class.java).defaultVibrator
    private val motion = Motion(act)

    /** 跟踪（每一帧）、动脑子（一两秒一次）、洗照片各用一个线程，互不耽误。 */
    private val eyes = Executors.newSingleThreadExecutor()
    private val brain = Executors.newSingleThreadExecutor()
    private val darkroom = Executors.newSingleThreadExecutor()
    private lateinit var models: Models
    private lateinit var composer: Composer

    lateinit var cam: Cam
        private set

    var allowed by mutableStateOf(act.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
        private set
    var cue by mutableStateOf(Cue(Phase.LOOK, ""))
        private set
    var lean by mutableFloatStateOf(0f)
        private set
    var turned by mutableIntStateOf(0)
        private set
    var zoom by mutableFloatStateOf(1f)
        private set
    var lenses by mutableStateOf(listOf(1f))
        private set
    var coaching by mutableStateOf(prefs.getBoolean("coach", true))
        private set
    var flash by mutableStateOf(false)
        private set
    var shooting by mutableStateOf(false)
        private set
    /** 还有几张照片正在合成。 */
    var developing by mutableIntStateOf(0)
        private set
    /** 上一张是怎么拍、怎么合成的。照片不对劲时，靠它找原因。 */
    var report by mutableStateOf("还没拍过")
        private set
    /** 更细的，只在复制的时候带上。 */
    var details = ""
        private set
    /** 每按一次快门加一，界面用来闪一下。 */
    var clicks by mutableIntStateOf(0)
        private set
    /** 点了哪里对焦。 */
    var focused by mutableStateOf<Offset?>(null)
        private set
    /** 刚拍的那张的对比。 */
    var last by mutableStateOf<Compare?>(null)
        private set
    var lastAt by mutableLongStateOf(0L)
        private set
    var help by mutableStateOf(Help.OFF)
        private set
    var relay by mutableStateOf<Relay?>(null)
        private set
    /** 每来一帧变一次，请人帮拍的画面靠它刷新。 */
    var beat by mutableLongStateOf(0L)
        private set

    @Volatile private var zoomNow = 1f
    private var focal = .66f
    private var pose: FloatArray? = null
    private var asked: Coach.Look? = null
    /** 教练开始带的那一刻，画面是什么样。 */
    private var before: Img? = null
    private var pinned: FloatArray? = null
    private var pinNow = false

    private val coach = Coach({ asked = it }, { glide(it) }, { vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)) })

    init {
        brain.execute {
            models = Models { name -> act.assets.open(name).use { it.readBytes() } }
            composer = Composer(models)
        }
        if (allowed) open()
        act.lifecycle.addObserver(this)
    }

    override fun onResume(owner: LifecycleOwner) {
        motion.start()
        eyes.execute { coach.reset() }
        if (allowed) cam.start()
    }

    override fun onPause(owner: LifecycleOwner) {
        motion.stop()
        if (allowed) cam.stop()
    }

    fun granted(ok: Boolean) {
        if (ok && !allowed) {
            open()
            cam.start()
        }
        allowed = ok
    }

    private fun open() {
        cam = Cam(act, eyes, ::look)
        val mm = cam.lens[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull()
        val chip = cam.lens[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]
        if (mm != null && chip != null) focal = mm / max(chip.width, chip.height)
        lenses = listOf(1f, 2f, 5f).filter { it <= cam.range.endInclusive }.let { if (cam.range.start < .9f) listOf(cam.range.start) + it else it }
    }

    // ---------- 每一帧 ----------

    private fun look(g: Glimpse) {
        val now = SystemClock.elapsedRealtime()
        val f = g.small()
        val then = pose
        val here = motion.pose(g.time)
        pose = here
        val gyro = if (then != null && here != null) Motion.turn(then, here, focal * zoomNow) else null
        val hold = motion.hold
        lean = hold.lean
        turned = hold.turned

        if (help != Help.OFF) {
            if (pinNow) {
                pinNow = false
                pinned = here
                relay = Relay(f)
                help = Help.GO
            } else relay?.let { r ->
                val from = pinned
                r.frame(f, now, gyro, if (from != null && here != null) Motion.turn(from, here, focal * zoomNow) else null)
                beat = now
                if (BuildConfig.TRIAL) Log.d("Huipai", "phase=HELP_${r.stage} dot=${r.at(.5f, .5f).first},${r.at(.5f, .5f).second} scale=${r.scale} roll=${r.roll}")
            }
            return
        }
        if (!coaching) return
        coach.frame(f, now, hold, zoomNow, gyro)
        cue = coach.cue
        asked?.let { look ->
            asked = null
            val im = g.upright(hold.turned)
            brain.execute {
                val a = composer.advise(im, live = true, look.pick)
                eyes.execute {
                    val old = coach.plan
                    coach.advise(look, a, SystemClock.elapsedRealtime())
                    if (coach.plan !== old && (old == null || old.advice.frame == Box.FULL)) before = im
                }
            }
        }
        if (BuildConfig.TRIAL) cue.let { Log.d("Huipai", "phase=${it.phase} dot=${it.dot?.first},${it.dot?.second} zoom=$zoomNow lean=${hold.lean} speed=${hold.speed} ${coach.trace} title=${it.title}｜${it.why}") }
    }

    // ---------- 操作 ----------

    fun toggleCoach() {
        coaching = !coaching
        prefs.edit().putBoolean("coach", coaching).apply()
        eyes.execute { coach.reset() }
    }

    fun toggleFlash() {
        flash = !flash
        cam.light(flash)
    }

    fun lens(z: Float) {
        eyes.execute { coach.zoomed(SystemClock.elapsedRealtime()) }
        glide(z)
    }

    fun pinch(by: Float) {
        eyes.execute { coach.zoomed(SystemClock.elapsedRealtime()) }
        zoomTo(zoomNow * by)
    }

    private fun zoomTo(z: Float) {
        cam.zoomTo(z)
        zoomNow = cam.zoom
        zoom = cam.zoom
    }

    /** 点了画面上的 (x, y)，0..1：对焦在那里，也告诉教练就拍它。[at] 是画对焦框的位置。 */
    fun focus(x: Float, y: Float, at: Offset) {
        focused = at
        if (help == Help.OFF) eyes.execute { coach.pick(x, y) }
        cam.focusOn(x, y)
    }

    /** 平滑地变焦到 [to]。 */
    private fun glide(to: Float) = act.runOnUiThread {
        ValueAnimator.ofFloat(ln(zoomNow), ln(to.coerceIn(cam.range))).apply {
            duration = 420
            addUpdateListener { zoomTo(exp(it.animatedValue as Float)) }
            start()
        }
    }

    fun shoot() {
        if (shooting || developing > 1) return
        shooting = true
        clicks++
        val plan = coach.plan?.takeIf { coaching && help == Help.OFF && coach.phase == Phase.READY && it.advice.frame != Box.FULL }
        val first = before.takeIf { plan != null }
        val pick = coach.picked(turned)
        eyes.execute { coach.shot() }
        cam.shoot(motion.hold.speed < 2, turned) { take ->
            act.runOnUiThread { shooting = false; developing++ }
            darkroom.execute {
                val uri = take?.let(::develop)
                brain.execute {
                    val c = uri?.let {
                        val shot = Photos.load(act, it, 1600)
                        if (plan != null && first != null) followed(it, first.bitmap(), shot, plan.whys) else composer.judge(it, shot, pick)
                    }
                    act.runOnUiThread {
                        developing--
                        if (c != null) { last = c; lastAt = SystemClock.elapsedRealtime() } else Toast.makeText(act, "刚才没拍成，再按一次", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    /** 洗一张照片：手机自己洗的那张先存上保底，合成好了再换成合成的。两样都没有就是 null。 */
    private fun develop(t: Take): Uri? {
        val uri = Photos.create(act)
        t.jpeg?.let { Photos.write(act, uri, it) }
        val e = t.shots.lastOrNull() ?: t.seen
        val facts = "%.1f 倍，1/%d 秒，感光度 %d".format(zoomNow, (1e9 / (e[CaptureResult.SENSOR_EXPOSURE_TIME] ?: 1)).roundToInt(), e[CaptureResult.SENSOR_SENSITIVITY] ?: 0)
        var how = "手机自己洗的单张"
        var ok = t.jpeg != null
        if (t.burst != null) {
            // 每种手机报的数据都不一样，合成万一出错，留着保底的那张，把原因记下来
            val made = try { t.burst.develop(t.shots, t.seen) } catch (x: RuntimeException) { how += "（合成出错：$x）"; null }
            t.burst.close()
            if (made != null) {
                Photos.write(act, uri, made.first, true, t.seen)
                how = "${made.second}，${made.first.width}×${made.first.height}"
                ok = true
            } else if (how.endsWith("单张")) how += "（合成的和预览对不上，没用）"
        }
        Log.i("Huipai", "photo $facts $how")
        val more = cam.about + "\n" + t.burst?.about.orEmpty()
        if (BuildConfig.TRIAL) Log.i("Huipai", more)
        act.runOnUiThread { report = "$facts，$how"; details = more }
        if (!ok) act.contentResolver.delete(uri, null, null)
        return uri.takeIf { ok }
    }

    /** 诊断一张旧照片。别的 App 分享来的照片可能不让读、或者是坏的，那就给 null。 */
    fun judge(uri: Uri, done: (Compare?) -> Unit) = brain.execute {
        val c = try {
            composer.judge(uri, Photos.load(act, uri, 1600))
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        }
        act.runOnUiThread { done(c) }
    }

    /** 一键改好。[off] 是人关掉的几样。改好的先看，点了保存才存。 */
    fun fix(c: Compare, off: Set<Fix>, done: (Fixed) -> Unit) = brain.execute {
        val f = Photos.fix(Photos.load(act, c.uri), composer.plan(c.photo, Fix.LEVEL !in off), off, Photos.lit(act, c.uri), models)
        act.runOnUiThread { done(f) }
    }

    fun save(f: Fixed, done: () -> Unit) = darkroom.execute {
        Photos.write(act, Photos.create(act), f.photo, f.lit)
        act.runOnUiThread { done() }
    }

    // ---------- 请人帮拍 ----------

    fun helpStart() {
        help = Help.SET
        relay = null
    }

    fun helpPin() {
        clicks = 0
        pinNow = true
    }

    fun helpEnd() {
        help = Help.OFF
        relay = null
        eyes.execute { coach.reset() }
    }
}
