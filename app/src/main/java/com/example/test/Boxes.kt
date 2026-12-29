package com.example.test

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.GridLayout

// Four boxes to a row, used by every top settings panel
fun boxGrid(c: Context) = GridLayout(c).apply { columnCount = 4 }

fun GridLayout.box(v: View, keepColour: Boolean = false) {
    val d = resources.displayMetrics.density
    if (!keepColour) v.background = GradientDrawable().apply {
        setColor(0x22FFFFFF)
        setStroke(d.toInt(), 0x44FFFFFF)
        cornerRadius = 16 * d
    }
    addView(v, GridLayout.LayoutParams().apply {
        width = (resources.displayMetrics.widthPixels - 56 * d).toInt() / 4 - (8 * d).toInt()
        height = (76 * d).toInt()
        setMargins((4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
    })
}
