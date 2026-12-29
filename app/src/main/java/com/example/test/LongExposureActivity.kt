package com.example.test

import android.app.Activity
import android.content.ContentValues
import android.content.pm.ActivityInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.*
import android.media.Image
import android.media.ImageReader
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.widget.*
import java.io.ByteArrayOutputStream

class LongExposureActivity : Activity() {
    private val w = 1920
    private val h = 1080
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var view: TextureView
    private lateinit var status: TextView
    private lateinit var shutter: MainActivity.Shutter
    private lateinit var worker: HandlerThread
    private lateinit var work: Handler
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var request: CaptureRequest.Builder? = null
    private var reader: ImageReader? = null
    private var seconds = 5
    private var trails = false
    private var busy = false
    private var night = false
    private var degrees = 0
    private lateinit var tilt: OrientationEventListener

    // Used only on the worker thread
    private var collecting = false
    private var count = 0
    private var sumY = IntArray(0)
    private var sumU = IntArray(0)
    private var sumV = IntArray(0)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        night = intent.getBooleanExtra("night", false)
        if (night) seconds = 3
        val width = resources.displayMetrics.widthPixels
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        view = TextureView(this)
        root.addView(view, FrameLayout.LayoutParams(width, width * 16 / 9, Gravity.CENTER))
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            text = "Rest the phone on something steady"
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = 120 })
        val d = resources.displayMetrics.density
        fun px(dp: Int) = (dp * d).toInt()
        // Round see-through pill, matching the other camera screens
        fun chip(label: String, action: (TextView) -> Unit) = TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0x66000000)
                setStroke(px(1), 0x66FFFFFF)
                cornerRadius = 1000f
            }
            setOnClickListener { if (!busy) action(this) }
        }
        val time = chip("$seconds s") {
            seconds = when (seconds) { 2 -> 5; 5 -> 10; 10 -> 30; else -> 2 }
            it.text = "$seconds s"
        }
        val style = chip("Smooth") {
            trails = !trails
            it.text = if (trails) "Trails" else "Smooth"
            it.setTextColor(if (trails) 0xFFFFD54F.toInt() else Color.WHITE)
        }
        shutter = MainActivity.Shutter(this)
        shutter.setOnClickListener {
            if (!busy) {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                start()
            }
        }
        val row = LinearLayout(this)
        row.gravity = Gravity.CENTER
        row.addView(shutter, LinearLayout.LayoutParams(px(80), px(80)).apply { setMargins(px(32), 0, px(32), 0) })
        root.addView(row, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = px(40) })
        if (night) {
            time.visibility = View.INVISIBLE
            style.visibility = View.INVISIBLE
            status.text = "Night: hold very still and tap"
        }
        val boxes = boxGrid(this)
        boxes.box(time)
        boxes.box(style)
        boxes.visibility = View.GONE
        boxes.setPadding(px(10), px(8), px(10), px(8))
        boxes.background = GradientDrawable().apply { setColor(0x99000000.toInt()); cornerRadius = px(24).toFloat() }
        root.addView(boxes, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = px(172) })
        val pill = chip("Settings  ▾") {
            boxes.visibility = if (boxes.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        root.addView(pill, FrameLayout.LayoutParams(px(130), px(36), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = px(100) })
        if (night) pill.visibility = View.GONE
        setContentView(root)
        tilt = object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o != ORIENTATION_UNKNOWN) degrees = (o + 45) / 90 * 90 % 360
            }
        }
    }

    override fun onResume() {
        super.onResume()
        tilt.enable()
        Watermark.locate(this)
        worker = HandlerThread("exposure").apply { start() }
        work = Handler(worker.looper)
        // Wait for the other camera screen to let go of the camera
        ui.postDelayed({ open() }, 700)
    }

    override fun onPause() {
        tilt.disable()
        ui.removeCallbacksAndMessages(null)
        work.removeCallbacksAndMessages(null)
        camera?.close()
        camera = null
        session = null
        worker.quitSafely()
        worker.join()
        reader?.close()
        reader = null
        collecting = false
        busy = false
        shutter.recording = false
        super.onPause()
    }

    private fun open() {
        val texture = view.surfaceTexture
        if (isFinishing || !worker.isAlive) return
        if (texture == null) { ui.postDelayed({ open() }, 300); return }
        try {
            getSystemService(CameraManager::class.java).openCamera("0", object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) {
                    if (!worker.isAlive) return c.close()
                    camera = c
                    texture.setDefaultBufferSize(w, h)
                    val screen = Surface(texture)
                    val frames = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 3)
                    reader = frames
                    frames.setOnImageAvailableListener({
                        it.acquireLatestImage()?.let { image ->
                            if (collecting) add(image)
                            image.close()
                        }
                    }, work)
                    @Suppress("DEPRECATION")
                    c.createCaptureSession(listOf(screen, frames.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            if (camera != c) return
                            session = s
                            val r = c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                            r.addTarget(screen)
                            r.addTarget(frames.surface)
                            if (night) r.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, android.util.Range(14, 30))
                            request = r
                            s.setRepeatingRequest(r.build(), null, null)
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) { status.text = "Camera setup failed" }
                    }, null)
                }
                override fun onDisconnected(c: CameraDevice) { c.close() }
                override fun onError(c: CameraDevice, error: Int) { c.close(); status.text = "Camera error $error" }
            }, null)
        } catch (e: Exception) { status.text = "${e.message}" }
    }

    // Keep brightness fixed while the frames are collected
    private fun lock(on: Boolean) {
        val r = request ?: return
        r.set(CaptureRequest.CONTROL_AE_LOCK, on)
        try { session?.setRepeatingRequest(r.build(), null, null) } catch (e: Exception) {}
    }

    private fun start() {
        if (session == null) return
        busy = true
        shutter.recording = true
        status.text = "Hold still..."
        lock(true)
        ui.postDelayed({
            status.text = "Exposing for $seconds s"
            work.post {
                sumY = IntArray(w * h)
                sumU = IntArray(w * h / 4)
                sumV = IntArray(w * h / 4)
                count = 0
                collecting = true
            }
            ui.postDelayed({
                status.text = "Saving..."
                lock(false)
                work.post { finishShot() }
            }, seconds * 1000L)
        }, 1500)
    }

    // Trails keeps the brightest value of each pixel, smooth adds up for an average
    private fun add(image: Image) {
        val planes = image.planes
        val data = planes.map { p -> ByteArray(p.buffer.remaining()).also { p.buffer.get(it) } }
        val yRow = planes[0].rowStride
        for (j in 0 until h / 2) for (i in 0 until w / 2) {
            val c = j * (w / 2) + i
            val u = data[1][j * planes[1].rowStride + i * planes[1].pixelStride].toInt() and 255
            val v = data[2][j * planes[2].rowStride + i * planes[2].pixelStride].toInt() and 255
            if (!trails) {
                sumU[c] += u
                sumV[c] += v
            } else if ((data[0][2 * j * yRow + 2 * i].toInt() and 255) >= sumY[2 * j * w + 2 * i]) {
                sumU[c] = u
                sumV[c] = v
            }
        }
        for (j in 0 until h) for (i in 0 until w) {
            val value = data[0][j * yRow + i].toInt() and 255
            val k = j * w + i
            if (!trails) sumY[k] += value else if (value > sumY[k]) sumY[k] = value
        }
        count++
    }

    private fun finishShot() {
        collecting = false
        val message = try {
            check(count > 0) { "no frames arrived" }
            val divide = if (trails) 1 else count
            val nv21 = ByteArray(w * h * 3 / 2)
            // Night lifts the shadows, which averaging has made less noisy
            val curve = IntArray(256) { (255 * Math.pow(it / 255.0, if (night) 0.7 else 1.0) + 0.5).toInt() }
            for (k in 0 until w * h) nv21[k] = curve[sumY[k] / divide].toByte()
            for (c in 0 until w * h / 4) {
                nv21[w * h + 2 * c] = (sumV[c] / divide).toByte()
                nv21[w * h + 2 * c + 1] = (sumU[c] / divide).toByte()
            }
            save(nv21)
            "Saved ($count frames)"
        } catch (e: Throwable) { "Failed: ${e.message}" }
        runOnUiThread { status.text = message; busy = false; shutter.recording = false }
    }

    private fun save(nv21: ByteArray) {
        val first = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 98, first)
        val raw = BitmapFactory.decodeByteArray(first.toByteArray(), 0, first.size())
        val sensor = getSystemService(CameraManager::class.java).getCameraCharacteristics("0")
            .get(CameraCharacteristics.SENSOR_ORIENTATION)!!
        val turn = Matrix().apply { postRotate(((sensor + degrees) % 360).toFloat()) }
        val upright = Bitmap.createBitmap(raw, 0, 0, w, h, turn, true)
        val jpeg = ByteArrayOutputStream()
        upright.compress(Bitmap.CompressFormat.JPEG, 95, jpeg)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${if (night) "night" else "long"}_${System.currentTimeMillis()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/DualCam")
        }
        val target = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        contentResolver.openOutputStream(target)!!.use { it.write(Watermark.stamp(this, jpeg.toByteArray())) }
        getSharedPreferences("MainActivity", MODE_PRIVATE).edit().putString("last", target.toString()).apply()
    }
}
