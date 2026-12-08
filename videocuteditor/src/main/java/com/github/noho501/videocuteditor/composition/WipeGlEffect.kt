package com.github.noho501.videocuteditor.composition

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.github.noho501.videocuteditor.model.VideoTransition

/**
 * Custom OpenGL ES shader effect that horizontally masks the top track during Wipe transitions.
 */
@OptIn(UnstableApi::class)
internal class WipeGlEffect(
    private val clip: ScheduledClip,
    private val transition: VideoTransition,
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return WipeGlShaderProgram(clip, transition, useHdr)
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean {
        return transition != VideoTransition.WIPE || clip.trackIndex != TransitionFrameCalculator.TOP_TRACK_INDEX
    }
}

@OptIn(UnstableApi::class)
private class WipeGlShaderProgram(
    private val clip: ScheduledClip,
    private val transition: VideoTransition,
    useHdr: Boolean,
) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity = */ 1) {

    private val glProgram: GlProgram = try {
        GlProgram(VERTEX_SHADER, FRAGMENT_SHADER).apply {
            setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        }
    } catch (error: Exception) {
        throw VideoFrameProcessingException(error)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size = Size(inputWidth, inputHeight)

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val (minX, maxX) = TransitionFrameCalculator.evaluateCompositionWipeBounds(
                clip = clip,
                transition = transition,
                compositionTimeUs = presentationTimeUs,
            )
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            glProgram.setFloatUniform("uMinX", minX)
            glProgram.setFloatUniform("uMaxX", maxX)
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (error: Exception) {
            throw VideoFrameProcessingException(error, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            glProgram.delete()
        } catch (error: Exception) {
            throw VideoFrameProcessingException(error)
        }
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aFramePosition;
            varying vec2 vTexSamplingCoord;
            void main() {
                gl_Position = aFramePosition;
                vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
            }
        """

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform float uMinX;
            uniform float uMaxX;
            varying vec2 vTexSamplingCoord;
            void main() {
                if (vTexSamplingCoord.x < uMinX || vTexSamplingCoord.x > uMaxX) {
                    gl_FragColor = vec4(0.0, 0.0, 0.0, 0.0);
                } else {
                    gl_FragColor = texture2D(uTexSampler, vTexSamplingCoord);
                }
            }
        """
    }
}
