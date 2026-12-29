package com.example.test

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.*
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch

// Camera frames go in, a gyro-corrected and slightly cropped picture comes out
class Stabilizer(context: Context, private val fu: Float, private val fv: Float,
                 private val zoom: () -> Float) : SensorEventListener {
    // Tuning values
    private val crop = 0.86f          // how much of the picture is kept
    private val follow = 0.1          // higher follows your panning faster, but steadies less
    private val lag = 5_000_000L      // camera to gyro time offset in nanoseconds
    @Volatile var skew = 20_000_000L  // time the sensor takes to read one frame
    private val columns = 16          // slices corrected separately, against jelly wobble

    private val thread = HandlerThread("stabilizer").apply { start() }
    private val handler = Handler(thread.looper)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private lateinit var eglContext: EGLContext
    private var config: EGLConfig? = null
    private var videoEgl = EGL14.EGL_NO_SURFACE
    private var idle = EGL14.EGL_NO_SURFACE
    private var screenEgl = EGL14.EGL_NO_SURFACE
    private var program = 0
    private lateinit var stream: SurfaceTexture
    lateinit var input: Surface
        private set
    private val corners = ByteBuffer.allocateDirect((17 * 2 * 5) * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val matrix = FloatArray(16)

    private val angle = DoubleArray(3)
    private var last = 0L
    private val history = ArrayDeque<Pair<Long, DoubleArray>>()
    private var smooth: DoubleArray? = null

    private fun run(block: () -> Unit) {
        val done = CountDownLatch(1)
        handler.post { try { block() } finally { done.countDown() } }
        done.await()
    }

    private fun window(s: Surface) =
        EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0)

    init {
        run {
            EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
            val configs = arrayOfNulls<EGLConfig>(1)
            EGL14.eglChooseConfig(display, intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142, 1, EGL14.EGL_NONE), 0, configs, 0, 1, IntArray(1), 0)
            config = configs[0]
            eglContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            idle = EGL14.eglCreatePbufferSurface(display, config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(display, idle, idle, eglContext)

            fun shader(type: Int, code: String) = GLES20.glCreateShader(type).also {
                GLES20.glShaderSource(it, code)
                GLES20.glCompileShader(it)
            }
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER,
                "attribute vec2 p; attribute vec3 c; uniform mat4 m; uniform float k;" +
                "varying vec2 t; void main(){ gl_Position = vec4(p, 0.0, 1.0);" +
                "vec2 size = vec2(1080.0, 1920.0); vec2 v = p * 0.5 * k * size;" +
                "v = vec2(v.x * cos(c.z) - v.y * sin(c.z), v.x * sin(c.z) + v.y * cos(c.z)) / size;" +
                "t = (m * vec4(v + 0.5 + c.xy, 0.0, 1.0)).xy; }"))
            GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER,
                "#extension GL_OES_EGL_image_external : require\n" +
                "precision mediump float; uniform samplerExternalOES s; varying vec2 t;" +
                "void main(){ gl_FragColor = texture2D(s, t); }"))
            GLES20.glLinkProgram(program)
            GLES20.glUseProgram(program)
            // Each vertex holds its position (2 numbers) and its correction (3 numbers)
            for ((name, size, start) in listOf(Triple("p", 2, 0), Triple("c", 3, 2))) {
                val at = GLES20.glGetAttribLocation(program, name)
                corners.position(start)
                GLES20.glEnableVertexAttribArray(at)
                GLES20.glVertexAttribPointer(at, size, GLES20.GL_FLOAT, false, 20, corners)
            }
            corners.position(0)

            val id = IntArray(1)
            GLES20.glGenTextures(1, id, 0)
            val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
            GLES20.glBindTexture(target, id[0])
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            stream = SurfaceTexture(id[0])
            stream.setDefaultBufferSize(1920, 1080)
            stream.setOnFrameAvailableListener({ draw() }, handler)
            input = Surface(stream)
            sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
                sensors.registerListener(this, it, 5000, handler)
            }
        }
    }

    fun attachScreen(s: Surface) = run { screenEgl = window(s) }

    // Pass the recorder's surface to start saving frames, or null to stop
    fun setVideo(s: Surface?) = run {
        EGL14.eglMakeCurrent(display, idle, idle, eglContext)
        if (videoEgl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, videoEgl)
        videoEgl = if (s == null) EGL14.EGL_NO_SURFACE else window(s)
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (last != 0L) for (i in 0..2) angle[i] += e.values[i] * (e.timestamp - last) * 1e-9
        last = e.timestamp
        history.addLast(e.timestamp to angle.copyOf())
        if (history.size > 200) history.removeFirst()
    }

    override fun onAccuracyChanged(s: Sensor, a: Int) {}

    // Phone angle at a given moment, between the two nearest gyro readings
    private fun angleAt(time: Long): DoubleArray {
        var later: Pair<Long, DoubleArray>? = null
        for (i in history.indices.reversed()) {
            val sample = history[i]
            if (sample.first <= time) {
                val next = later ?: return sample.second
                val part = (time - sample.first).toDouble() / (next.first - sample.first)
                return DoubleArray(3) { sample.second[it] + (next.second[it] - sample.second[it]) * part }
            }
            later = sample
        }
        return later?.second ?: angle.copyOf()
    }

    private fun draw() {
        stream.updateTexImage()
        stream.getTransformMatrix(matrix)
        val start = stream.timestamp + lag
        val middle = angleAt(start + skew / 2)
        val path = smooth ?: middle.copyOf().also { smooth = it }
        val limits = doubleArrayOf(0.055 / (fv * zoom()), 0.055 / (fu * zoom()), 0.02)
        for (i in 0..2) {
            // Small shakes are smoothed strongly, real turns are followed quickly
            val gap = middle[i] - path[i]
            path[i] += gap * (follow + Math.abs(gap) * 8).coerceAtMost(0.5)
            // Never fall further behind than the crop can cover
            path[i] = path[i].coerceIn(middle[i] - limits[i], middle[i] + limits[i])
        }
        val values = FloatArray(17 * 2 * 5)
        var n = 0
        for (column in 0..columns) {
            val u = column.toFloat() / columns
            // The sensor reads this picture from the right side to the left
            val now = angleAt(start + (skew * (1 - u)).toLong())
            val x = ((now[1] - path[1]) * fu * zoom()).toFloat().coerceIn(-0.06f, 0.06f)
            val y = (-(now[0] - path[0]) * fv * zoom()).toFloat().coerceIn(-0.06f, 0.06f)
            val roll = (-(now[2] - path[2])).toFloat().coerceIn(-0.02f, 0.02f)
            for (edge in listOf(-1f, 1f)) {
                for (value in floatArrayOf(u * 2 - 1, edge, x, y, roll)) values[n++] = value
            }
        }
        corners.position(0)
        corners.put(values)
        corners.position(0)
        if (videoEgl != EGL14.EGL_NO_SURFACE) render(videoEgl)
        if (screenEgl != EGL14.EGL_NO_SURFACE) render(screenEgl)
    }

    private fun render(target: EGLSurface) {
        EGL14.eglMakeCurrent(display, target, target, eglContext)
        GLES20.glViewport(0, 0, 1080, 1920)
        for ((name, size, offset) in listOf(Triple("p", 2, 0), Triple("c", 3, 2))) {
            corners.position(offset)
            GLES20.glVertexAttribPointer(GLES20.glGetAttribLocation(program, name), size,
                GLES20.GL_FLOAT, false, 20, corners)
        }
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "m"), 1, false, matrix, 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "k"), crop)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, (columns + 1) * 2)
        if (target == videoEgl) EGLExt.eglPresentationTimeANDROID(display, target, System.nanoTime())
        EGL14.eglSwapBuffers(display, target)
    }

    fun close() {
        run {
            sensors.unregisterListener(this)
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (videoEgl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, videoEgl)
            EGL14.eglDestroySurface(display, idle)
            if (screenEgl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, screenEgl)
            videoEgl = EGL14.EGL_NO_SURFACE
            screenEgl = EGL14.EGL_NO_SURFACE
            EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglReleaseThread()
            stream.release()
            input.release()
        }
        thread.quitSafely()
    }
}
