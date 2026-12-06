package com.richorama.podcaster

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.richorama.podcaster.data.PodcastDatabase
import com.richorama.podcaster.data.RssRepository
import com.richorama.podcaster.download.FeedRefreshWorker

class PodcasterApplication : Application() {
    lateinit var database: PodcastDatabase
        private set
    lateinit var repository: RssRepository
        private set

    override fun onCreate() {
        super.onCreate()
        CrashReport.install(this)
        database = PodcastDatabase(this)
        repository = RssRepository(database)

        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                getString(R.string.channel_downloads),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        FeedRefreshWorker.schedule(this)
    }

    companion object {
        const val DOWNLOAD_CHANNEL_ID = "podcast_downloads"
    }
}
