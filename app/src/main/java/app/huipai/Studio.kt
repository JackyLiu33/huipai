package app.huipai

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.net.Uri
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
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

/** 请人帮拍走到哪一步了。 */
enum class Help { OFF, SET, GO }

/** 相机、传感器、模型、教练在这里接到一起。界面只读这里的状态。 */
class Studio(private val act: ComponentActivity) : DefaultLifecycleObserver {
    private val prefs = act.getSharedPreferences("huipai", Context.MODE_PRIVATE)
    private val vibrator = act.getSystemService(VibratorManager::class.java).defaultVibrator
    private val motion = Motion(act)

    /** 看画面（每一帧）和动脑子（一两秒一次）各用一个线程，互不耽误。 */
    private val eyes = Executors.newSingleThreadExecutor()
    private val brain = Executors.newSingleThreadExecutor()
    private lateinit var composer: Composer

    val view = PreviewView(act).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
    private var camera: Camera? = null
    private val photo = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setResolutionSelector(wide()).build()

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
    private var range = 1f..1f
    private var focal = .66f
    private var pose: FloatArray? = null
    private var asked: Coach.Look? = null
    /** 教练开始带的那一刻，画面是什么样。 */
    private var before: Img? = null
    private var pinned: FloatArray? = null
    private var pinNow = false

    private val coach = Coach({ asked = it }, { glide(it) }, { vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)) })

    init {
        brain.execute { composer = Composer(Models { name -> act.assets.open(name).use { it.readBytes() } }) }
        act.lifecycle.addObserver(this)
        if (allowed) open()
    }

    override fun onResume(owner: LifecycleOwner) {
        motion.start()
        eyes.execute { coach.reset() }
    }

    override fun onPause(owner: LifecycleOwner) = motion.stop()

    fun granted(ok: Boolean) {
        if (ok && !allowed) open()
        allowed = ok
    }

    private fun wide(size: Size? = null) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .apply { if (size != null) setResolutionStrategy(ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)) }
        .build()

    private fun open() {
        val future = ProcessCameraProvider.getInstance(act)
        future.addListener({
            val preview = Preview.Builder().setResolutionSelector(wide()).build()
            preview.setSurfaceProvider(view.surfaceProvider)
            val watch = ImageAnalysis.Builder().setResolutionSelector(wide(Size(640, 480)))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            watch.setAnalyzer(eyes) { p -> p.use { look(it) } }
            val c = future.get().bindToLifecycle(act, CameraSelector.DEFAULT_BACK_CAMERA, preview, photo, watch)
            camera = c
            val info = Camera2CameraInfo.from(c.cameraInfo)
            val mm = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            val chip = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            if (mm != null && chip != null) focal = mm / max(chip.width, chip.height)
            c.cameraInfo.zoomState.observe(act) { s ->
                zoom = s.zoomRatio
                zoomNow = s.zoomRatio
                range = s.minZoomRatio..s.maxZoomRatio
                lenses = listOf(1f, 2f, 5f).filter { it <= s.maxZoomRatio }.let { if (s.minZoomRatio < .9f) listOf(s.minZoomRatio) + it else it }
            }
        }, act.mainExecutor)
    }

    // ---------- 每一帧 ----------

    private fun look(p: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        val f = p.small()
        val then = pose
        val here = motion.pose(p.imageInfo.timestamp)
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
            val im = p.upright(hold.turned)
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
        photo.flashMode = if (flash) ImageCapture.FLASH_MODE_AUTO else ImageCapture.FLASH_MODE_OFF
    }

    fun lens(z: Float) {
        eyes.execute { coach.zoomed(SystemClock.elapsedRealtime()) }
        glide(z)
    }

    fun pinch(by: Float) {
        eyes.execute { coach.zoomed(SystemClock.elapsedRealtime()) }
        zoomNow = (zoomNow * by).coerceIn(range)
        camera?.cameraControl?.setZoomRatio(zoomNow)
    }

    /** 点了画面：对焦在那里，也告诉教练就拍它。 */
    fun focus(x: Float, y: Float) {
        focused = Offset(x, y)
        if (help == Help.OFF) eyes.execute { coach.pick(x / view.width, y / view.height) }
        camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(view.meteringPointFactory.createPoint(x, y)).build())
    }

    /** 平滑地变焦到 [to]。 */
    private fun glide(to: Float) = act.runOnUiThread {
        val control = camera?.cameraControl ?: return@runOnUiThread
        ValueAnimator.ofFloat(ln(zoomNow), ln(to.coerceIn(range))).apply {
            duration = 420
            addUpdateListener { zoomNow = exp(it.animatedValue as Float); control.setZoomRatio(zoomNow) }
            start()
        }
    }

    fun shoot() {
        if (shooting || camera == null) return
        shooting = true
        clicks++
        photo.targetRotation = when (turned) { 90 -> Surface.ROTATION_270; 180 -> Surface.ROTATION_180; 270 -> Surface.ROTATION_90; else -> Surface.ROTATION_0 }
        val plan = coach.plan?.takeIf { coaching && help == Help.OFF && coach.phase == Phase.READY && it.advice.frame != Box.FULL }
        val first = before.takeIf { plan != null }
        val pick = coach.picked(turned)
        eyes.execute { coach.shot() }
        photo.takePicture(
            ImageCapture.OutputFileOptions.Builder(act.contentResolver, Photos.ALL, Photos.entry()).build(), act.mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                    shooting = false
                    val uri = r.savedUri!!
                    brain.execute {
                        val shot = Photos.load(act, uri, 1600)
                        val c = if (plan != null && first != null) followed(uri, first.bitmap(), shot, plan.whys) else composer.judge(uri, shot, pick)
                        act.runOnUiThread { last = c; lastAt = SystemClock.elapsedRealtime() }
                    }
                }

                override fun onError(e: ImageCaptureException) {
                    shooting = false
                }
            },
        )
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

    fun save(c: Compare, done: () -> Unit) = brain.execute {
        Photos.saveFixed(act, c.uri, c.fix!!)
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
