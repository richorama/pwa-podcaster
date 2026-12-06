package com.richorama.podcaster.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.richorama.podcaster.PodcasterApplication
import com.richorama.podcaster.model.DownloadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class FeedRefreshWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as PodcasterApplication
        var failures = 0
        app.database.podcasts().forEach { podcast ->
            runCatching { app.repository.refresh(podcast.id) }
                .onSuccess { result ->
                    result.newEpisodeIds.take(3).forEach { episodeId ->
                        val episode = app.database.episode(episodeId) ?: return@forEach
                        if (episode.downloadState == DownloadState.NONE) {
                            app.database.updateDownload(episodeId, DownloadState.QUEUED)
                            EpisodeDownloadWorker.enqueue(applicationContext, episodeId)
                        }
                    }
                }
                .onFailure { failures++ }
        }
        if (failures > 0) Result.retry() else Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<FeedRefreshWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "podcast-feed-refresh",
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
