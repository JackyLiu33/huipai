package app.huipai

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val RATE = 48000
/** 快门前后各留多久，一共记着多久。微秒。 */
private const val SIDE = 1_500_000L
private const val KEEP = 3_800_000L

/** 相机报时间有两种钟（手机睡着的时候走不走），都换成 System.nanoTime 那种，单位微秒。 */
fun clock(ns: Long): Long {
    val up = System.nanoTime()
    val all = SystemClock.elapsedRealtimeNanos()
    return (if (abs(all - ns) < abs(up - ns)) ns - all + up else ns) / 1000
}

/** 压缩好的一小份：视频里是一帧。 */
class Bit(val data: ByteArray, val time: Long, val key: Boolean)

/**
 * 实况：取景时一直录着（调过色、匀过皮肤的画面），但只在内存里留最近三秒多；按了快门，再等一会儿，把前后各一秒半截出来。没按快门的，过一会儿就丢掉。
 * 做法来自 Google 的 Grafika（Apache 2.0）：硬件编码器一直转着，压好的画面排成一队，旧的从队头丢掉，要用时从关键帧开始截。
 * 声音量小，先留原样的，截下来以后再压缩。
 */
class Live(w: Int, h: Int, sound: Boolean) {
    private class Wish(val at: Long, val turn: Int, val done: CompletableFuture<Piece?>)

    private val handler = HandlerThread("live").apply { start() }.let { Handler(it.looper) }
    private val frames = ArrayDeque<Bit>()
    private val wishes = ArrayList<Wish>()
    private var look: MediaFormat? = null
    /** 上一个关键帧（或者上次催）是什么时候。 */
    private var begun = 0L
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    /** 画面送到这里，见 Glass.film。 */
    val surface: Surface

    init {
        codec.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(c: MediaCodec, i: Int) = Unit
            override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) { look = f }
            override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { look = null }
            override fun onOutputBufferAvailable(c: MediaCodec, i: Int, b: MediaCodec.BufferInfo) {
                if (b.size > 0 && b.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val now = clock(b.presentationTimeUs * 1000)
                    val key = b.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    frames += Bit(c.getOutputBuffer(i)!!.bytes(b), now, key)
                    // 只能从关键帧开始截。暗的时候一秒没几帧，编码器按帧数算，隔好几秒才给一个：催它
                    if (key || now > begun + 1_000_000) { if (!key) c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }); begun = now }
                    while (frames.first().time < now - KEEP) frames.removeFirst()
                    wishes.filter { it.at + SIDE <= now }.forEach(::finish)
                }
                c.releaseOutputBuffer(i, false)
            }
        }, handler)
        codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 14_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, .5f)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = codec.createInputSurface()
        codec.start()
    }

    /** 放在最后：前面录像的准备要是出了错，麦克风就不会打开。 */
    private val ears = if (sound) Ears() else null

    /** 从现在起，前后各要一秒半，录够了才交出来。[turn] 是顺时针转多少度才正。 */
    fun cut(turn: Int): CompletableFuture<Piece?> {
        val w = Wish(System.nanoTime() / 1000, turn, CompletableFuture())
        handler.post { wishes += w }
        handler.postDelayed({ finish(w) }, 2 * SIDE / 1000)      // 画面断了就不等了
        return w.done
    }

    private fun finish(w: Wish) {
        if (!wishes.remove(w)) return
        val from = frames.indexOfLast { it.key && it.time <= w.at - SIDE }.takeIf { it >= 0 } ?: frames.indexOfFirst { it.key }
        val part = frames.drop(max(0, from)).filter { it.time <= w.at + SIDE }
        w.done.complete(look?.takeIf { from >= 0 && part.size > 5 }?.let { Piece(it, part, ears?.cut(part.first().time, part.last().time), w.turn) })
    }

    fun close() {
        ears?.on = false
        handler.post {
            wishes.toList().forEach(::finish)
            codec.release()
            surface.release()
            handler.looper.quit()
        }
    }
}

/** 麦克风：最近四秒的声音，转着圈存。 */
@SuppressLint("MissingPermission")
class Ears {
    @Volatile var on = true
    private val ring = ShortArray(4 * RATE)
    private var heard = 0L
    /** 第一个采样是什么时候的。 */
    private var zero = 0L

    init {
        thread(name = "ears") {
            val mic = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, RATE)
            if (mic.state == AudioRecord.STATE_INITIALIZED) {
                mic.startRecording()
                val part = ShortArray(RATE / 50)
                val stamp = AudioTimestamp()
                while (on) {
                    val n = mic.read(part, 0, part.size)
                    if (n <= 0) break
                    synchronized(ring) {
                        for (i in 0 until n) ring[((heard + i) % ring.size).toInt()] = part[i]
                        heard += n
                        zero = if (mic.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) stamp.nanoTime / 1000 - stamp.framePosition * 1_000_000 / RATE
                        else System.nanoTime() / 1000 - heard * 1_000_000 / RATE
                    }
                }
            }
            mic.release()
        }
    }

    /** 这一段时间里的声音，和它真正从什么时候开始。 */
    fun cut(from: Long, to: Long) = synchronized(ring) {
        val last = ((to - zero) * RATE / 1_000_000).coerceIn(0, heard)
        val first = ((from - zero) * RATE / 1_000_000).coerceIn(min(last, max(0, heard - ring.size)), last)
        zero + first * 1_000_000 / RATE to ShortArray((last - first).toInt()) { ring[((first + it) % ring.size).toInt()] }
    }
}

/** 截下来的一段实况：[look] 是视频的格式，[sound] 是声音从什么时候开始、有哪些采样。 */
class Piece(private val look: MediaFormat, private val frames: List<Bit>, private val sound: Pair<Long, ShortArray>?, private val turn: Int) {
    val start = frames.first().time
    val length = frames.last().time - start
    val count = frames.size

    /** 封成 mp4，画面和声音按时间排好。 */
    fun mp4(file: File) {
        val m = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        m.setOrientationHint(turn)
        val tracks = listOf(look to frames) + listOfNotNull(sound?.takeIf { it.second.size > RATE / 10 }?.let(::aac))
        val all = tracks.flatMap { (format, bits) -> val t = m.addTrack(format); bits.map { t to it } }.filter { it.second.time >= start }.sortedBy { it.second.time }
        m.start()
        for ((t, b) in all) m.writeSampleData(t, ByteBuffer.wrap(b.data), MediaCodec.BufferInfo().apply { set(0, b.data.size, b.time - start, if (b.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) })
        m.stop()
        m.release()
    }

    private fun aac(sound: Pair<Long, ShortArray>): Pair<MediaFormat, List<Bit>> {
        val (from, pcm) = sound
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        c.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        val out = ArrayList<Bit>()
        val info = MediaCodec.BufferInfo()
        var put = 0
        var over = false
        while (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) {
            val i = if (over) -1 else c.dequeueInputBuffer(5000)
            if (i >= 0) {
                val b = c.getInputBuffer(i)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                val n = min(b.remaining(), pcm.size - put)
                b.put(pcm, put, n)
                over = n == 0
                c.queueInputBuffer(i, 0, n * 2, from + put * 1_000_000L / RATE, if (over) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                put += n
            }
            val o = c.dequeueOutputBuffer(info, 5000)
            if (o >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) out += Bit(c.getOutputBuffer(o)!!.bytes(info), info.presentationTimeUs, true)
                c.releaseOutputBuffer(o, false)
            }
        }
        val format = c.outputFormat
        c.release()
        return format to out
    }
}

private fun ByteBuffer.bytes(b: MediaCodec.BufferInfo) = ByteArray(b.size).also { position(b.offset); get(it) }
