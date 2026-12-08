package com.github.noho501.videocuteditor.demo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.databinding.DataBindingUtil
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.github.noho501.videocuteditor.demo.databinding.ActivityResultPlayerBinding
import java.io.File

/**
 * Full-screen player for reviewing the exported MP4 result in the demo app.
 */
class ResultPlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityResultPlayerBinding
    private var player: ExoPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = DataBindingUtil.setContentView(this, R.layout.activity_result_player)
        binding.onClose = View.OnClickListener { finish() }

        applyEdgeToEdgeInsets()

        val path = intent.getStringExtra(EXTRA_VIDEO_PATH)
        if (path.isNullOrBlank()) {
            finish()
            return
        }

        val exoPlayer = ExoPlayer.Builder(this).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
            prepare()
            playWhenReady = true
        }
        player = exoPlayer
        binding.resultPlayerView.player = exoPlayer
    }

    override fun onPause() {
        super.onPause()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        binding.resultPlayerView.player = null
        player?.release()
        player = null
    }

    private fun applyEdgeToEdgeInsets() {
        val baseMargin = (16f * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.resultRoot) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.closeResultButton.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = bars.top + baseMargin
                marginStart = bars.left + baseMargin
            }
            insets
        }
    }

    companion object {
        private const val EXTRA_VIDEO_PATH = "extra_video_path"

        fun createIntent(context: Context, file: File): Intent =
            Intent(context, ResultPlayerActivity::class.java).apply {
                putExtra(EXTRA_VIDEO_PATH, file.absolutePath)
            }
    }
}
