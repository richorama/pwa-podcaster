package com.richorama.podcaster.ui

import com.richorama.podcaster.model.DownloadState
import com.richorama.podcaster.model.Episode
import org.junit.Assert.assertEquals
import org.junit.Test

class EpisodeProgressTest {
    private val episode = Episode(
        id = "episode", podcastId = "podcast", podcastTitle = "Podcast",
        title = "Episode", description = "", audioUrl = "", publishedAt = 0,
        durationSeconds = 100, localPath = null, downloadState = DownloadState.NONE,
        playbackPositionMs = 0, completed = false, lastPlayed = null,
    )

    @Test fun distinguishesNewInProgressAndPlayed() {
        assertEquals(EpisodeProgress("New", null), episodeProgress(episode, null))
        assertEquals(
            EpisodeProgress("In progress", 25),
            episodeProgress(episode.copy(playbackPositionMs = 25_000, lastPlayed = 1), null)
        )
        assertEquals(EpisodeProgress("Played", 100), episodeProgress(episode.copy(completed = true), null))
    }

    @Test fun livePositionOverridesStaleSavedPosition() {
        val saved = episode.copy(playbackPositionMs = 10_000, lastPlayed = 1)
        assertEquals(
            EpisodeProgress("Playing", 60),
            episodeProgress(saved, LivePlayback("episode", 60_000, 100_000, true, false))
        )
        assertEquals(
            EpisodeProgress("In progress", 60),
            episodeProgress(saved, LivePlayback("episode", 60_000, -1, false, false))
        )
        assertEquals(
            EpisodeProgress("In progress", 10),
            episodeProgress(saved, LivePlayback("other", 60_000, 100_000, true, false))
        )
    }

    @Test fun unknownDurationAndCompletedPlaybackRemainReadable() {
        val unknown = episode.copy(durationSeconds = 0, playbackPositionMs = 1_000, lastPlayed = 1)
        assertEquals(EpisodeProgress("In progress", null), episodeProgress(unknown, null))
        assertEquals(
            EpisodeProgress("In progress", 99),
            episodeProgress(episode, LivePlayback("episode", 99_000, 100_000, false, false))
        )
        assertEquals(
            EpisodeProgress("Played", 100),
            episodeProgress(episode, LivePlayback("episode", 100_000, 100_000, false, true))
        )
    }
}
