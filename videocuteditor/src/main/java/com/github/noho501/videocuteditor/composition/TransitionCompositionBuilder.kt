package com.github.noho501.videocuteditor.composition

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.github.noho501.videocuteditor.bookend.PreparedBookendClip
import com.github.noho501.videocuteditor.bookend.PreparedBookends
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransition
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.storage.VideoMetadata
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Result of building a Media3 [Composition] shared by both real-time preview and MP4 export.
 */
@OptIn(UnstableApi::class)
internal data class BuiltComposition(
    val composition: Composition,
    val schedule: TransitionSchedule,
)

/**
 * Builds a single-pass Media3 [Composition] directly from source clip time ranges
 * plus optional pre-rendered Intro and Outro bookend clips, using two interleaved tracks
 * with gaps when transitions are enabled between highlight cuts.
 */
@OptIn(UnstableApi::class)
internal object TransitionCompositionBuilder {

    fun build(
        sourceUri: Uri,
        cuts: List<VideoCut>,
        settings: VideoTransitionSettings,
        metadata: VideoMetadata,
        bookends: PreparedBookends = PreparedBookends(),
    ): BuiltComposition {
        require(cuts.isNotEmpty()) { "There are no clips to compose." }
        require(metadata.hasVideo) { "The source video doesn't contain a video track." }

        val schedule = TransitionScheduleCalculator.buildWithBookends(
            cuts = cuts,
            settings = settings,
            introDurationSec = bookends.intro?.durationSec,
            outroDurationSec = bookends.outro?.durationSec,
        )
        val useTwoTracks = settings.transition != VideoTransition.NONE && cuts.size > 1
        val sourceDurationUs = (metadata.durationSec * MICROS_PER_SECOND).roundToLong()
        val hasBookendAudio = bookends.intro?.audioFile != null || bookends.outro?.audioFile != null
        val forceAudioTrack = metadata.hasAudio || hasBookendAudio

        val sequences = mutableListOf<EditedMediaItemSequence>()
        if (useTwoTracks) {
            sequences += buildTrackSequence(
                sourceUri = sourceUri,
                schedule = schedule,
                trackIndex = 0,
                sourceHasAudio = metadata.hasAudio,
                forceAudioTrack = forceAudioTrack,
                sourceDurationUs = sourceDurationUs,
                bookends = bookends,
            )
            sequences += buildTrackSequence(
                sourceUri = sourceUri,
                schedule = schedule,
                trackIndex = 1,
                sourceHasAudio = metadata.hasAudio,
                forceAudioTrack = forceAudioTrack,
                sourceDurationUs = sourceDurationUs,
                bookends = bookends,
            )
        } else {
            sequences += buildSingleSequence(
                sourceUri = sourceUri,
                schedule = schedule,
                sourceHasAudio = metadata.hasAudio,
                forceAudioTrack = forceAudioTrack,
                sourceDurationUs = sourceDurationUs,
                bookends = bookends,
            )
        }

        if (hasBookendAudio) {
            sequences += buildBookendAudioSequence(schedule, bookends)
        }

        val compositionBuilder = Composition.Builder(sequences)
        if (useTwoTracks) {
            // DefaultVideoCompositor requires uniform SDR ColorInfo across video and gap tracks.
            compositionBuilder.setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            compositionBuilder.setVideoCompositorSettings(
                TransitionVideoCompositorSettings(
                    schedule = schedule,
                    fallbackWidth = ensureEvenDimension(metadata.displayWidth),
                    fallbackHeight = ensureEvenDimension(metadata.displayHeight),
                )
            )
        } else if (bookends.intro != null || bookends.outro != null) {
            // Ensure uniform color handling if source is HDR and device fell back to SDR bookend encode.
            if (!metadata.colorInfo.isHdr) {
                compositionBuilder.setHdrMode(Composition.HDR_MODE_KEEP_HDR)
            }
        }

        return BuiltComposition(
            composition = compositionBuilder.build(),
            schedule = schedule,
        )
    }

    private fun buildSingleSequence(
        sourceUri: Uri,
        schedule: TransitionSchedule,
        sourceHasAudio: Boolean,
        forceAudioTrack: Boolean,
        sourceDurationUs: Long,
        bookends: PreparedBookends,
    ): EditedMediaItemSequence {
        val builder = EditedMediaItemSequence.Builder()
        if (forceAudioTrack) {
            builder.experimentalSetForceAudioTrack(true)
        }
        for (clip in schedule.clips) {
            builder.addItem(
                makeVideoItemForClip(
                    sourceUri = sourceUri,
                    clip = clip,
                    transition = VideoTransition.NONE,
                    sourceHasAudio = sourceHasAudio,
                    sourceDurationUs = sourceDurationUs,
                    bookends = bookends,
                )
            )
        }
        return builder.build()
    }

    private fun buildTrackSequence(
        sourceUri: Uri,
        schedule: TransitionSchedule,
        trackIndex: Int,
        sourceHasAudio: Boolean,
        forceAudioTrack: Boolean,
        sourceDurationUs: Long,
        bookends: PreparedBookends,
    ): EditedMediaItemSequence {
        val builder = EditedMediaItemSequence.Builder()
        if (forceAudioTrack) {
            // Keep silent gap fillers and silent bookend clips aligned with the audio graph during export.
            builder.experimentalSetForceAudioTrack(true)
        }

        var cursorUs = 0L
        val trackClips = schedule.clips.filter { it.trackIndex == trackIndex }
        for (clip in trackClips) {
            val gapUs = clip.timelineStartUs - cursorUs
            if (gapUs > 0L) {
                appendSilentVideoGap(builder, sourceUri, gapUs, sourceDurationUs, sourceHasAudio)
            }
            builder.addItem(
                makeVideoItemForClip(
                    sourceUri = sourceUri,
                    clip = clip,
                    transition = schedule.transition,
                    sourceHasAudio = sourceHasAudio,
                    sourceDurationUs = sourceDurationUs,
                    bookends = bookends,
                )
            )
            cursorUs = clip.timelineEndUs
        }

        val trailingGapUs = schedule.totalDurationUs - cursorUs
        if (trailingGapUs > 0L) {
            appendSilentVideoGap(builder, sourceUri, trailingGapUs, sourceDurationUs, sourceHasAudio)
        }
        return builder.build()
    }

    private fun buildBookendAudioSequence(
        schedule: TransitionSchedule,
        bookends: PreparedBookends,
    ): EditedMediaItemSequence {
        val builder = EditedMediaItemSequence.Builder()
            .experimentalSetForceAudioTrack(true)

        val introClip = schedule.clips.firstOrNull { it.bookendSlot == BookendSlot.INTRO }
        val outroClip = schedule.clips.firstOrNull { it.bookendSlot == BookendSlot.OUTRO }

        val introDurationUs = introClip?.durationUs ?: 0L
        val outroDurationUs = outroClip?.durationUs ?: 0L
        val cutsSpanUs = (schedule.totalDurationUs - introDurationUs - outroDurationUs).coerceAtLeast(0L)

        if (introDurationUs > 0L) {
            appendBookendAudioOrGap(builder, bookends.intro, introDurationUs)
        }
        if (cutsSpanUs > 0L) {
            builder.addGap(cutsSpanUs)
        }
        if (outroDurationUs > 0L) {
            appendBookendAudioOrGap(builder, bookends.outro, outroDurationUs)
        }
        return builder.build()
    }

    private fun appendBookendAudioOrGap(
        builder: EditedMediaItemSequence.Builder,
        bookend: PreparedBookendClip?,
        slotDurationUs: Long,
    ) {
        val audioFile = bookend?.audioFile
        if (bookend == null || audioFile == null || !audioFile.exists() || bookend.audioDurationUs <= 0L) {
            builder.addGap(slotDurationUs)
            return
        }
        val playUs = min(bookend.audioDurationUs, slotDurationUs).coerceAtLeast(1L)
        val fadeInUs = (bookend.audioFadeInSec * MICROS_PER_SECOND).roundToLong()
        val fadeOutUs = (bookend.audioFadeOutSec * MICROS_PER_SECOND).roundToLong()

        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(audioFile))
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionUs(0L)
                    .setEndPositionUs(playUs)
                    .build()
            )
            .build()

        val processor = BookendAudioProcessor(
            audioDurationUs = playUs,
            volume = bookend.audioVolume,
            fadeInUs = fadeInUs,
            fadeOutUs = fadeOutUs,
        )
        builder.addItem(
            EditedMediaItem.Builder(mediaItem)
                .setDurationUs(max(bookend.audioDurationUs, playUs))
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(processor), emptyList()))
                .build()
        )
        val trailingSilenceUs = slotDurationUs - playUs
        if (trailingSilenceUs > 0L) {
            builder.addGap(trailingSilenceUs)
        }
    }

    private fun makeVideoItemForClip(
        sourceUri: Uri,
        clip: ScheduledClip,
        transition: VideoTransition,
        sourceHasAudio: Boolean,
        sourceDurationUs: Long,
        bookends: PreparedBookends,
    ): EditedMediaItem {
        return when (clip.bookendSlot) {
            BookendSlot.INTRO -> makeBookendVideoItem(requireNotNull(bookends.intro), clip)
            BookendSlot.OUTRO -> makeBookendVideoItem(requireNotNull(bookends.outro), clip)
            BookendSlot.NONE -> makeSourceCutItem(
                sourceUri = sourceUri,
                clip = clip,
                transition = transition,
                hasAudio = sourceHasAudio,
                sourceDurationUs = sourceDurationUs,
            )
        }
    }

    private fun makeBookendVideoItem(
        bookend: PreparedBookendClip,
        clip: ScheduledClip,
    ): EditedMediaItem {
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(bookend.videoFile))
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionUs(0L)
                    .setEndPositionUs(clip.durationUs)
                    .build()
            )
            .build()
        return EditedMediaItem.Builder(mediaItem)
            .setDurationUs(clip.durationUs)
            .setRemoveAudio(true)
            .build()
    }

    /**
     * Fills inactive track intervals with silent video slices from [sourceUri] instead of
     * `addGap()`, ensuring DefaultVideoCompositor always receives matching-format frames on
     * both tracks in both CompositionPlayer and Transformer while rendering them at alpha 0.
     */
    private fun appendSilentVideoGap(
        builder: EditedMediaItemSequence.Builder,
        sourceUri: Uri,
        totalGapUs: Long,
        sourceDurationUs: Long,
        hasAudio: Boolean,
    ) {
        val safeSourceDurationUs = sourceDurationUs.coerceAtLeast(1L)
        var remainingUs = totalGapUs
        while (remainingUs > 0L) {
            val chunkUs = remainingUs.coerceAtMost(safeSourceDurationUs)
            val mediaItem = MediaItem.Builder()
                .setUri(sourceUri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionUs(0L)
                        .setEndPositionUs(chunkUs)
                        .build()
                )
                .build()

            val audioProcessors = if (hasAudio) listOf(MuteAudioProcessor()) else emptyList()
            builder.addItem(
                EditedMediaItem.Builder(mediaItem)
                    .setDurationUs(safeSourceDurationUs)
                    .setRemoveAudio(!hasAudio)
                    .setEffects(Effects(audioProcessors, emptyList()))
                    .build()
            )
            remainingUs -= chunkUs
        }
    }

    private fun makeSourceCutItem(
        sourceUri: Uri,
        clip: ScheduledClip,
        transition: VideoTransition,
        hasAudio: Boolean,
        sourceDurationUs: Long,
    ): EditedMediaItem {
        val mediaItem = MediaItem.Builder()
            .setUri(sourceUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionUs(clip.sourceStartUs)
                    .setEndPositionUs(clip.sourceEndUs)
                    .build()
            )
            .build()

        val audioProcessors = mutableListOf<AudioProcessor>()
        if (hasAudio && (clip.incomingOverlapUs > 0L || clip.outgoingOverlapUs > 0L)) {
            audioProcessors += TransitionAudioProcessor(
                clipDurationUs = clip.durationUs,
                incomingOverlapUs = clip.incomingOverlapUs,
                outgoingOverlapUs = clip.outgoingOverlapUs,
            )
        }

        val videoEffects = mutableListOf<Effect>()
        if (transition == VideoTransition.WIPE && clip.trackIndex == TransitionFrameCalculator.TOP_TRACK_INDEX) {
            videoEffects += WipeGlEffect(clip = clip, transition = transition)
        }

        // CompositionPlayer requires durationUs >= clippingConfiguration.endPositionUs upfront.
        val itemDurationUs = max(sourceDurationUs, clip.sourceEndUs).coerceAtLeast(1L)

        return EditedMediaItem.Builder(mediaItem)
            .setDurationUs(itemDurationUs)
            .setRemoveAudio(!hasAudio)
            .setEffects(Effects(audioProcessors, videoEffects))
            .build()
    }

    private fun ensureEvenDimension(size: Int): Int {
        val clamped = size.coerceAtLeast(2)
        return if (clamped % 2 == 0) clamped else clamped + 1
    }

    private const val MICROS_PER_SECOND = 1_000_000.0
}

@OptIn(UnstableApi::class)
private class TransitionVideoCompositorSettings(
    private val schedule: TransitionSchedule,
    private val fallbackWidth: Int,
    private val fallbackHeight: Int,
) : VideoCompositorSettings {

    override fun getOutputSize(inputSizes: List<Size>): Size {
        // Ignore 1x1 placeholder frames produced by video gap items.
        val valid = inputSizes.firstOrNull { it.width > 1 && it.height > 1 }
        val width = ensureEven(valid?.width ?: fallbackWidth)
        val height = ensureEven(valid?.height ?: fallbackHeight)
        return Size(width, height)
    }

    override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
        val state = TransitionFrameCalculator.evaluate(
            schedule = schedule,
            trackIndex = inputId,
            presentationTimeUs = presentationTimeUs,
        )
        val (backgroundAnchorX, overlayAnchorX) = TransitionFrameCalculator.computeOverlayAnchors(
            translationXFraction = state.translationXFraction,
            scale = state.scale,
        )
        return StaticOverlaySettings.Builder()
            .setAlphaScale(state.alpha.coerceAtLeast(0f))
            .setScale(state.scale, state.scale)
            .setOverlayFrameAnchor(overlayAnchorX, 0f)
            .setBackgroundFrameAnchor(backgroundAnchorX, 0f)
            .build()
    }

    private fun ensureEven(value: Int): Int {
        val clamped = value.coerceAtLeast(2)
        return if (clamped % 2 == 0) clamped else clamped + 1
    }
}
