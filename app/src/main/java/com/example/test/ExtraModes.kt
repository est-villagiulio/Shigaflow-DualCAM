package com.example.test

import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.ActivityInfo
import android.graphics.*
import android.hardware.camera2.*
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.widget.*
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

// Preview plus one extra stream, shared by the two screens below
abstract class SimpleCamera : Activity() {
    protected val ui = Handler(Looper.getMainLooper())
    protected val manager by lazy { getSystemService(CameraManager::class.java) }
    protected lateinit var view: TextureView
    protected lateinit var status: TextView
    protected lateinit var root: FrameLayout
    protected var camera: CameraDevice? = null
    protected var session: CameraCaptureSession? = null
    protected var reader: ImageReader? = null
    protected var cameraId = "0"
    private var active = false
    protected var sessionMode = 0 // 0 is Android's normal mode

    // Called when the camera turns down a setup
    open fun refused(why: String) { status.text = why }

    protected fun reopen() {
        camera?.close()
        camera = null
        session = null
        reader?.close()
        reader = null
        ui.postDelayed({ open() }, 500)
    }

    abstract fun makeReader(): ImageReader
    abstract val streamToPreview: Boolean // true when the reader needs every frame

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val width = resources.displayMetrics.widthPixels
        root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        view = TextureView(this)
        root.addView(view, FrameLayout.LayoutParams(width, width * 16 / 9, Gravity.CENTER))
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            setPadding(32, 120, 32, 0)
        }
        root.addView(status)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        active = true
        ui.postDelayed({ open() }, 700)
    }

    override fun onPause() {
        active = false
        ui.removeCallbacksAndMessages(null)
        camera?.close()
        camera = null
        session = null
        reader?.close()
        reader = null
        super.onPause()
    }

    private fun open() {
        val texture = view.surfaceTexture
        if (!active) return
        if (texture == null) { ui.postDelayed({ open() }, 300); return }
        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) {
                    if (!active) return c.close()
                    camera = c
                    try {
                        texture.setDefaultBufferSize(1920, 1440)
                        if (streamToPreview) texture.setDefaultBufferSize(1280, 720)
                        val screen = Surface(texture)
                        val extra = makeReader()
                        reader = extra
                        val callback = object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                if (camera != c) return
                                session = s
                                val r = c.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                r.addTarget(screen)
                                if (streamToPreview) r.addTarget(extra.surface)
                                s.setRepeatingRequest(r.build(), null, ui)
                            }
                            override fun onConfigureFailed(s: CameraCaptureSession) { refused("This setup was refused") }
                        }
                        val outputs = listOf(screen, extra.surface)
                        if (sessionMode != 0 && Build.VERSION.SDK_INT >= 28) {
                            c.createCaptureSession(SessionConfiguration(sessionMode,
                                outputs.map { OutputConfiguration(it) }, { ui.post(it) }, callback))
                        } else {
                            @Suppress("DEPRECATION")
                            c.createCaptureSession(outputs, callback, ui)
                        }
                    } catch (e: Exception) { refused("${e.message}") }
                }
                override fun onDisconnected(c: CameraDevice) { c.close() }
                override fun onError(c: CameraDevice, error: Int) { c.close(); refused("Camera error $error") }
            }, ui)
        } catch (e: Exception) { status.text = "${e.message}" }
    }
}

class QrActivity : SimpleCamera() {
    override val streamToPreview = true
    private val decoder = MultiFormatReader()
    private var found = false

    override fun onResume() {
        super.onResume()
        found = false
        status.text = "Point at a QR code or barcode"
    }

    override fun makeReader() = ImageReader.newInstance(1280, 720, ImageFormat.YUV_420_888, 2).apply {
        setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            val plane = image.planes[0]
            val data = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
            val stride = plane.rowStride
            image.close()
            if (!found) try {
                val light = PlanarYUVLuminanceSource(data, stride, 720, 0, 0, 1280, 720, false)
                show(decoder.decodeWithState(BinaryBitmap(HybridBinarizer(light))).text)
            } catch (e: Exception) {} // nothing readable in this frame
        }, ui)
    }

    private fun show(text: String) {
        found = true
        val box = AlertDialog.Builder(this).setTitle("Found").setMessage(text)
            .setPositiveButton("Copy") { _, _ ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("code", text))
            }
            .setOnDismissListener { found = false }
        // Only web links get an Open button, after the address has been shown
        if (text.startsWith("http://") || text.startsWith("https://"))
            box.setNegativeButton("Open") { _, _ ->
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(text))) }
                catch (e: Exception) { status.text = "No app can open this" }
            }
        box.show()
    }
}

class HiResActivity : SimpleCamera() {
    override val streamToPreview = false
    private var size = android.util.Size(4000, 3000)
    private var maximum = false

    private var attempt = 0

    // 0: what the stock camera does, 1: same size in normal mode, 2: the largest listed size
    private fun choose() {
        cameraId = "0"
        sessionMode = if (attempt == 0) 0x80F5 else 0
        maximum = false
        size = android.util.Size(8000, 6000)
        if (attempt >= 2) {
            val map = manager.getCameraCharacteristics("0")
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            size = map.getOutputSizes(ImageFormat.JPEG).maxByOrNull { it.width.toLong() * it.height }!!
        }
    }

    private fun describe() = "${size.width} x ${size.height}" + when (attempt) {
        0 -> " (stock camera mode)"
        1 -> " (normal mode)"
        else -> "\n48 MP was refused, using the largest listed size"
    }

    override fun refused(why: String) {
        if (attempt >= 2) { status.text = why; return }
        Toast.makeText(this, why, Toast.LENGTH_SHORT).show()
        attempt++
        choose()
        status.text = describe()
        reopen()
    }

    @android.annotation.SuppressLint("WrongConstant")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        choose()
        status.text = describe()
        val shutter = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE); cornerRadius = 1000f
            }
            setOnClickListener { snap() }
        }
        val width = resources.displayMetrics.widthPixels
        view.layoutParams = FrameLayout.LayoutParams(width, width * 4 / 3, Gravity.CENTER) // 4:3 preview
        val d = resources.displayMetrics.density
        root.addView(shutter, FrameLayout.LayoutParams((76 * d).toInt(), (76 * d).toInt(),
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (40 * d).toInt() })
    }

    override fun makeReader() = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 1).apply {
        setOnImageAvailableListener({ source ->
            val image = source.acquireNextImage() ?: return@setOnImageAvailableListener
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
            image.close()
            try {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "hires_${System.currentTimeMillis()}.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/DualCam")
                }
                val target = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
                contentResolver.openOutputStream(target)!!.use { it.write(bytes) }
                // Report what really arrived, not what was asked for
                val real = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, real)
                val result = "Saved ${real.outWidth} x ${real.outHeight}"
                status.text = result
                if (real.outWidth.toLong() * real.outHeight < size.width.toLong() * size.height * 9 / 10 && attempt < 2)
                    refused("$result only. Trying the next method, tap the shutter again")
            } catch (e: Exception) { status.text = "Save failed: ${e.message}" }
        }, ui)
    }

    private fun snap() {
        val c = camera ?: return
        val target = reader?.surface ?: return
        try {
            val r = c.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            r.addTarget(target)
            r.set(CaptureRequest.JPEG_ORIENTATION,
                manager.getCameraCharacteristics(cameraId).get(CameraCharacteristics.SENSOR_ORIENTATION))
            if (maximum && Build.VERSION.SDK_INT >= 31) r.set(CaptureRequest.SENSOR_PIXEL_MODE, 1)
            session?.capture(r.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(s: CameraCaptureSession, q: CaptureRequest, f: CaptureFailure) {
                    refused("The photo failed")
                }
            }, ui)
            status.text = "Taking photo..."
        } catch (e: Exception) { status.text = "${e.message}" }
    }
}
