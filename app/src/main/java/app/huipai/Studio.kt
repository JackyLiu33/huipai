package app.huipai

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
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
import app.huipai.brain.Advice
import app.huipai.brain.Box
import app.huipai.brain.Caption
import app.huipai.brain.Composer
import app.huipai.brain.Face
import app.huipai.brain.Img
import app.huipai.brain.Look
import app.huipai.brain.Looks
import app.huipai.brain.Models
import app.huipai.brain.Moles
import app.huipai.brain.Repair
import app.huipai.brain.Say
import app.huipai.brain.Scene
import app.huipai.brain.Words
import app.huipai.brain.repair
import app.huipai.track.Coach
import app.huipai.track.Cue
import app.huipai.track.Phase
import app.huipai.track.Relay
import app.huipai.track.Selfie
import java.io.IOException
import java.nio.ByteBuffer
import java.time.LocalDateTime
import java.util.concurrent.Executors
import kotlin.math.abs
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

    /** 跟踪（每一帧）、动脑子（一两秒一次）、做照片（darkroom）各用一个线程，互不耽误。 */
    private val eyes = Executors.newSingleThreadExecutor()
    private val brain = Executors.newSingleThreadExecutor()
    private fun asset(name: String) = act.assets.open(name).use { it.readBytes() }
    private val models by lazy { Models(::asset) }
    private val composer by lazy { Composer(models) }
    private val looks by lazy { Looks(asset("looks.bin")) }
    private val words by lazy { Words(String(asset("words.txt"))) }
    /** 人在脸上点过的：哪颗留着，哪颗去掉。 */
    @Volatile private var moles = Moles.of(prefs.getString("moles", "")!!, System.currentTimeMillis())

    /** 前后两个相机，用到哪个才准备哪个。 */
    private val back by lazy { Cam(act, false, eyes, ::look) }
    private val front by lazy { Cam(act, true, eyes, ::look) }
    var selfie by mutableStateOf(false)
        private set
    val cam get() = if (selfie) front else back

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
    /** 人挑的色调，没挑就是 null，自动配。下次打开又回到自动：昨天挑的黑白，今天多半忘了。[worn] 是画面上现在用的。 */
    var chosen by mutableStateOf<Look?>(null)
        private set
    var worn by mutableStateOf(Look.CLEAR)
        private set
    /** 实况开着没有，能不能录声音。 */
    var live by mutableStateOf(prefs.getBoolean("live", true))
        private set
    var hears by mutableStateOf(false)
        private set
    var shooting by mutableStateOf(false)
        private set
    /** 还有几张照片正在做。 */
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
    /** 刚拍的那张。 */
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
    /** 自动配色调：刚才那一眼、再前面那一眼觉得该用哪种。两次一样才换，免得闪来闪去。 */
    private var fit = Look.CLEAR
    @Volatile private var faces = emptyList<Face>()
    /** 模型读进来了没有。没读完以前，画面照样要出。 */
    @Volatile private var ready = false

    private val coach = Coach({ asked = it }, { glide(it) }, { vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)) })
    private val mirror = Selfie()

    init {
        brain.execute { composer; ready = true }
        darkroom.execute { reading { Photos.rescue(act) }; Photos.tidy(act) }
        if (allowed) open()
        act.lifecycle.addObserver(this)
    }

    /** 是不是停在取景界面：切出去了、盖着别的页面都不算。不是的时候相机和麦克风都关着，音量键也不当快门。 */
    var watching = false
        private set
    private var showing = false
    private var covered = false

    override fun onResume(owner: LifecycleOwner) {
        showing = true
        // 每次回来都重新看一眼：人可能刚去设置里改过
        hears = act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        watch()
    }

    override fun onPause(owner: LifecycleOwner) {
        showing = false
        watch()
    }

    /** 取景界面被别的页面盖住了没有。 */
    fun cover(on: Boolean) {
        covered = on
        watch()
    }

    private fun watch() {
        val now = allowed && showing && !covered
        if (now == watching) return
        watching = now
        if (now) {
            eyes.execute { coach.reset() }
            motion.start()
            cam.live(live, hears)
            cam.start()
        } else {
            motion.stop()
            cam.stop()
        }
    }

    /** 要不要问麦克风权限：开着实况、还没问过。只问一次。 */
    fun asksMic() = live && !hears && !prefs.getBoolean("mic", false).also { prefs.edit().putBoolean("mic", true).apply() }

    fun granted(ok: Boolean) {
        if (ok && !allowed) open()
        allowed = ok
        watch()
    }

    /** 换到这个相机以后：有哪些倍数，焦距多少，画面上什么色调。 */
    private fun open() {
        val mm = cam.lens[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull()
        val chip = cam.lens[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE]
        if (mm != null && chip != null) focal = mm / max(chip.width, chip.height)
        zoomNow = cam.zoom
        zoom = cam.zoom
        lenses = (if (selfie) listOf(1f) else listOf(1f, 2f, 5f)).filter { it <= cam.range.endInclusive }.let { if (cam.range.start < .9f) listOf(cam.range.start) + it else it }
        if (selfie) fit = Look.PORTRAIT
        lift = 1f
        dress()
    }

    /** 前置、后置换着用。 */
    fun flip() {
        val old = cam
        selfie = !selfie
        faces = emptyList()
        open()
        cue = Cue(Phase.LOOK, "")
        eyes.execute { coach.reset() }
        cam.live(live, hears)
        cam.light(flash)
        old.stop { act.runOnUiThread { if (watching && old != cam) cam.start() } }
    }

    // ---------- 色调 ----------

    /** 左右滑：换到下一种、上一种。 */
    fun wear(step: Int) = (listOf(null) + Look.entries).let { all -> wear(all[(all.indexOf(chosen) + step + all.size) % all.size]) }

    fun wear(l: Look?) {
        chosen = l
        dress()
    }

    private fun dress() {
        worn = chosen ?: fit
        paint()
    }

    private fun paint() {
        val (l, picked, glass) = Triple(worn, chosen != null, cam.glass)
        brain.execute { glass.wear(looks.table(l, picked, lift)) }
    }

    /** 脸在的画面偏暗，提亮几倍，和成片一个算法：取景时、实况里、成片才是一样亮。慢慢变，免得一闪一闪。 */
    @Volatile private var lift = 1f
    private var weighed = 0L

    private fun weigh(im: Img, now: Long) {
        if (now - weighed < 500) return
        weighed = now
        val to = lift + .5f * (looks.lift(im, faces.maxByOrNull { it.box.area }?.box?.takeIf { it.w > .06f }) - lift)
        if (abs(to / lift - 1) > .02f) { lift = to; paint() }
    }

    /** 自动的：看看现在该配哪种。 */
    private fun suit(s: Scene) = act.runOnUiThread {
        val l = Look.of(s, faces.any { it.box.w > .05f })
        if (l == seen && l != fit && !selfie) { fit = l; dress() }
        seen = l
    }
    private var seen = Look.CLEAR

    // ---------- 每一帧 ----------

    private var tick = 0

    private fun look(g: Glimpse) {
        val now = SystemClock.elapsedRealtime()
        val hold = motion.hold
        lean = hold.lean
        turned = hold.turned
        // 脸在哪：取景时匀皮肤要用，自拍的提醒也要用
        if (ready && tick++ % 2 == 0) {
            val im = g.upright(hold.turned, 4)
            faces = models.faces(im).filter { it.score > .6f }
            weigh(im, now)
            cam.glass.faces(faces.map { f -> Face(upright(f.box, hold.turned), f.score, f.points.map { Coach.toView(it.first, it.second, hold.turned) }) })
            if (selfie && coaching) {
                mirror.frame(im, faces, hold, now)
                cue = mirror.cue
                if (BuildConfig.TRIAL) Log.d("Huipai", "phase=${cue.phase} dot=null,null lean=${hold.lean} down=${hold.down} faces=${faces.size} title=${cue.title}｜${cue.why}")
            }
        }
        if (selfie) return
        val f = g.small()
        val then = pose
        val here = motion.pose(g.time)
        pose = here
        val gyro = if (then != null && here != null) Motion.turn(then, here, focal * zoomNow) else null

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
                suit(a.scene)
                eyes.execute {
                    val old = coach.plan
                    coach.advise(look, a, SystemClock.elapsedRealtime())
                    if (coach.plan !== old && (old == null || old.advice.frame == Box.FULL)) before = im
                }
            }
        }
        if (BuildConfig.TRIAL) cue.let { Log.d("Huipai", "phase=${it.phase} dot=${it.dot?.first},${it.dot?.second} zoom=$zoomNow lean=${hold.lean} faces=${faces.size} ${coach.trace} title=${it.title}｜${it.why}") }
    }

    private fun upright(b: Box, turned: Int): Box {
        val (x1, y1) = Coach.toView(b.x1, b.y1, turned)
        val (x2, y2) = Coach.toView(b.x2, b.y2, turned)
        return Box(minOf(x1, x2), minOf(y1, y2), max(x1, x2), max(y1, y2))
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

    fun toggleLive() {
        live = !live
        prefs.edit().putBoolean("live", live).apply()
        cam.live(live, hears)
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
        if (help == Help.OFF && !selfie) eyes.execute { coach.pick(x, y) }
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

    /** 排着队的太多了，等一等再拍：每一组原始数据要占两百多兆内存。 */
    val full get() = developing > 2

    /** 按下快门那一刻的情形，做成片时要用。 */
    private class Press(val selfie: Boolean, val tilt: Float, val focal: Float, val zoom: Float, val look: Look?, val pick: Pair<Float, Float>?, val before: Img?, val plan: Coach.Plan?)

    fun shoot() {
        if (shooting || full) return
        shooting = true
        clicks++
        val plan = coach.plan?.takeIf { !selfie && coaching && help == Help.OFF && coach.phase == Phase.READY && it.advice.frame != Box.FULL }
        // 歪得不多才转正：歪得多的，多半是故意的
        val tilt = if (abs(lean) in 1.2f..8f) -lean else 0f
        val press = Press(selfie, tilt, focal * zoomNow, zoomNow, chosen, coach.picked(turned).takeIf { !selfie }, before.takeIf { plan != null }, plan)
        eyes.execute { coach.shot() }
        cam.shoot(motion.hold.speed < 2, turned) { take ->
            act.runOnUiThread { shooting = false; developing++ }
            darkroom.execute {
                val c = take?.let { reading { develop(it, press) } }
                act.runOnUiThread {
                    developing--
                    if (c != null) { last = c; lastAt = SystemClock.elapsedRealtime() } else Toast.makeText(act, "刚才没拍成，再按一次", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** 洗出一张照片，做成成片，存进相册。合成不了就用手机自己洗的那张。 */
    private fun develop(t: Take, p: Press): Compare? {
        val spare = t.jpeg?.let { reading { Photos.spare(act, it) } }
        val e = t.shots.lastOrNull() ?: t.seen
        val facts = "%s%.1f 倍，1/%d 秒，感光度 %d".format(if (p.selfie) "自拍，" else "", p.zoom, (1e9 / (e[CaptureResult.SENSOR_EXPOSURE_TIME] ?: 1)).roundToInt(), e[CaptureResult.SENSOR_SENSITIVITY] ?: 0)
        var how = "手机自己洗的单张"
        var photo: Bitmap? = null
        if (t.burst != null) {
            // 每种手机报的数据都不一样，合成万一出错，留着保底的那张，把原因记下来
            val made = try { t.burst.develop(t.shots, t.seen) } catch (x: RuntimeException) { how += "（合成出错：$x）"; null }
            t.burst.close()
            if (made != null) {
                photo = made.first
                how = "${made.second}，${made.first.width}×${made.first.height}"
            } else if (how.endsWith("单张")) how += "（合成的和预览对不上，没用）"
        }
        val lit = photo != null
        val b = photo ?: Photos.load(ImageDecoder.createSource(ByteBuffer.wrap(t.jpeg ?: return null)))
        if (p.selfie) Dark.mirror(b)      // 自拍存成和取景时一样，像照镜子
        val key = Photos.key()
        val raw = Photos.keep(act, Photos.raw(act, b, key, lit, t.seen), key, p.tilt, p.selfie, p.focal)
        val piece = t.live?.join()
        val film = try { piece?.let { Photos.film(act, it) } } catch (x: IOException) { how += "（实况出错：$x）"; null } catch (x: RuntimeException) { how += "（实况出错：$x）"; null }
        if (film != null) how += "，实况 %.1f 秒 %d 帧".format(piece!!.length / 1e6, piece.count) else if (t.live != null) how += "，没录到实况"
        val began = SystemClock.elapsedRealtime()
        val (m, a) = make(b, lit, Shot(Uri.EMPTY, raw), p.look, p.pick, film != null) { Photos.save(act, it, film?.let { f -> f to t.time - piece!!.start }, key) }
        spare?.delete()
        how += "，成片用了 %.1f 秒：%s".format((SystemClock.elapsedRealtime() - began) / 1e3, m.did.values.joinToString("、"))
        Log.i("Huipai", "photo $facts $how")
        val more = cam.about + "\n" + t.burst?.about.orEmpty()
        if (BuildConfig.TRIAL) Log.i("Huipai", more)
        act.runOnUiThread { report = "$facts，$how"; details = more }
        return if (p.plan != null && p.before != null) followed(p.before.bitmap(), p.plan.whys, m) else shot(a, m)
    }

    /** 把拍下来的原样 [b] 做成成片：转正、裁、调光、修脸、调色。[live]：是实况，视频裁不了，照片就少裁一点，按住时才不会跳一大下。[save] 负责存。 */
    private fun make(b: Bitmap, lit: Boolean, s: Shot, look: Look?, pick: Pair<Float, Float>?, live: Boolean, save: (ByteArray) -> Uri): Pair<Made, Advice> {
        val before = Photos.view(b)
        val a = composer.advise(Photos.level(before, s.tilt).img(), live = false, pick, if (live) .86f else .72f)
        val f = Photos.fix(b, Repair(s.tilt, emptyList(), repair(a, s.tilt).frame, a.scene), emptySet(), lit, models, looks, look, s.focal, moles, s.selfie)
        val uri = save(Photos.done(act, f.photo, Photos.about(act, Uri.fromFile(s.raw)), look))
        f.photo.recycle()
        return Made(Shot(uri, s.raw), before, f.view, f.did, look, false, a.scene, f.face, f.patched) to a
    }

    /** 换一种色调，从原样重新做一遍；[plain] 是换回原图。相册里那张跟着换，实况的视频留着。 */
    fun redo(m: Made, look: Look?, plain: Boolean, done: (Made?) -> Unit) = darkroom.execute {
        val s = m.shot
        val made = reading {
            val clip = Photos.clip(act, s.uri)
            if (plain) {
                Photos.save(act, s.raw.readBytes(), clip, over = s.uri)
                Made(s, m.before, m.before, emptyMap(), look, true, m.scene, m.face)
            } else make(Photos.load(ImageDecoder.createSource(s.raw)), with(Photos) { about(act, Uri.fromFile(s.raw)).lit }, s, look, null, clip != null) { Photos.save(act, it, clip, over = s.uri) }.first
        }
        act.runOnUiThread {
            if (made != null && last?.made?.shot?.key == s.key) last = last!!.with(made)
            done(made)
        }
    }

    /** 人在 [p] 这张脸上改了这几颗：以后每张照片都照办。他自己补点的是网络漏掉的痘，过一阵就好了，记 30 天。 */
    fun say(p: Patched, marks: List<Mark>) {
        val now = System.currentTimeMillis()
        for (m in marks) moles = moles.say(p.mesh, m.x, m.y, m.kept, if (m.found) Long.MAX_VALUE else now + Photos.DAYS * 86_400_000L)
        prefs.edit().putString("moles", moles.toString()).apply()
    }

    /** 每种色调上在这张照片的小样上是什么样子。 */
    fun samples(b: Bitmap, done: (Map<Look, Bitmap>) -> Unit) = brain.execute {
        val small = Photos.view(b, 200f)
        val all = Look.entries.associateWith { l -> small.copy(Bitmap.Config.ARGB_8888, true).also { Dark.grade(it, looks.table(l, true, 1f), 0f, l.corner, floatArrayOf(.5f, .5f), l.depth) } }
        act.runOnUiThread { done(all) }
    }

    /** 看一张照片：会拍拍的，把成片找出来；别的旧照片，讲讲毛病。读不了就给 null。 */
    fun judge(uri: Uri, done: (Compare?) -> Unit) = brain.execute {
        val c = reading {
            val photo = Photos.load(act, uri, 1600)
            val s = Photos.shot(act, uri)
            if (s == null) composer.judge(uri, photo) else {
                val before = Photos.load(ImageDecoder.createSource(s.raw), 1600)
                val a = composer.advise(Photos.level(before, s.tilt).img(), live = false, least = .72f)
                val (look, done) = with(Photos) { about(act, uri).let { it.look to it.done } }
                shot(a, Made(s, before, photo, emptyMap(), look, !done, a.scene, models.faces(before.img(), a.scene.heads).isNotEmpty()))
            }
        }
        act.runOnUiThread { done(c) }
    }

    /** 一键改好。[off] 是人关掉的几样，[look] 是人挑的色调。改好的先看，点了保存才存。读不了就给 null。 */
    fun fix(c: Compare, off: Set<Fix>, look: Look?, done: (Fixed?) -> Unit) = brain.execute {
        val f = reading {
            val (lit, made, focal) = with(Photos) { about(act, c.uri).let { Triple(it.lit, it.done, it.focal) } }
            // 会拍做过的成片，光线、皮肤、色调都调过了，不再来一遍
            Photos.fix(Photos.load(act, c.uri), composer.plan(c.photo, Fix.LEVEL !in off), if (made) off + Fix.LIGHT + Fix.FACE + Fix.COLOR else off, lit, models, looks, look, focal, moles, false)
        }
        act.runOnUiThread { done(f) }
    }

    /** 照片可能已经删了、是坏的，或者别的 App 分享来的不让读；存的时候，手机可能满了。 */
    private inline fun <T> reading(f: () -> T): T? = try { f() } catch (e: IOException) { null } catch (e: SecurityException) { null }

    /** 旧照片改好的，存成新的一张。 */
    fun save(c: Compare, f: Fixed, look: Look?, done: (Uri?) -> Unit) = darkroom.execute {
        val uri = reading { Photos.save(act, Photos.done(act, f.photo, Photos.about(act, c.uri), look)) }
        act.runOnUiThread { done(uri) }
    }

    /** 给这张配文案，第 [round] 批。 */
    fun captions(c: Compare, s: Scene, face: Boolean, round: Int): List<Caption> {
        val at = reading { with(Photos) { about(act, c.uri).time } }
        return words.of(s, c.made?.shot?.selfie == true, face, at, c.uri.hashCode(), round)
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

    /** 做照片的线程整个 App 共用一个：界面重开了，也先把上一个界面没做完的做完。 */
    private companion object { val darkroom = Executors.newSingleThreadExecutor() }
}
