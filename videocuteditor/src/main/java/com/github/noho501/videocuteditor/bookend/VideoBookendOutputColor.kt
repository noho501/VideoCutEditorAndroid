package com.github.noho501.videocuteditor.bookend

/**
 * Color metadata carried from the source video into rendered Intro/Outro clips
 * (mirroring iOS `VideoBookendOutputColor`).
 *
 * Values match Android `MediaFormat.COLOR_*` integer constants so this model remains
 * pure-Kotlin and directly testable on the JVM.
 */
data class VideoBookendOutputColor(
    val colorStandard: Int = COLOR_STANDARD_BT709,
    val colorTransfer: Int = COLOR_TRANSFER_SDR_VIDEO,
    val colorRange: Int = COLOR_RANGE_LIMITED,
) {
    val isHdr: Boolean
        get() = colorTransfer == COLOR_TRANSFER_HLG || colorTransfer == COLOR_TRANSFER_ST2084

    companion object {
        const val COLOR_STANDARD_BT709 = 1
        const val COLOR_STANDARD_BT2020 = 6
        const val COLOR_TRANSFER_SDR_VIDEO = 3
        const val COLOR_TRANSFER_ST2084 = 6
        const val COLOR_TRANSFER_HLG = 7
        const val COLOR_RANGE_FULL = 1
        const val COLOR_RANGE_LIMITED = 2

        val SDR_BT709 = VideoBookendOutputColor()
    }
}
