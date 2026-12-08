package com.github.noho501.videocuteditor.ui

import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.databinding.BindingAdapter
import com.github.noho501.videocuteditor.R

/**
 * Custom Data Binding adapters shared across editor XML layouts.
 */
object EditorBindingAdapters {

    @JvmStatic
    @BindingAdapter("vceTextRes")
    fun setTextRes(view: TextView, @StringRes resId: Int) {
        if (resId != 0) {
            view.setText(resId)
        }
    }

    @JvmStatic
    @BindingAdapter("vceVisible")
    fun setVisible(view: View, visible: Boolean) {
        view.isVisible = visible
    }

    @JvmStatic
    @BindingAdapter("vceEnabledAlpha")
    fun setEnabledAlpha(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.45f
    }

    @JvmStatic
    @BindingAdapter("vceDimmedAlpha")
    fun setDimmedAlpha(view: View, active: Boolean) {
        view.alpha = if (active) 1f else 0.45f
    }

    @JvmStatic
    @BindingAdapter("vceInteractive")
    fun setInteractive(view: View, interactive: Boolean) {
        setEnabledRecursive(view, interactive)
    }

    @JvmStatic
    @BindingAdapter("vcePlayPauseIcon")
    fun setPlayPauseIcon(button: ImageButton, isPlaying: Boolean) {
        val iconRes = if (isPlaying) R.drawable.vce_ic_pause else R.drawable.vce_ic_play
        button.setImageResource(iconRes)
    }

    private fun setEnabledRecursive(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                setEnabledRecursive(view.getChildAt(i), enabled)
            }
        }
    }
}
