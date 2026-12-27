package com.kyros.browser.nuvio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.kyros.browser.AudioBoostController
import com.kyros.browser.PreferencesStore
import com.kyros.browser.R

/**
 * Clean, lightweight Media3 ExoPlayer screen for Nuvio streams.
 * Supports D-pad Left/Right 10s seek, OK play/pause, Kyros audio presets,
 * automatic Continue Watching progress saving, and external player fallback.
 */
@OptIn(UnstableApi::class)
class NuvioPlayerActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_TYPE = "type"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_POSTER = "poster"
        private const val EXTRA_STREAM_URL = "stream_url"
        private const val EXTRA_EP_ID = "ep_id"
        private const val EXTRA_EP_LABEL = "ep_label"
        private const val EXTRA_START_MS = "start_ms"
        private const val EXTRA_HEADERS_JSON = "headers_json"

        fun createIntent(
            context: Context,
            id: String,
            type: String,
            title: String,
            posterUrl: String,
            streamUrl: String,
            episodeId: String = "",
            episodeLabel: String = "",
            startPosMs: Long = 0L,
            requestHeaders: Map<String, String> = emptyMap()
        ): Intent = Intent(context, NuvioPlayerActivity::class.java).apply {
            putExtra(EXTRA_ID, id)
            putExtra(EXTRA_TYPE, type)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_POSTER, posterUrl)
            putExtra(EXTRA_STREAM_URL, streamUrl)
            putExtra(EXTRA_EP_ID, episodeId)
            putExtra(EXTRA_EP_LABEL, episodeLabel)
            putExtra(EXTRA_START_MS, startPosMs)
            if (requestHeaders.isNotEmpty()) {
                putExtra(EXTRA_HEADERS_JSON, org.json.JSONObject(requestHeaders).toString())
            }
        }
    }

    private lateinit var playerView: PlayerView
    private lateinit var topOverlay: View
    private lateinit var store: NuvioStore
    private var player: ExoPlayer? = null

    private var mediaId = ""
    private var mediaType = "movie"
    private var mediaTitle = ""
    private var posterUrl = ""
    private var streamUrl = ""
    private var episodeId = ""
    private var episodeLabel = ""
    private var startPosMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_nuvio_player)

        store = NuvioStore(this)

        mediaId = intent.getStringExtra(EXTRA_ID) ?: ""
        mediaType = intent.getStringExtra(EXTRA_TYPE) ?: "movie"
        mediaTitle = intent.getStringExtra(EXTRA_TITLE) ?: "Nuvio Stream"
        posterUrl = intent.getStringExtra(EXTRA_POSTER) ?: ""
        streamUrl = intent.getStringExtra(EXTRA_STREAM_URL) ?: ""
        episodeId = intent.getStringExtra(EXTRA_EP_ID) ?: ""
        episodeLabel = intent.getStringExtra(EXTRA_EP_LABEL) ?: ""
        startPosMs = intent.getLongExtra(EXTRA_START_MS, 0L)

        if (!streamUrl.startsWith("https://", ignoreCase = true)) {
            Toast.makeText(this, "Only HTTPS streams are supported", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        playerView = findViewById(R.id.nuvioPlayerView)
        topOverlay = findViewById(R.id.playerTopOverlay)
        findViewById<TextView>(R.id.tvPlayerTitle).text =
            if (episodeLabel.isNotBlank()) "$mediaTitle  ·  $episodeLabel" else mediaTitle

        findViewById<View>(R.id.btnPlayerBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnPlayerExternal).setOnClickListener { openExternal() }

        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { vis ->
                topOverlay.visibility = vis
            }
        )

        val headersMap = mutableMapOf<String, String>()
        intent.getStringExtra(EXTRA_HEADERS_JSON)?.let { raw ->
            try {
                val obj = org.json.JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    headersMap[k] = obj.optString(k, "")
                }
            } catch (_: Exception) {
            }
        }

        val ua = headersMap["User-Agent"]
            ?: headersMap["user-agent"]
            ?: "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        val speeds = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f, 0.75f)
        var speedIdx = 0
        val btnSpeed = findViewById<TextView>(R.id.btnPlayerSpeed)
        btnSpeed.setOnClickListener {
            speedIdx = (speedIdx + 1) % speeds.size
            val s = speeds[speedIdx]
            player?.setPlaybackSpeed(s)
            btnSpeed.text = "${s}x"
        }

        val aspects = arrayOf(
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL to "Fill",
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom"
        )
        var aspectIdx = 0
        val btnAspect = findViewById<TextView>(R.id.btnPlayerAspect)
        btnAspect.setOnClickListener {
            aspectIdx = (aspectIdx + 1) % aspects.size
            playerView.resizeMode = aspects[aspectIdx].first
            btnAspect.text = aspects[aspectIdx].second
        }

        val httpFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12_000)
            .setReadTimeoutMs(18_000)
            .apply {
                if (headersMap.isNotEmpty()) setDefaultRequestProperties(headersMap)
            }

        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 40_000, 1_500, 3_500)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val renderersFactory = androidx.media3.exoplayer.DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)

        val exo = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(httpFactory))
            .setLoadControl(loadControl)
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .build()
        player = exo
        playerView.player = exo
        exo.setMediaItem(MediaItem.fromUri(streamUrl))
        if (startPosMs > 3000L) {
            exo.seekTo(startPosMs)
        }
        var retryCount = 0
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val isNetworkError = error.errorCodeName.startsWith("ERROR_CODE_IO")
                if (isNetworkError && retryCount < 2) {
                    retryCount++
                    val resumePos = exo.currentPosition.coerceAtLeast(0L)
                    Toast.makeText(
                        this@NuvioPlayerActivity,
                        "Reconnecting stream ($retryCount/2)…",
                        Toast.LENGTH_SHORT
                    ).show()
                    exo.seekTo(resumePos)
                    exo.prepare()
                    exo.playWhenReady = true
                    return
                }
                Toast.makeText(
                    this@NuvioPlayerActivity,
                    "Playback error (${error.errorCodeName}) — try another stream or External Player",
                    Toast.LENGTH_LONG
                ).show()
            }
        })
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun seekBy(deltaMs: Long) {
        val exo = player ?: return
        val target = exo.currentPosition + deltaMs
        val clamped = if (exo.duration > 0L) {
            target.coerceIn(0L, exo.duration)
        } else {
            target.coerceAtLeast(0L)
        }
        exo.seekTo(clamped)
        playerView.showController()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val exo = player
        if (exo != null && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    seekBy(10_000L)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    seekBy(-10_000L)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (exo.isPlaying) exo.pause() else exo.play()
                    playerView.showController()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!playerView.isControllerFullyVisible) {
                        seekBy(10_000L)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (!playerView.isControllerFullyVisible) {
                        seekBy(-10_000L)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!playerView.isControllerFullyVisible) {
                        if (exo.isPlaying) exo.pause() else exo.play()
                        playerView.showController()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun openExternal() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(streamUrl), "video/*")
            })
        } catch (_: Exception) {
            Toast.makeText(this, "No external player app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveProgress() {
        val exo = player ?: return
        if (mediaId.isBlank() || streamUrl.isBlank()) return
        val pos = exo.currentPosition.coerceAtLeast(0L)
        val dur = exo.duration.coerceAtLeast(0L)
        store.saveWatchProgress(
            NuvioWatchEntry(
                id = mediaId,
                type = mediaType,
                title = mediaTitle,
                posterUrl = posterUrl,
                streamUrl = streamUrl,
                episodeId = episodeId,
                episodeLabel = episodeLabel,
                positionMs = pos,
                durationMs = dur
            )
        )
    }

    override fun onPause() {
        super.onPause()
        saveProgress()
        player?.pause()
    }

    override fun onDestroy() {
        saveProgress()
        player?.release()
        player = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }
}
