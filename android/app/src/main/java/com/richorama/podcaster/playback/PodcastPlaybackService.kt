package com.richorama.podcaster.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.richorama.podcaster.MainActivity
import com.richorama.podcaster.PodcasterApplication
import com.richorama.podcaster.R
import java.util.concurrent.Executors

class PodcastPlaybackService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private lateinit var mediaSession: MediaSession
    private val handler = Handler(Looper.getMainLooper())
    private val databaseExecutor = Executors.newSingleThreadExecutor()
    private var lastMediaId: String? = null
    private var lastDurationMs = C.TIME_UNSET
    private val rewindCommand = SessionCommand("com.richorama.podcaster.REWIND_30", Bundle.EMPTY)
    private val forwardCommand = SessionCommand("com.richorama.podcaster.FORWARD_30", Bundle.EMPTY)

    private val saveProgress = object : Runnable {
        override fun run() {
            persistProgress()
            handler.postDelayed(this, 5_000)
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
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
            .setSeekBackIncrementMs(30_000)
            .setSeekForwardIncrementMs(30_000)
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
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult =
                    MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                        .setAvailableSessionCommands(
                            MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                                .add(rewindCommand)
                                .add(forwardCommand)
                                .build()
                        )
                        .build()

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    val command = when (customCommand) {
                        rewindCommand -> Player.COMMAND_SEEK_BACK
                        forwardCommand -> Player.COMMAND_SEEK_FORWARD
                        else -> return super.onCustomCommand(session, controller, customCommand, args)
                    }
                    if (!player.isCommandAvailable(command)) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                    }
                    if (command == Player.COMMAND_SEEK_BACK) player.seekBack() else player.seekForward()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            })
            .setMediaButtonPreferences(listOf(
                CommandButton.Builder(CommandButton.ICON_SKIP_BACK_30)
                    .setDisplayName(getString(R.string.rewind_30_seconds))
                    .setSessionCommand(rewindCommand)
                    .setSlots(CommandButton.SLOT_BACK)
                    .build(),
                CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
                    .setDisplayName(getString(R.string.forward_30_seconds))
                    .setSessionCommand(forwardCommand)
                    .setSlots(CommandButton.SLOT_FORWARD)
                    .build()
            ))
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
