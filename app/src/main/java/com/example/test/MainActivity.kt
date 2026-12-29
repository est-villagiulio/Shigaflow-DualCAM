package com.example.test

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.util.Size
import android.content.pm.ActivityInfo
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.*
import android.media.MediaRecorder
import android.net.Uri
import android.opengl.*
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.widget.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch

class MainActivity : Activity() {
    // Small window: left, top and size as fractions of the video frame
    @Volatile private var wx = 0.62f
    @Volatile private var wy = 0.05f
    @Volatile private var ws = 0.33f
    @Volatile private var swapped = false

    private lateinit var screen: SurfaceView
    private lateinit var minus: TextView
    private lateinit var plus: TextView
    private lateinit var rec: Shutter
    private lateinit var gallery: ImageView
    private val hideSize = Runnable { showSize(false) }
    private lateinit var clock: Chronometer

    private lateinit var thread: HandlerThread
    private lateinit var gl: Handler
    private var display = EGL14.EGL_NO_DISPLAY
    private var context = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var screenEgl = EGL14.EGL_NO_SURFACE
    private var videoEgl = EGL14.EGL_NO_SURFACE
    private val textures = IntArray(2)
    private val streams = arrayOfNulls<SurfaceTexture>(2)
    private val matrices = Array(2) { FloatArray(16) }
    private val cameras = mutableListOf<CameraDevice>()
    private var running = false
    private var torch = false
    @Volatile private var layout = 0 // 0 window, 1 top and bottom, 2 side by side
    @Volatile private var circle = false
    @Volatile private var mirror = true
    @Volatile private var paused = false
    private var pausedAt = 0L
    private var zoom = 1f
    private var backId = "0"
    private lateinit var meter: AudioMeter

    // Gyro stabilization of the back camera
    @Volatile private var steady = false
    private val angle = DoubleArray(3)
    private var path: DoubleArray? = null
    private var lastGyro = 0L
    private val history = ArrayDeque<Pair<Long, DoubleArray>>()
    private var shiftX = 0f
    private var shiftY = 0f
    private var roll = 0f
    private var fu = 1.31f // focal length compared with the picture's width and height
    private var fv = 0.74f

    private val gyro = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (lastGyro != 0L) for (i in 0..2) angle[i] += e.values[i] * (e.timestamp - lastGyro) * 1e-9
            lastGyro = e.timestamp
            history.addLast(e.timestamp to angle.copyOf())
            if (history.size > 200) history.removeFirst()
        }
        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
    }

    private fun correct(frameTime: Long) {
        val time = frameTime + 15_000_000L
        val now = history.minByOrNull { Math.abs(it.first - time) }
            ?.takeIf { Math.abs(it.first - time) < 200_000_000L }?.second ?: angle.copyOf()
        val smooth = path ?: now.copyOf().also { path = it }
        val limits = doubleArrayOf(0.055 / (fv * zoom), 0.055 / (fu * zoom), 0.02)
        for (i in 0..2) {
            // Small shakes are smoothed strongly, real turns are followed quickly
            val gap = now[i] - smooth[i]
            smooth[i] += gap * (0.1 + Math.abs(gap) * 8).coerceAtMost(0.5)
            smooth[i] = smooth[i].coerceIn(now[i] - limits[i], now[i] + limits[i])
        }
        shiftX = ((now[1] - smooth[1]) * fu * zoom).toFloat()
        shiftY = (-(now[0] - smooth[0]) * fv * zoom).toFloat()
        roll = (-(now[2] - smooth[2])).toFloat()
    }

    private fun measureLens() {
        val info = getSystemService(CameraManager::class.java).getCameraCharacteristics(backId)
        val focal = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return
        val long = info.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: return
        fu = focal / (long * 9 / 16)
        fv = focal / long
    }
    private lateinit var pause: TextView
    private var timer = 0
    private var counting = false
    private var backSession: CameraCaptureSession? = null
    private var backRequest: CaptureRequest.Builder? = null
    private var program = 0
    // Kept for the app's lifetime because OpenGL reads it on every frame
    private val corners = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var recorder: MediaRecorder? = null
    private var file: ParcelFileDescriptor? = null
    private var uri: Uri? = null

    private val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (needed.all { checkSelfPermission(it) == 0 }) build()
        else requestPermissions(needed, 1)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        if (r.isNotEmpty() && r.all { it == 0 }) build()
        else toast("Allow camera and microphone, then reopen the app")
    }

    private fun toast(message: String) = runOnUiThread {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = 1000f
    }

    private fun button(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 24f
        setTextColor(-1)
        gravity = Gravity.CENTER
        background = rounded(0x66000000)
        setOnClickListener { action() }
    }

    class Shutter(context: Context) : View(context) {
        var recording = false
            set(value) { field = value; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val m = width / 2f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = m * 0.1f
            paint.color = -1
            c.drawCircle(m, m, m * 0.92f, paint)
            paint.style = Paint.Style.FILL
            paint.color = 0xFFE53935.toInt()
            val h = m * if (recording) 0.4f else 0.72f
            val r = if (recording) m * 0.12f else h
            c.drawRoundRect(m - h, m - h, m + h, m + h, r, r, paint)
        }
    }

    private fun showSize(wanted: Boolean) {
        val show = wanted && layout == 0 // size buttons belong to the window layout only
        window.decorView.removeCallbacks(hideSize)
        for (b in listOf(minus, plus)) {
            if (show) b.visibility = View.VISIBLE
            b.animate().alpha(if (show) 1f else 0f)
                .withEndAction { if (!show) b.visibility = View.INVISIBLE }
        }
        if (show) window.decorView.postDelayed(hideSize, 3000)
    }

    private fun thumbnail(video: Uri) {
        if (Build.VERSION.SDK_INT < 29) return
        try { gallery.setImageBitmap(contentResolver.loadThumbnail(video, Size(200, 200), null)) }
        catch (e: Exception) { gallery.setImageDrawable(null) }
    }

    private fun openGallery() {
        val last = getPreferences(MODE_PRIVATE).getString("last", null)
            ?: return toast("No video yet")
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(last), contentResolver.getType(Uri.parse(last)))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) { toast("Can't open the video") }
    }

    private fun build() {
        val prefs = getPreferences(MODE_PRIVATE)
        wx = prefs.getFloat("x", wx)
        wy = prefs.getFloat("y", wy)
        ws = prefs.getFloat("s", ws)

        val width = resources.displayMetrics.widthPixels
        val d = resources.displayMetrics.density
        val root = FrameLayout(this)
        root.setBackgroundColor(-16777216)
        val frame = FrameLayout(this)
        root.addView(frame, FrameLayout.LayoutParams(width, width * 16 / 9, Gravity.CENTER))
        screen = SurfaceView(this)
        screen.holder.setFixedSize(1080, 1920)
        frame.addView(screen)

        val size = (48 * d).toInt()
        minus = button("−") { resize(-0.05f) }
        plus = button("+") { resize(0.05f) }
        frame.addView(minus, FrameLayout.LayoutParams(size, size))
        frame.addView(plus, FrameLayout.LayoutParams(size, size))

        rec = Shutter(this)
        rec.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            countDown(timer)
        }
        val swap = CameraActivity.Icon(this, "flip").apply {
            background = rounded(0x66000000)
            setOnClickListener { swapped = !swapped }
        }
        gallery = ImageView(this).apply {
            background = rounded(0x66FFFFFF)
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            setOnClickListener { openGallery() }
        }
        prefs.getString("last", null)?.let { thumbnail(Uri.parse(it)) }
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER
        val side = (56 * d).toInt()
        val big = (80 * d).toInt()
        bar.addView(gallery, LinearLayout.LayoutParams(side, side))
        bar.addView(rec, LinearLayout.LayoutParams(big, big).apply { setMargins(side, 0, side, 0) })
        bar.addView(swap, LinearLayout.LayoutParams(side, side))
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = (32 * d).toInt() })
        val modes = modeStrip(this, "DUAL") { mode ->
            if (!rec.recording) {
                startActivity(Intent(this, CameraActivity::class.java).putExtra("mode", mode))
                finish()
            }
        }
        root.addView(modes, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = (120 * d).toInt() })
        clock = Chronometer(this)
        clock.setTextColor(-1)
        clock.textSize = 18f
        clock.background = rounded(0xFFE53935.toInt())
        clock.setPadding(32, 8, 32, 8)
        clock.visibility = View.GONE
        root.addView(clock, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = (40 * d).toInt() })
        val grid = object : View(this) {
            private val line = Paint().apply { color = 0x88FFFFFF.toInt(); strokeWidth = 2f }
            override fun onDraw(c: Canvas) {
                for (n in 1..2) {
                    c.drawLine(this.width * n / 3f, 0f, this.width * n / 3f, this.height.toFloat(), line)
                    c.drawLine(0f, this.height * n / 3f, this.width.toFloat(), this.height * n / 3f, line)
                }
            }
        }
        grid.visibility = View.GONE
        frame.addView(grid, 1)

        val sheet = LinearLayout(this)
        sheet.background = GradientDrawable().apply {
            setColor(0x99000000.toInt())
            cornerRadius = 24 * d
        }
        sheet.setPadding(16, 24, 16, 24)
        sheet.visibility = View.GONE
        val d2 = resources.displayMetrics.density
        meter = AudioMeter(this) { recorder }
        meter.visibility = if (getSharedPreferences("meter", MODE_PRIVATE).getBoolean("on", false)) View.VISIBLE else View.GONE
        root.addView(meter, FrameLayout.LayoutParams((10 * d2).toInt(), (200 * d2).toInt(),
            Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = (14 * d2).toInt() })
        sheet.orientation = LinearLayout.VERTICAL
        layout = prefs.getInt("layout", 0)
        circle = prefs.getBoolean("circle", false)
        mirror = prefs.getBoolean("mirror", true)
        val boxes = boxGrid(this)
        sheet.gravity = Gravity.CENTER_HORIZONTAL
        sheet.addView(boxes)
        fun tile(icon: String?, label: () -> String, action: () -> Unit) {
            val cell = LinearLayout(this)
            cell.orientation = LinearLayout.VERTICAL
            cell.gravity = Gravity.CENTER
            if (icon != null) cell.addView(CameraActivity.Icon(this, icon),
                LinearLayout.LayoutParams((48 * d).toInt(), (32 * d).toInt()))
            val text = TextView(this)
            text.setTextColor(-1)
            text.textSize = 12f
            text.gravity = Gravity.CENTER
            text.text = label()
            cell.addView(text)
            cell.setOnClickListener {
                action()
                text.text = label()
                prefs.edit().putInt("layout", layout).putBoolean("circle", circle)
                    .putBoolean("mirror", mirror).apply()
            }
            boxes.box(cell)
        }
        tile(null, { "Mic\n${Mic.name(this)}" }) { if (!rec.recording) Mic.next(this) }
        tile("flash", { if (torch) "On" else "Off" }) { torch = !torch; gl.post { applyTorch() } }
        tile("timer", { if (timer == 0) "Off" else "$timer s" }) { timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } }
        tile("grid", { if (grid.visibility == View.VISIBLE) "On" else "Off" }) {
            grid.visibility = if (grid.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        tile(null, { "Layout\n${listOf("Window", "Top/bottom", "Side by side")[layout]}" }) {
            layout = (layout + 1) % 3
            if (layout == 0) showSize(true) else showSize(false)
        }
        tile(null, { "Window\n${if (circle) "Circle" else "Rounded"}" }) { circle = !circle; move(wx, wy) }
        tile(null, { "Mirror\n${if (mirror) "On" else "Off"}" }) { mirror = !mirror }
        tile(null, { "Stabilize\n${if (steady) "On" else "Off"}" }) {
            steady = !steady
            gl.post { path = null } // start fresh from where the phone points now
        }
        tile(null, { "Audio meter\n${if (meter.visibility == View.VISIBLE) "On" else "Off"}" }) { toggleMeter() }

        val manager = getSystemService(CameraManager::class.java)
        val lenses = mutableListOf("0" to "1")
        for (n in 2..63) try {
            val info = manager.getCameraCharacteristics("$n")
            if (info.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
            val size = info.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)!!
            val equal = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)!![0] * 43.27f /
                Math.hypot(size.width.toDouble(), size.height.toDouble()).toFloat()
            val name = if (equal < 20) "0.6" else if (equal > 35) "Macro" else continue
            if (lenses.none { it.second == name }) lenses.add("$n" to name)
        } catch (e: Exception) {}
        val lensRow = LinearLayout(this)
        lensRow.gravity = Gravity.CENTER
        for ((number, name) in lenses.sortedBy { listOf("0.6", "1", "Macro").indexOf(it.second) })
            lensRow.addView(button(name) {
                if (!rec.recording && number != backId) {
                    backId = number
                    zoom = 1f
                    for (n in 0 until lensRow.childCount) (lensRow.getChildAt(n) as TextView).setTextColor(-1)
                    (lensRow.findViewWithTag<TextView>(number)).setTextColor(0xFFFFD54F.toInt())
                    restart()
                }
            }.apply { tag = number; textSize = 13f; setPadding(32, 16, 32, 16); if (number == "0") setTextColor(0xFFFFD54F.toInt()) })
        pause = button("❚❚") { togglePause() }
        pause.textSize = 18f
        pause.visibility = View.GONE
        root.addView(pause, FrameLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt(),
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (220 * d).toInt() })
        root.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            topMargin = (108 * d).toInt(); leftMargin = (12 * d).toInt(); rightMargin = (12 * d).toInt()
        })
        val pill = button("Settings  ▾") {
            sheet.visibility = if (sheet.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        pill.textSize = 13f
        pill.setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
        root.addView(pill, FrameLayout.LayoutParams(-2, (36 * d).toInt(), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = (36 * d).toInt() })
        clock.layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
            .apply { topMargin = (40 * d).toInt(); rightMargin = (16 * d).toInt() }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.hide(WindowInsets.Type.systemBars())

        var dragging = false
        var lastX = 0f
        var lastY = 0f
        var moved = false
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(g: ScaleGestureDetector): Boolean {
                zoom = (zoom * g.scaleFactor).coerceIn(1f, 10f)
                gl.post { applyTorch() }
                return true
            }
        })
        val marker = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke((2 * d).toInt(), 0xFFFFD54F.toInt()) }
            visibility = View.GONE
        }
        frame.addView(marker, FrameLayout.LayoutParams((64 * d).toInt(), (64 * d).toInt()))
        val hide = Runnable { marker.visibility = View.GONE }
        screen.setOnTouchListener { v, e ->
            pinch.onTouchEvent(e)
            val x = e.x / v.width
            val y = e.y / v.height
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sheet.visibility = View.GONE
                    moved = false
                    dragging = layout == 0 && x in wx..(wx + ws) && y in wy..(wy + windowH())
                    if (dragging) showSize(true)
                }
                MotionEvent.ACTION_POINTER_DOWN -> { moved = true; dragging = false }
                MotionEvent.ACTION_MOVE -> {
                    if (Math.abs(x - lastX) + Math.abs(y - lastY) > 0.01f) moved = true
                    if (dragging) { move(wx + x - lastX, wy + y - lastY); showSize(true) }
                }
                MotionEvent.ACTION_UP -> if (!moved && !dragging && layout == 0 && !swapped) {
                    marker.x = e.x - 32 * d
                    marker.y = e.y - 32 * d
                    marker.visibility = View.VISIBLE
                    marker.removeCallbacks(hide)
                    marker.postDelayed(hide, 1500)
                    gl.post { focus(x, y) }
                }
            }
            lastX = x
            lastY = y
            true
        }
        frame.post { move(wx, wy); showSize(true) }

        screen.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {
                thread = HandlerThread("gl").apply { start() }
                gl = Handler(thread.looper)
                gl.post { startGl(h.surface) }
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) {
                val done = CountDownLatch(1)
                gl.post { stopGl(); done.countDown() }
                done.await()
                thread.quitSafely()
            }
        })
    }

    private fun countDown(seconds: Int) {
        if (counting && seconds == timer) return
        if (seconds > 0 && !rec.recording) {
            counting = true
            Toast.makeText(this, "$seconds", Toast.LENGTH_SHORT).show()
            window.decorView.postDelayed({ counting = false; countDown(seconds - 1) }, 1000)
            return
        }
        counting = false
        if (running) gl.post { if (recorder == null) startRecording() else stopRecording() }
    }

    private fun applyTorch() {
        val request = backRequest ?: return
        if (Build.VERSION.SDK_INT >= 30) request.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        request.set(CaptureRequest.FLASH_MODE,
            if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        try { backSession?.setRepeatingRequest(request.build(), null, gl) }
        catch (e: Exception) { toast("Flash: ${e.message}") }
    }

    private fun resize(step: Float) {
        ws = (ws + step).coerceIn(0.2f, 0.5f)
        move(wx, wy)
        showSize(true)
    }

    private fun move(x: Float, y: Float) {
        wx = x.coerceIn(0f, 1f - ws)
        wy = y.coerceIn(0f, 1f - windowH())
        val w = screen.width
        val h = screen.height
        val size = minus.layoutParams.width
        // Buttons sit below the window, or above it near the bottom
        val below = (wy + windowH()) * h
        val top = if (below + size < h * 0.85f) below else wy * h - size
        val left = ((wx + ws / 2) * w - size).coerceIn(0f, w - 2f * size)
        minus.translationX = left
        plus.translationX = left + size
        minus.translationY = top
        plus.translationY = top
        getPreferences(MODE_PRIVATE).edit().putFloat("x", wx).putFloat("y", wy).putFloat("s", ws).apply()
    }

    private fun window(surface: Surface) =
        EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)

    private fun startGl(surface: Surface) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
        val configs = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142, 1, EGL14.EGL_NONE), 0, configs, 0, 1, IntArray(1), 0)
        config = configs[0]
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        screenEgl = window(surface)
        EGL14.eglMakeCurrent(display, screenEgl, screenEgl, context)

        fun shader(type: Int, code: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, code)
            GLES20.glCompileShader(it)
        }
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER,
            "attribute vec4 p; uniform mat4 m; uniform vec2 cr; uniform vec3 st; uniform float k; varying vec2 t; varying vec2 q;" +
            "void main(){ gl_Position = p; q = p.xy * 0.5 + 0.5; vec2 v = p.xy * 0.5 * cr * k * vec2(9.0, 16.0); v = vec2(v.x * cos(st.z) - v.y * sin(st.z), v.x * sin(st.z) + v.y * cos(st.z)) / vec2(9.0, 16.0); t = (m * vec4(v + 0.5 + st.xy, 0.0, 1.0)).xy; }"))
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER,
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; uniform samplerExternalOES s; varying vec2 t; varying vec2 q;" +
            "uniform vec2 sz; uniform float r;" +
            "void main(){ vec2 d = abs(q * sz - sz * 0.5) - (sz * 0.5 - r);" +
            "float e = length(max(d, 0.0)) - r;" +
            "if (r > 0.0 && e > 0.0) discard;" +
            "gl_FragColor = (r > 0.0 && e > -4.0) ? vec4(1.0) : texture2D(s, t); }"))
        GLES20.glLinkProgram(program)
        GLES20.glUseProgram(program)

        corners.position(0)
        corners.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        corners.position(0)
        val p = GLES20.glGetAttribLocation(program, "p")
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, corners)

        GLES20.glGenTextures(2, textures, 0)
        for (i in 0..1) {
            val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
            GLES20.glBindTexture(target, textures[i])
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            streams[i] = SurfaceTexture(textures[i]).apply {
                setDefaultBufferSize(1920, 1080)
                setOnFrameAvailableListener({ frame(i) }, gl)
            }
        }
        running = true
        val sensors = getSystemService(SensorManager::class.java)
        sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sensors.registerListener(gyro, it, 5000, gl) }
        measureLens()
        openCamera(0)
        gl.postDelayed({ openCamera(1) }, 1000)
    }

    private fun openCamera(i: Int) {
        if (!running) return
        try {
            val target = Surface(streams[i])
            getSystemService(CameraManager::class.java).openCamera(if (i == 0) backId else "1", object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!running) return camera.close()
                    cameras.add(camera)
                    try {
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                        request.addTarget(target)
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(listOf(target), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                try {
                                    s.setRepeatingRequest(request.build(), null, gl)
                                    if (i == 0) {
                                        backSession = s
                                        backRequest = request
                                        applyTorch()
                                    }
                                } catch (e: Exception) { toast("Camera $i: ${e.message}") }
                            }
                            override fun onConfigureFailed(s: CameraCaptureSession) { toast("Camera $i setup failed") }
                        }, gl)
                    } catch (e: Exception) { toast("Camera $i: ${e.message}") }
                }
                override fun onDisconnected(camera: CameraDevice) = camera.close()
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    toast("Camera $i error $error")
                    if (i == 0 && backId != "0") { backId = "0"; restart() }
                }
            }, gl)
        } catch (e: SecurityException) { toast("No camera permission")
        } catch (e: Exception) { toast("Camera $i: ${e.message}") }
    }

    private fun frame(i: Int) {
        if (!running) return
        streams[i]?.updateTexImage()
        streams[i]?.getTransformMatrix(matrices[i])
        if (i != 0) return
        if (steady) correct(streams[0]!!.timestamp)
        draw(screenEgl)
        if (videoEgl != EGL14.EGL_NO_SURFACE) {
            if (!paused) draw(videoEgl)
        }
    }

    private fun toggleMeter() {
        val on = meter.visibility != View.VISIBLE
        meter.visibility = if (on) View.VISIBLE else View.GONE
        getSharedPreferences("meter", MODE_PRIVATE).edit().putBoolean("on", on).apply()
    }

    private fun windowH() = if (circle) ws * 9 / 16 else ws

    private fun draw(target: EGLSurface) {
        EGL14.eglMakeCurrent(display, target, target, context)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val a = if (swapped) 1 else 0
        when (layout) {
            1 -> {
                quad(a, 0, 960, 1080, 960, 0f)
                quad(1 - a, 0, 0, 1080, 960, 0f)
            }
            2 -> {
                quad(a, 0, 0, 540, 1920, 0f)
                quad(1 - a, 540, 0, 540, 1920, 0f)
            }
            else -> {
                quad(a, 0, 0, 1080, 1920, 0f)
                val w = (ws * 1080).toInt()
                val h = (windowH() * 1920).toInt()
                quad(1 - a, (wx * 1080).toInt(), ((1 - wy) * 1920).toInt() - h, w, h,
                    if (circle) w / 2f else 36f)
            }
        }
        if (target == videoEgl) EGLExt.eglPresentationTimeANDROID(display, target, System.nanoTime())
        EGL14.eglSwapBuffers(display, target)
    }

    // Fill the area without stretching; camera 1 is the front one
    private fun quad(i: Int, x: Int, y: Int, w: Int, h: Int, radius: Float) {
        GLES20.glViewport(x, y, w, h)
        val shape = w.toFloat() / h / (9f / 16f)
        var cropX = if (shape > 1) 1f else shape
        val cropY = if (shape > 1) 1f / shape else 1f
        if (i == 1 && !mirror) cropX = -cropX
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "cr"), cropX, cropY)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "sz"), w.toFloat(), h.toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "r"), radius)
        // Only the back camera is stabilized: crop in a little and move against the shake
        val on = steady && i == 0
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "k"), if (on) 0.86f else 1f)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "st"),
            if (on) shiftX.coerceIn(-0.055f, 0.055f) else 0f,
            if (on) shiftY.coerceIn(-0.055f, 0.055f) else 0f,
            if (on) roll.coerceIn(-0.02f, 0.02f) else 0f)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[i])
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "m"), 1, false, matrices[i], 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    // Restart both cameras, used when the back lens changes
    private fun restart() = gl.post {
        backSession = null
        backRequest = null
        cameras.forEach { it.close() }
        cameras.clear()
        measureLens()
        gl.postDelayed({ openCamera(0) }, 300)
        gl.postDelayed({ openCamera(1) }, 1300)
    }

    private fun focus(x: Float, y: Float) {
        val request = backRequest ?: return
        val full = getSystemService(CameraManager::class.java).getCameraCharacteristics(backId)
            .get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val w = full.width()
        val h = minOf(full.height(), w * 9 / 16)
        val box = w / 10
        val left = (y * w - box / 2).toInt().coerceIn(0, w - box)
        val top = ((full.height() - h) / 2 + (1 - x) * h - box / 2).toInt().coerceIn(0, full.height() - box)
        val area = arrayOf(android.hardware.camera2.params.MeteringRectangle(left, top, box, box, 999))
        try {
            request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            request.set(CaptureRequest.CONTROL_AF_REGIONS, area)
            request.set(CaptureRequest.CONTROL_AE_REGIONS, area)
            backSession?.setRepeatingRequest(request.build(), null, gl)
            request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            backSession?.capture(request.build(), null, gl)
            request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
        } catch (e: Exception) { toast("Focus: ${e.message}") }
    }

    private fun togglePause() = gl.post {
        val r = recorder ?: return@post
        paused = !paused
        if (paused) r.pause() else r.resume()
        val stopped = paused
        runOnUiThread {
            pause.text = if (stopped) "▶" else "❚❚"
            if (stopped) {
                pausedAt = SystemClock.elapsedRealtime()
                clock.stop()
            } else {
                clock.base += SystemClock.elapsedRealtime() - pausedAt
                clock.start()
            }
        }
    }

    private fun startRecording() {
        if (!running) return
        try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "dual_${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/DualCam")
            }
            uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            file = contentResolver.openFileDescriptor(uri!!, "rw")
            @Suppress("DEPRECATION")
            val r = MediaRecorder()
            recorder = r
            r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setOutputFile(file!!.fileDescriptor)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setVideoSize(1080, 1920)
            r.setVideoFrameRate(30)
            r.setVideoEncodingBitRate(14_000_000)
            r.setAudioSamplingRate(48000)
            r.setAudioEncodingBitRate(128_000)
            r.prepare()
            Mic.use(this, r)
            videoEgl = window(r.surface)
            r.start()
            runOnUiThread {
                rec.recording = true
                pause.text = "❚❚"
                pause.visibility = View.VISIBLE
                clock.visibility = View.VISIBLE
                clock.base = SystemClock.elapsedRealtime()
                clock.start()
            }
        } catch (e: Exception) {
            toast("Recording failed: ${e.message}")
            stopRecording()
        }
    }

    private fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        paused = false
        if (videoEgl != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, screenEgl, screenEgl, context)
            EGL14.eglDestroySurface(display, videoEgl)
            videoEgl = EGL14.EGL_NO_SURFACE
        }
        try {
            r.stop()
            toast("Saved to Movies/DualCam")
            uri?.let {
                getPreferences(MODE_PRIVATE).edit().putString("last", it.toString()).apply()
                runOnUiThread { thumbnail(it) }
            }
        } catch (e: Exception) {
            uri?.let { contentResolver.delete(it, null, null) }
        }
        r.release()
        Mic.release(this)
        file?.close()
        runOnUiThread {
            rec.recording = false
            pause.visibility = View.GONE
            clock.stop()
            clock.visibility = View.GONE
        }
    }

    private fun stopGl() {
        stopRecording()
        running = false
        getSystemService(SensorManager::class.java).unregisterListener(gyro)
        lastGyro = 0L
        cameras.forEach { it.close() }
        cameras.clear()
        backSession = null
        backRequest = null
        streams.forEach { it?.release() }
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, screenEgl)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
    }
}
