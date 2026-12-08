package com.github.noho501.videocuteditor.ui.bookend

import android.content.Context
import androidx.annotation.StringRes
import com.github.noho501.videocuteditor.R
import com.github.noho501.videocuteditor.model.VideoBookendAlignment
import com.github.noho501.videocuteditor.model.VideoBookendBackground
import com.github.noho501.videocuteditor.model.VideoBookendEffect
import com.github.noho501.videocuteditor.model.VideoBookendFont
import com.github.noho501.videocuteditor.model.VideoBookendGradient
import com.github.noho501.videocuteditor.model.VideoBookendLayout
import com.github.noho501.videocuteditor.model.VideoBookendTemplate
import com.github.noho501.videocuteditor.model.VideoTransition

/**
 * Maps editor & bookend model enums to localized Android string resources.
 */
object BookendLabels {

    @StringRes
    fun labelRes(transition: VideoTransition): Int = when (transition) {
        VideoTransition.NONE -> R.string.vce_common_none
        VideoTransition.FADE -> R.string.vce_effect_fade
        VideoTransition.SLIDE -> R.string.vce_transition_slide
        VideoTransition.ZOOM -> R.string.vce_effect_zoom
        VideoTransition.WIPE -> R.string.vce_effect_wipe
        VideoTransition.CUBE -> R.string.vce_transition_cube
        VideoTransition.GLITCH -> R.string.vce_effect_glitch
    }

    @StringRes
    fun labelRes(template: VideoBookendTemplate): Int = when (template) {
        VideoBookendTemplate.SPORTS_DYNAMIC -> R.string.vce_bookend_template_sports_dynamic
        VideoBookendTemplate.MINIMAL -> R.string.vce_bookend_template_minimal
        VideoBookendTemplate.BROADCAST -> R.string.vce_bookend_template_broadcast
        VideoBookendTemplate.CHAMPIONSHIP -> R.string.vce_bookend_template_championship
        VideoBookendTemplate.ENERGY -> R.string.vce_bookend_template_energy
        VideoBookendTemplate.RETRO -> R.string.vce_bookend_template_retro
    }

    @StringRes
    fun labelRes(layout: VideoBookendLayout): Int = when (layout) {
        VideoBookendLayout.TEMPLATE_DEFAULT -> R.string.vce_common_template_default
        VideoBookendLayout.ABOVE -> R.string.vce_bookend_layout_above
        VideoBookendLayout.BELOW -> R.string.vce_bookend_layout_below
        VideoBookendLayout.LEFT -> R.string.vce_bookend_layout_left
        VideoBookendLayout.RIGHT -> R.string.vce_bookend_layout_right
        VideoBookendLayout.LOGO_ONLY -> R.string.vce_bookend_layout_logo_only
        VideoBookendLayout.TEXT_ONLY -> R.string.vce_bookend_layout_text_only
    }

    @StringRes
    fun labelRes(effect: VideoBookendEffect): Int = when (effect) {
        VideoBookendEffect.TEMPLATE_DEFAULT -> R.string.vce_common_template_default
        VideoBookendEffect.NONE -> R.string.vce_common_none
        VideoBookendEffect.FADE -> R.string.vce_effect_fade
        VideoBookendEffect.ZOOM -> R.string.vce_effect_zoom
        VideoBookendEffect.SLIDE_UP -> R.string.vce_bookend_effect_slide_up
        VideoBookendEffect.SLIDE_DOWN -> R.string.vce_bookend_effect_slide_down
        VideoBookendEffect.SLIDE_LEFT -> R.string.vce_bookend_effect_slide_left
        VideoBookendEffect.SLIDE_RIGHT -> R.string.vce_bookend_effect_slide_right
        VideoBookendEffect.REVEAL -> R.string.vce_bookend_effect_reveal
        VideoBookendEffect.WIPE -> R.string.vce_effect_wipe
        VideoBookendEffect.GLITCH -> R.string.vce_effect_glitch
        VideoBookendEffect.BOUNCE -> R.string.vce_bookend_effect_bounce
    }

    @StringRes
    fun labelRes(background: VideoBookendBackground): Int = when (background) {
        VideoBookendBackground.TEMPLATE_DEFAULT -> R.string.vce_common_template_default
        VideoBookendBackground.SOLID -> R.string.vce_bookend_bg_solid
        VideoBookendBackground.GRADIENT -> R.string.vce_bookend_bg_gradient
        VideoBookendBackground.IMAGE -> R.string.vce_bookend_bg_image
    }

    @StringRes
    fun labelRes(gradient: VideoBookendGradient): Int = when (gradient) {
        VideoBookendGradient.VERTICAL -> R.string.vce_bookend_gradient_vertical
        VideoBookendGradient.HORIZONTAL -> R.string.vce_bookend_gradient_horizontal
        VideoBookendGradient.DIAGONAL -> R.string.vce_bookend_gradient_diagonal
    }

    @StringRes
    fun labelRes(alignment: VideoBookendAlignment): Int = when (alignment) {
        VideoBookendAlignment.LEFT -> R.string.vce_bookend_align_left
        VideoBookendAlignment.CENTER -> R.string.vce_bookend_align_center
        VideoBookendAlignment.RIGHT -> R.string.vce_bookend_align_right
    }

    @StringRes
    fun labelRes(font: VideoBookendFont): Int = when (font) {
        VideoBookendFont.TEMPLATE_DEFAULT -> R.string.vce_common_template_default
        VideoBookendFont.SYSTEM -> R.string.vce_bookend_font_system
        VideoBookendFont.ROUNDED -> R.string.vce_bookend_font_rounded
        VideoBookendFont.SERIF -> R.string.vce_bookend_font_serif
        VideoBookendFont.MONOSPACED -> R.string.vce_bookend_font_monospaced
    }

    fun label(context: Context, transition: VideoTransition): String = context.getString(labelRes(transition))
    fun label(context: Context, template: VideoBookendTemplate): String = context.getString(labelRes(template))
    fun label(context: Context, layout: VideoBookendLayout): String = context.getString(labelRes(layout))
    fun label(context: Context, effect: VideoBookendEffect): String = context.getString(labelRes(effect))
    fun label(context: Context, background: VideoBookendBackground): String = context.getString(labelRes(background))
    fun label(context: Context, gradient: VideoBookendGradient): String = context.getString(labelRes(gradient))
    fun label(context: Context, alignment: VideoBookendAlignment): String = context.getString(labelRes(alignment))
    fun label(context: Context, font: VideoBookendFont): String = context.getString(labelRes(font))
}
