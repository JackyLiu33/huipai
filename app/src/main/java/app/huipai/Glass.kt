package app.huipai

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30.*
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.SurfaceHolder
import app.huipai.brain.Face
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 相机的画面先过一道显卡：换上色调、把皮肤匀一点，再分给屏幕和实况的录像。这样取景时看到的、实况里录下的，都和成片是一个样子。
 * 一边看一边录的做法来自 Google 的 Grafika，取景时怎么磨皮参考了 GPUPixel（都是 Apache 2.0）。
 * @param size 相机送来的画面多大（横着的）；出去的都是手机竖着拿时的样子，前置的和照镜子一样
 */
class Glass(size: Size) : SurfaceHolder.Callback {
    private class Out(val surface: EGLSurface, val w: Int, val h: Int)

    private val handler = HandlerThread("glass").apply { start() }.let { Handler(it.looper) }
    private lateinit var display: EGLDisplay
    private lateinit var config: EGLConfig
    private lateinit var context: EGLContext
    private lateinit var idle: EGLSurface
    private lateinit var picture: SurfaceTexture
    private var program = 0
    private val aspect = size.height.toFloat() / size.width
    private var screen: Out? = null
    private var film: Out? = null

    /** 相机往这里送画面。 */
    val surface: Surface

    /** 画面里的脸：先是每张脸的中心和多宽，再是两只眼睛，再是嘴，手机竖着时的 0..1。空着的位子宽是 0。 */
    @Volatile private var skin = List(3) { FloatArray(4 * MOST) }

    init {
        now {
            open()
            val names = IntArray(2).also { glGenTextures(2, it, 0) }
            glActiveTexture(GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_3D, names[1])
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, names[0])
            for (t in intArrayOf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_3D)) {
                for (k in intArrayOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(t, k, GL_LINEAR)
                for (k in intArrayOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T, GL_TEXTURE_WRAP_R)) if (t == GL_TEXTURE_3D || k != GL_TEXTURE_WRAP_R) glTexParameteri(t, k, GL_CLAMP_TO_EDGE)
                glActiveTexture(GL_TEXTURE1)
            }
            program = program()
            glUseProgram(program)
            glUniform1i(at("picture"), 0)
            glUniform1i(at("look"), 1)
            glUniform1f(at("aspect"), aspect)
            picture = SurfaceTexture(names[0]).apply { setDefaultBufferSize(size.width, size.height); setOnFrameAvailableListener({ draw() }, handler) }
        }
        surface = Surface(picture)
    }

    /** 换色调：33×33×33 的色表。 */
    fun wear(table: FloatArray) = handler.post {
        val b = ByteBuffer.allocateDirect(table.size)
        for (v in table) b.put((v * 255).roundToInt().toByte())
        glActiveTexture(GL_TEXTURE1)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage3D(GL_TEXTURE_3D, 0, GL_RGB8, 33, 33, 33, 0, GL_RGB, GL_UNSIGNED_BYTE, b.rewind())
    }

    /** 这一帧里的脸（位置按手机竖着时算）。 */
    fun faces(all: List<Face>) {
        val new = List(3) { FloatArray(4 * MOST) }
        all.take(MOST).forEachIndexed { i, f ->
            val (a, b, _, m) = f.points
            floatArrayOf(f.box.cx, f.box.cy, max(f.box.w, f.box.h * .75f / aspect)).copyInto(new[0], 4 * i)
            floatArrayOf(a.first, a.second, b.first, b.second).copyInto(new[1], 4 * i)
            floatArrayOf(m.first, m.second).copyInto(new[2], 4 * i)
        }
        skin = new
    }

    /** 实况要录的话，画面也送到 [to] 去；不录就是 null。 */
    fun film(to: Surface?, w: Int = 0, h: Int = 0) = now { film?.let(::drop); film = to?.let { out(it, w, h) } }

    override fun surfaceCreated(h: SurfaceHolder) = Unit
    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, height: Int) = now { screen?.let(::drop); screen = out(h.surface, w, height) }
    override fun surfaceDestroyed(h: SurfaceHolder) = now { screen?.let(::drop); screen = null }

    /** 在显卡那个线程上做，做完才回来：屏幕、录像收回去以前，要先放手。 */
    private fun now(f: () -> Unit) { CompletableFuture<Unit>().also { done -> handler.post { f(); done.complete(Unit) } }.join() }

    private fun open() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val n = IntArray(2)
        EGL14.eglInitialize(display, n, 0, n, 1)
        val found = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        ), 0, found, 0, 1, n, 0)
        config = found[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        idle = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, idle, idle, context)
    }

    private fun out(s: Surface, w: Int, h: Int) = Out(EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0), w, h)

    private fun drop(o: Out) {
        EGL14.eglMakeCurrent(display, idle, idle, context)
        EGL14.eglDestroySurface(display, o.surface)
    }

    private fun program(): Int {
        val p = glCreateProgram()
        for ((type, text) in listOf(GL_VERTEX_SHADER to CORNERS, GL_FRAGMENT_SHADER to PAINT)) {
            val s = glCreateShader(type)
            glShaderSource(s, text)
            glCompileShader(s)
            val ok = IntArray(1).also { glGetShaderiv(s, GL_COMPILE_STATUS, it, 0) }
            check(ok[0] == GL_TRUE) { glGetShaderInfoLog(s) }
            glAttachShader(p, s)
        }
        glLinkProgram(p)
        return p
    }

    private fun at(name: String) = glGetUniformLocation(program, name)

    private val turn = FloatArray(16)

    private fun draw() {
        glActiveTexture(GL_TEXTURE0)      // 新来的画面放在哪个槽里，看这一句；放错了就是一片黑
        picture.updateTexImage()
        picture.getTransformMatrix(turn)
        glUniformMatrix4fv(at("turn"), 1, false, turn, 0)
        skin.zip(listOf("face", "eyes", "mouth")) { v, name -> glUniform4fv(at(name), MOST, v, 0) }
        for (o in listOfNotNull(screen, film)) {
            EGL14.eglMakeCurrent(display, o.surface, o.surface, context)
            glViewport(0, 0, o.w, o.h)
            glDrawArrays(GL_TRIANGLES, 0, 3)
            if (o === film) EGLExt.eglPresentationTimeANDROID(display, o.surface, picture.timestamp)
            EGL14.eglSwapBuffers(display, o.surface)
        }
    }

    private companion object {
        const val MOST = 4

        /** 一个大三角形盖满画面。at 是画面里的位置，左上角是 (0,0)；uv 是到相机的画面里哪里去取。 */
        const val CORNERS = """#version 300 es
            uniform mat4 turn;
            out vec2 at;
            out vec2 uv;
            void main() {
                vec2 p = vec2(gl_VertexID & 1, gl_VertexID >> 1) * 2.;
                at = vec2(p.x, 1. - p.y);
                uv = (turn * vec4(p, 0, 1)).xy;
                gl_Position = vec4(p * 2. - 1., 0, 1);
            }"""

        /** 脸上：周围颜色差不多的点取平均，差得多的（眼睛、眉毛、轮廓）不掺和；比自己亮的多听一点，痘和痘印就往旁边的好皮肤上靠；可要是红色也少了一截，那是痣、是眉毛胡子，不动它。然后查色表。 */
        const val PAINT = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            uniform samplerExternalOES picture;
            uniform mediump sampler3D look;
            uniform mat4 turn;
            uniform float aspect;
            uniform vec4 face[4];
            uniform vec4 eyes[4];
            uniform vec4 mouth[4];
            in vec2 at;
            in vec2 uv;
            out vec4 color;
            float far(vec2 p) { return length((at - p) * vec2(1, 1. / aspect)); }
            void main() {
                vec3 c = texture(picture, uv).rgb;
                float k = 0., wide = 0.;
                for (int i = 0; i < 4; i++) {
                    float w = max(face[i].z, .001);
                    float m = 1. - smoothstep(.55, .75, length((at - face[i].xy) * vec2(1, .8 / aspect)) / w);
                    m *= smoothstep(.09, .17, min(far(eyes[i].xy), far(eyes[i].zw)) / w) * smoothstep(.1, .2, far(mouth[i].xy) / w);
                    wide = mix(wide, w, step(k + .0001, m));
                    k = max(k, m);
                }
                if (k > 0.) {
                    vec3 sum = c * 4.;
                    float n = 4.;
                    for (int j = 0; j < 24; j++) {
                        float a = float(j) * 2.39996, r = wide * .05 * sqrt((float(j) + .5) / 24.);
                        vec3 s = texture(picture, uv + (turn * vec4(cos(a) * r, sin(a) * r * aspect, 0, 0)).xy).rgb;
                        float w = max(0., 1. - mix(9., 2.4, step(0., dot(s - c, vec3(1)))) * length(s - c) - 8. * max(0., (s.r - c.r) / max(c.r, .1) - .05));
                        sum += s * w;
                        n += w;
                    }
                    vec3 m = sum / n;
                    k *= clamp(min(c.r, m.r) * 4. - .8, 0., 1.);
                    c = mix(c, m, .95 * k);
                    c += .12 * k * c * (1. - c);
                }
                color = vec4(texture(look, c * (32. / 33.) + .5 / 33.).rgb, 1);
            }"""
    }
}
