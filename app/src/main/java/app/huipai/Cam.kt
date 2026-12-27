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
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 按一次快门拿到的：[jpeg] 是手机自己洗的那张，[burst] 是等着合成的一组原始数据，两样至少有一样。[shots] 是每张原始数据真正用的参数。 */
class Take(val jpeg: ByteArray?, val burst: Burst?, val shots: List<CaptureResult>, val seen: CaptureResult)

/**
 * 相机。直接用系统的 Camera2：要自己定每一张的曝光、还要拿感光元件的原始数据，现成的库做不到。
 * 平时出三路画面：屏幕上的预览、看构图用的小图、等着拍的原始数据；手机给得起的话，再加一路它自己洗的照片保底。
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
    private val previews = sizes.getOutputSizes(SurfaceHolder::class.java).filter { fits(it) && it.height <= 1080 }.sortedByDescending { it.width }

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

    private var seen: TotalCaptureResult? = null
    @Volatile private var glimpse: Glimpse? = null
    /** 1 倍时用的是哪个镜头。换到长焦、超广角以后，就用手机自己洗的照片。 */
    private var home: String? = null
    private var now: String? = null
    private val away get() = zoom < 1f || now != home
    /** 现在用的是第几种组合，和一开始试出来最好的那种。 */
    private var at = 0
    private var best = 0
    private var taking: Taking? = null
    @Volatile var zoom = 1f
        private set
    var flash = false
    private var focus: MeteringRectangle? = null

    /** 拍照方式，写在「更多」里。 */
    val way get() = when { session == null -> "相机没打开"; rawReader == null -> "单张"; jpegReader == null -> "连拍合成"; else -> "连拍合成，另有单张保底" }

    /** 这个镜头的底细，找毛病用。 */
    val about get() = "镜头 $id ${lens.physicalCameraIds} 现在 $now 主 $home，等级 ${lens[CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL]} 能力 ${lens[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.toList()} " +
        "延迟 ${lens[CameraCharacteristics.SYNC_MAX_LATENCY]}，变焦 $range，原始 ${sizes.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList()} 照片 $still 预览 ${previews[0]}，第 $at 种组合"

    private fun fits(s: Size) = abs(s.width * 3 - s.height * 4) <= s.width / 50
    private fun biggest(all: Array<Size>?) = all?.filter(::fits)?.ifEmpty { all.toList() }?.maxByOrNull { it.width.toLong() * it.height }

    // ---------- 开、关 ----------

    fun start() = handler.post { wanted = true; open() }

    fun stop() = handler.post { wanted = false; close() }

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
                override fun onError(d: CameraDevice, error: Int) = lost(d)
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
    }

    private val ways = buildList {
        if (raw != null) { add(listOf(raw to ImageFormat.RAW_SENSOR, still to ImageFormat.JPEG)); add(listOf(raw to ImageFormat.RAW_SENSOR)) }
        add(listOf(still to ImageFormat.JPEG))
    }

    /** 一样样试：最好是原始数据和照片都有；手机不答应，就少要一样。 */
    private fun connect(step: Int) {
        val d = device ?: return
        val out = surface ?: return
        val way = ways.getOrNull(step) ?: return lost(d)
        session = null
        shut()
        readers = listOf(ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 3)) + way.map { (s, f) -> ImageReader.newInstance(s.width, s.height, f, if (f == ImageFormat.JPEG) 2 else 6) }
        // 来不及看的帧直接跳过，只看最新的
        small.setOnImageAvailableListener({ r -> eyes.execute { r.acquireLatestImage()?.use { Glimpse(it, turn) }?.let { glimpse = it; look(it) } } }, handler)
        rawReader?.setOnImageAvailableListener({ r -> r.acquireNextImage()?.use { i -> taking?.raw(i) } }, handler)
        jpegReader?.setOnImageAvailableListener({ r -> r.acquireNextImage()?.use { i -> taking?.jpeg(i.planes[0].buffer.let { b -> ByteArray(b.remaining()).also(b::get) }) } }, handler)
        val config = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, (listOf(out) + readers.map { it.surface }).map(::OutputConfiguration), run, object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (device != d) return
                session = s
                at = step
                Log.i("Huipai", "camera way=$step raw=$raw jpeg=$still preview=${previews[0]}")
                repeat()
            }
            override fun onConfigureFailed(s: CameraCaptureSession) = connect(step + 1)
        })
        try {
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

    private fun repeat() = safely { it.setRepeatingRequest(request(CameraDevice.TEMPLATE_PREVIEW, surface!!, small.surface).build(), watch, handler) }

    private val watch = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) {
            seen = r
            now = r[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]
            if (home == null && zoom == 1f) { home = now; best = at }
            // 手机只肯在原始数据和照片里给一样时：离开主镜头就换成照片，回来再换回去
            if (taking == null && session == s) if (jpegReader == null && away) connect(ways.size - 1) else if (at != best && !away) connect(best)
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
        safely { it.capture(request(CameraDevice.TEMPLATE_PREVIEW, surface!!, small.surface).apply { set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START) }.build(), null, handler) }
        handler.removeCallbacks(release)
        handler.postDelayed(release, 4000)
    }

    private val release = Runnable { focus = null; repeat() }

    // ---------- 拍 ----------

    /** 正在拍的这一次：等照片、等原始数据，齐了就交出去。 */
    private inner class Taking(val seen: CaptureResult, val burst: Burst?, val frames: Int, val wantJpeg: Boolean, val done: (Take?) -> Unit) : CameraCaptureSession.CaptureCallback() {
        var jpeg: ByteArray? = null
        val shots = ArrayList<CaptureResult>()
        var failed = 0

        fun raw(i: android.media.Image) { burst?.add(i); check() }
        fun jpeg(b: ByteArray) { jpeg = b; check() }

        override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) {
            if (q.tag == RAW) shots += r
            check()
        }
        override fun onCaptureFailed(s: CameraCaptureSession, q: CaptureRequest, f: android.hardware.camera2.CaptureFailure) { failed++; check() }

        private fun check() {
            val rawDone = burst == null || min(burst.size, shots.size) + failed >= frames
            if (rawDone && (!wantJpeg || jpeg != null || failed > 0 && burst == null)) finish()
        }

        fun finish() {
            if (taking != this) return
            taking = null
            handler.removeCallbacks(late)
            val ok = burst != null && burst.size > 0 && shots.isNotEmpty()
            if (!ok) burst?.close()
            done(if (ok || jpeg != null) Take(jpeg, burst.takeIf { ok }, shots, seen) else null)
        }
    }

    private val late = Runnable {
        if (taking?.burst?.size == 0) best = ways.size - 1      // 要了原始数据却一张没来：这台手机给不了，以后就用它自己洗的
        taking?.finish()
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
            val t = Taking(seen, Burst(lens, raw!!.width, raw.height, zoom, (turn + turned) % 360, look), e.frames, wantJpeg, done)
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
            val all = (if (wantJpeg) listOf(picture(turned)) else emptyList()) + List(e.frames) { rawRequest }
            safely { it.captureBurst(all, t, handler) }
            handler.postDelayed(late, 4000)
        }
    }

    private fun picture(turned: Int) = request(CameraDevice.TEMPLATE_STILL_CAPTURE, jpegReader!!.surface).apply {
        set(CaptureRequest.JPEG_ORIENTATION, (turn + turned) % 360)
        set(CaptureRequest.JPEG_QUALITY, 96.toByte())
    }.build()

    private fun single(seen: CaptureResult, turned: Int, done: (Take?) -> Unit) {
        val t = Taking(seen, null, 0, true, done)
        taking = t
        safely { it.capture(picture(turned), t, handler) }
        handler.postDelayed(late, 4000)
    }

    /** 闪光灯先亮一下定好曝光，再拍。 */
    private fun flashThen(go: () -> Unit) = safely { s ->
        val q = request(CameraDevice.TEMPLATE_PREVIEW, surface!!, small.surface).apply { set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START) }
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

    private companion object { const val RAW = "raw" }
}
