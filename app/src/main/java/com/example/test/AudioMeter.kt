package com.example.test

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.view.View

// Loudness bar: listens to the mic while idle, and to the recorder while recording
class AudioMeter(context: Context, private val recorder: () -> MediaRecorder?) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var mic: AudioRecord? = null
    private var micType = -1
    private var level = 0f // 0 is silence, 1 is as loud as it can record
    private var peak = 0f
    private val samples = ShortArray(4800)

    private val tick = object : Runnable {
        override fun run() {
            val now = loudness()
            level = if (now > level) now else level * 0.8f + now * 0.2f
            peak = maxOf(level, peak - 0.02f)
            invalidate()
            postDelayed(this, 80)
        }
    }

    private fun chosenType() = context.getSharedPreferences("mic", Context.MODE_PRIVATE).getInt("type", 0)

    @SuppressLint("MissingPermission")
    private fun listen() {
        val type = chosenType()
        if (mic != null && type == micType) return
        release()
        micType = type
        try {
            val record = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, 48000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 48000)
            context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == type }?.let { record.setPreferredDevice(it) }
            record.startRecording()
            mic = record
        } catch (e: Exception) {}
    }

    private fun loudness(): Float {
        var top = 0
        try {
            val active = recorder()
            if (active != null) {
                release()
                top = active.maxAmplitude
            } else {
                listen()
                val count = mic?.read(samples, 0, samples.size, AudioRecord.READ_NON_BLOCKING) ?: 0
                for (i in 0 until count) top = maxOf(top, Math.abs(samples[i].toInt()))
            }
        } catch (e: Exception) {}
        if (top <= 0) return 0f
        // Decibels below the maximum, showing the top 48
        val db = 20 * Math.log10(top / 32767.0)
        return ((db + 48) / 48).toFloat().coerceIn(0f, 1f)
    }

    private fun release() {
        mic?.release()
        mic = null
    }

    private fun update() {
        removeCallbacks(tick)
        if (isAttachedToWindow && windowVisibility == VISIBLE && visibility == VISIBLE) post(tick)
        else release()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); update() }
    override fun onDetachedFromWindow() { removeCallbacks(tick); release(); super.onDetachedFromWindow() }
    override fun onWindowVisibilityChanged(v: Int) { super.onWindowVisibilityChanged(v); update() }
    override fun onVisibilityChanged(changed: View, v: Int) { super.onVisibilityChanged(changed, v); post { update() } }

    override fun onDraw(c: Canvas) {
        val count = 24
        val step = height / count.toFloat()
        for (i in 0 until count) {
            val value = (i + 1f) / count
            // Green is comfortable, yellow is loud, red is about to distort
            val color = if (value > 0.88f) 0xFFE53935.toInt()
                        else if (value > 0.62f) 0xFFFFD54F.toInt() else 0xFF66BB6A.toInt()
            val lit = level >= value || (peak >= value && peak < value + 1f / count)
            paint.color = if (lit) color else 0x44FFFFFF
            val bottom = height - i * step
            c.drawRoundRect(0f, bottom - step * 0.75f, width.toFloat(), bottom, 4f, 4f, paint)
        }
    }
}
