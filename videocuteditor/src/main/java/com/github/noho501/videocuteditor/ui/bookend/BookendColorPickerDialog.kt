package com.github.noho501.videocuteditor.ui.bookend

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.github.noho501.videocuteditor.R
import com.github.noho501.videocuteditor.model.VideoBookendColor
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Lightweight Material 3 RGB + preset-swatch color picker dialog replacing iOS UIColorPickerViewController
 * with zero external dependencies.
 */
internal object BookendColorPickerDialog {

    private val QUICK_COLORS = intArrayOf(
        0xFFFFD60A.toInt(),
        0xFFFFFFFF.toInt(),
        0xFF000000.toInt(),
        0xFFFF3B30.toInt(),
        0xFF34C759.toInt(),
        0xFF007AFF.toInt(),
        0xFFAF52DE.toInt(),
        0xFF32ADE6.toInt(),
    )

    fun show(
        context: Context,
        title: String,
        initialColor: VideoBookendColor,
        onSelected: (VideoBookendColor) -> Unit,
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_bookend_color_picker, null)
        val previewBox = view.findViewById<View>(R.id.colorPreviewBox)
        val hexText = view.findViewById<TextView>(R.id.colorHexText)
        val redBar = view.findViewById<SeekBar>(R.id.redSeekBar)
        val greenBar = view.findViewById<SeekBar>(R.id.greenSeekBar)
        val blueBar = view.findViewById<SeekBar>(R.id.blueSeekBar)
        val redValue = view.findViewById<TextView>(R.id.redValueText)
        val greenValue = view.findViewById<TextView>(R.id.greenValueText)
        val blueValue = view.findViewById<TextView>(R.id.blueValueText)
        val swatchesRow = view.findViewById<LinearLayout>(R.id.quickSwatchesRow)

        val initInt = initialColor.toColorInt()
        var r = Color.red(initInt)
        var g = Color.green(initInt)
        var b = Color.blue(initInt)
        val density = context.resources.displayMetrics.density

        fun refreshPreview() {
            val c = Color.rgb(r, g, b)
            previewBox.background = GradientDrawable().apply {
                setColor(c)
                cornerRadius = 12f * density
                setStroke((1f * density).roundToInt().coerceAtLeast(1), Color.argb(120, 255, 255, 255))
            }
            hexText.text = String.format(Locale.US, "#%02X%02X%02X", r, g, b)
            redValue.text = r.toString()
            greenValue.text = g.toString()
            blueValue.text = b.toString()
        }

        redBar.progress = r
        greenBar.progress = g
        blueBar.progress = b
        refreshPreview()

        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                r = redBar.progress
                g = greenBar.progress
                b = blueBar.progress
                refreshPreview()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        }
        redBar.setOnSeekBarChangeListener(listener)
        greenBar.setOnSeekBarChangeListener(listener)
        blueBar.setOnSeekBarChangeListener(listener)

        val swatchSize = (34f * density).roundToInt()
        val swatchMargin = (6f * density).roundToInt()
        for (swatchColor in QUICK_COLORS) {
            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(swatchColor)
                    setStroke((1f * density).roundToInt().coerceAtLeast(1), Color.argb(160, 255, 255, 255))
                }
                layoutParams = LinearLayout.LayoutParams(swatchSize, swatchSize).apply {
                    marginStart = swatchMargin
                    marginEnd = swatchMargin
                }
                setOnClickListener {
                    r = Color.red(swatchColor)
                    g = Color.green(swatchColor)
                    b = Color.blue(swatchColor)
                    redBar.progress = r
                    greenBar.progress = g
                    blueBar.progress = b
                    refreshPreview()
                }
            }
            swatchesRow.addView(dot)
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(view)
            .setNegativeButton(R.string.vce_action_cancel, null)
            .setPositiveButton(R.string.vce_action_ok) { _, _ ->
                onSelected(VideoBookendColor.fromColorInt(Color.rgb(r, g, b)))
            }
            .show()
    }
}
