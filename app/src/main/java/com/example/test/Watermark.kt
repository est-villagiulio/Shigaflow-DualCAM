package com.example.test

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.graphics.*
import android.media.ExifInterface
import android.widget.EditText
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Watermark {
    const val PICK_LOGO = 7
    private val sizes = listOf("Small" to 10f, "Medium" to 18f, "Large" to 28f, "Extra large" to 40f)
    @Volatile private var place: Location? = null

    private fun allowed(c: Context) =
        c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    // Ask for a fresh position, so it is ready when the photo is taken
    fun locate(c: Context) {
        if (!prefs(c).getBoolean("location", false) || !allowed(c)) return
        val manager = c.getSystemService(LocationManager::class.java)
        val listener = object : LocationListener {
            override fun onLocationChanged(l: Location) {
                val old = place
                if (old == null || l.accuracy <= old.accuracy || l.time - old.time > 30_000) place = l
            }
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        for (provider in manager.getProviders(true)) {
            try {
                manager.getLastKnownLocation(provider)?.let { listener.onLocationChanged(it) }
                @Suppress("DEPRECATION")
                manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            } catch (e: SecurityException) {
            } catch (e: IllegalArgumentException) {}
        }
    }

    // Coordinates, then as much of the address as the phone can look up
    private fun where(c: Context): List<String> {
        val l = place?.takeIf { System.currentTimeMillis() - it.time < 300_000 }
            ?: return listOf("Location not found yet")
        val lines = mutableListOf(String.format(Locale.US, "Lat %.6f   Long %.6f", l.latitude, l.longitude))
        try {
            @Suppress("DEPRECATION")
            Geocoder(c, Locale.getDefault()).getFromLocation(l.latitude, l.longitude, 1)
                ?.firstOrNull()?.let { a ->
                    fun add(vararg parts: String?) {
                        val line = parts.filterNotNull().distinct().joinToString(", ")
                        if (line.isNotEmpty()) lines.add(line)
                    }
                    add(a.thoroughfare, a.subThoroughfare)
                    add(a.subLocality, a.locality)
                    add(a.subAdminArea, a.adminArea)
                    add(a.postalCode, a.countryName)
                }
        } catch (e: Exception) {} // no internet or no address service: coordinates only
        return lines
    }

    private fun prefs(c: Context) = c.getSharedPreferences("watermark", Context.MODE_PRIVATE)
    private fun logo(c: Context) = File(c.filesDir, "logo")

    fun active(c: Context) = prefs(c).getBoolean("date", false) || prefs(c).getBoolean("location", false) ||
        !prefs(c).getString("text", "").isNullOrEmpty() || logo(c).exists()

    fun menu(a: Activity) {
        val date = prefs(a).getBoolean("date", false)
        val location = prefs(a).getBoolean("location", false)
        val size = prefs(a).getInt("size", 1)
        val items = arrayOf("Date and time: ${if (date) "On" else "Off"}", "Location: ${if (location) "On" else "Off"}",
            "Set text", "Choose logo", "Logo size: ${sizes[size].first}", "Remove logo")
        AlertDialog.Builder(a).setTitle("Watermark").setItems(items) { _, which ->
            when (which) {
                0 -> prefs(a).edit().putBoolean("date", !date).apply()
                2 -> {
                    val box = EditText(a)
                    box.setText(prefs(a).getString("text", ""))
                    AlertDialog.Builder(a).setTitle("Watermark text (empty to remove)").setView(box)
                        .setPositiveButton("Save") { _, _ ->
                            prefs(a).edit().putString("text", box.text.toString().trim()).apply()
                        }.show()
                }
                3 -> a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PICK_LOGO)
                5 -> logo(a).delete()
                1 -> {
                    prefs(a).edit().putBoolean("location", !location).apply()
                    if (!location && !allowed(a)) a.requestPermissions(arrayOf(
                        android.Manifest.permission.ACCESS_FINE_LOCATION,
                        android.Manifest.permission.ACCESS_COARSE_LOCATION), 2)
                    locate(a)
                    menu(a)
                }
                4 -> {
                    prefs(a).edit().putInt("size", (size + 1) % sizes.size).apply()
                    menu(a)
                }
            }
        }.show()
    }

    fun saveLogo(a: Activity, data: Intent?) {
        val uri = data?.data ?: return
        a.contentResolver.openInputStream(uri)?.use { input ->
            logo(a).outputStream().use { input.copyTo(it) }
        }
    }

    // Returns the photo with the watermark drawn in the bottom left corner
    fun stamp(c: Context, jpeg: ByteArray): ByteArray {
        if (!active(c)) return jpeg
        val turn = when (ExifInterface(jpeg.inputStream())
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val raw = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size,
            BitmapFactory.Options().apply { inMutable = true })
        val photo = if (turn == 0f) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height,
            Matrix().apply { postRotate(turn) }, true)
        val canvas = Canvas(photo)
        val unit = minOf(photo.width, photo.height) / 100f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            color = Color.WHITE
            textSize = 3.2f * unit
            setShadowLayer(unit / 2, 0f, 0f, Color.BLACK)
        }
        var y = photo.height - 3 * unit
        val lines = mutableListOf<String>()
        prefs(c).getString("text", "")?.takeIf { it.isNotEmpty() }?.let { lines.add(it) }
        if (prefs(c).getBoolean("date", false))
            lines.add(SimpleDateFormat("dd MMM yyyy  HH:mm", Locale.getDefault()).format(Date()))
        if (prefs(c).getBoolean("location", false)) lines.addAll(where(c))
        for (line in lines.reversed()) {
            // Shrink a long line so it stays inside the photo
            paint.textSize = 3.2f * unit
            val room = photo.width - 6 * unit
            if (paint.measureText(line) > room) paint.textSize *= room / paint.measureText(line)
            canvas.drawText(line, 3 * unit, y, paint)
            y -= 4.2f * unit
        }
        BitmapFactory.decodeFile(logo(c).path)?.let {
            var height = sizes[prefs(c).getInt("size", 1)].second * unit
            var width = height * it.width / it.height
            if (width > photo.width * 0.6f) { // very wide logos
                width = photo.width * 0.6f
                height = width * it.height / it.width
            }
            canvas.drawBitmap(it, null, RectF(3 * unit, y - height, 3 * unit + width, y), paint)
        }
        return ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }
}
