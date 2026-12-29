package com.example.test

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.*
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.Size
import android.util.Range
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.Manifest
import android.view.*
import android.widget.*

fun modeStrip(context: Context, current: String, pick: (String) -> Unit) = LinearLayout(context).apply {
    gravity = Gravity.CENTER
    for (name in listOf("PHOTO", "VIDEO", "DUAL", "MORE")) addView(TextView(context).apply {
        text = name
        textSize = 15f
        setTextColor(if (name == current) 0xFFFFD54F.toInt() else -1)
        setShadowLayer(4f, 0f, 0f, -16777216)
        setPadding(32, 24, 32, 24)
        setOnClickListener { if (name != current) pick(name) }
    })
}

class CameraActivity : Activity() {
    private val accent = 0xFFFFD54F.toInt()

    class Icon(context: Context, private val kind: String) : View(context) {
        var tint = -1
            set(v) { field = v; invalidate() }
        var badge = ""
            set(v) { field = v; invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val u = minOf(width, height) / 44f
            c.translate(width / 2f - 12 * u, height / 2f - 12 * u)
            c.scale(u, u)
            p.color = tint
            p.strokeWidth = 2f
            p.strokeCap = Paint.Cap.ROUND
            p.style = Paint.Style.STROKE
            when (kind) {
                "flash" -> c.drawPath(Path().apply {
                    moveTo(13f, 2f); lineTo(5f, 14f); lineTo(11f, 14f); lineTo(10f, 22f)
                    lineTo(19f, 9f); lineTo(12f, 9f); close()
                }, p)
                "timer" -> {
                    c.drawCircle(12f, 13f, 9f, p)
                    c.drawLine(12f, 13f, 12f, 8f, p)
                    c.drawLine(9f, 1f, 15f, 1f, p)
                }
                "grid" -> for (i in listOf(3f, 9f, 15f, 21f)) {
                    c.drawLine(i, 3f, i, 21f, p)
                    c.drawLine(3f, i, 21f, i, p)
                }
                "settings" -> for ((y, x) in listOf(5f to 8f, 12f to 16f, 19f to 10f)) {
                    c.drawLine(2f, y, 22f, y, p)
                    p.style = Paint.Style.FILL
                    c.drawCircle(x, y, 3f, p)
                    p.style = Paint.Style.STROKE
                }
                "pano" -> c.drawPath(Path().apply {
                    moveTo(2f, 6f); quadTo(12f, 10f, 22f, 6f); lineTo(22f, 18f)
                    quadTo(12f, 14f, 2f, 18f); close()
                }, p)
                "exposure" -> {
                    c.drawCircle(12f, 12f, 10f, p)
                    c.drawCircle(12f, 12f, 4f, p)
                }
                "slow" -> c.drawPath(Path().apply {
                    moveTo(6f, 3f); lineTo(18f, 3f); lineTo(6f, 21f); lineTo(18f, 21f); close()
                }, p)
                "stamp" -> {
                    c.drawRoundRect(3f, 4f, 21f, 20f, 2f, 2f, p)
                    c.drawLine(6f, 16f, 13f, 16f, p)
                }
                "night" -> c.drawPath(Path().apply {
                    moveTo(15f, 3f); cubicTo(2f, 5f, 3f, 22f, 15f, 21f)
                    cubicTo(8f, 16f, 8f, 8f, 15f, 3f)
                }, p)
                "qr" -> {
                    c.drawRect(3f, 3f, 10f, 10f, p); c.drawRect(14f, 3f, 21f, 10f, p)
                    c.drawRect(3f, 14f, 10f, 21f, p); c.drawRect(15f, 15f, 20f, 20f, p)
                }
                "hires" -> {
                    c.drawRect(3f, 3f, 21f, 21f, p)
                    c.drawLine(12f, 3f, 12f, 21f, p); c.drawLine(3f, 12f, 21f, 12f, p)
                }
                "flip" -> {
                    c.drawArc(3f, 3f, 21f, 21f, 200f, 140f, false, p)
                    c.drawArc(3f, 3f, 21f, 21f, 20f, 140f, false, p)
                    c.drawLine(20.5f, 9f, 21f, 3.5f, p)
                    c.drawLine(20.5f, 9f, 15.5f, 8f, p)
                    c.drawLine(3.5f, 15f, 3f, 20.5f, p)
                    c.drawLine(3.5f, 15f, 8.5f, 16f, p)
                }
            }
            p.style = Paint.Style.FILL
            p.textSize = 8f
            c.drawText(badge, 17f, 26f, p)
        }
    }

    class Dial(context: Context) : View(context) {
        var count = 1
        var index = 0
        var onPick: (Int) -> Unit = {}
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val d = resources.displayMetrics.density
        private var startX = 0f
        private var start = 0
        override fun onDraw(c: Canvas) {
            for (i in 0 until count) {
                val x = width / 2f + (i - index) * 16 * d
                p.color = if (i == 0) 0xFFFFD54F.toInt() else 0xAAFFFFFF.toInt()
                p.strokeWidth = 1.5f * d
                c.drawLine(x, 16 * d, x, if (i % 5 == 0) 34 * d else 28 * d, p)
            }
            p.color = 0xFFFFD54F.toInt()
            p.strokeWidth = 3 * d
            c.drawLine(width / 2f, 6 * d, width / 2f, 40 * d, p)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.action == MotionEvent.ACTION_DOWN) {
                startX = e.x
                start = index
            } else if (e.action == MotionEvent.ACTION_MOVE) {
                val next = (start - Math.round((e.x - startX) / (16 * d))).coerceIn(0, count - 1)
                if (next != index) {
                    index = next
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    invalidate()
                    onPick(next)
                }
            }
            return true
        }
    }

    private class Param(val name: String, val count: Int, val label: (Int) -> String,
                        val set: (Int) -> Unit, var index: Int = 0)

    private var video = false
    private var id = "0"
    private var height = 1080
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var recorder: MediaRecorder? = null
    private var file: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var degrees = 0
    private var builder: CaptureRequest.Builder? = null
    private var zoom = 1f
    private var flash = 0 // 0 off, 1 auto, 2 always on
    private var dark = false
    private var report = ""
    private var steady = false
    private lateinit var meter: AudioMeter
    private var speed = 0 // time-lapse speed, 0 means normal video
    private lateinit var more: LinearLayout
    private var stabilizer: Stabilizer? = null
    private lateinit var clock: Chronometer
    private var lit = false
    private lateinit var marker: View
    private lateinit var evBar: SeekBar
    private var ev = 0
    private var wide = true
    private var fps = 30
    private var timer = 0
    private var counting = false
    private var hdr = false
    private var macro = false
    private var iso = 0 // 0 means auto, same for the three below
    private var shutterNs = 0L
    private var wb = 1
    private var focusStep = 0
    private var lastIso = 100
    private var lastNs = 20_000_000L
    private lateinit var menu: GridLayout
    private lateinit var pill: TextView
    private lateinit var lensRow: LinearLayout
    private lateinit var rateView: TextView
    private lateinit var sheet: LinearLayout
    private lateinit var pro: LinearLayout
    private lateinit var grid: View
    private val isos = listOf(0, 50, 100, 200, 400, 800, 1600, 3200)
    private val speeds = listOf(0, 8000, 4000, 2000, 1000, 500, 250, 125, 60, 30, 15, 8, 4, 2, 1)
    private val balances = listOf(1 to "Auto", 2 to "Tungsten", 3 to "Fluorescent", 5 to "Daylight", 6 to "Cloudy", 8 to "Shade")
    private var locked = false
    private val release = Runnable { unlock() }
    private lateinit var zoomBar: SeekBar
    private lateinit var zoomText: TextView
    private lateinit var zoomBox: LinearLayout
    private val hideZoom = Runnable { zoomBox.visibility = View.GONE }
    private val watch = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
            val state = result.get(CaptureResult.CONTROL_AE_STATE)
            result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW)?.let { stabilizer?.skew = it }
            val duration = result.get(CaptureResult.SENSOR_FRAME_DURATION) ?: 0L
            val steady = result.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE) == 1
            if (video && duration > 0)
                report = "${Math.round(1e9 / duration)} fps, stabilization ${if (steady) "on" else "off"}"
            if (iso == 0 && shutterNs == 0L) {
                lastIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: lastIso
                lastNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: lastNs
            }
            if (state == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED) dark = true
            if (state == CaptureResult.CONTROL_AE_STATE_CONVERGED) dark = false
        }
    }
    private var area: MeteringRectangle? = null
    private lateinit var flashButton: Icon
    private var active = false
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var view: TextureView
    private lateinit var shutter: View
    private lateinit var quality: TextView
    private lateinit var gallery: ImageView
    private lateinit var tilt: OrientationEventListener
    private val manager by lazy { getSystemService(CameraManager::class.java) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val mode = intent.getStringExtra("mode")
        video = mode == "VIDEO" || mode == "TIMELAPSE" || mode == "SLOW"
        if (mode == "TIMELAPSE") speed = 10
        if (mode == "SLOW") fps = 120
        val width = resources.displayMetrics.widthPixels
        val root = FrameLayout(this)
        root.setBackgroundColor(-16777216)
        view = TextureView(this)
        root.addView(view, FrameLayout.LayoutParams(width, width * 16 / 9, Gravity.CENTER))

        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.gravity = Gravity.CENTER
        lensRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        bottom.addView(lensRow)
        showLenses()
        bottom.addView(modeStrip(this, if (speed > 0) "TIMELAPSE" else if (video) "VIDEO" else "PHOTO") { pick(it) })
        val d = resources.displayMetrics.density
        fun px(dp: Int) = (dp * d).toInt()
        fun round(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = 1000f }
        fun icon(label: String, action: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 24f
            setTextColor(-1)
            gravity = Gravity.CENTER
            background = round(0x66000000)
            setOnClickListener { action() }
        }

        gallery = ImageView(this).apply {
            background = round(0x66FFFFFF)
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            setOnClickListener { openLast() }
        }
        shutter = if (video) MainActivity.Shutter(this) else View(this).apply {
            background = round(-1).apply { setStroke(px(6), 0xFF888888.toInt()) }
        }
        shutter.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            shoot(timer)
        }
        val flip = Icon(this, "flip").apply { background = round(0x66000000) }
        flip.setOnClickListener {
            if (recorder == null) {
                this@CameraActivity.id = if (this@CameraActivity.id == "1") "0" else "1"
                if (this@CameraActivity.id == "1" && this@CameraActivity.height == 2160)
                    this@CameraActivity.height = 1080
                zoom = 1f
                unlock()
                zoomBox.visibility = View.GONE
                flashButton.visibility = if (this@CameraActivity.id == "1") View.GONE else View.VISIBLE
                showLenses()
                label()
                close()
                open()
            }
        }

        val row = LinearLayout(this)
        row.gravity = Gravity.CENTER
        row.addView(gallery, LinearLayout.LayoutParams(px(56), px(56)))
        row.addView(shutter, LinearLayout.LayoutParams(px(80), px(80)).apply { setMargins(px(56), 0, px(56), 0) })
        row.addView(flip, LinearLayout.LayoutParams(px(56), px(56)))
        bottom.addView(row)
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = px(32) })

        thumbnail()

        marker = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(px(2), 0xFFFFD54F.toInt())
            }
            visibility = View.GONE
        }
        root.addView(marker, FrameLayout.LayoutParams(px(72), px(72)))

        evBar = SeekBar(this).apply {
            rotation = -90f // vertical, drag up for brighter
            visibility = View.GONE
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                    if (!user) return
                    ev = value + (evRange()?.lower ?: 0)
                    refresh()
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        }
        root.addView(evBar, FrameLayout.LayoutParams(px(180), px(40)))

        zoomText = TextView(this).apply { setTextColor(-1); gravity = Gravity.CENTER }
        zoomBar = SeekBar(this).apply {
            max = 90
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                    if (!user) return
                    zoom = 1f + value / 10f
                    showZoom()
                    refresh()
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        }
        zoomBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(zoomText)
            addView(zoomBar, LinearLayout.LayoutParams(px(260), px(40)))
            visibility = View.GONE
        }
        root.addView(zoomBox, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = px(232) })

        var pinched = false
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(g: ScaleGestureDetector): Boolean {
                zoom = (zoom * g.scaleFactor).coerceIn(1f, 10f)
                showZoom()
                refresh()
                return true
            }
        })
        var downX = 0f
        var downY = 0f
        var held = false
        fun show(x: Float, y: Float, lock: Boolean) {
            unlock()
            locked = lock
            val cx = view.x + x
            val cy = view.y + y
            marker.x = cx - px(36)
            marker.y = cy - px(36)
            marker.scaleX = if (lock) 1.2f else 1f
            marker.scaleY = marker.scaleX
            marker.visibility = View.VISIBLE
            focus(x / view.width, y / view.height)
            if (lock) {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val range = evRange() ?: return
                evBar.max = range.upper - range.lower
                evBar.progress = -range.lower
                // Put the slider on whichever side has room
                val side = if (cx < view.width * 0.7f) px(68) else -px(68)
                evBar.x = cx + side - px(90)
                evBar.y = cy - px(20)
                evBar.visibility = View.VISIBLE
            } else handler.postDelayed(release, 3000)
        }
        val hold = Runnable {
            held = true
            show(downX, downY, true)
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        view.setOnTouchListener { _, e ->
            pinch.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x
                    downY = e.y
                    pinched = false
                    held = false
                    handler.postDelayed(hold, 500)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    pinched = true
                    handler.removeCallbacks(hold)
                }
                MotionEvent.ACTION_MOVE ->
                    if (Math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()) > slop)
                        handler.removeCallbacks(hold)
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(hold)
                    if (sheet.visibility == View.VISIBLE) sheet.visibility = View.GONE
                    else if (!pinched && !held) show(e.x, e.y, false)
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(hold)
            }
            true
        }
        grid = object : View(this) {
            private val line = Paint().apply { color = 0x88FFFFFF.toInt(); strokeWidth = 2f }
            override fun onDraw(c: Canvas) {
                for (i in 1..2) {
                    c.drawLine(this.width * i / 3f, 0f, this.width * i / 3f, this.height.toFloat(), line)
                    c.drawLine(0f, this.height * i / 3f, this.width.toFloat(), this.height * i / 3f, line)
                }
            }
        }
        grid.visibility = View.GONE
        root.addView(grid, FrameLayout.LayoutParams(width, width * 16 / 9, Gravity.CENTER))

        fun panel() = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(16).toFloat() }
            setPadding(px(16), px(8), px(16), px(8))
            visibility = View.GONE
        }
        pro = panel()
        root.addView(pro, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            bottomMargin = px(222); leftMargin = px(12); rightMargin = px(12)
        })
        val params = listOf(
            Param("ISO", isos.size, { if (it == 0) "Auto" else "${isos[it]}" }, { iso = isos[it] }),
            Param("S", speeds.size, { if (it == 0) "Auto" else "1/${speeds[it]}" },
                { shutterNs = if (it == 0) 0L else 1_000_000_000L / speeds[it] }),
            Param("WB", balances.size, { balances[it].second }, { wb = balances[it].first }),
            Param("MF", 21, { if (it == 0) "Auto" else "${it * 5}%" }, { unlock(); focusStep = it * 5 }))
        val chips = LinearLayout(this)
        val dial = Dial(this)
        dial.visibility = View.GONE
        var chosen = -1
        fun drawChips() {
            params.forEachIndexed { i, q ->
                val chip = chips.getChildAt(i) as TextView
                chip.text = "${q.name}\n${q.label(q.index)}"
                chip.setTextColor(if (i == chosen) accent else -1)
            }
        }
        params.forEachIndexed { i, q ->
            chips.addView(TextView(this).apply {
                gravity = Gravity.CENTER
                textSize = 13f
                setOnClickListener {
                    chosen = i
                    dial.count = q.count
                    dial.index = q.index
                    dial.visibility = View.VISIBLE
                    dial.invalidate()
                    drawChips()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        dial.onPick = {
            val q = params[chosen]
            q.index = it
            q.set(it)
            drawChips()
            refresh()
        }
        drawChips()
        pro.addView(chips)
        pro.addView(dial, LinearLayout.LayoutParams(-1, px(48)))

        val top = boxGrid(this)
        menu = top
        fun add(v: View, caption: String) {
            val cell = LinearLayout(this)
            cell.orientation = LinearLayout.VERTICAL
            cell.gravity = Gravity.CENTER
            cell.addView(v, LinearLayout.LayoutParams(px(56), px(48)))
            cell.addView(TextView(this).apply {
                text = caption
                textSize = 11f
                setTextColor(0xCCFFFFFF.toInt())
                gravity = Gravity.CENTER
            })
            top.box(cell)
        }
        fun tool(kind: String, action: (Icon) -> Unit) = Icon(this, kind).apply {
            setOnClickListener { action(this) }
        }
        flashButton = tool("flash") {
            flash = (flash + 1) % 3
            dark = false
            flashLabel()
            refresh()
            label()
        }
        flashLabel()
        add(flashButton, "Flash")
        add(tool("timer") {
            timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 }
            it.tint = if (timer == 0) -1 else accent
            it.badge = if (timer == 0) "" else "$timer"
            label()
        }, "Timer")
        add(tool("grid") {
            grid.visibility = if (grid.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            it.tint = if (grid.visibility == View.VISIBLE) accent else -1
        }, "Grid")
        quality = TextView(this).apply {
            setTextColor(-1)
            gravity = Gravity.CENTER
            textSize = 14f
            setOnClickListener {
                if (recorder == null) { if (video) { nextQuality(); reopen() } else toggleRatio() }
            }
        }
        add(quality, "Size")
        rateView = TextView(this).apply {
            setTextColor(-1)
            gravity = Gravity.CENTER
            textSize = 14f
            setOnClickListener {
                if (recorder == null && speed > 0) {
                    speed = when (speed) { 5 -> 10; 10 -> 30; 30 -> 60; else -> 5 }
                    label()
                } else if (recorder == null) {
                    val list = rates()
                    fps = list[(list.indexOf(fps) + 1) % list.size]
                    label()
                    reopen()
                }
            }
        }
        if (video) add(rateView, "FPS")
        val proButton = TextView(this).apply {
            text = "PRO"
            setTextColor(-1)
            gravity = Gravity.CENTER
            textSize = 14f
            setOnClickListener {
                sheet.visibility = View.GONE
                val opening = pro.visibility == View.GONE
                pro.visibility = if (opening) View.VISIBLE else View.GONE
                setTextColor(if (opening) accent else -1)
                if (!opening) {
                    for (q in params) { q.index = 0; q.set(0) }
                    chosen = -1
                    dial.visibility = View.GONE
                    drawChips()
                    refresh()
                }
            }
        }
        add(proButton, "Manual")

        sheet = panel()
        sheet.background = GradientDrawable().apply {
            setColor(0x99000000.toInt())
            cornerRadius = px(24).toFloat()
        }
        sheet.addView(top)
        sheet.gravity = Gravity.CENTER_HORIZONTAL
        root.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            topMargin = px(108); leftMargin = px(12); rightMargin = px(12)
        })
        pill = icon("") {
            if (sheet.visibility == View.VISIBLE) sheet.visibility = View.GONE
            else {
                if (recorder == null) fillMenu() else clearExtras()
                sheet.visibility = View.VISIBLE
            }
        }
        pill.textSize = 13f
        pill.setPadding(px(16), 0, px(16), 0)
        root.addView(pill, FrameLayout.LayoutParams(-2, px(36), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = px(36) })
        clock = Chronometer(this)
        clock.setTextColor(-1)
        clock.textSize = 15f
        clock.format = "● %s"
        clock.background = GradientDrawable().apply { setColor(0xFFE53935.toInt()); cornerRadius = 1000f }
        clock.setPadding(24, 8, 24, 8)
        clock.visibility = View.GONE
        root.addView(clock, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START)
            .apply { topMargin = px(40); leftMargin = px(16) })
        more = LinearLayout(this)
        more.gravity = Gravity.CENTER
        more.setBackgroundColor(0x66000000) // dims the picture behind the window
        more.isClickable = true
        more.setOnClickListener { it.visibility = View.GONE }
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.isClickable = true // taps inside the window do not close it
        card.background = GradientDrawable().apply { setColor(0xCC111111.toInt()); cornerRadius = px(28).toFloat() }
        card.setPadding(px(10), px(14), px(10), px(10))
        card.addView(TextView(this).apply {
            text = "More"
            textSize = 17f
            setTextColor(-1)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, px(8))
        })
        val modes = listOf<Triple<String, String, () -> Unit>>(
            Triple("pano", "Panorama", { startActivity(Intent(this, PanoramaActivity::class.java)); Unit }),
            Triple("exposure", "Long exposure", { startActivity(Intent(this, LongExposureActivity::class.java)); Unit }),
            Triple("timer", "Time-lapse", { pick("TIMELAPSE") }),
            Triple("slow", "Slow motion", { pick("SLOW") }),
            Triple("stamp", "Watermark", { Watermark.menu(this) }),
            Triple("night", "Night", { startActivity(Intent(this, LongExposureActivity::class.java).putExtra("night", true)); Unit }),
            Triple("qr", "QR scan", { startActivity(Intent(this, QrActivity::class.java)); Unit }))
        var line = LinearLayout(this)
        modes.forEachIndexed { i, (icon, name, action) ->
            if (i % 3 == 0) {
                line = LinearLayout(this)
                card.addView(line)
            }
            val box = LinearLayout(this)
            box.orientation = LinearLayout.VERTICAL
            box.gravity = Gravity.CENTER
            box.background = GradientDrawable().apply {
                setColor(0x22FFFFFF)
                setStroke(px(1), 0x44FFFFFF)
                cornerRadius = px(18).toFloat()
            }
            box.addView(Icon(this, icon), LinearLayout.LayoutParams(px(48), px(44)))
            box.addView(TextView(this).apply {
                text = name
                textSize = 12f
                setTextColor(-1)
                gravity = Gravity.CENTER
                maxLines = 2
            })
            box.setOnClickListener { more.visibility = View.GONE; action() }
            line.addView(box, LinearLayout.LayoutParams(px(96), px(96)).apply { setMargins(px(5), px(5), px(5), px(5)) })
        }
        more.addView(card, LinearLayout.LayoutParams(-2, -2))
        more.visibility = if (mode == "MORE") View.VISIBLE else View.GONE
        root.addView(more, FrameLayout.LayoutParams(-1, -1))
        val d2 = resources.displayMetrics.density
        meter = AudioMeter(this) { recorder }
        meter.visibility = if (getSharedPreferences("meter", MODE_PRIVATE).getBoolean("on", false)) View.VISIBLE else View.GONE
        root.addView(meter, FrameLayout.LayoutParams((10 * d2).toInt(), (200 * d2).toInt(),
            Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = (14 * d2).toInt() })
        if (!video) meter.visibility = View.GONE
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.hide(WindowInsets.Type.systemBars())
        label()

        tilt = object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o != ORIENTATION_UNKNOWN) degrees = (o + 45) / 90 * 90 % 360
            }
        }
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) { handler.postDelayed({ open() }, 700) }
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
        }
    }

    override fun onResume() {
        super.onResume()
        active = true
        tilt.enable()
        Watermark.locate(this)
        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (needed.any { checkSelfPermission(it) != 0 }) requestPermissions(needed, 1)
        if (view.isAvailable) handler.postDelayed({ open() }, 700)
    }

    override fun onPause() {
        active = false
        handler.removeCallbacksAndMessages(null)
        counting = false
        tilt.disable()
        stop()
        close()
        super.onPause()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun label() {
        quality.text = if (!video) (if (wide) "16:9" else "4:3")
            else if (height == 2160) "4K" else "${height}p"
        (shutter as? MainActivity.Shutter)?.recording = recorder != null
        if (recorder == null) {
            clock.stop()
            clock.visibility = View.GONE
        } else if (clock.visibility != View.VISIBLE) {
            clock.base = SystemClock.elapsedRealtime()
            clock.start()
            clock.visibility = View.VISIBLE
        }
        if (video && fps !in rates()) fps = 30
        rateView.text = if (speed > 0) "${speed}×" else "$fps"
        val parts = mutableListOf(quality.text.toString())
        if (video) parts.add(if (speed > 0) "Time-lapse ${speed}×" else if (fps > 60) "$fps fps slow-mo" else "$fps fps")
        if (flash > 0) parts.add(if (flash == 1) "Flash auto" else "Flash on")
        if (timer > 0) parts.add("$timer s")
        pill.text = parts.joinToString("  ·  ") + "  ▾"
    }

    private fun prefs() = getSharedPreferences("MainActivity", MODE_PRIVATE)

    private fun last() = prefs().getString("last", null)?.let { Uri.parse(it) }

    private fun thumbnail() {
        val item = last() ?: return
        if (Build.VERSION.SDK_INT < 29) return
        try { gallery.setImageBitmap(contentResolver.loadThumbnail(item, Size(200, 200), null)) }
        catch (e: Exception) { gallery.setImageDrawable(null) }
    }

    private fun remember(item: Uri) {
        prefs().edit().putString("last", item.toString()).apply()
        thumbnail()
    }

    private fun openLast() {
        val item = last() ?: return toast("Nothing saved yet")
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(item, contentResolver.getType(item))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) { toast("Can't open it") }
    }

    private fun pick(mode: String) {
        if (recorder != null) return
        if (mode == "MORE") {
            more.visibility = if (more.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            return
        }
        val next = if (mode == "DUAL") Intent(this, MainActivity::class.java)
                   else Intent(this, CameraActivity::class.java).putExtra("mode", mode)
        startActivity(next)
        finish()
    }

    private fun nextQuality() {
        if (!video || recorder != null) return
        height = when (height) { 720 -> 1080; 1080 -> if (id == "0") 2160 else 720; else -> 720 }
        label()
    }

    private fun orientation(): Int {
        val sensor = manager.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION)!!
        return if (isBack()) (sensor + degrees) % 360 else (sensor - degrees + 360) % 360
    }

    private fun open() {
        if (!active || camera != null || !view.isAvailable) return
        try {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) {
                    if (!active || camera != null) return c.close()
                    camera = c
                    preview()
                }
                override fun onDisconnected(c: CameraDevice) { c.close() }
                override fun onError(c: CameraDevice, error: Int) { c.close(); camera = null; toast("Camera error $error") }
            }, handler)
        } catch (e: SecurityException) { toast("Camera permission needed")
        } catch (e: Exception) { toast("${e.message}") }
    }

    private fun close() {
        camera?.close()
        camera = null
        session = null
        builder = null
        stabilizer?.close()
        stabilizer = null
        reader?.close()
        reader = null
    }

    private fun preview(record: Surface? = null) {
        val c = camera ?: return
        if (stabilizing()) return stabilized(c)
        if (record != null && fps > 60) return highSpeed(c, record)
        val texture = view.surfaceTexture ?: return
        texture.setDefaultBufferSize(if (video || wide) 1920 else 1440, 1080)
        val screen = Surface(texture)
        val targets = mutableListOf(screen)
        if (record != null) targets.add(record)
        if (!video) {
            val map = manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            // Some full size photos, such as 4000 x 3000, are only in the high resolution list
            val sizes = map.getOutputSizes(ImageFormat.JPEG) +
                (map.getHighResolutionOutputSizes(ImageFormat.JPEG) ?: emptyArray())
            val matching = sizes.filter { if (wide) it.width * 9 == it.height * 16 else it.width * 3 == it.height * 4 }
            val best: Size = matching.ifEmpty { sizes.toList() }.maxByOrNull { it.width.toLong() * it.height }!!
            reader?.close()
            reader = ImageReader.newInstance(best.width, best.height, ImageFormat.JPEG, 2).apply {
                setOnImageAvailableListener({ save(it) }, handler)
                targets.add(surface)
            }
        }
        try {
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (camera != c) return
                    session = s
                    val request = c.createCaptureRequest(
                        if (video) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
                    request.addTarget(screen)
                    if (record != null) request.addTarget(record)
                    builder = request
                    settings(request)
                    if (video) request.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, 1)
                    s.setRepeatingRequest(request.build(), watch, handler)
                    if (record != null) {
                        recorder?.start()
                        label()
                    }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { toast("This setting failed"); stop() }
            }
            if (video && Build.VERSION.SDK_INT >= 28) {
                val start = c.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                settings(start)
                start.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, 1)
                val config = SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                    targets.map { OutputConfiguration(it) }, { handler.post(it) }, callback)
                config.sessionParameters = start.build()
                c.createCaptureSession(config)
            } else {
                @Suppress("DEPRECATION")
                c.createCaptureSession(targets, callback, handler)
            }
        } catch (e: Exception) { toast("${e.message}") }
    }

    private fun evRange() = manager.getCameraCharacteristics(id)
        .get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)

    // Back to automatic focus and brightness
    private fun unlock() {
        handler.removeCallbacks(release)
        locked = false
        area = null
        ev = 0
        marker.visibility = View.GONE
        evBar.visibility = View.GONE
        refresh()
    }

    private fun shoot(seconds: Int) {
        if (counting && seconds == timer) return
        if (seconds > 0 && recorder == null) {
            counting = true
            Toast.makeText(this, "$seconds", Toast.LENGTH_SHORT).show()
            handler.postDelayed({ counting = false; shoot(seconds - 1) }, 1000)
            return
        }
        counting = false
        if (video) toggle() else snap()
    }

    // Removes the boxes that are rebuilt each time the panel opens
    private fun clearExtras() {
        for (i in menu.childCount - 1 downTo 0) if (menu.getChildAt(i).tag == "extra") menu.removeViewAt(i)
    }

    private fun fillMenu() {
        clearExtras()
        val d = resources.displayMetrics.density
        fun tile(name: String, value: String, on: Boolean, change: (() -> Unit)?) {
            menu.box(TextView(this).apply {
                tag = "extra"
                text = "$name\n$value"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(if (change == null) 0xFF777777.toInt() else if (on) -16777216 else -1)
                background = GradientDrawable().apply {
                    setColor(if (on) accent else 0x33FFFFFF)
                    cornerRadius = 14 * d
                }
                if (change != null) setOnClickListener { change(); label(); fillMenu() }
            }, true)
        }
        val info = manager.getCameraCharacteristics(id)
        if (video) tile("Microphone", Mic.name(this), false) { Mic.next(this) }
        if (video) tile("Audio meter", if (meter.visibility == View.VISIBLE) "On" else "Off",
            meter.visibility == View.VISIBLE) { toggleMeter() }
        if (video && id == "0") tile("Stabilize (1080p 30)", if (steady) "On" else "Off", steady) { if (recorder == null) { steady = !steady; reopen() } }
        val scenes = info.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)
        val canHdr = scenes?.contains(CaptureRequest.CONTROL_SCENE_MODE_HDR) == true
        tile("HDR", if (!canHdr) "Not available" else if (hdr) "On" else "Off", hdr,
            if (canHdr) ({ hdr = !hdr; refresh() }) else null)
        val modes = info.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        val canMacro = modes?.contains(CaptureRequest.CONTROL_AF_MODE_MACRO) == true
        tile("Macro", if (!canMacro) "Not available" else if (macro) "On" else "Off", macro,
            if (canMacro) ({ macro = !macro; unlock() }) else null)
    }

    private fun toggleRatio() {
        wide = !wide
        val width = resources.displayMetrics.widthPixels
        val tall = if (wide) width * 16 / 9 else width * 4 / 3
        for (v in listOf(view, grid)) v.layoutParams = FrameLayout.LayoutParams(width, tall, Gravity.CENTER)
        label()
        unlock()
        close()
        handler.postDelayed({ open() }, 500)
    }

    private fun isBack() = manager.getCameraCharacteristics(id)
        .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK

    // Some ROMs leave extra lenses out of cameraIdList, so try the ID numbers directly
    private val backLenses: List<Pair<String, String>> by lazy {
        (0..63).map { "$it" }.mapNotNull { number ->
            try {
                val info = manager.getCameraCharacteristics(number)
                val size = info.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val focal = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                if (info.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK ||
                    size == null || focal == null) null
                else {
                    // Focal length as on a full-frame camera, to tell the lenses apart
                    val equal = focal * 43.27f / Math.hypot(size.width.toDouble(), size.height.toDouble()).toFloat()
                    val name = if (number == "0") "1" else if (equal < 20) "0.6"
                               else if (equal > 35) "Macro" else "Cam $number"
                    number to name
                }
            } catch (e: Exception) { null }
        }.filter { !it.second.startsWith("Cam") } // extra IDs are hidden
            .distinctBy { it.second }
            .sortedBy { listOf("0.6", "1", "Macro").indexOf(it.second) }
    }

    private fun showLenses() {
        lensRow.removeAllViews()
        if (id == "1") return
        for ((number, name) in backLenses) {
            lensRow.addView(TextView(this).apply {
                text = name
                textSize = 14f
                setTextColor(if (number == this@CameraActivity.id) accent else -1)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { setColor(0x66000000); cornerRadius = 1000f }
                setPadding(36, 0, 36, 0)
                minWidth = (44 * resources.displayMetrics.density).toInt()
                setOnClickListener { useLens(number) }
            }, LinearLayout.LayoutParams(-2, (40 * resources.displayMetrics.density).toInt())
                .apply { setMargins(10, 0, 10, 8) })
        }
    }

    private fun useLens(number: String) {
        if (recorder != null || number == id) return
        id = number
        if (number != "0" && height == 2160) height = 1080
        zoom = 1f
        showLenses()
        label()
        unlock()
        close()
        handler.postDelayed({ open() }, 300)
    }

    private fun rates(): List<Int> {
        val list = mutableListOf(24, 30)
        if (id != "0") return list
        if (height <= 1080) list.add(60)
        val map = manager.getCameraCharacteristics(id)
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val size = Size(height * 16 / 9, height)
        if (size in map.highSpeedVideoSizes)
            for (range in map.getHighSpeedVideoFpsRangesFor(size))
                if (range.lower == range.upper && range.upper !in list) list.add(range.upper)
        return list.sorted()
    }

    // 120 and 240 fps need Android's separate high speed session
    private fun highSpeed(c: CameraDevice, record: Surface) {
        val texture = view.surfaceTexture ?: return
        texture.setDefaultBufferSize(height * 16 / 9, height)
        val screen = Surface(texture)
        builder = null
        try {
            @Suppress("DEPRECATION")
            c.createConstrainedHighSpeedCaptureSession(listOf(screen, record),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (camera != c) return
                        session = s
                        try {
                            val request = c.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                            request.addTarget(screen)
                            request.addTarget(record)
                            request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(fps, fps))
                            if (Build.VERSION.SDK_INT >= 30)
                                request.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
                            if (flash == 2) request.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                            val burst = (s as CameraConstrainedHighSpeedCaptureSession)
                                .createHighSpeedRequestList(request.build())
                            s.setRepeatingBurst(burst, null, handler)
                            recorder?.start()
                            label()
                        } catch (e: Exception) { toast("Slow motion failed: ${e.message}"); stop(); preview() }
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        toast("Slow motion not accepted by this ROM")
                        stop()
                        preview()
                    }
                }, handler)
        } catch (e: Exception) { toast("${e.message}"); stop(); preview() }
    }

    private fun stabilizing() = video && speed == 0 && steady && id == "0" && height == 1080 && fps == 30

    private fun stabilized(c: CameraDevice) {
        val texture = view.surfaceTexture ?: return
        val info = manager.getCameraCharacteristics(id)
        val focal = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)!![0]
        val long = info.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)!!.width
        builder = null
        try {
            val stab = Stabilizer(this, focal / (long * 9 / 16), focal / long) { zoom }
            stabilizer = stab
            @Suppress("DEPRECATION")
            c.createCaptureSession(listOf(stab.input), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (camera != c || stabilizer != stab) return
                    session = s
                    try {
                        // The camera has let go of the screen, so it can be drawn on now
                        texture.setDefaultBufferSize(1080, 1920)
                        stab.attachScreen(Surface(texture))
                        val request = c.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                        request.addTarget(stab.input)
                        builder = request
                        settings(request)
                        s.setRepeatingRequest(request.build(), watch, handler)
                    } catch (e: Exception) { toast("Stabilize failed: ${e.message}") }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    toast("Stabilize setup failed")
                    steady = false
                    reopen()
                }
            }, handler)
        } catch (e: Exception) {
            toast("Stabilize: ${e.message}")
            steady = false
            reopen()
        }
    }

    private fun reopen() {
        unlock()
        close()
        handler.postDelayed({ open() }, 300)
    }

    private fun toggleMeter() {
        val on = meter.visibility != View.VISIBLE
        meter.visibility = if (on) View.VISIBLE else View.GONE
        getSharedPreferences("meter", MODE_PRIVATE).edit().putBoolean("on", on).apply()
    }

    private fun flashLabel() {
        flashButton.tint = if (flash == 0) -1 else accent
        flashButton.badge = listOf("", "A", "ON")[flash]
    }

    private fun showZoom() {
        zoomText.text = String.format("%.1fx", zoom)
        zoomBar.progress = ((zoom - 1f) * 10).toInt()
        zoomBox.visibility = View.VISIBLE
        handler.removeCallbacks(hideZoom)
        handler.postDelayed(hideZoom, 2000)
    }

    private fun settings(r: CaptureRequest.Builder) {
        if (Build.VERSION.SDK_INT >= 30) r.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        val back = isBack()
        val torch = back && (flash == 2 || (video && lit))
        r.set(CaptureRequest.FLASH_MODE,
            if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        r.set(CaptureRequest.CONTROL_AE_MODE,
            if (back && flash == 1 && !torch) CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
            else CaptureRequest.CONTROL_AE_MODE_ON)
        r.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev)
        val spot = area
        r.set(CaptureRequest.CONTROL_AF_MODE, when {
            spot != null -> CaptureRequest.CONTROL_AF_MODE_AUTO
            video -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            else -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        })
        val regions = spot?.let { arrayOf(it) }
        r.set(CaptureRequest.CONTROL_AF_REGIONS, regions)
        r.set(CaptureRequest.CONTROL_AE_REGIONS, regions)
        manual(r)
    }

    private fun manual(r: CaptureRequest.Builder) {
        val info = manager.getCameraCharacteristics(id)
        r.set(CaptureRequest.CONTROL_AWB_MODE, wb)
        if (video) r.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(if (fps > 60) 30 else fps, if (fps > 60) 30 else fps))
        r.set(CaptureRequest.CONTROL_MODE,
            if (hdr) CaptureRequest.CONTROL_MODE_USE_SCENE_MODE else CaptureRequest.CONTROL_MODE_AUTO)
        r.set(CaptureRequest.CONTROL_SCENE_MODE,
            if (hdr) CaptureRequest.CONTROL_SCENE_MODE_HDR else CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
        if (macro && area == null) r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_MACRO)
        if (iso > 0 || shutterNs > 0L) {
            val isoRange = info.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)!!
            val timeRange = info.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)!!
            r.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            r.set(CaptureRequest.SENSOR_SENSITIVITY, isoRange.clamp(if (iso > 0) iso else lastIso))
            r.set(CaptureRequest.SENSOR_EXPOSURE_TIME, timeRange.clamp(if (shutterNs > 0L) shutterNs else lastNs))
        }
        if (focusStep > 0) {
            // Some phones do not report the closest distance, so assume 10 dioptres (10 cm)
            val nearest = info.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 10f
            r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            r.set(CaptureRequest.LENS_FOCUS_DISTANCE, nearest * focusStep / 100f)
        }
    }

    private fun refresh() {
        val r = builder ?: return
        settings(r)
        try { session?.setRepeatingRequest(r.build(), watch, handler) }
        catch (e: Exception) { toast("${e.message}") }
    }

    private fun focus(x: Float, y: Float) {
        val info = manager.getCameraCharacteristics(id)
        val modes = info.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: return
        if (CaptureRequest.CONTROL_AF_MODE_AUTO !in modes) return
        val full = info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        // The 16:9 preview uses the middle strip of the 4:3 sensor, turned 90 degrees
        val w = full.width()
        val h = minOf(full.height(), if (video || wide) w * 9 / 16 else w * 3 / 4)
        val sx = if (isBack()) y else 1 - y
        val sy = 1 - x
        val box = w / 10
        val left = (sx * w - box / 2).toInt().coerceIn(0, w - box)
        val top = ((full.height() - h) / 2 + sy * h - box / 2).toInt().coerceIn(0, full.height() - box)
        area = MeteringRectangle(left, top, box, box, MeteringRectangle.METERING_WEIGHT_MAX - 1)
        refresh()
        val r = builder ?: return
        try {
            r.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            session?.capture(r.build(), null, handler)
            r.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
        } catch (e: Exception) { toast("${e.message}") }
    }

    private fun snap() {
        val c = camera ?: return
        val useFlash = isBack() && flash == 1 && dark
        val preview = builder ?: return
        fun shoot() {
            Watermark.locate(this)
        val target = reader?.surface ?: return
            if (camera != c) return
            try {
                val request = c.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                request.addTarget(target)
                settings(request)
                request.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                if (useFlash) request.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                request.set(CaptureRequest.JPEG_ORIENTATION, orientation())
                request.set(CaptureRequest.JPEG_QUALITY, 97.toByte())
                session?.capture(request.build(), null, handler)
                view.alpha = 0.2f
                view.animate().alpha(1f).duration = 150
            } catch (e: Exception) { toast("${e.message}") }
        }
        if (!useFlash) return shoot()
        // Light up first so exposure can settle, then shoot
        preview.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        preview.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
        session?.setRepeatingRequest(preview.build(), watch, handler)
        handler.postDelayed({ shoot() }, 800)
        handler.postDelayed({ refresh() }, 1600)
    }

    private fun create(collection: Uri, type: String, folder: String, ext: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "cam_${System.currentTimeMillis()}.$ext")
            put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        }
        return contentResolver.insert(collection, values)!!
    }

    private fun save(source: ImageReader) {
        val image = source.acquireNextImage() ?: return
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        image.close()
        Thread {
            try {
                val output = Watermark.stamp(this, bytes)
                val target = create(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/jpeg", "Pictures/DualCam", "jpg")
                contentResolver.openOutputStream(target)!!.use { it.write(output) }
                runOnUiThread { remember(target) }
            } catch (e: Throwable) { runOnUiThread { toast("Save failed: ${e.message}") } }
        }.start()
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == Watermark.PICK_LOGO) Watermark.saveLogo(this, data)
    }

    private fun toggle() {
        if (recorder != null) {
            stop()
            if (stabilizer == null) preview() else refresh()
            return
        }
        if (camera == null) return
        try {
            uri = create(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video/mp4", "Movies/DualCam", "mp4")
            file = contentResolver.openFileDescriptor(uri!!, "rw")
            @Suppress("DEPRECATION")
            val r = MediaRecorder()
            recorder = r
            val slow = fps > 60 || speed > 0 // saved without sound
            if (!slow) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setOutputFile(file!!.fileDescriptor)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (!slow) r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            if (stabilizing()) r.setVideoSize(1080, 1920) else r.setVideoSize(height * 16 / 9, height)
            r.setVideoFrameRate(if (slow) 30 else fps)
            if (slow) r.setCaptureRate(if (speed > 0) 30.0 / speed else fps.toDouble())
            r.setVideoEncodingBitRate(if (height == 2160) 45_000_000 else if (height == 1080) 16_000_000 else 9_000_000)
            if (!slow) {
                r.setAudioSamplingRate(48000)
                r.setAudioEncodingBitRate(128_000)
            }
            r.setOrientationHint(if (stabilizing()) degrees else orientation())
            r.prepare()
            if (!slow) Mic.use(this, r)
            lit = flash == 1 && dark
            val stab = stabilizer
            if (stab != null) {
                stab.setVideo(r.surface)
                r.start()
                label()
            } else preview(r.surface)
        } catch (e: Exception) {
            toast("Recording failed: ${e.message}")
            stop()
        }
    }

    private fun stop() {
        val r = recorder ?: return
        recorder = null
        lit = false
        try {
            session?.stopRepeating()
        } catch (e: Exception) {}
        stabilizer?.setVideo(null)
        try {
            r.stop()
            uri?.let { remember(it) }
        } catch (e: Exception) {
            uri?.let { contentResolver.delete(it, null, null) }
        }
        r.release()
        Mic.release(this)
        file?.close()
        label()
    }
}
