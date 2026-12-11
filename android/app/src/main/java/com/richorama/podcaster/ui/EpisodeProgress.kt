package com.richorama.podcaster.ui

import com.richorama.podcaster.model.Episode

internal data class LivePlayback(
    val episodeId: String,
    val positionMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
    val isEnded: Boolean,
)

internal data class EpisodeProgress(val label: String, val percent: Int?)

internal fun episodeProgress(episode: Episode, live: LivePlayback?): EpisodeProgress {
    val current = live?.takeIf { it.episodeId == episode.id }
    val position = current?.positionMs ?: episode.playbackPositionMs
    val duration = current?.durationMs?.takeIf { it > 0 }
        ?: episode.durationSeconds.takeIf { it > 0 }?.times(1000)
    val completed = current?.isEnded ?: episode.completed
    val percent = when {
        completed -> 100
        duration != null && position > 0 -> (position.toDouble() / duration * 100).toInt().coerceIn(0, 100)
        else -> null
    }
    val label = when {
        completed -> "Played"
        current?.isPlaying == true -> "Playing"
        position > 0 || episode.lastPlayed != null -> "In progress"
        else -> "New"
    }
    return EpisodeProgress(label, percent)
}
