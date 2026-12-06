package com.richorama.podcaster.data

import android.util.Xml
import com.richorama.podcaster.model.DownloadState
import com.richorama.podcaster.model.Episode
import com.richorama.podcaster.model.Podcast
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class RssRepository(private val database: PodcastDatabase) {
    data class RefreshResult(val podcast: Podcast, val newEpisodeIds: List<String>)

    fun subscribe(rawUrl: String): RefreshResult {
        val url = normalizeUrl(rawUrl)
        val parsed = fetch(url)
        return RefreshResult(parsed.first, database.upsertFeed(parsed.first, parsed.second))
    }

    fun refresh(podcastId: String): RefreshResult {
        val existing = database.podcast(podcastId) ?: error("Podcast not found")
        val parsed = fetch(existing.rssUrl)
        val podcast = parsed.first.copy(id = podcastId)
        val episodes = parsed.second.map { it.copy(podcastId = podcastId) }
        return RefreshResult(podcast, database.upsertFeed(podcast, episodes))
    }

    private fun fetch(rssUrl: String): Pair<Podcast, List<Episode>> {
        val connection = URL(rssUrl).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "PodcasterNative/1.0 Android")
        connection.setRequestProperty("Accept", "application/rss+xml, application/xml, text/xml, */*")

        try {
            if (connection.responseCode !in 200..299) {
                error("Feed request failed: HTTP ${connection.responseCode}")
            }
            return BufferedInputStream(connection.inputStream).use { input ->
                parseFeed(rssUrl, input)
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun parseFeed(rssUrl: String, input: java.io.InputStream): Pair<Podcast, List<Episode>> {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(input, null)
        }

        val podcastId = sha256(rssUrl)
        var channelTitle = ""
        var channelDescription = ""
        var artwork = ""
        var inItem = false
        var currentTag = ""
        var itemTitle = ""
        var itemDescription = ""
        var itemGuid = ""
        var itemAudio = ""
        var itemDate = 0L
        var itemDuration = 0L
        val episodes = mutableListOf<Episode>()

        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    currentTag = parser.name.lowercase()
                    if (currentTag == "item" || currentTag == "entry") {
                        inItem = true
                        itemTitle = ""
                        itemDescription = ""
                        itemGuid = ""
                        itemAudio = ""
                        itemDate = 0L
                        itemDuration = 0L
                    } else if (currentTag == "enclosure" && inItem) {
                        itemAudio = parser.getAttributeValue(null, "url").orEmpty()
                    } else if (currentTag == "link" && inItem && itemAudio.isBlank()) {
                        val rel = parser.getAttributeValue(null, "rel")
                        val type = parser.getAttributeValue(null, "type").orEmpty()
                        if (rel == "enclosure" || type.startsWith("audio/")) {
                            itemAudio = parser.getAttributeValue(null, "href").orEmpty()
                        }
                    } else if ((currentTag == "itunes:image" || currentTag == "image") && !inItem) {
                        artwork = parser.getAttributeValue(null, "href") ?: artwork
                    }
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        if (inItem) {
                            when (currentTag) {
                                "title" -> itemTitle += text
                                "description", "summary", "content:encoded", "itunes:summary" ->
                                    itemDescription += text
                                "guid", "id" -> itemGuid += text
                                "pubdate", "published", "updated" -> itemDate = parseDate(text)
                                "itunes:duration" -> itemDuration = parseDuration(text)
                            }
                        } else {
                            when (currentTag) {
                                "title" -> if (channelTitle.isBlank()) channelTitle = text
                                "description", "subtitle" ->
                                    if (channelDescription.isBlank()) channelDescription = text
                                "url" -> if (artwork.isBlank()) artwork = text
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name.lowercase()
                    if ((name == "item" || name == "entry") && inItem) {
                        if (itemAudio.isNotBlank()) {
                            val identity = itemGuid.ifBlank { itemAudio.ifBlank { itemTitle } }
                            episodes += Episode(
                                id = sha256("$podcastId:$identity"),
                                podcastId = podcastId,
                                podcastTitle = channelTitle.ifBlank { "Untitled Podcast" },
                                title = itemTitle.ifBlank { "Untitled Episode" },
                                description = itemDescription,
                                audioUrl = itemAudio,
                                publishedAt = itemDate,
                                durationSeconds = itemDuration,
                                localPath = null,
                                downloadState = DownloadState.NONE,
                                playbackPositionMs = 0,
                                completed = false,
                                lastPlayed = null,
                            )
                        }
                        inItem = false
                    }
                    currentTag = ""
                }
            }
            parser.next()
        }

        if (channelTitle.isBlank()) error("Invalid podcast feed: no channel title")
        val podcast = Podcast(
            id = podcastId,
            rssUrl = rssUrl,
            title = channelTitle,
            description = channelDescription,
            artworkUrl = artwork,
            lastChecked = System.currentTimeMillis(),
        )
        return podcast to episodes.sortedByDescending { it.publishedAt }
    }

    companion object {
        fun normalizeUrl(raw: String): String {
            val uri = URI(raw.trim())
            require(uri.scheme == "http" || uri.scheme == "https") {
                "Enter a valid HTTP or HTTPS feed URL"
            }
            return uri.toASCIIString()
        }

        fun parseDuration(raw: String): Long {
            val parts = raw.trim().split(":").mapNotNull { it.toLongOrNull() }
            if (parts.isEmpty()) return 0
            return when (parts.size) {
                3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
                2 -> parts[0] * 60 + parts[1]
                else -> parts[0]
            }
        }

        fun parseDate(raw: String): Long =
            runCatching { ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
                .recoverCatching { ZonedDateTime.parse(raw).toInstant().toEpochMilli() }
                .getOrDefault(0)

        fun sha256(value: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(32)
    }
}
