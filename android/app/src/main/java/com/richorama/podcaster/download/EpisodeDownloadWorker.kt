package com.richorama.podcaster.download

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.richorama.podcaster.PodcasterApplication
import com.richorama.podcaster.R
import com.richorama.podcaster.model.DownloadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

class EpisodeDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val episodeId = inputData.getString(KEY_EPISODE_ID) ?: return@withContext Result.failure()
        val app = applicationContext as PodcasterApplication
        val episode = app.database.episode(episodeId) ?: return@withContext Result.failure()
        val directory = File(applicationContext.filesDir, "episodes").apply { mkdirs() }
        val target = File(directory, "$episodeId.media")
        val partial = File(directory, "$episodeId.part")

        app.database.updateDownload(episodeId, DownloadState.DOWNLOADING)
        try {
            setForeground(createForegroundInfo(episode.title, 0))
            val existingBytes = partial.takeIf { it.exists() }?.length() ?: 0L
            val connection = URL(episode.audioUrl).openConnection() as HttpURLConnection
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "PodcasterNative/1.0 Android")
            if (existingBytes > 0) connection.setRequestProperty("Range", "bytes=$existingBytes-")

            try {
                val response = connection.responseCode
                if (response !in 200..299) error("Download failed: HTTP $response")
                val append = existingBytes > 0 && response == HttpURLConnection.HTTP_PARTIAL
                if (!append && partial.exists()) partial.delete()
                val startingBytes = if (append) existingBytes else 0L
                val responseLength = connection.contentLengthLong.coerceAtLeast(0)
                val totalBytes = if (responseLength > 0) startingBytes + responseLength else 0L

                RandomAccessFile(partial, "rw").use { output ->
                    if (append) output.seek(startingBytes) else output.setLength(0)
                    connection.inputStream.buffered().use { input ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var downloaded = startingBytes
                        var lastProgress = -1
                        while (true) {
                            if (isStopped) error("Download cancelled")
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            downloaded += count
                            val progress = if (totalBytes > 0) {
                                ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100)
                            } else {
                                0
                            }
                            if (progress != lastProgress) {
                                lastProgress = progress
                                setProgress(workDataOf(KEY_PROGRESS to progress))
                                setForeground(createForegroundInfo(episode.title, progress))
                            }
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }

            if (target.exists()) target.delete()
            check(partial.renameTo(target)) { "Unable to finalize downloaded episode" }
            app.database.updateDownload(episodeId, DownloadState.DOWNLOADED, target.absolutePath)
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            app.database.updateDownload(episodeId, DownloadState.FAILED)
            if (runAttemptCount < 4 && !isStopped) Result.retry() else {
                Result.failure(workDataOf(KEY_ERROR to (error.message ?: "Download failed")))
            }
        }
    }

    private fun createForegroundInfo(title: String, progress: Int): ForegroundInfo {
        val notification: Notification = NotificationCompat.Builder(
            applicationContext,
            PodcasterApplication.DOWNLOAD_CHANNEL_ID
        )
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Downloading podcast")
            .setContentText(title)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress, progress == 0)
            .build()
        return ForegroundInfo(
            notificationId(id.toString()),
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
        )
    }

    companion object {
        const val KEY_EPISODE_ID = "episode_id"
        const val KEY_PROGRESS = "progress"
        const val KEY_ERROR = "error"

        fun enqueue(context: Context, episodeId: String): java.util.UUID {
            val request = OneTimeWorkRequestBuilder<EpisodeDownloadWorker>()
                .setInputData(Data.Builder().putString(KEY_EPISODE_ID, episodeId).build())
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "episode-$episodeId",
                ExistingWorkPolicy.KEEP,
                request
            )
            return request.id
        }

        private fun notificationId(value: String): Int = value.hashCode() and 0x7fffffff
    }
}
