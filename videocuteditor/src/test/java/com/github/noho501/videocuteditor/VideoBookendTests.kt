package com.github.noho501.videocuteditor

import com.github.noho501.videocuteditor.bookend.BookendAnimationMath
import com.github.noho501.videocuteditor.bookend.VideoBookendOutputColor
import com.github.noho501.videocuteditor.bookend.VideoBookendSession
import com.github.noho501.videocuteditor.composition.BookendSlot
import com.github.noho501.videocuteditor.composition.BookendAudioProcessor
import com.github.noho501.videocuteditor.composition.TransitionScheduleCalculator
import com.github.noho501.videocuteditor.model.VideoBookendColor
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoBookendEffect
import com.github.noho501.videocuteditor.model.VideoBookendLayout
import com.github.noho501.videocuteditor.model.VideoBookendTemplate
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.model.VideoTransition
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.storage.VideoBookendJsonCodec
import com.github.noho501.videocuteditor.storage.VideoBookendPreferences
import com.github.noho501.videocuteditor.ui.VideoCutEditorViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/**
 * Unit tests covering Intro/Outro validation, JSON & preference persistence, session cache keys,
 * animation math, schedule hard-cut boundaries, bookend audio envelope, and ViewModel state.
 */
class VideoBookendTests {

    @Test
    fun bookendValidationClampsNonFiniteAndOutOfRangeValues() {
        val raw = VideoBookendConfiguration(
            duration = Double.NaN,
            animationDuration = 100.0,
            logoSize = -1.0,
            imageScale = 99.0,
            imagePositionX = -5.0,
            imagePositionY = 5.0,
            blur = Double.POSITIVE_INFINITY,
            darkOverlay = -0.5,
            audioVolume = Double.POSITIVE_INFINITY,
            audioFadeIn = 10.0,
            audioFadeOut = 10.0,
            audioFileExtension = "../mp3!",
        ).let { base ->
            base.copy(
                title = base.title.copy(fontSize = Double.NaN, weight = 9.0),
                subtitle = base.subtitle.copy(fontSize = 2.0, weight = -9.0),
            )
        }

        val validated = raw.validated()
        assertEquals(3.0, validated.duration, 0.0001)
        assertTrue(validated.animationDuration <= validated.duration / 2.0)
        assertEquals(0.08, validated.logoSize, 0.0001)
        assertEquals(3.0, validated.imageScale, 0.0001)
        assertEquals(-1.0, validated.imagePositionX, 0.0001)
        assertEquals(1.0, validated.imagePositionY, 0.0001)
        assertEquals(0.0, validated.blur, 0.0001)
        assertEquals(0.0, validated.darkOverlay, 0.0001)
        assertEquals(1.0, validated.audioVolume, 0.0001)
        assertEquals(1.5, validated.audioFadeIn, 0.0001)
        assertEquals(1.5, validated.audioFadeOut, 0.0001)
        assertEquals("mp3", validated.audioFileExtension)
        assertEquals(96.0, validated.title.fontSize, 0.0001)
        assertEquals(1.0, validated.title.weight, 0.0001)
        assertEquals(16.0, validated.subtitle.fontSize, 0.0001)
        assertEquals(-1.0, validated.subtitle.weight, 0.0001)
    }

    @Test
    fun bookendJsonRoundTripPreservesUnicodeAndBinaryBytes() {
        val original = VideoBookendConfiguration(
            template = VideoBookendTemplate.RETRO,
            duration = 4.5,
            logoData = byteArrayOf(0, 1, 2, 3, 127, -128),
            audioData = byteArrayOf(10, 20, 30),
            audioFileExtension = "wav",
            primaryColor = VideoBookendColor(0.2, 0.4, 0.6, 1.0),
        ).let { base ->
            base.copy(
                title = base.title.copy(text = "Vô địch • 日本語 • العربية"),
                subtitle = base.subtitle.copy(text = "Chung kết 2026"),
            )
        }.validated()

        // Value semantics: modifying a draft copy must not mutate original.
        val draft = original.copy(duration = 6.0, title = original.title.copy(text = "Changed"))
        assertNotEquals(original, draft)
        assertEquals(4.5, original.duration, 0.0001)

        val encoded = VideoBookendJsonCodec.encode(original)
        val decoded = VideoBookendJsonCodec.decode(encoded)
        assertEquals(original, decoded)
        assertNull(VideoBookendJsonCodec.decode(VideoBookendJsonCodec.encode(null)))
    }

    @Test
    fun preferencesPersistConfigurationAndExplicitRemoval() {
        val tempDir = Files.createTempDirectory("bookend-prefs-test").toFile()
        try {
            val config = VideoBookendConfiguration(template = VideoBookendTemplate.CHAMPIONSHIP)
                .copy(duration = 5.0)
            VideoBookendPreferences.saveToDirectory(tempDir, config, isIntro = true)
            assertEquals(config.validated(), VideoBookendPreferences.loadFromDirectory(tempDir, isIntro = true))

            // Saving null records explicit removal.
            VideoBookendPreferences.saveToDirectory(tempDir, null, isIntro = true)
            assertNull(VideoBookendPreferences.loadFromDirectory(tempDir, isIntro = true))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun sessionCacheKeyIgnoresAudioChangesAndInvalidatesOnVisualOrOutputChanges() {
        val base = VideoBookendConfiguration(template = VideoBookendTemplate.BROADCAST)
        val withAudio = base.copy(
            audioData = byteArrayOf(1, 2, 3, 4),
            audioVolume = 0.4,
            audioFadeIn = 0.5,
            audioFadeOut = 0.8,
        )
        val changedTitle = base.copy(title = base.title.copy(text = "Updated"))

        val keyBase = VideoBookendSession.makeCacheKey(base, 1920, 1080, 30.0, VideoBookendOutputColor.SDR_BT709)
        val keyAudio = VideoBookendSession.makeCacheKey(withAudio, 1920, 1080, 30.0, VideoBookendOutputColor.SDR_BT709)
        val keyTitle = VideoBookendSession.makeCacheKey(changedTitle, 1920, 1080, 30.0, VideoBookendOutputColor.SDR_BT709)
        val keyRes = VideoBookendSession.makeCacheKey(base, 1280, 720, 30.0, VideoBookendOutputColor.SDR_BT709)

        assertEquals(keyBase, keyAudio)
        assertNotEquals(keyBase, keyTitle)
        assertNotEquals(keyBase, keyRes)
    }

    @Test
    fun scheduleKeepsHardCutsAtBookendBoundariesWhilePreservingCutTransitions() {
        val cuts = listOf(
            VideoCut(2.0, 7.0),
            VideoCut(10.0, 15.0),
        )
        val settings = VideoTransitionSettings.create(VideoTransition.FADE, durationSec = 1.0)

        val schedule = TransitionScheduleCalculator.buildWithBookends(
            cuts = cuts,
            settings = settings,
            introDurationSec = 3.0,
            outroDurationSec = 2.0,
        )

        assertEquals(4, schedule.clips.size)
        assertEquals(BookendSlot.INTRO, schedule.clips[0].bookendSlot)
        assertEquals(BookendSlot.NONE, schedule.clips[1].bookendSlot)
        assertEquals(BookendSlot.NONE, schedule.clips[2].bookendSlot)
        assertEquals(BookendSlot.OUTRO, schedule.clips[3].bookendSlot)

        // Only 1 transition window: strictly between Cut 0 and Cut 1.
        assertEquals(1, schedule.windows.size)
        assertEquals(0L, schedule.clips[0].outgoingOverlapUs)
        assertEquals(0L, schedule.clips[1].incomingOverlapUs)
        assertEquals(1_000_000L, schedule.clips[1].outgoingOverlapUs)
        assertEquals(1_000_000L, schedule.clips[2].incomingOverlapUs)
        assertEquals(0L, schedule.clips[2].outgoingOverlapUs)
        assertEquals(0L, schedule.clips[3].incomingOverlapUs)

        // Total duration: 3s (intro) + (5s + 5s - 1s overlap) + 2s (outro) = 14s.
        assertEquals(14_000_000L, schedule.totalDurationUs)
    }

    @Test
    fun animationMathMatchesTemplateDefaultsAndAndroidYDownSlideDirections() {
        assertEquals(
            VideoBookendLayout.LEFT,
            BookendAnimationMath.resolveLayout(VideoBookendTemplate.BROADCAST, VideoBookendLayout.TEMPLATE_DEFAULT),
        )
        assertEquals(
            VideoBookendLayout.BELOW,
            BookendAnimationMath.resolveLayout(VideoBookendTemplate.RETRO, VideoBookendLayout.TEMPLATE_DEFAULT),
        )
        assertEquals(
            VideoBookendEffect.GLITCH,
            BookendAnimationMath.resolveEffect(VideoBookendTemplate.ENERGY, VideoBookendEffect.TEMPLATE_DEFAULT),
        )
        assertEquals(700, BookendAnimationMath.toAndroidFontWeight(0.6))
        assertEquals(400, BookendAnimationMath.toAndroidFontWeight(0.0))

        // Slide Up enters from below (+Y on Android Y-down Canvas) moving toward 0.
        val slideUp = VideoBookendConfiguration(
            duration = 3.0,
            entrance = VideoBookendEffect.SLIDE_UP,
            animationDuration = 0.6,
        )
        val slideUpStart = BookendAnimationMath.evaluateLayerTransform(slideUp, 0.0, 0, 1920f, 1080f)
        val slideUpMid = BookendAnimationMath.evaluateLayerTransform(slideUp, 1.5, 0, 1920f, 1080f)
        assertTrue(slideUpStart.translationY > 0f)
        assertEquals(0f, slideUpMid.translationY, 0.001f)
        assertEquals(1f, slideUpMid.alpha, 0.001f)

        // Slide Down enters from above (-Y on Android Y-down Canvas).
        val slideDown = slideUp.copy(entrance = VideoBookendEffect.SLIDE_DOWN)
        val slideDownStart = BookendAnimationMath.evaluateLayerTransform(slideDown, 0.0, 0, 1920f, 1080f)
        assertTrue(slideDownStart.translationY < 0f)
    }

    @Test
    fun bookendAudioProcessorAppliesVolumeAndLinearFadeEnvelope() {
        val processor = BookendAudioProcessor(
            audioDurationUs = 4_000_000L,
            volume = 0.8f,
            fadeInUs = 1_000_000L,
            fadeOutUs = 1_000_000L,
        )
        val sr = 48_000
        assertEquals(0f, processor.gainForFrame(0L, sr), 0.01f)
        assertEquals(0.4f, processor.gainForFrame(24_000L, sr), 0.01f) // 0.5s -> half of 0.8
        assertEquals(0.8f, processor.gainForFrame(96_000L, sr), 0.01f) // 2.0s -> steady 0.8
        assertEquals(0.4f, processor.gainForFrame(168_000L, sr), 0.01f) // 3.5s -> half fade out
        assertEquals(0f, processor.gainForFrame(192_000L, sr), 0.01f) // 4.0s -> 0
    }

    @Test
    fun viewModelBookendChangesNeverAlterCutTimestamps() {
        val vm = VideoCutEditorViewModel()
        val initialCuts = listOf(VideoCut(4.0, 9.0), VideoCut(12.0, 18.0))
        vm.initializeIfNeeded(initialCuts, durationSec = 30.0)
        vm.initializeBookendsIfNeeded(
            introEnabled = true,
            outroEnabled = false,
            initialIntro = VideoBookendConfiguration(template = VideoBookendTemplate.ENERGY),
            initialOutro = VideoBookendConfiguration(template = VideoBookendTemplate.MINIMAL),
        )

        // Disabled outro returns null for active configuration.
        assertTrue(vm.introEnabled)
        assertFalse(vm.outroEnabled)
        assertNull(vm.activeOutroConfiguration)

        // Removing intro preserves all cut timestamps unchanged.
        vm.setIntroConfiguration(null)
        assertNull(vm.activeIntroConfiguration)
        assertEquals(initialCuts, vm.cuts)
    }
}
