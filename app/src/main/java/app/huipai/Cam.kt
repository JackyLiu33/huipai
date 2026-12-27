package app.huipai

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 按一次快门拿到的：[jpeg] 是手机自己洗的那张，[burst] 是等着合成的一组原始数据，两样至少有一样。[shots] 是每张原始数据真正用的参数。
 * [live] 是实况，再过一会儿才录完；[time] 是照片是哪一刻的（见 clock）。
 */
class Take(val jpeg: ByteArray?, val burst: Burst?, val shots: List<CaptureResult>, val seen: CaptureResult, val live: CompletableFuture<Piece?>?, val time: Long)

/**
 * 相机。直接用系统的 Camera2：要自己定每一张的曝光、还要拿感光元件的原始数据，现成的库做不到。
 * 平时出三路画面：屏幕上的预览、看构图用的小图、等着拍的原始数据；手机给得起的话，再加一路它自己洗的照片保底。
 * 开着实况时，预览那一路同时送给录像用。
 * @param eyes 看小图用的线程
 */
class Cam(context: Context, private val eyes: Executor, private val look: (Glimpse) -> Unit) : SurfaceHolder.Callback {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val handler = HandlerThread("cam").apply { start() }.let { Handler(it.looper) }
    private val run = Executor { handler.post(it) }

    private val id = manager.cameraIdList.first { manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraMetadata.LENS_FACING_BACK }
    val lens = manager.getCameraCharacteristics(id)
    private val sizes = lens[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]!!
    /** 画面顺时针转多少度，才和手机竖着拿时的屏幕一致。 */
    val turn = lens[CameraCharacteristics.SENSOR_ORIENTATION]!!
    val range = lens[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]!!.let { it.lower..it.upper }
    private val area = lens[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]!!
    /** 原始数据要多大的。超过两千五百万像素的不要：好几张一起合成，内存放不下。 */
    private val raw = if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in lens[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]!!)
        biggest(sizes.getOutputSizes(ImageFormat.RAW_SENSOR)?.filter { it.width * it.height < 25_000_000 }?.toTypedArray()) else null
    private val still = biggest(sizes.getOutputSizes(ImageFormat.JPEG))!!
    /** 模拟手机没有录像用的芯片，全靠算，画面小一点才转得动。 */
    private val previews = sizes.getOutputSizes(SurfaceHolder::class.java).filter { fits(it) && it.height <= if (BuildConfig.TRIAL) 480 else 1080 }.sortedByDescending { it.width }

    val view = SurfaceView(context).also { it.holder.addCallback(this); it.holder.setFixedSize(previews[0].width, previews[0].height) }
    private var surface: Surface? = null
    private var wanted = false
    private var opening = false
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var readers = emptyList<ImageReader>()
    private val small get() = readers.first { it.imageFormat == ImageFormat.YUV_420_888 }
    private val rawReader get() = readers.find { it.imageFormat == ImageFormat.RAW_SENSOR }
    private val jpegReader get() = readers.find { it.imageFormat == ImageFormat.JPEG }
    /** 实况：要不要、录不录声音，和正在录的那个。 */
    private var lively = false
    private var hears = false
    private var live: Live? = null
    /** 这台手机答应了一边拍一边录，真录起来却出错：以后不录了，拍照要紧。 */
    private var clumsy = false
    /** 人看得到的画面送到哪里：屏幕，还有录像。 */
    private val screen get() = listOfNotNull(surface, live?.surface).toTypedArray()
    /** 连拍中间插几张平常的画面，实况才不会卡住。有的手机换一次曝光要过好几张才生效，那就不能插。 */
    private var mixes = BuildConfig.TRIAL || lens[CameraCharacteristics.SYNC_MAX_LATENCY] == CameraMetadata.SYNC_MAX_LATENCY_PER_FRAME_CONTROL

    private var seen: TotalCaptureResult? = null
    @Volatile private var glimpse: Glimpse? = null
    /** 1 倍时用的是哪个镜头。换到长焦、超广角以后，就用手机自己洗的照片。 */
    private var home: String? = null
    private var now: String? = null
    private val away get() = zoom < 1f || now != home
    /** 现在用的是第几种组合，和一开始试出来最好的那种（还没试出来是 -1）。 */
    private var at = 0
    private var best = -1
    private var tries = 0
    private var taking: Taking? = null
    @Volatile var zoom = 1f
        private set
    var flash = false
    private var focus: MeteringRectangle? = null

    /** 想要实况，手机不答应。 */
    var refuses = false
        private set

    /** 拍照方式，写在「更多」里。 */
    var way = "相机还没打开过"
        private set

    /** 这个镜头的底细，找毛病用。 */
    val about get() = "镜头 $id ${lens.physicalCameraIds} 现在 $now 主 $home，等级 ${lens[CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL]} 能力 ${lens[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.toList()} " +
        "延迟 ${lens[CameraCharacteristics.SYNC_MAX_LATENCY]}，变焦 $range，原始 ${sizes.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList()} 照片 $still 预览 ${previews[0]}，第 $at 种组合，插画面 $mixes"

    private fun fits(s: Size) = abs(s.width * 3 - s.height * 4) <= s.width / 50
    private fun biggest(all: Array<Size>?) = all?.filter(::fits)?.ifEmpty { all.toList() }?.maxByOrNull { it.width.toLong() * it.height }

    // ---------- 开、关 ----------

    fun start() = handler.post { wanted = true; open() }

    /** 正拍着的话，拍完再关。 */
    fun stop() = handler.post { wanted = false; if (taking == null) close() }

    override fun surfaceCreated(h: SurfaceHolder) = Unit

    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, height: Int) {
        handler.post { if (surface != h.surface || session == null) { surface = h.surface; if (device == null) open() else connect(0) } }
    }

    override fun surfaceDestroyed(h: SurfaceHolder) {
        handler.post { surface = null; close() }
    }

    @SuppressLint("MissingPermission")
    private fun open() {
        if (!wanted || opening || surface == null || device != null) return
        opening = true
        try {
            manager.openCamera(id, run, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    opening = false
                    if (!wanted || surface == null) return d.close()
                    device = d
                    connect(0)
                }
                override fun onDisconnected(d: CameraDevice) = lost(d)
                override fun onError(d: CameraDevice, error: Int) { if (live != null) clumsy = true; lost(d) }
            })
        } catch (e: CameraAccessException) {
            opening = false
            again()
        }
    }

    /** 别的 App 抢走了相机，或者相机自己出了错：关掉，过一会儿再开。 */
    private fun lost(d: CameraDevice) {
        opening = false
        d.close()
        close()
        again()
    }

    private fun again() = handler.postDelayed({ open() }, 800)

    private fun close() {
        taking?.finish()
        session = null
        device?.close()
        device = null
        shut()
    }

    /** 小图那一路在自己的线程上关，免得正看着就没了。 */
    private fun shut() {
        readers.forEach { r -> if (r.imageFormat == ImageFormat.YUV_420_888) eyes.execute { r.close() } else r.close() }
        readers = emptyList()
        live?.close()
        live = null
    }

    private class Way(val live: Boolean, val raw: Boolean, val jpeg: Boolean)

    /** 要哪几样，从最想要的排起。 */
    private val ways get() = buildList {
        val lives = if (lively && !clumsy) listOf(true, false) else listOf(false)
        if (raw != null) for (l in lives) { add(Way(l, true, true)); add(Way(l, true, false)) }
        for (l in lives) add(Way(l, false, true))
    }

    /** 实况开关。[sound]：录不录声音。 */
    fun live(on: Boolean, sound: Boolean) = handler.post {
        if (on == lively && sound == hears) return@post
        lively = on
        hears = sound
        connect(0)
    }

    /** 一样样试：最好是原始数据、照片、实况都有；手机不答应，就少要一样。 */
    private fun connect(step: Int) {
        val d = device ?: return
        val out = surface ?: return
        val way = ways.getOrNull(step) ?: return lost(d)
        val mine = ++tries
        if (step == 0) best = -1
        session = null
        shut()
        if (way.live) live = try { Live(previews[0], hears) } catch (e: IOException) { null } catch (e: RuntimeException) { null } ?: return connect(step + 1)
        readers = listOfNotNull(
            ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 3),
            raw?.takeIf { way.raw }?.let { ImageReader.newInstance(it.width, it.height, ImageFormat.RAW_SENSOR, 6) },
            still.takeIf { way.jpeg }?.let { ImageReader.newInstance(it.width, it.height, ImageFormat.JPEG, 2) },
        )
        // 来不及看的帧直接跳过，只看最新的
        small.setOnImageAvailableListener({ r -> eyes.execute { r.acquireLatestImage()?.use { Glimpse(it, turn) }?.let { glimpse = it; look(it) } } }, handler)
        rawReader?.setOnImageAvailableListener({ r -> r.acquireNextImage()?.use { i -> taking?.raw(i) } }, handler)
        jpegReader?.setOnImageAvailableListener({ r -> r.acquireNextImage()?.use { i -> taking?.jpeg(i.planes[0].buffer.let { b -> ByteArray(b.remaining()).also(b::get) }) } }, handler)
        val done = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (mine != tries || device != d) return
                session = s
                at = step
                if (best < 0) best = step
                refuses = lively && live == null
                this@Cam.way = (if (!way.raw) "单张" else if (way.jpeg) "连拍合成，另有单张保底" else "连拍合成") + if (!lively) "" else if (refuses) "，录不了实况" else if (hears) "，实况" else "，实况没声音"
                Log.i("Huipai", "camera way=$step live=${way.live} raw=${way.raw} $raw jpeg=${way.jpeg} $still preview=${previews[0]}")
                repeat()
            }
            override fun onConfigureFailed(s: CameraCaptureSession) { if (mine == tries) connect(step + 1) }
        }
        try {
            // 预览和录像用同一路画面：相机只出一份，系统分给两边
            val shown = OutputConfiguration(out).apply { live?.let { enableSurfaceSharing(); addSurface(it.surface) } }
            val config = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(shown) + readers.map { OutputConfiguration(it.surface) }, run, done)
            val fits = try { d.isSessionConfigurationSupported(config) } catch (e: UnsupportedOperationException) { true }      // 说不准就直接试
            if (fits || step == ways.size - 1) d.createCaptureSession(config) else connect(step + 1)
        } catch (e: CameraAccessException) {
            connect(step + 1)
        } catch (e: IllegalArgumentException) {
            connect(step + 1)
        }
    }

    // ---------- 取景 ----------

    private fun request(template: Int, vararg to: Surface) = device!!.createCaptureRequest(template).apply {
        to.forEach(::addTarget)
        set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        set(CaptureRequest.CONTROL_AF_MODE, if (focus == null) CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE else CameraMetadata.CONTROL_AF_MODE_AUTO)
        focus?.let { set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(it)); set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(it)) }
        set(CaptureRequest.CONTROL_AE_MODE, if (flash) CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH else CameraMetadata.CONTROL_AE_MODE_ON)
        set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
    }

    private fun usual() = request(CameraDevice.TEMPLATE_PREVIEW, *screen, small.surface)

    private fun repeat() = safely { it.setRepeatingRequest(usual().build(), watch, handler) }

    private val watch = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) {
            seen = r
            now = r[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]
            if (home == null && zoom == 1f) home = now
            // 手机只肯在原始数据和照片里给一样时：离开主镜头就换成照片，回来再换回去
            if (taking == null && session == s) if (jpegReader == null && away) connect(ways.indexOfFirst { !it.raw }) else if (at != best && !away) connect(best)
        }
    }

    /** 相机随时可能被关掉（切走了、别的 App 抢了），那就算了，回来会重开。 */
    private inline fun safely(f: (CameraCaptureSession) -> Unit) {
        try {
            session?.let(f)
        } catch (e: CameraAccessException) {
            Log.i("Huipai", "camera gone")
        } catch (e: IllegalStateException) {
            Log.i("Huipai", "session gone")
        }
    }

    fun zoomTo(z: Float) {
        zoom = z.coerceIn(range)
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    private val refresh = Runnable { repeat() }

    fun light(on: Boolean) = handler.post { flash = on; repeat() }

    /** 对焦、测光都对着画面上的 (x, y)，竖着看的 0..1。过几秒自己放开。 */
    fun focusOn(x: Float, y: Float) = handler.post {
        val (u, v) = when (turn) { 90 -> y to 1 - x; 270 -> 1 - y to x; 180 -> 1 - x to 1 - y; else -> x to y }
        val r = min(area.width(), area.height()) / 12
        val cx = area.left + (u * area.width()).toInt()
        val cy = area.top + (v * area.height()).toInt()
        focus = MeteringRectangle(Rect(cx - r, cy - r, cx + r, cy + r).also { it.intersect(area) }, MeteringRectangle.METERING_WEIGHT_MAX)
        repeat()
        safely { it.capture(usual().apply { set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START) }.build(), null, handler) }
        handler.removeCallbacks(release)
        handler.postDelayed(release, 4000)
    }

    private val release = Runnable { focus = null; repeat() }

    // ---------- 拍 ----------

    /** 正在拍的这一次：等照片、等原始数据，齐了就交出去。 */
    private inner class Taking(val seen: CaptureResult, val burst: Burst?, val frames: Int, val wantJpeg: Boolean, turned: Int, val done: (Take?) -> Unit) : CameraCaptureSession.CaptureCallback() {
        val piece = live?.cut((turn + turned) % 360)
        var jpeg: ByteArray? = null
        var time = 0L
        val shots = ArrayList<CaptureResult>()
        var rawFailed = 0
        var jpegFailed = false

        fun raw(i: android.media.Image) { burst?.add(i); check() }
        fun jpeg(b: ByteArray) { jpeg = b; check() }

        override fun onCaptureStarted(s: CameraCaptureSession, q: CaptureRequest, at: Long, frame: Long) { if (q.tag != null && time == 0L) time = clock(at) }
        override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) {
            if (q.tag == RAW) shots += r
            check()
        }
        override fun onCaptureFailed(s: CameraCaptureSession, q: CaptureRequest, f: android.hardware.camera2.CaptureFailure) {
            if (q.tag == RAW) rawFailed++ else if (q.tag == JPEG) jpegFailed = true
            check()
        }

        private fun check() {
            val rawDone = burst == null || min(burst.size, shots.size) + rawFailed >= frames
            if (rawDone && (!wantJpeg || jpeg != null || jpegFailed)) { finish(); if (!wanted) close() }
        }

        fun finish() {
            if (taking != this) return
            taking = null
            handler.removeCallbacks(late)
            val ok = burst != null && burst.size > 0 && shots.isNotEmpty()
            // 插了别的画面，曝光就乱了（报的数乱了，或者报的没乱、拍出来的亮度乱了）：以后不插
            if (!ok) burst?.close() else if (shots.maxOf { it.light() } > 1.1f * shots.minOf { it.light() } || burst.uneven) mixes = false
            done(if (ok || jpeg != null) Take(jpeg, burst.takeIf { ok }, shots, seen, piece, time) else null)
        }
    }

    private val late = Runnable {
        val none = taking?.burst?.size == 0
        taking?.finish()
        if (!wanted) return@Runnable close()
        // 要了原始数据却一张没来：先试试不录像；还是没有，那就是这台手机给不了，以后用它自己洗的
        if (none && live != null) { clumsy = true; connect(0) } else if (none) best = ways.indexOfFirst { !it.raw }
    }

    /**
     * 拍一张。[steady] 手机端得稳不稳；[turned] 手机顺时针横了多少度。
     * 平时连拍好几张原始数据，都故意少曝一点，亮处就不会死白；暗处靠好几张叠在一起变干净。
     */
    fun shoot(steady: Boolean, turned: Int, done: (Take?) -> Unit) = handler.post {
        val seen = seen
        val g = glimpse
        if (session == null || taking != null || seen == null || g == null) { done(null); return@post }
        val dark = flash && jpegReader != null && seen[CaptureResult.CONTROL_AE_STATE] == CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED
        if (dark) flashThen { single(seen, turned, done) } else if (rawReader == null || away) single(seen, turned, done) else {
            val look = g.tint()
            val e = expose(seen, look.hot, steady)
            val wantJpeg = jpegReader != null
            val t = Taking(seen, Burst(lens, raw!!.width, raw.height, zoom, (turn + turned) % 360, look), e.frames, wantJpeg, turned, done)
            taking = t
            val rawRequest = request(CameraDevice.TEMPLATE_STILL_CAPTURE, rawReader!!.surface).apply {
                set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, e.time)
                set(CaptureRequest.SENSOR_SENSITIVITY, e.iso)
                set(CaptureRequest.SENSOR_FRAME_DURATION, max(e.time, sizes.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, raw)))
                set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)
                setTag(RAW)
            }.build()
            // 中间插的画面和按快门前一样亮，实况里才不会一闪一闪；快门不超过三十分之一秒，免得把连拍拖长
            val between = usual().apply {
                val time = seen[CaptureResult.SENSOR_EXPOSURE_TIME] ?: 10_000_000L
                val short = min(time, 33_333_333L)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, short)
                set(CaptureRequest.SENSOR_FRAME_DURATION, 33_333_333L)
                set(CaptureRequest.SENSOR_SENSITIVITY, ((seen[CaptureResult.SENSOR_SENSITIVITY] ?: 100) * time / short).toInt().coerceIn(lens[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE]!!.let { it.lower..it.upper }))
                seen[CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST]?.let { set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, it) }
            }.build()
            val raws = List(e.frames) { rawRequest }
            val all = listOfNotNull(picture(turned).takeIf { wantJpeg }) + if (live != null && mixes) raws.chunked(2).flatMap { it + between } else raws
            safely { it.captureBurst(all, t, handler) }
            handler.postDelayed(late, 4000)
        }
    }

    private fun picture(turned: Int) = request(CameraDevice.TEMPLATE_STILL_CAPTURE, jpegReader!!.surface, *if (live != null) screen + small.surface else emptyArray()).apply {
        setTag(JPEG)
        set(CaptureRequest.JPEG_ORIENTATION, (turn + turned) % 360)
        set(CaptureRequest.JPEG_QUALITY, 96.toByte())
    }.build()

    private fun single(seen: CaptureResult, turned: Int, done: (Take?) -> Unit) {
        val t = Taking(seen, null, 0, true, turned, done)
        taking = t
        safely { it.capture(picture(turned), t, handler) }
        handler.postDelayed(late, 4000)
    }

    /** 闪光灯先亮一下定好曝光，再拍。 */
    private fun flashThen(go: () -> Unit) = safely { s ->
        val q = usual().apply { set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START) }
        s.capture(q.build(), null, handler)
        fun wait(left: Int) { handler.postDelayed({ if (left > 0 && seen?.get(CaptureResult.CONTROL_AE_STATE) == CameraMetadata.CONTROL_AE_STATE_PRECAPTURE) wait(left - 1) else go() }, 100) }
        wait(20)
    }

    private class Exposure(val time: Long, val iso: Int, val frames: Int)

    /**
     * 每张曝多少。亮处白得越多，就少曝越多（1～3 档）。
     * 先降感光度，画质最好；降到底了再缩短快门。灯下的快门不能短过灯闪一下的时间，不然画面上会有条纹。
     */
    private fun expose(seen: CaptureResult, hot: Float, steady: Boolean): Exposure {
        val t0 = seen[CaptureResult.SENSOR_EXPOSURE_TIME] ?: 10_000_000L
        val iso0 = (seen[CaptureResult.SENSOR_SENSITIVITY] ?: 100) * (seen[CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST] ?: 100) / 100f
        val down = if (hot < .0005f) 1f else (1.7f + .4f * log2(hot / .001f)).coerceIn(1.5f, 3f)
        val isos = lens[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE]!!
        val times = lens[CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE]!!
        val want = t0 * iso0 / 2f.pow(down)                          // 快门 × 感光度
        val longest = min(t0, if (steady) 62_000_000L else 33_000_000L)
        val blink = when (seen[CaptureResult.STATISTICS_SCENE_FLICKER]) { CameraMetadata.STATISTICS_SCENE_FLICKER_50HZ -> 10_000_000L; CameraMetadata.STATISTICS_SCENE_FLICKER_60HZ -> 8_333_333L; else -> 0L }
        val iso = (want / longest).roundToInt().coerceIn(isos.lower, isos.upper)
        val time = (want / iso).roundToLong().coerceIn(times.lower, longest).let { if (it < blink && t0 >= blink) blink else it }
        val frames = if (iso > 800) 12 else 8
        return Exposure(time, iso, min(frames, max(6, (600_000_000 / time).toInt())))
    }

    private companion object { const val RAW = "raw"; const val JPEG = "jpeg" }
}
