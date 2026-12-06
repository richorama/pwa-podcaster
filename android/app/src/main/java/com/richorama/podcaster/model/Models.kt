package com.richorama.podcaster.model

data class Podcast(
    val id: String,
    val rssUrl: String,
    val title: String,
    val description: String,
    val artworkUrl: String,
    val lastChecked: Long,
)

data class Episode(
    val id: String,
    val podcastId: String,
    val podcastTitle: String,
    val title: String,
    val description: String,
    val audioUrl: String,
    val publishedAt: Long,
    val durationSeconds: Long,
    val localPath: String?,
    val downloadState: DownloadState,
    val playbackPositionMs: Long,
    val completed: Boolean,
    val lastPlayed: Long?,
)

enum class DownloadState(val value: Int) {
    NONE(0),
    QUEUED(1),
    DOWNLOADING(2),
    DOWNLOADED(3),
    FAILED(4);

    companion object {
        fun from(value: Int): DownloadState =
            entries.firstOrNull { it.value == value } ?: NONE
    }
}
