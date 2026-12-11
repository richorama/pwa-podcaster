package com.richorama.podcaster.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.richorama.podcaster.MainActivity
import com.richorama.podcaster.PodcasterApplication
import java.util.concurrent.Executors

class PodcastPlaybackService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private lateinit var mediaSession: MediaSession
    private val handler = Handler(Looper.getMainLooper())
    private val databaseExecutor = Executors.newSingleThreadExecutor()
    private var lastMediaId: String? = null
    private var lastDurationMs = C.TIME_UNSET

    private val saveProgress = object : Runnable {
        override fun run() {
            persistProgress()
            handler.postDelayed(this, 5_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (player.currentMediaItem?.mediaId != lastMediaId) {
                    lastMediaId = player.currentMediaItem?.mediaId
                    lastDurationMs = C.TIME_UNSET
                }
                if (player.duration > 0) lastDurationMs = player.duration
            }

            @androidx.annotation.OptIn(UnstableApi::class)
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                val oldId = oldPosition.mediaItem?.mediaId
                if (oldId != null && oldId != newPosition.mediaItem?.mediaId) {
                    persistProgress(
                        oldId, oldPosition.positionMs, lastDurationMs,
                        lastDurationMs > 0 && oldPosition.positionMs >= lastDurationMs
                    )
                } else if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    persistProgress()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    handler.removeCallbacks(saveProgress)
                    handler.post(saveProgress)
                } else {
                    handler.removeCallbacks(saveProgress)
                    persistProgress()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) persistProgress()
            }
        })

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(saveProgress)
        persistProgress()
        mediaSession.release()
        player.release()
        databaseExecutor.shutdown()
        super.onDestroy()
    }

    private fun persistProgress() {
        val mediaId = player.currentMediaItem?.mediaId.orEmpty()
        if (mediaId.isBlank()) return
        persistProgress(mediaId, player.currentPosition, player.duration, player.playbackState == Player.STATE_ENDED)
    }

    private fun persistProgress(mediaId: String, position: Long, duration: Long, completed: Boolean) {
        val database = (application as PodcasterApplication).database
        databaseExecutor.execute {
            database.updatePlayback(mediaId, position, duration, completed)
        }
    }
}
