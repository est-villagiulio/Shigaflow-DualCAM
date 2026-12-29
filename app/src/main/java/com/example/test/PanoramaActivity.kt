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

class PanoramaActivity : Activity() {
    private val w = 1920 // camera frames arrive sideways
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
    private val names = listOf("Left to right", "Right to left", "Top to bottom", "Bottom to top")
    private var direction = 0

    // Used only on the worker thread
    private var collecting = false
    private var canvasImage: Bitmap? = null
    private var reference: IntArray? = null // small grey copy of the last pasted frame
    private var px = 0 // where that frame sits on the panorama
    private var py = 0
    private var low = 0 // the part of the other axis that every frame covers
    private var high = 0

    private val across get() = direction < 2

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val width = resources.displayMetrics.widthPixels
        val d = resources.displayMetrics.density
        fun dp(n: Int) = (n * d).toInt()
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        view = TextureView(this)
        root.addView(view, FrameLayout.LayoutParams(width, width * 16 / 9, Gravity.CENTER))
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            text = "Tap the shutter, then turn slowly"
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(40) })
        val way = TextView(this).apply {
            text = names[direction]
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply { setColor(0x66000000); cornerRadius = 1000f }
            setOnClickListener {
                if (!shutter.recording) {
                    direction = (direction + 1) % 4
                    text = names[direction]
                }
            }
        }
        shutter = MainActivity.Shutter(this)
        shutter.setOnClickListener { if (shutter.recording) stop() else start() }
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.gravity = Gravity.CENTER
        column.addView(way, LinearLayout.LayoutParams(-2, -2))
        column.addView(shutter, LinearLayout.LayoutParams(dp(80), dp(80)).apply { topMargin = dp(16) })
        root.addView(column, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(32) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        worker = HandlerThread("panorama").apply { start() }
        work = Handler(worker.looper)
        view.postDelayed({ open() }, 700)
    }

    override fun onPause() {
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
        canvasImage = null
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

    private fun lock(on: Boolean) {
        val r = request ?: return
        r.set(CaptureRequest.CONTROL_AE_LOCK, on)
        r.set(CaptureRequest.CONTROL_AWB_LOCK, on)
        try { session?.setRepeatingRequest(r.build(), null, null) } catch (e: Exception) {}
    }

    private fun start() {
        if (session == null) return
        shutter.recording = true
        status.text = "Turn slowly. Tap again to finish"
        lock(true) // same exposure and colour across the whole picture
        work.post {
            reference = null
            collecting = true
        }
    }

    private fun stop() {
        status.text = "Saving..."
        work.post { finishShot() }
    }

    // Upright grey copy, 8 times smaller: 135 x 240
    private fun small(y: ByteArray, row: Int) = IntArray(135 * 240) {
        val x = it % 135 * 8
        val line = it / 135 * 8
        y[(h - 1 - x) * row + line].toInt() and 255
    }

    private fun add(image: Image) {
        val plane = image.planes[0]
        val luma = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
        plane.buffer.rewind()
        val now = small(luma, plane.rowStride)
        val before = reference
        if (before == null) {
            val length = 6 * if (across) h else w
            val out = if (across) Bitmap.createBitmap(length, w + 300, Bitmap.Config.ARGB_8888)
                      else Bitmap.createBitmap(h + 300, length, Bitmap.Config.ARGB_8888)
            canvasImage = out
            px = if (!across) 150 else if (direction == 1) length - h else 0
            py = if (across) 150 else if (direction == 3) length - w else 0
            low = 150
            high = 150 + if (across) w else h
            Canvas(out).drawBitmap(picture(image), px.toFloat(), py.toFloat(), null)
            reference = now
            return
        }
        // Find how far the view has moved since the last pasted frame
        val sign = if (direction % 2 == 0) 1 else -1
        var best = Int.MAX_VALUE
        var moved = 0
        var drift = 0
        for (m in 0..(if (across) 60 else 108)) for (s in -6..6) {
            val dx = if (across) sign * m else s
            val dy = if (across) s else sign * m
            var total = 0
            var used = 0
            for (y in maxOf(0, -dy) until minOf(240, 240 - dy) step 3)
                for (x in maxOf(0, -dx) until minOf(135, 135 - dx) step 3) {
                    total += Math.abs(now[y * 135 + x] - before[(y + dy) * 135 + x + dx])
                    used++
                }
            val error = total * 100 / used
            if (error < best) {
                best = error
                moved = m
                drift = s
            }
        }
        if (best > 2500) {
            runOnUiThread { status.text = "Lost track: turn back a little, slower" }
            return
        }
        if (moved < (if (across) 16 else 28)) return

        val nx = px + 8 * (if (across) sign * moved else drift)
        val ny = py + 8 * (if (across) drift else sign * moved)
        val out = canvasImage ?: return
        val frame = picture(image)
        val fits = if (across) nx >= 0 && nx + h <= out.width else ny >= 0 && ny + w <= out.height
        if (!fits) {
            collecting = false
            runOnUiThread { stop() }
            return
        }
        // Paste only the leading half, so the middle of each frame is what stays
        val part = when (direction) {
            0 -> Rect(h / 2, 0, h, w)
            1 -> Rect(0, 0, h / 2, w)
            2 -> Rect(0, w / 2, h, w)
            else -> Rect(0, 0, h, w / 2)
        }
        val place = Rect(part).apply { offset(nx, ny) }
        Canvas(out).drawBitmap(frame, part, place, null)
        px = nx
        py = ny
        val edge = if (across) ny else nx
        low = maxOf(low, edge)
        high = minOf(high, edge + (if (across) w else h))
        reference = now
        runOnUiThread { status.text = "Good, keep going. Tap to finish" }
    }

    // The full frame as an upright picture
    private fun picture(image: Image): Bitmap {
        val p = image.planes
        val data = p.map { plane ->
            plane.buffer.rewind()
            ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
        }
        val nv21 = ByteArray(w * h * 3 / 2)
        for (j in 0 until h) System.arraycopy(data[0], j * p[0].rowStride, nv21, j * w, w)
        for (j in 0 until h / 2) for (i in 0 until w / 2) {
            val at = w * h + j * w + 2 * i
            nv21[at] = data[2][j * p[2].rowStride + i * p[2].pixelStride]
            nv21[at + 1] = data[1][j * p[1].rowStride + i * p[1].pixelStride]
        }
        val jpeg = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 95, jpeg)
        val raw = BitmapFactory.decodeByteArray(jpeg.toByteArray(), 0, jpeg.size())
        return Bitmap.createBitmap(raw, 0, 0, w, h, Matrix().apply { postRotate(90f) }, true)
    }

    private fun finishShot() {
        collecting = false
        val out = canvasImage
        val message = try {
            check(out != null && reference != null) { "nothing captured" }
            val crop = when (direction) {
                0 -> Rect(0, low, px + h, high)
                1 -> Rect(px, low, out.width, high)
                2 -> Rect(low, 0, high, py + w)
                else -> Rect(low, py, high, out.height)
            }
            save(Bitmap.createBitmap(out, crop.left, crop.top, crop.width(), crop.height()))
            "Panorama saved"
        } catch (e: Throwable) { "Failed: ${e.message}" }
        canvasImage = null
        reference = null
        runOnUiThread { status.text = message; shutter.recording = false; lock(false) }
    }

    private fun save(picture: Bitmap) {
        val jpeg = ByteArrayOutputStream()
        picture.compress(Bitmap.CompressFormat.JPEG, 95, jpeg)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "pano_${System.currentTimeMillis()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/DualCam")
        }
        val target = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        contentResolver.openOutputStream(target)!!.use { it.write(Watermark.stamp(this, jpeg.toByteArray())) }
        getSharedPreferences("MainActivity", MODE_PRIVATE).edit().putString("last", target.toString()).apply()
    }
}
