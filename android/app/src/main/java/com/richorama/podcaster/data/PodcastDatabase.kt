package com.richorama.podcaster.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.richorama.podcaster.model.DownloadState
import com.richorama.podcaster.model.Episode
import com.richorama.podcaster.model.Podcast

class PodcastDatabase(context: Context) :
    SQLiteOpenHelper(context, "podcaster-native.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE podcasts (
                id TEXT PRIMARY KEY,
                rss_url TEXT NOT NULL UNIQUE,
                title TEXT NOT NULL,
                description TEXT NOT NULL,
                artwork_url TEXT NOT NULL,
                last_checked INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE episodes (
                id TEXT PRIMARY KEY,
                podcast_id TEXT NOT NULL,
                title TEXT NOT NULL,
                description TEXT NOT NULL,
                audio_url TEXT NOT NULL,
                published_at INTEGER NOT NULL,
                duration_seconds INTEGER NOT NULL,
                local_path TEXT,
                download_state INTEGER NOT NULL DEFAULT 0,
                playback_position_ms INTEGER NOT NULL DEFAULT 0,
                completed INTEGER NOT NULL DEFAULT 0,
                last_played INTEGER,
                FOREIGN KEY(podcast_id) REFERENCES podcasts(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX episodes_podcast_date ON episodes(podcast_id, published_at DESC)")
        db.execSQL("CREATE INDEX episodes_date ON episodes(published_at DESC)")
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun upsertFeed(podcast: Podcast, episodes: List<Episode>): List<String> {
        val newIds = mutableListOf<String>()
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict(
                "podcasts",
                null,
                ContentValues().apply {
                    put("id", podcast.id)
                    put("rss_url", podcast.rssUrl)
                    put("title", podcast.title)
                    put("description", podcast.description)
                    put("artwork_url", podcast.artworkUrl)
                    put("last_checked", podcast.lastChecked)
                },
                SQLiteDatabase.CONFLICT_IGNORE
            )
            db.update(
                "podcasts",
                ContentValues().apply {
                    put("rss_url", podcast.rssUrl)
                    put("title", podcast.title)
                    put("description", podcast.description)
                    put("artwork_url", podcast.artworkUrl)
                    put("last_checked", podcast.lastChecked)
                },
                "id = ?",
                arrayOf(podcast.id)
            )

            episodes.forEach { episode ->
                val exists = db.rawQuery(
                    "SELECT audio_url FROM episodes WHERE id = ?",
                    arrayOf(episode.id)
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }

                if (exists == null) {
                    db.insertOrThrow("episodes", null, episodeValues(episode))
                    newIds += episode.id
                } else {
                    val audioChanged = exists != episode.audioUrl
                    db.update(
                        "episodes",
                        ContentValues().apply {
                            put("podcast_id", episode.podcastId)
                            put("title", episode.title)
                            put("description", episode.description)
                            put("audio_url", episode.audioUrl)
                            put("published_at", episode.publishedAt)
                            put("duration_seconds", episode.durationSeconds)
                            if (audioChanged) {
                                putNull("local_path")
                                put("download_state", DownloadState.NONE.value)
                            }
                        },
                        "id = ?",
                        arrayOf(episode.id)
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return newIds
    }

    fun podcasts(): List<Podcast> =
        readableDatabase.rawQuery(
            "SELECT id, rss_url, title, description, artwork_url, last_checked FROM podcasts ORDER BY title",
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toPodcast())
            }
        }

    fun podcast(id: String): Podcast? =
        readableDatabase.rawQuery(
            "SELECT id, rss_url, title, description, artwork_url, last_checked FROM podcasts WHERE id = ?",
            arrayOf(id)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.toPodcast() else null }

    fun episodes(podcastId: String? = null): List<Episode> {
        val where = if (podcastId == null) "" else "WHERE e.podcast_id = ?"
        val args = podcastId?.let { arrayOf(it) }
        return readableDatabase.rawQuery(
            """
            SELECT e.id, e.podcast_id, p.title, e.title, e.description, e.audio_url,
                   e.published_at, e.duration_seconds, e.local_path, e.download_state,
                   e.playback_position_ms, e.completed, e.last_played
            FROM episodes e
            JOIN podcasts p ON p.id = e.podcast_id
            $where
            ORDER BY e.published_at DESC
            """.trimIndent(),
            args
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toEpisode())
            }
        }
    }

    fun episode(id: String): Episode? =
        readableDatabase.rawQuery(
            """
            SELECT e.id, e.podcast_id, p.title, e.title, e.description, e.audio_url,
                   e.published_at, e.duration_seconds, e.local_path, e.download_state,
                   e.playback_position_ms, e.completed, e.last_played
            FROM episodes e
            JOIN podcasts p ON p.id = e.podcast_id
            WHERE e.id = ?
            """.trimIndent(),
            arrayOf(id)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.toEpisode() else null }

    fun updatePlayback(id: String, positionMs: Long, durationMs: Long, completed: Boolean) {
        writableDatabase.update(
            "episodes",
            ContentValues().apply {
                put("playback_position_ms", if (completed) 0 else positionMs.coerceAtLeast(0))
                put("completed", if (completed) 1 else 0)
                put("last_played", System.currentTimeMillis())
                if (durationMs > 0) put("duration_seconds", (durationMs / 1000).coerceAtLeast(1))
            },
            "id = ?",
            arrayOf(id)
        )
    }

    fun updateDownload(id: String, state: DownloadState, localPath: String? = null) {
        writableDatabase.update(
            "episodes",
            ContentValues().apply {
                put("download_state", state.value)
                if (localPath == null) putNull("local_path") else put("local_path", localPath)
            },
            "id = ?",
            arrayOf(id)
        )
    }

    fun deletePodcast(id: String): List<String> {
        val files = readableDatabase.rawQuery(
            "SELECT local_path FROM episodes WHERE podcast_id = ? AND local_path IS NOT NULL",
            arrayOf(id)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
        writableDatabase.delete("podcasts", "id = ?", arrayOf(id))
        return files
    }

    fun deleteDownload(id: String): String? {
        val path = readableDatabase.rawQuery(
            "SELECT local_path FROM episodes WHERE id = ?",
            arrayOf(id)
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        updateDownload(id, DownloadState.NONE)
        return path
    }

    private fun episodeValues(episode: Episode) = ContentValues().apply {
        put("id", episode.id)
        put("podcast_id", episode.podcastId)
        put("title", episode.title)
        put("description", episode.description)
        put("audio_url", episode.audioUrl)
        put("published_at", episode.publishedAt)
        put("duration_seconds", episode.durationSeconds)
        put("local_path", episode.localPath)
        put("download_state", episode.downloadState.value)
        put("playback_position_ms", episode.playbackPositionMs)
        put("completed", if (episode.completed) 1 else 0)
        put("last_played", episode.lastPlayed)
    }

    private fun Cursor.toPodcast() = Podcast(
        id = getString(0),
        rssUrl = getString(1),
        title = getString(2),
        description = getString(3),
        artworkUrl = getString(4),
        lastChecked = getLong(5),
    )

    private fun Cursor.toEpisode() = Episode(
        id = getString(0),
        podcastId = getString(1),
        podcastTitle = getString(2),
        title = getString(3),
        description = getString(4),
        audioUrl = getString(5),
        publishedAt = getLong(6),
        durationSeconds = getLong(7),
        localPath = if (isNull(8)) null else getString(8),
        downloadState = DownloadState.from(getInt(9)),
        playbackPositionMs = getLong(10),
        completed = getInt(11) == 1,
        lastPlayed = if (isNull(12)) null else getLong(12),
    )
}
